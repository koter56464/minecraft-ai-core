package dev.mcaicore.research.reachability;

import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.reachability.ReachabilityContracts.*;
import java.util.*;

/**
 * M2 Simple Baselines: Bounded BFS + Failed-Attempt Caching.
 *
 * <p>Implements two baselines for honest comparison against {@link LocalReachabilityCertifier}:
 * <ul>
 *   <li>{@link Mode#NAIVE_TTL_FAILURE_CACHE}: Standard bounded BFS caching failed {@code (start, target)}
 *       pairs for {@code failureTtlTicks} ticks (classic simple cooldown cache; demonstrates staleness
 *       false-blocks when world mutates within TTL, and missed cache hits when targets rotate).</li>
 *   <li>{@link Mode#STRICT_REVISION_GOAL_CACHE}: Strongest simple baseline — enforces strict tri-state
 *       soundness (returns {@code UNKNOWN} on unloaded/radius/budget/stale) and fences failed-attempt
 *       cache entries on {@code (start, target, snapshotRevision, actionModel, capabilities)} so it NEVER
 *       produces false unreachability, but still caches per-goal rather than per-component and provides
 *       no A0->A1 barrier classification.</li>
 * </ul>
 */
public final class SimpleBoundedSearchBaseline implements ReachabilityAnalyzer {

    public enum Mode { NAIVE_TTL_FAILURE_CACHE, STRICT_REVISION_GOAL_CACHE }

    private static final int[][] DIRS_8 = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    private static final int MAX_CACHE_ENTRIES = 256;

    private record NaiveCacheKey(long startPack, long targetPack, long controlEpoch) {}
    private record NaiveCacheEntry(long cachedAtWorldTick, int componentSize) {}

    private record StrictCacheKey(
            long startPack, long targetPack, long snapshotRevision,
            long controlEpoch, ActionModel model, AgentCapabilities caps, int radius) {}

    private final Mode mode;
    private final long failureTtlTicks;
    private final Map<NaiveCacheKey, NaiveCacheEntry> naiveCache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<NaiveCacheKey, NaiveCacheEntry> eldest) {
            return size() > MAX_CACHE_ENTRIES;
        }
    };
    private final Map<StrictCacheKey, Integer> strictCache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<StrictCacheKey, Integer> eldest) {
            return size() > MAX_CACHE_ENTRIES;
        }
    };

    public SimpleBoundedSearchBaseline(Mode mode) {
        this(mode, 100L);
    }

    public SimpleBoundedSearchBaseline(Mode mode, long failureTtlTicks) {
        this.mode = Objects.requireNonNull(mode, "mode");
        this.failureTtlTicks = failureTtlTicks;
    }

    @Override
    public String name() {
        return mode == Mode.NAIVE_TTL_FAILURE_CACHE
                ? "BASELINE_NAIVE_TTL_CACHE"
                : "BASELINE_STRICT_GOAL_CACHE";
    }

    @Override
    public void clearCache() {
        naiveCache.clear();
        strictCache.clear();
    }

    @Override
    public ReachabilityResult analyze(ReachabilityRequest req) {
        ComputeBudget.Tracker tracker = new ComputeBudget.Tracker(req.budget());
        boolean stale = req.header().isStale(req.maxFreshSnapshotAgeTicks());
        ProofScope scope = req.toProofScope();

        if (mode == Mode.STRICT_REVISION_GOAL_CACHE && stale) {
            return result(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.STALE_SNAPSHOT, "Snapshot age exceeds freshness limit"),
                    List.of(), 0, false, true, tracker, "STALE_SNAPSHOT");
        }
        if (mode == Mode.STRICT_REVISION_GOAL_CACHE && (req.actionModel().allowBreak() || req.actionModel().allowPlace())) {
            return result(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.BUDGET_OR_RADIUS_INCOMPLETE, "Break/place model outside A0 search"),
                    List.of(), 0, false, false, tracker, "UNMODELED_MUTATION_ACTIONS");
        }

        // Check failed-attempt cache first.
        if (mode == Mode.NAIVE_TTL_FAILURE_CACHE) {
            NaiveCacheKey key = new NaiveCacheKey(
                    req.startCell().pack(), req.target().targetCell().pack(), req.header().controlEpoch());
            NaiveCacheEntry entry = naiveCache.get(key);
            if (entry != null && (req.header().worldTick() - entry.cachedAtWorldTick()) <= failureTtlTicks) {
                return result(req, scope, ReachabilityVerdict.UNREACHABLE,
                        BarrierWitness.ofKind(BarrierKind.NONE, "Cached failed attempt within TTL"),
                        List.of(), entry.componentSize(), true, stale, tracker, "NAIVE_TTL_CACHE_HIT");
            }
        } else {
            StrictCacheKey key = new StrictCacheKey(
                    req.startCell().pack(), req.target().targetCell().pack(),
                    req.header().snapshotRevision(), req.header().controlEpoch(),
                    req.actionModel(), req.capabilities(), req.searchRadiusBlocks());
            Integer compSize = strictCache.get(key);
            if (compSize != null) {
                return result(req, scope, ReachabilityVerdict.UNREACHABLE,
                        BarrierWitness.ofKind(BarrierKind.NONE, "Revision-fenced per-goal cache hit"),
                        List.of(), compSize, true, false, tracker, "STRICT_GOAL_CACHE_HIT");
            }
        }

        VoxelPos start = req.startCell();
        ReachabilityWorldView world = req.world();
        ActionModel model = req.actionModel();
        if (!world.isLoaded(start.x(), start.y(), start.z())) {
            return result(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.UNLOADED_FRONTIER, "Start cell unloaded"),
                    List.of(), 0, false, stale, tracker, "START_UNLOADED");
        }
        double startSurf = world.standingSurfaceY(start.x(), start.y(), start.z(), model.allowSwimming());
        if (Double.isNaN(startSurf)) {
            return result(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.NONE, "Start cell not standable"),
                    List.of(), 0, false, stale, tracker, "START_UNSTANDABLE");
        }
        if (req.target().isSatisfiedBy(start)) {
            return result(req, scope, ReachabilityVerdict.REACHABLE,
                    BarrierWitness.ofKind(BarrierKind.NONE, "Already at target"),
                    List.of(start), 1, false, stale, tracker, "AT_TARGET");
        }

        // Standard bounded local BFS over actionModel.
        ArrayDeque<VoxelPos> queue = new ArrayDeque<>();
        Map<Long, VoxelPos> parentMap = new HashMap<>(128);
        Map<Long, Double> surfMap = new HashMap<>(128);
        queue.add(start);
        parentMap.put(start.pack(), null);
        surfMap.put(start.pack(), startSurf);

        boolean hitUnloaded = false;
        boolean hitRadius = false;
        int radius = req.searchRadiusBlocks();

        while (!queue.isEmpty()) {
            if (!tracker.consumeNode()) break;
            VoxelPos cur = queue.poll();
            double curSurf = surfMap.get(cur.pack());

            for (int[] d : DIRS_8) {
                if (!tracker.consumeOp()) break;
                int nx = cur.x() + d[0];
                int nz = cur.z() + d[1];
                if (world.touchesUnloadedColumn(nx, nz, curSurf - model.maxFallHeight(), curSurf + 2.5)) {
                    hitUnloaded = true;
                    continue;
                }
                int maxDrop = model.reversibleOnly() ? Math.min(1, model.maxFallHeight()) : model.maxFallHeight();
                for (int dy = 1; dy >= -maxDrop; dy--) {
                    int ny = cur.y() + dy;
                    double toSurf = tryStep(cur, curSurf, nx, ny, nz, model, world);
                    if (Double.isNaN(toSurf)) continue;

                    VoxelPos next = new VoxelPos(nx, ny, nz);
                    if (Math.abs(nx - start.x()) > radius
                            || Math.abs(nz - start.z()) > radius
                            || Math.abs(ny - start.y()) > radius) {
                        hitRadius = true;
                        break;
                    }
                    long nPack = next.pack();
                    if (!parentMap.containsKey(nPack)) {
                        parentMap.put(nPack, cur);
                        surfMap.put(nPack, toSurf);
                        if (req.target().isSatisfiedBy(next)) {
                            return result(req, scope, ReachabilityVerdict.REACHABLE,
                                    BarrierWitness.ofKind(BarrierKind.NONE, "Local BFS path found"),
                                    reconstruct(next, parentMap), parentMap.size(), false, stale, tracker, "PATH_FOUND");
                        }
                        queue.add(next);
                    }
                    break;
                }
            }
            if (tracker.isExhausted()) break;
        }

        int compSize = parentMap.size();
        if (mode == Mode.NAIVE_TTL_FAILURE_CACHE) {
            // Classic naive baseline bug: treats ANY bounded-BFS failure as UNREACHABLE and caches by TTL!
            // (Except when explicitly unloaded start; still caches budget/radius/unloaded failures as failed attempts!)
            naiveCache.put(new NaiveCacheKey(start.pack(), req.target().targetCell().pack(), req.header().controlEpoch()),
                    new NaiveCacheEntry(req.header().worldTick(), compSize));
            return result(req, scope, ReachabilityVerdict.UNREACHABLE,
                    BarrierWitness.ofKind(BarrierKind.NONE, "Bounded BFS failed (naive TTL cached)"),
                    List.of(), compSize, false, stale, tracker, "NAIVE_BFS_FAILED");
        }

        // STRICT_REVISION_GOAL_CACHE: sound tri-state check.
        if (tracker.isExhausted()) {
            return result(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.BUDGET_OR_RADIUS_INCOMPLETE, "Budget exhausted: " + tracker.exhaustionReason()),
                    List.of(), compSize, false, false, tracker, "BUDGET_" + tracker.exhaustionReason());
        }
        if (hitUnloaded) {
            return result(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.UNLOADED_FRONTIER, "Touched unloaded chunk boundary"),
                    List.of(), compSize, false, false, tracker, "UNLOADED_FRONTIER");
        }
        if (hitRadius) {
            return result(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.BUDGET_OR_RADIUS_INCOMPLETE, "Reached local search radius"),
                    List.of(), compSize, false, false, tracker, "RADIUS_BOUNDARY_HIT");
        }

        strictCache.put(new StrictCacheKey(start.pack(), req.target().targetCell().pack(),
                req.header().snapshotRevision(), req.header().controlEpoch(),
                req.actionModel(), req.capabilities(), req.searchRadiusBlocks()), compSize);
        return result(req, scope, ReachabilityVerdict.UNREACHABLE,
                BarrierWitness.ofKind(BarrierKind.NONE, "Closed component exhausted (no barrier classification)"),
                List.of(), compSize, false, false, tracker, "STRICT_CLOSED_UNREACHABLE");
    }

    static double tryStep(VoxelPos from, double fromSurf, int nx, int ny, int nz,
                          ActionModel model, ReachabilityWorldView world) {
        double toSurf = world.standingSurfaceY(nx, ny, nz, model.allowSwimming());
        if (Double.isNaN(toSurf)) return Double.NaN;

        double dh = toSurf - fromSurf;
        if (dh > 1.25 + 1e-6) return Double.NaN;
        int maxDrop = model.reversibleOnly() ? Math.min(1, model.maxFallHeight()) : model.maxFallHeight();
        if (dh < -(maxDrop + 0.05)) return Double.NaN;

        int dx = nx - from.x(), dz = nz - from.z();
        if (dx != 0 && dz != 0) {
            double maxFloor = Math.max(fromSurf, toSurf);
            if (!world.hasHeadroomUpTo(from.x() + dx, from.z(), maxFloor, maxFloor + ReachabilityWorldView.PLAYER_HEIGHT, model.allowSwimming())
                    || !world.hasHeadroomUpTo(from.x(), from.z() + dz, maxFloor, maxFloor + ReachabilityWorldView.PLAYER_HEIGHT, model.allowSwimming())) {
                return Double.NaN;
            }
        }
        if (dh > 0.6 + 1e-6) {
            // Vanilla MC jump onto +1 block succeeds under 3-block ceiling (toSurf + 1.8 = 2.8 < 3.0).
            if (!world.hasHeadroomUpTo(from.x(), from.z(), fromSurf, toSurf + ReachabilityWorldView.PLAYER_HEIGHT + 0.05, model.allowSwimming())) {
                return Double.NaN;
            }
        } else if (dh < -0.01) {
            if (!world.hasHeadroomUpTo(nx, nz, toSurf, fromSurf + ReachabilityWorldView.PLAYER_HEIGHT, model.allowSwimming())) {
                return Double.NaN;
            }
        }
        return toSurf;
    }

    private static List<VoxelPos> reconstruct(VoxelPos end, Map<Long, VoxelPos> parentMap) {
        LinkedList<VoxelPos> path = new LinkedList<>();
        VoxelPos cur = end;
        while (cur != null) {
            path.addFirst(cur);
            cur = parentMap.get(cur.pack());
        }
        return List.copyOf(path);
    }

    private ReachabilityResult result(
            ReachabilityRequest req, ProofScope scope, ReachabilityVerdict verdict,
            BarrierWitness primary, List<VoxelPos> path, int compSize,
            boolean cacheHit, boolean stale, ComputeBudget.Tracker tracker, String reason) {
        return new ReachabilityResult(
                name(), req.header(), scope, verdict, primary, List.of(), path,
                compSize, 0, cacheHit, stale, tracker.isExhausted(),
                tracker.nodes(), tracker.ops(), tracker.elapsedNanos(), reason);
    }
}
