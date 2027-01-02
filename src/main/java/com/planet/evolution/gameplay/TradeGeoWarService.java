package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.ClimateSystem;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.EvolutionEngine;
import com.planet.evolution.simulation.GameEvent;

/** Wave 2 商路、气候工程与多回合战争系统：丝绸之路(#11)、变暖/核冬天/超级工程(#12)、围城战役(#13)。 */
@Service
public class TradeGeoWarService implements GameplayTickHook {

    private static final int RARITY_TRADE = 50;
    private static final int RARITY_GEO = 65;
    private static final int RARITY_WAR = 60;
    private static final int MAX_ROUTES_PER_CIV = 8;

    public record TradeRoute(String id, long ownerCivId, int fromRegionId, String fromName,
            int toRegionId, String toName, long partnerCivId, String partnerName,
            String resource, int valuePerYear, boolean active, int lastRaidedYear) {}
    public record RoutesState(boolean ok, long playerCivId, List<TradeRoute> routes, String scarcityNote) {}
    public record RouteActionResult(boolean ok, TradeRoute route, String message) {}

    public record GeoProject(String id, String type, int regionId, String regionName,
            Integer targetRegionId, String targetRegionName, long ownerCivId, int builtYear, String summary) {}
    public record GeoState(boolean ok, int globalWarmingIndex, int nuclearWinterYears,
            List<GeoProject> projects, List<Integer> bridgedRegions, String statusNote,
            double temperature, double habitability, double carbonLevel,
            String climatePhase, String climatePhaseLabel, String activeAnomaly, int anomalyYearsLeft) {
        /** 向后兼容旧 6 参构造器。 */
        public GeoState(boolean ok, int globalWarmingIndex, int nuclearWinterYears,
                List<GeoProject> projects, List<Integer> bridgedRegions, String statusNote) {
            this(ok, globalWarmingIndex, nuclearWinterYears, projects, bridgedRegions, statusNote,
                    Planet.DEFAULT_TEMPERATURE, Planet.DEFAULT_HABITABILITY, Planet.DEFAULT_CARBON_LEVEL,
                    "STABLE", "气候温和", "", 0);
        }
    }
    public record ProjectResult(boolean ok, GeoProject project, String message) {}

    public record Campaign(String id, long attackerCivId, String attackerName,
            long defenderCivId, String defenderName, int fromRegionId, String fromName,
            int targetRegionId, String targetName, int supply, int siegeProgress, String status, int startYear) {}
    public record CampaignsState(boolean ok, long playerCivId, List<Campaign> campaigns) {}
    public record CampaignActionResult(boolean ok, Campaign campaign, String message) {}

    private static final class RouteState {
        final String id;
        final long ownerCivId, partnerCivId;
        final int fromRegionId, toRegionId, valuePerYear;
        final String resource;
        boolean active = true;
        int lastRaidedYear = -1;
        RouteState(String id, long ownerCivId, int fromRegionId, int toRegionId, long partnerCivId,
                String resource, int valuePerYear) {
            this.id = id; this.ownerCivId = ownerCivId; this.fromRegionId = fromRegionId;
            this.toRegionId = toRegionId; this.partnerCivId = partnerCivId;
            this.resource = resource; this.valuePerYear = valuePerYear;
        }
        TradeRoute toView(World world) {
            Region from = world.getRegionMap().get(fromRegionId);
            Region to = world.getRegionMap().get(toRegionId);
            Civilization p = partnerCivId > 0 ? world.findCivilization(partnerCivId) : null;
            return new TradeRoute(id, ownerCivId, fromRegionId, from == null ? ("#" + fromRegionId) : from.getName(),
                    toRegionId, to == null ? ("#" + toRegionId) : to.getName(),
                    partnerCivId, p == null ? "自由港" : p.getName(), resource, valuePerYear, active, lastRaidedYear);
        }
    }

    private static final class CampaignState {
        final String id;
        final long attackerCivId, defenderCivId;
        final int fromRegionId, targetRegionId, startYear;
        int supply = 100;
        int siegeProgress = 10;
        String status = "ACTIVE";
        CampaignState(String id, long attackerCivId, long defenderCivId,
                int fromRegionId, int targetRegionId, int startYear) {
            this.id = id; this.attackerCivId = attackerCivId; this.defenderCivId = defenderCivId;
            this.fromRegionId = fromRegionId; this.targetRegionId = targetRegionId; this.startYear = startYear;
        }
        Campaign toView(World world) {
            Civilization att = world.findCivilization(attackerCivId);
            Civilization def = defenderCivId > 0 ? world.findCivilization(defenderCivId) : null;
            Region from = world.getRegionMap().get(fromRegionId);
            Region to = world.getRegionMap().get(targetRegionId);
            return new Campaign(id, attackerCivId, att == null ? ("#" + attackerCivId) : att.getName(),
                    defenderCivId, def == null ? "无主荒原" : def.getName(),
                    fromRegionId, from == null ? ("#" + fromRegionId) : from.getName(),
                    targetRegionId, to == null ? ("#" + targetRegionId) : to.getName(),
                    supply, siegeProgress, status, startYear);
        }
    }

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;
    private volatile ObjectProvider<ChronicleCouncilArenaService> councilProvider;
    private volatile ChronicleCouncilArenaService directCouncil;
    @Autowired(required = false) private CreationForgeService creationForge;
    @Autowired(required = false) private EvolutionEngine engine;

    @Autowired(required = false)
    public void setCouncilProvider(ObjectProvider<ChronicleCouncilArenaService> provider) {
        this.councilProvider = provider;
    }

    /** 供单元测试直接注入世界议会服务。 */
    public void setCouncilService(ChronicleCouncilArenaService council) {
        this.directCouncil = council;
    }

    private boolean hasPolicy(String code) {
        ChronicleCouncilArenaService svc = directCouncil;
        if (svc == null && councilProvider != null) {
            svc = councilProvider.getIfAvailable();
        }
        return svc != null && svc.hasActivePolicy(code);
    }

    private final List<RouteState> routes = new ArrayList<>();
    private final List<GeoProject> projects = new ArrayList<>();
    private final Set<Integer> bridgedRegions = new HashSet<>();
    private final List<CampaignState> campaigns = new ArrayList<>();
    private double globalWarmingIndex = 0.0;
    private int nuclearWinterYears = 0;
    private boolean stage60Done = false;
    private boolean stage85Done = false;

    @Autowired
    public TradeGeoWarService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            @Autowired(required = false) PlayerService playerService) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.playerService = playerService;
    }

    @Override
    public void onTick(int year) {
        tickTradeRoutes(year);
        tickClimate(year);
        tickBridges();
        tickCampaigns(year);
        if (year > 0 && year % 6 == 0) {
            tickAiAutonomy(year);
        }
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            routes.clear();
            projects.clear();
            bridgedRegions.clear();
            campaigns.clear();
            globalWarmingIndex = 0.0;
            nuclearWinterYears = 0;
            stage60Done = false;
            stage85Done = false;
            world.getPlanet().setNuclearWinterActive(false);
            world.getPlanet().setCleanEnergyProjects(0);
        });
    }

    // ==================== 存档持久化 ====================

    public record RouteSnap(String id, long ownerCivId, int fromRegionId, int toRegionId, long partnerCivId,
            String resource, int valuePerYear, boolean active, int lastRaidedYear) {}
    public record CampaignSnap(String id, long attackerCivId, long defenderCivId, int fromRegionId,
            int targetRegionId, int startYear, int supply, int siegeProgress, String status) {}
    public record TradeGeoWarSnapshot(List<RouteSnap> routes, List<GeoProject> projects,
            List<Integer> bridgedRegions, List<CampaignSnap> campaigns,
            double globalWarmingIndex, int nuclearWinterYears, boolean stage60Done, boolean stage85Done) {}

    @Override
    public String stateKey() { return "trade_geo_war"; }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> new TradeGeoWarSnapshot(
                routes.stream().map(r -> new RouteSnap(r.id, r.ownerCivId, r.fromRegionId, r.toRegionId,
                        r.partnerCivId, r.resource, r.valuePerYear, r.active, r.lastRaidedYear)).toList(),
                new ArrayList<>(projects),
                new ArrayList<>(bridgedRegions),
                campaigns.stream().map(c -> new CampaignSnap(c.id, c.attackerCivId, c.defenderCivId,
                        c.fromRegionId, c.targetRegionId, c.startYear, c.supply, c.siegeProgress, c.status)).toList(),
                globalWarmingIndex, nuclearWinterYears, stage60Done, stage85Done));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper om) {
        TradeGeoWarSnapshot snap;
        try { snap = om.treeToValue(node, TradeGeoWarSnapshot.class); }
        catch (Exception e) { throw new IllegalStateException("恢复商路工程战役存档失败", e); }
        if (snap == null) return;
        stateLock.withWriteLock(() -> {
            if (snap.routes() != null) {
                for (RouteSnap r : snap.routes()) {
                    if (r == null) continue;
                    RouteState rs = new RouteState(r.id(), r.ownerCivId(), r.fromRegionId(), r.toRegionId(),
                            r.partnerCivId(), r.resource(), r.valuePerYear());
                    rs.active = r.active();
                    rs.lastRaidedYear = r.lastRaidedYear();
                    routes.add(rs);
                }
            }
            if (snap.projects() != null) {
                for (GeoProject gp : snap.projects()) {
                    if (gp == null) continue;
                    projects.add(gp);
                    if ("CANAL".equals(gp.type()) && gp.targetRegionId() != null) {
                        world.getRegionMap().addBidirectionalNeighbor(gp.regionId(), gp.targetRegionId());
                    } else if ("GREENING".equals(gp.type())) {
                        Region r = world.getRegionMap().get(gp.regionId());
                        if (r != null) r.setTerrain("plains");
                    } else if ("BRIDGE".equals(gp.type())) {
                        bridgedRegions.add(gp.regionId());
                    }
                }
            }
            if (snap.bridgedRegions() != null) bridgedRegions.addAll(snap.bridgedRegions());
            if (snap.campaigns() != null) {
                for (CampaignSnap c : snap.campaigns()) {
                    if (c == null) continue;
                    CampaignState cs = new CampaignState(c.id(), c.attackerCivId(), c.defenderCivId(),
                            c.fromRegionId(), c.targetRegionId(), c.startYear());
                    cs.supply = c.supply();
                    cs.siegeProgress = c.siegeProgress();
                    cs.status = c.status() == null ? "ACTIVE" : c.status();
                    campaigns.add(cs);
                }
            }
            globalWarmingIndex = Math.max(0.0, Math.min(100.0, snap.globalWarmingIndex()));
            nuclearWinterYears = Math.max(0, snap.nuclearWinterYears());
            stage60Done = snap.stage60Done();
            stage85Done = snap.stage85Done();
            syncPlanetFlagsLocked();
        });
    }

    private void syncPlanetFlagsLocked() {
        Planet planet = world.getPlanet();
        if (planet == null) return;
        planet.setNuclearWinterActive(nuclearWinterYears > 0);
        planet.setClimateAccordActive(hasPolicy("CLIMATE_ACCORD"));
        int cleanCount = 0;
        for (GeoProject gp : projects) {
            if ("CLEAN_ENERGY".equals(gp.type())) cleanCount++;
        }
        planet.setCleanEnergyProjects(cleanCount);
    }

    // ==================== #11 丝绸之路商路 ====================

    public RoutesState getRoutes(String sessionId) {
        return stateLock.withReadLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            List<TradeRoute> list = routes.stream().filter(r -> r.active).map(r -> r.toView(world)).toList();
            return new RoutesState(true, pid, list, strategicScarcityNote(pid));
        });
    }

    public RouteActionResult createRoute(String sessionId, int fromRegionId, int toRegionId) {
        return stateLock.withWriteLock(() -> {
            if (fromRegionId == toRegionId) return new RouteActionResult(false, null, "起点与终点不能相同");
            long pid = resolvePlayerCivId(sessionId);
            Civilization owner = world.findCivilization(pid);
            if (owner == null || owner.getPopulation() <= 0) return new RouteActionResult(false, null, "找不到存活文明");
            Region from = world.getRegionMap().get(fromRegionId);
            Region to = world.getRegionMap().get(toRegionId);
            if (from == null || to == null) return new RouteActionResult(false, null, "区域不存在");
            if (from.getOwnerCivId() != pid) return new RouteActionResult(false, null, "起点必须是己方领土");
            long activeCount = routes.stream().filter(r -> r.active && r.ownerCivId == pid).count();
            if (activeCount >= MAX_ROUTES_PER_CIV) {
                return new RouteActionResult(false, null, "活跃商路已达上限（" + MAX_ROUTES_PER_CIV + " 条）");
            }
            long partnerId = (to.getOwnerCivId() > 0 && to.getOwnerCivId() != pid) ? to.getOwnerCivId() : 0L;
            String res = to.getStrategicResource() != null ? to.getStrategicResource()
                    : (from.getStrategicResource() != null ? from.getStrategicResource() : "丝绸与粮秣");
            int val = 3 + (from.getStrategicResource() != null ? 3 : 0) + (to.getStrategicResource() != null ? 3 : 0)
                    + (partnerId > 0 ? 2 : 0)
                    + ((bridgedRegions.contains(fromRegionId) || bridgedRegions.contains(toRegionId)) ? 2 : 0);
            RouteState rs = new RouteState("TR-" + UUID.randomUUID().toString().substring(0, 6),
                    pid, fromRegionId, toRegionId, partnerId, res, val);
            routes.add(rs);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_TRADE,
                    owner.getName() + " 开辟商路：" + from.getName() + " → " + to.getName() + "（" + res + "，年价值 " + val + "）",
                    fromRegionId);
            return new RouteActionResult(true, rs.toView(world), "商路已开通，每年产生双向贸易收益");
        });
    }

    public RouteActionResult deleteRoute(String sessionId, String routeId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            RouteState rs = routes.stream().filter(r -> r.id.equals(routeId) && r.active).findFirst().orElse(null);
            if (rs == null) return new RouteActionResult(false, null, "商路不存在或已撤销");
            if (rs.ownerCivId != pid) return new RouteActionResult(false, null, "只能撤销己方开辟的商路");
            rs.active = false;
            return new RouteActionResult(true, rs.toView(world), "已撤销商路 " + routeId);
        });
    }

    public RouteActionResult raidRoute(String sessionId, String routeId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization raider = world.findCivilization(pid);
            if (raider == null || raider.getPopulation() <= 0) return new RouteActionResult(false, null, "找不到存活文明");
            RouteState rs = routes.stream().filter(r -> r.id.equals(routeId) && r.active).findFirst().orElse(null);
            if (rs == null) return new RouteActionResult(false, null, "商路不存在或已中断");
            if (rs.ownerCivId == pid) return new RouteActionResult(false, null, "不能劫掠自己的商路");
            int loot = rs.valuePerYear * 2;
            raider.addPoints(Civilization.POINT_PRODUCTION, loot);
            raider.addPoints(Civilization.POINT_FOOD, Math.max(2, loot / 2));
            Civilization victim = world.findCivilization(rs.ownerCivId);
            if (victim != null && victim.getPopulation() > 0) {
                victim.adjustRelation(pid, -15);
                raider.adjustRelation(victim.getId(), -15);
            }
            rs.lastRaidedYear = world.getYear();
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_TRADE + 5,
                    raider.getName() + " 劫掠商路 " + routeId + "，夺得资源 " + loot + " 点！", rs.toRegionId);
            return new RouteActionResult(true, rs.toView(world), "劫掠成功！掠夺工业 " + loot + " 点，关系 -15");
        });
    }

    public String strategicScarcityNote(long civId) {
        Civilization civ = world.findCivilization(civId);
        if (civ == null) return "";
        Set<String> owned = new HashSet<>();
        for (int rid : civ.getTerritory()) {
            Region r = world.getRegionMap().get(rid);
            if (r != null && r.getStrategicResource() != null) owned.add(r.getStrategicResource());
        }
        int era = civ.getEraIndex();
        List<String> lacks = new ArrayList<>();
        if (era >= 4 && !owned.contains("铁矿") && !owned.contains("煤炭")) lacks.add("铁矿/煤炭（影响重工）");
        if (era >= 7 && !owned.contains("石油") && !owned.contains("天然气")) lacks.add("石油/天然气（制约现代动力）");
        if (era >= 9 && !owned.contains("铀矿")) lacks.add("铀矿（缺乏核能战略资源）");
        if (lacks.isEmpty()) return "关键战略资源供应均衡。";
        return "稀缺预警：" + String.join("、", lacks) + "，建议通过商路或扩张获取。";
    }

    private void tickTradeRoutes(int year) {
        double policyMult = hasPolicy("FREE_TRADE") ? 1.5 : 1.0;
        for (RouteState r : routes) {
            if (!r.active) continue;
            Civilization owner = world.findCivilization(r.ownerCivId);
            if (owner == null || owner.getPopulation() <= 0) {
                r.active = false;
                continue;
            }
            double val = r.valuePerYear * policyMult;
            owner.accumulatePoints(Civilization.POINT_PRODUCTION, val * 0.4);
            owner.accumulatePoints(Civilization.POINT_CULTURE, val * 0.25);
            if ("黑土".equals(r.resource) || "香料".equals(r.resource)) {
                owner.accumulatePoints(Civilization.POINT_FOOD, val * 0.35);
            }
            if (r.partnerCivId > 0) {
                Civilization partner = world.findCivilization(r.partnerCivId);
                if (partner != null && partner.getPopulation() > 0) {
                    partner.accumulatePoints(Civilization.POINT_PRODUCTION, val * 0.2);
                    partner.accumulatePoints(Civilization.POINT_CULTURE, val * 0.15);
                    if (year > 0 && year % 5 == 0) {
                        owner.adjustRelation(partner.getId(), 1);
                        partner.adjustRelation(owner.getId(), 1);
                    }
                }
            }
        }
    }

    // ==================== #12 全球变暖 / 核冬天 / 超级工程 ====================

    public GeoState getGeoState() {
        return stateLock.withReadLock(() -> {
            Planet p = world.getPlanet();
            int idx = (int) Math.round(globalWarmingIndex);
            String note = nuclearWinterYears > 0
                    ? ("核冬天持续中（剩余 " + nuclearWinterYears + " 年），全球农业严重减产！")
                    : (idx >= 85 ? "极危：草原荒漠化风险爆发！" : (idx >= 60 ? "警示：冻土融化，气候剧变。" : "气候整体平稳。"));
            return new GeoState(true, idx, nuclearWinterYears, List.copyOf(projects),
                    List.copyOf(bridgedRegions), note,
                    p.getTemperature(), p.getHabitability(), p.getCarbonLevel(),
                    p.getClimatePhase(), p.climatePhaseLabel(),
                    p.getActiveClimateAnomaly(), p.getAnomalyYearsLeft());
        });
    }

    public void triggerNuclearWinter(int years) {
        if (years <= 0) return;
        stateLock.withWriteLock(() -> {
            nuclearWinterYears += years;
            world.getPlanet().setNuclearWinterActive(true);
            emitEvent(world.getYear(), EventType.DISASTER, 85,
                    "核冬阴云笼罩行星！预计持续 " + nuclearWinterYears + " 年，各地粮食骤减。", null);
        });
    }

    public ProjectResult buildProject(String sessionId, String projectType, int regionId, Integer targetRegionId) {
        String type = projectType == null ? "" : projectType.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization owner = world.findCivilization(pid);
            if (owner == null || owner.getPopulation() <= 0) return new ProjectResult(false, null, "找不到存活文明");
            Region r = world.getRegionMap().get(regionId);
            if (r == null || r.getOwnerCivId() != pid) return new ProjectResult(false, null, "工程选址必须是己方领土");

            return switch (type) {
                case "CANAL" -> {
                    if (targetRegionId == null || targetRegionId == regionId) {
                        yield new ProjectResult(false, null, "运河工程需要有效的目标区域");
                    }
                    Region t = world.getRegionMap().get(targetRegionId);
                    if (t == null) yield new ProjectResult(false, null, "目标区域不存在");
                    if (owner.getPoints(Civilization.POINT_PRODUCTION) < 20) {
                        yield new ProjectResult(false, null, "修筑运河需要 20 工业点");
                    }
                    boolean added = world.getRegionMap().addBidirectionalNeighbor(regionId, targetRegionId);
                    if (!added) yield new ProjectResult(false, null, "两区域已直接相邻，无需修筑运河");
                    owner.addPoints(Civilization.POINT_PRODUCTION, -20);
                    GeoProject gp = new GeoProject("GP-" + UUID.randomUUID().toString().substring(0, 6),
                            "CANAL", regionId, r.getName(), targetRegionId, t.getName(), pid, world.getYear(),
                            "运河贯通「" + r.getName() + "」↔「" + t.getName() + "」，永久建立双向邻接");
                    projects.add(gp);
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_GEO, gp.summary(), regionId);
                    yield new ProjectResult(true, gp, gp.summary());
                }
                case "GREENING" -> {
                    if (!"desert".equalsIgnoreCase(r.getTerrain())) {
                        yield new ProjectResult(false, null, "沙漠绿化工程只能建于沙漠地形区域");
                    }
                    if (owner.getPoints(Civilization.POINT_PRODUCTION) < 15) {
                        yield new ProjectResult(false, null, "沙漠绿化需要 15 工业点");
                    }
                    owner.addPoints(Civilization.POINT_PRODUCTION, -15);
                    r.setTerrain("plains");
                    GeoProject gp = new GeoProject("GP-" + UUID.randomUUID().toString().substring(0, 6),
                            "GREENING", regionId, r.getName(), null, null, pid, world.getYear(),
                            "「" + r.getName() + "」绿化成功，沙漠转为肥沃平原！");
                    projects.add(gp);
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_GEO, gp.summary(), regionId);
                    yield new ProjectResult(true, gp, gp.summary());
                }
                case "BRIDGE" -> {
                    if (bridgedRegions.contains(regionId)) {
                        yield new ProjectResult(false, null, "该区域已建有跨海大桥/铁路枢纽");
                    }
                    if (owner.getPoints(Civilization.POINT_PRODUCTION) < 15) {
                        yield new ProjectResult(false, null, "跨海大桥/铁路需要 15 工业点");
                    }
                    owner.addPoints(Civilization.POINT_PRODUCTION, -15);
                    bridgedRegions.add(regionId);
                    String extra = "";
                    if (targetRegionId != null && targetRegionId > 0 && targetRegionId != regionId
                            && world.getRegionMap().get(targetRegionId) != null) {
                        world.getRegionMap().addBidirectionalNeighbor(regionId, targetRegionId);
                        extra = "，并打通至「" + world.getRegionMap().get(targetRegionId).getName() + "」通道";
                    }
                    GeoProject gp = new GeoProject("GP-" + UUID.randomUUID().toString().substring(0, 6),
                            "BRIDGE", regionId, r.getName(), targetRegionId, null, pid, world.getYear(),
                            "「" + r.getName() + "」跨海大桥/铁路竣工" + extra + "，行军消耗减半并提升年产");
                    projects.add(gp);
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_GEO, gp.summary(), regionId);
                    yield new ProjectResult(true, gp, gp.summary());
                }
                case "REFOREST" -> {
                    String terr = r.getTerrain() == null ? "" : r.getTerrain().toLowerCase();
                    if (!Set.of("plains", "desert", "mountain", "tundra").contains(terr)) {
                        yield new ProjectResult(false, null, "生态造林仅可建于平原/沙漠/山地/苔原区域");
                    }
                    if (owner.getPoints(Civilization.POINT_PRODUCTION) < 12) {
                        yield new ProjectResult(false, null, "生态造林需要 12 工业点");
                    }
                    owner.addPoints(Civilization.POINT_PRODUCTION, -12);
                    r.setFertility(r.getFertility() + 15);
                    Planet planet = world.getPlanet();
                    planet.setCarbonLevel(planet.getCarbonLevel() - 25.0);
                    globalWarmingIndex = Math.max(0.0, globalWarmingIndex - 10.0);
                    GeoProject gp = new GeoProject("GP-" + UUID.randomUUID().toString().substring(0, 6),
                            "REFOREST", regionId, r.getName(), null, null, pid, world.getYear(),
                            "「" + r.getName() + "」完成生态造林，土壤肥力 +15，大气 CO₂ -25ppm");
                    projects.add(gp);
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_GEO, gp.summary(), regionId);
                    yield new ProjectResult(true, gp, gp.summary());
                }
                case "CLEAN_ENERGY" -> {
                    if (owner.getPoints(Civilization.POINT_PRODUCTION) < 18
                            || owner.getPoints(Civilization.POINT_SCIENCE) < 10) {
                        yield new ProjectResult(false, null, "清洁能源网需要 18 工业点与 10 科研点");
                    }
                    owner.addPoints(Civilization.POINT_PRODUCTION, -18);
                    owner.addPoints(Civilization.POINT_SCIENCE, -10);
                    Planet planet = world.getPlanet();
                    planet.setCarbonLevel(planet.getCarbonLevel() - 40.0);
                    globalWarmingIndex = Math.max(0.0, globalWarmingIndex - 18.0);
                    GeoProject gp = new GeoProject("GP-" + UUID.randomUUID().toString().substring(0, 6),
                            "CLEAN_ENERGY", regionId, r.getName(), null, null, pid, world.getYear(),
                            "「" + r.getName() + "」建成清洁能源网，大气 CO₂ -40ppm 并永久降低排放");
                    projects.add(gp);
                    syncPlanetFlagsLocked();
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_GEO, gp.summary(), regionId);
                    yield new ProjectResult(true, gp, gp.summary());
                }
                default -> new ProjectResult(false, null, "未知工程类型，可选 CANAL / GREENING / BRIDGE / REFOREST / CLEAN_ENERGY");
            };
        });
    }

    private void tickClimate(int year) {
        syncPlanetFlagsLocked();
        if (nuclearWinterYears > 0) {
            nuclearWinterYears--;
            globalWarmingIndex = Math.max(0.0, globalWarmingIndex - 2.0);
            world.getPlanet().setNuclearWinterActive(nuclearWinterYears > 0);
            for (Civilization c : world.aliveCivilizations()) {
                c.addPoints(Civilization.POINT_FOOD, -1);
            }
            if (year % 3 == 0 || nuclearWinterYears == 0) {
                emitEvent(year, EventType.DISASTER, 70,
                        nuclearWinterYears == 0 ? "核冬尘埃逐渐消散，阳光重返大地。"
                                : "核冬天导致全球农作物减产（剩余 " + nuclearWinterYears + " 年）。", null);
            }
            return;
        }
        List<Civilization> alive = world.aliveCivilizations();
        if (alive.isEmpty()) return;
        double avgTech = alive.stream().mapToInt(Civilization::getTechLevel).average().orElse(0.0);
        if (avgTech >= 2500) {
            double delta = Math.min(1.0, (avgTech - 2400) / 3000.0);
            if (hasPolicy("CLIMATE_ACCORD")) delta *= 0.5;
            globalWarmingIndex = Math.min(100.0, globalWarmingIndex + delta);
        }
        double planetWarming = ClimateSystem.warmingIndexFromPlanet(world.getPlanet());
        if (world.getPlanet().getCarbonLevel() > 280.0) {
            globalWarmingIndex = Math.max(globalWarmingIndex, planetWarming);
        }
        if (!stage60Done && globalWarmingIndex >= 60.0) {
            stage60Done = true;
            for (Region r : world.getRegionMap().all()) {
                if ("tundra".equalsIgnoreCase(r.getTerrain())) {
                    r.setTerrain("plains");
                    emitEvent(year, EventType.DISASTER, RARITY_GEO,
                            "全球变暖突破 60：「" + r.getName() + "」冻土融化演变为平原。", r.getId());
                    break;
                }
            }
        }
        if (!stage85Done && globalWarmingIndex >= 85.0) {
            stage85Done = true;
            for (Region r : world.getRegionMap().all()) {
                if ("plains".equalsIgnoreCase(r.getTerrain())) {
                    r.setTerrain("desert");
                    emitEvent(year, EventType.DISASTER, RARITY_GEO + 10,
                            "全球变暖突破 85：「" + r.getName() + "」发生荒漠化，平原退化为沙漠！", r.getId());
                    break;
                }
            }
        }
    }

    private void tickBridges() {
        for (int rid : bridgedRegions) {
            Region r = world.getRegionMap().get(rid);
            if (r == null || r.getOwnerCivId() <= 0) continue;
            Civilization owner = world.findCivilization(r.getOwnerCivId());
            if (owner != null && owner.getPopulation() > 0) {
                owner.accumulatePoints(Civilization.POINT_PRODUCTION, 0.5);
                owner.accumulatePoints(Civilization.POINT_FOOD, 0.3);
            }
        }
    }

    // ==================== #13 多回合行军补给与围城战 ====================

    public CampaignsState getCampaigns(String sessionId) {
        return stateLock.withReadLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            return new CampaignsState(true, pid, campaigns.stream().map(c -> c.toView(world)).toList());
        });
    }

    public CampaignActionResult launchCampaign(String sessionId, int fromRegionId, int targetRegionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization att = world.findCivilization(pid);
            if (att == null || att.getPopulation() <= 0) return new CampaignActionResult(false, null, "找不到存活文明");
            Region from = world.getRegionMap().get(fromRegionId);
            Region target = world.getRegionMap().get(targetRegionId);
            if (from == null || target == null) return new CampaignActionResult(false, null, "区域不存在");
            if (from.getOwnerCivId() != pid) return new CampaignActionResult(false, null, "出征起点必须是己方领土");
            if (target.getOwnerCivId() == pid) return new CampaignActionResult(false, null, "目标区域已属己方");
            if (!from.getNeighbors().contains(targetRegionId)) {
                return new CampaignActionResult(false, null, "两区域不接壤（可先修筑运河打通）");
            }
            boolean dup = campaigns.stream().anyMatch(c -> "ACTIVE".equals(c.status) && c.targetRegionId == targetRegionId && c.attackerCivId == pid);
            if (dup) {
                return new CampaignActionResult(false, null, "对该区域已有一场进行中的围城战役");
            }
            if (att.getPoints(Civilization.POINT_MILITARY) < 10 && att.totalPoints() < 10) {
                return new CampaignActionResult(false, null, "发起围城战役需要至少 10 军事点或总资源点");
            }
            if (att.getPoints(Civilization.POINT_MILITARY) >= 10) att.addPoints(Civilization.POINT_MILITARY, -10);
            else att.addPoints(Civilization.POINT_FOOD, -Math.min(att.getPoints(Civilization.POINT_FOOD), 10));
            if (target.getOwnerCivId() > 0) {
                Civilization def = world.findCivilization(target.getOwnerCivId());
                if (def != null && def.getPopulation() > 0) {
                    att.breakAlliance(def.getId());
                    def.breakAlliance(att.getId());
                    att.adjustRelation(def.getId(), -20);
                    def.adjustRelation(att.getId(), -20);
                    if (engine != null) engine.noteWar(att, def);
                }
            }
            CampaignState cs = new CampaignState("CMP-" + UUID.randomUUID().toString().substring(0, 6),
                    pid, Math.max(0L, target.getOwnerCivId()), fromRegionId, targetRegionId, world.getYear());
            campaigns.add(cs);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_WAR,
                    att.getName() + " 自「" + from.getName() + "」发起对「" + target.getName() + "」的围城战役！", targetRegionId);
            return new CampaignActionResult(true, cs.toView(world), "围城战线已建立，补给与进度将按年推进");
        });
    }

    public CampaignActionResult campaignAction(String sessionId, String campaignId, String rawAction) {
        String action = rawAction == null ? "" : rawAction.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            CampaignState cs = campaigns.stream().filter(c -> c.id.equals(campaignId)).findFirst().orElse(null);
            if (cs == null) return new CampaignActionResult(false, null, "战役不存在");
            if (!"ACTIVE".equals(cs.status)) return new CampaignActionResult(false, cs.toView(world), "该战役已结束：" + cs.status);
            if (cs.attackerCivId != pid) return new CampaignActionResult(false, cs.toView(world), "只能指挥己方发起的战役");
            Civilization att = world.findCivilization(cs.attackerCivId);
            Civilization def = cs.defenderCivId > 0 ? world.findCivilization(cs.defenderCivId) : null;
            if (att == null) return new CampaignActionResult(false, cs.toView(world), "攻击方已灭亡");

            String msg;
            switch (action) {
                case "REINFORCE" -> {
                    if (att.getPoints(Civilization.POINT_FOOD) >= 10) att.addPoints(Civilization.POINT_FOOD, -10);
                    else if (att.getPoints(Civilization.POINT_PRODUCTION) >= 10) att.addPoints(Civilization.POINT_PRODUCTION, -10);
                    else return new CampaignActionResult(false, cs.toView(world), "增援需要至少 10 农业或工业点");
                    cs.supply = Math.min(100, cs.supply + 35);
                    cs.siegeProgress = Math.min(100, cs.siegeProgress + 15);
                    msg = "增援抵达前线：补给 +35，围城进度 +15%";
                }
                case "CUT_SUPPLY" -> {
                    if (def != null && def.getPopulation() > 0) def.addPoints(Civilization.POINT_FOOD, -8);
                    cs.siegeProgress = Math.min(100, cs.siegeProgress + 12);
                    msg = "奇袭切断敌军补给线，围城进度 +12%";
                }
                case "SCORCHED_EARTH" -> {
                    if (def != null && def.getPopulation() > 0) def.addPoints(Civilization.POINT_PRODUCTION, -10);
                    att.addUnrest(3);
                    cs.siegeProgress = Math.min(100, cs.siegeProgress + 25);
                    msg = "采取焦土急攻：围城进度 +25%（本国民怨 +3）";
                }
                case "TRUCE" -> {
                    cs.status = "TRUCE";
                    if (def != null && def.getPopulation() > 0) {
                        att.adjustRelation(def.getId(), 5);
                        def.adjustRelation(att.getId(), 5);
                    }
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_WAR,
                            att.getName() + " 在「" + cs.toView(world).targetName() + "」前线达成停战撤军。", cs.targetRegionId);
                    return new CampaignActionResult(true, cs.toView(world), "已达成停战协议，撤回前线军队");
                }
                default -> {
                    return new CampaignActionResult(false, cs.toView(world), "未知行动，可选 REINFORCE/CUT_SUPPLY/SCORCHED_EARTH/TRUCE");
                }
            }
            if (cs.siegeProgress >= 100) {
                msg += "；" + completeSiege(cs, world.getYear());
            }
            return new CampaignActionResult(true, cs.toView(world), msg);
        });
    }

    private void tickCampaigns(int year) {
        for (CampaignState cs : campaigns) {
            if (!"ACTIVE".equals(cs.status)) continue;
            Civilization att = world.findCivilization(cs.attackerCivId);
            Region target = world.getRegionMap().get(cs.targetRegionId);
            if (att == null || att.getPopulation() <= 0 || target == null) {
                cs.status = "RETREATED";
                continue;
            }
            double moveCost = target.getMoveCost();
            if (bridgedRegions.contains(cs.fromRegionId) || bridgedRegions.contains(cs.targetRegionId)) {
                moveCost = Math.max(0.5, moveCost * 0.5);
            }
            if (cs.supply > 0) {
                int gain = Math.max(4, (int) Math.round(18.0 / Math.max(0.6, moveCost) - target.getDefenseBonus() * 0.15));
                cs.siegeProgress = Math.min(100, cs.siegeProgress + gain);
                cs.supply = Math.max(0, cs.supply - Math.max(4, (int) Math.round(6.0 * moveCost)));
            }
            if (cs.siegeProgress >= 100) {
                completeSiege(cs, year);
            }
        }
    }

    private String completeSiege(CampaignState cs, int year) {
        cs.status = "WON";
        Region target = world.getRegionMap().get(cs.targetRegionId);
        Civilization att = world.findCivilization(cs.attackerCivId);
        if (target == null || att == null) return "战役结束";
        int oldOwnerId = target.getOwnerCivId();
        Civilization def = null;
        if (oldOwnerId > 0 && oldOwnerId != att.getId()) {
            def = world.findCivilization(oldOwnerId);
            if (def != null) def.removeRegion(target.getId());
        }
        target.setOwnerCivId((int) att.getId());
        att.addRegion(target.getId());
        if (creationForge != null) creationForge.transferWondersInRegion(target.getId(), att.getId());
        world.exploreAround(att);
        String msg = att.getName() + " 围城破城，正式占领「" + target.getName() + "」！";
        if (def != null && def.getTerritory().isEmpty() && def.getPopulation() > 0) {
            world.extinguishCivilization(def);
            msg += " " + def.getName() + " 丧失最后一块领土，正式灭亡！";
            emitEvent(year, EventType.EXTINCTION, 85, def.getName() + " 丧失全部领土，文明灭亡。", target.getId());
        }
        emitEvent(year, EventType.PLAYER_COMMAND, RARITY_WAR + 10, msg, target.getId());
        return msg;
    }

    private long resolvePlayerCivId(String sessionId) {
        if (playerService != null) return playerService.resolveCivId(sessionId);
        List<Civilization> alive = world.aliveCivilizations();
        return alive.isEmpty() ? 1L : alive.get(0).getId();
    }

    private boolean isPlayerCivLocked(long civId) {
        if (engine != null) {
            return engine.isPlayerControlledCiv(civId);
        }
        if (playerService != null) {
            return playerService.getControlledCivIds().contains((int) civId);
        }
        return civId == 1L;
    }

    /** 供经济产点明细接口估算每年的商路与跨海大桥收益（与 tickTradeRoutes / tickBridges 完全一致）。 */
    public record TradeBonusSummary(int activeRouteCount, int bridgeCount,
            double foodPerYear, double prodPerYear, double culturePerYear) {}

    public TradeBonusSummary estimateAnnualBonus(long civId) {
        return stateLock.withReadLock(() -> {
            double policyMult = hasPolicy("FREE_TRADE") ? 1.5 : 1.0;
            int routeCount = 0;
            double food = 0.0, prod = 0.0, culture = 0.0;
            for (RouteState r : routes) {
                if (!r.active) continue;
                double val = r.valuePerYear * policyMult;
                if (r.ownerCivId == civId) {
                    routeCount++;
                    prod += val * 0.4;
                    culture += val * 0.25;
                    if ("黑土".equals(r.resource) || "香料".equals(r.resource)) {
                        food += val * 0.35;
                    }
                } else if (r.partnerCivId == civId) {
                    routeCount++;
                    prod += val * 0.2;
                    culture += val * 0.15;
                }
            }
            int bridges = 0;
            for (int rid : bridgedRegions) {
                Region region = world.getRegionMap().get(rid);
                if (region != null && region.getOwnerCivId() == civId) {
                    bridges++;
                    prod += 0.5;
                    food += 0.3;
                }
            }
            return new TradeBonusSummary(routeCount, bridges, food, prod, culture);
        });
    }

    /** 每 6 年驱动非玩家 AI 文明自主使用生态减碳工程、丝绸之路商路与多回合围城战役。 */
    private void tickAiAutonomy(int year) {
        stateLock.withWriteLock(() -> {
            List<Civilization> alive = world.aliveCivilizations();
            if (alive.isEmpty()) return;
            final int maxActions = 2;
            int actionsTaken = 0;
            int offset = (year / 6) % alive.size();
            Planet planet = world.getPlanet();
            boolean climateUrgent = planet.getCarbonLevel() >= 340.0
                    || globalWarmingIndex >= 40.0
                    || "WARMING".equals(planet.getClimatePhase())
                    || "EXTREME_HEAT".equals(planet.getClimatePhase());
            Set<String> reforestTerrains = Set.of("plains", "desert", "mountain", "tundra");

            for (int i = 0; i < alive.size() && actionsTaken < maxActions; i++) {
                Civilization civ = alive.get((offset + i) % alive.size());
                if (civ == null || civ.getPopulation() <= 0 || isPlayerCivLocked(civ.getId())) continue;
                if (civ.getTerritory().isEmpty()) continue;

                // 优先级 1：气候危机时自主建造清洁能源或生态造林
                if (climateUrgent) {
                    long cleanCount = projects.stream()
                            .filter(gp -> gp.ownerCivId() == civ.getId() && "CLEAN_ENERGY".equals(gp.type()))
                            .count();
                    long reforestCount = projects.stream()
                            .filter(gp -> gp.ownerCivId() == civ.getId() && "REFOREST".equals(gp.type()))
                            .count();
                    if (cleanCount < 2 && civ.getPoints(Civilization.POINT_PRODUCTION) >= 22
                            && civ.getPoints(Civilization.POINT_SCIENCE) >= 14) {
                        Region target = null;
                        for (int rid : civ.getTerritory()) {
                            Region r = world.getRegionMap().get(rid);
                            if (r == null) continue;
                            boolean exists = projects.stream()
                                    .anyMatch(gp -> gp.regionId() == rid && "CLEAN_ENERGY".equals(gp.type()));
                            if (!exists) { target = r; break; }
                        }
                        if (target != null) {
                            civ.addPoints(Civilization.POINT_PRODUCTION, -18);
                            civ.addPoints(Civilization.POINT_SCIENCE, -10);
                            planet.setCarbonLevel(planet.getCarbonLevel() - 40.0);
                            globalWarmingIndex = Math.max(0.0, globalWarmingIndex - 18.0);
                            GeoProject gp = new GeoProject("GP-" + UUID.randomUUID().toString().substring(0, 6),
                                    "CLEAN_ENERGY", target.getId(), target.getName(), null, null, civ.getId(), year,
                                    "「" + target.getName() + "」建成清洁能源网（" + civ.getName() + "），大气 CO₂ -40ppm");
                            projects.add(gp);
                            syncPlanetFlagsLocked();
                            emitEvent(year, EventType.AI_EVENT, 58, gp.summary(), target.getId());
                            actionsTaken++;
                            continue;
                        }
                    } else if (reforestCount < 2 && civ.getPoints(Civilization.POINT_PRODUCTION) >= 16) {
                        Region target = null;
                        for (int rid : civ.getTerritory()) {
                            Region r = world.getRegionMap().get(rid);
                            if (r == null) continue;
                            String terr = r.getTerrain() == null ? "" : r.getTerrain().toLowerCase();
                            if (!reforestTerrains.contains(terr)) continue;
                            boolean exists = projects.stream()
                                    .anyMatch(gp -> gp.ownerCivId() == civ.getId()
                                            && gp.regionId() == rid && "REFOREST".equals(gp.type()));
                            if (!exists) { target = r; break; }
                        }
                        if (target != null) {
                            civ.addPoints(Civilization.POINT_PRODUCTION, -12);
                            target.setFertility(target.getFertility() + 15);
                            planet.setCarbonLevel(planet.getCarbonLevel() - 25.0);
                            globalWarmingIndex = Math.max(0.0, globalWarmingIndex - 10.0);
                            GeoProject gp = new GeoProject("GP-" + UUID.randomUUID().toString().substring(0, 6),
                                    "REFOREST", target.getId(), target.getName(), null, null, civ.getId(), year,
                                    "「" + target.getName() + "」完成生态造林（" + civ.getName() + "），肥力 +15，CO₂ -25ppm");
                            projects.add(gp);
                            emitEvent(year, EventType.AI_EVENT, 55, gp.summary(), target.getId());
                            actionsTaken++;
                            continue;
                        }
                    }
                }

                // 优先级 2：与友好/同盟文明自主开辟丝绸之路商路
                long activeRoutes = routes.stream()
                        .filter(r -> r.active && r.ownerCivId == civ.getId()).count();
                if (activeRoutes < 2) {
                    Civilization bestPartner = null;
                    int bestScore = Integer.MIN_VALUE;
                    for (Civilization other : alive) {
                        if (other.getId() == civ.getId() || other.getTerritory().isEmpty()) continue;
                        int rel = civ.relationTo(other.getId());
                        boolean allied = civ.isAlliedWith(other.getId());
                        if (!allied && rel < 15) continue;
                        int score = rel + (allied ? 40 : 0)
                                + (Civilization.PERSONALITY_MERCHANT.equals(other.getPersonality())
                                || Civilization.PERSONALITY_PACIFIST.equals(other.getPersonality()) ? 25 : 0);
                        if (score > bestScore) {
                            bestScore = score;
                            bestPartner = other;
                        }
                    }
                    if (bestPartner != null) {
                        Region from = pickResourceRegion(civ.getTerritory());
                        Region to = pickResourceRegion(bestPartner.getTerritory());
                        if (from != null && to != null && from.getId() != to.getId()) {
                            int toId = to.getId();
                            boolean dup = routes.stream().anyMatch(
                                    r -> r.active && r.ownerCivId == civ.getId() && r.toRegionId == toId);
                            if (!dup) {
                                String res = to.getStrategicResource() != null ? to.getStrategicResource()
                                        : (from.getStrategicResource() != null ? from.getStrategicResource() : "丝绸与粮秣");
                                int val = 3 + (from.getStrategicResource() != null ? 3 : 0)
                                        + (to.getStrategicResource() != null ? 3 : 0)
                                        + 2
                                        + ((bridgedRegions.contains(from.getId()) || bridgedRegions.contains(toId)) ? 2 : 0);
                                RouteState rs = new RouteState("TR-" + UUID.randomUUID().toString().substring(0, 6),
                                        civ.getId(), from.getId(), toId, bestPartner.getId(), res, val);
                                routes.add(rs);
                                emitEvent(year, EventType.AI_EVENT, 52,
                                        civ.getName() + " 开辟跨国商路：" + from.getName() + " → " + to.getName()
                                                + "（" + res + "，年价值 " + val + "）", from.getId());
                                actionsTaken++;
                                continue;
                            }
                        }
                    }
                }

                // 优先级 3：好战/扩张性格或周期性对敌对邻国发起多回合围城战役
                boolean hasActiveCampaign = campaigns.stream()
                        .anyMatch(c -> "ACTIVE".equals(c.status) && c.attackerCivId == civ.getId());
                if (!hasActiveCampaign && civ.getPoints(Civilization.POINT_MILITARY) >= 15) {
                    boolean aggressive = Civilization.PERSONALITY_WARMONGER.equals(civ.getPersonality())
                            || Civilization.PERSONALITY_EXPANSIONIST.equals(civ.getPersonality())
                            || (year % 12 == 0);
                    if (aggressive) {
                        Region fromFound = null;
                        Region targetFound = null;
                        Civilization defFound = null;
                        for (int rid : civ.getTerritory()) {
                            Region from = world.getRegionMap().get(rid);
                            if (from == null) continue;
                            for (int nid : from.getNeighbors()) {
                                Region nbr = world.getRegionMap().get(nid);
                                if (nbr == null || nbr.getOwnerCivId() <= 0 || nbr.getOwnerCivId() == civ.getId()) {
                                    continue;
                                }
                                long defId = nbr.getOwnerCivId();
                                if (civ.isAlliedWith(defId) || civ.relationTo(defId) > -35) continue;
                                Civilization def = world.findCivilization(defId);
                                if (def == null || def.getPopulation() <= 0) continue;
                                fromFound = from;
                                targetFound = nbr;
                                defFound = def;
                                break;
                            }
                            if (targetFound != null) break;
                        }
                        if (targetFound != null) {
                            civ.addPoints(Civilization.POINT_MILITARY, -10);
                            civ.adjustRelation(defFound.getId(), -10);
                            defFound.adjustRelation(civ.getId(), -10);
                            if (engine != null) engine.noteWar(civ, defFound);
                            CampaignState cs = new CampaignState("CMP-" + UUID.randomUUID().toString().substring(0, 6),
                                    civ.getId(), defFound.getId(), fromFound.getId(), targetFound.getId(), year);
                            campaigns.add(cs);
                            emitEvent(year, EventType.WAR, 68,
                                    civ.getName() + " 自「" + fromFound.getName() + "」向「" + targetFound.getName() + "」发起围城战役！",
                                    targetFound.getId());
                            actionsTaken++;
                        }
                    }
                }
            }
        });
    }

    /** 供国家执政台（如最后通牒遭拒）发起系统围城战役，不额外扣除玩家点数。 */
    public boolean launchSystemCampaign(long attackerCivId, int fromRegionId, int targetRegionId) {
        return stateLock.withWriteLock(() -> {
            Civilization att = world.findCivilization(attackerCivId);
            Region from = world.getRegionMap().get(fromRegionId);
            Region target = world.getRegionMap().get(targetRegionId);
            if (att == null || att.getPopulation() <= 0 || from == null || target == null) return false;
            if (from.getOwnerCivId() != attackerCivId || target.getOwnerCivId() == attackerCivId) return false;
            if (!from.getNeighbors().contains(targetRegionId)) return false;
            boolean dup = campaigns.stream().anyMatch(c -> "ACTIVE".equals(c.status)
                    && c.attackerCivId == attackerCivId && c.targetRegionId == targetRegionId);
            if (dup) return false;
            if (target.getOwnerCivId() > 0) {
                Civilization def = world.findCivilization(target.getOwnerCivId());
                if (def != null && def.getPopulation() > 0) {
                    att.breakAlliance(def.getId());
                    def.breakAlliance(att.getId());
                    att.adjustRelation(def.getId(), -20);
                    def.adjustRelation(att.getId(), -20);
                    if (engine != null) engine.noteWar(att, def);
                }
            }
            CampaignState cs = new CampaignState("CMP-" + UUID.randomUUID().toString().substring(0, 6),
                    attackerCivId, Math.max(0L, target.getOwnerCivId()), fromRegionId, targetRegionId, world.getYear());
            campaigns.add(cs);
            emitEvent(world.getYear(), EventType.WAR, RARITY_WAR,
                    att.getName() + " 自「" + from.getName() + "」向「" + target.getName() + "」发起围城战役！", targetRegionId);
            return true;
        });
    }

    /** 代理人战争军售支援：推进受益方对宿敌的围城进度，同时削弱宿敌攻势补给。 */
    public int boostProxyCampaign(long beneficiaryCivId, long rivalCivId) {
        return stateLock.withWriteLock(() -> {
            int impacted = 0;
            List<CampaignState> completed = new ArrayList<>();
            for (CampaignState cs : campaigns) {
                if (!"ACTIVE".equals(cs.status)) continue;
                if (cs.attackerCivId == beneficiaryCivId && cs.defenderCivId == rivalCivId) {
                    cs.siegeProgress = Math.min(100, cs.siegeProgress + 20);
                    cs.supply = Math.min(100, cs.supply + 20);
                    if (cs.siegeProgress >= 100) completed.add(cs);
                    impacted++;
                } else if (cs.attackerCivId == rivalCivId && cs.defenderCivId == beneficiaryCivId) {
                    cs.supply = Math.max(0, cs.supply - 25);
                    cs.siegeProgress = Math.max(0, cs.siegeProgress - 12);
                    impacted++;
                }
            }
            for (CampaignState cs : completed) {
                if ("ACTIVE".equals(cs.status)) {
                    completeSiege(cs, world.getYear());
                }
            }
            return impacted;
        });
    }

    /** 返回当前所有存在进行中围城战役的双方文明 ID（去重、升序）。 */
    public List<long[]> activeWarPairs() {
        return stateLock.withReadLock(() -> {
            Set<String> seen = new HashSet<>();
            List<long[]> pairs = new ArrayList<>();
            for (CampaignState cs : campaigns) {
                if (!"ACTIVE".equals(cs.status)) continue;
                if (cs.attackerCivId <= 0 || cs.defenderCivId <= 0 || cs.attackerCivId == cs.defenderCivId) continue;
                long a = Math.min(cs.attackerCivId, cs.defenderCivId);
                long b = Math.max(cs.attackerCivId, cs.defenderCivId);
                String key = a + ":" + b;
                if (seen.add(key)) pairs.add(new long[]{a, b});
            }
            return pairs;
        });
    }

    /** 斡旋或强压停火：将两国之间所有进行中的围城战役置为 TRUCE，返回中止数量。 */
    public int ceasefireBetween(long civA, long civB) {
        return stateLock.withWriteLock(() -> {
            int halted = 0;
            for (CampaignState cs : campaigns) {
                if (!"ACTIVE".equals(cs.status)) continue;
                boolean match = (cs.attackerCivId == civA && cs.defenderCivId == civB)
                        || (cs.attackerCivId == civB && cs.defenderCivId == civA);
                if (match) {
                    cs.status = "TRUCE";
                    halted++;
                }
            }
            return halted;
        });
    }

    private Region pickResourceRegion(List<Integer> territory) {
        Region fallback = null;
        for (int rid : territory) {
            Region r = world.getRegionMap().get(rid);
            if (r == null) continue;
            if (fallback == null) fallback = r;
            if (r.getStrategicResource() != null) return r;
        }
        return fallback;
    }

    private void emitEvent(int year, EventType type, int rarity, String message, Integer regionId) {
        worldMapper.insertEvent(new GameEvent(year, type, message, rarity));
    }
}
