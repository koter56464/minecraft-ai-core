package dev.mcaicore.fabric;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class PowderHuntTest {
    @Test void refusesBlastRangeAndDepletedReserves() {
        assertTrue(PowderHunt.safeShot(18, 20, 20, 8));
        assertFalse(PowderHunt.safeShot(7.99, 20, 20, 8));
        assertFalse(PowderHunt.safeShot(33, 20, 20, 8));
        assertFalse(PowderHunt.safeShot(18, 13, 20, 8));
        assertFalse(PowderHunt.safeShot(18, 20, 9, 8));
        assertFalse(PowderHunt.safeShot(18, 20, 20, 2));
    }

    @Test void gravityOffsetIncreasesWithFlightTime() {
        assertEquals(2.25, PowderHunt.compensation(29), .001);
        assertTrue(PowderHunt.compensation(10) < PowderHunt.compensation(20));
    }
}
