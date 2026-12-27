package dev.mcaicore.fabric;

import static dev.mcaicore.fabric.PickupTerrain.blockPos;
import static dev.mcaicore.fabric.PickupTerrain.horizontalDistanceSq;
import static dev.mcaicore.fabric.PickupTerrain.toPoint;

import dev.mcaicore.Flight;

import baritone.api.IBaritone;
import baritone.api.event.events.PathEvent;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import dev.mcaicore.C4SegmentedRoute;
import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.autonomy.ActionCostModel;
import dev.mcaicore.autonomy.ActionCostModel.FailureCooldownMap;
import dev.mcaicore.autonomy.DecisionDiagnostics;
import dev.mcaicore.autonomy.DecisionDiagnostics.CandidateEval;
import dev.mcaicore.autonomy.DecisionDiagnostics.CostBreakdown;
import dev.mcaicore.autonomy.DecisionDiagnostics.IdleReason;
import dev.mcaicore.autonomy.FoodPolicy;
import dev.mcaicore.autonomy.ItemRecipe;
import dev.mcaicore.autonomy.RecipeCatalog;
import dev.mcaicore.autonomy.UniversalGoalMission.StepOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.chicken.Chicken;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.animal.rabbit.Rabbit;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Reusable client-side autonomous food acquisition & replenishment actuator,
 * ported from AltoClef {@code CollectFoodTask} and integrated with AI Core's
 * {@link NativeBaritoneNavigator}, {@link ClientWorldProtection},
 * {@link ClientCraftingExecutor}, and {@link ClientSmeltingExecutor}.
 */
final class FoodSurvivalExecutor {
    private static final int SEARCH_RADIUS = 32;
    private static final int STATION_SCAN_RADIUS = 16;
    private static final int MAX_EXPLORE_LEGS = 8;
    private static final int MAX_HOME_DISTANCE = ExecutionBounds.RADIUS;

    private static final Set<String> FOOD_DROP_ITEMS = Set.of(
            "minecraft:enchanted_golden_apple",
            "minecraft:golden_apple",
            "minecraft:golden_carrot",
            "minecraft:bread",
            "minecraft:baked_potato",
            "minecraft:cooked_beef",
            "minecraft:cooked_porkchop",
            "minecraft:cooked_mutton",
            "minecraft:cooked_chicken",
            "minecraft:cooked_rabbit",
            "minecraft:cooked_salmon",
            "minecraft:cooked_cod",
            "minecraft:beef",
            "minecraft:porkchop",
            "minecraft:mutton",
            "minecraft:chicken",
            "minecraft:rabbit",
            "minecraft:salmon",
            "minecraft:cod",
            "minecraft:apple",
            "minecraft:carrot",
            "minecraft:potato",
            "minecraft:beetroot",
            "minecraft:sweet_berries",
            "minecraft:melon_slice",
            "minecraft:wheat",
            "minecraft:hay_block");

    private static final List<String> COOKING_FUELS = List.of(
            "minecraft:coal",
            "minecraft:charcoal",
            "minecraft:oak_planks",
            "minecraft:spruce_planks",
            "minecraft:birch_planks",
            "minecraft:jungle_planks",
            "minecraft:acacia_planks",
            "minecraft:dark_oak_planks",
            "minecraft:cherry_planks",
            "minecraft:mangrove_planks",
            "minecraft:oak_log",
            "minecraft:spruce_log",
            "minecraft:birch_log");

    private final Minecraft client;
    private final IBaritone baritone;
    private final FabricWorldPort world;
    private final ClientWorldProtection protection;
    private final WorldKnowledgeStore knowledge;
    private final ClientCraftingExecutor crafting;
    private final ClientSmeltingExecutor smelting;
    private final Supplier<CoreEngine.Token> tokenSupplier;
    private final Supplier<AiCoreConfig> configSupplier;
    private final NativeBaritoneNavigator nativeNav;
    private final Logger log;

    private BlockPos startAnchor;
    private boolean craftingActive;
    private boolean smeltingActive;
    private int foodDeficit;
    private int furnacesBeforePlacement;
    private Block pendingStationBlock;
    private BlockPos pendingPlacement;
    private long placementSentTick;
    private BlockPos stationApproachTarget;
    private Block stationApproachKind;

    private UUID targetDropId;
    private long dropPickupDeadline;
    private long landingUntil;
    private Vec3 dropDestination;
    private BlockPos targetBlock;
    private record Prey(LivingEntity entity, UUID uuid) {}
    private Prey targetPrey;
    private int blockedPicks;
    private boolean breaking;
    private long breakStartedTick;
    private long dropWaitUntil;
    private long cookCooldownUntil;
    private long lastActiveTick = -1000;
    private boolean explorationLegActive;
    private long nextFoodProbe;
    private int explorationAttempts;
    private String hudActivity = "Searching";
    private String hudTarget = "food";

    private final FailureCooldownMap<UUID> dropCooldowns = new FailureCooldownMap<>();
    private final Map<UUID, Integer> dropPathFailures = new HashMap<>();
    private final Map<UUID, Integer> dropRetargets = new HashMap<>();
    private final FailureCooldownMap<BlockPos> blockCooldowns = new FailureCooldownMap<>();
    private final FailureCooldownMap<UUID> entityCooldowns = new FailureCooldownMap<>();
    private final Set<BlockPos> unreachableStations = new HashSet<>();
    private final Set<ChunkPos> exploredChunks = new HashSet<>();
    private final DecisionDiagnostics.IdleTracker idleTracker = new DecisionDiagnostics.IdleTracker("food");
    private long nextPreyRerankTick;
    private long currentTick;

    FoodSurvivalExecutor(Minecraft client, IBaritone baritone, FabricBaritonePort baritonePort,
                         FabricWorldPort world, ClientWorldProtection protection,
                         WorldKnowledgeStore knowledge, Supplier<CoreEngine.Token> tokenSupplier,
                         Supplier<AiCoreConfig> configSupplier, Logger log) {
        this.client = Objects.requireNonNull(client, "client");
        this.baritone = Objects.requireNonNull(baritone, "baritone");
        this.world = Objects.requireNonNull(world, "world");
        this.protection = Objects.requireNonNull(protection, "protection");
        this.knowledge = knowledge;
        this.crafting = new ClientCraftingExecutor(client, log);
        this.smelting = new ClientSmeltingExecutor(client, crafting, log);
        this.tokenSupplier = Objects.requireNonNull(tokenSupplier, "tokenSupplier");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.log = Objects.requireNonNull(log, "log");
        this.nativeNav = new NativeBaritoneNavigator(
                baritonePort,
                new FoodNavWorldAccess(),
                tokenSupplier,
                this::stopBreaking,
                log);
    }

    void onPathEvent(PathEvent event) {
        if (nativeNav.isActive()) nativeNav.onPathEvent(event);
    }

    boolean isNativeNavActive() {
        return nativeNav.isActive();
    }

    boolean keepingBreak() {
        return breaking;
    }

    String activityLabel() {
        return hudActivity;
    }

    String targetLabel() {
        return hudTarget;
    }

    boolean ownsWorkstationScreen() {
        return crafting.ownsScreen() || smelting.ownsScreen();
    }

    void releaseWorkstationScreenToPlayer() {
        crafting.releaseMenuToPlayer();
        smelting.releaseMenuToPlayer();
    }

    void preemptNativeNavigation(String reason) {
        if (nativeNav.isActive()) nativeNav.cancelHard(reason);
    }

    private long returnDeadline;
    private boolean localSupplyOnly;
    void localSupplyOnly(boolean local) { localSupplyOnly = local; }

    /** At an idle step boundary, avoid taking a FOOD lease for an empty search. */
    boolean hasLocalSupply(long tick, int target) {
        if (client.player == null || client.level == null || world.recordedHome() == null) return false;
        currentTick = tick;
        boolean previous = localSupplyOnly;
        var previousAnchor = startAnchor;
        startAnchor = client.player.blockPosition().immutable();
        localSupplyOnly = true;
        try {
            boolean available = FoodPolicy.calculateFoodPotential(world.collectPlayerFoodCandidates(), world.inventorySnapshot()) >= target
                    || findBestFoodDrop() != null || findBestFoodMob() != null || scanFoodBlocks().any();
            log.info("MCAICORE departure_supply target={} available={} margin={}", target, available, supplyMargin());
            return available;
        } finally {
            localSupplyOnly = previous;
            startAnchor = previousAnchor;
        }
    }
    private int partialFloor = Integer.MAX_VALUE;
    void partialReserveFloor(int minimum) { partialFloor = minimum; }

    StepTickResult returnHome(long tick) {
        BlockPos home = world.recordedHome();
        if (home == null || client.player == null || !world.hasVerifiedHome()
                || !ExecutionBounds.contains(home, client.player.blockPosition()))
            return StepTickResult.failed("FOOD_HOME_UNAVAILABLE");
        if (returnDeadline == 0) returnDeadline = tick + 600;
        if (tick >= returnDeadline) return StepTickResult.failed("FOOD_HOME_TIMEOUT");
        hudActivity = "Returning";
        hudTarget = "food";
        if (!nativeNav.isActive() && home.equals(client.player.blockPosition()) && client.player.onGround()) return StepTickResult.COMPLETED;
        Point goal = toPoint(home);
        if (nativeNav.isActive()) {
            if (nativeNav.tick(tick) == NativeBaritoneNavigator.Result.FAILED)
                return StepTickResult.failed(nativeNav.lastFailure());
        } else if (!nativeNav.startLeg("FOOD_RETURN_HOME", List.of(goal), goal::equals, tick, 100)) {
            return StepTickResult.failed(nativeNav.lastFailure());
        }
        return StepTickResult.RUNNING;
    }

    static int resumedSearchAttempts(int attempts, boolean recent) {
        // Keep rejected chunks, but allow a fresh direction on the next lease.
        // The enclosing mission still owns the cumulative suspension deadline.
        if (!recent) return 0;
        return attempts >= MAX_EXPLORE_LEGS ? MAX_EXPLORE_LEGS - 2 : attempts;
    }

    void begin(long tick) {
        returnDeadline = 0;
        nativeNav.resetFailures();
        boolean recentResume = lastActiveTick > 0 && tick - lastActiveTick <= 200;
        stop();
        startAnchor = client.player != null ? client.player.blockPosition().immutable() : null;
        explorationAttempts = resumedSearchAttempts(explorationAttempts, recentResume);
        if (!recentResume) {
            exploredChunks.clear();
            blockCooldowns.clear();
            dropCooldowns.clear();
            dropPathFailures.clear();
            dropRetargets.clear();
            // The UUID cooldown has its own expiry and distance release. A new
            // local lease is not new evidence that a failed path is reachable.
            if (!localSupplyOnly) entityCooldowns.clear();
            unreachableStations.clear();
            cookCooldownUntil = 0;
        }
        hudActivity = "Searching";
        hudTarget = "food";
        log.info("MCAICORE food_acquisition_begin anchor={} resume={}",
                world.recordedHome() != null ? world.recordedHome().toShortString() : startAnchor == null ? "none" : startAnchor.toShortString(), recentResume);
    }

    void pause() {
        try {
            if (nativeNav.isActive()) nativeNav.cancelHard("FOOD_PAUSED");
        } finally {
            stopBreaking();
            if (crafting.ownsScreen()) {
                crafting.stop();
                craftingActive = false;
            }
            if (smelting.pause()) smeltingActive = false;
        }
    }

    void stop() {
        try {
            pause();
        } finally {
            crafting.stop();
            smelting.stop();
            craftingActive = false;
            smeltingActive = false;
            pendingStationBlock = null;
            pendingPlacement = null;
            stationApproachTarget = null;
            stationApproachKind = null;
            targetDropId = null;
            targetBlock = null;
            targetPrey = null;
            explorationLegActive = false;
            nextFoodProbe = 0;
            nextPreyRerankTick = 0;
            dropWaitUntil = 0;
            idleTracker.flush(currentTick);
        }
    }

    StepTickResult tick(long tick, int targetFoodUnits) {
        if (!client.isSameThread()) throw new IllegalStateException("Food acquisition requires the client thread");
        if (client.player == null || client.level == null || client.gameMode == null) {
            return StepTickResult.failed("CLIENT_NOT_READY");
        }
        BlockPos anchor = world.recordedHome() != null ? world.recordedHome() : startAnchor;
        if (!ExecutionBounds.contains(anchor, client.player.blockPosition())) {
            return StepTickResult.failed(ExecutionBounds.reject("PLAYER_OUTSIDE_HOME_RADIUS", anchor, client.player.blockPosition()));
        }
        if (nativeNav.fatalFailure() != null) return StepTickResult.failed(nativeNav.fatalFailure());
        lastActiveTick = tick;
        currentTick = tick;
        var candidates = world.collectPlayerFoodCandidates();
        int cleanScore = FoodPolicy.calculateCleanFoodScore(candidates);
        foodDeficit = Math.max(0, targetFoodUnits - cleanScore);
        if (cleanScore >= targetFoodUnits) {
            return StepTickResult.COMPLETED;
        }

        // 1. Continue active crafting / smelting / workstation placement.
        if (craftingActive) {
            hudActivity = "Crafting";
            hudTarget = "bread";
            StepTickResult res = crafting.tickCraft(tick);
            if (res.outcome() == StepOutcome.RUNNING) return StepTickResult.RUNNING;
            crafting.stop();
            craftingActive = false;
            if (res.outcome() != StepOutcome.STEP_COMPLETED && stationApproachTarget != null) {
                unreachableStations.add(stationApproachTarget);
                stationApproachTarget = null;
            }
            return StepTickResult.RUNNING;
        }
        if (smeltingActive) {
            hudActivity = "Cooking";
            hudTarget = "food";
            StepTickResult res = smelting.tick(tick);
            if (res.outcome() == StepOutcome.RUNNING) return StepTickResult.RUNNING;
            smelting.stop();
            smeltingActive = false;
            if (res.outcome() != StepOutcome.STEP_COMPLETED) {
                if (stationApproachTarget != null) unreachableStations.add(stationApproachTarget);
                cookCooldownUntil = tick + 120;
            }
            stationApproachTarget = null;
            return StepTickResult.RUNNING;
        }
        if (pendingPlacement != null) {
            if (tick - placementSentTick < 4) {
                idleTracker.idle(tick, IdleReason.HANDOFF_YIELD, "station_place");
                return StepTickResult.RUNNING;
            }
            idleTracker.active(tick);
            if (!isWorkstation(pendingPlacement, pendingStationBlock)) {
                blockCooldowns.recordFailure(pendingPlacement, tick);
            } else {
                if (pendingStationBlock == Blocks.FURNACE && world.inventoryCount(RecipeCatalog.FURNACE) >= furnacesBeforePlacement) {
                    if (tick - placementSentTick < 30) return StepTickResult.RUNNING;
                    return StepTickResult.failed("FURNACE_PLACEMENT_UNCONFIRMED");
                }
                protection.rememberBotStation(pendingPlacement);
                if (knowledge != null) {
                    String dim = client.level.dimension().identifier().toString();
                    if (pendingStationBlock == Blocks.CRAFTING_TABLE) knowledge.rememberCraftingTable(dim, pendingPlacement);
                    else if (pendingStationBlock == Blocks.FURNACE) knowledge.rememberFurnace(dim, pendingPlacement);
                    knowledge.saveIfDirty();
                }
            }
            pendingPlacement = null;
            pendingStationBlock = null;
            return StepTickResult.RUNNING;
        }
        if (stationApproachTarget != null) {
            hudActivity = "Moving";
            hudTarget = stationApproachKind == Blocks.FURNACE ? "furnace" : "crafting_table";
            return continueStationAction(tick);
        }

        FoodBlocks blocks = null;
        // 2. Continue active exploration leg unless a nearby food target appeared.
        if (explorationLegActive && nativeNav.isActive()) {
            hudActivity = "Exploring";
            hudTarget = "food";
            if (tick >= nextFoodProbe) {
                nextFoodProbe = tick + 10;
                blocks = scanFoodBlocks();
            }
            if (blocks != null && (blocks.any() || findBestFoodDrop() != null || findBestFoodMob() != null)) {
                nativeNav.cancelHard("FOOD_SPOTTED");
                explorationLegActive = false;
            } else {
                var navRes = nativeNav.tick(tick);
                if (navRes == NativeBaritoneNavigator.Result.MOVING) return StepTickResult.RUNNING;
                explorationLegActive = false;
                if (navRes == NativeBaritoneNavigator.Result.REACHED) {
                    entityCooldowns.clear();
                    dropCooldowns.clear();
                    dropPathFailures.clear();
                    dropRetargets.clear();
                }
                return StepTickResult.RUNNING;
            }
        }

        // Keep the current acquisition action until it succeeds or its target becomes invalid.
        if (targetDropId != null) {
            ItemEntity drop = findBestFoodDrop();
            if (drop != null && targetDropId.equals(drop.getUUID())) return collectDrop(drop, tick);
            if (nativeNav.isActive()) nativeNav.cancelSafe("FOOD_DROP_GONE");
            targetDropId = null;
        }
        if (targetBlock != null) {
            BlockPos pos = targetBlock;
            if (validFoodBlock(pos)) {
                if (isHarvestableBerryBush(pos)) return forage(pos, tick);
                return harvest(pos, tick);
            }
            stopBreaking();
            if (nativeNav.isActive()) nativeNav.cancelSafe("FOOD_BLOCK_INVALID");
            if (isLoaded(pos) && client.level.getBlockState(pos).isAir()) dropWaitUntil = tick + 12;
            targetBlock = null;
        }
        if (targetPrey != null) {
            LivingEntity prey = currentPrey();
            if (prey != null) return hunt(prey, tick);
            boolean preyDied = !targetPrey.entity().isAlive() || targetPrey.entity().isDeadOrDying();
            if (nativeNav.isActive()) nativeNav.cancelSafe("FOOD_PREY_GONE");
            targetPrey = null;
            if (preyDied) dropWaitUntil = tick + 15;
        }

        // 3. AltoClef CollectFoodTask Step A: convert existing raw supplies (hay -> wheat -> bread, or cook meat).
        Map<String, Integer> inv = world.inventorySnapshot();
        int potential = FoodPolicy.calculateFoodPotential(candidates, inv);
        if (potential >= targetFoodUnits || inv.getOrDefault("minecraft:hay_block", 0) >= 1
                || inv.getOrDefault("minecraft:wheat", 0) >= 3) {
            StepTickResult conversion = tryConvertRawFood(inv, tick);
            Flight.plan("food.conversion", "found", conversion != null, "potential", potential, "target", targetFoodUnits);
            if (conversion != null) return conversion;
        }

        // 4. AltoClef CollectFoodTask Step B1: pick up dropped food items on the ground.
        ItemEntity drop = findBestFoodDrop();
        Flight.plan("food.drop", "found", drop != null, "potential", potential, "target", targetFoodUnits);
        if (drop != null) return collectDrop(drop, tick);
        if (tick < dropWaitUntil) {
            hudActivity = "Looting";
            hudTarget = "drops";
            idleTracker.idle(tick, IdleReason.PICKUP_SPAWN_GRACE, "food_drop_wait");
            return StepTickResult.RUNNING;
        }
        idleTracker.active(tick);

        // 5. Step B2: harvest unprotected hay_block.
        if (blocks == null) blocks = scanFoodBlocks();
        BlockPos hay = blocks.hay();
        Flight.plan("food.hay", "found", hay != null, "potential", potential, "target", targetFoodUnits);
        if (hay != null) return harvest(hay, tick);

        // 6. Step B3: harvest unprotected mature crops (wheat, carrots, potatoes, beetroots).
        BlockPos crop = blocks.crop();
        Flight.plan("food.crop", "found", crop != null, "potential", potential, "target", targetFoodUnits);
        if (crop != null) return harvest(crop, tick);

        // 7. Step B4: hunt edible passive mobs (Cow, Pig, Sheep, Chicken, Rabbit).
        LivingEntity prey = findBestFoodMob();
        Flight.plan("food.prey", "found", prey != null, "potential", potential, "target", targetFoodUnits);
        if (prey != null) return hunt(prey, tick);

        // 8. Step B5: harvest bearing sweet_berry_bush (AGE >= 2).
        BlockPos berry = blocks.berry();
        Flight.plan("food.berry", "found", berry != null, "potential", potential, "target", targetFoodUnits);
        if (berry != null) return forage(berry, tick);

        // Once fed, carry a partial reserve back instead of leaving the area to top it up.
        if (world.recordedHome() != null && foodDeficit < targetFoodUnits
                && client.player.getFoodData().getFoodLevel() > configSupplier.get().autoEatFoodThreshold()
                && cleanScore >= partialFloor) return StepTickResult.COMPLETED;
        if (localSupplyOnly) return StepTickResult.failed("NO_LOCAL_DEPARTURE_FOOD");
        // 9. Step B6: explore nearby loaded chunks for food sources.
        hudActivity = "Exploring";
        hudTarget = "food";
        return exploreForFood(tick);
    }

    private record FoodBlocks(BlockPos hay, BlockPos crop, BlockPos berry) {
        boolean any() { return hay != null || crop != null || berry != null; }
    }

    // ------------------------------------------------------------------ conversions (hay/wheat/cook)

    private StepTickResult tryConvertRawFood(Map<String, Integer> inv, long tick) {
        if (client.gui.screen() != null || client.player.containerMenu != client.player.inventoryMenu) {
            return null;
        }
        if (inv.getOrDefault("minecraft:hay_block", 0) >= 1) {
            var recipes = RecipeCatalog.standard().recipesFor("minecraft:wheat");
            if (!recipes.isEmpty()) {
                stopBreaking();
                if (nativeNav.isActive()) nativeNav.cancelHard("CRAFT_WHEAT");
                crafting.beginCraft(recipes.getFirst(), 9, null, tick);
                craftingActive = true;
                return StepTickResult.RUNNING;
            }
        }
        int wheat = inv.getOrDefault("minecraft:wheat", 0);
        if (wheat >= 3) {
            BlockPos table = findNearbyWorkstation(Blocks.CRAFTING_TABLE);
            if (table != null) {
                return beginStationApproach(table, Blocks.CRAFTING_TABLE, tick);
            }
            if (inv.getOrDefault(RecipeCatalog.CRAFTING_TABLE, 0) >= 1) {
                return tryPlaceWorkstation(Blocks.CRAFTING_TABLE, tick);
            }
            String plankId = findCraftablePlanksForTable(inv);
            if (plankId != null) {
                var tableRecipes = RecipeCatalog.standard().recipesFor(RecipeCatalog.CRAFTING_TABLE);
                ItemRecipe matching = tableRecipes.stream()
                        .filter(r -> r.slots().contains(plankId))
                        .findFirst().orElse(null);
                if (matching != null) {
                    stopBreaking();
                    if (nativeNav.isActive()) nativeNav.cancelHard("CRAFT_TABLE_FOR_BREAD");
                    crafting.beginCraft(matching, 1, null, tick);
                    craftingActive = true;
                    return StepTickResult.RUNNING;
                }
            }
        }
        if (tick >= cookCooldownUntil) {
            String fuelId = findAvailableFuel(inv);
            if (fuelId != null) {
                BlockPos furnace = findNearbyWorkstation(Blocks.FURNACE);
                boolean hasFurnaceItem = inv.getOrDefault(RecipeCatalog.FURNACE, 0) >= 1;
                if (furnace != null || hasFurnaceItem) {
                    for (FoodPolicy.CookableFood cookable : FoodPolicy.COOKABLE_FOODS) {
                        if (inv.getOrDefault(cookable.rawItemId(), 0) > 0) {
                            if (furnace != null) {
                                return beginStationApproach(furnace, Blocks.FURNACE, tick);
                            }
                            return tryPlaceWorkstation(Blocks.FURNACE, tick);
                        }
                    }
                }
            }
        }
        return null;
    }

    private StepTickResult tryPlaceWorkstation(Block block, long tick) {
        BlockPos cell = findSafePlacementCell();
        if (cell == null) return null;
        BlockHitResult hit = placementHit(cell);
        if (hit == null) return null;
        stopBreaking();
        if (nativeNav.isActive()) nativeNav.cancelHard("PLACE_STATION");
        if (block == Blocks.FURNACE) furnacesBeforePlacement = world.inventoryCount(RecipeCatalog.FURNACE);
        crafting.placeWorkstation(block, hit);
        pendingStationBlock = block;
        pendingPlacement = cell;
        placementSentTick = tick;
        return StepTickResult.RUNNING;
    }

    private StepTickResult beginStationApproach(BlockPos pos, Block kind, long tick) {
        stopBreaking();
        stationApproachTarget = pos.immutable();
        stationApproachKind = kind;
        return continueStationAction(tick);
    }

    private StepTickResult continueStationAction(long tick) {
        if (!isWorkstation(stationApproachTarget, stationApproachKind)
                || (stationApproachKind == Blocks.FURNACE && !protection.ownsFurnace(stationApproachTarget))) {
            if (smelting.suspended()) return StepTickResult.failed("OWN_FURNACE_MISSING");
            stationApproachTarget = null;
            stationApproachKind = null;
            return StepTickResult.RUNNING;
        }
        if (nativeNav.isActive()) {
            var res = nativeNav.tick(tick);
            if (res == NativeBaritoneNavigator.Result.MOVING) return StepTickResult.RUNNING;
            if (res == NativeBaritoneNavigator.Result.FAILED) {
                if (smelting.suspended()) return StepTickResult.failed("FURNACE_UNREACHABLE");
                unreachableStations.add(stationApproachTarget);
                stationApproachTarget = null;
                stationApproachKind = null;
                return StepTickResult.RUNNING;
            }
        }
        BlockHitResult hit = liveHit(stationApproachTarget, 0.25);
        if (hit == null) {
            List<Point> goals = approachCellsFor(stationApproachTarget);
            if (goals.isEmpty() || !nativeNav.startLeg("FOOD_WORKSTATION", goals,
                    c -> goals.contains(c) && liveHit(stationApproachTarget, 0.25) != null,
                    tick, C4SegmentedRoute.PLANNING_TIMEOUT)) {
                if (smelting.suspended()) return StepTickResult.failed("FURNACE_UNREACHABLE");
                unreachableStations.add(stationApproachTarget);
                stationApproachTarget = null;
                stationApproachKind = null;
            }
            return StepTickResult.RUNNING;
        }
        Map<String, Integer> inv = world.inventorySnapshot();
        if (stationApproachKind == Blocks.CRAFTING_TABLE) {
            int breadCount = inv.getOrDefault("minecraft:wheat", 0) / 3;
            var recipes = RecipeCatalog.standard().recipesFor("minecraft:bread");
            if (breadCount > 0 && !recipes.isEmpty()) {
                crafting.beginCraft(recipes.getFirst(), breadCount, hit, tick);
                craftingActive = true;
            }
        } else if (stationApproachKind == Blocks.FURNACE) {
            if (smelting.suspended()) {
                smeltingActive = smelting.resume(hit, tick);
                return StepTickResult.RUNNING;
            }
            String fuelId = findAvailableFuel(inv);
            int fuelCount = fuelId == null ? 0 : inv.getOrDefault(fuelId, 0);
            if (fuelId != null && fuelCount > 0) {
                for (FoodPolicy.CookableFood cookable : FoodPolicy.COOKABLE_FOODS) {
                    int rawCount = inv.getOrDefault(cookable.rawItemId(), 0);
                    if (rawCount > 0) {
                        int rawNutrition = world.collectPlayerFoodCandidates().stream()
                                .filter(c -> c.clean() && cookable.rawItemId().equals(c.itemId()))
                                .mapToInt(FoodPolicy.FoodCandidate::nutrition).max().orElse(0);
                        int needed = Math.ceilDiv(foodDeficit, Math.max(1, cookable.cookedNutrition() - rawNutrition));
                        int capacity = Math.min(64, RecipeCatalog.smeltCapacity(fuelId, fuelCount));
                        int batch = Math.min(needed, Math.min(rawCount, capacity));
                        ItemRecipe smeltRecipe = ItemRecipe.smelting(
                                cookable.cookedItemId(), cookable.rawItemId(), fuelId);
                        if (smelting.begin(smeltRecipe, batch, hit, tick)) {
                            smeltingActive = true;
                        }
                        break;
                    }
                }
            }
        }
        if (!craftingActive && !smeltingActive) {
            stationApproachTarget = null;
            stationApproachKind = null;
        }
        return StepTickResult.RUNNING;
    }

    private static String findCraftablePlanksForTable(Map<String, Integer> inv) {
        for (var entry : inv.entrySet()) {
            if (entry.getKey().endsWith("_planks") && entry.getValue() >= 4) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static String findAvailableFuel(Map<String, Integer> inv) {
        for (String fuel : COOKING_FUELS) {
            if (inv.getOrDefault(fuel, 0) > 0) return fuel;
        }
        return null;
    }

    // ------------------------------------------------------------------ dropped food

    private ItemEntity findBestFoodDrop() {
        var area = client.player.getBoundingBox().inflate(supplyRadius(), 12, supplyRadius());
        return client.level.getEntitiesOfClass(ItemEntity.class, area, e -> {
                    if (!e.isAlive() || e.isRemoved() || dropCooldowns.isOnCooldown(e.getUUID(), currentTick, e.getX(),e.getY(),e.getZ(),3.0)) return false;
                    if (!isLoaded(e.blockPosition()) || !withinFoodBounds(e.blockPosition())) return false;
                    String id = ClientCraftingExecutor.itemIdOf(e.getItem());
                    return FOOD_DROP_ITEMS.contains(id) && (!"minecraft:chicken".equals(id) || canUseChicken());
                })
                .stream()
                .min(Comparator.<ItemEntity>comparingInt(e -> e.getUUID().equals(targetDropId) ? 0 : 1)
                        .thenComparingDouble(e -> e.distanceToSqr(client.player)
                                / dropCooldowns.peekSuccessProbability(e.getUUID(),currentTick)))
                .orElse(null);
    }

    private StepTickResult collectDrop(ItemEntity drop, long tick) {
        hudActivity = "Pickup";
        hudTarget = ClientCraftingExecutor.itemIdOf(drop.getItem()).replace("minecraft:", "");
        if (!drop.getUUID().equals(targetDropId)) {
            targetDropId = drop.getUUID();
            landingUntil = tick + 25;
            dropPickupDeadline = 0;
            dropDestination = null;
        }
        boolean touching = PickupTerrain.touching(client, drop);
        boolean falling = !drop.onGround() && !drop.isInWater() && tick < landingUntil;
        boolean retargeted = false;
        if (nativeNav.isActive()) {
            if (touching || falling || dropDestination == null || dropDestination.distanceToSqr(drop.position()) > 1) {
                retargeted = !touching && !falling && dropDestination != null;
                nativeNav.cancelSafe("FOOD_PICKUP_CHANGED");
            } else if (nativeNav.tick(tick) == NativeBaritoneNavigator.Result.MOVING) {
                idleTracker.active(tick);
                return StepTickResult.RUNNING;
            }
        }
        if (touching) {
            if (dropPickupDeadline == 0) dropPickupDeadline = tick + 20;
            idleTracker.idle(tick, IdleReason.PICKUP_VANILLA_DELAY, "food_touch");
            if (tick >= dropPickupDeadline) {
                dropCooldowns.recordFailure(targetDropId, tick,drop.getX(),drop.getY(),drop.getZ());
                targetDropId = null;
            }
            return StepTickResult.RUNNING;
        }
        if (falling) {
            idleTracker.idle(tick, IdleReason.DROP_FALLING, "food_drop");
            return StepTickResult.RUNNING;
        }
        idleTracker.active(tick);
        dropPickupDeadline = 0;
        var goals = PickupTerrain.goals(client, drop);
        Point playerCell = toPoint(client.player.blockPosition());
        List<Point> navGoals = goals.size() > 1
                ? goals.stream().filter(g -> !g.equals(playerCell)).toList()
                : goals;
        if (navGoals.isEmpty()) navGoals = goals;
        if (dropPathFailures.getOrDefault(targetDropId, 0) == 0) {
            int py = playerCell.y();
            var reliable = navGoals.stream().filter(g -> g.y() == py
                    && PickupTerrain.touchesThroughoutCell(client, g, drop)).toList();
            if (!reliable.isEmpty()) navGoals = reliable;
        }
        dropDestination = drop.position();
        boolean exceeded = retargeted
                ? dropRetargets.merge(targetDropId, 1, Integer::sum) > 5
                : dropPathFailures.merge(targetDropId, 1, Integer::sum) > 2;
        final List<Point> legGoals = navGoals;
        if (exceeded || legGoals.isEmpty()
                || !nativeNav.startLeg("FOOD_PICKUP", legGoals,
                        cell -> legGoals.contains(cell) && (!drop.isAlive() || PickupTerrain.touching(client, drop)),
                        tick, C4SegmentedRoute.PLANNING_TIMEOUT)) {
            dropCooldowns.recordFailure(targetDropId, tick,drop.getX(),drop.getY(),drop.getZ());
            targetDropId = null;
        }
        return StepTickResult.RUNNING;
    }

    // ------------------------------------------------------------------ hay & crops & berries

    private boolean isMatureCrop(BlockPos pos) {
        BlockState state = client.level.getBlockState(pos);
        return state.getBlock() instanceof CropBlock crop && crop.isMaxAge(state);
    }

    private boolean isHarvestableBerryBush(BlockPos pos) {
        BlockState state = client.level.getBlockState(pos);
        return state.is(Blocks.SWEET_BERRY_BUSH)
                && state.getValue(SweetBerryBushBlock.AGE) >= 2;
    }

    private int supplyRadius() {
        return localSupplyOnly ? localSupplyRadius(supplyMargin()) : SEARCH_RADIUS;
    }

    // Only the entity broad phase. Every actual trip still requires affordableSupply,
    // a loaded target, protection checks, cooldown and the ordinary execution bounds.
    static int localSupplyRadius(int margin) {
        return 8 * Math.clamp(margin, 0, 6);
    }

    private int supplyMargin() {
        var food = client.player.getFoodData();
        // Use sprint-safe margin above 8 (not autoEatFoodThreshold 12) so surface departure
        // foraging can reach animals/crops 25-50 blocks away when food is 13-15.
        return Math.max(0, food.getFoodLevel() - 8)
                + Math.clamp((int) food.getSaturationLevel(), 0, 4);
    }

    // A sequence of individually short hunts must not move the search area
    // away from the interrupted mining step. Use the lease start for the
    // outer limit, even when the next animal is close to the previous one.
    static boolean withinSupplyArea(BlockPos anchor, BlockPos pos, int margin) {
        if (anchor == null) return false;
        long dx = (long) pos.getX() - anchor.getX(), dz = (long) pos.getZ() - anchor.getZ();
        long radius = localSupplyRadius(margin);
        return dx * dx + dz * dz <= radius * radius;
    }

    // Only opportunistic trips must fit the current out-and-back margin.
    private boolean affordableSupply(BlockPos pos) {
        if (!localSupplyOnly) return true;
        if (!withinSupplyArea(startAnchor, pos, supplyMargin())) return false;
        BlockPos from = client.player.blockPosition();
        int effort = 2 * (Math.abs(pos.getX()-from.getX()) + Math.abs(pos.getZ()-from.getZ()))
                + 5 * Math.abs(pos.getY()-from.getY());
        return effort <= 40 * supplyMargin();
    }

    private boolean withinFoodBounds(BlockPos pos) {
        return affordableSupply(pos) && ExecutionBounds.contains(world.recordedHome() != null ? world.recordedHome() : startAnchor, pos);
    }

    private boolean validFoodBlock(BlockPos pos) {
        return withinFoodBounds(pos) && isLoaded(pos) && !blockCooldowns.isOnCooldown(pos, currentTick)
                && (client.level.getBlockState(pos).is(Blocks.HAY_BLOCK)
                    || isMatureCrop(pos) || isHarvestableBerryBush(pos))
                && !protection.inspectHarvestTargetCached(pos, configSupplier.get().protectStructures(), currentTick).protectedCell();
    }

    private FoodBlocks scanFoodBlocks() {
        BlockPos origin = client.player.blockPosition();
        boolean protect = configSupplier.get().protectStructures();
        BlockPos[] best = new BlockPos[3];
        for (int x = (origin.getX() - SEARCH_RADIUS) >> 4; x <= (origin.getX() + SEARCH_RADIUS) >> 4; x++) {
            for (int z = (origin.getZ() - SEARCH_RADIUS) >> 4; z <= (origin.getZ() + SEARCH_RADIUS) >> 4; z++) {
                var chunk = client.level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) continue;
                chunk.findBlocks(state -> state.is(Blocks.HAY_BLOCK) || state.getBlock() instanceof CropBlock
                        || state.is(Blocks.SWEET_BERRY_BUSH), (pos, state) -> {
                    int dx = pos.getX() - origin.getX(), dz = pos.getZ() - origin.getZ();
                    if (Math.abs(pos.getY() - origin.getY()) > 12 || dx * dx + dz * dz > SEARCH_RADIUS * SEARCH_RADIUS
                            || blockCooldowns.isOnCooldown(pos, currentTick) || !isLoaded(pos)) return;
                    int kind = client.level.getBlockState(pos).is(Blocks.HAY_BLOCK) ? 0
                            : isMatureCrop(pos) ? 1 : isHarvestableBerryBush(pos) ? 2 : -1;
                    if (kind < 0 || best[kind] != null && pos.distSqr(origin) >= best[kind].distSqr(origin)) return;
                    if (!withinFoodBounds(pos) || protection.inspectHarvestTarget(pos, protect).protectedCell()) {
                        blockCooldowns.recordFailure(pos.immutable(), currentTick);
                        return;
                    }
                    best[kind] = pos.immutable();
                });
            }
        }
        return new FoodBlocks(best[0], best[1], best[2]);
    }

    private StepTickResult harvest(BlockPos pos, long tick) {
        hudActivity = "Harvesting";
        hudTarget = BuiltInRegistries.BLOCK.getKey(client.level.getBlockState(pos).getBlock()).getPath();
        targetBlock = pos;
        if (nativeNav.isActive()) {
            var res = nativeNav.tick(tick);
            if (res == NativeBaritoneNavigator.Result.MOVING) return StepTickResult.RUNNING;
            if (res == NativeBaritoneNavigator.Result.FAILED) {
                blockCooldowns.recordFailure(pos, tick);
                targetBlock = null;
            }
            return StepTickResult.RUNNING;
        }
        BlockHitResult hit = liveHit(pos, 0.15);
        if (hit == null) {
            stopBreaking();
            List<Point> goals = approachCellsFor(pos);
            if (goals.isEmpty() || !nativeNav.startLeg("FOOD_APPROACH_BLOCK", goals,
                    c -> goals.contains(c) && liveHit(pos, 0.25) != null,
                    tick, C4SegmentedRoute.PLANNING_TIMEOUT)) {
                blockCooldowns.recordFailure(pos, tick);
                targetBlock = null;
            }
            return StepTickResult.RUNNING;
        }
        long aimCall = Flight.attempt("FoodSurvivalExecutor.lookAt");
        lookAt(hit.getLocation());
        Flight.returned("FoodSurvivalExecutor.lookAt", aimCall);
        if (breaking && tick - breakStartedTick > CoreEngine.STUCK_TIMEOUT) {
            stopBreaking();
            blockCooldowns.recordFailure(pos, tick);
            targetBlock = null;
            return StepTickResult.RUNNING;
        }
        if (!breaking) {
            breakStartedTick = tick;
            breaking = true;
            long call1 = Flight.attempt("FoodSurvivalExecutor.clickBlock", "block", pos, "face", hit.getDirection());
            baritone.getPlayerContext().playerController().clickBlock(pos, hit.getDirection());
            Flight.returned("FoodSurvivalExecutor.clickBlock", call1);
        } else {
            long call2 = Flight.attempt("FoodSurvivalExecutor.onPlayerDamageBlock", "block", pos, "face", hit.getDirection());
            baritone.getPlayerContext().playerController().onPlayerDamageBlock(pos, hit.getDirection());
            Flight.returned("FoodSurvivalExecutor.onPlayerDamageBlock", call2);
        }
        if (client.level.getBlockState(pos).isAir()) {
            stopBreaking();
            targetBlock = null;
            dropWaitUntil = tick + 12;
        }
        return StepTickResult.RUNNING;
    }

    private StepTickResult forage(BlockPos pos, long tick) {
        hudActivity = "Foraging";
        hudTarget = "sweet_berries";
        targetBlock = pos;
        stopBreaking();
        if (nativeNav.isActive()) {
            var res = nativeNav.tick(tick);
            if (res == NativeBaritoneNavigator.Result.MOVING) return StepTickResult.RUNNING;
            if (res == NativeBaritoneNavigator.Result.FAILED) {
                blockCooldowns.recordFailure(pos, tick);
                targetBlock = null;
                return StepTickResult.RUNNING;
            }
        }
        BlockHitResult hit = liveHit(pos, 0.2);
        if (hit == null) {
            List<Point> goals = approachCellsFor(pos);
            if (goals.isEmpty() || !nativeNav.startLeg("FOOD_APPROACH_BERRY", goals,
                    c -> goals.contains(c) && liveHit(pos, 0.25) != null,
                    tick, C4SegmentedRoute.PLANNING_TIMEOUT)) {
                blockCooldowns.recordFailure(pos, tick);
                targetBlock = null;
            }
            return StepTickResult.RUNNING;
        }
        long aimCall = Flight.attempt("FoodSurvivalExecutor.lookAt");
        lookAt(hit.getLocation());
        Flight.returned("FoodSurvivalExecutor.lookAt", aimCall);
        long call3 = Flight.attempt("FoodSurvivalExecutor.useItemOn", "block", hit.getBlockPos());
        client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, hit);
        Flight.returned("FoodSurvivalExecutor.useItemOn", call3);
        targetBlock = null;
        dropWaitUntil = tick + 12;
        return StepTickResult.RUNNING;
    }

    // ------------------------------------------------------------------ passive animal hunting

    private LivingEntity currentPrey() {
        var prey = targetPrey.entity();
        return client.level.getEntity(prey.getId()) == prey && prey.getUUID().equals(targetPrey.uuid())
                && client.player.getBoundingBox().inflate(supplyRadius() + 8, 16, supplyRadius() + 8)
                        .intersects(prey.getBoundingBox())
                && isValidPrey(prey, configSupplier.get().protectStructures()) ? prey : null;
    }

    private boolean exposedDescent(LivingEntity prey) {
        if (!world.recentPack() || client.player.getFoodData().getFoodLevel() <= 6) return false;
        int drop = client.player.blockPosition().getY() - prey.blockPosition().getY();
        return drop >= 2 || (drop > 0 && !client.level.canSeeSky(prey.blockPosition().above()));
    }

    // Raw chicken contributes zero clean food. An optional stop should not
    // send a miner after it until cooking is possible. Standalone and urgent
    // food tasks retain their existing policy.
    private boolean canUseChicken() {
        if (!localSupplyOnly) return true;
        var inventory = world.inventorySnapshot();
        return usableChickenSupply(inventory, () -> findNearbyWorkstation(Blocks.FURNACE) != null);
    }

    static boolean usableChickenSupply(Map<String, Integer> inventory, java.util.function.BooleanSupplier nearbyFurnace) {
        return findAvailableFuel(inventory) != null
                && (inventory.getOrDefault(RecipeCatalog.FURNACE, 0) > 0 || nearbyFurnace.getAsBoolean());
    }

    private boolean isValidPrey(LivingEntity prey, boolean protect) {
        return withinFoodBounds(prey.blockPosition()) && prey.isAlive() && !prey.isBaby()
                && (!(prey instanceof Chicken) || canUseChicken())
                && !entityCooldowns.isOnCooldown(prey.getUUID(), currentTick,
                        prey.getX(), prey.getY(), prey.getZ(), 3.0)
                && isLoaded(prey.blockPosition()) && !exposedDescent(prey) && edibleMobCookedNutrition(prey) > 0
                && !protection.inspectEntityTarget(prey, protect).protectedCell();
    }

    private CostBreakdown evaluatePreyCost(LivingEntity prey) {
        var p = client.player;
        double dx = prey.getX() - p.getX();
        double dz = prey.getZ() - p.getZ();
        double horiz = Math.hypot(dx, dz);
        int dy = prey.blockPosition().getY() - p.blockPosition().getY();
        boolean obstacle = hasDirectLineObstacle(p.getEyePosition(), prey.getBoundingBox().getCenter());
        double weaponDmg = world.melee != null ? world.melee.estimatedWeaponDamage() : 4.0;
        double pSucc = entityCooldowns.successProbability(prey.getUUID(), currentTick);
        return ActionCostModel.evaluateMob(horiz, dy, obstacle, prey.getHealth(), weaponDmg,
                edibleMobCookedNutrition(prey), 0.0, pSucc);
    }

    private boolean hasDirectLineObstacle(Vec3 from, Vec3 to) {
        if (client.level == null) return false;
        var hit = client.level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, client.player));
        return hit.getType() == HitResult.Type.BLOCK;
    }

    private LivingEntity findBestFoodMob() {
        var area = client.player.getBoundingBox().inflate(supplyRadius(), 16, supplyRadius());
        boolean protect = configSupplier.get().protectStructures();
        LivingEntity best = null;
        CostBreakdown bestCost = null;
        LivingEntity bestWet = null;
        CostBreakdown bestWetCost = null;
        List<CandidateEval> diag = Flight.enabled() ? new ArrayList<>() : null;
        Boolean usableChicken = null;
        for (LivingEntity prey : client.level.getEntitiesOfClass(LivingEntity.class, area,
                entity -> entity.isAlive() && !entity.isBaby() && edibleMobCookedNutrition(entity) > 0)) {
            if (!withinFoodBounds(prey.blockPosition()) || !isLoaded(prey.blockPosition())
                    || exposedDescent(prey)) continue;
            if (prey instanceof Chicken) {
                if (usableChicken == null) usableChicken = canUseChicken();
                if (!usableChicken) continue;
            }
            if (entityCooldowns.isOnCooldown(prey.getUUID(), currentTick, prey.getX(), prey.getY(), prey.getZ(), 3.0)) {
                if (diag != null && diag.size() < 5) diag.add(new CandidateEval("mob#" + prey.getId(), null, "COOLDOWN_TTL"));
                continue;
            }
            var verdict = protection.inspectEntityTarget(prey, protect);
            if (verdict.protectedCell()) {
                if (diag != null && diag.size() < 5) diag.add(new CandidateEval("mob#" + prey.getId(), null, verdict.reason()));
                continue;
            }
            CostBreakdown cost = evaluatePreyCost(prey);
            boolean inWater = prey.isInWater() || !client.level.getFluidState(prey.blockPosition()).isEmpty();
            if (inWater) {
                if (bestWetCost == null || cost.total() < bestWetCost.total()) {
                    bestWet = prey;
                    bestWetCost = cost;
                }
                if (diag != null && diag.size() < 5) diag.add(new CandidateEval("mob#" + prey.getId(), cost, "IN_WATER_DEFERRED"));
                continue;
            }
            if (bestCost == null || cost.total() < bestCost.total()) {
                if (best != null && diag != null && diag.size() < 5) {
                    diag.add(new CandidateEval("mob#" + best.getId(), bestCost, "HIGHER_COST"));
                }
                best = prey;
                bestCost = cost;
            } else if (diag != null && diag.size() < 5) {
                diag.add(new CandidateEval("mob#" + prey.getId(), cost, "HIGHER_COST"));
            }
        }
        if (best == null) {
            best = bestWet;
            bestCost = bestWetCost;
        }
        if (best != null && Flight.enabled()) {
            String worldDigest = "pos=" + client.player.blockPosition().toShortString() + ",protect=" + protect;
            DecisionDiagnostics.recordDecision("food.hunt", "mob#" + best.getId(), bestCost,
                    "MIN_EXPECTED_COST", worldDigest, diag);
        }
        return best;
    }

    private static int edibleMobCookedNutrition(LivingEntity entity) {
        if (entity instanceof Cow) return 8;
        if (entity instanceof Pig) return 8;
        if (entity instanceof Sheep) return 6;
        if (entity instanceof Chicken) return 6;
        if (entity instanceof Rabbit) return 5;
        return 0;
    }

    private StepTickResult hunt(LivingEntity prey, long tick) {
        hudActivity = "Hunting";
        hudTarget = BuiltInRegistries.ENTITY_TYPE.getKey(prey.getType()).getPath();
        if (targetPrey == null) {
            blockedPicks = 0;
            targetPrey = new Prey(prey, prey.getUUID());
            nextPreyRerankTick = tick + 8;
        } else if (tick >= nextPreyRerankTick && !world.melee.reachable(prey)) {
            nextPreyRerankTick = tick + 8;
            LivingEntity better = findBestFoodMob();
            if (better != null && !better.getUUID().equals(prey.getUUID())) {
                double curCost = evaluatePreyCost(prey).total();
                double newCost = evaluatePreyCost(better).total();
                if (ActionCostModel.shouldSwitchTarget(curCost, newCost)) {
                    DecisionDiagnostics.recordTargetSwitch("food.hunt",
                            "mob#" + prey.getId(), "mob#" + better.getId(),
                            curCost, newCost, "HYSTERESIS_BETTER");
                    if (nativeNav.isActive()) nativeNav.cancelSafe("FOOD_PREY_SWITCH");
                    blockedPicks = 0;
                    prey = better;
                    targetPrey = new Prey(prey, prey.getUUID());
                }
            }
        }
        // Only the current, validated prey can update this leg. A cancelled leg keeps its last snapshot.
        if (nativeNav.isActive() && nativeNav.activeLeg().goal() instanceof GoalFollowEntity follow) {
            follow.update(snapshot(prey));
        }
        if (nativeNav.isActive() && nativeNav.tick(tick) == NativeBaritoneNavigator.Result.FAILED) {
            String fail = nativeNav.lastFailure();
            if (NativeBaritoneNavigator.globalFailure(fail)) return StepTickResult.failed(fail);
            else {
                entityCooldowns.recordFailure(prey.getUUID(), tick, prey.getX(), prey.getY(), prey.getZ());
            }
            targetPrey = null;
            return StepTickResult.RUNNING;
        }

        var token = tokenSupplier.get();
        if (token == null) return StepTickResult.RUNNING;
        var attempt = world.melee.hunt(prey, targetPrey.uuid(), token.controlEpoch(), nativeNav, baritone);
        blockedPicks = attempt == MeleeExecutor.Attempt.BLOCKED && world.melee.reachable(prey)
                ? blockedPicks + 1 : 0;
        if (blockedPicks >= 8) {
            if (nativeNav.isActive()) nativeNav.cancelSafe("FOOD_PICK_OCCLUDED");
            entityCooldowns.recordFailure(prey.getUUID(), tick, prey.getX(), prey.getY(), prey.getZ());
            world.traceThreat("hunt_blocked", "target=" + prey.getId());
            targetPrey = null;
            return StepTickResult.RUNNING;
        }
        if (nativeNav.isActive() || world.melee.reachable(prey)) return StepTickResult.RUNNING;
        final LivingEntity activePrey = prey;
        Goal followGoal = new GoalFollowEntity(snapshot(activePrey));
        if (!nativeNav.startFollowLeg("FOOD_HUNT_MOB", followGoal,
                cell -> activePrey.isAlive() && world.melee.reachable(activePrey),
                tick, C4SegmentedRoute.PLANNING_TIMEOUT)) {
            String fail = nativeNav.lastFailure();
            if (NativeBaritoneNavigator.globalFailure(fail)) return StepTickResult.failed(fail);
            else {
                entityCooldowns.recordFailure(prey.getUUID(), tick, prey.getX(), prey.getY(), prey.getZ());
            }
            targetPrey = null;
        }
        return StepTickResult.RUNNING;
    }

    private FollowTarget snapshot(LivingEntity prey) {
        BlockPos block = prey.blockPosition();
        double radius = world.melee.followDistance();
        return new FollowTarget(prey.getX(), prey.getY(), prey.getZ(),
                block.getX(), block.getY(), block.getZ(), radius * radius);
    }

    record FollowTarget(double x, double y, double z, int blockX, int blockY, int blockZ, double radiusSquared) {}

    /**
     * Adapted from AltoClef's GoalFollowEntity (MIT, see THIRD_PARTY.md).
     * Baritone retains this goal for the leg. Each A* callback reads one complete client tick.
     */
    static final class GoalFollowEntity implements Goal {
        private volatile FollowTarget target;

        GoalFollowEntity(FollowTarget initial) {
            update(initial);
        }

        void update(FollowTarget current) {
            target = Objects.requireNonNull(current);
        }

        GoalFollowEntity replacementIfStale(BlockPos end) {
            FollowTarget t = target;
            return end.distToCenterSqr(t.x(), t.y(), t.z()) > 2.5 * 2.5 ? new GoalFollowEntity(t) : null;
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            FollowTarget t = target;
            if (x == t.blockX() && y == t.blockY() && z == t.blockZ()) return true;
            double dx = x + 0.5 - t.x();
            double dy = y + 0.5 - t.y();
            double dz = z + 0.5 - t.z();
            return dx * dx + dy * dy + dz * dz <= t.radiusSquared();
        }

        @Override
        public double heuristic(int x, int y, int z) {
            FollowTarget t = target;
            return GoalBlock.calculate(x - t.x(), y - t.blockY(), z - t.z());
        }
    }

    // ------------------------------------------------------------------ chunk exploration

    private StepTickResult exploreForFood(long tick) {
        stopBreaking();
        if (explorationAttempts++ >= MAX_EXPLORE_LEGS) {
            return StepTickResult.failed("NO_REACHABLE_FOOD");
        }
        BlockPos player = client.player.blockPosition();
        BlockPos anchor = world.recordedHome() != null ? world.recordedHome() : startAnchor;
        // If foraging starts deep underground, ascend toward surface HOME first so pasture mobs/crops can be found.
        int localSurface = client.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                player.getX(), player.getZ());
        if (localSurface - player.getY() > 16 && anchor != null && isLoaded(anchor)
                && anchor.getY() - player.getY() >= 10 && standable(toPoint(anchor))) {
            Point homePt = toPoint(anchor);
            if (nativeNav.startLeg("FOOD_ASCEND_TO_SURFACE", List.of(homePt),
                    cell -> Math.abs(cell.y() - anchor.getY()) <= 6, tick, C4SegmentedRoute.PLANNING_TIMEOUT)) {
                explorationLegActive = true;
                return StepTickResult.RUNNING;
            }
        }
        ChunkPos current = new ChunkPos(
                SectionPos.blockToSectionCoord(player.getX()),
                SectionPos.blockToSectionCoord(player.getZ()));
        exploredChunks.add(current);

        List<ChunkPos> chunks = new ArrayList<>();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                ChunkPos chunk = new ChunkPos(current.x() + dx, current.z() + dz);
                if (!exploredChunks.contains(chunk)
                        && client.level.getChunkSource().hasChunk(chunk.x(), chunk.z())) {
                    chunks.add(chunk);
                }
            }
        }
        int refY = anchor != null ? anchor.getY() : player.getY();
        chunks.sort(Comparator.comparingDouble(c -> {
            BlockPos mid = c.getMiddleBlockPosition(refY);
            int surf = client.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, mid.getX(), mid.getZ());
            double elevationPenalty = Math.abs(surf - refY) > 16 ? Math.pow(Math.abs(surf - refY) - 16, 2) * 16.0 : 0.0;
            // Rotate back inland before the next frontier leaves execution bounds.
            double outward = anchor == null ? 0 : Math.max(0,
                    Math.sqrt(horizontalDistanceSq(anchor, mid)) - MAX_HOME_DISTANCE * .6);
            return mid.distSqr(player) + elevationPenalty + 2 * outward * outward;
        }));
        for (ChunkPos chunk : chunks) {
            BlockPos center = chunk.getMiddleBlockPosition(player.getY());
            if (anchor != null && horizontalDistanceSq(anchor, center) > (MAX_HOME_DISTANCE - 12L) * (MAX_HOME_DISTANCE - 12L)) {
                exploredChunks.add(chunk);
                continue;
            }
            List<Point> goals = new ArrayList<>();
            for (int dx = -4; dx <= 4; dx += 4) {
                for (int dz = -4; dz <= 4; dz += 4) {
                    BlockPos col = center.offset(dx, 0, dz);
                    int surface = client.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                            col.getX(), col.getZ());
                    if (Math.abs(surface - player.getY()) <= 18 && Math.abs(surface - refY) <= 24) {
                        BlockPos surfPos = col.atY(surface);
                        if (!client.level.getFluidState(surfPos).isEmpty()
                                || !client.level.getFluidState(surfPos.below()).isEmpty()) continue;
                        Point p = toPoint(surfPos);
                        if (standable(p) && !goals.contains(p)) goals.add(p);
                    }
                }
            }
            exploredChunks.add(chunk);
            if (goals.isEmpty()) continue;
            var reach = LocalReachabilityFilter.classify(client, player, goals, client.player.isInWater(),
                    this::withinFoodBounds, protection::isProtectedForTravel);
            if (reach == LocalReachabilityFilter.Verdict.PROVEN_SEALED_TARGET_POCKET) continue;
            if (nativeNav.startLeg("FOOD_EXPLORE", goals, goals::contains,
                    tick, C4SegmentedRoute.PLANNING_TIMEOUT)) {
                explorationLegActive = true;
                return StepTickResult.RUNNING;
            }
            if (nativeNav.fatalFailure() != null) break;
        }
        return StepTickResult.failed(nativeNav.failureOr("NO_REACHABLE_FOOD_FRONTIER"));
    }

    // ------------------------------------------------------------------ world & geometry helpers

    private BlockPos findNearbyWorkstation(Block block) {
        BlockPos origin = client.player.blockPosition();
        String dim = client.level.dimension().identifier().toString();
        if (block == Blocks.FURNACE) {
            if (knowledge == null) return null;
            BlockPos anchor = world.recordedHome() != null ? world.recordedHome() : startAnchor;
            return knowledge.findNearestValidFurnace(dim, origin, STATION_SCAN_RADIUS,
                    p -> isLoaded(p) && !unreachableStations.contains(p) && ExecutionBounds.contains(anchor, p)
                            && !knowledge.isInsideProtectedZone(dim, p),
                    p -> client.level.getBlockState(p).is(Blocks.FURNACE), protection::ownsFurnace);
        }
        if (knowledge != null && block == Blocks.CRAFTING_TABLE) {
            BlockPos known = knowledge.findNearestValidCraftingTable(dim, origin, STATION_SCAN_RADIUS,
                    this::isLoaded, pos -> client.level.getBlockState(pos).is(Blocks.CRAFTING_TABLE));
            if (known != null && !unreachableStations.contains(known)) return known;
        }
        BlockPos best = null;
        double bestDist = Double.POSITIVE_INFINITY;
        for (int dx = -STATION_SCAN_RADIUS; dx <= STATION_SCAN_RADIUS; dx++) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dz = -STATION_SCAN_RADIUS; dz <= STATION_SCAN_RADIUS; dz++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    if (!isLoaded(p) || unreachableStations.contains(p)) continue;
                    if (client.level.getBlockState(p).is(block)) {
                        double d = p.distSqr(origin);
                        if (d < bestDist) {
                            bestDist = d;
                            best = p.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    private boolean isWorkstation(BlockPos pos, Block block) {
        return pos != null && block != null && isLoaded(pos) && client.level.getBlockState(pos).is(block);
    }

    private BlockPos findSafePlacementCell() {
        BlockPos origin = client.player.blockPosition();
        boolean protect = configSupplier.get().protectStructures();
        for (int r = 1; r <= 3; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    for (int dy = 0; dy >= -1; dy--) {
                        BlockPos cell = origin.offset(dx, dy, dz);
                        if (blockCooldowns.isOnCooldown(cell, currentTick) || !isLoaded(cell) || !isLoaded(cell.below())) continue;
                        if (!client.level.getBlockState(cell).canBeReplaced()) continue;
                        BlockState floor = client.level.getBlockState(cell.below());
                        if (!floor.isFaceSturdy(client.level, cell.below(), Direction.UP)) continue;
                        if (floor.hasBlockEntity() || floor.is(Blocks.CRAFTING_TABLE)
                                || floor.getMenuProvider(client.level, cell.below()) != null) continue;
                        if (!withinFoodBounds(cell) || protection.inspectHarvestTarget(cell, protect).protectedCell()) continue;
                        if (client.player.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(cell))) continue;
                        if (placementHit(cell) == null) continue;
                        return cell.immutable();
                    }
                }
            }
        }
        return null;
    }

    private BlockHitResult placementHit(BlockPos cell) {
        BlockPos floor = cell.below();
        Vec3 eye = client.player.getEyePosition();
        Vec3 top = Vec3.atBottomCenterOf(cell).add(0, -0.01, 0);
        double reach = client.player.blockInteractionRange() - 0.25;
        if (eye.distanceToSqr(top) > reach * reach) return null;
        var hit = client.level.clip(new ClipContext(eye, top, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, client.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(floor)
                && hit.getDirection() == Direction.UP ? hit : null;
    }

    private List<Point> approachCellsFor(BlockPos target) {
        return nativeNav.interactionGoals(toPoint(target), client.player.getEyeHeight(),
                Math.max(.5, client.player.blockInteractionRange() - .25), cell -> raycastBlock(target, eyeAt(cell), 0.25) != null);
    }

    private BlockHitResult raycastBlock(BlockPos pos, Vec3 eye, double reachMargin) {
        if (!isLoaded(pos)) return null;
        Vec3 center = Vec3.atCenterOf(pos);
        double reach = Math.max(0.5, client.player.blockInteractionRange() - reachMargin);
        if (eye.distanceToSqr(center) > reach * reach) return null;
        var hit = client.level.clip(new ClipContext(eye, center, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, client.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos) ? hit : null;
    }

    private BlockHitResult liveHit(BlockPos pos, double margin) {
        return raycastBlock(pos, client.player.getEyePosition(), margin);
    }

    private void lookAt(Vec3 target) {
        if (client.player == null || target == null) return;
        Vec3 eye = client.player.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));
        long call4 = Flight.attempt("FoodSurvivalExecutor.setYRot", "yaw", yaw);
        client.player.setYRot(yaw);
        Flight.returned("FoodSurvivalExecutor.setYRot", call4);
        long call5 = Flight.attempt("FoodSurvivalExecutor.setXRot", "pitch", Math.clamp(pitch, -90.0f, 90.0f));
        client.player.setXRot(Math.clamp(pitch, -90.0f, 90.0f));
        Flight.returned("FoodSurvivalExecutor.setXRot", call5);
    }

    private Vec3 eyeAt(Point feet) {
        return new Vec3(feet.x() + 0.5, feet.y() + client.player.getEyeHeight(), feet.z() + 0.5);
    }

    private void stopBreaking() {
        if (!breaking) return;
        breaking = false;
        if (client.gameMode != null) {
            long call6 = Flight.attempt("FoodSurvivalExecutor.resetBlockRemoving");
            baritone.getPlayerContext().playerController().resetBlockRemoving();
            Flight.returned("FoodSurvivalExecutor.resetBlockRemoving", call6);
        }
    }

    private boolean isLoaded(BlockPos pos) {
        return client.level != null && client.level.hasChunkAt(pos);
    }

    private boolean clear(Point p) {
        return PickupTerrain.dryClear(client, p);
    }

    private boolean standable(Point p) {
        return PickupTerrain.dryStandable(client, p);
    }

    private final class FoodNavWorldAccess implements NativeBaritoneNavigator.WorldAccess {
        @Override
        public NativeBaritoneNavigator.PlayerState player() {
            if (client.player == null) return null;
            var p = client.player;
            var v = p.getDeltaMovement();
            return new NativeBaritoneNavigator.PlayerState(toPoint(p.blockPosition()),
                    p.getX(), p.getY(), p.getZ(), v.x, v.y, v.z, p.onGround());
        }

        @Override public boolean isChunkLoaded(BlockPos pos) { return isLoaded(pos); }
        @Override public boolean isStandable(Point pos) { return standable(pos); }
        @Override public boolean isPickupStandable(Point pos) { return PickupTerrain.walkable(client, pos); }
        @Override public boolean isPlayerInWater() { return client.player != null && client.player.isInWater(); }
        @Override public boolean isWaterSurface(BlockPos pos) { return WaterOverhangBypass.isWaterSurface(client, pos); }
        @Override public boolean hasLowWaterCeiling(BlockPos pos) { return WaterOverhangBypass.hasLowWaterCeiling(client, pos); }
        @Override public boolean isOpenWaterSurface(BlockPos pos) { return WaterOverhangBypass.isOpenWaterSurface(client, pos); }

        @Override
        public boolean isWithinTravelBounds(BlockPos pos) {
            BlockPos anchor = world.recordedHome() != null ? world.recordedHome() : startAnchor;
            if (anchor == null) return true;
            return ExecutionBounds.contains(anchor, pos);
        }

        @Override
        public boolean isProtected(BlockPos pos) {
            return protection.isProtectedForTravel(pos);
        }

        @Override
        public long protectionRevision() {
            return protection.protectionRevision();
        }

        @Override public boolean requiresReversibleTravel() { return false; }

        @Override public boolean hasPickupExit(BlockPos landing, BlockPos departure) {
            return PickupTerrain.hasExit(landing, departure,
                    cell -> isLoaded(cell) && isWithinTravelBounds(cell) && !isProtected(cell)
                            && PickupTerrain.walkable(client, toPoint(cell)),
                    cell -> clear(toPoint(cell)));
        }
    }
}
