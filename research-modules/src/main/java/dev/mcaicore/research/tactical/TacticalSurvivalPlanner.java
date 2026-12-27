package dev.mcaicore.research.tactical;

import dev.mcaicore.research.blast.BlastEscapeContracts.*;
import dev.mcaicore.research.blast.BlastVisibilityCache;
import dev.mcaicore.research.blast.BlastWorldView;
import dev.mcaicore.research.blast.Bounded3DSpatioTemporalPlanner;
import dev.mcaicore.research.blast.MinecraftBlastPhysics;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.tactical.TacticalContracts.*;
import dev.mcaicore.research.tactical.TacticalPhysicsEvaluator.BaseCollateralStats;
import static dev.mcaicore.research.tactical.TacticalContracts.SHIELD_WARMUP_TICKS;
import java.util.*;

/**
 * Phase 3.1 M3 Research Method: Universal Tactical Survival Planner.
 *
 * <p>Architectural guarantees:
 * <ul>
 *   <li><b>No competing motion controller:</b> pure analysis-only advisor returning an immutable
 *       {@link TacticalPlanResult} ready for {@code FlightJournal v2}.</li>
 *   <li><b>Absolute HUMAN / F8 priority:</b> preempts at entry before touching terrain or threat search.</li>
 *   <li><b>Strict 3-layer separation:</b> Layer 1 Hard Constraints (veto) -&gt; Layer 2 Joint Multi-Threat
 *       Utility Scoring -&gt; Layer 3 Gated Reward Evaluation (only on feasible plans).</li>
 *   <li><b>Bounded O(K_eff) + O(K - K_eff) scaling:</b> models top {@code K_eff <= 12} threats with full
 *       3D DDA + sequential shield + post-blast crater propagation, AND evaluates ALL excluded overflow
 *       threats via a sound spatial conservative upper-bound envelope (excluded mobs never vanish!).</li>
 *   <li><b>Hard 0.85 ms blastEscapeCore sub-budget &amp; safe cross-tick caching:</b> shares a
 *       {@code boxGeometryHash}-verified {@link BlastVisibilityCache} across ticks and portfolio families,
 *       strictly caps {@code blastEscapeCore} at {@link #BLAST_CORE_SUB_BUDGET_NANOS} (850 us), and
 *       guarantees anytime safe fallback on controlled {@link ComputeBudget} exhaustion.</li>
 * </ul>
 */
public final class TacticalSurvivalPlanner implements TacticalPlanner {

    /** Target hard sub-budget for inner 3D spatio-temporal blast escape search (0.85 ms). */
    public static final long BLAST_CORE_SUB_BUDGET_NANOS = 850_000L;
    /** Maximum node budget granted to inner blastEscapeCore per invocation. */
    public static final int BLAST_CORE_MAX_NODES = 192;

    private static final int[][] CARDINAL_4 = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] DIRS_8 = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    /** World-change-safe cross-tick visibility cache (controlEpoch-fenced + ray-hull boxGeometryHash verified). */
    private final BlastVisibilityCache visibilityCache;
    private final Bounded3DSpatioTemporalPlanner blastEscapeCore;
    private final long blastCoreSubBudgetNanos;

    // Lightweight diagnostic telemetry of last invocation (read-only inspection for tests/benchmarks).
    private long lastBlastCoreNanos;
    private boolean lastBlastCoreBudgetExhausted;

    public TacticalSurvivalPlanner() {
        this(BLAST_CORE_SUB_BUDGET_NANOS, new BlastVisibilityCache(1024, false, true));
    }

    public TacticalSurvivalPlanner(long blastCoreSubBudgetNanos, BlastVisibilityCache sharedCache) {
        if (blastCoreSubBudgetNanos <= 0) throw new IllegalArgumentException("blastCoreSubBudgetNanos <= 0");
        this.blastCoreSubBudgetNanos = blastCoreSubBudgetNanos;
        this.visibilityCache = Objects.requireNonNull(sharedCache, "sharedCache");
        this.blastEscapeCore = new Bounded3DSpatioTemporalPlanner(
                Bounded3DSpatioTemporalPlanner.SearchMode.EXACT_SPATIOTEMPORAL, 1.0, this.visibilityCache);
    }

    public void clearCache() {
        visibilityCache.clear();
    }

    public BlastVisibilityCache visibilityCache() {
        return visibilityCache;
    }

    public long lastBlastCoreNanos() {
        return lastBlastCoreNanos;
    }

    public boolean lastBlastCoreBudgetExhausted() {
        return lastBlastCoreBudgetExhausted;
    }

    @Override
    public String name() {
        return "TACTICAL_SURVIVAL_PLANNER";
    }

    private record Candidate(
            TacticalActionType actionType,
            List<VoxelPos> waypoints,
            VoxelPos placeBlock,
            int targetEntityId,
            double shieldYawRad,
            ConstraintVerdict constraints,
            UtilityBreakdown utility,
            RewardBreakdown reward,
            double netScore,
            int nodes,
            String reason) {}

    // Leave time for the last indivisible candidate, conservative fallback and
    // publishing the result. Never restart a minimum-duration search at deadline.
    static ComputeBudget searchBudget(ComputeBudget total) {
        long reserve = Math.min(300_000L, total.maxTimeNanos() / 5);
        return new ComputeBudget(total.maxTimeNanos() - reserve, total.maxOps(), total.maxNodes());
    }

    @Override
    public TacticalPlanResult plan(TacticalRequest req) {
        ComputeBudget.Tracker tracker = new ComputeBudget.Tracker(searchBudget(req.budget()));
        boolean stale = req.header().isStale(req.constraints().maxFreshSnapshotAgeTicks());
        lastBlastCoreNanos = 0L;
        lastBlastCoreBudgetExhausted = false;

        // Rule 0: HUMAN / F8 absolute priority!
        if (req.player().humanOrF8Preempted()) {
            var zeroUtil = new UtilityBreakdown(0, 0, 0, 0, 0, 0, false, 0, false, 0, 0);
            return new TacticalPlanResult(name(), req.header(), TacticalActionType.YIELD_TO_HUMAN,
                    List.of(), null, -1, Double.NaN, ConstraintVerdict.OK, zeroUtil, RewardBreakdown.ZERO, 0.0,
                    req.hostiles().size(), 0, stale, false, false, 0, tracker.ops(), tracker.elapsedNanos(),
                    "HUMAN_OR_F8_PREEMPTED");
        }

        visibilityCache.syncSnapshot(req.header(), req.world());

        PlayerCombatState player = req.player();
        VoxelPos start = player.kinematics().blockPos();
        double startSurf = req.world().standingSurfaceY(start.x(), start.y(), start.z());
        if (Double.isNaN(startSurf)) startSurf = player.kinematics().y();

        // Stage A: O(K log K) relevance filtering + K_eff <= 12 active cap + exact overflow list (never dropped!).
        var filtered = TacticalPhysicsEvaluator.filterActiveThreats(
                req.hostiles(), player.kinematics().x(), startSurf, player.kinematics().z(), req.horizonTicks());
        List<HostileEntity> active = filtered.active();
        List<HostileEntity> overflow = filtered.overflowThreats();

        if (active.isEmpty()) {
            var zeroUtil = new UtilityBreakdown(0, 0, 0, 0, 0, 0, false, 0, false, 0, 0);
            return new TacticalPlanResult(name(), req.header(), TacticalActionType.HOLD_SAFE,
                    List.of(), null, -1, Double.NaN, ConstraintVerdict.OK, zeroUtil, RewardBreakdown.ZERO, 0.0,
                    req.hostiles().size(), 0, stale, false, false, 0, tracker.ops(), tracker.elapsedNanos(),
                    "NO_ACTIVE_THREATS");
        }

        // Precompute base creeper->hostiles blast collateral ONCE per plan (avoids 8-12x redundant DDA calls!).
        BaseCollateralStats baseCollateral = !tracker.isExhausted()
                ? TacticalPhysicsEvaluator.computeBaseBlastCollateral(active, req.world(), req.header(), visibilityCache)
                : BaseCollateralStats.ZERO;

        // Precompute optimal shield yaw at origin ONCE per plan (shared across Family 0 and Family 5).
        double startOptYaw = Double.NaN;
        if (player.canRaiseShield() && !tracker.isExhausted()) {
            startOptYaw = TacticalPhysicsEvaluator.findOptimalShieldYaw(
                    active, start.x() + 0.5, startSurf, start.z() + 0.5,
                    player.ticksUntilShieldActive(), req.header().snapshotAgeTicks(),
                    req.constraints().lagMarginTicks(), req.world(), req.header(), visibilityCache);
        }

        Candidate bestFeasible = null;
        Candidate bestLeastBad = null;
        int totalNodes = 0;

        // Anytime Phase 0: Immediate O(K_eff) hold / optimal-cone shield baseline so even early timeout has a safe fallback.
        if (!tracker.isExhausted()) {
            Candidate emergency = evaluateHoldAndShieldCandidates(
                    req, active, overflow, start, startSurf, startOptYaw, tracker);
            if (emergency != null) {
                if (emergency.constraints().feasible()) bestFeasible = pickBetter(bestFeasible, emergency);
                bestLeastBad = pickBetterLeastBad(bestLeastBad, emergency);
            }
        }

        // Family 1: RUN_THROUGH (evaluate sprinting past/through hostiles toward desiredGoal without detour/combat!)
        if (!tracker.isExhausted() && req.desiredGoal() != null) {
            Candidate run = evaluateRunThrough(req, active, overflow, baseCollateral, start, startSurf, tracker);
            if (run != null) {
                totalNodes += run.nodes();
                if (run.constraints().feasible()) bestFeasible = pickBetter(bestFeasible, run);
                bestLeastBad = pickBetterLeastBad(bestLeastBad, run);
            }
        }

        // Family 2: EVADE_3D & COMBINED EVADE_AND_SHIELD (0.85 ms capped blastEscapeCore + joint multi-threat retreat!)
        if (!tracker.isExhausted()) {
            List<Candidate> evades = evaluateEvadeAndCombinedShield(
                    req, active, overflow, baseCollateral, start, startSurf, tracker);
            for (Candidate c : evades) {
                totalNodes += c.nodes();
                if (c.constraints().feasible()) bestFeasible = pickBetter(bestFeasible, c);
                bestLeastBad = pickBetterLeastBad(bestLeastBad, c);
            }
        }

        // Family 3: KNOCKBACK_CREEPER / KILL_CREEPER before detonation (wall-checked knockback + joint multi-threat cost!)
        if (!tracker.isExhausted()) {
            List<Candidate> combats = evaluateCreeperKnockbackAndKill(req, active, overflow, start, startSurf, tracker);
            for (Candidate c : combats) {
                totalNodes += c.nodes();
                if (c.constraints().feasible()) bestFeasible = pickBetter(bestFeasible, c);
                bestLeastBad = pickBetterLeastBad(bestLeastBad, c);
            }
        }

        // Family 4: PLACE_COVER_AND_HOLD (1-block zero-copy virtual cover + optional shield!)
        if (!tracker.isExhausted() && player.disposableCoverBlocks() >= 1) {
            Candidate cover = evaluatePlaceCover(req, active, overflow, start, startSurf, tracker);
            if (cover != null) {
                totalNodes += cover.nodes();
                if (cover.constraints().feasible()) bestFeasible = pickBetter(bestFeasible, cover);
                bestLeastBad = pickBetterLeastBad(bestLeastBad, cover);
            }
        }

        // Family 5: BAIT_BLAST_COLLATERAL (use already-lit creeper to wipe other hostiles ONLY when safe & non-protected!)
        if (!tracker.isExhausted()) {
            Candidate bait = evaluateBlastCollateralBait(
                    req, active, overflow, baseCollateral, start, startSurf, startOptYaw, tracker);
            if (bait != null) {
                totalNodes += bait.nodes();
                if (bait.constraints().feasible()) bestFeasible = pickBetter(bestFeasible, bait);
                bestLeastBad = pickBetterLeastBad(bestLeastBad, bait);
            }
        }

        boolean exhausted = tracker.isExhausted();
        Candidate chosen = (bestFeasible != null) ? bestFeasible : bestLeastBad;
        boolean fallbackUsed = false;

        if (chosen == null) {
            fallbackUsed = true;
            chosen = buildInstantFallback(req, active, overflow, start, startSurf);
        } else if (exhausted) {
            fallbackUsed = true;
        }

        return new TacticalPlanResult(
                name(), req.header(),
                fallbackUsed && bestFeasible == null ? TacticalActionType.FALLBACK_EMERGENCY : chosen.actionType(),
                chosen.waypoints(), chosen.placeBlock(), chosen.targetEntityId(), chosen.shieldYawRad(),
                chosen.constraints(), chosen.utility(), chosen.reward(), chosen.netScore(),
                req.hostiles().size(), active.size(), stale, exhausted, fallbackUsed,
                totalNodes, tracker.ops(), tracker.elapsedNanos(),
                fallbackUsed ? "FALLBACK_" + tracker.exhaustionReason() + "_" + chosen.reason() : chosen.reason());
    }

    // ------------------------------------------------------------------ Family 0: Hold / Directional Shield

    private Candidate evaluateHoldAndShieldCandidates(
            TacticalRequest req, List<HostileEntity> active, List<HostileEntity> overflow,
            VoxelPos start, double startSurf, double startOptYaw, ComputeBudget.Tracker tracker) {
        var holdUtil = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                req, active, overflow, 0.0, req.world(), List.of(), new double[0], new int[0],
                false, 0, Double.NaN, -1, -1, 0, 0, false, 0.0, 0.0, tracker, visibilityCache);
        var holdCv = TacticalPhysicsEvaluator.evaluateHardConstraints(req, TacticalActionType.HOLD_SAFE, holdUtil, false, false, false);
        Candidate best = makeCandidate(TacticalActionType.HOLD_SAFE, List.of(), null, -1, Double.NaN,
                holdCv, holdUtil, RewardBreakdown.ZERO, 1, "HOLD_IN_PLACE");

        if (req.player().canRaiseShield() && !Double.isNaN(startOptYaw) && !tracker.isExhausted()) {
            var shUtil = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                    req, active, overflow, 0.0, req.world(), List.of(), new double[0], new int[0],
                    true, 0, startOptYaw, -1, -1, 0, 0, false, 0.0, 0.0, tracker, visibilityCache);
            var shCv = TacticalPhysicsEvaluator.evaluateHardConstraints(req, TacticalActionType.SHIELD_HOLD, shUtil, false, false, false);
            Candidate shCand = makeCandidate(TacticalActionType.SHIELD_HOLD, List.of(), null, -1, startOptYaw,
                    shCv, shUtil, RewardBreakdown.ZERO, 1, "OPTIMAL_CONE_SHIELD");
            if (shCand.constraints().feasible() && (!best.constraints().feasible() || shCand.netScore() > best.netScore())) {
                best = shCand;
            } else if (!best.constraints().feasible() && !shCand.constraints().feasible()
                    && shCand.utility().jointWorstCaseNetDamage() < best.utility().jointWorstCaseNetDamage()) {
                best = shCand;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ Family 1: Run-Through Toward Goal

    private Candidate evaluateRunThrough(
            TacticalRequest req, List<HostileEntity> active, List<HostileEntity> overflow,
            BaseCollateralStats baseCollateral, VoxelPos start, double startSurf, ComputeBudget.Tracker tracker) {
        VoxelPos goal = req.desiredGoal();
        double gx = goal.x() - start.x(), gz = goal.z() - start.z();
        double gLen = Math.hypot(gx, gz);
        if (gLen < 1.5) return null;

        double baseAngle = Math.atan2(gz, gx);
        double[] offsets = {0.0, 0.45, -0.45};
        Candidate best = null;
        int stepsCap = Math.min(8, Math.max(3, req.horizonTicks() / 4));

        for (double off : offsets) {
            if (!tracker.consumeOp()) break;
            double ang = baseAngle + off;
            double dirX = Math.cos(ang), dirZ = Math.sin(ang);
            List<VoxelPos> wp = new ArrayList<>(stepsCap);
            double[] surf = new double[stepsCap];
            int[] arr = new int[stepsCap];

            VoxelPos cur = start;
            double curSurf = startSurf;
            int elapsed = 0;
            double cumFall = 0.0;
            boolean fromRest = req.player().kinematics().horizontalSpeed() < 0.08;
            int count = 0;

            for (int s = 1; s <= stepsCap; s++) {
                int targetX = start.x() + (int) Math.round(dirX * s);
                int targetZ = start.z() + (int) Math.round(dirZ * s);
                int dx = Integer.compare(targetX - cur.x(), 0);
                int dz = Integer.compare(targetZ - cur.z(), 0);
                if (dx == 0 && dz == 0) continue;

                MinecraftBlastPhysics.KinematicMove move = null;
                for (int dy : new int[]{0, 1, -1}) {
                    move = MinecraftBlastPhysics.evaluateMove(cur, curSurf, cur.x() + dx, cur.y() + dy, cur.z() + dz,
                            fromRest, false, req.player().kinematics(), req.world());
                    if (move != null) break;
                }
                if (move == null) break;
                if (elapsed + move.tickCost() > req.horizonTicks()) break;
                elapsed += move.tickCost();
                cumFall += move.fallDamage();
                cur = move.toCell();
                curSurf = move.toSurfaceY();
                fromRest = false;
                wp.add(cur);
                surf[count] = curSurf;
                arr[count] = elapsed;
                count++;
            }
            if (count == 0) continue;

            double[] trimSurf = Arrays.copyOf(surf, count);
            int[] trimArr = Arrays.copyOf(arr, count);
            double travelSpeed = req.player().kinematics().canSprint() ? 0.27 : 0.20;
            double lateralVel = computeLateralVelocityAgainstRanged(active, start, cur, travelSpeed);

            var util = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                    req, active, overflow, 0.0, req.world(), wp, trimSurf, trimArr,
                    false, 0, Double.NaN, -1, -1, 0, 0, false, lateralVel, cumFall, tracker, visibilityCache);
            var cv = TacticalPhysicsEvaluator.evaluateHardConstraints(req, TacticalActionType.RUN_THROUGH, util, false, false, false);
            double gp = TacticalPhysicsEvaluator.goalProgress(start, cur, goal);
            boolean zeroDmgRun = cv.feasible() && util.jointWorstCaseNetDamage() <= req.constraints().safeDamageThreshold() && gp >= 2.0;
            var rew = cv.feasible()
                    ? TacticalPhysicsEvaluator.buildRewardFromPrecomputed(req.rewardWeights(), baseCollateral, gp, zeroDmgRun)
                    : RewardBreakdown.ZERO;
            Candidate cand = makeCandidate(TacticalActionType.RUN_THROUGH, wp, null, -1, Double.NaN,
                    cv, util, rew, count, zeroDmgRun ? "ZERO_DMG_RUN_THROUGH" : "GOAL_RUN_THROUGH");
            if (cand.constraints().feasible()) best = pickBetter(best, cand);
        }
        return best;
    }

    private static double computeLateralVelocityAgainstRanged(List<HostileEntity> active, VoxelPos start, VoxelPos end, double speed) {
        double mvx = end.x() - start.x(), mvz = end.z() - start.z();
        double mLen = Math.hypot(mvx, mvz);
        if (mLen < 1e-6) return 0.0;
        double ux = mvx / mLen, uz = mvz / mLen;
        double minPerp = speed;
        boolean anyRanged = false;
        for (HostileEntity h : active) {
            if (h.kind() != HostileKind.SKELETON) continue;
            anyRanged = true;
            double tx = (start.x() + 0.5) - h.x(), tz = (start.z() + 0.5) - h.z();
            double tLen = Math.hypot(tx, tz);
            if (tLen < 1e-6) continue;
            double cross = Math.abs(ux * (tz / tLen) - uz * (tx / tLen));
            double perp = speed * cross;
            if (perp < minPerp) minPerp = perp;
        }
        return anyRanged ? minPerp : speed;
    }

    // ------------------------------------------------------------------ Family 2: 3D Evade + Combined Move-Then-Shield

    private List<Candidate> evaluateEvadeAndCombinedShield(
            TacticalRequest req, List<HostileEntity> active, List<HostileEntity> overflow,
            BaseCollateralStats baseCollateral, VoxelPos start, double startSurf, ComputeBudget.Tracker tracker) {
        List<Candidate> out = new ArrayList<>(4);
        int lag = req.constraints().lagMarginTicks();

        // 2a. Lit creepers -> delegate to blastEscapeCore under STRICT <= 0.85 ms sub-budget + shared safe cache!
        List<BlastThreat> blastThreats = new ArrayList<>();
        for (HostileEntity h : active) {
            if (h.kind() == HostileKind.CREEPER && h.ignitedOrSwelling()) {
                blastThreats.add(new BlastThreat(h.entityId(), h.x(), h.y(), h.z(), h.vx(), h.vy(), h.vz(),
                        h.blastPower(), h.minFuseTicks(), h.maxFuseTicks(), h.maxSpeedPerTick(), h.newlyObservedLit()));
            }
        }
        if (!blastThreats.isEmpty() && !tracker.isExhausted()) {
            long remNanos = tracker.remainingNanos();
            if (remNanos < 40_000L) return out;
            long subTimeNanos = Math.min(blastCoreSubBudgetNanos, (remNanos * 55L) / 100L);
            int remOps = Math.max(100, req.budget().maxOps() - tracker.ops());
            int subOps = Math.min(12_000, Math.max(100, (remOps * 55) / 100));
            int subNodes = Math.min(BLAST_CORE_MAX_NODES, Math.max(16, req.budget().maxNodes()));
            ComputeBudget subBudget = new ComputeBudget(subTimeNanos, subOps, subNodes);
            var bReq = new EscapeRequest(req.header(), req.player().kinematics(), blastThreats, req.world(),
                    subBudget, lag, req.constraints().maxFreshSnapshotAgeTicks(), req.constraints().safeDamageThreshold());
            long t0 = System.nanoTime();
            var bRes = blastEscapeCore.plan(bReq);
            lastBlastCoreNanos = System.nanoTime() - t0;
            lastBlastCoreBudgetExhausted = bRes.budgetExhausted();
            tracker.consumeOps(bRes.opsConsumed());

            if (!bRes.trajectory().isEmpty()) {
                int k = bRes.trajectory().size();
                List<VoxelPos> wp = new ArrayList<>(k);
                double[] surf = new double[k];
                int[] arr = new int[k];
                for (int i = 0; i < k; i++) {
                    var step = bRes.trajectory().get(i);
                    wp.add(step.cell()); surf[i] = step.surfaceY(); arr[i] = step.arrivalTick();
                }
                addEvadeAndMoveShieldPair(req, active, overflow, baseCollateral, start, wp, surf, arr,
                        bRes.nodesExpanded(), "EVADE_3D_BLAST_CORE", out, tracker);
            }
        }

        // 2b. Joint multi-threat vector retreat across 8 directions (accounts for BOTH active AND overflow threats!).
        record DirScore(int dx, int dz, double score) {}
        List<DirScore> dirs = new ArrayList<>(8);
        double px = start.x() + 0.5, pz = start.z() + 0.5;
        for (int[] d : DIRS_8) {
            double nx = px + d[0] * 3.0, nz = pz + d[1] * 3.0;
            double s = 0.0;
            for (HostileEntity h : active) {
                double dNow = Math.hypot(px - h.x(), pz - h.z());
                double dNew = Math.hypot(nx - h.x(), nz - h.z());
                double w = (h.kind() == HostileKind.CREEPER && h.ignitedOrSwelling()) ? 4.0 : 1.5;
                s += w * (dNew - dNow);
            }
            for (HostileEntity h : overflow) {
                double dNow = Math.hypot(px - h.x(), pz - h.z());
                double dNew = Math.hypot(nx - h.x(), nz - h.z());
                double w = (h.kind() == HostileKind.CREEPER) ? 2.5 : 1.0;
                s += w * (dNew - dNow);
            }
            dirs.add(new DirScore(d[0], d[1], s));
        }
        dirs.sort((a, b) -> Double.compare(b.score(), a.score()));

        for (int di = 0; di < Math.min(2, dirs.size()) && !tracker.isExhausted(); di++) {
            int dx = dirs.get(di).dx(), dz = dirs.get(di).dz();
            List<VoxelPos> wp = new ArrayList<>(5);
            double[] surf = new double[5];
            int[] arr = new int[5];
            VoxelPos cur = start;
            double curSurf = startSurf;
            int elapsed = 0;
            int count = 0;
            boolean fromRest = req.player().kinematics().horizontalSpeed() < 0.08;
            for (int step = 0; step < 5; step++) {
                MinecraftBlastPhysics.KinematicMove move = null;
                for (int dy : new int[]{0, 1, -1}) {
                    move = MinecraftBlastPhysics.evaluateMove(cur, curSurf, cur.x() + dx, cur.y() + dy, cur.z() + dz,
                            fromRest, false, req.player().kinematics(), req.world());
                    if (move != null) break;
                }
                if (move == null || elapsed + move.tickCost() > req.horizonTicks()) break;
                elapsed += move.tickCost();
                cur = move.toCell(); curSurf = move.toSurfaceY(); fromRest = false;
                wp.add(cur); surf[count] = curSurf; arr[count] = elapsed; count++;
            }
            if (count > 0) {
                addEvadeAndMoveShieldPair(req, active, overflow, baseCollateral, start, wp,
                        Arrays.copyOf(surf, count), Arrays.copyOf(arr, count), count,
                        "EVADE_JOINT_VECTOR", out, tracker);
            }
        }
        return out;
    }

    private void addEvadeAndMoveShieldPair(
            TacticalRequest req, List<HostileEntity> active, List<HostileEntity> overflow,
            BaseCollateralStats baseCollateral, VoxelPos start,
            List<VoxelPos> wp, double[] surf, int[] arr, int nodes, String tag,
            List<Candidate> out, ComputeBudget.Tracker tracker) {
        if (tracker.isExhausted()) return;
        double gp = TacticalPhysicsEvaluator.goalProgress(start, wp.getLast(), req.desiredGoal());
        double latVel = computeLateralVelocityAgainstRanged(active, start, wp.getLast(),
                req.player().kinematics().canSprint() ? 0.27 : 0.20);

        var uMove = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                req, active, overflow, 0.0, req.world(), wp, surf, arr,
                false, 0, Double.NaN, -1, -1, 0, 0, false, latVel, 0.0, tracker, visibilityCache);
        var cvMove = TacticalPhysicsEvaluator.evaluateHardConstraints(req, TacticalActionType.EVADE_3D, uMove, false, false, false);
        var rMove = cvMove.feasible()
                ? TacticalPhysicsEvaluator.buildRewardFromPrecomputed(req.rewardWeights(), baseCollateral, gp, false)
                : RewardBreakdown.ZERO;
        out.add(makeCandidate(TacticalActionType.EVADE_3D, wp, null, -1, Double.NaN, cvMove, uMove, rMove, nodes, tag));

        if (req.player().canRaiseShield() && !tracker.isExhausted()) {
            int[] prefixes = wp.size() > 2 ? new int[]{wp.size(), 2} : new int[]{wp.size()};
            for (int pref : prefixes) {
                if (tracker.isExhausted()) break;
                List<VoxelPos> subWp = wp.subList(0, pref);
                double[] subSurf = Arrays.copyOf(surf, pref);
                int[] subArr = Arrays.copyOf(arr, pref);
                VoxelPos end = subWp.getLast();
                int endTick = subArr[pref - 1];
                double optYaw = TacticalPhysicsEvaluator.findOptimalShieldYaw(
                        active, end.x() + 0.5, subSurf[pref - 1], end.z() + 0.5,
                        endTick + SHIELD_WARMUP_TICKS, req.header().snapshotAgeTicks(),
                        req.constraints().lagMarginTicks(), req.world(), req.header(), visibilityCache);
                var uComb = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                        req, active, overflow, 0.0, req.world(), subWp, subSurf, subArr,
                        true, endTick, optYaw, -1, -1, 0, 0, false, latVel, 0.0, tracker, visibilityCache);
                var cvComb = TacticalPhysicsEvaluator.evaluateHardConstraints(
                        req, TacticalActionType.EVADE_AND_SHIELD, uComb, false, false, false);
                double subGp = TacticalPhysicsEvaluator.goalProgress(start, end, req.desiredGoal());
                var rComb = cvComb.feasible()
                        ? TacticalPhysicsEvaluator.buildRewardFromPrecomputed(req.rewardWeights(), baseCollateral, subGp, false)
                        : RewardBreakdown.ZERO;
                out.add(makeCandidate(TacticalActionType.EVADE_AND_SHIELD, List.copyOf(subWp), null, -1, optYaw,
                        cvComb, uComb, rComb, pref, tag + "_PLUS_SHIELD"));
            }
        }
    }

    // ------------------------------------------------------------------ Family 3: Creeper Knockback & Kill-Before-Detonation

    private List<Candidate> evaluateCreeperKnockbackAndKill(
            TacticalRequest req, List<HostileEntity> active, List<HostileEntity> overflow,
            VoxelPos start, double startSurf, ComputeBudget.Tracker tracker) {
        List<Candidate> out = new ArrayList<>(4);
        PlayerCombatState player = req.player();
        double px = start.x() + 0.5, pz = start.z() + 0.5;
        int age = req.header().snapshotAgeTicks(), lag = req.constraints().lagMarginTicks();

        for (HostileEntity c : active) {
            if (c.kind() != HostileKind.CREEPER || !tracker.consumeOp()) continue;
            double dx = c.x() - px, dz = c.z() - pz;
            double dist = Math.hypot(Math.hypot(dx, dz), c.y() - startSurf);
            if (dist > 3.6) continue;

            int effMinFuse = c.effectiveMinFuse(age, lag);
            int firstHitTick = Math.max(1, player.ticksUntilWeaponReady() + (dist > 3.0 ? 2 : 0));

            double hitDmg = Math.max(1.0, player.meleeAttackDamage());
            int hitsNeeded = (int) Math.ceil(c.health() / hitDmg);
            int killTick = firstHitTick + (hitsNeeded - 1) * Math.max(1, player.meleeAttackCooldownTicks());
            boolean killsBeforeEarliestFuse = (killTick < effMinFuse) && !c.newlyObservedLit();

            if (killsBeforeEarliestFuse) {
                var util = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                        req, active, overflow, 0.0, req.world(), List.of(), new double[0], new int[0],
                        false, 0, Double.NaN, c.entityId(), -1, 0, 0, false, 0.0, 0.0, tracker, visibilityCache);
                var cv = TacticalPhysicsEvaluator.evaluateHardConstraints(req, TacticalActionType.KILL_CREEPER, util, false, false, false);
                RewardWeights rw = req.rewardWeights();
                var rew = cv.feasible()
                        ? new RewardBreakdown(0, 1, c.health(), true, 0.0,
                                rw.hostileKillReward() + rw.creeperCancelledReward() + c.health() * rw.hostileDamageRewardPerHp())
                        : RewardBreakdown.ZERO;
                out.add(makeCandidate(TacticalActionType.KILL_CREEPER, List.of(), null, c.entityId(), Double.NaN,
                        cv, util, rew, 1, "KILL_CREEPER_BEFORE_FUSE"));
            }

            if (firstHitTick < effMinFuse && dist > 0.1 && !tracker.isExhausted()) {
                double ux = dx / dist, uz = dz / dist;
                double kb = TacticalPhysicsEvaluator.freeKnockbackDistance(
                        c.x(), c.y(), c.z(), ux, uz, player.baseKnockbackBlocks(), req.world());
                if (kb >= 0.5) {
                    double newCx = c.x() + ux * kb, newCz = c.z() + uz * kb;
                    double newDist = Math.hypot(newCx - px, newCz - pz);
                    boolean cancelsSwell = newDist > TacticalPhysicsEvaluator.CREEPER_SWELL_CANCEL_DIST;
                    boolean raiseAfter = !cancelsSwell && player.canRaiseShield();
                    double shYaw = raiseAfter
                            ? TacticalPhysicsEvaluator.findOptimalShieldYaw(
                                    active, px, startSurf, pz, firstHitTick + SHIELD_WARMUP_TICKS,
                                    age, lag, req.world(), req.header(), visibilityCache)
                            : Double.NaN;

                    var util = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                            req, active, overflow, 0.0, req.world(), List.of(), new double[0], new int[0],
                            raiseAfter, firstHitTick + 1, shYaw, -1, c.entityId(), newCx, newCz, cancelsSwell,
                            0.0, 0.0, tracker, visibilityCache);
                    var cv = TacticalPhysicsEvaluator.evaluateHardConstraints(
                            req, TacticalActionType.KNOCKBACK_CREEPER, util, false, false, false);
                    RewardWeights rw = req.rewardWeights();
                    double kbRew = (cancelsSwell ? rw.creeperCancelledReward() : 0.0)
                            + Math.min(c.health(), hitDmg) * rw.hostileDamageRewardPerHp();
                    var rew = cv.feasible()
                            ? new RewardBreakdown(0, 0, Math.min(c.health(), hitDmg), cancelsSwell, 0.0, kbRew)
                            : RewardBreakdown.ZERO;
                    out.add(makeCandidate(TacticalActionType.KNOCKBACK_CREEPER, List.of(), null, c.entityId(), shYaw,
                            cv, util, rew, 1, cancelsSwell ? "KB_CANCEL_SWELL" : "KB_REDUCE_BLAST"));
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ Family 4: 1-Block Cover Placement (+ Optional Shield)

    private Candidate evaluatePlaceCover(
            TacticalRequest req, List<HostileEntity> active, List<HostileEntity> overflow,
            VoxelPos start, double startSurf, ComputeBudget.Tracker tracker) {
        double px = start.x() + 0.5, pz = start.z() + 0.5;
        HostileEntity primary = active.getFirst();
        Candidate best = null;

        for (int[] d : CARDINAL_4) {
            if (!tracker.consumeOp()) break;
            VoxelPos place = new VoxelPos(start.x() + d[0], start.y(), start.z() + d[1]);
            if (!req.world().isLoaded(place.x(), place.y(), place.z())
                    || req.world().blastOccluderType(place.x(), place.y(), place.z()) != BlastWorldView.OCCLUDER_NONE) {
                continue;
            }
            boolean occupiedByMob = false;
            for (HostileEntity h : active) {
                if (Math.hypot(h.x() - (place.x() + 0.5), h.z() - (place.z() + 0.5)) < 0.75) {
                    occupiedByMob = true;
                    break;
                }
            }
            if (occupiedByMob) continue;

            boolean protectedEdit = req.world().isProtectedForTravel(place.x(), place.y(), place.z());
            if (!protectedEdit) {
                for (ProtectedZone pzZone : req.protectedZones()) {
                    if (pzZone.containsBlock(place)) { protectedEdit = true; break; }
                }
            }

            BlastWorldView overlay;
            if (req.player().disposableCoverBlocks() >= 2
                    && req.world().blastOccluderType(place.x(), place.y() + 1, place.z()) == BlastWorldView.OCCLUDER_NONE) {
                overlay = new SingleBlockOverlayWorld(req.world(), place, new VoxelPos(place.x(), place.y() + 1, place.z()));
            } else {
                overlay = new SingleBlockOverlayWorld(req.world(), place);
            }

            boolean shieldAfter = req.player().canRaiseShield();
            double shYaw = shieldAfter
                    ? TacticalPhysicsEvaluator.findOptimalShieldYaw(
                            active, px, startSurf, pz, 2 + SHIELD_WARMUP_TICKS,
                            req.header().snapshotAgeTicks(), req.constraints().lagMarginTicks(), overlay)
                    : Double.NaN;

            // Note: overlay is a virtual 1-block modification -> pass null cache so it never pollutes base cache.
            var util = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                    req, active, overflow, 0.0, overlay, List.of(), new double[0], new int[0],
                    shieldAfter, 2, shYaw, -1, -1, 0, 0, false, 0.0, 0.0, tracker, null);
            var cv = TacticalPhysicsEvaluator.evaluateHardConstraints(
                    req, TacticalActionType.PLACE_COVER_AND_HOLD, util, false, protectedEdit, false);
            Candidate cand = makeCandidate(TacticalActionType.PLACE_COVER_AND_HOLD, List.of(), place,
                    primary.entityId(), shYaw, cv, util, RewardBreakdown.ZERO, 1,
                    shieldAfter ? "PLACE_COVER_AND_SHIELD" : "PLACE_COVER_HOLD");
            if (cand.constraints().feasible()) best = pickBetter(best, cand);
        }
        return best;
    }

    // ------------------------------------------------------------------ Family 5: Safe Blast-Collateral Bait

    private Candidate evaluateBlastCollateralBait(
            TacticalRequest req, List<HostileEntity> active, List<HostileEntity> overflow,
            BaseCollateralStats baseCollateral, VoxelPos start, double startSurf,
            double startOptYaw, ComputeBudget.Tracker tracker) {
        if (active.size() < 2) return null;
        if (baseCollateral.blastKills() == 0 && baseCollateral.collateralDamage() < 6.0) return null;
        HostileEntity litCreeper = null;
        for (HostileEntity h : active) {
            if (h.kind() == HostileKind.CREEPER && h.ignitedOrSwelling()) { litCreeper = h; break; }
        }
        if (litCreeper == null) return null;

        boolean useShield = req.player().canRaiseShield();
        double optYaw = useShield ? startOptYaw : Double.NaN;

        var util = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                req, active, overflow, 0.0, req.world(), List.of(), new double[0], new int[0],
                useShield, 0, optYaw, -1, -1, 0, 0, false, 0.0, 0.0, tracker, visibilityCache);
        var cv = TacticalPhysicsEvaluator.evaluateHardConstraints(
                req, TacticalActionType.BAIT_BLAST_COLLATERAL, util, true, false, false);
        if (!cv.feasible() || util.jointWorstCaseNetDamage() > req.constraints().safeDamageThreshold()) {
            return makeCandidate(TacticalActionType.BAIT_BLAST_COLLATERAL, List.of(), null, litCreeper.entityId(),
                    optYaw, cv, util, RewardBreakdown.ZERO, 1, "BAIT_VETOED_" + cv.vetoReason());
        }
        var rew = TacticalPhysicsEvaluator.buildRewardFromPrecomputed(req.rewardWeights(), baseCollateral, 0.0, false);
        return makeCandidate(TacticalActionType.BAIT_BLAST_COLLATERAL, List.of(), null, litCreeper.entityId(),
                optYaw, cv, util, rew, 1, "SAFE_BLAST_COLLATERAL_WIPE");
    }

    // ------------------------------------------------------------------ Helpers & Instant Fallback

    private Candidate buildInstantFallback(TacticalRequest req, List<HostileEntity> active,
                                           List<HostileEntity> overflow, VoxelPos start, double startSurf) {
        double px = start.x() + 0.5, pz = start.z() + 0.5;
        HostileEntity top = active.getFirst();
        boolean canShield = req.player().canRaiseShield();
        double yaw = canShield ? Math.atan2(top.z() - pz, top.x() - px) : Double.NaN;
        var dummyTracker = new ComputeBudget.Tracker(new ComputeBudget(5_000_000L, 1_000, 64));
        var util = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                req, active, overflow, 0.0, req.world(), List.of(), new double[0], new int[0],
                canShield, 0, yaw, -1, -1, 0, 0, false, 0.0, 0.0, dummyTracker, visibilityCache);
        var cv = TacticalPhysicsEvaluator.evaluateHardConstraints(req, TacticalActionType.FALLBACK_EMERGENCY, util, false, false, false);
        return makeCandidate(TacticalActionType.FALLBACK_EMERGENCY, List.of(), null, top.entityId(), yaw,
                cv, util, RewardBreakdown.ZERO, 0, canShield ? "EMERGENCY_SHIELD" : "EMERGENCY_HOLD");
    }

    private static Candidate makeCandidate(
            TacticalActionType action, List<VoxelPos> wp, VoxelPos place, int targetId, double shieldYaw,
            ConstraintVerdict cv, UtilityBreakdown util, RewardBreakdown rew, int nodes, String reason) {
        double score = cv.feasible() ? (rew.totalReward() - util.totalRiskCost()) : (-1e6 - util.totalRiskCost());
        return new Candidate(action, wp, place, targetId, shieldYaw, cv, util, rew, score, nodes, reason);
    }

    private static Candidate pickBetter(Candidate a, Candidate b) {
        if (a == null) return b;
        if (b == null) return a;
        return b.netScore() > a.netScore() + 1e-6 ? b : a;
    }

    private static Candidate pickBetterLeastBad(Candidate a, Candidate b) {
        if (a == null) return b;
        if (b == null) return a;
        if (b.utility().jointWorstCaseNetDamage() + 1e-6 < a.utility().jointWorstCaseNetDamage()) return b;
        if (Math.abs(b.utility().jointWorstCaseNetDamage() - a.utility().jointWorstCaseNetDamage()) <= 1e-6
                && b.utility().totalRiskCost() < a.utility().totalRiskCost()) return b;
        return a;
    }
}
