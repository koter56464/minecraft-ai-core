package dev.mcaicore;

import org.junit.jupiter.api.Test;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

/** Local command replay contract, independent of the C3 transport. */
class StageDPendingTest {
    private static final String DIAMOND = "minecraft:diamond";

    @Test
    void replayedCommandIdMustReturnCurrentStateWithoutResettingCounters() throws Exception {
        class World implements WorldPort {
            private final Map<String,Integer> inv = new HashMap<>();
            @Override public Map<String,Integer> inventorySnapshot() { return Map.copyOf(inv); }
            @Override public int inventoryCount(String item) { return inv.getOrDefault(item, 0); }
            @Override public boolean hasUsablePickaxe() { return true; }
            @Override public boolean isGuardSafetyRestored() { return false; }
            @Override public void stopTaskMovement() { }
            @Override public void pauseTaskMovement() { }
            @Override public void resumeOrReplanTaskMovement() { }
            @Override public void stopAllMovement() { }
            @Override public void performGuardStep() { }
        }
        World w = new World();
        CoreEngine c = new CoreEngine(w);
        Method idempotent = CoreEngine.class.getMethod("startMiningIdempotent",
                String.class, String.class, int.class, int.class);
        String cmd = "remote-command-0001";
        CoreEngine.StartResult first = (CoreEngine.StartResult)
                idempotent.invoke(c, cmd, DIAMOND, 10, 50);
        assertEquals(CoreEngine.StartOutcome.ACCEPTED, first.outcome());
        w.inv.put(DIAMOND, 2);
        c.onVerifiedMiningPickup(DIAMOND);
        c.tick();
        CoreEngine.TaskReport beforeReplay = c.report();

        CoreEngine.StartResult replay = (CoreEngine.StartResult)
                idempotent.invoke(c, cmd, DIAMOND, 10, 50);
        assertEquals(CoreEngine.StartOutcome.ACCEPTED, replay.outcome(),
                "An accepted replay must return the original command's state, not BUSY");
        assertEquals(first.token().taskId(), replay.token().taskId());
        assertEquals(beforeReplay, c.report(), "Replayed commandId must not reset progress");
        assertEquals(2, c.confirmedMined(DIAMOND));
        assertEquals(1, c.elapsedTicks());

        CoreEngine.StartResult other = (CoreEngine.StartResult)
                idempotent.invoke(c, "remote-command-0002", DIAMOND, 10, 50);
        assertEquals(CoreEngine.StartOutcome.BUSY, other.outcome(),
                "A distinct commandId must not steal the running task");
        assertNull(c.startMiningIdempotent(cmd, DIAMOND, 10, 500).token());
        c.setHumanHold(ControlManager.HumanHold.EMERGENCY_STOP);
        assertNull(c.startMiningIdempotent(cmd, DIAMOND, 10, 50).token());
        c.setHumanHold(ControlManager.HumanHold.NONE);
        assertEquals(CoreEngine.StopResult.ACCEPTED, c.stopTask(first.token()));
        assertNull(c.startMiningIdempotent(cmd, DIAMOND, 10, 50).token());
        assertNull(c.currentToken());
        assertEquals(CoreEngine.StartOutcome.ACCEPTED,
                c.startMiningIdempotent("remote-command-0002", DIAMOND, 10, 50).outcome());
        assertNull(c.startMiningIdempotent(cmd, DIAMOND, 10, 50).token());
    }
}
