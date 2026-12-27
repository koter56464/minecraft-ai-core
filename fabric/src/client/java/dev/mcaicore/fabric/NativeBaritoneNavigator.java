package dev.mcaicore.fabric;

import dev.mcaicore.Flight;

import baritone.api.event.events.PathEvent;
import baritone.api.pathing.calc.IPath;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalComposite;
import baritone.api.pathing.path.IPathExecutor;
import dev.mcaicore.C4SegmentedRoute;
import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.CoreEngine;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import org.slf4j.Logger;

/**
 * Delegates complete C4 navigation legs to Baritone
 * via {@link FabricBaritonePort} and public {@code baritone.api} contracts.
 *
 * <p>All mutations execute on the Minecraft client thread. Baritone {@link PathEvent}
 * callbacks are treated as strictly advisory; arrival, safety bounds, and task/epoch
 * fencing are verified independently on every client tick.
 */
final class NativeBaritoneNavigator {

    /** Documented bounded settling thresholds for independent arrival verification. */
    static final double SETTLE_MAX_HORIZONTAL_SPEED = 0.05;
    static final int SETTLE_REQUIRED_TICKS = 2;
    static final int SETTLE_TIMEOUT_TICKS = 20;

    enum Result { MOVING, REACHED, FAILED }
    enum Alignment { READY, TURNING, DENIED }
    private static final int MAX_TURN_TICKS = 8;

    enum InputOwner { NONE, BARITONE_NATIVE }

    record LegIdentity(String taskId, long controlEpoch, long legId, Goal goal, String purpose, long startTick) { }

    record PlayerState(Point blockPos, double x, double y, double z,
                       double velX, double velY, double velZ, boolean onGround) {
        double horizontalSpeed() { return Math.hypot(velX, velZ); }
    }

    /** World and policy queries supplied by the caller on the client thread. */
    interface WorldAccess {
        PlayerState player();
        boolean isChunkLoaded(BlockPos pos);
        boolean isStandable(Point pos);
        default boolean hasDropHeadroom(Point landing) { return false; }
        default boolean shouldBrakeDescent(Point landing) { return false; }
        default boolean isPickupStandable(Point pos) { return isStandable(pos); }
        default boolean hasPickupExit(BlockPos landing, BlockPos departure) { return false; }
        boolean isWithinTravelBounds(BlockPos pos);
        boolean isProtected(BlockPos pos);
        default boolean isProtectedForPickup(BlockPos pos) { return isProtected(pos); }
        default long protectionRevision() { return 0L; }
        default boolean requiresReversibleTravel() { return false; }
        default boolean isPlayerInWater() { return false; }
        default boolean isWaterSurface(BlockPos pos) { return false; }
        default boolean hasLowWaterCeiling(BlockPos pos) { return false; }
        default boolean isOpenWaterSurface(BlockPos pos) { return false; }
    }

    /** Minimal Baritone leg operations backed by {@link FabricBaritonePort}. */
    interface Port {
        boolean isClientThread();
        boolean acquireNativeSettings();
        default boolean acquireNativeSettings(boolean reversible) { return acquireNativeSettings(); }
        default boolean acquireNativeSettings(boolean reversible, boolean travel) {
            return acquireNativeSettings(reversible);
        }
        default boolean acquireNativeSettings(boolean reversible, boolean travel, boolean allowSwimming) {
            return acquireNativeSettings(reversible, travel);
        }
        void restoreNativeSettings();
        void startNativeGoal(Goal goal);
        default void prepareDeparture(Goal goal, long epoch) { }
        default boolean awaitingTurn(Goal goal) { return false; }
        boolean ownsCustomGoal(Goal goal);
        void refreshNativeGoal(Goal goal);
        default void observeRoute(List<Point> points, String event) {}
        void cancelNativeGoal(boolean hard, String reason);
        Goal activeGoal();
        boolean isPathing();
        boolean isCalcInProgress();
        boolean isCustomGoalActive();
        IPathExecutor currentPath();
        default void facePath(IPathExecutor path, long epoch) { }
        default Alignment alignDeparture(float bearing, long epoch) { return Alignment.READY; }
        IPathExecutor nextPath();
    }


    private final Port port;
    private final WorldAccess world;
    private final Supplier<CoreEngine.Token> tokenSupplier;
    private final Runnable beforeBaritoneEntry;
    private final Logger log;

    private long nextLegId = 1;
    private LegIdentity activeLeg;
    private Float departureBearing;
    private long publishedEpoch = Long.MIN_VALUE;
    private final MovementWindow movement = new MovementWindow();
    private final WaterTransit swim = new WaterTransit();
    private final java.util.Map<Point, Long> loopTargets = new java.util.HashMap<>();
    private static final int MAX_SEALED_BARRIERS = 64;
    private static final long SEALED_BARRIER_TTL = 300L;
    private final java.util.LinkedHashMap<BlockPos, Long> sealedOverhangBarriers =
            new java.util.LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<BlockPos, Long> eldest) {
                    return size() > MAX_SEALED_BARRIERS;
                }
            };
    private long movementEpoch = Long.MIN_VALUE;
    private List<Point> activeGoalPoints = List.of();
    private Predicate<Point> activeTarget;
    private InputOwner inputOwner = InputOwner.NONE;
    private long planningStartTick;
    private long calcWaitStartTick = Long.MIN_VALUE;
    private long lastProgressTick;
    private double bestDistance;
    private double lastX, lastY, lastZ;
    private double legInitialGoalDist, legTravelXZ, legPrevX, legPrevZ;
    private boolean hasLastPos;
    private boolean settling;
    private boolean continuousFollow;
    private BlockPos pickupDeparture;
    private long nextFollowCheck;
    private long landingWaitStart;
    private boolean landingCorrectionUsed;
    private long settleStartTick;
    private int settledTicks;
    private int planningLimit = C4SegmentedRoute.PLANNING_TIMEOUT;
    private String lastFailure;
    private String firstFailure;
    private String globalRejection;
    private String lastReportedReason;
    private long lastReportedTick = Long.MIN_VALUE;
    private long requestTick;
    private int rejectedBounds, rejectedProtection, rejectedUnloaded;

    // A failed long path is not a permanent ban on the physical HOME.
    // Reopen only this endpoint after a successful short, grounded relay.
    void reachedHomeRelay(BlockPos feet, BlockPos home, boolean grounded) {
        if (nearHomeAfterRelay(feet, home, grounded)) {
            loopTargets.remove(new Point(home.getX(), home.getY(), home.getZ()));
        }
    }

    static boolean nearHomeAfterRelay(BlockPos feet, BlockPos home, boolean grounded) {
        return grounded && feet.getY() == home.getY() && feet.distSqr(home) <= 9;
    }

    void recordProgress() { movement.clear(); swim.clear(); }

    void observeWater(long epoch, long tick) {
        if (movementEpoch != epoch) {
            movementEpoch = epoch;
            recordProgress();
            loopTargets.clear();
            sealedOverhangBarriers.clear();
        }
        var p = world.player();
        if (p != null) swim.sample(tick, world.isPlayerInWater(), p.x(), p.y(), p.z());
    }

    private static final int MAX_BYPASS_ACTIVATIONS = 4;
    private final java.util.ArrayDeque<Point> bypassWaypoints = new java.util.ArrayDeque<>();
    private Point bypassCurrentWaypoint;
    private Goal bypassGoal;
    private Goal previousLegGoal;
    private int bypassActivations;
    private BlockPos deferredOverhangPos;

    private Goal activeBaritoneGoal() {
        return bypassGoal != null ? bypassGoal : (activeLeg != null ? activeLeg.goal() : null);
    }

    private WaterOverhangBypass.Grid overhangGrid(boolean isPickup) {
        return new WaterOverhangBypass.Grid() {
            @Override public boolean isLoaded(BlockPos pos) { return world.isChunkLoaded(pos); }
            @Override public boolean isAllowed(BlockPos pos) {
                return world.isWithinTravelBounds(pos)
                        && !(isPickup ? world.isProtectedForPickup(pos) : world.isProtected(pos));
            }
            @Override public boolean isStandable(BlockPos pos) {
                Point pt = new Point(pos.getX(), pos.getY(), pos.getZ());
                return isPickup ? world.isPickupStandable(pt) : world.isStandable(pt);
            }
            @Override public boolean isWaterSurface(BlockPos pos) { return world.isWaterSurface(pos); }
            @Override public boolean isOpenWaterSurface(BlockPos pos) { return world.isOpenWaterSurface(pos); }
            @Override public boolean hasLowWaterCeiling(BlockPos pos) { return world.hasLowWaterCeiling(pos); }
        };
    }

    private void advanceBypassWaypoint(long tick) {
        Goal oldGoal = activeBaritoneGoal();
        Point next = bypassWaypoints.pollFirst();
        if (next != null) {
            bypassCurrentWaypoint = next;
            bypassGoal = new GoalBlock(toBlockPos(next));
        } else {
            bypassCurrentWaypoint = null;
            bypassGoal = null;
        }
        Goal newGoal = activeBaritoneGoal();
        if (oldGoal != null && oldGoal != newGoal) {
            previousLegGoal = oldGoal;
        }
        checkedCurrent = null;
        checkedNext = null;
        checkedCurrentPath = null;
        checkedNextPath = null;
        checkedCurrentLength = 0;
        checkedNextLength = 0;
        advisoryCalcFailed = false;
        advisoryCanceled = false;
        planningStartTick = tick;
        bestDistance = Double.POSITIVE_INFINITY;
        port.startNativeGoal(newGoal);
        var p = world.player();
        if (p != null && atRest(p) && !world.isPlayerInWater() && activeLeg != null && mayAlign(activeLeg.purpose())) {
            port.prepareDeparture(newGoal, activeLeg.controlEpoch());
        }
    }

    private void blockActiveGoalsForOverhang(long tick, BlockPos playerBlock) {
        if (!activeGoalPoints.isEmpty()) {
            for (Point point : activeGoalPoints) {
                loopTargets.put(point, tick + 300);
            }
        }
    }

    private void recordSealedOverhangBarrier(BlockPos pos, long tick) {
        if (pos == null) return;
        BlockPos key = new BlockPos(pos.getX(), pos.getY(), pos.getZ());
        sealedOverhangBarriers.put(key, tick + SEALED_BARRIER_TTL);
    }

    boolean hasSealedOverhangBarrier(BlockPos pos, long tick) {
        if (pos == null) return false;
        BlockPos key = new BlockPos(pos.getX(), pos.getY(), pos.getZ());
        Long until = sealedOverhangBarriers.get(key);
        if (until == null) return false;
        if (tick >= until) {
            sealedOverhangBarriers.remove(key);
            return false;
        }
        return true;
    }

    int sealedOverhangBarrierCount(long tick) {
        sealedOverhangBarriers.values().removeIf(until -> tick >= until);
        return sealedOverhangBarriers.size();
    }

    private BlockPos upcomingDryShore() {
        if (activeLeg == null || bypassGoal != null || !port.isPathing()) return null;
        var executor = port.currentPath();
        var path = executor == null ? null : executor.getPath();
        if (path == null || path.getGoal() != activeLeg.goal() || path.positions().isEmpty()) return null;
        var positions = path.positions();
        var end = positions.getLast();
        Point goal = new Point(end.getX(), end.getY(), end.getZ());
        if (!activeGoalPoints.contains(goal) || !world.isChunkLoaded(end) || !world.isStandable(goal)) return null;
        var p = world.player();
        if (p == null) return null;
        int cursor = Math.max(0, Math.min(executor.getPosition(), positions.size() - 1));
        int nearest = cursor;
        double bestSq = Double.POSITIVE_INFINITY;
        for (int i = cursor; i < positions.size(); i++) {
            BlockPos raw = positions.get(i);
            double dx = raw.getX() + 0.5 - p.x(), dz = raw.getZ() + 0.5 - p.z();
            double dSq = dx * dx + dz * dz;
            if (dSq < bestSq) {
                bestSq = dSq;
                nearest = i;
            }
        }
        double maxDistSq = WaterTransit.MAX_REMAINING_SHORE_DIST * WaterTransit.MAX_REMAINING_SHORE_DIST;
        for (int i = Math.min(nearest + 1, positions.size() - 1); i < positions.size(); i++) {
            BlockPos raw = positions.get(i);
            BlockPos cell = new BlockPos(raw.getX(), raw.getY(), raw.getZ());
            if (!world.isChunkLoaded(cell)) return null;
            if (!world.isWaterSurface(cell) && world.isStandable(new Point(cell.getX(), cell.getY(), cell.getZ()))) {
                if (Math.abs(cell.getY() - p.y()) > 2.0) return null;
                double dx = cell.getX() + 0.5 - p.x(), dz = cell.getZ() + 0.5 - p.z();
                return dx * dx + dz * dz <= maxDistSq ? cell : null;
            }
        }
        return null;
    }

    boolean requestShore(long tick, boolean breathingAtSurface) {
        if (breathingAtSurface && swim.needsShoreCheck(tick)) {
            BlockPos shore = upcomingDryShore();
            if (shore != null && swim.canFinishCrossing(tick, shore.getX() + 0.5, shore.getZ() + 0.5)) {
                return false;
            }
        }
        if (!swim.needsShore(tick)) return false;
        if (!activeGoalPoints.isEmpty()) {
            var p = world.player();
            var blocked = activeGoalPoints.stream().min(java.util.Comparator.comparingDouble(
                    point -> toBlockPos(point).distSqr(BlockPos.containing(p.x(), p.y(), p.z())))).orElseThrow();
            loopTargets.put(blocked, tick + 300);
        }
        swim.handled();
        movement.clear();
        return true;
    }

    void resetFailures() {
        recordProgress();
        firstFailure = globalRejection = lastReportedReason = null;
    }

    String fatalFailure() { return globalRejection; }

    String failureOr(String fallback) {
        String primary = globalRejection != null ? globalRejection : firstFailure;
        if (primary == null) return fallback;
        Flight.event("Failure", "native", "primaryFailure", primary, "fallbackFailure", fallback);
        return primary;
    }

    private void noteFailure(String reason) {
        if (firstFailure == null) firstFailure = reason;
        if (globalFailure(reason)) globalRejection = reason;
    }
    private IPathExecutor checkedCurrent;
    private IPathExecutor checkedNext;
    private IPath checkedCurrentPath;
    private IPath checkedNextPath;
    private int checkedCurrentLength;
    private int checkedNextLength;
    private long checkedProtectionRevision = Long.MIN_VALUE;

    // Advisory-only callback latches; never directly mutate mission state.
    private boolean advisoryCalcFailed;
    private IPath failedContinuation;
    private IPath previousFailedSegment;
    private int continuationFailures;
    private boolean advisoryCanceled;
    private PathEvent lastAdvisoryEvent;

    NativeBaritoneNavigator(Port port, WorldAccess world, Supplier<CoreEngine.Token> tokenSupplier,
                            Runnable beforeBaritoneEntry, Logger log) {
        this.port = Objects.requireNonNull(port, "port");
        this.world = Objects.requireNonNull(world, "world");
        this.tokenSupplier = Objects.requireNonNull(tokenSupplier, "tokenSupplier");
        this.beforeBaritoneEntry = Objects.requireNonNull(beforeBaritoneEntry, "beforeBaritoneEntry");
        this.log = Objects.requireNonNull(log, "log");
    }

    boolean isActive() { return activeLeg != null; }
    InputOwner inputOwner() { return inputOwner; }
    LegIdentity activeLeg() { return activeLeg; }
    private boolean pendingGoalRefresh;

    boolean ownsHunt(long epoch) {
        return continuousFollow && activeLeg != null && activeLeg.controlEpoch() == epoch
                && "FOOD_HUNT_MOB".equals(activeLeg.purpose()) && isTokenValid(activeLeg)
                && port.ownsCustomGoal(activeLeg.goal())
                && (port.activeGoal() == activeLeg.goal() || pendingGoalRefresh);
    }
    String lastFailure() { return lastFailure; }
    PathEvent lastAdvisoryEvent() { return lastAdvisoryEvent; }

    /**
     * Advisory Baritone callback. Rejects uncorrelated or stale events unless they match
     * the currently active leg's exact {@link Goal} instance and live task/epoch token.
     */
    void onPathEvent(PathEvent event) {
        if (event == null || activeLeg == null || departureBearing != null) return;
        if (!port.isClientThread()) return;
        if (!isTokenValid(activeLeg)) return;
        Goal currentGoal = port.activeGoal();
        Goal expectedGoal = activeBaritoneGoal();
        if (currentGoal != expectedGoal && (previousLegGoal == null || currentGoal != previousLegGoal)) return;
        Flight.event("RouteState", "advisory", "event", event, "attribution", "INDETERMINATE");
        lastAdvisoryEvent = event;
        if (event == PathEvent.NEXT_CALC_FAILED && "GOAL_EXPLORE_CHUNK".equals(activeLeg.purpose())) {
            var executor = port.currentPath();
            failedContinuation = executor == null ? null : executor.getPath();
        } else if (event != PathEvent.NEXT_SEGMENT_CALC_STARTED) {
            failedContinuation = previousFailedSegment = null;
        }
        if (event == PathEvent.CALC_FAILED || event == PathEvent.NEXT_CALC_FAILED) {
            advisoryCalcFailed = true;
        } else if (event == PathEvent.CANCELED) {
            advisoryCanceled = true;
        }
    }

    /** Supplies a bounded set of interaction endpoints for Baritone to route to. */
    static boolean withinCenterReach(int dx, int dy, int dz, double eyeHeight, double reach) {
        double vertical = dy + eyeHeight - .5;
        return dx * dx + dz * dz + vertical * vertical <= reach * reach + 1e-8;
    }

    List<Point> interactionGoals(Point target, double eyeHeight, double reach, Predicate<Point> canInteract) {
        requireClientThread();
        PlayerState player = world.player();
        if (player == null) return List.of();
        BlockPos origin = toBlockPos(player.blockPos());
        List<Point> cells = new ArrayList<>();
        // Support full survival reach below target (eye=1.62 + reach=4.5 -> up to 5 blocks below target!).
        for (int dx = -4; dx <= 4; dx++) {
            for (int dy = -5; dy <= 2; dy++) {
                for (int dz = -4; dz <= 4; dz++) {
                    if (dx * dx + dz * dz > 18) continue;
                    // Skip impossible centre rays before world lookups. Preserve
                    // the actual player's off-centre ray and live hit fallback.
                    if (!withinCenterReach(dx, dy, dz, eyeHeight, reach)
                            && (target.x() + dx != origin.getX() || target.y() + dy != origin.getY()
                            || target.z() + dz != origin.getZ())) continue;
                    Point cell = target.offset(dx, dy, dz);
                    BlockPos pos = toBlockPos(cell);
                    if (world.isChunkLoaded(pos) && world.isWithinTravelBounds(pos) && !world.isProtected(pos)
                            && world.isStandable(cell) && canInteract.test(cell)) cells.add(cell);
                }
            }
        }
        // Prefer cells minimizing vertical travel from player + horizontal distance.
        cells.sort(java.util.Comparator.comparingDouble(cell -> {
            int dy = Math.abs(cell.y() - origin.getY());
            double dx = cell.x() - origin.getX();
            double dz = cell.z() - origin.getZ();
            return dx * dx + dz * dz + dy * dy * 6.0;
        }));
        return cells.size() > 24 ? List.copyOf(cells.subList(0, 24)) : cells;
    }

    /**
     * Begins a complete native Baritone navigation leg to one or more candidate goal cells.
     * Pre-validates thread, token, travel bounds, protected cells, and loaded chunks before
     * mutating Baritone settings or issuing {@code setGoalAndPath}.
     */
    static boolean globalFailure(String code) {
        return code != null && switch (code) {
            case "PLAYER_OUTSIDE_TRAVEL_BOUNDS", "PLAYER_CHUNK_UNLOADED", "NO_PLAYER",
                    "PLAYER_IN_PROTECTED_AREA", "NO_ACTIVE_TOKEN", "SETTINGS_OWNED_BY_GUARD",
                    "TOKEN_OR_EPOCH_INVALIDATED", "TRAVEL_BOUND_EXCEEDED", "PROTECTED_AREA_VIOLATION",
                    "CHUNK_UNLOADED", "PLAYER_OUTSIDE_HOME_RADIUS", "START_EXCEPTION", "FOREIGN_GOAL_DETECTED" -> true;
            default -> false;
        };
    }

    private boolean rejectStart(String reason) {
        lastFailure = reason;
        noteFailure(reason);
        if (!reason.equals(lastReportedReason) || requestTick - lastReportedTick >= 20) {
            Flight.event("RouteRejected", "native", "reason", reason, "global", globalFailure(reason),
                    "bounds", rejectedBounds, "protected", rejectedProtection, "unloaded", rejectedUnloaded);
            lastReportedTick = requestTick;
            lastReportedReason = reason;
        }
        return false;
    }

    boolean startLeg(String purpose, List<Point> candidateGoals, Predicate<Point> targetPredicate,
                     long tick, int planningLimitTicks) {
        return startLeg(purpose, candidateGoals, targetPredicate, tick, planningLimitTicks, false);
    }

    boolean startLeg(String purpose, List<Point> candidateGoals, Predicate<Point> targetPredicate,
                     long tick, int planningLimitTicks, boolean allowDescentOverride) {
        requireClientThread();
        lastFailure = null;
        requestTick = tick;
        rejectedBounds = rejectedProtection = rejectedUnloaded = 0;
        if (activeLeg != null) {
            cancelSafe("REPLACED_BY_NEW_LEG");
        }
        CoreEngine.Token tok = tokenSupplier.get();
        if (tok == null || tok.taskId() == null) {
            lastFailure = "NO_ACTIVE_TOKEN";
            return rejectStart(lastFailure);
        }
        if (candidateGoals == null || candidateGoals.isEmpty()) {
            lastFailure = "NO_CANDIDATE_GOALS";
            return rejectStart(lastFailure);
        }
        PlayerState player = world.player();
        if (player == null) {
            lastFailure = "NO_PLAYER";
            return rejectStart(lastFailure);
        }
        BlockPos playerBlock = toBlockPos(player.blockPos());
        if (!world.isChunkLoaded(playerBlock)) {
            lastFailure = "PLAYER_CHUNK_UNLOADED";
            return rejectStart(lastFailure);
        }
        if (!world.isWithinTravelBounds(playerBlock)) {
            lastFailure = "PLAYER_OUTSIDE_TRAVEL_BOUNDS";
            return rejectStart(lastFailure);
        }
        boolean isPickup = pickupPurpose(purpose);
        if (isPickup ? world.isProtectedForPickup(playerBlock) : world.isProtected(playerBlock)) {
            lastFailure = "PLAYER_IN_PROTECTED_AREA";
            return rejectStart(lastFailure);
        }

        if (movementEpoch != tok.controlEpoch()) {
            recordProgress();
            loopTargets.clear();
            sealedOverhangBarriers.clear();
            movementEpoch = tok.controlEpoch();
        }
        loopTargets.values().removeIf(until -> tick >= until);
        sealedOverhangBarriers.values().removeIf(until -> tick >= until);
        List<Goal> validGoals = new ArrayList<>();
        List<Point> validPoints = new ArrayList<>();
        boolean sawProtected = false;
        boolean sawOutOfBounds = false;
        boolean sawUnloaded = false;
        for (Point p : candidateGoals) {
            if (loopTargets.containsKey(p)) continue;
            BlockPos bp = toBlockPos(p);
            if (!world.isChunkLoaded(bp)) { sawUnloaded = true; rejectedUnloaded++; continue; }
            if (!world.isWithinTravelBounds(bp)) { sawOutOfBounds = true; rejectedBounds++; continue; }
            if (isPickup ? world.isProtectedForPickup(bp) : world.isProtected(bp)) { sawProtected = true; rejectedProtection++; continue; }
            if (isPickup ? !world.isPickupStandable(p) : !world.isStandable(p)) continue;
            validGoals.add(new GoalBlock(bp));
            validPoints.add(p);
        }
        Flight.event("Perceived", "native.candidates", "considered", candidateGoals.size(),
                "valid", validGoals.size(), "protected", sawProtected, "bounds", sawOutOfBounds,
                "unloaded", sawUnloaded);
        if (validGoals.isEmpty()) {
            if (sawProtected) lastFailure = "GOAL_IN_PROTECTED_AREA";
            else if (sawOutOfBounds) lastFailure = "GOAL_OUTSIDE_TRAVEL_BOUNDS";
            else if (sawUnloaded) lastFailure = "GOAL_CHUNK_UNLOADED";
            else lastFailure = "NO_SAFE_GOAL";
            return rejectStart(lastFailure);
        }

        Goal goal = validGoals.size() == 1
                ? validGoals.getFirst()
                : new GoalComposite(validGoals.toArray(Goal[]::new));

        pickupDeparture = null;
        boolean allowDescent = false;
        if (isPickup && player.onGround()) {
            if (allowDescentOverride) {
                allowDescent = true;
            } else {
                for (Point vp : validPoints) {
                    BlockPos landing = toBlockPos(vp);
                    if (playerBlock.getY() - landing.getY() >= 2 && world.hasPickupExit(landing, playerBlock)) {
                        allowDescent = true;
                        break;
                    }
                }
            }
        }
        return startValidatedLeg(purpose, goal, validPoints, targetPredicate, false, tick, planningLimitTicks,
                validGoals.size(), allowDescent, allowDescentOverride);
    }

    private static boolean pickupPurpose(String purpose) {
        return "GOAL_PICKUP".equals(purpose) || "FOOD_PICKUP".equals(purpose);
    }

    private Point surveyStop;

    // Check the residual drift after releasing the route, including both axes
    // of a diagonal crossing. Let the next path choose its own initial turn.
    private boolean clearSurveyRunout(PlayerState player) {
        if (world.isPlayerInWater()) return false;
        Point p = player.blockPos();
        int x = (int) Math.floor(player.x() + 2.25 * player.velX());
        int z = (int) Math.floor(player.z() + 2.25 * player.velZ());
        if (Math.abs(x - p.x()) > 1 || Math.abs(z - p.z()) > 1) return false;
        return (x == p.x() || safeSurveyCell(new Point(x, p.y(), p.z())))
                && (z == p.z() || safeSurveyCell(new Point(p.x(), p.y(), z)))
                && (x == p.x() || z == p.z() || safeSurveyCell(new Point(x, p.y(), z)));
    }

    private boolean safeSurveyCell(Point p) {
        BlockPos b = toBlockPos(p);
        return world.isChunkLoaded(b) && world.isWithinTravelBounds(b)
                && !world.isProtected(b) && world.isStandable(p);
    }

    private boolean adjacentSurveyStop(Point p) {
        return surveyStop != null && p.y() == surveyStop.y()
                && (p.x() >> 4) == (surveyStop.x() >> 4) && (p.z() >> 4) == (surveyStop.z() >> 4)
                && Math.abs(p.x() - surveyStop.x()) <= 1 && Math.abs(p.z() - surveyStop.z()) <= 1
                && !world.isPlayerInWater();
    }

    private static boolean isFlowThroughPurpose(String purpose) {
        return "GOAL_STEP_OVER".equals(purpose) || "GOAL_HURDLE_APPROACH".equals(purpose)
                || "GOAL_ORE_APPROACH".equals(purpose) || "GOAL_APPROACH".equals(purpose)
                || "GOAL_PICKUP".equals(purpose) || "FOOD_PICKUP".equals(purpose)
                || "GOAL_EXCAVATION_STEP".equals(purpose)
                || "GOAL_SCAFFOLD_BASE".equals(purpose) || "GOAL_SCAFFOLD_EXIT".equals(purpose)
                || "FOOD_APPROACH_BLOCK".equals(purpose) || "FOOD_APPROACH_BERRY".equals(purpose);
    }

    /**
     * Begins a continuous Baritone follow leg (e.g. AltoClef {@code GoalFollowEntity}) that
     * keeps Baritone tracking a moving target without cancelling on every attack or step.
     */
    boolean startFollowLeg(String purpose, Goal goal, Predicate<Point> inRangePredicate,
                           long tick, int planningLimitTicks) {
        requireClientThread();
        lastFailure = null;
        requestTick = tick;
        rejectedBounds = rejectedProtection = rejectedUnloaded = 0;
        if (goal == null) {
            lastFailure = "NO_CANDIDATE_GOALS";
            return rejectStart(lastFailure);
        }
        return startValidatedLeg(purpose, goal, List.of(), inRangePredicate, true, tick, planningLimitTicks, 1, false, false);
    }

    private boolean scaffoldDescentOverride;

    private boolean startValidatedLeg(String purpose, Goal goal, List<Point> validPoints,
                                      Predicate<Point> targetPredicate, boolean follow,
                                      long tick, int planningLimitTicks, int goalCount,
                                      boolean allowDescent, boolean scaffoldOverride) {
        if (activeLeg != null) {
            cancelSafe("REPLACED_BY_NEW_LEG");
        }
        CoreEngine.Token tok = tokenSupplier.get();
        if (tok == null || tok.taskId() == null) {
            lastFailure = "NO_ACTIVE_TOKEN";
            return rejectStart(lastFailure);
        }
        PlayerState player = world.player();
        if (player == null) {
            lastFailure = "NO_PLAYER";
            return rejectStart(lastFailure);
        }
        BlockPos playerBlock = toBlockPos(player.blockPos());
        if (!world.isChunkLoaded(playerBlock)) {
            lastFailure = "PLAYER_CHUNK_UNLOADED";
            return rejectStart(lastFailure);
        }
        if (!world.isWithinTravelBounds(playerBlock)) {
            lastFailure = "PLAYER_OUTSIDE_TRAVEL_BOUNDS";
            return rejectStart(lastFailure);
        }
        boolean isPickup = pickupPurpose(purpose);
        if (isPickup ? world.isProtectedForPickup(playerBlock) : world.isProtected(playerBlock)) {
            lastFailure = "PLAYER_IN_PROTECTED_AREA";
            return rejectStart(lastFailure);
        }

        // Synchronize entry transition: clear any C4 synthetic inputs/breaking before Baritone takes over.
        beforeBaritoneEntry.run();
        boolean reversible = isPickup ? !allowDescent : world.requiresReversibleTravel();
        // Open terrain legs can use native non-editing jumps and swimming. Precision pickup,
        // scaffold, HOME and Guard retain their existing profiles.
        boolean travel = switch (purpose) {
            case "NAV_TEST_PARKOUR", "GOAL_APPROACH", "GOAL_ORE_APPROACH", "GOAL_EXPLORE_CHUNK",
                    "FOOD_APPROACH_BLOCK", "FOOD_APPROACH_BERRY" -> true;
            default -> false;
        };
        // Prohibit voluntary swimming into deep water from dry land; allow swimming only to exit water.
        boolean allowSwim = world.isPlayerInWater();
        if (!port.acquireNativeSettings(reversible, travel, allowSwim)) {
            lastFailure = "SETTINGS_OWNED_BY_GUARD";
            return rejectStart(lastFailure);
        }

        long legId = nextLegId++;
        LegIdentity identity = new LegIdentity(tok.taskId().toString(), tok.controlEpoch(), legId, goal, purpose, tick);
        try {
            inputOwner = InputOwner.BARITONE_NATIVE;
            activeLeg = identity;
            activeGoalPoints = List.copyOf(validPoints);
            activeTarget = Objects.requireNonNull(targetPredicate, "targetPredicate");
            continuousFollow = follow;
            pickupDeparture = allowDescent && !scaffoldOverride ? playerBlock : null;
            scaffoldDescentOverride = scaffoldOverride;
            pendingGoalRefresh = false;
            nextFollowCheck = tick + 10;
            planningStartTick = tick;
            calcWaitStartTick = Long.MIN_VALUE;
            lastProgressTick = tick;
            bestDistance = Double.POSITIVE_INFINITY;
            lastX = player.x();
            lastY = player.y();
            lastZ = player.z();
            legPrevX = player.x();
            legPrevZ = player.z();
            legTravelXZ = 0.0;
            legInitialGoalDist = (!follow && !activeGoalPoints.isEmpty()) ? nearestGoalDistance(player) : 0.0;
            hasLastPos = true;
            settling = false;
            surveyStop = null;
            landingWaitStart = -1;
            landingCorrectionUsed = false;
            settleStartTick = -1;
            settledTicks = 0;
            planningLimit = Math.max(1, planningLimitTicks);
            checkedCurrent = null;
            checkedNext = null;
            advisoryCalcFailed = false;
            advisoryCanceled = false;
            lastAdvisoryEvent = null;
            bypassWaypoints.clear();
            bypassCurrentWaypoint = null;
            bypassGoal = null;
            previousLegGoal = null;
            bypassActivations = 0;
            deferredOverhangPos = null;

            Flight.plan("native.start", "purpose", purpose, "follow", follow, "limit", planningLimit);
            if (Flight.enabled()) {
                boolean mining = switch (purpose) {
                    case "GOAL_APPROACH", "GOAL_ORE_APPROACH", "TREE_APPROACH", "FIXED_TREE_APPROACH" -> true;
                    default -> false;
                };
                boolean reachable = mining && targetPredicate.test(player.blockPos());
                Flight.event("RouteRequested", "native", "leg", legId, "purpose", purpose, "goals", goalCount,
                        "follow", follow, "limit", planningLimit, "miningApproach", mining,
                        "reachableBeforeMove", mining ? reachable : null, "unnecessaryRequests", reachable ? 1 : 0);
                for (int i = 0; i < Math.min(validPoints.size(), 16); i++)
                    Flight.event("RouteCandidate", "native", "candidate", i, "destination", toBlockPos(validPoints.get(i)));
            }
            // Rotate from rest before asking Baritone to sprint. Never
            // interrupt an existing executor, a jump, a pickup or a chase.
            // The first step of a cold executor can be an uninterruptible jump.
            // Subsequent turns use the actual first path, even if HOME is behind a wall.
            // A short step after a cut or table break can finish before
            // a half-turn. Face the single verified stance from rest,
            // even in the same epoch, before the first movement input.
            var landing = activeGoalPoints.size() == 1 ? activeGoalPoints.getFirst() : null;
            boolean shortStep = landing != null && faceShortStep(purpose, playerBlock, landing);
            if ((shortStep || (publishedEpoch != identity.controlEpoch() && mayAlign(purpose)))
                    && !follow && atRest(player) && planningLimit > MAX_TURN_TICKS
                    && !world.isPlayerInWater() && idleExecutor() && !targetPredicate.test(player.blockPos())) {
                if (shortStep) {
                    departureBearing = (float) Math.toDegrees(Math.atan2(
                            player.x() - landing.x() - .5, landing.z() + .5 - player.z()));
                } else {
                    departureBearing = TravelLook.departure(activeGoalPoints, player.x(), player.y(), player.z(), step -> {
                        var pos = toBlockPos(step);
                        return world.isChunkLoaded(pos) && world.isWithinTravelBounds(pos)
                                && !world.isProtected(pos) && world.isStandable(step)
                                && (step.y() >= playerBlock.getY() || world.hasDropHeadroom(step));
                    });
                }
            }
            if (departureBearing == null) {
                publishLeg();
            } else {
                Alignment alignment = port.alignDeparture(departureBearing, identity.controlEpoch());
                if (alignment == Alignment.DENIED) {
                    failHard("DEPARTURE_DENIED");
                    return false;
                }
                if (alignment == Alignment.READY) publishLeg();
            }
            log.info("MCAICORE N2 leg_started purpose={} legId={} taskId={} epoch={} goals={}",
                    purpose, legId, identity.taskId(), identity.controlEpoch(), goalCount);
            return true;
        } catch (RuntimeException ex) {
            clearStateAndCancel(true, "START_EXCEPTION");
            lastFailure = "START_EXCEPTION";
            rejectStart(lastFailure);
            throw ex;
        }
    }

    private static boolean faceShortStep(String purpose, BlockPos start, Point landing) {
        int rise = landing.y() - start.getY();
        int dx = landing.x() - start.getX(), dz = landing.z() - start.getZ();
        return switch (purpose) {
            case "GOAL_EXCAVATION_STEP" -> rise == -1 && Math.abs(dx) + Math.abs(dz) == 1;
            // After a dead end the return jump can finish before a half-turn.
            case "GOAL_EXCAVATION_BACKTRACK" -> rise == 1 && Math.abs(dx) + Math.abs(dz) == 1;
            case "GOAL_RECLAIM_TABLE" -> rise == -1 && start.distSqr(toBlockPos(landing)) <= 6;
            default -> false;
        };
    }

    private static boolean mayAlign(String purpose) {
        return switch (purpose) {
            case "GOAL_INITIALIZE_HOME", "GOAL_SURVEY_HOME", "GOAL_APPROACH", "GOAL_ORE_APPROACH",
                    "GOAL_EXPLORE_CHUNK", "GOAL_RETURN_HOME", "GOAL_WORKSTATION", "GOAL_REJOIN_STEP",
                    "GOAL_FIND_DRY_EXCAVATION_SITE", "FOOD_ASCEND_TO_SURFACE", "FOOD_RETURN_HOME",
                    "FOOD_APPROACH_BLOCK", "FOOD_APPROACH_BERRY", "FOOD_WORKSTATION", "FOOD_EXPLORE" -> true;
            default -> false;
        };
    }

    private static boolean atRest(PlayerState player) {
        return player.onGround() && player.horizontalSpeed() < SETTLE_MAX_HORIZONTAL_SPEED;
    }

    // A soft cancellation may release our leg before Baritone finishes its step.
    boolean settledAfterCancel() {
        requireClientThread();
        if (isActive() || !idleExecutor()) return false;
        var player = world.player();
        return player != null && atRest(player) && !world.isPlayerInWater()
                && world.isStandable(player.blockPos());
    }

    private boolean idleExecutor() {
        return !port.isPathing() && !port.isCustomGoalActive() && !port.isCalcInProgress()
                && port.currentPath() == null && port.nextPath() == null;
    }

    private Point excavationStep() {
        return "GOAL_EXCAVATION_STEP".equals(activeLeg.purpose()) && activeGoalPoints.size() == 1
                ? activeGoalPoints.getFirst() : null;
    }

    private void beginSettle(long tick, String reason) {
        settling = true;
        settleStartTick = tick;
        settledTicks = 0;
        port.cancelNativeGoal(false, reason);
    }

    private void publishLeg() {
        departureBearing = null;
        port.startNativeGoal(activeLeg.goal());
        publishedEpoch = activeLeg.controlEpoch();
        // A drop can lie around a corner. Face the actual first path segment.
        if (!continuousFollow && (mayAlign(activeLeg.purpose()) || "GOAL_RECLAIM_TABLE".equals(activeLeg.purpose())
                || "GOAL_PICKUP".equals(activeLeg.purpose())))
            port.prepareDeparture(activeLeg.goal(), activeLeg.controlEpoch());
        port.observeRoute(activeGoalPoints, "SUBMITTED");
        Flight.event("RoutePublished", "native", "status", "SUBMITTED");
    }

    private Result finishTurn(PlayerState player, long tick) {
        if (!idleExecutor()) return failHard("FOREIGN_GOAL_DETECTED");
        if (!atRest(player) || world.isPlayerInWater()) return failSafe("DEPARTURE_MOVED");
        if (tick <= activeLeg.startTick()) return Result.MOVING;
        Alignment alignment = port.alignDeparture(departureBearing, activeLeg.controlEpoch());
        if (alignment == Alignment.DENIED) return failHard("DEPARTURE_DENIED");
        if (alignment == Alignment.TURNING && tick - activeLeg.startTick() < MAX_TURN_TICKS)
            return Result.MOVING;
        // The composite goal still contains every endpoint. Recheck all
        // of them under the same token before allowing any path request.
        for (var point : activeGoalPoints) {
            var pos = toBlockPos(point);
            if (!world.isChunkLoaded(pos)) return failHard("GOAL_CHUNK_UNLOADED");
            if (!world.isWithinTravelBounds(pos)) return failHard("GOAL_OUTSIDE_TRAVEL_BOUNDS");
            if (world.isProtected(pos)) return failHard("GOAL_IN_PROTECTED_AREA");
            if (!world.isStandable(point)) return failSafe("NO_SAFE_GOAL");
        }
        try {
            publishLeg();
        } catch (RuntimeException ex) {
            clearStateAndCancel(true, "START_EXCEPTION");
            throw ex;
        }
        return Result.MOVING;
    }

    /** Verify fencing, safety bounds, then independent arrival on the client tick. */
    Result tick(long tick) {
        requireClientThread();
        if (activeLeg == null) {
            lastFailure = "NO_ACTIVE_LEG";
            return Result.FAILED;
        }
        // 1. Fence by task, lease, and epoch identity.
        if (!isTokenValid(activeLeg)) {
            return failHard("TOKEN_OR_EPOCH_INVALIDATED");
        }
        PlayerState player = world.player();
        if (player == null) {
            return failHard("NO_PLAYER");
        }

        // 2. Enforce loaded chunk, travel bounds, and protected world on live player position.
        BlockPos playerBlock = toBlockPos(player.blockPos());
        if (!world.isChunkLoaded(playerBlock)) {
            return failHard("CHUNK_UNLOADED");
        }
        if (!world.isWithinTravelBounds(playerBlock)) {
            return failHard("TRAVEL_BOUND_EXCEEDED");
        }
        if (pickupPurpose(activeLeg.purpose()) ? world.isProtectedForPickup(playerBlock) : world.isProtected(playerBlock)) {
            return failHard("PROTECTED_AREA_VIOLATION");
        }

        if (departureBearing != null) return finishTurn(player, tick);

        // 3. Enforce bounds/protection/chunk residency on Baritone's current and next planned paths.
        long protectionRev = world.protectionRevision();
        if (protectionRev != checkedProtectionRevision) {
            checkedCurrent = null;
            checkedNext = null;
            checkedCurrentPath = null;
            checkedNextPath = null;
            checkedCurrentLength = 0;
            checkedNextLength = 0;
            checkedProtectionRevision = protectionRev;
        }
        IPathExecutor current = port.currentPath();
        IPathExecutor next = port.nextPath();
        IPath currentPathObj = current != null ? current.getPath() : null;
        int currentPathLen = currentPathObj != null ? currentPathObj.positions().size() : 0;
        boolean currentPathChanged = current != null && (current != checkedCurrent
                || currentPathObj != checkedCurrentPath || currentPathLen != checkedCurrentLength);
        String pathViolation = inspectPath(current, checkedCurrent, checkedCurrentPath, checkedCurrentLength);
        if (pathViolation == null) pathViolation = inspectPath(next, checkedNext, checkedNextPath, checkedNextLength);
        if (pathViolation != null) {
            return failHard(pathViolation);
        }
        checkedCurrent = current;
        checkedCurrentPath = currentPathObj;
        checkedCurrentLength = currentPathLen;
        checkedNext = next;
        checkedNextPath = next != null ? next.getPath() : null;
        checkedNextLength = checkedNextPath != null ? checkedNextPath.positions().size() : 0;

        // The behavior may clear its goal during arrival. A remaining executor
        // still needs an exact path or custom-process identity before handoff.
        Goal activeGoal = port.activeGoal();
        boolean pathing = port.isPathing();
        boolean calculating = port.isCalcInProgress();
        boolean goalActive = port.isCustomGoalActive();
        Goal expectedGoal = activeBaritoneGoal();
        if (activeGoal == expectedGoal) previousLegGoal = null;
        boolean sameGoal = activeGoal == expectedGoal
                || (previousLegGoal != null && activeGoal == previousLegGoal);
        if (pathing || goalActive) {
            boolean ownsProcess = goalActive && (port.ownsCustomGoal(expectedGoal)
                    || (previousLegGoal != null && port.ownsCustomGoal(previousLegGoal)));
            boolean ownsPath = currentPathObj != null
                    && (currentPathObj.getGoal() == expectedGoal
                        || (previousLegGoal != null && currentPathObj.getGoal() == previousLegGoal));
            if (foreignGoal(activeGoal != null, sameGoal, goalActive, ownsProcess, ownsPath))
                return failHard("FOREIGN_GOAL_DETECTED");
            // REQUEST_PAUSE keeps the executor but reports isPathing=false.
            // Keep steering only the owned, inspected path during its initial turn.
            if (ownsPath && (pathing || (ownsProcess && port.awaitingTurn(expectedGoal))))
                port.facePath(current, activeLeg.controlEpoch());
        }

        // Advance active water-overhang bypass waypoint once the player enters its column.
        if (!continuousFollow && !settling && bypassGoal != null && bypassCurrentWaypoint != null
                && playerBlock.getX() == bypassCurrentWaypoint.x()
                && playerBlock.getZ() == bypassCurrentWaypoint.z()
                && Math.abs(player.y() - bypassCurrentWaypoint.y()) <= 1.5) {
            advanceBypassWaypoint(tick);
            return Result.MOVING;
        }

        // Detect low water-overhang obstructions (waterTop+2 and swept diagonal corners) once per
        // new owned path, steering through bounded open-headroom waypoints or failing cleanly if sealed.
        if (!continuousFollow && !settling && currentPathObj != null && currentPathObj.getGoal() == expectedGoal
                && (currentPathChanged
                    || (deferredOverhangPos != null && playerBlock.distSqr(deferredOverhangPos) <= 64))) {
            boolean isPickupLeg = pickupPurpose(activeLeg.purpose());
            var grid = overhangGrid(isPickupLeg);
            var violation = WaterOverhangBypass.findViolation(currentPathObj.positions(), current.getPosition(), grid);
            if (violation == null) {
                deferredOverhangPos = null;
            } else {
                if (bypassActivations >= MAX_BYPASS_ACTIVATIONS) {
                    blockActiveGoalsForOverhang(tick, playerBlock);
                    log.info("MCAICORE water_overhang_blocked purpose={} reason=MAX_BYPASS pos={}",
                            activeLeg.purpose(), violation.firstBadPos());
                    return failSafe("WATER_OVERHANG_BLOCKED");
                }
                if (hasSealedOverhangBarrier(violation.firstBadPos(), tick)) {
                    blockActiveGoalsForOverhang(tick, playerBlock);
                    log.info("MCAICORE water_overhang_blocked purpose={} status=CACHED_SEALED pos={}",
                            activeLeg.purpose(), violation.firstBadPos());
                    return failSafe("WATER_OVERHANG_BLOCKED");
                }
                var plan = WaterOverhangBypass.plan(playerBlock, currentPathObj.positions(), violation,
                        activeGoalPoints, grid);
                if (plan.status() == WaterOverhangBypass.Status.BYPASS_FOUND && !plan.waypoints().isEmpty()) {
                    bypassActivations++;
                    deferredOverhangPos = null;
                    bypassWaypoints.clear();
                    bypassWaypoints.addAll(plan.waypoints());
                    advanceBypassWaypoint(tick);
                    log.info("MCAICORE water_overhang_bypass purpose={} bad={} waypoints={}",
                            activeLeg.purpose(), violation.firstBadPos(), plan.waypoints());
                    Flight.event("RouteState", "native", "event", "WATER_OVERHANG_BYPASS",
                            "bad", violation.firstBadPos(), "waypoints", plan.waypoints().size());
                    return Result.MOVING;
                } else if (plan.status() == WaterOverhangBypass.Status.SEALED
                        || playerBlock.distSqr(violation.firstBadPos()) <= 64) {
                    if (plan.status() == WaterOverhangBypass.Status.SEALED) {
                        recordSealedOverhangBarrier(violation.firstBadPos(), tick);
                    }
                    blockActiveGoalsForOverhang(tick, playerBlock);
                    log.info("MCAICORE water_overhang_blocked purpose={} status={} pos={}",
                            activeLeg.purpose(), plan.status(), violation.firstBadPos());
                    return failSafe("WATER_OVERHANG_BLOCKED");
                } else {
                    deferredOverhangPos = violation.firstBadPos();
                }
            }
        }

        // 4. Independent arrival verification (never trust AT_GOAL alone).
        boolean targetSatisfied = (continuousFollow || (pickupPurpose(activeLeg.purpose())
                ? world.isPickupStandable(player.blockPos()) : world.isStandable(player.blockPos())))
                && (activeTarget.test(player.blockPos()) || (settling && adjacentSurveyStop(player.blockPos())));
        // A one-cell landing can be shorter than the residual travel after
        // Baritone stops. Keep the leg fenced while descending under inertia.
        Point step = excavationStep();
        if (step != null) {
            BlockPos landing = toBlockPos(step);
            boolean above = playerBlock.below().equals(landing);
            if (!settling && above && pathing && player.onGround() && !world.isPlayerInWater()
                    && world.shouldBrakeDescent(step)) {
                beginSettle(tick, "NARROW_STEP_BRAKE");
            }
            if (settling) {
                if (tick - settleStartTick >= SETTLE_TIMEOUT_TICKS) return failHard("ARRIVAL_SETTLE_TIMEOUT");
                if (!world.isChunkLoaded(landing)) return failHard("GOAL_CHUNK_UNLOADED");
                if (!world.isWithinTravelBounds(landing)) return failHard("GOAL_OUTSIDE_TRAVEL_BOUNDS");
                if (world.isProtected(landing)) return failHard("GOAL_IN_PROTECTED_AREA");
                if (world.isPlayerInWater() || !world.isStandable(step)) return failHard("NO_SAFE_GOAL");
                if (above && player.velY() <= 0 && settledTicks == 0) return Result.MOVING;
                if (!player.blockPos().equals(step)) return failHard("DRIFTED_DURING_SETTLE");
            }
        }
        if (continuousFollow) {
            if (targetSatisfied) {
                lastProgressTick = tick;
                planningStartTick = tick;
            }
        } else if (targetSatisfied && (settling || player.onGround())) {
            boolean survey = "GOAL_EXPLORE_CHUNK".equals(activeLeg.purpose());
            if (!settling && (isFlowThroughPurpose(activeLeg.purpose()) || (survey && clearSurveyRunout(player)))) {
                // Flow-through arrival: hand off immediately without 2-tick velocity brake or double cancel.
                LegIdentity done = activeLeg;
                if (!globalFailure(firstFailure)) firstFailure = null;
                clearStateAndCancel(false, "ARRIVED_FLOW");
                log.info("MCAICORE N2 leg_reached purpose={} legId={} pos={} settledTicks=0",
                        done.purpose(), done.legId(), player.blockPos());
                return Result.REACHED;
            }
            if (!settling) {
                if (survey) surveyStop = player.blockPos();
                beginSettle(tick, "ARRIVAL_SETTLE");
            }
            boolean quiet = step != null ? idleExecutor()
                    : !port.isPathing() && !port.isCalcInProgress() && !port.isCustomGoalActive();
            boolean settledNow = player.onGround() && quiet
                    && player.horizontalSpeed() <= SETTLE_MAX_HORIZONTAL_SPEED;
            Flight.event("Wait", "native.settle", "reason", "ARRIVAL", "confirmation", true,
                    "quiet", quiet, "stable", settledNow);
            if (settledNow) {
                settledTicks++;
                if (settledTicks >= SETTLE_REQUIRED_TICKS) {
                    LegIdentity done = activeLeg;
                    if (!globalFailure(firstFailure)) firstFailure = null;
                    clearStateWithoutRecancel("ARRIVED_VERIFIED");
                    log.info("MCAICORE N2 leg_reached purpose={} legId={} pos={} settledTicks={}",
                            done.purpose(), done.legId(), player.blockPos(), SETTLE_REQUIRED_TICKS);
                    return Result.REACHED;
                }
            } else {
                settledTicks = 0;
                if (tick - settleStartTick >= SETTLE_TIMEOUT_TICKS) {
                    return failHard("ARRIVAL_SETTLE_TIMEOUT");
                }
            }
            return Result.MOVING;
        } else if (settling) {
            // Drifted off target while settling; fail closed rather than silently handing off.
            return failHard("DRIFTED_DURING_SETTLE");
        }

        // 5. Verify Baritone is still driving our exact goal.
        if (sameGoal) pendingGoalRefresh = false;
        if (Flight.enabled()) Flight.event("RouteState", "native", "pathing", pathing,
                "calculating", calculating, "goalActive", goalActive, "sameGoal", sameGoal,
                "targetSatisfied", targetSatisfied);
        // A player can keep swimming while Baritone recalculates. Include those
        // samples and anchor a second window at water entry, excluding the run-up.
        if (!continuousFollow && !activeGoalPoints.isEmpty()) {
            boolean wet = world.isPlayerInWater();
            swim.sample(tick, wet, player.x(), player.y(), player.z());
            if (movement.loop(tick, player.x(), player.y(), player.z()) || swim.looped()) {
                movement.clear();
                swim.handled();
                var path = current == null ? null : current.getPath();
                BlockPos end = path == null || path.positions().isEmpty() ? playerBlock : path.positions().getLast();
                Point stuck = activeGoalPoints.stream().min(java.util.Comparator.comparingDouble(
                        p -> toBlockPos(p).distSqr(end))).orElseThrow();
                loopTargets.put(stuck, tick + 300);
                log.info("MCAICORE route_loop purpose={} blocked={} water={} until={}",
                        activeLeg.purpose(), stuck, wet, tick + 300);
                return failSafe("STALLED");
            }
        }
        if (abandonSurveyDescent(current, next, pathing, activeGoal, player)) {
            return failSafe("CALC_FAILED");
        }
        if (advisoryCalcFailed && !pathing && !calculating) {
            if (bypassGoal != null) {
                blockActiveGoalsForOverhang(tick, playerBlock);
                return failSafe("WATER_OVERHANG_BLOCKED");
            }
            return failSafe("CALC_FAILED");
        }
        if (advisoryCanceled && !pathing && !calculating && !goalActive) {
            return failSafe("BARITONE_CANCELED");
        }
        if (!pathing && !calculating && !goalActive) {
            if (bypassGoal != null) {
                if (bypassCurrentWaypoint != null
                        && playerBlock.distSqr(toBlockPos(bypassCurrentWaypoint)) <= 4) {
                    advanceBypassWaypoint(tick);
                    return Result.MOVING;
                }
                blockActiveGoalsForOverhang(tick, playerBlock);
                return failSafe("WATER_OVERHANG_BLOCKED");
            }
            if (continuousFollow) {
                if (targetSatisfied) return Result.MOVING;
                if (tick - lastProgressTick >= planningLimit) return failSafe("FOLLOW_TARGET_UNREACHABLE");
                if (tick - planningStartTick < 2) return Result.MOVING;
                planningStartTick = tick;
                advisoryCalcFailed = false;
                advisoryCanceled = false;
                port.startNativeGoal(activeLeg.goal());
                port.observeRoute(activeGoalPoints, "RETRY");
                return Result.MOVING;
            }
            // A native descent or step-down can finish in midair over/near its endpoint.
            // Wait for the landing and let Baritone correct a one-cell overshoot once.
            if (!landingCorrectionUsed && (landingWaitStart >= 0
                    || (activeLeg.purpose().equals("GOAL_EXCAVATION_STEP") && nearestGoalDistance(player) <= 1.75)
                    || (!player.onGround() && (targetSatisfied || nearestGoalDistance(player) <= 2.5)))) {
                if (landingWaitStart < 0) landingWaitStart = tick;
                if (tick - landingWaitStart < SETTLE_TIMEOUT_TICKS) {
                    if (!player.onGround()) return Result.MOVING;
                    boolean standableHere = pickupPurpose(activeLeg.purpose())
                            ? world.isPickupStandable(player.blockPos()) : world.isStandable(player.blockPos());
                    if (standableHere && nearestGoalDistance(player) <= 1.75) {
                        landingCorrectionUsed = true;
                        planningStartTick = lastProgressTick = tick;
                        port.startNativeGoal(activeLeg.goal());
                        port.observeRoute(activeGoalPoints, "RETRY");
                        return Result.MOVING;
                    }
                }
            }
            // Baritone stopped (including AT_GOAL) without satisfying our independent predicate.
            return failSafe("STOPPED_WITHOUT_VERIFIED_ARRIVAL");
        }

        // 6. Planning and progress watchdogs.
        // Only refresh stale follow path when still > 4.0 blocks away so Baritone never
        // triggers softCancelIfSafe()/clearAllKeys() right before the strike!
        if (continuousFollow && !targetSatisfied && tick >= nextFollowCheck && current != null
                && !calculating && next == null && goalActive && port.ownsCustomGoal(activeGoal)
                && activeGoal instanceof FoodSurvivalExecutor.GoalFollowEntity follow
                && nearestGoalDistance(player) > 4.0) {
            nextFollowCheck = tick + 10;
            // Baritone compares goal identity when deciding whether to abandon a stale segment.
            // A normal snapshot update needs no new goal or settings acquisition.
            var replacement = follow.replacementIfStale(current.getPath().getDest());
            if (replacement != null) {
                var previous = activeLeg;
                port.refreshNativeGoal(replacement);
                activeLeg = new LegIdentity(previous.taskId(), previous.controlEpoch(), previous.legId(),
                        replacement, previous.purpose(), previous.startTick());
                pendingGoalRefresh = true;
                advisoryCalcFailed = advisoryCanceled = false;
                planningStartTick = tick;
            }
        }
        if (!pathing && calculating) {
            if (calcWaitStartTick == Long.MIN_VALUE) calcWaitStartTick = tick;
            if (tick - calcWaitStartTick >= planningLimit) {
                return failSafe("PLANNING_TIMEOUT");
            }
            return Result.MOVING;
        }
        calcWaitStartTick = Long.MIN_VALUE;

        // Track movement progress while pathing using Euclidean distance to nearest goal cell
        // (avoids static BaritoneAPI/Minecraft registry initialization during heuristic queries).
        double stepXZ = Math.hypot(player.x() - legPrevX, player.z() - legPrevZ);
        if (stepXZ <= 2.0) legTravelXZ += stepXZ;
        legPrevX = player.x();
        legPrevZ = player.z();
        double moved = hasLastPos
                ? Math.sqrt(sq(player.x() - lastX) + sq(player.y() - lastY) + sq(player.z() - lastZ))
                : 0.0;
        double goalDist = nearestGoalDistance(player);
        if (!continuousFollow && "GOAL_EXPLORE_CHUNK".equals(activeLeg.purpose())
                && player.onGround() && !world.isPlayerInWater() && world.isStandable(player.blockPos())
                && SurfaceWalk.excessiveSurveyDetour(legTravelXZ, legInitialGoalDist, goalDist)) {
            log.info("MCAICORE survey_detour_abort travelXZ={} initialDist={} remaining={}",
                    String.format(java.util.Locale.ROOT, "%.1f", legTravelXZ),
                    String.format(java.util.Locale.ROOT, "%.1f", legInitialGoalDist),
                    String.format(java.util.Locale.ROOT, "%.1f", goalDist));
            return failSafe("SURVEY_DETOUR_LIMIT");
        }
        if (goalDist + 0.04 < bestDistance || moved >= 0.08) {
            bestDistance = Math.min(bestDistance, goalDist);
            lastProgressTick = tick;
            lastX = player.x();
            lastY = player.y();
            lastZ = player.z();
            hasLastPos = true;
        }
        if (tick - lastProgressTick >= CoreEngine.STUCK_TIMEOUT) {
            return failSafe("STALLED");
        }
        return Result.MOVING;
    }

    /** Routine goal transition cancellation (safe cancel where supported). */
    void cancelSafe(String reason) {
        requireClientThread();
        clearStateAndCancel(false, reason);
    }

    /** Immediate cancellation for HUMAN takeover, F8, Guard preemption, or disconnect. */
    void cancelHard(String reason) {
        requireClientThread();
        clearStateAndCancel(true, reason);
    }

    static boolean foreignGoal(boolean present, boolean same, boolean customActive,
                               boolean ownsProcess, boolean ownsPath) {
        if (customActive && !ownsProcess) return true;
        return present ? !same : !ownsProcess && !ownsPath;
    }

    // Baritone can already be calculating another retry when we receive a failure.
    // Count at most once per tick, only on the exact same partial survey segment.
    private boolean abandonSurveyDescent(IPathExecutor current, IPathExecutor next, boolean pathing,
                                         Goal goal, PlayerState player) {
        if (failedContinuation == null && previousFailedSegment == null) return false;
        IPath failed = failedContinuation;
        failedContinuation = null;
        IPath segment = current == null ? null : current.getPath();
        if (continuousFollow || !pathing || next != null || segment == null || goal != activeLeg.goal()
                || segment.getGoal() != goal || !"GOAL_EXPLORE_CHUNK".equals(activeLeg.purpose())) {
            previousFailedSegment = null;
            return false;
        }
        if (segment != previousFailedSegment) {
            previousFailedSegment = null;
            continuationFailures = 0;
        }
        if (failed != segment) return false;
        previousFailedSegment = segment;
        if (++continuationFailures < 3 || !player.onGround() || world.isPlayerInWater()
                || !world.isStandable(player.blockPos())) return false;
        var positions = segment.positions();
        int cursor = current.getPosition();
        if (cursor < 0 || cursor >= positions.size()
                || positions.getLast().getY() > player.blockPos().y() - 2) return false;
        for (int i = cursor; i < positions.size(); i++) {
            BlockPos p = positions.get(i);
            if (activeTarget.test(new Point(p.getX(), p.getY(), p.getZ()))) return false;
        }
        return true;
    }

    private Result failSafe(String reason) {
        lastFailure = reason;
        noteFailure(reason);
        clearStateAndCancel(false, reason);
        return Result.FAILED;
    }

    private Result failHard(String reason) {
        lastFailure = reason;
        noteFailure(reason);
        clearStateAndCancel(true, reason);
        return Result.FAILED;
    }

    private void clearStateWithoutRecancel(String reason) {
        if (activeLeg != null && departureBearing == null) port.observeRoute(activeGoalPoints, reason);
        departureBearing = null;
        boolean hadLeg = activeLeg != null || inputOwner != InputOwner.NONE;
        activeLeg = null;
        activeGoalPoints = List.of();
        activeTarget = null;
        inputOwner = InputOwner.NONE;
        settling = false;
        continuousFollow = false;
        pickupDeparture = null;
        scaffoldDescentOverride = false;
        pendingGoalRefresh = false;
        settledTicks = 0;
        calcWaitStartTick = Long.MIN_VALUE;
        checkedCurrent = null;
        checkedNext = null;
        checkedCurrentPath = null;
        checkedNextPath = null;
        checkedCurrentLength = 0;
        checkedNextLength = 0;
        checkedProtectionRevision = Long.MIN_VALUE;
        advisoryCalcFailed = false;
        advisoryCanceled = false;
        previousFailedSegment = failedContinuation = null;
        lastAdvisoryEvent = null;
        bypassWaypoints.clear();
        bypassCurrentWaypoint = null;
        bypassGoal = null;
        previousLegGoal = null;
        bypassActivations = 0;
        deferredOverhangPos = null;
        try {
            if (hadLeg) {
                Flight.event("RouteCancelled", "native", "reason", Flight.code(reason), "hard", false);
            }
        } finally {
            port.restoreNativeSettings();
        }
    }

    private void clearStateAndCancel(boolean hard, String reason) {
        LegIdentity previousLeg = activeLeg;
        Goal previousActiveGoal = activeBaritoneGoal();
        boolean published = departureBearing == null;
        departureBearing = null;
        if (previousLeg != null && published) port.observeRoute(activeGoalPoints, reason);
        boolean hadLeg = previousLeg != null || inputOwner != InputOwner.NONE;
        boolean ownedByForeignActiveGoal = previousLeg != null && !isTokenValid(previousLeg)
                && port.activeGoal() != null && port.activeGoal() != previousActiveGoal
                && !port.ownsCustomGoal(previousActiveGoal);
        activeLeg = null;
        activeGoalPoints = List.of();
        activeTarget = null;
        inputOwner = InputOwner.NONE;
        settling = false;
        continuousFollow = false;
        pickupDeparture = null;
        scaffoldDescentOverride = false;
        pendingGoalRefresh = false;
        settledTicks = 0;
        calcWaitStartTick = Long.MIN_VALUE;
        checkedCurrent = null;
        checkedNext = null;
        checkedCurrentPath = null;
        checkedNextPath = null;
        checkedCurrentLength = 0;
        checkedNextLength = 0;
        checkedProtectionRevision = Long.MIN_VALUE;
        advisoryCalcFailed = false;
        advisoryCanceled = false;
        previousFailedSegment = failedContinuation = null;
        lastAdvisoryEvent = null;
        bypassWaypoints.clear();
        bypassCurrentWaypoint = null;
        bypassGoal = null;
        previousLegGoal = null;
        bypassActivations = 0;
        deferredOverhangPos = null;
        try {
            if (hadLeg && !ownedByForeignActiveGoal) {
                if (published) {
                    Flight.plan("native.cancel", "reason", Flight.code(reason), "hard", hard);
                    port.cancelNativeGoal(hard, reason);
                }
                Flight.event("RouteCancelled", "native", "reason", Flight.code(reason), "hard", hard);
            }
        } finally {
            port.restoreNativeSettings();
        }
    }

    private boolean isTokenValid(LegIdentity leg) {
        CoreEngine.Token current = tokenSupplier.get();
        return current != null && current.taskId() != null
                && leg.taskId().equals(current.taskId().toString())
                && leg.controlEpoch() == current.controlEpoch();
    }

    private String inspectPath(IPathExecutor executor, IPathExecutor alreadyChecked,
                               IPath alreadyCheckedPath, int alreadyCheckedLength) {
        if (executor == null) return null;
        var path = executor.getPath();
        if (path == null) return null;
        if (executor == alreadyChecked && path == alreadyCheckedPath
                && path.positions().size() == alreadyCheckedLength) {
            return null;
        }
        BlockPos previous = null;
        for (BlockPos raw : path.positions()) {
            // Normalize BetterBlockPos (custom hashCode in Baritone) to standard BlockPos.
            BlockPos pos = new BlockPos(raw.getX(), raw.getY(), raw.getZ());
            if (!world.isChunkLoaded(pos)) return "PATH_CHUNK_UNLOADED";
            if (!world.isWithinTravelBounds(pos)) {
                log.info("MCAICORE N2 path_outside_travel_bounds purpose={} pos={}", activeLeg.purpose(), pos);
                return "PATH_OUTSIDE_TRAVEL_BOUNDS";
            }
            if (pickupPurpose(activeLeg.purpose()) ? world.isProtectedForPickup(pos) : world.isProtected(pos)) return "PATH_IN_PROTECTED_AREA";
            if (previous != null) {
                int dx = pos.getX()-previous.getX(), dz = pos.getZ()-previous.getZ();
                int span = Math.max(Math.abs(dx), Math.abs(dz));
                for (int step=1; step<span; step++) {
                    var over = previous.offset(dx*step/span, 0, dz*step/span);
                    if (!world.isChunkLoaded(over)) return "PATH_CHUNK_UNLOADED";
                    if (!world.isWithinTravelBounds(over)) return "PATH_OUTSIDE_TRAVEL_BOUNDS";
                    if (world.isProtected(over)) return "PATH_IN_PROTECTED_AREA";
                }
            }
            if (pickupDeparture != null && !scaffoldDescentOverride && previous != null && previous.getY() - pos.getY() > 1
                    && !world.hasPickupExit(pos, pickupDeparture)) return "NO_PICKUP_EXIT";
            previous = pos;
        }
        return null;
    }

    private void requireClientThread() {
        if (!port.isClientThread()) {
            throw new IllegalStateException("NativeBaritoneNavigator must run on the Minecraft client thread");
        }
    }

    private double nearestGoalDistance(PlayerState player) {
        if (bypassGoal != null && bypassCurrentWaypoint != null) {
            Point g = bypassCurrentWaypoint;
            return Math.sqrt(sq(g.x() + 0.5 - player.x()) + sq(g.y() - player.y()) + sq(g.z() + 0.5 - player.z()));
        }
        if (activeGoalPoints.isEmpty() && activeLeg != null) {
            return activeLeg.goal().heuristic(player.blockPos().x(), player.blockPos().y(), player.blockPos().z());
        }
        double best = Double.POSITIVE_INFINITY;
        for (Point g : activeGoalPoints) {
            double d = Math.sqrt(sq(g.x() + 0.5 - player.x()) + sq(g.y() - player.y()) + sq(g.z() + 0.5 - player.z()));
            if (d < best) best = d;
        }
        return best;
    }

    private static BlockPos toBlockPos(Point p) {
        return new BlockPos(p.x(), p.y(), p.z());
    }

    private static double sq(double v) { return v * v; }
}
