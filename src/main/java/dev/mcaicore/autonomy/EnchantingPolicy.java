package dev.mcaicore.autonomy;

import java.util.List;

/**
 * Pure policy for vanilla enchanting table requirements, button selection, and diamond kit definitions.
 */
public final class EnchantingPolicy {
    public static final int MAX_BOOKSHELVES = 15;
    public static final int MAX_ENCHANT_LEVEL = 30;

    public enum KitType {
        DIAMOND_ARMOR,
        DIAMOND_FULL;

        public List<String> items() {
            return switch (this) {
                case DIAMOND_ARMOR -> List.of(
                        "minecraft:diamond_helmet",
                        "minecraft:diamond_chestplate",
                        "minecraft:diamond_leggings",
                        "minecraft:diamond_boots");
                case DIAMOND_FULL -> List.of(
                        "minecraft:diamond_pickaxe",
                        "minecraft:diamond_sword",
                        "minecraft:diamond_helmet",
                        "minecraft:diamond_chestplate",
                        "minecraft:diamond_leggings",
                        "minecraft:diamond_boots");
            };
        }

        public static KitType parse(String raw) {
            if (raw == null || raw.isBlank()) return null;
            return switch (raw.strip().toLowerCase(java.util.Locale.ROOT)) {
                case "diamond_armor", "armor" -> DIAMOND_ARMOR;
                case "diamond_full", "full", "all" -> DIAMOND_FULL;
                default -> null;
            };
        }
    }

    private EnchantingPolicy() { }

    /** Minimum valid bookshelves around an enchanting table to guarantee {@code minEnchantLevel} in slot 2. */
    public static int requiredBookshelves(int minEnchantLevel) {
        if (minEnchantLevel <= 1) return 0;
        if (minEnchantLevel >= MAX_ENCHANT_LEVEL) return MAX_BOOKSHELVES;
        return Math.min(MAX_BOOKSHELVES, (minEnchantLevel + 1) / 2);
    }

    /** Lapis lazuli count required for the vanilla button tier covering {@code minEnchantLevel}. */
    public static int requiredLapisForLevel(int minEnchantLevel) {
        if (minEnchantLevel <= 0) return 0;
        if (minEnchantLevel >= 20) return 3;
        if (minEnchantLevel >= 10) return 2;
        return 1;
    }

    /**
     * Selects the highest valid enchantment button (2 -> 1 -> 0) that satisfies {@code minEnchantLevel},
     * player XP level, and loaded lapis count. Returns {@code -1} if none matches.
     */
    public static int chooseButton(int[] costs, int playerLevel, int lapisCount, int minEnchantLevel) {
        if (costs == null || costs.length < 3) return -1;
        int minReq = Math.max(1, minEnchantLevel);
        for (int button = 2; button >= 0; button--) {
            int cost = costs[button];
            int lapisNeeded = button + 1;
            if (cost > 0 && cost >= minReq && playerLevel >= cost && lapisCount >= lapisNeeded) {
                return button;
            }
        }
        return -1;
    }

    /** Selects the highest currently affordable button regardless of {@code minEnchantLevel}. */
    public static int chooseBestAvailableButton(int[] costs, int playerLevel, int lapisCount) {
        return chooseButton(costs, playerLevel, lapisCount, 1);
    }
}
