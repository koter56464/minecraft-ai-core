package dev.mcaicore.fabric;

import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EquipmentSlot;
import dev.mcaicore.autonomy.RecipeCatalog;

/** Explicit local instructions. No automatic discovery or persistence of container authority. */
public record ExpeditionOrder(String item, int count, int radius, List<Depot> depots,
                              EquipmentSlot equip, int powderStock, int minEnchantLevel) {
    public ExpeditionOrder(String item, int count, int radius, List<Depot> depots,
                           EquipmentSlot equip, int powderStock) {
        this(item, count, radius, depots, equip, powderStock, 0);
    }

    public ExpeditionOrder {
        item = RecipeCatalog.normalizeItemId(item);
        depots = List.copyOf(depots);
        if (item == null || count < 1 || count > 64 || radius < 4 || radius > 64
                || powderStock < 0 || powderStock > 64 || depots.size() > 8
                || minEnchantLevel < 0 || minEnchantLevel > 30)
            throw new IllegalArgumentException("Invalid order");
    }

    /** Single named chest. Only whole stacks within each explicit withdrawal cap.
     * depositSlots permits moving redundant plain building material into this chest. */
    public record Depot(BlockPos cell, String title, Map<String,Integer> withdraw, int depositSlots) {
        public Depot {
            cell = cell.immutable();
            withdraw = Map.copyOf(withdraw);
            if (title == null || title.isBlank() || title.equals("Chest") || title.equals("container.chest")
                    || depositSlots < 0 || depositSlots > 12 || withdraw.isEmpty()
                    || withdraw.values().stream().anyMatch(n -> n < 1 || n > 1728))
                throw new IllegalArgumentException("Invalid depot");
        }
        boolean permits(String id, int amount, int moved) {
            return amount > 0 && moved >= 0 && amount <= withdraw.getOrDefault(id, 0) - moved;
        }
    }
}
