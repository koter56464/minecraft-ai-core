package dev.mcaicore.autonomy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Graph-theoretic loop-erased excursion trail from a fixed anchor ({@code HOME}).
 *
 * <p>Solves two coupled failure modes of naive append-only breadcrumb trails:
 * <ol>
 *   <li>Eliminates redundant cycle retracing during {@code returnHome} fallback.</li>
 *   <li>Eliminates gross overestimation of {@code returnDistance} in {@link MiningBudget}
 *       (such as the historical 272-block trail when standing 8.1 blocks from {@code HOME},
 *       or 180-block cave search loops at depth).</li>
 * </ol>
 */
public final class LoopErasedTrail {

    public record Waypoint(int x, int y, int z) {
        public long distSq(Waypoint other) {
            long dx = (long) x - other.x;
            long dy = (long) y - other.y;
            long dz = (long) z - other.z;
            return dx * dx + dy * dy + dz * dz;
        }

        public double dist(Waypoint other) {
            return Math.sqrt(distSq(other));
        }
    }

    private final long anchorResetRadiusSq;
    private final long loopEraseRadiusSq;
    private final long sampleStrideSq;
    private final int maxCapacity;
    private final List<Waypoint> waypoints = new ArrayList<>();

    public LoopErasedTrail(int anchorResetRadius, int loopEraseRadius, int sampleStride, int maxCapacity) {
        if (anchorResetRadius < 1 || loopEraseRadius < 1 || sampleStride < 1 || maxCapacity < 4) {
            throw new IllegalArgumentException("Invalid trail geometry parameters");
        }
        this.anchorResetRadiusSq = (long) anchorResetRadius * anchorResetRadius;
        this.loopEraseRadiusSq = (long) loopEraseRadius * loopEraseRadius;
        this.sampleStrideSq = (long) sampleStride * sampleStride;
        this.maxCapacity = maxCapacity;
    }

    public static LoopErasedTrail standardHomeTrail() {
        // Reset within 6 blocks of HOME; erase intermediate loops within 7 blocks; sample every 10 blocks.
        return new LoopErasedTrail(6, 7, 10, 256);
    }

    public void clear() {
        waypoints.clear();
    }

    public int size() {
        return waypoints.size();
    }

    public boolean isEmpty() {
        return waypoints.isEmpty();
    }

    public List<Waypoint> snapshot() {
        return Collections.unmodifiableList(new ArrayList<>(waypoints));
    }

    public Waypoint pollLast() {
        return waypoints.isEmpty() ? null : waypoints.removeLast();
    }

    public Waypoint peekLast() {
        return waypoints.isEmpty() ? null : waypoints.getLast();
    }

    /**
     * Observes a grounded, safe player position along an excursion from {@code anchor}.
     */
    public void observe(Waypoint anchor, Waypoint current) {
        Objects.requireNonNull(current, "current");
        if (anchor != null && current.distSq(anchor) <= anchorResetRadiusSq) {
            waypoints.clear();
            return;
        }
        // Check earliest matching waypoint to erase the maximal cycle [i+1 .. end].
        for (int i = 0; i < waypoints.size(); i++) {
            if (waypoints.get(i).distSq(current) <= loopEraseRadiusSq) {
                if (i + 1 < waypoints.size()) {
                    waypoints.subList(i + 1, waypoints.size()).clear();
                }
                return;
            }
        }
        if (waypoints.isEmpty()) {
            if (anchor == null || current.distSq(anchor) >= sampleStrideSq) {
                waypoints.add(current);
            }
            return;
        }
        if (waypoints.getLast().distSq(current) >= sampleStrideSq) {
            if (waypoints.size() >= maxCapacity) {
                waypoints.removeFirst();
            }
            waypoints.add(current);
        }
    }

    /**
     * Computes the loop-erased piecewise path length from {@code current} back to {@code anchor}.
     */
    public int estimateReturnDistance(Waypoint anchor, Waypoint current) {
        if (anchor == null || current == null) return 0;
        if (current.distSq(anchor) <= anchorResetRadiusSq) {
            return (int) Math.ceil(current.dist(anchor));
        }
        if (waypoints.isEmpty()) {
            return (int) Math.ceil(current.dist(anchor));
        }
        // Also shortcut directly to the earliest waypoint within loopEraseRadiusSq of current
        // even before observe() is called (read-only query invariant).
        int effectiveEnd = waypoints.size() - 1;
        for (int i = 0; i < waypoints.size(); i++) {
            if (waypoints.get(i).distSq(current) <= loopEraseRadiusSq) {
                effectiveEnd = i;
                break;
            }
        }
        double total = anchor.dist(waypoints.getFirst());
        for (int i = 1; i <= effectiveEnd; i++) {
            total += waypoints.get(i - 1).dist(waypoints.get(i));
        }
        total += waypoints.get(effectiveEnd).dist(current);
        return (int) Math.ceil(total);
    }
}
