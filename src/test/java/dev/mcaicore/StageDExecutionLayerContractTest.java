package dev.mcaicore;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcaicore.autonomy.ResourceDependencyPlanner;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.PlanStep;
import dev.mcaicore.autonomy.UniversalGoalMission;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Stage D independent execution-layer contract verification:
 * validates SurvivalGuard orthogonality, biological health regeneration at safe HOME,
 * causal failure chain preservation under fault injection, and sacred control invariants
 * without relying on full multi-step natural planning.
 */
final class StageDExecutionLayerContractTest {

    @Test
    void hostileThreatOutranksLowHealthSoCombatEscapeNeverDisablesAtLowHp() {
        var sim = new GuardSim();
        sim.health = 4.0f;
        sim.hostile = true;
        sim.atHome = false;

        var res = sim.tick();
        assertTrue(res.threatPresent());
        assertEquals(GuardPlan.Action.RETREAT, res.plan().action());
        assertEquals("HOSTILE_THREAT", res.plan().reason(),
                "Active hostile pursuit at HP <= 6 must remain HOSTILE_THREAT so threat-aware routing/defense stays active");
    }

    @Test
    void lowHealthAtSafeHomeTriggersAutoEatUpToVanillaRegenThreshold18() {
        var sim = new GuardSim();
        sim.policy = new SurvivalGuard.Policy(true, true, 12, 6, 120, true, true, true);
        sim.atHome = true;
        sim.homeKnown = true;
        sim.health = 1.26f;
        sim.food = 13; // > autoEatFoodThreshold(12), but < 18 required for Minecraft health regen!
        sim.hasFood = true;
        sim.hostile = false;

        var res = sim.tick();
        assertTrue(res.threatPresent());
        assertEquals(GuardPlan.Action.EAT_FOOD, res.plan().action(),
                "At threat-free HOME with HP <= 6 and food=13, Guard must eat up to food>=18 for vanilla regeneration");
        assertEquals("LOW_FOOD", res.plan().reason());

        // Once food reaches 18 (vanilla health regen active), Guard holds at HOME safely without eating further
        sim.food = 18;
        var regenHold = sim.tick();
        assertEquals(GuardPlan.Action.RETREAT, regenHold.plan().action());
        assertEquals("LOW_HEALTH", regenHold.plan().reason());

        // Once vanilla regen lifts HP > 6, Guard releases cleanly after RECOVERY_TICKS
        sim.health = 7.0f;
        sim.tick();
        var released = sim.tick();
        assertEquals(GuardPlan.Action.NONE, released.plan().action());
        assertEquals(ControlManager.Authority.NONE, sim.control.owner());
    }

    @Test
    void lowHealthAtSafeHomeWithoutFoodYieldsToProactiveForagingInsteadOfDeadlocking() {
        var sim = new GuardSim();
        sim.policy = new SurvivalGuard.Policy(true, true, 12, 6, 120, true, true, true);
        sim.atHome = true;
        sim.homeKnown = true;
        sim.health = 4.0f;
        sim.food = 13;
        sim.hasFood = false;
        sim.hostile = false;

        var res = sim.tick();
        assertFalse(res.threatPresent(),
                "When at threat-free HOME with 0 inventory food and proactive foraging enabled, Guard must yield instead of deadlocking forever");
        assertEquals(GuardPlan.Action.NONE, res.plan().action());

        // Stepping outside HOME radius (>3 blocks) to forage must NOT oscillate back into LOW_HEALTH retreat!
        sim.atHome = false;
        var foragingStep = sim.tick();
        assertFalse(foragingStep.threatPresent(),
                "Hysteresis latch must keep Guard yielded while safely foraging outside HOME with 0 food");

        // As soon as food is acquired, Guard immediately resumes EAT_FOOD/RETREAT and clears the latch!
        sim.hasFood = true;
        var acquiredFood = sim.tick();
        assertTrue(acquiredFood.threatPresent());
        assertEquals("LOW_HEALTH", acquiredFood.plan().reason());

        // And any hostile threat immediately breaks the foraging latch!
        sim.hasFood = false;
        sim.atHome = true;
        assertFalse(sim.tick().threatPresent()); // re-latch at HOME
        sim.atHome = false;
        sim.hostile = true;
        var hostileInterrupt = sim.tick();
        assertTrue(hostileInterrupt.threatPresent());
        assertEquals("HOSTILE_THREAT", hostileInterrupt.plan().reason());
    }

    @Test
    void humanAndF8StillOverrideGuardEvenDuringSafeHomeRegenEat() {
        var sim = new GuardSim();
        sim.policy = new SurvivalGuard.Policy(true, true, 12, 6, 120, true, true, true);
        sim.atHome = true;
        sim.homeKnown = true;
        sim.health = 2.0f;
        sim.food = 13;
        sim.hasFood = true;
        sim.tick();
        assertEquals(ControlManager.Authority.GUARD, sim.control.owner());

        var stop = sim.control.humanStop("LOCAL_F8");
        assertEquals(ControlManager.Authority.HUMAN, stop.to());
        assertEquals(CoreEngine.Status.EMERGENCY_STOPPED, sim.engine.status());
        assertEquals(ControlManager.Authority.HUMAN, sim.control.owner());
    }

    @Test
    void missionPreservesPrimaryDropFailureSeparatelyFromSecondaryFrontierExhaustion() {
        var port = new MinimalPort();
        var engine = new CoreEngine(port, port, id -> new BlockValidationPort.Block(false, 2));
        engine.observeWorldTick("stage-d-session", new CoreEngine.WorldTick(
                true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
        for (int i = 0; i < CoreEngine.BOOTSTRAP_MIN_TICKS + 2; i++) {
            engine.observeWorldTick("stage-d-session", new CoreEngine.WorldTick(
                    true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            engine.tick();
        }

        var inv = new HashMap<String, Integer>();
        inv.put("minecraft:iron_pickaxe", 1);
        final String[] injectedPrimary = {"PICKUP_FALL_TOO_DEEP_4"};
        final int[] stepTicks = {0};

        UniversalGoalMission.Actuator faultActuator = new UniversalGoalMission.Actuator() {
            @Override public Map<String, Integer> inventorySnapshot() { return Map.copyOf(inv); }
            @Override public boolean hasNearbyCraftingTable() { return true; }
            @Override public void beginStep(PlanStep step, int searchRadius, long tick) { stepTicks[0] = 0; }
            @Override public String drainPrimaryStepFailure() {
                String out = injectedPrimary[0];
                injectedPrimary[0] = null;
                return out;
            }
            @Override public StepTickResult tickStep(PlanStep step, long tick) {
                stepTicks[0]++;
                if (stepTicks[0] == 1) {
                    return StepTickResult.RUNNING; // drains PICKUP_FALL_TOO_DEEP_4 on tick 1
                }
                return StepTickResult.blocked(new UniversalGoalMission.AccessFailure(
                        UniversalGoalMission.Access.UNKNOWN, "CALC_FAILED", 0, 4, 0, false));
            }
            @Override public void pause() { }
            @Override public void stop() { }
        };

        var mission = new UniversalGoalMission(engine, faultActuator, new ResourceDependencyPlanner(), msg -> { });
        var snap = engine.statusSnapshot();
        assertTrue(mission.start(snap.sessionId(), snap.controlEpoch(), "minecraft:diamond", 1, 32));
        for (int i = 0; i < 6 && mission.active(); i++) {
            engine.observeWorldTick("stage-d-session", new CoreEngine.WorldTick(
                    true, false, true, true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            engine.tick();
            mission.tick();
        }

        assertEquals(Phase.FAILED, mission.state().phase());
        assertEquals("FRONTIER_EXHAUSTED:CALC_FAILED", mission.state().reason());
        assertEquals("PICKUP_FALL_TOO_DEEP_4", mission.primaryFailureReason());
        assertTrue(mission.causalFailureDiagnostic().contains("PRIMARY=PICKUP_FALL_TOO_DEEP_4"));
    }

    @Test
    void plannerSchedulesSurfaceSticksBeforeUndergroundIronAndDiamonds() {
        var planner = new ResourceDependencyPlanner();
        var result = planner.plan("minecraft:diamond_pickaxe", 1, Map.of(), false, false, s -> true);
        assertTrue(result.ok(), "Diamond pickaxe plan should succeed: " + result.failureReason());
        var steps = result.steps();
        int lastStickCraftIdx = -1;
        int firstRawIronIdx = -1;
        int firstDiamondIdx = -1;
        for (int i = 0; i < steps.size(); i++) {
            var s = steps.get(i);
            if ("minecraft:stick".equals(s.outputItem())) lastStickCraftIdx = i;
            if ("minecraft:raw_iron".equals(s.outputItem()) && firstRawIronIdx < 0) firstRawIronIdx = i;
            if ("minecraft:diamond".equals(s.outputItem()) && firstDiamondIdx < 0) firstDiamondIdx = i;
        }
        assertTrue(lastStickCraftIdx >= 0 && firstRawIronIdx >= 0 && firstDiamondIdx >= 0);
        assertTrue(lastStickCraftIdx < firstRawIronIdx,
                "All sticks must be crafted on the surface BEFORE descending for raw_iron: " + steps);
        assertTrue(lastStickCraftIdx < firstDiamondIdx,
                "All sticks must be ready BEFORE descending for diamond: " + steps);
    }

    @Test
    void portableGatherBatchesDoNotCrossToolAndStationBoundaries() {
        var planner = new ResourceDependencyPlanner();
        var result = planner.plan("minecraft:stone_axe", 1, Map.of(), false);
        assertTrue(result.ok());
        assertTrue(result.steps().getFirst().targetAmount() >= 2, result.steps().toString());
        assertTrue(result.steps().getFirst().gatherSource().isTreeLog());
        var torch = planner.plan("minecraft:torch", 4, Map.of("minecraft:coal", 1), false);
        assertTrue(torch.ok());
        assertTrue(torch.steps().stream().noneMatch(s -> "minecraft:coal".equals(s.outputItem())));
    }

    private static final class GuardSim extends MinimalPort {
        final CoreEngine engine = new CoreEngine(this);
        final ControlManager control = new ControlManager(engine, this);
        SurvivalGuard.Policy policy = SurvivalGuard.Policy.DEFAULT;
        final SurvivalGuard guard = new SurvivalGuard(control, this, this::reading, () -> policy);

        boolean atHome, homeKnown, hasFood, hostile;
        int food = 20;
        float health = 20.0f;

        SurvivalGuard.TickResult tick() {
            return guard.tick(engine::tick, false);
        }

        SurvivalGuard.Reading reading() {
            return new SurvivalGuard.Reading(
                    new SafetyReading(true, false, false, 300, 300, food, hasFood, true,
                            false, homeKnown, atHome, true),
                    false, false, health, false, hostile, false);
        }
    }

    private static class MinimalPort implements GuardPort, BaritonePort {
        @Override public SafetyReading readSafety() {
            return new SafetyReading(true, false, false, 300, 300, 20, false, true, false, false, false, true);
        }
        @Override public void setSafetyRestored(boolean restored) { }
        @Override public void setGuardPlan(GuardPlan next) { }
        @Override public Map<String, Integer> inventorySnapshot() { return Map.of(); }
        @Override public int inventoryCount(String item) { return 0; }
        @Override public boolean hasUsablePickaxe() { return true; }
        @Override public boolean isGuardSafetyRestored() { return false; }
        @Override public void stopTaskMovement() { }
        @Override public void pauseTaskMovement() { }
        @Override public void resumeOrReplanTaskMovement() { }
        @Override public void stopAllMovement() { }
        @Override public void startMine(String targetBlockId, int maxRadius) { }
        @Override public void cancelBaritoneRoute() { }
        @Override public void performGuardStep() { }
    }
}
