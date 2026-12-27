package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class MovementWindowTest {
    @Test void stationaryWaterAcrossCalculationFailuresDivertsBeforeLongSwimDeadline() {
        var water = new WaterTransit();
        for (int i = 0; i < 45; i++) {
            water.sample(i, true, .1 * (i % 3), 0, 0);
            assertFalse(water.needsShore(i));
        }
        water.sample(45, true, .1, 0, 0);
        assertTrue(water.needsShore(45));
        assertFalse(water.needsShore(46));
    }

    @Test void wetSamplesSurviveLongBreaksBetweenRequestsAndLatchUntilConsumed() {
        var water = new WaterTransit();
        for (int i = 0; i <= 154; i++) {
            double a = i * (2 * Math.PI / 155);
            water.sample(i, true, 1.75 * Math.cos(a), 0, 1.75 * Math.sin(a));
            if (i % 32 == 0) water.sample(i, true, 1.75 * Math.cos(a), 0, 1.75 * Math.sin(a));
        }
        assertTrue(water.looped());
        assertTrue(water.needsShore(154));
        water.handled();
        assertFalse(water.needsShore(155));
        water.sample(155, false, 0, 0, 0);
        assertFalse(water.needsShore(300));
    }

    @Test void surfaceExtensionRequiresRecentProgressAndExpiresEvenOnAStraightPath() {
        var water = new WaterTransit();
        for (int i = 0; i <= 320; i++) {
            water.sample(i, true, i * .1, 0, 0);
            assertEquals(i >= 140 && i < 320, water.needsShoreCheck(i));
        }
        assertTrue(water.needsShore(320));
        water.clear();
        for (int i = 0; i <= 140; i++) water.sample(i, true, Math.min(115, i) * .1, 0, 0);
        assertFalse(water.needsShoreCheck(140));
        assertTrue(water.needsShore(140));
    }

    @Test void fartherExitAfterReplanStillCreditsRealApproach() {
        var water = new WaterTransit();
        for (int tick = 0; tick <= 180; tick++) {
            water.sample(tick, true, tick * .1, 144.5, .5);
            if (tick >= 140) assertTrue(water.canFinishCrossing(tick, tick < 150 ? 18.5 : 24.5, .5));
        }
    }

    @Test void nearerReplacementBehindPlayerDoesNotBuyMoreTime() {
        var water = new WaterTransit();
        for (int tick = 0; tick <= 140; tick++) water.sample(tick, true, tick * .1, 144.5, .5);
        assertTrue(water.canFinishCrossing(140, 24.5, .5));
        water.sample(141, true, 14.1, 144.5, .5);
        assertFalse(water.canFinishCrossing(141, 10.5, .5));
        assertTrue(water.needsShore(141));
    }

    @Test void longSwimSeeksShoreEvenWithoutLoopButNewEpochDoesNotInheritIt() {
        var water = new WaterTransit();
        for (int i = 0; i <= 140; i++) water.sample(i, true, i * .15, 2, 0);
        assertFalse(water.looped());
        assertTrue(water.needsShore(140));
        water.clear();
        water.sample(141, true, 22, 2, 0);
        assertFalse(water.needsShore(141));
    }

    @Test void slowWaterLoopDuringReplanningIsMeasuredFromEntry() {
        var water = new MovementWindow(180);
        var crossing = new MovementWindow(180);
        boolean loop = false;
        for (int i = 0; i < 155; i++) {
            double angle = 2 * Math.PI * i / 155;
            loop |= water.loop(i, 1.75 * Math.cos(angle), 0, 1.75 * Math.sin(angle));
            assertFalse(crossing.loop(i, i * .07, 0, 0));
        }
        assertTrue(loop);
    }

    @Test void circlesTripButWalkingAndPositionCorrectionsDoNot() {
        var circle = new MovementWindow();
        var walk = new MovementWindow();
        boolean tripped = false;
        for (int i = 0; i < 170; i++) {
            double angle = i * Math.PI / 55;
            tripped |= circle.loop(i, 1.6 * Math.cos(angle), 0, 1.6 * Math.sin(angle));
            assertFalse(walk.loop(i, i * .12, 0, 0));
        }
        assertTrue(tripped);
        assertFalse(walk.loop(171, 0, 0, 0));
    }

    @Test void earnedProgressSeparatesProductiveOutAndBackTrips() {
        var window = new MovementWindow();
        for (int i = 0; i <= 50; i++) assertFalse(window.loop(i, .15 * i, 0, 0));
        window.clear();
        for (int i = 51; i <= 100; i++) assertFalse(window.loop(i, .15 * (100 - i), 0, 0));
    }

    @Test void shoreAwareCrossingAllowsClosingWideSwimAndRejectsWallSlideOrOcean() {
        var water = new WaterTransit();
        // Straight 26-block crossing toward shore at x=29.5 (0.105 b/t -> x=14.7 at t=140, dist=14.8; x=17.5 at t=140 starting from x=3)
        for (int i = 0; i <= 250; i++) {
            water.sample(i, true, 3.0 + i * 0.105, 144.5, 0.5);
            if (i >= 140) {
                assertTrue(water.canFinishCrossing(i, 29.5, 0.5), "Expected closing crossing at tick " + i);
            }
        }
        // Single-tick zero-velocity pause does not prematurely abort closing crossing.
        water.sample(251, true, 3.0 + 250 * 0.105, 144.5, 0.5);
        assertTrue(water.canFinishCrossing(251, 29.5, 0.5));

        // Hard upper cap (320t) still expires even on continuous movement.
        water.clear();
        for (int i = 0; i <= 320; i++) {
            water.sample(i, true, 16.0 + i * 0.05, 144.5, 0.5);
        }
        assertFalse(water.canFinishCrossing(320, 35.0, 0.5));

        // Wall-sliding parallel to shore (moving along Z while shore is at X=20) is rejected immediately at t=140!
        water.clear();
        for (int i = 0; i <= 140; i++) {
            water.sample(i, true, 12.0, 144.5, i * 0.1);
        }
        assertFalse(water.canFinishCrossing(140, 20.0, 7.0));

        // Distant ocean shore (>14 blocks remaining at t=140) is rejected.
        water.clear();
        for (int i = 0; i <= 140; i++) {
            water.sample(i, true, 3.0 + i * 0.1, 144.5, 0.5);
        }
        assertFalse(water.canFinishCrossing(140, 40.0, 0.5));
    }

    @Test void successfulLegsCannotResetQuarryWithoutAPickup() {
        assertTrue(UniversalGoalExecution.quarryStalled(20, 8));
        assertFalse(UniversalGoalExecution.quarryStalled(20, 15));
    }
}
