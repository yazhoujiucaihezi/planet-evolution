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
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EventType;
import com.planet.evolution.simulation.GameEvent;

/**
 * 全球战略大宗商品交易所（能源油气 / 战略金属 / 战略粮食 / 核燃料铀 / 高端芯片）：
 * 实时行情、买卖储备、资源转化国力、OPEC 式限产拉价、定向禁运；
 * 以及文明 VI / EU4 式「自由多条款双边条约起草室」（支持实时 AI 成交意向评估与原子化签约执行）。
 */
@Service
public class GlobalMarketService implements GameplayTickHook {

    public static final String COMM_ENERGY = "ENERGY";
    public static final String COMM_METALS = "METALS";
    public static final String COMM_GRAIN = "GRAIN";
    public static final String COMM_URANIUM = "URANIUM";
    public static final String COMM_CHIPS = "TECH_CHIPS";

    private record CommDef(String id, String label, double basePrice, String consumeHint) {}

    private static final List<CommDef> COMMODITIES = List.of(
            new CommDef(COMM_ENERGY, "能源油气", 22.0, "转化 → 工业点 +14"),
            new CommDef(COMM_METALS, "战略金属", 20.0, "转化 → 军事点 +14"),
            new CommDef(COMM_GRAIN, "战略粮食", 14.0, "转化 → 农业点 +16 · 民怨 -5"),
            new CommDef(COMM_URANIUM, "核燃料铀", 36.0, "转化 → 军事点 +18 · 科学点 +10"),
            new CommDef(COMM_CHIPS, "高端芯片", 32.0, "转化 → 科学点 +22 · 科技 +25")
    );

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class EmbargoRecord {
        public long issuerCivId = 0L;
        public long targetCivId = 0L;
        public String commodity = COMM_ENERGY;
        public int yearsLeft = 6;
    }

    public record CommodityView(String id, String label, double price, double basePrice,
            double changePct, int playerStock, int playerOutput, int globalOutput,
            boolean cartelActive, int cartelYearsLeft, String consumeHint) {}

    public record RegionOption(int id, String name, int defenseBonus) {}

    public record ForeignTreatyCiv(long civId, String name, int relation, boolean allied,
            String personality, int techLevel, List<RegionOption> cededableRegions) {}

    public record EmbargoView(long issuerCivId, String issuerName, long targetCivId,
            String targetName, String commodity, String commodityLabel, int yearsLeft) {}

    public record MarketState(boolean ok, long civId, double treasury,
            List<CommodityView> commodities, List<EmbargoView> embargoes,
            List<ForeignTreatyCiv> otherCivs) {}

    public record ActionResult(boolean ok, String message, MarketState state) {}

    public record TreatyDraft(String sessionId, long targetCivId, int offerGold, int offerFood,
            int offerProd, boolean offerTechShare, int demandGold, Integer demandRegionId,
            boolean includeNonAggression, boolean includeDefensePact) {}

    public record TreatyEvaluation(boolean ok, boolean acceptable, int score, String verdict,
            List<String> breakdown) {}

    public record TreatySignResult(boolean ok, String message, TreatyEvaluation evaluation, MarketState state) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MarketSnapshot(Map<String, Double> prices, Map<Long, Map<String, Integer>> stockpiles,
            Map<String, Integer> cartelUntil, List<EmbargoRecord> embargoes) {}

    private final WorldStateLock stateLock;
    private final World world;
    private final WorldMapper worldMapper;
    private final PlayerService playerService;

    private final Map<String, Double> prices = new LinkedHashMap<>();
    private final Map<Long, Map<String, Integer>> stockpiles = new LinkedHashMap<>();
    private final Map<String, Integer> cartelUntilYear = new LinkedHashMap<>();
    private final List<EmbargoRecord> embargoes = new ArrayList<>();

    private volatile ObjectProvider<MacroEconomyService> macroProvider;
    private volatile MacroEconomyService directMacro;
    private volatile ObjectProvider<GovernanceService> govProvider;
    private volatile GovernanceService directGov;

    @Autowired
    public GlobalMarketService(WorldStateLock stateLock, World world, WorldMapper worldMapper,
            @Autowired(required = false) PlayerService playerService) {
        this.stateLock = stateLock;
        this.world = world;
        this.worldMapper = worldMapper;
        this.playerService = playerService;
        resetPrices();
    }

    @Autowired(required = false)
    public void setMacroProvider(ObjectProvider<MacroEconomyService> provider) {
        this.macroProvider = provider;
    }

    public void setMacroEconomyService(MacroEconomyService svc) {
        this.directMacro = svc;
    }

    @Autowired(required = false)
    public void setGovProvider(ObjectProvider<GovernanceService> provider) {
        this.govProvider = provider;
    }

    public void setGovernanceService(GovernanceService svc) {
        this.directGov = svc;
    }

    private MacroEconomyService resolvedMacro() {
        if (directMacro != null) return directMacro;
        return macroProvider != null ? macroProvider.getIfAvailable() : null;
    }

    private void resetPrices() {
        prices.clear();
        for (CommDef d : COMMODITIES) prices.put(d.id(), d.basePrice());
    }

    // ==================== 演化钩子与存档持久化 ====================

    @Override
    public String stateKey() { return "global_market"; }

    @Override
    public void onTick(int year) {
        stateLock.withWriteLock(() -> {
            List<Civilization> alive = world.aliveCivilizations();
            int wars = 0;
            for (Civilization c : alive) {
                if (c.isWarThisYear() || c.getTension() >= 50) wars++;
                Map<String, Integer> stock = stockpiles.computeIfAbsent(c.getId(), k -> new LinkedHashMap<>());
                for (CommDef d : COMMODITIES) {
                    int out = outputOf(c, d.id());
                    if (out > 0) {
                        int cur = stock.getOrDefault(d.id(), 0);
                        stock.put(d.id(), Math.min(200, cur + out));
                    }
                }
            }
            Planet planet = world.getPlanet();
            double temp = planet != null ? planet.getTemperature() : 15.0;
            for (CommDef d : COMMODITIES) {
                double p = prices.getOrDefault(d.id(), d.basePrice());
                double target = d.basePrice();
                if (wars > 0 && (COMM_ENERGY.equals(d.id()) || COMM_METALS.equals(d.id()) || COMM_URANIUM.equals(d.id()))) {
                    target *= (1.0 + Math.min(0.45, wars * 0.08));
                }
                if (temp >= 18.0 && COMM_GRAIN.equals(d.id())) {
                    target *= 1.25;
                }
                if (cartelUntilYear.getOrDefault(d.id(), 0) > year) {
                    target *= 1.28;
                }
                p = p + (target - p) * 0.25;
                prices.put(d.id(), round2(clamp(p, d.basePrice() * 0.45, d.basePrice() * 2.8)));
            }

            // 结算禁运损耗
            List<EmbargoRecord> expired = new ArrayList<>();
            for (EmbargoRecord e : embargoes) {
                Civilization tgt = world.findCivilization(e.targetCivId);
                if (tgt == null || tgt.getPopulation() <= 0) {
                    expired.add(e);
                    continue;
                }
                switch (e.commodity) {
                    case COMM_ENERGY, COMM_METALS -> tgt.addPoints(Civilization.POINT_PRODUCTION, -Math.min(2, tgt.getPoints(Civilization.POINT_PRODUCTION)));
                    case COMM_GRAIN -> tgt.addPoints(Civilization.POINT_FOOD, -Math.min(2, tgt.getPoints(Civilization.POINT_FOOD)));
                    case COMM_URANIUM -> tgt.addPoints(Civilization.POINT_MILITARY, -Math.min(2, tgt.getPoints(Civilization.POINT_MILITARY)));
                    case COMM_CHIPS -> tgt.addPoints(Civilization.POINT_SCIENCE, -Math.min(2, tgt.getPoints(Civilization.POINT_SCIENCE)));
                    default -> {}
                }
                e.yearsLeft--;
                if (e.yearsLeft <= 0) expired.add(e);
            }
            embargoes.removeAll(expired);
        });
    }

    @Override
    public void onReset() {
        stateLock.withWriteLock(() -> {
            resetPrices();
            stockpiles.clear();
            cartelUntilYear.clear();
            embargoes.clear();
        });
    }

    @Override
    public Object exportState() {
        return stateLock.withReadLock(() -> {
            Map<Long, Map<String, Integer>> sc = new LinkedHashMap<>();
            stockpiles.forEach((cid, m) -> sc.put(cid, new LinkedHashMap<>(m)));
            List<EmbargoRecord> ec = new ArrayList<>();
            for (EmbargoRecord e : embargoes) {
                EmbargoRecord r = new EmbargoRecord();
                r.issuerCivId = e.issuerCivId;
                r.targetCivId = e.targetCivId;
                r.commodity = e.commodity;
                r.yearsLeft = e.yearsLeft;
                ec.add(r);
            }
            return new MarketSnapshot(new LinkedHashMap<>(prices), sc, new LinkedHashMap<>(cartelUntilYear), ec);
        });
    }

    @Override
    public void importState(JsonNode node, ObjectMapper om) {
        MarketSnapshot snap;
        try { snap = om.treeToValue(node, MarketSnapshot.class); }
        catch (Exception e) { throw new IllegalStateException("恢复全球商品市场存档失败", e); }
        if (snap == null) return;
        stateLock.withWriteLock(() -> {
            resetPrices();
            if (snap.prices() != null) snap.prices().forEach((k, v) -> { if (k != null && v != null && prices.containsKey(k)) prices.put(k, v); });
            stockpiles.clear();
            if (snap.stockpiles() != null) snap.stockpiles().forEach((cid, m) -> { if (cid != null && m != null) stockpiles.put(cid, new LinkedHashMap<>(m)); });
            cartelUntilYear.clear();
            if (snap.cartelUntil() != null) cartelUntilYear.putAll(snap.cartelUntil());
            embargoes.clear();
            if (snap.embargoes() != null) {
                for (EmbargoRecord e : snap.embargoes()) {
                    if (e != null && e.yearsLeft > 0) embargoes.add(e);
                }
            }
        });
    }

    // ==================== 市场交易、转化、限产与禁运 ====================

    public MarketState getState(String sessionId) {
        return stateLock.withReadLock(() -> buildStateLocked(resolvePlayerCivId(sessionId)));
    }

    public ActionResult tradeCommodity(String sessionId, String rawComm, String rawSide, int rawQty) {
        CommDef def = findComm(rawComm);
        if (def == null) return new ActionResult(false, "未知大宗商品：" + rawComm, null);
        String side = rawSide == null ? "BUY" : rawSide.trim().toUpperCase();
        int qty = Math.max(1, Math.min(20, rawQty <= 0 ? 1 : rawQty));

        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            double price = prices.getOrDefault(def.id(), def.basePrice());
            double total = round2(price * qty);
            Map<String, Integer> stock = stockpiles.computeIfAbsent(pid, k -> new LinkedHashMap<>());
            MacroEconomyService macro = resolvedMacro();

            if ("BUY".equals(side)) {
                boolean paid;
                String payNote;
                if (macro != null) {
                    paid = macro.adjustTreasury(pid, -total);
                    payNote = "国库 -" + Math.round(total);
                } else {
                    int prodCost = Math.max(1, (int) Math.ceil(total / 15.0));
                    if (civ.getPoints(Civilization.POINT_PRODUCTION) < prodCost) {
                        return new ActionResult(false, "资金不足（需要 " + prodCost + " 工业点折抵）", buildStateLocked(pid));
                    }
                    civ.addPoints(Civilization.POINT_PRODUCTION, -prodCost);
                    paid = true;
                    payNote = "工业 -" + prodCost;
                }
                if (!paid) {
                    return new ActionResult(false, "国库储备不足（需 " + Math.round(total) + "）", buildStateLocked(pid));
                }
                stock.put(def.id(), stock.getOrDefault(def.id(), 0) + qty);
                prices.put(def.id(), round2(clamp(price * (1.0 + 0.015 * qty), def.basePrice() * 0.45, def.basePrice() * 2.8)));
                return new ActionResult(true, "已买入 " + qty + " 单位「" + def.label() + "」（" + payNote + "）", buildStateLocked(pid));
            } else if ("SELL".equals(side)) {
                int have = stock.getOrDefault(def.id(), 0);
                if (have < qty) {
                    return new ActionResult(false, "「" + def.label() + "」库存不足（当前 " + have + "，欲卖 " + qty + "）", buildStateLocked(pid));
                }
                stock.put(def.id(), have - qty);
                if (macro != null) macro.adjustTreasury(pid, total);
                else civ.addPoints(Civilization.POINT_PRODUCTION, Math.max(1, (int) Math.floor(total / 15.0)));
                prices.put(def.id(), round2(clamp(price * (1.0 - 0.015 * qty), def.basePrice() * 0.45, def.basePrice() * 2.8)));
                return new ActionResult(true, "已卖出 " + qty + " 单位「" + def.label() + "」，回笼资金 +" + Math.round(total) + "！", buildStateLocked(pid));
            }
            return new ActionResult(false, "交易方向仅支持 BUY / SELL", buildStateLocked(pid));
        });
    }

    public ActionResult consumeStockpile(String sessionId, String rawComm, int rawUnits) {
        CommDef def = findComm(rawComm);
        if (def == null) return new ActionResult(false, "未知大宗商品：" + rawComm, null);
        int units = Math.max(1, Math.min(5, rawUnits <= 0 ? 1 : rawUnits));
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            Map<String, Integer> stock = stockpiles.computeIfAbsent(pid, k -> new LinkedHashMap<>());
            int have = stock.getOrDefault(def.id(), 0);
            if (have < units) {
                return new ActionResult(false, "「" + def.label() + "」库存不足（需 " + units + "，现有 " + have + "）", buildStateLocked(pid));
            }
            stock.put(def.id(), have - units);
            switch (def.id()) {
                case COMM_ENERGY -> civ.addPoints(Civilization.POINT_PRODUCTION, 14 * units);
                case COMM_METALS -> civ.addPoints(Civilization.POINT_MILITARY, 14 * units);
                case COMM_GRAIN -> { civ.addPoints(Civilization.POINT_FOOD, 16 * units); civ.addUnrest(-5 * units); }
                case COMM_URANIUM -> { civ.addPoints(Civilization.POINT_MILITARY, 18 * units); civ.addPoints(Civilization.POINT_SCIENCE, 10 * units); }
                case COMM_CHIPS -> { civ.addPoints(Civilization.POINT_SCIENCE, 22 * units); civ.gainTech(25 * units); }
                default -> {}
            }
            return new ActionResult(true, "已战略投入 " + units + " 单位「" + def.label() + "」：" + def.consumeHint(), buildStateLocked(pid));
        });
    }

    public ActionResult cartelCut(String sessionId, String rawComm) {
        CommDef def = findComm(rawComm);
        if (def == null) return new ActionResult(false, "未知大宗商品：" + rawComm, null);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization civ = world.findCivilization(pid);
            if (civ == null || civ.getPopulation() <= 0) return new ActionResult(false, "找不到存活文明", null);
            int globalOut = 0;
            for (Civilization c : world.aliveCivilizations()) globalOut += outputOf(c, def.id());
            int myOut = outputOf(civ, def.id());
            int myStock = stockpiles.getOrDefault(pid, Map.of()).getOrDefault(def.id(), 0);
            boolean enoughShare = (globalOut > 0 && myOut * 5 >= globalOut) || myStock >= 5;
            if (!enoughShare) {
                return new ActionResult(false, "需占据该商品全球 20% 产量或持有 ≥5 库存才可发动限产拉价！", buildStateLocked(pid));
            }
            cartelUntilYear.put(def.id(), world.getYear() + 5);
            double next = round2(clamp(prices.getOrDefault(def.id(), def.basePrice()) * 1.25, def.basePrice() * 0.45, def.basePrice() * 2.8));
            prices.put(def.id(), next);
            civ.addPrestige(12);
            for (Civilization other : world.aliveCivilizations()) {
                if (other.getId() != pid) {
                    civ.adjustRelation(other.getId(), -4);
                    other.adjustRelation(pid, -4);
                }
            }
            String msg = "【OPEC式限产】" + civ.getName() + " 联合限产「" + def.label() + "」5年，全球市价跳涨至 " + next + "！";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 62, msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    public ActionResult embargoCommodity(String sessionId, long targetCivId, String rawComm) {
        CommDef def = findComm(rawComm);
        if (def == null) return new ActionResult(false, "未知大宗商品：" + rawComm, null);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(sessionId);
            Civilization actor = world.findCivilization(pid);
            Civilization target = world.findCivilization(targetCivId);
            if (actor == null || target == null || target.getPopulation() <= 0 || targetCivId == pid) {
                return new ActionResult(false, "请选择有效的外国禁运目标", buildStateLocked(pid));
            }
            EmbargoRecord er = new EmbargoRecord();
            er.issuerCivId = pid;
            er.targetCivId = targetCivId;
            er.commodity = def.id();
            er.yearsLeft = 6;
            embargoes.add(er);
            switch (def.id()) {
                case COMM_ENERGY, COMM_METALS -> target.addPoints(Civilization.POINT_PRODUCTION, -Math.min(10, target.getPoints(Civilization.POINT_PRODUCTION)));
                case COMM_GRAIN -> target.addPoints(Civilization.POINT_FOOD, -Math.min(10, target.getPoints(Civilization.POINT_FOOD)));
                case COMM_URANIUM -> target.addPoints(Civilization.POINT_MILITARY, -Math.min(10, target.getPoints(Civilization.POINT_MILITARY)));
                case COMM_CHIPS -> target.addPoints(Civilization.POINT_SCIENCE, -Math.min(10, target.getPoints(Civilization.POINT_SCIENCE)));
                default -> {}
            }
            target.addTension(12);
            actor.adjustRelation(targetCivId, -20);
            target.adjustRelation(pid, -20);
            String msg = "【资源禁运】" + actor.getName() + " 对 " + target.getName() + " 实施「" + def.label() + "」禁运 6 年，关系 -20！";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 64, msg);
            return new ActionResult(true, msg, buildStateLocked(pid));
        });
    }

    // ==================== 自由多条款双边条约起草室 ====================

    public TreatyEvaluation evaluateTreaty(TreatyDraft draft) {
        if (draft == null) return new TreatyEvaluation(false, false, -100, "无效条约草案", List.of());
        return stateLock.withReadLock(() -> evaluateTreatyLocked(draft));
    }

    public TreatySignResult signTreaty(TreatyDraft draft) {
        if (draft == null) return new TreatySignResult(false, "无效条约草案", null, null);
        return stateLock.withWriteLock(() -> {
            long pid = resolvePlayerCivId(draft.sessionId());
            TreatyEvaluation eval = evaluateTreatyLocked(draft);
            if (!eval.ok()) return new TreatySignResult(false, eval.verdict(), eval, buildStateLocked(pid));
            if (!eval.acceptable()) {
                return new TreatySignResult(false, "对方拒绝签署：" + eval.verdict() + "（请增加筹码或删减索要条款）",
                        eval, buildStateLocked(pid));
            }
            Civilization player = world.findCivilization(pid);
            Civilization target = world.findCivilization(draft.targetCivId());
            int oGold = Math.max(0, draft.offerGold());
            int oFood = Math.max(0, draft.offerFood());
            int oProd = Math.max(0, draft.offerProd());
            int dGold = Math.max(0, draft.demandGold());

            MacroEconomyService macro = resolvedMacro();
            if (oGold > 0) {
                if (macro == null || !macro.adjustTreasury(pid, -oGold)) {
                    return new TreatySignResult(false, "我方国库储备不足（需 " + oGold + "）", eval, buildStateLocked(pid));
                }
                macro.adjustTreasury(target.getId(), oGold);
            }
            if (oFood > 0) {
                if (player.getPoints(Civilization.POINT_FOOD) < oFood) {
                    if (oGold > 0 && macro != null) { macro.adjustTreasury(pid, oGold); macro.adjustTreasury(target.getId(), -oGold); }
                    return new TreatySignResult(false, "我方农业点不足（需 " + oFood + "）", eval, buildStateLocked(pid));
                }
                player.addPoints(Civilization.POINT_FOOD, -oFood);
                target.addPoints(Civilization.POINT_FOOD, oFood);
            }
            if (oProd > 0) {
                if (player.getPoints(Civilization.POINT_PRODUCTION) < oProd) {
                    if (oGold > 0 && macro != null) { macro.adjustTreasury(pid, oGold); macro.adjustTreasury(target.getId(), -oGold); }
                    if (oFood > 0) { player.addPoints(Civilization.POINT_FOOD, oFood); target.addPoints(Civilization.POINT_FOOD, -oFood); }
                    return new TreatySignResult(false, "我方工业点不足（需 " + oProd + "）", eval, buildStateLocked(pid));
                }
                player.addPoints(Civilization.POINT_PRODUCTION, -oProd);
                target.addPoints(Civilization.POINT_PRODUCTION, oProd);
            }
            if (dGold > 0 && macro != null) {
                double take = Math.min(dGold, macro.getTreasury(target.getId()));
                if (take > 0) {
                    macro.adjustTreasury(target.getId(), -take);
                    macro.adjustTreasury(pid, take);
                }
            }
            List<String> clauses = new ArrayList<>();
            if (oGold > 0) clauses.add("赔付金" + oGold);
            if (oFood > 0) clauses.add("供粮" + oFood);
            if (oProd > 0) clauses.add("供产" + oProd);
            if (draft.offerTechShare()) {
                int diff = Math.max(20, player.getTechLevel() - target.getTechLevel());
                target.gainTech(Math.min(80, diff / 3 + 15));
                player.addPoints(Civilization.POINT_SCIENCE, 8);
                clauses.add("技术共享");
            }
            if (dGold > 0) clauses.add("索赔金" + dGold);
            if (draft.demandRegionId() != null && draft.demandRegionId() > 0 && target.getTerritory().size() > 1) {
                Region r = world.getRegionMap().get(draft.demandRegionId());
                if (r != null && r.getOwnerCivId() == target.getId()) {
                    target.removeRegion(r.getId());
                    r.setOwnerCivId((int) pid);
                    player.addRegion(r.getId());
                    world.exploreAround(player);
                    clauses.add("和平移交「" + r.getName() + "」");
                }
            }
            if (draft.includeNonAggression()) {
                player.adjustRelation(target.getId(), 12);
                target.adjustRelation(pid, 12);
                clauses.add("互不侵犯");
            }
            if (draft.includeDefensePact()) {
                player.formAlliance(target.getId());
                target.formAlliance(pid);
                player.adjustRelation(target.getId(), 18);
                target.adjustRelation(pid, 18);
                clauses.add("共同防务同盟");
            }
            player.addPrestige(10);
            player.adjustCredibility(4);
            String msg = "【条约签署】" + player.getName() + " 与 " + target.getName() + " 达成一揽子条约：" + String.join("、", clauses) + "！";
            emitEvent(world.getYear(), EventType.PLAYER_COMMAND, 68, msg);
            return new TreatySignResult(true, msg, eval, buildStateLocked(pid));
        });
    }

    private TreatyEvaluation evaluateTreatyLocked(TreatyDraft draft) {
        long pid = resolvePlayerCivId(draft.sessionId());
        Civilization player = world.findCivilization(pid);
        Civilization target = world.findCivilization(draft.targetCivId());
        if (player == null || target == null || target.getPopulation() <= 0 || target.getId() == pid) {
            return new TreatyEvaluation(false, false, -100, "请选择有效的外国缔约对象", List.of());
        }
        boolean hasClause = draft.offerGold() > 0 || draft.offerFood() > 0 || draft.offerProd() > 0
                || draft.offerTechShare() || draft.demandGold() > 0
                || (draft.demandRegionId() != null && draft.demandRegionId() > 0)
                || draft.includeNonAggression() || draft.includeDefensePact();
        if (!hasClause) {
            return new TreatyEvaluation(true, false, 0, "请至少勾选或填写一项条约条款", List.of());
        }
        List<String> notes = new ArrayList<>();
        double score = 0.0;
        String pers = target.getPersonality();

        double goldOffer = Math.max(0, draft.offerGold()) * 0.45
                * (Civilization.PERSONALITY_MERCHANT.equals(pers) ? 1.3 : 1.0);
        if (goldOffer > 0) { score += goldOffer; notes.add("国库筹码 +" + Math.round(goldOffer)); }

        double resOffer = Math.max(0, draft.offerFood()) * 2.2 + Math.max(0, draft.offerProd()) * 2.4;
        if (resOffer > 0) { score += resOffer; notes.add("物资筹码 +" + Math.round(resOffer)); }

        if (draft.offerTechShare()) {
            double techVal = (player.getTechLevel() > target.getTechLevel()
                    ? (player.getTechLevel() - target.getTechLevel()) * 0.25 + 25.0 : 12.0)
                    * (Civilization.PERSONALITY_SCIENTIST.equals(pers) ? 1.5 : 1.0);
            score += techVal;
            notes.add("技术共享 +" + Math.round(techVal));
        }

        double demandGoldVal = Math.max(0, draft.demandGold()) * 0.55;
        if (demandGoldVal > 0) { score -= demandGoldVal; notes.add("索要资金 -" + Math.round(demandGoldVal)); }

        if (draft.demandRegionId() != null && draft.demandRegionId() > 0) {
            if (target.getTerritory().size() <= 1) {
                return new TreatyEvaluation(true, false, -999, "对方仅剩最后一块领土，绝不可能割让", List.of("最后核心领土 -999"));
            }
            Region r = world.getRegionMap().get(draft.demandRegionId());
            if (r == null || r.getOwnerCivId() != target.getId()) {
                return new TreatyEvaluation(true, false, -999, "所选行省不属于对方", List.of());
            }
            double cost = (95.0 + r.getDefenseBonus())
                    * ((Civilization.PERSONALITY_WARMONGER.equals(pers) || Civilization.PERSONALITY_ZEALOT.equals(pers)) ? 1.35 : 1.0);
            score -= cost;
            notes.add("割让「" + r.getName() + "」-" + Math.round(cost));
        }

        int rel = target.relationTo(pid);
        if (draft.includeNonAggression()) {
            double v = rel >= -15 ? 10 : -15;
            score += v;
            notes.add("互不侵犯 " + (v >= 0 ? "+" : "") + Math.round(v));
        }
        if (draft.includeDefensePact()) {
            double v = rel >= 20 ? 20 : -25;
            score += v;
            notes.add("防务同盟 " + (v >= 0 ? "+" : "") + Math.round(v));
        }
        double relMod = rel * 0.45 + (player.getCredibility() - 60) * 0.35;
        score += relMod;
        notes.add("关系与信誉 " + (relMod >= 0 ? "+" : "") + Math.round(relMod));

        int finalScore = (int) Math.round(score);
        boolean ok = finalScore >= 0;
        String verdict = ok ? "对方乐意签署（意向分 " + finalScore + " ≥ 0）"
                : "筹码尚不足（意向分 " + finalScore + "，还差 " + (-finalScore) + "）";
        return new TreatyEvaluation(true, ok, finalScore, verdict, notes);
    }

    // ==================== 内部工具 ====================

    private MarketState buildStateLocked(long pid) {
        int year = world.getYear();
        Map<String, Integer> globalOut = new LinkedHashMap<>();
        for (CommDef d : COMMODITIES) {
            int sum = 0;
            for (Civilization c : world.aliveCivilizations()) sum += outputOf(c, d.id());
            globalOut.put(d.id(), sum);
        }
        Civilization player = world.findCivilization(pid);
        Map<String, Integer> pStock = stockpiles.getOrDefault(pid, Map.of());
        List<CommodityView> cViews = new ArrayList<>();
        for (CommDef d : COMMODITIES) {
            double price = prices.getOrDefault(d.id(), d.basePrice());
            double pct = round2((price - d.basePrice()) / d.basePrice() * 100.0);
            int cd = Math.max(0, cartelUntilYear.getOrDefault(d.id(), 0) - year);
            cViews.add(new CommodityView(d.id(), d.label(), price, d.basePrice(), pct,
                    pStock.getOrDefault(d.id(), 0), player == null ? 0 : outputOf(player, d.id()),
                    globalOut.getOrDefault(d.id(), 0), cd > 0, cd, d.consumeHint()));
        }
        List<EmbargoView> eViews = new ArrayList<>();
        for (EmbargoRecord e : embargoes) {
            Civilization is = world.findCivilization(e.issuerCivId);
            Civilization tg = world.findCivilization(e.targetCivId);
            CommDef cd = findComm(e.commodity);
            eViews.add(new EmbargoView(e.issuerCivId, is != null ? is.getName() : "-",
                    e.targetCivId, tg != null ? tg.getName() : "-",
                    e.commodity, cd != null ? cd.label() : e.commodity, e.yearsLeft));
        }
        List<ForeignTreatyCiv> others = new ArrayList<>();
        for (Civilization c : world.aliveCivilizations()) {
            if (c.getId() == pid) continue;
            List<RegionOption> cedeable = new ArrayList<>();
            if (c.getTerritory().size() > 1) {
                for (int rid : c.getTerritory()) {
                    Region r = world.getRegionMap().get(rid);
                    if (r != null) cedeable.add(new RegionOption(r.getId(), r.getName(), r.getDefenseBonus()));
                }
            }
            others.add(new ForeignTreatyCiv(c.getId(), c.getName(),
                    player == null ? 0 : player.relationTo(c.getId()),
                    player != null && player.isAlliedWith(c.getId()),
                    c.personalityLabel(), c.getTechLevel(), cedeable));
        }
        MacroEconomyService macro = resolvedMacro();
        double treasury = macro != null ? macro.getTreasury(pid) : 0.0;
        return new MarketState(true, pid, round2(treasury), cViews, eViews, others);
    }

    private int outputOf(Civilization c, String commId) {
        int out = 0;
        for (int rid : c.getTerritory()) {
            Region r = world.getRegionMap().get(rid);
            if (r == null) continue;
            String res = r.getStrategicResource();
            switch (commId) {
                case COMM_ENERGY -> { if ("石油".equals(res) || "天然气".equals(res) || "煤炭".equals(res)) out += 2; }
                case COMM_METALS -> { if ("铁矿".equals(res) || "铜矿".equals(res) || "金矿".equals(res)) out += 2; }
                case COMM_GRAIN -> { if ("黑土".equals(res) || "香料".equals(res) || "plains".equalsIgnoreCase(r.getTerrain())) out += 1; }
                case COMM_URANIUM -> { if ("铀矿".equals(res)) out += 2; }
                default -> {}
            }
        }
        if (COMM_CHIPS.equals(commId) && c.getTechLevel() >= 150) {
            out += Math.min(4, c.getTechLevel() / 300 + 1);
        }
        return out;
    }

    private static CommDef findComm(String raw) {
        if (raw == null) return null;
        String k = raw.trim().toUpperCase();
        for (CommDef d : COMMODITIES) {
            if (d.id().equals(k) || d.label().equals(raw.trim())) return d;
        }
        return null;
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
