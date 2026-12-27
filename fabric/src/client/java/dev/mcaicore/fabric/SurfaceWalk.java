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
                ? 1.5 * Math.max(0, 32 - Math.sqrt(nearestPriorSq)) : 0;
        double shortPenalty = 2.0 * Math.max(0, 14 - distance);
        double stridePenalty = 0.6 * Math.abs(distance - 22);
        double heading = (dx * forwardX + dz * forwardZ) / Math.max(1, distance);
        double headingPenalty = 10 * (1 - heading) + 14 * Math.max(0, -heading);
        return stridePenalty + shortPenalty + priorPenalty + headingPenalty;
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
