package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import baritone.api.utils.input.Input;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.mcaicore.C4OakMission;
import dev.mcaicore.ControlManager;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.StatusSnapshot;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Isolated development-only navigation test harness for reproducible N1-B4E A/B comparisons.
 * Reuses {@link C4FabricExecution.Route}, {@link CoreEngine}, {@link ControlManager}, and
 * {@link NavFlightRecorder} without creating a second navigation controller.
 */
public final class NavTestHarness implements DevNavHarnessBridge {
    static final int MAX_TRIAL_TICKS = 160;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,80}");
    private static final Logger DEFAULT_LOG = LoggerFactory.getLogger("MinecraftAICoreNavTest");

    interface RouteDriver {
        String tick(long tick);
        String failure();
        void cancel();
    }

    @FunctionalInterface
    interface RouteFactory {
        RouteDriver create(NavTestFixture.Scenario scenario);
    }

    record RunRequest(String session, long epoch, String commandId, String trialId, String scenarioName) { }
    private record PendingRun(RunRequest req, NavTestFixture.Scenario scenario, boolean manual) { }

    private static final class ActiveTrial {
        final String session;
        final long epoch;
        final String taskId;
        final String stopCommandId;
        final String trialId;
        final NavTestFixture.Scenario scenario;
        final RouteDriver route;
        final long startTick;

        ActiveTrial(String session, long epoch, String taskId, String trialId,
                    NavTestFixture.Scenario scenario, RouteDriver route, long startTick) {
            this.session = session;
            this.epoch = epoch;
            this.taskId = taskId;
            this.stopCommandId = "navtest-stop-" + UUID.randomUUID();
            this.trialId = trialId;
            this.scenario = scenario;
            this.route = route;
            this.startTick = startTick;
        }
    }

    private final BooleanSupplier enabled;
    private final BooleanSupplier bridgeAvailable;
    private final Supplier<NavTestFixture.VerificationResult> fixtureVerifier;
    private final BooleanSupplier unrelatedMissionActive;
    private final RouteFactory customRouteFactory;
    private final NavTestTelemetry customTelemetry;
    private final Runnable customClearInputs;
    private final BooleanSupplier customInputsClearCheck;
    private final Logger log;

    private MinecraftSession sessionBindings;
    private CoreEngine engine;
    private ControlManager control;
    private NavTestTelemetry telemetry;
    private PendingRun pending;
    private ManualTestRunner manual;
    private String manualTrial;
    private String manualOutcome;

    @Override public boolean recordsManualTests() {
        return Boolean.getBoolean("mcaicore.manualTestRunner");
    }
    private ActiveTrial active;
    private volatile String lastOutcome = "NONE";
    private volatile NavTestTelemetry.Summary lastSummary;

    private record MinecraftSession(net.minecraft.client.Minecraft client, C4FabricExecution execution,
                                    C4OakMission oakMission, C4Commands c4Commands) { }

    public NavTestHarness() {
        this(() -> Boolean.getBoolean("mcaicore.navHarness"),
                McpFabricBridgeProbe::isModAndBridgeAvailable,
                null,
                null,
                null,
                null,
                null,
                null,
                DEFAULT_LOG);
    }

    NavTestHarness(BooleanSupplier enabled, BooleanSupplier bridgeAvailable,
                   Supplier<NavTestFixture.VerificationResult> fixtureVerifier,
                   BooleanSupplier unrelatedMissionActive,
                   RouteFactory routeFactory, NavTestTelemetry telemetry,
                   Runnable clearInputs, BooleanSupplier inputsClearCheck, Logger log) {
        this.enabled = Objects.requireNonNull(enabled);
        this.bridgeAvailable = Objects.requireNonNull(bridgeAvailable);
        this.fixtureVerifier = fixtureVerifier;
        this.unrelatedMissionActive = unrelatedMissionActive;
        this.customRouteFactory = routeFactory;
        this.customTelemetry = telemetry;
        this.customClearInputs = clearInputs;
        this.customInputsClearCheck = inputsClearCheck;
        this.log = log != null ? log : DEFAULT_LOG;
    }

    @Override public void registerCommands() {
        if (recordsManualTests()) {
            manual = new ManualTestRunner(this);
            manual.register();
        }
        if (!enabled.getAsBoolean()) return;
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> {
            if (environment.includeDedicated && !environment.includeIntegrated) return;
            var root = Commands.literal("mcaicore-nav-test")
                    .requires(source -> C4Commands.bridgeSourceAllowed(
                            source.getServer().isDedicatedServer(), source.getEntity() != null))
                    .then(Commands.literal("status").executes(ctx -> {
                        ctx.getSource().sendSuccess(() -> Component.literal(statusText()), false);
                        return 1;
                    }))
                    .then(Commands.literal("prepare")
                            .then(Commands.argument("scenario", StringArgumentType.word()).executes(ctx -> {
                                String name = StringArgumentType.getString(ctx, "scenario");
                                var scenario = NavTestFixture.parseScenario(name);
                                if (scenario == null) {
                                    ctx.getSource().sendFailure(Component.literal("REJECTED_UNSUPPORTED_SCENARIO"));
                                    return 0;
                                }
                                if (isActive() || isUnrelatedMissionActive()) {
                                    ctx.getSource().sendFailure(Component.literal("REJECTED_MISSION_ACTIVE"));
                                    return 0;
                                }
                                boolean ok = NavTestFixture.prepareScenario(ctx.getSource().getServer(), scenario);
                                if (!ok) {
                                    ctx.getSource().sendFailure(Component.literal("REJECTED_FIXTURE_INVALID"));
                                    return 0;
                                }
                                ctx.getSource().sendSuccess(() -> Component.literal("PREPARED:" + scenario.id().name()), false);
                                return 1;
                            })))
                    .then(Commands.literal("run")
                            .then(Commands.argument("payload", StringArgumentType.greedyString()).executes(ctx -> {
                                var bindings = sessionBindings;
                                boolean integrated = bindings != null && bindings.client().getSingleplayerServer() != null;
                                StatusSnapshot snap = engine != null ? engine.statusSnapshot() : null;
                                String res = offerRun(StringArgumentType.getString(ctx, "payload"), snap, integrated);
                                if ("QUEUED_FOR_NAV_TEST".equals(res)) {
                                    ctx.getSource().sendSuccess(() -> Component.literal(res), false);
                                    return 1;
                                }
                                ctx.getSource().sendFailure(Component.literal(res));
                                return 0;
                            })));
            dispatcher.register(root);
        });
    }

    @Override public void onNewSession(net.minecraft.client.Minecraft client, CoreEngine engine, ControlManager control,
                                       C4FabricExecution execution, C4OakMission oakMission, C4Commands c4Commands, Runnable cancelMission) {
        this.engine = engine;
        this.control = control;
        this.sessionBindings = new MinecraftSession(client, execution, oakMission, c4Commands);
        Path outDir = client != null && client.gameDirectory != null
                ? client.gameDirectory.toPath().resolve("logs").resolve("mcaicore-nav-test")
                : null;
        this.telemetry = customTelemetry != null ? customTelemetry : new NavTestTelemetry(outDir);
        this.pending = null;
        this.active = null;
        if (manual != null) manual.newSession(client, engine, cancelMission);
    }

    void attachForTest(CoreEngine engine, ControlManager control) {
        this.engine = engine;
        this.control = control;
        this.telemetry = customTelemetry;
        this.pending = null;
        this.active = null;
    }

    synchronized String offerRun(String payload, StatusSnapshot snapshot, boolean integrated) {
        if (!enabled.getAsBoolean()) return "REJECTED_HARNESS_DISABLED";
        if (!integrated || !bridgeAvailable.getAsBoolean()) return "REJECTED_NOT_READY";
        RunRequest req = parseRun(payload);
        if (req == null) return "REJECTED_SCHEMA";
        return queue(req, snapshot, false);
    }

    synchronized String offerManual(String trialId, NavTestFixture.Scenario scenario, StatusSnapshot snapshot) {
        if (manual == null || !manual.allowed()) return "REJECTED_NOT_READY";
        var request = new RunRequest(snapshot.sessionId(), snapshot.controlEpoch(),
                UUID.randomUUID().toString(), trialId, scenario.id().name());
        String result = queue(request, snapshot, true);
        if ("QUEUED_FOR_NAV_TEST".equals(result)) {
            manualTrial = trialId;
            manualOutcome = null;
        }
        return result;
    }

    String manualOutcome(String trialId) {
        return trialId.equals(manualTrial) ? manualOutcome : null;
    }

    synchronized void stopManual(String trialId, String reason) {
        if (!trialId.equals(manualTrial)) return;
        if (pending != null && pending.manual() && trialId.equals(pending.req().trialId())) {
            pending = null;
            manualOutcome = reason;
        }
        if (active != null && trialId.equals(active.trialId)) {
            finishTrial(reason, reason, engine.statusSnapshot(), true);
        }
    }

    boolean availableForManual(StatusSnapshot snapshot) {
        return pending == null && active == null && !isUnrelatedMissionActive() && snapshot.inWorld()
                && snapshot.activeTaskId() == null && snapshot.owner() == ControlOwner.NONE
                && snapshot.hold() == ControlManager.HumanHold.NONE && !snapshot.baritone().pathing()
                && !snapshot.threatPresent();
    }

    private String queue(RunRequest req, StatusSnapshot snapshot, boolean manualRequest) {
        NavTestFixture.Scenario scenario = NavTestFixture.parseScenario(req.scenarioName());
        if (scenario == null) return "REJECTED_UNSUPPORTED_SCENARIO";
        if (snapshot == null || !snapshot.inWorld()) return "REJECTED_NOT_READY";
        if (!req.session().equals(snapshot.sessionId())) return "REJECTED_SESSION_MISMATCH";
        if (req.epoch() != snapshot.controlEpoch()) return "REJECTED_STALE_EPOCH";
        if (active != null || pending != null) return "REJECTED_HARNESS_BUSY";
        if (isUnrelatedMissionActive()
                || snapshot.activeTaskId() != null
                || snapshot.owner() != ControlOwner.NONE
                || snapshot.hold() != ControlManager.HumanHold.NONE) {
            return "REJECTED_MISSION_ACTIVE";
        }
        NavTestFixture.VerificationResult fx = verifyFixture();
        if (fx == null || !fx.valid()) return "REJECTED_FIXTURE_INVALID";
        pending = new PendingRun(req, scenario, manualRequest);
        return "QUEUED_FOR_NAV_TEST";
    }

    private LiveShadow shadow;
    void observeFact(FlightJournal.Event event) {
        if (shadow != null && event.kind().equals("ServerFact")) shadow.fact(event);
    }

    @Override public void observeRoutes(FabricBaritonePort port, WorldKnowledgeStore knowledge,
                                        java.util.function.Supplier<net.minecraft.core.BlockPos> home,
                                        GoalSubmitter submit) {
        if (manual == null) return;
        manual.submit = submit;
        var observer = new LiveShadow(sessionBindings.client(), knowledge, home);
        shadow = observer;
        port.routeObserver = (points, event) -> observer.route(points, event, engine.statusSnapshot());
    }

    @Override public synchronized void onTick(long tick, StatusSnapshot snapshot, boolean integrated, boolean paused) {
        if (manual != null) {
            if (manualTrial != null && !manual.allowed()) stopManual(manualTrial, "FIXTURE_NOT_AVAILABLE");
            if (shadow != null && !paused && integrated) shadow.tick(snapshot);
            manual.tick(snapshot);
            if (engine != null) snapshot = engine.statusSnapshot();
        }
        if (!enabled.getAsBoolean()
                && !(pending != null && pending.manual())
                && !(active != null && active.trialId.equals(manualTrial))) {
            if (active != null) finishTrial("HARNESS_DISABLED", "HARNESS_DISABLED", snapshot, true);
            pending = null;
            return;
        }
        if (active == null && pending != null) {
            startPending(tick, snapshot, integrated, paused);
            if (active != null && engine != null) {
                snapshot = engine.statusSnapshot();
            }
        }
        if (active == null) return;

        if (!integrated || snapshot == null
                || snapshot.owner() != ControlOwner.AGENT
                || snapshot.hold() != ControlManager.HumanHold.NONE
                || !active.taskId.equals(snapshot.activeTaskId())
                || active.epoch != snapshot.controlEpoch()) {
            finishTrial("CONTROL_REVOKED", "OWNERSHIP_OR_EPOCH_REVOKED", snapshot, false);
            return;
        }
        if (paused) {
            active.route.cancel();
            clearInputs();
            return;
        }
        if (tick - active.startTick >= MAX_TRIAL_TICKS) {
            finishTrial("HARNESS_TIMEOUT", "BOUNDED_DEADLINE_EXCEEDED", snapshot, true);
            return;
        }
        String res = active.route.tick(tick);
        if ("REACHED".equals(res)) {
            finishTrial("REACHED", "NONE", snapshot, true);
        } else if ("FAILED".equals(res)) {
            finishTrial("FAILED", active.route.failure(), snapshot, true);
        }
    }

    @Override public synchronized void onControlRevoked(String reason) {
        if (active != null) {
            StatusSnapshot snap = engine != null ? engine.statusSnapshot() : null;
            finishTrial("CONTROL_REVOKED", reason != null ? reason : "CONTROL_REVOKED", snap, false);
        }
        if (pending != null && pending.manual()) manualOutcome = reason;
        pending = null;
        if (manual != null) manual.controlRevoked(reason == null ? "CONTROL_REVOKED" : reason);
    }

    @Override public synchronized void onDisconnect() {
        if (active != null) {
            StatusSnapshot snap = engine != null ? engine.statusSnapshot() : null;
            finishTrial("DISCONNECTED", "DISCONNECTED", snap, false);
        }
        pending = null;
        if (manual != null) manual.disconnect();
    }

    @Override public boolean isActive() {
        return active != null;
    }

    NavTestTelemetry.Summary lastSummary() {
        return lastSummary;
    }

    byte[] manualNavigationEvidence(String trialId) {
        var summary = lastSummary;
        return summary != null && trialId.equals(summary.trialId())
                ? telemetry.serializeJson(summary, summary.frameCount()) : null;
    }

    String lastOutcome() {
        return lastOutcome;
    }

    private void startPending(long tick, StatusSnapshot snapshot, boolean integrated, boolean paused) {
        PendingRun run = pending;
        pending = null;
        if (run == null || !integrated || paused || snapshot == null || !snapshot.inWorld()
                || !snapshot.inputReady() || snapshot.threatPresent() || snapshot.manualMovementActive()
                || !run.req().session().equals(snapshot.sessionId())
                || run.req().epoch() != snapshot.controlEpoch()
                || isUnrelatedMissionActive()
                || snapshot.activeTaskId() != null
                || snapshot.owner() != ControlOwner.NONE
                || snapshot.hold() != ControlManager.HumanHold.NONE
                || !verifyFixture().valid()) {
            lastOutcome = "REJECTED_AT_START";
            if (run != null && run.manual()) manualOutcome = lastOutcome;
            return;
        }
        String taskId = "navtest-" + run.req().trialId() + "-" + UUID.randomUUID().toString().substring(0, 8);
        var result = engine.startPrototypeOakTask(
                snapshot.sessionId(), snapshot.controlEpoch(), taskId, 1, 8);
        if (!result.accepted()) {
            lastOutcome = "REJECTED_START_" + result.rejection().name();
            if (run.req().trialId().equals(manualTrial)) manualOutcome = lastOutcome;
            return;
        }
        long acquiredEpoch = engine.statusSnapshot().controlEpoch();
        if (telemetry != null) {
            double px = 0, py = 0, pz = 0, vx = 0, vy = 0, vz = 0;
            if (sessionBindings != null && sessionBindings.client().player != null) {
                var p = sessionBindings.client().player;
                px = p.getX(); py = p.getY(); pz = p.getZ();
                var v = p.getDeltaMovement();
                vx = v.x; vy = v.y; vz = v.z;
            }
            telemetry.beginTrial(run.scenario(), run.req().trialId(), artifactVersion(),
                    acquiredEpoch, px, py, pz, vx, vy, vz);
        }
        if (sessionBindings != null && sessionBindings.execution() != null && telemetry != null) {
            sessionBindings.execution().navRecorder().setTrialObserver(telemetry::onSnapshot);
        }
        RouteDriver driver = createRouteDriver(run.scenario());
        active = new ActiveTrial(snapshot.sessionId(), acquiredEpoch, taskId, run.req().trialId(),
                run.scenario(), driver, tick);
        log.info("MCAICORE NAV_TEST start scenario={} trialId={} taskId={} epoch={}",
                run.scenario().id(), run.req().trialId(), taskId, acquiredEpoch);
    }

    private void finishTrial(String outcome, String failureReason, StatusSnapshot snapshot, boolean releaseEngine) {
        ActiveTrial trial = active;
        active = null;
        if (trial == null) return;
        try {
            trial.route.cancel();
        } finally {
            clearInputs();
            if (sessionBindings != null && sessionBindings.execution() != null) {
                sessionBindings.execution().navRecorder().setTrialObserver(null);
            }
            if (releaseEngine && engine != null) {
                StatusSnapshot current = engine.statusSnapshot();
                if (trial.taskId.equals(current.activeTaskId()) && trial.epoch == current.controlEpoch()) {
                    engine.stopExternalTask(trial.session, trial.epoch, trial.stopCommandId, trial.taskId, outcome);
                }
            }
            long epochAfter = engine != null ? engine.statusSnapshot().controlEpoch() : -1L;
            if (telemetry != null) {
                lastSummary = telemetry.endTrial(outcome, failureReason, true, epochAfter, areInputsCleared());
            }
            lastOutcome = outcome;
            if (trial.trialId.equals(manualTrial)) manualOutcome = outcome + ":" + failureReason;
            log.info("MCAICORE NAV_TEST finish scenario={} trialId={} outcome={} reason={} epochAfter={}",
                    trial.scenario.id(), trial.trialId, outcome, failureReason, epochAfter);
        }
    }

    private RouteDriver createRouteDriver(NavTestFixture.Scenario scenario) {
        if (customRouteFactory != null) {
            return customRouteFactory.create(scenario);
        }
        var exec = sessionBindings.execution();
        C4FabricExecution.DevRoute route = exec.createDevRoute(
                "NAV_TEST_" + scenario.id().name(), scenario.target());
        return new RouteDriver() {
            @Override public String tick(long tick) { return route.tick(tick); }
            @Override public String failure() { return route.failure(); }
            @Override public void cancel() { route.cancel(); }
        };
    }

    private void clearInputs() {
        if (customClearInputs != null) {
            customClearInputs.run();
            return;
        }
        if (sessionBindings != null && sessionBindings.client() != null) {
            // Release only the native route owned by this controller.
            sessionBindings.execution().preemptNativeNavigation("DEV_ROUTE_CANCEL");
        }
    }

    private boolean areInputsCleared() {
        if (customInputsClearCheck != null) return customInputsClearCheck.getAsBoolean();
        if (sessionBindings == null) return false;
        var inputs = BaritoneAPI.getProvider().getPrimaryBaritone().getInputOverrideHandler();
        for (Input input : Input.values()) {
            if (inputs.isInputForcedDown(input)) return false;
        }
        return true;
    }

    private boolean isUnrelatedMissionActive() {
        if (unrelatedMissionActive != null && unrelatedMissionActive.getAsBoolean()) return true;
        if (sessionBindings == null) return false;
        return (sessionBindings.oakMission() != null && sessionBindings.oakMission().active())
                || (sessionBindings.c4Commands() != null && sessionBindings.c4Commands().sequenceReserved());
    }

    private NavTestFixture.VerificationResult verifyFixture() {
        if (fixtureVerifier != null) return fixtureVerifier.get();
        if (sessionBindings == null || sessionBindings.client() == null) {
            return new NavTestFixture.VerificationResult(false, "NO_CLIENT");
        }
        return NavTestFixture.verifyIntegratedServer(sessionBindings.client().getSingleplayerServer());
    }

    private String statusText() {
        return "NAV_TEST active=" + isActive() + " lastOutcome=" + lastOutcome
                + " fixtureId=" + NavTestFixture.FIXTURE_ID
                + " geometrySha256=" + NavTestFixture.geometrySha256();
    }

    private static String artifactVersion() {
        try {
            return FabricLoader.getInstance().getModContainer("mcaicore")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString())
                    .orElse("UNKNOWN");
        } catch (RuntimeException unavailable) {
            return "TEST";
        }
    }

    static RunRequest parseRun(String payload) {
        if (payload == null || payload.length() > 290) return null;
        String[] fields = payload.strip().split("\\s+");
        if (fields.length != 5) return null;
        try {
            String session = fields[0];
            long epoch = Long.parseLong(fields[1]);
            if (epoch < 0) return null;
            String commandId = fields[2];
            String trialId = fields[3];
            String scenario = fields[4];
            if (!ID.matcher(session).matches() || !ID.matcher(commandId).matches()
                    || !ID.matcher(trialId).matches() || !ID.matcher(scenario).matches()) {
                return null;
            }
            return new RunRequest(session, epoch, commandId, trialId, scenario);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
