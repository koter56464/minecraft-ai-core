package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.LocalEscape;
import dev.mcaicore.autonomy.HostileThreatPolicy.HostileObservation;
import dev.mcaicore.autonomy.HostileThreatPolicy.Snapshot;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class EscapeFootingTest {
    @Test void narrowRiseNeedsAFullUnoccupiedLandingAndRoomAboveTheHead() {
        var pack = new Snapshot(10, List.of(
                new HostileObservation("minecraft:husk", 9, false, false, true, 1, -2.5, 65, .5, false, 0),
                new HostileObservation("minecraft:husk", 10, false, false, true, 2, -2.5, 65, 1.5, false, 0)));
        java.util.function.Predicate<net.minecraft.core.BlockPos> dry = p ->
                p.getX() >= 0 && p.getX() <= 2 && p.getY() == (p.getX() > 0 ? 66 : 65);
        var shelf = new EscapeFooting(65, dry, p -> true);
        assertEquals(1, shelf.rise(.5, 65, .5, pack).dx());
        assertNull(new EscapeFooting(65, dry.and(p -> p.getX() != 2), p -> true).rise(.5, 65, .5, pack));
        assertNull(new EscapeFooting(65, dry.and(p -> p.getX() != 1), p -> true).rise(.5, 65, .5, pack));
        assertNull(new EscapeFooting(65, dry, p -> p.getY() != 67).rise(.5, 65, .5, pack));
        assertNull(shelf.rise(.5, 65, .5, new Snapshot(12, List.of())));
    }

    @Test void bobbingIsNotALandingButARealLandingEndsTheSwim() {
        assertFalse(FabricWorldPort.betweenSplashes(-1, 2, false));
        assertTrue(FabricWorldPort.betweenSplashes(110, 111, false));
        assertTrue(FabricWorldPort.betweenSplashes(110, 116, false));
        assertFalse(FabricWorldPort.betweenSplashes(110, 112, true));
        assertFalse(FabricWorldPort.betweenSplashes(110, 117, false));
        assertFalse(FabricWorldPort.betweenSplashes(110, 109, false));
    }

    private final LocalEscape.Lane east = new LocalEscape.Lane(1, 0, 6, 8, 1);

    @Test void acrossASeamEveryCornerStillHasSupport() {
        var up = new EscapeFooting(70, p -> p.getY() == (p.getX() > 0 ? 71 : 70), p -> true);
        assertEquals(71, up.stepY(.9, 70, .5));
        assertTrue(up.brakingRoom(.5, 70, .5, east));
        var down = new EscapeFooting(70, p -> p.getY() == (p.getX() > 0 ? 69 : 70), p -> true);
        assertEquals(70, down.stepY(.9, 70, .5));
        assertEquals(69, down.stepY(1.5, 70, .5));
        assertTrue(down.brakingRoom(.5, 70, .5, east));
    }

    @Test void neverApprovesAMissingCornerOrCliffOrLowCeiling() {
        var edge = new EscapeFooting(70, p -> p.getY() == 70 && p.getZ() == 0, p -> true);
        assertFalse(edge.brakingRoom(.5, 70, .2, east));
        var drop = new EscapeFooting(70, p -> p.getY() == (p.getX() >= 2 ? 68 : 70), p -> true);
        assertFalse(drop.brakingRoom(.5, 70, .5, east));
        var low = new EscapeFooting(70, p -> p.getY() == (p.getX() > 0 ? 71 : 70), p -> p.getX() != 0);
        assertFalse(low.brakingRoom(.5, 70, .5, east));
        assertFalse(edge.brakingRoom(.5, 70, .5, null));
    }
}
