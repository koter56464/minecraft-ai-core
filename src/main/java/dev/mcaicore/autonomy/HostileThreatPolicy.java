package dev.mcaicore.autonomy;

import java.util.List;

/**
 * Pure Java 21 client-observable hostile mob threat assessor (Paper-compatible).
 *
 * <p>Paper servers do not sync mob AI targets or Brain memory to clients. This policy evaluates
 * strictly client-synced signals: Creeper ignition/swell state, close-range proximity, line of sight,
 * and player health.
 */
public final class HostileThreatPolicy {
    public static final double CREEPER_IGNITED_RADIUS_SQ = 36.0; // 6.0 blocks
    public static final double CREEPER_PROXIMITY_RADIUS_SQ = 20.25; // 4.5 blocks
    public static final double MELEE_CLOSE_RADIUS_SQ = 12.25; // 3.5 blocks
    public static final double LOW_HEALTH_HOSTILE_RADIUS_SQ = 36.0; // 6.0 blocks
    public static final double RANGED_RADIUS_SQ = 121.0;
    public static final float LOW_HEALTH_SENSITIVITY = 12.0f;

    public static boolean isRangedHostile(String entityId) {
        if (entityId == null) return false;
        return switch (entityId) {
            case "minecraft:skeleton", "minecraft:stray", "minecraft:bogged",
                    "minecraft:pillager", "minecraft:blaze" -> true;
            default -> false;
        };
    }

    public record HostileObservation(
            String entityType,
            double distanceSq,
            boolean creeper,
            boolean creeperIgnitedOrSwelling,
            boolean hasLineOfSight, int entityId, double x, double y, double z,
            boolean charged, int fuseBudget) {
        public HostileObservation(String type, double distanceSq, boolean creeper,
                                  boolean swelling, boolean visible) {
            this(type, distanceSq, creeper, swelling, visible, -1, 0, 0, 0, false, 0);
        }

        public double blastRadius() { return charged ? 12 : 6; }

        public boolean urgent() {
            return creeper && creeperIgnitedOrSwelling && distanceSq <= blastRadius() * blastRadius();
        }

        public double distanceTo(double px, double py, double pz) {
            double dx = x - px, dy = y - py, dz = z - pz;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
    }

    /** Extend an existing contact only for that visible pursuer, never for a new distant mob. */
    public record Pursuit(int id, long until, boolean visible, boolean advancing) {
        public static final Pursuit NONE = new Pursuit(-1, Long.MIN_VALUE, false, false);
        public static final double RELEASE_SQ = 22 * 22;

        public boolean active(long tick) { return visible && tick <= until; }

        public Pursuit update(Snapshot before, Snapshot current, double x, double z) {
            if (current.crowded()) return NONE;
            HostileObservation closest = null, tracked = null;
            for (var mob : current.observations()) {
                if (!mob.hasLineOfSight() || mob.creeper() || mob.entityId() < 0
                        || isRangedHostile(mob.entityType())) continue;
                if (mob.distanceSq() <= MELEE_CLOSE_RADIUS_SQ
                        && (closest == null || mob.distanceSq() < closest.distanceSq())) closest = mob;
                if (mob.entityId() == id && mob.distanceSq() <= RELEASE_SQ) tracked = mob;
            }
            if (closest != null) {
                return new Pursuit(closest.entityId(), current.tick() + 20, true,
                        closing(before, current, closest, x, z));
            }
            if (id < 0 || current.tick() > until + 40) return NONE;
            // Keep identity only through a short occlusion. No hidden target, aim or movement.
            if (tracked == null) return new Pursuit(id, until, false, false);
            if (closing(before, current, tracked, x, z))
                return new Pursuit(id, current.tick() + 20, true, true);
            return new Pursuit(id, until, true, false);
        }

        private static boolean closing(Snapshot before, Snapshot current, HostileObservation mob, double x, double z) {
            if (before.tick() != current.tick() - 1) return false;
            for (var old : before.observations()) {
                if (old.entityId() != mob.entityId() || !old.hasLineOfSight()) continue;
                double dx = mob.x() - old.x(), dz = mob.z() - old.z();
                double approach = dx * (x - old.x()) + dz * (z - old.z());
                return Math.hypot(dx, dz) < 1 && approach > .025 * Math.hypot(x - old.x(), z - old.z());
            }
            return false;
        }
    }

    /** One client tick. Never retain live Entity objects or infer a server fuse from first sight. */
    public record Snapshot(long tick, List<HostileObservation> observations) {
        public Snapshot { observations = List.copyOf(observations); }

        public static final int CAPACITY = 32;
        public boolean crowded() { return observations.size() > CAPACITY; }

        public ThreatVerdict assess(float health) {
            return crowded() ? new ThreatVerdict(true, "HOSTILE_SCAN_LIMIT", 0) : evaluate(health, observations);
        }

        public int escapeBudget() {
            return observations.stream().filter(HostileObservation::urgent)
                    .mapToInt(HostileObservation::fuseBudget).min().orElse(Integer.MAX_VALUE);
        }

        /** Minimum horizontal clearance gain over the first two blocks, before pathfinding. */
        public double openingGain(double x, double z, double tx, double tz) {
            double length = Math.hypot(tx - x, tz - z);
            if (length < .5) return -2;
            double scale = Math.min(1, 2 / length);
            double result = 2;
            for (var m : observations) {
                if (!m.hasLineOfSight() && !m.urgent()) continue;
                double before = Math.hypot(x - m.x(), z - m.z());
                double after = Math.hypot(x + (tx - x) * scale - m.x(), z + (tz - z) * scale - m.z());
                result = Math.min(result, after - before);
            }
            return result;
        }

        public boolean safeDestination(double x, double y, double z) {
            if (crowded()) return false;
            for (var mob : observations) {
                double clearance = mob.creeper() ? Math.max(9, mob.blastRadius() + 1)
                        : isRangedHostile(mob.entityType()) ? Math.sqrt(RANGED_RADIUS_SQ) : 9;
                if (mob.distanceTo(x, y, z) <= clearance) return false;
            }
            return true;
        }
    }

    // A newly tracked lit creeper may already be at the end of its server fuse.
    // Only an observed transition earns a nominal budget, reduced for lag and swelling.
    public static int fuseBudget(HostileObservation previous, float swelling) {
        if (previous == null || !previous.creeper() || !Float.isFinite(swelling)
                || swelling < 0 || swelling >= 1) return 0;
        int remaining = previous.creeperIgnitedOrSwelling() ? previous.fuseBudget() - 1 : 24;
        return Math.max(0, Math.min(remaining, (int) ((1 - swelling) * 28) - 5));
    }

    public record ThreatVerdict(boolean imminentThreat, String reason, double closestDistanceSq) {
        public static final ThreatVerdict SAFE = new ThreatVerdict(false, "NONE", Double.POSITIVE_INFINITY);
    }

    private HostileThreatPolicy() { }

    public static ThreatVerdict evaluate(float health, List<HostileObservation> hostiles) {
        if (hostiles == null || hostiles.isEmpty()) return ThreatVerdict.SAFE;
        double closest = Double.POSITIVE_INFINITY;
        boolean creeperDanger = false;
        boolean meleeDanger = false;
        boolean rangedDanger = false;

        for (HostileObservation h : hostiles) {
            if (h == null || h.distanceSq() < 0) continue;
            closest = Math.min(closest, h.distanceSq());
            if (h.creeper()) {
                if (h.urgent()
                        || (h.hasLineOfSight() && h.distanceSq() <= CREEPER_PROXIMITY_RADIUS_SQ)) {
                    creeperDanger = true;
                }
            } else if (h.hasLineOfSight()) {
                if (isRangedHostile(h.entityType()) && h.distanceSq() <= RANGED_RADIUS_SQ) rangedDanger = true;
                if (h.distanceSq() <= MELEE_CLOSE_RADIUS_SQ
                        || (health <= LOW_HEALTH_SENSITIVITY && h.distanceSq() <= LOW_HEALTH_HOSTILE_RADIUS_SQ)) {
                    meleeDanger = true;
                }
            }
        }
        if (creeperDanger) return new ThreatVerdict(true, "CREEPER_IMMINENT", closest);
        if (meleeDanger) return new ThreatVerdict(true, "HOSTILE_PROXIMITY", closest);
        if (rangedDanger) return new ThreatVerdict(true, "RANGED_EXPOSURE", closest);
        return new ThreatVerdict(false, "NONE", closest);
    }
}
