package com.planet.evolution.ws;

import java.net.URI;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import com.planet.evolution.service.PlayerService;

/**
 * WebSocket 端点处理器：挂载在 {@code /ws/world?sessionId=<opt>}。
 * 无 sessionId 也可正常连接接收公共事件；断线或传输异常自动注销清理。
 */
@Component
public class WorldWebSocketHandler extends TextWebSocketHandler {

    private final WorldBroadcaster broadcaster;
    private final PlayerService playerService;

    public WorldWebSocketHandler(WorldBroadcaster broadcaster, PlayerService playerService) {
        this.broadcaster = broadcaster;
        this.playerService = playerService;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String playerSessionId = extractSessionId(session.getUri());
        if (playerSessionId != null && !playerSessionId.isBlank()) {
            session.getAttributes().put(WorldBroadcaster.ATTR_SESSION_ID, playerSessionId);
            playerService.touch(playerSessionId);
        }
        broadcaster.register(session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        // 任何客户端心跳帧都顺便刷新对应玩家的活跃时间
        Object rawSessionId = session.getAttributes().get(WorldBroadcaster.ATTR_SESSION_ID);
        if (rawSessionId instanceof String playerSessionId && !playerSessionId.isBlank()) {
            playerService.touch(playerSessionId);
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        broadcaster.unregister(session);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        broadcaster.unregister(session);
    }

    static String extractSessionId(URI uri) {
        if (uri == null || uri.getRawQuery() == null || uri.getRawQuery().isBlank()) {
            return null;
        }
        for (String pair : uri.getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = pair.substring(0, eq);
            if ("sessionId".equals(key)) {
                String value = pair.substring(eq + 1);
                return java.net.URLDecoder.decode(value, java.nio.charset.StandardCharsets.UTF_8);
            }
        }
        return null;
    }
}
