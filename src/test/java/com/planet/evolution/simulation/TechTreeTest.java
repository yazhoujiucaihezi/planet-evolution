package com.planet.evolution.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.planet.evolution.model.Civilization;

class TechTreeTest {

    @Test
    void allPrerequisitesExist() {
        for (TechNode node : TechTree.all()) {
            if (node.prerequisite() != null) {
                assertNotNull(TechTree.getById(node.prerequisite()),
                        "Missing prerequisite " + node.prerequisite() + " for " + node.id());
            }
        }
    }

    @Test
    void noPrerequisiteParentChildOrAncestorSharesExclusiveGroup() {
        for (TechNode node : TechTree.all()) {
            String group = node.exclusiveGroup();
            if (group == null) {
                continue;
            }
            String prereqId = node.prerequisite();
            while (prereqId != null) {
                TechNode ancestor = TechTree.getById(prereqId);
                assertNotNull(ancestor, "Missing ancestor " + prereqId + " for " + node.id());
                assertFalse(group.equals(ancestor.exclusiveGroup()),
                        "Node " + node.id() + " shares exclusiveGroup '" + group
                                + "' with prerequisite/ancestor " + ancestor.id());
                prereqId = ancestor.prerequisite();
            }
        }
    }

    @Test
    void fixedParentChildPairsDoNotPenalizeEachOther() {
        List<String[]> pairs = List.of(
                new String[]{"mil_gunpowder", "mil_rifle"},
                new String[]{"eco_agriculture", "eco_irrigation"},
                new String[]{"eco_factory", "eco_banking"},
                new String[]{"eco_railway", "eco_steamship"},
                new String[]{"soc_philosophy", "soc_writing"},
                new String[]{"spc_compass", "spc_printing"},
                new String[]{"spc_astronomy", "spc_physics"},
                new String[]{"spc_satellite", "spc_rocket"}
        );
        for (String[] pair : pairs) {
            TechNode parent = TechTree.getById(pair[0]);
            TechNode child = TechTree.getById(pair[1]);
            assertNotNull(parent);
            assertNotNull(child);

            Civilization civ = new Civilization(1L, "测试", 0, 1000L);
            TechTree.unlock(civ, parent);

            assertFalse(TechTree.isPenalized(child, civ),
                    child.id() + " should NOT be penalized after unlocking parent " + parent.id());
            assertEquals(child.costs(), TechTree.actualCosts(child, civ),
                    child.id() + " actualCosts should equal base costs after unlocking " + parent.id());
        }
    }

    @Test
    void siblingExclusivePairsStillTriggerDoubleCostPenalty() {
        List<String[]> siblingPairs = List.of(
                new String[]{"mil_cavalry", "mil_castle"},
                new String[]{"soc_law", "soc_currency"},
                new String[]{"soc_democracy", "soc_welfare"}
        );
        for (String[] pair : siblingPairs) {
            TechNode first = TechTree.getById(pair[0]);
            TechNode second = TechTree.getById(pair[1]);
            assertNotNull(first);
            assertNotNull(second);
            assertNotNull(first.exclusiveGroup());
            assertEquals(first.exclusiveGroup(), second.exclusiveGroup());

            Civilization civ = new Civilization(1L, "测试", 0, 1000L);
            TechTree.unlock(civ, first);

            assertTrue(TechTree.isPenalized(second, civ),
                    second.id() + " should be penalized after unlocking sibling " + first.id());
            Map<String, Integer> actual = TechTree.actualCosts(second, civ);
            for (Map.Entry<String, Integer> entry : second.costs().entrySet()) {
                assertEquals(entry.getValue() * 2, actual.get(entry.getKey()),
                        "Resource " + entry.getKey() + " should be doubled for " + second.id());
            }
        }
    }
}
