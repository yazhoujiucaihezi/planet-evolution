package com.planet.evolution.gameplay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Player;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.EvolutionEngine;
import com.planet.evolution.simulation.GameEvent;

class GameplayWave4Test {

    private record Env(WorldStateLock lock, World world, WorldMapperImpl mapper, EvolutionEngine engine,
            PlayerService players, Player p1, Civilization c1, Civilization c2, Civilization c3,
            GodCrisisVictoryService victory, ChronicleCouncilArenaService service) {}

    private Env newEnv() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(31L));
        Civilization c1 = new Civilization(1L, "华夏", 0, 10_000L);
        Civilization c2 = new Civilization(2L, "罗马<script>alert(1)</script>", 0, 8_000L);
        Civilization c3 = new Civilization(3L, "波斯", 0, 7_000L);
        c1.replaceTerritory(List.of(1));
        c2.replaceTerritory(List.of(2));
        c3.replaceTerritory(List.of(3));
        for (Civilization c : List.of(c1, c2, c3)) {
            c.setPoints(Civilization.POINT_FOOD, 50);
            c.setPoints(Civilization.POINT_PRODUCTION, 50);
            c.setPoints(Civilization.POINT_CULTURE, 50);
            world.restoreCivilization(c);
            world.exploreAround(c);
        }
        PlayerService ps = new PlayerService();
        Player p1 = ps.join("Chronicler");
        p1.setControlledCivId(1);
        WorldMapperImpl mapper = new WorldMapperImpl();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 1L, lock);
        engine.setPlayerService(ps);
        GodCrisisVictoryService victory = new GodCrisisVictoryService(lock, world, mapper, engine, ps, null);
        ChronicleCouncilArenaService service = new ChronicleCouncilArenaService(
                lock, world, mapper, engine, ps, null, victory);
        engine.setTickHooks(List.of(victory, service));
        return new Env(lock, world, mapper, engine, ps, p1, c1, c2, c3, victory, service);
    }

    @Test
    void timelineRecordsSnapshotsAtYearZeroAndEveryFiveYears() {
        Env env = newEnv();
        env.service().onTick(0);
        env.service().onTick(3);
        env.service().onTick(5);
        env.service().onTick(10);
        List<ChronicleCouncilArenaService.TimelineFrame> frames = env.service().getTimeline().frames();
        assertEquals(3, frames.size());
        assertEquals(0, frames.get(0).year());
        assertEquals(5, frames.get(1).year());
        assertEquals(10, frames.get(2).year());
        assertEquals(1, frames.get(0).regionOwners().get(1));
    }

    @Test
    void newspaperGeneratesAndExportsEscapedHtmlAndMarkdown() {
        Env env = newEnv();
        env.mapper().insertEvent(new GameEvent(5, EventType.WAR, "测试<img src=x onerror=alert(1)>事件", 80));
        ChronicleCouncilArenaService.NewspaperState np = env.service().generateNewspaper();
        assertTrue(np.ok());
        assertEquals(1, np.newspaper().issueNo());

        String md = env.service().exportChronicle("md");
        assertTrue(md.contains("星球演化通史"));
        assertTrue(md.contains("帝国公报"));

        String html = env.service().exportChronicle("html");
        assertFalse(html.contains("<script>alert(1)</script>"), "HTML export must escape civ names");
        assertFalse(html.contains("<img src=x onerror=alert(1)>"), "HTML export must escape event text");
        assertTrue(html.contains("&lt;script&gt;"));
        assertTrue(html.contains("&lt;img src=x onerror=alert(1)&gt;"));
    }

    @Test
    void councilProposeLobbyAndPassGrantsDiplomacyVictoryPoints() {
        Env env = newEnv();
        ChronicleCouncilArenaService.CouncilResult prop = env.service().proposeResolution(
                env.p1().getSessionId(), "FREE_TRADE", null);
        assertTrue(prop.ok());
        String rid = prop.resolution().id();

        // 拉拢两个 AI 都投赞成
        assertTrue(env.service().lobbyVote(env.p1().getSessionId(), rid, 2L).ok());
        assertTrue(env.service().lobbyVote(env.p1().getSessionId(), rid, 3L).ok());

        int beforeDip = env.victory().getDiplomacyPoints(1L);
        ChronicleCouncilArenaService.CouncilResult voted = env.service().voteResolution(
                env.p1().getSessionId(), rid, true);
        assertTrue(voted.ok());
        assertEquals("PASSED", voted.resolution().status());
        assertEquals(beforeDip + 25, env.victory().getDiplomacyPoints(1L));
        assertFalse(env.service().getCouncil(env.p1().getSessionId()).activePolicies().isEmpty());
    }

    @Test
    void arenaBindsValidatedPresetsTogglesSpectateAndRanksCivs() {
        Env env = newEnv();
        ChronicleCouncilArenaService.ArenaActionResult bad = env.service().bindCivModel(1L, "unknown-ai", "m");
        assertFalse(bad.ok());

        ChronicleCouncilArenaService.ArenaActionResult bound = env.service().bindCivModel(
                1L, "deepseek", "deepseek-chat");
        assertTrue(bound.ok());
        assertEquals("deepseek", bound.arena().leaderboard().get(0).provider());

        ChronicleCouncilArenaService.ArenaActionResult spec = env.service().toggleSpectate(true);
        assertTrue(spec.ok());
        assertTrue(spec.arena().spectateMode());
        assertEquals(3, spec.arena().leaderboard().size());
    }
}
