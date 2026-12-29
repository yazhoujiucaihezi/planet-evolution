package com.planet.evolution.gameplay;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.EvolutionEngine;
import com.planet.evolution.simulation.GameEvent;

/** Wave 3 终局系统：天道/造物主神迹(#14)、三大史诗终局天灾(#15)、四维文明六胜利(#16)。 */
@Service
public class GodCrisisVictoryService implements GameplayTickHook {

    private static final int RARITY_MIRACLE = 75;
    private static final int RARITY_CRISIS = 90;
    private static final int RARITY_VICTORY = 100;
    private static final int SCIENCE_VICTORY_TECH = 10000;
    private static final int SCIENCE_VICTORY_ERA_INDEX = 12;
    private static final int CULTURE_VICTORY_TARGET = 900;
    private static final int DIPLOMACY_VICTORY_TARGET = 100;

    public record GodState(boolean ok, boolean enabled, int miracleCount, String lastMiracle) {}
    public record MiracleResult(boolean ok, String miracleType, int miracleCount, String message) {}

    public record CrisisState(boolean ok, boolean active, boolean everTriggered, String crisisType,
            String title, String description, int threat, int repelProgress, int remainingYears,
            boolean betrayedHumanity) {}
    public record CrisisActionResult(boolean ok, CrisisState crisis, String message) {}

    public record VictoryTrack(String type, String label, int progress, String detail) {}
    public record VictoryState(boolean ok, long playerCivId, boolean won, Long winnerCivId,
            String winnerName, String victoryType, String victoryTitle, boolean colonyShipLaunched,
            List<VictoryTrack> tracks) {}
    public record ColonyShipResult(boolean ok, VictoryState victory, String message) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final EvolutionEngine engine;
    private final PlayerService playerService;
    private final CreationForgeService creationForge;

    // #14 天道模式
    private boolean godEnabled = false;
    private int miracleCount = 0;
    private String lastMiracle = "";

    // #15 终局天灾
    private boolean crisisEverTriggered = false;
    private boolean crisisActive = false;
    private String crisisType = "";
    private String crisisTitle = "";
    private String crisisDesc = "";
    private int threat = 0;
    private int repelProgress = 0;
    private int crisisRemainingYears = 0;
    private boolean betrayedHumanity = false;

    // #16 四维胜利
    private final Map<Long, Integer> diplomacyPoints = new ConcurrentHashMap<>();
    private boolean colonyShipLaunched = false;
    private Long winnerCivId = null;
    private String winnerName = "";
    private String victoryType = "";
    private String victoryTitle = "";

    @Autowired
    public GodCrisisVictoryService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            EvolutionEngine engine, @Autowired(required = false) PlayerService playerService,
            @Autowired(required = false) CreationForgeService creationForge) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.engine = engine;
        this.playerService = playerService;
        this.creationForge = creationForge;
    }

    @Override
    public void onTick(int year) {
        // #15 自动触发一次终局天灾（任一存活文明达蒸汽时代 eraIndex >= 8）
        if (!crisisEverTriggered) {
            boolean highEra = world.aliveCivilizations().stream().anyMatch(c -> c.getEraIndex() >= 8);
            if (highEra) {
                startCrisisInternal("ALIEN_INVASION", year);
            }
        }
        // 活跃危机年度演化
        if (crisisActive) {
            if ("ICE_AGE".equals(crisisType)) {
                for (Civilization c : world.aliveCivilizations()) {
                    c.addPoints(Civilization.POINT_FOOD, -1);
                }
                if (crisisRemainingYears > 0) crisisRemainingYears--;
                threat = Math.max(0, Math.min(100, (crisisRemainingYears * 100) / 20));
                if (crisisRemainingYears == 0) {
                    resolveCrisis("小冰河期寒潮终于退去，星球重迎暖春！", year);
                }
            } else if ("ALIEN_INVASION".equals(crisisType)) {
                threat = Math.min(100, threat + 2);
                repelProgress = Math.min(100, repelProgress + 1);
                if (repelProgress >= 100) {
                    resolveCrisis("地球联合舰队击溃外星母舰，人类文明得以存续！", year);
                }
            } else if ("AI_REBELLION".equals(crisisType)) {
                threat = Math.max(10, Math.min(100, threat + 1));
            }
        }
        world.getPlanet().setIceAgeCrisisActive(crisisActive && "ICE_AGE".equals(crisisType));
        // #16 胜利进度自动检查
        checkVictoryLocked(year);
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            godEnabled = false;
            miracleCount = 0;
            lastMiracle = "";
            crisisEverTriggered = false;
            crisisActive = false;
            crisisType = "";
            crisisTitle = "";
            crisisDesc = "";
            threat = 0;
            repelProgress = 0;
            crisisRemainingYears = 0;
            betrayedHumanity = false;
            diplomacyPoints.clear();
            colonyShipLaunched = false;
            winnerCivId = null;
            winnerName = "";
            victoryType = "";
            victoryTitle = "";
            world.getPlanet().setIceAgeCrisisActive(false);
        });
    }

    // ==================== 存档持久化 ====================

    public record GodCrisisVictorySnapshot(boolean godEnabled, int miracleCount, String lastMiracle,
            boolean crisisEverTriggered, boolean crisisActive, String crisisType, String crisisTitle,
            String crisisDesc, int threat, int repelProgress, int crisisRemainingYears,
            boolean betrayedHumanity, Map<Long, Integer> diplomacyPoints, boolean colonyShipLaunched,
            Long winnerCivId, String winnerName, String victoryType, String victoryTitle) {}

    @Override
    public String stateKey() { return "god_crisis_victory"; }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> new GodCrisisVictorySnapshot(
                godEnabled, miracleCount, lastMiracle, crisisEverTriggered, crisisActive, crisisType,
                crisisTitle, crisisDesc, threat, repelProgress, crisisRemainingYears, betrayedHumanity,
                new java.util.LinkedHashMap<>(diplomacyPoints), colonyShipLaunched,
                winnerCivId, winnerName, victoryType, victoryTitle));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper om) {
        GodCrisisVictorySnapshot snap;
        try { snap = om.treeToValue(node, GodCrisisVictorySnapshot.class); }
        catch (Exception e) { throw new IllegalStateException("恢复天道危机胜利存档失败", e); }
        if (snap == null) return;
        stateLock.withWriteLock(() -> {
            godEnabled = snap.godEnabled();
            miracleCount = Math.max(0, snap.miracleCount());
            lastMiracle = snap.lastMiracle() == null ? "" : snap.lastMiracle();
            crisisEverTriggered = snap.crisisEverTriggered();
            crisisActive = snap.crisisActive();
            crisisType = snap.crisisType() == null ? "" : snap.crisisType();
            crisisTitle = snap.crisisTitle() == null ? "" : snap.crisisTitle();
            crisisDesc = snap.crisisDesc() == null ? "" : snap.crisisDesc();
            threat = clamp(snap.threat(), 0, 100);
            repelProgress = clamp(snap.repelProgress(), 0, 100);
            crisisRemainingYears = Math.max(0, snap.crisisRemainingYears());
            betrayedHumanity = snap.betrayedHumanity();
            if (snap.diplomacyPoints() != null) diplomacyPoints.putAll(snap.diplomacyPoints());
            colonyShipLaunched = snap.colonyShipLaunched();
            winnerCivId = snap.winnerCivId();
            winnerName = snap.winnerName() == null ? "" : snap.winnerName();
            victoryType = snap.victoryType() == null ? "" : snap.victoryType();
            victoryTitle = snap.victoryTitle() == null ? "" : snap.victoryTitle();
        });
    }

    // ==================== #14 天道/造物主模式 ====================

    public GodState getGodState(String sessionId) {
        return stateLock.withReadLock(() -> new GodState(true, godEnabled, miracleCount, lastMiracle));
    }

    public GodState toggleGodMode(String sessionId, Boolean enabled) {
        return stateLock.withWriteLock(() -> {
            godEnabled = enabled != null ? enabled : !godEnabled;
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_MIRACLE - 10,
                    godEnabled ? "【天道觉醒】造物主视角已开启，可降下七大神迹。" : "【天道隐退】已退出造物主视角。");
            return new GodState(true, godEnabled, miracleCount, lastMiracle);
        });
    }

    public MiracleResult castMiracle(String sessionId, String rawType, Integer regionId, Long targetCivId) {
        String type = rawType == null ? "" : rawType.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            Region r = regionId != null ? world.getRegionMap().get(regionId) : null;
            Civilization target = resolveMiracleTarget(r, targetCivId, sessionId);
            String msg = switch (type) {
                case "METEOR" -> {
                    if (target != null && target.getPopulation() > 0) {
                        long loss = Math.max(500L, target.getPopulation() / 5);
                        target.setPopulation(Math.max(100L, target.getPopulation() - loss));
                        target.addUnrest(25);
                        yield "陨石天降！" + target.getName() + " 蒙受重创（人口 -" + loss + "，民怨 +25）";
                    }
                    yield "陨石坠落荒原，激起漫天尘埃。";
                }
                case "PLAGUE" -> {
                    if (target == null || target.getPopulation() <= 0) yield "目标区域无人居住，瘟疫消散。";
                    long loss = Math.max(400L, target.getPopulation() / 4);
                    target.setPopulation(Math.max(100L, target.getPopulation() - loss));
                    target.addUnrest(18);
                    yield "天降瘟疫！" + target.getName() + " 人口锐减（-" + loss + "，民怨 +18）。";
                }
                case "VOLCANO" -> {
                    if (r == null) yield "请先选择火山喷发区域。";
                    r.setTerrain("mountain");
                    if (target != null && target.getPopulation() > 0) {
                        target.addUnrest(12);
                        target.setPopulation(Math.max(100L, target.getPopulation() - Math.max(200L, target.getPopulation() / 10)));
                    }
                    yield "火山爆发！「" + r.getName() + "」隆起为险峻山地，防御大幅提升。";
                }
                case "AURA_BLESSING" -> {
                    if (target == null || target.getPopulation() <= 0) yield "灵气无处可降，请选择有主区域或文明。";
                    target.addPoints(Civilization.POINT_FOOD, 20);
                    target.addPoints(Civilization.POINT_PRODUCTION, 20);
                    target.addPoints(Civilization.POINT_SCIENCE, 20);
                    target.setPopulation(target.getPopulation() + Math.max(500L, target.getPopulation() / 4));
                    target.addUnrest(-15);
                    yield "灵气爆发！" + target.getName() + " 五谷丰登、人口 +25%、粮产科各 +20。";
                }
                case "CHOSEN_HERO" -> {
                    if (target == null || target.getPopulation() <= 0) yield "请选择受眷顾的文明。";
                    target.setTechLevel(target.getTechLevel() + 120);
                    target.addPrestige(40);
                    yield "天选之子降世！" + target.getName() + " 科技 +120，威望 +40。";
                }
                case "DREAM_TECH" -> {
                    if (target == null || target.getPopulation() <= 0) yield "请选择托梦对象文明。";
                    target.setTechLevel(target.getTechLevel() + 200);
                    target.addPoints(Civilization.POINT_SCIENCE, 30);
                    yield "神灵托梦！" + target.getName() + " 醍醐灌顶：科技 +200，科学点 +30。";
                }
                case "TERRAFORM" -> {
                    if (r == null) yield "请先选择要神迹改造的区域。";
                    r.setTerrain("plains");
                    r.setFertility(95);
                    yield "神迹改造！「" + r.getName() + "」化为肥沃平原（肥沃度 95）！";
                }
                default -> null;
            };
            if (msg == null) {
                return new MiracleResult(false, type, miracleCount,
                        "未知神迹类型，可选 METEOR/PLAGUE/VOLCANO/AURA_BLESSING/CHOSEN_HERO/DREAM_TECH/TERRAFORM");
            }
            miracleCount++;
            lastMiracle = msg;
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_MIRACLE, "【天道神迹】" + msg);
            return new MiracleResult(true, type, miracleCount, msg);
        });
    }

    // ==================== #15 史诗终局天灾 ====================

    public CrisisState getCrisisState() {
        return stateLock.withReadLock(this::snapshotCrisis);
    }

    public CrisisActionResult triggerCrisis(String sessionId, String rawType) {
        String type = (rawType == null || rawType.isBlank()) ? "ALIEN_INVASION" : rawType.trim().toUpperCase();
        if (!List.of("ICE_AGE", "AI_REBELLION", "ALIEN_INVASION").contains(type)) {
            return new CrisisActionResult(false, getCrisisState(),
                    "未知天灾类型，可选 ICE_AGE / AI_REBELLION / ALIEN_INVASION");
        }
        return stateLock.withWriteLock(() -> {
            startCrisisInternal(type, world.getYear());
            return new CrisisActionResult(true, snapshotCrisis(), "已触发史诗终局天灾：" + crisisTitle);
        });
    }

    public CrisisActionResult respondCrisis(String sessionId, String rawResponse) {
        String resp = rawResponse == null ? "" : rawResponse.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            if (!crisisActive) {
                return new CrisisActionResult(false, snapshotCrisis(), "当前没有活跃的终局天灾");
            }
            long pid = resolvePlayerCivId(sessionId);
            Civilization player = world.findCivilization(pid);
            if (player == null || player.getPopulation() <= 0) {
                return new CrisisActionResult(false, snapshotCrisis(), "找不到你控制的存活文明");
            }
            return switch (resp) {
                case "JOIN_COALITION" -> {
                    repelProgress = Math.min(100, repelProgress + 40);
                    threat = Math.max(0, threat - 20);
                    String msg = player.getName() + " 响应地球联合军号召，共同抗敌（击退进度 " + repelProgress + "%）";
                    if (repelProgress >= 100) {
                        resolveCrisis("地球联合军齐心协力，彻底击退了「" + crisisTitle + "」！", world.getYear());
                        msg = "危机已解除！地球联合军成功击退「" + crisisTitle + "」！";
                    } else {
                        emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_CRISIS, msg);
                    }
                    yield new CrisisActionResult(true, snapshotCrisis(), msg);
                }
                case "BETRAY_HUMANITY" -> {
                    if (!"ALIEN_INVASION".equals(crisisType)) {
                        yield new CrisisActionResult(false, snapshotCrisis(), "只有外星舰队入侵时才能选择投靠外星人");
                    }
                    betrayedHumanity = true;
                    player.setTechLevel(player.getTechLevel() + 400);
                    for (String pt : Civilization.POINT_TYPES) player.addPoints(pt, 50);
                    player.addUnrest(40);
                    for (Civilization other : world.aliveCivilizations()) {
                        if (other.getId() != player.getId()) {
                            other.adjustRelation(player.getId(), -80);
                            player.adjustRelation(other.getId(), -80);
                        }
                    }
                    threat = Math.min(100, threat + 15);
                    String msg = "【史诗背叛】" + player.getName() + " 沦为“球奸”投靠外星舰队！获得外星科技 +400 与五维资源 +50，但举世皆敌（全关系 -80，民怨 +40）！";
                    emitEvent(world.getYear(), EventType.WAR, RARITY_VICTORY - 5, msg);
                    yield new CrisisActionResult(true, snapshotCrisis(), msg);
                }
                default -> new CrisisActionResult(false, snapshotCrisis(),
                        "未知响应，可选 JOIN_COALITION / BETRAY_HUMANITY");
            };
        });
    }

    private void startCrisisInternal(String type, int year) {
        crisisEverTriggered = true;
        crisisActive = true;
        crisisType = type;
        repelProgress = 0;
        switch (type) {
            case "ICE_AGE" -> {
                crisisTitle = "小冰河期";
                crisisDesc = "太阳黑子活动骤减，全球陷入长达 20 年的严寒减产期。";
                crisisRemainingYears = 20;
                threat = 100;
                world.getPlanet().setIceAgeCrisisActive(true);
            }
            case "AI_REBELLION" -> {
                crisisTitle = "智械叛乱";
                crisisDesc = "失控的超级智能「智械觉醒体」自立建国，夺取一处地区向碳基文明宣战！";
                crisisRemainingYears = 0;
                threat = 70;
                spawnAiRebellionCiv();
            }
            default -> {
                crisisTitle = "外星舰队入侵";
                crisisDesc = "轨道上现出不明星际母舰！全人类必须联合抗敌，否则文明危在旦夕。";
                crisisRemainingYears = 0;
                threat = 60;
            }
        }
        emitEvent(year, EventType.DISASTER, RARITY_CRISIS, "【终局天灾】" + crisisTitle + "：" + crisisDesc);
    }

    private void spawnAiRebellionCiv() {
        boolean exists = world.getCivilizations().stream().anyMatch(c -> "智械觉醒体".equals(c.getName()));
        if (exists) return;
        Civilization aiCiv = world.spawnCivilization("智械觉醒体", 15_000L);
        aiCiv.setTechLevel(5500);
        Region target = world.getRegionMap().randomUnowned(new java.util.Random(42L));
        if (target == null) {
            for (Region r : world.getRegionMap().all()) {
                if (r.getOwnerCivId() > 0) { target = r; break; }
            }
        }
        if (target != null) {
            int oldOwner = target.getOwnerCivId();
            if (oldOwner > 0) {
                Civilization prev = world.findCivilization(oldOwner);
                if (prev != null) prev.removeRegion(target.getId());
            }
            target.setOwnerCivId((int) aiCiv.getId());
            aiCiv.addRegion(target.getId());
            world.exploreAround(aiCiv);
        }
    }

    private void resolveCrisis(String msg, int year) {
        crisisActive = false;
        threat = 0;
        repelProgress = 100;
        crisisRemainingYears = 0;
        world.getPlanet().setIceAgeCrisisActive(false);
        emitEvent(year, EventType.PLAYER_COMMAND, RARITY_CRISIS, "【危机解除】" + msg);
    }

    private CrisisState snapshotCrisis() {
        return new CrisisState(true, crisisActive, crisisEverTriggered, crisisType, crisisTitle,
                crisisDesc, threat, repelProgress, crisisRemainingYears, betrayedHumanity);
    }

    // ==================== #16 四维文明六胜利 ====================

    /** 供 Wave 4 世界议会或外交事件累加外交霸权点。 */
    public void addDiplomacyPoints(long civId, int delta) {
        if (delta == 0) return;
        stateLock.withWriteLock(() -> {
            int next = Math.max(0, Math.min(DIPLOMACY_VICTORY_TARGET,
                    diplomacyPoints.getOrDefault(civId, 0) + delta));
            diplomacyPoints.put(civId, next);
            checkVictoryLocked(world.getYear());
        });
    }

    public int getDiplomacyPoints(long civId) {
        return diplomacyPoints.getOrDefault(civId, 0);
    }

    public VictoryState getVictoryState(String sessionId) {
        return stateLock.withReadLock(() -> buildVictoryState(resolvePlayerCivId(sessionId)));
    }

    public ColonyShipResult launchColonyShip(String sessionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) {
                return new ColonyShipResult(false, buildVictoryState(pid), "找不到存活文明");
            }
            if (civ.getEraIndex() < SCIENCE_VICTORY_ERA_INDEX && civ.getTechLevel() < SCIENCE_VICTORY_TECH) {
                return new ColonyShipResult(false, buildVictoryState(pid),
                        "发射星际殖民船需要科技达到星际时代（eraIndex >= " + SCIENCE_VICTORY_ERA_INDEX + " 或 techLevel >= " + SCIENCE_VICTORY_TECH + "）");
            }
            colonyShipLaunched = true;
            declareVictory(civ, "SCIENCE", "星际科技胜利", world.getYear());
            return new ColonyShipResult(true, buildVictoryState(pid),
                    "星际殖民船成功点火升空！" + civ.getName() + " 达成科技胜利！");
        });
    }

    private void checkVictoryLocked(int year) {
        if (winnerCivId != null) return;
        int totalRegions = Math.max(1, world.getRegionMap().size());
        List<Civilization> alive = world.aliveCivilizations();
        int maxPrestige = alive.stream().mapToInt(Civilization::getPrestige).max().orElse(0);
        for (Civilization c : alive) {
            if (c.getTerritory().size() * 100 >= totalRegions * 60) {
                declareVictory(c, "CONQUEST", "铁血征服胜利", year);
                return;
            }
            if (colonyShipLaunched && (c.getEraIndex() >= SCIENCE_VICTORY_ERA_INDEX || c.getTechLevel() >= SCIENCE_VICTORY_TECH)) {
                declareVictory(c, "SCIENCE", "星际科技胜利", year);
                return;
            }
            if (c.getCulture() >= CULTURE_VICTORY_TARGET && c.getPrestige() >= maxPrestige && maxPrestige > 0) {
                declareVictory(c, "CULTURE", "万邦来朝文化胜利", year);
                return;
            }
            if (diplomacyPoints.getOrDefault(c.getId(), 0) >= DIPLOMACY_VICTORY_TARGET) {
                declareVictory(c, "DIPLOMACY", "世界议会外交胜利", year);
                return;
            }
        }
    }

    private void declareVictory(Civilization civ, String type, String title, int year) {
        if (winnerCivId != null) return;
        winnerCivId = civ.getId();
        winnerName = civ.getName();
        victoryType = type;
        victoryTitle = title;
        emitEvent(year, EventType.PLAYER_COMMAND, RARITY_VICTORY,
                "【史诗胜利】" + civ.getName() + " 达成「" + title + "」，载入星球编年史！");
    }

    private VictoryState buildVictoryState(long pid) {
        Civilization c = world.findCivilization(pid);
        int totalRegions = Math.max(1, world.getRegionMap().size());
        int conquest = c == null ? 0 : clamp((int) Math.round(c.getTerritory().size() * 100.0 / (totalRegions * 0.60)), 0, 100);
        int sci = c == null ? 0 : (colonyShipLaunched ? 100 : Math.min(99, (int) Math.round(c.getTechLevel() * 100.0 / SCIENCE_VICTORY_TECH)));
        int cul = c == null ? 0 : clamp(c.getCulture() * 100 / CULTURE_VICTORY_TARGET, 0, 100);
        int dip = clamp(diplomacyPoints.getOrDefault(pid, 0) * 100 / DIPLOMACY_VICTORY_TARGET, 0, 100);
        List<VictoryTrack> tracks = List.of(
                new VictoryTrack("CONQUEST", "征服胜利", conquest,
                        (c == null ? 0 : c.getTerritory().size()) + "/" + (int) Math.ceil(totalRegions * 0.60) + " 区域"),
                new VictoryTrack("SCIENCE", "科技胜利", sci,
                        colonyShipLaunched ? "星际殖民船已发射" : ("科技 " + (c == null ? 0 : c.getTechLevel()) + "/" + SCIENCE_VICTORY_TECH + "（需发射殖民船）")),
                new VictoryTrack("CULTURE", "文化胜利", cul,
                        "文化 " + (c == null ? 0 : c.getCulture()) + "/" + CULTURE_VICTORY_TARGET + "（且威望领先）"),
                new VictoryTrack("DIPLOMACY", "外交胜利", dip,
                        "外交霸权 " + diplomacyPoints.getOrDefault(pid, 0) + "/" + DIPLOMACY_VICTORY_TARGET)
        );
        return new VictoryState(true, pid, winnerCivId != null, winnerCivId, winnerName,
                victoryType, victoryTitle, colonyShipLaunched, tracks);
    }

    private Civilization resolveMiracleTarget(Region r, Long targetCivId, String sessionId) {
        if (targetCivId != null && targetCivId > 0) {
            return world.findCivilization(targetCivId);
        }
        if (r != null && r.getOwnerCivId() > 0) {
            return world.findCivilization(r.getOwnerCivId());
        }
        return world.findCivilization(resolvePlayerCivId(sessionId));
    }

    private long resolvePlayerCivId(String sessionId) {
        if (playerService != null) return playerService.resolveCivId(sessionId);
        List<Civilization> alive = world.aliveCivilizations();
        return alive.isEmpty() ? 1L : alive.get(0).getId();
    }

    private void emitEvent(int year, EventType type, int rarity, String message) {
        worldMapper.insertEvent(new GameEvent(year, type, message, rarity));
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
