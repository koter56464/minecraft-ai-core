package dev.mcaicore.autonomy;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure, time-sliced, fail-open connected-component solver from a player stance.
 *
 * <p>Unlike per-candidate 160-node searches, this expands a single bounded component around the
 * player across a few ticks. When the search exhausts inside loaded chunks with zero unsupported
 * movement edges (no parkour gaps, no deep dives into water, no doors/ladders/vines/portals), the
 * resulting set {@link #contains(int, int, int)} proves which cells are reachable without breaking
 * blocks. On any uncertainty, budget limit, or unloaded boundary it fails {@link Status#OPEN} so
 * Baritone remains free to plan long winding or specialized routes.
 */
public final class ReachableComponentSolver {
    public static final int DEFAULT_MAX_NODES = 2048;
    public static final int DEFAULT_MAX_BUILD_SLICES = 32;
    private static final int MAX_SAFE_DROP = 3;

    public enum Status {
        EMPTY,
        BUILDING,
        OPEN,
        CLOSED
    }

    public record Pos(int x, int y, int z) { }

    public interface Grid {
        boolean isLoaded(int x, int y, int z);
        boolean isWithinBounds(int x, int y, int z);
        boolean isProtected(int x, int y, int z);
        boolean isStandableDry(int x, int y, int z);
        /** Water surface cell with clear headroom at {@code y+1} and no low ceiling at {@code y+2}. */
        boolean isOpenWaterSurface(int x, int y, int z);
        boolean isPassableDry(int x, int y, int z);
        /** True if {@code (x,y,z)} is any water block (used to fail open on deep dives). */
        boolean isWater(int x, int y, int z);
        /**
         * True when entering or standing at {@code (x,y,z)} involves a non-modeled block that
         * Baritone might still traverse (doors, trapdoors, gates, ladders, vines, scaffolding,
         * slime, portals, partial collision ledges, etc.).
         */
        boolean isUnsupportedBlock(int x, int y, int z);
    }

    private static final int[] CARDINAL_DX = {1, -1, 0, 0};
    private static final int[] CARDINAL_DZ = {0, 0, 1, -1};
    private static final int[] DIAG_DX = {1, 1, -1, -1};
    private static final int[] DIAG_DZ = {1, -1, 1, -1};

    private final int maxNodes;
    private final int maxSlices;
    private final Set<Pos> visited = new HashSet<>();
    private final ArrayDeque<Pos> queue = new ArrayDeque<>();
    private Status status = Status.EMPTY;
    private int slices;
    private String openReason = "";

    public ReachableComponentSolver() {
        this(DEFAULT_MAX_NODES, DEFAULT_MAX_BUILD_SLICES);
    }

    public ReachableComponentSolver(int maxNodes, int maxSlices) {
        if (maxNodes <= 0 || maxSlices <= 0) {
            throw new IllegalArgumentException("maxNodes and maxSlices must be > 0");
        }
        this.maxNodes = maxNodes;
        this.maxSlices = maxSlices;
    }

    public Status status() { return status; }
    public int visitedSize() { return visited.size(); }
    public int slicesUsed() { return slices; }
    public String openReason() { return openReason; }

    public boolean contains(int x, int y, int z) {
        return visited.contains(new Pos(x, y, z));
    }

    public boolean containsAny(List<Pos> goals) {
        if (goals == null || goals.isEmpty()) return false;
        for (Pos g : goals) {
            if (g != null && visited.contains(g)) return true;
        }
        return false;
    }

    public void reset() {
        visited.clear();
        queue.clear();
        status = Status.EMPTY;
        slices = 0;
        openReason = "";
    }

    public void start(int x, int y, int z) {
        reset();
        Pos seed = new Pos(x, y, z);
        visited.add(seed);
        queue.add(seed);
        status = Status.BUILDING;
    }

    /**
     * Advances BFS until {@code deadlineNs} expires, {@code maxNodes} is reached, an unsupported
     * or unloaded boundary is encountered ({@link Status#OPEN}), or the queue empties
     * ({@link Status#CLOSED}).
     */
    public Status step(Grid grid, long deadlineNs) {
        if (status != Status.BUILDING) return status;
        if (grid == null) return failOpen("NO_GRID");
        if (++slices > maxSlices) return failOpen("SLICE_LIMIT");

        int checked = 0;
        while (!queue.isEmpty()) {
            if ((checked++ & 7) == 0 && System.nanoTime() - deadlineNs >= 0) {
                return Status.BUILDING;
            }
            if (visited.size() >= maxNodes) {
                return failOpen("NODE_LIMIT");
            }
            Pos cur = queue.poll();
            int x = cur.x(), y = cur.y(), z = cur.z();
            if (!grid.isLoaded(x, y, z) || !grid.isLoaded(x, y + 1, z) || !grid.isLoaded(x, y - 1, z)) {
                return failOpen("UNLOADED");
            }
            if (grid.isUnsupportedBlock(x, y, z) || grid.isUnsupportedBlock(x, y + 1, z)
                    || grid.isUnsupportedBlock(x, y - 1, z)) {
                return failOpen("UNSUPPORTED_BLOCK");
            }
            boolean curWater = grid.isOpenWaterSurface(x, y, z);
            if (!curWater && grid.isWater(x, y, z)) {
                return failOpen("DEEP_OR_FLOW_WATER");
            }
            boolean curHead2Clear = grid.isLoaded(x, y + 2, z) && grid.isPassableDry(x, y + 2, z);

            for (int i = 0; i < 4; i++) {
                int nx = x + CARDINAL_DX[i];
                int nz = z + CARDINAL_DZ[i];
                if (!grid.isLoaded(nx, y, nz) || !grid.isLoaded(nx, y + 1, nz) || !grid.isLoaded(nx, y - 1, nz)) {
                    return failOpen("UNLOADED");
                }
                if (grid.isUnsupportedBlock(nx, y, nz) || grid.isUnsupportedBlock(nx, y + 1, nz)
                        || grid.isUnsupportedBlock(nx, y - 1, nz)) {
                    return failOpen("UNSUPPORTED_BLOCK");
                }
                boolean allowed = grid.isWithinBounds(nx, y, nz) && !grid.isProtected(nx, y, nz);

                // 1. Flat cardinal move (dry or open surface water)
                if (allowed && (grid.isStandableDry(nx, y, nz) || grid.isOpenWaterSurface(nx, y, nz))) {
                    enqueue(nx, y, nz);
                }

                // 2. Step-up 1 (dry climb or water-to-shore exit)
                if (curHead2Clear && grid.isLoaded(nx, y + 2, nz)
                        && grid.isWithinBounds(nx, y + 1, nz) && !grid.isProtected(nx, y + 1, nz)
                        && grid.isStandableDry(nx, y + 1, nz)) {
                    enqueue(nx, y + 1, nz);
                }

                // 3. Dry safe drops 1..3 (and fail open on >= 4 drop into water or parkour gap)
                if (!curWater && grid.isPassableDry(nx, y + 1, nz)) {
                    boolean shaftOpen = true;
                    for (int drop = 0; drop <= MAX_SAFE_DROP; drop++) {
                        int sy = y - drop;
                        if (!grid.isLoaded(nx, sy, nz) || !grid.isLoaded(nx, sy - 1, nz)) {
                            return failOpen("UNLOADED");
                        }
                        if (grid.isUnsupportedBlock(nx, sy, nz) || grid.isUnsupportedBlock(nx, sy - 1, nz)) {
                            return failOpen("UNSUPPORTED_BLOCK");
                        }
                        if (!grid.isWithinBounds(nx, sy, nz) || grid.isProtected(nx, sy, nz)) {
                            shaftOpen = false;
                            break;
                        }
                        if (drop >= 1 && (grid.isStandableDry(nx, sy, nz) || grid.isOpenWaterSurface(nx, sy, nz))) {
                            enqueue(nx, sy, nz);
                            shaftOpen = false;
                            break;
                        }
                        if (!grid.isPassableDry(nx, sy, nz)) {
                            if (grid.isWater(nx, sy, nz)) {
                                // Entering a water cell with low ceiling (not open surface) — do not treat
                                // as a passable surface cell; only fail open if Baritone could dive past a
                                // non-ceiling water step.
                                if (drop >= 1) {
                                    shaftOpen = false;
                                    break;
                                }
                            }
                            shaftOpen = false;
                            break;
                        }
                    }
                    // If a 4+ block vertical shaft stays clear and lands in water below, Baritone may
                    // safely drop into water — fail open!
                    if (shaftOpen) {
                        for (int deep = MAX_SAFE_DROP + 1; deep <= 16; deep++) {
                            int sy = y - deep;
                            if (!grid.isLoaded(nx, sy, nz)) {
                                return failOpen("UNLOADED");
                            }
                            if (grid.isWater(nx, sy, nz)) {
                                return failOpen("DEEP_WATER_DROP");
                            }
                            if (!grid.isPassableDry(nx, sy, nz)) {
                                break;
                            }
                        }
                    }
                    // Parkour fail-open check: 1-block gap with jumpable landing 2 blocks ahead.
                    if (curHead2Clear && grid.isPassableDry(nx, y, nz) && grid.isPassableDry(nx, y - 1, nz)
                            && grid.isLoaded(nx, y + 2, nz) && grid.isPassableDry(nx, y + 2, nz)) {
                        int lx = x + CARDINAL_DX[i] * 2;
                        int lz = z + CARDINAL_DZ[i] * 2;
                        if (!grid.isLoaded(lx, y, lz) || !grid.isLoaded(lx, y + 1, lz)) {
                            return failOpen("UNLOADED");
                        }
                        if ((grid.isWithinBounds(lx, y, lz) && !grid.isProtected(lx, y, lz)
                                && (grid.isStandableDry(lx, y, lz) || grid.isOpenWaterSurface(lx, y, lz)))
                                || (grid.isLoaded(lx, y + 2, lz) && grid.isWithinBounds(lx, y + 1, lz)
                                && !grid.isProtected(lx, y + 1, lz) && grid.isStandableDry(lx, y + 1, lz))) {
                            return failOpen("PARKOUR_GAP");
                        }
                    }
                }
            }

            // 4. Diagonal flat, step-up, and step-down moves (match Baritone openTravel conservatively).
            for (int i = 0; i < 4; i++) {
                int dx = DIAG_DX[i], dz = DIAG_DZ[i];
                int nx = x + dx, nz = z + dz;
                int ax = x + dx, az = z;
                int bx = x, bz = z + dz;
                if (!grid.isLoaded(nx, y, nz) || !grid.isLoaded(nx, y + 1, nz)
                        || !grid.isLoaded(ax, y, az) || !grid.isLoaded(ax, y + 1, az)
                        || !grid.isLoaded(bx, y, bz) || !grid.isLoaded(bx, y + 1, bz)) {
                    return failOpen("UNLOADED");
                }
                if (grid.isUnsupportedBlock(nx, y, nz) || grid.isUnsupportedBlock(nx, y + 1, nz)
                        || grid.isUnsupportedBlock(ax, y, az) || grid.isUnsupportedBlock(ax, y + 1, az)
                        || grid.isUnsupportedBlock(bx, y, bz) || grid.isUnsupportedBlock(bx, y + 1, bz)) {
                    return failOpen("UNSUPPORTED_BLOCK");
                }
                boolean cornersFlat = grid.isPassableDry(ax, y, az) && grid.isPassableDry(ax, y + 1, az)
                        && grid.isPassableDry(bx, y, bz) && grid.isPassableDry(bx, y + 1, bz);
                boolean cornersWater = grid.isOpenWaterSurface(ax, y, az) && grid.isOpenWaterSurface(bx, y, bz);
                if ((cornersFlat || cornersWater)
                        && grid.isWithinBounds(nx, y, nz) && !grid.isProtected(nx, y, nz)
                        && (grid.isStandableDry(nx, y, nz) || grid.isOpenWaterSurface(nx, y, nz))) {
                    enqueue(nx, y, nz);
                }
                if (!curWater && curHead2Clear && cornersFlat) {
                    if (!grid.isLoaded(ax, y + 2, az) || !grid.isLoaded(bx, y + 2, bz)
                            || !grid.isLoaded(nx, y + 2, nz)) {
                        return failOpen("UNLOADED");
                    }
                    if (grid.isUnsupportedBlock(ax, y + 2, az) || grid.isUnsupportedBlock(bx, y + 2, bz)
                            || grid.isUnsupportedBlock(nx, y + 2, nz)) {
                        return failOpen("UNSUPPORTED_BLOCK");
                    }
                    if (grid.isPassableDry(ax, y + 2, az) && grid.isPassableDry(bx, y + 2, bz)
                            && grid.isWithinBounds(nx, y + 1, nz) && !grid.isProtected(nx, y + 1, nz)
                            && grid.isStandableDry(nx, y + 1, nz)) {
                        enqueue(nx, y + 1, nz);
                    }
                }
                if (!curWater && cornersFlat && grid.isPassableDry(nx, y, nz) && grid.isPassableDry(nx, y + 1, nz)) {
                    if (!grid.isLoaded(nx, y - 1, nz)) {
                        return failOpen("UNLOADED");
                    }
                    if (grid.isUnsupportedBlock(nx, y - 1, nz)) {
                        return failOpen("UNSUPPORTED_BLOCK");
                    }
                    if (grid.isWithinBounds(nx, y - 1, nz) && !grid.isProtected(nx, y - 1, nz)
                            && (grid.isStandableDry(nx, y - 1, nz) || grid.isOpenWaterSurface(nx, y - 1, nz))) {
                        enqueue(nx, y - 1, nz);
                    }
                }
            }
        }

        status = Status.CLOSED;
        return Status.CLOSED;
    }

    private void enqueue(int x, int y, int z) {
        Pos next = new Pos(x, y, z);
        if (visited.add(next)) {
            queue.add(next);
        }
    }

    private Status failOpen(String reason) {
        openReason = reason;
        queue.clear();
        status = Status.OPEN;
        return Status.OPEN;
    }
}
