package dev.mcaicore.fabric;

import java.util.Set;

/** Only plain, redundant building material in main storage can be displaced. */
final class GatherSpace {
    private static final Set<String> SPARE = Set.of("minecraft:dirt", "minecraft:cobblestone",
            "minecraft:cobbled_deepslate", "minecraft:granite", "minecraft:diorite", "minecraft:andesite");

    static boolean disposable(int index, String item, String output, boolean plain, int remaining) {
        return index >= 9 && index < 36 && plain && !item.equals(output)
                && SPARE.contains(item) && remaining >= 64;
    }

    static boolean separated(int age, boolean emptySlot, double horizontalDistanceSquared) {
        return age >= 12 && emptySlot && horizontalDistanceSquared >= 4.0;
    }
}
