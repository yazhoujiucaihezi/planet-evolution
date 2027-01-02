package com.planet.evolution.gameplay;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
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
import com.planet.evolution.service.AiConfigService;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.EvolutionEngine;
import com.planet.evolution.simulation.GameEvent;

/** Wave 4 收官系统：时光机回放(#17)、帝国公报与通史导出(#18)、世界议会(#19)、LLM 观战竞技场(#20)。 */
@Service
public class ChronicleCouncilArenaService implements GameplayTickHook {

    private static final int MAX_TIMELINE_FRAMES = 200;
    private static final int MAX_NEWSPAPERS = 30;
    private static final int LOBBY_COST = 10;
    private static final int COUNCIL_PASS_DIPLOMACY_POINTS = 25;
    private static final int RARITY_COUNCIL = 65;

    // ==================== #17 时光机 ====================
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record TimelineFrame(int year, String era, Map<Integer, Integer> regionOwners,
            int aliveCivs, long totalPop, double globalTemp, double carbonLevel, int avgTech) {
        public TimelineFrame(int year, String era, Map<Integer, Integer> regionOwners,
                int aliveCivs, long totalPop) {
            this(year, era, regionOwners, aliveCivs, totalPop, 15.0, 280.0, 0);
        }
    }
    public record TimelineState(boolean ok, List<TimelineFrame> frames) {}

    // ==================== #18 帝国公报与通史 ====================
    public record CivRank(long id, String name, long population, int techLevel, int regions) {}
    public record Newspaper(int issueNo, int year, String era, String headline, String leadStory,
            List<CivRank> topCivs, String quote, String satire) {}
    public record NewspaperState(boolean ok, Newspaper newspaper, List<Newspaper> issues) {}

    // ==================== #19 世界议会 ====================
    public record ResolutionDef(String code, String title, String description) {}
    public static final List<ResolutionDef> RESOLUTION_CATALOG = List.of(
            new ResolutionDef("NUCLEAR_NON_PROLIFERATION", "核不扩散条约", "约束大国核武研发，维护星球战略平衡，提议方获威望 +10。"),
            new ResolutionDef("FREE_TRADE", "全球自由贸易", "削减关税壁垒，全体存活文明工业与文化点 +5。"),
            new ResolutionDef("SANCTION_HEGEMON", "联合制裁霸权国", "对指定强权实施经济封锁：目标民怨 +8、工业 -8。"),
            new ResolutionDef("CLIMATE_ACCORD", "星球气候协定", "联合治理环境与农业，全体存活文明粮食点 +5。")
    );
    private static final Map<String, ResolutionDef> RES_DEF_MAP;
    static {
        Map<String, ResolutionDef> m = new LinkedHashMap<>();
        for (ResolutionDef d : RESOLUTION_CATALOG) m.put(d.code(), d);
        RES_DEF_MAP = Map.copyOf(m);
    }

    public record Resolution(String id, String code, String title, String description,
            long proposerCivId, Long targetCivId, String targetName,
            int yesVotes, int noVotes, String status, int proposedYear, Map<Long, Boolean> aiVotes) {}
    public record ActivePolicy(String code, String title, String targetName, int passedYear) {}
    public record CouncilState(boolean ok, long playerCivId, List<ResolutionDef> catalog,
            List<Resolution> resolutions, List<ActivePolicy> activePolicies) {}
    public record CouncilResult(boolean ok, Resolution resolution, String message) {}

    // ==================== #20 LLM 观战竞技场 ====================
    public record ArenaBinding(long civId, String civName, String provider, String model) {}
    public record ArenaRow(long civId, String civName, String provider, String model,
            long population, int techLevel, int regions, long score) {}
    public record ArenaState(boolean ok, boolean spectateMode,
            List<AiConfigService.ProviderPreset> presets, List<ArenaBinding> bindings,
            List<ArenaRow> leaderboard) {}
    public record ArenaActionResult(boolean ok, ArenaState arena, String message) {}

    private static final class ResolutionState {
        final String id, code, title, description;
        final long proposerCivId;
        final Long targetCivId;
        final String targetName;
        final int proposedYear;
        final Map<Long, Boolean> aiVotes = new LinkedHashMap<>();
        String status = "ACTIVE";
        ResolutionState(String id, String code, String title, String description,
                long proposerCivId, Long targetCivId, String targetName, int proposedYear) {
            this.id = id; this.code = code; this.title = title; this.description = description;
            this.proposerCivId = proposerCivId; this.targetCivId = targetCivId;
            this.targetName = targetName; this.proposedYear = proposedYear;
        }
        int countVotes(boolean yes) {
            int n = 0;
            for (Boolean v : aiVotes.values()) if (Boolean.valueOf(yes).equals(v)) n++;
            return n;
        }
        Resolution toView() {
            return new Resolution(id, code, title, description, proposerCivId, targetCivId, targetName,
                    countVotes(true), countVotes(false), status, proposedYear, new LinkedHashMap<>(aiVotes));
        }
    }

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final EvolutionEngine engine;
    private final PlayerService playerService;
    private final AiNarrator aiNarrator;
    private final GodCrisisVictoryService victoryService;
    private final ObjectMapper mapper = new ObjectMapper();

    private final Deque<TimelineFrame> timeline = new ArrayDeque<>();
    private final List<Newspaper> newspapers = new ArrayList<>();
    private int nextIssueNo = 1;
    private final List<ResolutionState> resolutions = new ArrayList<>();
    private final List<ActivePolicy> activePolicies = new ArrayList<>();
    private final Map<Long, ArenaBinding> bindings = new ConcurrentHashMap<>();
    private boolean spectateMode = false;

    @Autowired
    public ChronicleCouncilArenaService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            EvolutionEngine engine, @Autowired(required = false) PlayerService playerService,
            @Autowired(required = false) AiNarrator aiNarrator,
            @Autowired(required = false) GodCrisisVictoryService victoryService) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.engine = engine;
        this.playerService = playerService;
        this.aiNarrator = aiNarrator;
        this.victoryService = victoryService;
    }

    @Override
    public void onTick(int year) {
        if (year == 0 || year % 5 == 0 || timeline.isEmpty()) {
            recordFrameLocked(year);
        }
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            timeline.clear();
            newspapers.clear();
            nextIssueNo = 1;
            resolutions.clear();
            activePolicies.clear();
            bindings.clear();
            spectateMode = false;
            recordFrameLocked(world.getYear());
        });
    }

    /** 供商路、气候与核打击系统查询某全球法案是否已通过生效。 */
    public boolean hasActivePolicy(String code) {
        if (code == null || code.isBlank()) return false;
        return stateLock.withReadLock(() -> activePolicies.stream()
                .anyMatch(p -> code.equalsIgnoreCase(p.code())));
    }

    // ==================== 存档持久化 ====================

    public record ResolutionSnap(String id, String code, String title, String description,
            long proposerCivId, Long targetCivId, String targetName, int proposedYear,
            Map<Long, Boolean> aiVotes, String status) {}
    public record ChronicleCouncilArenaSnapshot(List<TimelineFrame> timeline, List<Newspaper> newspapers,
            int nextIssueNo, List<ResolutionSnap> resolutions, List<ActivePolicy> activePolicies,
            Map<Long, ArenaBinding> arenaBindings, boolean spectateMode) {}

    @Override
    public String stateKey() { return "chronicle_council_arena"; }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> new ChronicleCouncilArenaSnapshot(
                new ArrayList<>(timeline),
                new ArrayList<>(newspapers),
                nextIssueNo,
                resolutions.stream().map(r -> new ResolutionSnap(r.id, r.code, r.title, r.description,
                        r.proposerCivId, r.targetCivId, r.targetName, r.proposedYear,
                        new LinkedHashMap<>(r.aiVotes), r.status)).toList(),
                new ArrayList<>(activePolicies),
                new LinkedHashMap<>(bindings),
                spectateMode));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper om) {
        ChronicleCouncilArenaSnapshot snap;
        try { snap = om.treeToValue(node, ChronicleCouncilArenaSnapshot.class); }
        catch (Exception e) { throw new IllegalStateException("恢复编年议会竞技场存档失败", e); }
        if (snap == null) return;
        stateLock.withWriteLock(() -> {
            if (snap.timeline() != null && !snap.timeline().isEmpty()) {
                timeline.clear();
                for (TimelineFrame f : snap.timeline()) {
                    if (f == null) continue;
                    if (f.carbonLevel() <= 0.0) {
                        timeline.addLast(new TimelineFrame(f.year(), f.era(), f.regionOwners(),
                                f.aliveCivs(), f.totalPop(), 15.0, 280.0, f.avgTech()));
                    } else {
                        timeline.addLast(f);
                    }
                }
            }
            if (snap.newspapers() != null) newspapers.addAll(snap.newspapers());
            nextIssueNo = Math.max(1, snap.nextIssueNo());
            if (snap.resolutions() != null) {
                for (ResolutionSnap r : snap.resolutions()) {
                    if (r == null) continue;
                    ResolutionState rs = new ResolutionState(r.id(), r.code(), r.title(), r.description(),
                            r.proposerCivId(), r.targetCivId(), r.targetName(), r.proposedYear());
                    if (r.aiVotes() != null) rs.aiVotes.putAll(r.aiVotes());
                    rs.status = r.status() == null ? "ACTIVE" : r.status();
                    resolutions.add(rs);
                }
            }
            if (snap.activePolicies() != null) activePolicies.addAll(snap.activePolicies());
            if (snap.arenaBindings() != null) bindings.putAll(snap.arenaBindings());
            spectateMode = snap.spectateMode();
        });
    }

    // ==================== #17 时光机接口 ====================

    public TimelineState getTimeline() {
        return stateLock.withReadLock(() -> {
            if (timeline.isEmpty()) {
                return new TimelineState(true, List.of(captureFrameLocked(world.getYear())));
            }
            return new TimelineState(true, new ArrayList<>(timeline));
        });
    }

    private void recordFrameLocked(int year) {
        TimelineFrame last = timeline.peekLast();
        if (last != null && last.year() == year) {
            timeline.removeLast();
        }
        timeline.addLast(captureFrameLocked(year));
        while (timeline.size() > MAX_TIMELINE_FRAMES) {
            timeline.removeFirst();
        }
    }

    private TimelineFrame captureFrameLocked(int year) {
        Map<Integer, Integer> owners = new LinkedHashMap<>();
        for (Region r : world.getRegionMap().all()) {
            owners.put(r.getId(), r.getOwnerCivId());
        }
        List<Civilization> alive = world.aliveCivilizations();
        long totalPop = alive.stream().mapToLong(Civilization::getPopulation).sum();
        String era = topEraLabel(alive);
        double temp = Math.round(world.getPlanet().getTemperature() * 10.0) / 10.0;
        double co2 = Math.round(world.getPlanet().getCarbonLevel() * 10.0) / 10.0;
        int avgTech = alive.isEmpty() ? 0 : (int) Math.round(
                alive.stream().mapToInt(Civilization::getTechLevel).average().orElse(0.0));
        return new TimelineFrame(year, era, owners, alive.size(), totalPop, temp, co2, avgTech);
    }

    // ==================== #18 帝国公报与导出通史 ====================

    public NewspaperState getNewspaper() {
        return stateLock.withWriteLock(() -> {
            if (newspapers.isEmpty()) {
                Newspaper first = buildLocalNewspaperLocked(world.getYear(), nextIssueNo++);
                newspapers.add(0, first);
            }
            return new NewspaperState(true, newspapers.get(0), List.copyOf(newspapers));
        });
    }

    public NewspaperState generateNewspaper() {
        // 先在读锁下抓取快照
        Object[] snap = stateLock.withReadLock(() -> {
            int year = world.getYear();
            List<CivRank> ranks = buildCivRanksLocked();
            String era = topEraLabel(world.aliveCivilizations());
            List<GameEvent> evs = worldMapper.selectEvents();
            String latestEv = evs.isEmpty() ? "天下暂安，各邦静观风云。" : evs.get(evs.size() - 1).description();
            return new Object[] {year, era, ranks, latestEv};
        });
        int year = (int) snap[0];
        String era = (String) snap[1];
        @SuppressWarnings("unchecked")
        List<CivRank> ranks = (List<CivRank>) snap[2];
        String latestEv = (String) snap[3];

        // 锁外可选调用 AI 撰写头版
        String aiHead = null, aiLead = null, aiQuote = null, aiSatire = null;
        if (aiNarrator != null) {
            String top = ranks.isEmpty() ? "尚无文明" : (ranks.get(0).name() + "（人口" + ranks.get(0).population() + "）");
            String raw = aiNarrator.narrate(
                    "你是复古报纸《帝国公报》总编辑，只输出 JSON：{\"headline\":\"20字内头条\",\"leadStory\":\"60字内头版报道\",\"quote\":\"名言\",\"satire\":\"40字内讽刺社论\"}。",
                    "年份：" + year + "，时代：" + era + "，领跑者：" + top + "，最新事件：" + latestEv,
                    AiNarrator.ModelTier.FAST, true);
            JsonNode node = parseJson(raw);
            if (node != null) {
                aiHead = textOrNull(node, "headline");
                aiLead = textOrNull(node, "leadStory");
                aiQuote = textOrNull(node, "quote");
                aiSatire = textOrNull(node, "satire");
            }
        }
        final String fHead = aiHead, fLead = aiLead, fQuote = aiQuote, fSatire = aiSatire;
        return stateLock.withWriteLock(() -> {
            int issue = nextIssueNo++;
            Newspaper base = buildLocalNewspaperLocked(year, issue);
            Newspaper np = new Newspaper(issue, year, era,
                    fHead != null ? fHead : base.headline(),
                    fLead != null ? fLead : base.leadStory(),
                    base.topCivs(),
                    fQuote != null ? fQuote : base.quote(),
                    fSatire != null ? fSatire : base.satire());
            newspapers.add(0, np);
            while (newspapers.size() > MAX_NEWSPAPERS) newspapers.remove(newspapers.size() - 1);
            return new NewspaperState(true, np, List.copyOf(newspapers));
        });
    }

    public String exportChronicle(String format) {
        boolean asHtml = "html".equalsIgnoreCase(format);
        return stateLock.withReadLock(() -> {
            List<CivRank> ranks = buildCivRanksLocked();
            List<GameEvent> evs = worldMapper.selectEvents();
            int from = Math.max(0, evs.size() - 60);
            List<GameEvent> recent = evs.subList(from, evs.size());
            return asHtml ? renderChronicleHtml(world.getYear(), ranks, newspapers, recent)
                    : renderChronicleMarkdown(world.getYear(), ranks, newspapers, recent);
        });
    }

    private Newspaper buildLocalNewspaperLocked(int year, int issue) {
        List<CivRank> ranks = buildCivRanksLocked();
        String era = topEraLabel(world.aliveCivilizations());
        String leader = ranks.isEmpty() ? "无名邦国" : ranks.get(0).name();
        String headline = "第 " + issue + " 期号外：" + leader + " 傲视" + era + "风云";
        String lead = ranks.isEmpty()
                ? "行星尚在静谧演化，诸侯未起，史笔待墨。"
                : (leader + " 现据 " + ranks.get(0).regions() + " 处疆域、人口 " + ranks.get(0).population()
                        + "、科技 " + ranks.get(0).techLevel() + "，各方使节纷纷赴都探听虚实。");
        String quote = "“帝国的辉煌刻在石头上，而它的愚蠢往往写在税单里。”——《帝国公报》档案";
        String satire = "本报驻前线记者观察：每位君主都宣称追求和平，前提是邻居先交出边境要塞。";
        return new Newspaper(issue, year, era, headline, lead, ranks, quote, satire);
    }

    private List<CivRank> buildCivRanksLocked() {
        return world.aliveCivilizations().stream()
                .map(c -> new CivRank(c.getId(), c.getName(), c.getPopulation(), c.getTechLevel(), c.getTerritory().size()))
                .sorted(Comparator.comparingLong((CivRank r) -> r.population() / 100 + r.techLevel() * 2L + r.regions() * 500L).reversed())
                .limit(10)
                .toList();
    }

    private String renderChronicleMarkdown(int year, List<CivRank> ranks, List<Newspaper> issues, List<GameEvent> events) {
        StringBuilder sb = new StringBuilder();
        sb.append("# 星球演化通史\n\n");
        sb.append("- 当前纪年：第 ").append(year).append(" 年\n");
        sb.append("- 存活文明：").append(ranks.size()).append(" 个\n\n");
        sb.append("## 列国综合排行\n\n| 文明 | 人口 | 科技 | 疆域 |\n| --- | ---: | ---: | ---: |\n");
        for (CivRank r : ranks) {
            sb.append("| ").append(r.name()).append(" | ").append(r.population())
                    .append(" | ").append(r.techLevel()).append(" | ").append(r.regions()).append(" |\n");
        }
        sb.append("\n## 《帝国公报》历期摘要\n\n");
        if (issues.isEmpty()) sb.append("暂无发行刊期。\n");
        for (Newspaper n : issues) {
            sb.append("### 第 ").append(n.issueNo()).append(" 期（").append(n.year()).append(" 年）").append(n.headline()).append("\n");
            sb.append(n.leadStory()).append("\n> ").append(n.quote()).append("\n\n");
        }
        sb.append("## 重大编年史事件\n\n");
        for (GameEvent e : events) {
            sb.append("- **[").append(e.year()).append(" 年]** ").append(e.description()).append("\n");
        }
        return sb.toString();
    }

    private String renderChronicleHtml(int year, List<CivRank> ranks, List<Newspaper> issues, List<GameEvent> events) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><title>星球演化通史</title>");
        sb.append("<style>body{font-family:Georgia,serif;background:#f4ead2;color:#2b2116;max-width:860px;margin:28px auto;padding:28px;border:2px solid #8a6d3b;line-height:1.65;}");
        sb.append("h1,h2,h3{border-bottom:1px solid #b59a63;padding-bottom:6px;}table{width:100%;border-collapse:collapse;margin:12px 0;}");
        sb.append("th,td{border:1px solid #b59a63;padding:6px 10px;text-align:left;}blockquote{font-style:italic;color:#5a4630;border-left:3px solid #8a6d3b;padding-left:12px;margin:8px 0;}</style></head><body>");
        sb.append("<h1>星球演化通史 · 帝国公报合订本</h1>");
        sb.append("<p>当前纪年：第 ").append(year).append(" 年 · 存活文明：").append(ranks.size()).append(" 个</p>");
        sb.append("<h2>列国综合排行</h2><table><thead><tr><th>文明</th><th>人口</th><th>科技</th><th>疆域</th></tr></thead><tbody>");
        for (CivRank r : ranks) {
            sb.append("<tr><td>").append(escapeHtml(r.name())).append("</td><td>").append(r.population())
                    .append("</td><td>").append(r.techLevel()).append("</td><td>").append(r.regions()).append("</td></tr>");
        }
        sb.append("</tbody></table><h2>《帝国公报》历期摘要</h2>");
        if (issues.isEmpty()) sb.append("<p>暂无发行刊期。</p>");
        for (Newspaper n : issues) {
            sb.append("<h3>第 ").append(n.issueNo()).append(" 期（").append(n.year()).append(" 年）")
                    .append(escapeHtml(n.headline())).append("</h3>");
            sb.append("<p>").append(escapeHtml(n.leadStory())).append("</p>");
            sb.append("<blockquote>").append(escapeHtml(n.quote())).append("</blockquote>");
        }
        sb.append("<h2>重大编年史事件</h2><ul>");
        for (GameEvent e : events) {
            sb.append("<li><strong>[").append(e.year()).append(" 年]</strong> ")
                    .append(escapeHtml(e.description())).append("</li>");
        }
        sb.append("</ul></body></html>");
        return sb.toString();
    }

    // ==================== #19 世界议会 ====================

    public CouncilState getCouncil(String sessionId) {
        return stateLock.withReadLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            return new CouncilState(true, pid, RESOLUTION_CATALOG,
                    resolutions.stream().map(ResolutionState::toView).toList(),
                    List.copyOf(activePolicies));
        });
    }

    public CouncilResult proposeResolution(String sessionId, String rawCode, Long targetCivId) {
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase();
        ResolutionDef def = RES_DEF_MAP.get(code);
        if (def == null) {
            return new CouncilResult(false, null, "未知法案代码，可选 " + String.join("/", RES_DEF_MAP.keySet()));
        }
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization proposer = world.findCivilization(pid);
            if (proposer == null || proposer.getPopulation() <= 0) {
                return new CouncilResult(false, null, "找不到存活文明");
            }
            int currentYear = world.getYear();
            boolean sameActive = resolutions.stream().anyMatch(r -> r.code.equals(code) && "ACTIVE".equals(r.status));
            if (sameActive) {
                return new CouncilResult(false, null, "同类型法案「" + def.title() + "」正在表决中，请勿重复提交");
            }
            boolean recentlyPassed = activePolicies.stream()
                    .anyMatch(p -> p.code().equals(code) && currentYear - p.passedYear() < 30);
            if (recentlyPassed) {
                return new CouncilResult(false, null, "法案「" + def.title() + "」近 30 年内已通过生效，需等待冷却");
            }
            long recentByProposer = resolutions.stream()
                    .filter(r -> r.proposerCivId == pid && currentYear - r.proposedYear < 20)
                    .count();
            if (recentByProposer >= 2) {
                return new CouncilResult(false, null, "每 20 年同一文明最多提交 2 项世界议会法案");
            }
            Long tid = targetCivId;
            String tName = "";
            if ("SANCTION_HEGEMON".equals(code)) {
                Civilization t = (tid != null && tid > 0) ? world.findCivilization(tid) : null;
                if (t == null || t.getPopulation() <= 0) {
                    t = world.aliveCivilizations().stream().filter(c -> c.getId() != pid).findFirst().orElse(null);
                }
                if (t == null) return new CouncilResult(false, null, "找不到可供制裁的目标文明");
                tid = t.getId();
                tName = t.getName();
            }
            ResolutionState rs = new ResolutionState("RES-" + UUID.randomUUID().toString().substring(0, 6),
                    def.code(), def.title(), def.description(), pid, tid, tName, world.getYear());
            for (Civilization other : world.aliveCivilizations()) {
                if (other.getId() == pid) continue;
                int rel = other.getRelations().getOrDefault(String.valueOf(pid), 0);
                boolean support = (tid != null && other.getId() == tid) ? false : (rel >= -5 || (other.getId() + rs.proposedYear) % 2 == 0);
                rs.aiVotes.put(other.getId(), support);
            }
            resolutions.add(0, rs);
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_COUNCIL,
                    proposer.getName() + " 在世界议会提出法案「" + def.title() + "」" + (tName.isEmpty() ? "" : "（目标：" + tName + "）"));
            return new CouncilResult(true, rs.toView(), "议案已提交世界议会，等待拉票与表决");
        });
    }

    public CouncilResult lobbyVote(String sessionId, String resolutionId, long targetCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization player = world.findCivilization(pid);
            if (player == null || player.getPopulation() <= 0) return new CouncilResult(false, null, "找不到存活文明");
            ResolutionState rs = resolutions.stream().filter(r -> r.id.equals(resolutionId)).findFirst().orElse(null);
            if (rs == null) return new CouncilResult(false, null, "未找到该议案");
            if (!"ACTIVE".equals(rs.status)) return new CouncilResult(false, rs.toView(), "议案已结案");
            if (!rs.aiVotes.containsKey(targetCivId)) return new CouncilResult(false, rs.toView(), "目标文明不在投票席中");
            String costType = pickLobbyCost(player);
            if (costType == null) {
                return new CouncilResult(false, rs.toView(), "拉票需要至少 " + LOBBY_COST + " 文化、工业或农业点");
            }
            player.addPoints(costType, -LOBBY_COST);
            rs.aiVotes.put(targetCivId, Boolean.TRUE);
            Civilization tc = world.findCivilization(targetCivId);
            String tName = tc == null ? ("#" + targetCivId) : tc.getName();
            return new CouncilResult(true, rs.toView(),
                    "已耗费 " + LOBBY_COST + Civilization.pointLabel(costType) + "点游说「" + tName + "」改投赞成票！");
        });
    }

    public CouncilResult voteResolution(String sessionId, String resolutionId, boolean support) {
        boolean passed = false;
        long proposerId = -1L;
        long playerId;
        CouncilResult result;
        // 使用单一 writeLock 结算，并在释放锁后再调用 victoryService（可重入亦安全，锁外更清晰）
        Object[] out = stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            ResolutionState rs = resolutions.stream().filter(r -> r.id.equals(resolutionId)).findFirst().orElse(null);
            if (rs == null) return new Object[] {new CouncilResult(false, null, "未找到该议案"), false, pid, -1L};
            if (!"ACTIVE".equals(rs.status)) return new Object[] {new CouncilResult(false, rs.toView(), "该议案已完成表决"), false, pid, -1L};
            int yes = rs.countVotes(true) + (support ? 1 : 0);
            int no = rs.countVotes(false) + (support ? 0 : 1);
            boolean okPass = yes > no;
            rs.status = okPass ? "PASSED" : "REJECTED";
            if (okPass) {
                applyPolicyEffectLocked(rs);
                activePolicies.add(0, new ActivePolicy(rs.code, rs.title, rs.targetName, world.getYear()));
                emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_COUNCIL + 10,
                        "【世界议会通过】「" + rs.title + "」（赞成 " + yes + " : 反对 " + no + "）");
            } else {
                emitEvent(world.getYear(), EventType.PLAYER_COMMAND, RARITY_COUNCIL - 10,
                        "【世界议会否决】「" + rs.title + "」（赞成 " + yes + " : 反对 " + no + "）");
            }
            String msg = (okPass ? "法案通过生效！" : "法案遭多数否决。") + "（赞成 " + yes + " : 反对 " + no + "）";
            return new Object[] {new CouncilResult(true, rs.toView(), msg), okPass, pid, rs.proposerCivId};
        });
        result = (CouncilResult) out[0];
        passed = (boolean) out[1];
        playerId = (long) out[2];
        proposerId = (long) out[3];
        if (passed && victoryService != null) {
            victoryService.addDiplomacyPoints(playerId, COUNCIL_PASS_DIPLOMACY_POINTS);
            if (proposerId > 0 && proposerId != playerId) {
                victoryService.addDiplomacyPoints(proposerId, COUNCIL_PASS_DIPLOMACY_POINTS / 2);
            }
        }
        return result;
    }

    private void applyPolicyEffectLocked(ResolutionState rs) {
        switch (rs.code) {
            case "FREE_TRADE" -> {
                for (Civilization c : world.aliveCivilizations()) {
                    c.addPoints(Civilization.POINT_PRODUCTION, 5);
                    c.addPoints(Civilization.POINT_CULTURE, 5);
                }
            }
            case "CLIMATE_ACCORD" -> {
                for (Civilization c : world.aliveCivilizations()) {
                    c.addPoints(Civilization.POINT_FOOD, 5);
                }
            }
            case "SANCTION_HEGEMON" -> {
                if (rs.targetCivId != null) {
                    Civilization target = world.findCivilization(rs.targetCivId);
                    if (target != null && target.getPopulation() > 0) {
                        target.addUnrest(8);
                        target.addPoints(Civilization.POINT_PRODUCTION, -8);
                    }
                }
            }
            case "NUCLEAR_NON_PROLIFERATION" -> {
                Civilization prop = world.findCivilization(rs.proposerCivId);
                if (prop != null && prop.getPopulation() > 0) prop.addPrestige(10);
            }
            default -> {}
        }
    }

    // ==================== #20 LLM 观战竞技场 ====================

    public boolean isSpectateMode() {
        return spectateMode;
    }

    public ArenaBinding getBindingForCiv(long civId) {
        return stateLock.withReadLock(() -> bindings.get(civId));
    }

    public ArenaState getArena() {
        return stateLock.withReadLock(this::buildArenaLocked);
    }

    public ArenaActionResult bindCivModel(long civId, String providerId, String model) {
        String pid = providerId == null ? "" : providerId.trim().toLowerCase();
        boolean validPreset = AiConfigService.PRESETS.stream().anyMatch(p -> p.id().equals(pid));
        if (!validPreset) {
            return new ArenaActionResult(false, getArena(),
                    "未知 AI 供应商：" + providerId + "（可选 deepseek/minimax/siliconflow/openai/ollama）");
        }
        AiConfigService.ProviderPreset preset = AiConfigService.presetOf(pid);
        String finalModel = (model == null || model.isBlank()) ? preset.defaultFastModel() : model.trim();
        return stateLock.withWriteLock(() -> {
            Civilization c = world.findCivilization(civId);
            if (c == null || c.getPopulation() <= 0) {
                return new ArenaActionResult(false, buildArenaLocked(), "未找到存活文明 #" + civId);
            }
            bindings.put(civId, new ArenaBinding(civId, c.getName(), preset.id(), finalModel));
            return new ArenaActionResult(true, buildArenaLocked(),
                    "已将「" + c.getName() + "」绑定至 " + preset.label() + " / " + finalModel);
        });
    }

    public ArenaActionResult toggleSpectate(Boolean enabled) {
        return stateLock.withWriteLock(() -> {
            spectateMode = enabled != null ? enabled : !spectateMode;
            return new ArenaActionResult(true, buildArenaLocked(),
                    spectateMode ? "已开启纯观战模式（AI 斗蛐蛐）" : "已退出纯观战模式");
        });
    }

    private ArenaState buildArenaLocked() {
        List<ArenaRow> rows = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            ArenaBinding b = bindings.get(c.getId());
            String provider = b == null ? "deepseek" : b.provider();
            String model = b == null ? "local-sim" : b.model();
            long score = c.getPopulation() / 100 + c.getTechLevel() * 2L + c.getTerritory().size() * 500L;
            rows.add(new ArenaRow(c.getId(), c.getName(), provider, model,
                    c.getPopulation(), c.getTechLevel(), c.getTerritory().size(), score));
        }
        rows.sort(Comparator.comparingLong(ArenaRow::score).reversed());
        return new ArenaState(true, spectateMode, AiConfigService.PRESETS,
                new ArrayList<>(bindings.values()), rows);
    }

    // ==================== 内部工具 ====================

    private String pickLobbyCost(Civilization civ) {
        for (String t : List.of(Civilization.POINT_CULTURE, Civilization.POINT_PRODUCTION, Civilization.POINT_FOOD)) {
            if (civ.getPoints(t) >= LOBBY_COST) return t;
        }
        return null;
    }

    private String topEraLabel(List<Civilization> alive) {
        return alive.stream()
                .max(Comparator.comparingInt(Civilization::getEraIndex))
                .map(c -> Civilization.ERAS[Math.max(0, Math.min(Civilization.ERAS.length - 1, c.getEraIndex()))])
                .orElse(Civilization.ERAS[0]);
    }

    private long resolvePlayerCivId(String sessionId) {
        if (playerService != null) return playerService.resolveCivId(sessionId);
        List<Civilization> alive = world.aliveCivilizations();
        return alive.isEmpty() ? 1L : alive.get(0).getId();
    }

    private void emitEvent(int year, EventType type, int rarity, String message) {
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

    static String escapeHtml(String raw) {
        if (raw == null) return "";
        return raw.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
