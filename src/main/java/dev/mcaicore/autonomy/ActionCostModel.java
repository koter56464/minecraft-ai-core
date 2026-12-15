package dev.mcaicore.autonomy;

import dev.mcaicore.autonomy.DecisionDiagnostics.CostBreakdown;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure domain expected-cost target ranking, hysteresis, and decaying TTL failure cooldowns.
 *
 * <p>Minimizes expected total execution cost in equivalent client ticks:
 * {@code E[Cost] = (travel + interact + loot + returnCost + risk) / max(pSuccess, 0.05) - clusterBonus}.
 * Designed for fast O(1) per-candidate Stage-1 scoring on the client thread before delegating
 * Top-K path optimality to Baritone's single A* search.
 */
public final class ActionCostModel {
    /** Approximate sprint horizontal speed in blocks/tick (~5.6 blocks/sec). */
    public static final double SPRINT_BLOCKS_PER_TICK = 0.28;
    /** Approximate walk horizontal speed in blocks/tick (~4.3 blocks/sec). */
    public static final double WALK_BLOCKS_PER_TICK = 0.215;

    /** Switching hysteresis: require candidate to be at least 35% + 8 ticks cheaper. */
    public static final double HYSTERESIS_RATIO = 0.65;
    public static final double HYSTERESIS_MARGIN_TICKS = 8.0;

    private ActionCostModel() {}

    /**
     * Evaluates expected cost (in client ticks) to mine and collect a candidate block.
     */
    public static CostBreakdown evaluateBlock(
            double horizDist,
            int dy,
            boolean inImmediateReach,
            boolean obstacleOnDirectLine,
            double breakTicks,
            boolean sameClusterOrTrunk,
            boolean lowerTrunkBonus,
            boolean dropBelowLedge,
            double riskPenalty,
            double pSuccess) {
        double travel;
        if (inImmediateReach) {
            travel = 0.0;
        } else {
            double baseMove = horizDist / WALK_BLOCKS_PER_TICK;
            double vert = dy > 0 ? dy * 6.5 : (-dy) * 3.5;
            if (Math.abs(dy) > 3) vert += (Math.abs(dy) - 3) * 8.0;
            double obstacle = obstacleOnDirectLine ? 22.0 : 0.0;
            travel = baseMove + vert + obstacle;
        }
        double interact = Math.max(1.0, breakTicks);
        double loot = inImmediateReach ? 2.0 : 6.0;
        double returnCost = dropBelowLedge ? 18.0 : 0.0;
        double risk = Math.max(0.0, riskPenalty);
        double p = Math.clamp(pSuccess, 0.05, 1.0);
        double clusterBonus = 0.0;
        if (inImmediateReach) clusterBonus += 14.0;
        if (sameClusterOrTrunk) clusterBonus += 18.0;
        if (lowerTrunkBonus) clusterBonus += 4.0;
        double total = Math.max(1.0, (travel + interact + loot + returnCost + risk) / p - clusterBonus);
        return new CostBreakdown(travel, interact, loot, returnCost, risk, p, clusterBonus, total);
    }

    /**
     * Evaluates expected cost per unit of cooked nutrition (lower is better) to hunt a food mob.
     */
    public static CostBreakdown evaluateMob(
            double horizDist,
            int dy,
            boolean obstacleOnDirectLine,
            double mobHealth,
            double weaponDamage,
            int cookedNutrition,
            double riskPenalty,
            double pSuccess) {
        double baseMove = Math.max(0.0, horizDist - 2.5) / SPRINT_BLOCKS_PER_TICK;
        double vert = dy > 0 ? dy * 6.0 : (-dy) * 3.0;
        if (Math.abs(dy) > 3) vert += (Math.abs(dy) - 3) * 10.0;
        double obstacle = obstacleOnDirectLine ? 28.0 : 0.0;
        double travel = baseMove + vert + obstacle;

        double dmg = Math.max(1.0, weaponDamage);
        int hits = Math.max(1, (int) Math.ceil(mobHealth / dmg));
        // Each subsequent hit costs ~13 ticks of recharge + slight chase.
        double interact = hits == 1 ? 4.0 : 4.0 + (hits - 1) * 15.0;
        double loot = 20.0; // Vanilla 20t death animation + pickup
        double risk = Math.max(0.0, riskPenalty);
        double p = Math.clamp(pSuccess, 0.05, 1.0);
        double rawCost = (travel + interact + loot + risk) / p;
        // Normalize by nutrition value relative to baseline cow/pig (8) so higher-yield mobs
        // are preferred when close, without letting a far cow beat an adjacent sheep/chicken.
        double nutritionScale = 8.0 / Math.max(1.0, cookedNutrition);
        double total = Math.max(1.0, rawCost * nutritionScale);
        return new CostBreakdown(travel, interact, loot, 0.0, risk, p, 0.0, total);
    }

    /**
     * Evaluates expected cost to pick up a dropped item, accounting for descent/return and value.
     */
    public static CostBreakdown evaluateDrop(
            double horizDist,
            int dy,
            boolean touching,
            boolean requiresDescent,
            boolean requiresScaffoldReturn,
            boolean highValueItem,
            double riskPenalty,
            double pSuccess) {
        double travel = touching ? 0.0 : horizDist / SPRINT_BLOCKS_PER_TICK + Math.abs(dy) * 4.0;
        double returnCost = requiresScaffoldReturn ? 24.0 : (requiresDescent ? 10.0 : 0.0);
        double risk = Math.max(0.0, riskPenalty);
        double p = Math.clamp(pSuccess, 0.05, 1.0);
        double priorityBonus = highValueItem ? 30.0 : 0.0;
        double total = Math.max(0.5, (travel + 2.0 + returnCost + risk) / p - priorityBonus);
        return new CostBreakdown(travel, 0.0, 2.0, returnCost, risk, p, priorityBonus, total);
    }

    /** Hysteresis decision: switch locked target only when alternative is substantially cheaper. */
    public static boolean shouldSwitchTarget(double currentCost, double candidateCost) {
        if (!Double.isFinite(currentCost)) return Double.isFinite(candidateCost);
        if (!Double.isFinite(candidateCost)) return false;
        return candidateCost < currentCost * HYSTERESIS_RATIO - HYSTERESIS_MARGIN_TICKS;
    }

    /**
     * Decaying TTL cooldown map replacing permanent {@code HashSet} blacklists.
     *
     * <p>Failures apply exponential backoff ({@code 80t -> 240t -> 600t}) and reduce
     * {@link #successProbability(Object, long)}. If an entity moves significantly away from
     * its last failed position (e.g., steps out of a puddle), its cooldown can be cleared early.
     */
    public static final class FailureCooldownMap<K> {
        private static final long BASE_COOLDOWN_TICKS = 80L;
        private static final long MAX_COOLDOWN_TICKS = 600L;

        private static final class Entry {
            int failures;
            long cooldownUntil;
            long lastFailTick;
            double failX, failY, failZ;
            boolean hasPos;

            boolean expired(long tick) {
                return tick - lastFailTick > MAX_COOLDOWN_TICKS * 2;
            }
        }

        private final LinkedHashMap<K, Entry> entries = new LinkedHashMap<>();
        public static final int CAPACITY = 512;

        public void recordFailure(K key, long tick) {
            recordFailure(key, tick, Double.NaN, Double.NaN, Double.NaN);
        }

        public void recordFailure(K key, long tick, double x, double y, double z) {
            if (key == null) return;
            Entry e = entries.remove(key);
            if (e == null || e.expired(tick)) {
                if (entries.size() >= CAPACITY) entries.pollFirstEntry();
                e = new Entry();
            }
            entries.put(key, e);
            e.failures++;
            long backoff = Math.min(MAX_COOLDOWN_TICKS, BASE_COOLDOWN_TICKS * (1L << Math.min(3, e.failures - 1)));
            e.cooldownUntil = tick + backoff;
            e.lastFailTick = tick;
            e.hasPos = Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
            if (e.hasPos) {
                e.failX = x;
                e.failY = y;
                e.failZ = z;
            }
        }

        public boolean isOnCooldown(K key, long tick) {
            Entry e = entries.get(key);
            return e != null && tick < e.cooldownUntil;
        }

        /** Checks cooldown, releasing early if a moving target shifted > {@code releaseDist} blocks. */
        public boolean isOnCooldown(K key, long tick, double curX, double curY, double curZ, double releaseDist) {
            Entry e = entries.get(key);
            if (e == null) return false;
            if (e.hasPos && releaseDist > 0) {
                double dx = curX - e.failX;
                double dy = curY - e.failY;
                double dz = curZ - e.failZ;
                if (dx * dx + dy * dy + dz * dz > releaseDist * releaseDist) {
                    e.hasPos = false; // Consume the movement once per failed approach.
                    e.cooldownUntil = tick;
                    e.failures = Math.max(0, e.failures - 1);
                    return false;
                }
            }
            return tick < e.cooldownUntil;
        }

        /** Soft probability multiplier in {@code [0.15, 1.0]} that recovers over time. */
        public double successProbability(K key, long tick) {
            return probability(key, tick, true);
        }

        /** A speculative score must not reset a candidate's failure history. */
        public double peekSuccessProbability(K key, long tick) {
            return probability(key, tick, false);
        }

        private double probability(K key, long tick, boolean prune) {
            Entry e = entries.get(key);
            if (e == null || e.failures <= 0) return 1.0;
            if (e.expired(tick)) {
                if (prune) entries.remove(key);
                return 1.0;
            }
            return Math.max(0.15, Math.pow(0.55, e.failures));
        }

        public void clearKey(K key) {
            entries.remove(key);
        }

        public void clear() {
            entries.clear();
        }

        public void pruneExpired(long tick) {
            entries.values().removeIf(e -> e.expired(tick));
        }

        public int size() {
            return entries.size();
        }
    }
}
