package com.planet.evolution.gameplay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.api.ChatController;
import com.planet.evolution.api.WorldController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;

class StateOfUnionTest {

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
    void briefingAggregationAlertsAddressExpirySnapshotAndChatFastPaths() {
        Planet planet = new Planet("泰拉", 15.5, 1.0);
        planet.setCarbonLevel(340.0);
        World world = new World(planet, new Random(123L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 123L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        MacroEconomyService macro = new MacroEconomyService(lock, world, mapper, null);
        MilitaryDoctrineService mil = new MilitaryDoctrineService(lock, world, mapper, null);
        mil.setMacroEconomyService(macro);
        PublicOpinionMediaService media = new PublicOpinionMediaService(lock, world, mapper, null);
        media.setMacroEconomyService(macro);
        StrategicProgramService prog = new StrategicProgramService(lock, world, mapper, null);
        prog.setMacroEconomyService(macro);
        RegionalGovernanceService reg = new RegionalGovernanceService(lock, world, mapper, null);
        reg.setMacroEconomyService(macro);
        TradeGeoWarService war = new TradeGeoWarService(lock, world, mapper, null);
        setField(war, "engine", engine);
        DiplomaticSummitService summit = new DiplomaticSummitService(lock, world, mapper, null);
        summit.setTradeGeoWarService(war);
        GlobalMarketService market = new GlobalMarketService(lock, world, mapper, null);
        GovernanceService gov = new GovernanceService(lock, world, mapper, null, null);
        BlocAndIntelService bloc = new BlocAndIntelService(lock, world, mapper, null);

        StateOfUnionService sotu = new StateOfUnionService(lock, world, mapper, null);
        sotu.setMacroEconomyService(macro);
        sotu.setMilitaryDoctrineService(mil);
        sotu.setPublicOpinionMediaService(media);
        sotu.setStrategicProgramService(prog);
        sotu.setRegionalGovernanceService(reg);
        sotu.setDiplomaticSummitService(summit);
        sotu.setGlobalMarketService(market);
        sotu.setGovernanceService(gov);
        sotu.setBlocAndIntelService(bloc);

        WorldController wc = new WorldController(null, null, world, engine, null, mapper, null, null, lock);
        wc.setMacroEconomyService(macro);
        wc.setStateOfUnionService(sotu);

        ChatController cc = new ChatController(world, engine, null, mapper, om, null, lock);
        cc.setStateOfUnionService(sotu);

        Civilization player = world.spawnCivilization("星耀共和国", 60000L);
        player.setUnrest(62);
        player.setPrestige(40);
        player.setCredibility(55);
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned()) {
                r.setOwnerCivId((int) player.getId());
                player.addRegion(r.getId());
                break;
            }
        }
        Civilization other = world.spawnCivilization("北方联盟", 28000L);
        macro.adjustTreasury(player.getId(), -macro.getTreasury(player.getId()) + 20.0);

        // 1. 聚合简报 & 红灯风险检测
        var b = sotu.getBriefing(null);
        assertTrue(b.ok());
        assertEquals(6, b.cabinetCards().size());
        assertTrue(b.alerts().stream().anyMatch(a -> "factions".equals(a.targetTab())));
        assertTrue(b.alerts().stream().anyMatch(a -> "macro".equals(a.targetTab())));
        assertNotNull(b.scores().grade());

        // 2. 绿色和谐国情咨文（减碳 + 民怨-5 + 威望+10 + 冷却）
        double carbonBefore = planet.getCarbonLevel();
        int unrestBefore = player.getUnrest();
        var addr = sotu.deliverAddress(null, StateOfUnionService.FOCUS_GREEN, "碧水蓝天行动");
        assertTrue(addr.ok(), addr.message());
        assertTrue(planet.getCarbonLevel() < carbonBefore);
        assertEquals(unrestBefore - 5, player.getUnrest());
        assertEquals(5, addr.state().activeFocus().yearsLeft);
        assertTrue(sotu.estimateAnnualBonus(player.getId()).sciPerYear() >= 1.0);
        assertFalse(sotu.deliverAddress(null, StateOfUnionService.FOCUS_TECH, "测试").ok());

        // 3. 大国外交咨文提升关系
        world.setYear(world.getYear() + 6);
        int relBefore = other.relationTo(player.getId());
        var dipAddr = sotu.deliverAddress(null, StateOfUnionService.FOCUS_DIPLOMACY, "和平共赢");
        assertTrue(dipAddr.ok());
        assertTrue(other.relationTo(player.getId()) > relBefore);

        // 4. 存档往返
        JsonNode snap = om.valueToTree(sotu.exportState());
        sotu.onReset();
        assertTrue(sotu.getBriefing(null).history().isEmpty());
        sotu.importState(snap, om);
        assertEquals(2, sotu.getBriefing(null).history().size());
        assertNotNull(sotu.getBriefing(null).activeFocus());

        // 5. 5 年过期
        for (int i = 0; i < 5; i++) sotu.onTick(world.getYear() + i + 1);
        assertNull(sotu.getBriefing(null).activeFocus());

        // 6. 对话快通与经济接口
        String briefText = cc.command(new ChatController.CommandRequest("查看国情简报", null)).result();
        assertNotNull(briefText);
        assertTrue(briefText.contains("星耀共和国"));
        world.setYear(world.getYear() + 6);
        String addrText = cc.command(new ChatController.CommandRequest("发表国情咨文 科教兴国", null)).result();
        assertNotNull(addrText);
        assertEquals(StateOfUnionService.FOCUS_TECH, sotu.getBriefing(null).activeFocus().code);
        assertTrue(wc.getEconomy(null).ok());
    }
}
