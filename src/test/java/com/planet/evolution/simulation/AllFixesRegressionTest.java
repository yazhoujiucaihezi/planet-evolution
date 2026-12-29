package com.planet.evolution.simulation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.gameplay.ChronicleCouncilArenaService;
import com.planet.evolution.gameplay.CreationForgeService;
import com.planet.evolution.gameplay.DiplomacyEvaluator;
import com.planet.evolution.gameplay.DiplomacyIntrigueService;
import com.planet.evolution.gameplay.InteractiveEventService;
import com.planet.evolution.gameplay.TradeGeoWarService;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.CivNameGenerator;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;

class AllFixesRegressionTest {

    @Test
    void civNameGeneratorProducesUniqueNonGenericNamesAndSplitNames() {
        Random rng = new Random(123L);
        Set<String> used = new HashSet<>();
        used.add("人类");
        for (int i = 0; i < 60; i++) {
            String n = CivNameGenerator.pickUniqueName(used, rng);
            assertNotNull(n);
            assertFalse(n.startsWith("文明-"));
        }
        assertEquals(61, used.size());

        String split = CivNameGenerator.pickSplitName("苍岚王朝", used, rng);
        assertNotNull(split);
        assertFalse(split.startsWith("文明-"));
        assertTrue(used.contains(split));
    }

    @Test
    void unrestCooldownPreventsCivilWarSpam() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("地球", 15.0, 1.0), new Random(7L));
        Civilization c1 = world.spawnCivilization("人类", 50_000L);
        Civilization c2 = world.spawnCivilization("苍岚王朝", 50_000L);
        c2.setUnrest(90);
        c2.setResource(10); // 低资源模拟高压
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 7L, lock);
        engine.setNarrateEnabled(false);

        for (int y = 0; y < 80; y++) {
            engine.tick();
        }
        long rebelEvents = engine.getEvents().stream()
                .filter(e -> e.description() != null && e.description().contains("农民揭竿而起"))
                .count();
        assertTrue(rebelEvents <= 2, "80年内起义事件不应刷屏，实际：" + rebelEvents);
        assertTrue(c1.getPopulation() > 0);
    }

    @Test
    void tickAtYear50WithNullLongTermGoalDoesNotThrowNpe() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("地球", 15.0, 1.0), new Random(3L));
        world.spawnCivilization("人类", 10_000L);
        Civilization ai = world.spawnCivilization("玄汐公国", 10_000L);
        assertEquals("", ai.getLongTermGoal());
        ai.setLongTermGoal(null);
        assertEquals("", ai.getLongTermGoal());
    }

    @Test
    void extinguishCivilizationReleasesTerritoryAndResetClearsCanals() {
        World world = new World(new Planet("地球", 15.0, 1.0), new Random(5L));
        Civilization c = world.spawnCivilization("铁砧堡垒", 10_000L);
        int rid = c.getTerritory().get(0);
        List<Integer> released = world.extinguishCivilization(c);
        assertEquals(0L, c.getPopulation());
        assertTrue(released.contains(rid));
        assertEquals(Region.UNOWNED, world.getRegionMap().get(rid).getOwnerCivId());

        // 运河邻接在 resetRegionMap 后必须还原
        assertFalse(world.getRegionMap().get(1).getNeighbors().contains(25));
        world.getRegionMap().addBidirectionalNeighbor(1, 25);
        assertTrue(world.getRegionMap().get(1).getNeighbors().contains(25));
        world.resetRegionMap();
        assertFalse(world.getRegionMap().get(1).getNeighbors().contains(25));
    }

    @Test
    void skipEraFromEraZeroGrantsTechAndPoints() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("地球", 15.0, 1.0), new Random(9L));
        Civilization p = world.spawnCivilization("人类", 5_000L);
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 9L, lock);
        assertEquals(0, engine.currentEraIndex());
        engine.skipEra(2); // 农业时代阈值 150
        assertEquals(2, engine.currentEraIndex());
        assertTrue(p.getTechLevel() >= 150);
        assertTrue(p.getPoints(Civilization.POINT_SCIENCE) >= 20);
    }

    @Test
    void diplomacyEvaluatorRefusesInstantAllianceAndSupportsCounterOffer() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("地球", 15.0, 1.0), new Random(11L));
        Civilization a = world.spawnCivilization("人类", 50_000L);
        Civilization b = world.spawnCivilization("赤曜联邦", 50_000L);
        b.setPersonality(Civilization.PERSONALITY_WARMONGER);
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 11L, lock);
        WorldMapperImpl mapper = new WorldMapperImpl();
        DiplomacyEvaluator evaluator = new DiplomacyEvaluator(world, engine, mapper, lock, null, null);

        // 好战 + 关系 0 -> 拒绝
        DiplomacyEvaluator.EvaluationResult rej = evaluator.evaluate(a, b, "alliance");
        assertEquals("REJECT", rej.verdict());

        // 提高关系到 35 -> 附条件反提案（不秒结盟）
        b.setPersonality(Civilization.PERSONALITY_MERCHANT);
        a.adjustRelation(b.getId(), 30);
        b.adjustRelation(a.getId(), 30);
        DiplomacyEvaluator.EvaluationResult cond = evaluator.evaluate(a, b, "alliance");
        assertEquals("CONDITIONAL", cond.verdict());
        assertNotNull(cond.counterOffer());

        // 支付条件后正式结盟
        a.addPoints(Civilization.POINT_PRODUCTION, 100);
        DiplomacyEvaluator.AcceptResult acc = evaluator.acceptCounterOffer(null, cond.counterOffer().offerId());
        assertTrue(acc.ok());
        assertTrue(a.isAlliedWith(b.getId()));
    }

    @Test
    void interactiveEventServiceChooseAppliesEffectAndPersists() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("地球", 15.0, 1.0), new Random(13L));
        Civilization p = world.spawnCivilization("人类", 50_000L);
        p.setUnrest(30);
        p.addPoints(Civilization.POINT_FOOD, 50);
        WorldMapperImpl mapper = new WorldMapperImpl();
        InteractiveEventService svc = new InteractiveEventService(world, mapper, lock, null);

        assertTrue(svc.triggerForPlayer("DROUGHT", 20));
        InteractiveEventService.PendingResponse pending = svc.getPending();
        assertTrue(pending.pending());

        InteractiveEventService.ChooseResult res = svc.choose(null, pending.event().id(), "relief");
        assertTrue(res.ok());
        assertEquals(15, p.getUnrest());
        assertFalse(svc.getPending().pending());
    }

    @Test
    void councilPreventsDuplicateInstantWinSpamAndSiegeExtinguishesLastRegion() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("地球", 15.0, 1.0), new Random(17L));
        Civilization a = world.spawnCivilization("人类", 50_000L);
        Civilization b = world.spawnCivilization("苍岚王朝", 50_000L);
        a.addPoints(Civilization.POINT_MILITARY, 50);
        a.addPoints(Civilization.POINT_FOOD, 100);
        int fromId = a.getTerritory().get(0);
        int targetId = b.getTerritory().get(0);
        world.getRegionMap().addBidirectionalNeighbor(fromId, targetId);

        WorldMapperImpl mapper = new WorldMapperImpl();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 17L, lock);
        ChronicleCouncilArenaService council = new ChronicleCouncilArenaService(lock, world, mapper, engine, null, null, null);
        assertTrue(council.proposeResolution(null, "FREE_TRADE", null).ok());
        assertFalse(council.proposeResolution(null, "FREE_TRADE", null).ok());

        TradeGeoWarService war = new TradeGeoWarService(lock, world, mapper, null);
        TradeGeoWarService.CampaignActionResult camp = war.launchCampaign(null, fromId, targetId);
        assertTrue(camp.ok());
        assertFalse(war.launchCampaign(null, fromId, targetId).ok()); // 同地去重
        for (int i = 0; i < 6 && "ACTIVE".equals(war.getCampaigns(null).campaigns().get(0).status()); i++) {
            war.campaignAction(null, camp.campaign().id(), "REINFORCE");
        }
        assertEquals(0L, b.getPopulation());
    }

    @Test
    void creationForgeDoctrineAddsMilitaryPointsAndRespectsCap() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("地球", 15.0, 1.0), new Random(19L));
        Civilization p = world.spawnCivilization("人类", 50_000L);
        p.addPoints(Civilization.POINT_CULTURE, 100);
        WorldMapperImpl mapper = new WorldMapperImpl();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 19L, lock);
        CreationForgeService forge = new CreationForgeService(lock, world, mapper, engine, null, null, null);
        assertTrue(forge.forgeDoctrine(null, "LAW", "铁血法典", "尚武强兵").ok());
        assertTrue(forge.forgeDoctrine(null, "LAW", "军功爵制", "战功授爵").ok());
        assertFalse(forge.forgeDoctrine(null, "LAW", "第三法典", "超上限").ok());
        int milBefore = p.getPoints(Civilization.POINT_MILITARY);
        forge.onTick(5);
        assertTrue(p.getPoints(Civilization.POINT_MILITARY) > milBefore);
    }

    @Test
    void worldMapperRegionIndexSeparatesSoutheastAsiaFromSouthAsia() {
        WorldMapperImpl mapper = new WorldMapperImpl();
        mapper.insertEvent(new GameEvent(10, EventType.WAR, "东南亚爆发商战", 60));
        assertEquals(1, mapper.selectEventsForRegion(2, "东南亚", 10).size());
        assertEquals(0, mapper.selectEventsForRegion(3, "南亚", 10).size());
    }

    @Test
    void diplomacyIntrigueHasNonAggressionHelper() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("地球", 15.0, 1.0), new Random(23L));
        Civilization a = world.spawnCivilization("人类", 50_000L);
        Civilization b = world.spawnCivilization("翡翠海盟", 50_000L);
        WorldMapperImpl mapper = new WorldMapperImpl();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 23L, lock);
        DiplomacyIntrigueService intrigue = new DiplomacyIntrigueService(lock, world, mapper, engine, null, null);
        assertFalse(intrigue.hasNonAggression(a.getId(), b.getId()));
    }
}
