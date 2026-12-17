package dev.mcaicore.fabric;

import java.util.Map;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DepotGrantTest {
    @Test void onlyExplicitItemsWithinTheRemainingCap() {
        var grant = new ExpeditionOrder.Depot(BlockPos.ZERO, "tools", Map.of("minecraft:diamond", 1), 0);
        assertTrue(grant.permits("minecraft:diamond", 1, 0));
        assertFalse(grant.permits("minecraft:diamond", 2, 0));
        assertFalse(grant.permits("minecraft:diamond", 1, 1));
        assertFalse(grant.permits("minecraft:dirt", 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ExpeditionOrder.Depot(
                BlockPos.ZERO, "Chest", Map.of("minecraft:diamond", 1), 0));
    }
}
