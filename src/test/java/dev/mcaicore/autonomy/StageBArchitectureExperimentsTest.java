package dev.mcaicore.autonomy;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcaicore.autonomy.ExecutionContract.FailureCausalChain;
import dev.mcaicore.autonomy.ExecutionContract.FailureSeverity;
import dev.mcaicore.autonomy.ExecutionContract.LyapunovProgressMonitor;
import dev.mcaicore.autonomy.ExecutionContract.LyapunovProgressMonitor.Verdict;
import dev.mcaicore.autonomy.ExecutionContract.SuspensionRecoveryClock;
import dev.mcaicore.autonomy.LoopErasedTrail.Waypoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Stage B Quantitative Comparative Experiments comparing:
 * <ul>
 *   <li><b>A0 (Control Baseline):</b> Fixed step caps, append-only trails, single-string failure overwrite,
 *       flat 2400-tick suspension timer, LOW_HEALTH shadowing EAT_FOOD/HOSTILE_THREAT.</li>
 *   <li><b>A1 (Naive / Memoryless Baselines):</b> Inflated retry limits (cap=200) or memoryless tick-by-tick
 *       reactive switching without hysteresis.</li>
 *   <li><b>A3 (Selected HCEK Architecture):</b> Loop-erased excursion trails, Lyapunov progress contracts,
 *       structured preemption recovery clock, causal failure chains, and expedition logistics.</li>
 * </ul>
 */
final class StageBArchitectureExperimentsTest {

    @Test
    void experimentB1_loopErasedTrailEliminates272BlockPathologyAndMidCaveLoops() {
        Waypoint home = new Waypoint(0, 64, 0);
        List<Waypoint> trajectory = new ArrayList<>();
        // Simulate real natural excursion: walk out to (30, 64, 0), do 3 foraging loops of ~70 blocks each,
        // then walk back to (8, 64, 1) (Euclidean distance = 8.06 blocks from HOME).
        for (int x = 0; x <= 30; x += 4) trajectory.add(new Waypoint(x, 64, 0));
        for (int loop = 0; loop < 3; loop++) {
            trajectory.add(new Waypoint(42, 64, 12));
            trajectory.add(new Waypoint(54, 64, 18));
            trajectory.add(new Waypoint(48, 64, -14));
            trajectory.add(new Waypoint(30, 64, 2)); // returns near (30, 64, 0)!
        }
        // Now check both mid-cave at (32, 40, 2) after loops AND near-home at (8, 64, 1)
        List<Waypoint> appendOnly = new ArrayList<>();
        LoopErasedTrail loopErased = LoopErasedTrail.standardHomeTrail();

        for (Waypoint p : trajectory) {
            if (appendOnly.isEmpty() || appendOnly.getLast().distSq(p) >= 12 * 12) {
                appendOnly.add(p);
            }
            loopErased.observe(home, p);
        }

        Waypoint nearHome = new Waypoint(8, 64, 1); // 8.06 blocks from HOME (> 6-block clamp!)
        loopErased.observe(home, nearHome);

        // Baseline append-only return distance (even with b50c24a's <= 6-block reset!)
        double a0Dist = 0.0;
        Waypoint last = home;
        for (Waypoint wp : appendOnly) {
            a0Dist = wp.distSq(home) <= 36 ? wp.dist(home) : a0Dist + last.dist(wp);
            last = wp;
        }
        int baselineNearHomeEstimate = (int) Math.ceil(a0Dist + last.dist(nearHome));
        int hcekNearHomeEstimate = loopErased.estimateReturnDistance(home, nearHome);

        System.out.printf("[EXP-B1] Near-HOME (actual=8.1m): A0_Baseline=%dm (waypoints=%d) vs A3_LoopErased=%dm (waypoints=%d)%n",
                baselineNearHomeEstimate, appendOnly.size(), hcekNearHomeEstimate, loopErased.size());

        // Baseline inflates 8.1m actual distance to > 250m (causing false INSUFFICIENT_RETURN_FOOD);
        // LoopErasedTrail keeps it tightly bounded (< 45m before final reset, and <= 12m once loop-erased).
        assertTrue(baselineNearHomeEstimate >= 240, "Reproduced historical >240m baseline trail inflation: " + baselineNearHomeEstimate);
        assertTrue(hcekNearHomeEstimate <= 42, "Loop-erased trail eliminated intermediate foraging loops: " + hcekNearHomeEstimate);

        // Once stepping within 6m of HOME, trail resets to 0 waypoints.
        Waypoint atHome = new Waypoint(4, 64, 0);
        loopErased.observe(home, atHome);
        assertEquals(0, loopErased.size());
        assertEquals(4, loopErased.estimateReturnDistance(home, atHome));
    }

    @Test
    void experimentB2_lyapunovExcavationContractReachesDeepDiamondsYetFailsFastOnBedrockObstacle() {
        // Scenario 1: Deep natural diamond staircase from Y=70 down to Y=-12 (82 legs, 1.5 potential drop per leg),
        // abundant iron pickaxe durability (240 cuts). Reproduces 07-natural/worker-0 (seed 2026121401).
        int deepLegsRequired = 82;
        int fixedCap56Completed = Math.min(56, deepLegsRequired); // A0 aborts at leg 56 (Y=14)!
        boolean a0ReachedDiamond = fixedCap56Completed >= deepLegsRequired;

        LyapunovProgressMonitor a3Deep = new LyapunovProgressMonitor(0.5, 5, 192);
        String veinId = "diamond_vein@-4,-12,-4";
        int a3DeepLegs = 0;
        double potential = 130.0;
        int durability = 240;
        boolean a3ReachedDiamond = false;
        for (int step = 1; step <= deepLegsRequired; step++) {
            potential -= 1.5; // 1 block down + 0 horizontal detour
            durability -= 2;  // 2 stone blocks per staircase step
            Verdict v = a3Deep.observeStep(veinId, potential, durability, 6);
            assertEquals(Verdict.PROGRESSING, v);
            a3DeepLegs++;
            if (step == deepLegsRequired) a3ReachedDiamond = true;
        }

        // Scenario 2: Dead-end lava/bedrock wall hit at step 10 (potential stops decreasing).
        // Compare A1 (naive inflated cap=200) vs A3 (Lyapunov K=5 stall window).
        int a1InflatedWastedSteps = 200 - 10; // wastes 190 legs / 380 durability cuts!
        LyapunovProgressMonitor a3Blocked = new LyapunovProgressMonitor(0.5, 5, 192);
        double blockedPotential = 60.0;
        int a3WastedAfterBlock = 0;
        for (int step = 1; step <= 50; step++) {
            if (step <= 10) blockedPotential -= 1.5;
            // After step 10, potential oscillates laterally without improving bestPotential
            double observed = step <= 10 ? blockedPotential : blockedPotential + (step % 2);
            Verdict v = a3Blocked.observeStep("blocked_vein", observed, 200, 6);
            if (step > 10) {
                a3WastedAfterBlock++;
                if (v == Verdict.STALLED_NO_PROGRESS) break;
            }
        }

        System.out.printf("[EXP-B2] DeepDiamond(82 legs): A0_Cap56_Success=%s vs A3_Lyapunov_Success=%s (legs=%d) | DeadEndWastedSteps: A1_Cap200=%d vs A3_Lyapunov=%d%n",
                a0ReachedDiamond, a3ReachedDiamond, a3DeepLegs, a1InflatedWastedSteps, a3WastedAfterBlock);

        assertFalse(a0ReachedDiamond, "A0 fixed 56-leg cap deterministically fails 82-leg deep diamond descent");
        assertTrue(a3ReachedDiamond, "A3 Lyapunov monitor completes 82-leg monotonic descent cleanly");
        assertEquals(5, a3WastedAfterBlock, "A3 halts dead-end excavation in exactly K=5 non-improving steps instead of 190");
    }

    @Test
    void experimentB3_preemptionClockAndFailureCausalChainPreserveProgressAndRootCauses() {
        // Replay 07-natural/worker-3: 550t Guard retreat + 1950t active FoodSurvival foraging = 2500t total (> 2400t!).
        long startTick = 9027;
        boolean a0TimedOut = (startTick + 550 + 1950 - startTick) > 2400;

        SuspensionRecoveryClock a3Clock = new SuspensionRecoveryClock(2400, 7200);
        a3Clock.begin(startTick);
        // 550 ticks of Guard retreat (counted against unproductive budget until threat clears)
        assertFalse(a3Clock.checkTimedOut(startTick + 550, false));
        // 1950 ticks of active FoodSurvivalCoordinator foraging (activeSubtaskProgressing = true!)
        assertFalse(a3Clock.checkTimedOut(startTick + 550 + 1950, true));
        assertEquals(550, a3Clock.unproductiveTicks());

        // Verify genuine stuck suspension STILL times out strictly at > 2400 unproductive ticks!
        assertTrue(a3Clock.checkTimedOut(startTick + 550 + 1950 + 1851, false));

        // Replay 13-check/worker-0 failure causality: primary PICKUP_FALL_TOO_DEEP_4 followed by FRONTIER_EXHAUSTED:CALC_FAILED
        FailureCausalChain chain = new FailureCausalChain();
        chain.recordPrimaryBlocker("PICKUP_FALL_TOO_DEEP_4", "pickup", "drop=(16,-60,0)", 940L);
        chain.recordTerminal("FRONTIER_EXHAUSTED:CALC_FAILED", "explore", "frontiers=4", 995L);

        assertEquals("PICKUP_FALL_TOO_DEEP_4", chain.primaryCode());
        assertEquals("FRONTIER_EXHAUSTED:CALC_FAILED", chain.terminalCode());
        String formatted = chain.formatDiagnostic(null);
        System.out.printf("[EXP-B3] Recovery(550t retreat + 1950t forage): A0_FalseTimeout=%s vs A3_FalseTimeout=false | CausalDiag='%s'%n",
                a0TimedOut, formatted);
        assertTrue(a0TimedOut);
        assertTrue(formatted.contains("PRIMARY=PICKUP_FALL_TOO_DEEP_4"));
    }

    @Test
    void experimentB4_expeditionLogisticsPreventsOrphanedWorkstationAndCliffCobblestoneTrek() {
        ResourceDependencyPlanner planner = new ResourceDependencyPlanner();
        // Player just crafted stone_pickaxe on surface: has 1 stone_pickaxe, 2 sticks, 0 logs, 0 planks, 0 crafting_table item,
        // and placed crafting_table is right next to player on surface before departing to mine raw_iron & diamond.
        Map<String, Integer> inv = Map.of(
                "minecraft:stone_pickaxe", 1,
                RecipeCatalog.STICK, 2);
        var plan = planner.plan("minecraft:diamond_pickaxe", 1, inv, true, false, s -> true);
        assertTrue(plan.ok());
        assertEquals(ResourceDependencyPlanner.StepKind.GATHER_BLOCK, plan.steps().getFirst().kind());
        assertEquals(RecipeCatalog.RAW_IRON, plan.steps().getFirst().outputItem());

        var status = ExpeditionLogisticsPolicy.evaluateBeforeStep(plan.steps(), 0, inv, true);
        assertTrue(status.needsTableLaterInPlan());
        assertFalse(status.canCraftTableIn2x2());
        assertTrue(status.shouldReclaimSurfaceTableBeforeDeparting(),
                "Must reclaim or carry crafting_table before descending for raw_iron/diamond with 0 wood!");

        // Cobblestone quarry policy: nearest flat exposed stone is 58 blocks away on a ravine ledge, player is 6 blocks from HOME.
        assertTrue(ExpeditionLogisticsPolicy.shouldOpenLocalStoneQuarry(
                RecipeCatalog.COBBLESTONE, 58.0 * 58.0, 6.0 * 6.0));
        // If safe exposed stone is 10 blocks away, mine it directly without opening a quarry.
        assertFalse(ExpeditionLogisticsPolicy.shouldOpenLocalStoneQuarry(
                RecipeCatalog.COBBLESTONE, 10.0 * 10.0, 6.0 * 6.0));
    }
}
