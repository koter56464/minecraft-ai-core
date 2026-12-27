package dev.mcaicore.fabric;

import dev.mcaicore.Flight;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.event.events.PathEvent;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.path.IPathExecutor;
import dev.mcaicore.BaritonePort;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.TaskOutcome;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Client-thread adapter. The domain owns task lifetime and all terminal decisions. */
final class FabricBaritonePort implements BaritonePort, NativeBaritoneNavigator.Port {
    private static final Logger LOG = LoggerFactory.getLogger("MinecraftAICore");
    record Failure(TaskOutcome outcome, String reason) { }
    record Sample(CoreEngine.ProgressSample progress, CoreEngine.DropObservation drops, Failure failure) { }

    private final Minecraft client;
    private final IBaritone baritone;
    private final BooleanSupplier clientThreadCheck;
    private BaritoneSettingsScope settingsScope;
    private Block target;
    private BlockPos origin;
    private BlockPos attackedBlock;
    private int radius;
    private int brokenTargetBlocks;
    private boolean issued;
    private boolean nativeIssued;
    private boolean radiusViolation;
    private java.util.function.Supplier<BlockPos> recordedHome = () -> null;
    private java.util.function.Predicate<BlockPos> protectedCell = pos -> false;
    private String mineDenied;
    java.util.function.BiConsumer<java.util.List<dev.mcaicore.C4SegmentedRoute.Point>, String> routeObserver;

    @Override public void observeRoute(java.util.List<dev.mcaicore.C4SegmentedRoute.Point> points, String event) {
        if (routeObserver == null) return;
        try {
            routeObserver.accept(points, event);
        } catch (RuntimeException | LinkageError fault) {
            Flight.event("shadow.error", "route", "type", fault.getClass().getSimpleName());
        }
    }

    void configureMiningLimits(java.util.function.Supplier<BlockPos> home,
                               java.util.function.Predicate<BlockPos> protectedCell) {
        this.recordedHome = home;
        this.protectedCell = protectedCell;
    }
    private Goal retiredGoal;
    private IPathExecutor checkedPath;
    private IPathExecutor checkedNext;
    private final java.util.List<Runnable> prototypeStops = new java.util.ArrayList<>();
    private final java.util.List<Consumer<PathEvent>> pathEventListeners = new java.util.ArrayList<>();

    FabricBaritonePort(Minecraft client, IBaritone baritone) {
        this(client, baritone, null, () -> client == null || client.isSameThread());
    }

    FabricBaritonePort(Minecraft client, IBaritone baritone, BaritoneSettingsScope settingsScope,
                       BooleanSupplier clientThreadCheck) {
        this.client = client;
        this.baritone = baritone;
        this.settingsScope = settingsScope;
        this.clientThreadCheck = clientThreadCheck != null ? clientThreadCheck
                : () -> client == null || client.isSameThread();
    }

    void onPrototypeCancel(Runnable stop) {
        if (stop != null) prototypeStops.add(stop);
    }
    void onNativePathEvent(Consumer<PathEvent> listener) {
        if (listener != null) pathEventListeners.add(listener);
    }
    void dispatchPathEvent(PathEvent event) {
        for (Consumer<PathEvent> listener : pathEventListeners) {
            listener.accept(event);
        }
    }

    private BaritoneSettingsScope scope() {
        if (settingsScope == null) {
            settingsScope = new BaritoneSettingsScope(
                    new BaritoneSettingsScope.BaritoneSettingsAccess(BaritoneAPI.getSettings()));
        }
        return settingsScope;
    }

    void cancelTaskNavigation() {
        if (nativeIssued) cancelNativeGoal(true, "TASK_PREEMPT");
        if (settingsScope != null) settingsScope.restoreIfOwnedByC4();
    }

    void preemptNativeForGuard() {
        if (nativeIssued) {
            cancelNativeGoal(true, "GUARD_PREEMPT");
        }
        if (settingsScope != null) {
            settingsScope.preemptForGuard();
        }
    }

    void releaseGuardSettingsOwnership() {
        if (settingsScope != null) {
            settingsScope.releaseGuard();
        }
    }

    boolean acquireGuardRouteSettings() {
        return acquireGuardRouteSettings(false);
    }

    boolean acquireGuardRouteSettings(boolean allowSwimming) {
        if (!isClientThread()) throw new IllegalStateException("Guard traversal must run on the client thread");
        return scope().acquireForGuardTraversal(allowSwimming);
    }

    void applyUserSprintSettings(BaritoneSettingsScope.SprintSettings sprintSettings) {
        if (!isClientThread()) {
            throw new IllegalStateException("Baritone sprint settings mutation must run on the client thread");
        }
        scope().applyUserSprintSettings(sprintSettings);
    }

    BaritoneSettingsScope.Owner settingsScopeOwner() {
        return settingsScope == null ? BaritoneSettingsScope.Owner.NONE : settingsScope.owner();
    }

    boolean liveAllowSprint() {
        return settingsScope != null ? settingsScope.liveAllowSprint() : BaritoneAPI.getSettings().allowSprint.value;
    }

    @Override public boolean isClientThread() { return clientThreadCheck.getAsBoolean(); }

    @Override public boolean acquireNativeSettings() {
        return acquireNativeSettings(false);
    }

    @Override public boolean acquireNativeSettings(boolean reversible) {
        if (!isClientThread()) {
            throw new IllegalStateException("Baritone settings mutation must run on the client thread");
        }
        return scope().acquireForC4Native(reversible);
    }

    @Override public boolean acquireNativeSettings(boolean reversible, boolean travel) {
        if (!isClientThread()) throw new IllegalStateException("Native route must start on the client thread");
        return scope().acquireForC4Native(reversible, travel);
    }

    @Override public boolean acquireNativeSettings(boolean reversible, boolean travel, boolean allowSwimming) {
        if (!isClientThread()) throw new IllegalStateException("Native route must start on the client thread");
        return scope().acquireForC4Native(reversible, travel, allowSwimming);
    }

    @Override public void restoreNativeSettings() {
        if (settingsScope != null) {
            settingsScope.restoreIfOwnedByC4();
        }
    }

    private Goal departure;
    private long departureEpoch;
    private WalkStartProcess.Window turnWindow;
    java.util.function.BiPredicate<IPathExecutor, Long> needsTurn;

    @Override public void prepareDeparture(Goal goal, long epoch) {
        if (client == null || client.player == null) return;
        departure = goal;
        turnWindow = new WalkStartProcess.Window();
        departureEpoch = epoch;
    }

    boolean walking(IPathExecutor path) {
        return nativeIssued && departure != null && path.getPath() != null && path.getPath().getGoal() == departure;
    }

    boolean shouldWaitForTurn() {
        if (departure == null || !isClientThread() || client.player == null) return false;
        var path = currentPath();
        if (path == null || path.getPath() == null || path.getPath().getGoal() != departure) return false;
        int cursor = path.getPosition();
        if (!turnWindow.atFirstStep(path.getPath().getSrc(), cursor, client.player.tickCount)) return false;
        return WalkStartProcess.atStart(departure, activeGoal(), path.getPath().getGoal(), cursor)
                && ownsCustomGoal(departure) && needsTurn != null && needsTurn.test(path, departureEpoch);
    }

    @Override public boolean awaitingTurn(Goal goal) {
        return departure == goal && shouldWaitForTurn();
    }

    @Override public void startNativeGoal(Goal goal) {
        if (!isClientThread()) {
            throw new IllegalStateException("Baritone goal mutation must run on the client thread");
        }
        retiredGoal = null;
        departure = null;
        nativeIssued = true;
        long call1 = Flight.attempt("FabricBaritonePort.setGoalAndPath");
        baritone.getCustomGoalProcess().setGoalAndPath(goal);
        Flight.returned("FabricBaritonePort.setGoalAndPath", call1);
    }

    @Override public boolean ownsCustomGoal(Goal goal) {
        var process = baritone.getCustomGoalProcess();
        return nativeIssued && !baritone.getMineProcess().isActive() && process.isActive() && process.getGoal() == goal;
    }

    @Override public void refreshNativeGoal(Goal goal) {
        if (!isClientThread()) throw new IllegalStateException("Goal refresh requires the client thread");
        long call = Flight.attempt("FabricBaritonePort.setGoal");
        baritone.getCustomGoalProcess().setGoal(goal);
        Flight.returned("FabricBaritonePort.setGoal", call);
    }

    @Override public void cancelNativeGoal(boolean hard, String reason) {
        if (!isClientThread()) {
            throw new IllegalStateException("Baritone cancellation must run on the client thread");
        }
        departure = null;
        if (settingsScope != null && settingsScope.owner() == BaritoneSettingsScope.Owner.GUARD) {
            nativeIssued = false;
            LOG.info("MCAICORE N2 native_route_cancel_skipped owner=GUARD reason={}", reason);
            return;
        }
        var pathing = baritone.getPathingBehavior();
        var ownedGoal = nativeIssued ? pathing.getGoal() : null;
        nativeIssued = false;
        try {
            long call2 = Flight.attempt("FabricBaritonePort.onLostControl");
            baritone.getCustomGoalProcess().onLostControl();
            Flight.returned("FabricBaritonePort.onLostControl", call2);
            if (hard) {
                long call3 = Flight.attempt("FabricBaritonePort.cancelEverything");
                boolean cancelled = pathing.cancelEverything();
                Flight.returned("FabricBaritonePort.cancelEverything", call3);
                if (!cancelled) {
                    long call4 = Flight.attempt("FabricBaritonePort.forceCancel");
                    pathing.forceCancel();
                    Flight.returned("FabricBaritonePort.forceCancel", call4);
                }
            } else {
                long call5 = Flight.attempt("FabricBaritonePort.cancelEverything");
                pathing.cancelEverything();
                Flight.returned("FabricBaritonePort.cancelEverything", call5);
            }
            if (ownedGoal != null && ownedGoal == pathing.getGoal()) retiredGoal = ownedGoal;
        } finally {
            long call6 = Flight.attempt("FabricBaritonePort.clearAllKeys");
            baritone.getInputOverrideHandler().clearAllKeys();
            Flight.returned("FabricBaritonePort.clearAllKeys", call6);
            if (settingsScope != null) settingsScope.restoreIfOwnedByC4();
        }
        LOG.info("MCAICORE N2 native_route_cancelled hard={} reason={} baritone={}",
                hard, reason, status(false));
    }

    @Override public Goal activeGoal() { return baritone.getPathingBehavior().getGoal(); }
    @Override public boolean isPathing() { return baritone.getPathingBehavior().isPathing(); }
    @Override public boolean isCalcInProgress() { return baritone.getPathingBehavior().getInProgress().isPresent(); }
    @Override public boolean isCustomGoalActive() { return baritone.getCustomGoalProcess().isActive(); }
    java.util.function.BiConsumer<IPathExecutor, Long> travelLook;
    java.util.function.BiFunction<Float, Long, NativeBaritoneNavigator.Alignment> departureLook;

    @Override public NativeBaritoneNavigator.Alignment alignDeparture(float bearing, long epoch) {
        if (baritone.getMineProcess().isActive()) return NativeBaritoneNavigator.Alignment.DENIED;
        return departureLook == null ? NativeBaritoneNavigator.Alignment.READY : departureLook.apply(bearing, epoch);
    }

    @Override public void facePath(IPathExecutor path, long epoch) {
        if (travelLook != null) travelLook.accept(path, epoch);
    }

    @Override public IPathExecutor currentPath() { return baritone.getPathingBehavior().getCurrent(); }
    @Override public IPathExecutor nextPath() { return baritone.getPathingBehavior().getNext(); }

    @Override public void startMine(String targetBlockId, int maxRadius) {
        retiredGoal = null;
        target = FabricBlockValidationPort.findBlock(targetBlockId);
        origin = client.player.blockPosition().immutable();
        radius = maxRadius;
        brokenTargetBlocks = 0;
        attackedBlock = null;
        radiusViolation = false;
        mineDenied = null;
        checkedPath = null;
        checkedNext = null;
        issued = true;
        if (!ExecutionBounds.contains(recordedHome.get(), origin)) {
            mineDenied = ExecutionBounds.reject("PLAYER_OUTSIDE_HOME_RADIUS", recordedHome.get(), origin);
            issued = false;
            return;
        }
        // Baritone's quantity overload counts inventory items, not broken blocks.
        // C3 stops the unbounded quantity run using its block-break observations.
        long call7 = Flight.attempt("FabricBaritonePort.mine");
        baritone.getMineProcess().mine(0, target);
        Flight.returned("FabricBaritonePort.mine", call7);
    }

    @Override public void cancelBaritoneRoute() {
        var pathing = baritone.getPathingBehavior();
        var ownedGoal = (issued || nativeIssued) ? pathing.getGoal() : null;
        issued = false;
        nativeIssued = false;
        try {
            for (Runnable stop : prototypeStops) stop.run();
            long call8 = Flight.attempt("FabricBaritonePort.cancel");
            baritone.getMineProcess().cancel();
            Flight.returned("FabricBaritonePort.cancel", call8);
            long call9 = Flight.attempt("FabricBaritonePort.onLostControl");
            baritone.getCustomGoalProcess().onLostControl();
            Flight.returned("FabricBaritonePort.onLostControl", call9);
            long call10 = Flight.attempt("FabricBaritonePort.cancelEverything");
            boolean cancelled = pathing.cancelEverything();
            Flight.returned("FabricBaritonePort.cancelEverything", call10);
            if (!cancelled) {
                long call11 = Flight.attempt("FabricBaritonePort.forceCancel");
                pathing.forceCancel();
                Flight.returned("FabricBaritonePort.forceCancel", call11);
            }
            if (ownedGoal != null && ownedGoal == pathing.getGoal()) retiredGoal = ownedGoal;
        } finally {
            long call12 = Flight.attempt("FabricBaritonePort.clearAllKeys");
            baritone.getInputOverrideHandler().clearAllKeys();
            Flight.returned("FabricBaritonePort.clearAllKeys", call12);
            if (settingsScope != null) settingsScope.restoreIfOwnedByC4();
        }
        LOG.info("MCAICORE route_cancelled reason=c3_task_route baritone={} mining={}",
                status(false), baritone.getMineProcess().isActive());
    }

    @Override public boolean isExternalBusy() {
        var pathing = baritone.getPathingBehavior();
        var goal = pathing.getGoal();
        // A completed cancellation can leave the old goal object visible.
        // Never suppress a live path, pending calculation, or active process.
        if (goal != retiredGoal) retiredGoal = null;
        return baritone.getMineProcess().isActive() || baritone.getCustomGoalProcess().isActive()
                || pathing.isPathing() || pathing.getInProgress().isPresent()
                || (goal != null && goal != retiredGoal);
    }

    void afterBlockBreak(ClientLevel level, LocalPlayer player, BlockPos pos, BlockState oldState) {
        if (issued && level == client.level && player == client.player
                && baritone.getMineProcess().isActive() && insideRadius(pos) && oldState.is(target)) {
            brokenTargetBlocks++;
        }
    }

    boolean blocksAttack(BlockPos pos, StatusSnapshot task) {
        if (!issued || task.activeTaskId() == null) return false;
        if (mineDenied != null) return true;
        if (!ExecutionBounds.contains(recordedHome.get(), client.player.blockPosition())
                || !ExecutionBounds.contains(recordedHome.get(), pos) || protectedCell.test(pos)) {
            mineDenied = !ExecutionBounds.contains(recordedHome.get(), client.player.blockPosition())
                    ? "PLAYER_OUTSIDE_HOME_RADIUS" : !ExecutionBounds.contains(recordedHome.get(), pos)
                    ? "PICKUP_OUTSIDE_HOME_RADIUS" : "PROTECTED_CELL";
            Flight.event("ActionDenied", "C3.mine", "reason", mineDenied, "block", pos);
            return true;
        }
        if (!insideRadius(pos)) {
            radiusViolation = true;
            return true;
        }
        if (brokenTargetBlocks >= task.targetCount()) return true;
        if (client.level.getBlockState(pos).is(target)) attackedBlock = pos.immutable();
        return false;
    }

    StatusSnapshot.BaritoneStatus status(boolean guardIssued) {
        var pathing = baritone.getPathingBehavior();
        return new StatusSnapshot.BaritoneStatus(baritone.getMineProcess().isActive()
                || baritone.getCustomGoalProcess().isActive()
                || (pathing.getGoal() != null && (pathing.isPathing() || pathing.getInProgress().isPresent())),
                pathing.isPathing(), issued || nativeIssued || guardIssued);
    }

    Sample sample(StatusSnapshot task, String targetItem, int count, boolean pendingReceipt) {
        var player = client.player;
        var pathing = baritone.getPathingBehavior();
        var cursor = client.hitResult instanceof BlockHitResult hit ? hit.getBlockPos() : null;
        var mining = client.gameMode != null && client.gameMode.isDestroying();
        var path = pathing.getCurrent();
        var next = pathing.getNext();
        int stage = mining ? client.gameMode.getDestroyStage() : 0;
        var progress = new CoreEngine.ProgressSample(pathing.isPathing() || mining, player.getX(), player.getY(),
                player.getZ(), stage, attackedBlock == null ? null : attackedBlock.toShortString(), count, false);
        var id = Identifier.tryParse(targetItem);
        var item = id == null ? Items.AIR : BuiltInRegistries.ITEM.getOptional(id).orElse(Items.AIR);
        var drops = new CoreEngine.DropObservation(brokenTargetBlocks, count,
                pendingReceipt || item == Items.AIR || !loaded(player.blockPosition())
                        || !client.level.getEntitiesOfClass(ItemEntity.class,
                                player.getBoundingBox().inflate(1, 0.5, 1),
                                entity -> entity.isAlive() && entity.getItem().is(item)).isEmpty());
        Failure failure = null;
        if (task.status() != CoreEngine.Status.FINALIZING_DROPS && brokenTargetBlocks < task.targetCount()) {
            if (mineDenied != null) {
                failure = new Failure(TaskOutcome.PATH_FAILED, mineDenied);
            } else if (!loaded(player.blockPosition()) || (mining && cursor != null && !loaded(cursor))
                    || nextStepUnloaded(path)) {
                failure = new Failure(TaskOutcome.CHUNK_UNLOADED, "PLAYER_OR_TARGET_CHUNK_UNLOADED");
            } else if (radiusViolation || !insideRadius(player.blockPosition())
                    || (mining && cursor != null && !insideRadius(cursor))
                    || pathOutsideRadius(path, checkedPath) || pathOutsideRadius(next, checkedNext)) {
                failure = new Failure(TaskOutcome.PATH_FAILED, "MAX_RADIUS_EXCEEDED");
            } else if (item != Items.AIR && player.getInventory().getFreeSlot() < 0
                    && player.getInventory().getSlotWithRemainingSpace(new ItemStack(item)) < 0) {
                failure = new Failure(TaskOutcome.INVENTORY_FULL, "NO_SPACE_FOR_TARGET_ITEM");
            } else if (issued && !baritone.getMineProcess().isActive()) {
                failure = new Failure(TaskOutcome.PATH_FAILED, "MINE_PROCESS_ENDED_BEFORE_TARGET");
            }
        }
        checkedPath = path;
        checkedNext = next;
        return new Sample(progress, drops, failure);
    }

    private boolean pathOutsideRadius(IPathExecutor candidate, IPathExecutor checked) {
        return candidate != null && candidate != checked
                && candidate.getPath().positions().stream().anyMatch(pos -> !insideRadius(pos));
    }

    private boolean nextStepUnloaded(IPathExecutor path) {
        if (path == null) return false;
        var positions = path.getPath().positions();
        int next = path.getPosition() + 1;
        return next >= 0 && next < positions.size() && !loaded(positions.get(next));
    }

    private boolean insideRadius(BlockPos pos) {
        return origin != null && ExecutionBounds.contains(recordedHome.get(), pos) && origin.distSqr(pos) <= (double) radius * radius;
    }

    private boolean loaded(BlockPos pos) {
        return client.level.getChunkSource().hasChunk(SectionPos.blockToSectionCoord(pos.getX()),
                SectionPos.blockToSectionCoord(pos.getZ()));
    }
}
