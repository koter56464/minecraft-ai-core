package dev.mcaicore.fabric;

import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class GatherDropsTest {
    @Test void onlyDistantChasedWoodWithAnAlternativeMayYieldAndNeverCountsAsATake() {
        var id = UUID.randomUUID();
        queue.mining(block, 0);
        queue.observe(id, center, 1, 0, true);
        var far = block.east(24);
        assertFalse(queue.retireChasedLogs(block.east(3), p -> true, () -> true));
        assertFalse(queue.retireChasedLogs(far, p -> false, () -> true));
        assertFalse(queue.retireChasedLogs(far, p -> true, () -> false));
        assertFalse(queue.pendingDrops.get(id).abandonedUnsafe);
        assertTrue(queue.retireChasedLogs(far, p -> true, () -> true));
        assertTrue(queue.pendingDrops.get(id).abandonedUnsafe);
        assertFalse(queue.retireChasedLogs(far, p -> true, () -> true));
        assertNull(queue.take(UUID.randomUUID(), 1, 1));
        assertEquals(new GatherDrops.Receipt(block, 1), queue.take(id, 1, 1));
        assertNull(queue.take(id, 1, 1));
    }

    @Test void neverAbandonAnOwnedRecoveryLandingForAnotherTree() {
        var id = UUID.randomUUID();
        queue.mining(block, 0);
        queue.observe(id, center, 1, 0, true);
        queue.pendingDrops.get(id).recoveringAt(block.below());
        assertFalse(queue.retireChasedLogs(block.east(24), p -> true, () -> true));
        assertTrue(queue.reservedForPickup(block.below()));
    }
    @Test void visibleRetiredDropKeepsItsOwnTakeLinkWithoutRevivingExpiredEvidence() {
        var id = UUID.randomUUID();
        queue.mining(block, 0);
        queue.observe(id, center, 1, 0, true);
        queue.abandon(queue.pendingDrops.get(id), block);
        long until = 160;
        for (long tick = 1; tick <= 195; tick++)
            until = UniversalGoalExecution.extendVisibleEvidence(until, tick);
        assertTrue(until > 195);
        assertEquals(160, UniversalGoalExecution.extendVisibleEvidence(160, 195));
        assertNull(queue.take(UUID.randomUUID(), 1, 1));
        assertEquals(new GatherDrops.Receipt(block, 1), queue.take(id, 1, 1));
        assertNull(queue.take(id, 1, 1));
    }

    @Test void loopBlacklistCanRetireOnlyAnUncommittedStalledDrop() {
        var pending = new GatherDrops.Pending(BlockPos.ZERO, 0, 0);
        assertFalse(pending.blockedAfterStall("NO_SAFE_GOAL", false));
        assertTrue(pending.recordLocalFailure("STALLED", 80));
        assertTrue(pending.blockedAfterStall("NO_SAFE_GOAL", false));
        assertFalse(pending.blockedAfterStall("PROTECTED", false));
        assertFalse(pending.blockedAfterStall("NO_SAFE_GOAL", true));
        pending.resetRouteFailures();
        assertFalse(pending.blockedAfterStall("NO_SAFE_GOAL", false));
    }

    @Test void strandedPickupMayYieldToShoreOnlyAfterARealStallWithoutPendingContact() {
        var pending = new GatherDrops.Pending(BlockPos.ZERO, 0, 0);
        var water = new WaterTransit();
        for (int tick = 0; tick <= 80; tick++) water.sample(tick, true, .5, 0, .5);
        assertFalse(pending.canRetireWetApproach(true, false, false));
        assertTrue(pending.recordLocalFailure("STALLED", 80));
        assertFalse(pending.canRetireWetApproach(false, false, false));
        assertFalse(pending.canRetireWetApproach(true, true, false));
        assertFalse(pending.canRetireWetApproach(true, false, true));
        assertTrue(pending.canRetireWetApproach(true, false, false) && water.needsShore(80));
        pending.resetRouteFailures();
        assertFalse(pending.canRetireWetApproach(true, false, false));
    }

    @Test void unsafePocketBlocksNewCutsButPreservesSeparateTargetsAndPendingReceipts() {
        var id = UUID.randomUUID();
        queue.mining(block, 0);
        queue.observe(id, center, 1, 0, true);
        var landing = block.east(3).below(4);
        queue.abandon(queue.pendingDrops.get(id), landing);
        queue.clearInterval(); // guard preemption must not invite another break here
        assertTrue(queue.nearUnsafeDrop(block.north().below()));
        assertTrue(queue.nearUnsafeDrop(landing.east().above()));
        assertFalse(queue.nearUnsafeDrop(block.west(4)));
        assertFalse(queue.nearUnsafeDrop(block.above(4)));
        assertEquals(new GatherDrops.Receipt(block, 1), queue.take(id, 1, 1));
        assertTrue(queue.nearUnsafeDrop(block));
        queue.clear();
        assertFalse(queue.nearUnsafeDrop(block));
    }

    @Test void aLostBatchIsOneFailureAndLeavesTheReplacementBudgetIntact() {
        for (int i = 0; i < 3; i++) queue.mining(block.east(i), i);
        for (int i = 0; i < 3; i++) {
            var origin = block.east(i);
            queue.abandon(new GatherDrops.Pending(origin, 0, i), origin.below(4));
        }
        assertTrue(queue.hasUnsafeDrops());
        assertFalse(queue.replacementsExhausted());
        queue.mining(block.west(8), 10);
        queue.abandon(new GatherDrops.Pending(block.west(8), 0, 10), block.west(8).below(4));
        assertFalse(queue.replacementsExhausted());
        queue.mining(block.west(16), 20);
        queue.abandon(new GatherDrops.Pending(block.west(16), 0, 20), block.west(16).below(4));
        assertTrue(queue.replacementsExhausted());
    }

    @Test void boundFailedCollectionsAcrossPausesUntilStepReset() {
        for (int i = 0; i < 3; i++) {
            var origin = block.east(i * 6);
            queue.mining(origin, i);
            var pending = new GatherDrops.Pending(origin, 0, i);
            queue.abandon(pending, origin.below(4));
            queue.abandon(pending, origin.below(4));
            assertEquals(i == 2, queue.replacementsExhausted());
        }
        queue.clearInterval();
        assertTrue(queue.replacementsExhausted());
        queue.clear();
        assertFalse(queue.replacementsExhausted());
    }

    @Test void partialTakeConsumesForeignBaselineOnlyOnce() {
        var id = UUID.randomUUID();
        queue.beforeBreak(id, 4);
        queue.observe(id, center, 7, 0, true);
        queue.mining(block, 1);
        queue.observe(id, center, 7, 1, false);
        assertNull(queue.take(id, 7, 3));
        assertEquals(new GatherDrops.Receipt(block, 3), queue.take(id, 4, 4));
    }

    private final GatherDrops queue = new GatherDrops();
    private final BlockPos block = new BlockPos(-5, 40, 2);
    private final Vec3 center = Vec3.atCenterOf(block);

    @Test
    void acceptsDisplacementInsideTimeAndSpaceWindowOnly() {
        queue.mining(block, 20);
        for (var delta : new Vec3[]{new Vec3(1.75, -2.5, 0), new Vec3(-1, 1.5, 1)}) {
            UUID id = UUID.randomUUID();
            queue.observe(id, center.add(delta), 1, 28, true);
            assertEquals(new GatherDrops.Receipt(block, 1), queue.take(id, 1, 9));
            assertNull(queue.take(id, 1, 1));
        }
        queue.observe(UUID.randomUUID(), center.add(1.3, 0, 1.3), 1, 21, true);
        queue.observe(UUID.randomUUID(), center.add(0, -2.51, 0), 1, 21, true);
        queue.observe(UUID.randomUUID(), center.add(0, 1.51, 0), 1, 21, true);
        queue.observe(UUID.randomUUID(), center, 1, 29, true);
        queue.observe(UUID.randomUUID(), center, 1, 19, true);
        queue.observe(UUID.randomUUID(), center, 1, 21, false);
        assertTrue(queue.pendingDrops.isEmpty());
    }

    @Test
    void mergedStackOnlyCreditsGrowthAndClearingRejectsLateTakes() {
        var id = UUID.randomUUID();
        queue.beforeBreak(id, 4);
        queue.mining(block, 1);
        queue.observe(id, center, 4, 2, false);
        assertNull(queue.take(id, 4, 4));
        queue.observe(id, center, 6, 3, false);
        assertEquals(new GatherDrops.Receipt(block, 2), queue.take(id, 6, 6));
        queue.observe(id, center, 6, 4, true);
        assertNull(queue.take(id, 6, 6));
        var second = UUID.randomUUID();
        queue.observe(second, center, 1, 4, true);
        queue.clear();
        assertNull(queue.take(second, 1, 1));
    }

    @Test
    void keepsIndependentAttemptsAndRejectsEquidistantOrigins() {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        queue.mining(block, 1);
        queue.observe(first, center, 1, 1, true);
        queue.pendingDrops.get(first).abandonedUnsafe = true;
        queue.mining(block.east(2), 2);
        queue.observe(second, center.add(1.8, 0, 0), 1, 2, true);
        queue.observe(UUID.randomUUID(), center.add(1, 0, 0), 1, 2, true);
        assertEquals(2, queue.pendingDrops.size());
        assertFalse(queue.pendingDrops.get(second).abandonedUnsafe);
        assertEquals(block.east(2), queue.take(second, 1, 1).origin());
        assertEquals(block, queue.take(first, 1, 1).origin());
    }

    @Test
    void missedContactsPermitBoundedReplacementOnlyAfterSettleAndBeforeAnyRecovery() {
        var pending = new GatherDrops.Pending(block, 0, 0);
        pending.recordLocalFailure("STOPPED_WITHOUT_VERIFIED_ARRIVAL", 0);
        assertFalse(pending.missedContactTwice(10));
        pending.recordLocalFailure("STOPPED_WITHOUT_VERIFIED_ARRIVAL", 10);
        assertFalse(pending.missedContactTwice(17));
        assertTrue(pending.missedContactTwice(18));
        assertFalse(pending.abandonedUnsafe);
        pending.recoveringAt(block);
        assertFalse(pending.missedContactTwice(19));
        pending.waitingForContact(block, 20);
        assertFalse(pending.missedContactTwice(30));
    }

    @Test
    void stoppedPickupWaitsWithoutRefundingRetriesOrDeclaringTheDropLost() {
        var pending = new GatherDrops.Pending(block, 0, 0);
        pending.retargets = 2;
        for (long tick : new long[]{10, 20}) {
            assertTrue(pending.recordLocalFailure("STOPPED_WITHOUT_VERIFIED_ARRIVAL", tick));
            assertTrue(pending.waitingForContact(block, tick + 7));
            assertFalse(pending.waitingForContact(block, tick + 8));
        }
        assertEquals(2, pending.attempts);
        assertEquals(2, pending.retargets);
        assertFalse(pending.exhaustedLocalPath());
        assertFalse(pending.abandonedUnsafe);
        assertFalse(pending.recordLocalFailure("TOKEN_OR_EPOCH_INVALIDATED", 30));
        assertFalse(pending.waitingForContact(block, 30));
    }

    @Test
    void recoveryRequiresTheActualLandingAndNeverResetsTheRetargetCap() {
        var pending = new GatherDrops.Pending(block, 0, 0);
        pending.retargets = 2;
        pending.recordLocalFailure("STOPPED_WITHOUT_VERIFIED_ARRIVAL", 0);
        pending.recordLocalFailure("STOPPED_WITHOUT_VERIFIED_ARRIVAL", 0);
        pending.recoveringAt(block.east());
        assertFalse(pending.waitingForContact(block, 10));
        assertEquals(2, pending.attempts);
        assertTrue(pending.waitingForContact(block.east(), 11));
        assertTrue(pending.waitingForContact(block.east(), 15));
        assertFalse(pending.waitingForContact(block.east(), 16));
        assertEquals(0, pending.attempts);
        assertEquals(2, pending.retargets);
        assertEquals(1, pending.excavations);
        pending.recordLocalFailure("CALC_FAILED", 0);
        assertFalse(pending.waitingForContact(block.east(), 17));
        assertEquals(1, pending.attempts);
    }

    @Test
    void onlyRepeatedLocalFailureOfThisDropEndingInCalcFailureCanReleaseItsRoute() {
        var first = new GatherDrops.Pending(block, 0, 0);
        var second = new GatherDrops.Pending(block.east(), 0, 0);
        assertTrue(first.recordLocalFailure("STOPPED_WITHOUT_VERIFIED_ARRIVAL", 0));
        assertFalse(first.exhaustedLocalPath());
        assertTrue(first.recordLocalFailure("CALC_FAILED", 0));
        assertTrue(first.exhaustedLocalPath());
        assertFalse(second.exhaustedLocalPath());
        assertTrue(second.recordLocalFailure("CALC_FAILED", 0));
        assertTrue(second.recordLocalFailure("STALLED", 0));
        assertFalse(second.exhaustedLocalPath());
        for (String code : new String[]{"PLAYER_OUTSIDE_TRAVEL_BOUNDS", "PATH_OUTSIDE_TRAVEL_BOUNDS",
                "GOAL_IN_PROTECTED_AREA", "PATH_IN_PROTECTED_AREA", "TOKEN_OR_EPOCH_INVALIDATED",
                "NO_PICKUP_EXIT", "NO_SAFE_GOAL", "FOREIGN_GOAL_DETECTED", "BARITONE_CANCELED", null}) {
            assertFalse(first.recordLocalFailure(code, 0));
            assertFalse(first.exhaustedLocalPath());
            assertEquals(2, first.attempts);
        }
        first.resetRouteFailures();
        assertEquals(0, first.attempts);
        assertFalse(first.exhaustedLocalPath());
    }

    @Test
    void vanillaTraversalRequiresConnectedStepsAndClearHeadroom() {
        var home = block.east(2).above(2);
        var stair = block.east().above();
        assertFalse(PickupTerrain.hasExit(block, home, Set.of(block, home)::contains, p -> true));
        var cells = Set.of(block, stair, home);
        assertFalse(PickupTerrain.hasExit(block, home, cells::contains, p -> !p.equals(block.above(2))));
        assertTrue(PickupTerrain.hasExit(block, home, cells::contains, p -> true));
    }

    @Test
    void visibleOreCannotPreemptTheReservedPickupLanding() {
        var drops = new GatherDrops();
        var pending = new GatherDrops.Pending(block, 0, 0);
        drops.pendingDrops.put(java.util.UUID.randomUUID(), pending);
        pending.recordLocalFailure("STOPPED_WITHOUT_VERIFIED_ARRIVAL", 0);
        pending.recordLocalFailure("STOPPED_WITHOUT_VERIFIED_ARRIVAL", 10);
        pending.recoveringAt(block.east());
        assertTrue(drops.reservedForPickup(block.east()));
        assertFalse(drops.reservedForPickup(block));
        assertFalse(pending.waitingForContact(block, 25));
        assertEquals(2, pending.attempts);
        assertTrue(drops.reservedForPickup(block.east()));
        assertTrue(pending.waitingForContact(block.east(), 26));
        assertFalse(drops.reservedForPickup(block.east()));
        assertEquals(0, pending.attempts);
        assertEquals(1, pending.excavations);
    }
}
