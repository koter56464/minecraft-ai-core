package dev.mcaicore.fabric;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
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

    // A server can merge and pay out a stack before broadcasting its larger size.
    // Pair only events from the same observation interval. No live entities are retained.
    private record Removed(ItemStack stack, AABB bounds) {}
    private record Excess(Receipt primary, ItemStack stack, AABB bounds, int amount) {}
    private final Map<UUID, Removed> removed = new HashMap<>();
    private final List<Excess> excess = new ArrayList<>();

    void clearInterval() {
        removed.clear();
        excess.clear();
    }

    void clear() {
        attempts.clear();
        pendingDrops.clear();
        baseline.clear();
        taken.clear();
        clearInterval();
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

    void removed(UUID id, ItemStack stack, AABB bounds) {
        if (!stack.isEmpty() && !taken.contains(id)) removed.put(id, new Removed(stack.copy(), bounds));
    }

    Receipt take(UUID id, ItemStack stack, AABB bounds, int amount) {
        int count = stack.getCount();
        var link = pendingDrops.get(id);
        var receipt = take(id, count, amount);
        if (receipt != null && amount > count && link.preexisting == 0 && !link.excluded) {
            excess.add(new Excess(receipt, stack.copy(), bounds, amount - count));
        }
        return receipt;
    }

    Receipt reconcileMerge(int uncredited, Predicate<BlockPos> broken) {
        try {
            if (excess.size() != 1) return null;
            var extra = excess.getFirst();
            if (uncredited != extra.amount || !broken.test(extra.primary.origin)) return null;
            UUID candidate = null;
            // Same search box as vanilla ItemEntity.mergeWithNeighbours.
            var area = extra.bounds.inflate(.5, 0, .5);
            for (var entry : removed.entrySet()) {
                var other = entry.getValue();
                if (taken.contains(entry.getKey()) || other.stack.getCount() != extra.amount
                        || !area.intersects(other.bounds)
                        || !ItemEntity.areMergable(extra.stack, other.stack)) continue;
                if (candidate != null) return null; // ambiguous
                candidate = entry.getKey();
            }
            if (candidate == null) return null;
            var link = pendingDrops.get(candidate);
            if (link == null || link.excluded || link.preexisting != 0 || link.origin.equals(extra.primary.origin)
                    || !broken.test(link.origin)) return null;
            return take(candidate, extra.amount, extra.amount);
        } finally {
            clearInterval();
        }
    }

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
