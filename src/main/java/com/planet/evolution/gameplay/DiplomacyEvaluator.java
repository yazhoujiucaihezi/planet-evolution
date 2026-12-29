package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Memory;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.EvolutionEngine;
import com.planet.evolution.simulation.GameEvent;

/**
 * 统一外交意愿评估服务：
 * - 拒绝“说了结盟就直接结盟 / 媾和必同意”；
 * - 按关系、性格、共同敌人、条约信任、混乱度与背叛记忆计算 0~100 意愿分与可解释理由；
 * - 分 ACCEPT(>=65) / CONDITIONAL(35~64，返回条件反提案) / REJECT(<35)。
 */
@Service
public class DiplomacyEvaluator {

    public static final int ACCEPT_THRESHOLD = 65;
    public static final int CONDITIONAL_THRESHOLD = 35;

    public record CounterOffer(String offerId, String action, long actorCivId, long targetCivId,
            String targetName, String requirementType, int costPoints, String summary, int expiresYear) {}

    public record EvaluationResult(String verdict, int score, List<String> reasons, CounterOffer counterOffer) {}

    public record AcceptResult(boolean ok, String message, String action, long targetCivId) {}

    private final World world;
    private final EvolutionEngine engine;
    private final WorldMapper worldMapper;
    private final WorldStateLock stateLock;
    private final PlayerService playerService;
    private final DiplomacyIntrigueService intrigueService;
    private final Map<String, CounterOffer> pendingCounterOffers = new ConcurrentHashMap<>();

    @Autowired
    public DiplomacyEvaluator(World world, EvolutionEngine engine, WorldMapper worldMapper,
            WorldStateLock stateLock, @Autowired(required = false) PlayerService playerService,
            @Autowired(required = false) DiplomacyIntrigueService intrigueService) {
        this.world = world;
        this.engine = engine;
        this.worldMapper = worldMapper;
        this.stateLock = stateLock == null ? new WorldStateLock() : stateLock;
        this.playerService = playerService;
        this.intrigueService = intrigueService;
    }

    public void clearPendingOffers() {
        pendingCounterOffers.clear();
    }

    /** 评估 AI 目标文明对 actor 发起的 alliance / trade / peace 请求的意愿。 */
    public EvaluationResult evaluate(Civilization actor, Civilization target, String rawAction) {
        String action = rawAction == null ? "" : rawAction.trim().toLowerCase();
        if (actor == null || target == null) {
            return new EvaluationResult("REJECT", 0, List.of("目标或发起文明无效"), null);
        }
        int rel = actor.relationTo(target.getId());
        int targetRel = target.relationTo(actor.getId());
        int effectiveRel = Math.round((rel + targetRel) / 2.0f);
        int chaos = engine == null ? 0 : engine.getChaosLevel();
        String personality = target.getPersonality() == null ? "" : target.getPersonality();
        int score;
        List<String> reasons = new ArrayList<>();

        switch (action) {
            case "alliance" -> {
                score = 20 + effectiveRel;
                reasons.add("当前关系 " + effectiveRel + (effectiveRel >= 25 ? "（信任良好）" : "（建议先通商/修好至 +25）"));
                int pMod = switch (personality) {
                    case Civilization.PERSONALITY_PACIFIST, Civilization.PERSONALITY_MERCHANT -> 10;
                    case Civilization.PERSONALITY_WARMONGER, Civilization.PERSONALITY_EXPANSIONIST -> -15;
                    case Civilization.PERSONALITY_ZEALOT -> -10;
                    default -> 0;
                };
                if (pMod != 0) {
                    score += pMod;
                    reasons.add(target.getName() + "性格为【" + target.personalityLabel() + "】(" + signed(pMod) + ")");
                }
                if (hasCommonEnemy(actor, target)) {
                    score += 20;
                    reasons.add("双方拥有共同敌国 (+20)");
                }
                if (intrigueService != null && intrigueService.hasNonAggression(actor.getId(), target.getId())) {
                    score += 15;
                    reasons.add("已缔结互不侵犯条约，具备信任基础 (+15)");
                }
                if (chaos >= 70) {
                    score -= 35;
                    reasons.add("你的世界混乱度高达 " + chaos + "，引发强烈戒心 (-35)");
                } else if (chaos >= 40) {
                    score -= 15;
                    reasons.add("你的世界混乱度偏高 (" + chaos + ") (-15)");
                }
                if (hasBetrayalMemory(target, actor.getId())) {
                    score -= 35;
                    reasons.add(target.getName() + "仍铭记你曾背叛过他们 (-35)");
                }
            }
            case "peace" -> {
                double actorPow = powerOf(actor);
                double targetPow = powerOf(target);
                double ratio = targetPow <= 0 ? 2.0 : actorPow / targetPow;
                score = 35 + Math.round(effectiveRel / 2.0f);
                reasons.add("当前关系 " + effectiveRel);
                if (ratio >= 1.2) {
                    score += 25;
                    reasons.add("我方国力占优，对方倾向止损停战 (+25)");
                } else if (ratio >= 0.8) {
                    score += 15;
                    reasons.add("双方势均力敌，具备议和空间 (+15)");
                } else {
                    score -= 20;
                    reasons.add(target.getName() + "自恃国力占优，不愿轻易罢兵 (-20)");
                }
                if (Civilization.PERSONALITY_PACIFIST.equals(personality)) {
                    score += 15;
                    reasons.add("对方崇尚和平 (+15)");
                } else if (Civilization.PERSONALITY_WARMONGER.equals(personality)) {
                    score -= 15;
                    reasons.add("对方好战成性 (-15)");
                }
            }
            case "trade" -> {
                score = 45 + effectiveRel;
                reasons.add("当前关系 " + effectiveRel);
                if (Civilization.PERSONALITY_MERCHANT.equals(personality)) {
                    score += 15;
                    reasons.add("对方重商乐于通商 (+15)");
                } else if (Civilization.PERSONALITY_ZEALOT.equals(personality)) {
                    score -= 10;
                    reasons.add("对方排斥异域商团 (-10)");
                }
                if (chaos >= 70) {
                    score -= 20;
                    reasons.add("世界混乱度过高，商路风险大 (-20)");
                }
            }
            default -> {
                return new EvaluationResult("REJECT", 0, List.of("不支持的外交动作：" + action), null);
            }
        }

        score = Math.max(0, Math.min(100, score));
        // CivAgent 国际信誉分修正（背盟/违约失信者难以结盟或低价媾和）
        int cred = actor.getCredibility();
        if (cred < 40) {
            score -= 25;
            reasons.add("你的国际信誉严重受损（信誉 " + cred + "），对方难以轻信 (-25)");
        } else if (cred < 65) {
            score -= 10;
            reasons.add("你的国际信誉偏低（信誉 " + cred + "）(-10)");
        } else if (cred >= 90) {
            score += 10;
            reasons.add("你素来恪守信义（信誉 " + cred + "）(+10)");
        }
        score = Math.max(0, Math.min(100, score));
        // 关系过低时即使其他条件凑分也不直接秒通商/秒结盟
        if ("alliance".equals(action) && effectiveRel < 15 && score >= ACCEPT_THRESHOLD) {
            score = ACCEPT_THRESHOLD - 5;
        }
        if ("trade".equals(action) && effectiveRel < -25) {
            score = Math.min(score, CONDITIONAL_THRESHOLD - 5);
        }

        if (score >= ACCEPT_THRESHOLD) {
            return new EvaluationResult("ACCEPT", score, reasons, null);
        }
        if (score >= CONDITIONAL_THRESHOLD) {
            CounterOffer offer = buildCounterOffer(actor, target, action, score);
            pendingCounterOffers.put(offer.offerId(), offer);
            return new EvaluationResult("CONDITIONAL", score, reasons, offer);
        }
        return new EvaluationResult("REJECT", score, reasons, null);
    }

    public AcceptResult acceptCounterOffer(String sessionId, String offerId) {
        if (offerId == null || offerId.isBlank()) {
            return new AcceptResult(false, "缺少反提案编号 offerId", null, 0);
        }
        return stateLock.withWriteLock(() -> {
            CounterOffer offer = pendingCounterOffers.get(offerId.trim());
            if (offer == null) {
                return new AcceptResult(false, "该外交反提案已失效或不存在", null, 0);
            }
            int currentYear = world.getYear();
            if (currentYear > offer.expiresYear()) {
                pendingCounterOffers.remove(offer.offerId());
                return new AcceptResult(false, "该反提案已过期，请重新发起外交", null, 0);
            }
            long actorId = resolvePlayerCivId(sessionId);
            if (actorId != offer.actorCivId()) {
                return new AcceptResult(false, "无权接受他人外交反提案", null, 0);
            }
            Civilization actor = world.findCivilization(actorId);
            Civilization target = world.findCivilization(offer.targetCivId());
            if (actor == null || target == null || actor.getPopulation() <= 0 || target.getPopulation() <= 0) {
                pendingCounterOffers.remove(offer.offerId());
                return new AcceptResult(false, "外交双方中有文明已灭亡", null, 0);
            }
            if (offer.costPoints() > 0) {
                if (actor.totalPoints() < offer.costPoints()) {
                    return new AcceptResult(false,
                            "资源点不足：对方要求至少 " + offer.costPoints() + " 点总资源作为诚意条件（当前 " + actor.totalPoints() + " 点）",
                            offer.action(), offer.targetCivId());
                }
                deductPoints(actor, offer.costPoints());
                target.addPoints(Civilization.POINT_PRODUCTION, Math.max(1, offer.costPoints() / 2));
            }
            pendingCounterOffers.remove(offer.offerId());
            actor.adjustCredibility(3);
            String msg;
            switch (offer.action()) {
                case "alliance" -> {
                    actor.formAlliance(target.getId());
                    target.formAlliance(actor.getId());
                    rememberBothWays(actor, target, currentYear, "结盟",
                            "我们接受条件并与" + target.getName() + "结盟",
                            "我们与" + actor.getName() + "结盟", 1.0, 25);
                    emit(currentYear, EventType.PLAYER_COMMAND,
                            "【缔盟】" + actor.getName() + " 满足条件后与 " + target.getName() + " 正式缔结同盟。", 65);
                    msg = "已履行条件（扣除 " + offer.costPoints() + " 资源点），" + target.getName() + " 同意与你结盟并共享视野！";
                }
                case "peace" -> {
                    int rel = actor.relationTo(target.getId());
                    rememberBothWays(actor, target, currentYear, "媾和",
                            "我们付出代价与" + target.getName() + "媾和",
                            actor.getName() + "向我们议和", 0.5, rel < 0 ? Math.min(20, -rel) : 8);
                    emit(currentYear, EventType.PLAYER_COMMAND,
                            "【议和】" + actor.getName() + " 向 " + target.getName() + " 履行条件达成停战。", 60);
                    msg = "已支付 " + offer.costPoints() + " 资源点诚意金，与 " + target.getName() + " 达成媾和！";
                }
                case "trade" -> {
                    actor.setResource(actor.getResource() + 5);
                    target.setResource(target.getResource() + 5);
                    rememberBothWays(actor, target, currentYear, "通商",
                            "我们与" + target.getName() + "开启通商",
                            "我们与" + actor.getName() + "开启通商", 0.5, 10);
                    emit(currentYear, EventType.PLAYER_COMMAND,
                            "【通商】" + actor.getName() + " 与 " + target.getName() + " 达成有条件通商。", 50);
                    msg = "已支付 " + offer.costPoints() + " 资源点保证金，与 " + target.getName() + " 开启通商（双方资源柱 +5）！";
                }
                default -> msg = "外交条件已履行。";
            }
            return new AcceptResult(true, msg, offer.action(), offer.targetCivId());
        });
    }

    private CounterOffer buildCounterOffer(Civilization actor, Civilization target, String action, int score) {
        int gap = Math.max(5, ACCEPT_THRESHOLD - score);
        int cost = Math.max(10, Math.min(40, Math.round(gap * 0.8f / 5.0f) * 5));
        String reqType = "TRIBUTE_POINTS";
        String summary = switch (action) {
            case "alliance" -> target.getName() + "认为信任尚浅，要求先献上 " + cost + " 点资源作为诚意金，再正式缔结同盟";
            case "peace" -> target.getName() + "要求你赔偿 " + cost + " 点资源作为停战条件";
            case "trade" -> target.getName() + "要求先缴纳 " + cost + " 点商路保证金以担保贸易安全";
            default -> target.getName() + "要求支付 " + cost + " 点资源";
        };
        String id = "CNT-" + UUID.randomUUID().toString().substring(0, 8);
        return new CounterOffer(id, action, actor.getId(), target.getId(), target.getName(),
                reqType, cost, summary, world.getYear() + 30);
    }

    private boolean hasCommonEnemy(Civilization a, Civilization b) {
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() == a.getId() || c.getId() == b.getId()) continue;
            if (a.relationTo(c.getId()) <= -25 && b.relationTo(c.getId()) <= -25) return true;
        }
        return false;
    }

    private static boolean hasBetrayalMemory(Civilization viewer, long actorCivId) {
        for (Memory m : viewer.getMemories()) {
            if (m.targetCivId() == (int) actorCivId && m.type() != null && m.type().contains("背叛")) {
                return true;
            }
        }
        return false;
    }

    private static double powerOf(Civilization c) {
        return Math.max(1L, c.getPopulation())
                * (1.0 + c.getTechLevel() / 1000.0)
                * (0.8 + c.getMilitary() / 250.0);
    }

    private static void deductPoints(Civilization civ, int target) {
        int remaining = target;
        List<String> order = List.of(Civilization.POINT_PRODUCTION, Civilization.POINT_FOOD,
                Civilization.POINT_CULTURE, Civilization.POINT_SCIENCE, Civilization.POINT_MILITARY);
        for (String t : order) {
            if (remaining <= 0) break;
            int have = civ.getPoints(t);
            int take = Math.min(have, remaining);
            if (take > 0) {
                civ.addPoints(t, -take);
                remaining -= take;
            }
        }
    }

    private void rememberBothWays(Civilization a, Civilization b, int year, String type,
            String ad, String bd, double s, int totalDelta) {
        exchangeMemory(a, b, year, type, ad, s, totalDelta);
        exchangeMemory(b, a, year, type, bd, s, totalDelta);
    }

    private void exchangeMemory(Civilization actor, Civilization target, int year,
            String type, String desc, double s, int totalDelta) {
        double c = Math.max(-1.0, Math.min(1.0, s));
        actor.remember(new Memory(year, type, (int) target.getId(), desc, c));
        int rest = totalDelta - (int) Math.round(c * 10);
        if (rest != 0) actor.adjustRelation(target.getId(), rest);
    }

    private long resolvePlayerCivId(String sessionId) {
        return playerService != null ? playerService.resolveCivId(sessionId) : 1L;
    }

    private void emit(int year, EventType type, String desc, int rarity) {
        if (worldMapper != null) worldMapper.insertEvent(new GameEvent(year, type, desc, rarity));
    }

    private static String signed(int n) {
        return (n > 0 ? "+" : "") + n;
    }
}
