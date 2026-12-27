package dev.mcaicore.autonomy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure Java 21 declarative crafting recipe and block-gathering source definitions.
 * Explicit 2x2 / 3x3 slot patterns allow deterministic client-side crafting on Paper servers
 * even when the client recipe book has not unlocked a recipe yet.
 */
public record ItemRecipe(
        String outputItem,
        int outputCount,
        int gridSize,
        List<String> slots) {

    public enum ToolTier {
        NONE(0),
        WOOD(1),
        STONE(2),
        IRON(3),
        DIAMOND(4);

        private final int rank;

        ToolTier(int rank) {
            this.rank = rank;
        }

        public int rank() {
            return rank;
        }

        public boolean satisfies(ToolTier required) {
            return required == null || this.rank >= required.rank;
        }
    }

    public record GatherSource(
            String itemId,
            List<String> blockIds,
            ToolTier requiredPickaxeTier,
            String preferredToolKind,
            boolean isTreeLog) {
        public GatherSource {
            Objects.requireNonNull(itemId, "itemId");
            blockIds = List.copyOf(Objects.requireNonNull(blockIds, "blockIds"));
            requiredPickaxeTier = requiredPickaxeTier == null ? ToolTier.NONE : requiredPickaxeTier;
            preferredToolKind = preferredToolKind == null ? "ANY" : preferredToolKind;
            if (blockIds.isEmpty()) throw new IllegalArgumentException("blockIds must not be empty");
        }
    }

    public record MobDropSource(
            String itemId,
            List<String> entityTypes,
            String preferredWeapon) {
        public MobDropSource {
            Objects.requireNonNull(itemId, "itemId");
            entityTypes = List.copyOf(Objects.requireNonNull(entityTypes, "entityTypes"));
            preferredWeapon = (preferredWeapon == null || preferredWeapon.isBlank()) ? "SWORD" : preferredWeapon;
            if (entityTypes.isEmpty()) throw new IllegalArgumentException("entityTypes must not be empty");
        }
    }

    public ItemRecipe {
        Objects.requireNonNull(outputItem, "outputItem");
        if (outputCount < 1) throw new IllegalArgumentException("outputCount must be >= 1");
        if (gridSize != 0 && gridSize != 2 && gridSize != 3) throw new IllegalArgumentException("Invalid recipe grid");
        Objects.requireNonNull(slots, "slots");
        if (slots.size() != (gridSize == 0 ? 2 : gridSize * gridSize)) {
            throw new IllegalArgumentException("Recipe slots do not match its workstation");
        }
        // Preserve nulls (empty crafting slots) inside an unmodifiable copy.
        slots = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(slots));
    }

    public boolean requiresCraftingTable() {
        return gridSize == 3;
    }

    public boolean requiresFurnace() {
        return gridSize == 0;
    }

    public static ItemRecipe smelting(String output, String ingredient, String fuel) {
        return new ItemRecipe(output, 1, 0, List.of(ingredient, fuel));
    }

    /** Returns deterministic ingredient counts required per single craft execution. */
    public Map<String, Integer> ingredientCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String slot : slots) {
            if (slot != null && !slot.isBlank()) {
                counts.merge(slot, 1, Integer::sum);
            }
        }
        return counts;
    }

    public static ItemRecipe grid2x2(String outputItem, int outputCount,
                                     String s0, String s1,
                                     String s2, String s3) {
        var list = new java.util.ArrayList<String>(4);
        list.add(s0); list.add(s1);
        list.add(s2); list.add(s3);
        return new ItemRecipe(outputItem, outputCount, 2, list);
    }

    public static ItemRecipe grid3x3(String outputItem, int outputCount,
                                     String s0, String s1, String s2,
                                     String s3, String s4, String s5,
                                     String s6, String s7, String s8) {
        var list = new java.util.ArrayList<String>(9);
        list.add(s0); list.add(s1); list.add(s2);
        list.add(s3); list.add(s4); list.add(s5);
        list.add(s6); list.add(s7); list.add(s8);
        return new ItemRecipe(outputItem, outputCount, 3, list);
    }
}
