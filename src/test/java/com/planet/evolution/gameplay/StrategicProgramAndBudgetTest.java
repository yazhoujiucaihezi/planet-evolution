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

class StrategicProgramAndBudgetTest {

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
    void budgetNormalizationMegaprojectsCustomPlansNuclearAndEconomyIntegration() {
        Planet planet = new Planet("泰拉", 15.0, 1.0);
        planet.setCarbonLevel(340.0);
        World world = new World(planet, new Random(101L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 101L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        MacroEconomyService macro = new MacroEconomyService(lock, world, mapper, null);
        StrategicProgramService prog = new StrategicProgramService(lock, world, mapper, null);
        prog.setMacroEconomyService(macro);

        WorldController wc = new WorldController(null, null, world, engine, null, mapper, null, null, lock);
        wc.setMacroEconomyService(macro);
        wc.setStrategicProgramService(prog);

        ChatController cc = new ChatController(world, engine, null, mapper, om, null, lock);
        cc.setStrategicProgramService(prog);

        Civilization player = world.spawnCivilization("星辰联邦", 45000L);
        player.setTechLevel(350);
        player.setPoints(Civilization.POINT_MILITARY, 40);
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned()) {
                r.setOwnerCivId((int) player.getId());
                player.addRegion(r.getId());
                break;
            }
        }
        Civilization other = world.spawnCivilization("赤道联邦", 20000L);
        macro.adjustTreasury(player.getId(), 500.0);

        // 预算归一化总和必为 100
        var norm = prog.setBudget(null, 50, 30, 20, 20, 20);
        assertTrue(norm.ok());
        var b = norm.state().budget();
        assertEquals(100, b.defense() + b.research() + b.welfare() + b.industry() + b.diplomacy());

        // 预设切换（ChatController 快通）
        assertNotNull(cc.command(new ChatController.CommandRequest("预算切换为科教兴国", null)).result());
        assertEquals(45, prog.getState(null).budget().research());

        // 启动内置重大专项 + 自定义五年计划，验证最多 2 项并发限制
        var rail = prog.launchProgram(null, "HIGH_SPEED_RAIL");
        assertTrue(rail.ok(), rail.message());
        String railId = rail.state().activeProjects().get(0).id;

        var custom = prog.launchCustomPlan(null, "南水北调工程", "FOOD", 5);
        assertTrue(custom.ok(), custom.message());
        assertEquals(2, custom.state().activeProjects().size());

        var blocked = prog.launchProgram(null, "GREEN_ENERGY_GRID");
        assertFalse(blocked.ok());

        // 加速竣工 HIGH_SPEED_RAIL -> 获得永久工业+2.0/农业+1.2 增益
        assertTrue(prog.rushProject(null, railId).ok());
        assertTrue(prog.rushProject(null, railId).ok());
        var completed = prog.rushProject(null, railId);
        assertTrue(completed.ok());
        assertEquals(1, completed.state().completedProjects().size());
        assertTrue(completed.state().annualBonus().prodPerYear() >= 2.0);
        assertTrue(wc.getEconomy(null).ok());

        // onTick 推进在建项目进度
        int before = prog.getState(null).activeProjects().get(0).progress;
        prog.onTick(world.getYear() + 1);
        assertTrue(prog.getState(null).activeProjects().get(0).progress > before);

        // 核威慑：建造弹头 -> 核试验 -> 最高战备 -> 裁减
        var build = prog.buildWarhead(null);
        assertTrue(build.ok(), build.message());
        assertEquals(1, build.state().warheads());

        double carbonBefore = planet.getCarbonLevel();
        int prestigeBefore = player.getPrestige();
        var testRes = prog.nuclearTest(null);
        assertTrue(testRes.ok(), testRes.message());
        assertTrue(planet.getCarbonLevel() > carbonBefore);
        assertTrue(player.getPrestige() >= prestigeBefore + 20);
        assertTrue(other.relationTo(player.getId()) <= -8);

        assertTrue(prog.setNuclearPosture(null, StrategicProgramService.POSTURE_HAIR_TRIGGER).ok());
        assertFalse(prog.setNuclearPosture(null, StrategicProgramService.POSTURE_NO_NUKES).ok());

        var dis = prog.dismantleWarhead(null);
        assertTrue(dis.ok(), dis.message());
        assertEquals(0, dis.state().warheads());
        assertTrue(prog.setNuclearPosture(null, StrategicProgramService.POSTURE_NO_NUKES).ok());

        // 存档往返
        JsonNode snap = om.valueToTree(prog.exportState());
        prog.onReset();
        assertTrue(prog.getState(null).completedProjects().isEmpty());
        prog.importState(snap, om);
        assertEquals(1, prog.getState(null).completedProjects().size());
        assertEquals(StrategicProgramService.POSTURE_NO_NUKES, prog.getState(null).nuclearPosture());
    }
}
