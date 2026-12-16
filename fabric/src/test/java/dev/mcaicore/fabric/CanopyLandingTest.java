package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class CanopyLandingTest {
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
