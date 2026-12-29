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
import com.planet.evolution.simulation.EvolutionEngine;

class GameplayWave3Test {

    private record Env(WorldStateLock lock, World world, WorldMapperImpl mapper, EvolutionEngine engine,
            PlayerService players, Player p1, Civilization c1, Civilization c2,
            GodCrisisVictoryService service) {}

    private Env newEnv() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(19L));
        Civilization c1 = new Civilization(1L, "华夏", 0, 10_000L);
        Civilization c2 = new Civilization(2L, "罗马", 0, 8_000L);
        c1.replaceTerritory(List.of(1, 5)); // 东亚、西亚(desert)
        c2.replaceTerritory(List.of(2)); // 东南亚
        for (Civilization c : List.of(c1, c2)) {
            c.setPoints(Civilization.POINT_FOOD, 50);
            c.setPoints(Civilization.POINT_PRODUCTION, 50);
            c.setPoints(Civilization.POINT_SCIENCE, 50);
            c.setPoints(Civilization.POINT_CULTURE, 50);
            world.restoreCivilization(c);
            world.exploreAround(c);
        }
        PlayerService ps = new PlayerService();
        Player p1 = ps.join("Creator");
        p1.setControlledCivId(1);
        WorldMapperImpl mapper = new WorldMapperImpl();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 1L, lock);
        engine.setPlayerService(ps);
        GodCrisisVictoryService service = new GodCrisisVictoryService(lock, world, mapper, engine, ps, null);
        engine.setTickHooks(List.of(service));
        return new Env(lock, world, mapper, engine, ps, p1, c1, c2, service);
    }

    @Test
    void godModeTogglesAndMiraclesModifyWorldState() {
        Env env = newEnv();
        assertFalse(env.service().getGodState(env.p1().getSessionId()).enabled());
        assertTrue(env.service().toggleGodMode(env.p1().getSessionId(), true).enabled());

        // TERRAFORM 沙漠 -> 平原，肥力 95
        assertEquals("desert", env.world().getRegionMap().get(5).getTerrain());
        GodCrisisVictoryService.MiracleResult tf = env.service().castMiracle(
                env.p1().getSessionId(), "TERRAFORM", 5, null);
        assertTrue(tf.ok());
        assertEquals("plains", env.world().getRegionMap().get(5).getTerrain());
        assertEquals(95, env.world().getRegionMap().get(5).getFertility());

        // METEOR 打击罗马
        long popBefore = env.c2().getPopulation();
        GodCrisisVictoryService.MiracleResult mt = env.service().castMiracle(
                env.p1().getSessionId(), "METEOR", 2, 2L);
        assertTrue(mt.ok());
        assertTrue(env.c2().getPopulation() < popBefore);
        assertTrue(env.c2().getUnrest() > 0);

        // DREAM_TECH 华夏科技 +200
        int techBefore = env.c1().getTechLevel();
        GodCrisisVictoryService.MiracleResult dt = env.service().castMiracle(
                env.p1().getSessionId(), "DREAM_TECH", 1, 1L);
        assertTrue(dt.ok());
        assertEquals(techBefore + 200, env.c1().getTechLevel());
        assertEquals(3, env.service().getGodState(env.p1().getSessionId()).miracleCount());
    }

    @Test
    void crisesTriggerAndAlienCoalitionOrBetrayalWork() {
        Env env = newEnv();
        // 小冰河期
        GodCrisisVictoryService.CrisisActionResult ice = env.service().triggerCrisis(env.p1().getSessionId(), "ICE_AGE");
        assertTrue(ice.ok());
        assertEquals(20, ice.crisis().remainingYears());

        // 智械叛乱生成「智械觉醒体」
        GodCrisisVictoryService.CrisisActionResult reb = env.service().triggerCrisis(env.p1().getSessionId(), "AI_REBELLION");
        assertTrue(reb.ok());
        assertTrue(env.world().getCivilizations().stream().anyMatch(c -> "智械觉醒体".equals(c.getName())));

        // 外星入侵 -> 投靠外星人 + 联合抗敌
        GodCrisisVictoryService.CrisisActionResult alien = env.service().triggerCrisis(env.p1().getSessionId(), "ALIEN_INVASION");
        assertTrue(alien.ok());
        assertTrue(alien.crisis().active());

        int techBefore = env.c1().getTechLevel();
        GodCrisisVictoryService.CrisisActionResult betray = env.service().respondCrisis(env.p1().getSessionId(), "BETRAY_HUMANITY");
        assertTrue(betray.ok());
        assertTrue(betray.crisis().betrayedHumanity());
        assertEquals(techBefore + 400, env.c1().getTechLevel());
        assertTrue(env.c1().getUnrest() >= 40);

        // 联合抗敌三次击退 (40 + 40 + 40 >= 100)
        env.service().respondCrisis(env.p1().getSessionId(), "JOIN_COALITION");
        env.service().respondCrisis(env.p1().getSessionId(), "JOIN_COALITION");
        GodCrisisVictoryService.CrisisActionResult cleared = env.service().respondCrisis(env.p1().getSessionId(), "JOIN_COALITION");
        assertTrue(cleared.ok());
        assertFalse(cleared.crisis().active());
    }

    @Test
    void victoryTracksAndColonyShipLaunchWork() {
        Env env = newEnv();
        env.service().addDiplomacyPoints(1L, 60);
        GodCrisisVictoryService.VictoryState vs = env.service().getVictoryState(env.p1().getSessionId());
        assertEquals(4, vs.tracks().size());
        assertFalse(vs.won());
        assertEquals(60, vs.tracks().stream().filter(t -> "DIPLOMACY".equals(t.type())).findFirst().orElseThrow().progress());

        // 科技不足时殖民船应被拒绝
        GodCrisisVictoryService.ColonyShipResult denied = env.service().launchColonyShip(env.p1().getSessionId());
        assertFalse(denied.ok());

        // 达标后（星际时代 >= 10000）成功发射殖民船并达成科技胜利
        env.c1().setTechLevel(10200);
        GodCrisisVictoryService.ColonyShipResult ok = env.service().launchColonyShip(env.p1().getSessionId());
        assertTrue(ok.ok());
        assertTrue(ok.victory().won());
        assertTrue(ok.victory().colonyShipLaunched());
        assertEquals("SCIENCE", ok.victory().victoryType());
    }
}
