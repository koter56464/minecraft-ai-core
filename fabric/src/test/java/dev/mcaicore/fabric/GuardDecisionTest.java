package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class GuardDecisionTest {
    @Test void noCommitmentAgainstCrowdsOrAtLowHealth() {
        assertTrue(FabricWorldPort.canFinish(17, 12, 4, true));
        assertFalse(FabricWorldPort.canFinish(6, 8, 4, true));
        assertFalse(FabricWorldPort.canFinish(17, 12, 4, false));
        assertFalse(FabricWorldPort.canFinish(17, 12, 2, true));
    }

    @Test void sealCloseCorridorOnlyBetweenPlayerAndPursuer() {
        var p = net.minecraft.core.BlockPos.ZERO;
        var cells = FabricWorldPort.selectCaveSealCells(p, 2.5, 0, .5, true, 4, b -> true, b -> true);
        assertEquals(java.util.List.of(p.east(), p.east().above()), cells);
    }
}
