package dev.mcaicore;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class StageC2SurvivalGuardTest {
    @Test
    void readsSensorsAndSeeksAirWithoutAnAgent() {
        var sim = new Sim();
        sim.tick();
        assertEquals(1, sim.reads);
        sim.submerge();
        var incident = sim.tick();
        assertEquals(ControlManager.TransitionKind.GUARD_ACQUIRE, incident.transition().kind());
        assertEquals(ControlManager.Authority.NONE, incident.transition().from());
        assertEquals(ControlManager.Authority.GUARD, sim.control.owner());
        assertEquals(CoreEngine.Status.GUARD_ACTIVE, sim.engine.status());
        assertEquals(CoreEngine.GuardMode.ACTIVE, sim.engine.guardMode());
        assertTrue(sim.engine.guardOwnsControl());
        assertEquals(1L, sim.control.controlEpoch());
        assertEquals(GuardPlan.Action.SEEK_AIR, sim.plan.action());
        assertEquals(1, sim.rescueSteps);
        for (int i = 0; i < 10; i++) sim.tick();
        assertEquals(1L, sim.control.controlEpoch());
        assertEquals(1, sim.planChanges);
        assertEquals(12, sim.reads);
    }

    @Test
    void guardRevokesTaskAndRouteAndNeverReissuesEither() {
        var sim = new Sim();
        var old = sim.start();
        sim.route = true;
        sim.submerge();
        var incident = sim.tick();
        assertEquals(ControlManager.TransitionKind.GUARD_REVOKE, incident.transition().kind());
        assertEquals(ControlManager.Authority.AGENT, incident.transition().from());
        assertEquals(ControlManager.Authority.GUARD, incident.transition().to());
        assertTrue(incident.transition().taskStopped());
        assertEquals(old.controlEpoch() + 1, sim.control.controlEpoch());
        assertNull(sim.engine.report().taskId());
        assertNull(sim.control.currentLease());
        assertFalse(sim.routeAtFirstRescueStep);
        assertEquals(ControlManager.Verdict.STALE_EPOCH, sim.control.validate(old));
        sim.air = 300;
        sim.tick();
        assertEquals(ControlManager.Authority.GUARD, sim.control.owner(), "still underwater");
        sim.submerged = false;
        sim.tick();
        assertEquals(ControlManager.Authority.GUARD, sim.control.owner(), "first dry reading");
        sim.tick();
        var recovery = sim.tick();
        assertEquals(ControlManager.TransitionKind.GUARD_RELEASE, recovery.transition().kind());
        assertEquals(old.controlEpoch() + 2, sim.control.controlEpoch());
        assertEquals(CoreEngine.Status.AWAITING_EXPLICIT_COMMAND, sim.engine.status());
        assertEquals(CoreEngine.GuardMode.NONE, sim.engine.guardMode());
        assertEquals(ControlManager.Authority.NONE, sim.control.owner());
        assertNull(sim.engine.report().taskId());
        for (int i = 0; i < 5; i++) sim.tick();
        assertFalse(sim.route);
        assertEquals(0, sim.replans);
        assertNull(sim.control.currentLease());
        assertEquals(ControlManager.Verdict.STALE_EPOCH, sim.control.validate(old));
    }

    @Test
    void physicalMovementOverridesAndLatchesUntilF9() {
        var sim = new Sim();
        var old = sim.start();
        sim.submerge();
        sim.tick();
        assertTrue(sim.route);
        var override = sim.guard.tick(sim.engine::tick, true).transition();
        assertEquals(ControlManager.TransitionKind.HUMAN_OVERRIDE, override.kind());
        assertEquals(ControlManager.Authority.GUARD, override.from());
        assertEquals(ControlManager.Authority.HUMAN, override.to());
        assertEquals(CoreEngine.Status.BLOCKED, sim.engine.status());
        assertEquals(CoreEngine.GuardMode.OVERRIDDEN, sim.engine.guardMode());
        assertFalse(sim.engine.guardOwnsControl());
        assertFalse(sim.route);
        long overriddenEpoch = sim.control.controlEpoch();
        assertEquals(old.controlEpoch() + 2, overriddenEpoch);
        int rescueSteps = sim.rescueSteps;
        for (int i = 0; i < 10; i++) {
            assertTrue(sim.guard.tick(sim.engine::tick, true).threatPresent());
            assertEquals(ControlManager.TransitionKind.NOOP,
                    sim.control.onHumanInput(true, true).kind());
        }
        assertEquals(rescueSteps, sim.rescueSteps);
        assertEquals(overriddenEpoch, sim.control.controlEpoch());
        assertFalse(sim.route);
        assertEquals(ControlManager.AcquireOutcome.REJECTED_HUMAN_HOLD,
                sim.control.acquireMining("minecraft:diamond", 2, 40).outcome());

        sim.submerged = false;
        sim.air = 300;
        sim.tick();
        sim.tick();
        assertEquals(ControlManager.Authority.HUMAN, sim.control.owner());
        assertEquals(ControlManager.TransitionKind.HUMAN_RELEASE, sim.control.humanRelease("F9").kind());
        assertEquals(overriddenEpoch + 1, sim.control.controlEpoch());
        assertEquals(CoreEngine.GuardMode.NONE, sim.engine.guardMode());
        var fresh = sim.start();
        assertEquals(overriddenEpoch + 2, fresh.controlEpoch());
        assertEquals(ControlManager.Verdict.ACCEPTED, sim.control.validate(fresh));
        assertEquals(ControlManager.Verdict.STALE_EPOCH, sim.control.validate(old));
        assertNotEquals(old.taskId(), fresh.taskId());
    }

    @Test
    void explicitReleaseAllowsGuardToReassessAContinuingThreat() {
        var sim = new Sim();
        sim.submerge();
        sim.tick();
        sim.guard.tick(sim.engine::tick, true);
        sim.control.humanRelease("F9");
        sim.tick();
        assertEquals(ControlManager.Authority.GUARD, sim.control.owner());
        assertEquals(ControlManager.AcquireOutcome.REJECTED_GUARD,
                sim.control.acquireMining("minecraft:diamond", 2, 40).outcome());
    }

    @Test
    void lavaAndFireOutrankAirAndBlockedAscentHitsHardLimit() {
        var sim = new Sim();
        sim.submerge();
        sim.lava = true;
        assertEquals(GuardPlan.Action.ESCAPE_LAVA, sim.tick().plan().action());
        long guardEpoch = sim.control.controlEpoch();
        sim.lava = false;
        sim.burning = true;
        assertEquals(GuardPlan.Action.ESCAPE_LAVA, sim.tick().plan().action());
        sim.burning = false;
        for (int i = 0; i < SurvivalGuard.MAX_SEEK_AIR_TICKS; i++) {
            assertEquals(GuardPlan.Action.SEEK_AIR, sim.tick().plan().action());
        }
        assertEquals(GuardPlan.Action.HALT_AND_ALERT, sim.tick().plan().action());
        assertEquals("SEEK_AIR_TICK_LIMIT", sim.plan.reason());
        assertFalse(sim.route);
        assertEquals(SurvivalGuard.MAX_SEEK_AIR_TICKS, sim.airSteps);
        int changes = sim.planChanges;
        for (int i = 0; i < 10; i++) sim.tick();
        assertEquals(changes, sim.planChanges);
        assertEquals(SurvivalGuard.MAX_SEEK_AIR_TICKS, sim.airSteps);
        assertEquals(guardEpoch, sim.control.controlEpoch());
    }

    @Test
    void lowHealthStillAcquiresGuardWhenLocalInputIsUnavailable() {
        var sim = new Sim(true);
        sim.engine.observeWorldTick("guard-test", new CoreEngine.WorldTick(true, false, false,
                true, true, true, false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
        assertFalse(sim.engine.statusSnapshot().inputReady());
        sim.health = 5;

        var result = sim.tick();
        assertTrue(result.threatPresent());
        assertEquals("LOW_HEALTH", result.plan().reason());
        assertEquals(GuardPlan.Action.RETREAT, result.plan().action());
        assertEquals(ControlManager.TransitionKind.GUARD_ACQUIRE, result.transition().kind());
        assertEquals(1, sim.rescueSteps);
    }

    @Test
    void shelterAllowsEarlyMealBeforeCriticalRetreatButNotInOpenTerrain() {
        var sim = new Sim();
        sim.health = 8;
        sim.food = 15;
        sim.anchor = sim.hasFood = true;
        assertEquals(GuardPlan.Action.NONE, sim.tick().plan().action());
        sim.sheltered = true;
        assertEquals(GuardPlan.Action.EAT_FOOD, sim.tick().plan().action());
        sim.enemy = true;
        assertEquals("HOSTILE_THREAT", sim.tick().plan().reason());
    }

    @Test
    void lowHealthMealAtLocalShelterIsRevokedImmediatelyOnDanger() {
        var sim = new Sim();
        sim.health = 4;
        sim.food = 12;
        sim.anchor = sim.hasFood = sim.sheltered = true;
        assertEquals(GuardPlan.Action.EAT_FOOD, sim.tick().plan().action());
        sim.enemy = true;
        assertEquals("HOSTILE_THREAT", sim.tick().plan().reason());
        sim.enemy = false;
        sim.sheltered = false;
        assertEquals("LOW_HEALTH", sim.tick().plan().reason());
        sim.sheltered = true;
        sim.food = 18;
        assertEquals("LOW_HEALTH", sim.tick().plan().reason());
    }

    @Test
    void starvingWithoutFoodHaltsAndToolProtectionIsLowerPriority() {
        var sim = new Sim();
        sim.criticalTool = true;
        assertEquals(GuardPlan.Action.PROTECT_TOOL, sim.tick().plan().action());
        sim.food = 12;
        sim.hasFood = true;
        assertEquals(GuardPlan.Action.EAT_FOOD, sim.tick().plan().action());
        sim.health = 6;
        assertEquals(GuardPlan.Action.RETREAT, sim.tick().plan().action());
        sim.health = 20;
        sim.food = 6;
        sim.hasFood = false;
        sim.anchor = false;
        assertEquals(GuardPlan.Action.HALT_AND_ALERT, sim.tick().plan().action());
        int changes = sim.planChanges;
        for (int i = 0; i < 10; i++) sim.tick();
        assertEquals(changes, sim.planChanges);
    }

    @Test
    void staleDispatchCannotRacePastEmergencyStopOverActiveGuard() throws InterruptedException {
        var sim = new Sim();
        var old = sim.start();
        sim.submerge();
        sim.tick();
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger executed = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        Thread worker = new Thread(() -> {
            try {
                start.await();
                for (int i = 0; i < 100; i++) {
                    if (sim.control.dispatch(old, lease -> executed.incrementAndGet()).verdict()
                            == ControlManager.Verdict.STALE_EPOCH) rejected.incrementAndGet();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        worker.start();
        long guardEpoch = sim.control.controlEpoch();
        start.countDown();
        var stop = sim.control.humanStop("F8");
        worker.join(TimeUnit.SECONDS.toMillis(5));
        if (worker.isAlive()) worker.interrupt();
        assertFalse(worker.isAlive());
        assertEquals(ControlManager.Authority.GUARD, stop.from());
        assertEquals(ControlManager.Authority.HUMAN, stop.to());
        assertEquals(guardEpoch + 1, sim.control.controlEpoch());
        assertEquals(CoreEngine.Status.EMERGENCY_STOPPED, sim.engine.status());
        assertEquals(CoreEngine.GuardMode.OVERRIDDEN, sim.engine.guardMode());
        assertTrue(sim.tick().threatPresent());
        assertFalse(sim.route);
        assertEquals(0, executed.get());
        assertEquals(100, rejected.get());
    }

    private static final class Sim implements GuardPort, BaritonePort {
        final CoreEngine engine;
        final ControlManager control;
        final SurvivalGuard guard;
        boolean lava, burning, submerged, criticalTool, route, routeAtFirstRescueStep;
        boolean anchor = true;
        boolean hasFood, sheltered, enemy;
        int air = 300, food = 20;
        float health = 20;
        int reads, planChanges, rescueSteps, airSteps, replans;
        GuardPlan plan = GuardPlan.SAFE;

        Sim() { this(false); }

        Sim(boolean externalTasks) {
            engine = externalTasks ? new CoreEngine(this, this, id -> new BlockValidationPort.Block(false, 2))
                    : new CoreEngine(this);
            control = new ControlManager(engine, this);
            guard = new SurvivalGuard(control, this, this::reading);
        }

        ControlManager.Lease start() {
            var result = control.acquireMining("minecraft:diamond", 2, 40);
            assertTrue(result.granted());
            return result.lease();
        }

        void submerge() { submerged = true; air = 100; }
        SurvivalGuard.TickResult tick() { return guard.tick(engine::tick, false); }
        SurvivalGuard.Reading reading() {
            return new SurvivalGuard.Reading(readSafety(), burning, submerged, health, criticalTool, enemy, false, sheltered);
        }

        @Override public SafetyReading readSafety() {
            reads++;
            return new SafetyReading(true, lava, false, air, 300, food, hasFood, true,
                    false, false, false, anchor);
        }
        @Override public void setSafetyRestored(boolean restored) { }
        @Override public void setGuardPlan(GuardPlan next) {
            planChanges++;
            if (next.action() != plan.action()) route = false;
            plan = next;
        }
        @Override public Map<String, Integer> inventorySnapshot() { return Map.of(); }
        @Override public int inventoryCount(String item) { return 0; }
        @Override public boolean hasUsablePickaxe() { return true; }
        @Override public boolean isGuardSafetyRestored() { return false; }
        @Override public void stopTaskMovement() { route = false; }
        @Override public void pauseTaskMovement() { }
        @Override public void resumeOrReplanTaskMovement() { replans++; route = true; }
        @Override public void stopAllMovement() { route = false; plan = GuardPlan.SAFE; }
        @Override public void startMine(String targetBlockId, int maxRadius) { route = true; }
        @Override public void cancelBaritoneRoute() { route = false; }
        @Override public void performGuardStep() {
            if (rescueSteps++ == 0) routeAtFirstRescueStep = route;
            if (plan.action() == GuardPlan.Action.SEEK_AIR) {
                airSteps++;
                route = true;
            }
        }
    }
}
