package com.planet.evolution.gameplay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Player;
import com.planet.evolution.model.World;
import com.planet.evolution.service.PlayerService;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;

class GameplayWave2Test {

    private record Env(WorldStateLock lock, World world, WorldMapperImpl mapper, EvolutionEngine engine,
            PlayerService players, Player p1, Player p2, Civilization c1, Civilization c2,
            CourtHeroService courtHero, TradeGeoWarService tradeGeoWar) {}

    private Env newEnv() {
        WorldStateLock lock = new WorldStateLock();
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(7L));
        Civilization c1 = new Civilization(1L, "华夏", 0, 10_000L);
        Civilization c2 = new Civilization(2L, "罗马", 0, 9_000L);
        c1.replaceTerritory(List.of(1, 5)); // 东亚(forest/铁矿)、西亚(desert/石油)
        c2.replaceTerritory(List.of(2, 16)); // 东南亚(jungle/橡胶)、南非(plains/金矿)
        for (Civilization c : List.of(c1, c2)) {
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
        CourtHeroService courtHero = new CourtHeroService(lock, world, mapper, engine, ps, null);
        TradeGeoWarService tradeGeoWar = new TradeGeoWarService(lock, world, mapper, ps);
        engine.setTickHooks(List.of(courtHero, tradeGeoWar));
        return new Env(lock, world, mapper, engine, ps, p1, p2, c1, c2, courtHero, tradeGeoWar);
    }

    @Test
    void regimeSwitchAdoptProposalAndLowLoyaltyTriggersCoup() {
        Env env = newEnv();
        CourtHeroService.RegimeResult rr = env.courtHero().setRegime(env.p1().getSessionId(), "REPUBLIC");
        assertTrue(rr.ok());
        assertEquals("REPUBLIC", rr.regime());

        CourtHeroService.CourtState state = env.courtHero().getCourt(env.p1().getSessionId());
        assertEquals(4, state.ministers().size());
        assertFalse(state.proposals().isEmpty());

        CourtHeroService.CabinetProposal genProp = state.proposals().stream()
                .filter(p -> "GENERAL".equals(p.ministerRole())).findFirst().orElseThrow();
        // 压低文官忠诚以验证政变/出走触发
        env.courtHero().adjustMinisterLoyaltyForTest(1L, "CHANCELLOR", 18);
        int unrestBefore = env.c1().getUnrest();
        CourtHeroService.AdoptResult adopt = env.courtHero().adoptProposal(env.p1().getSessionId(), genProp.id());
        assertTrue(adopt.ok());
        assertTrue(adopt.coupTriggered(), "Chancellor dropping below 15 loyalty must trigger coup/defection");
        assertTrue(env.c1().getUnrest() > unrestBefore);
        assertFalse(env.courtHero().getCourt(env.p1().getSessionId()).coupLog().isEmpty());
    }

    @Test
    void heroRecruitAssignYieldsAndEventuallyPassesAway() {
        Env env = newEnv();
        CourtHeroService.RecruitResult rec = env.courtHero().recruitHero(env.p1().getSessionId(), "SCIENTIST");
        assertTrue(rec.ok());
        assertNotNull(rec.hero());
        assertTrue(rec.hero().alive());

        CourtHeroService.AssignResult asg = env.courtHero().assignHero(
                env.p1().getSessionId(), rec.hero().id(), 1, null);
        assertTrue(asg.ok());
        assertEquals(1, asg.hero().assignedRegionId());

        int sciBefore = env.c1().getPoints(Civilization.POINT_SCIENCE);
        for (int y = 1; y <= 5; y++) env.courtHero().onTick(y);
        assertTrue(env.c1().getPoints(Civilization.POINT_SCIENCE) > sciBefore);

        int deathYear = rec.hero().birthYear() + rec.hero().lifespan() + 1;
        env.courtHero().onTick(deathYear);
        CourtHeroService.Hero after = env.courtHero().getHeroes(env.p1().getSessionId()).heroes().stream()
                .filter(h -> h.id().equals(rec.hero().id())).findFirst().orElseThrow();
        assertFalse(after.alive());
        assertTrue(after.biography().contains("善终"));
    }

    @Test
    void tradeRouteGeneratesYieldCanBeRaidedAndDeleted() {
        Env env = newEnv();
        TradeGeoWarService.RouteActionResult created = env.tradeGeoWar().createRoute(env.p1().getSessionId(), 1, 2);
        assertTrue(created.ok());
        assertTrue(created.route().valuePerYear() > 3);

        int prodBefore = env.c1().getPoints(Civilization.POINT_PRODUCTION);
        for (int y = 1; y <= 5; y++) env.tradeGeoWar().onTick(y);
        assertTrue(env.c1().getPoints(Civilization.POINT_PRODUCTION) > prodBefore);

        TradeGeoWarService.RouteActionResult raided = env.tradeGeoWar().raidRoute(
                env.p2().getSessionId(), created.route().id());
        assertTrue(raided.ok());
        assertTrue(raided.route().lastRaidedYear() >= 0);

        TradeGeoWarService.RouteActionResult deleted = env.tradeGeoWar().deleteRoute(
                env.p1().getSessionId(), created.route().id());
        assertTrue(deleted.ok());
        assertTrue(env.tradeGeoWar().getRoutes(env.p1().getSessionId()).routes().isEmpty());
    }

    @Test
    void geoProjectsBuildCanalGreenDesertBridgeAndNuclearWinter() {
        Env env = newEnv();
        // 东亚(1) 与 南非(16) 默认不相邻 -> 修运河贯通
        assertFalse(env.world().getRegionMap().get(1).getNeighbors().contains(16));
        TradeGeoWarService.ProjectResult canal = env.tradeGeoWar().buildProject(
                env.p1().getSessionId(), "CANAL", 1, 16);
        assertTrue(canal.ok());
        assertTrue(env.world().getRegionMap().get(1).getNeighbors().contains(16));
        assertTrue(env.world().getRegionMap().get(16).getNeighbors().contains(1));

        // 西亚(5) 为沙漠 -> 绿化变为平原
        assertEquals("desert", env.world().getRegionMap().get(5).getTerrain());
        TradeGeoWarService.ProjectResult green = env.tradeGeoWar().buildProject(
                env.p1().getSessionId(), "GREENING", 5, null);
        assertTrue(green.ok());
        assertEquals("plains", env.world().getRegionMap().get(5).getTerrain());

        // 跨海大桥
        TradeGeoWarService.ProjectResult bridge = env.tradeGeoWar().buildProject(
                env.p1().getSessionId(), "BRIDGE", 1, null);
        assertTrue(bridge.ok());
        assertTrue(env.tradeGeoWar().getGeoState().bridgedRegions().contains(1));

        // 核冬天
        int foodBefore = env.c1().getPoints(Civilization.POINT_FOOD);
        env.tradeGeoWar().triggerNuclearWinter(3);
        assertEquals(3, env.tradeGeoWar().getGeoState().nuclearWinterYears());
        env.tradeGeoWar().onTick(1);
        assertEquals(2, env.tradeGeoWar().getGeoState().nuclearWinterYears());
        assertTrue(env.c1().getPoints(Civilization.POINT_FOOD) < foodBefore);
    }

    @Test
    void siegeCampaignAdvancesReinforcesCapturesAndSupportsTruce() {
        Env env = newEnv();
        // 先修运河打通 1 -> 16，再直接发起跨洲围城战役
        assertTrue(env.tradeGeoWar().buildProject(env.p1().getSessionId(), "CANAL", 1, 16).ok());
        TradeGeoWarService.CampaignActionResult launched = env.tradeGeoWar().launchCampaign(
                env.p1().getSessionId(), 1, 16);
        assertTrue(launched.ok());
        String cid = launched.campaign().id();

        env.tradeGeoWar().onTick(1);
        TradeGeoWarService.CampaignActionResult reinf = env.tradeGeoWar().campaignAction(
                env.p1().getSessionId(), cid, "REINFORCE");
        assertTrue(reinf.ok());
        assertTrue(reinf.campaign().siegeProgress() > 25);

        for (int y = 2; y <= 10; y++) env.tradeGeoWar().onTick(y);
        TradeGeoWarService.Campaign won = env.tradeGeoWar().getCampaigns(env.p1().getSessionId()).campaigns().stream()
                .filter(c -> c.id().equals(cid)).findFirst().orElseThrow();
        assertEquals("WON", won.status());
        assertEquals(1, env.world().getRegionMap().get(16).getOwnerCivId());

        // 另开一线验证停战
        TradeGeoWarService.CampaignActionResult c2 = env.tradeGeoWar().launchCampaign(
                env.p1().getSessionId(), 1, 2);
        assertTrue(c2.ok());
        TradeGeoWarService.CampaignActionResult truce = env.tradeGeoWar().campaignAction(
                env.p1().getSessionId(), c2.campaign().id(), "TRUCE");
        assertTrue(truce.ok());
        assertEquals("TRUCE", truce.campaign().status());
    }
}
