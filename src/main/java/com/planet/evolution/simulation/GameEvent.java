package com.planet.evolution.simulation;

/**
 * 历史事件记录。{@code id} 为单调递增游标（由 WorldMapper 分配，旧存档缺少时为 0）；
 * {@code rarity} 为 0~100 的稀有度，>= 60 视为重大事件。
 */
public record GameEvent(long id, int year, EventType type, String description, int rarity) {

    /** 兼容四参调用（id 默认 0，由存储层分配）。 */
    public GameEvent(int year, EventType type, String description, int rarity) {
        this(0L, year, type, description, rarity);
    }

    /** 兼容旧三参调用：稀有度按类型估算。 */
    public GameEvent(int year, EventType type, String description) {
        this(0L, year, type, description, MajorEventRules.estimateRarity(type));
    }

    /** 返回带有指定 id 的副本。 */
    public GameEvent withId(long newId) {
        return new GameEvent(newId, year, type, description, rarity);
    }
}
