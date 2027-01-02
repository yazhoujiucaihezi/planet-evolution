package com.planet.evolution.gameplay;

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
import com.planet.evolution.api.ChatController;
import com.planet.evolution.api.WorldController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.dto.RegionView;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.impl.ClockServiceImpl;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;

class SovereignRealpolitikTest {

    private final ObjectMapper om = new ObjectMapper();

    private record Fixture(World world, EvolutionEngine engine, WorldMapperImpl mapper,
            WorldStateLock lock, GovernanceService gov, TradeGeoWarService tgw,
            InteractiveEventService iev, WorldController wc, ChatController cc) {}

    private Fixture createFixture() {
        World world = new World(new Planet("泰拉", 15.0, 1.0), new Random(77L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 77L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        GovernanceService gov = new GovernanceService(lock, world, mapper, null, null);
        TradeGeoWarService tgw = new TradeGeoWarService(lock, world, mapper, null);
        InteractiveEventService iev = new InteractiveEventService(world, mapper, lock, null);
        gov.setTradeGeoWarService(tgw);
        gov.setInteractiveEventService(iev);

        WorldController wc = new WorldController(
                null, new ClockServiceImpl(mapper), world, engine, null, mapper, null, null, lock);
        wc.setGovernanceService(gov);
        wc.setTradeGeoWarService(tgw);

        ChatController cc = new ChatController(world, engine, null, mapper, om, null, lock);
        cc.setGovernanceService(gov);
        cc.setTradeGeoWar(tgw);
        return new Fixture(world, engine, mapper, lock, gov, tgw, iev, wc, cc);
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

    private static Region assignUnownedNeighbor(World world, Civilization civ) {
        for (int ownedId : List.copyOf(civ.getTerritory())) {
            Region owned = world.getRegionMap().get(ownedId);
            for (int nid : owned.getNeighbors()) {
                Region nr = world.getRegionMap().get(nid);
                if (nr != null && nr.isUnowned()) {
                    nr.setOwnerCivId((int) civ.getId());
                    civ.addRegion(nr.getId());
                    world.exploreAround(civ);
                    return nr;
                }
            }
        }
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned()) {
                r.setOwnerCivId((int) civ.getId());
                civ.addRegion(r.getId());
                world.exploreAround(civ);
                return r;
            }
        }
        throw new IllegalStateException("no unowned region");
    }

    @Test
    void releaseAnnexLiberateAndRebellionVassalLifecycle() {
        Fixture f = createFixture();
        Civilization player = f.world().spawnCivilization("大华联邦", 20000L);
        player.setPoints(Civilization.POINT_CULTURE, 40);
        Region r2 = assignUnownedNeighbor(f.world(), player);
        Region r3 = assignUnownedNeighbor(f.world(), player);

        // 分封附庸
        var rel = f.gov().releaseVassal(null, r2.getId(), "星港自治领");
        assertTrue(rel.ok(), rel.message());
        assertEquals(1, rel.state().vassals().size());
        long vassalId = rel.state().vassals().get(0).civId();
        assertEquals(player.getId(), f.gov().getSuzerainId(vassalId));
        assertTrue(f.gov().estimateAnnualBonus(player.getId()).foodPerYear() >= 1.2);

        // RegionView & Ledger 透出附庸与首都标记
        List<RegionView> views = f.wc().getRegions(null);
        assertTrue(views.stream().anyMatch(v -> v.id() == r2.getId() && v.isCapital() && v.suzerainCivId() == player.getId()));
        var ledger = f.wc().getLedger(null);
        assertTrue(ledger.entries().stream().anyMatch(e -> e.civId() == vassalId && e.suzerainCivId() == player.getId()));

        // 和平吞并附庸
        var annex = f.gov().annexVassal(null, vassalId);
        assertTrue(annex.ok(), annex.message());
        assertEquals(player.getId(), r2.getOwnerCivId());
        assertEquals(0L, f.gov().getSuzerainId(vassalId));
        assertEquals(0, annex.state().vassals().size());

        // 释放与关系恶化自动叛乱
        var rel2 = f.gov().releaseVassal(null, r3.getId(), "北境公国");
        long v2Id = rel2.state().vassals().get(0).civId();
        Civilization v2 = f.world().findCivilization(v2Id);
        v2.adjustRelation(player.getId(), -120); // 降到 <= -30
        f.gov().onTick(5);
        assertEquals(0L, f.gov().getSuzerainId(v2Id));
        assertFalse(v2.isAlliedWith(player.getId()));

        // 再次分封并主动释放独立
        var rel3 = f.gov().releaseVassal(null, r2.getId(), "南洋共和");
        long v3Id = rel3.state().vassals().get(0).civId();
        int credBefore = player.getCredibility();
        var lib = f.gov().liberateVassal(null, v3Id);
        assertTrue(lib.ok());
        assertEquals(0L, f.gov().getSuzerainId(v3Id));
        assertEquals(credBefore + 8, player.getCredibility());
    }

    @Test
    void ultimatumAcceptsWhenDominantAndStartsWarWhenDefied() {
        Fixture f = createFixture();
        Civilization player = f.world().spawnCivilization("铁血帝国", 50000L);
        player.setTechLevel(600);
        player.setPoints(Civilization.POINT_MILITARY, 80);
        player.setMilitary(90);

        Civilization weak = f.world().spawnCivilization("小国甲", 1000L);
        Region weakR2 = assignUnownedNeighbor(f.world(), weak);

        // 实力悬殊：和平割地
        var accept = f.gov().issueUltimatum(null, weak.getId(), "DEMAND_REGION", weakR2.getId());
        assertTrue(accept.ok());
        assertTrue(accept.accepted());
        assertFalse(accept.warStarted());
        assertEquals(player.getId(), weakR2.getOwnerCivId());

        // 反向对比：强敌拒不屈服并触发真实围城战
        Civilization giant = f.world().spawnCivilization("超级霸主", 150000L);
        giant.setTechLevel(2500);
        giant.setPoints(Civilization.POINT_MILITARY, 200);
        giant.setMilitary(100);
        player.setPopulation(2000L);
        player.setTechLevel(10);
        player.setPoints(Civilization.POINT_MILITARY, 2);
        // 强制制造相邻边境以触发系统围城战役
        int pCap = player.getTerritory().get(0);
        int gNbr = f.world().getRegionMap().get(pCap).getNeighbors().get(0);
        Region border = f.world().getRegionMap().get(gNbr);
        if (border.getOwnerCivId() > 0 && border.getOwnerCivId() != giant.getId()) {
            Civilization prev = f.world().findCivilization(border.getOwnerCivId());
            if (prev != null) prev.removeRegion(gNbr);
        }
        border.setOwnerCivId((int) giant.getId());
        giant.addRegion(gNbr);

        var defied = f.gov().issueUltimatum(null, giant.getId(), "DEMAND_VASSAL", null);
        assertTrue(defied.ok());
        assertFalse(defied.accepted());
        assertTrue(defied.warStarted());
        assertFalse(f.tgw().getCampaigns(null).campaigns().isEmpty());
    }

    @Test
    void proxyArmsBoostsActiveCampaignAndEmergencyRoundTripsSave() {
        Fixture f = createFixture();
        Civilization player = f.world().spawnCivilization("泰拉", 20000L);
        player.setPoints(Civilization.POINT_MILITARY, 50);
        Civilization ally = f.world().spawnCivilization("东盟", 10000L);
        Civilization rival = f.world().spawnCivilization("宿敌", 10000L);

        int aCap = ally.getTerritory().get(0);
        int rNbr = f.world().getRegionMap().get(aCap).getNeighbors().get(0);
        Region target = f.world().getRegionMap().get(rNbr);
        if (target.getOwnerCivId() != rival.getId()) {
            if (target.getOwnerCivId() > 0) {
                Civilization old = f.world().findCivilization(target.getOwnerCivId());
                if (old != null) old.removeRegion(rNbr);
            }
            target.setOwnerCivId((int) rival.getId());
            rival.addRegion(rNbr);
        }
        assertTrue(f.tgw().launchSystemCampaign(ally.getId(), aCap, rNbr));
        int beforeProg = f.tgw().getCampaigns(null).campaigns().get(0).siegeProgress();

        var proxy = f.gov().foreignOp(null, "PROXY_ARMS", ally.getId(), rival.getId());
        assertTrue(proxy.ok(), proxy.message());
        int afterProg = f.tgw().getCampaigns(null).campaigns().get(0).siegeProgress();
        assertTrue(afterProg > beforeProg, "代理人军援应推进围城进度");

        // 三大应急红钮 + 存档序列化往返
        var bond = f.gov().emergencyAction(null, "EMERGENCY_BOND");
        var mob = f.gov().emergencyAction(null, "GENERAL_MOBILIZATION");
        var martial = f.gov().emergencyAction(null, "MARTIAL_LAW");
        assertTrue(bond.ok() && mob.ok() && martial.ok());
        assertEquals(8, martial.state().emergency().bondYearsLeft());
        assertEquals(6, martial.state().emergency().mobilizationYearsLeft());
        assertTrue(martial.state().emergency().martialLawActive());

        JsonNode saved = om.valueToTree(f.gov().exportState());
        f.gov().onReset();
        f.gov().importState(saved, om);
        var restored = f.gov().getState(null);
        assertEquals(8, restored.emergency().bondYearsLeft());
        assertEquals(6, restored.emergency().mobilizationYearsLeft());
        assertTrue(restored.emergency().martialLawActive());
    }

    @Test
    void domesticSeparatismCrisisAutonomySpawnsVassalAndCustomStartWorks() {
        Fixture f = createFixture();
        // 自定义建国开局
        var msg = f.engine().newGameCustom(new EvolutionEngine.CustomStartConfig(
                "agrarian", "星辰共和", "海纳百川", "MILITARY_EMPIRE", 6, 2.5));
        assertNotNull(msg);
        f.gov().applyArchetypeForCiv(1L, "海纳百川", "MILITARY_EMPIRE");
        assertEquals("星辰共和", f.world().findCivilization(1L).getName());
        assertEquals(6, f.world().aliveCivilizationCount());
        assertEquals("海纳百川", f.gov().getState(null).motto());
        assertEquals("CONSCRIPTION", f.gov().getState(null).policies().get("militaryPosture"));

        // 高民怨触发边疆分离公投危机并选择分封自治附庸
        Civilization p = f.world().findCivilization(1L);
        assignUnownedNeighbor(f.world(), p);
        assignUnownedNeighbor(f.world(), p);
        p.setUnrest(70);
        f.gov().onTick(20);
        assertTrue(f.iev().getPending().pending());
        assertEquals("DOMESTIC_SEPARATISM", f.iev().getPending().event().category());
        var res = f.iev().choose(null, f.iev().getPending().event().id(), "autonomy");
        assertTrue(res.ok(), res.message());
        assertEquals(1, f.gov().getState(null).vassals().size());

        // ChatController 应急与通牒快通指令
        assertNotNull(f.cc().command(new ChatController.CommandRequest("发行战争国债", null)).result());
        assertNotNull(f.cc().command(new ChatController.CommandRequest("全国总动员", null)).result());
        assertNotNull(f.cc().command(new ChatController.CommandRequest("全国戒严", null)).result());
        Civilization other = f.world().aliveCivilizations().stream().filter(c -> c.getId() != 1L).findFirst().orElseThrow();
        var ur = f.cc().command(new ChatController.CommandRequest("向" + other.getName() + "勒索纳贡", null));
        assertNotNull(ur.result(), ur.error());
    }
}
