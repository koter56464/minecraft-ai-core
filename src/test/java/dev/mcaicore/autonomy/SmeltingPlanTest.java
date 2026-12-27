package dev.mcaicore.autonomy;

import dev.mcaicore.autonomy.ResourceDependencyPlanner.StepKind;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SmeltingPlanTest {
    @Test void furnaceReusedAndFuelRoundedOncePerBatch() {
        var planner = new ResourceDependencyPlanner();
        for (String fuel : new String[] {"minecraft:coal", "minecraft:charcoal", "minecraft:oak_planks"}) {
            int count = fuel.endsWith("_planks") ? 2 : 1;
            var plan = planner.plan("iron_ingot", 3, Map.of("raw_iron", 3, fuel, count), false, true, source -> false);
            assertTrue(plan.ok(), plan.failureReason());
            assertEquals(1, plan.steps().size(), plan.steps().toString());
            var step = plan.steps().getFirst();
            assertEquals(StepKind.SMELT, step.kind());
            assertEquals(3, step.targetAmount());
            assertEquals(fuel, step.recipe().slots().get(1));
        }
        var nine = planner.plan("iron_ingot", 9, Map.of("raw_iron", 9, "coal", 1, "stone_pickaxe", 1),
                false, true, source -> source.itemId().equals(RecipeCatalog.COAL));
        assertTrue(nine.ok(), nine.failureReason());
        assertEquals(2, nine.steps().size());
        assertEquals(RecipeCatalog.COAL, nine.steps().getFirst().outputItem());
        assertEquals(1, nine.steps().getFirst().targetAmount());
    }

    @Test void fuelBudgetCoversEverySupportedBatchWithoutOvercommitting() {
        for (String fuel : new String[] {"minecraft:coal", "minecraft:charcoal", "minecraft:oak_log", "minecraft:oak_planks"}) {
            for (int batch = 1; batch <= 64; batch++) {
                int count = RecipeCatalog.fuelForBatch(fuel, batch);
                assertTrue(RecipeCatalog.smeltCapacity(fuel, count) >= batch);
                assertTrue(RecipeCatalog.smeltCapacity(fuel, count - 1) < batch);
            }
        }
        assertEquals(1, RecipeCatalog.fuelForBatch("minecraft:coal", 8));
        assertEquals(2, RecipeCatalog.fuelForBatch("minecraft:charcoal", 9));
        assertEquals(2, RecipeCatalog.fuelForBatch("minecraft:oak_planks", 3));
    }
}
