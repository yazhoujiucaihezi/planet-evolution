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

class SpaceAgencyTest {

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
    void milestonesFirstsLeoRevenueJointMissionSnapshotAndChatFastPath() {
        Planet planet = new Planet("泰拉", 15.0, 1.0);
        World world = new World(planet, new Random(151L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 151L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        MacroEconomyService macro = new MacroEconomyService(lock, world, mapper, null);
        SpaceAgencyService space = new SpaceAgencyService(lock, world, mapper, null);
        space.setMacroEconomyService(macro);

        WorldController wc = new WorldController(null, null, world, engine, null, mapper, null, null, lock);
        wc.setMacroEconomyService(macro);
        wc.setSpaceAgencyService(space);

        ChatController cc = new ChatController(world, engine, null, mapper, om, null, lock);
        cc.setSpaceAgencyService(space);

        Civilization player = world.spawnCivilization("天枢联邦", 75000L);
        player.setTechLevel(2500);
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned()) {
                r.setOwnerCivId((int) player.getId());
                player.addRegion(r.getId());
                break;
            }
        }
        Civilization partner = world.spawnCivilization("星海联合体", 40000L);
        macro.adjustTreasury(player.getId(), 500.0);

        // 1. 前置校验
        assertFalse(space.launchMilestone(null, SpaceAgencyService.MS_LUNAR).ok());

        // 2. 发射人造卫星 -> 斩获全球首创 & 冷却
        int pBefore = player.getPrestige();
        var sat = space.launchMilestone(null, SpaceAgencyService.MS_SATELLITE);
        assertTrue(sat.ok(), sat.message());
        assertEquals(1, sat.state().completedCount());
        assertEquals(1, sat.state().globalFirsts().size());
        assertTrue(player.getPrestige() >= pBefore + 25);
        assertFalse(space.launchMilestone(null, SpaceAgencyService.MS_LEO_NET).ok());

        // 3. 低轨卫星互联网 -> onTick 每年 +5 国库 & 年科学/文化加成
        world.setYear(world.getYear() + 3);
        var leo = space.launchMilestone(null, SpaceAgencyService.MS_LEO_NET);
        assertTrue(leo.ok(), leo.message());
        assertTrue(space.estimateAnnualBonus(player.getId()).sciPerYear() >= 1.6);
        double tBeforeTick = macro.getTreasury(player.getId());
        space.onTick(world.getYear() + 1);
        assertEquals(tBeforeTick + 5.0, macro.getTreasury(player.getId()), 0.01);

        // 4. 国际联合航天任务
        int relBefore = partner.relationTo(player.getId());
        double pSciBefore = partner.getPoints(Civilization.POINT_SCIENCE);
        var joint = space.launchJointMission(null, partner.getId());
        assertTrue(joint.ok(), joint.message());
        assertTrue(partner.relationTo(player.getId()) > relBefore);
        assertTrue(partner.getPoints(Civilization.POINT_SCIENCE) > pSciBefore);

        // 5. 对话快通与经济接口
        world.setYear(world.getYear() + 3);
        String cmdOut = cc.command(new ChatController.CommandRequest("发射空间站", null)).result();
        assertNotNull(cmdOut);
        assertEquals(3, space.getState(null).completedCount());
        assertTrue(wc.getEconomy(null).ok());

        // 6. 存档往返
        JsonNode snap = om.valueToTree(space.exportState());
        space.onReset();
        assertEquals(0, space.getState(null).completedCount());
        assertTrue(space.getState(null).globalFirsts().isEmpty());
        space.importState(snap, om);
        assertEquals(3, space.getState(null).completedCount());
        assertEquals(3, space.getState(null).globalFirsts().size());
    }
}
