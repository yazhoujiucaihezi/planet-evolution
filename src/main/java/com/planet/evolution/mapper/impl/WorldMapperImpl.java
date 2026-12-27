package com.planet.evolution.mapper.impl;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.stereotype.Repository;

import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.RegionMap;
import com.planet.evolution.simulation.GameEvent;

/**
 * 有界内存实现：时间倍率、暂停标记、环形缓冲历史事件列表 + 按区域轻量索引。
 *
 * <p>上限：全局最多保留 {@value #MAX_EVENTS} 条事件，每个区域索引最多保留 {@value #MAX_EVENTS_PER_REGION} 条，
 * 避免长期挂机导致内存无限增长，并让区域详情查询为 O(k)。
 */
@Repository
public class WorldMapperImpl implements WorldMapper {

    /** 全局事件环形缓冲上限。 */
    public static final int MAX_EVENTS = 5000;
    /** 单区域事件索引上限。 */
    public static final int MAX_EVENTS_PER_REGION = 50;
    /** 游标分页默认条数与上限。 */
    public static final int DEFAULT_PAGE_LIMIT = 100;
    public static final int MAX_PAGE_LIMIT = 500;

    private final AtomicInteger speed = new AtomicInteger(1);
    private final AtomicBoolean paused = new AtomicBoolean(true);
    private final AtomicLong nextEventId = new AtomicLong(1L);

    /** 事件环形队列（旧 -> 新）。所有对 events / regionIndex 的读写均持 events 监视器。 */
    private final Deque<GameEvent> events = new ArrayDeque<>();
    /** 静态区域 id -> 名称（用于插入时 O(30) 快速建索引，零正则开销）。 */
    private final Map<Integer, String> staticRegions;
    /** 区域 id -> 最近事件（旧 -> 新，上限 MAX_EVENTS_PER_REGION）。 */
    private final Map<Integer, Deque<GameEvent>> regionIndex = new LinkedHashMap<>();

    public WorldMapperImpl() {
        Map<Integer, String> map = new LinkedHashMap<>();
        for (Region region : new RegionMap().all()) {
            map.put(region.getId(), region.getName());
        }
        this.staticRegions = Map.copyOf(map);
    }

    @Override
    public void updateSpeed(int speed) {
        this.speed.set(speed);
    }

    @Override
    public void updatePaused(boolean paused) {
        this.paused.set(paused);
    }

    @Override
    public void insertEvent(GameEvent event) {
        if (event == null) {
            return;
        }
        synchronized (events) {
            GameEvent stored = assignIdLocked(event);
            events.addLast(stored);
            while (events.size() > MAX_EVENTS) {
                events.pollFirst();
            }
            indexEventLocked(stored);
        }
    }

    /** 插入并返回带单调递增 id 的事件，供广播使用。 */
    public GameEvent insertAndReturn(GameEvent event) {
        if (event == null) {
            return null;
        }
        synchronized (events) {
            GameEvent stored = assignIdLocked(event);
            events.addLast(stored);
            while (events.size() > MAX_EVENTS) {
                events.pollFirst();
            }
            indexEventLocked(stored);
            return stored;
        }
    }

    private GameEvent assignIdLocked(GameEvent event) {
        if (event.id() > 0) {
            nextEventId.accumulateAndGet(event.id() + 1, Math::max);
            return event;
        }
        return event.withId(nextEventId.getAndIncrement());
    }

    private void indexEventLocked(GameEvent event) {
        String desc = event.description();
        if (desc == null || desc.isEmpty()) {
            return;
        }
        for (Map.Entry<Integer, String> entry : staticRegions.entrySet()) {
            if (desc.contains(entry.getValue())) {
                Deque<GameEvent> bucket = regionIndex.computeIfAbsent(entry.getKey(), k -> new ArrayDeque<>());
                bucket.addLast(event);
                while (bucket.size() > MAX_EVENTS_PER_REGION) {
                    bucket.pollFirst();
                }
            }
        }
    }

    @Override
    public int selectSpeed() {
        return speed.get();
    }

    @Override
    public boolean selectPaused() {
        return paused.get();
    }

    @Override
    public List<GameEvent> selectEvents() {
        synchronized (events) {
            return new ArrayList<>(events);
        }
    }

    @Override
    public List<GameEvent> selectEventsAfter(Long afterId, int limit) {
        int safeLimit = Math.max(1, Math.min(MAX_PAGE_LIMIT, limit <= 0 ? DEFAULT_PAGE_LIMIT : limit));
        synchronized (events) {
            if (afterId == null) {
                int skip = Math.max(0, events.size() - safeLimit);
                List<GameEvent> result = new ArrayList<>(Math.min(events.size(), safeLimit));
                int idx = 0;
                for (GameEvent event : events) {
                    if (idx++ >= skip) {
                        result.add(event);
                    }
                }
                return result;
            }
            List<GameEvent> result = new ArrayList<>();
            for (GameEvent event : events) {
                if (event.id() > afterId) {
                    result.add(event);
                    if (result.size() >= safeLimit) {
                        break;
                    }
                }
            }
            return result;
        }
    }

    @Override
    public List<GameEvent> selectEventsForRegion(int regionId, String regionName, int limit) {
        int safeLimit = Math.max(1, limit);
        synchronized (events) {
            Deque<GameEvent> bucket = regionIndex.get(regionId);
            if (bucket != null && !bucket.isEmpty()) {
                List<GameEvent> result = new ArrayList<>(Math.min(bucket.size(), safeLimit));
                Iterator<GameEvent> descIt = bucket.descendingIterator();
                while (descIt.hasNext() && result.size() < safeLimit) {
                    result.add(descIt.next());
                }
                return result;
            }
            // 动态区域（不在静态 30 区域内）回退按名称倒序扫
            if (regionName == null || regionName.isBlank()) {
                return List.of();
            }
            List<GameEvent> result = new ArrayList<>();
            Iterator<GameEvent> descIt = events.descendingIterator();
            while (descIt.hasNext() && result.size() < safeLimit) {
                GameEvent event = descIt.next();
                if (event.description() != null && event.description().contains(regionName)) {
                    result.add(event);
                }
            }
            return result;
        }
    }

    @Override
    public void replaceEvents(List<GameEvent> replacement) {
        synchronized (events) {
            events.clear();
            regionIndex.clear();
            nextEventId.set(1L);
            if (replacement == null) {
                return;
            }
            for (GameEvent event : replacement) {
                if (event == null) {
                    continue;
                }
                GameEvent stored = assignIdLocked(event);
                events.addLast(stored);
                while (events.size() > MAX_EVENTS) {
                    events.pollFirst();
                }
                indexEventLocked(stored);
            }
        }
    }

    @Override
    public void clearEvents() {
        synchronized (events) {
            events.clear();
            regionIndex.clear();
            nextEventId.set(1L);
        }
    }

    /** 当前事件缓存总数（测试/监控用）。 */
    public int eventCount() {
        synchronized (events) {
            return events.size();
        }
    }
}
