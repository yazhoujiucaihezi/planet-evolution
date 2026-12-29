package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.ai.AiNarrator;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.EvolutionEngine;
import com.planet.evolution.simulation.GameEvent;

/** Wave 1 造物工坊：AI 奇观地标(#4)、自由创教/意识形态/法律(#5)、时代审定自定义兵种(#6)。 */
@Service
public class CreationForgeService implements GameplayTickHook {

    private static final int RARITY_CREATION = 65;
    private static final int WONDER_PROD_COST = 15;
    private static final Pattern ANACHRONISM_PATTERN = Pattern.compile("核|导弹|激光|轨道|机甲|星际|量子|反物质");

    public record Wonder(String id, int regionId, String regionName, long ownerCivId, String name,
            int defenseBonus, int foodBonus, int prodBonus, int scienceBonus, int cultureBonus,
            String summary, int builtYear) {}
    public record Doctrine(String id, long ownerCivId, String ownerName, String kind, String name, String tenet,
            int foodMod, int prodMod, int scienceMod, int cultureMod, int militaryMod,
            int unrestPerYear, int diplomacyPenalty, String summary, Map<Long, Integer> followers) {}
    public record CustomUnit(String id, long ownerCivId, String name, String concept, int attackBonus,
            int defenseBonus, String terrainSpecialty, boolean ignoreMoveAttrition, String summary, int builtYear) {}

    public record ForgeWonderResult(boolean ok, Wonder wonder, String message) {}
    public record ForgeDoctrineResult(boolean ok, Doctrine doctrine, String message) {}
    public record ForgeUnitResult(boolean ok, CustomUnit unit, String message) {}
    public record CreationsState(boolean ok, List<Wonder> wonders, List<Doctrine> doctrines,
            List<CustomUnit> units, Map<Integer, Integer> sabotagedRegions) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final EvolutionEngine engine;
    private final PlayerService playerService;
    private final AiNarrator aiNarrator;
    private final DiplomacyIntrigueService intrigueService;
    private final ObjectMapper mapper = new ObjectMapper();

    private final List<Wonder> wonders = new ArrayList<>();
    private final List<Doctrine> doctrines = new ArrayList<>();
    private final List<CustomUnit> units = new ArrayList<>();

    @Autowired
    public CreationForgeService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            EvolutionEngine engine, @Autowired(required = false) PlayerService playerService,
            @Autowired(required = false) AiNarrator aiNarrator,
            @Autowired(required = false) DiplomacyIntrigueService intrigueService) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.engine = engine;
        this.playerService = playerService;
        this.aiNarrator = aiNarrator;
        this.intrigueService = intrigueService;
    }

    @Override
    public void onTick(int year) {
        // 奇观年度产出
        for (Wonder w : wonders) {
            Civilization owner = world.findCivilization(w.ownerCivId());
            if (owner == null || owner.getPopulation() <= 0) continue;
            if (w.foodBonus() > 0) owner.accumulatePoints(Civilization.POINT_FOOD, w.foodBonus() * 0.5);
            if (w.prodBonus() > 0) owner.accumulatePoints(Civilization.POINT_PRODUCTION, w.prodBonus() * 0.5);
            if (w.scienceBonus() > 0) owner.accumulatePoints(Civilization.POINT_SCIENCE, w.scienceBonus() * 0.5);
            if (w.cultureBonus() > 0) owner.accumulatePoints(Civilization.POINT_CULTURE, w.cultureBonus() * 0.5);
        }
        // 创教/意识形态每 5 年沿接壤向邻国传播影响力
        if (year > 0 && year % 5 == 0) {
            for (Doctrine d : doctrines) {
                Civilization founder = world.findCivilization(d.ownerCivId());
                if (founder != null && founder.getPopulation() > 0) {
                    if (d.unrestPerYear() > 0) founder.addUnrest(d.unrestPerYear());
                    if (d.foodMod() > 0) founder.accumulatePoints(Civilization.POINT_FOOD, d.foodMod());
                    if (d.prodMod() > 0) founder.accumulatePoints(Civilization.POINT_PRODUCTION, d.prodMod());
                    if (d.scienceMod() > 0) founder.accumulatePoints(Civilization.POINT_SCIENCE, d.scienceMod());
                    if (d.cultureMod() > 0) founder.accumulatePoints(Civilization.POINT_CULTURE, d.cultureMod());
                    if (d.militaryMod() > 0) founder.accumulatePoints(Civilization.POINT_MILITARY, d.militaryMod());
                }
                for (Civilization other : world.aliveCivilizations()) {
                    if (other.getId() == d.ownerCivId() || founder == null) continue;
                    boolean borders = world.borderRegionBetween(founder, other) != null || world.borderRegionBetween(other, founder) != null;
                    if (!borders) continue;
                    int next = Math.min(100, d.followers().getOrDefault(other.getId(), 0) + 12);
                    d.followers().put(other.getId(), next);
                    if (next >= 60) {
                        other.adjustRelation(d.ownerCivId(), 2);
                    } else if (d.diplomacyPenalty() < 0) {
                        other.adjustRelation(d.ownerCivId(), Math.max(-2, d.diplomacyPenalty()));
                    }
                }
            }
        }
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            wonders.clear();
            doctrines.clear();
            units.clear();
        });
    }

    public record CreationsSnapshot(List<Wonder> wonders, List<Doctrine> doctrines, List<CustomUnit> units) {}

    @Override
    public String stateKey() { return "creations"; }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> {
            List<Doctrine> docCopies = new ArrayList<>();
            for (Doctrine d : doctrines) {
                docCopies.add(new Doctrine(d.id(), d.ownerCivId(), d.ownerName(), d.kind(), d.name(), d.tenet(),
                        d.foodMod(), d.prodMod(), d.scienceMod(), d.cultureMod(), d.militaryMod(),
                        d.unrestPerYear(), d.diplomacyPenalty(), d.summary(), new LinkedHashMap<>(d.followers())));
            }
            return new CreationsSnapshot(new ArrayList<>(wonders), docCopies, new ArrayList<>(units));
        });
    }

    @Override
    public void importState(JsonNode node, ObjectMapper om) {
        CreationsSnapshot snap;
        try { snap = om.treeToValue(node, CreationsSnapshot.class); }
        catch (Exception e) { throw new IllegalStateException("恢复造物工坊存档失败", e); }
        if (snap == null) return;
        stateLock.withWriteLock(() -> {
            if (snap.wonders() != null) wonders.addAll(snap.wonders());
            if (snap.doctrines() != null) {
                for (Doctrine d : snap.doctrines()) {
                    if (d == null) continue;
                    Map<Long, Integer> followers = new LinkedHashMap<>();
                    if (d.followers() != null) followers.putAll(d.followers());
                    doctrines.add(new Doctrine(d.id(), d.ownerCivId(), d.ownerName(), d.kind(), d.name(), d.tenet(),
                            d.foodMod(), d.prodMod(), d.scienceMod(), d.cultureMod(), d.militaryMod(),
                            d.unrestPerYear(), d.diplomacyPenalty(), d.summary(), followers));
                }
            }
            if (snap.units() != null) units.addAll(snap.units());
        });
    }

    // ==================== 战斗联动 Hooks ====================

    public int wonderDefenseBonus(int regionId) {
        return stateLock.withReadLock(() -> {
            int bonus = 0;
            for (Wonder w : wonders) if (w.regionId() == regionId) bonus += w.defenseBonus();
            return Math.min(60, bonus);
        });
    }

    public double customAttackMultiplier(long civId, Region target) {
        return stateLock.withReadLock(() -> {
            int best = 0;
            for (CustomUnit u : units) {
                if (u.ownerCivId() != civId) continue;
                int val = u.attackBonus();
                if (target != null && u.terrainSpecialty() != null && u.terrainSpecialty().equalsIgnoreCase(target.getTerrain())) {
                    val += 10;
                }
                best = Math.max(best, val);
            }
            return 1.0 + best / 100.0;
        });
    }

    public int customDefenseBonus(long civId, Region target) {
        return stateLock.withReadLock(() -> {
            int best = 0;
            for (CustomUnit u : units) {
                if (u.ownerCivId() != civId) continue;
                int val = u.defenseBonus();
                if (target != null && u.terrainSpecialty() != null && u.terrainSpecialty().equalsIgnoreCase(target.getTerrain())) {
                    val += 10;
                }
                best = Math.max(best, val);
            }
            return Math.min(45, best);
        });
    }

    public int transferWondersInRegion(int regionId, long newOwnerCivId) {
        return stateLock.withWriteLock(() -> {
            int moved = 0;
            for (int i = 0; i < wonders.size(); i++) {
                Wonder w = wonders.get(i);
                if (w.regionId() == regionId && w.ownerCivId() != newOwnerCivId) {
                    wonders.set(i, new Wonder(w.id(), w.regionId(), w.regionName(), newOwnerCivId, w.name(),
                            w.defenseBonus(), w.foodBonus(), w.prodBonus(), w.scienceBonus(), w.cultureBonus(),
                            w.summary(), w.builtYear()));
                    moved++;
                }
            }
            return moved;
        });
    }

    public boolean ignoresMoveAttrition(long civId, Region target) {
        return stateLock.withReadLock(() -> units.stream().anyMatch(u ->
                u.ownerCivId() == civId && u.ignoreMoveAttrition()
                        && (u.terrainSpecialty() == null || u.terrainSpecialty().isBlank()
                        || (target != null && u.terrainSpecialty().equalsIgnoreCase(target.getTerrain())))));
    }

    // ==================== #4 AI 奇观地标 ====================

    public ForgeWonderResult forgeWonder(String sessionId, Integer regionId, String rawName, String rawDesc) {
        if (rawName == null || rawName.isBlank()) return new ForgeWonderResult(false, null, "奇观名称不能为空");
        String name = rawName.trim();
        String desc = rawDesc == null ? "" : rawDesc.trim();
        long pid = resolvePlayerCivId(sessionId);

        Object[] check = stateLock.withReadLock(() -> {
            Civilization p = world.findCivilization(pid);
            if (p == null || p.getPopulation() <= 0) return new Object[] {"ERR", "找不到你的存活文明"};
            Region r = (regionId != null && regionId > 0) ? world.getRegionMap().get(regionId)
                    : (p.getTerritory().isEmpty() ? null : world.getRegionMap().get(p.getTerritory().get(0)));
            if (r == null || r.getOwnerCivId() != (int) pid) return new Object[] {"ERR", "奇观只能建在己方领土上"};
            if (p.getPoints(Civilization.POINT_PRODUCTION) < WONDER_PROD_COST && p.totalPoints() < 20) {
                return new Object[] {"ERR", "资源不足：建造奇观需要工业点 ≥ " + WONDER_PROD_COST + " 或总点数 ≥ 20"};
            }
            return new Object[] {"OK", r.getId(), r.getName(), r.getTerrainLabel(), p.currentEra(), world.getYear()};
        });
        if ("ERR".equals(check[0])) return new ForgeWonderResult(false, null, (String) check[1]);

        int rid = (int) check[1];
        String rName = (String) check[2], rTerrain = (String) check[3], era = (String) check[4];
        int year = (int) check[5];

        int def = 15, food = 1, prod = 1, sci = 1, cul = 2;
        String summary = name + "矗立于" + rName + "，泽被四方。";
        String combined = name + " " + desc;
        if (combined.contains("城") || combined.contains("墙") || combined.contains("堡") || combined.contains("要塞")) { def = 35; prod = 1; }
        if (combined.contains("田") || combined.contains("渠") || combined.contains("园") || combined.contains("粮")) { food = 3; }
        if (combined.contains("塔") || combined.contains("库") || combined.contains("院") || combined.contains("书")) { sci = 3; cul = 3; }

        if (aiNarrator != null) {
            String ai = aiNarrator.narrate("""
                    你是奇观数值设计师。只输出 JSON：
                    {"defenseBonus":0..45,"foodBonus":0..3,"prodBonus":0..3,"scienceBonus":0..3,"cultureBonus":0..4,"summary":"一句话史诗描述"}""",
                    "时代=" + era + " | 区域=" + rName + "(" + rTerrain + ") | 奇观=" + name + " | 描述=" + desc,
                    AiNarrator.ModelTier.FAST, true);
            if (ai != null) {
                try {
                    JsonNode n = mapper.readTree(AiNarrator.extractJson(ai));
                    def = clamp(n.path("defenseBonus").asInt(def), 0, 45);
                    food = clamp(n.path("foodBonus").asInt(food), 0, 3);
                    prod = clamp(n.path("prodBonus").asInt(prod), 0, 3);
                    sci = clamp(n.path("scienceBonus").asInt(sci), 0, 3);
                    cul = clamp(n.path("cultureBonus").asInt(cul), 0, 4);
                    String s = n.path("summary").asText("").trim();
                    if (!s.isEmpty()) summary = s;
                } catch (Exception ignored) {}
            }
        }

        final int fDef = def, fFood = food, fProd = prod, fSci = sci, fCul = cul;
        final String fSum = summary;
        return stateLock.withWriteLock(() -> {
            Civilization p = world.findCivilization(pid);
            if (p == null) return new ForgeWonderResult(false, null, "文明已不存在");
            if (p.getPoints(Civilization.POINT_PRODUCTION) >= WONDER_PROD_COST) {
                p.addPoints(Civilization.POINT_PRODUCTION, -WONDER_PROD_COST);
            } else {
                deductTotalPoints(p, 20);
            }
            p.addPrestige(40);
            Wonder w = new Wonder(UUID.randomUUID().toString().substring(0, 8), rid, rName, pid, name,
                    fDef, fFood, fProd, fSci, fCul, fSum, year);
            wonders.add(w);
            worldMapper.insertEvent(new GameEvent(year, EventType.PLAYER_COMMAND,
                    "【奇观落成】" + p.getName() + " 在" + rName + "建成「" + name + "」：" + fSum, RARITY_CREATION));
            return new ForgeWonderResult(true, w, "奇观「" + name + "」已落成！");
        });
    }

    // ==================== #5 自由创教 / 意识形态 / 法律 ====================

    public ForgeDoctrineResult forgeDoctrine(String sessionId, String rawKind, String rawName, String rawTenet) {
        if (rawName == null || rawName.isBlank()) return new ForgeDoctrineResult(false, null, "名称不能为空");
        String kind = (rawKind == null ? "RELIGION" : rawKind.trim().toUpperCase());
        if (!Set.of("RELIGION", "IDEOLOGY", "LAW").contains(kind)) kind = "RELIGION";
        String name = rawName.trim();
        String tenet = rawTenet == null ? "" : rawTenet.trim();
        long pid = resolvePlayerCivId(sessionId);

        int food = 0, prod = 0, sci = 0, cul = 2, mil = 0, unrest = 1, dipPen = -1;
        String summary = name + "确立了新的精神与法度秩序。";
        String t = name + " " + tenet;
        if (t.contains("商") || t.contains("农") || t.contains("丰")) { food = 2; prod = 2; }
        if (t.contains("科") || t.contains("理") || t.contains("学")) { sci = 3; unrest = 1; }
        if (t.contains("战") || t.contains("武") || t.contains("铁") || t.contains("法")) { mil = 3; dipPen = -2; }

        if (aiNarrator != null) {
            String ai = aiNarrator.narrate("""
                    你是文明制度设计师，设计双刃剑属性。只输出 JSON：
                    {"foodMod":0..3,"prodMod":0..3,"scienceMod":0..3,"cultureMod":0..4,"militaryMod":0..3,"unrestPerYear":0..2,"diplomacyPenalty":-3..0,"summary":"一句话描述"}""",
                    "类型=" + kind + " | 名称=" + name + " | 教义/条文=" + tenet, AiNarrator.ModelTier.FAST, true);
            if (ai != null) {
                try {
                    JsonNode n = mapper.readTree(AiNarrator.extractJson(ai));
                    food = clamp(n.path("foodMod").asInt(food), 0, 3);
                    prod = clamp(n.path("prodMod").asInt(prod), 0, 3);
                    sci = clamp(n.path("scienceMod").asInt(sci), 0, 3);
                    cul = clamp(n.path("cultureMod").asInt(cul), 0, 4);
                    mil = clamp(n.path("militaryMod").asInt(mil), 0, 3);
                    unrest = clamp(n.path("unrestPerYear").asInt(unrest), 0, 2);
                    dipPen = clamp(n.path("diplomacyPenalty").asInt(dipPen), -3, 0);
                    String s = n.path("summary").asText("").trim();
                    if (!s.isEmpty()) summary = s;
                } catch (Exception ignored) {}
            }
        }

        final int fF = food, fP = prod, fS = sci, fC = cul, fM = mil, fU = unrest, fD = dipPen;
        final String fKind = kind, fSum = summary;
        return stateLock.withWriteLock(() -> {
            Civilization p = world.findCivilization(pid);
            if (p == null || p.getPopulation() <= 0) return new ForgeDoctrineResult(false, null, "找不到你的存活文明");
            long sameKindCount = doctrines.stream()
                    .filter(x -> x.ownerCivId() == pid && x.kind().equals(fKind))
                    .count();
            if (sameKindCount >= 2) {
                return new ForgeDoctrineResult(false, null, "同类制度最多颁布 2 项（当前已满）");
            }
            if (p.getPoints(Civilization.POINT_CULTURE) < 15 && p.totalPoints() < 15) {
                return new ForgeDoctrineResult(false, null, "颁布新制度需要至少 15 文化点或总资源点");
            }
            if (p.getPoints(Civilization.POINT_CULTURE) >= 15) p.addPoints(Civilization.POINT_CULTURE, -15);
            else deductTotalPoints(p, 15);
            Map<Long, Integer> followers = new LinkedHashMap<>();
            followers.put(pid, 100);
            Doctrine d = new Doctrine(UUID.randomUUID().toString().substring(0, 8), pid, p.getName(), fKind, name,
                    tenet, fF, fP, fS, fC, fM, fU, fD, fSum, followers);
            doctrines.add(d);
            worldMapper.insertEvent(new GameEvent(world.getYear(), EventType.PLAYER_COMMAND,
                    "【新制度】" + p.getName() + " 颁布「" + name + "」：" + fSum, RARITY_CREATION));
            return new ForgeDoctrineResult(true, d, "「" + name + "」已颁布并开始向邻国传播！（消耗 15 点）");
        });
    }

    // ==================== #6 时代审定自定义兵种 ====================

    public ForgeUnitResult forgeUnit(String sessionId, String rawName, String rawConcept) {
        if (rawName == null || rawName.isBlank()) return new ForgeUnitResult(false, null, "兵种名称不能为空");
        String name = rawName.trim();
        String concept = rawConcept == null ? "" : rawConcept.trim();
        String fullText = name + " " + concept;
        long pid = resolvePlayerCivId(sessionId);

        Object[] check = stateLock.withReadLock(() -> {
            Civilization p = world.findCivilization(pid);
            if (p == null || p.getPopulation() <= 0) return new Object[] {"ERR", "找不到你的存活文明"};
            return new Object[] {"OK", p.getEraIndex(), p.currentEra(), world.getYear()};
        });
        if ("ERR".equals(check[0])) return new ForgeUnitResult(false, null, (String) check[1]);
        int eraIdx = (int) check[1];
        String eraLabel = (String) check[2];
        int year = (int) check[3];

        // 严格时代闸门：蒸汽时代(8)之前禁止超时代概念
        if (eraIdx < 8 && ANACHRONISM_PATTERN.matcher(fullText).find()) {
            return new ForgeUnitResult(false, null,
                    "大科学家扶额：「陛下，咱们现在才" + eraLabel + "，连蒸汽机都没普及，哪来「" + name + "」？先去攀科技吧！」");
        }

        int atk = 18, def = 12;
        String specialty = fullText.contains("山") ? "mountain"
                : fullText.contains("林") ? "forest"
                : fullText.contains("沙") ? "desert"
                : fullText.contains("原") ? "plains" : "mountain";
        boolean ignoreAttr = fullText.contains("山") || fullText.contains("轻骑") || fullText.contains("飞") || fullText.contains("游击");
        String summary = "适应" + specialty + "地形的精锐「" + name + "」成军！";

        if (aiNarrator != null) {
            String ai = aiNarrator.narrate("""
                    你是兵种平衡设计师。只输出 JSON：
                    {"attackBonus":5..35,"defenseBonus":5..30,"terrainSpecialty":"plains|forest|jungle|mountain|desert|tundra","ignoreMoveAttrition":true/false,"summary":"一句话描述"}""",
                    "时代=" + eraLabel + " | 兵种=" + name + " | 设想=" + concept, AiNarrator.ModelTier.FAST, true);
            if (ai != null) {
                try {
                    JsonNode n = mapper.readTree(AiNarrator.extractJson(ai));
                    atk = clamp(n.path("attackBonus").asInt(atk), 5, 35);
                    def = clamp(n.path("defenseBonus").asInt(def), 5, 30);
                    String sp = n.path("terrainSpecialty").asText("").trim().toLowerCase();
                    if (Set.of("plains", "forest", "jungle", "mountain", "desert", "tundra").contains(sp)) specialty = sp;
                    ignoreAttr = n.path("ignoreMoveAttrition").asBoolean(ignoreAttr);
                    String s = n.path("summary").asText("").trim();
                    if (!s.isEmpty()) summary = s;
                } catch (Exception ignored) {}
            }
        }

        final int fAtk = atk, fDef = def;
        final String fSp = specialty, fSum = summary;
        final boolean fIgn = ignoreAttr;
        return stateLock.withWriteLock(() -> {
            Civilization p = world.findCivilization(pid);
            if (p == null) return new ForgeUnitResult(false, null, "文明已不存在");
            long ownUnitCount = units.stream().filter(x -> x.ownerCivId() == pid).count();
            if (ownUnitCount >= 4) {
                return new ForgeUnitResult(false, null, "每个文明最多组建 4 个自定义兵种（当前已满）");
            }
            if (p.getPoints(Civilization.POINT_MILITARY) < 15 && p.totalPoints() < 15) {
                return new ForgeUnitResult(false, null, "组建新军需要至少 15 军事点或总资源点");
            }
            if (p.getPoints(Civilization.POINT_MILITARY) >= 15) p.addPoints(Civilization.POINT_MILITARY, -15);
            else deductTotalPoints(p, 15);
            CustomUnit u = new CustomUnit(UUID.randomUUID().toString().substring(0, 8), pid, name, concept,
                    fAtk, fDef, fSp, fIgn, fSum, year);
            units.add(u);
            worldMapper.insertEvent(new GameEvent(year, EventType.PLAYER_COMMAND,
                    "【新军成军】" + p.getName() + " 组建自定义兵种「" + name + "」：" + fSum, RARITY_CREATION));
            return new ForgeUnitResult(true, u, "兵种「" + name + "」已通过时代审定并列装全军！（消耗 15 点）");
        });
    }

    public CreationsState getCreations(String sessionId) {
        return stateLock.withReadLock(() -> new CreationsState(true,
                new ArrayList<>(wonders), new ArrayList<>(doctrines), new ArrayList<>(units),
                intrigueService == null ? Map.of() : intrigueService.getSabotagedRegions()));
    }

    private long resolvePlayerCivId(String sessionId) {
        return playerService != null ? Math.max(0, playerService.resolveCivId(sessionId)) : 1L;
    }

    private static void deductTotalPoints(Civilization p, int target) {
        int remaining = target;
        for (String t : Civilization.POINT_TYPES) {
            if (remaining <= 0) break;
            int have = p.getPoints(t);
            int take = Math.min(have, remaining);
            if (take > 0) { p.addPoints(t, -take); remaining -= take; }
        }
    }

    private static int clamp(int v, int min, int max) { return Math.max(min, Math.min(max, v)); }
}
