package dev.mcaicore.autonomy;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcaicore.Flight;
import dev.mcaicore.autonomy.ActionCostModel.FailureCooldownMap;
import dev.mcaicore.autonomy.DecisionDiagnostics.IdleReason;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

final class ActionCostModelTest {

    @Test
    void openBlockBeatsWallBlockedCloserBlock() {
        var behindWall = ActionCostModel.evaluateBlock(4.0, 0, false, true, 12.0, false, false, false, 0.0, 1.0);
        var openSlightlyFarther = ActionCostModel.evaluateBlock(6.0, 0, false, false, 12.0, false, false, false, 0.0, 1.0);
        assertTrue(openSlightlyFarther.total() < behindWall.total(),
                "Open block (" + openSlightlyFarther.total() + ") should beat wall-blocked (" + behindWall.total() + ")");
    }

    @Test
    void clusterCohesionKeepsSameTreeBeforeJumpingFar() {
        var sameTrunk = ActionCostModel.evaluateBlock(2.0, 3, true, false, 8.0, true, true, false, 0.0, 1.0);
        var farTrunk = ActionCostModel.evaluateBlock(12.0, 0, false, false, 8.0, false, false, false, 0.0, 1.0);
        assertTrue(sameTrunk.total() < farTrunk.total());
    }

    @Test
    void nearOpenCowBeatsFarCowAndHysteresisSwitchesOnlyOnMaterialGain() {
        var nearCow = ActionCostModel.evaluateMob(5.0, 0, false, 10.0, 7.0, 8, 0.0, 1.0);
        var farCow = ActionCostModel.evaluateMob(25.0, 0, false, 10.0, 7.0, 8, 0.0, 1.0);
        assertTrue(nearCow.total() < farCow.total());
        assertTrue(ActionCostModel.shouldSwitchTarget(farCow.total(), nearCow.total()),
                "Should switch from 25b cow to 5b cow");
        assertFalse(ActionCostModel.shouldSwitchTarget(nearCow.total(), nearCow.total() * 0.90),
                "Should NOT oscillate on minor 10% difference");
    }

    @Test
    void failureCooldownBacksOffExponentiallyAndReleasesWhenMobMoves() {
        var map = new FailureCooldownMap<String>();
        map.recordFailure("cow1", 100, 10.0, 64.0, 10.0);
        assertTrue(map.isOnCooldown("cow1", 150, 10.5, 64.0, 10.5, 3.0));
        assertFalse(map.isOnCooldown("cow1", 180, 10.5, 64.0, 10.5, 3.0), "Base TTL is 80t");
        assertTrue(map.successProbability("cow1", 180) < 1.0);
        // Moving > 3 blocks away releases cooldown early
        map.recordFailure("cow2", 100, 10.0, 64.0, 10.0);
        assertFalse(map.isOnCooldown("cow2", 110, 15.0, 64.0, 10.0, 3.0),
                "Mob stepping out of obstacle should release cooldown early");
    }

    @Test
    void repeatedObservationsOfOneMoveReleaseOnlyOneFailure() {
        var map = new FailureCooldownMap<String>();
        map.recordFailure("cow", 10, 0, 0, 0);
        map.recordFailure("cow", 100, 0, 0, 0);
        assertFalse(map.isOnCooldown("cow", 101, 4, 0, 0, 3));
        double remaining = map.peekSuccessProbability("cow", 101);
        assertTrue(remaining < 1);
        for (int tick = 102; tick < 120; tick++) {
            assertFalse(map.isOnCooldown("cow", tick, 4, 0, 0, 3));
            assertEquals(remaining, map.peekSuccessProbability("cow", tick));
        }
    }

    @Test
    void expiredHistoryCannotExtendNewFailureWithoutAScoringPass() {
        var map = new FailureCooldownMap<String>();
        map.recordFailure("drop", 10);
        assertEquals(1.0, map.peekSuccessProbability("drop", 1500));
        map.recordFailure("drop", 1500);
        assertTrue(map.isOnCooldown("drop", 1579));
        assertFalse(map.isOnCooldown("drop", 1580));
    }

    @Test
    void scoringAPreviewDoesNotPruneFailureHistory() {
        var map = new FailureCooldownMap<String>();
        map.recordFailure("ore", 100);
        assertEquals(map.successProbability("ore", 120), map.peekSuccessProbability("ore", 120));
        assertEquals(1.0, map.peekSuccessProbability("ore", 1500));
        assertEquals(1, map.size());
        assertEquals(1.0, map.successProbability("ore", 1500));
        assertEquals(0, map.size());
    }

    @Test
    void idleTrackerRunLengthEncodesContiguousIdleStreaks() {
        List<String> events = new ArrayList<>();
        Flight.attach(new Flight.Sink() {
            @Override public long record(String kind, String source, long parent, Object[] fields) {
                events.add(kind + ":" + source + ":" + fields[1] + ":" + fields[7]);
                return events.size();
            }
            @Override public void fault() {}
        });
        try {
            var tracker = new DecisionDiagnostics.IdleTracker("test");
            tracker.idle(10, IdleReason.CHUNK_SCAN_SLICE, "scan");
            tracker.idle(11, IdleReason.CHUNK_SCAN_SLICE, "scan");
            tracker.idle(12, IdleReason.CHUNK_SCAN_SLICE, "scan");
            assertEquals(0, events.size(), "RLE emits nothing while streak continues");
            tracker.active(13);
            assertEquals(1, events.size(), "Emits exactly 1 summary when idle streak ends");
            assertTrue(events.getFirst().contains("CHUNK_SCAN_SLICE:3"));
        } finally {
            Flight.attach(null);
        }
    }

    @Test void longFailureHistoryRemainsBounded() {
        var map = new FailureCooldownMap<Integer>();
        for (int i=0; i<1_000_000; i++) map.recordFailure(i, i);
        assertEquals(512, map.size());
        assertTrue(map.isOnCooldown(999999, 1000000));
        assertFalse(map.isOnCooldown(0, 1000000));
    }
}
