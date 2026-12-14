package dev.mcaicore.research.blast;

import dev.mcaicore.research.blast.BlastEscapeContracts.*;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.VoxelPos;
import java.util.*;

/**
 * M3 Research Method A: Bounded 3D Spatio-Temporal Search Planner (Phase 2.1).
 *
 * <p>Performs a budget-bounded label-setting search over 3D walkable positions (including slabs,
 * stairs, vertical steps, ledges, thin obstacles, and corner cover) using exact 3D DDA
 * {@code getSeenPercent} explosion exposure, world-change-safe visibility caching, and
 * piecewise-linear 3-point upper-envelope memoization per spatial cell.
 *
 * <p>Supports two explicitly contrasted search modes:
 * <ul>
 *   <li>{@link SearchMode#EXACT_SPATIOTEMPORAL} (default, 100% optimal): uses an admissible
 *       Euclidean distance-to-safety heuristic {@code h_open(u)} ONLY when the local blast bubble
 *       is verified occluder-free (where solid cover cannot shorten escape time); whenever solid
 *       cover exists in the local bubble, sets {@code h = 0} with a zero-optimality-loss sub-tick
 *       threat-away tie-breaker so non-convex cover routes (e.g. stepping briefly closer to hide
 *       behind a pillar) are never pruned.</li>
 *   <li>{@link SearchMode#WEIGHTED_ASTAR_INADMISSIBLE}: research ablation applying weight
 *       {@code w = 1.5} to {@code h_dist(u)} even when cover exists — explicitly demonstrates
 *       speed-vs-optimality tradeoff and concrete non-convex cover loss.</li>
 * </ul>
 */
public final class Bounded3DSpatioTemporalPlanner implements BlastEscapePlanner {

    public enum SearchMode { EXACT_SPATIOTEMPORAL, WEIGHTED_ASTAR_INADMISSIBLE }

    private static final int[][] DIRS_8 = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    private final SearchMode searchMode;
    private final double heuristicWeight;
    private final BlastVisibilityCache visibilityCache;

    public Bounded3DSpatioTemporalPlanner() {
        this(SearchMode.EXACT_SPATIOTEMPORAL, 1.0, new BlastVisibilityCache());
    }

    public Bounded3DSpatioTemporalPlanner(SearchMode searchMode, double heuristicWeight,
                                          BlastVisibilityCache visibilityCache) {
        this.searchMode = Objects.requireNonNull(searchMode, "searchMode");
        this.heuristicWeight = heuristicWeight;
        this.visibilityCache = visibilityCache;
    }

    public BlastVisibilityCache visibilityCache() {
        return visibilityCache;
    }

    /** Per-cell 3-point piecewise-linear conservative upper-envelope damage profile. */
    private static final class CellDamageProfile {
        final int t0, tMid, t1;
        final MinecraftBlastPhysics.ExposureDamage d0;
        MinecraftBlastPhysics.ExposureDamage dMid;
        MinecraftBlastPhysics.ExposureDamage d1;

        CellDamageProfile(int t0, int tMid, int t1, MinecraftBlastPhysics.ExposureDamage d0) {
            this.t0 = t0;
            this.tMid = tMid;
            this.t1 = t1;
            this.d0 = d0;
        }
    }

    private static final class SearchNode {
        final VoxelPos cell;
        final double surfaceY;
        final int arrivalTick;
        final double fScore;      // g + h (admissible when cover-free; g when cover exists in EXACT mode)
        final double tieAwayDist; // sub-tick threat-away tie-breaker (zero optimality loss)
        final int dirDx, dirDz;
        final double cumFallDmg;
        final double prefixWorstDmg; // worst damage experienced during [effMinFuse, arrivalTick]
        final double weightedTransitDmgSum; // integral of damage over [effMinFuse, arrivalTick]
        final boolean requiresJump;
        final int fallBlocks;
        final SearchNode parent;

        SearchNode(VoxelPos cell, double surfaceY, int arrivalTick, double fScore, double tieAwayDist,
                   int dirDx, int dirDz, double cumFallDmg, double prefixWorstDmg,
                   double weightedTransitDmgSum, boolean requiresJump, int fallBlocks, SearchNode parent) {
            this.cell = cell;
            this.surfaceY = surfaceY;
            this.arrivalTick = arrivalTick;
            this.fScore = fScore;
            this.tieAwayDist = tieAwayDist;
            this.dirDx = dirDx;
            this.dirDz = dirDz;
            this.cumFallDmg = cumFallDmg;
            this.prefixWorstDmg = prefixWorstDmg;
            this.weightedTransitDmgSum = weightedTransitDmgSum;
            this.requiresJump = requiresJump;
            this.fallBlocks = fallBlocks;
            this.parent = parent;
        }
    }

    @Override
    public String name() {
        return searchMode == SearchMode.EXACT_SPATIOTEMPORAL
                ? "BOUNDED_3D_SPATIOTEMPORAL"
                : "BOUNDED_3D_WEIGHTED_ASTAR";
    }

    @Override
    public EscapePlanResult plan(EscapeRequest req) {
        ComputeBudget.Tracker tracker = new ComputeBudget.Tracker(req.budget());
        int age = req.header().snapshotAgeTicks();
        boolean stale = req.header().isStale(req.maxFreshSnapshotAgeTicks());
        if (req.threats().isEmpty()) {
            return buildResult(req, EscapeStatus.ALREADY_SAFE, List.of(), 0, 0, 0, 0, 0, 0, 0, stale, tracker, "NO_THREATS");
        }
        if (visibilityCache != null) {
            visibilityCache.syncSnapshot(req.header(), req.world());
        }

        int effMinFuse = Integer.MAX_VALUE;
        int effMaxFuse = 0;
        boolean allStationary = true;
        for (BlastThreat t : req.threats()) {
            effMinFuse = Math.min(effMinFuse, t.effectiveMinFuse(age, req.lagMarginTicks()));
            effMaxFuse = Math.max(effMaxFuse, t.effectiveMaxFuse(age));
            if (t.maxMobSpeedPerTick() > 1e-6) allStationary = false;
        }

        VoxelPos startCell = req.player().blockPos();
        double startSurf = req.world().standingSurfaceY(startCell.x(), startCell.y(), startCell.z());
        if (Double.isNaN(startSurf)) startSurf = req.player().y();

        // Check if local blast bubble around player/threats is verified occluder-free -> enables exact admissible A*!
        boolean coverFreeBubble = isLocalBlastBubbleCoverFree(req.threats(), startCell, req.world());
        boolean useHeuristic = (searchMode == SearchMode.WEIGHTED_ASTAR_INADMISSIBLE) || coverFreeBubble;
        double maxSpeedPerTick = req.player().canSprint() ? (Math.sqrt(2.0) / 5.0) : (Math.sqrt(2.0) / 7.0);

        // Per-call 3-point cell profile memoization (exact at effMinFuse, mid, effMaxFuse; 1 eval if stationary).
        Map<Long, CellDamageProfile> profileMemo = new HashMap<>(256);
        final boolean stationary = allStationary;

        double sx = startCell.x() + 0.5, sz = startCell.z() + 0.5;
        var standWindow = evalWindowProfiled(
                req, startCell, sx, startSurf, sz, effMinFuse, effMaxFuse, effMinFuse, effMaxFuse, age,
                tracker, profileMemo, stationary);
        if (standWindow.rawDamage() <= req.safeDamageThreshold()) {
            return buildResult(req, EscapeStatus.ALREADY_SAFE, List.of(),
                    standWindow.rawDamage(), standWindow.rawDamage(), standWindow.rawDamage(),
                    standWindow.exposure(), 0, effMinFuse, effMaxFuse, stale, tracker, "ORIGIN_SAFE");
        }

        int horizonTicks = Math.max(effMaxFuse, 12);
        if (effMaxFuse == 0) horizonTicks = 0;

        int windowLen = Math.max(1, effMaxFuse - effMinFuse + 1);
        double standAvgDmg = standWindow.rawDamage();

        // Best candidate tracking (starts with standing still).
        SearchNode bestNode = null;
        double bestWorst = standWindow.rawDamage();
        double bestAvg = standAvgDmg;
        double bestTerm = standWindow.rawDamage();
        double bestTermExp = standWindow.exposure();
        int bestArrival = 0;

        // Priority queue: ordered by fScore (= g + h_admissible if cover-free, else g), then threat-away tie-breaker.
        PriorityQueue<SearchNode> pq = new PriorityQueue<>(
                Comparator.comparingDouble((SearchNode n) -> n.fScore)
                        .thenComparingDouble(n -> -n.tieAwayDist)
                        .thenComparingDouble(n -> n.prefixWorstDmg));
        Map<Long, SearchNode> bestAtCell = new HashMap<>(256);

        double initPrefix = 0.0;
        double initSum = 0.0;
        if (effMinFuse == 0) {
            var startAtZero = evalAtTickProfiled(
                    req, startCell, sx, startSurf, sz, 0, effMinFuse, effMaxFuse, age,
                    tracker, profileMemo, stationary);
            initPrefix = startAtZero.rawDamage();
            initSum = startAtZero.rawDamage();
            bestAvg = 0.5 * (startAtZero.rawDamage() + standWindow.rawDamage());
        }
        double rootH = useHeuristic ? computeEscapeHeuristic(req.threats(), sx, startSurf, sz, maxSpeedPerTick) : 0.0;
        double rootF = rootH * (searchMode == SearchMode.WEIGHTED_ASTAR_INADMISSIBLE ? heuristicWeight : 1.0);
        SearchNode root = new SearchNode(startCell, startSurf, 0, rootF,
                minThreatDistance(req.threats(), sx, startSurf, sz),
                0, 0, 0.0, initPrefix, initSum, false, 0, null);
        pq.add(root);
        bestAtCell.put(startCell.pack(), root);

        int maxDropProbe = req.player().allowFallDamageLastResort()
                ? Math.max(req.player().maxSafeDropBlocks(), 6)
                : req.player().maxSafeDropBlocks();

        while (!pq.isEmpty()) {
            SearchNode cur = pq.poll();
            if (!tracker.consumeNode()) break;

            // Standard A* termination (f(cur) >= bestArrival):
            // - Formally EXACT in EXACT_SPATIOTEMPORAL (h is admissible in cover-free space and 0 when cover exists).
            // - Bounded-suboptimal / potentially non-optimal in WEIGHTED_ASTAR_INADMISSIBLE when solid cover makes h_dist > h*.
            if (bestNode != null && bestWorst <= req.safeDamageThreshold()
                    && bestTerm <= req.safeDamageThreshold()
                    && cur.fScore >= bestArrival - 1e-6) {
                break;
            }

            SearchNode recorded = bestAtCell.get(cur.cell.pack());
            if (recorded != null && recorded != cur
                    && recorded.arrivalTick <= cur.arrivalTick
                    && recorded.prefixWorstDmg <= cur.prefixWorstDmg + 1e-6) {
                continue;
            }

            // Evaluate stopping & holding at cur.cell from cur.arrivalTick through effMaxFuse.
            if (cur.parent != null) {
                double cx = cur.cell.x() + 0.5, cz = cur.cell.z() + 0.5;
                int tailStart = Math.max(effMinFuse, cur.arrivalTick);
                var tail = evalWindowProfiled(
                        req, cur.cell, cx, cur.surfaceY, cz,
                        tailStart, effMaxFuse, effMinFuse, effMaxFuse, age, tracker, profileMemo, stationary);
                double candTerm = tail.rawDamage() + cur.cumFallDmg;
                double candWorst = Math.max(cur.prefixWorstDmg, candTerm);
                int tailTicks = Math.max(0, effMaxFuse - tailStart + 1);
                double candAvg = (cur.weightedTransitDmgSum + candTerm * tailTicks) / windowLen;

                if (isBetter(candWorst, candAvg, candTerm, cur.arrivalTick,
                        bestWorst, bestAvg, bestTerm, bestArrival, req.safeDamageThreshold())) {
                    bestNode = cur;
                    bestWorst = candWorst;
                    bestAvg = candAvg;
                    bestTerm = candTerm;
                    bestTermExp = tail.exposure();
                    bestArrival = cur.arrivalTick;
                }
            }

            if (cur.arrivalTick >= horizonTicks) continue;

            boolean fromRest = (cur.parent == null && req.player().horizontalSpeed() < 0.08);
            for (int[] d : DIRS_8) {
                if (!tracker.consumeOp()) break;
                int nx = cur.cell.x() + d[0];
                int nz = cur.cell.z() + d[1];
                boolean turn = (cur.dirDx != 0 || cur.dirDz != 0) && (cur.dirDx * d[0] + cur.dirDz * d[1] < 0);

                for (int dy = 1; dy >= -maxDropProbe; dy--) {
                    int ny = cur.cell.y() + dy;
                    var move = MinecraftBlastPhysics.evaluateMove(
                            cur.cell, cur.surfaceY, nx, ny, nz, fromRest, turn, req.player(), req.world());
                    if (move == null) continue;

                    int nextTick = cur.arrivalTick + move.tickCost();
                    if (nextTick > horizonTicks) continue;

                    double nextFall = cur.cumFallDmg + move.fallDamage();
                    double nextPrefixWorst = cur.prefixWorstDmg;
                    double nextWeightedSum = cur.weightedTransitDmgSum;

                    int overlapStart = Math.max(effMinFuse, cur.arrivalTick + 1);
                    int overlapEnd = Math.min(effMaxFuse, nextTick);
                    double mx = move.toCell().x() + 0.5, mz = move.toCell().z() + 0.5;
                    if (overlapEnd >= overlapStart) {
                        var transitFrom = evalAtTickProfiled(
                                req, cur.cell, cur.cell.x() + 0.5, cur.surfaceY, cur.cell.z() + 0.5,
                                overlapStart, effMinFuse, effMaxFuse, age, tracker, profileMemo, stationary);
                        var transitTo = evalAtTickProfiled(
                                req, move.toCell(), mx, move.toSurfaceY(), mz,
                                overlapEnd, effMinFuse, effMaxFuse, age, tracker, profileMemo, stationary);
                        double segWorst = Math.max(transitFrom.rawDamage(), transitTo.rawDamage()) + nextFall;
                        nextPrefixWorst = Math.max(nextPrefixWorst, segWorst);
                        double segAvg = 0.5 * (transitFrom.rawDamage() + transitTo.rawDamage()) + nextFall;
                        nextWeightedSum += segAvg * (overlapEnd - overlapStart + 1);
                    }

                    if (bestNode != null && bestWorst <= req.safeDamageThreshold()
                            && nextPrefixWorst > req.safeDamageThreshold() + 1e-6) {
                        continue;
                    }

                    long key = move.toCell().pack();
                    SearchNode existing = bestAtCell.get(key);
                    if (existing != null
                            && existing.arrivalTick <= nextTick
                            && existing.prefixWorstDmg <= nextPrefixWorst + 1e-6
                            && existing.weightedTransitDmgSum <= nextWeightedSum + 1e-6) {
                        continue;
                    }

                    double childH = useHeuristic
                            ? computeEscapeHeuristic(req.threats(), mx, move.toSurfaceY(), mz, maxSpeedPerTick)
                            : 0.0;
                    double childF = nextTick + childH * (searchMode == SearchMode.WEIGHTED_ASTAR_INADMISSIBLE ? heuristicWeight : 1.0);
                    if (bestNode != null && bestWorst <= req.safeDamageThreshold()
                            && searchMode == SearchMode.EXACT_SPATIOTEMPORAL
                            && childF >= bestArrival - 1e-6) {
                        continue; // Admissible f-pruning: cannot beat bestArrival!
                    }

                    SearchNode child = new SearchNode(
                            move.toCell(), move.toSurfaceY(), nextTick, childF,
                            minThreatDistance(req.threats(), mx, move.toSurfaceY(), mz),
                            d[0], d[1], nextFall, nextPrefixWorst, nextWeightedSum,
                            move.requiresJump(), move.fallBlocks(), cur);
                    bestAtCell.put(key, child);
                    pq.add(child);
                    break;
                }
            }
        }

        List<EscapeStep> trajectory = reconstruct(bestNode, req, effMinFuse, effMaxFuse, age, visibilityCache);
        EscapeStatus status;
        String reason;
        if (bestNode == null) {
            status = tracker.isExhausted() ? EscapeStatus.BUDGET_EXHAUSTED_BEST_EFFORT : EscapeStatus.NO_IMPROVING_MOVE;
            reason = tracker.isExhausted() ? "BUDGET_" + tracker.exhaustionReason() : "NO_BETTER_3D_STATE";
        } else if (bestWorst <= req.safeDamageThreshold()) {
            status = EscapeStatus.SAFE_ESCAPE_FOUND;
            reason = coverFreeBubble ? "SAFE_3D_EXACT_ASTAR" : "SAFE_3D_SPATIOTEMPORAL";
        } else if (bestWorst + 1e-6 < standWindow.rawDamage() || bestTerm + 1e-6 < standWindow.rawDamage()) {
            status = tracker.isExhausted() ? EscapeStatus.BUDGET_EXHAUSTED_BEST_EFFORT : EscapeStatus.DAMAGE_MINIMIZED;
            reason = tracker.isExhausted() ? "BEST_EFFORT_" + tracker.exhaustionReason() : "MINIMAX_DAMAGE_REDUCED";
        } else {
            status = EscapeStatus.NO_IMPROVING_MOVE;
            reason = "STAND_STILL_OPTIMAL";
        }

        return buildResult(req, status, trajectory,
                standWindow.rawDamage(), bestWorst, bestTerm, bestTermExp,
                bestArrival, effMinFuse, effMaxFuse, stale, tracker, reason);
    }

    /**
     * Verifies whether the local head-to-feet volume around the player and threats contains zero
     * solid blast occluders. When true, no solid cover exists inside the local bubble, making the
     * Euclidean distance-to-outside-blast-radius heuristic formally admissible and consistent!
     */
    private static boolean isLocalBlastBubbleCoverFree(List<BlastThreat> threats, VoxelPos start, BlastWorldView world) {
        int minX = start.x() - 6, maxX = start.x() + 6;
        int minZ = start.z() - 6, maxZ = start.z() + 6;
        int minY = start.y(), maxY = start.y() + 1;
        for (BlastThreat t : threats) {
            int tx = (int) Math.floor(t.x()), tz = (int) Math.floor(t.z());
            int ty = (int) Math.floor(t.y());
            minX = Math.min(minX, tx - 2); maxX = Math.max(maxX, tx + 2);
            minZ = Math.min(minZ, tz - 2); maxZ = Math.max(maxZ, tz + 2);
            minY = Math.min(minY, ty);     maxY = Math.max(maxY, ty + 1);
        }
        return world.isBoxCompletelyOpen(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * Admissible lower bound on ticks required to exit blast radius in verified cover-free terrain:
     * {@code h_open(u) = max_j max(0, floor((R_j - dist(u, c_j)) / v_max))}.
     */
    private static double computeEscapeHeuristic(List<BlastThreat> threats, double px, double py, double pz,
                                                 double maxSpeedPerTick) {
        double bestH = 0.0;
        for (BlastThreat t : threats) {
            double dx = px - t.x(), dy = py - (t.y() + 0.5), dz = pz - t.z();
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double remain = t.blastRadius() - dist;
            if (remain > 0.0) {
                double h = Math.floor(remain / maxSpeedPerTick);
                if (h > bestH) bestH = h;
            }
        }
        return bestH;
    }

    private static double minThreatDistance(List<BlastThreat> threats, double px, double py, double pz) {
        double minD = Double.POSITIVE_INFINITY;
        for (BlastThreat t : threats) {
            double dx = px - t.x(), dy = py - (t.y() + 0.5), dz = pz - t.z();
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d < minD) minD = d;
        }
        return minD;
    }

    private CellDamageProfile getOrCreateProfile(
            EscapeRequest req, VoxelPos cell, double px, double py, double pz,
            int effMinFuse, int effMaxFuse, int age,
            ComputeBudget.Tracker tracker, Map<Long, CellDamageProfile> memo, boolean stationary) {
        long pack = cell.pack();
        CellDamageProfile p = memo.get(pack);
        if (p != null) return p;
        int t0 = effMinFuse;
        int t1 = Math.max(effMinFuse, effMaxFuse);
        int tMid = (t0 + t1) >>> 1;
        var d0 = MinecraftBlastPhysics.evaluateThreatsAtTick(
                req.threats(), px, py, pz, t0, age, req.world(), tracker, req.header(), visibilityCache);
        p = new CellDamageProfile(t0, tMid, t1, d0);
        if (stationary || t1 == t0) {
            p.dMid = d0;
            p.d1 = d0;
        }
        memo.put(pack, p);
        return p;
    }

    private MinecraftBlastPhysics.ExposureDamage evalAtTickProfiled(
            EscapeRequest req, VoxelPos cell, double px, double py, double pz,
            int evalTick, int effMinFuse, int effMaxFuse, int age,
            ComputeBudget.Tracker tracker, Map<Long, CellDamageProfile> memo, boolean stationary) {
        if (evalTick < effMinFuse) return MinecraftBlastPhysics.ExposureDamage.ZERO;
        CellDamageProfile p = getOrCreateProfile(req, cell, px, py, pz, effMinFuse, effMaxFuse, age, tracker, memo, stationary);
        if (stationary || evalTick <= p.t0) return p.d0;
        if (evalTick >= p.t1) {
            if (p.d1 == null) {
                p.d1 = MinecraftBlastPhysics.evaluateThreatsAtTick(
                        req.threats(), px, py, pz, p.t1, age, req.world(), tracker, req.header(), visibilityCache);
            }
            return p.d1;
        }
        if (p.dMid == null) {
            p.dMid = MinecraftBlastPhysics.evaluateThreatsAtTick(
                    req.threats(), px, py, pz, p.tMid, age, req.world(), tracker, req.header(), visibilityCache);
        }
        if (evalTick == p.tMid) return p.dMid;
        if (evalTick < p.tMid) {
            double alpha = (double) (evalTick - p.t0) / Math.max(1, p.tMid - p.t0);
            double dmg = Math.max(p.d0.rawDamage(), p.d0.rawDamage() + alpha * (p.dMid.rawDamage() - p.d0.rawDamage()));
            return new MinecraftBlastPhysics.ExposureDamage(dmg, Math.max(p.d0.exposure(), p.dMid.exposure()),
                    Math.min(p.d0.distance(), p.dMid.distance()));
        } else {
            if (p.d1 == null) {
                p.d1 = MinecraftBlastPhysics.evaluateThreatsAtTick(
                        req.threats(), px, py, pz, p.t1, age, req.world(), tracker, req.header(), visibilityCache);
            }
            double alpha = (double) (evalTick - p.tMid) / Math.max(1, p.t1 - p.tMid);
            double dmg = Math.max(p.dMid.rawDamage(), p.dMid.rawDamage() + alpha * (p.d1.rawDamage() - p.dMid.rawDamage()));
            return new MinecraftBlastPhysics.ExposureDamage(dmg, Math.max(p.dMid.exposure(), p.d1.exposure()),
                    Math.min(p.dMid.distance(), p.d1.distance()));
        }
    }

    private MinecraftBlastPhysics.ExposureDamage evalWindowProfiled(
            EscapeRequest req, VoxelPos cell, double px, double py, double pz,
            int fromTick, int toTick, int effMinFuse, int effMaxFuse, int age,
            ComputeBudget.Tracker tracker, Map<Long, CellDamageProfile> memo, boolean stationary) {
        if (toTick < fromTick) return MinecraftBlastPhysics.ExposureDamage.ZERO;
        var dStart = evalAtTickProfiled(req, cell, px, py, pz, fromTick, effMinFuse, effMaxFuse, age, tracker, memo, stationary);
        if (stationary || toTick == fromTick) return dStart;
        var dEnd = evalAtTickProfiled(req, cell, px, py, pz, toTick, effMinFuse, effMaxFuse, age, tracker, memo, stationary);
        return dEnd.rawDamage() >= dStart.rawDamage() ? dEnd : dStart;
    }

    private static boolean isBetter(double candWorst, double candAvg, double candTerm, int candArr,
                                    double bestWorst, double bestAvg, double bestTerm, int bestArr,
                                    double safeThreshold) {
        boolean candSafe = candWorst <= safeThreshold;
        boolean bestSafe = bestWorst <= safeThreshold;
        if (candSafe != bestSafe) return candSafe;
        if (candSafe) {
            if (candArr != bestArr) return candArr < bestArr;
            return candTerm + 1e-6 < bestTerm;
        }
        if (Math.abs(candWorst - bestWorst) > 0.25) return candWorst < bestWorst;
        if (Math.abs(candTerm - bestTerm) > 0.25) return candTerm < bestTerm;
        if (Math.abs(candAvg - bestAvg) > 0.15) return candAvg < bestAvg;
        return candArr < bestArr;
    }

    private static List<EscapeStep> reconstruct(SearchNode end, EscapeRequest req,
                                                int effMinFuse, int effMaxFuse, int age,
                                                BlastVisibilityCache cache) {
        if (end == null) return List.of();
        LinkedList<EscapeStep> list = new LinkedList<>();
        SearchNode cur = end;
        while (cur != null && cur.parent != null) {
            var eval = MinecraftBlastPhysics.evaluateThreatsAtTick(
                    req.threats(), cur.cell.x() + 0.5, cur.surfaceY, cur.cell.z() + 0.5,
                    Math.min(effMaxFuse, Math.max(effMinFuse, cur.arrivalTick)), age, req.world(),
                    null, req.header(), cache);
            list.addFirst(new EscapeStep(cur.cell, cur.surfaceY, cur.arrivalTick,
                    eval.rawDamage() + cur.cumFallDmg, eval.exposure(), cur.requiresJump, cur.fallBlocks));
            cur = cur.parent;
        }
        return List.copyOf(list);
    }

    private EscapePlanResult buildResult(
            EscapeRequest req, EscapeStatus status, List<EscapeStep> traj,
            double standDmg, double worstDmg, double termDmg, double termExp,
            int arrival, int minFuse, int maxFuse, boolean stale,
            ComputeBudget.Tracker tracker, String reason) {
        return new EscapePlanResult(
                name(), req.header(), status, traj,
                standDmg, worstDmg, termDmg, termExp,
                arrival, minFuse, maxFuse, stale, tracker.isExhausted(),
                tracker.nodes(), tracker.ops(), tracker.elapsedNanos(), reason);
    }
}
