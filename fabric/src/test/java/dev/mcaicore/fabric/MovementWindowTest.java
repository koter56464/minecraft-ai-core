package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class MovementWindowTest {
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

    @Test void successfulLegsCannotResetQuarryWithoutAPickup() {
        assertTrue(UniversalGoalExecution.quarryStalled(20, 8));
        assertFalse(UniversalGoalExecution.quarryStalled(20, 15));
    }
}
