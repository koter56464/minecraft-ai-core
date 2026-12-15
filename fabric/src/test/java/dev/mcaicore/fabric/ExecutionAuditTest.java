package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ExecutionAuditTest {
    @Test void tiedOutboundStepTurnsInsteadOfExtendingTheSameTunnel() {
        var target = new BlockPos(0, -50, 0);
        double turn = UniversalGoalExecution.staircaseTieBreak(new BlockPos(1, 0, 1), target, 3);
        double straight = UniversalGoalExecution.staircaseTieBreak(new BlockPos(0, 0, 2), target, 3);
        assertTrue(turn < straight);
        assertTrue(UniversalGoalExecution.staircaseTieBreak(new BlockPos(0, 0, 2), target, 2) < turn);
        assertTrue(UniversalGoalExecution.staircaseTieBreak(new BlockPos(10000, 0, 0), target, 4) < .5);
    }
}
