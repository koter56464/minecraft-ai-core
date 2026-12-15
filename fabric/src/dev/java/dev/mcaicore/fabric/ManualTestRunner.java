package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.calc.IPath;
import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.Flight;
import dev.mcaicore.StatusSnapshot;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.google.common.util.concurrent.SettableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static dev.mcaicore.fabric.ManualTestEvidence.*;

final class ManualTestRunner {
    private static final Logger LOG = LoggerFactory.getLogger(ManualTestRunner.class);

    private static final long PREPARE_TIMEOUT_NS = TimeUnit.SECONDS.toNanos(15);
    private final NavTestHarness navigation;

    private Minecraft client;
    private CoreEngine engine;
    private Runnable cancelMission;
    DevNavHarnessBridge.GoalSubmitter submit;
    private IntegratedServer server;
    private ManualTestFixture.Identity fixture;
    private ManualTestCatalog catalog;
    private ManualTestEvidence evidence;
    private ManualTestFixture.Identity evidenceFixture;
    private Attempt active;
    private ManualTestCatalog.Scenario activeScenario;
    private ManualTestCatalog.Scenario queuedScenario;
    private long queuedEpoch, queuedDeadline;
    private Attempt restore;
    private SettableFuture<Boolean> operation;
    private long restoreDeadline, restoreEpoch;
    private long prepareDeadline;
    private long prepareEpoch;
    private boolean routeQueued, goalSubmitted, exporting, exportRequested;
    private IPath lastPath;
    private int lastIndex = -1;
    private Component feedback = Component.empty();
    private long stateTick;
    private boolean notesEnabled = true;
    private boolean sequence;
    private boolean openOnEntry;
    private Attempt review;
    private Attempt previousNote;
    private ManualTestMetrics metrics;
    private ManualTestMetrics.Summary lastMetrics;
    private boolean showReview;
    private long observeUntil;
    private net.minecraft.client.tutorial.TutorialSteps previousTutorial;

    ManualTestRunner(NavTestHarness navigation) { this.navigation = navigation; }

    void register() {
        TestObserverCamera.attach(this);
        ManualTestLanguage.initialize(FabricLoader.getInstance().getConfigDir());
        var open = KeyMappingHelper.registerKeyMapping(new KeyMapping("mcaicore.manual.title", InputConstants.Type.KEYBOARD,
                InputConstants.KEY_J, KeyMapping.Category.MISC));
        ClientTickEvents.END_CLIENT_TICK.register(c -> {
            while (open.consumeClick()) {
                if (allowed() && c.gui.screen() == null) open();
            }
        });
        ScreenEvents.AFTER_INIT.register((c, screen, width, height) -> {
            if (!(screen instanceof TitleScreen)) return;
            Screens.getWidgets(screen).add(Button.builder(ui("title"), b -> launch(c, screen))
                    .bounds(6, 6, 150, 20).build());
        });
        UseItemCallback.EVENT.register((player, world, hand) -> useController(player, player.getItemInHand(hand)));
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> useController(player, player.getItemInHand(hand)));
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> useController(player, player.getItemInHand(hand)));
        ClientSendMessageEvents.ALLOW_CHAT.register(this::allowChat);
        ClientLifecycleEvents.CLIENT_STOPPING.register(c -> {
            disconnect();
            if (evidence != null) evidence.awaitWrites();
        });
        try {
            catalog = new ManualTestCatalog();
        } catch (IOException failure) {
            LOG.error("Manual test catalog could not be loaded", failure);
            feedback = ui("message.catalog_failed");
        }
    }

    private void launch(Minecraft client, Screen previous) {
        if (catalog == null) {
            report(client, feedback);
            return;
        }
        openOnEntry = true;
        try {
            if (Files.notExists(ManualTestFixture.expected(client))) {
                ManualTestFixture.reserve(client);
                client.createWorldOpenFlows().createFreshLevel(ManualTestFixture.WORLD,
                        new LevelSettings("Manual Test Runner", GameType.SURVIVAL, LevelSettings.DifficultySettings.DEFAULT,
                                true, WorldDataConfiguration.DEFAULT),
                        new WorldOptions(846069L, false, false), WorldPresets::createTestWorldDimensions, previous);
            } else {
                ManualTestFixture.read(client);
                client.createWorldOpenFlows().openWorld(ManualTestFixture.WORLD, () -> client.gui.setScreen(previous));
            }
        } catch (IOException failure) {
            LOG.warn("Cannot open disposable test world", failure);
            report(client, ui("message.world_failed"));
        }
    }

    void newSession(Minecraft client, CoreEngine engine, Runnable cancelMission) {
        if (this.engine != null) disconnect();
        this.client = client;
        this.engine = engine;
        this.cancelMission = cancelMission;
        this.server = client.getSingleplayerServer();
        if (server == null || server.isPublished() || catalog == null
                || !Files.isDirectory(ManualTestFixture.expected(client))) return;
        try {
            fixture = ManualTestFixture.read(client);
            if (!ManualTestFixture.matches(server, fixture) || !allowed()) {
                fixture = null;
                return;
            }
            if (!fixture.equals(evidenceFixture)) {
                if (evidence != null) evidence.awaitWrites();
                evidence = new ManualTestEvidence(client.gameDirectory.toPath().resolve("mcaicore-manual-tests")
                        .resolve(fixture.id().toString()), catalog.scenarios().getFirst().id());
                evidenceFixture = fixture;
            }
            evidence.attach();
            if (previousTutorial == null) previousTutorial = client.options.tutorialStep;
            client.options.tutorialStep = net.minecraft.client.tutorial.TutorialSteps.NONE;
            client.getTutorial().stop();
            if (!NavFlightRecorder.observeBehavior(event -> {
                if (inFixture()) {
                    evidence.capture(event);
                    if (metrics != null && active != null && active.phase == Phase.RUNNING) metrics.observe(event);
                    navigation.observeFact(event);
                }
            })) throw new IOException("Behavioral recorder unavailable");
            giveController();
            feedback = ui("message.open");
            report(client, feedback);
        } catch (IOException | RuntimeException failure) {
            fixture = null;
            LOG.warn("Manual Test Runner setup failed", failure);
            report(client, ui("message.unavailable"));
        }
    }

    boolean allowed() { return inFixture() && client.player.isAlive(); }

    private boolean inFixture() {
        return fixture != null && server != null && !server.isPublished()
                && client != null && client.getSingleplayerServer() == server && client.player != null
                && client.level != null && client.level.dimension() == Level.OVERWORLD;
    }

    private InteractionResult useController(Player player, ItemStack stack) {
        if (allowed() && player == client.player && ManualTestFixture.isController(stack)) {
            client.execute(this::open);
            // Do not request a UseItem packet for this local tool.
            return InteractionResult.FAIL;
        }
        return InteractionResult.PASS;
    }

    void open() {
        if (!allowed() || evidence == null) return;
        openOnEntry = false;
        if (review != null && queuedScenario == null) {
            openReview();
        } else {
            client.gui.setScreen(new ManualTestScreen(this));
        }
    }

    void giveController() {
        if (!allowed()) return;
        var give = worldAction((player, valid) -> valid.getAsBoolean() && ManualTestFixture.giveController(player));
        give.addListener(() -> {
            if (!give.resultNow()) report(client, ui("message.item_failed"));
        }, client);
    }

    private boolean allowChat(String message) {
        if (!notesEnabled || !inFixture() || evidence == null) return true;
        if (isBaritoneCommand(message)) return true;
        Attempt attempt = previousNote == null ? (active == null ? selectedAttempt() : active) : previousNote;
        previousNote = null;
        if (attempt == null) {
            report(client, ui("message.note_no_attempt"));
            return false;
        }
        try {
            boolean full = evidence.note(attempt, message, client.level.getGameTime(), engine.statusSnapshot());
            report(client, ui(full ? "message.note_saved" : "message.note_partial"));
        } catch (RuntimeException failure) {
            LOG.error("Could not save local test remark", failure);
            report(client, ui("message.note_failed"));
        }
        return false;
    }

    private static boolean isBaritoneCommand(String message) {
        String prefix = BaritoneAPI.getSettings().prefix.value;
        if (prefix.isEmpty() || !message.startsWith(prefix)) return false;
        String command = message.substring(prefix.length()).stripLeading().split("\\s+", 2)[0];
        return BaritoneAPI.getProvider().getPrimaryBaritone().getCommandManager().getCommand(command) != null;
    }

    void tick(StatusSnapshot status) {
        if (!allowed()) {
            if (inFixture() && !client.player.isAlive() && active != null) {
                finish(Phase.FINISHED, Automatic.FAIL, "PLAYER_DIED");
                export();
            }
            if (fixture != null && (client.getSingleplayerServer() != server || server.isPublished())) disconnect();
            if (evidence != null) {
                evidence.tick();
                completeExportRequest();
            }
            return;
        }
        if (openOnEntry && client.gui.screen() == null && status.inputReady()) {
            openOnEntry = false;
            if (!selected().runnable()) select(runnableScenarios().getFirst());
            openCatalog();
        }
        evidence.tick();
        completeExportRequest();
        if (active != null || restore != null || status.baritone().pathing() || lastPath != null) sampleState(status);
        if (restore != null) {
            tickRestore(status);
        }
        if (queuedScenario != null) tickQueued(status);
        if (active == null) {
            if (showReview && queuedScenario == null && client.gui.screen() == null
                    && status.hold() == ControlManager.HumanHold.NONE && status.owner() != ControlOwner.HUMAN
                    && !status.manualMovementActive()) openReview();
            return;
        }
        if (active.phase != Phase.PREPARING && (status.hold() != ControlManager.HumanHold.NONE
                || status.owner() == ControlOwner.HUMAN)) {
            finish(Phase.INTERRUPTED, Automatic.INTERRUPTED, "HUMAN_INPUT");
            return;
        }
        if (metrics != null && active.phase == Phase.RUNNING) metrics.sample(client.level.getGameTime(), client.player, status);
        if (active.phase == Phase.PREPARING) {
            tickPrepare(status);
        } else if (operation != null) {
            if (operation.isDone()) {
                boolean ok = operation.resultNow();
                operation = null;
                if (!ok) stop("SPAWN_FAILED");
            } else if (System.nanoTime() >= prepareDeadline) {
                stop("SPAWN_FAILED");
            }
        } else if (active.automatic == Automatic.PENDING) {
            String result = navigation.manualOutcome(active.id);
            if (result != null) {
                Automatic verdict = result.startsWith("REACHED:") ? Automatic.PASS :
                        result.startsWith("FAILED:") || result.startsWith("HARNESS_TIMEOUT:") ? Automatic.FAIL :
                                Automatic.INTERRUPTED;
                finish(verdict == Automatic.INTERRUPTED ? Phase.INTERRUPTED : Phase.FINISHED, verdict, result);
            }
        } else if (activeScenario.runnable()) {
            var trial = Playtest.of(activeScenario);
            boolean goalEnded = goalSubmitted && status.lastTaskId() != null
                    && !java.util.Objects.equals(active.initialState.lastTaskId(), status.lastTaskId())
                    && status.activeTaskId() == null;
            boolean combatWindowEnded = trial != null && trial.combat()
                    && status.activeWorldTick() >= observeUntil;
            if ((goalEnded && (trial == null || !trial.combat())) || combatWindowEnded) {
                cancelScenarioMission();
                finish(Phase.FINISHED, Automatic.NOT_APPLICABLE, "OBSERVATION_COMPLETE");
            }
        }
    }

    private void sampleState(StatusSnapshot status) {
        var pathing = BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior();
        var current = pathing.getCurrent();
        IPath path = current == null ? null : current.getPath();
        int index = current == null ? -1 : current.getPosition();
        boolean includeRoute = path != lastPath || ++stateTick % 20 == 0;
        if (includeRoute) {
            var positions = path == null ? List.<baritone.api.utils.BetterBlockPos>of() : path.positions();
            var points = positions.stream().limit(512).map(p -> List.of(p.getX(), p.getY(), p.getZ())).toList();
            Flight.event("BaritonePath", "manualTest", "index", index, "total", positions.size(),
                    "points", new ObservedWorld.Values(points, positions.size() > points.size()));
        } else if (index != lastIndex) {
            Flight.event("BaritonePathStep", "manualTest", "index", index);
        }
        lastPath = path;
        lastIndex = index;
        Flight.event("ManualTestState", "manualTest", "status", status.status(), "guard", status.guardActive(),
                "threat", status.threatPresent(), "hold", status.hold(), "pathing", status.baritone().pathing(),
                "mined", status.minedCount(), "lastConfirmedDelta", status.lastTaskConfirmedDelta());
    }

    private void tickPrepare(StatusSnapshot status) {
        if (status.hold() != ControlManager.HumanHold.NONE || status.owner() == ControlOwner.HUMAN
                || status.manualMovementActive() || status.controlEpoch() != prepareEpoch) {
            stop("HUMAN_INPUT");
            return;
        }
        if (System.nanoTime() >= prepareDeadline) {
            stop("PREPARE_TIMEOUT");
            return;
        }
        if (operation == null) {
            if (!status.inputReady() || status.manualMovementActive() || !navigation.availableForManual(status)) return;
            var integrated = server;
            var scenario = activeScenario;
            operation = worldAction((player, valid) -> ManualTestFixture.prepare(integrated, player, scenario, valid));
            return;
        }
        if (!operation.isDone()) return;
        if (!operation.resultNow()) {
            operation = null;
            finish(Phase.INTERRUPTED, Automatic.INTERRUPTED, "FIXTURE_PREPARE_FAILED");
            return;
        }
        // The server teleport and inventory sync must reach the client before route admission.
        if (engine.pendingSettlement() || !insideStart(activeScenario) || !status.inputReady() || !navigation.availableForManual(status)) return;
        operation = null;
        if (activeScenario.automated()) {
            String response = navigation.offerManual(active.id, activeScenario.route(), status);
            if (!"QUEUED_FOR_NAV_TEST".equals(response)) {
                LOG.warn("Fixture route rejected for {}: {}", active.scenario, response);
                finish(Phase.INTERRUPTED, Automatic.INTERRUPTED, response);
                return;
            }
            routeQueued = true;
        }
        var trial = Playtest.of(activeScenario);
        if (trial != null) {
            if (trial.item != null) {
                String queued = submit.submit(trial.item, trial.count, 16);
                if (!queued.startsWith("goal queued")) {
                    LOG.warn("Fixture goal rejected for {}: {}", active.scenario, queued);
                    finish(Phase.INTERRUPTED, Automatic.INTERRUPTED, "GOAL_REJECTED");
                    return;
                }
                goalSubmitted = true;
            }
            if (trial.combat()) {
                var integrated = server;
                operation = worldAction((player, valid) -> valid.getAsBoolean() && trial.spawn(integrated,player));
                prepareDeadline = System.nanoTime() + PREPARE_TIMEOUT_NS;
            }
        }
        observeUntil = status.activeWorldTick() + 160;
        active.phase = Phase.RUNNING;
        evidence.save(active);
        feedback = ui("message.running", activeScenario.title());
    }

    private boolean insideStart(ManualTestCatalog.Scenario scenario) {
        var route = scenario.route();
        double x = route == null ? 55.5 : route.start().x() + 0.5;
        int y = route == null ? 69 : route.start().y();
        double z = route == null ? 0.5 : route.start().z() + 0.5;
        if (!client.player.onGround()
                || client.player.position().distanceToSqr(new net.minecraft.world.phys.Vec3(x, y, z)) >= 1) return false;
        // Teleport and the block updates arrive independently. Check the client-observed floor
        // before passing a fixture candidate to the normal navigator's safety checks.
        if (route == null) return hasFixtureFloor(new net.minecraft.core.BlockPos(55, 69, 0));
        return route.expectedWaypoints().stream()
                .allMatch(p -> hasFixtureFloor(new net.minecraft.core.BlockPos(p.x(), p.y(), p.z())));
    }

    private boolean hasFixtureFloor(net.minecraft.core.BlockPos feet) {
        var floor = client.level.getBlockState(feet.below());
        return floor.is(net.minecraft.world.level.block.Blocks.STONE)
                || floor.is(net.minecraft.world.level.block.Blocks.SMOOTH_STONE);
    }

    private SettableFuture<Boolean> worldAction(BiPredicate<ServerPlayer, BooleanSupplier> action) {
        var result = SettableFuture.<Boolean>create();
        var integrated = server;
        var identity = fixture;
        var playerId = client.player.getUUID();
        integrated.execute(() -> {
            try {
                ServerPlayer player = ManualTestFixture.authorizedPlayer(integrated, identity, playerId);
                if (result.isCancelled()) return;
                result.set(player != null && action.test(player, () -> !result.isCancelled() && !integrated.isPublished()));
            } catch (RuntimeException failure) {
                LOG.error("Disposable fixture operation failed", failure);
                result.set(false);
            }
        });
        return result;
    }

    void start() {
        sequence = false;
        startSelected();
    }

    private void startSelected() {
        var scenario = selected();
        if (!canStart()) return;
        showReview = false;
        if (active != null || restore != null || engine.pendingSettlement() || !idle(engine.statusSnapshot())) {
            if (active != null) stopActive("SCENARIO_SWITCH");
            queuedScenario = scenario;
            queuedEpoch = engine.statusSnapshot().controlEpoch();
            queuedDeadline = System.nanoTime() + PREPARE_TIMEOUT_NS;
            client.gui.setScreen(null);
            return;
        }
        begin(scenario, engine.statusSnapshot());
    }

    private void begin(ManualTestCatalog.Scenario scenario, StatusSnapshot status) {
        TestObserverCamera.reset();
        openOnEntry = false;
        review = null;
        showReview = false;
        active = new Attempt(scenario, status);
        metrics = new ManualTestMetrics();
        activeScenario = scenario;
        routeQueued = false;
        goalSubmitted = false;
        evidence.begin(active);
        prepareEpoch = status.controlEpoch();
        prepareDeadline = System.nanoTime() + PREPARE_TIMEOUT_NS;
        feedback = ui("message.preparing", scenario.title());
        client.gui.setScreen(null);
    }

    void stop(String reason) {
        sequence = false;
        if (active != null) {
            stopActive(reason);
        } else if (queuedScenario != null || restore != null) {
            queuedScenario = null;
            if (restore != null) endRestore("RESET_ON_NEXT_START");
            feedback = ui("message.wait_cancelled");
        }
    }

    private void stopActive(String reason) {
        if (operation != null) {
            operation.cancel(false);
            operation = null;
        }
        if (routeQueued) navigation.stopManual(active.id, reason);
        else cancelScenarioMission();
        finish(Phase.STOPPED, Automatic.STOPPED, reason);
    }

    private void cancelScenarioMission() {
        if (!goalSubmitted || !allowed()) return;
        var state = engine.statusSnapshot();
        if (state.hold() != ControlManager.HumanHold.NONE || state.manualMovementActive()) return;
        if ((state.owner() == ControlOwner.NONE && state.controlEpoch() == prepareEpoch)
                || (state.owner() == ControlOwner.AGENT && state.controlEpoch() == prepareEpoch + 1)) cancelMission.run();
    }

    private void finish(Phase phase, Automatic result, String reason) {
        TestObserverCamera.reset();
        if (operation != null) operation.cancel(false);
        operation = null;
        Attempt finished = active;
        if (finished == null) return;
        active = null;
        finished.phase = phase;
        if (finished.automatic == Automatic.PENDING || "PLAYER_DIED".equals(reason)) finished.automatic = result;
        finished.reason = reason;
        finished.restored = "PENDING";
        evidence.navigation(finished, navigation.manualNavigationEvidence(finished.id));
        if (metrics != null) {
            lastMetrics = metrics.finish(finished, engine.statusSnapshot(), goalSubmitted);
            evidence.metrics(finished, lastMetrics);
            metrics = null;
        }
        evidence.finish(finished);
        restore = finished;
        if (!reason.equals("SCENARIO_SWITCH") && !reason.equals("LEFT_FIXTURE")) {
            review = finished;
            showReview = phase == Phase.FINISHED || phase == Phase.INTERRUPTED;
            if (phase != Phase.FINISHED || reason.equals("PLAYER_DIED")) sequence = false;
        }
        restoreDeadline = System.nanoTime() + PREPARE_TIMEOUT_NS;
        // A live fixture mob can keep Guard busy forever and thus prevent the normal idle reset.
        // Remove only test stimuli on Stop, without revoking Guard or moving the player.
        var trial = Playtest.of(activeScenario);
        if (trial != null && trial.combat() && inFixture()) {
            worldAction((player, valid) -> {
                if (!valid.getAsBoolean()) return false;
                for (var mob : player.level().getEntities(player, new net.minecraft.world.phys.AABB(47,66,-8,64,77,9),
                        e -> e instanceof net.minecraft.world.entity.monster.Enemy)) mob.discard();
                return true;
            });
        }
        var title = activeScenario.title();
        activeScenario = null;
        routeQueued = false;
        goalSubmitted = false;
        feedback = switch (reason) {
            case "PREPARE_TIMEOUT", "FIXTURE_PREPARE_FAILED", "SPAWN_FAILED" -> ui("message.prepare_failed", title);
            case "GOAL_REJECTED" -> ui("message.goal_rejected", title);
            case "PLAYER_DIED" -> ui("message.death", title);
            default -> reason.startsWith("REJECTED_") ? ui("message.prepare_failed", title)
                    : ui("message.ended", title, phase(finished.phase));
        };
        LOG.info("Manual test ended: {} {} {}", finished.scenario, finished.phase, reason);
    }

    private void tickRestore(StatusSnapshot status) {
        if (System.nanoTime() >= restoreDeadline) {
            LOG.warn("Manual test restore deferred: {} owner={} hold={} epoch={} task={} pathing={} threat={}",
                    restore.scenario, status.owner(), status.hold(), status.controlEpoch(),
                    status.activeTaskId(), status.baritone().pathing(), status.threatPresent());
            endRestore("RESET_ON_NEXT_START");
            feedback = ui("message.restore_deferred");
            return;
        }
        if (operation == null) {
            if (!idle(status)) return;
            restoreEpoch = status.controlEpoch();
            var integrated = server;
            operation = worldAction((player, valid) ->
                    ManualTestFixture.restore(integrated.getLevel(Level.OVERWORLD), valid));
            return;
        }
        if (!idle(status) || status.controlEpoch() != restoreEpoch) {
            operation.cancel(false);
            operation = null;
            return;
        }
        if (!operation.isDone()) return;
        boolean ok = operation.resultNow();
        endRestore(ok ? "RESTORED" : "RESTORE_FAILED");
        if (!ok) feedback = ui("message.restore_failed");
    }

    private void endRestore(String result) {
        if (operation != null) operation.cancel(false);
        restore.restored = result;
        evidence.save(restore);
        restore = null;
        operation = null;
    }

    private boolean idle(StatusSnapshot status) {
        return !status.manualMovementActive() && navigation.availableForManual(status);
    }

    private void tickQueued(StatusSnapshot status) {
        if (status.controlEpoch() != queuedEpoch || status.manualMovementActive()
                || status.hold() != ControlManager.HumanHold.NONE || status.owner() == ControlOwner.HUMAN
                || System.nanoTime() >= queuedDeadline) {
            queuedScenario = null;
            sequence = false;
            feedback = ui("message.switch_cancelled");
            if (review != null) showReview = true;
            else if (client.gui.screen() == null) client.gui.setScreen(new ManualTestScreen(this));
        } else if (restore == null && !engine.pendingSettlement() && idle(status)) {
            var next = queuedScenario;
            queuedScenario = null;
            begin(next, status);
        }
    }

    void controlRevoked(String reason) {
        if (!reason.startsWith("HUMAN_")) return;
        if (queuedScenario != null && active == null) showReview = review != null;
        queuedScenario = null;
        sequence = false;
        if (active != null && active.phase == Phase.PREPARING) finish(Phase.INTERRUPTED, Automatic.INTERRUPTED, reason);
        if (restore != null && operation != null && !operation.isDone()) {
            operation.cancel(false);
            operation = null;
        }
    }

    void disconnect() {
        TestObserverCamera.reset();
        previousNote = null;
        lastMetrics = null;
        if (fixture != null) openOnEntry = false;
        if (previousTutorial != null && client != null) {
            client.options.tutorialStep = previousTutorial;
            previousTutorial = null;
        }
        sequence = false;
        review = null;
        showReview = false;
        NavFlightRecorder.observeBehavior(null);
        if (operation != null) operation.cancel(false);
        operation = null;
        if (active != null) finish(Phase.INTERRUPTED, Automatic.INTERRUPTED, "LEFT_FIXTURE");
        if (restore != null) {
            restore.restored = "RESET_ON_NEXT_START";
            evidence.save(restore);
        }
        restore = null;
        queuedScenario = null;
        if (evidence != null) {
            evidence.disconnect();
            completeExportRequest();
        }
        fixture = null;
        server = null;
        lastPath = null;
        stateTick = 0;
        lastIndex = -1;
    }

    List<ManualTestCatalog.Scenario> scenarios() { return catalog.scenarios(); }

    ManualTestCatalog.Scenario selected() {
        return catalog.scenarios().stream().filter(s -> s.id().equals(evidence.selection())).findFirst()
                .orElse(catalog.scenarios().getFirst());
    }

    boolean canStop() { return active != null || restore != null || queuedScenario != null; }
    ManualTestCatalog.Scenario activeScenario() { return activeScenario; }
    boolean switching() { return queuedScenario != null; }
    boolean restoring() { return restore != null; }

    boolean canStart() {
        if (!allowed() || evidence == null || queuedScenario != null || !selected().runnable()) return false;
        var status = engine.statusSnapshot();
        if (status.hold() != ControlManager.HumanHold.NONE || status.owner() == ControlOwner.HUMAN
                || status.manualMovementActive()) return false;
        if (active != null) return activeScenario != selected();
        return restore != null || idle(status);
    }

    Component feedback() {
        var status = engine.statusSnapshot();
        if (status.hold() != ControlManager.HumanHold.NONE) return ui("message.human_hold");
        if (queuedScenario != null) return ui("message.switching", queuedScenario.title());
        if (restore != null) return ui(idle(status) ? "message.restoring" : "message.restore_wait");
        if (evidence.error() != null) return ui("message.evidence_failed");
        return feedback;
    }

    Component ownerInfo() {
        var status = engine.statusSnapshot();
        return ui("owner_info", ui("owner." + status.owner().name()), ui("hold." + status.hold().name()),
                status.controlEpoch(), ui(status.activeTaskId() == null ? "no" : "yes"),
                ui(status.baritone().pathing() || status.baritone().goalActive() ? "yes" : "no"),
                ui(status.threatPresent() ? "yes" : "no"));
    }

    private static Component phase(Phase phase) { return ui("phase." + phase.name()); }

    void select(ManualTestCatalog.Scenario scenario) {
        evidence.select(scenario.id());
    }

    Attempt selectedAttempt() { return evidence.latest(selected().id()); }
    Attempt latest(ManualTestCatalog.Scenario scenario) { return evidence.latest(scenario.id()); }

    void grade(Manual verdict) {
        Attempt attempt = selectedAttempt();
        if (active != null && attempt != active) return;
        if (attempt == null) {
            if (verdict != Manual.SKIP) return;
            attempt = new Attempt(selected(), engine.statusSnapshot());
            evidence.begin(attempt);
            attempt.phase = Phase.FINISHED;
            attempt.automatic = Automatic.NOT_APPLICABLE;
            attempt.manual = verdict;
            attempt.reason = "SKIPPED_WITHOUT_RUNNING";
            evidence.finish(attempt);
            export();
            return;
        }
        attempt.manual = verdict;
        if (attempt == active && attempt.automatic == Automatic.NOT_APPLICABLE && attempt.phase == Phase.RUNNING) {
            cancelScenarioMission();
            finish(Phase.FINISHED, Automatic.NOT_APPLICABLE, "MANUAL_VERDICT");
        } else evidence.save(attempt);
        export();
    }

    List<ManualTestCatalog.Scenario> runnableScenarios() {
        return scenarios().stream().filter(ManualTestCatalog.Scenario::runnable).toList();
    }

    private void openReview() {
        if (review == null) return;
        showReview = false;
        select(scenarios().stream().filter(s -> s.id().equals(review.scenario)).findFirst().orElseThrow());
        client.gui.setScreen(new ManualTestReview(this));
    }

    void openCatalog() {
        sequence = false;
        review = null;
        showReview = false;
        client.gui.setScreen(new ManualTestScreen(this));
    }

    boolean canRunSequence() { return !canStop() && idle(engine.statusSnapshot()); }

    void runSequence() {
        if (!canRunSequence()) return;
        sequence = true;
        select(runnableScenarios().getFirst());
        startSelected();
    }

    boolean sequencing() { return sequence; }

    int positionInSequence() { return runnableScenarios().indexOf(selected()) + 1; }

    boolean hasNext() {
        int position = positionInSequence();
        return position > 0 && position < runnableScenarios().size();
    }

    void next() {
        if (!hasNext() || !canStart()) return;
        select(runnableScenarios().get(positionInSequence()));
        startSelected();
    }

    void repeat() { startSelected(); }

    void reviewGrade(Manual verdict) {
        grade(verdict);
        if (sequence && hasNext()) next();
    }

    boolean notesEnabled() { return notesEnabled; }
    void toggleNotes() { notesEnabled = !notesEnabled; }

    void previousRemark() {
        var previous = evidence.previousFinished(active != null ? active : selectedAttempt());
        if (previous == null || !notesEnabled) {
            feedback = ui("reports.no_previous");
        } else {
            previousNote = previous;
            feedback = ui("reports.note_target");
            report(client, feedback);
        }
    }

    void openReports() {
        try {
            var folder = evidence.reportFolder();
            Files.createDirectories(folder);
            java.awt.Desktop.getDesktop().open(folder.toFile());
        } catch (IOException | RuntimeException failure) {
            LOG.warn("Cannot open report folder", failure);
            feedback = ui("reports.failed");
        }
    }

    void copyZip() {
        try {
            var file = evidence.latestZip();
            if (file == null) feedback = ui("reports.no_zip");
            else {
                client.keyboardHandler.setClipboard(file.toAbsolutePath().toString());
                feedback = ui("reports.copied");
            }
        } catch (IOException | RuntimeException failure) {
            LOG.warn("Cannot copy report path", failure);
            feedback = ui("reports.failed");
        }
    }

    Component moduleInfo() {
        var modes = ManualTestMetrics.moduleModes();
        return ui("reports.modules", modes.get("M2"), modes.get("M3"));
    }

    Component outcomeInfo() {
        if (lastMetrics == null) return Component.empty();
        return ui("reports.outcome", ui("automatic." + lastMetrics.automaticGoalResult()),
                lastMetrics.sprintTicks(), lastMetrics.jumps().size());
    }

    void export() {
        if (exportRequested) return;
        exportRequested = true;
        if (evidence.hasOpenNotes()) feedback = ui("message.export_wait");
        completeExportRequest();
    }

    private void completeExportRequest() {
        if (!exportRequested || exporting || evidence.hasOpenNotes() || fixture == null
                || (restore != null && allowed())) return;
        exportRequested = false;
        exporting = true;
        var minecraft = client;
        var mod = FabricLoader.getInstance().getModContainer("mcaicore").orElseThrow();
        var build = Map.of("mod", mod.getMetadata().getVersion().getFriendlyString(),
                "minecraft", "26.3", "baritone", "5bb372ef", "fixture", NavTestFixture.FIXTURE_ID,
                "geometrySha256", NavTestFixture.geometrySha256(), "testWorld", fixture.id().toString());
        var zip = evidence.export(catalog, build);
        zip.addListener(() -> {
            exporting = false;
            var path = zip.state() == java.util.concurrent.Future.State.SUCCESS ? zip.resultNow() : null;
            feedback = path != null ? ui("message.export_saved", path.getFileName().toString()) : ui("message.export_failed");
            report(minecraft, path != null ? ui("message.export_path", path.toString()) : feedback);
            completeExportRequest();
        }, minecraft);
    }

    static Component ui(String key, Object... args) {
        return ManualTestLanguage.text(key, args);
    }

    private static void report(Minecraft client, Component message) {
        if (client.player != null) client.player.sendSystemMessage(message);
        else if (client.gui.screen() != null) client.gui.setScreen(new net.minecraft.client.gui.screens.AlertScreen(
                () -> client.gui.setScreen(new TitleScreen()), ui("title"), message));
    }
}
