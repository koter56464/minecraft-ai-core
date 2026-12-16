package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ReturnApproachTest {
    @Test void reconnectsOnlyToLoadedHigherStairsAndIgnoresOldDistantBranches() {
        var feet = BlockPos.ZERO;
        var higher = feet.above(4).east(3);
        var history = List.of(feet.below(), feet.above(), feet.above(2), higher, feet.above(30));
        assertEquals(higher, UniversalGoalExecution.reconnectStair(feet, history, p -> !p.equals(feet.above(2))));
        assertNull(UniversalGoalExecution.reconnectStair(feet, history, p -> false));
    }

    @Test void reserveLedgeSupportWithinTheActualHomeProbe() {
        var column = BlockPos.ZERO;
        assertEquals(column.below(3), UniversalGoalExecution.reserveSupport(column, p -> true));
        assertEquals(column.below(2), UniversalGoalExecution.reserveSupport(column, column.below(2)::equals));
        assertNull(UniversalGoalExecution.reserveSupport(column, column.below(4)::equals));
    }
}
