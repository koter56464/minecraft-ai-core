package dev.mcaicore.fabric;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** A bounded reachability proof for nutrition accounting, never a movement executor. */
final class ReturnShortcut {
    private record Node(BlockPos cell, double length, double score) {}

    static int distance(BlockPos home, BlockPos player, List<BlockPos> reverse, int original,
                        Predicate<BlockPos> safe, Predicate<BlockPos> clear, long deadline) {
        BlockPos at = player;
        double suffix = 0;
        for (int i = 0; i <= reverse.size(); i++) {
            if (suffix >= original || System.nanoTime() >= deadline) return original;
            if (Math.abs(home.getY() - at.getY()) <= 6 && at.distSqr(home) <= 32*32 && safe.test(at)) {
                var seen = new HashSet<BlockPos>();
                var frontier = new PriorityQueue<Node>(Comparator.comparingDouble(Node::score));
                frontier.add(new Node(at, suffix, suffix));
                seen.add(at);
                while (!frontier.isEmpty() && seen.size() <= 384) {
                    if (System.nanoTime() >= deadline) return original;
                    Node n = frontier.remove();
                    if (n.cell.equals(home)) return Math.min(original, (int)Math.ceil(n.length));
                    for (var dir : Direction.Plane.HORIZONTAL) {
                        var next = n.cell.relative(dir);
                        for (int dy = -1; dy <= 1; dy++) {
                            var p = next.above(dy);
                            if (seen.contains(p) || p.distSqr(home) > 40*40 || !safe.test(p)) continue;
                            if (dy != 0 && !clear.test((dy > 0 ? n.cell : p).above(2))) continue;
                            seen.add(p);
                            double length = n.length + (dy == 0 ? 1 : Math.sqrt(2));
                            frontier.add(new Node(p, length, length + 1.5 * Math.sqrt(p.distSqr(home))));
                        }
                    }
                }
                return original;
            }
            if (i < reverse.size()) {
                var next = reverse.get(i);
                suffix += Math.sqrt(at.distSqr(next));
                at = next;
            }
        }
        return original;
    }
}
