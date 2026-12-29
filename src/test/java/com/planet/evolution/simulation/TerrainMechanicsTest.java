package com.planet.evolution.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.planet.evolution.api.WorldController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.dto.RegionView;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.RegionMap;
import com.planet.evolution.model.TerrainType;
import com.planet.evolution.model.World;

class TerrainMechanicsTest {

    @Test
    void allThirtyRegionsHaveValidTerrainNumericAttributesAndStrategicResources() {
        RegionMap map = new RegionMap();
        assertEquals(30, map.size());

        int strategicCount = 0;
        for (Region region : map.all()) {
            TerrainType type = region.getTerrainType();
            assertNotNull(type);
            assertEquals(type.getId(), region.getTerrain());
            assertEquals(type.getLabel(), region.getTerrainLabel());
            assertTrue(region.getFoodYield() >= 0);
            assertTrue(region.getProductionYield() >= 0);
            assertTrue(region.getScienceYield() >= 0);
            assertTrue(region.getDefenseBonus() >= 0);
            assertTrue(region.getMoveCost() >= 0.9);
            assertTrue(region.getHabitability() > 0.0);
            assertTrue(region.getElevation() >= 0 && region.getElevation() <= 100);
            assertTrue(region.getFertility() >= 0 && region.getFertility() <= 100);
            if (region.getStrategicResource() != null) {
                strategicCount++;
            }
        }
        assertEquals(15, strategicCount);

        // Verify representative strategic resource bonuses
        Region eastAsia = map.get(1); // forest + 铁矿 (+1 prod)
        assertEquals("铁矿", eastAsia.getStrategicResource());
        assertEquals(TerrainType.FOREST.getProductionYield() + 1, eastAsia.getProductionYield());

        Region westAsia = map.get(5); // desert + 石油 (+1 prod, +1 sci)
        assertEquals("石油", westAsia.getStrategicResource());
        assertEquals(TerrainType.DESERT.getProductionYield() + 1, westAsia.getProductionYield());
        assertEquals(TerrainType.DESERT.getScienceYield() + 1, westAsia.getScienceYield());

        Region centralAsia = map.get(4); // mountain + 良马 (-0.1 moveCost)
        assertEquals("良马", centralAsia.getStrategicResource());
        assertEquals(TerrainType.MOUNTAIN.getMoveCost() - 0.1, centralAsia.getMoveCost(), 0.001);

        Region eastEurope = map.get(9); // plains + 黑土 (+1 food)
        assertEquals("黑土", eastEurope.getStrategicResource());
        assertEquals(TerrainType.PLAINS.getFoodYield() + 1, eastEurope.getFoodYield());

        Region southAfrica = map.get(16); // plains + 金矿 (+1 prod, +1 food)
        assertEquals("金矿", southAfrica.getStrategicResource());
        assertEquals(TerrainType.PLAINS.getProductionYield() + 1, southAfrica.getProductionYield());
        assertEquals(TerrainType.PLAINS.getFoodYield() + 1, southAfrica.getFoodYield());
    }

    @Test
    void mountainDefenseOutperformsPlainsUnderIdenticalStrength() {
        // Seed 20261009L deterministic war comparison:
        // attacker pop=10000, tech=100 vs defender pop=10000, tech=100
        // Plains (+0% defense): ratio = 1.0 -> balanced (both lose ~20-35%)
        // Mountain (+60% defense): ratio = 0.625 <= 0.7 -> attacker loses heavily (+move attrition), defender loses little!
        World plainsWorld = new World(new Planet("盖亚", 15.0, 1.0), new Random(1L));
        Civilization pAtt = new Civilization(1L, "攻方", 0, 10_000L);
        Civilization pDef = new Civilization(2L, "守方", 0, 10_000L);
        pAtt.setTechLevel(100);
        pDef.setTechLevel(100);
        pAtt.replaceTerritory(List.of(9));   // 东欧 plains
        pDef.replaceTerritory(List.of(24));  // 南美南部 plains (+0% defense)
        plainsWorld.restoreCivilization(pAtt);
        plainsWorld.restoreCivilization(pDef);

        EvolutionEngine plainsEngine = new EvolutionEngine(plainsWorld, new EarthLikeProfile(), 999L);
        String plainsLog = plainsEngine.resolveWar(10, pAtt, pDef);

        World mountainWorld = new World(new Planet("盖亚", 15.0, 1.0), new Random(1L));
        Civilization mAtt = new Civilization(1L, "攻方", 0, 10_000L);
        Civilization mDef = new Civilization(2L, "守方", 0, 10_000L);
        mAtt.setTechLevel(100);
        mDef.setTechLevel(100);
        mAtt.replaceTerritory(List.of(9));   // 东欧 plains
        mDef.replaceTerritory(List.of(8));   // 南欧 mountain (+60% defense)
        mountainWorld.restoreCivilization(mAtt);
        mountainWorld.restoreCivilization(mDef);

        EvolutionEngine mountainEngine = new EvolutionEngine(mountainWorld, new EarthLikeProfile(), 999L);
        String mountainLog = mountainEngine.resolveWar(10, mAtt, mDef);

        assertTrue(mountainLog.contains("依托山地(+60%防御)"), "Expected mountain defense note in: " + mountainLog);
        assertTrue(!plainsLog.contains("防御)"), "Plains should not show defense bonus note in: " + plainsLog);
        assertTrue(mDef.getPopulation() > pDef.getPopulation(),
                "Mountain defender should survive with more pop (" + mDef.getPopulation()
                        + " vs plains " + pDef.getPopulation() + ")");
        assertTrue(mAtt.getPopulation() < pAtt.getPopulation(),
                "Attacker into mountains should lose more pop (" + mAtt.getPopulation()
                        + " vs plains " + pAtt.getPopulation() + ")");
    }

    @Test
    void plainsCivGrowsFasterThanDesertCivOverFixedTicks() {
        World plainsWorld = new World(new Planet("盖亚", 15.0, 1.0), new Random(7L));
        Civilization plainsCiv = new Civilization(1L, "平原国", 0, 5_000L);
        plainsCiv.setTechLevel(50);
        plainsCiv.replaceTerritory(List.of(9)); // 东欧 plains (food 4, hab 1.25)
        plainsWorld.restoreCivilization(plainsCiv);
        EvolutionEngine plainsEngine = new EvolutionEngine(plainsWorld, new EarthLikeProfile(), 123L);
        plainsEngine.setNarrateEnabled(false);

        World desertWorld = new World(new Planet("盖亚", 15.0, 1.0), new Random(7L));
        Civilization desertCiv = new Civilization(1L, "荒漠国", 0, 5_000L);
        desertCiv.setTechLevel(50);
        desertCiv.replaceTerritory(List.of(25)); // 澳大利亚 desert (food 0, hab 0.60)
        desertWorld.restoreCivilization(desertCiv);
        EvolutionEngine desertEngine = new EvolutionEngine(desertWorld, new EarthLikeProfile(), 123L);
        desertEngine.setNarrateEnabled(false);

        for (int i = 0; i < 40; i++) {
            plainsEngine.tick();
            desertEngine.tick();
        }

        assertTrue(plainsCiv.getPopulation() > desertCiv.getPopulation(),
                "Plains civ should grow faster than desert civ (" + plainsCiv.getPopulation()
                        + " vs " + desertCiv.getPopulation() + ")");
        assertTrue(plainsCiv.getPoints(Civilization.POINT_FOOD) >= desertCiv.getPoints(Civilization.POINT_FOOD),
                "Plains civ should accumulate at least as many food points");
    }

    @Test
    void controllerExposesNumericRegionViewsAndTerrainsEndpoint() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(42L));
        Civilization player = world.spawnCivilization("人类", 5000L);
        world.exploreAround(player);
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 20261009L, lock);
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldController controller = new WorldController(null, null, world, engine, null, mapper, null, null, lock);

        List<WorldController.TerrainTypeView> terrains = controller.getTerrains();
        assertEquals(6, terrains.size());
        assertTrue(terrains.stream().anyMatch(t -> "mountain".equals(t.id()) && t.defenseBonus() == 60));
        assertTrue(terrains.stream().anyMatch(t -> "plains".equals(t.id()) && t.foodYield() == 3));

        List<RegionView> regions = controller.getRegions(null);
        assertEquals(30, regions.size());
        RegionView eastAsia = regions.stream().filter(r -> r.id() == 1).findFirst().orElseThrow();
        assertEquals("forest", eastAsia.terrain());
        assertEquals("森林", eastAsia.terrainLabel());
        assertEquals("铁矿", eastAsia.strategicResource());
        assertEquals(TerrainType.FOREST.getProductionYield() + 1, eastAsia.productionYield());
        assertEquals(25, eastAsia.defenseBonus());
        assertTrue(eastAsia.elevation() >= 25 && eastAsia.elevation() <= 48);
        assertTrue(eastAsia.fertility() >= 58 && eastAsia.fertility() <= 78);

        // Unexplored region 5 should be redacted in getRegionDetail
        WorldController controllerWithService = new WorldController(
                new com.planet.evolution.service.impl.WorldServiceImpl(world, engine, mapper, null, lock),
                null, world, engine, null, mapper, null, null, lock);
        WorldController.RegionDetail hidden = controllerWithService.getRegionDetail(5, null);
        assertNotNull(hidden);
        org.junit.jupiter.api.Assertions.assertFalse(hidden.explored());
        assertTrue(hidden.terrainDetail().isEmpty());

        // Explored region 5 exposes full terrainDetail map
        world.findCivilization(1L).markExplored(5);
        WorldController.RegionDetail detail = controllerWithService.getRegionDetail(5, null);
        assertNotNull(detail);
        Map<String, Object> td = detail.terrainDetail();
        assertNotNull(td);
        assertEquals("desert", td.get("terrain"));
        assertEquals("沙漠", td.get("terrainLabel"));
        assertEquals("石油", td.get("strategicResource"));
        assertEquals(TerrainType.DESERT.getScienceYield() + 1, td.get("scienceYield"));
        assertNotNull(td.get("summary"));
    }
}
