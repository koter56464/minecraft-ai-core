package dev.mcaicore.autonomy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class MissionRecoveryTimingTest {

    @Test
    void maintenanceInterruptionsUseFastClearWindowWhileHazardsKeepFullWindow() {
        assertEquals(2, UniversalGoalMission.requiredClearTicks("LOW_FOOD"));
        assertEquals(20, UniversalGoalMission.requiredClearTicks("SURVIVAL_FOOD_PREEMPT"));
        assertEquals(20, UniversalGoalMission.requiredClearTicks("LAVA"));
        assertEquals(20, UniversalGoalMission.requiredClearTicks("LOW_HEALTH"));
        assertEquals(20, UniversalGoalMission.requiredClearTicks("HOSTILE_THREAT"));
        assertEquals(20, UniversalGoalMission.requiredClearTicks(null));
    }
}
