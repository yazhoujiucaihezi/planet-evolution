package com.planet.evolution.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.api.ChatController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Player;
import com.planet.evolution.model.World;
import com.planet.evolution.service.ClockService;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;

class CommandFastPathTest {

    @Test
    void pauseResumeSpeedStatusAndDiplomacyRunLocallyWithZeroLlmCalls() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(42L));
        Civilization c1 = new Civilization(1L, "华夏", 0, 5000L);
        Civilization c2 = new Civilization(2L, "罗马", 0, 3000L);
        c1.replaceTerritory(List.of(1));
        c2.replaceTerritory(List.of(7));
        world.restoreCivilization(c1);
        world.restoreCivilization(c2);

        PlayerService playerService = new PlayerService();
        Player p1 = playerService.join("Alice");
        p1.setControlledCivId(1);

        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 1L, lock);
        engine.setPlayerService(playerService);

        AiNarrator mockLlm = mock(AiNarrator.class);
        ClockService clockService = mock(ClockService.class);
        when(clockService.setSpeed(10)).thenReturn(10);
        when(clockService.setSpeed(5)).thenReturn(5);

        ChatController chat = new ChatController(world, engine, mockLlm, new WorldMapperImpl(),
                new ObjectMapper(), playerService, lock);
        chat.setClockService(clockService);

        // Pause / Resume
        ChatController.CommandResult pauseRes = chat.command(new ChatController.CommandRequest("暂停", p1.getSessionId()));
        assertNull(pauseRes.error());
        verify(clockService).pause();

        ChatController.CommandResult resumeRes = chat.command(new ChatController.CommandRequest("继续", p1.getSessionId()));
        assertNull(resumeRes.error());
        verify(clockService).resume();

        // Speed
        ChatController.CommandResult spd1 = chat.command(new ChatController.CommandRequest("速度 5", p1.getSessionId()));
        assertNull(spd1.error());
        assertTrue(spd1.result().contains("5"));
        verify(clockService).setSpeed(5);

        ChatController.CommandResult spd2 = chat.command(new ChatController.CommandRequest("10x", p1.getSessionId()));
        assertNull(spd2.error());
        assertTrue(spd2.result().contains("10"));
        verify(clockService).setSpeed(10);

        // Status
        ChatController.CommandResult statusRes = chat.command(new ChatController.CommandRequest("查看状态", p1.getSessionId()));
        assertNull(statusRes.error());
        assertNotNull(statusRes.result());
        assertTrue(statusRes.result().contains("华夏"));
        assertTrue(statusRes.result().contains("5000"));

        // Diplomacy agree when proposal pending
        engine.enqueueDiplomacy(1, new EvolutionEngine.PendingDiplomacy(
                2L, "罗马", "ALLIANCE", "结盟", "请求结盟", "罗马请求结盟", 5));
        ChatController.CommandResult dipRes = chat.command(new ChatController.CommandRequest("同意", p1.getSessionId()));
        assertNull(dipRes.error());
        assertTrue(c1.isAlliedWith(2L));
        assertEquals(0, engine.pendingDiplomacyCount(1));

        // Zero LLM calls for any fast-path command!
        verifyNoInteractions(mockLlm);

        // When onlineCount > 1, typed pause/speed fast-path must NOT bypass multiplayer voting
        Player p2 = playerService.join("Bob");
        p2.setControlledCivId(2);
        ChatController.CommandResult mpPause = chat.command(
                new ChatController.CommandRequest("暂停", p1.getSessionId()));
        assertNull(mpPause.error());
        assertTrue(mpPause.result().contains("投票"));
        ChatController.CommandResult mpSpeed = chat.command(
                new ChatController.CommandRequest("速度 50", p1.getSessionId()));
        assertNull(mpSpeed.error());
        assertTrue(mpSpeed.result().contains("投票"));
        // pause() and setSpeed(50) NOT called additionally
        verify(clockService, org.mockito.Mockito.times(1)).pause();
        verify(clockService, org.mockito.Mockito.never()).setSpeed(50);
        verifyNoInteractions(mockLlm);
    }
}
