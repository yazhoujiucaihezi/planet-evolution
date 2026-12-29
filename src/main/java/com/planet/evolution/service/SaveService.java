package com.planet.evolution.service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.gameplay.GameplayTickHook;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Memory;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.Seed;
import com.planet.evolution.model.World;
import com.planet.evolution.simulation.EvolutionEngine;
import com.planet.evolution.simulation.GameEvent;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

/** 世界存档：原子写盘 JSON 快照，启动恢复、关闭落盘；向后兼容旧存档缺省字段。 */
@Service
public class SaveService {

    private static final Logger log = LoggerFactory.getLogger(SaveService.class);
    private static final String SAVE_PATH = "logs/world-save.json";
    private static final String SAVE_TMP_PATH = SAVE_PATH + ".tmp";
    private static final String SAVE_BAK_PATH = SAVE_PATH + ".bak";
    private static final DateTimeFormatter SAVE_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final long PLAYER_CIV_ID = 1L;

    public record SaveInfo(boolean exists, String savedAt, long savedAtEpochMillis, int year,
            int civilizationCount, long fileSize) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DynamicRegionSave(int id, String name, int ownerCivId, List<Integer> neighbors,
            String terrain, int elevation, int fertility, String strategicResource) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WorldSave(int year, String planetName, double temperature, double habitability,
            double food, double resources, int currentEraIndex,
            List<CivilizationSave> civilizations, List<GameEvent> events, List<Integer> exploredRegionIds,
            String researchMode, List<Seed> seeds, boolean gameOver, String gameOverReason,
            Map<Integer, String> regionTerrains, Integer chaosLevel,
            Map<Integer, Set<Integer>> civExploredRegions,
            Map<String, JsonNode> gameplayStates,
            List<DynamicRegionSave> dynamicRegions,
            Map<Integer, Integer> regionFertilities,
            Boolean gameOverByExtinction,
            Boolean endlessMode,
            Double carbonLevel,
            String climatePhase,
            String activeClimateAnomaly,
            Integer anomalyYearsLeft,
            Double anomalyTempDelta) {

        /** 兼容旧 22 参构造。 */
        public WorldSave(int year, String planetName, double temperature, double habitability,
                double food, double resources, int currentEraIndex,
                List<CivilizationSave> civilizations, List<GameEvent> events, List<Integer> exploredRegionIds,
                String researchMode, List<Seed> seeds, boolean gameOver, String gameOverReason,
                Map<Integer, String> regionTerrains, Integer chaosLevel,
                Map<Integer, Set<Integer>> civExploredRegions,
                Map<String, JsonNode> gameplayStates,
                List<DynamicRegionSave> dynamicRegions,
                Map<Integer, Integer> regionFertilities,
                Boolean gameOverByExtinction,
                Boolean endlessMode) {
            this(year, planetName, temperature, habitability, food, resources, currentEraIndex,
                    civilizations, events, exploredRegionIds, researchMode, seeds, gameOver, gameOverReason,
                    regionTerrains, chaosLevel, civExploredRegions, gameplayStates, dynamicRegions,
                    regionFertilities, gameOverByExtinction, endlessMode,
                    null, null, null, null, null);
        }

        /** 兼容旧 18 参构造。 */
        public WorldSave(int year, String planetName, double temperature, double habitability,
                double food, double resources, int currentEraIndex,
                List<CivilizationSave> civilizations, List<GameEvent> events, List<Integer> exploredRegionIds,
                String researchMode, List<Seed> seeds, boolean gameOver, String gameOverReason,
                Map<Integer, String> regionTerrains, Integer chaosLevel,
                Map<Integer, Set<Integer>> civExploredRegions,
                Map<String, JsonNode> gameplayStates) {
            this(year, planetName, temperature, habitability, food, resources, currentEraIndex,
                    civilizations, events, exploredRegionIds, researchMode, seeds, gameOver, gameOverReason,
                    regionTerrains, chaosLevel, civExploredRegions, gameplayStates, null, null, null, null,
                    null, null, null, null, null);
        }

        /** 兼容旧 17 参构造。 */
        public WorldSave(int year, String planetName, double temperature, double habitability,
                double food, double resources, int currentEraIndex,
                List<CivilizationSave> civilizations, List<GameEvent> events, List<Integer> exploredRegionIds,
                String researchMode, List<Seed> seeds, boolean gameOver, String gameOverReason,
                Map<Integer, String> regionTerrains, Integer chaosLevel,
                Map<Integer, Set<Integer>> civExploredRegions) {
            this(year, planetName, temperature, habitability, food, resources, currentEraIndex,
                    civilizations, events, exploredRegionIds, researchMode, seeds, gameOver, gameOverReason,
                    regionTerrains, chaosLevel, civExploredRegions, null, null, null, null, null,
                    null, null, null, null, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CivilizationSave(long id, String name, int foundedYear, long population, int techLevel,
            List<Integer> territory, Integer science, Integer welfare, Integer resource, Integer military,
            List<String> unlockedTechs, String personality, Map<String, Integer> relations,
            List<Memory> memories, String shortTermGoal, String longTermGoal, Integer goalProgress,
            Map<String, Integer> points, Map<String, Double> multipliers, Integer peaceYears,
            Integer unrest, Integer culture, Integer prestige, Integer tension, Set<Long> allies,
            Integer credibility, String consolidatedMemory, String secretPlan, Integer lastConsolidatedYear) {

        /** 兼容旧 25 参构造。 */
        public CivilizationSave(long id, String name, int foundedYear, long population, int techLevel,
                List<Integer> territory, Integer science, Integer welfare, Integer resource, Integer military,
                List<String> unlockedTechs, String personality, Map<String, Integer> relations,
                List<Memory> memories, String shortTermGoal, String longTermGoal, Integer goalProgress,
                Map<String, Integer> points, Map<String, Double> multipliers, Integer peaceYears,
                Integer unrest, Integer culture, Integer prestige, Integer tension, Set<Long> allies) {
            this(id, name, foundedYear, population, techLevel, territory, science, welfare, resource, military,
                    unlockedTechs, personality, relations, memories, shortTermGoal, longTermGoal, goalProgress,
                    points, multipliers, peaceYears, unrest, culture, prestige, tension, allies,
                    null, null, null, null);
        }
    }

    private final World world;
    private final EvolutionEngine engine;
    private final WorldMapper worldMapper;
    private final ObjectMapper objectMapper;
    private final WorldStateLock stateLock;
    private final Object fileWriteLock = new Object();
    private volatile List<GameplayTickHook> directHooks = List.of();
    private volatile ObjectProvider<GameplayTickHook> hookProvider;

    @Autowired(required = false)
    public void setGameplayHookProvider(ObjectProvider<GameplayTickHook> hookProvider) {
        this.hookProvider = hookProvider;
    }

    /** 供单元测试直接注入玩法存档钩子。 */
    public void setGameplayHooks(List<GameplayTickHook> hooks) {
        this.directHooks = hooks == null ? List.of() : List.copyOf(hooks);
    }

    private List<GameplayTickHook> resolvedHooks() {
        ObjectProvider<GameplayTickHook> provider = this.hookProvider;
        if (provider != null) {
            return provider.orderedStream().toList();
        }
        return directHooks;
    }

    public SaveService(World world, EvolutionEngine engine, WorldMapper worldMapper,
            ObjectMapper objectMapper, WorldStateLock stateLock) {
        this.world = world;
        this.engine = engine;
        this.worldMapper = worldMapper;
        this.objectMapper = objectMapper;
        this.stateLock = stateLock;
    }

    @PostConstruct
    public void loadOnStartup() {
        File tmp = new File(SAVE_TMP_PATH);
        if (tmp.isFile()) {
            log.warn("发现残留临时存档 {}，删除={}", SAVE_TMP_PATH, tmp.delete());
        }
        File file = new File(SAVE_PATH);
        if (!file.isFile()) {
            log.info("未找到存档 {}，使用全新世界", SAVE_PATH);
            return;
        }
        try {
            restore(objectMapper.readValue(file, WorldSave.class));
            log.info("已从 {} 恢复世界：年份 {}，文明 {} 个，事件 {} 条",
                    SAVE_PATH, world.getYear(), world.getCivilizations().size(), worldMapper.selectEvents().size());
        } catch (Exception e) {
            log.error("读取存档失败，备份为 {} 并重置：{}", SAVE_BAK_PATH, e.getMessage(), e);
            backupCorruptSave(file);
            try { engine.resetWorld(); } catch (Exception re) { log.error("空世界初始化失败：{}", re.getMessage(), re); }
        }
    }

    private void backupCorruptSave(File file) {
        File bak = new File(SAVE_BAK_PATH);
        if (bak.isFile()) bak.delete();
        if (!file.renameTo(bak)) log.warn("坏档备份失败，原文件仍在 {}", file.getAbsolutePath());
    }

    public void save() { saveWithResult(); }

    public String saveWithResult() {
        synchronized (fileWriteLock) {
            File tmp = new File(SAVE_TMP_PATH);
            try {
                WorldSave save = snapshot();
                File file = new File(SAVE_PATH);
                File parent = file.getParentFile();
                if (parent != null && !parent.isDirectory()) parent.mkdirs();
                objectMapper.writerWithDefaultPrettyPrinter().writeValue(tmp, save);
                replaceFile(tmp, file);
                log.info("世界已存档到 {}（年份 {}，文明 {} 个，事件 {} 条）",
                        SAVE_PATH, save.year(), save.civilizations().size(), save.events().size());
                return null;
            } catch (Exception e) {
                if (tmp.isFile()) tmp.delete();
                log.error("写入存档失败，已忽略：{}", e.getMessage(), e);
                return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
        }
    }

    private static void replaceFile(File tmp, File target) throws IOException {
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException moveFailed) {
            if (target.exists() && !target.delete()) throw moveFailed;
            if (!tmp.renameTo(target)) throw moveFailed;
        }
    }

    public SaveInfo saveInfo() {
        File file = new File(SAVE_PATH);
        if (!file.isFile()) return new SaveInfo(false, null, 0L, -1, -1, 0L);
        long stamp = file.lastModified();
        try {
            WorldSave save = objectMapper.readValue(file, WorldSave.class);
            int civCount = save.civilizations() == null ? 0 : save.civilizations().size();
            return new SaveInfo(true, formatTime(stamp), stamp, save.year(), civCount, file.length());
        } catch (Exception e) {
            log.warn("读取存档概要失败，退回运行时状态：{}", e.getMessage());
            return stateLock.withReadLock(() -> new SaveInfo(true, formatTime(stamp), stamp,
                    world.getYear(), world.getCivilizations().size(), file.length()));
        }
    }

    private static String formatTime(long ms) {
        return SAVE_TIME_FORMAT.withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(ms));
    }

    @PreDestroy
    public void saveOnShutdown() {
        log.info("服务关闭，正在保存世界状态……");
        save();
    }

    public WorldSave exportSnapshot() { return snapshot(); }
    public String exportSnapshotJson() throws IOException { return objectMapper.writeValueAsString(snapshot()); }
    public WorldSave importSnapshotJson(String json) throws IOException {
        WorldSave save = objectMapper.readValue(json, WorldSave.class);
        restore(save);
        return save;
    }

    WorldSave snapshot() {
        return stateLock.withReadLock(() -> {
            Planet p = world.getPlanet();
            List<CivilizationSave> civs = new ArrayList<>();
            Map<Integer, Set<Integer>> civExplored = new LinkedHashMap<>();
            for (Civilization c : world.getCivilizations()) {
                Map<String, Double> mults = new LinkedHashMap<>();
                for (String t : Civilization.POINT_TYPES) mults.put(t, c.getMultiplier(t));
                civs.add(new CivilizationSave(c.getId(), c.getName(), c.getFoundedYear(), c.getPopulation(),
                        c.getTechLevel(), new ArrayList<>(c.getTerritory()), c.getScience(), c.getWelfare(),
                        c.getResource(), c.getMilitary(), new ArrayList<>(c.getUnlockedTechs()),
                        c.getPersonality(), new LinkedHashMap<>(c.getRelations()), new ArrayList<>(c.getMemories()),
                        c.getShortTermGoal(), c.getLongTermGoal(), c.getGoalProgress(),
                        new LinkedHashMap<>(c.pointMap()), mults, c.getPeaceYears(),
                        c.getUnrest(), c.getCulture(), c.getPrestige(), c.getTension(),
                        new LinkedHashSet<>(c.getAllies()),
                        c.getCredibility(), c.getConsolidatedMemory(), c.getSecretPlan(), c.getLastConsolidatedYear()));
                civExplored.put((int) c.getId(), new LinkedHashSet<>(c.getExploredRegions()));
            }
            List<GameEvent> events = new ArrayList<>();
            for (GameEvent e : worldMapper.selectEvents()) if (e != null) events.add(e);
            Map<Integer, String> terrains = new LinkedHashMap<>();
            Map<Integer, Integer> fertilities = new LinkedHashMap<>();
            List<DynamicRegionSave> dynamicRegions = new ArrayList<>();
            for (Region r : world.getRegionMap().all()) {
                terrains.put(r.getId(), r.getTerrain());
                fertilities.put(r.getId(), r.getFertility());
                if (r.getId() > 30) {
                    dynamicRegions.add(new DynamicRegionSave(r.getId(), r.getName(), r.getOwnerCivId(),
                            new ArrayList<>(r.getNeighbors()), r.getTerrain(), r.getElevation(),
                            r.getFertility(), r.getStrategicResource()));
                }
            }
            Map<String, JsonNode> gameplayStates = new LinkedHashMap<>();
            for (GameplayTickHook hook : resolvedHooks()) {
                String key = hook.stateKey();
                if (key == null || key.isBlank()) continue;
                Object state = hook.exportState();
                if (state != null) gameplayStates.put(key, objectMapper.valueToTree(state));
            }
            return new WorldSave(world.getYear(), p.getName(), p.getTemperature(), p.getHabitability(),
                    engine.getFood(), engine.getResources(), engine.currentEraIndex(), civs, events,
                    world.exploredRegionIds(), engine.getResearchMode(), engine.getSeeds(),
                    engine.isGameOver(), engine.getGameOverReason(), terrains, engine.getChaosLevel(),
                    civExplored, gameplayStates, dynamicRegions, fertilities,
                    engine.isGameOverByExtinction(), engine.isEndlessMode(),
                    p.getCarbonLevel(), p.getClimatePhase(), p.getActiveClimateAnomaly(),
                    p.getAnomalyYearsLeft(), p.getAnomalyTempDelta());
        });
    }

    void restore(WorldSave save) {
        stateLock.withWriteLock(() -> {
            Planet p = world.getPlanet();
            if (save.planetName() != null) p.setName(save.planetName());
            p.setTemperature(save.temperature());
            p.setHabitability(save.habitability());
            p.setCarbonLevel(save.carbonLevel() == null ? Planet.DEFAULT_CARBON_LEVEL : save.carbonLevel());
            p.setClimatePhase(save.climatePhase() == null ? "STABLE" : save.climatePhase());
            p.setActiveClimateAnomaly(save.activeClimateAnomaly() == null ? "" : save.activeClimateAnomaly());
            p.setAnomalyYearsLeft(save.anomalyYearsLeft() == null ? 0 : save.anomalyYearsLeft());
            p.setAnomalyTempDelta(save.anomalyTempDelta() == null ? 0.0 : save.anomalyTempDelta());

            world.resetRegionMap();
            engine.clearAsyncQueuesAndRuntimeState();
            if (save.dynamicRegions() != null) {
                for (DynamicRegionSave dr : save.dynamicRegions()) {
                    if (dr == null) continue;
                    world.getRegionMap().restoreDynamicRegion(dr.id(), dr.name(), dr.ownerCivId(),
                            dr.neighbors(), dr.terrain(), dr.elevation(), dr.fertility(), dr.strategicResource());
                }
            }
            world.clearCivilizations();
            if (save.civilizations() != null) {
                for (CivilizationSave c : save.civilizations()) {
                    if (c == null) continue;
                    Civilization civ = new Civilization(c.id(), c.name(), c.foundedYear(), c.population());
                    civ.setTechLevel(c.techLevel());
                    civ.setScience(pillarOr(c.science()));
                    civ.setWelfare(pillarOr(c.welfare()));
                    civ.setResource(pillarOr(c.resource()));
                    civ.setMilitary(pillarOr(c.military()));
                    civ.replaceTerritory(c.territory());
                    civ.replaceUnlockedTechs(c.unlockedTechs());
                    if (c.points() != null) c.points().forEach((k, v) -> { if (k != null && v != null) civ.setPoints(k, v); });
                    if (c.multipliers() != null) c.multipliers().forEach((k, v) -> { if (k != null && v != null) civ.setMultiplier(k, v); });
                    civ.setPeaceYears(c.peaceYears() == null ? 0 : c.peaceYears());
                    civ.replaceIndicators(c.unrest(), c.culture(), c.prestige(), c.tension());
                    if (c.personality() != null && !c.personality().isBlank()) civ.setPersonality(c.personality());
                    civ.replaceRelations(c.relations());
                    civ.replaceMemories(c.memories());
                    civ.replaceGoals(c.shortTermGoal(), c.longTermGoal(), c.goalProgress());
                    civ.replaceAllies(c.allies());
                    civ.setCredibility(c.credibility() == null ? Civilization.CREDIBILITY_INITIAL : c.credibility());
                    civ.setConsolidatedMemory(c.consolidatedMemory());
                    civ.setSecretPlan(c.secretPlan());
                    civ.setLastConsolidatedYear(c.lastConsolidatedYear() == null ? 0 : c.lastConsolidatedYear());
                    world.restoreCivilization(civ);
                }
            }
            world.syncCivIdCounter();
            world.setYear(save.year());
            world.restoreExploration(save.exploredRegionIds(), PLAYER_CIV_ID);
            if (save.civExploredRegions() != null) {
                world.restoreCivExploration(save.civExploredRegions());
            } else {
                for (Civilization civ : world.getCivilizations()) {
                    if (civ.getExploredRegions().isEmpty()) world.exploreAround(civ);
                }
            }
            if (save.regionTerrains() != null) {
                save.regionTerrains().forEach((id, t) -> {
                    Region r = world.getRegionMap().get(id);
                    if (r != null && t != null) r.setTerrain(t);
                });
            }
            if (save.regionFertilities() != null) {
                save.regionFertilities().forEach((id, f) -> {
                    Region r = world.getRegionMap().get(id);
                    if (r != null && f != null) r.setFertility(f);
                });
            }
            List<GameEvent> events = new ArrayList<>();
            if (save.events() != null) for (GameEvent e : save.events()) if (e != null) events.add(e);
            worldMapper.replaceEvents(events);
            engine.restoreState(save.food(), save.resources(), save.currentEraIndex());
            if (save.researchMode() != null) engine.setResearchMode(save.researchMode());
            engine.replaceSeeds(save.seeds());
            boolean byExt = save.gameOverByExtinction() != null
                    ? save.gameOverByExtinction()
                    : (save.gameOverReason() != null && save.gameOverReason().contains("灭亡"));
            engine.restoreGameOver(save.gameOver(), save.gameOverReason(), byExt);
            engine.setEndlessMode(Boolean.TRUE.equals(save.endlessMode()));
            engine.setChaosLevel(save.chaosLevel() == null ? 0 : save.chaosLevel());
            List<GameplayTickHook> hooks = resolvedHooks();
            for (GameplayTickHook hook : hooks) {
                hook.onReset();
            }
            Map<String, JsonNode> gStates = save.gameplayStates();
            if (gStates != null && !gStates.isEmpty()) {
                for (GameplayTickHook hook : hooks) {
                    String key = hook.stateKey();
                    if (key == null || key.isBlank()) continue;
                    JsonNode node = gStates.get(key);
                    if (node != null && !node.isNull()) {
                        try {
                            hook.importState(node, objectMapper);
                        } catch (Exception e) {
                            log.warn("恢复玩法模块 {} 存档失败，已跳过：{}", key, e.getMessage());
                        }
                    }
                }
            }
        });
    }

    private static int pillarOr(Integer value) { return value == null ? Civilization.PILLAR_INITIAL : value; }
}
