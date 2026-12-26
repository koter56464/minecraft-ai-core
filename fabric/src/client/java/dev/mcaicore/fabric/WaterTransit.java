package dev.mcaicore.fabric;

/** One continuous observation per owned tick, even between Baritone requests. */
final class WaterTransit {
    private final MovementWindow path = new MovementWindow(180);
    private long entered = -1;
    private long last = -1;
    private long retry;
    private boolean loop;
    private double anchorX, anchorY, anchorZ;
    private long anchored;

    void clear() {
        entered = last = -1;
        loop = false;
        retry = 0;
        path.clear();
    }

    void sample(long tick, boolean wet, double x, double y, double z) {
        if (!wet || tick < last || tick - last > 1) clear();
        if (!wet || last == tick) return;
        last = tick;
        double dx = x - anchorX, dy = y - anchorY, dz = z - anchorZ;
        if (entered < 0 || dx * dx + dy * dy + dz * dz >= 1) {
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

    boolean needsShore(long tick) {
        if (entered < 0 || tick < retry || (!loop && tick - entered < 140 && tick - anchored < 45)) return false;
        retry = tick + 60;
        return true;
    }

    void handled() { loop = false; path.clear(); }
}
