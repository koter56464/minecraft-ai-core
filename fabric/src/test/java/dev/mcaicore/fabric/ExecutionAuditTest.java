package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ExecutionAuditTest {
    @Test void previouslyObservedTableSurvivesGatheringOutsideTheScanCube() {
        assertTrue(WorkstationManager.reuseObservedTable(19*19, 1, true, false));
        assertFalse(WorkstationManager.reuseObservedTable(19*19, 1, false, false));
        assertFalse(WorkstationManager.reuseObservedTable(19*19, 1, true, true));
        assertFalse(WorkstationManager.reuseObservedTable(33*33, 1, true, false));
        assertFalse(WorkstationManager.reuseObservedTable(19*19, 15, true, false));
    }

    @Test void reclaimWaitsForContactAndCannotSpinAcrossNewLegIds() {
        assertTrue(UniversalGoalExecution.canRetryTablePickup(0, 0, 0));
        assertFalse(UniversalGoalExecution.canRetryTablePickup(1, 21, 28));
        assertTrue(UniversalGoalExecution.canRetryTablePickup(1, 28, 28));
        assertFalse(UniversalGoalExecution.canRetryTablePickup(2, 100, 38));
    }

    @Test void useCarriedBenchInsteadOfReturningToDistantTableAtSimilarHeight() {
        assertTrue(WorkstationManager.preferCarriedTable(true, 36 * 36));
        assertFalse(WorkstationManager.preferCarriedTable(false, 36 * 36));
        assertFalse(WorkstationManager.preferCarriedTable(true, 9));
    }

    @Test void midWaterFailureUsesOnlyRevalidatedUntriedDryFootprints() {
        var here = BlockPos.ZERO;
        var stale = here.west(6);
        var shore = here.west(14);
        var other = here.east(20);
        var trail = java.util.List.of(other, here, stale, shore);
        var tried = new java.util.HashSet<BlockPos>();
        assertEquals(shore, UniversalGoalExecution.nearestDryFooting(here, trail, tried, p -> !p.equals(stale)));
        tried.add(shore);
        assertEquals(other, UniversalGoalExecution.nearestDryFooting(here, trail, tried, p -> !p.equals(stale)));
        tried.add(other);
        assertNull(UniversalGoalExecution.nearestDryFooting(here, trail, tried, p -> !p.equals(stale)));
    }

    @Test void visibleOreCannotCancelAnExcavationStepBeforeLanding() {
        assertFalse(UniversalGoalExecution.canInterruptForOre(false, false, BlockPos.ZERO));
        assertFalse(UniversalGoalExecution.canInterruptForOre(true, true, BlockPos.ZERO));
        assertFalse(UniversalGoalExecution.canInterruptForOre(false, false, null));
        assertTrue(UniversalGoalExecution.canInterruptForOre(false, true, null));
        assertTrue(UniversalGoalExecution.canInterruptForOre(true, false, null));
    }

    @Test void nearestStanceRequiresHeadroomAndRespectsDryGraphAndLimits() {
        var start = BlockPos.ZERO;
        var step = start.east().above();
        var far = step.east();
        var cells = java.util.Set.of(start, step, far);
        assertEquals(step, PickupTerrain.nearestStance(start, 4, 32, cells::contains,
                p -> true, p -> !p.equals(start)));
        assertNull(PickupTerrain.nearestStance(start, 4, 32, cells::contains,
                p -> !p.equals(start.above(2)), far::equals));
        assertNull(PickupTerrain.nearestStance(start, 4, 32, p -> cells.contains(p) && !p.equals(step),
                p -> true, far::equals));
        assertNull(PickupTerrain.nearestStance(start, 1, 32, cells::contains, p -> true, far::equals));
        assertEquals(start, PickupTerrain.nearestStance(far, 4, 32, cells::contains, p -> true, start::equals));
    }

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

    @Test void firstWoodFarFromHomeDoesNotForceAWalkToADistantCliff() {
        double camp = 20 * 20 + 40 * 40;
        assertTrue(UniversalGoalExecution.allowFieldQuarry(41 * 41, camp, 57));
        assertTrue(UniversalGoalExecution.allowFieldQuarry(Double.POSITIVE_INFINITY, camp, 8));
        assertFalse(UniversalGoalExecution.allowFieldQuarry(20 * 20, camp, 57));
        assertFalse(UniversalGoalExecution.allowFieldQuarry(41 * 41, camp, 7));
        assertFalse(UniversalGoalExecution.allowFieldQuarry(41 * 41, 87 * 87, 57));
    }

    @Test void limitedQuarryScanStartsLocallyAndStillCoversTheSameVolume() {
        var offsets = UniversalGoalExecution.orderedQuarryOffsets();
        assertEquals(317 * 8, offsets.size());
        assertEquals(offsets.size(), new java.util.HashSet<>(offsets).size());
        double last = -1;
        for (var p : offsets) {
            assertTrue(p.getY() >= -6 && p.getY() <= 1);
            assertTrue(p.getX()*p.getX() + p.getZ()*p.getZ() <= 100);
            double distance = p.distSqr(BlockPos.ZERO);
            assertTrue(distance >= last);
            last = distance;
        }
        var slab = offsets.stream().filter(p -> p.getY() == -4).limit(24).toList();
        assertTrue(slab.contains(new BlockPos(0, -4, 0)));
        assertTrue(slab.stream().allMatch(p -> p.distSqr(BlockPos.ZERO) <= 24));
    }

    @Test void tiedOutboundStepTurnsInsteadOfExtendingTheSameTunnel() {
        var target = new BlockPos(0, -50, 0);
        double turn = UniversalGoalExecution.staircaseTieBreak(new BlockPos(1, 0, 1), target, 3);
        double straight = UniversalGoalExecution.staircaseTieBreak(new BlockPos(0, 0, 2), target, 3);
        assertTrue(turn < straight);
        assertTrue(UniversalGoalExecution.staircaseTieBreak(new BlockPos(0, 0, 2), target, 2) < turn);
        assertTrue(UniversalGoalExecution.staircaseTieBreak(new BlockPos(10000, 0, 0), target, 4) < .5);
    }

    @Test void stepBoundsAlignWithHomeRadiusAndNeverBlockInwardReturn() {
        var home = new BlockPos(0, 64, 0);
        var origin = new BlockPos(70, 64, 0);
        // Moving back toward HOME (even > searchRadius+8 from origin) must stay allowed inside ExecutionBounds.
        assertTrue(UniversalGoalExecution.withinStepOrHomeBound(home, origin, new BlockPos(20, 64, 0), 24));
        // Exceeding global HOME ExecutionBounds (96) is always rejected.
        assertFalse(UniversalGoalExecution.withinStepOrHomeBound(home, origin, new BlockPos(97, 64, 0), 24));
        // Outbound excavation stops before the 6-block HOME boundary margin, while inward steps remain allowed.
        var nearEdge = new BlockPos(91, 40, 0);
        assertFalse(UniversalGoalExecution.withinOutboundExcavationMargin(home, nearEdge, new BlockPos(92, 39, 0)));
        assertTrue(UniversalGoalExecution.withinOutboundExcavationMargin(home, nearEdge, new BlockPos(90, 39, 0)));
    }

    @Test void combinedTargetScorePrefersCloserReturnAnchorOnEqualApproach() {
        var home = new BlockPos(0, 64, 0);
        double inward = UniversalGoalExecution.combinedTargetScore(20.0, new BlockPos(15, 60, 0), home);
        double outward = UniversalGoalExecution.combinedTargetScore(20.0, new BlockPos(45, 60, 0), home);
        assertTrue(inward < outward);
    }

    @Test void fourBlockCliffRequiresFlushStanceOrVerifiedMultiStepExitWithoutRaisingFreeFallLimit() {
        assertEquals(3, PickupTerrain.MAX_SAFE_FREE_FALL);
        var origin = new BlockPos(14, -56, -1);
        // Standing floor at Y=-60 (solid bedrock/dirt at Y=-61) on north side -> 4-block sheer drop, matching fast-proof/worker-3 geometry.
        int depth = PickupTerrain.maxAdjacentDropDepth(origin,
                p -> p.getZ() <= -2 && p.getY() >= -60, 6);
        assertEquals(4, depth);
        // Without a verified multi-step exit, breaking from 2+ blocks away must be deferred to a flush stance.
        assertTrue(PickupTerrain.requiresFlushStanceOrVerifiedExit(depth, 4L, false));
        // Flush-adjacent stance (horizDistSq == 1) or verified multi-step exit allows safe breaking.
        assertFalse(PickupTerrain.requiresFlushStanceOrVerifiedExit(depth, 1L, false));
        assertFalse(PickupTerrain.requiresFlushStanceOrVerifiedExit(depth, 4L, true));
        // Drops <= 3 remain within the safe no-damage drop policy.
        assertFalse(PickupTerrain.requiresFlushStanceOrVerifiedExit(3, 4L, false));
    }

    @Test void buildMetadataLoadsRealGitRevisionInsteadOfHardcodedConstant() {
        assertNotEquals("e77ffc5", BuildMetadata.gitRevision());
        assertNotEquals("unknown", BuildMetadata.gitRevision());
        assertNotEquals("unknown", BuildMetadata.gitCommit());
        assertNotEquals("unknown", BuildMetadata.buildHash());
    }

    @Test void failureCausalChainSeparatesFirstRecoveredFailureFromLaterStepAndTerminalCauses() {
        var chain = new dev.mcaicore.autonomy.ExecutionContract.FailureCausalChain();
        chain.recordPrimaryBlocker("PICKUP_NO_CANDIDATE_CELL", "actuator", "oak", 100);
        // Step 1 recovered and completed cleanly -> clearStepBlocker prevents stale pollution.
        chain.clearStepBlocker();
        chain.recordPrimaryBlocker("PICKUP_RETRY_EXHAUSTED", "actuator", "coal", 5846);
        chain.recordTerminal("FRONTIER_EXHAUSTED", "mission", "coal", 5900);
        assertEquals("PICKUP_NO_CANDIDATE_CELL", chain.firstCode());
        assertEquals("PICKUP_RETRY_EXHAUSTED", chain.lastBlockerCode());
        assertEquals("PICKUP_RETRY_EXHAUSTED", chain.primaryCode());
        assertEquals("FRONTIER_EXHAUSTED", chain.terminalCode());
    }

    @Test void surfaceTrailCalibrationPreventsBloatedSurfaceReturnFoodWithoutMaskingUndergroundDepth() {
        // 59m from HOME on surface (climb=4) with bloated 196m wandering trail -> calibrated to ~87m.
        int calibrated = UniversalGoalExecution.calibrateSurfaceTrail(196, 59.0 * 59.0, 4);
        assertTrue(calibrated < 100 && calibrated >= 80);
        // Deep underground (climb=30) keeps full recorded trail for safety.
        assertEquals(196, UniversalGoalExecution.calibrateSurfaceTrail(196, 59.0 * 59.0, 30));
    }

    @Test void distantHomeUnderVisibleCloseThreatPrefersScreenedCoverFirst() {
        // 71 blocks underground below HOME with visible skeleton at 6 blocks (4242424242 failure case) -> seek cover first.
        assertTrue(FabricWorldPort.preferScreenedCoverOverDistantHome(71.0 * 71.0, 71, true, false));
        assertTrue(FabricWorldPort.preferScreenedCoverOverDistantHome(20.0 * 20.0, 18, false, true));
        // Nearby same-level HOME (<= 36 blocks, dy < 12) keeps HOME as primary retreat anchor (GuardMiningRecovery contract).
        assertFalse(FabricWorldPort.preferScreenedCoverOverDistantHome(24.0 * 24.0, 0, true, true));
        assertFalse(FabricWorldPort.preferScreenedCoverOverDistantHome(71.0 * 71.0, 71, false, false));
    }
}
