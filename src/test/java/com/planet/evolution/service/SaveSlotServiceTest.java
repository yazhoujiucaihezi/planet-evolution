package com.planet.evolution.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.World;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;
import com.planet.evolution.simulation.TechTree;
import com.planet.evolution.ws.WorldBroadcaster;

class SaveSlotServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void sqliteSaveSlotsRoundTripListNewestFirstLoadAndDelete() {
        Path dbFile = tempDir.resolve("saves").resolve("test-world.db");
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(42L));
        Civilization c1 = new Civilization(1L, "华夏", 0, 5000L);
        c1.replaceTerritory(List.of(1));
        c1.setTechLevel(120);
        TechTree.unlock(c1, TechTree.getById("basic_fire"));
        world.restoreCivilization(c1);
        world.exploreAround(c1);
        world.setYear(25);

        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 1L, lock);
        WorldMapperImpl mapper = new WorldMapperImpl();
        SaveService saveService = new SaveService(world, engine, mapper, new ObjectMapper(), lock);
        WorldBroadcaster broadcaster = mock(WorldBroadcaster.class);
        SaveSlotService slotService = new SaveSlotService(dbFile, saveService, engine, mapper, broadcaster);

        // Create named slot 1
        SaveSlotService.CreateSlotResponse r1 = slotService.createSlot("初期开荒");
        assertTrue(r1.ok());
        assertNotNull(r1.slot());
        assertEquals("初期开荒", r1.slot().name());
        assertEquals(25, r1.slot().year());
        assertEquals(1, r1.slot().civCount());

        // Mutate world and create auto-named slot 2
        world.setYear(180);
        c1.setTechLevel(900);
        c1.markExplored(26);
        SaveSlotService.CreateSlotResponse r2 = slotService.createSlot("   ");
        assertTrue(r2.ok());
        assertTrue(r2.slot().name().contains("180"));

        // List returns newest first
        List<SaveSlotService.SaveSlotMeta> slots = slotService.listSlots();
        assertEquals(2, slots.size());
        assertEquals(r2.slot().id(), slots.get(0).id());
        assertEquals(r1.slot().id(), slots.get(1).id());

        // Load slot 1 back -> verifies year, tech, exploration restored AND broadcaster notified after DB close!
        SaveSlotService.LoadSlotResponse loaded = slotService.loadSlot(r1.slot().id());
        assertTrue(loaded.ok());
        assertEquals(25, world.getYear());
        Civilization restored = world.findCivilization(1L);
        assertNotNull(restored);
        assertEquals(120, restored.getTechLevel());
        assertTrue(restored.hasUnlockedTech("basic_fire"));
        assertFalse(restored.hasExplored(26), "Region 26 was explored after slot 1 and must not remain");
        verify(broadcaster).broadcastTick(anyInt(), any(), anyBoolean(), anyInt());
        verify(broadcaster).broadcastEvents(any());

        // Missing slot error handling
        assertFalse(slotService.loadSlot(99999L).ok());
        assertFalse(slotService.deleteSlot(99999L).ok());

        // Delete slot 1
        assertTrue(slotService.deleteSlot(r1.slot().id()).ok());
        assertEquals(1, slotService.listSlots().size());
    }
}
