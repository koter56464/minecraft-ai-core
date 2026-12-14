package dev.mcaicore.research.baritone;

import dev.mcaicore.research.baritone.BaritoneProfile.PlayerInventoryState;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.FlightSummary;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.reachability.ReachabilityContracts.ReachabilityVerdict;
import dev.mcaicore.research.reachability.ReachabilityContracts.TargetSpec;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable contracts for Phase 3 M2 Baritone-Compatible Reachability Certifier.
 */
public final class BaritoneReachabilityContracts {
    private BaritoneReachabilityContracts() {}

    public enum MoveKind {
        START,
        WALK_OR_STEP,
        JUMP_ASCEND,
        DESCEND,
        PARKOUR_JUMP,
        PARKOUR_ASCEND,
        SWIM_MOVE,
        SWIM_EXIT,
        WATER_FALL,
        BREAK_TRAVERSE,
        BREAK_DOWNWARD,
        PLACE_PILLAR,
        PLACE_BRIDGE
    }

    /** Exact cause preventing a closed-component UNREACHABLE proof (forces UNKNOWN!). */
    public enum IncompletenessCause {
        NONE,
        STALE_SNAPSHOT,
        UNLOADED_FRONTIER,
        RADIUS_EXIT,
        COMPUTE_BUDGET_EXHAUSTED,
        MUTATION_BUDGET_CAP,
        UNMODELED_INTERACTIVE_BLOCK,
        UNMODELED_BARITONE_SETTING
    }

    public record BaritoneStep(VoxelPos cell, MoveKind moveKind, VoxelPos editedBlock) {}

    public record BaritoneProofScope(
            BaritoneProfile profile,
            PlayerInventoryState inventory,
            int searchRadiusBlocks,
            int maxBreaksPerPath,
            int maxPlacesPerPath,
            long snapshotRevision,
            long controlEpoch) {}

    public record BaritoneReachabilityRequest(
            SnapshotHeader header,
            VoxelPos startCell,
            TargetSpec target,
            BaritoneProfile profile,
            PlayerInventoryState inventory,
            BaritoneWorldView world,
            int searchRadiusBlocks,
            int maxBreaksPerPath,
            int maxPlacesPerPath,
            ComputeBudget budget,
            int maxFreshSnapshotAgeTicks) {

        public BaritoneReachabilityRequest {
            Objects.requireNonNull(header, "header");
            Objects.requireNonNull(startCell, "startCell");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(profile, "profile");
            Objects.requireNonNull(inventory, "inventory");
            Objects.requireNonNull(world, "world");
            Objects.requireNonNull(budget, "budget");
            if (searchRadiusBlocks < 1) throw new IllegalArgumentException("searchRadiusBlocks < 1");
            if (maxBreaksPerPath < 0 || maxPlacesPerPath < 0) throw new IllegalArgumentException("negative mutation cap");
        }

        public BaritoneProofScope toScope() {
            return new BaritoneProofScope(profile, inventory, searchRadiusBlocks,
                    maxBreaksPerPath, maxPlacesPerPath, header.snapshotRevision(), header.controlEpoch());
        }
    }

    public record BaritoneReachabilityResult(
            String algorithm,
            SnapshotHeader header,
            BaritoneProofScope scope,
            ReachabilityVerdict verdict,
            IncompletenessCause incompletenessCause,
            List<BaritoneStep> witnessPath,
            int componentSize,
            int boundaryWitnessCount,
            boolean cacheHit,
            boolean snapshotStale,
            boolean budgetExhausted,
            int nodesExpanded,
            int opsConsumed,
            long elapsedNanos,
            String reason) {

        public BaritoneReachabilityResult {
            Objects.requireNonNull(algorithm, "algorithm");
            Objects.requireNonNull(header, "header");
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(verdict, "verdict");
            Objects.requireNonNull(incompletenessCause, "incompletenessCause");
            witnessPath = witnessPath == null ? List.of() : List.copyOf(witnessPath);
            reason = FlightSummary.clamp(reason);
        }

        public FlightSummary toFlightSummary() {
            String detail = String.format(Locale.ROOT,
                    "v=%s inc=%s comp=%d w=%d hit=%s n=%d ops=%d r=%s",
                    verdict.name(), incompletenessCause.name(), componentSize, boundaryWitnessCount,
                    cacheHit, nodesExpanded, opsConsumed, reason);
            return new FlightSummary("research.m2.baritone", algorithm, verdict.name(),
                    header.controlEpoch(), header.snapshotRevision(), detail,
                    Map.of(
                            "incompleteness", incompletenessCause.name(),
                            "compSize", componentSize,
                            "witnesses", boundaryWitnessCount,
                            "cacheHit", cacheHit,
                            "nodes", nodesExpanded,
                            "ops", opsConsumed));
        }
    }
}
