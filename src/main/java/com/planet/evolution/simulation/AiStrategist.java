package com.planet.evolution.simulation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.planet.evolution.gameplay.DiplomacyIntrigueService;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Memory;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;

/**
 * AI 大脑 2.0 战略中枢（融合 AI_Diplomacy / CivAgent / WarAgent 设计）：
 * <ul>
 *   <li>代码先行构建地缘态势简报与合法行动白名单（POSSIBLE ORDERS + 三角阵营推导）；</li>
 *   <li>独立第一人称文明 Prompt，强制在 {@code thought} 字段内先做地缘推演再输出 {@code secretPlan} 与动作；</li>
 *   <li>零 Token 消耗的 Java 版秘书校验层（Secretary Validator）：拦截不接壤进攻、四柱危机冒进、与盟友死敌结盟等；</li>
 *   <li>双层记忆压缩提示词与本地确定性归档兜底；</li>
 *   <li>态势驱动的主动外交评估与无 API Key 本地战略大脑。</li>
 * </ul>
 */
@Component
public class AiStrategist {

    private static final int PILLAR_CRISIS = 20;
    private static final int ENEMY_RELATION = -20;
    private static final int ALLY_FRIEND_MIN_RELATION = -15;
    private static final int MAX_CONSOLIDATED_LEN = 140;

    public record NeighborIntel(long civId, String name, boolean bordering, int relation, int credibility,
            double powerRatio, boolean allied, boolean nonAggression, int borderDefenseBonus,
            String commonEnemyName, String threatLevel) {}

    public record GeopoliticalBrief(long civId, String name, String personalityLabel, int year, String era,
            long population, int techLevel, int territoryCount,
            int science, int welfare, int resource, int military, int unrest, int credibility,
            boolean needsRepair, String shortTermGoal, String longTermGoal,
            String consolidatedMemory, String secretPlan,
            List<NeighborIntel> neighbors, List<String> potentialAllies, List<String> potentialEnemies,
            boolean canExpand, String bestExpandRegion,
            List<Long> legalAttackIds, List<Long> legalAllyIds, List<Long> legalBetrayIds,
            boolean canResearch, String affordableTechName, String climateIntel) {
        /** 向后兼容旧 29 参构造器。 */
        public GeopoliticalBrief(long civId, String name, String personalityLabel, int year, String era,
                long population, int techLevel, int territoryCount,
                int science, int welfare, int resource, int military, int unrest, int credibility,
                boolean needsRepair, String shortTermGoal, String longTermGoal,
                String consolidatedMemory, String secretPlan,
                List<NeighborIntel> neighbors, List<String> potentialAllies, List<String> potentialEnemies,
                boolean canExpand, String bestExpandRegion,
                List<Long> legalAttackIds, List<Long> legalAllyIds, List<Long> legalBetrayIds,
                boolean canResearch, String affordableTechName) {
            this(civId, name, personalityLabel, year, era, population, techLevel, territoryCount,
                    science, welfare, resource, military, unrest, credibility, needsRepair,
                    shortTermGoal, longTermGoal, consolidatedMemory, secretPlan, neighbors,
                    potentialAllies, potentialEnemies, canExpand, bestExpandRegion,
                    legalAttackIds, legalAllyIds, legalBetrayIds, canResearch, affordableTechName, "");
        }
    }

    public record ValidatedDecision(long civId, String action, long targetCivId, long thirdCivId,
            String thought, String secretPlan, String decisionText, String diplomaticMessage,
            boolean treatyBreach, boolean secretaryAdjusted, String adjustmentNote) {}

    public record ProactiveOffer(long envoyCivId, EvolutionEngine.DiplomacyAction action,
            String customMessage, String reason) {}

    public AiStrategist() {}

    /** 构建单个 AI 文明的独立第一人称地缘态势简报与合法行动白名单。 */
    public GeopoliticalBrief buildBrief(World world, Civilization actor, int eraIndex,
            DiplomacyIntrigueService intrigueService, TechNode affordableTech) {
        List<Civilization> alive = world.aliveCivilizations();
        double actorPower = combatPowerOf(actor);
        Set<Long> borderIds = borderingCivIds(world, actor);
        Set<Long> top3Ids = topStrongestIds(alive, actor.getId(), 3);

        List<Civilization> relevant = new ArrayList<>();
        for (Civilization other : alive) {
            if (other.getId() == actor.getId()) continue;
            int rel = actor.relationTo(other.getId());
            boolean important = borderIds.contains(other.getId())
                    || actor.isAlliedWith(other.getId())
                    || Math.abs(rel) >= 25
                    || top3Ids.contains(other.getId());
            if (important) relevant.add(other);
        }
        relevant.sort(Comparator
                .comparing((Civilization o) -> !borderIds.contains(o.getId()))
                .thenComparing((Civilization o) -> -combatPowerOf(o)));

        Set<Long> directAllies = new LinkedHashSet<>();
        Set<Long> directEnemies = new LinkedHashSet<>();
        for (Civilization other : alive) {
            if (other.getId() == actor.getId()) continue;
            if (actor.isAlliedWith(other.getId())) directAllies.add(other.getId());
            if (actor.relationTo(other.getId()) <= ENEMY_RELATION) directEnemies.add(other.getId());
        }

        // WarAgent 三角关系推导：敌人的敌人/盟友的盟友 -> 潜在盟友；盟友的敌人/敌人的盟友 -> 潜在敌人
        Set<Long> enemyOfAllyIds = new LinkedHashSet<>();
        Set<Long> allyOfEnemyIds = new LinkedHashSet<>();
        Set<Long> potentialAllyIds = new LinkedHashSet<>();
        Set<Long> potentialEnemyIds = new LinkedHashSet<>(directEnemies);

        for (Long allyId : directAllies) {
            Civilization ally = world.findCivilization(allyId);
            if (ally == null || ally.getPopulation() <= 0) continue;
            potentialAllyIds.add(allyId);
            for (Civilization third : alive) {
                if (third.getId() == actor.getId() || third.getId() == allyId) continue;
                if (ally.relationTo(third.getId()) <= ENEMY_RELATION) {
                    enemyOfAllyIds.add(third.getId());
                    potentialEnemyIds.add(third.getId());
                } else if (ally.isAlliedWith(third.getId()) && !directEnemies.contains(third.getId())) {
                    potentialAllyIds.add(third.getId());
                }
            }
        }
        for (Long enemyId : directEnemies) {
            Civilization enemy = world.findCivilization(enemyId);
            if (enemy == null || enemy.getPopulation() <= 0) continue;
            for (Civilization third : alive) {
                if (third.getId() == actor.getId() || third.getId() == enemyId) continue;
                if (enemy.isAlliedWith(third.getId())) {
                    allyOfEnemyIds.add(third.getId());
                    potentialEnemyIds.add(third.getId());
                } else if ((enemy.relationTo(third.getId()) <= ENEMY_RELATION
                        || third.relationTo(enemyId) <= ENEMY_RELATION)
                        && !directEnemies.contains(third.getId())) {
                    potentialAllyIds.add(third.getId());
                }
            }
        }
        potentialAllyIds.removeAll(directEnemies);
        potentialAllyIds.removeAll(enemyOfAllyIds);

        List<NeighborIntel> neighborIntels = new ArrayList<>();
        List<Long> legalAttackIds = new ArrayList<>();
        List<Long> legalAllyIds = new ArrayList<>();
        List<Long> legalBetrayIds = new ArrayList<>();

        for (Civilization other : relevant) {
            boolean bordering = borderIds.contains(other.getId());
            int rel = actor.relationTo(other.getId());
            boolean allied = actor.isAlliedWith(other.getId());
            boolean nonAgg = intrigueService != null && intrigueService.hasNonAggression(actor.getId(), other.getId());
            double ratio = actorPower / Math.max(1.0, combatPowerOf(other));
            int defBonus = bordering ? bestBorderDefenseBonus(world, actor, other) : 0;
            String commonEnemy = findCommonEnemyName(alive, actor, other);
            String threat = (ratio < 0.75 && rel < 10) ? "强敌"
                    : (ratio > 1.35) ? "可趁之机" : "势均力敌";
            neighborIntels.add(new NeighborIntel(other.getId(), other.getName(), bordering, rel,
                    other.getCredibility(), Math.round(ratio * 100.0) / 100.0,
                    allied, nonAgg, defBonus, commonEnemy, threat));
        }

        for (Civilization other : alive) {
            if (other.getId() == actor.getId()) continue;
            long oid = other.getId();
            boolean allied = actor.isAlliedWith(oid);
            boolean nonAgg = intrigueService != null && intrigueService.hasNonAggression(actor.getId(), oid);
            if (borderIds.contains(oid)) {
                legalAttackIds.add(oid);
            }
            if (allied || nonAgg) {
                legalBetrayIds.add(oid);
            } else if (actor.relationTo(oid) >= ALLY_FRIEND_MIN_RELATION
                    && !enemyOfAllyIds.contains(oid)
                    && !allyOfEnemyIds.contains(oid)) {
                legalAllyIds.add(oid);
            }
        }

        Region bestExpand = findBestExpandRegion(world, actor);
        boolean needsRepair = Math.min(Math.min(actor.getScience(), actor.getWelfare()),
                Math.min(actor.getResource(), actor.getMilitary())) < PILLAR_CRISIS;

        String eraLabel = Civilization.ERAS[Math.max(0, Math.min(Civilization.ERAS.length - 1, eraIndex))];
        var planet = world.getPlanet();
        String climateIntel = String.format(Locale.ROOT, "%.1f°C（%s，CO₂ %.0fppm）%s",
                planet.getTemperature(), planet.climatePhaseLabel(), planet.getCarbonLevel(),
                planet.getActiveClimateAnomaly().isEmpty() ? "" : " | 异象:" + planet.getActiveClimateAnomaly());
        return new GeopoliticalBrief(
                actor.getId(), actor.getName(), actor.personalityLabel(), world.getYear(), eraLabel,
                actor.getPopulation(), actor.getTechLevel(), actor.getTerritory().size(),
                actor.getScience(), actor.getWelfare(), actor.getResource(), actor.getMilitary(),
                actor.getUnrest(), actor.getCredibility(), needsRepair,
                actor.getShortTermGoal(), actor.getLongTermGoal(),
                actor.getConsolidatedMemory(), actor.getSecretPlan(),
                neighborIntels,
                formatCivNames(world, potentialAllyIds),
                formatCivNames(world, potentialEnemyIds),
                bestExpand != null,
                bestExpand == null ? "" : bestExpand.getName() + "(" + bestExpand.getTerrainLabel() + ")",
                legalAttackIds, legalAllyIds, legalBetrayIds,
                affordableTech != null,
                affordableTech == null ? "" : affordableTech.name(),
                climateIntel);
    }

    /** 静态系统 Prompt（分离 system/user，有利于 Prompt Cache）。 */
    public String individualSystemPrompt() {
        return """
                你是大战略沙盒中一个独立文明的最高统治者。只站在本国长期存亡与野心立场，依据掌握的情报与记忆做第一人称决策。
                请先在 JSON 的 "thought" 字段里完成简短地缘推演（①盟友是否可靠/有无背刺风险 ②敌人威胁与战力比/地形防御 ③内政四柱与国际信誉代价），在 "secretPlan" 中写下绝不公开的暗中筹谋（会写入秘密日记，只有玩家间谍渗透才能偷看到），再输出唯一动作。
                只输出单个 JSON 对象，禁止代码块或额外解释：
                {"civId":2,"thought":"25~60字地缘推演","secretPlan":"15~35字暗中筹谋","action":"attack|ally|betray|expand|research|repair|develop|secret_pact|envoy_player|nothing","targetCivId":0,"thirdCivId":0,"decision":"10~25字公开行动描述","diplomaticMessage":"仅envoy_player时填写给玩家的使节台词"}
                硬性规则：
                1. 任一四柱<20 必须选 repair 修复内政；
                2. attack 只能选 legalAttackIds 内的接壤目标，进攻盟友或互不侵犯条约国视为违约（信誉 -25）；
                3. ally 只能选 legalAllyIds 内的目标（不得与现有盟友的死敌结盟）；
                4. betray 只能选 legalBetrayIds 内的目标；
                5. secret_pact 需同时指定 targetCivId(合谋伙伴) 与 thirdCivId(共同暗算目标)；
                6. envoy_player 向玩家文明遣使谈判或施压，需填写具体理由和筹码；
                7. 若无把握或需蓄力，可选 expand / research / develop / nothing。""";
    }

    /** 构造单个文明的精简高信息密度情报简报。 */
    public String buildIndividualUserPrompt(GeopoliticalBrief brief, List<Memory> recentMemories,
            List<String> recentGlobalEvents, String arenaHint, Set<Integer> playerCivIds) {
        StringBuilder sb = new StringBuilder();
        if (arenaHint != null && !arenaHint.isBlank()) {
            sb.append(arenaHint.trim()).append('\n');
        }
        sb.append(String.format(Locale.ROOT,
                "年份=%d | 时代=%s | 你是=%s(id=%d,性格=%s)\n"
                        + "国力：人口=%d | 科技=%d | 领土=%d块 | 四柱=%d/%d/%d/%d(科技/民生/资源/军力)%s | 民怨=%d | 信誉=%d/100\n",
                brief.year(), brief.era(), brief.name(), brief.civId(), brief.personalityLabel(),
                brief.population(), brief.techLevel(), brief.territoryCount(),
                brief.science(), brief.welfare(), brief.resource(), brief.military(),
                brief.needsRepair() ? "【危机!必须repair】" : "",
                brief.unrest(), brief.credibility()));
        if (brief.climateIntel() != null && !brief.climateIntel().isBlank()) {
            sb.append("星球气候：").append(brief.climateIntel()).append('\n');
        }
        if (!brief.shortTermGoal().isBlank() || !brief.longTermGoal().isBlank()) {
            sb.append("目标：短期=").append(brief.shortTermGoal().isBlank() ? "无" : brief.shortTermGoal())
                    .append(" | 长期=").append(brief.longTermGoal().isBlank() ? "无" : brief.longTermGoal()).append('\n');
        }
        if (!brief.consolidatedMemory().isBlank()) {
            sb.append("[长期战略档案] ").append(brief.consolidatedMemory()).append('\n');
        }
        if (!brief.secretPlan().isBlank()) {
            sb.append("[上轮密谋] ").append(brief.secretPlan()).append('\n');
        }
        if (recentMemories != null && !recentMemories.isEmpty()) {
            sb.append("[近期记忆]\n");
            for (Memory m : recentMemories) {
                sb.append("  ").append(m.year()).append("年[").append(m.type()).append("→").append(m.targetCivId())
                        .append("] ").append(truncate(m.description(), 34)).append('\n');
            }
        }
        sb.append("[周边与列强态势]\n");
        if (brief.neighbors().isEmpty()) {
            sb.append("  （暂无接触文明）\n");
        } else {
            for (NeighborIntel n : brief.neighbors()) {
                sb.append(String.format(Locale.ROOT,
                        "  id=%d %s | %s | 关系=%d | 信誉=%d | 我方战力比=%.2f(%s)%s%s%s%s\n",
                        n.civId(), n.name(), n.bordering() ? "接壤" : "远方",
                        n.relation(), n.credibility(), n.powerRatio(), n.threatLevel(),
                        n.allied() ? " | 同盟" : "",
                        n.nonAggression() ? " | 互不侵犯" : "",
                        n.borderDefenseBonus() >= 20 ? " | 险要+" + n.borderDefenseBonus() + "%" : "",
                        n.commonEnemyName().isBlank() ? "" : " | 共敌:" + n.commonEnemyName()));
            }
        }
        sb.append("[阵营推导] 潜在盟友=").append(brief.potentialAllies().isEmpty() ? "无" : String.join("、", brief.potentialAllies()))
                .append(" | 潜在敌人=").append(brief.potentialEnemies().isEmpty() ? "无" : String.join("、", brief.potentialEnemies()))
                .append('\n');
        sb.append("[合法行动白名单]\n")
                .append("  可扩张=").append(brief.canExpand() ? brief.bestExpandRegion() : "无").append('\n')
                .append("  legalAttackIds=").append(brief.legalAttackIds()).append('\n')
                .append("  legalAllyIds=").append(brief.legalAllyIds()).append('\n')
                .append("  legalBetrayIds=").append(brief.legalBetrayIds()).append('\n')
                .append("  可研发科技=").append(brief.canResearch() ? brief.affordableTechName() : "无").append('\n')
                .append("  玩家文明ID=").append(playerCivIds == null ? Set.of() : playerCivIds).append('\n');
        if (recentGlobalEvents != null && !recentGlobalEvents.isEmpty()) {
            sb.append("[近期天下大事]\n");
            for (String e : recentGlobalEvents) {
                sb.append("  - ").append(truncate(e, 60)).append('\n');
            }
        }
        return sb.toString();
    }

    /** 记忆压缩系统提示词（参考 AI_Diplomacy diary_consolidation_prompt.txt）。 */
    public String consolidationSystemPrompt() {
        return "你是文明的皇家史官，负责将过往记忆与密档压缩为不超过120字的长期战略档案。只保留：1)核心宿敌与未报之仇；2)可靠盟友与合作基础；3)重大背叛记录；4)长期野心。只输出纯文本，不要JSON或标题。";
    }

    public String buildConsolidationUserPrompt(Civilization civ, List<Memory> memories,
            List<DiplomacyIntrigueService.DiaryEntry> diaryEntries) {
        StringBuilder sb = new StringBuilder();
        sb.append("文明：").append(civ.getName()).append("（").append(civ.personalityLabel())
                .append("，信誉=").append(civ.getCredibility()).append("）\n");
        if (!civ.getConsolidatedMemory().isBlank()) {
            sb.append("旧档案：").append(civ.getConsolidatedMemory()).append('\n');
        }
        if (memories != null && !memories.isEmpty()) {
            sb.append("近期记忆：\n");
            for (Memory m : memories) {
                sb.append("- ").append(m.year()).append("年[").append(m.type()).append("] ").append(truncate(m.description(), 40)).append('\n');
            }
        }
        if (diaryEntries != null && !diaryEntries.isEmpty()) {
            sb.append("近期密档：\n");
            int start = Math.max(0, diaryEntries.size() - 6);
            for (int i = start; i < diaryEntries.size(); i++) {
                var d = diaryEntries.get(i);
                sb.append("- ").append(d.year()).append("年 ").append(truncate(d.thought(), 40)).append('\n');
            }
        }
        return sb.toString();
    }

    /** 离线/零 Key 记忆压缩兜底。 */
    public String consolidateLocal(Civilization civ, World world) {
        List<String> parts = new ArrayList<>();
        String worstEnemy = null;
        int lowestRel = 0;
        String bestAlly = null;
        int bestRel = 0;
        for (Civilization other : world.aliveCivilizations()) {
            if (other.getId() == civ.getId()) continue;
            int r = civ.relationTo(other.getId());
            if (r < lowestRel && r <= ENEMY_RELATION) {
                lowestRel = r;
                worstEnemy = other.getName() + "(" + r + ")";
            }
            if (r > bestRel && (civ.isAlliedWith(other.getId()) || r >= 25)) {
                bestRel = r;
                bestAlly = other.getName() + (civ.isAlliedWith(other.getId()) ? "(盟友)" : "(+" + r + ")");
            }
        }
        if (worstEnemy != null) parts.add("宿敌:" + worstEnemy);
        if (bestAlly != null) parts.add("盟好:" + bestAlly);
        List<Memory> mems = civ.getMemories();
        for (int i = mems.size() - 1; i >= 0; i--) {
            Memory m = mems.get(i);
            if ("背叛".equals(m.type()) || "毁约".equals(m.type())) {
                parts.add("旧仇:" + m.year() + "年" + truncate(m.description(), 20));
                break;
            }
        }
        if (!civ.getLongTermGoal().isBlank()) {
            parts.add("野心:" + truncate(civ.getLongTermGoal(), 24));
        }
        String joined = parts.isEmpty() ? "暂处蓄力观望阶段，等待时机扩张或缔盟。" : String.join("；", parts) + "。";
        return truncate(joined, MAX_CONSOLIDATED_LEN);
    }

    /**
     * 代码级秘书校验层（参考 WarAgent Secretary，零额外 Token 消耗）：
     * 校验前置条件、接壤性、条约违约标记、盟友冲突传递性与四柱危机保护，不合理则安全降级。
     */
    public ValidatedDecision validateAndSanitize(World world, Civilization actor, JsonNode node,
            GeopoliticalBrief brief, DiplomacyIntrigueService intrigueService, Set<Integer> playerCivIds) {
        String rawAction = node.path("action").asText("").trim().toLowerCase(Locale.ROOT);
        long targetId = node.path("targetCivId").asLong(0);
        long thirdId = node.path("thirdCivId").asLong(0);
        String thought = truncate(node.path("thought").asText("").trim(), 100);
        String secretPlan = truncate(node.path("secretPlan").asText("").trim(), 60);
        String decisionText = node.path("decision").asText("").trim();
        String diplomaticMessage = truncate(node.path("diplomaticMessage").asText("").trim(), 90);

        // 兼容旧版中文 decision 字段反推 action
        if (rawAction.isEmpty() && !decisionText.isEmpty()) {
            rawAction = inferLegacyAction(decisionText);
        }
        if (targetId <= 0 && !decisionText.isEmpty()) {
            Civilization found = findByText(world, actor.getId(), decisionText);
            if (found != null) targetId = found.getId();
        }
        if ("migrate".equals(rawAction)) rawAction = "expand";

        String action = rawAction.isEmpty() ? "develop" : rawAction;
        boolean treatyBreach = false;
        boolean adjusted = false;
        String note = "";

        // 1. 内政四柱危机强制修复
        if (brief.needsRepair() && ("attack".equals(action) || "expand".equals(action) || "secret_pact".equals(action))) {
            action = "repair";
            adjusted = true;
            note = "四柱低于20，秘书驳回冒进转为修复内政";
        }

        // 2. 逐动作校验
        switch (action) {
            case "attack" -> {
                if (!brief.legalAttackIds().contains(targetId)) {
                    Long fallbackTarget = pickHostileBorderTarget(world, actor, brief.legalAttackIds());
                    if (fallbackTarget != null) {
                        targetId = fallbackTarget;
                        adjusted = true;
                        note = "原目标不接壤或无效，改指敌对邻国";
                    } else {
                        action = brief.canExpand() ? "expand" : "develop";
                        targetId = 0;
                        adjusted = true;
                        note = "无接壤可攻目标，秘书降级为" + action;
                    }
                }
                if ("attack".equals(action)) {
                    boolean allied = actor.isAlliedWith(targetId);
                    boolean nonAgg = intrigueService != null && intrigueService.hasNonAggression(actor.getId(), targetId);
                    if (allied || nonAgg) {
                        treatyBreach = true;
                    }
                }
            }
            case "ally" -> {
                Civilization target = world.findCivilization(targetId);
                boolean invalidTarget = target == null || target.getPopulation() <= 0
                        || target.getId() == actor.getId() || actor.isAlliedWith(targetId);
                boolean violatesTransitivity = !invalidTarget && !brief.legalAllyIds().contains(targetId);
                boolean reciprocalRefuse = !invalidTarget && !isPlayerTarget(targetId, playerCivIds)
                        && target.relationTo(actor.getId()) < -25
                        && findCommonEnemyName(world.aliveCivilizations(), actor, target).isBlank();
                boolean lowCredRefuse = !invalidTarget && actor.getCredibility() < 25
                        && target.relationTo(actor.getId()) < 35;
                if (invalidTarget || violatesTransitivity || reciprocalRefuse || lowCredRefuse) {
                    action = "develop";
                    targetId = 0;
                    adjusted = true;
                    note = violatesTransitivity ? "盟友关系冲突，秘书驳回结盟"
                            : (lowCredRefuse ? "信誉过低无人愿结盟，改为蓄力" : "对方无结盟意愿，改为发展");
                }
            }
            case "betray" -> {
                if (!brief.legalBetrayIds().contains(targetId)) {
                    action = "develop";
                    targetId = 0;
                    adjusted = true;
                    note = "不存在可背叛的盟约对象，改为发展";
                } else {
                    treatyBreach = true;
                }
            }
            case "expand" -> {
                if (!brief.canExpand()) {
                    action = brief.canResearch() ? "research" : "develop";
                    adjusted = true;
                    note = "已无接壤无主地，改为" + action;
                }
            }
            case "research" -> {
                if (!brief.canResearch()) {
                    action = "develop";
                    adjusted = true;
                    note = "暂无可解锁科技，改为蓄力";
                }
            }
            case "secret_pact" -> {
                Civilization partner = world.findCivilization(targetId);
                Civilization victim = world.findCivilization(thirdId);
                boolean ok = partner != null && victim != null
                        && partner.getPopulation() > 0 && victim.getPopulation() > 0
                        && partner.getId() != actor.getId() && victim.getId() != actor.getId()
                        && partner.getId() != victim.getId()
                        && !partner.isAlliedWith(victim.getId())
                        && partner.relationTo(actor.getId()) >= -10;
                if (!ok) {
                    action = "develop";
                    targetId = 0;
                    thirdId = 0;
                    adjusted = true;
                    note = "密约条件不满足，秘书转为蓄力";
                }
            }
            case "envoy_player" -> {
                if (!isPlayerTarget(targetId, playerCivIds) || world.findCivilization(targetId) == null
                        || world.findCivilization(targetId).getPopulation() <= 0) {
                    Long borderPlayer = findBorderPlayerCivId(world, actor, playerCivIds);
                    if (borderPlayer != null) {
                        targetId = borderPlayer;
                    } else {
                        action = "develop";
                        targetId = 0;
                        adjusted = true;
                        note = "无接壤玩家文明，取消遣使";
                    }
                }
                if ("envoy_player".equals(action) && diplomaticMessage.isBlank()) {
                    diplomaticMessage = "【" + actor.getName() + "】遣使前来商讨两国大局。";
                }
            }
            case "repair", "develop", "nothing" -> {
                // 合法基础动作
            }
            default -> {
                action = "develop";
                adjusted = true;
                note = "未知动作类型，降级为发展";
            }
        }

        return new ValidatedDecision(actor.getId(), action, targetId, thirdId,
                thought, secretPlan, decisionText, diplomaticMessage, treatyBreach, adjusted, note);
    }

    /** 零 Token 本地战略决策（用于非核心小国及无 API Key 兜底）。 */
    public ValidatedDecision chooseLocalStrategicAction(GeopoliticalBrief brief, Civilization actor,
            World world, Random random) {
        if (brief.needsRepair()) {
            return new ValidatedDecision(actor.getId(), "repair", 0, 0,
                    "国内四柱失衡，先稳固根本再图对外。", "休养生息，防范强邻趁虚而入。",
                    "修复内政", "", false, false, "");
        }
        if (brief.canResearch() && (Civilization.PERSONALITY_SCIENTIST.equals(actor.getPersonality())
                || random.nextDouble() < 0.35)) {
            return new ValidatedDecision(actor.getId(), "research", 0, 0,
                    "科技领先方能立于不败之地。", "加速攻关「" + brief.affordableTechName() + "」。",
                    "研究科技", "", false, false, "");
        }
        if (brief.canExpand() && random.nextDouble() < 0.65) {
            return new ValidatedDecision(actor.getId(), "expand", 0, 0,
                    "周边「" + brief.bestExpandRegion() + "」尚属无主，宜早日据之。",
                    "扩大战略纵深，抢占沃土。",
                    "扩张", "", false, false, "");
        }
        boolean threatened = brief.neighbors().stream().anyMatch(n -> "强敌".equals(n.threatLevel()));
        if (threatened && !brief.legalAllyIds().isEmpty()) {
            for (NeighborIntel n : brief.neighbors()) {
                if (brief.legalAllyIds().contains(n.civId()) && (!n.commonEnemyName().isBlank() || n.relation() >= 10)) {
                    return new ValidatedDecision(actor.getId(), "ally", n.civId(), 0,
                            "强敌环伺，联结" + n.name() + "可成掎角之势。",
                            "以同盟分担边防压力，伺机反制强敌。",
                            "与" + n.name() + "结盟", "", false, false, "");
                }
            }
        }
        for (NeighborIntel n : brief.neighbors()) {
            if (n.bordering() && brief.legalAttackIds().contains(n.civId())
                    && !n.allied() && !n.nonAggression()
                    && n.powerRatio() >= 1.35 && n.relation() <= ENEMY_RELATION
                    && (Civilization.PERSONALITY_WARMONGER.equals(actor.getPersonality())
                    || Civilization.PERSONALITY_EXPANSIONIST.equals(actor.getPersonality())
                    || random.nextDouble() < 0.25)) {
                return new ValidatedDecision(actor.getId(), "attack", n.civId(), 0,
                        n.name() + "兵力空虚且与我交恶，正是出兵良机。",
                        "趁其不备夺取边境要地。",
                        "攻打" + n.name(), "", false, false, "");
            }
        }
        return new ValidatedDecision(actor.getId(), "develop", 0, 0,
                "周边局势未明，宜积蓄实力、静观其变。",
                "厚积薄发，等待外交或战机成熟。",
                "发展科技", "", false, false, "");
    }

    /** 态势驱动的主动外交（替代纯掷骰子随机遣使）。 */
    public ProactiveOffer evaluateProactiveDiplomacy(Civilization envoy, Civilization player,
            GeopoliticalBrief brief, int chaosLevel, Random random) {
        if (envoy == null || player == null || brief == null) return null;
        int rel = envoy.relationTo(player.getId());
        boolean allied = envoy.isAlliedWith(player.getId());
        boolean nonAgg = brief.neighbors().stream()
                .filter(n -> n.civId() == player.getId()).findFirst().map(NeighborIntel::nonAggression).orElse(false);
        double envoyVsPlayer = combatPowerOf(envoy) / Math.max(1.0, combatPowerOf(player));
        NeighborIntel playerIntel = brief.neighbors().stream()
                .filter(n -> n.civId() == player.getId()).findFirst().orElse(null);
        String commonEnemy = playerIntel == null ? "" : playerIntel.commonEnemyName();

        // 1. 有共同敌人且尚未结盟 -> 合纵求盟
        if (!allied && !commonEnemy.isBlank() && rel >= -10 && player.getCredibility() >= 45) {
            return new ProactiveOffer(envoy.getId(), EvolutionEngine.DiplomacyAction.ALLIANCE,
                    "【" + envoy.getName() + "】急使来朝：「" + commonEnemy + "」野心勃勃，愿与贵国缔盟共抗强敌！",
                    "共同敌国:" + commonEnemy);
        }
        // 2. 自身被强敌威胁 -> 求援/通商
        boolean threatenedByThird = brief.neighbors().stream()
                .anyMatch(n -> n.civId() != player.getId() && "强敌".equals(n.threatLevel()));
        if (threatenedByThird && rel >= 0 && !allied) {
            return new ProactiveOffer(envoy.getId(), EvolutionEngine.DiplomacyAction.AID,
                    "【" + envoy.getName() + "】遣使求援：强邻压境，望贵国施以援手，日后必有厚报。",
                    "强敌压境求援");
        }
        // 3. 实力远超且关系恶劣或玩家信誉破产 -> 勒索/最后通牒
        if (envoyVsPlayer >= 1.5 && !allied && !nonAgg && (rel <= -25 || player.getCredibility() < 40)) {
            String msg = player.getCredibility() < 40
                    ? "【" + envoy.getName() + "】冷言相告：贵国屡次违约失信，须让步赔礼以平吾国之怒！"
                    : "【" + envoy.getName() + "】下达最后通牒：大军已在边境集结，若不让步便兵戎相见！";
            return new ProactiveOffer(envoy.getId(), EvolutionEngine.DiplomacyAction.ULTIMATUM,
                    msg, player.getCredibility() < 40 ? "信誉破产施压" : "国力碾压勒索");
        }
        // 4. 极度仇恨且势均或占优 -> 宣战
        if (rel <= -55 && envoyVsPlayer >= 1.0 && !allied && !nonAgg) {
            return new ProactiveOffer(envoy.getId(), EvolutionEngine.DiplomacyAction.WAR,
                    "【" + envoy.getName() + "】怒撕国书：新仇旧恨今日一并清算，向你宣战！",
                    "仇恨满值开战");
        }
        // 5. 重商/和平性格且关系不错 -> 通商或送礼
        String p = envoy.getPersonality();
        if ((Civilization.PERSONALITY_MERCHANT.equals(p) || Civilization.PERSONALITY_PACIFIST.equals(p))
                && rel >= 5 && random.nextDouble() < 0.45) {
            var act = rel >= 40 ? EvolutionEngine.DiplomacyAction.GIFT : EvolutionEngine.DiplomacyAction.TRADE;
            String msg = act == EvolutionEngine.DiplomacyAction.GIFT
                    ? "【" + envoy.getName() + "】奉上厚礼，盼与贵国世代修好。"
                    : "【" + envoy.getName() + "】商队抵达，请求开通边境互市。";
            return new ProactiveOffer(envoy.getId(), act, msg, "和平互利通商");
        }
        return null;
    }

    // ==================== 辅助计算 ====================

    public static double combatPowerOf(Civilization c) {
        if (c == null || c.getPopulation() <= 0) return 0.0;
        return Math.max(1L, c.getPopulation())
                * (1.0 + c.getTechLevel() / 1000.0)
                * (0.6 + c.getMilitary() / 100.0);
    }

    private static Set<Long> borderingCivIds(World world, Civilization actor) {
        Set<Long> owners = new LinkedHashSet<>();
        for (Integer regionId : actor.getTerritory()) {
            Region r = world.getRegionMap().get(regionId);
            if (r == null) continue;
            for (Integer nid : r.getNeighbors()) {
                Region nr = world.getRegionMap().get(nid);
                if (nr != null && nr.getOwnerCivId() > 0 && nr.getOwnerCivId() != (int) actor.getId()) {
                    Civilization other = world.findCivilization(nr.getOwnerCivId());
                    if (other != null && other.getPopulation() > 0) {
                        owners.add(other.getId());
                    }
                }
            }
        }
        return owners;
    }

    private static Set<Long> topStrongestIds(List<Civilization> alive, long excludeId, int limit) {
        List<Civilization> sorted = new ArrayList<>();
        for (Civilization c : alive) {
            if (c.getId() != excludeId) sorted.add(c);
        }
        sorted.sort((a, b) -> Double.compare(combatPowerOf(b), combatPowerOf(a)));
        Set<Long> res = new LinkedHashSet<>();
        for (int i = 0; i < Math.min(limit, sorted.size()); i++) {
            res.add(sorted.get(i).getId());
        }
        return res;
    }

    private static int bestBorderDefenseBonus(World world, Civilization attacker, Civilization defender) {
        int best = 0;
        for (Integer rid : defender.getTerritory()) {
            Region r = world.getRegionMap().get(rid);
            if (r != null && world.borders(attacker, r)) {
                best = Math.max(best, r.getDefenseBonus());
            }
        }
        return best;
    }

    public static String findCommonEnemyName(List<Civilization> alive, Civilization a, Civilization b) {
        for (Civilization third : alive) {
            long tid = third.getId();
            if (tid == a.getId() || tid == b.getId()) continue;
            if (a.relationTo(tid) <= ENEMY_RELATION && b.relationTo(tid) <= ENEMY_RELATION) {
                return third.getName();
            }
        }
        return "";
    }

    private static Region findBestExpandRegion(World world, Civilization civ) {
        Region best = null;
        double bestScore = -1.0;
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned() && world.borders(civ, r)) {
                double s = TerrainCalculator.expansionScore(r);
                if (s > bestScore) {
                    bestScore = s;
                    best = r;
                }
            }
        }
        return best;
    }

    private static List<String> formatCivNames(World world, Set<Long> ids) {
        List<String> names = new ArrayList<>();
        for (Long id : ids) {
            Civilization c = world.findCivilization(id);
            if (c != null && c.getPopulation() > 0) names.add(c.getName());
        }
        return names;
    }

    private static Long pickHostileBorderTarget(World world, Civilization actor, List<Long> legalAttackIds) {
        Long best = null;
        int worstRel = Integer.MAX_VALUE;
        for (Long id : legalAttackIds) {
            int rel = actor.relationTo(id);
            if (rel <= ENEMY_RELATION && rel < worstRel) {
                worstRel = rel;
                best = id;
            }
        }
        return best;
    }

    private static Long findBorderPlayerCivId(World world, Civilization actor, Set<Integer> playerCivIds) {
        if (playerCivIds == null || playerCivIds.isEmpty()) return null;
        for (Long bid : borderingCivIds(world, actor)) {
            if (playerCivIds.contains(bid.intValue())) return bid;
        }
        return null;
    }

    private static boolean isPlayerTarget(long civId, Set<Integer> playerCivIds) {
        return playerCivIds != null && playerCivIds.contains((int) civId);
    }

    private static String inferLegacyAction(String text) {
        if (text.contains("修复") || text.contains("内政")) return "repair";
        if (text.contains("结盟") || text.contains("同盟")) return "ally";
        if (text.contains("背叛") || text.contains("毁约")) return "betray";
        if (text.contains("攻打") || text.contains("进攻")) return "attack";
        if (text.contains("扩张") || text.contains("占领") || text.contains("迁徙")) return "expand";
        if (text.contains("研究")) return "research";
        if (text.contains("按兵不动") || text.contains("观望")) return "nothing";
        return "develop";
    }

    private static Civilization findByText(World world, long excludeId, String text) {
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() != excludeId && text.contains(c.getName())) return c;
        }
        return null;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
