package dev.mcaicore.research.reachability;

import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.FlightSummary;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.reachability.ReachabilityWorldView.ToolTier;
import java.util.List;
import java.util.Objects;

/**
 * Immutable input/output contracts for M2 LocalReachabilityCertifier and baselines.
 *
 * <p>Analysis-only: returns immutable verdicts, explicit proof scopes, and classified barrier
 * witnesses; never executes movement, mining, or block placement.
 */
public final class ReachabilityContracts {
    private ReachabilityContracts() {}

    /** Mandatory tri-state reachability verdict. */
    public enum ReachabilityVerdict {
        /** Explicit local path found within the declared ActionModel and search region. */
        REACHABLE,
        /**
         * Formally proven unreachable STRICTLY relative to the returned {@link ProofScope}
         * (zero budget/radius/unloaded/stale boundaries violated).
         */
        UNREACHABLE,
        /**
         * Cannot prove reachability or unreachability (unloaded chunk frontier, search radius hit,
         * compute budget exhausted, or stale snapshot). Callers MUST NOT block potentially reachable goals!
         */
        UNKNOWN
    }

    /** Explicit movement/action model under which reachability is evaluated. */
    public record ActionModel(
            String id,
            boolean allowBreak,
            boolean allowPlace,
            boolean allowParkour,
            boolean allowSwimming,
            boolean reversibleOnly,
            int maxFallHeight) {
        public ActionModel {
            Objects.requireNonNull(id, "id");
            if (maxFallHeight < 0) throw new IllegalArgumentException("maxFallHeight < 0");
        }

        /** Matches BaritoneSettingsScope UniversalGoalExecution reversible travel profile. */
        public static final ActionModel A0_REVERSIBLE =
                new ActionModel("A0_REVERSIBLE", false, false, false, false, true, 1);

        /** Allows safe non-reversible drops up to 3 blocks (0 fall damage), no break/place. */
        public static final ActionModel A0_SAFE_DROP_3 =
                new ActionModel("A0_SAFE_DROP_3", false, false, false, false, false, 3);
    }

    /** Agent inventory/tool capabilities used for A0->A1 barrier classification (never executed here). */
    public record AgentCapabilities(
            ToolTier bestToolTier,
            int disposableScaffoldBlocks) {
        public AgentCapabilities {
            Objects.requireNonNull(bestToolTier, "bestToolTier");
            if (disposableScaffoldBlocks < 0) throw new IllegalArgumentException("disposableScaffoldBlocks < 0");
        }
    }

    /** Explicit mathematical scope under which a REACHABLE/UNREACHABLE/UNKNOWN verdict holds. */
    public record ProofScope(
            ActionModel actionModel,
            AgentCapabilities capabilities,
            int searchRadiusBlocks,
            int maxNodesBudget,
            long snapshotRevision,
            long controlEpoch,
            long worldTick) {
        public ProofScope {
            Objects.requireNonNull(actionModel, "actionModel");
            Objects.requireNonNull(capabilities, "capabilities");
        }
    }

    /** Minimal barrier classification on the proven boundary ∂C of an UNREACHABLE finite component C. */
    public enum BarrierKind {
        NONE,
        SAFE_DROP_2_3,
        ONE_BLOCK_DIG,
        TOOL_TIER_INSUFFICIENT,
        ONE_BLOCK_SCAFFOLD,
        NO_SCAFFOLD_BLOCKS,
        PROTECTION_WALL,
        HAZARD_WALL,
        TRAVEL_BOUNDS,
        UNLOADED_FRONTIER,
        BUDGET_OR_RADIUS_INCOMPLETE,
        STALE_SNAPSHOT,
        IMPENETRABLE
    }

    /** Witness describing a concrete minimal barrier on ∂C (analysis-only; no autonomous execution). */
    public record BarrierWitness(
            BarrierKind kind,
            VoxelPos fromCell,
            VoxelPos barrierBlock,
            ToolTier requiredToolTier,
            int dropBlocks,
            String note) {
        public BarrierWitness {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(requiredToolTier, "requiredToolTier");
            Objects.requireNonNull(note, "note");
        }

        public static BarrierWitness ofKind(BarrierKind kind, String note) {
            return new BarrierWitness(kind, null, null, ToolTier.NONE, 0, note);
        }
    }

    /** Goal specification: either reach a specific target cell (within tolerance) or exit a local radius. */
    public record TargetSpec(
            VoxelPos targetCell,
            int horizontalToleranceBlocks,
            int verticalToleranceBlocks) {
        public TargetSpec {
            Objects.requireNonNull(targetCell, "targetCell");
            if (horizontalToleranceBlocks < 0 || verticalToleranceBlocks < 0) {
                throw new IllegalArgumentException("Tolerances must be >= 0");
            }
        }

        public boolean isSatisfiedBy(VoxelPos cell) {
            return Math.abs(cell.x() - targetCell.x()) <= horizontalToleranceBlocks
                    && Math.abs(cell.z() - targetCell.z()) <= horizontalToleranceBlocks
                    && Math.abs(cell.y() - targetCell.y()) <= verticalToleranceBlocks;
        }
    }

    /** Immutable request handed identically to baselines and M2 certifier. */
    public record ReachabilityRequest(
            SnapshotHeader header,
            VoxelPos startCell,
            TargetSpec target,
            ActionModel actionModel,
            AgentCapabilities capabilities,
            ReachabilityWorldView world,
            int searchRadiusBlocks,
            ComputeBudget budget,
            int maxFreshSnapshotAgeTicks) {
        public ReachabilityRequest {
            Objects.requireNonNull(header, "header");
            Objects.requireNonNull(startCell, "startCell");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(actionModel, "actionModel");
            Objects.requireNonNull(capabilities, "capabilities");
            Objects.requireNonNull(world, "world");
            Objects.requireNonNull(budget, "budget");
            if (searchRadiusBlocks < 1) throw new IllegalArgumentException("searchRadiusBlocks < 1");
        }

        public ProofScope toProofScope() {
            return new ProofScope(actionModel, capabilities, searchRadiusBlocks, budget.maxNodes(),
                    header.snapshotRevision(), header.controlEpoch(), header.worldTick());
        }
    }

    /** Immutable result record ready for future FlightJournal v2 ingestion. */
    public record ReachabilityResult(
            String algorithm,
            SnapshotHeader header,
            ProofScope scope,
            ReachabilityVerdict verdict,
            BarrierWitness primaryBarrier,
            List<BarrierWitness> secondaryBarriers,
            List<VoxelPos> localWitnessPath,
            int componentSize,
            int boundaryWitnessCount,
            boolean cacheHit,
            boolean snapshotStale,
            boolean budgetExhausted,
            int nodesExpanded,
            int opsConsumed,
            long elapsedNanos,
            String reasonCode) {
        public ReachabilityResult {
            Objects.requireNonNull(algorithm, "algorithm");
            Objects.requireNonNull(header, "header");
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(verdict, "verdict");
            Objects.requireNonNull(primaryBarrier, "primaryBarrier");
            secondaryBarriers = List.copyOf(Objects.requireNonNull(secondaryBarriers, "secondaryBarriers"));
            localWitnessPath = List.copyOf(Objects.requireNonNull(localWitnessPath, "localWitnessPath"));
            Objects.requireNonNull(reasonCode, "reasonCode");
        }

        public FlightSummary toFlightSummary() {
            String detail = String.format(java.util.Locale.ROOT,
                    "v=%s bar=%s comp=%d hit=%s n=%d ops=%d r=%s",
                    verdict.name(), primaryBarrier.kind().name(), componentSize,
                    cacheHit, nodesExpanded, opsConsumed, reasonCode);
            return new FlightSummary(
                    "M2_REACHABILITY", algorithm, verdict.name(),
                    header.controlEpoch(), header.snapshotRevision(), detail,
                    java.util.Map.of(
                            "barrier", primaryBarrier.kind().name(),
                            "compSize", componentSize,
                            "witnesses", boundaryWitnessCount,
                            "cacheHit", cacheHit,
                            "nodes", nodesExpanded,
                            "ops", opsConsumed));
        }
    }

    /** Common analysis interface implemented by baselines and LocalReachabilityCertifier. */
    public interface ReachabilityAnalyzer {
        String name();
        ReachabilityResult analyze(ReachabilityRequest request);
        void clearCache();
    }
}
