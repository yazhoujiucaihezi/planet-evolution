package com.planet.evolution.model;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class RegionMapTest {

    @Test
    void neighborGraphIsSymmetricWithNoSelfLoopsOrInvalidIds() {
        RegionMap map = new RegionMap();
        assertTrue(map.size() > 0);

        for (Region region : map.all()) {
            int from = region.getId();
            Set<Integer> seen = new HashSet<>();
            for (Integer to : region.getNeighbors()) {
                assertNotNull(to, "Region " + from + " has null neighbor");
                assertFalse(to == from, "Region " + from + " has self-loop");
                assertTrue(seen.add(to), "Region " + from + " has duplicate neighbor " + to);

                Region neighbor = map.get(to);
                assertNotNull(neighbor, "Region " + from + " references invalid neighbor " + to);
                assertTrue(neighbor.getNeighbors().contains(from),
                        "Missing reverse edge: " + from + " -> " + to + " exists, but " + to + " -> " + from + " does not");
            }
        }
    }

    @Test
    void previouslyAsymmetricEdgesAreNowBidirectional() {
        RegionMap map = new RegionMap();
        List<int[]> edges = List.of(
                new int[]{6, 9},
                new int[]{7, 9},
                new int[]{15, 17},
                new int[]{12, 17},
                new int[]{2, 25},
                new int[]{2, 27},
                new int[]{25, 27},
                new int[]{24, 28},
                new int[]{6, 29},
                new int[]{11, 29},
                new int[]{17, 29}
        );
        for (int[] edge : edges) {
            Region a = map.get(edge[0]);
            Region b = map.get(edge[1]);
            assertNotNull(a);
            assertNotNull(b);
            assertTrue(a.getNeighbors().contains(edge[1]), "Missing edge " + edge[0] + " -> " + edge[1]);
            assertTrue(b.getNeighbors().contains(edge[0]), "Missing edge " + edge[1] + " -> " + edge[0]);
        }
    }
}
