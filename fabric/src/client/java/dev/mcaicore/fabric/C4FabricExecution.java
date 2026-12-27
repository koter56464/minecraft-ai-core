package dev.mcaicore.fabric;

import dev.mcaicore.Flight;

import baritone.api.IBaritone;
import baritone.api.utils.input.Input;
import dev.mcaicore.C4OakDiscovery;
import dev.mcaicore.C4OakMission;
import dev.mcaicore.C4HomeArrival;
import dev.mcaicore.C4OakMission.Home;
import dev.mcaicore.C4OakMission.Phase;
import dev.mcaicore.C4OakMission.Step;
import dev.mcaicore.C4SegmentedRoute;
import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.C4TreeSearch;
import dev.mcaicore.C4TreeSearch.Tree;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.fabric.server.IntegratedServerProvenance;
import dev.mcaicore.fabric.server.IntegratedServerProvenance.OakDropLink;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/** C4-only actuator on the client tick. All callers hold the existing ControlManager lock. */
final class C4FabricExecution implements C4OakMission.Game {
    private static final int PICKUP_WAIT_TICKS = 20;
    private static final int PICKUP_PLAN_TICKS = 40;
    private static final int DROP_SETTLE_WAIT_TICKS = 30;
    private static final int MAX_INEFFECTIVE_APPROACHES = 3;
    private static final double APPROACH_REACH_MARGIN = 0.35;
    private static final int MAX_TREE_APPROACH_GOALS = 24;
    static final double HOME_HORIZONTAL_TOLERANCE = 2.0;
    static final double HOME_HORIZONTAL_TOLERANCE_SQ = HOME_HORIZONTAL_TOLERANCE * HOME_HORIZONTAL_TOLERANCE;
    static final int HOME_FALLBACK_MIN_DY = -8;
    static final int HOME_FALLBACK_MAX_DY = 2;

    private final Minecraft client;
    private final IBaritone baritone;
    private final FabricWorldPort world;
    private final Runnable accepted;
    private final Supplier<CoreEngine.Token> taskToken;
    private final Logger log;
    private final NavFlightRecorder navRecorder;
    private final NativeBaritoneNavigator nativeNav;
    private ClientWorldProtection worldProtection;
    private Supplier<AiCoreConfig> configSupplier = AiCoreConfig::defaults;
    private final Map<Point, Long> excluded = new HashMap<>();
    private final Set<Point> remaining = new HashSet<>();
    private final Set<Point> unreachableLogs = new HashSet<>();
    private final Set<Point> failedApproachCells = new HashSet<>();
    private final Set<UUID> unreachableDropBreaks = new HashSet<>();
    private final MiningOrder miningOrder = new MiningOrder();

    private Home home;
    private Point homeBlock;
    private Home activeHome;
    private Point activeHomeBlock;
    private List<Point> homeFallbackCells = List.of();
    private boolean usingHomeFallback, homeFallbackTried;
    private int radius, discoveryLimit, initialInventory, candidateIndex, replans, ineffectiveApproaches;
    private long selectionStarted, lastBreakProgress;
    private int breakStage;
    private boolean breaking, treeStarted, sawTree, returnStanding;
    private C4TreeSearch search;
    private List<Tree> candidates;
    private Tree fixed;
    private Point attacked;
    private Pickup pickup;
    private Route route;
    private C4HomeArrival arrival;

    C4FabricExecution(Minecraft client, IBaritone baritone, FabricWorldPort world, Runnable accepted,
                      Supplier<CoreEngine.Token> taskToken, Logger log) {
        this(client, baritone, null, world, accepted, taskToken, log,
                NavFlightRecorder.global(client != null && client.gameDirectory != null
                        ? client.gameDirectory.toPath() : null));
    }

    C4FabricExecution(Minecraft client, IBaritone baritone, FabricBaritonePort baritonePort,
                      FabricWorldPort world, Runnable accepted, Supplier<CoreEngine.Token> taskToken, Logger log) {
        this(client, baritone, baritonePort, world, accepted, taskToken, log,
                NavFlightRecorder.global(client != null && client.gameDirectory != null
                        ? client.gameDirectory.toPath() : null));
    }

    C4FabricExecution(Minecraft client, IBaritone baritone, FabricWorldPort world, Runnable accepted,
                      Supplier<CoreEngine.Token> taskToken, Logger log, NavFlightRecorder navRecorder) {
        this(client, baritone, null, world, accepted, taskToken, log, navRecorder);
    }

    C4FabricExecution(Minecraft client, IBaritone baritone, FabricBaritonePort baritonePort,
                      FabricWorldPort world, Runnable accepted, Supplier<CoreEngine.Token> taskToken,
                      Logger log, NavFlightRecorder navRecorder) {
        this.client = client;
        this.baritone = baritone;
        this.world = world;
        this.accepted = accepted;
        this.taskToken = taskToken;
        this.log = log;
        this.navRecorder = navRecorder != null ? navRecorder : NavFlightRecorder.global(null);
        if (baritonePort != null) {
            this.nativeNav = new NativeBaritoneNavigator(
                    baritonePort,
                    new NativeWorldAccess(),
                    taskToken,
                    this::stopBreaking,
                    log);
            baritonePort.onNativePathEvent(this.nativeNav::onPathEvent);
        } else {
            this.nativeNav = null;
        }
    }

    void configureProtection(ClientWorldProtection worldProtection, Supplier<AiCoreConfig> configSupplier) {
        this.worldProtection = worldProtection;
        this.configSupplier = configSupplier != null ? configSupplier : AiCoreConfig::defaults;
    }

    boolean isNativeNavActive() {
        return nativeNav != null && nativeNav.isActive();
    }

    void preemptNativeNavigation(String reason) {
        if (nativeNav != null && nativeNav.isActive()) {
            nativeNav.cancelHard(reason);
        }
    }

    @Override public Home safeHome(Consumer<String> rejection) {
        if (client == null || client.player == null || client.level == null) {
            rejection.accept("check=HOME reason=LEVEL_OR_PLAYER_MISSING");
            return null;
        }
        BlockPos origin = client.player.blockPosition();
        if (!ExecutionBounds.contains(world.recordedHome(), origin)) {
            rejection.accept(ExecutionBounds.reject("PLAYER_OUTSIDE_HOME_RADIUS", world.recordedHome(), origin));
            return null;
        }
        String groundFailure = world.validateHomeGround(origin, client.player.onGround());
        if (groundFailure != null) {
            rejection.accept("check=HOME reason=" + groundFailure + " home=(" + origin.toShortString() + ")");
            return null;
        }
        return world.isSafeAnchor(origin, reason ->
                rejection.accept("check=HOME reason=" + reason + " home=(" + origin.toShortString() + ")"))
                ? position() : null;
    }

    @Override public void begin(Home home, int radius, int discoveryLimit, long tick) {
        this.home = home;
        homeBlock = current();
        activeHome = home;
        activeHomeBlock = homeBlock;
        homeFallbackCells = List.of();
        usingHomeFallback = false;
        homeFallbackTried = false;
        this.radius = radius;
        this.discoveryLimit = discoveryLimit;
        initialInventory = world.inventoryCount(C4OakMission.OAK);
        candidateIndex = replans = settleWait = ineffectiveApproaches = 0;
        arrival = new C4HomeArrival();
        search = null;
        candidates = null;
        fixed = null;
        route = null;
        remaining.clear();
        unreachableLogs.clear();
        failedApproachCells.clear();
        unreachableDropBreaks.clear();
        pickup = null;
        attacked = null;
        miningOrder.reset();
        sawTree = returnStanding = false;
        excluded.values().removeIf(until -> until <= tick);
        log.info("MCAICORE C4 start home={} radius={} inventory={}", home, radius, initialInventory);
    }

    @Override public void miningAccepted() { accepted.run(); }

    @Override public Step tick(Phase phase, long tick, int confirmed) {
        if (world != null && !ExecutionBounds.contains(world.recordedHome(), client.player.blockPosition()))
            return failure("PLAYER_OUTSIDE_HOME_RADIUS");
        if (!home.dimension().equals(position().dimension())) return failure("HOME_RETURN_FAILED");
        return switch (phase) {
            case SELECTING_TARGET -> select(tick);
            case ROUTE -> routeToTree(tick);
            case MINING -> mine(tick, confirmed);
            case RETURNING_HOME -> returnHome(tick, confirmed);
            default -> throw new IllegalStateException("No game step for " + phase);
        };
    }

    private Step select(long tick) {
        if (search == null) {
            search = new C4TreeSearch(home.x(), home.y(), home.z(), radius, this::scanBlock);
            selectionStarted = tick;
        }
        if (candidates == null) {
            if (tick - selectionStarted >= C4TreeSearch.TIMEOUT) return failure("TARGET_SELECTION_TIMEOUT");
            if (!search.tick()) return phase(Phase.SELECTING_TARGET);
            candidates = search.trees();
            log.info("MCAICORE C4 scan radius={} loaded={} skippedUnloaded={} candidates={}",
                    radius, search.loaded(), search.skipped(), candidates.size());
        }
        return selectCandidate(tick, this::oak);
    }

    void seedCandidates(int radius, int discoveryLimit, List<Tree> trees) {
        this.radius = radius;
        this.discoveryLimit = discoveryLimit;
        this.candidates = trees;
        this.candidateIndex = 0;
        this.sawTree = false;
    }

    int replans() { return replans; }

    Tree currentTarget() { return fixed; }

    Step selectCandidate(long tick, Predicate<Point> hasOak) {
        while (candidateIndex < candidates.size()) {
            Tree tree = candidates.get(candidateIndex++);
            sawTree = true;
            if (excluded.getOrDefault(tree.anchor(), 0L) > tick) {
                Flight.event("Rejected", "C4.tree", "candidate", candidateIndex, "reason", "EXCLUDED");
                continue;
            }
            if (!tree.logs().stream().anyMatch(hasOak)) {
                Flight.event("Rejected", "C4.tree", "candidate", candidateIndex, "reason", "NO_OAK");
                continue;
            }
            if (worldProtection != null) {
                var verdict = worldProtection.inspectHarvestTarget(pos(tree.anchor()), configSupplier.get().protectStructures());
                if (verdict.protectedCell()) {
                    Flight.event("Rejected", "C4.tree", "candidate", candidateIndex, "reason", "PROTECTED",
                            "score", verdict.score());
                    log.info("MCAICORE C4 tree_protected_skipped anchor={} reason={} score={}",
                            tree.anchor(), verdict.reason(), verdict.score());
                    continue;
                }
            }
            Flight.plan("C4.tree", "candidate", candidateIndex, "logs", tree.logs().size(),
                    "sourceCategory", "LOADED_CHUNK_UNFILTERED");
            fixed = tree;
            treeStarted = false;
            remaining.clear();
            remaining.addAll(tree.logs());
            unreachableLogs.clear();
            failedApproachCells.clear();
            ineffectiveApproaches = 0;
            attacked = null;
            route = new Route("TREE_APPROACH", this::approach, this::treeApproachGoals);
            log.info("MCAICORE C4 target anchor={} logs={}", fixed.anchor(), fixed.logs());
            return phase(Phase.ROUTE);
        }
        int wider = C4OakDiscovery.nextRadius(radius, discoveryLimit);
        if (wider != radius) {
            radius = wider;
            search = new C4TreeSearch(home.x(), home.y(), home.z(), radius, this::scanBlock);
            candidates = null;
            candidateIndex = 0;
            return phase(Phase.SELECTING_TARGET);
        }
        if (sawTree) return failure("TARGET_UNREACHABLE");
        return failure(search.skipped() > 0 || search.loaded() == 0 ? "NO_LOADED_TARGET" : "NO_TARGET_IN_RADIUS");
    }

    private Step routeToTree(long tick) {
        return switch (route.tick(tick)) {
            case MOVING -> phase(Phase.ROUTE);
            case REACHED -> {
                clearRoute("REACHED");
                yield phase(Phase.MINING);
            }
            case FAILED -> deferTreeExit(tick, TreeExit.UNREACHABLE);
        };
    }

    Step deferTreeExit(long tick, TreeExit exit) {
        pause();
        clearRoute("DEFER_TREE_EXIT");
        attacked = null;
        return miningOrder.defer(tick, exit);
    }

    Step excludeTree(long tick, TreeExit exit) {
        if (exit == TreeExit.UNREACHABLE && treeStarted) {
            log.warn("MCAICORE C4 tree_incomplete anchor={} remaining={}", fixed.anchor(), remaining);
            return failure("TREE_INCOMPLETE");
        }
        stop();
        excluded.put(fixed.anchor(), tick + C4TreeSearch.EXCLUSION_TICKS);
        log.info("MCAICORE C4 target_excluded anchor={} until={} reason={}",
                fixed.anchor(), tick + C4TreeSearch.EXCLUSION_TICKS,
                exit == TreeExit.EXHAUSTED ? "TREE_EXHAUSTED" : "TARGET_UNREACHABLE");
        fixed = null;
        if (exit != TreeExit.EXHAUSTED && !reserveReplan()) {
            return failure("TARGET_UNREACHABLE");
        }
        // Route and mining time do not count against the next discovery scan.
        selectionStarted = tick;
        return phase(Phase.SELECTING_TARGET);
    }

    private Step mine(long tick, int confirmed) {
        var token = taskToken.get();
        var activeDrops = IntegratedServerProvenance.activeOakDrops(token);
        var latest = IntegratedServerProvenance.latestOakDrop(token).orElse(null);
        var link = selectActiveDropLink(activeDrops, latest);
        return miningStep(tick, link, this::visiblePickup, () -> mineTree(tick), exit -> {
            if (exit == TreeExit.EXHAUSTED && confirmed >= C4OakMission.REQUIRED && inventoryReady()) {
                log.info("MCAICORE C4 tree_exhausted anchor={} confirmed={}", fixed.anchor(), confirmed);
                stop();
                return phase(Phase.RETURNING_HOME);
            }
            return excludeTree(tick, exit);
        });
    }

    OakDropLink selectActiveDropLink(List<OakDropLink> activeDrops, OakDropLink latest) {
        if (pickup != null) {
            if (activeDrops != null) {
                for (OakDropLink d : activeDrops) {
                    if ((pickup.breakId != null && pickup.breakId.equals(d.breakId()))
                            || d.block().equals(pos(pickup.block))) {
                        return d;
                    }
                }
            }
            if (latest != null && latest.block().equals(pos(pickup.block))) return latest;
            return null;
        }
        if (activeDrops != null) {
            for (OakDropLink d : activeDrops) {
                if (!d.entities().isEmpty() && !unreachableDropBreaks.contains(d.breakId())) {
                    return d;
                }
            }
        }
        if (latest != null && !unreachableDropBreaks.contains(latest.breakId())) return latest;
        return null;
    }

    Step miningStep(long tick, OakDropLink link, Function<OakDropLink, PickupView> visible,
                    Supplier<Step> mine, Function<TreeExit, Step> exclude) {
        if (Flight.enabled() && link != null) {
            for (var entity : link.entities())
                Flight.event("DropLinked", "integrated", "block", link.block(), "drop", entity,
                        "attemptMatch", "POSITION_WITHIN_LEASE");
        }
        return miningOrder.tick(tick, link, committed -> preparePickup(tick, committed),
                () -> pickup != null && pursuePickup(tick, link, visible), mine, exclude);
    }

    private Step mineTree(long tick) {
        if (route != null) {
            switch (route.tick(tick)) {
                case MOVING -> { return phase(Phase.MINING); }
                case FAILED -> {
                    Point cur = current();
                    failedApproachCells.add(cur);
                    clearRoute("APPROACH_FAILED");
                    if (++ineffectiveApproaches >= MAX_INEFFECTIVE_APPROACHES || treeApproachGoals().isEmpty()) {
                        return deferTreeExit(tick, TreeExit.UNREACHABLE);
                    }
                    return phase(Phase.MINING);
                }
                case REACHED -> {
                    clearRoute("REACHED");
                    if (findMineableLog() == null) {
                        failedApproachCells.add(current());
                        if (++ineffectiveApproaches >= MAX_INEFFECTIVE_APPROACHES) {
                            log.info("MCAICORE C4 tree_approach_stalled anchor={} pos={} remaining={}",
                                    fixed.anchor(), current(), remaining.size());
                            return deferTreeExit(tick, TreeExit.UNREACHABLE);
                        }
                    }
                    return phase(Phase.MINING);
                }
            }
        }
        if (attacked != null && !loaded(attacked)) return deferTreeExit(tick, TreeExit.UNREACHABLE);
        if (attacked != null && !oak(attacked)) {
            observedRemoval(attacked, tick);
            return phase(Phase.MINING);
        }
        if (attacked == null) {
            attacked = findMineableLog();
            if (attacked != null) {
                lastBreakProgress = tick;
                breakStage = -1;
                ineffectiveApproaches = 0;
                failedApproachCells.clear();
            } else {
                remaining.removeIf(p -> loaded(p) && !oak(p));
                if (remaining.isEmpty()) return deferTreeExit(tick, TreeExit.EXHAUSTED);
                if (ineffectiveApproaches >= MAX_INEFFECTIVE_APPROACHES) {
                    log.info("MCAICORE C4 tree_approach_stalled anchor={} pos={} remaining={}",
                            fixed.anchor(), current(), remaining.size());
                    return deferTreeExit(tick, TreeExit.UNREACHABLE);
                }
                if (treeApproachGoals().isEmpty()) {
                    log.info("MCAICORE C4 tree_no_reachable_logs anchor={} pos={} remaining={}",
                            fixed.anchor(), current(), remaining.size());
                    return deferTreeExit(tick, TreeExit.UNREACHABLE);
                }
                route = new Route("FIXED_TREE_APPROACH", this::approach, this::treeApproachGoals);
                return phase(Phase.MINING);
            }
        }
        // The tree anchor can be outside a protection zone that includes an upper log.
        // A zone or structure can appear during a swing, before the cached verdict expires.
        if (!ExecutionBounds.possibleContact(world.recordedHome(), pos(attacked)))
            return failure("PICKUP_OUTSIDE_HOME_RADIUS");
        if (worldProtection != null && worldProtection.inspectHarvestTarget(
                pos(attacked), configSupplier.get().protectStructures()).protectedCell()) {
            Flight.event("Rejected", "C4.mine", "block", pos(attacked), "reason", "PROTECTED_CELL");
            return deferTreeExit(tick, TreeExit.UNREACHABLE);
        }
        var hit = world.miningHit(pos(attacked));
        if (hit == null) {
            log.info("MCAICORE C4 fixed_break_reposition anchor={} block={} position={}",
                    fixed.anchor(), attacked, position());
            stopBreaking();
            unreachableLogs.add(attacked);
            attacked = null;
            if (remaining.isEmpty()) return deferTreeExit(tick, TreeExit.UNREACHABLE);
            return reserveReplan() ? phase(Phase.MINING) : deferTreeExit(tick, TreeExit.UNREACHABLE);
        }
        if (tick - lastBreakProgress >= CoreEngine.STUCK_TIMEOUT) {
            log.info("MCAICORE C4 fixed_break_stalled anchor={} block={}", fixed.anchor(), attacked);
            stopBreaking();
            unreachableLogs.add(attacked);
            attacked = null;
            return remaining.isEmpty() ? deferTreeExit(tick, TreeExit.UNREACHABLE) : phase(Phase.MINING);
        }
        if (Flight.enabled()) Flight.plan("C4.mine", "hit", true, "breaking", breaking,
                "stage", breakStage, "sinceProgress", tick-lastBreakProgress, "remaining", remaining.size());
        if (taskToken.get() == null || !selectAxe() || !client.player.getMainHandItem().canDestroyBlock(
                client.level.getBlockState(pos(attacked)), client.level, pos(attacked), client.player)) {
            return deferTreeExit(tick, TreeExit.UNREACHABLE);
        }
        // Pickup can finish and the next attack can start within this same client tick.
        IntegratedServerProvenance.arm(taskToken.get(), client.player.getUUID());
        if (!breaking) {
            log.info("MCAICORE C4 fixed_break anchor={} block={}", fixed.anchor(), attacked);
            treeStarted = true;
            breaking = true;
            long call1 = Flight.attempt("C4FabricExecution.clickBlock", "block", pos(attacked), "face", hit.getDirection());
            baritone.getPlayerContext().playerController().clickBlock(pos(attacked), hit.getDirection());
            Flight.returned("C4FabricExecution.clickBlock", call1);
        } else {
            long call2 = Flight.attempt("C4FabricExecution.onPlayerDamageBlock", "block", pos(attacked), "face", hit.getDirection());
            baritone.getPlayerContext().playerController().onPlayerDamageBlock(pos(attacked), hit.getDirection());
            Flight.returned("C4FabricExecution.onPlayerDamageBlock", call2);
        }
        int progress = client.gameMode.getDestroyStage();
        if (progress > breakStage) {
            breakStage = progress;
            lastBreakProgress = tick;
        }
        return phase(Phase.MINING);
    }

    void observedRemoval(Point removed, long tick) {
        stopBreaking();
        remaining.remove(removed);
        unreachableLogs.remove(removed);
        ineffectiveApproaches = 0;
        failedApproachCells.clear();
        attacked = null;
        pickup = new Pickup(removed, tick);
    }

    private void preparePickup(long tick, OakDropLink link) {
        var block = link.block();
        var removed = new Point(block.getX(), block.getY(), block.getZ());
        remaining.remove(removed);
        unreachableLogs.remove(removed);
        ineffectiveApproaches = 0;
        failedApproachCells.clear();
        if (removed.equals(attacked)) {
            stopBreaking();
            attacked = null;
        }
        // The server publishes only committed breaks. An empty snapshot means no live linked drop.
        if (link.entities().isEmpty()) return;
        if (pickup == null || !pickup.block.equals(removed)) {
            pause();
            clearRoute("PREPARE_PICKUP");
            pickup = new Pickup(removed, tick);
        }
        pickup.breakId = link.breakId();
        pickup.visibleUntil = tick + PICKUP_WAIT_TICKS;
    }

    private PickupView visiblePickup(OakDropLink link) {
        ItemEntity item = null;
        for (UUID id : link.entities()) {
            if (client.level.getEntity(id) instanceof ItemEntity drop
                    && !drop.isRemoved() && drop.getItem().is(Items.OAK_LOG)) {
                item = drop;
                if (id.equals(pickup.entity)) break;
            }
        }
        return item == null ? null : new PickupView(item.getUUID(), item.position(), item.getBoundingBox(),
                client.player.position(), client.player.getBoundingBox(),
                !item.onGround() && !item.isInWater());
    }

    record PickupView(UUID entity, Vec3 position, AABB bounds, Vec3 feet, AABB playerBounds, boolean airborne) {
        PickupView(UUID entity, Vec3 position, AABB bounds, Vec3 feet, AABB playerBounds) {
            this(entity, position, bounds, feet, playerBounds, false);
        }
    }

    /** Owns only navigation. The Ledger remains the sole source of pickup credit. */
    private boolean pursuePickup(long tick, OakDropLink link, Function<OakDropLink, PickupView> visible) {
        if (link != null && !link.block().equals(pos(pickup.block))) link = null;
        if (link != null && link.entities().isEmpty()) return finishPickup(null);
        if (pickup.expired(tick)) return finishPickup("DEADLINE");

        var item = link == null ? null : visible.apply(link);
        if (item == null) {
            if (route != null) retryPickup("ENTITY_NOT_VISIBLE");
            if (tick < pickup.visibleUntil) {
                Flight.event("Wait", "C4.pickup", "reason", link == null ? "LINK" : "VISIBILITY",
                        "confirmation", true, "remaining", pickup.visibleUntil-tick);
                return true;
            }
            return finishPickup(link == null ? "NO_COMMITTED_LINK" : "ENTITY_NOT_VISIBLE");
        }

        pickup.entity = item.entity();
        pickup.position = item.position();
        pickup.visibleUntil = tick + PICKUP_WAIT_TICKS;
        AABB player = item.playerBounds();
        AABB drop = item.bounds();
        Vec3 from = item.feet();

        if (route != null) {
            if (route.destination != null && (!standable(route.destination)
                    || !pickup.cellCanTouch(route.destination, player, from, drop))) {
                retryPickup("DROP_MOVED_OR_CELL_INVALID");
            } else {
                switch (route.tick(tick)) {
                    case MOVING -> { return true; }
                    case FAILED -> retryPickup(route.failure);
                    case REACHED -> {
                        pickup.reachedCell = route.destination;
                        pickup.waitUntil = tick + PICKUP_WAIT_TICKS;
                        clearRoute("REACHED");
                        return true;
                    }
                }
            }
        }
        if (pickup.reachedCell != null) {
            if (tick < pickup.waitUntil && canTouch(player, drop)) {
                Flight.event("Wait", "C4.pickup", "reason", "TAKE", "confirmation", true,
                        "remaining", pickup.waitUntil-tick);
                return true;
            }
            retryPickup("NO_PICKUP_AT_CELL");
        }
        var feet = BlockPos.containing(from);
        var standing = new Point(feet.getX(), feet.getY(), feet.getZ());
        boolean canTouchHere = !pickup.tried.contains(standing) && canTouch(player, drop);
        if (item.airborne() && tick < pickup.settleUntil) {
            Flight.event("Wait", "C4.pickup", "reason", "AIRBORNE", "confirmation", true,
                    "remaining", pickup.settleUntil-tick);
            // Drop is still falling from an upper log; wait for it to land before burning retry attempts.
            return true;
        }
        if (!pickup.beginAttempt(tick)) return finishPickup(pickup.lastFailure);
        Flight.plan("C4.pickup", "touch", canTouchHere, "attempt", pickup.attempts);
        if (canTouchHere) {
            pickup.reachedCell = standing;
            pickup.waitUntil = tick + PICKUP_WAIT_TICKS;
        } else {
            route = new Route("PICKUP",
                    cell -> standable(cell) && pickup.cellCanTouch(cell, player, from, drop),
                    () -> pickupGoals(player, from, drop));
        }
        log.info("MCAICORE C4 pickup_attempt block={} entity={} pos={} attempt={}",
                pickup.block, pickup.entity, pickup.position, pickup.attempts);
        return true;
    }

    private void retryPickup(String why) {
        pickup.failedAt(route != null ? route.destination : pickup.reachedCell, why);
        clearRoute("RETRY_PICKUP");
    }

    private boolean finishPickup(String skipReason) {
        if (skipReason == null) {
            log.info("MCAICORE C4 pickup_link_closed block={} entity={} pos={}", pickup.block, pickup.entity, pickup.position);
        } else {
            if (pickup.breakId != null) unreachableDropBreaks.add(pickup.breakId);
            log.info("MCAICORE C4 pickup_skipped block={} entity={} pos={} reason={} attempts={} lastFailure={} classified=UNREACHABLE",
                    pickup.block, pickup.entity, pickup.position, skipReason, pickup.attempts, pickup.lastFailure);
        }
        pickup = null;
        clearRoute("FINISH_PICKUP");
        return false;
    }

    static boolean canTouch(AABB player, AABB drop) {
        // Vanilla Player.aiStep checks this volume before calling ItemEntity.playerTouch.
        return player.inflate(1, .5, 1).intersects(drop);
    }

    enum TreeExit { UNREACHABLE, EXHAUSTED }

    private static final class MiningOrder {
        private UUID handledBreak;
        private TreeExit pendingExit;
        private long exitAfter;

        Step defer(long tick, TreeExit exit) {
            pendingExit = exit;
            // Short 4-tick grace instead of 20-tick unconditional freeze after last log pickup is already closed.
            exitAfter = tick + 4;
            return phase(Phase.MINING);
        }

        Step tick(long tick, OakDropLink link, Consumer<OakDropLink> onBreak, BooleanSupplier pickup,
                  Supplier<Step> mine, Function<TreeExit, Step> exclude) {
            if (link != null && !link.breakId().equals(handledBreak)) {
                onBreak.accept(link);
                handledBreak = link.breakId();
            }
            if (pickup.getAsBoolean()) return phase(Phase.MINING);
            if (pendingExit == null) return mine.get();
            if (tick < exitAfter) return phase(Phase.MINING);
            var exit = pendingExit;
            clearExit();
            return exclude.apply(exit);
        }

        void clearExit() {
            pendingExit = null;
            exitAfter = 0;
        }

        void reset() {
            clearExit();
            handledBreak = null;
        }
    }

    static final class Pickup {
        private static final int MAX_ATTEMPTS = 2;
        private final Point block;
        private final long deadline;
        private final long settleUntil;
        private final Set<Point> tried = new HashSet<>();
        private long visibleUntil, waitUntil;
        private int attempts;
        private UUID breakId;
        private UUID entity;
        private Vec3 position;
        private Point reachedCell;
        private String lastFailure;

        Pickup(Point block, long tick) {
            this.block = block;
            deadline = tick + C4SegmentedRoute.PLANNING_TIMEOUT;
            settleUntil = tick + DROP_SETTLE_WAIT_TICKS;
            visibleUntil = tick + PICKUP_WAIT_TICKS;
        }

        boolean expired(long tick) { return tick >= deadline; }

        boolean beginAttempt(long tick) {
            if (expired(tick) || attempts >= MAX_ATTEMPTS) return false;
            attempts++;
            return true;
        }

        boolean cellCanTouch(Point cell, AABB player, Vec3 from, AABB drop) {
            var atCell = player.move(cell.x() + .5 - from.x(), cell.y() - from.y(), cell.z() + .5 - from.z());
            return !tried.contains(cell) && canTouch(atCell, drop);
        }

        void failedAt(Point cell, String reason) {
            if (cell != null) tried.add(cell);
            reachedCell = null;
            lastFailure = reason;
        }
    }

    @FunctionalInterface
    interface HomeRouteRunner {
        RouteResult tick(long tick, boolean fallback, List<Point> goals);
    }

    void seedHomeForTest(Home exactHome, Point exactHomeBlock) {
        this.home = exactHome;
        this.homeBlock = exactHomeBlock;
        this.activeHome = exactHome;
        this.activeHomeBlock = exactHomeBlock;
        this.homeFallbackCells = List.of();
        this.usingHomeFallback = false;
        this.homeFallbackTried = false;
        this.returnStanding = false;
        this.settleWait = 0;
        this.arrival = new C4HomeArrival();
    }

    boolean isUsingHomeFallback() {
        return usingHomeFallback;
    }

    Point activeHomeBlock() {
        return activeHomeBlock;
    }

    static List<Point> findHomeFallbackCells(Home exactHome, Point excludedHomeBlock,
                                             Predicate<Point> standableGround,
                                             Predicate<Point> safeAnchor) {
        if (exactHome == null) return List.of();
        int baseX = (int) Math.floor(exactHome.x());
        int baseY = (int) Math.floor(exactHome.y());
        int baseZ = (int) Math.floor(exactHome.z());
        List<Point> candidates = new ArrayList<>();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int cx = baseX + dx;
                int cz = baseZ + dz;
                double hdx = (cx + 0.5) - exactHome.x();
                double hdz = (cz + 0.5) - exactHome.z();
                if (hdx * hdx + hdz * hdz > HOME_HORIZONTAL_TOLERANCE_SQ) continue;
                for (int dy = HOME_FALLBACK_MAX_DY; dy >= HOME_FALLBACK_MIN_DY; dy--) {
                    Point cell = new Point(cx, baseY + dy, cz);
                    if (cell.equals(excludedHomeBlock)) continue;
                    if (standableGround.test(cell) && safeAnchor.test(cell)) {
                        candidates.add(cell);
                    }
                }
            }
        }
        candidates.sort(Comparator
                .comparingDouble((Point p) -> {
                    double hdx = (p.x() + 0.5) - exactHome.x();
                    double hdz = (p.z() + 0.5) - exactHome.z();
                    return hdx * hdx + hdz * hdz;
                })
                .thenComparingInt(p -> Math.abs(p.y() - baseY))
                .thenComparingInt(Point::x)
                .thenComparingInt(Point::z)
                .thenComparingInt(Point::y));
        return List.copyOf(candidates);
    }

    private Step returnHome(long tick, int confirmed) {
        return returnHomeStep(
                tick,
                confirmed,
                this::inventoryReady,
                this::position,
                this::current,
                () -> client.player.onGround(),
                this::standableHomeGround,
                p -> world.isSafeAnchor(pos(p), null),
                this::isReturnQuiet,
                this::tickHomeRoute);
    }

    private boolean isReturnQuiet() {
        var paths = baritone.getPathingBehavior();
        return !paths.isPathing() && paths.getInProgress().isEmpty()
                && !baritone.getCustomGoalProcess().isActive() && !baritone.getMineProcess().isActive()
                && !breaking && !client.gameMode.isDestroying();
    }

    private RouteResult tickHomeRoute(long tick, boolean fallback, List<Point> goals) {
        if (route == null) {
            if (!fallback) {
                route = new Route("HOME", homeBlock::equals, () -> List.of(homeBlock));
            } else {
                Set<Point> goalSet = Set.copyOf(goals);
                route = new Route("HOME_FALLBACK", goalSet::contains, () -> goals);
            }
        }
        var result = route.tick(tick);
        if (result != RouteResult.MOVING) clearRoute((fallback ? "HOME_FALLBACK_" : "HOME_") + result.name());
        return result;
    }

    Step returnHomeStep(long tick, int confirmed,
                        BooleanSupplier inventoryReady,
                        Supplier<Home> currentPosition,
                        Supplier<Point> currentBlock,
                        BooleanSupplier onGround,
                        Predicate<Point> standableGround,
                        Predicate<Point> safeAnchor,
                        BooleanSupplier quietSupplier,
                        HomeRouteRunner routeRunner) {
        Home observed = currentPosition.get();
        if (!inventoryReady.getAsBoolean() || confirmed < C4OakMission.REQUIRED) {
            return homeFailure("INVENTORY", observed);
        }
        Point standing = currentBlock.get();
        if (!returnStanding && !usingHomeFallback && !homeFallbackTried
                && (!standableGround.test(homeBlock) || !safeAnchor.test(homeBlock))) {
            if (!activateHomeFallback("HOME_UNSUPPORTED", standableGround, safeAnchor)) {
                return homeFailure("UNSAFE_HOME", observed);
            }
        }
        boolean atTarget;
        if (returnStanding) {
            atTarget = true;
        } else if (!usingHomeFallback) {
            atTarget = home.contains(observed);
        } else {
            atTarget = onGround.getAsBoolean() && homeFallbackCells.contains(standing);
            if (atTarget) {
                selectFallbackTarget(standing);
            }
        }
        if (atTarget && !isNativeNavActive()) {
            returnStanding = true;
            boolean quiet = onGround.getAsBoolean() && quietSupplier.getAsBoolean();
            boolean within = activeHome.contains(observed);
            if (!within || !safeAnchor.test(activeHomeBlock)) {
                return homeFailure(within ? "UNSAFE_HOME" : "OUTSIDE_TOLERANCE", observed);
            }
            if (!quiet && ++settleWait >= C4SegmentedRoute.PLANNING_TIMEOUT) {
                return homeFailure("NOT_QUIET", observed);
            }
            Flight.plan("C4.home", "within", within, "quiet", quiet, "fallback", usingHomeFallback,
                    "stable", arrival.stableTicks(), "confirmed", confirmed);
            if (arrival.observe(true, !quiet)) {
                log.info("MCAICORE C4 home_arrival exactHome={} activeHome={} fallback={} position={} stableTicks={} quiet={} confirmed={}",
                        home, activeHome, usingHomeFallback, observed, arrival.stableTicks(), quiet, confirmed);
                return phase(Phase.SUCCEEDED, "CONFIRMED_AND_HOME");
            }
            return phase(Phase.RETURNING_HOME);
        }
        List<Point> goals = usingHomeFallback ? homeFallbackCells : List.of(homeBlock);
        var result = routeRunner.tick(tick, usingHomeFallback, goals);
        if (result == RouteResult.FAILED) {
            if (!usingHomeFallback && !homeFallbackTried
                    && activateHomeFallback("ROUTE_UNREACHABLE", standableGround, safeAnchor)) {
                return phase(Phase.RETURNING_HOME);
            }
            return homeFailure("ROUTE_UNREACHABLE", observed);
        }
        if (result == RouteResult.REACHED) {
            if (usingHomeFallback) {
                Point afterStanding = currentBlock.get();
                Home afterObserved = currentPosition.get();
                Point reached = homeFallbackCells.contains(afterStanding)
                        ? afterStanding
                        : nearestPoint(homeFallbackCells, afterObserved);
                selectFallbackTarget(reached);
            }
            returnStanding = true;
        }
        return phase(Phase.RETURNING_HOME);
    }

    private boolean activateHomeFallback(String reason, Predicate<Point> standableGround, Predicate<Point> safeAnchor) {
        homeFallbackTried = true;
        List<Point> fallback = findHomeFallbackCells(home, homeBlock, standableGround, safeAnchor);
        if (fallback.isEmpty()) {
            log.info("MCAICORE C4 home_fallback_unavailable reason={} exactHome={} homeBlock={}",
                    reason, home, homeBlock);
            return false;
        }
        usingHomeFallback = true;
        homeFallbackCells = fallback;
        selectFallbackTarget(fallback.getFirst());
        clearRoute("HOME_FALLBACK_" + reason);
        log.info("MCAICORE C4 home_fallback reason={} exactHome={} fallbackTarget={} candidates={}",
                reason, home, activeHomeBlock, fallback.size());
        return true;
    }

    private void selectFallbackTarget(Point cell) {
        activeHomeBlock = cell;
        activeHome = new Home(home.dimension(), cell.x() + 0.5, cell.y(), cell.z() + 0.5);
    }

    private static Point nearestPoint(List<Point> cells, Home observed) {
        Point best = cells.getFirst();
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (Point cell : cells) {
            double dx = (cell.x() + 0.5) - observed.x();
            double dy = cell.y() - observed.y();
            double dz = (cell.z() + 0.5) - observed.z();
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = cell;
            }
        }
        return best;
    }

    private int settleWait;
    private Step homeFailure(String cause, Home observed) {
        Home target = activeHome != null ? activeHome : home;
        log.info("MCAICORE C4 home_failed cause={} exactHome={} activeHome={} fallback={} position={} withinTolerance={} stableTicks={}",
                cause, home, target, usingHomeFallback, observed,
                target != null && target.contains(observed), arrival.stableTicks());
        return failure("HOME_RETURN_FAILED");
    }
    private boolean inventoryReady() {
        return world.inventoryCount(C4OakMission.OAK) - initialInventory >= C4OakMission.REQUIRED;
    }

    private boolean reserveReplan() {
        if (replans >= C4SegmentedRoute.TASK_MAX_REPLANS) return false;
        replans++;
        return true;
    }

    private List<Point> orderedRemainingLogs() {
        if (fixed == null) return List.of();
        Point origin = current();
        List<Point> logs = new ArrayList<>();
        for (Point p : fixed.logs()) {
            if (remaining.contains(p) && !unreachableLogs.contains(p) && oak(p)) {
                logs.add(p);
            }
        }
        logs.sort(Comparator.comparingInt(Point::y)
                .thenComparingDouble(p -> horizontalDistSq(origin, p)));
        return logs;
    }

    private static double horizontalDistSq(Point a, Point b) {
        double dx = a.x() - b.x();
        double dz = a.z() - b.z();
        return dx * dx + dz * dz;
    }

    private Point findMineableLog() {
        if (fixed == null || client == null || client.player == null) return null;
        for (Point p : orderedRemainingLogs()) {
            if (world.miningHit(pos(p)) != null) return p;
        }
        return null;
    }

    private boolean approach(Point feet) {
        if (!standable(feet)) return false;
        if (feet.equals(current())) {
            return findMineableLog() != null;
        }
        return approachCell(feet);
    }

    private boolean approachCell(Point feet) {
        if (!standable(feet) || failedApproachCells.contains(feet)) return false;
        var eye = new Vec3(feet.x() + .5, feet.y() + client.player.getEyeHeight(), feet.z() + .5);
        return orderedRemainingLogs().stream().anyMatch(p -> hitWithMargin(p, eye, APPROACH_REACH_MARGIN) != null);
    }

    private BlockHitResult hitWithMargin(Point p, Vec3 eye, double reachMargin) {
        if (!loaded(p)) return null;
        Vec3 center = Vec3.atCenterOf(pos(p));
        double reach = Math.max(0.5, client.player.blockInteractionRange() - reachMargin);
        if (eye.distanceToSqr(center) > reach * reach) return null;
        var hit = client.level.clip(new ClipContext(eye, center, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, client.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos(p)) ? hit : null;
    }

    private boolean selectAxe() {
        var inventory = client.player.getInventory();
        if (client.player.getMainHandItem().is(ItemTags.AXES)
                && UniversalGoalExecution.canKeepMining(client.player.getMainHandItem())) return true;
        for (int slot = 0; slot < 9; slot++) {
            if (inventory.getItem(slot).is(ItemTags.AXES)
                    && UniversalGoalExecution.canKeepMining(inventory.getItem(slot))) {
                long call3 = Flight.attempt("C4FabricExecution.setSelectedSlot", "slot", slot);
                inventory.setSelectedSlot(slot);
                Flight.returned("C4FabricExecution.setSelectedSlot", call3);
                return true;
            }
        }
        return UniversalGoalExecution.selectSafeFallback(client.player);
    }

    boolean keepingBreak() { return breaking; }

    @Override public void pause() {
        try {
            if (nativeNav != null && nativeNav.isActive()) nativeNav.cancelHard("C4_PAUSED");
        } finally {
            stopBreaking();
            if (route != null && navRecorder.isEnabled()) navRecorder.sealRoute("PAUSED");
        }
    }

    @Override public void stop() {
        try {
            pause();
        } finally {
            if (nativeNav != null && nativeNav.isActive()) nativeNav.cancelHard("C4_STOPPED");
            clearRoute("STOPPED");
            pickup = null;
            attacked = null;
            unreachableLogs.clear();
            failedApproachCells.clear();
            unreachableDropBreaks.clear();
            ineffectiveApproaches = 0;
            miningOrder.clearExit();
        }
    }

    private void clearRoute(String reason) {
        if (nativeNav != null && nativeNav.isActive()) nativeNav.cancelSafe(reason);
        if (route != null && navRecorder.isEnabled()) navRecorder.sealRoute(reason);
        route = null;
    }

    private void stopBreaking() {
        if (!breaking) return;
        breaking = false;
        if (client.gameMode != null && client.gameMode.isDestroying()) {
            long call4 = Flight.attempt("C4FabricExecution.resetBlockRemoving");
            baritone.getPlayerContext().playerController().resetBlockRemoving();
            Flight.returned("C4FabricExecution.resetBlockRemoving", call4);
        }
    }

    private C4TreeSearch.Block scanBlock(Point point) {
        if (!loaded(point)) return C4TreeSearch.Block.UNLOADED;
        var b = client.level.getBlockState(pos(point));
        if (b.is(Blocks.OAK_LOG)) return C4TreeSearch.Block.LOG;
        return b.is(BlockTags.LEAVES) ? C4TreeSearch.Block.LEAF : C4TreeSearch.Block.OTHER;
    }

    private boolean oak(Point p) { return loaded(p) && client.level.getBlockState(pos(p)).is(Blocks.OAK_LOG); }

    private boolean loaded(Point p) {
        // ClientLevel.hasChunk is unconditional in 26.3. The cache tests actual residency without loading.
        return client.level.getChunkSource().hasChunk(
                SectionPos.blockToSectionCoord(p.x()), SectionPos.blockToSectionCoord(p.z()));
    }

    private boolean clear(Point p) {
        if (!loaded(p)) return false;
        var block = pos(p);
        var state = client.level.getBlockState(block);
        return state.getFluidState().isEmpty() && state.getCollisionShape(client.level, block).isEmpty()
                && !state.is(Blocks.FIRE) && !state.is(Blocks.SOUL_FIRE) && !state.is(Blocks.POWDER_SNOW)
                && !state.is(Blocks.SWEET_BERRY_BUSH) && !state.is(Blocks.WITHER_ROSE);
    }

    private boolean standable(Point p) {
        if (!clear(p) || !clear(p.offset(0, 1, 0))) return false;
        var floor = pos(p).below();
        var block = client.level.getBlockState(floor);
        return block.isFaceSturdy(client.level, floor, Direction.UP)
                && block.getFluidState().isEmpty() && !block.is(Blocks.MAGMA_BLOCK);
    }

    private boolean standableHomeGround(Point p) {
        if (!standable(p)) return false;
        var floor = pos(p).below();
        return !client.level.getBlockState(floor).is(BlockTags.LEAVES);
    }

    private Point current() {
        var p = client.player.blockPosition();
        return new Point(p.getX(), p.getY(), p.getZ());
    }

    private Home position() {
        return new Home(client.level.dimension().identifier().toString(),
                client.player.getX(), client.player.getY(), client.player.getZ());
    }

    private static BlockPos pos(Point p) { return new BlockPos(p.x(), p.y(), p.z()); }
    private static Step phase(Phase phase) { return phase(phase, null); }
    private static Step phase(Phase phase, String reason) { return new Step(phase, reason); }
    private static Step failure(String reason) { return phase(Phase.FAILED, reason); }

    private List<Point> treeApproachGoals() {
        if (fixed == null || client == null || client.player == null) return List.of();
        Point origin = current();
        boolean canMineHere = findMineableLog() != null;
        Map<Point, Integer> cellLowestLogY = new HashMap<>();
        for (Point logPos : orderedRemainingLogs()) {
            for (int dx = -4; dx <= 4; dx++) {
                // The observer's eye is above their feet. Canopy logs can be in reach
                // from ground several blocks below the target, especially below the trunk.
                int below = (int) Math.ceil(client.player.blockInteractionRange() + client.player.getEyeHeight());
                for (int dy = -below; dy <= 2; dy++) {
                    for (int dz = -4; dz <= 4; dz++) {
                        Point candidate = logPos.offset(dx, dy, dz);
                        if (!canMineHere && candidate.equals(origin)) continue;
                        if (cellLowestLogY.containsKey(candidate)) continue;
                        if (standable(candidate) && !failedApproachCells.contains(candidate)) {
                            var eye = new Vec3(candidate.x() + .5,
                                    candidate.y() + client.player.getEyeHeight(),
                                    candidate.z() + .5);
                            if (hitWithMargin(logPos, eye, APPROACH_REACH_MARGIN) != null) {
                                cellLowestLogY.put(candidate, logPos.y());
                            }
                        }
                    }
                }
            }
        }
        List<Point> sorted = new ArrayList<>(cellLowestLogY.keySet());
        sorted.sort(Comparator.comparingInt((Point p) -> cellLowestLogY.getOrDefault(p, Integer.MAX_VALUE))
                .thenComparingDouble(p -> pos(origin).distSqr(pos(p))));
        return sorted.size() > MAX_TREE_APPROACH_GOALS
                ? List.copyOf(sorted.subList(0, MAX_TREE_APPROACH_GOALS))
                : sorted;
    }

    private List<Point> pickupGoals(AABB player, Vec3 from, AABB drop) {
        if (pickup == null) return List.of();
        BlockPos center = BlockPos.containing(drop.getCenter());
        List<Point> goals = new ArrayList<>();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    Point cell = new Point(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (standable(cell) && pickup.cellCanTouch(cell, player, from, drop)) {
                        goals.add(cell);
                    }
                }
            }
        }
        if (client != null && client.player != null && goals.size() > 1) {
            Point origin = current();
            goals.sort(Comparator.comparingDouble(p -> pos(origin).distSqr(pos(p))));
        }
        return goals;
    }

    private int travelBoundRadius() {
        return Math.max(discoveryLimit, radius) + 4;
    }

    private boolean isWithinTravelBounds(BlockPos p) {
        if (world != null && !ExecutionBounds.contains(world.recordedHome(), p)) return false;
        if (homeBlock == null) return true;
        int limit = travelBoundRadius();
        return pos(homeBlock).distSqr(p) <= (double) limit * limit;
    }

    private boolean isProtectedCell(BlockPos p) {
        if (client == null || client.level == null) return false;
        var feet = client.level.getBlockState(p);
        var head = client.level.getBlockState(p.above());
        return isPortalBlock(feet) || isPortalBlock(head);
    }

    private static boolean isPortalBlock(net.minecraft.world.level.block.state.BlockState state) {
        return state.is(Blocks.NETHER_PORTAL) || state.is(Blocks.END_PORTAL) || state.is(Blocks.END_GATEWAY);
    }

    private final class NativeWorldAccess implements NativeBaritoneNavigator.WorldAccess {
        @Override public NativeBaritoneNavigator.PlayerState player() {
            if (client == null || client.player == null) return null;
            var p = client.player;
            var v = p.getDeltaMovement();
            return new NativeBaritoneNavigator.PlayerState(current(), p.getX(), p.getY(), p.getZ(),
                    v.x, v.y, v.z, p.onGround());
        }
        @Override public boolean isChunkLoaded(BlockPos p) {
            return C4FabricExecution.this.loaded(new Point(p.getX(), p.getY(), p.getZ()));
        }
        @Override public boolean isStandable(Point p) { return C4FabricExecution.this.standable(p); }
        @Override public boolean isPlayerInWater() { return client != null && client.player != null && client.player.isInWater(); }
        @Override public boolean isWaterSurface(BlockPos p) { return WaterOverhangBypass.isWaterSurface(client, p); }
        @Override public boolean hasLowWaterCeiling(BlockPos p) { return WaterOverhangBypass.hasLowWaterCeiling(client, p); }
        @Override public boolean isOpenWaterSurface(BlockPos p) { return WaterOverhangBypass.isOpenWaterSurface(client, p); }
        @Override public boolean isWithinTravelBounds(BlockPos p) {
            return C4FabricExecution.this.isWithinTravelBounds(p);
        }
        @Override public boolean isProtected(BlockPos p) { return C4FabricExecution.this.isProtectedCell(p); }
    }

    enum RouteResult { MOVING, REACHED, FAILED }

    private final class Route {
        private final String purpose;
        private final Predicate<Point> target;
        private final Supplier<List<Point>> nativeGoals;
        private Point destination;
        private String failure;

        Route(String purpose, Predicate<Point> target, Supplier<List<Point>> nativeGoals) {
            this.purpose = purpose;
            this.target = target;
            this.nativeGoals = nativeGoals;
        }

        private long routeTickIndex;

        RouteResult tick(long tick) {
            var snapshot = observeBefore(tick);
            var result = advance(tick);
            observeAfter(snapshot, result == RouteResult.FAILED ? NavFlightRecorder.Decision.FAILED
                    : result == RouteResult.REACHED ? NavFlightRecorder.Decision.SEGMENT_REACHED
                    : NavFlightRecorder.Decision.NONE, NavFlightRecorder.RecoveryReason.NONE, result);
            return result;
        }

        private NavFlightRecorder.Snapshot observeBefore(long tick) {
            if (!navRecorder.isEnabled()) return null;
            try {
                CoreEngine.Token tok = taskToken != null ? taskToken.get() : null;
                String tid = tok != null && tok.taskId() != null ? tok.taskId().toString() : "UNAVAILABLE";
                long epoch = tok != null ? tok.controlEpoch() : -1L;
                NavFlightRecorder.Snapshot snap = navRecorder.beginTick(this, tid, epoch);
                if (snap == null) return null;
                snap.routeTickIndex = routeTickIndex++;
                snap.tickArg = tick;
                snap.gameTick = client.level != null ? client.level.getGameTime() : -1L;
                snap.purpose = purpose;
                var leg = nativeNav.activeLeg();
                snap.segmentId = leg == null ? 0 : Math.toIntExact(leg.legId());
                var player = client.player;
                if (player != null) {
                    snap.playerX = player.getX();
                    snap.playerY = player.getY();
                    snap.playerZ = player.getZ();
                    var vel = player.getDeltaMovement();
                    snap.velX = vel.x;
                    snap.velY = vel.y;
                    snap.velZ = vel.z;
                    snap.onGround = player.onGround();
                    snap.horizontalCollision = player.horizontalCollision;
                    snap.verticalCollision = player.verticalCollision;
                    snap.yawBefore = player.getYRot();
                }
                var executor = baritone.getPathingBehavior().getCurrent();
                if (executor != null) {
                    var path = executor.getPath().positions();
                    int i = executor.getPosition();
                    if (i >= 0 && i + 1 < path.size()) {
                        var from = path.get(i);
                        var to = path.get(i + 1);
                        populateEdgePre(snap, new Point(from.getX(), from.getY(), from.getZ()),
                                new Point(to.getX(), to.getY(), to.getZ()), i, path.size());
                        if (i + 2 < path.size()) {
                            var next = path.get(i + 2);
                            snap.hasNextWaypoint = true;
                            snap.nextWaypointX = next.getX();
                            snap.nextWaypointY = next.getY();
                            snap.nextWaypointZ = next.getZ();
                        }
                    }
                }
                return snap;
            } catch (Exception ignored) {
                return null;
            }
        }

        private void populateEdgePre(NavFlightRecorder.Snapshot snap, Point from, Point goal, int index, int size) {
            try {
                snap.edgeIndex = index;
                snap.waypointIndex = index + 1;
                snap.stepCount = size;
                snap.hasPrevWaypoint = true;
                snap.prevWaypointX = from.x();
                snap.prevWaypointY = from.y();
                snap.prevWaypointZ = from.z();
                snap.hasTargetWaypoint = true;
                snap.targetWaypointX = goal.x();
                snap.targetWaypointY = goal.y();
                snap.targetWaypointZ = goal.z();
                snap.hasEdgeMetrics = true;
                snap.edgeDy = goal.y() - from.y();
                snap.edgeLength = Math.hypot(goal.x() - from.x(), goal.z() - from.z());
                var player = client.player;
                if (player != null) {
                    snap.signedEdgeProgress = NavFlightRecorder.signedHorizontalProgress(
                            from.x(), from.z(), goal.x(), goal.z(), player.getX(), player.getZ());
                }
            } catch (Exception ignored) {
                // Isolate ordinary telemetry failures.
            }
        }

        private void observeAfter(NavFlightRecorder.Snapshot snap,
                                  NavFlightRecorder.Decision decision,
                                  NavFlightRecorder.RecoveryReason recovery,
                                  RouteResult res) {
            if (snap == null) return;
            try {
                var player = client.player;
                if (player != null) snap.yawAfter = player.getYRot();
                var input = baritone != null ? baritone.getInputOverrideHandler() : null;
                if (input != null) {
                    snap.moveForward = input.isInputForcedDown(Input.MOVE_FORWARD);
                    snap.jump = input.isInputForcedDown(Input.JUMP);
                    snap.sprint = input.isInputForcedDown(Input.SPRINT);
                    snap.sneak = input.isInputForcedDown(Input.SNEAK);
                    snap.moveLeft = input.isInputForcedDown(Input.MOVE_LEFT);
                    snap.moveRight = input.isInputForcedDown(Input.MOVE_RIGHT);
                    snap.moveBack = input.isInputForcedDown(Input.MOVE_BACK);
                }
                snap.movementReleased = res != RouteResult.MOVING && !isNativeNavActive();
                snap.decision = decision;
                snap.recoveryReason = recovery;
                snap.routeResult = res != null ? res.name() : "NONE";
                snap.failureReason = failure != null ? failure : "NONE";
                navRecorder.recordTick(snap);
            } catch (Exception ignored) {
                // Isolate ordinary telemetry failures.
            }
        }

        private RouteResult advance(long tick) {
            if (nativeNav == null) return fail("BARITONE_UNAVAILABLE");
            if (!nativeNav.isActive()) {
                if (("TREE_APPROACH".equals(purpose) || "FIXED_TREE_APPROACH".equals(purpose))
                        && taskToken.get() != null && client.player.onGround()
                        && loaded(current()) && isWithinTravelBounds(client.player.blockPosition())
                        && !isProtectedCell(client.player.blockPosition()) && target.test(current())) {
                    destination = current();
                    Flight.event("DecisionTrace", "C4.mine", "action", "STAY", "reachable", true,
                            "reject", "APPROACH_UNNECESSARY");
                    return RouteResult.REACHED;
                }
                int planningLimit = pickup == null ? C4SegmentedRoute.PLANNING_TIMEOUT : PICKUP_PLAN_TICKS;
                boolean started = nativeNav.startLeg(purpose, nativeGoals.get(), target, tick, planningLimit);
                if (!started) {
                    return fail(nativeNav.lastFailure() != null ? nativeNav.lastFailure() : "NATIVE_START_FAILED");
                }
                return RouteResult.MOVING;
            }
            return switch (nativeNav.tick(tick)) {
                case MOVING -> RouteResult.MOVING;
                case REACHED -> {
                    if (client != null && client.player != null) destination = current();
                    yield RouteResult.REACHED;
                }
                case FAILED -> fail(nativeNav.lastFailure() != null ? nativeNav.lastFailure() : "NATIVE_FAILED");
            };
        }

        private RouteResult fail(String why) {
            failure = why;
            return RouteResult.FAILED;
        }
    }

    /** Development-only adapter to run the production Route controller from the isolated test harness. */
    interface DevRoute {
        String tick(long tick);
        String failure();
        void cancel();
    }

    NavFlightRecorder navRecorder() {
        return navRecorder;
    }

    DevRoute createDevRoute(String purpose, Point target) {
        Route devRoute = new Route(purpose, target::equals, () -> List.of(target));
        return new DevRoute() {
            @Override public String tick(long tick) {
                return devRoute.tick(tick).name();
            }

            @Override public String failure() {
                return devRoute.failure;
            }

            @Override public void cancel() { preemptNativeNavigation("DEV_ROUTE_CANCEL"); }
        };
    }
}
