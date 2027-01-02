package com.planet.evolution.gameplay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.api.ChatController;
import com.planet.evolution.api.WorldController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.dto.RegionView;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.impl.ClockServiceImpl;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;

class BlocIntelAndSandboxTest {

    private final ObjectMapper om = new ObjectMapper();

    private record Fixture(World world, EvolutionEngine engine, WorldMapperImpl mapper,
            WorldStateLock lock, GovernanceService gov, BlocAndIntelService bi,
            InteractiveEventService iev, WorldController wc, ChatController cc) {}

    private Fixture createFixture() {
        World world = new World(new Planet("泰拉", 15.0, 1.0), new Random(99L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 99L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        GovernanceService gov = new GovernanceService(lock, world, mapper, null, null);
        InteractiveEventService iev = new InteractiveEventService(world, mapper, lock, null);
        BlocAndIntelService bi = new BlocAndIntelService(lock, world, mapper, null);
        gov.setInteractiveEventService(iev);
        bi.setGovernanceService(gov);
        bi.setInteractiveEventService(iev);

        WorldController wc = new WorldController(
                null, new ClockServiceImpl(mapper), world, engine, null, mapper, null, null, lock);
        wc.setGovernanceService(gov);
        wc.setBlocAndIntelService(bi);

        ChatController cc = new ChatController(world, engine, null, mapper, om, null, lock);
        cc.setGovernanceService(gov);
        cc.setBlocAndIntelService(bi);
        return new Fixture(world, engine, mapper, lock, gov, bi, iev, wc, cc);
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static Region assignUnowned(World world, Civilization civ) {
        for (Region r : world.getRegionMap().all()) {
            if (r.isUnowned()) {
                r.setOwnerCivId((int) civ.getId());
                civ.addRegion(r.getId());
                world.exploreAround(civ);
                return r;
            }
        }
        throw new IllegalStateException("no unowned region");
    }

    @Test
    void constitutionalRegimeChangesAffectBonusesFactionsAndSave() {
        Fixture f = createFixture();
        Civilization player = f.world().spawnCivilization("星辰联邦", 20000L);
        player.setPoints(Civilization.POINT_CULTURE, 30);

        var r1 = f.gov().changeRegime(null, GovernanceService.REGIME_TECHNOCRACY);
        assertTrue(r1.ok(), r1.message());
        assertEquals(GovernanceService.REGIME_TECHNOCRACY, r1.state().regime());
        assertEquals("技术官僚制", r1.state().regimeLabel());
        assertTrue(r1.state().annualBonus().sciPerYear() >= 1.5);

        // 存档往返保留宪制政体
        JsonNode snap = om.valueToTree(f.gov().exportState());
        f.gov().onReset();
        f.gov().importState(snap, om);
        assertEquals("技术官僚制", f.gov().getRegimeLabel(player.getId()));

        // 列强榜透出政体标签
        var ledger = f.wc().getLedger(null);
        assertEquals("技术官僚制", ledger.entries().get(0).regimeLabel());
    }

    @Test
    void multilateralBlocLifecycleExerciseBonusAndAiCounterBloc() {
        Fixture f = createFixture();
        Civilization p = f.world().spawnCivilization("大华联邦", 30000L);
        Civilization a = f.world().spawnCivilization("东海同盟", 15000L);
        Civilization b = f.world().spawnCivilization("北境铁邦", 12000L);
        Civilization c = f.world().spawnCivilization("南洋商国", 12000L);
        for (String pt : Civilization.POINT_TYPES) p.setPoints(pt, 50);

        var created = f.bi().createBloc(null, "星辰防务公约", BlocAndIntelService.TYPE_DEFENSE);
        assertTrue(created.ok(), created.message());
        assertEquals("星辰防务公约", f.bi().getBlocNameOf(p.getId()));

        // 关系不足时拒邀，拉高关系后接受
        var rejected = f.bi().inviteToBloc(null, a.getId());
        assertFalse(rejected.ok());
        a.adjustRelation(p.getId(), 60);
        p.adjustRelation(a.getId(), 60);
        var accepted = f.bi().inviteToBloc(null, a.getId());
        assertTrue(accepted.ok(), accepted.message());
        assertEquals(2, accepted.state().blocs().get(0).memberCount());

        // RegionView & Economy & Ledger 全部透出集团
        List<RegionView> regions = f.wc().getRegions(null);
        assertTrue(regions.stream().anyMatch(v -> v.ownerCivId() == p.getId() && "星辰防务公约".equals(v.blocName())));
        var eco = f.wc().getEconomy(null);
        double milGov = eco.yields().stream().filter(y -> Civilization.POINT_MILITARY.equals(y.type())).findFirst().orElseThrow().govBonus();
        assertTrue(milGov >= 1.2);

        // 联合军演 & 冷却
        var ex = f.bi().jointExercise(null);
        assertTrue(ex.ok(), ex.message());
        var exCd = f.bi().jointExercise(null);
        assertFalse(exCd.ok());

        // AI 每 15 年自主组建对立集团
        b.adjustRelation(c.getId(), 40);
        c.adjustRelation(b.getId(), 40);
        f.bi().onTick(15);
        assertTrue(f.bi().getState(null).blocs().size() >= 2, "AI 应自主组建对立国际集团");

        // 存档往返
        JsonNode snap = om.valueToTree(f.bi().exportState());
        f.bi().onReset();
        f.bi().importState(snap, om);
        assertEquals("星辰防务公约", f.bi().getBlocNameOf(p.getId()));

        // 驱逐成员与退盟解散
        var expel = f.bi().expelMember(null, a.getId());
        assertTrue(expel.ok());
        var leave = f.bi().leaveOrDisbandBloc(null);
        assertTrue(leave.ok());
        assertEquals("", f.bi().getBlocIdOf(p.getId()));
    }

    @Test
    void covertOpsIncludingRealColorRevolutionSecession() {
        Fixture f = createFixture();
        Civilization p = f.world().spawnCivilization("泰拉", 20000L);
        for (String pt : Civilization.POINT_TYPES) p.setPoints(pt, 60);
        Civilization target = f.world().spawnCivilization("铁幕国", 15000L);
        target.setTechLevel(200);
        Region r2 = assignUnowned(f.world(), target);
        r2.setFortBonus(20);
        target.setPoints(Civilization.POINT_PRODUCTION, 30);
        target.setPoints(Civilization.POINT_MILITARY, 25);

        int techBefore = p.getTechLevel();
        var steal = f.bi().covertOp(null, "STEAL_TECH", target.getId());
        assertTrue(steal.ok());
        assertTrue(p.getTechLevel() > techBefore);

        var sab = f.bi().covertOp(null, "CYBER_SABOTAGE", target.getId());
        assertTrue(sab.ok());
        assertEquals(10, r2.getFortBonus());

        // 高民怨触发真实裂土独立
        target.setUnrest(55);
        var rebel = f.bi().covertOp(null, "FOMENT_REBELLION", target.getId());
        assertTrue(rebel.ok());
        assertTrue(target.getId() != r2.getOwnerCivId(), "颜色革命应使边疆真实独立建国");
        assertTrue(f.world().aliveCivilizationCount() == 3);

        var prop = f.bi().covertOp(null, "PROPAGANDA_CAMPAIGN", 0L);
        assertTrue(prop.ok());
    }

    @Test
    void sandboxDirectorAndChatFastPathsWork() {
        Fixture f = createFixture();
        Civilization p = f.world().spawnCivilization("华夏", 20000L);
        for (String pt : Civilization.POINT_TYPES) p.setPoints(pt, 50);

        var spawned = f.bi().sandboxSpawnNation(null, "亚特兰蒂斯", null, 500, 80);
        assertTrue(spawned.ok(), spawned.message());
        assertEquals(2, f.world().aliveCivilizationCount());

        var unowned = f.bi().getState(null).unownedRegions().get(0);
        var transfer = f.bi().sandboxTransferRegion(null, unowned.id(), p.getId());
        assertTrue(transfer.ok());
        assertEquals(p.getId(), f.world().getRegionMap().get(unowned.id()).getOwnerCivId());

        var climate = f.bi().sandboxAdjustClimate(null, 50.0, 2.0);
        assertTrue(climate.ok());
        assertEquals(17.0, f.world().getPlanet().getTemperature(), 0.01);

        var grant = f.bi().sandboxGrantAid(null, p.getId(), 50);
        assertTrue(grant.ok());
        assertTrue(p.getPoints(Civilization.POINT_SCIENCE) >= 100);

        var trig = f.bi().sandboxTriggerEvent(null, "GOLDEN_OPPORTUNITY");
        assertTrue(trig.ok());
        assertTrue(f.iev().getPending().pending());

        // ChatController 快通指令
        assertNotNull(f.cc().command(new ChatController.CommandRequest("改制为帝国制", null)).result());
        assertEquals("中央帝国制", f.gov().getRegimeLabel(p.getId()));
        assertNotNull(f.cc().command(new ChatController.CommandRequest("成立防务集团：星际北约", null)).result());
        assertEquals("星际北约", f.bi().getBlocNameOf(p.getId()));
        var cov = f.cc().command(new ChatController.CommandRequest("对亚特兰蒂斯窃取科技", null));
        assertNotNull(cov.result(), cov.error());
    }
}
