package dev.mcaicore.fabric;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ReachabilityBudgetTest {
    @Test void callsShareOneAllowanceAndOverrunCannotRestartSearch() {
        var b = new LocalReachabilityFilter.TickBudget();
        b.charge(250_000);
        assertEquals(150_000, b.remaining());
        b.charge(155_000);
        assertEquals(0, b.remaining());
        b.charge(100);
        assertEquals(405_100, b.nanos);
        assertEquals(3, b.calls);
        assertEquals(2, b.exhausted);
        b.reset();
        assertEquals(400_000, b.remaining());
        assertEquals(0, b.calls);
    }
}
