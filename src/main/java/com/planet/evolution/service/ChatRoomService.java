package com.planet.evolution.service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.stereotype.Service;

/**
 * 多人聊天服务：有界内存环形队列 + 按频道（WORLD / ALLIANCE / DIRECT）严格过滤可见性。
 */
@Service
public class ChatRoomService {

    public static final String CHANNEL_WORLD = "WORLD";
    public static final String CHANNEL_ALLIANCE = "ALLIANCE";
    public static final String CHANNEL_DIRECT = "DIRECT";

    public static final int MAX_MESSAGES = 500;
    public static final int MAX_TEXT_LENGTH = 300;
    public static final int DEFAULT_HISTORY_LIMIT = 50;
    public static final int MAX_HISTORY_LIMIT = 200;

    private final AtomicLong nextId = new AtomicLong(1L);
    private final Deque<ChatMessage> messages = new ArrayDeque<>();

    /** 聊天消息结构（与前后端共享契约 1:1 对齐）。 */
    public record ChatMessage(
            long id,
            String channel,
            String fromSessionId,
            String fromName,
            int fromCivId,
            Integer toCivId,
            String text,
            long timestamp) {
    }

    /** 发送一条消息；空白文本或非法的私聊目标返回 null。 */
    public ChatMessage send(String sessionId, String fromName, int fromCivId,
            String rawChannel, Integer toCivId, String rawText) {
        if (rawText == null) {
            return null;
        }
        String trimmed = rawText.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_TEXT_LENGTH) {
            trimmed = trimmed.substring(0, MAX_TEXT_LENGTH);
        }
        String channel = normalizeChannel(rawChannel);
        Integer normalizedToCivId = CHANNEL_DIRECT.equals(channel) ? toCivId : null;
        if (CHANNEL_DIRECT.equals(channel) && (normalizedToCivId == null || normalizedToCivId <= 0)) {
            return null;
        }
        String safeName = (fromName == null || fromName.isBlank()) ? "匿名" : fromName.trim();
        ChatMessage msg = new ChatMessage(
                nextId.getAndIncrement(),
                channel,
                sessionId == null ? "" : sessionId,
                safeName,
                fromCivId,
                normalizedToCivId,
                trimmed,
                System.currentTimeMillis());
        synchronized (messages) {
            messages.addLast(msg);
            while (messages.size() > MAX_MESSAGES) {
                messages.pollFirst();
            }
        }
        return msg;
    }

    /** 判断某条消息是否对指定文明（及其同盟集合）可见。 */
    public static boolean isVisibleTo(ChatMessage message, int viewerCivId, Set<Integer> alliedCivIds) {
        if (message == null) {
            return false;
        }
        return switch (message.channel()) {
            case CHANNEL_WORLD -> true;
            case CHANNEL_ALLIANCE -> viewerCivId > 0
                    && (message.fromCivId() == viewerCivId
                    || (alliedCivIds != null && alliedCivIds.contains(message.fromCivId())));
            case CHANNEL_DIRECT -> viewerCivId > 0
                    && (message.fromCivId() == viewerCivId
                    || (message.toCivId() != null && message.toCivId() == viewerCivId));
            default -> false;
        };
    }

    /** 读取对调用方可见的聊天记录（支持 afterId 游标与 limit 上限）。 */
    public List<ChatMessage> listVisible(int viewerCivId, Set<Integer> alliedCivIds, Long afterId, int limit) {
        int safeLimit = Math.max(1, Math.min(MAX_HISTORY_LIMIT, limit <= 0 ? DEFAULT_HISTORY_LIMIT : limit));
        synchronized (messages) {
            List<ChatMessage> visible = new ArrayList<>();
            for (ChatMessage msg : messages) {
                if (afterId != null && msg.id() <= afterId) {
                    continue;
                }
                if (isVisibleTo(msg, viewerCivId, alliedCivIds)) {
                    visible.add(msg);
                }
            }
            if (visible.size() <= safeLimit) {
                return visible;
            }
            if (afterId == null) {
                return new ArrayList<>(visible.subList(visible.size() - safeLimit, visible.size()));
            }
            return new ArrayList<>(visible.subList(0, safeLimit));
        }
    }

    public int messageCount() {
        synchronized (messages) {
            return messages.size();
        }
    }

    private static String normalizeChannel(String rawChannel) {
        if (rawChannel == null || rawChannel.isBlank()) {
            return CHANNEL_WORLD;
        }
        return switch (rawChannel.trim().toUpperCase()) {
            case CHANNEL_ALLIANCE -> CHANNEL_ALLIANCE;
            case CHANNEL_DIRECT -> CHANNEL_DIRECT;
            default -> CHANNEL_WORLD;
        };
    }
}
