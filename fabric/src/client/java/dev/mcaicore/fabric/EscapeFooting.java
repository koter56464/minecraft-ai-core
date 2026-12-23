package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.HostileThreatPolicy.HostileObservation;
import dev.mcaicore.autonomy.LocalEscape;
import dev.mcaicore.autonomy.HostileThreatPolicy.Snapshot;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;

/** Dry one-block transitions for an emergency sidestep; never a general path executor. */
final class EscapeFooting implements LocalEscape.Terrain {
    private final Predicate<BlockPos> supported;
    private final Predicate<BlockPos> clear;
    private final int startY;

    EscapeFooting(int startY, Predicate<BlockPos> supported, Predicate<BlockPos> clear) {
        this.startY = startY;
        this.supported = supported;
        this.clear = clear;
    }

    @Override public boolean canWalk(double x, double y, double z) {
        return stepY(x, y, z) == y;
    }

    @Override public boolean screened(HostileObservation mob, double x, double y, double z) {
        return false;
    }

    @Override public double stepY(double x, double y, double z) {
        // The footprint may straddle a riser. Every corner must still
        // have a dry floor and clearance for the highest part of the body.
        int last = (int)Math.floor(y);
        int high = last - 1, low = last + 1;
        for (int i = 0; i < 4; i++) {
            var p = BlockPos.containing(x + ((i & 1) == 0 ? -.31 : .31), last,
                    z + ((i & 2) == 0 ? -.31 : .31));
            int h;
            if (supported.test(p)) h = last;
            else if (supported.test(p.above())) h = last + 1;
            else if (supported.test(p.below())) h = last - 1;
            else return Double.NaN;
            if (Math.abs(h - startY) > 1 || h < last && !clear.test(p.above())) return Double.NaN;
            high = Math.max(high, h);
            low = Math.min(low, h);
            if (high - low > 1) return Double.NaN;
        }
        if (high > last || high != low) {
            for (int i = 0; i < 4; i++) {
                if (!clear.test(BlockPos.containing(x + ((i & 1) == 0 ? -.31 : .31), high + 1,
                        z + ((i & 2) == 0 ? -.31 : .31)))) return Double.NaN;
            }
        }
        return high;
    }

    // When the long lanes all run into a wall, try a short ascent onto
    // level footing. Only cardinal steps with a full dry landing qualify.
    LocalEscape.Lane rise(double x, double y, double z, Snapshot threats) {
        if (threats.crowded() || threats.observations().isEmpty()) return null;
        for (var m : threats.observations()) if (m.creeper()) return null;
        LocalEscape.Lane best = null;
        for (int i = 0; i < 4; i++) {
            int dx = i == 0 ? 1 : i == 1 ? -1 : 0;
            int dz = i == 2 ? 1 : i == 3 ? -1 : 0;
            double gain = threats.openingGain(x, z, x + dx * 1.5, z + dz * 1.5);
            if (gain < .15 || best != null && gain <= best.score()) continue;
            if (!landing(x, y, z, dx, dz)) continue;
            best = new LocalEscape.Lane(dx, dz, 4, 12, gain);
        }
        return best;
    }

    private boolean landing(double x, double y, double z, int dx, int dz) {
        // At a wall, the player's actual .6-wide footprint can be flush
        // with the next block. Apply padding only after leaving the wall.
        for (int i = 0; i < 4; i++) {
            var launch = BlockPos.containing(x + ((i & 1) == 0 ? -.299999 : .299999), y,
                    z + ((i & 2) == 0 ? -.299999 : .299999));
            if ((!supported.test(launch) && !supported.test(launch.below()))
                    || !clear.test(launch.above()) || !clear.test(launch.above(2))) return false;
        }
        double floor = y;
        for (int i = 1; i <= 8; i++) {
            double px = x + dx * i * .25, pz = z + dz * i * .25;
            floor = stepY(px, floor, pz);
            if (!Double.isFinite(floor) || floor < y || i >= 4 && floor != y + 1) return false;
            if (i >= 6) {
                for (int c = 0; c < 4; c++) {
                    if (!supported.test(BlockPos.containing(px + ((c & 1) == 0 ? -.31 : .31), y + 1,
                            pz + ((c & 2) == 0 ? -.31 : .31)))) return false;
                }
            }
        }
        return true;
    }

    boolean brakingRoom(double x, double y, double z, LocalEscape.Lane lane) {
        if (lane == null || lane.steps() < 5 || !canWalk(x, y, z)) return false;
        double floor = y;
        boolean uphill = false;
        for (int i = 1; i <= 10; i++) {
            floor = stepY(x + i * .25 * lane.dx(), floor, z + i * .25 * lane.dz());
            if (!Double.isFinite(floor)) return false;
            uphill |= floor > y;
        }
        // Jumping into a low ceiling can strand the player against the riser.
        if (uphill) {
            for (int i = 0; i < 4; i++) {
                if (!clear.test(BlockPos.containing(x + ((i & 1) == 0 ? -.31 : .31), y + 2,
                        z + ((i & 2) == 0 ? -.31 : .31)))) return false;
            }
        }
        return true;
    }
}
