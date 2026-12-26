package dev.mcaicore.fabric;

import baritone.api.Settings;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.world.level.block.Block;

/**
 * Client-thread-only scoped Baritone settings manager.
 *
 * <p>Snapshots global Baritone settings once before applying temporary overrides,
 * restores them idempotently on exit or ownership transfer, and never persists
 * temporary overrides to disk.
 *
 * <p>Every field referenced in {@link BaritoneSettingsAccess} is verified against
 * the pinned Baritone Fabric API.
 */
final class BaritoneSettingsScope {
    static final int MAX_FALL_HEIGHT_NO_WATER_LIMIT = 3;
    static final int MAX_FALL_HEIGHT_BUCKET_LIMIT = 3;

    enum Owner { NONE, C4_NATIVE, GUARD }

    record SprintSettings(boolean allowSprint, boolean sprintAscends,
                          boolean sprintInWater, boolean sprintJumping) { }

    /** Minimal abstraction over Baritone global settings for deterministic unit testing. */
    interface SettingsAccess {
        boolean allowBreak();
        void allowBreak(boolean v);
        default List<Block> allowBreakAnyway() { return List.of(); }
        default void allowBreakAnyway(List<Block> v) { }
        boolean allowPlace();
        void allowPlace(boolean v);
        boolean allowPlaceInFluidsSource();
        void allowPlaceInFluidsSource(boolean v);
        boolean allowPlaceInFluidsFlow();
        void allowPlaceInFluidsFlow(boolean v);
        boolean backfill();
        void backfill(boolean v);
        boolean autoTool();
        void autoTool(boolean v);
        boolean allowInventory();
        void allowInventory(boolean v);
        boolean rightClickContainerOnArrival();
        void rightClickContainerOnArrival(boolean v);
        boolean enterPortal();
        void enterPortal(boolean v);
        boolean disconnectOnArrival();
        void disconnectOnArrival(boolean v);
        boolean chatControl();
        void chatControl(boolean v);
        boolean chatControlAnyway();
        void chatControlAnyway(boolean v);
        boolean allowDiagonalDescend();
        void allowDiagonalDescend(boolean v);
        boolean allowDiagonalAscend();
        void allowDiagonalAscend(boolean v);
        boolean allowParkour();
        void allowParkour(boolean v);
        boolean allowParkourAscend();
        void allowParkourAscend(boolean v);
        boolean allowParkourPlace();
        void allowParkourPlace(boolean v);
        boolean allowWaterBucketFall();
        void allowWaterBucketFall(boolean v);
        boolean allowDownward();
        void allowDownward(boolean v);
        boolean allowVines();
        void allowVines(boolean v);
        boolean allowSprint();
        void allowSprint(boolean v);
        boolean sprintAscends();
        void sprintAscends(boolean v);
        boolean sprintInWater();
        void sprintInWater(boolean v);
        boolean sprintJumping();
        void sprintJumping(boolean v);
        boolean allowSwimming();
        void allowSwimming(boolean v);
        boolean assumeWalkOnWater();
        void assumeWalkOnWater(boolean v);
        boolean assumeWalkOnLava();
        void assumeWalkOnLava(boolean v);
        boolean assumeStep();
        void assumeStep(boolean v);
        boolean assumeSafeWalk();
        void assumeSafeWalk(boolean v);
        boolean strictLiquidCheck();
        void strictLiquidCheck(boolean v);
        boolean replantCrops();
        void replantCrops(boolean v);
        boolean replantNetherWart();
        void replantNetherWart(boolean v);
        boolean mineScanDroppedItems();
        void mineScanDroppedItems(boolean v);
        int maxFallHeightNoWater();
        void maxFallHeightNoWater(int v);
        int maxFallHeightBucket();
        void maxFallHeightBucket(int v);
    }

    /** Direct adapter over Baritone 1.20.0 {@link Settings}. Never writes to disk. */
    static final class BaritoneSettingsAccess implements SettingsAccess {
        private final Settings s;

        BaritoneSettingsAccess(Settings settings) {
            this.s = Objects.requireNonNull(settings, "settings");
        }

        @Override public boolean allowBreak() { return s.allowBreak.value; }
        @Override public void allowBreak(boolean v) { s.allowBreak.value = v; }
        @Override public List<Block> allowBreakAnyway() { return s.allowBreakAnyway.value; }
        @Override public void allowBreakAnyway(List<Block> v) { s.allowBreakAnyway.value = new ArrayList<>(v); }
        @Override public boolean allowPlace() { return s.allowPlace.value; }
        @Override public void allowPlace(boolean v) { s.allowPlace.value = v; }
        @Override public boolean allowPlaceInFluidsSource() { return s.allowPlaceInFluidsSource.value; }
        @Override public void allowPlaceInFluidsSource(boolean v) { s.allowPlaceInFluidsSource.value = v; }
        @Override public boolean allowPlaceInFluidsFlow() { return s.allowPlaceInFluidsFlow.value; }
        @Override public void allowPlaceInFluidsFlow(boolean v) { s.allowPlaceInFluidsFlow.value = v; }
        @Override public boolean backfill() { return s.backfill.value; }
        @Override public void backfill(boolean v) { s.backfill.value = v; }
        @Override public boolean autoTool() { return s.autoTool.value; }
        @Override public void autoTool(boolean v) { s.autoTool.value = v; }
        @Override public boolean allowInventory() { return s.allowInventory.value; }
        @Override public void allowInventory(boolean v) { s.allowInventory.value = v; }
        @Override public boolean rightClickContainerOnArrival() { return s.rightClickContainerOnArrival.value; }
        @Override public void rightClickContainerOnArrival(boolean v) { s.rightClickContainerOnArrival.value = v; }
        @Override public boolean enterPortal() { return s.enterPortal.value; }
        @Override public void enterPortal(boolean v) { s.enterPortal.value = v; }
        @Override public boolean disconnectOnArrival() { return s.disconnectOnArrival.value; }
        @Override public void disconnectOnArrival(boolean v) { s.disconnectOnArrival.value = v; }
        @Override public boolean chatControl() { return s.chatControl.value; }
        @Override public void chatControl(boolean v) { s.chatControl.value = v; }
        @Override public boolean chatControlAnyway() { return s.chatControlAnyway.value; }
        @Override public void chatControlAnyway(boolean v) { s.chatControlAnyway.value = v; }
        @Override public boolean allowDiagonalDescend() { return s.allowDiagonalDescend.value; }
        @Override public void allowDiagonalDescend(boolean v) { s.allowDiagonalDescend.value = v; }
        @Override public boolean allowDiagonalAscend() { return s.allowDiagonalAscend.value; }
        @Override public void allowDiagonalAscend(boolean v) { s.allowDiagonalAscend.value = v; }
        @Override public boolean allowParkour() { return s.allowParkour.value; }
        @Override public void allowParkour(boolean v) { s.allowParkour.value = v; }
        @Override public boolean allowParkourAscend() { return s.allowParkourAscend.value; }
        @Override public void allowParkourAscend(boolean v) { s.allowParkourAscend.value = v; }
        @Override public boolean allowParkourPlace() { return s.allowParkourPlace.value; }
        @Override public void allowParkourPlace(boolean v) { s.allowParkourPlace.value = v; }
        @Override public boolean allowWaterBucketFall() { return s.allowWaterBucketFall.value; }
        @Override public void allowWaterBucketFall(boolean v) { s.allowWaterBucketFall.value = v; }
        @Override public boolean allowDownward() { return s.allowDownward.value; }
        @Override public void allowDownward(boolean v) { s.allowDownward.value = v; }
        @Override public boolean allowVines() { return s.allowVines.value; }
        @Override public void allowVines(boolean v) { s.allowVines.value = v; }
        @Override public boolean allowSprint() { return s.allowSprint.value; }
        @Override public void allowSprint(boolean v) { s.allowSprint.value = v; }
        @Override public boolean sprintAscends() { return s.sprintAscends.value; }
        @Override public void sprintAscends(boolean v) { s.sprintAscends.value = v; }
        @Override public boolean sprintInWater() { return s.sprintInWater.value; }
        @Override public void sprintInWater(boolean v) { s.sprintInWater.value = v; }
        @Override public boolean sprintJumping() { return s.sprintJumping.value; }
        @Override public void sprintJumping(boolean v) { s.sprintJumping.value = v; }
        @Override public boolean allowSwimming() { return s.allowSwimming.value; }
        @Override public void allowSwimming(boolean v) { s.allowSwimming.value = v; }
        @Override public boolean assumeWalkOnWater() { return s.assumeWalkOnWater.value; }
        @Override public void assumeWalkOnWater(boolean v) { s.assumeWalkOnWater.value = v; }
        @Override public boolean assumeWalkOnLava() { return s.assumeWalkOnLava.value; }
        @Override public void assumeWalkOnLava(boolean v) { s.assumeWalkOnLava.value = v; }
        @Override public boolean assumeStep() { return s.assumeStep.value; }
        @Override public void assumeStep(boolean v) { s.assumeStep.value = v; }
        @Override public boolean assumeSafeWalk() { return s.assumeSafeWalk.value; }
        @Override public void assumeSafeWalk(boolean v) { s.assumeSafeWalk.value = v; }
        @Override public boolean strictLiquidCheck() { return s.strictLiquidCheck.value; }
        @Override public void strictLiquidCheck(boolean v) { s.strictLiquidCheck.value = v; }
        @Override public boolean replantCrops() { return s.replantCrops.value; }
        @Override public void replantCrops(boolean v) { s.replantCrops.value = v; }
        @Override public boolean replantNetherWart() { return s.replantNetherWart.value; }
        @Override public void replantNetherWart(boolean v) { s.replantNetherWart.value = v; }
        @Override public boolean mineScanDroppedItems() { return s.mineScanDroppedItems.value; }
        @Override public void mineScanDroppedItems(boolean v) { s.mineScanDroppedItems.value = v; }
        @Override public int maxFallHeightNoWater() { return s.maxFallHeightNoWater.value; }
        @Override public void maxFallHeightNoWater(int v) { s.maxFallHeightNoWater.value = v; }
        @Override public int maxFallHeightBucket() { return s.maxFallHeightBucket.value; }
        @Override public void maxFallHeightBucket(int v) { s.maxFallHeightBucket.value = v; }
    }

    private record Snapshot(
            boolean allowBreak, List<Block> allowBreakAnyway, boolean allowPlace, boolean allowPlaceInFluidsSource,
            boolean allowPlaceInFluidsFlow, boolean backfill, boolean autoTool,
            boolean allowInventory, boolean rightClickContainerOnArrival, boolean enterPortal,
            boolean disconnectOnArrival, boolean chatControl, boolean chatControlAnyway,
            boolean allowDiagonalDescend, boolean allowDiagonalAscend, boolean allowParkour, boolean allowParkourAscend, boolean allowParkourPlace,
            boolean allowWaterBucketFall, boolean allowDownward, boolean allowVines,
            boolean allowSprint, boolean sprintAscends, boolean sprintInWater,
            boolean sprintJumping, boolean allowSwimming, boolean assumeWalkOnWater, boolean assumeWalkOnLava,
            boolean assumeStep, boolean assumeSafeWalk, boolean strictLiquidCheck,
            boolean replantCrops, boolean replantNetherWart, boolean mineScanDroppedItems,
            int maxFallHeightNoWater, int maxFallHeightBucket) {

        static Snapshot capture(SettingsAccess s) {
            return new Snapshot(
                    s.allowBreak(), List.copyOf(s.allowBreakAnyway()), s.allowPlace(), s.allowPlaceInFluidsSource(),
                    s.allowPlaceInFluidsFlow(), s.backfill(), s.autoTool(),
                    s.allowInventory(), s.rightClickContainerOnArrival(), s.enterPortal(),
                    s.disconnectOnArrival(), s.chatControl(), s.chatControlAnyway(),
                    s.allowDiagonalDescend(), s.allowDiagonalAscend(), s.allowParkour(), s.allowParkourAscend(), s.allowParkourPlace(),
                    s.allowWaterBucketFall(), s.allowDownward(), s.allowVines(),
                    s.allowSprint(), s.sprintAscends(), s.sprintInWater(), s.sprintJumping(), s.allowSwimming(),
                    s.assumeWalkOnWater(), s.assumeWalkOnLava(),
                    s.assumeStep(), s.assumeSafeWalk(), s.strictLiquidCheck(),
                    s.replantCrops(), s.replantNetherWart(), s.mineScanDroppedItems(),
                    s.maxFallHeightNoWater(), s.maxFallHeightBucket());
        }

        void applyTo(SettingsAccess s) {
            s.allowBreak(allowBreak);
            s.allowBreakAnyway(allowBreakAnyway);
            s.allowPlace(allowPlace);
            s.allowPlaceInFluidsSource(allowPlaceInFluidsSource);
            s.allowPlaceInFluidsFlow(allowPlaceInFluidsFlow);
            s.backfill(backfill);
            s.autoTool(autoTool);
            s.allowInventory(allowInventory);
            s.rightClickContainerOnArrival(rightClickContainerOnArrival);
            s.enterPortal(enterPortal);
            s.disconnectOnArrival(disconnectOnArrival);
            s.chatControl(chatControl);
            s.chatControlAnyway(chatControlAnyway);
            s.allowDiagonalDescend(allowDiagonalDescend);
            s.allowDiagonalAscend(allowDiagonalAscend);
            s.allowParkour(allowParkour);
            s.allowParkourAscend(allowParkourAscend);
            s.allowParkourPlace(allowParkourPlace);
            s.allowWaterBucketFall(allowWaterBucketFall);
            s.allowDownward(allowDownward);
            s.allowVines(allowVines);
            s.allowSprint(allowSprint);
            s.sprintAscends(sprintAscends);
            s.sprintInWater(sprintInWater);
            s.sprintJumping(sprintJumping);
            s.allowSwimming(allowSwimming);
            s.assumeWalkOnWater(assumeWalkOnWater);
            s.assumeWalkOnLava(assumeWalkOnLava);
            s.assumeStep(assumeStep);
            s.assumeSafeWalk(assumeSafeWalk);
            s.strictLiquidCheck(strictLiquidCheck);
            s.replantCrops(replantCrops);
            s.replantNetherWart(replantNetherWart);
            s.mineScanDroppedItems(mineScanDroppedItems);
            s.maxFallHeightNoWater(maxFallHeightNoWater);
            s.maxFallHeightBucket(maxFallHeightBucket);
        }
    }

    private final SettingsAccess settings;
    private Snapshot snapshot;
    private Owner owner = Owner.NONE;
    private SprintSettings pendingGuardSprint;
    private boolean openTravel;
    private boolean allowSwim;
    private int fallLimit = MAX_FALL_HEIGHT_NO_WATER_LIMIT;

    BaritoneSettingsScope(SettingsAccess settings) {
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    Owner owner() { return owner; }
    boolean isScoped() { return snapshot != null; }
    boolean liveAllowSprint() { return settings.allowSprint(); }

    /**
     * Safely applies user Baritone sprint settings according to current scope ownership:
     * <ul>
     *   <li>{@link Owner#NONE}: updates all four Baritone sprint settings immediately.</li>
     *   <li>{@link Owner#C4_NATIVE}: updates the restore snapshot for all four settings and
     *       applies sprint and eligible surface sprint changes live, preserving the C4
     *       clamp on sprint tricks until the leg finishes.</li>
     *   <li>{@link Owner#GUARD}: defers live Baritone mutations until Guard releases control.</li>
     * </ul>
     */
    void applyUserSprintSettings(SprintSettings user) {
        Objects.requireNonNull(user, "user");
        if (owner == Owner.GUARD) {
            pendingGuardSprint = user;
            return;
        }
        if (owner == Owner.C4_NATIVE && snapshot != null) {
            snapshot = new Snapshot(
                    snapshot.allowBreak(), snapshot.allowBreakAnyway(), snapshot.allowPlace(), snapshot.allowPlaceInFluidsSource(),
                    snapshot.allowPlaceInFluidsFlow(), snapshot.backfill(), snapshot.autoTool(),
                    snapshot.allowInventory(), snapshot.rightClickContainerOnArrival(), snapshot.enterPortal(),
                    snapshot.disconnectOnArrival(), snapshot.chatControl(), snapshot.chatControlAnyway(),
                    snapshot.allowDiagonalDescend(), snapshot.allowDiagonalAscend(), snapshot.allowParkour(), snapshot.allowParkourAscend(), snapshot.allowParkourPlace(),
                    snapshot.allowWaterBucketFall(), snapshot.allowDownward(), snapshot.allowVines(),
                    user.allowSprint(), user.sprintAscends(), user.sprintInWater(), user.sprintJumping(),
                    snapshot.allowSwimming(), snapshot.assumeWalkOnWater(), snapshot.assumeWalkOnLava(),
                    snapshot.assumeStep(), snapshot.assumeSafeWalk(), snapshot.strictLiquidCheck(),
                    snapshot.replantCrops(), snapshot.replantNetherWart(), snapshot.mineScanDroppedItems(),
                    snapshot.maxFallHeightNoWater(), snapshot.maxFallHeightBucket());
            settings.allowSprint(user.allowSprint());
            settings.sprintInWater(waterSprint(snapshot));
            return;
        }
        applySprintToSettings(user);
    }

    private void applySprintToSettings(SprintSettings user) {
        settings.allowSprint(user.allowSprint());
        settings.sprintAscends(user.sprintAscends());
        settings.sprintInWater(user.sprintInWater());
        settings.sprintJumping(user.sprintJumping());
    }

    /**
     * Snapshots settings once (if not already snapshotted) and applies safe C4 native navigation overrides.
     * Fails closed if Guard currently owns the settings scope.
     */
    boolean acquireForC4Native() {
        return acquireForC4Native(false);
    }

    boolean acquireForC4Native(boolean reversible) {
        return acquireForC4Native(reversible, false);
    }

    boolean acquireForC4Native(boolean reversible, boolean travel) {
        return acquireForC4Native(reversible, travel, travel);
    }

    boolean acquireForC4Native(boolean reversible, boolean travel, boolean allowSwimming) {
        if (owner == Owner.GUARD) return false;
        if (snapshot == null) {
            snapshot = Snapshot.capture(settings);
        }
        owner = Owner.C4_NATIVE;
        openTravel = travel;
        allowSwim = allowSwimming;
        fallLimit = reversible ? 1 : MAX_FALL_HEIGHT_NO_WATER_LIMIT;
        try {
            applySafeNavigationProfile(snapshot);
            if (!verifySafeNavigationProfile(snapshot)) {
                restoreAll();
                return false;
            }
            return true;
        } catch (RuntimeException ex) {
            restoreAll();
            throw ex;
        }
    }

    /** Verifies that all required C4 native navigation settings are currently active. */
    boolean verifyApplied() {
        return owner == Owner.C4_NATIVE && snapshot != null && verifySafeNavigationProfile(snapshot);
    }

    /**
     * Transfers settings ownership to Guard by restoring any C4 overrides first so
     * Guard never inherits C4-only overrides.
     */
    void preemptForGuard() {
        if (owner == Owner.C4_NATIVE) {
            restoreAll();
        }
        owner = Owner.GUARD;
        openTravel = false;
        allowSwim = false;
    }

    void releaseGuard() {
        if (owner == Owner.GUARD) {
            SprintSettings deferred = pendingGuardSprint;
            pendingGuardSprint = null;
            restoreAll();
            if (deferred != null) {
                applySprintToSettings(deferred);
            }
        }
    }

    boolean acquireForGuardTraversal() {
        return acquireForGuardTraversal(false);
    }

    boolean acquireForGuardTraversal(boolean allowSwimming) {
        if (owner == Owner.C4_NATIVE) return false;
        if (snapshot == null) snapshot = Snapshot.capture(settings);
        owner = Owner.GUARD;
        openTravel = false;
        allowSwim = allowSwimming;
        fallLimit = MAX_FALL_HEIGHT_NO_WATER_LIMIT;
        try {
            applySafeNavigationProfile(snapshot);
            if (verifySafeNavigationProfile(snapshot)) return true;
            releaseGuard();
            return false;
        } catch (RuntimeException ex) {
            releaseGuard();
            throw ex;
        }
    }

    /** Idempotent restore for C4 native navigation. Leaves Guard ownership untouched. */
    void restoreIfOwnedByC4() {
        if (owner == Owner.C4_NATIVE) {
            restoreAll();
        }
    }

    /** Unconditionally restores snapshotted settings idempotently and clears ownership. */
    void restoreAll() {
        Snapshot saved = snapshot;
        snapshot = null;
        owner = Owner.NONE;
        openTravel = false;
        allowSwim = false;
        if (saved != null) {
            saved.applyTo(settings);
        }
    }

    // Let Baritone sprint on surface crossings only when both preferences permit it.
    // Keep recovery routes starting in water and Guard routes conservative.
    private boolean waterSprint(Snapshot base) {
        return owner == Owner.C4_NATIVE && !allowSwim && base.allowSprint() && base.sprintInWater();
    }

    private void applySafeNavigationProfile(Snapshot base) {
        // Disable autonomous breaking, placement, tool switching, inventory manipulation,
        // container interaction, portal traversal, auto-disconnect, conflicting chat control,
        // and unapproved risky movements while preserving existing hazard limits.
        settings.allowBreak(false);
        settings.allowBreakAnyway(List.of());
        settings.allowPlace(false);
        settings.allowPlaceInFluidsSource(false);
        settings.allowPlaceInFluidsFlow(false);
        settings.backfill(false);
        settings.autoTool(false);
        settings.allowInventory(false);
        settings.rightClickContainerOnArrival(false);
        settings.enterPortal(false);
        settings.disconnectOnArrival(false);
        settings.chatControl(false);
        settings.chatControlAnyway(false);
        settings.allowDiagonalDescend(openTravel && !allowSwim);
        settings.allowDiagonalAscend(openTravel && !allowSwim);
        settings.allowParkour(openTravel);
        settings.allowParkourAscend(openTravel && fallLimit > 1);
        settings.allowParkourPlace(false);
        settings.allowWaterBucketFall(false);
        settings.allowDownward(false);
        settings.allowVines(false);
        // Preserve the player's native sprint preference. Let Baritone choose
        // sprinting from the path and hunger, without enabling sprint tricks.
        settings.allowSprint(base.allowSprint());
        settings.sprintAscends(false);
        settings.sprintInWater(waterSprint(base));
        settings.sprintJumping(false);
        settings.allowSwimming(allowSwim);
        settings.assumeWalkOnWater(false);
        settings.assumeWalkOnLava(false);
        settings.assumeStep(false);
        settings.assumeSafeWalk(false);
        settings.strictLiquidCheck(true);
        settings.replantCrops(false);
        settings.replantNetherWart(false);
        settings.mineScanDroppedItems(false);
        settings.maxFallHeightNoWater(Math.min(base.maxFallHeightNoWater(), fallLimit));
        settings.maxFallHeightBucket(Math.min(base.maxFallHeightBucket(), MAX_FALL_HEIGHT_BUCKET_LIMIT));
    }

    private boolean verifySafeNavigationProfile(Snapshot base) {
        return !settings.allowBreak() && settings.allowBreakAnyway().isEmpty()
                && !settings.allowPlace()
                && !settings.allowPlaceInFluidsSource()
                && !settings.allowPlaceInFluidsFlow()
                && !settings.backfill()
                && !settings.autoTool()
                && !settings.allowInventory()
                && !settings.rightClickContainerOnArrival()
                && !settings.enterPortal()
                && !settings.disconnectOnArrival()
                && !settings.chatControl()
                && !settings.chatControlAnyway()
                && settings.allowDiagonalDescend() == (openTravel && !allowSwim)
                && settings.allowDiagonalAscend() == (openTravel && !allowSwim)
                && settings.allowParkour() == openTravel
                && settings.allowParkourAscend() == (openTravel && fallLimit > 1)
                && !settings.allowParkourPlace()
                && !settings.allowWaterBucketFall()
                && !settings.allowDownward()
                && !settings.allowVines()
                && settings.allowSprint() == base.allowSprint()
                && !settings.sprintAscends()
                && settings.sprintInWater() == waterSprint(base)
                && !settings.sprintJumping()
                && settings.allowSwimming() == allowSwim
                && !settings.assumeWalkOnWater()
                && !settings.assumeWalkOnLava()
                && !settings.assumeStep()
                && !settings.assumeSafeWalk()
                && settings.strictLiquidCheck()
                && !settings.replantCrops()
                && !settings.replantNetherWart()
                && !settings.mineScanDroppedItems()
                && settings.maxFallHeightNoWater() == Math.min(base.maxFallHeightNoWater(), fallLimit)
                && settings.maxFallHeightBucket() == Math.min(base.maxFallHeightBucket(), MAX_FALL_HEIGHT_BUCKET_LIMIT);
    }
}
