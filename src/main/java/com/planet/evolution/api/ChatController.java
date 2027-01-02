package com.planet.evolution.api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.ai.AiNarrator;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.gameplay.BlocAndIntelService;
import com.planet.evolution.gameplay.ChronicleCouncilArenaService;
import com.planet.evolution.gameplay.CourtHeroService;
import com.planet.evolution.gameplay.CreationForgeService;
import com.planet.evolution.gameplay.DiplomacyEvaluator;
import com.planet.evolution.gameplay.DiplomacyIntrigueService;
import com.planet.evolution.gameplay.DiplomaticSummitService;
import com.planet.evolution.gameplay.GlobalMarketService;
import com.planet.evolution.gameplay.GovernanceService;
import com.planet.evolution.gameplay.MacroEconomyService;
import com.planet.evolution.gameplay.PublicOpinionMediaService;
import com.planet.evolution.gameplay.MilitaryDoctrineService;
import com.planet.evolution.gameplay.StateOfUnionService;
import com.planet.evolution.gameplay.SecurityCouncilService;
import com.planet.evolution.gameplay.SpaceAgencyService;
import com.planet.evolution.gameplay.CyberFinanceService;
import com.planet.evolution.gameplay.RegionalGovernanceService;
import com.planet.evolution.gameplay.StrategicProgramService;
import com.planet.evolution.gameplay.TradeGeoWarService;
import com.planet.evolution.mapper.WorldMapper;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Memory;
import com.planet.evolution.model.Player;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.ChatRoomService;
import com.planet.evolution.service.ClockService;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.EvolutionEngine;
import com.planet.evolution.simulation.GameEvent;
import com.planet.evolution.simulation.MajorEventRules;
import com.planet.evolution.simulation.TechNode;
import com.planet.evolution.simulation.TechTree;
import com.planet.evolution.simulation.TerrainCalculator;
import com.planet.evolution.ws.WorldBroadcaster;

/** 玩家自然语言指挥、混乱度、AI/PvP 外交与多人聊天接口。 */
@RestController
@RequestMapping("/api")
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);
    private static final Pattern SPEED_FAST_PATH_PATTERN = Pattern.compile(
            "^(?:(?:速度|倍速|调速)\\s*(\\d{1,3})\\s*(?:x|X|倍|倍速)?|(\\d{1,3})\\s*(?:x|X|倍|倍速))$");
    private static final Pattern RENAME_FAST_PATH_PATTERN = Pattern.compile(
            "^(?:改国号为|国号改为|改名为|更名为|国家改名为)\\s*([^\\s，,。！!]{1,20})$");
    private static final Pattern CAPITAL_FAST_PATH_PATTERN = Pattern.compile(
            "^(?:迁都至|迁都到|迁都)\\s*([^\\s，,。！!]{1,16})$");
    private static final Pattern DECREE_FAST_PATH_PATTERN = Pattern.compile(
            "^(?:颁布政令|颁布法案|下令颁布|颁布国策)[:：\\s]+(.{2,160})$");
    private static final Pattern EMERGENCY_BOND_PATTERN = Pattern.compile("^(?:发行)?(?:主权|战争)?国债$");
    private static final Pattern GENERAL_MOB_PATTERN = Pattern.compile("^(?:发布|启动)?全国总动员$");
    private static final Pattern MARTIAL_LAW_PATTERN = Pattern.compile("^(?:宣布|开启|解除)?全国戒严$");
    private static final Pattern ULTIMATUM_FAST_PATH_PATTERN = Pattern.compile(
            "^(?:向|对)([^\\s，,。！!]{1,16}?)(?:发出最后通牒|逼迫称臣|通牒割地|勒索纳贡)(.*)$");
    private static final Pattern REGIME_FAST_PATH_PATTERN = Pattern.compile(
            "^(?:修宪|改制为|实行|改为)(议会共和制|共和制|联邦制|中央帝国制|帝国制|技术官僚制|人民公社制|公社制)$");
    private static final Pattern CREATE_BLOC_PATTERN = Pattern.compile(
            "^(?:成立|创建|建立)(防务|贸易|科研|霸权)?(?:集团|同盟|公约)[:：\\s]+(.{2,20})$");
    private static final Pattern JOINT_EXERCISE_PATTERN = Pattern.compile("^(?:举行|开展|发起)?联合军演$");
    private static final Pattern COVERT_FAST_PATH_PATTERN = Pattern.compile(
            "^(?:对|向)([^\\s，,。！!]{1,16}?)(窃取科技|策动内乱|颜色革命|网络破坏|瘫痪设施).*$");
    private static final Pattern RATE_FAST_PATH_PATTERN = Pattern.compile(
            "^(?:央行)?(?:加息|降息|调息)(?:至|到)?\\s*(\\d{1,2}(?:\\.\\d)?)%?$");
    private static final Pattern QE_FAST_PATH_PATTERN = Pattern.compile("^(?:启动|开启)?(?:量化宽松|印钞|QE)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMMODITY_TRADE_PATTERN = Pattern.compile(
            "^(买入|卖出|抛售)(\\d{1,2})?(?:单位|份)?(石油|能源|金属|钢铁|粮食|铀|核燃料|芯片)$");
    private static final Pattern SUMMIT_CONVENE_PATTERN = Pattern.compile(
            "^(?:召开|举办|发起)(?:全球|国际|世界)?(气候|军控|核裁军|经济|安全)峰会$");
    private static final Pattern MEDIATE_FAST_PATH_PATTERN = Pattern.compile(
            "^(?:斡旋|调停)([^\\s，,。！!]{1,16}?)(?:与|和)([^\\s，,。！!]{1,16}?)(?:停火|停战|讲和|冲突)?$");
    private static final Pattern BUDGET_PRESET_PATTERN = Pattern.compile(
            "^(?:预算|财政)(?:切换为|设为|调整为|改为)(均衡发展|战时军工|科教兴国|福利社会|基建狂魔)$");
    private static final Pattern CUSTOM_PLAN_PATTERN = Pattern.compile(
            "^(?:启动|发起|制定)五年计划[:：\\s]+(.{2,24})$");
    private static final Pattern PROGRAM_LAUNCH_PATTERN = Pattern.compile(
            "^(?:启动|开建|建设)(高铁|芯片|绿电|登月|航天|反导|智算|量子)(?:工程|专项|计划)?$");
    private static final Pattern NUCLEAR_ACTION_PATTERN = Pattern.compile(
            "^(建造战略核弹头|建造核弹头|造核弹|核试验威慑|进行核试验|销毁核弹头)$");
    private static final Pattern REGION_ZONE_PATTERN = Pattern.compile(
            "^(?:在|将|把)([^\\s，,。！!]{1,16}?)(?:设立|设为|划为|改为)(经济特区|自由港|边防战区|战区|特别行政区|自治区|生态粮仓|常规行省)$");
    private static final Pattern REGION_RENAME_PATTERN = Pattern.compile(
            "^(?:行省|地区|将)([^\\s，,。！!]{1,16}?)(?:改名为|更名为)([^\\s，,。！!]{1,20})$");
    private static final Pattern MEDIA_STANCE_PATTERN = Pattern.compile(
            "^(?:新闻|媒体)(?:政策)?(?:切换为|设为|改为)(新闻自由|公共广电|国家喉舌)$");
    private static final Pattern REFERENDUM_PATTERN = Pattern.compile(
            "^(?:举行|发起|召开)(减税|国防|绿色转型|宪政改革)公投$");
    private static final Pattern WORLD_EXPO_PATTERN = Pattern.compile(
            "^(?:举办|召开)(?:世界博览会|国际文化节|世博会)$");
    private static final Pattern MIL_DOCTRINE_PATTERN = Pattern.compile(
            "^(?:国防|军事)(?:学说|战略)?(?:切换为|设为|改为)(本土防御|机械化突击|蓝水投送|无人机网电)$");
    private static final Pattern MIL_CONSCRIPTION_PATTERN = Pattern.compile(
            "^(?:兵役|征兵)(?:制度)?(?:切换为|设为|改为)(职业志愿兵|混合义务兵|战时总动员)$");
    private static final Pattern MIL_EXERCISE_PATTERN = Pattern.compile(
            "^(?:举行|开展|启动)(三军联合演习|联合军演|战略巡航|远洋巡航)$");
    private static final Pattern SOTU_ADDRESS_PATTERN = Pattern.compile(
            "^(?:发表|宣读)国情咨文(?:[:：\\s]+(经济振兴|强军威慑|科教兴国|绿色和谐|大国外交))?$");
    private static final Pattern SOTU_BRIEFING_PATTERN = Pattern.compile(
            "^(?:查看|汇报)(?:国情简报|每日简报|国家总览)$");
    private static final Pattern COUNCIL_CHARTER_PATTERN = Pattern.compile(
            "^(?:安理会|联合国)(?:提案|表决)(核不扩散|气候减排|自由贸易)$");
    private static final Pattern COUNCIL_SANCTION_PATTERN = Pattern.compile(
            "^(?:安理会|联合国)制裁([^\\s，,。！!]{1,16})$");
    private static final Pattern SPACE_LAUNCH_PATTERN = Pattern.compile(
            "^(?:发射|启动|建设)(人造卫星|卫星导航|低轨星链|空间站|月球基地|火星基地)$");
    private static final Pattern CYBER_CBDC_PATTERN = Pattern.compile(
            "^(启用|发行|关闭)(?:央行数字货币|数字法币|CBDC)$");
    private static final Pattern CYBER_COMPUTE_PATTERN = Pattern.compile(
            "^(?:升级|扩建)(?:国家算力|智算中心|主权云)$");
    private static final Pattern DIPLOMACY_FAST_PATH_PATTERN = Pattern.compile(
            "^(?:我想|请|帮我|我要|与|跟|向|对)?\\s*(?:与|跟|向|对)?\\s*([^\\s，,。！!]{1,16})\\s*(结盟|缔盟|同盟|通商|贸易|媾和|停战|求和|宣战|开战)$");

    private static final long PLAYER_CIV_ID = 1L;
    private static final long LOCK_WAIT_MS = 500L, LOCK_RETRY_MS = 50L;
    private static final int DEVELOP_TECH_GAIN = 50, DEVELOP_TECH_SCIENCE_GAIN = 20;
    private static final int PRESTIGE_WIN_WAR = 30, RARITY_ATTACK = 70, RARITY_PEACEFUL = 50, RARITY_NUKE = 100, RARITY_CRASH = 70;
    private static final int NUKE_TECH_REQUIRED = 7000, PROMPT_EVENT_LIMIT = 12, PILLAR_DELTA_LIMIT = 10, AI_REPLY_PREVIEW_CHARS = 200;
    private static final long FREE_TECH_LIMIT = 5000L, FREE_POP_LIMIT = 1_000_000L, FREE_STOCK_LIMIT = 5_000_000L;
    private static final int DIP_WAR_REL = -20, DIP_MILD_REJECT = -5, DIP_HARSH_REJECT = -10, DIP_TRADE_GAIN = 5;
    private static final double DIP_AID_COST = 0.95;
    private static final String STANCE_AGREE = "agree", STANCE_REJECT = "reject", STANCE_WAR = "war";
    private static final String BUSY_MSG = "世界正忙，请重试", INTERRUPTED_MSG = "操作被中断，请重试";
    private static final String NO_CIV_MSG = "找不到你控制的文明（可能还没分配、尚未诞生或已灭亡）";
    private static final Set<String> KNOWN_ACTIONS = Set.of(
            "ask", "attack", "nuke", "expand", "develop_tech", "research", "list_research", "diplomacy", "propose_diplomacy", "free");

    private record CapabilityGate(String requiredNodeId, String label, List<String> keywords) {}
    private static final List<CapabilityGate> CAPABILITY_GATES = List.of(
            new CapabilityGate("spc_rocket", "星际航行", List.of("星际航行", "月球基地", "飞出太阳系", "殖民火星", "曲率")),
            new CapabilityGate("spc_satellite", "卫星与空间站", List.of("卫星", "空间站")),
            new CapabilityGate("mil_nuke", "核弹", List.of("核弹", "核武器", "核打击")),
            new CapabilityGate("spc_rocket", "火箭", List.of("火箭", "飞出地球", "飞出大气层", "进入太空", "上太空", "航天", "登月")),
            new CapabilityGate("eco_automation", "电力与汽车", List.of("电力", "发电", "汽车", "内燃机", "电报")),
            new CapabilityGate("eco_railway", "蒸汽机与铁路", List.of("蒸汽机", "铁路", "火车")),
            new CapabilityGate("spc_compass", "火药与大航海", List.of("火药", "大航海", "远洋", "印刷")),
            new CapabilityGate("eco_factory", "冶金与城市", List.of("冶金", "钢铁", "城市", "长城", "铸剑")),
            new CapabilityGate("eco_agriculture", "农业与文字", List.of("农业", "灌溉")),
            new CapabilityGate("soc_philosophy", "文字与车轮", List.of("文字", "房屋", "车轮")));

    private static final String COMMAND_SYSTEM_PROMPT = """
            你是星球演化模拟器的指令翻译器。把玩家一句话翻译成单个 JSON 对象，只输出 JSON，不要解释或代码块。
            格式：{"action":"ask|attack|nuke|expand|develop_tech|research|list_research|diplomacy|propose_diplomacy|free","scope":"ALL|STRONGEST|WEAKEST|NEIGHBOR|SELF|ONE|UNKNOWN","target":"","reply":"","stance":"","diplomacyAction":"alliance|trade|peace|war","failed":false,"reason":"","narrative":"","effects":{"tech":0,"population":0,"food":0,"resources":0},"newRegions":[],"event":"","pillars":{"science":0,"welfare":0,"resource":0,"military":0},"renameTo":"","moveCapitalTo":"","points":{"food":0,"production":0,"science":0,"military":0,"culture":0},"stateDeltas":{"unrest":0,"credibility":0,"prestige":0,"culture":0,"carbon":0},"relationChanges":[{"target":"","delta":0}],"instigate":{"civA":"","civB":"","delta":0},"decree":null,"raw":""}
            规则：
            1. action 只能选 ask(提问)/attack(进攻接壤文明)/nuke(核打击)/expand(占领相邻无主地)/develop_tech(发展科技)/research(点名研究具体科技)/list_research(查看可研究科技)/diplomacy(仅存在待回应外交时)/propose_diplomacy(主动发起结盟/通商/媾和/宣战，绝不能归为free)/free(其他一切现实治国与自由行动，绝不输出unknown)。
            2. scope: ALL/STRONGEST/WEAKEST/NEIGHBOR/SELF/ONE/UNKNOWN；禁止输出文明id列表；仅 scope=ONE 时填 target。
            3. research 必须带具体中文科技名（优先使用「可研究」列表），只说「研究」没带名字归为 list_research。
            4. diplomacy 的 stance 仅填 agree/reject/war；propose_diplomacy 的 diplomacyAction 仅填 alliance/trade/peace/war，target 填对方文明名。
            5. 凡是要求「结盟/同盟/通商/停战/媾和/宣战」的语句一律必须输出 propose_diplomacy，严禁用 free 口头编造结盟成功。
            6. free 支持真实治国：改国号填 renameTo，迁都填 moveCapitalTo，调整五维资源点填 points(各±30)，调整民怨/信誉/威望/文化/全球碳排放填 stateDeltas(unrest±25,credibility±20,prestige±30,culture±40,carbon±50)，调整与他国关系填 relationChanges(delta±30)，挑拨离间甲乙两国填 instigate(civA,civB,delta-35..15)。若玩家颁布长期政策/制度/法案，填写 decree:{"title":"12字内标题","summary":"30字内双刃剑影响","foodPerYear":-2..3,"prodPerYear":-2..3,"sciPerYear":-2..3,"milPerYear":-2..3,"culPerYear":-2..3,"unrestPer5Yr":-3..4,"carbonPerYear":-2..2,"durationYears":0或10..60}。
            7. pillars 为 -10~+10 整数；ask 与 list_research 四柱全 0。
            8. 统计类提问直接引用状态里的数字，不要估算；ask 的回答写在 reply 字段。
            """;

    private final World world;
    private final EvolutionEngine engine;
    private final AiNarrator aiNarrator;
    private final WorldMapper worldMapper;
    private final ObjectMapper objectMapper;
    private final PlayerService playerService;
    private final WorldStateLock stateLock;
    @Autowired(required = false) private ChatRoomService chatRoomService;
    @Autowired(required = false) private WorldBroadcaster broadcaster;
    @Autowired(required = false) private ClockService clockService;
    @Autowired(required = false) private CreationForgeService creationForge;
    @Autowired(required = false) private DiplomacyIntrigueService intrigueService;
    @Autowired(required = false) private DiplomacyEvaluator diplomacyEvaluator;
    @Autowired(required = false) private TradeGeoWarService tradeGeoWar;
    @Autowired(required = false) private ChronicleCouncilArenaService councilService;
    @Autowired(required = false) private CourtHeroService courtHeroService;
    @Autowired(required = false) private GovernanceService governanceService;
    @Autowired(required = false) private BlocAndIntelService blocAndIntelService;
    @Autowired(required = false) private MacroEconomyService macroEconomyService;
    @Autowired(required = false) private GlobalMarketService globalMarketService;
    @Autowired(required = false) private DiplomaticSummitService diplomaticSummitService;
    @Autowired(required = false) private StrategicProgramService strategicProgramService;
    @Autowired(required = false) private RegionalGovernanceService regionalGovernanceService;
    @Autowired(required = false) private PublicOpinionMediaService publicOpinionMediaService;
    @Autowired(required = false) private MilitaryDoctrineService militaryDoctrineService;
    @Autowired(required = false) private StateOfUnionService stateOfUnionService;
    @Autowired(required = false) private SecurityCouncilService securityCouncilService;
    @Autowired(required = false) private SpaceAgencyService spaceAgencyService;
    @Autowired(required = false) private CyberFinanceService cyberFinanceService;

    public void setChatRoomService(ChatRoomService s) { this.chatRoomService = s; }
    public void setBroadcaster(WorldBroadcaster b) { this.broadcaster = b; }
    public void setClockService(ClockService c) { this.clockService = c; }
    public void setCreationForge(CreationForgeService f) { this.creationForge = f; }
    public void setIntrigueService(DiplomacyIntrigueService i) { this.intrigueService = i; }
    public void setDiplomacyEvaluator(DiplomacyEvaluator e) { this.diplomacyEvaluator = e; }
    public void setTradeGeoWar(TradeGeoWarService t) { this.tradeGeoWar = t; }
    public void setCouncilService(ChronicleCouncilArenaService c) { this.councilService = c; }
    public void setCourtHeroService(CourtHeroService h) { this.courtHeroService = h; }
    public void setGovernanceService(GovernanceService g) { this.governanceService = g; }
    public void setBlocAndIntelService(BlocAndIntelService b) { this.blocAndIntelService = b; }
    public void setMacroEconomyService(MacroEconomyService m) { this.macroEconomyService = m; }
    public void setGlobalMarketService(GlobalMarketService g) { this.globalMarketService = g; }
    public void setDiplomaticSummitService(DiplomaticSummitService s) { this.diplomaticSummitService = s; }
    public void setStrategicProgramService(StrategicProgramService s) { this.strategicProgramService = s; }
    public void setRegionalGovernanceService(RegionalGovernanceService r) { this.regionalGovernanceService = r; }
    public void setPublicOpinionMediaService(PublicOpinionMediaService p) { this.publicOpinionMediaService = p; }
    public void setMilitaryDoctrineService(MilitaryDoctrineService m) { this.militaryDoctrineService = m; }
    public void setStateOfUnionService(StateOfUnionService s) { this.stateOfUnionService = s; }
    public void setSecurityCouncilService(SecurityCouncilService c) { this.securityCouncilService = c; }
    public void setSpaceAgencyService(SpaceAgencyService s) { this.spaceAgencyService = s; }
    public void setCyberFinanceService(CyberFinanceService c) { this.cyberFinanceService = c; }

    public ChatController(World world, EvolutionEngine engine, AiNarrator aiNarrator,
            WorldMapper worldMapper, ObjectMapper objectMapper, PlayerService playerService) {
        this(world, engine, aiNarrator, worldMapper, objectMapper, playerService,
                engine != null ? engine.getStateLock() : new WorldStateLock());
    }

    @Autowired
    public ChatController(World world, EvolutionEngine engine, AiNarrator aiNarrator,
            WorldMapper worldMapper, ObjectMapper objectMapper, PlayerService playerService,
            WorldStateLock stateLock) {
        this.world = world;
        this.engine = engine;
        this.aiNarrator = aiNarrator;
        this.worldMapper = worldMapper;
        this.objectMapper = objectMapper;
        this.playerService = playerService;
        this.stateLock = stateLock == null ? new WorldStateLock() : stateLock;
    }

    // ==================== 指令入口与本地快速通道 ====================

    @PostMapping("/command")
    public CommandResult command(@RequestBody(required = false) CommandRequest request) {
        String text = request == null ? null : request.text();
        String sessionId = request == null ? null : request.sessionId();
        return (text == null || text.isBlank()) ? new CommandResult(null, "指令为空") : executeCommand(text, sessionId);
    }

    private CommandResult executeCommand(String text, String sessionId) {
        CommandResult fast = tryFastPath(text, sessionId);
        if (fast != null) return fast;

        String userPrompt;
        try {
            if (!stateLock.tryAcquireRead(LOCK_WAIT_MS, LOCK_RETRY_MS)) return new CommandResult(null, BUSY_MSG);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CommandResult(null, INTERRUPTED_MSG);
        }
        try {
            Civilization player = playerCivilization(sessionId);
            if (player == null) return new CommandResult(null, NO_CIV_MSG);
            if (aiNarrator == null) return new CommandResult(null, "AI 未启用，无法翻译指令");
            userPrompt = buildUserStatePrompt(text, player);
        } finally {
            stateLock.unlockRead();
        }

        String reply = aiNarrator.narrate(COMMAND_SYSTEM_PROMPT, userPrompt, AiNarrator.ModelTier.SMART, true);
        if (reply == null) return new CommandResult(null, "AI 未返回结果（可能未配置 API Key 或调用失败）");

        ParsedCommand cmd;
        try {
            cmd = parseCommand(reply);
        } catch (Exception e) {
            return new CommandResult(null, "指令失败：AI 说了：" + previewAiReply(reply));
        }

        try {
            if (!stateLock.tryAcquireWrite(LOCK_WAIT_MS, LOCK_RETRY_MS)) return new CommandResult(null, BUSY_MSG);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CommandResult(null, INTERRUPTED_MSG);
        }
        try {
            return applyCommand(text, sessionId, cmd);
        } finally {
            stateLock.unlockWrite();
        }
    }

    private CommandResult tryFastPath(String rawText, String sessionId) {
        String compact = rawText.trim().replaceAll("[。！!.,，]", "").trim();
        Matcher rm = RENAME_FAST_PATH_PATTERN.matcher(compact);
        if (rm.matches()) {
            String newName = rm.group(1).trim();
            if (governanceService != null) {
                var r = governanceService.renameNation(sessionId, newName, null);
                return new CommandResult(r.ok() ? "国号已变更为「" + newName + "」。" : r.message(), r.ok() ? null : r.message());
            }
            return stateLock.withWriteLock(() -> {
                Civilization p = playerCivilization(sessionId);
                if (p == null) return new CommandResult(null, NO_CIV_MSG);
                String old = p.getName();
                p.setName(newName);
                record(world.getYear(), EventType.PLAYER_COMMAND, "【主权宣言】" + old + " 改国号为「" + newName + "」。", RARITY_PEACEFUL);
                return new CommandResult("国号已变更为「" + newName + "」。", null);
            });
        }
        Matcher cm = CAPITAL_FAST_PATH_PATTERN.matcher(compact);
        if (cm.matches()) {
            String rName = cm.group(1).trim();
            return stateLock.withWriteLock(() -> {
                Civilization p = playerCivilization(sessionId);
                if (p == null) return new CommandResult(null, NO_CIV_MSG);
                Region target = findRegionByName(rName);
                if (target == null || target.getOwnerCivId() != p.getId()) {
                    return new CommandResult("无法迁都：「" + rName + "」不是你控制的领土。", null);
                }
                p.setCapital(target.getId());
                record(world.getYear(), EventType.PLAYER_COMMAND, p.getName() + " 正式迁都至「" + target.getName() + "」！", RARITY_PEACEFUL);
                return new CommandResult("已正式迁都至「" + target.getName() + "」。", null);
            });
        }
        Matcher decM = DECREE_FAST_PATH_PATTERN.matcher(rawText.trim());
        if (decM.matches() && governanceService != null) {
            String decreeText = decM.group(1).trim();
            var dr = governanceService.enactDecree(sessionId, null, decreeText);
            return new CommandResult(dr.ok() ? dr.message() : null, dr.ok() ? null : dr.message());
        }
        if (governanceService != null) {
            if (EMERGENCY_BOND_PATTERN.matcher(compact).matches()) {
                var r = governanceService.emergencyAction(sessionId, "EMERGENCY_BOND");
                return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
            }
            if (GENERAL_MOB_PATTERN.matcher(compact).matches()) {
                var r = governanceService.emergencyAction(sessionId, "GENERAL_MOBILIZATION");
                return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
            }
            if (MARTIAL_LAW_PATTERN.matcher(compact).matches()) {
                var r = governanceService.emergencyAction(sessionId, "MARTIAL_LAW");
                return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
            }
            Matcher regM = REGIME_FAST_PATH_PATTERN.matcher(compact);
            if (regM.matches()) {
                String lbl = regM.group(1);
                String regId = switch (lbl) {
                    case "联邦制" -> GovernanceService.REGIME_FEDERATION;
                    case "中央帝国制", "帝国制" -> GovernanceService.REGIME_EMPIRE;
                    case "技术官僚制" -> GovernanceService.REGIME_TECHNOCRACY;
                    case "人民公社制", "公社制" -> GovernanceService.REGIME_COMMUNE;
                    default -> GovernanceService.REGIME_REPUBLIC;
                };
                var r = governanceService.changeRegime(sessionId, regId);
                return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
            }
            Matcher um = ULTIMATUM_FAST_PATH_PATTERN.matcher(compact);
            if (um.matches()) {
                String rawTarget = um.group(1).trim();
                String tail = um.group(2) == null ? "" : um.group(2);
                String full = compact;
                String demandType = (full.contains("称臣") || full.contains("附庸")) ? "DEMAND_VASSAL"
                        : ((full.contains("纳贡") || full.contains("赔款")) ? "DEMAND_TRIBUTE" : "DEMAND_REGION");
                Long targetId = stateLock.withReadLock(() -> {
                    Civilization p = playerCivilization(sessionId);
                    if (p == null) return null;
                    List<Civilization> others = world.aliveCivilizations().stream().filter(c -> c.getId() != p.getId()).toList();
                    List<Long> ids = resolveOneTarget(rawTarget, p.getId(), others);
                    return ids.isEmpty() ? null : ids.get(0);
                });
                if (targetId != null) {
                    var ur = governanceService.issueUltimatum(sessionId, targetId, demandType, null);
                    return new CommandResult(ur.ok() ? ur.message() : null, ur.ok() ? null : ur.message());
                }
            }
        }
        if (clockService != null) {
            boolean isPause = "暂停".equals(compact) || "暂停时间".equals(compact);
            boolean isResume = "恢复".equals(compact) || "继续".equals(compact) || "恢复时间".equals(compact);
            Matcher sm = SPEED_FAST_PATH_PATTERN.matcher(compact);
            boolean isSpeed = sm.matches();
            if ((isPause || isResume || isSpeed) && playerService != null && playerService.onlineCount() > 1) {
                return new CommandResult("多人模式下请使用时间轮/投票按钮调整暂停或倍速。", null);
            }
            if (isPause) { clockService.pause(); return new CommandResult("时间已暂停。", null); }
            if (isResume) { clockService.resume(); return new CommandResult("时间已恢复。", null); }
            if (isSpeed) {
                int parsed = Integer.parseInt(sm.group(1) != null ? sm.group(1) : sm.group(2));
                int applied = clockService.setSpeed(Math.max(0, Math.min(100, parsed)));
                return new CommandResult("速度已设为 " + (applied == 0 ? "0.5×" : applied + "×") + "。", null);
            }
        }
        if (blocAndIntelService != null) {
            Matcher bm = CREATE_BLOC_PATTERN.matcher(rawText.trim());
            if (bm.matches()) {
                String kind = bm.group(1) == null ? "防务" : bm.group(1);
                String bType = switch (kind) {
                    case "贸易" -> BlocAndIntelService.TYPE_TRADE;
                    case "科研" -> BlocAndIntelService.TYPE_TECH;
                    case "霸权" -> BlocAndIntelService.TYPE_HEGEMONY;
                    default -> BlocAndIntelService.TYPE_DEFENSE;
                };
                var br = blocAndIntelService.createBloc(sessionId, bm.group(2).trim(), bType);
                return new CommandResult(br.ok() ? br.message() : null, br.ok() ? null : br.message());
            }
            if (JOINT_EXERCISE_PATTERN.matcher(compact).matches()) {
                var er = blocAndIntelService.jointExercise(sessionId);
                return new CommandResult(er.ok() ? er.message() : null, er.ok() ? null : er.message());
            }
            Matcher covM = COVERT_FAST_PATH_PATTERN.matcher(compact);
            if (covM.matches()) {
                String rawTarget = covM.group(1).trim();
                String verb = covM.group(2);
                String opType = verb.contains("窃取") ? "STEAL_TECH"
                        : ((verb.contains("网络") || verb.contains("瘫痪")) ? "CYBER_SABOTAGE" : "FOMENT_REBELLION");
                Long targetId = stateLock.withReadLock(() -> {
                    Civilization p = playerCivilization(sessionId);
                    if (p == null) return null;
                    List<Civilization> others = world.aliveCivilizations().stream().filter(c -> c.getId() != p.getId()).toList();
                    List<Long> ids = resolveOneTarget(rawTarget, p.getId(), others);
                    return ids.isEmpty() ? null : ids.get(0);
                });
                if (targetId != null) {
                    var cr = blocAndIntelService.covertOp(sessionId, opType, targetId);
                    return new CommandResult(cr.ok() ? cr.message() : null, cr.ok() ? null : cr.message());
                }
            }
        }
        if (macroEconomyService != null) {
            Matcher rateM = RATE_FAST_PATH_PATTERN.matcher(compact);
            if (rateM.matches()) {
                double rate = Double.parseDouble(rateM.group(1));
                var r = macroEconomyService.setInterestRate(sessionId, rate);
                return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
            }
            if (QE_FAST_PATH_PATTERN.matcher(compact).matches()) {
                var r = macroEconomyService.setMonetaryPolicy(sessionId, MacroEconomyService.POLICY_QE);
                return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
            }
        }
        if (globalMarketService != null) {
            Matcher tm = COMMODITY_TRADE_PATTERN.matcher(compact);
            if (tm.matches()) {
                String side = "买入".equals(tm.group(1)) ? "BUY" : "SELL";
                int qty = tm.group(2) == null ? 1 : Integer.parseInt(tm.group(2));
                String raw = tm.group(3);
                String comm = switch (raw) {
                    case "石油", "能源" -> GlobalMarketService.COMM_ENERGY;
                    case "金属", "钢铁" -> GlobalMarketService.COMM_METALS;
                    case "粮食" -> GlobalMarketService.COMM_GRAIN;
                    case "铀", "核燃料" -> GlobalMarketService.COMM_URANIUM;
                    default -> GlobalMarketService.COMM_CHIPS;
                };
                var r = globalMarketService.tradeCommodity(sessionId, comm, side, qty);
                return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
            }
        }
        if (diplomaticSummitService != null) {
            Matcher sm = SUMMIT_CONVENE_PATTERN.matcher(compact);
            if (sm.matches()) {
                String rawTopic = sm.group(1);
                String topic = switch (rawTopic) {
                    case "军控", "核裁军" -> DiplomaticSummitService.TOPIC_ARMS;
                    case "经济" -> DiplomaticSummitService.TOPIC_ECONOMY;
                    case "安全" -> DiplomaticSummitService.TOPIC_SECURITY;
                    default -> DiplomaticSummitService.TOPIC_CLIMATE;
                };
                var r = diplomaticSummitService.conveneSummit(sessionId, topic, null, null);
                return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
            }
            Matcher mm = MEDIATE_FAST_PATH_PATTERN.matcher(compact);
            if (mm.matches()) {
                String rawA = mm.group(1).trim();
                String rawB = mm.group(2).trim();
                long[] pair = stateLock.withReadLock(() -> {
                    Civilization p = playerCivilization(sessionId);
                    if (p == null) return null;
                    List<Civilization> others = world.aliveCivilizations().stream().filter(c -> c.getId() != p.getId()).toList();
                    List<Long> idA = resolveOneTarget(rawA, p.getId(), others);
                    List<Long> idB = resolveOneTarget(rawB, p.getId(), others);
                    if (idA.isEmpty() || idB.isEmpty()) return null;
                    return new long[]{idA.get(0), idB.get(0)};
                });
                if (pair != null && pair[0] != pair[1]) {
                    var r = diplomaticSummitService.mediateConflict(sessionId, pair[0], pair[1], DiplomaticSummitService.MODE_PEACE);
                    return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
                }
            }
        }
        if (strategicProgramService != null) {
            Matcher bpm = BUDGET_PRESET_PATTERN.matcher(compact);
            if (bpm.matches()) {
                String preset = switch (bpm.group(1)) {
                    case "战时军工" -> "WAR_ECONOMY";
                    case "科教兴国" -> "TECH_NATION";
                    case "福利社会" -> "WELFARE_STATE";
                    case "基建狂魔" -> "INFRA_GIANT";
                    default -> "BALANCED";
                };
                var r = strategicProgramService.applyPreset(sessionId, preset);
                return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
            }
            Matcher cpm = CUSTOM_PLAN_PATTERN.matcher(compact);
            if (cpm.matches()) {
                var r = strategicProgramService.launchCustomPlan(sessionId, cpm.group(1).trim(), "PRODUCTION", 5);
                return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
            }
            Matcher plm = PROGRAM_LAUNCH_PATTERN.matcher(compact);
            if (plm.matches()) {
                String code = switch (plm.group(1)) {
                    case "芯片" -> "SEMICONDUCTOR_SELF_RELIANCE";
                    case "绿电" -> "GREEN_ENERGY_GRID";
                    case "登月", "航天" -> "SPACE_PROGRAM";
                    case "反导" -> "MISSILE_SHIELD";
                    case "智算", "量子" -> "AI_SUPERCOMPUTING";
                    default -> "HIGH_SPEED_RAIL";
                };
                var r = strategicProgramService.launchProgram(sessionId, code);
                return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
            }
            Matcher nam = NUCLEAR_ACTION_PATTERN.matcher(compact);
            if (nam.matches()) {
                String verb = nam.group(1);
                var r = verb.startsWith("销毁")
                        ? strategicProgramService.dismantleWarhead(sessionId)
                        : (verb.contains("试验")
                                ? strategicProgramService.nuclearTest(sessionId)
                                : strategicProgramService.buildWarhead(sessionId));
                return new CommandResult(r.ok() ? r.message() : null, r.ok() ? null : r.message());
            }
        }
        if (regionalGovernanceService != null) {
            Matcher rzm = REGION_ZONE_PATTERN.matcher(compact);
            if (rzm.matches()) {
                String rQuery = rzm.group(1).trim();
                String zWord = rzm.group(2);
                String zone = switch (zWord) {
                    case "经济特区", "自由港" -> RegionalGovernanceService.ZONE_SEZ;
                    case "边防战区", "战区" -> RegionalGovernanceService.ZONE_MILITARY;
                    case "特别行政区", "自治区" -> RegionalGovernanceService.ZONE_SAR;
                    case "生态粮仓" -> RegionalGovernanceService.ZONE_ECO;
                    default -> RegionalGovernanceService.ZONE_NONE;
                };
                Integer rid = stateLock.withReadLock(() -> {
                    Civilization p = playerCivilization(sessionId);
                    if (p == null) return null;
                    for (int id : p.getTerritory()) {
                        Region r = world.getRegionMap().get(id);
                        if (r != null && (r.getName().equals(rQuery) || r.getName().contains(rQuery))) return id;
                    }
                    return null;
                });
                if (rid != null) {
                    var res = regionalGovernanceService.setZone(sessionId, rid, zone);
                    return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
                }
            }
            Matcher rrm = REGION_RENAME_PATTERN.matcher(compact);
            if (rrm.matches()) {
                String rQuery = rrm.group(1).trim();
                String newName = rrm.group(2).trim();
                Integer rid = stateLock.withReadLock(() -> {
                    Civilization p = playerCivilization(sessionId);
                    if (p == null) return null;
                    for (int id : p.getTerritory()) {
                        Region r = world.getRegionMap().get(id);
                        if (r != null && (r.getName().equals(rQuery) || r.getName().contains(rQuery))) return id;
                    }
                    return null;
                });
                if (rid != null) {
                    var res = regionalGovernanceService.renameRegion(sessionId, rid, newName);
                    return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
                }
            }
        }
        if (publicOpinionMediaService != null) {
            Matcher msm = MEDIA_STANCE_PATTERN.matcher(compact);
            if (msm.matches()) {
                String stance = switch (msm.group(1)) {
                    case "新闻自由" -> PublicOpinionMediaService.MEDIA_FREE;
                    case "国家喉舌" -> PublicOpinionMediaService.MEDIA_STATE;
                    default -> PublicOpinionMediaService.MEDIA_PUBLIC;
                };
                var res = publicOpinionMediaService.setMediaStance(sessionId, stance);
                return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
            }
            Matcher rfm = REFERENDUM_PATTERN.matcher(compact);
            if (rfm.matches()) {
                String topic = switch (rfm.group(1)) {
                    case "国防" -> PublicOpinionMediaService.REF_WAR;
                    case "绿色转型" -> PublicOpinionMediaService.REF_GREEN;
                    case "宪政改革" -> PublicOpinionMediaService.REF_CONST;
                    default -> PublicOpinionMediaService.REF_TAX;
                };
                var res = publicOpinionMediaService.holdReferendum(sessionId, topic);
                return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
            }
            if (WORLD_EXPO_PATTERN.matcher(compact).matches()) {
                var res = publicOpinionMediaService.launchSoftPower(sessionId, PublicOpinionMediaService.SOFT_EXPO, null);
                return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
            }
        }
        if (militaryDoctrineService != null) {
            Matcher mdm = MIL_DOCTRINE_PATTERN.matcher(compact);
            if (mdm.matches()) {
                String doc = switch (mdm.group(1)) {
                    case "机械化突击" -> MilitaryDoctrineService.DOC_BLITZ;
                    case "蓝水投送" -> MilitaryDoctrineService.DOC_BLUE_WATER;
                    case "无人机网电" -> MilitaryDoctrineService.DOC_DRONE_CYBER;
                    default -> MilitaryDoctrineService.DOC_DEFENSE;
                };
                var res = militaryDoctrineService.setDoctrine(sessionId, doc);
                return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
            }
            Matcher mcm = MIL_CONSCRIPTION_PATTERN.matcher(compact);
            if (mcm.matches()) {
                String law = switch (mcm.group(1)) {
                    case "混合义务兵" -> MilitaryDoctrineService.LAW_SELECTIVE;
                    case "战时总动员" -> MilitaryDoctrineService.LAW_TOTAL;
                    default -> MilitaryDoctrineService.LAW_VOLUNTEER;
                };
                var res = militaryDoctrineService.setConscription(sessionId, law);
                return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
            }
            Matcher mem = MIL_EXERCISE_PATTERN.matcher(compact);
            if (mem.matches()) {
                String kind = mem.group(1).contains("巡航")
                        ? MilitaryDoctrineService.EX_FONOP
                        : MilitaryDoctrineService.EX_WARGAME;
                var res = militaryDoctrineService.conductExercise(sessionId, kind);
                return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
            }
        }
        if (stateOfUnionService != null) {
            if (SOTU_BRIEFING_PATTERN.matcher(compact).matches()) {
                return new CommandResult(stateOfUnionService.formatChatBriefing(sessionId), null);
            }
            Matcher sm = SOTU_ADDRESS_PATTERN.matcher(compact);
            if (sm.matches()) {
                String rawF = sm.group(1) == null ? "经济振兴" : sm.group(1);
                String focus = switch (rawF) {
                    case "强军威慑" -> StateOfUnionService.FOCUS_MILITARY;
                    case "科教兴国" -> StateOfUnionService.FOCUS_TECH;
                    case "绿色和谐" -> StateOfUnionService.FOCUS_GREEN;
                    case "大国外交" -> StateOfUnionService.FOCUS_DIPLOMACY;
                    default -> StateOfUnionService.FOCUS_ECONOMIC;
                };
                var res = stateOfUnionService.deliverAddress(sessionId, focus, rawF);
                return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
            }
        }
        if (securityCouncilService != null) {
            Matcher ccm = COUNCIL_CHARTER_PATTERN.matcher(compact);
            if (ccm.matches()) {
                String type = switch (ccm.group(1)) {
                    case "核不扩散" -> SecurityCouncilService.RES_NPT;
                    case "气候减排" -> SecurityCouncilService.RES_CARBON;
                    default -> SecurityCouncilService.RES_FREE_TRADE;
                };
                var res = securityCouncilService.proposeResolution(sessionId, type, null, null);
                return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
            }
            Matcher csm = COUNCIL_SANCTION_PATTERN.matcher(compact);
            if (csm.matches()) {
                String q = csm.group(1).trim();
                Long tid = stateLock.withReadLock(() -> {
                    Civilization p = playerCivilization(sessionId);
                    if (p == null) return null;
                    List<Civilization> others = world.aliveCivilizations().stream().filter(c -> c.getId() != p.getId()).toList();
                    List<Long> ids = resolveOneTarget(q, p.getId(), others);
                    return ids.isEmpty() ? null : ids.get(0);
                });
                if (tid != null) {
                    var res = securityCouncilService.proposeResolution(sessionId, SecurityCouncilService.RES_SANCTIONS, tid, null);
                    return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
                }
            }
        }
        if (spaceAgencyService != null) {
            Matcher slm = SPACE_LAUNCH_PATTERN.matcher(compact);
            if (slm.matches()) {
                String code = switch (slm.group(1)) {
                    case "卫星导航" -> SpaceAgencyService.MS_GNSS;
                    case "低轨星链" -> SpaceAgencyService.MS_LEO_NET;
                    case "空间站" -> SpaceAgencyService.MS_STATION;
                    case "月球基地" -> SpaceAgencyService.MS_LUNAR;
                    case "火星基地" -> SpaceAgencyService.MS_MARS;
                    default -> SpaceAgencyService.MS_SATELLITE;
                };
                var res = spaceAgencyService.launchMilestone(sessionId, code);
                return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
            }
        }
        if (cyberFinanceService != null) {
            Matcher cbm = CYBER_CBDC_PATTERN.matcher(compact);
            if (cbm.matches()) {
                boolean enable = !"关闭".equals(cbm.group(1));
                var res = cyberFinanceService.toggleCbdc(sessionId, enable);
                return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
            }
            if (CYBER_COMPUTE_PATTERN.matcher(compact).matches()) {
                var res = cyberFinanceService.upgradeCompute(sessionId);
                return new CommandResult(res.ok() ? res.message() : null, res.ok() ? null : res.message());
            }
        }
        Matcher dm = DIPLOMACY_FAST_PATH_PATTERN.matcher(compact);
        if (dm.matches()) {
            String rawTarget = dm.group(1).trim();
            String rawVerb = dm.group(2).trim();
            String act = switch (rawVerb) {
                case "结盟", "缔盟", "同盟" -> "alliance";
                case "通商", "贸易" -> "trade";
                case "媾和", "停战", "求和" -> "peace";
                default -> "war";
            };
            Long targetId = stateLock.withReadLock(() -> {
                Civilization p = playerCivilization(sessionId);
                if (p == null) return null;
                List<Civilization> others = world.aliveCivilizations().stream().filter(c -> c.getId() != p.getId()).toList();
                List<Long> ids = resolveOneTarget(rawTarget, p.getId(), others);
                return ids.isEmpty() ? null : ids.get(0);
            });
            if (targetId != null) {
                DiplomacyProposeResult res = proposeDiplomacy(new DiplomacyProposeRequest(sessionId, targetId.intValue(), act));
                String text = res.message();
                if (!res.ok() && res.reasons() != null && !res.reasons().isEmpty()) {
                    text += "\n依据：" + String.join("；", res.reasons());
                }
                return new CommandResult(text, null, List.of(), null, res);
            }
        }
        if ("状态".equals(compact) || "查看状态".equals(compact) || "我的状态".equals(compact)) {
            return stateLock.withReadLock(() -> {
                Civilization p = playerCivilization(sessionId);
                if (p == null) return new CommandResult(null, NO_CIV_MSG);
                return new CommandResult(String.format(
                        "【%s】第 %d 年 · %s | 人口 %d | 科技 %d | 领土 %d 块 | 四柱 科技%d/民生%d/资源%d/军力%d",
                        p.getName(), world.getYear(), p.currentEra(), p.getPopulation(), p.getTechLevel(),
                        p.getTerritory().size(), p.getScience(), p.getWelfare(), p.getResource(), p.getMilitary()), null);
            });
        }
        if (engine != null && Set.of("同意", "接受", "拒绝", "不同意").contains(compact)) {
            boolean accept = "同意".equals(compact) || "接受".equals(compact);
            return stateLock.withWriteLock(() -> {
                Civilization p = playerCivilization(sessionId);
                if (p == null || engine.getPendingDiplomacy((int) p.getId()) == null) return null;
                List<CombatEvent> combats = new ArrayList<>();
                String result = doDiplomacy(p, accept ? STANCE_AGREE : STANCE_REJECT, accept ? "同意" : "拒绝", combats);
                return new CommandResult(result, null, combats, engine.consumeChaosChange());
            });
        }
        return null;
    }

    private ParsedCommand parseCommand(String reply) throws Exception {
        log.debug("AI raw reply: {}", reply);
        String json = AiNarrator.extractJson(reply);
        if (json == null) throw new IllegalArgumentException("没有找到 JSON 对象");
        JsonNode node = objectMapper.readTree(json);
        String action = node.path("action").asText("free").trim().toLowerCase();
        if (!KNOWN_ACTIONS.contains(action)) action = "free";
        String scope = node.path("scope").asText("UNKNOWN").trim().toUpperCase();
        if (scope.isEmpty()) scope = "UNKNOWN";
        JsonNode effects = node.path("effects");
        long[] freeEffects = effects != null && effects.isObject() ? new long[] {
                clamp(parseLong(effects.path("tech")), FREE_TECH_LIMIT),
                clamp(parseLong(effects.path("population")), FREE_POP_LIMIT),
                clamp(parseLong(effects.path("food")), FREE_STOCK_LIMIT),
                clamp(parseLong(effects.path("resources")), FREE_STOCK_LIMIT)
        } : new long[4];
        List<String> newRegions = new ArrayList<>();
        JsonNode nr = node.path("newRegions");
        if (nr != null && nr.isArray()) {
            for (JsonNode item : nr) {
                if (item != null && item.isTextual() && !item.asText().trim().isEmpty()) newRegions.add(item.asText().trim());
            }
        }
        String renameTo = node.path("renameTo").asText("").trim();
        String moveCapitalTo = node.path("moveCapitalTo").asText("").trim();
        Map<String, Integer> pointDeltas = new LinkedHashMap<>();
        JsonNode pts = node.path("points");
        if (pts != null && pts.isObject()) {
            for (String pt : Civilization.POINT_TYPES) {
                int v = (int) clamp(parseLong(pts.path(pt)), 30);
                if (v != 0) pointDeltas.put(pt, v);
            }
        }
        JsonNode sd = node.path("stateDeltas");
        int[] stateDeltas = new int[5]; // unrest, credibility, prestige, culture, carbon
        if (sd != null && sd.isObject()) {
            stateDeltas[0] = (int) clamp(parseLong(sd.path("unrest")), 25);
            stateDeltas[1] = (int) clamp(parseLong(sd.path("credibility")), 20);
            stateDeltas[2] = (int) clamp(parseLong(sd.path("prestige")), 30);
            stateDeltas[3] = (int) clamp(parseLong(sd.path("culture")), 40);
            stateDeltas[4] = (int) clamp(parseLong(sd.path("carbon")), 50);
        }
        List<RelationDelta> relChanges = new ArrayList<>();
        JsonNode rc = node.path("relationChanges");
        if (rc != null && rc.isArray()) {
            for (JsonNode item : rc) {
                String t = item.path("target").asText("").trim();
                int d = (int) clamp(parseLong(item.path("delta")), 30);
                if (!t.isEmpty() && d != 0) relChanges.add(new RelationDelta(t, d));
            }
        }
        InstigateSpec instigate = null;
        JsonNode inst = node.path("instigate");
        if (inst != null && inst.isObject()) {
            String a = inst.path("civA").asText("").trim();
            String b = inst.path("civB").asText("").trim();
            int d = (int) Math.max(-35, Math.min(15, parseLong(inst.path("delta"))));
            if (!a.isEmpty() && !b.isEmpty() && d != 0) instigate = new InstigateSpec(a, b, d);
        }
        DecreeSpec decree = null;
        JsonNode dn = node.path("decree");
        if (dn != null && dn.isObject()) {
            String dt = dn.path("title").asText("").trim();
            if (!dt.isEmpty()) {
                decree = new DecreeSpec(
                        dt.length() > 24 ? dt.substring(0, 24) : dt,
                        dn.path("summary").asText("").trim(),
                        Math.max(0, Math.min(80, (int) parseLong(dn.path("durationYears")))),
                        clampDouble(dn.path("foodPerYear").asDouble(0), -2.5, 3.5),
                        clampDouble(dn.path("prodPerYear").asDouble(0), -2.5, 3.5),
                        clampDouble(dn.path("sciPerYear").asDouble(0), -2.5, 3.5),
                        clampDouble(dn.path("milPerYear").asDouble(0), -2.5, 3.5),
                        clampDouble(dn.path("culPerYear").asDouble(0), -2.5, 3.5),
                        Math.max(-4, Math.min(5, (int) parseLong(dn.path("unrestPer5Yr")))),
                        clampDouble(dn.path("carbonPerYear").asDouble(0), -2.5, 2.5));
            }
        }
        return new ParsedCommand(action, scope, node.path("target").asText("").trim(),
                node.path("reply").asText("").trim(), node.path("stance").asText("").trim().toLowerCase(),
                node.path("diplomacyAction").asText("").trim().toLowerCase(),
                parsePillarDeltas(node.path("pillars")), node.path("failed").asBoolean(false),
                node.path("reason").asText("").trim(), node.path("narrative").asText("").trim(),
                node.path("event").asText("").trim(), freeEffects, newRegions,
                renameTo, moveCapitalTo, pointDeltas, stateDeltas, relChanges, instigate, decree);
    }

    private CommandResult applyCommand(String text, String sessionId, ParsedCommand cmd) {
        Civilization player = playerCivilization(sessionId);
        if (player == null) return new CommandResult(null, NO_CIV_MSG);

        String action = cmd.action(), scope = cmd.scope(), target = cmd.target();
        List<Long> targetCivIds = expandScope(scope, target, player);
        boolean viewOnly = "list_research".equals(action) || ("research".equals(action) && target.isBlank());
        List<CombatEvent> combats = new ArrayList<>();
        if (engine != null) engine.beginChaos();

        String result = switch (action) {
            case "ask" -> cmd.replyText().isEmpty() ? "我还没想好怎么回答，换个问法再问我一次。" : cmd.replyText();
            case "attack" -> targetCivIds.isEmpty() ? attackNoTargetMessage(player, target, combats) : doAttack(player, targetCivIds, combats);
            case "nuke" -> targetCivIds.isEmpty() ? "没听清要核平谁。可以说「核平全世界」「核平最强的」这类话，我再判断。" : doNuke(player, targetCivIds, combats);
            case "develop_tech" -> doDevelopTech(player);
            case "research" -> target.isBlank() ? doListResearch(player) : doResearch(player, target);
            case "list_research" -> doListResearch(player);
            case "diplomacy" -> doDiplomacy(player, cmd.stance(), text, combats);
            case "propose_diplomacy" -> {
                String dAct = Set.of("alliance", "trade", "peace", "war").contains(cmd.diplomacyAction())
                        ? cmd.diplomacyAction()
                        : (text.contains("盟") ? "alliance" : text.contains("商") || text.contains("贸易") ? "trade"
                                : text.contains("和") || text.contains("停战") ? "peace" : "war");
                if (targetCivIds.isEmpty()) yield "没听清要与哪国开展外交，请明确国家名称。";
                DiplomacyProposeResult dr = proposeDiplomacyLocked(sessionId, player, targetCivIds.get(0), dAct,
                        new EvolutionEngine.PendingDiplomacy[1], new int[1], new GameEvent[1]);
                String msg = dr.message();
                if (!dr.ok() && dr.reasons() != null && !dr.reasons().isEmpty()) {
                    msg += "\n依据：" + String.join("；", dr.reasons());
                }
                yield msg;
            }
            case "expand" -> ("ONE".equals(scope) && !target.isEmpty()) ? doExpandTo(player, target)
                    : "ALL".equals(scope) ? doExpandAll(player) : doExpand(player);
            case "free" -> {
                String gateFail = capabilityGateFailure(player, text);
                if (gateFail != null) yield gateFail;
                boolean failed = matchCapabilityGate(text) == null && cmd.freeFailed();
                yield doFree(player, text, failed, cmd);
            }
            default -> "我试着照做，但没能理解出可行的结果，换种说法再试试。";
        };

        if (!"ask".equals(action) && !viewOnly && player.getPopulation() > 0) {
            String crash = applyPillarsAndCheckCrash(player, cmd.pillarDelta());
            if (crash != null) result = result + "\n" + crash;
        }
        if (engine != null && !"ask".equals(action) && !viewOnly) {
            engine.considerSeed((int) player.getId(), "玩家指令「" + text + "」，结果是：" + result);
        }
        return new CommandResult(result, null, combats, engine == null ? null : engine.consumeChaosChange());
    }

    // ==================== 四柱崩溃与解析 ====================

    private String applyPillarsAndCheckCrash(Civilization p, int[] d) {
        int[] before = {p.getScience(), p.getWelfare(), p.getResource(), p.getMilitary()};
        p.setScience(before[0] + d[0]); p.setWelfare(before[1] + d[1]);
        p.setResource(before[2] + d[2]); p.setMilitary(before[3] + d[3]);
        int[] after = {p.getScience(), p.getWelfare(), p.getResource(), p.getMilitary()};
        String[] floorMsgs = {"文明退化回蒙昧", "人民暴动，你的文明陷入内乱", "大饥荒，人口锐减", "外敌趁虚而入"};
        List<String> crashes = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            if (before[i] > Civilization.PILLAR_MIN && after[i] <= Civilization.PILLAR_MIN) crashes.add(floorMsgs[i]);
            else if (before[i] < Civilization.PILLAR_MAX && after[i] >= Civilization.PILLAR_MAX) crashes.add("盛极而衰，周边文明联合起来对抗你");
        }
        if (crashes.isEmpty()) return null;
        p.setPopulation(p.getPopulation() / 2);
        String msg = String.join("；", crashes);
        record(world.getYear(), EventType.PLAYER_COMMAND, p.getName() + "的王国崩溃：" + msg + "（人口减半）", RARITY_CRASH);
        return "【王国崩溃】" + msg + "（人口减半，当前人口 " + p.getPopulation() + "）";
    }

    private int[] parsePillarDeltas(JsonNode pillars) {
        if (pillars == null || !pillars.isObject()) return new int[4];
        String[] keys = {"science", "welfare", "resource", "military"};
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            out[i] = (int) clamp(parseLong(pillars.path(keys[i])), PILLAR_DELTA_LIMIT);
        }
        return out;
    }

    // ==================== 战争 / 核打击 / 灭绝复用 ====================

    private void extinguish(Civilization victim, int year, String reason) {
        victim.setPopulation(0L);
        record(year, EventType.EXTINCTION, victim.getName() + reason, MajorEventRules.extinctionRarity());
    }

    private String attackNoTargetMessage(Civilization player, String target, List<CombatEvent> combats) {
        if (target != null && !target.isBlank()) {
            Region r = findRegionByName(target);
            if (r != null) {
                if (r.isUnowned()) return r.getName() + "是无主区域，没有可攻击的文明。想占领它请说「占领" + r.getName() + "」。";
                Civilization owner = world.findCivilization(r.getOwnerCivId());
                if (owner != null && owner.getId() == player.getId()) return r.getName() + "是你自己的领土，没有可攻击的文明。";
                if (owner != null && owner.getPopulation() > 0) return doAttack(player, List.of(owner.getId()), combats);
                return r.getName() + "的归属文明已经灭亡，没有可攻击的文明。";
            }
        }
        return "没听清要打谁。可以说「核平全世界」「灭了最强的」「打南亚」这类话，我再判断。";
    }

    private String doAttack(Civilization player, List<Long> targetCivIds, List<CombatEvent> combats) {
        if (targetCivIds == null || targetCivIds.isEmpty()) return "没听清要打谁。可以说「攻打南亚」「打旁边的」这类话，我再判断。";
        if (engine != null && targetCivIds.size() > 1) engine.addChaos(10, "大范围攻击");
        List<String> msgs = new ArrayList<>();
        for (Long civId : targetCivIds) {
            if (player.getPopulation() <= 0) { msgs.add("你的文明已经灭亡，后续目标不再进攻。"); break; }
            msgs.add(attackOne(player, civId, combats));
        }
        return String.join("\n", msgs);
    }

    private String attackOne(Civilization player, long defenderCivId, List<CombatEvent> combats) {
        Civilization def = world.findCivilization(defenderCivId);
        if (def == null) return "找不到 id=" + defenderCivId + " 的文明，跳过。";
        if (def.getId() == player.getId()) return "那是你自己的文明，跳过。";
        if (def.getPopulation() <= 0) return def.getName() + "已经灭亡了，跳过。";
        Region region = world.borderRegionBetween(player, def);
        if (region == null) return def.getName() + "与你的领土不接壤，无法进攻。";

        int year = world.getYear();
        combats.add(new CombatEvent((int) player.getId(), (int) def.getId(), region.getId(), "attack"));
        boolean wasAllied = player.isAlliedWith(def.getId());
        if (engine != null) engine.noteWar(player, def);
        player.breakAlliance(def.getId());
        def.breakAlliance(player.getId());
        if (wasAllied) {
            player.adjustCredibility(-20);
        }

        if (intrigueService != null && intrigueService.breakNonAggression(player.getId(), def.getId())) {
            player.adjustCredibility(-25);
            if (engine != null) engine.addChaos(15, "撕毁互不侵犯条约");
            for (Civilization other : world.aliveCivilizations()) {
                if (other.getId() != player.getId() && other.getId() != def.getId()) {
                    other.adjustRelation(player.getId(), -15);
                }
            }
            record(year, EventType.WAR, "【违约】" + player.getName() + " 撕毁与 " + def.getName() + " 的互不侵犯条约（混乱度 +15，国际信誉 -25，诸国关系 -15）！", 80);
        }

        int defBonus = region.getDefenseBonus()
                + (creationForge == null ? 0 : creationForge.wonderDefenseBonus(region.getId()) + creationForge.customDefenseBonus(def.getId(), region))
                + (courtHeroService == null ? 0 : courtHeroService.governorDefenseBonus(region.getId()));
        double effectiveAtk = player.getPopulation()
                * (1.0 + player.getTechLevel() / 1000.0)
                * (0.8 + player.getMilitary() / 250.0)
                * (creationForge == null ? 1.0 : creationForge.customAttackMultiplier(player.getId(), region))
                * (courtHeroService == null ? 1.0 : courtHeroService.generalAttackMultiplier(player.getId()));
        double effectiveDef = def.getPopulation()
                * (1.0 + def.getTechLevel() / 1000.0)
                * (0.8 + def.getMilitary() / 250.0)
                * TerrainCalculator.defenseMultiplier(defBonus);
        double ratio = effectiveDef <= 0 ? Double.MAX_VALUE : effectiveAtk / effectiveDef;
        boolean crushed = ratio > 3.0;
        double defLossRate = crushed ? 1.0 : ratio > 1.5 ? 0.60 : ratio >= 0.7 ? 0.30 : 0.0;
        double plyLossRate = ratio > 1.5 ? 0.0 : ratio >= 0.7 ? 0.30 : 0.40;
        String balance = crushed ? "碾压" : ratio > 1.5 ? "占优" : ratio >= 0.7 ? "势均力敌" : "劣势";
        boolean ignoreAttr = creationForge != null && creationForge.ignoresMoveAttrition(player.getId(), region);
        if (!ignoreAttr) plyLossRate = Math.min(0.90, plyLossRate + TerrainCalculator.moveAttrition(region.getMoveCost()));

        long defLeft = Math.max(0, def.getPopulation() - Math.round(def.getPopulation() * defLossRate));
        long plyLeft = Math.max(0, player.getPopulation() - Math.round(player.getPopulation() * plyLossRate));
        (defLossRate >= plyLossRate ? player : def).addPrestige(PRESTIGE_WIN_WAR);

        long extLine = engine.getProfile().extinctionPopulation();
        boolean defDied = crushed || defLeft < extLine, plyDied = plyLeft < extLine;
        if (engine != null) {
            boolean betrayed = player.relationTo(def.getId()) > Civilization.ALLY_RELATION_THRESHOLD;
            engine.addChaos(betrayed ? 20 : 5, betrayed ? "违反盟约" : "主动宣战");
            if (defDied) engine.addChaos(10, "灭国");
        }
        if (defDied) extinguish(def, year, "人口凋零，文明灭亡"); else def.setPopulation(defLeft);
        if (plyDied) extinguish(player, year, "人口凋零，文明灭亡"); else player.setPopulation(plyLeft);
        String pactNote = (intrigueService != null && !defDied) ? intrigueService.onPlayerAttack(player.getId(), def.getId()) : null;
        if (pactNote != null && def.getPopulation() < extLine) { defDied = true; extinguish(def, year, "人口凋零，文明灭亡"); }
        boolean annexed = defDied && !plyDied;
        if (annexed) {
            annex(player, region);
            if (creationForge != null) creationForge.transferWondersInRegion(region.getId(), player.getId());
        }
        if (defDied) world.extinguishCivilization(def);
        if (plyDied) world.extinguishCivilization(player);

        int pp = (int) Math.round(plyLossRate * 100), dp = (int) Math.round(defLossRate * 100);
        String terrainNote = defBonus >= 20 ? "，依托" + region.getTerrainLabel() + "(+" + defBonus + "%防御)" : "";
        String suffix = plyDied ? "。你损失惨重，文明已经灭亡。"
                : crushed ? "。对方毫无还手之力，直接灭国，你吞并了" + region.getName() + "。"
                : annexed ? "。对方灭国，你吞并了" + region.getName() + "。"
                : defDied ? "。对方灭国。" : "。双方均未灭国，领土未变。";
        record(year, EventType.PLAYER_COMMAND,
                "【" + player.getName() + "】（" + player.personalityLabel() + "，对" + def.getName()
                        + "关系" + player.relationTo(def.getId()) + "）进攻【" + def.getName() + "】的" + region.getName()
                        + "（" + balance + "，双方损失 " + pp + "% / " + dp + "%）"
                        + (plyDied ? "，玩家文明灭亡" : annexed ? "，灭其国并吞并该地" : ""), RARITY_ATTACK);
        return "你进攻" + def.getName() + "的" + region.getName() + "（" + balance + terrainNote
                + "）：你损失约" + pp + "%人口，对方损失约" + dp + "%人口" + suffix
                + (pactNote == null ? "" : "\n" + pactNote);
    }

    private String doNuke(Civilization player, List<Long> targetCivIds, List<CombatEvent> combats) {
        if (!player.hasUnlockedTech("mil_nuke") && player.getTechLevel() < NUKE_TECH_REQUIRED) {
            return "你的文明尚未掌握核武器（需解锁科技【核弹】或自身科技 ≥ " + NUKE_TECH_REQUIRED + "，当前 " + player.getTechLevel() + "）";
        }
        if (targetCivIds == null || targetCivIds.isEmpty()) return "没听清要核平谁。可以说「核平全世界」「核平最强的」这类话，我再判断。";
        int year = world.getYear();
        List<String> hit = new ArrayList<>(), skipped = new ArrayList<>();
        for (Long civId : targetCivIds) {
            Civilization v = world.findCivilization(civId);
            if (v == null) { skipped.add("id=" + civId + "（不存在）"); continue; }
            if (v.getPopulation() <= 0) { skipped.add(v.getName() + "（已灭亡）"); continue; }
            List<Integer> regions = new ArrayList<>(v.getTerritory());
            for (Integer rid : regions) {
                Region owned = world.getRegionMap().get(rid);
                if (owned != null) owned.setOwnerCivId(Region.UNOWNED);
                v.removeRegion(rid);
                combats.add(new CombatEvent((int) player.getId(), (int) v.getId(), rid, "nuke"));
            }
            if (regions.isEmpty()) combats.add(new CombatEvent((int) player.getId(), (int) v.getId(), 0, "nuke"));
            extinguish(v, year, "遭核打击，彻底毁灭");
            hit.add(v.getName());
        }
        if (engine != null && !hit.isEmpty()) engine.addChaos(15 * hit.size(), "核打击");
        if (hit.isEmpty()) return "没有可以核平的目标：" + String.join("、", skipped) + "。";
        String extraNote = "";
        if (tradeGeoWar != null) {
            tradeGeoWar.triggerNuclearWinter(30);
            extraNote += " 核冬尘埃笼罩星球 30 年。";
        }
        if (councilService != null && councilService.hasActivePolicy("NUCLEAR_NON_PROLIFERATION")) {
            if (engine != null) engine.addChaos(30, "违反核不扩散条约");
            for (Civilization other : world.aliveCivilizations()) {
                if (other.getId() != player.getId()) {
                    other.adjustRelation(player.getId(), -35);
                    player.adjustRelation(other.getId(), -35);
                }
            }
            record(year, EventType.WAR,
                    "【违反核不扩散条约】" + player.getName() + " 悍然动用核武器，世界混乱度 +30，诸国关系 -35！", 90);
            extraNote += " 已违反《核不扩散条约》，混乱度 +30、与诸国关系 -35！";
        }
        String names = String.join("、", hit);
        record(year, EventType.PLAYER_COMMAND, "【" + player.getName() + "】（" + player.personalityLabel() + "）对【" + names + "】发动核打击。", RARITY_NUKE);
        return "你向" + names + "投下核弹，" + names + "从地图上消失了。" + extraNote + (skipped.isEmpty() ? "" : "（跳过：" + String.join("、", skipped) + "）");
    }

    // ==================== 科技 / 扩张 / 自由行动 ====================

    private String doDevelopTech(Civilization player) {
        player.gainTech(DEVELOP_TECH_GAIN);
        if (engine != null) engine.addChaos(-1, "发展科技");
        player.addPoints(Civilization.POINT_SCIENCE, DEVELOP_TECH_SCIENCE_GAIN);
        record(world.getYear(), EventType.PLAYER_COMMAND, player.getName() + "集中资源发展科技（科技 +" + DEVELOP_TECH_GAIN + "）", RARITY_PEACEFUL);
        return "你投入资源发展科技，科技 +" + DEVELOP_TECH_GAIN + "（当前科技 " + player.getTechLevel() + "，科学点 +" + DEVELOP_TECH_SCIENCE_GAIN + "）。";
    }

    private String doResearch(Civilization player, String target) {
        if (target == null || target.isBlank()) return "没听清要研究什么。可以说「研究火器」「研究银行」，或者问「有什么能研究」。";
        TechNode node = TechTree.getByName(target);
        if (node == null) return "科技树里没有「" + target.trim() + "」。问一句「有什么能研究」可以看当前能研究的方向。";
        if (player.hasUnlockedTech(node.id())) return "【" + node.name() + "】已经解锁过了。";
        if (node.prerequisite() != null && !player.hasUnlockedTech(node.prerequisite())) {
            TechNode pre = TechTree.getById(node.prerequisite());
            return "需要先解锁 " + (pre != null ? pre.name() : node.prerequisite()) + "。";
        }
        Map<String, Integer> costs = TechTree.actualCosts(node, player);
        if (!TechTree.canAfford(player, costs)) {
            return "资源点不够（需要 " + TechTree.costText(costs) + "，当前 " + TechTree.costText(player.pointMap()) + "）。";
        }
        if (engine != null) {
            engine.unlockNodeForPlayer(world.getYear(), player, node);
            engine.addChaos(-1, "内政");
        } else {
            TechTree.pay(player, costs);
            TechTree.unlock(player, node);
            player.setTechLevel(player.getTechLevel() + node.techBonus());
            record(world.getYear(), EventType.PLAYER_COMMAND, player.getName() + "解锁了【" + node.name() + "】", RARITY_PEACEFUL);
        }
        return "已解锁【" + node.name() + "】，剩余 " + TechTree.costText(player.pointMap()) + "。";
    }

    private String doListResearch(Civilization player) {
        List<TechNode> available = TechTree.getAvailable(player);
        if (available.isEmpty()) return "当前没有可研究的科技：能解锁的都已经解锁了。";
        StringBuilder sb = new StringBuilder("当前可研究（共 ").append(available.size()).append(" 项，你有 ")
                .append(TechTree.costText(player.pointMap())).append("）：\n");
        for (String branch : TechTree.branches()) {
            List<String> names = available.stream().filter(n -> n.branch().equals(branch))
                    .map(n -> n.name() + "（" + TechTree.costText(TechTree.actualCosts(n, player))
                            + (TechTree.isPenalized(n, player) ? "，同组已选 ×2" : "") + "）").toList();
            if (!names.isEmpty()) sb.append("- ").append(TechTree.branchLabel(branch)).append("：").append(String.join("、", names)).append('\n');
        }
        List<String> others = available.stream().filter(n -> !TechTree.branches().contains(n.branch()))
                .map(n -> n.name() + "（" + TechTree.costText(TechTree.actualCosts(n, player)) + "）").toList();
        if (!others.isEmpty()) sb.append("- 基础：").append(String.join("、", others)).append('\n');
        return sb.append("已解锁 ").append(player.getUnlockedTechs().size()).append(" 项。说「研究某个科技名」即可花资源点解锁。").toString();
    }

    private String doExpand(Civilization player) {
        Region best = world.getRegionMap().all().stream()
                .filter(r -> r.isUnowned() && world.borders(player, r))
                .max(Comparator.comparingDouble(TerrainCalculator::expansionScore)).orElse(null);
        if (best == null) return "没有与领土接壤的无主区域可以扩张。";
        return annexWithMessage(player, best);
    }

    private String doExpandTo(Civilization player, String regionName) {
        Region r = findRegionByName(regionName);
        if (r == null) return "找不到区域「" + regionName + "」。";
        if (!r.isUnowned()) {
            Civilization owner = world.findCivilization(r.getOwnerCivId());
            return r.getName() + " 已经被 " + (owner != null ? owner.getName() : "其他势力") + " 占了。";
        }
        if (!world.borders(player, r)) return r.getName() + " 和你的领土不接壤，打不到。";
        return annexWithMessage(player, r);
    }

    private String doExpandAll(Civilization player) {
        int taken = 0;
        while (true) {
            List<Region> batch = world.getRegionMap().all().stream()
                    .filter(r -> r.isUnowned() && world.borders(player, r)).toList();
            if (batch.isEmpty()) break;
            for (Region r : batch) { annex(player, r); taken++; }
        }
        if (taken == 0) return "没有和你领土接壤的无主区域可以扩张。";
        record(world.getYear(), EventType.PLAYER_COMMAND, player.getName() + "一口气吞并了" + taken + "块无主区域", RARITY_PEACEFUL);
        return "你一口气吞并了 " + taken + " 块无主区域（当前 " + player.getTerritory().size() + " 块区域）。";
    }

    private String annexWithMessage(Civilization player, Region r) {
        annex(player, r);
        record(world.getYear(), EventType.PLAYER_COMMAND, player.getName() + "扩张至" + r.getName(), RARITY_PEACEFUL);
        return "你的领土扩张到了" + r.getName() + "（当前 " + player.getTerritory().size() + " 块区域）。";
    }

    private void annex(Civilization civ, Region region) {
        region.setOwnerCivId((int) civ.getId());
        civ.addRegion(region.getId());
        world.exploreAround(civ);
    }

    private static CapabilityGate matchCapabilityGate(String text) {
        if (text == null || text.isBlank()) return null;
        for (CapabilityGate g : CAPABILITY_GATES) {
            for (String kw : g.keywords()) if (text.contains(kw)) return g;
        }
        return null;
    }

    private static String capabilityGateFailure(Civilization player, String text) {
        CapabilityGate gate = matchCapabilityGate(text);
        if (gate == null || player.getUnlockedTechs().contains(gate.requiredNodeId())) return null;
        TechNode node = TechTree.getById(gate.requiredNodeId());
        return "你的文明还没解锁【" + (node != null ? node.name() : gate.label()) + "】（需要先研究对应的科技），这件事暂时做不到。";
    }

    private String doFree(Civilization player, String rawText, boolean failed, ParsedCommand cmd) {
        if (failed) return (cmd.freeReason() == null || cmd.freeReason().isBlank()) ? "你的文明当前还做不到这件事。" : cmd.freeReason();
        long[] effects = cmd.freeEffects();
        if (effects[0] != 0) {
            int after = (int) Math.max(0, Math.min(Integer.MAX_VALUE, (long) player.getTechLevel() + effects[0]));
            int delta = after - player.getTechLevel();
            if (delta > 0) player.gainTech(delta); else if (delta < 0) player.setTechLevel(after);
        }
        if (effects[1] != 0) player.setPopulation(Math.max(0, player.getPopulation() + effects[1]));
        if (effects[2] != 0 || effects[3] != 0) {
            engine.restoreState(Math.max(0, engine.getFood() + effects[2]),
                    Math.max(0, engine.getResources() + effects[3]), engine.currentEraIndex());
        }
        if (cmd.freeNewRegions() != null && !cmd.freeNewRegions().isEmpty()) {
            List<Integer> neighbors = player.getTerritory().isEmpty() ? List.of() : List.of(player.getTerritory().get(0));
            for (String name : cmd.freeNewRegions()) {
                if (name == null || name.isBlank()) continue;
                Region r = world.getRegionMap().addDynamicRegion(name.trim(), (int) player.getId(), neighbors);
                r.setExplored(true);
                player.addRegion(r.getId());
            }
            world.exploreAround(player);
        }

        List<String> extraNotes = new ArrayList<>();
        if (cmd.renameTo() != null && !cmd.renameTo().isBlank()) {
            String nextName = cmd.renameTo().length() > 20 ? cmd.renameTo().substring(0, 20) : cmd.renameTo();
            player.setName(nextName);
            extraNotes.add("改国号为「" + nextName + "」");
        }
        if (cmd.moveCapitalTo() != null && !cmd.moveCapitalTo().isBlank()) {
            Region cap = findRegionByName(cmd.moveCapitalTo());
            if (cap != null && cap.getOwnerCivId() == player.getId() && player.setCapital(cap.getId())) {
                extraNotes.add("迁都至「" + cap.getName() + "」");
            }
        }
        if (cmd.pointDeltas() != null && !cmd.pointDeltas().isEmpty()) {
            cmd.pointDeltas().forEach((pt, delta) -> {
                if (delta != null && delta != 0) player.addPoints(pt, delta);
            });
        }
        int[] sd = cmd.stateDeltas();
        if (sd != null && sd.length >= 5) {
            if (sd[0] != 0) player.addUnrest(sd[0]);
            if (sd[1] != 0) player.adjustCredibility(sd[1]);
            if (sd[2] != 0) player.addPrestige(sd[2]);
            if (sd[3] != 0) player.addCulture(sd[3]);
            if (sd[4] != 0) world.getPlanet().setCarbonLevel(world.getPlanet().getCarbonLevel() + sd[4]);
        }
        List<Civilization> others = world.aliveCivilizations().stream()
                .filter(c -> c.getId() != player.getId()).toList();
        if (cmd.relChanges() != null) {
            for (RelationDelta rc : cmd.relChanges()) {
                List<Long> ids = resolveOneTarget(rc.target(), player.getId(), others);
                if (!ids.isEmpty()) {
                    Civilization target = world.findCivilization(ids.get(0));
                    if (target != null) {
                        player.adjustRelation(target.getId(), rc.delta());
                        target.adjustRelation(player.getId(), rc.delta());
                        extraNotes.add("与" + target.getName() + "关系" + (rc.delta() >= 0 ? "+" : "") + rc.delta());
                    }
                }
            }
        }
        if (cmd.instigate() != null) {
            InstigateSpec sp = cmd.instigate();
            List<Long> aIds = resolveOneTarget(sp.civA(), player.getId(), others);
            List<Long> bIds = resolveOneTarget(sp.civB(), player.getId(), others);
            if (!aIds.isEmpty() && !bIds.isEmpty() && !aIds.get(0).equals(bIds.get(0))) {
                Civilization ca = world.findCivilization(aIds.get(0));
                Civilization cb = world.findCivilization(bIds.get(0));
                if (ca != null && cb != null) {
                    ca.adjustRelation(cb.getId(), sp.delta());
                    cb.adjustRelation(ca.getId(), sp.delta());
                    if (ca.relationTo(cb.getId()) < 10 && ca.isAlliedWith(cb.getId())) {
                        ca.breakAlliance(cb.getId());
                        cb.breakAlliance(ca.getId());
                    }
                    extraNotes.add(ca.getName() + "↔" + cb.getName() + "关系" + (sp.delta() >= 0 ? "+" : "") + sp.delta());
                }
            }
        }
        if (cmd.decree() != null && governanceService != null) {
            DecreeSpec ds = cmd.decree();
            String summary = ds.summary().isBlank()
                    ? String.format("年均 粮%+.1f 产%+.1f 科%+.1f 军%+.1f 文%+.1f", ds.foodPerYear(), ds.prodPerYear(), ds.sciPerYear(), ds.milPerYear(), ds.culPerYear())
                    : ds.summary();
            var ad = new GovernanceService.ActiveDecree(
                    "DEC-" + java.util.UUID.randomUUID().toString().substring(0, 6),
                    player.getId(), ds.title(), rawText, summary, world.getYear(), ds.durationYears(),
                    ds.foodPerYear(), ds.prodPerYear(), ds.sciPerYear(), ds.milPerYear(), ds.culPerYear(),
                    ds.unrestPer5Yr(), ds.carbonPerYear(), Map.of());
            var res = governanceService.addStructuredDecreeLocked(player, ad);
            if (res.ok()) extraNotes.add("已立项国策「" + ds.title() + "」");
        }

        String desc = !cmd.freeEvent().isBlank() ? cmd.freeEvent()
                : !cmd.freeNarrative().isBlank() ? cmd.freeNarrative() : "玩家自由行动";
        record(world.getYear(), EventType.PLAYER_COMMAND, player.getName() + "：" + desc, RARITY_PEACEFUL);
        String base = cmd.freeNarrative().isBlank() ? "你尝试了这项行动，世界因此有了变化。" : cmd.freeNarrative();
        return extraNotes.isEmpty() ? base : base + "（" + String.join("；", extraNotes) + "）";
    }

    // ==================== 混乱度 / 外交 / 聊天接口 ====================

    @GetMapping("/chaos")
    public ChaosState chaos() { return stateLock.withReadLock(() -> new ChaosState(engine == null ? 0 : engine.getChaosLevel())); }

    @GetMapping("/diplomacy")
    public DiplomacyState diplomacy(@RequestParam(required = false) String sessionId) {
        return stateLock.withReadLock(() -> {
            if (engine == null) return DiplomacyState.none();
            Civilization p = playerCivilization(sessionId);
            if (p == null) return DiplomacyState.none();
            int civId = (int) p.getId();
            EvolutionEngine.PendingDiplomacy pending = engine.getPendingDiplomacy(civId);
            return pending == null ? DiplomacyState.none()
                    : new DiplomacyState(true, pending.civId(), pending.civName(), pending.action(),
                            pending.actionLabel(), pending.civName() + pending.summary(), pending.year(),
                            engine.pendingDiplomacyCount(civId));
        });
    }

    @PostMapping("/diplomacy/propose")
    public DiplomacyProposeResult proposeDiplomacy(@RequestBody(required = false) DiplomacyProposeRequest req) {
        if (req == null || req.targetCivId() == null || req.targetCivId() <= 0) return new DiplomacyProposeResult(false, "请指定有效目标文明。");
        String act = req.action() == null ? "" : req.action().trim().toLowerCase();
        if (!Set.of("alliance", "peace", "trade", "war").contains(act)) return new DiplomacyProposeResult(false, "不支持的外交动作：" + act);

        EvolutionEngine.PendingDiplomacy[] pushed = new EvolutionEngine.PendingDiplomacy[1];
        int[] pushTarget = new int[1];
        GameEvent[] pushedEvent = new GameEvent[1];
        DiplomacyProposeResult result = stateLock.withWriteLock(() -> {
            Civilization actor = playerCivilization(req.sessionId());
            if (actor == null) return new DiplomacyProposeResult(false, NO_CIV_MSG);
            return proposeDiplomacyLocked(req.sessionId(), actor, req.targetCivId(), act, pushed, pushTarget, pushedEvent);
        });
        if (broadcaster != null) {
            if (pushed[0] != null) broadcaster.sendDiplomacy(pushTarget[0], pushed[0]);
            if (pushedEvent[0] != null) broadcaster.broadcastEvents(List.of(pushedEvent[0]));
        }
        return result;
    }

    private DiplomacyProposeResult proposeDiplomacyLocked(String sessionId, Civilization actor, long targetCivId,
            String act, EvolutionEngine.PendingDiplomacy[] pushed, int[] pushTarget, GameEvent[] pushedEvent) {
        Civilization target = world.findCivilization(targetCivId);
        if (target == null || target.getPopulation() <= 0) return new DiplomacyProposeResult(false, "目标文明不存在或已灭亡。");
        if (target.getId() == actor.getId()) return new DiplomacyProposeResult(false, "不能对自己发起外交。");
        int year = world.getYear();
        if ("war".equals(act)) {
            boolean wasAllied = actor.isAlliedWith(target.getId());
            actor.breakAlliance(target.getId()); target.breakAlliance(actor.getId());
            if (wasAllied) actor.adjustCredibility(-20);
            if (intrigueService != null && intrigueService.breakNonAggression(actor.getId(), target.getId())) {
                actor.adjustCredibility(-25);
                if (engine != null) engine.addChaos(15, "撕毁互不侵犯条约");
            }
            rememberBothWays(actor, target, year, "宣战", "我们向" + target.getName() + "宣战", actor.getName() + "向我们宣战", -1.0, DIP_WAR_REL);
            pushedEvent[0] = recordAndReturn(year, EventType.WAR, "【" + actor.getName() + "】正式向【" + target.getName() + "】宣战！", RARITY_ATTACK);
            return new DiplomacyProposeResult(true, "已向 " + target.getName() + " 宣战，同盟已解除。", "ACCEPT", 100, List.of(), null);
        }
        EvolutionEngine.DiplomacyAction dAct = "alliance".equals(act) ? EvolutionEngine.DiplomacyAction.ALLIANCE
                : "trade".equals(act) ? EvolutionEngine.DiplomacyAction.TRADE : EvolutionEngine.DiplomacyAction.REQUEST;
        String label = "peace".equals(act) ? "媾和" : dAct.getLabel();
        String summary = "peace".equals(act) ? "请求媾和" : dAct.getSummary();
        if (playerService != null && playerService.isControlledByOther((int) target.getId(), sessionId) && engine != null) {
            pushed[0] = new EvolutionEngine.PendingDiplomacy(actor.getId(), actor.getName(), dAct.name(), label, summary,
                    "【" + actor.getName() + "】向【" + target.getName() + "】" + summary + "。", year);
            pushTarget[0] = (int) target.getId();
            engine.enqueueDiplomacy(pushTarget[0], pushed[0]);
            return new DiplomacyProposeResult(true, "已向 " + target.getName() + " 发送" + label + "提案。", "PENDING", 0, List.of(), null);
        }
        DiplomacyEvaluator evaluator = diplomacyEvaluator != null
                ? diplomacyEvaluator
                : new DiplomacyEvaluator(world, engine, worldMapper, stateLock, playerService, intrigueService);
        DiplomacyEvaluator.EvaluationResult eval = evaluator.evaluate(actor, target, act);
        if ("REJECT".equals(eval.verdict())) {
            return new DiplomacyProposeResult(false,
                    target.getName() + " 拒绝了你的" + label + "请求（意愿 " + eval.score() + "/100）。",
                    "REJECT", eval.score(), eval.reasons(), null);
        }
        if ("CONDITIONAL".equals(eval.verdict())) {
            return new DiplomacyProposeResult(false,
                    target.getName() + " 对" + label + "有所顾虑（意愿 " + eval.score() + "/100），提出了附加条件。",
                    "CONDITIONAL", eval.score(), eval.reasons(), eval.counterOffer());
        }
        int rel = actor.relationTo(target.getId());
        if ("peace".equals(act)) {
            rememberBothWays(actor, target, year, "媾和", "我们与" + target.getName() + "达成媾和", "我们与" + actor.getName() + "达成媾和", 0.5, rel < 0 ? Math.min(20, -rel) : 5);
            pushedEvent[0] = recordAndReturn(year, EventType.PLAYER_COMMAND, "【" + actor.getName() + "】与【" + target.getName() + "】达成媾和。", RARITY_PEACEFUL);
            return new DiplomacyProposeResult(true, target.getName() + " 接受了你的媾和请求（意愿 " + eval.score() + "/100）。",
                    "ACCEPT", eval.score(), eval.reasons(), null);
        }
        if ("alliance".equals(act)) {
            actor.formAlliance(target.getId()); target.formAlliance(actor.getId());
            rememberBothWays(actor, target, year, "结盟", "我们与" + target.getName() + "结盟", "我们与" + actor.getName() + "结盟", 1.0, 30);
            pushedEvent[0] = recordAndReturn(year, EventType.PLAYER_COMMAND, "【" + actor.getName() + "】与【" + target.getName() + "】缔结同盟。", RARITY_PEACEFUL);
            return new DiplomacyProposeResult(true, target.getName() + " 接受了结盟请求，双方共享视野（意愿 " + eval.score() + "/100）！",
                    "ACCEPT", eval.score(), eval.reasons(), null);
        }
        actor.setResource(actor.getResource() + DIP_TRADE_GAIN); target.setResource(target.getResource() + DIP_TRADE_GAIN);
        rememberBothWays(actor, target, year, "通商", "我们与" + target.getName() + "通商", "我们与" + actor.getName() + "通商", 0.5, 5);
        pushedEvent[0] = recordAndReturn(year, EventType.PLAYER_COMMAND, "【" + actor.getName() + "】与【" + target.getName() + "】开启通商。", RARITY_PEACEFUL);
        return new DiplomacyProposeResult(true, target.getName() + " 同意通商，双方资源 +5（意愿 " + eval.score() + "/100）。",
                "ACCEPT", eval.score(), eval.reasons(), null);
    }

    @PostMapping("/diplomacy/counter/accept")
    public DiplomacyEvaluator.AcceptResult acceptCounterOffer(@RequestBody(required = false) CounterAcceptRequest req) {
        if (req == null || req.offerId() == null || req.offerId().isBlank()) {
            return new DiplomacyEvaluator.AcceptResult(false, "缺少反提案编号 offerId", null, 0);
        }
        if (diplomacyEvaluator == null) {
            return new DiplomacyEvaluator.AcceptResult(false, "外交评估服务未启用", null, 0);
        }
        return diplomacyEvaluator.acceptCounterOffer(req.sessionId(), req.offerId());
    }

    @PostMapping("/diplomacy/respond")
    public DiplomacyRespondResult respondDiplomacy(@RequestBody(required = false) DiplomacyRespondRequest req) {
        if (engine == null) return new DiplomacyRespondResult(false, "AI 外交未启用。", 0);
        String sid = req == null ? null : req.sessionId();
        boolean accept = req != null && Boolean.TRUE.equals(req.accept());
        return stateLock.withWriteLock(() -> {
            Civilization p = playerCivilization(sid);
            if (p == null) return new DiplomacyRespondResult(false, NO_CIV_MSG, 0);
            int civId = (int) p.getId();
            if (engine.getPendingDiplomacy(civId) == null) return new DiplomacyRespondResult(false, "当前没有待回应的外交。", 0);
            String msg = doDiplomacy(p, accept ? STANCE_AGREE : STANCE_REJECT, accept ? "同意" : "拒绝", new ArrayList<>());
            return new DiplomacyRespondResult(true, msg, engine.pendingDiplomacyCount(civId));
        });
    }

    private String doDiplomacy(Civilization player, String stance, String text, List<CombatEvent> combats) {
        if (engine == null) return "AI 外交未启用。";
        int pid = (int) player.getId();
        EvolutionEngine.PendingDiplomacy pending = engine.getPendingDiplomacy(pid);
        if (pending == null) return "当前没有待回应的外交。";
        Civilization envoy = world.findCivilization(pending.civId());
        if (envoy == null || envoy.getPopulation() <= 0) { engine.clearDiplomacy(pid); return pending.civName() + "已经灭亡，这条外交作废。"; }

        EvolutionEngine.DiplomacyAction action = parseDiplomacyAction(pending.action());
        String resolved = normalizeStance(stance, text);
        int year = world.getYear();
        String result;
        if (STANCE_WAR.equals(resolved)) {
            player.breakAlliance(envoy.getId()); envoy.breakAlliance(player.getId());
            result = "你对" + envoy.getName() + "开战。" + doAttack(player, List.of(envoy.getId()), combats);
            rememberBothWays(player, envoy, year, "开战", "我们对" + envoy.getName() + "开战", player.getName() + "对我们开战", -1.0, DIP_WAR_REL);
        } else if (STANCE_AGREE.equals(resolved)) {
            result = agreeDiplomacy(player, envoy, action, combats);
        } else {
            int penalty = (action == EvolutionEngine.DiplomacyAction.TRADE || action == EvolutionEngine.DiplomacyAction.GIFT
                    || action == EvolutionEngine.DiplomacyAction.AID) ? DIP_MILD_REJECT : DIP_HARSH_REJECT;
            rememberBothWays(player, envoy, year, "拒绝", "我们拒绝了" + envoy.getName(), envoy.getName() + "被" + player.getName() + "拒绝", -1.0, penalty);
            result = "你拒绝了" + envoy.getName() + "，双方关系 " + penalty + "。";
        }
        engine.clearDiplomacy(pid);
        record(year, EventType.PLAYER_COMMAND, "【" + player.getName() + "】回应【" + envoy.getName() + "】的外交（" + pending.actionLabel() + "）："
                + (STANCE_WAR.equals(resolved) ? "开战" : STANCE_AGREE.equals(resolved) ? "同意" : "拒绝"), RARITY_PEACEFUL);
        return result;
    }

    private String agreeDiplomacy(Civilization p, Civilization e, EvolutionEngine.DiplomacyAction a, List<CombatEvent> combats) {
        int year = world.getYear();
        if (engine != null && a != EvolutionEngine.DiplomacyAction.WAR) engine.addChaos(-3, a.getLabel());
        return switch (a) {
            case ALLIANCE -> {
                p.formAlliance(e.getId()); e.formAlliance(p.getId());
                rememberBothWays(p, e, year, "结盟", "我们与" + e.getName() + "结盟", "我们与" + p.getName() + "结盟", 1.0, 30);
                yield "你接受了" + e.getName() + "的结盟请求，双方缔结同盟并共享视野（关系 +30）。";
            }
            case MARRIAGE -> {
                rememberBothWays(p, e, year, "联姻", "我们与" + e.getName() + "联姻", "我们与" + p.getName() + "联姻", 1.0, 30);
                yield "你与" + e.getName() + "结为姻亲，双方关系 +30。";
            }
            case GIFT -> {
                rememberBothWays(p, e, year, "受礼", "我们收下了" + e.getName() + "的礼物", "我们向" + p.getName() + "送了礼", 0.5, 20);
                yield "你收下了" + e.getName() + "送来的礼物，双方关系 +20。";
            }
            case TRADE -> {
                p.setResource(p.getResource() + DIP_TRADE_GAIN); e.setResource(e.getResource() + DIP_TRADE_GAIN);
                rememberBothWays(p, e, year, "通商", "我们与" + e.getName() + "通商", "我们与" + p.getName() + "通商", 0.5, 5);
                yield "你与" + e.getName() + "开通商路，双方资源各 +5。";
            }
            case AID -> {
                if (engine != null) engine.restoreState(engine.getFood(), Math.max(0, engine.getResources() * DIP_AID_COST), engine.currentEraIndex());
                rememberBothWays(p, e, year, "援助", "我们援助了" + e.getName(), "我们得到了" + p.getName() + "的援助", 1.0, 15);
                yield "你向" + e.getName() + "伸出援手，双方关系 +15（世界资源 -5%）。";
            }
            case REQUEST, PROBE, THREATEN, ULTIMATUM -> {
                rememberBothWays(p, e, year, "让步", "我们对" + e.getName() + "作出让步", "我们对" + p.getName() + "施压得逞", 0.5, 10);
                yield "你满足了" + e.getName() + "的要求，双方关系 +10。";
            }
            case WAR -> {
                p.breakAlliance(e.getId()); e.breakAlliance(p.getId());
                yield "你选择迎战。" + doAttack(p, List.of(e.getId()), combats);
            }
        };
    }

    @PostMapping("/chat/send")
    public ChatSendResult sendChat(@RequestBody(required = false) ChatSendRequest req) {
        if (chatRoomService == null) return new ChatSendResult(false, null, "聊天服务未启用");
        if (req == null || req.text() == null || req.text().isBlank()) return new ChatSendResult(false, null, "消息内容不能为空");
        String sid = req.sessionId();
        Player sender = (sid != null && !sid.isBlank() && playerService != null) ? playerService.get(sid) : null;
        int fromCivId = stateLock.withReadLock(() -> { Civilization c = playerCivilization(sid); return c == null ? 0 : (int) c.getId(); });
        String fromName = sender != null ? sender.getName() : (fromCivId > 0 ? "文明-" + fromCivId : "匿名");
        ChatRoomService.ChatMessage msg = chatRoomService.send(sid, fromName, fromCivId, req.channel(), req.toCivId(), req.text());
        if (msg == null) return new ChatSendResult(false, null, "发送失败（内容为空或私聊目标无效）");
        if (broadcaster != null) {
            broadcaster.broadcastChat(msg, v -> ChatRoomService.isVisibleTo(msg, v, stateLock.withReadLock(() -> alliedCivIdsOf(v))));
        }
        return new ChatSendResult(true, msg, null);
    }

    @GetMapping("/chat/messages")
    public List<ChatRoomService.ChatMessage> listChatMessages(@RequestParam(required = false) String sessionId,
            @RequestParam(required = false) Long afterId, @RequestParam(required = false) Integer limit) {
        if (chatRoomService == null) return List.of();
        int safeLimit = (limit == null || limit <= 0) ? ChatRoomService.DEFAULT_HISTORY_LIMIT : limit;
        return stateLock.withReadLock(() -> {
            Civilization v = playerCivilization(sessionId);
            int vid = v == null ? 0 : (int) v.getId();
            return chatRoomService.listVisible(vid, alliedCivIdsOf(vid), afterId, safeLimit);
        });
    }

    // ==================== 辅助方法 ====================

    private void rememberBothWays(Civilization a, Civilization b, int year, String type, String ad, String bd, double s, int totalDelta) {
        exchangeMemory(a, b, year, type, ad, s, totalDelta);
        exchangeMemory(b, a, year, type, bd, s, totalDelta);
    }

    private void exchangeMemory(Civilization actor, Civilization target, int year, String type, String desc, double s, int totalDelta) {
        double c = Math.max(-1.0, Math.min(1.0, s));
        actor.remember(new Memory(year, type, (int) target.getId(), desc, c));
        int rest = totalDelta - (int) Math.round(c * 10);
        if (rest != 0) actor.adjustRelation(target.getId(), rest);
    }

    private Set<Integer> alliedCivIdsOf(int viewerCivId) {
        Civilization v = viewerCivId <= 0 ? null : world.findCivilization(viewerCivId);
        if (v == null) return Set.of();
        Set<Integer> res = new LinkedHashSet<>();
        for (Civilization o : world.getCivilizations()) {
            if (o.getId() != viewerCivId && o.getPopulation() > 0 && v.isAlliedWith(o.getId()) && o.isAlliedWith(viewerCivId)) res.add((int) o.getId());
        }
        return res;
    }

    private Civilization playerCivilization(String sessionId) {
        int cid = playerService != null ? playerService.resolveCivId(sessionId) : (int) PLAYER_CIV_ID;
        Civilization c = cid > 0 ? world.findCivilization(cid) : null;
        return (c != null && c.getPopulation() > 0) ? c : null;
    }

    private Region findRegionByName(String name) {
        if (name == null || name.isBlank()) return null;
        String w = name.trim();
        for (Region r : world.getRegionMap().all()) if (r.getName().equals(w)) return r;
        for (Region r : world.getRegionMap().all()) if (r.getName().contains(w) || w.contains(r.getName())) return r;
        return null;
    }

    private List<Long> expandScope(String scope, String target, Civilization player) {
        long pid = player.getId();
        List<Civilization> others = world.aliveCivilizations().stream().filter(c -> c.getId() != pid).toList();
        return switch (scope.toUpperCase()) {
            case "ALL" -> others.stream().map(Civilization::getId).toList();
            case "STRONGEST" -> others.stream().max(Comparator.comparingLong(Civilization::getPopulation)).map(c -> List.of(c.getId())).orElse(List.of());
            case "WEAKEST" -> others.stream().min(Comparator.comparingLong(Civilization::getPopulation)).map(c -> List.of(c.getId())).orElse(List.of());
            case "NEIGHBOR" -> others.stream().filter(c -> isNearNeighbor(player, c)).map(Civilization::getId).toList();
            case "ONE" -> resolveOneTarget(target, pid, others);
            default -> List.of();
        };
    }

    private boolean isNearNeighbor(Civilization player, Civilization other) {
        if (world.borderRegionBetween(player, other) != null) return true;
        for (Integer rid : other.getTerritory()) {
            Region own = world.getRegionMap().get(rid);
            if (own == null) continue;
            for (Integer gapId : own.getNeighbors()) {
                Region gap = world.getRegionMap().get(gapId);
                if (gap != null && gap.isUnowned() && world.borders(player, gap)) return true;
            }
        }
        return false;
    }

    private List<Long> resolveOneTarget(String target, long pid, List<Civilization> others) {
        if (target == null || target.isBlank()) return List.of();
        String w = target.trim();
        for (Civilization c : others) if (c.getName().equals(w)) return List.of(c.getId());
        for (Civilization c : others) if (c.getName().contains(w) || w.contains(c.getName())) return List.of(c.getId());
        Region r = findRegionByName(w);
        if (r != null && !r.isUnowned() && r.getOwnerCivId() != pid) return List.of((long) r.getOwnerCivId());
        return List.of();
    }

    private String buildUserStatePrompt(String text, Civilization player) {
        StringBuilder sb = new StringBuilder();
        long aliveOthers = world.getCivilizations().stream().filter(c -> c.getId() != player.getId() && c.getPopulation() > 0).count();
        sb.append("年份=").append(world.getYear()).append(" | 世界科技=").append(world.totalTech())
                .append(" | 存活他国=").append(aliveOthers).append(" | 世界人口=").append(world.totalPopulation()).append('\n');
        sb.append("玩家: id=").append(player.getId()).append(", 名=").append(player.getName())
                .append(", 人口=").append(player.getPopulation()).append(", 科技=").append(player.getTechLevel())
                .append(", 四柱=").append(player.getScience()).append('/').append(player.getWelfare())
                .append('/').append(player.getResource()).append('/').append(player.getMilitary()).append('\n');
        sb.append("领土: ").append(joinRegionNames(player.getTerritory())).append('\n');
        sb.append("可扩张: ").append(world.getRegionMap().all().stream()
                .filter(r -> r.isUnowned() && world.borders(player, r)).map(Region::getName)
                .reduce((a, b) -> a + " " + b).orElse("（无）")).append('\n');
        sb.append("已解锁科技: ").append(player.getUnlockedTechs().size()).append(unlockedTechNames(player)).append('\n');
        sb.append("资源点: ").append(TechTree.costText(player.pointMap())).append('\n');
        sb.append("可研究: ").append(availableTechNames(player)).append('\n');
        if (governanceService != null) {
            String govSummary = governanceService.summaryForPrompt(player.getId());
            if (!govSummary.isBlank()) sb.append(govSummary).append('\n');
        }
        if (engine != null) {
            EvolutionEngine.PendingDiplomacy p = engine.getPendingDiplomacy((int) player.getId());
            if (p != null) sb.append("待回应外交: ").append(p.civName()).append("(id=").append(p.civId()).append(") ")
                    .append(p.actionLabel()).append(" — ").append(p.message()).append('\n');
        }
        sb.append("存活文明:\n");
        for (Civilization c : world.aliveCivilizations()) {
            String rel = c.getId() == player.getId() ? "自己" : world.borderRegionBetween(player, c) != null ? "接壤" : "不接壤";
            sb.append("  id=").append(c.getId()).append(",名=").append(c.getName()).append(",人=").append(c.getPopulation())
                    .append(",科=").append(c.getTechLevel()).append(",地=").append(c.getTerritory().size()).append(",").append(rel).append('\n');
        }
        sb.append("最近事件:\n");
        List<GameEvent> evs = worldMapper.selectEvents();
        if (evs == null || evs.isEmpty()) sb.append("  （无）\n");
        else for (int i = evs.size() - 1; i >= Math.max(0, evs.size() - PROMPT_EVENT_LIMIT); i--) {
            GameEvent e = evs.get(i);
            sb.append("  [").append(e.year()).append("] ").append(e.type().getLabel()).append(": ").append(e.description()).append('\n');
        }
        return sb.append("\n玩家指令: ").append(text).toString();
    }

    private String joinRegionNames(List<Integer> ids) {
        if (ids.isEmpty()) return "（无）";
        List<String> names = new ArrayList<>();
        for (Integer id : ids) { Region r = world.getRegionMap().get(id); if (r != null) names.add(r.getName()); }
        return String.join(" ", names);
    }

    private String unlockedTechNames(Civilization p) {
        if (p.getUnlockedTechs().isEmpty()) return "";
        List<String> names = new ArrayList<>();
        for (String id : p.getUnlockedTechs()) { TechNode n = TechTree.getById(id); if (n != null) names.add(n.name()); }
        return "（" + String.join("、", names) + "）";
    }

    private String availableTechNames(Civilization p) {
        List<TechNode> avail = TechTree.getAvailable(p);
        if (avail.isEmpty()) return "（无，已全部解锁）";
        List<String> parts = new ArrayList<>();
        for (String b : TechTree.branches()) {
            List<String> ns = avail.stream().filter(n -> n.branch().equals(b)).map(TechNode::name).toList();
            if (!ns.isEmpty()) parts.add(TechTree.branchLabel(b) + "：" + String.join("、", ns));
        }
        return String.join("；", parts);
    }

    private static EvolutionEngine.DiplomacyAction parseDiplomacyAction(String name) {
        if (name == null) return EvolutionEngine.DiplomacyAction.REQUEST;
        try { return EvolutionEngine.DiplomacyAction.valueOf(name.trim()); }
        catch (IllegalArgumentException e) { return EvolutionEngine.DiplomacyAction.REQUEST; }
    }

    private static String normalizeStance(String stance, String text) {
        String s = stance == null ? "" : stance.trim().toLowerCase();
        if (STANCE_AGREE.equals(s) || STANCE_REJECT.equals(s) || STANCE_WAR.equals(s)) return s;
        String t = text == null ? "" : text.trim();
        if (t.contains("开战") || t.contains("宣战") || t.contains("进攻") || t.contains("出兵")) return STANCE_WAR;
        if (t.contains("拒绝") || t.contains("不") || t.contains("否")) return STANCE_REJECT;
        if (t.contains("同意") || t.contains("接受") || t.contains("答应") || t.contains("可以") || t.contains("好")) return STANCE_AGREE;
        return STANCE_REJECT;
    }

    private static String previewAiReply(String reply) {
        String flat = reply.replaceAll("\\s+", " ").trim();
        return flat.length() <= AI_REPLY_PREVIEW_CHARS ? flat : flat.substring(0, AI_REPLY_PREVIEW_CHARS) + "…";
    }

    private static long parseLong(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return 0L;
        if (node.isNumber()) return Math.round(node.asDouble());
        try { return Math.round(Double.parseDouble(node.asText("").trim().replace("+", "").replace(",", ""))); }
        catch (NumberFormatException e) { return 0L; }
    }

    private static long clamp(long v, long limit) { return Math.max(-limit, Math.min(limit, v)); }

    private void record(int year, EventType type, String desc, int rarity) {
        if (worldMapper != null) worldMapper.insertEvent(new GameEvent(year, type, desc, rarity));
    }

    private GameEvent recordAndReturn(int year, EventType type, String desc, int rarity) {
        GameEvent ev = new GameEvent(year, type, desc, rarity);
        if (worldMapper instanceof WorldMapperImpl impl) return impl.insertAndReturn(ev);
        if (worldMapper != null) worldMapper.insertEvent(ev);
        return ev;
    }

    // ==================== DTO ====================

    public record ChaosState(int chaosLevel) {}
    public record DiplomacyProposeRequest(String sessionId, Integer targetCivId, String action) {}
    public record CounterAcceptRequest(String sessionId, String offerId) {}
    public record DiplomacyProposeResult(boolean ok, String message, String status, int score,
            List<String> reasons, DiplomacyEvaluator.CounterOffer counterOffer) {
        public DiplomacyProposeResult(boolean ok, String message) {
            this(ok, message, ok ? "ACCEPT" : "REJECT", 0, List.of(), null);
        }
    }
    public record DiplomacyRespondRequest(String sessionId, Boolean accept) {}
    public record DiplomacyRespondResult(boolean ok, String message, int remainingCount) {}
    public record DiplomacyState(boolean pending, long civId, String civName, String action,
            String actionLabel, String prompt, int year, int remainingCount) {
        static DiplomacyState none() { return new DiplomacyState(false, 0, null, null, null, null, 0, 0); }
    }
    public record ChatSendRequest(String sessionId, String channel, Integer toCivId, String text) {}
    public record ChatSendResult(boolean ok, ChatRoomService.ChatMessage message, String error) {}
    public record CommandRequest(String text, String sessionId) {}
    public record CombatEvent(int attackerCivId, int defenderCivId, int regionId, String type) {}
    public record CommandResult(String result, String error, List<CombatEvent> combatEvents, String chaosChange,
            DiplomacyProposeResult diplomacyResult) {
        public CommandResult(String result, String error) { this(result, error, List.of(), null, null); }
        public CommandResult(String result, String error, List<CombatEvent> combatEvents) { this(result, error, combatEvents, null, null); }
        public CommandResult(String result, String error, List<CombatEvent> combatEvents, String chaosChange) {
            this(result, error, combatEvents, chaosChange, null);
        }
    }
    private static double clampDouble(double v, double min, double max) {
        return Double.isFinite(v) ? Math.max(min, Math.min(max, v)) : 0.0;
    }
    private record RelationDelta(String target, int delta) {}
    private record InstigateSpec(String civA, String civB, int delta) {}
    private record DecreeSpec(String title, String summary, int durationYears,
            double foodPerYear, double prodPerYear, double sciPerYear, double milPerYear, double culPerYear,
            int unrestPer5Yr, double carbonPerYear) {}
    private record ParsedCommand(String action, String scope, String target, String replyText, String stance,
            String diplomacyAction, int[] pillarDelta, boolean freeFailed, String freeReason, String freeNarrative,
            String freeEvent, long[] freeEffects, List<String> freeNewRegions,
            String renameTo, String moveCapitalTo, Map<String, Integer> pointDeltas, int[] stateDeltas,
            List<RelationDelta> relChanges, InstigateSpec instigate, DecreeSpec decree) {}
}
