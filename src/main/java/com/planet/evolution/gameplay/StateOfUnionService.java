package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
 * 国家每日简报、综合国力评估、红灯风险雷达、六大内阁执行卡片与五年国情咨文施政纲领系统。
 * 全部同级服务通过 ObjectProvider 惰性解析，零 Spring 循环依赖。
 */
@Service
public class StateOfUnionService implements GameplayTickHook {

    public static final String FOCUS_ECONOMIC = "ECONOMIC_REVIVAL";
    public static final String FOCUS_MILITARY = "MILITARY_DETERRENCE";
    public static final String FOCUS_TECH = "TECH_INNOVATION";
    public static final String FOCUS_GREEN = "GREEN_HARMONY";
    public static final String FOCUS_DIPLOMACY = "DIPLOMATIC_LEADERSHIP";

    private static final int ADDRESS_COOLDOWN = 5;
    private static final int FOCUS_DURATION = 5;
    private static final int MAX_HISTORY = 15;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class ActiveFocus {
        public String code = "";
        public String title = "";
        public String theme = "";
        public int yearsLeft = FOCUS_DURATION;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AddressRecord(int year, String focusCode, String focusTitle, String theme, String summary) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class CivSotuState {
        public int lastAddressYear = -999;
        public ActiveFocus activeFocus = null;
        public List<AddressRecord> history = new ArrayList<>();
    }

    public record SotuBonusSummary(double foodPerYear, double prodPerYear, double sciPerYear,
            double milPerYear, double culPerYear) {
        public static final SotuBonusSummary ZERO = new SotuBonusSummary(0, 0, 0, 0, 0);
    }

    public record BriefingAlert(String severity, String title, String detail, String targetTab, String actionLabel) {}

    public record CabinetCard(String key, String minister, String headline, String metrics, String targetTab) {}

    public record ScoreBreakdown(int economy, int military, int diplomacy, int stability,
            int innovation, int composite, String grade) {}

    public record BriefingState(boolean ok, int year, long civId, String civName,
            String regimeLabel, String blocName, ScoreBreakdown scores,
            int addressCooldownLeft, ActiveFocus activeFocus, SotuBonusSummary annualBonus,
            List<BriefingAlert> alerts, List<CabinetCard> cabinetCards, List<AddressRecord> history) {}

    public record ActionResult(boolean ok, String message, BriefingState state) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SotuSnapshot(Map<Long, CivSotuState> civs) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;
    private final Map<Long, CivSotuState> statesByCiv = new LinkedHashMap<>();

    @Autowired(required = false) private ObjectProvider<MacroEconomyService> macroProvider;
    @Autowired(required = false) private ObjectProvider<GovernanceService> governanceProvider;
    @Autowired(required = false) private ObjectProvider<BlocAndIntelService> blocProvider;
    @Autowired(required = false) private ObjectProvider<StrategicProgramService> programProvider;
    @Autowired(required = false) private ObjectProvider<DiplomaticSummitService> summitProvider;
    @Autowired(required = false) private ObjectProvider<RegionalGovernanceService> regionalProvider;
    @Autowired(required = false) private ObjectProvider<PublicOpinionMediaService> mediaProvider;
    @Autowired(required = false) private ObjectProvider<MilitaryDoctrineService> militaryProvider;
    @Autowired(required = false) private ObjectProvider<GlobalMarketService> marketProvider;
    @Autowired(required = false) private ObjectProvider<SecurityCouncilService> councilProvider;
    @Autowired(required = false) private ObjectProvider<SpaceAgencyService> spaceProvider;
    @Autowired(required = false) private ObjectProvider<CyberFinanceService> cyberProvider;

    private volatile MacroEconomyService directMacro;
    private volatile GovernanceService directGovernance;
    private volatile BlocAndIntelService directBloc;
    private volatile StrategicProgramService directProgram;
    private volatile DiplomaticSummitService directSummit;
    private volatile RegionalGovernanceService directRegional;
    private volatile PublicOpinionMediaService directMedia;
    private volatile MilitaryDoctrineService directMilitary;
    private volatile GlobalMarketService directMarket;
    private volatile SecurityCouncilService directCouncil;
    private volatile SpaceAgencyService directSpace;
    private volatile CyberFinanceService directCyber;

    @Autowired
    public StateOfUnionService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            @Autowired(required = false) PlayerService playerService) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.playerService = playerService;
    }

    public void setMacroEconomyService(MacroEconomyService s) { this.directMacro = s; }
    public void setGovernanceService(GovernanceService s) { this.directGovernance = s; }
    public void setBlocAndIntelService(BlocAndIntelService s) { this.directBloc = s; }
    public void setStrategicProgramService(StrategicProgramService s) { this.directProgram = s; }
    public void setDiplomaticSummitService(DiplomaticSummitService s) { this.directSummit = s; }
    public void setRegionalGovernanceService(RegionalGovernanceService s) { this.directRegional = s; }
    public void setPublicOpinionMediaService(PublicOpinionMediaService s) { this.directMedia = s; }
    public void setMilitaryDoctrineService(MilitaryDoctrineService s) { this.directMilitary = s; }
    public void setGlobalMarketService(GlobalMarketService s) { this.directMarket = s; }
    public void setSecurityCouncilService(SecurityCouncilService s) { this.directCouncil = s; }
    public void setSpaceAgencyService(SpaceAgencyService s) { this.directSpace = s; }
    public void setCyberFinanceService(CyberFinanceService s) { this.directCyber = s; }

    private MacroEconomyService macro() { return directMacro != null ? directMacro : (macroProvider != null ? macroProvider.getIfAvailable() : null); }
    private GovernanceService governance() { return directGovernance != null ? directGovernance : (governanceProvider != null ? governanceProvider.getIfAvailable() : null); }
    private BlocAndIntelService bloc() { return directBloc != null ? directBloc : (blocProvider != null ? blocProvider.getIfAvailable() : null); }
    private StrategicProgramService program() { return directProgram != null ? directProgram : (programProvider != null ? programProvider.getIfAvailable() : null); }
    private DiplomaticSummitService summit() { return directSummit != null ? directSummit : (summitProvider != null ? summitProvider.getIfAvailable() : null); }
    private RegionalGovernanceService regional() { return directRegional != null ? directRegional : (regionalProvider != null ? regionalProvider.getIfAvailable() : null); }
    private PublicOpinionMediaService media() { return directMedia != null ? directMedia : (mediaProvider != null ? mediaProvider.getIfAvailable() : null); }
    private MilitaryDoctrineService military() { return directMilitary != null ? directMilitary : (militaryProvider != null ? militaryProvider.getIfAvailable() : null); }
    private GlobalMarketService market() { return directMarket != null ? directMarket : (marketProvider != null ? marketProvider.getIfAvailable() : null); }
    private SecurityCouncilService council() { return directCouncil != null ? directCouncil : (councilProvider != null ? councilProvider.getIfAvailable() : null); }
    private SpaceAgencyService space() { return directSpace != null ? directSpace : (spaceProvider != null ? spaceProvider.getIfAvailable() : null); }
    private CyberFinanceService cyber() { return directCyber != null ? directCyber : (cyberProvider != null ? cyberProvider.getIfAvailable() : null); }

    // ==================== 演化与存档钩子 ====================

    @Override
    public String stateKey() {
        return "state_of_union";
    }

    @Override
    public void onTick(int year) {
        stateLock.withWriteLock(() -> {
            for (Civilization civ : world.aliveCivilizations()) {
                CivSotuState st = statesByCiv.get(civ.getId());
                if (st != null && st.activeFocus != null) {
                    st.activeFocus.yearsLeft--;
                    if (st.activeFocus.yearsLeft <= 0) {
                        st.activeFocus = null;
                    }
                }
            }
        });
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(statesByCiv::clear);
    }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> new SotuSnapshot(new LinkedHashMap<>(statesByCiv)));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper mapper) {
        if (node == null || node.isNull()) return;
        try {
            SotuSnapshot snap = mapper.treeToValue(node, SotuSnapshot.class);
            stateLock.withWriteLock(() -> {
                statesByCiv.clear();
                if (snap.civs() != null) statesByCiv.putAll(snap.civs());
            });
        } catch (Exception ignored) {
            // 存档兼容
        }
    }

    // ==================== 核心查询与国情咨文 ====================

    public BriefingState getBriefing(String sessionId) {
        return stateLock.withReadLock(() -> buildBriefingLocked(sessionId, resolvePlayerCivId(sessionId)));
    }

    public SotuBonusSummary estimateAnnualBonus(long civId) {
        return stateLock.withReadLock(() -> {
            CivSotuState st = statesByCiv.get(civId);
            if (st == null || st.activeFocus == null || st.activeFocus.yearsLeft <= 0) {
                return SotuBonusSummary.ZERO;
            }
            return bonusForFocus(st.activeFocus.code);
        });
    }

    public String formatChatBriefing(String sessionId) {
        BriefingState b = getBriefing(sessionId);
        if (!b.ok()) return "当前找不到存活的玩家文明。";
        StringBuilder sb = new StringBuilder();
        sb.append("【").append(b.civName()).append(" · Y").append(b.year()).append(" 国家简报】\n");
        sb.append("综合评级：").append(b.scores().grade()).append("（").append(b.scores().composite()).append("分） | 政体：")
                .append(b.regimeLabel());
        if (b.blocName() != null && !b.blocName().isBlank()) {
            sb.append(" | 集团：").append(b.blocName());
        }
        sb.append("\n五维得分：经济 ").append(b.scores().economy())
                .append(" / 军事 ").append(b.scores().military())
                .append(" / 外交 ").append(b.scores().diplomacy())
                .append(" / 稳定 ").append(b.scores().stability())
                .append(" / 创新 ").append(b.scores().innovation());
        if (b.activeFocus() != null) {
            sb.append("\n施政纲领：「").append(b.activeFocus().title).append("」— ").append(b.activeFocus().theme)
                    .append("（余 ").append(b.activeFocus().yearsLeft).append(" 年）");
        }
        if (!b.alerts().isEmpty()) {
            BriefingAlert top = b.alerts().get(0);
            sb.append("\n重点提示：").append(top.title()).append(" — ").append(top.detail());
        }
        return sb.toString();
    }

    public ActionResult deliverAddress(String sessionId, String rawFocus, String rawTheme) {
        String focus = normalizeFocus(rawFocus);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) {
                return new ActionResult(false, "找不到存活文明", null);
            }
            CivSotuState st = statesByCiv.computeIfAbsent(pid, k -> new CivSotuState());
            int year = world.getYear();
            int cd = Math.max(0, ADDRESS_COOLDOWN - (year - st.lastAddressYear));
            if (cd > 0) {
                return new ActionResult(false, "国情咨文发表冷却中，还需 " + cd + " 年", buildBriefingLocked(sessionId, pid));
            }
            String title = focusLabel(focus);
            String theme = rawTheme == null ? "" : rawTheme.trim();
            if (theme.length() > 30) theme = theme.substring(0, 30);
            if (theme.isEmpty()) theme = title;

            ActiveFocus af = new ActiveFocus();
            af.code = focus;
            af.title = title;
            af.theme = theme;
            af.yearsLeft = FOCUS_DURATION;
            st.activeFocus = af;
            st.lastAddressYear = year;

            civ.setUnrest(civ.getUnrest() - 5);
            civ.setPrestige(civ.getPrestige() + 10);
            civ.setCredibility(civ.getCredibility() + 6);

            String extra = "";
            if (FOCUS_GREEN.equals(focus)) {
                Planet p = world.getPlanet();
                if (p != null) p.setCarbonLevel(Math.max(200.0, p.getCarbonLevel() - 15.0));
                extra = "、全球碳排放 -15";
            } else if (FOCUS_DIPLOMACY.equals(focus)) {
                for (Civilization other : world.aliveCivilizations()) {
                    if (other.getId() == pid) continue;
                    civ.adjustRelation(other.getId(), 5);
                    other.adjustRelation(pid, 5);
                }
                extra = "、各国关系 +5";
            }

            String summary = "发表「" + title + "」国情咨文（主题：" + theme + "）：民怨 -5、威望 +10、信誉 +6" + extra + "，开启 5 年纲领加成。";
            st.history.add(0, new AddressRecord(year, focus, title, theme, summary));
            while (st.history.size() > MAX_HISTORY) st.history.remove(st.history.size() - 1);
            emitEvent(year, EventType.PLAYER_COMMAND, 65, civ.getName() + " " + summary);
            return new ActionResult(true, summary, buildBriefingLocked(sessionId, pid));
        });
    }

    // ==================== 内部聚合逻辑 ====================

    private BriefingState buildBriefingLocked(String sessionId, long pid) {
        Civilization civ = world.findCivilization(pid);
        int year = world.getYear();
        if (civ == null || civ.getPopulation() <= 0) {
            return new BriefingState(false, year, -1L, "", "", "",
                    new ScoreBreakdown(0, 0, 0, 0, 0, 0, "D"), 0, null,
                    SotuBonusSummary.ZERO, List.of(), List.of(), List.of());
        }
        CivSotuState st = statesByCiv.getOrDefault(pid, new CivSotuState());
        int cd = Math.max(0, ADDRESS_COOLDOWN - (year - st.lastAddressYear));

        MacroEconomyService.EconomyHudSummary macroHud = MacroEconomyService.EconomyHudSummary.DEFAULT;
        try {
            if (macro() != null) macroHud = macro().getHudSummary(pid);
        } catch (Exception ignored) {}

        String regimeLabel = "议会共和制";
        try {
            if (governance() != null) regimeLabel = governance().getRegimeLabel(pid);
        } catch (Exception ignored) {}

        String blocName = "";
        try {
            if (bloc() != null) blocName = bloc().getBlocNameOf(pid);
        } catch (Exception ignored) {}

        StrategicProgramService.ProgramState prog = null;
        try {
            if (program() != null) prog = program().getState(sessionId);
        } catch (Exception ignored) {}

        DiplomaticSummitService.SummitState sum = null;
        try {
            if (summit() != null) sum = summit().getState(sessionId);
        } catch (Exception ignored) {}

        RegionalGovernanceService.RegionalOverview reg = null;
        try {
            if (regional() != null) reg = regional().getOverview(sessionId);
        } catch (Exception ignored) {}

        PublicOpinionMediaService.MediaState med = null;
        try {
            if (media() != null) med = media().getState(sessionId);
        } catch (Exception ignored) {}

        MilitaryDoctrineService.MilitaryState mil = null;
        try {
            if (military() != null) mil = military().getState(sessionId);
        } catch (Exception ignored) {}

        GlobalMarketService.MarketState mkt = null;
        try {
            if (market() != null) mkt = market().getState(sessionId);
        } catch (Exception ignored) {}

        int legitimacy = med != null && med.ok() ? med.legitimacy() : 60;
        int readiness = mil != null && mil.ok() ? mil.readiness() : 58;
        int warheads = prog != null && prog.ok() ? prog.warheads() : 0;
        int activeProjects = prog != null && prog.ok() ? prog.activeProjects().size() : 0;
        int conflicts = sum != null && sum.ok() ? sum.activeConflicts().size() : 0;
        int sezCount = reg != null && reg.ok() ? reg.sezCount() : 0;
        int maxSez = reg != null && reg.ok() ? reg.maxSez() : 3;
        int embargoes = mkt != null && mkt.ok() ? mkt.embargoes().size() : 0;

        int economyScore = (int) Math.round(clamp(
                45 + macroHud.treasury() * 0.14 + (macroHud.gdpIndex() - 100.0) * 0.6 - macroHud.inflation() * 2.2,
                10, 100));
        int militaryScore = (int) Math.round(clamp(
                readiness * 0.62 + Math.min(25, warheads * 6) + Math.min(20, civ.getPoints(Civilization.POINT_MILITARY) * 0.25),
                10, 100));
        int diplomacyScore = (int) Math.round(clamp(
                42 + (civ.getCredibility() - 40) * 0.45 + (civ.getPrestige() - 25) * 0.35 + (blocName.isBlank() ? 0 : 8),
                10, 100));
        int stabilityScore = (int) Math.round(clamp(
                legitimacy * 0.62 + (100 - civ.getUnrest()) * 0.38,
                10, 100));
        int innovationScore = (int) Math.round(clamp(
                28 + civ.getTechLevel() / 80.0 + activeProjects * 10 + sezCount * 6,
                10, 100));
        int composite = (int) Math.round((economyScore + militaryScore + diplomacyScore + stabilityScore + innovationScore) / 5.0);
        String grade = composite >= 85 ? "S" : composite >= 72 ? "A" : composite >= 58 ? "B" : composite >= 42 ? "C" : "D";
        ScoreBreakdown scores = new ScoreBreakdown(economyScore, militaryScore, diplomacyScore, stabilityScore, innovationScore, composite, grade);

        // 红灯风险雷达
        List<BriefingAlert> alerts = new ArrayList<>();
        if (civ.getUnrest() >= 50) {
            alerts.add(new BriefingAlert("HIGH", "国内民怨高企", "当前民怨达 " + civ.getUnrest() + "，存在动荡风险。", "factions", "去安抚"));
        }
        if (macroHud.treasury() < 40) {
            alerts.add(new BriefingAlert("HIGH", "国库储备偏低", "国库仅余 " + Math.round(macroHud.treasury()) + "，建议调控或举债。", "macro", "去财政"));
        }
        if (macroHud.inflation() >= 7.5) {
            alerts.add(new BriefingAlert("MED", "通胀压力偏高", "当前通胀 " + macroHud.inflation() + "%，建议央行加息。", "macro", "去调控"));
        }
        if (legitimacy < 48) {
            alerts.add(new BriefingAlert("MED", "执政合法性偏低", "合法性仅 " + legitimacy + "/100，建议改善舆论或举行公投。", "media", "去公投"));
        }
        if (readiness < 52) {
            alerts.add(new BriefingAlert("MED", "军队战备不足", "战备水平 " + readiness + "/100，建议举行联合军演。", "military", "去整军"));
        }
        if (conflicts > 0) {
            alerts.add(new BriefingAlert("MED", "全球战火未熄", "当前存在 " + conflicts + " 场活跃战争，可大国斡旋。", "summit", "去斡旋"));
        }
        Planet planet = world.getPlanet();
        if (planet != null && planet.getTemperature() >= 17.0) {
            alerts.add(new BriefingAlert("MED", "星球升温警戒", "全球均温已升至 " + round2(planet.getTemperature()) + "℃。", "summit", "气候峰会"));
        }
        if (activeProjects < 2 && macroHud.treasury() >= 80) {
            alerts.add(new BriefingAlert("INFO", "专项工程位空闲", "国库充裕且在建工程未满（" + activeProjects + "/2）。", "budget", "去立项"));
        }
        if (sezCount < maxSez) {
            alerts.add(new BriefingAlert("INFO", "经济特区指标剩余", "已设特区 " + sezCount + "/" + maxSez + "，可点击地图行省设立。", "policies", "去查看"));
        }
        if (alerts.isEmpty()) {
            alerts.add(new BriefingAlert("INFO", "国家运行稳健", "各项核心国策与宏观指标处于健康区间。", "briefing", "保持"));
        }

        // 六大内阁执行卡片
        String macroExtra = "";
        try {
            if (cyber() != null) {
                var cs = cyber().getState(sessionId);
                if (cs != null && cs.ok()) {
                    macroExtra = " · " + (cs.cbdcEnabled() ? "CBDC已启" : "未启CBDC") + " · 算力T" + cs.computeTier();
                }
            }
        } catch (Exception ignored) {}
        String councilExtra = "";
        try {
            if (council() != null) {
                var sc = council().getState(sessionId);
                if (sc != null && sc.ok()) {
                    councilExtra = " · 宪章 " + sc.activeCharters().size() + " · 制裁 " + sc.activeSanctions().size();
                }
            }
        } catch (Exception ignored) {}
        String spaceExtra = "";
        try {
            if (space() != null) {
                var sp = space().getState(sessionId);
                if (sp != null && sp.ok()) {
                    spaceExtra = " · 航天 " + sp.completedCount() + "/6";
                }
            }
        } catch (Exception ignored) {}
        List<CabinetCard> cards = List.of(
                new CabinetCard("macro", "财政与数字金融", "国库 " + Math.round(macroHud.treasury()) + " · 评级 " + macroHud.creditRating(),
                        "GDP 指数 " + macroHud.gdpIndex() + " · 通胀 " + macroHud.inflation() + "%" + macroExtra, "macro"),
                new CabinetCard("military", "国防与军工", mil != null && mil.ok() ? mil.doctrineLabel() : "本土防御",
                        "战备 " + readiness + "/100 · 核弹头 " + warheads + " · 出口创汇 " + (mil != null ? Math.round(mil.armsExportRevenue()) : 0), "military"),
                new CabinetCard("summit", "峰会与安理会", conflicts > 0 ? "全球冲突 " + conflicts + " 场" : "世界格局暂稳",
                        "威望 " + civ.getPrestige() + " · 信誉 " + civ.getCredibility() + councilExtra, "summit"),
                new CabinetCard("budget", "预算与航天", "在建重点工程 " + activeProjects + "/2",
                        "经济特区 " + sezCount + "/" + maxSez + spaceExtra, "budget"),
                new CabinetCard("media", "舆论与软实力", med != null && med.ok() ? med.stanceLabel() : "公共广电",
                        "合法性 " + legitimacy + "/100 · 民怨 " + civ.getUnrest(), "media"),
                new CabinetCard("market", "市场与条约", embargoes > 0 ? "生效禁运 " + embargoes + " 项" : "大宗市场流通",
                        "点击管理关税禁运与双边条约", "market")
        );

        SotuBonusSummary bonus = st.activeFocus != null && st.activeFocus.yearsLeft > 0
                ? bonusForFocus(st.activeFocus.code) : SotuBonusSummary.ZERO;

        return new BriefingState(true, year, pid, civ.getName(), regimeLabel, blocName,
                scores, cd, st.activeFocus, bonus, alerts, cards, new ArrayList<>(st.history));
    }

    private static SotuBonusSummary bonusForFocus(String focus) {
        return switch (normalizeFocus(focus)) {
            case FOCUS_MILITARY -> new SotuBonusSummary(0, 0.6, 0, 2.2, 0);
            case FOCUS_TECH -> new SotuBonusSummary(0, 0, 2.2, 0, 0.6);
            case FOCUS_GREEN -> new SotuBonusSummary(0.8, 0, 1.0, 0, 1.0);
            case FOCUS_DIPLOMACY -> new SotuBonusSummary(0, 0, 0.6, 0, 1.8);
            default -> new SotuBonusSummary(1.2, 1.6, 0, 0, 0);
        };
    }

    public static String normalizeFocus(String raw) {
        String s = raw == null ? "" : raw.trim().toUpperCase();
        return switch (s) {
            case FOCUS_MILITARY, "MILITARY" -> FOCUS_MILITARY;
            case FOCUS_TECH, "TECH" -> FOCUS_TECH;
            case FOCUS_GREEN, "GREEN" -> FOCUS_GREEN;
            case FOCUS_DIPLOMACY, "DIPLOMACY" -> FOCUS_DIPLOMACY;
            default -> FOCUS_ECONOMIC;
        };
    }

    public static String focusLabel(String focus) {
        return switch (normalizeFocus(focus)) {
            case FOCUS_MILITARY -> "强军威慑纲领";
            case FOCUS_TECH -> "科教兴国纲领";
            case FOCUS_GREEN -> "绿色和谐纲领";
            case FOCUS_DIPLOMACY -> "大国外交纲领";
            default -> "经济振兴纲领";
        };
    }

    private long resolvePlayerCivId(String sessionId) {
        if (playerService != null) return playerService.resolveCivId(sessionId);
        List<Civilization> alive = world.aliveCivilizations();
        return alive.isEmpty() ? 1L : alive.get(0).getId();
    }

    private void emitEvent(int year, EventType type, int rarity, String msg) {
        worldMapper.insertEvent(new GameEvent(year, type, msg, rarity));
    }

    private static double clamp(double v, double min, double max) { return Math.max(min, Math.min(max, v)); }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
