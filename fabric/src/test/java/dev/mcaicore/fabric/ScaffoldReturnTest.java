package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ScaffoldReturnTest {
    @Test void losingOneHorizontalCellIsFineIfTheStepClosesVerticalDistance() {
        var start = net.minecraft.core.BlockPos.ZERO;
        var drop = start.east().below(4);
        assertTrue(UniversalGoalExecution.deepStep(start, start.west().below(), drop));
        assertFalse(UniversalGoalExecution.deepStep(start, start.east(), drop));
        assertFalse(UniversalGoalExecution.deepStep(start, start.east().below(2), drop));
    }

    @Test void blockedPillarPermitsOnlyAReversibleShortStep() {
        assertTrue(UniversalGoalExecution.canTryPickupStair("PICKUP_NO_SAFE_RETURN"));
        assertTrue(UniversalGoalExecution.canTryPickupStair("PICKUP_NO_SCAFFOLD_BLOCKS"));
        assertTrue(UniversalGoalExecution.canTryPickupStair("PICKUP_FALL_TOO_DEEP_4"));
        assertFalse(UniversalGoalExecution.canTryPickupStair("PICKUP_UNSAFE_LANDING"));
        assertFalse(UniversalGoalExecution.canTryPickupStair("PICKUP_HOSTILE_NEARBY"));
        assertFalse(UniversalGoalExecution.canTryPickupStair(null));
        for (int depth : new int[]{2, 3}) {
            assertFalse(UniversalGoalExecution.canDescendStep(depth, 64, false));
            assertTrue(UniversalGoalExecution.canDescendStep(depth, 0, true));
        }
    }

    @Test void noUnprovedDeepDescent() {
        assertFalse(UniversalGoalExecution.canDescendStep(4, 2, false));
        assertTrue(UniversalGoalExecution.canDescendStep(4, 3, false));
        assertTrue(UniversalGoalExecution.canDescendStep(4, 0, true));
    }

    @Test void lastBlockCanBeSpentBeforeLanding() {
        assertFalse(UniversalGoalExecution.waitForPillarLanding(false, 1, false));
        assertTrue(UniversalGoalExecution.waitForPillarLanding(false, 1, true));
        assertFalse(UniversalGoalExecution.waitForPillarLanding(true, 1, true));
    }
}
