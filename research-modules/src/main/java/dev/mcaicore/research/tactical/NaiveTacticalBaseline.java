package dev.mcaicore.research.tactical;

import dev.mcaicore.research.blast.BlastEscapeContracts.*;
import dev.mcaicore.research.blast.Bounded3DSpatioTemporalPlanner;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.tactical.TacticalContracts.*;
import java.util.*;

/**
 * Simple Phase 3 tactical baselines evaluated under the EXACT same joint multi-threat physics
 * as {@link TacticalSurvivalPlanner}:
 * <ul>
 *   <li>{@link Mode#SINGLE_THREAT_GREEDY}: Reacts only to the single closest/highest-urgency mob
 *       (shields toward it or retreats straight away), ignoring secondary crossfire threats,
 *       block cover placement, protected structures, and blast collateral.</li>
 *   <li>{@link Mode#BLAST_ESCAPE_ONLY}: Runs Phase 2.1 {@link Bounded3DSpatioTemporalPlanner}
 *       on creeper threats only (ignores skeletons/zombies, shield blocking, knockback, and run-through).</li>
 * </ul>
 */
public final class NaiveTacticalBaseline implements TacticalPlanner {

    public enum Mode { SINGLE_THREAT_GREEDY, BLAST_ESCAPE_ONLY }

    private final Mode mode;
    private final Bounded3DSpatioTemporalPlanner phase21BlastPlanner =
            new Bounded3DSpatioTemporalPlanner(Bounded3DSpatioTemporalPlanner.SearchMode.EXACT_SPATIOTEMPORAL, 1.0, null);

    public NaiveTacticalBaseline(Mode mode) {
        this.mode = Objects.requireNonNull(mode, "mode");
    }

    @Override
    public String name() {
        return mode == Mode.SINGLE_THREAT_GREEDY
                ? "BASELINE_SINGLE_THREAT_GREEDY"
                : "BASELINE_BLAST_ESCAPE_ONLY";
    }

    @Override
    public TacticalPlanResult plan(TacticalRequest req) {
        ComputeBudget.Tracker tracker = new ComputeBudget.Tracker(req.budget());
        boolean stale = req.header().isStale(req.constraints().maxFreshSnapshotAgeTicks());
        if (req.player().humanOrF8Preempted()) {
            return yieldToHuman(req, tracker, stale);
        }

        VoxelPos start = req.player().kinematics().blockPos();
        var filtered = TacticalPhysicsEvaluator.filterActiveThreats(
                req.hostiles(), req.player().kinematics().x(), req.player().kinematics().y(),
                req.player().kinematics().z(), req.horizonTicks());

        if (filtered.active().isEmpty()) {
            var util = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                    req, List.of(), 0.0, req.world(), List.of(), new double[0], new int[0],
                    false, 0, Double.NaN, -1, -1, 0, 0, false, 0.0, 0.0, tracker);
            return new TacticalPlanResult(name(), req.header(), TacticalActionType.HOLD_SAFE, List.of(), null,
                    -1, Double.NaN, ConstraintVerdict.OK, util, RewardBreakdown.ZERO, -util.totalRiskCost(),
                    req.hostiles().size(), 0, stale, false, false, tracker.nodes(), tracker.ops(),
                    tracker.elapsedNanos(), "NO_ACTIVE_THREATS");
        }

        if (mode == Mode.SINGLE_THREAT_GREEDY) {
            // Picks ONLY the single most urgent mob, ignoring all secondary threats!
            HostileEntity primary = filtered.active().getFirst();
            double px = req.player().kinematics().x(), pz = req.player().kinematics().z();
            double yaw = Math.atan2(primary.z() - pz, primary.x() - px);

            boolean useShield = req.player().canRaiseShield()
                    && (primary.kind() == HostileKind.CREEPER || primary.kind() == HostileKind.SKELETON
                        || !primary.disablesShield());
            TacticalActionType act = useShield ? TacticalActionType.SHIELD_HOLD : TacticalActionType.EVADE_3D;
            List<VoxelPos> wp = List.of();
            double[] surf = new double[0];
            int[] arr = new int[0];

            if (!useShield) {
                // Retreat 2 steps straight opposite primary threat.
                int dx = Integer.compare((int) Math.round(px - primary.x()), 0);
                int dz = Integer.compare((int) Math.round(pz - primary.z()), 0);
                if (dx == 0 && dz == 0) dx = 1;
                List<VoxelPos> steps = new ArrayList<>(3);
                List<Double> surfs = new ArrayList<>(3);
                List<Integer> ticks = new ArrayList<>(3);
                VoxelPos cur = start;
                double curY = req.player().kinematics().y();
                int t = 0;
                for (int s = 0; s < 3; s++) {
                    double ny = req.world().standingSurfaceY(cur.x() + dx, cur.y(), cur.z() + dz);
                    if (Double.isNaN(ny)) break;
                    cur = new VoxelPos(cur.x() + dx, cur.y(), cur.z() + dz);
                    curY = ny;
                    t += 4;
                    steps.add(cur); surfs.add(curY); ticks.add(t);
                }
                wp = steps;
                surf = surfs.stream().mapToDouble(Double::doubleValue).toArray();
                arr = ticks.stream().mapToInt(Integer::intValue).toArray();
            }

            // Grade honestly on ALL active + overflow threats jointly!
            var util = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                    req, filtered.active(), filtered.overflowThreats(), 0.0, req.world(),
                    wp, surf, arr, useShield, 0, useShield ? yaw : Double.NaN,
                    -1, -1, 0, 0, false, useShield ? 0.0 : 0.25, 0.0, tracker, null);
            var cv = TacticalPhysicsEvaluator.evaluateHardConstraints(req, act, util, false, false, false);
            double gp = TacticalPhysicsEvaluator.goalProgress(start, wp.isEmpty() ? start : wp.getLast(), req.desiredGoal());
            var rew = cv.feasible()
                    ? TacticalPhysicsEvaluator.evaluateBlastCollateralReward(req, filtered.active(), req.world(), gp, false)
                    : RewardBreakdown.ZERO;
            double net = cv.feasible() ? (rew.totalReward() - util.totalRiskCost()) : (-1e6 - util.totalRiskCost());
            return new TacticalPlanResult(name(), req.header(), act, wp, null, primary.entityId(),
                    useShield ? yaw : Double.NaN, cv, util, rew, net,
                    req.hostiles().size(), filtered.active().size(), stale, tracker.isExhausted(), false,
                    tracker.nodes(), tracker.ops(), tracker.elapsedNanos(),
                    useShield ? "SINGLE_THREAT_SHIELD" : "SINGLE_THREAT_RETREAT");
        }

        // Mode 2: BLAST_ESCAPE_ONLY — delegates creepers to Phase 2.1 BOUNDED_3D_SPATIOTEMPORAL.
        List<BlastThreat> blastThreats = new ArrayList<>();
        for (HostileEntity h : filtered.active()) {
            if (h.kind() == HostileKind.CREEPER && h.ignitedOrSwelling()) {
                blastThreats.add(new BlastThreat(h.entityId(), h.x(), h.y(), h.z(), h.vx(), h.vy(), h.vz(),
                        h.blastPower(), h.minFuseTicks(), h.maxFuseTicks(), h.maxSpeedPerTick(), h.newlyObservedLit()));
            }
        }
        List<VoxelPos> wp = List.of();
        double[] surf = new double[0];
        int[] arr = new int[0];
        int blastNodes = 0;
        if (!blastThreats.isEmpty()) {
            var bReq = new EscapeRequest(req.header(), req.player().kinematics(), blastThreats, req.world(),
                    req.budget(), req.constraints().lagMarginTicks(), req.constraints().maxFreshSnapshotAgeTicks(),
                    req.constraints().safeDamageThreshold());
            var bRes = phase21BlastPlanner.plan(bReq);
            blastNodes = bRes.nodesExpanded();
            int k = bRes.trajectory().size();
            List<VoxelPos> pts = new ArrayList<>(k);
            surf = new double[k];
            arr = new int[k];
            for (int i = 0; i < k; i++) {
                pts.add(bRes.trajectory().get(i).cell());
                surf[i] = bRes.trajectory().get(i).surfaceY();
                arr[i] = bRes.trajectory().get(i).arrivalTick();
            }
            wp = pts;
        }
        TacticalActionType act = wp.isEmpty() ? TacticalActionType.HOLD_SAFE : TacticalActionType.EVADE_3D;
        var util = TacticalPhysicsEvaluator.evaluateJointManeuverRisk(
                req, filtered.active(), filtered.overflowThreats(), 0.0, req.world(),
                wp, surf, arr, false, 0, Double.NaN, -1, -1, 0, 0, false, wp.isEmpty() ? 0.0 : 0.25, 0.0, tracker, null);
        var cv = TacticalPhysicsEvaluator.evaluateHardConstraints(req, act, util, false, false, false);
        double gp = TacticalPhysicsEvaluator.goalProgress(start, wp.isEmpty() ? start : wp.getLast(), req.desiredGoal());
        var rew = cv.feasible()
                ? TacticalPhysicsEvaluator.evaluateBlastCollateralReward(req, filtered.active(), req.world(), gp, false)
                : RewardBreakdown.ZERO;
        double net = cv.feasible() ? (rew.totalReward() - util.totalRiskCost()) : (-1e6 - util.totalRiskCost());
        return new TacticalPlanResult(name(), req.header(), act, wp, null, -1, Double.NaN,
                cv, util, rew, net, req.hostiles().size(), filtered.active().size(),
                stale, tracker.isExhausted(), false, blastNodes, tracker.ops(), tracker.elapsedNanos(),
                blastThreats.isEmpty() ? "NO_BLAST_THREAT_IDLE" : "PHASE21_BLAST_ESCAPE");
    }

    static TacticalPlanResult yieldToHuman(TacticalRequest req, ComputeBudget.Tracker tracker, boolean stale) {
        var zeroUtil = new UtilityBreakdown(0, 0, 0, 0, 0, 0, false, 0, false, 0, 0);
        return new TacticalPlanResult("YIELD", req.header(), TacticalActionType.YIELD_TO_HUMAN,
                List.of(), null, -1, Double.NaN, ConstraintVerdict.OK, zeroUtil, RewardBreakdown.ZERO, 0.0,
                req.hostiles().size(), 0, stale, false, false, 0, tracker.ops(), tracker.elapsedNanos(),
                "HUMAN_OR_F8_ABSOLUTE_PRIORITY");
    }
}
