package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.ItemRecipe.ToolTier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class PortableTableTest {
    @Test void packBeforeLongStoneSearchButNeverDisplaceInventoryOrTakeDuplicates() {
        assertTrue(UniversalGoalExecution.packTable(ToolTier.WOOD, 32, false, 0, true));
        assertTrue(UniversalGoalExecution.packTable(ToolTier.STONE, 12, true, 0, true));
        assertFalse(UniversalGoalExecution.packTable(ToolTier.NONE, 48, false, 0, true));
        assertFalse(UniversalGoalExecution.packTable(ToolTier.WOOD, 16, false, 0, true));
        assertFalse(UniversalGoalExecution.packTable(ToolTier.IRON, 48, true, 1, true));
        assertFalse(UniversalGoalExecution.packTable(ToolTier.IRON, 48, true, 0, false));
    }
}
