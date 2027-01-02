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
import com.planet.evolution.api.WorldController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;

class SecurityCouncilTest {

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
    void p5VetoLobbyChartersSanctionsPeacekeepingSnapshotAndChatFastPaths() {
        Planet planet = new Planet("泰拉", 15.0, 1.0);
        planet.setCarbonLevel(360.0);
        World world = new World(planet, new Random(131L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 131L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        MacroEconomyService macro = new MacroEconomyService(lock, world, mapper, null);
        TradeGeoWarService war = new TradeGeoWarService(lock, world, mapper, null);
        setField(war, "engine", engine);

        SecurityCouncilService council = new SecurityCouncilService(lock, world, mapper, null);
        council.setMacroEconomyService(macro);
        council.setTradeGeoWarService(war);

        WorldController wc = new WorldController(null, null, world, engine, null, mapper, null, null, lock);
        wc.setMacroEconomyService(macro);
        wc.setSecurityCouncilService(council);

        ChatController cc = new ChatController(world, engine, null, mapper, om, null, lock);
        cc.setSecurityCouncilService(council);

        Civilization player = world.spawnCivilization("星盟理事国", 80000L);
        player.setCredibility(65);
        player.setPrestige(60);
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned()) {
                r.setOwnerCivId((int) player.getId());
                player.addRegion(r.getId());
                break;
            }
        }
        Civilization ally = world.spawnCivilization("绿洲联邦", 30000L);
        Civilization rogue = world.spawnCivilization("荒原霸权", 20000L);
        rogue.setUnrest(35);
        macro.adjustTreasury(player.getId(), 200.0);
        macro.adjustTreasury(rogue.getId(), 100.0);

        // 1. P5 与否决权
        var init = council.getState(null);
        assertTrue(init.ok());
        assertTrue(init.playerHasVeto());
        assertEquals(3, init.permanentMembers().size());

        // 2. 外交拉票必投赞成
        int relBefore = ally.relationTo(player.getId());
        var lobby = council.lobbyVote(null, ally.getId());
        assertTrue(lobby.ok(), lobby.message());
        assertTrue(ally.relationTo(player.getId()) > relBefore);

        // 3. 全球气候减排公约
        double carbonBefore = planet.getCarbonLevel();
        var carbonRes = council.proposeResolution(null, SecurityCouncilService.RES_CARBON, null, null);
        assertTrue(carbonRes.ok(), carbonRes.message());
        assertTrue(planet.getCarbonLevel() < carbonBefore);
        assertTrue(council.estimateAnnualBonus(player.getId()).sciPerYear() >= 0.8);
        assertFalse(council.proposeResolution(null, SecurityCouncilService.RES_FREE_TRADE, null, null).ok());

        // onTick 持续减碳
        double cTickBefore = planet.getCarbonLevel();
        council.onTick(world.getYear() + 1);
        assertTrue(planet.getCarbonLevel() < cTickBefore);

        // 4. 制裁决议（对荒原霸权拉票后无否决）+ 解除制裁
        world.setYear(world.getYear() + 5);
        council.lobbyVote(null, rogue.getId());
        var sancRes = council.proposeResolution(null, SecurityCouncilService.RES_SANCTIONS, rogue.getId(), null);
        assertTrue(sancRes.ok(), sancRes.message());
        assertTrue(council.estimateAnnualBonus(rogue.getId()).prodPerYear() < 0);
        double rogueTBefore = macro.getTreasury(rogue.getId());
        council.onTick(world.getYear() + 1);
        assertTrue(macro.getTreasury(rogue.getId()) < rogueTBefore);

        var liftRes = council.liftSanction(null, rogue.getId());
        assertTrue(liftRes.ok(), liftRes.message());
        assertTrue(liftRes.state().activeSanctions().isEmpty());

        // 5. 维和停火授权降民怨
        world.setYear(world.getYear() + 5);
        int rogueUnrestBefore = rogue.getUnrest();
        var pkRes = council.proposeResolution(null, SecurityCouncilService.RES_PEACEKEEP, rogue.getId(), null);
        assertTrue(pkRes.ok(), pkRes.message());
        assertTrue(rogue.getUnrest() < rogueUnrestBefore);

        // 6. 对话快通与经济接口
        world.setYear(world.getYear() + 5);
        String cmdOut = cc.command(new ChatController.CommandRequest("安理会提案自由贸易", null)).result();
        assertNotNull(cmdOut);
        assertTrue(wc.getEconomy(null).ok());

        // 7. 存档往返
        JsonNode snap = om.valueToTree(council.exportState());
        council.onReset();
        assertTrue(council.getState(null).history().isEmpty());
        council.importState(snap, om);
        assertEquals(4, council.getState(null).history().size());
        assertTrue(council.getState(null).activeCharters().size() >= 1);
    }
}
