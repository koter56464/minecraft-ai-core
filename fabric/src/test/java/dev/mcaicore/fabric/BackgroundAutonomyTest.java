package dev.mcaicore.fabric;

import dev.mcaicore.BaritonePort;
import dev.mcaicore.BlockValidationPort;
import dev.mcaicore.C4OakMission;
import dev.mcaicore.C4Sequence;
import dev.mcaicore.C4SessionCredit;
import dev.mcaicore.ControlManager;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.GuardPort;
import dev.mcaicore.SafetyReading;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.SurvivalGuard;
import dev.mcaicore.WorldPort;
import org.junit.jupiter.api.Test;
import org.slf4j.helpers.NOPLogger;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

final class BackgroundAutonomyTest {
    private static final String SESSION = "bg-session-1";

    private static final class Harness {
        final AtomicBoolean baritoneDriving = new AtomicBoolean();
        final AtomicBoolean paused = new AtomicBoolean(false);
        final AtomicBoolean windowActive = new AtomicBoolean(true);
        final AtomicBoolean screenOpen = new AtomicBoolean(false);
        final AtomicBoolean overlayOpen = new AtomicBoolean(false);
        final AtomicBoolean backgroundAutonomy = new AtomicBoolean(false);
        final AtomicBoolean bridgeEstopAvailable = new AtomicBoolean(true);
        final AtomicBoolean manualInput = new AtomicBoolean(false);
        final AtomicLong tick = new AtomicLong();
        final AtomicLong clock = new AtomicLong();
        final List<ControlManager.Transition> transitions = new ArrayList<>();

        final WorldPort world = (WorldPort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{WorldPort.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "stopAllMovement" -> {
                            baritoneDriving.set(false);
                            return null;
                        }
                        case "isBaritoneDriving" -> { return baritoneDriving.get(); }
                        case "hasUsablePickaxe", "isGuardSafetyRestored" -> { return true; }
                        case "inventorySnapshot" -> { return java.util.Map.of(); }
                        case "cancelTaskMovement", "pauseTaskMovement", "resumeOrReplanTaskMovement",
                                "performGuardStep", "releaseMovementAndMining", "onGuardRelease" -> { return null; }
                        case "readSafety" -> {
                            return new SafetyReading(true, false, false, 300, 300, 20, true, true,
                                    false, false, false, true);
                        }
                        default -> {
                            Class<?> rt = method.getReturnType();
                            if (rt == boolean.class) return false;
                            if (rt == int.class) return 0;
                            if (rt == long.class) return 0L;
                            return null;
                        }
                    }
                });

        final BaritonePort baritone = (BaritonePort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{BaritonePort.class}, (proxy, method, args) -> {
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class) return false;
                    if (rt == int.class) return 0;
                    if (rt == long.class) return 0L;
                    return StatusSnapshot.BaritoneStatus.INACTIVE;
                });

        final C4OakMission.Game game = (C4OakMission.Game) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{C4OakMission.Game.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "safeHome" -> { return new C4OakMission.Home("minecraft:overworld", 0.5, 64.0, 0.5); }
                        case "tick" -> { return new C4OakMission.Step(C4OakMission.Phase.MINING, null); }
                        case "stop" -> { baritoneDriving.set(false); return null; }
                        default -> { return null; }
                    }
                });

        final GuardPort guardPort = (GuardPort) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{GuardPort.class}, (proxy, method, args) -> {
                    if ("readSafety".equals(method.getName())) {
                        return new SafetyReading(true, false, false, 300, 300, 20, true, true,
                                false, false, false, true);
                    }
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class) return false;
                    if (rt == int.class) return 0;
                    if (rt == long.class) return 0L;
                    return null;
                });

        final CoreEngine engine = new CoreEngine(world, baritone, id -> new BlockValidationPort.Block(false, 1));
        final ControlManager control = new ControlManager(engine, world);
        final SurvivalGuard guard = new SurvivalGuard(control, guardPort, () -> new SurvivalGuard.Reading(
                guardPort.readSafety(), false, false, 20f, false));
        final C4OakMission mission = new C4OakMission(engine, game, ignored -> { });
        final C4SessionCredit credit = new C4SessionCredit();
        final C4Sequence sequence = new C4Sequence(engine, mission, credit, () -> true, () -> true,
                () -> FabricWorldPort.isManualInputActive(
                        windowActive.get(), screenOpen.get() || overlayOpen.get(), manualInput.get()));
        final C4Commands commands = new C4Commands(() -> engine.statusSnapshot(), NOPLogger.NOP_LOGGER, clock::get,
                bridgeEstopAvailable::get);

        Harness() {
            commands.attach(sequence);
            for (int i = 0; i <= CoreEngine.BOOTSTRAP_MIN_TICKS; i++) {
                tickWorld();
            }
            commands.syncSequence();
        }

        C4InputReadiness sampleReadiness() {
            return C4InputReadiness.sample(
                    tick.incrementAndGet(),
                    windowActive.get(),
                    backgroundAutonomy.get(),
                    commands.isBridgeEmergencyStopAvailable(bridgeEstopAvailable.get()),
                    () -> true,
                    screenOpen::get,
                    overlayOpen::get);
        }

        void tickWorld() {
            control.runLocked(() -> {
                var input = sampleReadiness();
                boolean manualDown = FabricWorldPort.isManualInputActive(
                        windowActive.get(), screenOpen.get() || overlayOpen.get(), manualInput.get());
                engine.observeWorldTick(SESSION, new CoreEngine.WorldTick(
                        true, paused.get(), input.autonomousReady(), true, true, true,
                        false, manualDown, StatusSnapshot.BaritoneStatus.INACTIVE));
                if (manualDown && control.owner() == ControlManager.Authority.AGENT) {
                    var t = control.onHumanInput(true, baritoneDriving.get());
                    transitions.add(t);
                    if (t.kind() == ControlManager.TransitionKind.HUMAN_OVERRIDE) {
                        commands.invalidate(mission, t.kind().name());
                        commands.observeSequence();
                    }
                }
                guard.tick(engine::tick, manualDown);
                commands.observeSequence();
                commands.tick(mission, engine.statusSnapshot(), bridgeEstopAvailable.get(), input);
            });
        }

        String submitOpen(String cmdId) {
            long epoch = engine.statusSnapshot().controlEpoch();
            var req = new C4Sequence.Request(C4Sequence.Action.OPEN, SESSION, epoch, cmdId, "seq", 0);
            return commands.submitSequence(req, bridgeEstopAvailable.get(), sampleReadiness());
        }

        String enqueueAndStartTask(String cmdId, String taskId) {
            long epoch = engine.statusSnapshot().controlEpoch();
            var enq = new C4Sequence.Request(C4Sequence.Action.ENQUEUE, SESSION, epoch, cmdId, taskId, 4);
            String enqResult = commands.submitSequence(enq, bridgeEstopAvailable.get(), sampleReadiness());
            if (!"ACCEPTED".equals(enqResult)) return enqResult;
            var run = new C4Sequence.Request(C4Sequence.Action.RUN, SESSION, epoch, cmdId + "-run", "seq", 0);
            return commands.submitSequence(run, bridgeEstopAvailable.get(), sampleReadiness());
        }
    }

    @Test
    void profileSettingIsExplicitAndFailsClosedOnMalformedConfig(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws java.io.IOException {
        assertEquals(new C4ExecutionSettings(false, true), C4ExecutionSettings.load(dir, NOPLogger.NOP_LOGGER));
        var settings = dir.resolve("mcaicore.properties");
        java.nio.file.Files.writeString(settings, "backgroundAutonomy=true\nopenScreenAutonomy=false\n");
        assertEquals(new C4ExecutionSettings(true, false), C4ExecutionSettings.load(dir, NOPLogger.NOP_LOGGER));
        java.nio.file.Files.writeString(settings, "backgroundAutonomy=maybe\n");
        assertFalse(C4ExecutionSettings.load(dir, NOPLogger.NOP_LOGGER).backgroundAutonomy());
    }

    @Test
    void defaultOffPreservesForegroundOnlyAdmission() {
        assertFalse(Boolean.getBoolean(C4ExecutionSettings.BACKGROUND_PROPERTY));
        var h = new Harness();
        h.windowActive.set(false);
        h.tickWorld();

        var input = h.sampleReadiness();
        assertFalse(input.humanInputReady());
        assertFalse(input.autonomousReady());
        assertEquals("REJECTED_NOT_READY", h.submitOpen("open-off"));
    }

    @Test
    void foregroundScreensAndAuthenticatedBackgroundAreIndependent() {
        var foreground = C4InputReadiness.sample(1, true, false, false,
                () -> true, () -> true, () -> false, () -> true);
        assertTrue(foreground.autonomousReady());
        assertFalse(foreground.humanInputReady());
        assertFalse(C4InputReadiness.sample(2, false, true, false,
                () -> true, () -> true, () -> false, () -> true).autonomousReady());
        assertFalse(C4InputReadiness.sample(3, false, true, true,
                () -> true, () -> true, () -> false, () -> false).autonomousReady());
        assertTrue(C4InputReadiness.sample(4, false, true, true,
                () -> true, () -> true, () -> false, () -> true).autonomousReady());
        assertFalse(C4InputReadiness.sample(5, true, true, true,
                () -> true, () -> true, () -> true, () -> true).autonomousReady());
    }

    @Test
    void focusedMissionFailsClosedOnAnOverlayWithoutPhysicalInputAndDoesNotResume() {
        var h = new Harness();
        assertEquals("ACCEPTED", h.submitOpen("open-overlay-loss"));
        assertEquals("ACCEPTED", h.enqueueAndStartTask("enq-overlay-loss", "task-overlay-loss"));
        h.tickWorld();
        assertTrue(h.mission.owns(h.engine.statusSnapshot()));
        long before = h.engine.statusSnapshot().controlEpoch();
        h.baritoneDriving.set(true);

        h.overlayOpen.set(true);
        h.tickWorld();
        assertFalse(h.mission.owns(h.engine.statusSnapshot()));
        assertEquals("CONTROL_UNAVAILABLE", h.engine.statusSnapshot().lastTaskReason());
        assertTrue(h.engine.statusSnapshot().controlEpoch() > before);
        assertFalse(h.baritoneDriving.get());

        h.overlayOpen.set(false);
        h.tickWorld();
        assertTrue(h.sampleReadiness().autonomousReady());
        assertFalse(h.mission.owns(h.engine.statusSnapshot()));
        assertFalse(h.baritoneDriving.get());
    }

    @Test
    void optInOnAllowsUnfocusedAdmissionOnlyWithBridgeEstop() {
        var h = new Harness();
        h.backgroundAutonomy.set(true);
        h.windowActive.set(false);
        h.bridgeEstopAvailable.set(true);
        h.tickWorld();

        var input = h.sampleReadiness();
        assertFalse(input.humanInputReady());
        assertTrue(input.autonomousReady());
        assertEquals("ACCEPTED", h.submitOpen("open-bg-on"));

        var hNoBridge = new Harness();
        hNoBridge.backgroundAutonomy.set(true);
        hNoBridge.windowActive.set(false);
        hNoBridge.bridgeEstopAvailable.set(false);
        hNoBridge.tickWorld();

        var blocked = hNoBridge.sampleReadiness();
        assertFalse(blocked.autonomousReady());
        assertEquals("REJECTED_NOT_READY", hNoBridge.submitOpen("open-no-bridge"));
    }

    @Test
    void validActiveMissionSurvivesFocusLossWhenEnabledAndStopsWhenDisabled() {
        var h = new Harness();
        h.backgroundAutonomy.set(true);
        assertEquals("ACCEPTED", h.submitOpen("open-1"));
        assertEquals("ACCEPTED", h.enqueueAndStartTask("enq-1", "task-1"));
        h.tickWorld();
        assertTrue(h.mission.owns(h.engine.statusSnapshot()));
        long epochBefore = h.engine.statusSnapshot().controlEpoch();

        h.windowActive.set(false);
        h.tickWorld();
        assertTrue(h.mission.owns(h.engine.statusSnapshot()));
        assertEquals(epochBefore, h.engine.statusSnapshot().controlEpoch());

        h.backgroundAutonomy.set(false);
        h.tickWorld();
        assertFalse(h.mission.owns(h.engine.statusSnapshot()));
    }

    @Test
    void guiOverlayPausedWorldAndInvalidOwnershipStillRejectOrStop() {
        var h = new Harness();
        h.backgroundAutonomy.set(true);
        h.windowActive.set(false);

        h.screenOpen.set(true);
        h.tickWorld();
        assertFalse(h.sampleReadiness().autonomousReady());
        assertEquals("REJECTED_NOT_READY", h.submitOpen("open-screen"));
        h.screenOpen.set(false);

        h.overlayOpen.set(true);
        h.tickWorld();
        assertFalse(h.sampleReadiness().autonomousReady());
        assertEquals("REJECTED_NOT_READY", h.submitOpen("open-overlay"));
        h.overlayOpen.set(false);

        h.paused.set(true);
        h.tickWorld();
        assertEquals("REJECTED_NOT_READY", h.submitOpen("open-paused"));
        h.paused.set(false);

        h.tickWorld();
        assertEquals("ACCEPTED", h.submitOpen("open-ok"));
        assertEquals("ACCEPTED", h.enqueueAndStartTask("enq-ok", "task-ok"));
        h.tickWorld();
        assertTrue(h.mission.owns(h.engine.statusSnapshot()));

        long staleEpoch = h.engine.statusSnapshot().controlEpoch() - 1;
        assertEquals("REJECTED_STALE_EPOCH",
                h.commands.offerSequence("enqueue " + SESSION + " " + staleEpoch + " cmd-stale task-stale 4"));
    }

    @Test
    void unfocusedAuthorizedMiningRetainsBreakAndRejectsInvalidStates() {
        assertTrue(MinecraftAiCoreClient.shouldRetainC4Break(
                true, true, true, false, false, false, false, false, false, true));
        assertTrue(MinecraftAiCoreClient.shouldRetainC4Break(
                true, true, false, true, true, false, false, false, false, true));
        assertFalse(MinecraftAiCoreClient.shouldRetainC4Break(
                true, true, false, false, true, false, false, false, false, true));
        assertFalse(MinecraftAiCoreClient.shouldRetainC4Break(
                true, true, false, true, false, false, false, false, false, true));
        assertFalse(MinecraftAiCoreClient.shouldRetainC4Break(
                true, true, false, true, true, false, false, false, false, false));
        assertFalse(MinecraftAiCoreClient.shouldRetainC4Break(
                true, true, false, true, true, true, false, false, false, true));
        assertFalse(MinecraftAiCoreClient.shouldRetainC4Break(
                true, true, false, true, true, false, true, false, false, true));
        assertFalse(MinecraftAiCoreClient.shouldRetainC4Break(
                true, true, false, true, true, false, false, false, true, true));
    }

    @Test
    void unfocusedDesktopInputDoesNotPreemptAndRefocusInputPreemptsImmediately() {
        var h = new Harness();
        h.backgroundAutonomy.set(true);
        assertEquals("ACCEPTED", h.submitOpen("open-preempt"));
        assertEquals("ACCEPTED", h.enqueueAndStartTask("enq-preempt", "task-preempt"));
        h.tickWorld();
        assertTrue(h.mission.owns(h.engine.statusSnapshot()));

        h.windowActive.set(false);
        h.manualInput.set(true);
        assertFalse(FabricWorldPort.isManualInputActive(false, false, true));
        assertTrue(MinecraftAiCoreClient.shouldRetainC4Break(
                true, true, false, true, true, false, false, true, false, true));
        h.tickWorld();
        assertTrue(h.mission.owns(h.engine.statusSnapshot()));
        assertEquals(ControlManager.Authority.AGENT, h.control.owner());

        h.windowActive.set(true);
        assertTrue(FabricWorldPort.isManualInputActive(true, false, true));
        h.tickWorld();
        assertFalse(h.mission.owns(h.engine.statusSnapshot()));
        assertEquals(ControlManager.Authority.HUMAN, h.control.owner());
    }

    @Test
    void bridgeEstopRemainsEffectiveWithoutFocusAndBlocksSameTickF9() {
        var h = new Harness();
        h.backgroundAutonomy.set(true);
        h.windowActive.set(false);
        h.tickWorld();
        assertEquals("ACCEPTED", h.submitOpen("open-estop"));
        assertEquals("ACCEPTED", h.enqueueAndStartTask("enq-estop", "task-estop"));
        h.tickWorld();
        assertTrue(h.mission.owns(h.engine.statusSnapshot()));

        long epoch = h.engine.statusSnapshot().controlEpoch();
        assertEquals("QUEUED_FOR_EMERGENCY_STOP",
                h.commands.offerEmergencyStop(SESSION + " " + epoch + " bg-estop-1"));
        assertTrue(h.commands.lastEmergencyStopReply().startsWith("QUEUED:"));

        boolean applied = h.control.tick(() -> h.commands.applyEmergencyStops(
                h.control, h.mission, h.baritoneDriving::get, h.world::stopAllMovement, t -> {
                    if (t != null && t.kind() != ControlManager.TransitionKind.NOOP) {
                        h.commands.invalidate(h.mission, t.kind().name());
                        h.commands.observeSequence();
                    }
                }));
        assertTrue(applied);
        assertTrue(h.commands.lastEmergencyStopReply().startsWith("APPLIED:"));
        assertEquals(ControlManager.HumanHold.EMERGENCY_STOP, h.control.hold());
        assertFalse(h.mission.owns(h.engine.statusSnapshot()));
        assertFalse(C4Commands.shouldReleaseLocalF9(false, applied, true));
    }

    @Test
    void internalCapabilityWithoutAuthenticatedTransportFailsClosedForBackgroundAdmission() {
        var transportAvailable = new AtomicBoolean(false);
        var h = new Harness();
        var gatedCommands = new C4Commands(() -> h.engine.statusSnapshot(), NOPLogger.NOP_LOGGER, h.clock::get,
                transportAvailable::get);
        gatedCommands.attach(h.sequence);
        gatedCommands.syncSequence();

        assertTrue(gatedCommands.hasInternalEmergencyStopCapability(true));
        assertFalse(gatedCommands.isBridgeEmergencyStopAvailable(true));

        var blocked = C4InputReadiness.sample(1L, false, true,
                gatedCommands.isBridgeEmergencyStopAvailable(true), () -> true, () -> false, () -> false);
        assertFalse(blocked.autonomousReady());
        h.control.runLocked(() -> {
            h.engine.observeWorldTick(SESSION, new CoreEngine.WorldTick(
                    true, false, blocked.autonomousReady(), true, true, true,
                    false, false, StatusSnapshot.BaritoneStatus.INACTIVE));
            gatedCommands.observeSequence();
        });
        assertEquals("REJECTED_NOT_READY", gatedCommands.submitSequence(
                new C4Sequence.Request(C4Sequence.Action.OPEN, SESSION,
                        h.engine.statusSnapshot().controlEpoch(), "open-no-transport", "seq", 0),
                true, blocked));

        transportAvailable.set(true);
        assertTrue(gatedCommands.isBridgeEmergencyStopAvailable(true));
        assertFalse(gatedCommands.isBridgeEmergencyStopAvailable(false));
    }
}
