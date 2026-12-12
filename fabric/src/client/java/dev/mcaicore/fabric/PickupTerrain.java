package dev.mcaicore.fabric;

import dev.mcaicore.C4SegmentedRoute.Point;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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
    private PickupTerrain() {}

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

    /** Contact even on entering the goal cell, before reaching its centre. */
    static boolean touchesThroughoutCell(Minecraft client, Point cell, ItemEntity item) {
        AABB body = standingBox(client, new BlockPos(cell.x(), cell.y(), cell.z()));
        if (body == null) return false;
        var drop = item.getBoundingBox();
        // Axis-aligned boxes: checking both extremes covers the full X/Z interval.
        return C4FabricExecution.canTouch(body.move(-.5, 0, -.5), drop)
                && C4FabricExecution.canTouch(body.move(.5, 0, .5), drop);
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

    private static boolean hazard(BlockState state) {
        return state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.CACTUS) || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE) || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.WITHER_ROSE);
    }

    // Verify a bounded dry staircase back to the departure level (departure cell or nearby upper-platform cell).
    static boolean hasExit(BlockPos landing, BlockPos departure, Predicate<BlockPos> safe,
                           Predicate<BlockPos> clear) {
        if (landing.getY() >= departure.getY()) return true;
        boolean[] found = {false};
        BlockPos.breadthFirstTraversal(landing, 36, 1536, (from, enqueue) -> {
            for (var dir : Direction.Plane.HORIZONTAL) {
                var next = from.relative(dir);
                enqueue.accept(next);
                if (clear.test(from.above(2))) enqueue.accept(next.above());
                if (clear.test(next.above())) enqueue.accept(next.below());
            }
        }, cell -> {
            if (!safe.test(cell)) return BlockPos.TraversalNodeStatus.SKIP;
            if (cell.equals(departure)
                    || (cell.getY() >= departure.getY()
                        && Math.abs(cell.getX() - departure.getX()) <= 12
                        && Math.abs(cell.getZ() - departure.getZ()) <= 12)) {
                found[0] = true;
                return BlockPos.TraversalNodeStatus.STOP;
            }
            return BlockPos.TraversalNodeStatus.ACCEPT;
        });
        return found[0];
    }
}
