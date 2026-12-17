package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class CanopyLandingTest {
    @Test void descendOneLayerWithFullHeadroomAndNoFallOrRepeatedGoal() {
        var feet = BlockPos.ZERO;
        var step = feet.south().below();
        assertEquals(step, UniversalGoalExecution.lowerCanopyStep(feet, java.util.Set.of(), p -> true, step.below()::equals));
        assertNull(UniversalGoalExecution.lowerCanopyStep(feet, java.util.Set.of(), p -> true, step.below(2)::equals));
        assertNull(UniversalGoalExecution.lowerCanopyStep(feet, java.util.Set.of(step), p -> true, step.below()::equals));
        assertNull(UniversalGoalExecution.lowerCanopyStep(feet, java.util.Set.of(),
                p -> !step.above(2).equals(p), step.below()::equals));
    }

    @Test void onlyStepOntoRevalidatedAdjacentClearanceOneLevelDown() {
        var feet = BlockPos.ZERO;
        var step = feet.north().below();
        var cleared = java.util.Set.of(step, feet.below(), feet.west().below(2));
        assertEquals(step, UniversalGoalExecution.clearedCanopyStance(feet, cleared, java.util.Set.of(), p -> true));
        assertNull(UniversalGoalExecution.clearedCanopyStance(feet, cleared, java.util.Set.of(step), p -> true));
        assertNull(UniversalGoalExecution.clearedCanopyStance(feet, cleared, java.util.Set.of(), p -> false));
    }

    @Test void pruneOnlyAdjacentLeavesWithConfirmedSafeDropAndHeadroom() {
        var feet = BlockPos.ZERO;
        var leaf = feet.east().below();
        assertTrue(UniversalGoalExecution.canopyLanding(feet, leaf, p -> true, leaf.below(3)::equals));
        assertFalse(UniversalGoalExecution.canopyLanding(feet, leaf, p -> true, leaf.below(4)::equals));
        assertFalse(UniversalGoalExecution.canopyLanding(feet, feet.below(), p -> true, p -> true));
        assertFalse(UniversalGoalExecution.canopyLanding(feet, leaf, p -> false, p -> true));
        assertFalse(UniversalGoalExecution.canopyLanding(feet, leaf, p -> !p.equals(leaf.below()), leaf.below(2)::equals));
    }
}
