package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ReturnApproachTest {
    @Test void preferUsefulStairsOverDiggingButAvoidLongLevelDetours() {
        var feet = new BlockPos(0,40,0);
        var home = new BlockPos(12,65,0);
        assertTrue(UniversalGoalExecution.linkSaving(feet, home, new BlockPos(3,43,0)) > 0);
        assertTrue(UniversalGoalExecution.linkSaving(feet, home, new BlockPos(-11,41,0)) < 0);
        assertTrue(UniversalGoalExecution.linkSaving(feet, home, new BlockPos(1,39,0)) < 0);
    }
    @Test void longAscentCreditsOnlyNewDryLandings() {
        var budget = new UniversalGoalExecution.AscentBudget();
        budget.observe(39, true);
        for (int y = 40; y <= 63; y++) {
            budget.attempts++;
            budget.observe(y, true);
        }
        assertEquals(0, budget.attempts);
        assertTrue(UniversalGoalExecution.canResumeAscent(23, budget.attempts, true, false));
        for (int i = 0; i < 24; i++) {
            budget.attempts++;
            budget.observe(64, false);
            budget.observe(62, true);
            budget.observe(63, true);
        }
        assertFalse(UniversalGoalExecution.canResumeAscent(23, budget.attempts, true, false));
        budget.observe(64, true);
        assertEquals(23, budget.attempts);
        budget.reset();
        budget.observe(-40, true);
        budget.attempts++;
        budget.observe(-39, true);
        assertEquals(0, budget.attempts);
    }

    @Test void exhaustedTrailSelectsOnlyUntriedCloserLoadedRelayWithoutClaimingHome() {
        var feet = BlockPos.ZERO;
        var home = feet.north(12);
        var relay = feet.north(4);
        var tried = java.util.Set.of(feet.north(6));
        assertEquals(relay, UniversalGoalExecution.returnRelay(feet, home, tried,
                p -> p.getY() == 0 && p.getX() == 0));
        assertNull(UniversalGoalExecution.returnRelay(feet, home, tried, p -> p.getZ() >= 0));
        assertNull(UniversalGoalExecution.returnRelay(feet, home, tried, p -> false));
    }

    @Test
    void failedRouteAcrossLastTwoLevelsRetainsTheBoundedStairFallback() {
        for (int rise : new int[]{2, 1}) {
            assertTrue(UniversalGoalExecution.canResumeAscent(rise, 9, true, false));
            assertFalse(UniversalGoalExecution.canResumeAscent(rise, 24, true, true));
            assertFalse(UniversalGoalExecution.canResumeAscent(rise, 0, false, false));
        }
        assertFalse(UniversalGoalExecution.canResumeAscent(0, 0, true, true));
        assertFalse(UniversalGoalExecution.canResumeAscent(-2, 1, true, true));
    }

    @Test
    void shortFinalAscentRestoresNavigationOnlyAfterAGenuineRise() {
        assertTrue(UniversalGoalExecution.ascentReopensHomeRoute(0, 2, 4));
        assertTrue(UniversalGoalExecution.ascentReopensHomeRoute(0, 1, 3));
        assertFalse(UniversalGoalExecution.ascentReopensHomeRoute(0, 0, 3));
        assertFalse(UniversalGoalExecution.ascentReopensHomeRoute(0, 2, 5));
        assertTrue(UniversalGoalExecution.ascentReopensHomeRoute(0, 3, 10));
    }

    @Test void partialDirectReturnNeverSendsUsBackDownTheAlreadyClimbedStair() {
        var path = new java.util.ArrayDeque<>(List.of(BlockPos.ZERO, BlockPos.ZERO.below(10),
                BlockPos.ZERO.below(20), BlockPos.ZERO.below(30)));
        UniversalGoalExecution.discardRetracedTail(BlockPos.ZERO.below(12), path);
        assertEquals(List.of(BlockPos.ZERO), List.copyOf(path));
        UniversalGoalExecution.discardRetracedTail(BlockPos.ZERO.east(8), path);
        assertEquals(1, path.size());
        var home = BlockPos.ZERO;
        var player = home.below(16);
        assertFalse(UniversalGoalExecution.retraceAllowed(home, player, player.below(41)));
        assertFalse(UniversalGoalExecution.retraceAllowed(home, player, player.below(4)));
        assertTrue(UniversalGoalExecution.retraceAllowed(home, player, player.below(3)));
        assertTrue(UniversalGoalExecution.retraceAllowed(home, player, player.above(8)));
    }

    @Test void resumingAfterRetreatReusesASafeStepAboveTheThreatInsteadOfTheOldFace() {
        var face = BlockPos.ZERO;
        var now = face.above(40);
        var safe = face.above(12).west(10);
        var history = List.of(face, face.above(9), face.above(11), safe, now);
        assertEquals(safe, UniversalGoalExecution.stagingStep(now, face, history, safe::equals));
        assertNull(UniversalGoalExecution.stagingStep(now, face, history, p -> false));
        assertNull(UniversalGoalExecution.stagingStep(face.above(5), face, history, p -> true));
    }

    @Test void stagingCanUseHigherVerifiedStairsIfTheLowerFlightIsNowUnsafe() {
        var face = BlockPos.ZERO;
        var now = face.above(74);
        var safe = face.above(28).west(6);
        var history = List.of(face.above(12), face.above(19), safe, now.below(3));
        assertEquals(safe, UniversalGoalExecution.stagingStep(now, face, history, safe::equals));
        assertNull(UniversalGoalExecution.stagingStep(now, face, history, p -> p.equals(now.below(3))));
        assertNull(UniversalGoalExecution.stagingStep(now, face, List.of(safe.east(40)), p -> true));
        var probes = new java.util.concurrent.atomic.AtomicInteger();
        assertNull(UniversalGoalExecution.stagingStep(now, face,
                java.util.Collections.nCopies(100, face.above(13)), p -> probes.incrementAndGet() > 24));
        assertEquals(24, probes.get());
    }

    @Test void trappedWorksiteCanAscendOnlyOnSiteExhaustionAndWithinBound() {
        String denied = "NO_SAFE_PLACEMENT_CELL:minecraft:furnace";
        assertTrue(UniversalGoalExecution.canLeaveWorksite(denied, 4, 0));
        assertTrue(UniversalGoalExecution.canLeaveWorksite("NO_SAFE_PLACEMENT_CELL:minecraft:crafting_table", 1, 3));
        assertFalse(UniversalGoalExecution.canLeaveWorksite(denied, 0, 0));
        assertFalse(UniversalGoalExecution.canLeaveWorksite(denied, 3, 4));
        assertFalse(UniversalGoalExecution.canLeaveWorksite("WORKSTATION_PLACE_FAILED", 3, 0));
        assertFalse(UniversalGoalExecution.canLeaveWorksite(null, 3, 0));
    }

    @Test void reconnectsOnlyToLoadedHigherStairsAndIgnoresOldDistantBranches() {
        var feet = BlockPos.ZERO;
        var higher = feet.above(4).east(3);
        var history = List.of(feet.below(), feet.above(), feet.above(2), higher, feet.above(30));
        assertEquals(higher, UniversalGoalExecution.reconnectStair(feet, history, p -> !p.equals(feet.above(2))));
        assertNull(UniversalGoalExecution.reconnectStair(feet, history, p -> false));
    }

    @Test void reserveLedgeSupportWithinTheActualHomeProbe() {
        var column = BlockPos.ZERO;
        assertEquals(column.below(3), UniversalGoalExecution.reserveSupport(column, p -> true));
        assertEquals(column.below(2), UniversalGoalExecution.reserveSupport(column, column.below(2)::equals));
        assertNull(UniversalGoalExecution.reserveSupport(column, column.below(4)::equals));
    }
}
