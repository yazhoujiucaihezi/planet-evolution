package com.planet.evolution.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.api.WorldController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.gameplay.InteractiveEventService;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.impl.ClockServiceImpl;

class LivingMapAndLedgerTest {

    private final ObjectMapper om = new ObjectMapper();

    private record Fixture(World world, EvolutionEngine engine, WorldMapperImpl mapper,
            WorldStateLock lock, WorldController controller) {}

    private Fixture createFixture() {
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(19L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 19L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);
        WorldController controller = new WorldController(
                null, new ClockServiceImpl(mapper), world, engine, null, mapper, null, null, lock);
        return new Fixture(world, engine, mapper, lock, controller);
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void ledgerRanksByPowerAndComputesStancesAndCapital() {
        Fixture f = createFixture();
        Civilization player = f.world.spawnCivilization("华夏", 80_000L);
        player.setTechLevel(500);
        Region r1 = f.world.getRegionMap().get(1);
        r1.setOwnerCivId((int) player.getId());
        player.addRegion(r1.getId());

        Civilization ally = f.world.spawnCivilization("星盟", 40_000L);
        ally.setTechLevel(300);
        player.formAlliance(ally.getId());
        ally.formAlliance(player.getId());

        Civilization rival = f.world.spawnCivilization("铁血", 200_000L);
        rival.setTechLevel(900);
        rival.setCredibility(55);
        player.adjustRelation(rival.getId(), -60);

        Civilization friend = f.world.spawnCivilization("海商", 20_000L);
        player.adjustRelation(friend.getId(), 40);

        WorldController.LedgerResponse resp = f.controller.getLedger(null);
        assertEquals(4, resp.entries().size());
        assertEquals("铁血", resp.entries().get(0).name());
        assertEquals(1, resp.entries().get(0).rank());
        assertEquals("hostile", resp.entries().get(0).stance());
        assertEquals(55, resp.entries().get(0).credibility());

        var selfEntry = resp.entries().stream().filter(e -> e.civId() == player.getId()).findFirst().orElseThrow();
        assertEquals("self", selfEntry.stance());
        assertEquals(player.getTerritory().get(0), selfEntry.capitalRegionId());

        var allyEntry = resp.entries().stream().filter(e -> e.civId() == ally.getId()).findFirst().orElseThrow();
        assertEquals("allied", allyEntry.stance());

        var friendEntry = resp.entries().stream().filter(e -> e.civId() == friend.getId()).findFirst().orElseThrow();
        assertEquals("friendly", friendEntry.stance());
    }

    @Test
    void expandRegionCapturesBorderingUnownedAndRejectsInvalidCases() {
        Fixture f = createFixture();
        Civilization player = f.world.spawnCivilization("开拓者", 50_000L);
        Region home = f.world.getRegionMap().get(1); // 东亚，接壤 2, 6, 7, 8
        home.setOwnerCivId((int) player.getId());
        player.addRegion(home.getId());
        player.setPoints(Civilization.POINT_FOOD, 15);
        player.setPoints(Civilization.POINT_PRODUCTION, 5);

        // 非接壤无主地（28 南极洲）拒绝
        var far = f.controller.expandRegion(28, null);
        assertFalse(far.ok());

        // 接壤无主地（2 东南亚）成功扣 12 粮占领
        var ok = f.controller.expandRegion(2, null);
        assertTrue(ok.ok(), ok.message());
        assertEquals((int) player.getId(), f.world.getRegionMap().get(2).getOwnerCivId());
        assertEquals(3, player.getPoints(Civilization.POINT_FOOD));

        // 点数不足拒绝（8 南欧接壤东亚）
        var noPts = f.controller.expandRegion(8, null);
        assertFalse(noPts.ok());

        // 已有归属拒绝
        var owned = f.controller.expandRegion(2, null);
        assertFalse(owned.ok());
    }

    @Test
    void contextualEventsRespondToWarmingAndIceAge() {
        Fixture f = createFixture();
        f.world.spawnCivilization("测试国", 50_000L);
        InteractiveEventService svc = new InteractiveEventService(f.world, f.mapper, f.lock, null);

        // 变暖 -> CLIMATE_HEAT
        f.world.getPlanet().setClimatePhase("WARMING");
        svc.onTick(20);
        var p1 = svc.getPending();
        assertTrue(p1.pending());
        assertEquals("CLIMATE_HEAT", p1.event().category());
        // 清掉后不能连续重复弹同一局势卡
        var chosen = svc.choose(null, p1.event().id(), "green");
        assertTrue(chosen.ok());
        assertTrue(f.world.getPlanet().getCarbonLevel() < Planet.DEFAULT_CARBON_LEVEL);

        svc.onTick(55);
        var p2 = svc.getPending();
        assertTrue(p2.pending());
        assertNotEquals("CLIMATE_HEAT", p2.event().category());
        svc.choose(null, p2.event().id(), p2.event().options().get(0).key());

        // 冰河危机 -> CLIMATE_COLD
        f.world.getPlanet().setClimatePhase("ICE_AGE");
        svc.onTick(90);
        var p3 = svc.getPending();
        assertTrue(p3.pending());
        assertEquals("CLIMATE_COLD", p3.event().category());
    }

    @Test
    void contextualEventsModifyCarbonAndCredibility() {
        Fixture f = createFixture();
        Civilization c = f.world.spawnCivilization("工业邦", 80_000L);
        c.setPoints(Civilization.POINT_PRODUCTION, 30);
        f.world.getPlanet().setCarbonLevel(420.0);
        f.world.getPlanet().setClimatePhase("STABLE");

        InteractiveEventService svc = new InteractiveEventService(f.world, f.mapper, f.lock, null);
        svc.onTick(25);
        var carbonEv = svc.getPending();
        assertTrue(carbonEv.pending());
        assertEquals("CLIMATE_CARBON", carbonEv.event().category());
        var dec = svc.choose(null, carbonEv.event().id(), "decarbon");
        assertTrue(dec.ok());
        assertEquals(385.0, f.world.getPlanet().getCarbonLevel(), 0.01);
        assertEquals(88, c.getCredibility());

        // 低信誉 -> CREDIBILITY_CRISIS
        c.setCredibility(42);
        f.world.getPlanet().setCarbonLevel(280.0);
        svc.onTick(60);
        var credEv = svc.getPending();
        assertTrue(credEv.pending());
        assertEquals("CREDIBILITY_CRISIS", credEv.event().category());
        var apol = svc.choose(null, credEv.event().id(), "apology");
        assertTrue(apol.ok());
        assertEquals(60, c.getCredibility());
    }

    @Test
    void contextualTriggerSupportsLookupAndResetClearsState() {
        Fixture f = createFixture();
        f.world.spawnCivilization("帝国", 50_000L);
        InteractiveEventService svc = new InteractiveEventService(f.world, f.mapper, f.lock, null);
        assertTrue(svc.triggerForPlayer("GOLDEN_OPPORTUNITY", 30));
        assertNotNull(svc.getPending().event());
        assertEquals("GOLDEN_OPPORTUNITY", svc.getPending().event().category());
        svc.onReset();
        assertFalse(svc.getPending().pending());
    }
}
