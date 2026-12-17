package dev.mcaicore.fabric;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Predicate;

/** Cheap estimates over the current loaded scan only. Each finalist still needs a live policy check. */
final class OreApproach {
    private record Rated(BlockPos pos, double cost) {}
    private final PriorityQueue<Rated> best = new PriorityQueue<>(Comparator.comparingDouble(Rated::cost).reversed());
    private final Iterator<BlockPos> remaining;
    private final BlockPos start;
    private final Set<BlockPos> hints;
    private final int demand;

    OreApproach(BlockPos start, Set<BlockPos> hints, int demand) {
        this.start = start;
        this.hints = hints;
        this.remaining = hints.iterator();
        this.demand = demand;
    }

    boolean advance(Predicate<BlockPos> eligible, Predicate<BlockPos> dropRisk, long deadline) {
        for (int n = 0; remaining.hasNext() && n < 256; n++) {
            var p = remaining.next();
            if (eligible.test(p)) {
                double cost = estimate(start, p, hints, demand);
                // Probe terrain only for competitive hints. A lost drop can require a second
                // approach. A ledge is still viable when no better candidate is loaded.
                if ((best.size() < 24 || best.element().cost > cost) && dropRisk.test(p)) cost += 48;
                if (best.size() < 24 || best.element().cost > cost) {
                    if (best.size() == 24) best.remove();
                    best.add(new Rated(p, cost));
                }
            }
            if ((n & 7) == 7 && System.nanoTime() >= deadline) break;
        }
        return !remaining.hasNext();
    }

    List<BlockPos> ranked() {
        return best.stream().sorted(Comparator.comparingDouble(Rated::cost)).map(Rated::pos).toList();
    }

    static double estimate(BlockPos start, BlockPos p, Set<BlockPos> hints, int demand) {
        int depth = Math.abs(start.getY() - p.getY());
        int across = start.distManhattan(p) - depth;
        // A diagonal stair advances both vertically and horizontally. Beyond its run,
        // lateral tunnelling costs two cuts per block. A second vein needs a new approach.
        int missing = Math.clamp(demand - 1, 0, 3);
        if (missing > 0) {
            for (var face : Direction.values()) if (hints.contains(p.relative(face)) && --missing == 0) break;
        }
        // Cap the allowance for another vein at the cost of 18 blocks of lateral cuts.
        int nextApproach = Math.clamp(depth, 14, 36);
        return 3 * depth + 2 * Math.max(0, across - depth) + .25 * across + nextApproach * missing;
    }

    static boolean preferCut(BlockPos player, Collection<BlockPos> exposed, int failures) {
        for (var pos : exposed) {
            if (Math.abs(player.getY() - pos.getY()) <= 8 && player.distSqr(pos) <= (failures < 2 ? 900 : 64))
                return false;
        }
        return true;
    }

    // When the target is still well below us, don't cut a new uphill tunnel
    // around a cavity. Backtracking along verified steps remains available.
    static boolean productiveStep(BlockPos player, BlockPos landing, BlockPos focus) {
        return landing.getY() <= player.getY() || player.getY() - focus.getY() <= 6;
    }

    static boolean skirtingCavity(BlockPos player, BlockPos focus, Iterable<BlockPos> newestFirst) {
        if (player.getY() - focus.getY() < 8) return false;
        int n = 0;
        for (BlockPos prior : newestFirst) {
            if (prior.getY() != player.getY()) return false;
            if (++n == 4) return true;
        }
        return false;
    }

    static double landingCost(BlockPos player, BlockPos landing, BlockPos focus, BlockPos previous) {
        int dy = Math.abs(focus.getY() - landing.getY());
        int horizontal = landing.distManhattan(focus) - dy;
        double cost = 2.5 * dy + horizontal;
        if (previous != null && dy > horizontal + 4 && horizontal <= 6
                && (player.getX() - previous.getX() != landing.getX() - player.getX()
                || player.getZ() - previous.getZ() != landing.getZ() - player.getZ())) {
            cost += 2.25;
        }
        return cost;
    }
}
