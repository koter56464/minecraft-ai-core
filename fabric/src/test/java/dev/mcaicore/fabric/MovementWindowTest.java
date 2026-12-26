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
        for (int i = 0; i <= 220; i++) {
            water.sample(i, true, i * .1, 0, 0);
            assertEquals(i >= 140 && i < 220, water.canFinishCrossing(i));
        }
        assertTrue(water.needsShore(220));
        water.clear();
        for (int i = 0; i <= 140; i++) water.sample(i, true, Math.min(115, i) * .1, 0, 0);
        assertFalse(water.canFinishCrossing(140));
        assertTrue(water.needsShore(140));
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

    @Test void successfulLegsCannotResetQuarryWithoutAPickup() {
        assertTrue(UniversalGoalExecution.quarryStalled(20, 8));
        assertFalse(UniversalGoalExecution.quarryStalled(20, 15));
    }
}
