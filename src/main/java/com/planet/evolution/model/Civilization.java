package com.planet.evolution.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/** 一个文明（含部落、国家等阶段）：资源点、产出系数、四柱、性格、关系、记忆、目标、独立视野与同盟。 */
public class Civilization {

    public static final int PILLAR_INITIAL = 50, PILLAR_MIN = 0, PILLAR_MAX = 100;
    public static final int RELATION_MIN = -100, RELATION_MAX = 100;
    public static final int ALLY_RELATION_THRESHOLD = 50;
    public static final int MEMORY_LIMIT = 20, GOAL_PROGRESS_MAX = 100, PRESTIGE_EXPANSION = 10;
    public static final int MAX_UNREST = 100, MAX_CULTURE = 1000, MAX_PRESTIGE = 1000, MAX_TENSION = 100;
    public static final int CREDIBILITY_INITIAL = 80, CREDIBILITY_MIN = 0, CREDIBILITY_MAX = 100;
    public static final double MULTIPLIER_STEP = 1.2;

    public static final String[] ERAS = {
        "蒙昧时代", "石器时代", "农业时代", "青铜时代", "铁器时代",
        "古典时代", "中世纪", "文艺复兴", "蒸汽时代", "电气时代",
        "信息时代", "核子时代", "星际时代", "星系文明", "维度文明"
    };
    public static final double[] ERA_THRESHOLDS = {
        0, 50, 150, 300, 500, 800, 1200, 1800, 2500, 3500, 5000, 7000, 10000, 15000, 25000
    };

    public static final String POINT_FOOD = "food";
    public static final String POINT_PRODUCTION = "production";
    public static final String POINT_MILITARY = "military";
    public static final String POINT_CULTURE = "culture";
    public static final String POINT_SCIENCE = "science";
    public static final List<String> POINT_TYPES = List.of(
            POINT_FOOD, POINT_PRODUCTION, POINT_MILITARY, POINT_CULTURE, POINT_SCIENCE);
    private static final Map<String, String> POINT_LABELS = Map.of(
            POINT_FOOD, "农业", POINT_PRODUCTION, "工业", POINT_MILITARY, "军事",
            POINT_CULTURE, "文化", POINT_SCIENCE, "科学");

    public static final String PERSONALITY_WARMONGER = "warmonger";
    public static final String PERSONALITY_PACIFIST = "pacifist";
    public static final String PERSONALITY_SCIENTIST = "scientist";
    public static final String PERSONALITY_MERCHANT = "merchant";
    public static final String PERSONALITY_ZEALOT = "zealot";
    public static final String PERSONALITY_EXPANSIONIST = "expansionist";
    public static final List<String> PERSONALITIES = List.of(
            PERSONALITY_WARMONGER, PERSONALITY_PACIFIST, PERSONALITY_SCIENTIST,
            PERSONALITY_MERCHANT, PERSONALITY_ZEALOT, PERSONALITY_EXPANSIONIST);
    private static final Map<String, String> PERSONALITY_LABELS = Map.of(
            PERSONALITY_WARMONGER, "好战", PERSONALITY_PACIFIST, "和平", PERSONALITY_SCIENTIST, "科技至上",
            PERSONALITY_MERCHANT, "商业", PERSONALITY_ZEALOT, "宗教", PERSONALITY_EXPANSIONIST, "扩张");

    private final long id;
    private String name;
    private int foundedYear;
    private long population;
    private int techLevel;
    private int eraIndex;
    private final Map<String, Integer> points = new LinkedHashMap<>();
    private final Map<String, Double> pointFractions = new LinkedHashMap<>();
    private final Map<String, Double> multipliers = new LinkedHashMap<>();
    private final List<Integer> territory = new ArrayList<>();
    private int science = PILLAR_INITIAL, welfare = PILLAR_INITIAL, resource = PILLAR_INITIAL, military = PILLAR_INITIAL;
    private final Set<String> unlockedTechs = new LinkedHashSet<>();
    private final Set<Long> allies = new LinkedHashSet<>();
    private final Set<Integer> exploredRegions = new LinkedHashSet<>();
    private String personality;
    private final Map<String, Integer> relations = new LinkedHashMap<>();
    private final List<Memory> memories = new ArrayList<>();
    private String shortTermGoal = "", longTermGoal = "";
    private int goalProgress;
    private int unrest, culture, prestige, tension;
    private double unrestCarry, lastGrowthRate;
    private int peaceYears;
    private boolean warThisYear;
    private int credibility = CREDIBILITY_INITIAL;
    private String consolidatedMemory = "";
    private String secretPlan = "";
    private int lastConsolidatedYear;
    private final Map<String, Integer> emergentCooldownUntil = new LinkedHashMap<>();

    public Civilization(long id, String name, int foundedYear, long population) {
        this.id = id;
        this.name = name;
        this.foundedYear = foundedYear;
        this.population = population;
        this.techLevel = 1;
        this.eraIndex = eraIndexOf(techLevel);
        this.personality = randomPersonality();
        for (String t : POINT_TYPES) { points.put(t, 0); multipliers.put(t, 1.0); }
    }

    public static String pointLabel(String type) { return type == null ? "" : POINT_LABELS.getOrDefault(type, type); }
    public static boolean isPointType(String type) { return type != null && POINT_LABELS.containsKey(type.trim()); }
    public static String randomPersonality() { return PERSONALITIES.get(ThreadLocalRandom.current().nextInt(PERSONALITIES.size())); }
    public static String personalityLabelOf(String p) { return p == null ? "" : PERSONALITY_LABELS.getOrDefault(p, p); }
    public static int clampRelation(int value) { return clamp(value, RELATION_MIN, RELATION_MAX); }

    public static int eraIndexOf(int techLevel) {
        int era = 0;
        for (int i = 1; i < ERA_THRESHOLDS.length; i++) {
            if (techLevel >= ERA_THRESHOLDS[i]) era = i; else break;
        }
        return era;
    }

    private static int clamp(int value, int min, int max) { return Math.max(min, Math.min(max, value)); }

    // ==================== 性格 / 关系 / 记忆 / 目标 ====================

    public String getPersonality() { return personality; }
    public void setPersonality(String p) { this.personality = (p == null || p.isBlank()) ? randomPersonality() : p.trim(); }
    public String personalityLabel() { return personalityLabelOf(personality); }

    public int relationTo(long civId) { return relations.getOrDefault(String.valueOf(civId), 0); }
    public int adjustRelation(long civId, int delta) {
        int next = clampRelation(relationTo(civId) + delta);
        relations.put(String.valueOf(civId), next);
        return next;
    }
    public Map<String, Integer> getRelations() { return Collections.unmodifiableMap(relations); }
    public void replaceRelations(Map<String, Integer> source) {
        relations.clear();
        if (source != null) source.forEach((k, v) -> { if (k != null && v != null) relations.put(k, clampRelation(v)); });
    }

    public void remember(Memory memory) {
        if (memory == null) return;
        memories.add(memory);
        while (memories.size() > MEMORY_LIMIT) memories.remove(0);
        if (memory.targetCivId() > 0 && memory.targetCivId() != id) {
            adjustRelation(memory.targetCivId(), (int) Math.round(memory.sentiment() * 10));
        }
    }
    public List<Memory> getMemories() { return Collections.unmodifiableList(memories); }
    public List<Memory> recentMemories(int n) {
        return n <= 0 || memories.isEmpty() ? List.of()
                : Collections.unmodifiableList(memories.subList(Math.max(0, memories.size() - n), memories.size()));
    }
    public void replaceMemories(List<Memory> source) {
        memories.clear();
        if (source != null) {
            for (Memory m : source) if (m != null) memories.add(m);
            while (memories.size() > MEMORY_LIMIT) memories.remove(0);
        }
    }

    public String getShortTermGoal() { return shortTermGoal == null ? "" : shortTermGoal; }
    public void setShortTermGoal(String g) { this.shortTermGoal = g == null ? "" : g; }
    public String getLongTermGoal() { return longTermGoal == null ? "" : longTermGoal; }
    public void setLongTermGoal(String g) { this.longTermGoal = g == null ? "" : g; }
    public int getGoalProgress() { return goalProgress; }
    public void setGoalProgress(int p) { this.goalProgress = clamp(p, 0, GOAL_PROGRESS_MAX); }
    public void replaceGoals(String shortGoal, String longGoal, Integer progress) {
        this.shortTermGoal = shortGoal == null ? "" : shortGoal;
        this.longTermGoal = longGoal == null ? "" : longGoal;
        setGoalProgress(progress == null ? 0 : progress);
    }

    public int getEmergentCooldownUntil(String kind) {
        return kind == null ? 0 : emergentCooldownUntil.getOrDefault(kind, 0);
    }
    public void setEmergentCooldownUntil(String kind, int year) {
        if (kind != null && !kind.isBlank()) emergentCooldownUntil.put(kind, Math.max(0, year));
    }
    public Map<String, Integer> getEmergentCooldowns() { return Collections.unmodifiableMap(emergentCooldownUntil); }
    public void replaceEmergentCooldowns(Map<String, Integer> src) {
        emergentCooldownUntil.clear();
        if (src != null) src.forEach((k, v) -> { if (k != null && v != null) emergentCooldownUntil.put(k, Math.max(0, v)); });
    }

    public int getCredibility() { return credibility; }
    public void setCredibility(int v) { this.credibility = clamp(v, CREDIBILITY_MIN, CREDIBILITY_MAX); }
    public int adjustCredibility(int delta) { setCredibility(this.credibility + delta); return this.credibility; }
    public String getConsolidatedMemory() { return consolidatedMemory == null ? "" : consolidatedMemory; }
    public void setConsolidatedMemory(String s) { this.consolidatedMemory = s == null ? "" : s.trim(); }
    public String getSecretPlan() { return secretPlan == null ? "" : secretPlan; }
    public void setSecretPlan(String s) { this.secretPlan = s == null ? "" : s.trim(); }
    public int getLastConsolidatedYear() { return lastConsolidatedYear; }
    public void setLastConsolidatedYear(int y) { this.lastConsolidatedYear = Math.max(0, y); }

    // ==================== 基础信息 / 状态指标 / 和平 ====================

    public long getId() { return id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public int getFoundedYear() { return foundedYear; }
    public void setFoundedYear(int foundedYear) { this.foundedYear = foundedYear; }
    public long getPopulation() { return population; }
    public void setPopulation(long population) { this.population = population; }

    public int getUnrest() { return unrest; }
    public void setUnrest(int v) { this.unrest = clamp(v, 0, MAX_UNREST); }
    public void addUnrest(int d) { setUnrest(this.unrest + d); }
    public void addUnrestFractional(double amount) {
        if (amount <= 0) return;
        unrestCarry += amount;
        if (unrestCarry >= 1) { int whole = (int) Math.floor(unrestCarry); unrestCarry -= whole; addUnrest(whole); }
    }
    public int getCulture() { return culture; }
    public void setCulture(int v) { this.culture = clamp(v, 0, MAX_CULTURE); }
    public void addCulture(int d) { setCulture(this.culture + d); }
    public int getPrestige() { return prestige; }
    public void setPrestige(int v) { this.prestige = clamp(v, 0, MAX_PRESTIGE); }
    public void addPrestige(int d) { setPrestige(this.prestige + d); }
    public int getTension() { return tension; }
    public void setTension(int v) { this.tension = clamp(v, 0, MAX_TENSION); }
    public void addTension(int d) { setTension(this.tension + d); }
    public void replaceIndicators(Integer u, Integer c, Integer p, Integer t) {
        setUnrest(u == null ? 0 : u); setCulture(c == null ? 0 : c);
        setPrestige(p == null ? 0 : p); setTension(t == null ? 0 : t);
    }

    public double getLastGrowthRate() { return lastGrowthRate; }
    public void setLastGrowthRate(double r) { this.lastGrowthRate = r; }
    public int getPeaceYears() { return peaceYears; }
    public void setPeaceYears(int y) { this.peaceYears = Math.max(0, y); }
    public void addPeaceYear() { this.peaceYears++; }
    public void resetPeace() { this.peaceYears = 0; }
    public boolean isWarThisYear() { return warThisYear; }
    public void setWarThisYear(boolean w) { this.warThisYear = w; }

    // ==================== 科技 / 五种资源点 / 产出系数 ====================

    public int getTechLevel() { return techLevel; }
    public void setTechLevel(int techLevel) { this.techLevel = Math.max(0, techLevel); this.eraIndex = eraIndexOf(this.techLevel); }
    public void gainTech(int delta) {
        if (delta == 0) return;
        this.techLevel = Math.max(0, this.techLevel + delta);
        this.eraIndex = eraIndexOf(this.techLevel);
    }

    public int getPoints(String type) { return type == null ? 0 : points.getOrDefault(type.trim(), 0); }
    public void setPoints(String type, int value) {
        if (isPointType(type)) points.put(type.trim(), Math.max(0, value));
    }
    public void addPoints(String type, int delta) { setPoints(type, getPoints(type) + delta); }
    public void accumulatePoints(String type, double amount) {
        if (type == null || amount <= 0 || !isPointType(type.trim())) return;
        String key = type.trim();
        double total = pointFractions.getOrDefault(key, 0.0) + amount;
        int whole = (int) Math.floor(total);
        pointFractions.put(key, total - whole);
        if (whole > 0) addPoints(key, whole);
    }
    public Map<String, Integer> pointMap() {
        Map<String, Integer> copy = new LinkedHashMap<>();
        for (String t : POINT_TYPES) copy.put(t, points.getOrDefault(t, 0));
        return copy;
    }
    public int totalPoints() {
        long total = 0;
        for (int v : points.values()) total += v;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, total));
    }

    public double getMultiplier(String type) { return type == null ? 1.0 : multipliers.getOrDefault(type.trim(), 1.0); }
    public void setMultiplier(String type, double value) {
        if (isPointType(type)) multipliers.put(type.trim(), Math.max(0.0, value));
    }
    public void bumpMultiplier(String type) {
        if (isPointType(type)) setMultiplier(type, getMultiplier(type) * MULTIPLIER_STEP);
    }

    public int getEraIndex() { return eraIndex; }
    public void setEraIndex(int eraIndex) { this.eraIndex = clamp(eraIndex, 0, ERAS.length - 1); }
    public String currentEra() { return ERAS[clamp(eraIndex, 0, ERAS.length - 1)]; }

    // ==================== 四柱 / 领土 / 独立视野 / 同盟 / 科技树 ====================

    public int getScience() { return science; }
    public void setScience(int v) { this.science = clamp(v, PILLAR_MIN, PILLAR_MAX); }
    public int getWelfare() { return welfare; }
    public void setWelfare(int v) { this.welfare = clamp(v, PILLAR_MIN, PILLAR_MAX); }
    public int getResource() { return resource; }
    public void setResource(int v) { this.resource = clamp(v, PILLAR_MIN, PILLAR_MAX); }
    public int getMilitary() { return military; }
    public void setMilitary(int v) { this.military = clamp(v, PILLAR_MIN, PILLAR_MAX); }

    public List<Integer> getTerritory() { return Collections.unmodifiableList(territory); }
    public void addRegion(int regionId) {
        if (!territory.contains(regionId)) { territory.add(regionId); addPrestige(PRESTIGE_EXPANSION); }
    }
    public void removeRegion(int regionId) { territory.remove(Integer.valueOf(regionId)); }
    /** 将已拥有的指定区域设为首都（置为领土列表首位）。 */
    public boolean setCapital(int regionId) {
        int idx = territory.indexOf(regionId);
        if (idx < 0) return false;
        if (idx == 0) return true;
        territory.remove(idx);
        territory.add(0, regionId);
        return true;
    }
    public void replaceTerritory(List<Integer> regionIds) {
        territory.clear();
        if (regionIds != null) for (Integer id : regionIds) if (id != null) territory.add(id);
    }

    public Set<Integer> getExploredRegions() {
        synchronized (exploredRegions) { return Collections.unmodifiableSet(new LinkedHashSet<>(exploredRegions)); }
    }
    public boolean hasExplored(int regionId) { synchronized (exploredRegions) { return exploredRegions.contains(regionId); } }
    public void markExplored(int regionId) {
        if (regionId > 0) synchronized (exploredRegions) { exploredRegions.add(regionId); }
    }
    public void addAllExplored(Collection<Integer> ids) {
        if (ids == null) return;
        synchronized (exploredRegions) { for (Integer id : ids) if (id != null && id > 0) exploredRegions.add(id); }
    }
    public void replaceExploredRegions(Collection<Integer> ids) {
        synchronized (exploredRegions) {
            exploredRegions.clear();
            if (ids != null) for (Integer id : ids) if (id != null && id > 0) exploredRegions.add(id);
        }
    }

    public void formAlliance(long otherCivId) {
        if (otherCivId > 0 && otherCivId != id) synchronized (allies) { allies.add(otherCivId); }
    }
    public void breakAlliance(long otherCivId) { synchronized (allies) { allies.remove(otherCivId); } }
    public boolean isAlliedWith(long otherCivId) {
        if (otherCivId <= 0 || otherCivId == id) return false;
        synchronized (allies) { if (allies.contains(otherCivId)) return true; }
        return relationTo(otherCivId) > ALLY_RELATION_THRESHOLD;
    }
    public Set<Long> getAllies() { synchronized (allies) { return Collections.unmodifiableSet(new LinkedHashSet<>(allies)); } }
    public void replaceAllies(Collection<Long> ids) {
        synchronized (allies) {
            allies.clear();
            if (ids != null) for (Long a : ids) if (a != null && a > 0 && a != id) allies.add(a);
        }
    }

    public Set<String> getUnlockedTechs() { return Collections.unmodifiableSet(unlockedTechs); }
    public boolean hasUnlockedTech(String techId) { return techId != null && unlockedTechs.contains(techId); }
    public void unlockTech(String techId) { if (techId != null && !techId.isBlank()) unlockedTechs.add(techId.trim()); }
    public void replaceUnlockedTechs(Collection<String> techIds) {
        unlockedTechs.clear();
        if (techIds != null) for (String t : techIds) unlockTech(t);
    }
}
