package com.planet.evolution.dto;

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
        String strategicResource) {
}
