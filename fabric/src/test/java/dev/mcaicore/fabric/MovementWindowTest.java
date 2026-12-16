package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class MovementWindowTest {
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
