package com.planet.evolution.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.ai.AiNarrator;
import com.planet.evolution.api.ChatController;
import com.planet.evolution.api.WorldController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.dto.RegionView;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Player;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.service.impl.WorldServiceImpl;

class MultiplayerIsolationTest {

    @Test
    void twoPlayersResearchIndependentlyWithSeparateTechPoints() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(42L));
        Civilization civ1 = new Civilization(1L, "华夏", 0, 5000L);
        civ1.replaceTerritory(List.of(1));
        Civilization civ2 = new Civilization(2L, "罗马", 0, 5000L);
        civ2.replaceTerritory(List.of(7));
        world.restoreCivilization(civ1);
        world.restoreCivilization(civ2);
        world.exploreAround(civ1);
        world.exploreAround(civ2);

        civ1.setPoints(Civilization.POINT_PRODUCTION, 100);
        civ2.setPoints(Civilization.POINT_PRODUCTION, 5); // too poor for mil_bronze (cost 10)

        PlayerService playerService = new PlayerService();
        Player p1 = playerService.join("玩家A");
        p1.setControlledCivId(1);
        Player p2 = playerService.join("玩家B");
        p2.setControlledCivId(2);

        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 100L, lock);
        engine.setPlayerService(playerService);
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldController controller = new WorldController(null, null, world, engine, null, mapper,
                playerService, null, lock);

        // Unlock root tech for both
        TechTree.unlock(civ1, TechTree.getById("basic_fire"));
        TechTree.unlock(civ2, TechTree.getById("basic_fire"));

        // Player A researches mil_bronze -> succeeds and deducts only civ1's points
        WorldController.ResearchResult resA = controller.research(
                new WorldController.ResearchRequest("mil_bronze", p1.getSessionId()), null);
        assertNull(resA.error(), "Expected A research to succeed: " + resA.error());
        assertTrue(civ1.hasUnlockedTech("mil_bronze"));
        assertEquals(90, civ1.getPoints(Civilization.POINT_PRODUCTION));
        assertFalse(civ2.hasUnlockedTech("mil_bronze"));
        assertEquals(5, civ2.getPoints(Civilization.POINT_PRODUCTION));

        // Player B tries same tech -> fails due to insufficient points on civ2
        WorldController.ResearchResult resB = controller.research(
                new WorldController.ResearchRequest("mil_bronze", p2.getSessionId()), null);
        assertNotNull(resB.error());
        assertFalse(civ2.hasUnlockedTech("mil_bronze"));

        // Tech tree views reflect each caller's own state
        WorldController.TechTreeResponse treeA = controller.getTechTree(p1.getSessionId());
        WorldController.TechTreeResponse treeB = controller.getTechTree(p2.getSessionId());
        assertTrue(treeA.playerUnlocked().contains("mil_bronze"));
        assertFalse(treeB.playerUnlocked().contains("mil_bronze"));
        assertEquals(90, treeA.playerPoints().get(Civilization.POINT_PRODUCTION));
        assertEquals(5, treeB.playerPoints().get(Civilization.POINT_PRODUCTION));
    }

    @Test
    void perCivFogOfWarIsIsolatedUntilAllied() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(42L));
        Civilization civ1 = new Civilization(1L, "东土", 0, 5000L);
        civ1.replaceTerritory(List.of(1)); // 东亚
        Civilization civ2 = new Civilization(2L, "南境", 0, 5000L);
        civ2.replaceTerritory(List.of(24)); // 南美南部 (far away)
        world.restoreCivilization(civ1);
        world.restoreCivilization(civ2);
        world.exploreAround(civ1);
        world.exploreAround(civ2);

        PlayerService playerService = new PlayerService();
        Player p1 = playerService.join("A");
        p1.setControlledCivId(1);
        Player p2 = playerService.join("B");
        p2.setControlledCivId(2);

        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 100L, lock);
        engine.setPlayerService(playerService);
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldController controller = new WorldController(
                new WorldServiceImpl(world, engine, mapper, null, lock),
                null, world, engine, null, mapper, playerService, null, lock);

        // Civ1 explicitly explores remote region 26 (新西兰), not adjacent to 1 or 24
        civ1.markExplored(26);
        assertTrue(isRegionExplored(controller.getRegions(p1.getSessionId()), 26));
        assertFalse(isRegionExplored(controller.getRegions(p2.getSessionId()), 26),
                "Non-allied civ2 must NOT see region 26 explored by civ1");

        // Detail endpoint also respects caller's Fog of War
        assertTrue(controller.getRegionDetail(26, p1.getSessionId()).explored());
        assertFalse(controller.getRegionDetail(26, p2.getSessionId()).explored());

        // Form mutual alliance -> vision is now shared!
        civ1.formAlliance(2L);
        civ2.formAlliance(1L);
        assertTrue(isRegionExplored(controller.getRegions(p2.getSessionId()), 26),
                "Allied civ2 MUST see region 26 explored by civ1");
        assertTrue(controller.getRegionDetail(26, p2.getSessionId()).explored());
    }

    @Test
    void perCivDiplomacyQueuesResolveDeterministicallyWithoutLlm() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(42L));
        Civilization civ1 = new Civilization(1L, "A国", 0, 5000L);
        Civilization civ2 = new Civilization(2L, "B国", 0, 5000L);
        Civilization envoy3 = new Civilization(3L, "C国", 0, 3000L);
        civ1.replaceTerritory(List.of(1));
        civ2.replaceTerritory(List.of(7));
        envoy3.replaceTerritory(List.of(2));
        world.restoreCivilization(civ1);
        world.restoreCivilization(civ2);
        world.restoreCivilization(envoy3);

        PlayerService playerService = new PlayerService();
        Player p1 = playerService.join("Player1");
        p1.setControlledCivId(1);
        Player p2 = playerService.join("Player2");
        p2.setControlledCivId(2);

        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 100L, lock);
        engine.setPlayerService(playerService);
        AiNarrator mockLlm = mock(AiNarrator.class);
        ChatController chat = new ChatController(world, engine, mockLlm, new WorldMapperImpl(),
                new ObjectMapper(), playerService, lock);

        // Enqueue 2 proposals for civ1, 1 proposal for civ2
        engine.enqueueDiplomacy(1, new EvolutionEngine.PendingDiplomacy(
                3L, "C国", "ALLIANCE", "结盟", "请求结盟", "C国请求结盟", 10));
        engine.enqueueDiplomacy(1, new EvolutionEngine.PendingDiplomacy(
                2L, "B国", "TRADE", "通商", "请求通商", "B国请求通商", 11));
        engine.enqueueDiplomacy(2, new EvolutionEngine.PendingDiplomacy(
                3L, "C国", "GIFT", "送礼", "送来礼物", "C国送来礼物", 12));

        assertEquals("ALLIANCE", chat.diplomacy(p1.getSessionId()).action());
        assertEquals("GIFT", chat.diplomacy(p2.getSessionId()).action());

        // Player 1 accepts head (ALLIANCE with civ3) -> remaining 1 on civ1, civ2 untouched
        ChatController.DiplomacyRespondResult resp = chat.respondDiplomacy(
                new ChatController.DiplomacyRespondRequest(p1.getSessionId(), true));
        assertTrue(resp.ok());
        assertEquals(1, resp.remainingCount());
        assertTrue(civ1.isAlliedWith(3L));
        assertTrue(envoy3.isAlliedWith(1L));
        assertEquals("TRADE", chat.diplomacy(p1.getSessionId()).action());
        assertEquals("GIFT", chat.diplomacy(p2.getSessionId()).action());

        // Player 2 rejects GIFT -> civ2 queue now empty, civ1 queue still has TRADE
        ChatController.DiplomacyRespondResult resp2 = chat.respondDiplomacy(
                new ChatController.DiplomacyRespondRequest(p2.getSessionId(), false));
        assertTrue(resp2.ok());
        assertEquals(0, resp2.remainingCount());
        assertFalse(chat.diplomacy(p2.getSessionId()).pending());
        assertTrue(chat.diplomacy(p1.getSessionId()).pending());

        // ZERO LLM calls were made!
        verifyNoInteractions(mockLlm);
    }

    @Test
    void aiExclusionAndPlayerControlledCivIdsCoverAllPlayers() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(42L));
        for (int i = 1; i <= 4; i++) {
            Civilization c = new Civilization(i, "国" + i, 0, 5000L);
            c.replaceTerritory(List.of(i));
            world.restoreCivilization(c);
        }

        PlayerService playerService = new PlayerService();
        // No players yet -> fallback {1}
        assertEquals(Set.of(1), playerService.getControlledCivIds());

        Player p1 = playerService.join("A");
        p1.setControlledCivId(1);
        Player p2 = playerService.join("B");
        p2.setControlledCivId(3);
        assertEquals(Set.of(1, 3), playerService.getControlledCivIds());

        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 100L, lock);
        engine.setPlayerService(playerService);
        assertTrue(engine.isPlayerControlledCiv(1));
        assertFalse(engine.isPlayerControlledCiv(2));
        assertTrue(engine.isPlayerControlledCiv(3));
        assertFalse(engine.isPlayerControlledCiv(4));

        // Active research mode must skip BOTH player-controlled civs 1 & 3
        engine.setResearchMode(EvolutionEngine.RESEARCH_MODE_ACTIVE);
        for (int i = 1; i <= 4; i++) {
            Civilization c = world.findCivilization(i);
            for (String type : Civilization.POINT_TYPES) {
                c.setPoints(type, 100);
            }
        }
        engine.tick();
        assertTrue(world.findCivilization(1).getUnlockedTechs().isEmpty(), "Player civ 1 should skip auto-research");
        assertTrue(world.findCivilization(3).getUnlockedTechs().isEmpty(), "Player civ 3 should skip auto-research");
        assertFalse(world.findCivilization(2).getUnlockedTechs().isEmpty(), "AI civ 2 should auto-research");
        assertFalse(world.findCivilization(4).getUnlockedTechs().isEmpty(), "AI civ 4 should auto-research");
    }

    private static boolean isRegionExplored(List<RegionView> regions, int regionId) {
        return regions.stream().filter(r -> r.id() == regionId).findFirst().orElseThrow().explored();
    }
}
