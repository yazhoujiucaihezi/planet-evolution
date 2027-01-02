package com.planet.evolution.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** 世界状态：年份、星球、文明列表与公共查询/几何关系方法。 */
public class World {

    private int year;
    private final Planet planet;
    private final List<Civilization> civilizations = new ArrayList<>();
    private long nextCivilizationId = 1;
    private final RegionMap regionMap = new RegionMap();
    private final Random regionRandom;

    public World(Planet planet) { this(planet, new Random()); }

    public World(Planet planet, Random regionRandom) {
        this.planet = planet;
        this.regionRandom = regionRandom;
    }

    public Civilization spawnCivilization(String name) { return spawnCivilization(name, 1000L); }

    public Civilization spawnCivilization(String name, long initialPopulation) {
        Civilization civ = new Civilization(nextCivilizationId++, name, year, initialPopulation);
        civilizations.add(civ);
        Region region = regionMap.randomUnowned(regionRandom);
        if (region != null) {
            region.setOwnerCivId((int) civ.getId());
            civ.addRegion(region.getId());
            exploreAround(civ);
        }
        return civ;
    }

    /** 在指定区域创建一个新文明（用于分封附庸、边疆自治独立或自定义建国）。 */
    public Civilization spawnCivilizationAtRegion(String name, long initialPopulation, int regionId) {
        Civilization civ = new Civilization(nextCivilizationId++, name, year, Math.max(100L, initialPopulation));
        civilizations.add(civ);
        Region region = regionMap.get(regionId);
        if (region != null) {
            region.setOwnerCivId((int) civ.getId());
            civ.addRegion(region.getId());
            exploreAround(civ);
        }
        return civ;
    }

    public RegionMap getRegionMap() { return regionMap; }
    public void tick() { year++; }
    public int getYear() { return year; }
    public void setYear(int year) { this.year = year; }
    public Planet getPlanet() { return planet; }
    public List<Civilization> getCivilizations() { return Collections.unmodifiableList(civilizations); }
    public void resetCivilizationIdCounter() { nextCivilizationId = 1; }
    public long peekNextCivilizationId() { return nextCivilizationId; }
    public void resetRegionMap() { regionMap.resetToDefault(); }

    /** 统一灭国处理：人口归零、释放全部领土为无主地（避免死国僵尸地）并解除双向同盟。 */
    public List<Integer> extinguishCivilization(Civilization civ) {
        if (civ == null) return List.of();
        civ.setPopulation(0L);
        List<Integer> released = new ArrayList<>(civ.getTerritory());
        for (Integer rid : released) {
            Region r = regionMap.get(rid);
            if (r != null && r.getOwnerCivId() == (int) civ.getId()) {
                r.setOwnerCivId(Region.UNOWNED);
            }
            civ.removeRegion(rid);
        }
        for (Civilization other : civilizations) {
            if (other.getId() != civ.getId()) {
                other.breakAlliance(civ.getId());
                civ.breakAlliance(other.getId());
            }
        }
        return released;
    }

    public void syncCivIdCounter() {
        long max = 0;
        for (Civilization c : civilizations) {
            if (c != null && c.getId() > max) max = c.getId();
        }
        nextCivilizationId = max + 1;
    }

    public List<Civilization> aliveCivilizations() {
        List<Civilization> alive = new ArrayList<>();
        for (Civilization c : civilizations) if (c.getPopulation() > 0) alive.add(c);
        return alive;
    }

    public int aliveCivilizationCount() {
        int count = 0;
        for (Civilization c : civilizations) if (c.getPopulation() > 0) count++;
        return count;
    }

    public int extinctCivilizationCount() { return civilizations.size() - aliveCivilizationCount(); }

    public long totalPopulation() {
        long total = 0;
        for (Civilization c : civilizations) total += c.getPopulation();
        return total;
    }

    public int totalTech() {
        int total = 0;
        for (Civilization c : civilizations) total += c.getTechLevel();
        return total;
    }

    public double averageTechLevel() {
        long sum = 0;
        int alive = 0;
        for (Civilization c : civilizations) {
            if (c.getPopulation() > 0) { sum += c.getTechLevel(); alive++; }
        }
        return alive == 0 ? 0 : (double) sum / alive;
    }

    public Civilization findCivilization(long id) {
        for (Civilization c : civilizations) if (c.getId() == id) return c;
        return null;
    }

    /** 目标区域是否与指定文明现有领土接壤。 */
    public boolean borders(Civilization civ, Region target) {
        if (civ == null || target == null) return false;
        for (Integer ownedId : civ.getTerritory()) {
            if (target.getNeighbors().contains(ownedId)) return true;
        }
        return false;
    }

    /** 返回守方领土中与攻方接壤的一块边境区域（优先防御最高者，否则 null）。 */
    public Region borderRegionBetween(Civilization attacker, Civilization defender) {
        if (attacker == null || defender == null) return null;
        Region best = null;
        for (Integer regionId : defender.getTerritory()) {
            Region r = regionMap.get(regionId);
            if (r != null && borders(attacker, r)
                    && (best == null || r.getDefenseBonus() > best.getDefenseBonus())) {
                best = r;
            }
        }
        return best;
    }

    public void clearCivilizations() {
        civilizations.clear();
        for (Region r : regionMap.all()) r.setOwnerCivId(Region.UNOWNED);
        clearExploration();
    }

    public void restoreCivilization(Civilization civ) {
        civilizations.add(civ);
        if (civ.getId() >= nextCivilizationId) nextCivilizationId = civ.getId() + 1;
        for (Integer regionId : civ.getTerritory()) {
            Region r = regionMap.get(regionId);
            if (r != null) r.setOwnerCivId((int) civ.getId());
        }
    }

    // ==================== 探索（黑雾） ====================

    public void exploreAround(Civilization civ) {
        if (civ == null) return;
        boolean legacy = civ.getId() == 1L;
        for (Integer regionId : civ.getTerritory()) {
            Region owned = regionMap.get(regionId);
            if (owned == null) continue;
            civ.markExplored(owned.getId());
            if (legacy) owned.setExplored(true);
            for (Integer nid : owned.getNeighbors()) {
                Region neighbor = regionMap.get(nid);
                if (neighbor != null) {
                    civ.markExplored(neighbor.getId());
                    if (legacy) neighbor.setExplored(true);
                }
            }
        }
    }

    public Set<Integer> visibleRegionsFor(Civilization viewer) {
        if (viewer == null) return Collections.emptySet();
        Set<Integer> visible = new LinkedHashSet<>(viewer.getExploredRegions());
        for (Civilization other : civilizations) {
            if (other.getId() != viewer.getId() && other.getPopulation() > 0
                    && viewer.isAlliedWith(other.getId()) && other.isAlliedWith(viewer.getId())) {
                visible.addAll(other.getExploredRegions());
            }
        }
        return visible;
    }

    public void clearExploration() {
        for (Region r : regionMap.all()) r.setExplored(false);
        for (Civilization c : civilizations) c.replaceExploredRegions(Collections.emptyList());
    }

    public List<Integer> exploredRegionIds() {
        List<Integer> ids = new ArrayList<>();
        for (Region r : regionMap.all()) if (r.isExplored()) ids.add(r.getId());
        return ids;
    }

    public void restoreCivExploration(Map<Integer, Set<Integer>> civExplored) {
        if (civExplored == null) return;
        civExplored.forEach((id, set) -> {
            if (id != null && set != null) {
                Civilization civ = findCivilization(id);
                if (civ != null) civ.replaceExploredRegions(set);
            }
        });
    }

    public void restoreExploration(List<Integer> exploredIds, long playerCivId) {
        clearExploration();
        if (exploredIds == null) {
            for (Civilization civ : civilizations) exploreAround(civ);
            return;
        }
        Civilization legacyPlayer = findCivilization(playerCivId);
        for (Integer rid : exploredIds) {
            Region r = rid == null ? null : regionMap.get(rid);
            if (r != null) {
                r.setExplored(true);
                if (legacyPlayer != null) legacyPlayer.markExplored(r.getId());
            }
        }
    }
}
