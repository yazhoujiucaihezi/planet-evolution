package com.planet.evolution.gameplay;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.GameEvent;

/**
 * 行星安理会（常任理事国五常与一票否决权、多边严厉制裁、维和停火授权、
 * 全球核不扩散 / 强制减排 / 开放天空自由贸易宪章与外交拉票）。
 */
@Service
public class SecurityCouncilService implements GameplayTickHook {

    public static final String RES_SANCTIONS = "GLOBAL_SANCTIONS";
    public static final String RES_PEACEKEEP = "UN_PEACEKEEPING_MANDATE";
    public static final String RES_NPT = "NUCLEAR_NONPROLIFERATION";
    public static final String RES_CARBON = "GLOBAL_CARBON_ACCORD";
    public static final String RES_FREE_TRADE = "OPEN_SKIES_FREE_TRADE";

    private static final int RESOLUTION_COOLDOWN = 4;
    private static final int SANCTION_DURATION = 8;
    private static final int CHARTER_DURATION = 10;
    private static final int LOBBY_DURATION = 6;
    private static final int MAX_HISTORY = 20;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class ActiveSanction {
        public long targetCivId;
        public String targetName = "";
        public long proposerCivId;
        public int yearsLeft = SANCTION_DURATION;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class ActiveCharter {
        public String type = "";
        public String title = "";
        public int yearsLeft = CHARTER_DURATION;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class LobbyPromise {
        public long voterCivId;
        public long beneficiaryCivId;
        public int expireYear;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ResolutionRecord(int year, String type, String title, String proposerName,
            String targetName, int yesVotes, int noVotes, int abstainVotes,
            String vetoedBy, boolean passed, String summary) {}

    public record PermanentMemberView(long civId, String name, int powerScore, boolean isPlayer) {}

    public record CouncilBonusSummary(double foodPerYear, double prodPerYear, double sciPerYear,
            double milPerYear, double culPerYear) {
        public static final CouncilBonusSummary ZERO = new CouncilBonusSummary(0, 0, 0, 0, 0);
    }

    public record CouncilState(boolean ok, long civId, String civName, double treasury,
            boolean playerHasVeto, int cooldownYearsLeft,
            List<PermanentMemberView> permanentMembers,
            List<ActiveCharter> activeCharters,
            List<ActiveSanction> activeSanctions,
            List<ResolutionRecord> history,
            List<GovernanceService.ForeignCivBrief> otherCivs) {}

    public record ActionResult(boolean ok, String message, CouncilState state) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CouncilSnapshot(Map<Long, Integer> lastProposeYearByCiv,
            List<ActiveCharter> charters,
            List<ActiveSanction> sanctions,
            List<LobbyPromise> lobbies,
            List<ResolutionRecord> history) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;

    private final Map<Long, Integer> lastProposeYearByCiv = new LinkedHashMap<>();
    private final List<ActiveCharter> activeCharters = new ArrayList<>();
    private final List<ActiveSanction> activeSanctions = new ArrayList<>();
    private final List<LobbyPromise> lobbies = new ArrayList<>();
    private final List<ResolutionRecord> history = new ArrayList<>();

    @Autowired(required = false) private ObjectProvider<MacroEconomyService> macroProvider;
    @Autowired(required = false) private ObjectProvider<TradeGeoWarService> warProvider;
    private volatile MacroEconomyService directMacro;
    private volatile TradeGeoWarService directWar;

    @Autowired
    public SecurityCouncilService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            @Autowired(required = false) PlayerService playerService) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.playerService = playerService;
    }

    public void setMacroEconomyService(MacroEconomyService s) { this.directMacro = s; }
    public void setTradeGeoWarService(TradeGeoWarService s) { this.directWar = s; }

    private MacroEconomyService macro() {
        return directMacro != null ? directMacro : (macroProvider != null ? macroProvider.getIfAvailable() : null);
    }

    private TradeGeoWarService warSvc() {
        return directWar != null ? directWar : (warProvider != null ? warProvider.getIfAvailable() : null);
    }

    // ==================== 演化与存档钩子 ====================

    @Override
    public String stateKey() {
        return "security_council";
    }

    @Override
    public void onTick(int year) {
        stateLock.withWriteLock(() -> {
            MacroEconomyService m = macro();
            boolean hasCarbon = false;
            boolean hasFreeTrade = false;
            var cit = activeCharters.iterator();
            while (cit.hasNext()) {
                ActiveCharter c = cit.next();
                c.yearsLeft--;
                if (c.yearsLeft <= 0) {
                    cit.remove();
                    continue;
                }
                if (RES_CARBON.equals(c.type)) hasCarbon = true;
                if (RES_FREE_TRADE.equals(c.type)) hasFreeTrade = true;
            }
            if (hasCarbon && world.getPlanet() != null) {
                world.getPlanet().setCarbonLevel(Math.max(200.0, world.getPlanet().getCarbonLevel() - 3.0));
            }
            if (hasFreeTrade && m != null) {
                for (Civilization civ : world.aliveCivilizations()) {
                    m.adjustTreasury(civ.getId(), 6.0);
                }
            }
            var sit = activeSanctions.iterator();
            while (sit.hasNext()) {
                ActiveSanction s = sit.next();
                s.yearsLeft--;
                Civilization tgt = world.findCivilization(s.targetCivId);
                if (s.yearsLeft <= 0 || tgt == null || tgt.getPopulation() <= 0) {
                    sit.remove();
                    continue;
                }
                if (m != null && m.getTreasury(s.targetCivId) >= 10.0) {
                    m.adjustTreasury(s.targetCivId, -10.0);
                }
            }
            lobbies.removeIf(l -> l.expireYear < year);
        });
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            lastProposeYearByCiv.clear();
            activeCharters.clear();
            activeSanctions.clear();
            lobbies.clear();
            history.clear();
        });
    }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> new CouncilSnapshot(
                new LinkedHashMap<>(lastProposeYearByCiv),
                new ArrayList<>(activeCharters),
                new ArrayList<>(activeSanctions),
                new ArrayList<>(lobbies),
                new ArrayList<>(history)));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper mapper) {
        if (node == null || node.isNull()) return;
        try {
            CouncilSnapshot snap = mapper.treeToValue(node, CouncilSnapshot.class);
            stateLock.withWriteLock(() -> {
                lastProposeYearByCiv.clear();
                activeCharters.clear();
                activeSanctions.clear();
                lobbies.clear();
                history.clear();
                if (snap.lastProposeYearByCiv() != null) lastProposeYearByCiv.putAll(snap.lastProposeYearByCiv());
                if (snap.charters() != null) activeCharters.addAll(snap.charters());
                if (snap.sanctions() != null) activeSanctions.addAll(snap.sanctions());
                if (snap.lobbies() != null) lobbies.addAll(snap.lobbies());
                if (snap.history() != null) history.addAll(snap.history());
            });
        } catch (Exception ignored) {
            // 存档兼容
        }
    }

    // ==================== 核心接口 ====================

    public CouncilState getState(String sessionId) {
        return stateLock.withReadLock(() -> buildStateLocked(resolvePlayerCivId(sessionId)));
    }

    public CouncilBonusSummary estimateAnnualBonus(long civId) {
        return stateLock.withReadLock(() -> {
            double food = 0, prod = 0, sci = 0, mil = 0, cul = 0;
            for (ActiveCharter c : activeCharters) {
                if (c.yearsLeft <= 0) continue;
                switch (c.type) {
                    case RES_NPT -> { sci += 0.8; cul += 0.8; }
                    case RES_CARBON -> { food += 0.6; sci += 0.8; }
                    case RES_FREE_TRADE -> { prod += 1.0; cul += 0.8; }
                    default -> {}
                }
            }
            for (ActiveSanction s : activeSanctions) {
                if (s.targetCivId == civId && s.yearsLeft > 0) {
                    prod -= 1.5;
                    break;
                }
            }
            return new CouncilBonusSummary(round2(food), round2(prod), round2(sci), round2(mil), round2(cul));
        });
    }

    public ActionResult lobbyVote(String sessionId, Long targetCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (targetCivId == null || targetCivId == pid) {
                return new ActionResult(false, "请选择有效的安理会拉票对象", buildStateLocked(pid));
            }
            Civilization tgt = world.findCivilization(targetCivId);
            if (tgt == null || tgt.getPopulation() <= 0) {
                return new ActionResult(false, "目标文明不存在或已灭亡", buildStateLocked(pid));
            }
            MacroEconomyService m = macro();
            if (m != null && m.getTreasury(pid) < 30.0) {
                return new ActionResult(false, "外交拉票需要 30 国库储备", buildStateLocked(pid));
            }
            if (m != null) m.adjustTreasury(pid, -30.0);
            int year = world.getYear();
            lobbies.removeIf(l -> l.voterCivId == targetCivId && l.beneficiaryCivId == pid);
            LobbyPromise lp = new LobbyPromise();
            lp.voterCivId = targetCivId;
            lp.beneficiaryCivId = pid;
            lp.expireYear = year + LOBBY_DURATION;
            lobbies.add(lp);
            civ.adjustRelation(targetCivId, 18);
            tgt.adjustRelation(pid, 18);
            String msg = "向「" + tgt.getName() + "」开展外交拉票（-30金）：关系 +18，未来 " + LOBBY_DURATION + " 年安理会表决必投赞成票！";
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult proposeResolution(String sessionId, String rawType, Long targetCivId, String customTitle) {
        String type = normalizeType(rawType);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization proposer = world.findCivilization(pid);
            if (proposer == null || proposer.getPopulation() <= 0) {
                return new ActionResult(false, "找不到存活文明", null);
            }
            int year = world.getYear();
            int last = lastProposeYearByCiv.getOrDefault(pid, -999);
            int cd = Math.max(0, RESOLUTION_COOLDOWN - (year - last));
            if (cd > 0) {
                return new ActionResult(false, "安理会提案冷却中，还需 " + cd + " 年", buildStateLocked(pid));
            }
            boolean needsTarget = RES_SANCTIONS.equals(type) || RES_PEACEKEEP.equals(type);
            Civilization target = null;
            if (needsTarget) {
                if (targetCivId == null || targetCivId == pid) {
                    return new ActionResult(false, "该决议必须指定一个有效他国", buildStateLocked(pid));
                }
                target = world.findCivilization(targetCivId);
                if (target == null || target.getPopulation() <= 0) {
                    return new ActionResult(false, "目标文明不存在或已灭亡", buildStateLocked(pid));
                }
            }

            List<PermanentMemberView> p5 = computeP5Locked(pid);
            int yesVotes = 0, noVotes = 0, abstainVotes = 0;
            String vetoedBy = null;

            for (Civilization voter : world.aliveCivilizations()) {
                long vid = voter.getId();
                if (vid == pid) {
                    yesVotes++;
                    continue;
                }
                boolean lobbied = isLobbiedLocked(vid, pid, year);
                boolean isP5 = p5.stream().anyMatch(pm -> pm.civId() == vid);
                if (RES_SANCTIONS.equals(type) && target != null) {
                    long tid = target.getId();
                    if (vid == tid) {
                        noVotes++;
                        if (isP5 && !lobbied) {
                            vetoedBy = voter.getName();
                        }
                        continue;
                    }
                    if (isP5 && !lobbied && voter.relationTo(tid) >= 35 && voter.relationTo(pid) < 25) {
                        noVotes++;
                        vetoedBy = voter.getName();
                        continue;
                    }
                    if (lobbied) {
                        yesVotes++;
                    } else {
                        double score = voter.relationTo(pid) - voter.relationTo(tid) + (proposer.getCredibility() - 50) * 0.4;
                        if (score >= 5) yesVotes++;
                        else if (score <= -15) noVotes++;
                        else abstainVotes++;
                    }
                } else {
                    if (lobbied) {
                        yesVotes++;
                    } else {
                        double score = 15 + voter.relationTo(pid) * 0.45 + (proposer.getCredibility() - 45) * 0.4;
                        if (score >= 5) yesVotes++;
                        else if (score <= -20) noVotes++;
                        else abstainVotes++;
                    }
                }
            }

            boolean passed = (vetoedBy == null) && (yesVotes > noVotes);
            lastProposeYearByCiv.put(pid, year);
            String title = (customTitle != null && !customTitle.isBlank()) ? customTitle.trim() : typeLabel(type);
            if (title.length() > 30) title = title.substring(0, 30);
            String targetName = target != null ? target.getName() : "全球";

            String summary;
            if (vetoedBy != null) {
                summary = "决议「" + title + "」遭常任理事国「" + vetoedBy + "」一票否决（赞成 " + yesVotes + " / 反对 " + noVotes + " / 弃权 " + abstainVotes + "）。";
            } else if (!passed) {
                summary = "决议「" + title + "」未获通过（赞成 " + yesVotes + " / 反对 " + noVotes + " / 弃权 " + abstainVotes + "）。";
            } else {
                MacroEconomyService m = macro();
                switch (type) {
                    case RES_SANCTIONS -> {
                        final long tid = target.getId();
                        activeSanctions.removeIf(s -> s.targetCivId == tid);
                        ActiveSanction s = new ActiveSanction();
                        s.targetCivId = tid;
                        s.targetName = target.getName();
                        s.proposerCivId = pid;
                        s.yearsLeft = SANCTION_DURATION;
                        activeSanctions.add(s);
                        target.setUnrest(target.getUnrest() + 4);
                        proposer.setPrestige(proposer.getPrestige() + 10);
                    }
                    case RES_PEACEKEEP -> {
                        TradeGeoWarService ws = warSvc();
                        if (ws != null) {
                            for (long[] wp : ws.activeWarPairs()) {
                                if (wp.length >= 2 && (wp[0] == target.getId() || wp[1] == target.getId())) {
                                    ws.ceasefireBetween(wp[0], wp[1]);
                                }
                            }
                        }
                        target.setUnrest(target.getUnrest() - 10);
                        proposer.setCredibility(proposer.getCredibility() + 12);
                        proposer.setPrestige(proposer.getPrestige() + 12);
                    }
                    case RES_NPT -> {
                        upsertCharter(RES_NPT, title);
                        for (Civilization other : world.aliveCivilizations()) {
                            if (other.getId() == pid) continue;
                            proposer.adjustRelation(other.getId(), 6);
                            other.adjustRelation(pid, 6);
                        }
                        proposer.setCredibility(proposer.getCredibility() + 10);
                        proposer.addPoints(Civilization.POINT_SCIENCE, 10);
                    }
                    case RES_CARBON -> {
                        upsertCharter(RES_CARBON, title);
                        Planet p = world.getPlanet();
                        if (p != null) p.setCarbonLevel(Math.max(200.0, p.getCarbonLevel() - 35.0));
                        proposer.setCredibility(proposer.getCredibility() + 10);
                    }
                    default -> {
                        upsertCharter(RES_FREE_TRADE, title);
                        proposer.setPrestige(proposer.getPrestige() + 10);
                        if (m != null) m.adjustTreasury(pid, 35.0);
                    }
                }
                summary = "决议「" + title + "」（" + targetName + "）高票通过（赞成 " + yesVotes + " / 反对 " + noVotes + " / 弃权 " + abstainVotes + "）！";
            }

            history.add(0, new ResolutionRecord(year, type, title, proposer.getName(), targetName,
                    yesVotes, noVotes, abstainVotes, vetoedBy, passed, summary));
            while (history.size() > MAX_HISTORY) history.remove(history.size() - 1);
            emitEvent(year, EventType.PLAYER_COMMAND, 66, "【安理会】" + summary);
            return new ActionResult(passed, summary, buildStateLocked(pid));
        });
    }

    public ActionResult liftSanction(String sessionId, Long targetCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization proposer = world.findCivilization(pid);
            if (proposer == null || proposer.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            if (targetCivId == null) return new ActionResult(false, "缺少目标文明 ID", buildStateLocked(pid));
            ActiveSanction found = null;
            for (ActiveSanction s : activeSanctions) {
                if (s.targetCivId == targetCivId) {
                    found = s;
                    break;
                }
            }
            if (found == null) {
                return new ActionResult(false, "该国当前不在安理会制裁名单中", buildStateLocked(pid));
            }
            boolean isP5 = computeP5Locked(pid).stream().anyMatch(pm -> pm.civId() == pid);
            if (found.proposerCivId != pid && !isP5) {
                return new ActionResult(false, "只有制裁提案国或常任理事国可解除制裁", buildStateLocked(pid));
            }
            activeSanctions.remove(found);
            Civilization tgt = world.findCivilization(targetCivId);
            if (tgt != null && tgt.getPopulation() > 0) {
                proposer.adjustRelation(targetCivId, 12);
                tgt.adjustRelation(pid, 12);
            }
            proposer.setCredibility(proposer.getCredibility() + 6);
            String msg = "已解除对「" + found.targetName + "」的安理会制裁（关系 +12、信誉 +6）。";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 58, "【安理会】" + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    // ==================== 内部工具 ====================

    private void upsertCharter(String type, String title) {
        activeCharters.removeIf(c -> type.equals(c.type));
        ActiveCharter c = new ActiveCharter();
        c.type = type;
        c.title = title;
        c.yearsLeft = CHARTER_DURATION;
        activeCharters.add(c);
    }

    private boolean isLobbiedLocked(long voterId, long beneficiaryId, int year) {
        for (LobbyPromise lp : lobbies) {
            if (lp.voterCivId == voterId && lp.beneficiaryCivId == beneficiaryId && lp.expireYear >= year) {
                return true;
            }
        }
        return false;
    }

    private List<PermanentMemberView> computeP5Locked(long playerId) {
        List<Civilization> alive = new ArrayList<>(world.aliveCivilizations());
        alive.sort(Comparator.comparingInt(SecurityCouncilService::powerScoreOf).reversed()
                .thenComparingLong(Civilization::getId));
        List<PermanentMemberView> out = new ArrayList<>();
        int limit = Math.min(5, alive.size());
        for (int i = 0; i < limit; i++) {
            Civilization c = alive.get(i);
            out.add(new PermanentMemberView(c.getId(), c.getName(), powerScoreOf(c), c.getId() == playerId));
        }
        return out;
    }

    private static int powerScoreOf(Civilization civ) {
        return (int) (civ.getPopulation() / 10000.0 + civ.getTechLevel() / 100.0
                + civ.getTerritory().size() * 8.0 + civ.getPrestige() * 0.6
                + civ.getPoints(Civilization.POINT_MILITARY) * 0.5);
    }

    private CouncilState buildStateLocked(long pid) {
        Civilization civ = world.findCivilization(pid);
        if (civ == null || civ.getPopulation() <= 0) {
            return new CouncilState(false, -1L, "", 0, false, 0,
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }
        MacroEconomyService m = macro();
        double treasury = m != null ? m.getTreasury(pid) : 120.0;
        List<PermanentMemberView> p5 = computeP5Locked(pid);
        boolean hasVeto = p5.stream().anyMatch(PermanentMemberView::isPlayer);
        int cd = Math.max(0, RESOLUTION_COOLDOWN - (world.getYear() - lastProposeYearByCiv.getOrDefault(pid, -999)));
        List<GovernanceService.ForeignCivBrief> others = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() == pid) continue;
            others.add(new GovernanceService.ForeignCivBrief(c.getId(), c.getName(),
                    civ.relationTo(c.getId()), civ.isAlliedWith(c.getId()), c.getTerritory().size()));
        }
        return new CouncilState(true, pid, civ.getName(), round2(treasury), hasVeto, cd,
                p5, new ArrayList<>(activeCharters), new ArrayList<>(activeSanctions),
                new ArrayList<>(history), others);
    }

    public static String normalizeType(String raw) {
        String s = raw == null ? "" : raw.trim().toUpperCase();
        return switch (s) {
            case RES_SANCTIONS, "SANCTIONS" -> RES_SANCTIONS;
            case RES_PEACEKEEP, "PEACEKEEPING" -> RES_PEACEKEEP;
            case RES_NPT, "NPT" -> RES_NPT;
            case RES_CARBON, "CARBON" -> RES_CARBON;
            default -> RES_FREE_TRADE;
        };
    }

    public static String typeLabel(String type) {
        return switch (normalizeType(type)) {
            case RES_SANCTIONS -> "安理会多边严厉制裁";
            case RES_PEACEKEEP -> "维和与强制停火授权";
            case RES_NPT -> "全球核不扩散条约";
            case RES_CARBON -> "全球强制减排公约";
            default -> "开放天空自由贸易宪章";
        };
    }

    private long resolvePlayerCivId(String sessionId) {
        if (playerService != null) return playerService.resolveCivId(sessionId);
        List<Civilization> alive = world.aliveCivilizations();
        return alive.isEmpty() ? 1L : alive.get(0).getId();
    }

    private void emitEvent(int year, EventType type, int rarity, String msg) {
        worldMapper.insertEvent(new GameEvent(year, type, msg, rarity));
    }

    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
