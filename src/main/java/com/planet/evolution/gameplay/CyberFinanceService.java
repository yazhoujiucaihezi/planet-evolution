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
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.GameEvent;

/**
 * 国家数字经济、央行数字货币（CBDC）、主权智算中心、本币互换通道、
 * 网络司令部与 SWIFT 金融战系统。
 */
@Service
public class CyberFinanceService implements GameplayTickHook {

    public static final String OP_SWIFT = "SWIFT_FREEZE";
    public static final String OP_ESPIONAGE = "CYBER_ESPIONAGE";
    public static final String OP_GRID = "GRID_DISRUPTION";

    private static final int OP_COOLDOWN = 3;
    private static final int SWAP_COOLDOWN = 3;
    private static final int FREEZE_DURATION = 6;
    private static final int MAX_COMPUTE_TIER = 3;
    private static final int MAX_SWAPS = 4;
    private static final int MAX_LOGS = 20;
    private static final int[] TIER_COSTS = { 0, 55, 90, 140 };

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class ActiveFreeze {
        public long targetCivId;
        public String targetName = "";
        public long issuerCivId;
        public int yearsLeft = FREEZE_DURATION;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CyberLog(int year, String category, String summary) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class CivCyberState {
        public boolean cbdcEnabled = false;
        public boolean cbdcPaidOnce = false;
        public int computeTier = 0;
        public int lastOpYear = -999;
        public int lastSwapYear = -999;
        public List<Long> swapPartnerIds = new ArrayList<>();
        public List<CyberLog> logs = new ArrayList<>();
    }

    public record CyberBonusSummary(double foodPerYear, double prodPerYear, double sciPerYear,
            double milPerYear, double culPerYear) {
        public static final CyberBonusSummary ZERO = new CyberBonusSummary(0, 0, 0, 0, 0);
    }

    public record CyberState(boolean ok, long civId, String civName, double treasury,
            boolean cbdcEnabled, int computeTier, String computeLabel, int nextComputeCost,
            int cyberDefense, int opCooldownLeft, int swapCooldownLeft,
            List<String> swapPartnerNames, List<ActiveFreeze> activeFreezes,
            CyberBonusSummary annualBonus, List<CyberLog> logs,
            List<GovernanceService.ForeignCivBrief> otherCivs) {}

    public record ActionResult(boolean ok, String message, CyberState state) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CyberSnapshot(Map<Long, CivCyberState> civs, List<ActiveFreeze> freezes) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;

    private final Map<Long, CivCyberState> statesByCiv = new LinkedHashMap<>();
    private final List<ActiveFreeze> activeFreezes = new ArrayList<>();

    @Autowired(required = false) private ObjectProvider<MacroEconomyService> macroProvider;
    private volatile MacroEconomyService directMacro;

    @Autowired
    public CyberFinanceService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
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
        return "cyber_finance";
    }

    @Override
    public void onTick(int year) {
        stateLock.withWriteLock(() -> {
            MacroEconomyService m = macro();
            for (Civilization civ : world.aliveCivilizations()) {
                long cid = civ.getId();
                CivCyberState st = statesByCiv.get(cid);
                if (st == null) continue;
                st.swapPartnerIds.removeIf(pid -> {
                    Civilization p = world.findCivilization(pid);
                    return p == null || p.getPopulation() <= 0;
                });
                if (st.cbdcEnabled && m != null) {
                    m.adjustTreasury(cid, 4.0);
                }
            }
            var fit = activeFreezes.iterator();
            while (fit.hasNext()) {
                ActiveFreeze f = fit.next();
                f.yearsLeft--;
                Civilization tgt = world.findCivilization(f.targetCivId);
                if (f.yearsLeft <= 0 || tgt == null || tgt.getPopulation() <= 0) {
                    fit.remove();
                    continue;
                }
                CivCyberState tState = statesByCiv.get(f.targetCivId);
                double penalty = (tState != null && tState.cbdcEnabled) ? 6.0 : 12.0;
                if (m != null && m.getTreasury(f.targetCivId) >= penalty) {
                    m.adjustTreasury(f.targetCivId, -penalty);
                }
            }
        });
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            statesByCiv.clear();
            activeFreezes.clear();
        });
    }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> new CyberSnapshot(
                new LinkedHashMap<>(statesByCiv),
                new ArrayList<>(activeFreezes)));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper mapper) {
        if (node == null || node.isNull()) return;
        try {
            CyberSnapshot snap = mapper.treeToValue(node, CyberSnapshot.class);
            stateLock.withWriteLock(() -> {
                statesByCiv.clear();
                activeFreezes.clear();
                if (snap.civs() != null) statesByCiv.putAll(snap.civs());
                if (snap.freezes() != null) activeFreezes.addAll(snap.freezes());
            });
        } catch (Exception ignored) {
            // 存档兼容
        }
    }

    // ==================== 核心操作 ====================

    public CyberState getState(String sessionId) {
        return stateLock.withReadLock(() -> buildStateLocked(resolvePlayerCivId(sessionId)));
    }

    public CyberBonusSummary estimateAnnualBonus(long civId) {
        return stateLock.withReadLock(() -> {
            CivCyberState st = statesByCiv.get(civId);
            if (st == null) return CyberBonusSummary.ZERO;
            return computeBonusLocked(st);
        });
    }

    public ActionResult toggleCbdc(String sessionId, boolean enabled) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivCyberState st = statesByCiv.computeIfAbsent(pid, k -> new CivCyberState());
            MacroEconomyService m = macro();
            if (enabled && !st.cbdcPaidOnce) {
                if (m != null && m.getTreasury(pid) < 50.0) {
                    return new ActionResult(false, "首次部署央行数字货币（CBDC）需要 50 国库储备", buildStateLocked(pid));
                }
                if (m != null) m.adjustTreasury(pid, -50.0);
                st.cbdcPaidOnce = true;
            }
            st.cbdcEnabled = enabled;
            String msg = enabled
                    ? "已正式启用央行数字货币（CBDC）：年国库 +4、工业 +0.8、科学 +0.6，SWIFT 冻结损耗减半。"
                    : "已暂停央行数字货币（CBDC）结算通道。";
            addLog(st, world.getYear(), "数字法币", msg);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 58, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult upgradeCompute(String sessionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivCyberState st = statesByCiv.computeIfAbsent(pid, k -> new CivCyberState());
            if (st.computeTier >= MAX_COMPUTE_TIER) {
                return new ActionResult(false, "国家主权智算中心已升至最高级（T3）", buildStateLocked(pid));
            }
            int nextTier = st.computeTier + 1;
            int cost = TIER_COSTS[nextTier];
            MacroEconomyService m = macro();
            if (m != null && m.getTreasury(pid) < cost) {
                return new ActionResult(false, "升级至 " + tierLabel(nextTier) + " 需要 " + cost + " 国库储备", buildStateLocked(pid));
            }
            if (m != null) m.adjustTreasury(pid, -cost);
            st.computeTier = nextTier;
            civ.addPoints(Civilization.POINT_SCIENCE, 12);
            civ.setPrestige(civ.getPrestige() + 8);
            String msg = "已建成「" + tierLabel(nextTier) + "」（-" + cost + "金）：科学 +12、威望 +8，网防与年算力产出大幅提升！";
            addLog(st, world.getYear(), "国家算力", msg);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 62, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult signCbdcSwap(String sessionId, Long targetCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (targetCivId == null || targetCivId == pid) {
                return new ActionResult(false, "请选择有效的本币互换对象国", buildStateLocked(pid));
            }
            Civilization tgt = world.findCivilization(targetCivId);
            if (tgt == null || tgt.getPopulation() <= 0) {
                return new ActionResult(false, "目标文明不存在或已灭亡", buildStateLocked(pid));
            }
            CivCyberState st = statesByCiv.computeIfAbsent(pid, k -> new CivCyberState());
            int year = world.getYear();
            int cd = Math.max(0, SWAP_COOLDOWN - (year - st.lastSwapYear));
            if (cd > 0) {
                return new ActionResult(false, "本币互换谈判冷却中，还需 " + cd + " 年", buildStateLocked(pid));
            }
            if (st.swapPartnerIds.contains(targetCivId)) {
                return new ActionResult(false, "已与「" + tgt.getName() + "」开通本币互换通道", buildStateLocked(pid));
            }
            if (st.swapPartnerIds.size() >= MAX_SWAPS) {
                return new ActionResult(false, "本币互换通道已达上限（" + MAX_SWAPS + " 国）", buildStateLocked(pid));
            }
            st.swapPartnerIds.add(targetCivId);
            st.lastSwapYear = year;
            MacroEconomyService m = macro();
            if (m != null) {
                m.adjustTreasury(pid, 15.0);
                m.adjustTreasury(targetCivId, 15.0);
            }
            civ.adjustRelation(targetCivId, 14);
            tgt.adjustRelation(pid, 14);
            String msg = "与「" + tgt.getName() + "」签署本币互换协议：双方国库 +15、关系 +14，年工业 +0.5、文化 +0.3。";
            addLog(st, year, "本币互换", msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult launchOp(String sessionId, String rawKind, Long targetCivId) {
        String kind = rawKind == null ? OP_SWIFT : rawKind.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (targetCivId == null || targetCivId == pid) {
                return new ActionResult(false, "请选择有效的金融/网电行动目标国", buildStateLocked(pid));
            }
            Civilization tgt = world.findCivilization(targetCivId);
            if (tgt == null || tgt.getPopulation() <= 0) {
                return new ActionResult(false, "目标文明不存在或已灭亡", buildStateLocked(pid));
            }
            CivCyberState st = statesByCiv.computeIfAbsent(pid, k -> new CivCyberState());
            int year = world.getYear();
            int cd = Math.max(0, OP_COOLDOWN - (year - st.lastOpYear));
            if (cd > 0) {
                return new ActionResult(false, "网电与金融行动冷却中，还需 " + cd + " 年", buildStateLocked(pid));
            }
            MacroEconomyService m = macro();
            int tgtDef = computeDefense(tgt, statesByCiv.get(targetCivId));

            if (OP_ESPIONAGE.equals(kind)) {
                if (m != null && m.getTreasury(pid) < 35.0) {
                    return new ActionResult(false, "网络情报窃密需要 35 国库储备", buildStateLocked(pid));
                }
                if (m != null) m.adjustTreasury(pid, -35.0);
                st.lastOpYear = year;
                civ.addPoints(Civilization.POINT_SCIENCE, 18);
                civ.setTechLevel(civ.getTechLevel() + 60);
                String det = "";
                if (tgtDef >= 70) {
                    civ.adjustRelation(targetCivId, -12);
                    tgt.adjustRelation(pid, -12);
                    det = "（遭对方高网防察觉，关系 -12）";
                }
                String msg = "对「" + tgt.getName() + "」执行网电科技窃密：科学 +18、科技等级 +60" + det;
                addLog(st, year, "网电窃密", msg);
                emitEvent(year, EventType.PLAYER_COMMAND, 56, civ.getName() + " " + msg);
                return new ActionResult(true, msg, buildStateLocked(pid));
            }

            if (OP_GRID.equals(kind)) {
                if (m != null && m.getTreasury(pid) < 50.0) {
                    return new ActionResult(false, "电网与设施网电瘫痪行动需要 50 国库储备", buildStateLocked(pid));
                }
                if (m != null) m.adjustTreasury(pid, -50.0);
                st.lastOpYear = year;
                int unrestGain = tgtDef >= 70 ? 4 : 8;
                tgt.setUnrest(tgt.getUnrest() + unrestGain);
                tgt.addPoints(Civilization.POINT_PRODUCTION, -15);
                civ.addPoints(Civilization.POINT_MILITARY, 10);
                civ.adjustRelation(targetCivId, -22);
                tgt.adjustRelation(pid, -22);
                String msg = "瘫痪「" + tgt.getName() + "」关键设施网：对方民怨 +" + unrestGain + "、工业 -15，己方军事 +10，关系 -22。";
                addLog(st, year, "设施瘫痪", msg);
                emitEvent(year, EventType.PLAYER_COMMAND, 64, civ.getName() + " " + msg);
                return new ActionResult(true, msg, buildStateLocked(pid));
            }

            // 默认：SWIFT 跨境结算冻结
            if (m != null && m.getTreasury(pid) < 40.0) {
                return new ActionResult(false, "发起 SWIFT 金融冻结需要 40 国库储备", buildStateLocked(pid));
            }
            if (m != null) m.adjustTreasury(pid, -40.0);
            st.lastOpYear = year;
            activeFreezes.removeIf(f -> f.targetCivId == targetCivId);
            ActiveFreeze af = new ActiveFreeze();
            af.targetCivId = targetCivId;
            af.targetName = tgt.getName();
            af.issuerCivId = pid;
            af.yearsLeft = FREEZE_DURATION;
            activeFreezes.add(af);
            civ.setPrestige(civ.getPrestige() + 8);
            civ.adjustRelation(targetCivId, -25);
            tgt.adjustRelation(pid, -25);
            String msg = "启动对「" + tgt.getName() + "」的 SWIFT 金融冻结（" + FREEZE_DURATION + " 年）：对方年失国库（CBDC 可减半），关系 -25。";
            addLog(st, year, "SWIFT冻结", msg);
            emitEvent(year, EventType.PLAYER_COMMAND, 65, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult liftFreeze(String sessionId, Long targetCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (targetCivId == null) return new ActionResult(false, "缺少目标文明 ID", buildStateLocked(pid));
            ActiveFreeze found = null;
            for (ActiveFreeze f : activeFreezes) {
                if (f.targetCivId == targetCivId && f.issuerCivId == pid) {
                    found = f;
                    break;
                }
            }
            if (found == null) {
                return new ActionResult(false, "未找到由你发起的该国 SWIFT 冻结记录", buildStateLocked(pid));
            }
            activeFreezes.remove(found);
            Civilization tgt = world.findCivilization(targetCivId);
            if (tgt != null && tgt.getPopulation() > 0) {
                civ.adjustRelation(targetCivId, 10);
                tgt.adjustRelation(pid, 10);
            }
            civ.setCredibility(civ.getCredibility() + 5);
            String msg = "已解除对「" + found.targetName + "」的 SWIFT 冻结（关系 +10、信誉 +5）。";
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    // ==================== 内部工具 ====================

    private CyberBonusSummary computeBonusLocked(CivCyberState st) {
        double prod = 0, sci = 0, cul = 0;
        if (st.cbdcEnabled) {
            prod += 0.8;
            sci += 0.6;
        }
        prod += 0.6 * st.computeTier;
        sci += 1.0 * st.computeTier;
        int aliveSwaps = 0;
        for (Long id : st.swapPartnerIds) {
            Civilization p = world.findCivilization(id);
            if (p != null && p.getPopulation() > 0) aliveSwaps++;
        }
        prod += 0.5 * aliveSwaps;
        cul += 0.3 * aliveSwaps;
        return new CyberBonusSummary(0, round2(prod), round2(sci), 0, round2(cul));
    }

    private static int computeDefense(Civilization civ, CivCyberState st) {
        int tier = st != null ? st.computeTier : 0;
        int cbdc = (st != null && st.cbdcEnabled) ? 6 : 0;
        int techMod = Math.min(20, (int) (civ.getTechLevel() / 300.0));
        return Math.min(100, 32 + tier * 16 + cbdc + techMod);
    }

    private static String tierLabel(int tier) {
        return switch (tier) {
            case 1 -> "T1 国家级智算中心";
            case 2 -> "T2 量子云主权底座";
            case 3 -> "T3 行星级通用智算网";
            default -> "T0 传统政务机房";
        };
    }

    private CyberState buildStateLocked(long pid) {
        Civilization civ = world.findCivilization(pid);
        if (civ == null || civ.getPopulation() <= 0) {
            return new CyberState(false, -1L, "", 0, false, 0, tierLabel(0), TIER_COSTS[1],
                    32, 0, 0, List.of(), List.of(), CyberBonusSummary.ZERO, List.of(), List.of());
        }
        CivCyberState st = statesByCiv.getOrDefault(pid, new CivCyberState());
        MacroEconomyService m = macro();
        double treasury = m != null ? m.getTreasury(pid) : 120.0;
        int nextCost = st.computeTier >= MAX_COMPUTE_TIER ? 0 : TIER_COSTS[st.computeTier + 1];
        int year = world.getYear();
        int opCd = Math.max(0, OP_COOLDOWN - (year - st.lastOpYear));
        int swapCd = Math.max(0, SWAP_COOLDOWN - (year - st.lastSwapYear));
        List<String> swapNames = new ArrayList<>();
        for (Long id : st.swapPartnerIds) {
            Civilization p = world.findCivilization(id);
            if (p != null && p.getPopulation() > 0) swapNames.add(p.getName());
        }
        List<GovernanceService.ForeignCivBrief> others = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() == pid) continue;
            others.add(new GovernanceService.ForeignCivBrief(c.getId(), c.getName(),
                    civ.relationTo(c.getId()), civ.isAlliedWith(c.getId()), c.getTerritory().size()));
        }
        return new CyberState(true, pid, civ.getName(), round2(treasury), st.cbdcEnabled,
                st.computeTier, tierLabel(st.computeTier), nextCost, computeDefense(civ, st),
                opCd, swapCd, swapNames, new ArrayList<>(activeFreezes),
                computeBonusLocked(st), new ArrayList<>(st.logs), others);
    }

    private static void addLog(CivCyberState st, int year, String cat, String summary) {
        st.logs.add(0, new CyberLog(year, cat, summary));
        while (st.logs.size() > MAX_LOGS) st.logs.remove(st.logs.size() - 1);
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
