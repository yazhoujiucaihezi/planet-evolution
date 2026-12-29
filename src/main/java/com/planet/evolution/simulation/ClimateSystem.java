package com.planet.evolution.simulation;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.ClimateZone;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;

/**
 * 纯静态气候演算引擎（零 Spring Bean 依赖）：
 * 负责自然长周期波动、厄尔尼诺/拉尼娜/火山冬/盛世大暖期异象、
 * 工业碳排放与清洁能源减排、全球温度与宜居度联动以及地域专属气候灾害。
 */
public final class ClimateSystem {

    public record ClimateTickReport(String eventText, int eventRarity, boolean positive) {}

    public record ClimateStats(double avgFoodMult, double avgProdMult, double avgSciMult,
            double avgHabMult, double avgTemp, int avgRainfall) {
        public static final ClimateStats NEUTRAL = new ClimateStats(1.0, 1.0, 1.0, 1.0, 15.0, 55);
    }

    private record AnomalyDef(String name, double tempDelta, int minYears, int maxYears, boolean positive, String desc) {}

    private static final AnomalyDef[] ANOMALIES = {
            new AnomalyDef("厄尔尼诺暖潮", 1.35, 7, 13, false, "赤道洋流异常增温，多地迎来干旱与强台风。"),
            new AnomalyDef("拉尼娜寒流", -1.15, 7, 13, false, "海表温度偏低，寒潮与暴雨频率上升。"),
            new AnomalyDef("超级火山冬", -2.10, 8, 12, false, "巨型火山喷发遮蔽阳光，全球农作物减产！"),
            new AnomalyDef("盛世大暖期", 0.90, 8, 13, true, "风调雨顺、暖湿适宜，北方冻土解冻丰收。")
    };

    private ClimateSystem() {}

    /** 计算指定文明当前领土的气候综合修正均值。 */
    public static ClimateStats climateStatsOf(World world, Civilization civ) {
        if (world == null || civ == null || civ.getTerritory().isEmpty()) {
            return ClimateStats.NEUTRAL;
        }
        double globalTemp = world.getPlanet().getTemperature();
        double food = 0, prod = 0, sci = 0, hab = 0, temp = 0, rain = 0;
        int count = 0;
        for (Integer rid : civ.getTerritory()) {
            Region r = world.getRegionMap().get(rid);
            if (r == null) continue;
            food += r.climateFoodMultiplier(globalTemp);
            prod += r.climateProdMultiplier(globalTemp);
            sci += r.climateSciMultiplier(globalTemp);
            hab += r.climateHabitabilityMultiplier(globalTemp);
            temp += r.effectiveTemperature(globalTemp);
            rain += r.effectiveRainfall(globalTemp);
            count++;
        }
        if (count == 0) return ClimateStats.NEUTRAL;
        return new ClimateStats(food / count, prod / count, sci / count, hab / count,
                round1(temp / count), (int) Math.round(rain / count));
    }

    /** 根据全球气候阶段返回自然灾害发生率倍率。 */
    public static double disasterChanceMultiplier(Planet planet) {
        if (planet == null) return 1.0;
        return switch (planet.getClimatePhase()) {
            case "EXTREME_HEAT" -> 1.55;
            case "ICE_AGE" -> 1.35;
            case "WARMING" -> 1.25;
            case "COOLING" -> 1.12;
            default -> 1.0;
        };
    }

    /** 若文明拥有领土，以 65% 概率从其主导气候带抽取专属气候灾害名；否则返回 null 回退时代灾害表。 */
    public static String pickRegionalDisaster(World world, Civilization civ, Random random) {
        if (world == null || civ == null || random == null || civ.getTerritory().isEmpty()) {
            return null;
        }
        if (random.nextDouble() >= 0.65) {
            return null;
        }
        Map<ClimateZone, Integer> counts = new HashMap<>();
        ClimateZone dominant = null;
        int best = 0;
        for (Integer rid : civ.getTerritory()) {
            Region r = world.getRegionMap().get(rid);
            if (r == null) continue;
            ClimateZone cz = r.getClimateZone();
            int n = counts.merge(cz, 1, Integer::sum);
            if (n > best) {
                best = n;
                dominant = cz;
            }
        }
        if (dominant == null) return null;
        String[] names = dominant.climateDisasters();
        return names.length == 0 ? null : names[random.nextInt(names.length)];
    }

    /**
     * 推进一年全球气候演化：自然周期、气候异象、工业碳排与清洁能源抵消、温度/宜居度/阶段更新。
     */
    public static ClimateTickReport tickGlobalClimate(World world, int year, Random random) {
        if (world == null || world.getPlanet() == null) return null;
        Planet planet = world.getPlanet();
        String prevPhase = planet.getClimatePhase();
        ClimateTickReport report = null;

        // 1. 周期性自然气候异象
        if (planet.getAnomalyYearsLeft() > 0) {
            int left = planet.getAnomalyYearsLeft() - 1;
            planet.setAnomalyYearsLeft(left);
            if (left == 0) {
                String ended = planet.getActiveClimateAnomaly();
                planet.setActiveClimateAnomaly("");
                planet.setAnomalyTempDelta(0.0);
                if (!ended.isEmpty()) {
                    report = new ClimateTickReport("气候异象「" + ended + "」逐步消退，全球气候趋于缓和。", 45, true);
                }
            }
        } else if (random != null && year >= 12 && !planet.isNuclearWinterActive() && !planet.isIceAgeCrisisActive()) {
            if (random.nextDouble() < 0.022) {
                AnomalyDef def = ANOMALIES[random.nextInt(ANOMALIES.length)];
                int span = def.minYears + random.nextInt(Math.max(1, def.maxYears - def.minYears + 1));
                planet.setActiveClimateAnomaly(def.name);
                planet.setAnomalyYearsLeft(span);
                planet.setAnomalyTempDelta(def.tempDelta);
                report = new ClimateTickReport(
                        "全球气候异象「" + def.name + "」降临（预计持续 " + span + " 年）：" + def.desc,
                        60, def.positive);
            }
        }

        // 2. 大气 CO₂ 排放与自然/清洁能源碳汇
        double emission = 0.0;
        List<Civilization> alive = world.aliveCivilizations();
        for (Civilization c : alive) {
            if (c.getEraIndex() >= 7 || c.getTechLevel() >= 1500) {
                double popFactor = Math.min(2.5, Math.max(0.05, c.getPopulation() / 2_000_000.0));
                double techFactor = Math.min(2.2, Math.max(0.2, c.getTechLevel() / 3500.0));
                double eraMult = c.getEraIndex() >= 11 ? 0.45 : (c.getEraIndex() >= 9 ? 1.15 : 0.85);
                emission += (0.28 + popFactor * 0.45 + techFactor * 0.35) * eraMult;
            }
        }
        if (planet.isClimateAccordActive()) {
            emission *= 0.55;
        }
        double cleanSink = planet.getCleanEnergyProjects() * 0.75;
        double naturalSink = planet.getCarbonLevel() > Planet.DEFAULT_CARBON_LEVEL ? 0.25 : -0.10;
        double netCarbon = emission - cleanSink - naturalSink;
        // 避免工业化前微小的自然偏移把碳浓度推离 280
        if (emission == 0.0 && cleanSink == 0.0 && Math.abs(planet.getCarbonLevel() - Planet.DEFAULT_CARBON_LEVEL) <= 0.15) {
            planet.setCarbonLevel(Planet.DEFAULT_CARBON_LEVEL);
        } else {
            planet.setCarbonLevel(clamp(planet.getCarbonLevel() + netCarbon, 200.0, 900.0));
        }

        // 3. 目标温度与平滑收敛
        double naturalCycle = Math.sin(year * 2.0 * Math.PI / 360.0) * 0.70;
        double co2Delta = (planet.getCarbonLevel() - Planet.DEFAULT_CARBON_LEVEL) / 140.0;
        double crisisDelta = (planet.isNuclearWinterActive() ? -3.8 : 0.0)
                + (planet.isIceAgeCrisisActive() ? -3.5 : 0.0);
        double targetTemp = clamp(Planet.DEFAULT_TEMPERATURE + naturalCycle + co2Delta
                + planet.getAnomalyTempDelta() + crisisDelta, -5.0, 26.0);
        double oldTemp = planet.getTemperature();
        double newTemp = round2(oldTemp + (targetTemp - oldTemp) * 0.35);
        planet.setTemperature(newTemp);

        // 4. 气候阶段与全球宜居度
        String newPhase = phaseFor(newTemp);
        planet.setClimatePhase(newPhase);
        double hab = round2(clamp(1.0 - Math.max(0.0, Math.abs(newTemp - Planet.DEFAULT_TEMPERATURE) - 1.0) * 0.055,
                0.58, 1.06));
        planet.setHabitability(hab);

        // 仅在阶段跃迁进入显著非稳定阶段且当前无异象播报时发出警示（防刷屏）
        if (report == null && !newPhase.equals(prevPhase) && !"STABLE".equals(newPhase)) {
            report = new ClimateTickReport(
                    "全球气候阶段演变为「" + planet.climatePhaseLabel() + "」（均温 "
                            + String.format("%.1f", newTemp) + "°C，CO₂ "
                            + Math.round(planet.getCarbonLevel()) + "ppm）。",
                    64, false);
        }
        return report;
    }

    /** 根据全球温度划分气候阶段。 */
    public static String phaseFor(double globalTemp) {
        double delta = globalTemp - Planet.DEFAULT_TEMPERATURE;
        if (delta <= -2.5) return "ICE_AGE";
        if (delta <= -1.0) return "COOLING";
        if (delta < 1.2) return "STABLE";
        if (delta < 2.8) return "WARMING";
        return "EXTREME_HEAT";
    }

    /** 将星球温室碳排折算为 0~100 变暖指数（与 TradeGeoWarService 双向对齐）。 */
    public static double warmingIndexFromPlanet(Planet planet) {
        if (planet == null) return 0.0;
        double co2Index = (planet.getCarbonLevel() - Planet.DEFAULT_CARBON_LEVEL) / 3.8;
        return clamp(co2Index, 0.0, 100.0);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
