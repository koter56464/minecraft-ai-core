package dev.mcaicore.autonomy;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;

/**
 * Bounded memory of failed gather-target approaches.
 *
 * <p>A single router failure does not prove permanent unreachability. Entries remain deferred while
 * no new evidence exists, preventing repeated blind trips to the same unreachable target after a
 * short cooldown expires or after shifting a few blocks inside the same enclosed space. Retries
 * are allowed immediately when geometry along the approach changes, a new usable tool becomes
 * available, a previously forbidden block becomes permitted, or the player reaches a genuinely new
 * 3D approach angle or closer vertical band with untried approach cells.
 */
public final class ApproachAttemptMemory {
    public static final int DEFAULT_CAPACITY = 256;
    public static final int MAX_REMEMBERED_STANCES = 16;
    /** Maximum cos(theta) between old and new 3D vectors from target to player (~60 degrees). */
    public static final double NEW_SIDE_MAX_COS = 0.5;
    /** Minimum vertical advance (blocks) toward a target to count as a new approach band. */
    public static final int NEW_VERTICAL_BAND_DELTA = 4;

    public record Cell(int x, int y, int z) {
        public long horizontalDistSq(Cell other) {
            long dx = (long) x - other.x;
            long dz = (long) z - other.z;
            return dx * dx + dz * dz;
        }
    }

    public enum RetryReason {
        NONE,
        GEOMETRY_CHANGED,
        CAPABILITY_CHANGED,
        PERMISSION_CHANGED,
        NEW_APPROACH_SIDE
    }

    private static final class Entry {
        Cell origin;
        long revision;
        int tools;
        boolean forbidden;
        int attempts;
        long lastFailTick;
        final Set<Cell> triedApproaches = new HashSet<>();
    }

    private final int capacity;
    private final LinkedHashMap<Cell, Entry> entries = new LinkedHashMap<>();
    private int evictions;

    public ApproachAttemptMemory() {
        this(DEFAULT_CAPACITY);
    }

    public ApproachAttemptMemory(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be > 0");
        this.capacity = capacity;
    }

    public void recordFailure(
            Cell target,
            Cell origin,
            long revision,
            int tools,
            boolean forbidden,
            Set<Cell> triedApproaches,
            long tick) {
        if (target == null || origin == null) return;
        Entry entry = entries.remove(target);
        if (entry == null) {
            if (entries.size() >= capacity) {
                entries.pollFirstEntry();
                evictions++;
            }
            entry = new Entry();
        }
        entry.origin = origin;
        entry.revision = revision;
        entry.tools = tools;
        entry.forbidden = forbidden;
        entry.attempts++;
        entry.lastFailTick = tick;
        if (triedApproaches != null) {
            for (Cell stance : triedApproaches) {
                if (entry.triedApproaches.size() >= MAX_REMEMBERED_STANCES) break;
                if (stance != null) entry.triedApproaches.add(stance);
            }
        }
        entries.put(target, entry);
    }

    public boolean contains(Cell target) {
        return target != null && entries.containsKey(target);
    }

    public int attempts(Cell target) {
        Entry entry = target == null ? null : entries.get(target);
        return entry == null ? 0 : entry.attempts;
    }

    public void remove(Cell target) {
        if (target != null) entries.remove(target);
    }

    public void clear() {
        entries.clear();
        evictions = 0;
    }

    public int size() {
        return entries.size();
    }

    public int evictions() {
        return evictions;
    }

    /**
     * Evaluates whether a previously deferred target has genuinely new evidence justifying a retry.
     *
     * <p>For {@code forbidden} targets, only permission changes (or geometry/tool changes when
     * now permitted) permit a retry. For route failures, moving laterally on a flat platform far
     * above/below the target produces a small 3D angle and does not trigger a pointless retry.
     */
    public RetryReason evaluateRetry(
            Cell target,
            Cell playerPos,
            long currentRevisionFromOldOrigin,
            int currentTools,
            boolean permittedNow,
            Set<Cell> availableApproaches,
            long tick) {
        if (target == null || playerPos == null) return RetryReason.NONE;
        Entry entry = entries.get(target);
        if (entry == null) return RetryReason.NONE;
        if (entry.forbidden) {
            if (!permittedNow) return RetryReason.NONE;
            return RetryReason.PERMISSION_CHANGED;
        }
        if (!permittedNow) return RetryReason.NONE;
        if ((currentTools & ~entry.tools) != 0) {
            return RetryReason.CAPABILITY_CHANGED;
        }
        if (currentRevisionFromOldOrigin != entry.revision) {
            return RetryReason.GEOMETRY_CHANGED;
        }
        if (isMeaningfullyNewSide(target, entry.origin, playerPos)) {
            if (availableApproaches == null || availableApproaches.isEmpty()) {
                return RetryReason.NEW_APPROACH_SIDE;
            }
            for (Cell stance : availableApproaches) {
                if (!entry.triedApproaches.contains(stance)) {
                    return RetryReason.NEW_APPROACH_SIDE;
                }
            }
        }
        return RetryReason.NONE;
    }

    /**
     * True if {@code playerPos} is meaningfully closer vertically toward {@code target} or at a
     * sufficiently different 3D direction (~>= 60 deg) around {@code target} compared to
     * {@code oldOrigin}. Walking across a high platform 80 blocks above an underground target does
     * not qualify because the 3D angle remains narrow and vertical gap does not shrink.
     */
    public static boolean isMeaningfullyNewSide(Cell target, Cell oldOrigin, Cell playerPos) {
        int oldDistY = Math.abs(oldOrigin.y() - target.y());
        int newDistY = Math.abs(playerPos.y() - target.y());
        if (oldDistY - newDistY >= NEW_VERTICAL_BAND_DELTA) {
            return true;
        }
        double ox = oldOrigin.x() - target.x();
        double oy = oldOrigin.y() - target.y();
        double oz = oldOrigin.z() - target.z();
        double nx = playerPos.x() - target.x();
        double ny = playerPos.y() - target.y();
        double nz = playerPos.z() - target.z();
        double oLen = Math.sqrt(ox * ox + oy * oy + oz * oz);
        double nLen = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (oLen < 1e-6 || nLen < 1e-6) return false;
        double cos = (ox * nx + oy * ny + oz * nz) / (oLen * nLen);
        return cos <= NEW_SIDE_MAX_COS;
    }

    /**
     * Returns true when {@code candidate} lies inside the same local cluster as a recent
     * non-forbidden failed target evaluated from the same elevation band and side. Used strictly
     * as a soft ranking penalty — never as a hard exclusion — so distinct reachable clusters are
     * tried before neighboring logs of the same blocked trunk.
     */
    public boolean isNearFailedCluster(
            Cell candidate, Cell playerPos, int radiusXZ, int radiusY) {
        if (candidate == null || playerPos == null) return false;
        for (var e : entries.entrySet()) {
            Entry entry = e.getValue();
            if (entry.forbidden) continue;
            Cell failed = e.getKey();
            if (Math.abs(candidate.x() - failed.x()) <= radiusXZ
                    && Math.abs(candidate.z() - failed.z()) <= radiusXZ
                    && Math.abs(candidate.y() - failed.y()) <= radiusY
                    && !isMeaningfullyNewSide(failed, entry.origin, playerPos)) {
                return true;
            }
        }
        return false;
    }
}
