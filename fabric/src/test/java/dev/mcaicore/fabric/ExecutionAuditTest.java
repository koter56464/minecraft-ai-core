package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ExecutionAuditTest {
    @Test void changingGeometryCannotRenewTheObservationWindow() {
        var pending = new GatherDrops.Pending(BlockPos.ZERO, 0, 0);
        assertTrue(pending.reobserveGeometry(5));
        assertFalse(pending.reobserveGeometry(5 + GatherDrops.SPAWN_GRACE));
        pending.resetRouteFailures();
        assertFalse(pending.reobserveGeometry(200));
    }

    @Test void clearedBehaviorNeedsIndependentOwnershipWhileDriving() {
        assertTrue(NativeBaritoneNavigator.foreignGoal(false, false, false, false, false));
        assertFalse(NativeBaritoneNavigator.foreignGoal(false, false, false, false, true));
        assertFalse(NativeBaritoneNavigator.foreignGoal(false, false, true, true, false));
        assertTrue(NativeBaritoneNavigator.foreignGoal(true, false, true, true, false));
        assertTrue(NativeBaritoneNavigator.foreignGoal(true, true, true, false, true));
    }

    @Test void remoteReuseRequiresPermissionOwnershipAndNoCarriedReplacement() {
        assertTrue(WorkstationManager.considerVerifiedTable(75, false, true, true));
        assertFalse(WorkstationManager.considerVerifiedTable(75, true, true, true));
        assertFalse(WorkstationManager.considerVerifiedTable(75, false, false, true));
        assertFalse(WorkstationManager.considerVerifiedTable(75, false, true, false));
        assertFalse(WorkstationManager.considerVerifiedTable(1, false, true, false));
        assertTrue(WorkstationManager.considerVerifiedTable(1, true, false, true));
    }

    @Test void tiedOutboundStepTurnsInsteadOfExtendingTheSameTunnel() {
        var target = new BlockPos(0, -50, 0);
        double turn = UniversalGoalExecution.staircaseTieBreak(new BlockPos(1, 0, 1), target, 3);
        double straight = UniversalGoalExecution.staircaseTieBreak(new BlockPos(0, 0, 2), target, 3);
        assertTrue(turn < straight);
        assertTrue(UniversalGoalExecution.staircaseTieBreak(new BlockPos(0, 0, 2), target, 2) < turn);
        assertTrue(UniversalGoalExecution.staircaseTieBreak(new BlockPos(10000, 0, 0), target, 4) < .5);
    }
}
