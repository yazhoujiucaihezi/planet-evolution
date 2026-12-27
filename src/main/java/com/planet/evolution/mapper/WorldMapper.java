package com.planet.evolution.mapper;

import java.util.List;

import com.planet.evolution.simulation.GameEvent;

/** 世界状态存储。当前为有界内存实现，以后换数据库只改这个接口的实现。 */
public interface WorldMapper {

    /** 设置时间倍率，1~100。 */
    void updateSpeed(int speed);

    /** 设置暂停/恢复。 */
    void updatePaused(boolean paused);

    /** 保存一条历史事件（返回分配了 id 的事件；默认实现原样返回）。 */
    void insertEvent(GameEvent event);

    int selectSpeed();

    boolean selectPaused();

    List<GameEvent> selectEvents();

    /**
     * 游标分页读取事件：
     * <ul>
     *   <li>{@code afterId == null}：返回最新 {@code limit} 条（按时间升序）；</li>
     *   <li>{@code afterId != null}：返回 {@code id > afterId} 的事件（按时间升序，最多 {@code limit} 条）。</li>
     * </ul>
     */
    default List<GameEvent> selectEventsAfter(Long afterId, int limit) {
        List<GameEvent> all = selectEvents();
        int safeLimit = Math.max(1, Math.min(500, limit <= 0 ? 100 : limit));
        if (afterId == null) {
            int from = Math.max(0, all.size() - safeLimit);
            return all.subList(from, all.size());
        }
        return all.stream()
                .filter(e -> e != null && e.id() > afterId)
                .limit(safeLimit)
                .toList();
    }

    /** 按区域索引快速获取与该区域相关的最新事件（倒序，最多 {@code limit} 条）。 */
    default List<GameEvent> selectEventsForRegion(int regionId, String regionName, int limit) {
        int safeLimit = Math.max(1, limit);
        if (regionName == null || regionName.isBlank()) {
            return List.of();
        }
        return selectEvents().stream()
                .filter(e -> e != null && e.description() != null && e.description().contains(regionName))
                .sorted((a, b) -> Integer.compare(b.year(), a.year()))
                .limit(safeLimit)
                .toList();
    }

    /** 恢复存档用：整表替换历史事件列表。 */
    void replaceEvents(List<GameEvent> events);

    /** 新游戏用：清空历史事件。 */
    void clearEvents();
}
