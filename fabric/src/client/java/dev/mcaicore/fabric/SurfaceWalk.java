package dev.mcaicore.fabric;

import dev.mcaicore.C4SegmentedRoute.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/** Order already-loaded surface waypoints, leaving pathfinding to Baritone. */
final class SurfaceWalk {
    // At most one stop per exploration leg. Failed destinations never count as visits.
    private final List<BlockPos> stops = new ArrayList<>();
    private double forwardX, forwardZ;

    private long coastUntil = -1;

    void clear() {
        stops.clear();
        coastUntil = -1;
    }

    void arrived(long tick) { coastUntil = tick + 3; }

    // The next frontier is known only after the resource scan. Let the previous
    // motion decay before publishing a sharp turn, without spending a route attempt.
    boolean brakeForTurn(long tick, double x, double z, double vx, double vz, BlockPos center) {
        if (tick > coastUntil) return false;
        double speed = Math.hypot(vx, vz);
        if (speed < .05) return false;
        double dx = center.getX() + .5 - x, dz = center.getZ() + .5 - z;
        return vx * dx + vz * dz < Math.cos(Math.toRadians(40)) * speed * Math.hypot(dx, dz);
    }

    void observe(BlockPos feet, float yaw) {
        if (stops.isEmpty()) {
            forwardX = -Math.sin(Math.toRadians(yaw));
            forwardZ = Math.cos(Math.toRadians(yaw));
        } else {
            var last = stops.getLast();
            double dx = feet.getX() - last.getX(), dz = feet.getZ() - last.getZ();
            double distance = Math.hypot(dx, dz);
            if (distance < 4) return;
            forwardX = dx / distance;
            forwardZ = dz / distance;
        }
        stops.add(feet.immutable());
    }

    // Treat forest canopy as surface travel (heightmap without leaves) while
    // keeping underground caves and water out of surface frontier scoring.
    static boolean onSurface(boolean underground, boolean inWater, boolean canSeeSky,
                             int feetY, int openSurfaceY) {
        return !underground && !inWater && (canSeeSky || feetY >= openSurfaceY - 2);
    }

    // Mark chunks physically traversed on dry surface during a survey leg so
    // hitting a shore or ring boundary does not reverse back through them.
    static boolean recordTraversedChunk(boolean underground, boolean onGround, boolean inWater,
                                        BlockPos feet, java.util.Set<ChunkPos> explored) {
        if (underground || !onGround || inWater || feet == null || explored == null) return false;
        return explored.add(new ChunkPos(
                SectionPos.blockToSectionCoord(feet.getX()),
                SectionPos.blockToSectionCoord(feet.getZ())));
    }

    // Prefer continuing forward into terrain far from prior stops (excluding the
    // current stop so a fresh lateral chunk is not double-penalized against a
    // reversal), while avoiding short micro-hops across an adjacent chunk border.
    double cost(BlockPos feet, BlockPos center) {
        return cost(feet, center, feet.getY(), feet.getY(), 0, 0);
    }

    // Score a candidate surface frontier by forward continuity, novelty against
    // prior stops, terrain elevation/ridge barrier, crossed explored chunks, and
    // enclosed interior pockets.
    double cost(BlockPos feet, BlockPos center, int targetSurfaceY, int midSurfaceY,
                int crossedExplored, int exploredNeighbors) {
        double dx = center.getX() - feet.getX(), dz = center.getZ() - feet.getZ();
        double distance = Math.hypot(dx, dz);
        double nearestPriorSq = Double.POSITIVE_INFINITY;
        for (var stop : stops) {
            double fx = stop.getX() - feet.getX(), fz = stop.getZ() - feet.getZ();
            if (fx * fx + fz * fz < 16) continue;
            double x = center.getX() - stop.getX(), z = center.getZ() - stop.getZ();
            nearestPriorSq = Math.min(nearestPriorSq, x * x + z * z);
        }
        double priorPenalty = Double.isFinite(nearestPriorSq)
                ? 1.2 * Math.max(0, 28 - Math.sqrt(nearestPriorSq)) : 0;
        double shortPenalty = 2.0 * Math.max(0, 14 - distance);
        double stridePenalty = 0.7 * Math.abs(distance - 20) + 1.4 * Math.max(0, distance - 24);
        double heading = (dx * forwardX + dz * forwardZ) / Math.max(1, distance);
        double headingPenalty = 10 * (1 - heading) + 14 * Math.max(0, -heading);
        int feetY = feet.getY();
        int verticalDelta = Math.abs(targetSurfaceY - feetY);
        int ridgeBarrier = Math.max(0, Math.max(
                midSurfaceY - Math.max(feetY, targetSurfaceY),
                Math.min(feetY, targetSurfaceY) - midSurfaceY));
        double terrainPenalty = 1.0 * Math.max(0, verticalDelta - 4)
                + 1.5 * Math.max(0, ridgeBarrier - 3);
        double crossingPenalty = 14.0 * Math.max(0, crossedExplored)
                + 6.0 * Math.max(0, exploredNeighbors - 2);
        return stridePenalty + shortPenalty + priorPenalty + headingPenalty
                + terrainPenalty + crossingPenalty;
    }

    // Count already-explored intermediate chunks along the straight chunk-grid
    // segment from 'from' to 'to' (excluding endpoints).
    static int crossedExploredChunks(ChunkPos from, ChunkPos to, java.util.Set<ChunkPos> explored) {
        if (from == null || to == null || explored == null || explored.isEmpty()) return 0;
        int dx = to.x() - from.x(), dz = to.z() - from.z();
        int steps = Math.max(Math.abs(dx), Math.abs(dz));
        if (steps <= 1) return 0;
        int crossed = 0;
        ChunkPos prev = from;
        for (int i = 1; i < steps; i++) {
            int cx = from.x() + Math.round((float) dx * i / steps);
            int cz = from.z() + Math.round((float) dz * i / steps);
            ChunkPos mid = new ChunkPos(cx, cz);
            if (!mid.equals(from) && !mid.equals(to) && !mid.equals(prev) && explored.contains(mid)) {
                crossed++;
            }
            prev = mid;
        }
        return crossed;
    }

    static int exploredCardinalNeighbors(ChunkPos chunk, java.util.Set<ChunkPos> explored) {
        if (chunk == null || explored == null || explored.isEmpty()) return 0;
        int count = 0;
        if (explored.contains(new ChunkPos(chunk.x() + 1, chunk.z()))) count++;
        if (explored.contains(new ChunkPos(chunk.x() - 1, chunk.z()))) count++;
        if (explored.contains(new ChunkPos(chunk.x(), chunk.z() + 1))) count++;
        if (explored.contains(new ChunkPos(chunk.x(), chunk.z() - 1))) count++;
        return count;
    }

    // Dry surface exploration should not target deep cliff undercuts or caves
    // far below the leaf-free surface heightmap.
    static boolean isSurfaceGoal(boolean surfaceSurvey, int cellY, int openSurfaceY) {
        return !surfaceSurvey || openSurfaceY - cellY <= 4;
    }

    // Abort an exploration leg that wraps far around a cliff/valley barrier
    // without closing on the survey chunk. Never applies to resource/pickup/HOME legs.
    static boolean excessiveSurveyDetour(double traveledXZ, double initialGoalDist, double remainingDist) {
        double limit = Math.min(72.0, Math.max(48.0, 1.9 * initialGoalDist));
        return remainingDist > 10.0 && traveledXZ > limit;
    }

    // Offer a second exact, dry stop in the same survey chunk. A step
    // down can carry the player over the first cell before touching ground.
    // Do not change any interaction, pickup or HOME predicate.
    static void addLandings(BlockPos feet, ChunkPos chunk, List<Point> goals, Predicate<Point> allowed) {
        int initial = goals.size();
        for (int i = 0; i < initial; i++) {
            var point = goals.get(i);
            if (point.y() >= feet.getY()) continue;
            int dx = point.x() - feet.getX(), dz = point.z() - feet.getZ();
            if (Math.abs(dx) == Math.abs(dz)) continue;
            int sx = Math.abs(dx) > Math.abs(dz) ? Integer.signum(dx) : 0;
            int sz = sx == 0 ? Integer.signum(dz) : 0;
            var beyond = point.offset(sx, 0, sz);
            if (!inside(chunk, beyond) || goals.contains(beyond)) continue;
            if (allowed.test(beyond)) {
                goals.add(beyond);
            } else {
                // A narrow lip at the foot of a descent leaves no stopping
                // distance. Offer the step above it if it is in the same chunk.
                var before = point.offset(-sx, 1, -sz);
                if (inside(chunk, before) && !goals.contains(before) && allowed.test(before)) goals.add(before);
            }
        }
    }
    private static boolean inside(ChunkPos chunk, Point p) {
        return SectionPos.blockToSectionCoord(p.x()) == chunk.x()
                && SectionPos.blockToSectionCoord(p.z()) == chunk.z();
    }
}
