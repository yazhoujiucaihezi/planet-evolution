package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.GameEvent;

/**
 * 多边国际集团（北约/欧盟/科联/轴心式）、隐秘情报暗战（窃密/颜色革命裂土/瘫痪要塞/大外宣）
 * 与世界导演沙盒服务（凭空建国、划拨疆界、自由触发事件、调控气候、物资空投）。
 * 通过 GameplayTickHook 自动接入演化时钟与存档系统，严守零循环依赖。
 */
@Service
public class BlocAndIntelService implements GameplayTickHook {

    public static final String TYPE_DEFENSE = "DEFENSE_PACT";
    public static final String TYPE_TRADE = "TRADE_UNION";
    public static final String TYPE_TECH = "TECH_ALLIANCE";
    public static final String TYPE_HEGEMONY = "AXIS_HEGEMONY";

    private static final Map<String, String> TYPE_LABELS = Map.of(
            TYPE_DEFENSE, "防务公约",
            TYPE_TRADE, "经贸同盟",
            TYPE_TECH, "科研联盟",
            TYPE_HEGEMONY, "霸权轴心"
    );

    private static final Map<String, String> TYPE_HINTS = Map.of(
            TYPE_DEFENSE, "成员年产 军+1.2 · 每5年互信+1 · 联合军演强化威慑",
            TYPE_TRADE, "成员年产 产+1.4 粮+1.0 科+0.6",
            TYPE_TECH, "成员年产 科+1.8 文+0.8",
            TYPE_HEGEMONY, "盟主每多1盟友年产 军+0.8 产+0.8 · 成员军+1.0"
    );

    private static final String[] AI_BLOC_NAMES = {
            "北方防务公约", "大陆经合组织", "星海科研联盟", "黎明秩序轴心", "四海自由同盟"
    };

    private static final int RARITY_BLOC = 62;
    private static final int RARITY_INTEL = 65;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class BlocState {
        public String id = "";
        public String name = "";
        public String type = TYPE_DEFENSE;
        public long leaderCivId = 0L;
        public int foundedYear = 0;
        public int lastExerciseYear = -10;
        public List<Long> memberCivIds = new ArrayList<>();
    }

    public record MemberBrief(long civId, String name, long population, int techLevel) {}

    public record BlocView(String id, String name, String type, String typeLabel,
            long leaderCivId, String leaderName, int foundedYear, int memberCount,
            List<MemberBrief> members, boolean isPlayerMember, boolean isPlayerLeader,
            String bonusHint, int exerciseCooldownLeft) {}

    public record BlocBonusSummary(double foodPerYear, double prodPerYear, double sciPerYear,
            double milPerYear, double culPerYear) {
        public static final BlocBonusSummary ZERO = new BlocBonusSummary(0, 0, 0, 0, 0);
    }

    public record UnownedRegionBrief(int id, String name, String terrainLabel) {}
    public record RegionOwnerBrief(int id, String name, long ownerCivId, String ownerName) {}

    public record BlocIntelState(boolean ok, long playerCivId, String playerBlocId,
            List<BlocView> blocs, List<GovernanceService.ForeignCivBrief> otherCivs,
            List<UnownedRegionBrief> unownedRegions, List<RegionOwnerBrief> allRegions,
            double globalTemp, double carbonLevel) {}

    public record ActionResult(boolean ok, String message, BlocIntelState state) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BlocIntelSnapshot(List<BlocState> blocs) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;
    private final List<BlocState> blocs = new ArrayList<>();
    private final Map<Long, Map<String, Double>> pointCarry = new LinkedHashMap<>();

    private volatile ObjectProvider<InteractiveEventService> interactiveEventProvider;
    private volatile InteractiveEventService directInteractiveEvents;
    private volatile ObjectProvider<GovernanceService> governanceProvider;
    private volatile GovernanceService directGovernance;

    @Autowired
    public BlocAndIntelService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            @Autowired(required = false) PlayerService playerService) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.playerService = playerService;
    }

    @Autowired(required = false)
    public void setInteractiveEventProvider(ObjectProvider<InteractiveEventService> provider) {
        this.interactiveEventProvider = provider;
    }

    public void setInteractiveEventService(InteractiveEventService svc) {
        this.directInteractiveEvents = svc;
    }

    @Autowired(required = false)
    public void setGovernanceProvider(ObjectProvider<GovernanceService> provider) {
        this.governanceProvider = provider;
    }

    public void setGovernanceService(GovernanceService svc) {
        this.directGovernance = svc;
    }

    private InteractiveEventService resolvedIev() {
        if (directInteractiveEvents != null) return directInteractiveEvents;
        return interactiveEventProvider != null ? interactiveEventProvider.getIfAvailable() : null;
    }

    private GovernanceService resolvedGov() {
        if (directGovernance != null) return directGovernance;
        return governanceProvider != null ? governanceProvider.getIfAvailable() : null;
    }

    // ==================== 演化钩子与存档持久化 ====================

    @Override
    public String stateKey() { return "blocs_intel"; }

    @Override
    public void onTick(int year) {
        stateLock.withWriteLock(() -> {
            // 清理已灭亡成员与空集团
            List<BlocState> empty = new ArrayList<>();
            for (BlocState b : blocs) {
                b.memberCivIds.removeIf(cid -> {
                    Civilization c = world.findCivilization(cid);
                    return c == null || c.getPopulation() <= 0;
                });
                if (b.memberCivIds.isEmpty()) {
                    empty.add(b);
                    continue;
                }
                if (!b.memberCivIds.contains(b.leaderCivId)) {
                    b.leaderCivId = strongestMemberLocked(b.memberCivIds);
                }
                int others = Math.max(0, b.memberCivIds.size() - 1);
                for (long cid : b.memberCivIds) {
                    Civilization c = world.findCivilization(cid);
                    if (c == null) continue;
                    BlocBonusSummary bonus = bonusForMember(b, cid, others);
                    accumulate(c, Civilization.POINT_FOOD, bonus.foodPerYear());
                    accumulate(c, Civilization.POINT_PRODUCTION, bonus.prodPerYear());
                    accumulate(c, Civilization.POINT_SCIENCE, bonus.sciPerYear());
                    accumulate(c, Civilization.POINT_MILITARY, bonus.milPerYear());
                    accumulate(c, Civilization.POINT_CULTURE, bonus.culPerYear());
                }
                if (year > 0 && year % 5 == 0 && TYPE_DEFENSE.equals(b.type)) {
                    for (int i = 0; i < b.memberCivIds.size(); i++) {
                        for (int j = i + 1; j < b.memberCivIds.size(); j++) {
                            Civilization a = world.findCivilization(b.memberCivIds.get(i));
                            Civilization m = world.findCivilization(b.memberCivIds.get(j));
                            if (a != null && m != null) {
                                a.adjustRelation(m.getId(), 1);
                                m.adjustRelation(a.getId(), 1);
                            }
                        }
                    }
                }
            }
            blocs.removeAll(empty);

            // 每 15 年 AI 自主拉帮结派组建对立集团（最多 3 个集团）
            if (year > 0 && year % 15 == 0 && blocs.size() < 3) {
                maybeSpawnAiBlocLocked(year);
            }
        });
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            blocs.clear();
            pointCarry.clear();
        });
    }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> {
            List<BlocState> copy = new ArrayList<>();
            for (BlocState b : blocs) {
                BlocState c = new BlocState();
                c.id = b.id;
                c.name = b.name;
                c.type = b.type;
                c.leaderCivId = b.leaderCivId;
                c.foundedYear = b.foundedYear;
                c.lastExerciseYear = b.lastExerciseYear;
                c.memberCivIds = new ArrayList<>(b.memberCivIds);
                copy.add(c);
            }
            return new BlocIntelSnapshot(copy);
        });
    }

    @Override
    public void importState(JsonNode node, ObjectMapper om) {
        BlocIntelSnapshot snap;
        try { snap = om.treeToValue(node, BlocIntelSnapshot.class); }
        catch (Exception e) { throw new IllegalStateException("恢复多边集团存档失败", e); }
        if (snap == null) return;
        stateLock.withWriteLock(() -> {
            blocs.clear();
            pointCarry.clear();
            if (snap.blocs() != null) {
                for (BlocState b : snap.blocs()) {
                    if (b == null || b.id == null || b.id.isBlank()) continue;
                    if (b.memberCivIds == null) b.memberCivIds = new ArrayList<>();
                    if (!TYPE_LABELS.containsKey(b.type)) b.type = TYPE_DEFENSE;
                    blocs.add(b);
                }
            }
        });
    }

    // ==================== 对外查询 ====================

    public BlocIntelState getState(String sessionId) {
        return stateLock.withReadLock(() -> buildStateLocked(resolvePlayerCivId(sessionId)));
    }

    public BlocBonusSummary estimateAnnualBonus(long civId) {
        return stateLock.withReadLock(() -> {
            BlocState b = findBlocOfLocked(civId);
            if (b == null) return BlocBonusSummary.ZERO;
            return bonusForMember(b, civId, Math.max(0, b.memberCivIds.size() - 1));
        });
    }

    public String getBlocIdOf(long civId) {
        return stateLock.withReadLock(() -> {
            BlocState b = findBlocOfLocked(civId);
            return b == null ? "" : b.id;
        });
    }

    public String getBlocNameOf(long civId) {
        return stateLock.withReadLock(() -> {
            BlocState b = findBlocOfLocked(civId);
            return b == null ? "" : b.name;
        });
    }

    // ==================== 多边国际集团操作 ====================

    public ActionResult createBloc(String sessionId, String rawName, String rawType) {
        String type = rawType == null ? TYPE_DEFENSE : rawType.trim().toUpperCase();
        if (!TYPE_LABELS.containsKey(type)) {
            return new ActionResult(false, "未知集团类型：" + rawType, null);
        }
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (findBlocOfLocked(pid) != null) {
                return new ActionResult(false, "我国已隶属某个国际集团，请先退盟或解散后再创立新集团", buildStateLocked(pid));
            }
            String name = (rawName == null || rawName.isBlank())
                    ? civ.getName() + TYPE_LABELS.get(type) : rawName.trim();
            if (name.length() > 20) name = name.substring(0, 20);
            String costNote;
            if (civ.getPoints(Civilization.POINT_CULTURE) >= 10) {
                civ.addPoints(Civilization.POINT_CULTURE, -10);
                costNote = "消耗 10 文化点";
            } else if (civ.getPoints(Civilization.POINT_PRODUCTION) >= 10) {
                civ.addPoints(Civilization.POINT_PRODUCTION, -10);
                costNote = "消耗 10 工业点";
            } else {
                civ.addUnrest(2);
                costNote = "早期点数不足，筹备引发民怨 +2";
            }
            BlocState b = new BlocState();
            b.id = "BLC-" + UUID.randomUUID().toString().substring(0, 6);
            b.name = name;
            b.type = type;
            b.leaderCivId = pid;
            b.foundedYear = world.getYear();
            b.memberCivIds.add(pid);
            blocs.add(b);
            String msg = "已创立【" + TYPE_LABELS.get(type) + "】「" + name + "」（" + costNote + "）！";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_BLOC,
                    "【国际集团成立】" + civ.getName() + " 发起成立「" + name + "」（" + TYPE_LABELS.get(type) + "）！");
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult inviteToBloc(String sessionId, long targetCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization leader = world.findCivilization(pid);
            Civilization target = world.findCivilization(targetCivId);
            if (leader == null || leader.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            BlocState b = findBlocOfLocked(pid);
            if (b == null || b.leaderCivId != pid) {
                return new ActionResult(false, "只有国际集团盟主可以邀请新成员", buildStateLocked(pid));
            }
            if (target == null || target.getPopulation() <= 0 || target.getId() == pid) {
                return new ActionResult(false, "请选择有效的外国目标", buildStateLocked(pid));
            }
            if (findBlocOfLocked(targetCivId) != null) {
                return new ActionResult(false, target.getName() + " 已加入其他国际集团", buildStateLocked(pid));
            }
            GovernanceService gov = resolvedGov();
            boolean isVassal = gov != null && gov.getSuzerainId(targetCivId) == pid;
            int rel = target.relationTo(pid);
            double score = rel + (leader.getCredibility() - 50) * 0.4
                    + (target.isAlliedWith(pid) ? 35 : 0) + (isVassal ? 60 : 0);
            if (score >= 25.0) {
                b.memberCivIds.add(targetCivId);
                leader.adjustRelation(targetCivId, 15);
                target.adjustRelation(pid, 15);
                if (TYPE_DEFENSE.equals(b.type)) {
                    leader.formAlliance(targetCivId);
                    target.formAlliance(pid);
                }
                String msg = target.getName() + " 正式加入「" + b.name + "」（意愿分 " + Math.round(score) + "），双边关系 +15！";
                emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_BLOC, msg);
                return new ActionResult(true, msg, buildStateLocked(pid));
            }
            return new ActionResult(false,
                    target.getName() + " 婉拒加入「" + b.name + "」（意愿分 " + Math.round(score) + " < 25，请先拉拢关系、结盟或提升信誉）",
                    buildStateLocked(pid));
        });
    }

    public ActionResult jointExercise(String sessionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization leader = world.findCivilization(pid);
            if (leader == null || leader.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            BlocState b = findBlocOfLocked(pid);
            if (b == null || b.leaderCivId != pid) {
                return new ActionResult(false, "只有国际集团盟主可以召集联合军演", buildStateLocked(pid));
            }
            if (b.memberCivIds.size() < 2) {
                return new ActionResult(false, "联合军演至少需要 2 个成员国（请先邀请盟友入盟）", buildStateLocked(pid));
            }
            int year = world.getYear();
            int cdLeft = (b.lastExerciseYear + 5) - year;
            if (cdLeft > 0) {
                return new ActionResult(false, "联合军演冷却中，还需等待 " + cdLeft + " 年", buildStateLocked(pid));
            }
            if (leader.getPoints(Civilization.POINT_MILITARY) >= 12) {
                leader.addPoints(Civilization.POINT_MILITARY, -12);
            } else if (leader.getPoints(Civilization.POINT_PRODUCTION) >= 12) {
                leader.addPoints(Civilization.POINT_PRODUCTION, -12);
            } else {
                return new ActionResult(false, "召集联合军演需要 12 军事点或 12 工业点", buildStateLocked(pid));
            }
            b.lastExerciseYear = year;
            for (long mid : b.memberCivIds) {
                Civilization m = world.findCivilization(mid);
                if (m == null || m.getPopulation() <= 0) continue;
                m.addPoints(Civilization.POINT_MILITARY, 12);
                m.addPrestige(8);
                for (long other : b.memberCivIds) {
                    if (other != mid) m.adjustRelation(other, 10);
                }
            }
            for (Civilization rival : world.aliveCivilizations()) {
                if (!b.memberCivIds.contains(rival.getId()) && rival.relationTo(pid) < 0) {
                    rival.addTension(10);
                }
            }
            String msg = "「" + b.name + "」完成 " + b.memberCivIds.size() + " 国联合军演：全员军+12 威望+8 互信+10，敌对国紧张+10！";
            emitEvent(year, EventType.PLAYER_COMMAND, RARITY_BLOC + 4, msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult expelMember(String sessionId, long targetCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            BlocState b = findBlocOfLocked(pid);
            if (b == null || b.leaderCivId != pid) {
                return new ActionResult(false, "只有盟主可以驱逐成员国", buildStateLocked(pid));
            }
            if (targetCivId == pid || !b.memberCivIds.contains(targetCivId)) {
                return new ActionResult(false, "目标不是可驱逐的其他成员国", buildStateLocked(pid));
            }
            b.memberCivIds.remove(targetCivId);
            Civilization leader = world.findCivilization(pid);
            Civilization target = world.findCivilization(targetCivId);
            String tName = target != null ? target.getName() : ("文明-" + targetCivId);
            if (leader != null && target != null) {
                leader.adjustRelation(targetCivId, -25);
                target.adjustRelation(pid, -25);
            }
            String msg = "已将「" + tName + "」驱逐出「" + b.name + "」（双边关系 -25）";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_BLOC, msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult leaveOrDisbandBloc(String sessionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            BlocState b = findBlocOfLocked(pid);
            if (b == null) return new ActionResult(false, "我国当前未加入任何国际集团", buildStateLocked(pid));
            b.memberCivIds.remove(pid);
            String msg;
            if (b.memberCivIds.isEmpty()) {
                blocs.remove(b);
                msg = "已正式解散国际集团「" + b.name + "」";
            } else {
                if (b.leaderCivId == pid) {
                    b.leaderCivId = strongestMemberLocked(b.memberCivIds);
                }
                msg = "已退出国际集团「" + b.name + "」";
            }
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_BLOC, msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    // ==================== 四大隐秘情报暗战 ====================

    public ActionResult covertOp(String sessionId, String rawOp, long targetCivId) {
        String op = rawOp == null ? "" : rawOp.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization actor = world.findCivilization(pid);
            if (actor == null || actor.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if ("PROPAGANDA_CAMPAIGN".equals(op)) {
                if (actor.getPoints(Civilization.POINT_CULTURE) < 12) {
                    return new ActionResult(false, "全球大外宣需要 12 文化点", buildStateLocked(pid));
                }
                actor.addPoints(Civilization.POINT_CULTURE, -12);
                for (Civilization other : world.aliveCivilizations()) {
                    if (other.getId() != pid) {
                        actor.adjustRelation(other.getId(), 6);
                        other.adjustRelation(pid, 6);
                    }
                }
                actor.addPrestige(15);
                actor.adjustCredibility(6);
                actor.addUnrest(-6);
                String msg = actor.getName() + " 发起全球大外宣攻势：全境关系 +6、威望 +15、信誉 +6、民怨 -6！";
                emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_INTEL, msg);
                return new ActionResult(true, msg, buildStateLocked(pid));
            }

            Civilization target = world.findCivilization(targetCivId);
            if (target == null || target.getPopulation() <= 0 || target.getId() == pid) {
                return new ActionResult(false, "请选择有效的外国情报目标", buildStateLocked(pid));
            }

            return switch (op) {
                case "STEAL_TECH" -> {
                    if (actor.getPoints(Civilization.POINT_SCIENCE) >= 12) actor.addPoints(Civilization.POINT_SCIENCE, -12);
                    else if (actor.getPoints(Civilization.POINT_CULTURE) >= 12) actor.addPoints(Civilization.POINT_CULTURE, -12);
                    else yield new ActionResult(false, "工业窃密需要 12 科学点或 12 文化点", buildStateLocked(pid));
                    int gain = target.getTechLevel() > actor.getTechLevel() ? 45 : 25;
                    actor.gainTech(gain);
                    actor.addPoints(Civilization.POINT_SCIENCE, 15);
                    boolean exposed = ThreadLocalRandom.current().nextDouble() < 0.35;
                    if (exposed) {
                        actor.adjustRelation(targetCivId, -30);
                        target.adjustRelation(pid, -30);
                        actor.adjustCredibility(-8);
                    }
                    String msg = actor.getName() + " 对 " + target.getName() + " 实施工业窃密：科技+" + gain + " 科+15"
                            + (exposed ? "（行动暴露！关系 -30，信誉 -8）" : "（完美潜行未暴露！）");
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_INTEL, msg);
                    yield new ActionResult(true, msg, buildStateLocked(pid));
                }
                case "FOMENT_REBELLION" -> {
                    if (actor.getPoints(Civilization.POINT_CULTURE) >= 14) actor.addPoints(Civilization.POINT_CULTURE, -14);
                    else if (actor.getPoints(Civilization.POINT_MILITARY) >= 14) actor.addPoints(Civilization.POINT_MILITARY, -14);
                    else yield new ActionResult(false, "策动颜色革命需要 14 文化点或 14 军事点", buildStateLocked(pid));
                    target.addUnrest(22);
                    int pLoss = Math.min(12, target.getPoints(Civilization.POINT_PRODUCTION));
                    target.addPoints(Civilization.POINT_PRODUCTION, -pLoss);
                    String msg;
                    if (target.getUnrest() >= 65 && target.getTerritory().size() >= 2) {
                        int rid = target.getTerritory().get(target.getTerritory().size() - 1);
                        Region r = world.getRegionMap().get(rid);
                        target.removeRegion(rid);
                        String sepName = (r != null ? r.getName() : "边疆") + "自由邦";
                        if (sepName.length() > 20) sepName = sepName.substring(0, 20);
                        Civilization sep = world.spawnCivilizationAtRegion(sepName,
                                Math.max(600L, target.getPopulation() / 4), rid);
                        sep.setTechLevel(Math.max(1, (int) Math.round(target.getTechLevel() * 0.8)));
                        actor.adjustRelation(sep.getId(), 65);
                        sep.adjustRelation(pid, 65);
                        target.adjustRelation(sep.getId(), -50);
                        sep.adjustRelation(targetCivId, -50);
                        world.exploreAround(actor);
                        msg = "【颜色革命成功】" + target.getName() + " 内部崩裂，「" + sep.getName() + "」揭竿独立并亲近我国（关系 +65）！";
                        emitEvent(world.getYear(), EventType.WAR, RARITY_INTEL + 10, msg);
                    } else {
                        msg = "已在 " + target.getName() + " 策动内乱（民怨 +22 至 " + target.getUnrest()
                                + "，产 -" + pLoss + "；对方民怨 ≥65 且拥多省时将直接裂土独立！）";
                        emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_INTEL, msg);
                    }
                    yield new ActionResult(true, msg, buildStateLocked(pid));
                }
                case "CYBER_SABOTAGE" -> {
                    if (actor.getPoints(Civilization.POINT_SCIENCE) >= 14) actor.addPoints(Civilization.POINT_SCIENCE, -14);
                    else if (actor.getPoints(Civilization.POINT_MILITARY) >= 14) actor.addPoints(Civilization.POINT_MILITARY, -14);
                    else yield new ActionResult(false, "瘫痪设施打击需要 14 科学点或 14 军事点", buildStateLocked(pid));
                    int prodLoss = Math.min(15, target.getPoints(Civilization.POINT_PRODUCTION));
                    int milLoss = Math.min(12, target.getPoints(Civilization.POINT_MILITARY));
                    target.addPoints(Civilization.POINT_PRODUCTION, -prodLoss);
                    target.addPoints(Civilization.POINT_MILITARY, -milLoss);
                    target.addTension(15);
                    actor.adjustRelation(targetCivId, -18);
                    target.adjustRelation(pid, -18);
                    String fortNote = "";
                    Region bestFort = null;
                    for (int rid : target.getTerritory()) {
                        Region r = world.getRegionMap().get(rid);
                        if (r != null && r.getFortBonus() > 0 && (bestFort == null || r.getFortBonus() > bestFort.getFortBonus())) {
                            bestFort = r;
                        }
                    }
                    if (bestFort != null) {
                        bestFort.setFortBonus(bestFort.getFortBonus() - 10);
                        fortNote = "，「" + bestFort.getName() + "」要塞防御 -10%";
                    }
                    String msg = "对 " + target.getName() + " 发动基础设施瘫痪打击（产-" + prodLoss + " 军-" + milLoss + fortNote + "），对方紧张 +15！";
                    emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_INTEL + 2, msg);
                    yield new ActionResult(true, msg, buildStateLocked(pid));
                }
                default -> new ActionResult(false, "未知情报行动：" + op, buildStateLocked(pid));
            };
        });
    }

    // ==================== 世界导演沙盒（创世级自由度） ====================

    public ActionResult sandboxSpawnNation(String sessionId, String rawName, Integer regionId,
            Integer techLevel, Integer startingPoints) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Region target = null;
            if (regionId != null && regionId > 0) {
                Region req = world.getRegionMap().get(regionId);
                if (req != null && req.isUnowned()) target = req;
            }
            if (target == null) {
                for (Region r : world.getRegionMap().all()) {
                    if (r.isUnowned()) { target = r; break; }
                }
            }
            if (target == null) {
                return new ActionResult(false, "当前世界已无无主行省，无法凭空建国（可先通过「划拨归属」空出地块）", buildStateLocked(pid));
            }
            String name = (rawName == null || rawName.isBlank()) ? target.getName() + "新邦" : rawName.trim();
            if (name.length() > 20) name = name.substring(0, 20);
            Civilization player = world.findCivilization(pid);
            int tech = techLevel != null ? Math.max(1, Math.min(10000, techLevel))
                    : (player != null ? Math.max(1, player.getTechLevel()) : 10);
            int pts = startingPoints != null ? Math.max(0, Math.min(500, startingPoints)) : 40;
            Civilization spawned = world.spawnCivilizationAtRegion(name, 5000L, target.getId());
            spawned.setTechLevel(tech);
            for (String pt : Civilization.POINT_TYPES) spawned.setPoints(pt, pts);
            if (player != null) world.exploreAround(player);
            String msg = "【导演造物】在无主行省「" + target.getName() + "」创立新国家「" + name + "」（科技 " + tech + "，五维各 " + pts + "）！";
            emitEvent(world.getYear(), EventType.CIVILIZATION_BIRTH, RARITY_BLOC, msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult sandboxTransferRegion(String sessionId, int regionId, long newOwnerCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Region r = world.getRegionMap().get(regionId);
            if (r == null) return new ActionResult(false, "目标区域不存在", buildStateLocked(pid));
            int prevOwnerId = r.getOwnerCivId();
            if (prevOwnerId == (int) newOwnerCivId) {
                return new ActionResult(false, "该区域当前已属于目标归属方", buildStateLocked(pid));
            }
            Civilization prevOwner = prevOwnerId > 0 ? world.findCivilization(prevOwnerId) : null;
            if (prevOwner != null && prevOwner.getTerritory().size() <= 1) {
                return new ActionResult(false, "不能移走「" + prevOwner.getName() + "」最后一块核心领土", buildStateLocked(pid));
            }
            Civilization nextOwner = newOwnerCivId > 0 ? world.findCivilization(newOwnerCivId) : null;
            if (newOwnerCivId > 0 && (nextOwner == null || nextOwner.getPopulation() <= 0)) {
                return new ActionResult(false, "目标接收国家不存在或已灭亡", buildStateLocked(pid));
            }
            if (prevOwner != null) prevOwner.removeRegion(regionId);
            if (nextOwner != null) {
                r.setOwnerCivId((int) nextOwner.getId());
                nextOwner.addRegion(regionId);
                world.exploreAround(nextOwner);
            } else {
                r.setOwnerCivId(Region.UNOWNED);
            }
            String destName = nextOwner != null ? nextOwner.getName() : "无主地";
            String msg = "【疆界改写】已将「" + r.getName() + "」划拨归属至「" + destName + "」！";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_BLOC, msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult sandboxTriggerEvent(String sessionId, String category) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            InteractiveEventService iev = resolvedIev();
            if (iev == null) return new ActionResult(false, "互动事件服务未就绪", buildStateLocked(pid));
            String cat = (category == null || category.isBlank()) ? "GOLDEN_OPPORTUNITY" : category.trim().toUpperCase();
            boolean ok = iev.triggerForPlayer(cat, world.getYear());
            if (!ok) {
                return new ActionResult(false, "当前已有待处理的抉择卡，请先在地图弹窗中做出选择", buildStateLocked(pid));
            }
            return new ActionResult(true, "已成功触发互动抉择事件：" + cat, buildStateLocked(pid));
        });
    }

    public ActionResult sandboxAdjustClimate(String sessionId, Double carbonDelta, Double tempDelta) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Planet p = world.getPlanet();
            if (p == null) return new ActionResult(false, "星球状态不可用", buildStateLocked(pid));
            double cd = carbonDelta == null ? 0.0 : Math.max(-200.0, Math.min(200.0, carbonDelta));
            double td = tempDelta == null ? 0.0 : Math.max(-8.0, Math.min(8.0, tempDelta));
            p.setCarbonLevel(Math.max(150.0, Math.min(900.0, p.getCarbonLevel() + cd)));
            p.setTemperature(Math.max(5.0, Math.min(35.0, p.getTemperature() + td)));
            String msg = String.format("【气候干预】全球碳浓度调整为 %.0f ppm，全球均温调整为 %.1f°C。",
                    p.getCarbonLevel(), p.getTemperature());
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_BLOC, msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult sandboxGrantAid(String sessionId, Long targetCivId, Integer amount) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            long tid = (targetCivId == null || targetCivId <= 0) ? pid : targetCivId;
            Civilization target = world.findCivilization(tid);
            if (target == null || target.getPopulation() <= 0) {
                return new ActionResult(false, "目标国家不存在或已灭亡", buildStateLocked(pid));
            }
            int amt = amount == null ? 50 : Math.max(5, Math.min(200, amount));
            for (String pt : Civilization.POINT_TYPES) target.addPoints(pt, amt);
            String msg = "【沙盒空投】已为「" + target.getName() + "」五维资源点各 +" + amt + "！";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 45, msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    // ==================== 内部工具 ====================

    private BlocIntelState buildStateLocked(long pid) {
        int year = world.getYear();
        BlocState pBloc = findBlocOfLocked(pid);
        List<BlocView> views = new ArrayList<>();
        for (BlocState b : blocs) {
            Civilization leader = world.findCivilization(b.leaderCivId);
            String lName = leader != null ? leader.getName() : ("文明-" + b.leaderCivId);
            List<MemberBrief> members = new ArrayList<>();
            for (long mid : b.memberCivIds) {
                Civilization m = world.findCivilization(mid);
                if (m != null && m.getPopulation() > 0) {
                    members.add(new MemberBrief(mid, m.getName(), m.getPopulation(), m.getTechLevel()));
                }
            }
            int cdLeft = Math.max(0, (b.lastExerciseYear + 5) - year);
            views.add(new BlocView(b.id, b.name, b.type, TYPE_LABELS.getOrDefault(b.type, b.type),
                    b.leaderCivId, lName, b.foundedYear, members.size(), members,
                    b.memberCivIds.contains(pid), b.leaderCivId == pid,
                    TYPE_HINTS.getOrDefault(b.type, ""), cdLeft));
        }
        Civilization player = world.findCivilization(pid);
        List<GovernanceService.ForeignCivBrief> others = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() == pid) continue;
            int rel = player == null ? 0 : player.relationTo(c.getId());
            boolean allied = player != null && player.isAlliedWith(c.getId());
            others.add(new GovernanceService.ForeignCivBrief(c.getId(), c.getName(), rel, allied, c.getTerritory().size()));
        }
        List<UnownedRegionBrief> unowned = new ArrayList<>();
        List<RegionOwnerBrief> allRegs = new ArrayList<>();
        for (Region r : world.getRegionMap().all()) {
            Civilization owner = r.getOwnerCivId() > 0 ? world.findCivilization(r.getOwnerCivId()) : null;
            allRegs.add(new RegionOwnerBrief(r.getId(), r.getName(), r.getOwnerCivId(),
                    owner != null ? owner.getName() : "无主地"));
            if (r.isUnowned()) unowned.add(new UnownedRegionBrief(r.getId(), r.getName(), r.getTerrainLabel()));
        }
        Planet p = world.getPlanet();
        return new BlocIntelState(true, pid, pBloc == null ? "" : pBloc.id, views, others, unowned, allRegs,
                p != null ? p.getTemperature() : 15.0, p != null ? p.getCarbonLevel() : 280.0);
    }

    private void maybeSpawnAiBlocLocked(int year) {
        long pid = resolvePlayerCivId(null);
        List<Civilization> free = world.aliveCivilizations().stream()
                .filter(c -> c.getId() != pid && findBlocOfLocked(c.getId()) == null)
                .toList();
        if (free.size() < 2) return;
        for (int i = 0; i < free.size(); i++) {
            Civilization a = free.get(i);
            for (int j = i + 1; j < free.size(); j++) {
                Civilization b = free.get(j);
                if (a.relationTo(b.getId()) >= 25 || b.relationTo(a.getId()) >= 25) {
                    BlocState nb = new BlocState();
                    nb.id = "BLC-" + UUID.randomUUID().toString().substring(0, 6);
                    nb.name = AI_BLOC_NAMES[blocs.size() % AI_BLOC_NAMES.length];
                    nb.type = switch (blocs.size() % 3) {
                        case 0 -> TYPE_DEFENSE;
                        case 1 -> TYPE_TRADE;
                        default -> TYPE_TECH;
                    };
                    nb.leaderCivId = a.getPopulation() >= b.getPopulation() ? a.getId() : b.getId();
                    nb.foundedYear = year;
                    nb.memberCivIds.add(a.getId());
                    nb.memberCivIds.add(b.getId());
                    blocs.add(nb);
                    emitEvent(year, EventType.AI_EVENT, RARITY_BLOC,
                            "【列强合纵】" + a.getName() + " 与 " + b.getName() + " 联合组建「" + nb.name + "」（" + TYPE_LABELS.get(nb.type) + "）！");
                    return;
                }
            }
        }
    }

    private static BlocBonusSummary bonusForMember(BlocState b, long cid, int otherMembers) {
        return switch (b.type) {
            case TYPE_DEFENSE -> new BlocBonusSummary(0, 0, 0, 1.2, 0);
            case TYPE_TRADE -> new BlocBonusSummary(1.0, 1.4, 0.6, 0, 0);
            case TYPE_TECH -> new BlocBonusSummary(0, 0, 1.8, 0, 0.8);
            case TYPE_HEGEMONY -> cid == b.leaderCivId
                    ? new BlocBonusSummary(0, 0.8 * otherMembers, 0, 0.8 * otherMembers, 0)
                    : new BlocBonusSummary(0, 0, 0, 1.0, 0);
            default -> BlocBonusSummary.ZERO;
        };
    }

    private void accumulate(Civilization c, String type, double amount) {
        if (amount <= 0.0) return;
        Map<String, Double> map = pointCarry.computeIfAbsent(c.getId(), k -> new LinkedHashMap<>());
        double total = map.getOrDefault(type, 0.0) + amount;
        int whole = (int) Math.floor(total);
        map.put(type, total - whole);
        if (whole > 0) c.addPoints(type, whole);
    }

    private BlocState findBlocOfLocked(long civId) {
        for (BlocState b : blocs) {
            if (b.memberCivIds.contains(civId)) return b;
        }
        return null;
    }

    private long strongestMemberLocked(List<Long> ids) {
        return ids.stream()
                .map(world::findCivilization)
                .filter(c -> c != null && c.getPopulation() > 0)
                .max(Comparator.comparingLong(Civilization::getPopulation))
                .map(Civilization::getId)
                .orElse(ids.get(0));
    }

    private long resolvePlayerCivId(String sessionId) {
        if (playerService != null) return playerService.resolveCivId(sessionId);
        List<Civilization> alive = world.aliveCivilizations();
        return alive.isEmpty() ? 1L : alive.get(0).getId();
    }

    private void emitEvent(int year, EventType type, int rarity, String msg) {
        worldMapper.insertEvent(new GameEvent(year, type, msg, rarity));
    }
}
