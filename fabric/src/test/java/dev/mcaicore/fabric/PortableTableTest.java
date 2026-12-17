package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.ItemRecipe.ToolTier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class PortableTableTest {
    @Test void previousContactIsOnlyAnApproachToTheSameOwnedTableFromASafeCell() {
        var table = net.minecraft.core.BlockPos.ZERO;
        var contact = new UniversalGoalExecution.TableContact(table, table.east());
        assertTrue(contact.applicable(table, table.west(), true, table.east()::equals));
        assertFalse(contact.applicable(table, table.west(), true, p -> false));
        assertFalse(contact.applicable(table, table.west(), false, p -> true));
        assertFalse(contact.applicable(table.north(), table.west(), true, p -> true));
        assertFalse(contact.applicable(table, table.east(), true, p -> true));
    }

    @Test void stationsNeverBlockTheOnlyWayOutOfANarrowGallery() {
        var site = net.minecraft.core.BlockPos.ZERO;
        var floors = java.util.Set.of(site.below());
        assertTrue(WorkstationManager.blocksPassage(site, floors, p -> p.getZ() == 0));
        assertTrue(WorkstationManager.blocksPassage(site.above(), floors, p -> false));
        assertFalse(WorkstationManager.blocksPassage(site, floors, p -> true));
        assertFalse(WorkstationManager.blocksPassage(site.north(), floors, p -> false));
    }

    @Test void packBeforeLongStoneSearchButNeverDisplaceInventoryOrTakeDuplicates() {
        assertTrue(UniversalGoalExecution.packTable(ToolTier.WOOD, 32, false, 0, true));
        assertTrue(UniversalGoalExecution.packTable(ToolTier.STONE, 12, true, 0, true));
        assertFalse(UniversalGoalExecution.packTable(ToolTier.NONE, 48, false, 0, true));
        assertFalse(UniversalGoalExecution.packTable(ToolTier.WOOD, 16, false, 0, true));
        assertFalse(UniversalGoalExecution.packTable(ToolTier.IRON, 48, true, 1, true));
        assertFalse(UniversalGoalExecution.packTable(ToolTier.IRON, 48, true, 0, false));
    }
}
