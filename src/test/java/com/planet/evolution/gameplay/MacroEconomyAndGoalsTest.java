package com.planet.evolution.gameplay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.planet.evolution.config.WorldStateLock;
import com.planet.evolution.mapper.impl.WorldMapperImpl;
import com.planet.evolution.model.Civilization;
import com.planet.evolution.model.Planet;
import com.planet.evolution.model.World;

class MacroEconomyAndGoalsTest {

    private final ObjectMapper om = new ObjectMapper();

    @Test
    void centralBankPolicySwfLoanMilestonesGoalsAndSaveRoundTrip() {
        World world = new World(new Planet("泰拉", 15.0, 1.0), new Random(55L));
        WorldMapperImpl mapper = new WorldMapperImpl();
        WorldStateLock lock = new WorldStateLock();
        MacroEconomyService svc = new MacroEconomyService(lock, world, mapper, null);

        Civilization player = world.spawnCivilization("星辰共和", 25000L);
        Civilization other = world.spawnCivilization("东盟", 12000L);
        player.setTechLevel(120);

        // 量化宽松印钞 +4年自动回归 + 通胀上升
        double t0 = svc.getState(null).treasury();
        var qe = svc.setMonetaryPolicy(null, MacroEconomyService.POLICY_QE);
        assertTrue(qe.ok());
        assertEquals(t0 + 80.0, qe.state().treasury(), 0.01);
        assertTrue(qe.state().inflation() >= 5.0);
        assertEquals(4, qe.state().qeYearsLeft());

        // 稳汇率干预 & 财政拨款购买科学点
        var stab = svc.stabilizeCurrency(null);
        assertTrue(stab.ok());
        var alloc = svc.convertTreasuryToPoints(null, Civilization.POINT_SCIENCE);
        assertTrue(alloc.ok());
        assertEquals(15, player.getPoints(Civilization.POINT_SCIENCE));

        // 主权财富基金注资与赎回
        var inv = svc.investSwf(null, 40.0);
        assertTrue(inv.ok());
        assertEquals(40.0, inv.state().swfBalance(), 0.01);
        var red = svc.redeemSwf(null, 30.0);
        assertTrue(red.ok());
        assertEquals(10.0, red.state().swfBalance(), 0.01);

        // 对外主权贷款收息并在 6 年后收回本金
        var loan = svc.issueSovereignLoan(null, other.getId(), 50.0);
        assertTrue(loan.ok());
        assertEquals(1, loan.state().loans().size());

        // 自定义国家战略目标 + 里程碑自动解锁
        var goal = svc.addCustomGoal(null, "科技破百", "TECH", 100);
        assertTrue(goal.ok());
        for (int y = 1; y <= 6; y++) {
            world.setYear(y);
            svc.onTick(y);
        }
        var after = svc.getState(null);
        assertEquals(MacroEconomyService.POLICY_BALANCED, after.monetaryPolicy());
        assertEquals(0, after.loans().size(), "6 年期主权贷款应已还清");
        assertTrue(after.customGoals().get(0).completed(), "科技已达 120 应自动完成目标");
        assertTrue(after.milestones().stream().anyMatch(m -> m.id().equals("MS_TECH_100") && m.unlocked()));

        // 存档序列化往返
        JsonNode snap = om.valueToTree(svc.exportState());
        svc.onReset();
        svc.importState(snap, om);
        var restored = svc.getState(null);
        assertEquals(after.treasury(), restored.treasury(), 0.01);
        assertEquals(after.customGoals().size(), restored.customGoals().size());
        assertTrue(restored.milestones().stream().anyMatch(m -> m.id().equals("MS_TECH_100") && m.unlocked()));
    }
}
