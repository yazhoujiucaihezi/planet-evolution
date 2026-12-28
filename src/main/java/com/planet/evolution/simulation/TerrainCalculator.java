package com.planet.evolution.simulation;

import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;

/** 地形数值计算纯静态工具类（供 {@link EvolutionEngine} 与 {@link com.planet.evolution.api.ChatController} 共用）。 */
public final class TerrainCalculator {

    public record TerrainStats(double avgFood, double avgProduction, double avgScience, double avgHabitability) {
        public static final TerrainStats NEUTRAL = new TerrainStats(2.0, 2.0, 1.5, 1.0);
    }

    private TerrainCalculator() {}

    public static TerrainStats terrainStatsOf(World world, Civilization civ) {
        if (world == null || civ == null || civ.getTerritory().isEmpty()) return TerrainStats.NEUTRAL;
        double food = 0, prod = 0, sci = 0, hab = 0;
        int count = 0;
        for (Integer regionId : civ.getTerritory()) {
            Region r = world.getRegionMap().get(regionId);
            if (r == null) continue;
            food += r.getFoodYield(); prod += r.getProductionYield();
            sci += r.getScienceYield(); hab += r.getHabitability();
            count++;
        }
        return count == 0 ? TerrainStats.NEUTRAL : new TerrainStats(food / count, prod / count, sci / count, hab / count);
    }

    public static double terrainGrowthMultiplier(World world, Civilization civ) {
        TerrainStats s = terrainStatsOf(world, civ);
        return growthMultiplier(s.avgHabitability(), s.avgFood());
    }

    public static double yieldMultiplier(double avgYield) { return clamp(0.85 + (avgYield / 4.0) * 0.40, 0.85, 1.25); }
    public static double growthMultiplier(double avgHabitability, double avgFood) {
        return clamp(0.6 * avgHabitability + 0.4 * (avgFood / 2.0), 0.75, 1.30);
    }
    public static double defenseMultiplier(int defenseBonus) { return 1.0 + Math.max(0, defenseBonus) / 100.0; }
    public static double moveAttrition(double moveCost) { return moveCost > 1.2 ? (moveCost - 1.2) * 0.08 : 0.0; }
    public static double expansionScore(Region region) {
        return region == null ? -1.0 : region.getHabitability() / Math.max(0.5, region.getMoveCost());
    }

    private static double clamp(double value, double min, double max) { return Math.max(min, Math.min(max, value)); }
}
