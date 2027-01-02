package com.planet.evolution.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 一个地理区域。归属文明为 0 表示无主。 */
public class Region {

    /** 无主区域的归属 id。 */
    public static final int UNOWNED = 0;

    private final int id;
    private String name;
    private int ownerCivId;
    private final List<Integer> neighbors;
    /** 玩家是否已探索该区域：false 表示还在黑雾里（前端盖深色遮罩）。 */
    private boolean explored;
    /** 地形类型：plains / mountain / desert / forest / tundra / jungle。 */
    private String terrain;
    /** 海拔（0~100）。 */
    private final int elevation;
    /** 土壤肥沃度（0~100）。 */
    private int fertility;
    /** 战略资源名称（可为 null）。 */
    private final String strategicResource;
    /** 区域所属地理气候带。 */
    private ClimateZone climateZone;
    /** 玩家修筑的边防要塞防御加成（0~30%）。 */
    private int fortBonus = 0;
    /** 行省直辖投资基建等级（0~3）。 */
    private int infraLevel = 0;

    public Region(int id, String name, List<Integer> neighbors) {
        this(id, name, neighbors, "plains");
    }

    public Region(int id, String name, List<Integer> neighbors, String terrain) {
        this(id, name, neighbors, terrain,
                defaultElevation(id, TerrainType.fromCode(terrain)),
                defaultFertility(id, TerrainType.fromCode(terrain)),
                null);
    }

    public Region(int id, String name, List<Integer> neighbors, String terrain,
            int elevation, int fertility, String strategicResource) {
        this.id = id;
        this.name = name;
        this.ownerCivId = UNOWNED;
        this.neighbors = new ArrayList<>(neighbors);
        // 默认未探索，开局由 World.exploreAround 点亮玩家领土及一圈邻区
        this.explored = false;
        this.terrain = terrain == null || terrain.isBlank() ? TerrainType.PLAINS.getId() : terrain;
        this.elevation = Math.max(0, Math.min(100, elevation));
        this.fertility = Math.max(0, Math.min(100, fertility));
        this.strategicResource = (strategicResource == null || strategicResource.isBlank())
                ? null : strategicResource.trim();
        this.climateZone = ClimateZone.forRegion(id, TerrainType.fromCode(this.terrain));
    }

    /** 按区域 id 与地形确定性推导海拔（0~100）。 */
    static int defaultElevation(int id, TerrainType type) {
        return switch (type) {
            case MOUNTAIN -> rangedValue(id, 75, 95, 11);
            case PLAINS -> rangedValue(id, 8, 28, 7);
            case FOREST -> rangedValue(id, 25, 48, 13);
            case JUNGLE -> rangedValue(id, 15, 35, 17);
            case DESERT -> rangedValue(id, 22, 45, 19);
            case TUNDRA -> rangedValue(id, 30, 58, 23);
        };
    }

    /** 按区域 id 与地形确定性推导肥沃度（0~100）。 */
    static int defaultFertility(int id, TerrainType type) {
        return switch (type) {
            case PLAINS -> rangedValue(id, 75, 95, 29);
            case FOREST -> rangedValue(id, 58, 78, 31);
            case JUNGLE -> rangedValue(id, 55, 75, 37);
            case MOUNTAIN -> rangedValue(id, 15, 32, 41);
            case DESERT -> rangedValue(id, 10, 25, 43);
            case TUNDRA -> rangedValue(id, 18, 35, 47);
        };
    }

    private static int rangedValue(int id, int min, int max, int multiplier) {
        int span = max - min + 1;
        int hash = Math.abs(id * multiplier + 17);
        return min + (hash % span);
    }

    public int getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        if (name == null || name.isBlank()) return;
        String clean = name.trim();
        if (clean.length() > 20) clean = clean.substring(0, 20);
        this.name = clean;
    }

    public int getOwnerCivId() {
        return ownerCivId;
    }

    public void setOwnerCivId(int ownerCivId) {
        this.ownerCivId = ownerCivId;
    }

    public List<Integer> getNeighbors() {
        return Collections.unmodifiableList(neighbors);
    }

    /** 添加邻接区域（忽略自环与重复项），用于运河贯通等超级工程。 */
    public boolean addNeighbor(int neighborId) {
        if (neighborId == this.id || neighbors.contains(neighborId)) {
            return false;
        }
        neighbors.add(neighborId);
        return true;
    }

    /** 是否无主。 */
    public boolean isUnowned() {
        return ownerCivId == UNOWNED;
    }

    /** 玩家是否已探索；false 表示黑雾。 */
    public boolean isExplored() {
        return explored;
    }

    public void setExplored(boolean explored) {
        this.explored = explored;
    }

    /** 地形类型（plains / mountain / desert / forest / tundra / jungle）。 */
    public String getTerrain() {
        return terrain;
    }

    public void setTerrain(String terrain) {
        this.terrain = terrain == null || terrain.isBlank() ? TerrainType.PLAINS.getId() : terrain;
    }

    public TerrainType getTerrainType() {
        return TerrainType.fromCode(terrain);
    }

    public String getTerrainLabel() {
        return getTerrainType().getLabel();
    }

    public int getFoodYield() {
        int yield = getTerrainType().getFoodYield();
        if (strategicResource != null) {
            switch (strategicResource) {
                case "黑土", "香料", "金矿" -> yield += 1;
                default -> {
                }
            }
        }
        return yield;
    }

    public int getProductionYield() {
        int yield = getTerrainType().getProductionYield();
        if (strategicResource != null) {
            switch (strategicResource) {
                case "铁矿", "煤炭", "铜矿", "橡胶", "石油", "天然气", "铀矿", "金矿" -> yield += 1;
                default -> {
                }
            }
        }
        return yield;
    }

    public int getScienceYield() {
        int yield = getTerrainType().getScienceYield();
        if (strategicResource != null) {
            switch (strategicResource) {
                case "石油", "天然气", "铀矿" -> yield += 1;
                default -> {
                }
            }
        }
        return yield;
    }

    public int getDefenseBonus() {
        return getTerrainType().getDefenseBonus() + fortBonus;
    }

    public int getFortBonus() {
        return fortBonus;
    }

    public void setFortBonus(int fortBonus) {
        this.fortBonus = Math.max(0, Math.min(30, fortBonus));
    }

    public int getInfraLevel() {
        return infraLevel;
    }

    public void setInfraLevel(int infraLevel) {
        this.infraLevel = Math.max(0, Math.min(3, infraLevel));
    }

    public double getMoveCost() {
        double cost = getTerrainType().getMoveCost();
        if ("良马".equals(strategicResource)) {
            cost = Math.max(0.9, cost - 0.1);
        }
        return Math.round(cost * 100.0) / 100.0;
    }

    public double getHabitability() {
        return getTerrainType().getHabitability();
    }

    public int getElevation() {
        return elevation;
    }

    public int getFertility() {
        return fertility;
    }

    public void setFertility(int fertility) {
        this.fertility = Math.max(0, Math.min(100, fertility));
    }

    public String getStrategicResource() {
        return strategicResource;
    }

    public ClimateZone getClimateZone() {
        return climateZone == null ? ClimateZone.TEMPERATE : climateZone;
    }

    public void setClimateZone(ClimateZone climateZone) {
        if (climateZone != null) {
            this.climateZone = climateZone;
        }
    }

    public String getClimateCode() {
        return getClimateZone().getId();
    }

    public String getClimateLabel() {
        return getClimateZone().getLabel();
    }

    /** 区域实时气温（°C）：含纬度放大效应与海拔递减率。 */
    public double effectiveTemperature(double globalTemp) {
        ClimateZone cz = getClimateZone();
        double raw = cz.getBaseTemp() + (globalTemp - 15.0) * cz.getLatitudeSensitivity()
                - (elevation - 30) * 0.05;
        return Math.round(raw * 10.0) / 10.0;
    }

    /** 区域实时降雨指数（5~100）。 */
    public int effectiveRainfall(double globalTemp) {
        ClimateZone cz = getClimateZone();
        double delta = globalTemp - 15.0;
        double shift = switch (cz) {
            case ARID -> delta > 0 ? -delta * 2.5 : -delta * 1.2;
            case TROPICAL, SUBTROPICAL -> delta > 0 ? Math.sin(delta) * 5.0 + delta * 1.5 : delta * 2.0;
            case POLAR, ALPINE -> delta * 2.2;
            case TEMPERATE -> delta > 0 ? delta * 1.2 : delta * 1.8;
        };
        return (int) Math.round(clamp(cz.getBaseRainfall() + shift, 5.0, 100.0));
    }

    /** 区域气候对粮食产出的动态乘子（0.65~1.30）。 */
    public double climateFoodMultiplier(double globalTemp) {
        ClimateZone cz = getClimateZone();
        double delta = globalTemp - 15.0;
        double dynamic = 0.0;
        if (delta > 0) {
            dynamic = switch (cz) {
                case POLAR, ALPINE -> Math.min(0.16, delta * 0.045);
                case ARID, TROPICAL -> Math.max(-0.18, -delta * 0.045);
                case SUBTROPICAL, TEMPERATE -> Math.max(-0.12, delta > 1.8 ? -(delta - 1.8) * 0.04 : 0.015 * delta);
            };
        } else if (delta < 0) {
            dynamic = switch (cz) {
                case POLAR, ALPINE -> Math.max(-0.18, delta * 0.045);
                case TEMPERATE, SUBTROPICAL -> Math.max(-0.15, delta * 0.035);
                case ARID, TROPICAL -> Math.max(-0.08, delta * 0.018);
            };
        }
        return round3(clamp(1.0 + cz.getFoodMod() + dynamic, 0.65, 1.30));
    }

    /** 区域气候对工业产能的动态乘子（0.75~1.20）。 */
    public double climateProdMultiplier(double globalTemp) {
        ClimateZone cz = getClimateZone();
        double local = effectiveTemperature(globalTemp);
        double penalty = 0.0;
        if (local > 32.0) penalty = Math.min(0.12, (local - 32.0) * 0.02);
        else if (local < -10.0) penalty = Math.min(0.12, (-10.0 - local) * 0.015);
        return round3(clamp(1.0 + cz.getProdMod() - penalty, 0.75, 1.20));
    }

    /** 区域气候对科研产出的乘子（0.85~1.15）。 */
    public double climateSciMultiplier(double globalTemp) {
        return round3(clamp(1.0 + getClimateZone().getSciMod(), 0.85, 1.15));
    }

    /** 区域气候宜居度乘子（0.60~1.25），偏离舒适区 8~24°C 会扣分。 */
    public double climateHabitabilityMultiplier(double globalTemp) {
        ClimateZone cz = getClimateZone();
        double local = effectiveTemperature(globalTemp);
        double discomfort = 0.0;
        if (local < 8.0) discomfort = (8.0 - local) * 0.012;
        else if (local > 24.0) discomfort = (local - 24.0) * 0.015;
        return round3(clamp(cz.getHabitabilityMod() - Math.min(0.22, discomfort), 0.60, 1.25));
    }

    /** 区域气候引发的远征行军损耗（0.0~0.14）。 */
    public double climateMoveAttrition(double globalTemp) {
        ClimateZone cz = getClimateZone();
        double local = effectiveTemperature(globalTemp);
        double attr = cz.getBaseMoveAttrition();
        if (local < 0.0) attr += Math.min(0.06, (-local) * 0.005);
        else if (local > 31.0) attr += Math.min(0.05, (local - 31.0) * 0.008);
        return round3(clamp(attr, 0.0, 0.14));
    }

    /** 面向详情卡的简短气候摘要。 */
    public String climateSummary(double globalTemp) {
        ClimateZone cz = getClimateZone();
        double local = effectiveTemperature(globalTemp);
        int rain = effectiveRainfall(globalTemp);
        return cz.getLabel() + " · 气温 " + String.format("%.1f", local) + "°C · 降雨 " + rain + "%：" + cz.getDescription();
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double round3(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    /** 面向详情面板的简短中文战术摘要。 */
    public String tacticalSummary() {
        TerrainType type = getTerrainType();
        StringBuilder sb = new StringBuilder();
        sb.append(type.getLabel()).append(" · ").append(type.getDescription());
        if (strategicResource != null) {
            sb.append("（特产：").append(strategicResource).append("）");
        }
        return sb.toString();
    }
}
