package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GatherSpaceTest {
    @Test void protectToolsHotbarTargetAndLastStack() {
        String dirt = "minecraft:dirt", target = "minecraft:diamond";
        assertTrue(GatherSpace.disposable(9, dirt, target, true, 64));
        assertFalse(GatherSpace.disposable(8, dirt, target, true, 64));
        assertFalse(GatherSpace.disposable(9, dirt, dirt, true, 64));
        assertFalse(GatherSpace.disposable(35, dirt, target, false, 128));
        assertFalse(GatherSpace.disposable(35, dirt, target, true, 63));
        for (String id : new String[]{"iron_pickaxe", "diamond", "coal", "bread", "oak_log", "torch", "shield"})
            assertFalse(GatherSpace.disposable(12, "minecraft:" + id, target, true, 128));
    }

    @Test void predictedEmptySlotIsNotRoomUntilDropClearsPlayer() {
        assertFalse(GatherSpace.separated(1, true, 9));
        assertFalse(GatherSpace.separated(14, false, 9));
        assertFalse(GatherSpace.separated(15, true, 2.5));
        assertTrue(GatherSpace.separated(15, true, 6));
    }
}
