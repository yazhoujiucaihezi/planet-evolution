package com.planet.evolution.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import com.planet.evolution.ws.WorldWebSocketHandler;

/** 注册世界实时推送 WebSocket 端点 {@code /ws/world}。 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final WorldWebSocketHandler worldWebSocketHandler;

    public WebSocketConfig(WorldWebSocketHandler worldWebSocketHandler) {
        this.worldWebSocketHandler = worldWebSocketHandler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(worldWebSocketHandler, "/ws/world")
                .setAllowedOriginPatterns("*");
    }
}
