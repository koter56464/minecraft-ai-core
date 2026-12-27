package dev.mcaicore.fabric;

import static dev.mcaicore.fabric.PickupTerrain.toPoint;

import dev.mcaicore.C4SegmentedRoute;
import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.Flight;
import dev.mcaicore.autonomy.ActionCostModel.FailureCooldownMap;
import dev.mcaicore.autonomy.RecipeCatalog;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.PlanStep;
import dev.mcaicore.autonomy.UniversalGoalMission.StepOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Modular workstation lifecycle & portability manager extracted from {@link UniversalGoalExecution}.
 *
 * <p>Responsibilities:
 * <ul>
 *   <li>Crafting table & furnace discovery (fixing {@link WorldKnowledgeStore} lookup beyond 4.5m reach
 *       and guarding against 50+ block vertical cave-to-surface reach mismatches).</li>
 *   <li>Safe workstation placement with trail-backtrack site finding.</li>
 *   <li>Bot-owned crafting table tracking ({@code botPlacedTables}) and pre-descent reclamation
 *       so subterranean mining expeditions carry their own crafting table instead of getting stranded
 *       at {@code Y = -50..20} with zero wood.</li>
 * </ul>
 */
final class WorkstationManager {
    static final int TABLE_SCAN_RADIUS = 16;
    private static final int MAX_VERTICAL_TABLE_REUSE = 14;

    private final Minecraft client;
    private final FabricWorldPort world;
    private final ClientWorldProtection protection;
    private final WorldKnowledgeStore knowledge;
    private final ClientCraftingExecutor crafting;
    private final Supplier<AiCoreConfig> configSupplier;
    private final Logger log;

    private BlockPos tablePos;
    private BlockPos verifiedTable;
    private BlockPos furnacePos;
    private CoreEngine.Token stationOwner;
    private boolean returningToVerifiedTable;
    private BlockPos pendingPlacement;
    private long placementSentTick;
    private int placeAttempts;
    private final java.util.function.LongPredicate openAlcove;
    private final Set<BlockPos> unreachableTables = new HashSet<>();
    private final Map<BlockPos, Integer> transientTableFailures = new HashMap<>();
    private final Set<BlockPos> triedPlacementWaypoints = new HashSet<>();
    private final Set<BlockPos> botPlacedTables = new HashSet<>();

    WorkstationManager(
            Minecraft client,
            FabricWorldPort world,
            ClientWorldProtection protection,
            WorldKnowledgeStore knowledge,
            ClientCraftingExecutor crafting,
            Supplier<AiCoreConfig> configSupplier,
            Logger log, java.util.function.LongPredicate openAlcove) {
        this.openAlcove = Objects.requireNonNull(openAlcove);
        this.client = Objects.requireNonNull(client, "client");
        this.world = Objects.requireNonNull(world, "world");
        this.protection = Objects.requireNonNull(protection, "protection");
        this.knowledge = knowledge;
        this.crafting = Objects.requireNonNull(crafting, "crafting");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.log = Objects.requireNonNull(log, "log");
    }

    void resetMission() {
        unreachableTables.clear();
        transientTableFailures.clear();
        botPlacedTables.clear();
        verifiedTable = null;
        tablePos = null;
        furnacePos = null;
        returningToVerifiedTable = false;
        pendingPlacement = null;
        placeAttempts = 0;
        transientTableFailures.clear();
        triedPlacementWaypoints.clear();
    }

    void onBeginStep(CoreEngine.Token token) {
        if (!Objects.equals(stationOwner, token)) {
            stationOwner = token;
            furnacePos = null;
        }
        pendingPlacement = null;
        placeAttempts = 0;
        transientTableFailures.clear();
        triedPlacementWaypoints.clear();
    }

    void onStop() {
        tablePos = null;
        returningToVerifiedTable = false;
        pendingPlacement = null;
    }

    boolean isReturningToVerifiedTable() {
        return returningToVerifiedTable;
    }

    BlockPos tablePos() {
        return tablePos;
    }

    BlockPos furnacePos() {
        return furnacePos;
    }

    boolean ownsPlacedTable(BlockPos pos) {
        return pos != null && botPlacedTables.contains(pos);
    }

    void forgetReclaimedTable(BlockPos pos) {
        if (pos == null) return;
        botPlacedTables.remove(pos);
        if (pos.equals(tablePos)) tablePos = null;
        if (pos.equals(verifiedTable)) verifiedTable = null;
    }

    /**
     * Finds a nearby bot-placed crafting table eligible for pre-expedition reclamation
     * (within 10 horizontal blocks and 4 vertical blocks, unprotected, and still present).
     */
    BlockPos findReclaimableBotTable() {
        if (client.player == null || client.level == null || botPlacedTables.isEmpty()) return null;
        BlockPos origin = client.player.blockPosition();
        boolean protect = configSupplier.get().protectStructures();
        BlockPos best = null;
        double bestDist = Double.POSITIVE_INFINITY;
        var it = botPlacedTables.iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next();
            if (!isLoaded(pos)) continue;
            if (!client.level.getBlockState(pos).is(Blocks.CRAFTING_TABLE)) {
                it.remove();
                continue;
            }
            int dx = pos.getX() - origin.getX();
            int dy = pos.getY() - origin.getY();
            int dz = pos.getZ() - origin.getZ();
            if (Math.abs(dy) > 4 || dx * dx + dz * dz > 10 * 10) continue;
            if (!ExecutionBounds.possibleContact(world.recordedHome(), pos)) continue;
            if (!world.miningAllowed(pos) || protection.inspectHarvestTarget(pos, protect).protectedCell()) continue;
            double d = pos.distSqr(origin);
            if (d < bestDist) {
                bestDist = d;
                best = pos;
            }
        }
        return best;
    }

    boolean hasNearbyCraftingTable(Function<BlockPos, BlockHitResult> liveHit) {
        var table = findNearbyCraftingTable(liveHit);
        if (table != null && knowledge != null)
            knowledge.rememberCraftingTable(client.level.dimension().identifier().toString(), table);
        return table != null;
    }

    boolean hasNearbyFurnace() {
        return findNearbyFurnace() != null;
    }

    BlockPos findNearbyFurnace() {
        if (client.player == null || client.level == null || knowledge == null) return null;
        BlockPos origin = client.player.blockPosition();
        String dimension = client.level.dimension().identifier().toString();
        return knowledge.findNearestValidFurnace(dimension, origin, TABLE_SCAN_RADIUS,
                p -> isLoaded(p) && Math.abs(p.getY() - origin.getY()) <= MAX_VERTICAL_TABLE_REUSE
                        && ExecutionBounds.contains(world.recordedHome(), p)
                        && !knowledge.isInsideProtectedZone(dimension, p),
                p -> client.level.getBlockState(p).is(Blocks.FURNACE), protection::ownsFurnace);
    }

    BlockPos findNearbyCraftingTable(Function<BlockPos, BlockHitResult> liveHit) {
        if (client.player == null || client.level == null) return null;
        BlockPos origin = client.player.blockPosition();
        String dim = client.level.dimension().identifier().toString();
        if (knowledge != null) {
            BlockPos known = knowledge.findNearestValidCraftingTable(dim, origin, TABLE_SCAN_RADIUS,
                    this::isLoaded, pos -> client.level.getBlockState(pos).is(Blocks.CRAFTING_TABLE));
            if (known != null && !unreachableTables.contains(known)
                    && Math.abs(known.getY() - origin.getY()) <= MAX_VERTICAL_TABLE_REUSE
                    && ExecutionBounds.contains(world.recordedHome(), known)) {
                return known;
            }
        }
        BlockPos best = null;
        double bestDist = Double.POSITIVE_INFINITY;
        for (int dx = -TABLE_SCAN_RADIUS; dx <= TABLE_SCAN_RADIUS; dx++) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dz = -TABLE_SCAN_RADIUS; dz <= TABLE_SCAN_RADIUS; dz++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    if (!isLoaded(p) || unreachableTables.contains(p)) continue;
                    if (!ExecutionBounds.contains(world.recordedHome(), p)) continue;
                    if (client.level.getBlockState(p).is(Blocks.CRAFTING_TABLE)) {
                        if (liveHit.apply(p) != null) return p.immutable();
                        double d = p.distSqr(origin);
                        if (d < bestDist) {
                            bestDist = d;
                            best = p.immutable();
                        }
                    }
                }
            }
        }
        if (best != null && knowledge != null) {
            knowledge.rememberCraftingTable(dim, best);
        }
        return best;
    }

    boolean isWorkstation(BlockPos pos, Block block) {
        return pos != null && isLoaded(pos) && client.level.getBlockState(pos).is(block);
    }

    // A height cutoff is a preference when a portable replacement exists.
    // A previously verified mission station remains an option when the only
    // alternative is to abandon the step and acquire more materials.
    static boolean considerVerifiedTable(int verticalDistance, boolean carried,
                                         boolean owned, boolean permitted) {
        return permitted && (verticalDistance <= MAX_VERTICAL_TABLE_REUSE + 6
                || (owned && !carried));
    }

    static boolean preferCarriedTable(boolean carried, double distanceSquared) {
        return carried && distanceSquared > TABLE_SCAN_RADIUS * TABLE_SCAN_RADIUS;
    }

    static boolean reuseObservedTable(double distanceSq, int elevation, boolean permitted, boolean failed) {
        return permitted && !failed && elevation <= MAX_VERTICAL_TABLE_REUSE
                && distanceSq <= 4 * TABLE_SCAN_RADIUS * TABLE_SCAN_RADIUS;
    }

    /** A plan may count a public table seen before gathering. Never widen the block scan
     * or infer ownership. Recheck the loaded station and restrictions before approaching it. */
    private BlockPos observedTable() {
        if (knowledge == null || client.player == null || client.level == null
                || world.inventoryCount(RecipeCatalog.CRAFTING_TABLE) > 0) return null;
        var origin = client.player.blockPosition();
        String dim = client.level.dimension().identifier().toString();
        var pos = knowledge.findNearestValidCraftingTable(dim, origin, 2 * TABLE_SCAN_RADIUS,
                this::isLoaded, cell -> client.level.getBlockState(cell).is(Blocks.CRAFTING_TABLE));
        if (pos == null) return null;
        boolean permitted = ExecutionBounds.contains(world.recordedHome(), pos)
                && !protection.isProtectedForTravel(pos) && !knowledge.isInsideProtectedZone(dim, pos);
        return reuseObservedTable(pos.distSqr(origin), Math.abs(pos.getY() - origin.getY()),
                permitted, unreachableTables.contains(pos)) ? pos : null;
    }

    static boolean preferLocalCraft(int height, int planks, int logs) {
        return height > 24 && (planks >= 4 || logs >= 1);
    }

    static boolean cheaperLocalTable(int height, double horizontal, int planks, int logs) {
        // A round trip includes the climb back to the worksite. Keep nearby tables
        // and always retain a verified fallback if there is no replacement wood.
        return preferLocalCraft(height, planks, logs)
                || ((planks >= 4 || logs >= 1) && 2 * horizontal + 4 * height > 64);
    }

    private boolean enoughWoodForLocalTable() {
        int planks = 0, logs = 0;
        var inv = client.player.getInventory();
        for (int i = 0; i < 36; i++) {
            var stack = inv.getItem(i);
            if (stack.is(net.minecraft.tags.ItemTags.PLANKS)) planks += stack.getCount();
            if (stack.is(net.minecraft.tags.ItemTags.LOGS)) logs += stack.getCount();
        }
        return cheaperLocalTable(Math.abs(verifiedTable.getY()-client.player.getBlockY()),
                Math.hypot(verifiedTable.getX()-client.player.getBlockX(), verifiedTable.getZ()-client.player.getBlockZ()),
                planks, logs);
    }

    private boolean canRevisitVerifiedTable() {
        if (client.player == null || !isWorkstation(verifiedTable, Blocks.CRAFTING_TABLE)
                || unreachableTables.contains(verifiedTable)) return false;
        String dimension = client.level.dimension().identifier().toString();
        boolean permitted = ExecutionBounds.contains(world.recordedHome(), verifiedTable)
                && !protection.isProtectedForTravel(verifiedTable)
                && (knowledge == null || !knowledge.isInsideProtectedZone(dimension, verifiedTable));
        boolean carried = world.inventoryCount(RecipeCatalog.CRAFTING_TABLE) > 0;
        if (!carried && enoughWoodForLocalTable()) return false;
        return !preferCarriedTable(carried, verifiedTable.distSqr(client.player.blockPosition()))
                && considerVerifiedTable(Math.abs(verifiedTable.getY() - client.player.getBlockY()),
                        carried, ownsPlacedTable(verifiedTable), permitted);
    }

    StepTickResult ensureCraftingTable(
            long tick,
            int stepInitialItemCount,
            NativeBaritoneNavigator nativeNav,
            FailureCooldownMap<BlockPos> blockCooldowns,
            Set<BlockPos> travelledFloors,
            List<BlockPos> reverseWaypoints,
            Runnable clearOriginAnchor,
            Function<BlockPos, List<Point>> approachCellsFor,
            Function<BlockPos, BlockHitResult> liveHit,
            Predicate<BlockPos> startWaypointLeg,
            Predicate<BlockPos> tryAscendTowardTable) {
        if (pendingPlacement != null || (nativeNav.isActive()
                && "GOAL_FIND_WORKSTATION_SITE".equals(nativeNav.activeLeg().purpose()))) {
            return tickEnsureWorkstation(Blocks.CRAFTING_TABLE, RecipeCatalog.CRAFTING_TABLE, tick,
                    stepInitialItemCount, nativeNav, blockCooldowns, travelledFloors,
                    reverseWaypoints, clearOriginAnchor, startWaypointLeg);
        }
        if (!isWorkstation(tablePos, Blocks.CRAFTING_TABLE)) {
            if (nativeNav.isActive()) nativeNav.cancelSafe("CRAFTING_TABLE_GONE");
            returningToVerifiedTable = false;
            tablePos = findNearbyCraftingTable(liveHit);
            if (tablePos == null && canRevisitVerifiedTable()) {
                tablePos = verifiedTable;
                log.info("MCAICORE workstation_revisit verified={} player={}", tablePos, client.player.blockPosition());
            }
            if (tablePos == null) tablePos = observedTable();
        }
        if (tablePos == null) {
            return tickEnsureWorkstation(Blocks.CRAFTING_TABLE, RecipeCatalog.CRAFTING_TABLE, tick,
                    stepInitialItemCount, nativeNav, blockCooldowns, travelledFloors,
                    reverseWaypoints, clearOriginAnchor, startWaypointLeg);
        }
        if (!nativeNav.isActive() && liveHit.apply(tablePos) != null) {
            verifiedTable = tablePos;
            returningToVerifiedTable = false;
            return StepTickResult.COMPLETED;
        }
        // Pre-screen ONLY sealed target pockets before spending Baritone timeout ticks.
        // Never ban a crafting table on PROVEN_TRAPPED_PLAYER_POCKET: if the player is in a dug pit/ravine
        // below the table, ascend out of the pocket instead of discarding the table!
        if (!nativeNav.isActive() && client.player != null) {
            List<Point> candidateCells = approachCellsFor.apply(tablePos);
            // interactionGoals applies the step-local radius before the graph
            // search. Use the existing verified return scope once, just as on
            // GOAL_OUTSIDE_TRAVEL_BOUNDS. An empty list is not proof of a wall.
            if (candidateCells.isEmpty() && !returningToVerifiedTable && tablePos.equals(verifiedTable)
                    && world.recordedHome() != null && ownsPlacedTable(tablePos)
                    && canRevisitVerifiedTable()) {
                returningToVerifiedTable = true;
                candidateCells = approachCellsFor.apply(tablePos);
                log.info("MCAICORE workstation_return_probe table={} goals={}", tablePos, candidateCells.size());
                if (candidateCells.isEmpty()) returningToVerifiedTable = false;
            }
            var reach = LocalReachabilityFilter.classify(client, client.player.blockPosition(), candidateCells,
                    false,
                    p -> ExecutionBounds.contains(world.recordedHome(), p),
                    protection::isProtectedForTravel);
            if (reach == LocalReachabilityFilter.Verdict.PROVEN_SEALED_TARGET_POCKET) {
                log.info("MCAICORE crafting_table_no_approach pos={} verdict={}", tablePos,
                        candidateCells.isEmpty() ? "NO_VALID_STANCE" : reach);
                returningToVerifiedTable = false;
                unreachableTables.add(tablePos);
                tablePos = null;
                return StepTickResult.RUNNING;
            }
            if (reach == LocalReachabilityFilter.Verdict.PROVEN_TRAPPED_PLAYER_POCKET
                    && tablePos.getY() > client.player.getBlockY() + 1 && world.hasUsablePickaxe()
                    && tryAscendTowardTable != null && tryAscendTowardTable.test(tablePos)) {
                log.info("MCAICORE crafting_table_pocket_escape pos={} player={}",
                        tablePos, client.player.blockPosition());
                return StepTickResult.RUNNING;
            }
        }
        var approach = approachWorkstation(tablePos, tick, nativeNav, approachCellsFor, liveHit);
        if (approach.outcome() != StepOutcome.FAILED) return approach;

        String fail = nativeNav.lastFailure();
        log.info("MCAICORE crafting_table_unreachable pos={} home={} homeScope={} reason={}",
                tablePos, world.recordedHome(), returningToVerifiedTable, fail);
        if (("DRIFTED_DURING_SETTLE".equals(fail) || "STOPPED_WITHOUT_VERIFIED_ARRIVAL".equals(fail))
                && transientTableFailures.merge(tablePos, 1, Integer::sum) < 3) {
            return StepTickResult.RUNNING;
        }
        if (("CALC_FAILED".equals(fail) || "STALLED".equals(fail))
                && client.player != null && tablePos.getY() > client.player.getBlockY() + 1
                && world.hasUsablePickaxe()
                && tryAscendTowardTable != null && tryAscendTowardTable.test(tablePos)) {
            log.info("MCAICORE crafting_table_ascend_escape pos={} player={}",
                    tablePos, client.player.blockPosition());
            return StepTickResult.RUNNING;
        }
        if (!returningToVerifiedTable && tablePos.equals(verifiedTable) && world.recordedHome() != null
                && ("PATH_OUTSIDE_TRAVEL_BOUNDS".equals(fail) || "GOAL_OUTSIDE_TRAVEL_BOUNDS".equals(fail))) {
            returningToVerifiedTable = true;
            return StepTickResult.RUNNING;
        }
        returningToVerifiedTable = false;
        unreachableTables.add(tablePos);
        tablePos = null;
        return StepTickResult.RUNNING;
    }

    StepTickResult tickEnsureWorkstation(
            Block block,
            String itemId,
            long tick,
            int stepInitialItemCount,
            NativeBaritoneNavigator nativeNav,
            FailureCooldownMap<BlockPos> blockCooldowns,
            Set<BlockPos> travelledFloors,
            List<BlockPos> reverseWaypoints,
            Runnable clearOriginAnchor,
            Predicate<BlockPos> startWaypointLeg) {
        if (nativeNav.isActive() && nativeNav.tick(tick) == NativeBaritoneNavigator.Result.MOVING) {
            return StepTickResult.RUNNING;
        }
        BlockPos existing = block == Blocks.CRAFTING_TABLE ? null : findNearbyFurnace();
        if (pendingPlacement != null) {
            if (tick - placementSentTick < 4) return StepTickResult.RUNNING;
            if (isWorkstation(pendingPlacement, block)) {
                if (block == Blocks.FURNACE && world.inventoryCount(itemId) >= stepInitialItemCount) {
                    if (tick - placementSentTick < 30) return StepTickResult.RUNNING;
                    return StepTickResult.failed("FURNACE_PLACEMENT_UNCONFIRMED");
                }
                existing = pendingPlacement;
                protection.rememberBotStation(pendingPlacement);
                if (block == Blocks.CRAFTING_TABLE) {
                    botPlacedTables.add(pendingPlacement.immutable());
                }
            } else {
                blockCooldowns.recordFailure(pendingPlacement, tick);
            }
            pendingPlacement = null;
        }
        if (isWorkstation(existing, block)) {
            if (block == Blocks.CRAFTING_TABLE) {
                tablePos = existing;
                verifiedTable = existing;
            } else {
                furnacePos = existing;
            }
            if (knowledge != null) {
                String dimension = client.level.dimension().identifier().toString();
                if (block == Blocks.CRAFTING_TABLE) knowledge.rememberCraftingTable(dimension, existing);
                else knowledge.rememberFurnace(dimension, existing);
                knowledge.saveIfDirty();
            }
            return StepTickResult.COMPLETED;
        }
        if (world.inventoryCount(itemId) < 1) {
            return StepTickResult.replan("MISSING_WORKSTATION_ITEM:" + itemId);
        }
        if (client.player.containerMenu != client.player.inventoryMenu) return StepTickResult.RUNNING;
        BlockPos placePos = findSafePlacementCell(tick, blockCooldowns, travelledFloors);
        if (placePos == null) {
            if (openAlcove.test(tick)) return StepTickResult.RUNNING;
            clearOriginAnchor.run();
            BlockPos player = client.player.blockPosition();
            // The trail can be empty, sparse, or on the other side of a one-way drop.
            // Reserve at least two of the existing four attempts for retracing.
            if (nativeNav.fatalFailure() != null) return StepTickResult.failed(nativeNav.fatalFailure());
            if (triedPlacementWaypoints.size() < 2 && client.player.onGround() && !world.hasHostileThreat()) {
                BlockPos stance = localWorksite(player, tick, blockCooldowns, travelledFloors);
                if (stance != null && triedPlacementWaypoints.add(stance)) {
                    Flight.event("WorksiteProposed", "workstation", "item", itemId, "stance", stance);
                    if (startWaypointLeg.test(stance)) return StepTickResult.RUNNING;
                    if (nativeNav.fatalFailure() != null) return StepTickResult.failed(nativeNav.fatalFailure());
                }
            }
            for (BlockPos waypoint : reverseWaypoints) {
                if (triedPlacementWaypoints.size() >= 4) break;
                if (waypoint.distSqr(player) <= 4 || !triedPlacementWaypoints.add(waypoint)) continue;
                if (startWaypointLeg.test(waypoint)) return StepTickResult.RUNNING;
            }
            return StepTickResult.failed("NO_SAFE_PLACEMENT_CELL:" + itemId);
        }
        if (++placeAttempts > 6) {
            return StepTickResult.failed("WORKSTATION_PLACE_FAILED:" + itemId);
        }
        crafting.placeWorkstation(block, placementHit(placePos));
        pendingPlacement = placePos;
        placementSentTick = tick;
        Flight.event("PlacementAttempt", "workstation", "item", itemId, "pos", placePos);
        return StepTickResult.RUNNING;
    }

    StepTickResult approachWorkstation(
            BlockPos pos,
            long tick,
            NativeBaritoneNavigator nativeNav,
            Function<BlockPos, List<Point>> approachCellsFor,
            Function<BlockPos, BlockHitResult> liveHit) {
        if (nativeNav.isActive()) {
            if (nativeNav.tick(tick) != NativeBaritoneNavigator.Result.FAILED) return StepTickResult.RUNNING;
            return StepTickResult.failed("WORKSTATION_UNREACHABLE:" + nativeNav.lastFailure());
        }
        var goals = approachCellsFor.apply(pos);
        if (nativeNav.startLeg("GOAL_WORKSTATION", goals,
                cell -> goals.contains(cell) && liveHit.apply(pos) != null,
                tick, C4SegmentedRoute.PLANNING_TIMEOUT)) return StepTickResult.RUNNING;
        return StepTickResult.failed("WORKSTATION_UNREACHABLE:" + nativeNav.lastFailure());
    }

    private BlockPos localWorksite(BlockPos player, long tick, FailureCooldownMap<BlockPos> cooldowns,
                                    Set<BlockPos> travelledFloors) {
        BlockPos home = world.recordedHome();
        boolean protect = configSupplier.get().protectStructures();
        Predicate<BlockPos> clear = p -> isLoaded(p) && ExecutionBounds.contains(home, p)
                && PickupTerrain.dryClear(client, toPoint(p)) && !protection.isProtectedForTravel(p);
        return PickupTerrain.nearestStance(player, 4, 32,
                p -> clear.test(p) && clear.test(p.above()) && PickupTerrain.dryStandable(client, toPoint(p)),
                clear, stance -> {
                    if (stance.equals(player) || triedPlacementWaypoints.contains(stance)) return false;
                    Vec3 eye = Vec3.atBottomCenterOf(stance).add(0, client.player.getEyeHeight(), 0);
                    for (Direction side : Direction.Plane.HORIZONTAL) {
                        BlockPos site = stance.relative(side);
                        if (site.equals(player) || site.equals(home) || !clear.test(site)
                                || cooldowns.isOnCooldown(site, tick) || travelledFloors.contains(site.below())
                                || !client.level.getBlockState(site).isAir()) continue;
                        BlockState floor = client.level.getBlockState(site.below());
                        if (!floor.isFaceSturdy(client.level, site.below(), Direction.UP)
                                || PickupTerrain.hazard(floor) || floor.hasBlockEntity()
                                || floor.getMenuProvider(client.level, site.below()) != null
                                || placementHit(site, eye) == null) continue;
                        if (!protection.previewHarvestTarget(site, protect).protectedCell()) return true;
                    }
                    return false;
                });
    }

    static boolean blocksPassage(BlockPos site, Set<BlockPos> floors, Predicate<BlockPos> open) {
        if (!floors.contains(site.below()) && !floors.contains(site.below(2))) return false;
        // A travelled cell needs a walkable bypass on at least one side.
        for (Direction side : Direction.Plane.HORIZONTAL) {
            var next = site.relative(side);
            var turn = side.getClockWise();
            if (open.test(next) && open.test(next.relative(turn)) && open.test(next.relative(turn.getOpposite())))
                return false;
        }
        return true;
    }

    BlockPos findSafePlacementCell(
            long currentTick,
            FailureCooldownMap<BlockPos> blockCooldowns,
            Set<BlockPos> travelledFloors) {
        BlockPos origin = client.player.blockPosition();
        boolean protect = configSupplier.get().protectStructures();
        // Prefer untravelled floors. Never seal a narrow return corridor on fallback.
        for (int pass = 0; pass < 2; pass++) {
            for (int r = 1; r <= 3; r++) {
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (dx == 0 && dz == 0) continue;
                        for (int dy = 0; dy >= -1; dy--) {
                            BlockPos cell = origin.offset(dx, dy, dz);
                            if (cell.equals(world.recordedHome()) || blockCooldowns.isOnCooldown(cell, currentTick)
                                    || (pass == 0 && (travelledFloors.contains(cell.below())
                                        || travelledFloors.contains(cell.below(2))))
                                    || !isLoaded(cell) || !isLoaded(cell.below())) continue;
                            if (!client.level.getBlockState(cell).canBeReplaced()) continue;
                            BlockState floor = client.level.getBlockState(cell.below());
                            if (!floor.isFaceSturdy(client.level, cell.below(), Direction.UP)) continue;
                            if (floor.hasBlockEntity() || floor.is(Blocks.CRAFTING_TABLE)
                                    || floor.getMenuProvider(client.level, cell.below()) != null) continue;
                            if (!ExecutionBounds.contains(world.recordedHome(), cell)
                                    || protection.inspectHarvestTarget(cell, protect).protectedCell()) continue;
                            if (client.player.getBoundingBox().intersects(new AABB(cell))) continue;
                            if (placementHit(cell) == null || protection.inspectHarvestTarget(cell.below(), protect).protectedCell()
                                    || (pass == 1 && blocksPassage(cell, travelledFloors,
                                        q -> isLoaded(q) && ExecutionBounds.contains(world.recordedHome(), q)
                                                && !protection.isProtectedForTravel(q)
                                                && PickupTerrain.dryStandable(client, toPoint(q))))) continue;
                            return cell.immutable();
                        }
                    }
                }
            }
        }
        return null;
    }

    BlockHitResult placementHit(BlockPos cell) {
        return placementHit(cell, client.player.getEyePosition());
    }

    private BlockHitResult placementHit(BlockPos cell, Vec3 eye) {
        BlockPos floor = cell.below();
        Vec3 top = Vec3.atBottomCenterOf(cell).add(0, -0.01, 0);
        double reach = client.player.blockInteractionRange() - 0.25;
        if (eye.distanceToSqr(top) > reach * reach) return null;
        var hit = client.level.clip(new ClipContext(eye, top, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, client.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(floor)
                && hit.getDirection() == Direction.UP ? hit : null;
    }

    StepTickResult tickSmelt(
            PlanStep step,
            long tick,
            boolean craftBegun,
            Runnable markCraftBegun,
            Supplier<CoreEngine.Token> tokenSupplier,
            ClientSmeltingExecutor smelting,
            NativeBaritoneNavigator nativeNav,
            Function<BlockPos, List<Point>> approachCellsFor,
            Function<BlockPos, BlockHitResult> liveHit) {
        if (tokenSupplier.get() == null) return StepTickResult.failed("FURNACE_LEASE_REVOKED");
        if (!craftBegun && !smelting.suspended() && !isWorkstation(furnacePos, Blocks.FURNACE)) {
            furnacePos = findNearbyFurnace();
        }
        if (!isWorkstation(furnacePos, Blocks.FURNACE) || !protection.ownsFurnace(furnacePos)) {
            return StepTickResult.replan("OWN_FURNACE_MISSING");
        }
        if (!ExecutionBounds.contains(world.recordedHome(), furnacePos)
                || (knowledge != null && knowledge.isInsideProtectedZone(
                        client.level.dimension().identifier().toString(), furnacePos))) {
            return StepTickResult.failed("FURNACE_PROTECTED_OR_OUT_OF_BOUNDS");
        }
        if (!craftBegun) {
            var hit = liveHit.apply(furnacePos);
            if (nativeNav.isActive() || hit == null) {
                return approachWorkstation(furnacePos, tick, nativeNav, approachCellsFor, liveHit);
            }
            if (!smelting.begin(step.recipe(), step.targetAmount(), hit, tick)) {
                return StepTickResult.RUNNING;
            }
            markCraftBegun.run();
        }
        return smelting.tick(tick);
    }

    private boolean isLoaded(BlockPos pos) {
        return client.level != null && client.level.hasChunkAt(pos);
    }
}
