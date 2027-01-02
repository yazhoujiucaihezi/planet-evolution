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

class PublicOpinionMediaTest {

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
    void mediaStanceReferendumSoftPowerSnapshotAndChatFastPaths() {
        Planet planet = new Planet("泰拉", 15.0, 1.0);
        planet.setCarbonLevel(350.0);
        World world = new World(planet, new Random(77L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 77L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        MacroEconomyService macro = new MacroEconomyService(lock, world, mapper, null);
        PublicOpinionMediaService media = new PublicOpinionMediaService(lock, world, mapper, null);
        media.setMacroEconomyService(macro);

        WorldController wc = new WorldController(null, null, world, engine, null, mapper, null, null, lock);
        wc.setMacroEconomyService(macro);
        wc.setPublicOpinionMediaService(media);

        ChatController cc = new ChatController(world, engine, null, mapper, om, null, lock);
        cc.setPublicOpinionMediaService(media);

        Civilization player = world.spawnCivilization("星辰联邦", 42000L);
        player.setCredibility(72);
        player.setPrestige(55);
        player.setUnrest(10);
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned()) {
                r.setOwnerCivId((int) player.getId());
                player.addRegion(r.getId());
                break;
            }
        }
        Civilization other = world.spawnCivilization("南洋联邦", 18000L);
        other.setUnrest(25);
        macro.adjustTreasury(player.getId(), 300.0);

        // 新闻自由体制
        var st = media.setMediaStance(null, PublicOpinionMediaService.MEDIA_FREE);
        assertTrue(st.ok());
        assertEquals(PublicOpinionMediaService.MEDIA_FREE, st.state().stance());
        assertTrue(st.state().annualBonus().sciPerYear() >= 1.2);

        // 绿色转型公投通过 -> 减碳 & 10年民意授权 & 冷却
        double carbonBefore = planet.getCarbonLevel();
        var ref = media.holdReferendum(null, PublicOpinionMediaService.REF_GREEN);
        assertTrue(ref.ok(), ref.message());
        assertTrue(planet.getCarbonLevel() < carbonBefore);
        assertNotNull(ref.state().activeMandate());
        assertEquals(10, ref.state().activeMandate().yearsLeft);
        assertFalse(media.holdReferendum(null, PublicOpinionMediaService.REF_TAX).ok());

        // 世博会 / 奖学金 / 人道救援
        int relBefore = other.relationTo(player.getId());
        var expo = media.launchSoftPower(null, PublicOpinionMediaService.SOFT_EXPO, null);
        assertTrue(expo.ok(), expo.message());
        assertTrue(other.relationTo(player.getId()) > relBefore);
        assertFalse(media.launchSoftPower(null, PublicOpinionMediaService.SOFT_EXPO, null).ok());

        assertTrue(media.launchSoftPower(null, PublicOpinionMediaService.SOFT_SCHOLAR, other.getId()).ok());
        int otherUnrest = other.getUnrest();
        assertTrue(media.launchSoftPower(null, PublicOpinionMediaService.SOFT_RELIEF, other.getId()).ok());
        assertTrue(other.getUnrest() < otherUnrest);

        // 快通指令
        assertNotNull(cc.command(new ChatController.CommandRequest("媒体政策切换为国家喉舌", null)).result());
        assertEquals(PublicOpinionMediaService.MEDIA_STATE, media.getState(null).stance());
        assertTrue(wc.getEconomy(null).ok());

        // 存档往返
        JsonNode snap = om.valueToTree(media.exportState());
        media.onReset();
        assertTrue(media.getState(null).headlines().isEmpty());
        media.importState(snap, om);
        assertEquals(PublicOpinionMediaService.MEDIA_STATE, media.getState(null).stance());
        assertNotNull(media.getState(null).activeMandate());
        assertFalse(media.getState(null).headlines().isEmpty());
    }
}
