package com.planet.evolution.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.gameplay.DiplomacyEvaluator;
import com.planet.evolution.gameplay.DiplomacyIntrigueService;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Memory;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.SaveService;

class AiStrategistTest {

    private final ObjectMapper om = new ObjectMapper();

    private record Fixture(World world, EvolutionEngine engine, WorldMapperImpl mapper,
            WorldStateLock lock, DiplomacyIntrigueService intrigue, AiStrategist strategist) {}

    private Fixture createFixture() {
        World world = new World(new Planet("地球", 15.0, 1.0), new Random(42L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 42L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);
        DiplomacyIntrigueService intrigue = new DiplomacyIntrigueService(lock, world, mapper, engine, null, null);
        engine.setIntrigueService(intrigue);
        AiStrategist strategist = new AiStrategist();
        engine.setAiStrategist(strategist);
        world.spawnCivilization("人类", 5000L);
        return new Fixture(world, engine, mapper, lock, intrigue, strategist);
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Exception e) {
            throw new IllegalStateException("注入字段失败: " + name, e);
        }
    }

    private void assignBorderPair(World world, Civilization a, Civilization b) {
        Region r1 = world.getRegionMap().get(1);
        int neighborId = r1.getNeighbors().get(0);
        Region r2 = world.getRegionMap().get(neighborId);
        // 清空其他归属便于精准测试
        for (Civilization c : world.getCivilizations()) {
            for (Integer rid : List.copyOf(c.getTerritory())) {
                Region rr = world.getRegionMap().get(rid);
                if (rr != null) rr.setOwnerCivId(Region.UNOWNED);
                c.removeRegion(rid);
            }
        }
        r1.setOwnerCivId((int) a.getId());
        a.addRegion(r1.getId());
        r2.setOwnerCivId((int) b.getId());
        b.addRegion(r2.getId());
    }

    @Test
    void geopoliticalBriefDetectsBordersCommonEnemyAndLegalTargets() {
        Fixture f = createFixture();
        Civilization a = new Civilization(1, "苍岚王朝", 0, 5000);
        Civilization b = new Civilization(2, "赤曜联邦", 0, 4000);
        Civilization c = new Civilization(3, "玄汐公国", 0, 3000);
        Civilization d = new Civilization(4, "远洋商盟", 0, 2000);
        f.world().clearCivilizations();
        f.world().restoreCivilization(a);
        f.world().restoreCivilization(b);
        f.world().restoreCivilization(c);
        f.world().restoreCivilization(d);

        // A 与 B 接壤，D 不接壤；A 和 B 共同痛恨 C
        assignBorderPair(f.world(), a, b);
        Region rFar = f.world().getRegionMap().get(28);
        rFar.setOwnerCivId((int) d.getId());
        d.addRegion(rFar.getId());
        a.adjustRelation(c.getId(), -40);
        b.adjustRelation(c.getId(), -35);
        a.adjustRelation(b.getId(), 10);

        AiStrategist.GeopoliticalBrief brief = f.strategist().buildBrief(f.world(), a, 1, f.intrigue(), null);

        assertTrue(brief.legalAttackIds().contains(b.getId()), "接壤文明应出现在 legalAttackIds");
        assertFalse(brief.legalAttackIds().contains(d.getId()), "不接壤远方文明不应出现在 legalAttackIds");
        assertTrue(brief.legalAllyIds().contains(b.getId()), "关系正常且无冲突的文明应出现在 legalAllyIds");
        assertTrue(brief.potentialAllies().contains(b.getName()), "敌人的敌人应被推导为潜在盟友");
        assertTrue(brief.potentialEnemies().contains(c.getName()), "直系敌国应出现在潜在敌人");
        assertTrue(brief.neighbors().stream()
                .anyMatch(n -> n.civId() == b.getId() && c.getName().equals(n.commonEnemyName())),
                "NeighborIntel 应标出共同敌国");
    }

    @Test
    void secretaryBlocksNonBorderAttackAndPillarCrisisAndConflictingAlliance() throws Exception {
        Fixture f = createFixture();
        Civilization actor = new Civilization(2, "玄汐公国", 0, 4000);
        Civilization border = new Civilization(3, "赤曜联邦", 0, 3000);
        Civilization far = new Civilization(4, "远洋商盟", 0, 3000);
        Civilization ally = new Civilization(5, "霜羽氏族", 0, 3000);
        f.world().clearCivilizations();
        f.world().restoreCivilization(actor);
        f.world().restoreCivilization(border);
        f.world().restoreCivilization(far);
        f.world().restoreCivilization(ally);
        assignBorderPair(f.world(), actor, border);
        Region rFar = f.world().getRegionMap().get(28);
        rFar.setOwnerCivId((int) far.getId());
        far.addRegion(rFar.getId());

        // 1. 不接壤进攻 -> 降级
        actor.adjustRelation(border.getId(), 20);
        AiStrategist.GeopoliticalBrief b1 = f.strategist().buildBrief(f.world(), actor, 1, f.intrigue(), null);
        JsonNode n1 = om.readTree("{\"civId\":2,\"action\":\"attack\",\"targetCivId\":4}");
        AiStrategist.ValidatedDecision v1 = f.strategist().validateAndSanitize(
                f.world(), actor, n1, b1, f.intrigue(), Set.of(1));
        assertTrue(v1.secretaryAdjusted());
        assertFalse("attack".equals(v1.action()), "不接壤进攻应被秘书拦截");

        // 2. 四柱低于 20 时强行进攻/扩张 -> 强制 repair
        actor.setWelfare(10);
        AiStrategist.GeopoliticalBrief b2 = f.strategist().buildBrief(f.world(), actor, 1, f.intrigue(), null);
        JsonNode n2 = om.readTree("{\"civId\":2,\"action\":\"attack\",\"targetCivId\":3}");
        AiStrategist.ValidatedDecision v2 = f.strategist().validateAndSanitize(
                f.world(), actor, n2, b2, f.intrigue(), Set.of(1));
        assertEquals("repair", v2.action());
        assertTrue(v2.secretaryAdjusted());
        actor.setWelfare(60);

        // 3. 与现有盟友的死敌结盟 -> 被秘书驳回
        actor.formAlliance(ally.getId());
        ally.formAlliance(actor.getId());
        ally.adjustRelation(far.getId(), -40);
        actor.adjustRelation(far.getId(), 20);
        AiStrategist.GeopoliticalBrief b3 = f.strategist().buildBrief(f.world(), actor, 1, f.intrigue(), null);
        JsonNode n3 = om.readTree("{\"civId\":2,\"action\":\"ally\",\"targetCivId\":4}");
        AiStrategist.ValidatedDecision v3 = f.strategist().validateAndSanitize(
                f.world(), actor, n3, b3, f.intrigue(), Set.of(1));
        assertEquals("develop", v3.action());
        assertTrue(v3.secretaryAdjusted());

        // 4. 进攻盟友 -> 标记 treatyBreach=true
        actor.formAlliance(border.getId());
        border.formAlliance(actor.getId());
        AiStrategist.GeopoliticalBrief b4 = f.strategist().buildBrief(f.world(), actor, 1, f.intrigue(), null);
        JsonNode n4 = om.readTree("{\"civId\":2,\"action\":\"attack\",\"targetCivId\":3}");
        AiStrategist.ValidatedDecision v4 = f.strategist().validateAndSanitize(
                f.world(), actor, n4, b4, f.intrigue(), Set.of(1));
        assertEquals("attack", v4.action());
        assertTrue(v4.treatyBreach(), "进攻盟友必须标记 treatyBreach");
    }

    @Test
    void singleCivDecisionWritesRealDiaryAndHandlesTreatyBreachCredibility() throws Exception {
        Fixture f = createFixture();
        Civilization ai = new Civilization(2, "玄汐公国", 0, 5000);
        Civilization victim = new Civilization(3, "赤曜联邦", 0, 2000);
        f.world().clearCivilizations();
        f.world().restoreCivilization(new Civilization(1, "苍岚王朝", 0, 5000));
        f.world().restoreCivilization(ai);
        f.world().restoreCivilization(victim);
        assignBorderPair(f.world(), ai, victim);
        ai.formAlliance(victim.getId());
        victim.formAlliance(ai.getId());
        int credBefore = ai.getCredibility();

        String reply = """
                {"civId":2,"thought":"赤曜联邦防备空虚，正是撕毁盟约奇袭之机。","secretPlan":"趁夜突袭夺其边境要塞。","action":"attack","targetCivId":3,"decision":"突袭赤曜联邦"}""";
        Method applyAiReply = EvolutionEngine.class.getDeclaredMethod("applyAiReply", String.class);
        applyAiReply.setAccessible(true);
        applyAiReply.invoke(f.engine(), reply);

        assertEquals("趁夜突袭夺其边境要塞。", ai.getSecretPlan());
        assertEquals(credBefore - 25, ai.getCredibility(), "违约突袭应扣 25 点国际信誉");
        List<DiplomacyIntrigueService.DiaryEntry> entries = f.intrigue().peekDiaryEntries(ai.getId());
        assertFalse(entries.isEmpty(), "真实推演应写入秘密日记");
        assertTrue(entries.get(0).thought().contains("赤曜联邦防备空虚"));
    }

    @Test
    void memoryConsolidationAndSaveRestoreBackwardCompatibility() throws Exception {
        Fixture f = createFixture();
        Civilization c = f.world().findCivilization(1);
        Civilization enemy = new Civilization(2, "玄汐公国", 0, 3000);
        f.world().restoreCivilization(enemy);
        c.adjustRelation(enemy.getId(), -45);
        c.remember(new Memory(10, "背叛", (int) enemy.getId(), "玄汐公国毁约突袭", -1.0));
        c.setLongTermGoal("统一大陆");
        c.setCredibility(62);
        c.setSecretPlan("暗中扩军");
        String summary = f.strategist().consolidateLocal(c, f.world());
        assertTrue(summary.contains("宿敌"), "离线归档应保留宿敌信息");
        assertTrue(summary.contains("统一大陆"), "离线归档应保留长期野心");
        c.setConsolidatedMemory(summary);
        c.setLastConsolidatedYear(60);

        SaveService saveService = new SaveService(f.world(), f.engine(), f.mapper(), om, f.lock());
        String json = saveService.exportSnapshotJson();
        c.setCredibility(10);
        c.setConsolidatedMemory("");
        c.setSecretPlan("");
        saveService.importSnapshotJson(json);

        Civilization restored = f.world().findCivilization(1);
        assertEquals(62, restored.getCredibility());
        assertEquals("暗中扩军", restored.getSecretPlan());
        assertEquals(summary, restored.getConsolidatedMemory());
        assertEquals(60, restored.getLastConsolidatedYear());

        // 向后兼容：旧存档缺少新字段时回退默认值
        String legacyJson = json
                .replaceAll("\"credibility\"\\s*:\\s*\\d+\\s*,?", "")
                .replaceAll("\"consolidatedMemory\"\\s*:\\s*\"[^\"]*\"\\s*,?", "")
                .replaceAll("\"secretPlan\"\\s*:\\s*\"[^\"]*\"\\s*,?", "")
                .replaceAll("\"lastConsolidatedYear\"\\s*:\\s*\\d+\\s*,?", "")
                .replaceAll(",\\s*}", "}");
        saveService.importSnapshotJson(legacyJson);
        Civilization legacyRestored = f.world().findCivilization(1);
        assertEquals(Civilization.CREDIBILITY_INITIAL, legacyRestored.getCredibility());
        assertEquals("", legacyRestored.getConsolidatedMemory());
        assertEquals("", legacyRestored.getSecretPlan());
    }

    @Test
    void diplomacyEvaluatorAppliesCredibilityPenaltyAndBonus() {
        Fixture f = createFixture();
        Civilization actor = new Civilization(1, "苍岚王朝", 0, 5000);
        Civilization target = new Civilization(2, "赤曜联邦", 0, 5000);
        actor.setPersonality(Civilization.PERSONALITY_PACIFIST);
        target.setPersonality(Civilization.PERSONALITY_PACIFIST);
        actor.adjustRelation(target.getId(), 30);
        target.adjustRelation(actor.getId(), 30);
        DiplomacyEvaluator evaluator = new DiplomacyEvaluator(
                f.world(), f.engine(), f.mapper(), f.lock(), null, f.intrigue());

        actor.setCredibility(92);
        var high = evaluator.evaluate(actor, target, "alliance");
        actor.setCredibility(30);
        var low = evaluator.evaluate(actor, target, "alliance");

        assertTrue(high.score() >= low.score() + 30,
                "高信誉(+10)与低信誉(-25)应拉开显著分差，实际 high=" + high.score() + ", low=" + low.score());
    }

    @Test
    void offlineNegotiationRefusesSuicidalLandCessionWhenAiIsStronger() {
        Fixture f = createFixture();
        Civilization player = f.world().findCivilization(1);
        Civilization strongAi = new Civilization(2, "苍穹帝国", 0, 100000);
        f.world().clearCivilizations();
        player.setPopulation(2000);
        f.world().restoreCivilization(player);
        f.world().restoreCivilization(strongAi);
        assignBorderPair(f.world(), player, strongAi);

        DiplomacyIntrigueService.NegotiateResult res = f.intrigue().negotiate(null, strongAi.getId(), "立刻割地给我！");
        assertTrue(res.ok());
        assertNotNull(res.offer());
        assertFalse("CESSION".equals(res.offer().type()), "强国 AI 不应无条件向弱小玩家割地");
        assertTrue(res.reply().contains("休想"), "强国应强硬回绝割地要求");
    }

    @Test
    void aiToAiSecretPactLeaksToPlayerWithHighIntel() {
        Fixture f = createFixture();
        Civilization player = f.world().findCivilization(1);
        Civilization a = new Civilization(2, "玄汐公国", 0, 4000);
        Civilization b = new Civilization(3, "赤曜联邦", 0, 4000);
        Civilization c = new Civilization(4, "远洋商盟", 0, 4000);
        f.world().clearCivilizations();
        f.world().restoreCivilization(player);
        f.world().restoreCivilization(a);
        f.world().restoreCivilization(b);
        f.world().restoreCivilization(c);

        // 先通过谍报提升玩家对 A 的情报到 >= 30
        player.addPoints(Civilization.POINT_SCIENCE, 50);
        f.intrigue().runEspionage(null, a.getId(), "GATHER_INTEL", null, null);
        f.intrigue().runEspionage(null, a.getId(), "GATHER_INTEL", null, null);
        f.intrigue().runEspionage(null, a.getId(), "GATHER_INTEL", null, null);
        f.intrigue().runEspionage(null, a.getId(), "GATHER_INTEL", null, null);

        boolean created = f.intrigue().formAiSecretPact(a.getId(), b.getId(), c.getId());
        assertTrue(created, "AI 间密约应创建成功");
        boolean leaked = f.mapper().selectEvents().stream()
                .anyMatch(e -> e.description().contains("谍报截获") && e.description().contains(c.getName()));
        assertTrue(leaked, "玩家情报达标时应截获 AI 间暗箱密约");
    }
}
