package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * 国家年度预算分配（国防/科教/民生/基建/外交五部委 100% 归一化）、
 * 国家重大专项与无限自定义五年计划（带年度进度推进与国库加速），
 * 以及战略核威慑力量（弹头建造、威慑核试、核裁军与核姿态）。
 * 严格保持零 Spring 循环依赖。
 */
@Service
public class StrategicProgramService implements GameplayTickHook {

    public static final int MAX_ACTIVE_PROJECTS = 2;
    public static final int MAX_WARHEADS = 50;
    public static final double CUSTOM_PLAN_COST = 60.0;
    public static final double RUSH_PROJECT_COST = 45.0;
    public static final double WARHEAD_GOLD_COST = 80.0;
    public static final int WARHEAD_MIL_COST = 15;
    public static final int NUCLEAR_TEST_COOLDOWN = 5;

    public static final String POSTURE_NO_NUKES = "NO_NUKES";
    public static final String POSTURE_NO_FIRST_USE = "NO_FIRST_USE";
    public static final String POSTURE_FLEXIBLE = "FLEXIBLE_RESPONSE";
    public static final String POSTURE_HAIR_TRIGGER = "HAIR_TRIGGER";

    public record ProgramDef(String code, String title, String focus, int durationYears,
            int goldCost, String rewardSummary) {}

    public static final List<ProgramDef> CATALOG = List.of(
            new ProgramDef("HIGH_SPEED_RAIL", "全国高速铁路网", "PRODUCTION", 6, 70, "永久工业+2.0/年 · 农业+1.2/年"),
            new ProgramDef("SEMICONDUCTOR_SELF_RELIANCE", "芯片自主可控专项", "SCIENCE", 7, 85, "永久科学+2.5/年 · 科技+100"),
            new ProgramDef("GREEN_ENERGY_GRID", "清洁能源特高压网", "PRODUCTION", 6, 75, "全球减碳-35ppm · 永久工业+1.8/年 · 文化+1.0/年"),
            new ProgramDef("SPACE_PROGRAM", "载人航天与登月工程", "SCIENCE", 8, 95, "永久科学+2.5/年 · 威望+25 · 信誉+10"),
            new ProgramDef("MISSILE_SHIELD", "国家战略反导防御网", "MILITARY", 7, 85, "永久军事+2.2/年 · 威望+15"),
            new ProgramDef("AI_SUPERCOMPUTING", "国家智算与量子中心", "SCIENCE", 8, 100, "永久科学+3.5/年 · 工业+1.5/年 · 科技+120")
    );

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BudgetSplit(int defense, int research, int welfare, int industry, int diplomacy) {
        public static final BudgetSplit DEFAULT = new BudgetSplit(20, 20, 20, 20, 20);
    }

    public record ProgramBonusSummary(double foodPerYear, double prodPerYear, double sciPerYear,
            double milPerYear, double culPerYear) {
        public static final ProgramBonusSummary ZERO = new ProgramBonusSummary(0, 0, 0, 0, 0);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class ActiveProject {
        public String id = "";
        public String code = "CUSTOM";
        public String title = "";
        public String focus = "PRODUCTION";
        public int progress = 0;
        public int durationYears = 5;
        public int startedYear = 0;
        public boolean custom = false;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CompletedProject(String code, String title, String focus,
            int completedYear, String rewardSummary) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class CivProgramState {
        public BudgetSplit budget = BudgetSplit.DEFAULT;
        public List<ActiveProject> activeProjects = new ArrayList<>();
        public List<CompletedProject> completedProjects = new ArrayList<>();
        public int warheads = 0;
        public String nuclearPosture = POSTURE_NO_FIRST_USE;
        public int lastTestYear = -999;
        // 用于按年累加小数点产出
        public double fracFood = 0.0;
        public double fracProd = 0.0;
        public double fracSci = 0.0;
        public double fracMil = 0.0;
        public double fracCul = 0.0;
    }

    public record CatalogItemView(String code, String title, String focus, int durationYears,
            int goldCost, String rewardSummary, boolean active, boolean completed) {}

    public record ProgramState(boolean ok, long civId, String civName, double treasury,
            BudgetSplit budget, ProgramBonusSummary annualBonus,
            List<ActiveProject> activeProjects, List<CompletedProject> completedProjects,
            List<CatalogItemView> catalog, int warheads, String nuclearPosture,
            String postureLabel, int nuclearTestCooldownLeft, boolean canBuildWarhead) {}

    public record ActionResult(boolean ok, String message, ProgramState state) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProgramSnapshot(Map<Long, CivProgramState> civs) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;
    private final Map<Long, CivProgramState> statesByCiv = new LinkedHashMap<>();

    private volatile ObjectProvider<MacroEconomyService> macroProvider;
    private volatile MacroEconomyService directMacro;
    private volatile ObjectProvider<GlobalMarketService> marketProvider;
    private volatile GlobalMarketService directMarket;

    @Autowired
    public StrategicProgramService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            @Autowired(required = false) PlayerService playerService) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.playerService = playerService;
    }

    @Autowired(required = false)
    public void setMacroProvider(ObjectProvider<MacroEconomyService> provider) {
        this.macroProvider = provider;
    }

    public void setMacroEconomyService(MacroEconomyService svc) {
        this.directMacro = svc;
    }

    @Autowired(required = false)
    public void setMarketProvider(ObjectProvider<GlobalMarketService> provider) {
        this.marketProvider = provider;
    }

    public void setGlobalMarketService(GlobalMarketService svc) {
        this.directMarket = svc;
    }

    private MacroEconomyService resolvedMacro() {
        if (directMacro != null) return directMacro;
        return macroProvider != null ? macroProvider.getIfAvailable() : null;
    }

    // ==================== 演化与存档钩子 ====================

    @Override
    public String stateKey() {
        return "strategic_programs";
    }

    @Override
    public void onTick(int year) {
        stateLock.withWriteLock(() -> {
            for (Civilization civ : world.aliveCivilizations()) {
                long cid = civ.getId();
                boolean isPlayer = isPlayerCiv(cid);
                if (!statesByCiv.containsKey(cid) && !isPlayer) continue;
                CivProgramState st = statesByCiv.computeIfAbsent(cid, k -> new CivProgramState());

                // 1) 应用年度预算与重大专项永久加成（含小数累积）
                ProgramBonusSummary bonus = computeBonusLocked(st);
                st.fracFood += bonus.foodPerYear();
                st.fracProd += bonus.prodPerYear();
                st.fracSci += bonus.sciPerYear();
                st.fracMil += bonus.milPerYear();
                st.fracCul += bonus.culPerYear();
                st.fracFood = flushPoint(civ, Civilization.POINT_FOOD, st.fracFood);
                st.fracProd = flushPoint(civ, Civilization.POINT_PRODUCTION, st.fracProd);
                st.fracSci = flushPoint(civ, Civilization.POINT_SCIENCE, st.fracSci);
                st.fracMil = flushPoint(civ, Civilization.POINT_MILITARY, st.fracMil);
                st.fracCul = flushPoint(civ, Civilization.POINT_CULTURE, st.fracCul);

                if (st.budget.welfare() >= 35 && year > 0 && year % 3 == 0) {
                    civ.setUnrest(civ.getUnrest() - 1);
                }
                if (POSTURE_HAIR_TRIGGER.equals(st.nuclearPosture) && year > 0 && year % 5 == 0) {
                    civ.setCredibility(civ.getCredibility() - 2);
                }

                // 2) 推进在建重大专项与五年计划
                if (!st.activeProjects.isEmpty()) {
                    double speedMult = clamp(1.0 + (st.budget.research() + st.budget.industry() - 40) * 0.008, 0.75, 1.45);
                    List<ActiveProject> done = new ArrayList<>();
                    for (ActiveProject ap : st.activeProjects) {
                        int inc = Math.max(10, (int) Math.round((100.0 / Math.max(1, ap.durationYears)) * speedMult));
                        ap.progress = Math.min(100, ap.progress + inc);
                        if (ap.progress >= 100) done.add(ap);
                    }
                    for (ActiveProject ap : done) {
                        completeProjectLocked(civ, st, ap, year);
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
        return stateLock.withReadLock(() -> new ProgramSnapshot(new LinkedHashMap<>(statesByCiv)));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper mapper) {
        if (node == null || node.isNull()) return;
        try {
            ProgramSnapshot snap = mapper.treeToValue(node, ProgramSnapshot.class);
            stateLock.withWriteLock(() -> {
                statesByCiv.clear();
                if (snap.civs() != null) {
                    statesByCiv.putAll(snap.civs());
                }
            });
        } catch (Exception ignored) {
            // 存档兼容：解析失败保留默认值
        }
    }

    // ==================== 查询接口 ====================

    public ProgramState getState(String sessionId) {
        return stateLock.withReadLock(() -> buildStateLocked(resolvePlayerCivId(sessionId)));
    }

    public ProgramBonusSummary estimateAnnualBonus(long civId) {
        return stateLock.withReadLock(() -> {
            CivProgramState st = statesByCiv.get(civId);
            if (st == null) return ProgramBonusSummary.ZERO;
            return computeBonusLocked(st);
        });
    }

    // ==================== A. 财政预算分配 ====================

    public ActionResult applyPreset(String sessionId, String rawPreset) {
        String preset = rawPreset == null ? "" : rawPreset.trim().toUpperCase();
        BudgetSplit split = switch (preset) {
            case "WAR_ECONOMY" -> new BudgetSplit(45, 15, 10, 20, 10);
            case "TECH_NATION" -> new BudgetSplit(10, 45, 15, 20, 10);
            case "WELFARE_STATE" -> new BudgetSplit(10, 15, 45, 15, 15);
            case "INFRA_GIANT" -> new BudgetSplit(10, 15, 15, 45, 15);
            default -> BudgetSplit.DEFAULT;
        };
        String label = switch (preset) {
            case "WAR_ECONOMY" -> "战时军工";
            case "TECH_NATION" -> "科教兴国";
            case "WELFARE_STATE" -> "福利社会";
            case "INFRA_GIANT" -> "基建狂魔";
            default -> "均衡发展";
        };
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivProgramState st = statesByCiv.computeIfAbsent(pid, k -> new CivProgramState());
            st.budget = split;
            String msg = "已切换国家年度预算方案为「" + label + "」（国防" + split.defense() + "% / 科教"
                    + split.research() + "% / 民生" + split.welfare() + "% / 基建" + split.industry()
                    + "% / 外交" + split.diplomacy() + "%）";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 52, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult setBudget(String sessionId, int defense, int research, int welfare,
            int industry, int diplomacy) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivProgramState st = statesByCiv.computeIfAbsent(pid, k -> new CivProgramState());
            st.budget = normalizeBudget(defense, research, welfare, industry, diplomacy);
            BudgetSplit b = st.budget;
            String msg = "已调整国家预算：国防" + b.defense() + "% / 科教" + b.research()
                    + "% / 民生" + b.welfare() + "% / 基建" + b.industry() + "% / 外交" + b.diplomacy() + "%";
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public static BudgetSplit normalizeBudget(int defense, int research, int welfare,
            int industry, int diplomacy) {
        double[] raw = {
                clamp(defense, 5, 65),
                clamp(research, 5, 65),
                clamp(welfare, 5, 65),
                clamp(industry, 5, 65),
                clamp(diplomacy, 5, 65)
        };
        double sum = 0.0;
        for (double v : raw) sum += v;
        int[] out = new int[5];
        int total = 0;
        int maxIdx = 0;
        for (int i = 0; i < 5; i++) {
            out[i] = (int) Math.round(raw[i] * 100.0 / sum);
            total += out[i];
            if (out[i] > out[maxIdx]) maxIdx = i;
        }
        out[maxIdx] += (100 - total);
        return new BudgetSplit(out[0], out[1], out[2], out[3], out[4]);
    }

    // ==================== B. 重大专项与五年计划 ====================

    public ActionResult launchProgram(String sessionId, String rawCode) {
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase();
        ProgramDef def = CATALOG.stream().filter(d -> d.code().equals(code)).findFirst().orElse(null);
        if (def == null) return new ActionResult(false, "未知的重大专项代码：" + rawCode, null);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivProgramState st = statesByCiv.computeIfAbsent(pid, k -> new CivProgramState());
            if (st.activeProjects.size() >= MAX_ACTIVE_PROJECTS) {
                return new ActionResult(false, "同时最多推进 " + MAX_ACTIVE_PROJECTS + " 项重大专项/五年计划，请先完工或加速现有项目",
                        buildStateLocked(pid));
            }
            if (st.activeProjects.stream().anyMatch(p -> def.code().equals(p.code))) {
                return new ActionResult(false, "「" + def.title() + "」已在建设中", buildStateLocked(pid));
            }
            if (st.completedProjects.stream().anyMatch(p -> def.code().equals(p.code()))) {
                return new ActionResult(false, "「" + def.title() + "」已竣工投产", buildStateLocked(pid));
            }
            MacroEconomyService macro = resolvedMacro();
            if (macro != null) {
                if (macro.getTreasury(pid) < def.goldCost()) {
                    return new ActionResult(false,
                            "国库不足：启动「" + def.title() + "」需要 " + def.goldCost() + "（当前 " + Math.round(macro.getTreasury(pid)) + "）",
                            buildStateLocked(pid));
                }
                macro.adjustTreasury(pid, -def.goldCost());
            }
            ActiveProject ap = new ActiveProject();
            ap.id = "PRG-" + UUID.randomUUID().toString().substring(0, 6);
            ap.code = def.code();
            ap.title = def.title();
            ap.focus = def.focus();
            ap.durationYears = def.durationYears();
            ap.startedYear = world.getYear();
            ap.custom = false;
            st.activeProjects.add(ap);
            String msg = "已正式启动重大专项「" + def.title() + "」（预计 " + def.durationYears() + " 年，耗资 " + def.goldCost() + " 国库）";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 58, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult launchCustomPlan(String sessionId, String rawTitle, String rawFocus, int durationYears) {
        String title = rawTitle == null ? "" : rawTitle.trim();
        if (title.isEmpty()) return new ActionResult(false, "请填写五年计划名称", null);
        if (title.length() > 24) title = title.substring(0, 24);
        String focus = normalizeFocus(rawFocus);
        int years = Math.max(3, Math.min(10, durationYears <= 0 ? 5 : durationYears));
        final String fTitle = title;
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivProgramState st = statesByCiv.computeIfAbsent(pid, k -> new CivProgramState());
            if (st.activeProjects.size() >= MAX_ACTIVE_PROJECTS) {
                return new ActionResult(false, "同时最多推进 " + MAX_ACTIVE_PROJECTS + " 项重大专项/五年计划",
                        buildStateLocked(pid));
            }
            MacroEconomyService macro = resolvedMacro();
            if (macro != null) {
                if (macro.getTreasury(pid) < CUSTOM_PLAN_COST) {
                    return new ActionResult(false,
                            "国库不足：启动自定义五年计划需要 " + Math.round(CUSTOM_PLAN_COST) + "（当前 " + Math.round(macro.getTreasury(pid)) + "）",
                            buildStateLocked(pid));
                }
                macro.adjustTreasury(pid, -CUSTOM_PLAN_COST);
            }
            ActiveProject ap = new ActiveProject();
            ap.id = "PLN-" + UUID.randomUUID().toString().substring(0, 6);
            ap.code = "CUSTOM";
            ap.title = fTitle;
            ap.focus = focus;
            ap.durationYears = years;
            ap.startedYear = world.getYear();
            ap.custom = true;
            st.activeProjects.add(ap);
            String msg = "已颁布自定义 " + years + " 年规划「" + fTitle + "」（主攻 " + focusLabel(focus) + "）";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 58, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult rushProject(String sessionId, String projectId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivProgramState st = statesByCiv.computeIfAbsent(pid, k -> new CivProgramState());
            ActiveProject ap = st.activeProjects.stream().filter(p -> p.id.equals(projectId)).findFirst().orElse(null);
            if (ap == null) return new ActionResult(false, "未找到对应的在建项目", buildStateLocked(pid));
            MacroEconomyService macro = resolvedMacro();
            if (macro != null) {
                if (macro.getTreasury(pid) < RUSH_PROJECT_COST) {
                    return new ActionResult(false,
                            "国库加速需要 " + Math.round(RUSH_PROJECT_COST) + "（当前 " + Math.round(macro.getTreasury(pid)) + "）",
                            buildStateLocked(pid));
                }
                macro.adjustTreasury(pid, -RUSH_PROJECT_COST);
            }
            ap.progress = Math.min(100, ap.progress + 35);
            String msg;
            if (ap.progress >= 100) {
                completeProjectLocked(civ, st, ap, world.getYear());
                msg = "「" + ap.title + "」加速竣工投产！永久收益已生效。";
            } else {
                msg = "已向「" + ap.title + "」追加拨款，进度提升至 " + ap.progress + "%（耗资 45 国库）。";
            }
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    private void completeProjectLocked(Civilization civ, CivProgramState st, ActiveProject ap, int year) {
        st.activeProjects.remove(ap);
        String reward;
        switch (ap.code) {
            case "HIGH_SPEED_RAIL" -> reward = "永久工业+2.0/年 · 农业+1.2/年";
            case "SEMICONDUCTOR_SELF_RELIANCE" -> {
                civ.setTechLevel(civ.getTechLevel() + 100);
                reward = "永久科学+2.5/年 · 科技+100";
            }
            case "GREEN_ENERGY_GRID" -> {
                Planet p = world.getPlanet();
                if (p != null) p.setCarbonLevel(Math.max(200.0, p.getCarbonLevel() - 35.0));
                reward = "全球减碳-35ppm · 永久工业+1.8/年 · 文化+1.0/年";
            }
            case "SPACE_PROGRAM" -> {
                civ.setPrestige(civ.getPrestige() + 25);
                civ.setCredibility(civ.getCredibility() + 10);
                reward = "永久科学+2.5/年 · 威望+25 · 信誉+10";
            }
            case "MISSILE_SHIELD" -> {
                civ.setPrestige(civ.getPrestige() + 15);
                reward = "永久军事+2.2/年 · 威望+15";
            }
            case "AI_SUPERCOMPUTING" -> {
                civ.setTechLevel(civ.getTechLevel() + 120);
                reward = "永久科学+3.5/年 · 工业+1.5/年 · 科技+120";
            }
            default -> {
                civ.setPrestige(civ.getPrestige() + 8);
                reward = "永久" + focusLabel(ap.focus) + "+1.5/年 · 威望+8";
            }
        }
        st.completedProjects.add(new CompletedProject(ap.code, ap.title, ap.focus, year, reward));
        emitEvent(year, EventType.TECH_BREAKTHROUGH, 68,
                "【重大专项竣工】" + civ.getName() + " 完成「" + ap.title + "」（" + reward + "）！");
    }

    // ==================== C. 战略核威慑 ====================

    public ActionResult setNuclearPosture(String sessionId, String rawPosture) {
        String p = rawPosture == null ? "" : rawPosture.trim().toUpperCase();
        if (!List.of(POSTURE_NO_NUKES, POSTURE_NO_FIRST_USE, POSTURE_FLEXIBLE, POSTURE_HAIR_TRIGGER).contains(p)) {
            return new ActionResult(false, "未知核姿态：" + rawPosture, null);
        }
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            CivProgramState st = statesByCiv.computeIfAbsent(pid, k -> new CivProgramState());
            if (POSTURE_NO_NUKES.equals(p) && st.warheads > 0) {
                return new ActionResult(false, "当前仍持有 " + st.warheads + " 枚核弹头，请先裁减清空后方可宣布无核",
                        buildStateLocked(pid));
            }
            if (POSTURE_HAIR_TRIGGER.equals(p) && st.warheads <= 0) {
                return new ActionResult(false, "至少持有 1 枚战略核弹头方可进入「最高战备」姿态", buildStateLocked(pid));
            }
            st.nuclearPosture = p;
            return new ActionResult(true, "已切换战略核姿态为「" + postureLabel(p) + "」", buildStateLocked(pid));
        });
    }

    public ActionResult buildWarhead(String sessionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivProgramState st = statesByCiv.computeIfAbsent(pid, k -> new CivProgramState());
            if (civ.getTechLevel() < 300 && civ.getEraIndex() < 3) {
                return new ActionResult(false, "研发核弹头需要科技等级 ≥ 300 或进入近现代", buildStateLocked(pid));
            }
            if (st.warheads >= MAX_WARHEADS) {
                return new ActionResult(false, "核武库已达安全上限（" + MAX_WARHEADS + " 枚）", buildStateLocked(pid));
            }
            if (civ.getPoints(Civilization.POINT_MILITARY) < WARHEAD_MIL_COST) {
                return new ActionResult(false, "军事点数不足（需要 " + WARHEAD_MIL_COST + "）", buildStateLocked(pid));
            }
            MacroEconomyService macro = resolvedMacro();
            if (macro != null) {
                if (macro.getTreasury(pid) < WARHEAD_GOLD_COST) {
                    return new ActionResult(false, "建造战略核弹头需要 " + Math.round(WARHEAD_GOLD_COST) + " 国库储备",
                            buildStateLocked(pid));
                }
                macro.adjustTreasury(pid, -WARHEAD_GOLD_COST);
            }
            civ.addPoints(Civilization.POINT_MILITARY, -WARHEAD_MIL_COST);
            st.warheads++;
            if (POSTURE_NO_NUKES.equals(st.nuclearPosture)) st.nuclearPosture = POSTURE_NO_FIRST_USE;
            String msg = "已建成 1 枚战略核弹头（当前库存 " + st.warheads + " 枚，耗资 80 国库 / 15 军事点）。";
            emitEvent(world.getYear(), EventType.WAR, 65, civ.getName() + " 扩充核威慑力量：" + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult nuclearTest(String sessionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivProgramState st = statesByCiv.computeIfAbsent(pid, k -> new CivProgramState());
            if (st.warheads <= 0) {
                return new ActionResult(false, "尚未拥有核弹头，无法进行核试验威慑", buildStateLocked(pid));
            }
            int year = world.getYear();
            int cd = Math.max(0, NUCLEAR_TEST_COOLDOWN - (year - st.lastTestYear));
            if (cd > 0) {
                return new ActionResult(false, "核试验冷却中，还需 " + cd + " 年", buildStateLocked(pid));
            }
            st.lastTestYear = year;
            civ.setPrestige(civ.getPrestige() + 20);
            Planet p = world.getPlanet();
            if (p != null) p.setCarbonLevel(p.getCarbonLevel() + 12.0);
            for (Civilization other : world.aliveCivilizations()) {
                if (other.getId() == pid) continue;
                civ.adjustRelation(other.getId(), -8);
                other.adjustRelation(pid, -8);
            }
            String msg = "核试验成功震慑全球！威望 +20、全球碳排 +12ppm，所有他国关系 -8。";
            emitEvent(year, EventType.WAR, 72, "【核威慑试验】" + civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult dismantleWarhead(String sessionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivProgramState st = statesByCiv.computeIfAbsent(pid, k -> new CivProgramState());
            if (st.warheads <= 0) {
                return new ActionResult(false, "当前无核弹头可供裁减", buildStateLocked(pid));
            }
            st.warheads--;
            civ.setCredibility(civ.getCredibility() + 12);
            civ.addPoints(Civilization.POINT_CULTURE, 10);
            for (Civilization other : world.aliveCivilizations()) {
                if (other.getId() == pid) continue;
                civ.adjustRelation(other.getId(), 6);
                other.adjustRelation(pid, 6);
            }
            String msg = "已和平销毁 1 枚核弹头（余 " + st.warheads + " 枚）：信誉 +12、文化 +10，所有他国关系 +6！";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 60, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    // ==================== 内部工具 ====================

    private ProgramBonusSummary computeBonusLocked(CivProgramState st) {
        BudgetSplit b = st.budget == null ? BudgetSplit.DEFAULT : st.budget;
        double food = (b.welfare() - 20) * 0.08;
        double prod = (b.industry() - 20) * 0.08;
        double sci = (b.research() - 20) * 0.08;
        double mil = (b.defense() - 20) * 0.08;
        double cul = (b.diplomacy() - 20) * 0.08;

        for (CompletedProject cp : st.completedProjects) {
            switch (cp.code()) {
                case "HIGH_SPEED_RAIL" -> { prod += 2.0; food += 1.2; }
                case "SEMICONDUCTOR_SELF_RELIANCE" -> sci += 2.5;
                case "GREEN_ENERGY_GRID" -> { prod += 1.8; cul += 1.0; }
                case "SPACE_PROGRAM" -> sci += 2.5;
                case "MISSILE_SHIELD" -> mil += 2.2;
                case "AI_SUPERCOMPUTING" -> { sci += 3.5; prod += 1.5; }
                default -> {
                    switch (cp.focus()) {
                        case "FOOD" -> food += 1.5;
                        case "SCIENCE" -> sci += 1.5;
                        case "MILITARY" -> mil += 1.5;
                        case "CULTURE" -> cul += 1.5;
                        default -> prod += 1.5;
                    }
                }
            }
        }
        if (POSTURE_HAIR_TRIGGER.equals(st.nuclearPosture) && st.warheads > 0) {
            mil += 1.5;
        }
        return new ProgramBonusSummary(round2(food), round2(prod), round2(sci), round2(mil), round2(cul));
    }

    private ProgramState buildStateLocked(long pid) {
        Civilization civ = world.findCivilization(pid);
        if (civ == null || civ.getPopulation() <= 0) {
            return new ProgramState(false, -1L, "", 0, BudgetSplit.DEFAULT, ProgramBonusSummary.ZERO,
                    List.of(), List.of(), List.of(), 0, POSTURE_NO_FIRST_USE, postureLabel(POSTURE_NO_FIRST_USE), 0, false);
        }
        CivProgramState st = statesByCiv.getOrDefault(pid, new CivProgramState());
        MacroEconomyService macro = resolvedMacro();
        double treasury = macro != null ? macro.getTreasury(pid) : 120.0;
        List<CatalogItemView> catViews = new ArrayList<>();
        for (ProgramDef d : CATALOG) {
            boolean active = st.activeProjects.stream().anyMatch(p -> d.code().equals(p.code));
            boolean done = st.completedProjects.stream().anyMatch(p -> d.code().equals(p.code()));
            catViews.add(new CatalogItemView(d.code(), d.title(), d.focus(), d.durationYears(),
                    d.goldCost(), d.rewardSummary(), active, done));
        }
        int testCd = Math.max(0, NUCLEAR_TEST_COOLDOWN - (world.getYear() - st.lastTestYear));
        boolean canBuild = (civ.getTechLevel() >= 300 || civ.getEraIndex() >= 3)
                && civ.getPoints(Civilization.POINT_MILITARY) >= WARHEAD_MIL_COST
                && treasury >= WARHEAD_GOLD_COST
                && st.warheads < MAX_WARHEADS;
        return new ProgramState(true, pid, civ.getName(), round2(treasury),
                st.budget == null ? BudgetSplit.DEFAULT : st.budget,
                computeBonusLocked(st),
                new ArrayList<>(st.activeProjects),
                new ArrayList<>(st.completedProjects),
                catViews, st.warheads, st.nuclearPosture, postureLabel(st.nuclearPosture),
                testCd, canBuild);
    }

    private static double flushPoint(Civilization civ, String type, double acc) {
        if (Math.abs(acc) >= 1.0) {
            int delta = (int) acc;
            civ.addPoints(type, delta);
            return acc - delta;
        }
        return acc;
    }

    private static String normalizeFocus(String raw) {
        String f = raw == null ? "" : raw.trim().toUpperCase();
        return switch (f) {
            case "FOOD", "SCIENCE", "MILITARY", "CULTURE" -> f;
            default -> "PRODUCTION";
        };
    }

    private static String focusLabel(String focus) {
        return switch (normalizeFocus(focus)) {
            case "FOOD" -> "农业";
            case "SCIENCE" -> "科学";
            case "MILITARY" -> "军事";
            case "CULTURE" -> "文化";
            default -> "工业";
        };
    }

    public static String postureLabel(String p) {
        return switch (p == null ? "" : p.toUpperCase()) {
            case POSTURE_NO_NUKES -> "无核和平";
            case POSTURE_FLEXIBLE -> "灵活反应";
            case POSTURE_HAIR_TRIGGER -> "最高战备";
            default -> "不首先使用";
        };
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

    private void emitEvent(int year, EventType type, int rarity, String msg) {
        worldMapper.insertEvent(new GameEvent(year, type, msg, rarity));
    }

    private static double clamp(double v, double min, double max) { return Math.max(min, Math.min(max, v)); }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
