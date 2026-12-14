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
    private static final Component TITLE = Component.literal("Test Controller");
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
    private Attempt restore;
    private SettableFuture<Boolean> operation;
    private long prepareDeadline;
    private long prepareEpoch;
    private boolean routeQueued, exporting, exportRequested;
    private IPath lastPath;
    private int lastIndex = -1;
    private String feedback = "";
    private long stateTick;
    private boolean notesEnabled = true;

    ManualTestRunner(NavTestHarness navigation) { this.navigation = navigation; }

    void register() {
        var open = KeyMappingHelper.registerKeyMapping(new KeyMapping("Test Controller", InputConstants.Type.KEYBOARD,
                InputConstants.KEY_J, KeyMapping.Category.MISC));
        ClientTickEvents.END_CLIENT_TICK.register(c -> {
            while (open.consumeClick()) {
                if (allowed() && c.gui.screen() == null) open();
            }
        });
        ScreenEvents.AFTER_INIT.register((c, screen, width, height) -> {
            if (!(screen instanceof TitleScreen)) return;
            Screens.getWidgets(screen).add(Button.builder(TITLE, b -> launch(c, screen))
                    .bounds(6, 6, 114, 20).build());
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
            feedback = "Could not load test sources.";
        }
    }

    private void launch(Minecraft client, Screen previous) {
        if (catalog == null) {
            report(client, feedback);
            return;
        }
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
            report(client, "Cannot open the disposable test world. Check the game log.");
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
            if (!NavFlightRecorder.observeBehavior(event -> {
                if (inFixture()) {
                    evidence.capture(event);
                    navigation.observeFact(event);
                }
            })) throw new IOException("Behavioral recorder unavailable");
            giveController();
            feedback = "J or right-click the Test Controller.";
            report(client, feedback);
        } catch (IOException | RuntimeException failure) {
            fixture = null;
            LOG.warn("Manual Test Runner setup failed", failure);
            report(client, "Manual Test Runner unavailable. See the game log.");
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

    private void open() {
        if (allowed() && evidence != null) client.gui.setScreen(new ManualTestScreen(this));
    }

    void giveController() {
        if (!allowed()) return;
        var give = worldAction((player, valid) -> valid.getAsBoolean() && ManualTestFixture.giveController(player));
        give.addListener(() -> {
            if (!give.resultNow()) report(client, "Could not add Test Controller. Check for an empty slot.");
        }, client);
    }

    private boolean allowChat(String message) {
        if (!notesEnabled || !inFixture() || evidence == null) return true;
        Attempt attempt = active == null ? selectedAttempt() : active;
        if (isBaritoneCommand(message)) return true;
        if (attempt == null) {
            report(client, "Start a test to attach a local remark.");
            return false;
        }
        try {
            boolean full = evidence.note(attempt, message, client.level.getGameTime(), engine.statusSnapshot());
            report(client, full ? "Test remark saved locally." : "Test remark saved locally with a limited capture window.");
        } catch (RuntimeException failure) {
            LOG.error("Could not save local test remark", failure);
            report(client, "Could not save the test remark. See the game log.");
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
        evidence.tick();
        completeExportRequest();
        if (active != null || restore != null || status.baritone().pathing() || lastPath != null) sampleState(status);
        if (restore != null) {
            tickRestore(status);
            return;
        }
        if (active == null) return;
        if (active.phase == Phase.PREPARING) {
            tickPrepare(status);
        } else if (operation != null && operation.isDone()) {
            boolean ok = operation.resultNow();
            operation = null;
            if (!ok) stop("SPAWN_FAILED");
        } else if (active.automatic == Automatic.PENDING) {
            String result = navigation.manualOutcome(active.id);
            if (result != null) {
                Automatic verdict = result.startsWith("REACHED:") ? Automatic.PASS :
                        result.startsWith("FAILED:") || result.startsWith("HARNESS_TIMEOUT:") ? Automatic.FAIL :
                                Automatic.INTERRUPTED;
                finish(verdict == Automatic.INTERRUPTED ? Phase.INTERRUPTED : Phase.FINISHED, verdict, result);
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
            var scenario = selected();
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
        if (engine.pendingSettlement() || !insideStart(selected()) || !status.inputReady() || !navigation.availableForManual(status)) return;
        operation = null;
        if (selected().automated()) {
            String response = navigation.offerManual(active.id, selected().route(), status);
            if (!"QUEUED_FOR_NAV_TEST".equals(response)) {
                finish(Phase.INTERRUPTED, Automatic.INTERRUPTED, response);
                return;
            }
            routeQueued = true;
        }
        var trial = Playtest.of(selected());
        if (trial != null) {
            if (trial.item != null) {
                String queued = submit.submit(trial.item, trial.count, 16);
                if (!queued.startsWith("goal queued")) {
                    finish(Phase.INTERRUPTED, Automatic.INTERRUPTED, queued);
                    return;
                }
            }
            if (trial.combat()) {
                var integrated = server;
                operation = worldAction((player, valid) -> valid.getAsBoolean() && trial.spawn(integrated,player));
            }
        }
        active.phase = Phase.RUNNING;
        evidence.save(active);
        feedback = "Running " + active.scenario + ". Chat remarks are local.";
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
        if (!canStart()) {
            feedback = "The fixture or control is busy. F9 releases an active human hold.";
            return;
        }
        var scenario = selected();
        var status = engine.statusSnapshot();
        active = new Attempt(scenario, status);
        routeQueued = false;
        evidence.begin(active);
        prepareEpoch = status.controlEpoch();
        prepareDeadline = System.nanoTime() + PREPARE_TIMEOUT_NS;
        feedback = "Preparing " + scenario.id() + ".";
        client.gui.setScreen(null);
    }

    void stop(String reason) {
        if (active == null) return;
        if (operation != null) {
            operation.cancel(false);
            operation = null;
        }
        if (routeQueued) navigation.stopManual(active.id, reason);
        else if (active.phase == Phase.RUNNING && allowed()) cancelScenarioMission();
        finish(Phase.STOPPED, Automatic.STOPPED, reason);
    }

    private void cancelScenarioMission() {
        cancelMission.run();
        var state = engine.statusSnapshot();
        if (state.owner() == ControlOwner.NONE && state.hold() == ControlManager.HumanHold.NONE
                && (state.baritone().goalActive() || state.baritone().pathing())) {
            BaritoneAPI.getProvider().getPrimaryBaritone().getCommandManager().execute("stop");
        }
    }

    private void finish(Phase phase, Automatic result, String reason) {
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
        evidence.finish(finished);
        restore = finished;
        // A live fixture mob can keep Guard busy forever and thus prevent the normal idle reset.
        // Remove only test stimuli on Stop, without revoking Guard or moving the player.
        if (finished.scenario.startsWith("PLAY/") && Playtest.of(selected()).combat() && inFixture()) {
            worldAction((player, valid) -> {
                if (!valid.getAsBoolean()) return false;
                for (var mob : player.level().getEntities(player, new net.minecraft.world.phys.AABB(47,66,-8,64,77,9),
                        e -> e instanceof net.minecraft.world.entity.monster.Enemy)) mob.discard();
                return true;
            });
        }
        routeQueued = false;
        feedback = finished.scenario + " · " + finished.automatic + " · " + reason;
    }

    private void tickRestore(StatusSnapshot status) {
        if (operation == null) {
            if (status.manualMovementActive() || !navigation.availableForManual(status)) return;
            var integrated = server;
            operation = worldAction((player, valid) -> {
                if (!valid.getAsBoolean()) return false;
                ManualTestFixture.restore(integrated.getLevel(Level.OVERWORLD));
                return true;
            });
            return;
        }
        if (!operation.isDone()) return;
        restore.restored = operation.resultNow() ? "RESTORED" : "RESTORE_FAILED";
        evidence.save(restore);
        restore = null;
        operation = null;
    }

    void controlRevoked(String reason) {
        if (!reason.startsWith("HUMAN_")) return;
        if (active != null && active.phase == Phase.PREPARING) stop(reason);
        if (restore != null && operation != null && !operation.isDone()) {
            operation.cancel(false);
            operation = null;
        }
    }

    void disconnect() {
        NavFlightRecorder.observeBehavior(null);
        if (operation != null) operation.cancel(false);
        operation = null;
        if (active != null) finish(Phase.INTERRUPTED, Automatic.INTERRUPTED, "LEFT_FIXTURE");
        if (restore != null) {
            restore.restored = "RESET_ON_NEXT_START";
            evidence.save(restore);
        }
        restore = null;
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

    boolean isRunning() { return active != null; }
    boolean canStart() {
        return allowed() && evidence != null && active == null && restore == null
                && navigation.availableForManual(engine.statusSnapshot());
    }

    String feedback() {
        if (evidence.error() != null) return evidence.error();
        if (restore != null && operation == null) return "Waiting for idle control to restore the test area.";
        return feedback;
    }

    void select(ManualTestCatalog.Scenario scenario) {
        if (active == null) evidence.select(scenario.id());
    }

    Attempt selectedAttempt() { return evidence.latest(selected().id()); }

    void grade(Manual verdict) {
        Attempt attempt = selectedAttempt();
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

    boolean notesEnabled() { return notesEnabled; }
    void toggleNotes() { notesEnabled = !notesEnabled; }

    void export() {
        if (exportRequested) return;
        exportRequested = true;
        if (evidence.hasOpenNotes()) feedback = "ZIP will be saved after the note windows finish.";
        completeExportRequest();
    }

    private void completeExportRequest() {
        if (!exportRequested || exporting || evidence.hasOpenNotes() || fixture == null) return;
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
            feedback = path != null ? "ZIP saved: " + path.getFileName() : "ZIP export failed.";
            report(minecraft, path != null ? "Test evidence: " + path : feedback);
            completeExportRequest();
        }, minecraft);
    }

    private static void report(Minecraft client, String message) {
        if (client.player != null) client.player.sendSystemMessage(Component.literal(message));
        else if (client.gui.screen() != null) client.gui.setScreen(new net.minecraft.client.gui.screens.AlertScreen(
                () -> client.gui.setScreen(new TitleScreen()), TITLE, Component.literal(message)));
    }
}
