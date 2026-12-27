package com.planet.evolution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.planet.evolution.simulation.EvolutionEngine;

/**
 * 世界时钟后台调度器：每秒检查一次是否未暂停且未终局，满足时以当前倍率静默推进世界（关闭 AI 叙事）。
 */
@Component
public class WorldClockScheduler {

    private static final Logger log = LoggerFactory.getLogger(WorldClockScheduler.class);

    private final ClockService clockService;
    private final WorldService worldService;
    private final EvolutionEngine engine;

    public WorldClockScheduler(ClockService clockService, WorldService worldService, EvolutionEngine engine) {
        this.clockService = clockService;
        this.worldService = worldService;
        this.engine = engine;
    }

    @Scheduled(fixedRate = 1000)
    public void tick() {
        try {
            if (clockService.isPaused() || engine.isGameOver()) {
                return;
            }
            worldService.advanceQuietly(clockService.currentSpeed());
        } catch (Exception e) {
            // 捕获所有异常，避免单次瞬时失败终止调度线程
            log.error("世界时钟自动推进失败：{}", e.getMessage(), e);
        }
    }
}
