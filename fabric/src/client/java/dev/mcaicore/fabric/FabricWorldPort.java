package dev.mcaicore.fabric;

import dev.mcaicore.Flight;

import baritone.api.IBaritone;
import dev.mcaicore.fabric.C3PhysicalInput.UseOwner;
import baritone.api.utils.RotationUtils;
import baritone.api.utils.RayTraceUtils;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.utils.input.Input;
import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.AirEscapePlanner;
import dev.mcaicore.CoreEngine.GuardMode;
import dev.mcaicore.FabricAdapterPolicy;
import dev.mcaicore.SafeAnchorPolicy;
import dev.mcaicore.GuardPlan;
import dev.mcaicore.GuardRoutePolicy;
import dev.mcaicore.GuardPort;
import dev.mcaicore.SafetyReading;
import dev.mcaicore.SurvivalGuard;
import dev.mcaicore.autonomy.FoodPolicy;
import dev.mcaicore.autonomy.HostileThreatPolicy;
import dev.mcaicore.autonomy.HostileThreatPolicy.HostileObservation;
import dev.mcaicore.autonomy.HostileThreatPolicy.Snapshot;
import dev.mcaicore.autonomy.LocalEscape;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Client-thread-only Stage B world adapter. Concrete Minecraft/Baritone API calls
 * are collected here, not spread across the domain. Not yet game-validated.
 */
public final class FabricWorldPort implements GuardPort {
    private static final Logger LOG = LoggerFactory.getLogger("MinecraftAICore");
    private final Minecraft client;
    private final IBaritone baritone;
    private final BaritonePauseProcess pause;
    private final java.util.function.Supplier<AiCoreConfig> configSupplier;
    final C3PhysicalInput.GuiPresses guiPresses = new C3PhysicalInput.GuiPresses();
    private GuardPlan plan = GuardPlan.SAFE;
    private boolean safetyRestored;
    private boolean returnRequested;
    private boolean guardRouteIssued;
    private GoalBlock guardLookGoal;
    private int lastTravelLookTick = -1;
    private boolean retreatRouteActive;
    private boolean rescueRouteActive;
    private boolean retreatRecoveryPending;
    private BlockPos guardRouteDestination;
    private static final int MAX_SEEK_AIR_ATTEMPTS = 3;
    private final C3PhysicalInput.UseOverride useInput = new C3PhysicalInput.UseOverride();
    private LocalPlayer guiFoodUser;
    private int eatTicks;
    private int lastFoodDuringEat = -1;
    private boolean eatTimedOut;
    private int lastFoodAtEatTimeout = -1;
    private boolean loggedNegativeAir;
    private boolean airSearchFailed;
    private long nextHostileRetreatProbe;
    MeleeExecutor melee;
    private BlockPos lastPursuer;
    private int lastPursuerEntityId = -1;
    private long pursuerSeen;
    private float lastObservedHealth = Float.NaN;
    private long rearHitTick = Long.MIN_VALUE;
    private int lastRearAttackerId = -1;
    private long packSeen = -1;
    private HostileThreatPolicy.Pursuit pursuit = HostileThreatPolicy.Pursuit.NONE;
    private Snapshot threats = new Snapshot(Long.MIN_VALUE, List.of());
    private LocalEscape.Lane emergencyLane;
    private long nextLaneProbe;
    private long routeStarted;
    private final MovementWindow retreatMovement = new MovementWindow();
    private final EscapeCourse escapeCourse = new EscapeCourse();
    private long nextFootingProbe, nextUphillProbe;
    private boolean emergencyForward;
    private boolean emergencyJump;
    private boolean meleeBackstep;
    private int blastCoverAttempts;
    private long blastCoverWindowStart;
    private boolean waterJump;
    private final ContactEpisode contact = new ContactEpisode();
    private long nextShoreProbe, counterUntil, nextCounter;
    private long lastBankSwim = -1;
    private BlockPos shore;
    private int counterId = -1;
    private int defenseTarget = -1;
    private long defendUntil;
    private long duelDeadline;
    private float defenseHp, defenseEnemyHp;
    private int blockedAim;
    private long lastStrike;
    private long retreatUntil;
    private boolean blastRoute;
    private double hostileRouteBestDistSq = Double.MAX_VALUE;
    private int hostileRouteStartY = Integer.MIN_VALUE;
    private long hostileRouteLastProgressTick = Long.MIN_VALUE;
    private double hostileRouteBestThreatDistSq;
    private float hostileRouteStartHealth = Float.MAX_VALUE;
    private final java.util.Map<BlockPos, Long> failedHostileRetreats = new java.util.LinkedHashMap<>();
    private final java.util.Map<BlockPos, Long> failedFirstSteps = new java.util.LinkedHashMap<>();
    private final java.util.Map<Integer, Long> failedEscapeSectors = new java.util.LinkedHashMap<>();
    private BlockPos failedSectorOrigin;
    private final FabricAdapterPolicy.SeekAirEpisode seekAirEpisode =
            new FabricAdapterPolicy.SeekAirEpisode(MAX_SEEK_AIR_ATTEMPTS);
    private LocalPlayer lastSeenPlayer;
    private BlockPos lastSeekAirPos;
    private double lastDistanceToTargetSqr = Double.MAX_VALUE;
    private final FabricAdapterPolicy.BoundedDiagnosticTrace diagnosticTrace =
            new FabricAdapterPolicy.BoundedDiagnosticTrace(64);
    private String lastDiagnosticLine = "";
    private BlockPos home;
    private BlockPos safeAnchor;
    private final java.util.ArrayDeque<BlockPos> dryTrail = new java.util.ArrayDeque<>();
    private Runnable onCancelNativeNav = () -> { };
    private Runnable onGuardReleased = () -> { };
    private BooleanSupplier acquireGuardRouteScope = () -> false;
    private Predicate<Boolean> acquireGuardRouteScopeWithSwim = allowSwim -> acquireGuardRouteScope.getAsBoolean();
    private ClientWorldProtection protection;
    private Predicate<BlockPos> unfinishedMiningCell = p -> false;
    private Consumer<String> guardBlockSpendListener = id -> { };
    private int inWaterTicks;
    private InteractionHand shieldHand;
    private LocalPlayer shieldUser;
    private long shieldUntilTick;
    private long nextTacticalPlaceTick;
    private long nextCaveSealTick;

    public FabricWorldPort(Minecraft client, IBaritone baritone, BaritonePauseProcess pause) {
        this(client, baritone, pause, () -> AiCoreConfig.defaults().withBackgroundAutonomy(false).withOpenScreenAutonomy(false));
    }

    FabricWorldPort(Minecraft client, IBaritone baritone, BaritonePauseProcess pause,
                    C4ExecutionSettings executionSettings) {
        this(client, baritone, pause, () -> AiCoreConfig.defaults()
                .withBackgroundAutonomy(executionSettings.backgroundAutonomy())
                .withOpenScreenAutonomy(executionSettings.openScreenAutonomy()));
    }

    FabricWorldPort(Minecraft client, IBaritone baritone, BaritonePauseProcess pause,
                    java.util.function.Supplier<AiCoreConfig> configSupplier) {
        this.client = client;
        this.baritone = baritone;
        this.pause = pause;
        this.configSupplier = configSupplier != null ? configSupplier : AiCoreConfig::defaults;
    }

    void onNativeNavLifecycle(Runnable preemptNativeNav, Runnable guardReleased) {
        this.onCancelNativeNav = preemptNativeNav != null ? preemptNativeNav : () -> { };
        this.onGuardReleased = guardReleased != null ? guardReleased : () -> { };
    }

    void onGuardRouteScope(BooleanSupplier acquire) {
        acquireGuardRouteScope = acquire;
        acquireGuardRouteScopeWithSwim = allowSwim -> acquire.getAsBoolean();
    }

    void onGuardRouteScope(Predicate<Boolean> acquire) {
        acquireGuardRouteScopeWithSwim = acquire != null ? acquire : allowSwim -> false;
    }

    void configureProtection(ClientWorldProtection protection) {
        this.protection = protection;
    }

    void configureUnfinishedMiningCheck(Predicate<BlockPos> check) {
        this.unfinishedMiningCell = check != null ? check : p -> false;
    }

    void configureGuardBlockSpendListener(Consumer<String> listener) {
        this.guardBlockSpendListener = listener != null ? listener : id -> { };
    }

    /** Called on disconnect and every level transition, even when reusing CoreEngine. */
    public void clearLevelScopedState() {
        stopAllMovement();
        clearLevelReferences();
    }

    void resetAfterLifeChange(boolean dimensionChanged, boolean guardOwnedControl) {
        if (guardOwnedControl || guardRouteIssued) {
            stopAllMovement();
        } else {
            try {
                releaseSwimUpOverride();
            } finally {
                releaseFoodUseKey();
                long call1 = Flight.attempt("FabricWorldPort.setPaused", "paused", false);
                pause.setPaused(false);
                Flight.returned("FabricWorldPort.setPaused", call1);
                resetStoppedMovement();
            }
        }
        if (dimensionChanged) clearLevelReferences();
        else clearLifeReferences();
    }

    void onSpatialDiscontinuity(boolean guardActive) {
        if (guardActive || guardRouteIssued) stopAllMovement();
        safeAnchor = null;
        returnRequested = false;
        clearLifeReferences();
    }

    private void clearLevelReferences() {
        home = null;
        safeAnchor = null;
        clearLifeReferences();
    }

    private void clearLifeReferences() {
        releaseBackstep();
        contact.clear();
        escapeCourse.clear();
        nextFootingProbe = nextUphillProbe = 0;
        lastBankSwim = -1;
        clearRetreatFailures();
        releaseWaterJump();
        dryTrail.clear();
        nextHostileRetreatProbe = 0;
        lastPursuer = null;
        lastPursuerEntityId = -1;
        lastObservedHealth = Float.NaN;
        rearHitTick = Long.MIN_VALUE;
        lastRearAttackerId = -1;
        packSeen = -1;
        pursuit = HostileThreatPolicy.Pursuit.NONE;
        threats = new Snapshot(Long.MIN_VALUE, List.of());
        if (melee != null) melee.reset();
        safetyRestored = false;
        lastSeenPlayer = null;
        eatTimedOut = false;
        lastFoodAtEatTimeout = -1;
        loggedNegativeAir = false;
        returnRequested = false;
        inWaterTicks = 0;
        nextTacticalPlaceTick = 0;
        nextCaveSealTick = 0;
        releaseShieldGuard();
    }

    /** Called ONLY by local UI/key handler. Not exposed on the AI bridge. */
    public boolean setHomeFromLocalUser() {
        return setHomeFromLocalUser(null);
    }

    /** Called ONLY by local UI/key handler. Not exposed on the AI bridge. */
    public boolean setHomeFromLocalUser(Consumer<String> rejection) {
        if (client.player == null || client.level == null) {
            if (rejection != null) rejection.accept("LEVEL_OR_PLAYER_MISSING");
            return false;
        }
        BlockPos candidate = client.player.blockPosition();
        String groundFailure = validateHomeGround(candidate, client.player.onGround());
        if (groundFailure != null) {
            LOG.warn("MCAICORE home_rejected reason={} location={}", groundFailure, candidate);
            if (rejection != null) rejection.accept(groundFailure);
            return false;
        }
        if (!isSafeAnchor(candidate, reason -> {
            LOG.warn("MCAICORE home_rejected reason={} location={}", reason, candidate);
            if (rejection != null) rejection.accept(reason);
        })) {
            return false;
        }
        home = candidate.immutable();
        return true;
    }

    static String validateHomeGround(boolean onGround, boolean loaded, boolean floorAir,
                                     boolean floorCollisionSolid, boolean floorFaceSturdy,
                                     boolean floorFluidEmpty, boolean floorLeaf, boolean floorHazardous) {
        if (!onGround) return "NOT_ON_GROUND";
        if (!loaded) return "HOME_CHUNK_UNLOADED";
        if (floorAir || !floorCollisionSolid) return "NO_FLOOR_COLLISION";
        if (floorLeaf) return "LEAF_GROUND";
        if (!floorFluidEmpty || floorHazardous || !floorFaceSturdy) return "UNSUPPORTED_GROUND";
        return null;
    }

    String validateHomeGround(BlockPos origin, boolean onGround) {
        if (client.level == null || client.player == null) return "LEVEL_OR_PLAYER_MISSING";
        BlockPos floor = origin.below();
        boolean loaded = isChunkLoaded(origin) && isChunkLoaded(floor);
        if (!loaded) return validateHomeGround(onGround, false, false, false, false, false, false, false);
        var state = client.level.getBlockState(floor);
        return validateHomeGround(
                onGround,
                true,
                state.isAir(),
                !state.getCollisionShape(client.level, floor).isEmpty(),
                state.isFaceSturdy(client.level, floor, Direction.UP),
                state.getFluidState().isEmpty(),
                state.is(BlockTags.LEAVES),
                state.is(Blocks.MAGMA_BLOCK));
    }
    public void requestLocalReturnHome() {
        // A local F10 while already at the home position is not a new request.
        returnRequested = !isAtVerifiedHome();
    }

    /** Called once BEFORE GuardV1.readSafety(), never as part of the sensor. */
    public void onConnectedTick() {
        // A backstep is valid for one input tick. Never carry it into another plan.
        releaseBackstep();
        completeLocalReturnIfAtHome();
        if (client.player != null && client.player.isInWater()) {
            inWaterTicks++;
        } else {
            inWaterTicks = 0;
        }
        if (isPlayerDeadOrRespawned() || (isGuiOpen() && !isAutonomousScreen()) || isManualInputDown()) {
            releaseEmergencyStep();
            releaseWaterJump();
            releaseSwimUpOverride();
            releaseBow(false);
            releaseShieldGuard();
            releaseFoodUseKey();
        } else if (isGuiOpen() || !isWindowActive() || !usingOwnedShield()) {
            releaseShieldGuard();
        }
        lastSeenPlayer = client.player;
    }

    public int seekAirAttempts() { return seekAirEpisode.attempts(); }
    public boolean isGuardRouteIssued() { return guardRouteIssued; }
    public java.util.List<String> recentTrace(int maxCount) { return diagnosticTrace.recent(maxCount); }
    BlockPos recordedHome() { return home; }
    boolean hasVerifiedHome() { return home != null && isSafeAnchor(home, null); }
    boolean isHomeCandidate(BlockPos pos) {
        return validateHomeGround(pos, true) == null && isSafeAnchor(pos, null)
                && !ClientWorldProtection.isPortalBlock(client.level.getBlockState(pos))
                && !ClientWorldProtection.isPortalBlock(client.level.getBlockState(pos.above()));
    }

    boolean recordMissionHome(BlockPos pos) {
        if (home != null || client.player == null || !client.player.onGround()
                || !client.player.blockPosition().equals(pos) || !isHomeCandidate(pos)) return false;
        home = pos.immutable();
        return true;
    }
    boolean isAtVerifiedHomeNow() { return isAtVerifiedHome(); }
    boolean isReturnHomeRequested() { return returnRequested; }
    GuardPlan currentGuardPlan() { return plan; }

    /** Records a bounded diagnostic snapshot for offline replay (no unbounded per-tick logging). */
    public String recordDiagnosticSnapshot(long controlEpoch, GuardPlan currentPlan) {
        if (client.player == null) return "";
        var p = client.player;
        int rawAir = p.getAirSupply();
        int mappedAir = FabricAdapterPolicy.sanitizeAir(rawAir);
        String baritoneState = "goalActive=" + baritone.getCustomGoalProcess().isActive()
                + ",pathing=" + baritone.getPathingBehavior().isPathing()
                + ",issued=" + guardRouteIssued;
        String line = FabricAdapterPolicy.BoundedDiagnosticTrace.format(
                rawAir, mappedAir, p.getHealth(), p.getFoodData().getFoodLevel(),
                p.isEyeInFluid(FluidTags.WATER), currentPlan, controlEpoch, baritoneState);
        diagnosticTrace.record(line);
        lastDiagnosticLine = line;
        return line;
    }

    private boolean isAtVerifiedHome() {
        return home != null && client.player != null && isSafeAnchor(home, null)
                && home.distSqr(client.player.blockPosition()) <= 9;
    }

    private void completeLocalReturnIfAtHome() {
        if (returnRequested && isAtVerifiedHome()) returnRequested = false;
    }

    @Override public Map<String, Integer> inventorySnapshot() {
        Map<String,Integer> counts = new HashMap<>();
        if (client.player == null) return counts;
        var inv = client.player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty()) {
                String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                counts.merge(id, stack.getCount(), Integer::sum);
            }
        }
        return counts;
    }

    @Override public int inventoryCount(String itemId) {
        if (client.player == null || itemId == null) return 0;
        var id = net.minecraft.resources.Identifier.tryParse(itemId);
        if (id == null || !id.toString().equals(itemId)) return 0;
        var item = BuiltInRegistries.ITEM.getOptional(id).orElse(null);
        if (item == null || item == Items.AIR) return 0;
        var inv = client.player.getInventory();
        int count = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var stack = inv.getItem(i);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    @Override public boolean hasUsablePickaxe() {
        if (client.player == null) return false;
        var inv = client.player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.is(ItemTags.PICKAXES)
                    && (!s.isDamageableItem() || s.getDamageValue() < s.getMaxDamage() - 1)) {
                return true;
            }
        }
        return false;
    }

    @Override public SafetyReading readSafety() {
        if (client.player == null || client.level == null) {
            return new SafetyReading(false, false, false, 0, 300, 0, false,
                    false, returnRequested, false, false, false);
        }
        var player = client.player;
        BlockPos pos = player.blockPosition();
        boolean lavaNear = false;
        for (int dx = -1; dx <= 1 && !lavaNear; dx++) {
            for (int dy = -1; dy <= 1 && !lavaNear; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (client.level.getFluidState(pos.offset(dx, dy, dz)).is(FluidTags.LAVA)) {
                        lavaNear = true;
                        break;
                    }
                }
            }
        }
        // Revalidate any remembered anchor before using it: terrain, fluids and
        // hostile mobs can change after the original observation.
        if (safeAnchor != null && !isSafeAnchor(safeAnchor, null)) safeAnchor = null;
        if (!lavaNear && player.onGround() && player.getAirSupply() > 180
                && validatedAnchor(pos, safeAnchor, p -> isSafeAnchor(p, null))) {
            safeAnchor = pos.immutable();
            if (dryTrail.isEmpty() || dryTrail.peekFirst().distSqr(pos) >= 4) {
                dryTrail.addFirst(safeAnchor);
                if (dryTrail.size() > 24) dryTrail.removeLast();
            }
        }
        int rawAir = player.getAirSupply();
        int rawMaxAir = player.getMaxAirSupply();
        int rawFood = player.getFoodData().getFoodLevel();
        if (!FabricAdapterPolicy.isReliableReading(rawMaxAir, rawFood, player.getHealth())) {
            throw new IllegalStateException("Unreliable safety sensor reading: maxAir="
                    + rawMaxAir + " food=" + rawFood + " health=" + player.getHealth());
        }
        if (rawAir < 0) {
            if (!loggedNegativeAir) {
                LOG.warn("MCAICORE sensor_normalized field=air raw={} mapped=0", rawAir);
                loggedNegativeAir = true;
            }
        } else {
            loggedNegativeAir = false;
        }
        int eatThreshold = configSupplier.get().autoEatFoodThreshold();
        if (eatTimedOut && (rawFood > eatThreshold || rawFood != lastFoodAtEatTimeout)) {
            eatTimedOut = false;
        }
        boolean hasFood = !eatTimedOut && selectBestPlayerFood(player, rawFood).found();
        boolean verifiedHome = validatedAnchor(home, safeAnchor, p -> isSafeAnchor(p, null));
        boolean atHome = verifiedHome && home.distSqr(pos) <= 9;
        int air = FabricAdapterPolicy.sanitizeAir(rawAir);
        int maxAir = FabricAdapterPolicy.sanitizeMaxAir(rawMaxAir);
        return new SafetyReading(true, player.isInLava(), lavaNear,
                air, maxAir,
                rawFood, hasFood,
                hasUsablePickaxe(), returnRequested,
                verifiedHome, atHome, safeAnchor != null || verifiedHome);
    }

    // Only use a proof freshly obtained inside the same readSafety call.
    static boolean validatedAnchor(BlockPos cell, BlockPos fresh, Predicate<BlockPos> check) {
        return cell != null && (cell.equals(fresh) || check.test(cell));
    }

    static boolean keepCreeperDistance(List<HostileObservation> observations) {
        for (var m : observations) {
            if (m.creeper() && m.hasLineOfSight() && m.distanceSq() <= 64) return true;
        }
        return false;
    }

    private boolean finishingBlastEscape() {
        if (!emergencyForward && !blastRoute) return false;
        for (var m : threats.observations()) {
            double margin = m.blastRadius() + 2;
            if (m.creeperIgnitedOrSwelling() && m.distanceSq() <= margin * margin) return true;
        }
        return false;
    }

    public SurvivalGuard.Reading readSurvival() {
        SafetyReading safety = readSafety();
        if (!safety.connected()) return new SurvivalGuard.Reading(safety, false, false, 0, false, false);
        var player = client.player;
        ItemStack tool = player.getMainHandItem();
        boolean mining = baritone.getMineProcess().isActive()
                || (client.gameMode != null && client.gameMode.isDestroying());
        boolean criticalTool = mining && !UniversalGoalExecution.canKeepMining(tool);
        var previous = threats;
        threats = observeHostiles(player);
        long nowTick = threats.tick();
        var look = player.getLookAngle();
        var rearAttacker = detectRearHit(lastObservedHealth, player.getHealth(), player.hurtTime,
                look.x, look.z, player.getX(), player.getZ(), threats.observations());
        lastObservedHealth = player.getHealth();
        if (rearAttacker != null) {
            rearHitTick = nowTick;
            lastRearAttackerId = rearAttacker.entityId();
            lastPursuer = BlockPos.containing(rearAttacker.x(), rearAttacker.y(), rearAttacker.z());
            lastPursuerEntityId = rearAttacker.entityId();
            pursuerSeen = nowTick;
            if (pursuit.id() < 0 && !rearAttacker.creeper() && !isRangedHostile(rearAttacker.entityType())) {
                pursuit = new HostileThreatPolicy.Pursuit(rearAttacker.entityId(), nowTick + 30, true, true);
            }
        }
        pursuit = pursuit.update(previous, threats, player.getX(), player.getZ());
        if (pursuit.active(nowTick)) {
            for (var mob : threats.observations()) {
                if (mob.entityId() == pursuit.id() && mob.hasLineOfSight()) {
                    lastPursuer = BlockPos.containing(mob.x(), mob.y(), mob.z());
                    lastPursuerEntityId = mob.entityId();
                    pursuerSeen = nowTick;
                    break;
                }
            }
        } else if ("HOSTILE_THREAT".equals(plan.reason())) {
            for (var mob : threats.observations()) {
                if (mob.hasLineOfSight() && mob.distanceSq() <= 64.0) {
                    lastPursuer = BlockPos.containing(mob.x(), mob.y(), mob.z());
                    lastPursuerEntityId = mob.entityId();
                    pursuerSeen = nowTick;
                    break;
                }
            }
        }
        var verdict = threats.assess(player.getHealth());
        boolean exposedToShooter = escapeCourse.exposed(threats);
        boolean intercept = !verdict.imminentThreat() && !exposedToShooter
                && !guardRouteIssued && plan.mode() != GuardMode.ACTIVE
                && player.onGround() && !player.isInWater() && !player.isInLava() && !player.isOnFire()
                && escapeCourse.intercept(previous, threats);
        if (intercept) traceThreat("course", "pack_closing");
        boolean recentRearThreat = rearHitTick >= 0 && nowTick - rearHitTick <= 15
                && threats.observations().stream().anyMatch(m -> m.entityId() == lastRearAttackerId
                        && m.distanceSq() <= 144.0);
        boolean close = threats.observations().stream().anyMatch(m -> m.hasLineOfSight()
                && !m.creeper() && !isRangedHostile(m.entityType()) && m.distanceSq() <= 12.25);
        if (contact.watching(threats.tick())) {
            var only = threats.observations().size() == 1 ? threats.observations().getFirst() : null;
            boolean separated = only != null && only.hasLineOfSight() && !only.creeper()
                    && !isRangedHostile(only.entityType()) && !verdict.imminentThreat() && !threats.crowded()
                    && player.onGround() && !player.isInWater() && player.hurtTime == 0 && !pursuit.advancing();
            contact.checkSeparation(threats.tick(), only == null ? -1 : only.entityId(),
                    only == null ? 0 : Math.sqrt(only.distanceSq()), separated);
        }
        boolean lingering = contact.observe(threats.tick(), close || pursuit.active(threats.tick()),
                player.isInWater(), player.onGround(), player.getX(), player.getZ());
        // Loss of proximity is expected while escaping. Preserve only a live
        // hostile retreat. performGuardStep revalidates the anchor each tick.
        boolean sheltered = atLocalShelter();
        // The 4.5 block trigger is not a safe hand-off distance. Once the
        // fuse stops, keep retreating on a normal path until sight or contact breaks.
        boolean blastMargin = finishingBlastEscape();
        boolean pursuedByCreeper = "HOSTILE_THREAT".equals(plan.reason())
                && keepCreeperDistance(threats.observations());
        boolean completingRetreat = guardRouteIssued && retreatRouteActive && !blastRoute
                && "HOSTILE_THREAT".equals(plan.reason()) && guardRouteDestination != null
                && !reachedGuardRouteDestination() && hostileRouteBusy(threats.tick())
                && (escapeCourse.needsLanding(threats.tick())
                    || retainRetreat(guardRouteDestination, home, sheltered, threats.tick() - routeStarted));
        return new SurvivalGuard.Reading(safety, player.isOnFire(),
                player.isEyeInFluid(FluidTags.WATER), player.getHealth(), criticalTool,
                verdict.imminentThreat() || exposedToShooter || intercept || recentRearThreat
                        || lingering || completingRetreat || blastMargin || pursuedByCreeper,
                threats.escapeBudget() != Integer.MAX_VALUE || blastMargin, sheltered);
    }

    static boolean retainRetreat(BlockPos destination, BlockPos home, boolean sheltered, long age) {
        // An issued HOME retreat has an explicit arrival contract. An opportunistic
        // escape may stop short only after sustained separation at a revalidated anchor.
        return destination.equals(home) || !sheltered || age < 60;
    }

    private boolean atLocalShelter() {
        var player = client.player;
        // readSafety just revalidated the remembered anchor, including floor, ledges and mobs.
        return player != null && player.onGround() && !player.isInWater() && !player.isInLava()
                && player.hurtTime == 0 && player.getAirSupply() > 180
                && player.blockPosition().equals(safeAnchor) && safeFromThreats(safeAnchor)
                && threats.observations().stream().noneMatch(HostileObservation::hasLineOfSight);
    }

    static HostileObservation detectRearHit(float prevHp, float curHp, int hurtTime,
                                            double lookX, double lookZ, double playerX, double playerZ,
                                            List<HostileObservation> observations) {
        boolean tookHit = (Float.isFinite(prevHp) && curHp < prevHp - 0.1f) || hurtTime >= 7;
        if (!tookHit || observations == null || observations.isEmpty()) return null;
        double lookLen = Math.hypot(lookX, lookZ);
        if (lookLen < 1e-4) return null;
        double lx = lookX / lookLen, lz = lookZ / lookLen;
        HostileObservation best = null;
        for (var mob : observations) {
            if (mob.distanceSq() > 36.0) continue;
            double dx = mob.x() - playerX, dz = mob.z() - playerZ;
            double d = Math.hypot(dx, dz);
            if (d < 1e-4) continue;
            double dot = (dx * lx + dz * lz) / d;
            if (dot < 0.2 && (best == null || mob.distanceSq() < best.distanceSq())) {
                best = mob;
            }
        }
        return best;
    }

    void noteDefensiveStrike(int id) { contact.struck(id, threats.tick()); }
    void noteDefensiveKill(int id) {
        contact.confirmedDead(id);
        if (id == lastPursuerEntityId) {
            lastPursuer = null;
            lastPursuerEntityId = -1;
        }
        if (id == lastRearAttackerId) {
            lastRearAttackerId = -1;
            rearHitTick = Long.MIN_VALUE;
        }
    }

    boolean recentPack() {
        return packSeen >= 0 && threats.tick() >= packSeen && threats.tick() - packSeen <= 600;
    }

    boolean recoveringFromContact() {
        return contact.recovering(threats.tick()) || recentPursuer() != null;
    }

    BlockPos recentPursuer() {
        long age = threats.tick() - pursuerSeen;
        return lastPursuer != null && age >= 0 && age <= 400 ? lastPursuer : null;
    }

    private Snapshot observeHostiles(LocalPlayer player) {
        long now = client.level.getGameTime();
        Map<Integer, HostileObservation> previous = new HashMap<>();
        if (threats.tick() == now - 1) {
            for (var mob : threats.observations()) if (mob.creeper()) previous.put(mob.entityId(), mob);
        }
        List<HostileObservation> observed = new ArrayList<>();
        List<Entity> entities = new ArrayList<>();
        client.level.getEntities(net.minecraft.world.level.entity.EntityTypeTest.forClass(Entity.class),
                player.getBoundingBox().inflate(14), e -> e instanceof Enemy && e.isAlive(),
                entities, Snapshot.CAPACITY + 1);
        // Keep the normal scan bounded. Beyond it, only follow the already engaged mob
        // while it is still visible and running toward us.
        if (pursuit.id() >= 0 && entities.size() < Snapshot.CAPACITY) {
            var chasing = client.level.getEntity(pursuit.id());
            if (chasing instanceof Enemy && chasing.isAlive() && !entities.contains(chasing)
                    && chasing.distanceToSqr(player) <= HostileThreatPolicy.Pursuit.RELEASE_SQ
                    && player.hasLineOfSight(chasing)) entities.add(chasing);
        }
        int shooter = escapeCourse.shooter(now);
        if (shooter >= 0 && entities.size() < Snapshot.CAPACITY) {
            var known = client.level.getEntity(shooter);
            if (known instanceof Enemy && known.isAlive() && !entities.contains(known)
                    && known.distanceToSqr(player) <= EscapeCourse.RANGED_EXIT_SQ
                    && player.hasLineOfSight(known)) entities.add(known);
        }
        for (Entity entity : entities) {
            Creeper creeper = entity instanceof Creeper c ? c : null;
            boolean lit = creeper != null && (creeper.isIgnited() || creeper.getSwellDir() > 0);
            int budget = lit ? HostileThreatPolicy.fuseBudget(previous.get(entity.getId()), creeper.getSwelling(1)) : 0;
            double distance = entity.distanceToSqr(player);
            observed.add(new HostileObservation(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString(),
                    distance, creeper != null, lit, distance <= (entity.getId() == pursuit.id() ? HostileThreatPolicy.Pursuit.RELEASE_SQ
                            : shooter >= 0 && entity.getId() == shooter ? EscapeCourse.RANGED_EXIT_SQ
                            : HostileThreatPolicy.RANGED_RADIUS_SQ) && player.hasLineOfSight(entity),
                    entity.getId(), entity.getX(), entity.getY(), entity.getZ(),
                    creeper != null && creeper.isPowered(), budget));
        }
        if (Flight.enabled() && observed.stream().anyMatch(m -> !m.hasLineOfSight()))
            Flight.event("Perceived", "guard.hostile", "sourceCategory", "UNFILTERED_ENTITY_INPUT");
        return new Snapshot(now, observed);
    }

    @Override public void setSafetyRestored(boolean restored) { safetyRestored = restored; }
    @Override public boolean isGuardSafetyRestored() {
        // Two safe sensor readings alone do not finish a HARD retreat halfway
        // to its verified anchor; do not release task ownership prematurely.
        return GuardRoutePolicy.mayRestoreControl(safetyRestored, airSearchFailed,
                retreatRouteActive || retreatRecoveryPending,
                reachedGuardRouteDestination());
    }

    private boolean reachedGuardRouteDestination() {
        return client.player != null && guardRouteDestination != null
                && retreatArrival(client.player.blockPosition(), guardRouteDestination,
                        plan.mode() == GuardMode.ACTIVE && ("LOW_HEALTH".equals(plan.reason())
                                || ("HOSTILE_THREAT".equals(plan.reason()) && !blastRoute
                                    && escapeCourse.needsLanding(threats.tick()))));
    }

    static boolean retreatArrival(BlockPos position, BlockPos destination, boolean needsShelter) {
        // A cell within three blocks of a dry anchor can still be in the water,
        // exposed or too close to a mob. Let GoalBlock finish the last steps.
        return needsShelter ? position.equals(destination) : withinGuardArrivalRadius(position, destination);
    }

    private static boolean withinGuardArrivalRadius(BlockPos position, BlockPos destination) {
        return destination.distSqr(position) <= 9;
    }

    @Override public void setGuardPlan(GuardPlan next) {
        // A sensor plan can become SAFE before the previous HARD_HANDOFF route
        // reaches its verified anchor. Route ownership is sticky and separate
        // from the current plan; never decide based on reason strings.
        completeLocalReturnIfAtHome();
        if (retreatRouteActive && (guardRouteDestination == null
                || !isSafeAnchor(guardRouteDestination, null))) {
            alertNoSafeRoute("retreat destination no longer safe");
        }
        if (plan.action() == GuardPlan.Action.SEEK_AIR) releaseEmergencyStep();
        if (next.action() != GuardPlan.Action.SEEK_AIR) {
            releaseSwimUpOverride();
            seekAirEpisode.onGuardActionExit(next.action(), safetyRestored);
            if (safetyRestored) {
                airSearchFailed = false;
                rescueRouteActive = false;
            }
        }
        boolean survivalGuard = plan.mode() == GuardMode.ACTIVE || next.mode() == GuardMode.ACTIVE;
        boolean keepHostile = survivalGuard && guardRouteIssued && retreatRouteActive
                && "HOSTILE_THREAT".equals(plan.reason()) && "HOSTILE_THREAT".equals(next.reason())
                && next.mode() == GuardMode.ACTIVE && !reachedGuardRouteDestination()
                && guardRouteDestination != null && isSafeAnchor(guardRouteDestination, null);
        boolean keepRetreat = keepHostile || !survivalGuard && GuardRoutePolicy.preserveActiveRetreat(
                retreatRouteActive, next, guardRouteIssued,
                reachedGuardRouteDestination(),
                guardRouteDestination != null && isSafeAnchor(guardRouteDestination, null));
        boolean keepRescue = !survivalGuard && !safetyRestored && GuardRoutePolicy.preserveActiveRescue(
                rescueRouteActive, next, guardRouteIssued, reachedGuardRouteDestination());
        if (!keepRetreat && !keepRescue && (plan.action() != next.action()
                || (retreatRouteActive && next.action() != GuardPlan.Action.NONE))) {
            if (guardRouteIssued) {
                if (survivalGuard) cancelBaritoneRouteImmediately("guard_plan_changed");
                else cancelBaritoneRoute("guard_plan_changed");
            }
            guardRouteIssued = false;
            guardRouteDestination = null;
            retreatRouteActive = false;
            rescueRouteActive = false;
            if (next.action() != GuardPlan.Action.NONE) retreatRecoveryPending = false;
            airSearchFailed = false;
            lastSeekAirPos = null;
            lastDistanceToTargetSqr = Double.MAX_VALUE;
            releaseFoodUseKey();
        }
        if ("HOSTILE_THREAT".equals(plan.reason()) && !"HOSTILE_THREAT".equals(next.reason())) {
            endHostileResponse("plan_changed:" + next.reason());
            onGuardReleased.run();
        }
        if (next.mode() == GuardMode.HARD_HANDOFF) {
            releaseFoodUseKey();
        }
        // Always update plan, including intermediate SOFT_PAUSE and SAFE.
        // A hard rescue route may continue while this field is Action.NONE.
        plan = next;
        if (next.action() == GuardPlan.Action.RETURN_HOME) returnRequested = true;
        if (next.mode() == GuardMode.ACTIVE
                && next.action() == GuardPlan.Action.HALT_AND_ALERT) {
            LOG.warn("MCAICORE guard_unresolved reason={}", next.reason());
        }
        if (keepRetreat || keepRescue || next.mode() != GuardMode.SOFT_PAUSE) {
            long call2 = Flight.attempt("FabricWorldPort.setPaused", "paused", false);
            pause.setPaused(false);
            Flight.returned("FabricWorldPort.setPaused", call2);
        }
    }

    @Override public void stopTaskMovement() {
        onCancelNativeNav.run();
        releaseSwimUpOverride();
        releaseShieldGuard();
        long call3 = Flight.attempt("FabricWorldPort.setPaused", "paused", false);
        pause.setPaused(false);
        Flight.returned("FabricWorldPort.setPaused", call3);
        releaseFoodUseKey();
        // At this call boundary Guard has not started its own route yet.
        // Cancel pending task/other non-Guard Baritone navigation physically.
        if (!guardRouteIssued) {
            cancelBaritoneRoute("stop_task_movement");
        }
    }

    @Override public void pauseTaskMovement() {
        long call4 = Flight.attempt("FabricWorldPort.setPaused", "paused", true);
        pause.setPaused(true);
        Flight.returned("FabricWorldPort.setPaused", call4);
    }

    @Override public void resumeOrReplanTaskMovement() {
        releaseEmergencyStep();
        releaseWaterJump();
        releaseSwimUpOverride();
        releaseShieldGuard();
        releaseFoodUseKey();
        long call5 = Flight.attempt("FabricWorldPort.setPaused", "paused", false);
        pause.setPaused(false);
        Flight.returned("FabricWorldPort.setPaused", call5);
        if (guardRouteIssued) {
            // Never let a finished rescue goal continue under TASK ownership.
            cancelBaritoneRoute("guard_release_cancel_rescue");
        }
        onGuardReleased.run();
        guardRouteIssued = false;
        retreatMovement.clear();
        retreatRouteActive = false;
        rescueRouteActive = false;
        retreatRecoveryPending = false;
        guardRouteDestination = null;
        airSearchFailed = false;
        seekAirEpisode.resetOnReleaseOrEmergency();
        lastSeekAirPos = null;
        lastDistanceToTargetSqr = Double.MAX_VALUE;
        plan = GuardPlan.SAFE;
        // HARD_HANDOFF cannot reconstruct the original task until Stage C.
        // Domain status may say RUNNING; it does NOT mean task navigation resumed.
    }

    @Override public void stopAllMovement() {
        try {
            try {
                try {
                    onCancelNativeNav.run();
                    releaseBow(false);
                    releaseSwimUpOverride();
                } finally {
                    releaseFoodUseKey();
                }
            } finally {
                try {
                    long call6 = Flight.attempt("FabricWorldPort.setPaused", "paused", false);
                    pause.setPaused(false);
                    Flight.returned("FabricWorldPort.setPaused", call6);
                } finally {
                    cancelBaritoneRouteImmediately("stop_all_movement");
                }
            }
        } finally {
            onGuardReleased.run();
            resetStoppedMovement();
        }
    }

    private void resetStoppedMovement() {
        endHostileResponse("control_released");
        guardRouteIssued = false;
        retreatRouteActive = false;
        rescueRouteActive = false;
        retreatRecoveryPending = false;
        guardRouteDestination = null;
        airSearchFailed = false;
        seekAirEpisode.resetOnReleaseOrEmergency();
        lastSeekAirPos = null;
        lastDistanceToTargetSqr = Double.MAX_VALUE;
        plan = GuardPlan.SAFE;
        returnRequested = false;
    }

    private TravelLook pathLook(baritone.api.pathing.path.IPathExecutor path, boolean walking) {
        var p = client.player;
        if (p == null || !p.isAlive() || p.isSpectator()
                || !isWindowActive() || isGuiOpen() || client.isPaused() || isManualInputDown()
                || client.gameMode == null || client.gameMode.isDestroying() || p.isUsingItem()
                || emergencyForward || (melee != null && melee.hasAim(p.tickCount))
                || path != baritone.getPathingBehavior().getCurrent()) return null;
        var input = baritone.getInputOverrideHandler();
        if (input.isInputForcedDown(Input.CLICK_LEFT) || input.isInputForcedDown(Input.CLICK_RIGHT)) return null;
        if (walking) {
            var motion = p.hurtTime > 0 || p.isInWater() ? Vec3.ZERO : p.getDeltaMovement();
            return TravelLook.walk(path.getPath().positions(), path.getPosition(), p.getX(), p.getZ(),
                    p.getYRot(), p.getXRot(), motion.x, motion.z);
        }
        return TravelLook.sample(path.getPath().positions(), path.getPosition(), p.getX(), p.getY(),
                p.getZ(), p.getYRot(), p.getXRot());
    }

    // onGround also holds when just a sliver of the player is still on
    // the ledge. Do not pause a recovery step or a coasting departure.
    static boolean stableFooting(double x, double y, double z, double vx, double vz,
                                 java.util.function.Predicate<BlockPos> floor) {
        return stableFooting(x, y, z, vx, vz, floor, ignored -> false);
    }

    static boolean stableFooting(double x, double y, double z, double vx, double vz,
                                 java.util.function.Predicate<BlockPos> floor,
                                 java.util.function.Predicate<BlockPos> shallows) {
        if (Math.hypot(vx, vz) > .09 || y != Math.floor(y)) return false;
        // On ordinary floors friction <= .65 gives a glide < 3 times
        // horizontal velocity. Require a contact patch throughout that
        // envelope, and at most one dry step under the remaining corners.
        double drift = 3 * Math.max(Math.abs(vx), Math.abs(vz));
        double outer = .30 + drift, inner = .25 - drift;
        boolean full = true, contact = false, bank = false;
        for (int a = -1; a <= 1; a += 2) for (int b = -1; b <= 1; b += 2) {
            var edge = BlockPos.containing(x + a * outer, y - 1, z + b * outer);
            if (!floor.test(edge)) {
                if (!floor.test(edge.below())) {
                    if (!shallows.test(edge)) return false;
                    bank = true;
                }
                full = false;
            }
            if (inner > 0 && !contact)
                contact = floor.test(BlockPos.containing(x + a * inner, y - 1, z + b * inner));
        }
        if (bank) {
            // Water is never support. Allow the outer edge to overhang a
            // single source block only if the centre and its full coast
            // envelope, plus a margin, stay entirely on solid dry ground.
            double margin = .1 + drift;
            for (int a = -1; a <= 1; a += 2) for (int b = -1; b <= 1; b += 2) {
                if (!floor.test(BlockPos.containing(x + a * margin, y - 1, z + b * margin))) return false;
            }
        }
        return full || contact;
    }

    private boolean stableFooting() {
        var p = client.player;
        if (p == null || !p.onGround() || p.isInWater() || p.isPassenger() || client.level == null) return false;
        var v = p.getDeltaMovement();
        return stableFooting(p.getX(), p.getY(), p.getZ(), v.x, v.z, pos -> {
            if (!isChunkLoaded(pos)) return false;
            var state = client.level.getBlockState(pos);
            var feet = client.level.getBlockState(pos.above());
            return state.getFluidState().isEmpty() && !PickupTerrain.hazard(state)
                    && feet.getFluidState().isEmpty() && !PickupTerrain.hazard(feet)
                    && state.isCollisionShapeFullBlock(client.level, pos) && state.getBlock().getFriction() <= .65f;
        }, pos -> isChunkLoaded(pos) && client.level.getBlockState(pos).is(Blocks.WATER)
                && client.level.getFluidState(pos).isSource()
                && PickupTerrain.walkable(client, new dev.mcaicore.C4SegmentedRoute.Point(
                        pos.getX(), pos.getY(), pos.getZ())));
    }

    boolean needsTurn(baritone.api.pathing.path.IPathExecutor path) {
        var p = client.player;
        if (!stableFooting()) return false;
        var look = pathLook(path, true);
        // Wait down to about 32 degrees of heading error at TravelLook's
        // easing rate. The process also has a strict age and cursor bound.
        return look != null && Math.abs(look.yaw() - p.getYRot()) >= 6;
    }

    NativeBaritoneNavigator.Alignment alignDeparture(float bearing) {
        return alignStationary(bearing, false);
    }

    NativeBaritoneNavigator.Alignment alignShelf(float bearing) {
        return alignStationary(bearing, true);
    }

    private NativeBaritoneNavigator.Alignment alignStationary(float bearing, boolean shelf) {
        // Skipping a preview is fine for a path. A contact step requires positive clearance.
        var skipped = shelf ? NativeBaritoneNavigator.Alignment.DENIED : NativeBaritoneNavigator.Alignment.READY;
        var p = client.player;
        if (p == null || !p.isAlive() || p.isSpectator() || p.isPassenger() || isManualInputDown()
                || client.isPaused() || client.gameMode == null) return NativeBaritoneNavigator.Alignment.DENIED;
        // An open screen or another action owns its own look. Preserve the
        // existing autonomy settings and do not initiate an extra turn.
        if (!isWindowActive() || isGuiOpen() || client.gameMode.isDestroying() || p.isUsingItem()
                || emergencyForward || (melee != null && melee.hasAim(p.tickCount)))
            return skipped;
        var input = baritone.getInputOverrideHandler();
        if (input.isInputForcedDown(Input.CLICK_LEFT) || input.isInputForcedDown(Input.CLICK_RIGHT))
            return skipped;
        if (!stableFooting()) return skipped;
        if (p.tickCount != lastTravelLookTick) {
            var look = shelf ? TravelLook.shelf(p.getYRot(), p.getXRot(), bearing)
                    : TravelLook.align(p.getYRot(), p.getXRot(), bearing);
            lastTravelLookTick = p.tickCount;
            long call = Flight.attempt("FabricWorldPort.travelLook");
            p.setYRot(look.yaw());
            p.setXRot(look.pitch());
            Flight.returned("FabricWorldPort.travelLook", call);
        }
        return Math.abs(Math.IEEEremainder((double) bearing - p.getYRot(), 360)) > (shelf ? .1 : 40)
                ? NativeBaritoneNavigator.Alignment.TURNING : NativeBaritoneNavigator.Alignment.READY;
    }

    void facePath(baritone.api.pathing.path.IPathExecutor path) { facePath(path, false); }

    void facePath(baritone.api.pathing.path.IPathExecutor path, boolean walking) {
        var p = client.player;
        if (p == null || p.tickCount == lastTravelLookTick) return;
        var look = pathLook(path, walking);
        if (look == null) return;
        lastTravelLookTick = p.tickCount;
        long call = Flight.attempt("FabricWorldPort.travelLook");
        p.setYRot(look.yaw());
        p.setXRot(look.pitch());
        Flight.returned("FabricWorldPort.travelLook", call);
    }

    @Override public void performGuardStep() {
        releaseBow(false);
        if (client.player == null || client.level == null) return;
        if (retreatRouteActive && guardRouteIssued) {
            if (guardRouteDestination == null || !isSafeAnchor(guardRouteDestination, null)) {
                if ("HOSTILE_THREAT".equals(plan.reason())) traceThreat("route", "destination_invalidated");
                alertNoSafeRoute("retreat destination no longer safe");
            } else if (reachedGuardRouteDestination()) {
                if ("HOSTILE_THREAT".equals(plan.reason())) traceThreat("route", "arrived");
                // Reaching a verified anchor, not an intermediate SAFE sensor,
                // finishes retreat. This also covers IDLE Guard rescues.
                cancelBaritoneRoute("retreat_destination_reached");
                guardRouteIssued = false;
                retreatRouteActive = false;
                retreatRecoveryPending = false;
                guardRouteDestination = null;
                // SurvivalGuard sends a plan only on transition. Do not lose the
                // applied plan when a route ends but the sensor still asks for recovery.
                if (plan.mode() != GuardMode.ACTIVE) plan = GuardPlan.SAFE;
                else if ("LOW_HEALTH".equals(plan.reason()) && !atLocalShelter()) {
                    recordFailedHostileRetreat(client.player.blockPosition(), threats.tick(), 120);
                }
            }
        }
        if (retreatRecoveryPending && !guardRouteIssued
                && plan.action() == GuardPlan.Action.NONE) {
            // A previously safe anchor was revoked mid-route. A new verified
            // destination can be attempted on subsequent ticks, never the old
            // cancelled goal without revalidation.
            BlockPos preferred = verifiedRetreatAnchor(false);
            if (preferred != null) requestGuardRoute(preferred);
            else alertNoSafeRoute("no verified retreat destination for retry");
        }
        switch (plan.action()) {
            case NONE -> releaseFoodUseKey();
            case HALT_AND_ALERT -> {
                releaseFoodUseKey();
                if (plan.mode() == GuardMode.ACTIVE && "HOSTILE_THREAT".equals(plan.reason())) {
                    respondToHostiles();
                }
                if (plan.mode() != GuardMode.ACTIVE) {
                    long call7 = Flight.attempt("FabricWorldPort.clearAllKeys");
                    baritone.getInputOverrideHandler().clearAllKeys();
                    Flight.returned("FabricWorldPort.clearAllKeys", call7);
                }
            }
            case PROTECT_TOOL -> {
                if (client.gameMode != null && client.gameMode.isDestroying()) {
                    long call8 = Flight.attempt("FabricWorldPort.stopDestroyBlock");
                    client.gameMode.stopDestroyBlock();
                    Flight.returned("FabricWorldPort.stopDestroyBlock", call8);
                }
            }
            case EAT_FOOD -> attemptEatFromHotbar();
            case RETREAT_TO_SAFE_ANCHOR, ESCAPE_LAVA, RETREAT -> {
                boolean activeSurvivalGuard = plan.mode() == GuardMode.ACTIVE;
                if (activeSurvivalGuard && ("HOSTILE_THREAT".equals(plan.reason())
                        || (hasHostileThreat() && !safeFromThreats(client.player.blockPosition())))) {
                    respondToHostiles();
                    break;
                }
                if (activeSurvivalGuard && "LOW_HEALTH".equals(plan.reason())
                        && (isAtVerifiedHome() || (client.player.getFoodData().getFoodLevel() >= 18 && atLocalShelter()))
                        && (!hasHostileThreat() || safeFromThreats(client.player.blockPosition()))) {
                    // At a verified anchor, hold quietly while vanilla natural regeneration
                    // restores health (never trip alertNoSafeRoute with requireMovement=true at HOME).
                    if (guardRouteIssued) {
                        cancelBaritoneRoute("low_health_holding_at_anchor");
                        guardRouteIssued = false;
                        retreatRouteActive = false;
                        guardRouteDestination = null;
                    }
                    airSearchFailed = false;
                    break;
                }
                if (activeSurvivalGuard && "LOW_HEALTH".equals(plan.reason())) {
                    recoverAtDryAnchor();
                    break;
                }
                if (guardRouteIssued || (activeSurvivalGuard && airSearchFailed)) break;
                BlockPos preferred = verifiedRetreatAnchor(activeSurvivalGuard);
                if (preferred != null) requestGuardRoute(preferred);
                else alertNoSafeRoute(activeSurvivalGuard
                        ? "no verified retreat anchor outside arrival radius: " + plan.reason()
                        : "no verified safe retreat anchor");
            }
            case RETURN_HOME -> {
                if (home != null && isSafeAnchor(home, null)) {
                    if (home.distSqr(client.player.blockPosition()) <= 9) returnRequested = false;
                    else requestGuardRoute(home);
                } else alertNoSafeRoute("home is absent or unsafe");
            }
            case SEEK_AIR -> {
                releaseEmergencyStep();
                if (plan.mode() == GuardMode.ACTIVE && airSearchFailed) break;
                BlockPos curPos = client.player.blockPosition();
                int curAir = FabricAdapterPolicy.sanitizeAir(client.player.getAirSupply());
                boolean submerged = client.player.isEyeInFluid(FluidTags.WATER);
                boolean moved = lastSeekAirPos != null && !lastSeekAirPos.equals(curPos);
                lastSeekAirPos = curPos.immutable();

                boolean baritoneBusy = baritone.getCustomGoalProcess().isActive()
                        || baritone.getPathingBehavior().isPathing();
                if (guardRouteIssued && !baritoneBusy) {
                    guardRouteIssued = false;
                    guardRouteDestination = null;
                    lastDistanceToTargetSqr = Double.MAX_VALUE;
                }
                double distSqr = guardRouteDestination != null
                        ? curPos.distSqr(guardRouteDestination) : Double.MAX_VALUE;
                boolean distDecreased = guardRouteDestination != null && distSqr < lastDistanceToTargetSqr;
                if (guardRouteDestination != null) {
                    lastDistanceToTargetSqr = Math.min(lastDistanceToTargetSqr, distSqr);
                }

                BlockPos vertical = findVerticalAscentTarget(curPos);
                BlockPos breathable = findNearbyAir();
                var dec = seekAirEpisode.step(new FabricAdapterPolicy.SeekAirInput(
                        curAir, submerged, moved, distDecreased,
                        guardRouteIssued, baritoneBusy,
                        vertical != null, breathable != null,
                        isManualInputDown(), isGuiOpen() && !isAutonomousScreen(),
                        isPlayerDeadOrRespawned()));

                // Strict ordering: release swim-up / cancel Baritone BEFORE switching mode.
                if (dec.releaseSwimUpFirst()) {
                    releaseSwimUpOverride();
                }
                if (dec.cancelBaritoneForVerticalEscalation()) {
                    cancelBaritoneRoute("seek_air_vertical_escalation");
                    guardRouteIssued = false;
                    guardRouteDestination = null;
                    lastDistanceToTargetSqr = Double.MAX_VALUE;
                }
                if (dec.cancelBaritoneForReroute()) {
                    cancelBaritoneRoute("seek_air_reroute");
                    guardRouteIssued = false;
                    guardRouteDestination = null;
                    lastDistanceToTargetSqr = Double.MAX_VALUE;
                }
                if (dec.issueBaritoneReroute() && breathable != null) {
                    releaseSwimUpOverride();
                    requestGuardRoute(breathable);
                }
                if (dec.holdSwimUp()) {
                    if (!guardRouteIssued) {
                        applySwimUpOverride(true);
                        // Use the breath-recovery interval to leave the water. Waiting motionless
                        // at the surface drops us back to the bottom as soon as Guard lets go.
                        if (client.player.isInWater() && !submerged && !isBaritoneDriving()) {
                            steerToBank(threats.tick(), false);
                        }
                    }
                } else {
                    releaseSwimUpOverride();
                }
                if (dec.issueHaltAndAlert()) {
                    releaseSwimUpOverride();
                    alertNoSafeRoute("seek_air_no_viable_escape");
                }
            }
        }
    }

    private void recoverAtDryAnchor() {
        long now = threats.tick();
        var feet = client.player.blockPosition();
        if (guardRouteIssued) {
            double distance = feet.distSqr(guardRouteDestination);
            if (distance < lastDistanceToTargetSqr) {
                lastDistanceToTargetSqr = distance;
                hostileRouteLastProgressTick = now;
            }
            if (hostileRouteBusy(now) && now - hostileRouteLastProgressTick < 60
                    && safeFromThreats(guardRouteDestination)) return;
            recordFailedHostileRetreat(guardRouteDestination, now, 120);
            cancelBaritoneRouteImmediately("recovery_route_invalid_or_stalled");
            guardRouteIssued = retreatRouteActive = false;
            guardRouteDestination = null;
        }
        if (now < nextHostileRetreatProbe) return;
        nextHostileRetreatProbe = now + 20;
        Predicate<BlockPos> safe = p -> !feet.equals(p) && !isRetreatCooledDown(p, now)
                && ExecutionBounds.contains(home, p) && safeFromThreats(p) && isSafeAnchor(p, null);
        // Below the regeneration threshold, shuttling between two safe trail
        // samples cannot heal us. The guard can allow foraging at verified
        // HOME. If that path fails, retain shelter through its retry cooldown.
        boolean hungry = client.player.getFoodData().getFoodLevel() < 18;
        boolean clear = threats.observations().stream().noneMatch(HostileObservation::hasLineOfSight)
                && !threats.crowded();
        boolean sheltered = clear && atLocalShelter();
        BlockPos target = recoveryExit(feet, home, dryTrail, hungry, clear, sheltered, safe);
        if (target == null && sheltered && hungry) return;
        if (target == null) target = selectRetreatAnchor(feet, home, safeAnchor, false, safe);
        if (target == null) target = findHostileEscape(feet, now, true);
        if (target == null) target = findHostileEscape(feet, now, false);
        if (target == null) alertNoSafeRoute("no verified dry recovery anchor");
        else startHostileRoute(target, false);
    }

    static BlockPos recoveryExit(BlockPos feet, BlockPos home, Iterable<BlockPos> trail,
                                 boolean hungry, boolean clear, boolean sheltered, Predicate<BlockPos> safe) {
        if (hungry && clear) {
            if (home != null && !feet.equals(home) && safe.test(home)) return home;
            if (sheltered) return null;
        }
        return recentExit(feet, trail, safe);
    }

    private BlockPos verifiedRetreatAnchor(boolean requireMovement) {
        return selectRetreatAnchor(client.player.blockPosition(), home, safeAnchor,
                requireMovement, p -> isSafeAnchor(p, null)
                        && (threats.tick() != client.level.getGameTime() || safeFromThreats(p)));
    }

    boolean unsafeToPackTable(BlockPos table) {
        if (!hasHostileThreat()) return false;
        // A mob in a sealed cavity does not forbid work from a dry position.
        // Never start a recovery walk while a hostile is nearby.
        var p = client.player;
        return p == null || !p.onGround() || p.isInWater() || p.hurtTime > 0
                || contact.recovering(threats.tick()) || threats.crowded()
                || table.distSqr(p.blockPosition()) > 12
                || threats.observations().stream().anyMatch(m -> m.urgent()
                        || m.hasLineOfSight() || m.distanceSq() <= 9);
    }

    boolean hasHostileThreat() {
        return threats != null && !threats.observations().isEmpty();
    }

    void traceThreat(String event, String detail) {
        diagnosticTrace.guardEvent(threats.tick(), event, detail);
        LOG.info("MCAICORE guard_{} tick={} {}", event, threats.tick(), detail);
    }

    private void releaseBackstep() {
        if (!meleeBackstep) return;
        long call = Flight.attempt("FabricWorldPort.setInputForceState", "back", false);
        baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_BACK, false);
        Flight.returned("FabricWorldPort.setInputForceState", call);
        meleeBackstep = false;
    }

    private void releaseEmergencyStep() {
        releaseBackstep();
        if (emergencyForward || emergencyJump) {
            var input = baritone.getInputOverrideHandler();
            if (emergencyForward) {
                input.setInputForceState(Input.MOVE_FORWARD, false);
                input.setInputForceState(Input.SPRINT, false);
                emergencyForward = false;
            }
            if (emergencyJump) {
                if (!waterJump && !seekAirEpisode.isSwimUpOverrideActive()) {
                    input.setInputForceState(Input.JUMP, false);
                }
                emergencyJump = false;
            }
        }
    }

    private void endHostileResponse(String reason) {
        releaseWaterJump();
        shore = null;
        lastBankSwim = -1;
        nextShoreProbe = counterUntil = nextCounter = 0;
        counterId = -1;
        if ("HOSTILE_THREAT".equals(plan.reason()) || emergencyForward || blastRoute) {
            traceThreat("recovery", reason + " route=" + guardRouteIssued);
        }
        releaseEmergencyStep();
        releaseShieldGuard();
        emergencyLane = null;
        defenseTarget = -1;
        defendUntil = retreatUntil = 0;
        nextLaneProbe = nextHostileRetreatProbe = 0;
        blastRoute = false;
        hostileRouteBestDistSq = Double.MAX_VALUE;
        hostileRouteStartY = Integer.MIN_VALUE;
        hostileRouteLastProgressTick = Long.MIN_VALUE;
        hostileRouteBestThreatDistSq = 0.0;
        hostileRouteStartHealth = Float.MAX_VALUE;
        if (!hasHostileThreat()) {
            clearRetreatFailures();
            blastCoverAttempts = 0;
            blastCoverWindowStart = 0;
        }
    }

    private void clearRetreatFailures() {
        failedHostileRetreats.clear();
        failedFirstSteps.clear();
        failedEscapeSectors.clear();
        failedSectorOrigin = null;
    }

    static boolean preferScreenedCoverOverDistantHome(double homeDistSq, int verticalGapToHome,
                                                    boolean hasVisibleCloseThreat, boolean takingDamage) {
        return (homeDistSq > 36.0 * 36.0 || verticalGapToHome >= 12) && (hasVisibleCloseThreat || takingDamage);
    }

    static boolean shouldPreferDryShoreInWater(boolean inWater, boolean hasThreat) {
        return inWater && hasThreat;
    }

    static boolean isWaterStuck(int waterTicks) {
        return waterTicks >= 35;
    }

    static boolean isRangedHostile(String entityId) {
        return HostileThreatPolicy.isRangedHostile(entityId);
    }

    static boolean shouldDeployTacticalCover(boolean hasVisibleRangedThreat, double rangedDistSq,
                                             boolean takingDamage, boolean routePathing, long routeAgeTicks) {
        return hasVisibleRangedThreat && rangedDistSq >= 9.0 && rangedDistSq <= 256.0
                && (takingDamage || !routePathing || routeAgeTicks >= 8);
    }

    static List<BlockPos> selectTacticalCoverCells(BlockPos playerPos, double mobX, double mobY, double mobZ,
                                                   Predicate<BlockPos> canPlace) {
        if (playerPos == null || canPlace == null) return List.of();
        double dx = mobX - (playerPos.getX() + 0.5);
        double dz = mobZ - (playerPos.getZ() + 0.5);
        int sx;
        int sz;
        if (Math.abs(dx) >= Math.abs(dz)) {
            sx = dx >= 0 ? 1 : -1;
            sz = 0;
        } else {
            sx = 0;
            sz = dz >= 0 ? 1 : -1;
        }
        for (int dist = 1; dist <= 2; dist++) {
            BlockPos base = playerPos.offset(sx * dist, 0, sz * dist);
            BlockPos head = base.above();
            List<BlockPos> cells = new ArrayList<>(2);
            if (canPlace.test(base)) cells.add(base);
            if (canPlace.test(head)) cells.add(head);
            if (!cells.isEmpty()) return cells;
        }
        return List.of();
    }

    static List<BlockPos> selectCaveSealCells(BlockPos playerPos, double mobX, double mobY, double mobZ,
                                              boolean hasCeiling, double threatDistSq,
                                              Predicate<BlockPos> isSolidWall, Predicate<BlockPos> canPlace) {
        if (playerPos == null || !hasCeiling || threatDistSq < 3.24 || threatDistSq > 196.0
                || isSolidWall == null || canPlace == null) {
            return List.of();
        }
        double dx = mobX - (playerPos.getX() + 0.5);
        double dz = mobZ - (playerPos.getZ() + 0.5);
        int sx;
        int sz;
        if (Math.abs(dx) >= Math.abs(dz)) {
            sx = dx >= 0 ? 1 : -1;
            sz = 0;
        } else {
            sx = 0;
            sz = dz >= 0 ? 1 : -1;
        }
        int px = -sz;
        int pz = sx;
        for (int dist : new int[]{2, 1}) {
            if (Math.sqrt(threatDistSq) < dist + 0.75) continue;
            BlockPos base = playerPos.offset(sx * dist, 0, sz * dist);
            BlockPos left = base.offset(px, 0, pz);
            BlockPos right = base.offset(-px, 0, -pz);
            boolean narrowWalls = (isSolidWall.test(left) || isSolidWall.test(left.above()))
                    && (isSolidWall.test(right) || isSolidWall.test(right.above()));
            if (!narrowWalls) continue;
            List<BlockPos> cells = new ArrayList<>(2);
            if (canPlace.test(base)) cells.add(base);
            if (canPlace.test(base.above())) cells.add(base.above());
            if (!cells.isEmpty()) return cells;
        }
        return List.of();
    }

    private boolean hasVisibleCloseThreat() {
        return threats.observations().stream().anyMatch(o -> o.hasLineOfSight() && o.distanceSq() <= 144.0);
    }

    private boolean screenedFromVisibleThreats(BlockPos cell) {
        boolean anyVisible = false;
        double x = cell.getX() + 0.5, y = cell.getY(), z = cell.getZ() + 0.5;
        for (var mob : threats.observations()) {
            if (!mob.hasLineOfSight()) continue;
            anyVisible = true;
            if (!localTerrain.screened(mob, x, y, z)) return false;
            var entity = client.level.getEntity(mob.entityId());
            if (entity == null || !screenedRay(entity.getEyePosition(), new Vec3(x, y + 1.62, z))) return false;
        }
        return anyVisible;
    }

    private double nearestThreatDistSq() {
        double best = Double.MAX_VALUE;
        for (var o : threats.observations()) {
            best = Math.min(best, o.distanceSq());
        }
        return best == Double.MAX_VALUE ? 0.0 : best;
    }

    static int headingSector(int dx, int dz) {
        if (dx == 0 && dz == 0) return -1;
        double angle = Math.atan2(dz, dx); // -PI..PI
        int sector = (int) Math.round(angle / (Math.PI / 4.0));
        return Math.floorMod(sector, 8);
    }

    static boolean stepApproachesThreat(BlockPos step, List<HostileObservation> observations) {
        if (step == null || observations == null || observations.isEmpty()) return false;
        double x = step.getX() + 0.5, z = step.getZ() + 0.5;
        for (var m : observations) {
            if (m.hasLineOfSight() && m.distanceSq() <= 25.0
                    && m.distanceTo(x, step.getY(), z) + 0.55 < Math.sqrt(m.distanceSq())) {
                return true;
            }
        }
        return false;
    }

    static boolean sectorMatches(int candidateSector, int cooledSector, boolean highVerticalGap) {
        if (candidateSector < 0 || cooledSector < 0) return false;
        int diff = Math.abs(candidateSector - cooledSector);
        int wrap = Math.min(diff, 8 - diff);
        return highVerticalGap ? wrap <= 1 : wrap == 0;
    }

    private void recordFailedFirstStep(BlockPos origin, BlockPos firstStep, BlockPos destination, long now, long cooldownTicks) {
        if (origin == null) return;
        if (failedSectorOrigin == null || origin.distSqr(failedSectorOrigin) > 4) {
            failedEscapeSectors.clear();
            failedSectorOrigin = origin.immutable();
        }
        long until = now + cooldownTicks;
        if (firstStep != null) {
            failedFirstSteps.merge(firstStep.immutable(), until, Math::max);
            if (failedFirstSteps.size() > 24) {
                failedFirstSteps.entrySet().removeIf(e -> e.getValue() <= now);
                while (failedFirstSteps.size() > 24) {
                    failedFirstSteps.remove(failedFirstSteps.keySet().iterator().next());
                }
            }
            int stepSec = headingSector(firstStep.getX() - origin.getX(), firstStep.getZ() - origin.getZ());
            if (stepSec >= 0) failedEscapeSectors.merge(stepSec, until, Math::max);
        }
        if (destination != null) {
            int destSec = headingSector(destination.getX() - origin.getX(), destination.getZ() - origin.getZ());
            if (destSec >= 0) failedEscapeSectors.merge(destSec, until, Math::max);
        }
    }

    private boolean isFirstStepCooledDown(BlockPos step, long now) {
        if (step == null) return false;
        Long until = failedFirstSteps.get(step);
        return until != null && until > now;
    }

    private boolean isEscapeSectorCooledDown(BlockPos origin, BlockPos candidate, long now) {
        if (origin == null || candidate == null || failedSectorOrigin == null || failedEscapeSectors.isEmpty()) return false;
        if (origin.distSqr(failedSectorOrigin) > 4) {
            failedEscapeSectors.clear();
            failedSectorOrigin = null;
            return false;
        }
        int candSec = headingSector(candidate.getX() - origin.getX(), candidate.getZ() - origin.getZ());
        if (candSec < 0) return false;
        boolean highVertical = Math.abs(candidate.getY() - origin.getY()) >= 6;
        for (var e : failedEscapeSectors.entrySet()) {
            if (e.getValue() > now && sectorMatches(candSec, e.getKey(), highVertical)) return true;
        }
        return false;
    }

    private boolean hasSafeInitialStepToward(BlockPos origin, BlockPos candidate, long now) {
        if (origin == null || candidate == null) return false;
        double dx = candidate.getX() - origin.getX();
        double dz = candidate.getZ() - origin.getZ();
        double len = Math.hypot(dx, dz);
        if (len < 1.0) return true;
        double ux = dx / len, uz = dz / len;
        boolean sawWalkableToward = false;
        for (int ox = -1; ox <= 1; ox++) {
            for (int oz = -1; oz <= 1; oz++) {
                if (ox == 0 && oz == 0) continue;
                double dot = (ox * ux + oz * uz) / Math.hypot(ox, oz);
                if (dot < 0.35) continue;
                for (int oy = -1; oy <= 1; oy++) {
                    BlockPos step = origin.offset(ox, oy, oz);
                    if (!isChunkLoaded(step) || validateHomeGround(step, true) != null
                            || !isClearAnchorSpace(step) || !isClearAnchorSpace(step.above())) continue;
                    sawWalkableToward = true;
                    if (!isFirstStepCooledDown(step, now) && !stepApproachesThreat(step, threats.observations())) {
                        return true;
                    }
                }
            }
        }
        // If no walkable local step aligns toward the candidate (e.g. closed stair/vertical shaft),
        // defer only when no sector cooldown blocked it; if walkable steps all approach a threat, reject!
        return !sawWalkableToward;
    }

    private boolean allowedEscapeCandidate(BlockPos origin, BlockPos candidate, long now) {
        if (candidate == null || isRetreatCooledDown(candidate, now)) return false;
        if (isEscapeSectorCooledDown(origin, candidate, now)) return false;
        return hasSafeInitialStepToward(origin, candidate, now);
    }

    private boolean isRetreatCooledDown(BlockPos pos, long now) {
        if (pos == null) return false;
        Long until = failedHostileRetreats.get(pos);
        return until != null && until > now;
    }

    private void recordFailedHostileRetreat(BlockPos pos, long now, long cooldownTicks) {
        if (pos == null) return;
        failedHostileRetreats.merge(pos.immutable(), now + cooldownTicks, Math::max);
        if (failedHostileRetreats.size() > 32) {
            failedHostileRetreats.entrySet().removeIf(e -> e.getValue() <= now);
            while (failedHostileRetreats.size() > 32) {
                failedHostileRetreats.remove(failedHostileRetreats.keySet().iterator().next());
            }
        }
    }

    private boolean hostileRouteBusy(long now) {
        return now - routeStarted < 4 || baritone.getCustomGoalProcess().isActive()
                || baritone.getPathingBehavior().isPathing();
    }

    static boolean canFinish(float hp, float remaining, double damage, boolean isolated) {
        return isolated && hp >= 10 && damage >= 2 && remaining > 0
                && remaining <= damage * (hp >= 16 ? 3 : 2);
    }

    private boolean finishCloseThreat(long now) {
        if (melee == null || now < retreatUntil || client.player.isUsingItem()) return false;
        HostileObservation closest = null;
        for (var mob : threats.observations()) {
            if (!mob.hasLineOfSight()) continue;
            if (mob.distanceSq() > 36 && !isRangedHostile(mob.entityType())) continue;
            if (mob.creeper() || closest != null) return false;
            closest = mob;
        }
        if (closest == null || !(client.level.getEntity(closest.entityId()) instanceof LivingEntity target)
                || !melee.reachable(target)) return false;
        if (defenseTarget != -1 && (now >= defendUntil || defenseTarget != target.getId())) {
            defenseTarget = -1;
            retreatUntil = now + 40;
            return false;
        }
        if (!canFinish(client.player.getHealth(), target.getHealth(), melee.estimatedWeaponDamage(), true))
            return false;
        if (defenseTarget == -1) {
            defenseTarget = target.getId();
            defendUntil = now + 44;
            duelDeadline = now + 88;
            defenseHp = client.player.getHealth();
            defenseEnemyHp = target.getHealth();
            blockedAim = 0;
            lastStrike = -1;
        }
        boolean progress = target.getHealth() < defenseEnemyHp;
        if (progress && lastStrike >= 0) {
            // A slow axe may need three full cooldowns. Only confirmed progress buys another swing.
            defendUntil = Math.min(duelDeadline, now + 32);
            lastStrike = -1;
        }
        boolean hit = client.player.getHealth() < defenseHp;
        defenseHp = client.player.getHealth();
        defenseEnemyHp = target.getHealth();
        if (!abandonDuel(hit, progress, blockedAim, lastStrike < 0 ? 0 : now - lastStrike)) {
            var result = melee.defend(target);
            if (result == MeleeExecutor.Attempt.STRUCK) lastStrike = now;
            blockedAim = result == MeleeExecutor.Attempt.BLOCKED ? blockedAim + 1 : 0;
            if (blockedAim < 4) return true;
        }
        traceThreat("disengage", "hit=" + hit + " blocked=" + blockedAim + " strike=" + lastStrike);
        defenseTarget = -1;
        retreatUntil = now + 40;
        nextHostileRetreatProbe = now;
        return false;
    }

    static boolean abandonDuel(boolean hit, boolean progress, int blocked, long unconfirmedTicks) {
        return blocked >= 4 || (hit && !progress) || unconfirmedTicks >= 8;
    }

    static boolean preferRangedHome(BlockPos player, BlockPos anchor, List<HostileObservation> mobs,
                                     double openingGain) {
        if (!localCombatAnchor(player, anchor) || withinGuardArrivalRadius(player, anchor)
                || openingGain < 0) return false;
        boolean ranged = false;
        for (var m : mobs) {
            if (!m.hasLineOfSight()) continue;
            if (m.creeper() || !isRangedHostile(m.entityType())) return false;
            ranged = true;
        }
        return ranged;
    }

    static boolean localCombatAnchor(BlockPos player, BlockPos anchor) {
        return player.distSqr(anchor) <= 24 * 24 && Math.abs(player.getY() - anchor.getY()) <= 8;
    }

    static BlockPos recentExit(BlockPos player, Iterable<BlockPos> recent, Predicate<BlockPos> safe) {
        // Try the known walk back up the stair, which a flat +/-2 probe cannot represent.
        for (var point : recent) {
            double distance = point.distSqr(player);
            if (distance >= 100 && distance <= 24 * 24 && safe.test(point)) return point;
        }
        return null;
    }

    private void interruptEscape(String reason) {
        releaseEmergencyStep();
        if (!guardRouteIssued) return;
        cancelBaritoneRouteImmediately(reason);
        guardRouteIssued = retreatRouteActive = blastRoute = false;
        guardRouteDestination = null;
    }

    static boolean backstepClear(LocalEscape.Terrain terrain, double x, double y, double z, float yaw,
                                 double mobX, double mobZ) {
        double angle = Math.toRadians(yaw);
        double dx = Math.sin(angle), dz = -Math.cos(angle);
        double range = Math.hypot(mobX - x, mobZ - z);
        if (range < .25 || range > 2.45 || (x - mobX) * dx + (z - mobZ) * dz < .8 * range)
            return false;
        // Reserve braking space before pressing back. A stair, drop or water
        // invalidates even a short tap. Terrain checks the full player footprint.
        for (int i = 0; i <= 4; i++) {
            if (!terrain.canWalk(x + dx * i * .25, y, z + dz * i * .25)) return false;
        }
        return true;
    }

    private void makeSpace(HostileObservation mob) {
        var p = client.player;
        if (!p.onGround() || p.isInWater() || p.isInLava() || p.isOnFire() || isBaritoneDriving()
                || guardRouteIssued || threats.observations().stream().anyMatch(other ->
                    other.entityId() != mob.entityId() && other.hasLineOfSight() && other.distanceSq() <= 100)
                || !backstepClear(localTerrain, p.getX(), p.getY(), p.getZ(), p.getYRot(), mob.x(), mob.z()))
            return;
        long call = Flight.attempt("FabricWorldPort.setInputForceState", "back", true);
        baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_BACK, true);
        Flight.returned("FabricWorldPort.setInputForceState", call);
        meleeBackstep = true;
    }

    private boolean reserveFinishingStrike(long now, HostileObservation mob) {
        return melee != null && mob.hasLineOfSight() && !mob.creeper() && !isRangedHostile(mob.entityType())
                && !threats.crowded() && threats.escapeBudget() == Integer.MAX_VALUE
                && threats.observations().stream().noneMatch(other -> other.entityId() != mob.entityId()
                        && other.hasLineOfSight() && other.distanceSq() <= 100)
                && client.level.getEntity(mob.entityId()) instanceof LivingEntity target
                && contact.keepWeapon(now, mob.entityId(), mob.distanceSq(), client.player.getHealth(),
                        target.getHealth(), melee.estimatedWeaponDamage());
    }

    private boolean holdAfterKnockback(long now) {
        var p = client.player;
        if (melee == null || !contact.watching(now) || guardRouteIssued || p.isUsingItem()
                || p.isOnFire() || p.isInLava()) return false;
        int nearby = 0;
        HostileObservation only = null;
        for (var m : threats.observations()) {
            if (!m.hasLineOfSight() || m.distanceSq() > 100) continue;
            nearby++;
            only = m;
        }
        // Keep the crosshair on a single attacker during the short attack recovery.
        // Do not restart navigation between punches at a shallow water edge.
        if (only != null && nearby == 1 && now < nextCounter && p.getHealth() >= 14
                && p.hurtTime == 0 && p.getAirSupply() >= 250 && !p.isUnderWater()
                && (p.onGround() || p.isInWater()) && !only.creeper() && !isRangedHostile(only.entityType())
                && contact.exchanging(now, only.entityId(), only.distanceSq())) {
            releaseEmergencyStep();
            return true;
        }
        if (only == null || !contact.continueDuel(now, only.entityId(), only.distanceSq(), p.getHealth(),
                nearby, p.onGround() && !p.isInWater(), "minecraft:zombie".equals(only.entityType()) || "minecraft:husk".equals(only.entityType()),
                p.hurtTime > 0 && !reserveFinishingStrike(now, only))
                || melee.estimatedWeaponDamage() < 3) return false;
        // A reachable target outside the short post-hit cooldown must be handled
        // by counterStrike. A rejected attack there falls through to escape.
        if (now >= nextCounter && client.level.getEntity(only.entityId()) instanceof LivingEntity mob
                && melee.reachable(mob)) return false;
        releaseEmergencyStep();
        return true;
    }

    private boolean counterStrike(long now, boolean wet, boolean pair) {
        if (melee == null || client.player.isUsingItem() || now < nextCounter || blastRoute) return false;
        // Don't cancel a live escape for a weak counter. The route checks below
        // still run; if pinned, corneredTarget can strike after the route fails.
        if (!wet && guardRouteIssued && RetreatOpening.preserveEscape(
                client.player.getHealth(), melee.estimatedWeaponDamage())) return false;
        HostileObservation nearest = null;
        for (var m : threats.observations()) {
            if (!m.hasLineOfSight() || m.creeper() || m.distanceSq() > 16) continue;
            if (nearest == null || m.distanceSq() < nearest.distanceSq()) nearest = m;
        }
        if (nearest == null || !(client.level.getEntity(nearest.entityId()) instanceof LivingEntity mob)) {
            counterId = -1;
            return false;
        }
        boolean rearCounter = rearHitTick >= 0 && now - rearHitTick <= 15
                && mob.getId() == lastRearAttackerId && client.player.getHealth() >= 12
                && melee.estimatedWeaponDamage() >= 2;
        if (!melee.reachable(mob) && (!rearCounter || !melee.withinPreAimRange(mob))
                && (wet || (guardRouteIssued && !pair) || !client.player.onGround()
                    || client.player.getHealth() < 14 || melee.estimatedWeaponDamage() < 3
                    || !("minecraft:husk".equals(nearest.entityType()) || "minecraft:zombie".equals(nearest.entityType()))
                    || !melee.withinPreAimRange(mob))) {
            counterId = -1;
            return false;
        }
        var p = client.player;
        if (counterId != mob.getId()) {
            if (!wet && !rearCounter && !pair && !contact.stalled(now) && p.hurtTime == 0
                    && (melee.estimatedWeaponDamage() < 3 || guardRouteIssued)) return false;
            counterId = mob.getId();
            // Switching to an axe resets attack strength. Allow one full
            // vanilla wind-up plus aim confirmation, never renew on cooldown.
            counterUntil = now + (wet ? 24 : 28);
        }
        if (now >= counterUntil) {
            counterId = -1;
            nextCounter = now + 8;
            return false;
        }
        interruptEscape("contact_strike");
        if (wet) liftInWater();
        var result = melee.defend(mob);
        if (!wet && result != MeleeExecutor.Attempt.BLOCKED) makeSpace(nearest);
        if (result == MeleeExecutor.Attempt.BLOCKED) {
            counterId = -1;
            nextCounter = now + 4;
            return false;
        }
        if (result == MeleeExecutor.Attempt.STRUCK) {
            counterId = -1;
            nextCounter = now + 8;
            nextHostileRetreatProbe = now;
        }
        return true;
    }

    private void liftInWater() {
        long call = Flight.attempt("FabricWorldPort.setInputForceState", "jump", true);
        baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, true);
        Flight.returned("FabricWorldPort.setInputForceState", call);
        waterJump = true;
    }

    private void releaseWaterJump() {
        if (!waterJump) return;
        waterJump = false;
        if (!seekAirEpisode.isSwimUpOverrideActive()) {
            long call = Flight.attempt("FabricWorldPort.setInputForceState", "jump", false);
            baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, false);
            Flight.returned("FabricWorldPort.setInputForceState", call);
        }
        releaseEmergencyStep();
    }

    // Only a short clear surface corridor qualifies. A dry destination behind a wall is useless.
    private BlockPos reachableBank() {
        var p = client.player;
        var origin = p.blockPosition();
        BlockPos best = null;
        double score = Double.POSITIVE_INFINITY;
        for (int dy = 0; dy <= 2; dy++) {
            var surface = origin.above(dy);
            if (!isChunkLoaded(surface) || !isClearAnchorSpace(surface) || !isClearAnchorSpace(surface.above())) continue;
            for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) {
                if (dx == 0 && dz == 0) continue;
                var cell = surface.offset(dx, 0, dz);
                if (!isChunkLoaded(cell) || !ExecutionBounds.contains(home, cell)
                        || validateHomeGround(cell, true) != null || !isClearAnchorSpace(cell)
                        || !isClearAnchorSpace(cell.above())) continue;
                double risk = 0;
                for (var m : threats.observations()) {
                    if (!m.hasLineOfSight()) continue;
                    double d = m.distanceTo(cell.getX()+.5, cell.getY(), cell.getZ()+.5);
                    risk += Math.max(0, 5 - d) * 4;
                }
                double cost = Math.hypot(dx,dz) + risk;
                if (cost < score && clearSwimLane(cell)) {
                    score = cost;
                    best = cell;
                }
            }
            if (best != null) break;
        }
        return best;
    }

    private boolean clearSwimLane(BlockPos goal) {
        var p = client.player;
        if (!isChunkLoaded(goal) || !ExecutionBounds.contains(home, goal)
                || validateHomeGround(goal, true) != null || !isClearAnchorSpace(goal)
                || !isClearAnchorSpace(goal.above())) return false;
        double dx = goal.getX()+.5-p.getX(), dz = goal.getZ()+.5-p.getZ();
        int steps = (int)Math.ceil(Math.hypot(dx,dz)*3);
        if (steps == 0 || steps > 20) return false;
        for (int i = 1; i <= steps; i++) {
            double x = p.getX()+dx*i/steps, z = p.getZ()+dz*i/steps;
            for (double a : new double[]{-.29,.29}) for (double b : new double[]{-.29,.29}) {
                var cell = BlockPos.containing(x+a,goal.getY(),z+b);
                if (!isChunkLoaded(cell) || !isClearAnchorSpace(cell) || !isClearAnchorSpace(cell.above())) return false;
                var below = cell.below();
                if (!client.level.getFluidState(below).is(FluidTags.WATER)
                        && validateHomeGround(cell,true) != null) return false;
            }
        }
        return true;
    }

    private void swimToBank(long now) {
        interruptEscape("water_exit");
        if (isBaritoneDriving()) return;
        lastBankSwim = now;
        liftInWater();
        steerToBank(now, true);
    }

    // A swimmer briefly clears the water each time they bob up. A dry
    // path started mid-hop is cancelled on the very next splash.
    static boolean betweenSplashes(long lastSwim, long now, boolean grounded) {
        return !grounded && lastSwim >= 0 && now > lastSwim && now - lastSwim <= 6;
    }

    private void steerToBank(long now, boolean allowPlacement) {
        var p = client.player;
        if (now >= nextShoreProbe || (shore != null && !clearSwimLane(shore))) {
            shore = reachableBank();
            nextShoreProbe = now + 8;
        }
        if (shore == null) {
            if (allowPlacement && contact.stalled(now) && now % 10 == 0) tryPlaceWaterEscapeBlock(now);
            return;
        }
        double yaw = Math.toDegrees(Math.atan2(p.getX()-shore.getX()-.5, shore.getZ()+.5-p.getZ()));
        float delta = (float)Math.IEEEremainder(yaw-p.getYRot(),360);
        long steer = Flight.attempt("FabricWorldPort.travelLook");
        p.setYRot(p.getYRot()+Math.clamp(delta,-30f,30f));
        p.setXRot(p.getXRot()+Math.clamp(-p.getXRot(),-12f,12f));
        Flight.returned("FabricWorldPort.travelLook", steer);
        if (Math.abs(delta) <= 35) {
            long call = Flight.attempt("FabricWorldPort.setInputForceState", "escape", true);
            baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_FORWARD,true);
            Flight.returned("FabricWorldPort.setInputForceState", call);
            emergencyForward = true;
        }
    }

    private void respondToHostiles() {
        var player = client.player;
        long now = client.level.getGameTime();
        if (threats.tick() != now || isManualInputDown() || !isWindowActive() || isGuiOpen()
                || !player.isAlive() || player.isPassenger() || player.isSpectator() || client.isPaused()) {
            releaseEmergencyStep();
            releaseWaterJump();
            return;
        }
        if (!player.isInWater() || !"HOSTILE_THREAT".equals(plan.reason())) releaseWaterJump();
        // The post-strike window reserves control only. Never aim at an obscured target.
        if (!player.isInWater() && threats.escapeBudget() == Integer.MAX_VALUE
                && threats.observations().stream().noneMatch(HostileObservation::hasLineOfSight)
                && !threats.crowded()) {
            releaseEmergencyStep();
            return;
        }
        int budget = threats.escapeBudget();
        boolean urgent = budget != Integer.MAX_VALUE;
        boolean approachingBlast = finishingBlastEscape() || threats.observations().stream().anyMatch(m -> m.creeper()
                && m.hasLineOfSight() && m.distanceSq() <= HostileThreatPolicy.CREEPER_PROXIMITY_RADIUS_SQ);
        boolean inWaterThreat = shouldPreferDryShoreInWater(player.isInWater(), true);
        if (useInput.owns(UseOwner.SHIELD) && now >= shieldUntilTick) {
            releaseShieldGuard();
        }
        if (urgent || approachingBlast || threats.crowded()) {
            releaseWaterJump();
            counterId = -1;
        } else if ("HOSTILE_THREAT".equals(plan.reason())) {
            // Give a reachable attacker a bounded strike window before selecting another route.
            int attackers = 0;
            for (var m : threats.observations()) {
                if (m.hasLineOfSight() && m.distanceSq() <= 49 && ++attackers >= 3) break;
            }
            if (attackers >= 2) {
                packSeen = now;
                escapeCourse.rememberPack(threats);
            }
            if (lastBankSwim >= 0 && !inWaterThreat) {
                releaseEmergencyStep();
                if (!betweenSplashes(lastBankSwim, now, player.onGround())) lastBankSwim = -1;
            }
            if (lastBankSwim >= 0 && recentPack() && !inWaterThreat && !guardRouteIssued
                    && !isBaritoneDriving() && !player.isUsingItem()) {
                // Recheck the footprint and bank even during a hop. No jump
                // override or block placement outside the water.
                steerToBank(now, false);
                if (shore != null) return;
            }
            // A pack can catch up while we start digging. Seal the narrow approach
            // before the leading attacker occupies it. Never place into a live route.
            if (recentPack()
                    && !guardRouteIssued && !inWaterThreat && !isBaritoneDriving()
                    && player.onGround() && !player.isUsingItem() && now >= nextCaveSealTick
                    && threats.observations().stream().anyMatch(m -> m.hasLineOfSight()
                        && !m.creeper() && m.distanceSq() <= 16)
                    && handleRangedDefenseAndCaveSeal(now, true)) return;
            // In an enclosed cavern (!canSeeSky), running laps from 2 melee mobs never breaks LOS.
            // When healthy with a real weapon, allow bounded hit-and-kite counterstrikes on the lead mob.
            boolean cavePairKite = attackers == 2 && !inWaterThreat && player.onGround()
                    && !client.level.canSeeSky(player.blockPosition().above())
                    && player.getHealth() >= 14 && melee != null && melee.estimatedWeaponDamage() >= 4
                    && threats.observations().stream().noneMatch(m -> m.hasLineOfSight()
                            && (m.creeper() || isRangedHostile(m.entityType())));
            if ((attackers < 2 || cavePairKite) && (counterStrike(now, inWaterThreat, cavePairKite) || (attackers < 2 && holdAfterKnockback(now)))) return;
            // A short recovery gap is not a reason to run another full lap.
            // Only hold while both melee attackers remain outside contact.
            if (cavePairKite && now < nextCounter && !guardRouteIssued && player.hurtTime == 0
                    && contact.watching(now) && !isBaritoneDriving()) {
                for (var m : threats.observations()) {
                    if (m.hasLineOfSight() && contact.exchanging(now, m.entityId(), m.distanceSq())
                            && !isRangedHostile(m.entityType()) && m.distanceSq() > 4) {
                        if (threats.observations().stream().allMatch(o -> !o.hasLineOfSight()
                                || !isRangedHostile(o.entityType()) && o.distanceSq() > 4)) return;
                    }
                }
            }
            if (attackers > 1 && !cavePairKite) counterId = -1;
            if (inWaterThreat) {
                swimToBank(now);
                return;
            }
        }
        if (guardRouteIssued) {
            boolean unsafe = !safeFromThreats(guardRouteDestination)
                    || (inWaterThreat && guardRouteDestination != null
                    && (!client.level.getFluidState(guardRouteDestination).isEmpty()
                        || player.blockPosition().distSqr(guardRouteDestination) > 20.0 * 20.0));
            // An A* detour can initially run straight at the attacker even if the exit is behind us.
            var route = baritone.getPathingBehavior().getCurrent();
            BlockPos unsafeFirstStep = null;
            if (!urgent && !inWaterThreat && !blastRoute && route != null && route.getPath() != null
                    && route.getPath().getGoal() == guardLookGoal && route.getPosition() >= 0
                    && route.getPosition() + 1 < route.getPath().positions().size()) {
                var next = route.getPath().positions().get(route.getPosition() + 1);
                if (stepApproachesThreat(next, threats.observations())) {
                    unsafe = true;
                    unsafeFirstStep = next.immutable();
                }
            }
            boolean looping = retreatMovement.loop(now, player.getX(), player.getY(), player.getZ());
            boolean waterStuckNow = looping || (inWaterThreat && isWaterStuck(inWaterTicks) && now - routeStarted >= 35);
            boolean late = urgent && (!blastRoute
                    || (!baritone.getPathingBehavior().isPathing() && now - routeStarted >= 3));
            double curDistSq = guardRouteDestination != null
                    ? player.blockPosition().distSqr(guardRouteDestination) : Double.MAX_VALUE;
            double curThreatDistSq = nearestThreatDistSq();
            if (curDistSq + 0.5 < hostileRouteBestDistSq
                    || player.blockPosition().getY() > hostileRouteStartY
                    || curThreatDistSq > hostileRouteBestThreatDistSq + 1.0) {
                hostileRouteBestDistSq = Math.min(hostileRouteBestDistSq, curDistSq);
                hostileRouteStartY = Math.max(hostileRouteStartY, player.blockPosition().getY());
                hostileRouteBestThreatDistSq = Math.max(hostileRouteBestThreatDistSq, curThreatDistSq);
                hostileRouteLastProgressTick = now;
            }
            boolean stalled = !urgent && hostileRouteLastProgressTick != Long.MIN_VALUE
                    && now - hostileRouteLastProgressTick >= (hasVisibleCloseThreat() && !inWaterThreat ? 14 : 40);
            boolean takingExposedDamage = !urgent && now - routeStarted >= 15
                    && hostileRouteStartHealth < Float.MAX_VALUE
                    && player.getHealth() < hostileRouteStartHealth - 0.5f
                    && hasVisibleCloseThreat()
                    && guardRouteDestination != null
                    && (player.blockPosition().distSqr(guardRouteDestination) > 36.0 * 36.0
                        || Math.abs(guardRouteDestination.getY() - player.blockPosition().getY()) >= 12);
            if (!unsafe && !waterStuckNow && !late && !stalled && !takingExposedDamage && hostileRouteBusy(now)) {
                var path = baritone.getPathingBehavior().getCurrent();
                if (!urgent && !blastRoute && path != null && path.getPath() != null
                        && path.getPath().getGoal() == guardLookGoal) facePath(path);
                // While retreating from a visible ranged threat, deploy shield or tactical cover if LOS isn't broken yet.
                if (!urgent && !approachingBlast) handleRangedDefenseAndCaveSeal(now, true);
                return;
            }
            if (!urgent && !approachingBlast) contact.failed(now);
            // An unsafe first edge is stronger evidence than a moving target.
            // Keep it across multiple probe cycles while pinned in the same place.
            long cooldown = RetreatOpening.cooldown(unsafe, unsafeFirstStep != null, contact.stalled(now));
            recordFailedHostileRetreat(guardRouteDestination, now, cooldown);
            if (unsafeFirstStep != null) {
                recordFailedFirstStep(player.blockPosition(), unsafeFirstStep, guardRouteDestination, now, cooldown);
                traceThreat("reject", "unsafe_opening " + unsafeFirstStep.toShortString() + " cooldown=" + cooldown);
            }
            traceThreat("route", unsafe ? "threat_changed" : waterStuckNow ? "water_stuck" : late ? "deadline"
                    : takingExposedDamage ? "exposed_damage" : stalled ? "stalled" : "failed");
            cancelBaritoneRouteImmediately(waterStuckNow ? "hostile_route_water_stuck"
                    : takingExposedDamage ? "hostile_route_exposed_damage"
                    : stalled ? "hostile_route_stalled" : "hostile_route_failed");
            guardRouteIssued = retreatRouteActive = blastRoute = false;
            guardRouteDestination = null;
            hostileRouteLastProgressTick = Long.MIN_VALUE;
            hostileRouteStartHealth = Float.MAX_VALUE;
            nextHostileRetreatProbe = now;
            if (waterStuckNow) {
                if (inWaterThreat) tryPlaceWaterEscapeBlock(now);
            }
        }
        if (threats.crowded()) {
            releaseEmergencyStep();
            emergencyLane = null;
            nextLaneProbe = 0;
            if (now >= nextHostileRetreatProbe) {
                nextHostileRetreatProbe = now + 20;
                traceThreat("reject", "hostile_scan_limit");
            }
            return;
        }
        if (urgent || approachingBlast) {
            escapeBlast(now, urgent ? budget : 0);
            return;
        }
        releaseEmergencyStep();
        emergencyLane = null;
        if (!inWaterThreat && now >= nextCounter && finishCloseThreat(now)) return;
        if (inWaterThreat && isWaterStuck(inWaterTicks)) {
            tryPlaceWaterEscapeBlock(now);
        }
        if (now >= nextHostileRetreatProbe && contact.routeDue(now)) {
            nextHostileRetreatProbe = now + (hasVisibleCloseThreat() ? 6 : 20);
            logObservations();
            BlockPos escape = null;
            if (inWaterThreat) {
                // In water with a hostile (e.g. Drowned): immediately exit to the nearest gentle dry shore,
                // never routing to a distant HOME across water or into aquatic screened points.
                escape = findNearestDryShore(player.blockPosition(), now);
            } else {
                double homeDistSq = home != null ? player.blockPosition().distSqr(home) : Double.MAX_VALUE;
                int verticalGap = home != null ? Math.abs(home.getY() - player.blockPosition().getY()) : Integer.MAX_VALUE;
                boolean preferCover = homeDistSq > 16 * 16 || contact.stalled(now)
                        || preferScreenedCoverOverDistantHome(homeDistSq, verticalGap, hasVisibleCloseThreat(), false);
                boolean underFire = threats.observations().stream().anyMatch(m -> m.hasLineOfSight()
                        && isRangedHostile(m.entityType()));
                if (escape == null && home != null && preferRangedHome(player.blockPosition(), home,
                        threats.observations(), openingGain(home))
                        && allowedEscapeCandidate(player.blockPosition(), home, now)
                        && acceptableRetreat(home, "home") && outsideFiringLane(home)) {
                    escape = home;
                }
                if (escape == null && underFire) {
                    // One scan for cover or sufficient distance. The candidate
                    // scorer keeps a longer open route ahead of a short shuffle.
                    escape = findHostileEscape(player.blockPosition(), now, false);
                    if (escape != null) traceThreat("course", "ranged " + escape.toShortString());
                }
                if (escape == null && !underFire && !contact.stalled(now)) {
                    var origin = player.blockPosition();
                    escape = escapeCourse.select(origin, home, threats, recentPack(),
                            column -> verifyEscapeColumn(origin, column, now));
                    if (escape != null) {
                        if (startHostileRoute(escape, false)) {
                            escapeCourse.issued(origin, escape, now);
                            traceThreat("course", "pack " + origin.toShortString() + " -> " + escape.toShortString());
                            return;
                        }
                        escape = null;
                    }
                }
                if (escape == null && preferCover) {
                    escape = recentExit(player.blockPosition(), dryTrail,
                            p -> allowedEscapeCandidate(player.blockPosition(), p, now) && safeFromThreats(p)
                                    && ExecutionBounds.contains(home, p) && isHomeCandidate(p)
                                    && openingGain(p) >= 0 && screenedFromVisibleThreats(p));
                    if (escape == null && !underFire) escape = findHostileEscape(player.blockPosition(), now, false);
                }
                if (escape == null) {
                    escape = selectRetreatAnchor(player.blockPosition(), home, safeAnchor, true,
                            p -> localCombatAnchor(player.blockPosition(), p)
                                    && allowedEscapeCandidate(player.blockPosition(), p, now) && openingGain(p) >= -.25
                                    && acceptableRetreat(p, p.equals(home) ? "home" : "remembered")
                                    && (!underFire || outsideFiringLane(p)));
                }
                if (escape == null && !preferCover && !underFire) escape = findHostileEscape(player.blockPosition(), now, false);
                if (escape == null && recentPack() && player.onGround() && now >= nextUphillProbe
                        && !underFire && !urgent && !approachingBlast) {
                    var origin = player.blockPosition();
                    nextUphillProbe = now + 18;
                    escape = RetreatOpening.uphill(origin, threats,
                            p -> !isFirstStepCooledDown(p, now) && !isEscapeSectorCooledDown(origin, p, now)
                                    && !stepApproachesThreat(p, threats.observations()),
                            this::dryRetreatStep,
                            p -> !isRetreatCooledDown(p, now) && !isEscapeSectorCooledDown(origin, p, now)
                                    && safeFromThreats(p) && isHomeCandidate(p));
                    if (escape != null) traceThreat("course", "uphill " + escape.toShortString());
                }
                if (escape == null && player.onGround() && contact.stalled(now)
                        && hasVisibleCloseThreat() && !approachingBlast && !urgent) {
                    var origin = player.blockPosition();
                    // The sparse scan can miss a dry landing around a bend.
                    // Publish only the final verified anchor. Baritone chooses the
                    // actual path, whose next step is still checked every tick.
                    escape = RetreatOpening.find(origin, threats,
                            p -> !isFirstStepCooledDown(p, now) && !isEscapeSectorCooledDown(origin, p, now),
                            this::dryRetreatStep,
                            p -> !isRetreatCooledDown(p, now) && !isEscapeSectorCooledDown(origin, p, now)
                                    && safeFromThreats(p) && isHomeCandidate(p));
                    if (escape != null) traceThreat("route", "alternate " + escape.toShortString());
                }
            }
            if (escape != null && startHostileRoute(escape, false)) return;
            traceThreat("reject", "no_verified_route");
        }
        if (handleRangedDefenseAndCaveSeal(now, true)) return;
        // Forced forward is a last resort for actual contact. Do not sprint off a small
        // platform merely because a stationary mob is just outside melee reach.
        double contactRadiusSq = recentPack() ? 16 : 9;
        boolean contact = player.hurtTime > 0 || pursuit.advancing() || threats.observations().stream()
                .anyMatch(m -> m.hasLineOfSight() && m.distanceSq() <= contactRadiusSq);
        if (contact && !inWaterThreat && player.onGround() && !player.isUsingItem() && !isBaritoneDriving()) {
            var lane = LocalEscape.disengage(threats, localTerrain, player.getX(), player.getY(), player.getZ());
            if (lane != null) {
                stepAlongLane(now, lane);
                if (emergencyForward) return;
            }
            if (recentPack() && now >= nextFootingProbe && !player.isInLava()
                    && !player.isOnFire() && player.getY() == player.getBlockY()
                    && threats.observations().stream().noneMatch(m -> m.creeper()
                            || m.hasLineOfSight() && isRangedHostile(m.entityType()))) {
                nextFootingProbe = now + 5;
                // Overlapping footprint samples share occupancy and protection
                // checks only within this single decision, never across ticks.
                var dry = new java.util.HashMap<BlockPos, Boolean>();
                java.util.function.Function<BlockPos, Boolean> support = this::supportedEscapeCell;
                var footing = new EscapeFooting(player.getBlockY(),
                        cell -> dry.computeIfAbsent(cell, support),
                        cell -> isChunkLoaded(cell) && isClearAnchorSpace(cell)
                                && !ClientWorldProtection.isPortalBlock(client.level.getBlockState(cell)));
                var alternative = LocalEscape.disengage(threats, footing, player.getX(), player.getY(), player.getZ());
                boolean longLane = footing.brakingRoom(player.getX(), player.getY(), player.getZ(), alternative);
                if (!longLane) alternative = footing.rise(player.getX(), player.getY(), player.getZ(), threats);
                if (alternative != null) {
                    stepAlongLane(now, alternative, footing);
                    if (emergencyForward) {
                        nextFootingProbe = now + 1;
                        traceThreat("course", longLane ? "dry_step" : "rise");
                        return;
                    }
                }
            }
        }
        if (now < nextCounter) return;
        // A wall or another attacker may block every outward step. Counter
        // the nearest contact while retrying escape, without chasing the pack.
        if (melee == null || guardRouteIssued || isBaritoneDriving() || player.isUsingItem()) return;
        var front = corneredTarget(threats.observations());
        if (front != null && client.level.getEntity(front.entityId()) instanceof LivingEntity target
                && melee.reachable(target) && melee.defend(target) == MeleeExecutor.Attempt.STRUCK) {
            nextCounter = now + 8;
        }
    }

    static HostileObservation corneredTarget(List<HostileObservation> visible) {
        HostileObservation nearest = null;
        for (var m : visible) {
            if (!m.hasLineOfSight()) continue;
            if (m.creeper()) return null;
            if (m.distanceSq() <= HostileThreatPolicy.MELEE_CLOSE_RADIUS_SQ
                    && (nearest == null || m.distanceSq() < nearest.distanceSq())) nearest = m;
        }
        return nearest;
    }

    private void logObservations() {
        traceThreat("observed", "count=" + threats.observations().size() + " "
                + threats.observations().stream().sorted(Comparator.comparing(HostileObservation::urgent).reversed())
                .limit(4).toList());
    }

    private boolean safeFromThreats(BlockPos pos) {
        return pos != null && threats.safeDestination(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
    }

    private boolean outsideFiringLane(BlockPos p) {
        for (var m : threats.observations()) {
            if (m.hasLineOfSight() && isRangedHostile(m.entityType())
                    && m.distanceTo(p.getX() + .5, p.getY(), p.getZ() + .5) <= 17)
                return screenedFromVisibleThreats(p);
        }
        return true;
    }

    private boolean acceptableRetreat(BlockPos pos, String source) {
        if (!safeFromThreats(pos)) {
            traceThreat("reject", source + " exposed " + pos.toShortString());
            return false;
        }
        return isSafeAnchor(pos, reason -> traceThreat("reject", source + " " + reason));
    }

    private boolean startHostileRoute(BlockPos destination, boolean blast) {
        requestGuardRoute(destination);
        if (!guardRouteIssued) return false;
        retreatRouteActive = true;
        defenseTarget = -1;
        retreatUntil = threats.tick() + 40;
        blastRoute = blast;
        routeStarted = threats.tick();
        hostileRouteBestDistSq = client.player != null
                ? client.player.blockPosition().distSqr(destination) : Double.MAX_VALUE;
        hostileRouteStartY = client.player != null ? client.player.blockPosition().getY() : Integer.MIN_VALUE;
        hostileRouteLastProgressTick = routeStarted;
        hostileRouteBestThreatDistSq = nearestThreatDistSq();
        hostileRouteStartHealth = client.player != null ? client.player.getHealth() : Float.MAX_VALUE;
        traceThreat("route", "issued " + destination.toShortString());
        return true;
    }

    private boolean isBlastPassable(BlockPos pos) {
        if (isClearAnchorSpace(pos)) return true;
        if (!isChunkLoaded(pos)) return false;
        var state = client.level.getBlockState(pos);
        // Vanilla thin snow layers (never powder snow) are freely walkable during blast escape.
        return state.is(Blocks.SNOW) && state.getFluidState().isEmpty()
                && state.getCollisionShape(client.level, pos).max(Direction.Axis.Y) <= 0.5;
    }

    private final LocalEscape.Terrain localTerrain = new LocalEscape.Terrain() {
        @Override public boolean canWalk(double x, double y, double z) {
            for (int sx : new int[]{-1, 1}) {
                for (int sz : new int[]{-1, 1}) {
                    BlockPos cell = BlockPos.containing(x + sx * 0.31, y, z + sz * 0.31);
                    if (validateHomeGround(cell, true) != null || !isBlastPassable(cell)
                            || !isClearAnchorSpace(cell.above())
                            || ClientWorldProtection.isPortalBlock(client.level.getBlockState(cell))
                            || ClientWorldProtection.isPortalBlock(client.level.getBlockState(cell.above()))) return false;
                }
            }
            return true;
        }

        @Override public double stepY(double x, double curY, double z) {
            if (canWalk(x, curY, z)) return curY;
            // Allow 1-block step-up onto hills/snowbanks (checking head clearance) and 1-block safe step-down.
            BlockPos headCheck = BlockPos.containing(x, curY + 2.0, z);
            if (isClearAnchorSpace(headCheck) && canWalk(x, curY + 1.0, z)) return curY + 1.0;
            if (canWalk(x, curY - 1.0, z)) return curY - 1.0;
            return Double.NaN;
        }

        @Override public boolean screened(HostileObservation mob, double x, double y, double z) {
            Vec3 from = new Vec3(mob.x(), mob.y() + 0.5, mob.z());
            Vec3 to = new Vec3(x, y + 1, z);
            return screenedRay(from, to);
        }
    };

    private boolean screenedRay(Vec3 from, Vec3 to) {
        var bounds = new AABB(from, to);
        return client.level.hasChunksAt(BlockPos.containing(bounds.minX, bounds.minY, bounds.minZ),
                BlockPos.containing(bounds.maxX, bounds.maxY, bounds.maxZ))
                && client.level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, client.player)).getType() == HitResult.Type.BLOCK;
    }

    // Intersect the actual source-to-player ray, including stairs and diagonal corridors.
    // Prefer a low barrier, then fill the line to the eyes on a subsequent observation.
    static BlockPos blastBarrier(Vec3 feet, Vec3 source, Predicate<BlockPos> allowed) {
        double horizontal = Math.hypot(source.x - feet.x, source.z - feet.z);
        if (horizontal < 1.25) return null;
        for (double height : new double[]{0.4, 1.55}) {
            BlockPos last = BlockPos.containing(feet);
            for (double d = .6; d <= Math.min(2.6, horizontal - .5); d += .25) {
                Vec3 target = feet.add(0, height, 0).lerp(source, d / horizontal);
                BlockPos cell = BlockPos.containing(target);
                if (cell.equals(last)) continue;
                last = cell;
                if ((cell.getX() != BlockPos.containing(feet).getX()
                        || cell.getZ() != BlockPos.containing(feet).getZ()) && allowed.test(cell)) return cell;
            }
        }
        return null;
    }

    /** True only when explosion rays from creeper center to player feet and torso are genuinely blocked. */
    static boolean blastRaysBlocked(Vec3 creeperPos, Vec3 playerFeet, java.util.function.BiPredicate<Vec3, Vec3> rayBlocked) {
        if (creeperPos == null || playerFeet == null || rayBlocked == null) return false;
        Vec3 origin = creeperPos.add(0, 0.85, 0);
        boolean feetBlocked = rayBlocked.test(origin, playerFeet.add(0, 0.15, 0));
        boolean torsoBlocked = rayBlocked.test(origin, playerFeet.add(0, 0.90, 0));
        boolean eyesBlocked = rayBlocked.test(origin, playerFeet.add(0, 1.60, 0));
        return feetBlocked && (torsoBlocked || eyesBlocked);
    }

    /** True when a 1-block barrier has an open walkable flank the creeper can trivially walk around. */
    static boolean barrierBypassable(BlockPos barrier, Vec3 creeperPos, Vec3 playerFeet, Predicate<BlockPos> openWalkable) {
        if (barrier == null || creeperPos == null || playerFeet == null || openWalkable == null) return false;
        double dx = creeperPos.x - playerFeet.x;
        double dz = creeperPos.z - playerFeet.z;
        int px, pz;
        if (Math.abs(dx) >= Math.abs(dz)) {
            px = 0;
            pz = 1;
        } else {
            px = 1;
            pz = 0;
        }
        return openWalkable.test(barrier.offset(px, 0, pz)) || openWalkable.test(barrier.offset(-px, 0, -pz));
    }

    static boolean preserveWeaponOverBlock(double distSq, float enemyHp, double weaponDamage,
                                           float attackScale, boolean secondRangedAngle) {
        if (secondRangedAngle) return true;
        if (distSq <= 16.0 && weaponDamage >= 2.0) {
            if (enemyHp <= weaponDamage * 1.5) return true;
            if (attackScale >= 0.55f && enemyHp <= weaponDamage * 2.5) return true;
        }
        return false;
    }

    static boolean hasSecondRangedAngle(HostileObservation primary, List<HostileObservation> all, double px, double pz) {
        if (primary == null || all == null) return false;
        double ax = primary.x() - px, az = primary.z() - pz;
        double alen = Math.hypot(ax, az);
        if (alen < 0.5) return false;
        for (var m : all) {
            if (m.entityId() == primary.entityId() || !m.hasLineOfSight() || !isRangedHostile(m.entityType())) continue;
            double bx = m.x() - px, bz = m.z() - pz;
            double blen = Math.hypot(bx, bz);
            if (blen < 0.5) continue;
            double dot = (ax * bx + az * bz) / (alen * blen);
            if (dot < 0.5) return true;
        }
        return false;
    }

    private boolean blockBlast(long now) {
        var mob = threats.observations().stream().filter(o -> o.creeper() && (o.urgent()
                        || o.hasLineOfSight() && o.distanceSq() <= HostileThreatPolicy.CREEPER_PROXIMITY_RADIUS_SQ))
                .min(Comparator.comparingInt((HostileObservation o) -> o.urgent() ? o.fuseBudget() : Integer.MAX_VALUE)
                        .thenComparingDouble(HostileObservation::distanceSq)).orElse(null);
        if (mob == null) return false;
        if (now - blastCoverWindowStart > 60) {
            blastCoverAttempts = 0;
            blastCoverWindowStart = now;
        }
        if (usingOwnedShield()) return true;
        Vec3 mobPos = new Vec3(mob.x(), mob.y(), mob.z());
        Vec3 playerFeet = client.player.position();
        boolean alreadyBlocked = blastRaysBlocked(mobPos, playerFeet, this::screenedRay);
        if (alreadyBlocked) {
            // Blast line is already screened; prefer raising shield or keeping retreat over wasting more blocks.
            return tryRaiseShieldAgainst(mob, now);
        }
        // Never repeat 7 futile cover placements in one encounter; cap at 2 and defer to 3D escape or shield.
        if (blastCoverAttempts >= 2) {
            traceThreat("reject", "blast_cover_cap_reached");
            return tryRaiseShieldAgainst(mob, now);
        }
        var source = new Vec3(mob.x(), mob.y() + .1, mob.z());
        var cell = blastBarrier(playerFeet, source, pos -> canPlaceGuardBlockAt(pos)
                && client.level.noCollision(client.player, new AABB(pos).deflate(.01))
                && client.level.getEntities(client.player, new AABB(pos)).isEmpty());
        if (cell != null) {
            // If this 1-block pillar can be freely flanked in the open and we aren't point-blank cornered,
            // only place cover when we have no viable 3D escape route.
            boolean bypassable = barrierBypassable(cell, mobPos, playerFeet,
                    p -> isChunkLoaded(p) && isBlastPassable(p) && isClearAnchorSpace(p.above()));
            if (bypassable && mob.distanceSq() > 4.0 && findHostileEscape(client.player.blockPosition(), now, false) != null) {
                traceThreat("reject", "blast_barrier_bypassable_prefer_escape");
                return false;
            }
            releaseEmergencyStep();
            blastCoverAttempts++;
            if (tryPlaceGuardBlock(cell, now)) {
                boolean nowBlocked = blastRaysBlocked(mobPos, playerFeet, this::screenedRay);
                if (nowBlocked) return true;
                // Placement did not fully screen the blast; do not suppress retreat on subsequent ticks.
                return false;
            }
        }
        return tryRaiseShieldAgainst(mob, now);
    }

    private void escapeBlast(long now, int budget) {
        var p = client.player;
        if (now >= nextLaneProbe) {
            nextLaneProbe = now + 4;
            logObservations();
            BlockPos preferred = selectRetreatAnchor(p.blockPosition(), home, safeAnchor, true,
                    pos -> acceptableRetreat(pos, pos.equals(home) ? "home" : "remembered"));
            // An anchor underfoot also belongs in the rejection trace.
            if (home != null && withinGuardArrivalRadius(p.blockPosition(), home) && !safeFromThreats(home)) {
                traceThreat("reject", "home exposed " + home.toShortString());
            }
            // Past the damage radius keep the outward lane. Re-scoring an
            // already cleared blast can turn us sideways into a wall.
            if (emergencyLane == null || threats.escapeBudget() != Integer.MAX_VALUE || !finishingBlastEscape()) {
                emergencyLane = p.onGround() ? LocalEscape.choose(threats, localTerrain, p.getX(), p.getY(), p.getZ()) : null;
            }
            // A short sideways lane that never clears the blast used to
            // alternate directions every probe. Seek cover or a path first.
            if (emergencyLane == null || emergencyLane.travelTicks() >= 1000) {
                traceThreat("reject", emergencyLane == null ? "no_loaded_walkable_lane" : "no_blast_clearance");
                if (blockBlast(now)) return;
                // A flat ray can fail on stairs. Delegate the change in height to
                // Baritone once, without restarting a calculation each tick.
                if (now >= nextHostileRetreatProbe) {
                    nextHostileRetreatProbe = now + 8;
                    BlockPos fallback = findHostileEscape(p.blockPosition(), now, false);
                    if (fallback != null) {
                        releaseEmergencyStep();
                        if (startHostileRoute(fallback, true)) return;
                    }
                }
            } else {
                releaseShieldGuard();
                var lane = emergencyLane;
                BlockPos end = BlockPos.containing(p.getX() + lane.dx() * lane.steps() / 2,
                        p.getY(), p.getZ() + lane.dz() * lane.steps() / 2);
                if (preferred != null && preferred.getY() == end.getY()) {
                    // Only use a preferred anchor on the verified corridor and beyond blast clearance.
                    double dx = preferred.getX() + .5 - p.getX(), dz = preferred.getZ() + .5 - p.getZ();
                    double along = dx * lane.dx() + dz * lane.dz();
                    if (along > 0 && along <= lane.steps() / 2.0
                            && Math.abs(dx * lane.dz() - dz * lane.dx()) < .25) end = preferred;
                }
                if (lane.timeForPath(budget) && now >= nextHostileRetreatProbe
                        && acceptableRetreat(end, "lane")) {
                    nextHostileRetreatProbe = now + 20;
                    releaseEmergencyStep();
                    if (startHostileRoute(end, true)) return;
                }
                traceThreat("decision", "emergency budget=" + budget + " travel=" + lane.travelTicks()
                        + " dx=" + lane.dx() + " dz=" + lane.dz() + " toward=" + end.toShortString());
            }
        }
        stepAlongLane(now, emergencyLane);
    }

    private boolean supportedEscapeCell(BlockPos cell) {
        return ExecutionBounds.contains(home, cell) && validateHomeGround(cell, true) == null
                && isClearAnchorSpace(cell) && isClearAnchorSpace(cell.above())
                && protection != null && !protection.isProtectedForTravel(cell)
                && client.level.getEntities(client.player, new AABB(cell).expandTowards(0, 1, 0),
                        entity -> entity instanceof LivingEntity).isEmpty();
    }

    private void stepAlongLane(long now, LocalEscape.Lane lane) {
        stepAlongLane(now, lane, localTerrain);
    }

    private void stepAlongLane(long now, LocalEscape.Lane lane, LocalEscape.Terrain terrain) {
        var p = client.player;
        boolean moreExposed = lane != null && threats.observations().stream().anyMatch(mob ->
                mob.distanceTo(p.getX() + lane.dx(), p.getY(), p.getZ() + lane.dz())
                        < Math.min(Math.sqrt(mob.distanceSq()), mob.creeper() ? mob.blastRadius() : 3.5) - 0.05);
        if (moreExposed) nextLaneProbe = now + 1;
        double nextY = lane == null ? Double.NaN : terrain.stepY(p.getX() + lane.dx() * 0.5, p.getY(), p.getZ() + lane.dz() * 0.5);
        double farY = !Double.isFinite(nextY) ? Double.NaN : terrain.stepY(p.getX() + lane.dx(), nextY, p.getZ() + lane.dz());
        if (lane == null || moreExposed || isManualInputDown() || !isWindowActive() || isGuiOpen() || !p.onGround() || p.isPassenger()
                || !Double.isFinite(nextY) || !Double.isFinite(farY)) {
            releaseEmergencyStep();
            return;
        }
        // Guard owns this binding for one tick. Revalidate before renewing, never touch Use.
        long call10 = Flight.attempt("FabricWorldPort.setYRot");
        p.setYRot((float) Math.toDegrees(Math.atan2(-lane.dx(), lane.dz())));
        Flight.returned("FabricWorldPort.setYRot", call10);
        long call11 = Flight.attempt("FabricWorldPort.setInputForceState", "escape", true);
        var input = baritone.getInputOverrideHandler();
        input.setInputForceState(Input.MOVE_FORWARD, true);
        input.setInputForceState(Input.SPRINT, terrain == localTerrain && p.getFoodData().getFoodLevel() > 6);
        boolean needJump = nextY > p.getY() + 0.1 || farY > p.getY() + 0.1;
        if (needJump) {
            input.setInputForceState(Input.JUMP, true);
            emergencyJump = true;
        } else if (emergencyJump) {
            if (!waterJump && !seekAirEpisode.isSwimUpOverrideActive()) {
                input.setInputForceState(Input.JUMP, false);
            }
            emergencyJump = false;
        }
        Flight.returned("FabricWorldPort.setInputForceState", call11);
        emergencyForward = true;
    }

    private BlockPos findNearestDryShore(BlockPos player, long now) {
        var candidates = new ArrayList<BlockPos>();
        for (int r = 1; r <= 14; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    for (int dy = -1; dy <= 2; dy++) {
                        BlockPos cell = player.offset(dx, dy, dz);
                        if (isRetreatCooledDown(cell, now)) continue;
                        if (!isChunkLoaded(cell) || !isChunkLoaded(cell.below()) || !isChunkLoaded(cell.above())) continue;
                        if (!client.level.getFluidState(cell).isEmpty()
                                || !client.level.getFluidState(cell.above()).isEmpty()) continue;
                        if (validateHomeGround(cell, true) != null || !isClearAnchorSpace(cell)
                                || !isClearAnchorSpace(cell.above())) continue;
                        candidates.add(cell.immutable());
                    }
                }
            }
            if (candidates.size() >= 16) break;
        }
        if (candidates.isEmpty()) return null;
        candidates.sort(Comparator.comparingInt((BlockPos p) -> safeFromThreats(p) ? 0 : 1)
                .thenComparingInt(p -> p.getY() - player.getY() <= 1 ? 0 : 1)
                .thenComparingDouble(player::distSqr));
        for (BlockPos c : candidates) {
            if (safeFromThreats(c) && isHomeCandidate(c)) return c;
        }
        return null;
    }

    private boolean isProtectedForGuardPlace(BlockPos pos) {
        if (pos == null || client.level == null || !isChunkLoaded(pos)
                || !client.level.getWorldBorder().isWithinBounds(pos)) return true;
        if (protection == null
                || protection.inspectHarvestTarget(pos, configSupplier.get().protectStructures()).protectedCell()) {
            return true;
        }
        return false;
    }

    static boolean permittedClick(BlockPos target, BlockPos support, java.util.function.Predicate<BlockPos> denied) {
        return target != null && support != null && target.distManhattan(support) == 1
                && denied != null && !denied.test(target) && !denied.test(support);
    }

    static boolean canPlaceGuardAtCell(boolean mayBuild, boolean protectedCell, boolean unfinishedMining,
                                       boolean replaceable, boolean entityFree, boolean hasSupport) {
        return mayBuild && !protectedCell && !unfinishedMining && replaceable && entityFree && hasSupport;
    }

    private boolean canPlaceGuardBlockAt(BlockPos pos) {
        if (client.player == null || client.level == null || client.gameMode == null) return false;
        boolean mayBuild = client.player.mayBuild();
        boolean protectedCell = isProtectedForGuardPlace(pos);
        boolean unfinishedMining = unfinishedMiningCell.test(pos);
        if (!mayBuild || protectedCell || unfinishedMining) return false;
        boolean replaceable = client.level.getBlockState(pos).canBeReplaced();
        var box = new AABB(pos);
        boolean entityFree = !client.player.getBoundingBox().intersects(box)
                && client.level.getEntities(client.player, box, e -> e instanceof LivingEntity).isEmpty();
        return canPlaceGuardAtCell(mayBuild, protectedCell, unfinishedMining, replaceable, entityFree,
                findSupportFaceForPlace(pos) != null);
    }

    private BlockHitResult findSupportFaceForPlace(BlockPos target) {
        Direction[] order = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
        for (Direction side : order) {
            BlockPos neighbor = target.relative(side);
            if (isProtectedForGuardPlace(neighbor)) continue;
            var state = client.level.getBlockState(neighbor);
            if (state.isFaceSturdy(client.level, neighbor, side.getOpposite())) {
                Vec3 hitPos = Vec3.atCenterOf(neighbor).relative(side.getOpposite(), 0.5);
                return new BlockHitResult(hitPos, side.getOpposite(), neighbor, false);
            }
        }
        return null;
    }

    private boolean tryPlaceGuardBlock(BlockPos target, long now) {
        if (now < nextTacticalPlaceTick || client.player == null || client.level == null
                || client.gameMode == null || !isWindowActive() || isGuiOpen()
                || client.player.isUsingItem() || isEatingFood() || !canPlaceGuardBlockAt(target)) return false;
        int slot = PickupDescentPolicy.findHotbarScaffoldSlot(client);
        if (slot < 0) return false;
        BlockHitResult hit = findSupportFaceForPlace(target);
        if (hit == null || !permittedClick(target, hit.getBlockPos(), this::isProtectedForGuardPlace)) return false;
        if (client.player.getInventory().getSelectedSlot() != slot) {
            client.player.getInventory().setSelectedSlot(slot);
        }
        client.player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, hit.getLocation());
        var expected = ((net.minecraft.world.item.BlockItem) client.player.getMainHandItem().getItem()).getBlock();
        long call = Flight.attempt("FabricWorldPort.guardPlaceBlock", "pos", target, "support", hit.getBlockPos());
        var res = client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, hit);
        Flight.returned("FabricWorldPort.guardPlaceBlock", call);
        if (res.consumesAction()) {
            nextTacticalPlaceTick = now + 4;
            // consumesAction also covers interactions with an existing block.
            // Treat a predicted placement only as a reason to reobserve LOS next tick.
            if (!client.level.getBlockState(target).is(expected)) return false;
            guardBlockSpendListener.accept(ClientCraftingExecutor.itemIdOf(new ItemStack(expected.asItem())));
            traceThreat("tactical_place", target.toShortString());
            return true;
        }
        return false;
    }

    private boolean tryPlaceWaterEscapeBlock(long now) {
        if (client.player == null || client.level == null || now < nextTacticalPlaceTick) return false;
        BlockPos feet = client.player.blockPosition();
        // Try placing 1 stepping block at the water's edge or directly below feet to climb out.
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos edge = feet.relative(dir);
            if (isChunkLoaded(edge) && client.level.getFluidState(edge).is(FluidTags.WATER)
                    && canPlaceGuardBlockAt(edge)) {
                return tryPlaceGuardBlock(edge, now);
            }
        }
        BlockPos below = feet.below();
        if (isChunkLoaded(below) && client.level.getFluidState(below).is(FluidTags.WATER)
                && canPlaceGuardBlockAt(below)) {
            return tryPlaceGuardBlock(below, now);
        }
        return false;
    }

    private boolean handleRangedDefenseAndCaveSeal(long now, boolean allowCaveSeal) {
        if (client.player == null || client.level == null || threats.observations().isEmpty()) return false;
        var player = client.player;
        HostileObservation visibleRanged = threats.observations().stream()
                .filter(o -> o.hasLineOfSight() && isRangedHostile(o.entityType()))
                .min(Comparator.comparingDouble(HostileObservation::distanceSq))
                .orElse(null);
        if (visibleRanged != null) {
            boolean takingDamage = hostileRouteStartHealth < Float.MAX_VALUE
                    && player.getHealth() < hostileRouteStartHealth - 0.5f;
            boolean pathing = baritone.getPathingBehavior().isPathing();
            long age = guardRouteIssued ? now - routeStarted : 100L;
            if (shouldDeployTacticalCover(true, visibleRanged.distanceSq(), takingDamage, pathing, age)) {
                boolean secondAngle = hasSecondRangedAngle(visibleRanged, threats.observations(), player.getX(), player.getZ());
                float rangedHp = client.level.getEntity(visibleRanged.entityId()) instanceof LivingEntity le ? le.getHealth() : 20f;
                double wDmg = melee != null ? melee.estimatedWeaponDamage() : 1.0;
                float atkScale = player.getAttackStrengthScale(0.5f);
                boolean keepWeapon = preserveWeaponOverBlock(visibleRanged.distanceSq(), rangedHp, wDmg, atkScale, secondAngle);
                // Offhand shield costs zero mainhand weapon cooldown; check it first when preserving weapon.
                if (player.getOffhandItem().is(Items.SHIELD) && tryRaiseShieldAgainst(visibleRanged, now)) return true;
                if (!keepWeapon && now >= nextTacticalPlaceTick) {
                    var cells = selectTacticalCoverCells(player.blockPosition(),
                            visibleRanged.x(), visibleRanged.y(), visibleRanged.z(), this::canPlaceGuardBlockAt);
                    for (BlockPos cell : cells) {
                        if (tryPlaceGuardBlock(cell, now)) return true;
                    }
                }
                if (!keepWeapon && tryRaiseShieldAgainst(visibleRanged, now)) return true;
            }
        }
        if (allowCaveSeal && now >= nextCaveSealTick && now >= nextTacticalPlaceTick) {
            HostileObservation chasing = threats.observations().stream()
                    .filter(o -> o.hasLineOfSight() && !o.creeper())
                    .min(Comparator.comparingDouble(HostileObservation::distanceSq))
                    .orElse(null);
            // Do not swap the weapon for a block at point-blank range. Even a
            // rejected placement there costs another full weapon cooldown.
            if (chasing != null && chasing.distanceSq() >= 2.5 * 2.5
                    && !reserveFinishingStrike(now, chasing)
                    && !(contact.exchanging(now, chasing.entityId(), chasing.distanceSq())
                         && visibleRanged == null && !recentPack())) {
                BlockPos pPos = player.blockPosition();
                boolean hasCeiling = !client.level.canSeeSky(pPos.above());
                var sealCells = selectCaveSealCells(pPos, chasing.x(), chasing.y(), chasing.z(),
                        hasCeiling, chasing.distanceSq(),
                        pos -> isChunkLoaded(pos) && !client.level.getBlockState(pos).getCollisionShape(client.level, pos).isEmpty(),
                        this::canPlaceGuardBlockAt);
                if (!sealCells.isEmpty() && tryPlaceGuardBlock(sealCells.getFirst(), now)) {
                    nextCaveSealTick = now + 4;
                    return true;
                }
            }
        }
        return false;
    }

    private boolean tryRaiseShieldAgainst(HostileObservation threat, long now) {
        if (client.player == null || client.gameMode == null || isEatingFood()
                || !isWindowActive() || isGuiOpen()) return false;
        var player = client.player;
        if (useInput.owns(UseOwner.FOOD)) return false;
        if (useInput.owns(UseOwner.SHIELD)) return usingOwnedShield();
        if (player.isUsingItem() || isGameplayKeyDown(client.options.keyUse)) return false;
        InteractionHand hand = null;
        if (player.getOffhandItem().is(Items.SHIELD)) {
            hand = InteractionHand.OFF_HAND;
        } else {
            var inv = player.getInventory();
            for (int s = 0; s < 9; s++) {
                if (inv.getItem(s).is(Items.SHIELD)) {
                    if (inv.getSelectedSlot() != s) inv.setSelectedSlot(s);
                    hand = InteractionHand.MAIN_HAND;
                    break;
                }
            }
        }
        if (hand == null) return false;
        player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES,
                new Vec3(threat.x(), threat.y() + 1.2, threat.z()));
        if (!player.isUsingItem()) {
            long call = Flight.attempt("FabricWorldPort.raiseShield");
            client.gameMode.useItem(player, hand);
            Flight.returned("FabricWorldPort.raiseShield", call);
        }
        if (!player.isUsingItem() || player.getUsedItemHand() != hand || !player.getUseItem().is(Items.SHIELD))
            return false;
        shieldHand = hand;
        shieldUser = player;
        useInput.hold(UseOwner.SHIELD, client.options.keyUse::setDown);
        shieldUntilTick = now + 15;
        traceThreat("shield", threat.entityType());
        return true;
    }

    private boolean usingOwnedShield() {
        return shieldUser != null && shieldUser == client.player && shieldUser.isUsingItem()
                && shieldUser.getUsedItemHand() == shieldHand && shieldUser.getUseItem().is(Items.SHIELD);
    }

    private void releaseShieldGuard() {
        if (!useInput.owns(UseOwner.SHIELD)) return;
        var use = client.options.keyUse;
        boolean humanUse = isWindowActive() && !isGuiOpen() && isGameplayKeyDown(use);
        boolean cancel = usingOwnedShield() && !humanUse;
        shieldHand = null;
        shieldUser = null;
        shieldUntilTick = 0;
        useInput.release(UseOwner.SHIELD, () -> humanUse, use::setDown);
        if (cancel && client.gameMode != null) client.gameMode.releaseUsingItem(client.player);
    }

    private double openingGain(BlockPos cell) {
        return threats.openingGain(client.player.getX(), client.player.getZ(), cell.getX() + .5, cell.getZ() + .5);
    }

    private static final int[] ESCAPE_HEIGHTS = {0, 1, -1, 2, -2, 3, -3};

    private BlockPos verifyEscapeColumn(BlockPos origin, BlockPos column, long now) {
        if (isEscapeSectorCooledDown(origin, column, now) || openingGain(column) < 0) return null;
        // Reject columns across an obvious ravine or wall. This is only
        // ranking evidence, never authority to move, dig, place or jump.
        int segments = column.distSqr(origin) > 20 * 20 ? 4 : 3;
        for (int i = 1; i < segments; i++) {
            var probe = origin.offset((column.getX() - origin.getX()) * i / segments, 0,
                    (column.getZ() - origin.getZ()) * i / segments);
            boolean supported = false;
            for (int dy : ESCAPE_HEIGHTS) {
                var p = probe.above(dy);
                if (validateHomeGround(p, true) == null && isClearAnchorSpace(p)
                        && isClearAnchorSpace(p.above())) {
                    supported = true;
                    break;
                }
            }
            if (!supported) return null;
        }
        for (int dy : ESCAPE_HEIGHTS) {
            var p = column.above(dy);
            if (!isRetreatCooledDown(p, now) && safeFromThreats(p)
                    && ExecutionBounds.contains(home, p) && validateHomeGround(p, true) == null
                    && isClearAnchorSpace(p) && isClearAnchorSpace(p.above())
                    && hasSafeInitialStepToward(origin, p, now) && isHomeCandidate(p)) return p;
        }
        return null;
    }

    private boolean dryRetreatStep(BlockPos from, BlockPos to) {
        if (!ExecutionBounds.contains(home, to) || !isChunkLoaded(to)
                || validateHomeGround(to, true) != null || !isClearAnchorSpace(to)
                || !isClearAnchorSpace(to.above())
                || ClientWorldProtection.isPortalBlock(client.level.getBlockState(to))
                || ClientWorldProtection.isPortalBlock(client.level.getBlockState(to.above()))) return false;
        if (to.getY() == from.getY()) return true;
        return isClearAnchorSpace((to.getY() > from.getY() ? from : to).above(2));
    }

    private BlockPos findHostileEscape(BlockPos player, long now, boolean requireScreened) {
        record Exit(BlockPos cell, double score) { }
        var candidates = new ArrayList<Exit>();
        boolean underFire = threats.observations().stream().anyMatch(m -> m.hasLineOfSight()
                && isRangedHostile(m.entityType()));
        long deadline = System.nanoTime() + 350_000L;
        outer:
        for (int dx = -12; dx <= 12; dx += 3) {
            for (int dz = -12; dz <= 12; dz += 3) {
                if (System.nanoTime() >= deadline && !candidates.isEmpty()) break outer;
                if (dx * dx + dz * dz < 16 || dx * dx + dz * dz > 144) continue;
                BlockPos colProbe = player.offset(dx, 0, dz);
                if (isEscapeSectorCooledDown(player, colProbe, now)) continue;
                double gain = openingGain(colProbe);
                if (gain < -.25) continue;
                for (int dy = -2; dy <= 3; dy++) {
                    BlockPos cell = player.offset(dx, dy, dz);
                    if (isRetreatCooledDown(cell, now) || !safeFromThreats(cell)
                            || !ExecutionBounds.contains(home, cell) || validateHomeGround(cell, true) != null
                            || !isClearAnchorSpace(cell) || !isClearAnchorSpace(cell.above())) continue;
                    boolean cover = screenedFromVisibleThreats(cell);
                    if (requireScreened && !cover) continue;
                    // A pursuing mob moves while A* runs. Prefer enough runway for one sustained sprint.
                    double distance = Math.sqrt(player.distSqr(cell));
                    double travelCost = pursuit.active(now) || (underFire && !cover)
                            ? Math.abs(12 - distance) : distance;
                    double score = gain * 4 + (cover ? (underFire ? 14 : 6) : 0) - travelCost
                            - Math.abs(dy) * .75;
                    candidates.add(new Exit(cell, score));
                }
            }
        }
        candidates.sort(Comparator.comparingDouble(Exit::score).reversed());
        int checked = 0;
        for (Exit e : candidates) {
            if (++checked > 16 || (checked > 4 && System.nanoTime() >= deadline)) break;
            if (hasSafeInitialStepToward(player, e.cell(), now) && isHomeCandidate(e.cell())) {
                return e.cell();
            }
        }
        return null;
    }

    static BlockPos selectRetreatAnchor(BlockPos position, BlockPos home, BlockPos remembered,
                                        boolean requireMovement, Predicate<BlockPos> safe) {
        if (home != null && (!requireMovement || !withinGuardArrivalRadius(position, home))
                && safe.test(home)) return home;
        if (remembered != null && (!requireMovement || !withinGuardArrivalRadius(position, remembered))
                && safe.test(remembered)) return remembered;
        return null;
    }

    private void requestGuardRoute(BlockPos destination) {
        if (destination == null || guardRouteIssued) return;
        boolean allowSwim = client.player != null && client.player.isInWater();
        if (!acquireGuardRouteScopeWithSwim.test(allowSwim)) {
            Flight.event("RouteRejected", "guard", "reason", "UNSAFE_SETTINGS");
            return;
        }
        // Home/anchor is never assumed safe across dimensions; this skeleton
        // resets and revalidates anchors on world transitions in the entrypoint.
        long call12 = Flight.attempt("FabricWorldPort.setPaused", "paused", false);
        pause.setPaused(false);
        Flight.returned("FabricWorldPort.setPaused", call12);
        Flight.event("RouteRequested", "guard", "destination", destination, "purpose", plan.action());
        long call13 = Flight.attempt("FabricWorldPort.setGoalAndPath");
        guardLookGoal = new GoalBlock(destination);
        baritone.getCustomGoalProcess().setGoalAndPath(guardLookGoal);
        Flight.returned("FabricWorldPort.setGoalAndPath", call13);
        Flight.event("RoutePublished", "guard", "status", "SUBMITTED");
        guardRouteDestination = destination.immutable();
        lastDistanceToTargetSqr = client.player != null
                ? client.player.blockPosition().distSqr(guardRouteDestination) : Double.MAX_VALUE;
        retreatRouteActive = switch (plan.action()) {
            case RETREAT_TO_SAFE_ANCHOR, ESCAPE_LAVA, RETREAT -> true;
            default -> retreatRecoveryPending;
        };
        rescueRouteActive = plan.action() == GuardPlan.Action.SEEK_AIR;
        retreatRecoveryPending = false;
        guardRouteIssued = true;
        airSearchFailed = false;
    }

    /** Vertical ascent only if the overhead column is unobstructed and lava-free up to breathable surface. */
    private BlockPos findVerticalAscentTarget(BlockPos start) {
        if (client.level == null) return null;
        BlockPos curHead = start.above();
        if (isChunkLoaded(curHead)
                && !client.level.getFluidState(curHead).is(FluidTags.LAVA)
                && client.level.getBlockState(curHead).getCollisionShape(client.level, curHead).isEmpty()
                && client.level.getFluidState(curHead).isEmpty()) {
            return start.immutable();
        }
        for (int dy = 1; dy <= 12; dy++) {
            BlockPos feet = start.above(dy);
            BlockPos head = feet.above();
            if (!isChunkLoaded(feet) || !isChunkLoaded(head)) return null;
            if (client.level.getFluidState(feet).is(FluidTags.LAVA)
                    || client.level.getFluidState(head).is(FluidTags.LAVA)) return null;
            if (!client.level.getBlockState(feet).getCollisionShape(client.level, feet).isEmpty()
                    || !client.level.getBlockState(head).getCollisionShape(client.level, head).isEmpty()) {
                return null;
            }
            if (client.level.getFluidState(head).isEmpty()) {
                return feet.immutable();
            }
        }
        return null;
    }

    private BlockPos findNearbyAir() {
        if (client.player == null || client.level == null) return null;
        BlockPos start = client.player.blockPosition();
        AirEscapePlanner.Result result = AirEscapePlanner.find(
                new AirEscapePlanner.Cell(start.getX(), start.getY(), start.getZ()),
                new AirEscapePlanner.Probe() {
                    @Override public boolean traversable(AirEscapePlanner.Cell c) {
                        BlockPos p = new BlockPos(c.x(), c.y(), c.z());
                        BlockPos head = p.above();
                        BlockPos below = p.below();
                        boolean chunksLoaded = isChunkLoaded(p)
                                && isChunkLoaded(head)
                                && isChunkLoaded(below);
                        if (!chunksLoaded) return false;
                        return FabricAdapterPolicy.isTraversableAirEscapeCell(
                                true,
                                client.level.getFluidState(p).is(FluidTags.LAVA),
                                client.level.getFluidState(head).is(FluidTags.LAVA),
                                client.level.getBlockState(p).getCollisionShape(client.level, p).isEmpty(),
                                client.level.getBlockState(head).getCollisionShape(client.level, head).isEmpty(),
                                client.level.getFluidState(p).is(FluidTags.WATER),
                                !client.level.getBlockState(below).getCollisionShape(client.level, below).isEmpty());
                    }
                    @Override public boolean breathable(AirEscapePlanner.Cell c) {
                        BlockPos feet = new BlockPos(c.x(), c.y(), c.z());
                        BlockPos head = feet.above();
                        BlockPos below = feet.below();
                        boolean chunksLoaded = isChunkLoaded(feet)
                                && isChunkLoaded(head)
                                && isChunkLoaded(below);
                        if (!chunksLoaded) return false;
                        return FabricAdapterPolicy.isBreathableAirEscapeCell(
                                true,
                                client.level.getBlockState(feet).getCollisionShape(client.level, feet).isEmpty(),
                                client.level.getBlockState(head).getCollisionShape(client.level, head).isEmpty(),
                                client.level.getFluidState(feet).is(FluidTags.WATER),
                                client.level.getFluidState(feet).is(FluidTags.LAVA),
                                client.level.getFluidState(head).isEmpty(),
                                !client.level.getBlockState(below).getCollisionShape(client.level, below).isEmpty());
                    }
                }, 12, 3000);
        if (!result.rescueRouteFound()) return null;
        AirEscapePlanner.Cell target = result.target();
        return new BlockPos(target.x(), target.y(), target.z());
    }

    private void alertNoSafeRoute(String reason) {
        boolean wasAirSearchFailed = airSearchFailed;
        if (!wasAirSearchFailed) {
            LOG.error("MCAICORE guard_unresolved reason={} recent_trace={}",
                    reason, diagnosticTrace.recent(6));
        }
        boolean survivalGuard = plan.mode() == GuardMode.ACTIVE;
        boolean retryRetreat = !survivalGuard
                && (retreatRouteActive || retreatRecoveryPending
                    || plan.action() == GuardPlan.Action.RETREAT_TO_SAFE_ANCHOR);
        airSearchFailed = true;
        if (guardRouteIssued || !wasAirSearchFailed) {
            if (survivalGuard) cancelBaritoneRouteImmediately("no_safe_route:" + reason);
            else cancelBaritoneRoute("no_safe_route:" + reason);
        } else if (!survivalGuard) {
            long call14 = Flight.attempt("FabricWorldPort.cancelEverything");
            baritone.getPathingBehavior().cancelEverything();
            Flight.returned("FabricWorldPort.cancelEverything", call14);
            long call15 = Flight.attempt("FabricWorldPort.clearAllKeys");
            baritone.getInputOverrideHandler().clearAllKeys();
            Flight.returned("FabricWorldPort.clearAllKeys", call15);
        }
        guardRouteIssued = false;
        guardRouteDestination = null;
        retreatRouteActive = false;
        retreatRecoveryPending = retryRetreat;
        // Never report a successful rescue while there is no confirmed route.
    }

    private void cancelBaritoneRoute(String reason) {
        try {
            long call16 = Flight.attempt("FabricWorldPort.cancelEverything");
            baritone.getPathingBehavior().cancelEverything();
            Flight.returned("FabricWorldPort.cancelEverything", call16);
        } finally {
            long call17 = Flight.attempt("FabricWorldPort.clearAllKeys");
            baritone.getInputOverrideHandler().clearAllKeys();
            Flight.returned("FabricWorldPort.clearAllKeys", call17);
        }
        Flight.event("RouteCancelled", "guard", "reason", Flight.code(reason.toUpperCase(java.util.Locale.ROOT)));
        LOG.info("MCAICORE route_cancelled reason={}", reason);
    }

    private void cancelBaritoneRouteImmediately(String reason) {
        try {
            var pathing = baritone.getPathingBehavior();
            long call18 = Flight.attempt("FabricWorldPort.cancelEverything");
            boolean cancelled = pathing.cancelEverything();
            Flight.returned("FabricWorldPort.cancelEverything", call18);
            if (!cancelled) {
                long call19 = Flight.attempt("FabricWorldPort.forceCancel");
                pathing.forceCancel();
                Flight.returned("FabricWorldPort.forceCancel", call19);
            }
        } finally {
            long call20 = Flight.attempt("FabricWorldPort.clearAllKeys");
            baritone.getInputOverrideHandler().clearAllKeys();
            Flight.returned("FabricWorldPort.clearAllKeys", call20);
        }
        Flight.event("RouteCancelled", "guard", "reason", Flight.code(reason.toUpperCase(java.util.Locale.ROOT)));
        LOG.info("MCAICORE route_cancelled reason={}", reason);
    }

    /** Permission is independent of distance. Walking cannot fix a forbidden block. */
    boolean miningAllowed(BlockPos pos) {
        if (client.player == null || client.level == null || client.gameMode == null || !isChunkLoaded(pos)
                || !client.level.getWorldBorder().isWithinBounds(pos)
                || client.player.blockActionRestricted(client.level, pos, client.gameMode.getPlayerMode())) return false;
        var state = client.level.getBlockState(pos);
        return !state.isAir() && state.getDestroySpeed(client.level, pos) >= 0;
    }

    /** Live eyes only. Hypothetical route endpoints retain their own conservative margin. */
    BlockHitResult miningHit(BlockPos pos) {
        if (!miningAllowed(pos)) return null;
        Vec3 eye = client.player.getEyePosition();
        double range = client.player.blockInteractionRange();
        if (range <= 0 || new AABB(pos).distanceToSqr(eye) > range * range) return null;
        // The first face, including a partially visible edge, can be closer than the centre.
        var hit = miningRay(pos, eye, Vec3.atCenterOf(pos), range);
        if (hit != null) return hit;
        Vec3 nearest = new Vec3(Math.clamp(eye.x, pos.getX() + .001, pos.getX() + .999),
                Math.clamp(eye.y, pos.getY() + .001, pos.getY() + .999),
                Math.clamp(eye.z, pos.getZ() + .001, pos.getZ() + .999));
        hit = miningRay(pos, eye, nearest, range);
        if (hit != null) return hit;
        var rotation = RotationUtils.reachable(baritone.getPlayerContext(), pos, range);
        if (rotation.isPresent()) {
            var fallback = RayTraceUtils.rayTraceTowards(client.player, rotation.get(), range);
            if (fallback instanceof BlockHitResult block && block.getType() == HitResult.Type.BLOCK
                    && block.getBlockPos().equals(pos) && !block.isInside()
                    && eye.distanceToSqr(block.getLocation()) <= range * range) return block;
        }
        // Centre rays may be occluded while a corner remains visible.
        for (int i = 0; i < 8; i++) {
            Vec3 corner = new Vec3(pos.getX() + ((i & 1) == 0 ? .02 : .98),
                    pos.getY() + ((i & 2) == 0 ? .02 : .98), pos.getZ() + ((i & 4) == 0 ? .02 : .98));
            hit = miningRay(pos, eye, corner, range);
            if (hit != null) return hit;
        }
        return null;
    }

    private BlockHitResult miningRay(BlockPos pos, Vec3 eye, Vec3 aim, double range) {
        var hit = client.level.clip(new ClipContext(eye, aim, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, client.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos) && !hit.isInside()
                && eye.distanceToSqr(hit.getLocation()) <= range * range ? hit : null;
    }

    private boolean isChunkLoaded(BlockPos pos) {
        return client.level.getChunkSource().hasChunk(
                SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
    }

    private boolean isClearAnchorSpace(BlockPos pos) {
        var state = client.level.getBlockState(pos);
        return isClearAnchorSpace(
                state.getFluidState().isEmpty(),
                state.getCollisionShape(client.level, pos).isEmpty(),
                state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                        || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.SWEET_BERRY_BUSH)
                        || state.is(Blocks.WITHER_ROSE));
    }

    static boolean isClearAnchorSpace(boolean fluidEmpty, boolean collisionEmpty, boolean hazardousBlock) {
        return fluidEmpty && collisionEmpty && !hazardousBlock;
    }

    boolean isSafeAnchor(BlockPos origin, Consumer<String> rejection) {
        if (client.level == null || client.player == null) {
            if (rejection != null) rejection.accept("LEVEL_OR_PLAYER_MISSING");
            return false;
        }
        return SafeAnchorPolicy.acceptable(new SafeAnchorPolicy.Probe() {
            @Override public boolean loaded(int x, int y, int z) {
                return isChunkLoaded(new BlockPos(x, y, z));
            }
            @Override public boolean solidFloor(int x, int y, int z) {
                BlockPos p = new BlockPos(x, y, z);
                return !client.level.getBlockState(p).getCollisionShape(client.level, p).isEmpty();
            }
            @Override public String feetAndHeadFailure(int x, int y, int z) {
                BlockPos p = new BlockPos(x, y, z);
                if (!isClearAnchorSpace(p)) return "FEET_OCCUPIED";
                return isClearAnchorSpace(p.above()) ? null : "HEAD_OCCUPIED";
            }
            @Override public String fluidFailure(int x, int y, int z, int radius) {
                for (int dx=-radius; dx<=radius; dx++)
                    for (int dy=-1; dy<=1; dy++)
                        for (int dz=-radius; dz<=radius; dz++) {
                            BlockPos p = new BlockPos(x+dx, y+dy, z+dz);
                            if (!isChunkLoaded(p)) return "UNLOADED_FLUID_PROBE";
                            if (client.level.getFluidState(p).is(FluidTags.LAVA)) return "LAVA_NEARBY";
                        }
                return null;
            }
            @Override public boolean hostileMobWithin(int x, int y, int z, int radius) {
                AABB area = new AABB(x-radius,y-radius,z-radius,x+radius+1,y+radius+1,z+radius+1);
                return !client.level.getEntitiesOfClass(Entity.class, area, e -> e instanceof Enemy).isEmpty();
            }
            @Override public String ledgeFailure(int x, int y, int z, int radius, int maxDrop) {
                for (int dx=-radius; dx<=radius; dx++)
                    for (int dz=-radius; dz<=radius; dz++) {
                        BlockPos edge = new BlockPos(x+dx,y-1,z+dz);
                        boolean hasFloor = false;
                        for (int drop=0; drop<maxDrop; drop++) {
                            BlockPos p = edge.below(drop);
                            if (!isChunkLoaded(p)) return "UNLOADED_SUPPORT_PROBE";
                            if (!client.level.getBlockState(p).getCollisionShape(client.level, p).isEmpty()) {
                                hasFloor = true;
                                break;
                            }
                        }
                        if (!hasFloor) return "UNSAFE_LEDGE";
                    }
                return null;
            }
        }, origin.getX(), origin.getY(), origin.getZ(), rejection);
    }

    private static boolean hasHarmfulConsumeEffect(ItemStack stack) {
        Consumable consumable = stack.get(DataComponents.CONSUMABLE);
        if (consumable == null) return false;
        for (var effect : consumable.onConsumeEffects()) {
            if (effect instanceof ApplyStatusEffectsConsumeEffect statusEffect) {
                for (var instance : statusEffect.effects()) {
                    if (instance.getEffect().value().getCategory() == MobEffectCategory.HARMFUL) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    boolean isEatingFood() {
        return plan.action() == GuardPlan.Action.EAT_FOOD || eatTicks > 0;
    }

    List<FoodPolicy.FoodCandidate> collectPlayerFoodCandidates() {
        if (client.player == null) return List.of();
        return collectPlayerFoodCandidates(client.player);
    }

    private static List<FoodPolicy.FoodCandidate> collectPlayerFoodCandidates(LocalPlayer player) {
        var inventory = player.getInventory();
        int hotbarSize = inventory.getSelectionSize();
        List<FoodPolicy.FoodCandidate> candidates = new ArrayList<>();
        for (int slot = 0; slot < 36 && slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) continue;
            FoodProperties food = stack.get(DataComponents.FOOD);
            if (food == null) continue;
            String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            boolean inHotbar = slot < hotbarSize;
            candidates.add(new FoodPolicy.FoodCandidate(
                    slot, inHotbar, itemId, food.nutrition(), food.saturation(),
                    hasHarmfulConsumeEffect(stack), stack.getCount()));
        }
        return candidates;
    }

    private FoodPolicy.Selection selectBestPlayerFood(LocalPlayer player, int foodLevel) {
        return FoodPolicy.selectBestFood(collectPlayerFoodCandidates(player), foodLevel);
    }

    private int chooseFoodHotbarSlot(net.minecraft.world.entity.player.Inventory inv) {
        for (int s = 0; s < 9; s++) {
            if (inv.getItem(s).isEmpty()) return s;
        }
        for (int s = 8; s >= 0; s--) {
            if (!inv.getItem(s).isDamageableItem()) return s;
        }
        return 8;
    }

    private void attemptEatFromHotbar() {
        if (client.player == null || useInput.owns(UseOwner.SHIELD)) return;
        if (client.player.isUsingItem() && (!useInput.owns(UseOwner.FOOD)
                || client.player.getUsedItemHand() != InteractionHand.MAIN_HAND
                || !client.player.getUseItem().has(DataComponents.FOOD))) {
            releaseFoodUseKey();
            return;
        }
        var inventory = client.player.getInventory();
        int foodLevel = client.player.getFoodData().getFoodLevel();
        FoodPolicy.Selection selection = selectBestPlayerFood(client.player, foodLevel);
        if (!selection.found()) {
            releaseFoodUseKey();
            return;
        }
        if (lastFoodDuringEat < 0 || foodLevel > lastFoodDuringEat) {
            lastFoodDuringEat = foodLevel;
            eatTicks = 0;
        }
        eatTicks++;
        if (eatTicks >= configSupplier.get().eatTimeoutTicks()) {
            int timedOutTicks = eatTicks;
            releaseFoodUseKey();
            eatTimedOut = true;
            lastFoodAtEatTimeout = foodLevel;
            LOG.warn("MCAICORE eat_timeout ticks={} action=abort_eat", timedOutTicks);
            return;
        }
        int chosen = selection.slot();
        if (!selection.inHotbar()) {
            // A foreign menu prevents a swap, but must not reset the attempt deadline.
            if (eatTicks == 1 || client.gameMode == null || client.player.containerMenu != client.player.inventoryMenu) {
                releaseFoodInput();
                return;
            }
            int targetHotbar = chooseFoodHotbarSlot(inventory);
            long call21 = Flight.attempt("FabricWorldPort.handleContainerInput", "slot", selection.slot(), "button", targetHotbar, "operation", ContainerInput.SWAP);
            client.gameMode.handleContainerInput(InventoryMenu.CONTAINER_ID, selection.slot(), targetHotbar, ContainerInput.SWAP, client.player);
            Flight.returned("FabricWorldPort.handleContainerInput", call21);
            chosen = targetHotbar;
        }
        if (!useInput.claim(UseOwner.FOOD)) return;
        long call22 = Flight.attempt("FabricWorldPort.setSelectedSlot", "slot", chosen);
        inventory.setSelectedSlot(chosen);
        Flight.returned("FabricWorldPort.setSelectedSlot", call22);
        boolean facingBlock = client.hitResult != null
                && client.hitResult.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK;
        if (isAutonomousScreen() || facingBlock || guiFoodUser == client.player) {
            // Holding Use over the workstation would immediately reopen it. Start item use directly.
            if (!client.player.isUsingItem() && client.gameMode != null) {
                long call23 = Flight.attempt("FabricWorldPort.useItem");
                client.gameMode.useItem(client.player, InteractionHand.MAIN_HAND);
                Flight.returned("FabricWorldPort.useItem", call23);
                if (client.player.isUsingItem()) guiFoodUser = client.player;
            }
            if (isAutonomousScreen() || !client.player.isUsingItem()) return;
        }
        // Keep vanilla's binding down only after food use starts over an interactable block.
        long call24 = Flight.attempt("FabricWorldPort.hold");
        useInput.hold(UseOwner.FOOD, client.options.keyUse::setDown);
        Flight.returned("FabricWorldPort.hold", call24);
    }

    boolean ownsFoodInput() {
        return guiFoodUser != null && guiFoodUser == client.player;
    }

    boolean drawBow() {
        var p = client.player;
        if (p == null || p.isUsingItem() || client.gameMode == null || !p.getMainHandItem().is(Items.BOW)
                || isManualInputDown() || isGuiOpen() || !useInput.claim(UseOwner.BOW)) return false;
        long call = Flight.attempt("FabricWorldPort.drawBow");
        client.gameMode.useItem(p, InteractionHand.MAIN_HAND);
        Flight.returned("FabricWorldPort.drawBow", call);
        if (!p.isUsingItem() || !p.getUseItem().is(Items.BOW)) {
            releaseBow(false);
            return false;
        }
        useInput.hold(UseOwner.BOW, client.options.keyUse::setDown);
        return true;
    }

    boolean drawingBow() {
        return useInput.owns(UseOwner.BOW) && client.player != null && client.player.isUsingItem()
                && client.player.getUsedItemHand() == InteractionHand.MAIN_HAND
                && client.player.getUseItem().is(Items.BOW);
    }

    void releaseBow(boolean fire) {
        if (!useInput.owns(UseOwner.BOW)) return;
        var key = client.options.keyUse;
        boolean human = isWindowActive() && !isGuiOpen() && isGameplayKeyDown(key);
        boolean using = drawingBow();
        useInput.release(UseOwner.BOW, () -> human, key::setDown);
        if (!using || human) return;
        if (fire && client.gameMode != null) {
            long call = Flight.attempt("FabricWorldPort.releaseArrow");
            client.gameMode.releaseUsingItem(client.player);
            Flight.returned("FabricWorldPort.releaseArrow", call);
        } else {
            // RELEASE_USE_ITEM would fire the drawn bow during a takeover.
            client.player.stopUsingItem();
        }
    }

    private void releaseFoodUseKey() {
        eatTicks = 0;
        lastFoodDuringEat = -1;
        releaseFoodInput();
    }

    private void releaseFoodInput() {
        if (!useInput.owns(UseOwner.FOOD)) return;
        var use = client.options.keyUse;
        // Remove the Guard's contribution using the current physical binding.
        boolean humanUse = isWindowActive() && !isGuiOpen() && isGameplayKeyDown(use);
        long call25 = Flight.attempt("FabricWorldPort.release");
        useInput.release(UseOwner.FOOD, () -> humanUse, use::setDown);
        Flight.returned("FabricWorldPort.release", call25);
        if (client.player != null && client.player == lastSeenPlayer && client.player.isUsingItem()
                && client.player.getUsedItemHand() == InteractionHand.MAIN_HAND
                && client.player.getUseItem().has(DataComponents.FOOD)
                && !humanUse && client.gameMode != null) {
            long call26 = Flight.attempt("FabricWorldPort.releaseUsingItem");
            client.gameMode.releaseUsingItem(client.player);
            Flight.returned("FabricWorldPort.releaseUsingItem", call26);
        }
        guiFoodUser = null;
    }

    private void applySwimUpOverride(boolean active) {
        if (active) {
            long call27 = Flight.attempt("FabricWorldPort.setInputForceState", "jump", true);
            baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, true);
            Flight.returned("FabricWorldPort.setInputForceState", call27);
        } else {
            releaseSwimUpOverride();
        }
    }

    private void releaseSwimUpOverride() {
        if (seekAirEpisode.isSwimUpOverrideActive()) {
            long call28 = Flight.attempt("FabricWorldPort.setInputForceState", "jump", false);
            baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, false);
            Flight.returned("FabricWorldPort.setInputForceState", call28);
            seekAirEpisode.clearSwimUpOverride();
        }
    }

    boolean isGuiOpen() {
        return client.gui != null && (client.gui.screen() != null || client.gui.overlay() != null);
    }

    boolean isAutonomousScreen() {
        return client.gui != null && client.gui.overlay() == null
                && configSupplier.get().executionSettings().allowsOpenScreen(client.gui.screen());
    }

    static boolean isManualInputActive(boolean windowActive, boolean guiOpen, boolean physicalInputDown) {
        return windowActive && !guiOpen && physicalInputDown;
    }

    private boolean isWindowActive() {
        return client != null && client.isWindowActive();
    }

    /** Samples the current bindings directly so Guard and Baritone key overrides cannot trigger takeover. */
    boolean isManualInputDown() {
        return isWindowActive() && !isGuiOpen() && matchesManualBinding(this::isGameplayKeyDown);
    }

    /** Movement-only query retained for callers that sample movement separately from Attack and Use. */
    public boolean isManualMovementTakeover() {
        return isWindowActive() && !isGuiOpen() && client.options != null
                && matchesMovementBinding(this::isGameplayKeyDown);
    }

    /** Stage C1: Baritone is actually moving the player (path or task process). Query only. */
    public boolean isBaritoneDriving() {
        return baritone.getPathingBehavior().isPathing()
                || baritone.getMineProcess().isActive()
                || baritone.getCustomGoalProcess().isActive();
    }

    private boolean isPlayerDeadOrRespawned() {
        return client.player == null
                || !client.player.isAlive()
                || client.player.isDeadOrDying()
                || (lastSeenPlayer != null && lastSeenPlayer != client.player);
    }

    boolean matchesManualBinding(Predicate<KeyMapping> matches) {
        if (client == null || client.options == null) return false;
        var options = client.options;
        return matches.test(options.keyAttack) || matches.test(options.keyUse)
                || matches.test(options.keySprint) || matchesMovementBinding(matches);
    }

    private boolean matchesMovementBinding(Predicate<KeyMapping> matches) {
        var options = client.options;
        return matches.test(options.keyUp) || matches.test(options.keyDown)
                || matches.test(options.keyLeft) || matches.test(options.keyRight)
                || matches.test(options.keyJump) || matches.test(options.keyShift);
    }

    static boolean isPhysicalKeyDown(KeyMapping mapping) {
        if (mapping == null) return false;
        return isPhysicalKeyDown(KeyMappingHelper.getBoundKeyOf(mapping));
    }

    private boolean isGameplayKeyDown(KeyMapping mapping) {
        var bound = KeyMappingHelper.getBoundKeyOf(mapping);
        return !guiPresses.contains(bound) && isPhysicalKeyDown(bound);
    }

    private static boolean isPhysicalKeyDown(InputConstants.Key bound) {
        if (bound == null || bound.equals(InputConstants.UNKNOWN)) return false;
        return switch (bound.getType()) {
            case KEYBOARD -> InputConstants.isKeyDown(bound.getValue());
            case MOUSE -> C3PhysicalInput.isMouseDown(bound.getValue());
        };
    }
}
