package dev.mcaicore.research.baritone;

import dev.mcaicore.research.baritone.BaritoneProfile.PlayerInventoryState;
import dev.mcaicore.research.baritone.BaritoneReachabilityContracts.*;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.reachability.ReachabilityContracts.ReachabilityVerdict;
import dev.mcaicore.research.reachability.ReachabilityWorldView;
import dev.mcaicore.research.reachability.ReachabilityWorldView.ToolTier;
import java.util.*;

/**
 * Phase 3 M2 Research Method: Baritone-Compatible Local Reachability Certifier.
 *
 * <p>Implements the <b>Sound Over-Approximation / Model-Completeness Gate (Theorem M2-P3)</b>:
 * <ul>
 *   <li>Models real Baritone movement primitives faithfully: walk/slabs/stairs, jump ascend (+1),
 *       drops up to {@code maxFallHeightNoWater}, sprint-dependent {@code MovementParkour}
 *       (2-block walk jump, 2..4-block sprint jump when {@code foodLevel >= 7}, +1 parkour ascend),
 *       {@code allowSwimming} (water traverse, vertical swim-up, shore exit, unlimited water fall-cancel),
 *       bounded {@code allowBreak} (tool tier, protection, {@code strictLiquidCheck}, {@code allowDownward}),
 *       and bounded {@code allowPlace} (pillar +1, bridge 1-block gap, inventory count, protection).</li>
 *   <li><b>Zero false UNREACHABLE guarantee:</b> emits {@code UNREACHABLE} IF AND ONLY IF the forward
 *       component closes completely with ZERO unloaded boundaries, ZERO radius exits, ZERO budget exhaustion,
 *       ZERO stale snapshots, ZERO mutation-budget caps hit, ZERO unmodeled interactive blocks (doors,
 *       ladders, vines, trapdoors) touching the frontier, and ZERO active unmodeled Baritone settings
 *       ({@code allowParkourPlace}, {@code allowWaterBucketFall} with bucket, {@code assumeWalkOnWater},
 *       {@code assumeStep}) that could cross ∂C!</li>
 *   <li>Preserves Phase 2.1 lazy Phase-2 {@code witnessMap} assembly + O(|∂C|) rotating-goal cache hits!</li>
 * </ul>
 */
public final class BaritoneCompatibleReachabilityCertifier {

    private static final int[][] CARDINAL_4 = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] DIRS_8 = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };
    private static final int MAX_CERTIFICATES = 16;

    private record VoxelWitness(int x, int y, int z, int stateCode) {}

    private record ClosedCert(
            BaritoneProfile profile,
            PlayerInventoryState inventory,
            long controlEpoch,
            Set<Long> componentCells,
            List<VoxelWitness> witnesses) {

        boolean isValid(BaritoneWorldView world, ComputeBudget.Tracker tracker) {
            for (VoxelWitness w : witnesses) {
                if (!tracker.consumeOp()) return false;
                if (!world.isLoaded(w.x(), w.y(), w.z())) return false;
                if (world.voxelStateCode(w.x(), w.y(), w.z()) != w.stateCode()) return false;
            }
            return true;
        }
    }

    private static final class SearchState {
        final VoxelPos cell;
        final double surfaceY; // NaN if swimming
        final boolean inWater;
        final int breaksUsed;
        final int placesUsed;
        final MoveKind moveKind;
        final VoxelPos editedBlock;
        final SearchState parent;

        SearchState(VoxelPos cell, double surfaceY, boolean inWater, int breaksUsed, int placesUsed,
                    MoveKind moveKind, VoxelPos editedBlock, SearchState parent) {
            this.cell = cell; this.surfaceY = surfaceY; this.inWater = inWater;
            this.breaksUsed = breaksUsed; this.placesUsed = placesUsed;
            this.moveKind = moveKind; this.editedBlock = editedBlock; this.parent = parent;
        }
    }

    private final ArrayDeque<ClosedCert> certificates = new ArrayDeque<>();

    public String name() {
        return "BARITONE_COMPATIBLE_CERTIFIER";
    }

    public void clearCache() {
        certificates.clear();
    }

    public BaritoneReachabilityResult analyze(BaritoneReachabilityRequest req) {
        ComputeBudget.Tracker tracker = new ComputeBudget.Tracker(req.budget());
        BaritoneProofScope scope = req.toScope();
        boolean stale = req.header().isStale(req.maxFreshSnapshotAgeTicks());

        if (stale) {
            return res(req, scope, ReachabilityVerdict.UNKNOWN, IncompletenessCause.STALE_SNAPSHOT,
                    List.of(), 0, 0, false, true, tracker, "STALE_SNAPSHOT");
        }

        BaritoneProfile prof = req.profile();
        PlayerInventoryState inv = req.inventory();
        BaritoneWorldView world = req.world();
        VoxelPos start = req.startCell();

        // Check globally unmodeled Baritone movement assumptions that alter every step unconditionally.
        if (prof.assumeStep() || prof.assumeWalkOnWater()) {
            return res(req, scope, ReachabilityVerdict.UNKNOWN, IncompletenessCause.UNMODELED_BARITONE_SETTING,
                    List.of(), 0, 0, false, false, tracker, "UNMODELED_ASSUME_STEP_OR_WALK_ON_WATER");
        }
        if (!world.isLoaded(start.x(), start.y(), start.z())) {
            return res(req, scope, ReachabilityVerdict.UNKNOWN, IncompletenessCause.UNLOADED_FRONTIER,
                    List.of(), 0, 0, false, false, tracker, "START_UNLOADED");
        }

        double startSurf = world.standingSurfaceY(start.x(), start.y(), start.z(), prof.allowSwimming());
        boolean startSwim = Double.isNaN(startSurf) && prof.allowSwimming() && world.canSwimIn(start.x(), start.y(), start.z());
        if (Double.isNaN(startSurf) && !startSwim) {
            return res(req, scope, ReachabilityVerdict.UNKNOWN, IncompletenessCause.NONE,
                    List.of(), 0, 0, false, false, tracker, "START_NOT_STANDABLE_OR_SWIMMABLE");
        }
        if (req.target().isSatisfiedBy(start)) {
            return res(req, scope, ReachabilityVerdict.REACHABLE, IncompletenessCause.NONE,
                    List.of(new BaritoneStep(start, MoveKind.START, null)), 1, 0, false, false, tracker, "AT_TARGET");
        }

        // Phase 0: Check witness-verified closed component cache in O(|∂C|) across novel rotating goals!
        long startPack = start.pack();
        Iterator<ClosedCert> it = certificates.iterator();
        while (it.hasNext()) {
            ClosedCert cert = it.next();
            if (cert.controlEpoch() != req.header().controlEpoch()
                    || !cert.profile().equals(prof)
                    || !cert.inventory().equals(inv)
                    || !cert.componentCells().contains(startPack)) {
                continue;
            }
            if (targetInsideComponent(req.target(), cert.componentCells())) {
                break; // Target lies inside C -> run BFS for witness path.
            }
            if (cert.isValid(world, tracker)) {
                return res(req, scope, ReachabilityVerdict.UNREACHABLE, IncompletenessCause.NONE,
                        List.of(), cert.componentCells().size(), cert.witnesses().size(),
                        true, false, tracker, "BARITONE_WITNESS_CACHE_HIT");
            } else {
                it.remove(); // World mutated on ∂C!
            }
        }

        // Phase 1: Bounded local BFS over real Baritone transitions (NO witnessMap allocated yet — lazy!).
        boolean canSprint = prof.allowSprint() && inv.canPhysicallySprint();
        int maxParkourDist = prof.allowParkour() ? (canSprint ? 4 : 2) : 0; // Baritone: 4b sprint, 2b walk!
        int maxBreaks = prof.allowBreak() ? req.maxBreaksPerPath() : 0;
        int maxPlaces = prof.allowPlace() ? Math.min(req.maxPlacesPerPath(), inv.disposableScaffoldBlocks()) : 0;
        int radius = req.searchRadiusBlocks();

        ArrayDeque<SearchState> queue = new ArrayDeque<>();
        // Store minimum (breaksUsed + placesUsed) seen per packed voxel so mutation-free paths dominate!
        Map<Long, Integer> bestCostAtCell = new HashMap<>(128);
        List<VoxelPos> componentList = new ArrayList<>(64);
        SearchState root = new SearchState(start, startSurf, startSwim, 0, 0, MoveKind.START, null, null);
        queue.add(root);
        bestCostAtCell.put(startPack, 0);
        componentList.add(start);

        boolean hitUnloaded = false;
        boolean hitRadius = false;
        boolean hitMutationCap = false;
        boolean hitUnmodeledInteractive = false;
        boolean hitUnmodeledSetting = false;

        while (!queue.isEmpty()) {
            if (!tracker.consumeNode()) break;
            SearchState cur = queue.poll();
            VoxelPos pos = cur.cell;
            double curSurf = cur.inWater ? pos.y() : cur.surfaceY;

            // Check if any unmodeled interactive block (door/ladder/vine/trapdoor) touches cur's immediate vicinity!
            if (touchesUnmodeledBlock(pos, world)) {
                hitUnmodeledInteractive = true;
            }

            // 1. Standard 8-direction walk / slab / jump / drop / swim / water-fall transitions.
            for (int[] d : DIRS_8) {
                if (!tracker.consumeOp()) break;
                int nx = pos.x() + d[0], nz = pos.z() + d[1];
                boolean diag = d[0] != 0 && d[1] != 0;

                if (world.touchesUnloadedColumn(nx, nz, curSurf - Math.max(prof.maxFallHeightNoWater(), 3) - 1, curSurf + 3.0)) {
                    hitUnloaded = true;
                    continue;
                }
                if (hasInteractiveAtColumn(nx, pos.y(), nz, world)) {
                    hitUnmodeledInteractive = true;
                }

                // 1a. Normal standing step/jump/drop (up to maxFallHeightNoWater).
                int maxDrop = prof.maxFallHeightNoWater();
                boolean steppedIntoCol = false;
                for (int dy = 1; dy >= -maxDrop; dy--) {
                    int ny = pos.y() + dy;
                    double toSurf = tryBaritoneGroundStep(pos, curSurf, cur.inWater, nx, ny, nz, prof, world);
                    if (Double.isNaN(toSurf)) continue;
                    steppedIntoCol = true;
                    MoveKind kind = cur.inWater ? MoveKind.SWIM_EXIT
                            : (toSurf > curSurf + 0.6 ? MoveKind.JUMP_ASCEND
                            : (toSurf < curSurf - 0.01 ? MoveKind.DESCEND : MoveKind.WALK_OR_STEP));
                    if (enqueueOrHit(new SearchState(new VoxelPos(nx, ny, nz), toSurf, false,
                            cur.breaksUsed, cur.placesUsed, kind, null, cur),
                            start, radius, req, queue, bestCostAtCell, componentList)) {
                        return reached(req, scope, queue.peekLast(), componentList.size(), tracker);
                    }
                    if (outOfRadius(nx, ny, nz, start, radius)) hitRadius = true;
                    break;
                }

                // 1b. Swimming transitions (cardinal + diagonal water cells & vertical swim-up in water!).
                if (prof.allowSwimming()) {
                    for (int dy : new int[]{0, 1, -1}) {
                        int ny = pos.y() + dy;
                        if (!world.canSwimIn(nx, ny, nz)) continue;
                        if (diag && (!world.isHazardFreeSpace(pos.x() + d[0], ny, pos.z())
                                || world.isSolidBlock(pos.x() + d[0], ny, pos.z())
                                || world.isSolidBlock(pos.x(), ny, pos.z() + d[1]))) {
                            continue;
                        }
                        if (enqueueOrHit(new SearchState(new VoxelPos(nx, ny, nz), Double.NaN, true,
                                cur.breaksUsed, cur.placesUsed, MoveKind.SWIM_MOVE, null, cur),
                                start, radius, req, queue, bestCostAtCell, componentList)) {
                            return reached(req, scope, queue.peekLast(), componentList.size(), tracker);
                        }
                        if (outOfRadius(nx, ny, nz, start, radius)) hitRadius = true;
                        steppedIntoCol = true;
                        break;
                    }
                    // Also check deep water-fall landing (> maxFallHeightNoWater, up to radius/16 blocks into water)!
                    // Scan from drop=1 so intermediate solid blocks or lava hazards at drop<=maxDrop stop the fall!
                    if (!steppedIntoCol && !diag && hasClearDropColumn(nx, pos.y(), nz, world, true)) {
                        int maxWaterFallScan = Math.max(maxDrop + 1, Math.min(radius, 16));
                        boolean stoppedInOpenAir = true;
                        for (int drop = 1; drop <= maxWaterFallScan; drop++) {
                            int ny = pos.y() - drop;
                            if (!world.isLoaded(nx, ny, nz)) { hitUnloaded = true; stoppedInOpenAir = false; break; }
                            if (drop > maxDrop && world.isWater(nx, ny, nz) && world.canSwimIn(nx, ny, nz)) {
                                if (enqueueOrHit(new SearchState(new VoxelPos(nx, ny, nz), Double.NaN, true,
                                        cur.breaksUsed, cur.placesUsed, MoveKind.WATER_FALL, null, cur),
                                        start, radius, req, queue, bestCostAtCell, componentList)) {
                                    return reached(req, scope, queue.peekLast(), componentList.size(), tracker);
                                }
                                if (outOfRadius(nx, ny, nz, start, radius)) hitRadius = true;
                                stoppedInOpenAir = false;
                                break;
                            }
                            if (world.isSolidBlock(nx, ny, nz) || !world.isHazardFreeSpace(nx, ny, nz)) {
                                stoppedInOpenAir = false;
                                break;
                            }
                        }
                        if (stoppedInOpenAir) {
                            hitRadius = true; // Deep shaft continues past scan depth -> conservative UNKNOWN!
                        }
                    }
                }

                // 1c. Check MLG water-bucket fall (unmodeled capability when allowWaterBucketFall && hasWaterBucket!).
                if (!steppedIntoCol && !diag && prof.allowWaterBucketFall() && inv.hasWaterBucket()
                        && hasClearDropColumn(nx, pos.y(), nz, world, prof.allowSwimming())) {
                    for (int drop = 1; drop <= prof.maxFallHeightBucket() + 6; drop++) {
                        int ny = pos.y() - drop;
                        if (!world.isLoaded(nx, ny, nz)) { hitUnloaded = true; break; }
                        if (drop > maxDrop && !Double.isNaN(world.standingSurfaceY(nx, ny, nz, prof.allowSwimming()))) {
                            hitUnmodeledSetting = true; // Baritone could MLG-bucket this cliff!
                            break;
                        }
                        if (world.isSolidBlock(nx, ny, nz) || !world.isHazardFreeSpace(nx, ny, nz)) break;
                    }
                }
            }

            // Vertical swim-up in place (when inside water column).
            if (cur.inWater && prof.allowSwimming() && world.canSwimIn(pos.x(), pos.y() + 1, pos.z())) {
                if (enqueueOrHit(new SearchState(new VoxelPos(pos.x(), pos.y() + 1, pos.z()), Double.NaN, true,
                        cur.breaksUsed, cur.placesUsed, MoveKind.SWIM_MOVE, null, cur),
                        start, radius, req, queue, bestCostAtCell, componentList)) {
                    return reached(req, scope, queue.peekLast(), componentList.size(), tracker);
                }
                if (outOfRadius(pos.x(), pos.y() + 1, pos.z(), start, radius)) hitRadius = true;
            }

            // 2. Baritone MovementParkour (cardinal horizontal leaps 2..maxParkourDist + optional +1 ascend!).
            if (!cur.inWater && prof.allowParkour() && maxParkourDist >= 2) {
                for (int[] d : CARDINAL_4) {
                    if (!tracker.consumeOp()) break;
                    // Parkour leap requires clear takeoff headroom above start cell!
                    if (!world.hasHeadroomUpTo(pos.x(), pos.z(), curSurf, curSurf + 2.85, prof.allowSwimming())) continue;
                    // Check if allowParkourPlace is enabled over a gap (unmodeled mid-air block place!).
                    if (prof.allowParkourPlace() && inv.disposableScaffoldBlocks() >= 1
                            && Double.isNaN(world.standingSurfaceY(pos.x() + d[0], pos.y(), pos.z() + d[1], prof.allowSwimming()))) {
                        hitUnmodeledSetting = true;
                    }
                    for (int dist = 2; dist <= maxParkourDist; dist++) {
                        int lx = pos.x() + d[0] * dist, lz = pos.z() + d[1] * dist;
                        if (!world.isLoaded(lx, pos.y(), lz) || !world.isLoaded(lx, pos.y() - 1, lz)) {
                            hitUnloaded = true; break;
                        }
                        // Verify all intermediate gap cells 1..dist-1 have clear loaded jump-arc air!
                        boolean arcClear = true;
                        for (int mid = 1; mid < dist; mid++) {
                            int mx = pos.x() + d[0] * mid, mz = pos.z() + d[1] * mid;
                            if (!world.isLoaded(mx, pos.y(), mz) || !world.isLoaded(mx, pos.y() + 1, mz)
                                    || !world.isLoaded(mx, pos.y() + 2, mz)) {
                                hitUnloaded = true; arcClear = false; break;
                            }
                            if (!world.hasHeadroomUpTo(mx, mz, curSurf, curSurf + 2.85, prof.allowSwimming())) {
                                arcClear = false; break;
                            }
                        }
                        if (!arcClear) break;

                        // Same-level landing (dy=0)
                        double landSame = world.standingSurfaceY(lx, pos.y(), lz, prof.allowSwimming());
                        if (!Double.isNaN(landSame) && landSame <= curSurf + 0.5) {
                            if (enqueueOrHit(new SearchState(new VoxelPos(lx, pos.y(), lz), landSame, false,
                                    cur.breaksUsed, cur.placesUsed, MoveKind.PARKOUR_JUMP, null, cur),
                                    start, radius, req, queue, bestCostAtCell, componentList)) {
                                return reached(req, scope, queue.peekLast(), componentList.size(), tracker);
                            }
                            if (outOfRadius(lx, pos.y(), lz, start, radius)) hitRadius = true;
                        }
                        // Parkour +1 ascend (Baritone allowParkourAscend: valid up to 3b sprint / 2b walk!)
                        if (prof.allowParkourAscend() && dist <= (canSprint ? 3 : 2)) {
                            double landUp = world.standingSurfaceY(lx, pos.y() + 1, lz, prof.allowSwimming());
                            if (!Double.isNaN(landUp) && landUp <= curSurf + 1.05
                                    && world.hasHeadroomUpTo(lx, lz, landUp, landUp + 1.85, prof.allowSwimming())) {
                                if (enqueueOrHit(new SearchState(new VoxelPos(lx, pos.y() + 1, lz), landUp, false,
                                        cur.breaksUsed, cur.placesUsed, MoveKind.PARKOUR_ASCEND, null, cur),
                                        start, radius, req, queue, bestCostAtCell, componentList)) {
                                    return reached(req, scope, queue.peekLast(), componentList.size(), tracker);
                                }
                                if (outOfRadius(lx, pos.y() + 1, lz, start, radius)) hitRadius = true;
                            }
                        }
                    }
                }
            }

            // 3. Bounded Baritone Block Breaking (allowBreak: cardinal horizontal tunnel + optional allowDownward).
            if (!cur.inWater && prof.allowBreak()) {
                for (int[] d : CARDINAL_4) {
                    if (!tracker.consumeOp()) break;
                    int nx = pos.x() + d[0], nz = pos.z() + d[1];
                    if (!world.isLoaded(nx, pos.y(), nz) || !world.isLoaded(nx, pos.y() + 1, nz)) {
                        hitUnloaded = true; continue;
                    }
                    boolean solidF = world.isSolidBlock(nx, pos.y(), nz);
                    boolean solidH = world.isSolidBlock(nx, pos.y() + 1, nz);
                    if (!solidF && !solidH) continue;
                    // Must have solid floor beneath (nx, pos.y()-1, nz) and not be protected/unbreakable!
                    if (Double.isNaN(world.supportTopY(nx, pos.y() - 1, nz))) continue;

                    int neededBreaks = (solidF ? 1 : 0) + (solidH ? 1 : 0);
                    boolean canMineAll = (!solidF || canMineBlock(nx, pos.y(), nz, inv, prof, world))
                            && (!solidH || canMineBlock(nx, pos.y() + 1, nz, inv, prof, world));
                    if (canMineAll) {
                        if (cur.breaksUsed + neededBreaks > maxBreaks) {
                            // CRITICAL SOUNDNESS GATE: Baritone CAN mine deeper than our local cap -> MUST return UNKNOWN!
                            hitMutationCap = true;
                        } else {
                            VoxelPos dug = solidF ? new VoxelPos(nx, pos.y(), nz) : new VoxelPos(nx, pos.y() + 1, nz);
                            if (enqueueOrHit(new SearchState(new VoxelPos(nx, pos.y(), nz), pos.y(), false,
                                    cur.breaksUsed + neededBreaks, cur.placesUsed, MoveKind.BREAK_TRAVERSE, dug, cur),
                                    start, radius, req, queue, bestCostAtCell, componentList)) {
                                return reached(req, scope, queue.peekLast(), componentList.size(), tracker);
                            }
                            if (outOfRadius(nx, pos.y(), nz, start, radius)) hitRadius = true;
                        }
                    }

                    // 3b. Ascending dig (staircase up +1 onto solid block at (nx, pos.y(), nz) by digging y+1/y+2).
                    if (solidF && !Double.isNaN(world.supportTopY(nx, pos.y(), nz))
                            && world.isLoaded(nx, pos.y() + 2, nz)) {
                        boolean s1 = world.isSolidBlock(nx, pos.y() + 1, nz);
                        boolean s2 = world.isSolidBlock(nx, pos.y() + 2, nz);
                        boolean sHeadCur = world.isSolidBlock(pos.x(), pos.y() + 2, pos.z());
                        int ascBreaks = (s1 ? 1 : 0) + (s2 ? 1 : 0) + (sHeadCur ? 1 : 0);
                        if (ascBreaks > 0
                                && (!s1 || canMineBlock(nx, pos.y() + 1, nz, inv, prof, world))
                                && (!s2 || canMineBlock(nx, pos.y() + 2, nz, inv, prof, world))
                                && (!sHeadCur || canMineBlock(pos.x(), pos.y() + 2, pos.z(), inv, prof, world))) {
                            if (cur.breaksUsed + ascBreaks > maxBreaks) {
                                hitMutationCap = true;
                            } else {
                                VoxelPos ascCell = new VoxelPos(nx, pos.y() + 1, nz);
                                if (enqueueOrHit(new SearchState(ascCell, pos.y() + 1, false,
                                        cur.breaksUsed + ascBreaks, cur.placesUsed, MoveKind.BREAK_TRAVERSE,
                                        new VoxelPos(nx, pos.y() + 1, nz), cur),
                                        start, radius, req, queue, bestCostAtCell, componentList)) {
                                    return reached(req, scope, queue.peekLast(), componentList.size(), tracker);
                                }
                                if (outOfRadius(ascCell.x(), ascCell.y(), ascCell.z(), start, radius)) hitRadius = true;
                            }
                        }
                    }
                }
                // Optional MovementDownward (dig block directly underfoot if safe floor at y-2 exists!)
                if (prof.allowDownward() && world.isSolidBlock(pos.x(), pos.y() - 1, pos.z())
                        && !Double.isNaN(world.supportTopY(pos.x(), pos.y() - 2, pos.z()))
                        && canMineBlock(pos.x(), pos.y() - 1, pos.z(), inv, prof, world)) {
                    if (cur.breaksUsed + 1 > maxBreaks) {
                        hitMutationCap = true;
                    } else {
                        VoxelPos below = new VoxelPos(pos.x(), pos.y() - 1, pos.z());
                        if (enqueueOrHit(new SearchState(below, pos.y() - 1, false,
                                cur.breaksUsed + 1, cur.placesUsed, MoveKind.BREAK_DOWNWARD, below, cur),
                                start, radius, req, queue, bestCostAtCell, componentList)) {
                            return reached(req, scope, queue.peekLast(), componentList.size(), tracker);
                        }
                        if (outOfRadius(below.x(), below.y(), below.z(), start, radius)) hitRadius = true;
                    }
                }
            }

            // 4. Bounded Baritone Block Placement (allowPlace: MovementPillar +1 & 1-block bridge across gap!).
            if (!cur.inWater && prof.allowPlace() && inv.disposableScaffoldBlocks() > cur.placesUsed) {
                // 4a. MovementPillar (+1 straight up by placing block at pos.y() if headroom clear, or mineable ceiling!).
                if (!world.isProtected(pos.x(), pos.y(), pos.z())) {
                    boolean clearAbove = world.hasHeadroomUpTo(pos.x(), pos.z(), curSurf + 1.0, curSurf + 2.85, prof.allowSwimming());
                    boolean breakCeiling = !clearAbove && prof.allowBreak()
                            && world.isSolidBlock(pos.x(), pos.y() + 2, pos.z())
                            && canMineBlock(pos.x(), pos.y() + 2, pos.z(), inv, prof, world);
                    if (clearAbove || breakCeiling) {
                        int needBrk = breakCeiling ? 1 : 0;
                        if (cur.placesUsed + 1 > maxPlaces || cur.breaksUsed + needBrk > maxBreaks) {
                            hitMutationCap = true;
                        } else {
                            VoxelPos up = new VoxelPos(pos.x(), pos.y() + 1, pos.z());
                            if (enqueueOrHit(new SearchState(up, pos.y() + 1, false,
                                    cur.breaksUsed + needBrk, cur.placesUsed + 1, MoveKind.PLACE_PILLAR, pos, cur),
                                    start, radius, req, queue, bestCostAtCell, componentList)) {
                                return reached(req, scope, queue.peekLast(), componentList.size(), tracker);
                            }
                            if (outOfRadius(up.x(), up.y(), up.z(), start, radius)) hitRadius = true;
                        }
                    }
                }
                // 4b. 1-block horizontal bridge placing block at (nx, pos.y()-1, nz) over an empty gap.
                for (int[] d : CARDINAL_4) {
                    int nx = pos.x() + d[0], nz = pos.z() + d[1];
                    if (!world.isLoaded(nx, pos.y() - 1, nz)) { hitUnloaded = true; continue; }
                    if (Double.isNaN(world.supportTopY(nx, pos.y() - 1, nz))
                            && !world.isProtected(nx, pos.y() - 1, nz)
                            && world.hasHeadroomUpTo(nx, nz, pos.y(), pos.y() + ReachabilityWorldView.PLAYER_HEIGHT, prof.allowSwimming())) {
                        if (cur.placesUsed + 1 > maxPlaces) {
                            hitMutationCap = true;
                        } else {
                            VoxelPos bridgeDest = new VoxelPos(nx, pos.y(), nz);
                            if (enqueueOrHit(new SearchState(bridgeDest, pos.y(), false,
                                    cur.breaksUsed, cur.placesUsed + 1, MoveKind.PLACE_BRIDGE,
                                    new VoxelPos(nx, pos.y() - 1, nz), cur),
                                    start, radius, req, queue, bestCostAtCell, componentList)) {
                                return reached(req, scope, queue.peekLast(), componentList.size(), tracker);
                            }
                            if (outOfRadius(nx, pos.y(), nz, start, radius)) hitRadius = true;
                        }
                    }
                }
            }

            if (tracker.isExhausted()) break;
        }

        int compSize = componentList.size();

        // Sound Over-Approximation Gate (Theorem M2-P3): ANY incompleteness flag forces UNKNOWN — ZERO false UNREACHABLE!
        if (tracker.isExhausted()) {
            return res(req, scope, ReachabilityVerdict.UNKNOWN, IncompletenessCause.COMPUTE_BUDGET_EXHAUSTED,
                    List.of(), compSize, 0, false, false, tracker, "UNKNOWN_BUDGET_" + tracker.exhaustionReason());
        }
        if (hitUnloaded) {
            return res(req, scope, ReachabilityVerdict.UNKNOWN, IncompletenessCause.UNLOADED_FRONTIER,
                    List.of(), compSize, 0, false, false, tracker, "UNKNOWN_UNLOADED_FRONTIER");
        }
        if (hitUnmodeledInteractive) {
            return res(req, scope, ReachabilityVerdict.UNKNOWN, IncompletenessCause.UNMODELED_INTERACTIVE_BLOCK,
                    List.of(), compSize, 0, false, false, tracker, "UNKNOWN_INTERACTIVE_BLOCK_ON_FRONTIER");
        }
        if (hitUnmodeledSetting) {
            return res(req, scope, ReachabilityVerdict.UNKNOWN, IncompletenessCause.UNMODELED_BARITONE_SETTING,
                    List.of(), compSize, 0, false, false, tracker, "UNKNOWN_UNMODELED_BARITONE_CAPABILITY");
        }
        if (hitMutationCap) {
            return res(req, scope, ReachabilityVerdict.UNKNOWN, IncompletenessCause.MUTATION_BUDGET_CAP,
                    List.of(), compSize, 0, false, false, tracker, "UNKNOWN_MUTATION_BUDGET_CAP");
        }
        if (hitRadius) {
            return res(req, scope, ReachabilityVerdict.UNKNOWN, IncompletenessCause.RADIUS_EXIT,
                    List.of(), compSize, 0, false, false, tracker, "UNKNOWN_RADIUS_EXIT");
        }

        // Phase 2: Component C is PROVEN CLOSED under the full Baritone profile!
        // Lazily assemble structural-induction voxel witness closure W(C) ONLY now!
        int watchSpan = prof.allowSwimming()
                ? Math.max(prof.maxFallHeightNoWater() + 1, Math.min(radius, 16))
                : Math.max(prof.maxFallHeightNoWater(), 1) + 1;
        List<VoxelWitness> witnesses = buildLazyWitnesses(componentList, bestCostAtCell.keySet(),
                watchSpan, maxParkourDist, world);

        ClosedCert cert = new ClosedCert(prof, inv, req.header().controlEpoch(),
                Set.copyOf(bestCostAtCell.keySet()), witnesses);
        if (certificates.size() >= MAX_CERTIFICATES) certificates.removeFirst();
        certificates.addLast(cert);

        return res(req, scope, ReachabilityVerdict.UNREACHABLE, IncompletenessCause.NONE,
                List.of(), compSize, witnesses.size(), false, false, tracker, "BARITONE_CERTIFIED_UNREACHABLE");
    }

    // ------------------------------------------------------------------ Helpers

    private static boolean canMineBlock(int x, int y, int z, PlayerInventoryState inv,
                                        BaritoneProfile prof, BaritoneWorldView world) {
        if (world.isProtected(x, y, z)) return false;
        ToolTier reqTier = world.requiredToolTierToMine(x, y, z);
        if (!inv.bestToolTier().canMine(reqTier)) return false;
        return !world.hasAdjacentDangerousFluid(x, y, z, prof.strictLiquidCheck());
    }

    private static double tryBaritoneGroundStep(VoxelPos from, double fromSurf, boolean fromWater,
                                                int nx, int ny, int nz,
                                                BaritoneProfile prof, BaritoneWorldView world) {
        double toSurf = world.standingSurfaceY(nx, ny, nz, prof.allowSwimming());
        if (Double.isNaN(toSurf)) return Double.NaN;
        double dh = toSurf - fromSurf;
        if (dh > 1.25 + 1e-6) return Double.NaN;
        if (dh < -(prof.maxFallHeightNoWater() + 0.05)) return Double.NaN;
        int dx = nx - from.x(), dz = nz - from.z();
        if (dx != 0 && dz != 0) {
            double maxFloor = Math.max(fromSurf, toSurf);
            if (!world.hasHeadroomUpTo(from.x() + dx, from.z(), maxFloor, maxFloor + ReachabilityWorldView.PLAYER_HEIGHT, prof.allowSwimming())
                    || !world.hasHeadroomUpTo(from.x(), from.z() + dz, maxFloor, maxFloor + ReachabilityWorldView.PLAYER_HEIGHT, prof.allowSwimming())) {
                return Double.NaN;
            }
        }
        if (dh > 0.6 + 1e-6) {
            if (!world.hasHeadroomUpTo(from.x(), from.z(), fromSurf, toSurf + ReachabilityWorldView.PLAYER_HEIGHT + 0.05, prof.allowSwimming())) {
                return Double.NaN;
            }
        } else if (dh < -0.01 && !fromWater) {
            if (!world.hasHeadroomUpTo(nx, nz, toSurf, fromSurf + ReachabilityWorldView.PLAYER_HEIGHT, prof.allowSwimming())) {
                return Double.NaN;
            }
        }
        return toSurf;
    }

    private static boolean hasClearDropColumn(int x, int fromY, int z, BaritoneWorldView world, boolean allowSwim) {
        return world.isHazardFreeSpace(x, fromY, z) && !world.isSolidBlock(x, fromY, z)
                && world.isHazardFreeSpace(x, fromY + 1, z) && !world.isSolidBlock(x, fromY + 1, z);
    }

    private static boolean touchesUnmodeledBlock(VoxelPos p, BaritoneWorldView world) {
        return world.isUnmodeledInteractiveBlock(p.x(), p.y(), p.z())
                || world.isUnmodeledInteractiveBlock(p.x(), p.y() + 1, p.z());
    }

    private static boolean hasInteractiveAtColumn(int x, int y, int z, BaritoneWorldView world) {
        for (int dy = -1; dy <= 2; dy++) {
            if (world.isUnmodeledInteractiveBlock(x, y + dy, z)) return true;
        }
        return false;
    }

    private static boolean outOfRadius(int x, int y, int z, VoxelPos start, int radius) {
        return Math.abs(x - start.x()) > radius || Math.abs(z - start.z()) > radius || Math.abs(y - start.y()) > radius;
    }

    private static boolean enqueueOrHit(
            SearchState next, VoxelPos start, int radius, BaritoneReachabilityRequest req,
            ArrayDeque<SearchState> queue, Map<Long, Integer> bestCost, List<VoxelPos> componentList) {
        VoxelPos p = next.cell;
        if (outOfRadius(p.x(), p.y(), p.z(), start, radius)) return false;
        long pack = p.pack();
        int cost = next.breaksUsed + next.placesUsed;
        Integer prev = bestCost.get(pack);
        if (prev != null && prev <= cost) return false;
        if (prev == null) componentList.add(p);
        bestCost.put(pack, cost);
        queue.addLast(next);
        return req.target().isSatisfiedBy(p);
    }

    private static List<VoxelWitness> buildLazyWitnesses(
            List<VoxelPos> component, Set<Long> compSet, int dropWatch, int parkourDist, BaritoneWorldView world) {
        Map<Long, VoxelWitness> map = new LinkedHashMap<>(component.size() * 8);
        for (VoxelPos u : component) {
            for (int wy = u.y() - 1; wy <= u.y() + 3; wy++) {
                addW(u.x(), wy, u.z(), world, map);
            }
            for (int[] d : DIRS_8) {
                int nx = u.x() + d[0], nz = u.z() + d[1];
                if (!compSet.contains(VoxelPos.pack(nx, u.y(), nz))) {
                    for (int wy = u.y() - dropWatch; wy <= u.y() + 3; wy++) {
                        addW(nx, wy, nz, world, map);
                    }
                }
            }
            if (parkourDist >= 2) {
                for (int[] d : CARDINAL_4) {
                    for (int dist = 2; dist <= parkourDist; dist++) {
                        int lx = u.x() + d[0] * dist, lz = u.z() + d[1] * dist;
                        for (int wy = u.y() - 1; wy <= u.y() + 3; wy++) {
                            addW(lx, wy, lz, world, map);
                        }
                    }
                }
            }
        }
        return List.copyOf(map.values());
    }

    private static void addW(int x, int y, int z, BaritoneWorldView world, Map<Long, VoxelWitness> map) {
        long pack = VoxelPos.pack(x, y, z);
        if (!map.containsKey(pack)) {
            map.put(pack, new VoxelWitness(x, y, z, world.voxelStateCode(x, y, z)));
        }
    }

    private static boolean targetInsideComponent(dev.mcaicore.research.reachability.ReachabilityContracts.TargetSpec tgt,
                                                 Set<Long> comp) {
        VoxelPos tc = tgt.targetCell();
        if (tgt.horizontalToleranceBlocks() == 0 && tgt.verticalToleranceBlocks() == 0) {
            return comp.contains(tc.pack());
        }
        for (int dx = -tgt.horizontalToleranceBlocks(); dx <= tgt.horizontalToleranceBlocks(); dx++)
            for (int dz = -tgt.horizontalToleranceBlocks(); dz <= tgt.horizontalToleranceBlocks(); dz++)
                for (int dy = -tgt.verticalToleranceBlocks(); dy <= tgt.verticalToleranceBlocks(); dy++)
                    if (comp.contains(VoxelPos.pack(tc.x() + dx, tc.y() + dy, tc.z() + dz))) return true;
        return false;
    }

    private BaritoneReachabilityResult reached(BaritoneReachabilityRequest req, BaritoneProofScope scope,
                                               SearchState end, int compSize, ComputeBudget.Tracker tracker) {
        LinkedList<BaritoneStep> path = new LinkedList<>();
        SearchState cur = end;
        while (cur != null) {
            path.addFirst(new BaritoneStep(cur.cell, cur.moveKind, cur.editedBlock));
            cur = cur.parent;
        }
        return res(req, scope, ReachabilityVerdict.REACHABLE, IncompletenessCause.NONE,
                path, compSize, 0, false, false, tracker, "BARITONE_LOCAL_PATH_FOUND");
    }

    private BaritoneReachabilityResult res(
            BaritoneReachabilityRequest req, BaritoneProofScope scope, ReachabilityVerdict verdict,
            IncompletenessCause inc, List<BaritoneStep> path, int compSize, int witnesses,
            boolean cacheHit, boolean stale, ComputeBudget.Tracker tracker, String reason) {
        return new BaritoneReachabilityResult(name(), req.header(), scope, verdict, inc, path,
                compSize, witnesses, cacheHit, stale, tracker.isExhausted(),
                tracker.nodes(), tracker.ops(), tracker.elapsedNanos(), reason);
    }
}
