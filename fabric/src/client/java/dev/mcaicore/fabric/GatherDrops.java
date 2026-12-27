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
    private static final int MAX_REPLACEMENTS = 2;
    static final class Pending {
        final BlockPos origin;
        int preexisting;
        int attempts, retargets, excavations;
        long landingUntil, touchUntil;
        // A rejected route start or a failure on a different drop cannot release this reservation.
        boolean abandonedUnsafe;
        private boolean lastLegCalcFailed;
        private int stoppedLegs;
        private long alignmentDeadline = -1;
        private boolean contactStepUsed;
        PickupTerrain.Shelf shelf;
        long shelfDeadline = -1;
        int shelfSteps;

        boolean canAlignForContact(long tick) {
            if (stoppedLegs != 1 || contactStepUsed || abandonedUnsafe || recoveryOutstanding()) return false;
            if (alignmentDeadline < 0) alignmentDeadline = tick + 16;
            return tick < alignmentDeadline;
        }

        void contactStepIssued(long tick) {
            contactStepUsed = true;
            settleUntil = tick + 6;
        }

        boolean canRetireWetApproach(boolean replaceable, boolean touching, boolean committedDescent) {
            // One physically stalled attempt plus independent continuous water evidence.
            // Never interrupt a committed exit or an item already in contact.
            return replaceable && !touching && !committedDescent && !abandonedUnsafe
                    && recoveryLanding == null && stalled && attempts > 0;
        }

        private boolean stalled;

        boolean blockedAfterStall(String reason, boolean committed) {
            return stalled && attempts > 0 && !committed && recoveryLanding == null
                    && !abandonedUnsafe && "NO_SAFE_GOAL".equals(reason);
        }

        boolean missedContactTwice(long tick) {
            return stoppedLegs >= 2 && tick >= settleUntil && recoveryLanding == null;
        }
        Vec3 destination;
        private BlockPos recoveryLanding;
        private long settleUntil;
        private long geometryDeadline = -1;

        // A missing contact cell can be a transient pose/replication issue.
        // One observation window per linked entity; retargeting cannot renew it.
        boolean reobserveGeometry(long tick) {
            if (geometryDeadline < 0) geometryDeadline = tick + SPAWN_GRACE;
            return tick < geometryDeadline;
        }


        boolean recoveryOutstanding() {
            return recoveryLanding != null;
        }

        void recoveringAt(BlockPos landing) {
            excavations++;
            recoveryLanding = landing.immutable();
        }

        // A flow-through leg ends at the cell boundary. Give vanilla motion and
        // replication a few ticks before spending another try on the changed route.
        boolean waitingForContact(BlockPos player, long tick) {
            if (player.equals(recoveryLanding)) {
                recoveryLanding = null;
                settleUntil = tick + 5;
                resetRouteFailures();
            }
            return tick < settleUntil;
        }

        Pending(BlockPos origin, int preexisting, long now) {
            this.origin = origin;
            this.preexisting = preexisting;
            landingUntil = now + 25;
        }

        boolean recordLocalFailure(String reason, long tick) {
            // Baritone can stop above its endpoint. Wait for residual movement and
            // the take packet, without refunding a retry or promoting it to a receipt.
            if ("STOPPED_WITHOUT_VERIFIED_ARRIVAL".equals(reason)) {
                stoppedLegs++;
                settleUntil = tick + 8;
            } else stoppedLegs = 0;
            lastLegCalcFailed = "CALC_FAILED".equals(reason);
            if (!lastLegCalcFailed && !"STOPPED_WITHOUT_VERIFIED_ARRIVAL".equals(reason)
                    && !"PLANNING_TIMEOUT".equals(reason) && !"STALLED".equals(reason)) return false;
            stalled = "STALLED".equals(reason);
            attempts++;
            return true;
        }

        boolean exhaustedLocalPath() {
            return attempts >= 2 && lastLegCalcFailed;
        }

        void resetRouteFailures() {
            stoppedLegs = 0;
            stalled = false;
            attempts = 0;
            lastLegCalcFailed = false;
        }
    }

    final Map<UUID, Pending> pendingDrops = new LinkedHashMap<>();

    // The failed pickup leg has released its route, but the drop still owns
    // this specific recovery landing until contact is checked or it is retired.
    boolean reservedForPickup(BlockPos landing) {
        if (landing == null) return false;
        for (Pending pending : pendingDrops.values()) {
            if (!pending.abandonedUnsafe && landing.equals(pending.recoveryLanding)) return true;
        }
        return false;
    }

    private final Map<BlockPos, Long> attempts = new HashMap<>();
    // Step-local, including across pauses. A lost item is neither a receipt nor permission
    // to mine every adjacent block into the same unreachable pocket.
    private final Map<BlockPos, BlockPos> unsafeDrops = new HashMap<>();
    private boolean failedSinceLastBreak;
    private int failedCollections;

    void abandon(Pending pending, BlockPos landing) {
        pending.abandonedUnsafe = true;
        // A whole batch can already be on the ground before the first failed pickup.
        // Count another failed collection only after an actual new cut, never per entity.
        if (unsafeDrops.putIfAbsent(pending.origin.immutable(), landing.immutable()) == null
                && !failedSinceLastBreak) {
            failedCollections++;
            failedSinceLastBreak = true;
        }
    }

    // Give up only the route. Keep the UUID link for an eventual genuine
    // take and charge the existing per-batch replacement allowance.
    boolean retireChasedLogs(BlockPos feet, Predicate<BlockPos> crossesChase,
                             java.util.function.BooleanSupplier hasLocalTree) {
        if (hasUnsafeDrops() || pendingDrops.isEmpty()) return false;
        boolean threatened = false;
        for (var link : pendingDrops.values()) {
            if (link.recoveryOutstanding() || link.preexisting > 0
                    || PickupTerrain.horizontalDistanceSq(feet, link.origin) < 16 * 16) return false;
            threatened |= crossesChase.test(link.origin);
        }
        if (!threatened || !hasLocalTree.getAsBoolean()) return false;
        for (var link : pendingDrops.values()) abandon(link, link.origin);
        return true;
    }

    boolean hasUnsafeDrops() {
        return !unsafeDrops.isEmpty();
    }

    boolean replacementsExhausted() {
        return failedCollections > MAX_REPLACEMENTS;
    }

    boolean nearUnsafeDrop(BlockPos candidate) {
        if (unsafeDrops.isEmpty()) return false;
        for (var rejected : unsafeDrops.entrySet()) {
            if (samePocket(candidate, rejected.getKey()) || samePocket(candidate, rejected.getValue())) return true;
        }
        return false;
    }

    private static boolean samePocket(BlockPos a, BlockPos b) {
        // The +/-1 horizontal contact neighbourhoods in PickupTerrain can overlap.
        return Math.abs(a.getX() - b.getX()) <= 2 && Math.abs(a.getZ() - b.getZ()) <= 2
                && Math.abs(a.getY() - b.getY()) <= 2;
    }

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
        unsafeDrops.clear();
        failedSinceLastBreak = false;
        failedCollections = 0;
        pendingDrops.clear();
        baseline.clear();
        taken.clear();
        clearInterval();
    }

    void mining(BlockPos block, long now) {
        attempts.values().removeIf(until -> until < now);
        attempts.put(block.immutable(), now + SPAWN_GRACE);
        failedSinceLastBreak = false;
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
        if (receipt != null && amount > count && link.preexisting == 0 && !link.abandonedUnsafe) {
            excess.add(new Excess(receipt, stack.copy(), bounds, amount - count));
        }
        return receipt;
    }

    Receipt reconcileMerge(int uncredited, Predicate<BlockPos> broken) {
        try {
            if (excess.isEmpty() || uncredited != excess.stream().mapToInt(Excess::amount).sum()) return null;
            // Accept only complete, disjoint groups. Never choose a subset by matching sums.
            Map<UUID, Integer> matched = new LinkedHashMap<>();
            for (var extra : excess) {
                if (!broken.test(extra.primary.origin)) return null;
                int total = 0;
                var area = extra.bounds.inflate(.5, 0, .5);
                var origins = new java.util.HashSet<BlockPos>();
                origins.add(extra.primary.origin);
                for (var entry : removed.entrySet()) {
                    var id = entry.getKey();
                    var other = entry.getValue();
                    if (taken.contains(id) || !area.intersects(other.bounds)
                            || !ItemEntity.areMergable(extra.stack, other.stack)) continue;
                    var link = pendingDrops.get(id);
                    if (link == null || link.abandonedUnsafe || link.preexisting != 0
                            || !origins.add(link.origin) || !broken.test(link.origin)
                            || matched.put(id, other.stack.getCount()) != null) return null;
                    total += other.stack.getCount();
                }
                if (total != extra.amount) return null;
            }
            var origin = pendingDrops.get(matched.keySet().iterator().next()).origin;
            matched.forEach((id, count) -> take(id, count, count));
            return new Receipt(origin, uncredited);
        } finally {
            clearInterval();
        }
    }

    Receipt take(UUID id, int count, int amount) {
        Pending link = pendingDrops.get(id);
        if (link == null || amount <= 0 || count <= 0) return null;
        // A pre-existing stack may absorb a fresh drop. Never credit the old units.
        int units = Math.min(amount, count);
        int foreign = Math.min(link.preexisting, units);
        link.preexisting -= foreign;
        int credited = units - foreign;
        if (amount >= count) {
            pendingDrops.remove(id);
            taken.add(id);
        }
        return credited > 0 ? new Receipt(link.origin, credited) : null;
    }
}
