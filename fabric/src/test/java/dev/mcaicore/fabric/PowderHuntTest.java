package dev.mcaicore.fabric;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import net.minecraft.core.BlockPos;

class PowderHuntTest {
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

    @Test void gravityOffsetIncreasesWithFlightTime() {
        assertEquals(2.25, PowderHunt.compensation(29), .001);
        assertTrue(PowderHunt.compensation(10) < PowderHunt.compensation(20));
    }
}
