package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DepartureSupplyTest {
    @Test void reserveWearMarginForHighTierCutsWithoutRestrictingStoneJobs() {
        assertEquals(6, UniversalGoalExecution.harvestReserve(3, true));
        assertEquals(3, UniversalGoalExecution.harvestReserve(3, false));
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

    @Test void noSpeculativeExcursionsFromStationOrUnderground() {
        assertTrue(UniversalGoalExecution.canResupplyOnRoute(4, true, false));
        assertFalse(UniversalGoalExecution.canResupplyOnRoute(4, false, false));
        assertFalse(UniversalGoalExecution.canResupplyOnRoute(4, true, true));
        assertFalse(UniversalGoalExecution.canResupplyOnRoute(24, true, false));
    }
}
