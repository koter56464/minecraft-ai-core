package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.EnchantingPolicy;
import dev.mcaicore.autonomy.RecipeCatalog;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.entity.EquipmentSlot;

/** Builds ordered {@link ExpeditionOrder} sequences for full enchanted diamond kits. */
final class KitExpeditions {
    private KitExpeditions() { }

    static List<ExpeditionOrder> build(EnchantingPolicy.KitType kit, int minEnchantLevel, int radius) {
        return build(kit, minEnchantLevel, radius, false, 0);
    }

    static List<ExpeditionOrder> build(EnchantingPolicy.KitType kit, int minEnchantLevel, int radius,
                                       boolean hasTableNearby, int nearbyValidShelves) {
        int clampedLevel = Math.clamp(minEnchantLevel, 0, EnchantingPolicy.MAX_ENCHANT_LEVEL);
        int clampedRadius = Math.clamp(radius, 8, 48);
        List<String> items = kit.items();
        List<ExpeditionOrder> orders = new ArrayList<>();
        if (clampedLevel > 0) {
            if (!hasTableNearby) {
                orders.add(new ExpeditionOrder(RecipeCatalog.ENCHANTING_TABLE, 1, clampedRadius, List.of(), null, 0, 0));
            }
            int missingShelves = Math.max(0, EnchantingPolicy.requiredBookshelves(clampedLevel)
                    - Math.max(0, nearbyValidShelves));
            if (missingShelves > 0) {
                orders.add(new ExpeditionOrder(RecipeCatalog.BOOKSHELF, missingShelves, clampedRadius, List.of(), null, 0, 0));
            }
            int lapisNeeded = Math.min(64, items.size() * EnchantingPolicy.requiredLapisForLevel(clampedLevel));
            orders.add(new ExpeditionOrder(RecipeCatalog.LAPIS_LAZULI, Math.max(1, lapisNeeded),
                    clampedRadius, List.of(), null, 0, 0));
        }
        for (String item : items) {
            EquipmentSlot slot = equipSlotFor(item);
            orders.add(new ExpeditionOrder(item, 1, clampedRadius, List.of(), slot, 0, clampedLevel));
        }
        return List.copyOf(orders);
    }

    static EquipmentSlot equipSlotFor(String itemId) {
        if (itemId == null) return null;
        return switch (itemId) {
            case "minecraft:diamond_helmet", "minecraft:iron_helmet" -> EquipmentSlot.HEAD;
            case "minecraft:diamond_chestplate", "minecraft:iron_chestplate" -> EquipmentSlot.CHEST;
            case "minecraft:diamond_leggings", "minecraft:iron_leggings" -> EquipmentSlot.LEGS;
            case "minecraft:diamond_boots", "minecraft:iron_boots" -> EquipmentSlot.FEET;
            default -> null;
        };
    }
}
