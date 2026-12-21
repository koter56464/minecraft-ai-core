package dev.mcaicore.autonomy;

import dev.mcaicore.autonomy.HostileThreatPolicy.HostileObservation;
import dev.mcaicore.autonomy.HostileThreatPolicy.Snapshot;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DisengageTest {
    @Test void reactsToVisibleShooterWithoutTreatingDistantZombiesAsArchers() {
        for (String id : List.of("minecraft:skeleton", "minecraft:pillager", "minecraft:blaze")) {
            assertTrue(danger(id, 100, true));
            assertFalse(danger(id, 64, false));
            assertFalse(danger(id, 144, true));
        }
        assertFalse(danger("minecraft:zombie", 64, true));
    }

    @Test void tracksOnlyTheSameVisiblePursuerAndLetsItGoWhenItStops() {
        var before = zombie(1, 2, 0, true);
        var track = HostileThreatPolicy.Pursuit.NONE.update(zombie(0, 2, 0, true), before, 0, 0);
        assertEquals(7, track.id());
        var following = zombie(2, 1.9, -6, true);
        var renewed = track.update(before, following, -6, 0);
        assertTrue(renewed.until() > track.until());
        var hidden = renewed.update(following, zombie(3, 1.8, -6, false), -6, 0);
        assertFalse(hidden.active(3));
        assertFalse(renewed.update(following, zombie(3, 1.8, -22, true), -22, 0).active(3));
        var still = zombie(26, 1.9, -6, true);
        assertFalse(renewed.update(following, still, -6, 0).active(26));
        var seenAgain = hidden.update(following, still, -6, 0);
        assertFalse(seenAgain.active(26));
        assertTrue(seenAgain.update(still, zombie(27, 1.7, -6, true), -6, 0).active(27));
        assertEquals(-1, hidden.update(following, zombie(68, 1.7, -6, true), -6, 0).id());
        var other = new Snapshot(3, List.of(new HostileObservation("minecraft:husk", 49,
                false, false, true, 8, 1, 0, 0, false, 0)));
        assertFalse(renewed.update(following, other, -6, 0).active(3));
        assertEquals(-1, HostileThreatPolicy.Pursuit.NONE.update(before, following, -6, 0).id());
    }

    private Snapshot zombie(long tick, double x, double player, boolean visible) {
        return new Snapshot(tick, List.of(new HostileObservation("minecraft:husk", (x - player) * (x - player),
                false, false, visible, 7, x, 0, 0, false, 0)));
    }

    private boolean danger(String id, double sq, boolean visible) {
        return HostileThreatPolicy.evaluate(20,
                List.of(new HostileObservation(id, sq, false, false, visible))).imminentThreat();
    }

    @Test void prefersSeparationAndDoesNotRunIntoTheSecondMob() {
        var east = new HostileObservation("minecraft:zombie", 4, false, false, true, 1, 2, 0, 0, false, 0);
        var north = new HostileObservation("minecraft:zombie", 4, false, false, true, 2, 0, 0, -2, false, 0);
        var scene = new Snapshot(10, List.of(east, north));
        assertTrue(scene.openingGain(0, 0, -8, 8) > 1);
        assertTrue(scene.openingGain(0, 0, -1, -8) < 0);
        var lane = LocalEscape.disengage(scene, terrain(true), 0, 0, 0);
        assertTrue(lane.dx() < 0 && lane.dz() > 0);
        assertNull(LocalEscape.disengage(scene, terrain(false), 0, 0, 0));
    }

    private LocalEscape.Terrain terrain(boolean walkable) {
        return new LocalEscape.Terrain() {
            public boolean canWalk(double x, double y, double z) { return walkable; }
            public boolean screened(HostileObservation mob, double x, double y, double z) { return false; }
        };
    }
}
