package dev.mcaicore.fabric;

import baritone.api.utils.input.Input;
import dev.mcaicore.BaritonePort;
import dev.mcaicore.BlockValidationPort;
import dev.mcaicore.C4OakMission;
import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.ControlManager;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.SafetyReading;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.WorldPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

final class NavTestHarnessTest {
    private static final String SESSION = "nav-test-session-1";

    private static final class TestEnv {
        final AtomicBoolean enabled = new AtomicBoolean(true);
        final AtomicBoolean bridgeAvailable = new AtomicBoolean(true);
        final AtomicBoolean fixtureValid = new AtomicBoolean(true);
        final AtomicBoolean unrelatedMission = new AtomicBoolean(false);
        final AtomicBoolean integrated = new AtomicBoolean(true);
        final AtomicBoolean paused = new AtomicBoolean(false);
        final AtomicInteger stopAllCalls = new AtomicInteger();
        final AtomicInteger clearInputsCalls = new AtomicInteger();
        final AtomicInteger routeCancelCalls = new AtomicInteger();
        final AtomicInteger startMineCalls = new AtomicInteger();
        final Map<Input, Boolean> forced = new EnumMap<>(Input.class);
        final AtomicLong tick = new AtomicLong(1);

        final WorldPort world = (WorldPort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{WorldPort.class}, (p, m, a) -> switch (m.getName()) {
                    case "stopAllMovement" -> {
                        stopAllCalls.incrementAndGet();
                        forced.clear();
                        yield null;
                    }
                    case "readSafety" -> new SafetyReading(true, false, false, 300, 300, 20,
                            true, true, false, false, false, true);
                    case "inventorySnapshot" -> Map.of();
                    case "hasUsablePickaxe", "isGuardSafetyRestored" -> true;
                    default -> {
                        Class<?> rt = m.getReturnType();
                        if (rt == boolean.class) yield false;
                        if (rt == int.class) yield 0;
                        if (rt == long.class) yield 0L;
                        yield null;
                    }
                });

        final BaritonePort baritone = (BaritonePort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{BaritonePort.class}, (p, m, a) -> {
                    if ("startMine".equals(m.getName())) {
                        startMineCalls.incrementAndGet();
                        return null;
                    }
                    Class<?> rt = m.getReturnType();
                    if (rt == boolean.class) return false;
                    if (rt == int.class) return 0;
                    if (rt == long.class) return 0L;
                    return StatusSnapshot.BaritoneStatus.INACTIVE;
                });

        final BlockValidationPort validation = id -> new BlockValidationPort.Block(false, 1);

        final CoreEngine engine = new CoreEngine(world, baritone, validation, CoreEngine.PLANNING_TIMEOUT);
        final ControlManager control = new ControlManager(engine, world);

        TestEnv() {
            for (int i = 0; i < CoreEngine.BOOTSTRAP_MIN_TICKS; i++) {
                stepWorldTick();
            }
        }

        StatusSnapshot snapshot() {
            return engine.statusSnapshot(StatusSnapshot.BaritoneStatus.INACTIVE);
        }

        void stepWorldTick() {
            long t = tick.incrementAndGet();
            engine.observeWorldTick(SESSION, new CoreEngine.WorldTick(
                    true, paused.get(), true, true, true, true, false, false,
                    StatusSnapshot.BaritoneStatus.INACTIVE));
            engine.tick();
        }

        NavTestHarness createHarness(NavTestHarness.RouteFactory factory, NavTestTelemetry telemetry) {
            NavTestHarness h = new NavTestHarness(
                    enabled::get,
                    bridgeAvailable::get,
                    () -> fixtureValid.get()
                            ? new NavTestFixture.VerificationResult(true, "OK")
                            : new NavTestFixture.VerificationResult(false, "FIXTURE_MISMATCH"),
                    unrelatedMission::get,
                    factory,
                    telemetry,
                    () -> {
                        clearInputsCalls.incrementAndGet();
                        forced.clear();
                    },
                    () -> !forced.getOrDefault(Input.MOVE_FORWARD, false)
                            && !forced.getOrDefault(Input.MOVE_BACK, false)
                            && !forced.getOrDefault(Input.JUMP, false),
                    NOPLogger.NOP_LOGGER);
            h.attachForTest(engine, control);
            return h;
        }
    }

    @Test
    void disabledByDefaultRejectsOfferAndTick() {
        var env = new TestEnv();
        env.enabled.set(false);
        var harness = env.createHarness(s -> null, null);
        var snap = env.snapshot();
        String res = harness.offerRun(SESSION + " " + snap.controlEpoch() + " cmd-1 trial-1 TERMINAL_DESCENT",
                snap, env.integrated.get());
        assertEquals("REJECTED_HARNESS_DISABLED", res);
        assertFalse(harness.isActive());
        assertEquals(ControlOwner.NONE, env.snapshot().owner());
    }

    @Test
    void rejectsOutsideVerifiedFixture(@TempDir Path tempDir) throws Exception {
        var env = new TestEnv();
        env.fixtureValid.set(false);
        var harness = env.createHarness(s -> null, null);
        var snap = env.snapshot();
        String res = harness.offerRun(SESSION + " " + snap.controlEpoch() + " cmd-2 trial-2 TERMINAL_DESCENT",
                snap, env.integrated.get());
        assertEquals("REJECTED_FIXTURE_INVALID", res);
        assertFalse(harness.isActive());

        // World-name string alone without marker file must fail verification
        Path fakeWorld = tempDir.resolve("NavTestFixture");
        Files.createDirectories(fakeWorld);
        assertFalse(NavTestFixture.verifyWorldMarker(fakeWorld).valid());

        // Marker file with valid schema and geometry hash must pass
        Files.writeString(fakeWorld.resolve(NavTestFixture.MARKER_FILE), NavTestFixture.markerJson());
        assertTrue(NavTestFixture.verifyWorldMarker(fakeWorld).valid());
    }

    @Test
    void rejectsWhenUnrelatedMissionActive() {
        var env = new TestEnv();
        env.unrelatedMission.set(true);
        var harness = env.createHarness(s -> null, null);
        var snap = env.snapshot();
        String res = harness.offerRun(SESSION + " " + snap.controlEpoch() + " cmd-3 trial-3 TERMINAL_DESCENT",
                snap, env.integrated.get());
        assertEquals("REJECTED_MISSION_ACTIVE", res);
        assertFalse(harness.isActive());
    }

    @Test
    void rejectsStaleEpoch() {
        var env = new TestEnv();
        var harness = env.createHarness(s -> null, null);
        var snap = env.snapshot();
        long staleEpoch = snap.controlEpoch() + 99;
        String res = harness.offerRun(SESSION + " " + staleEpoch + " cmd-4 trial-4 TERMINAL_DESCENT",
                snap, env.integrated.get());
        assertEquals("REJECTED_STALE_EPOCH", res);
        assertFalse(harness.isActive());
    }

    @Test
    void rejectsUnsupportedScenario() {
        var env = new TestEnv();
        var harness = env.createHarness(s -> null, null);
        var snap = env.snapshot();
        String res = harness.offerRun(SESSION + " " + snap.controlEpoch() + " cmd-5 trial-5 ARBITRARY_WAYPOINT_1_2_3",
                snap, env.integrated.get());
        assertEquals("REJECTED_UNSUPPORTED_SCENARIO", res);
        assertFalse(harness.isActive());
    }

    @Test
    void boundedTimeoutReleasesOwnershipAndMovement() {
        var env = new TestEnv();
        var harness = env.createHarness(s -> new NavTestHarness.RouteDriver() {
            @Override public String tick(long t) {
                env.forced.put(Input.MOVE_FORWARD, true);
                return "MOVING";
            }
            @Override public String failure() { return null; }
            @Override public void cancel() {
                env.routeCancelCalls.incrementAndGet();
                env.forced.clear();
            }
        }, null);
        var snap = env.snapshot();
        assertEquals("QUEUED_FOR_NAV_TEST",
                harness.offerRun(SESSION + " " + snap.controlEpoch() + " cmd-6 trial-6 FLAT_CONTROL", snap, true));

        for (int i = 0; i <= NavTestHarness.MAX_TRIAL_TICKS + 5; i++) {
            env.stepWorldTick();
            harness.onTick(env.tick.get(), env.snapshot(), true, false);
            if (!harness.isActive() && i > 0) break;
        }
        assertFalse(harness.isActive());
        assertEquals("HARNESS_TIMEOUT", harness.lastOutcome());
        assertEquals(ControlOwner.NONE, env.snapshot().owner());
        assertFalse(env.forced.getOrDefault(Input.MOVE_FORWARD, false));
        assertFalse(env.forced.getOrDefault(Input.MOVE_BACK, false));
        assertTrue(env.routeCancelCalls.get() >= 1);
    }

    @Test
    void terminalResultReleasesOwnershipAndMovement() {
        var env = new TestEnv();
        AtomicInteger routeTicks = new AtomicInteger();
        var harness = env.createHarness(s -> new NavTestHarness.RouteDriver() {
            @Override public String tick(long t) {
                if (routeTicks.incrementAndGet() < 3) {
                    env.forced.put(Input.MOVE_FORWARD, true);
                    return "MOVING";
                }
                env.forced.clear();
                return "REACHED";
            }
            @Override public String failure() { return null; }
            @Override public void cancel() {
                env.routeCancelCalls.incrementAndGet();
                env.forced.clear();
            }
        }, null);
        var snap = env.snapshot();
        assertEquals("QUEUED_FOR_NAV_TEST",
                harness.offerRun(SESSION + " " + snap.controlEpoch() + " cmd-7 trial-7 TERMINAL_DESCENT", snap, true));

        for (int i = 0; i < 10; i++) {
            env.stepWorldTick();
            harness.onTick(env.tick.get(), env.snapshot(), true, false);
        }
        assertFalse(harness.isActive());
        assertEquals("REACHED", harness.lastOutcome());
        assertEquals(0, env.startMineCalls.get());
        assertEquals(ControlOwner.NONE, env.snapshot().owner());
        assertFalse(env.forced.getOrDefault(Input.MOVE_FORWARD, false));
        assertFalse(env.forced.getOrDefault(Input.MOVE_BACK, false));
    }

    @Test
    void cancellationAndEmergencyStopCleanupDuringActiveMoveBack() {
        var env = new TestEnv();
        var harness = env.createHarness(s -> new NavTestHarness.RouteDriver() {
            @Override public String tick(long t) {
                env.forced.put(Input.MOVE_BACK, true);
                return "MOVING";
            }
            @Override public String failure() { return null; }
            @Override public void cancel() {
                env.routeCancelCalls.incrementAndGet();
                env.forced.clear();
            }
        }, null);
        var snap = env.snapshot();
        assertEquals("QUEUED_FOR_NAV_TEST",
                harness.offerRun(SESSION + " " + snap.controlEpoch() + " cmd-8 trial-8 CORNER_DESCENT", snap, true));

        // Step until active and MOVE_BACK is latched
        env.stepWorldTick();
        harness.onTick(env.tick.get(), env.snapshot(), true, false);
        assertTrue(harness.isActive());
        assertEquals(ControlOwner.AGENT, env.snapshot().owner());
        assertTrue(env.forced.getOrDefault(Input.MOVE_BACK, false));

        // Trigger bridge emergency stop via ControlManager
        var transition = env.control.humanStop("BRIDGE_ESTOP");
        assertTrue(transition.epochAdvanced());
        harness.onControlRevoked("BRIDGE_ESTOP");
        env.stepWorldTick();
        harness.onTick(env.tick.get(), env.snapshot(), true, false);

        assertFalse(harness.isActive());
        assertEquals("CONTROL_REVOKED", harness.lastOutcome());
        assertFalse(env.forced.getOrDefault(Input.MOVE_BACK, false));
        assertFalse(env.forced.getOrDefault(Input.MOVE_FORWARD, false));
        assertFalse(env.forced.getOrDefault(Input.JUMP, false));
        assertTrue(env.clearInputsCalls.get() >= 1);
    }

    @Test
    void noLatchedRouteOwnedMoveBackAfterTerminalOrStop() {
        var env = new TestEnv();
        AtomicInteger ticks = new AtomicInteger();
        var harness = env.createHarness(s -> new NavTestHarness.RouteDriver() {
            @Override public String tick(long t) {
                if (ticks.incrementAndGet() == 1) {
                    env.forced.put(Input.MOVE_BACK, true);
                    return "MOVING";
                }
                env.forced.put(Input.MOVE_BACK, false);
                return "FAILED";
            }
            @Override public String failure() { return "NO_SAFE_PATH"; }
            @Override public void cancel() { env.forced.clear(); }
        }, null);
        var snap = env.snapshot();
        assertEquals("QUEUED_FOR_NAV_TEST",
                harness.offerRun(SESSION + " " + snap.controlEpoch() + " cmd-9 trial-9 COLLINEAR_DESCENT", snap, true));

        for (int i = 0; i < 5; i++) {
            env.stepWorldTick();
            harness.onTick(env.tick.get(), env.snapshot(), true, false);
        }
        assertFalse(harness.isActive());
        assertEquals("FAILED", harness.lastOutcome());
        assertFalse(env.forced.getOrDefault(Input.MOVE_BACK, false));
    }

    @Test
    void noInterferenceWithSubsequentLegitimateOwner() {
        var env = new TestEnv();
        var harness = env.createHarness(s -> new NavTestHarness.RouteDriver() {
            @Override public String tick(long t) { return "REACHED"; }
            @Override public String failure() { return null; }
            @Override public void cancel() { env.forced.clear(); }
        }, null);
        var snap = env.snapshot();
        assertEquals("QUEUED_FOR_NAV_TEST",
                harness.offerRun(SESSION + " " + snap.controlEpoch() + " cmd-10 trial-10 ASCENT_CONTROL", snap, true));

        env.stepWorldTick();
        harness.onTick(env.tick.get(), env.snapshot(), true, false);
        assertFalse(harness.isActive());
        assertEquals(ControlOwner.NONE, env.snapshot().owner());

        // Step settling ticks so CoreEngine settling drains cleanly before next owner acquires.
        for (int i = 0; i <= CoreEngine.SETTLE_TICKS; i++) env.stepWorldTick();

        // Now a subsequent legitimate owner (C4OakMission) can acquire cleanly
        var missionGame = (C4OakMission.Game) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{C4OakMission.Game.class}, (p, m, a) -> switch (m.getName()) {
                    case "safeHome" -> new C4OakMission.Home("minecraft:overworld", 0.5, 70.0, 0.5);
                    case "tick" -> new C4OakMission.Step(C4OakMission.Phase.SELECTING_TARGET, null);
                    default -> null;
                });
        var mission = new C4OakMission(env.engine, missionGame, msg -> fail("Unexpected rejection: " + msg));
        var afterSnap = env.snapshot();
        assertTrue(mission.start(SESSION, afterSnap.controlEpoch(), false, 8));
        assertTrue(mission.owns(env.snapshot()));
    }

    @Test
    void fixtureDefinesAllFixedScenariosWithValidSemantics() {
        assertEquals(6, NavTestFixture.ScenarioId.values().length);
        for (var id : NavTestFixture.ScenarioId.values()) {
            var s = NavTestFixture.get(id);
            assertNotNull(s, "Missing scenario " + id);
            assertNotNull(NavTestFixture.parseScenario(id.name()));
            List<Point> pts = s.expectedWaypoints();
            assertTrue(pts.size() >= 4, "Scenario " + id + " must include approach + route");
            assertEquals(s.start(), pts.getFirst());
            assertEquals(s.target(), pts.getLast());
            for (int i = 1; i < pts.size(); i++) {
                Point a = pts.get(i - 1), b = pts.get(i);
                int manhattan = Math.abs(b.x() - a.x()) + Math.abs(b.z() - a.z());
                int dy = b.y() - a.y();
                assertEquals(id == NavTestFixture.ScenarioId.PARKOUR && i == 3 ? 3 : 1, manhattan, "Non-cardinal step in " + id);
                assertTrue(Math.abs(dy) <= 1, "Step |dy| > 1 in " + id);
            }
        }
        assertNotEquals("UNIMPLEMENTED", NavTestFixture.geometrySha256());
        assertEquals(64, NavTestFixture.geometrySha256().length());
    }

    @Test
    void telemetryCapturesNormalAndAbnormalExecutionWithinBoundedLimits(@TempDir Path tempDir) {
        // Production NavFlightRecorder limits must remain unchanged
        assertEquals(8, NavFlightRecorder.MAX_INCIDENTS_PER_SESSION);
        assertEquals(2L * 1024L * 1024L, NavFlightRecorder.MAX_SESSION_BYTES);

        var telemetry = new NavTestTelemetry(tempDir, Runnable::run);
        var scenario = NavTestFixture.get(NavTestFixture.ScenarioId.TERMINAL_DESCENT);
        assertNotNull(scenario);

        telemetry.beginTrial(scenario, "trial-tel-1", "0.4.0-c4-n1b4c-navtest",
                1L, 0.5, 70.0, -1.5, 0.0, 0.0, 0.12);

        NavFlightRecorder.Snapshot s1 = new NavFlightRecorder.Snapshot();
        s1.edgeIndex = scenario.descentEdgeIndex();
        s1.edgeDy = -1;
        s1.playerX = 0.52;
        s1.playerY = 70.0;
        s1.playerZ = 0.1;
        s1.velX = 0.0;
        s1.velZ = 0.21;
        s1.onGround = false;
        s1.yawBefore = 0.0f;
        s1.desiredYaw = 0.0f;
        s1.yawAfter = 0.0f;
        s1.yawDelta = 0.0f;
        s1.moveBack = true;
        telemetry.onSnapshot(s1);

        NavFlightRecorder.Snapshot s2 = new NavFlightRecorder.Snapshot();
        s2.edgeIndex = scenario.descentEdgeIndex();
        s2.edgeDy = -1;
        s2.playerX = 0.51;
        s2.playerY = 69.0;
        s2.playerZ = 1.62;
        s2.horizontalDist = 0.12;
        s2.onGround = true;
        s2.waypointAdvanced = true;
        s2.yawBefore = 0.0f;
        s2.desiredYaw = 0.0f;
        s2.yawAfter = 0.0f;
        s2.yawDelta = 0.0f;
        telemetry.onSnapshot(s2);

        var summary = telemetry.endTrial("REACHED", "NONE", true, 1L, true);
        assertNotNull(summary);
        assertEquals("TERMINAL_DESCENT", summary.scenarioId());
        assertEquals("trial-tel-1", summary.trialId());
        assertEquals(2, summary.frameCount());
        assertEquals(1, summary.moveBackTicks());
        assertEquals(0, summary.yawFlipCount());
        assertTrue(summary.inputsClearedOnExit());
    }
}
