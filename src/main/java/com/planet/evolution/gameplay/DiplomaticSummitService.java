package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.GameEvent;

/**
 * 国际峰会与大国斡旋停火系统：
 * 全球冲突雷达、和平斡旋 / 强压停火（直接中止围城战役）、四大国际多边峰会（气候/军控/经济/安全）与 AI 参会抵制评估。
 * 严格保持零 Spring 循环依赖：跨服务依赖通过 ObjectProvider 延迟解析。
 */
@Service
public class DiplomaticSummitService implements GameplayTickHook {

    public static final String TOPIC_CLIMATE = "CLIMATE_SUMMIT";
    public static final String TOPIC_ARMS = "NUCLEAR_ARMS_CONTROL";
    public static final String TOPIC_ECONOMY = "ECONOMIC_FORUM";
    public static final String TOPIC_SECURITY = "SECURITY_CONFERENCE";

    public static final String MODE_PEACE = "PEACE_BROKERING";
    public static final String MODE_PRESSURE = "ARMS_EMBARGO_PRESSURE";

    private static final int SUMMIT_COOLDOWN_YEARS = 5;
    private static final int MAX_HISTORY = 20;
    private static final double PRESSURE_COST_GOLD = 50.0;
    private static final int RARITY_MEDIATE = 65;
    private static final int RARITY_SUMMIT = 68;

    public record ConflictPair(long civAId, String civAName, long civBId, String civBName,
            int mutualRelation, boolean activeSiege, String severityLabel) {}

    public record SummitRecord(String id, int year, long hostCivId, String hostName,
            String topic, String topicLabel, String title, int invitedCount,
            int attendedCount, boolean succeeded, String outcomeSummary) {}

    public record MediationRecord(String id, int year, long mediatorCivId, String mediatorName,
            String civAName, String civBName, String mode, boolean succeeded, String summary) {}

    public record SummitState(boolean ok, long civId, String civName, int cooldownYearsLeft,
            List<ConflictPair> activeConflicts,
            List<GovernanceService.ForeignCivBrief> inviteCandidates,
            List<SummitRecord> recentSummits,
            List<MediationRecord> recentMediations) {}

    public record ActionResult(boolean ok, String message, SummitState state) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SummitSnapshot(Map<Long, Integer> lastSummitYearByCiv,
            List<SummitRecord> summits, List<MediationRecord> mediations) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;

    private final Map<Long, Integer> lastSummitYearByCiv = new LinkedHashMap<>();
    private final List<SummitRecord> recentSummits = new ArrayList<>();
    private final List<MediationRecord> recentMediations = new ArrayList<>();

    private volatile ObjectProvider<TradeGeoWarService> tradeGeoWarProvider;
    private volatile TradeGeoWarService directTradeGeoWar;
    private volatile ObjectProvider<MacroEconomyService> macroProvider;
    private volatile MacroEconomyService directMacro;

    @Autowired
    public DiplomaticSummitService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            @Autowired(required = false) PlayerService playerService) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.playerService = playerService;
    }

    @Autowired(required = false)
    public void setTradeGeoWarProvider(ObjectProvider<TradeGeoWarService> provider) {
        this.tradeGeoWarProvider = provider;
    }

    public void setTradeGeoWarService(TradeGeoWarService svc) {
        this.directTradeGeoWar = svc;
    }

    @Autowired(required = false)
    public void setMacroProvider(ObjectProvider<MacroEconomyService> provider) {
        this.macroProvider = provider;
    }

    public void setMacroEconomyService(MacroEconomyService svc) {
        this.directMacro = svc;
    }

    private TradeGeoWarService resolvedWar() {
        if (directTradeGeoWar != null) return directTradeGeoWar;
        return tradeGeoWarProvider != null ? tradeGeoWarProvider.getIfAvailable() : null;
    }

    private MacroEconomyService resolvedMacro() {
        if (directMacro != null) return directMacro;
        return macroProvider != null ? macroProvider.getIfAvailable() : null;
    }

    // ==================== 生命周期与存档钩子 ====================

    @Override
    public String stateKey() {
        return "diplomatic_summits";
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            lastSummitYearByCiv.clear();
            recentSummits.clear();
            recentMediations.clear();
        });
    }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> new SummitSnapshot(
                new LinkedHashMap<>(lastSummitYearByCiv),
                new ArrayList<>(recentSummits),
                new ArrayList<>(recentMediations)));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper mapper) {
        if (node == null || node.isNull()) return;
        try {
            SummitSnapshot snap = mapper.treeToValue(node, SummitSnapshot.class);
            stateLock.withWriteLock(() -> {
                lastSummitYearByCiv.clear();
                recentSummits.clear();
                recentMediations.clear();
                if (snap.lastSummitYearByCiv() != null) {
                    lastSummitYearByCiv.putAll(snap.lastSummitYearByCiv());
                }
                if (snap.summits() != null) {
                    recentSummits.addAll(snap.summits());
                }
                if (snap.mediations() != null) {
                    recentMediations.addAll(snap.mediations());
                }
            });
        } catch (Exception ignored) {
            // 存档字段兼容：解析失败保留空历史
        }
    }

    // ==================== 查询接口 ====================

    public SummitState getState(String sessionId) {
        return stateLock.withReadLock(() -> buildStateLocked(resolvePlayerCivId(sessionId)));
    }

    // ==================== 大国斡旋停火 ====================

    public ActionResult mediateConflict(String sessionId, long civAId, long civBId, String rawMode) {
        String mode = MODE_PRESSURE.equalsIgnoreCase(rawMode == null ? "" : rawMode.trim())
                ? MODE_PRESSURE : MODE_PEACE;
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization player = world.findCivilization(pid);
            if (player == null || player.getPopulation() <= 0) {
                return new ActionResult(false, "找不到存活的玩家文明", null);
            }
            if (civAId == civBId || civAId == pid || civBId == pid) {
                return new ActionResult(false, "请选择两个不同的他国进行斡旋停火", buildStateLocked(pid));
            }
            Civilization a = world.findCivilization(civAId);
            Civilization b = world.findCivilization(civBId);
            if (a == null || b == null || a.getPopulation() <= 0 || b.getPopulation() <= 0) {
                return new ActionResult(false, "目标文明已覆灭或不存在", buildStateLocked(pid));
            }

            TradeGeoWarService warSvc = resolvedWar();
            boolean activeSiege = hasActiveSiege(warSvc, civAId, civBId);
            int curAB = a.relationTo(civBId);
            int curBA = b.relationTo(civAId);
            int minRel = Math.min(curAB, curBA);
            boolean bothAtWar = a.isWarThisYear() && b.isWarThisYear();
            if (!activeSiege && minRel > -15 && !bothAtWar) {
                return new ActionResult(false,
                        "「" + a.getName() + "」与「" + b.getName() + "」目前关系尚算平稳（关系 " + minRel + "），无需大国斡旋",
                        buildStateLocked(pid));
            }

            MacroEconomyService macro = resolvedMacro();
            if (MODE_PRESSURE.equals(mode) && macro != null) {
                if (macro.getTreasury(pid) < PRESSURE_COST_GOLD) {
                    return new ActionResult(false,
                            "强压停火与安全担保需要 " + Math.round(PRESSURE_COST_GOLD) + " 国库储备（当前 " + Math.round(macro.getTreasury(pid)) + "）",
                            buildStateLocked(pid));
                }
                macro.adjustTreasury(pid, -PRESSURE_COST_GOLD);
            }

            int year = world.getYear();
            double score;
            boolean succeeded;
            String summary;
            if (MODE_PRESSURE.equals(mode)) {
                score = 65.0
                        + (player.getPrestige() - 30) * 0.4
                        + player.getTerritory().size() * 4.0
                        + player.getTechLevel() / 40.0;
                succeeded = score >= 55.0;
                if (succeeded) {
                    int halted = warSvc != null ? warSvc.ceasefireBetween(civAId, civBId) : 0;
                    int liftAB = Math.max(15, -5 - curAB);
                    int liftBA = Math.max(15, -5 - curBA);
                    a.adjustRelation(civBId, liftAB);
                    b.adjustRelation(civAId, liftBA);
                    player.setPrestige(player.getPrestige() + 10);
                    player.setCredibility(player.getCredibility() + 4);
                    // 强压会得罪实力更强/主攻的一方
                    Civilization stronger = powerProxy(a) >= powerProxy(b) ? a : b;
                    player.adjustRelation(stronger.getId(), -6);
                    stronger.adjustRelation(pid, -6);
                    summary = "强压停火成功（筹码分 " + Math.round(score) + "）：中止围城 " + halted + " 场，"
                            + a.getName() + " 与 " + b.getName() + " 被迫停战；我方威望 +10、信誉 +4，但与 "
                            + stronger.getName() + " 关系 -6。";
                } else {
                    player.setCredibility(player.getCredibility() - 2);
                    summary = "强压停火失败（筹码分 " + Math.round(score) + " < 55）：双方无视警告继续冲突，我方信誉 -2。";
                }
            } else {
                score = 40.0
                        + (player.getCredibility() - 50) * 0.6
                        + player.getPrestige() * 0.25
                        + (player.relationTo(civAId) + player.relationTo(civBId)) * 0.35
                        + (player.isAlliedWith(civAId) ? 15.0 : 0.0)
                        + (player.isAlliedWith(civBId) ? 15.0 : 0.0);
                succeeded = score >= 45.0;
                if (succeeded) {
                    int halted = warSvc != null ? warSvc.ceasefireBetween(civAId, civBId) : 0;
                    int liftAB = Math.max(15, -curAB);
                    int liftBA = Math.max(15, -curBA);
                    a.adjustRelation(civBId, liftAB);
                    b.adjustRelation(civAId, liftBA);
                    player.setPrestige(player.getPrestige() + 15);
                    player.setCredibility(player.getCredibility() + 6);
                    player.addPoints(Civilization.POINT_CULTURE, 12);
                    player.adjustRelation(civAId, 6);
                    a.adjustRelation(pid, 6);
                    player.adjustRelation(civBId, 6);
                    b.adjustRelation(pid, 6);
                    summary = "和平斡旋成功（意愿分 " + Math.round(score) + "）：促成停火并中止围城 " + halted
                            + " 场；我方威望 +15、信誉 +6、文化 +12，且与双方关系各 +6。";
                } else {
                    player.setCredibility(player.getCredibility() - 2);
                    summary = "和平斡旋失败（意愿分 " + Math.round(score) + " < 45）：双方积怨过深拒不签字，我方信誉 -2。";
                }
            }

            MediationRecord rec = new MediationRecord(
                    "MED-" + UUID.randomUUID().toString().substring(0, 6),
                    year, pid, player.getName(), a.getName(), b.getName(), mode, succeeded, summary);
            recentMediations.add(0, rec);
            trimHistory(recentMediations);
            emitEvent(year, EventType.PLAYER_COMMAND, succeeded ? RARITY_MEDIATE : 52,
                    "【国际斡旋】" + player.getName() + " 介入 " + a.getName() + " 与 " + b.getName() + " 冲突：" + summary);
            return new ActionResult(succeeded, summary, buildStateLocked(pid));
        });
    }

    // ==================== 召开多边国际峰会 ====================

    public ActionResult conveneSummit(String sessionId, String rawTopic, String customTitle, List<Long> invitedCivIds) {
        String topic = normalizeTopic(rawTopic);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization player = world.findCivilization(pid);
            if (player == null || player.getPopulation() <= 0) {
                return new ActionResult(false, "找不到存活的玩家文明", null);
            }
            int year = world.getYear();
            int lastYear = lastSummitYearByCiv.getOrDefault(pid, -999);
            int cd = Math.max(0, SUMMIT_COOLDOWN_YEARS - (year - lastYear));
            if (cd > 0) {
                return new ActionResult(false, "国际峰会筹备冷却中，还需 " + cd + " 年方可再次主办", buildStateLocked(pid));
            }

            List<Civilization> invitees = new ArrayList<>();
            if (invitedCivIds == null || invitedCivIds.isEmpty()) {
                for (Civilization c : world.aliveCivilizations()) {
                    if (c.getId() != pid) invitees.add(c);
                }
            } else {
                Set<Long> dedup = new HashSet<>();
                for (Long id : invitedCivIds) {
                    if (id == null || id == pid || !dedup.add(id)) continue;
                    Civilization c = world.findCivilization(id);
                    if (c != null && c.getPopulation() > 0) invitees.add(c);
                }
            }
            if (invitees.isEmpty()) {
                return new ActionResult(false, "至少需要邀请 1 个存活的外国文明才能召开峰会", buildStateLocked(pid));
            }

            List<Civilization> attended = new ArrayList<>();
            List<String> boycottedNames = new ArrayList<>();
            for (Civilization inv : invitees) {
                double attendScore = 50.0
                        + inv.relationTo(pid)
                        + (player.isAlliedWith(inv.getId()) ? 30.0 : 0.0)
                        + (player.getCredibility() - 50) * 0.4
                        + topicPersonalityBonus(inv, topic);
                if (attendScore >= 35.0) {
                    attended.add(inv);
                } else {
                    boycottedNames.add(inv.getName());
                }
            }

            int required = Math.max(1, (int) Math.ceil(invitees.size() * 0.5));
            boolean succeeded = attended.size() >= required;
            String label = topicLabel(topic);
            String title = (customTitle == null || customTitle.isBlank())
                    ? (year + "年" + player.getName() + label)
                    : customTitle.trim();
            if (title.length() > 36) title = title.substring(0, 36);

            String outcome;
            if (succeeded) {
                outcome = applySummitOutcome(player, attended, topic, boycottedNames);
            } else {
                player.setCredibility(player.getCredibility() - 3);
                outcome = "参会不足（仅 " + attended.size() + "/" + invitees.size() + " 国出席，"
                        + "未达过半门槛），峰会流产；主办国信誉 -3"
                        + (boycottedNames.isEmpty() ? "。" : "（抵制：" + String.join("、", boycottedNames) + "）。");
            }

            lastSummitYearByCiv.put(pid, year);
            SummitRecord rec = new SummitRecord(
                    "SUM-" + UUID.randomUUID().toString().substring(0, 6),
                    year, pid, player.getName(), topic, label, title,
                    invitees.size(), attended.size(), succeeded, outcome);
            recentSummits.add(0, rec);
            trimHistory(recentSummits);
            emitEvent(year, EventType.PLAYER_COMMAND, succeeded ? RARITY_SUMMIT : 55,
                    "【" + title + "】" + outcome);
            return new ActionResult(succeeded, "「" + title + "」：" + outcome, buildStateLocked(pid));
        });
    }

    private String applySummitOutcome(Civilization host, List<Civilization> attended, String topic,
            List<String> boycottedNames) {
        long pid = host.getId();
        String base = "达成共识（" + attended.size() + " 国参会"
                + (boycottedNames.isEmpty() ? "" : "，" + String.join("、", boycottedNames) + " 抵制")
                + "）：";
        MacroEconomyService macro = resolvedMacro();
        return switch (topic) {
            case TOPIC_CLIMATE -> {
                Planet planet = world.getPlanet();
                double cut = 18.0 + attended.size() * 3.0;
                if (planet != null) {
                    planet.setCarbonLevel(Math.max(200.0, planet.getCarbonLevel() - cut));
                }
                host.addPoints(Civilization.POINT_SCIENCE, 10);
                host.addPoints(Civilization.POINT_CULTURE, 6);
                for (Civilization c : attended) {
                    c.addPoints(Civilization.POINT_SCIENCE, 10);
                    c.addPoints(Civilization.POINT_CULTURE, 6);
                    host.adjustRelation(c.getId(), 8);
                    c.adjustRelation(pid, 8);
                }
                yield base + "全球碳排放削减 " + Math.round(cut) + " ppm，各方科学 +10、文化 +6、对主办国关系 +8。";
            }
            case TOPIC_ARMS -> {
                host.setUnrest(host.getUnrest() - 6);
                host.setCredibility(host.getCredibility() + 5);
                host.setPrestige(host.getPrestige() + 8);
                host.addPoints(Civilization.POINT_CULTURE, 10);
                for (Civilization c : attended) {
                    c.setUnrest(c.getUnrest() - 6);
                    c.setCredibility(c.getCredibility() + 5);
                    c.addPoints(Civilization.POINT_CULTURE, 10);
                    host.adjustRelation(c.getId(), 6);
                    c.adjustRelation(pid, 6);
                }
                yield base + "签署军控框架，各方民怨 -6、信誉 +5、文化 +10；主办国威望 +8。";
            }
            case TOPIC_ECONOMY -> {
                if (macro != null) macro.adjustTreasury(pid, 45.0);
                host.addPoints(Civilization.POINT_PRODUCTION, 8);
                for (Civilization c : attended) {
                    if (macro != null) macro.adjustTreasury(c.getId(), 45.0);
                    c.addPoints(Civilization.POINT_PRODUCTION, 8);
                    host.adjustRelation(c.getId(), 6);
                    c.adjustRelation(pid, 6);
                }
                yield base + "达成关税与投资便利化协议，各方国库 +45、工业 +8、对主办国关系 +6。";
            }
            default -> {
                host.setPrestige(host.getPrestige() + 12);
                host.addPoints(Civilization.POINT_MILITARY, 10);
                for (Civilization c : attended) {
                    host.adjustRelation(c.getId(), 10);
                    c.adjustRelation(pid, 10);
                }
                for (int i = 0; i < attended.size(); i++) {
                    for (int j = i + 1; j < attended.size(); j++) {
                        attended.get(i).adjustRelation(attended.get(j).getId(), 6);
                        attended.get(j).adjustRelation(attended.get(i).getId(), 6);
                    }
                }
                yield base + "发表多边安全宣言，与会国互信 +6、对主办国关系 +10；主办国威望 +12、军事 +10。";
            }
        };
    }

    // ==================== 内部工具 ====================

    private SummitState buildStateLocked(long pid) {
        Civilization player = world.findCivilization(pid);
        if (player == null || player.getPopulation() <= 0) {
            return new SummitState(false, -1L, "", 0, List.of(), List.of(), List.of(), List.of());
        }
        TradeGeoWarService warSvc = resolvedWar();
        Set<String> siegeKeys = new HashSet<>();
        if (warSvc != null) {
            for (long[] pair : warSvc.activeWarPairs()) {
                siegeKeys.add(pair[0] + ":" + pair[1]);
            }
        }

        List<Civilization> foreign = new ArrayList<>();
        List<GovernanceService.ForeignCivBrief> candidates = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() == pid) continue;
            foreign.add(c);
            candidates.add(new GovernanceService.ForeignCivBrief(c.getId(), c.getName(),
                    player.relationTo(c.getId()), player.isAlliedWith(c.getId()), c.getTerritory().size()));
        }

        List<ConflictPair> conflicts = new ArrayList<>();
        for (int i = 0; i < foreign.size(); i++) {
            for (int j = i + 1; j < foreign.size(); j++) {
                Civilization a = foreign.get(i);
                Civilization b = foreign.get(j);
                long lo = Math.min(a.getId(), b.getId());
                long hi = Math.max(a.getId(), b.getId());
                boolean activeSiege = siegeKeys.contains(lo + ":" + hi);
                int minRel = Math.min(a.relationTo(b.getId()), b.relationTo(a.getId()));
                boolean bothAtWar = a.isWarThisYear() && b.isWarThisYear();
                if (!activeSiege && minRel > -25 && !bothAtWar) continue;
                String severity = activeSiege ? "热战围城" : (minRel <= -50 ? "剑拔弩张" : "边境紧张");
                conflicts.add(new ConflictPair(a.getId(), a.getName(), b.getId(), b.getName(),
                        minRel, activeSiege, severity));
            }
        }
        conflicts.sort(Comparator.comparing(ConflictPair::activeSiege).reversed()
                .thenComparingInt(ConflictPair::mutualRelation));

        int lastYear = lastSummitYearByCiv.getOrDefault(pid, -999);
        int cd = Math.max(0, SUMMIT_COOLDOWN_YEARS - (world.getYear() - lastYear));
        return new SummitState(true, pid, player.getName(), cd, conflicts, candidates,
                new ArrayList<>(recentSummits), new ArrayList<>(recentMediations));
    }

    private static boolean hasActiveSiege(TradeGeoWarService warSvc, long civAId, long civBId) {
        if (warSvc == null) return false;
        long lo = Math.min(civAId, civBId);
        long hi = Math.max(civAId, civBId);
        for (long[] pair : warSvc.activeWarPairs()) {
            if (pair[0] == lo && pair[1] == hi) return true;
        }
        return false;
    }

    private static double topicPersonalityBonus(Civilization c, String topic) {
        String p = c.personalityLabel();
        if (p == null) return 0.0;
        return switch (topic) {
            case TOPIC_CLIMATE -> (p.contains("和平") || p.contains("科研") || p.contains("生态")) ? 12.0 : 0.0;
            case TOPIC_ARMS -> (p.contains("和平") || p.contains("外交")) ? 12.0 : (p.contains("好战") || p.contains("扩张") ? -10.0 : 0.0);
            case TOPIC_ECONOMY -> (p.contains("商业") || p.contains("贸易") || p.contains("务实")) ? 14.0 : 0.0;
            default -> (p.contains("扩张") || p.contains("军事") || p.contains("好战")) ? 8.0 : 0.0;
        };
    }

    private static double powerProxy(Civilization c) {
        return c.getTerritory().size() * 100.0 + c.getTechLevel() + c.getPopulation() / 500.0;
    }

    public static String normalizeTopic(String raw) {
        String t = raw == null ? "" : raw.trim().toUpperCase();
        return switch (t) {
            case TOPIC_ARMS, "ARMS", "NUCLEAR" -> TOPIC_ARMS;
            case TOPIC_ECONOMY, "ECONOMY", "TRADE" -> TOPIC_ECONOMY;
            case TOPIC_SECURITY, "SECURITY" -> TOPIC_SECURITY;
            default -> TOPIC_CLIMATE;
        };
    }

    public static String topicLabel(String topic) {
        return switch (normalizeTopic(topic)) {
            case TOPIC_ARMS -> "战略军控峰会";
            case TOPIC_ECONOMY -> "世界经济论坛";
            case TOPIC_SECURITY -> "多边安全会议";
            default -> "全球气候峰会";
        };
    }

    private static <T> void trimHistory(List<T> list) {
        while (list.size() > MAX_HISTORY) {
            list.remove(list.size() - 1);
        }
    }

    private long resolvePlayerCivId(String sessionId) {
        if (playerService != null) return playerService.resolveCivId(sessionId);
        List<Civilization> alive = world.aliveCivilizations();
        return alive.isEmpty() ? 1L : alive.get(0).getId();
    }

    private void emitEvent(int year, EventType type, int rarity, String msg) {
        worldMapper.insertEvent(new GameEvent(year, type, msg, rarity));
    }
}
