package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class GuardPlacementTest {
    @Test void bothSidesOfBoundaryMustAllowTheClick() {
        var target = net.minecraft.core.BlockPos.ZERO;
        var support = target.below();
        assertTrue(FabricWorldPort.permittedClick(target, support, p -> false));
        assertFalse(FabricWorldPort.permittedClick(target, support, support::equals));
        assertFalse(FabricWorldPort.permittedClick(target, support, target::equals));
        assertFalse(FabricWorldPort.permittedClick(target, support, null));
        assertFalse(FabricWorldPort.permittedClick(target, support.below(), p -> false));
    }
}
