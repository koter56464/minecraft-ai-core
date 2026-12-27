package dev.mcaicore.autonomy;

/**
 * Pure Java 21 hysteresis food acquisition and replenishment policy,
 * ported from AltoClef {@code FoodChain}.
 *
 * <p>Decides independently of any active mission when the player must proactively
 * obtain food from the world and replenish inventory reserves up to {@code targetFoodReserve},
 * yielding to danger, active eating, and bounded exhaustion cooldowns.
 */
public final class FoodChainPolicy {
    public static final int DEFAULT_MIN_FOOD_RESERVE = 0;
    public static final int DEFAULT_TARGET_FOOD_RESERVE = 16;
    public static final int DEFAULT_EXHAUSTION_COOLDOWN_TICKS = 200;

    public record Observation(
            boolean connected,
            boolean enabled,
            boolean inDanger,
            boolean eatingActive,
            int foodLevel,
            float health,
            int autoEatFoodThreshold,
            int lowHealthThreshold,
            int cleanFoodScore,
            boolean hasCleanFood,
            int minFoodReserve,
            int targetFoodReserve,
            long tick) { }

    public record Decision(boolean shouldAcquire, boolean needsFoodLatched, boolean inCooldown, String reason) { }

    private boolean needsFood;
    private long cooldownUntilTick = -1;

    public boolean needsFood() {
        return needsFood;
    }

    public boolean isInCooldown(long tick) {
        return cooldownUntilTick >= 0 && tick < cooldownUntilTick;
    }

    public void noteExhausted(long tick, int cooldownTicks) {
        // Back off the search without signalling recovery to a suspended mission.
        cooldownUntilTick = tick + Math.max(1, cooldownTicks);
    }

    public void reset() {
        needsFood = false;
        cooldownUntilTick = -1;
    }

    /**
     * Evaluates AltoClef-style hysteresis food acquisition:
     * triggers when clean inventory food drops below {@code minFoodReserve} or when the player
     * is hungry without clean food, and remains latched until {@code cleanFoodScore >= targetFoodReserve}.
     */
    public Decision evaluate(Observation obs) {
        if (obs == null || !obs.connected() || !obs.enabled()) {
            needsFood = false;
            return new Decision(false, false, false, "DISABLED_OR_DISCONNECTED");
        }
        int minReserve = Math.max(0, obs.minFoodReserve());
        int targetReserve = Math.max(Math.max(1, minReserve), obs.targetFoodReserve());

        boolean hungryWithoutCleanFood = !obs.hasCleanFood()
                && (obs.foodLevel() <= obs.autoEatFoodThreshold()
                || (obs.foodLevel() < 20 && obs.health() <= obs.lowHealthThreshold() + 4.0f));
        boolean belowMinReserve = obs.cleanFoodScore() < minReserve;

        if (obs.cleanFoodScore() >= targetReserve && !hungryWithoutCleanFood) {
            needsFood = false;
            return new Decision(false, false, false, "RESERVE_SATISFIED");
        }
        if (isInCooldown(obs.tick())) {
            // Exhaustion may waive topping up a reserve, never unresolved hunger.
            // Keep the original suspension deadline until a safe observation arrives.
            needsFood = hungryWithoutCleanFood;
            return new Decision(false, needsFood, true, "ACQUISITION_COOLDOWN");
        }
        if (obs.inDanger() || obs.eatingActive()) {
            return new Decision(false, needsFood, false,
                    obs.eatingActive() ? "YIELD_TO_EATING" : "YIELD_TO_DANGER");
        }
        if (needsFood || hungryWithoutCleanFood || belowMinReserve) {
            needsFood = obs.cleanFoodScore() < targetReserve || hungryWithoutCleanFood;
            if (needsFood) {
                String why = hungryWithoutCleanFood ? "HUNGRY_NO_FOOD"
                        : belowMinReserve ? "BELOW_MIN_RESERVE" : "REPLENISH_RESERVE";
                return new Decision(true, true, false, why);
            }
        }
        return new Decision(false, false, false, "FOOD_SUFFICIENT");
    }
}
