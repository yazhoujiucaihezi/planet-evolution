package com.planet.evolution.gameplay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.api.ChatController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;

class GlobalMarketAndTreatyTest {

    private final ObjectMapper om = new ObjectMapper();

    private static void setField(Object target, String name, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void marketTradeConsumeCartelEmbargoTreatyAndChatFastPaths() {
        World world = new World(new Planet("泰拉", 15.0, 1.0), new Random(88L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 88L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        MacroEconomyService macro = new MacroEconomyService(lock, world, mapper, null);
        GlobalMarketService market = new GlobalMarketService(lock, world, mapper, null);
        market.setMacroEconomyService(macro);

        ChatController cc = new ChatController(world, engine, null, mapper, om, null, lock);
        cc.setMacroEconomyService(macro);
        cc.setGlobalMarketService(market);

        Civilization player = world.spawnCivilization("星辰联邦", 25000L);
        player.setTechLevel(300);
        for (String pt : Civilization.POINT_TYPES) player.setPoints(pt, 60);
        macro.adjustTreasury(player.getId(), 300.0);

        Civilization target = world.spawnCivilization("东盟", 12000L);
        target.setTechLevel(80);
        Region r2 = null;
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned()) {
                r.setOwnerCivId((int) target.getId());
                target.addRegion(r.getId());
                r2 = r;
                break;
            }
        }
        assertNotNull(r2);

        // 买入 5 单位能源 -> 价格上涨 -> 转化国力 -> 限产拉价 -> 卖出
        double pBefore = market.getState(null).commodities().get(0).price();
        var buy = market.tradeCommodity(null, GlobalMarketService.COMM_ENERGY, "BUY", 5);
        assertTrue(buy.ok(), buy.message());
        assertTrue(market.getState(null).commodities().get(0).price() > pBefore);

        var cartel = market.cartelCut(null, GlobalMarketService.COMM_ENERGY);
        assertTrue(cartel.ok(), cartel.message());
        assertTrue(cartel.state().commodities().get(0).cartelActive());

        var consume = market.consumeStockpile(null, GlobalMarketService.COMM_ENERGY, 1);
        assertTrue(consume.ok());

        var sell = market.tradeCommodity(null, GlobalMarketService.COMM_ENERGY, "SELL", 2);
        assertTrue(sell.ok());

        // 禁运
        var emb = market.embargoCommodity(null, target.getId(), GlobalMarketService.COMM_CHIPS);
        assertTrue(emb.ok());
        assertEquals(1, emb.state().embargoes().size());

        // 存档往返
        JsonNode snap = om.valueToTree(market.exportState());
        market.onReset();
        market.importState(snap, om);
        assertEquals(1, market.getState(null).embargoes().size());

        // 自由多条款双边条约：苛刻拒签 -> 丰厚筹码成交并原子化移交领土+结盟
        var stingy = new GlobalMarketService.TreatyDraft(null, target.getId(), 0, 0, 0, false, 0, r2.getId(), false, false);
        assertFalse(market.evaluateTreaty(stingy).acceptable());

        target.adjustRelation(player.getId(), 40);
        player.adjustRelation(target.getId(), 40);
        var generous = new GlobalMarketService.TreatyDraft(null, target.getId(), 200, 30, 30, true, 0, r2.getId(), true, true);
        var eval = market.evaluateTreaty(generous);
        assertTrue(eval.acceptable(), eval.verdict());
        var signed = market.signTreaty(generous);
        assertTrue(signed.ok(), signed.message());
        assertEquals(player.getId(), r2.getOwnerCivId());
        assertTrue(player.isAlliedWith(target.getId()));

        // ChatController 快通指令
        assertNotNull(cc.command(new ChatController.CommandRequest("加息至8%", null)).result());
        assertEquals(8.0, macro.getState(null).interestRate(), 0.01);
        assertNotNull(cc.command(new ChatController.CommandRequest("量化宽松", null)).result());
        assertEquals(MacroEconomyService.POLICY_QE, macro.getState(null).monetaryPolicy());
        var tr = cc.command(new ChatController.CommandRequest("买入2石油", null));
        assertNotNull(tr.result(), tr.error());
    }
}
