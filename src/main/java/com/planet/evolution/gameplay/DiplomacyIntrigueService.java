package com.planet.evolution.gameplay;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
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

/** Wave 1 外交阴谋系统：多轮自由谈判与条约(#1)、暗箱密约与秘密日记(#2)、五类间谍暗战(#3)。 */
@Service
public class DiplomacyIntrigueService implements GameplayTickHook {

    private static final int MAX_HISTORY = 12, MAX_DIARY = 12, DIARY_INTEL_REQUIRED = 30;
    private static final int RARITY_TREATY = 55, RARITY_SPY = 60, RARITY_PACT = 65;

    public record ChatTurn(int year, String speaker, String text, long speakerCivId, boolean fromPlayer) {
        public ChatTurn(int year, String speaker, String text) { this(year, speaker, text, 0L, false); }
    }
    public record TreatyOffer(String offerId, String type, String summary, long fromCivId, long toCivId,
            Integer regionId, int tributeAmount, Long thirdCivId, int durationYears, int expiresYear) {}
    public record ActiveTreaty(String id, String type, long civA, long civB, String summary,
            int signedYear, int expiresYear, Integer regionId, int tributeAmount, Long thirdCivId, String partyNames) {
        public ActiveTreaty(String id, String type, long civA, long civB, String summary,
                int signedYear, int expiresYear, Integer regionId, int tributeAmount, Long thirdCivId) {
            this(id, type, civA, civB, summary, signedYear, expiresYear, regionId, tributeAmount, thirdCivId, "");
        }
    }
    public record SecretPact(String id, long allyCivId, String allyName, long victimCivId, String victimName,
            int formedYear, boolean triggered) {}
    public record DiaryEntry(int year, String thought, String intent) {}
    public record NegotiateResult(boolean ok, long targetCivId, String targetName, String reply,
            String mood, int relation, TreatyOffer offer, String error) {}
    public record TreatySignResult(boolean ok, String message, ActiveTreaty treaty) {}
    public record PactResult(boolean ok, String message, SecretPact pact) {}
    public record DiaryResult(boolean ok, boolean locked, long civId, String civName, int intelLevel,
            int requiredIntel, List<DiaryEntry> entries, String message,
            String consolidatedMemory, int credibility) {
        /** 兼容旧 8 参构造。 */
        public DiaryResult(boolean ok, boolean locked, long civId, String civName, int intelLevel,
                int requiredIntel, List<DiaryEntry> entries, String message) {
            this(ok, locked, civId, civName, intelLevel, requiredIntel, entries, message, "", Civilization.CREDIBILITY_INITIAL);
        }
    }
    public record EspionageResult(boolean ok, boolean success, boolean exposed, String missionType,
            long targetCivId, String targetName, int intelLevel, int successChance, String message) {}
    public record StateResult(boolean ok, long playerCivId, List<ActiveTreaty> treaties,
            List<ChatTurn> history, Map<Long, Integer> intelLevels, List<SecretPact> secretPacts,
            List<TreatyOffer> pendingOffers, Map<Integer, Integer> sabotagedRegions) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final EvolutionEngine engine;
    private final PlayerService playerService;
    private final AiNarrator aiNarrator;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Random random = new Random();

    private final Map<String, Deque<ChatTurn>> histories = new ConcurrentHashMap<>();
    private final Map<String, TreatyOffer> pendingOffers = new ConcurrentHashMap<>();
    private final List<ActiveTreaty> activeTreaties = new ArrayList<>();
    private final Map<Long, Deque<DiaryEntry>> diaries = new ConcurrentHashMap<>();
    private final Map<String, Integer> intelMap = new ConcurrentHashMap<>();
    private final List<SecretPact> secretPacts = new ArrayList<>();
    private final Map<Integer, Integer> sabotagedRegions = new ConcurrentHashMap<>();

    @Autowired
    public DiplomacyIntrigueService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            EvolutionEngine engine, @Autowired(required = false) PlayerService playerService,
            @Autowired(required = false) AiNarrator aiNarrator) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.engine = engine;
        this.playerService = playerService;
        this.aiNarrator = aiNarrator;
    }

    @Override
    public void onTick(int year) {
        // 清理过期条约与破坏效果，每 5 年执行岁币条约划转，每 20 年自动追加 AI 文明秘密日记
        activeTreaties.removeIf(t -> t.expiresYear() > 0 && year >= t.expiresYear());
        sabotagedRegions.entrySet().removeIf(e -> year >= e.getValue());
        if (year > 0 && year % 5 == 0) {
            for (ActiveTreaty t : activeTreaties) {
                if (!"TRIBUTE".equals(t.type()) || t.tributeAmount() <= 0) continue;
                Civilization receiver = world.findCivilization(t.civA());
                Civilization payer = world.findCivilization(t.civB());
                if (receiver == null || payer == null || receiver.getPopulation() <= 0 || payer.getPopulation() <= 0) continue;
                int yearly = Math.max(2, t.tributeAmount() / 4);
                int pay = Math.min(payer.getPoints(Civilization.POINT_PRODUCTION), yearly);
                if (pay > 0) {
                    payer.addPoints(Civilization.POINT_PRODUCTION, -pay);
                    receiver.addPoints(Civilization.POINT_PRODUCTION, pay);
                }
            }
        }
        if (year > 0 && year % 20 == 0) {
            for (Civilization c : world.aliveCivilizations()) {
                Deque<DiaryEntry> q = diaries.get(c.getId());
                if (q != null && !q.isEmpty() && year - q.peekLast().year() < 30) {
                    continue; // 近期已有真实战略日记，不写模板废话
                }
                appendDiary(c.getId(), year, generateDiaryThought(c), c.getShortTermGoal() == null ? "观望蓄势" : c.getShortTermGoal());
            }
        }
    }

    /** 两个文明之间是否存在生效中的互不侵犯条约。 */
    public boolean hasNonAggression(long civA, long civB) {
        int y = world.getYear();
        return stateLock.withReadLock(() -> activeTreaties.stream().anyMatch(t ->
                "NON_AGGRESSION".equals(t.type())
                        && (t.expiresYear() <= 0 || y < t.expiresYear())
                        && ((t.civA() == civA && t.civB() == civB) || (t.civA() == civB && t.civB() == civA))));
    }

    /** 解除双方之间的互不侵犯条约（违约开战时调用）。 */
    public boolean breakNonAggression(long civA, long civB) {
        return stateLock.withWriteLock(() -> activeTreaties.removeIf(t ->
                "NON_AGGRESSION".equals(t.type())
                        && ((t.civA() == civA && t.civB() == civB) || (t.civA() == civB && t.civB() == civA))));
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            histories.clear();
            pendingOffers.clear();
            activeTreaties.clear();
            diaries.clear();
            intelMap.clear();
            secretPacts.clear();
            sabotagedRegions.clear();
        });
    }

    public Map<Integer, Integer> getSabotagedRegions() {
        return stateLock.withReadLock(() -> new LinkedHashMap<>(sabotagedRegions));
    }

    public boolean isRegionSabotaged(int regionId) {
        return stateLock.withReadLock(() -> sabotagedRegions.getOrDefault(regionId, -1) > world.getYear());
    }

    // ==================== 存档持久化 ====================

    public record IntrigueSnapshot(Map<String, List<ChatTurn>> histories,
            Map<String, TreatyOffer> pendingOffers, List<ActiveTreaty> activeTreaties,
            Map<Long, List<DiaryEntry>> diaries, Map<String, Integer> intelMap,
            List<SecretPact> secretPacts, Map<Integer, Integer> sabotagedRegions) {}

    @Override
    public String stateKey() { return "intrigue"; }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> {
            Map<String, List<ChatTurn>> hist = new LinkedHashMap<>();
            histories.forEach((k, v) -> hist.put(k, new ArrayList<>(v)));
            Map<Long, List<DiaryEntry>> diar = new LinkedHashMap<>();
            diaries.forEach((k, v) -> diar.put(k, new ArrayList<>(v)));
            return new IntrigueSnapshot(hist, new LinkedHashMap<>(pendingOffers),
                    new ArrayList<>(activeTreaties), diar, new LinkedHashMap<>(intelMap),
                    new ArrayList<>(secretPacts), new LinkedHashMap<>(sabotagedRegions));
        });
    }

    @Override
    public void importState(JsonNode node, ObjectMapper om) {
        IntrigueSnapshot snap;
        try { snap = om.treeToValue(node, IntrigueSnapshot.class); }
        catch (Exception e) { throw new IllegalStateException("恢复外交阴谋存档失败", e); }
        if (snap == null) return;
        stateLock.withWriteLock(() -> {
            if (snap.histories() != null) snap.histories().forEach((k, v) -> {
                if (k != null && v != null) histories.put(k, new ArrayDeque<>(v));
            });
            if (snap.pendingOffers() != null) pendingOffers.putAll(snap.pendingOffers());
            if (snap.activeTreaties() != null) activeTreaties.addAll(snap.activeTreaties());
            if (snap.diaries() != null) snap.diaries().forEach((k, v) -> {
                if (k != null && v != null) diaries.put(k, new ArrayDeque<>(v));
            });
            if (snap.intelMap() != null) intelMap.putAll(snap.intelMap());
            if (snap.secretPacts() != null) secretPacts.addAll(snap.secretPacts());
            if (snap.sabotagedRegions() != null) sabotagedRegions.putAll(snap.sabotagedRegions());
        });
    }

    private long resolvePlayerCivId(String sessionId) {
        int cid = playerService != null ? playerService.resolveCivId(sessionId) : 1;
        return Math.max(0, cid);
    }

    private String pairKey(long a, long b) { return Math.min(a, b) + ":" + Math.max(a, b); }
    private String intelKey(long viewer, long target) { return viewer + "->" + target; }
    private int getIntel(long viewer, long target) { return intelMap.getOrDefault(intelKey(viewer, target), 0); }
    private void addIntel(long viewer, long target, int delta) {
        intelMap.put(intelKey(viewer, target), Math.max(0, Math.min(100, getIntel(viewer, target) + delta)));
    }

    /** 写入 AI 真实战略思考与暗中筹谋（替代模板日记）。 */
    public void recordStrategicDiary(long civId, int year, String thought, String intent) {
        if (thought == null || thought.isBlank()) return;
        stateLock.withWriteLock(() -> {
            Deque<DiaryEntry> q = diaries.computeIfAbsent(civId, k -> new ArrayDeque<>());
            String cleanThought = thought.trim();
            if (!q.isEmpty() && cleanThought.equals(q.peekLast().thought())) {
                return;
            }
            q.addLast(new DiaryEntry(year, cleanThought, (intent == null || intent.isBlank()) ? "战略推演" : intent.trim()));
            while (q.size() > MAX_DIARY) q.pollFirst();
        });
    }

    public List<DiaryEntry> peekDiaryEntries(long civId) {
        return stateLock.withReadLock(() -> {
            Deque<DiaryEntry> q = diaries.get(civId);
            return q == null ? List.of() : new ArrayList<>(q);
        });
    }

    private void appendDiary(long civId, int year, String thought, String intent) {
        Deque<DiaryEntry> q = diaries.computeIfAbsent(civId, k -> new ArrayDeque<>());
        q.addLast(new DiaryEntry(year, thought, intent));
        while (q.size() > MAX_DIARY) q.pollFirst();
    }

    private String generateDiaryThought(Civilization c) {
        if (c.getMilitary() < 30) return "军备松弛，须防强邻趁虚而入。";
        if (c.getUnrest() > 40) return "民怨渐起，对外不宜轻启战端。";
        return switch (c.getPersonality() == null ? "" : c.getPersonality()) {
            case Civilization.PERSONALITY_WARMONGER -> "边疆兵马已秣厉，只待时机破境。";
            case Civilization.PERSONALITY_MERCHANT -> "商路胜于刀兵，当以金银结交远交。";
            case Civilization.PERSONALITY_SCIENTIST -> "若能先得新器，纵然敌众亦不足惧。";
            case Civilization.PERSONALITY_EXPANSIONIST -> "周边无主之土甚多，宜早日 插旗占位。".replace(" ", "");
            default -> "局势未明，暂以礼待人、暗自观察。";
        };
    }

    // ==================== #1 多轮谈判与正式条约 ====================

    public NegotiateResult negotiate(String sessionId, long targetCivId, String rawMessage) {
        if (rawMessage == null || rawMessage.isBlank()) {
            return new NegotiateResult(false, targetCivId, "", "", "NEUTRAL", 0, null, "谈判发言不能为空");
        }
        String msg = rawMessage.trim();
        if (msg.length() > 300) msg = msg.substring(0, 300);

        long playerCivId;
        String targetName;
        int relation, year;
        String targetPersonality;
        double powerRatio;
        Integer borderRegionId;
        String borderRegionName;
        Long thirdCivId;
        String thirdCivName;

        // 第 1 段：读锁收集上下文（含信誉分、长期记忆档案、秘密计划、共同敌人与最近日记）
        Object[] ctx = stateLock.withReadLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization p = world.findCivilization(pid);
            Civilization t = world.findCivilization(targetCivId);
            if (p == null || p.getPopulation() <= 0) return new Object[] {"ERR", "找不到你控制的存活文明"};
            if (t == null || t.getPopulation() <= 0 || t.getId() == p.getId()) return new Object[] {"ERR", "目标文明无效或已灭亡"};
            Region br = world.borderRegionBetween(p, t);
            if (br == null) br = world.borderRegionBetween(t, p);
            Civilization third = world.aliveCivilizations().stream()
                    .filter(c -> c.getId() != p.getId() && c.getId() != t.getId()).findFirst().orElse(null);
            double pr = com.planet.evolution.simulation.AiStrategist.combatPowerOf(p)
                    / Math.max(1.0, com.planet.evolution.simulation.AiStrategist.combatPowerOf(t));
            String commonEnemy = com.planet.evolution.simulation.AiStrategist.findCommonEnemyName(
                    world.aliveCivilizations(), p, t);
            Deque<ChatTurn> hist = histories.getOrDefault(pairKey(pid, targetCivId), new ArrayDeque<>());
            StringBuilder h = new StringBuilder();
            for (ChatTurn turn : hist) h.append("[").append(turn.year()).append("年 ").append(turn.speaker()).append("] ").append(turn.text()).append('\n');
            Deque<DiaryEntry> td = diaries.get(targetCivId);
            StringBuilder ds = new StringBuilder();
            if (td != null && !td.isEmpty()) {
                List<DiaryEntry> list = new ArrayList<>(td);
                for (int i = Math.max(0, list.size() - 2); i < list.size(); i++) {
                    ds.append("Y").append(list.get(i).year()).append(":").append(truncate(list.get(i).thought(), 40)).append("；");
                }
            }
            return new Object[] {"OK", pid, t.getName(), p.relationTo(targetCivId), world.getYear(),
                    t.personalityLabel(), pr, br == null ? null : br.getId(), br == null ? null : br.getName(),
                    third == null ? null : third.getId(), third == null ? null : third.getName(), h.toString(), p.getName(),
                    p.getCredibility(), t.getConsolidatedMemory(), t.getSecretPlan(), commonEnemy, ds.toString()};
        });
        if ("ERR".equals(ctx[0])) {
            return new NegotiateResult(false, targetCivId, "", "", "NEUTRAL", 0, null, (String) ctx[1]);
        }
        playerCivId = (long) ctx[1];
        targetName = (String) ctx[2];
        relation = (int) ctx[3];
        year = (int) ctx[4];
        targetPersonality = (String) ctx[5];
        powerRatio = (double) ctx[6];
        borderRegionId = (Integer) ctx[7];
        borderRegionName = (String) ctx[8];
        thirdCivId = (Long) ctx[9];
        thirdCivName = (String) ctx[10];
        String histText = (String) ctx[11];
        String playerName = (String) ctx[12];
        int playerCredibility = (int) ctx[13];
        String targetConsolidated = (String) ctx[14];
        String targetSecretPlan = (String) ctx[15];
        String commonEnemyName = (String) ctx[16];
        String targetRecentDiary = (String) ctx[17];

        // 第 2 段：锁外调用 LLM（SMART + JSON 模式 + 防泄密/信誉博弈，失败自动本地兜底）
        String aiReply = null;
        if (aiNarrator != null) {
            String sys = """
                    你是策略游戏里的独立文明外交使臣，擅长权衡利弊、试探底线与保护本国机密。只输出单个 JSON 对象：
                    {"thought":"15~40字内心真实盘算(会写入秘密日记)","reply":"40~110字中文回应","mood":"FRIENDLY|CAUTIOUS|HOSTILE|GREEDY","offer":null或{"type":"CESSION|TRIBUTE|NON_AGGRESSION|JOINT_WAR","summary":"一句话条约","tributeAmount":20,"durationYears":20}}
                    博弈规则：
                    1. 严禁直接泄露本国[当前密谋]，只能巧妙掩饰或误导；
                    2. 对方信誉<50时须明确戒备，要求更高筹码或拒绝空口条约；
                    3. 军力比>1.25时对方占优可考虑割地/岁币妥协，军力比<0.8时本国占优应强硬反制；
                    4. 若有共同敌国，可主动提议 JOINT_WAR。不要输出代码块或多余解释。""";
            String usr = String.format(
                    "年份=%d | 你扮演=%s(性格=%s) | 对方=%s(关系=%d,国际信誉=%d/100) | 对方军力比=%.2f | 共同敌国=%s\n"
                            + "本国长期档案：%s\n本国当前密谋(严禁直说)：%s\n本国近期密档：%s\n近期对话:\n%s对方本轮发言:%s",
                    year, targetName, targetPersonality, playerName, relation, playerCredibility, powerRatio,
                    commonEnemyName.isBlank() ? "无" : commonEnemyName,
                    targetConsolidated.isBlank() ? "无" : targetConsolidated,
                    targetSecretPlan.isBlank() ? "无" : targetSecretPlan,
                    targetRecentDiary.isBlank() ? "无" : targetRecentDiary,
                    histText.isEmpty() ? "（首次会面）\n" : histText, msg);
            aiReply = aiNarrator.narrate(sys, usr, AiNarrator.ModelTier.SMART, true);
        }

        String finalReply = null, finalThought = null, finalMood = relation > 20 ? "FRIENDLY" : relation < -20 ? "HOSTILE" : "CAUTIOUS";
        String offerType = null, offerSummary = null;
        int tributeAmt = 20, duration = 20;

        if (aiReply != null) {
            try {
                JsonNode node = mapper.readTree(AiNarrator.extractJson(aiReply));
                finalThought = node.path("thought").asText("").trim();
                finalReply = node.path("reply").asText("").trim();
                String m = node.path("mood").asText("").trim().toUpperCase();
                if (Set.of("FRIENDLY", "CAUTIOUS", "HOSTILE", "GREEDY").contains(m)) finalMood = m;
                JsonNode off = node.path("offer");
                if (off != null && off.isObject()) {
                    String t = off.path("type").asText("").trim().toUpperCase();
                    if (Set.of("CESSION", "TRIBUTE", "NON_AGGRESSION", "JOINT_WAR").contains(t)) {
                        offerType = t;
                        offerSummary = off.path("summary").asText("").trim();
                        tributeAmt = Math.max(5, Math.min(80, off.path("tributeAmount").asInt(20)));
                        duration = Math.max(5, Math.min(60, off.path("durationYears").asInt(20)));
                    }
                }
            } catch (Exception ignored) {
                // 退回本地确定性谈判引擎
            }
        }

        if (finalReply == null || finalReply.isEmpty()) {
            // 升级版确定性博弈兜底：按实力对比与国际信誉决策，不再无条件割地或秒签和约
            if (msg.contains("割地") || msg.contains("领土") || msg.contains("让出")) {
                if (powerRatio >= 1.25 && borderRegionId != null) {
                    offerType = "CESSION";
                    offerSummary = targetName + "割让边境「" + borderRegionName + "」换取和平";
                    finalReply = "贵国兵威已至城下，吾国愿将「" + borderRegionName + "」奉上，请即刻画押罢兵。";
                    finalThought = "实力不敌，暂割「" + borderRegionName + "」保存实力，他日再图收复。";
                    finalMood = "CAUTIOUS";
                } else {
                    offerType = "TRIBUTE";
                    tributeAmt = 15;
                    offerSummary = targetName + "拒绝割地，仅愿以 15 点岁币暂作周旋";
                    finalReply = powerRatio < 1.25
                            ? "贵国兵威尚未压境，休想不战而割吾寸土！若肯罢休，顶多以岁币 15 点聊表诚意。"
                            : "两国并无接壤争议之地，割地实难从命；若肯退让，吾愿献上岁币 15 点。";
                    finalThought = "对方漫天要价，拒不割地，仅以微利敷衍。";
                    finalMood = "HOSTILE";
                }
            } else if (msg.contains("岁币") || msg.contains("进贡") || msg.contains("赔款") || msg.contains("资源")) {
                offerType = "TRIBUTE";
                tributeAmt = powerRatio >= 1.2 ? 25 : 15;
                offerSummary = targetName + "向" + playerName + "进贡 " + tributeAmt + " 点农业/工业资源";
                finalReply = "金玉之好胜于锋镝。吾国愿奉上 " + tributeAmt + " 点资源权作修好之资，只求边界安宁。";
                finalThought = "以岁币换取缓冲期，比空耗兵力划算。";
                finalMood = "GREEDY";
            } else if (msg.contains("停战") || msg.contains("互不侵犯") || msg.contains("和平") || msg.contains("和约")) {
                if (playerCredibility < 40) {
                    finalReply = "贵国此前屡有违约之举（信誉 " + playerCredibility + "），空口一纸和约吾国不敢轻信！";
                    finalThought = "对方信誉破产，绝不可轻易放松边防。";
                    finalMood = "HOSTILE";
                } else {
                    offerType = "NON_AGGRESSION";
                    duration = 20;
                    offerSummary = "双方缔结 20 年互不侵犯条约";
                    finalReply = "连年纷争于百姓无益。吾国愿签下二十年互不侵犯之约，各安其疆！";
                    finalThought = "借二十年休战积蓄力量，静待局势变化。";
                    finalMood = "FRIENDLY";
                }
            } else if ((msg.contains("夹击") || msg.contains("联合") || msg.contains("共同") || msg.contains("宣战")) && thirdCivId != null) {
                if (playerCredibility < 40) {
                    finalReply = "与贵国共谋大事风险太高（信誉仅 " + playerCredibility + "），吾国恐遭反噬，恕难从命。";
                    finalThought = "对方素无信义，不可与虎谋皮。";
                    finalMood = "CAUTIOUS";
                } else {
                    offerType = "JOINT_WAR";
                    offerSummary = "联手对抗「" + thirdCivName + "」（共同宣战协定）";
                    finalReply = "「" + thirdCivName + "」亦是吾国心腹之患！若贵国同举义旗，吾必从旁策应。";
                    finalThought = "借" + playerName + "之力牵制" + thirdCivName + "，我方坐收渔利。";
                    finalMood = "HOSTILE";
                }
            } else {
                finalReply = relation >= 0
                        ? "贵使所言甚是有理。若欲定下长久之计，不妨明言「互不侵犯」「岁币」「割地」或「联合夹击」。"
                        : "哼，凭贵国当下之言，尚不足以令我折节。除非拿出切实筹码，如岁币或二十年互不侵犯。";
                finalThought = playerName + "态度未明，暂以礼辞周旋。";
            }
        }

        // 第 3 段：写锁内落库对话历史、可选条约提案与真实思考日记
        final String finalMsg = msg;
        final String replyText = finalReply;
        final String diaryThought = (finalThought != null && !finalThought.isBlank())
                ? finalThought
                : (playerName + "来使称「" + truncate(finalMsg, 24) + "」，暂以" + finalMood + "应对。");
        final String moodVal = finalMood;
        final String finalOfferType = offerType;
        final String finalOfferSummary = offerSummary;
        final int finalTribute = tributeAmt, finalDuration = duration;
        TreatyOffer createdOffer = stateLock.withWriteLock(() -> {
            Deque<ChatTurn> hist = histories.computeIfAbsent(pairKey(playerCivId, targetCivId), k -> new ArrayDeque<>());
            hist.addLast(new ChatTurn(year, playerName, finalMsg, playerCivId, true));
            hist.addLast(new ChatTurn(year, targetName, replyText, targetCivId, false));
            while (hist.size() > MAX_HISTORY * 2) hist.pollFirst();
            appendDiary(targetCivId, year, diaryThought, "谈判:" + moodVal);
            if (finalOfferType == null) return null;
            String oid = UUID.randomUUID().toString().substring(0, 8);
            Integer rid = "CESSION".equals(finalOfferType) ? borderRegionId : null;
            Long tcid = "JOINT_WAR".equals(finalOfferType) ? thirdCivId : null;
            String sum = (finalOfferSummary == null || finalOfferSummary.isBlank()) ? finalOfferType + " 条约" : finalOfferSummary;
            TreatyOffer offer = new TreatyOffer(oid, finalOfferType, sum, targetCivId, playerCivId,
                    rid, finalTribute, tcid, finalDuration, year + finalDuration);
            pendingOffers.put(oid, offer);
            return offer;
        });
        return new NegotiateResult(true, targetCivId, targetName, replyText, moodVal, relation, createdOffer, null);
    }

    public TreatySignResult signTreaty(String sessionId, String offerId) {
        if (offerId == null || offerId.isBlank()) return new TreatySignResult(false, "缺少 offerId", null);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            TreatyOffer offer = pendingOffers.get(offerId.trim());
            if (offer == null) return new TreatySignResult(false, "条约提案已失效或不存在", null);
            if (offer.toCivId() != pid) return new TreatySignResult(false, "无权签署他人条约", null);
            Civilization player = world.findCivilization(pid);
            Civilization other = world.findCivilization(offer.fromCivId());
            if (player == null || other == null || player.getPopulation() <= 0 || other.getPopulation() <= 0) {
                pendingOffers.remove(offerId);
                return new TreatySignResult(false, "签约双方中有文明已灭亡", null);
            }
            int year = world.getYear();
            String effectMsg;
            switch (offer.type()) {
                case "CESSION" -> {
                    Region r = offer.regionId() == null ? world.borderRegionBetween(player, other) : world.getRegionMap().get(offer.regionId());
                    if (r == null || r.getOwnerCivId() != (int) other.getId()) {
                        return new TreatySignResult(false, "待割让区域已易主，无法履约", null);
                    }
                    other.removeRegion(r.getId());
                    r.setOwnerCivId((int) player.getId());
                    player.addRegion(r.getId());
                    world.exploreAround(player);
                    player.adjustRelation(other.getId(), 10);
                    other.adjustRelation(player.getId(), -10);
                    effectMsg = other.getName() + "已割让「" + r.getName() + "」予" + player.getName();
                }
                case "TRIBUTE" -> {
                    int amt = Math.max(5, offer.tributeAmount());
                    player.addPoints(Civilization.POINT_PRODUCTION, amt);
                    player.addPoints(Civilization.POINT_FOOD, Math.max(1, amt / 2));
                    other.addPoints(Civilization.POINT_PRODUCTION, -Math.min(other.getPoints(Civilization.POINT_PRODUCTION), amt));
                    player.adjustRelation(other.getId(), 8);
                    other.adjustRelation(player.getId(), 8);
                    effectMsg = other.getName() + "向" + player.getName() + "进贡工业点 +" + amt + "、农业点 +" + Math.max(1, amt / 2);
                }
                case "NON_AGGRESSION" -> {
                    player.adjustRelation(other.getId(), 15);
                    other.adjustRelation(player.getId(), 15);
                    effectMsg = "双方签署 " + offer.durationYears() + " 年互不侵犯条约（关系 +15）";
                }
                case "JOINT_WAR" -> {
                    Civilization victim = offer.thirdCivId() == null ? null : world.findCivilization(offer.thirdCivId());
                    if (victim != null) {
                        other.breakAlliance(victim.getId());
                        victim.breakAlliance(other.getId());
                        other.adjustRelation(victim.getId(), -30);
                        victim.adjustRelation(other.getId(), -30);
                        player.adjustRelation(other.getId(), 20);
                        other.adjustRelation(player.getId(), 20);
                        effectMsg = "双方结成共同战线对抗「" + victim.getName() + "」（双方关系 +20）";
                    } else {
                        effectMsg = "共同宣战条约已归档";
                    }
                }
                default -> effectMsg = "条约已生效";
            }
            pendingOffers.remove(offerId);
            String partyNames = player.getName() + " ⇄ " + other.getName();
            ActiveTreaty treaty = new ActiveTreaty(offer.offerId(), offer.type(), pid, other.getId(),
                    offer.summary(), year, offer.expiresYear(), offer.regionId(), offer.tributeAmount(), offer.thirdCivId(), partyNames);
            activeTreaties.add(treaty);
            worldMapper.insertEvent(new GameEvent(year, EventType.PLAYER_COMMAND,
                    "【缔约】" + player.getName() + " 与 " + other.getName() + " 签署：" + offer.summary(), RARITY_TREATY));
            appendDiary(other.getId(), year, "与" + player.getName() + "签下「" + offer.summary() + "」，暂且依约而行。", "履行条约");
            return new TreatySignResult(true, "签约成功！" + effectMsg, treaty);
        });
    }

    // ==================== #2 暗箱密约与秘密日记 ====================

    public PactResult formSecretPact(String sessionId, long allyCivId, long victimCivId) {
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization p = world.findCivilization(pid);
            Civilization ally = world.findCivilization(allyCivId);
            Civilization victim = world.findCivilization(victimCivId);
            if (p == null || ally == null || victim == null) return new PactResult(false, "文明参数无效", null);
            if (ally.getId() == pid || victim.getId() == pid || ally.getId() == victim.getId()) {
                return new PactResult(false, "密约各方必须是三个不同文明", null);
            }
            int year = world.getYear();
            SecretPact pact = new SecretPact(UUID.randomUUID().toString().substring(0, 8),
                    ally.getId(), ally.getName(), victim.getId(), victim.getName(), year, false);
            secretPacts.add(pact);
            ally.adjustRelation(pid, 12);
            appendDiary(ally.getId(), year, "已与" + p.getName() + "密谋背刺" + victim.getName() + "，待其交战便落井下石。", "暗中蓄力");
            worldMapper.insertEvent(new GameEvent(year, EventType.PLAYER_COMMAND,
                    "一封没有署名的密信悄然送往【" + ally.getName() + "】……", RARITY_PACT));
            return new PactResult(true, "暗箱密约已达成：一旦你进攻 " + victim.getName() + "，" + ally.getName() + " 将同步背刺！", pact);
        });
    }

    /** AI 之间暗中缔结密约背刺第三国；若玩家情报达标则触发谍报截获事件。 */
    public boolean formAiSecretPact(long actorCivId, long partnerCivId, long victimCivId) {
        return stateLock.withWriteLock(() -> {
            Civilization actor = world.findCivilization(actorCivId);
            Civilization partner = world.findCivilization(partnerCivId);
            Civilization victim = world.findCivilization(victimCivId);
            if (actor == null || partner == null || victim == null
                    || actor.getPopulation() <= 0 || partner.getPopulation() <= 0 || victim.getPopulation() <= 0
                    || actorIdInvalid(actorCivId, partnerCivId, victimCivId)) {
                return false;
            }
            boolean exists = secretPacts.stream().anyMatch(p -> !p.triggered()
                    && p.victimCivId() == victimCivId
                    && (p.allyCivId() == partnerCivId || p.allyCivId() == actorCivId));
            if (exists) return false;
            int year = world.getYear();
            SecretPact pact = new SecretPact(UUID.randomUUID().toString().substring(0, 8),
                    partner.getId(), partner.getName(), victim.getId(), victim.getName(), year, false);
            secretPacts.add(pact);
            appendDiary(actor.getId(), year, "已与" + partner.getName() + "密约合谋" + victim.getName() + "，待机而动。", "密约合谋");
            appendDiary(partner.getId(), year, "应" + actor.getName() + "密邀，将伺机背刺" + victim.getName() + "。", "密约合谋");
            // 若玩家对合谋任一方情报 >= 30，截获密报！
            for (int pid : engine.playerControlledCivIds()) {
                if (getIntel(pid, actorCivId) >= DIARY_INTEL_REQUIRED || getIntel(pid, partnerCivId) >= DIARY_INTEL_REQUIRED) {
                    worldMapper.insertEvent(new GameEvent(year, EventType.AI_EVENT,
                            "【谍报截获】密探截获密信：【" + actor.getName() + "】与【" + partner.getName()
                                    + "】正暗中密谋夹击【" + victim.getName() + "】！", RARITY_PACT));
                    break;
                }
            }
            return true;
        });
    }

    private static boolean actorIdInvalid(long a, long b, long c) {
        return a == b || b == c || a == c;
    }

    /** 玩家或 AI 发起进攻时联动密约背刺（若存在针对 victim 的未触发密约）。 */
    public String onPlayerAttack(long attackerId, long victimId) {
        return stateLock.withWriteLock(() -> {
            List<String> notes = new ArrayList<>();
            Civilization victim = world.findCivilization(victimId);
            if (victim == null || victim.getPopulation() <= 0) return null;
            int year = world.getYear();
            for (int i = 0; i < secretPacts.size(); i++) {
                SecretPact p = secretPacts.get(i);
                if (p.triggered() || p.victimCivId() != victimId) continue;
                Civilization ally = world.findCivilization(p.allyCivId());
                if (ally == null || ally.getPopulation() <= 0 || ally.getId() == attackerId) continue;
                secretPacts.set(i, new SecretPact(p.id(), p.allyCivId(), p.allyName(), p.victimCivId(), p.victimName(), p.formedYear(), true));
                ally.breakAlliance(victimId);
                victim.breakAlliance(ally.getId());
                ally.adjustCredibility(-20);
                long backstabLoss = Math.round(victim.getPopulation() * 0.15);
                victim.setPopulation(Math.max(0L, victim.getPopulation() - backstabLoss));
                ally.adjustRelation(victimId, -40);
                victim.adjustRelation(ally.getId(), -60);
                appendDiary(victimId, year, ally.getName() + "竟在背后倒戈一击，奇耻大辱！", "复仇");
                String txt = "【密约触发】" + ally.getName() + "履行密约背刺" + victim.getName() + "，致其再损约15%人口（信誉 -20）！";
                worldMapper.insertEvent(new GameEvent(year, EventType.WAR, txt, RARITY_PACT));
                notes.add(txt);
            }
            return notes.isEmpty() ? null : String.join("\n", notes);
        });
    }

    public DiaryResult getDiary(String sessionId, long targetCivId) {
        return stateLock.withReadLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization target = world.findCivilization(targetCivId);
            if (target == null) return new DiaryResult(false, true, targetCivId, "", 0, DIARY_INTEL_REQUIRED, List.of(), "目标文明不存在");
            int intel = targetCivId == pid ? 100 : getIntel(pid, targetCivId);
            boolean unlocked = targetCivId == pid || intel >= DIARY_INTEL_REQUIRED || engine.isGameOver();
            if (!unlocked) {
                return new DiaryResult(false, true, targetCivId, target.getName(), intel, DIARY_INTEL_REQUIRED,
                        List.of(), "情报不足，请先派遣间谍渗透", "", target.getCredibility());
            }
            Deque<DiaryEntry> q = diaries.get(targetCivId);
            List<DiaryEntry> entries = q == null ? List.of() : new ArrayList<>(q);
            return new DiaryResult(true, false, targetCivId, target.getName(), intel, DIARY_INTEL_REQUIRED,
                    entries, "密档已解密", target.getConsolidatedMemory(), target.getCredibility());
        });
    }

    // ==================== #3 五类间谍暗战 ====================

    public EspionageResult runEspionage(String sessionId, long targetCivId, String rawMission,
            Integer regionId, Long thirdCivId) {
        String mission = rawMission == null ? "GATHER_INTEL" : rawMission.trim().toUpperCase();
        Set<String> allowed = Set.of("GATHER_INTEL", "STEAL_TECH", "INCITE_REVOLT", "ASSASSINATE", "SOW_DISCORD", "SABOTAGE_RESOURCE");
        if (!allowed.contains(mission)) {
            return new EspionageResult(false, false, false, mission, targetCivId, "", 0, 0, "未知谍战任务：" + mission);
        }
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization player = world.findCivilization(pid);
            Civilization target = world.findCivilization(targetCivId);
            if (player == null || target == null || target.getId() == pid || target.getPopulation() <= 0) {
                return new EspionageResult(false, false, false, mission, targetCivId, "", 0, 0, "玩家或目标文明无效");
            }
            int cost = "GATHER_INTEL".equals(mission) ? 5 : 15;
            if (player.getPoints(Civilization.POINT_SCIENCE) < cost && player.getPoints(Civilization.POINT_CULTURE) < cost) {
                return new EspionageResult(false, false, false, mission, targetCivId, target.getName(),
                        getIntel(pid, targetCivId), 0, "资源点不足：该行动需科学点或文化点 " + cost);
            }
            if (player.getPoints(Civilization.POINT_SCIENCE) >= cost) player.addPoints(Civilization.POINT_SCIENCE, -cost);
            else player.addPoints(Civilization.POINT_CULTURE, -cost);

            int intel = getIntel(pid, targetCivId);
            int techDiff = player.getTechLevel() - target.getTechLevel();
            int chance = Math.max(20, Math.min(92, ("GATHER_INTEL".equals(mission) ? 75 : 50) + intel / 3 + techDiff / 40));
            boolean success = random.nextInt(100) < chance;
            int year = world.getYear();
            addIntel(pid, targetCivId, success ? 25 : 10);
            int newIntel = getIntel(pid, targetCivId);

            if (!success) {
                player.adjustRelation(targetCivId, -20);
                target.adjustRelation(pid, -20);
                target.addTension(10);
                String failMsg = "间谍行动【" + mission + "】在" + target.getName() + "失手暴露！（关系 -20，情报 +" + 10 + " → " + newIntel + "）";
                worldMapper.insertEvent(new GameEvent(year, EventType.PLAYER_COMMAND, failMsg, RARITY_SPY));
                return new EspionageResult(true, false, true, mission, targetCivId, target.getName(), newIntel, chance, failMsg);
            }

            String outcome = switch (mission) {
                case "GATHER_INTEL" -> "成功渗透" + target.getName() + "密档网络（情报 +25 → " + newIntel + "）";
                case "STEAL_TECH" -> {
                    int gain = 35 + random.nextInt(46);
                    player.gainTech(gain);
                    player.addPoints(Civilization.POINT_SCIENCE, 15);
                    yield "成功窃取" + target.getName() + "机密图纸：科技 +" + gain + "、科学点 +15！";
                }
                case "INCITE_REVOLT" -> {
                    target.addUnrest(25);
                    if (target.getUnrest() >= 70 && !target.getTerritory().isEmpty()) {
                        int revoltId = target.getTerritory().get(target.getTerritory().size() - 1);
                        Region rr = world.getRegionMap().get(revoltId);
                        if (rr != null) {
                            target.removeRegion(revoltId);
                            rr.setOwnerCivId(Region.UNOWNED);
                            yield "煽动成功！" + target.getName() + "民怨沸腾（「" + rr.getName() + "」脱离变为无主之地）！";
                        }
                    }
                    yield "成功煽动" + target.getName() + "骚乱：对方民怨 +25（当前 " + target.getUnrest() + "）！";
                }
                case "ASSASSINATE" -> {
                    target.addPrestige(-40);
                    target.setMilitary(target.getMilitary() - 12);
                    yield "暗杀得手！" + target.getName() + "威望 -40、军力柱 -12！";
                }
                case "SOW_DISCORD" -> {
                    Civilization third = thirdCivId != null ? world.findCivilization(thirdCivId)
                            : world.aliveCivilizations().stream().filter(c -> c.getId() != pid && c.getId() != targetCivId).findFirst().orElse(null);
                    if (third != null) {
                        target.adjustRelation(third.getId(), -35);
                        third.adjustRelation(targetCivId, -35);
                        yield "挑拨离间成功！" + target.getName() + " 与 " + third.getName() + " 关系暴跌 -35！";
                    }
                    target.addTension(15);
                    yield "散播谣言成功，" + target.getName() + "紧张度 +15！";
                }
                default -> { // SABOTAGE_RESOURCE
                    Integer rid = (regionId != null && target.getTerritory().contains(regionId))
                            ? regionId : (target.getTerritory().isEmpty() ? null : target.getTerritory().get(0));
                    if (rid != null) {
                        sabotagedRegions.put(rid, year + 15);
                        Region rr = world.getRegionMap().get(rid);
                        yield "破坏成功！" + target.getName() + "的「" + (rr == null ? rid : rr.getName()) + "」矿脉遭炸毁（15年停产）！";
                    }
                    yield "破坏了" + target.getName() + "的补给线！";
                }
            };
            worldMapper.insertEvent(new GameEvent(year, EventType.PLAYER_COMMAND, "【谍战】" + outcome, RARITY_SPY));
            return new EspionageResult(true, true, false, mission, targetCivId, target.getName(), newIntel, chance, outcome);
        });
    }

    public StateResult getState(String sessionId, Long targetCivId) {
        return stateLock.withReadLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Map<Long, Integer> intels = new LinkedHashMap<>();
            for (Civilization c : world.aliveCivilizations()) {
                if (c.getId() != pid) intels.put(c.getId(), getIntel(pid, c.getId()));
            }
            List<ChatTurn> hist = (targetCivId != null && targetCivId > 0)
                    ? new ArrayList<>(histories.getOrDefault(pairKey(pid, targetCivId), new ArrayDeque<>()))
                    : List.of();
            List<TreatyOffer> offers = pendingOffers.values().stream().filter(o -> o.toCivId() == pid).toList();
            List<SecretPact> pacts = new ArrayList<>(secretPacts);
            return new StateResult(true, pid, new ArrayList<>(activeTreaties), hist, intels, pacts, offers,
                    new LinkedHashMap<>(sabotagedRegions));
        });
    }

    private static String truncate(String s, int max) { return s.length() <= max ? s : s.substring(0, max) + "…"; }
}
