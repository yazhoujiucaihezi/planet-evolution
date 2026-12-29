package com.planet.evolution.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.ai.AiNarrator;
import com.planet.evolution.api.ChatController;
import com.planet.evolution.api.WorldController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Player;
import com.planet.evolution.model.World;
import com.planet.evolution.service.ChatRoomService;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.ws.WorldBroadcaster;

class RealtimeAndBoundedMemoryTest {

    @Test
    void ringBufferEvictsOldestPast5000AndCursorPaginationWorks() {
        WorldMapperImpl mapper = new WorldMapperImpl();
        int total = WorldMapperImpl.MAX_EVENTS + 250; // 5250
        for (int i = 1; i <= total; i++) {
            mapper.insertEvent(new GameEvent(i, EventType.PLAYER_COMMAND, "事件-" + i, 20));
        }

        assertEquals(WorldMapperImpl.MAX_EVENTS, mapper.eventCount());
        List<GameEvent> all = mapper.selectEvents();
        assertEquals(251L, all.get(0).id(), "Oldest retained event should be #251");
        assertEquals(total, all.get(all.size() - 1).id());

        // Cursor pagination strictly newer than id=5240
        List<GameEvent> page = mapper.selectEventsAfter(5240L, 50);
        assertEquals(10, page.size());
        assertEquals(5241L, page.get(0).id());
        assertEquals(5250L, page.get(9).id());

        // Default tail when afterId is null
        List<GameEvent> tail = mapper.selectEventsAfter(null, 5);
        assertEquals(5, tail.size());
        assertEquals(5246L, tail.get(0).id());
        assertEquals(5250L, tail.get(4).id());
    }

    @Test
    void perRegionEventIndexReturnsMatchingEventsNewestFirstAndCapped() {
        WorldMapperImpl mapper = new WorldMapperImpl();
        for (int i = 1; i <= 70; i++) {
            mapper.insertEvent(new GameEvent(i, EventType.WAR, "东亚发生战役-" + i, 60));
        }
        mapper.insertEvent(new GameEvent(71, EventType.PLAYER_COMMAND, "南亚商队繁荣", 30));

        List<GameEvent> eastAsia = mapper.selectEventsForRegion(1, "东亚", 10);
        assertEquals(10, eastAsia.size());
        assertEquals(70, eastAsia.get(0).year());
        assertEquals(61, eastAsia.get(9).year());

        List<GameEvent> eastAsiaAll = mapper.selectEventsForRegion(1, "东亚", 100);
        assertEquals(WorldMapperImpl.MAX_EVENTS_PER_REGION, eastAsiaAll.size());

        List<GameEvent> southAsia = mapper.selectEventsForRegion(3, "南亚", 10);
        assertEquals(1, southAsia.size());
        assertTrue(southAsia.get(0).description().contains("南亚"));
    }

    @Test
    void sessionTtlEvictsStalePlayersAndReconnectPreservesAliveCiv() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(42L));
        Civilization c1 = new Civilization(1L, "华夏", 0, 5000L);
        Civilization c2 = new Civilization(2L, "罗马", 0, 5000L);
        c1.replaceTerritory(List.of(1));
        c2.replaceTerritory(List.of(7));
        world.restoreCivilization(c1);
        world.restoreCivilization(c2);

        PlayerService playerService = new PlayerService();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 1L, lock);
        WorldController controller = new WorldController(null, null, world, engine, null,
                new WorldMapperImpl(), playerService, null, lock);

        WorldController.JoinResult first = controller.join(new WorldController.JoinRequest("Alice"));
        assertEquals(1, first.civId());
        WorldController.JoinResult second = controller.join(new WorldController.JoinRequest("Bob"));
        assertEquals(2, second.civId());

        // Heartbeat works on live session
        assertTrue(controller.heartbeat(new WorldController.HeartbeatRequest(first.sessionId())).ok());

        // Age Bob past TTL and evict
        Player bob = playerService.get(second.sessionId());
        bob.setLastSeenMillis(System.currentTimeMillis() - 120_000L);
        int evicted = playerService.evictExpired(60_000L);
        assertEquals(1, evicted);
        assertNull(playerService.get(second.sessionId()));
        assertNotNull(playerService.get(first.sessionId()));

        // Bob reconnects by name -> recovers alive civ 2!
        WorldController.JoinResult bobAgain = controller.join(new WorldController.JoinRequest("Bob"));
        assertEquals(2, bobAgain.civId());

        // Anonymous nickname never collides/hijacks in reconnectCivByName
        playerService.rememberCivBinding("匿名", 1);
        assertEquals(0, playerService.peekReconnectCivId("匿名"));
        assertEquals(0, playerService.peekReconnectCivId("   "));
    }

    @Test
    void webSocketBroadcasterDoesNotLeakCiv1PrivateMessagesToAnonymousOrExpiredSessions() throws Exception {
        PlayerService playerService = new PlayerService();
        Player civ1Player = playerService.join("King");
        civ1Player.setControlledCivId(1);

        WorldBroadcaster broadcaster = new WorldBroadcaster(new ObjectMapper(), playerService);

        WebSocketSession authWs = mockWsSession("ws-auth", civ1Player.getSessionId());
        WebSocketSession anonWs = mockWsSession("ws-anon", null);
        WebSocketSession expiredWs = mockWsSession("ws-expired", "expired-session-id");
        broadcaster.register(authWs);
        broadcaster.register(anonWs);
        broadcaster.register(expiredWs);

        // Public tick & events reach ALL sessions (including anonymous & expired)
        broadcaster.broadcastTick(10, "古典时代", false, 1);
        broadcaster.broadcastEvents(List.of(new GameEvent(1L, 10, EventType.PLAYER_COMMAND, "公共事件", 40)));
        verify(authWs, times(2)).sendMessage(any(TextMessage.class));
        verify(anonWs, times(2)).sendMessage(any(TextMessage.class));
        verify(expiredWs, times(2)).sendMessage(any(TextMessage.class));

        // Private diplomacy proposal for civ 1 -> ONLY authWs receives it
        broadcaster.sendDiplomacy(1, Map.of("civId", 2, "action", "ALLIANCE"));
        verify(authWs, times(3)).sendMessage(any(TextMessage.class));
        verify(anonWs, times(2)).sendMessage(any(TextMessage.class));
        verify(expiredWs, times(2)).sendMessage(any(TextMessage.class));

        // WORLD chat reaches ALL sessions
        ChatRoomService.ChatMessage worldMsg = new ChatRoomService.ChatMessage(
                1L, "WORLD", civ1Player.getSessionId(), "King", 1, null, "hi all", 100L);
        broadcaster.broadcastChat(worldMsg, v -> ChatRoomService.isVisibleTo(worldMsg, v, Set.of()));
        verify(authWs, times(4)).sendMessage(any(TextMessage.class));
        verify(anonWs, times(3)).sendMessage(any(TextMessage.class));
        verify(expiredWs, times(3)).sendMessage(any(TextMessage.class));

        // ALLIANCE & DIRECT chat for civ 1 -> NEVER sent to anonymous or expired sessions
        ChatRoomService.ChatMessage allyMsg = new ChatRoomService.ChatMessage(
                2L, "ALLIANCE", civ1Player.getSessionId(), "King", 1, null, "secret", 101L);
        broadcaster.broadcastChat(allyMsg, v -> ChatRoomService.isVisibleTo(allyMsg, v, Set.of()));
        ChatRoomService.ChatMessage directMsg = new ChatRoomService.ChatMessage(
                3L, "DIRECT", "other", "Spy", 2, 1, "dm", 102L);
        broadcaster.broadcastChat(directMsg, v -> ChatRoomService.isVisibleTo(directMsg, v, Set.of()));

        verify(authWs, times(6)).sendMessage(any(TextMessage.class));
        verify(anonWs, times(3)).sendMessage(any(TextMessage.class));
        verify(expiredWs, times(3)).sendMessage(any(TextMessage.class));
        verify(anonWs, never()).sendMessage(new TextMessage("")); // dummy sanity
    }

    private static WebSocketSession mockWsSession(String wsId, String playerSessionId) {
        WebSocketSession ws = mock(WebSocketSession.class);
        Map<String, Object> attrs = new HashMap<>();
        if (playerSessionId != null) {
            attrs.put(WorldBroadcaster.ATTR_SESSION_ID, playerSessionId);
        }
        when(ws.getId()).thenReturn(wsId);
        when(ws.isOpen()).thenReturn(true);
        when(ws.getAttributes()).thenReturn(attrs);
        return ws;
    }

    @Test
    void pvpWarBreaksAllianceAndProposalQueuesForTargetPlayer() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(42L));
        Civilization civ1 = new Civilization(1L, "华夏", 0, 5000L);
        Civilization civ2 = new Civilization(2L, "罗马", 0, 5000L);
        Civilization civ3 = new Civilization(3L, "波斯", 0, 4000L);
        civ1.replaceTerritory(List.of(1));
        civ2.replaceTerritory(List.of(7));
        civ3.replaceTerritory(List.of(5));
        world.restoreCivilization(civ1);
        world.restoreCivilization(civ2);
        world.restoreCivilization(civ3);

        PlayerService playerService = new PlayerService();
        Player p1 = playerService.join("P1");
        p1.setControlledCivId(1);
        Player p2 = playerService.join("P2");
        p2.setControlledCivId(2);

        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 1L, lock);
        engine.setPlayerService(playerService);
        AiNarrator mockLlm = mock(AiNarrator.class);
        ChatController chat = new ChatController(world, engine, mockLlm, new WorldMapperImpl(),
                new ObjectMapper(), playerService, lock);

        // Player 1 proposes alliance to Player 2 -> queued on civ 2
        ChatController.DiplomacyProposeResult prop = chat.proposeDiplomacy(
                new ChatController.DiplomacyProposeRequest(p1.getSessionId(), 2, "alliance"));
        assertTrue(prop.ok());
        assertEquals("ALLIANCE", chat.diplomacy(p2.getSessionId()).action());
        assertEquals(1, chat.diplomacy(p2.getSessionId()).remainingCount());

        // Player 2 accepts -> mutual alliance formed!
        ChatController.DiplomacyRespondResult resp = chat.respondDiplomacy(
                new ChatController.DiplomacyRespondRequest(p2.getSessionId(), true));
        assertTrue(resp.ok());
        assertEquals(0, resp.remainingCount());
        assertTrue(civ1.isAlliedWith(2L));
        assertTrue(civ2.isAlliedWith(1L));

        // Player 1 declares war on Player 2 -> alliance immediately broken!
        ChatController.DiplomacyProposeResult war = chat.proposeDiplomacy(
                new ChatController.DiplomacyProposeRequest(p1.getSessionId(), 2, "war"));
        assertTrue(war.ok());
        assertFalse(civ1.isAlliedWith(2L));
        assertFalse(civ2.isAlliedWith(1L));

        // AI-only civ 3 with neutral relation 0 should NOT instantly accept alliance
        ChatController.DiplomacyProposeResult aiNeutral = chat.proposeDiplomacy(
                new ChatController.DiplomacyProposeRequest(p1.getSessionId(), 3, "alliance"));
        assertFalse(aiNeutral.ok());
        assertFalse(civ1.isAlliedWith(3L));

        // After building high mutual relation and friendly stance, AI civ 3 accepts alliance deterministically without LLM
        civ3.setPersonality(Civilization.PERSONALITY_PACIFIST);
        civ1.adjustRelation(3L, 55);
        civ3.adjustRelation(1L, 55);
        ChatController.DiplomacyProposeResult aiAlly = chat.proposeDiplomacy(
                new ChatController.DiplomacyProposeRequest(p1.getSessionId(), 3, "alliance"));
        assertTrue(aiAlly.ok());
        assertTrue(civ1.isAlliedWith(3L));

        verifyNoInteractions(mockLlm);
    }

    @Test
    void chatChannelFilteringRespectsWorldAllianceAndDirectVisibility() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(42L));
        Civilization c1 = new Civilization(1L, "A国", 0, 5000L);
        Civilization c2 = new Civilization(2L, "B国", 0, 5000L);
        Civilization c3 = new Civilization(3L, "C国", 0, 5000L);
        world.restoreCivilization(c1);
        world.restoreCivilization(c2);
        world.restoreCivilization(c3);

        // c1 and c2 are allies; c3 is independent
        c1.formAlliance(2L);
        c2.formAlliance(1L);

        PlayerService playerService = new PlayerService();
        Player p1 = playerService.join("Alice");
        p1.setControlledCivId(1);
        Player p2 = playerService.join("Bob");
        p2.setControlledCivId(2);
        Player p3 = playerService.join("Eve");
        p3.setControlledCivId(3);

        ChatRoomService chatRoom = new ChatRoomService();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 1L, lock);
        ChatController chat = new ChatController(world, engine, null, new WorldMapperImpl(),
                new ObjectMapper(), playerService, lock);
        chat.setChatRoomService(chatRoom);

        // Blank rejected, over-300 truncated
        assertFalse(chat.sendChat(new ChatController.ChatSendRequest(p1.getSessionId(), "WORLD", null, "   ")).ok());
        String longText = "A".repeat(400);
        ChatController.ChatSendResult worldMsg = chat.sendChat(
                new ChatController.ChatSendRequest(p1.getSessionId(), "WORLD", null, longText));
        assertTrue(worldMsg.ok());
        assertEquals(ChatRoomService.MAX_TEXT_LENGTH, worldMsg.message().text().length());

        // Alliance msg from civ1 -> visible to civ1 & civ2, NOT civ3
        assertTrue(chat.sendChat(new ChatController.ChatSendRequest(
                p1.getSessionId(), "ALLIANCE", null, "同盟秘密")).ok());

        // Direct msg from civ1 to civ3 -> visible to civ1 & civ3, NOT civ2
        assertTrue(chat.sendChat(new ChatController.ChatSendRequest(
                p1.getSessionId(), "DIRECT", 3, "私聊C国")).ok());

        List<ChatRoomService.ChatMessage> seenBy1 = chat.listChatMessages(p1.getSessionId(), null, 50);
        List<ChatRoomService.ChatMessage> seenBy2 = chat.listChatMessages(p2.getSessionId(), null, 50);
        List<ChatRoomService.ChatMessage> seenBy3 = chat.listChatMessages(p3.getSessionId(), null, 50);

        assertEquals(3, seenBy1.size());
        assertEquals(2, seenBy2.size()); // WORLD + ALLIANCE
        assertTrue(seenBy2.stream().noneMatch(m -> "DIRECT".equals(m.channel())));
        assertEquals(2, seenBy3.size()); // WORLD + DIRECT
        assertTrue(seenBy3.stream().noneMatch(m -> "ALLIANCE".equals(m.channel())));
    }
}
