package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.HostileThreatPolicy.HostileObservation;
import dev.mcaicore.autonomy.HostileThreatPolicy.Snapshot;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class EscapeCourseTest {
    @Test void starvingRetreatDoesNotBounceBetweenTrailSamplesAfterTheLastPursuerDies() {
        var trail = List.of(origin.north(12), origin.south(12));
        var home = origin.east(15).above(5);
        assertEquals(home, FabricWorldPort.recoveryExit(origin, home, trail, true, true, true, p -> true));
        assertNull(FabricWorldPort.recoveryExit(origin, home, trail, true, true, true, p -> !p.equals(home)));
        assertNull(FabricWorldPort.recoveryExit(origin, null, trail, true, true, true, p -> true));
        assertEquals(trail.getFirst(), FabricWorldPort.recoveryExit(origin, home, trail, true, true, false,
                p -> !p.equals(home)));
        assertEquals(trail.getFirst(), FabricWorldPort.recoveryExit(origin, home, trail, true, false, false, p -> true));
        assertEquals(trail.getFirst(), FabricWorldPort.recoveryExit(origin, home, trail, false, true, false, p -> true));
    }

    @Test void reacquireAnApproachingStragglerBeforeThePlayerDigsIn() {
        course.rememberPack(new Snapshot(10, List.of(actor(2, 1, "husk"), actor(5, 1, "husk"))));
        var far = new Snapshot(1100, List.of(actor(2, 10, "husk")));
        var nearer = new Snapshot(1101, List.of(actor(2, 9, "husk")));
        assertFalse(course.intercept(far, new Snapshot(1101, far.observations())));
        assertTrue(course.intercept(far, nearer));
        var dest = course.select(origin, origin, nearer, false, p -> p);
        assertNotNull(dest);
        assertTrue(dest.distSqr(origin) > 20 * 20);
        assertTrue(course.known(2, 1300));
        assertFalse(course.known(22, 1300));
        assertFalse(course.known(2, 2302));
        course.clear();
        assertFalse(course.known(2, 1101));
    }

    @Test void onlyAnticipateClosingMembersOfThePreviousPack() {
        var old = new Snapshot(10, List.of(actor(2, 1, "husk"), actor(5, 1, "husk")));
        var far = new Snapshot(100, List.of(actor(2, 7, "husk")));
        var approaching = new Snapshot(101, List.of(actor(2, 6, "husk")));
        assertFalse(course.intercept(far, approaching));
        course.rememberPack(old);
        assertFalse(course.intercept(far, new Snapshot(101, List.of(actor(3, 5, "husk")))));
        assertFalse(course.intercept(far, new Snapshot(108, approaching.observations())));
        assertFalse(course.intercept(approaching, new Snapshot(102, far.observations())));
        assertFalse(course.intercept(far, new Snapshot(101, List.of(
                new HostileObservation("minecraft:husk", 30, false, false, false, 2, 1, 0, 0, false, 0)))));
        assertTrue(course.intercept(far, approaching));
        assertFalse(course.intercept(far, approaching));
        assertFalse(course.intercept(new Snapshot(1301, far.observations()), new Snapshot(1302, approaching.observations())));
        course.clear();
        assertFalse(course.intercept(far, approaching));
    }
    @Test void requireTheChosenLandingOnlyForAFreshEscape() {
        assertFalse(course.needsLanding(30));
        course.issued(origin, origin.north(12), 30);
        assertTrue(course.needsLanding(85));
        assertFalse(course.needsLanding(151));
        course.exposed(new Snapshot(155, List.of(actor(7, 0, "skeleton"))));
        assertTrue(course.needsLanding(160));
        course.clear();
        assertFalse(course.needsLanding(161));
    }
    @Test void onlyTheSeenShooterCanExtendTheRetreat() {
        var near = actor(8, 0, "skeleton");
        var same = new HostileObservation("minecraft:skeleton", 15*15, false, false, true,
                near.entityId(), 1, 0, 0, false, 0);
        var hidden = new HostileObservation("minecraft:skeleton", 13*13, false, false, false,
                near.entityId(), 1, 0, 0, false, 0);
        assertFalse(course.exposed(new Snapshot(20, List.of(same))));
        assertTrue(course.exposed(new Snapshot(21, List.of(near))));
        assertTrue(course.exposed(new Snapshot(22, List.of(same))));
        assertFalse(course.exposed(new Snapshot(23, List.of(actor(15, 0, "skeleton")))));
        assertFalse(course.exposed(new Snapshot(24, List.of(hidden))));
        assertFalse(course.exposed(new Snapshot(102, List.of(same))));
        assertTrue(course.exposed(new Snapshot(103, List.of(near))));
        course.clear();
        assertFalse(course.exposed(new Snapshot(104, List.of(same))));
    }

    private final EscapeCourse course = new EscapeCourse();
    private final BlockPos origin = new BlockPos(-11, 64, 32);

    private HostileObservation actor(int dx, int dz, String type) {
        return new HostileObservation("minecraft:" + type, dx * dx + dz * dz, type.equals("creeper"),
                false, true, dx, origin.getX() + dx + .5, origin.getY(), origin.getZ() + dz + .5, false, 0);
    }

    @Test void opensDistanceFromBothSidesAndRejectsBadLandings() {
        var attack = new Snapshot(20, List.of(actor(-2, -2, "husk"), actor(2, -2, "husk")));
        var dest = course.select(origin, origin, attack, false, p -> p.getX() == origin.getX() ? null : p);
        assertNotNull(dest);
        assertTrue(dest.getZ() > origin.getZ() + 10);
        assertTrue(attack.safeDestination(dest.getX()+.5, dest.getY(), dest.getZ()+.5));
        assertNull(course.select(origin, origin, attack, true, p -> null));
    }

    @Test void offsetsTheReturnOnceClearAndForgetsOldHeading() {
        course.issued(origin, origin.east(15), 100);
        var mob = actor(-17, 0, "husk");
        var next = new Snapshot(150, List.of(mob));
        var turn = course.select(origin, null, next, true, p -> p);
        assertTrue(Math.abs(turn.getZ() - origin.getZ()) >= 8);
        assertTrue(turn.getX() > origin.getX());
        assertEquals(origin.east(26), course.select(origin, null, new Snapshot(221, List.of(mob)), true, p -> p));
        course.clear();
        assertEquals(origin.east(26), course.select(origin, null, next, true, p -> p));
    }

    @Test void neverCompetesWithBlastRangedOrOrdinaryDuels() {
        for (String type : List.of("creeper", "skeleton", "zombie")) {
            var snapshot = new Snapshot(20, List.of(actor(-2, 0, type)));
            assertNull(course.select(origin, null, snapshot, !type.equals("zombie"), p -> fail()));
        }
        assertNull(course.select(origin, null, new Snapshot(30, List.of()), true, p -> fail()));
    }

    @Test void neverBypassesBoundsOrSpendsMoreThanTwelveColumns() {
        var calls = new AtomicInteger();
        var home = origin.west(85);
        var attack = new Snapshot(20, List.of(actor(-4, 0, "husk")));
        assertNull(course.select(origin, home, attack, true, p -> {
            assertTrue(ExecutionBounds.contains(home, p));
            calls.incrementAndGet();
            return null;
        }));
        assertTrue(calls.get() > 0 && calls.get() <= 12);
    }
}
