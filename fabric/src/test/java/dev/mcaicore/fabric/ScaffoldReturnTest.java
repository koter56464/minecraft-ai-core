package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ScaffoldReturnTest {
    @Test void noUnprovedDeepDescent() {
        assertFalse(UniversalGoalExecution.canDescendStep(4, 2, false));
        assertTrue(UniversalGoalExecution.canDescendStep(4, 3, false));
        assertTrue(UniversalGoalExecution.canDescendStep(4, 0, true));
    }

    @Test void lastBlockCanBeSpentBeforeLanding() {
        assertFalse(UniversalGoalExecution.waitForPillarLanding(false, 1, false));
        assertTrue(UniversalGoalExecution.waitForPillarLanding(false, 1, true));
        assertFalse(UniversalGoalExecution.waitForPillarLanding(true, 1, true));
    }
}
