package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DepartureSupplyTest {
    @Test void reserveWearMarginForHighTierCutsWithoutRestrictingStoneJobs() {
        assertEquals(6, UniversalGoalExecution.harvestReserve(3, true));
        assertEquals(3, UniversalGoalExecution.harvestReserve(3, false));
    }

    @Test void repeatedLocalOffersBackOffButAllowARealTargetMove() {
        var cooldowns = new dev.mcaicore.autonomy.ActionCostModel.FailureCooldownMap<String>();
        for (long tick : new long[]{0, 220, 440}) cooldowns.recordFailure("prey", tick, 1, 2, 3);
        assertTrue(cooldowns.isOnCooldown("prey", 660, 1, 2, 3, 3));
        assertFalse(cooldowns.isOnCooldown("prey", 660, 5, 2, 3, 3));
    }

    @Test void partialFoodDoesNotSuppressTheNextSurfaceOffer() {
        assertTrue(FoodSurvivalCoordinator.lowTravelReserve(0));
        assertTrue(FoodSurvivalCoordinator.lowTravelReserve(2));
        assertFalse(FoodSurvivalCoordinator.lowTravelReserve(4));
        assertFalse(FoodSurvivalCoordinator.lowTravelReserve(14));
        assertEquals(0, FoodSurvivalExecutor.localSupplyRadius(0));
        assertEquals(16, FoodSurvivalExecutor.localSupplyRadius(2));
        assertEquals(48, FoodSurvivalExecutor.localSupplyRadius(7));
        assertEquals(48, FoodSurvivalExecutor.localSupplyRadius(16));
    }

    @Test void aDistantChickenCannotSupplyAnUnequippedMiner() {
        var starter = java.util.Map.of("minecraft:oak_planks", 3, "minecraft:wooden_pickaxe", 1);
        assertFalse(FoodSurvivalExecutor.usableChickenSupply(starter, () -> false));
        assertTrue(FoodSurvivalExecutor.usableChickenSupply(starter, () -> true));
        assertFalse(FoodSurvivalExecutor.usableChickenSupply(java.util.Map.of("minecraft:furnace", 1), () -> true));
        assertTrue(FoodSurvivalExecutor.usableChickenSupply(
                java.util.Map.of("minecraft:furnace", 1, "minecraft:coal", 1), () -> false));
    }

    @Test void localHuntsCannotLeapfrogAwayFromTheInterruptedStep() {
        var camp = new net.minecraft.core.BlockPos(48, 77, 38);
        var first = new net.minecraft.core.BlockPos(7, 77, 54);
        var next = new net.minecraft.core.BlockPos(-10, 75, 48);
        assertTrue(FoodSurvivalExecutor.withinSupplyArea(camp, first, 16));
        assertTrue(FoodSurvivalExecutor.withinSupplyArea(first, next, 16));
        assertFalse(FoodSurvivalExecutor.withinSupplyArea(camp, next, 16));
        assertFalse(FoodSurvivalExecutor.withinSupplyArea(camp, first, 2));
        assertTrue(FoodSurvivalExecutor.withinSupplyArea(camp, camp.east(48), 16));
        assertFalse(FoodSurvivalExecutor.withinSupplyArea(camp, camp.east(48).north(), 16));
    }

    @Test void noSpeculativeExcursionsFromStationOrUnderground() {
        assertTrue(UniversalGoalExecution.canResupplyOnRoute(4, true, false));
        assertFalse(UniversalGoalExecution.canResupplyOnRoute(4, false, false));
        assertFalse(UniversalGoalExecution.canResupplyOnRoute(4, true, true));
        assertFalse(UniversalGoalExecution.canResupplyOnRoute(24, true, false));
    }
}
