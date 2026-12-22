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

    @Test void dangerousSharedFirstStepAndEscapeSectorMatch() {
        var mob = new dev.mcaicore.autonomy.HostileThreatPolicy.HostileObservation(
                "minecraft:zombie", 9.0, false, false, true, 7, 3.5, 0.0, 0.5, false, 0);
        // Stepping east toward the zombie approaches it; stepping west moves away.
        assertTrue(FabricWorldPort.stepApproachesThreat(new net.minecraft.core.BlockPos(1, 0, 0), java.util.List.of(mob)));
        assertFalse(FabricWorldPort.stepApproachesThreat(new net.minecraft.core.BlockPos(-1, 0, 0), java.util.List.of(mob)));
        int east = FabricWorldPort.headingSector(10, 0);
        int ne = FabricWorldPort.headingSector(10, 10);
        int west = FabricWorldPort.headingSector(-10, 0);
        assertTrue(FabricWorldPort.sectorMatches(east, east, false));
        assertFalse(FabricWorldPort.sectorMatches(ne, east, false));
        assertTrue(FabricWorldPort.sectorMatches(ne, east, true));
        assertFalse(FabricWorldPort.sectorMatches(west, east, true));
    }
}
