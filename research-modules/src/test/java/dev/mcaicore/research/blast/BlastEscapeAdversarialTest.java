package dev.mcaicore.research.blast;

import dev.mcaicore.research.blast.BlastEscapeContracts.*;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.FlightSummary;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
import java.util.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Headless adversarial test suite for M3 Blast Escape planners.
 *
 * <p>All scenarios below are explicitly synthetic ({@code [SYNTHETIC]}) parametric fixtures;
 * no missing game telemetry is invented and no specific unobserved world geometry is claimed.
 * All planners receive identical immutable {@link EscapeRequest} instances.
 */
final class BlastEscapeAdversarialTest {

    private static final BlastEscapePlanner FLAT_2D = new SimpleRayEscapeBaseline(SimpleRayEscapeBaseline.Mode.FLAT_2D);
    private static final BlastEscapePlanner RAY_3D = new SimpleRayEscapeBaseline(SimpleRayEscapeBaseline.Mode.SIMPLE_3D_RAY);
    private static final BlastEscapePlanner DCBF = new DiscreteCbfViabilityPlanner(DiscreteCbfViabilityPlanner.Mode.DCBF_GREEDY, 0.35);
    private static final BlastEscapePlanner ST_3D = new Bounded3DSpatioTemporalPlanner();
    private static final BlastEscapePlanner VIABILITY_DP = new DiscreteCbfViabilityPlanner(DiscreteCbfViabilityPlanner.Mode.BACKWARD_VIABILITY_DP);

    private static final List<BlastEscapePlanner> ALL_PLANNERS = List.of(FLAT_2D, RAY_3D, DCBF, ST_3D, VIABILITY_DP);

    /** Deterministic unit-test budget: same op/node caps as DEFAULT_BLAST, generous wall-clock for cold-JVM CI. */
    private static final ComputeBudget TEST_BUDGET = new ComputeBudget(50_000_000L, 60_000, 512);

    private static SnapshotHeader freshHeader() {
        return new SnapshotHeader("sess-m3-test", 42L, 100L, 2000L, 0);
    }

    private static PlayerKinematics groundedPlayer(VoxelPos pos, double surfY, int maxSafeDrop, boolean allowFallDmg) {
        return new PlayerKinematics(pos, pos.x() + 0.5, surfY, pos.z() + 0.5,
                0.0, 0.0, 0.0, true, true, maxSafeDrop, allowFallDmg);
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S1: Excavated 1-block staircase

    @Test
    void syntheticS1_excavatedStaircase_flat2dFailsWhile3dPlannersEscape() {
        // [SYNTHETIC] 1-block-wide excavated staircase ascending along -X: (0,0,0) -> (-1,1,0) -> ... -> (-6,6,0)
        // Surrounded by solid stone walls, creeper lit below at (1,-2,1).
        var b = new GridBlastWorld.Builder(-10, -5, -5, 16, 16, 11).fillAll(GridBlastWorld.SOLID);
        // Carve staircase: each step i has floor at (-i, i-1, 0) and 3-block headroom at y = i, i+1, i+2.
        for (int i = 0; i <= 7; i++) {
            b.set(-i, i, 0, GridBlastWorld.AIR);
            b.set(-i, i + 1, 0, GridBlastWorld.AIR);
            b.set(-i, i + 2, 0, GridBlastWorld.AIR);
            b.set(-i, i + 3, 0, GridBlastWorld.AIR);
        }
        // Small pocket beside/below origin where creeper stands at (1.2, -1.0, 0.5) with direct LOS to player at (0,0,0).
        b.fill(1, -1, -1, 2, 2, 1, GridBlastWorld.AIR);
        b.set(0, -1, 0, GridBlastWorld.SOLID); // player floor at (0, -1, 0) -> stands at (0, 0, 0)
        b.fill(1, -2, -1, 2, -2, 1, GridBlastWorld.SOLID); // creeper floor at y=-2 -> stands at y=-1
        var world = b.build();

        var threat = new BlastThreat(130, 1.2, -1.0, 0.5, 0, 0, 0, 3.0, 18, 22, 0.0, false);
        var req = new EscapeRequest(freshHeader(), groundedPlayer(new VoxelPos(0, 0, 0), 0.0, 3, false),
                List.of(threat), world, TEST_BUDGET, 2, 4, 0.5);

        EscapePlanResult rFlat = FLAT_2D.plan(req);
        EscapePlanResult rRay3d = RAY_3D.plan(req);
        EscapePlanResult rDcbf = DCBF.plan(req);
        EscapePlanResult rSt3d = ST_3D.plan(req);
        EscapePlanResult rDp = VIABILITY_DP.plan(req);

        printComparison("[SYNTHETIC] S1: 1-Block Excavated Staircase", List.of(rFlat, rRay3d, rDcbf, rSt3d, rDp));

        // Flat 2D ray (LocalEscape analog) cannot climb steps -> fails completely.
        assertEquals(EscapeStatus.NO_IMPROVING_MOVE, rFlat.status());
        assertTrue(rFlat.standStillWorstDamage() > 5.0);
        // 3D planners climb up the staircase and reduce or eliminate damage.
        assertTrue(rSt3d.plannedWorstCaseDamage() < rFlat.standStillWorstDamage());
        assertTrue(rDp.plannedWorstCaseDamage() < rFlat.standStillWorstDamage());
        assertTrue(rRay3d.plannedWorstCaseDamage() < rFlat.standStillWorstDamage());
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S2: Slabs & Low Ceiling

    @Test
    void syntheticS2_slabsAutoStepUpAndLowCeilingBlocksIllegalHeadClip() {
        // [SYNTHETIC] Open floor at y=-1 (surface y=0).
        // +X direction has a low top-slab ceiling at y=1 (bottom at 1.5 < 1.8 player height) -> ILLEGAL to enter!
        // -X direction has a bottom-slab ramp: x=-1 bottom slab at y=0 (surf 0.5), x=-2 solid at y=0 (surf 1.0),
        // x=-3 bottom slab at y=1 (surf 1.5), x=-4 solid at y=1 (surf 2.0) -> auto-step-up without jumping!
        var b = new GridBlastWorld.Builder(-10, -2, -6, 21, 10, 13);
        b.fill(-10, -1, -6, 10, -1, 6, GridBlastWorld.SOLID);
        // Block sideways paths with walls so only +X (low ceiling trap) and -X (slab ramp) are open.
        b.fill(-10, 0, -6, 10, 4, -1, GridBlastWorld.SOLID);
        b.fill(-10, 0, 1, 10, 4, 6, GridBlastWorld.SOLID);
        // Low ceiling along +X (top slab at y=1 -> ceiling at 1.5 blocks above y=0 floor, blocks 1.8m player!)
        b.fill(1, 1, 0, 8, 1, 0, GridBlastWorld.TOP_SLAB);
        // Slab ramp along -X: smooth 0.5-block auto-steps!
        b.set(-1, 0, 0, GridBlastWorld.BOTTOM_SLAB);
        b.set(-2, 0, 0, GridBlastWorld.SOLID);
        b.set(-3, 0, 0, GridBlastWorld.SOLID);
        b.set(-3, 1, 0, GridBlastWorld.BOTTOM_SLAB);
        b.set(-4, 0, 0, GridBlastWorld.SOLID);
        b.set(-4, 1, 0, GridBlastWorld.SOLID);
        b.set(-5, 0, 0, GridBlastWorld.SOLID);
        b.set(-5, 1, 0, GridBlastWorld.SOLID);
        var world = b.build();

        // Verify standingSurfaceY strictly rejects low-ceiling cell (1,0,0) and accepts bottom-slab (-1,0,0) at y=0.5.
        assertTrue(Double.isNaN(world.standingSurfaceY(1, 0, 0)), "1.5-block ceiling must reject 1.8-block player");
        assertEquals(0.5, world.standingSurfaceY(-1, 0, 0), 1e-6, "Bottom slab surface must be 0.5");
        assertEquals(1.0, world.standingSurfaceY(-2, 1, 0), 1e-6, "Full block top surface must be 1.0");

        // Creeper at (-1, 0, 0)? No, put creeper at (2, 0, 0) so fleeing -X goes up the slab ramp away from creeper!
        var threat = new BlastThreat(2, 2.5, 0.0, 0.5, 0, 0, 0, 3.0, 20, 24, 0.0, false);
        var req = new EscapeRequest(freshHeader(), groundedPlayer(new VoxelPos(0, 0, 0), 0.0, 3, false),
                List.of(threat), world, TEST_BUDGET, 2, 4, 0.5);

        List<EscapePlanResult> results = ALL_PLANNERS.stream().map(p -> p.plan(req)).toList();
        printComparison("[SYNTHETIC] S2: Bottom-Slab Auto-Step Ramp vs Low Ceiling", results);

        // No planner may ever step into illegal low-ceiling cell x >= 1!
        for (var r : results) {
            for (var step : r.trajectory()) {
                assertTrue(step.cell().x() <= 0, r.algorithm() + " clipped into 1.5-block ceiling at " + step.cell());
            }
        }
        // ST_3D and VIABILITY_DP use auto-step-up (zero jumps!) on the 0.5 slab ramp to reach full safety.
        EscapePlanResult st = ST_3D.plan(req);
        EscapePlanResult dp = VIABILITY_DP.plan(req);
        assertEquals(EscapeStatus.SAFE_ESCAPE_FOUND, st.status());
        assertEquals(EscapeStatus.SAFE_ESCAPE_FOUND, dp.status());
        assertTrue(st.trajectory().stream().noneMatch(EscapeStep::requiresJump),
                "0.5-block slab steps should not require jumping");
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S3: Non-Convex L-Corner Cover (Counterexample to Ray & 1-step DCBF!)

    @Test
    void syntheticS3_nonConvexCoverCounterexample_graphSearchBeatsRayAndDcbf() {
        // [SYNTHETIC] Player at (0,0,0), Creeper at (0,0,3) (distance 3.0, lethal!).
        // Back wall at z = -1 blocks straight retreat (-Z). Left wall at x = -1 blocks -X.
        // At x = 1, z = 1..2 there is a thick 2x2x3 blast shield pillar, and behind it at (2,0,1) -> (2,0,0)
        // is 0-exposure cover! Reaching it requires stepping first to (1,0,0) then (2,0,0) or stepping into
        // (0,0,1) [MOMENTARILY CLOSER to creeper!] -> (1,0,1) -> (2,0,1) around an obstacle at (1,0,0)!
        var b = new GridBlastWorld.Builder(-4, -2, -4, 12, 8, 12);
        b.fill(-4, -1, -4, 7, -1, 7, GridBlastWorld.SOLID);
        // Box around player: back wall z=-1, left wall x=-1, right-front block at (1,0..2,0) forcing player to step
        // FORWARD to (0,0,1) (closer to creeper at z=3!) before turning right to (1,0,1) -> (2,0,1) behind pillar (1,0..2,2)!
        b.fill(-4, 0, -1, 7, 3, -1, GridBlastWorld.SOLID); // back wall
        b.fill(-1, 0, -1, -1, 3, 7, GridBlastWorld.SOLID); // left wall
        b.fill(1, 0, 0, 1, 3, 0, GridBlastWorld.SOLID);    // divider forcing forward jog to z=1!
        b.fill(1, 0, 2, 3, 3, 2, GridBlastWorld.SOLID);    // thick blast shield between z=3 creeper and (2,0,1)!
        b.fill(3, 0, 0, 3, 3, 2, GridBlastWorld.SOLID);    // outer right wall
        var world = b.build();

        // Stationary lit creeper at (0.5, 0.0, 3.5), observed ignition: minFuse=18, maxFuse=22.
        var threat = new BlastThreat(3, 0.5, 0.0, 3.5, 0, 0, 0, 3.0, 18, 22, 0.0, false);
        var req = new EscapeRequest(freshHeader(), groundedPlayer(new VoxelPos(0, 0, 0), 0.0, 3, false),
                List.of(threat), world, TEST_BUDGET, 2, 4, 0.5);

        EscapePlanResult rFlat = FLAT_2D.plan(req);
        EscapePlanResult rRay3d = RAY_3D.plan(req);
        EscapePlanResult rDcbf = DCBF.plan(req);
        EscapePlanResult rSt3d = ST_3D.plan(req);
        EscapePlanResult rDp = VIABILITY_DP.plan(req);

        printComparison("[SYNTHETIC] S3: Non-Convex Alcove -> Cover (Counterexample to Rays & 1-step DCBF)",
                List.of(rFlat, rRay3d, rDcbf, rSt3d, rDp));

        // Verify counterexample: moving to (0,0,1) increases instantaneous damage, so BOTH straight rays AND 1-step DCBF refuse it!
        assertEquals(EscapeStatus.NO_IMPROVING_MOVE, rFlat.status());
        assertEquals(EscapeStatus.NO_IMPROVING_MOVE, rRay3d.status());
        assertEquals(EscapeStatus.NO_IMPROVING_MOVE, rDcbf.status(),
                "1-step DCBF must stall at non-convex local minimum when first step decreases barrier h(x)");

        // Meanwhile, BOTH 3D space-time search AND backward viability DP escape through (0,0,1)->(1,0,1)->(2,0,1) with 0.0 damage!
        assertEquals(EscapeStatus.SAFE_ESCAPE_FOUND, rSt3d.status());
        assertEquals(EscapeStatus.SAFE_ESCAPE_FOUND, rDp.status());
        assertEquals(0.0, rSt3d.plannedWorstCaseDamage(), 1e-6);
        assertEquals(0.0, rDp.plannedWorstCaseDamage(), 1e-6);
        assertEquals(0.0, rSt3d.plannedTerminalExposure(), 1e-6);
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S4: Partial Occlusion + Ledge Drops

    @Test
    void syntheticS4_partialOcclusionAndLedgeFallTradeoff() {
        // [SYNTHETIC] Verify partial blast occlusion by bottom slab vs 1-block wall vs 2-block wall.
        var b = new GridBlastWorld.Builder(-4, -6, -4, 14, 10, 10);
        b.fill(-4, -1, -4, 9, -1, 5, GridBlastWorld.SOLID);
        var openWorld = b.build();

        var slabWorld = openWorld.toBuilder().set(2, 0, 0, GridBlastWorld.BOTTOM_SLAB).build();
        var waistWorld = openWorld.toBuilder().set(2, 0, 0, GridBlastWorld.SOLID).build();
        var fullWallWorld = openWorld.toBuilder().set(2, 0, 0, GridBlastWorld.SOLID).set(2, 1, 0, GridBlastWorld.SOLID).build();

        var dOpen = MinecraftBlastPhysics.evaluateSingleEpicenter(0.5, 0.5, 0.5, 3.0, 3.5, 0.0, 0.5, openWorld, null);
        var dSlab = MinecraftBlastPhysics.evaluateSingleEpicenter(0.5, 0.5, 0.5, 3.0, 3.5, 0.0, 0.5, slabWorld, null);
        var dWaist = MinecraftBlastPhysics.evaluateSingleEpicenter(0.5, 0.5, 0.5, 3.0, 3.5, 0.0, 0.5, waistWorld, null);
        var dFull = MinecraftBlastPhysics.evaluateSingleEpicenter(0.5, 0.5, 0.5, 3.0, 3.5, 0.0, 0.5, fullWallWorld, null);

        assertTrue(dOpen.exposure() > dSlab.exposure() && dSlab.exposure() > dWaist.exposure()
                && dWaist.exposure() > dFull.exposure(),
                String.format("Expected strictly decreasing exposure: open=%.2f slab=%.2f waist=%.2f full=%.2f",
                        dOpen.exposure(), dSlab.exposure(), dWaist.exposure(), dFull.exposure()));
        assertEquals(0.0, dFull.rawDamage(), 1e-6);

        // [SYNTHETIC] Ledge drop test: 4-block drop off narrow pillar when creeper is right behind player.
        var ledgeB = new GridBlastWorld.Builder(-4, -6, -4, 12, 10, 10);
        ledgeB.fill(-4, -5, -4, 7, -5, 5, GridBlastWorld.SOLID); // lower floor at y=-4
        ledgeB.fill(-2, -1, -1, 0, -1, 1, GridBlastWorld.SOLID); // upper ledge at y=0 (x=-2..0)
        var ledgeWorld = ledgeB.build();
        var threat = new BlastThreat(4, -1.5, 0.0, 0.5, 0, 0, 0, 3.0, 16, 20, 0.0, false);

        var reqStrictNoFall = new EscapeRequest(freshHeader(), groundedPlayer(new VoxelPos(0, 0, 0), 0.0, 3, false),
                List.of(threat), ledgeWorld, TEST_BUDGET, 2, 4, 0.5);
        var reqLastResortFall = new EscapeRequest(freshHeader(), groundedPlayer(new VoxelPos(0, 0, 0), 0.0, 3, true),
                List.of(threat), ledgeWorld, TEST_BUDGET, 2, 4, 0.5);

        EscapePlanResult stNoFall = ST_3D.plan(reqStrictNoFall);
        EscapePlanResult stFall = ST_3D.plan(reqLastResortFall);
        EscapePlanResult dpFall = VIABILITY_DP.plan(reqLastResortFall);

        // Without last-resort fall permission, cannot drop 4 blocks off the ledge.
        assertTrue(stNoFall.trajectory().stream().allMatch(s -> s.fallBlocks() <= 3));
        // With last-resort fall permission, taking 1 HP fall damage avoids massive >25 HP blast!
        assertTrue(stFall.plannedWorstCaseDamage() < stNoFall.standStillWorstDamage() - 10.0,
                "Expected 4-block last-resort drop to drastically reduce total damage (fall + blast)");
        assertTrue(dpFall.plannedWorstCaseDamage() < stNoFall.standStillWorstDamage() - 10.0);
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S5: Dead End / Boxed-In Damage Minimization

    @Test
    void syntheticS5_closedPocket_minimizesDamageWhenNoSafeRouteExists() {
        // [SYNTHETIC] 5x5 sealed stone room: x in [0..4], z in [0..4], floor at y=-1, walls surrounding.
        // Creeper at (0.5, 0.0, 0.5), player at (1, 0, 1), 1-block waist cover at (3, 0, 3).
        // Even farthest corner (4, 0, 4) is distance ~4.95 < 6.0 (inside blast radius!),
        // so NO completely safe cell exists, yet moving behind waist cover cuts damage dramatically.
        var b = new GridBlastWorld.Builder(-1, -2, -1, 7, 6, 7).fillAll(GridBlastWorld.SOLID);
        b.fill(0, 0, 0, 4, 3, 4, GridBlastWorld.AIR);
        b.set(3, 0, 3, GridBlastWorld.SOLID); // waist-high cover
        var world = b.build();

        var threat = new BlastThreat(5, 0.5, 0.0, 0.5, 0, 0, 0, 3.0, 18, 22, 0.0, false);
        var req = new EscapeRequest(freshHeader(), groundedPlayer(new VoxelPos(1, 0, 1), 0.0, 3, false),
                List.of(threat), world, TEST_BUDGET, 2, 4, 0.5);

        List<EscapePlanResult> results = ALL_PLANNERS.stream().map(p -> p.plan(req)).toList();
        printComparison("[SYNTHETIC] S5: Sealed 5x5 Room (No 0-Damage Exit — Damage Minimization)", results);

        EscapePlanResult st = ST_3D.plan(req);
        EscapePlanResult dp = VIABILITY_DP.plan(req);
        assertEquals(EscapeStatus.DAMAGE_MINIMIZED, st.status());
        assertEquals(EscapeStatus.DAMAGE_MINIMIZED, dp.status());
        assertTrue(st.damageReduction() > 15.0, "Expected >15 HP damage reduction in sealed pocket");
        assertTrue(dp.damageReduction() > 15.0);
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S6: Newly Observed Fuse Uncertainty (Never Trust Nominal 30t!)

    @Test
    void syntheticS6_newlyObservedFuse_neverClaimsGuaranteedSafetyYetUrgentlyMinimizesTailDamage() {
        // [SYNTHETIC] Open flat floor; creeper already lit when first observed (newlyObserved=true)!
        // Even though caller passes nominal minFuseTicks=20, newlyObserved MUST force effectiveMinFuse=0!
        var b = new GridBlastWorld.Builder(-10, -2, -10, 21, 6, 21);
        b.fill(-10, -1, -10, 10, -1, 10, GridBlastWorld.SOLID);
        var world = b.build();

        var newlyLit = new BlastThreat(6, 1.5, 0.0, 0.5, 0, 0, 0, 3.0, 20, 24, 0.12, true);
        var req = new EscapeRequest(freshHeader(), groundedPlayer(new VoxelPos(0, 0, 0), 0.0, 3, false),
                List.of(newlyLit), world, TEST_BUDGET, 2, 4, 0.5);

        List<EscapePlanResult> s6All = ALL_PLANNERS.stream().map(p -> p.plan(req)).toList();
        printComparison("[SYNTHETIC] S6: Newly Observed Fuse (effectiveMinFuse=0, chasing creeper)", s6All);

        for (BlastEscapePlanner planner : List.of(ST_3D, VIABILITY_DP, DCBF)) {
            EscapePlanResult r = planner.plan(req);
            assertEquals(0, r.effectiveMinFuse(), planner.name() + " MUST force effectiveMinFuse=0 on newlyObserved threat");
            assertNotEquals(EscapeStatus.SAFE_ESCAPE_FOUND, r.status(),
                    planner.name() + " MUST NOT claim guaranteed safe escape when detonation may happen on tick 0");
            assertFalse(r.trajectory().isEmpty(),
                    planner.name() + " MUST still produce an urgent damage-reducing trajectory for tau > 0");
            assertTrue(r.plannedTerminalDamage() < r.standStillWorstDamage() - 10.0,
                    planner.name() + " must reduce terminal damage sharply for surviving ticks");
        }
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S7: Unloaded Chunks, Stale Snapshots, Dynamic World Change

    @Test
    void syntheticS7_unloadedCoverNeverTrusted_staleSnapshotAndDynamicMutationHandled() {
        // [SYNTHETIC] Corridor with UNLOADED block at (1,0..1,0) between creeper (2.5,0,0.5) and player (0,0,0),
        // and UNLOADED escape cells at x <= -2. Unloaded blocks MUST NOT count as solid cover OR walkable escape!
        var b = new GridBlastWorld.Builder(-6, -2, -4, 13, 6, 9);
        b.fill(-6, -1, -4, 6, -1, 4, GridBlastWorld.SOLID);
        b.fill(1, 0, 0, 1, 2, 0, GridBlastWorld.UNLOADED);    // unknown chunk between creeper and player
        b.fill(-6, -2, -4, -2, 3, 4, GridBlastWorld.UNLOADED); // unknown chunk on -X side
        var worldV1 = b.build();

        // Verify unloaded cell never shields blast rays.
        var dmgThroughUnknown = MinecraftBlastPhysics.evaluateSingleEpicenter(
                2.5, 0.5, 0.5, 3.0, 0.5, 0.0, 0.5, worldV1, null);
        assertEquals(1.0, dmgThroughUnknown.exposure(), 1e-6, "Unloaded space MUST NOT shield blast rays");

        // Stale snapshot (age=7 > maxFresh=4) shrinks fuse and sets stale flag.
        var staleHeader = new SnapshotHeader("sess-m3", 99L, 201L, 3000L, 7);
        var threat = new BlastThreat(7, 2.5, 0.0, 0.5, 0, 0, 0, 3.0, 22, 26, 0.12, false);
        var reqStale = new EscapeRequest(staleHeader, groundedPlayer(new VoxelPos(0, 0, 0), 0.0, 3, false),
                List.of(threat), worldV1, TEST_BUDGET, 2, 4, 0.5);

        EscapePlanResult rStale = ST_3D.plan(reqStale);
        assertTrue(rStale.snapshotStale());
        assertEquals(22 - 7 - 2, rStale.effectiveMinFuse());
        for (var step : rStale.trajectory()) {
            assertTrue(worldV1.isLoaded(step.cell().x(), step.cell().y(), step.cell().z()),
                    "Planner entered unloaded cell " + step.cell());
        }

        // Dynamic world change: lava spills across +Z escape route -> new snapshot forces escape via -Z!
        var worldV2 = worldV1.toBuilder().fill(-1, 0, 1, 1, 0, 3, GridBlastWorld.HAZARD).build();
        var reqV2 = new EscapeRequest(new SnapshotHeader("sess-m3", 100L, 202L, 3001L, 0),
                groundedPlayer(new VoxelPos(0, 0, 0), 0.0, 3, false),
                List.of(threat), worldV2, TEST_BUDGET, 2, 4, 0.5);
        EscapePlanResult rV2 = ST_3D.plan(reqV2);
        assertEquals(100L, rV2.header().controlEpoch());
        for (var step : rV2.trajectory()) {
            assertTrue(worldV2.isHazardFreeSpace(step.cell().x(), step.cell().y(), step.cell().z()),
                    "Planner stepped into newly placed lava hazard at " + step.cell());
        }
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S8: Budget Exhaustion & 30-Seed Parametric Tournament

    @Test
    void syntheticS8_budgetExhaustionAnd30SeedAdversarialTournament() {
        // Part A: Strict compute budget exhaustion test (maxNodes=10, maxOps=120).
        var b = new GridBlastWorld.Builder(-12, -2, -12, 25, 6, 25);
        b.fill(-12, -1, -12, 12, -1, 12, GridBlastWorld.SOLID);
        var openWorld = b.build();
        var threat = new BlastThreat(8, 1.5, 0.0, 0.5, 0, 0, 0, 3.0, 18, 24, 0.1, false);
        var tinyBudget = new ComputeBudget(10_000_000L, 120, 10);
        var reqTiny = new EscapeRequest(freshHeader(), groundedPlayer(new VoxelPos(0, 0, 0), 0.0, 3, false),
                List.of(threat), openWorld, tinyBudget, 2, 4, 0.5);

        for (BlastEscapePlanner p : List.of(ST_3D, VIABILITY_DP)) {
            EscapePlanResult r = p.plan(reqTiny);
            assertTrue(r.budgetExhausted(), p.name() + " must report budget exhaustion under tiny cap");
            assertTrue(r.nodesExpanded() <= tinyBudget.maxNodes());
            FlightSummary fs = r.toFlightSummary();
            assertTrue(fs.detail().length() <= FlightSummary.MAX_STRING_LEN);
            assertEquals(42L, fs.controlEpoch());
        }

        // Part B: [SYNTHETIC] 30-seed randomized adversarial terrain tournament (stairs, slabs, walls, pillars, hazards, varied fuses).
        Random rng = new Random(20261214L);
        Map<String, Integer> safeCount = new LinkedHashMap<>();
        Map<String, Double> sumWorstDmg = new LinkedHashMap<>();
        Map<String, Double> sumTermDmg = new LinkedHashMap<>();
        Map<String, Long> sumOps = new LinkedHashMap<>();
        Map<String, Integer> winsBestWorst = new LinkedHashMap<>();
        for (var p : ALL_PLANNERS) {
            safeCount.put(p.name(), 0);
            sumWorstDmg.put(p.name(), 0.0);
            sumTermDmg.put(p.name(), 0.0);
            sumOps.put(p.name(), 0L);
            winsBestWorst.put(p.name(), 0);
        }

        double sumStandStill = 0.0;
        int dpStrictlyBeatsSt3d = 0;
        int st3dStrictlyBeatsDp = 0;
        int st3dStrictlyBeatsRay3d = 0;
        int ray3dStrictlyBeatsSt3d = 0;

        int trials = 30;
        for (int trial = 0; trial < trials; trial++) {
            var wb = new GridBlastWorld.Builder(-8, -4, -8, 17, 10, 17);
            // Random terrain heights in [-2..2] with slabs, pillars, walls, and occasional lava/unloaded edges.
            int[][] h = new int[17][17];
            for (int x = -8; x <= 8; x++) {
                for (int z = -8; z <= 8; z++) {
                    int baseH = (x == 0 && z == 0) ? 0 : (rng.nextInt(5) - 2);
                    h[x + 8][z + 8] = baseH;
                    wb.fill(x, -4, z, x, baseH - 1, z, GridBlastWorld.SOLID);
                    if (!(x == 0 && z == 0)) {
                        int roll = rng.nextInt(100);
                        if (roll < 15) wb.set(x, baseH, z, GridBlastWorld.BOTTOM_SLAB);
                        else if (roll < 35) wb.fill(x, baseH, z, x, baseH + 1 + rng.nextInt(2), z, GridBlastWorld.SOLID);
                        else if (roll < 42) wb.set(x, baseH, z, GridBlastWorld.HAZARD);
                        else if (roll < 46 && Math.abs(x) >= 4) wb.fill(x, -4, z, x, 5, z, GridBlastWorld.UNLOADED);
                    }
                }
            }
            // Ensure origin (0,0,0) is standable.
            wb.set(0, -1, 0, GridBlastWorld.SOLID);
            wb.fill(0, 0, 0, 0, 2, 0, GridBlastWorld.AIR);
            var w = wb.build();

            double angle = rng.nextDouble() * 2.0 * Math.PI;
            double dist = 1.8 + rng.nextDouble() * 2.2;
            double cx = Math.cos(angle) * dist;
            double cz = Math.sin(angle) * dist;
            int minF = rng.nextBoolean() ? (10 + rng.nextInt(10)) : 0;
            int maxF = Math.max(minF + 4, 18 + rng.nextInt(8));
            double mobSpeed = rng.nextBoolean() ? 0.0 : 0.12;
            var th = new BlastThreat(100 + trial, cx, 0.0, cz, 0, 0, 0, 3.0, minF, maxF, mobSpeed, minF == 0);
            var req = new EscapeRequest(freshHeader(), groundedPlayer(new VoxelPos(0, 0, 0), 0.0, 3, false),
                    List.of(th), w, TEST_BUDGET, 2, 4, 0.5);

            Map<String, EscapePlanResult> trialRes = new LinkedHashMap<>();
            double bestTrialDmg = Double.POSITIVE_INFINITY;
            for (var p : ALL_PLANNERS) {
                EscapePlanResult r = p.plan(req);
                trialRes.put(p.name(), r);
                if (r.status() == EscapeStatus.SAFE_ESCAPE_FOUND || r.status() == EscapeStatus.ALREADY_SAFE) {
                    safeCount.merge(p.name(), 1, Integer::sum);
                }
                sumWorstDmg.merge(p.name(), r.plannedWorstCaseDamage(), Double::sum);
                sumTermDmg.merge(p.name(), r.plannedTerminalDamage(), Double::sum);
                sumOps.merge(p.name(), (long) r.opsConsumed(), Long::sum);
                bestTrialDmg = Math.min(bestTrialDmg, r.plannedTerminalDamage());
            }
            sumStandStill += trialRes.get(ST_3D.name()).standStillWorstDamage();
            for (var e : trialRes.entrySet()) {
                if (e.getValue().plannedTerminalDamage() <= bestTrialDmg + 0.25) {
                    winsBestWorst.merge(e.getKey(), 1, Integer::sum);
                }
            }
            double stTerm = trialRes.get(ST_3D.name()).plannedTerminalDamage();
            double dpTerm = trialRes.get(VIABILITY_DP.name()).plannedTerminalDamage();
            double rayTerm = trialRes.get(RAY_3D.name()).plannedTerminalDamage();
            if (dpTerm + 0.5 < stTerm) dpStrictlyBeatsSt3d++;
            if (stTerm + 0.5 < dpTerm) st3dStrictlyBeatsDp++;
            if (stTerm + 0.5 < rayTerm) st3dStrictlyBeatsRay3d++;
            if (rayTerm + 0.5 < stTerm) ray3dStrictlyBeatsSt3d++;
        }

        System.out.println("\n=== [SYNTHETIC] M3 30-SEED ADVERSARIAL TOURNAMENT (seed=20261214) ===");
        System.out.printf(Locale.ROOT, "Mean stand-still worst damage: %.2f HP%n", sumStandStill / trials);
        System.out.printf(Locale.ROOT, "%-26s | Safe | MeanWorst | MeanTerm | BestOrTie | MeanOps%n", "Algorithm");
        for (var p : ALL_PLANNERS) {
            String k = p.name();
            System.out.printf(Locale.ROOT, "%-26s | %2d/%d | %9.2f | %8.2f | %9d | %7d%n",
                    k, safeCount.get(k), trials, sumWorstDmg.get(k) / trials, sumTermDmg.get(k) / trials,
                    winsBestWorst.get(k), sumOps.get(k) / trials);
        }
        System.out.printf(Locale.ROOT, "Pairwise (>0.5 HP): DP>ST3D=%d, ST3D>DP=%d, ST3D>RAY3D=%d, RAY3D>ST3D=%d%n",
                dpStrictlyBeatsSt3d, st3dStrictlyBeatsDp, st3dStrictlyBeatsRay3d, ray3dStrictlyBeatsSt3d);

        // Sanity invariant: bounded 3D spatio-temporal search and DP must strictly reduce average terminal damage vs stand-still and flat 2D.
        assertTrue(sumTermDmg.get(ST_3D.name()) < sumStandStill * 0.5);
        assertTrue(sumTermDmg.get(ST_3D.name()) < sumTermDmg.get(FLAT_2D.name()));
        assertTrue(sumTermDmg.get(VIABILITY_DP.name()) < sumTermDmg.get(FLAT_2D.name()));
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S9: Exact Voxel Boundaries, Grazing Corners & Diagonal Symmetry

    @Test
    void syntheticS9_3dDdaVoxelBoundaries_grazingCornersAndSlabSeams() {
        // [SYNTHETIC] Open floor with single corner wall block at (1,0,0) and air at (0,0,1) & (1,0,1).
        var b = new GridBlastWorld.Builder(-2, -2, -2, 8, 6, 8);
        b.fill(-2, -1, -2, 5, -1, 5, GridBlastWorld.SOLID);
        b.set(1, 0, 0, GridBlastWorld.SOLID);
        var cornerWorld = b.build();

        // 1. Exact face start/end: ray ending right on integer face x=1.0 from (0.2, 0.5, 0.5) -> (1.0, 0.5, 0.5)
        // must NOT clip solid block (1,0,0) beyond the endpoint!
        assertFalse(MinecraftBlastPhysics.isRayOccluded(0.2, 0.5, 0.5, 1.0, 0.5, 0.5, cornerWorld),
                "Ray stopping at exact face x=1.0 must not falsely clip solid voxel x=1");
        // Ray starting at exact face x=2.0 moving away (+X) must NOT falsely clip solid voxel x=1 behind start!
        assertFalse(MinecraftBlastPhysics.isRayOccluded(2.0, 0.5, 0.5, 3.5, 0.5, 0.5, cornerWorld),
                "Ray starting at exact face x=2.0 moving +X must not clip voxel x=1 behind origin");
        // Ray descending onto standing feet y=0.0 from above must NOT clip floor block y=-1!
        assertFalse(MinecraftBlastPhysics.isRayOccluded(0.5, 1.5, 0.5, 0.5, 0.0, 0.5, cornerWorld),
                "Ray descending to feet y=0.0 must not clip floor block y=-1");
        // Ray ascending from below floor y=-0.5 to feet y=0.0 MUST clip floor block y=-1!
        assertTrue(MinecraftBlastPhysics.isRayOccluded(0.5, -0.5, 0.5, 0.5, 0.0, 0.5, cornerWorld),
                "Ray ascending through solid floor y=-1 must be occluded");

        // 2. Exact 0-measure diagonal corner graze through edge (1.0, 0.5, 1.0):
        // Ray (0.5, 0.5, 0.5) -> (1.5, 0.5, 1.5) grazes exact shared corner (1.0, 0.5, 1.0) with 0 interior chord in (1,0,0).
        // Must NOT hallucinate phantom cover, and must be symmetric under swap(x, z)!
        assertFalse(MinecraftBlastPhysics.isRayOccluded(0.5, 0.5, 0.5, 1.5, 0.5, 1.5, cornerWorld),
                "0-measure diagonal corner graze must not hallucinate phantom solid cover");
        var swappedCorner = new GridBlastWorld.Builder(-2, -2, -2, 8, 6, 8)
                .fill(-2, -1, -2, 5, -1, 5, GridBlastWorld.SOLID)
                .set(0, 0, 1, GridBlastWorld.SOLID)
                .build();
        assertEquals(
                MinecraftBlastPhysics.isRayOccluded(0.5, 0.5, 0.5, 1.5, 0.5, 1.5, cornerWorld),
                MinecraftBlastPhysics.isRayOccluded(0.5, 0.5, 0.5, 1.5, 0.5, 1.5, swappedCorner),
                "3D DDA corner traversal must be symmetric under X/Z swap");

        // 3. Ray slightly inside (1,0,0) (passing at x=1.01, z=0.99) MUST be occluded!
        assertTrue(MinecraftBlastPhysics.isRayOccluded(0.5, 0.5, 0.45, 1.55, 0.5, 1.45, cornerWorld),
                "Ray genuinely entering (1,0,0) interior must be occluded");

        // 4. Bottom-slab seam y=0.5: grazing top surface y=0.50 is clear; entering y=0.45 is occluded!
        var slabWorld = new GridBlastWorld.Builder(-2, -2, -2, 8, 6, 8)
                .fill(-2, -1, -2, 5, -1, 5, GridBlastWorld.SOLID)
                .set(1, 0, 0, GridBlastWorld.BOTTOM_SLAB)
                .build();
        assertFalse(MinecraftBlastPhysics.isRayOccluded(0.5, 0.5, 0.5, 2.5, 0.5, 0.5, slabWorld),
                "Grazing exact top seam y=0.5 of bottom slab must not hallucinate cover");
        assertTrue(MinecraftBlastPhysics.isRayOccluded(0.5, 0.45, 0.5, 2.5, 0.45, 0.5, slabWorld),
                "Ray passing at y=0.45 through bottom slab [0..0.5] must be occluded");
        assertTrue(MinecraftBlastPhysics.isRayOccluded(0.5, 0.7, 0.5, 2.5, 0.2, 0.5, slabWorld),
                "Sloped ray crossing bottom slab interior must be occluded");
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S10: Thin Obstacles (3D DDA vs Legacy Step-March Counterexample)

    @Test
    void syntheticS10_thinObstacleCounterexample_3dDdaCatchesWhatFixedStepMarchCanMiss() {
        // [SYNTHETIC] Thin fence post THIN_POST at (1, 0, 0) occupying [1.375..1.625] x [0..1] x [0.375..0.625].
        var w = new GridBlastWorld.Builder(-2, -2, -2, 8, 6, 8)
                .fill(-2, -1, -2, 5, -1, 5, GridBlastWorld.SOLID)
                .set(1, 0, 0, GridBlastWorld.THIN_POST)
                .build();

        // Diagonal ray grazing the corner of THIN_POST [1.375..1.625] x [0.375..0.625] with chord ~0.04 (< 0.15):
        // Segment (0.5, 0.5, 1.32) -> (2.5, 0.5, -0.68), len = 2.828 -> legacy 0.15-step uses 19 steps (dt = 1/19 = 0.05263):
        // At t = 9/19 = 0.4737: (1.447, 0.3726) [just below z=0.375!]; at t = 8/19 = 0.4211: (1.342, 0.4779) [just left of x=1.375!].
        // Yet the true line segment passes strictly through (1.40, 0.42) inside THIN_POST!
        double x0 = 0.5, z0 = 1.32, x1 = 2.5, z1 = -0.68;
        assertTrue(MinecraftBlastPhysics.isRayOccluded(x0, 0.5, z0, x1, 0.5, z1, w),
                "Exact 3D DDA + Kay-Kajiya slab test MUST catch thin post intersection");
        // Verify legacy 0.15-step marcher actually misses this thin-post corner (concrete counterexample!).
        assertFalse(MinecraftBlastPhysics.isRayOccludedLegacyStepMarch(x0, 0.5, z0, x1, 0.5, z1, w),
                "Legacy 0.15-step marcher skips over thin post corner between sample points");

        // And a ray completely outside THIN_POST (z = 0.8) MUST remain unoccluded under 3D DDA!
        assertFalse(MinecraftBlastPhysics.isRayOccluded(0.5, 0.5, 0.8, 2.5, 0.5, 0.8, w));

        // Partial exposure behind THIN_WALL vs open air must be strictly less than 1.0 and > 0.0 (headroom/angle).
        var thinWallWorld = new GridBlastWorld.Builder(-2, -2, -2, 8, 6, 8)
                .fill(-2, -1, -2, 5, -1, 5, GridBlastWorld.SOLID)
                .set(2, 0, 0, GridBlastWorld.THIN_WALL)
                .build();
        var dOpen = MinecraftBlastPhysics.evaluateSingleEpicenter(0.5, 0.5, 0.5, 3.0, 3.5, 0.0, 0.5,
                new GridBlastWorld.Builder(-2, -2, -2, 8, 6, 8).fill(-2, -1, -2, 5, -1, 5, GridBlastWorld.SOLID).build(), null);
        var dThin = MinecraftBlastPhysics.evaluateSingleEpicenter(0.5, 0.5, 0.5, 3.0, 3.5, 0.0, 0.5, thinWallWorld, null);
        assertTrue(dThin.exposure() < dOpen.exposure() && dThin.exposure() > 0.0,
                "1-block-tall THIN_WALL must partially occlude lower rays while exposing head rays");
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S11: Mutable World In-Place Edit & Safe Visibility Cache Invalidation

    @Test
    void syntheticS11_visibilityCacheInvalidatesOnInPlaceWorldEditEvenWithoutRevisionBump() {
        // [SYNTHETIC] Wrap a mutable BlastWorldView where a solid blast-shield wall at (2,0..1,0)
        // is broken IN-PLACE while keeping the EXACT same SnapshotHeader (same revision & epoch!).
        final boolean[] wallPresent = {true};
        var baseOpen = new GridBlastWorld.Builder(-4, -2, -4, 12, 6, 10)
                .fill(-4, -1, -4, 7, -1, 5, GridBlastWorld.SOLID)
                .build();
        var baseShielded = baseOpen.toBuilder()
                .set(2, 0, 0, GridBlastWorld.SOLID)
                .set(2, 1, 0, GridBlastWorld.SOLID)
                .build();

        BlastWorldView mutableWorld = new BlastWorldView() {
            private BlastWorldView cur() { return wallPresent[0] ? baseShielded : baseOpen; }
            @Override public boolean isLoaded(int x, int y, int z) { return cur().isLoaded(x, y, z); }
            @Override public boolean isWithinBounds(int x, int y, int z) { return cur().isWithinBounds(x, y, z); }
            @Override public boolean isProtectedForTravel(int x, int y, int z) { return cur().isProtectedForTravel(x, y, z); }
            @Override public double supportTopY(int x, int y, int z) { return cur().supportTopY(x, y, z); }
            @Override public double ceilingBottomY(int x, int y, int z) { return cur().ceilingBottomY(x, y, z); }
            @Override public boolean occludesBlastRay(double wx, double wy, double wz) { return cur().occludesBlastRay(wx, wy, wz); }
            @Override public boolean isHazardFreeSpace(int x, int y, int z) { return cur().isHazardFreeSpace(x, y, z); }
            @Override public int blastOccluderType(int bx, int by, int bz) { return cur().blastOccluderType(bx, by, bz); }
            @Override public int voxelGeometryToken(int bx, int by, int bz) { return cur().voxelGeometryToken(bx, by, bz); }
            @Override public boolean isBoxCompletelyOpen(int x0, int y0, int z0, int x1, int y1, int z1) {
                return cur().isBoxCompletelyOpen(x0, y0, z0, x1, y1, z1);
            }
            @Override public long boxGeometryHash(int x0, int y0, int z0, int x1, int y1, int z1) {
                return cur().boxGeometryHash(x0, y0, z0, x1, y1, z1);
            }
        };

        // Enable alwaysVerifyBoxHash=true to defend against mutable in-place world views.
        BlastVisibilityCache safeCache = new BlastVisibilityCache(256, true);
        SnapshotHeader sameHeader = freshHeader();
        safeCache.syncSnapshot(sameHeader, mutableWorld);

        // Call 1 (shield intact): 0.0 exposure & 0.0 damage cached.
        var d1 = MinecraftBlastPhysics.evaluateSingleEpicenter(0.5, 0.5, 0.5, 3.0, 3.5, 0.0, 0.5,
                mutableWorld, null, sameHeader, safeCache);
        assertEquals(0.0, d1.rawDamage(), 1e-6);

        // Call 2 (shield still intact, same header): cache HIT!
        var d2 = MinecraftBlastPhysics.evaluateSingleEpicenter(0.5, 0.5, 0.5, 3.0, 3.5, 0.0, 0.5,
                mutableWorld, null, sameHeader, safeCache);
        assertEquals(0.0, d2.rawDamage(), 1e-6);
        assertEquals(1L, safeCache.hits());

        // NOW break the wall IN-PLACE without changing SnapshotHeader revision!
        wallPresent[0] = false;
        var d3 = MinecraftBlastPhysics.evaluateSingleEpicenter(0.5, 0.5, 0.5, 3.0, 3.5, 0.0, 0.5,
                mutableWorld, null, sameHeader, safeCache);
        assertTrue(d3.rawDamage() > 10.0 && d3.exposure() > 0.99,
                "World-change-safe cache MUST detect in-place wall break and NEVER return stale 0.0 exposure!");
        assertEquals(1L, safeCache.hashInvalidations());

        // Also test planner-level replanning on broken shield: previously ALREADY_SAFE -> now must actively escape!
        var planner = new Bounded3DSpatioTemporalPlanner(
                Bounded3DSpatioTemporalPlanner.SearchMode.EXACT_SPATIOTEMPORAL, 1.0, safeCache);
        var threat = new BlastThreat(11, 0.5, 0.0, 0.5, 0, 0, 0, 3.0, 18, 22, 0.12, false);
        wallPresent[0] = true;
        var req = new EscapeRequest(sameHeader, groundedPlayer(new VoxelPos(3, 0, 0), 0.0, 3, false),
                List.of(threat), mutableWorld, TEST_BUDGET, 2, 4, 0.5);
        // Moving threat peeks laterally around 1-block shield -> even with wallPresent, check dynamic mutation:
        var threatStatic = new BlastThreat(12, 0.5, 0.0, 0.5, 0, 0, 0, 3.0, 18, 22, 0.0, false);
        var reqStatic = new EscapeRequest(sameHeader, groundedPlayer(new VoxelPos(3, 0, 0), 0.0, 3, false),
                List.of(threatStatic), mutableWorld, TEST_BUDGET, 2, 4, 0.5);
        assertEquals(EscapeStatus.ALREADY_SAFE, planner.plan(reqStatic).status());
        wallPresent[0] = false; // wall destroyed in-place!
        EscapePlanResult replanned = planner.plan(reqStatic);
        assertEquals(EscapeStatus.SAFE_ESCAPE_FOUND, replanned.status(),
                "Planner with safe visibility cache must detect destroyed shield and plan escape");
        assertFalse(replanned.trajectory().isEmpty());
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S12: Directed A* Heuristic Ablation (Exact vs Inadmissible Weighted A*)

    @Test
    void syntheticS12_directedAStarAblation_admissiblePreservesCoverOptimalityWhileInadmissibleCanLose() {
        // [SYNTHETIC] Two-option arena (full TEST_BUDGET, no artificial node cap!):
        // - Player at (0,0,0), stationary creeper at (0.5, 0.0, 2.5) (distance 2.0).
        // - Direction -Z (straight away) is an open corridor: requires 4 blocks to (0,0,-4) (dist=6.0 -> 17 ticks!).
        // - Direction +Z (step briefly closer to (0,0,1)!) then +X behind blast shield (1..3, 0..3, 2) reaches
        //   0.0 HP full cover at (2,0,1) in ONLY 13 ticks!
        // Because h_dist(0,0,1) = 17 > true remaining 8 ticks, h_dist is INADMISSIBLE in terrain with cover:
        // WEIGHTED_ASTAR (w=1.5) expands -Z first, settles on the slower 17-tick open retreat, and misses 13t cover!
        var b = new GridBlastWorld.Builder(-4, -2, -8, 12, 8, 16);
        b.fill(-4, -1, -8, 7, -1, 7, GridBlastWorld.SOLID);
        b.fill(-1, 0, -8, -1, 3, 7, GridBlastWorld.SOLID); // left wall along full corridor
        b.fill(1, 0, -8, 1, 3, 0, GridBlastWorld.SOLID);   // right corridor wall (forces -Z open retreat OR +Z jog to cover!)
        b.fill(1, 0, 2, 3, 3, 2, GridBlastWorld.SOLID);    // blast shield pillar
        b.fill(3, 0, 0, 3, 3, 2, GridBlastWorld.SOLID);    // outer right wall
        var world = b.build();

        var threat = new BlastThreat(13, 0.5, 0.0, 2.5, 0, 0, 0, 3.0, 20, 24, 0.0, false);
        var req = new EscapeRequest(freshHeader(), groundedPlayer(new VoxelPos(0, 0, 0), 0.0, 3, false),
                List.of(threat), world, TEST_BUDGET, 2, 4, 0.5);

        var exact = new Bounded3DSpatioTemporalPlanner(
                Bounded3DSpatioTemporalPlanner.SearchMode.EXACT_SPATIOTEMPORAL, 1.0, null);
        var weighted = new Bounded3DSpatioTemporalPlanner(
                Bounded3DSpatioTemporalPlanner.SearchMode.WEIGHTED_ASTAR_INADMISSIBLE, 1.5, null);

        EscapePlanResult rExact = exact.plan(req);
        EscapePlanResult rWeighted = weighted.plan(req);
        printComparison("[SYNTHETIC] S12: Directed A* Ablation (Fast 13t Cover vs Slower 17t Open Retreat)",
                List.of(rExact, rWeighted));

        assertEquals(EscapeStatus.SAFE_ESCAPE_FOUND, rExact.status());
        assertEquals(13, rExact.arrivalTicks(),
                "EXACT_SPATIOTEMPORAL must preserve optimal 13-tick non-convex cover escape");
        assertTrue(rWeighted.arrivalTicks() >= rExact.arrivalTicks(),
                "Weighted A* cannot beat exact optimal arrival time (and loses optimality on non-convex cover)");
        assertTrue(rWeighted.arrivalTicks() > rExact.arrivalTicks(),
                "Counterexample: inadmissible w=1.5 distance heuristic settles on slower open retreat instead of 13t cover");
    }

    // ------------------------------------------------------------------ [SYNTHETIC] S13: Moving Threat Corner-Peek Safety & Strict Time Budget

    @Test
    void syntheticS13_movingThreatCornerPeekAndTightTimeBudgetSafety() {
        // [SYNTHETIC] Thin 1-block pillar at (1,0..1,0) between creeper at (0.5,0,0.5) (mobSpeed=0.12)
        // and player at (3,0,0) (2 blocks behind pillar: stationary exposure=0.0, but lateral creep peeks around!).
        var b = new GridBlastWorld.Builder(-6, -2, -6, 15, 6, 15);
        b.fill(-6, -1, -6, 8, -1, 8, GridBlastWorld.SOLID);
        b.set(1, 0, 0, GridBlastWorld.SOLID);
        b.set(1, 1, 0, GridBlastWorld.SOLID);
        var world = b.build();

        var staticBehind = MinecraftBlastPhysics.evaluateSingleEpicenter(0.5, 0.5, 0.5, 3.0, 3.5, 0.0, 0.5, world, null);
        assertEquals(0.0, staticBehind.rawDamage(), 1e-6, "Stationary creeper is fully occluded by 1-block pillar");

        var movingCreeper = new BlastThreat(14, 0.5, 0.0, 0.5, 0, 0, 0, 3.0, 16, 22, 0.12, false);
        var req = new EscapeRequest(freshHeader(), groundedPlayer(new VoxelPos(3, 0, 0), 0.0, 3, false),
                List.of(movingCreeper), world, TEST_BUDGET, 2, 4, 0.5);

        EscapePlanResult r = ST_3D.plan(req);
        assertTrue(r.standStillWorstDamage() > 2.0,
                "Moving threat lateral corner-peek probe must expose 1-block pillar vulnerability");
        assertEquals(EscapeStatus.SAFE_ESCAPE_FOUND, r.status());
        assertFalse(r.trajectory().isEmpty(), "Player must actively escape rather than trusting thin 1-block pillar");

        // Verify strict ComputeBudget time cap (1 nanosecond) cleanly triggers budget exhaustion without throwing.
        var zeroTimeBudget = new ComputeBudget(1L, 60_000, 512);
        var reqTimeout = new EscapeRequest(freshHeader(), groundedPlayer(new VoxelPos(3, 0, 0), 0.0, 3, false),
                List.of(movingCreeper), world, zeroTimeBudget, 2, 4, 0.5);
        EscapePlanResult rTimeout = ST_3D.plan(reqTimeout);
        assertTrue(rTimeout.budgetExhausted());
        assertTrue(rTimeout.reason().contains("MAX_TIME"),
                "Expected MAX_TIME budget exhaustion reason, got: " + rTimeout.reason());
    }

    private static void printComparison(String title, List<EscapePlanResult> results) {
        System.out.println("\n--- " + title + " ---");
        System.out.printf(Locale.ROOT, "%-26s | %-22s | Stand | Worst | Term  | Exp  | Arr | Nodes | Ops%n",
                "Algorithm", "Status");
        for (var r : results) {
            System.out.printf(Locale.ROOT, "%-26s | %-22s | %5.1f | %5.1f | %5.1f | %4.2f | %3d | %5d | %5d%n",
                    r.algorithm(), r.status(), r.standStillWorstDamage(), r.plannedWorstCaseDamage(),
                    r.plannedTerminalDamage(), r.plannedTerminalExposure(), r.arrivalTicks(),
                    r.nodesExpanded(), r.opsConsumed());
        }
    }
}
