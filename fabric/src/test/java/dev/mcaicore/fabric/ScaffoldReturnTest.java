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
