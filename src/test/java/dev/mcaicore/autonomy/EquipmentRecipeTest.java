package dev.mcaicore.autonomy;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

final class EquipmentRecipeTest {
    @Test void armorUsesExactlyTwentyFourDiamondsAndNoFreeOutputs() {
        var planner = new ResourceDependencyPlanner();
        int total = 0;
        for (String part : new String[]{"helmet","chestplate","leggings","boots"}) {
            var p = planner.plan("diamond_" + part, 1, Map.of(RecipeCatalog.DIAMOND, 24), true);
            assertTrue(p.ok());
            assertEquals(1, p.steps().size());
            total += ResourceDependencyPlanner.ingredients(p.steps().getFirst().recipe(), 1).get(RecipeCatalog.DIAMOND);
        }
        assertEquals(24, total);
    }

    @Test void requireActualPowderAndGatherSand() {
        var planner = new ResourceDependencyPlanner();
        assertFalse(planner.plan("tnt", 3, Map.of("minecraft:gunpowder", 14), true).ok());
        var p = planner.plan("tnt", 3, Map.of("minecraft:gunpowder", 15), true);
        assertTrue(p.ok());
        assertEquals(12, p.steps().getFirst().targetAmount());
        assertEquals("minecraft:sand", p.steps().getFirst().outputItem());
        assertEquals(3, p.steps().getLast().targetAmount());
    }
}
