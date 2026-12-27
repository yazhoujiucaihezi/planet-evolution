package com.planet.evolution.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Seed;
import com.planet.evolution.model.World;
import com.planet.evolution.service.impl.WorldServiceImpl;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;

class WorldStateLockTest {

    @Test
    void concurrentAdvanceAndSnapshotsProduceZeroErrorsOrDeadlocks() throws Exception {
        WorldStateLock stateLock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(42L));
        Civilization player = world.spawnCivilization("人类", 5000L);
        world.exploreAround(player);
        for (int i = 2; i <= 6; i++) {
            world.spawnCivilization("文明-" + i, 2000L);
        }

        WorldMapper worldMapper = new WorldMapperImpl();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 20261009L, stateLock);
        SaveService saveService = new SaveService(world, engine, worldMapper, new ObjectMapper(), stateLock);
        WorldServiceImpl worldService = new WorldServiceImpl(world, engine, worldMapper, saveService, stateLock);

        int writerThreads = 2;
        int readerThreads = 4;
        int ticksPerWriter = 30;
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch writersDone = new CountDownLatch(writerThreads);
        AtomicBoolean stopReaders = new AtomicBoolean(false);
        List<Throwable> errors = new CopyOnWriteArrayList<>();

        ExecutorService pool = Executors.newFixedThreadPool(writerThreads + readerThreads);
        try {
            List<Runnable> tasks = new ArrayList<>();
            for (int w = 0; w < writerThreads; w++) {
                final int writerId = w;
                tasks.add(() -> {
                    try {
                        startGate.await();
                        for (int i = 0; i < ticksPerWriter; i++) {
                            worldService.advanceQuietly(1);
                            if (i % 5 == 0) {
                                engine.plantSeed(new Seed("s-" + writerId + "-" + i, "灭国之仇",
                                        1, 2, world.getYear(), 70, 100,
                                        "seed-" + writerId + "-" + i));
                            }
                        }
                    } catch (Throwable t) {
                        errors.add(t);
                    } finally {
                        writersDone.countDown();
                    }
                });
            }
            for (int r = 0; r < readerThreads; r++) {
                tasks.add(() -> {
                    try {
                        startGate.await();
                        while (!stopReaders.get()) {
                            SaveService.WorldSave snap = saveService.snapshot();
                            assertNotNull(snap);
                            assertNotNull(snap.civilizations());
                            assertNotNull(snap.events());
                            assertNotNull(snap.seeds());
                            engine.getEvents();
                            engine.getSeeds();
                        }
                    } catch (Throwable t) {
                        errors.add(t);
                    }
                });
            }

            for (Runnable task : tasks) {
                pool.submit(task);
            }
            startGate.countDown();

            assertTrue(writersDone.await(15, TimeUnit.SECONDS), "Writer threads timed out (possible deadlock)");
            stopReaders.set(true);
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "Pool failed to terminate cleanly");
        } finally {
            stopReaders.set(true);
            pool.shutdownNow();
        }

        assertTrue(errors.isEmpty(), "Concurrent errors encountered: " + errors);
        assertEquals(writerThreads * ticksPerWriter, world.getYear());
    }
}
