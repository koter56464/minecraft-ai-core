package dev.mcaicore.fabric;

import dev.mcaicore.C4SegmentedRoute.Point;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** Client-side candidate geometry only. Baritone plans and executes the actual path. */
final class PickupTerrain {
    /** Monotonic single-block recess excavations toward a drop within 4 blocks (strictly decreasing digDistance). */
    static final int MAX_RECESS_EXCAVATIONS = 4;
    /** Safe free-fall limit kept strictly at 3 blocks (no fall damage). */
    static final int MAX_SAFE_FREE_FALL = 3;

    private PickupTerrain() {}

    /**
     * Scans {@code origin} and its 4 horizontal neighbors downward up to {@code maxScan} blocks
     * to determine the maximum drop depth an item popping out of {@code origin} can fall.
     */
    static int maxAdjacentDropDepth(BlockPos origin, Predicate<BlockPos> isOpen, int maxScan) {
        if (origin == null || isOpen == null || maxScan <= 0) return 0;
        int maxDepth = 0;
        BlockPos[] columns = {
                origin, origin.north(), origin.south(), origin.east(), origin.west()
        };
        for (BlockPos col : columns) {
            if (!col.equals(origin) && !isOpen.test(col)) continue;
            int depth = 0;
            for (int dy = 1; dy <= maxScan; dy++) {
                if (!isOpen.test(col.below(dy))) break;
                depth = dy;
            }
            if (depth > maxDepth) maxDepth = depth;
        }
        return maxDepth;
    }

    /**
     * True when breaking a block adjacent to a drop deeper than {@link #MAX_SAFE_FREE_FALL}
     * without a verified multi-step exit requires stepping flush-adjacent first rather than breaking from afar.
     */
    static boolean requiresFlushStanceOrVerifiedExit(int dropDepth, long horizontalDistSq, boolean hasMultiStepExit) {
        if (dropDepth <= MAX_SAFE_FREE_FALL) return false;
        if (hasMultiStepExit) return false;
        return horizontalDistSq > 1L;
    }

    /**
     * Returns true when a same-level drop under a solid ceiling cannot be approached via Baritone
     * because either no standing cell exists ({@code goals.isEmpty()}) or the only candidate is the
     * player's current cell ({@code GoalBlock(playerCell)} is a guaranteed Baritone no-op when the
     * player stopped on the cell edge without yet touching the drop).
     */
    static boolean shouldOpenRecessContact(
            List<Point> goals,
            Point playerCell,
            boolean touching,
            boolean sameLevel,
            boolean dropCeilingSolid,
            int excavations) {
        if (touching || !sameLevel || !dropCeilingSolid || excavations >= MAX_RECESS_EXCAVATIONS) {
            return false;
        }
        if (goals == null || goals.isEmpty()) {
            return true;
        }
        return goals.size() == 1 && playerCell != null && goals.getFirst().equals(playerCell);
    }

    static boolean dryClear(Minecraft client, Point p) {
        BlockPos bp = blockPos(p);
        if (client.level == null || !client.level.hasChunkAt(bp)) return false;
        BlockState state = client.level.getBlockState(bp);
        return state.getFluidState().isEmpty() && state.getCollisionShape(client.level, bp).isEmpty()
                && !state.is(Blocks.FIRE) && !state.is(Blocks.SOUL_FIRE) && !state.is(Blocks.POWDER_SNOW)
                && !state.is(Blocks.SWEET_BERRY_BUSH) && !state.is(Blocks.WITHER_ROSE);
    }

    /** The bench itself still occupies the drop column during preflight. */
    static boolean benchLanding(Minecraft client, BlockPos feet, BlockPos bench) {
        if (client.level == null || !client.level.hasChunkAt(feet)
                || !dryClear(client, toPoint(feet.above()))) return false;
        var level = client.level;
        var state = level.getBlockState(feet);
        if (feet.equals(bench)) {
            if (!state.is(Blocks.CRAFTING_TABLE)) return false;
        } else if (!dryClear(client, toPoint(feet))) {
            if (!state.is(Blocks.SNOW) || !state.getFluidState().isEmpty()
                    || state.getCollisionShape(level, feet).max(Direction.Axis.Y) > .5
                    || !dryClear(client, toPoint(feet.above(2)))) return false;
        }
        var floor = feet.below();
        var support = level.getBlockState(floor);
        return support.isFaceSturdy(level, floor, Direction.UP)
                && support.getFluidState().isEmpty() && !support.is(Blocks.MAGMA_BLOCK)
                && !support.is(Blocks.POWDER_SNOW) && !support.is(Blocks.CAMPFIRE)
                && !support.is(Blocks.SOUL_CAMPFIRE);
    }

    static boolean dryStandable(Minecraft client, Point p) {
        if (!dryClear(client, p) || !dryClear(client, p.offset(0, 1, 0))) return false;
        BlockPos floor = new BlockPos(p.x(), p.y() - 1, p.z());
        BlockState state = client.level.getBlockState(floor);
        return state.isFaceSturdy(client.level, floor, Direction.UP)
                && state.getFluidState().isEmpty() && !state.is(Blocks.MAGMA_BLOCK);
    }

    static long horizontalDistanceSq(BlockPos first, BlockPos second) {
        long dx = (long) first.getX() - second.getX();
        long dz = (long) first.getZ() - second.getZ();
        return dx * dx + dz * dz;
    }

    static Point toPoint(BlockPos p) {
        return new Point(p.getX(), p.getY(), p.getZ());
    }

    static BlockPos blockPos(Point p) {
        return new BlockPos(p.x(), p.y(), p.z());
    }

    static boolean touching(Minecraft client, ItemEntity item) {
        return C4FabricExecution.canTouch(client.player.getBoundingBox(), item.getBoundingBox());
    }

    static List<Point> goals(Minecraft client, ItemEntity item) {
        var result = new ArrayList<Point>();
        var drop = item.getBoundingBox();
        var center = item.blockPosition();
        for (BlockPos cell : BlockPos.betweenClosed(center.offset(-1, -2, -1), center.offset(1, 2, 1))) {
            AABB body = standingBox(client, cell);
            if (body != null && C4FabricExecution.canTouch(body, drop)) {
                result.add(new Point(cell.getX(), cell.getY(), cell.getZ()));
            }
        }
        result.sort(Comparator.comparingDouble(p -> item.distanceToSqr(p.x() + .5, p.y(), p.z() + .5)));
        return result;
    }

    /**
     * Cheap filter for bulk stone before spending a tool use. The expected resting spot must
     * have support at the cut or one cell down, and room to stand there after removal or
     * to touch the item from an existing stance. Actual drops still need live route and exit checks.
     */
    static boolean hasSupportedContact(Minecraft client, BlockPos cut, Predicate<BlockPos> permitted) {
        var level = client.level;
        if (level == null || !level.hasChunkAt(cut)) return false;
        BlockPos landing = cut;
        if (level.getBlockState(cut.below()).isAir()) landing = cut.below();
        BlockPos floor = landing.below();
        var support = level.getBlockState(floor);
        if (!support.isFaceSturdy(level, floor, Direction.UP)
                || hazard(support) || !support.getFluidState().isEmpty()) return false;
        BlockPos head = landing.above();
        var above = level.getBlockState(head);
        if (permitted.test(landing) && (head.equals(cut)
                || (!hazard(above) && above.getFluidState().isEmpty()
                    && above.getCollisionShape(level, head).isEmpty()))) return true;

        var item = new AABB(landing.getX() + .375, landing.getY(), landing.getZ() + .375,
                landing.getX() + .625, landing.getY() + .25, landing.getZ() + .625);
        for (BlockPos cell : BlockPos.betweenClosed(landing.offset(-1, -2, -1), landing.offset(1, 0, 1))) {
            if (cell.getX() == cut.getX() && cell.getZ() == cut.getZ()) continue;
            if (!level.hasChunkAt(cell) || !permitted.test(cell)) continue;
            var body = standingBox(client, cell);
            if (body != null && C4FabricExecution.canTouch(body, item)) return true;
        }
        return false;
    }

    // A single walking input from rest followed by ordinary ground friction.
    // Require contact within the short glide and room to coast inside the same cell.
    static boolean shortContact(AABB body, AABB drop, BlockPos feet, float yaw) {
        double dx = -Math.sin(Math.toRadians(yaw)), dz = Math.cos(Math.toRadians(yaw));
        var end = body.move(.34 * dx, 0, .34 * dz);
        return end.minX >= feet.getX() && end.maxX <= feet.getX() + 1
                && end.minZ >= feet.getZ() && end.maxZ <= feet.getZ() + 1
                && !C4FabricExecution.canTouch(body, drop)
                && C4FabricExecution.canTouch(body.move(.19 * dx, 0, .19 * dz), drop);
    }

    // A log resting on a shelf can be in pickup range only at the far edge
    // of the lower cell. Keep a small margin before the supporting wall.
    record Shelf(Point feet, Direction towardWall) {
        boolean reachable(AABB centered, AABB drop) {
            int dx = towardWall.getStepX(), dz = towardWall.getStepZ();
            // Prove contact across the whole supported lateral range, including
            // when the item landed over the neighbouring block.
            var edge = centered.move(.18 * dx, 0, .18 * dz);
            // An existing centre goal can also miss by a few pixels when
            // the executor stops short. Only correct toward the wall when
            // the back edge of the supported stance would miss the drop.
            return !C4FabricExecution.canTouch(centered.move(-.2 * dx, 0, -.2 * dz), drop)
                    && C4FabricExecution.canTouch(edge.move(.2 * dz, 0, .2 * dx), drop)
                    && C4FabricExecution.canTouch(edge.move(-.2 * dz, 0, -.2 * dx), drop);
        }

        boolean valid(Minecraft client, ItemEntity item) {
            var cell = blockPos(feet);
            var wall = cell.relative(towardWall);
            var level = client.level;
            if (!item.isAlive() || !item.onGround() || item.isInWater()
                    || item.getY() != cell.getY() + 1 || !level.hasChunkAt(cell) || !level.hasChunkAt(wall)
                    || !dryStandable(client, feet)) return false;
            var base = level.getBlockState(cell.below());
            var face = level.getBlockState(wall);
            var roof = level.getBlockState(wall.above(2));
            if (hazard(base) || hazard(face) || hazard(roof) || !face.getFluidState().isEmpty()
                    || !base.isCollisionShapeFullBlock(level, cell.below()) || base.getBlock().getFriction() > .65f
                    || !face.isCollisionShapeFullBlock(level, wall)
                    || !roof.isCollisionShapeFullBlock(level, wall.above(2))) return false;
            var body = standingBox(client, cell);
            return body != null && reachable(body, item.getBoundingBox());
        }
    }

    static Shelf shelfContact(Minecraft client, ItemEntity item, BlockPos from, List<Point> goals,
                              Predicate<BlockPos> allowed) {
        if (item.getY() != from.getY() + 1 || !item.onGround() || item.isInWater()) return null;
        for (var dir : Direction.Plane.HORIZONTAL) {
            var base = BlockPos.containing(item.getX() - .5 * dir.getStepX(), from.getY(),
                    item.getZ() - .5 * dir.getStepZ());
            for (var wall : List.of(base, base.relative(dir.getClockWise()), base.relative(dir.getCounterClockWise()))) {
                var cell = wall.relative(dir.getOpposite());
                if (cell.equals(from) || cell.distSqr(from) > 64
                        || !allowed.test(cell) || !allowed.test(wall)) continue;
                var shelf = new Shelf(toPoint(cell), dir);
                if (goals.size() == 1 && goals.contains(shelf.feet())) {
                    if (shelf.valid(client, item)) return shelf;
                } else if (cell.distSqr(from) < wall.distSqr(from) && shelf.valid(client, item)
                        && !C4FabricExecution.canTouch(standingBox(client, cell), item.getBoundingBox())) {
                    return shelf;
                }
            }
        }
        return null;
    }

    /** Contact even on entering the goal cell, before reaching its centre. */
    static boolean touchesThroughoutCell(Minecraft client, Point cell, ItemEntity item) {
        AABB body = standingBox(client, new BlockPos(cell.x(), cell.y(), cell.z()));
        if (body == null) return false;
        var drop = item.getBoundingBox();
        // Axis-aligned boxes: checking both extremes covers the full X/Z interval.
        return C4FabricExecution.canTouch(body.move(-.5, 0, -.5), drop)
                && C4FabricExecution.canTouch(body.move(.5, 0, .5), drop);
    }

    record SharedClusterPlan(List<Point> goals, Set<UUID> coveredIds) {
        static final SharedClusterPlan EMPTY = new SharedClusterPlan(List.of(), Set.of());
    }

    /**
     * Selects the best first drop index from a small local cluster by minimizing the exact
     * Euclidean sweep tour {@code player -> d[p0] -> ... -> d[pk-1] (-> home)}.
     * Pure geometry helper (safe for unit tests without Minecraft client state).
     */
    static int selectNextDropIndex(double px, double pz, double hx, double hz,
                                   double[] xs, double[] zs, boolean returnHomeAfter) {
        int n = xs.length;
        if (n <= 1) return 0;
        int k = Math.min(n, 5);
        int[] idx = new int[k];
        boolean[] picked = new boolean[n];
        for (int i = 0; i < k; i++) {
            int best = -1;
            double bestD = Double.POSITIVE_INFINITY;
            for (int j = 0; j < n; j++) {
                if (picked[j]) continue;
                double d = (xs[j] - px) * (xs[j] - px) + (zs[j] - pz) * (zs[j] - pz);
                if (d < bestD) { bestD = d; best = j; }
            }
            picked[best] = true;
            idx[i] = best;
        }
        boolean[] used = new boolean[k];
        double[] bestCost = {Double.POSITIVE_INFINITY};
        int[] bestFirst = {idx[0]};
        searchTour(0, -1, -1, 0.0, px, pz, hx, hz, xs, zs, idx, used, returnHomeAfter, bestCost, bestFirst);
        return bestFirst[0];
    }

    private static void searchTour(int depth, int prev, int firstIdx, double cost,
                                   double px, double pz, double hx, double hz,
                                   double[] xs, double[] zs, int[] idx, boolean[] used,
                                   boolean returnHomeAfter, double[] bestCost, int[] bestFirst) {
        if (cost >= bestCost[0]) return;
        int k = idx.length;
        if (depth == k) {
            double total = cost + (returnHomeAfter ? Math.hypot(xs[prev] - hx, zs[prev] - hz) : 0.0);
            if (total + 1e-6 < bestCost[0]) {
                bestCost[0] = total;
                bestFirst[0] = firstIdx;
            }
            return;
        }
        double fx = depth == 0 ? px : xs[prev];
        double fz = depth == 0 ? pz : zs[prev];
        for (int i = 0; i < k; i++) {
            if (used[i]) continue;
            used[i] = true;
            int nextFirst = depth == 0 ? idx[i] : firstIdx;
            double step = Math.hypot(xs[idx[i]] - fx, zs[idx[i]] - fz);
            searchTour(depth + 1, idx[i], nextFirst, cost + step, px, pz, hx, hz, xs, zs, idx, used,
                    returnHomeAfter, bestCost, bestFirst);
            used[i] = false;
        }
    }

    /**
     * Finds safe same-level cells that cover {@code primary} plus at least one additional
     * nearby cluster drop in a single leg, preferring cells with full-cell contact.
     */
    static SharedClusterPlan sharedPickupGoals(Minecraft client, List<Point> baseGoals, Point playerCell,
                                               int departureY, ItemEntity primary, List<ItemEntity> cluster,
                                               Predicate<BlockPos> forbidden) {
        if (cluster.isEmpty()) return SharedClusterPlan.EMPTY;
        int bestScore = 0;
        var shared = new ArrayList<Point>();
        var bestCovered = new LinkedHashSet<UUID>();
        for (var g : baseGoals) {
            BlockPos bp = new BlockPos(g.x(), g.y(), g.z());
            if (g.equals(playerCell) || g.y() != departureY || forbidden.test(bp)) continue;
            int score = 0;
            int coveredCount = 0;
            boolean reliablePrimary = touchesThroughoutCell(client, g, primary);
            var cellCovered = new LinkedHashSet<UUID>();
            cellCovered.add(primary.getUUID());
            var shiftedBox = client.player.getBoundingBox().move(
                    g.x() + .5 - client.player.getX(),
                    g.y() - client.player.getY(),
                    g.z() + .5 - client.player.getZ());
            for (var e : cluster) {
                if (C4FabricExecution.canTouch(shiftedBox, e.getBoundingBox())) {
                    coveredCount++;
                    score += 4;
                    cellCovered.add(e.getUUID());
                    if (touchesThroughoutCell(client, g, e)) score++;
                }
            }
            if (coveredCount == 0) continue;
            if (reliablePrimary) score++;
            if (score > bestScore) {
                shared.clear();
                bestCovered.clear();
                bestScore = score;
                bestCovered.addAll(cellCovered);
            }
            // Tied cells can cover different drops. Only keep alternatives for the
            // same group so that arrival never requires touching the union of two tours.
            if (score == bestScore && cellCovered.equals(bestCovered)) {
                shared.add(g);
            }
        }
        return shared.isEmpty()
                ? SharedClusterPlan.EMPTY
                : new SharedClusterPlan(List.copyOf(shared), Set.copyOf(bestCovered));
    }

    static boolean walkable(Minecraft client, Point cell) {
        return standingBox(client, new BlockPos(cell.x(), cell.y(), cell.z())) != null;
    }

    private static AABB standingBox(Minecraft client, BlockPos feet) {
        var level = client.level;
        if (!level.hasChunkAt(feet)) return null;
        var floor = feet.below();
        var base = level.getBlockState(floor);
        var low = level.getBlockState(feet);
        var high = level.getBlockState(feet.above());
        if (hazard(base) || hazard(low) || hazard(high) || !high.getFluidState().isEmpty()
                || !base.getFluidState().isEmpty()) return null;
        if (!low.getFluidState().isEmpty() && (!low.getFluidState().is(FluidTags.WATER)
                || !low.getFluidState().isSource() || client.player.getAirSupply() <= 200)) return null;
        if (!base.isFaceSturdy(level, floor, Direction.UP) && !(base.getBlock() instanceof SlabBlock)
                && !base.is(Blocks.FARMLAND) && !base.is(Blocks.DIRT_PATH)
                && !base.is(Blocks.SOUL_SAND) && !base.is(Blocks.SNOW)) return null;
        var shape = base.getCollisionShape(level, floor);
        if (shape.isEmpty()) return null;
        double y = floor.getY() + shape.max(Direction.Axis.Y);
        var player = client.player;
        var box = player.getBoundingBox().move(feet.getX() + .5 - player.getX(), y - player.getY(),
                feet.getZ() + .5 - player.getZ());
        return level.noCollision(player, box) ? box : null;
    }

    static boolean hazard(BlockState state) {
        return state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.CACTUS) || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE) || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.WITHER_ROSE);
    }

    // Verify a bounded dry staircase back to the departure level (departure cell or nearby upper-platform cell).
    static boolean hasExit(BlockPos landing, BlockPos departure, Predicate<BlockPos> safe,
                           Predicate<BlockPos> clear) {
        if (landing.getY() >= departure.getY()) return true;
        return connected(landing, 36, 1536, safe, clear, cell -> cell.equals(departure)
                || (cell.getY() >= departure.getY()
                    && Math.abs(cell.getX() - departure.getX()) <= 12
                    && Math.abs(cell.getZ() - departure.getZ()) <= 12));
    }

    static boolean connected(BlockPos landing, int depth, int nodes, Predicate<BlockPos> safe,
                             Predicate<BlockPos> clear, Predicate<BlockPos> destination) {
        return nearestStance(landing, depth, nodes, safe, clear, destination) != null;
    }

    /** Shortest number of cardinal, reversible dry steps within a bounded local view.
     * A proposal only. The caller must validate the live path and interaction. */
    static BlockPos nearestStance(BlockPos landing, int depth, int nodes, Predicate<BlockPos> safe,
                                   Predicate<BlockPos> clear, Predicate<BlockPos> destination) {
        BlockPos[] found = {null};
        BlockPos.breadthFirstTraversal(landing, depth, nodes, (from, enqueue) -> {
            for (var dir : Direction.Plane.HORIZONTAL) {
                var next = from.relative(dir);
                enqueue.accept(next);
                if (clear.test(from.above(2))) enqueue.accept(next.above());
                if (clear.test(next.above())) enqueue.accept(next.below());
            }
        }, cell -> {
            if (!safe.test(cell)) return BlockPos.TraversalNodeStatus.SKIP;
            if (destination.test(cell)) {
                found[0] = cell.immutable();
                return BlockPos.TraversalNodeStatus.STOP;
            }
            return BlockPos.TraversalNodeStatus.ACCEPT;
        });
        return found[0];
    }
}
