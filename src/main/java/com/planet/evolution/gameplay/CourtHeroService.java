package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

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

/** Wave 2 朝堂与伟人系统：四大政体与四臣议政(#8)、活人伟人/名将/总督(#9)。 */
@Service
public class CourtHeroService implements GameplayTickHook {

    private static final int RARITY_COURT = 55;
    private static final int RARITY_HERO = 60;
    private static final int MAX_ALIVE_HEROES_PER_CIV = 6;
    private static final int MAX_COUP_LOG = 12;
    private static final int RECRUIT_COST = 15;
    private static final int COUP_LOYALTY_THRESHOLD = 15;

    public record RegimeInfo(String code, String label, String desc,
            double foodBonus, double prodBonus, double scienceBonus, double cultureBonus, int unrestDelta) {}

    public static final List<RegimeInfo> REGIMES = List.of(
            new RegimeInfo("AUTOCRACY", "君主专制", "集权高效，军事与工业强势，但民怨更易累积", 0.0, 1.0, 0.0, 0.2, 1),
            new RegimeInfo("THREE_DEPARTMENTS", "三省六部", "文武制衡，粮食与政务稳健，社会安定", 0.8, 0.5, 0.4, 0.4, -1),
            new RegimeInfo("REPUBLIC", "议会共和", "崇尚学术与自由，科研文化显著领先，工业温和", 0.3, 0.3, 1.0, 0.9, -1),
            new RegimeInfo("THEOCRACY", "神权政治", "信仰凝聚人心，文化与粮食加成突出，科研略缓", 0.7, 0.3, -0.2, 1.1, -2)
    );
    private static final Map<String, RegimeInfo> REGIME_BY_CODE;
    static {
        Map<String, RegimeInfo> m = new LinkedHashMap<>();
        for (RegimeInfo r : REGIMES) m.put(r.code(), r);
        REGIME_BY_CODE = Map.copyOf(m);
    }

    private static final List<String> MINISTER_ROLES = List.of("GENERAL", "CHANCELLOR", "SCHOLAR", "MERCHANT");
    private static final Map<String, String> ROLE_LABELS = Map.of(
            "GENERAL", "武将", "CHANCELLOR", "文官", "SCHOLAR", "学者", "MERCHANT", "商部",
            "SCIENTIST", "科学家", "GOVERNOR", "总督", "ENVOY", "特使"
    );
    private static final Map<String, String[]> MINISTER_NAMES = Map.of(
            "GENERAL", new String[] {"霍去病", "岳飞", "汉尼拔", "苏沃洛夫", "蒙恬", "铁木真"},
            "CHANCELLOR", new String[] {"房玄龄", "张居正", "西塞罗", "黎塞留", "诸葛亮", "王安石"},
            "SCHOLAR", new String[] {"祖冲之", "阿基米德", "沈括", "伽利略", "张衡", "欧几里得"},
            "MERCHANT", new String[] {"陶朱公", "沈万三", "美第奇", "郑和", "桑弘羊", "麦哲伦"}
    );
    private static final Map<String, String[]> HERO_NAMES = Map.of(
            "GENERAL", new String[] {"白起", "韩信", "亚历山大", "卫青", "戚继光", "拿破仑"},
            "SCIENTIST", new String[] {"墨子", "蔡伦", "毕昇", "达芬奇", "牛顿", "郭守敬"},
            "GOVERNOR", new String[] {"李冰", "杜诗", "范仲淹", "奥古斯都", "王景", "西门豹"},
            "ENVOY", new String[] {"张骞", "班超", "马可波罗", "晏婴", "玄奘", "富兰克林"}
    );
    private static final Map<String, String> HERO_TRAITS = Map.of(
            "GENERAL", "善于列阵强攻，提升军力与边防威慑",
            "SCIENTIST", "格物致知，每年稳步推进科技积累",
            "GOVERNOR", "勤政安民，提升粮产并抚平地方民怨",
            "ENVOY", "纵横捭阖，善修邻邦之好与文化交流"
    );

    public record Minister(String role, String roleLabel, String name, String stance, int loyalty, String status) {}
    public record CabinetProposal(String id, long civId, String ministerRole, String ministerName,
            String title, String summary, Map<String, Integer> effects, String rivalRole, int year) {}
    public record Hero(String id, long ownerCivId, String name, String role, String roleLabel, String traits,
            int birthYear, int lifespan, boolean alive, int loyalty,
            Integer assignedRegionId, String assignedRegionName,
            Long assignedCivId, String assignedCivName, String biography) {}

    public record CourtState(boolean ok, long playerCivId, String regime, String regimeLabel, String regimeDesc,
            List<RegimeInfo> regimes, List<Minister> ministers, List<CabinetProposal> proposals, List<String> coupLog) {}
    public record RegimeResult(boolean ok, String regime, String message) {}
    public record AdoptResult(boolean ok, boolean coupTriggered, String message, CabinetProposal proposal,
            List<Minister> ministers) {}
    public record HeroesState(boolean ok, long playerCivId, List<Hero> heroes) {}
    public record RecruitResult(boolean ok, Hero hero, String message) {}
    public record AssignResult(boolean ok, Hero hero, String message) {}

    private static final class MinisterState {
        final String role, name, stance;
        int loyalty;
        String status;
        MinisterState(String role, String name, String stance, int loyalty, String status) {
            this.role = role; this.name = name; this.stance = stance; this.loyalty = loyalty; this.status = status;
        }
        Minister toView() {
            return new Minister(role, ROLE_LABELS.getOrDefault(role, role), name, stance, loyalty, status);
        }
    }

    private static final class HeroState {
        final String id, name, role, traits;
        final long ownerCivId;
        final int birthYear, lifespan;
        boolean alive = true;
        int loyalty = 75;
        Integer assignedRegionId;
        Long assignedCivId;
        String biography;
        HeroState(String id, long ownerCivId, String name, String role, String traits,
                int birthYear, int lifespan, String biography) {
            this.id = id; this.ownerCivId = ownerCivId; this.name = name; this.role = role;
            this.traits = traits; this.birthYear = birthYear; this.lifespan = lifespan; this.biography = biography;
        }
        Hero toView(World world) {
            String rName = null;
            if (assignedRegionId != null) {
                Region r = world.getRegionMap().get(assignedRegionId);
                if (r != null) rName = r.getName();
            }
            String cName = null;
            if (assignedCivId != null) {
                Civilization c = world.findCivilization(assignedCivId);
                if (c != null) cName = c.getName();
            }
            return new Hero(id, ownerCivId, name, role, ROLE_LABELS.getOrDefault(role, role), traits,
                    birthYear, lifespan, alive, loyalty, assignedRegionId, rName, assignedCivId, cName, biography);
        }
    }

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final EvolutionEngine engine;
    private final PlayerService playerService;
    private final AiNarrator aiNarrator;
    private final ObjectMapper mapper = new ObjectMapper();

    private final Map<Long, String> regimes = new ConcurrentHashMap<>();
    private final Map<Long, List<MinisterState>> ministersByCiv = new ConcurrentHashMap<>();
    private final Map<Long, List<CabinetProposal>> proposalsByCiv = new ConcurrentHashMap<>();
    private final List<String> coupLog = new ArrayList<>();
    private final List<HeroState> heroes = new ArrayList<>();
    private int heroSeq = 1;

    @Autowired
    public CourtHeroService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            EvolutionEngine engine, @Autowired(required = false) PlayerService playerService,
            @Autowired(required = false) AiNarrator aiNarrator) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.engine = engine;
        this.playerService = playerService;
        this.aiNarrator = aiNarrator;
    }

    /** onTick 在 EvolutionEngine 写锁内调用，保持纯内存确定性计算（绝不发起阻塞 HTTP）。 */
    @Override
    public void onTick(int year) {
        for (Civilization civ : world.aliveCivilizations()) {
            long cid = civ.getId();
            RegimeInfo regime = REGIME_BY_CODE.getOrDefault(regimes.getOrDefault(cid, "THREE_DEPARTMENTS"), REGIME_BY_CODE.get("THREE_DEPARTMENTS"));
            if (regime.foodBonus() > 0) civ.accumulatePoints(Civilization.POINT_FOOD, regime.foodBonus() * 0.4);
            if (regime.prodBonus() > 0) civ.accumulatePoints(Civilization.POINT_PRODUCTION, regime.prodBonus() * 0.4);
            if (regime.scienceBonus() > 0) civ.accumulatePoints(Civilization.POINT_SCIENCE, regime.scienceBonus() * 0.4);
            if (regime.cultureBonus() > 0) civ.accumulatePoints(Civilization.POINT_CULTURE, regime.cultureBonus() * 0.4);
            if (year > 0 && year % 5 == 0 && regime.unrestDelta() != 0) civ.addUnrest(regime.unrestDelta());

            ensureMinisters(cid);
            if (year > 0 && year % 10 == 0) {
                proposalsByCiv.put(cid, buildConflictingProposals(cid, year));
            }
            if (year > 0 && year % 25 == 0 && countAliveHeroes(cid) < MAX_ALIVE_HEROES_PER_CIV) {
                spawnHeroInternal(cid, pickHeroRole(cid, year), year, null, null, null);
            }
        }
        tickHeroes(year);
    }

    private void tickHeroes(int year) {
        for (HeroState h : heroes) {
            if (!h.alive) continue;
            Civilization owner = world.findCivilization(h.ownerCivId);
            if (owner == null || owner.getPopulation() <= 0) {
                h.alive = false;
                h.biography = h.biography + "（" + year + "年随故国一同湮灭）";
                continue;
            }
            if (year - h.birthYear >= h.lifespan) {
                h.alive = false;
                h.biography = h.biography + "（享年 " + h.lifespan + " 岁，于 " + year + " 年善终，青史留名）";
                boolean isPlayer = playerService == null ? (h.ownerCivId == 1L) : playerService.getControlledCivIds().contains((int) h.ownerCivId);
                emitEvent(year, EventType.PLAYER_COMMAND, isPlayer ? RARITY_HERO : 35,
                        owner.getName() + " " + ROLE_LABELS.getOrDefault(h.role, h.role) + "「" + h.name + "」陨落，享年 " + h.lifespan + " 岁。",
                        h.assignedRegionId);
                continue;
            }
            if (h.assignedRegionId == null && h.assignedCivId == null) continue;
            switch (h.role) {
                case "GENERAL" -> owner.accumulatePoints(Civilization.POINT_MILITARY, 0.8);
                case "SCIENTIST" -> owner.accumulatePoints(Civilization.POINT_SCIENCE, 0.8);
                case "GOVERNOR" -> {
                    owner.accumulatePoints(Civilization.POINT_FOOD, 0.8);
                    owner.accumulatePoints(Civilization.POINT_PRODUCTION, 0.5);
                    if (year > 0 && year % 5 == 0) owner.addUnrest(-1);
                }
                case "ENVOY" -> {
                    owner.accumulatePoints(Civilization.POINT_CULTURE, 0.6);
                    if (h.assignedCivId != null && year > 0 && year % 5 == 0) {
                        Civilization target = world.findCivilization(h.assignedCivId);
                        if (target != null && target.getPopulation() > 0) {
                            owner.adjustRelation(target.getId(), 1);
                            target.adjustRelation(owner.getId(), 1);
                        }
                    }
                }
                default -> {}
            }
        }
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            regimes.clear();
            ministersByCiv.clear();
            proposalsByCiv.clear();
            coupLog.clear();
            heroes.clear();
            heroSeq = 1;
        });
    }

    // ==================== 战斗联动 Hooks ====================

    /** 有存活名将返回 1.15；名将已指派至区域返回 1.20；否则 1.0。 */
    public double generalAttackMultiplier(long civId) {
        return stateLock.withReadLock(() -> {
            double mult = 1.0;
            for (HeroState h : heroes) {
                if (!h.alive || h.ownerCivId != civId || !"GENERAL".equals(h.role)) continue;
                mult = Math.max(mult, h.assignedRegionId != null ? 1.20 : 1.15);
            }
            return mult;
        });
    }

    /** 有存活总督指派到指定区域时提供 +15 防御加成。 */
    public int governorDefenseBonus(int regionId) {
        return stateLock.withReadLock(() -> {
            for (HeroState h : heroes) {
                if (h.alive && "GOVERNOR".equals(h.role) && Integer.valueOf(regionId).equals(h.assignedRegionId)) {
                    return 15;
                }
            }
            return 0;
        });
    }

    // ==================== 存档持久化 ====================

    public record MinisterSnap(String role, String name, String stance, int loyalty, String status) {}
    public record HeroSnap(String id, long ownerCivId, String name, String role, String traits,
            int birthYear, int lifespan, boolean alive, int loyalty,
            Integer assignedRegionId, Long assignedCivId, String biography) {}
    public record CourtHeroesSnapshot(Map<Long, String> regimes, Map<Long, List<MinisterSnap>> ministers,
            Map<Long, List<CabinetProposal>> proposals, List<String> coupLog,
            List<HeroSnap> heroes, int heroSeq) {}

    @Override
    public String stateKey() { return "court_heroes"; }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> {
            Map<Long, List<MinisterSnap>> ms = new LinkedHashMap<>();
            ministersByCiv.forEach((cid, list) -> ms.put(cid, list.stream()
                    .map(m -> new MinisterSnap(m.role, m.name, m.stance, m.loyalty, m.status)).toList()));
            Map<Long, List<CabinetProposal>> ps = new LinkedHashMap<>();
            proposalsByCiv.forEach((cid, list) -> ps.put(cid, new ArrayList<>(list)));
            List<HeroSnap> hs = heroes.stream()
                    .map(h -> new HeroSnap(h.id, h.ownerCivId, h.name, h.role, h.traits,
                            h.birthYear, h.lifespan, h.alive, h.loyalty,
                            h.assignedRegionId, h.assignedCivId, h.biography))
                    .toList();
            return new CourtHeroesSnapshot(new LinkedHashMap<>(regimes), ms, ps,
                    new ArrayList<>(coupLog), hs, heroSeq);
        });
    }

    @Override
    public void importState(JsonNode node, ObjectMapper om) {
        CourtHeroesSnapshot snap;
        try { snap = om.treeToValue(node, CourtHeroesSnapshot.class); }
        catch (Exception e) { throw new IllegalStateException("恢复朝堂伟人存档失败", e); }
        if (snap == null) return;
        stateLock.withWriteLock(() -> {
            if (snap.regimes() != null) regimes.putAll(snap.regimes());
            if (snap.ministers() != null) snap.ministers().forEach((cid, list) -> {
                if (cid == null || list == null) return;
                List<MinisterState> restored = new ArrayList<>();
                for (MinisterSnap m : list) {
                    if (m != null) restored.add(new MinisterState(m.role(), m.name(), m.stance(), m.loyalty(), m.status()));
                }
                ministersByCiv.put(cid, restored);
            });
            if (snap.proposals() != null) snap.proposals().forEach((cid, list) -> {
                if (cid != null && list != null) proposalsByCiv.put(cid, new ArrayList<>(list));
            });
            if (snap.coupLog() != null) coupLog.addAll(snap.coupLog());
            if (snap.heroes() != null) {
                for (HeroSnap h : snap.heroes()) {
                    if (h == null) continue;
                    HeroState hs = new HeroState(h.id(), h.ownerCivId(), h.name(), h.role(),
                            h.traits(), h.birthYear(), h.lifespan(), h.biography());
                    hs.alive = h.alive();
                    hs.loyalty = h.loyalty();
                    hs.assignedRegionId = h.assignedRegionId();
                    hs.assignedCivId = h.assignedCivId();
                    heroes.add(hs);
                }
            }
            heroSeq = Math.max(1, snap.heroSeq());
        });
    }

    // ==================== #8 朝堂内阁接口 ====================

    public CourtState getCourt(String sessionId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            String rCode = regimes.computeIfAbsent(pid, k -> "THREE_DEPARTMENTS");
            RegimeInfo info = REGIME_BY_CODE.getOrDefault(rCode, REGIME_BY_CODE.get("THREE_DEPARTMENTS"));
            List<MinisterState> ms = ensureMinisters(pid);
            List<CabinetProposal> ps = proposalsByCiv.computeIfAbsent(pid,
                    k -> buildConflictingProposals(pid, world.getYear()));
            return new CourtState(true, pid, info.code(), info.label(), info.desc(), REGIMES,
                    ms.stream().map(MinisterState::toView).toList(), List.copyOf(ps), List.copyOf(coupLog));
        });
    }

    public RegimeResult setRegime(String sessionId, String regimeCode) {
        String code = regimeCode == null ? "" : regimeCode.trim().toUpperCase();
        RegimeInfo info = REGIME_BY_CODE.get(code);
        if (info == null) return new RegimeResult(false, "", "未知政体类型，可选 AUTOCRACY/THREE_DEPARTMENTS/REPUBLIC/THEOCRACY");
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new RegimeResult(false, "", "找不到你控制的存活文明");
            regimes.put(pid, info.code());
            ensureMinisters(pid);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_COURT,
                    civ.getName() + " 改制推行「" + info.label() + "」：" + info.desc(), firstRegion(civ));
            return new RegimeResult(true, info.code(), "已切换至「" + info.label() + "」：" + info.desc());
        });
    }

    public AdoptResult adoptProposal(String sessionId, String proposalId) {
        if (proposalId == null || proposalId.isBlank()) {
            return new AdoptResult(false, false, "提案 ID 不能为空", null, List.of());
        }
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new AdoptResult(false, false, "找不到存活文明", null, List.of());
            List<CabinetProposal> list = proposalsByCiv.getOrDefault(pid, List.of());
            CabinetProposal picked = list.stream().filter(p -> p.id().equals(proposalId)).findFirst().orElse(null);
            if (picked == null) return new AdoptResult(false, false, "未找到对应提案或本轮已议决", null, List.of());

            for (Map.Entry<String, Integer> e : picked.effects().entrySet()) {
                String k = e.getKey();
                int v = e.getValue();
                if ("unrest".equals(k)) civ.addUnrest(v);
                else if (Civilization.isPointType(k)) civ.addPoints(k, v);
            }
            List<MinisterState> ms = ensureMinisters(pid);
            boolean coup = false;
            StringBuilder msg = new StringBuilder("已采纳「" + picked.title() + "」（" + picked.ministerName() + "忠诚 +12）");
            for (MinisterState m : ms) {
                if (m.role.equals(picked.ministerRole())) {
                    m.loyalty = clamp(m.loyalty + 12, 0, 100);
                    m.status = "得势";
                } else if (m.role.equals(picked.rivalRole())) {
                    m.loyalty = clamp(m.loyalty - 10, 0, 100);
                    m.status = m.loyalty < 35 ? "心怀不满" : "观望";
                    if (m.loyalty < COUP_LOYALTY_THRESHOLD) {
                        coup = true;
                        civ.addUnrest(15);
                        String note = world.getYear() + "年 " + civ.getName() + " " + ROLE_LABELS.getOrDefault(m.role, m.role)
                                + "「" + m.name + "」忠诚跌破 " + COUP_LOYALTY_THRESHOLD + "，发动朝堂政变/拂袖出走（民怨 +15）！";
                        m.status = "政变/出走";
                        m.loyalty = 40;
                        recordCoup(note);
                        emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_COURT + 10, note, firstRegion(civ));
                        msg.append("；警告：").append(note);
                    }
                }
            }
            proposalsByCiv.put(pid, new ArrayList<>());
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_COURT,
                    civ.getName() + " 朝堂采纳提案「" + picked.title() + "」", firstRegion(civ));
            return new AdoptResult(true, coup, msg.toString(), picked, ms.stream().map(MinisterState::toView).toList());
        });
    }

    // ==================== #9 活人伟人接口 ====================

    public HeroesState getHeroes(String sessionId) {
        return stateLock.withReadLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            List<Hero> list = heroes.stream()
                    .filter(h -> h.ownerCivId == pid)
                    .map(h -> h.toView(world))
                    .toList();
            return new HeroesState(true, pid, list);
        });
    }

    public RecruitResult recruitHero(String sessionId, String roleHint) {
        String role = normalizeHeroRole(roleHint);
        // 在锁外可选调用 AI 丰富伟人传记，无 Key 则走本地高质量兜底
        String aiName = null, aiTraits = null, aiBio = null;
        if (aiNarrator != null) {
            long checkCiv = stateLock.withReadLock(() -> resolvePlayerCivId(sessionId));
            String civName = stateLock.withReadLock(() -> {
                Civilization c = world.findCivilization(checkCiv);
                return c == null ? "本国" : c.getName();
            });
            String raw = aiNarrator.narrate(
                    "你是历史策略游戏叙事官，只输出 JSON：{\"name\":\"中文人名\",\"traits\":\"15字内特质\",\"biography\":\"30字内出身传记\"}。",
                    "文明：" + civName + "；招募伟人身份：" + ROLE_LABELS.getOrDefault(role, role),
                    AiNarrator.ModelTier.FAST, true);
            JsonNode node = parseJson(raw);
            if (node != null) {
                aiName = textOrNull(node, "name");
                aiTraits = textOrNull(node, "traits");
                aiBio = textOrNull(node, "biography");
            }
        }
        final String fName = aiName, fTraits = aiTraits, fBio = aiBio;
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new RecruitResult(false, null, "找不到存活文明");
            if (countAliveHeroes(pid) >= MAX_ALIVE_HEROES_PER_CIV) {
                return new RecruitResult(false, null, "在世伟人已达上限（" + MAX_ALIVE_HEROES_PER_CIV + " 位）");
            }
            String costType = pickRecruitCostType(civ, role);
            if (costType == null) {
                return new RecruitResult(false, null, "招募伟人需要至少 " + RECRUIT_COST + " 文化或科技点");
            }
            civ.addPoints(costType, -RECRUIT_COST);
            HeroState h = spawnHeroInternal(pid, role, world.getYear(), fName, fTraits, fBio);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_HERO,
                    civ.getName() + " 延揽" + ROLE_LABELS.getOrDefault(role, role) + "「" + h.name + "」出仕！", firstRegion(civ));
            return new RecruitResult(true, h.toView(world),
                    "已耗费 " + RECRUIT_COST + Civilization.pointLabel(costType) + "点招募「" + h.name + "」");
        });
    }

    public AssignResult assignHero(String sessionId, String heroId, Integer regionId, Long targetCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            HeroState h = heroes.stream().filter(x -> x.id.equals(heroId) && x.ownerCivId == pid).findFirst().orElse(null);
            if (h == null) return new AssignResult(false, null, "未找到该伟人");
            if (!h.alive) return new AssignResult(false, h.toView(world), "该伟人已陨落，无法派驻");
            if (regionId != null) {
                Region r = world.getRegionMap().get(regionId);
                if (r == null) return new AssignResult(false, h.toView(world), "目标区域不存在");
                if (r.getOwnerCivId() != (int) pid) return new AssignResult(false, h.toView(world), "只能将伟人派驻到己方领土");
                h.assignedRegionId = regionId;
            }
            if (targetCivId != null) {
                Civilization tc = world.findCivilization(targetCivId);
                if (tc == null || tc.getPopulation() <= 0) return new AssignResult(false, h.toView(world), "目标文明无效");
                h.assignedCivId = targetCivId;
            }
            if (regionId == null && targetCivId == null) {
                h.assignedRegionId = null;
                h.assignedCivId = null;
            }
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_HERO,
                    "伟人「" + h.name + "」已奉命赴任。", h.assignedRegionId);
            return new AssignResult(true, h.toView(world), "「" + h.name + "」派驻成功，将按年度提供加成");
        });
    }

    /** 仅供测试或调试读取/压低某角色忠诚度（包内可见）。 */
    void adjustMinisterLoyaltyForTest(long civId, String role, int value) {
        stateLock.withWriteLock(() -> {
            for (MinisterState m : ensureMinisters(civId)) {
                if (m.role.equals(role)) m.loyalty = clamp(value, 0, 100);
            }
        });
    }

    // ==================== 内部工具 ====================

    private List<MinisterState> ensureMinisters(long civId) {
        return ministersByCiv.computeIfAbsent(civId, cid -> {
            List<MinisterState> list = new ArrayList<>(4);
            String[] stances = {"主战扩军", "务实重农", "格物兴学", "通商富国"};
            for (int i = 0; i < MINISTER_ROLES.size(); i++) {
                String role = MINISTER_ROLES.get(i);
                String[] pool = MINISTER_NAMES.get(role);
                String name = pool[(int) ((Math.abs(cid) + i) % pool.length)];
                list.add(new MinisterState(role, name, stances[i], 62 + i * 2, "履职"));
            }
            return list;
        });
    }

    private List<CabinetProposal> buildConflictingProposals(long civId, int year) {
        List<MinisterState> ms = ensureMinisters(civId);
        MinisterState gen = ms.get(0), chan = ms.get(1), sch = ms.get(2);
        List<CabinetProposal> list = new ArrayList<>();
        list.add(new CabinetProposal(UUID.randomUUID().toString().substring(0, 8), civId,
                gen.role, gen.name, "扩编边军整饬武备",
                "增发军饷强化边境防线，震慑邻邦；文官忧心耗竭粮秣。",
                Map.of(Civilization.POINT_MILITARY, 12, Civilization.POINT_FOOD, -4, "unrest", 2),
                chan.role, year));
        list.add(new CabinetProposal(UUID.randomUUID().toString().substring(0, 8), civId,
                chan.role, chan.name, "减税兴农休养生息",
                "减免徭役并兴修水利以安抚民生；武将恐边备松弛。",
                Map.of(Civilization.POINT_FOOD, 12, Civilization.POINT_PRODUCTION, 4, "unrest", -5),
                gen.role, year));
        list.add(new CabinetProposal(UUID.randomUUID().toString().substring(0, 8), civId,
                sch.role, sch.name, "设太学译书启迪民智",
                "广招贤才汇编典籍以加速科技文化；商部提醒短期财政吃紧。",
                Map.of(Civilization.POINT_SCIENCE, 10, Civilization.POINT_CULTURE, 6, Civilization.POINT_PRODUCTION, -4),
                "MERCHANT", year));
        return list;
    }

    private HeroState spawnHeroInternal(long civId, String role, int year, String name, String traits, String bio) {
        String[] pool = HERO_NAMES.getOrDefault(role, HERO_NAMES.get("GOVERNOR"));
        String finalName = (name != null && !name.isBlank()) ? name : pool[(heroSeq + (int) Math.abs(civId)) % pool.length];
        String finalTraits = (traits != null && !traits.isBlank()) ? traits : HERO_TRAITS.getOrDefault(role, "才干卓著");
        String finalBio = (bio != null && !bio.isBlank()) ? bio : (year + "年应运而生，担任" + ROLE_LABELS.getOrDefault(role, role) + "辅佐朝政。");
        int lifespan = 45 + (int) ((heroSeq * 7L + civId * 5L) % 25);
        HeroState h = new HeroState("H" + (heroSeq++), civId, finalName, role, finalTraits, year, lifespan, finalBio);
        heroes.add(h);
        return h;
    }

    private String pickHeroRole(long civId, int year) {
        String[] roles = {"GENERAL", "SCIENTIST", "GOVERNOR", "ENVOY"};
        return roles[(int) (Math.abs(civId + year / 25) % roles.length)];
    }

    private String normalizeHeroRole(String raw) {
        if (raw == null || raw.isBlank()) return "GOVERNOR";
        return switch (raw.trim().toUpperCase()) {
            case "GENERAL", "SCIENTIST", "GOVERNOR", "ENVOY" -> raw.trim().toUpperCase();
            default -> "GOVERNOR";
        };
    }

    private String pickRecruitCostType(Civilization civ, String role) {
        String first = "SCIENTIST".equals(role) ? Civilization.POINT_SCIENCE : Civilization.POINT_CULTURE;
        String second = Civilization.POINT_SCIENCE.equals(first) ? Civilization.POINT_CULTURE : Civilization.POINT_SCIENCE;
        if (civ.getPoints(first) >= RECRUIT_COST) return first;
        if (civ.getPoints(second) >= RECRUIT_COST) return second;
        return null;
    }

    private int countAliveHeroes(long civId) {
        int n = 0;
        for (HeroState h : heroes) if (h.ownerCivId == civId && h.alive) n++;
        return n;
    }

    private void recordCoup(String note) {
        coupLog.add(0, note);
        while (coupLog.size() > MAX_COUP_LOG) coupLog.remove(coupLog.size() - 1);
    }

    private long resolvePlayerCivId(String sessionId) {
        if (playerService != null) return playerService.resolveCivId(sessionId);
        List<Civilization> alive = world.aliveCivilizations();
        return alive.isEmpty() ? 1L : alive.get(0).getId();
    }

    private Integer firstRegion(Civilization civ) {
        return civ.getTerritory().isEmpty() ? null : civ.getTerritory().get(0);
    }

    private void emitEvent(int year, EventType type, int rarity, String message, Integer regionId) {
        worldMapper.insertEvent(new GameEvent(year, type, message, rarity));
    }

    private JsonNode parseJson(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            String extracted = AiNarrator.extractJson(raw);
            return mapper.readTree(extracted == null ? raw : extracted);
        } catch (Exception ignored) {
            return null;
        }
    }

    private String textOrNull(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) return null;
        String v = node.get(field).asText("").trim();
        return v.isEmpty() ? null : v;
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
