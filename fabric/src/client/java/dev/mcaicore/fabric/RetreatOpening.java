package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.HostileThreatPolicy;
import dev.mcaicore.autonomy.HostileThreatPolicy.Snapshot;
import java.util.Comparator;
import java.util.HashSet;
import java.util.PriorityQueue;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** Bounded search for an alternative anchor, never an input or path executor. */
final class RetreatOpening {
    private RetreatOpening() {}

    static long cooldown(boolean unsafe, boolean badStep, boolean stalled) {
        if (badStep) return stalled ? 180 : 90;
        return unsafe ? (stalled ? 100 : 40) : 120;
    }

    static boolean preserveEscape(float health, double damage) {
        return health <= HostileThreatPolicy.LOW_HEALTH_SENSITIVITY || damage < 2;
    }

    private record Candidate(BlockPos cell, int depth, double score) {}

    static BlockPos find(BlockPos origin, Snapshot threats, Predicate<BlockPos> firstAllowed,
                         BiPredicate<BlockPos, BlockPos> walkable, Predicate<BlockPos> verified) {
        return search(origin, threats, firstAllowed, walkable, verified, false);
    }

    /** In a dead end, look for a higher shelf around a bend. This can only
     * propose an anchor. Baritone's actual next edge is still vetoed live. */
    static BlockPos uphill(BlockPos origin, Snapshot threats, Predicate<BlockPos> firstAllowed,
                           BiPredicate<BlockPos, BlockPos> walkable, Predicate<BlockPos> verified) {
        int visible = 0;
        for (var m : threats.observations()) {
            if (m.creeper() || HostileThreatPolicy.isRangedHostile(m.entityType())) return null;
            if (m.hasLineOfSight() && m.distanceSq() <= 49) visible++;
        }
        if (visible < 2) return null;
        return search(origin, threats, firstAllowed, walkable, verified, true);
    }

    private static BlockPos search(BlockPos origin, Snapshot threats, Predicate<BlockPos> firstAllowed,
                                   BiPredicate<BlockPos, BlockPos> walkable, Predicate<BlockPos> verified,
                                   boolean uphill) {
        if (threats.crowded() || threats.observations().isEmpty()) return null;
        for (var m : threats.observations()) if (m.urgent()) return null;
        var seen = new HashSet<BlockPos>();
        var frontier = new PriorityQueue<>(Comparator.comparingDouble(Candidate::score).reversed()
                .thenComparingLong(c -> c.cell.asLong()));
        frontier.add(new Candidate(origin, 0, 0));
        seen.add(origin);
        int checks = 0;
        for (int expanded = 0; expanded < (uphill ? 36 : 20) && !frontier.isEmpty(); expanded++) {
            var current = frontier.remove();
            var pos = current.cell;
            if (current.depth >= 4 && (!uphill || pos.getY() > origin.getY())
                    && threats.safeDestination(pos.getX() + .5, pos.getY(), pos.getZ() + .5)) {
                if (verified.test(pos)) return pos;
                if (++checks >= 4) return null;
            }
            if (current.depth >= (uphill ? 20 : 12)) continue;
            for (var dir : Direction.Plane.HORIZONTAL) {
                var column = pos.relative(dir);
                for (int dy : HEIGHTS) {
                    var next = column.above(dy);
                    if (seen.contains(next)) break;
                    if (current.depth == 0 && !firstAllowed.test(next)) continue;
                    if (uphill && next.getY() < origin.getY()) continue;
                    boolean onShelf = uphill && current.depth > 0 && next.getY() > origin.getY();
                    double gain = clearance(threats, next, onShelf);
                    if (gain < 0 || !walkable.test(pos, next)) continue;
                    seen.add(next);
                    frontier.add(new Candidate(next, current.depth + 1,
                            gain - .16 * current.depth
                                    + (uphill ? 1.4 : -.25) * Math.abs(next.getY() - origin.getY())));
                    break;
                }
            }
        }
        return null;
    }

    private static final int[] HEIGHTS = {0, 1, -1};

    private static double clearance(Snapshot threats, BlockPos next, boolean onShelf) {
        double nearest = Double.POSITIVE_INFINITY;
        for (var m : threats.observations()) {
            double distance = m.distanceTo(next.getX() + .5, next.getY(), next.getZ() + .5);
            // The first step must open space. Further along a higher shelf
            // we may pass above the pack only outside every melee envelope.
            if (onShelf) {
                if (distance * distance <= HostileThreatPolicy.MELEE_CLOSE_RADIUS_SQ) return -1;
            } else if (distance + .05 < Math.min(5, Math.sqrt(m.distanceSq()))) return -1;
            nearest = Math.min(nearest, distance);
        }
        return nearest;
    }
}
