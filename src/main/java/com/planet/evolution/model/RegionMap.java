package com.planet.evolution.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * 世界区域地图：固定的简化地理区划与邻接关系。
 * id 从 1 开始，0 保留给"无主"。
 */
public final class RegionMap {

    /** 关键区域的战略资源分布（约 15 处）。 */
    private static final Map<Integer, String> STRATEGIC_RESOURCES = Map.ofEntries(
            Map.entry(1, "铁矿"),     // 东亚
            Map.entry(2, "橡胶"),     // 东南亚
            Map.entry(3, "香料"),     // 南亚
            Map.entry(4, "良马"),     // 中亚
            Map.entry(5, "石油"),     // 西亚
            Map.entry(6, "天然气"),   // 北亚
            Map.entry(7, "煤炭"),     // 西欧
            Map.entry(9, "黑土"),     // 东欧
            Map.entry(10, "铁矿"),    // 中欧
            Map.entry(12, "石油"),    // 北非
            Map.entry(15, "香料"),    // 东非
            Map.entry(16, "金矿"),    // 南非
            Map.entry(17, "煤炭"),    // 北美东部
            Map.entry(22, "铜矿"),    // 南美西部
            Map.entry(25, "铀矿")     // 澳大利亚
    );

    private final List<Region> regions = new ArrayList<>();
    private final Map<Integer, Region> byId = new LinkedHashMap<>();

    public RegionMap() {
        resetToDefault();
    }

    /** 清空动态区域与运河/绿化改写，恢复静态 30 区域与默认地形、肥力及严格双向邻接。 */
    public void resetToDefault() {
        regions.clear();
        byId.clear();
        // 亚洲
        add(1, "东亚", "forest", 2, 6, 7, 8);
        add(2, "东南亚", "jungle", 1, 3, 4, 19);
        add(3, "南亚", "jungle", 2, 4, 6, 19);
        add(4, "中亚", "mountain", 2, 3, 5, 6);
        add(5, "西亚", "desert", 4, 6, 11, 13, 17);
        add(6, "北亚", "tundra", 1, 3, 4, 5, 7);
        // 欧洲
        add(7, "西欧", "plains", 1, 6, 8, 10, 11, 17);
        add(8, "南欧", "mountain", 1, 7, 10, 13);
        add(9, "东欧", "plains", 6, 7, 10, 12);
        add(10, "中欧", "forest", 7, 8, 9, 11, 12);
        add(11, "北欧", "tundra", 5, 7, 10, 12);
        // 非洲
        add(12, "北非", "desert", 9, 10, 11, 13, 14);
        add(13, "西非", "jungle", 5, 8, 12, 14, 15);
        add(14, "中非", "jungle", 12, 13, 15, 16);
        add(15, "东非", "plains", 13, 14, 16, 17);
        add(16, "南非", "plains", 14, 15);
        // 美洲
        add(17, "北美东部", "forest", 5, 7, 12, 18, 20);
        add(18, "北美西部", "mountain", 17, 19, 20);
        add(19, "中美", "jungle", 2, 3, 18, 21);
        add(20, "加勒比", "jungle", 17, 18, 21);
        add(21, "南美北部", "jungle", 19, 20, 22, 23);
        add(22, "南美西部", "mountain", 21, 23, 24);
        add(23, "南美东部", "forest", 21, 22, 24);
        add(24, "南美南部", "plains", 22, 23);
        // 大洋洲与极地
        add(25, "澳大利亚", "desert", 2, 26, 30);
        add(26, "新西兰", "forest", 25, 30);
        add(27, "太平洋岛屿", "jungle", 2, 25, 30);
        add(28, "南极洲", "tundra", 24, 30);
        add(29, "北极", "tundra", 6, 11, 17);
        add(30, "大西洋岛屿", "plains", 25, 26, 27, 28);
        enforceSymmetricNeighbors();
    }

    /** 保证静态邻接表严格双向对称：去除自环与非法 id，若 A → B 存在则补齐 B → A，并保留地形数值属性。 */
    private void enforceSymmetricNeighbors() {
        Map<Integer, Set<Integer>> adjacency = new LinkedHashMap<>();
        for (Region region : regions) {
            adjacency.put(region.getId(), new LinkedHashSet<>());
        }
        for (Region region : regions) {
            int from = region.getId();
            for (Integer rawTo : region.getNeighbors()) {
                if (rawTo == null || rawTo == from || !byId.containsKey(rawTo)) {
                    continue;
                }
                adjacency.get(from).add(rawTo);
                adjacency.get(rawTo).add(from);
            }
        }
        List<Region> normalized = new ArrayList<>(regions.size());
        Map<Integer, Region> normalizedById = new LinkedHashMap<>(byId.size());
        for (Region region : regions) {
            Region copy = new Region(region.getId(), region.getName(),
                    new ArrayList<>(adjacency.get(region.getId())), region.getTerrain(),
                    region.getElevation(), region.getFertility(), region.getStrategicResource());
            normalized.add(copy);
            normalizedById.put(copy.getId(), copy);
        }
        regions.clear();
        regions.addAll(normalized);
        byId.clear();
        byId.putAll(normalizedById);
    }

    private void add(int id, String name, String terrain, Integer... neighbors) {
        TerrainType type = TerrainType.fromCode(terrain);
        Region region = new Region(id, name, List.of(neighbors), type.getId(),
                Region.defaultElevation(id, type),
                Region.defaultFertility(id, type),
                STRATEGIC_RESOURCES.get(id));
        regions.add(region);
        byId.put(id, region);
    }

    /**
     * 动态新增一个区域（玩家自由行动用，例如「飞出地球」开辟新地盘）。
     * id 取当前最大 id + 1；直接把归属设为给定文明；neighbors 里不存在的区域 id 会被过滤掉。
     *
     * @param name        区域名
     * @param ownerCivId  归属文明 id（0 表示无主）
     * @param neighbors   邻接区域 id 列表，可为 null / 空
     * @return 新建的区域
     */
    public Region addDynamicRegion(String name, int ownerCivId, List<Integer> neighbors) {
        int nextId = 1;
        for (Region region : regions) {
            if (region.getId() >= nextId) {
                nextId = region.getId() + 1;
            }
        }
        List<Integer> valid = new ArrayList<>();
        if (neighbors != null) {
            for (Integer id : neighbors) {
                if (id != null && byId.containsKey(id)) {
                    valid.add(id);
                }
            }
        }
        Region region = new Region(nextId, name, valid);
        region.setOwnerCivId(ownerCivId);
        regions.add(region);
        byId.put(nextId, region);
        for (Integer nid : valid) {
            addBidirectionalNeighbor(nextId, nid);
        }
        return region;
    }

    /** 存档恢复动态区域（id > 30），自动维持双向邻接。 */
    public Region restoreDynamicRegion(int id, String name, int ownerCivId, List<Integer> neighbors,
            String terrain, int elevation, int fertility, String strategicResource) {
        if (id <= 0 || byId.containsKey(id)) return byId.get(id);
        List<Integer> valid = new ArrayList<>();
        if (neighbors != null) {
            for (Integer nid : neighbors) {
                if (nid != null && nid != id && byId.containsKey(nid) && !valid.contains(nid)) valid.add(nid);
            }
        }
        Region region = new Region(id, name == null || name.isBlank() ? ("新城-" + id) : name, valid,
                terrain == null ? "plains" : terrain, elevation, fertility, strategicResource);
        region.setOwnerCivId(ownerCivId);
        regions.add(region);
        byId.put(id, region);
        for (Integer nid : valid) {
            addBidirectionalNeighbor(id, nid);
        }
        return region;
    }

    /** 全部区域（只读）。 */
    public List<Region> all() {
        return Collections.unmodifiableList(regions);
    }

    /** 按 id 取区域，不存在返回 null。 */
    public Region get(int id) {
        return byId.get(id);
    }

    public int size() {
        return regions.size();
    }

    /** 永久在两个有效区域间建立双向邻接（如运河贯通）。 */
    public boolean addBidirectionalNeighbor(int regionA, int regionB) {
        if (regionA == regionB) {
            return false;
        }
        Region a = byId.get(regionA);
        Region b = byId.get(regionB);
        if (a == null || b == null) {
            return false;
        }
        boolean addedA = a.addNeighbor(regionB);
        boolean addedB = b.addNeighbor(regionA);
        return addedA || addedB;
    }

    /** 随机挑一个无主区域（优先避开 28 号南极洲，除非其余无主地已全部分配）；没有无主区域时返回 null。 */
    public Region randomUnowned(Random random) {
        List<Region> free = new ArrayList<>();
        List<Region> fallback = new ArrayList<>();
        for (Region region : regions) {
            if (region.isUnowned()) {
                if (region.getId() == 28) fallback.add(region);
                else free.add(region);
            }
        }
        if (!free.isEmpty()) return free.get(random.nextInt(free.size()));
        return fallback.isEmpty() ? null : fallback.get(random.nextInt(fallback.size()));
    }
}
