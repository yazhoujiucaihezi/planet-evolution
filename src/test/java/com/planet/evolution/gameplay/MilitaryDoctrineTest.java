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

class MilitaryDoctrineTest {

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
    void doctrineConscriptionExerciseArmsExportExpeditionAndSnapshot() {
        Planet planet = new Planet("泰拉", 15.0, 1.0);
        World world = new World(planet, new Random(99L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 99L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        MacroEconomyService macro = new MacroEconomyService(lock, world, mapper, null);
        MilitaryDoctrineService mil = new MilitaryDoctrineService(lock, world, mapper, null);
        mil.setMacroEconomyService(macro);

        WorldController wc = new WorldController(null, null, world, engine, null, mapper, null, null, lock);
        wc.setMacroEconomyService(macro);
        wc.setMilitaryDoctrineService(mil);

        ChatController cc = new ChatController(world, engine, null, mapper, om, null, lock);
        cc.setMilitaryDoctrineService(mil);

        Civilization player = world.spawnCivilization("铁鹰共和国", 50000L);
        player.setTechLevel(2000);
        player.setUnrest(15);
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned()) {
                r.setOwnerCivId((int) player.getId());
                player.addRegion(r.getId());
                break;
            }
        }
        Civilization ally = world.spawnCivilization("海湾自由邦", 22000L);
        ally.setUnrest(30);
        macro.adjustTreasury(player.getId(), 300.0);

        // 1. 学说与兵役法
        var docRes = mil.setDoctrine(null, MilitaryDoctrineService.DOC_DRONE_CYBER);
        assertTrue(docRes.ok());
        assertEquals(MilitaryDoctrineService.DOC_DRONE_CYBER, docRes.state().doctrine());
        assertTrue(docRes.state().annualBonus().sciPerYear() >= 1.2);

        int unrestBefore = player.getUnrest();
        var totalRes = mil.setConscription(null, MilitaryDoctrineService.LAW_TOTAL);
        assertTrue(totalRes.ok());
        assertEquals(unrestBefore + 5, player.getUnrest());
        var volRes = mil.setConscription(null, MilitaryDoctrineService.LAW_VOLUNTEER);
        assertTrue(volRes.ok());
        assertTrue(player.getUnrest() < unrestBefore + 5);

        // 2. 联合军演（扣35金、升战备、3年冷却）
        double tBeforeEx = macro.getTreasury(player.getId());
        int rBeforeEx = mil.getState(null).readiness();
        var exRes = mil.conductExercise(null, MilitaryDoctrineService.EX_WARGAME);
        assertTrue(exRes.ok(), exRes.message());
        assertEquals(tBeforeEx - 35.0, macro.getTreasury(player.getId()), 0.01);
        assertTrue(exRes.state().readiness() > rBeforeEx);
        assertFalse(mil.conductExercise(null, MilitaryDoctrineService.EX_FONOP).ok());

        // 3. 军工出口创汇（轻武器+40，重装+85）
        double tBeforeArm = macro.getTreasury(player.getId());
        double allyMilBefore = ally.getPoints(Civilization.POINT_MILITARY);
        var expLight = mil.exportArms(null, ally.getId(), MilitaryDoctrineService.TIER_LIGHT);
        assertTrue(expLight.ok(), expLight.message());
        assertEquals(tBeforeArm + 40.0, macro.getTreasury(player.getId()), 0.01);
        assertTrue(ally.getPoints(Civilization.POINT_MILITARY) > allyMilBefore);
        assertEquals(40.0, expLight.state().armsExportRevenue(), 0.01);
        assertFalse(mil.exportArms(null, ally.getId(), MilitaryDoctrineService.TIER_HEAVY).ok());

        world.setYear(world.getYear() + 3);
        var expHeavy = mil.exportArms(null, ally.getId(), MilitaryDoctrineService.TIER_HEAVY);
        assertTrue(expHeavy.ok(), expHeavy.message());
        assertEquals(125.0, expHeavy.state().armsExportRevenue(), 0.01);

        // 4. 远征维和 & 蓝水投送 75 折海外基地
        int allyUnrestBefore = ally.getUnrest();
        var peaceRes = mil.deployExpedition(null, MilitaryDoctrineService.EXP_PEACE, ally.getId());
        assertTrue(peaceRes.ok(), peaceRes.message());
        assertTrue(ally.getUnrest() < allyUnrestBefore);

        world.setYear(world.getYear() + 5);
        mil.setDoctrine(null, MilitaryDoctrineService.DOC_BLUE_WATER);
        double tBeforeBase = macro.getTreasury(player.getId());
        var baseRes = mil.deployExpedition(null, MilitaryDoctrineService.EXP_BASE, ally.getId());
        assertTrue(baseRes.ok(), baseRes.message());
        assertEquals(tBeforeBase - 45.0, macro.getTreasury(player.getId()), 0.01);
        assertTrue(baseRes.state().overseasBaseNames().contains(ally.getName()));
        assertTrue(mil.estimateAnnualBonus(player.getId()).milPerYear() >= 2.0);

        // 5. 快通指令与经济接口
        assertNotNull(cc.command(new ChatController.CommandRequest("国防学说设为本土防御", null)).result());
        assertEquals(MilitaryDoctrineService.DOC_DEFENSE, mil.getState(null).doctrine());
        assertTrue(wc.getEconomy(null).ok());

        // 6. 年度 tick 与灭亡清理 + 存档往返
        int rBeforeTick = mil.getState(null).readiness();
        mil.onTick(world.getYear() + 1);
        assertTrue(mil.getState(null).readiness() <= rBeforeTick);

        JsonNode snap = om.valueToTree(mil.exportState());
        mil.onReset();
        assertTrue(mil.getState(null).opsLog().isEmpty());
        mil.importState(snap, om);
        assertEquals(MilitaryDoctrineService.DOC_DEFENSE, mil.getState(null).doctrine());
        assertEquals(125.0, mil.getState(null).armsExportRevenue(), 0.01);
        assertEquals(1, mil.getState(null).overseasBaseNames().size());

        ally.setPopulation(0);
        mil.onTick(world.getYear() + 2);
        assertTrue(mil.getState(null).overseasBaseNames().isEmpty());
    }
}
