package com.planet.evolution.gameplay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Player;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;

class GameplayWave1Test {

    private record Env(WorldStateLock lock, World world, WorldMapperImpl mapper, EvolutionEngine engine,
            PlayerService players, Player p1, Civilization c1, Civilization c2, Civilization c3,
            DiplomacyIntrigueService intrigue, CreationForgeService forge) {}

    private Env newEnv() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(42L));
        Civilization c1 = new Civilization(1L, "华夏", 0, 10_000L);
        Civilization c2 = new Civilization(2L, "罗马", 0, 8_000L);
        Civilization c3 = new Civilization(3L, "波斯", 0, 7_000L);
        c1.replaceTerritory(List.of(1)); // 东亚
        c2.replaceTerritory(List.of(2, 6)); // 东南亚、北亚（与东亚接壤）
        c3.replaceTerritory(List.of(3)); // 南亚
        for (Civilization c : List.of(c1, c2, c3)) {
            c.setPoints(Civilization.POINT_PRODUCTION, 100);
            c.setPoints(Civilization.POINT_SCIENCE, 100);
            c.setPoints(Civilization.POINT_CULTURE, 100);
            world.restoreCivilization(c);
            world.exploreAround(c);
        }
        PlayerService ps = new PlayerService();
        Player p1 = ps.join("Emperor");
        p1.setControlledCivId(1);
        WorldMapperImpl mapper = new WorldMapperImpl();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 1L, lock);
        engine.setPlayerService(ps);
        DiplomacyIntrigueService intrigue = new DiplomacyIntrigueService(lock, world, mapper, engine, ps, null);
        CreationForgeService forge = new CreationForgeService(lock, world, mapper, engine, ps, null, intrigue);
        engine.setTickHooks(List.of(intrigue, forge));
        return new Env(lock, world, mapper, engine, ps, p1, c1, c2, c3, intrigue, forge);
    }

    @Test
    void negotiateAndSignCessionTransfersBorderRegion() {
        Env env = newEnv();
        DiplomacyIntrigueService.NegotiateResult neg = env.intrigue().negotiate(
                env.p1().getSessionId(), 2L, "限期割地让出边境，否则开战");
        assertTrue(neg.ok());
        assertNotNull(neg.offer());
        assertEquals("CESSION", neg.offer().type());
        int regionId = neg.offer().regionId();

        DiplomacyIntrigueService.TreatySignResult signed = env.intrigue().signTreaty(
                env.p1().getSessionId(), neg.offer().offerId());
        assertTrue(signed.ok());
        assertEquals(1, env.world().getRegionMap().get(regionId).getOwnerCivId());
        assertTrue(env.c1().getTerritory().contains(regionId));
    }

    @Test
    void diaryIsLockedUntilIntelThresholdThenUnlocksAndEspionageWorks() {
        Env env = newEnv();
        env.intrigue().onTick(20); // generate periodic diaries

        DiplomacyIntrigueService.DiaryResult locked = env.intrigue().getDiary(env.p1().getSessionId(), 2L);
        assertFalse(locked.ok());
        assertTrue(locked.locked());

        // Run espionage until intel >= 30 (each mission grants +25 on success or +10 on failure)
        for (int i = 0; i < 4; i++) {
            DiplomacyIntrigueService.EspionageResult spy = env.intrigue().runEspionage(
                    env.p1().getSessionId(), 2L, "GATHER_INTEL", null, null);
            assertTrue(spy.ok());
        }
        DiplomacyIntrigueService.DiaryResult unlocked = env.intrigue().getDiary(env.p1().getSessionId(), 2L);
        assertTrue(unlocked.ok());
        assertFalse(unlocked.locked());
        assertFalse(unlocked.entries().isEmpty());

        // Exercise remaining mission types cleanly (valid execution without crashing)
        for (String m : List.of("STEAL_TECH", "INCITE_REVOLT", "ASSASSINATE", "SOW_DISCORD", "SABOTAGE_RESOURCE")) {
            DiplomacyIntrigueService.EspionageResult res = env.intrigue().runEspionage(
                    env.p1().getSessionId(), 2L, m, 2, 3L);
            assertTrue(res.ok(), "Mission " + m + " failed validation: " + res.message());
        }
    }

    @Test
    void secretPactTriggersBackstabOnPlayerAttack() {
        Env env = newEnv();
        DiplomacyIntrigueService.PactResult pact = env.intrigue().formSecretPact(env.p1().getSessionId(), 3L, 2L);
        assertTrue(pact.ok());
        long before = env.c2().getPopulation();
        String note = env.intrigue().onPlayerAttack(1L, 2L);
        assertNotNull(note);
        assertTrue(note.contains("背刺"));
        assertTrue(env.c2().getPopulation() < before);
        assertEquals(null, env.intrigue().onPlayerAttack(1L, 2L), "Pact must trigger only once");
    }

    @Test
    void wonderProvidesDefenseAndTickBonusAndDoctrineSpreads() {
        Env env = newEnv();
        int beforeFood = env.c1().getPoints(Civilization.POINT_FOOD);
        CreationForgeService.ForgeWonderResult wr = env.forge().forgeWonder(
                env.p1().getSessionId(), 1, "万里长城", "巍峨要塞城墙兼农田");
        assertTrue(wr.ok());
        assertTrue(env.forge().wonderDefenseBonus(1) >= 15);

        CreationForgeService.ForgeDoctrineResult dr = env.forge().forgeDoctrine(
                env.p1().getSessionId(), "RELIGION", "商道教", "崇尚通商与学术");
        assertTrue(dr.ok());

        for (int y = 1; y <= 10; y++) env.forge().onTick(y);
        assertTrue(env.c1().getPoints(Civilization.POINT_FOOD) >= beforeFood);
        assertTrue(dr.doctrine().followers().getOrDefault(2L, 0) > 0, "Doctrine should spread to bordering civ 2");
    }

    @Test
    void customUnitEnforcesEraGateAndAppliesCombatBonuses() {
        Env env = newEnv();
        env.c1().setTechLevel(100); // 蒙昧/石器/农业 era (< 8)
        CreationForgeService.ForgeUnitResult denied = env.forge().forgeUnit(
                env.p1().getSessionId(), "轨道激光机甲", "发射核导弹的星际战士");
        assertFalse(denied.ok());
        assertTrue(denied.message().contains("蒸汽"));

        env.c1().setTechLevel(3000); // 蒸汽时代 (>= 8)
        CreationForgeService.ForgeUnitResult ok = env.forge().forgeUnit(
                env.p1().getSessionId(), "山地飞骑", "擅长山地突袭的无视行军损耗精锐");
        assertTrue(ok.ok());
        Region mountain = env.world().getRegionMap().get(4);
        assertTrue(env.forge().customAttackMultiplier(1L, mountain) > 1.0);
        assertTrue(env.forge().ignoresMoveAttrition(1L, mountain));
    }
}
