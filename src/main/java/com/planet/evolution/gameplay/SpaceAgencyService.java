package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.Comparator;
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
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.GameEvent;

/**
 * 国家航天局与近地轨道基础设施竞赛系统：
 * 人造卫星、全球导航星座、低轨卫星互联网（年商业创汇）、近地空间站、
 * 月球科研基地、火星深空前哨、全球首创荣誉纪录与国际联合航天任务。
 */
@Service
public class SpaceAgencyService implements GameplayTickHook {

    public static final String MS_SATELLITE = "FIRST_SATELLITE";
    public static final String MS_GNSS = "GNSS_CONSTELLATION";
    public static final String MS_LEO_NET = "LEO_INTERNET";
    public static final String MS_STATION = "ORBITAL_STATION";
    public static final String MS_LUNAR = "LUNAR_BASE";
    public static final String MS_MARS = "MARS_OUTPOST";

    private static final int LAUNCH_COOLDOWN = 2;
    private static final int JOINT_COOLDOWN = 4;

    private record MilestoneSpec(String code, String title, String prereq, int cost,
            int immFood, int immProd, int immSci, int immMil, int immCul, int immPrestige,
            double annFood, double annProd, double annSci, double annMil, double annCul,
            String rewardHint) {}

    private static final List<MilestoneSpec> SPECS = List.of(
            new MilestoneSpec(MS_SATELLITE, "人造地球卫星", null, 45,
                    0, 0, 10, 0, 0, 10, 0, 0, 0.6, 0, 0, "科学+0.6/年 · 首创威望+15"),
            new MilestoneSpec(MS_GNSS, "全球导航星座", MS_SATELLITE, 65,
                    0, 12, 0, 10, 0, 10, 0, 0.8, 0, 0.8, 0, "工业+0.8/年 · 军事+0.8/年"),
            new MilestoneSpec(MS_LEO_NET, "低轨卫星互联网", MS_SATELLITE, 75,
                    0, 0, 14, 0, 10, 10, 0, 0, 1.0, 0, 0.8, "科+1.0 文+0.8 国库+5/年"),
            new MilestoneSpec(MS_STATION, "国家近地空间站", MS_SATELLITE, 95,
                    0, 0, 18, 0, 0, 15, 0, 0, 1.4, 0, 0.8, "科学+1.4/年 · 文化+0.8/年"),
            new MilestoneSpec(MS_LUNAR, "月球科研基地", MS_STATION, 130,
                    0, 0, 25, 0, 0, 25, 0, 1.2, 1.6, 0, 0, "工业+1.2/年 · 科学+1.6/年"),
            new MilestoneSpec(MS_MARS, "火星深空前哨", MS_LUNAR, 180,
                    0, 0, 40, 0, 20, 40, 1.0, 1.2, 2.2, 0, 1.5, "粮+1 产+1.2 科+2.2 文+1.5")
    );

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class CivSpaceState {
        public List<String> completed = new ArrayList<>();
        public int lastLaunchYear = -999;
        public int lastJointYear = -999;
        public int jointMissionsCount = 0;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FirstRecord(String code, String title, long civId, String civName, int year) {}

    public record MilestoneItemView(String code, String title, String prereqCode, int cost,
            String rewardHint, boolean completed, boolean unlocked, String firstBy) {}

    public record SpaceRankEntry(long civId, String civName, int completedCount, int spaceScore, boolean isPlayer) {}

    public record SpaceBonusSummary(double foodPerYear, double prodPerYear, double sciPerYear,
            double milPerYear, double culPerYear) {
        public static final SpaceBonusSummary ZERO = new SpaceBonusSummary(0, 0, 0, 0, 0);
    }

    public record SpaceState(boolean ok, long civId, String civName, double treasury,
            int completedCount, int launchCooldownLeft, int jointCooldownLeft,
            SpaceBonusSummary annualBonus, List<MilestoneItemView> catalog,
            List<FirstRecord> globalFirsts, List<SpaceRankEntry> leaderboard,
            List<GovernanceService.ForeignCivBrief> otherCivs) {}

    public record ActionResult(boolean ok, String message, SpaceState state) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SpaceSnapshot(Map<Long, CivSpaceState> civs, Map<String, FirstRecord> globalFirsts) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;

    private final Map<Long, CivSpaceState> statesByCiv = new LinkedHashMap<>();
    private final Map<String, FirstRecord> globalFirsts = new LinkedHashMap<>();

    @Autowired(required = false) private ObjectProvider<MacroEconomyService> macroProvider;
    private volatile MacroEconomyService directMacro;

    @Autowired
    public SpaceAgencyService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            @Autowired(required = false) PlayerService playerService) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.playerService = playerService;
    }

    public void setMacroEconomyService(MacroEconomyService svc) { this.directMacro = svc; }

    private MacroEconomyService macro() {
        return directMacro != null ? directMacro : (macroProvider != null ? macroProvider.getIfAvailable() : null);
    }

    // ==================== 演化与存档钩子 ====================

    @Override
    public String stateKey() {
        return "space_agency";
    }

    @Override
    public void onTick(int year) {
        stateLock.withWriteLock(() -> {
            MacroEconomyService m = macro();
            long pid = resolvePlayerCivId(null);
            for (Civilization civ : world.aliveCivilizations()) {
                long cid = civ.getId();
                CivSpaceState st = statesByCiv.get(cid);
                if (st != null && st.completed.contains(MS_LEO_NET) && m != null) {
                    m.adjustTreasury(cid, 5.0);
                }
                if (year > 0 && year % 5 == 0 && cid != pid && civ.getTechLevel() >= 1200) {
                    CivSpaceState ai = statesByCiv.computeIfAbsent(cid, k -> new CivSpaceState());
                    for (MilestoneSpec spec : SPECS) {
                        if (ai.completed.contains(spec.code())) continue;
                        if (spec.prereq() != null && !ai.completed.contains(spec.prereq())) continue;
                        if (m != null && m.getTreasury(cid) < spec.cost() + 50.0) break;
                        if (m != null) m.adjustTreasury(cid, -spec.cost());
                        completeMilestoneLocked(civ, ai, spec, year, false);
                        break;
                    }
                }
            }
        });
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            statesByCiv.clear();
            globalFirsts.clear();
        });
    }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> new SpaceSnapshot(
                new LinkedHashMap<>(statesByCiv),
                new LinkedHashMap<>(globalFirsts)));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper mapper) {
        if (node == null || node.isNull()) return;
        try {
            SpaceSnapshot snap = mapper.treeToValue(node, SpaceSnapshot.class);
            stateLock.withWriteLock(() -> {
                statesByCiv.clear();
                globalFirsts.clear();
                if (snap.civs() != null) statesByCiv.putAll(snap.civs());
                if (snap.globalFirsts() != null) globalFirsts.putAll(snap.globalFirsts());
            });
        } catch (Exception ignored) {
            // 存档兼容
        }
    }

    // ==================== 核心操作 ====================

    public SpaceState getState(String sessionId) {
        return stateLock.withReadLock(() -> buildStateLocked(resolvePlayerCivId(sessionId)));
    }

    public SpaceBonusSummary estimateAnnualBonus(long civId) {
        return stateLock.withReadLock(() -> {
            CivSpaceState st = statesByCiv.get(civId);
            if (st == null || st.completed.isEmpty()) return SpaceBonusSummary.ZERO;
            return computeBonusLocked(st);
        });
    }

    public ActionResult launchMilestone(String sessionId, String rawCode) {
        MilestoneSpec spec = findSpec(rawCode);
        if (spec == null) return new ActionResult(false, "未知的航天工程代码：" + rawCode, null);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivSpaceState st = statesByCiv.computeIfAbsent(pid, k -> new CivSpaceState());
            if (st.completed.contains(spec.code())) {
                return new ActionResult(false, "「" + spec.title() + "」已完成入轨部署", buildStateLocked(pid));
            }
            if (spec.prereq() != null && !st.completed.contains(spec.prereq())) {
                MilestoneSpec pre = findSpec(spec.prereq());
                return new ActionResult(false, "需先完成前置工程：「" + (pre != null ? pre.title() : spec.prereq()) + "」", buildStateLocked(pid));
            }
            int year = world.getYear();
            int cd = Math.max(0, LAUNCH_COOLDOWN - (year - st.lastLaunchYear));
            if (cd > 0) {
                return new ActionResult(false, "发射窗口整备冷却中，还需 " + cd + " 年", buildStateLocked(pid));
            }
            MacroEconomyService m = macro();
            if (m != null && m.getTreasury(pid) < spec.cost()) {
                return new ActionResult(false, "启动「" + spec.title() + "」需要 " + spec.cost() + " 国库储备", buildStateLocked(pid));
            }
            if (m != null) m.adjustTreasury(pid, -spec.cost());
            boolean isFirst = completeMilestoneLocked(civ, st, spec, year, true);
            st.lastLaunchYear = year;
            String msg = "成功发射并建成「" + spec.title() + "」（-" + spec.cost() + "金）"
                    + (isFirst ? "，斩获全球首创纪录（威望 +15）！" : "！");
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult launchJointMission(String sessionId, Long targetCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (targetCivId == null || targetCivId == pid) {
                return new ActionResult(false, "请选择有效的联合航天合作伙伴", buildStateLocked(pid));
            }
            Civilization partner = world.findCivilization(targetCivId);
            if (partner == null || partner.getPopulation() <= 0) {
                return new ActionResult(false, "合作文明不存在或已灭亡", buildStateLocked(pid));
            }
            CivSpaceState st = statesByCiv.computeIfAbsent(pid, k -> new CivSpaceState());
            int year = world.getYear();
            int cd = Math.max(0, JOINT_COOLDOWN - (year - st.lastJointYear));
            if (cd > 0) {
                return new ActionResult(false, "联合航天任务冷却中，还需 " + cd + " 年", buildStateLocked(pid));
            }
            MacroEconomyService m = macro();
            if (m != null && m.getTreasury(pid) < 35.0) {
                return new ActionResult(false, "联合航天任务需要 35 国库储备", buildStateLocked(pid));
            }
            if (m != null) m.adjustTreasury(pid, -35.0);
            st.lastJointYear = year;
            st.jointMissionsCount++;
            civ.adjustRelation(targetCivId, 16);
            partner.adjustRelation(pid, 16);
            civ.addPoints(Civilization.POINT_SCIENCE, 12);
            partner.addPoints(Civilization.POINT_SCIENCE, 12);
            civ.setPrestige(civ.getPrestige() + 8);
            partner.setPrestige(partner.getPrestige() + 8);
            civ.setCredibility(civ.getCredibility() + 8);
            String msg = "与「" + partner.getName() + "」成功执行国际联合航天任务（-35金）：双方科学 +12、威望 +8、关系 +16。";
            emitEvent(year, EventType.PLAYER_COMMAND, 64, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    // ==================== 内部工具 ====================

    private boolean completeMilestoneLocked(Civilization civ, CivSpaceState st, MilestoneSpec spec, int year, boolean notify) {
        st.completed.add(spec.code());
        if (spec.immFood() > 0) civ.addPoints(Civilization.POINT_FOOD, spec.immFood());
        if (spec.immProd() > 0) civ.addPoints(Civilization.POINT_PRODUCTION, spec.immProd());
        if (spec.immSci() > 0) civ.addPoints(Civilization.POINT_SCIENCE, spec.immSci());
        if (spec.immMil() > 0) civ.addPoints(Civilization.POINT_MILITARY, spec.immMil());
        if (spec.immCul() > 0) civ.addPoints(Civilization.POINT_CULTURE, spec.immCul());
        civ.setPrestige(civ.getPrestige() + spec.immPrestige());

        boolean isFirst = !globalFirsts.containsKey(spec.code());
        if (isFirst) {
            globalFirsts.put(spec.code(), new FirstRecord(spec.code(), spec.title(), civ.getId(), civ.getName(), year));
            civ.setPrestige(civ.getPrestige() + 15);
            emitEvent(year, EventType.PLAYER_COMMAND, 72, "【全球首创】" + civ.getName() + " 率先建成「" + spec.title() + "」！");
        } else if (notify) {
            emitEvent(year, EventType.PLAYER_COMMAND, 58, civ.getName() + " 建成「" + spec.title() + "」。");
        }
        return isFirst;
    }

    private SpaceBonusSummary computeBonusLocked(CivSpaceState st) {
        double food = 0, prod = 0, sci = 0, mil = 0, cul = 0;
        for (MilestoneSpec spec : SPECS) {
            if (!st.completed.contains(spec.code())) continue;
            food += spec.annFood();
            prod += spec.annProd();
            sci += spec.annSci();
            mil += spec.annMil();
            cul += spec.annCul();
        }
        return new SpaceBonusSummary(round2(food), round2(prod), round2(sci), round2(mil), round2(cul));
    }

    private SpaceState buildStateLocked(long pid) {
        Civilization civ = world.findCivilization(pid);
        if (civ == null || civ.getPopulation() <= 0) {
            return new SpaceState(false, -1L, "", 0, 0, 0, 0, SpaceBonusSummary.ZERO,
                    List.of(), List.of(), List.of(), List.of());
        }
        CivSpaceState st = statesByCiv.getOrDefault(pid, new CivSpaceState());
        MacroEconomyService m = macro();
        double treasury = m != null ? m.getTreasury(pid) : 120.0;
        int year = world.getYear();
        int launchCd = Math.max(0, LAUNCH_COOLDOWN - (year - st.lastLaunchYear));
        int jointCd = Math.max(0, JOINT_COOLDOWN - (year - st.lastJointYear));

        List<MilestoneItemView> catalog = new ArrayList<>();
        for (MilestoneSpec spec : SPECS) {
            boolean done = st.completed.contains(spec.code());
            boolean unlocked = spec.prereq() == null || st.completed.contains(spec.prereq());
            FirstRecord fr = globalFirsts.get(spec.code());
            catalog.add(new MilestoneItemView(spec.code(), spec.title(), spec.prereq(), spec.cost(),
                    spec.rewardHint(), done, unlocked, fr != null ? fr.civName() : ""));
        }

        List<SpaceRankEntry> board = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            CivSpaceState cs = statesByCiv.get(c.getId());
            int count = cs != null ? cs.completed.size() : 0;
            int jointBonus = cs != null ? cs.jointMissionsCount * 5 : 0;
            int firstCount = 0;
            for (FirstRecord fr : globalFirsts.values()) {
                if (fr.civId() == c.getId()) firstCount++;
            }
            int score = count * 20 + firstCount * 10 + jointBonus + (int) Math.min(20, c.getTechLevel() / 300.0);
            board.add(new SpaceRankEntry(c.getId(), c.getName(), count, score, c.getId() == pid));
        }
        board.sort(Comparator.comparingInt(SpaceRankEntry::spaceScore).reversed()
                .thenComparingLong(SpaceRankEntry::civId));

        List<GovernanceService.ForeignCivBrief> others = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() == pid) continue;
            others.add(new GovernanceService.ForeignCivBrief(c.getId(), c.getName(),
                    civ.relationTo(c.getId()), civ.isAlliedWith(c.getId()), c.getTerritory().size()));
        }

        return new SpaceState(true, pid, civ.getName(), round2(treasury), st.completed.size(),
                launchCd, jointCd, computeBonusLocked(st), catalog,
                new ArrayList<>(globalFirsts.values()), board, others);
    }

    private static MilestoneSpec findSpec(String raw) {
        String code = raw == null ? "" : raw.trim().toUpperCase();
        for (MilestoneSpec s : SPECS) {
            if (s.code().equals(code)) return s;
        }
        return null;
    }

    private long resolvePlayerCivId(String sessionId) {
        if (playerService != null) return playerService.resolveCivId(sessionId);
        List<Civilization> alive = world.aliveCivilizations();
        return alive.isEmpty() ? 1L : alive.get(0).getId();
    }

    private void emitEvent(int year, EventType type, int rarity, String msg) {
        worldMapper.insertEvent(new GameEvent(year, type, msg, rarity));
    }

    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
