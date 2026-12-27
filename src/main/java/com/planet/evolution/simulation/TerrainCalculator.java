package com.planet.evolution.simulation;

import com.planet.evolution.model.Region;

/**
 * 地形数值计算纯静态工具类（供 {@link EvolutionEngine} 与 {@link com.planet.evolution.api.ChatController} 共用）。
 */
public final class TerrainCalculator {

    private TerrainCalculator() {
    }

    /** 地形产出 -> 资源点/四柱倍率，平滑钳制在 [0.85, 1.25]。 */
    public static double yieldMultiplier(double avgYield) {
        return clamp(0.85 + (avgYield / 4.0) * 0.40, 0.85, 1.25);
    }

    /** 地形人口增长/承载力倍率：综合宜居度与平均粮产，平滑钳制在 [0.75, 1.30]。 */
    public static double growthMultiplier(double avgHabitability, double avgFood) {
        return clamp(0.6 * avgHabitability + 0.4 * (avgFood / 2.0), 0.75, 1.30);
    }

    /** 地形防御倍率：defenseBonus=60 返回 1.60。 */
    public static double defenseMultiplier(int defenseBonus) {
        return 1.0 + Math.max(0, defenseBonus) / 100.0;
    }

    /** 高行军消耗地形对进攻方增加的额外战损比例。 */
    public static double moveAttrition(double moveCost) {
        return moveCost > 1.2 ? (moveCost - 1.2) * 0.08 : 0.0;
    }

    /** 扩张选址评分：偏好高宜居且低行军消耗的无主相邻区域。 */
    public static double expansionScore(Region region) {
        if (region == null) {
            return -1.0;
        }
        return region.getHabitability() / Math.max(0.5, region.getMoveCost());
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
