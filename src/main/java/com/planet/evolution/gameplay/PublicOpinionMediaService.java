package com.planet.evolution.gameplay;

import java.util.ArrayList;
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
 * 国家舆论媒体、执政合法性、四大全民公投（带 10 年民意授权）与全球软实力外交系统：
 * 新闻自由 / 公共广电 / 国家喉舌、减税/国防/绿色转型/宪政改革公投、
 * 世界博览会 / 国际奖学金 / 人道主义救援与主权新闻头条流。
 */
@Service
public class PublicOpinionMediaService implements GameplayTickHook {

    public static final String MEDIA_FREE = "FREE_PRESS";
    public static final String MEDIA_PUBLIC = "PUBLIC_BROADCAST";
    public static final String MEDIA_STATE = "STATE_MEDIA";

    public static final String REF_TAX = "TAX_CUT_MANDATE";
    public static final String REF_WAR = "WAR_AUTHORIZATION";
    public static final String REF_GREEN = "GREEN_TRANSITION";
    public static final String REF_CONST = "CONSTITUTIONAL_REFORM";

    public static final String SOFT_EXPO = "CULTURAL_FESTIVAL";
    public static final String SOFT_SCHOLAR = "FOREIGN_SCHOLARSHIPS";
    public static final String SOFT_RELIEF = "HUMANITARIAN_RELIEF";

    private static final int REF_COOLDOWN = 6;
    private static final int EXPO_COOLDOWN = 4;
    private static final int MAX_HEADLINES = 20;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class ActiveMandate {
        public String topic = "";
        public String title = "";
        public int yearsLeft = 10;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Headline(int year, String category, String title, String summary) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class CivMediaState {
        public String stance = MEDIA_PUBLIC;
        public int lastReferendumYear = -999;
        public int lastExpoYear = -999;
        public ActiveMandate activeMandate = null;
        public List<Headline> headlines = new ArrayList<>();
    }

    public record MediaBonusSummary(double foodPerYear, double prodPerYear, double sciPerYear,
            double milPerYear, double culPerYear) {
        public static final MediaBonusSummary ZERO = new MediaBonusSummary(0, 0, 0, 0, 0);
    }

    public record MediaState(boolean ok, long civId, String civName, double treasury,
            String stance, String stanceLabel, int legitimacy,
            int referendumCooldownLeft, int expoCooldownLeft,
            ActiveMandate activeMandate, MediaBonusSummary annualBonus,
            List<Headline> headlines, List<GovernanceService.ForeignCivBrief> otherCivs) {}

    public record ActionResult(boolean ok, String message, MediaState state) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MediaSnapshot(Map<Long, CivMediaState> civs) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;
    private final Map<Long, CivMediaState> statesByCiv = new LinkedHashMap<>();

    private volatile ObjectProvider<MacroEconomyService> macroProvider;
    private volatile MacroEconomyService directMacro;

    @Autowired
    public PublicOpinionMediaService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            @Autowired(required = false) PlayerService playerService) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.playerService = playerService;
    }

    @Autowired(required = false)
    public void setMacroProvider(ObjectProvider<MacroEconomyService> provider) {
        this.macroProvider = provider;
    }

    public void setMacroEconomyService(MacroEconomyService svc) {
        this.directMacro = svc;
    }

    private MacroEconomyService resolvedMacro() {
        if (directMacro != null) return directMacro;
        return macroProvider != null ? macroProvider.getIfAvailable() : null;
    }

    // ==================== 演化与存档钩子 ====================

    @Override
    public String stateKey() {
        return "public_opinion_media";
    }

    @Override
    public void onTick(int year) {
        stateLock.withWriteLock(() -> {
            for (Civilization civ : world.aliveCivilizations()) {
                long cid = civ.getId();
                CivMediaState st = statesByCiv.get(cid);
                if (st == null) continue;
                if (MEDIA_STATE.equals(st.stance) && year > 0 && year % 3 == 0) {
                    civ.setUnrest(civ.getUnrest() - 2);
                }
                if (st.activeMandate != null) {
                    st.activeMandate.yearsLeft--;
                    if (st.activeMandate.yearsLeft <= 0) {
                        addHeadline(st, year, "授权届满", "「" + st.activeMandate.title + "」10 年民意授权自然期满。");
                        st.activeMandate = null;
                    }
                }
            }
        });
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(statesByCiv::clear);
    }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> new MediaSnapshot(new LinkedHashMap<>(statesByCiv)));
    }

    @Override
    public void importState(JsonNode node, ObjectMapper mapper) {
        if (node == null || node.isNull()) return;
        try {
            MediaSnapshot snap = mapper.treeToValue(node, MediaSnapshot.class);
            stateLock.withWriteLock(() -> {
                statesByCiv.clear();
                if (snap.civs() != null) statesByCiv.putAll(snap.civs());
            });
        } catch (Exception ignored) {
            // 存档兼容
        }
    }

    // ==================== 查询接口 ====================

    public MediaState getState(String sessionId) {
        return stateLock.withReadLock(() -> buildStateLocked(resolvePlayerCivId(sessionId)));
    }

    public MediaBonusSummary estimateAnnualBonus(long civId) {
        return stateLock.withReadLock(() -> {
            CivMediaState st = statesByCiv.get(civId);
            if (st == null) return MediaBonusSummary.ZERO;
            return computeBonusLocked(st);
        });
    }

    // ==================== 媒体体制 / 全民公投 / 软实力 ====================

    public ActionResult setMediaStance(String sessionId, String rawStance) {
        String s = normalizeStance(rawStance);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivMediaState st = statesByCiv.computeIfAbsent(pid, k -> new CivMediaState());
            st.stance = s;
            String msg = "已将新闻体制调整为「" + stanceLabel(s) + "」";
            addHeadline(st, world.getYear(), "新闻法改革", civ.getName() + " 正式确立「" + stanceLabel(s) + "」舆论体系。");
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 52, civ.getName() + " " + msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult holdReferendum(String sessionId, String rawTopic) {
        String topic = normalizeRefTopic(rawTopic);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivMediaState st = statesByCiv.computeIfAbsent(pid, k -> new CivMediaState());
            int year = world.getYear();
            int cd = Math.max(0, REF_COOLDOWN - (year - st.lastReferendumYear));
            if (cd > 0) {
                return new ActionResult(false, "全民公投冷却中，还需 " + cd + " 年", buildStateLocked(pid));
            }
            int leg = computeLegitimacy(civ, st);
            double mod = switch (topic) {
                case REF_TAX -> 8.0;
                case REF_GREEN -> 4.0;
                case REF_WAR -> -4.0;
                default -> 2.0;
            };
            double yesPct = clamp(50.0 + (leg - 50) * 0.65 - civ.getUnrest() * 0.45 + mod, 15.0, 92.0);
            int yesInt = (int) Math.round(yesPct);
            boolean passed = yesPct >= 50.0;
            st.lastReferendumYear = year;
            String title = refLabel(topic);
            String msg;
            if (passed) {
                ActiveMandate m = new ActiveMandate();
                m.topic = topic;
                m.title = title;
                m.yearsLeft = 10;
                st.activeMandate = m;
                switch (topic) {
                    case REF_TAX -> { civ.setPrestige(civ.getPrestige() + 10); civ.setUnrest(civ.getUnrest() - 8); }
                    case REF_WAR -> { civ.setPrestige(civ.getPrestige() + 12); civ.addPoints(Civilization.POINT_MILITARY, 15); }
                    case REF_GREEN -> {
                        Planet p = world.getPlanet();
                        if (p != null) p.setCarbonLevel(Math.max(200.0, p.getCarbonLevel() - 25.0));
                        civ.addPoints(Civilization.POINT_SCIENCE, 12);
                        civ.setCredibility(civ.getCredibility() + 8);
                    }
                    default -> {
                        civ.setCredibility(civ.getCredibility() + 15);
                        civ.addPoints(Civilization.POINT_CULTURE, 15);
                        civ.setUnrest(civ.getUnrest() - 6);
                    }
                }
                msg = "「" + title + "」以 " + yesInt + "% 赞成票高票通过！获得 10 年强力民意授权。";
            } else {
                civ.setUnrest(civ.getUnrest() + 4);
                civ.setPrestige(civ.getPrestige() - 5);
                msg = "「" + title + "」仅获 " + yesInt + "% 赞成票，未能通过（民怨 +4、威望 -5）。";
            }
            addHeadline(st, year, "全民公投", msg);
            emitEvent(year, EventType.PLAYER_COMMAND, 64, "【" + civ.getName() + "公投】" + msg);
            return new ActionResult(passed, msg, buildStateLocked(pid));
        });
    }

    public ActionResult launchSoftPower(String sessionId, String rawKind, Long targetCivId) {
        String kind = rawKind == null ? "" : rawKind.trim().toUpperCase();
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            CivMediaState st = statesByCiv.computeIfAbsent(pid, k -> new CivMediaState());
            MacroEconomyService macro = resolvedMacro();
            int year = world.getYear();

            if (SOFT_EXPO.equals(kind)) {
                int cd = Math.max(0, EXPO_COOLDOWN - (year - st.lastExpoYear));
                if (cd > 0) return new ActionResult(false, "世界博览会筹办冷却中，还需 " + cd + " 年", buildStateLocked(pid));
                if (macro != null && macro.getTreasury(pid) < 50.0) {
                    return new ActionResult(false, "举办世界博览会需要 50 国库储备", buildStateLocked(pid));
                }
                if (macro != null) macro.adjustTreasury(pid, -50.0);
                st.lastExpoYear = year;
                civ.setPrestige(civ.getPrestige() + 15);
                civ.addPoints(Civilization.POINT_CULTURE, 18);
                for (Civilization other : world.aliveCivilizations()) {
                    if (other.getId() == pid) continue;
                    civ.adjustRelation(other.getId(), 8);
                    other.adjustRelation(pid, 8);
                }
                String msg = "成功主办世界博览会！威望 +15、文化 +18，全球他国关系 +8。";
                addHeadline(st, year, "世界盛会", msg);
                emitEvent(year, EventType.PLAYER_COMMAND, 62, civ.getName() + " " + msg);
                return new ActionResult(true, msg, buildStateLocked(pid));
            }

            if (targetCivId == null || targetCivId == pid) {
                return new ActionResult(false, "请选择一个有效的他国作为软实力交流对象", buildStateLocked(pid));
            }
            Civilization tgt = world.findCivilization(targetCivId);
            if (tgt == null || tgt.getPopulation() <= 0) {
                return new ActionResult(false, "目标文明不存在或已灭亡", buildStateLocked(pid));
            }

            if (SOFT_SCHOLAR.equals(kind)) {
                if (macro != null && macro.getTreasury(pid) < 40.0) {
                    return new ActionResult(false, "设立国际奖学金需要 40 国库储备", buildStateLocked(pid));
                }
                if (macro != null) macro.adjustTreasury(pid, -40.0);
                civ.addPoints(Civilization.POINT_SCIENCE, 10);
                civ.adjustRelation(targetCivId, 14);
                tgt.adjustRelation(pid, 14);
                String msg = "向「" + tgt.getName() + "」开放国际奖学金与智库交流：科学 +10、双边关系 +14。";
                addHeadline(st, year, "教育外交", msg);
                return new ActionResult(true, msg, buildStateLocked(pid));
            }

            if (SOFT_RELIEF.equals(kind)) {
                if (macro != null && macro.getTreasury(pid) < 45.0) {
                    return new ActionResult(false, "国际人道救援需要 45 国库储备", buildStateLocked(pid));
                }
                if (macro != null) macro.adjustTreasury(pid, -45.0);
                civ.setCredibility(civ.getCredibility() + 12);
                civ.adjustRelation(targetCivId, 15);
                tgt.adjustRelation(pid, 15);
                tgt.setUnrest(tgt.getUnrest() - 10);
                String msg = "向「" + tgt.getName() + "」派遣国际人道救援队：信誉 +12、关系 +15，对方民怨 -10。";
                addHeadline(st, year, "人道救援", msg);
                emitEvent(year, EventType.PLAYER_COMMAND, 58, civ.getName() + " " + msg);
                return new ActionResult(true, msg, buildStateLocked(pid));
            }
            return new ActionResult(false, "未知的软实力行动类型：" + rawKind, buildStateLocked(pid));
        });
    }

    // ==================== 内部工具 ====================

    private MediaBonusSummary computeBonusLocked(CivMediaState st) {
        double food = 0, prod = 0, sci = 0, mil = 0, cul = 0;
        switch (st.stance) {
            case MEDIA_FREE -> { sci += 1.2; cul += 1.0; }
            case MEDIA_STATE -> mil += 1.0;
            default -> { cul += 0.6; sci += 0.4; }
        }
        if (st.activeMandate != null && st.activeMandate.yearsLeft > 0) {
            switch (st.activeMandate.topic) {
                case REF_TAX -> food += 1.2;
                case REF_WAR -> mil += 1.5;
                case REF_GREEN -> sci += 1.2;
                case REF_CONST -> cul += 1.2;
                default -> {}
            }
        }
        return new MediaBonusSummary(round2(food), round2(prod), round2(sci), round2(mil), round2(cul));
    }

    private static int computeLegitimacy(Civilization civ, CivMediaState st) {
        int stanceBonus = switch (st.stance) {
            case MEDIA_FREE -> 5;
            case MEDIA_STATE -> -5;
            default -> 0;
        };
        double val = 55.0 + (civ.getCredibility() - 50) * 0.45 + (civ.getPrestige() - 30) * 0.25
                - civ.getUnrest() * 0.55 + stanceBonus;
        return (int) Math.round(clamp(val, 5.0, 100.0));
    }

    private MediaState buildStateLocked(long pid) {
        Civilization civ = world.findCivilization(pid);
        if (civ == null || civ.getPopulation() <= 0) {
            return new MediaState(false, -1L, "", 0, MEDIA_PUBLIC, stanceLabel(MEDIA_PUBLIC), 50,
                    0, 0, null, MediaBonusSummary.ZERO, List.of(), List.of());
        }
        CivMediaState st = statesByCiv.getOrDefault(pid, new CivMediaState());
        MacroEconomyService macro = resolvedMacro();
        double treasury = macro != null ? macro.getTreasury(pid) : 120.0;
        int year = world.getYear();
        int refCd = Math.max(0, REF_COOLDOWN - (year - st.lastReferendumYear));
        int expoCd = Math.max(0, EXPO_COOLDOWN - (year - st.lastExpoYear));
        List<GovernanceService.ForeignCivBrief> others = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() == pid) continue;
            others.add(new GovernanceService.ForeignCivBrief(c.getId(), c.getName(),
                    civ.relationTo(c.getId()), civ.isAlliedWith(c.getId()), c.getTerritory().size()));
        }
        return new MediaState(true, pid, civ.getName(), round2(treasury),
                st.stance, stanceLabel(st.stance), computeLegitimacy(civ, st),
                refCd, expoCd, st.activeMandate, computeBonusLocked(st),
                new ArrayList<>(st.headlines), others);
    }

    private static void addHeadline(CivMediaState st, int year, String cat, String summary) {
        st.headlines.add(0, new Headline(year, cat, cat, summary));
        while (st.headlines.size() > MAX_HEADLINES) st.headlines.remove(st.headlines.size() - 1);
    }

    public static String normalizeStance(String raw) {
        String s = raw == null ? "" : raw.trim().toUpperCase();
        return switch (s) {
            case MEDIA_FREE, "FREE" -> MEDIA_FREE;
            case MEDIA_STATE, "STATE" -> MEDIA_STATE;
            default -> MEDIA_PUBLIC;
        };
    }

    public static String stanceLabel(String s) {
        return switch (normalizeStance(s)) {
            case MEDIA_FREE -> "新闻自由";
            case MEDIA_STATE -> "国家喉舌";
            default -> "公共广电";
        };
    }

    public static String normalizeRefTopic(String raw) {
        String t = raw == null ? "" : raw.trim().toUpperCase();
        return switch (t) {
            case REF_WAR, "WAR" -> REF_WAR;
            case REF_GREEN, "GREEN" -> REF_GREEN;
            case REF_CONST, "CONST" -> REF_CONST;
            default -> REF_TAX;
        };
    }

    public static String refLabel(String topic) {
        return switch (normalizeRefTopic(topic)) {
            case REF_WAR -> "国防与安全授权公投";
            case REF_GREEN -> "绿色碳中和公投";
            case REF_CONST -> "现代宪政改革公投";
            default -> "全民减税授权公投";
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

    private static double clamp(double v, double min, double max) { return Math.max(min, Math.min(max, v)); }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
