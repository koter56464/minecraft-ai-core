package dev.mcaicore.fabric;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcaicore.autonomy.ApproachAttemptMemory;
import dev.mcaicore.autonomy.ApproachAttemptMemory.Cell;
import dev.mcaicore.autonomy.ApproachAttemptMemory.RetryReason;
import java.util.Set;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

final class ApproachAttemptMemoryFabricTest {

    @Test
    void doesNotRetrySameTargetWithoutNewEvidenceAfterCooldownTime() {
        var mem = new ApproachAttemptMemory();
        Cell target = new Cell(21, 65, 43);
        Cell origin = new Cell(0, 145, 0);
        mem.recordFailure(target, origin, 100L, 1, false, Set.of(new Cell(20, 65, 43)), 100L);

        // Moving inside the same elevated enclosed platform (36 blocks laterally, still Y=145)
        // keeps a narrow 3D angle and must NOT reopen the failed target.
        Cell shiftedOnPlatform = new Cell(36, 145, 4);
        assertEquals(RetryReason.NONE,
                mem.evaluateRetry(target, shiftedOnPlatform, 100L, 1, true, Set.of(), 1300L));
        assertTrue(mem.isNearFailedCluster(new Cell(21, 64, 43), shiftedOnPlatform, 4, 4));
    }

    @Test
    void retriesImmediatelyWhenGeometryRevisionChanges() {
        var mem = new ApproachAttemptMemory();
        Cell target = new Cell(12, 64, 0);
        Cell origin = new Cell(0, 64, 0);
        mem.recordFailure(target, origin, 55L, 1, false, Set.of(new Cell(11, 64, 0)), 10L);

        assertEquals(RetryReason.NONE,
                mem.evaluateRetry(target, origin, 55L, 1, true, Set.of(), 500L));
        // Passage opens -> revision changes.
        assertEquals(RetryReason.GEOMETRY_CHANGED,
                mem.evaluateRetry(target, origin, 56L, 1, true, Set.of(), 12L));
    }

    @Test
    void retriesWhenPlayerMovesToOppositeSideOrCloserVerticalBand() {
        var mem = new ApproachAttemptMemory();
        Cell target = new Cell(10, 64, 0);
        Cell front = new Cell(0, 64, 0);
        mem.recordFailure(target, front, 7L, 1, false, Set.of(new Cell(9, 64, 0)), 10L);

        Cell back = new Cell(20, 64, 0);
        assertEquals(RetryReason.NEW_APPROACH_SIDE,
                mem.evaluateRetry(target, back, 7L, 1, true, Set.of(new Cell(11, 64, 0)), 25L));
        assertEquals(RetryReason.NONE,
                mem.evaluateRetry(target, back, 7L, 1, true, Set.of(new Cell(9, 64, 0)), 25L));
        assertFalse(mem.isNearFailedCluster(new Cell(10, 65, 0), back, 4, 4));

        Cell underground = new Cell(21, 65, 43);
        mem.recordFailure(underground, new Cell(0, 145, 0), 9L, 1, false, Set.of(), 20L);
        assertEquals(RetryReason.NEW_APPROACH_SIDE,
                mem.evaluateRetry(underground, new Cell(0, 140, 0), 9L, 1, true, Set.of(), 30L));
    }

    @Test
    void retriesWhenNewToolCapabilityAppears() {
        var mem = new ApproachAttemptMemory();
        Cell target = new Cell(5, 30, 5);
        Cell origin = new Cell(0, 30, 0);
        mem.recordFailure(target, origin, 42L, 0b001, false, Set.of(), 10L);

        assertEquals(RetryReason.NONE,
                mem.evaluateRetry(target, origin, 42L, 0b001, true, Set.of(), 100L));
        assertEquals(RetryReason.CAPABILITY_CHANGED,
                mem.evaluateRetry(target, origin, 42L, 0b011, true, Set.of(), 100L));
    }

    @Test
    void forbiddenTargetStaysDeferredUntilPermitted() {
        var mem = new ApproachAttemptMemory();
        Cell target = new Cell(8, 64, 8);
        Cell origin = new Cell(0, 64, 0);
        mem.recordFailure(target, origin, 1L, 1, true, Set.of(), 10L);

        assertEquals(RetryReason.NONE,
                mem.evaluateRetry(target, new Cell(16, 64, 8), 2L, 0b111, false, Set.of(), 500L));
        assertEquals(RetryReason.PERMISSION_CHANGED,
                mem.evaluateRetry(target, origin, 1L, 1, true, Set.of(), 20L));
    }

    @Test
    void doesNotPolluteDistantReachableClusterAndRespectsCapacityAndClear() {
        var mem = new ApproachAttemptMemory(3);
        Cell origin = new Cell(0, 64, 0);
        mem.recordFailure(new Cell(10, 64, 0), origin, 1L, 1, false, Set.of(), 1L);
        assertFalse(mem.isNearFailedCluster(new Cell(25, 64, 0), origin, 4, 4));
        assertTrue(mem.isNearFailedCluster(new Cell(12, 65, 2), origin, 4, 4));

        mem.recordFailure(new Cell(20, 64, 0), origin, 1L, 1, false, Set.of(), 2L);
        mem.recordFailure(new Cell(30, 64, 0), origin, 1L, 1, false, Set.of(), 3L);
        mem.recordFailure(new Cell(40, 64, 0), origin, 1L, 1, false, Set.of(), 4L);
        assertEquals(3, mem.size());
        assertEquals(1, mem.evictions());
        assertFalse(mem.contains(new Cell(10, 64, 0)));
        assertTrue(mem.contains(new Cell(40, 64, 0)));

        mem.clear();
        assertEquals(0, mem.size());
        assertEquals(0, mem.evictions());
    }

    @Test
    void approxBlockTravelRanksSameLevelTargetAboveFarUndergroundTarget() {
        BlockPos start = new BlockPos(0, 148, 0);
        double nearLevel = UniversalGoalExecution.approxBlockTravel(start, new BlockPos(36, 145, 0));
        double farUnderground = UniversalGoalExecution.approxBlockTravel(start, new BlockPos(21, 65, 43));
        assertTrue(nearLevel < 250.0, "nearLevel=" + nearLevel);
        assertTrue(farUnderground > 900.0, "farUnderground=" + farUnderground);
        assertTrue(nearLevel < farUnderground);
    }
}
