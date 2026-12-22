package dev.mcaicore.fabric;

import dev.mcaicore.BaritonePort;
import dev.mcaicore.BlockValidationPort;
import dev.mcaicore.ControlManager;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.GuardPlan;
import dev.mcaicore.GuardPort;
import dev.mcaicore.SafetyReading;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.SurvivalGuard;
import dev.mcaicore.autonomy.FoodChainPolicy;
import dev.mcaicore.autonomy.FoodPolicy;
import dev.mcaicore.autonomy.RecipeCatalog;
import dev.mcaicore.autonomy.ResourceDependencyPlanner;
import dev.mcaicore.autonomy.UniversalGoalMission;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.helpers.NOPLogger;

import static org.junit.jupiter.api.Assertions.*;

final class FoodSurvivalTest {
    @Test void exhaustedResumedForageGetsBoundedFreshLegs() {
        assertEquals(6, FoodSurvivalExecutor.resumedSearchAttempts(9,true));
        assertEquals(4, FoodSurvivalExecutor.resumedSearchAttempts(4,true));
        assertEquals(0, FoodSurvivalExecutor.resumedSearchAttempts(9,false));
    }
    @Test
    void suspendedHuntDoesNotRestartOnTheBankButRealHungerAndBackoffSurvive() {
        var policy = new FoodChainPolicy();
        var request = new FoodChainPolicy.Observation(true,true,false,false,20,20,12,6,0,false,4,4,2119);
        var bank = new FoodChainPolicy.Observation(true,true,false,false,20,17,12,6,0,false,0,0,2270);
        var hungry = new FoodChainPolicy.Observation(true,true,false,false,10,17,12,6,0,false,0,0,2271);
        assertTrue(policy.evaluate(request).shouldAcquire());
        assertFalse(FoodSurvivalCoordinator.evaluateSupply(policy, bank, true).shouldAcquire());
        assertFalse(policy.needsFood());
        assertTrue(FoodSurvivalCoordinator.evaluateSupply(policy, hungry, true).shouldAcquire());
        policy.noteExhausted(2271, 200);
        var later = new FoodChainPolicy.Observation(true,true,false,false,20,17,12,6,0,false,0,0,2272);
        assertTrue(FoodSurvivalCoordinator.evaluateSupply(policy, later, true).inCooldown());
        assertTrue(policy.isInCooldown(2300));
    }


    @Test
    void foodPolicyScoresCleanSupplyAndConvertiblePotentialLikeAltoClef() {
        var candidates = List.of(
                new FoodPolicy.FoodCandidate(0, true, "minecraft:rotten_flesh", 4, 0.8f, true, 5),
                new FoodPolicy.FoodCandidate(1, true, "minecraft:golden_apple", 4, 9.6f, false, 2),
                new FoodPolicy.FoodCandidate(2, true, "minecraft:beef", 3, 1.8f, false, 2),
                new FoodPolicy.FoodCandidate(10, false, "minecraft:bread", 5, 6.0f, false, 1));
        assertEquals(11, FoodPolicy.calculateCleanFoodScore(candidates));

        // 2 raw beef -> 16 cooked potential (+10 upside over 6 raw) + 5 bread + 15 from 1 hay_block = 36.
        int potential = FoodPolicy.calculateFoodPotential(candidates, Map.of(
                "minecraft:beef", 2,
                "minecraft:bread", 1,
                "minecraft:hay_block", 1));
        assertEquals(36, potential);

        // RecipeCatalog includes hay_block -> 9x wheat conversion.
        var wheatPlan = new ResourceDependencyPlanner().plan("bread", 1, Map.of("minecraft:hay_block", 1), true);
        assertTrue(wheatPlan.ok(), wheatPlan.failureReason());
        assertEquals("minecraft:wheat", wheatPlan.steps().getFirst().outputItem());
        assertEquals("minecraft:bread", wheatPlan.steps().getLast().outputItem());
    }

    @Test
    void foodChainPolicyLatchesUntilTargetReserveAndYieldsToDangerOrCooldown() {
        var chain = new FoodChainPolicy();

        // Full food & 0 min reserve -> no acquisition needed.
        var idleFull = chain.evaluate(new FoodChainPolicy.Observation(
                true, true, false, false, 20, 20.0f, 12, 6, 0, false, 0, 16, 1));
        assertFalse(idleFull.shouldAcquire());

        // Hungry without clean food -> latches needsFood until target reserve (16).
        var hungry = chain.evaluate(new FoodChainPolicy.Observation(
                true, true, false, false, 10, 20.0f, 12, 6, 0, false, 0, 16, 2));
        assertTrue(hungry.shouldAcquire());
        assertTrue(hungry.needsFoodLatched());

        // Partial pickup (6 < 16) eaten above threshold (food=13) stays latched to replenish reserve.
        var partial = chain.evaluate(new FoodChainPolicy.Observation(
                true, true, false, false, 13, 20.0f, 12, 6, 6, true, 0, 16, 3));
        assertTrue(partial.shouldAcquire());
        assertTrue(partial.needsFoodLatched());

        // Yields while SurvivalGuard is actively eating or in danger without clearing the latch.
        var eating = chain.evaluate(new FoodChainPolicy.Observation(
                true, true, false, true, 10, 20.0f, 12, 6, 6, true, 0, 16, 4));
        assertFalse(eating.shouldAcquire());
        assertTrue(eating.needsFoodLatched());

        // Satisfied at target reserve -> clears latch.
        var done = chain.evaluate(new FoodChainPolicy.Observation(
                true, true, false, false, 16, 20.0f, 12, 6, 16, true, 0, 16, 5));
        assertFalse(done.shouldAcquire());
        assertFalse(done.needsFoodLatched());

        // Exhaustion cooldown blocks immediate retry until cooldown expires.
        chain.noteExhausted(10, 50);
        var cooled = chain.evaluate(new FoodChainPolicy.Observation(
                true, true, false, false, 10, 20.0f, 12, 6, 0, false, 0, 16, 20));
        assertFalse(cooled.shouldAcquire());
        assertTrue(cooled.inCooldown());

        var afterCooldown = chain.evaluate(new FoodChainPolicy.Observation(
                true, true, false, false, 10, 20.0f, 12, 6, 0, false, 0, 16, 60));
        assertTrue(afterCooldown.shouldAcquire());
    }

    @Test
    void survivalGuardAllowsProactiveFoodAcquisitionWhileStarvingAndStillRetreatsOnLowHealth() {
        var food = new AtomicInteger(5);
        var health = new AtomicReference<>(20.0f);
        var hasFood = new AtomicBoolean(false);
        var proactiveAllowed = new AtomicBoolean(true);

        GuardPort port = (GuardPort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{GuardPort.class}, (p, m, args) -> switch (m.getName()) {
                    case "inventorySnapshot" -> Map.of();
                    case "hasUsablePickaxe", "isGuardSafetyRestored" -> true;
                    case "readSafety" -> new SafetyReading(true, false, false, 300, 300,
                            food.get(), hasFood.get(), true, false, true, false, true);
                    default -> m.getReturnType() == boolean.class ? false : m.getReturnType() == int.class ? 0 : null;
                });
        BaritonePort baritone = (BaritonePort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{BaritonePort.class}, (p, m, args) ->
                        m.getReturnType() == boolean.class ? false : StatusSnapshot.BaritoneStatus.INACTIVE);

        var engine = new CoreEngine(port, baritone, id -> new BlockValidationPort.Block(false, 1.0f));
        var control = new ControlManager(engine, port);
        var guard = new SurvivalGuard(control, port,
                () -> new SurvivalGuard.Reading(port.readSafety(), false, false, health.get(), false),
                () -> AiCoreConfig.defaults().survivalPolicy(proactiveAllowed.get()));

        // Starving with proactive acquisition enabled -> Guard stays SAFE so food acquisition can run.
        assertEquals(GuardPlan.Action.NONE, guard.tick(engine::tick, false).plan().action());
        assertEquals(ControlManager.Authority.NONE, control.owner());

        // Once food enters inventory -> Guard immediately eats!
        hasFood.set(true);
        assertEquals(GuardPlan.Action.EAT_FOOD, guard.tick(engine::tick, false).plan().action());
        assertEquals(ControlManager.Authority.GUARD, control.owner());

        // Low health always retreats regardless of proactive food setting.
        hasFood.set(false);
        health.set(5.0f);
        assertEquals(GuardPlan.Action.RETREAT, guard.tick(engine::tick, false).plan().action());
    }

    @Test
    void foodCoordinatorRunsIdlePreemptsAndResumesGoalAndHonorsHumanStop() {
        Map<String, Integer> inv = new HashMap<>();
        var food = new AtomicInteger(20);
        var cleanScore = new AtomicInteger(0);
        var eating = new AtomicBoolean(false);
        var stepGatherCalls = new AtomicInteger(0);
        var configRef = new AtomicReference<>(AiCoreConfig.defaults());

        GuardPort port = (GuardPort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{GuardPort.class}, (p, m, args) -> switch (m.getName()) {
                    case "inventorySnapshot" -> Map.copyOf(inv);
                    case "hasUsablePickaxe", "isGuardSafetyRestored" -> true;
                    case "readSafety" -> new SafetyReading(true, false, false, 300, 300,
                            food.get(), cleanScore.get() > 0, true, false, true, false, true);
                    default -> m.getReturnType() == boolean.class ? false : m.getReturnType() == int.class ? 0 : null;
                });
        BaritonePort baritone = (BaritonePort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{BaritonePort.class}, (p, m, args) ->
                        m.getReturnType() == boolean.class ? false : StatusSnapshot.BaritoneStatus.INACTIVE);

        var engine = new CoreEngine(port, baritone, id -> new BlockValidationPort.Block(false, 1.0f));
        var control = new ControlManager(engine, port);
        for (int t = 0; t < CoreEngine.SETTLE_TICKS + 2; t++) {
            tickEngine(engine, false);
        }

        FoodSurvivalCoordinator.Port foodPort = new FoodSurvivalCoordinator.Port() {
            @Override public boolean isEatingFood() { return eating.get(); }
            @Override public int foodLevel() { return food.get(); }
            @Override public float health() { return 20.0f; }
            @Override public int cleanFoodScore() { return cleanScore.get(); }
            @Override public void begin(long tick) { }
            @Override public StepTickResult tick(long tick, int targetFoodUnits) {
                if (stepGatherCalls.incrementAndGet() >= 2) {
                    cleanScore.set(targetFoodUnits);
                    food.set(18);
                    return StepTickResult.COMPLETED;
                }
                return StepTickResult.RUNNING;
            }
            @Override public void pause() { }
            @Override public void stop() { }
        };

        var coordinator = new FoodSurvivalCoordinator(
                engine, foodPort, configRef::get, () -> true, () -> { }, NOPLogger.NOP_LOGGER);

        UniversalGoalMission.Actuator goalActuator = new UniversalGoalMission.Actuator() {
            @Override public Map<String, Integer> inventorySnapshot() { return Map.copyOf(inv); }
            @Override public boolean hasNearbyCraftingTable() { return false; }
            @Override public void beginStep(ResourceDependencyPlanner.PlanStep step, int radius, long tick) { }
            @Override public StepTickResult tickStep(ResourceDependencyPlanner.PlanStep step, long tick) {
                if (step.kind() == ResourceDependencyPlanner.StepKind.GATHER_BLOCK
                        || step.kind() == ResourceDependencyPlanner.StepKind.CRAFT_2X2) {
                    inv.merge(step.outputItem(), step.targetAmount(), Integer::sum);
                }
                return StepTickResult.COMPLETED;
            }
            @Override public void pause() { }
            @Override public void stop() { }
        };
        var mission = new UniversalGoalMission(engine, goalActuator, msg -> { });
        mission.setSurvivalBusySupplier(coordinator::isBusy);

        // 1. Idle food acquisition when hungry with no food.
        food.set(9);
        for (int t = 1; t <= 10; t++) {
            tickEngine(engine, false);
            coordinator.tick(t, mission, false, false, false);
        }
        assertFalse(coordinator.active());
        assertEquals(16, cleanScore.get());
        assertEquals(ControlManager.Authority.NONE, control.owner());

        // 2. Mission runs, then food drops to 8 with 0 food -> preempts mission, replenishes, and resumes mission!
        cleanScore.set(0);
        stepGatherCalls.set(0);
        food.set(20);
        var snap = engine.statusSnapshot();
        assertTrue(mission.start(snap.sessionId(), snap.controlEpoch(), "oak_planks", 4, 16));
        tickEngine(engine, false);
        mission.tick();
        assertTrue(mission.owns(engine.statusSnapshot()));

        food.set(8);
        for (int t = 11; t < 100 && (mission.active() || coordinator.active()); t++) {
            tickEngine(engine, false);
            coordinator.tick(t, mission, false, false, false);
            mission.tick();
        }
        assertEquals(UniversalGoalMission.Phase.SUCCEEDED, mission.state().phase());
        assertEquals(16, cleanScore.get());

        // 3. Human F8 cancels active food acquisition and F9 never auto-restarts while hold was cleared?
        // Verify F8 cancels cleanly and keeps HUMAN hold until F9.
        cleanScore.set(0);
        stepGatherCalls.set(0);
        food.set(8);
        for (int t = 100; t < 130 && !coordinator.active(); t++) {
            tickEngine(engine, false);
            coordinator.tick(t, mission, false, false, false);
        }
        assertTrue(coordinator.active());
        var stop = control.humanStop("TEST_F8");
        assertEquals(ControlManager.TransitionKind.HUMAN_STOP, stop.kind());
        coordinator.cancel("HUMAN_STOP");
        assertFalse(coordinator.active());
        assertEquals(ControlManager.Authority.HUMAN, control.owner());
    }

    @Test
    void hudSummaryReflectsFoodActivityTargetAndProgress() {
        HudTestLanguage.withEnglish(this::assertFoodHudSummary);
    }

    private void assertFoodHudSummary() {
        var reads = new AtomicInteger();
        var configRef = new AtomicReference<>(AiCoreConfig.defaults());
        var food = new AtomicInteger(8);
        var cleanScore = new AtomicInteger(0);
        GuardPort port = (GuardPort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{GuardPort.class}, (p, m, args) -> switch (m.getName()) {
                    case "inventorySnapshot" -> Map.of();
                    case "hasUsablePickaxe", "isGuardSafetyRestored" -> true;
                    case "readSafety" -> new SafetyReading(true, false, false, 300, 300,
                            food.get(), true, true, false, true, false, true);
                    default -> m.getReturnType() == boolean.class ? false : m.getReturnType() == int.class ? 0 : null;
                });
        BaritonePort baritone = (BaritonePort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{BaritonePort.class}, (p, m, args) ->
                        m.getReturnType() == boolean.class ? false : StatusSnapshot.BaritoneStatus.INACTIVE);
        var engine = new CoreEngine(port, baritone, id -> new BlockValidationPort.Block(false, 1.0f));
        for (int t = 0; t < CoreEngine.SETTLE_TICKS + 2; t++) {
            tickEngine(engine, false);
        }

        FoodSurvivalCoordinator.Port foodPort = new FoodSurvivalCoordinator.Port() {
            @Override public boolean isEatingFood() { return false; }
            @Override public int foodLevel() { return food.get(); }
            @Override public float health() { return 20.0f; }
            @Override public int cleanFoodScore() { reads.incrementAndGet(); return cleanScore.get(); }
            @Override public void begin(long tick) { }
            @Override public StepTickResult tick(long tick, int targetFoodUnits) { return StepTickResult.RUNNING; }
            @Override public void pause() { }
            @Override public void stop() { }
            @Override public String activityLabel() { return "Hunting"; }
            @Override public String targetLabel() { return "cow"; }
        };
        var coordinator = new FoodSurvivalCoordinator(
                engine, foodPort, configRef::get, () -> false, () -> { }, NOPLogger.NOP_LOGGER);

        food.set(20);
        cleanScore.set(20);
        coordinator.tick(0, null, false, false, false);
        assertEquals(1, reads.get(), "one food inventory observation per idle decision");
        food.set(8);
        cleanScore.set(0);
        assertNull(coordinator.hudSummary());
        for (int t = 1; t <= 10 && !coordinator.active(); t++) {
            tickEngine(engine, false);
            coordinator.tick(t, null, false, false, false);
        }
        assertTrue(coordinator.active());
        cleanScore.set(2);
        assertEquals("Food [Hunting] Cow 2/16", coordinator.hudSummary());
        assertFalse(coordinator.hudSummary().contains("oak_log"));

        var snap = engine.statusSnapshot();
        coordinator.suspendForGuard(snap.activeTaskId(), "LOW_FOOD");
        assertEquals("Food [SUSPENDED] 2/16", coordinator.hudSummary());
    }

    @Test
    void nonStandaloneFoodAcquisitionStaysBoundedBelowMissionSuspensionTimeout() {
        assertEquals(600L, FoodSurvivalCoordinator.acquisitionBudgetTicks(true, false, 16, 12, 0));
        assertEquals(Long.MAX_VALUE, FoodSurvivalCoordinator.acquisitionBudgetTicks(false, true, 6, 12, 0));
        assertEquals(800L, FoodSurvivalCoordinator.acquisitionBudgetTicks(false, false, 14, 12, 0));
        assertEquals(900L, FoodSurvivalCoordinator.acquisitionBudgetTicks(false, false, 9, 12, 4));
        assertEquals(1300L, FoodSurvivalCoordinator.acquisitionBudgetTicks(false, false, 9, 12, 0));
        assertTrue(FoodSurvivalCoordinator.acquisitionBudgetTicks(false, false, 4, 12, 0) < 2400L);
    }

    private static void tickEngine(CoreEngine engine, boolean threat) {
        engine.observeWorldTick("sess-food", new CoreEngine.WorldTick(
                true, false, true, true, true, true, threat, false, StatusSnapshot.BaritoneStatus.INACTIVE));
        engine.tick();
    }
}
