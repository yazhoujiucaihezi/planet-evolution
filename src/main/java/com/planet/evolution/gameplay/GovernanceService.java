package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;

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

    public record VassalView(long civId, String name, int territoryCount, long population, int relation,
            double tributeFood, double tributeProd, double tributeMil) {}

    public record EmergencyView(int bondYearsLeft, int mobilizationYearsLeft, boolean martialLawActive) {
        public static final EmergencyView IDLE = new EmergencyView(0, 0, false);
    }

    public record RegimeOption(String id, String label, String hint) {}

    public static final String REGIME_REPUBLIC = "REPUBLIC";
    public static final String REGIME_FEDERATION = "FEDERATION";
    public static final String REGIME_EMPIRE = "EMPIRE";
    public static final String REGIME_TECHNOCRACY = "TECHNOCRACY";
    public static final String REGIME_COMMUNE = "PEOPLE_COMMUNE";

    public static final List<RegimeOption> REGIME_CATALOG = List.of(
            new RegimeOption(REGIME_REPUBLIC, "议会共和制", "科+0.6 文+0.6 平民+4 学界+4"),
            new RegimeOption(REGIME_FEDERATION, "联邦制", "基建收益+25% 附庸岁贡+30% 民怨-1/5y"),
            new RegimeOption(REGIME_EMPIRE, "中央帝国制", "军+1.2 通牒威慑+15% · 平民-6"),
            new RegimeOption(REGIME_TECHNOCRACY, "技术官僚制", "科+1.5 产+0.8 学界+12 · 保守派-10"),
            new RegimeOption(REGIME_COMMUNE, "人民公社制", "粮+1.4 产+1.0 平民+12 · 商界-12")
    );

    public record GovernanceState(boolean ok, long civId, String civName, String motto,
            Integer capitalRegionId, String capitalRegionName,
            Map<String, String> policies, Map<String, String> leverLabels,
            Map<String, List<PolicyOption>> policyCatalog,
            List<ActiveDecree> decrees, List<FactionView> factions,
            int avgApproval, GovBonusSummary annualBonus, List<ForeignCivBrief> otherCivs,
            long suzerainCivId, String suzerainName, List<VassalView> vassals, EmergencyView emergency,
            String regime, String regimeLabel, List<RegimeOption> regimeCatalog) {}

    public record ActionResult(boolean ok, String message, GovernanceState state) {}
    public record DecreeResult(boolean ok, String message, ActiveDecree decree, GovernanceState state) {}
    public record UltimatumResult(boolean ok, boolean accepted, boolean warStarted, String message, GovernanceState state) {}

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
        public long suzerainCivId = 0L;
        public int emergencyBondYearsLeft = 0;
        public int mobilizationYearsLeft = 0;
        public boolean martialLawActive = false;
        public int lastCrisisYear = -100;
        public String regime = REGIME_REPUBLIC;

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
    private volatile ObjectProvider<InteractiveEventService> interactiveEventProvider;
    private volatile InteractiveEventService directInteractiveEventService;
    private volatile ObjectProvider<TradeGeoWarService> tradeGeoWarProvider;
    private volatile TradeGeoWarService directTradeGeoWarService;

    @Autowired(required = false)
    public void setInteractiveEventProvider(ObjectProvider<InteractiveEventService> provider) {
        this.interactiveEventProvider = provider;
    }

    public void setInteractiveEventService(InteractiveEventService svc) {
        this.directInteractiveEventService = svc;
        if (svc != null) {
            svc.setAutonomyCallback((suzerainId, regionId) ->
                    stateLock.withWriteLock(() -> releaseVassalInternalLocked(suzerainId, regionId, null)));
        }
    }

    @Autowired(required = false)
    public void setTradeGeoWarProvider(ObjectProvider<TradeGeoWarService> provider) {
        this.tradeGeoWarProvider = provider;
    }

    public void setTradeGeoWarService(TradeGeoWarService svc) {
        this.directTradeGeoWarService = svc;
    }

    @PostConstruct
    void registerCallbacks() {
        InteractiveEventService iev = resolvedInteractiveEvents();
        if (iev != null) {
            iev.setAutonomyCallback((suzerainId, regionId) ->
                    stateLock.withWriteLock(() -> releaseVassalInternalLocked(suzerainId, regionId, null)));
        }
    }

    private InteractiveEventService resolvedInteractiveEvents() {
        if (directInteractiveEventService != null) return directInteractiveEventService;
        return interactiveEventProvider != null ? interactiveEventProvider.getIfAvailable() : null;
    }

    private TradeGeoWarService resolvedTradeGeoWar() {
        if (directTradeGeoWarService != null) return directTradeGeoWarService;
        return tradeGeoWarProvider != null ? tradeGeoWarProvider.getIfAvailable() : null;
    }

    public long getSuzerainId(long civId) {
        CivGovState gs = statesByCiv.get(civId);
        if (gs == null || gs.suzerainCivId <= 0) return 0L;
        Civilization suz = world.findCivilization(gs.suzerainCivId);
        return (suz != null && suz.getPopulation() > 0) ? gs.suzerainCivId : 0L;
    }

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
            if (gs.suzerainCivId > 0) {
                Civilization suz = world.findCivilization(gs.suzerainCivId);
                if (suz == null || suz.getPopulation() <= 0) {
                    gs.suzerainCivId = 0L;
                }
            }
            if (gs.emergencyBondYearsLeft > 0) {
                gs.emergencyBondYearsLeft--;
                if (gs.emergencyBondYearsLeft == 0 && isPlayer) {
                    emitEvent(year, EventType.PLAYER_COMMAND, RARITY_GOV,
                            civ.getName() + " 紧急主权国债已全部偿还完毕，财政重归轻装！");
                }
            }
            if (gs.mobilizationYearsLeft > 0) {
                gs.mobilizationYearsLeft--;
                if (gs.mobilizationYearsLeft == 0 && isPlayer) {
                    emitEvent(year, EventType.PLAYER_COMMAND, RARITY_GOV,
                            civ.getName() + " 全国总动员令期满解除，社会逐步转回常态。");
                }
            }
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
                if (gs.martialLawActive) {
                    civ.adjustCredibility(-2);
                } else {
                    applyFactionFrictionLocked(civ, gs, year, isPlayer);
                }
                if (gs.suzerainCivId > 0) {
                    Civilization suz = world.findCivilization(gs.suzerainCivId);
                    if (suz != null && suz.getPopulation() > 0 && civ.relationTo(suz.getId()) <= -30) {
                        long oldSuz = gs.suzerainCivId;
                        gs.suzerainCivId = 0L;
                        civ.breakAlliance(oldSuz);
                        suz.breakAlliance(cid);
                        civ.adjustRelation(oldSuz, -25);
                        suz.adjustRelation(cid, -25);
                        emitEvent(year, EventType.WAR, RARITY_FOREIGN + 8,
                                "【附庸叛乱】" + civ.getName() + " 不满 " + suz.getName() + " 的统治，正式揭竿独立！");
                    }
                }
                if (isPlayer && !gs.martialLawActive && year >= gs.lastCrisisYear + 15) {
                    maybeTriggerDomesticCrisisLocked(civ, gs, year);
                }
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
                c.suzerainCivId = gs.suzerainCivId;
                c.emergencyBondYearsLeft = gs.emergencyBondYearsLeft;
                c.mobilizationYearsLeft = gs.mobilizationYearsLeft;
                c.martialLawActive = gs.martialLawActive;
                c.lastCrisisYear = gs.lastCrisisYear;
                c.regime = gs.regime == null || gs.regime.isBlank() ? REGIME_REPUBLIC : gs.regime;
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
                    gs.emergencyBondYearsLeft = Math.max(0, gs.emergencyBondYearsLeft);
                    gs.mobilizationYearsLeft = Math.max(0, gs.mobilizationYearsLeft);
                    if (gs.suzerainCivId < 0) gs.suzerainCivId = 0L;
                    if (gs.regime == null || gs.regime.isBlank()) gs.regime = REGIME_REPUBLIC;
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
                case "PROXY_ARMS" -> {
                    if (secondCivId == null || secondCivId <= 0 || secondCivId == targetCivId || secondCivId == pid) {
                        yield new ActionResult(false, "代理人军援需要选择受益国与宿敌两个不同的外国文明", buildStateLocked(pid));
                    }
                    Civilization rival = world.findCivilization(secondCivId);
                    if (rival == null || rival.getPopulation() <= 0) {
                        yield new ActionResult(false, "宿敌文明不存在或已灭亡", buildStateLocked(pid));
                    }
                    if (actor.getPoints(Civilization.POINT_MILITARY) >= 14) actor.addPoints(Civilization.POINT_MILITARY, -14);
                    else if (actor.getPoints(Civilization.POINT_PRODUCTION) >= 14) actor.addPoints(Civilization.POINT_PRODUCTION, -14);
                    else yield new ActionResult(false, "秘密军援需要 14 军事点或 14 工业点", buildStateLocked(pid));
                    target.addPoints(Civilization.POINT_MILITARY, 18);
                    target.addPoints(Civilization.POINT_PRODUCTION, 10);
                    actor.adjustRelation(target.getId(), 15);
                    target.adjustRelation(pid, 15);
                    target.adjustRelation(rival.getId(), -15);
                    rival.adjustRelation(target.getId(), -15);
                    actor.adjustRelation(rival.getId(), -12);
                    rival.adjustRelation(pid, -12);
                    actor.adjustCredibility(-3);
                    TradeGeoWarService tgw = resolvedTradeGeoWar();
                    int boosted = tgw != null ? tgw.boostProxyCampaign(target.getId(), rival.getId()) : 0;
                    String msg = actor.getName() + " 向 " + target.getName() + " 秘密军援（对抗 " + rival.getName()
                            + "）：受益方军+18 产+10" + (boosted > 0 ? "，推进 " + boosted + " 条前线战役！" : "。");
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_FOREIGN + 2, msg);
                    yield new ActionResult(true, msg, buildStateLocked(pid));
                }
                default -> new ActionResult(false, "未知国际操作：" + op, buildStateLocked(pid));
            };
        });
    }

    // ==================== 政体基因 / 附庸傀儡 / 最后通牒 / 应急红钮 ====================

    public void applyArchetypeForCiv(long civId, String motto, String rawArchetype) {
        String arch = rawArchetype == null ? "BALANCED" : rawArchetype.trim().toUpperCase();
        stateLock.withWriteLock(() -> {
            Civilization civ = world.findCivilization(civId);
            if (civ == null) return;
            CivGovState gs = statesByCiv.computeIfAbsent(civId, id -> new CivGovState());
            if (motto != null && !motto.isBlank()) {
                String clean = motto.trim();
                gs.motto = clean.length() > 60 ? clean.substring(0, 60) : clean;
            }
            switch (arch) {
                case "INDUSTRY_HEGEMON" -> {
                    gs.regime = REGIME_COMMUNE;
                    gs.spendingFocus = "INDUSTRY";
                    gs.environmentPolicy = "COAL_BOOM";
                    gs.tradeOpenness = "PROTECTIONISM";
                    civ.addPoints(Civilization.POINT_PRODUCTION, 20);
                }
                case "TECH_CITYSTATE" -> {
                    gs.regime = REGIME_TECHNOCRACY;
                    gs.spendingFocus = "EDUCATION";
                    gs.mediaPolicy = "FREE_PRESS";
                    gs.militaryPosture = "DISARMED";
                    civ.addPoints(Civilization.POINT_SCIENCE, 22);
                }
                case "TRADE_FEDERATION" -> {
                    gs.regime = REGIME_FEDERATION;
                    gs.tradeOpenness = "FREE_TRADE";
                    gs.taxPolicy = "LOW";
                    gs.mediaPolicy = "FREE_PRESS";
                    civ.addPoints(Civilization.POINT_CULTURE, 15);
                    civ.addPoints(Civilization.POINT_FOOD, 15);
                }
                case "MILITARY_EMPIRE" -> {
                    gs.regime = REGIME_EMPIRE;
                    gs.militaryPosture = "CONSCRIPTION";
                    gs.spendingFocus = "MILITARY_FIRST";
                    gs.taxPolicy = "HIGH";
                    civ.addPoints(Civilization.POINT_MILITARY, 25);
                    if (!civ.getTerritory().isEmpty()) {
                        Region cap = world.getRegionMap().get(civ.getTerritory().get(0));
                        if (cap != null) cap.setFortBonus(10);
                    }
                }
                case "ECO_UTOPIA" -> {
                    gs.regime = REGIME_REPUBLIC;
                    gs.environmentPolicy = "GREEN_NEW_DEAL";
                    gs.spendingFocus = "WELFARE";
                    gs.taxPolicy = "LOW";
                    civ.addPoints(Civilization.POINT_FOOD, 18);
                    civ.addPoints(Civilization.POINT_SCIENCE, 12);
                }
                default -> {
                    gs.regime = REGIME_REPUBLIC;
                    gs.spendingFocus = "BALANCED";
                    gs.taxPolicy = "NORMAL";
                }
            }
        });
    }

    public String getRegimeLabel(long civId) {
        CivGovState gs = statesByCiv.get(civId);
        String id = (gs == null || gs.regime == null || gs.regime.isBlank()) ? REGIME_REPUBLIC : gs.regime;
        return regimeLabelOf(id);
    }

    private static String regimeLabelOf(String id) {
        for (RegimeOption r : REGIME_CATALOG) {
            if (r.id().equalsIgnoreCase(id)) return r.label();
        }
        return "议会共和制";
    }

    public ActionResult changeRegime(String sessionId, String rawRegime) {
        String wanted = rawRegime == null ? "" : rawRegime.trim().toUpperCase();
        RegimeOption target = REGIME_CATALOG.stream()
                .filter(r -> r.id().equals(wanted))
                .findFirst().orElse(null);
        if (target == null) return new ActionResult(false, "未知宪制政体：" + rawRegime, null);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivGovState gs = statesByCiv.computeIfAbsent(pid, id -> new CivGovState());
            String oldId = (gs.regime == null || gs.regime.isBlank()) ? REGIME_REPUBLIC : gs.regime;
            if (oldId.equals(target.id())) {
                return new ActionResult(false, "当前已处于「" + target.label() + "」", buildStateLocked(pid));
            }
            String costNote;
            if (civ.getPoints(Civilization.POINT_CULTURE) >= 15) {
                civ.addPoints(Civilization.POINT_CULTURE, -15);
                costNote = "消耗 15 文化点";
            } else {
                civ.addUnrest(6);
                costNote = "文化点不足，强行修宪致民怨 +6";
            }
            gs.regime = target.id();
            String msg = "已修宪改制为「" + target.label() + "」（" + target.hint() + "；" + costNote + "）。";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_DECREE,
                    "【修宪改制】" + civ.getName() + " 由「" + regimeLabelOf(oldId) + "」改制为「" + target.label() + "」！");
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult releaseVassal(String sessionId, int regionId, String customName) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (civ.getTerritory().size() <= 1) {
                return new ActionResult(false, "至少需要保留一块核心领土，不能将最后领土分封！", buildStateLocked(pid));
            }
            Region r = world.getRegionMap().get(regionId);
            if (r == null || r.getOwnerCivId() != pid) {
                return new ActionResult(false, "只能将己方控制的行省分封为附庸国", buildStateLocked(pid));
            }
            Civilization vassal = releaseVassalInternalLocked(pid, regionId, customName);
            if (vassal == null) return new ActionResult(false, "分封附庸失败", buildStateLocked(pid));
            return new ActionResult(true,
                    "已将「" + r.getName() + "」分封为附庸国「" + vassal.getName() + "」（年进贡 粮+1.2 产+1.2 军+0.8，民怨 -10）",
                    buildStateLocked(pid));
        });
    }

    private Civilization releaseVassalInternalLocked(long suzerainId, int regionId, String customName) {
        Civilization suz = world.findCivilization(suzerainId);
        Region r = world.getRegionMap().get(regionId);
        if (suz == null || suz.getPopulation() <= 0 || r == null || r.getOwnerCivId() != suzerainId) return null;
        if (suz.getTerritory().size() <= 1) return null;

        suz.removeRegion(regionId);
        String vName = (customName != null && !customName.isBlank())
                ? customName.trim() : (r.getName() + "自治领");
        if (vName.length() > 20) vName = vName.substring(0, 20);
        long vPop = Math.max(500L, suz.getPopulation() / Math.max(2, suz.getTerritory().size() + 2));
        Civilization vassal = world.spawnCivilizationAtRegion(vName, vPop, regionId);
        vassal.setTechLevel(Math.max(1, (int) Math.round(suz.getTechLevel() * 0.85)));
        for (String pt : Civilization.POINT_TYPES) {
            vassal.setPoints(pt, 15);
        }
        suz.adjustRelation(vassal.getId(), 75);
        vassal.adjustRelation(suzerainId, 75);
        suz.formAlliance(vassal.getId());
        vassal.formAlliance(suzerainId);
        suz.addUnrest(-10);
        suz.addPrestige(8);
        CivGovState vs = statesByCiv.computeIfAbsent(vassal.getId(), id -> new CivGovState());
        vs.suzerainCivId = suzerainId;
        world.exploreAround(suz);
        world.exploreAround(vassal);
        emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_FOREIGN,
                "【分封自治】" + suz.getName() + " 将「" + r.getName() + "」改制分封为附庸国「" + vassal.getName() + "」！");
        return vassal;
    }

    public ActionResult annexVassal(String sessionId, long vassalCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization suz = world.findCivilization(pid);
            Civilization vassal = world.findCivilization(vassalCivId);
            if (suz == null || suz.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (vassal == null || vassal.getPopulation() <= 0 || getSuzerainId(vassalCivId) != pid) {
                return new ActionResult(false, "目标不是你的有效附庸国", buildStateLocked(pid));
            }
            if (suz.relationTo(vassalCivId) < 30) {
                return new ActionResult(false, "附庸关系不足 30（当前 " + suz.relationTo(vassalCivId) + "），请先援助或拉拢改善关系",
                        buildStateLocked(pid));
            }
            if (suz.getPoints(Civilization.POINT_CULTURE) >= 15) {
                suz.addPoints(Civilization.POINT_CULTURE, -15);
            } else if (suz.getPoints(Civilization.POINT_PRODUCTION) >= 15) {
                suz.addPoints(Civilization.POINT_PRODUCTION, -15);
            } else if (suz.totalPoints() >= 15) {
                deductTotalPoints(suz, 15);
            } else {
                return new ActionResult(false, "吞并附庸国需要 15 文化点/工业点（或总点数 ≥15）", buildStateLocked(pid));
            }
            List<Integer> moved = new ArrayList<>(vassal.getTerritory());
            for (Integer rid : moved) {
                Region r = world.getRegionMap().get(rid);
                if (r != null) {
                    r.setOwnerCivId((int) pid);
                    suz.addRegion(rid);
                    vassal.removeRegion(rid);
                }
            }
            suz.setPopulation(suz.getPopulation() + Math.round(vassal.getPopulation() * 0.8));
            CivGovState vs = statesByCiv.get(vassalCivId);
            if (vs != null) vs.suzerainCivId = 0L;
            String vName = vassal.getName();
            world.extinguishCivilization(vassal);
            world.exploreAround(suz);
            suz.addPrestige(10);
            suz.addUnrest(5);
            suz.adjustCredibility(-3);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_FOREIGN + 2,
                    "【和平吞并】" + suz.getName() + " 正式并入附庸国「" + vName + "」（收回 " + moved.size() + " 处行省）！");
            return new ActionResult(true, "已成功吞并附庸国「" + vName + "」（收回 " + moved.size() + " 处领土）",
                    buildStateLocked(pid));
        });
    }

    public ActionResult liberateVassal(String sessionId, long vassalCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization suz = world.findCivilization(pid);
            Civilization vassal = world.findCivilization(vassalCivId);
            if (suz == null || suz.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (vassal == null || vassal.getPopulation() <= 0 || getSuzerainId(vassalCivId) != pid) {
                return new ActionResult(false, "目标不是你的有效附庸国", buildStateLocked(pid));
            }
            CivGovState vs = statesByCiv.get(vassalCivId);
            if (vs != null) vs.suzerainCivId = 0L;
            suz.adjustRelation(vassalCivId, 25);
            vassal.adjustRelation(pid, 25);
            suz.adjustCredibility(8);
            suz.addPrestige(10);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_FOREIGN,
                    "【主权归还】" + suz.getName() + " 宣布释放附庸国「" + vassal.getName() + "」恢复完全独立（信誉 +8，关系 +25）。");
            return new ActionResult(true, "已释放「" + vassal.getName() + "」独立（信誉 +8，威望 +10）",
                    buildStateLocked(pid));
        });
    }

    public ActionResult declareIndependence(String sessionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivGovState gs = statesByCiv.get(pid);
            long suzId = gs == null ? 0L : gs.suzerainCivId;
            if (suzId <= 0L) return new ActionResult(false, "当前国家本就是主权独立国家", buildStateLocked(pid));
            gs.suzerainCivId = 0L;
            Civilization suz = world.findCivilization(suzId);
            String suzName = suz != null ? suz.getName() : ("文明-" + suzId);
            civ.breakAlliance(suzId);
            if (suz != null) {
                suz.breakAlliance(pid);
                suz.adjustRelation(pid, -35);
            }
            civ.adjustRelation(suzId, -35);
            civ.addPrestige(15);
            emitEvent(world.getYear(), EventType.WAR, RARITY_FOREIGN + 6,
                    "【独立宣言】" + civ.getName() + " 宣布摆脱 " + suzName + " 宗主控制，恢复完全独立！");
            return new ActionResult(true, "已宣布脱离「" + suzName + "」独立（威望 +15，双边关系 -35）",
                    buildStateLocked(pid));
        });
    }

    public UltimatumResult issueUltimatum(String sessionId, long targetCivId, String rawDemand, Integer regionId) {
        String demand = rawDemand == null ? "DEMAND_REGION" : rawDemand.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization actor = world.findCivilization(pid);
            if (actor == null || actor.getPopulation() <= 0) {
                return new UltimatumResult(false, false, false, "找不到存活文明", null);
            }
            Civilization target = world.findCivilization(targetCivId);
            if (target == null || target.getPopulation() <= 0 || target.getId() == pid) {
                return new UltimatumResult(false, false, false, "请选择有效的外国目标", buildStateLocked(pid));
            }
            Region targetRegion = null;
            if ("DEMAND_REGION".equals(demand)) {
                if (target.getTerritory().size() <= 1) {
                    return new UltimatumResult(false, false, false,
                            target.getName() + " 仅剩最后一块领土，请改用「逼迫称臣（附庸）」！", buildStateLocked(pid));
                }
                if (regionId != null && regionId > 0) {
                    Region req = world.getRegionMap().get(regionId);
                    if (req != null && req.getOwnerCivId() == target.getId()) targetRegion = req;
                }
                if (targetRegion == null) {
                    targetRegion = world.borderRegionBetween(actor, target);
                }
                if (targetRegion == null) {
                    int lastRid = target.getTerritory().get(target.getTerritory().size() - 1);
                    targetRegion = world.getRegionMap().get(lastRid);
                }
                if (targetRegion == null) {
                    return new UltimatumResult(false, false, false, "找不到可索要的领土", buildStateLocked(pid));
                }
            }

            double actorPower = militaryPowerOf(actor);
            CivGovState actorGs = statesByCiv.get(pid);
            if (actorGs != null && REGIME_EMPIRE.equals(actorGs.regime)) {
                actorPower *= 1.15;
            }
            double targetPower = Math.max(1.0, militaryPowerOf(target));
            boolean hasStrongAlly = target.getAllies().stream()
                    .filter(id -> id != null && id != pid)
                    .map(world::findCivilization)
                    .anyMatch(a -> a != null && a.getPopulation() > 0);
            if (hasStrongAlly) targetPower *= 1.25;
            String pers = target.getPersonality();
            if (Civilization.PERSONALITY_WARMONGER.equals(pers) || Civilization.PERSONALITY_ZEALOT.equals(pers)) {
                targetPower *= 1.15;
            }
            if ("DEMAND_VASSAL".equals(demand)) targetPower *= 1.20;
            double effectiveRatio = (actorPower / targetPower) + (actor.getCredibility() - 60) * 0.004;

            double threshold = switch (demand) {
                case "DEMAND_TRIBUTE" -> 1.25;
                case "DEMAND_VASSAL" -> 1.85;
                default -> 1.55;
            };
            if (effectiveRatio >= threshold) {
                String msg;
                if ("DEMAND_TRIBUTE".equals(demand)) {
                    int f = Math.min(25, target.getPoints(Civilization.POINT_FOOD));
                    int p = Math.min(25, target.getPoints(Civilization.POINT_PRODUCTION));
                    int m = Math.min(15, target.getPoints(Civilization.POINT_MILITARY));
                    target.addPoints(Civilization.POINT_FOOD, -f);
                    target.addPoints(Civilization.POINT_PRODUCTION, -p);
                    target.addPoints(Civilization.POINT_MILITARY, -m);
                    actor.addPoints(Civilization.POINT_FOOD, f);
                    actor.addPoints(Civilization.POINT_PRODUCTION, p);
                    actor.addPoints(Civilization.POINT_MILITARY, m);
                    actor.adjustRelation(target.getId(), -18);
                    target.adjustRelation(pid, -18);
                    actor.addPrestige(10);
                    msg = target.getName() + " 慑于我方军威屈服纳贡：粮+" + f + " 产+" + p + " 军+" + m + "（实力比 " + String.format("%.2f", effectiveRatio) + "）！";
                } else if ("DEMAND_VASSAL".equals(demand)) {
                    CivGovState ts = statesByCiv.computeIfAbsent(target.getId(), id -> new CivGovState());
                    ts.suzerainCivId = pid;
                    actor.formAlliance(target.getId());
                    target.formAlliance(pid);
                    actor.adjustRelation(target.getId(), -10);
                    target.adjustRelation(pid, -10);
                    actor.addPrestige(18);
                    msg = target.getName() + " 慑于强权被迫称臣纳贡，正式成为我国附庸国（实力比 " + String.format("%.2f", effectiveRatio) + "）！";
                } else {
                    target.removeRegion(targetRegion.getId());
                    targetRegion.setOwnerCivId((int) pid);
                    actor.addRegion(targetRegion.getId());
                    world.exploreAround(actor);
                    actor.adjustRelation(target.getId(), -28);
                    target.adjustRelation(pid, -28);
                    actor.addPrestige(14);
                    msg = target.getName() + " 在最后通牒下和平割让「" + targetRegion.getName() + "」（实力比 " + String.format("%.2f", effectiveRatio) + "）！";
                }
                emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_FOREIGN + 6,
                        "【最后通牒屈服】" + actor.getName() + " → " + msg);
                return new UltimatumResult(true, true, false, msg, buildStateLocked(pid));
            }

            actor.breakAlliance(target.getId());
            target.breakAlliance(pid);
            actor.adjustRelation(target.getId(), -45);
            target.adjustRelation(pid, -45);
            actor.addTension(20);
            target.addTension(20);
            actor.adjustCredibility(-4);

            boolean startedCampaign = false;
            Region enemyBorder = world.borderRegionBetween(actor, target);
            if (enemyBorder != null) {
                Integer fromRid = null;
                for (Integer ownedId : actor.getTerritory()) {
                    if (enemyBorder.getNeighbors().contains(ownedId)) {
                        fromRid = ownedId;
                        break;
                    }
                }
                TradeGeoWarService tgw = resolvedTradeGeoWar();
                if (fromRid != null && tgw != null) {
                    startedCampaign = tgw.launchSystemCampaign(pid, fromRid, enemyBorder.getId());
                }
            }
            String msg = target.getName() + " 断然拒绝了最后通牒（实力比 " + String.format("%.2f", effectiveRatio)
                    + " < " + String.format("%.2f", threshold) + "），双边关系 -45，正式走向对抗"
                    + (startedCampaign ? "并拉响边境围城战火！" : "！");
            emitEvent(world.getYear(), EventType.WAR, RARITY_FOREIGN + 8,
                    "【通牒破裂】" + actor.getName() + " 对 " + target.getName() + "：" + msg);
            return new UltimatumResult(true, false, true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult emergencyAction(String sessionId, String rawAction) {
        String action = rawAction == null ? "" : rawAction.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivGovState gs = statesByCiv.computeIfAbsent(pid, id -> new CivGovState());
            return switch (action) {
                case "EMERGENCY_BOND" -> {
                    if (gs.emergencyBondYearsLeft > 0) {
                        yield new ActionResult(false, "上一笔紧急主权国债尚在偿还中（剩 " + gs.emergencyBondYearsLeft + " 年）", buildStateLocked(pid));
                    }
                    gs.emergencyBondYearsLeft = 8;
                    civ.addPoints(Civilization.POINT_PRODUCTION, 28);
                    civ.addPoints(Civilization.POINT_FOOD, 24);
                    civ.addPoints(Civilization.POINT_MILITARY, 18);
                    String msg = "已紧急发行主权国债：产+28 粮+24 军+18（未来 8 年每年偿债 产-2.0 粮-1.5）。";
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_FOREIGN,
                            civ.getName() + " " + msg);
                    yield new ActionResult(true, msg, buildStateLocked(pid));
                }
                case "GENERAL_MOBILIZATION" -> {
                    if (gs.mobilizationYearsLeft > 0) {
                        yield new ActionResult(false, "全国总动员令正在执行中（剩 " + gs.mobilizationYearsLeft + " 年）", buildStateLocked(pid));
                    }
                    gs.mobilizationYearsLeft = 6;
                    civ.addPoints(Civilization.POINT_MILITARY, 35);
                    civ.addUnrest(10);
                    addTempBonus(gs, FACTION_CITIZENS, -15);
                    String msg = "已发布全国总动员：军+35（未来 6 年年产 军+2.5 产+1.0 粮-1.2），民怨 +10。";
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_FOREIGN + 2,
                            civ.getName() + " " + msg);
                    yield new ActionResult(true, msg, buildStateLocked(pid));
                }
                case "MARTIAL_LAW" -> {
                    gs.martialLawActive = !gs.martialLawActive;
                    if (gs.martialLawActive) {
                        civ.adjustCredibility(-6);
                        civ.addUnrest(-10);
                        String msg = "已宣布全国戒严：民怨 -10，暂时冻结罢工/兵变/危机触发（信誉 -6，持续期间 科-1.5/年 文-1.0/年）。";
                        emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_FOREIGN + 3,
                                civ.getName() + " " + msg);
                        yield new ActionResult(true, msg, buildStateLocked(pid));
                    } else {
                        civ.adjustCredibility(4);
                        String msg = "已解除全国戒严状态，社会与学术重回正轨（信誉 +4）。";
                        emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_GOV,
                                civ.getName() + " " + msg);
                        yield new ActionResult(true, msg, buildStateLocked(pid));
                    }
                }
                default -> new ActionResult(false, "未知应急指令：" + action, buildStateLocked(pid));
            };
        });
    }

    private void maybeTriggerDomesticCrisisLocked(Civilization civ, CivGovState gs, int year) {
        InteractiveEventService iev = resolvedInteractiveEvents();
        if (iev == null) return;
        List<FactionView> factions = computeFactionsLocked(civ, gs, year);
        String crisisCat = null;
        if (civ.getUnrest() >= 55 && civ.getTerritory().size() >= 3) {
            crisisCat = "DOMESTIC_SEPARATISM";
        } else {
            boolean milAngry = factions.stream().anyMatch(f -> FACTION_MILITARY.equals(f.id()) && f.approval() < 25 && !f.suppressed());
            boolean ecoAngry = factions.stream().anyMatch(f ->
                    (FACTION_CITIZENS.equals(f.id()) || FACTION_MERCHANTS.equals(f.id())) && f.approval() < 25 && !f.suppressed());
            if (milAngry) crisisCat = "DOMESTIC_COUP";
            else if (ecoAngry) crisisCat = "DOMESTIC_STRIKE";
        }
        if (crisisCat != null && iev.triggerForPlayer(crisisCat, year)) {
            gs.lastCrisisYear = year;
        }
    }

    private static double militaryPowerOf(Civilization c) {
        return c.getPopulation() / 200.0
                + c.getTechLevel() * 1.5
                + c.getPoints(Civilization.POINT_MILITARY) * 8.0
                + c.getMilitary() * 4.0
                + c.getTerritory().size() * 60.0;
    }

    // ==================== 内部结算 ====================

    private GovernanceState buildStateLocked(long civId) {
        Civilization civ = world.findCivilization(civId);
        if (civ == null || civ.getPopulation() <= 0) {
            return new GovernanceState(false, -1L, "", "", null, "", Map.of(), LEVER_LABELS,
                    POLICY_CATALOG, List.of(), List.of(), 0, GovBonusSummary.ZERO, List.of(),
                    0L, "", List.of(), EmergencyView.IDLE, REGIME_REPUBLIC, regimeLabelOf(REGIME_REPUBLIC), REGIME_CATALOG);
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
        List<VassalView> vassals = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() == civId) continue;
            others.add(new ForeignCivBrief(c.getId(), c.getName(), civ.relationTo(c.getId()),
                    civ.isAlliedWith(c.getId()), c.getTerritory().size()));
            if (getSuzerainId(c.getId()) == civId) {
                vassals.add(new VassalView(c.getId(), c.getName(), c.getTerritory().size(),
                        c.getPopulation(), civ.relationTo(c.getId()), 1.2, 1.2, 0.8));
            }
        }
        long suzId = getSuzerainId(civId);
        String suzName = "";
        if (suzId > 0) {
            Civilization sc = world.findCivilization(suzId);
            if (sc != null) suzName = sc.getName();
        }
        EmergencyView emergency = new EmergencyView(gs.emergencyBondYearsLeft, gs.mobilizationYearsLeft, gs.martialLawActive);
        String regimeId = (gs.regime == null || gs.regime.isBlank()) ? REGIME_REPUBLIC : gs.regime;
        return new GovernanceState(true, civId, civ.getName(), gs.motto == null ? "" : gs.motto,
                capId, capName, gs.policyMap(), LEVER_LABELS, POLICY_CATALOG,
                List.copyOf(gs.decrees == null ? List.of() : gs.decrees),
                factions, bonus.avgApproval(), bonus, others, suzId, suzName, vassals, emergency,
                regimeId, regimeLabelOf(regimeId), REGIME_CATALOG);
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
        if (gs.martialLawActive) {
            add(scores, notes, FACTION_CITIZENS, -15, "全国戒严");
            add(scores, notes, FACTION_ACADEMIA, -15, "戒严管制");
            add(scores, notes, FACTION_MILITARY, 10, "军管扩权");
        }
        String regimeId = (gs.regime == null || gs.regime.isBlank()) ? REGIME_REPUBLIC : gs.regime;
        switch (regimeId) {
            case REGIME_EMPIRE -> add(scores, notes, FACTION_CITIZENS, -6, "中央集权");
            case REGIME_TECHNOCRACY -> { add(scores, notes, FACTION_ACADEMIA, 12, "技术官僚"); add(scores, notes, FACTION_CONSERVATIVES, -10, "打破旧礼"); }
            case REGIME_COMMUNE -> { add(scores, notes, FACTION_CITIZENS, 12, "公社保障"); add(scores, notes, FACTION_MERCHANTS, -12, "抑制资本"); }
            case REGIME_FEDERATION -> add(scores, notes, FACTION_CONSERVATIVES, 8, "地方自治");
            default -> add(scores, notes, FACTION_CITIZENS, 3, "代议制");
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

        String regimeId = (gs.regime == null || gs.regime.isBlank()) ? REGIME_REPUBLIC : gs.regime;
        boolean isFed = REGIME_FEDERATION.equals(regimeId);
        switch (regimeId) {
            case REGIME_FEDERATION -> unrest -= 1;
            case REGIME_EMPIRE -> mil += 1.2;
            case REGIME_TECHNOCRACY -> { sci += 1.5; prod += 0.8; }
            case REGIME_COMMUNE -> { food += 1.4; prod += 1.0; }
            default -> { sci += 0.6; cul += 0.6; }
        }

        for (int rid : civ.getTerritory()) {
            Region r = world.getRegionMap().get(rid);
            if (r == null || r.getInfraLevel() <= 0) continue;
            int lv = r.getInfraLevel();
            double infraMult = isFed ? 1.25 : 1.0;
            food += lv * 0.6 * infraMult;
            prod += lv * 0.6 * infraMult;
            sci += lv * 0.4 * infraMult;
        }

        // 附庸国岁贡收入
        long cid = civ.getId();
        double tribMult = isFed ? 1.30 : 1.0;
        for (Civilization other : world.aliveCivilizations()) {
            if (other.getId() != cid && getSuzerainId(other.getId()) == cid) {
                food += 1.2 * tribMult;
                prod += 1.2 * tribMult;
                mil += 0.8 * tribMult;
            }
        }
        if (gs.emergencyBondYearsLeft > 0) {
            prod -= 2.0;
            food -= 1.5;
        }
        if (gs.mobilizationYearsLeft > 0) {
            mil += 2.5;
            prod += 1.0;
            food -= 1.2;
        }
        if (gs.martialLawActive) {
            mil += 1.0;
            sci -= 1.5;
            cul -= 1.0;
            unrest -= 3;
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
