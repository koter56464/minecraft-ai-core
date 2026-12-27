package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.HostileThreatPolicy.HostileObservation;
import dev.mcaicore.autonomy.HostileThreatPolicy.Snapshot;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RetreatOpeningTest {
    @Test void followsAHigherBendButNeverThroughContactOrAnUnverifiedExit() {
        var second = new HostileObservation("minecraft:zombie", 16, false, false, true,
                2, -3.5, 40, .5, false, 0);
        var pack = new Snapshot(20, List.of(FRONT, second));
        var exit = START.south(3).west(14).above(2);
        java.util.function.BiPredicate<BlockPos, BlockPos> shelf = (from, to) ->
                to.getX() == 0 && to.getZ() >= 1 && to.getZ() <= 3 && to.getY() == 41
                || to.getX() < 0 && to.getZ() == 3 && to.getY() == 42;
        assertNull(RetreatOpening.find(START, pack, p -> true, shelf, exit::equals));
        assertEquals(exit, RetreatOpening.uphill(START, pack, p -> true, shelf, exit::equals));
        assertNull(RetreatOpening.uphill(START, pack, p -> false, shelf, exit::equals));
        assertNull(RetreatOpening.uphill(START, pack, p -> true, shelf, p -> false));
        assertNull(RetreatOpening.uphill(START, CONTACT, p -> true, shelf, exit::equals));
        var blocking = new HostileObservation("minecraft:husk", 25, false, false, true,
                3, -3.5, 40, 3.5, false, 0);
        assertNull(RetreatOpening.uphill(START, new Snapshot(20, List.of(FRONT, second, blocking)),
                p -> true, shelf, exit::equals));
    }

    private static final BlockPos START = new BlockPos(0, 40, 0);
    private static final HostileObservation FRONT = new HostileObservation(
            "minecraft:husk", 9, false, false, true, 1, .5, 40, -2.5, false, 0);
    private static final Snapshot CONTACT = new Snapshot(20, List.of(FRONT));

    @Test void rejectedOpeningOutlastsMultipleStationaryReplans() {
        assertTrue(RetreatOpening.cooldown(true, true, true) > 3 * 51);
        assertTrue(RetreatOpening.cooldown(true, true, false) > 51);
        assertEquals(40, RetreatOpening.cooldown(true, false, false));
        assertEquals(120, RetreatOpening.cooldown(false, false, false));
    }

    @Test void weakPunchAndLowHealthNeverPreemptAnEscape() {
        assertTrue(RetreatOpening.preserveEscape(20, 1));
        assertTrue(RetreatOpening.preserveEscape(4, 8));
        assertFalse(RetreatOpening.preserveEscape(20, 5));
    }

    @Test void findsDryTurnAndStepToVerifiedAnchorOffTheSamplingGrid() {
        var exit = START.east(2).south(8).above();
        var result = RetreatOpening.find(START, CONTACT, p -> true,
                (a,b) -> b.getZ() == 0 && b.getX() > 0 && b.getX() <= 2 && b.getY() == 40
                        || b.getX() == 2 && b.getZ() > 0 && b.getY() == 41,
                exit::equals);
        assertEquals(exit, result);
    }

    @Test void noShortcutAcrossRejectedStepOrUnverifiedLanding() {
        assertNull(RetreatOpening.find(START, CONTACT, p -> false, (a,b) -> true, p -> true));
        assertNull(RetreatOpening.find(START, CONTACT, p -> true, (a,b) -> true, p -> false));
        assertNull(RetreatOpening.find(START, CONTACT, p -> true, (a,b) -> true, p -> p.distSqr(START) <= 16));
    }

    @Test void secondAttackerBlocksTheOnlyCorridor() {
        var rear = new HostileObservation("minecraft:zombie", 4, false, false, true,
                2, .5, 40, 2.5, false, 0);
        assertNull(RetreatOpening.find(START, new Snapshot(22, List.of(FRONT, rear)),
                p -> true, (a,b) -> b.getX() == 0 && b.getY() == 40, p -> true));
    }

    @Test void workIsBoundedAndNeverCompetesWithAnActiveFuse() {
        var fuse = new HostileObservation("minecraft:creeper", 4, true, true, true);
        var calls = new AtomicInteger();
        assertNull(RetreatOpening.find(START, new Snapshot(20, List.of(fuse)), p -> true,
                (a,b) -> { fail(); return false; }, p -> true));
        RetreatOpening.find(START, CONTACT, p -> true,
                (a,b) -> { calls.incrementAndGet(); return b.getY() == 40; }, p -> false);
        assertTrue(calls.get() > 0 && calls.get() <= 240);
    }
}
