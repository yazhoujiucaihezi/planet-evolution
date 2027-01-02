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
import com.planet.evolution.ai.AiNarrator;
import com.planet.evolution.api.ChatController;
import com.planet.evolution.api.WorldController;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.Region;
import com.planet.evolution.model.World;
import com.planet.evolution.service.impl.ClockServiceImpl;
import com.planet.evolution.simulation.EarthLikeProfile;
import com.planet.evolution.simulation.EvolutionEngine;

class GovernanceAndFreedomTest {

    private final ObjectMapper om = new ObjectMapper();

    private record Fixture(World world, EvolutionEngine engine, WorldMapperImpl mapper,
            WorldStateLock lock, GovernanceService gov, WorldController worldController,
            ChatController chatController) {}

    private Fixture createFixture(AiNarrator mockLlm) {
        World world = new World(new Planet("盖亚", 15.0, 1.0), new Random(43L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        EvolutionEngine engine = new EvolutionEngine(world, new EarthLikeProfile(), 43L, lock);
        setField(engine, "worldMapper", mapper);
        setField(engine, "objectMapper", om);
        engine.setNarrateEnabled(false);

        GovernanceService gov = new GovernanceService(lock, world, mapper, null, null);
        WorldController wc = new WorldController(
                null, new ClockServiceImpl(mapper), world, engine, null, mapper, null, null, lock);
        wc.setGovernanceService(gov);

        ChatController cc = new ChatController(world, engine, mockLlm, mapper, om, null, lock);
        cc.setGovernanceService(gov);

        return new Fixture(world, engine, mapper, lock, gov, wc, cc);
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

    private static void assignRegion(World world, Civilization civ, int regionId, boolean clearOld) {
        if (clearOld) {
            for (int oldId : List.copyOf(civ.getTerritory())) {
                Region oldR = world.getRegionMap().get(oldId);
                if (oldR != null && oldR.getOwnerCivId() == civ.getId()) {
                    oldR.setOwnerCivId(Region.UNOWNED);
                }
                civ.removeRegion(oldId);
            }
        }
        Region r = world.getRegionMap().get(regionId);
        r.setOwnerCivId((int) civ.getId());
        civ.addRegion(regionId);
    }

    @Test
    void policyLeversAffectAnnualBonusFactionsCarbonAndPersist() {
        Fixture f = createFixture(null);
        Civilization player = f.world.spawnCivilization("星火共和国", 80_000L);
        assignRegion(f.world, player, 1, true);

        var r1 = f.gov.updatePolicy(null, "taxPolicy", "EXTREME");
        var r2 = f.gov.updatePolicy(null, "environmentPolicy", "COAL_BOOM");
        var r3 = f.gov.updatePolicy(null, "mediaPolicy", "CENSORSHIP");
        assertTrue(r1.ok() && r2.ok() && r3.ok());

        var bonus = f.gov.estimateAnnualBonus(player.getId());
        assertTrue(bonus.prodPerYear() > 4.0, "重税+粗放开发应显著提高工业年产");
        assertTrue(bonus.carbonPerYear() > 1.0, "粗放开发应增加碳排放");

        var st = f.gov.getState(null);
        var citizens = st.factions().stream().filter(x -> "CITIZENS".equals(x.id())).findFirst().orElseThrow();
        var academia = st.factions().stream().filter(x -> "ACADEMIA".equals(x.id())).findFirst().orElseThrow();
        assertTrue(citizens.approval() < 35, "苛捐+污染+管控应激怒平民");
        assertTrue(academia.approval() < 45, "言论管控+高碳应惹怒学界");

        // 存档往返验证
        JsonNode exported = om.valueToTree(f.gov.exportState());
        f.gov.onReset();
        assertEquals("NORMAL", f.gov.getState(null).policies().get("taxPolicy"));
        f.gov.importState(exported, om);
        assertEquals("EXTREME", f.gov.getState(null).policies().get("taxPolicy"));
        assertEquals("COAL_BOOM", f.gov.getState(null).policies().get("environmentPolicy"));
        assertEquals("CENSORSHIP", f.gov.getState(null).policies().get("mediaPolicy"));
    }

    @Test
    void freeformDecreeEnactTicksAndRepealStopsEffects() {
        Fixture f = createFixture(null);
        Civilization player = f.world.spawnCivilization("明理国", 60_000L);
        assignRegion(f.world, player, 1, true);
        player.setPoints(Civilization.POINT_CULTURE, 20);

        var enact = f.gov.enactDecree(null, "义务教育与高校扩招", "全面推行免费义务教育并扩建大学实验室");
        assertTrue(enact.ok(), enact.message());
        assertNotNull(enact.decree());
        assertTrue(enact.decree().sciPerYear() > 0.0, "教育类国策应提升科研年产");

        var bonusBefore = f.gov.estimateAnnualBonus(player.getId());
        assertTrue(bonusBefore.sciPerYear() > 1.5);

        f.gov.onTick(1);
        assertEquals(1, f.gov.getState(null).decrees().size());

        var repeal = f.gov.repealDecree(null, enact.decree().id());
        assertTrue(repeal.ok());
        assertTrue(f.gov.getState(null).decrees().isEmpty());
        var bonusAfter = f.gov.estimateAnnualBonus(player.getId());
        assertTrue(bonusAfter.sciPerYear() < bonusBefore.sciPerYear());
    }

    @Test
    void factionAppeaseAndCrackdownWorkWithRealConsequences() {
        Fixture f = createFixture(null);
        Civilization player = f.world.spawnCivilization("测试国", 50_000L);
        assignRegion(f.world, player, 1, true);
        player.setPoints(Civilization.POINT_FOOD, 20);
        player.setUnrest(20);
        player.setCredibility(80);
        f.gov.updatePolicy(null, "taxPolicy", "EXTREME");

        int beforeCitizens = f.gov.getState(null).factions().stream()
                .filter(x -> "CITIZENS".equals(x.id())).findFirst().orElseThrow().approval();

        var appease = f.gov.factionAction(null, "CITIZENS", "APPEASE");
        assertTrue(appease.ok());
        int afterCitizens = appease.state().factions().stream()
                .filter(x -> "CITIZENS".equals(x.id())).findFirst().orElseThrow().approval();
        assertTrue(afterCitizens > beforeCitizens);
        assertEquals(17, player.getUnrest());

        var crackdown = f.gov.factionAction(null, "ACADEMIA", "CRACKDOWN");
        assertTrue(crackdown.ok());
        assertEquals(75, player.getCredibility());
        var academia = crackdown.state().factions().stream()
                .filter(x -> "ACADEMIA".equals(x.id())).findFirst().orElseThrow();
        assertTrue(academia.suppressed());
    }

    @Test
    void sovereignProvincialAndForeignOpsWorkEndToEnd() {
        Fixture f = createFixture(null);
        Civilization player = f.world.spawnCivilization("华夏", 80_000L);
        assignRegion(f.world, player, 1, true);
        assignRegion(f.world, player, 2, false);
        player.setPoints(Civilization.POINT_PRODUCTION, 40);
        player.setPoints(Civilization.POINT_FOOD, 40);
        player.setPoints(Civilization.POINT_CULTURE, 30);
        player.setUnrest(15);

        Civilization civA = f.world.spawnCivilization("蓝星", 50_000L);
        assignRegion(f.world, civA, 8, true);
        civA.setPoints(Civilization.POINT_PRODUCTION, 20);
        civA.setPoints(Civilization.POINT_FOOD, 20);

        Civilization civB = f.world.spawnCivilization("赤霄", 50_000L);
        assignRegion(f.world, civB, 12, true);
        civA.formAlliance(civB.getId());
        civB.formAlliance(civA.getId());
        civA.adjustRelation(civB.getId(), 30);
        civB.adjustRelation(civA.getId(), 30);

        // 改国号 + 格言
        assertTrue(f.gov.renameNation(null, "大夏联邦", "民惟邦本").ok());
        assertEquals("大夏联邦", player.getName());
        assertEquals("民惟邦本", f.gov.getState(null).motto());

        // 迁都至区域 2
        assertTrue(f.gov.setCapital(null, 2).ok());
        assertEquals(2, player.getTerritory().get(0));

        // 投资基建 + 修筑要塞（实际叠加 getDefenseBonus）+ 开仓赈济
        Region r2 = f.world.getRegionMap().get(2);
        int baseDef = r2.getDefenseBonus();
        assertTrue(f.gov.investRegion(null, 2).ok());
        assertEquals(1, r2.getInfraLevel());
        assertTrue(f.gov.fortifyRegion(null, 2).ok());
        assertEquals(baseDef + 10, r2.getDefenseBonus());
        assertTrue(f.gov.pacifyRegion(null, 2).ok());
        assertEquals(7, player.getUnrest());

        // 外援 / 制裁 / 离间
        assertTrue(f.gov.foreignOp(null, "FOREIGN_AID", civA.getId(), null).ok());
        assertEquals(18, player.relationTo(civA.getId()));

        assertTrue(f.gov.foreignOp(null, "SANCTION", civA.getId(), null).ok());
        assertEquals(-2, player.relationTo(civA.getId()));
        assertTrue(civA.getPoints(Civilization.POINT_PRODUCTION) < 20);

        assertTrue(f.gov.foreignOp(null, "INSTIGATE", civA.getId(), civB.getId()).ok());
        assertEquals(0, civA.relationTo(civB.getId()));
        assertFalse(civA.isAlliedWith(civB.getId()), "关系跌破 10 应瓦解同盟");

        // 和平赠地（剩余 2 块可赠，赠后仅剩 1 块再赠拒绝）
        assertTrue(f.gov.cedeRegion(null, 1, civB.getId()).ok());
        assertEquals((int) civB.getId(), f.world.getRegionMap().get(1).getOwnerCivId());
        assertEquals(35, player.relationTo(civB.getId()));
        assertFalse(f.gov.cedeRegion(null, 2, civB.getId()).ok(), "不能割让最后一块领土");
    }

    @Test
    void chatControllerFastPathAndUpgradedFreeCommandExecuteRealStatecraft() {
        AiNarrator stubLlm = new AiNarrator() {
            @Override
            public String narrate(String systemPrompt, String userPrompt, ModelTier tier, boolean jsonMode) {
                return """
                        {
                          "action": "free",
                          "scope": "SELF",
                          "narrative": "陛下颁布新政并暗中离间诸国，朝野震动！",
                          "event": "新政落地并挑动列强反目",
                          "points": {"science": 10, "culture": 6},
                          "stateDeltas": {"unrest": -4, "credibility": -3, "carbon": -15},
                          "instigate": {"civA": "北境", "civB": "南疆", "delta": -25},
                          "decree": {
                            "title": "全民创新法案",
                            "summary": "年产科+2.0 产-0.4",
                            "sciPerYear": 2.0,
                            "prodPerYear": -0.4,
                            "durationYears": 30
                          }
                        }
                        """;
            }
        };
        Fixture f = createFixture(stubLlm);
        Civilization player = f.world.spawnCivilization("原初国", 70_000L);
        assignRegion(f.world, player, 1, true);
        assignRegion(f.world, player, 2, false);
        player.setUnrest(10);
        player.setCredibility(80);
        player.setPoints(Civilization.POINT_CULTURE, 20);
        f.world.getPlanet().setCarbonLevel(320.0);

        Civilization north = f.world.spawnCivilization("北境", 40_000L);
        assignRegion(f.world, north, 6, true);
        Civilization south = f.world.spawnCivilization("南疆", 40_000L);
        assignRegion(f.world, south, 8, true);

        // 快通道：改国号 + 迁都 + 颁布政令
        var rRename = f.chatController.command(new ChatController.CommandRequest("改国号为大秦帝国", null));
        assertTrue(rRename.error() == null && rRename.result().contains("大秦帝国"));
        assertEquals("大秦帝国", player.getName());

        String r2Name = f.world.getRegionMap().get(2).getName();
        var rCap = f.chatController.command(new ChatController.CommandRequest("迁都至" + r2Name, null));
        assertTrue(rCap.error() == null && rCap.result().contains(r2Name));
        assertEquals(2, player.getTerritory().get(0));

        var rDecree = f.chatController.command(new ChatController.CommandRequest("颁布政令：推行全民免费医疗", null));
        assertTrue(rDecree.error() == null && rDecree.result().contains("已颁布国策"));
        assertEquals(1, f.gov.getState(null).decrees().size());

        // 升级版 free 指令落地全部真实状态变更
        var rFree = f.chatController.command(new ChatController.CommandRequest("发动科技创新并暗中挑拨北境和南疆", null));
        assertTrue(rFree.error() == null, rFree.error());
        assertEquals(10, player.getPoints(Civilization.POINT_SCIENCE));
        assertEquals(6, player.getUnrest());
        assertEquals(77, player.getCredibility());
        assertEquals(305.0, f.world.getPlanet().getCarbonLevel(), 0.01);
        assertEquals(-25, north.relationTo(south.getId()));
        assertEquals(2, f.gov.getState(null).decrees().size());
    }

    @Test
    void economyEndpointIncludesGovernanceBonus() {
        Fixture f = createFixture(null);
        Civilization player = f.world.spawnCivilization("重工邦", 60_000L);
        assignRegion(f.world, player, 1, true);
        f.gov.updatePolicy(null, "spendingFocus", "INDUSTRY");
        f.gov.updatePolicy(null, "taxPolicy", "HIGH");

        var eco = f.worldController.getEconomy(null);
        assertTrue(eco.ok());
        var prodRow = eco.yields().stream()
                .filter(y -> Civilization.POINT_PRODUCTION.equals(y.type()))
                .findFirst().orElseThrow();
        assertTrue(prodRow.govBonus() > 3.0, "重工+重税应体现在经济明细 govBonus 中");
        assertTrue(prodRow.netPerYear() >= prodRow.govBonus());
    }
}
