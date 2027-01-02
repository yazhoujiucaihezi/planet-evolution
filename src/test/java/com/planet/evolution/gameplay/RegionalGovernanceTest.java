package com.planet.evolution.gameplay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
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

class RegionalGovernanceTest {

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
    void sezLimitFortUnrestEcoCarbonTaxRenameSnapshotAndChatFastPaths() {
        Planet planet = new Planet("泰拉", 15.0, 1.0);
        planet.setCarbonLevel(320.0);
        World world = new World(planet, new Random(123L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 123L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        MacroEconomyService macro = new MacroEconomyService(lock, world, mapper, null);
        RegionalGovernanceService regSvc = new RegionalGovernanceService(lock, world, mapper, null);
        regSvc.setMacroEconomyService(macro);

        WorldController wc = new WorldController(null, null, world, engine, null, mapper, null, null, lock);
        wc.setMacroEconomyService(macro);
        wc.setRegionalGovernanceService(regSvc);

        ChatController cc = new ChatController(world, engine, null, mapper, om, null, lock);
        cc.setRegionalGovernanceService(regSvc);

        Civilization player = world.spawnCivilization("星辰联邦", 40000L);
        player.setUnrest(25);
        macro.adjustTreasury(player.getId(), 500.0);

        List<Region> owned = new ArrayList<>();
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned()) {
                r.setOwnerCivId((int) player.getId());
                player.addRegion(r.getId());
                owned.add(r);
                if (owned.size() >= 6) break;
            }
        }
        assertEquals(6, owned.size());

        // 设立 3 个 SEZ 成功，第 4 个被上限拦截
        assertTrue(regSvc.setZone(null, owned.get(0).getId(), RegionalGovernanceService.ZONE_SEZ).ok());
        assertTrue(regSvc.setZone(null, owned.get(1).getId(), RegionalGovernanceService.ZONE_SEZ).ok());
        assertTrue(regSvc.setZone(null, owned.get(2).getId(), RegionalGovernanceService.ZONE_SEZ).ok());
        assertFalse(regSvc.setZone(null, owned.get(3).getId(), RegionalGovernanceService.ZONE_SEZ).ok());

        // 边防战区立刻提升城防 +15%，特区自治降民怨 -8，生态粮仓定期减碳
        int fortBefore = owned.get(3).getFortBonus();
        assertTrue(regSvc.setZone(null, owned.get(3).getId(), RegionalGovernanceService.ZONE_MILITARY).ok());
        assertEquals(fortBefore + 15, owned.get(3).getFortBonus());

        int unrestBefore = player.getUnrest();
        assertTrue(regSvc.setZone(null, owned.get(4).getId(), RegionalGovernanceService.ZONE_SAR).ok());
        assertTrue(player.getUnrest() <= unrestBefore - 8);

        assertTrue(regSvc.setZone(null, owned.get(5).getId(), RegionalGovernanceService.ZONE_ECO).ok());
        assertTrue(regSvc.setTax(null, owned.get(0).getId(), RegionalGovernanceService.TAX_HEAVY).ok());

        // onTick(5) 触发生态粮仓减碳与国库增加
        double tBefore = macro.getTreasury(player.getId());
        double cBefore = planet.getCarbonLevel();
        regSvc.onTick(5);
        assertTrue(macro.getTreasury(player.getId()) > tBefore);
        assertTrue(planet.getCarbonLevel() < cBefore);

        // 经济明细接口与自定义改名 + 存档往返
        assertTrue(wc.getEconomy(null).ok());
        assertTrue(regSvc.renameRegion(null, owned.get(0).getId(), "浦东新区").ok());
        assertEquals("浦东新区", owned.get(0).getName());

        // ChatController 快通指令
        String rName = owned.get(5).getName();
        assertNotNull(cc.command(new ChatController.CommandRequest("将" + rName + "改名为江南粮仓", null)).result());
        assertEquals("江南粮仓", owned.get(5).getName());

        JsonNode snap = om.valueToTree(regSvc.exportState());
        owned.get(0).setName("被重置名");
        regSvc.onReset();
        regSvc.importState(snap, om);
        assertEquals("浦东新区", owned.get(0).getName());
        assertEquals(3, regSvc.getOverview(null).sezCount());
    }
}
