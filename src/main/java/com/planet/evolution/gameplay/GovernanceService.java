package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.ai.AiNarrator;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.GameEvent;

/**
 * 真国执政与自由国策核心服务：
 * <ul>
 *   <li>六大现实政策杠杆（税制、兵役、财政倾斜、对外开放、能源环保、舆论治理）；</li>
 *   <li>五大国内民意阶层实时博弈（平民、军方、学界、商界、保守派）；</li>
 *   <li>最多 8 条可自由颁布/废止的持久国策（AI 与离线双轨评估双刃剑后果）；</li>
 *   <li>行省直辖治理（迁都、投资基建、筑防要塞、开仓赈济、和平赠地）；</li>
 *   <li>国际主权暗棋（改国号格言、对外援助、经济制裁、外交离间）。</li>
 * </ul>
 * 严格保持零循环依赖：不依赖 EvolutionEngine、ChatController、WorldController 或 TradeGeoWarService。
 */
@Service
public class GovernanceService implements GameplayTickHook {

    public static final int MAX_DECREES_PER_CIV = 8;
    private static final int RARITY_GOV = 52;
    private static final int RARITY_DECREE = 62;
    private static final int RARITY_FOREIGN = 64;

    public static final String FACTION_CITIZENS = "CITIZENS";
    public static final String FACTION_MILITARY = "MILITARY";
    public static final String FACTION_ACADEMIA = "ACADEMIA";
    public static final String FACTION_MERCHANTS = "MERCHANTS";
    public static final String FACTION_CONSERVATIVES = "CONSERVATIVES";

    private static final List<String> FACTION_ORDER = List.of(
            FACTION_CITIZENS, FACTION_MILITARY, FACTION_ACADEMIA, FACTION_MERCHANTS, FACTION_CONSERVATIVES);
    private static final Map<String, String> FACTION_LABELS = Map.of(
            FACTION_CITIZENS, "平民与劳工",
            FACTION_MILITARY, "军方与鹰派",
            FACTION_ACADEMIA, "学界与工程师",
            FACTION_MERCHANTS, "商界与财阀",
            FACTION_CONSERVATIVES, "地方与保守派"
    );

    public record PolicyOption(String key, String value, String label, String effectHint) {}

    public static final Map<String, String> LEVER_LABELS;
    public static final Map<String, List<PolicyOption>> POLICY_CATALOG;

    static {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("taxPolicy", "税制");
        labels.put("militaryPosture", "兵役");
        labels.put("spendingFocus", "财政倾斜");
        labels.put("tradeOpenness", "对外开放");
        labels.put("environmentPolicy", "能源环保");
        labels.put("mediaPolicy", "舆论治理");
        LEVER_LABELS = Map.copyOf(labels);

        Map<String, List<PolicyOption>> cat = new LinkedHashMap<>();
        cat.put("taxPolicy", List.of(
                new PolicyOption("taxPolicy", "LOW", "轻徭薄赋", "粮+1.0 文+0.6 民怨-2/5y · 产-0.6"),
                new PolicyOption("taxPolicy", "NORMAL", "稳健税制", "均衡财政与民心"),
                new PolicyOption("taxPolicy", "HIGH", "战时重税", "产+1.4 军+0.8 · 民怨+2/5y"),
                new PolicyOption("taxPolicy", "EXTREME", "严苛搜刮", "产+2.6 军+1.4 · 民怨+4/5y 平民怒")));
        cat.put("militaryPosture", List.of(
                new PolicyOption("militaryPosture", "DISARMED", "和平裁军", "文+1.0 科+0.6 民怨-1 · 军-0.8"),
                new PolicyOption("militaryPosture", "VOLUNTEER", "职业常备军", "均衡国防开支"),
                new PolicyOption("militaryPosture", "CONSCRIPTION", "义务兵役制", "军+1.4 · 粮-0.5 民怨+1/5y"),
                new PolicyOption("militaryPosture", "TOTAL_WAR", "总体战动员", "军+2.6 产+1.0 · 粮-1.2 科-0.8 民怨+3/5y")));
        cat.put("spendingFocus", List.of(
                new PolicyOption("spendingFocus", "BALANCED", "均衡预算", "各项稳步发展"),
                new PolicyOption("spendingFocus", "EDUCATION", "科教兴国", "科+1.8 文+0.4 · 军-0.3"),
                new PolicyOption("spendingFocus", "WELFARE", "民生福利", "粮+1.4 文+0.6 民怨-2/5y · 产-0.5"),
                new PolicyOption("spendingFocus", "INDUSTRY", "重工基建", "产+1.8 · CO₂+0.8/y"),
                new PolicyOption("spendingFocus", "MILITARY_FIRST", "军工复合体", "军+1.8 产+0.4 · 粮-0.4 民怨+1/5y")));
        cat.put("tradeOpenness", List.of(
                new PolicyOption("tradeOpenness", "ISOLATION", "闭关锁国", "守旧安稳 民怨-1/5y · 科-0.8 产-0.8"),
                new PolicyOption("tradeOpenness", "PROTECTIONISM", "关税保护", "产+0.8 粮+0.4 · 文-0.2"),
                new PolicyOption("tradeOpenness", "FREE_TRADE", "自由贸易", "产+0.8 科+0.6 文+0.6 外交+1")));
        cat.put("environmentPolicy", List.of(
                new PolicyOption("environmentPolicy", "COAL_BOOM", "粗放开发", "产+1.8 · CO₂+1.6/y 民怨+1/5y"),
                new PolicyOption("environmentPolicy", "BALANCED", "统筹环保", "排放与增长基本平衡"),
                new PolicyOption("environmentPolicy", "GREEN_NEW_DEAL", "绿色转型", "CO₂-1.8/y 科+0.8 粮+0.4 · 产-0.7")));
        cat.put("mediaPolicy", List.of(
                new PolicyOption("mediaPolicy", "CENSORSHIP", "铁腕管控", "民怨-2/5y 军+0.4 · 科-0.8 信誉-1/10y"),
                new PolicyOption("mediaPolicy", "STATE_MEDIA", "舆论引导", "稳健宣传口径"),
                new PolicyOption("mediaPolicy", "FREE_PRESS", "言论自由", "科+1.0 文+1.0 信誉+1/10y · 民怨+1/5y")));
        POLICY_CATALOG = Map.copyOf(cat);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ActiveDecree(String id, long civId, String title, String content, String summary,
            int enactedYear, int durationYears,
            double foodPerYear, double prodPerYear, double sciPerYear, double milPerYear, double culPerYear,
            int unrestPer5Yr, double carbonPerYear,
            Map<String, Integer> factionMods) {}

    public record FactionView(String id, String label, int approval, String mood, String reason, boolean suppressed) {}

    public record GovBonusSummary(double foodPerYear, double prodPerYear, double sciPerYear,
            double milPerYear, double culPerYear, double carbonPerYear, int unrestPer5Yr,
            int activeDecreeCount, int avgApproval) {
        public static final GovBonusSummary ZERO = new GovBonusSummary(0, 0, 0, 0, 0, 0, 0, 0, 60);
    }

    public record ForeignCivBrief(long civId, String name, int relation, boolean allied, int territoryCount) {}

    public record GovernanceState(boolean ok, long civId, String civName, String motto,
            Integer capitalRegionId, String capitalRegionName,
            Map<String, String> policies, Map<String, String> leverLabels,
            Map<String, List<PolicyOption>> policyCatalog,
            List<ActiveDecree> decrees, List<FactionView> factions,
            int avgApproval, GovBonusSummary annualBonus, List<ForeignCivBrief> otherCivs) {}

    public record ActionResult(boolean ok, String message, GovernanceState state) {}
    public record DecreeResult(boolean ok, String message, ActiveDecree decree, GovernanceState state) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class CivGovState {
        public String motto = "";
        public String taxPolicy = "NORMAL";
        public String militaryPosture = "VOLUNTEER";
        public String spendingFocus = "BALANCED";
        public String tradeOpenness = "FREE_TRADE";
        public String environmentPolicy = "BALANCED";
        public String mediaPolicy = "STATE_MEDIA";
        public List<ActiveDecree> decrees = new ArrayList<>();
        public Map<String, Integer> factionTempBonus = new LinkedHashMap<>();
        public Map<String, Integer> suppressedUntilYear = new LinkedHashMap<>();
        public Map<String, Double> negativeCarry = new LinkedHashMap<>();

        public Map<String, String> policyMap() {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("taxPolicy", taxPolicy);
            m.put("militaryPosture", militaryPosture);
            m.put("spendingFocus", spendingFocus);
            m.put("tradeOpenness", tradeOpenness);
            m.put("environmentPolicy", environmentPolicy);
            m.put("mediaPolicy", mediaPolicy);
            return m;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GovernanceSnapshot(Map<Long, CivGovState> civs,
            Map<Integer, Integer> regionForts, Map<Integer, Integer> regionInfras) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;
    private final AiNarrator aiNarrator;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<Long, CivGovState> statesByCiv = new ConcurrentHashMap<>();

    @Autowired
    public GovernanceService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            @Autowired(required = false) PlayerService playerService,
            @Autowired(required = false) AiNarrator aiNarrator) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.playerService = playerService;
        this.aiNarrator = aiNarrator;
    }

    // ==================== 演化钩子与存档持久化 ====================

    @Override
    public String stateKey() { return "governance"; }

    @Override
    public void onTick(int year) {
        List<Civilization> alive = world.aliveCivilizations();
        if (alive.isEmpty()) return;
        Planet planet = world.getPlanet();
        double totalCarbonDelta = 0.0;

        for (Civilization civ : alive) {
            long cid = civ.getId();
            boolean hasCustom = statesByCiv.containsKey(cid);
            boolean hasInfra = hasAnyInfra(civ);
            boolean isPlayer = isPlayerCiv(cid);
            if (!hasCustom && !hasInfra && !isPlayer) continue;

            CivGovState gs = statesByCiv.computeIfAbsent(cid, k -> new CivGovState());
            if (gs.decrees != null && !gs.decrees.isEmpty()) {
                List<ActiveDecree> expired = new ArrayList<>();
                gs.decrees.removeIf(d -> {
                    boolean done = d.durationYears() > 0 && year >= d.enactedYear() + d.durationYears();
                    if (done) expired.add(d);
                    return done;
                });
                for (ActiveDecree d : expired) {
                    emitEvent(year, EventType.PLAYER_COMMAND, RARITY_GOV,
                            civ.getName() + " 的定时国策「" + d.title() + "」已届满结束。");
                }
            }

            GovBonusSummary bonus = computeBonusLocked(civ, gs, year);
            applyPointDelta(civ, gs, Civilization.POINT_FOOD, bonus.foodPerYear());
            applyPointDelta(civ, gs, Civilization.POINT_PRODUCTION, bonus.prodPerYear());
            applyPointDelta(civ, gs, Civilization.POINT_SCIENCE, bonus.sciPerYear());
            applyPointDelta(civ, gs, Civilization.POINT_MILITARY, bonus.milPerYear());
            applyPointDelta(civ, gs, Civilization.POINT_CULTURE, bonus.culPerYear());
            totalCarbonDelta += bonus.carbonPerYear();

            if (year > 0 && year % 5 == 0) {
                if (bonus.unrestPer5Yr() != 0) civ.addUnrest(bonus.unrestPer5Yr());
                decayFactionTemp(gs);
                applyFactionFrictionLocked(civ, gs, year, isPlayer);
            }
            if (year > 0 && year % 10 == 0) {
                if ("FREE_PRESS".equals(gs.mediaPolicy)) civ.adjustCredibility(1);
                else if ("CENSORSHIP".equals(gs.mediaPolicy)) civ.adjustCredibility(-1);

                int relDrift = 0;
                if ("DISARMED".equals(gs.militaryPosture) || "FREE_TRADE".equals(gs.tradeOpenness)) relDrift += 1;
                if ("TOTAL_WAR".equals(gs.militaryPosture)) relDrift -= 1;
                if (relDrift != 0) {
                    for (Civilization other : alive) {
                        if (other.getId() != cid) {
                            civ.adjustRelation(other.getId(), relDrift);
                            other.adjustRelation(cid, relDrift);
                        }
                    }
                }
            }
        }
        if (Math.abs(totalCarbonDelta) >= 0.001 && planet != null) {
            planet.setCarbonLevel(planet.getCarbonLevel() + totalCarbonDelta);
        }
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            statesByCiv.clear();
            for (Region r : world.getRegionMap().all()) {
                r.setFortBonus(0);
                r.setInfraLevel(0);
            }
        });
    }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> {
            Map<Long, CivGovState> copy = new LinkedHashMap<>();
            statesByCiv.forEach((cid, gs) -> {
                CivGovState c = new CivGovState();
                c.motto = gs.motto;
                c.taxPolicy = gs.taxPolicy;
                c.militaryPosture = gs.militaryPosture;
                c.spendingFocus = gs.spendingFocus;
                c.tradeOpenness = gs.tradeOpenness;
                c.environmentPolicy = gs.environmentPolicy;
                c.mediaPolicy = gs.mediaPolicy;
                c.decrees = new ArrayList<>(gs.decrees == null ? List.of() : gs.decrees);
                c.factionTempBonus = new LinkedHashMap<>(gs.factionTempBonus == null ? Map.of() : gs.factionTempBonus);
                c.suppressedUntilYear = new LinkedHashMap<>(gs.suppressedUntilYear == null ? Map.of() : gs.suppressedUntilYear);
                c.negativeCarry = new LinkedHashMap<>(gs.negativeCarry == null ? Map.of() : gs.negativeCarry);
                copy.put(cid, c);
            });
            Map<Integer, Integer> forts = new LinkedHashMap<>();
            Map<Integer, Integer> infras = new LinkedHashMap<>();
            for (Region r : world.getRegionMap().all()) {
                if (r.getFortBonus() > 0) forts.put(r.getId(), r.getFortBonus());
                if (r.getInfraLevel() > 0) infras.put(r.getId(), r.getInfraLevel());
            }
            return new GovernanceSnapshot(copy, forts, infras);
        });
    }

    @Override
    public void importState(JsonNode node, ObjectMapper om) {
        GovernanceSnapshot snap;
        try { snap = om.treeToValue(node, GovernanceSnapshot.class); }
        catch (Exception e) { throw new IllegalStateException("恢复国家执政台存档失败", e); }
        if (snap == null) return;
        stateLock.withWriteLock(() -> {
            statesByCiv.clear();
            if (snap.civs() != null) {
                snap.civs().forEach((cid, gs) -> {
                    if (cid == null || gs == null) return;
                    if (gs.decrees == null) gs.decrees = new ArrayList<>();
                    if (gs.factionTempBonus == null) gs.factionTempBonus = new LinkedHashMap<>();
                    if (gs.suppressedUntilYear == null) gs.suppressedUntilYear = new LinkedHashMap<>();
                    if (gs.negativeCarry == null) gs.negativeCarry = new LinkedHashMap<>();
                    if (gs.motto == null) gs.motto = "";
                    statesByCiv.put(cid, gs);
                });
            }
            if (snap.regionForts() != null) {
                snap.regionForts().forEach((rid, val) -> {
                    Region r = world.getRegionMap().get(rid);
                    if (r != null && val != null) r.setFortBonus(val);
                });
            }
            if (snap.regionInfras() != null) {
                snap.regionInfras().forEach((rid, val) -> {
                    Region r = world.getRegionMap().get(rid);
                    if (r != null && val != null) r.setInfraLevel(val);
                });
            }
        });
    }

    // ==================== 对外读取与提示词 ====================

    public GovernanceState getState(String sessionId) {
        return stateLock.withReadLock(() -> buildStateLocked(resolvePlayerCivId(sessionId)));
    }

    public GovBonusSummary estimateAnnualBonus(long civId) {
        return stateLock.withReadLock(() -> {
            Civilization civ = world.findCivilization(civId);
            if (civ == null || civ.getPopulation() <= 0) return GovBonusSummary.ZERO;
            CivGovState gs = statesByCiv.getOrDefault(civId, new CivGovState());
            return computeBonusLocked(civ, gs, world.getYear());
        });
    }

    public String summaryForPrompt(long civId) {
        return stateLock.withReadLock(() -> {
            CivGovState gs = statesByCiv.get(civId);
            if (gs == null) return "";
            StringBuilder sb = new StringBuilder("当前执政: ");
            sb.append("税=").append(labelOf("taxPolicy", gs.taxPolicy))
                    .append(", 兵役=").append(labelOf("militaryPosture", gs.militaryPosture))
                    .append(", 财政=").append(labelOf("spendingFocus", gs.spendingFocus))
                    .append(", 开放=").append(labelOf("tradeOpenness", gs.tradeOpenness))
                    .append(", 环保=").append(labelOf("environmentPolicy", gs.environmentPolicy))
                    .append(", 舆论=").append(labelOf("mediaPolicy", gs.mediaPolicy));
            if (gs.motto != null && !gs.motto.isBlank()) {
                sb.append(" | 国训: ").append(gs.motto);
            }
            if (gs.decrees != null && !gs.decrees.isEmpty()) {
                sb.append(" | 生效国策: ").append(String.join("、",
                        gs.decrees.stream().map(ActiveDecree::title).toList()));
            }
            return sb.toString();
        });
    }

    // ==================== 六大政策杠杆 ====================

    public ActionResult updatePolicy(String sessionId, String key, String value) {
        if (key == null || value == null) return new ActionResult(false, "缺少政策项或选项值", null);
        String k = key.trim();
        String v = value.trim().toUpperCase();
        List<PolicyOption> options = POLICY_CATALOG.get(k);
        if (options == null) return new ActionResult(false, "未知政策杠杆：" + k, null);
        PolicyOption matched = options.stream().filter(o -> o.value().equals(v)).findFirst().orElse(null);
        if (matched == null) return new ActionResult(false, "无效的政策选项：" + v, null);

        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivGovState gs = statesByCiv.computeIfAbsent(pid, id -> new CivGovState());
            switch (k) {
                case "taxPolicy" -> gs.taxPolicy = v;
                case "militaryPosture" -> gs.militaryPosture = v;
                case "spendingFocus" -> gs.spendingFocus = v;
                case "tradeOpenness" -> gs.tradeOpenness = v;
                case "environmentPolicy" -> gs.environmentPolicy = v;
                case "mediaPolicy" -> gs.mediaPolicy = v;
                default -> { return new ActionResult(false, "未知政策项", buildStateLocked(pid)); }
            }
            String leverLabel = LEVER_LABELS.getOrDefault(k, k);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 45,
                    civ.getName() + " 将【" + leverLabel + "】调整为「" + matched.label() + "」（" + matched.effectHint() + "）。");
            return new ActionResult(true, "已调整【" + leverLabel + "】→「" + matched.label() + "」", buildStateLocked(pid));
        });
    }

    // ==================== 自由颁布/废止持久国策 ====================

    public DecreeResult enactDecree(String sessionId, String rawTitle, String rawContent) {
        String content = rawContent == null ? "" : rawContent.trim();
        String title = (rawTitle == null || rawTitle.isBlank()) ? deriveTitle(content) : rawTitle.trim();
        if (content.isBlank() && title.isBlank()) {
            return new DecreeResult(false, "请填写国策标题或具体条文内容", null, getState(sessionId));
        }
        if (content.isBlank()) content = title;
        if (title.length() > 24) title = title.substring(0, 24);
        if (content.length() > 240) content = content.substring(0, 240);

        Object[] pre = stateLock.withReadLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new Object[] {null, "找不到存活文明"};
            CivGovState gs = statesByCiv.get(pid);
            if (gs != null && gs.decrees != null && gs.decrees.size() >= MAX_DECREES_PER_CIV) {
                return new Object[] {null, "生效国策已达上限（" + MAX_DECREES_PER_CIV + " 项），请先废止旧国策"};
            }
            return new Object[] {pid, civ.getName()};
        });
        if (pre[0] == null) {
            return new DecreeResult(false, String.valueOf(pre[1]), null, getState(sessionId));
        }
        long pid = (long) pre[0];
        String civName = (String) pre[1];

        // 先按关键词生成可靠的离线双刃剑数值，若启用了 AI 则锁外精修
        ActiveDecree draft = buildFallbackDecree(pid, title, content, world.getYear());
        int instantCredDelta = 0;
        if (aiNarrator != null) {
            String raw = aiNarrator.narrate("""
                    你是国家制度与公共政策平衡设计师。请评估玩家自由颁布的国策并输出双刃剑数值（严禁全正收益无代价）。只输出 JSON：
                    {"title":"12字内标题","summary":"36字内影响概述","durationYears":0或10到60,"foodPerYear":-2..3,"prodPerYear":-2..3,"sciPerYear":-2..3,"milPerYear":-2..3,"culPerYear":-2..3,"unrestPer5Yr":-3..4,"carbonPerYear":-2..2,"credibilityDelta":-6..6,"factions":{"CITIZENS":-20..20,"MILITARY":-20..20,"ACADEMIA":-20..20,"MERCHANTS":-20..20,"CONSERVATIVES":-20..20}}""",
                    "国家=" + civName + " | 标题=" + title + " | 内容=" + content,
                    AiNarrator.ModelTier.FAST, true);
            if (raw != null) {
                try {
                    String json = AiNarrator.extractJson(raw);
                    if (json != null) {
                        JsonNode n = mapper.readTree(json);
                        String aiTitle = n.path("title").asText(title).trim();
                        if (aiTitle.isEmpty()) aiTitle = title;
                        if (aiTitle.length() > 24) aiTitle = aiTitle.substring(0, 24);
                        String aiSummary = n.path("summary").asText(draft.summary()).trim();
                        if (aiSummary.isEmpty()) aiSummary = draft.summary();
                        int dur = Math.max(0, Math.min(80, n.path("durationYears").asInt(0)));
                        Map<String, Integer> fMods = new LinkedHashMap<>();
                        JsonNode fn = n.path("factions");
                        if (fn != null && fn.isObject()) {
                            for (String fid : FACTION_ORDER) {
                                int v = clampInt(fn.path(fid).asInt(0), -25, 25);
                                if (v != 0) fMods.put(fid, v);
                            }
                        }
                        draft = new ActiveDecree(draft.id(), pid, aiTitle, content, aiSummary,
                                draft.enactedYear(), dur,
                                clampD(n.path("foodPerYear").asDouble(draft.foodPerYear()), -2.5, 3.5),
                                clampD(n.path("prodPerYear").asDouble(draft.prodPerYear()), -2.5, 3.5),
                                clampD(n.path("sciPerYear").asDouble(draft.sciPerYear()), -2.5, 3.5),
                                clampD(n.path("milPerYear").asDouble(draft.milPerYear()), -2.5, 3.5),
                                clampD(n.path("culPerYear").asDouble(draft.culPerYear()), -2.5, 3.5),
                                clampInt(n.path("unrestPer5Yr").asInt(draft.unrestPer5Yr()), -4, 5),
                                clampD(n.path("carbonPerYear").asDouble(draft.carbonPerYear()), -2.5, 2.5),
                                fMods.isEmpty() ? draft.factionMods() : fMods);
                        instantCredDelta = clampInt(n.path("credibilityDelta").asInt(0), -6, 6);
                    }
                } catch (Exception ignored) {}
            }
        }

        final ActiveDecree finalDecree = draft;
        final int credDelta = instantCredDelta;
        return stateLock.withWriteLock(() -> {
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) {
                return new DecreeResult(false, "找不到存活文明", null, buildStateLocked(pid));
            }
            CivGovState gs = statesByCiv.computeIfAbsent(pid, id -> new CivGovState());
            if (gs.decrees.size() >= MAX_DECREES_PER_CIV) {
                return new DecreeResult(false, "生效国策已达上限（" + MAX_DECREES_PER_CIV + " 项）", null, buildStateLocked(pid));
            }
            if (civ.getPoints(Civilization.POINT_CULTURE) >= 8) {
                civ.addPoints(Civilization.POINT_CULTURE, -8);
            } else if (civ.totalPoints() >= 8) {
                deductTotalPoints(civ, 8);
            } else {
                civ.addUnrest(2);
            }
            if (credDelta != 0) civ.adjustCredibility(credDelta);
            gs.decrees.add(finalDecree);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_DECREE,
                    "【颁布国策】" + civ.getName() + " 实施「" + finalDecree.title() + "」：" + finalDecree.summary());
            return new DecreeResult(true, "已颁布国策「" + finalDecree.title() + "」：" + finalDecree.summary(),
                    finalDecree, buildStateLocked(pid));
        });
    }

    /** 供底部「帝国诏令」自由指令在已持写锁状态下直接登记结构化持久国策。 */
    public DecreeResult addStructuredDecreeLocked(Civilization civ, ActiveDecree decree) {
        if (civ == null || decree == null) return new DecreeResult(false, "参数无效", null, null);
        CivGovState gs = statesByCiv.computeIfAbsent(civ.getId(), id -> new CivGovState());
        if (gs.decrees.size() >= MAX_DECREES_PER_CIV) {
            return new DecreeResult(false, "生效国策已达上限（" + MAX_DECREES_PER_CIV + " 项）", null, buildStateLocked(civ.getId()));
        }
        gs.decrees.add(decree);
        emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_DECREE,
                "【诏令立法】" + civ.getName() + " 颁布「" + decree.title() + "」：" + decree.summary());
        return new DecreeResult(true, "已纳入持久国策「" + decree.title() + "」", decree, buildStateLocked(civ.getId()));
    }

    public ActionResult repealDecree(String sessionId, String decreeId) {
        if (decreeId == null || decreeId.isBlank()) return new ActionResult(false, "国策 ID 不能为空", null);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivGovState gs = statesByCiv.get(pid);
            if (gs == null || gs.decrees == null) return new ActionResult(false, "未找到该国策", buildStateLocked(pid));
            ActiveDecree removed = null;
            for (int i = 0; i < gs.decrees.size(); i++) {
                if (decreeId.equals(gs.decrees.get(i).id())) {
                    removed = gs.decrees.remove(i);
                    break;
                }
            }
            if (removed == null) return new ActionResult(false, "未找到指定国策", buildStateLocked(pid));
            civ.addUnrest(1);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 48,
                    civ.getName() + " 废止了国策「" + removed.title() + "」（过渡期民怨 +1）。");
            return new ActionResult(true, "已废止「" + removed.title() + "」", buildStateLocked(pid));
        });
    }

    // ==================== 五大阶层安抚 / 整肃 ====================

    public ActionResult factionAction(String sessionId, String factionId, String rawAction) {
        String fid = factionId == null ? "" : factionId.trim().toUpperCase();
        String act = rawAction == null ? "" : rawAction.trim().toUpperCase();
        if (!FACTION_LABELS.containsKey(fid)) return new ActionResult(false, "未知国内阶层：" + fid, null);
        if (!Set.of("APPEASE", "CRACKDOWN").contains(act)) return new ActionResult(false, "仅支持 APPEASE / CRACKDOWN", null);

        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivGovState gs = statesByCiv.computeIfAbsent(pid, id -> new CivGovState());
            String fLabel = FACTION_LABELS.get(fid);

            if ("APPEASE".equals(act)) {
                if (civ.getPoints(Civilization.POINT_FOOD) >= 10) civ.addPoints(Civilization.POINT_FOOD, -10);
                else if (civ.getPoints(Civilization.POINT_CULTURE) >= 10) civ.addPoints(Civilization.POINT_CULTURE, -10);
                else if (civ.getPoints(Civilization.POINT_PRODUCTION) >= 10) civ.addPoints(Civilization.POINT_PRODUCTION, -10);
                else return new ActionResult(false, "安抚让步需要至少 10 农业/文化/工业点", buildStateLocked(pid));
                addTempBonus(gs, fid, 15);
                civ.addUnrest(-3);
                emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_GOV,
                        civ.getName() + " 向【" + fLabel + "】作出安抚让步，支持度显著回升，民怨 -3。");
                return new ActionResult(true, "已安抚【" + fLabel + "】：支持度 +15，民怨 -3", buildStateLocked(pid));
            } else {
                civ.adjustCredibility(-5);
                civ.addUnrest(-5);
                addTempBonus(gs, fid, -10);
                gs.suppressedUntilYear.put(fid, world.getYear() + 12);
                addTempBonus(gs, FACTION_MILITARY, 6);
                addTempBonus(gs, FACTION_CONSERVATIVES, 6);
                emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_GOV + 6,
                        civ.getName() + " 对【" + fLabel + "】实施强硬整肃，秩序暂稳但国际信誉 -5。");
                return new ActionResult(true, "已整肃【" + fLabel + "】（12 年内不再发难），民怨 -5、信誉 -5", buildStateLocked(pid));
            }
        });
    }

    // ==================== 主权身份 / 行省直辖治理 / 国际暗棋 ====================

    public ActionResult renameNation(String sessionId, String newName, String motto) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            String oldName = civ.getName();
            boolean changed = false;
            if (newName != null && !newName.isBlank()) {
                String clean = newName.trim();
                if (clean.length() > 20) clean = clean.substring(0, 20);
                if (!clean.equals(oldName)) {
                    civ.setName(clean);
                    changed = true;
                }
            }
            CivGovState gs = statesByCiv.computeIfAbsent(pid, id -> new CivGovState());
            if (motto != null) {
                String cleanMotto = motto.trim();
                if (cleanMotto.length() > 60) cleanMotto = cleanMotto.substring(0, 60);
                if (!cleanMotto.equals(gs.motto)) {
                    gs.motto = cleanMotto;
                    changed = true;
                }
            }
            if (changed) {
                emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 55,
                        "【主权宣言】" + oldName + " 定国号为「" + civ.getName() + "」"
                                + (gs.motto.isBlank() ? "。" : "，国训：「" + gs.motto + "」。"));
            }
            return new ActionResult(true, "已更新国号与国家格言", buildStateLocked(pid));
        });
    }

    public ActionResult setCapital(String sessionId, int regionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            Region r = world.getRegionMap().get(regionId);
            if (r == null || r.getOwnerCivId() != pid) return new ActionResult(false, "只能迁都至己方控制的领土", buildStateLocked(pid));
            if (!civ.setCapital(regionId)) return new ActionResult(false, "迁都失败", buildStateLocked(pid));
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_GOV,
                    civ.getName() + " 正式迁都至「" + r.getName() + "」！");
            return new ActionResult(true, "已迁都至「" + r.getName() + "」", buildStateLocked(pid));
        });
    }

    public ActionResult investRegion(String sessionId, int regionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            Region r = world.getRegionMap().get(regionId);
            if (r == null || r.getOwnerCivId() != pid) return new ActionResult(false, "只能投资己方领土", buildStateLocked(pid));
            if (r.getInfraLevel() >= 3) return new ActionResult(false, "该行省基建已达最高 Lv.3", buildStateLocked(pid));
            if (civ.getPoints(Civilization.POINT_PRODUCTION) < 12) {
                return new ActionResult(false, "地方投资开发需要 12 工业点", buildStateLocked(pid));
            }
            civ.addPoints(Civilization.POINT_PRODUCTION, -12);
            r.setInfraLevel(r.getInfraLevel() + 1);
            r.setFertility(r.getFertility() + 12);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 50,
                    civ.getName() + " 在「" + r.getName() + "」完成投资开发（基建 Lv." + r.getInfraLevel() + "，肥力 +12）。");
            return new ActionResult(true, "「" + r.getName() + "」基建升至 Lv." + r.getInfraLevel() + "（年产粮+0.6 产+0.6 科+0.4）",
                    buildStateLocked(pid));
        });
    }

    public ActionResult fortifyRegion(String sessionId, int regionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            Region r = world.getRegionMap().get(regionId);
            if (r == null || r.getOwnerCivId() != pid) return new ActionResult(false, "只能筑防己方领土", buildStateLocked(pid));
            if (r.getFortBonus() >= 30) return new ActionResult(false, "该行省要塞防御已达上限 +30%", buildStateLocked(pid));
            if (civ.getPoints(Civilization.POINT_PRODUCTION) >= 10) civ.addPoints(Civilization.POINT_PRODUCTION, -10);
            else if (civ.getPoints(Civilization.POINT_MILITARY) >= 10) civ.addPoints(Civilization.POINT_MILITARY, -10);
            else return new ActionResult(false, "修筑边防要塞需要 10 工业点或 10 军事点", buildStateLocked(pid));
            r.setFortBonus(r.getFortBonus() + 10);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 50,
                    civ.getName() + " 在「" + r.getName() + "」修筑边防要塞（总防御加成 +" + r.getDefenseBonus() + "%）。");
            return new ActionResult(true, "「" + r.getName() + "」要塞 +10%（当前总防御 +" + r.getDefenseBonus() + "%）",
                    buildStateLocked(pid));
        });
    }

    public ActionResult pacifyRegion(String sessionId, int regionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            Region r = world.getRegionMap().get(regionId);
            if (r == null || r.getOwnerCivId() != pid) return new ActionResult(false, "只能赈济己方领土", buildStateLocked(pid));
            if (civ.getPoints(Civilization.POINT_FOOD) < 10) {
                return new ActionResult(false, "开仓赈济需要 10 农业点", buildStateLocked(pid));
            }
            civ.addPoints(Civilization.POINT_FOOD, -10);
            civ.addUnrest(-8);
            CivGovState gs = statesByCiv.computeIfAbsent(pid, id -> new CivGovState());
            addTempBonus(gs, FACTION_CITIZENS, 8);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 48,
                    civ.getName() + " 在「" + r.getName() + "」开仓放粮赈济灾民，全国民怨 -8。");
            return new ActionResult(true, "已在「" + r.getName() + "」完成赈济：民怨 -8，平民支持 +8", buildStateLocked(pid));
        });
    }

    public ActionResult cedeRegion(String sessionId, int regionId, long targetCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (civ.getTerritory().size() <= 1) return new ActionResult(false, "不能割让最后一块领土！", buildStateLocked(pid));
            Region r = world.getRegionMap().get(regionId);
            if (r == null || r.getOwnerCivId() != pid) return new ActionResult(false, "只能赠予己方领土", buildStateLocked(pid));
            Civilization target = world.findCivilization(targetCivId);
            if (target == null || target.getPopulation() <= 0 || target.getId() == pid) {
                return new ActionResult(false, "目标文明不存在或不可赠予", buildStateLocked(pid));
            }
            civ.removeRegion(regionId);
            r.setOwnerCivId((int) target.getId());
            target.addRegion(regionId);
            world.exploreAround(target);
            civ.adjustRelation(target.getId(), 35);
            target.adjustRelation(pid, 35);
            civ.addPrestige(5);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_FOREIGN,
                    civ.getName() + " 和平将「" + r.getName() + "」赠予 " + target.getName() + "，双方关系大升 +35！");
            return new ActionResult(true, "已将「" + r.getName() + "」赠予 " + target.getName() + "（关系 +35）",
                    buildStateLocked(pid));
        });
    }

    public ActionResult foreignOp(String sessionId, String rawOp, long targetCivId, Long secondCivId) {
        String op = rawOp == null ? "" : rawOp.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization actor = world.findCivilization(pid);
            if (actor == null || actor.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            Civilization target = world.findCivilization(targetCivId);
            if (target == null || target.getPopulation() <= 0 || target.getId() == pid) {
                return new ActionResult(false, "请选择有效的外国目标", buildStateLocked(pid));
            }
            return switch (op) {
                case "FOREIGN_AID" -> {
                    String ptType;
                    if (actor.getPoints(Civilization.POINT_FOOD) >= 12) ptType = Civilization.POINT_FOOD;
                    else if (actor.getPoints(Civilization.POINT_PRODUCTION) >= 12) ptType = Civilization.POINT_PRODUCTION;
                    else yield new ActionResult(false, "对外援助需要 12 农业点或 12 工业点", buildStateLocked(pid));
                    actor.addPoints(ptType, -12);
                    target.addPoints(ptType, 12);
                    actor.adjustRelation(target.getId(), 18);
                    target.adjustRelation(pid, 18);
                    actor.adjustCredibility(4);
                    actor.addPrestige(5);
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_GOV,
                            actor.getName() + " 向 " + target.getName() + " 提供外援物资，双边关系 +18、信誉 +4。");
                    yield new ActionResult(true, "已援助 " + target.getName() + "（关系 +18，信誉 +4，威望 +5）",
                            buildStateLocked(pid));
                }
                case "SANCTION" -> {
                    int prodLoss = Math.min(10, target.getPoints(Civilization.POINT_PRODUCTION));
                    int foodLoss = Math.min(8, target.getPoints(Civilization.POINT_FOOD));
                    target.addPoints(Civilization.POINT_PRODUCTION, -prodLoss);
                    target.addPoints(Civilization.POINT_FOOD, -foodLoss);
                    target.addTension(10);
                    actor.adjustRelation(target.getId(), -20);
                    target.adjustRelation(pid, -20);
                    actor.addPrestige(3);
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_FOREIGN,
                            actor.getName() + " 对 " + target.getName() + " 实施单边经济制裁（产-" + prodLoss + " 粮-" + foodLoss + "），关系 -20！");
                    yield new ActionResult(true, "已制裁 " + target.getName() + "（削弱产" + prodLoss + "/粮" + foodLoss + "，关系 -20）",
                            buildStateLocked(pid));
                }
                case "INSTIGATE" -> {
                    if (secondCivId == null || secondCivId <= 0 || secondCivId == targetCivId || secondCivId == pid) {
                        yield new ActionResult(false, "离间计需要选择两个不同的外国文明", buildStateLocked(pid));
                    }
                    Civilization other = world.findCivilization(secondCivId);
                    if (other == null || other.getPopulation() <= 0) {
                        yield new ActionResult(false, "第二个目标文明不存在或已灭亡", buildStateLocked(pid));
                    }
                    if (actor.getPoints(Civilization.POINT_CULTURE) >= 12) actor.addPoints(Civilization.POINT_CULTURE, -12);
                    else if (actor.getPoints(Civilization.POINT_MILITARY) >= 12) actor.addPoints(Civilization.POINT_MILITARY, -12);
                    else yield new ActionResult(false, "实施外交离间需要 12 文化点或 12 军事点", buildStateLocked(pid));
                    target.adjustRelation(other.getId(), -30);
                    other.adjustRelation(target.getId(), -30);
                    boolean brokeAlly = false;
                    if (target.relationTo(other.getId()) < 10 && target.isAlliedWith(other.getId())) {
                        target.breakAlliance(other.getId());
                        other.breakAlliance(target.getId());
                        brokeAlly = true;
                    }
                    actor.adjustCredibility(-4);
                    String msg = actor.getName() + " 暗中挑拨离间 " + target.getName() + " 与 " + other.getName()
                            + "，两国关系骤降 -30" + (brokeAlly ? "，同盟瓦解！" : "！");
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_FOREIGN + 1, msg);
                    yield new ActionResult(true, msg, buildStateLocked(pid));
                }
                default -> new ActionResult(false, "未知国际操作：" + op, buildStateLocked(pid));
            };
        });
    }

    // ==================== 内部结算 ====================

    private GovernanceState buildStateLocked(long civId) {
        Civilization civ = world.findCivilization(civId);
        if (civ == null || civ.getPopulation() <= 0) {
            return new GovernanceState(false, -1L, "", "", null, "", Map.of(), LEVER_LABELS,
                    POLICY_CATALOG, List.of(), List.of(), 0, GovBonusSummary.ZERO, List.of());
        }
        CivGovState gs = statesByCiv.getOrDefault(civId, new CivGovState());
        Integer capId = civ.getTerritory().isEmpty() ? null : civ.getTerritory().get(0);
        String capName = "";
        if (capId != null) {
            Region cr = world.getRegionMap().get(capId);
            if (cr != null) capName = cr.getName();
        }
        List<FactionView> factions = computeFactionsLocked(civ, gs, world.getYear());
        GovBonusSummary bonus = computeBonusLocked(civ, gs, world.getYear());
        List<ForeignCivBrief> others = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() == civId) continue;
            others.add(new ForeignCivBrief(c.getId(), c.getName(), civ.relationTo(c.getId()),
                    civ.isAlliedWith(c.getId()), c.getTerritory().size()));
        }
        return new GovernanceState(true, civId, civ.getName(), gs.motto == null ? "" : gs.motto,
                capId, capName, gs.policyMap(), LEVER_LABELS, POLICY_CATALOG,
                List.copyOf(gs.decrees == null ? List.of() : gs.decrees),
                factions, bonus.avgApproval(), bonus, others);
    }

    private List<FactionView> computeFactionsLocked(Civilization civ, CivGovState gs, int year) {
        Map<String, Integer> scores = new LinkedHashMap<>();
        Map<String, List<String>> notes = new LinkedHashMap<>();
        for (String fid : FACTION_ORDER) {
            scores.put(fid, 60);
            notes.put(fid, new ArrayList<>());
        }
        switch (gs.taxPolicy) {
            case "LOW" -> { add(scores, notes, FACTION_CITIZENS, 15, "轻税"); add(scores, notes, FACTION_MERCHANTS, 6, "减负"); }
            case "HIGH" -> { add(scores, notes, FACTION_CITIZENS, -12, "重税"); add(scores, notes, FACTION_MERCHANTS, -6, "高税"); }
            case "EXTREME" -> { add(scores, notes, FACTION_CITIZENS, -28, "苛捐"); add(scores, notes, FACTION_CONSERVATIVES, -10, "民怨"); add(scores, notes, FACTION_MERCHANTS, -14, "税负过重"); }
            default -> {}
        }
        switch (gs.militaryPosture) {
            case "DISARMED" -> { add(scores, notes, FACTION_MILITARY, -18, "裁军"); add(scores, notes, FACTION_CITIZENS, 8, "免役"); add(scores, notes, FACTION_ACADEMIA, 8, "重文"); }
            case "CONSCRIPTION" -> { add(scores, notes, FACTION_MILITARY, 12, "扩军"); add(scores, notes, FACTION_CITIZENS, -8, "征兵"); }
            case "TOTAL_WAR" -> { add(scores, notes, FACTION_MILITARY, 22, "总动员"); add(scores, notes, FACTION_CITIZENS, -18, "战时管制"); add(scores, notes, FACTION_ACADEMIA, -14, "学术停滞"); }
            default -> {}
        }
        switch (gs.spendingFocus) {
            case "EDUCATION" -> add(scores, notes, FACTION_ACADEMIA, 18, "科教经费");
            case "WELFARE" -> { add(scores, notes, FACTION_CITIZENS, 18, "福利保障"); add(scores, notes, FACTION_MERCHANTS, -4, "福利开支"); }
            case "INDUSTRY" -> { add(scores, notes, FACTION_MERCHANTS, 16, "工业红利"); add(scores, notes, FACTION_CITIZENS, -4, "加班"); }
            case "MILITARY_FIRST" -> { add(scores, notes, FACTION_MILITARY, 18, "军费充足"); add(scores, notes, FACTION_ACADEMIA, -6, "经费被挤占"); }
            default -> {}
        }
        switch (gs.tradeOpenness) {
            case "ISOLATION" -> { add(scores, notes, FACTION_CONSERVATIVES, 14, "闭关守礼"); add(scores, notes, FACTION_MERCHANTS, -18, "外贸断绝"); add(scores, notes, FACTION_ACADEMIA, -8, "信息闭塞"); }
            case "PROTECTIONISM" -> { add(scores, notes, FACTION_CONSERVATIVES, 6, "护国产业"); add(scores, notes, FACTION_MERCHANTS, 4, "关税保护"); }
            case "FREE_TRADE" -> { add(scores, notes, FACTION_MERCHANTS, 16, "贸易繁荣"); add(scores, notes, FACTION_ACADEMIA, 8, "学术交流"); add(scores, notes, FACTION_CONSERVATIVES, -8, "冲击传统"); }
            default -> {}
        }
        switch (gs.environmentPolicy) {
            case "COAL_BOOM" -> { add(scores, notes, FACTION_MERCHANTS, 12, "粗放利润"); add(scores, notes, FACTION_ACADEMIA, -10, "高碳排放"); add(scores, notes, FACTION_CITIZENS, -8, "污染困扰"); }
            case "GREEN_NEW_DEAL" -> { add(scores, notes, FACTION_ACADEMIA, 12, "绿色科技"); add(scores, notes, FACTION_CITIZENS, 8, "生态改善"); add(scores, notes, FACTION_MERCHANTS, -8, "转型成本"); }
            default -> {}
        }
        switch (gs.mediaPolicy) {
            case "CENSORSHIP" -> { add(scores, notes, FACTION_CONSERVATIVES, 12, "维稳"); add(scores, notes, FACTION_ACADEMIA, -20, "言论受限"); add(scores, notes, FACTION_CITIZENS, -10, "高压管制"); }
            case "FREE_PRESS" -> { add(scores, notes, FACTION_ACADEMIA, 16, "思想自由"); add(scores, notes, FACTION_CITIZENS, 10, "舆论监督"); add(scores, notes, FACTION_CONSERVATIVES, -10, "质疑权威"); }
            default -> {}
        }
        if (gs.decrees != null) {
            for (ActiveDecree d : gs.decrees) {
                if (d.factionMods() == null) continue;
                d.factionMods().forEach((fid, delta) -> {
                    if (FACTION_LABELS.containsKey(fid) && delta != null && delta != 0) {
                        add(scores, notes, fid, delta, d.title());
                    }
                });
            }
        }
        if (civ.getUnrest() > 0) {
            add(scores, notes, FACTION_CITIZENS, -(civ.getUnrest() / 3), "国内民怨");
            add(scores, notes, FACTION_CONSERVATIVES, -(civ.getUnrest() / 5), "动荡");
        }
        if (civ.isWarThisYear()) {
            add(scores, notes, FACTION_MILITARY, 6, "战时用武");
            add(scores, notes, FACTION_CITIZENS, -8, "战祸");
        }
        if (civ.getCredibility() >= 75) {
            add(scores, notes, FACTION_MERCHANTS, 5, "信誉优良");
            add(scores, notes, FACTION_ACADEMIA, 5, "国际声望");
        }
        if (gs.factionTempBonus != null) {
            gs.factionTempBonus.forEach((fid, delta) -> {
                if (FACTION_LABELS.containsKey(fid) && delta != null && delta != 0) {
                    add(scores, notes, fid, delta, delta > 0 ? "近期安抚" : "近期整肃");
                }
            });
        }

        List<FactionView> out = new ArrayList<>(5);
        for (String fid : FACTION_ORDER) {
            int val = clampInt(scores.getOrDefault(fid, 60), 0, 100);
            String mood = val >= 72 ? "拥护" : (val >= 50 ? "稳定" : (val >= 25 ? "不满" : "激愤"));
            boolean suppressed = gs.suppressedUntilYear != null && gs.suppressedUntilYear.getOrDefault(fid, 0) > year;
            List<String> rs = notes.getOrDefault(fid, List.of());
            String reason = rs.isEmpty() ? "政局平稳" : String.join(" / ", rs.subList(0, Math.min(3, rs.size())));
            out.add(new FactionView(fid, FACTION_LABELS.get(fid), val, mood, reason, suppressed));
        }
        return out;
    }

    private GovBonusSummary computeBonusLocked(Civilization civ, CivGovState gs, int year) {
        double food = 0, prod = 0, sci = 0, mil = 0, cul = 0, carbon = 0;
        int unrest = 0;

        switch (gs.taxPolicy) {
            case "LOW" -> { food += 1.0; cul += 0.6; prod -= 0.6; unrest -= 2; }
            case "HIGH" -> { prod += 1.4; mil += 0.8; unrest += 2; }
            case "EXTREME" -> { prod += 2.6; mil += 1.4; unrest += 4; }
            default -> {}
        }
        switch (gs.militaryPosture) {
            case "DISARMED" -> { cul += 1.0; sci += 0.6; mil -= 0.8; unrest -= 1; }
            case "CONSCRIPTION" -> { mil += 1.4; food -= 0.5; unrest += 1; }
            case "TOTAL_WAR" -> { mil += 2.6; prod += 1.0; food -= 1.2; sci -= 0.8; unrest += 3; }
            default -> {}
        }
        switch (gs.spendingFocus) {
            case "EDUCATION" -> { sci += 1.8; cul += 0.4; mil -= 0.3; }
            case "WELFARE" -> { food += 1.4; cul += 0.6; prod -= 0.5; unrest -= 2; }
            case "INDUSTRY" -> { prod += 1.8; carbon += 0.8; }
            case "MILITARY_FIRST" -> { mil += 1.8; prod += 0.4; food -= 0.4; unrest += 1; }
            default -> {}
        }
        switch (gs.tradeOpenness) {
            case "ISOLATION" -> { unrest -= 1; sci -= 0.8; prod -= 0.8; }
            case "PROTECTIONISM" -> { prod += 0.8; food += 0.4; cul -= 0.2; }
            case "FREE_TRADE" -> { prod += 0.8; sci += 0.6; cul += 0.6; }
            default -> {}
        }
        switch (gs.environmentPolicy) {
            case "COAL_BOOM" -> { prod += 1.8; carbon += 1.6; unrest += 1; }
            case "GREEN_NEW_DEAL" -> { carbon -= 1.8; sci += 0.8; food += 0.4; prod -= 0.7; }
            default -> {}
        }
        switch (gs.mediaPolicy) {
            case "CENSORSHIP" -> { unrest -= 2; mil += 0.4; sci -= 0.8; }
            case "FREE_PRESS" -> { sci += 1.0; cul += 1.0; unrest += 1; }
            default -> {}
        }

        int decreeCount = 0;
        if (gs.decrees != null) {
            for (ActiveDecree d : gs.decrees) {
                decreeCount++;
                food += d.foodPerYear();
                prod += d.prodPerYear();
                sci += d.sciPerYear();
                mil += d.milPerYear();
                cul += d.culPerYear();
                carbon += d.carbonPerYear();
                unrest += d.unrestPer5Yr();
            }
        }

        for (int rid : civ.getTerritory()) {
            Region r = world.getRegionMap().get(rid);
            if (r == null || r.getInfraLevel() <= 0) continue;
            int lv = r.getInfraLevel();
            food += lv * 0.6;
            prod += lv * 0.6;
            sci += lv * 0.4;
        }

        List<FactionView> factions = computeFactionsLocked(civ, gs, year);
        int avg = factions.isEmpty() ? 60
                : (int) Math.round(factions.stream().mapToInt(FactionView::approval).average().orElse(60.0));
        if (avg >= 72) {
            food += 0.8;
            prod += 0.8;
            sci += 0.8;
            unrest -= 1;
        }
        return new GovBonusSummary(round2(food), round2(prod), round2(sci), round2(mil), round2(cul),
                round2(carbon), unrest, decreeCount, avg);
    }

    private void applyPointDelta(Civilization civ, CivGovState gs, String type, double delta) {
        if (Math.abs(delta) < 0.001) return;
        if (delta > 0) {
            civ.accumulatePoints(type, delta);
        } else {
            double carry = gs.negativeCarry.getOrDefault(type, 0.0) + (-delta);
            int deduct = (int) Math.floor(carry);
            gs.negativeCarry.put(type, carry - deduct);
            if (deduct > 0 && civ.getPoints(type) > 0) {
                civ.addPoints(type, -Math.min(deduct, civ.getPoints(type)));
            }
        }
    }

    private void applyFactionFrictionLocked(Civilization civ, CivGovState gs, int year, boolean isPlayer) {
        for (FactionView f : computeFactionsLocked(civ, gs, year)) {
            if (f.approval() >= 25 || f.suppressed()) continue;
            String effect;
            switch (f.id()) {
                case FACTION_CITIZENS -> {
                    civ.addUnrest(2);
                    civ.addPoints(Civilization.POINT_PRODUCTION, -Math.min(2, civ.getPoints(Civilization.POINT_PRODUCTION)));
                    effect = "罢工与抗议蔓延，民怨+2、工业-2";
                }
                case FACTION_MILITARY -> {
                    civ.addPoints(Civilization.POINT_MILITARY, -Math.min(2, civ.getPoints(Civilization.POINT_MILITARY)));
                    civ.addPrestige(-3);
                    effect = "军心涣散，军力-2、威望-3";
                }
                case FACTION_ACADEMIA -> {
                    civ.addPoints(Civilization.POINT_SCIENCE, -Math.min(2, civ.getPoints(Civilization.POINT_SCIENCE)));
                    effect = "人才外流，科研-2";
                }
                case FACTION_MERCHANTS -> {
                    civ.addPoints(Civilization.POINT_PRODUCTION, -Math.min(2, civ.getPoints(Civilization.POINT_PRODUCTION)));
                    effect = "资本外逃，工业-2";
                }
                default -> {
                    civ.addUnrest(1);
                    civ.addPoints(Civilization.POINT_CULTURE, -Math.min(2, civ.getPoints(Civilization.POINT_CULTURE)));
                    effect = "地方抵制政令，民怨+1、文化-2";
                }
            }
            if (isPlayer) {
                emitEvent(year, EventType.PLAYER_COMMAND, 58,
                        civ.getName() + " 国内【" + f.label() + "】激愤（" + f.approval() + "/100）：" + effect + "！");
            }
        }
    }

    private void decayFactionTemp(CivGovState gs) {
        if (gs.factionTempBonus == null) return;
        gs.factionTempBonus.entrySet().removeIf(e -> {
            int v = e.getValue() == null ? 0 : e.getValue();
            if (Math.abs(v) <= 2) return true;
            e.setValue(v > 0 ? v - 2 : v + 2);
            return false;
        });
    }

    private static ActiveDecree buildFallbackDecree(long civId, String title, String content, int year) {
        String text = (title + " " + content).toLowerCase();
        double food = 0, prod = 0, sci = 0, mil = 0, cul = 0, carbon = 0;
        int unrest = 0;
        Map<String, Integer> fMods = new LinkedHashMap<>();

        if (containsAny(text, "教育", "高校", "大学", "研发", "科研", "学", "人才")) {
            sci += 1.6; cul += 0.6; prod -= 0.4; fMods.put(FACTION_ACADEMIA, 14);
        }
        if (containsAny(text, "医保", "养老", "福利", "保障", "补贴", "扶贫", "免费")) {
            food += 1.0; cul += 0.8; prod -= 0.5; unrest -= 2;
            fMods.put(FACTION_CITIZENS, 15); fMods.put(FACTION_MERCHANTS, -6);
        }
        if (containsAny(text, "铁路", "高铁", "基建", "工厂", "工业", "能源", "港口", "经济")) {
            prod += 1.6; food += 0.4; carbon += 0.6; fMods.put(FACTION_MERCHANTS, 12);
        }
        if (containsAny(text, "生育", "人口", "婚姻", "育儿")) {
            food += 1.2; cul += 0.4; prod -= 0.3; fMods.put(FACTION_CITIZENS, 8); fMods.put(FACTION_CONSERVATIVES, 10);
        }
        if (containsAny(text, "环保", "碳", "绿电", "森林", "生态", "清洁")) {
            carbon -= 1.6; sci += 0.6; prod -= 0.5; fMods.put(FACTION_ACADEMIA, 10); fMods.put(FACTION_MERCHANTS, -8);
        }
        if (containsAny(text, "戒严", "动员", "军", "战", "征兵", "武", "国防")) {
            mil += 1.8; food -= 0.5; unrest += 2; fMods.put(FACTION_MILITARY, 16); fMods.put(FACTION_CITIZENS, -12);
        }
        if (containsAny(text, "反腐", "整风", "简政", "改革", "法治", "透明")) {
            cul += 1.0; prod += 0.6; unrest -= 1; fMods.put(FACTION_CITIZENS, 10); fMods.put(FACTION_CONSERVATIVES, -8);
        }
        if (food == 0 && prod == 0 && sci == 0 && mil == 0 && cul == 0) {
            cul = 1.0; prod = 0.5; unrest = 1;
            fMods.put(FACTION_CITIZENS, 5);
        }
        String summary = String.format("年均 粮%+.1f 产%+.1f 科%+.1f 军%+.1f 文%+.1f · 民怨%+d/5年",
                food, prod, sci, mil, cul, unrest);
        return new ActiveDecree("DEC-" + UUID.randomUUID().toString().substring(0, 6),
                civId, title, content, summary, year, 0,
                round2(food), round2(prod), round2(sci), round2(mil), round2(cul),
                unrest, round2(carbon), fMods);
    }

    private static void add(Map<String, Integer> scores, Map<String, List<String>> notes,
            String fid, int delta, String reason) {
        scores.put(fid, scores.getOrDefault(fid, 60) + delta);
        if (reason != null && !reason.isBlank()) {
            notes.computeIfAbsent(fid, k -> new ArrayList<>()).add(reason);
        }
    }

    private static void addTempBonus(CivGovState gs, String fid, int delta) {
        if (gs.factionTempBonus == null) gs.factionTempBonus = new LinkedHashMap<>();
        int next = clampInt(gs.factionTempBonus.getOrDefault(fid, 0) + delta, -40, 40);
        gs.factionTempBonus.put(fid, next);
    }

    private static String deriveTitle(String content) {
        if (content == null || content.isBlank()) return "新颁国策";
        String s = content.trim().replaceAll("[。！!；;].*$", "");
        return s.length() > 14 ? s.substring(0, 14) : s;
    }

    private static String labelOf(String key, String value) {
        List<PolicyOption> opts = POLICY_CATALOG.get(key);
        if (opts == null) return value;
        return opts.stream().filter(o -> o.value().equals(value)).map(PolicyOption::label).findFirst().orElse(value);
    }

    private boolean hasAnyInfra(Civilization civ) {
        for (int rid : civ.getTerritory()) {
            Region r = world.getRegionMap().get(rid);
            if (r != null && r.getInfraLevel() > 0) return true;
        }
        return false;
    }

    private boolean isPlayerCiv(long civId) {
        if (playerService != null) return playerService.getControlledCivIds().contains((int) civId);
        return civId == 1L;
    }

    private long resolvePlayerCivId(String sessionId) {
        if (playerService != null) return playerService.resolveCivId(sessionId);
        List<Civilization> alive = world.aliveCivilizations();
        return alive.isEmpty() ? 1L : alive.get(0).getId();
    }

    private static void deductTotalPoints(Civilization c, int amount) {
        int left = amount;
        for (String t : Civilization.POINT_TYPES) {
            if (left <= 0) break;
            int have = c.getPoints(t);
            if (have > 0) {
                int take = Math.min(have, left);
                c.addPoints(t, -take);
                left -= take;
            }
        }
    }

    private void emitEvent(int year, EventType type, int rarity, String msg) {
        worldMapper.insertEvent(new GameEvent(year, type, msg, rarity));
    }

    private static boolean containsAny(String s, String... kws) {
        for (String kw : kws) if (s.contains(kw)) return true;
        return false;
    }

    private static int clampInt(int v, int min, int max) { return Math.max(min, Math.min(max, v)); }
    private static double clampD(double v, double min, double max) { return Math.max(min, Math.min(max, v)); }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
