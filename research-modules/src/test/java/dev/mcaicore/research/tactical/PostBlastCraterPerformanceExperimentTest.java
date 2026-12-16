package dev.mcaicore.research.tactical;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcaicore.research.blast.BlastEscapeContracts.PlayerKinematics;
import dev.mcaicore.research.blast.BlastWorldView;
import dev.mcaicore.research.blast.GridBlastWorld;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.tactical.TacticalContracts.HardConstraintPolicy;
import dev.mcaicore.research.tactical.TacticalContracts.HostileEntity;
import dev.mcaicore.research.tactical.TacticalContracts.PlayerCombatState;
import dev.mcaicore.research.tactical.TacticalContracts.RewardWeights;
import dev.mcaicore.research.tactical.TacticalContracts.TacticalRequest;
import dev.mcaicore.research.tactical.TacticalContracts.UtilityWeights;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Stage B5 Quantitative Performance Experiment verifying that crater-bounds-first short-circuiting
 * in {@link PostBlastCraterWorld#isCratered} reduces blast-resistance lookups by > 95% and keeps
 * M3 multi-creeper tactical planning p99 well within the 1.5 ms client-tick budget.
 */
final class PostBlastCraterPerformanceExperimentTest {

    @Test void searchLeavesRoomForResultPublicationEvenOnShortDeadlines() {
        for (long limit : new long[]{1, 1000, 100_000, 1_500_000, 10_000_000}) {
            var budget = TacticalSurvivalPlanner.searchBudget(new ComputeBudget(limit, 333, 44));
            assertTrue(budget.maxTimeNanos() > 0 && budget.maxTimeNanos() <= limit);
            if (limit >= 1000) assertTrue(budget.maxTimeNanos() < limit);
            assertEquals(333, budget.maxOps());
            assertEquals(44, budget.maxNodes());
        }
    }

    @Test
    void experimentB5_craterBoundsFirstEliminates95PercentOfBlastResistanceQueriesAndMeetsBudget() {
        GridBlastWorld base = new GridBlastWorld.Builder(-14, -2, -14, 29, 8, 29)
                .fill(-14, -1, -14, 14, -1, 14, GridBlastWorld.SOLID)
                .fill(2, 0, -2, 3, 2, -2, GridBlastWorld.SOLID)
                .fill(-3, 0, 2, -2, 2, 2, GridBlastWorld.SOLID)
                .build();

        AtomicInteger resistanceCalls = new AtomicInteger();
        BlastWorldView instrumentedDelegate = new BlastWorldView() {
            @Override public boolean isLoaded(int x, int y, int z) { return base.isLoaded(x, y, z); }
            @Override public boolean isWithinBounds(int x, int y, int z) { return base.isWithinBounds(x, y, z); }
            @Override public boolean isProtectedForTravel(int x, int y, int z) { return base.isProtectedForTravel(x, y, z); }
            @Override public boolean isBlastResistant(int x, int y, int z) {
                resistanceCalls.incrementAndGet();
                return base.isBlastResistant(x, y, z);
            }
            @Override public boolean isHazardFreeSpace(int x, int y, int z) { return base.isHazardFreeSpace(x, y, z); }
            @Override public double supportTopY(int x, int y, int z) { return base.supportTopY(x, y, z); }
            @Override public double ceilingBottomY(int x, int y, int z) { return base.ceilingBottomY(x, y, z); }
            @Override public boolean occludesBlastRay(double wx, double wy, double wz) { return base.occludesBlastRay(wx, wy, wz); }
            @Override public int blastOccluderType(int bx, int by, int bz) { return base.blastOccluderType(bx, by, bz); }
            @Override public boolean occludesRaySegmentInVoxel(int bx, int by, int bz, double x0, double y0, double z0,
                                                               double dx, double dy, double dz, double tEnter, double tExit) {
                return base.occludesRaySegmentInVoxel(bx, by, bz, x0, y0, z0, dx, dy, dz, tEnter, tExit);
            }
            @Override public int voxelGeometryToken(int bx, int by, int bz) { return base.voxelGeometryToken(bx, by, bz); }
        };

        PostBlastCraterWorld craterWorld = PostBlastCraterWorld.withAddedCrater(
                instrumentedDelegate, 2.5, 0.0, 2.5, 3.0, List.of());

        int totalVoxels = 0;
        for (int x = -12; x <= 12; x++) {
            for (int y = -1; y <= 4; y++) {
                for (int z = -12; z <= 12; z++) {
                    totalVoxels++;
                    craterWorld.isCratered(x, y, z);
                }
            }
        }
        int actualResistanceCalls = resistanceCalls.get();
        double reductionPct = 100.0 * (1.0 - (double) actualResistanceCalls / totalVoxels);

        // Measure end-to-end TacticalSurvivalPlanner two-creeper chain latency over 200 runs after warmup
        TacticalSurvivalPlanner planner = new TacticalSurvivalPlanner();
        SnapshotHeader header = new SnapshotHeader("sess-exp-b5", 10L, 1L, 5000L, 0);
        VoxelPos pos = new VoxelPos(0, 0, 0);
        PlayerKinematics kin = new PlayerKinematics(pos, 0.5, 0.0, 0.5, 0, 0, 0, true, true, 3, false);
        PlayerCombatState player = new PlayerCombatState(kin, 20.0, 20.0, 0.20, true, 200, 0, 0, 0.0,
                7.0, 12, 0, 3.8, 2, false);
        List<HostileEntity> hostiles = List.of(
                HostileEntity.creeper(1, 2.5, 0.0, 2.5, 20, true, false, 10, 14, 0.08),
                HostileEntity.creeper(2, -3.5, 0.0, 1.5, 20, true, false, 18, 22, 0.08));
        ComputeBudget budget = new ComputeBudget(1_500_000L, 8192, 256);
        TacticalRequest req = new TacticalRequest(header, player, hostiles, List.of(), instrumentedDelegate, null, 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, budget);

        for (int w = 0; w < 40; w++) {
            planner.plan(req);
        }
        long[] samplesNs = new long[200];
        for (int i = 0; i < samplesNs.length; i++) {
            long t0 = System.nanoTime();
            var res = planner.plan(req);
            samplesNs[i] = System.nanoTime() - t0;
            assertNotNull(res);
        }
        Arrays.sort(samplesNs);
        double p50Ms = samplesNs[100] / 1_000_000.0;
        double p95Ms = samplesNs[190] / 1_000_000.0;
        double p99Ms = samplesNs[198] / 1_000_000.0;

        System.out.printf("[EXP-B5] CraterScan totalVoxels=%d isBlastResistantCalls=%d (reduction=%.2f%%) | M3 two-creeper p50=%.3fms p95=%.3fms p99=%.3fms%n",
                totalVoxels, actualResistanceCalls, reductionPct, p50Ms, p95Ms, p99Ms);

        assertTrue(reductionPct >= 95.0, "Expected >=95% reduction in isBlastResistant calls, got " + reductionPct);
        assertTrue(p99Ms < 1.5, "Expected M3 p99 < 1.5 ms budget, got " + p99Ms);
    }
}
