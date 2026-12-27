package dev.mcaicore.autonomy;

import java.util.List;
import java.util.Set;

/**
 * Pure Java 21 smart food selector (inspired by Borya's food scoring & Mineflayer auto-eat).
 *
 * <p>Avoids harmful-effect foods (rotten flesh, spider eye, pufferfish, raw chicken, poisonous potato)
 * unless starving with no clean alternative, conserves high-value special items (golden apples,
 * chorus fruit), prefers hotbar food first, and recommends main-inventory food for safe hotbar swap.
 */
public final class FoodPolicy {
    public static final int STARVATION_EMERGENCY_FOOD = 4;

    private static final Set<String> CONSERVED_ITEMS = Set.of(
            "minecraft:golden_apple",
            "minecraft:enchanted_golden_apple",
            "minecraft:chorus_fruit",
            "minecraft:suspicious_stew",
            "minecraft:ominous_bottle");

    public record FoodCandidate(
            int slot,
            boolean inHotbar,
            String itemId,
            int nutrition,
            float saturation,
            boolean hasHarmfulEffect,
            int count) {
        public FoodCandidate(
                int slot,
                boolean inHotbar,
                String itemId,
                int nutrition,
                float saturation,
                boolean hasHarmfulEffect) {
            this(slot, inHotbar, itemId, nutrition, saturation, hasHarmfulEffect, 1);
        }

        public boolean conserved() {
            return itemId != null && CONSERVED_ITEMS.contains(itemId);
        }

        public boolean clean() {
            return !hasHarmfulEffect && !conserved() && nutrition > 0;
        }
    }

    /**
     * Cookable raw food priority table ported from AltoClef {@code CollectFoodTask.COOKABLE_FOODS}.
     * Ordered from highest-priority pasture livestock to lower-priority/penalized sources.
     */
    public record CookableFood(
            String rawItemId,
            String cookedItemId,
            String entityTypeId,
            int cookedNutrition,
            boolean rawHarmful,
            boolean fish) { }

    public static final List<CookableFood> COOKABLE_FOODS = List.of(
            new CookableFood("minecraft:beef", "minecraft:cooked_beef", "minecraft:cow", 8, false, false),
            new CookableFood("minecraft:porkchop", "minecraft:cooked_porkchop", "minecraft:pig", 8, false, false),
            new CookableFood("minecraft:mutton", "minecraft:cooked_mutton", "minecraft:sheep", 6, false, false),
            new CookableFood("minecraft:salmon", "minecraft:cooked_salmon", "minecraft:salmon", 6, false, true),
            new CookableFood("minecraft:chicken", "minecraft:cooked_chicken", "minecraft:chicken", 6, true, false),
            new CookableFood("minecraft:cod", "minecraft:cooked_cod", "minecraft:cod", 5, false, true),
            new CookableFood("minecraft:rabbit", "minecraft:cooked_rabbit", "minecraft:rabbit", 5, false, false),
            new CookableFood("minecraft:potato", "minecraft:baked_potato", null, 5, false, false));

    public static final int BREAD_NUTRITION = 5;

    public record Selection(int slot, boolean inHotbar, boolean emergencyFallback, String reason) {
        public static final Selection NONE = new Selection(-1, false, false, "NO_SAFE_FOOD");
        public boolean found() { return slot >= 0; }
    }

    private FoodPolicy() { }

    public static boolean isConservedItem(String itemId) {
        return itemId != null && CONSERVED_ITEMS.contains(itemId);
    }

    /**
     * Port of AltoClef {@code StorageHelper.calculateInventoryFoodScore}:
     * totals clean, non-conserved edible nutrition points in inventory.
     */
    public static int calculateCleanFoodScore(List<FoodCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return 0;
        int score = 0;
        for (FoodCandidate c : candidates) {
            if (c.clean() && c.count() > 0) {
                score += c.nutrition() * c.count();
            }
        }
        return score;
    }

    /**
     * Port of AltoClef {@code CollectFoodTask.calculateFoodPotential}:
     * includes current clean nutrition plus convertible wheat/hay_block and cookable raw foods.
     */
    public static int calculateFoodPotential(List<FoodCandidate> candidates, java.util.Map<String, Integer> inventory) {
        int potential = calculateCleanFoodScore(candidates);
        if (inventory == null || inventory.isEmpty()) return potential;
        int wheat = Math.max(0, inventory.getOrDefault("minecraft:wheat", 0));
        int hay = Math.max(0, inventory.getOrDefault("minecraft:hay_block", 0));
        int potentialBread = (wheat / 3) + (hay * 3);
        potential += potentialBread * BREAD_NUTRITION;

        // Add cooking upside for raw cookable foods already in inventory.
        for (CookableFood cookable : COOKABLE_FOODS) {
            int rawCount = Math.max(0, inventory.getOrDefault(cookable.rawItemId(), 0));
            if (rawCount <= 0) continue;
            int rawCounted = 0;
            if (!cookable.rawHarmful() && candidates != null) {
                for (FoodCandidate c : candidates) {
                    if (cookable.rawItemId().equals(c.itemId()) && c.clean()) {
                        rawCounted += c.nutrition() * Math.max(0, c.count());
                    }
                }
            }
            int cookedTotal = rawCount * cookable.cookedNutrition();
            if (cookedTotal > rawCounted) {
                potential += cookedTotal - rawCounted;
            }
        }
        return potential;
    }

    public static Selection selectBestFood(List<FoodCandidate> candidates, int currentFoodLevel) {
        if (candidates == null || candidates.isEmpty()) return Selection.NONE;
        int deficit = Math.max(1, 20 - Math.clamp(currentFoodLevel, 0, 20));

        // 1. Clean food already in hotbar.
        FoodCandidate bestHotbarClean = bestByEfficiency(candidates, true, true, deficit);
        if (bestHotbarClean != null) {
            return new Selection(bestHotbarClean.slot(), true, false, "HOTBAR_CLEAN_FOOD");
        }
        // 2. Clean food in main inventory (eligible for safe vanilla SWAP into hotbar).
        FoodCandidate bestInvClean = bestByEfficiency(candidates, false, true, deficit);
        if (bestInvClean != null) {
            return new Selection(bestInvClean.slot(), false, false, "INVENTORY_CLEAN_FOOD_SWAP");
        }
        // 3. Emergency fallback to harmful-effect food ONLY when starving (<= 4 food) and no clean food exists.
        if (currentFoodLevel <= STARVATION_EMERGENCY_FOOD) {
            FoodCandidate emergencyHotbar = bestByEfficiency(candidates, true, false, deficit);
            if (emergencyHotbar != null) {
                return new Selection(emergencyHotbar.slot(), true, true, "STARVATION_EMERGENCY_HOTBAR");
            }
            FoodCandidate emergencyInv = bestByEfficiency(candidates, false, false, deficit);
            if (emergencyInv != null) {
                return new Selection(emergencyInv.slot(), false, true, "STARVATION_EMERGENCY_INVENTORY");
            }
        }
        return Selection.NONE;
    }

    private static FoodCandidate bestByEfficiency(List<FoodCandidate> candidates,
                                                  boolean hotbarOnly, boolean cleanOnly, int deficit) {
        FoodCandidate best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (FoodCandidate c : candidates) {
            if (c.inHotbar() != hotbarOnly) continue;
            if (c.conserved() || c.nutrition() <= 0) continue;
            if (cleanOnly && !c.clean()) continue;
            if (!cleanOnly && !c.hasHarmfulEffect()) continue;

            // Reward effective nutrition gained, penalize large waste, tie-break on saturation.
            int effectiveGain = Math.min(c.nutrition(), deficit);
            int waste = Math.max(0, c.nutrition() - deficit);
            double score = effectiveGain * 4.0 + Math.min(c.saturation(), 16.0) * 0.75 - waste * 0.5;
            if (score > bestScore || (score == bestScore && best != null && c.slot() < best.slot())) {
                bestScore = score;
                best = c;
            }
        }
        return best;
    }
}
