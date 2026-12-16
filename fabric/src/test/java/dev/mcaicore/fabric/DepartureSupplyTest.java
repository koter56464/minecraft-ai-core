package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DepartureSupplyTest {
    @Test void boundedSearchOnlyForUnstockedLongTripsWithMargin() {
        assertTrue(FoodSurvivalCoordinator.allowSupplySearch(14, 0, 20));
        assertFalse(FoodSurvivalCoordinator.allowSupplySearch(14, 0, 13));
        assertFalse(FoodSurvivalCoordinator.allowSupplySearch(3, 0, 20));
        assertFalse(FoodSurvivalCoordinator.allowSupplySearch(14, 8, 20));
    }
}
