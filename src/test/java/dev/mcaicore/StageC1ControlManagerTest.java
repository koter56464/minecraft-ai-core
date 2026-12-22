package dev.mcaicore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Stage C1 unit, concurrency/race, and thread-creation invariant tests for {@link ControlManager}.
 */
class StageC1ControlManagerTest {
    private static final String DIAMOND = "minecraft:diamond";

    @Test
    void authorityHierarchyOrderingIsStrictHumanAboveGuardAboveAgentAboveBaritone() {
        assertTrue(ControlManager.Authority.HUMAN.outranks(ControlManager.Authority.GUARD));
        assertTrue(ControlManager.Authority.GUARD.outranks(ControlManager.Authority.AGENT));
        assertTrue(ControlManager.Authority.AGENT.outranks(ControlManager.Authority.BARITONE));
        assertTrue(ControlManager.Authority.BARITONE.outranks(ControlManager.Authority.NONE));

        assertFalse(ControlManager.Authority.GUARD.outranks(ControlManager.Authority.HUMAN));
        assertFalse(ControlManager.Authority.AGENT.outranks(ControlManager.Authority.GUARD));
        assertFalse(ControlManager.Authority.BARITONE.outranks(ControlManager.Authority.AGENT));
        assertFalse(ControlManager.Authority.AGENT.outranks(ControlManager.Authority.AGENT));
    }

    @Test
    void normalAcquireDispatchAndVoluntaryReleaseLifecycle() {
        SimWorld world = new SimWorld();
        CoreEngine engine = new CoreEngine(world);
        ControlManager control = new ControlManager(engine, world);

        assertEquals(ControlManager.Authority.NONE, control.owner());
        assertEquals(0L, control.controlEpoch());

        var acquire = control.acquireMining(DIAMOND, 3, 100);
        assertTrue(acquire.granted());
        assertEquals(ControlManager.AcquireOutcome.GRANTED, acquire.outcome());
        assertNotNull(acquire.lease());
        assertEquals(1L, acquire.controlEpoch());
        assertEquals(1L, control.controlEpoch());
        assertEquals(engine.report().controlEpoch(), control.controlEpoch());
        assertEquals(ControlManager.Authority.AGENT, control.owner());
        assertEquals(acquire.lease(), control.currentLease());

        // Second concurrent acquire is rejected as BUSY without advancing epoch
        var busy = control.acquireMining(DIAMOND, 3, 100);
        assertFalse(busy.granted());
        assertEquals(ControlManager.AcquireOutcome.REJECTED_BUSY, busy.outcome());
        assertEquals(1L, control.controlEpoch());

        // Valid dispatch executes under the lease
        var dispatched = control.dispatch(acquire.lease(), lease -> {
            world.gain(DIAMOND, 1);
            engine.onVerifiedMiningPickup(DIAMOND);
            return engine.confirmedMined(DIAMOND);
        });
        assertTrue(dispatched.executed());
        assertEquals(ControlManager.Verdict.ACCEPTED, dispatched.verdict());
        assertEquals(1, dispatched.value().intValue());

        // Voluntary release revokes task control and advances epoch
        assertEquals(ControlManager.ReleaseOutcome.RELEASED, control.releaseControl(acquire.lease()));
        assertEquals(2L, control.controlEpoch());
        assertEquals(engine.report().controlEpoch(), control.controlEpoch());
        assertEquals(ControlManager.Authority.NONE, control.owner());
        assertNull(control.currentLease());
        assertEquals(CoreEngine.Status.BLOCKED, engine.status());
        assertEquals("AGENT_RELEASED", engine.blockReason());
        assertEquals(1, world.taskStops);

        // Stale lease cannot dispatch or release again
        var staleDispatch = control.dispatch(acquire.lease(), l -> "should-not-run");
        assertFalse(staleDispatch.executed());
        assertEquals(ControlManager.Verdict.STALE_EPOCH, staleDispatch.verdict());
        assertEquals(ControlManager.ReleaseOutcome.STALE_EPOCH, control.releaseControl(acquire.lease()));
        assertEquals(ControlManager.ReleaseOutcome.NOT_HELD, control.releaseControl((ControlManager.Lease) null));
    }

    @Test
    void humanCancelAndOverridePreemptAgentAndRemainIdempotentUntilExplicitHumanRelease() {
        SimWorld world = new SimWorld();
        CoreEngine engine = new CoreEngine(world);
        ControlManager control = new ControlManager(engine, world);

        var lease = control.acquireMining(DIAMOND, 5, 100).lease();
        assertEquals(1L, control.controlEpoch());

        var t1 = control.revokeByHuman("MANUAL_TAKEOVER");
        assertEquals(ControlManager.TransitionKind.HUMAN_OVERRIDE, t1.kind());
        assertEquals(ControlManager.Authority.AGENT, t1.from());
        assertEquals(ControlManager.Authority.HUMAN, t1.to());
        assertTrue(t1.epochAdvanced());
        assertEquals(2L, control.controlEpoch());
        assertTrue(t1.taskStopped());
        assertEquals(ControlManager.HumanHold.CANCELLED, control.hold());

        // Idempotent repeat of humanOverride / humanCancel does not inflate epoch
        var t2 = control.revokeByHuman("MANUAL_TAKEOVER_REPEAT");
        assertEquals(ControlManager.TransitionKind.NOOP, t2.kind());
        assertEquals(2L, control.controlEpoch());

        var t3 = control.cancel("CANCEL_REPEAT");
        assertEquals(ControlManager.TransitionKind.NOOP, t3.kind());
        assertEquals(2L, control.controlEpoch());
        assertEquals(1, world.taskStops);

        // Agent cannot re-acquire while human hold is latched
        var rejected = control.acquireMining(DIAMOND, 5, 100);
        assertFalse(rejected.granted());
        assertEquals(ControlManager.AcquireOutcome.REJECTED_HUMAN_HOLD, rejected.outcome());
        assertEquals(2L, control.controlEpoch());

        // Old lease is rejected
        AtomicInteger sideEffects = new AtomicInteger();
        var disp = control.dispatch(lease, l -> sideEffects.incrementAndGet());
        assertFalse(disp.executed());
        assertEquals(ControlManager.Verdict.STALE_EPOCH, disp.verdict());
        assertEquals(0, sideEffects.get());

        // Explicit human release clears hold and advances epoch, but does not auto-start agent
        var rel1 = control.releaseControl("USER_F9");
        assertEquals(ControlManager.TransitionKind.HUMAN_RELEASE, rel1.kind());
        assertEquals(ControlManager.Authority.HUMAN, rel1.from());
        assertEquals(ControlManager.Authority.NONE, rel1.to());
        assertEquals(3L, control.controlEpoch());

        // Repeating humanRelease when hold is NONE is a strict NOOP
        var rel2 = control.releaseControl("USER_F9_REPEAT");
        assertEquals(ControlManager.TransitionKind.NOOP, rel2.kind());
        assertEquals(3L, control.controlEpoch());

        // Now agent can acquire a fresh lease at epoch 4
        var reacquire = control.acquireMining(DIAMOND, 5, 100);
        assertTrue(reacquire.granted());
        assertEquals(4L, control.controlEpoch());
    }

    @Test
    void emergencyStopPreemptsGuardAndAgentAndIsIdempotent() {
        SimWorld world = new SimWorld();
        CoreEngine engine = new CoreEngine(world);
        ControlManager control = new ControlManager(engine, world);
        GuardV1 guard = new GuardV1(engine, world);

        var lease = control.acquireMining(DIAMOND, 5, 100).lease();
        assertEquals(1L, control.controlEpoch());

        // Trigger Guard HARD_HANDOFF (e.g., lava)
        world.inLava = true;
        control.tick(guard::tick);
        assertEquals(ControlManager.Authority.GUARD, control.owner());
        assertEquals(2L, control.controlEpoch());
        assertEquals(ControlManager.Verdict.STALE_EPOCH, control.validate(lease));

        // Human emergency stop preempts Guard immediately
        var stop1 = control.stop("LOCAL_F8");
        assertEquals(ControlManager.TransitionKind.HUMAN_STOP, stop1.kind());
        assertEquals(ControlManager.Authority.GUARD, stop1.from());
        assertEquals(ControlManager.Authority.HUMAN, stop1.to());
        assertEquals(ControlManager.HumanHold.EMERGENCY_STOP, control.hold());
        assertEquals(CoreEngine.Status.EMERGENCY_STOPPED, engine.status());
        assertEquals(3L, control.controlEpoch());
        assertEquals(1, world.allStops);

        // Repeated emergency stop leaves the epoch and movement unchanged.
        var stop2 = control.stop("LOCAL_F8_REPEAT");
        assertEquals(ControlManager.TransitionKind.NOOP, stop2.kind());
        assertEquals(3L, control.controlEpoch());
        assertEquals(1, world.allStops);

        // Guard tick while EMERGENCY_STOPPED does not take ownership back from HUMAN
        world.inLava = false;
        control.tick(guard::tick);
        assertEquals(ControlManager.Authority.HUMAN, control.owner());
        assertEquals(3L, control.controlEpoch());
        assertEquals(ControlManager.TransitionKind.NOOP, control.cancel("REPEAT_CANCEL").kind());
        assertEquals(ControlManager.TransitionKind.NOOP, control.revokeByHuman("REPEAT_OVERRIDE").kind());
        assertEquals(3L, control.controlEpoch());

        // Human release clears emergency stop back to IDLE / NONE
        var clear = control.releaseControl("LOCAL_F9");
        assertEquals(ControlManager.TransitionKind.HUMAN_RELEASE, clear.kind());
        assertEquals(ControlManager.Authority.NONE, control.owner());
        assertEquals(CoreEngine.Status.IDLE, engine.status());
        assertEquals(4L, control.controlEpoch());
    }

    @Test
    void directTaskAndGuardEntryPointsRespectAnOrdinaryHumanHold() {
        SimWorld world = new SimWorld();
        CoreEngine engine = new CoreEngine(world);
        ControlManager control = new ControlManager(engine, world);
        GuardV1 guard = new GuardV1(engine, world);
        control.acquireMining(DIAMOND, 3, 100);
        control.humanCancel("MANUAL");
        var terminal = engine.report();
        assertEquals(CoreEngine.StartOutcome.BUSY, engine.tryStartMining(DIAMOND, 1, 20).outcome());
        assertNull(engine.startMining(DIAMOND, 1, 20));
        engine.softPauseForGuard();
        engine.hardHandoffToGuard();
        world.inLava = true;
        assertEquals(GuardPlan.Action.RETREAT_TO_SAFE_ANCHOR, guard.tick().action());
        engine.tick();
        assertEquals(terminal, engine.report());
        assertEquals(GuardPlan.SAFE, world.plan);
        assertEquals(0, world.guardSteps);
        assertEquals(0, world.pauses);
        assertNull(engine.currentToken());

        control.humanRelease("F9");
        guard.tick();
        assertEquals(ControlManager.Authority.GUARD, control.owner());
        assertEquals(1, world.guardSteps);
        assertEquals(GuardPlan.Action.RETREAT_TO_SAFE_ANCHOR, world.plan.action());
    }

    @Test
    void manualInputStopsAnIndependentLegacyRescueEvenWithNoParkedTask() {
        SimWorld world = new SimWorld();
        CoreEngine engine = new CoreEngine(world);
        ControlManager control = new ControlManager(engine, world);
        GuardV1 guard = new GuardV1(engine, world);
        world.inLava = true;
        guard.tick();
        int steps = world.guardSteps;
        long epoch = control.controlEpoch();
        var transition = control.onHumanInput(true, false);
        assertEquals(ControlManager.TransitionKind.HUMAN_OVERRIDE, transition.kind());
        assertFalse(transition.taskStopped());
        assertEquals(1, world.allStops);
        guard.tick();
        assertEquals(epoch + 1, control.controlEpoch());
        assertEquals(ControlManager.Authority.HUMAN, control.owner());
        assertEquals(steps, world.guardSteps);
    }

    @Test
    void legacyRescueReappliesItsPlanAfterStopAndReleaseBetweenGuardTicks() {
        SimWorld world = new SimWorld();
        CoreEngine engine = new CoreEngine(world);
        ControlManager control = new ControlManager(engine, world);
        GuardV1 guard = new GuardV1(engine, world);
        world.inLava = true;
        guard.tick();
        control.onHumanInput(true, false);
        assertEquals(GuardPlan.SAFE, world.plan);
        control.humanRelease("F9");
        guard.tick();
        assertEquals(GuardPlan.Action.RETREAT_TO_SAFE_ANCHOR, world.plan.action());
    }

    @Test
    void humanCancelDuringGuardPausePreventsTaskResurrectionAfterSafetyRestored() {
        SimWorld world = new SimWorld();
        CoreEngine engine = new CoreEngine(world);
        ControlManager control = new ControlManager(engine, world);
        GuardV1 guard = new GuardV1(engine, world);

        var lease = control.acquireMining(DIAMOND, 5, 100).lease();
        assertEquals(1L, control.controlEpoch());

        // Guard SOFT_PAUSE due to nearby lava
        world.lavaNearby = true;
        control.tick(guard::tick);
        assertEquals(ControlManager.Authority.GUARD, control.owner());
        assertEquals(CoreEngine.Status.GUARD_PAUSED, engine.status());
        assertEquals(2L, control.controlEpoch());
        assertEquals(1, world.pauses);

        // Human types #stop in Baritone chat while Guard has paused the task
        var cancel = control.onHumanBaritoneCommand("#stop", "#");
        assertEquals(ControlManager.TransitionKind.HUMAN_CANCEL, cancel.kind());
        assertEquals(ControlManager.Authority.HUMAN, control.owner());
        assertTrue(cancel.taskStopped());
        assertEquals(3L, control.controlEpoch());
        assertEquals(ControlManager.TransitionKind.NOOP, control.cancel("REPEAT_CANCEL").kind());
        assertEquals(ControlManager.TransitionKind.NOOP, control.revokeByHuman("REPEAT_OVERRIDE").kind());
        assertEquals(3L, control.controlEpoch());
        // Cancel both the parked task route and any movement issued by the Guard.
        assertEquals(1, world.allStops);

        // Remaining safe ticks cannot resurrect the parked task.
        world.lavaNearby = false;
        control.tick(guard::tick);
        control.tick(guard::tick);

        // Guard mode is now NONE, task is BLOCKED (never resurrected to RUNNING), and HUMAN hold remains
        assertEquals(CoreEngine.GuardMode.NONE, engine.guardMode());
        assertEquals(CoreEngine.Status.BLOCKED, engine.status());
        assertEquals("HUMAN_BARITONE_STOP", engine.blockReason());
        assertEquals(ControlManager.Authority.HUMAN, control.owner());
        assertEquals(0, world.replans);
        assertNull(control.currentLease());
        assertEquals(ControlManager.Verdict.STALE_EPOCH, control.validate(lease));
    }

    @Test
    void taskCompletionInsideEngineAdvancesEpochSoOldLeaseCannotExecutePostCompletion() {
        SimWorld world = new SimWorld();
        CoreEngine engine = new CoreEngine(world);
        ControlManager control = new ControlManager(engine, world);

        var lease = control.acquireMining(DIAMOND, 1, 100).lease();
        assertEquals(1L, lease.controlEpoch());

        // Complete the mining goal inside a valid dispatch
        var step = control.dispatch(lease, l -> {
            world.gain(DIAMOND, 1);
            engine.onVerifiedMiningPickup(DIAMOND);
            return engine.status();
        });
        assertTrue(step.executed());
        assertEquals(CoreEngine.Status.COMPLETED, step.value());
        // reconcileLocked() bumps the epoch when the lease ends on completion
        assertEquals(2L, control.controlEpoch());
        assertEquals(ControlManager.Authority.NONE, control.owner());
        assertEquals(ControlManager.Verdict.STALE_EPOCH, control.validate(lease));
    }

    @Test
    void manualInputPolicyAndBaritoneChatFilterRespectContext() {
        SimWorld world = new SimWorld();
        CoreEngine engine = new CoreEngine(world);
        ControlManager control = new ControlManager(engine, world);

        // Without active agent work, manual input and Baritone #stop are NOOPs
        assertEquals(ControlManager.TransitionKind.NOOP,
                control.onHumanInput(true, true).kind());
        assertEquals(ControlManager.TransitionKind.NOOP,
                control.onHumanBaritoneCommand("#stop", "#").kind());
        assertEquals(0L, control.controlEpoch());

        // Start agent task
        control.acquireMining(DIAMOND, 5, 100);
        assertEquals(1L, control.controlEpoch());

        // Manual movement when Baritone is NOT driving does not revoke passive task accounting
        assertEquals(ControlManager.TransitionKind.NOOP,
                control.onHumanInput(true, false).kind());
        assertEquals(ControlManager.Authority.AGENT, control.owner());

        // Non-cancel Baritone command does not revoke agent lease
        assertEquals(ControlManager.TransitionKind.NOOP,
                control.onHumanBaritoneCommand("#goal 0 64 0", "#").kind());
        assertEquals(ControlManager.Authority.AGENT, control.owner());

        // Manual movement WHILE Baritone is driving immediately revokes agent lease
        var takeover = control.onHumanInput(true, true);
        assertEquals(ControlManager.TransitionKind.HUMAN_OVERRIDE, takeover.kind());
        assertEquals(ControlManager.Authority.HUMAN, control.owner());
        assertEquals(2L, control.controlEpoch());
    }

    @Test
    void foreignSessionLeaseAndCraftedSameEpochTokenAreRejected() {
        SimWorld w1 = new SimWorld();
        CoreEngine e1 = new CoreEngine(w1);
        ControlManager c1 = new ControlManager(e1, w1);

        SimWorld w2 = new SimWorld();
        CoreEngine e2 = new CoreEngine(w2);
        ControlManager c2 = new ControlManager(e2, w2);

        var lease1 = c1.acquireMining(DIAMOND, 2, 100).lease();
        var lease2 = c2.acquireMining(DIAMOND, 2, 100).lease();
        assertEquals(lease1.controlEpoch(), lease2.controlEpoch());

        // Cross-session lease is rejected as FOREIGN_SESSION
        assertEquals(ControlManager.Verdict.FOREIGN_SESSION, c1.validate(lease2));
        assertEquals(ControlManager.ReleaseOutcome.FOREIGN_SESSION, c1.releaseControl(lease2));

        // Same session + same epoch but wrong taskId is rejected as LEASE_EXPIRED
        var forged = new ControlManager.Lease(
                c1.session(),
                ControlManager.Authority.AGENT,
                new CoreEngine.Token(UUID.randomUUID(), lease1.controlEpoch()));
        assertEquals(ControlManager.Verdict.LEASE_EXPIRED, c1.validate(forged));
    }

    @Test
    void concurrentStaleDispatchesAndHumanRevocationsAreLinearizableAndNeverResurrectTask()
            throws InterruptedException {
        SimWorld world = new SimWorld();
        CoreEngine engine = new CoreEngine(world);
        ControlManager control = new ControlManager(engine, world);

        var acquire = control.acquireMining(DIAMOND, 100, 10_000);
        assertTrue(acquire.granted());
        var lease = acquire.lease();

        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch revokedGate = new CountDownLatch(1);
        AtomicInteger executedAfterRevoke = new AtomicInteger();
        AtomicInteger totalRejected = new AtomicInteger();

        Thread asyncWorker = new Thread(() -> {
            try {
                startGate.await();
                for (int i = 0; i < 500; i++) {
                    boolean revokedBeforeCall = revokedGate.getCount() == 0;
                    var res = control.dispatch(lease, l -> {
                        if (revokedBeforeCall || control.hold() != ControlManager.HumanHold.NONE) {
                            executedAfterRevoke.incrementAndGet();
                        }
                        return Boolean.TRUE;
                    });
                    if (!res.executed()) totalRejected.incrementAndGet();
                }
                // Exercise the post-revocation path even if the loop won the race.
                revokedGate.await();
                var stale = control.dispatch(lease, l -> executedAfterRevoke.incrementAndGet());
                if (!stale.executed()) totalRejected.incrementAndGet();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "test-c1-stale-dispatcher");

        asyncWorker.start();
        startGate.countDown();
        try {
            control.revokeByHuman("CONCURRENT_HUMAN_STOP");
        } finally {
            revokedGate.countDown();
        }
        asyncWorker.join(TimeUnit.SECONDS.toMillis(5));
        if (asyncWorker.isAlive()) asyncWorker.interrupt();
        assertFalse(asyncWorker.isAlive(), "Worker thread must finish cleanly");

        assertEquals(0, executedAfterRevoke.get(),
                "No command may execute after human revocation or while human hold is active");
        assertTrue(totalRejected.get() > 0, "Stale dispatches after revocation must be rejected");
        assertEquals(ControlManager.Authority.HUMAN, control.owner());
        assertEquals(CoreEngine.Status.BLOCKED, engine.status());
        assertNull(control.currentLease());
    }

    @Test
    void productionSourcesMaintainZeroDirectThreadCreationInvariant() throws Exception {
        // Known Issues / GATE_C1 invariant: MCAICORE_DIRECT_THREAD_CREATION_COUNT=0
        // in production sources (src/main, fabric/src/main, fabric/src/client); excludes gametest-only harnesses.
        Pattern forbidden = Pattern.compile(
                "\\b(new\\s+Thread\\b|Executors\\b|ThreadPoolExecutor\\b|ScheduledThreadPoolExecutor\\b"
                        + "|ForkJoinPool\\b|CompletableFuture\\b|ThreadFactory\\b|ExecutorService\\b"
                        + "|Timer\\b|addShutdownHook\\b|Thread\\.of(?:Platform|Virtual)\\b)");
        List<Path> roots = List.of(
                Path.of("src", "main"),
                Path.of("fabric", "src", "main"),
                Path.of("fabric", "src", "client"));
        List<String> violations = new ArrayList<>();
        for (Path root : roots) {
            if (!Files.exists(root)) continue;
            try (Stream<Path> stream = Files.walk(root)) {
                for (Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                    String content = Files.readString(file, StandardCharsets.UTF_8);
                    var matcher = forbidden.matcher(content);
                    if (matcher.find()) {
                        violations.add(file + ": " + matcher.group());
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "MCAICORE_DIRECT_THREAD_CREATION_COUNT must remain 0 in production sources, found: " + violations);
    }

    private static final class SimWorld implements GuardPort {
        final Map<String, Integer> items = new HashMap<>();
        boolean inLava, lavaNearby, returnRequested, atHome, pickaxe = true;
        boolean connected = true, hasFood = true, homeKnown = true, anchorKnown = true;
        int air = 300, food = 20, pauses, taskStops, allStops, guardSteps, replans;
        boolean restored;
        GuardPlan plan = GuardPlan.SAFE;

        void gain(String item, int n) { items.merge(item, n, Integer::sum); }

        @Override public SafetyReading readSafety() {
            return new SafetyReading(connected, inLava, lavaNearby, air, 300,
                    food, hasFood, pickaxe, returnRequested, homeKnown, atHome, anchorKnown);
        }
        @Override public void setSafetyRestored(boolean safe) { restored = safe; }
        @Override public void setGuardPlan(GuardPlan newPlan) { plan = newPlan; }
        @Override public Map<String, Integer> inventorySnapshot() { return Map.copyOf(items); }
        @Override public int inventoryCount(String item) { return items.getOrDefault(item, 0); }
        @Override public boolean hasUsablePickaxe() { return pickaxe; }
        @Override public boolean isGuardSafetyRestored() { return restored; }
        @Override public void stopTaskMovement() { taskStops++; }
        @Override public void pauseTaskMovement() { pauses++; }
        @Override public void resumeOrReplanTaskMovement() { replans++; }
        @Override public void stopAllMovement() { allStops++; plan = GuardPlan.SAFE; }
        @Override public void performGuardStep() { guardSteps++; }
    }
}
