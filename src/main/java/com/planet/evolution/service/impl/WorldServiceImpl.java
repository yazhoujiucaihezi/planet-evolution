package com.planet.evolution.service.impl;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.World;
import com.planet.evolution.service.SaveService;
import com.planet.evolution.service.WorldService;
import com.planet.evolution.simulation.EvolutionEngine;
import com.planet.evolution.simulation.GameEvent;
import com.planet.evolution.simulation.MajorEventRules;
import com.planet.evolution.ws.WorldBroadcaster;

@Service
public class WorldServiceImpl implements WorldService {

    private final World world;
    private final EvolutionEngine engine;
    private final WorldMapper worldMapper;
    private final SaveService saveService;
    private final WorldStateLock stateLock;
    @Autowired(required = false)
    private WorldBroadcaster broadcaster;

    public WorldServiceImpl(World world, EvolutionEngine engine, WorldMapper worldMapper,
            SaveService saveService, WorldStateLock stateLock) {
        this.world = world;
        this.engine = engine;
        this.worldMapper = worldMapper;
        this.saveService = saveService;
        this.stateLock = stateLock;
    }

    /** 显式注入广播器（测试用）。 */
    public void setBroadcaster(WorldBroadcaster broadcaster) {
        this.broadcaster = broadcaster;
    }

    @Override
    public void advance(int years) {
        advance(years, years <= 100);
    }

    /** 自动推进时的 AI 叙事节流间隔（毫秒）：避免塞爆队列同时保持挂机有 AI 剧情。 */
    private static final long AUTO_NARRATE_INTERVAL_MS = 20_000L;
    private volatile long lastAutoNarrateMs = 0L;

    @Override
    public void advanceQuietly(int years) {
        boolean allowNarrate = false;
        long now = System.currentTimeMillis();
        if (years <= 10 && now - lastAutoNarrateMs >= AUTO_NARRATE_INTERVAL_MS) {
            lastAutoNarrateMs = now;
            allowNarrate = true;
        }
        advance(years, allowNarrate);
    }

    /**
     * 实际推进：narrate 决定这段时间内是否允许发起 AI 叙事/演化请求。
     * 走统一写锁，避免自动推进（后台线程）与手动推进/跳过时代/新游戏/指令落地同时改世界。
     */
    private void advance(int years, boolean narrate) {
        List<GameEvent> emitted = new ArrayList<>();
        int[] snapshot = new int[1];
        String[] era = new String[1];
        stateLock.withWriteLock(() -> {
            engine.setNarrateEnabled(narrate);
            for (int i = 0; i < years; i++) {
                engine.tick();
                for (GameEvent event : engine.drainEvents()) {
                    GameEvent stored = storeEvent(event);
                    if (stored != null) {
                        emitted.add(stored);
                    }
                }
                saveEveryHundredYears();
            }
            snapshot[0] = world.getYear();
            era[0] = engine.currentEra();
        });
        // 锁外广播，避免 WebSocket I/O 占用世界写锁
        if (broadcaster != null) {
            if (!emitted.isEmpty()) {
                broadcaster.broadcastEvents(emitted);
            }
            broadcaster.broadcastTick(snapshot[0], era[0],
                    worldMapper.selectPaused(), worldMapper.selectSpeed());
        }
    }

    private GameEvent storeEvent(GameEvent event) {
        if (worldMapper instanceof WorldMapperImpl impl) {
            return impl.insertAndReturnQuiet(event);
        }
        worldMapper.insertEvent(event);
        return event;
    }

    /** 每推进 100 年自动存档一次（存档失败只记日志，不影响推进）。 */
    private void saveEveryHundredYears() {
        int year = world.getYear();
        if (year > 0 && year % 100 == 0) {
            saveService.save();
        }
    }

    @Override
    public MajorRunResult advanceToNextMajorEvent(int maxYears) {
        List<GameEvent> emitted = new ArrayList<>();
        MajorRunResult result = stateLock.withWriteLock(() -> {
            int advanced = 0;
            engine.setNarrateEnabled(false);
            while (advanced < maxYears) {
                engine.tick();
                advanced++;
                GameEvent major = null;
                for (GameEvent event : engine.drainEvents()) {
                    GameEvent stored = storeEvent(event);
                    if (stored != null) {
                        emitted.add(stored);
                    }
                    if (major == null && MajorEventRules.isMajor(event)) {
                        major = stored != null ? stored : event;
                    }
                }
                saveEveryHundredYears();
                if (major != null) {
                    return new MajorRunResult(world.getYear(), advanced, true, false, major);
                }
            }
            return new MajorRunResult(world.getYear(), advanced, false, true, null);
        });
        if (broadcaster != null) {
            if (!emitted.isEmpty()) {
                broadcaster.broadcastEvents(emitted);
            }
            broadcaster.broadcastTick(result.year(), engine.currentEra(),
                    worldMapper.selectPaused(), worldMapper.selectSpeed());
        }
        return result;
    }

    @Override
    public List<GameEvent> listEvents() {
        return worldMapper.selectEvents();
    }
}
