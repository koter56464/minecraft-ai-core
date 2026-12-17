package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ScaffoldSpendTest {
    @Test void requireOneUnitDebitAndMatchingPlacedBlockAfterPrediction() {
        var spend = new UniversalGoalExecution.ScaffoldSpend(BlockPos.ZERO, 3, 10);
        assertFalse(spend.settled(11, 2, true));
        assertFalse(spend.settled(13, 3, true));
        assertFalse(spend.settled(13, 1, true));
        assertFalse(spend.settled(13, 2, false));
        assertTrue(spend.settled(13, 2, true));
    }
}
