package com.planet.evolution.simulation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.ai.AiNarrator;
import com.planet.evolution.ai.NarrativeExecutor;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.gameplay.ChronicleCouncilArenaService;
import com.planet.evolution.gameplay.DiplomacyIntrigueService;
import com.planet.evolution.gameplay.GameplayTickHook;
import com.planet.evolution.gameplay.InteractiveEventService;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.model.CivNameGenerator;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Memory;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.Seed;
import com.planet.evolution.model.TerrainType;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;

public class EvolutionEngine {

    private static final long MAX_POPULATION = 1_000_000_000_000L;
    private static final double MAX_STOCK = 1_000_000.0;
    private static final double FOOD_DEMAND_PER_CAPITA = 0.9;
    private static final double STARVATION_RATE = -0.05;
    private static final double STARVATION_RATIO = 0.5;
    private static final double MAX_GROWTH_RATE = 0.03;
    private static final double CAPACITY_TECH_COEFFICIENT = 5.0;
    private static final double BASE_BIRTH_CHANCE = 0.02;
    private static final double MIN_BIRTH_CHANCE = 0.001;
    private static final long MAX_SPLIT_POPULATION = 1000L;
    private static final int AI_NARRATIVE_RARITY = 30;
    private static final double BASE_CAPACITY = 500_000;

    private static final long PLAYER_CIV_ID = 1L;
    private static final int AI_TICK_INTERVAL = 20;
    public static final String AI_LEVEL_NORMAL = "normal";
    public static final String AI_LEVEL_HIGH = "high";
    private static final int AI_TICK_INTERVAL_HIGH = 10;
    private static final int AI_DECISION_BATCH = 5;
    private static final int TOP_ACTIVE_NORMAL = 3;
    private static final int TOP_ACTIVE_HIGH = 5;
    private static final int AI_EVENT_RARITY = 70;
    private static final int AI_DECISION_TECH_GAIN = 50;
    private static final long AI_EFFECT_LIMIT = 1_000_000L;
    public static final String RESEARCH_MODE_ACTIVE = "active";
    public static final String RESEARCH_MODE_PASSIVE = "passive";
    public static final int RESEARCH_RARITY_PLAYER = AI_EVENT_RARITY;
    private static final int RESEARCH_RARITY = 40;
    private static final int AI_EMERGENT_RARITY_BACKGROUND = 45;
    private static final int AI_EMERGENT_GLOBAL_COOLDOWN = 15;
    private static final int EMERGENT_CD_CIVIL_WAR = 100;
    private static final int EMERGENT_CD_CULTURE_BOOM = 120;
    private static final int EMERGENT_CD_GREAT_PERSON = 120;
    private static final int EMERGENT_CD_DIPLOMATIC_CRISIS = 90;
    private static final double FALLBACK_EVENT_FACTOR = 0.25;
    private static final double INITIAL_FOOD = 600.0;
    private static final double INITIAL_RESOURCES = 400.0;
    private static final double INITIAL_TEMPERATURE = 15.0;
    private static final double INITIAL_HABITABILITY = 1.0;

    private static final String[] ERAS = Civilization.ERAS;
    private static final double[] ERA_THRESHOLDS = Civilization.ERA_THRESHOLDS;

    public static final int GAME_MAX_YEAR = 3000;

    private int currentEraIndex = 0;

    private volatile boolean gameOver = false;
    private volatile String gameOverReason = null;
    private boolean gameOverByExtinction = false;
    private volatile boolean endlessMode = false;
    private final AtomicLong worldEpoch = new AtomicLong(1L);
    private int lastGlobalAiEmergentYear = -100;
    private final Map<Integer, Integer> lastDiplomacyYearByCiv = new ConcurrentHashMap<>();

    private String researchMode = RESEARCH_MODE_PASSIVE;

    private String aiLevel = AI_LEVEL_NORMAL;

    private boolean narrateEnabled = true;

    private static final String[][] DISASTER_TIERS = {
        {"大旱", "洪水", "瘟疫", "野兽袭击"},
        {"瘟疫", "洪水", "地震", "战争"},
        {"地震", "风暴", "能源危机"},
        {"能源危机", "AI失控", "基因事故"},
        {"维度风暴", "暗物质扰动", "星核不稳"}
    };

    private static final double[] DISASTER_TECH_BREAKS = {300, 1500, 5000, 10000};

    @Autowired
    private AiNarrator aiNarrator;
    @Autowired
    private WorldMapper worldMapper;
    @Autowired
    private NarrativeExecutor narrativeExecutor;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired(required = false)
    private PlayerService playerService;
    @Autowired(required = false)
    private ObjectProvider<InteractiveEventService> interactiveEventServiceProvider;
    private volatile InteractiveEventService interactiveEventServiceDirect;
    @Autowired(required = false)
    private ObjectProvider<DiplomacyIntrigueService> intrigueServiceProvider;
    private volatile DiplomacyIntrigueService intrigueServiceDirect;
    @Autowired(required = false)
    private AiStrategist aiStrategist;
    @Autowired(required = false)
    private ObjectProvider<ChronicleCouncilArenaService> arenaServiceProvider;
    private volatile ChronicleCouncilArenaService arenaServiceDirect;

    public void setInteractiveEventService(InteractiveEventService s) { this.interactiveEventServiceDirect = s; }
    public void setIntrigueService(DiplomacyIntrigueService s) { this.intrigueServiceDirect = s; }
    public void setAiStrategist(AiStrategist s) { this.aiStrategist = s; }
    public void setArenaService(ChronicleCouncilArenaService s) { this.arenaServiceDirect = s; }

    private InteractiveEventService resolvedInteractiveEventService() {
        if (interactiveEventServiceDirect != null) return interactiveEventServiceDirect;
        ObjectProvider<InteractiveEventService> p = interactiveEventServiceProvider;
        return p == null ? null : p.getIfAvailable();
    }

    private DiplomacyIntrigueService resolvedIntrigueService() {
        if (intrigueServiceDirect != null) return intrigueServiceDirect;
        ObjectProvider<DiplomacyIntrigueService> p = intrigueServiceProvider;
        return p == null ? null : p.getIfAvailable();
    }

    private AiStrategist strategist() {
        if (aiStrategist == null) {
            aiStrategist = new AiStrategist();
        }
        return aiStrategist;
    }

    private ChronicleCouncilArenaService resolvedArenaService() {
        if (arenaServiceDirect != null) return arenaServiceDirect;
        ObjectProvider<ChronicleCouncilArenaService> p = arenaServiceProvider;
        return p == null ? null : p.getIfAvailable();
    }
    private volatile List<GameplayTickHook> tickHooks = List.of();
    private volatile ObjectProvider<GameplayTickHook> tickHookProvider;
    private volatile boolean hooksResolved = false;
    private final Object tickHooksLock = new Object();

    /** 供纯单元测试直接注入钩子列表。 */
    public void setTickHooks(List<GameplayTickHook> hooks) {
        this.tickHooks = hooks == null ? List.of() : List.copyOf(hooks);
        this.hooksResolved = true;
    }

    /** 供 Spring 通过 ObjectProvider 惰性解析钩子，彻底避免与 GameplayTickHook 实现类的循环依赖。 */
    @Autowired(required = false)
    public void setTickHookProvider(ObjectProvider<GameplayTickHook> provider) {
        this.tickHookProvider = provider;
        this.hooksResolved = false;
    }

    private List<GameplayTickHook> resolvedHooks() {
        if (!hooksResolved) {
            synchronized (tickHooksLock) {
                if (!hooksResolved) {
                    ObjectProvider<GameplayTickHook> p = this.tickHookProvider;
                    if (p != null) {
                        this.tickHooks = List.copyOf(p.orderedStream().toList());
                    }
                    this.hooksResolved = true;
                }
            }
        }
        return tickHooks;
    }

    private final Queue<String> pendingAiReplies = new ConcurrentLinkedQueue<>();

    private final List<Seed> seeds = new ArrayList<>();

    private final Queue<SproutReply> pendingSprouts = new ConcurrentLinkedQueue<>();

    private record SproutReply(Seed seed, String reply) {
    }

    private static final int SEED_MIN_RARITY = MajorEventRules.MAJOR_THRESHOLD;

    private static final int MAX_SEEDS_TOTAL = 30;

    private static final int GOAL_UPDATE_INTERVAL = 50;
    private static final int LONG_GOAL_UPDATE_INTERVAL = 200;
    private static final int GOALS_PER_BATCH = 5;
    private static final int GOAL_REWARD_SCIENCE_POINTS = 50;

    private final Queue<GoalReply> pendingGoals = new ConcurrentLinkedQueue<>();

    private record GoalReply(boolean refreshLong, String reply) {
    }

    private static final int MEMORY_CONSOLIDATION_INTERVAL = 60;
    private static final int CREDIBILITY_RECOVERY_INTERVAL = 20;
    private static final int BG_AI_DECISION_RARITY = 45;

    private final Queue<ConsolidationReply> pendingConsolidations = new ConcurrentLinkedQueue<>();

    private record ConsolidationReply(long civId, int year, String summary) {
    }

    private final World world;
    private final PlanetProfile profile;
    private final Random random;
    private final List<GameEvent> events = new ArrayList<>();
    private final WorldStateLock stateLock;

    private static final long LOCK_WAIT_MILLIS = 500L;
    private static final long LOCK_RETRY_MILLIS = 50L;
    private static final String BUSY_MESSAGE = "世界正忙，请重试";

    private boolean acquireTickLock() throws InterruptedException {
        return stateLock.tryAcquireWrite(LOCK_WAIT_MILLIS, LOCK_RETRY_MILLIS);
    }

    private double food;
    private double resources;
    private double lastFoodProduction;
    private double foodBalance;
    private double foodRatio = 1.0;

    public EvolutionEngine(World world, PlanetProfile profile, long seed) {
        this(world, profile, seed, new WorldStateLock());
    }

    public EvolutionEngine(World world, PlanetProfile profile, long seed, WorldStateLock stateLock) {
        this.world = world;
        this.profile = profile;
        this.random = new Random(seed);
        this.food = INITIAL_FOOD;
        this.resources = INITIAL_RESOURCES;
        this.stateLock = stateLock == null ? new WorldStateLock() : stateLock;
    }

    public WorldStateLock getStateLock() {
        return stateLock;
    }

    public void setPlayerService(PlayerService playerService) {
        this.playerService = playerService;
    }

    public Set<Integer> playerControlledCivIds() {
        ChronicleCouncilArenaService arena = resolvedArenaService();
        if (arena != null && arena.isSpectateMode()) { return Set.of(); }
        if (playerService == null) { return Set.of((int) PLAYER_CIV_ID); }
        Set<Integer> ids = playerService.getControlledCivIds();
        return ids.isEmpty() ? Set.of((int) PLAYER_CIV_ID) : ids;
    }

    public boolean isPlayerControlledCiv(long civId) {
        ChronicleCouncilArenaService arena = resolvedArenaService();
        if (arena != null && arena.isSpectateMode()) { return false; }
        return playerControlledCivIds().contains((int) civId);
    }

    public void setNarrateEnabled(boolean enabled) {
        this.narrateEnabled = enabled;
    }

    public boolean tickSafe() {
        try {
            if (!acquireTickLock()) { return false; }
            try {
                tickImpl();
                return true;
            } finally {
                stateLock.unlockWrite();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void tickImpl() {
        if (!endlessMode && world.getYear() >= GAME_MAX_YEAR) {
            setGameOver("你的国家活到了第 " + GAME_MAX_YEAR + " 年");
            return;
        }
        checkPlayerExtinction(world.getYear());
        if (gameOver) { return; }
        applyPendingAiReplies();
        applyPendingSprouts();
        applyPendingGoals();
        applyPendingConsolidations();
        ClimateSystem.ClimateTickReport climateReport = ClimateSystem.tickGlobalClimate(world, world.getYear(), random);
        if (climateReport != null && climateReport.eventText() != null) {
            record(world.getYear(), climateReport.positive() ? EventType.AI_EVENT : EventType.DISASTER,
                    climateReport.eventText(), climateReport.eventRarity());
        }
        produce();
        int year = world.getYear();
        consume();
        checkDisaster(year);
        checkWar(year);
        checkTechBreakthrough(year);
        growPopulation(year);
        updateStateIndicators(year);
        checkEmergentEvents(year);
        applyChaosEffects(year);
        checkNewCivilization(year);
        growTech();
        collectPoints();
        tickResearch();
        tickSeeds(year);
        tickGoals(year);
        if (year > 0 && year % MEMORY_CONSOLIDATION_INTERVAL == 0) { tickMemoryConsolidation(year); }
        if (year > 0 && year % CREDIBILITY_RECOVERY_INTERVAL == 0) { recoverCredibility(); }
        world.tick();
        if (world.getYear() % 100 == 0 && world.getYear() > 0) { narrateCentury(); }
        if (world.getYear() > 0 && world.getYear() % aiTickInterval() == 0) { aiTick(); }
        checkEraPromotion();
        checkDiplomacy(world.getYear());
        for (GameplayTickHook hook : resolvedHooks()) { hook.onTick(world.getYear()); }
        checkPlayerExtinction(world.getYear());
    }

    public void tick() {
        tickSafe();
    }

    private void checkPlayerExtinction(int year) {
        if (world.getCivilizations().isEmpty()) {
            return;   // 空世界不判定（等新游戏生成玩家）
        }
        Civilization firstExisting = null;
        boolean anyAlive = false;
        for (long civId : controlledCivIds()) {
            Civilization civilization = world.findCivilization(civId);
            if (civilization == null) {
                continue;   // 该 id 的文明还没诞生：视作待观察，不算灭亡
            }
            if (firstExisting == null) { firstExisting = civilization; }
            if (civilization.getPopulation() > 0) {
                anyAlive = true;
                break;
            }
        }
        if (anyAlive) {
            clearExtinctionGameOver();
            return;
        }
        if (firstExisting != null) {
            int founded = firstExisting.getFoundedYear();
            setGameOver("你的国家在 Y" + year + " 年灭亡，存活了 " + Math.max(0, year - founded) + " 年", true);
        }
    }

    private List<Long> controlledCivIds() {
        if (playerService == null) { return List.of(PLAYER_CIV_ID); }
        List<Integer> online = playerService.controlledCivIds();
        if (online.isEmpty()) { return List.of(PLAYER_CIV_ID); }
        List<Long> ids = new ArrayList<>();
        for (Integer id : online) {
            if (id != null && id > 0) { ids.add(id.longValue()); }
        }
        return ids.isEmpty() ? List.of(PLAYER_CIV_ID) : ids;
    }

    private void setGameOver(String reason) {
        setGameOver(reason, false);
    }

    private void setGameOver(String reason, boolean byExtinction) {
        if (gameOver) { return; }
        gameOver = true;
        gameOverReason = reason;
        gameOverByExtinction = byExtinction;
        record(world.getYear(), EventType.AI_EVENT, "【终局】" + reason, 100);
    }

    private void clearExtinctionGameOver() {
        if (!gameOver || !gameOverByExtinction) { return; }
        gameOver = false;
        gameOverReason = null;
        gameOverByExtinction = false;
        record(world.getYear(), EventType.AI_EVENT,
                "【终局撤销】玩家重新掌握了一个存活的文明，世界继续演化。", 100);
    }

    public boolean isGameOver() {
        return gameOver;
    }

    public String getGameOverReason() {
        return gameOverReason;
    }

    public boolean isGameOverByExtinction() {
        return gameOverByExtinction;
    }

    public boolean isEndlessMode() {
        return endlessMode;
    }

    public void setEndlessMode(boolean endlessMode) {
        this.endlessMode = endlessMode;
    }

    public boolean enableEndlessMode() {
        return stateLock.withWriteLock(() -> {
            if (gameOverByExtinction) return false;
            endlessMode = true;
            if (gameOver) {
                gameOver = false;
                gameOverReason = null;
                record(world.getYear(), EventType.AI_EVENT, "【无尽纪元】跨越既定终局，文明史诗继续书写。", 75);
            }
            return true;
        });
    }

    public void restoreGameOver(boolean over, String reason) {
        restoreGameOver(over, reason, over && reason != null && reason.contains("灭亡"));
    }

    public void restoreGameOver(boolean over, String reason, boolean byExtinction) {
        this.gameOver = over;
        this.gameOverReason = reason;
        this.gameOverByExtinction = over && byExtinction;
    }

    /** 供 SaveService.restore 调用：清空全部异步队列与跨局运行态，并递增 epoch 丢弃旧局回调。 */
    public void clearAsyncQueuesAndRuntimeState() {
        worldEpoch.incrementAndGet();
        pendingAiReplies.clear();
        pendingSprouts.clear();
        pendingGoals.clear();
        pendingConsolidations.clear();
        pendingDiplomacyQueues.clear();
        coalitionMembers.clear();
        lastDiplomacyYearByCiv.clear();
        playerPeaceYears = 0;
        lastGlobalAiEmergentYear = -100;
        chaosAccumulated = 0;
        chaosAccumulatedReason = null;
    }

    private void checkEraPromotion() {
        double tech = averageTechLevel();
        int newEra = currentEraIndex;
        for (int i = currentEraIndex + 1; i < ERA_THRESHOLDS.length; i++) {
            if (tech >= ERA_THRESHOLDS[i]) {
                newEra = i;
            } else {
                break;
            }
        }
        if (newEra <= currentEraIndex) { return; }
        currentEraIndex = newEra;
        String eraName = ERAS[newEra];
        String prevEra = ERAS[newEra - 1];
        String prompt = "星球平均科技水平达到了 " + (int) tech
                + "，正式从" + prevEra + "跨入" + eraName
                + "。请写一段 100 字左右的历史叙事，描述这个时代的开端，"
                + "风格像《银河系漫游指南》，只写叙事，不要分析，不要解释。";
        if (narrativeExecutor == null || aiNarrator == null || worldMapper == null) { return; }
        if (narrateEnabled) {
            final int storyYear = world.getYear();
            final String eraLabel = eraName;
            final String eraPrompt = prompt;
            final long epoch = worldEpoch.get();
            narrativeExecutor.submit(() -> {
                if (worldEpoch.get() != epoch) return;
                String story = aiNarrator.narrate(eraPrompt);
                if (story != null && worldEpoch.get() == epoch) {
                    System.out.println("[时代晋升] " + eraLabel + "：" + story);
                    worldMapper.insertEvent(new GameEvent(storyYear, EventType.AI_NARRATIVE, story, 80));
                }
            });
        }
    }

    private void narrateCentury() {
        if (!narrateEnabled) return;
        if (aiNarrator == null || worldMapper == null) { return; }
        int endYear = world.getYear();
        int startYear = endYear - 99;
        StringBuilder prompt = new StringBuilder("以下是星球第 ")
                .append(startYear).append(" 到 ").append(endYear)
                .append(" 年发生的事件，请写成一段 100 字左右的历史叙事，")
                .append("风格像《银河系漫游指南》，只写叙事，不要分析，不要解释：\n");
        int majorCount = 0;
        for (GameEvent event : worldMapper.selectEvents()) {
            if (event.year() < startYear || event.year() > endYear
                    || event.type() == EventType.AI_NARRATIVE) {
                continue;
            }
            prompt.append("- 第 ").append(event.year()).append(" 年：")
                    .append(event.description()).append('\n');
            if (event.rarity() >= MajorEventRules.MAJOR_THRESHOLD) { majorCount++; }
        }
        if (majorCount == 0) { return; }
        if (narrativeExecutor == null) { return; }
        final int storyYear = endYear;
        final String centuryPrompt = prompt.toString();
        final long epoch = worldEpoch.get();
        narrativeExecutor.submit(() -> {
            if (worldEpoch.get() != epoch) return;
            String story = aiNarrator.narrate(centuryPrompt);
            if (story == null || worldEpoch.get() != epoch) { return; }
            System.out.println("[AI叙事] 第 " + storyYear + " 年：" + story);
            worldMapper.insertEvent(new GameEvent(storyYear, EventType.AI_NARRATIVE, story, AI_NARRATIVE_RARITY));
        });
    }

    public String getAiLevel() {
        return aiLevel;
    }

    public boolean setAiLevel(String level) {
        if (level == null) { return false; }
        String wanted = level.trim().toLowerCase();
        if (AI_LEVEL_NORMAL.equals(wanted)) {
            aiLevel = AI_LEVEL_NORMAL;
            return true;
        }
        if (AI_LEVEL_HIGH.equals(wanted)) {
            aiLevel = AI_LEVEL_HIGH;
            return true;
        }
        return false;
    }

    public int aiTickInterval() {
        return AI_LEVEL_HIGH.equals(aiLevel) ? AI_TICK_INTERVAL_HIGH : AI_TICK_INTERVAL;
    }

    private int topActiveCount() {
        return AI_LEVEL_HIGH.equals(aiLevel) ? TOP_ACTIVE_HIGH : TOP_ACTIVE_NORMAL;
    }

    private void aiTick() {
        List<Civilization> targets = aiDecisionTargets();
        if (targets.isEmpty()) { return; }
        int year = world.getYear();
        int maxLlm = topActiveCount();
        boolean useLlm = narrateEnabled && aiNarrator != null && narrativeExecutor != null && objectMapper != null;
        Set<Integer> playerIds = new LinkedHashSet<>(playerControlledCivIds());
        List<String> recentGlobalEvents = collectRecentGlobalEventTexts(year);
        ChronicleCouncilArenaService arena = resolvedArenaService();

        int llmCount = 0;
        for (Civilization civ : targets) {
            if (civ == null || civ.getPopulation() <= 0 || isPlayerControlledCiv(civ.getId())) { continue; }
            TechNode affordable = pickResearch(civ);
            AiStrategist.GeopoliticalBrief brief = strategist().buildBrief(
                    world, civ, currentEraIndex, resolvedIntrigueService(), affordable);
            if (useLlm && llmCount < maxLlm) {
                llmCount++;
                String sysPrompt = strategist().individualSystemPrompt();
                String hint = resolveArenaHintForBatch(arena, List.of(civ));
                String userPrompt = strategist().buildIndividualUserPrompt(
                        brief, civ.recentMemories(MEMORY_IN_PROMPT), recentGlobalEvents, hint, playerIds);
                final long epoch = worldEpoch.get();
                narrativeExecutor.submit(() -> {
                    if (worldEpoch.get() != epoch) return;
                    try {
                        String reply = aiNarrator.narrate(sysPrompt, userPrompt, AiNarrator.ModelTier.SMART, true);
                        if (reply != null && worldEpoch.get() == epoch) {
                            pendingAiReplies.add(reply);
                        }
                    } catch (Exception e) {
                    }
                });
            } else {
                // 非核心小国或无 API Key 模式下：零 Token 本地地缘战略决策
                AiStrategist.ValidatedDecision local = strategist().chooseLocalStrategicAction(brief, civ, world, random);
                applyValidatedDecision(year, civ, local, BG_AI_DECISION_RARITY);
            }
        }
    }

    private List<String> collectRecentGlobalEventTexts(int year) {
        List<String> recent = new ArrayList<>();
        List<GameEvent> all = worldMapper == null ? List.of() : worldMapper.selectEvents();
        for (int i = all.size() - 1; i >= 0 && recent.size() < 6; i--) {
            GameEvent e = all.get(i);
            if (e == null || e.type() == EventType.AI_NARRATIVE) continue;
            if (e.year() < year - aiTickInterval() * 2 || e.year() > year) continue;
            recent.add("[" + e.year() + "] " + e.description());
        }
        return recent;
    }

    private void tickMemoryConsolidation(int year) {
        boolean useLlm = narrateEnabled && aiNarrator != null && narrativeExecutor != null;
        int count = 0;
        for (Civilization c : world.aliveCivilizations()) {
            if (isPlayerControlledCiv(c.getId())) continue;
            if (c.getMemories().size() < 4 || year - c.getLastConsolidatedYear() < 50) continue;
            if (useLlm && count < topActiveCount()) {
                count++;
                String sys = strategist().consolidationSystemPrompt();
                DiplomacyIntrigueService intrigue = resolvedIntrigueService();
                List<DiplomacyIntrigueService.DiaryEntry> diaryEntries = intrigue == null
                        ? List.of() : intrigue.peekDiaryEntries(c.getId());
                String usr = strategist().buildConsolidationUserPrompt(c, c.recentMemories(8), diaryEntries);
                final long civId = c.getId();
                final long epoch = worldEpoch.get();
                narrativeExecutor.submit(() -> {
                    if (worldEpoch.get() != epoch) return;
                    try {
                        String summary = aiNarrator.narrate(sys, usr, AiNarrator.ModelTier.FAST, false);
                        if (summary != null && !summary.isBlank() && worldEpoch.get() == epoch) {
                            pendingConsolidations.add(new ConsolidationReply(civId, year, truncate(summary.trim(), 140)));
                        }
                    } catch (Exception e) {
                    }
                });
            } else {
                c.setConsolidatedMemory(strategist().consolidateLocal(c, world));
                c.setLastConsolidatedYear(year);
            }
        }
    }

    private void applyPendingConsolidations() {
        ConsolidationReply item;
        while ((item = pendingConsolidations.poll()) != null) {
            Civilization c = findCivilization(item.civId());
            if (c == null || c.getPopulation() <= 0) continue;
            c.setConsolidatedMemory(item.summary());
            c.setLastConsolidatedYear(item.year());
        }
    }

    private void recoverCredibility() {
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getCredibility() < 85) {
                c.adjustCredibility(2);
            }
        }
    }

    private String resolveArenaHintForBatch(ChronicleCouncilArenaService arena, List<Civilization> batch) {
        if (arena == null) return null;
        StringBuilder sb = new StringBuilder();
        for (Civilization c : batch) {
            ChronicleCouncilArenaService.ArenaBinding b = arena.getBindingForCiv(c.getId());
            if (b != null) {
                if (sb.length() == 0) sb.append("【竞技场模型人设参考】");
                sb.append(" ").append(c.getName()).append("->").append(b.provider()).append("/").append(b.model()).append("；");
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static final double DIPLOMACY_BASE_CHANCE = 0.035;
    private static final double DIPLOMACY_EXTREME_EXTRA = 0.025;
    private static final int DIPLOMACY_COOLDOWN_YEARS = 12;
    private static final int DIPLOMACY_ALLY_RELATION = 50;
    private static final int DIPLOMACY_RIVAL_RELATION = -50;
    private static final int DIPLOMACY_FRIEND_RELATION = 20;
    private static final int DIPLOMACY_HOSTILE_RELATION = -20;

    public enum DiplomacyAction {
        ALLIANCE("结盟", 75, "请求结盟"),
        GIFT("送礼", 60, "送来礼物"),
        MARRIAGE("联姻", 65, "请求联姻"),
        TRADE("通商", 65, "请求通商"),
        AID("请求援助", 60, "请求援助"),
        REQUEST("提要求", 55, "提出要求"),
        PROBE("试探", 50, "前来试探"),
        THREATEN("威胁", 70, "出言威胁"),
        ULTIMATUM("最后通牒", 85, "下最后通牒"),
        WAR("宣战", 90, "向你宣战");

        private final String label;
        private final int rarity;
        private final String summary;

        DiplomacyAction(String label, int rarity, String summary) {
            this.label = label;
            this.rarity = rarity;
            this.summary = summary;
        }

        public String getLabel() {
            return label;
        }

        public int getRarity() {
            return rarity;
        }

        public String getSummary() {
            return summary;
        }
    }

    public record PendingDiplomacy(long civId, String civName, String action, String actionLabel,
            String summary, String message, int year) {
    }

    private final Map<Integer, Deque<PendingDiplomacy>> pendingDiplomacyQueues = new ConcurrentHashMap<>();

    public void enqueueDiplomacy(int targetCivId, PendingDiplomacy proposal) {
        if (targetCivId <= 0 || proposal == null) { return; }
        stateLock.withWriteLock(() ->
                pendingDiplomacyQueues.computeIfAbsent(targetCivId, k -> new ArrayDeque<>()).addLast(proposal));
    }

    public PendingDiplomacy getPendingDiplomacy(int targetCivId) {
        return stateLock.withReadLock(() -> {
            Deque<PendingDiplomacy> queue = pendingDiplomacyQueues.get(targetCivId);
            return (queue == null || queue.isEmpty()) ? null : queue.peekFirst();
        });
    }

    public PendingDiplomacy getPendingDiplomacy() {
        return getPendingDiplomacy((int) PLAYER_CIV_ID);
    }

    public PendingDiplomacy pollPendingDiplomacy(int targetCivId) {
        return stateLock.withWriteLock(() -> {
            Deque<PendingDiplomacy> queue = pendingDiplomacyQueues.get(targetCivId);
            if (queue == null || queue.isEmpty()) { return null; }
            PendingDiplomacy head = queue.pollFirst();
            if (queue.isEmpty()) { pendingDiplomacyQueues.remove(targetCivId); }
            return head;
        });
    }

    public int pendingDiplomacyCount(int targetCivId) {
        return stateLock.withReadLock(() -> {
            Deque<PendingDiplomacy> queue = pendingDiplomacyQueues.get(targetCivId);
            return queue == null ? 0 : queue.size();
        });
    }

    public void clearDiplomacy() {
        pollPendingDiplomacy((int) PLAYER_CIV_ID);
    }

    public void clearDiplomacy(int targetCivId) {
        pollPendingDiplomacy(targetCivId);
    }

    private void checkDiplomacy(int year) {
        for (int targetCivId : playerControlledCivIds()) {
            Civilization player = world.findCivilization(targetCivId);
            if (player == null || player.getPopulation() <= 0) { continue; }
            int lastYear = lastDiplomacyYearByCiv.getOrDefault(targetCivId, -100);
            if (year - lastYear < DIPLOMACY_COOLDOWN_YEARS) { continue; }
            List<Civilization> neighbors = borderingCivilizations(player);
            if (neighbors.isEmpty()) { continue; }
            // 态势驱动主动外交：只有存在明确战略动机时才遣使（替代纯掷骰子）
            List<AiStrategist.ProactiveOffer> candidates = new ArrayList<>();
            for (Civilization envoy : neighbors) {
                AiStrategist.GeopoliticalBrief brief = strategist().buildBrief(
                        world, envoy, currentEraIndex, resolvedIntrigueService(), null);
                AiStrategist.ProactiveOffer offer = strategist().evaluateProactiveDiplomacy(
                        envoy, player, brief, chaosLevel, random);
                if (offer != null) {
                    candidates.add(offer);
                }
            }
            if (candidates.isEmpty() || random.nextDouble() >= 0.22) { continue; }

            AiStrategist.ProactiveOffer chosen = candidates.get(random.nextInt(candidates.size()));
            Civilization envoy = findCivilization(chosen.envoyCivId());
            if (envoy == null || envoy.getPopulation() <= 0) { continue; }
            lastDiplomacyYearByCiv.put(targetCivId, year);
            DiplomacyAction action = chosen.action();
            String message = chosen.customMessage() == null || chosen.customMessage().isBlank()
                    ? diplomacyMessage(envoy.getName(), action)
                    : chosen.customMessage();
            record(year, EventType.AI_EVENT, message, action.getRarity());
            enqueueDiplomacy(targetCivId, new PendingDiplomacy(envoy.getId(), envoy.getName(), action.name(),
                    action.getLabel(), action.getSummary(), message, year));
        }
    }

    private DiplomacyAction diplomacyActionFor(int relation) {
        if (relation > DIPLOMACY_ALLY_RELATION) {
            return pickDiplomacy(DiplomacyAction.ALLIANCE, DiplomacyAction.GIFT, DiplomacyAction.MARRIAGE);
        }
        if (relation > DIPLOMACY_FRIEND_RELATION) { return pickDiplomacy(DiplomacyAction.TRADE, DiplomacyAction.AID); }
        if (relation >= DIPLOMACY_HOSTILE_RELATION) {
            return pickDiplomacy(DiplomacyAction.REQUEST, DiplomacyAction.PROBE);
        }
        if (relation >= DIPLOMACY_RIVAL_RELATION) {
            return pickDiplomacy(DiplomacyAction.THREATEN, DiplomacyAction.ULTIMATUM);
        }
        return DiplomacyAction.WAR;
    }

    private DiplomacyAction pickDiplomacy(DiplomacyAction... options) {
        return options[random.nextInt(options.length)];
    }

    private static String diplomacyMessage(String civName, DiplomacyAction action) {
        return switch (action) {
            case ALLIANCE -> "【" + civName + "】遣使来朝，请求与【你】缔结同盟。";
            case GIFT -> "【" + civName + "】送来礼物，希望与【你】交好通商。";
            case MARRIAGE -> "【" + civName + "】派遣使团，请求与【你】联姻。";
            case TRADE -> "【" + civName + "】的商队抵达，请求与【你】通商。";
            case AID -> "【" + civName + "】遣使求援，希望【你】伸出援手。";
            case REQUEST -> "【" + civName + "】的使者提出要求，试探【你】的态度。";
            case PROBE -> "【" + civName + "】派来密使，试探【你】的虚实。";
            case THREATEN -> "【" + civName + "】的使者出言威胁，要【你】让步。";
            case ULTIMATUM -> "【" + civName + "】的使者要求你归还争议领土，否则宣战。";
            case WAR -> "【" + civName + "】撕毁和约，向你宣战！";
        };
    }

    private static final int CULTURE_ON_TECH_BREAKTHROUGH = 10;

    private void collectPoints() {
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() <= 0) { continue; }
            TerrainCalculator.TerrainStats terrain = terrainStatsOf(civilization);
            ClimateSystem.ClimateStats climate = ClimateSystem.climateStatsOf(world, civilization);
            double territory = civilization.getTerritory().size();
            double population = civilization.getPopulation();
            double tech = civilization.getTechLevel();
            double sabotageFactor = sabotageMultiplierOf(civilization);
            double foodMult = terrainYieldMultiplier(terrain.avgFood()) * climate.avgFoodMult() * sabotageFactor;
            double prodMult = terrainYieldMultiplier(terrain.avgProduction()) * climate.avgProdMult() * sabotageFactor;
            double sciMult = terrainYieldMultiplier(terrain.avgScience()) * climate.avgSciMult() * sabotageFactor;
            addPoints(civilization, Civilization.POINT_FOOD,
                    (territory * 3 + population / 10000.0) * foodMult);
            addPoints(civilization, Civilization.POINT_PRODUCTION,
                    (territory * 2 + population / 50000.0) * prodMult);
            addPoints(civilization, Civilization.POINT_MILITARY, territory + population / 100000.0);
            addPoints(civilization, Civilization.POINT_CULTURE,
                    territory + civilization.getPeaceYears() * 0.5);
            addPoints(civilization, Civilization.POINT_SCIENCE,
                    (population / 30000.0 + tech / 500.0) * sciMult);
            if (civilization.isWarThisYear()) {
                civilization.resetPeace();
            } else {
                civilization.addPeaceYear();
            }
            civilization.setWarThisYear(false);
        }
    }

    /** 供经济产点明细接口读取当前破坏减产倍率（1.0 表示无受灾）。 */
    public double sabotageFactorOf(Civilization civ) {
        return sabotageMultiplierOf(civ);
    }

    private double sabotageMultiplierOf(Civilization civ) {
        DiplomacyIntrigueService intrigue = resolvedIntrigueService();
        if (intrigue == null || civ == null || civ.getTerritory().isEmpty()) return 1.0;
        int sabotaged = 0;
        for (Integer rid : civ.getTerritory()) {
            if (intrigue.isRegionSabotaged(rid)) sabotaged++;
        }
        if (sabotaged == 0) return 1.0;
        double ratio = (double) sabotaged / civ.getTerritory().size();
        // 被破坏区域减产 60%，按受灾比例折算到整体产出
        return Math.max(0.4, 1.0 - 0.6 * ratio);
    }

    private TerrainCalculator.TerrainStats terrainStatsOf(Civilization civilization) {
        return TerrainCalculator.terrainStatsOf(world, civilization);
    }

    private static double terrainYieldMultiplier(double avgYield) {
        return TerrainCalculator.yieldMultiplier(avgYield);
    }

    private double terrainGrowthMultiplier(Civilization civilization) {
        double terrainMult = TerrainCalculator.terrainGrowthMultiplier(world, civilization);
        ClimateSystem.ClimateStats climate = ClimateSystem.climateStatsOf(world, civilization);
        double climateFactor = 0.55 * climate.avgHabMult() + 0.45 * climate.avgFoodMult();
        return clamp(terrainMult * climateFactor, 0.70, 1.35);
    }

    private static void addPoints(Civilization civilization, String type, double raw) {
        double gained = raw * civilization.getMultiplier(type);
        if (gained <= 0) { return; }
        civilization.accumulatePoints(type, gained);
    }

    private static final int RESOURCE_ENOUGH_PILLAR = 30;
    private static final double FAST_GROWTH_RATE = 0.02;
    private static final double CROWDING_RATIO = 0.9;
    private static final double TENSION_CLOSE_LOW = 0.7;
    private static final double TENSION_CLOSE_HIGH = 1.4;
    private static final int PRESTIGE_WIN_WAR = 30;
    private static final int PRESTIGE_LOSE_NATION = 50;
    private static final int PRESTIGE_NEW_CITY = 20;
    private static final int PRESTIGE_DECAY_PER_CENTURY = 2;
    private static final int PRESTIGE_ON_TECH_BREAKTHROUGH = 15;

    private void updateStateIndicators(int year) {
        if (year > 0 && year % 100 == 0) {
            for (Civilization civilization : world.getCivilizations()) {
                civilization.addPrestige(-PRESTIGE_DECAY_PER_CENTURY);
            }
        }
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() <= 0) { continue; }
            boolean atWar = civilization.isWarThisYear();
            boolean resourceEnough = civilization.getResource() >= RESOURCE_ENOUGH_PILLAR;

            boolean crowded = civilization.getPopulation() > capacityOf(civilization) * CROWDING_RATIO;
            int unrestDelta = 0;
            // 仅在真正资源匮乏/战争/超载/高混乱时增加民怨，取消“正常人口增长就涨民怨”的反直觉惩罚
            if (!resourceEnough) { unrestDelta += 1; }
            if (atWar) {
                unrestDelta += 2;
            } else if (resourceEnough && !crowded) {
                unrestDelta -= 2;
            }
            if (crowded) { civilization.addUnrestFractional(0.5); }
            if (chaosLevel > CHAOS_TIER_PANIC) { unrestDelta += 1; }
            civilization.addUnrest(unrestDelta);

            civilization.addCulture(atWar ? -5 : 1);

            civilization.addTension(tensionDelta(civilization, atWar));

            if (year > 0 && year % 20 == 0) {
                TerrainCalculator.TerrainStats terrain = terrainStatsOf(civilization);
                int sciDelta = terrain.avgScience() >= 2.5 ? 1 : (terrain.avgScience() <= 1.0 ? -1 : 0);
                int welfareDelta = terrain.avgFood() >= 3.0 ? 1 : (terrain.avgFood() <= 0.5 ? -1 : 0);
                int resourceDelta = terrain.avgProduction() >= 3.0 ? 1 : (terrain.avgProduction() <= 1.0 ? -1 : 0);
                if (sciDelta != 0 || welfareDelta != 0 || resourceDelta != 0) {
                    bumpPillars(civilization, sciDelta, welfareDelta, resourceDelta, 0);
                }
            }
        }
    }

    private int tensionDelta(Civilization civilization, boolean atWar) {
        int delta = atWar ? 20 : 0;
        List<Civilization> neighbors = borderingCivilizations(civilization);
        if (neighbors.isEmpty()) { return delta; }
        boolean anyClose = false;
        for (Civilization neighbor : neighbors) {
            double ratio = powerOf(civilization) / powerOf(neighbor);
            if (ratio >= TENSION_CLOSE_LOW && ratio <= TENSION_CLOSE_HIGH) {
                anyClose = true;
                break;
            }
        }
        return delta + (anyClose ? 1 : -1);
    }

    public void noteWar(Civilization first, Civilization second) {
        markWar(first);
        markWar(second);
    }

    private static void markWar(Civilization civilization) {
        if (civilization == null) { return; }
        civilization.resetPeace();
        civilization.setWarThisYear(true);
    }

    private static void noteNewCity(Civilization civilization) {
        if (civilization != null) { civilization.addPrestige(PRESTIGE_NEW_CITY); }
    }

    private static final int UNREST_CIVIL_WAR = 75;
    private static final int CULTURE_GOLDEN_AGE = 500;
    private static final int PRESTIGE_GREAT_PERSON = 300;
    private static final int TENSION_DIPLOMATIC_CRISIS = 90;
    private static final int RARITY_CIVIL_WAR = 90;
    private static final int RARITY_CULTURE_BOOM = 70;
    private static final int RARITY_GREAT_PERSON = 75;
    private static final int RARITY_DIPLOMATIC_CRISIS = 80;
    private static final double CIVIL_WAR_POPULATION_LOSS = 0.30;
    private static final int CIVIL_WAR_UNREST_RESET = 5;
    private static final int CULTURE_BOOM_TECH_GAIN = 50;
    private static final int CULTURE_BOOM_CULTURE_COST = 300;
    private static final int GREAT_PERSON_PRESTIGE_COST = 200;
    private static final int DIPLOMATIC_CRISIS_TENSION_RELIEF = 50;

    private enum EmergentKind {
        CIVIL_WAR, CULTURE_BOOM, GREAT_PERSON, DIPLOMATIC_CRISIS
    }

    private void checkEmergentEvents(int year) {
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() <= 0) { continue; }
            if (civilization.getUnrest() >= UNREST_CIVIL_WAR && year >= civilization.getEmergentCooldownUntil("CIVIL_WAR")) {
                triggerCivilWar(year, civilization);
            }
            if (civilization.getCulture() > CULTURE_GOLDEN_AGE && year >= civilization.getEmergentCooldownUntil("CULTURE_BOOM")) {
                triggerCultureBoom(year, civilization);
            }
            if (civilization.getPrestige() > PRESTIGE_GREAT_PERSON && year >= civilization.getEmergentCooldownUntil("GREAT_PERSON")) {
                triggerGreatPerson(year, civilization);
            }
            if (civilization.getTension() > TENSION_DIPLOMATIC_CRISIS && year >= civilization.getEmergentCooldownUntil("DIPLOMATIC_CRISIS")) {
                triggerDiplomaticCrisis(year, civilization);
            }
        }
    }

    private void triggerCivilWar(int year, Civilization civilization) {
        civilization.setEmergentCooldownUntil("CIVIL_WAR", year + EMERGENT_CD_CIVIL_WAR);
        InteractiveEventService iev = resolvedInteractiveEventService();
        if (isPlayerControlledCiv(civilization.getId()) && iev != null
                && iev.triggerForPlayer("UNREST", year)) {
            civilization.setUnrest(35);
            return;
        }
        long after = Math.max(1L,
                Math.round(civilization.getPopulation() * (1 - CIVIL_WAR_POPULATION_LOSS)));
        civilization.setPopulation(after);
        civilization.setUnrest(CIVIL_WAR_UNREST_RESET);
        writeEmergentEvent(year, civilization, EmergentKind.CIVIL_WAR,
                "【" + civilization.getName() + "】的农民揭竿而起，国王的军队倒戈，帝国一分为二。");
    }

    private void triggerCultureBoom(int year, Civilization civilization) {
        civilization.setEmergentCooldownUntil("CULTURE_BOOM", year + EMERGENT_CD_CULTURE_BOOM);
        civilization.setTechLevel(civilization.getTechLevel() + CULTURE_BOOM_TECH_GAIN);
        civilization.setCulture(Math.max(0, civilization.getCulture() - CULTURE_BOOM_CULTURE_COST));
        InteractiveEventService iev = resolvedInteractiveEventService();
        if (isPlayerControlledCiv(civilization.getId()) && iev != null) {
            iev.triggerForPlayer("CULTURE", year);
        }
        writeEmergentEvent(year, civilization, EmergentKind.CULTURE_BOOM,
                "【" + civilization.getName() + "】的诗人、哲学家云集，这个时代被后世称为黄金时代。");
    }

    private void triggerGreatPerson(int year, Civilization civilization) {
        civilization.setEmergentCooldownUntil("GREAT_PERSON", year + EMERGENT_CD_GREAT_PERSON);
        civilization.setPrestige(Math.max(0, civilization.getPrestige() - GREAT_PERSON_PRESTIGE_COST));
        InteractiveEventService iev = resolvedInteractiveEventService();
        if (isPlayerControlledCiv(civilization.getId()) && iev != null) {
            iev.triggerForPlayer("SCHOLAR", year);
        }
        writeEmergentEvent(year, civilization, EmergentKind.GREAT_PERSON,
                "【" + civilization.getName() + "】出了一位天才学者，他的学说将改变世界。");
    }

    private void triggerDiplomaticCrisis(int year, Civilization civilization) {
        civilization.setEmergentCooldownUntil("DIPLOMATIC_CRISIS", year + EMERGENT_CD_DIPLOMATIC_CRISIS);
        civilization.setTension(Math.max(0, civilization.getTension() - DIPLOMATIC_CRISIS_TENSION_RELIEF));
        InteractiveEventService iev = resolvedInteractiveEventService();
        if (isPlayerControlledCiv(civilization.getId()) && iev != null) {
            iev.triggerForPlayer("BORDER", year);
        }
        writeEmergentEvent(year, civilization, EmergentKind.DIPLOMATIC_CRISIS,
                "【" + civilization.getName() + "】与邻国因边境争端剑拔弩张，一场外交危机就此爆发。");
    }

    private void writeEmergentEvent(int year, Civilization civilization, EmergentKind kind,
            String fallback) {
        boolean isPlayerOrNear = isPlayerControlledCiv(civilization.getId()) || isNeighborOrAllyOfPlayer(civilization);
        if (!isPlayerOrNear) {
            if (year - lastGlobalAiEmergentYear < AI_EMERGENT_GLOBAL_COOLDOWN) {
                return;
            }
            lastGlobalAiEmergentYear = year;
        }
        final int rarity = isPlayerOrNear ? rarityOf(kind) : AI_EMERGENT_RARITY_BACKGROUND;
        if (!narrateEnabled || aiNarrator == null || narrativeExecutor == null || worldMapper == null) {
            record(year, EventType.AI_EVENT, fallback, rarity);
            return;
        }
        final String prompt = emergentPrompt(kind, civilization);
        final int eventYear = year;
        final long epoch = worldEpoch.get();
        narrativeExecutor.submit(() -> {
            if (worldEpoch.get() != epoch) return;
            String story = null;
            try {
                story = aiNarrator.narrate(prompt);
            } catch (Exception e) {
            }
            if (worldEpoch.get() != epoch) return;
            if (story == null || story.isBlank()) { story = fallback; }
            worldMapper.insertEvent(new GameEvent(eventYear, EventType.AI_EVENT, story.trim(), rarity));
        });
    }

    private boolean isNeighborOrAllyOfPlayer(Civilization civ) {
        if (civ == null) return false;
        for (int pid : playerControlledCivIds()) {
            Civilization p = world.findCivilization(pid);
            if (p == null || p.getPopulation() <= 0) continue;
            if (p.isAlliedWith(civ.getId()) || world.borderRegionBetween(p, civ) != null || world.borderRegionBetween(civ, p) != null) {
                return true;
            }
        }
        return false;
    }

    private static int rarityOf(EmergentKind kind) {
        return switch (kind) {
            case CIVIL_WAR -> RARITY_CIVIL_WAR;
            case CULTURE_BOOM -> RARITY_CULTURE_BOOM;
            case GREAT_PERSON -> RARITY_GREAT_PERSON;
            case DIPLOMATIC_CRISIS -> RARITY_DIPLOMATIC_CRISIS;
        };
    }

    private static String emergentPrompt(EmergentKind kind, Civilization civilization) {
        String name = civilization.getName();
        return switch (kind) {
            case CIVIL_WAR -> "星球演化模拟器：文明「" + name + "」民怨沸腾，农民揭竿而起、军队倒戈，"
                    + "帝国一分为二，人口锐减三成。请用一句 30 字左右、有画面感的中文写出这件事，"
                    + "风格像《银河系漫游指南》，只写叙事，不要分析，不要解释。";
            case CULTURE_BOOM -> "星球演化模拟器：文明「" + name + "」文化空前繁荣，诗人与哲学家云集，"
                    + "科技也随之跃进。请用一句 30 字左右、有画面感的中文写出这个黄金时代，"
                    + "风格像《银河系漫游指南》，只写叙事，不要分析，不要解释。";
            case GREAT_PERSON -> "星球演化模拟器：文明「" + name + "」出了一位天才学者，"
                    + "他的学说将改变世界。请用一句 30 字左右、有画面感的中文写出这件事，"
                    + "风格像《银河系漫游指南》，只写叙事，不要分析，不要解释。";
            case DIPLOMATIC_CRISIS -> "星球演化模拟器：文明「" + name + "」与邻国的关系骤然紧张到临界点，"
                    + "一场外交危机爆发。请编一个具体的外交危机（谁和谁、因为什么），"
                    + "用一句 30 字左右的中文写出来，只写叙事，不要分析，不要解释。";
        };
    }

    public static final int CHAOS_MAX = 100;
    private static final int CHAOS_SINGLE_ACTION_CAP = 30;
    private static final int CHAOS_TIER_WARN = 20;
    private static final int CHAOS_TIER_PANIC = 50;
    private static final int CHAOS_TIER_COLLAPSE = 80;
    private static final double CHAOS_COALITION_CHANCE = 0.10;
    private static final double CHAOS_ALLIANCE_CHANCE = 0.20;
    private static final int CHAOS_COALITION_MIN = 3;
    private static final int CHAOS_COALITION_MAX = 5;
    private static final double CHAOS_REVOLT_CHANCE = 0.05;
    private static final int RARITY_CHAOS_THRESHOLD = 70;
    private static final int RARITY_CHAOS_COALITION = 80;
    private static final int RARITY_CHAOS_ALLIANCE = 90;
    private static final int CHAOS_PEACE_GRACE_YEARS = 50;

    private int chaosLevel;
    private int chaosAccumulated;
    private String chaosAccumulatedReason;
    private int playerPeaceYears;
    private final Set<Long> coalitionMembers = new LinkedHashSet<>();

    public int getChaosLevel() {
        return chaosLevel;
    }

    public void setChaosLevel(int level) {
        chaosLevel = Math.max(0, Math.min(CHAOS_MAX, level));
    }

    public void beginChaos() {
        chaosAccumulated = 0;
        chaosAccumulatedReason = null;
    }

    public void addChaos(int delta, String reason) {
        if (delta == 0) { return; }
        int applied = delta;
        if (applied > 0) {
            applied = Math.min(applied, CHAOS_SINGLE_ACTION_CAP);
            applied = Math.min(applied, Math.max(0, CHAOS_SINGLE_ACTION_CAP - chaosAccumulated));
        }
        if (applied == 0) {
            if (reason != null && chaosAccumulatedReason == null) { chaosAccumulatedReason = reason; }
            return;
        }
        chaosAccumulated += applied;
        if (reason != null) { chaosAccumulatedReason = reason; }
    }

    public String consumeChaosChange() {
        if (chaosAccumulated == 0) {
            chaosAccumulatedReason = null;
            return null;
        }
        int delta = chaosAccumulated;
        String reason = chaosAccumulatedReason;
        chaosAccumulated = 0;
        chaosAccumulatedReason = null;
        applyChaos(delta);
        return (delta > 0 ? "+" : "") + delta + "（" + (reason == null ? "未知行为" : reason) + "）";
    }

    private void applyChaos(int delta) {
        int before = chaosLevel;
        chaosLevel = Math.max(0, Math.min(CHAOS_MAX, before + delta));
        if (chaosLevel == before) { return; }
        int year = world.getYear();
        chaosCrossed(year, before, chaosLevel, CHAOS_TIER_WARN, "世界开始注意到【你】的异常行为。");
        chaosCrossed(year, before, chaosLevel, CHAOS_TIER_PANIC, "各国开始恐惧【你】，同盟正在酝酿。");
        chaosCrossed(year, before, chaosLevel, CHAOS_TIER_COLLAPSE, "天下共讨之——所有国家视【你】为威胁。");
    }

    private void chaosCrossed(int year, int before, int after, int threshold, String text) {
        if (before < threshold && after >= threshold) {
            record(year, EventType.AI_EVENT, text, RARITY_CHAOS_THRESHOLD);
        }
    }

    private void applyChaosEffects(int year) {
        List<Civilization> players = new ArrayList<>();
        for (int pid : playerControlledCivIds()) {
            Civilization c = world.findCivilization(pid);
            if (c != null && c.getPopulation() > 0) players.add(c);
        }
        if (players.isEmpty()) { return; }
        boolean anyWar = players.stream().anyMatch(Civilization::isWarThisYear);
        if (anyWar) {
            playerPeaceYears = 0;
        } else {
            playerPeaceYears++;
        }
        if (playerPeaceYears > CHAOS_PEACE_GRACE_YEARS && playerPeaceYears % 10 == 0) { applyChaos(-2); }
        int chaos = chaosLevel;

        for (Civilization player : players) {
            if (chaos >= CHAOS_TIER_WARN) {
                for (Civilization civilization : world.getCivilizations()) {
                    if (civilization.getPopulation() > 0 && !isPlayerControlledCiv(civilization.getId())) {
                        civilization.adjustRelation(player.getId(), -1);
                    }
                }
            }
            if (chaos >= CHAOS_TIER_COLLAPSE) {
                if (random.nextDouble() < CHAOS_ALLIANCE_CHANCE) { launchChaosWar(year, player, null); }
            } else if (chaos >= CHAOS_TIER_PANIC) {
                if (random.nextDouble() < CHAOS_COALITION_CHANCE) {
                    int size = CHAOS_COALITION_MIN
                            + random.nextInt(CHAOS_COALITION_MAX - CHAOS_COALITION_MIN + 1);
                    launchChaosWar(year, player, pickCoalition(player, size));
                }
            }
            if (chaos > CHAOS_TIER_PANIC) { player.addUnrest(2); }
            if (chaos > CHAOS_TIER_COLLAPSE) { revoltRegions(year, player); }
        }
        if (chaos < CHAOS_TIER_PANIC && !coalitionMembers.isEmpty()) { coalitionMembers.clear(); }
    }

    private List<Civilization> pickCoalition(Civilization player, int size) {
        List<Civilization> neighbors = borderingCivilizations(player);
        Collections.shuffle(neighbors, random);
        return new ArrayList<>(neighbors.subList(0, Math.min(size, neighbors.size())));
    }

    private void launchChaosWar(int year, Civilization player, List<Civilization> members) {
        List<Civilization> coalition = new ArrayList<>();
        if (members == null) {
            for (Civilization civilization : world.getCivilizations()) {
                if (civilization.getPopulation() > 0 && !isPlayerControlledCiv(civilization.getId())) {
                    coalition.add(civilization);
                }
            }
        } else {
            coalition.addAll(members);
        }
        if (coalition.isEmpty()) { return; }
        boolean allOut = members == null;
        StringBuilder names = new StringBuilder();
        for (Civilization member : coalition) {
            names.append("【").append(member.getName()).append("】");
            member.adjustRelation(player.getId(), -50);
            coalitionMembers.add(member.getId());
        }
        record(year, EventType.WAR,
                (allOut ? "天下共讨之——" : "") + names
                        + (allOut ? "同时向【你】宣战。" : "结成反【你】同盟，联军压境。"),
                allOut ? RARITY_CHAOS_ALLIANCE : RARITY_CHAOS_COALITION);
        for (Civilization member : coalition) {
            resolveWar(year, member, player);
        }
    }

    private void revoltRegions(int year, Civilization player) {
        List<Integer> lost = new ArrayList<>();
        for (Integer regionId : new ArrayList<>(player.getTerritory())) {
            Region region = world.getRegionMap().get(regionId);
            if (region == null) { continue; }
            if (random.nextDouble() < CHAOS_REVOLT_CHANCE) {
                region.setOwnerCivId(Region.UNOWNED);
                player.removeRegion(regionId);
                lost.add(regionId);
            }
        }
        if (lost.isEmpty()) { return; }
        List<String> nameList = new ArrayList<>();
        for (Integer regionId : lost) {
            Region region = world.getRegionMap().get(regionId);
            if (region != null) { nameList.add(region.getName()); }
        }
        record(year, EventType.AI_EVENT, "【你】的领土爆发叛乱：" + String.join("、", nameList) + "脱离了你的统治。",
                RARITY_CHAOS_COALITION);
    }

    private List<Civilization> aiDecisionTargets() {
        Set<Long> picked = new LinkedHashSet<>();
        for (Long id : coalitionMembers) {
            Civilization member = findCivilization(id);
            if (member != null && member.getPopulation() > 0) { picked.add(id); }
        }
        for (int playerCivId : playerControlledCivIds()) {
            Civilization player = world.findCivilization(playerCivId);
            if (player != null && player.getPopulation() > 0) {
                for (Civilization neighbor : borderingCivilizations(player)) {
                    if (!isPlayerControlledCiv(neighbor.getId())) { picked.add(neighbor.getId()); }
                    if (picked.size() >= AI_DECISION_BATCH) { break; }
                }
            }
            if (picked.size() >= AI_DECISION_BATCH) { break; }
        }
        List<Civilization> byActivity = new ArrayList<>();
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() > 0 && !isPlayerControlledCiv(civilization.getId())) {
                byActivity.add(civilization);
            }
        }
        byActivity.sort((x, y) -> Long.compare(activityScore(y), activityScore(x)));
        for (int i = 0; i < Math.min(topActiveCount(), byActivity.size()); i++) {
            picked.add(byActivity.get(i).getId());
        }
        List<Civilization> result = new ArrayList<>();
        for (Long id : picked) {
            Civilization civilization = findCivilization(id);
            if (civilization != null && civilization.getPopulation() > 0) { result.add(civilization); }
        }
        return result;
    }

    private static long activityScore(Civilization civilization) {
        return (long) civilization.getTerritory().size() * 1000L
                + civilization.totalPoints()
                + civilization.getPopulation() / 1000L;
    }

    static String eraTheme(int eraIndex) {
        if (eraIndex <= 1) { return "迁徙、狩猎、发现火"; }
        if (eraIndex <= 3) { return "定居、种地、修渠"; }
        if (eraIndex <= 5) { return "建城、立法、哲学"; }
        if (eraIndex <= 7) { return "封建、宗教、联姻"; }
        if (eraIndex <= 9) { return "殖民、工厂、民族主义"; }
        return "冷战、科技竞赛、全球化";
    }

    static double warChanceFactor(Civilization civilization) {
        return switch (civilization.getPersonality() == null ? "" : civilization.getPersonality()) {
            case Civilization.PERSONALITY_WARMONGER -> 3.0;
            case Civilization.PERSONALITY_PACIFIST -> 0.3;
            case Civilization.PERSONALITY_ZEALOT -> 1.5;
            default -> 1.0;
        };
    }

    static double productionFactor(Civilization civilization) {
        return Civilization.PERSONALITY_MERCHANT.equals(civilization.getPersonality()) ? 1.3 : 1.0;
    }

    static double populationGrowthFactor(Civilization civilization) {
        return Civilization.PERSONALITY_ZEALOT.equals(civilization.getPersonality()) ? 1.2 : 1.0;
    }

    static double techGrowthFactor(Civilization civilization) {
        return Civilization.PERSONALITY_SCIENTIST.equals(civilization.getPersonality()) ? 2.0 : 1.0;
    }

    static boolean prefersBranch(String personality, String branch) {
        return switch (personality == null ? "" : personality) {
            case Civilization.PERSONALITY_WARMONGER -> TechTree.BRANCH_MILITARY.equals(branch);
            case Civilization.PERSONALITY_SCIENTIST -> TechTree.BRANCH_SPACE.equals(branch);
            case Civilization.PERSONALITY_MERCHANT, Civilization.PERSONALITY_EXPANSIONIST ->
                    TechTree.BRANCH_ECONOMY.equals(branch);
            case Civilization.PERSONALITY_ZEALOT -> TechTree.BRANCH_SOCIETY.equals(branch);
            case Civilization.PERSONALITY_PACIFIST -> TechTree.BRANCH_ECONOMY.equals(branch)
                    || TechTree.BRANCH_SOCIETY.equals(branch);
            default -> false;
        };
    }

    static String personalityHint(String personality) {
        return switch (personality == null ? "" : personality) {
            case Civilization.PERSONALITY_WARMONGER -> "好战：倾向主动开战、抢占邻国";
            case Civilization.PERSONALITY_PACIFIST -> "和平：尽量避免开战，倾向结盟与内政";
            case Civilization.PERSONALITY_SCIENTIST -> "科技至上：倾向发展科技与研究";
            case Civilization.PERSONALITY_MERCHANT -> "商业：倾向发展经济与资源";
            case Civilization.PERSONALITY_ZEALOT -> "宗教：人口增长快，对异教文明敌意明显";
            case Civilization.PERSONALITY_EXPANSIONIST -> "扩张：倾向不断占领新领土";
            default -> "均衡";
        };
    }

    private static final int MEMORY_IN_PROMPT = 5;
    private static final int MEMORY_TEXT_LIMIT = 40;

    private void remember(Civilization civilization, int year, String type, Civilization target,
            String description, double sentiment) {
        if (civilization == null) { return; }
        double clamped = Math.max(-1.0, Math.min(1.0, sentiment));
        civilization.remember(new Memory(year, type,
                target == null ? 0 : (int) target.getId(),
                description == null ? "" : description, clamped));
    }

    private void tickGoals(int year) {
        advanceGoalProgress(year);
        if (year <= 0 || year % GOAL_UPDATE_INTERVAL != 0) { return; }
        if (!narrateEnabled || aiNarrator == null || narrativeExecutor == null || objectMapper == null) { return; }
        boolean refreshLong = year % LONG_GOAL_UPDATE_INTERVAL == 0;
        List<Civilization> targets = new ArrayList<>();
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() > 0 && !isPlayerControlledCiv(civilization.getId())) {
                targets.add(civilization);
            }
        }
        for (int i = 0; i < targets.size(); i += GOALS_PER_BATCH) {
            List<Civilization> batch = new ArrayList<>(
                    targets.subList(i, Math.min(targets.size(), i + GOALS_PER_BATCH)));
            final String prompt = buildGoalPrompt(batch, refreshLong);
            final boolean withLong = refreshLong;
            final long epoch = worldEpoch.get();
            narrativeExecutor.submit(() -> {
                if (worldEpoch.get() != epoch) return;
                try {
                    String reply = aiNarrator.narrate(prompt);
                    if (reply != null && worldEpoch.get() == epoch) { pendingGoals.add(new GoalReply(withLong, reply)); }
                } catch (Exception e) {
                }
            });
        }
    }

    private void advanceGoalProgress(int year) {
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() <= 0
                    || civilization.getShortTermGoal() == null
                    || civilization.getShortTermGoal().isBlank()) {
                continue;
            }
            int next = civilization.getGoalProgress() + 1 + random.nextInt(3);
            if (next >= Civilization.GOAL_PROGRESS_MAX) {
                civilization.setGoalProgress(0);
                civilization.addPoints(Civilization.POINT_SCIENCE, GOAL_REWARD_SCIENCE_POINTS);
                record(year, EventType.AI_EVENT,
                        civilization.getName() + "达成了目标「" + civilization.getShortTermGoal()
                                + "」（科学点 +" + GOAL_REWARD_SCIENCE_POINTS + "）", AI_EVENT_RARITY);
                civilization.setShortTermGoal("");
            } else {
                civilization.setGoalProgress(next);
            }
        }
    }

    private String describeCivBrief(Civilization c) {
        return "id=" + c.getId() + ",名=" + c.getName() + ",性格=" + c.personalityLabel()
                + ",人口=" + c.getPopulation() + ",科技=" + c.getTechLevel()
                + ",领土=" + c.getTerritory().size() + "块,四柱=" + c.getScience() + '/'
                + c.getWelfare() + '/' + c.getResource() + '/' + c.getMilitary();
    }

    private String buildGoalPrompt(List<Civilization> batch, boolean refreshLong) {
        String longField = refreshLong ? ",\"longTermGoal\":\"8~16字的长期方向\"" : "";
        StringBuilder sb = new StringBuilder("""
                你是星球演化模拟器的世界导演。给下面每个文明定一个当前目标，只输出 JSON，不要解释或代码块。
                格式：{"goals":[{"civId":2,"shortTermGoal":"8~16字的目标"%s}]}
                最多 %d 个，贴合性格、记忆与对外关系。
                年份=%d | 时代=%s
                """.formatted(longField, GOALS_PER_BATCH, world.getYear(), ERAS[currentEraIndex]));
        for (Civilization c : batch) {
            sb.append("- ").append(describeCivBrief(c)).append('\n');
            if (c.getLongTermGoal() != null && !c.getLongTermGoal().isBlank()) sb.append("  长期目标:").append(c.getLongTermGoal()).append('\n');
            StringBuilder rel = new StringBuilder();
            c.getRelations().forEach((id, v) -> rel.append("id=").append(id).append(':').append(v).append(' '));
            sb.append("  关系:").append(rel.length() == 0 ? "无" : rel.toString().trim()).append('\n');
            for (Memory m : c.recentMemories(MEMORY_IN_PROMPT)) {
                sb.append("  记忆[").append(m.year()).append(' ').append(m.type()).append("→").append(m.targetCivId())
                        .append("] ").append(truncate(m.description(), MEMORY_TEXT_LIMIT)).append('\n');
            }
        }
        return sb.toString();
    }

    private void applyPendingGoals() {
        GoalReply reply;
        while ((reply = pendingGoals.poll()) != null) {
            try {
                applyGoalReply(reply);
            } catch (Exception e) {
                System.out.println("[国家目标] 回复无法处理，已跳过：" + e.getMessage());
            }
        }
    }

    private void applyGoalReply(GoalReply item) throws Exception {
        JsonNode root = parseJsonObject(item.reply());
        JsonNode goals = root.path("goals");
        if (!goals.isArray()) { return; }
        int applied = 0;
        for (JsonNode node : goals) {
            if (applied >= GOALS_PER_BATCH) {
                break;   // 一批最多 5 个，多余的直接丢弃
            }
            Civilization civilization = findCivilization(node.path("civId").asLong(-1));
            if (civilization == null || isPlayerControlledCiv(civilization.getId())
                    || civilization.getPopulation() <= 0) {
                continue;
            }
            String shortGoal = node.path("shortTermGoal").asText("").trim();
            String longGoal = node.path("longTermGoal").asText("").trim();
            if (!shortGoal.isEmpty()) {
                civilization.setShortTermGoal(shortGoal);
                civilization.setGoalProgress(0);
            }
            if (item.refreshLong() && !longGoal.isEmpty()) { civilization.setLongTermGoal(longGoal); }
            applied++;
        }
        if (applied > 0) { System.out.println("[国家目标] 已更新 " + applied + " 个文明的目标"); }
    }

    private static final int REASON_TEXT_LIMIT = 30;

    private Memory mostRelevantMemory(Civilization civilization, Civilization target) {
        if (civilization == null) { return null; }
        List<Memory> all = civilization.getMemories();
        if (target != null) {
            for (int i = all.size() - 1; i >= 0; i--) {
                if (all.get(i).targetCivId() == target.getId()) { return all.get(i); }
            }
        }
        return all.isEmpty() ? null : all.get(all.size() - 1);
    }

    private String backgroundOf(Civilization actor, Civilization target) {
        if (actor == null) { return "不明"; }
        StringBuilder sb = new StringBuilder(actor.personalityLabel());
        if (target != null) {
            sb.append("，对").append(target.getName()).append("关系")
                    .append(actor.relationTo(target.getId()));
            Memory cause = mostRelevantMemory(actor, target);
            if (cause != null && !cause.description().isBlank()) {
                sb.append("，因").append(cause.year()).append("年")
                        .append(truncate(cause.description(), REASON_TEXT_LIMIT));
            }
        }
        return sb.toString();
    }

    private Civilization worstRivalOf(Civilization civilization, Civilization excludeA, Civilization excludeB) {
        Civilization worst = null;
        int lowest = Integer.MAX_VALUE;
        for (Civilization other : world.getCivilizations()) {
            if (other.getPopulation() <= 0 || other.getId() == civilization.getId()) { continue; }
            if (excludeA != null && other.getId() == excludeA.getId()) { continue; }
            if (excludeB != null && other.getId() == excludeB.getId()) { continue; }
            int relation = civilization.relationTo(other.getId());
            if (relation < lowest) {
                lowest = relation;
                worst = other;
            }
        }
        return worst;
    }

    static String goalDirection(Civilization civilization) {
        if (civilization.getShortTermGoal() != null && !civilization.getShortTermGoal().isBlank()) {
            return civilization.getShortTermGoal();
        }
        int science = civilization.getScience();
        int welfare = civilization.getWelfare();
        int resource = civilization.getResource();
        int military = civilization.getMilitary();
        int lowest = Math.min(Math.min(science, welfare), Math.min(resource, military));
        if (lowest == science) { return "科技"; }
        if (lowest == welfare) { return "民生"; }
        if (lowest == resource) { return "资源"; }
        return "军备";
    }

    static String truncate(String text, int limit) {
        if (text == null) { return ""; }
        return text.length() <= limit ? text : text.substring(0, limit) + "…";
    }

    private List<Civilization> borderingCivilizations(Civilization civilization) {
        List<Civilization> result = new ArrayList<>();
        if (civilization == null) { return result; }
        Set<Long> owners = new LinkedHashSet<>();
        for (Integer regionId : civilization.getTerritory()) {
            Region region = world.getRegionMap().get(regionId);
            if (region == null) { continue; }
            for (Integer neighborId : region.getNeighbors()) {
                Region neighbor = world.getRegionMap().get(neighborId);
                if (neighbor == null) { continue; }
                int owner = neighbor.getOwnerCivId();
                if (owner > 0 && owner != civilization.getId()) { owners.add((long) owner); }
            }
        }
        for (Long ownerId : owners) {
            Civilization owner = findCivilization(ownerId);
            if (owner != null && owner.getPopulation() > 0) { result.add(owner); }
        }
        return result;
    }

    private static final int PILLAR_CRISIS = 20;

    private static final int REPAIR_GAIN = 15;
    private static final int REPAIR_SPILL = 1;

    private static boolean needsRepair(Civilization civilization) {
        return Math.min(Math.min(civilization.getScience(), civilization.getWelfare()),
                Math.min(civilization.getResource(), civilization.getMilitary())) < PILLAR_CRISIS;
    }

    private static void bumpPillars(Civilization civilization, int science, int welfare, int resource,
            int military) {
        civilization.setScience(civilization.getScience() + science);
        civilization.setWelfare(civilization.getWelfare() + welfare);
        civilization.setResource(civilization.getResource() + resource);
        civilization.setMilitary(civilization.getMilitary() + military);
    }

    private String buildAiTickPrompt(List<Civilization> batch) {
        int year = world.getYear(), interval = aiTickInterval();
        StringBuilder sb = new StringBuilder("""
                你是星球演化模拟器的世界导演。输出接下来 %d 年的 1~3 条 worldEvents 与本批文明 civDecisions（只输出 JSON）。
                格式：{"worldEvents":[{"name":"","description":"","affectedCivIds":[2],"effects":{"tech":0,"population":0,"resources":0}}],"civDecisions":[{"civId":2,"action":"attack|ally|betray|research|expand|develop|migrate|nothing","targetCivId":0,"decision":"","effects":{"tech":0}}]}
                规则：最多 %d 国；任一柱<20 必须修复内政；符合性格与记忆；禁止给玩家文明 %s 写决策。
                年份=%d | 时代=%s(%s) | 全球资源=%d
                本轮文明：
                """.formatted(interval, AI_DECISION_BATCH, playerControlledCivIds(), year,
                ERAS[currentEraIndex], eraTheme(currentEraIndex), Math.round(resources)));
        for (Civilization c : batch) {
            if (c.getPopulation() <= 0) continue;
            sb.append("  ").append(describeCivBrief(c)).append("（").append(personalityHint(c.getPersonality())).append("）")
                    .append(isPlayerControlledCiv(c.getId()) ? "（玩家，跳过）" : "").append('\n');
            for (Memory m : c.recentMemories(MEMORY_IN_PROMPT)) {
                sb.append("    记忆[").append(m.year()).append(' ').append(m.type()).append("→").append(m.targetCivId())
                        .append("] ").append(truncate(m.description(), MEMORY_TEXT_LIMIT)).append('\n');
            }
        }
        sb.append("近期事件：\n");
        boolean hasEvent = false;
        for (GameEvent e : worldMapper.selectEvents()) {
            if (e.year() < year - AI_TICK_INTERVAL || e.year() > year || e.type() == EventType.AI_NARRATIVE) continue;
            sb.append("  [").append(e.year()).append("] ").append(e.description()).append('\n');
            hasEvent = true;
        }
        if (!hasEvent) sb.append("  （无）\n");
        return sb.toString();
    }

    private void applyPendingAiReplies() {
        String reply;
        while ((reply = pendingAiReplies.poll()) != null) {
            try {
                applyAiReply(reply);
            } catch (Exception e) {
                System.out.println("[AI演化] 回复无法处理，已跳过：" + e.getMessage());
            }
        }
    }

    private void applyAiReply(String reply) throws Exception {
        JsonNode root = parseJsonObject(reply);
        int year = world.getYear();
        // 兼容独立单文明第一人称 JSON（AI 大脑 2.0）
        if (root.has("civId") && root.has("action") && !root.has("civDecisions")) {
            applyCivDecision(year, root);
            return;
        }
        JsonNode worldEvents = root.path("worldEvents");
        if (worldEvents.isArray()) {
            for (JsonNode event : worldEvents) {
                applyWorldEvent(year, event);
            }
        }
        JsonNode civDecisions = root.path("civDecisions");
        if (civDecisions.isArray()) {
            for (JsonNode decision : civDecisions) {
                applyCivDecision(year, decision);
            }
        }
    }

    private JsonNode parseJsonObject(String reply) throws Exception {
        String json = AiNarrator.extractJson(reply);
        if (json == null) throw new IllegalArgumentException("没有找到 JSON 对象");
        return objectMapper.readTree(json);
    }

    private void applyWorldEvent(int year, JsonNode event) {
        String name = event.path("name").asText("").trim();
        String description = event.path("description").asText("").trim();
        String text = name.isEmpty() ? description
                : (description.isEmpty() ? name : name + "：" + description);
        if (text.isEmpty()) { return; }
        JsonNode effects = event.path("effects");
        long populationDelta = clamp(effects.path("population").asLong(0), -AI_EFFECT_LIMIT, AI_EFFECT_LIMIT);
        int techDelta = (int) clamp(effects.path("tech").asLong(0), -AI_EFFECT_LIMIT, AI_EFFECT_LIMIT);
        double resourceDelta = clamp(effects.path("resources").asDouble(0), -AI_EFFECT_LIMIT, AI_EFFECT_LIMIT);
        JsonNode affected = event.path("affectedCivIds");
        if (affected.isArray()) {
            for (JsonNode idNode : affected) {
                Civilization civilization = findCivilization(idNode.asLong(-1));
                if (civilization != null && civilization.getPopulation() > 0) {
                    applyEffects(year, civilization, populationDelta, techDelta);
                }
            }
        }
        if (resourceDelta != 0) { resources = clamp(resources + resourceDelta, 0, MAX_STOCK); }
        record(year, EventType.AI_EVENT, text, AI_EVENT_RARITY);
        int plantedBy = 0;
        if (affected.isArray()) {
            for (JsonNode idNode : affected) {
                Civilization civ = findCivilization(idNode.asLong(-1));
                if (civ != null && civ.getPopulation() > 0) {
                    plantedBy = (int) civ.getId();
                    break;
                }
            }
        }
        considerSeed(plantedBy, "世界事件：" + text);
    }

    private void applyCivDecision(int year, JsonNode decision) {
        Civilization civilization = findCivilization(decision.path("civId").asLong(-1));
        if (civilization == null || isPlayerControlledCiv(civilization.getId())
                || civilization.getPopulation() <= 0) {
            return;
        }
        DiplomacyIntrigueService intrigue = resolvedIntrigueService();
        TechNode affordable = pickResearch(civilization);
        AiStrategist.GeopoliticalBrief brief = strategist().buildBrief(
                world, civilization, currentEraIndex, intrigue, affordable);
        Set<Integer> playerIds = new LinkedHashSet<>(playerControlledCivIds());
        AiStrategist.ValidatedDecision validated = strategist().validateAndSanitize(
                world, civilization, decision, brief, intrigue, playerIds);
        applyValidatedDecision(year, civilization, validated, AI_EVENT_RARITY);
    }

    private void applyValidatedDecision(int year, Civilization civilization,
            AiStrategist.ValidatedDecision v, int rarity) {
        if (civilization == null || v == null || civilization.getPopulation() <= 0) { return; }
        DiplomacyIntrigueService intrigue = resolvedIntrigueService();
        // 把真实推演与密谋写入文明秘密日记（替代写死假模板）
        if (!v.secretPlan().isBlank()) {
            civilization.setSecretPlan(v.secretPlan());
        }
        if (intrigue != null && (!v.thought().isBlank() || !v.secretPlan().isBlank())) {
            String diaryThought = v.thought().isBlank() ? v.secretPlan() : v.thought();
            String diaryIntent = v.secretPlan().isBlank() ? v.action() : v.secretPlan();
            intrigue.recordStrategicDiary(civilization.getId(), year, diaryThought, diaryIntent);
        }

        String thoughtNote = v.thought().isBlank() ? "" : "（" + truncate(v.thought(), 26) + "）";
        switch (v.action()) {
            case "repair" -> {
                repairPillar(civilization);
                record(year, EventType.AI_EVENT,
                        "【" + civilization.getName() + "】专注修复内政【" + goalDirection(civilization) + "】"
                                + thoughtNote, rarity);
            }
            case "ally" -> {
                Civilization ally = findCivilization(v.targetCivId());
                if (ally == null || ally.getPopulation() <= 0 || ally.getId() == civilization.getId()) { return; }
                civilization.formAlliance(ally.getId());
                ally.formAlliance(civilization.getId());
                civilization.adjustCredibility(3);
                remember(civilization, year, "结盟", ally, "与" + ally.getName() + "结盟", 0.7);
                remember(ally, year, "结盟", civilization, "与" + civilization.getName() + "结盟", 0.7);
                Civilization rival = worstRivalOf(civilization, ally, null);
                record(year, EventType.AI_EVENT,
                        "【" + civilization.getName() + "】与【" + ally.getName() + "】缔结同盟"
                                + (rival == null ? "。" : "，共同对抗【" + rival.getName() + "】。")
                                + thoughtNote, rarity);
            }
            case "betray" -> {
                Civilization victim = findCivilization(v.targetCivId());
                if (victim == null || victim.getPopulation() <= 0) { return; }
                civilization.breakAlliance(victim.getId());
                victim.breakAlliance(civilization.getId());
                if (intrigue != null) {
                    intrigue.breakNonAggression(civilization.getId(), victim.getId());
                }
                civilization.adjustCredibility(-25);
                remember(victim, year, "背叛", civilization, civilization.getName() + "背叛了我们", -1.0);
                remember(civilization, year, "背叛", victim, "我们背弃了" + victim.getName(), -0.5);
                record(year, EventType.AI_EVENT,
                        "【背盟】" + civilization.getName() + "背弃了与" + victim.getName()
                                + "的盟约（国际信誉 -25）！" + thoughtNote, Math.max(rarity, 75));
            }
            case "attack" -> {
                Civilization target = findCivilization(v.targetCivId());
                if (target == null || target.getPopulation() <= 0 || target.getId() == civilization.getId()) { return; }
                if (v.treatyBreach()) {
                    civilization.breakAlliance(target.getId());
                    target.breakAlliance(civilization.getId());
                    if (intrigue != null) {
                        intrigue.breakNonAggression(civilization.getId(), target.getId());
                    }
                    civilization.adjustCredibility(-25);
                    remember(target, year, "背叛", civilization, civilization.getName() + "撕毁条约突袭我们", -1.0);
                    record(year, EventType.WAR,
                            "【违约突袭】" + civilization.getName() + "撕毁与" + target.getName()
                                    + "的条约发动突袭（信誉 -25）！", 82);
                }
                String detail = resolveWar(year, civilization, target);
                int jitter = random.nextInt(MajorEventRules.WAR_RARITY_JITTER + 1);
                record(year, EventType.WAR,
                        "【" + civilization.getName() + "】（" + backgroundOf(civilization, target) + "）向【"
                                + target.getName() + "】宣战（" + detail + "）。",
                        MajorEventRules.warRarity(totalTech(), jitter));
                if (intrigue != null && target.getPopulation() > 0) {
                    intrigue.onPlayerAttack(civilization.getId(), target.getId());
                }
                considerSeed((int) civilization.getId(),
                        "战争：" + civilization.getName() + "攻打" + target.getName() + "（目标 id=" + target.getId() + "）");
            }
            case "expand" -> {
                bumpPillars(civilization, 0, -4, 4, 0);
                record(year, EventType.AI_EVENT,
                        "【" + civilization.getName() + "】向外扩张" + expandOne(civilization)
                                + thoughtNote, rarity);
            }
            case "research" -> {
                TechNode node = pickResearch(civilization);
                if (node != null) {
                    unlockNode(year, civilization, node);
                }
            }
            case "secret_pact" -> {
                if (intrigue != null) {
                    intrigue.formAiSecretPact(civilization.getId(), v.targetCivId(), v.thirdCivId());
                }
            }
            case "envoy_player" -> {
                int targetPid = (int) v.targetCivId();
                int lastYear = lastDiplomacyYearByCiv.getOrDefault(targetPid, -100);
                if (isPlayerControlledCiv(targetPid) && year - lastYear >= DIPLOMACY_COOLDOWN_YEARS) {
                    lastDiplomacyYearByCiv.put(targetPid, year);
                    String msg = v.diplomaticMessage().isBlank()
                            ? "【" + civilization.getName() + "】遣使前来商讨两国局势。"
                            : "【" + civilization.getName() + "】使节：" + v.diplomaticMessage();
                    record(year, EventType.AI_EVENT, msg, DiplomacyAction.REQUEST.getRarity());
                    enqueueDiplomacy(targetPid, new PendingDiplomacy(civilization.getId(), civilization.getName(),
                            DiplomacyAction.REQUEST.name(), "外交来使", v.decisionText(), msg, year));
                }
            }
            case "nothing" -> {
                // 静默蓄力，不刷屏
            }
            default -> {
                applyEffects(year, civilization, 0, AI_DECISION_TECH_GAIN);
                bumpPillars(civilization, 4, 0, -2, 0);
                if (rarity >= AI_EVENT_RARITY) {
                    record(year, EventType.AI_EVENT,
                            "【" + civilization.getName() + "】专注发展【科技】（+" + AI_DECISION_TECH_GAIN + "）"
                                    + thoughtNote, rarity);
                }
            }
        }
    }

    private Civilization resolveDecisionTarget(Civilization actor, JsonNode decision) {
        Civilization target = findCivilization(decision.path("targetCivId").asLong(-1));
        if (target == null) { target = findByDecisionText(decision.path("decision").asText("")); }
        if (target == null || target.getId() == actor.getId() || target.getPopulation() <= 0) { return null; }
        return target;
    }

    private static void repairPillar(Civilization civilization) {
        int science = civilization.getScience();
        int welfare = civilization.getWelfare();
        int resource = civilization.getResource();
        int military = civilization.getMilitary();
        int lowest = Math.min(Math.min(science, welfare), Math.min(resource, military));
        bumpPillars(civilization,
                science == lowest ? REPAIR_GAIN : -REPAIR_SPILL,
                welfare == lowest ? REPAIR_GAIN : -REPAIR_SPILL,
                resource == lowest ? REPAIR_GAIN : -REPAIR_SPILL,
                military == lowest ? REPAIR_GAIN : -REPAIR_SPILL);
    }

    private void applyEffects(int year, Civilization civilization, long populationDelta, int techDelta) {
        if (techDelta != 0) {
            int before = civilization.getTechLevel();
            int after = (int) clamp(before + (long) techDelta, 0, AI_EFFECT_LIMIT);
            if (after > before) {
                civilization.gainTech(after - before);
            } else if (after < before) {
                civilization.setTechLevel(after);
            }
        }
        if (populationDelta == 0) { return; }
        long next = civilization.getPopulation() + populationDelta;
        if (next < profile.extinctionPopulation()) {
            record(year, EventType.EXTINCTION, civilization.getName() + "人口凋零，文明灭亡",
                    MajorEventRules.extinctionRarity());
            world.extinguishCivilization(civilization);
            return;
        }
        civilization.setPopulation(Math.min(MAX_POPULATION, next));
    }

    private void aiAttack(int year, Civilization attacker, JsonNode decision) {
        Civilization target = findCivilization(decision.path("targetCivId").asLong(-1));
        if (target == null) { target = findByDecisionText(decision.path("decision").asText("")); }
        if (target == null || target.getId() == attacker.getId() || target.getPopulation() <= 0) {
            record(year, EventType.AI_EVENT, attacker.getName() + "想动武，但没找到目标", AI_EVENT_RARITY);
            return;
        }
        String detail = resolveWar(year, attacker, target);
        int jitter = random.nextInt(MajorEventRules.WAR_RARITY_JITTER + 1);
        record(year, EventType.WAR,
                "【" + attacker.getName() + "】（" + backgroundOf(attacker, target) + "）向【"
                        + target.getName() + "】宣战（" + detail + "）。",
                MajorEventRules.warRarity(totalTech(), jitter));
        considerSeed((int) attacker.getId(),
                "战争：" + attacker.getName() + "攻打" + target.getName() + "（目标 id=" + target.getId() + "）");
    }

    private static double powerOf(Civilization civilization) {
        return Math.max(1L, civilization.getPopulation()) * (1.0 + civilization.getTechLevel() / 1000.0);
    }

    String resolveWar(int year, Civilization attacker, Civilization defender) {
        Region contested = contestedRegionOf(attacker, defender);
        int defenseBonus = contested == null ? 0 : contested.getDefenseBonus();
        double moveCost = contested == null ? TerrainType.PLAINS.getMoveCost() : contested.getMoveCost();
        double defenseMultiplier = TerrainCalculator.defenseMultiplier(defenseBonus);

        double ratio = powerOf(attacker) / (powerOf(defender) * defenseMultiplier);
        double attackerLossRate;
        double defenderLossRate;
        String balance;
        if (ratio >= 1.5) {
            attackerLossRate = 0.05 + random.nextDouble() * 0.10;
            defenderLossRate = 0.40 + random.nextDouble() * 0.30;
            balance = "攻方占优";
        } else if (ratio >= 0.7) {
            attackerLossRate = 0.20 + random.nextDouble() * 0.15;
            defenderLossRate = 0.20 + random.nextDouble() * 0.15;
            balance = "势均力敌";
        } else {
            attackerLossRate = 0.40 + random.nextDouble() * 0.30;
            defenderLossRate = 0.05 + random.nextDouble() * 0.10;
            balance = "攻方吃亏";
        }
        double attrition = TerrainCalculator.moveAttrition(moveCost);
        double climateAttr = contested == null ? 0.0 : contested.climateMoveAttrition(world.getPlanet().getTemperature());
        double totalAttr = attrition + climateAttr;
        if (totalAttr > 0.0) { attackerLossRate = clamp(attackerLossRate + totalAttr, 0.0, 0.90); }
        noteWar(attacker, defender);
        attacker.breakAlliance(defender.getId());
        defender.breakAlliance(attacker.getId());
        if (attackerLossRate <= defenderLossRate) {
            attacker.addPrestige(PRESTIGE_WIN_WAR);
        } else {
            defender.addPrestige(PRESTIGE_WIN_WAR);
        }
        applyWarLoss(year, attacker, Math.round(attacker.getPopulation() * attackerLossRate));
        applyWarLoss(year, defender, Math.round(defender.getPopulation() * defenderLossRate));
        resources = Math.max(0, resources * 0.85);
        bumpPillars(attacker, 0, -6, 0, -8);
        bumpPillars(defender, 0, -6, 0, -8);
        remember(defender, year, "被攻击", attacker, attacker.getName() + "进攻我们", -0.8);
        remember(attacker, year, "开战", defender, "我们进攻" + defender.getName(), -0.3);
        if (defender.getPopulation() <= 0) {
            defender.addPrestige(-PRESTIGE_LOSE_NATION);
            remember(attacker, year, "灭国", defender, "我们灭了" + defender.getName(), 0.0);
            for (Civilization neighbor : borderingCivilizations(defender)) {
                if (neighbor.getId() == attacker.getId()) { continue; }
                remember(neighbor, year, "灭国", attacker,
                        attacker.getName() + "灭了邻国" + defender.getName(), -0.6);
            }
        }
        String terrainNote = (contested != null && defenseBonus >= 20)
                ? "，依托" + contested.getTerrainLabel() + "(+" + defenseBonus + "%防御)"
                : "";
        if (contested != null && climateAttr >= 0.05) {
            terrainNote += "，受" + contested.getClimateLabel() + "气候损耗";
        }
        return balance + terrainNote + "：攻方损失约 " + Math.round(attackerLossRate * 100)
                + "% 人口，守方损失约 " + Math.round(defenderLossRate * 100) + "% 人口";
    }

    private Region contestedRegionOf(Civilization attacker, Civilization defender) {
        if (defender == null) { return null; }
        Region bestBorder = null;
        for (Integer regionId : defender.getTerritory()) {
            Region region = world.getRegionMap().get(regionId);
            if (region == null) { continue; }
            if (attacker != null && borders(attacker, region)) {
                if (bestBorder == null || region.getDefenseBonus() > bestBorder.getDefenseBonus()) {
                    bestBorder = region;
                }
            }
        }
        if (bestBorder != null) { return bestBorder; }
        Region bestOwned = null;
        for (Integer regionId : defender.getTerritory()) {
            Region region = world.getRegionMap().get(regionId);
            if (region != null && (bestOwned == null || region.getDefenseBonus() > bestOwned.getDefenseBonus())) {
                bestOwned = region;
            }
        }
        return bestOwned;
    }

    private String expandOne(Civilization civilization) {
        Region best = null;
        double bestScore = -1.0;
        for (Region region : world.getRegionMap().all()) {
            if (region.isUnowned() && borders(civilization, region)) {
                double score = TerrainCalculator.expansionScore(region);
                if (score > bestScore) {
                    bestScore = score;
                    best = region;
                }
            }
        }
        if (best == null) { return "，但没有接壤的无主区域"; }
        best.setOwnerCivId((int) civilization.getId());
        civilization.addRegion(best.getId());
        world.exploreAround(civilization);
        noteNewCity(civilization);
        return "至" + best.getName() + "（" + best.getTerrainLabel() + "）";
    }

    private boolean borders(Civilization civilization, Region target) { return world.borders(civilization, target); }

    private Civilization findByDecisionText(String text) {
        if (text == null || text.isBlank()) { return null; }
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() > 0 && text.contains(civilization.getName())) { return civilization; }
        }
        return null;
    }

    private Civilization findCivilization(long id) { return world.findCivilization(id); }

    private static long clamp(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    public List<Seed> getSeeds() {
        return stateLock.withReadLock(() -> new ArrayList<>(seeds));
    }

    public void replaceSeeds(List<Seed> restored) {
        stateLock.withWriteLock(() -> {
            seeds.clear();
            if (restored != null) {
                for (Seed seed : restored) {
                    if (seed != null) { seeds.add(seed); }
                }
            }
            while (seeds.size() > MAX_SEEDS_TOTAL) {
                seeds.remove(0);
            }
        });
    }

    public boolean plantSeed(Seed seed) {
        if (seed == null || seed.rarity() < SEED_MIN_RARITY) { return false; }
        stateLock.withWriteLock(() -> {
            while (seeds.size() >= MAX_SEEDS_TOTAL) {
                seeds.remove(0);   // 列表按种下顺序排列，第 0 个就是最旧的
            }
            seeds.add(seed);
        });
        return true;
    }

    public void considerSeed(int plantedBy, String contextText) {
        if (!narrateEnabled || contextText == null || contextText.isBlank()) { return; }
        if (aiNarrator == null || narrativeExecutor == null || objectMapper == null) { return; }
        final int actor = plantedBy;
        final String prompt = buildSeedPrompt(actor, contextText);
        narrativeExecutor.submit(() -> {
            try {
                String reply = aiNarrator.narrate(prompt);
                if (reply == null) { return; }
                Seed seed = parseSeed(reply, actor);
                if (seed != null && plantSeed(seed)) {
                    System.out.println("[因果种子] 种下「" + seed.type() + "」（稀有度 " + seed.rarity()
                            + "，" + seed.triggerAfterYears() + " 年后可能发芽）：" + seed.note());
                }
            } catch (Exception e) {
                System.out.println("[因果种子] 判断回复无法处理，已跳过：" + e.getMessage());
            }
        });
    }

    private String buildSeedPrompt(int plantedBy, String contextText) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("你是星球演化模拟器的史官。判断下面这件刚发生的事会不会留下长期后果（因果种子）。\n")
                .append("如果有长期后果，只输出 JSON：\n")
                .append("{\"seed\":{\"type\":\"灭国之仇\",\"targetCivId\":5,\"rarity\":85,")
                .append("\"note\":\"文明-5 被灭，它的遗民不会忘记\"}}\n")
                .append("如果只是日常小事、没有长期后果，输出：{\"seed\":null}\n")
                .append("不要解释，不要代码块。\n")
                .append("type 只能从这四种里选：\"灭国之仇\"、\"联姻纽带\"、\"背叛记忆\"、\"援助之恩\"。\n")
                .append("rarity（0~100）怎么定：\n")
                .append("- 灭国、核打击、大屠杀 → 80~100\n")
                .append("- 侵略、背叛、毁约 → 60~79\n")
                .append("- 联姻、结盟、援助 → 60~79（善意的种子）\n")
                .append("- 日常发展、贸易、小事 → 0~59（不种，直接输出 seed:null 或给出低稀有度）\n")
                .append("targetCivId 用下面列出的存活文明 id，没有特定目标就填 0，不要编造。\n")
                .append("不用给发芽年限，系统会按 rarity 自动决定（60~79 约 100~200 年，80~100 约 200~400 年）。\n\n");
        prompt.append("种植者文明 id：").append(plantedBy).append('\n');
        prompt.append("刚发生的关键事件：").append(contextText).append('\n');
        prompt.append("当前世界状态：\n").append(describeWorldForSeed());
        return prompt.toString();
    }

    private Seed parseSeed(String reply, int plantedBy) throws Exception {
        JsonNode root = parseJsonObject(reply);
        JsonNode node = root.path("seed");
        if (node.isMissingNode() || node.isNull()) { return null; }
        String type = node.path("type").asText("").trim();
        if (type.isEmpty()) { return null; }
        int targetCivId = node.path("targetCivId").asInt(0);
        int rarity = (int) clamp(node.path("rarity").asInt(0), 0, 100);
        int triggerAfterYears = rollTriggerYears(rarity);
        String note = node.path("note").asText("").trim();
        return new Seed(UUID.randomUUID().toString(), type, plantedBy, targetCivId,
                world.getYear(), rarity, triggerAfterYears, note);
    }

    static int rollTriggerYears(int rarity) {
        return rarity >= 80
                ? 200 + ThreadLocalRandom.current().nextInt(201)   // 200~400
                : 100 + ThreadLocalRandom.current().nextInt(101);  // 100~200
    }

    static int maxAffectedCivs(int rarity) {
        return rarity >= 80 ? 5 : 2;
    }

    private void tickSeeds(int year) {
        if (!narrateEnabled) { return; }
        if (aiNarrator == null || narrativeExecutor == null || objectMapper == null) { return; }
        List<Seed> due = new ArrayList<>();
        List<Seed> voided = new ArrayList<>();
        stateLock.withWriteLock(() -> {
            for (Seed seed : seeds) {
                if ((long) seed.plantedYear() + seed.triggerAfterYears() > year) { continue; }
                if (planterDead(seed)) {
                    voided.add(seed);
                    continue;
                }
                due.add(seed);
            }
            seeds.removeAll(voided);
            seeds.removeAll(due);
        });
        for (Seed seed : voided) {
            System.out.println("[因果种子] 种植者（id=" + seed.plantedBy() + "）已灭亡，种子作废：「"
                    + seed.type() + "」" + seed.note());
        }
        for (Seed seed : due) {
            final String prompt = buildSproutPrompt(seed, year);
            final long epoch = worldEpoch.get();
            narrativeExecutor.submit(() -> {
                if (worldEpoch.get() != epoch) return;
                try {
                    String reply = aiNarrator.narrate(prompt);
                    if (reply != null && worldEpoch.get() == epoch) { pendingSprouts.add(new SproutReply(seed, reply)); }
                } catch (Exception e) {
                    System.out.println("[因果种子] 发芽请求失败：" + e.getMessage());
                }
            });
        }
    }

    private boolean planterDead(Seed seed) {
        if (seed.plantedBy() <= 0) { return false; }
        Civilization planter = findCivilization(seed.plantedBy());
        return planter == null || planter.getPopulation() <= 0;
    }

    private String buildSproutPrompt(Seed seed, int year) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("你是星球演化模拟器的世界导演。一颗多年前种下的「因果种子」现在发芽了，请生成它的后果。\n")
                .append("只输出 JSON，不要解释，不要代码块。格式：\n")
                .append("{\"description\":\"发生了什么\",\"effects\":{\"tech\":0,\"population\":0,\"resources\":0},")
                .append("\"affectedCivIds\":[2,3]}\n")
                .append("- effects.tech=科技增减、effects.population=人口增减（作用于 affectedCivIds 里每个文明），")
                .append("effects.resources=全球资源增减；都可以为负，也可以省略\n")
                .append("- affectedCivIds 只能用下面列出的存活文明 id，不要编造\n")
                .append("- 后果规模必须和种子的稀有度挂钩：\n")
                .append("  · 稀有度 60~79：小到中等后果，affectedCivIds 只填 1~2 个国家\n")
                .append("  · 稀有度 80~100：大后果，affectedCivIds 填 3~5 个国家，可能多国联手、战争、甚至灭国\n")
                .append("- affectedCivIds 的数量必须落在上面这个区间里，超出的会被截断\n\n");
        prompt.append("种子信息：\n");
        prompt.append("- 类型：").append(seed.type()).append('\n');
        prompt.append("- 种植者文明 id：").append(seed.plantedBy()).append('\n');
        prompt.append("- 目标文明 id：").append(seed.targetCivId()).append('\n');
        prompt.append("- 稀有度：").append(seed.rarity()).append('\n');
        prompt.append("- 备注：").append(seed.note()).append('\n');
        prompt.append("- 种下年份：").append(seed.plantedYear()).append("（约 ")
                .append(seed.triggerAfterYears()).append(" 年后发芽，当前 ").append(year).append(" 年）\n");
        prompt.append("当前世界状态：\n").append(describeWorldForSeed());
        return prompt.toString();
    }

    private String describeWorldForSeed() {
        StringBuilder sb = new StringBuilder();
        sb.append("- 当前年份：").append(world.getYear()).append('\n');
        sb.append("- 当前时代：").append(ERAS[currentEraIndex]).append('\n');
        sb.append("- 全球资源存量：").append(Math.round(resources)).append('\n');
        sb.append("- 存活文明：\n");
        boolean any = false;
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() <= 0) { continue; }
            sb.append("  id=").append(civilization.getId())
                    .append("，名称=").append(civilization.getName())
                    .append("，人口=").append(civilization.getPopulation())
                    .append("，科技=").append(civilization.getTechLevel())
                    .append("，领土=").append(civilization.getTerritory().size()).append("块\n");
            any = true;
        }
        if (!any) { sb.append("  （无）\n"); }
        return sb.toString();
    }

    private void applyPendingSprouts() {
        SproutReply reply;
        while ((reply = pendingSprouts.poll()) != null) {
            try {
                applySprout(reply);
            } catch (Exception e) {
                System.out.println("[因果种子] 发芽结果无法处理，已跳过：" + e.getMessage());
            }
        }
    }

    private void applySprout(SproutReply sprout) throws Exception {
        Seed seed = sprout.seed();
        JsonNode root = parseJsonObject(sprout.reply());
        String description = root.path("description").asText("").trim();
        if (description.isEmpty()) {
            description = (seed.note() == null || seed.note().isBlank()) ? "因果浮现" : seed.note();
        }
        int year = world.getYear();
        JsonNode effects = root.path("effects");
        long populationDelta = clamp(effects.path("population").asLong(0), -AI_EFFECT_LIMIT, AI_EFFECT_LIMIT);
        int techDelta = (int) clamp(effects.path("tech").asLong(0), -AI_EFFECT_LIMIT, AI_EFFECT_LIMIT);
        double resourceDelta = clamp(effects.path("resources").asDouble(0), -AI_EFFECT_LIMIT, AI_EFFECT_LIMIT);
        JsonNode affected = root.path("affectedCivIds");
        if (affected.isArray()) {
            int limit = maxAffectedCivs(seed.rarity());
            int counted = 0;
            for (JsonNode idNode : affected) {
                if (counted >= limit) { break; }
                Civilization civilization = findCivilization(idNode.asLong(-1));
                if (civilization != null && civilization.getPopulation() > 0) {
                    applyEffects(year, civilization, populationDelta, techDelta);
                    counted++;
                }
            }
        }
        if (resourceDelta != 0) { resources = clamp(resources + resourceDelta, 0, MAX_STOCK); }
        record(year, EventType.AI_EVENT, "【因果·" + seed.type() + "】" + description,
                (int) clamp(seed.rarity(), SEED_MIN_RARITY, 100));
    }

    public static final int MAX_ERA_SKIP_STEPS = 5;

    public String skipEra(int targetEraIndex) {
        try {
            if (!acquireTickLock()) { return BUSY_MESSAGE; }
            try {
                return skipEraImpl(targetEraIndex);
            } finally {
                stateLock.unlockWrite();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "操作被中断，请重试";
        }
    }

    private String skipEraImpl(int targetEraIndex) {
        if (targetEraIndex >= ERAS.length) {
            return "目标时代不存在（最大是 " + ERAS[ERAS.length - 1] + "，下标 " + (ERAS.length - 1) + "）";
        }
        if (targetEraIndex <= currentEraIndex) { return "目标时代必须晚于当前时代（当前：" + ERAS[currentEraIndex] + "）"; }
        if (targetEraIndex > currentEraIndex + MAX_ERA_SKIP_STEPS) {
            return "一次最多跳 " + MAX_ERA_SKIP_STEPS + " 个时代（当前 " + ERAS[currentEraIndex]
                    + "，最远只能到 " + ERAS[Math.min(ERAS.length - 1, currentEraIndex + MAX_ERA_SKIP_STEPS)]
                    + "）";
        }

        String fromEra = ERAS[currentEraIndex];
        String toEra = ERAS[targetEraIndex];
        double fromThreshold = ERA_THRESHOLDS[currentEraIndex];
        double toThreshold = ERA_THRESHOLDS[targetEraIndex];
        double scale = fromThreshold <= 0 ? Math.max(1.0, toThreshold) : toThreshold / fromThreshold;

        Set<Integer> targetIds = new LinkedHashSet<>(playerControlledCivIds());
        if (targetIds.isEmpty()) targetIds.add((int) PLAYER_CIV_ID);
        for (int pid : targetIds) {
            Civilization player = world.findCivilization(pid);
            if (player == null || player.getPopulation() <= 0) continue;
            if (fromThreshold <= 0) {
                int targetTech = Math.max(player.getTechLevel(), (int) Math.round(toThreshold));
                player.setTechLevel(targetTech);
                int basePts = Math.max(20, targetEraIndex * 60);
                for (String type : Civilization.POINT_TYPES) {
                    player.setPoints(type, Math.max(player.getPoints(type), basePts));
                }
            } else {
                long tech = Math.round(Math.max(1, player.getTechLevel()) * scale);
                player.setTechLevel((int) Math.min(Integer.MAX_VALUE, Math.max(tech, Math.round(toThreshold))));
                for (String type : Civilization.POINT_TYPES) {
                    long points = Math.round((long) player.getPoints(type) * scale);
                    player.setPoints(type, (int) Math.min(Integer.MAX_VALUE, points));
                }
            }
        }
        currentEraIndex = targetEraIndex;

        narrateEraSkip(fromEra, toEra, scale);
        return fromThreshold <= 0
                ? "你的文明跨过漫长岁月，从" + fromEra + "进入了" + toEra + "（科技跃升至 " + Math.round(toThreshold) + " 并补足各系资源点）"
                : "你的文明跨过漫长岁月，从" + fromEra + "进入了" + toEra
                        + "（你的科技与五种资源点 ×" + String.format("%.2f", scale) + "）";
    }

    private void narrateEraSkip(String fromEra, String toEra, double scale) {
        if (aiNarrator == null || worldMapper == null || narrativeExecutor == null) { return; }
        final int storyYear = world.getYear();
        final String prompt = "星球整体跨过了一段漫长岁月，从" + fromEra + "直接进入了" + toEra
                + "（科技与人口规模约 ×" + String.format("%.2f", scale)
                + "）。请写一段 100 字左右的历史叙事，描述这段被跨越的岁月里发生了什么，"
                + "风格像《银河系漫游指南》，只写叙事，不要分析，不要解释。";
        narrativeExecutor.submit(() -> {
            String story = aiNarrator.narrate(prompt);
            if (story != null) {
                System.out.println("[时代跨越] " + fromEra + " → " + toEra + "：" + story);
                worldMapper.insertEvent(new GameEvent(storyYear, EventType.AI_NARRATIVE, story, 80));
            }
        });
    }

    public String resetWorld() {
        try {
            if (!acquireTickLock()) { return BUSY_MESSAGE; }
            try {
                return resetWorldImpl();
            } finally {
                stateLock.unlockWrite();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "操作被中断，请重试";
        }
    }

    private String resetWorldImpl() {
        clearWorldState();
        Civilization player = world.spawnCivilization("人类");
        world.exploreAround(player);
        return "世界已重置，从第 0 年开始。";
    }

    private void clearWorldState() {
        world.resetRegionMap();
        world.clearCivilizations();
        world.setYear(0);
        currentEraIndex = 0;
        gameOver = false;
        gameOverReason = null;
        gameOverByExtinction = false;
        endlessMode = false;
        food = INITIAL_FOOD;
        resources = INITIAL_RESOURCES;
        lastFoodProduction = 0;
        foodBalance = 0;
        foodRatio = 1.0;
        world.getPlanet().resetClimate();
        stateLock.withWriteLock(events::clear);
        if (worldMapper != null) worldMapper.clearEvents();
        clearAsyncQueuesAndRuntimeState();
        stateLock.withWriteLock(seeds::clear);
        world.resetCivilizationIdCounter();
        chaosLevel = 0;
        for (GameplayTickHook hook : resolvedHooks()) { hook.onReset(); }
    }

    public record StartEra(String key, String label, int minCivs, int maxCivs, int points, int eraIndex) {
    }

    private static final List<StartEra> START_ERAS = List.of(
            new StartEra("savage", "蒙昧", 3, 5, 0, 0),
            new StartEra("agrarian", "农业", 5, 8, 20, 2),
            new StartEra("ancient", "古典", 8, 15, 80, 5),
            new StartEra("medieval", "中世纪", 12, 20, 250, 6),
            new StartEra("industrial", "工业", 20, 30, 600, 8),
            new StartEra("information", "信息", 30, 50, 1200, 10),
            new StartEra("interstellar", "星际", 20, 30, 2000, 12));

    public static List<StartEra> startEras() {
        return START_ERAS;
    }

    public static StartEra startEraByKey(String key) {
        if (key == null) { return null; }
        String wanted = key.trim().toLowerCase();
        for (StartEra era : START_ERAS) {
            if (era.key().equals(wanted)) { return era; }
        }
        return null;
    }

    public String newGameWithEra(String key) {
        try {
            if (!acquireTickLock()) {
                return null;  // 返回 null 表示加锁失败
            }
            try {
                return newGameWithEraImpl(key);
            } finally {
                stateLock.unlockWrite();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private String newGameWithEraImpl(String key) {
        StartEra cfg = startEraByKey(key);
        if (cfg == null) { return null; }
        resetWorldImpl();   // 已持有写锁，直接复用 resetWorldImpl

        int total = cfg.minCivs() + random.nextInt(cfg.maxCivs() - cfg.minCivs() + 1);
        Set<String> usedNames = new LinkedHashSet<>();
        for (Civilization existing : world.getCivilizations()) {
            if (existing.getName() != null) usedNames.add(existing.getName());
        }
        for (int i = 2; i <= total; i++) {
            String civName = CivNameGenerator.pickUniqueName(usedNames, random);
            world.spawnCivilization(civName, 1000L);
        }

        int eraThreshold = (int) ERA_THRESHOLDS[
                Math.max(0, Math.min(ERA_THRESHOLDS.length - 1, cfg.eraIndex()))];
        for (Civilization civilization : world.getCivilizations()) {
            boolean player = civilization.getId() == PLAYER_CIV_ID;
            int points = player ? cfg.points()
                    : (int) Math.round(cfg.points() * (0.5 + random.nextDouble()));
            for (String type : Civilization.POINT_TYPES) {
                civilization.setPoints(type, Math.max(0, points));
            }
            civilization.setTechLevel(eraThreshold);
        }
        for (Civilization civilization : world.getCivilizations()) {
            world.exploreAround(civilization);
        }
        for (Civilization civilization : world.getCivilizations()) {
            autoSpendStartingPoints(civilization);
        }
        currentEraIndex = Math.max(0, Math.min(ERAS.length - 1, cfg.eraIndex()));
        return "已按「" + cfg.label() + "」开局：" + total + " 个国家，玩家五种资源点各 " + cfg.points() + "。";
    }

    public record CustomStartConfig(String startEra, String nationName, String motto,
            String archetype, Integer civCount, Double resourceScale) {
    }

    public String newGameCustom(CustomStartConfig cfg) {
        try {
            if (!acquireTickLock()) {
                return null;
            }
            try {
                return newGameCustomImpl(cfg);
            } finally {
                stateLock.unlockWrite();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private String newGameCustomImpl(CustomStartConfig cfg) {
        String eraKey = (cfg == null || cfg.startEra() == null || cfg.startEra().isBlank())
                ? "ancient" : cfg.startEra().trim().toLowerCase();
        StartEra eraCfg = startEraByKey(eraKey);
        if (eraCfg == null) { return null; }
        resetWorldImpl();

        Civilization player = world.findCivilization(PLAYER_CIV_ID);
        if (player != null && cfg != null && cfg.nationName() != null && !cfg.nationName().isBlank()) {
            String cleanName = cfg.nationName().trim();
            if (cleanName.length() > 20) cleanName = cleanName.substring(0, 20);
            player.setName(cleanName);
        }

        int total;
        if (cfg != null && cfg.civCount() != null) {
            total = Math.max(2, Math.min(30, cfg.civCount()));
        } else {
            total = eraCfg.minCivs() + random.nextInt(eraCfg.maxCivs() - eraCfg.minCivs() + 1);
        }
        Set<String> usedNames = new LinkedHashSet<>();
        for (Civilization existing : world.getCivilizations()) {
            if (existing.getName() != null) usedNames.add(existing.getName());
        }
        for (int i = 2; i <= total; i++) {
            String civName = CivNameGenerator.pickUniqueName(usedNames, random);
            world.spawnCivilization(civName, 1000L);
        }

        double scale = (cfg == null || cfg.resourceScale() == null) ? 1.0
                : Math.max(0.25, Math.min(6.0, cfg.resourceScale()));
        int playerPts = (eraCfg.points() == 0 && scale > 1.0)
                ? (int) Math.round(30 * scale)
                : (int) Math.round(eraCfg.points() * scale);

        int eraThreshold = (int) ERA_THRESHOLDS[
                Math.max(0, Math.min(ERA_THRESHOLDS.length - 1, eraCfg.eraIndex()))];
        for (Civilization civilization : world.getCivilizations()) {
            boolean isPlayer = civilization.getId() == PLAYER_CIV_ID;
            int pts = isPlayer ? Math.max(0, playerPts)
                    : (int) Math.round(eraCfg.points() * (0.5 + random.nextDouble()));
            for (String type : Civilization.POINT_TYPES) {
                civilization.setPoints(type, Math.max(0, pts));
            }
            civilization.setTechLevel(eraThreshold);
        }
        for (Civilization civilization : world.getCivilizations()) {
            world.exploreAround(civilization);
        }
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getId() == PLAYER_CIV_ID && scale > 1.5) continue;
            autoSpendStartingPoints(civilization);
        }
        currentEraIndex = Math.max(0, Math.min(ERAS.length - 1, eraCfg.eraIndex()));
        String pName = player != null ? player.getName() : "人类";
        return "已创建「" + pName + "」（" + eraCfg.label() + "时代 · " + total + " 国 · 初始五维各 " + Math.max(0, playerPts) + "）。";
    }

    private void autoSpendStartingPoints(Civilization civilization) {
        while (true) {
            TechNode next = null;
            for (TechNode node : TechTree.getAvailable(civilization)) {
                if (TechTree.isPenalized(node, civilization)) {
                    continue;   // 同组未占：不买同组的第二个
                }
                if (!TechTree.canAfford(civilization, node)) {
                    continue;   // 五种资源点里有一种不够就点不动
                }
                if (next == null || node.cost() < next.cost()) { next = node; }
            }
            if (next == null) { return; }
            TechTree.pay(civilization, next);
            TechTree.unlock(civilization, next);
        }
    }

    private void produce() {
        double habitability = world.getPlanet().getHabitability();
        long population = totalPopulation();
        double techBonus = 1 + totalTech() * 0.03;
        double produced = 0;
        double bonusPopulation = 0;
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() <= 0) { continue; }
            double factor = productionFactor(civilization) * terrainGrowthMultiplier(civilization);
            produced += civilization.getPopulation() * profile.foodPerCapita() * habitability
                    * foodTechBonus(civilization) * factor;
            bonusPopulation += civilization.getPopulation() * (factor - 1.0);
        }
        resources = Math.min(MAX_STOCK, resources + (population + bonusPopulation)
                * profile.resourceYield() * habitability * techBonus);
        lastFoodProduction = produced;
        food = Math.min(MAX_STOCK, food + produced);
    }

    private void consume() {
        long total = totalPopulation();
        long demand = Math.round(total * FOOD_DEMAND_PER_CAPITA);
        resources = Math.max(0, resources - total * profile.resourceUpkeep());
        food = Math.max(0, food - demand);
        double required = Math.max(1.0, total * FOOD_DEMAND_PER_CAPITA);
        foodBalance = lastFoodProduction - required;
        foodRatio = Math.max(0.0, 1.0 + foodBalance / required);
    }

    private double foodTechBonus(Civilization civilization) {
        return 1 + CAPACITY_TECH_COEFFICIENT * Math.sqrt(Math.max(0, civilization.getTechLevel()));
    }

    private double capacityOf(Civilization civilization) {
        double habitability = world.getPlanet().getHabitability();
        return BASE_CAPACITY * habitability * foodTechBonus(civilization) * terrainGrowthMultiplier(civilization);
    }

    private void growPopulation(int year) {
        long total = totalPopulation();
        if (total <= 0) { return; }
        double ratio = foodRatio;
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() <= 0) { continue; }
            double capacity = capacityOf(civilization);
            double saturation = capacity <= 0 ? 0
                    : capacity * capacity / (capacity * capacity + (double) civilization.getPopulation() * civilization.getPopulation());
            double rate;
            if (ratio < STARVATION_RATIO) {
                rate = STARVATION_RATE;
            } else if (ratio >= 1) {
                rate = MAX_GROWTH_RATE * saturation;
            } else {
                rate = -0.25 * (1 - ratio) / (1 - STARVATION_RATIO);
            }
            if (rate > 0) {
                rate = rate * populationGrowthFactor(civilization) * terrainGrowthMultiplier(civilization);
            }
            civilization.setLastGrowthRate(rate);
            long grown = Math.round(civilization.getPopulation() * (1 + rate));
            if (grown < profile.extinctionPopulation()) {
                record(year, EventType.EXTINCTION, civilization.getName() + "人口凋零，文明灭亡",
                        MajorEventRules.extinctionRarity());
                world.extinguishCivilization(civilization);
                continue;
            }
            civilization.setPopulation(Math.min(MAX_POPULATION, grown));
        }
    }

    private void growTech() {
        if (totalPopulation() <= 0) { return; }
        double invest = Math.max(0, resources) / (totalPopulation() + 1.0);
        double growth = Math.max(0, profile.techGrowth() * world.getPlanet().getHabitability()
                + Math.min(1.5, invest * 0.5));
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() <= 0) { continue; }
            int before = civilization.getTechLevel();
            double sciMult = terrainYieldMultiplier(terrainStatsOf(civilization).avgScience());
            int after = (int) Math.floor(before + growth * techGrowthFactor(civilization) * sciMult);
            if (after > before) { civilization.gainTech(after - before); }
        }
    }

    public String getResearchMode() {
        return researchMode;
    }

    public boolean setResearchMode(String mode) {
        if (mode == null) { return false; }
        String wanted = mode.trim().toLowerCase();
        if (RESEARCH_MODE_ACTIVE.equals(wanted)) {
            researchMode = RESEARCH_MODE_ACTIVE;
            return true;
        }
        if (RESEARCH_MODE_PASSIVE.equals(wanted)) {
            researchMode = RESEARCH_MODE_PASSIVE;
            return true;
        }
        return false;
    }

    public boolean isResearchActive() {
        return RESEARCH_MODE_ACTIVE.equals(researchMode);
    }

    private void tickResearch() {
        int year = world.getYear();
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() <= 0) { continue; }
            boolean player = isPlayerControlledCiv(civilization.getId());
            if (player && isResearchActive()) { continue; }
            TechNode next = pickResearch(civilization);
            if (next == null) { continue; }
            unlockNode(year, civilization, next);
        }
    }

    private TechNode pickResearch(Civilization civilization) {
        List<TechNode> affordable = new ArrayList<>();
        for (TechNode node : TechTree.getAvailable(civilization)) {
            if (TechTree.canAfford(civilization, node)) { affordable.add(node); }
        }
        if (affordable.isEmpty()) { return null; }
        List<TechNode> pool = byBranchPreference(affordable,
                node -> prefersBranch(civilization.getPersonality(), node.branch()));
        if (pool.isEmpty()) {
            boolean warlike = isWarlike(civilization);
            pool = byBranchPreference(affordable, node -> warlike
                    ? TechTree.BRANCH_MILITARY.equals(node.branch())
                    : TechTree.BRANCH_ECONOMY.equals(node.branch())
                            || TechTree.BRANCH_SOCIETY.equals(node.branch()));
        }
        if (pool.isEmpty()) { pool = affordable; }
        return pool.get(random.nextInt(pool.size()));
    }

    private static List<TechNode> byBranchPreference(List<TechNode> nodes, java.util.function.Predicate<TechNode> match) {
        List<TechNode> picked = new ArrayList<>();
        for (TechNode node : nodes) {
            if (match.test(node)) { picked.add(node); }
        }
        return picked;
    }

    private boolean isWarlike(Civilization civilization) {
        int diff = civilization.getMilitary() - civilization.getWelfare();
        if (diff > 5) { return true; }
        if (diff < -5) { return false; }
        return civilization.getId() % 2 == 0;
    }

    /** 供玩家主动研究（WorldController/ChatController）统一调用，补齐文化 +10、威望 +15。 */
    public void unlockNodeForPlayer(int year, Civilization civilization, TechNode node) {
        TechTree.pay(civilization, node);
        TechTree.unlock(civilization, node);
        civilization.setTechLevel(civilization.getTechLevel() + node.techBonus());
        civilization.addCulture(CULTURE_ON_TECH_BREAKTHROUGH);
        civilization.addPrestige(PRESTIGE_ON_TECH_BREAKTHROUGH);
        record(year, EventType.PLAYER_COMMAND,
                "【" + civilization.getName() + "】解锁了科技【" + node.name() + "】（科技 +" + node.techBonus() + "）。",
                RESEARCH_RARITY_PLAYER);
    }

    private void unlockNode(int year, Civilization civilization, TechNode node) {
        TechTree.pay(civilization, node);
        TechTree.unlock(civilization, node);
        civilization.setTechLevel(civilization.getTechLevel() + node.techBonus());
        civilization.addCulture(CULTURE_ON_TECH_BREAKTHROUGH);
        civilization.addPrestige(PRESTIGE_ON_TECH_BREAKTHROUGH);
        record(year, EventType.AI_EVENT,
                "【" + civilization.getName() + "】的学者发明了【" + node.name() + "】，举国欢庆"
                        + ("（" + civilization.personalityLabel() + "，科技 +" + node.techBonus() + "）")
                        + "。",
                isPlayerControlledCiv(civilization.getId()) ? RESEARCH_RARITY_PLAYER : RESEARCH_RARITY);
    }

    private String disasterName(double tech) {
        int tier = 0;
        while (tier < DISASTER_TECH_BREAKS.length && tech >= DISASTER_TECH_BREAKS[tier]) {
            tier++;
        }
        String[] names = DISASTER_TIERS[tier];
        return names[random.nextInt(names.length)];
    }

    private void checkDisaster(int year) {
        double climateDisasterMult = ClimateSystem.disasterChanceMultiplier(world.getPlanet());
        if (random.nextDouble() >= profile.disasterChance() * FALLBACK_EVENT_FACTOR * climateDisasterMult) { return; }
        Civilization civilization = randomAliveCivilization();
        if (civilization == null) { return; }
        double tech = totalTech();
        String regional = ClimateSystem.pickRegionalDisaster(world, civilization, random);
        String name = regional != null ? regional : disasterName(tech);
        double baseSeverity = 0.1 + random.nextDouble() * 0.25;
        double techFactor = Math.max(0.05, 1.0 - tech / 22000.0);
        double severity = baseSeverity * techFactor;
        long left = Math.round(civilization.getPopulation() * (1 - severity));
        if (left < profile.extinctionPopulation()) {
            record(year, EventType.EXTINCTION, civilization.getName() + "人口凋零，文明灭亡",
                    MajorEventRules.extinctionRarity());
            world.extinguishCivilization(civilization);
        } else {
            civilization.setPopulation(left);
        }
        food = Math.max(0, food * (1 - severity / 2));
        record(year, EventType.DISASTER,
                "【" + civilization.getName() + "】遭遇" + name + "，人口减少约"
                        + Math.round(severity * 100) + "%（" + ERAS[currentEraIndex] + "，世界总科技 "
                        + Math.round(tech) + "）。",
                MajorEventRules.disasterRarity(severity));
    }

    private void checkWar(int year) {
        int aliveCount = world.aliveCivilizationCount();
        if (aliveCount < 2 || totalTech() < profile.warTechThreshold()) { return; }
        Civilization a = randomAliveCivilization();
        if (a == null) { return; }
        if (random.nextDouble() >= 0.04 * FALLBACK_EVENT_FACTOR * warChanceFactor(a)) { return; }
        Civilization b = randomAliveCivilization();
        if (a == null || b == null || a == b) { return; }
        DiplomacyIntrigueService intrigue = resolvedIntrigueService();
        if (intrigue != null && intrigue.hasNonAggression(a.getId(), b.getId())) { return; }
        String detail = resolveWar(year, a, b);
        int jitter = random.nextInt(MajorEventRules.WAR_RARITY_JITTER + 1);
        record(year, EventType.WAR,
                "【" + a.getName() + "】（" + backgroundOf(a, b) + "）与【" + b.getName() + "】爆发战争（"
                        + detail + "）。",
                MajorEventRules.warRarity(totalTech(), jitter));
    }

    private void applyWarLoss(int year, Civilization civilization, long loss) {
        if (civilization.getPopulation() <= 0) { return; }
        long left = Math.max(0L, civilization.getPopulation() - loss);
        if (left < profile.extinctionPopulation()) {
            record(year, EventType.EXTINCTION, civilization.getName() + "人口凋零，文明灭亡",
                    MajorEventRules.extinctionRarity());
            world.extinguishCivilization(civilization);
            return;
        }
        civilization.setPopulation(left);
    }

    private void checkTechBreakthrough(int year) {
        if (random.nextDouble() >= 0.03 * FALLBACK_EVENT_FACTOR) { return; }
        Civilization civilization = randomAliveCivilization();
        if (civilization == null) { return; }
        int techGain = 3 + random.nextInt(11);
        civilization.gainTech(techGain);
        civilization.addCulture(CULTURE_ON_TECH_BREAKTHROUGH);
        civilization.addPrestige(PRESTIGE_ON_TECH_BREAKTHROUGH);
        food = Math.max(0, food * 1.1);
        resources = Math.max(0, resources * 1.1);
        record(year, EventType.TECH_BREAKTHROUGH,
                "【" + civilization.getName() + "】的学者取得突破，举国欢庆"
                        + "（" + civilization.personalityLabel() + "，科技 +" + techGain + "）。",
                MajorEventRules.techBreakthroughRarity(techGain));
    }

    private void checkNewCivilization(int year) {
        if (year < 20 || totalPopulation() <= 0) { return; }
        int aliveCount = world.aliveCivilizationCount();
        double chance = Math.max(MIN_BIRTH_CHANCE, BASE_BIRTH_CHANCE / (1 + aliveCount / 50.0));
        if (random.nextDouble() >= chance) { return; }
        Civilization source = randomAliveCivilization();
        if (source == null) { return; }
        long split = splitPopulation(source);
        if (split <= 0) { return; }
        source.setPopulation(source.getPopulation() - split);
        Set<String> usedNames = new LinkedHashSet<>();
        for (Civilization existing : world.getCivilizations()) {
            if (existing.getName() != null) usedNames.add(existing.getName());
        }
        String name = CivNameGenerator.pickSplitName(source.getName(), usedNames, random);
        Civilization civilization = world.spawnCivilization(name, split);
        record(year, EventType.CIVILIZATION_BIRTH, civilization.getName() + "从" + source.getName()
                + "分裂诞生，分裂人口 " + split, MajorEventRules.civilizationBirthRarity());
    }

    private long splitPopulation(Civilization source) {
        long headroom = source.getPopulation() - profile.extinctionPopulation() - 1;
        return Math.min(MAX_SPLIT_POPULATION, headroom);
    }

    private Civilization randomAliveCivilization() {
        List<Civilization> alive = new ArrayList<>();
        for (Civilization civilization : world.getCivilizations()) {
            if (civilization.getPopulation() > 0) { alive.add(civilization); }
        }
        return alive.isEmpty() ? null : alive.get(random.nextInt(alive.size()));
    }

    private long totalPopulation() { return world.totalPopulation(); }
    private double averageTechLevel() { return world.averageTechLevel(); }
    private int totalTech() { return world.totalTech(); }

    private void record(int year, EventType type, String description, int rarity) {
        stateLock.withWriteLock(() -> events.add(new GameEvent(year, type, description, rarity)));
    }

    public List<GameEvent> getEvents() {
        return stateLock.withReadLock(() -> Collections.unmodifiableList(new ArrayList<>(events)));
    }

    public List<GameEvent> drainEvents() {
        return stateLock.withWriteLock(() -> {
            List<GameEvent> drained = new ArrayList<>(events);
            events.clear();
            return drained;
        });
    }

    public double getFood() {
        return food;
    }

    public double getResources() {
        return resources;
    }

    public PlanetProfile getProfile() {
        return profile;
    }

    public String currentEra() {
        return ERAS[currentEraIndex];
    }

    public int currentEraIndex() {
        return currentEraIndex;
    }

    public String[] eras() {
        return ERAS.clone();
    }

    public void restoreState(double food, double resources, int eraIndex) {
        this.food = Math.max(0, food);
        this.resources = Math.max(0, resources);
        this.currentEraIndex = Math.max(0, Math.min(ERAS.length - 1, eraIndex));
    }
}
