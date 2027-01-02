package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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
 * 主权央行与宏观金融系统（国库储备、主权财富基金、基准利率、通胀、汇率、信用评级、对外放贷）
 * 以及历史里程碑 / 玩家自定义国家战略目标追踪系统。
 * 严格保持零循环依赖：仅依赖 WorldStateLock / World / WorldMapper / PlayerService。
 */
@Service
public class MacroEconomyService implements GameplayTickHook {

    public static final String POLICY_TIGHT = "TIGHT";
    public static final String POLICY_BALANCED = "BALANCED";
    public static final String POLICY_QE = "QE";
    public static final int MAX_CUSTOM_GOALS = 6;
    private static final int RARITY_MACRO = 58;

    private record MilestoneDef(String id, String title, String condition, String reward) {}

    private static final List<MilestoneDef> MILESTONES = List.of(
            new MilestoneDef("MS_TERR_3", "立足一方", "控制至少 3 个行省", "国库+80 威望+10"),
            new MilestoneDef("MS_TERR_6", "大国气象", "控制至少 6 个行省", "国库+150 文化+15"),
            new MilestoneDef("MS_TECH_100", "启蒙之光", "科技等级达到 100", "科学+20 国库+100"),
            new MilestoneDef("MS_TECH_500", "工业巨擘", "科技等级达到 500", "工业+25 国库+200"),
            new MilestoneDef("MS_ALLY_1", "合纵连横", "拥有至少 1 个盟友", "文化+12 信誉+5"),
            new MilestoneDef("MS_SWF_200", "厚积薄发", "主权财富基金达 200", "国库+120 威望+15"),
            new MilestoneDef("MS_CREDIT_AAA", "金字招牌", "主权信用评级达到 AAA", "威望+20 信誉+6"),
            new MilestoneDef("MS_GDP_1000", "富甲天下", "GDP 指数达到 1000", "工业+20 农业+20")
    );

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CustomGoal(String id, String title, String metric, int targetValue,
            int createdYear, boolean completed) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class SovereignLoan {
        public String id = "";
        public long lenderCivId = 0L;
        public long borrowerCivId = 0L;
        public double principal = 0.0;
        public double annualInterest = 0.08;
        public int yearsLeft = 6;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class CivMacroState {
        public double treasury = 120.0;
        public double swfBalance = 0.0;
        public double interestRate = 4.0;
        public double inflation = 2.2;
        public double exchangeRate = 100.0;
        public String monetaryPolicy = POLICY_BALANCED;
        public int qeYearsLeft = 0;
        public List<String> unlockedMilestones = new ArrayList<>();
        public List<CustomGoal> customGoals = new ArrayList<>();
    }

    public record MilestoneView(String id, String title, String condition, String reward, boolean unlocked) {}
    public record LoanView(String id, long lenderCivId, String lenderName, long borrowerCivId,
            String borrowerName, double principal, double annualInterest, int yearsLeft, boolean isPlayerLender) {}

    public record MacroState(boolean ok, long civId, String civName, double treasury, double swfBalance,
            double interestRate, double inflation, double exchangeRate, String monetaryPolicy,
            String creditRating, int creditScore, double gdpIndex, int qeYearsLeft,
            List<LoanView> loans, List<MilestoneView> milestones, List<CustomGoal> customGoals,
            List<GovernanceService.ForeignCivBrief> otherCivs) {}

    public record EconomyHudSummary(double treasury, String creditRating, double inflation, double gdpIndex) {
        public static final EconomyHudSummary DEFAULT = new EconomyHudSummary(120.0, "BBB", 2.2, 0.0);
    }

    public record ActionResult(boolean ok, String message, MacroState state) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MacroSnapshot(Map<Long, CivMacroState> civs, List<SovereignLoan> loans) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;
    private final Map<Long, CivMacroState> statesByCiv = new LinkedHashMap<>();
    private final List<SovereignLoan> loans = new ArrayList<>();

    @Autowired
    public MacroEconomyService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            @Autowired(required = false) PlayerService playerService) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.playerService = playerService;
    }

    @Override
    public String stateKey() { return "macro_economy"; }

    @Override
    public void onTick(int year) {
        stateLock.withWriteLock(() -> {
            List<Civilization> alive = world.aliveCivilizations();
            for (Civilization civ : alive) {
                long cid = civ.getId();
                boolean isPlayer = isPlayerCiv(cid);
                if (!statesByCiv.containsKey(cid) && !isPlayer) continue;
                CivMacroState ms = statesByCiv.computeIfAbsent(cid, k -> new CivMacroState());

                double gdp = computeGdp(civ, ms);
                // 年度财政税收 + 主权财富基金复利（一半再投资，一半入国库）
                ms.treasury = clamp(ms.treasury + gdp * 0.035, 0.0, 999999.0);
                if (ms.swfBalance > 0.0) {
                    double yield = ms.swfBalance * 0.06;
                    ms.swfBalance = clamp(ms.swfBalance + yield * 0.5, 0.0, 999999.0);
                    ms.treasury = clamp(ms.treasury + yield * 0.5, 0.0, 999999.0);
                }

                // 货币政策与利率传导
                switch (ms.monetaryPolicy) {
                    case POLICY_TIGHT -> {
                        ms.inflation -= 0.8;
                        ms.exchangeRate += 1.5;
                    }
                    case POLICY_QE -> {
                        ms.inflation += 1.6;
                        ms.exchangeRate -= 2.2;
                        ms.treasury = clamp(ms.treasury + 25.0, 0.0, 999999.0);
                    }
                    default -> {
                        ms.inflation += (2.5 - ms.inflation) * 0.15;
                        double anchor = clamp(90.0 + civ.getCredibility() * 0.25, 80.0, 125.0);
                        ms.exchangeRate += (anchor - ms.exchangeRate) * 0.1;
                    }
                }
                if (ms.interestRate >= 7.0) {
                    ms.inflation -= 0.5;
                    ms.exchangeRate += 1.0;
                } else if (ms.interestRate <= 2.5) {
                    ms.inflation += 0.5;
                    ms.exchangeRate -= 0.7;
                }
                if (ms.qeYearsLeft > 0) {
                    ms.qeYearsLeft--;
                    if (ms.qeYearsLeft == 0 && POLICY_QE.equals(ms.monetaryPolicy)) {
                        ms.monetaryPolicy = POLICY_BALANCED;
                        if (isPlayer) {
                            emitEvent(year, EventType.PLAYER_COMMAND, RARITY_MACRO,
                                    civ.getName() + " 量化宽松印钞周期结束，货币政策自动回归「均衡稳健」。");
                        }
                    }
                }
                ms.inflation = round2(clamp(ms.inflation, -2.0, 45.0));
                ms.exchangeRate = round2(clamp(ms.exchangeRate, 40.0, 200.0));

                if (year > 0 && year % 5 == 0 && ms.inflation >= 12.0) {
                    civ.addUnrest(2);
                    if (isPlayer) {
                        emitEvent(year, EventType.PLAYER_COMMAND, RARITY_MACRO + 4,
                                civ.getName() + " 通胀高企（" + String.format("%.1f%%", ms.inflation) + "），民生承压致民怨 +2！建议加息或稳汇率。");
                    }
                }
                if (isPlayer) {
                    checkMilestonesAndGoalsLocked(civ, ms, gdp, year);
                }
            }

            // 结算主权贷款利息与到期本金
            List<SovereignLoan> settled = new ArrayList<>();
            for (SovereignLoan loan : loans) {
                Civilization lender = world.findCivilization(loan.lenderCivId);
                Civilization borrower = world.findCivilization(loan.borrowerCivId);
                if (lender == null || lender.getPopulation() <= 0 || borrower == null || borrower.getPopulation() <= 0) {
                    settled.add(loan);
                    continue;
                }
                CivMacroState ls = statesByCiv.computeIfAbsent(lender.getId(), k -> new CivMacroState());
                double interest = loan.principal * loan.annualInterest;
                ls.treasury = clamp(ls.treasury + interest, 0.0, 999999.0);
                loan.yearsLeft--;
                if (loan.yearsLeft <= 0) {
                    ls.treasury = clamp(ls.treasury + loan.principal, 0.0, 999999.0);
                    settled.add(loan);
                    if (isPlayerCiv(lender.getId())) {
                        emitEvent(year, EventType.PLAYER_COMMAND, RARITY_MACRO,
                                borrower.getName() + " 已全额偿还主权贷款本息（本金 " + Math.round(loan.principal) + "）。");
                    }
                }
            }
            loans.removeAll(settled);
        });
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            statesByCiv.clear();
            loans.clear();
        });
    }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> {
            Map<Long, CivMacroState> copy = new LinkedHashMap<>();
            statesByCiv.forEach((cid, ms) -> {
                CivMacroState c = new CivMacroState();
                c.treasury = ms.treasury;
                c.swfBalance = ms.swfBalance;
                c.interestRate = ms.interestRate;
                c.inflation = ms.inflation;
                c.exchangeRate = ms.exchangeRate;
                c.monetaryPolicy = ms.monetaryPolicy;
                c.qeYearsLeft = ms.qeYearsLeft;
                c.unlockedMilestones = new ArrayList<>(ms.unlockedMilestones == null ? List.of() : ms.unlockedMilestones);
                c.customGoals = new ArrayList<>(ms.customGoals == null ? List.of() : ms.customGoals);
                copy.put(cid, c);
            });
            List<SovereignLoan> loanCopy = new ArrayList<>();
            for (SovereignLoan l : loans) {
                SovereignLoan lc = new SovereignLoan();
                lc.id = l.id;
                lc.lenderCivId = l.lenderCivId;
                lc.borrowerCivId = l.borrowerCivId;
                lc.principal = l.principal;
                lc.annualInterest = l.annualInterest;
                lc.yearsLeft = l.yearsLeft;
                loanCopy.add(lc);
            }
            return new MacroSnapshot(copy, loanCopy);
        });
    }

    @Override
    public void importState(JsonNode node, ObjectMapper om) {
        MacroSnapshot snap;
        try { snap = om.treeToValue(node, MacroSnapshot.class); }
        catch (Exception e) { throw new IllegalStateException("恢复宏观金融存档失败", e); }
        if (snap == null) return;
        stateLock.withWriteLock(() -> {
            statesByCiv.clear();
            loans.clear();
            if (snap.civs() != null) {
                snap.civs().forEach((cid, ms) -> {
                    if (cid == null || ms == null) return;
                    if (ms.unlockedMilestones == null) ms.unlockedMilestones = new ArrayList<>();
                    if (ms.customGoals == null) ms.customGoals = new ArrayList<>();
                    if (ms.monetaryPolicy == null || ms.monetaryPolicy.isBlank()) ms.monetaryPolicy = POLICY_BALANCED;
                    statesByCiv.put(cid, ms);
                });
            }
            if (snap.loans() != null) {
                for (SovereignLoan l : snap.loans()) {
                    if (l != null && l.principal > 0 && l.yearsLeft > 0) loans.add(l);
                }
            }
        });
    }

    // ==================== 对外接口 ====================

    public MacroState getState(String sessionId) {
        return stateLock.withReadLock(() -> buildStateLocked(resolvePlayerCivId(sessionId)));
    }

    /** 供顶栏经济明细浮窗读取主权宏观指标（无贷款/里程碑列表开销）。 */
    public EconomyHudSummary getHudSummary(long civId) {
        return stateLock.withReadLock(() -> {
            Civilization civ = world.findCivilization(civId);
            if (civ == null || civ.getPopulation() <= 0) return EconomyHudSummary.DEFAULT;
            CivMacroState ms = statesByCiv.getOrDefault(civId, new CivMacroState());
            double gdp = computeGdp(civ, ms);
            int score = creditScoreOf(civ, ms);
            return new EconomyHudSummary(round2(ms.treasury), ratingLabel(score), round2(ms.inflation), round2(gdp));
        });
    }

    public String getCreditRating(long civId) {
        return stateLock.withReadLock(() -> {
            Civilization civ = world.findCivilization(civId);
            if (civ == null) return "BBB";
            CivMacroState ms = statesByCiv.getOrDefault(civId, new CivMacroState());
            return ratingLabel(creditScoreOf(civ, ms));
        });
    }

    public double getTreasury(long civId) {
        return stateLock.withReadLock(() -> statesByCiv.getOrDefault(civId, new CivMacroState()).treasury);
    }

    public boolean adjustTreasury(long civId, double delta) {
        return stateLock.withWriteLock(() -> {
            CivMacroState ms = statesByCiv.computeIfAbsent(civId, k -> new CivMacroState());
            if (delta < 0 && ms.treasury < -delta) return false;
            ms.treasury = round2(clamp(ms.treasury + delta, 0.0, 999999.0));
            return true;
        });
    }

    public ActionResult setInterestRate(String sessionId, double rawRate) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivMacroState ms = statesByCiv.computeIfAbsent(pid, k -> new CivMacroState());
            double rate = Math.round(clamp(rawRate, 1.0, 15.0) * 2.0) / 2.0;
            ms.interestRate = rate;
            String msg = "央行基准利率已调整为 " + String.format("%.1f%%", rate)
                    + (rate >= 7.0 ? "（紧缩抗通胀，汇率走强）" : (rate <= 2.5 ? "（宽松刺激，略推升通胀）" : "（中性稳健）"));
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 46, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult setMonetaryPolicy(String sessionId, String rawPolicy) {
        String pol = rawPolicy == null ? "" : rawPolicy.trim().toUpperCase();
        if (!POLICY_TIGHT.equals(pol) && !POLICY_BALANCED.equals(pol) && !POLICY_QE.equals(pol)) {
            return new ActionResult(false, "未知货币政策：" + rawPolicy, null);
        }
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivMacroState ms = statesByCiv.computeIfAbsent(pid, k -> new CivMacroState());
            String prev = ms.monetaryPolicy;
            ms.monetaryPolicy = pol;
            String msg;
            if (POLICY_QE.equals(pol) && !POLICY_QE.equals(prev)) {
                ms.qeYearsLeft = 4;
                ms.treasury = clamp(ms.treasury + 80.0, 0.0, 999999.0);
                ms.inflation = round2(clamp(ms.inflation + 3.5, -2.0, 45.0));
                msg = "已启动量化宽松印钞（4年）：国库立增 +80，通胀 +3.5%！";
            } else if (POLICY_TIGHT.equals(pol)) {
                ms.qeYearsLeft = 0;
                msg = "已切换为「紧缩稳健」货币政策：抑制通胀、提振本币汇率。";
            } else {
                ms.qeYearsLeft = 0;
                msg = "已切换为「均衡稳健」货币政策。";
            }
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_MACRO, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult investSwf(String sessionId, double rawAmount) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivMacroState ms = statesByCiv.computeIfAbsent(pid, k -> new CivMacroState());
            double amt = Math.max(20.0, Math.round(rawAmount));
            if (ms.treasury < amt) {
                return new ActionResult(false, "国库储备不足（当前 " + Math.round(ms.treasury) + "，需要 " + Math.round(amt) + "）", buildStateLocked(pid));
            }
            ms.treasury -= amt;
            ms.swfBalance += amt;
            return new ActionResult(true, "已向主权财富基金注资 " + Math.round(amt) + "（年化 6% 复利收益）。", buildStateLocked(pid));
        });
    }

    public ActionResult redeemSwf(String sessionId, double rawAmount) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            CivMacroState ms = statesByCiv.computeIfAbsent(pid, k -> new CivMacroState());
            double amt = Math.min(ms.swfBalance, Math.max(20.0, Math.round(rawAmount)));
            if (amt <= 0.0) {
                return new ActionResult(false, "主权财富基金余额为 0，无法赎回", buildStateLocked(pid));
            }
            ms.swfBalance -= amt;
            ms.treasury += amt;
            return new ActionResult(true, "已从主权财富基金赎回 " + Math.round(amt) + " 至国库。", buildStateLocked(pid));
        });
    }

    public ActionResult stabilizeCurrency(String sessionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivMacroState ms = statesByCiv.computeIfAbsent(pid, k -> new CivMacroState());
            if (ms.treasury < 60.0) {
                return new ActionResult(false, "干预外汇市场稳汇率需要 60 国库储备", buildStateLocked(pid));
            }
            ms.treasury -= 60.0;
            ms.exchangeRate = round2(clamp(ms.exchangeRate + 10.0, 40.0, 200.0));
            ms.inflation = round2(clamp(ms.inflation - 2.5, -2.0, 45.0));
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 50,
                    civ.getName() + " 抛售储备入市稳汇率（汇率 +10，通胀 -2.5%）。");
            return new ActionResult(true, "已成功干预汇市：汇率指数 +10，通胀 -2.5%（耗费 60 国库）", buildStateLocked(pid));
        });
    }

    public ActionResult convertTreasuryToPoints(String sessionId, String rawPointType) {
        String pt = rawPointType == null ? "" : rawPointType.trim().toLowerCase();
        if (!Civilization.isPointType(pt)) {
            return new ActionResult(false, "无效的资源点类型：" + rawPointType, null);
        }
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivMacroState ms = statesByCiv.computeIfAbsent(pid, k -> new CivMacroState());
            if (ms.treasury < 80.0) {
                return new ActionResult(false, "财政拨款采购需要 80 国库储备", buildStateLocked(pid));
            }
            ms.treasury -= 80.0;
            civ.addPoints(pt, 15);
            return new ActionResult(true, "财政拨款 80 国库 → " + Civilization.pointLabel(pt) + "点 +15！", buildStateLocked(pid));
        });
    }

    public ActionResult issueSovereignLoan(String sessionId, long targetCivId, double rawPrincipal) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization lender = world.findCivilization(pid);
            Civilization borrower = world.findCivilization(targetCivId);
            if (lender == null || lender.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (borrower == null || borrower.getPopulation() <= 0 || targetCivId == pid) {
                return new ActionResult(false, "请选择有效的外国借款方", buildStateLocked(pid));
            }
            CivMacroState ls = statesByCiv.computeIfAbsent(pid, k -> new CivMacroState());
            double principal = clamp(Math.round(rawPrincipal), 40.0, 300.0);
            if (ls.treasury < principal) {
                return new ActionResult(false, "国库储备不足以放贷（需要 " + Math.round(principal) + "）", buildStateLocked(pid));
            }
            ls.treasury -= principal;
            SovereignLoan loan = new SovereignLoan();
            loan.id = "LN-" + UUID.randomUUID().toString().substring(0, 6);
            loan.lenderCivId = pid;
            loan.borrowerCivId = targetCivId;
            loan.principal = principal;
            loan.annualInterest = 0.08;
            loan.yearsLeft = 6;
            loans.add(loan);
            borrower.addPoints(Civilization.POINT_PRODUCTION, 10);
            lender.adjustRelation(targetCivId, 12);
            borrower.adjustRelation(pid, 12);
            lender.adjustCredibility(3);
            String msg = "已向 " + borrower.getName() + " 发放主权贷款 " + Math.round(principal) + "（6年期，年息 8%，关系 +12，信誉 +3）。";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_MACRO, lender.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult addCustomGoal(String sessionId, String rawTitle, String rawMetric, int rawTarget) {
        String metric = rawMetric == null ? "TERRITORY" : rawMetric.trim().toUpperCase();
        if (!List.of("TERRITORY", "TECH", "POPULATION", "TREASURY", "PRESTIGE", "ALLY").contains(metric)) {
            return new ActionResult(false, "未知目标指标：" + rawMetric, null);
        }
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            CivMacroState ms = statesByCiv.computeIfAbsent(pid, k -> new CivMacroState());
            if (ms.customGoals.size() >= MAX_CUSTOM_GOALS) {
                return new ActionResult(false, "自定义战略目标已达上限（" + MAX_CUSTOM_GOALS + " 项）", buildStateLocked(pid));
            }
            String title = (rawTitle == null || rawTitle.isBlank())
                    ? metric + " 达成 " + Math.max(1, rawTarget) : rawTitle.trim();
            if (title.length() > 30) title = title.substring(0, 30);
            int targetVal = Math.max(1, rawTarget);
            CustomGoal g = new CustomGoal("GL-" + UUID.randomUUID().toString().substring(0, 6),
                    title, metric, targetVal, world.getYear(), false);
            ms.customGoals.add(g);
            return new ActionResult(true, "已确立国家战略目标：「" + title + "」（达成奖 文化+15 威望+15）", buildStateLocked(pid));
        });
    }

    public ActionResult deleteCustomGoal(String sessionId, String goalId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            CivMacroState ms = statesByCiv.computeIfAbsent(pid, k -> new CivMacroState());
            boolean removed = ms.customGoals.removeIf(g -> g.id().equals(goalId));
            return removed ? new ActionResult(true, "已移除战略目标", buildStateLocked(pid))
                    : new ActionResult(false, "未找到该战略目标", buildStateLocked(pid));
        });
    }

    // ==================== 内部计算 ====================

    private void checkMilestonesAndGoalsLocked(Civilization civ, CivMacroState ms, double gdp, int year) {
        checkMs(civ, ms, "MS_TERR_3", civ.getTerritory().size() >= 3, year, () -> { ms.treasury += 80; civ.addPrestige(10); });
        checkMs(civ, ms, "MS_TERR_6", civ.getTerritory().size() >= 6, year, () -> { ms.treasury += 150; civ.addPoints(Civilization.POINT_CULTURE, 15); });
        checkMs(civ, ms, "MS_TECH_100", civ.getTechLevel() >= 100, year, () -> { civ.addPoints(Civilization.POINT_SCIENCE, 20); ms.treasury += 100; });
        checkMs(civ, ms, "MS_TECH_500", civ.getTechLevel() >= 500, year, () -> { civ.addPoints(Civilization.POINT_PRODUCTION, 25); ms.treasury += 200; });
        checkMs(civ, ms, "MS_ALLY_1", !civ.getAllies().isEmpty(), year, () -> { civ.addPoints(Civilization.POINT_CULTURE, 12); civ.adjustCredibility(5); });
        checkMs(civ, ms, "MS_SWF_200", ms.swfBalance >= 200.0, year, () -> { ms.treasury += 120; civ.addPrestige(15); });
        checkMs(civ, ms, "MS_CREDIT_AAA", creditScoreOf(civ, ms) >= 88, year, () -> { civ.addPrestige(20); civ.adjustCredibility(6); });
        checkMs(civ, ms, "MS_GDP_1000", gdp >= 1000.0, year, () -> { civ.addPoints(Civilization.POINT_PRODUCTION, 20); civ.addPoints(Civilization.POINT_FOOD, 20); });

        for (int i = 0; i < ms.customGoals.size(); i++) {
            CustomGoal g = ms.customGoals.get(i);
            if (g.completed()) continue;
            long val = switch (g.metric()) {
                case "TERRITORY" -> civ.getTerritory().size();
                case "TECH" -> civ.getTechLevel();
                case "POPULATION" -> civ.getPopulation();
                case "TREASURY" -> Math.round(ms.treasury);
                case "PRESTIGE" -> civ.getPrestige();
                case "ALLY" -> civ.getAllies().size();
                default -> 0L;
            };
            if (val >= g.targetValue()) {
                ms.customGoals.set(i, new CustomGoal(g.id(), g.title(), g.metric(), g.targetValue(), g.createdYear(), true));
                civ.addPoints(Civilization.POINT_CULTURE, 15);
                civ.addPrestige(15);
                emitEvent(year, EventType.PLAYER_COMMAND, RARITY_MACRO + 4,
                        "【战略目标达成】" + civ.getName() + " 完成既定目标「" + g.title() + "」（奖 文化+15 威望+15）！");
            }
        }
    }

    private void checkMs(Civilization civ, CivMacroState ms, String id, boolean hit, int year, Runnable reward) {
        if (!hit || ms.unlockedMilestones.contains(id)) return;
        ms.unlockedMilestones.add(id);
        reward.run();
        MilestoneDef def = MILESTONES.stream().filter(m -> m.id().equals(id)).findFirst().orElse(null);
        if (def != null) {
            emitEvent(year, EventType.PLAYER_COMMAND, RARITY_MACRO + 5,
                    "【历史里程碑】" + civ.getName() + " 解锁「" + def.title() + "」（" + def.reward() + "）！");
        }
    }

    private MacroState buildStateLocked(long pid) {
        Civilization civ = world.findCivilization(pid);
        if (civ == null || civ.getPopulation() <= 0) {
            return new MacroState(false, -1L, "", 0, 0, 4.0, 2.2, 100.0, POLICY_BALANCED,
                    "BBB", 60, 0, 0, List.of(), List.of(), List.of(), List.of());
        }
        CivMacroState ms = statesByCiv.getOrDefault(pid, new CivMacroState());
        double gdp = computeGdp(civ, ms);
        int score = creditScoreOf(civ, ms);
        List<LoanView> loanViews = new ArrayList<>();
        for (SovereignLoan l : loans) {
            if (l.lenderCivId != pid && l.borrowerCivId != pid) continue;
            Civilization ln = world.findCivilization(l.lenderCivId);
            Civilization br = world.findCivilization(l.borrowerCivId);
            loanViews.add(new LoanView(l.id, l.lenderCivId, ln != null ? ln.getName() : ("文明-" + l.lenderCivId),
                    l.borrowerCivId, br != null ? br.getName() : ("文明-" + l.borrowerCivId),
                    round2(l.principal), l.annualInterest, l.yearsLeft, l.lenderCivId == pid));
        }
        List<MilestoneView> msViews = MILESTONES.stream()
                .map(d -> new MilestoneView(d.id(), d.title(), d.condition(), d.reward(),
                        ms.unlockedMilestones.contains(d.id())))
                .toList();
        List<GovernanceService.ForeignCivBrief> others = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() == pid) continue;
            others.add(new GovernanceService.ForeignCivBrief(c.getId(), c.getName(),
                    civ.relationTo(c.getId()), civ.isAlliedWith(c.getId()), c.getTerritory().size()));
        }
        return new MacroState(true, pid, civ.getName(), round2(ms.treasury), round2(ms.swfBalance),
                ms.interestRate, ms.inflation, ms.exchangeRate, ms.monetaryPolicy,
                ratingLabel(score), score, round2(gdp), ms.qeYearsLeft,
                loanViews, msViews, List.copyOf(ms.customGoals), others);
    }

    private static double computeGdp(Civilization civ, CivMacroState ms) {
        double base = civ.getPopulation() / 80.0 + civ.getTerritory().size() * 140.0 + civ.getTechLevel() * 1.6;
        double rateDrag = ms.interestRate >= 10.0 ? 0.90 : 1.0;
        double inflDrag = ms.inflation >= 12.0 ? 0.88 : 1.0;
        return base * rateDrag * inflDrag;
    }

    private static int creditScoreOf(Civilization civ, CivMacroState ms) {
        double score = 50.0 + (civ.getCredibility() - 50) * 0.55
                + Math.min(20.0, ms.swfBalance / 15.0)
                + Math.min(15.0, ms.treasury / 40.0)
                - Math.max(0.0, ms.inflation - 4.0) * 2.5
                - civ.getUnrest() * 0.35;
        return (int) Math.round(clamp(score, 0.0, 100.0));
    }

    private static String ratingLabel(int score) {
        if (score >= 88) return "AAA";
        if (score >= 76) return "AA";
        if (score >= 64) return "A";
        if (score >= 52) return "BBB";
        if (score >= 38) return "BB";
        if (score >= 25) return "B";
        return "C";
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
