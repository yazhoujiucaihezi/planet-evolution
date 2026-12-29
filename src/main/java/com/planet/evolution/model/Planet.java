package com.planet.evolution.model;

/** 星球状态（含全球气候与大气碳排指标）。 */
public class Planet {

    public static final double DEFAULT_TEMPERATURE = 15.0;
    public static final double DEFAULT_HABITABILITY = 1.0;
    public static final double DEFAULT_CARBON_LEVEL = 280.0;
    public static final double MIN_CARBON_LEVEL = 180.0;
    public static final double MAX_CARBON_LEVEL = 950.0;

    private String name;
    private double temperature;
    private double habitability;
    /** 大气二氧化碳浓度（ppm），工业化前基准 280.0。 */
    private double carbonLevel = DEFAULT_CARBON_LEVEL;
    /** 气候阶段：ICE_AGE / COOLING / STABLE / WARMING / EXTREME_HEAT。 */
    private String climatePhase = "STABLE";
    /** 当前活跃的自然气候异象名称（空串表示无）。 */
    private String activeClimateAnomaly = "";
    private int anomalyYearsLeft = 0;
    private double anomalyTempDelta = 0.0;

    // 跨模块轻量同步标志（由 TradeGeoWarService / GodCrisisVictoryService 更新，避免 Bean 循环依赖）
    private volatile boolean nuclearWinterActive = false;
    private volatile boolean iceAgeCrisisActive = false;
    private volatile boolean climateAccordActive = false;
    private volatile int cleanEnergyProjects = 0;

    public Planet(String name, double temperature, double habitability) {
        this.name = name;
        this.temperature = temperature;
        this.habitability = habitability;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public double getTemperature() {
        return temperature;
    }

    public void setTemperature(double temperature) {
        this.temperature = temperature;
    }

    public double getHabitability() {
        return habitability;
    }

    public void setHabitability(double habitability) {
        this.habitability = habitability;
    }

    public double getCarbonLevel() {
        return carbonLevel;
    }

    public void setCarbonLevel(double carbonLevel) {
        this.carbonLevel = Math.max(MIN_CARBON_LEVEL, Math.min(MAX_CARBON_LEVEL, carbonLevel));
    }

    public String getClimatePhase() {
        return climatePhase == null || climatePhase.isBlank() ? "STABLE" : climatePhase;
    }

    public void setClimatePhase(String climatePhase) {
        this.climatePhase = (climatePhase == null || climatePhase.isBlank()) ? "STABLE" : climatePhase;
    }

    public String climatePhaseLabel() {
        return switch (getClimatePhase()) {
            case "ICE_AGE" -> "冰河寒期";
            case "COOLING" -> "小冰期";
            case "WARMING" -> "全球变暖";
            case "EXTREME_HEAT" -> "极热危机";
            default -> "气候温和";
        };
    }

    public String getActiveClimateAnomaly() {
        return activeClimateAnomaly == null ? "" : activeClimateAnomaly;
    }

    public void setActiveClimateAnomaly(String activeClimateAnomaly) {
        this.activeClimateAnomaly = activeClimateAnomaly == null ? "" : activeClimateAnomaly;
    }

    public int getAnomalyYearsLeft() {
        return anomalyYearsLeft;
    }

    public void setAnomalyYearsLeft(int anomalyYearsLeft) {
        this.anomalyYearsLeft = Math.max(0, anomalyYearsLeft);
    }

    public double getAnomalyTempDelta() {
        return anomalyTempDelta;
    }

    public void setAnomalyTempDelta(double anomalyTempDelta) {
        this.anomalyTempDelta = anomalyTempDelta;
    }

    public boolean isNuclearWinterActive() {
        return nuclearWinterActive;
    }

    public void setNuclearWinterActive(boolean nuclearWinterActive) {
        this.nuclearWinterActive = nuclearWinterActive;
    }

    public boolean isIceAgeCrisisActive() {
        return iceAgeCrisisActive;
    }

    public void setIceAgeCrisisActive(boolean iceAgeCrisisActive) {
        this.iceAgeCrisisActive = iceAgeCrisisActive;
    }

    public boolean isClimateAccordActive() {
        return climateAccordActive;
    }

    public void setClimateAccordActive(boolean climateAccordActive) {
        this.climateAccordActive = climateAccordActive;
    }

    public int getCleanEnergyProjects() {
        return cleanEnergyProjects;
    }

    public void setCleanEnergyProjects(int cleanEnergyProjects) {
        this.cleanEnergyProjects = Math.max(0, cleanEnergyProjects);
    }

    /** 重置星球气候、碳浓度、异象与跨模块危机标志至初始温和态。 */
    public void resetClimate() {
        this.temperature = DEFAULT_TEMPERATURE;
        this.habitability = DEFAULT_HABITABILITY;
        this.carbonLevel = DEFAULT_CARBON_LEVEL;
        this.climatePhase = "STABLE";
        this.activeClimateAnomaly = "";
        this.anomalyYearsLeft = 0;
        this.anomalyTempDelta = 0.0;
        this.nuclearWinterActive = false;
        this.iceAgeCrisisActive = false;
        this.climateAccordActive = false;
        this.cleanEnergyProjects = 0;
    }
}
