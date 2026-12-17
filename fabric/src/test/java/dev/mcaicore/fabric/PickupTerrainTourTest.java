package dev.mcaicore.fabric;

import dev.mcaicore.C4SegmentedRoute.Point;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PickupTerrainTourTest {
    @Test void transientOverlapDoesNotStopAnAirborneOriginCatchAtTheLip() {
        var lip = net.minecraft.core.BlockPos.ZERO;
        var flying = net.minecraft.world.phys.Vec3.atCenterOf(lip).add(.2, .15, .4);
        assertTrue(UniversalGoalExecution.keepOriginCatch(lip, lip, flying, true, false));
        assertFalse(UniversalGoalExecution.keepOriginCatch(lip, lip, flying, true, true));
        assertFalse(UniversalGoalExecution.keepOriginCatch(lip, lip.east(), flying, true, false));
        assertFalse(UniversalGoalExecution.keepOriginCatch(lip, lip, flying.add(0, -2, 0), false, false));
        assertFalse(UniversalGoalExecution.keepOriginCatch(lip, lip, flying.add(3, 0, 0), false, false));
    }


    @Test
    void sweepsAwayThenBackTowardHomeWhenFarthestFirstIsShorter() {
        // Player at (10, 8), HOME at (8, 8).
        // Drop 0 is at (9, 8) (closer to HOME), Drop 1 is at (12, 8) (farther east).
        // Tour P->1->0->H = 2 + 3 + 1 = 6.0; Tour P->0->1->H = 1 + 3 + 4 = 8.0.
        int pick = PickupTerrain.selectNextDropIndex(
                10.0, 8.0,
                8.0, 8.0,
                new double[]{9.0, 12.0},
                new double[]{8.0, 8.0},
                true);
        assertEquals(1, pick, "Should visit farther drop first to sweep back toward HOME");
    }

    @Test
    void picksNearestWhenNoHomeReturn() {
        int pick = PickupTerrain.selectNextDropIndex(
                10.0, 8.0,
                8.0, 8.0,
                new double[]{9.0, 12.0},
                new double[]{8.0, 8.0},
                false);
        assertEquals(0, pick, "Without HOME return, P->0->1 (1+3=4) beats P->1->0 (2+3=5)");
    }

    @Test
    void handlesThreeDropClusterWithoutZigzag() {
        // Player at (10, 8), HOME at (8, 8).
        // Drops at (11, 7), (12, 8), (11, 9): optimal tour goes (11,7)->(12,8)->(11,9)->(8,8)
        // or (11,9)->(12,8)->(11,7)->(8,8), NOT (12,8) first (which would zigzag).
        int pick = PickupTerrain.selectNextDropIndex(
                10.0, 8.0,
                8.0, 8.0,
                new double[]{12.0, 11.0, 11.0},
                new double[]{8.0, 7.0, 9.0},
                true);
        assertEquals(1, pick, "Should start at a side drop rather than the middle drop");
    }

    @Test
    void handlesSingleDropAndMoreThanFiveDrops() {
        assertEquals(0, PickupTerrain.selectNextDropIndex(
                0, 0, 0, 0, new double[]{2.0}, new double[]{0.0}, true));
        int pick = PickupTerrain.selectNextDropIndex(
                0.0, 0.0, 0.0, 0.0,
                new double[]{20.0, 1.0, 2.0, 3.0, 4.0, 5.0},
                new double[]{0.0, 0.0, 0.0, 0.0, 0.0, 0.0},
                true);
        // Closest 5 are indices 1..5 at x=1..5; P->5->4->3->2->1->H = 5+4+1 = 10 == P->1->2->3->4->5->H = 1+4+5 = 10;
        // tie-break preserves valid index in [1..5].
        assertEquals(true, pick >= 1 && pick <= 5);
    }

    @Test
    void opensRecessContactWhenGoalsEmptyOrDegenerateToPlayerCell() {
        Point player = new Point(82, 96, 2);
        Point other = new Point(81, 96, 2);
        assertTrue(PickupTerrain.shouldOpenRecessContact(List.of(), player, false, true, true, 0));
        assertTrue(PickupTerrain.shouldOpenRecessContact(List.of(player), player, false, true, true, 2),
                "Single playerCell goal is a Baritone no-op when not touching; must open 1-high recess");
        assertFalse(PickupTerrain.shouldOpenRecessContact(List.of(player), player, true, true, true, 0));
        assertFalse(PickupTerrain.shouldOpenRecessContact(List.of(other), player, false, true, true, 0));
        assertFalse(PickupTerrain.shouldOpenRecessContact(List.of(player, other), player, false, true, true, 0));
        assertFalse(PickupTerrain.shouldOpenRecessContact(List.of(player), player, false, false, true, 0));
        assertFalse(PickupTerrain.shouldOpenRecessContact(List.of(player), player, false, true, false, 0));
        assertFalse(PickupTerrain.shouldOpenRecessContact(List.of(player), player, false, true, true,
                PickupTerrain.MAX_RECESS_EXCAVATIONS));
    }
}
