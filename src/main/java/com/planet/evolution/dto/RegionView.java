package com.planet.evolution.dto;

import java.util.List;

/**
 * 单个区域的对外视图（包含真实地形数值与战略资源）。ownerCivId 为 0 表示无主。
 * explored 为 false 表示玩家还没探索到（前端盖黑雾遮罩）。
 * terrain 为地形类型：plains / mountain / desert / forest / tundra / jungle。
 */
public record RegionView(
        int id,
        String name,
        int ownerCivId,
        String ownerCivName,
        boolean explored,
        String terrain,
        String terrainLabel,
        int foodYield,
        int productionYield,
        int scienceYield,
        int defenseBonus,
        double moveCost,
        double habitability,
        int elevation,
        int fertility,
        String strategicResource,
        List<Integer> neighbors,
        String climate,
        String climateLabel,
        double localTemp,
        int rainfall,
        double climateFoodMult,
        double climateAttrition,
        int fortBonus,
        int infraLevel,
        boolean isCapital,
        long suzerainCivId,
        String blocId,
        String blocName) {

    /** 向后兼容旧 27 参构造器。 */
    public RegionView(int id, String name, int ownerCivId, String ownerCivName, boolean explored,
            String terrain, String terrainLabel, int foodYield, int productionYield, int scienceYield,
            int defenseBonus, double moveCost, double habitability, int elevation, int fertility,
            String strategicResource, List<Integer> neighbors, String climate, String climateLabel,
            double localTemp, int rainfall, double climateFoodMult, double climateAttrition,
            int fortBonus, int infraLevel, boolean isCapital, long suzerainCivId) {
        this(id, name, ownerCivId, ownerCivName, explored, terrain, terrainLabel, foodYield,
                productionYield, scienceYield, defenseBonus, moveCost, habitability, elevation,
                fertility, strategicResource, neighbors, climate, climateLabel, localTemp, rainfall,
                climateFoodMult, climateAttrition, fortBonus, infraLevel, isCapital, suzerainCivId, "", "");
    }

    /** 向后兼容旧 23 参构造器。 */
    public RegionView(int id, String name, int ownerCivId, String ownerCivName, boolean explored,
            String terrain, String terrainLabel, int foodYield, int productionYield, int scienceYield,
            int defenseBonus, double moveCost, double habitability, int elevation, int fertility,
            String strategicResource, List<Integer> neighbors, String climate, String climateLabel,
            double localTemp, int rainfall, double climateFoodMult, double climateAttrition) {
        this(id, name, ownerCivId, ownerCivName, explored, terrain, terrainLabel, foodYield,
                productionYield, scienceYield, defenseBonus, moveCost, habitability, elevation,
                fertility, strategicResource, neighbors, climate, climateLabel, localTemp, rainfall,
                climateFoodMult, climateAttrition, 0, 0, false, 0L);
    }

    /** 向后兼容旧 17 参构造器。 */
    public RegionView(int id, String name, int ownerCivId, String ownerCivName, boolean explored,
            String terrain, String terrainLabel, int foodYield, int productionYield, int scienceYield,
            int defenseBonus, double moveCost, double habitability, int elevation, int fertility,
            String strategicResource, List<Integer> neighbors) {
        this(id, name, ownerCivId, ownerCivName, explored, terrain, terrainLabel, foodYield,
                productionYield, scienceYield, defenseBonus, moveCost, habitability, elevation,
                fertility, strategicResource, neighbors, "temperate", "温带海洋/大陆", 15.0, 60, 1.0, 0.0);
    }

    /** 向后兼容旧 16 参构造器。 */
    public RegionView(int id, String name, int ownerCivId, String ownerCivName, boolean explored,
            String terrain, String terrainLabel, int foodYield, int productionYield, int scienceYield,
            int defenseBonus, double moveCost, double habitability, int elevation, int fertility,
            String strategicResource) {
        this(id, name, ownerCivId, ownerCivName, explored, terrain, terrainLabel, foodYield,
                productionYield, scienceYield, defenseBonus, moveCost, habitability, elevation,
                fertility, strategicResource, List.of());
    }
}
