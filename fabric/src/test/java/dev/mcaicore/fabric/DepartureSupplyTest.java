package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DepartureSupplyTest {
    @Test void noSpeculativeExcursionsFromStationOrUnderground() {
        assertTrue(UniversalGoalExecution.canResupplyOnRoute(4, true, false));
        assertFalse(UniversalGoalExecution.canResupplyOnRoute(4, false, false));
        assertFalse(UniversalGoalExecution.canResupplyOnRoute(4, true, true));
        assertFalse(UniversalGoalExecution.canResupplyOnRoute(24, true, false));
    }
}
