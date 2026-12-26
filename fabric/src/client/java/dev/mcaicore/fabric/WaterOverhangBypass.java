package dev.mcaicore.fabric;

import dev.mcaicore.C4SegmentedRoute.Point;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;

/**
 * Detects low overhead obstructions above surface water ({@code waterTop + 2} and swept
 * diagonal corners) that Baritone's {@code MovementTraverse}/{@code MovementDiagonal} do not
 * check, and computes minimal local open-headroom bypass waypoints within loaded chunks.
 */
final class WaterOverhangBypass {
    /**
     * Standing bobbing player feet at water surface oscillate in {@code [waterTop + 0.27, +0.95]},
     * putting head top in {@code [waterTop + 2.07, +2.75]}. Any solid collision shape in
     * {@code waterTop + 2} with bottom below {@code 0.80} obstructs surface traversal.
     */
    static final double LOW_CEILING_MIN_Y = 0.80;
    static final int MAX_SEARCH_NODES = 1200;
    static final int SEARCH_PADDING_XZ = 20;
    static final int SEARCH_PADDING_Y = 4;
    private static final double HITBOX_MARGIN = 0.48;

    private WaterOverhangBypass() {}

    /** Pure local world queries so detection and BFS are unit-testable without Minecraft runtime. */
    interface Grid {
        boolean isLoaded(BlockPos pos);
        boolean isAllowed(BlockPos pos);
        boolean isStandable(BlockPos pos);
        boolean isWaterSurface(BlockPos pos);
        boolean isOpenWaterSurface(BlockPos pos);
        boolean hasLowWaterCeiling(BlockPos pos);
    }

    record Violation(int firstBadIndex, int lastBadIndex, BlockPos firstBadPos) { }

    enum Status { BYPASS_FOUND, SEALED, UNRESOLVED }

    record Plan(Status status, List<Point> waypoints) {
        static Plan bypass(List<Point> waypoints) { return new Plan(Status.BYPASS_FOUND, List.copyOf(waypoints)); }
        static Plan sealed() { return new Plan(Status.SEALED, List.of()); }
        static Plan unresolved() { return new Plan(Status.UNRESOLVED, List.of()); }
    }

    // --------------------------------------------------------- Minecraft world queries

    static boolean isWaterSurface(Minecraft client, BlockPos pos) {
        var level = client != null ? client.level : null;
        if (level == null || !level.hasChunkAt(pos)) return false;
        var state = level.getBlockState(pos);
        if (!state.getFluidState().is(FluidTags.WATER)) return false;
        return level.getBlockState(pos.above()).getFluidState().isEmpty();
    }

    static boolean hasLowWaterCeiling(Minecraft client, BlockPos pos) {
        var level = client != null ? client.level : null;
        if (level == null || !level.hasChunkAt(pos)) return false;
        var state = level.getBlockState(pos);
        if (!state.getFluidState().isEmpty()) return true;
        var shape = state.getCollisionShape(level, pos);
        return !shape.isEmpty() && shape.min(Direction.Axis.Y) < LOW_CEILING_MIN_Y;
    }

    static boolean isOpenWaterSurface(Minecraft client, BlockPos pos) {
        var level = client != null ? client.level : null;
        if (level == null || !level.hasChunkAt(pos)) return false;
        var state = level.getBlockState(pos);
        if (!state.getFluidState().is(FluidTags.WATER) || PickupTerrain.hazard(state)
                || !state.getCollisionShape(level, pos).isEmpty()) return false;
        var above1 = level.getBlockState(pos.above());
        if (!above1.getFluidState().isEmpty() || PickupTerrain.hazard(above1)
                || !above1.getCollisionShape(level, pos.above()).isEmpty()) return false;
        return !hasLowWaterCeiling(client, pos.above(2));
    }

    // --------------------------------------------------------- Path violation detection

    /**
     * Scans a planned path from {@code startIndex} onward for surface-water cells with a low
     * ceiling at {@code y+1}/{@code y+2}, or diagonal steps involving surface water whose
     * swept side-corner column has a low ceiling at {@code waterY+2}.
     */
    static Violation findViolation(List<? extends BlockPos> positions, int startIndex, Grid grid) {
        if (positions == null || positions.isEmpty()) return null;
        int from = Math.max(0, startIndex);
        int firstBad = -1;
        int lastBad = -1;
        BlockPos firstPos = null;
        BlockPos prev = null;
        for (int i = from; i < positions.size(); i++) {
            BlockPos raw = positions.get(i);
            BlockPos pos = new BlockPos(raw.getX(), raw.getY(), raw.getZ());
            boolean bad = false;
            if (i > from && grid.isLoaded(pos) && grid.isWaterSurface(pos)) {
                if ((grid.isLoaded(pos.above(2)) && grid.hasLowWaterCeiling(pos.above(2)))
                        || (grid.isLoaded(pos.above()) && grid.hasLowWaterCeiling(pos.above()))) {
                    bad = true;
                }
            }
            if (!bad && prev != null) {
                int dx = pos.getX() - prev.getX();
                int dz = pos.getZ() - prev.getZ();
                if (Math.abs(dx) == 1 && Math.abs(dz) == 1) {
                    boolean prevWater = grid.isLoaded(prev) && grid.isWaterSurface(prev);
                    boolean posWater = grid.isLoaded(pos) && grid.isWaterSurface(pos);
                    if (prevWater || posWater) {
                        int wy = posWater ? pos.getY() : prev.getY();
                        BlockPos c1 = new BlockPos(prev.getX(), wy, pos.getZ());
                        BlockPos c2 = new BlockPos(pos.getX(), wy, prev.getZ());
                        if ((grid.isLoaded(c1.above(2)) && grid.hasLowWaterCeiling(c1.above(2)))
                                || (grid.isLoaded(c2.above(2)) && grid.hasLowWaterCeiling(c2.above(2)))) {
                            bad = true;
                        }
                    }
                }
            }
            if (bad) {
                if (firstBad < 0) {
                    firstBad = i;
                    firstPos = pos;
                }
                lastBad = i;
            }
            prev = pos;
        }
        return firstBad < 0 ? null : new Violation(firstBad, lastBad, firstPos);
    }

    // --------------------------------------------------------- Bounded bypass search

    static Plan plan(BlockPos start, List<? extends BlockPos> path, Violation violation,
                     List<Point> goalPoints, Grid grid) {
        if (start == null || path == null || violation == null) return Plan.unresolved();
        BlockPos origin = start.immutable();

        // Collect clean post-overhang rejoin targets from the remaining path and goal endpoints.
        Set<BlockPos> targets = new HashSet<>();
        BlockPos lastPathPos = null;
        for (int i = violation.lastBadIndex() + 1; i < path.size(); i++) {
            BlockPos raw = path.get(i);
            BlockPos p = new BlockPos(raw.getX(), raw.getY(), raw.getZ());
            lastPathPos = p;
            if (grid.isLoaded(p) && grid.isAllowed(p) && (grid.isStandable(p) || grid.isOpenWaterSurface(p))) {
                targets.add(p);
            }
        }
        if (goalPoints != null) {
            for (Point gp : goalPoints) {
                BlockPos p = new BlockPos(gp.x(), gp.y(), gp.z());
                if (grid.isLoaded(p) && grid.isAllowed(p) && (grid.isStandable(p) || grid.isOpenWaterSurface(p))) {
                    targets.add(p);
                }
            }
        }
        if (targets.isEmpty()) return Plan.unresolved();

        // Compute bounded local search box around start, violation span, and closest target.
        BlockPos lastBadRaw = path.get(violation.lastBadIndex());
        BlockPos lastBadPos = new BlockPos(lastBadRaw.getX(), lastBadRaw.getY(), lastBadRaw.getZ());
        BlockPos nearestTarget = targets.stream()
                .min(Comparator.comparingDouble(t -> t.distSqr(lastBadPos)))
                .orElse(lastBadPos);
        int minX = Math.min(Math.min(origin.getX(), violation.firstBadPos().getX()),
                Math.min(lastBadPos.getX(), nearestTarget.getX())) - SEARCH_PADDING_XZ;
        int maxX = Math.max(Math.max(origin.getX(), violation.firstBadPos().getX()),
                Math.max(lastBadPos.getX(), nearestTarget.getX())) + SEARCH_PADDING_XZ;
        int minZ = Math.min(Math.min(origin.getZ(), violation.firstBadPos().getZ()),
                Math.min(lastBadPos.getZ(), nearestTarget.getZ())) - SEARCH_PADDING_XZ;
        int maxZ = Math.max(Math.max(origin.getZ(), violation.firstBadPos().getZ()),
                Math.max(lastBadPos.getZ(), nearestTarget.getZ())) + SEARCH_PADDING_XZ;
        int minY = Math.min(Math.min(origin.getY(), violation.firstBadPos().getY()),
                Math.min(lastBadPos.getY(), nearestTarget.getY())) - SEARCH_PADDING_Y;
        int maxY = Math.max(Math.max(origin.getY(), violation.firstBadPos().getY()),
                Math.max(lastBadPos.getY(), nearestTarget.getY())) + SEARCH_PADDING_Y;

        PriorityQueue<SearchNode> open = new PriorityQueue<>(Comparator.comparingInt(SearchNode::cost));
        Map<BlockPos, Integer> dist = new HashMap<>();
        Map<BlockPos, BlockPos> parent = new HashMap<>();
        open.add(new SearchNode(origin, 0));
        dist.put(origin, 0);

        boolean touchedUnloaded = false;
        boolean hitBudget = false;
        int expanded = 0;
        BlockPos reached = null;

        while (!open.isEmpty()) {
            SearchNode cur = open.poll();
            if (cur.cost() > dist.getOrDefault(cur.pos(), Integer.MAX_VALUE)) continue;
            if (!cur.pos().equals(origin) && targets.contains(cur.pos())) {
                reached = cur.pos();
                break;
            }
            if (++expanded > MAX_SEARCH_NODES) {
                hitBudget = true;
                break;
            }
            BlockPos p = cur.pos();
            boolean curWater = grid.isWaterSurface(p);
            boolean curHeadClear = grid.isLoaded(p.above(2)) && !grid.hasLowWaterCeiling(p.above(2));

            // 4 cardinal directions
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                int dx = dir.getStepX();
                int dz = dir.getStepZ();
                BlockPos same = p.offset(dx, 0, dz);
                if (inBox(same, minX, maxX, minY, maxY, minZ, maxZ)) {
                    if (!grid.isLoaded(same)) {
                        touchedUnloaded = true;
                    } else if (grid.isAllowed(same)) {
                        boolean ok = curWater
                                ? grid.isOpenWaterSurface(same)
                                : (grid.isStandable(same) || grid.isOpenWaterSurface(same));
                        if (ok) relax(open, dist, parent, p, same, cur.cost() + 10);
                    }
                } else {
                    hitBudget = true;
                }

                // Step up 1 (water -> dry shore exit, or dry -> dry 1-block climb)
                BlockPos up = p.offset(dx, 1, dz);
                if (curHeadClear && inBox(up, minX, maxX, minY, maxY, minZ, maxZ)) {
                    if (!grid.isLoaded(up)) {
                        touchedUnloaded = true;
                    } else if (grid.isAllowed(up) && grid.isStandable(up)) {
                        relax(open, dist, parent, p, up, cur.cost() + 12);
                    }
                }

                // Step down 1 (dry -> water entry, or dry -> dry step down)
                if (!curWater) {
                    BlockPos down = p.offset(dx, -1, dz);
                    if (inBox(down, minX, maxX, minY, maxY, minZ, maxZ)) {
                        if (!grid.isLoaded(down)) {
                            touchedUnloaded = true;
                        } else if (grid.isAllowed(down)) {
                            boolean ok = grid.isOpenWaterSurface(down)
                                    || (grid.isStandable(down) && grid.isLoaded(down.above(2))
                                            && !grid.hasLowWaterCeiling(down.above(2)));
                            if (ok) relax(open, dist, parent, p, down, cur.cost() + 11);
                        }
                    }
                    // Step down 2 from dry bank directly into open surface water
                    BlockPos down2 = p.offset(dx, -2, dz);
                    if (inBox(down2, minX, maxX, minY, maxY, minZ, maxZ)) {
                        if (!grid.isLoaded(down2)) {
                            touchedUnloaded = true;
                        } else if (grid.isAllowed(down2) && grid.isOpenWaterSurface(down2)
                                && grid.isLoaded(same) && !grid.hasLowWaterCeiling(same)
                                && grid.isLoaded(same.above()) && !grid.hasLowWaterCeiling(same.above())) {
                            relax(open, dist, parent, p, down2, cur.cost() + 14);
                        }
                    }
                }
            }

            // 4 diagonal same-level steps (require both swept corners clear to prevent corner clipping)
            int[] signs = {-1, 1};
            for (int dx : signs) {
                for (int dz : signs) {
                    BlockPos diag = p.offset(dx, 0, dz);
                    if (!inBox(diag, minX, maxX, minY, maxY, minZ, maxZ)) continue;
                    BlockPos c1 = p.offset(dx, 0, 0);
                    BlockPos c2 = p.offset(0, 0, dz);
                    if (!grid.isLoaded(diag) || !grid.isLoaded(c1) || !grid.isLoaded(c2)) {
                        touchedUnloaded = true;
                        continue;
                    }
                    if (!grid.isAllowed(diag) || !grid.isAllowed(c1) || !grid.isAllowed(c2)) continue;
                    boolean ok = curWater
                            ? (grid.isOpenWaterSurface(diag) && grid.isOpenWaterSurface(c1) && grid.isOpenWaterSurface(c2))
                            : (grid.isStandable(diag) && grid.isStandable(c1) && grid.isStandable(c2));
                    if (ok) relax(open, dist, parent, p, diag, cur.cost() + 14);
                }
            }
        }

        if (reached == null) {
            return (!touchedUnloaded && !hitBudget) ? Plan.sealed() : Plan.unresolved();
        }

        // Reconstruct path from origin -> reached
        List<BlockPos> route = new ArrayList<>();
        for (BlockPos step = reached; step != null; step = parent.get(step)) {
            route.add(step);
        }
        java.util.Collections.reverse(route);

        BlockPos finalResumeRef = lastPathPos != null ? lastPathPos : reached;
        List<Point> waypoints = extractWaypoints(route, finalResumeRef, grid);
        if (waypoints.isEmpty()) {
            waypoints = List.of(new Point(reached.getX(), reached.getY(), reached.getZ()));
        }
        return Plan.bypass(waypoints);
    }

    private record SearchNode(BlockPos pos, int cost) { }

    private static void relax(PriorityQueue<SearchNode> open, Map<BlockPos, Integer> dist,
                              Map<BlockPos, BlockPos> parent, BlockPos from, BlockPos to, int cost) {
        if (cost < dist.getOrDefault(to, Integer.MAX_VALUE)) {
            BlockPos imm = to.immutable();
            dist.put(imm, cost);
            parent.put(imm, from);
            open.add(new SearchNode(imm, cost));
        }
    }

    // Extract minimal corner waypoints by greedy line-of-sight string-pulling on overhang-free corridors.
    static List<Point> extractWaypoints(List<BlockPos> route, BlockPos resumeTarget, Grid grid) {
        if (route == null || route.size() <= 1) return List.of();
        List<Point> waypoints = new ArrayList<>();
        int idx = 0;
        int last = route.size() - 1;
        while (idx < last) {
            int furthest = idx + 1;
            for (int probe = last; probe > idx + 1; probe--) {
                if (corridorClear(route.get(idx), route.get(probe), grid)) {
                    furthest = probe;
                    break;
                }
            }
            BlockPos wp = route.get(furthest);
            waypoints.add(new Point(wp.getX(), wp.getY(), wp.getZ()));
            idx = furthest;
            // Once a waypoint has a clean overhang-free line straight to the final destination,
            // stop adding lateral return waypoints and let Baritone resume the original goal.
            if (idx < last && resumeTarget != null && corridorClear(wp, resumeTarget, grid)) {
                break;
            }
        }
        return waypoints;
    }

    /**
     * Verifies that the straight horizontal corridor from {@code a} to {@code b} (expanded by
     * player half-width margin) never touches a low-overhang water cell or impassable barrier.
     */
    static boolean corridorClear(BlockPos a, BlockPos b, Grid grid) {
        double ax = a.getX() + 0.5;
        double az = a.getZ() + 0.5;
        double bx = b.getX() + 0.5;
        double bz = b.getZ() + 0.5;
        double dx = bx - ax;
        double dz = bz - az;
        int steps = Math.max(1, (int) Math.ceil(Math.hypot(dx, dz) * 3.0));
        int minY = Math.min(a.getY(), b.getY());
        int maxY = Math.max(a.getY(), b.getY());
        double[] offsets = {-HITBOX_MARGIN, HITBOX_MARGIN};
        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps;
            double x = ax + dx * t;
            double z = az + dz * t;
            int cx = (int) Math.floor(x);
            int cz = (int) Math.floor(z);
            // Center column must be passable at some Y in [minY, maxY]
            boolean centerPassable = false;
            for (int y = minY; y <= maxY; y++) {
                BlockPos cp = new BlockPos(cx, y, cz);
                if (!grid.isLoaded(cp)) return false;
                if (grid.isWaterSurface(cp) && (grid.hasLowWaterCeiling(cp.above(2)) || grid.hasLowWaterCeiling(cp.above()))) {
                    return false;
                }
                if (grid.isAllowed(cp) && (grid.isStandable(cp) || grid.isOpenWaterSurface(cp))) {
                    centerPassable = true;
                }
            }
            if (!centerPassable) return false;
            // Player hitbox corners must never clip a low-overhang water column
            for (double ox : offsets) {
                for (double oz : offsets) {
                    int hx = (int) Math.floor(x + ox);
                    int hz = (int) Math.floor(z + oz);
                    if (hx == cx && hz == cz) continue;
                    for (int y = minY; y <= maxY; y++) {
                        BlockPos hp = new BlockPos(hx, y, hz);
                        if (!grid.isLoaded(hp)) return false;
                        if (grid.isWaterSurface(hp)
                                && (grid.hasLowWaterCeiling(hp.above(2)) || grid.hasLowWaterCeiling(hp.above()))) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private static boolean inBox(BlockPos p, int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        return p.getX() >= minX && p.getX() <= maxX
                && p.getY() >= minY && p.getY() <= maxY
                && p.getZ() >= minZ && p.getZ() <= maxZ;
    }
}
