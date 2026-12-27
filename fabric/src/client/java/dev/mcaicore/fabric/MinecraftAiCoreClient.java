package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.event.events.ChatEvent;
import baritone.api.event.listener.AbstractGameEventListener;
import dev.mcaicore.ControlManager;
import dev.mcaicore.C3TaskReceipts;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.Flight;
import dev.mcaicore.SurvivalGuard;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.TaskOutcome;
import dev.mcaicore.InventoryProvenanceGate;
import dev.mcaicore.ProvenanceProofBatch;
import dev.mcaicore.autonomy.ResourceDependencyPlanner;
import dev.mcaicore.autonomy.UniversalGoalMission;
import dev.mcaicore.fabric.server.IntegratedServerProvenance;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.BlockHitResult;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.event.client.player.ClientPlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import dev.mcaicore.GuardPlan;

/**
 * F6: start a bounded C3 mining task.
 * F7: save local home; F8: emergency stop; F9: local emergency reset; F10: local return home.
 * Exercises real tick and sensor plumbing on a throwaway test world.
 *
 * Stage C1: every control transition goes through {@link ControlManager}
 * (HUMAN > GUARD > AGENT > BARITONE). F6 is an explicit agent acquire; F8 is a
 * human stop. Gameplay input or a player-typed Baritone stop command revokes
 * autonomous control. F9 releases the hold and a new request can acquire control.
 */
public final class MinecraftAiCoreClient implements ClientModInitializer {
    private static MinecraftAiCoreClient instance;
    private static java.util.function.BooleanSupplier c4OwnedBreak = () -> false;

    public static boolean retainC4Break() { return c4OwnedBreak.getAsBoolean(); }

    static boolean shouldRetainC4Break(boolean keepingBreak, boolean sameWorldAndPlayer,
                                       boolean windowActive, boolean backgroundAutonomy,
                                       boolean bridgeEstopAvailable, boolean paused,
                                       boolean guiBlocksAutonomy, boolean manualInput,
                                       boolean emergencyKeyDown, boolean missionOwnsTask) {
        return shouldRetainC4Break(keepingBreak, sameWorldAndPlayer, windowActive, true,
                backgroundAutonomy, bridgeEstopAvailable, paused, guiBlocksAutonomy,
                manualInput, emergencyKeyDown, missionOwnsTask);
    }

    static boolean shouldRetainC4Break(boolean keepingBreak, boolean sameWorldAndPlayer,
                                       boolean windowActive, boolean autonomyEnabled,
                                       boolean backgroundAutonomy, boolean bridgeEstopAvailable,
                                       boolean paused, boolean guiBlocksAutonomy,
                                       boolean manualInput, boolean emergencyKeyDown,
                                       boolean missionOwnsTask) {
        boolean executionWindowAllowed = autonomyEnabled && C4InputReadiness.windowAllowsAutonomy(
                windowActive, backgroundAutonomy, bridgeEstopAvailable);
        return keepingBreak && sameWorldAndPlayer && executionWindowAllowed
                && !paused && !guiBlocksAutonomy && !(windowActive && manualInput)
                && !emergencyKeyDown && missionOwnsTask;
    }
    private static final Logger LOG = LoggerFactory.getLogger("MinecraftAICore");
    private ClientLevel lastLevel;
    private final C3PlayerLife playerLife = new C3PlayerLife();
    private LocalPlayer receiptPlayer;
    private IBaritone baritone;
    private BaritonePauseProcess pauseProcess;
    private FabricWorldPort world;
    private FabricBaritonePort navigation;
    private final C3DevCommands commands = new C3DevCommands(this::taskSnapshot, this::playerPosition, LOG);
    private CoreEngine engine;
    private ControlManager control;
    private ControlManager.Authority previousOwner;
    private ControlManager.HumanHold previousHold;
    private SurvivalGuard guard;
    private long stabilizeThrough = -1;
    private String sessionId;
    private boolean joining;
    private volatile boolean disconnecting;
    private volatile baritone.api.cache.ICachedWorld finalWorldCache;
    private boolean worldWasDisconnected;
    private dev.mcaicore.FabricAdapterPolicy.ConnectionCapability capability =
            dev.mcaicore.FabricAdapterPolicy.ConnectionCapability.CLIENT_ONLY;
    private InventoryProvenanceGate attribution;
    private ClientDropObserver observedDrops;
    private KeyMapping startKey, homeKey, emergencyKey, clearEmergencyKey, returnHomeKey, openGuiKey;
    private boolean fallbackF8Down;
    private boolean pendingOpenGui;
    // Keep short presses through admission on the next client tick.
    private boolean stopPress, releasePress, manualPress;
    private final List<PendingPickup> pendingProofs = new ArrayList<>();
    private final List<PendingConsumption> pendingConsumptions = new ArrayList<>();
    private record PendingConsumption(IntegratedServerProvenance.ConsumptionProof proof, long firstSeenTick) { }
    private record PendingPickup(IntegratedServerProvenance.PickupProof proof, long firstSeenTick)
            implements ProvenanceProofBatch.TimedReceipt {
        public String itemId() { return proof.itemId(); }
        public CoreEngine.Token taskToken() { return proof.taskToken(); }
        public int quantity() { return proof.quantity(); }
        public int serverInventoryBefore() { return proof.serverInventoryBefore(); }
        public int serverInventoryAfter() { return proof.serverInventoryAfter(); }
    }
    private long clientTicks;
    private long tickSampleNs, tickGuardNs, tickFoodNs, tickGoalNs, tickScanNs;
    private long guardTicks;
    private long renderTicks;
    private long worldJoinTick = -1;
    private long firstInputTick = -1;
    private long lastKeyEventTick = -1;
    private boolean previousInputReady;
    private Path configDir;
    private BehaviorFlight flight;
    private AiCoreConfig config = AiCoreConfig.defaults();
    private AiCoreConfig.LoadResult configLoadResult;
    private C4InputReadiness lastInputReadiness;
    private AiCoreGuiController guiController;
    private AiCoreHudOverlay hudOverlay;
    private boolean manualMovementWasDown;
    private CoreEngine.Status previousStatus;
    private long previousEpoch = -1;
    private GuardPlan previousPlan;
    private final C4Commands c4Commands = new C4Commands(this::taskSnapshot, LOG,
            message -> sendClientChat(Minecraft.getInstance(), message));
    private final dev.mcaicore.C4SessionCredit c4Credit = new dev.mcaicore.C4SessionCredit();
    private dev.mcaicore.C4OakMission oakMission;
    private WorldKnowledgeStore worldKnowledge;
    private ClientWorldProtection worldProtection;
    private UniversalGoalExecution universalGoalExec;
    private UniversalGoalMission universalGoal;
    private FoodSurvivalExecutor foodSurvivalExec;
    private FoodSurvivalCoordinator foodSurvival;
    private record PendingGoal(String itemId, int count, int radius, String sessionId, long epoch,
                               FabricClientCommandSource source, List<UniversalGoalExecution.BoundOrder> orders) { }
    private List<UniversalGoalExecution.BoundOrder> followingOrders = List.of();
    private PendingGoal pendingGoal;
    private final DevNavHarnessBridge devNavHarness = loadDevNavHarness();

    private static DevNavHarnessBridge loadDevNavHarness() {
        if (!Boolean.getBoolean("mcaicore.navHarness")
                && !Boolean.getBoolean("mcaicore.manualTestRunner")) return null;
        try {
            return (DevNavHarnessBridge) Class.forName("dev.mcaicore.fabric.NavTestHarness")
                    .getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }

    @Override public void onInitializeClient() {
        instance = this;
        configDir = FabricLoader.getInstance().getConfigDir();
        configLoadResult = AiCoreConfig.loadAndRecover(configDir, LOG);
        config = configLoadResult.config();
        flight = NavFlightRecorder.startBehavior(FabricLoader.getInstance().getGameDir(), config,
                devNavHarness != null && devNavHarness.recordsManualTests());
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STOPPING
                .register(client -> NavFlightRecorder.stopAll());
        // Minecraft 26.3 uses SDL3 scancodes. No GLFW or raw keycode polling.
        // Only the physical F8 emergency fallback bypasses normal key mappings
        // so an open inventory/screen cannot prevent a local safety stop.
        startKey = bind("start", InputConstants.KEY_F6);
        homeKey = bind("set_home", InputConstants.KEY_F7);
        emergencyKey = bind("emergency_stop", InputConstants.KEY_F8);
        clearEmergencyKey = bind("clear_emergency", InputConstants.KEY_F9);
        returnHomeKey = bind("return_home", InputConstants.KEY_F10);
        openGuiKey = bind("open_gui", InputConstants.KEY_K);
        guiController = new ClientGuiController();
        hudOverlay = new AiCoreHudOverlay(guiController);
        HudElementRegistry.attachElementAfter(VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath("mcaicore", "status_hud"),
                hudOverlay::extractRenderState);
        commands.setOpenGuiAction(() -> pendingOpenGui = true);
        commands.setHomeHandler(this::handleHomeCommand);
        commands.setAutonomyHandlers(
                this::handleGoalCommand,
                this::handlePlanCommand,
                this::handleProtectCommand,
                this::handleKnowledgeCommand);
        commands.setKitHandler(this::handleKitCommand);
        c4Commands.configureGuiHooks(() -> config.autonomyEnabled(), () -> pendingOpenGui = true);
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            joining = true;
            disconnecting = false;
            commands.reset();
            worldJoinTick = clientTicks;
            firstInputTick = -1;
            lastKeyEventTick = -1;
            previousInputReady = false;
            manualMovementWasDown = false;
            LOG.info("MCAICORE world_join worldJoinTick={} renderTick={} windowActive={}",
                    worldJoinTick, renderTicks, client.isWindowActive());
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            disconnecting = true;
            dev.mcaicore.fabric.server.BreakOrigin.disconnect();
            var cache = finalWorldCache;
            finalWorldCache = null;
            if (cache != null && BaritoneAPI.getSettings().chunkCaching.value) {
                try {
                    cache.save();
                } catch (RuntimeException failure) {
                    LOG.error("Baritone cache save failed during disconnect", failure);
                }
            }
        });
        LevelRenderEvents.END_MAIN.register(context -> renderTicks++);
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            if (control != null && world != null && world.melee != null && client.player != null && client.level != null) {
                control.runLocked(() -> world.melee.onStartClientTick());
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
        commands.register();
        c4Commands.register();
        if (devNavHarness != null) devNavHarness.registerCommands();
        ClientPlayerBlockBreakEvents.AFTER.register((level, player, pos, state) -> {
            if (navigation != null) navigation.afterBlockBreak(level, player, pos, state);
        });
        AttackBlockCallback.EVENT.register((player, level, hand, pos, direction) -> {
            if (level == lastLevel && navigation != null && engine != null && player == Minecraft.getInstance().player) {
                var task = engine.statusSnapshot();
                if (task.activeTaskId() != null && world.isManualInputDown()) {
                    Flight.event("ActionDenied", "AttackBlockCallback", "reason", "HUMAN");
                    // A normal player press already revoked the task in its input handler.
                    // If a held key first becomes visible here, discard this in-flight task attack.
                    logTransition(control.onHumanInput(true, world.isBaritoneDriving()));
                    return InteractionResult.FAIL;
                }
                if (task.targetBlockId() != null && !oakMission.owns(task)
                        && (universalGoal == null || !universalGoal.owns(task))
                        && (foodSurvival == null || !foodSurvival.owns(task))
                        && navigation.blocksAttack(pos, task)) {
                    return InteractionResult.FAIL;
                }
            }
            return InteractionResult.PASS;
        });
        ClientEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (level == lastLevel && observedDrops != null) observedDrops.onEntityLoaded(entity);
            if (level == lastLevel && universalGoalExec != null && entity instanceof net.minecraft.world.entity.item.ItemEntity drop) {
                universalGoalExec.observeGatherDrop(drop);
            }
        });
        ClientEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            if (level == lastLevel && observedDrops != null) observedDrops.onEntityUnloaded(entity);
            if (level == lastLevel && universalGoalExec != null && entity instanceof net.minecraft.world.entity.item.ItemEntity drop) {
                universalGoalExec.observeGatherRemoval(drop);
            }
        });
    }

    public static void observeGoalPickup(net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket packet) {
        var client = Minecraft.getInstance();
        var core = instance;
        if (core == null || !client.isSameThread() || client.player == null || client.level == null
                || client.level != core.lastLevel || packet.getPlayerId() != client.player.getId()
                || core.universalGoalExec == null || !(core.universalGoal.owns(core.engine.statusSnapshot())
                || core.universalGoal.suspended())) return;
        if (client.level.getEntity(packet.getItemId()) instanceof net.minecraft.world.entity.item.ItemEntity drop) {
            core.universalGoalExec.observeGatherPickup(drop, packet.getAmount());
        }
    }

    private static KeyMapping bind(String action, int scancode) {
        return KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.mcaicore." + action, InputConstants.Type.KEYBOARD, scancode,
                KeyMapping.Category.MISC));
    }

    private static boolean consumeAll(KeyMapping mapping) {
        boolean pressed = false;
        while (mapping.consumeClick()) pressed = true;
        return pressed;
    }

    /** Called by vanilla's keyboard and mouse handlers before gameplay consumes the event. */
    public static boolean onLocalInput(long window, InputConstants.Key key, int action) {
        return instance != null && instance.observeLocalInput(window, key, action);
    }

    public static void clearRestoredGuiKeys() {
        if (instance != null && instance.world != null) instance.world.guiPresses.clearRestoredMappings();
    }

    public static boolean keepGuiBindingsSeparate() {
        if (instance == null || instance.world == null || !instance.world.isGuiOpen()) return false;
        var snap = instance.engine.statusSnapshot();
        return instance.oakMission.owns(snap)
                || (instance.universalGoal != null && instance.universalGoal.owns(snap))
                || (instance.foodSurvival != null && instance.foodSurvival.owns(snap))
                || (instance.control.owner() == ControlManager.Authority.GUARD
                && instance.world.isAutonomousScreen());
    }

    private boolean observeLocalInput(long window, InputConstants.Key key, int action) {
        Minecraft client = Minecraft.getInstance();
        if (control == null || joining || disconnecting || client.player == null || client.level != lastLevel
                || (window != 0 && window != client.getWindow().handle())) return false;
        boolean guiOpen = world.isGuiOpen();
        if (guiOpen && action == InputConstants.PRESS && homeKey.matches(key)) {
            LOG.info("MCAICORE local_home_skipped source=F7 reason=SCREEN_OPEN");
            Flight.event("HomeRejected", "F7", "reason", "SCREEN_OPEN");
        }
        if (world.guiPresses.observe(key, action, guiOpen)) return true;
        boolean fallback = key.getType() == InputConstants.Type.KEYBOARD && key.getValue() == InputConstants.KEY_F8;
        if (fallback) fallbackF8Down = action != InputConstants.RELEASE;
        if (flight != null && !guiOpen && world.matchesManualBinding(mapping -> mapping.matches(key))) {
            var opt = client.options;
            String binding = opt.keyAttack.matches(key) ? "ATTACK" : opt.keyUse.matches(key) ? "USE"
                    : opt.keyUp.matches(key) ? "FORWARD" : opt.keyDown.matches(key) ? "BACK"
                    : opt.keyLeft.matches(key) ? "LEFT" : opt.keyRight.matches(key) ? "RIGHT"
                    : opt.keyJump.matches(key) ? "JUMP" : opt.keyShift.matches(key) ? "SNEAK" : "OTHER";
            Flight.event(action == InputConstants.RELEASE ? "InputEnd" :
                    action == InputConstants.PRESS ? "InputBegin" : "InputDelta", "physical", "binding", binding);
        }
        if (action != InputConstants.PRESS) return false;
        boolean gameplay = client.isWindowActive() && !guiOpen;
        if (fallback || (gameplay && emergencyKey.matches(key))) {
            stopPress = true;
            stopFromClient("LOCAL_F8");
            return false;
        }
        boolean guiF9 = client.isWindowActive()
                && (world.isAutonomousScreen() || (client.gui != null && client.gui.overlay() == null
                && client.gui.screen() instanceof AiCoreConfigScreen))
                && key.getType() == InputConstants.Type.KEYBOARD && key.getValue() == InputConstants.KEY_F9;
        if ((gameplay || guiF9) && clearEmergencyKey.matches(key)
                && !fallbackF8Down && !emergencyKey.isDown() && !emergencyHeld(client)) {
            releasePress = true;
        }
        boolean ownsWorkstation = (universalGoalExec != null && universalGoalExec.ownsWorkstationScreen())
                || (foodSurvivalExec != null && foodSurvivalExec.ownsWorkstationScreen());
        if (client.isWindowActive() && ownsWorkstation
                && (key.getType() == InputConstants.Type.MOUSE || key.getValue() == InputConstants.KEY_ESCAPE
                    || client.options.keyInventory.matches(key) || client.options.keyDrop.matches(key)
                    || client.options.keySwapOffhand.matches(key)
                    || java.util.Arrays.stream(client.options.keyHotbarSlots).anyMatch(binding -> binding.matches(key)))) {
            // Transfer the open menu before revoking the agent so vanilla can deliver this input to it.
            if (universalGoalExec != null) universalGoalExec.releaseWorkstationScreenToPlayer();
            if (foodSurvivalExec != null) foodSurvivalExec.releaseWorkstationScreenToPlayer();
            logTransition(control.onHumanInput(true, world.isBaritoneDriving()));
            return false;
        }
        if (gameplay && world.matchesManualBinding(mapping -> mapping.matches(key))) {
            manualPress = true;
            handleHumanMovement();
        }
        return false;
    }

    private boolean emergencyHeld(Minecraft client) {
        return InputConstants.isKeyDown(InputConstants.KEY_F8)
                || (client.isWindowActive() && !world.isGuiOpen() && FabricWorldPort.isPhysicalKeyDown(emergencyKey));
    }

    private void newSession(Minecraft client) {
        if (control != null && !worldWasDisconnected) disconnectTask();
        stopPress = releasePress = manualPress = fallbackF8Down = false;
        IntegratedServerProvenance.resetSession();
        pendingProofs.clear();
        pendingConsumptions.clear();
        lastLevel = client.level;
        playerLife.reset();
        stabilizeThrough = -1;
        receiptPlayer = null;
        worldWasDisconnected = false;
        joining = false;
        sessionId = UUID.randomUUID().toString();
        capability = client.getSingleplayerServer() != null
                ? dev.mcaicore.FabricAdapterPolicy.ConnectionCapability.INTEGRATED_SERVER
                : dev.mcaicore.FabricAdapterPolicy.ConnectionCapability.CLIENT_ONLY;
        if (pauseProcess == null) {
            baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
            pauseProcess = new BaritonePauseProcess(baritone);
            baritone.getPathingControlManager().registerProcess(
                    new WalkStartProcess(() -> navigation != null && navigation.shouldWaitForTurn()));
            // Documented Baritone event-bus API, same thread as the chat input.
            // Registered once; it only reads the message and never cancels it.
            baritone.getGameEventHandler().registerEventListener(new AbstractGameEventListener() {
                @Override public void onSendChatMessage(ChatEvent event) {
                    onPlayerBaritoneChat(event.getMessage());
                }
                @Override public void onPathEvent(baritone.api.event.events.PathEvent event) {
                    FabricBaritonePort nav = navigation;
                    if (nav != null) nav.dispatchPathEvent(event);
                }
            });
        }
        world = new FabricWorldPort(client, baritone, pauseProcess, () -> config);
        navigation = new FabricBaritonePort(client, baritone);
        navigation.applyUserSprintSettings(config.baritoneSprintSettings());
        engine = new CoreEngine(world, navigation, new FabricBlockValidationPort(client),
                CoreEngine.PLANNING_TIMEOUT, taskReceipts(client));
        engine.configureProvenance(dev.mcaicore.FabricAdapterPolicy.canTrustServerProof(capability)
                ? CoreEngine.ProvenanceMode.STRICT_INTEGRATED : CoreEngine.ProvenanceMode.HEURISTIC_MULTIPLAYER);
        engine.configureGoalProofs(IntegratedServerProvenance.goalProofs(() -> client.player.getUUID()));
        control = new ControlManager(engine, world);
        navigation.needsTurn = (path, epoch) -> {
            var lease = control.currentLease();
            if (lease == null || lease.controlEpoch() != epoch || lastInputReadiness == null
                    || !lastInputReadiness.autonomousReady()) return false;
            return control.validate(lease) == ControlManager.Verdict.ACCEPTED && world.needsTurn(path);
        };
        navigation.departureLook = (bearing, epoch) -> {
            var lease = control.currentLease();
            if (lease == null || lease.controlEpoch() != epoch || lastInputReadiness == null
                    || !lastInputReadiness.autonomousReady()) return NativeBaritoneNavigator.Alignment.DENIED;
            var result = control.dispatch(lease, held -> world.alignDeparture(bearing));
            return result.value() != null ? result.value() : NativeBaritoneNavigator.Alignment.DENIED;
        };
        navigation.travelLook = (path, epoch) -> control.runLocked(() -> {
            if (control.owner() == ControlManager.Authority.AGENT && control.controlEpoch() == epoch
                    && lastInputReadiness != null && lastInputReadiness.autonomousReady()) world.facePath(path, navigation.walking(path));
        });
        world.melee = new MeleeExecutor(client, world, control,
                owner -> lastInputReadiness != null && lastInputReadiness.autonomousReady()
                        && (owner == ControlManager.Authority.GUARD
                        || foodSurvival != null && foodSurvival.owns(engine.statusSnapshot())));
        guard = new SurvivalGuard(control, world, world::readSurvival,
                this::currentGuardPolicy);
        var c4Game = new C4FabricExecution(client, baritone, navigation, world, () -> onTaskAccepted(client),
                engine::currentToken, LOG);
        worldKnowledge = new WorldKnowledgeStore(configDir, resolveWorldKey(client), LOG);
        worldProtection = new ClientWorldProtection(client, worldKnowledge);
        world.configureProtection(worldProtection);
        navigation.configureMiningLimits(world::recordedHome,
                pos -> worldProtection.inspectHarvestTarget(pos, config.protectStructures()).protectedCell());
        c4Game.configureProtection(worldProtection, () -> config);
        universalGoalExec = new UniversalGoalExecution(client, baritone, navigation, world, worldProtection,
                worldKnowledge, engine::currentToken, () -> config, LOG);
        world.configureUnfinishedMiningCheck(universalGoalExec::isUnfinishedMiningCell);
        world.configureGuardBlockSpendListener(universalGoalExec::noteGuardBlockSpent);
        universalGoal = new UniversalGoalMission(engine, universalGoalExec, notice -> {
            LOG.warn("MCAICORE goal_notice {}", notice);
            sendClientChat(client, "MCAICORE goal: " + notice);
        });
        foodSurvivalExec = new FoodSurvivalExecutor(client, baritone, navigation, world, worldProtection,
                worldKnowledge, engine::currentToken, () -> config, LOG);
        navigation.onNativePathEvent(event -> {
            if (foodSurvivalExec != null && foodSurvivalExec.isNativeNavActive()) foodSurvivalExec.onPathEvent(event);
        });
        foodSurvival = new FoodSurvivalCoordinator(engine,
                FoodSurvivalCoordinator.fabricPort(client, world, foodSurvivalExec, universalGoalExec::rejoiningStep),
                () -> config,
                () -> !c4Commands.sequenceReserved() && !oakMission.active(),
                () -> onTaskAccepted(client),
                LOG);
        universalGoal.setSurvivalBusySupplier(() -> foodSurvival != null && foodSurvival.isBusy());
        universalGoal.setSurvivalDetailSupplier(() -> foodSurvival != null ? foodSurvival.lastTerminalReason() : null);
        pendingGoal = null;
        world.onNativeNavLifecycle(() -> {
            c4Game.preemptNativeNavigation("GUARD_OR_STOP_PREEMPT");
            universalGoalExec.preemptNativeNavigation("GUARD_OR_STOP_PREEMPT");
            foodSurvivalExec.preemptNativeNavigation("GUARD_OR_STOP_PREEMPT");
            navigation.cancelTaskNavigation();
        }, navigation::releaseGuardSettingsOwnership);
        world.onGuardRouteScope((java.util.function.Predicate<Boolean>) navigation::acquireGuardRouteSettings);
        oakMission = new dev.mcaicore.C4OakMission(engine, c4Game, rejection -> {
            c4Commands.noteStartRejection(rejection);
            LOG.warn("MCAICORE C4 start_admission result=REJECTED clientTick={} {}", clientTicks, rejection);
            sendClientChat(client, "MCAICORE C4 start rejected: " + rejection);
        });
        c4Commands.attach(new dev.mcaicore.C4Sequence(engine, oakMission, c4Credit,
                () -> client.gameMode != null && !c4Game.keepingBreak() && !universalGoalExec.keepingBreak()
                        && !foodSurvivalExec.keepingBreak() && !client.gameMode.isDestroying(),
                dev.mcaicore.C4Sequence.ProofSource.integrated(() -> client.getSingleplayerServer() != null,
                        () -> dev.mcaicore.FabricAdapterPolicy.canTrustServerProof(capability)),
                world::isManualInputDown));
        navigation.onPrototypeCancel(c4Game::stop);
        navigation.onPrototypeCancel(universalGoalExec::pause);
        navigation.onPrototypeCancel(foodSurvivalExec::pause);
        c4OwnedBreak = () -> {
            var snap = engine.statusSnapshot();
            boolean ownedBreak = (c4Game.keepingBreak() && oakMission.owns(snap))
                    || (universalGoalExec.keepingBreak() && universalGoal.owns(snap))
                    || (foodSurvivalExec.keepingBreak() && foodSurvival.owns(snap));
            return shouldRetainC4Break(
                    ownedBreak,
                    client.level == lastLevel && client.player == receiptPlayer,
                    client.isWindowActive(),
                    config.autonomyEnabled(),
                    config.backgroundAutonomy(),
                    c4Commands.isBridgeEmergencyStopAvailable(client.getSingleplayerServer() != null),
                    client.isPaused(),
                    world.isGuiOpen() && !world.isAutonomousScreen(),
                    world.isManualInputDown(),
                    emergencyHeld(client),
                    ownedBreak);
        };
        attribution = new InventoryProvenanceGate(engine, world);
        observedDrops = new ClientDropObserver();
        previousPlan = null;
        previousStatus = null;
        previousEpoch = -1;
        previousOwner = null;
        previousHold = null;
        if (devNavHarness != null) {
            devNavHarness.onNewSession(client, engine, control, c4Game, oakMission, c4Commands, guiController::cancelMission);
            devNavHarness.observeRoutes(navigation, worldKnowledge, world::recordedHome, this::submitGoalDirect);
        }
        if (guiController instanceof ClientGuiController c) c.invalidateSnapshotCache();
    }

    private C3TaskReceipts taskReceipts(Minecraft client) {
        return new C3TaskReceipts() {
            @Override public void withTerminalFence(Runnable terminal) {
                // All frozen Stage B receipt producers use this monitor. No route
                // cancellation or Guard action runs inside this receipt fence.
                synchronized (IntegratedServerProvenance.class) {
                    terminal.run();
                }
            }

            @Override public void drain(CoreEngine.Token token, long tick, boolean leaseValid) {
                try {
                    collectServerProofs();
                    if (leaseValid && canReconcileProofs(client, token)) reconcileServerProofs(true);
                } finally {
                    int outstanding = pending(token);
                    if (outstanding > 0) {
                        engine.noteUnsettledReceipts(token);
                        LOG.info("MCAICORE proof_excluded_at_terminal taskToken={} activeWorldTick={} count={} reason={}",
                                token, tick, outstanding, leaseValid ? "INVENTORY_NOT_VERIFIED" : "LEASE_DEADLINE");
                        discard(token);
                    }
                }
            }

            @Override public void release(CoreEngine.Token token) {
                try {
                    var terminal = engine.statusSnapshot();
                    if (c4Commands.isSequenceTask(terminal.lastTaskId())) {
                        LOG.info("MCAICORE c3_terminal taskAttribution=ATTRIBUTION_UNVERIFIED {}", terminal);
                    } else {
                        LOG.info("MCAICORE c3_terminal {}", terminal);
                    }
                } finally {
                    IntegratedServerProvenance.setActiveTask(null, null);
                    IntegratedServerProvenance.arm(null, null);
                    receiptPlayer = null;
                }
            }

            @Override public int pending(CoreEngine.Token token) {
                return (int) pendingProofs.stream().filter(p -> token.equals(p.taskToken())).count();
            }

            @Override public void discard(CoreEngine.Token token) {
                pendingProofs.removeIf(p -> token.equals(p.taskToken()));
            }

            @Override public void settleDecision(CoreEngine.Token token, long tick, int remaining, String reason) {
                LOG.info("MCAICORE settle_decision reason={} activeWorldTick={} taskToken={} remaining={}",
                        reason, tick, token, remaining);
            }
        };
    }

    private void onTaskAccepted(Minecraft client) {
        receiptPlayer = client.player;
        attribution.onTaskAccepted();
        publishProvenanceToken(client);
    }

    private void onPlayerLifeChanged(Minecraft client, boolean dimensionChanged) {
        c4Commands.invalidate(oakMission, "PLAYER_LIFE_CHANGED");
        if (universalGoal != null) universalGoal.cancel("PLAYER_LIFE_CHANGED");
        if (foodSurvival != null) foodSurvival.cancel("PLAYER_LIFE_CHANGED");
        pendingGoal = null;
        boolean guardOwnedControl = control.owner() == ControlManager.Authority.GUARD;
        boolean revoked = engine.revokeExternalForRespawn();
        if (revoked) {
            var snapshot = engine.statusSnapshot();
            commands.invalidatePending(snapshot.controlEpoch(), "CANCELLED_BY_RESPAWN");
            LOG.info("MCAICORE c3_respawn_revoke {}", snapshot);
        } else if (dimensionChanged) {
            commands.reset();
        }
        world.resetAfterLifeChange(dimensionChanged, guardOwnedControl);
        guard = new SurvivalGuard(control, world, world::readSurvival,
                this::currentGuardPolicy);
        observedDrops = new ClientDropObserver();
        pendingConsumptions.clear();
        IntegratedServerProvenance.resetSession();
        if (dimensionChanged) {
            lastLevel = client.level;
            sessionId = UUID.randomUUID().toString();
            engine.rotateExternalDimension(sessionId);
        }
        c4Commands.observeSequence();
    }

    StatusSnapshot taskSnapshot() {
        return control == null ? null : control.tick(() -> engine.statusSnapshot(
                navigation.status(world.isGuardRouteIssued())));
    }

    private C3Diagnostics.Position playerPosition() {
        var player = Minecraft.getInstance().player;
        return player == null ? null : new C3Diagnostics.Position(player.getX(), player.getY(), player.getZ());
    }

    private void disconnectTask() {
        control.runLocked(() -> {
            if (devNavHarness != null) devNavHarness.onDisconnect();
            c4Commands.invalidate(oakMission, "DISCONNECTED");
            if (universalGoal != null) universalGoal.cancel("DISCONNECTED");
            if (foodSurvival != null) foodSurvival.cancel("DISCONNECTED");
            pendingGoal = null;
            if (worldKnowledge != null) worldKnowledge.flush();
            boolean hasTask = engine.statusSnapshot().activeTaskId() != null;
            engine.observeWorldTick(sessionId, CoreEngine.WorldTick.NOT_IN_WORLD);
            c4Commands.observeSequence();
            if (!hasTask) navigation.cancelBaritoneRoute();
            guard.worldDisconnected();
            world.clearLevelScopedState();
            commands.reset();
        });
        if (guiController instanceof ClientGuiController c) c.invalidateSnapshotCache();
    }

    /** Player-typed Baritone chat command: stop/cancel/forcecancel/pause revoke agent work. */
    private void onPlayerBaritoneChat(String message) {
        ControlManager cm = control;
        if (cm == null || message == null) return;
        String prefix;
        try {
            prefix = BaritoneAPI.getSettings().prefix.value;
        } catch (RuntimeException ex) {
            prefix = "#";
        }
        boolean anySuspended = (universalGoal != null && universalGoal.suspended())
                || (foodSurvival != null && foodSurvival.suspended());
        if (anySuspended && ControlManager.baritoneCancelVerb(message, prefix) != null) {
            logTransition(cm.humanCancel("HUMAN_BARITONE_CANCEL"));
            if (universalGoal != null) universalGoal.cancel("HUMAN_BARITONE_CANCEL");
            if (foodSurvival != null) foodSurvival.cancel("HUMAN_BARITONE_CANCEL");
        } else {
            logTransition(cm.onHumanBaritoneCommand(message, prefix));
        }
    }

    private void handleHumanMovement() {
        if (universalGoal != null && universalGoal.suspended()) {
            universalGoal.cancel("HUMAN_MANUAL_INPUT");
        }
        if (foodSurvival != null && foodSurvival.suspended()) {
            foodSurvival.cancel("HUMAN_MANUAL_INPUT");
        }
        logTransition(control.onHumanInput(true, world.isBaritoneDriving()));
    }

    private void logTransition(ControlManager.Transition t) {
        if (t == null || t.kind() == ControlManager.TransitionKind.NOOP) return;
        switch (t.kind()) {
            case HUMAN_OVERRIDE, HUMAN_CANCEL, HUMAN_STOP, GUARD_REVOKE, GUARD_ACQUIRE -> {
                commands.invalidatePending(t.epochAfter(), t.kind().name());
                c4Commands.invalidate(oakMission, t.kind().name());
                if (universalGoal != null) {
                    if (t.kind() == ControlManager.TransitionKind.GUARD_REVOKE) {
                        var snap = engine.statusSnapshot();
                        universalGoal.suspendForGuard(snap.lastTaskId(), t.reason());
                    } else if (t.kind() != ControlManager.TransitionKind.GUARD_ACQUIRE) {
                        universalGoal.cancel(t.kind().name());
                    }
                }
                if (foodSurvival != null) {
                    if (t.kind() == ControlManager.TransitionKind.GUARD_REVOKE) {
                        var snap = engine.statusSnapshot();
                        foodSurvival.suspendForGuard(snap.lastTaskId(), t.reason());
                    } else if (t.kind() != ControlManager.TransitionKind.GUARD_ACQUIRE) {
                        foodSurvival.cancel(t.kind().name());
                    }
                }
                pendingGoal = null;
                if (devNavHarness != null) devNavHarness.onControlRevoked(t.kind().name());
                c4Commands.observeSequence();
            }
            default -> { }
        }
        LOG.warn("MCAICORE control_transition kind={} from={} to={} controlEpoch={}->{} taskStopped={} reason={}",
                t.kind(), t.from(), t.to(), t.epochBefore(), t.epochAfter(), t.taskStopped(), t.reason());
    }

    private void stopFromClient(String reason) {
        control.runLocked(() -> {
            if (universalGoal != null && universalGoal.suspended()) universalGoal.cancel(reason);
            if (foodSurvival != null && foodSurvival.suspended()) foodSurvival.cancel(reason);
            var transition = control.humanStop(reason);
            // An independent Baritone route may have started after the latch.
            if (transition.kind() == ControlManager.TransitionKind.NOOP && world.isBaritoneDriving()) {
                world.stopAllMovement();
            }
            logTransition(transition);
        });
    }

    private void onTick(Minecraft client) {
        clientTicks++;
        if (disconnecting || client.player == null || client.level == null) {
            if (!disconnecting && lastLevel != null && !joining) {
                control.runLocked(c4Commands::suspendSequence);
                return;
            }
            if (guard != null && !worldWasDisconnected) {
                disconnectTask();
                if (flight != null) flight.disconnect();
            }
            IntegratedServerProvenance.clearPendingProofsOnDisconnect();
            capability = dev.mcaicore.FabricAdapterPolicy.ConnectionCapability.CLIENT_ONLY;
            pendingProofs.clear();
            pendingConsumptions.clear();
            worldWasDisconnected = true;
            lastLevel = null;
            observedDrops = null;
            return;
        }
        if (guard == null || joining || worldWasDisconnected) {
            newSession(client);
        }
        // Resolve the world provider on the client thread. Disconnect may run on Netty.
        if (client.getSingleplayerServer() != null && (finalWorldCache == null || client.level != lastLevel)) {
            var data = baritone.getWorldProvider().getCurrentWorld();
            finalWorldCache = data == null ? null : data.getCachedWorld();
        }
        // Stage C1: the whole connected tick is atomic with respect to the
        // ControlManager monitor, so no command can interleave with a human or
        // Guard transition, and CoreEngine is only mutated under that monitor.
        long started = flight == null ? 0 : System.nanoTime();
        tickSampleNs = tickGuardNs = tickFoodNs = tickGoalNs = tickScanNs = 0L;
        LocalReachabilityFilter.budget.reset();
        control.runLocked(() -> connectedTick(client));
        if (flight != null) {
            long elapsed = System.nanoTime() - started;
            tickScanNs = universalGoalExec == null ? 0L : universalGoalExec.drainLastScanNs();
            var state = universalGoal == null ? null : universalGoal.state();
            Flight.event("ExecutionTiming", "client", "connectedNs", elapsed,
                    "sampleNs", tickSampleNs, "guardNs", tickGuardNs,
                    "foodNs", tickFoodNs, "goalNs", tickGoalNs, "scanNs", tickScanNs,
                    "reachNs", LocalReachabilityFilter.budget.nanos,
                    "reachCalls", LocalReachabilityFilter.budget.calls,
                    "reachExhausted", LocalReachabilityFilter.budget.exhausted,
                    "phase", state == null ? null : state.phase().name(),
                    "step", state == null ? null : state.currentStepSummary(),
                    "index", state == null ? -1 : state.stepIndex());
            flight.timing(client.getFps());
        }
    }

    public static void observeCorrection(net.minecraft.world.phys.Vec3 from) {
        var c = instance;
        var client = Minecraft.getInstance();
        if (c == null || from == null || client.player == null || !client.isSameThread()) return;
        double distance = from.distanceTo(client.player.position());
        Flight.event("Correction", "position", "distance", distance);
        if (distance <= 16 || c.control == null || c.joining || c.disconnecting || client.level != c.lastLevel) return;
        c.control.runLocked(() -> {
            boolean cancelled = c.cancelActiveMissionLocked("SERVER_TELEPORT");
            c.world.onSpatialDiscontinuity(c.control.owner() == ControlManager.Authority.GUARD);
            c.stabilizeThrough = c.clientTicks + 2;
            Flight.event("SpatialReset", "server", "distance", distance, "cancelled", cancelled);
            LOG.info("MCAICORE spatial_reset reason=SERVER_TELEPORT distance={} cancelled={}", distance, cancelled);
        });
    }

    private SurvivalGuard.Policy currentGuardPolicy() {
        var p = config.survivalPolicy(foodSurvival != null && foodSurvival.canAcquireFood(clientTicks));
        if (clientTicks > stabilizeThrough) return p;
        // Menu, hunger and held item updates can follow the teleport. Keep urgent hazards live.
        return new SurvivalGuard.Policy(p.enabled(), false, p.autoEatFoodThreshold(), p.lowHealthRetreatThreshold(),
                p.lowAirThreshold(), false, p.hostileThreatRetreat(), true);
    }

    private String handleHomeCommand(String action) {
        if (world == null || control == null || joining || disconnecting) return "ERROR:WORLD_UNAVAILABLE";
        String[] result = new String[1];
        control.runLocked(() -> {
            if ("set".equals(action)) {
                result[0] = saveLocalHome("COMMAND");
            } else {
                var home = world.recordedHome();
                result[0] = home == null ? "HOME unset" : "HOME " + home.toShortString()
                        + " radius=" + ExecutionBounds.RADIUS + " verified=" + world.hasVerifiedHome();
            }
        });
        return result[0];
    }

    private String saveLocalHome(String source) {
        String[] rejection = {"UNSAFE_HOME"};
        if (control.hold() == ControlManager.HumanHold.EMERGENCY_STOP || stopPress
                || emergencyHeld(Minecraft.getInstance())) rejection[0] = "EMERGENCY_STOP";
        else if (world.setHomeFromLocalUser(reason -> rejection[0] = reason)) {
            var pos = world.recordedHome();
            LOG.info("MCAICORE local_home_recorded source={} pos={}", source, pos);
            Flight.event("HomeRecorded", source, "pos", pos);
            return "HOME set " + pos.toShortString();
        }
        LOG.warn("MCAICORE local_home_rejected source={} reason={}", source, rejection[0]);
        Flight.event("HomeRejected", source, "reason", rejection[0]);
        return "ERROR:HOME " + rejection[0];
    }

    public static boolean guardOwnsFoodUse() {
        var c = instance;
        return c != null && c.control != null && c.control.owner() == ControlManager.Authority.GUARD
                && c.world != null && c.world.ownsFoodInput() && !c.world.isManualInputDown();
    }

    private void connectedTick(Minecraft client) {
        // InputConstants reads physical SDL keys. The fallback intentionally
        // preserves F8 even when a screen consumes regular KeyMapping clicks.
        boolean stopPressed = consumeAll(emergencyKey) || stopPress || emergencyHeld(client);
        // A key repeat from an F9 press suppressed by F8 or a bridge stop cannot clear the hold.
        consumeAll(clearEmergencyKey);
        boolean clearPressed = releasePress;
        boolean gameplay = !world.isGuiOpen();
        boolean homeClick = consumeAll(homeKey);
        boolean setHomePressed = homeClick && gameplay && client.isWindowActive();
        boolean returnPressed = consumeAll(returnHomeKey) && gameplay;
        boolean startPressed = consumeAll(startKey) && gameplay;
        boolean openGuiPressed = (consumeAll(openGuiKey) && gameplay) || pendingOpenGui;
        pendingOpenGui = false;
        boolean manualMovementDown = manualPress || world.isManualInputDown();
        stopPress = releasePress = manualPress = false;
        fallbackF8Down = InputConstants.isKeyDown(InputConstants.KEY_F8);
        boolean keyObserved = stopPressed || clearPressed || setHomePressed || returnPressed || startPressed
                || (manualMovementDown && !manualMovementWasDown);
        manualMovementWasDown = manualMovementDown;
        boolean bridgeEstopAvailable = c4Commands.isBridgeEmergencyStopAvailable(client.getSingleplayerServer() != null);
        var input = C4InputReadiness.sample(clientTicks, client.isWindowActive(),
                config.autonomyEnabled(), config.backgroundAutonomy(), bridgeEstopAvailable,
                () -> client.gui != null, () -> client.gui.screen() != null,
                () -> client.gui.overlay() != null,
                () -> world.isAutonomousScreen()
                        || (universalGoalExec != null && universalGoalExec.ownsWorkstationScreen())
                        || (foodSurvivalExec != null && foodSurvivalExec.ownsWorkstationScreen()));
        lastInputReadiness = input;
        boolean inputReady = input.autonomousReady();
        boolean paused = client.isPaused();
        boolean alive = client.player.isAlive() && !client.player.isDeadOrDying();
        boolean dimensionChanged = client.level != lastLevel;
        boolean lifeChanged = playerLife.observe(client.player, alive) || dimensionChanged;
        commands.observePause(engine.statusSnapshot(), paused, clientTicks);
        engine.observeWorldTick(sessionId, new CoreEngine.WorldTick(true, paused, inputReady,
                alive && client.gameMode != null, true, baritone != null,
                false, manualMovementDown, navigation.status(world.isGuardRouteIssued())));
        if (lifeChanged) onPlayerLifeChanged(client, dimensionChanged);
        boolean firstInputObserved = keyObserved && firstInputTick < 0;
        if (firstInputObserved) firstInputTick = clientTicks;
        if (keyObserved) lastKeyEventTick = clientTicks;
        // Human priority: F8 STOP > BRIDGE_ESTOP > F9 release > physical takeover > other keys.
        // All of them are evaluated BEFORE the Guard/engine tick of this frame.
        boolean bridgeStopApplied = c4Commands.applyEmergencyStops(
                control, oakMission, world::isBaritoneDriving, world::stopAllMovement, this::logTransition);
        if (homeClick && (!setHomePressed || stopPressed || bridgeStopApplied || clearPressed
                || control.hold() == ControlManager.HumanHold.EMERGENCY_STOP)) {
            LOG.info("MCAICORE local_home_skipped source=F7 reason={}", !setHomePressed ? "SCREEN_OR_FOCUS" : "CONTROL_PRIORITY");
        }
        if (stopPressed) stopFromClient("LOCAL_F8");
        else if (C4Commands.shouldReleaseLocalF9(stopPressed, bridgeStopApplied, clearPressed)) logTransition(control.humanRelease("LOCAL_F9"));
        else if (!bridgeStopApplied) {
            if (manualMovementDown && (control.owner() == ControlManager.Authority.AGENT
                    || (universalGoal != null && universalGoal.suspended())
                    || (foodSurvival != null && foodSurvival.suspended()))) {
                handleHumanMovement();
            }
            if (control.hold() != ControlManager.HumanHold.EMERGENCY_STOP) {
                if (setHomePressed) sendClientChat(client, "MCAICORE " + saveLocalHome("F7"));
                if (returnPressed) {
                    if ((universalGoal != null && universalGoal.active())
                            || (foodSurvival != null && foodSurvival.active())) {
                        cancelActiveMissionLocked("LOCAL_RETURN_HOME");
                    }
                    world.requestLocalReturnHome();
                }
            }
        }
        if (flight != null) {
            long t0 = System.nanoTime();
            flight.sample(client, clientTicks, dimensionChanged, lifeChanged, alive,
                    engine.statusSnapshot(), manualMovementDown, inputReady);
            tickSampleNs = System.nanoTime() - t0;
        }
        long guardStart = flight == null ? 0L : System.nanoTime();
        world.onConnectedTick();
        SurvivalGuard.TickResult guardResult;
        try {
            if (alive && !lifeChanged) {
                guardTicks++;
                world.melee.observe();
                guardResult = guard.tick(engine::tick, manualMovementDown);
            } else {
                guardResult = new SurvivalGuard.TickResult(GuardPlan.SAFE, false, null);
            }
        } catch (RuntimeException ex) {
            stopFromClient("SENSOR_CONTAINMENT");
            LOG.error("MCAICORE sensor_containment_emergency transition=fault->emergency latch={} trace={}",
                    guard.isSeekAirLatchActive(), world.recentTrace(8), ex);
            return;
        }
        if (flight != null) tickGuardNs = System.nanoTime() - guardStart;
        logTransition(guardResult.transition());
        GuardPlan plan = guardResult.plan();
        engine.refreshWorldReading(new CoreEngine.WorldTick(true, paused, inputReady,
                alive && client.gameMode != null, client.level != null, baritone != null,
                guardResult.threatPresent(), manualMovementDown, navigation.status(world.isGuardRouteIssued())));
        try {
            c4Commands.observeSequence();
        } catch (RuntimeException ex) {
            stopFromClient("C4_READINESS_CONTAINMENT");
            LOG.error("MCAICORE C4 readiness check failed", ex);
            return;
        }
        if (startPressed) {
            if (!config.autonomyEnabled()) {
                commands.suppressedHotkey(engine.statusSnapshot(), "AUTONOMY_DISABLED");
                sendClientChat(client, "MCAICORE autonomy is disabled in AI Core settings.");
            } else if (!stopPressed && !bridgeStopApplied && !clearPressed) {
                commands.hotkey(engine, () -> onTaskAccepted(client));
            } else {
                commands.suppressedHotkey(engine.statusSnapshot(),
                        stopPressed ? "LOCAL_F8_PRIORITY"
                                : bridgeStopApplied ? "BRIDGE_ESTOP_PRIORITY" : "LOCAL_F9_PRIORITY");
            }
        }
        if (openGuiPressed && !stopPressed && !bridgeStopApplied
                && client.gui != null && !(client.gui.screen() instanceof AiCoreGuiScreen)) {
            client.gui.setScreen(new AiCoreGuiScreen(guiController, openGuiKey));
        }
        commands.tick(engine, () -> onTaskAccepted(client));
        updateProvenance(client);
        tickExternalTask();
        var c4Snapshot = engine.statusSnapshot();
        if (oakMission.owns(c4Snapshot) && !c4Snapshot.paused()
                && (!inputReady || c4Snapshot.threatPresent() || c4Snapshot.manualMovementActive())) {
            LOG.info("MCAICORE C4 control_unavailable input=[{}] threat={} manual={}",
                    input.evidence(), c4Snapshot.threatPresent(), c4Snapshot.manualMovementActive());
        }
        try {
            c4Commands.tick(oakMission, c4Snapshot, client.getSingleplayerServer() != null, input);
            if (foodSurvival != null && clientTicks > stabilizeThrough) {
                long tFood = flight == null ? 0L : System.nanoTime();
                foodSurvival.tick(clientTicks, universalGoal, stopPressed, bridgeStopApplied, clearPressed);
                if (flight != null) tickFoodNs = System.nanoTime() - tFood;
            }
            long tGoal = flight == null ? 0L : System.nanoTime();
            tickUniversalGoal(client, stopPressed, bridgeStopApplied, clearPressed);
            if (flight != null) tickGoalNs = System.nanoTime() - tGoal;
            if (devNavHarness != null) {
                devNavHarness.onTick(engine.statusSnapshot().activeWorldTick(), engine.statusSnapshot(),
                        client.getSingleplayerServer() != null, paused);
            }
        } catch (RuntimeException ex) {
            stopFromClient("C4_ACTUATOR_CONTAINMENT");
            LOG.error("MCAICORE C4 actuator failed", ex);
        }
        publishProvenanceToken(client);
        commands.observeStopPositions(engine.statusSnapshot(), manualMovementDown);
        var controlSnapshot = control.snapshot();
        if (controlSnapshot.owner() != previousOwner || controlSnapshot.hold() != previousHold) {
            LOG.info("MCAICORE control owner={} hold={} controlEpoch={} status={} guardMode={}",
                    controlSnapshot.owner(), controlSnapshot.hold(), controlSnapshot.controlEpoch(),
                    controlSnapshot.status(), controlSnapshot.guardMode());
            previousOwner = controlSnapshot.owner();
            previousHold = controlSnapshot.hold();
        }
        var report = engine.report();
        boolean planChanged = plan != previousPlan && !plan.equals(previousPlan);
        boolean statusOrEpochChanged = report.status() != previousStatus || report.controlEpoch() != previousEpoch;
        if (planChanged || statusOrEpochChanged
                || (engine.guardMode() != CoreEngine.GuardMode.NONE && (clientTicks % 20 == 0))) {
            String diag = world.recordDiagnosticSnapshot(report.controlEpoch(), plan);
            if (planChanged || statusOrEpochChanged) {
                LOG.info("MCAICORE guard_diag from={} to={} reason={} latch={} attempts={} {}",
                        previousPlan == null ? "NONE" : previousPlan.action(),
                        plan.action(), plan.reason(), guard.isSeekAirLatchActive(), world.seekAirAttempts(), diag);
            }
        }
        if (planChanged || statusOrEpochChanged || firstInputObserved || inputReady != previousInputReady
                || (guardResult.threatPresent() && clientTicks % 20 == 0)) {
            long inputLatencyTicks = firstInputTick < 0 || worldJoinTick < 0 ? -1 : firstInputTick - worldJoinTick;
            boolean baritoneActive = world.isBaritoneDriving();
            boolean agentTaskActive = controlSnapshot.agentLease() != null;
            boolean humanOverrideAvailable = input.humanInputReady() && control.isHumanOverrideAvailable(baritoneActive);
            LOG.info("MCAICORE control_diag owner={} status={} guardMode={} guardReason={} guardTick={} controlEpoch={} "
                            + "threatPresent={} humanInputActive={} inputReady={} inputLatencyTicks={} humanOverrideAvailable={} "
                            + "baritoneActive={} agentTaskActive={} worldJoinTick={} firstInputTick={} "
                            + "lastKeyEventTick={} clientTick={} renderTick={} "
                            + "baritone.goalActive={} baritone.pathing={} baritone.issued={}",
                    controlSnapshot.owner(), controlSnapshot.status(), controlSnapshot.guardMode(),
                    plan.reason(), guardTicks, report.controlEpoch(), guardResult.threatPresent(), manualMovementDown,
                    inputReady, inputLatencyTicks, humanOverrideAvailable,
                    baritoneActive, agentTaskActive, worldJoinTick, firstInputTick,
                    lastKeyEventTick, clientTicks, renderTicks, baritone.getCustomGoalProcess().isActive(),
                    baritone.getPathingBehavior().isPathing(), world.isGuardRouteIssued());
        }
        if (inputReady != previousInputReady) LOG.info("MCAICORE readiness_change {}", input.evidence());
        previousInputReady = inputReady;
        if (planChanged) {
            LOG.info("MCAICORE guard_mode={} action={} reason={}",
                    controlSnapshot.guardMode(), plan.action(), plan.reason());
            previousPlan = plan;
        }
        if (statusOrEpochChanged) {
            LOG.info("MCAICORE status={} elapsedTicks={} mined={} controlEpoch={} reason={}",
                    report.status(), engine.elapsedTicks(), report.confirmedTargetCount(),
                    report.controlEpoch(), engine.blockReason());
            if (engine.status() == CoreEngine.Status.EMERGENCY_STOPPED) {
                LOG.warn("MCAICORE emergency_stopped expected_event=true controlEpoch={} reason={}",
                        report.controlEpoch(), engine.blockReason());
            }
            previousStatus = report.status();
            previousEpoch = report.controlEpoch();
        }
    }

    private void tickExternalTask() {
        var task = engine.statusSnapshot();
        if (task.activeTaskId() == null || task.paused() || oakMission.owns(task)
                || (universalGoal != null && universalGoal.owns(task))
                || (foodSurvival != null && foodSurvival.owns(task))
                || (devNavHarness != null && devNavHarness.isActive())) return;
        String item = engine.report().targetItem();
        boolean pendingReceipt = pendingProofs.stream().anyMatch(proof -> item.equals(proof.itemId()));
        var sample = navigation.sample(task, item, world.inventoryCount(item), pendingReceipt);
        engine.tickExternalTask(sample.progress(), sample.drops());
        if (sample.failure() != null) {
            engine.finishExternalTask(task.activeTaskId(), task.controlEpoch(),
                    sample.failure().outcome(), sample.failure().reason());
        }
        var after = engine.statusSnapshot();
        if (after.controlEpoch() != task.controlEpoch()) {
            if (after.lastTaskOutcome() == TaskOutcome.TASK_LEASE_EXPIRED
                    || after.lastTaskOutcome() == TaskOutcome.CANCELLED_BY_HUMAN) {
                commands.invalidatePending(after.controlEpoch(), after.lastTaskOutcome().name());
            }
        }
    }

    private void publishProvenanceToken(Minecraft client) {
        var task = engine.statusSnapshot();
        CoreEngine.Token liveToken = dev.mcaicore.FabricAdapterPolicy.canTrustServerProof(capability)
                && client.getSingleplayerServer() != null && task.targetBlockId() != null
                ? engine.currentToken() : null;
        // Already spawned drops keep their task binding through the vanilla
        // pickup delay even after Baritone's MineProcess becomes inactive.
        // Guard, timeout and local F8 yield no liveToken: receipts fail closed.
        IntegratedServerProvenance.setActiveTask(liveToken,
                liveToken == null ? null : client.player.getUUID());
        if (liveToken != null && ((oakMission.owns(task) && oakMission.mining())
                || (universalGoal != null && universalGoal.owns(task)
                        && universalGoalExec != null && universalGoalExec.keepingBreak())
                || (foodSurvival != null && foodSurvival.owns(task)
                        && foodSurvivalExec != null && foodSurvivalExec.keepingBreak())
                || baritone.getMineProcess().isActive()
                || engine.report().status() == CoreEngine.Status.FINALIZING_DROPS)) {
            IntegratedServerProvenance.arm(liveToken, client.player.getUUID());
        } else {
            IntegratedServerProvenance.arm(null,null);
        }
    }

    private void updateProvenance(Minecraft client) {
        publishProvenanceToken(client);
        if (dev.mcaicore.FabricAdapterPolicy.canTrustServerProof(capability)
                && client.getSingleplayerServer() != null) {
            collectServerProofs();
            if (canReconcileProofs(client, engine.currentToken())) reconcileServerProofs(false);
            processServerConsumptions(client);
        }

        // Reconcile ONLY while RUNNING. During GUARD_HANDOFF and offline,
        // no pickups can be trusted/credited; the first subsequent reconcile
        // quarantines unknown deltas rather than treating them as mining.
        // Without a provenance event source all deltas remain untrusted.
        if (engine.status() == CoreEngine.Status.RUNNING) {
            Set<String> pendingItems = new HashSet<>();
            for (PendingPickup p : pendingProofs) pendingItems.add(p.proof().itemId());
            for (PendingConsumption c : pendingConsumptions) pendingItems.add(c.proof().itemId());
            // Inventory can arrive before the receipt is visible in the queue.
            // Retain this item's baseline for the live C3 task; the frozen
            // gate still requires a matching server receipt and exact delta.
            if (engine.statusSnapshot().targetBlockId() != null) {
                pendingItems.add(engine.report().targetItem());
            }
            if (universalGoal != null && universalGoal.owns(engine.statusSnapshot()))
                universalGoalExec.reconcileContainerChanges(attribution, pendingItems);
            int changes = attribution.reconcileUnattributedChanges(pendingItems);
            if (changes > 0) LOG.warn("MCAICORE inventory_anomaly changed_item_types={} trusted_mining=0", changes);
        }
    }


    private boolean canReconcileProofs(Minecraft client, CoreEngine.Token token) {
        return client.level == lastLevel && client.player != null && client.player == receiptPlayer
                && engine.acceptsExternalPickup(token);
    }

    private void collectServerProofs() {
        var token = engine.currentToken();
        IntegratedServerProvenance.PickupProof proof;
        while ((proof = IntegratedServerProvenance.poll()) != null) {
            if (token != null && token.equals(proof.taskToken()) && receiptPlayer != null
                    && receiptPlayer.getUUID().equals(proof.playerId())) {
                pendingProofs.add(new PendingPickup(proof, clientTicks));
            } else {
                LOG.info("MCAICORE proof_rejected reason=token_or_player_mismatch entity={}", proof.entityId());
            }
        }
    }

    private void reconcileServerProofs(boolean terminal) {
        // Discard expired/foreign-epoch receipts across the ENTIRE queue,
        // including tails behind an item whose inventory sync is still late.
        while (!pendingProofs.isEmpty()) {
            List<Integer> expired = ProvenanceProofBatch.expiredIndices(
                    pendingProofs, clientTicks, 40, engine.currentToken());
            for (int i = expired.size()-1; i >= 0; i--) {
                PendingPickup old = pendingProofs.remove((int) expired.get(i));
                LOG.warn("MCAICORE proof_quarantined reason=expired_or_guard entity={}",
                        old.proof().entityId());
                if (terminal) logExcludedProof(old.taskToken(), 1, "EXPIRED_OR_GUARD");
            }
            // Malformed receipts cannot be a head-of-line blocker either.
            for (int i = pendingProofs.size()-1; i >= 0; i--) {
                var queuedProof = pendingProofs.get(i).proof();
                if (queuedProof.itemId() == null || queuedProof.itemId().isBlank()
                        || queuedProof.quantity() <= 0 || queuedProof.serverInventoryBefore() < 0
                        || queuedProof.serverInventoryAfter() < queuedProof.serverInventoryBefore()
                        || (long) queuedProof.serverInventoryAfter() - queuedProof.serverInventoryBefore()
                                != queuedProof.quantity()) {
                    pendingProofs.remove(i);
                    LOG.warn("MCAICORE proof_quarantined reason=malformed_receipt entity={}",
                            queuedProof.entityId());
                    if (terminal) logExcludedProof(queuedProof.taskToken(), 1, "MALFORMED_RECEIPT");
                }
            }
            if (pendingProofs.isEmpty()) break;
            Map<String, Integer> observed = new HashMap<>();
            for (PendingPickup receipt : pendingProofs)
                observed.computeIfAbsent(receipt.itemId(), world::inventoryCount);
            // Select a ready item-head, not simply pendingProofs[0]. An unready
            // diamond does not block a ready stone in the same server tick.
            var next = ProvenanceProofBatch.nextReady(pendingProofs, observed);
            if (next.isEmpty()) break; // all item heads still await their sync
            var ready = next.get();
            var batch = ready.selection();
            var pickupToken = pendingProofs.get(batch.indices().getFirst()).proof().taskToken();
            var proofs = batch.indices().stream().map(index -> pendingProofs.get(index).proof()).toList();
            var entityIds = proofs.stream().map(IntegratedServerProvenance.PickupProof::entityId).toList();
            for (int i = batch.indices().size()-1; i >= 0; i--)
                pendingProofs.remove((int) batch.indices().get(i));
            if (ready.matches()) {
                var result = attribution.onVerifiedMiningPickup(
                        ready.itemId(), batch.before(), batch.quantity());
                if (flight != null) {
                    long proofRef = 0;
                    for (var proof : proofs) {
                        proofRef = Flight.event("ProofObserved", "integrated", "drop", proof.entityId(),
                                "count", proof.quantity(), "before", proof.serverInventoryBefore(),
                                "after", proof.serverInventoryAfter(), "previous", proofRef);
                    }
                    long receipt = Flight.linked("Receipt", "integrated", proofRef, "token", pickupToken, "attribution",
                            result == InventoryProvenanceGate.Attribution.CREDITED ? "CONFIRMED" : "INDETERMINATE",
                            "executor", result, "item", ready.itemId(), "count", batch.quantity(),
                            "before", batch.before(), "links", proofs.size());
                    Flight.linked("Reconciled", "inventory", receipt, "matches", true,
                            "observed", observed.get(ready.itemId()));
                }
                LOG.info("MCAICORE integrated_pickup entityIds={} taskId={} controlEpoch={} itemId={} count={} confirmedTargetCount={} attribution={}",
                        entityIds, pickupToken.taskId(), pickupToken.controlEpoch(), ready.itemId(),
                        batch.quantity(), engine.report().confirmedTargetCount(), result.name());
                if (result == InventoryProvenanceGate.Attribution.CREDITED) {
                    c4Credit.record(sessionId, result, proofs.stream().map(proof -> new dev.mcaicore.C4SessionCredit.Receipt(
                            proof.entityId(), proof.itemId(), proof.serverInventoryBefore(), proof.serverInventoryAfter()))
                            .toList(), batch.quantity());
                }
                if (terminal && result != InventoryProvenanceGate.Attribution.CREDITED) {
                    logExcludedProof(pickupToken, batch.indices().size(), result.name());
                }
            } else {
                Flight.event("Reconciled", "inventory", "matches", false, "attribution", "INDETERMINATE");
                attribution.onNonMiningChange(ready.itemId());
                LOG.warn("MCAICORE proof_quarantined reason=client_inventory_disagrees item={}",
                        ready.itemId());
                if (terminal) {
                    logExcludedProof(pickupToken, batch.indices().size(), "INVENTORY_DISAGREES");
                }
            }
            // At least one receipt was consumed. Repeat until no item can
            // progress, while preserving original per-item chain order.
        }

    }

    private void logExcludedProof(CoreEngine.Token token, int count, String reason) {
        LOG.info("MCAICORE proof_excluded_at_terminal taskToken={} activeWorldTick={} count={} reason={}",
                token, engine.statusSnapshot().activeWorldTick(), count, reason);
    }

    private void processServerConsumptions(Minecraft client) {
        var server = client.getSingleplayerServer();
        if (server == null) return;
        IntegratedServerProvenance.ConsumptionProof proof;
        while ((proof = IntegratedServerProvenance.pollConsumption()) != null) {
            if (client.player != null && client.player.getUUID().equals(proof.playerId())) {
                pendingConsumptions.add(new PendingConsumption(proof, clientTicks));
            }
        }
        long currentServerTick = server.getTickCount();
        long currentGen = IntegratedServerProvenance.currentSessionGeneration();
        for (int i = pendingConsumptions.size() - 1; i >= 0; i--) {
            PendingConsumption pc = pendingConsumptions.get(i);
            var p = pc.proof();
            long ageTicks = currentServerTick - p.serverTick();
            if (p.generation() != currentGen || ageTicks < 0 || ageTicks > 40) {
                pendingConsumptions.remove(i);
                LOG.warn("MCAICORE consumption_quarantined reason=window_or_generation item={} ageTicks={}",
                        p.itemId(), ageTicks);
                continue;
            }
            if (world.inventoryCount(p.itemId()) == p.serverInventoryAfter()
                    && clientSlotCount(client, p.slot(), p.itemId()) == p.slotAfter()) {
                pendingConsumptions.remove(i);
                var result = attribution.onVerifiedConsumption(
                        p.proofId().toString(), p.itemId(), p.slot(), p.slot(),
                        currentGen, p.generation(), ageTicks,
                        p.slotBefore(), p.slotAfter(),
                        p.serverInventoryBefore(), p.serverInventoryAfter(),
                        p.returnItemId(), p.returnDelta());
                if (flight != null) Flight.event("Reconciled", "consumption", "executor", result,
                        "item", p.itemId(), "slot", p.slot(), "before", p.slotBefore(), "after", p.slotAfter());
                LOG.info("MCAICORE integrated_consumption item={} slot={} attribution={}",
                        p.itemId(), p.slot(), result);
            }
        }
    }

    private static void sendClientChat(Minecraft client, String message) {
        if (client != null && client.player != null) {
            client.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(message));
        }
    }

    private static int clientSlotCount(Minecraft client, int slot, String itemId) {
        if (client.player == null || slot < 0 || itemId == null) return -1;
        var inv = client.player.getInventory();
        if (slot >= inv.getContainerSize()) return -1;
        var stack = inv.getItem(slot);
        if (stack.isEmpty()) return 0;
        String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return itemId.equals(id) ? stack.getCount() : 0;
    }

    AiCoreGuiController guiController() {
        return guiController;
    }

    AiCoreConfig currentConfig() {
        return config;
    }

    void openGui() {
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.gui != null && guiController != null) {
            client.gui.setScreen(new AiCoreGuiScreen(guiController, openGuiKey));
        }
    }

    private boolean cancelActiveMissionLocked(String reason) {
        followingOrders = List.of();
        boolean cancelled = false;
        if (c4Commands.cancelSequenceForGui(reason)) {
            cancelled = true;
        }
        if (pendingGoal != null) {
            pendingGoal = null;
            cancelled = true;
        }
        if (universalGoal != null && universalGoal.active()) {
            universalGoal.cancel(reason);
            cancelled = true;
        }
        if (foodSurvival != null && foodSurvival.active()) {
            foodSurvival.cancel(reason);
            cancelled = true;
        }
        var snap = engine.statusSnapshot();
        if (snap.activeTaskId() != null) {
            var res = engine.stopExternalTask(snap.sessionId(), snap.controlEpoch(),
                    UUID.randomUUID().toString(), snap.activeTaskId(), reason);
            if (res.accepted()) cancelled = true;
        }
        if ((oakMission != null && oakMission.active()) || c4Commands.hasPendingStart()) {
            c4Commands.invalidate(oakMission, reason);
            cancelled = true;
        }
        if (commands.hasPendingCommands()) {
            commands.invalidatePending(engine.statusSnapshot().controlEpoch(), reason);
            cancelled = true;
        }
        c4Commands.observeSequence();
        return cancelled;
    }

    private static String resolveWorldKey(Minecraft client) {
        if (client == null) return "default";
        if (client.getSingleplayerServer() != null) {
            var server = client.getSingleplayerServer();
            String levelName = server.getWorldData().getLevelName();
            long seed = server.overworld() != null ? server.overworld().getSeed() : 0L;
            return "sp_" + levelName + "_" + Long.toHexString(seed);
        }
        if (client.getCurrentServer() != null && client.getCurrentServer().ip != null) {
            return "mp_" + client.getCurrentServer().ip;
        }
        return "default";
    }

    private void tickUniversalGoal(Minecraft client, boolean stopPressed,
                                   boolean bridgeStopApplied, boolean clearPressed) {
        if (universalGoal == null) return;
        if (pendingGoal != null) {
            if (clientTicks <= stabilizeThrough && !stopPressed && !bridgeStopApplied && !clearPressed) return;
            var currentSnap = engine.statusSnapshot();
            if (!stopPressed && !bridgeStopApplied && !clearPressed && config.autonomyEnabled()
                    && currentSnap.hold() == ControlManager.HumanHold.NONE
                    && currentSnap.owner() == dev.mcaicore.ControlOwner.NONE
                    && currentSnap.status() != CoreEngine.Status.IDLE
                    && currentSnap.status() != CoreEngine.Status.AWAITING_EXPLICIT_COMMAND) {
                // Wait for CoreEngine post-task settle window to finish before starting the queued goal.
                return;
            }
            var req = pendingGoal;
            pendingGoal = null;
            if (!config.autonomyEnabled()) {
                sendClientChat(client, "MCAICORE goal rejected: AUTONOMY_DISABLED");
            } else if (!stopPressed && !bridgeStopApplied && !clearPressed) {
                universalGoalExec.selectOrder(req.orders().isEmpty() ? null : req.orders().getFirst());
                followingOrders = List.of();
                boolean started = universalGoal.start(req.sessionId(), req.epoch(),
                        req.itemId(), req.count(), req.radius());
                if (started) {
                    var st = universalGoal.state();
                    if (universalGoal.active()) {
                        onTaskAccepted(client);
                        if (req.orders().size() > 1) followingOrders = req.orders().subList(1, req.orders().size());
                        LOG.info("MCAICORE goal_started target={} count={} steps={} radius={}",
                                st.targetItem(), st.targetCount(), st.totalSteps(), req.radius());
                        sendClientChat(client, "MCAICORE goal started: " + st.targetItem() + " x" + st.targetCount()
                                + " (" + st.totalSteps() + " steps, first: " + st.currentStepSummary() + ")");
                    } else {
                        sendClientChat(client, "MCAICORE goal already satisfied: " + st.targetItem()
                                + " (" + st.currentCount() + "/" + st.targetCount() + ")");
                        universalGoalExec.selectOrder(null);
                        if (req.orders().size() > 1 && st.phase() == UniversalGoalMission.Phase.SUCCEEDED) {
                            var remaining = req.orders().subList(1, req.orders().size());
                            var next = remaining.getFirst().order();
                            var settled = engine.statusSnapshot();
                            pendingGoal = new PendingGoal(next.item(), next.count(), next.radius(),
                                    settled.sessionId(), settled.controlEpoch(), null, remaining);
                        }
                    }
                }
            }
        }
        boolean wasActive = universalGoal.active();
        if (wasActive) {
            if (!config.autonomyEnabled()) {
                cancelActiveMissionLocked("AUTONOMY_DISABLED");
                return;
            }
            boolean wasSuspended = universalGoal.suspended();
            universalGoal.tick();
            if (wasSuspended && universalGoal.owns(engine.statusSnapshot())) {
                onTaskAccepted(client);
                world.traceThreat("recovery", "mission_resumed target=" + universalGoal.state().targetItem()
                        + " epoch=" + engine.statusSnapshot().controlEpoch());
            }
            if (!universalGoal.active()) {
                var st = universalGoal.state();
                LOG.info("MCAICORE goal_terminal phase={} target={} count={}/{} reason={} firstCause={} lastCause={} primaryCause={} causal={} mode={} proof={}",
                        st.phase(), st.targetItem(), st.currentCount(), st.targetCount(), st.reason(),
                        universalGoal.firstFailureReason(), universalGoal.lastStepFailureReason(),
                        universalGoal.primaryFailureReason(), universalGoal.causalFailureDiagnostic(),
                        engine.provenanceMode(), engine.proofLevel());
                sendClientChat(client, "MCAICORE goal " + st.phase() + ": " + st.targetItem()
                        + " " + st.currentCount() + "/" + st.targetCount()
                        + (st.reason() != null ? " (" + st.reason() + ")" : "") + " " + engine.proofLevel());
                universalGoalExec.selectOrder(null);
                var remaining = followingOrders;
                followingOrders = List.of();
                var settled = engine.statusSnapshot();
                if (!remaining.isEmpty() && st.phase() == UniversalGoalMission.Phase.SUCCEEDED
                        && settled.lastTaskOutcome() == dev.mcaicore.TaskOutcome.COMPLETED_CONFIRMED
                        && settled.hold() == ControlManager.HumanHold.NONE && pendingGoal == null) {
                    var next = remaining.getFirst().order();
                    pendingGoal = new PendingGoal(next.item(), next.count(), next.radius(),
                            settled.sessionId(), settled.controlEpoch(), null, remaining);
                }
                if (worldKnowledge != null) worldKnowledge.saveIfDirty();
            }
        } else if (worldKnowledge != null && clientTicks % 200 == 0) {
            worldKnowledge.saveIfDirty();
        }
    }

    String handleKitCommand(C3DevCommands.KitRequest req, FabricClientCommandSource source) {
        if (control == null || engine == null || universalGoal == null || universalGoalExec == null) {
            return "ERROR:No active world";
        }
        if (!config.autonomyEnabled()) return "ERROR:Autonomy is disabled in AI Core settings";
        var kit = dev.mcaicore.autonomy.EnchantingPolicy.KitType.parse(req.kitName());
        if (kit == null) return "ERROR:Unknown kit: " + req.kitName() + " (use diamond_armor or diamond_full)";
        return control.tick(() -> {
            var snap = engine.statusSnapshot();
            if (!snap.inWorld()) return "ERROR:No active world";
            if (snap.hold() == ControlManager.HumanHold.EMERGENCY_STOP) {
                return "ERROR:Blocked during Emergency Stop (press F9 to release)";
            }
            if (snap.owner() == dev.mcaicore.ControlOwner.GUARD) {
                return "ERROR:SurvivalGuard is active ("
                        + (snap.lastTaskReason() != null ? snap.lastTaskReason() : "HAZARD") + ")";
            }
            if (snap.activeTaskId() != null || universalGoal.active() || pendingGoal != null
                    || c4Commands.hasPendingStart() || c4Commands.sequenceReserved()
                    || commands.hasPendingCommands()) {
                return "ERROR:Another mission or goal is already active";
            }
            if (snap.hold() == ControlManager.HumanHold.CANCELLED
                    || snap.owner() == dev.mcaicore.ControlOwner.HUMAN
                    || snap.status() == CoreEngine.Status.AWAITING_EXPLICIT_COMMAND
                    || snap.status() == CoreEngine.Status.BLOCKED) {
                var release = control.humanRelease("EXPLICIT_KIT_COMMAND");
                logTransition(release);
                snap = engine.statusSnapshot();
            }
            var orders = KitExpeditions.build(kit, req.minEnchantLevel(), req.radius(),
                    universalGoalExec.hasNearbyEnchantingTable(),
                    universalGoalExec.nearbyEnchantingBookshelves());
            var bound = orders.stream().map(universalGoalExec::bindOrder).toList();
            var first = bound.getFirst().order();
            pendingGoal = new PendingGoal(first.item(), first.count(), first.radius(),
                    snap.sessionId(), snap.controlEpoch(), source, bound);
            return "kit queued name=" + kit + " level=" + req.minEnchantLevel()
                    + " orders=" + bound.size() + " radius=" + req.radius();
        });
    }

    String handleGoalCommand(C3DevCommands.GoalRequest req, FabricClientCommandSource source) {
        if (control == null || engine == null || universalGoal == null) return "ERROR:No active world";
        if (!config.autonomyEnabled()) return "ERROR:Autonomy is disabled in AI Core settings";
        return control.tick(() -> {
            var snap = engine.statusSnapshot();
            if (!snap.inWorld()) return "ERROR:No active world";
            if (snap.hold() == ControlManager.HumanHold.EMERGENCY_STOP) {
                return "ERROR:Blocked during Emergency Stop (press F9 to release)";
            }
            if (snap.owner() == dev.mcaicore.ControlOwner.GUARD) {
                return "ERROR:SurvivalGuard is active ("
                        + (snap.lastTaskReason() != null ? snap.lastTaskReason() : "HAZARD") + ")";
            }
            if (snap.activeTaskId() != null || universalGoal.active() || pendingGoal != null
                    || c4Commands.hasPendingStart() || c4Commands.sequenceReserved()
                    || commands.hasPendingCommands()) {
                return "ERROR:Another mission or goal is already active";
            }
            if (snap.hold() == ControlManager.HumanHold.CANCELLED
                    || snap.owner() == dev.mcaicore.ControlOwner.HUMAN
                    || snap.status() == CoreEngine.Status.AWAITING_EXPLICIT_COMMAND
                    || snap.status() == CoreEngine.Status.BLOCKED) {
                var release = control.humanRelease("EXPLICIT_GOAL_COMMAND");
                logTransition(release);
                snap = engine.statusSnapshot();
            }
            pendingGoal = new PendingGoal(req.itemId(), req.count(), req.radius(),
                    snap.sessionId(), snap.controlEpoch(), source, List.of());
            return "goal queued item=" + req.itemId() + " count=" + req.count() + " radius=" + req.radius();
        });
    }

    private String handlePlanCommand(String rawArgs) {
        if (world == null || universalGoalExec == null) return "ERROR:No active world";
        C3DevCommands.GoalRequest req;
        try {
            req = C3DevCommands.parseGoalArgs(rawArgs);
        } catch (IllegalArgumentException ex) {
            return "ERROR:Usage: /mcaicore plan <item> [count]";
        }
        var plan = new ResourceDependencyPlanner().plan(
                req.itemId(), req.count(), world.inventorySnapshot(), universalGoalExec.hasNearbyCraftingTable(),
                universalGoalExec.hasNearbyFurnace(), universalGoalExec.availableSources(req.radius()));
        if (!plan.ok()) return "ERROR:Plan failed: " + plan.failureReason();
        if (plan.steps().isEmpty()) {
            return "plan " + plan.targetItem() + " x" + plan.targetCount() + ": already satisfied";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("plan ").append(plan.targetItem()).append(" x").append(plan.targetCount())
                .append(" (").append(plan.steps().size()).append(" steps): ");
        for (int i = 0; i < plan.steps().size(); i++) {
            if (i > 0) sb.append(" -> ");
            sb.append(i + 1).append('.').append(plan.steps().get(i).summary());
        }
        return sb.toString();
    }

    private String handleProtectCommand(String rawArgs) {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.player == null || client.level == null
                || worldProtection == null || worldKnowledge == null) {
            return "ERROR:No active world";
        }
        String[] parts = rawArgs == null || rawArgs.isBlank() ? new String[0] : rawArgs.strip().split("\\s+");
        if (parts.length > 0 && parts[0].equalsIgnoreCase("clear")) {
            worldKnowledge.clearProtectedZones();
            return "protected zones cleared";
        }
        if (parts.length > 0 && parts[0].equalsIgnoreCase("add")) {
            int radius = 12;
            if (parts.length >= 2) {
                try {
                    radius = Math.clamp(Integer.parseInt(parts[1]), 2, 64);
                } catch (NumberFormatException ex) {
                    return "ERROR:Invalid radius: " + parts[1];
                }
            }
            String label = parts.length >= 3 ? parts[2] : "USER_ZONE";
            String dim = client.level.dimension().identifier().toString();
            BlockPos center = client.player.blockPosition().immutable();
            if (!worldKnowledge.addProtectedZone(new WorldKnowledgeStore.ProtectedZone(dim, center, radius, label)))
                return "ERROR:PROTECTED_ZONE_LIMIT";
            worldKnowledge.saveIfDirty();
            return "protected zone added center=(" + center.toShortString() + ") radius=" + radius + " label=" + label;
        }
        BlockPos inspectPos = client.hitResult instanceof BlockHitResult bhr
                ? bhr.getBlockPos() : client.player.blockPosition();
        var verdict = worldProtection.inspectHarvestTarget(inspectPos, config.protectStructures());
        return "protect (" + inspectPos.toShortString() + ") protected=" + verdict.protectedCell()
                + " reason=" + verdict.reason() + " score=" + String.format(java.util.Locale.ROOT, "%.1f", verdict.score())
                + " enabled=" + config.protectStructures();
    }

    private String handleKnowledgeCommand() {
        if (worldKnowledge == null) return "ERROR:No active world";
        var s = worldKnowledge.summary();
        return "knowledge world=" + s.worldKey() + " tables=" + s.craftingTables()
                + " furnaces=" + s.furnaces() + " storages=" + s.storages()
                + " zones=" + s.protectedZones();
    }

    UniversalGoalMission universalGoal() { return universalGoal; }
    FoodSurvivalCoordinator foodSurvival() { return foodSurvival; }
    BlockPos recordedMissionHome() { return world == null ? null : world.recordedHome(); }

    ClientWorldProtection worldProtection() { return worldProtection; }

    WorldKnowledgeStore worldKnowledge() { return worldKnowledge; }

    /** Trusted local client API. Bind the actual loaded chest identities before
     * queuing any work. No command, world scan or remote message grants access. */
    public boolean submitExpedition(List<ExpeditionOrder> orders) {
        if (!Minecraft.getInstance().isSameThread() || engine == null || orders.isEmpty()
                || orders.size() > 16 || universalGoalExec == null || universalGoal.active()) return false;
        var snap = engine.statusSnapshot();
        if (!snap.inputReady() || snap.paused() || snap.manualMovementActive() || snap.threatPresent()
                || snap.hold() != ControlManager.HumanHold.NONE || snap.owner() != dev.mcaicore.ControlOwner.NONE
                || snap.status() != CoreEngine.Status.IDLE) return false;
        var bound = orders.stream().map(universalGoalExec::bindOrder).toList();
        var first = bound.getFirst().order();
        if (submitGoalDirect(first.item(), first.count(), first.radius()).startsWith("ERROR:")) return false;
        pendingGoal = new PendingGoal(first.item(), first.count(), first.radius(), snap.sessionId(),
                snap.controlEpoch(), null, bound);
        return true;
    }

    public boolean expeditionBusy() {
        return pendingGoal != null || universalGoal != null && universalGoal.active();
    }

    String submitGoalDirect(String item, int count, int radius) {
        return handleGoalCommand(new C3DevCommands.GoalRequest(item, count, radius), null);
    }

    private String formatUniversalGoalSummary(StatusSnapshot snap) {
        if (foodSurvival != null && (foodSurvival.owns(snap)
                || (foodSurvival.suspended() && (universalGoal == null || !universalGoal.owns(snap))))) {
            String foodSummary = foodSurvival.hudSummary();
            if (foodSummary != null && !foodSummary.isBlank()) {
                return foodSummary;
            }
        }
        if (universalGoal == null) return null;
        var st = universalGoal.state();
        if (st.phase() == UniversalGoalMission.Phase.IDLE) return null;
        if (universalGoal.active() || (snap.activeTaskId() == null && oakMission != null
                && oakMission.state().phase() == dev.mcaicore.C4OakMission.Phase.IDLE)) {
            String item = HudText.name("item", st.targetItem());
            String reason = snap.owner() == dev.mcaicore.ControlOwner.GUARD && universalGoal.suspended()
                    ? world.currentGuardPlan().reason() : st.reason();
            String summary = HudText.text("goal", item, HudText.state(st.phase()),
                    st.currentCount(), st.targetCount(), HudText.reasonSuffix(reason));
            var step = universalGoal.currentStep();
            if (step == null) return summary;
            String action = HudText.text("step." + step.kind().name().toLowerCase(java.util.Locale.ROOT),
                    step.targetAmount(), HudText.name("item", step.outputItem()));
            return HudText.text("goal_step", summary, st.stepIndex(), st.totalSteps(), action);
        }
        return null;
    }

    private String formatKnowledgeSummary() {
        if (worldKnowledge == null) return null;
        var s = worldKnowledge.summary();
        return AiCoreGuiScreen.ui("feedback.knowledge", s.craftingTables(), s.furnaces(), s.storages(), s.protectedZones());
    }

    private final class ClientGuiController implements AiCoreGuiController {
        private LiveSnapshot cachedSnapshot;
        private long cachedSnapshotTick = -1;

        private void invalidateSnapshotCache() {
            cachedSnapshot = null;
            cachedSnapshotTick = -1;
        }

        @Override
        public AiCoreConfig config() {
            return config;
        }

        @Override
        public AiCoreConfig.LoadResult configLoadResult() {
            return configLoadResult;
        }

        @Override
        public LiveSnapshot snapshot() {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.player == null || client.level == null
                    || control == null || engine == null || world == null || navigation == null) {
                invalidateSnapshotCache();
                return new LiveSnapshot(
                        false, dev.mcaicore.ControlOwner.NONE, ControlManager.HumanHold.NONE, 0L,
                        CoreEngine.Status.IDLE, CoreEngine.GuardMode.NONE, GuardPlan.Action.NONE, "NONE",
                        false, false, false, client != null && client.isWindowActive(),
                        false, false, false, false, false, capability.name(), false,
                        false, false, false, config.baritoneAllowSprint(), "NONE",
                        null, null, 0, 0, dev.mcaicore.C4OakMission.Phase.IDLE, null,
                        false, null, 0, 0L, false, null, null, c4Commands.lastStartRejection(),
                        null, false, false, false, List.of(), false, false, false, null, null);
            }
            if (cachedSnapshot != null && cachedSnapshotTick == clientTicks) {
                return cachedSnapshot;
            }
            LiveSnapshot computed = control.tick(() -> {
                var baritoneStatus = navigation.status(world.isGuardRouteIssued());
                var snap = engine.statusSnapshot(baritoneStatus);
                var report = engine.report();
                var guardPlan = world.currentGuardPlan();
                var c4State = oakMission != null ? oakMission.state() : c4Commands.latestMissionState();
                var seqState = c4Commands.latestSequenceState();
                boolean seqActive = c4Commands.sequenceReserved();
                var homePos = world.recordedHome();
                boolean homeVerified = world.hasVerifiedHome();
                boolean atHome = world.isAtVerifiedHomeNow();
                boolean emergencyHold = snap.hold() == ControlManager.HumanHold.EMERGENCY_STOP;
                boolean estopKeyDown = emergencyHeld(client);
                boolean canRelease = !estopKeyDown && (snap.hold() != ControlManager.HumanHold.NONE
                        || snap.status() == CoreEngine.Status.AWAITING_EXPLICIT_COMMAND
                        || snap.status() == CoreEngine.Status.BLOCKED);
                boolean cancellable = seqActive || snap.activeTaskId() != null
                        || (oakMission != null && oakMission.active())
                        || (universalGoal != null && universalGoal.active())
                        || (foodSurvival != null && foodSurvival.active())
                        || pendingGoal != null
                        || c4Commands.hasPendingStart() || commands.hasPendingCommands();
                String goalSummary = formatUniversalGoalSummary(snap);
                String knowledgeSummary = formatKnowledgeSummary();
                var goalState = universalGoal != null && universalGoal.owns(snap) ? universalGoal.state() : null;
                boolean foodOwns = foodSurvival != null && foodSurvival.owns(snap);
                int progressConfirmed = goalState != null
                        ? goalState.currentCount()
                        : foodOwns
                                ? foodSurvival.cleanFoodScore()
                                : c4State != null && oakMission != null && oakMission.owns(snap)
                                        ? report.confirmedTargetCount()
                                        : snap.activeTaskId() != null
                                                ? (snap.minedCount() != null ? snap.minedCount() : report.confirmedTargetCount())
                                                : c4State != null ? c4State.confirmed() : 0;
                int progressTarget = goalState != null
                        ? goalState.targetCount()
                        : foodOwns
                                ? foodSurvival.targetReserve()
                                : snap.targetCount() != null
                                        ? snap.targetCount()
                                        : (c4State != null && c4State.phase() != dev.mcaicore.C4OakMission.Phase.IDLE
                                                ? dev.mcaicore.C4OakMission.REQUIRED : 0);
                var readiness = lastInputReadiness;
                boolean bridgeAvail = c4Commands.isBridgeEmergencyStopAvailable(client.getSingleplayerServer() != null);
                return new LiveSnapshot(
                        snap.inWorld(),
                        snap.owner(),
                        snap.hold(),
                        snap.controlEpoch(),
                        snap.status(),
                        report.guardMode(),
                        guardPlan.action(),
                        guardPlan.reason(),
                        guard != null && guard.isSeekAirLatchActive(),
                        snap.threatPresent(),
                        snap.paused(),
                        client.isWindowActive(),
                        snap.inputReady(),
                        readiness != null && readiness.humanInputReady(),
                        readiness != null && readiness.autonomousReady(),
                        world.isAutonomousScreen(),
                        bridgeAvail,
                        capability.name(),
                        estopKeyDown,
                        baritoneStatus.goalActive(),
                        baritoneStatus.pathing(),
                        baritoneStatus.issued(),
                        navigation.liveAllowSprint(),
                        navigation.settingsScopeOwner().name(),
                        snap.activeTaskId(),
                        snap.targetBlockId(),
                        progressConfirmed,
                        progressTarget,
                        c4State == null ? dev.mcaicore.C4OakMission.Phase.IDLE : c4State.phase(),
                        c4State == null ? null : c4State.reason(),
                        seqActive,
                        seqState == null ? null : seqState.sequence(),
                        seqState == null ? 0 : seqState.queued(),
                        seqState == null ? 0L : seqState.sessionConfirmedTotal(),
                        cancellable,
                        snap.lastTaskOutcome() == null ? null : snap.lastTaskOutcome().name(),
                        snap.lastTaskReason(),
                        c4Commands.lastStartRejection(),
                        homePos == null ? null : homePos.toShortString(),
                        homeVerified,
                        atHome,
                        world.isReturnHomeRequested(),
                        world.recentTrace(4),
                        canRelease,
                        !emergencyHold,
                        !emergencyHold && homeVerified && !atHome,
                        goalSummary,
                        knowledgeSummary);
            });
            cachedSnapshot = computed;
            cachedSnapshotTick = clientTicks;
            return computed;
        }

        @Override
        public ActionResult updateConfig(UnaryOperator<AiCoreConfig> updater) {
            Objects.requireNonNull(updater, "updater");
            AiCoreConfig rawNext = Objects.requireNonNull(updater.apply(config), "config");
            AiCoreConfig effective = rawNext;
            AiCoreConfig toPersist = rawNext;
            if (configLoadResult != null) {
                if (configLoadResult.backgroundForced()) {
                    effective = effective.withBackgroundAutonomy(config.backgroundAutonomy());
                    toPersist = toPersist.withBackgroundAutonomy(configLoadResult.fileConfig().backgroundAutonomy());
                }
                if (configLoadResult.openScreenForced()) {
                    effective = effective.withOpenScreenAutonomy(config.openScreenAutonomy());
                    toPersist = toPersist.withOpenScreenAutonomy(configLoadResult.fileConfig().openScreenAutonomy());
                }
            }
            final AiCoreConfig finalEffective = effective;
            boolean[] cancelledMission = new boolean[1];
            if (control != null) {
                control.runLocked(() -> {
                    boolean wasAutonomy = config.autonomyEnabled();
                    config = finalEffective;
                    if (navigation != null) {
                        navigation.applyUserSprintSettings(finalEffective.baritoneSprintSettings());
                    }
                    if (wasAutonomy && !finalEffective.autonomyEnabled()) {
                        cancelledMission[0] = cancelActiveMissionLocked("AUTONOMY_DISABLED");
                    }
                });
            } else {
                config = finalEffective;
            }
            invalidateSnapshotCache();
            if (configDir != null) {
                try {
                    toPersist.save(configDir, LOG);
                } catch (IOException ex) {
                    return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.save_failed", ex.getMessage()));
                }
            }
            LOG.info("MCAICORE config_updated autonomy={} bg={} screen={} sprint={} guard={} autoEat={} protect={} hostileRetreat={} hud={}",
                    finalEffective.autonomyEnabled(), finalEffective.backgroundAutonomy(),
                    finalEffective.openScreenAutonomy(), finalEffective.baritoneAllowSprint(),
                    finalEffective.survivalGuardEnabled(), finalEffective.autoEatEnabled(),
                    finalEffective.protectStructures(), finalEffective.hostileThreatRetreat(),
                    finalEffective.hudEnabled());
            return ActionResult.success(cancelledMission[0]
                    ? AiCoreGuiScreen.ui("feedback.cancelled_saved")
                    : AiCoreGuiScreen.ui("feedback.saved"));
        }

        @Override
        public ActionResult resetDefaults() {
            ActionResult res = updateConfig(ignored -> AiCoreConfig.defaults());
            invalidateSnapshotCache();
            return res;
        }

        @Override
        public ActionResult setHome() {
            if (control == null || world == null) return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.no_world"));
            try {
                return control.tick(() -> {
                    if (control.hold() == ControlManager.HumanHold.EMERGENCY_STOP) {
                        return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.blocked"));
                    }
                    String[] rejected = new String[1];
                    if (world.setHomeFromLocalUser(reason -> rejected[0] = reason)) {
                        var pos = world.recordedHome();
                        LOG.info("MCAICORE local_home_recorded source=GUI pos={}", pos);
                        return ActionResult.success(AiCoreGuiScreen.ui("feedback.home_saved", pos == null ? "?" : pos.toShortString()));
                    }
                    String reason = rejected[0] != null ? rejected[0] : "UNSAFE_HOME";
                    LOG.warn("MCAICORE local_home_rejected source=GUI reason={}", reason);
                    return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.home_rejected", HudText.reasonSuffix(reason)));
                });
            } finally {
                invalidateSnapshotCache();
            }
        }

        @Override
        public ActionResult returnHome() {
            if (control == null || world == null) return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.no_world"));
            try {
                return control.tick(() -> {
                    if (control.hold() == ControlManager.HumanHold.EMERGENCY_STOP) {
                        return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.blocked"));
                    }
                    if (!world.hasVerifiedHome()) {
                        return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.no_home"));
                    }
                    if (world.isAtVerifiedHomeNow()) {
                        return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.at_home"));
                    }
                    world.requestLocalReturnHome();
                    LOG.info("MCAICORE local_return_home_requested source=GUI");
                    return ActionResult.success(AiCoreGuiScreen.ui("feedback.going_home"));
                });
            } finally {
                invalidateSnapshotCache();
            }
        }

        @Override
        public ActionResult cancelMission() {
            if (control == null || engine == null) return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.no_world"));
            try {
                return control.tick(() -> {
                    boolean cancelled = cancelActiveMissionLocked("GUI_MISSION_CANCEL");
                    if (cancelled) {
                        LOG.info("MCAICORE mission_cancelled source=GUI controlEpoch={}", engine.statusSnapshot().controlEpoch());
                        return ActionResult.success(AiCoreGuiScreen.ui("feedback.cancelled"));
                    }
                    return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.no_mission"));
                });
            } finally {
                invalidateSnapshotCache();
            }
        }

        @Override
        public ActionResult emergencyStop() {
            if (control == null) return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.no_world"));
            try {
                stopFromClient("GUI_EMERGENCY_STOP");
                return ActionResult.success(AiCoreGuiScreen.ui("feedback.stopped"));
            } finally {
                invalidateSnapshotCache();
            }
        }

        @Override
        public ActionResult releaseControl() {
            Minecraft client = Minecraft.getInstance();
            if (control == null || client == null) return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.no_world"));
            try {
                if (emergencyHeld(client)) {
                    return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.release_f8"));
                }
                return control.tick(() -> {
                    var transition = control.humanRelease("GUI_RELEASE");
                    logTransition(transition);
                    if (transition.kind() == ControlManager.TransitionKind.NOOP) {
                        return ActionResult.rejected(AiCoreGuiScreen.ui("feedback.no_hold"));
                    }
                    return ActionResult.success(AiCoreGuiScreen.ui("feedback.released", transition.epochAfter()));
                });
            } finally {
                invalidateSnapshotCache();
            }
        }
    }
}
