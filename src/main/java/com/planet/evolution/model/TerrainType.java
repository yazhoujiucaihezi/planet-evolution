package com.planet.evolution.model;

/**
 * 六大基础地形及其核心数值属性。
 *
 * <p>产出与地形修正同时作用于人口承载力/增长、资源点与四柱、战斗防御/行军损耗以及领土扩张偏好。
 */
public enum TerrainType {

    PLAINS("plains", "平原", 3, 2, 1, 0, 1.0, 1.25, "沃野千里，人口增长核心，但易攻难守"),
    FOREST("forest", "森林", 2, 3, 1, 25, 1.3, 1.05, "林木丰茂，产能均衡且具备天然伏击防御"),
    JUNGLE("jungle", "雨林", 2, 1, 3, 25, 1.5, 0.95, "生物多样、科研加成高，行军推进受阻"),
    MOUNTAIN("mountain", "山地", 0, 3, 2, 60, 2.0, 0.70, "天然天险要塞与矿脉科研高地，极难攻克"),
    DESERT("desert", "沙漠", 0, 2, 1, 10, 1.6, 0.60, "干旱严酷低宜居，但深藏矿产与能源潜力"),
    TUNDRA("tundra", "苔原", 1, 1, 2, 20, 1.7, 0.65, "寒带低承载力，防守稳固且具寒地科研价值");

    private final String id;
    private final String label;
    private final int foodYield;
    private final int productionYield;
    private final int scienceYield;
    private final int defenseBonus;
    private final double moveCost;
    private final double habitability;
    private final String description;

    TerrainType(String id, String label, int foodYield, int productionYield, int scienceYield,
            int defenseBonus, double moveCost, double habitability, String description) {
        this.id = id;
        this.label = label;
        this.foodYield = foodYield;
        this.productionYield = productionYield;
        this.scienceYield = scienceYield;
        this.defenseBonus = defenseBonus;
        this.moveCost = moveCost;
        this.habitability = habitability;
        this.description = description;
    }

    /** 根据代码解析地形；空值或未知代码安全回退为 {@link #PLAINS}。 */
    public static TerrainType fromCode(String code) {
        if (code == null || code.isBlank()) {
            return PLAINS;
        }
        String normalized = code.trim().toLowerCase();
        for (TerrainType type : values()) {
            if (type.id.equals(normalized)) {
                return type;
            }
        }
        return PLAINS;
    }

    public String getId() {
        return id;
    }

    public String getLabel() {
        return label;
    }

    public int getFoodYield() {
        return foodYield;
    }

    public int getProductionYield() {
        return productionYield;
    }

    public int getScienceYield() {
        return scienceYield;
    }

    public int getDefenseBonus() {
        return defenseBonus;
    }

    public double getMoveCost() {
        return moveCost;
    }

    public double getHabitability() {
        return habitability;
    }

    public String getDescription() {
        return description;
    }
}
