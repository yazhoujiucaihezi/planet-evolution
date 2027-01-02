package com.planet.evolution.gameplay;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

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
import com.planet.evolution.ws.WorldBroadcaster;

/**
 * 互动国策抉择卡系统：
 * 每隔 18~28 年（或由玩家文明的涌现事件触发）向玩家推送带 2~3 个利弊选项的抉择卡，
 * 避免“所有事件只是冷冰冰扣数值弹日志”的被动体验。
 */
@Service
public class InteractiveEventService implements GameplayTickHook {

    public record ChoiceOption(String key, String label, String preview, String effectSummary) {}
    public record InteractiveEvent(String id, int year, String category, String title,
            String description, List<ChoiceOption> options) {}
    public record ChooseResult(boolean ok, String message, String chosenLabel) {}
    public record PendingResponse(boolean pending, InteractiveEvent event) {}

    private final World world;
    private final WorldMapper worldMapper;
    private final WorldStateLock stateLock;
    private final PlayerService playerService;
    @Autowired(required = false) private WorldBroadcaster broadcaster;
    private volatile java.util.function.BiConsumer<Long, Integer> autonomyCallback;

    private InteractiveEvent pendingEvent;
    private int nextTriggerYear = 18;
    private int templateCursor = 0;
    private String lastContextualCategory = "";

    private record Template(String category, String title, String description, List<ChoiceOption> options) {}

    private static final List<Template> CONTEXTUAL_TEMPLATES = List.of(
            new Template("CLIMATE_HEAT", "热浪炙烤",
                    "全球变暖导致持续高温干旱，各地农田龟裂，百姓纷纷呼吁朝廷抗旱降碳。",
                    List.of(
                            new ChoiceOption("rain", "人工增雨", "紧急缓解旱情", "工业点 -10 · 农业点 +18 · 民生 +6"),
                            new ChoiceOption("green", "限碳转绿", "压降排放保未来", "工业点 -14 · CO₂ -25ppm · 威望 +15"),
                            new ChoiceOption("subsidy", "农耕补贴", "抚慰受损农户", "农业点 +14 · 民怨 -10 · 工业点 -6"))),
            new Template("CLIMATE_COLD", "严冬寒潮",
                    "凛冽寒潮席卷大陆，作物减产、柴薪紧缺，北方边民告急。",
                    List.of(
                            new ChoiceOption("coal", "燃煤保暖", "保障御寒但增排", "工业点 -8 · 民生 +10 · 民怨 -12 · CO₂ +18ppm"),
                            new ChoiceOption("granary", "开仓渡冬", "稳住粮价与民心", "农业点 -12 · 民生 +8 · 威望 +10"),
                            new ChoiceOption("expedition", "寒地练兵", "严寒砺剑整军", "军事点 +16 · 民怨 +5 · 军力 +5"))),
            new Template("CLIMATE_CARBON", "碳排危机",
                    "烟囱林立遮蔽晴空，大气 CO₂ 浓度突破警戒线，各国使节要求采取行动。",
                    List.of(
                            new ChoiceOption("decarbon", "强制减排", "赢得国际声望", "工业点 -15 · CO₂ -35ppm · 国际信誉 +8"),
                            new ChoiceOption("tax", "征收碳税", "引导绿色转型", "工业点 +14 · 科学点 +10 · 民怨 +8"),
                            new ChoiceOption("ignore", "加速重工", "短期冲高产能", "工业点 +24 · CO₂ +22ppm · 国际信誉 -6"))),
            new Template("WAR_EXHAUSTION", "厌战思潮",
                    "连年紧张对峙与兵役征召令民间怨声载道，主和派与主战派在朝堂激烈交锋。",
                    List.of(
                            new ChoiceOption("pension", "厚赏抚恤", "安抚军民降紧张", "农业点 -12 · 军力 +6 · 民怨 -18 · 紧张度 -8"),
                            new ChoiceOption("rally", "誓师鼓舞", "提振士气重整军备", "文化点 -10 · 军事点 +18 · 威望 +15"),
                            new ChoiceOption("truce", "密使议和", "暂缓剑拔弩张", "紧张度 -22 · 邻国关系 +8 · 国际信誉 +5"))),
            new Template("CREDIBILITY_CRISIS", "盟邦疑云",
                    "我国过往违约举动引发列强忌惮，商路与外交谈判频频受阻。",
                    List.of(
                            new ChoiceOption("apology", "守信誓言", "低头修好挽回信誉", "国际信誉 +18 · 邻国关系 +10 · 威望 -8"),
                            new ChoiceOption("gift", "厚礼睦邻", "重金重修邦交", "工业点 -12 · 国际信誉 +12 · 邻国关系 +12"),
                            new ChoiceOption("defiant", "强权自守", "以实力回应质疑", "军事点 +16 · 威望 +12 · 国际信誉 -8"))),
            new Template("GOLDEN_OPPORTUNITY", "盛世良机",
                    "风调雨顺、文教兴盛，四方来朝，正是规划千秋伟业的黄金窗口。",
                    List.of(
                            new ChoiceOption("expo", "万国博览", "扬名天下促交流", "文化 +40 · 国际信誉 +8 · 科学点 +14"),
                            new ChoiceOption("frontier", "开疆筹资", "积蓄粮产备拓荒", "工业点 +16 · 农业点 +16"),
                            new ChoiceOption("codex", "编修典籍", "总结前贤启后世", "科技 +40 · 威望 +20"))),
            new Template("DOMESTIC_SEPARATISM", "边疆分离公投危机",
                    "高企的民怨令边疆行省掀起自治与独立公投浪潮，地方议会要求中央立刻回应。",
                    List.of(
                            new ChoiceOption("suppress", "武力铁腕镇压", "强行取缔分离议会", "军事点 +10 · 民怨 +8 · 国际信誉 -10 · 威望 +8"),
                            new ChoiceOption("autonomy", "分封自治附庸", "和平改制为宗主附庸国", "边疆转为附庸国 · 民怨 -26 · 民生 +10 · 信誉 +8"),
                            new ChoiceOption("buyoff", "财政让利安抚", "减税拨款收买地方", "工业点 -15 · 农业点 -12 · 民怨 -20 · 文化 +15"))),
            new Template("DOMESTIC_COUP", "总参将领干政危机",
                    "军方高层对朝廷政策极为不满，数名实权将领在都城外集结兵力施压。",
                    List.of(
                            new ChoiceOption("purge", "雷霆清洗军头", "重申文官统军底线", "军事点 -15 · 民怨 +10 · 国际信誉 +6 · 威望 +10"),
                            new ChoiceOption("budget", "扩增军费妥协", "大幅让利换取军方效忠", "军事点 +22 · 农业点 -14 · 民怨 +6 · 军力 +8"),
                            new ChoiceOption("reform", "军政分权改革", "借危机推进现代国防改制", "文化点 -10 · 科技 +20 · 民怨 -8 · 军力 +4"))),
            new Template("DOMESTIC_STRIKE", "全国总罢工与金融挤兑",
                    "底层民众与商界同时陷入恐慌，工厂停摆、钱庄挤兑，全国经济濒临停滞。",
                    List.of(
                            new ChoiceOption("bailout", "央行注资纾困", "牺牲国库存量稳住金融", "工业点 -16 · 民怨 -18 · 民生 +10"),
                            new ChoiceOption("deregulate", "减税松绑谈判", "向商会与工会让利复工", "农业点 -10 · 工业点 +14 · 民怨 -10 · 威望 -5"),
                            new ChoiceOption("crackdown", "强令戒严复工", "军警接管要害工厂", "工业点 +18 · 民怨 +14 · 国际信誉 -8")))
    );

    private static final List<Template> TEMPLATES = List.of(
            new Template("DROUGHT", "旱魃肆虐",
                    "多地连续数月滴雨未降，粮仓告急，流民开始涌向都城。",
                    List.of(
                            new ChoiceOption("relief", "开仓赈灾", "安抚百姓，损耗存粮", "农业点 -15 · 民生 +8 · 民怨 -15"),
                            new ChoiceOption("tax", "强征余粮", "保住国库，激化民怨", "农业点 +10 · 民怨 +12 · 威望 -5"),
                            new ChoiceOption("canal", "兴修水利", "兼顾长远，消耗工业", "工业点 -12 · 农业点 +18 · 民怨 -6"))),
            new Template("UNREST", "民变风潮",
                    "赋税与兵役压得底层百姓喘不过气，市井间传起揭竿而起的流言。",
                    List.of(
                            new ChoiceOption("pacify", "减税安抚", "平息骚动，短期减收", "工业点 -10 · 民生 +10 · 民怨 -22"),
                            new ChoiceOption("reform", "整饬吏治", "提振朝纲，花费文化", "文化点 -12 · 科技 +20 · 民怨 -14"),
                            new ChoiceOption("crush", "铁腕镇压", "强压一时，后患无穷", "军事点 +10 · 民怨 -5 · 人口 -6%"))),
            new Template("SCHOLAR", "奇才来投",
                    "一位精通数理与历法的寒门学者携新学说叩响宫门，朝中守旧派颇有微词。",
                    List.of(
                            new ChoiceOption("patron", "重金礼聘", "加速科研，略有开支", "文化点 -8 · 科学点 +22 · 科技 +35"),
                            new ChoiceOption("academy", "兴办学宫", "惠及后世，培养名望", "工业点 -10 · 文化 +35 · 威望 +25"),
                            new ChoiceOption("decline", "婉言谢绝", "安抚守旧，稳健保守", "民怨 -6 · 资源 +5"))),
            new Template("BORDER", "边境摩擦",
                    "边防斥候回报：邻国商队与巡兵越过界碑，当地豪强请命出兵驱逐。",
                    List.of(
                            new ChoiceOption("protest", "严辞交涉", "维持大局，试探态度", "威望 +12 · 紧张度 +5"),
                            new ChoiceOption("fortify", "筑垒固防", "增强边备，消耗产能", "工业点 -10 · 军力 +6 · 紧张度 -6"),
                            new ChoiceOption("concede", "划界示好", "退让一步，缓和关系", "文化点 +8 · 紧张度 -15 · 邻国关系 +8"))),
            new Template("CARAVAN", "异域商团",
                    "一支远道而来的驼队带来稀罕香料与异国图册，请求在都城互市。",
                    List.of(
                            new ChoiceOption("welcome", "免税迎商", "广开财源，交流见闻", "农业点 +10 · 科学点 +10 · 文化 +15"),
                            new ChoiceOption("tariff", "课以重税", "充盈府库，商旅怨言", "工业点 +18 · 威望 -5"),
                            new ChoiceOption("escort", "派兵护送", "换取情报，花费军费", "军事点 -6 · 科学点 +16 · 邻国关系 +6"))),
            new Template("CULTURE", "思想争鸣",
                    "城中太学与酒馆都在辩论“法度”与“仁政”，百花齐放但也动摇旧礼制。",
                    List.of(
                            new ChoiceOption("open", "兼收并蓄", "催生黄金时代气息", "文化 +45 · 科学点 +12 · 民怨 +4"),
                            new ChoiceOption("codify", "颁行法典", "巩固统治，稳定秩序", "工业点 +10 · 民怨 -12 · 民生 +5"),
                            new ChoiceOption("suppress", "独尊旧学", "稳固正统，压抑创新", "民怨 -8 · 科技 -5 · 威望 +10"))),
            new Template("PLAGUE", "疫病初现",
                    "港口附近出现发热与咳疾，太医建议立刻封城隔离，商贾却苦苦哀求放行。",
                    List.of(
                            new ChoiceOption("quarantine", "果断封控", "伤及贸易，保住人口", "工业点 -12 · 农业点 -8 · 民生 +8"),
                            new ChoiceOption("herbs", "遍求良医", "研习医理，代价高昂", "科学点 +18 · 人口 -3% · 科技 +20"),
                            new ChoiceOption("ignore", "放任不管", "保全眼前，险象环生", "人口 -10% · 民怨 +10"))),
            new Template("MILITARY", "军费争执",
                    "边境诸将联名上书扩军备战，户部却称财政吃紧，请求削减兵额兴修农田。",
                    List.of(
                            new ChoiceOption("army", "优先扩军", "威慑四方，消耗国力", "军事点 +20 · 军力 +8 · 农业点 -10"),
                            new ChoiceOption("farm", "裁兵归农", "休养生息，人口兴旺", "农业点 +20 · 民生 +6 · 军力 -4"),
                            new ChoiceOption("balance", "折中抚恤", "维持现状，略损威望", "工业点 +8 · 民怨 -5"))),
            new Template("HARVEST", "空前丰收",
                    "风调雨顺，粮穗压弯田埂，全国迎来难得的富足之年。",
                    List.of(
                            new ChoiceOption("store", "广建粮仓", "未雨绸缪，稳固根基", "农业点 +25 · 民怨 -8"),
                            new ChoiceOption("feast", "大赦庆典", "扬我国威，凝聚人心", "文化 +30 · 威望 +25 · 民怨 -15"),
                            new ChoiceOption("trade", "余粮换技", "变现发展，加速启蒙", "工业点 +12 · 科学点 +14"))),
            new Template("ETHICS", "技术分歧",
                    "工匠与学者发明了能倍增效率的新器物，却有人担心会夺走大量百姓生计。",
                    List.of(
                            new ChoiceOption("adopt", "全面推广", "飞跃产能，略有动荡", "工业点 +20 · 科技 +30 · 民怨 +6"),
                            new ChoiceOption("subsidize", "扶助转业", "稳步推进，耗费资金", "科学点 +14 · 工业点 +10 · 民怨 -4"),
                            new ChoiceOption("restrict", "限制使用", "保守求稳，错失良机", "民怨 -8 · 科技 -10"))),
            new Template("ENVOY", "密使夜访",
                    "一位不愿透露姓名的异国密使送来一份边防布防图，索要重酬。",
                    List.of(
                            new ChoiceOption("buy", "高价收买", "掌握先机，耗损国库", "工业点 -10 · 军事点 +18 · 科技 +10"),
                            new ChoiceOption("expose", "公开斥逐", "展现信义，赢得好感", "威望 +25 · 邻国关系 +10"),
                            new ChoiceOption("detain", "扣押审讯", "冒险取利，树敌风险", "军事点 +10 · 紧张度 +12"))),
            new Template("FAITH", "新教萌芽",
                    "民间兴起一支新思潮教派，信众乐于互助行善，却不太服从官府号令。",
                    List.of(
                            new ChoiceOption("embrace", "册封护教", "凝聚民心，微损科权", "民生 +8 · 文化 +30 · 民怨 -12"),
                            new ChoiceOption("tolerate", "放任自治", "和谐共处，各安本分", "农业点 +10 · 民怨 -6"),
                            new ChoiceOption("ban", "明令取缔", "维护王权，激起反抗", "军力 +5 · 威望 +10 · 民怨 +10")))
    );

    @Autowired
    public InteractiveEventService(World world, WorldMapper worldMapper, WorldStateLock stateLock,
            @Autowired(required = false) PlayerService playerService) {
        this.world = world;
        this.worldMapper = worldMapper;
        this.stateLock = stateLock == null ? new WorldStateLock() : stateLock;
        this.playerService = playerService;
    }

    public void setBroadcaster(WorldBroadcaster broadcaster) {
        this.broadcaster = broadcaster;
    }

    public void setAutonomyCallback(java.util.function.BiConsumer<Long, Integer> cb) {
        this.autonomyCallback = cb;
    }

    @Override
    public void onTick(int year) {
        InteractiveEvent created = stateLock.withWriteLock(() -> {
            if (pendingEvent != null || year < nextTriggerYear) return null;
            Civilization player = findPlayer(null);
            if (player == null || player.getPopulation() <= 0) return null;
            nextTriggerYear = year + 18 + ThreadLocalRandom.current().nextInt(11);
            Template tpl = pickContextualTemplate(player);
            if (tpl != null) {
                lastContextualCategory = tpl.category();
            } else {
                lastContextualCategory = "";
                tpl = TEMPLATES.get(templateCursor % TEMPLATES.size());
                templateCursor++;
            }
            InteractiveEvent ev = new InteractiveEvent(
                    "IEV-" + UUID.randomUUID().toString().substring(0, 8),
                    year, tpl.category(), tpl.title(), tpl.description(), tpl.options());
            pendingEvent = ev;
            return ev;
        });
        if (created != null && broadcaster != null) {
            broadcaster.broadcastInteractiveEvent(created);
        }
    }

    private Template pickContextualTemplate(Civilization player) {
        Planet planet = world.getPlanet();
        if (planet != null) {
            String phase = planet.getClimatePhase();
            if ((planet.isNuclearWinterActive() || planet.isIceAgeCrisisActive()
                    || "ICE_AGE".equals(phase) || "COOLING".equals(phase))
                    && !"CLIMATE_COLD".equals(lastContextualCategory)) {
                return findContextual("CLIMATE_COLD");
            }
            if (("EXTREME_HEAT".equals(phase) || "WARMING".equals(phase))
                    && !"CLIMATE_HEAT".equals(lastContextualCategory)) {
                return findContextual("CLIMATE_HEAT");
            }
            if (planet.getCarbonLevel() >= 380.0
                    && !"CLIMATE_CARBON".equals(lastContextualCategory)) {
                return findContextual("CLIMATE_CARBON");
            }
        }
        if (player.getCredibility() < 60 && !"CREDIBILITY_CRISIS".equals(lastContextualCategory)) {
            return findContextual("CREDIBILITY_CRISIS");
        }
        if (player.getTension() >= 45 && !"WAR_EXHAUSTION".equals(lastContextualCategory)) {
            return findContextual("WAR_EXHAUSTION");
        }
        boolean warmOptimum = planet != null && planet.getActiveClimateAnomaly().contains("大暖期");
        if ((player.getCulture() >= 60 || warmOptimum)
                && !"GOLDEN_OPPORTUNITY".equals(lastContextualCategory)) {
            return findContextual("GOLDEN_OPPORTUNITY");
        }
        return null;
    }

    private static Template findContextual(String category) {
        for (Template t : CONTEXTUAL_TEMPLATES) {
            if (t.category().equalsIgnoreCase(category)) return t;
        }
        return null;
    }

    /** 由 EvolutionEngine 在玩家文明触发重大涌现事件时优先拉起互动抉择卡。 */
    public boolean triggerForPlayer(String category, int year) {
        InteractiveEvent created = stateLock.withWriteLock(() -> {
            if (pendingEvent != null) return null;
            Template tpl = findContextual(category);
            if (tpl == null) {
                tpl = TEMPLATES.stream()
                        .filter(t -> t.category().equalsIgnoreCase(category))
                        .findFirst().orElse(TEMPLATES.get(0));
            }
            InteractiveEvent ev = new InteractiveEvent(
                    "IEV-" + UUID.randomUUID().toString().substring(0, 8),
                    year, tpl.category(), tpl.title(), tpl.description(), tpl.options());
            pendingEvent = ev;
            nextTriggerYear = Math.max(nextTriggerYear, year + 15);
            return ev;
        });
        if (created != null) {
            if (broadcaster != null) broadcaster.broadcastInteractiveEvent(created);
            return true;
        }
        return false;
    }

    public PendingResponse getPending() {
        return stateLock.withReadLock(() -> new PendingResponse(pendingEvent != null, pendingEvent));
    }

    public ChooseResult choose(String sessionId, String eventId, String optionKey) {
        if (optionKey == null || optionKey.isBlank()) {
            return new ChooseResult(false, "请选择一个决策选项", null);
        }
        return stateLock.withWriteLock(() -> {
            if (pendingEvent == null) {
                return new ChooseResult(false, "当前没有待处理的国策抉择", null);
            }
            if (eventId != null && !eventId.isBlank() && !pendingEvent.id().equals(eventId.trim())) {
                return new ChooseResult(false, "该抉择卡已失效", null);
            }
            Civilization p = findPlayer(sessionId);
            if (p == null || p.getPopulation() <= 0) {
                pendingEvent = null;
                return new ChooseResult(false, "找不到存活的玩家文明", null);
            }
            ChoiceOption opt = pendingEvent.options().stream()
                    .filter(o -> o.key().equalsIgnoreCase(optionKey.trim()))
                    .findFirst().orElse(null);
            if (opt == null) {
                return new ChooseResult(false, "无效的选项：" + optionKey, null);
            }
            String title = pendingEvent.title();
            String cat = pendingEvent.category();
            applyOptionEffect(p, cat, opt.key());
            int year = world.getYear();
            pendingEvent = null;
            String summary = "【国策抉择·" + title + "】" + p.getName() + " 选择「" + opt.label() + "」（" + opt.effectSummary() + "）";
            if (worldMapper != null) {
                worldMapper.insertEvent(new GameEvent(year, EventType.PLAYER_COMMAND, summary, 70));
            }
            return new ChooseResult(true, "已执行「" + opt.label() + "」：" + opt.effectSummary(), opt.label());
        });
    }

    private void applyOptionEffect(Civilization p, String cat, String key) {
        switch (cat + ":" + key) {
            case "DROUGHT:relief" -> { addPt(p, Civilization.POINT_FOOD, -15); p.setWelfare(p.getWelfare() + 8); p.addUnrest(-15); }
            case "DROUGHT:tax" -> { addPt(p, Civilization.POINT_FOOD, 10); p.addUnrest(12); p.addPrestige(-5); }
            case "DROUGHT:canal" -> { addPt(p, Civilization.POINT_PRODUCTION, -12); addPt(p, Civilization.POINT_FOOD, 18); p.addUnrest(-6); }
            case "UNREST:pacify" -> { addPt(p, Civilization.POINT_PRODUCTION, -10); p.setWelfare(p.getWelfare() + 10); p.addUnrest(-22); }
            case "UNREST:reform" -> { addPt(p, Civilization.POINT_CULTURE, -12); p.gainTech(20); p.addUnrest(-14); }
            case "UNREST:crush" -> { addPt(p, Civilization.POINT_MILITARY, 10); p.addUnrest(-5); scalePop(p, 0.94); }
            case "SCHOLAR:patron" -> { addPt(p, Civilization.POINT_CULTURE, -8); addPt(p, Civilization.POINT_SCIENCE, 22); p.gainTech(35); }
            case "SCHOLAR:academy" -> { addPt(p, Civilization.POINT_PRODUCTION, -10); p.addCulture(35); p.addPrestige(25); }
            case "SCHOLAR:decline" -> { p.addUnrest(-6); p.setResource(p.getResource() + 5); }
            case "BORDER:protest" -> { p.addPrestige(12); p.addTension(5); }
            case "BORDER:fortify" -> { addPt(p, Civilization.POINT_PRODUCTION, -10); p.setMilitary(p.getMilitary() + 6); p.addTension(-6); }
            case "BORDER:concede" -> { addPt(p, Civilization.POINT_CULTURE, 8); p.addTension(-15); adjustNeighborRelations(p, 8); }
            case "CARAVAN:welcome" -> { addPt(p, Civilization.POINT_FOOD, 10); addPt(p, Civilization.POINT_SCIENCE, 10); p.addCulture(15); }
            case "CARAVAN:tariff" -> { addPt(p, Civilization.POINT_PRODUCTION, 18); p.addPrestige(-5); }
            case "CARAVAN:escort" -> { addPt(p, Civilization.POINT_MILITARY, -6); addPt(p, Civilization.POINT_SCIENCE, 16); adjustNeighborRelations(p, 6); }
            case "CULTURE:open" -> { p.addCulture(45); addPt(p, Civilization.POINT_SCIENCE, 12); p.addUnrest(4); }
            case "CULTURE:codify" -> { addPt(p, Civilization.POINT_PRODUCTION, 10); p.addUnrest(-12); p.setWelfare(p.getWelfare() + 5); }
            case "CULTURE:suppress" -> { p.addUnrest(-8); p.setTechLevel(Math.max(0, p.getTechLevel() - 5)); p.addPrestige(10); }
            case "PLAGUE:quarantine" -> { addPt(p, Civilization.POINT_PRODUCTION, -12); addPt(p, Civilization.POINT_FOOD, -8); p.setWelfare(p.getWelfare() + 8); }
            case "PLAGUE:herbs" -> { addPt(p, Civilization.POINT_SCIENCE, 18); scalePop(p, 0.97); p.gainTech(20); }
            case "PLAGUE:ignore" -> { scalePop(p, 0.90); p.addUnrest(10); }
            case "MILITARY:army" -> { addPt(p, Civilization.POINT_MILITARY, 20); p.setMilitary(p.getMilitary() + 8); addPt(p, Civilization.POINT_FOOD, -10); }
            case "MILITARY:farm" -> { addPt(p, Civilization.POINT_FOOD, 20); p.setWelfare(p.getWelfare() + 6); p.setMilitary(p.getMilitary() - 4); }
            case "MILITARY:balance" -> { addPt(p, Civilization.POINT_PRODUCTION, 8); p.addUnrest(-5); }
            case "HARVEST:store" -> { addPt(p, Civilization.POINT_FOOD, 25); p.addUnrest(-8); }
            case "HARVEST:feast" -> { p.addCulture(30); p.addPrestige(25); p.addUnrest(-15); }
            case "HARVEST:trade" -> { addPt(p, Civilization.POINT_PRODUCTION, 12); addPt(p, Civilization.POINT_SCIENCE, 14); }
            case "ETHICS:adopt" -> { addPt(p, Civilization.POINT_PRODUCTION, 20); p.gainTech(30); p.addUnrest(6); }
            case "ETHICS:subsidize" -> { addPt(p, Civilization.POINT_SCIENCE, 14); addPt(p, Civilization.POINT_PRODUCTION, 10); p.addUnrest(-4); }
            case "ETHICS:restrict" -> { p.addUnrest(-8); p.setTechLevel(Math.max(0, p.getTechLevel() - 10)); }
            case "ENVOY:buy" -> { addPt(p, Civilization.POINT_PRODUCTION, -10); addPt(p, Civilization.POINT_MILITARY, 18); p.gainTech(10); }
            case "ENVOY:expose" -> { p.addPrestige(25); adjustNeighborRelations(p, 10); }
            case "ENVOY:detain" -> { addPt(p, Civilization.POINT_MILITARY, 10); p.addTension(12); }
            case "FAITH:embrace" -> { p.setWelfare(p.getWelfare() + 8); p.addCulture(30); p.addUnrest(-12); }
            case "FAITH:tolerate" -> { addPt(p, Civilization.POINT_FOOD, 10); p.addUnrest(-6); }
            case "FAITH:ban" -> { p.setMilitary(p.getMilitary() + 5); p.addPrestige(10); p.addUnrest(10); }
            case "CLIMATE_HEAT:rain" -> { addPt(p, Civilization.POINT_PRODUCTION, -10); addPt(p, Civilization.POINT_FOOD, 18); p.setWelfare(p.getWelfare() + 6); }
            case "CLIMATE_HEAT:green" -> { addPt(p, Civilization.POINT_PRODUCTION, -14); adjustCarbon(-25.0); p.addPrestige(15); }
            case "CLIMATE_HEAT:subsidy" -> { addPt(p, Civilization.POINT_FOOD, 14); p.addUnrest(-10); addPt(p, Civilization.POINT_PRODUCTION, -6); }
            case "CLIMATE_COLD:coal" -> { addPt(p, Civilization.POINT_PRODUCTION, -8); p.setWelfare(p.getWelfare() + 10); p.addUnrest(-12); adjustCarbon(18.0); }
            case "CLIMATE_COLD:granary" -> { addPt(p, Civilization.POINT_FOOD, -12); p.setWelfare(p.getWelfare() + 8); p.addPrestige(10); }
            case "CLIMATE_COLD:expedition" -> { addPt(p, Civilization.POINT_MILITARY, 16); p.addUnrest(5); p.setMilitary(p.getMilitary() + 5); }
            case "CLIMATE_CARBON:decarbon" -> { addPt(p, Civilization.POINT_PRODUCTION, -15); adjustCarbon(-35.0); p.adjustCredibility(8); }
            case "CLIMATE_CARBON:tax" -> { addPt(p, Civilization.POINT_PRODUCTION, 14); addPt(p, Civilization.POINT_SCIENCE, 10); p.addUnrest(8); }
            case "CLIMATE_CARBON:ignore" -> { addPt(p, Civilization.POINT_PRODUCTION, 24); adjustCarbon(22.0); p.adjustCredibility(-6); }
            case "WAR_EXHAUSTION:pension" -> { addPt(p, Civilization.POINT_FOOD, -12); p.setMilitary(p.getMilitary() + 6); p.addUnrest(-18); p.addTension(-8); }
            case "WAR_EXHAUSTION:rally" -> { addPt(p, Civilization.POINT_CULTURE, -10); addPt(p, Civilization.POINT_MILITARY, 18); p.addPrestige(15); }
            case "WAR_EXHAUSTION:truce" -> { p.addTension(-22); adjustNeighborRelations(p, 8); p.adjustCredibility(5); }
            case "CREDIBILITY_CRISIS:apology" -> { p.adjustCredibility(18); adjustNeighborRelations(p, 10); p.addPrestige(-8); }
            case "CREDIBILITY_CRISIS:gift" -> { addPt(p, Civilization.POINT_PRODUCTION, -12); p.adjustCredibility(12); adjustNeighborRelations(p, 12); }
            case "CREDIBILITY_CRISIS:defiant" -> { addPt(p, Civilization.POINT_MILITARY, 16); p.addPrestige(12); p.adjustCredibility(-8); }
            case "GOLDEN_OPPORTUNITY:expo" -> { p.addCulture(40); p.adjustCredibility(8); addPt(p, Civilization.POINT_SCIENCE, 14); }
            case "GOLDEN_OPPORTUNITY:frontier" -> { addPt(p, Civilization.POINT_PRODUCTION, 16); addPt(p, Civilization.POINT_FOOD, 16); }
            case "GOLDEN_OPPORTUNITY:codex" -> { p.gainTech(40); p.addPrestige(20); }
            case "DOMESTIC_SEPARATISM:suppress" -> { addPt(p, Civilization.POINT_MILITARY, 10); p.addUnrest(8); p.adjustCredibility(-10); p.addPrestige(8); }
            case "DOMESTIC_SEPARATISM:autonomy" -> {
                p.addUnrest(-26);
                p.setWelfare(p.getWelfare() + 10);
                p.adjustCredibility(8);
                if (p.getTerritory().size() >= 2 && autonomyCallback != null) {
                    int rid = p.getTerritory().get(p.getTerritory().size() - 1);
                    autonomyCallback.accept(p.getId(), rid);
                }
            }
            case "DOMESTIC_SEPARATISM:buyoff" -> { addPt(p, Civilization.POINT_PRODUCTION, -15); addPt(p, Civilization.POINT_FOOD, -12); p.addUnrest(-20); p.addCulture(15); }
            case "DOMESTIC_COUP:purge" -> { addPt(p, Civilization.POINT_MILITARY, -15); p.addUnrest(10); p.adjustCredibility(6); p.addPrestige(10); }
            case "DOMESTIC_COUP:budget" -> { addPt(p, Civilization.POINT_MILITARY, 22); addPt(p, Civilization.POINT_FOOD, -14); p.addUnrest(6); p.setMilitary(p.getMilitary() + 8); }
            case "DOMESTIC_COUP:reform" -> { addPt(p, Civilization.POINT_CULTURE, -10); p.gainTech(20); p.addUnrest(-8); p.setMilitary(p.getMilitary() + 4); }
            case "DOMESTIC_STRIKE:bailout" -> { addPt(p, Civilization.POINT_PRODUCTION, -16); p.addUnrest(-18); p.setWelfare(p.getWelfare() + 10); }
            case "DOMESTIC_STRIKE:deregulate" -> { addPt(p, Civilization.POINT_FOOD, -10); addPt(p, Civilization.POINT_PRODUCTION, 14); p.addUnrest(-10); p.addPrestige(-5); }
            case "DOMESTIC_STRIKE:crackdown" -> { addPt(p, Civilization.POINT_PRODUCTION, 18); p.addUnrest(14); p.adjustCredibility(-8); }
            default -> p.addPrestige(5);
        }
    }

    private void adjustCarbon(double delta) {
        Planet planet = world.getPlanet();
        if (planet != null) {
            planet.setCarbonLevel(planet.getCarbonLevel() + delta);
        }
    }

    private void addPt(Civilization p, String type, int delta) {
        if (delta >= 0) p.addPoints(type, delta);
        else p.addPoints(type, -Math.min(p.getPoints(type), -delta));
    }

    private void scalePop(Civilization p, double factor) {
        p.setPopulation(Math.max(100L, Math.round(p.getPopulation() * factor)));
    }

    private void adjustNeighborRelations(Civilization p, int delta) {
        for (Civilization other : world.aliveCivilizations()) {
            if (other.getId() != p.getId() && (world.borderRegionBetween(p, other) != null || world.borderRegionBetween(other, p) != null)) {
                p.adjustRelation(other.getId(), delta);
                other.adjustRelation(p.getId(), delta);
            }
        }
    }

    private Civilization findPlayer(String sessionId) {
        int cid = playerService != null ? playerService.resolveCivId(sessionId) : 1;
        return world.findCivilization(cid <= 0 ? 1L : cid);
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            pendingEvent = null;
            nextTriggerYear = 18;
            templateCursor = 0;
            lastContextualCategory = "";
        });
    }

    public record Snapshot(InteractiveEvent pendingEvent, int nextTriggerYear, int templateCursor) {}

    @Override
    public String stateKey() { return "interactive_events"; }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> new Snapshot(pendingEvent, nextTriggerYear, templateCursor));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper mapper) {
        if (node == null || node.isNull()) return;
        try {
            Snapshot snap = mapper.treeToValue(node, Snapshot.class);
            if (snap == null) return;
            stateLock.withWriteLock(() -> {
                pendingEvent = snap.pendingEvent();
                nextTriggerYear = Math.max(1, snap.nextTriggerYear());
                templateCursor = Math.max(0, snap.templateCursor());
            });
        } catch (Exception ignored) {}
    }
}
