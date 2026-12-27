package dev.mcaicore.research.blast;

import dev.mcaicore.research.blast.BlastEscapeContracts.*;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.VoxelPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Simple baseline blast escape planners for apples-to-apples comparison against M3 research algorithms:
 * <ul>
 *   <li>{@link Mode#FLAT_2D}: 8 fixed flat rays (dy=0), modeling current {@code LocalEscape.java}.</li>
 *   <li>{@link Mode#SIMPLE_3D_RAY}: strongest simple baseline — 8 cardinal/diagonal rays following
 *       3D steps (dy in {-1, 0, +1}) without graph branching or multi-ray exposure DP.</li>
 * </ul>
 */
public final class SimpleRayEscapeBaseline implements BlastEscapePlanner {

    public enum Mode { FLAT_2D, SIMPLE_3D_RAY }

    private static final int[][] DIRS_8 = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    private final Mode mode;

    public SimpleRayEscapeBaseline(Mode mode) {
        this.mode = Objects.requireNonNull(mode, "mode");
    }

    @Override
    public String name() {
        return mode == Mode.FLAT_2D ? "BASELINE_FLAT_2D_RAY" : "BASELINE_SIMPLE_3D_RAY";
    }

    @Override
    public EscapePlanResult plan(EscapeRequest req) {
        ComputeBudget.Tracker tracker = new ComputeBudget.Tracker(req.budget());
        int age = req.header().snapshotAgeTicks();
        boolean stale = req.header().isStale(req.maxFreshSnapshotAgeTicks());
        if (req.threats().isEmpty()) {
            return emptyResult(req, EscapeStatus.ALREADY_SAFE, 0.0, 0.0, 0.0, 0, 0, 0, stale, tracker, "NO_THREATS");
        }

        int effMinFuse = Integer.MAX_VALUE;
        int effMaxFuse = 0;
        for (BlastThreat t : req.threats()) {
            effMinFuse = Math.min(effMinFuse, t.effectiveMinFuse(age, req.lagMarginTicks()));
            effMaxFuse = Math.max(effMaxFuse, t.effectiveMaxFuse(age));
        }

        VoxelPos startCell = req.player().blockPos();
        double startSurface = req.world().standingSurfaceY(startCell.x(), startCell.y(), startCell.z());
        if (Double.isNaN(startSurface)) startSurface = req.player().y();

        double sx = startCell.x() + 0.5, sz = startCell.z() + 0.5;
        var standWorst = MinecraftBlastPhysics.evaluateWindowWorstCase(
                req.threats(), sx, startSurface, sz, effMinFuse, effMaxFuse, age, req.world(), tracker);
        if (standWorst.rawDamage() <= req.safeDamageThreshold()) {
            return emptyResult(req, EscapeStatus.ALREADY_SAFE, standWorst.rawDamage(),
                    standWorst.rawDamage(), standWorst.exposure(), 0, effMinFuse, effMaxFuse, stale, tracker, "ORIGIN_SAFE");
        }

        List<EscapeStep> bestTraj = List.of();
        double bestHeuristic = Double.NEGATIVE_INFINITY;
        double bestWorstDmg = standWorst.rawDamage();
        double bestTermDmg = standWorst.rawDamage();
        double bestTermExp = standWorst.exposure();
        int bestArrival = 0;

        double startAtZeroDmg = (effMinFuse == 0)
                ? MinecraftBlastPhysics.evaluateThreatsAtTick(
                        req.threats(), sx, startSurface, sz, 0, age, req.world(), tracker).rawDamage()
                : 0.0;
        int maxSteps = Math.max(1, Math.min(14, effMaxFuse / 3 + 2));

        for (int[] dir : DIRS_8) {
            if (!tracker.consumeOp()) break;
            VoxelPos cur = startCell;
            double curSurf = startSurface;
            int elapsed = 0;
            double cumFallDmg = 0.0;
            double prefixWorst = startAtZeroDmg;

            List<EscapeStep> raySteps = new ArrayList<>();
            boolean fromRest = req.player().horizontalSpeed() < 0.08;

            for (int step = 1; step <= maxSteps; step++) {
                if (!tracker.consumeNode()) break;
                int nx = cur.x() + dir[0];
                int nz = cur.z() + dir[1];
                MinecraftBlastPhysics.KinematicMove move = pickRayStep(cur, curSurf, nx, nz, fromRest, req);
                if (move == null) break;

                int nextTick = elapsed + move.tickCost();
                if (nextTick > effMaxFuse && effMaxFuse > 0) break;

                double mx = move.toCell().x() + 0.5, mz = move.toCell().z() + 0.5;
                var cellDmgAtArrival = MinecraftBlastPhysics.evaluateThreatsAtTick(
                        req.threats(), mx, move.toSurfaceY(), mz, nextTick, age, req.world(), tracker);
                // Simple baseline ray heuristic (like LocalEscape): distance gain + single-ray screen check.
                double distGain = cellDmgAtArrival.distance() - standWorst.distance();
                if (distGain < -0.15) break;

                cumFallDmg += move.fallDamage();
                // Account for half-open transit exposure (elapsed, nextTick] ∩ [effMinFuse, effMaxFuse] identically to ST_3D.
                int overlapStart = Math.max(effMinFuse, elapsed + 1);
                int overlapEnd = Math.min(effMaxFuse, nextTick);
                if (overlapEnd >= overlapStart) {
                    var transitFrom = MinecraftBlastPhysics.evaluateThreatsAtTick(
                            req.threats(), cur.x() + 0.5, curSurf, cur.z() + 0.5,
                            overlapStart, age, req.world(), tracker);
                    var transitTo = MinecraftBlastPhysics.evaluateThreatsAtTick(
                            req.threats(), mx, move.toSurfaceY(), mz,
                            overlapEnd, age, req.world(), tracker);
                    prefixWorst = Math.max(prefixWorst,
                            Math.max(transitFrom.rawDamage(), transitTo.rawDamage()) + cumFallDmg);
                }
                elapsed = nextTick;
                cur = move.toCell();
                curSurf = move.toSurfaceY();
                fromRest = false;

                raySteps.add(new EscapeStep(cur, curSurf, elapsed,
                        cellDmgAtArrival.rawDamage() + cumFallDmg, cellDmgAtArrival.exposure(),
                        move.requiresJump(), move.fallBlocks()));

                // Evaluate terminal worst-case damage if stopping at this step on the ray.
                var tailDmg = MinecraftBlastPhysics.evaluateWindowWorstCase(
                        req.threats(), mx, curSurf, mz,
                        Math.max(effMinFuse, elapsed), effMaxFuse, age, req.world(), tracker);
                double totalWorst = Math.max(prefixWorst, tailDmg.rawDamage() + cumFallDmg);
                double singleRayScreenBonus = isCenterScreened(req.threats(), mx, curSurf + 1.0, mz, req.world()) ? 4.0 : 0.0;
                double rayScore = distGain * 2.0 + singleRayScreenBonus - elapsed * 0.05;

                // Baseline chooses strictly by its own simple ray score (not peeking at full 45-ray physics!).
                if (rayScore > bestHeuristic) {
                    bestHeuristic = rayScore;
                    bestTraj = List.copyOf(raySteps);
                    bestWorstDmg = totalWorst;
                    bestTermDmg = tailDmg.rawDamage() + cumFallDmg;
                    bestTermExp = tailDmg.exposure();
                    bestArrival = elapsed;
                }
            }
        }

        EscapeStatus status;
        String reason;
        if (bestTraj.isEmpty()) {
            status = tracker.isExhausted() ? EscapeStatus.BUDGET_EXHAUSTED_BEST_EFFORT : EscapeStatus.NO_IMPROVING_MOVE;
            reason = mode == Mode.FLAT_2D ? "NO_FLAT_2D_RAY" : "NO_3D_RAY";
        } else if (bestWorstDmg <= req.safeDamageThreshold()) {
            status = EscapeStatus.SAFE_ESCAPE_FOUND;
            reason = "RAY_SAFE";
        } else if (bestWorstDmg + 1e-6 < standWorst.rawDamage() || bestTermDmg + 1e-6 < standWorst.rawDamage()) {
            status = tracker.isExhausted() ? EscapeStatus.BUDGET_EXHAUSTED_BEST_EFFORT : EscapeStatus.DAMAGE_MINIMIZED;
            reason = "RAY_REDUCED_DAMAGE";
        } else {
            status = EscapeStatus.NO_IMPROVING_MOVE;
            reason = "RAY_NOT_BETTER";
        }

        return new EscapePlanResult(
                name(), req.header(), status, bestTraj,
                standWorst.rawDamage(), bestWorstDmg, bestTermDmg, bestTermExp,
                bestArrival, effMinFuse, effMaxFuse, stale, tracker.isExhausted(),
                tracker.nodes(), tracker.ops(), tracker.elapsedNanos(), reason);
    }

    private MinecraftBlastPhysics.KinematicMove pickRayStep(
            VoxelPos cur, double curSurf, int nx, int nz, boolean fromRest, EscapeRequest req) {
        if (mode == Mode.FLAT_2D) {
            var m = MinecraftBlastPhysics.evaluateMove(
                    cur, curSurf, nx, cur.y(), nz, fromRest, false, req.player(), req.world());
            return (m != null && Math.abs(m.toSurfaceY() - curSurf) <= 0.05) ? m : null;
        }
        // SIMPLE_3D_RAY: probe dy in {0, +1, -1} (and -2 if allowed by player.maxSafeDropBlocks)
        int[] dys = {0, 1, -1, -2};
        for (int dy : dys) {
            if (dy < -req.player().maxSafeDropBlocks()) continue;
            var m = MinecraftBlastPhysics.evaluateMove(
                    cur, curSurf, nx, cur.y() + dy, nz, fromRest, false, req.player(), req.world());
            if (m != null) return m;
        }
        return null;
    }

    private static boolean isCenterScreened(List<BlastThreat> threats, double px, double py, double pz, BlastWorldView world) {
        for (BlastThreat t : threats) {
            if (!MinecraftBlastPhysics.isRayOccluded(t.x(), t.y() + 0.5, t.z(), px, py, pz, world)) {
                return false;
            }
        }
        return true;
    }

    private EscapePlanResult emptyResult(
            EscapeRequest req, EscapeStatus status, double standDmg, double planDmg, double exp,
            int arrival, int minFuse, int maxFuse, boolean stale, ComputeBudget.Tracker tracker, String reason) {
        return new EscapePlanResult(
                name(), req.header(), status, List.of(), standDmg, planDmg, planDmg, exp,
                arrival, minFuse, maxFuse, stale, tracker.isExhausted(),
                tracker.nodes(), tracker.ops(), tracker.elapsedNanos(), reason);
    }
}
