package dev.mcaicore.fabric;

/** Sliding path length vs. straight-line progress, across short legs of one task. */
final class MovementWindow {
    private static final int SIZE = 120;
    private final double[] xs = new double[SIZE], ys = new double[SIZE], zs = new double[SIZE];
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
            double step = distance((start + count - 1) % SIZE, x, y, z);
            if (step > 2) clear(); // position correction
            else length += step;
        }
        if (count == SIZE) {
            int next = (start + 1) % SIZE;
            length -= distance(start, xs[next], ys[next], zs[next]);
            start = next;
            count--;
        }
        int index = (start + count++) % SIZE;
        xs[index] = x;
        ys[index] = y;
        zs[index] = z;
        if (count < 45 || length < 8 || distance(start, x, y, z) > length * 0.21) return false;
        clear();
        return true;
    }
}
