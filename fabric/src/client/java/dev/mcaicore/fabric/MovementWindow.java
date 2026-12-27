package dev.mcaicore.fabric;

/** Sliding path length vs. straight-line progress, across short legs of one task. */
final class MovementWindow {
    private final double[] xs, ys, zs;

    MovementWindow() { this(120); }

    MovementWindow(int capacity) {
        xs = new double[capacity];
        ys = new double[capacity];
        zs = new double[capacity];
    }
    private int start, count;
    private long last;
    private double length;

    void clear() { start = count = 0; length = 0; }

    private double distance(int i, double x, double y, double z) {
        double dx = xs[i] - x, dy = ys[i] - y, dz = zs[i] - z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    boolean loop(long tick, double x, double y, double z) {
        if (count > 0 && tick == last) return false;
        if (tick < last || tick - last > 10) clear();
        last = tick;
        if (count > 0) {
            double step = distance((start + count - 1) % xs.length, x, y, z);
            if (step > 2) clear(); // position correction
            else length += step;
        }
        if (count == xs.length) {
            int next = (start + 1) % xs.length;
            length -= distance(start, xs[next], ys[next], zs[next]);
            start = next;
            count--;
        }
        int index = (start + count++) % xs.length;
        xs[index] = x;
        ys[index] = y;
        zs[index] = z;
        if (count < 45 || length < 8 || distance(start, x, y, z) > length * 0.21) return false;
        clear();
        return true;
    }
}
