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

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.RegionMap;
import com.planet.evolution.simulation.GameEvent;
import com.planet.evolution.ws.WorldBroadcaster;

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
    /** 静态区域 id -> 名称（按名称长度倒序，避免「东南亚」误命中「南亚」）。 */
    private final List<Map.Entry<Integer, String>> staticRegionsByLen;
    /** 区域 id -> 最近事件（旧 -> 新，上限 MAX_EVENTS_PER_REGION）。 */
    private final Map<Integer, Deque<GameEvent>> regionIndex = new LinkedHashMap<>();
    @Autowired(required = false)
    private volatile WorldBroadcaster broadcaster;

    public void setBroadcaster(WorldBroadcaster broadcaster) {
        this.broadcaster = broadcaster;
    }

    public WorldMapperImpl() {
        List<Map.Entry<Integer, String>> list = new ArrayList<>();
        for (Region region : new RegionMap().all()) {
            list.add(Map.entry(region.getId(), region.getName()));
        }
        list.sort((a, b) -> Integer.compare(b.getValue().length(), a.getValue().length()));
        this.staticRegionsByLen = List.copyOf(list);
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
        GameEvent stored = insertAndReturnQuiet(event);
        WorldBroadcaster b = this.broadcaster;
        if (b != null && stored != null) {
            b.broadcastEvents(List.of(stored));
        }
    }

    /** 插入并返回带单调递增 id 的事件（不自动广播，供 WorldServiceImpl 批量广播使用，避免重复推送）。 */
    public GameEvent insertAndReturnQuiet(GameEvent event) {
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

    /** 插入并返回带单调递增 id 的事件，供广播使用。 */
    public GameEvent insertAndReturn(GameEvent event) {
        return insertAndReturnQuiet(event);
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
        String remaining = desc;
        for (Map.Entry<Integer, String> entry : staticRegionsByLen) {
            String name = entry.getValue();
            if (remaining.contains(name)) {
                Deque<GameEvent> bucket = regionIndex.computeIfAbsent(entry.getKey(), k -> new ArrayDeque<>());
                bucket.addLast(event);
                while (bucket.size() > MAX_EVENTS_PER_REGION) {
                    bucket.pollFirst();
                }
                remaining = remaining.replace(name, "\0");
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
            // 静态 30 区域已做长地名优先索引（避免「东南亚」串入「南亚」），桶空直接返回空列表
            if (regionId <= 30) {
                return List.of();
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
