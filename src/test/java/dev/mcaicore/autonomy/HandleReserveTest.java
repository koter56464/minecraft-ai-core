package dev.mcaicore.autonomy;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

final class HandleReserveTest {
    @Test void reserveHandlesAndDeployedTableSeparatelyOnLongChains() {
        var planner = new ResourceDependencyPlanner();
        var plan = planner.plan("diamond_pickaxe", 1, Map.of(), false).steps();
        var prep = StepPreparation.at(plan, 0, "minecraft:diamond_pickaxe");
        assertTrue(prep.step().gatherSource().isTreeLog());
        int normal = prep.liveQuota(Map.of());
        assertEquals(normal + 2, prep.expeditionQuota(Map.of(), plan, 48));
        assertEquals(normal, prep.expeditionQuota(Map.of(), plan, 16));
        assertEquals(normal + 1, prep.expeditionQuota(Map.of(RecipeCatalog.STICK, 2), plan, 48));
        assertEquals(normal, prep.expeditionQuota(Map.of(RecipeCatalog.STICK, 2,
                RecipeCatalog.CRAFTING_TABLE, 2), plan, 48));
        var direct = planner.plan("oak_log", 3, Map.of(), false).steps();
        var logs = StepPreparation.at(direct, 0, RecipeCatalog.OAK_LOG);
        assertEquals(-1, logs.ingredientDemand());
        var shortPlan = planner.plan("stone_pickaxe", 1, Map.of(), false).steps();
        var shortPrep = StepPreparation.at(shortPlan, 0, "minecraft:stone_pickaxe");
        assertEquals(shortPrep.liveQuota(Map.of()), shortPrep.expeditionQuota(Map.of(), shortPlan, 48));
    }
}
