package com.planet.evolution.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.planet.evolution.model.Player;

/**
 * 在线玩家管理：加入、心跳、TTL 过期清理、重连文明恢复。
 *
 * <p>玩家用浏览器会话 id 标识；心跳靠前端定期 {@code /api/world/heartbeat} 或 {@code /api/world/sync} 刷新。
 * 超过 {@link #ONLINE_TIMEOUT_MILLIS} 视为离线；超过 TTL（默认 10 分钟）后由清理任务回收，
 * 同时保留其昵称 → 原文明 id 映射以便断线重连恢复控制权。
 */
@Service
public class PlayerService {

    /** 心跳超时：超过这么久没心跳就不算在线。 */
    private static final long ONLINE_TIMEOUT_MILLIS = 60_000L;
    /** 默认会话 TTL：10 分钟后从内存回收。 */
    public static final long DEFAULT_SESSION_TTL_MILLIS = 10 * 60_000L;
    /** 断线重连映射表容量上限。 */
    private static final int MAX_RECONNECT_ENTRIES = 200;
    /** 默认玩家文明 id（仅在无在线玩家 / 兼容旧单人调用时作为回退）。 */
    public static final int DEFAULT_PLAYER_CIV_ID = 1;

    private volatile long sessionTtlMillis = DEFAULT_SESSION_TTL_MILLIS;

    /** sessionId -> 玩家。 */
    private final Map<String, Player> players = new ConcurrentHashMap<>();

    /** 断线/回收玩家的 昵称 -> 原控制文明 id 映射（有界 LRU），用于重连恢复。 */
    private final Map<String, Integer> reconnectCivByName = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
            return size() > MAX_RECONNECT_ENTRIES;
        }
    };

    /** 加入游戏：分配一个新 sessionId 并登记。 */
    public Player join(String name) {
        String sessionId = UUID.randomUUID().toString();
        String safeName = normalizeName(name);
        Player player = new Player(sessionId, safeName);
        players.put(sessionId, player);
        return player;
    }

    /** 按已有 sessionId 恢复并刷新心跳（若仍存在于内存中）。 */
    public Player reconnectBySession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        Player player = players.get(sessionId);
        if (player != null) {
            player.touch();
        }
        return player;
    }

    /** 取出指定昵称上次断线前控制的文明 id，没有或为默认匿名昵称则返回 0。 */
    public int peekReconnectCivId(String name) {
        String safeName = normalizeName(name);
        if ("匿名".equals(safeName)) {
            return 0;
        }
        synchronized (reconnectCivByName) {
            Integer cached = reconnectCivByName.get(safeName);
            if (cached != null && cached > 0) {
                return cached;
            }
        }
        // 也检查仍在内存中但已超时的离线同名会话
        for (Player player : players.values()) {
            if (player.getName().equals(safeName)
                    && player.getControlledCivId() > 0
                    && !player.isOnline(ONLINE_TIMEOUT_MILLIS)) {
                return player.getControlledCivId();
            }
        }
        return 0;
    }

    /** 记录玩家当前昵称 -> 文明 id（绑定或切换文明时调用；跳过默认「匿名」防串号）。 */
    public void rememberCivBinding(String name, int civId) {
        if (civId <= 0) {
            return;
        }
        String safeName = normalizeName(name);
        if ("匿名".equals(safeName)) {
            return;
        }
        synchronized (reconnectCivByName) {
            reconnectCivByName.put(safeName, civId);
        }
    }

    /** 定时回收过期会话，防止 players Map 无限增长。 */
    @Scheduled(fixedRate = 60_000L)
    public void scheduledCleanup() {
        evictExpired(sessionTtlMillis);
    }

    /** 清理距上次心跳超过 {@code ttlMs} 的会话，返回本次清理人数。 */
    public int evictExpired(long ttlMs) {
        long now = System.currentTimeMillis();
        long threshold = Math.max(0L, ttlMs);
        int evicted = 0;
        for (Map.Entry<String, Player> entry : players.entrySet()) {
            Player player = entry.getValue();
            if (now - player.getLastSeenMillis() > threshold) {
                if (players.remove(entry.getKey(), player)) {
                    if (player.getControlledCivId() > 0) {
                        rememberCivBinding(player.getName(), player.getControlledCivId());
                    }
                    evicted++;
                }
            }
        }
        return evicted;
    }

    public long getSessionTtlMillis() {
        return sessionTtlMillis;
    }

    public void setSessionTtlMillis(long sessionTtlMillis) {
        this.sessionTtlMillis = Math.max(1000L, sessionTtlMillis);
    }

    /** 当前内存中保留的总会话数（含离线未过期）。 */
    public int totalSessionCount() {
        return players.size();
    }

    /** 刷新心跳；session 不存在时静默忽略。 */
    public void touch(String sessionId) {
        Player player = players.get(sessionId);
        if (player != null) {
            player.touch();
        }
    }

    /** 按 sessionId 取玩家；不存在返回 null。 */
    public Player get(String sessionId) {
        return sessionId == null ? null : players.get(sessionId);
    }

    /**
     * 该文明是否已被「别的」在线玩家控制（join 分配文明时用来跳过）。
     *
     * @param civId           待检查的文明 id
     * @param exceptSessionId 排除掉这个 session（一般是刚加入、还没分配文明的玩家）
     */
    public boolean isControlledByOther(int civId, String exceptSessionId) {
        if (civId <= 0) {
            return false;
        }
        for (Player player : listOnline()) {
            if (player.getControlledCivId() == civId
                    && !player.getSessionId().equals(exceptSessionId)) {
                return true;
            }
        }
        return false;
    }

    /** 在线玩家当前控制的文明 id（去重，忽略 0 / 负数）。终止判定据此判断「还有没有玩家的文明活着」。 */
    public List<Integer> controlledCivIds() {
        List<Integer> ids = new ArrayList<>();
        for (Player player : listOnline()) {
            int civId = player.getControlledCivId();
            if (civId > 0 && !ids.contains(civId)) {
                ids.add(civId);
            }
        }
        return ids;
    }

    /**
     * 当前所有被玩家控制的文明 id 集合（去重）。
     * 当没有任何已登记玩家控制有效文明时，回退到 {@code {1}} 以兼容单人/离线脚本。
     */
    public Set<Integer> getControlledCivIds() {
        Set<Integer> ids = new LinkedHashSet<>();
        for (Player player : listOnline()) {
            int civId = player.getControlledCivId();
            if (civId > 0) {
                ids.add(civId);
            }
        }
        if (ids.isEmpty()) {
            ids.add(DEFAULT_PLAYER_CIV_ID);
        }
        return ids;
    }

    /**
     * 解析请求会话对应的文明 id：
     * <ul>
     *   <li>带有效 sessionId 且已找到玩家：返回其 controlledCivId（未分配时返回 0，绝不串到文明 1）；</li>
     *   <li>sessionId 为空或找不到玩家：回退到默认文明 id=1（兼容旧单人调用）。</li>
     * </ul>
     */
    public int resolveCivId(String sessionId) {
        if (sessionId != null && !sessionId.isBlank()) {
            Player player = players.get(sessionId);
            if (player != null) {
                return Math.max(0, player.getControlledCivId());
            }
        }
        return DEFAULT_PLAYER_CIV_ID;
    }

    /** 当前在线玩家列表（按心跳超时过滤）。 */
    public List<Player> listOnline() {
        List<Player> online = new ArrayList<>();
        for (Player player : players.values()) {
            if (player.isOnline(ONLINE_TIMEOUT_MILLIS)) {
                online.add(player);
            }
        }
        return online;
    }

    /** 当前在线玩家数。 */
    public int onlineCount() {
        return listOnline().size();
    }

    private static String normalizeName(String name) {
        return (name == null || name.isBlank()) ? "匿名" : name.trim();
    }
}
