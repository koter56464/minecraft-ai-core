package dev.mcaicore.fabric;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import net.minecraft.core.BlockPos;

class PowderHuntTest {

    @Test void drawMustBeCancelledIfTheTargetLeavesEitherRadius() {
        assertFalse(PowderHunt.outsideHuntRange(32, 48));
        assertTrue(PowderHunt.outsideHuntRange(32.01, 48));
        assertTrue(PowderHunt.outsideHuntRange(20.1, 20));
        assertFalse(PowderHunt.safeShot(32.01, 20, 20, 8));
    }

    @Test void supplyDetourRetainsVerifiedWayAroundABarrierBeforeTheFirstPlanStep() {
        var trail = dev.mcaicore.autonomy.LoopErasedTrail.standardHomeTrail();
        var home = BlockPos.ZERO;
        UniversalGoalExecution.recordSupplyTravel(trail, home, home.east(15), false, p -> true);
        UniversalGoalExecution.recordSupplyTravel(trail, home, home.east(15), true, p -> false);
        assertTrue(trail.isEmpty());
        for (var point : java.util.List.of(home.north(12), home.north(12).east(16), home.east(16)))
            UniversalGoalExecution.recordSupplyTravel(trail, home, point, true, p -> true);
        assertEquals(3, trail.size());
        assertEquals(-12, trail.snapshot().get(1).z());
        UniversalGoalExecution.recordSupplyTravel(trail, home, home, true, p -> true);
        assertTrue(trail.isEmpty());
    }

    @Test void refusesBlastRangeAndDepletedReserves() {
        assertTrue(PowderHunt.safeShot(18, 20, 20, 8));
        assertFalse(PowderHunt.safeShot(7.99, 20, 20, 8));
        assertFalse(PowderHunt.safeShot(33, 20, 20, 8));
        assertFalse(PowderHunt.safeShot(18, 13, 20, 8));
        assertFalse(PowderHunt.safeShot(18, 20, 9, 8));
        assertFalse(PowderHunt.safeShot(18, 20, 20, 2));
    }

    @Test void withdrawalNeverApproachesAnotherCreeper() {
        var threat = new BlockPos(4,0,0);
        assertTrue(PowderHunt.openingGap(new BlockPos(-5,0,0), BlockPos.ZERO, threat, 5));
        assertTrue(PowderHunt.openingGap(new BlockPos(0,0,5), BlockPos.ZERO, threat, 5));
        assertFalse(PowderHunt.openingGap(new BlockPos(5,0,0), BlockPos.ZERO, threat, 5));
    }

    @Test void aClosingFlankTakesPriorityWithoutDisplacingImmediateDanger() {
        assertTrue(PowderHunt.interceptRange(14, 19, 30) < PowderHunt.interceptRange(11, 11, 30));
        assertTrue(PowderHunt.interceptRange(7, 7, 30) < PowderHunt.interceptRange(9, 20, 30));
        assertEquals(14, PowderHunt.interceptRange(14, 20, 100));
    }

    @Test void distantEnemiesDoNotVetoEveryLaneButStillKeepTheirBuffer() {
        var feet = BlockPos.ZERO;
        assertTrue(PowderHunt.safeSeparation(feet.east(4), feet, feet.east(15), 4));
        assertFalse(PowderHunt.safeSeparation(feet.east(6), feet, feet.east(15), 6));
        assertFalse(PowderHunt.safeSeparation(feet.east(), feet, feet.east(7), 1));
    }

    @Test void newlyVisibleEnemyInterruptsPickupButNeverAnEscape() {
        assertTrue(PowderHunt.interruptPickup(false, true, 20, 32));
        assertFalse(PowderHunt.interruptPickup(true, true, 9, 32));
        assertFalse(PowderHunt.interruptPickup(false, false, 12, 32));
        assertFalse(PowderHunt.interruptPickup(false, true, 17, 16));
        assertFalse(PowderHunt.interruptPickup(false, true, 30, 32));
    }

    @Test void gravityOffsetIncreasesWithFlightTime() {
        assertEquals(2.25, PowderHunt.compensation(29), .001);
        assertTrue(PowderHunt.compensation(10) < PowderHunt.compensation(20));
    }
}
