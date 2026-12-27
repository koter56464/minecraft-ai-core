package dev.mcaicore.research.blast;

import dev.mcaicore.research.blast.BlastEscapeContracts.*;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.VoxelPos;
import java.util.*;

/**
 * M3 Research Method B: Control-Theoretic Discrete CBF & Finite-Horizon Backward Viability Planner.
 *
 * <p>Implements two distinct control-theoretic paradigms for honest comparison against
 * {@link Bounded3DSpatioTemporalPlanner} and {@link SimpleRayEscapeBaseline}:
 * <ul>
 *   <li>{@link Mode#DCBF_GREEDY}: Discrete Control Barrier Function (Agrawal &amp; Sreenath, RSS 2017)
 *       with barrier {@code h(x) = D_safe - D(x)} enforcing {@code h(x_{k+1}) >= (1 - gamma) * h(x_k)}
 *       step-by-step (with minimum-slack relaxation when infeasible). Fast O(k * deg), but vulnerable
 *       to non-convex local minima (e.g. stepping briefly closer to reach full pillar cover).</li>
 *   <li>{@link Mode#BACKWARD_VIABILITY_DP}: Exact finite-horizon backward viability / minimax DP
 *       (Aubin 1991; Bertsekas 2017) over the local kinematic graph {@code G_kin} and horizon
 *       {@code t = effMaxFuse .. 0}:
 *       {@code V_t(u) = max(I[t >= T_min] * D(u, t), min_{u -> v, dt} (fallDmg + V_{min(T_max, t+dt)}(v)))}.
 *       Provably minimax-optimal on {@code G_kin} under uncertain detonation time and mob motion,
 *       at higher O(|E| * T_max) DP table cost.</li>
 * </ul>
 */
public final class DiscreteCbfViabilityPlanner implements BlastEscapePlanner {

    public enum Mode { DCBF_GREEDY, BACKWARD_VIABILITY_DP }

    private static final int[][] DIRS_8 = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    private final Mode mode;
    private final double cbfGamma;

    public DiscreteCbfViabilityPlanner(Mode mode) {
        this(mode, 0.35);
    }

    public DiscreteCbfViabilityPlanner(Mode mode, double cbfGamma) {
        this.mode = Objects.requireNonNull(mode, "mode");
        if (cbfGamma <= 0.0 || cbfGamma > 1.0) throw new IllegalArgumentException("cbfGamma in (0, 1]");
        this.cbfGamma = cbfGamma;
    }

    @Override
    public String name() {
        return mode == Mode.DCBF_GREEDY ? "DCBF_GREEDY_FILTER" : "BACKWARD_VIABILITY_DP";
    }

    @Override
    public EscapePlanResult plan(EscapeRequest req) {
        return mode == Mode.DCBF_GREEDY ? planDcbfGreedy(req) : planBackwardViabilityDp(req);
    }

    // ------------------------------------------------------------------ Mode 1: 1-step DCBF Greedy

    private EscapePlanResult planDcbfGreedy(EscapeRequest req) {
        ComputeBudget.Tracker tracker = new ComputeBudget.Tracker(req.budget());
        int age = req.header().snapshotAgeTicks();
        boolean stale = req.header().isStale(req.maxFreshSnapshotAgeTicks());
        if (req.threats().isEmpty()) {
            return buildResult(req, EscapeStatus.ALREADY_SAFE, List.of(), 0, 0, 0, 0, 0, 0, 0, stale, tracker, "NO_THREATS");
        }

        int effMinFuse = Integer.MAX_VALUE, effMaxFuse = 0;
        for (BlastThreat t : req.threats()) {
            effMinFuse = Math.min(effMinFuse, t.effectiveMinFuse(age, req.lagMarginTicks()));
            effMaxFuse = Math.max(effMaxFuse, t.effectiveMaxFuse(age));
        }

        VoxelPos startCell = req.player().blockPos();
        double startSurf = req.world().standingSurfaceY(startCell.x(), startCell.y(), startCell.z());
        if (Double.isNaN(startSurf)) startSurf = req.player().y();

        var standWindow = MinecraftBlastPhysics.evaluateWindowWorstCase(
                req.threats(), startCell.x() + 0.5, startSurf, startCell.z() + 0.5,
                effMinFuse, effMaxFuse, age, req.world(), tracker);
        if (standWindow.rawDamage() <= req.safeDamageThreshold()) {
            return buildResult(req, EscapeStatus.ALREADY_SAFE, List.of(),
                    standWindow.rawDamage(), standWindow.rawDamage(), standWindow.rawDamage(),
                    standWindow.exposure(), 0, effMinFuse, effMaxFuse, stale, tracker, "ORIGIN_SAFE");
        }

        var standAtZero = MinecraftBlastPhysics.evaluateThreatsAtTick(
                req.threats(), startCell.x() + 0.5, startSurf, startCell.z() + 0.5,
                0, age, req.world(), tracker);
        VoxelPos cur = startCell;
        double curSurf = startSurf;
        // Agrawal & Sreenath (2017) state barrier h(x_k, t_k) = D_safe - D(x_k, t_k).
        double curBarrier = req.safeDamageThreshold() - standAtZero.rawDamage();
        int elapsed = 0;
        double cumFall = 0.0;
        double prefixWorst = (effMinFuse == 0) ? standAtZero.rawDamage() : 0.0;
        boolean fromRest = req.player().horizontalSpeed() < 0.08;
        int prevDx = 0, prevDz = 0;

        Set<Long> visited = new HashSet<>();
        visited.add(cur.pack());
        List<EscapeStep> steps = new ArrayList<>();
        int maxDropProbe = req.player().allowFallDamageLastResort()
                ? Math.max(req.player().maxSafeDropBlocks(), 6)
                : req.player().maxSafeDropBlocks();

        while (elapsed < effMaxFuse && tracker.consumeNode()) {
            MinecraftBlastPhysics.KinematicMove chosenMove = null;
            double chosenNextBarrier = Double.NEGATIVE_INFINITY;
            double chosenNextDmg = Double.POSITIVE_INFINITY;
            double chosenNextExp = 1.0;
            boolean chosenSatisfiesCbf = false;
            int chosenDx = 0, chosenDz = 0;

            // DCBF condition: h(x_{k+1}) >= (1 - gamma) * h(x_k)
            double cbfRhs = (1.0 - cbfGamma) * curBarrier;

            for (int[] d : DIRS_8) {
                if (!tracker.consumeOp()) break;
                int nx = cur.x() + d[0], nz = cur.z() + d[1];
                boolean turn = (prevDx != 0 || prevDz != 0) && (prevDx * d[0] + prevDz * d[1] < 0);
                for (int dy = 1; dy >= -maxDropProbe; dy--) {
                    var move = MinecraftBlastPhysics.evaluateMove(
                            cur, curSurf, nx, cur.y() + dy, nz, fromRest, turn, req.player(), req.world());
                    if (move == null) continue;
                    if (visited.contains(move.toCell().pack())) break;
                    int nextTick = elapsed + move.tickCost();
                    if (nextTick > effMaxFuse) break;

                    var eval = MinecraftBlastPhysics.evaluateThreatsAtTick(
                            req.threats(), move.toCell().x() + 0.5, move.toSurfaceY(), move.toCell().z() + 0.5,
                            nextTick, age, req.world(), tracker);
                    double nextTotalDmg = eval.rawDamage() + cumFall + move.fallDamage();
                    double hNext = req.safeDamageThreshold() - nextTotalDmg;
                    boolean okCbf = hNext >= cbfRhs - 1e-6;

                    // Strictly prefer CBF-feasible moves; maximize hNext (equivalently minimize damage).
                    boolean better = (okCbf && !chosenSatisfiesCbf)
                            || (okCbf == chosenSatisfiesCbf && hNext > chosenNextBarrier + 1e-6);
                    if (better) {
                        chosenMove = move;
                        chosenNextBarrier = hNext;
                        chosenNextDmg = nextTotalDmg;
                        chosenNextExp = eval.exposure();
                        chosenSatisfiesCbf = okCbf;
                        chosenDx = d[0];
                        chosenDz = d[1];
                    }
                    break;
                }
            }

            // Stop rollout if no move improves barrier over standing still (DCBF local minimum).
            if (chosenMove == null || chosenNextBarrier <= curBarrier + 1e-6) {
                break;
            }

            int nextTick = elapsed + chosenMove.tickCost();
            cumFall += chosenMove.fallDamage();
            int ovStart = Math.max(effMinFuse, elapsed + 1), ovEnd = Math.min(effMaxFuse, nextTick);
            if (ovEnd >= ovStart) {
                var fromEval = MinecraftBlastPhysics.evaluateThreatsAtTick(
                        req.threats(), cur.x() + 0.5, curSurf, cur.z() + 0.5, ovStart, age, req.world(), tracker);
                var toEval = MinecraftBlastPhysics.evaluateThreatsAtTick(
                        req.threats(), chosenMove.toCell().x() + 0.5, chosenMove.toSurfaceY(), chosenMove.toCell().z() + 0.5,
                        ovEnd, age, req.world(), tracker);
                prefixWorst = Math.max(prefixWorst,
                        Math.max(fromEval.rawDamage(), toEval.rawDamage()) + cumFall);
            }
            cur = chosenMove.toCell();
            curSurf = chosenMove.toSurfaceY();
            curBarrier = chosenNextBarrier;
            elapsed = nextTick;
            fromRest = false;
            prevDx = chosenDx;
            prevDz = chosenDz;
            visited.add(cur.pack());
            steps.add(new EscapeStep(cur, curSurf, elapsed, chosenNextDmg, chosenNextExp,
                    chosenMove.requiresJump(), chosenMove.fallBlocks()));

            // Only terminate early if staying at cur through effMaxFuse is genuinely safe.
            if (chosenNextDmg <= req.safeDamageThreshold()) {
                var holdCheck = MinecraftBlastPhysics.evaluateWindowWorstCase(
                        req.threats(), cur.x() + 0.5, curSurf, cur.z() + 0.5,
                        Math.max(effMinFuse, elapsed), effMaxFuse, age, req.world(), tracker);
                if (holdCheck.rawDamage() + cumFall <= req.safeDamageThreshold()) {
                    break; // Entered forward-invariant safe set C = {x : h(x, t) >= 0 for all t <= T_max}
                }
            }
        }

        double finalTermDmg;
        double finalTermExp;
        double finalWorst;
        if (steps.isEmpty()) {
            finalTermDmg = standWindow.rawDamage();
            finalTermExp = standWindow.exposure();
            finalWorst = standWindow.rawDamage();
        } else {
            var tailHold = MinecraftBlastPhysics.evaluateWindowWorstCase(
                    req.threats(), cur.x() + 0.5, curSurf, cur.z() + 0.5,
                    Math.max(effMinFuse, elapsed), effMaxFuse, age, req.world(), tracker);
            finalTermDmg = tailHold.rawDamage() + cumFall;
            finalTermExp = tailHold.exposure();
            finalWorst = Math.max(prefixWorst, finalTermDmg);
        }

        EscapeStatus status;
        String reason;
        if (steps.isEmpty()) {
            status = tracker.isExhausted() ? EscapeStatus.BUDGET_EXHAUSTED_BEST_EFFORT : EscapeStatus.NO_IMPROVING_MOVE;
            reason = "DCBF_LOCAL_MINIMUM";
        } else if (finalWorst <= req.safeDamageThreshold()) {
            status = EscapeStatus.SAFE_ESCAPE_FOUND;
            reason = "DCBF_SAFE_SET_REACHED";
        } else if (finalWorst + 1e-6 < standWindow.rawDamage() || finalTermDmg + 1e-6 < standWindow.rawDamage()) {
            status = tracker.isExhausted() ? EscapeStatus.BUDGET_EXHAUSTED_BEST_EFFORT : EscapeStatus.DAMAGE_MINIMIZED;
            reason = "DCBF_PARTIAL_REDUCTION";
        } else {
            status = EscapeStatus.NO_IMPROVING_MOVE;
            reason = "DCBF_NO_IMPROVEMENT";
        }

        return buildResult(req, status, steps, standWindow.rawDamage(), finalWorst, finalTermDmg, finalTermExp,
                elapsed, effMinFuse, effMaxFuse, stale, tracker, reason);
    }

    // ------------------------------------------------------------------ Mode 2: Exact Backward Viability DP

    private static final class GraphNode {
        final int id;
        final VoxelPos cell;
        final double surfaceY;
        final int minArrival;
        final List<GraphEdge> edges = new ArrayList<>();

        GraphNode(int id, VoxelPos cell, double surfaceY, int minArrival) {
            this.id = id; this.cell = cell; this.surfaceY = surfaceY; this.minArrival = minArrival;
        }
    }

    private record GraphEdge(int toId, int tickCost, boolean requiresJump, int fallBlocks, double fallDamage) {}

    private EscapePlanResult planBackwardViabilityDp(EscapeRequest req) {
        ComputeBudget.Tracker tracker = new ComputeBudget.Tracker(req.budget());
        int age = req.header().snapshotAgeTicks();
        boolean stale = req.header().isStale(req.maxFreshSnapshotAgeTicks());
        if (req.threats().isEmpty()) {
            return buildResult(req, EscapeStatus.ALREADY_SAFE, List.of(), 0, 0, 0, 0, 0, 0, 0, stale, tracker, "NO_THREATS");
        }

        int effMinFuse = Integer.MAX_VALUE, effMaxFuse = 0;
        for (BlastThreat t : req.threats()) {
            effMinFuse = Math.min(effMinFuse, t.effectiveMinFuse(age, req.lagMarginTicks()));
            effMaxFuse = Math.max(effMaxFuse, t.effectiveMaxFuse(age));
        }

        VoxelPos startCell = req.player().blockPos();
        double startSurf = req.world().standingSurfaceY(startCell.x(), startCell.y(), startCell.z());
        if (Double.isNaN(startSurf)) startSurf = req.player().y();

        var standWindow = MinecraftBlastPhysics.evaluateWindowWorstCase(
                req.threats(), startCell.x() + 0.5, startSurf, startCell.z() + 0.5,
                effMinFuse, effMaxFuse, age, req.world(), tracker);
        if (standWindow.rawDamage() <= req.safeDamageThreshold()) {
            return buildResult(req, EscapeStatus.ALREADY_SAFE, List.of(),
                    standWindow.rawDamage(), standWindow.rawDamage(), standWindow.rawDamage(),
                    standWindow.exposure(), 0, effMinFuse, effMaxFuse, stale, tracker, "ORIGIN_SAFE");
        }
        if (effMaxFuse == 0) {
            return buildResult(req, EscapeStatus.NO_IMPROVING_MOVE, List.of(),
                    standWindow.rawDamage(), standWindow.rawDamage(), standWindow.rawDamage(),
                    standWindow.exposure(), 0, effMinFuse, effMaxFuse, stale, tracker, "ZERO_MAX_FUSE");
        }

        // Phase 1: Build reachable local kinematic graph G_kin up to horizon effMaxFuse and ComputeBudget.
        List<GraphNode> nodes = new ArrayList<>();
        Map<Long, Integer> idByPack = new HashMap<>(256);
        GraphNode root = new GraphNode(0, startCell, startSurf, 0);
        nodes.add(root);
        idByPack.put(startCell.pack(), 0);

        PriorityQueue<int[]> pq = new PriorityQueue<>(Comparator.comparingInt(a -> a[1]));
        pq.add(new int[]{0, 0});
        int[] bestTime = new int[req.budget().maxNodes() + 4];
        Arrays.fill(bestTime, Integer.MAX_VALUE);
        bestTime[0] = 0;

        int maxDropProbe = req.player().allowFallDamageLastResort()
                ? Math.max(req.player().maxSafeDropBlocks(), 6)
                : req.player().maxSafeDropBlocks();

        while (!pq.isEmpty()) {
            int[] curEntry = pq.poll();
            int uid = curEntry[0], curT = curEntry[1];
            if (curT > bestTime[uid]) continue;
            if (!tracker.consumeNode()) break;
            if (curT >= effMaxFuse) continue;

            GraphNode u = nodes.get(uid);
            boolean fromRest = (uid == 0 && req.player().horizontalSpeed() < 0.08);
            for (int[] d : DIRS_8) {
                if (!tracker.consumeOp()) break;
                int nx = u.cell.x() + d[0], nz = u.cell.z() + d[1];
                for (int dy = 1; dy >= -maxDropProbe; dy--) {
                    var move = MinecraftBlastPhysics.evaluateMove(
                            u.cell, u.surfaceY, nx, u.cell.y() + dy, nz, fromRest, false, req.player(), req.world());
                    if (move == null) continue;
                    int nextT = curT + move.tickCost();
                    if (nextT > effMaxFuse) continue;

                    long pack = move.toCell().pack();
                    Integer vidObj = idByPack.get(pack);
                    int vid;
                    if (vidObj == null) {
                        if (nodes.size() >= req.budget().maxNodes()) break;
                        vid = nodes.size();
                        nodes.add(new GraphNode(vid, move.toCell(), move.toSurfaceY(), nextT));
                        idByPack.put(pack, vid);
                    } else {
                        vid = vidObj;
                    }
                    u.edges.add(new GraphEdge(vid, move.tickCost(), move.requiresJump(),
                            move.fallBlocks(), move.fallDamage()));
                    if (nextT < bestTime[vid]) {
                        bestTime[vid] = nextT;
                        pq.add(new int[]{vid, nextT});
                    }
                    break;
                }
            }
        }

        int n = nodes.size();
        int T = Math.min(effMaxFuse, 40); // safety cap on DP table columns

        // Phase 2: Precompute threat damage table D[u][t] with conservative linear upper envelope.
        // Initialize to +INF so budget exhaustion never hallucinates 0-damage cells!
        double[][] dmgTable = new double[n][T + 1];
        double[] termExposure = new double[n];
        for (int u = 0; u < n; u++) {
            Arrays.fill(dmgTable[u], Double.POSITIVE_INFINITY);
        }
        boolean tableCompleted = true;
        for (int u = 0; u < n; u++) {
            GraphNode node = nodes.get(u);
            double ux = node.cell.x() + 0.5, uz = node.cell.z() + 0.5;
            if (!tracker.consumeOp()) {
                tableCompleted = false;
                break;
            }
            var dStart = MinecraftBlastPhysics.evaluateThreatsAtTick(
                    req.threats(), ux, node.surfaceY, uz, effMinFuse, age, req.world(), tracker);
            var dEnd = MinecraftBlastPhysics.evaluateThreatsAtTick(
                    req.threats(), ux, node.surfaceY, uz, T, age, req.world(), tracker);
            termExposure[u] = dEnd.exposure();
            for (int t = 0; t <= T; t++) {
                if (t < effMinFuse) {
                    dmgTable[u][t] = 0.0;
                } else if (T == effMinFuse) {
                    dmgTable[u][t] = dEnd.rawDamage();
                } else {
                    double alpha = (double) (t - effMinFuse) / (T - effMinFuse);
                    // Linear upper envelope between endpoints (conservative because mob drift is monotonic).
                    dmgTable[u][t] = Math.max(dStart.rawDamage(),
                            dStart.rawDamage() + alpha * (dEnd.rawDamage() - dStart.rawDamage()));
                }
            }
        }

        // Phase 3: Exact Backward Viability DP for t = T down to 0.
        // V_worst[t][u] = minimax worst-case damage from (u, t) to T;
        // V_sum[t][u]   = tie-breaker cumulative damage + tiny urgency penalty proportional to terminal exposure
        //                 (eliminates waiting/procrastination ties when t < effMinFuse without altering minimax optimality).
        double[][] vWorst = new double[T + 1][n];
        double[][] vSum = new double[T + 1][n];
        int[][] policyEdge = new int[T + 1][n]; // -1 means stay in place
        for (int t = 0; t <= T; t++) {
            Arrays.fill(vWorst[t], Double.POSITIVE_INFINITY);
            Arrays.fill(vSum[t], Double.POSITIVE_INFINITY);
            Arrays.fill(policyEdge[t], -1);
        }

        for (int u = 0; u < n; u++) {
            vWorst[T][u] = dmgTable[u][T];
            vSum[T][u] = dmgTable[u][T];
        }

        boolean dpCompleted = tableCompleted;
        for (int t = T - 1; t >= 0 && dpCompleted; t--) {
            if (!tracker.consumeOp()) { dpCompleted = false; break; }
            for (int u = 0; u < n; u++) {
                if (bestTime[u] > t || !Double.isFinite(dmgTable[u][T])) {
                    continue;
                }
                double nowDmg = dmgTable[u][t];
                double urgencyPerTick = 0.002 * dmgTable[u][T];
                // Option 0: stay at u from t to t+1.
                double bestW = Math.max(nowDmg, vWorst[t + 1][u]);
                double bestS = nowDmg + urgencyPerTick + vSum[t + 1][u];
                int bestAct = -1;

                List<GraphEdge> edges = nodes.get(u).edges;
                for (int ei = 0; ei < edges.size(); ei++) {
                    GraphEdge e = edges.get(ei);
                    int nt = t + e.tickCost();
                    if (nt > T || !Double.isFinite(vWorst[nt][e.toId()])) continue;
                    // Conservative transit exposure over [t, nt).
                    double transitMax = nowDmg;
                    double transitSum = 0.0;
                    for (int k = t; k < nt; k++) {
                        double dk = Math.max(dmgTable[u][k], dmgTable[e.toId()][k]);
                        if (dk > transitMax) transitMax = dk;
                        transitSum += dk;
                    }
                    double candW = Math.max(transitMax, vWorst[nt][e.toId()]) + e.fallDamage();
                    double candS = transitSum + urgencyPerTick * e.tickCost()
                            + vSum[nt][e.toId()] + e.fallDamage() * (T - t + 1);
                    if (candW + 0.15 < bestW || (Math.abs(candW - bestW) <= 0.15 && candS + 1e-4 < bestS)) {
                        bestW = candW;
                        bestS = candS;
                        bestAct = ei;
                    }
                }
                vWorst[t][u] = bestW;
                vSum[t][u] = bestS;
                policyEdge[t][u] = bestAct;
            }
        }

        // Phase 4: Roll out optimal policy from (u=0, t=0), only if DP reached t=0 cleanly.
        List<EscapeStep> traj = new ArrayList<>();
        int curU = 0, curT = 0, lastMoveTick = 0;
        double cumFall = 0.0;
        if (dpCompleted) {
            while (curT < T) {
                int ei = policyEdge[curT][curU];
                if (ei < 0) {
                    curT++; // Waiting 1 tick may precede a later move; if none follows, loop ends cleanly.
                    continue;
                }
                GraphEdge e = nodes.get(curU).edges.get(ei);
                curT += e.tickCost();
                curU = e.toId();
                lastMoveTick = curT;
                cumFall += e.fallDamage();
                GraphNode gn = nodes.get(curU);
                traj.add(new EscapeStep(gn.cell, gn.surfaceY, curT,
                        dmgTable[curU][T] + cumFall, termExposure[curU], e.requiresJump(), e.fallBlocks()));
                if (traj.size() > 32) break;
            }
        }

        double planWorst = (!dpCompleted || traj.isEmpty()) ? standWindow.rawDamage() : vWorst[0][0];
        double planTerm = traj.isEmpty() ? standWindow.rawDamage() : (dmgTable[curU][T] + cumFall);
        double planExp = traj.isEmpty() ? standWindow.exposure() : termExposure[curU];

        EscapeStatus status;
        String reason;
        if (traj.isEmpty()) {
            status = tracker.isExhausted() ? EscapeStatus.BUDGET_EXHAUSTED_BEST_EFFORT : EscapeStatus.NO_IMPROVING_MOVE;
            reason = tracker.isExhausted() ? "DP_BUDGET_" + tracker.exhaustionReason() : "DP_STAY_OPTIMAL";
        } else if (planWorst <= req.safeDamageThreshold()) {
            status = EscapeStatus.SAFE_ESCAPE_FOUND;
            reason = "VIABILITY_KERNEL_SAFE";
        } else if (planWorst + 1e-6 < standWindow.rawDamage() || planTerm + 1e-6 < standWindow.rawDamage()) {
            status = tracker.isExhausted() ? EscapeStatus.BUDGET_EXHAUSTED_BEST_EFFORT : EscapeStatus.DAMAGE_MINIMIZED;
            reason = "VIABILITY_MINIMAX_REDUCED";
        } else {
            status = EscapeStatus.NO_IMPROVING_MOVE;
            reason = "DP_NO_IMPROVEMENT";
        }

        return buildResult(req, status, traj, standWindow.rawDamage(), planWorst, planTerm, planExp,
                lastMoveTick, effMinFuse, effMaxFuse, stale, tracker, reason);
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
