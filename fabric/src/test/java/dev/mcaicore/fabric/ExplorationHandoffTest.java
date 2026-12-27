package dev.mcaicore.fabric;

import dev.mcaicore.BaritonePort;
import dev.mcaicore.BlockValidationPort;
import dev.mcaicore.ControlManager;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.GuardPort;
import dev.mcaicore.SafetyReading;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.autonomy.ItemRecipe;
import dev.mcaicore.autonomy.ResourceDependencyPlanner;
import dev.mcaicore.autonomy.UniversalGoalMission;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ExplorationHandoffTest {
    private static CoreEngine settledEngine() {
        GuardPort port = (GuardPort) Proxy.newProxyInstance(
                ExplorationHandoffTest.class.getClassLoader(), new Class<?>[]{GuardPort.class},
                (p, m, args) -> switch (m.getName()) {
                    case "inventorySnapshot" -> Map.of();
                    case "hasUsablePickaxe", "isGuardSafetyRestored" -> true;
                    case "readSafety" -> new SafetyReading(true, false, false, 300, 300,
                            20, true, true, false, true, false, true);
                    default -> m.getReturnType() == boolean.class ? false : m.getReturnType() == int.class ? 0 : null;
                });
        BaritonePort baritone = (BaritonePort) Proxy.newProxyInstance(
                ExplorationHandoffTest.class.getClassLoader(), new Class<?>[]{BaritonePort.class},
                (p, m, args) -> m.getReturnType() == boolean.class ? false : StatusSnapshot.BaritoneStatus.INACTIVE);
        var engine = new CoreEngine(port, baritone, id -> new BlockValidationPort.Block(false, 1.0f));
        new ControlManager(engine, port);
        for (int t = 0; t < CoreEngine.SETTLE_TICKS + 2; t++) {
            engine.observeWorldTick("sess-exp", new CoreEngine.WorldTick(
                    true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            engine.tick();
        }
        return engine;
    }

    @Test void explorationArrivalReplansAndStartsNextLegOnSameTick() {
        var engine = settledEngine();
        var planCalls = new AtomicInteger();
        var exploreCalls = new AtomicInteger();
        var sourcesVisible = new AtomicBoolean(false);
        var beginStepCalls = new AtomicInteger();
        UniversalGoalMission.Actuator actuator = new UniversalGoalMission.Actuator() {
            @Override public Map<String, Integer> inventorySnapshot() { return Map.of(); }
            @Override public boolean hasNearbyCraftingTable() { return false; }
            @Override public Predicate<ItemRecipe.GatherSource> availableSources(int radius, String target) {
                planCalls.incrementAndGet();
                return s -> sourcesVisible.get();
            }
            @Override public UniversalGoalMission.StepTickResult exploreForSources(int radius, long tick) {
                int call = exploreCalls.incrementAndGet();
                // Leg 1 runs on tick 0, completes on tick 1 -> same tick must replan and start leg 2.
                if (call == 2) return UniversalGoalMission.StepTickResult.COMPLETED;
                // Leg 2 completes on tick 2 with sources now visible -> same tick transitions to EXECUTING.
                if (call == 4) {
                    sourcesVisible.set(true);
                    return UniversalGoalMission.StepTickResult.COMPLETED;
                }
                return UniversalGoalMission.StepTickResult.RUNNING;
            }
            @Override public void beginStep(ResourceDependencyPlanner.PlanStep step, int radius, long tick) {
                beginStepCalls.incrementAndGet();
            }
            @Override public UniversalGoalMission.StepTickResult tickStep(ResourceDependencyPlanner.PlanStep step, long tick) {
                return UniversalGoalMission.StepTickResult.RUNNING;
            }
            @Override public void pause() { }
            @Override public void stop() { }
        };
        var mission = new UniversalGoalMission(engine, actuator, msg -> { });
        var snap = engine.statusSnapshot();
        assertTrue(mission.start(snap.sessionId(), snap.controlEpoch(), "oak_log", 1, 48));
        planCalls.set(0);

        // Tick 0: plan fails -> starts leg 1.
        engine.observeWorldTick("sess-exp", new CoreEngine.WorldTick(
                true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
        mission.tick();
        assertEquals(1, planCalls.get());
        assertEquals(1, exploreCalls.get());

        // Tick 1: leg 1 completes -> same tick replans (2) and starts leg 2 (3) without 1-tick dead gap!
        engine.observeWorldTick("sess-exp", new CoreEngine.WorldTick(
                true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
        mission.tick();
        assertEquals(2, planCalls.get());
        assertEquals(3, exploreCalls.get());
        assertEquals(UniversalGoalMission.Phase.PLANNING, mission.state().phase());

        // Tick 2: leg 2 completes with oak visible -> same tick replans (3) and begins EXECUTING!
        engine.observeWorldTick("sess-exp", new CoreEngine.WorldTick(
                true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
        mission.tick();
        assertEquals(3, planCalls.get());
        assertEquals(UniversalGoalMission.Phase.EXECUTING, mission.state().phase());
        assertEquals(1, beginStepCalls.get());
    }

    @Test void doubleImmediateExplorationCompletionRemainsBoundedInPlanning() {
        var engine = settledEngine();
        var exploreCalls = new AtomicInteger();
        var beginStepCalls = new AtomicInteger();
        UniversalGoalMission.Actuator actuator = new UniversalGoalMission.Actuator() {
            @Override public Map<String, Integer> inventorySnapshot() { return Map.of(); }
            @Override public boolean hasNearbyCraftingTable() { return false; }
            @Override public Predicate<ItemRecipe.GatherSource> availableSources(int radius, String target) {
                return s -> false;
            }
            @Override public UniversalGoalMission.StepTickResult exploreForSources(int radius, long tick) {
                exploreCalls.incrementAndGet();
                return UniversalGoalMission.StepTickResult.COMPLETED;
            }
            @Override public void beginStep(ResourceDependencyPlanner.PlanStep step, int radius, long tick) {
                beginStepCalls.incrementAndGet();
            }
            @Override public UniversalGoalMission.StepTickResult tickStep(ResourceDependencyPlanner.PlanStep step, long tick) {
                return UniversalGoalMission.StepTickResult.RUNNING;
            }
            @Override public void pause() { }
            @Override public void stop() { }
        };
        var mission = new UniversalGoalMission(engine, actuator, msg -> { });
        var snap = engine.statusSnapshot();
        assertTrue(mission.start(snap.sessionId(), snap.controlEpoch(), "oak_log", 1, 48));

        engine.observeWorldTick("sess-exp", new CoreEngine.WorldTick(
                true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
        mission.tick();
        // Strictly bounded to 2 iterations per tick and never falls through into EXECUTING.
        assertEquals(2, exploreCalls.get());
        assertEquals(0, beginStepCalls.get());
        assertEquals(UniversalGoalMission.Phase.PLANNING, mission.state().phase());
    }
}
