package com.planet.evolution.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.api.WorldController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.dto.RegionView;
import com.planet.evolution.dto.WorldStateResponse;
import com.planet.evolution.gameplay.GodCrisisVictoryService;
import com.planet.evolution.gameplay.TradeGeoWarService;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.ClimateZone;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.TerrainType;
import com.planet.evolution.model.World;
import com.planet.evolution.service.SaveService;
import com.planet.evolution.service.impl.ClockServiceImpl;

class ClimateSystemTest {

    private final ObjectMapper om = new ObjectMapper();

    private record Fixture(World world, EvolutionEngine engine, WorldMapperImpl mapper, WorldStateLock lock) {}

    private Fixture createFixture() {
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(7L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 7L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);
        return new Fixture(world, engine, mapper, lock);
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void allThirtyRegionsMappedAndTemperatureRespectsLatitudeAndElevation() {
        Fixture f = createFixture();
        for (int id = 1; id <= 30; id++) {
            Region r = f.world.getRegionMap().get(id);
            assertNotNull(r, "region " + id + " missing");
            assertNotNull(r.getClimateZone(), "region " + id + " climateZone missing");
        }
        Region polar = f.world.getRegionMap().get(28);    // 南极洲 POLAR
        Region tropical = f.world.getRegionMap().get(2);  // 东南亚 TROPICAL
        Region alpine = f.world.getRegionMap().get(22);   // 南美西部 ALPINE
        assertEquals(ClimateZone.POLAR, polar.getClimateZone());
        assertEquals(ClimateZone.TROPICAL, tropical.getClimateZone());
        assertEquals(ClimateZone.ALPINE, alpine.getClimateZone());

        // 全球升温 +3°C 时极地放大效应必须强于热带
        double polarRise = polar.effectiveTemperature(18.0) - polar.effectiveTemperature(15.0);
        double tropRise = tropical.effectiveTemperature(18.0) - tropical.effectiveTemperature(15.0);
        assertTrue(polarRise > tropRise, "expected polar amplification: " + polarRise + " > " + tropRise);

        // 动态区域按地形推断气候带
        assertEquals(ClimateZone.ARID, ClimateZone.forRegion(99, TerrainType.DESERT));
        assertEquals(ClimateZone.POLAR, ClimateZone.forRegion(99, TerrainType.TUNDRA));
        assertEquals(ClimateZone.TROPICAL, ClimateZone.forRegion(99, TerrainType.JUNGLE));
    }

    @Test
    void industrialEmissionsRaiseCarbonTemperatureAndShiftPhase() {
        Fixture f = createFixture();
        Civilization ind = f.world.spawnCivilization("工业帝国", 5_000_000L);
        ind.setTechLevel(5500); // 工业/现代高排阶段
        double startCarbon = f.world.getPlanet().getCarbonLevel();
        double startTemp = f.world.getPlanet().getTemperature();

        for (int y = 1; y <= 140; y++) {
            ClimateSystem.tickGlobalClimate(f.world, y, new Random(1L));
        }

        assertTrue(f.world.getPlanet().getCarbonLevel() > startCarbon + 100.0,
                "expected significant CO2 rise, got " + f.world.getPlanet().getCarbonLevel());
        assertTrue(f.world.getPlanet().getTemperature() > startTemp + 1.2,
                "expected warming, got " + f.world.getPlanet().getTemperature());
        assertTrue(List.of("WARMING", "EXTREME_HEAT").contains(f.world.getPlanet().getClimatePhase()),
                "unexpected phase: " + f.world.getPlanet().getClimatePhase());
        assertTrue(f.world.getPlanet().getHabitability() < 1.0,
                "expected habitability drop under warming, got " + f.world.getPlanet().getHabitability());
    }

    @Test
    void climateModifiersAffectFoodHabitabilityAndExtremeAttrition() {
        Fixture f = createFixture();
        Region sub = f.world.getRegionMap().get(1);   // 东亚 亚热带季风
        Region polar = f.world.getRegionMap().get(28); // 南极洲 极地
        Region arid = f.world.getRegionMap().get(12);  // 北非 干旱

        assertTrue(sub.climateFoodMultiplier(15.0) > polar.climateFoodMultiplier(15.0));
        assertTrue(sub.climateHabitabilityMultiplier(15.0) > polar.climateHabitabilityMultiplier(15.0));
        assertTrue(polar.climateMoveAttrition(10.0) > sub.climateMoveAttrition(15.0));
        assertTrue(arid.climateMoveAttrition(21.0) > arid.climateMoveAttrition(15.0),
                "desert heat should increase attrition");
        assertTrue(polar.climateFoodMultiplier(19.0) > polar.climateFoodMultiplier(12.0),
                "warming should partially thaw polar farming");
    }

    @Test
    void reforestAndCleanEnergyProjectsReduceCarbonAndWarmingIndex() {
        Fixture f = createFixture();
        Civilization player = f.world.spawnCivilization("绿色联邦", 100_000L);
        Region r = f.world.getRegionMap().get(7); // 西欧 平原
        r.setOwnerCivId((int) player.getId());
        player.addRegion(r.getId());
        player.setPoints(Civilization.POINT_PRODUCTION, 50);
        player.setPoints(Civilization.POINT_SCIENCE, 30);

        f.world.getPlanet().setCarbonLevel(420.0);
        TradeGeoWarService svc = new TradeGeoWarService(f.lock, f.world, f.mapper, null);
        svc.onTick(1); // 同步一次 warmingIndexFromPlanet

        int initFert = r.getFertility();
        var reforest = svc.buildProject(null, "REFOREST", r.getId(), null);
        assertTrue(reforest.ok(), reforest.message());
        assertEquals(Math.min(100, initFert + 15), r.getFertility());
        assertTrue(f.world.getPlanet().getCarbonLevel() < 420.0);

        var clean = svc.buildProject(null, "CLEAN_ENERGY", r.getId(), null);
        assertTrue(clean.ok(), clean.message());
        assertEquals(1, f.world.getPlanet().getCleanEnergyProjects());
        assertTrue(f.world.getPlanet().getCarbonLevel() <= 355.0 + 0.01);

        TradeGeoWarService.GeoState state = svc.getGeoState();
        assertEquals(f.world.getPlanet().getCarbonLevel(), state.carbonLevel(), 0.01);
        assertEquals(f.world.getPlanet().climatePhaseLabel(), state.climatePhaseLabel());
    }

    @Test
    void nuclearWinterAndIceAgeCrisisCoolPlanetTemperature() {
        Fixture f = createFixture();
        f.world.spawnCivilization("幸存者", 20_000L);

        TradeGeoWarService geo = new TradeGeoWarService(f.lock, f.world, f.mapper, null);
        geo.triggerNuclearWinter(10);
        assertTrue(f.world.getPlanet().isNuclearWinterActive());
        for (int y = 1; y <= 10; y++) {
            ClimateSystem.tickGlobalClimate(f.world, y, null);
        }
        assertTrue(f.world.getPlanet().getTemperature() < 12.5,
                "nuclear winter should cool planet sharply, got " + f.world.getPlanet().getTemperature());

        // 重置后测小冰河天灾
        f.world.getPlanet().resetClimate();
        GodCrisisVictoryService crisis = new GodCrisisVictoryService(f.lock, f.world, f.mapper, f.engine, null, null);
        crisis.triggerCrisis(null, "ICE_AGE");
        assertTrue(f.world.getPlanet().isIceAgeCrisisActive());
        for (int y = 1; y <= 10; y++) {
            ClimateSystem.tickGlobalClimate(f.world, y, null);
        }
        assertTrue(f.world.getPlanet().getTemperature() < 12.8,
                "ice age crisis should cool planet, got " + f.world.getPlanet().getTemperature());
    }

    @Test
    void saveServicePersistsClimateAndLoadsLegacySaveSafely() throws Exception {
        Fixture f = createFixture();
        f.world.spawnCivilization("记录者", 50_000L);
        Planet p = f.world.getPlanet();
        p.setTemperature(17.4);
        p.setHabitability(0.91);
        p.setCarbonLevel(456.0);
        p.setClimatePhase("WARMING");
        p.setActiveClimateAnomaly("厄尔尼诺暖潮");
        p.setAnomalyYearsLeft(6);
        p.setAnomalyTempDelta(1.35);

        SaveService saveService = new SaveService(f.world, f.engine, f.mapper, om, f.lock);
        Method snapM = SaveService.class.getDeclaredMethod("snapshot");
        snapM.setAccessible(true);
        SaveService.WorldSave snap = (SaveService.WorldSave) snapM.invoke(saveService);
        assertEquals(456.0, snap.carbonLevel(), 0.01);
        assertEquals("WARMING", snap.climatePhase());
        assertEquals("厄尔尼诺暖潮", snap.activeClimateAnomaly());
        assertEquals(6, snap.anomalyYearsLeft());

        // 恢复到重置后的世界
        p.resetClimate();
        Method restoreM = SaveService.class.getDeclaredMethod("restore", SaveService.WorldSave.class);
        restoreM.setAccessible(true);
        restoreM.invoke(saveService, snap);
        assertEquals(456.0, p.getCarbonLevel(), 0.01);
        assertEquals("WARMING", p.getClimatePhase());
        assertEquals("厄尔尼诺暖潮", p.getActiveClimateAnomaly());
        assertEquals(6, p.getAnomalyYearsLeft());
        assertEquals(1.35, p.getAnomalyTempDelta(), 0.01);

        // 旧存档（无任何气候新字段）应安全回退默认值
        String legacyJson = """
                {"year":12,"planetName":"古星","temperature":15.0,"habitability":1.0,
                 "food":100.0,"resources":50.0,"currentEraIndex":0,"civilizations":[],
                 "events":[],"exploredRegionIds":[],"gameOver":false}
                """;
        SaveService.WorldSave legacy = om.readValue(legacyJson, SaveService.WorldSave.class);
        restoreM.invoke(saveService, legacy);
        assertEquals(Planet.DEFAULT_CARBON_LEVEL, p.getCarbonLevel(), 0.01);
        assertEquals("STABLE", p.getClimatePhase());
        assertEquals("", p.getActiveClimateAnomaly());
        assertEquals(0, p.getAnomalyYearsLeft());
    }

    @Test
    void worldControllerExposesClimateFieldsAndClimatesEndpoint() {
        Fixture f = createFixture();
        Civilization c = f.world.spawnCivilization("观象台", 30_000L);
        Region r1 = f.world.getRegionMap().get(1);
        r1.setOwnerCivId((int) c.getId());
        c.addRegion(r1.getId());
        f.world.exploreAround(c);
        f.world.getPlanet().setCarbonLevel(333.0);
        f.world.getPlanet().setClimatePhase("WARMING");

        WorldController controller = new WorldController(
                null, new ClockServiceImpl(f.mapper), f.world, f.engine, null, f.mapper, null, null, f.lock);

        WorldStateResponse ws = controller.getWorld(null);
        assertEquals(333.0, ws.world().carbonLevel(), 0.01);
        assertEquals("WARMING", ws.world().climatePhase());
        assertEquals("全球变暖", ws.world().climatePhaseLabel());

        List<WorldController.ClimateZoneView> zones = controller.getClimates();
        assertEquals(6, zones.size());

        List<RegionView> regions = controller.getRegions(null);
        assertFalse(regions.isEmpty());
        RegionView v1 = regions.stream().filter(rv -> rv.id() == 1).findFirst().orElseThrow();
        assertEquals("subtropical", v1.climate());
        assertEquals("亚热带季风", v1.climateLabel());
        assertTrue(v1.rainfall() > 0);

        WorldController.RegionDetail detail = controller.getRegionDetail(1, null);
        assertNotNull(detail);
        assertEquals("subtropical", detail.terrainDetail().get("climate"));
        assertNotNull(detail.terrainDetail().get("localTemp"));
        assertNotNull(detail.terrainDetail().get("climateSummary"));
    }
}
