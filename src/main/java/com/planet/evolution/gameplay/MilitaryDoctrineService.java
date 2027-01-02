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
 * 现代国防学说、兵役制度、战略军演、军工出口与全球远征投送系统：
 * 四大国防学说、三级兵役法、联合军演/自由航行巡航、轻重军火出口创汇、
 * 以及海外维和/军事顾问团/联防威慑基地部署。
 */
@Service
public class MilitaryDoctrineService implements GameplayTickHook {

    public static final String DOC_DEFENSE = "TERRITORIAL_DEFENSE";
    public static final String DOC_BLITZ = "BLITZ_MECHANIZED";
    public static final String DOC_BLUE_WATER = "BLUE_WATER_PROJECTION";
    public static final String DOC_DRONE_CYBER = "ASYMMETRIC_DRONE_CYBER";

    public static final String LAW_VOLUNTEER = "VOLUNTEER_PRO";
    public static final String LAW_SELECTIVE = "SELECTIVE_DRAFT";
    public static final String LAW_TOTAL = "TOTAL_MOBILIZATION";

    public static final String EX_WARGAME = "JOINT_WARGAME";
    public static final String EX_FONOP = "FREEDOM_OF_NAV";

    public static final String TIER_LIGHT = "LIGHT_ARMS";
    public static final String TIER_HEAVY = "HEAVY_SYSTEMS";

    public static final String EXP_PEACE = "PEACEKEEPING";
    public static final String EXP_ADVISOR = "MILITARY_ADVISORS";
    public static final String EXP_BASE = "DETERRENCE_BASE";

    private static final int EXERCISE_COOLDOWN = 3;
    private static final int EXPORT_COOLDOWN = 2;
    private static final int EXPEDITION_COOLDOWN = 4;
    private static final int MAX_OVERSEAS_BASES = 3;
    private static final int MAX_OPS_LOG = 20;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MilitaryOpLog(int year, String category, String summary) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class CivMilitaryState {
        public String doctrine = DOC_DEFENSE;
        public String conscription = LAW_VOLUNTEER;
        public int readinessBoost = 0;
        public int lastExerciseYear = -999;
        public int lastExportYear = -999;
        public int lastExpeditionYear = -999;
        public double armsExportRevenue = 0.0;
        public List<Long> overseasBaseCivIds = new ArrayList<>();
        public List<MilitaryOpLog> opsLog = new ArrayList<>();
    }

    public record MilitaryBonusSummary(double foodPerYear, double prodPerYear, double sciPerYear,
            double milPerYear, double culPerYear) {
        public static final MilitaryBonusSummary ZERO = new MilitaryBonusSummary(0, 0, 0, 0, 0);
    }

    public record MilitaryState(boolean ok, long civId, String civName, double treasury,
            String doctrine, String doctrineLabel, String conscription, String conscriptionLabel,
            int readiness, int exerciseCooldownLeft, int exportCooldownLeft, int expeditionCooldownLeft,
            double armsExportRevenue, List<String> overseasBaseNames,
            MilitaryBonusSummary annualBonus, List<MilitaryOpLog> opsLog,
            List<GovernanceService.ForeignCivBrief> otherCivs) {}

    public record ActionResult(boolean ok, String message, MilitaryState state) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MilitarySnapshot(Map<Long, CivMilitaryState> civs) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;
    private final Map<Long, CivMilitaryState> statesByCiv = new LinkedHashMap<>();

    private volatile ObjectProvider<MacroEconomyService> macroProvider;
    private volatile MacroEconomyService directMacro;

    @Autowired
    public MilitaryDoctrineService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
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

    private MacroEconomyService resolvedMacro() {
        if (directMacro != null) return directMacro;
        return macroProvider != null ? macroProvider.getIfAvailable() : null;
    }

    // ==================== 演化与存档钩子 ====================

    @Override
    public String stateKey() {
        return "military_doctrine";
    }

    @Override
    public void onTick(int year) {
        stateLock.withWriteLock(() -> {
            MacroEconomyService macro = resolvedMacro();
            for (Civilization civ : world.aliveCivilizations()) {
                long cid = civ.getId();
                CivMilitaryState st = statesByCiv.get(cid);
                if (st == null) continue;
                st.overseasBaseCivIds.removeIf(bid -> {
                    Civilization host = world.findCivilization(bid);
                    return host == null || host.getPopulation() <= 0;
                });
                if (st.readinessBoost > 0) {
                    st.readinessBoost--;
                }
                double upkeep = doctrineUpkeep(st.doctrine);
                if (macro != null && upkeep > 0 && macro.getTreasury(cid) >= upkeep) {
                    macro.adjustTreasury(cid, -upkeep);
                }
                if (year > 0 && year % 4 == 0) {
                    if (DOC_DEFENSE.equals(st.doctrine)) {
                        civ.setUnrest(civ.getUnrest() - 1);
                    } else if (DOC_BLUE_WATER.equals(st.doctrine)) {
                        civ.setPrestige(civ.getPrestige() + 2);
                    }
                }
                if (year > 0 && year % 3 == 0 && LAW_TOTAL.equals(st.conscription)) {
                    civ.setUnrest(civ.getUnrest() + 2);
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
        return stateLock.withReadLock(() -> new MilitarySnapshot(new LinkedHashMap<>(statesByCiv)));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper mapper) {
        if (node == null || node.isNull()) return;
        try {
            MilitarySnapshot snap = mapper.treeToValue(node, MilitarySnapshot.class);
            stateLock.withWriteLock(() -> {
                statesByCiv.clear();
                if (snap.civs() != null) statesByCiv.putAll(snap.civs());
            });
        } catch (Exception ignored) {
            // 存档兼容
        }
    }

    // ==================== 查询接口 ====================

    public MilitaryState getState(String sessionId) {
        return stateLock.withReadLock(() -> buildStateLocked(resolvePlayerCivId(sessionId)));
    }

    public MilitaryBonusSummary estimateAnnualBonus(long civId) {
        return stateLock.withReadLock(() -> {
            CivMilitaryState st = statesByCiv.get(civId);
            if (st == null) return MilitaryBonusSummary.ZERO;
            return computeBonusLocked(st);
        });
    }

    // ==================== 国防学说 / 兵役 / 军演 / 军工出口 / 远征 ====================

    public ActionResult setDoctrine(String sessionId, String rawDoctrine) {
        String doc = normalizeDoctrine(rawDoctrine);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivMilitaryState st = statesByCiv.computeIfAbsent(pid, k -> new CivMilitaryState());
            st.doctrine = doc;
            String msg = "已将国防学说切换为「" + doctrineLabel(doc) + "」";
            addLog(st, world.getYear(), "国防学说", civ.getName() + " 正式确立「" + doctrineLabel(doc) + "」军事战略。");
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 52, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult setConscription(String sessionId, String rawLaw) {
        String law = normalizeLaw(rawLaw);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivMilitaryState st = statesByCiv.computeIfAbsent(pid, k -> new CivMilitaryState());
            String prev = st.conscription;
            st.conscription = law;
            String extra = "";
            if (LAW_TOTAL.equals(law) && !LAW_TOTAL.equals(prev)) {
                civ.setUnrest(civ.getUnrest() + 5);
                civ.addPoints(Civilization.POINT_MILITARY, 10);
                extra = "（民怨 +5、军事 +10）";
            } else if (LAW_VOLUNTEER.equals(law) && !LAW_VOLUNTEER.equals(prev)) {
                civ.setUnrest(civ.getUnrest() - 3);
                extra = "（民怨 -3）";
            }
            String msg = "已将兵役制度调整为「" + lawLabel(law) + "」" + extra;
            addLog(st, world.getYear(), "兵役法", civ.getName() + " " + msg);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 50, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult conductExercise(String sessionId, String rawKind) {
        String kind = rawKind == null ? EX_WARGAME : rawKind.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivMilitaryState st = statesByCiv.computeIfAbsent(pid, k -> new CivMilitaryState());
            int year = world.getYear();
            int cd = Math.max(0, EXERCISE_COOLDOWN - (year - st.lastExerciseYear));
            if (cd > 0) {
                return new ActionResult(false, "军事演训冷却中，还需 " + cd + " 年", buildStateLocked(pid));
            }
            MacroEconomyService macro = resolvedMacro();

            if (EX_FONOP.equals(kind)) {
                if (macro != null && macro.getTreasury(pid) < 45.0) {
                    return new ActionResult(false, "开展远洋自由航行巡航需要 45 国库储备", buildStateLocked(pid));
                }
                if (macro != null) macro.adjustTreasury(pid, -45.0);
                st.lastExerciseYear = year;
                st.readinessBoost = Math.min(30, st.readinessBoost + 10);
                civ.setPrestige(civ.getPrestige() + 14);
                civ.addPoints(Civilization.POINT_CULTURE, 8);
                for (Civilization other : world.aliveCivilizations()) {
                    if (other.getId() != pid && civ.relationTo(other.getId()) < 0) {
                        civ.adjustRelation(other.getId(), -4);
                        other.adjustRelation(pid, -4);
                    }
                }
                String msg = "完成远洋战略巡航与自由航行演训：战备 +10、威望 +14、文化 +8（敌对国关系 -4）。";
                addLog(st, year, "战略巡航", msg);
                emitEvent(year, EventType.PLAYER_COMMAND, 58, civ.getName() + " " + msg);
                return new ActionResult(true, msg, buildStateLocked(pid));
            }

            if (macro != null && macro.getTreasury(pid) < 35.0) {
                return new ActionResult(false, "举行三军联合演习需要 35 国库储备", buildStateLocked(pid));
            }
            if (macro != null) macro.adjustTreasury(pid, -35.0);
            st.lastExerciseYear = year;
            st.readinessBoost = Math.min(30, st.readinessBoost + 14);
            civ.addPoints(Civilization.POINT_MILITARY, 18);
            civ.setPrestige(civ.getPrestige() + 8);
            String msg = "举行三军联合演习成功：战备 +14、军事 +18、威望 +8。";
            addLog(st, year, "联合军演", msg);
            emitEvent(year, EventType.PLAYER_COMMAND, 55, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult exportArms(String sessionId, Long targetCivId, String rawTier) {
        String tier = rawTier == null ? TIER_LIGHT : rawTier.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (targetCivId == null || targetCivId == pid) {
                return new ActionResult(false, "请选择有效的军火出口对象国", buildStateLocked(pid));
            }
            Civilization tgt = world.findCivilization(targetCivId);
            if (tgt == null || tgt.getPopulation() <= 0) {
                return new ActionResult(false, "目标文明不存在或已灭亡", buildStateLocked(pid));
            }
            CivMilitaryState st = statesByCiv.computeIfAbsent(pid, k -> new CivMilitaryState());
            int year = world.getYear();
            int cd = Math.max(0, EXPORT_COOLDOWN - (year - st.lastExportYear));
            if (cd > 0) {
                return new ActionResult(false, "军工出口审批冷却中，还需 " + cd + " 年", buildStateLocked(pid));
            }
            MacroEconomyService macro = resolvedMacro();

            if (TIER_HEAVY.equals(tier)) {
                if (civ.getTechLevel() < 1500 && civ.getPoints(Civilization.POINT_MILITARY) < 35) {
                    return new ActionResult(false, "重装/五代机出口需要科技 >= 1500 或军事点 >= 35", buildStateLocked(pid));
                }
                st.lastExportYear = year;
                tgt.addPoints(Civilization.POINT_MILITARY, 35);
                if (macro != null) macro.adjustTreasury(pid, 85.0);
                st.armsExportRevenue += 85.0;
                civ.setPrestige(civ.getPrestige() + 6);
                civ.adjustRelation(targetCivId, 16);
                tgt.adjustRelation(pid, 16);
                String msg = "向「" + tgt.getName() + "」出口成套重装武器系统：国库 +85、威望 +6、关系 +16（对方军事 +35）。";
                addLog(st, year, "军工出口", msg);
                emitEvent(year, EventType.PLAYER_COMMAND, 58, civ.getName() + " " + msg);
                return new ActionResult(true, msg, buildStateLocked(pid));
            }

            st.lastExportYear = year;
            tgt.addPoints(Civilization.POINT_MILITARY, 15);
            if (macro != null) macro.adjustTreasury(pid, 40.0);
            st.armsExportRevenue += 40.0;
            civ.adjustRelation(targetCivId, 10);
            tgt.adjustRelation(pid, 10);
            String msg = "向「" + tgt.getName() + "」出口轻武器与单兵装备：国库 +40、关系 +10（对方军事 +15）。";
            addLog(st, year, "军工出口", msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult deployExpedition(String sessionId, String rawKind, Long targetCivId) {
        String kind = rawKind == null ? EXP_PEACE : rawKind.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (targetCivId == null || targetCivId == pid) {
                return new ActionResult(false, "请选择有效的远征部署目标国", buildStateLocked(pid));
            }
            Civilization tgt = world.findCivilization(targetCivId);
            if (tgt == null || tgt.getPopulation() <= 0) {
                return new ActionResult(false, "目标文明不存在或已灭亡", buildStateLocked(pid));
            }
            CivMilitaryState st = statesByCiv.computeIfAbsent(pid, k -> new CivMilitaryState());
            int year = world.getYear();
            int cd = Math.max(0, EXPEDITION_COOLDOWN - (year - st.lastExpeditionYear));
            if (cd > 0) {
                return new ActionResult(false, "远征投送整备冷却中，还需 " + cd + " 年", buildStateLocked(pid));
            }
            MacroEconomyService macro = resolvedMacro();
            boolean blueWater = DOC_BLUE_WATER.equals(st.doctrine);

            if (EXP_BASE.equals(kind)) {
                if (st.overseasBaseCivIds.contains(targetCivId)) {
                    return new ActionResult(false, "已在「" + tgt.getName() + "」设有海外联防基地", buildStateLocked(pid));
                }
                if (st.overseasBaseCivIds.size() >= MAX_OVERSEAS_BASES) {
                    return new ActionResult(false, "海外联防基地已达上限（" + MAX_OVERSEAS_BASES + " 处）", buildStateLocked(pid));
                }
                double cost = blueWater ? 45.0 : 60.0;
                if (macro != null && macro.getTreasury(pid) < cost) {
                    return new ActionResult(false, "设立海外联防基地需要 " + (int) cost + " 国库储备", buildStateLocked(pid));
                }
                if (macro != null) macro.adjustTreasury(pid, -cost);
                st.lastExpeditionYear = year;
                st.overseasBaseCivIds.add(targetCivId);
                civ.setPrestige(civ.getPrestige() + 12);
                civ.adjustRelation(targetCivId, 8);
                tgt.adjustRelation(pid, 8);
                String msg = "在「" + tgt.getName() + "」设立海外联防威慑基地（-" + (int) cost + "金）：威望 +12、关系 +8，年军事 +0.9、文化 +0.4。";
                addLog(st, year, "海外基地", msg);
                emitEvent(year, EventType.PLAYER_COMMAND, 64, civ.getName() + " " + msg);
                return new ActionResult(true, msg, buildStateLocked(pid));
            }

            if (EXP_ADVISOR.equals(kind)) {
                double cost = blueWater ? 26.0 : 35.0;
                if (macro != null && macro.getTreasury(pid) < cost) {
                    return new ActionResult(false, "派遣军事顾问团需要 " + (int) cost + " 国库储备", buildStateLocked(pid));
                }
                if (macro != null) macro.adjustTreasury(pid, -cost);
                st.lastExpeditionYear = year;
                tgt.addPoints(Civilization.POINT_MILITARY, 25);
                civ.addPoints(Civilization.POINT_MILITARY, 8);
                civ.adjustRelation(targetCivId, 14);
                tgt.adjustRelation(pid, 14);
                String msg = "向「" + tgt.getName() + "」派遣军事顾问团（-" + (int) cost + "金）：己方军事 +8、对方军事 +25、关系 +14。";
                addLog(st, year, "军事顾问", msg);
                return new ActionResult(true, msg, buildStateLocked(pid));
            }

            double cost = blueWater ? 30.0 : 40.0;
            if (macro != null && macro.getTreasury(pid) < cost) {
                return new ActionResult(false, "派遣维和特遣队需要 " + (int) cost + " 国库储备", buildStateLocked(pid));
            }
            if (macro != null) macro.adjustTreasury(pid, -cost);
            st.lastExpeditionYear = year;
            tgt.setUnrest(tgt.getUnrest() - 12);
            civ.setCredibility(civ.getCredibility() + 10);
            civ.setPrestige(civ.getPrestige() + 10);
            civ.adjustRelation(targetCivId, 18);
            tgt.adjustRelation(pid, 18);
            String msg = "向「" + tgt.getName() + "」部署国际维和特遣队（-" + (int) cost + "金）：对方民怨 -12、信誉 +10、威望 +10、关系 +18。";
            addLog(st, year, "维和特遣", msg);
            emitEvent(year, EventType.PLAYER_COMMAND, 60, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    // ==================== 内部工具 ====================

    private MilitaryBonusSummary computeBonusLocked(CivMilitaryState st) {
        double food = 0, prod = 0, sci = 0, mil = 0, cul = 0;
        switch (st.doctrine) {
            case DOC_BLITZ -> { prod -= 0.4; mil += 2.0; }
            case DOC_BLUE_WATER -> { mil += 1.5; cul += 0.6; }
            case DOC_DRONE_CYBER -> { sci += 1.2; mil += 1.3; }
            default -> { prod += 0.6; mil += 0.8; }
        }
        switch (st.conscription) {
            case LAW_SELECTIVE -> { prod -= 0.3; mil += 1.0; }
            case LAW_TOTAL -> { food -= 1.0; prod -= 0.8; mil += 2.8; }
            default -> { prod += 0.4; sci += 0.6; }
        }
        int aliveBases = 0;
        for (Long bid : st.overseasBaseCivIds) {
            Civilization host = world.findCivilization(bid);
            if (host != null && host.getPopulation() > 0) aliveBases++;
        }
        mil += aliveBases * 0.9;
        cul += aliveBases * 0.4;
        return new MilitaryBonusSummary(round2(food), round2(prod), round2(sci), round2(mil), round2(cul));
    }

    private static int computeReadiness(Civilization civ, CivMilitaryState st) {
        int docMod = switch (st.doctrine) {
            case DOC_BLITZ -> 12;
            case DOC_BLUE_WATER -> 11;
            case DOC_DRONE_CYBER -> 13;
            default -> 10;
        };
        int lawMod = switch (st.conscription) {
            case LAW_SELECTIVE -> 10;
            case LAW_TOTAL -> 20;
            default -> 6;
        };
        int techMod = Math.min(12, (int) (civ.getTechLevel() / 400.0));
        double val = 45.0 + docMod + lawMod + techMod + st.readinessBoost - civ.getUnrest() * 0.25;
        return (int) Math.round(clamp(val, 10.0, 100.0));
    }

    private static double doctrineUpkeep(String doctrine) {
        return switch (doctrine) {
            case DOC_BLITZ -> 3.0;
            case DOC_BLUE_WATER -> 4.0;
            case DOC_DRONE_CYBER -> 1.5;
            default -> 1.0;
        };
    }

    private MilitaryState buildStateLocked(long pid) {
        Civilization civ = world.findCivilization(pid);
        if (civ == null || civ.getPopulation() <= 0) {
            return new MilitaryState(false, -1L, "", 0, DOC_DEFENSE, doctrineLabel(DOC_DEFENSE),
                    LAW_VOLUNTEER, lawLabel(LAW_VOLUNTEER), 45, 0, 0, 0, 0.0,
                    List.of(), MilitaryBonusSummary.ZERO, List.of(), List.of());
        }
        CivMilitaryState st = statesByCiv.getOrDefault(pid, new CivMilitaryState());
        MacroEconomyService macro = resolvedMacro();
        double treasury = macro != null ? macro.getTreasury(pid) : 120.0;
        int year = world.getYear();
        int exCd = Math.max(0, EXERCISE_COOLDOWN - (year - st.lastExerciseYear));
        int expArmsCd = Math.max(0, EXPORT_COOLDOWN - (year - st.lastExportYear));
        int expeditionCd = Math.max(0, EXPEDITION_COOLDOWN - (year - st.lastExpeditionYear));

        List<String> baseNames = new ArrayList<>();
        for (Long bid : st.overseasBaseCivIds) {
            Civilization host = world.findCivilization(bid);
            if (host != null && host.getPopulation() > 0) baseNames.add(host.getName());
        }
        List<GovernanceService.ForeignCivBrief> others = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() == pid) continue;
            others.add(new GovernanceService.ForeignCivBrief(c.getId(), c.getName(),
                    civ.relationTo(c.getId()), civ.isAlliedWith(c.getId()), c.getTerritory().size()));
        }
        return new MilitaryState(true, pid, civ.getName(), round2(treasury),
                st.doctrine, doctrineLabel(st.doctrine), st.conscription, lawLabel(st.conscription),
                computeReadiness(civ, st), exCd, expArmsCd, expeditionCd,
                round2(st.armsExportRevenue), baseNames, computeBonusLocked(st),
                new ArrayList<>(st.opsLog), others);
    }

    private static void addLog(CivMilitaryState st, int year, String cat, String summary) {
        st.opsLog.add(0, new MilitaryOpLog(year, cat, summary));
        while (st.opsLog.size() > MAX_OPS_LOG) st.opsLog.remove(st.opsLog.size() - 1);
    }

    public static String normalizeDoctrine(String raw) {
        String s = raw == null ? "" : raw.trim().toUpperCase();
        return switch (s) {
            case DOC_BLITZ, "BLITZ" -> DOC_BLITZ;
            case DOC_BLUE_WATER, "BLUE_WATER" -> DOC_BLUE_WATER;
            case DOC_DRONE_CYBER, "DRONE_CYBER" -> DOC_DRONE_CYBER;
            default -> DOC_DEFENSE;
        };
    }

    public static String doctrineLabel(String s) {
        return switch (normalizeDoctrine(s)) {
            case DOC_BLITZ -> "机械化突击";
            case DOC_BLUE_WATER -> "蓝水投送";
            case DOC_DRONE_CYBER -> "无人机网电";
            default -> "本土防御";
        };
    }

    public static String normalizeLaw(String raw) {
        String s = raw == null ? "" : raw.trim().toUpperCase();
        return switch (s) {
            case LAW_SELECTIVE, "SELECTIVE" -> LAW_SELECTIVE;
            case LAW_TOTAL, "TOTAL" -> LAW_TOTAL;
            default -> LAW_VOLUNTEER;
        };
    }

    public static String lawLabel(String s) {
        return switch (normalizeLaw(s)) {
            case LAW_SELECTIVE -> "混合义务兵";
            case LAW_TOTAL -> "战时总动员";
            default -> "职业志愿兵";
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
