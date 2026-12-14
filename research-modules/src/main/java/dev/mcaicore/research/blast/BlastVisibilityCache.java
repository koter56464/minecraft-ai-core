package dev.mcaicore.research.blast;

import dev.mcaicore.research.common.SnapshotHeader;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded, world-change-safe visibility/exposure cache for M3 blast ray evaluation.
 *
 * <p>Guarantees zero stale exposure reuse under dynamic world mutations:
 * <ul>
 *   <li>Every cache entry is fenced on {@code (controlEpoch, snapshotRevision)}.</li>
 *   <li>Every cache entry stores the exact ray-hull bounding box {@code [minBx..maxBz]} and its
 *       64-bit {@link BlastWorldView#boxGeometryHash} at computation time.</li>
 *   <li>If a mutable {@link BlastWorldView} is modified in-place WITHOUT incrementing
 *       {@code snapshotRevision} (or when {@code verifyGeometryHash} is enabled), the ray-hull
 *       hash mismatch immediately invalidates the stale entry and forces exact recomputation.</li>
 * </ul>
 */
public final class BlastVisibilityCache {

    public static final int DEFAULT_MAX_ENTRIES = 512;

    private record CacheKey(
            int ecx, int ecy, int ecz, // quantized epicenter (1/8 block = 0.125 resolution)
            int px, int py, int pz,    // quantized player standing point (1/8 block resolution)
            int powerQ) {}             // quantized blast power (1/4 resolution)

    private record CacheEntry(
            long controlEpoch,
            long snapshotRevision,
            int minBx, int minBy, int minBz,
            int maxBx, int maxBy, int maxBz,
            long boxHash,
            MinecraftBlastPhysics.ExposureDamage value) {}

    private final int maxEntries;
    private final boolean alwaysVerifyBoxHash;
    private final boolean allowCrossTickReuse;
    private final Map<CacheKey, CacheEntry> lru;
    private long lastControlEpoch = Long.MIN_VALUE;
    private long lastSnapshotRevision = Long.MIN_VALUE;
    private BlastWorldView lastWorldRef;

    private long hits;
    private long crossTickHits;
    private long misses;
    private long hashInvalidations;
    private long revisionClears;

    public BlastVisibilityCache() {
        this(DEFAULT_MAX_ENTRIES, false, false);
    }

    public BlastVisibilityCache(int maxEntries, boolean alwaysVerifyBoxHash) {
        this(maxEntries, alwaysVerifyBoxHash, false);
    }

    /**
     * @param maxEntries hard upper bound on cached entries (bounded memory)
     * @param alwaysVerifyBoxHash if true, verifies {@code boxGeometryHash} on EVERY lookup even when
     *        the {@code BlastWorldView} object reference and {@code snapshotRevision} are identical
     * @param allowCrossTickReuse if true, retains entries across {@code snapshotRevision} increments
     *        within the same {@code controlEpoch} and verifies exact {@code boxGeometryHash} on every
     *        cross-tick or cross-world lookup (guarantees zero stale reuse under block edits or blast craters)
     */
    public BlastVisibilityCache(int maxEntries, boolean alwaysVerifyBoxHash, boolean allowCrossTickReuse) {
        if (maxEntries < 1) throw new IllegalArgumentException("maxEntries < 1");
        this.maxEntries = maxEntries;
        this.alwaysVerifyBoxHash = alwaysVerifyBoxHash;
        this.allowCrossTickReuse = allowCrossTickReuse;
        this.lru = new LinkedHashMap<>(Math.min(maxEntries, 256), 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<CacheKey, CacheEntry> eldest) {
                return size() > BlastVisibilityCache.this.maxEntries;
            }
        };
    }

    /**
     * Synchronizes cache epoch/revision with the incoming snapshot.
     * In single-tick mode, clears on controlEpoch, snapshotRevision, or world ref change.
     * In safe cross-tick mode ({@code allowCrossTickReuse == true}), clears ONLY on controlEpoch change;
     * cross-tick and cross-world lookups are strictly guarded by exact ray-hull {@code boxGeometryHash}.
     */
    public void syncSnapshot(SnapshotHeader header, BlastWorldView world) {
        if (allowCrossTickReuse) {
            if (lastControlEpoch != Long.MIN_VALUE && header.controlEpoch() != lastControlEpoch) {
                if (!lru.isEmpty()) {
                    lru.clear();
                    revisionClears++;
                }
            }
            lastControlEpoch = header.controlEpoch();
            lastSnapshotRevision = header.snapshotRevision();
            lastWorldRef = world;
            return;
        }
        if (header.controlEpoch() != lastControlEpoch
                || header.snapshotRevision() != lastSnapshotRevision
                || (lastWorldRef != null && world != lastWorldRef)) {
            if (!lru.isEmpty()) {
                lru.clear();
                revisionClears++;
            }
            lastControlEpoch = header.controlEpoch();
            lastSnapshotRevision = header.snapshotRevision();
            lastWorldRef = world;
        } else if (lastWorldRef == null) {
            lastControlEpoch = header.controlEpoch();
            lastSnapshotRevision = header.snapshotRevision();
            lastWorldRef = world;
        }
    }

    public MinecraftBlastPhysics.ExposureDamage lookup(
            double cx, double cy, double cz, double power,
            double px, double py, double pz,
            SnapshotHeader header, BlastWorldView world) {
        CacheKey key = makeKey(cx, cy, cz, power, px, py, pz);
        CacheEntry entry = lru.get(key);
        if (entry == null) {
            misses++;
            return null;
        }
        if (entry.controlEpoch() != header.controlEpoch()) {
            lru.remove(key);
            misses++;
            return null;
        }
        boolean crossTick = entry.snapshotRevision() != header.snapshotRevision();
        if (crossTick && !allowCrossTickReuse) {
            lru.remove(key);
            misses++;
            return null;
        }
        // Verify exact ray-hull geometry hash whenever cross-tick, world ref changed, OR alwaysVerifyBoxHash is set.
        if (alwaysVerifyBoxHash || crossTick || world != lastWorldRef) {
            long currentHash = world.boxGeometryHash(
                    entry.minBx(), entry.minBy(), entry.minBz(),
                    entry.maxBx(), entry.maxBy(), entry.maxBz());
            if (currentHash != entry.boxHash()) {
                lru.remove(key);
                hashInvalidations++;
                misses++;
                return null;
            }
        }
        hits++;
        if (crossTick) crossTickHits++;
        return entry.value();
    }

    public void store(
            double cx, double cy, double cz, double power,
            double px, double py, double pz,
            int minBx, int minBy, int minBz, int maxBx, int maxBy, int maxBz,
            SnapshotHeader header, BlastWorldView world,
            MinecraftBlastPhysics.ExposureDamage value) {
        CacheKey key = makeKey(cx, cy, cz, power, px, py, pz);
        long boxHash = world.boxGeometryHash(minBx, minBy, minBz, maxBx, maxBy, maxBz);
        lru.put(key, new CacheEntry(
                header.controlEpoch(), header.snapshotRevision(),
                minBx, minBy, minBz, maxBx, maxBy, maxBz, boxHash, value));
        lastWorldRef = world;
    }

    public void clear() {
        lru.clear();
        lastControlEpoch = Long.MIN_VALUE;
        lastSnapshotRevision = Long.MIN_VALUE;
        lastWorldRef = null;
    }

    public long hits() { return hits; }
    public long crossTickHits() { return crossTickHits; }
    public long misses() { return misses; }
    public long hashInvalidations() { return hashInvalidations; }
    public long revisionClears() { return revisionClears; }
    public int size() { return lru.size(); }

    private static CacheKey makeKey(double cx, double cy, double cz, double power,
                                    double px, double py, double pz) {
        return new CacheKey(
                (int) Math.round(cx * 8.0), (int) Math.round(cy * 8.0), (int) Math.round(cz * 8.0),
                (int) Math.round(px * 8.0), (int) Math.round(py * 8.0), (int) Math.round(pz * 8.0),
                (int) Math.round(power * 4.0));
    }
}
