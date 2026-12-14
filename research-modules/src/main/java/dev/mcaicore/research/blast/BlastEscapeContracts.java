package dev.mcaicore.research.blast;

import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.FlightSummary;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable input/output contracts for M3 blast escape planning.
 * Strictly read-only advisory output; never executes actions or weakens HUMAN/F8/Guard priority.
 */
public final class BlastEscapeContracts {
    private BlastEscapeContracts() {}

    /**
     * Client-observable blast threat with explicit fuse uncertainty interval [minFuseTicks, maxFuseTicks].
     * Never treats nominal 30-tick creeper fuse as guaranteed remaining time:
     * when {@code newlyObserved} is true, effective minimum remaining fuse is forced to 0.
     */
    public record BlastThreat(
            int entityId,
            double x, double y, double z,
            double vx, double vy, double vz,
            double blastPower,
            int minFuseTicks,
            int maxFuseTicks,
            double maxMobSpeedPerTick,
            boolean newlyObserved) {

        public BlastThreat {
            if (blastPower <= 0) throw new IllegalArgumentException("blastPower <= 0");
            if (minFuseTicks < 0 || maxFuseTicks < minFuseTicks) {
                throw new IllegalArgumentException("Invalid fuse interval");
            }
            if (maxMobSpeedPerTick < 0) throw new IllegalArgumentException("maxMobSpeedPerTick < 0");
        }

        public double blastRadius() { return blastPower * 2.0; }

        public int effectiveMinFuse(int snapshotAgeTicks, int lagMarginTicks) {
            if (newlyObserved) return 0;
            return Math.max(0, minFuseTicks - snapshotAgeTicks - Math.max(0, lagMarginTicks));
        }

        public int effectiveMaxFuse(int snapshotAgeTicks) {
            return Math.max(effectiveMinFuse(snapshotAgeTicks, 0), maxFuseTicks - snapshotAgeTicks);
        }
    }

    /** Player kinematic state captured synchronously on client tick. */
    public record PlayerKinematics(
            VoxelPos blockPos,
            double x, double y, double z,
            double vx, double vy, double vz,
            boolean onGround,
            boolean canSprint,
            int maxSafeDropBlocks,
            boolean allowFallDamageLastResort) {

        public PlayerKinematics {
            Objects.requireNonNull(blockPos, "blockPos");
            if (maxSafeDropBlocks < 0) throw new IllegalArgumentException("maxSafeDropBlocks < 0");
        }

        public double horizontalSpeed() { return Math.hypot(vx, vz); }
    }

    /** Full immutable request passed to any M3 planner for apples-to-apples comparison. */
    public record EscapeRequest(
            SnapshotHeader header,
            PlayerKinematics player,
            List<BlastThreat> threats,
            BlastWorldView world,
            ComputeBudget budget,
            int lagMarginTicks,
            int maxFreshSnapshotAgeTicks,
            double safeDamageThreshold) {

        public EscapeRequest {
            Objects.requireNonNull(header, "header");
            Objects.requireNonNull(player, "player");
            Objects.requireNonNull(world, "world");
            Objects.requireNonNull(budget, "budget");
            threats = List.copyOf(Objects.requireNonNull(threats, "threats"));
            if (lagMarginTicks < 0 || maxFreshSnapshotAgeTicks < 0 || safeDamageThreshold < 0) {
                throw new IllegalArgumentException("Negative margin or threshold");
            }
        }
    }

    public enum EscapeStatus {
        /** A guaranteed safe cell (worst-case damage <= threshold over [effMinFuse, effMaxFuse]) is reachable in time. */
        SAFE_ESCAPE_FOUND,
        /** No guaranteed zero/threshold-damage cell is reachable in time, but a damage-reducing route exists. */
        DAMAGE_MINIMIZED,
        /** Standing still is already optimal or no improving move exists (including fully boxed-in). */
        NO_IMPROVING_MOVE,
        /** No active blast threats or player already completely safe in place. */
        ALREADY_SAFE,
        /** Compute budget exhausted before exhaustive proof; returns best-so-far validated advisory plan. */
        BUDGET_EXHAUSTED_BEST_EFFORT
    }

    /** Single validated discrete waypoint along the advisory escape trajectory. */
    public record EscapeStep(
            VoxelPos cell,
            double surfaceY,
            int arrivalTick,
            double worstDamageAtCell,
            double exposureAtCell,
            boolean requiresJump,
            int fallBlocks) {}

    /** Immutable advisory escape plan with complete metrics and FlightJournal v2 summary. */
    public record EscapePlanResult(
            String algorithm,
            SnapshotHeader header,
            EscapeStatus status,
            List<EscapeStep> trajectory,
            double standStillWorstDamage,
            double plannedWorstCaseDamage,
            double plannedTerminalDamage,
            double plannedTerminalExposure,
            int arrivalTicks,
            int effectiveMinFuse,
            int effectiveMaxFuse,
            boolean snapshotStale,
            boolean budgetExhausted,
            int nodesExpanded,
            int opsConsumed,
            long computeNanos,
            String reason) {

        public EscapePlanResult {
            Objects.requireNonNull(algorithm, "algorithm");
            Objects.requireNonNull(header, "header");
            Objects.requireNonNull(status, "status");
            trajectory = trajectory == null ? List.of() : List.copyOf(trajectory);
            reason = FlightSummary.clamp(reason);
        }

        public double damageReduction() {
            return Math.max(0.0, standStillWorstDamage - plannedWorstCaseDamage);
        }

        public FlightSummary toFlightSummary() {
            return new FlightSummary(
                    "research.m3.blast",
                    algorithm,
                    status.name(),
                    header.controlEpoch(),
                    header.snapshotRevision(),
                    reason,
                    Map.of(
                            "standDmg", round2(standStillWorstDamage),
                            "planWorstDmg", round2(plannedWorstCaseDamage),
                            "planTermDmg", round2(plannedTerminalDamage),
                            "termExp", round2(plannedTerminalExposure),
                            "ticks", arrivalTicks,
                            "minFuse", effectiveMinFuse,
                            "maxFuse", effectiveMaxFuse,
                            "stale", snapshotStale,
                            "nodes", nodesExpanded,
                            "ops", opsConsumed));
        }

        private static double round2(double v) {
            return Double.isFinite(v) ? Math.round(v * 100.0) / 100.0 : -1.0;
        }
    }

    /** Pure read-only blast escape planner interface. */
    public interface BlastEscapePlanner {
        String name();
        EscapePlanResult plan(EscapeRequest request);
    }
}
