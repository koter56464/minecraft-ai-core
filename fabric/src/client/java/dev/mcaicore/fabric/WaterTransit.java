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
    private double progressX, progressZ, trackedShoreX, trackedShoreZ;
    private long shoreProgressTick = -1;

    void clear() {
        entered = last = -1;
        loop = false;
        retry = 0;
        hasPrevAnchor = false;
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

    // Avoid walking the executor path until a shore extension can actually apply.
    boolean needsShoreCheck(long tick) {
        return entered >= 0 && last == tick && !loop && retry == 0
                && tick - entered >= 140 && tick - entered < MAX_SHORE_CROSSING_TICKS
                && tick - anchored < 20;
    }

    /**
     * Extends a breathing surface crossing past 140 ticks only while closing monotonically
     * on a verified dry shoreline ahead within {@link #MAX_REMAINING_SHORE_DIST} blocks,
     * immune to a single zero-velocity tick at the boundary but immediately rejecting
     * parallel wall-sliding, stalls, loops, or unbounded ocean swims.
     */
    boolean canFinishCrossing(long tick, double shoreX, double shoreZ) {
        if (!needsShoreCheck(tick)) return false;
        double dist = Math.hypot(shoreX - lastX, shoreZ - lastZ);
        if (!Double.isFinite(dist) || dist > MAX_REMAINING_SHORE_DIST) return false;
        boolean first = shoreProgressTick < entered;
        if (first || shoreX != trackedShoreX || shoreZ != trackedShoreZ) {
            // A replan can move the exit closer even when we are swimming away from it.
            if (!hasPrevAnchor || Math.hypot(shoreX - prevAnchorX, shoreZ - prevAnchorZ) - dist < 0.25)
                return false;
            trackedShoreX = shoreX;
            trackedShoreZ = shoreZ;
        }
        // Compare both positions against the same exit. Changing targets alone must
        // neither earn progress nor penalize a longer but productive approach.
        if (first || Math.hypot(shoreX - progressX, shoreZ - progressZ) - dist >= 0.5) {
            progressX = lastX;
            progressZ = lastZ;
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
        shoreProgressTick = -1;
        path.clear();
    }
}
