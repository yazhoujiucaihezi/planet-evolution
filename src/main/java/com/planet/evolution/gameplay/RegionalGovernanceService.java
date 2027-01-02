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
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.GameEvent;

/**
 * 行省特区与地方精准治理系统：
 * 经济特区(SEZ, 上限3) / 边防战区 / 特别行政区(SAR) / 生态粮仓特区、
 * 行省差异化税率（低税/标准/重税）与自定义行省改名（支持存档持久化还原）。
 */
@Service
public class RegionalGovernanceService implements GameplayTickHook {

    public static final String ZONE_NONE = "NONE";
    public static final String ZONE_SEZ = "SEZ";
    public static final String ZONE_MILITARY = "MILITARY_ZONE";
    public static final String ZONE_SAR = "AUTONOMOUS_SAR";
    public static final String ZONE_ECO = "ECO_BREADBASKET";

    public static final String TAX_LOW = "LOW";
    public static final String TAX_STANDARD = "STANDARD";
    public static final String TAX_HEAVY = "HEAVY";

    public static final int MAX_SEZ_PER_CIV = 3;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class RegionPolicy {
        public String zone = ZONE_NONE;
        public String tax = TAX_STANDARD;
        public String customName = "";
    }

    public record RegionalBonusSummary(double foodPerYear, double prodPerYear, double sciPerYear,
            double milPerYear, double culPerYear, double treasuryPerYear) {
        public static final RegionalBonusSummary ZERO = new RegionalBonusSummary(0, 0, 0, 0, 0, 0);
    }

    public record RegionGovernanceView(int regionId, String regionName, String zone, String zoneLabel,
            String tax, String taxLabel, String effectHint, boolean ownedByPlayer) {}

    public record RegionalOverview(boolean ok, long civId, int sezCount, int maxSez,
            RegionalBonusSummary annualBonus, List<RegionGovernanceView> regions) {}

    public record ActionResult(boolean ok, String message, RegionGovernanceView region, RegionalOverview overview) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RegionalSnapshot(Map<Integer, RegionPolicy> policies) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;

    private final Map<Integer, RegionPolicy> policies = new LinkedHashMap<>();
    private final Map<Long, double[]> fracByCiv = new LinkedHashMap<>();

    private volatile ObjectProvider<MacroEconomyService> macroProvider;
    private volatile MacroEconomyService directMacro;

    @Autowired
    public RegionalGovernanceService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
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

    // ==================== 生命周期与存档 ====================

    @Override
    public String stateKey() {
        return "regional_governance";
    }

    @Override
    public void onTick(int year) {
        stateLock.withWriteLock(() -> {
            MacroEconomyService macro = resolvedMacro();
            for (Civilization civ : world.aliveCivilizations()) {
                long cid = civ.getId();
                RegionalBonusSummary b = computeBonusLocked(civ);
                if (b.foodPerYear() == 0 && b.prodPerYear() == 0 && b.sciPerYear() == 0
                        && b.milPerYear() == 0 && b.culPerYear() == 0 && b.treasuryPerYear() == 0) {
                    continue;
                }
                double[] acc = fracByCiv.computeIfAbsent(cid, k -> new double[5]);
                acc[0] += b.foodPerYear();
                acc[1] += b.prodPerYear();
                acc[2] += b.sciPerYear();
                acc[3] += b.milPerYear();
                acc[4] += b.culPerYear();
                acc[0] = flush(civ, Civilization.POINT_FOOD, acc[0]);
                acc[1] = flush(civ, Civilization.POINT_PRODUCTION, acc[1]);
                acc[2] = flush(civ, Civilization.POINT_SCIENCE, acc[2]);
                acc[3] = flush(civ, Civilization.POINT_MILITARY, acc[3]);
                acc[4] = flush(civ, Civilization.POINT_CULTURE, acc[4]);
                if (macro != null && Math.abs(b.treasuryPerYear()) >= 0.01) {
                    macro.adjustTreasury(cid, b.treasuryPerYear());
                }

                // 地方税率与生态粮仓周期效应
                int lowTaxCnt = 0, heavyTaxCnt = 0, ecoCnt = 0;
                for (int rid : civ.getTerritory()) {
                    RegionPolicy p = policies.get(rid);
                    if (p == null) continue;
                    if (TAX_LOW.equals(p.tax)) lowTaxCnt++;
                    else if (TAX_HEAVY.equals(p.tax)) heavyTaxCnt++;
                    if (ZONE_ECO.equals(p.zone)) ecoCnt++;
                }
                if (lowTaxCnt > 0 && year > 0 && year % 4 == 0) civ.setUnrest(civ.getUnrest() - Math.min(3, lowTaxCnt));
                if (heavyTaxCnt > 0 && year > 0 && year % 3 == 0) civ.setUnrest(civ.getUnrest() + Math.min(4, heavyTaxCnt));
                if (ecoCnt > 0 && year > 0 && year % 5 == 0) {
                    Planet planet = world.getPlanet();
                    if (planet != null) planet.setCarbonLevel(Math.max(200.0, planet.getCarbonLevel() - 2.5 * ecoCnt));
                }
            }
        });
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            policies.clear();
            fracByCiv.clear();
        });
    }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> new RegionalSnapshot(new LinkedHashMap<>(policies)));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper mapper) {
        if (node == null || node.isNull()) return;
        try {
            RegionalSnapshot snap = mapper.treeToValue(node, RegionalSnapshot.class);
            stateLock.withWriteLock(() -> {
                policies.clear();
                fracByCiv.clear();
                if (snap.policies() != null) {
                    for (var entry : snap.policies().entrySet()) {
                        RegionPolicy p = entry.getValue();
                        if (p == null) continue;
                        policies.put(entry.getKey(), p);
                        if (p.customName != null && !p.customName.isBlank()) {
                            Region r = world.getRegionMap().get(entry.getKey());
                            if (r != null) r.setName(p.customName);
                        }
                    }
                }
            });
        } catch (Exception ignored) {
            // 存档兼容
        }
    }

    // ==================== 查询接口 ====================

    public RegionalBonusSummary estimateAnnualBonus(long civId) {
        return stateLock.withReadLock(() -> {
            Civilization civ = world.findCivilization(civId);
            if (civ == null || civ.getPopulation() <= 0) return RegionalBonusSummary.ZERO;
            return computeBonusLocked(civ);
        });
    }

    public RegionGovernanceView getRegionView(String sessionId, int regionId) {
        return stateLock.withReadLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Region r = world.getRegionMap().get(regionId);
            if (r == null) return new RegionGovernanceView(regionId, "未知", ZONE_NONE, zoneLabel(ZONE_NONE),
                    TAX_STANDARD, taxLabel(TAX_STANDARD), "", false);
            return toView(r, r.getOwnerCivId() == pid);
        });
    }

    public RegionalOverview getOverview(String sessionId) {
        return stateLock.withReadLock(() -> buildOverviewLocked(resolvePlayerCivId(sessionId)));
    }

    // ==================== 地方特区 / 税率 / 改名 ====================

    public ActionResult setZone(String sessionId, int regionId, String rawZone) {
        String zone = normalizeZone(rawZone);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            Region r = world.getRegionMap().get(regionId);
            if (civ == null || civ.getPopulation() <= 0 || r == null) {
                return new ActionResult(false, "找不到目标行省或存活文明", null, null);
            }
            if (r.getOwnerCivId() != pid) {
                return new ActionResult(false, "只能为己方管辖行省设立特区", toView(r, false), buildOverviewLocked(pid));
            }
            RegionPolicy p = policies.computeIfAbsent(regionId, k -> new RegionPolicy());
            if (zone.equals(p.zone)) {
                return new ActionResult(true, "「" + r.getName() + "」当前已为" + zoneLabel(zone),
                        toView(r, true), buildOverviewLocked(pid));
            }
            if (ZONE_SEZ.equals(zone) && countSezLocked(civ) >= MAX_SEZ_PER_CIV) {
                return new ActionResult(false, "每个国家最多设立 " + MAX_SEZ_PER_CIV + " 个经济特区",
                        toView(r, true), buildOverviewLocked(pid));
            }

            double cost = zoneCost(zone);
            MacroEconomyService macro = resolvedMacro();
            if (cost > 0 && macro != null) {
                if (macro.getTreasury(pid) < cost) {
                    return new ActionResult(false,
                            "国库不足：设立" + zoneLabel(zone) + "需要 " + Math.round(cost) + "（当前 " + Math.round(macro.getTreasury(pid)) + "）",
                            toView(r, true), buildOverviewLocked(pid));
                }
                macro.adjustTreasury(pid, -cost);
            }

            p.zone = zone;
            if (ZONE_MILITARY.equals(zone)) {
                r.setFortBonus(Math.min(30, r.getFortBonus() + 15));
            } else if (ZONE_SAR.equals(zone)) {
                civ.setUnrest(civ.getUnrest() - 8);
            }
            String msg = "已将「" + r.getName() + "」设立为「" + zoneLabel(zone) + "」"
                    + (cost > 0 ? "（耗资 " + Math.round(cost) + " 国库）" : "") + "。";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 56, civ.getName() + " " + msg);
            return new ActionResult(true, msg, toView(r, true), buildOverviewLocked(pid));
        });
    }

    public ActionResult setTax(String sessionId, int regionId, String rawTax) {
        String tax = normalizeTax(rawTax);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            Region r = world.getRegionMap().get(regionId);
            if (civ == null || r == null) return new ActionResult(false, "找不到目标行省", null, null);
            if (r.getOwnerCivId() != pid) {
                return new ActionResult(false, "只能调整己方行省税率", toView(r, false), buildOverviewLocked(pid));
            }
            RegionPolicy p = policies.computeIfAbsent(regionId, k -> new RegionPolicy());
            p.tax = tax;
            String msg = "已将「" + r.getName() + "」税率设为「" + taxLabel(tax) + "」。";
            return new ActionResult(true, msg, toView(r, true), buildOverviewLocked(pid));
        });
    }

    public ActionResult renameRegion(String sessionId, int regionId, String rawName) {
        String name = rawName == null ? "" : rawName.trim();
        if (name.isEmpty()) return new ActionResult(false, "新行省名不能为空", null, null);
        if (name.length() > 20) name = name.substring(0, 20);
        final String clean = name;
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            Region r = world.getRegionMap().get(regionId);
            if (civ == null || r == null) return new ActionResult(false, "找不到目标行省", null, null);
            if (r.getOwnerCivId() != pid) {
                return new ActionResult(false, "只能重命名己方管辖行省", toView(r, false), buildOverviewLocked(pid));
            }
            String old = r.getName();
            r.setName(clean);
            RegionPolicy p = policies.computeIfAbsent(regionId, k -> new RegionPolicy());
            p.customName = clean;
            String msg = "已将行省「" + old + "」正式更名为「" + clean + "」。";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 48, civ.getName() + " " + msg);
            return new ActionResult(true, msg, toView(r, true), buildOverviewLocked(pid));
        });
    }

    // ==================== 内部工具 ====================

    private RegionalBonusSummary computeBonusLocked(Civilization civ) {
        double food = 0, prod = 0, sci = 0, mil = 0, cul = 0, gold = 0;
        for (int rid : civ.getTerritory()) {
            RegionPolicy p = policies.get(rid);
            if (p == null) continue;
            switch (p.zone) {
                case ZONE_SEZ -> { prod += 1.8; sci += 1.2; gold += 15.0; }
                case ZONE_MILITARY -> mil += 1.5;
                case ZONE_SAR -> { cul += 1.5; food += 1.0; }
                case ZONE_ECO -> food += 2.2;
                default -> {}
            }
            switch (p.tax) {
                case TAX_LOW -> { food += 0.6; gold -= 4.0; }
                case TAX_HEAVY -> gold += 12.0;
                default -> {}
            }
        }
        return new RegionalBonusSummary(round2(food), round2(prod), round2(sci), round2(mil), round2(cul), round2(gold));
    }

    private RegionalOverview buildOverviewLocked(long pid) {
        Civilization civ = world.findCivilization(pid);
        if (civ == null || civ.getPopulation() <= 0) {
            return new RegionalOverview(false, -1L, 0, MAX_SEZ_PER_CIV, RegionalBonusSummary.ZERO, List.of());
        }
        List<RegionGovernanceView> list = new ArrayList<>();
        for (int rid : civ.getTerritory()) {
            Region r = world.getRegionMap().get(rid);
            if (r != null) list.add(toView(r, true));
        }
        return new RegionalOverview(true, pid, countSezLocked(civ), MAX_SEZ_PER_CIV, computeBonusLocked(civ), list);
    }

    private int countSezLocked(Civilization civ) {
        int n = 0;
        for (int rid : civ.getTerritory()) {
            RegionPolicy p = policies.get(rid);
            if (p != null && ZONE_SEZ.equals(p.zone)) n++;
        }
        return n;
    }

    private RegionGovernanceView toView(Region r, boolean owned) {
        RegionPolicy p = policies.getOrDefault(r.getId(), new RegionPolicy());
        String z = normalizeZone(p.zone);
        String t = normalizeTax(p.tax);
        return new RegionGovernanceView(r.getId(), r.getName(), z, zoneLabel(z), t, taxLabel(t),
                effectHint(z, t), owned);
    }

    private static double zoneCost(String zone) {
        return switch (zone) {
            case ZONE_SEZ -> 50.0;
            case ZONE_MILITARY -> 40.0;
            case ZONE_SAR -> 20.0;
            case ZONE_ECO -> 35.0;
            default -> 0.0;
        };
    }

    public static String normalizeZone(String raw) {
        String z = raw == null ? "" : raw.trim().toUpperCase();
        return switch (z) {
            case ZONE_SEZ, "FREE_PORT" -> ZONE_SEZ;
            case ZONE_MILITARY, "MILITARY" -> ZONE_MILITARY;
            case ZONE_SAR, "SAR", "AUTONOMOUS" -> ZONE_SAR;
            case ZONE_ECO, "ECO", "BREADBASKET" -> ZONE_ECO;
            default -> ZONE_NONE;
        };
    }

    public static String normalizeTax(String raw) {
        String t = raw == null ? "" : raw.trim().toUpperCase();
        return switch (t) {
            case TAX_LOW -> TAX_LOW;
            case TAX_HEAVY -> TAX_HEAVY;
            default -> TAX_STANDARD;
        };
    }

    public static String zoneLabel(String zone) {
        return switch (normalizeZone(zone)) {
            case ZONE_SEZ -> "经济特区";
            case ZONE_MILITARY -> "边防战区";
            case ZONE_SAR -> "特别行政区";
            case ZONE_ECO -> "生态粮仓";
            default -> "常规行省";
        };
    }

    public static String taxLabel(String tax) {
        return switch (normalizeTax(tax)) {
            case TAX_LOW -> "低税轻徭";
            case TAX_HEAVY -> "重税敛财";
            default -> "标准税率";
        };
    }

    private static String effectHint(String z, String t) {
        String zh = switch (z) {
            case ZONE_SEZ -> "产+1.8 科+1.2 国库+15/年";
            case ZONE_MILITARY -> "城防+15% 军+1.5/年";
            case ZONE_SAR -> "民怨-8 文+1.5 粮+1.0/年";
            case ZONE_ECO -> "粮+2.2/年 每5年减碳2.5ppm";
            default -> "常规产税";
        };
        String th = switch (t) {
            case TAX_LOW -> "轻税：粮+0.6/年 国库-4/年 缓民怨";
            case TAX_HEAVY -> "重税：国库+12/年 增民怨";
            default -> "标准税率";
        };
        return zh + " ｜ " + th;
    }

    private static double flush(Civilization civ, String type, double acc) {
        if (Math.abs(acc) >= 1.0) {
            int d = (int) acc;
            civ.addPoints(type, d);
            return acc - d;
        }
        return acc;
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
