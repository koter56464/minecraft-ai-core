package dev.mcaicore.fabric;

import java.util.List;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReturnShortcutTest {
    @Test void onlyShortenTheVerifiedSurfacePrefix() {
        var home = BlockPos.ZERO;
        var gate = home.east(20);
        var mine = gate.below(18);
        assertEquals(38, ReturnShortcut.distance(home, mine, List.of(gate), 240,
                p -> p.getY() == 0, p -> true, Long.MAX_VALUE));
        assertEquals(240, ReturnShortcut.distance(home, mine, List.of(gate), 240,
                p -> p.getY() == 0 && p.getX() != 10, p -> true, Long.MAX_VALUE));
        assertEquals(240, ReturnShortcut.distance(home, mine, List.of(gate), 240,
                p -> true, p -> true, System.nanoTime() - 1));
    }

    @Test void requireOverheadClearanceOnStairs() {
        var home = BlockPos.ZERO;
        var gate = home.west().above();
        var permitted = java.util.Set.of(home, gate);
        assertEquals(10, ReturnShortcut.distance(home, gate, List.of(), 10, permitted::contains, p -> false, Long.MAX_VALUE));
        assertEquals(2, ReturnShortcut.distance(home, gate, List.of(), 10, permitted::contains, p -> true, Long.MAX_VALUE));
    }
}
