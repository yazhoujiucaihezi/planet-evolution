package com.planet.evolution.gameplay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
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

class CyberFinanceTest {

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
    void cbdcComputeSwapSwiftCyberOpsSnapshotAndUnifiedBriefing() {
        Planet planet = new Planet("泰拉", 15.0, 1.0);
        World world = new World(planet, new Random(171L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 171L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        MacroEconomyService macro = new MacroEconomyService(lock, world, mapper, null);
        CyberFinanceService cyber = new CyberFinanceService(lock, world, mapper, null);
        cyber.setMacroEconomyService(macro);
        SecurityCouncilService council = new SecurityCouncilService(lock, world, mapper, null);
        council.setMacroEconomyService(macro);
        SpaceAgencyService space = new SpaceAgencyService(lock, world, mapper, null);
        space.setMacroEconomyService(macro);

        StateOfUnionService sotu = new StateOfUnionService(lock, world, mapper, null);
        sotu.setMacroEconomyService(macro);
        sotu.setCyberFinanceService(cyber);
        sotu.setSecurityCouncilService(council);
        sotu.setSpaceAgencyService(space);

        WorldController wc = new WorldController(null, null, world, engine, null, mapper, null, null, lock);
        wc.setMacroEconomyService(macro);
        wc.setCyberFinanceService(cyber);

        ChatController cc = new ChatController(world, engine, null, mapper, om, null, lock);
        cc.setCyberFinanceService(cyber);

        Civilization player = world.spawnCivilization("数字共和体", 70000L);
        player.setTechLevel(2000);
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned()) {
                r.setOwnerCivId((int) player.getId());
                player.addRegion(r.getId());
                break;
            }
        }
        Civilization rival = world.spawnCivilization("旧矿邦联", 35000L);
        rival.setUnrest(20);
        macro.adjustTreasury(player.getId(), 500.0);
        macro.adjustTreasury(rival.getId(), 200.0);

        // 1. 快通启用数字法币 & 升级算力
        double t0 = macro.getTreasury(player.getId());
        assertNotNull(cc.command(new ChatController.CommandRequest("启用数字法币", null)).result());
        assertTrue(cyber.getState(null).cbdcEnabled());
        assertEquals(t0 - 50.0, macro.getTreasury(player.getId()), 0.01);

        assertNotNull(cc.command(new ChatController.CommandRequest("升级智算中心", null)).result());
        assertEquals(1, cyber.getState(null).computeTier());
        assertTrue(cyber.estimateAnnualBonus(player.getId()).sciPerYear() >= 1.6);

        // 2. 本币互换 (+15金, +14关系)
        double tpSwap = macro.getTreasury(player.getId());
        int relBefore = rival.relationTo(player.getId());
        var swap = cyber.signCbdcSwap(null, rival.getId());
        assertTrue(swap.ok(), swap.message());
        assertEquals(tpSwap + 15.0, macro.getTreasury(player.getId()), 0.01);
        assertTrue(rival.relationTo(player.getId()) > relBefore);

        // 3. SWIFT 冻结 + onTick (CBDC 年+4, 冻结对方-12)
        var swift = cyber.launchOp(null, CyberFinanceService.OP_SWIFT, rival.getId());
        assertTrue(swift.ok(), swift.message());
        assertFalse(cyber.launchOp(null, CyberFinanceService.OP_ESPIONAGE, rival.getId()).ok());

        double tpBeforeTick = macro.getTreasury(player.getId());
        double trBeforeTick = macro.getTreasury(rival.getId());
        cyber.onTick(world.getYear() + 1);
        assertEquals(tpBeforeTick + 4.0, macro.getTreasury(player.getId()), 0.01);
        assertEquals(trBeforeTick - 12.0, macro.getTreasury(rival.getId()), 0.01);

        var lift = cyber.liftFreeze(null, rival.getId());
        assertTrue(lift.ok(), lift.message());
        assertTrue(lift.state().activeFreezes().isEmpty());

        // 4. 网电窃密 & 设施瘫痪
        world.setYear(world.getYear() + 4);
        long techBefore = player.getTechLevel();
        assertTrue(cyber.launchOp(null, CyberFinanceService.OP_ESPIONAGE, rival.getId()).ok());
        assertTrue(player.getTechLevel() > techBefore);

        world.setYear(world.getYear() + 4);
        int rUnrestBefore = rival.getUnrest();
        assertTrue(cyber.launchOp(null, CyberFinanceService.OP_GRID, rival.getId()).ok());
        assertTrue(rival.getUnrest() > rUnrestBefore);

        // 5. 国情总览联动校验 & 经济接口
        var b = sotu.getBriefing(null);
        assertTrue(b.cabinetCards().stream().anyMatch(c -> c.metrics().contains("CBDC已启")));
        assertTrue(b.cabinetCards().stream().anyMatch(c -> c.metrics().contains("航天 0/6")));
        assertTrue(wc.getEconomy(null).ok());

        // 6. 存档往返
        JsonNode snap = om.valueToTree(cyber.exportState());
        cyber.onReset();
        assertFalse(cyber.getState(null).cbdcEnabled());
        cyber.importState(snap, om);
        assertTrue(cyber.getState(null).cbdcEnabled());
        assertEquals(1, cyber.getState(null).computeTier());
        assertEquals(1, cyber.getState(null).swapPartnerNames().size());
    }
}
