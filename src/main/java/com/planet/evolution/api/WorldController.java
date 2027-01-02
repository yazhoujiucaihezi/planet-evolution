package com.planet.evolution.api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.dto.RegionView;
import com.planet.evolution.dto.WorldStateResponse;
import com.planet.evolution.gameplay.BlocAndIntelService;
import com.planet.evolution.gameplay.GovernanceService;
import com.planet.evolution.gameplay.MacroEconomyService;
import com.planet.evolution.gameplay.PublicOpinionMediaService;
import com.planet.evolution.gameplay.MilitaryDoctrineService;
import com.planet.evolution.gameplay.StateOfUnionService;
import com.planet.evolution.gameplay.SecurityCouncilService;
import com.planet.evolution.gameplay.SpaceAgencyService;
import com.planet.evolution.gameplay.CyberFinanceService;
import com.planet.evolution.gameplay.RegionalGovernanceService;
import com.planet.evolution.gameplay.StrategicProgramService;
import com.planet.evolution.gameplay.TradeGeoWarService;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.ClimateZone;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Player;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.TerrainType;
import com.planet.evolution.model.World;
import com.planet.evolution.service.ClockService;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.service.SaveService;
import com.planet.evolution.service.VoteService;
import com.planet.evolution.service.WorldService;
import com.planet.evolution.simulation.ClimateSystem;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.EvolutionEngine;
import com.planet.evolution.simulation.GameEvent;
import com.planet.evolution.simulation.TechTree;
import com.planet.evolution.simulation.TerrainCalculator;

/** 世界状态、玩家、投票、地形、科技树与时间控制接口。 */
@RestController
@RequestMapping("/api/world")
public class WorldController {

    private static final int MAX_YEARS = 10000, MAX_SPEED = 100;
    private static final int DEFAULT_MAJOR_YEARS = 5000, MAX_MAJOR_YEARS = 50000;
    private static final int SKIP_ERA_MAX_STEPS = 5, MAX_CIV_ID_SCAN = 10000;
    private static final long PLAYER_CIV_ID = 1L;
    private static final String SESSION_EXPIRED_MESSAGE = "登录已失效，请刷新页面重新加入";
    private static final int RARITY_PEACEFUL = 50;

    private final WorldService worldService;
    private final ClockService clockService;
    private final World world;
    private final EvolutionEngine engine;
    private final SaveService saveService;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;
    private final VoteService voteService;
    private final WorldStateLock stateLock;
    @Autowired(required = false)
    private TradeGeoWarService tradeGeoWarService;
    @Autowired(required = false)
    private GovernanceService governanceService;
    @Autowired(required = false)
    private BlocAndIntelService blocAndIntelService;
    @Autowired(required = false)
    private MacroEconomyService macroEconomyService;
    @Autowired(required = false)
    private StrategicProgramService strategicProgramService;
    @Autowired(required = false)
    private RegionalGovernanceService regionalGovernanceService;
    @Autowired(required = false)
    private PublicOpinionMediaService publicOpinionMediaService;
    @Autowired(required = false)
    private MilitaryDoctrineService militaryDoctrineService;
    @Autowired(required = false)
    private StateOfUnionService stateOfUnionService;
    @Autowired(required = false)
    private SecurityCouncilService securityCouncilService;
    @Autowired(required = false)
    private SpaceAgencyService spaceAgencyService;
    @Autowired(required = false)
    private CyberFinanceService cyberFinanceService;

    public void setTradeGeoWarService(TradeGeoWarService tradeGeoWarService) {
        this.tradeGeoWarService = tradeGeoWarService;
    }

    public void setGovernanceService(GovernanceService governanceService) {
        this.governanceService = governanceService;
    }

    public void setBlocAndIntelService(BlocAndIntelService blocAndIntelService) {
        this.blocAndIntelService = blocAndIntelService;
    }

    public void setMacroEconomyService(MacroEconomyService macroEconomyService) {
        this.macroEconomyService = macroEconomyService;
    }

    public void setStrategicProgramService(StrategicProgramService strategicProgramService) {
        this.strategicProgramService = strategicProgramService;
    }

    public void setRegionalGovernanceService(RegionalGovernanceService regionalGovernanceService) {
        this.regionalGovernanceService = regionalGovernanceService;
    }

    public void setPublicOpinionMediaService(PublicOpinionMediaService publicOpinionMediaService) {
        this.publicOpinionMediaService = publicOpinionMediaService;
    }

    public void setMilitaryDoctrineService(MilitaryDoctrineService militaryDoctrineService) {
        this.militaryDoctrineService = militaryDoctrineService;
    }

    public void setStateOfUnionService(StateOfUnionService stateOfUnionService) {
        this.stateOfUnionService = stateOfUnionService;
    }

    public void setSecurityCouncilService(SecurityCouncilService securityCouncilService) {
        this.securityCouncilService = securityCouncilService;
    }

    public void setSpaceAgencyService(SpaceAgencyService spaceAgencyService) {
        this.spaceAgencyService = spaceAgencyService;
    }

    public void setCyberFinanceService(CyberFinanceService cyberFinanceService) {
        this.cyberFinanceService = cyberFinanceService;
    }

    public WorldController(WorldService worldService, ClockService clockService, World world,
            EvolutionEngine engine, SaveService saveService, WorldMapper worldMapper,
            PlayerService playerService, VoteService voteService, WorldStateLock stateLock) {
        this.worldService = worldService;
        this.clockService = clockService;
        this.world = world;
        this.engine = engine;
        this.saveService = saveService;
        this.worldMapper = worldMapper;
        this.playerService = playerService;
        this.voteService = voteService;
        this.stateLock = stateLock;
    }

    @GetMapping
    public WorldStateResponse getWorld(@RequestParam(required = false) String sessionId) {
        return stateLock.withReadLock(() -> {
            Planet p = world.getPlanet();
            List<WorldStateResponse.CivilizationView> civViews = new ArrayList<>();
            long population = 0;
            int techTotal = 0;
            for (Civilization c : world.getCivilizations()) {
                population += c.getPopulation();
                techTotal += c.getTechLevel();
                civViews.add(new WorldStateResponse.CivilizationView(
                        c.getId(), c.getName(), c.getFoundedYear(), c.getPopulation(), c.getTechLevel()));
            }
            WorldStateResponse.WorldState state = new WorldStateResponse.WorldState(
                    world.getYear(), p.getName(), p.getTemperature(), p.getHabitability(),
                    engine.getFood(), engine.getResources(), population, techTotal,
                    world.aliveCivilizationCount(), world.extinctCivilizationCount(), engine.currentEra(),
                    p.getCarbonLevel(), p.getClimatePhase(), p.climatePhaseLabel(),
                    p.getActiveClimateAnomaly(), p.getAnomalyYearsLeft());
            Civilization player = playerCivilization(sessionId);
            WorldStateResponse.Pillars pillars = (player != null && player.getPopulation() > 0)
                    ? new WorldStateResponse.Pillars(player.getScience(), player.getWelfare(), player.getResource(), player.getMilitary())
                    : null;
            WorldStateResponse.PlayerView playerView = player == null ? null
                    : new WorldStateResponse.PlayerView(player.getId(), player.getName(), player.getFoundedYear(),
                            player.getPopulation(), player.getTechLevel(), player.currentEra(), player.getEraIndex(),
                            player.pointMap(), indicatorsOf(player));
            return new WorldStateResponse(state, clockService.currentSpeed(), clockService.isPaused(), pillars,
                    playerView, engine.isGameOver(), engine.getGameOverReason(), civViews,
                    EvolutionEngine.GAME_MAX_YEAR, engine.isEndlessMode());
        });
    }

    private Civilization playerCivilization(String sessionId) {
        int civId = playerService != null ? playerService.resolveCivId(sessionId) : (int) PLAYER_CIV_ID;
        return civId <= 0 ? null : world.findCivilization(civId);
    }

    private static Map<String, Integer> indicatorsOf(Civilization c) {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("unrest", c.getUnrest());
        m.put("culture", c.getCulture());
        m.put("prestige", c.getPrestige());
        m.put("tension", c.getTension());
        m.put("credibility", c.getCredibility());
        return m;
    }

    private String ownerNameOf(int ownerId) {
        if (ownerId == Region.UNOWNED) return null;
        Civilization owner = world.findCivilization(ownerId);
        return owner == null ? null : owner.getName();
    }

    // ==================== 玩家接口 ====================

    @PostMapping("/player/join")
    public JoinResult join(@RequestBody(required = false) JoinRequest request) {
        return stateLock.withWriteLock(() -> {
            String name = (request == null || request.name() == null) ? "匿名" : request.name();
            Player player = playerService.join(name);
            int candidate = playerService.peekReconnectCivId(name);
            if (candidate > 0) {
                Civilization prev = world.findCivilization(candidate);
                if (prev == null || prev.getPopulation() <= 0 || playerService.isControlledByOther(candidate, player.getSessionId())) {
                    candidate = 0;
                }
            }
            if (candidate == 0) candidate = allocateCivId(player.getSessionId());
            Civilization assigned = candidate == 0 ? null : world.findCivilization(candidate);
            boolean valid = assigned != null && assigned.getPopulation() > 0;
            int civId = valid ? candidate : 0;
            player.setControlledCivId(civId);
            if (valid) playerService.rememberCivBinding(name, civId);
            return new JoinResult(player.getSessionId(), civId, valid ? assigned.getName() : null, world.aliveCivilizationCount());
        });
    }

    @PostMapping("/heartbeat")
    public HeartbeatResult heartbeat(@RequestBody(required = false) HeartbeatRequest request) {
        String sid = request == null ? null : request.sessionId();
        if (sid == null || sid.isBlank()) return new HeartbeatResult(false, null, 0);
        Player player = playerService.reconnectBySession(sid);
        return player == null ? new HeartbeatResult(false, sid, 0) : new HeartbeatResult(true, sid, player.getControlledCivId());
    }

    private int allocateCivId(String sessionId) {
        for (Civilization c : world.aliveCivilizations()) {
            int cid = (int) c.getId();
            if (!playerService.isControlledByOther(cid, sessionId)) {
                return cid;
            }
        }
        return 0;
    }

    @PostMapping("/player/choose-civ")
    public ApiResult chooseCiv(@RequestBody(required = false) ChooseCivRequest request,
            @RequestParam(required = false) String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return new ApiResult(false, SESSION_EXPIRED_MESSAGE);
        return stateLock.withWriteLock(() -> {
            playerService.touch(sessionId);
            Player player = playerService.get(sessionId);
            if (player == null) return new ApiResult(false, SESSION_EXPIRED_MESSAGE);
            if (request == null || request.civId() <= 0) return new ApiResult(false, "请提供 civId");
            Civilization target = world.findCivilization(request.civId());
            if (target == null) return new ApiResult(false, "文明 " + request.civId() + " 不存在");
            if (target.getPopulation() <= 0) return new ApiResult(false, "文明 " + request.civId() + " 已灭亡，无法切换");
            player.setControlledCivId(request.civId());
            playerService.rememberCivBinding(player.getName(), request.civId());
            return new ApiResult(true, "已切换到文明 " + request.civId());
        });
    }

    @GetMapping("/player/list")
    public List<PlayerInfo> listPlayers() {
        return stateLock.withReadLock(() -> {
            List<PlayerInfo> result = new ArrayList<>();
            for (Player p : playerService.listOnline()) {
                Civilization c = world.findCivilization(p.getControlledCivId());
                result.add(new PlayerInfo(p.getSessionId(), p.getName(), p.getControlledCivId(), c == null ? null : c.getName()));
            }
            return result;
        });
    }

    // ==================== 同步与投票 ====================

    @GetMapping("/sync")
    public SyncResult sync(@RequestParam(required = false) Long since,
            @RequestParam(required = false) String sessionId) {
        return stateLock.withReadLock(() -> {
            boolean loggedIn = sessionId != null && !sessionId.isBlank();
            boolean sessionValid = !loggedIn || playerService.get(sessionId) != null;
            if (loggedIn) playerService.touch(sessionId);
            Map<Integer, Integer> owners = new LinkedHashMap<>();
            for (Region r : world.getRegionMap().all()) owners.put(r.getId(), r.getOwnerCivId());
            return new SyncResult(System.currentTimeMillis(), world.getYear(), engine.isGameOver(),
                    worldMapper.selectEvents().size(), playerService.listOnline().size(), owners, sessionValid);
        });
    }

    @PostMapping("/vote/propose")
    public VoteResult propose(@RequestBody(required = false) ProposeRequest request,
            @RequestParam(required = false) String sessionId) {
        if (!validSession(sessionId)) return new VoteResult(false, SESSION_EXPIRED_MESSAGE, null);
        playerService.touch(sessionId);
        if (request == null) return new VoteResult(false, "请提供请求体", null);
        VoteService.ProposeResult res = voteService.propose(request.type(), request.targetEraIndex(), sessionId);
        return switch (res.outcome()) {
            case EXECUTED -> new VoteResult(true, res.message(), null);
            case FAILED, BUSY -> new VoteResult(false, res.message(), null);
            default -> new VoteResult(true, res.message(), voteService.status());
        };
    }

    @PostMapping("/vote/agree")
    public VoteResult agree(@RequestParam(required = false) String sessionId) {
        if (!validSession(sessionId)) return new VoteResult(false, SESSION_EXPIRED_MESSAGE, null);
        playerService.touch(sessionId);
        if (!voteService.hasVote()) return new VoteResult(false, "当前没有投票", null);
        boolean passed = voteService.agree(sessionId);
        return new VoteResult(true, passed ? "投票通过！" : "已同意", voteService.status());
    }

    @GetMapping("/vote/status")
    public VoteService.VoteStatus voteStatus() { return voteService.status(); }

    private boolean validSession(String sid) {
        return sid != null && !sid.isBlank() && playerService.get(sid) != null;
    }

    // ==================== 事件 / 地形 / 区域 ====================

    @GetMapping("/events")
    public List<GameEvent> getEvents(@RequestParam(required = false) Long afterId,
            @RequestParam(required = false) Integer limit) {
        if (afterId == null && limit == null) return worldService.listEvents();
        int effectiveLimit = (limit == null || limit <= 0) ? 100 : Math.min(500, limit);
        return worldMapper.selectEventsAfter(afterId, effectiveLimit);
    }

    @GetMapping("/terrains")
    public List<TerrainTypeView> getTerrains() {
        List<TerrainTypeView> result = new ArrayList<>();
        for (TerrainType t : TerrainType.values()) {
            result.add(new TerrainTypeView(t.getId(), t.getLabel(), t.getFoodYield(), t.getProductionYield(),
                    t.getScienceYield(), t.getDefenseBonus(), t.getMoveCost(), t.getHabitability(), t.getDescription()));
        }
        return result;
    }

    @GetMapping("/climates")
    public List<ClimateZoneView> getClimates() {
        List<ClimateZoneView> result = new ArrayList<>();
        for (ClimateZone c : ClimateZone.values()) {
            result.add(new ClimateZoneView(c.getId(), c.getLabel(), c.getBaseTemp(), c.getBaseRainfall(),
                    c.getFoodMod(), c.getProdMod(), c.getSciMod(), c.getBaseMoveAttrition(),
                    c.getHabitabilityMod(), c.getColorHex(), c.getDescription()));
        }
        return result;
    }

    @GetMapping("/regions")
    public List<RegionView> getRegions(@RequestParam(required = false) String sessionId) {
        return stateLock.withReadLock(() -> {
            Civilization viewer = playerCivilization(sessionId);
            Set<Integer> visible = viewer == null ? Set.of() : world.visibleRegionsFor(viewer);
            double globalTemp = world.getPlanet().getTemperature();
            List<RegionView> views = new ArrayList<>();
            for (Region r : world.getRegionMap().all()) {
                int ownerId = r.getOwnerCivId();
                Civilization owner = ownerId == Region.UNOWNED ? null : world.findCivilization(ownerId);
                boolean isCap = owner != null && !owner.getTerritory().isEmpty() && owner.getTerritory().get(0) == r.getId();
                long suzerainId = (governanceService != null && ownerId > 0) ? governanceService.getSuzerainId(ownerId) : 0L;
                String blocId = (blocAndIntelService != null && ownerId > 0) ? blocAndIntelService.getBlocIdOf(ownerId) : "";
                String blocName = (blocAndIntelService != null && ownerId > 0) ? blocAndIntelService.getBlocNameOf(ownerId) : "";
                views.add(new RegionView(r.getId(), r.getName(), ownerId, ownerNameOf(ownerId),
                        visible.contains(r.getId()), r.getTerrain(), r.getTerrainLabel(),
                        r.getFoodYield(), r.getProductionYield(), r.getScienceYield(),
                        r.getDefenseBonus(), r.getMoveCost(), r.getHabitability(),
                        r.getElevation(), r.getFertility(), r.getStrategicResource(),
                        new ArrayList<>(r.getNeighbors()),
                        r.getClimateCode(), r.getClimateLabel(),
                        r.effectiveTemperature(globalTemp), r.effectiveRainfall(globalTemp),
                        r.climateFoodMultiplier(globalTemp), r.climateMoveAttrition(globalTemp),
                        r.getFortBonus(), r.getInfraLevel(), isCap, suzerainId, blocId, blocName));
            }
            return views;
        });
    }

    @GetMapping("/regions/{id}/detail")
    public RegionDetail getRegionDetail(@PathVariable int id, @RequestParam(required = false) String sessionId) {
        return stateLock.withReadLock(() -> {
            Region r = world.getRegionMap().get(id);
            if (r == null) return null;
            Civilization viewer = playerCivilization(sessionId);
            boolean explored = viewer != null && world.visibleRegionsFor(viewer).contains(r.getId());
            List<String> neighbors = new ArrayList<>();
            for (int nid : r.getNeighbors()) {
                Region n = world.getRegionMap().get(nid);
                if (n != null) neighbors.add(n.getName());
            }
            if (!explored) {
                return new RegionDetail(r.getId(), r.getName(), Region.UNOWNED, "未知",
                        neighbors, false, null, List.of(), Map.of());
            }
            int ownerId = r.getOwnerCivId();
            Civilization owner = ownerId == Region.UNOWNED ? null : world.findCivilization(ownerId);
            CivStats stats = owner == null ? null
                    : new CivStats(owner.getPopulation(), owner.getTechLevel(), owner.getTerritory().size());
            List<EventView> recent = new ArrayList<>();
            for (GameEvent e : worldMapper.selectEventsForRegion(r.getId(), r.getName(), 10)) {
                recent.add(new EventView(e.year(), e.type().name(), e.description()));
            }
            Map<String, Object> td = new LinkedHashMap<>();
            td.put("terrain", r.getTerrain());
            td.put("terrainLabel", r.getTerrainLabel());
            td.put("foodYield", r.getFoodYield());
            td.put("productionYield", r.getProductionYield());
            td.put("scienceYield", r.getScienceYield());
            td.put("defenseBonus", r.getDefenseBonus());
            td.put("fortBonus", r.getFortBonus());
            td.put("infraLevel", r.getInfraLevel());
            td.put("moveCost", r.getMoveCost());
            td.put("habitability", r.getHabitability());
            td.put("elevation", r.getElevation());
            td.put("fertility", r.getFertility());
            td.put("strategicResource", r.getStrategicResource());
            td.put("summary", r.tacticalSummary());
            double globalTemp = world.getPlanet().getTemperature();
            td.put("climate", r.getClimateCode());
            td.put("climateLabel", r.getClimateLabel());
            td.put("localTemp", r.effectiveTemperature(globalTemp));
            td.put("rainfall", r.effectiveRainfall(globalTemp));
            td.put("climateFoodMult", r.climateFoodMultiplier(globalTemp));
            td.put("climateHabMult", r.climateHabitabilityMultiplier(globalTemp));
            td.put("climateAttrition", r.climateMoveAttrition(globalTemp));
            td.put("climateColor", r.getClimateZone().getColorHex());
            td.put("climateSummary", r.climateSummary(globalTemp));
            return new RegionDetail(r.getId(), r.getName(), ownerId, owner == null ? null : owner.getName(),
                    neighbors, explored, stats, recent, td);
        });
    }

    /** 列强综合国力与外交姿态排行榜。 */
    @GetMapping("/ledger")
    public LedgerResponse getLedger(@RequestParam(required = false) String sessionId) {
        return stateLock.withReadLock(() -> {
            Civilization player = playerCivilization(sessionId);
            long pid = player == null ? -1L : player.getId();
            List<CivLedgerEntry> raw = new ArrayList<>();
            for (Civilization c : world.aliveCivilizations()) {
                long powerScore = Math.round(
                        c.getPopulation() / 200.0
                                + c.getTechLevel() * 2.5
                                + c.getTerritory().size() * 600.0
                                + c.getPrestige() * 12.0
                                + c.getCredibility() * 8.0);
                boolean isSelf = c.getId() == pid;
                boolean allied = !isSelf && player != null && player.isAlliedWith(c.getId());
                int rel = isSelf ? 100 : (player == null ? 0 : player.relationTo(c.getId()));
                String stance = isSelf ? "self"
                        : (allied ? "allied"
                        : (rel <= -30 ? "hostile"
                        : (rel >= 25 ? "friendly" : "neutral")));
                Integer capitalId = c.getTerritory().isEmpty() ? null : c.getTerritory().get(0);
                long suzerainId = governanceService != null ? governanceService.getSuzerainId(c.getId()) : 0L;
                String regimeLabel = governanceService != null ? governanceService.getRegimeLabel(c.getId()) : "议会共和制";
                String blocName = blocAndIntelService != null ? blocAndIntelService.getBlocNameOf(c.getId()) : "";
                raw.add(new CivLedgerEntry(0, c.getId(), c.getName(), c.personalityLabel(),
                        c.currentEra(), c.getEraIndex(), c.getPopulation(), c.getTechLevel(),
                        c.getTerritory().size(), c.getCredibility(), c.getPrestige(), c.getCulture(),
                        powerScore, rel, allied, stance, capitalId, suzerainId, regimeLabel, blocName));
            }
            raw.sort((a, b) -> Long.compare(b.powerScore(), a.powerScore()));
            List<CivLedgerEntry> ranked = new ArrayList<>(raw.size());
            for (int i = 0; i < raw.size(); i++) {
                CivLedgerEntry e = raw.get(i);
                ranked.add(new CivLedgerEntry(i + 1, e.civId(), e.name(), e.personality(),
                        e.era(), e.eraIndex(), e.population(), e.techLevel(), e.territoryCount(),
                        e.credibility(), e.prestige(), e.culture(), e.powerScore(),
                        e.relation(), e.allied(), e.stance(), e.capitalRegionId(), e.suzerainCivId(),
                        e.regimeLabel(), e.blocName()));
            }
            return new LedgerResponse(world.getYear(), pid, ranked);
        });
    }

    /** 帝国年度产点明细（精确拆解基础值、地形、气候、破坏、文明倍率与商路/大桥收益）。 */
    @GetMapping("/economy")
    public EconomyResponse getEconomy(@RequestParam(required = false) String sessionId) {
        return stateLock.withReadLock(() -> {
            Planet p = world.getPlanet();
            Civilization civ = playerCivilization(sessionId);
            if (civ == null || civ.getPopulation() <= 0) {
                return new EconomyResponse(false, world.getYear(), -1L, "", 0, 0,
                        round2(p.getTemperature()), p.climatePhaseLabel(),
                        0, 0, 0, 1.0, 1.0, 0, 0, List.of(), "", List.of());
            }
            TerrainCalculator.TerrainStats terrain = TerrainCalculator.terrainStatsOf(world, civ);
            ClimateSystem.ClimateStats climate = ClimateSystem.climateStatsOf(world, civ);
            double territory = civ.getTerritory().size();
            double population = civ.getPopulation();
            double tech = civ.getTechLevel();
            double sab = engine != null ? engine.sabotageFactorOf(civ) : 1.0;
            double tFood = TerrainCalculator.yieldMultiplier(terrain.avgFood());
            double tProd = TerrainCalculator.yieldMultiplier(terrain.avgProduction());
            double tSci = TerrainCalculator.yieldMultiplier(terrain.avgScience());
            TradeGeoWarService.TradeBonusSummary trade = tradeGeoWarService != null
                    ? tradeGeoWarService.estimateAnnualBonus(civ.getId())
                    : new TradeGeoWarService.TradeBonusSummary(0, 0, 0, 0, 0);
            GovernanceService.GovBonusSummary gov = governanceService != null
                    ? governanceService.estimateAnnualBonus(civ.getId())
                    : GovernanceService.GovBonusSummary.ZERO;
            BlocAndIntelService.BlocBonusSummary bloc = blocAndIntelService != null
                    ? blocAndIntelService.estimateAnnualBonus(civ.getId())
                    : BlocAndIntelService.BlocBonusSummary.ZERO;
            StrategicProgramService.ProgramBonusSummary prog = strategicProgramService != null
                    ? strategicProgramService.estimateAnnualBonus(civ.getId())
                    : StrategicProgramService.ProgramBonusSummary.ZERO;
            RegionalGovernanceService.RegionalBonusSummary regB = regionalGovernanceService != null
                    ? regionalGovernanceService.estimateAnnualBonus(civ.getId())
                    : RegionalGovernanceService.RegionalBonusSummary.ZERO;
            PublicOpinionMediaService.MediaBonusSummary mediaB = publicOpinionMediaService != null
                    ? publicOpinionMediaService.estimateAnnualBonus(civ.getId())
                    : PublicOpinionMediaService.MediaBonusSummary.ZERO;
            MilitaryDoctrineService.MilitaryBonusSummary milB = militaryDoctrineService != null
                    ? militaryDoctrineService.estimateAnnualBonus(civ.getId())
                    : MilitaryDoctrineService.MilitaryBonusSummary.ZERO;
            StateOfUnionService.SotuBonusSummary sotuB = stateOfUnionService != null
                    ? stateOfUnionService.estimateAnnualBonus(civ.getId())
                    : StateOfUnionService.SotuBonusSummary.ZERO;
            SecurityCouncilService.CouncilBonusSummary councilB = securityCouncilService != null
                    ? securityCouncilService.estimateAnnualBonus(civ.getId())
                    : SecurityCouncilService.CouncilBonusSummary.ZERO;
            SpaceAgencyService.SpaceBonusSummary spaceB = spaceAgencyService != null
                    ? spaceAgencyService.estimateAnnualBonus(civ.getId())
                    : SpaceAgencyService.SpaceBonusSummary.ZERO;
            CyberFinanceService.CyberBonusSummary cyberB = cyberFinanceService != null
                    ? cyberFinanceService.estimateAnnualBonus(civ.getId())
                    : CyberFinanceService.CyberBonusSummary.ZERO;

            List<YieldRow> yields = new ArrayList<>(5);
            yields.add(buildYieldRow(civ, Civilization.POINT_FOOD,
                    territory * 3 + population / 10000.0, tFood, climate.avgFoodMult(), sab, trade.foodPerYear(), gov.foodPerYear() + bloc.foodPerYear() + prog.foodPerYear() + regB.foodPerYear() + mediaB.foodPerYear() + milB.foodPerYear() + sotuB.foodPerYear() + councilB.foodPerYear() + spaceB.foodPerYear() + cyberB.foodPerYear()));
            yields.add(buildYieldRow(civ, Civilization.POINT_PRODUCTION,
                    territory * 2 + population / 50000.0, tProd, climate.avgProdMult(), sab, trade.prodPerYear(), gov.prodPerYear() + bloc.prodPerYear() + prog.prodPerYear() + regB.prodPerYear() + mediaB.prodPerYear() + milB.prodPerYear() + sotuB.prodPerYear() + councilB.prodPerYear() + spaceB.prodPerYear() + cyberB.prodPerYear()));
            yields.add(buildYieldRow(civ, Civilization.POINT_SCIENCE,
                    population / 30000.0 + tech / 500.0, tSci, climate.avgSciMult(), sab, 0.0, gov.sciPerYear() + bloc.sciPerYear() + prog.sciPerYear() + regB.sciPerYear() + mediaB.sciPerYear() + milB.sciPerYear() + sotuB.sciPerYear() + councilB.sciPerYear() + spaceB.sciPerYear() + cyberB.sciPerYear()));
            yields.add(buildYieldRow(civ, Civilization.POINT_MILITARY,
                    territory + population / 100000.0, 1.0, 1.0, 1.0, 0.0, gov.milPerYear() + bloc.milPerYear() + prog.milPerYear() + regB.milPerYear() + mediaB.milPerYear() + milB.milPerYear() + sotuB.milPerYear() + councilB.milPerYear() + spaceB.milPerYear() + cyberB.milPerYear()));
            yields.add(buildYieldRow(civ, Civilization.POINT_CULTURE,
                    territory + civ.getPeaceYears() * 0.5, 1.0, 1.0, 1.0, trade.culturePerYear(), gov.culPerYear() + bloc.culPerYear() + prog.culPerYear() + regB.culPerYear() + mediaB.culPerYear() + milB.culPerYear() + sotuB.culPerYear() + councilB.culPerYear() + spaceB.culPerYear() + cyberB.culPerYear()));

            List<String> resources = new ArrayList<>();
            for (int rid : civ.getTerritory()) {
                Region r = world.getRegionMap().get(rid);
                if (r != null && r.getStrategicResource() != null && !resources.contains(r.getStrategicResource())) {
                    resources.add(r.getStrategicResource());
                }
            }
            String scarcity = tradeGeoWarService != null ? tradeGeoWarService.strategicScarcityNote(civ.getId()) : "";
            MacroEconomyService.EconomyHudSummary macro = macroEconomyService != null
                    ? macroEconomyService.getHudSummary(civ.getId())
                    : MacroEconomyService.EconomyHudSummary.DEFAULT;
            String regimeLabel = governanceService != null ? governanceService.getRegimeLabel(civ.getId()) : "议会共和制";
            String blocName = blocAndIntelService != null ? blocAndIntelService.getBlocNameOf(civ.getId()) : "";
            return new EconomyResponse(true, world.getYear(), civ.getId(), civ.getName(),
                    civ.getTerritory().size(), civ.getPopulation(),
                    round2(p.getTemperature()), p.climatePhaseLabel(),
                    round2(terrain.avgFood()), round2(terrain.avgProduction()), round2(terrain.avgScience()),
                    round2(climate.avgHabMult()), round2(sab),
                    trade.activeRouteCount(), trade.bridgeCount(),
                    resources, scarcity, yields,
                    macro.treasury(), macro.creditRating(), macro.inflation(), macro.gdpIndex(),
                    regimeLabel, blocName);
        });
    }

    private static YieldRow buildYieldRow(Civilization civ, String type, double base,
            double terrainMult, double climateMult, double sabMult, double tradeBonus, double govBonus) {
        double civMult = civ.getMultiplier(type);
        double net = Math.max(0.0, base * terrainMult * climateMult * sabMult * civMult + tradeBonus + govBonus);
        return new YieldRow(type, Civilization.pointLabel(type), civ.getPoints(type),
                round2(base), round2(terrainMult), round2(climateMult),
                round2(sabMult), round2(civMult), round2(tradeBonus), round2(govBonus), round2(net));
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    /** 确定性一键接壤拓荒（无需 LLM 延迟）。 */
    @PostMapping("/regions/{id}/expand")
    public ApiResult expandRegion(@PathVariable int id, @RequestParam(required = false) String sessionId) {
        return stateLock.withWriteLock(() -> {
            Civilization player = playerCivilization(sessionId);
            if (player == null || player.getPopulation() <= 0) {
                return new ApiResult(false, "找不到存活的玩家文明");
            }
            Region r = world.getRegionMap().get(id);
            if (r == null) {
                return new ApiResult(false, "目标区域不存在");
            }
            if (!r.isUnowned()) {
                return new ApiResult(false, "「" + r.getName() + "」已有归属，无法和平拓荒");
            }
            boolean bordering = false;
            for (int nid : r.getNeighbors()) {
                Region nbr = world.getRegionMap().get(nid);
                if (nbr != null && nbr.getOwnerCivId() == player.getId()) {
                    bordering = true;
                    break;
                }
            }
            if (!bordering) {
                return new ApiResult(false, "只能拓荒与己方领土直接接壤的无主区域");
            }
            final int cost = 12;
            if (player.getPoints(Civilization.POINT_FOOD) >= cost) {
                player.addPoints(Civilization.POINT_FOOD, -cost);
            } else if (player.getPoints(Civilization.POINT_PRODUCTION) >= cost) {
                player.addPoints(Civilization.POINT_PRODUCTION, -cost);
            } else {
                return new ApiResult(false, "拓荒需要 12 农业点或 12 工业点");
            }
            r.setOwnerCivId((int) player.getId());
            player.addRegion(r.getId());
            world.exploreAround(player);
            worldMapper.insertEvent(new GameEvent(world.getYear(), EventType.PLAYER_COMMAND,
                    player.getName() + " 派出拓荒队和平占领无主之地「" + r.getName() + "」。", 55));
            return new ApiResult(true, "已成功拓荒占领「" + r.getName() + "」");
        });
    }

    // ==================== 科技树 ====================

    @GetMapping("/tech-tree")
    public TechTreeResponse getTechTree(@RequestParam(required = false) String sessionId) {
        return stateLock.withReadLock(() -> {
            Civilization player = playerCivilization(sessionId);
            List<String> unlocked = player == null ? new ArrayList<>() : new ArrayList<>(player.getUnlockedTechs());
            Map<String, Integer> points = player == null ? new LinkedHashMap<>() : player.pointMap();
            int eraIdx = player == null ? 0 : player.getEraIndex();
            String era = player == null ? Civilization.ERAS[0] : player.currentEra();
            Map<String, List<TechNode>> branches = new LinkedHashMap<>();
            for (var n : TechTree.all()) {
                branches.computeIfAbsent(n.branch(), k -> new ArrayList<>()).add(new TechNode(
                        n.id(), n.name(), n.prerequisite(), n.costs() == null ? Map.of() : n.costs(),
                        TechTree.actualCosts(n, player), n.cost(),
                        player != null && player.hasUnlockedTech(n.id()), TechTree.isPenalized(n, player)));
            }
            return new TechTreeResponse(branches, unlocked, points, eraIdx, era);
        });
    }

    @PostMapping("/research")
    public ResearchResult research(@RequestBody(required = false) ResearchRequest request,
            @RequestParam(required = false) String sessionId) {
        String techId = request == null ? null : request.techId();
        if (techId == null || techId.isBlank()) return new ResearchResult(null, "请提供 techId");
        String sid = (request != null && request.sessionId() != null && !request.sessionId().isBlank())
                ? request.sessionId() : sessionId;
        return stateLock.withWriteLock(() -> {
            Civilization player = playerCivilization(sid);
            if (player == null || player.getPopulation() <= 0) return new ResearchResult(null, "玩家文明不存在或已灭亡");
            var node = TechTree.getById(techId.trim());
            if (node == null) return new ResearchResult(null, "科技树里没有这个科技：" + techId);
            if (player.hasUnlockedTech(node.id())) return new ResearchResult(null, "已经研究过了");
            if (node.prerequisite() != null && !player.hasUnlockedTech(node.prerequisite())) {
                var prereq = TechTree.getById(node.prerequisite());
                return new ResearchResult(null, "需要先解锁【" + (prereq != null ? prereq.name() : node.prerequisite()) + "】");
            }
            Map<String, Integer> costs = TechTree.actualCosts(node, player);
            if (!TechTree.canAfford(player, costs)) {
                return new ResearchResult(null, "资源点不够（需要 " + TechTree.costText(costs) + "）");
            }
            engine.unlockNodeForPlayer(world.getYear(), player, node);
            return new ResearchResult("已解锁【" + node.name() + "】，剩余 " + TechTree.costText(player.pointMap()), null);
        });
    }

    // ==================== 时间推进 / 游戏模式 / 存档 ====================

    @PostMapping("/advance")
    public AdvanceResult advance(@RequestBody(required = false) AdvanceRequest request) {
        int raw = request == null ? 1 : request.years();
        int years = Math.min(MAX_YEARS, Math.max(1, raw));
        worldService.advance(years);
        return new AdvanceResult(stateLock.withReadLock(world::getYear), years);
    }

    @PostMapping("/endless")
    public ApiResult enableEndless() {
        boolean ok = engine.enableEndlessMode();
        return ok ? new ApiResult(true, "已开启无尽纪元，世界将继续演化。")
                : new ApiResult(false, "灭国终局无法直接开启无尽模式，请开启新游戏。");
    }

    @PostMapping("/run-to-major")
    public MajorResult runToMajor(@RequestBody(required = false) RunToMajorRequest request) {
        int maxYears = request == null ? DEFAULT_MAJOR_YEARS : Math.min(MAX_MAJOR_YEARS, Math.max(1, request.maxYears()));
        return MajorResult.of(worldService.advanceToNextMajorEvent(maxYears));
    }

    @GetMapping("/eras")
    public EraOptions eras() {
        return stateLock.withReadLock(() -> {
            int current = engine.currentEraIndex();
            String[] names = engine.eras();
            List<EraOption> targets = new ArrayList<>();
            int last = Math.min(current + SKIP_ERA_MAX_STEPS, names.length - 1);
            for (int i = current + 1; i <= last; i++) targets.add(new EraOption(i, names[i]));
            return new EraOptions(current, engine.currentEra(), List.of(names), targets);
        });
    }

    @PostMapping("/skip-era")
    public SkipEraResult skipEra(@RequestBody(required = false) SkipEraRequest request) {
        if (request == null) return new SkipEraResult(null, "请提供 targetEraIndex");
        return stateLock.withWriteLock(() -> {
            int before = engine.currentEraIndex();
            String message = engine.skipEra(request.targetEraIndex());
            return engine.currentEraIndex() > before ? new SkipEraResult(message, null) : new SkipEraResult(null, message);
        });
    }

    @PostMapping("/new-game")
    public NewGameResult newGame() {
        String message = engine.resetWorld();
        return new NewGameResult(message, saveService == null ? null : saveService.saveWithResult());
    }

    @PostMapping("/new-game-with-era")
    public NewGameResult newGameWithEra(@RequestBody(required = false) NewGameWithEraRequest request) {
        String key = request == null ? null : request.startEra();
        String message = engine.newGameWithEra(key);
        return message == null ? new NewGameResult(null, "未知的开局：" + key)
                : new NewGameResult(message, saveService == null ? null : saveService.saveWithResult());
    }

    @PostMapping("/new-game-custom")
    public NewGameResult newGameCustom(@RequestBody(required = false) CustomNewGameRequest req) {
        var cfg = req == null
                ? new EvolutionEngine.CustomStartConfig("ancient", null, null, "BALANCED", null, 1.0)
                : new EvolutionEngine.CustomStartConfig(req.startEra(), req.nationName(), req.motto(),
                        req.archetype(), req.civCount(), req.resourceScale());
        String message = engine.newGameCustom(cfg);
        if (message == null) return new NewGameResult(null, "未知的开局时代：" + cfg.startEra());
        if (governanceService != null) {
            governanceService.applyArchetypeForCiv(PLAYER_CIV_ID, cfg.motto(), cfg.archetype());
        }
        return new NewGameResult(message, saveService == null ? null : saveService.saveWithResult());
    }

    @GetMapping("/research-mode")
    public ResearchModeResult researchMode() {
        return new ResearchModeResult(stateLock.withReadLock(engine::getResearchMode), null);
    }

    @PostMapping("/research-mode")
    public ResearchModeResult setResearchMode(@RequestBody(required = false) ResearchModeRequest request) {
        String mode = request == null ? null : request.mode();
        // 单次写锁内完成校验 + 更新 + 读取，避免 TOCTOU 与冗余加锁；存盘在锁外执行
        ResearchModeResult result = stateLock.withWriteLock(() -> {
            if (mode == null || mode.isBlank()) return new ResearchModeResult(engine.getResearchMode(), "请提供 mode（active 或 passive）");
            if (!engine.setResearchMode(mode)) return new ResearchModeResult(engine.getResearchMode(), "模式只能是 active 或 passive");
            return new ResearchModeResult(engine.getResearchMode(), null);
        });
        if (result.error() != null) return result;
        return new ResearchModeResult(result.mode(), saveService == null ? null : saveService.saveWithResult());
    }

    @GetMapping("/ai-level")
    public AiLevelResult aiLevel() {
        return new AiLevelResult(stateLock.withReadLock(engine::getAiLevel), null);
    }

    @PostMapping("/ai-level")
    public AiLevelResult setAiLevel(@RequestBody(required = false) AiLevelRequest request) {
        String level = request == null ? null : request.level();
        return stateLock.withWriteLock(() -> {
            if (level == null || level.isBlank()) return new AiLevelResult(engine.getAiLevel(), "请提供 level（normal 或 high）");
            if (!engine.setAiLevel(level)) return new AiLevelResult(engine.getAiLevel(), "level 只能是 normal 或 high");
            return new AiLevelResult(engine.getAiLevel(), null);
        });
    }

    @PostMapping("/pause")
    public ClockResult pause() { clockService.pause(); return clockResult(); }

    @PostMapping("/resume")
    public ClockResult resume() { clockService.resume(); return clockResult(); }

    @PostMapping("/speed")
    public ClockResult speed(@RequestBody(required = false) SpeedRequest request) {
        int raw = request == null ? 1 : request.speed();
        clockService.setSpeed(Math.min(MAX_SPEED, Math.max(0, raw)));
        return clockResult();
    }

    @PostMapping("/save")
    public SaveResult save() {
        String error = saveService.saveWithResult();
        return error == null ? new SaveResult(true, null) : new SaveResult(false, error);
    }

    @GetMapping("/save-info")
    public SaveService.SaveInfo saveInfo() { return saveService.saveInfo(); }

    private ClockResult clockResult() { return new ClockResult(clockService.isPaused(), clockService.currentSpeed()); }

    // ==================== DTO ====================

    public record JoinResult(String sessionId, int civId, String civName, int aliveCivCount) {}
    public record JoinRequest(String name) {}
    public record HeartbeatRequest(String sessionId) {}
    public record HeartbeatResult(boolean ok, String sessionId, int civId) {}
    public record ChooseCivRequest(int civId) {}
    public record ApiResult(boolean ok, String message) {}
    public record PlayerInfo(String sessionId, String name, int civId, String civName) {}
    public record SyncResult(long serverTime, int year, boolean gameOver, int eventCount, int playerCount,
            Map<Integer, Integer> regionOwners, boolean sessionValid) {}
    public record ProposeRequest(String type, int targetEraIndex) {}
    public record VoteResult(boolean ok, String message, VoteService.VoteStatus status) {}
    public record TerrainTypeView(String id, String label, int foodYield, int productionYield, int scienceYield,
            int defenseBonus, double moveCost, double habitability, String description) {}
    public record ClimateZoneView(String id, String label, double baseTemp, int baseRainfall,
            double foodMod, double prodMod, double sciMod, double baseMoveAttrition,
            double habitabilityMod, String colorHex, String description) {}
    public record RegionDetail(int id, String name, int ownerCivId, String ownerCivName, List<String> neighbors,
            boolean explored, CivStats ownerStats, List<EventView> recentEvents, Map<String, Object> terrainDetail) {}
    public record CivLedgerEntry(int rank, long civId, String name, String personality, String era, int eraIndex,
            long population, int techLevel, int territoryCount, int credibility, int prestige, int culture,
            long powerScore, int relation, boolean allied, String stance, Integer capitalRegionId,
            long suzerainCivId, String regimeLabel, String blocName) {
        public CivLedgerEntry(int rank, long civId, String name, String personality, String era, int eraIndex,
                long population, int techLevel, int territoryCount, int credibility, int prestige, int culture,
                long powerScore, int relation, boolean allied, String stance, Integer capitalRegionId,
                long suzerainCivId) {
            this(rank, civId, name, personality, era, eraIndex, population, techLevel, territoryCount,
                    credibility, prestige, culture, powerScore, relation, allied, stance, capitalRegionId,
                    suzerainCivId, "议会共和制", "");
        }
        public CivLedgerEntry(int rank, long civId, String name, String personality, String era, int eraIndex,
                long population, int techLevel, int territoryCount, int credibility, int prestige, int culture,
                long powerScore, int relation, boolean allied, String stance, Integer capitalRegionId) {
            this(rank, civId, name, personality, era, eraIndex, population, techLevel, territoryCount,
                    credibility, prestige, culture, powerScore, relation, allied, stance, capitalRegionId, 0L);
        }
    }
    public record LedgerResponse(int year, long playerCivId, List<CivLedgerEntry> entries) {}
    public record YieldRow(String type, String label, int currentPoints, double basePerYear,
            double terrainMult, double climateMult, double sabotageMult, double civMult,
            double tradeBonus, double govBonus, double netPerYear) {}
    public record EconomyResponse(boolean ok, int year, long civId, String civName,
            int territoryCount, long population, double globalTemp, String climatePhaseLabel,
            double terrainAvgFood, double terrainAvgProd, double terrainAvgSci,
            double climateHabMult, double sabotageFactor, int tradeRouteCount, int bridgeCount,
            List<String> strategicResources, String scarcityNote, List<YieldRow> yields,
            double treasury, String creditRating, double inflation, double gdpIndex,
            String regimeLabel, String blocName) {
        /** 向后兼容旧 18 参构造器。 */
        public EconomyResponse(boolean ok, int year, long civId, String civName,
                int territoryCount, long population, double globalTemp, String climatePhaseLabel,
                double terrainAvgFood, double terrainAvgProd, double terrainAvgSci,
                double climateHabMult, double sabotageFactor, int tradeRouteCount, int bridgeCount,
                List<String> strategicResources, String scarcityNote, List<YieldRow> yields) {
            this(ok, year, civId, civName, territoryCount, population, globalTemp, climatePhaseLabel,
                    terrainAvgFood, terrainAvgProd, terrainAvgSci, climateHabMult, sabotageFactor,
                    tradeRouteCount, bridgeCount, strategicResources, scarcityNote, yields,
                    120.0, "BBB", 2.2, 0.0, "议会共和制", "");
        }
    }
    public record CivStats(long population, int techLevel, int territoryCount) {}
    public record EventView(int year, String type, String description) {}
    public record SaveResult(boolean saved, String error) {}
    public record AdvanceRequest(int years) {}
    public record AdvanceResult(int year, int advancedYears) {}
    public record SpeedRequest(int speed) {}
    public record SkipEraRequest(int targetEraIndex) {}
    public record NewGameResult(String result, String error) {}
    public record NewGameWithEraRequest(String startEra) {}
    public record CustomNewGameRequest(String startEra, String nationName, String motto,
            String archetype, Integer civCount, Double resourceScale) {}
    public record ResearchModeRequest(String mode) {}
    public record ResearchModeResult(String mode, String error) {}
    public record AiLevelRequest(String level) {}
    public record AiLevelResult(String level, String error) {}
    public record SkipEraResult(String result, String error) {}
    public record EraOption(int index, String name) {}
    public record EraOptions(int currentEraIndex, String currentEra, List<String> eras, List<EraOption> targets) {}
    public record RunToMajorRequest(int maxYears) {}
    public record ClockResult(boolean paused, int speed) {}
    public record TechNode(String id, String name, String prerequisite, Map<String, Integer> costs,
            Map<String, Integer> actualCosts, int totalCost, boolean unlocked, boolean penalized) {}
    public record TechTreeResponse(Map<String, List<TechNode>> branches, List<String> playerUnlocked,
            Map<String, Integer> playerPoints, int playerEraIndex, String playerEra) {}
    public record ResearchRequest(String techId, String sessionId) {
        public ResearchRequest(String techId) { this(techId, null); }
    }
    public record ResearchResult(String result, String error) {}
    public record MajorResult(int year, int advancedYears, boolean found, boolean truncated, String message, GameEvent event) {
        static MajorResult of(WorldService.MajorRunResult r) {
            String msg = r.found() ? "遇到重大事件，已暂停：" + r.event().type().getLabel()
                    : "达到最大搜索年限（" + r.advancedYears() + " 年）仍未出现重大事件";
            return new MajorResult(r.year(), r.advancedYears(), r.found(), r.truncated(), msg, r.event());
        }
    }

    /** 兼容旧前端路径 {@code /api/vote/status}。 */
    @RestController
    @RequestMapping("/api/vote")
    public static class VoteCompatController {
        private final VoteService voteService;
        VoteCompatController(VoteService voteService) { this.voteService = voteService; }
        @GetMapping("/status")
        public VoteService.VoteStatus status() { return voteService.status(); }
    }
}
