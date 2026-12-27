package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.HostileThreatPolicy.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExposureProbe {
    @Test void unseenEnemyCannotChangeDestinationWithoutOtherEvidence() {
        var empty = new Snapshot(1,List.of());
        var unseen = new Snapshot(1,List.of(
                new HostileObservation("minecraft:zombie",16,false,false,false,77,4,0,0,false,0)));
        assertTrue(empty.safeDestination(12,0,0));
        assertEquals(empty.safeDestination(12,0,0),unseen.safeDestination(12,0,0));
    }
    @Test void observedFuseRemainsUrgent() {
        var fuse = new Snapshot(1,List.of(
                new HostileObservation("minecraft:creeper",16,true,true,false,78,4,0,0,false,7)));
        assertTrue(fuse.assess(20).imminentThreat());
        assertEquals(7,fuse.escapeBudget());
    }
}
