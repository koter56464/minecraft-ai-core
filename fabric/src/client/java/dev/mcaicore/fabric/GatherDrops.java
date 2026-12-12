package dev.mcaicore.fabric;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** Step-local client evidence, never a server provenance proof. No actuator, token or entity survives here. */
final class GatherDrops {
    static final int SPAWN_GRACE = 8;
    static final class Pending {
        final BlockPos origin;
        final int preexisting;
        int attempts, excavations;
        long landingUntil, touchUntil;
        boolean excluded;
        Vec3 destination;

        Pending(BlockPos origin, int preexisting, long now) {
            this.origin = origin;
            this.preexisting = preexisting;
            landingUntil = now + 25;
        }
    }

    final Map<UUID, Pending> pendingDrops = new LinkedHashMap<>();
    private final Map<BlockPos, Long> attempts = new HashMap<>();
    private final Map<UUID, Integer> baseline = new HashMap<>();
    private final java.util.Set<UUID> taken = new java.util.HashSet<>();

    void clear() {
        attempts.clear();
        pendingDrops.clear();
        baseline.clear();
        taken.clear();
    }

    void mining(BlockPos block, long now) {
        attempts.values().removeIf(until -> until < now);
        attempts.put(block.immutable(), now + SPAWN_GRACE);
    }

    void beforeBreak(UUID id, int count) {
        if (!pendingDrops.containsKey(id)) baseline.put(id, count);
    }

    void observe(UUID id, Vec3 position, int count, long now, boolean spawned) {
        if (taken.contains(id) || pendingDrops.containsKey(id)) return;
        Integer prior = baseline.get(id);
        if (prior == null ? !spawned : count <= prior) return;
        BlockPos best = null;
        double distance = Double.POSITIVE_INFINITY;
        for (var entry : attempts.entrySet()) {
            if (now > entry.getValue() || now < entry.getValue() - SPAWN_GRACE) continue;
            var delta = position.subtract(Vec3.atCenterOf(entry.getKey()));
            if (delta.y < -2.5 || delta.y > 1.5 || delta.horizontalDistanceSqr() > 1.75 * 1.75) continue;
            if (delta.lengthSqr() < distance) {
                best = entry.getKey();
                distance = delta.lengthSqr();
            } else if (delta.lengthSqr() == distance) {
                best = null; // ambiguous
            }
        }
        if (best != null) pendingDrops.put(id, new Pending(best, prior == null ? 0 : prior, now));
    }

    record Receipt(BlockPos origin, int amount) {}

    Receipt take(UUID id, int count, int amount) {
        Pending link = pendingDrops.get(id);
        if (link == null || amount <= 0 || count <= 0) return null;
        // A pre-existing stack may absorb a fresh drop. Never credit the old units.
        int credited = Math.min(amount, count) - link.preexisting;
        if (amount >= count) {
            pendingDrops.remove(id);
            taken.add(id);
        }
        return credited > 0 ? new Receipt(link.origin, credited) : null;
    }
}
