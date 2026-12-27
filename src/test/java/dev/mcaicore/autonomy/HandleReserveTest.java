package dev.mcaicore.autonomy;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

final class HandleReserveTest {
    @Test void fieldRepairReservesFinalHandlesAndNeverSplicesADirectHarvest() {
        var planner = new ResourceDependencyPlanner();
        var inventory = Map.of("minecraft:iron_pickaxe", 1, RecipeCatalog.STICK, 4,
                RecipeCatalog.COBBLESTONE, 3, RecipeCatalog.CRAFTING_TABLE, 1);
        var repair = planner.plan("stone_pickaxe", 1, inventory, false).steps();
        String target = "minecraft:diamond_pickaxe";
        var suffix = planner.plan(target, 1, inventory, true).steps();
        assertTrue(StepPreparation.canInsertRepair(repair, suffix, inventory, target));
        var tight = new java.util.HashMap<>(inventory);
        tight.put(RecipeCatalog.STICK, 2);
        assertFalse(StepPreparation.canInsertRepair(repair, suffix, tight, target));
        assertFalse(StepPreparation.canInsertRepair(repair, suffix, inventory, "minecraft:diamond"));
        assertFalse(StepPreparation.canInsertRepair(suffix, suffix, inventory, target));
    }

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
