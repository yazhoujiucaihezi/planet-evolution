package com.planet.evolution.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.planet.evolution.simulation.EvolutionEngine;

class WorldClockSchedulerTest {

    private ClockService clockService;
    private WorldService worldService;
    private EvolutionEngine engine;
    private WorldClockScheduler scheduler;

    @BeforeEach
    void setUp() {
        clockService = mock(ClockService.class);
        worldService = mock(WorldService.class);
        engine = mock(EvolutionEngine.class);
        scheduler = new WorldClockScheduler(clockService, worldService, engine);
    }

    @Test
    void advancesWhenUnpausedAndNotGameOver() {
        when(clockService.isPaused()).thenReturn(false);
        when(engine.isGameOver()).thenReturn(false);
        when(clockService.currentSpeed()).thenReturn(5);

        scheduler.tick();

        verify(worldService).advanceQuietly(5);
    }

    @Test
    void doesNotAdvanceWhenPaused() {
        when(clockService.isPaused()).thenReturn(true);
        when(engine.isGameOver()).thenReturn(false);

        scheduler.tick();

        verify(worldService, never()).advanceQuietly(org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void doesNotAdvanceWhenGameOver() {
        when(clockService.isPaused()).thenReturn(false);
        when(engine.isGameOver()).thenReturn(true);

        scheduler.tick();

        verify(worldService, never()).advanceQuietly(org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void swallowsTransientExceptionFromAdvance() {
        when(clockService.isPaused()).thenReturn(false);
        when(engine.isGameOver()).thenReturn(false);
        when(clockService.currentSpeed()).thenReturn(1);
        doThrow(new RuntimeException("boom")).when(worldService).advanceQuietly(1);

        assertDoesNotThrow(() -> scheduler.tick());
    }
}
