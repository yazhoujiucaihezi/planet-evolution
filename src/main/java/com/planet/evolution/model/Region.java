package com.planet.evolution.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 一个地理区域。归属文明为 0 表示无主。 */
public class Region {

    /** 无主区域的归属 id。 */
    public static final int UNOWNED = 0;

    private final int id;
    private final String name;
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
        return getTerrainType().getDefenseBonus();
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
