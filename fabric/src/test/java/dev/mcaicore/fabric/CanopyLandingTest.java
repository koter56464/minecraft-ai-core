package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class CanopyLandingTest {
    @Test void reapproachOnlyFromAnAdjacentStepBelow() {
        var p = BlockPos.ZERO;
        assertTrue(UniversalGoalExecution.canReapproach(p, p.north().above()));
        assertFalse(UniversalGoalExecution.canReapproach(p, p.north(2).above()));
        assertFalse(UniversalGoalExecution.canReapproach(p, p.above()));
        assertFalse(UniversalGoalExecution.canReapproach(p, p.north().above(2)));
    }

    @Test void preferAVisibleWalkOutOverADeadEndOrExposedStop() {
        var p = BlockPos.ZERO;
        var exit = p.east().below();
        assertSame(net.minecraft.core.Direction.EAST,
                UniversalGoalExecution.preferredCanopyExit(p, c -> true, c -> true, exit::equals));
        assertNull(UniversalGoalExecution.preferredCanopyExit(p, c -> true, c -> !exit.equals(c), exit::equals));
        assertNull(UniversalGoalExecution.preferredCanopyExit(p, c -> !exit.below().equals(c), c -> true, exit::equals));
    }

    @Test void noStoppingOnAThinLipOverAnUnboundedDrop() {
        var feet = new BlockPos(-2, 70, -5);
        assertTrue(UniversalGoalExecution.supportedRelay(feet, p -> p.getY() == 67));
        assertFalse(UniversalGoalExecution.supportedRelay(feet, p -> p.equals(feet.below())));
        assertFalse(UniversalGoalExecution.supportedRelay(feet,
                p -> p.getY() == 69 && !p.equals(feet.north().below())));
        assertTrue(UniversalGoalExecution.supportedRelay(feet, p -> p.getY() == 66));
        assertFalse(UniversalGoalExecution.supportedRelay(feet, p -> p.getY() == 65));
    }

    @Test void clearOnlyNaturalLeavesInTheVerifiedLandingColumn() {
        var base = BlockPos.ZERO;
        assertEquals(base.above(), UniversalGoalExecution.nextPrune(base, p -> true, p -> false));
        assertNull(UniversalGoalExecution.nextPrune(base, base::equals, p -> p.equals(base.above())));
        assertEquals(base, UniversalGoalExecution.nextPrune(base, base::equals, p -> true));
    }

    @Test void recenterRequiresLiveFootContactAndSameLevel() {
        var p = BlockPos.ZERO;
        assertTrue(UniversalGoalExecution.edgeRecovery(p,p.east(),true,true));
        assertFalse(UniversalGoalExecution.edgeRecovery(p,p.east(),true,false));
        assertFalse(UniversalGoalExecution.edgeRecovery(p,p.above(),true,true));
        assertFalse(UniversalGoalExecution.edgeRecovery(p,p.east(),false,true));
    }

    @Test void relayMustLoseHeightWithinTheLoadedSearchAndPreferShorterLegs() {
        var start = BlockPos.ZERO;
        assertFalse(UniversalGoalExecution.preferLowerLeaf(start, null, start.west()));
        assertFalse(UniversalGoalExecution.preferLowerLeaf(start, null, start.west(17).below()));
        assertTrue(UniversalGoalExecution.preferLowerLeaf(start, null, start.east(4).below(3)));
        assertTrue(UniversalGoalExecution.preferLowerLeaf(start, start.west(7).below(3), start.east(4).below(3)));
        assertFalse(UniversalGoalExecution.preferLowerLeaf(start, start.west(7).below(4), start.below(3)));
    }

    @Test void descendingFeetOccupyOnlyTheVerifiedCardinalColumn() {
        var top = new BlockPos(-2, 27, -4);
        var landing = top.below().west();
        for (var cell : java.util.List.of(top, landing.above(), landing))
            assertTrue(UniversalGoalExecution.canopyTransitCell(top, landing, cell));
        assertFalse(UniversalGoalExecution.canopyTransitCell(top, landing, landing.north()));
        assertFalse(UniversalGoalExecution.canopyTransitCell(top, landing.below(), top));
        assertFalse(UniversalGoalExecution.canopyTransitCell(top, landing.south(), top));
        assertFalse(UniversalGoalExecution.canopyTransitCell(top, null, top));
    }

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
