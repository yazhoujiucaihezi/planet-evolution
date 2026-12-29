package com.planet.evolution.model;

import java.util.Map;

/**
 * 六大地理气候带及其数值属性与灾害谱系。
 *
 * <p>配合 {@link TerrainType} 地形与星球全球气温，共同决定各区域的实时温度、降雨、
 * 农业/工业/科研修正、宜居度与远征行军损耗。
 */
public enum ClimateZone {

    TROPICAL("tropical", "热带湿润", 27.0, 85, 0.90, 0.10, -0.05, 0.05, 0.03, 0.98, "#16a085",
            "高温多雨，生物繁茂，但湿热行军易损兵",
            new String[]{"超强台风", "季风洪涝", "热带疫病"}),
    ARID("arid", "干旱荒漠", 25.0, 18, 1.15, -0.18, 0.05, 0.00, 0.05, 0.80, "#d4943a",
            "酷热少雨，农耕艰难，远征补给损耗高",
            new String[]{"超级沙尘暴", "特大旱灾", "干热风"}),
    SUBTROPICAL("subtropical", "亚热带季风", 19.5, 68, 1.00, 0.15, 0.05, 0.05, 0.00, 1.12, "#5cb85c",
            "雨热同期，沃土丰产，文明摇篮",
            new String[]{"梅雨洪涝", "台风", "伏旱"}),
    TEMPERATE("temperate", "温带海洋/大陆", 13.5, 62, 1.05, 0.12, 0.10, 0.08, 0.00, 1.15, "#3a9d6a",
            "四季分明，宜居均衡，农工科全面发展",
            new String[]{"特大洪涝", "倒春寒", "严重旱灾"}),
    ALPINE("alpine", "高原寒旱", 6.5, 38, 1.20, -0.12, 0.08, 0.05, 0.04, 0.85, "#6b8299",
            "高寒稀薄，易守难攻，行军受寒潮制约",
            new String[]{"高原雪崩", "暴风雪", "寒潮"}),
    POLAR("polar", "极地寒带", -6.0, 28, 1.65, -0.22, -0.08, 0.06, 0.07, 0.72, "#5dade2",
            "冰封严寒，极地放大效应显著，行军冻伤高",
            new String[]{"极地暴风雪", "百年寒潮", "冻土塌陷"});

    /** 静态 30 区域按真实地理经纬度与季风/洋流格局精确映射。 */
    private static final Map<Integer, ClimateZone> REGION_CLIMATES = Map.ofEntries(
            // TROPICAL (8)
            Map.entry(2, TROPICAL),   // 东南亚
            Map.entry(3, TROPICAL),   // 南亚
            Map.entry(13, TROPICAL),  // 西非
            Map.entry(14, TROPICAL),  // 中非
            Map.entry(19, TROPICAL),  // 中美
            Map.entry(20, TROPICAL),  // 加勒比
            Map.entry(21, TROPICAL),  // 南美北部
            Map.entry(27, TROPICAL),  // 太平洋岛屿
            // ARID (4)
            Map.entry(4, ARID),       // 中亚
            Map.entry(5, ARID),       // 西亚
            Map.entry(12, ARID),      // 北非
            Map.entry(25, ARID),      // 澳大利亚
            // SUBTROPICAL (6)
            Map.entry(1, SUBTROPICAL),  // 东亚
            Map.entry(8, SUBTROPICAL),  // 南欧
            Map.entry(15, SUBTROPICAL), // 东非
            Map.entry(16, SUBTROPICAL), // 南非
            Map.entry(23, SUBTROPICAL), // 南美东部
            Map.entry(30, SUBTROPICAL), // 大西洋岛屿
            // TEMPERATE (6)
            Map.entry(7, TEMPERATE),  // 西欧
            Map.entry(9, TEMPERATE),  // 东欧
            Map.entry(10, TEMPERATE), // 中欧
            Map.entry(17, TEMPERATE), // 北美东部
            Map.entry(24, TEMPERATE), // 南美南部
            Map.entry(26, TEMPERATE), // 新西兰
            // ALPINE (2)
            Map.entry(18, ALPINE),    // 北美西部
            Map.entry(22, ALPINE),    // 南美西部
            // POLAR (4)
            Map.entry(6, POLAR),      // 北亚
            Map.entry(11, POLAR),     // 北欧
            Map.entry(28, POLAR),     // 南极洲
            Map.entry(29, POLAR)      // 北极
    );

    private final String id;
    private final String label;
    private final double baseTemp;
    private final int baseRainfall;
    private final double latitudeSensitivity;
    private final double foodMod;
    private final double prodMod;
    private final double sciMod;
    private final double baseMoveAttrition;
    private final double habitabilityMod;
    private final String colorHex;
    private final String description;
    private final String[] disasters;

    ClimateZone(String id, String label, double baseTemp, int baseRainfall, double latitudeSensitivity,
            double foodMod, double prodMod, double sciMod, double baseMoveAttrition,
            double habitabilityMod, String colorHex, String description, String[] disasters) {
        this.id = id;
        this.label = label;
        this.baseTemp = baseTemp;
        this.baseRainfall = baseRainfall;
        this.latitudeSensitivity = latitudeSensitivity;
        this.foodMod = foodMod;
        this.prodMod = prodMod;
        this.sciMod = sciMod;
        this.baseMoveAttrition = baseMoveAttrition;
        this.habitabilityMod = habitabilityMod;
        this.colorHex = colorHex;
        this.description = description;
        this.disasters = disasters;
    }

    /** 根据代码解析气候带；空值或未知代码安全回退为 {@link #TEMPERATE}。 */
    public static ClimateZone fromCode(String code) {
        if (code == null || code.isBlank()) {
            return TEMPERATE;
        }
        String normalized = code.trim().toLowerCase();
        for (ClimateZone zone : values()) {
            if (zone.id.equals(normalized)) {
                return zone;
            }
        }
        return TEMPERATE;
    }

    /** 按区域 id 映射默认气候带；动态区域（id > 30）按地形推断。 */
    public static ClimateZone forRegion(int regionId, TerrainType terrain) {
        ClimateZone mapped = REGION_CLIMATES.get(regionId);
        if (mapped != null) {
            return mapped;
        }
        TerrainType safe = terrain == null ? TerrainType.PLAINS : terrain;
        return switch (safe) {
            case JUNGLE -> TROPICAL;
            case DESERT -> ARID;
            case TUNDRA -> POLAR;
            case MOUNTAIN -> ALPINE;
            case FOREST -> TEMPERATE;
            case PLAINS -> SUBTROPICAL;
        };
    }

    /** 该气候带专属灾害名称数组（防御性克隆）。 */
    public String[] climateDisasters() {
        return disasters.clone();
    }

    public String getId() {
        return id;
    }

    public String getLabel() {
        return label;
    }

    public double getBaseTemp() {
        return baseTemp;
    }

    public int getBaseRainfall() {
        return baseRainfall;
    }

    public double getLatitudeSensitivity() {
        return latitudeSensitivity;
    }

    public double getFoodMod() {
        return foodMod;
    }

    public double getProdMod() {
        return prodMod;
    }

    public double getSciMod() {
        return sciMod;
    }

    public double getBaseMoveAttrition() {
        return baseMoveAttrition;
    }

    public double getHabitabilityMod() {
        return habitabilityMod;
    }

    public String getColorHex() {
        return colorHex;
    }

    public String getDescription() {
        return description;
    }
}
