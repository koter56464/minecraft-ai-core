package dev.mcaicore.research.reachability;

import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.reachability.ReachabilityContracts.*;
import dev.mcaicore.research.reachability.ReachabilityWorldView.ToolTier;
import java.util.*;

/**
 * M2 Research Method: Witness-Verified Local Reachability Certifier & Minimal Barrier Classifier.
 *
 * <p>Provides:
 * <ol>
 *   <li><b>Strict tri-state soundness ({@code REACHABLE | UNREACHABLE | UNKNOWN})</b>:
 *       returns {@code UNREACHABLE} IF AND ONLY IF the forward-reachable component {@code C = Reach(start)}
 *       under the explicit {@link ActionModel} closes completely inside {@code searchRadiusBlocks}
 *       with zero unloaded boundaries, zero budget exhaustion, and a fresh snapshot. Never blocks
 *       potentially reachable goals due to incomplete/stale data or global detours beyond local radius.</li>
 *   <li><b>Component-level Witness-Verified Memoization ({@code O(|∂C|)})</b>:
 *       caches the proven closed component {@code C} together with exact state codes of its boundary
 *       witness voxels {@code ∂C}. Any later query from ANY {@code s in C} to ANY NEW goal {@code g not in C}
 *       is certified in {@code O(|∂C|)} after verifying every witness voxel in {@code ∂C} is unchanged —
 *       preventing both repeated trap re-searches across rotating exploration goals AND stale cache
 *       false-blocks when blocks are broken/placed (even without a revision bump!).</li>
 *   <li><b>Action-Model Ladder ({@code A0 -> A1}) Minimal Barrier Classification</b>:
 *       classifies the exact minimal barrier sealing {@code ∂C} respecting tool tiers, disposable
 *       scaffold counts, safe drops (2–3 blocks), protection zones, hazards, and travel bounds.</li>
 * </ol>
 */
public final class LocalReachabilityCertifier implements ReachabilityAnalyzer {

    private static final int[][] DIRS_4 = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] DIRS_8 = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };
    private static final int MAX_CERTIFICATES = 16;

    /** Compact immutable witness of a single voxel's state at certification time. */
    private record VoxelWitness(int x, int y, int z, int expectedStateCode) {}

    /** Proven closed finite component C with exact boundary witness ∂C and barrier classification. */
    private record ClosedComponentCertificate(
            ActionModel actionModel,
            AgentCapabilities capabilities,
            long controlEpoch,
            Set<Long> componentCells,
            List<VoxelWitness> boundaryWitnesses,
            BarrierWitness primaryBarrier,
            List<BarrierWitness> secondaryBarriers) {

        boolean isStillValid(ReachabilityWorldView world, ComputeBudget.Tracker tracker) {
            for (VoxelWitness w : boundaryWitnesses) {
                if (!tracker.consumeOp()) return false;
                if (!world.isLoaded(w.x(), w.y(), w.z())) return false;
                if (world.voxelStateCode(w.x(), w.y(), w.z()) != w.expectedStateCode()) {
                    return false;
                }
            }
            return true;
        }
    }

    private final ArrayDeque<ClosedComponentCertificate> certificates = new ArrayDeque<>();

    @Override
    public String name() {
        return "LOCAL_REACHABILITY_CERTIFIER";
    }

    @Override
    public void clearCache() {
        certificates.clear();
    }

    @Override
    public ReachabilityResult analyze(ReachabilityRequest req) {
        ComputeBudget.Tracker tracker = new ComputeBudget.Tracker(req.budget());
        ProofScope scope = req.toProofScope();
        boolean stale = req.header().isStale(req.maxFreshSnapshotAgeTicks());

        // Rule 1: Stale snapshot MUST return UNKNOWN (never falsely prove UNREACHABLE on stale data).
        if (stale) {
            return buildResult(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.STALE_SNAPSHOT, "Snapshot age exceeds maxFreshSnapshotAgeTicks"),
                    List.of(), List.of(), 0, 0, false, true, tracker, "STALE_SNAPSHOT");
        }

        ActionModel model = req.actionModel();
        // Rule 1b: If caller asks for break/place ActionModel that exceeds this local A0 movement verifier,
        // never falsely prove UNREACHABLE — defer to UNKNOWN (analysis soundness over over-claiming!).
        if (model.allowBreak() || model.allowPlace()) {
            return buildResult(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.BUDGET_OR_RADIUS_INCOMPLETE,
                            "Local A0 certifier does not prove unreachability under break/place action models"),
                    List.of(), List.of(), 0, 0, false, false, tracker, "UNMODELED_MUTATION_ACTIONS");
        }

        VoxelPos start = req.startCell();
        ReachabilityWorldView world = req.world();

        if (!world.isLoaded(start.x(), start.y(), start.z())) {
            return buildResult(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.UNLOADED_FRONTIER, "Start cell is unloaded"),
                    List.of(), List.of(), 0, 0, false, false, tracker, "START_UNLOADED");
        }
        double startSurf = world.standingSurfaceY(start.x(), start.y(), start.z(), model.allowSwimming());
        if (Double.isNaN(startSurf)) {
            return buildResult(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.NONE, "Start cell not standable under ActionModel"),
                    List.of(), List.of(), 0, 0, false, false, tracker, "START_UNSTANDABLE");
        }
        if (req.target().isSatisfiedBy(start)) {
            return buildResult(req, scope, ReachabilityVerdict.REACHABLE,
                    BarrierWitness.ofKind(BarrierKind.NONE, "Already satisfies target"),
                    List.of(), List.of(start), 1, 0, false, false, tracker, "AT_TARGET");
        }

        // Phase 0: Check existing witness-verified ClosedComponentCertificates in O(|∂C|)!
        // Note: Works across ANY new target g not in C and ANY start s in C, AND auto-invalidates
        // if a single voxel in ∂C changed OR capabilities/actionModel/controlEpoch changed!
        long startPack = start.pack();
        Iterator<ClosedComponentCertificate> it = certificates.iterator();
        while (it.hasNext()) {
            ClosedComponentCertificate cert = it.next();
            if (cert.controlEpoch() != req.header().controlEpoch()
                    || !cert.actionModel().equals(model)
                    || !cert.capabilities().equals(req.capabilities())) {
                continue;
            }
            if (!cert.componentCells().contains(startPack)) {
                continue;
            }
            // Check whether ANY cell in C satisfies the target (if so, target IS inside C -> run local path find).
            boolean targetInsideC = false;
            TargetSpec tgt = req.target();
            VoxelPos tc = tgt.targetCell();
            if (tgt.horizontalToleranceBlocks() == 0 && tgt.verticalToleranceBlocks() == 0) {
                targetInsideC = cert.componentCells().contains(tc.pack());
            } else {
                for (int dx = -tgt.horizontalToleranceBlocks(); dx <= tgt.horizontalToleranceBlocks() && !targetInsideC; dx++) {
                    for (int dz = -tgt.horizontalToleranceBlocks(); dz <= tgt.horizontalToleranceBlocks() && !targetInsideC; dz++) {
                        for (int dy = -tgt.verticalToleranceBlocks(); dy <= tgt.verticalToleranceBlocks(); dy++) {
                            if (cert.componentCells().contains(new VoxelPos(tc.x() + dx, tc.y() + dy, tc.z() + dz).pack())) {
                                targetInsideC = true;
                                break;
                            }
                        }
                    }
                }
            }
            if (targetInsideC) {
                break; // Target is inside C -> find witness path via BFS below.
            }
            if (cert.isStillValid(world, tracker)) {
                return buildResult(req, scope, ReachabilityVerdict.UNREACHABLE,
                        cert.primaryBarrier(), cert.secondaryBarriers(), List.of(),
                        cert.componentCells().size(), cert.boundaryWitnesses().size(),
                        true, false, tracker, "WITNESS_CERT_CACHE_HIT");
            } else {
                // World mutated on ∂C! Evict stale certificate immediately and re-certify fresh!
                it.remove();
            }
        }

        // Phase 1: Exact bounded local forward component expansion under ActionModel.
        // Witness collection is strictly DEFERRED to Phase 2 so REACHABLE and UNKNOWN outcomes
        // (open terrain, unloaded seams, budget exhaustion) incur ZERO witness-map overhead!
        ArrayDeque<VoxelPos> queue = new ArrayDeque<>();
        Map<Long, VoxelPos> parentMap = new HashMap<>(128);
        Map<Long, Double> surfMap = new HashMap<>(128);
        List<VoxelPos> componentList = new ArrayList<>(64);
        queue.add(start);
        parentMap.put(startPack, null);
        surfMap.put(startPack, startSurf);
        componentList.add(start);

        boolean hitUnloaded = false;
        boolean hitRadius = false;
        int radius = req.searchRadiusBlocks();
        int maxDrop = model.reversibleOnly() ? Math.min(1, model.maxFallHeight()) : model.maxFallHeight();

        while (!queue.isEmpty()) {
            if (!tracker.consumeNode()) break;
            VoxelPos cur = queue.poll();
            double curSurf = surfMap.get(cur.pack());

            for (int[] d : DIRS_8) {
                if (!tracker.consumeOp()) break;
                int nx = cur.x() + d[0];
                int nz = cur.z() + d[1];

                if (world.touchesUnloadedColumn(nx, nz, curSurf - Math.max(maxDrop, 1) - 1, curSurf + 3.0)) {
                    hitUnloaded = true;
                    continue;
                }

                for (int dy = 1; dy >= -maxDrop; dy--) {
                    int ny = cur.y() + dy;
                    double toSurf = SimpleBoundedSearchBaseline.tryStep(cur, curSurf, nx, ny, nz, model, world);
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
                        componentList.add(next);
                        if (req.target().isSatisfiedBy(next)) {
                            return buildResult(req, scope, ReachabilityVerdict.REACHABLE,
                                    BarrierWitness.ofKind(BarrierKind.NONE, "Local path certified"),
                                    List.of(), reconstruct(next, parentMap),
                                    componentList.size(), 0, false, false, tracker, "REACHABLE_LOCAL_PATH");
                        }
                        queue.add(next);
                    }
                    break;
                }
            }
            if (tracker.isExhausted()) break;
        }

        int compSize = componentList.size();

        // Soundness Gate: NEVER emit UNREACHABLE if any incompleteness flag tripped!
        if (tracker.isExhausted()) {
            return buildResult(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.BUDGET_OR_RADIUS_INCOMPLETE, "Budget exhausted: " + tracker.exhaustionReason()),
                    List.of(), List.of(), compSize, 0, false, false, tracker, "UNKNOWN_BUDGET_" + tracker.exhaustionReason());
        }
        if (hitUnloaded) {
            return buildResult(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.UNLOADED_FRONTIER, "Frontier touches unloaded chunk; cannot prove unreachable"),
                    List.of(), List.of(), compSize, 0, false, false, tracker, "UNKNOWN_UNLOADED_FRONTIER");
        }
        if (hitRadius) {
            return buildResult(req, scope, ReachabilityVerdict.UNKNOWN,
                    BarrierWitness.ofKind(BarrierKind.BUDGET_OR_RADIUS_INCOMPLETE, "Component exits local search radius; defer to global planner"),
                    List.of(), List.of(), compSize, 0, false, false, tracker, "UNKNOWN_RADIUS_EXIT");
        }

        // Phase 2: Component C is PROVEN CLOSED under ActionModel!
        // Lazily assemble complete structural-induction voxel witness closure W(C) ONLY now.
        List<VoxelWitness> witnessList = buildLazyWitnessClosure(componentList, parentMap.keySet(), maxDrop, world);

        // Classify minimal A0 -> A1 barriers along ∂C (respecting tool tiers, scaffold inventory, protection, hazards).
        List<BarrierWitness> barriers = classifyBoundaryBarriers(componentList, surfMap, parentMap.keySet(), req, tracker);
        BarrierWitness primary = barriers.isEmpty()
                ? BarrierWitness.ofKind(BarrierKind.IMPENETRABLE, "No 1-block dig, 1-block scaffold, or 2-3 block drop exits C")
                : barriers.getFirst();
        List<BarrierWitness> secondary = barriers.size() <= 1 ? List.of() : barriers.subList(1, barriers.size());

        ClosedComponentCertificate cert = new ClosedComponentCertificate(
                model, req.capabilities(), req.header().controlEpoch(),
                Set.copyOf(parentMap.keySet()), witnessList, primary, secondary);
        if (certificates.size() >= MAX_CERTIFICATES) {
            certificates.removeFirst();
        }
        certificates.addLast(cert);

        return buildResult(req, scope, ReachabilityVerdict.UNREACHABLE,
                primary, secondary, List.of(), compSize, witnessList.size(),
                false, false, tracker, "CERTIFIED_CLOSED_COMPONENT");
    }

    /**
     * Classifies minimal A1 exits crossing ∂C in priority order (cheapest / lowest-intervention first):
     * SAFE_DROP_2_3 > ONE_BLOCK_DIG > ONE_BLOCK_SCAFFOLD > TOOL_TIER_INSUFFICIENT >
     * NO_SCAFFOLD_BLOCKS > PROTECTION_WALL > HAZARD_WALL > TRAVEL_BOUNDS > IMPENETRABLE.
     */
    private List<BarrierWitness> classifyBoundaryBarriers(
            List<VoxelPos> component,
            Map<Long, Double> surfMap,
            Set<Long> compSet,
            ReachabilityRequest req,
            ComputeBudget.Tracker tracker) {
        ReachabilityWorldView world = req.world();
        ActionModel model = req.actionModel();
        AgentCapabilities caps = req.capabilities();

        Map<BarrierKind, BarrierWitness> found = new EnumMap<>(BarrierKind.class);

        for (VoxelPos u : component) {
            if (!tracker.consumeOp()) break;
            double uSurf = surfMap.get(u.pack());

            for (int[] d : DIRS_4) {
                int nx = u.x() + d[0];
                int nz = u.z() + d[1];
                if (!world.isLoaded(nx, u.y(), nz)) continue;

                // 1. Travel bounds check.
                if (!world.isWithinTravelBounds(nx, u.y(), nz)) {
                    found.putIfAbsent(BarrierKind.TRAVEL_BOUNDS,
                            new BarrierWitness(BarrierKind.TRAVEL_BOUNDS, u, new VoxelPos(nx, u.y(), nz),
                                    ToolTier.NONE, 0, "Blocked by travel-bounds policy"));
                    continue;
                }

                // 2. Hazard / liquid wall check.
                if (!world.isHazardFreeSpace(nx, u.y(), nz) || (!model.allowSwimming() && world.isLiquid(nx, u.y(), nz))) {
                    found.putIfAbsent(BarrierKind.HAZARD_WALL,
                            new BarrierWitness(BarrierKind.HAZARD_WALL, u, new VoxelPos(nx, u.y(), nz),
                                    ToolTier.NONE, 0, "Blocked by hazard or disallowed liquid"));
                    continue;
                }

                // 3. Safe irreversible drop of 2..3 blocks outside C (when A0 restricted drop to <= 1).
                if (!found.containsKey(BarrierKind.SAFE_DROP_2_3)) {
                    for (int drop = 2; drop <= 3; drop++) {
                        int ny = u.y() - drop;
                        if (compSet.contains(new VoxelPos(nx, ny, nz).pack())) continue;
                        double landSurf = world.standingSurfaceY(nx, ny, nz, model.allowSwimming());
                        if (!Double.isNaN(landSurf) && (uSurf - landSurf) <= 3.05
                                && world.hasHeadroomUpTo(nx, nz, landSurf, uSurf + ReachabilityWorldView.PLAYER_HEIGHT, model.allowSwimming())) {
                            found.put(BarrierKind.SAFE_DROP_2_3,
                                    new BarrierWitness(BarrierKind.SAFE_DROP_2_3, u, new VoxelPos(nx, ny, nz),
                                            ToolTier.NONE, drop, "2-3 block safe non-reversible drop exits C"));
                            break;
                        }
                    }
                }

                // 4. 1-block or 2-block horizontal dig through wall at (nx, u.y()..u.y()+1, nz) leading to standable space beyond.
                boolean solidFeet = world.isSolidBlock(nx, u.y(), nz);
                boolean solidHead = world.isSolidBlock(nx, u.y() + 1, nz);
                if (solidFeet || solidHead) {
                    // Check if cell (nx, u.y(), nz) has floor below AND leads to a standable cell at (nx+d[0], *, nz+d[1]) or (nx, u.y(), nz) itself outside C!
                    boolean hasFloor = !Double.isNaN(world.supportTopY(nx, u.y() - 1, nz));
                    int bx = nx + d[0], bz = nz + d[1];
                    boolean beyondOutside = hasFloor
                            && !compSet.contains(new VoxelPos(nx, u.y(), nz).pack())
                            && (!Double.isNaN(world.standingSurfaceY(bx, u.y(), bz, model.allowSwimming()))
                                || !Double.isNaN(world.standingSurfaceY(bx, u.y() - 1, bz, model.allowSwimming()))
                                || !Double.isNaN(world.standingSurfaceY(bx, u.y() + 1, bz, model.allowSwimming())));
                    if (beyondOutside) {
                        boolean anyProtected = (solidFeet && world.isProtected(nx, u.y(), nz))
                                || (solidHead && world.isProtected(nx, u.y() + 1, nz));
                        if (anyProtected) {
                            found.putIfAbsent(BarrierKind.PROTECTION_WALL,
                                    new BarrierWitness(BarrierKind.PROTECTION_WALL, u, new VoxelPos(nx, u.y(), nz),
                                            ToolTier.UNBREAKABLE, 0, "Exit wall lies inside protected zone"));
                        } else {
                            ToolTier reqFeet = solidFeet ? world.requiredToolTierToMine(nx, u.y(), nz) : ToolTier.NONE;
                            ToolTier reqHead = solidHead ? world.requiredToolTierToMine(nx, u.y() + 1, nz) : ToolTier.NONE;
                            ToolTier maxReq = reqFeet.rank() >= reqHead.rank() ? reqFeet : reqHead;
                            VoxelPos witnessBlock = solidFeet ? new VoxelPos(nx, u.y(), nz) : new VoxelPos(nx, u.y() + 1, nz);
                            if (maxReq == ToolTier.UNBREAKABLE) {
                                // Truly unbreakable wall (e.g., bedrock) -> keep searching other faces.
                            } else if (caps.bestToolTier().canMine(maxReq)) {
                                found.putIfAbsent(BarrierKind.ONE_BLOCK_DIG,
                                        new BarrierWitness(BarrierKind.ONE_BLOCK_DIG, u, witnessBlock,
                                                maxReq, 0, "Mineable wall opens exit (tool tier sufficient)"));
                            } else {
                                found.putIfAbsent(BarrierKind.TOOL_TIER_INSUFFICIENT,
                                        new BarrierWitness(BarrierKind.TOOL_TIER_INSUFFICIENT, u, witnessBlock,
                                                maxReq, 0, "Requires " + maxReq + " tool; agent has " + caps.bestToolTier()));
                            }
                        }
                    }
                }

                // 5. 1-block pillar/scaffold up to ledge at (nx, u.y()+2, nz) (2-block vertical step out of pit!).
                int ledgeY = u.y() + 2;
                if (!compSet.contains(new VoxelPos(nx, ledgeY, nz).pack())) {
                    double ledgeSurf = world.standingSurfaceY(nx, ledgeY, nz, model.allowSwimming());
                    if (!Double.isNaN(ledgeSurf) && (ledgeSurf - uSurf) > 1.25 && (ledgeSurf - uSurf) <= 2.25) {
                        // Pillaring 1 block at u requires headroom up to u.y()+3 and u not protected!
                        boolean canPlace = !world.isProtected(u.x(), u.y(), u.z())
                                && world.hasHeadroomUpTo(u.x(), u.z(), uSurf + 1.0, ledgeSurf + ReachabilityWorldView.PLAYER_HEIGHT + 0.05, model.allowSwimming());
                        if (canPlace) {
                            if (caps.disposableScaffoldBlocks() >= 1) {
                                found.putIfAbsent(BarrierKind.ONE_BLOCK_SCAFFOLD,
                                        new BarrierWitness(BarrierKind.ONE_BLOCK_SCAFFOLD, u, u,
                                                ToolTier.NONE, 0, "1-block pillar scaffold reaches 2-block ledge"));
                            } else {
                                found.putIfAbsent(BarrierKind.NO_SCAFFOLD_BLOCKS,
                                        new BarrierWitness(BarrierKind.NO_SCAFFOLD_BLOCKS, u, u,
                                                ToolTier.NONE, 0, "2-block ledge reachable via 1 scaffold block, but inventory has 0"));
                            }
                        } else if (world.isProtected(u.x(), u.y(), u.z())) {
                            found.putIfAbsent(BarrierKind.PROTECTION_WALL,
                                    new BarrierWitness(BarrierKind.PROTECTION_WALL, u, u,
                                            ToolTier.UNBREAKABLE, 0, "Scaffold placement blocked by protection zone"));
                        }
                    }
                }

                // 6. 1-block horizontal bridge scaffold over a 1-block gap/pit at (nx, u.y()-1, nz).
                if (Double.isNaN(world.supportTopY(nx, u.y() - 1, nz))
                        && !world.isSolidBlock(nx, u.y(), nz)
                        && !world.isSolidBlock(nx, u.y() + 1, nz)
                        && world.isHazardFreeSpace(nx, u.y(), nz)
                        && world.isHazardFreeSpace(nx, u.y() + 1, nz)) {
                    int bx = nx + d[0], bz = nz + d[1];
                    if (!compSet.contains(new VoxelPos(bx, u.y(), bz).pack())
                            && !Double.isNaN(world.standingSurfaceY(bx, u.y(), bz, model.allowSwimming()))) {
                        VoxelPos bridgePos = new VoxelPos(nx, u.y() - 1, nz);
                        if (world.isProtected(bridgePos.x(), bridgePos.y(), bridgePos.z())) {
                            found.putIfAbsent(BarrierKind.PROTECTION_WALL,
                                    new BarrierWitness(BarrierKind.PROTECTION_WALL, u, bridgePos,
                                            ToolTier.UNBREAKABLE, 0, "Bridge placement blocked by protection zone"));
                        } else if (caps.disposableScaffoldBlocks() >= 1) {
                            found.putIfAbsent(BarrierKind.ONE_BLOCK_SCAFFOLD,
                                    new BarrierWitness(BarrierKind.ONE_BLOCK_SCAFFOLD, u, bridgePos,
                                            ToolTier.NONE, 0, "1-block bridge crosses gap to reachable floor"));
                        } else {
                            found.putIfAbsent(BarrierKind.NO_SCAFFOLD_BLOCKS,
                                    new BarrierWitness(BarrierKind.NO_SCAFFOLD_BLOCKS, u, bridgePos,
                                            ToolTier.NONE, 0, "Gap bridgeable with 1 scaffold block, but inventory has 0"));
                        }
                    }
                }
            }
        }

        // Order barriers strictly from actionable/lowest-cost upgrades to unactionable hard walls.
        BarrierKind[] priority = {
                BarrierKind.SAFE_DROP_2_3,
                BarrierKind.ONE_BLOCK_DIG,
                BarrierKind.ONE_BLOCK_SCAFFOLD,
                BarrierKind.TOOL_TIER_INSUFFICIENT,
                BarrierKind.NO_SCAFFOLD_BLOCKS,
                BarrierKind.PROTECTION_WALL,
                BarrierKind.HAZARD_WALL,
                BarrierKind.TRAVEL_BOUNDS
        };
        List<BarrierWitness> ordered = new ArrayList<>();
        for (BarrierKind k : priority) {
            BarrierWitness w = found.get(k);
            if (w != null) ordered.add(w);
        }
        return ordered;
    }

    /**
     * Lazily builds the complete structural-induction voxel witness closure W(C) ONLY after
     * Phase 1 has proven C is closed. Covers every voxel queried by {@code tryStep} for any
     * transition leaving C (interior [y-1..y+3], boundary neighbors [y-maxDrop-1..y+3], and
     * diagonal corner clearance columns).
     */
    private static List<VoxelWitness> buildLazyWitnessClosure(
            List<VoxelPos> component, Set<Long> compSet, int maxDrop, ReachabilityWorldView world) {
        Map<Long, VoxelWitness> witnessMap = new LinkedHashMap<>(component.size() * 8);
        for (VoxelPos u : component) {
            for (int wy = u.y() - 1; wy <= u.y() + 3; wy++) {
                recordWitness(u.x(), wy, u.z(), world, witnessMap);
            }
            for (int[] d : DIRS_8) {
                int nx = u.x() + d[0];
                int nz = u.z() + d[1];
                // If column (nx, nz) does not already contain a cell at the exact same height in C,
                // watch its full vertical transition band [u.y - maxDrop - 1 .. u.y + 3].
                if (!compSet.contains(VoxelPos.pack(nx, u.y(), nz))) {
                    for (int wy = u.y() - maxDrop - 1; wy <= u.y() + 3; wy++) {
                        recordWitness(nx, wy, nz, world, witnessMap);
                    }
                    if (d[0] != 0 && d[1] != 0) {
                        for (int wy = u.y() - 1; wy <= u.y() + 3; wy++) {
                            recordWitness(u.x() + d[0], wy, u.z(), world, witnessMap);
                            recordWitness(u.x(), wy, u.z() + d[1], world, witnessMap);
                        }
                    }
                }
            }
        }
        return List.copyOf(witnessMap.values());
    }

    private static void recordWitness(int x, int y, int z, ReachabilityWorldView world,
                                      Map<Long, VoxelWitness> witnessMap) {
        long pack = VoxelPos.pack(x, y, z);
        if (!witnessMap.containsKey(pack)) {
            witnessMap.put(pack, new VoxelWitness(x, y, z, world.voxelStateCode(x, y, z)));
        }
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

    private ReachabilityResult buildResult(
            ReachabilityRequest req, ProofScope scope, ReachabilityVerdict verdict,
            BarrierWitness primary, List<BarrierWitness> secondary, List<VoxelPos> path,
            int compSize, int witnessCount, boolean cacheHit, boolean stale,
            ComputeBudget.Tracker tracker, String reason) {
        return new ReachabilityResult(
                name(), req.header(), scope, verdict, primary, secondary, path,
                compSize, witnessCount, cacheHit, stale, tracker.isExhausted(),
                tracker.nodes(), tracker.ops(), tracker.elapsedNanos(), reason);
    }
}
