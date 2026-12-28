package com.planet.evolution.gameplay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.ai.AiNarrator;
import com.planet.evolution.api.ChatController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Player;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.service.SaveService;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;

class GameplayPersistenceAndSynergyTest {

    private final ObjectMapper om = new ObjectMapper();

    private record Env(WorldStateLock lock, World world, WorldMapperImpl mapper, EvolutionEngine engine,
            PlayerService players, Player p1, Player p2, Civilization c1, Civilization c2, Civilization c3,
            DiplomacyIntrigueService intrigue, CreationForgeService forge,
            CourtHeroService courtHero, TradeGeoWarService tradeGeoWar,
            GodCrisisVictoryService godVictory, ChronicleCouncilArenaService councilArena,
            SaveService saveService, List<GameplayTickHook> hooks) {}

    private Env newEnv() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(99L));
        Civilization c1 = new Civilization(1L, "华夏", 0, 10_000L);
        Civilization c2 = new Civilization(2L, "罗马", 0, 8_000L);
        Civilization c3 = new Civilization(3L, "波斯", 0, 7_000L);
        c1.replaceTerritory(List.of(1, 5)); // 东亚、西亚(desert)
        c2.replaceTerritory(List.of(2, 16)); // 东南亚、南非
        c3.replaceTerritory(List.of(3)); // 南亚
        for (Civilization c : List.of(c1, c2, c3)) {
            c.setPoints(Civilization.POINT_FOOD, 100);
            c.setPoints(Civilization.POINT_PRODUCTION, 100);
            c.setPoints(Civilization.POINT_SCIENCE, 100);
            c.setPoints(Civilization.POINT_CULTURE, 100);
            world.restoreCivilization(c);
            world.exploreAround(c);
        }
        PlayerService ps = new PlayerService();
        Player p1 = ps.join("Emperor");
        p1.setControlledCivId(1);
        Player p2 = ps.join("Caesar");
        p2.setControlledCivId(2);

        WorldMapperImpl mapper = new WorldMapperImpl();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 1L, lock);
        engine.setPlayerService(ps);

        DiplomacyIntrigueService intrigue = new DiplomacyIntrigueService(lock, world, mapper, engine, ps, null);
        CreationForgeService forge = new CreationForgeService(lock, world, mapper, engine, ps, null, intrigue);
        CourtHeroService courtHero = new CourtHeroService(lock, world, mapper, engine, ps, null);
        TradeGeoWarService tradeGeoWar = new TradeGeoWarService(lock, world, mapper, ps);
        GodCrisisVictoryService godVictory = new GodCrisisVictoryService(lock, world, mapper, engine, ps, forge);
        ChronicleCouncilArenaService councilArena = new ChronicleCouncilArenaService(
                lock, world, mapper, engine, ps, null, godVictory);
        tradeGeoWar.setCouncilService(councilArena);

        List<GameplayTickHook> hooks = List.of(intrigue, forge, courtHero, tradeGeoWar, godVictory, councilArena);
        engine.setTickHooks(hooks);
        SaveService saveService = new SaveService(world, engine, mapper, om, lock);
        saveService.setGameplayHooks(hooks);
        return new Env(lock, world, mapper, engine, ps, p1, p2, c1, c2, c3,
                intrigue, forge, courtHero, tradeGeoWar, godVictory, councilArena, saveService, hooks);
    }

    @Test
    void fullSixServiceRoundTripPersistenceAndCanalReplay() throws Exception {
        Env src = newEnv();
        String sid = src.p1().getSessionId();
        // 1. intrigue
        assertTrue(src.intrigue().formSecretPact(sid, 3L, 2L).ok());
        assertTrue(src.intrigue().runEspionage(sid, 2L, "GATHER_INTEL", null, null).ok());
        // 2. creations
        assertTrue(src.forge().forgeWonder(sid, 1, "泰山祭坛", "宏伟祭坛防御城池").ok());
        src.c1().setTechLevel(3000);
        assertTrue(src.forge().forgeUnit(sid, "玄甲铁骑", "冲锋陷阵的精锐骑兵").ok());
        // 3. court & heroes
        assertTrue(src.courtHero().setRegime(sid, "REPUBLIC").ok());
        assertTrue(src.courtHero().recruitHero(sid, "GENERAL").ok());
        // 4. trade, geo (CANAL + GREENING), campaign
        assertTrue(src.tradeGeoWar().createRoute(sid, 1, 2).ok());
        assertTrue(src.tradeGeoWar().buildProject(sid, "CANAL", 1, 16).ok());
        assertTrue(src.tradeGeoWar().buildProject(sid, "GREENING", 5, null).ok());
        assertTrue(src.tradeGeoWar().launchCampaign(sid, 1, 16).ok());
        // 5. god / crisis / victory
        assertTrue(src.godVictory().toggleGodMode(sid, true).enabled());
        assertTrue(src.godVictory().castMiracle(sid, "DREAM_TECH", 1, 1L).ok());
        src.godVictory().addDiplomacyPoints(1L, 40);
        // 6. chronicle / council / arena
        src.councilArena().onTick(0);
        src.councilArena().onTick(5);
        assertTrue(src.councilArena().generateNewspaper().ok());
        ChronicleCouncilArenaService.CouncilResult prop = src.councilArena().proposeResolution(sid, "FREE_TRADE", null);
        assertTrue(src.councilArena().lobbyVote(sid, prop.resolution().id(), 2L).ok());
        assertTrue(src.councilArena().lobbyVote(sid, prop.resolution().id(), 3L).ok());
        assertTrue(src.councilArena().voteResolution(sid, prop.resolution().id(), true).ok());
        assertTrue(src.councilArena().bindCivModel(1L, "deepseek", "deepseek-chat").ok());

        String json = src.saveService().exportSnapshotJson();

        // 恢复到全新环境（初始无运河、西亚为沙漠）
        Env dst = newEnv();
        assertFalse(dst.world().getRegionMap().get(1).getNeighbors().contains(16));
        assertEquals("desert", dst.world().getRegionMap().get(5).getTerrain());
        dst.saveService().importSnapshotJson(json);

        String dsid = dst.p1().getSessionId();
        assertEquals(1, dst.intrigue().getState(dsid, 2L).secretPacts().size());
        assertEquals(1, dst.forge().getCreations(dsid).wonders().size());
        assertEquals(1, dst.forge().getCreations(dsid).units().size());
        assertEquals("REPUBLIC", dst.courtHero().getCourt(dsid).regime());
        assertEquals(1, dst.courtHero().getHeroes(dsid).heroes().size());
        assertEquals(1, dst.tradeGeoWar().getRoutes(dsid).routes().size());
        assertEquals(1, dst.tradeGeoWar().getCampaigns(dsid).campaigns().size());
        assertTrue(dst.world().getRegionMap().get(1).getNeighbors().contains(16), "CANAL edge must replay on restore");
        assertEquals("plains", dst.world().getRegionMap().get(5).getTerrain(), "GREENING terrain must replay on restore");
        assertTrue(dst.godVictory().getGodState(dsid).enabled());
        assertEquals(1, dst.godVictory().getGodState(dsid).miracleCount());
        assertEquals(65, dst.godVictory().getDiplomacyPoints(1L)); // 40 + 25 from FREE_TRADE pass
        assertEquals(2, dst.councilArena().getTimeline().frames().size());
        assertEquals(1, dst.councilArena().getNewspaper().issues().size());
        assertTrue(dst.councilArena().hasActivePolicy("FREE_TRADE"));
        assertEquals("deepseek", dst.councilArena().getArena().leaderboard().get(0).provider());
    }

    @Test
    void legacySaveWithoutGameplayStatesRestoresSafely() throws Exception {
        Env env = newEnv();
        env.godVictory().toggleGodMode(env.p1().getSessionId(), true);
        String legacyJson = "{\"year\":12,\"planetName\":\"旧世界\",\"temperature\":15.0,\"habitability\":1.0,"
                + "\"food\":100.0,\"resources\":100.0,\"currentEraIndex\":0,\"civilizations\":[],"
                + "\"events\":[],\"exploredRegionIds\":[1],\"researchMode\":\"balanced\",\"seeds\":[],"
                + "\"gameOver\":false,\"gameOverReason\":\"\"}";
        env.saveService().importSnapshotJson(legacyJson);
        assertEquals(12, env.world().getYear());
        assertFalse(env.godVictory().getGodState(env.p1().getSessionId()).enabled(), "onReset must clear old hook state");
    }

    @Test
    void nukeTriggersNuclearWinterAndNonProliferationSanction() throws Exception {
        Env env = newEnv();
        String sid = env.p1().getSessionId();
        // 让总科技超过核子时代门槛 (7000)，且通过核不扩散条约
        env.c1().setTechLevel(7500);
        ChronicleCouncilArenaService.CouncilResult prop = env.councilArena().proposeResolution(
                sid, "NUCLEAR_NON_PROLIFERATION", null);
        env.councilArena().lobbyVote(sid, prop.resolution().id(), 2L);
        env.councilArena().lobbyVote(sid, prop.resolution().id(), 3L);
        assertTrue(env.councilArena().voteResolution(sid, prop.resolution().id(), true).ok());
        assertTrue(env.councilArena().hasActivePolicy("NUCLEAR_NON_PROLIFERATION"));

        AiNarrator stubAi = new AiNarrator() {
            @Override
            public String narrate(String systemPrompt, String userPrompt, ModelTier tier, boolean jsonMode) {
                return "{\"action\":\"nuke\",\"scope\":\"ONE\",\"target\":\"罗马\"}";
            }
        };
        ChatController chat = new ChatController(env.world(), env.engine(), stubAi, env.mapper(), om, env.players());
        chat.setTradeGeoWar(env.tradeGeoWar());
        chat.setCouncilService(env.councilArena());
        chat.setCourtHeroService(env.courtHero());

        int chaosBefore = env.engine().getChaosLevel();
        int relBefore = env.c3().getRelations().getOrDefault("1", 0);
        ChatController.CommandResult resp = chat.command(new ChatController.CommandRequest("核平罗马", sid));
        assertTrue(resp.result() != null && (resp.result().contains("核冬") || resp.result().contains("核弹")),
                "Unexpected reply: " + resp);
        assertEquals(30, env.tradeGeoWar().getGeoState().nuclearWinterYears());
        // EvolutionEngine.CHAOS_SINGLE_ACTION_CAP=30 限制单次行动混乱度上限为 +30
        assertEquals(chaosBefore + 30, env.engine().getChaosLevel(), "Expected single-action chaos cap (+30) from nuke + treaty violation");
        assertTrue(resp.result().contains("违反《核不扩散条约》"));
        assertTrue(env.c3().getRelations().getOrDefault("1", 0) <= relBefore - 35);
    }

    @Test
    void freeTradeBoostsRouteYieldAndClimateAccordHalvesWarming() {
        Env base = newEnv();
        Env policy = newEnv();
        for (Env e : List.of(base, policy)) {
            e.c1().setTechLevel(5000);
            e.c2().setTechLevel(5000);
            e.c3().setTechLevel(5000);
            e.tradeGeoWar().createRoute(e.p1().getSessionId(), 1, 2);
        }
        String sid = policy.p1().getSessionId();
        // 在 policy 环境通过 FREE_TRADE 和 CLIMATE_ACCORD
        for (String code : List.of("FREE_TRADE", "CLIMATE_ACCORD")) {
            ChronicleCouncilArenaService.CouncilResult prop = policy.councilArena().proposeResolution(sid, code, null);
            policy.councilArena().lobbyVote(sid, prop.resolution().id(), 2L);
            policy.councilArena().lobbyVote(sid, prop.resolution().id(), 3L);
            assertTrue(policy.councilArena().voteResolution(sid, prop.resolution().id(), true).ok());
        }
        int baseStart = base.c1().getPoints(Civilization.POINT_PRODUCTION);
        int policyStart = policy.c1().getPoints(Civilization.POINT_PRODUCTION);
        for (int y = 1; y <= 20; y++) {
            base.tradeGeoWar().onTick(y);
            policy.tradeGeoWar().onTick(y);
        }
        int baseGain = base.c1().getPoints(Civilization.POINT_PRODUCTION) - baseStart;
        int policyGain = policy.c1().getPoints(Civilization.POINT_PRODUCTION) - policyStart;
        assertTrue(policyGain > baseGain, "FREE_TRADE must increase trade route production gain");
        assertTrue(policy.tradeGeoWar().getGeoState().globalWarmingIndex()
                < base.tradeGeoWar().getGeoState().globalWarmingIndex(),
                "CLIMATE_ACCORD must halve global warming accumulation");
    }

    @Test
    void generalAndGovernorHeroBonusesApply() {
        Env env = newEnv();
        String sid = env.p1().getSessionId();
        assertEquals(1.0, env.courtHero().generalAttackMultiplier(1L));
        assertEquals(0, env.courtHero().governorDefenseBonus(1));

        CourtHeroService.RecruitResult gen = env.courtHero().recruitHero(sid, "GENERAL");
        assertTrue(gen.ok());
        assertEquals(1.15, env.courtHero().generalAttackMultiplier(1L));
        assertTrue(env.courtHero().assignHero(sid, gen.hero().id(), 1, null).ok());
        assertEquals(1.20, env.courtHero().generalAttackMultiplier(1L));

        CourtHeroService.RecruitResult gov = env.courtHero().recruitHero(sid, "GOVERNOR");
        assertTrue(gov.ok());
        assertTrue(env.courtHero().assignHero(sid, gov.hero().id(), 1, null).ok());
        assertEquals(15, env.courtHero().governorDefenseBonus(1));
    }
}
