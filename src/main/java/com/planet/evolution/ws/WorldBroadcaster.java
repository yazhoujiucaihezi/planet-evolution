package com.planet.evolution.ws;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntPredicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.model.Player;
import com.planet.evolution.service.ChatRoomService;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.GameEvent;

/**
 * WebSocket 实时广播器：向在线会话推送 tick、events、diplomacy、chat 四类 JSON 信封。
 * 所有发送均做线程安全同步与异常消化，单连接断线绝不影响其他玩家或主演化线程。
 */
@Component
public class WorldBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(WorldBroadcaster.class);
    public static final String ATTR_SESSION_ID = "playerSessionId";

    private final ObjectMapper objectMapper;
    private final PlayerService playerService;
    /** wsSessionId -> WebSocketSession */
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();

    public WorldBroadcaster(ObjectMapper objectMapper, PlayerService playerService) {
        this.objectMapper = objectMapper;
        this.playerService = playerService;
    }

    public void register(WebSocketSession session) {
        if (session != null && session.getId() != null) {
            sessions.put(session.getId(), session);
        }
    }

    public void unregister(WebSocketSession session) {
        if (session != null && session.getId() != null) {
            sessions.remove(session.getId());
        }
    }

    public int connectedCount() {
        return sessions.size();
    }

    /** 广播世界时钟 tick。 */
    public void broadcastTick(int year, String era, boolean paused, int speed) {
        if (sessions.isEmpty()) {
            return;
        }
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("type", "tick");
        envelope.put("year", year);
        envelope.put("era", era);
        envelope.put("paused", paused);
        envelope.put("speed", speed);
        sendToMatching(envelope, null);
    }

    /** 广播新生成的事件批次。 */
    public void broadcastEvents(List<GameEvent> items) {
        if (sessions.isEmpty() || items == null || items.isEmpty()) {
            return;
        }
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("type", "events");
        envelope.put("items", items);
        sendToMatching(envelope, null);
    }

    /** 定向推送外交提案到目标文明对应的所有在线会话。 */
    public void sendDiplomacy(int targetCivId, Object proposal) {
        if (sessions.isEmpty() || proposal == null) {
            return;
        }
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("type", "diplomacy");
        envelope.put("civId", targetCivId);
        envelope.put("proposal", proposal);
        sendToMatching(envelope, viewerCivId -> viewerCivId == targetCivId);
    }

    /** 广播国策抉择互动事件。 */
    public void broadcastInteractiveEvent(Object interactiveEvent) {
        if (sessions.isEmpty() || interactiveEvent == null) {
            return;
        }
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("type", "interactive_event");
        envelope.put("event", interactiveEvent);
        sendToMatching(envelope, null);
    }

    /** 按频道可见性过滤推送聊天消息。 */
    public void broadcastChat(ChatRoomService.ChatMessage message, IntPredicate viewerCivFilter) {
        if (sessions.isEmpty() || message == null) {
            return;
        }
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("type", "chat");
        envelope.put("message", message);
        sendToMatching(envelope, viewerCivFilter);
    }

    private void sendToMatching(Map<String, Object> envelope, IntPredicate viewerCivFilter) {
        String payload;
        try {
            payload = objectMapper.writeValueAsString(envelope);
        } catch (Exception e) {
            log.warn("序列化 WebSocket 消息失败：{}", e.getMessage());
            return;
        }
        TextMessage textMessage = new TextMessage(payload);
        for (Map.Entry<String, WebSocketSession> entry : sessions.entrySet()) {
            WebSocketSession ws = entry.getValue();
            if (ws == null || !ws.isOpen()) {
                sessions.remove(entry.getKey());
                continue;
            }
            if (viewerCivFilter != null) {
                // 受过滤消息（外交/聊天）严禁回退到文明 1，未登录/过期会话一律视为 viewerCivId = 0
                Object rawSessionId = ws.getAttributes().get(ATTR_SESSION_ID);
                String playerSessionId = rawSessionId instanceof String s ? s : null;
                Player player = (playerService != null && playerSessionId != null && !playerSessionId.isBlank())
                        ? playerService.get(playerSessionId) : null;
                int viewerCivId = player != null ? Math.max(0, player.getControlledCivId()) : 0;
                if (!viewerCivFilter.test(viewerCivId)) {
                    continue;
                }
            }
            sendSafe(entry.getKey(), ws, textMessage);
        }
    }

    private void sendSafe(String id, WebSocketSession ws, TextMessage message) {
        try {
            synchronized (ws) {
                if (ws.isOpen()) {
                    ws.sendMessage(message);
                } else {
                    sessions.remove(id);
                }
            }
        } catch (Exception e) {
            log.debug("移除异常 WebSocket 连接 {}：{}", id, e.getMessage());
            sessions.remove(id);
        }
    }
}
