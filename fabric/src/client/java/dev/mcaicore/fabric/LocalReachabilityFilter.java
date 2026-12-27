package dev.mcaicore.fabric;

import dev.mcaicore.C4SegmentedRoute.Point;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Bounded, loaded-chunk-only 3D local reachability filter on the client thread.
 *
 * <p>Uses a bidirectional finite-basin enclosure certificate inspired by Phase 2 M2
 * {@code BaritoneCompatibleReachabilityCertifier}:
 * <ul>
 *   <li><b>Forward local ball</b> ({@code <= 160} states from player): certifies immediate local
 *       reachability and detects when the player is inside a small closed pocket/shaft.</li>
 *   <li><b>Reverse local basin</b> ({@code <= 96} states backward from candidate stances): if the
 *       entire backward-reachable basin under non-breaking Baritone moves (cardinal + collision-free
 *       diagonal walk, 1-block step-up, 1–3 block safe drop, optional shallow water) exhausts
 *       without touching unloaded chunks and without intersecting the player's forward ball,
 *       the candidate is closed in the modeled graph. Unsupported movement edges require delegation.</li>
 *   <li>When both forward and reverse searches remain open past their bounded node caps, returns
 *       {@link Verdict#OPEN_DELEGATE_BARITONE} (zero false rejections on long winding paths).</li>
 * </ul>
 */
final class LocalReachabilityFilter {

    enum Verdict {
        CERTIFIED_LOCAL_REACHABLE,
        OPEN_DELEGATE_BARITONE,
        PROVEN_SEALED_TARGET_POCKET,
        PROVEN_TRAPPED_PLAYER_POCKET
    }

    private static final int FORWARD_MAX_NODES = 160;
    private static final int REVERSE_MAX_NODES = 96;
    private static final int MAX_SAFE_DROP = BaritoneSettingsScope.MAX_FALL_HEIGHT_NO_WATER_LIMIT;
    static final long DEFAULT_TIME_BUDGET_NS = 400_000L;

    // All consumers run on the client thread, including nested replans.
    static final TickBudget budget = new TickBudget();

    static final class TickBudget {
        long nanos;
        int calls, exhausted;
        void reset() { nanos = calls = exhausted = 0; }
        long remaining() { return Math.max(0, DEFAULT_TIME_BUDGET_NS - nanos); }
        void charge(long elapsed) {
            nanos += elapsed;
            calls++;
            if (remaining() == 0) exhausted++;
        }
    }

    private LocalReachabilityFilter() {}

    static Verdict classify(
            Minecraft client,
            BlockPos playerPos,
            List<Point> candidateGoals,
            boolean allowWaterTravel,
            Predicate<BlockPos> withinBounds,
            Predicate<BlockPos> isProtected) {
        long start = System.nanoTime();
        try {
            long left = budget.remaining();
            if (left == 0) return Verdict.OPEN_DELEGATE_BARITONE;
            return search(client, playerPos, candidateGoals, allowWaterTravel,
                    withinBounds, isProtected, start + left);
        } finally {
            budget.charge(System.nanoTime() - start);
        }
    }

    private static Verdict search(
            Minecraft client,
            BlockPos playerPos,
            List<Point> candidateGoals,
            boolean allowWaterTravel,
            Predicate<BlockPos> withinBounds,
            Predicate<BlockPos> isProtected,
            long deadlineNs) {
        if (client.level == null || playerPos == null || candidateGoals == null || candidateGoals.isEmpty()) {
            return Verdict.PROVEN_SEALED_TARGET_POCKET;
        }
        LongOpenHashSet goalSet = new LongOpenHashSet(candidateGoals.size() * 2);
        List<BlockPos> validGoals = new java.util.ArrayList<>(candidateGoals.size());
        for (Point g : candidateGoals) {
            if (System.nanoTime() - deadlineNs >= 0) return Verdict.OPEN_DELEGATE_BARITONE;
            BlockPos bp = new BlockPos(g.x(), g.y(), g.z());
            if (!client.level.hasChunkAt(bp)) return Verdict.OPEN_DELEGATE_BARITONE;
            if (!withinBounds.test(bp) || isProtected.test(bp)) continue;
            if (!isTraversableStance(client, bp, allowWaterTravel)) continue;
            long key = bp.asLong();
            if (goalSet.add(key)) {
                if (bp.equals(playerPos)) return Verdict.CERTIFIED_LOCAL_REACHABLE;
                validGoals.add(bp);
            }
        }
        if (validGoals.isEmpty()) {
            return Verdict.PROVEN_SEALED_TARGET_POCKET;
        }

        // 1. Forward BFS from playerPos (up to FORWARD_MAX_NODES)
        LongOpenHashSet forwardVisited = new LongOpenHashSet(FORWARD_MAX_NODES * 2);
        ArrayDeque<BlockPos> queue = new ArrayDeque<>(64);
        forwardVisited.add(playerPos.asLong());
        queue.add(playerPos);
        boolean forwardTouchedUnloaded = false;

        while (!queue.isEmpty() && forwardVisited.size() < FORWARD_MAX_NODES) {
            if (System.nanoTime() - deadlineNs >= 0) {
                return Verdict.OPEN_DELEGATE_BARITONE;
            }
            BlockPos cur = queue.poll();
            // Cardinal moves, step-ups, and 1..3 safe drops
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos adj = cur.relative(dir);
                if (!client.level.hasChunkAt(adj)) {
                    forwardTouchedUnloaded = true;
                    continue;
                }
                // Same-level walk
                if (canEnter(client, adj, allowWaterTravel, withinBounds, isProtected)) {
                    if (enqueueAndCheckGoal(adj, forwardVisited, queue, goalSet)) {
                        return Verdict.CERTIFIED_LOCAL_REACHABLE;
                    }
                }
                // 1-block step-up (requires 2-high headroom above cur: cur.above(2) clear)
                BlockPos up = adj.above();
                if (isPassableSpace(client, cur.above(2), allowWaterTravel)
                        && canEnter(client, up, allowWaterTravel, withinBounds, isProtected)) {
                    if (enqueueAndCheckGoal(up, forwardVisited, queue, goalSet)) {
                        return Verdict.CERTIFIED_LOCAL_REACHABLE;
                    }
                }
                // 1..3 block drop (requires clear head at adj.above() and clear shaft down)
                if (isPassableSpace(client, adj.above(), allowWaterTravel)) {
                    BlockPos shaft = adj;
                    for (int drop = 1; drop <= MAX_SAFE_DROP; drop++) {
                        if (!isPassableSpace(client, shaft, allowWaterTravel)
                                || !withinBounds.test(shaft) || isProtected.test(shaft)) {
                            break;
                        }
                        BlockPos below = shaft.below();
                        if (!client.level.hasChunkAt(below)) {
                            forwardTouchedUnloaded = true;
                            break;
                        }
                        if (canEnter(client, below, allowWaterTravel, withinBounds, isProtected)) {
                            if (enqueueAndCheckGoal(below, forwardVisited, queue, goalSet)) {
                                return Verdict.CERTIFIED_LOCAL_REACHABLE;
                            }
                            break;
                        }
                        shaft = below;
                    }
                }
            }
            // Diagonal flat walk (prevents false pocket classification across diagonal stone gaps)
            for (int dx : new int[]{-1, 1}) {
                for (int dz : new int[]{-1, 1}) {
                    BlockPos diag = cur.offset(dx, 0, dz);
                    if (!client.level.hasChunkAt(diag)) {
                        forwardTouchedUnloaded = true;
                        continue;
                    }
                    BlockPos sideA = cur.offset(dx, 0, 0);
                    BlockPos sideB = cur.offset(0, 0, dz);
                    if (isPassableSpace(client, sideA, allowWaterTravel)
                            && isPassableSpace(client, sideA.above(), allowWaterTravel)
                            && isPassableSpace(client, sideB, allowWaterTravel)
                            && isPassableSpace(client, sideB.above(), allowWaterTravel)
                            && canEnter(client, diag, allowWaterTravel, withinBounds, isProtected)) {
                        if (enqueueAndCheckGoal(diag, forwardVisited, queue, goalSet)) {
                            return Verdict.CERTIFIED_LOCAL_REACHABLE;
                        }
                    }
                }
            }
        }

        if (queue.isEmpty() && !forwardTouchedUnloaded) {
            return Verdict.PROVEN_TRAPPED_PLAYER_POCKET;
        }

        // 2. Reverse non-breaking basin check from validGoals (up to REVERSE_MAX_NODES)
        LongOpenHashSet reverseVisited = new LongOpenHashSet(REVERSE_MAX_NODES * 2);
        queue.clear();
        for (BlockPos g : validGoals) {
            if (System.nanoTime() - deadlineNs >= 0) return Verdict.OPEN_DELEGATE_BARITONE;
            if (forwardVisited.contains(g.asLong())) {
                return Verdict.CERTIFIED_LOCAL_REACHABLE;
            }
            if (reverseVisited.add(g.asLong())) {
                queue.add(g);
            }
        }
        boolean reverseTouchedUnloaded = false;
        while (!queue.isEmpty() && reverseVisited.size() < REVERSE_MAX_NODES) {
            if (System.nanoTime() - deadlineNs >= 0) {
                return Verdict.OPEN_DELEGATE_BARITONE;
            }
            BlockPos v = queue.poll();
            // Any predecessor u from which a single forward move u -> v is valid:
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos horiz = v.relative(dir);
                if (!client.level.hasChunkAt(horiz)) {
                    reverseTouchedUnloaded = true;
                    continue;
                }
                if (isPassableSpace(client, horiz, allowWaterTravel)
                        && isPassableSpace(client, horiz.above(), allowWaterTravel)
                        && isPassableSpace(client, horiz.below(), allowWaterTravel))
                    return Verdict.OPEN_DELEGATE_BARITONE;
                // Predecessor 1: flat walk horiz -> v
                if (canEnter(client, horiz, allowWaterTravel, withinBounds, isProtected)) {
                    if (forwardVisited.contains(horiz.asLong())) return Verdict.CERTIFIED_LOCAL_REACHABLE;
                    if (reverseVisited.add(horiz.asLong())) queue.add(horiz);
                }
                // Predecessor 2: step-up from horiz.below() -> v (requires clear(horiz.above()))
                BlockPos down = horiz.below();
                if (isPassableSpace(client, horiz.above(), allowWaterTravel)
                        && canEnter(client, down, allowWaterTravel, withinBounds, isProtected)) {
                    if (forwardVisited.contains(down.asLong())) return Verdict.CERTIFIED_LOCAL_REACHABLE;
                    if (reverseVisited.add(down.asLong())) queue.add(down);
                }
                // Predecessor 3: drop from u = horiz.above(drop) -> v (for drop = 1..MAX_SAFE_DROP)
                boolean shaftClear = isPassableSpace(client, v.above(), allowWaterTravel);
                for (int drop = 1; shaftClear && drop <= MAX_SAFE_DROP; drop++) {
                    BlockPos shaftCell = v.above(drop);
                    if (!isPassableSpace(client, shaftCell, allowWaterTravel)
                            || !isPassableSpace(client, shaftCell.above(), allowWaterTravel)) {
                        break;
                    }
                    BlockPos launch = horiz.above(drop);
                    if (canEnter(client, launch, allowWaterTravel, withinBounds, isProtected)) {
                        if (forwardVisited.contains(launch.asLong())) return Verdict.CERTIFIED_LOCAL_REACHABLE;
                        if (reverseVisited.add(launch.asLong())) queue.add(launch);
                    }
                }
            }
            // Predecessor 4: diagonal flat walk diag -> v
            for (int dx : new int[]{-1, 1}) {
                for (int dz : new int[]{-1, 1}) {
                    BlockPos diag = v.offset(dx, 0, dz);
                    if (!client.level.hasChunkAt(diag)) {
                        reverseTouchedUnloaded = true;
                        continue;
                    }
                    BlockPos sideA = v.offset(dx, 0, 0);
                    BlockPos sideB = v.offset(0, 0, dz);
                    if (isPassableSpace(client, sideA, allowWaterTravel)
                            && isPassableSpace(client, sideA.above(), allowWaterTravel)
                            && isPassableSpace(client, sideB, allowWaterTravel)
                            && isPassableSpace(client, sideB.above(), allowWaterTravel)
                            && canEnter(client, diag, allowWaterTravel, withinBounds, isProtected)) {
                        if (forwardVisited.contains(diag.asLong())) return Verdict.CERTIFIED_LOCAL_REACHABLE;
                        if (reverseVisited.add(diag.asLong())) queue.add(diag);
                    }
                }
            }
        }

        if (queue.isEmpty() && !reverseTouchedUnloaded) {
            return Verdict.PROVEN_SEALED_TARGET_POCKET;
        }
        return Verdict.OPEN_DELEGATE_BARITONE;
    }

    private static boolean enqueueAndCheckGoal(
            BlockPos next,
            LongOpenHashSet visited,
            ArrayDeque<BlockPos> queue,
            LongOpenHashSet goals) {
        long key = next.asLong();
        if (goals.contains(key)) return true;
        if (visited.add(key)) queue.add(next);
        return false;
    }

    private static boolean canEnter(
            Minecraft client,
            BlockPos pos,
            boolean allowWater,
            Predicate<BlockPos> withinBounds,
            Predicate<BlockPos> isProtected) {
        return client.level.hasChunkAt(pos)
                && withinBounds.test(pos)
                && !isProtected.test(pos)
                && isTraversableStance(client, pos, allowWater);
    }

    private static boolean isTraversableStance(Minecraft client, BlockPos feet, boolean allowWater) {
        BlockState feetState = client.level.getBlockState(feet);
        boolean shallowWater = allowWater && feetState.getFluidState().is(FluidTags.WATER);
        // Never allow submerged/deep-water stances (> 1 block deep) for normal approaches:
        // head cell must be dry and floor must be solid non-hazardous ground.
        if (!isPassableSpace(client, feet, allowWater) || !isPassableSpace(client, feet.above(), false)) {
            return false;
        }
        BlockPos floor = feet.below();
        if (!client.level.hasChunkAt(floor)) return false;
        BlockState base = client.level.getBlockState(floor);
        if (PickupTerrain.hazard(base) || base.getFluidState().is(FluidTags.LAVA)) return false;
        if (shallowWater && !base.getFluidState().isEmpty()) return false;
        return !base.getCollisionShape(client.level, floor).isEmpty();
    }

    private static boolean isPassableSpace(Minecraft client, BlockPos cell, boolean allowWater) {
        if (client.level == null || !client.level.hasChunkAt(cell)) return false;
        BlockState s = client.level.getBlockState(cell);
        if (PickupTerrain.hazard(s) || ClientWorldProtection.isPortalBlock(s)) return false;
        if (!s.getFluidState().isEmpty()) {
            return allowWater && s.getFluidState().is(FluidTags.WATER);
        }
        var shape = s.getCollisionShape(client.level, cell);
        if (shape.isEmpty()) return true;
        // Vanilla thin snow layers (<= 2 layers, height <= 0.25) are freely traversable without jumping.
        return s.is(Blocks.SNOW) && shape.max(Direction.Axis.Y) <= 0.25;
    }
}
