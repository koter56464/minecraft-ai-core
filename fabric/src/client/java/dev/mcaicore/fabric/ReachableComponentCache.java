package dev.mcaicore.fabric;

import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.autonomy.ReachableComponentSolver;
import dev.mcaicore.autonomy.ReachableComponentSolver.Status;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client-side cache wrapper around {@link ReachableComponentSolver}.
 *
 * <p>Builds at most one bounded connected-component map per closed pocket/arena using the shared
 * reachability tick budget. Automatically invalidates on world change, player leaving the closed
 * component, TTL expiry (so newly opened passages are always re-checked), or explicit
 * {@link #invalidate()}.
 */
final class ReachableComponentCache {
    static final long DEFAULT_TTL_TICKS = 100L;
    static final long SLICE_BUDGET_NS = 400_000L;
    private static final Logger LOG = LoggerFactory.getLogger("mcaicore");

    private final ReachableComponentSolver solver = new ReachableComponentSolver();
    private WeakReference<ClientLevel> cachedLevel = new WeakReference<>(null);
    private ClientGrid activeGrid;
    private long startedTick = -1;
    private long completedTick = -1;

    Status status() { return solver.status(); }
    int visitedSize() { return solver.visitedSize(); }
    String openReason() { return solver.openReason(); }

    void invalidate() {
        solver.reset();
        activeGrid = null;
        startedTick = -1;
        completedTick = -1;
    }

    /**
     * Advances (or initializes/revalidates) the player's connected-component snapshot for
     * {@code tick}. Returns {@link Status#BUILDING} if another tick slice is needed,
     * {@link Status#CLOSED} if the entire reachable component is proven bounded, or
     * {@link Status#OPEN} when Baritone should plan normally.
     */
    Status update(
            Minecraft client,
            BlockPos playerPos,
            long tick,
            Predicate<BlockPos> withinBounds,
            Predicate<BlockPos> isProtected) {
        if (client == null || client.level == null || playerPos == null) {
            invalidate();
            return Status.OPEN;
        }
        ClientLevel level = client.level;
        if (cachedLevel.get() != level) {
            cachedLevel = new WeakReference<>(level);
            invalidate();
        }
        Status st = solver.status();
        if (st == Status.CLOSED || st == Status.OPEN) {
            boolean playerLeftClosed = st == Status.CLOSED
                    && !solver.contains(playerPos.getX(), playerPos.getY(), playerPos.getZ());
            boolean expired = completedTick >= 0 && tick - completedTick >= DEFAULT_TTL_TICKS;
            if (playerLeftClosed || expired) {
                invalidate();
                st = Status.EMPTY;
            }
        }
        if (st == Status.EMPTY) {
            solver.start(playerPos.getX(), playerPos.getY(), playerPos.getZ());
            activeGrid = new ClientGrid(level, withinBounds, isProtected);
            startedTick = tick;
            completedTick = -1;
        }
        if (solver.status() == Status.BUILDING) {
            long start = System.nanoTime();
            long left = Math.min(SLICE_BUDGET_NS, LocalReachabilityFilter.budget.remaining());
            if (left <= 0) return Status.BUILDING;
            try {
                if (activeGrid == null) {
                    activeGrid = new ClientGrid(level, withinBounds, isProtected);
                }
                Status next = solver.step(activeGrid, start + left);
                if (next == Status.CLOSED || next == Status.OPEN) {
                    completedTick = tick;
                    activeGrid = null;
                    LOG.info("MCAICORE reachable_component status={} visited={} slices={} reason={}",
                            next, solver.visitedSize(), solver.slicesUsed(), solver.openReason());
                }
                return next;
            } finally {
                LocalReachabilityFilter.budget.charge(System.nanoTime() - start);
            }
        }
        return solver.status();
    }

    /** True if {@code goals} contains at least one cell inside the currently visited set. */
    boolean reachesAny(List<Point> goals) {
        if (goals == null || goals.isEmpty()) return false;
        for (Point p : goals) {
            if (p != null && solver.contains(p.x(), p.y(), p.z())) return true;
        }
        return false;
    }

    /**
     * Evaluates {@code goals} against the cached component:
     * <ul>
     *   <li>Returns {@link LocalReachabilityFilter.Verdict#CERTIFIED_LOCAL_REACHABLE} if any goal
     *       is already in {@code visited} (even while still {@link Status#BUILDING}).</li>
     *   <li>Returns {@link LocalReachabilityFilter.Verdict#PROVEN_SEALED_TARGET_POCKET} when the
     *       component is {@link Status#CLOSED} and none of {@code goals} lie inside it.</li>
     *   <li>Returns {@link LocalReachabilityFilter.Verdict#OPEN_DELEGATE_BARITONE} otherwise.</li>
     * </ul>
     */
    LocalReachabilityFilter.Verdict classify(List<Point> goals) {
        if (goals == null || goals.isEmpty()) {
            return LocalReachabilityFilter.Verdict.PROVEN_SEALED_TARGET_POCKET;
        }
        if (reachesAny(goals)) {
            return LocalReachabilityFilter.Verdict.CERTIFIED_LOCAL_REACHABLE;
        }
        if (solver.status() == Status.CLOSED) {
            return LocalReachabilityFilter.Verdict.PROVEN_SEALED_TARGET_POCKET;
        }
        return LocalReachabilityFilter.Verdict.OPEN_DELEGATE_BARITONE;
    }

    private static final class ClientGrid implements ReachableComponentSolver.Grid {
        private static final int F_LOADED          = 1 << 0;
        private static final int F_PASSABLE_DRY    = 1 << 1;
        private static final int F_SOLID_SUPPORT   = 1 << 2;
        private static final int F_WATER           = 1 << 3;
        private static final int F_OPEN_WATER_BASE = 1 << 4;
        private static final int F_AIR_ABOVE_WATER = 1 << 5;
        private static final int F_LOW_CEILING     = 1 << 6;
        private static final int F_UNSUPPORTED     = 1 << 7;
        private static final int F_BOUNDS_SET      = 1 << 8;
        private static final int F_WITHIN_BOUNDS   = 1 << 9;
        private static final int F_PROTECTED_SET   = 1 << 10;
        private static final int F_PROTECTED       = 1 << 11;

        private final ClientLevel level;
        private final Predicate<BlockPos> withinBounds;
        private final Predicate<BlockPos> isProtected;
        private final BlockPos.MutableBlockPos scratch = new BlockPos.MutableBlockPos();
        private final Long2IntOpenHashMap cellCache = new Long2IntOpenHashMap(1024);

        ClientGrid(ClientLevel level, Predicate<BlockPos> withinBounds, Predicate<BlockPos> isProtected) {
            this.level = level;
            this.withinBounds = withinBounds;
            this.isProtected = isProtected;
            this.cellCache.defaultReturnValue(0);
        }

        private int flags(int x, int y, int z) {
            long key = BlockPos.asLong(x, y, z);
            int cached = cellCache.get(key);
            if ((cached & F_LOADED) != 0) return cached;
            scratch.set(x, y, z);
            if (!level.hasChunkAt(scratch)) return 0;
            BlockState s = level.getBlockState(scratch);
            int f = F_LOADED;
            if (s.isAir()) {
                f |= F_PASSABLE_DRY | F_AIR_ABOVE_WATER;
                cellCache.put(key, f);
                return f;
            }
            boolean anyFluid = !s.getFluidState().isEmpty();
            boolean isWater = anyFluid && s.getFluidState().is(FluidTags.WATER);
            boolean hazard = PickupTerrain.hazard(s);
            boolean portal = ClientWorldProtection.isPortalBlock(s);
            var b = s.getBlock();
            boolean unsupported = portal
                    || b instanceof DoorBlock
                    || b instanceof TrapDoorBlock
                    || b instanceof FenceGateBlock
                    || b instanceof LadderBlock
                    || b instanceof VineBlock
                    || b instanceof ScaffoldingBlock
                    || s.is(BlockTags.CLIMBABLE)
                    || s.is(BlockTags.SLABS)
                    || s.is(BlockTags.STAIRS)
                    || s.is(BlockTags.WOOL_CARPETS)
                    || s.is(Blocks.BUBBLE_COLUMN)
                    || s.is(Blocks.POWDER_SNOW)
                    || s.is(Blocks.SLIME_BLOCK)
                    || s.is(Blocks.HONEY_BLOCK)
                    || s.is(Blocks.LILY_PAD);
            var shape = s.getCollisionShape(level, scratch);
            boolean emptyShape = shape.isEmpty();
            if (isWater) f |= F_WATER;
            if (unsupported) f |= F_UNSUPPORTED;
            if (!hazard && !portal && !anyFluid
                    && (emptyShape || (s.is(Blocks.SNOW) && shape.max(Direction.Axis.Y) <= 0.25))) {
                f |= F_PASSABLE_DRY;
            }
            if (!hazard && !anyFluid && !emptyShape) {
                f |= F_SOLID_SUPPORT;
            }
            if (isWater && !hazard && emptyShape) {
                f |= F_OPEN_WATER_BASE;
            }
            if (!anyFluid && !hazard && emptyShape) {
                f |= F_AIR_ABOVE_WATER;
            }
            if (anyFluid || (!emptyShape && shape.min(Direction.Axis.Y) < WaterOverhangBypass.LOW_CEILING_MIN_Y)) {
                f |= F_LOW_CEILING;
            }
            cellCache.put(key, f);
            return f;
        }

        @Override public boolean isLoaded(int x, int y, int z) {
            return (flags(x, y, z) & F_LOADED) != 0;
        }

        @Override public boolean isWithinBounds(int x, int y, int z) {
            int f = flags(x, y, z);
            if (f == 0) return false;
            if ((f & F_BOUNDS_SET) == 0) {
                f |= F_BOUNDS_SET;
                if (withinBounds.test(new BlockPos(x, y, z))) f |= F_WITHIN_BOUNDS;
                cellCache.put(BlockPos.asLong(x, y, z), f);
            }
            return (f & F_WITHIN_BOUNDS) != 0;
        }

        @Override public boolean isProtected(int x, int y, int z) {
            int f = flags(x, y, z);
            if (f == 0) return false;
            if ((f & F_PROTECTED_SET) == 0) {
                f |= F_PROTECTED_SET;
                if (isProtected.test(new BlockPos(x, y, z))) f |= F_PROTECTED;
                cellCache.put(BlockPos.asLong(x, y, z), f);
            }
            return (f & F_PROTECTED) != 0;
        }

        @Override public boolean isWater(int x, int y, int z) {
            return (flags(x, y, z) & F_WATER) != 0;
        }

        @Override public boolean isOpenWaterSurface(int x, int y, int z) {
            if ((flags(x, y, z) & F_OPEN_WATER_BASE) == 0) return false;
            if ((flags(x, y + 1, z) & F_AIR_ABOVE_WATER) == 0) return false;
            int above2 = flags(x, y + 2, z);
            return (above2 & F_LOADED) != 0 && (above2 & F_LOW_CEILING) == 0;
        }

        @Override public boolean isPassableDry(int x, int y, int z) {
            return (flags(x, y, z) & F_PASSABLE_DRY) != 0;
        }

        @Override public boolean isStandableDry(int x, int y, int z) {
            return (flags(x, y, z) & F_PASSABLE_DRY) != 0
                    && (flags(x, y + 1, z) & F_PASSABLE_DRY) != 0
                    && (flags(x, y - 1, z) & F_SOLID_SUPPORT) != 0;
        }

        @Override public boolean isUnsupportedBlock(int x, int y, int z) {
            int f = flags(x, y, z);
            return f == 0 || (f & F_UNSUPPORTED) != 0;
        }
    }
}
