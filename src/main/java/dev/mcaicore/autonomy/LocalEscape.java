package dev.mcaicore.autonomy;

import dev.mcaicore.autonomy.HostileThreatPolicy.HostileObservation;
import dev.mcaicore.autonomy.HostileThreatPolicy.Snapshot;

/** Short, level walking corridors only. Baritone owns general navigation. */
public final class LocalEscape {
    public interface Terrain {
        boolean canWalk(double x, double y, double z);
        boolean screened(HostileObservation mob, double x, double y, double z);
        /** Returns the resulting floor Y for a half-block step from curY (flat, +1 step-up, or -1 step-down), or NaN if impassable. */
        default double stepY(double x, double curY, double z) {
            return canWalk(x, curY, z) ? curY : Double.NaN;
        }
    }

    public record Lane(double dx, double dz, int steps, int travelTicks, double score) {
        public boolean timeForPath(int budget) {
            return travelTicks + 5 < budget;
        }
    }

    private LocalEscape() { }

    // Half-block samples keep adjacent footprint checks overlapping. Limit each probe to eight rays.
    public static Lane choose(Snapshot threats, Terrain terrain, double x, double y, double z) {
        return choose(threats, terrain, x, y, z, false);
    }

    /** Short fallback for contact when pathfinding has no verified exit. */
    public static Lane disengage(Snapshot threats, Terrain terrain, double x, double y, double z) {
        if (threats.crowded() || threats.observations().stream().noneMatch(m -> m.hasLineOfSight()
                && !m.creeper() && m.distanceSq() <= 36)) return null;
        return choose(threats, terrain, x, y, z, true);
    }

    private static Lane choose(Snapshot threats, Terrain terrain, double x, double y, double z, boolean contact) {
        Lane best = null;
        for (int i = 0; i < 8; i++) {
            double dx = Math.sin(i * Math.PI / 4), dz = Math.cos(i * Math.PI / 4);
            double score = 0;
            int clearAt = Integer.MAX_VALUE;
            int steps = 0;
            double py = y;
            for (int step = 1; step <= (contact ? 8 : 28); step++) {
                double px = x + dx * step / 2, pz = z + dz * step / 2;
                double ny = terrain.stepY(px, py, pz);
                if (!Double.isFinite(ny)) break;
                py = ny;
                double gain = Double.POSITIVE_INFINITY;
                boolean outside = true;
                for (var mob : threats.observations()) {
                    double distance = mob.distanceTo(px, py, pz);
                    if (contact && mob.hasLineOfSight() && mob.distanceSq() <= 36) {
                        gain = Math.min(gain, distance - Math.sqrt(mob.distanceSq()));
                    } else if (mob.urgent() || (mob.creeper() && mob.hasLineOfSight()
                            && mob.distanceSq() <= HostileThreatPolicy.CREEPER_PROXIMITY_RADIUS_SQ)) {
                        gain = Math.min(gain, distance - Math.sqrt(mob.distanceSq()));
                        outside &= distance > mob.blastRadius() + 0.5;
                    } else if (distance < Math.min(3.5, Math.sqrt(mob.distanceSq()))) {
                        gain = -1;
                    }
                }
                if (gain < -0.05) break;
                if (outside && clearAt == Integer.MAX_VALUE) clearAt = step;
                if (step == 2 || step == 5) {
                    // Cover is a preference, never proof that a blast is harmless.
                    for (var mob : threats.observations()) {
                        if (mob.urgent() && terrain.screened(mob, px, py, pz)) score += 2;
                    }
                }
                if (step <= 6) score += gain;
                steps = step;
            }
            if (steps < 2 || (contact && score < .2)) continue;
            int travel = clearAt == Integer.MAX_VALUE ? 1000 : 2 + (int) Math.ceil(clearAt * 0.5 / 0.18);
            score += Math.min(steps, 14) * 0.1 + (clearAt <= steps ? 4 : 0);
            if (best == null || score > best.score()) best = new Lane(dx, dz, steps, travel, score);
        }
        return best;
    }
}
