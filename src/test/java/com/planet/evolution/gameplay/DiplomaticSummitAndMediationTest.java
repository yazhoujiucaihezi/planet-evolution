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
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;

class DiplomaticSummitAndMediationTest {

    private final ObjectMapper om = new ObjectMapper();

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
    void conflictRadarMediationSummitCooldownSnapshotAndEconomyHud() {
        Planet planet = new Planet("泰拉", 15.5, 1.0);
        planet.setCarbonLevel(360.0);
        World world = new World(planet, new Random(99L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 99L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        TradeGeoWarService warSvc = new TradeGeoWarService(lock, world, mapper, null);
        setField(warSvc, "engine", engine);
        MacroEconomyService macro = new MacroEconomyService(lock, world, mapper, null);
        GovernanceService gov = new GovernanceService(lock, world, mapper, null, null);
        DiplomaticSummitService summit = new DiplomaticSummitService(lock, world, mapper, null);
        summit.setTradeGeoWarService(warSvc);
        summit.setMacroEconomyService(macro);

        WorldController wc = new WorldController(null, null, world, engine, null, mapper, null, null, lock);
        wc.setTradeGeoWarService(warSvc);
        wc.setGovernanceService(gov);
        wc.setMacroEconomyService(macro);

        ChatController cc = new ChatController(world, engine, null, mapper, om, null, lock);
        cc.setDiplomaticSummitService(summit);

        Civilization player = world.spawnCivilization("星联共和", 40000L);
        Civilization civA = world.spawnCivilization("北境帝国", 20000L);
        Civilization civB = world.spawnCivilization("南洋联邦", 18000L);
        player.setCredibility(75);
        player.setPrestige(55);
        player.setTechLevel(300);
        player.adjustRelation(civA.getId(), 30);
        player.adjustRelation(civB.getId(), 30);
        civA.adjustRelation(player.getId(), 30);
        civB.adjustRelation(player.getId(), 30);
        macro.adjustTreasury(player.getId(), 200.0);

        // 找两个接壤区域分别交给 civA 与 civB，以建立真实围城战役
        Region regA = null;
        Region regB = null;
        for (Region r : world.getRegionMap().all()) {
            if (!r.isUnowned()) continue;
            for (int nid : r.getNeighbors()) {
                Region nbr = world.getRegionMap().get(nid);
                if (nbr != null && nbr.isUnowned()) {
                    regA = r;
                    regB = nbr;
                    break;
                }
            }
            if (regA != null) break;
        }
        assertNotNull(regA);
        assertNotNull(regB);
        regA.setOwnerCivId((int) civA.getId());
        civA.addRegion(regA.getId());
        regB.setOwnerCivId((int) civB.getId());
        civB.addRegion(regB.getId());

        // 给玩家分配 1 块领土用于 economy HUD 验证
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned()) {
                r.setOwnerCivId((int) player.getId());
                player.addRegion(r.getId());
                break;
            }
        }

        // 发起真实围城战役 & 验证冲突雷达识别
        assertTrue(warSvc.launchSystemCampaign(civA.getId(), regA.getId(), regB.getId()));
        var state0 = summit.getState(null);
        assertTrue(state0.ok());
        assertEquals(1, state0.activeConflicts().size());
        assertTrue(state0.activeConflicts().get(0).activeSiege());
        assertEquals(1, warSvc.activeWarPairs().size());

        // 和平斡旋停火：中止真实围城战役，提升威望/信誉
        int prestigeBefore = player.getPrestige();
        var medPeace = summit.mediateConflict(null, civA.getId(), civB.getId(), DiplomaticSummitService.MODE_PEACE);
        assertTrue(medPeace.ok(), medPeace.message());
        assertEquals(0, warSvc.activeWarPairs().size());
        assertTrue(player.getPrestige() >= prestigeBefore + 15);

        // 再次发起围城战役，验证强压停火扣 50 国库并中止战役
        assertTrue(warSvc.launchSystemCampaign(civA.getId(), regA.getId(), regB.getId()));
        double treasuryBefore = macro.getTreasury(player.getId());
        var medPress = summit.mediateConflict(null, civA.getId(), civB.getId(), DiplomaticSummitService.MODE_PRESSURE);
        assertTrue(medPress.ok(), medPress.message());
        assertEquals(0, warSvc.activeWarPairs().size());
        assertEquals(treasuryBefore - 50.0, macro.getTreasury(player.getId()), 0.01);

        // 召开气候峰会：减碳 & 进入 5 年冷却
        double carbonBefore = planet.getCarbonLevel();
        var sumRes = summit.conveneSummit(null, DiplomaticSummitService.TOPIC_CLIMATE, "日内瓦气候峰会",
                List.of(civA.getId(), civB.getId()));
        assertTrue(sumRes.ok(), sumRes.message());
        assertTrue(planet.getCarbonLevel() < carbonBefore);
        assertEquals(5, sumRes.state().cooldownYearsLeft());

        // 冷却期内拒绝重复主办
        var cdFail = summit.conveneSummit(null, DiplomaticSummitService.TOPIC_ECONOMY, null, null);
        assertFalse(cdFail.ok());

        // 推进 5 年后通过 ChatController 快通指令召开经济峰会
        world.setYear(world.getYear() + 5);
        double tBeforeEcon = macro.getTreasury(player.getId());
        var chatSum = cc.command(new ChatController.CommandRequest("召开全球经济峰会", null));
        assertNotNull(chatSum.result());
        assertTrue(macro.getTreasury(player.getId()) > tBeforeEcon);

        // 存档往返序列化
        JsonNode snap = om.valueToTree(summit.exportState());
        summit.onReset();
        assertTrue(summit.getState(null).recentSummits().isEmpty());
        summit.importState(snap, om);
        assertEquals(2, summit.getState(null).recentSummits().size());
        assertEquals(2, summit.getState(null).recentMediations().size());

        // WorldController.getEconomy 返回主权宏观摘要字段
        var eco = wc.getEconomy(null);
        assertTrue(eco.ok());
        assertNotNull(eco.creditRating());
        assertFalse(eco.creditRating().isBlank());
        assertTrue(eco.treasury() > 0);
        assertTrue(eco.gdpIndex() > 0);
        assertEquals("议会共和制", eco.regimeLabel());
    }
}
