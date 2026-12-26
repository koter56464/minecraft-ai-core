package dev.mcaicore.fabric;

/** One continuous observation per owned tick, even between Baritone requests. */
final class WaterTransit {
    static final double MAX_REMAINING_SHORE_DIST = 14.0;
    static final int MAX_SHORE_CROSSING_TICKS = 320;
    static final int SHORE_PROGRESS_WINDOW = 25;

    private final MovementWindow path = new MovementWindow(180);
    private long entered = -1;
    private long last = -1;
    private long retry;
    private boolean loop;
    private double anchorX, anchorY, anchorZ;
    private double prevAnchorX, prevAnchorZ;
    private boolean hasPrevAnchor;
    private double lastX, lastZ;
    private long anchored;
    private double bestShoreDist = Double.POSITIVE_INFINITY;
    private long shoreProgressTick = -1;

    void clear() {
        entered = last = -1;
        loop = false;
        retry = 0;
        hasPrevAnchor = false;
        bestShoreDist = Double.POSITIVE_INFINITY;
        shoreProgressTick = -1;
        path.clear();
    }

    void sample(long tick, boolean wet, double x, double y, double z) {
        if (!wet || tick < last || tick - last > 1) clear();
        if (!wet || last == tick) return;
        last = tick;
        lastX = x;
        lastZ = z;
        double dx = x - anchorX, dy = y - anchorY, dz = z - anchorZ;
        if (entered < 0 || dx * dx + dy * dy + dz * dz >= 1) {
            if (entered >= 0) {
                prevAnchorX = anchorX;
                prevAnchorZ = anchorZ;
                hasPrevAnchor = true;
            }
            anchorX = x;
            anchorY = y;
            anchorZ = z;
            anchored = tick;
        }
        if (entered < 0) entered = tick;
        loop |= path.loop(tick, x, y, z);
    }

    boolean looped() { return loop; }

    // Give an owned surface route at most four more seconds to finish.
    // Require recent movement, even before the normal 45-tick stall limit.
    boolean canFinishCrossing(long tick) {
        return entered >= 0 && last == tick && !loop && retry == 0
                && tick - entered >= 140 && tick - entered < 220 && tick - anchored < 20;
    }

    /**
     * Extends a breathing surface crossing past 140 ticks only while closing monotonically
     * on a verified dry shoreline ahead within {@link #MAX_REMAINING_SHORE_DIST} blocks,
     * immune to a single zero-velocity tick at the boundary but immediately rejecting
     * parallel wall-sliding, stalls, loops, or unbounded ocean swims.
     */
    boolean canFinishCrossing(long tick, double shoreX, double shoreZ) {
        if (entered < 0 || last != tick || loop || retry != 0
                || tick - entered < 140 || tick - entered >= MAX_SHORE_CROSSING_TICKS
                || tick - anchored >= 20) {
            return false;
        }
        double dist = Math.hypot(shoreX - lastX, shoreZ - lastZ);
        if (!Double.isFinite(dist) || dist > MAX_REMAINING_SHORE_DIST) return false;
        if (shoreProgressTick < entered) {
            // Require that movement since the previous 1-block anchor actually closed on shore
            // (rejects wall-sliding parallel to shore immediately at t=140 without waiting 25t).
            if (!hasPrevAnchor) return false;
            double prevDist = Math.hypot(shoreX - prevAnchorX, shoreZ - prevAnchorZ);
            if (prevDist - dist < 0.25) return false;
            bestShoreDist = dist;
            shoreProgressTick = tick;
            return true;
        }
        if (dist + 0.5 <= bestShoreDist) {
            bestShoreDist = dist;
            shoreProgressTick = tick;
        }
        return tick - shoreProgressTick < SHORE_PROGRESS_WINDOW;
    }

    boolean needsShore(long tick) {
        if (entered < 0 || tick < retry || (!loop && tick - entered < 140 && tick - anchored < 45)) return false;
        retry = tick + 60;
        return true;
    }

    void handled() {
        loop = false;
        bestShoreDist = Double.POSITIVE_INFINITY;
        shoreProgressTick = -1;
        path.clear();
    }
}
