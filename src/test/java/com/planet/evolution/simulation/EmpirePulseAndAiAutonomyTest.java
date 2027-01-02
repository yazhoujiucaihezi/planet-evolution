package com.planet.evolution.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.api.WorldController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.gameplay.ChronicleCouncilArenaService;
import com.planet.evolution.gameplay.TradeGeoWarService;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.impl.ClockServiceImpl;

class EmpirePulseAndAiAutonomyTest {

    private final ObjectMapper om = new ObjectMapper();

    private record Fixture(World world, EvolutionEngine engine, WorldMapperImpl mapper,
            WorldStateLock lock, WorldController controller, TradeGeoWarService tradeGeoWar,
            ChronicleCouncilArenaService chronicle) {}

    private Fixture createFixture() {
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(37L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 37L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        TradeGeoWarService tradeGeoWar = new TradeGeoWarService(lock, world, mapper, null);
        setField(tradeGeoWar, "engine", engine);

        ChronicleCouncilArenaService chronicle = new ChronicleCouncilArenaService(
                lock, world, mapper, engine, null, null, null);

        WorldController controller = new WorldController(
                null, new ClockServiceImpl(mapper), world, engine, null, mapper, null, null, lock);
        controller.setTradeGeoWarService(tradeGeoWar);
        return new Fixture(world, engine, mapper, lock, controller, tradeGeoWar, chronicle);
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

    private static void assignExclusiveRegion(World world, Civilization civ, int regionId) {
        for (int oldId : List.copyOf(civ.getTerritory())) {
            Region oldR = world.getRegionMap().get(oldId);
            if (oldR != null && oldR.getOwnerCivId() == civ.getId()) {
                oldR.setOwnerCivId(Region.UNOWNED);
            }
            civ.removeRegion(oldId);
        }
        Region r = world.getRegionMap().get(regionId);
        r.setOwnerCivId((int) civ.getId());
        civ.addRegion(regionId);
    }

    @Test
    void economyBreakdownReflectsTerrainClimateAndTradeBonuses() {
        Fixture f = createFixture();
        Civilization player = f.world.spawnCivilization("星辰", 60_000L);
        assignExclusiveRegion(f.world, player, 1);
        Civilization neighbor = f.world.spawnCivilization("岚风", 40_000L);
        assignExclusiveRegion(f.world, neighbor, 2);

        var routeRes = f.tradeGeoWar.createRoute(null, 1, 2);
        assertTrue(routeRes.ok(), routeRes.message());

        WorldController.EconomyResponse eco = f.controller.getEconomy(null);
        assertTrue(eco.ok());
        assertEquals(player.getId(), eco.civId());
        assertEquals(5, eco.yields().size());
        assertTrue(eco.tradeRouteCount() >= 1);

        var prodRow = eco.yields().stream()
                .filter(y -> Civilization.POINT_PRODUCTION.equals(y.type())).findFirst().orElseThrow();
        assertTrue(prodRow.tradeBonus() > 0.0, "商路应贡献工业点加成");
        assertTrue(prodRow.netPerYear() > 0.0);

        ClimateSystem.ClimateStats expectedClimate = ClimateSystem.climateStatsOf(f.world, player);
        var foodRow = eco.yields().stream()
                .filter(y -> Civilization.POINT_FOOD.equals(y.type())).findFirst().orElseThrow();
        assertEquals(Math.round(expectedClimate.avgFoodMult() * 100.0) / 100.0, foodRow.climateMult());
    }

    @Test
    void aiAutonomyBuildsCleanEnergyOrReforestUnderHighCarbon() {
        Fixture f = createFixture();
        Civilization player = f.world.spawnCivilization("玩家国", 50_000L);
        assignExclusiveRegion(f.world, player, 1);
        player.setPoints(Civilization.POINT_PRODUCTION, 30);
        player.setPoints(Civilization.POINT_SCIENCE, 20);

        Civilization ai = f.world.spawnCivilization("生态邦", 50_000L);
        assignExclusiveRegion(f.world, ai, 8);
        ai.setPoints(Civilization.POINT_PRODUCTION, 30);
        ai.setPoints(Civilization.POINT_SCIENCE, 20);

        f.world.getPlanet().setCarbonLevel(410.0);
        f.tradeGeoWar.onTick(6);

        assertTrue(f.world.getPlanet().getCarbonLevel() < 410.0, "高碳时 AI 应自主减碳");
        var geo = f.tradeGeoWar.getGeoState();
        assertTrue(geo.projects().stream().anyMatch(p ->
                p.ownerCivId() == ai.getId()
                        && ("CLEAN_ENERGY".equals(p.type()) || "REFOREST".equals(p.type()))),
                "AI 应建造清洁能源或生态造林工程");
        // 玩家资源不应被 AI 自治逻辑消耗
        assertEquals(30, player.getPoints(Civilization.POINT_PRODUCTION));
        assertEquals(20, player.getPoints(Civilization.POINT_SCIENCE));
    }

    @Test
    void aiAutonomyCreatesTradeRouteBetweenFriendlyAiCivs() {
        Fixture f = createFixture();
        Civilization player = f.world.spawnCivilization("旁观国", 30_000L);
        assignExclusiveRegion(f.world, player, 28);

        Civilization ai1 = f.world.spawnCivilization("商盟甲", 40_000L);
        assignExclusiveRegion(f.world, ai1, 1);
        ai1.setPersonality(Civilization.PERSONALITY_MERCHANT);

        Civilization ai2 = f.world.spawnCivilization("商盟乙", 40_000L);
        assignExclusiveRegion(f.world, ai2, 2);
        ai2.setPersonality(Civilization.PERSONALITY_PACIFIST);

        ai1.adjustRelation(ai2.getId(), 40);
        ai2.adjustRelation(ai1.getId(), 40);

        f.tradeGeoWar.onTick(6);

        var routes = f.tradeGeoWar.getRoutes(null).routes();
        assertFalse(routes.isEmpty(), "友好 AI 文明间应自主开辟跨国商路");
        assertTrue(routes.stream().anyMatch(r ->
                (r.ownerCivId() == ai1.getId() && r.partnerCivId() == ai2.getId())
                        || (r.ownerCivId() == ai2.getId() && r.partnerCivId() == ai1.getId())));
    }

    @Test
    void aiAutonomyLaunchesSiegeAgainstHostileBorderingCiv() {
        Fixture f = createFixture();
        Civilization player = f.world.spawnCivilization("旁观国", 30_000L);
        assignExclusiveRegion(f.world, player, 28);

        Civilization attacker = f.world.spawnCivilization("铁蹄", 60_000L);
        assignExclusiveRegion(f.world, attacker, 1); // 东亚，接壤 2 东南亚
        attacker.setPersonality(Civilization.PERSONALITY_WARMONGER);
        attacker.setPoints(Civilization.POINT_MILITARY, 25);

        Civilization defender = f.world.spawnCivilization("青原", 50_000L);
        assignExclusiveRegion(f.world, defender, 2);
        defender.setPoints(Civilization.POINT_MILITARY, 5);

        attacker.adjustRelation(defender.getId(), -60);
        defender.adjustRelation(attacker.getId(), -60);

        f.tradeGeoWar.onTick(6);

        var campaigns = f.tradeGeoWar.getCampaigns(null).campaigns();
        assertTrue(campaigns.stream().anyMatch(c ->
                "ACTIVE".equals(c.status())
                        && ((c.attackerCivId() == attacker.getId() && c.defenderCivId() == defender.getId())
                        || (c.attackerCivId() == defender.getId() && c.defenderCivId() == attacker.getId()))),
                "好战且敌对的接壤 AI 应自主发起围城战役");
    }

    @Test
    void timelineFrameRecordsClimateAndTechAndImportsLegacyFrames() throws Exception {
        Fixture f = createFixture();
        Civilization c1 = f.world.spawnCivilization("学者邦", 40_000L);
        c1.setTechLevel(320);
        f.world.getPlanet().setTemperature(16.4);
        f.world.getPlanet().setCarbonLevel(335.5);

        f.chronicle.onTick(5);
        var frames = f.chronicle.getTimeline().frames();
        assertFalse(frames.isEmpty());
        var latest = frames.get(frames.size() - 1);
        assertEquals(5, latest.year());
        assertEquals(16.4, latest.globalTemp(), 0.01);
        assertEquals(335.5, latest.carbonLevel(), 0.01);
        assertEquals(320, latest.avgTech());

        // 模拟旧存档 JSON（缺失 globalTemp / carbonLevel / avgTech）
        String legacyJson = """
                {
                  "timeline": [
                    { "year": 10, "era": "农业时代", "regionOwners": {"1": 1}, "aliveCivs": 1, "totalPop": 12345 }
                  ],
                  "newspapers": [],
                  "nextIssueNo": 1,
                  "resolutions": [],
                  "activePolicies": [],
                  "arenaBindings": {},
                  "spectateMode": false
                }
                """;
        JsonNode node = om.readTree(legacyJson);
        f.chronicle.importState(node, om);
        var restored = f.chronicle.getTimeline().frames();
        assertNotNull(restored);
        assertEquals(1, restored.size());
        assertEquals(15.0, restored.get(0).globalTemp(), 0.01);
        assertEquals(280.0, restored.get(0).carbonLevel(), 0.01);
        assertEquals(12345L, restored.get(0).totalPop());
    }
}
