package dev.mcaicore.fabric;

import static dev.mcaicore.fabric.PickupTerrain.blockPos;
import static dev.mcaicore.fabric.PickupTerrain.horizontalDistanceSq;
import static dev.mcaicore.fabric.PickupTerrain.toPoint;

import dev.mcaicore.Flight;

import baritone.api.IBaritone;
import baritone.api.utils.input.Input;
import baritone.api.utils.RayTraceUtils;
import baritone.api.utils.RotationUtils;
import dev.mcaicore.C4SegmentedRoute;
import dev.mcaicore.C4HomeArrival;
import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.autonomy.ActionCostModel;
import dev.mcaicore.autonomy.ActionCostModel.FailureCooldownMap;
import dev.mcaicore.autonomy.ApproachAttemptMemory;
import dev.mcaicore.autonomy.DecisionDiagnostics;
import dev.mcaicore.autonomy.DecisionDiagnostics.CandidateEval;
import dev.mcaicore.autonomy.DecisionDiagnostics.CostBreakdown;
import dev.mcaicore.autonomy.DecisionDiagnostics.IdleReason;
import dev.mcaicore.autonomy.ExecutionContract;
import dev.mcaicore.autonomy.ExpeditionLogisticsPolicy;
import dev.mcaicore.autonomy.ItemRecipe;
import dev.mcaicore.autonomy.FoodPolicy;
import dev.mcaicore.autonomy.LoopErasedTrail;
import dev.mcaicore.autonomy.MiningBudget;
import dev.mcaicore.autonomy.ReachableComponentSolver;
import dev.mcaicore.autonomy.RecipeCatalog;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.PlanStep;
import dev.mcaicore.autonomy.UniversalGoalMission;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.ArrayDeque;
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
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Client-side Paper-compatible actuator for {@link UniversalGoalMission}.
 *
 * <p>Reuses {@link NativeBaritoneNavigator} as primary navigation engine, {@link ClientWorldProtection}
 * for village/structure protection, {@link ClientCraftingExecutor} for 2x2/3x3 vanilla crafting,
 * and {@link WorldKnowledgeStore} for persistent workstation awareness.
 */
final class UniversalGoalExecution implements UniversalGoalMission.Actuator {
    private static final int PICKUP_EVIDENCE_TICKS = 160;
    private static final int MAX_EXPLORE_LEGS = 24;
    private static final int MAX_EXCAVATION_SAFETY_CEILING = 192;
    private static final int MAX_FAILED_APPROACHES = 6;
    private static final int CLUSTER_DROP_BATCH_CAP = 12;
    private static final int MAX_CHUNKS_PER_TICK = 4;
    private final GatherScanSlice scanSlice = new GatherScanSlice();
    private static final int MAX_TRANSITIONS_PER_TICK = 3;
    private static final ItemRecipe.GatherSource EXCAVATION_TOOL = new ItemRecipe.GatherSource(
            "minecraft:cobblestone", List.of("minecraft:stone"), ItemRecipe.ToolTier.WOOD, "PICKAXE", false);

    private final Minecraft client;
    private final IBaritone baritone;
    private final FabricWorldPort world;
    private final ClientWorldProtection protection;
    private final WorldKnowledgeStore knowledge;
    private final ClientCraftingExecutor crafting;
    private final ClientSmeltingExecutor smelting;
    private final WorkstationManager workstations;
    private final Supplier<CoreEngine.Token> tokenSupplier;
    private final Supplier<AiCoreConfig> configSupplier;
    private final NativeBaritoneNavigator nativeNav;
    private final Logger log;

    private int searchRadius = UniversalGoalMission.DEFAULT_SEARCH_RADIUS;
    private long stepStarted;
    private BlockPos originAnchor;
    private CoreEngine.Token stepOwner;
    private BlockPos lastStepFooting;
    private int rejoinTicks;

    boolean rejoiningStep() { return rejoinTicks > 0; }
    private int stepInitialItemCount;
    private BlockPos targetBlock;
    private final GatherDrops drops = new GatherDrops();
    private UUID routedDrop;
    private Set<UUID> routedCluster = Set.of();
    private String gatherItem;
    private ItemRecipe.GatherSource gatherSource;
    private final Map<BlockPos, Long> recentGatherBreaks = new HashMap<>();
    private final List<GatherDrops.Receipt> pendingGatherPickups = new ArrayList<>();
    private int pickedUp;
    private long continueChainAt = -1;
    private BlockPos rejectedBoundary;
    private long lastReceiptTick;
    private long awaitingEvidenceUntil = -1;
    private final Set<BlockPos> predictedRemovals = new HashSet<>();
    private final ArrayDeque<ChunkPos> oreChunks = new ArrayDeque<>();
    private final ArrayList<BlockPos> oreCandidates = new ArrayList<>();
    private final Set<BlockPos> veinHints = new HashSet<>();
    private final Set<BlockPos> excavationVisited = new HashSet<>();
    private final ArrayDeque<BlockPos> excavationTrail = new ArrayDeque<>();
    private final Set<BlockPos> triedExcavationStarts = new HashSet<>();
    private long scanStartedTick;
    private Set<net.minecraft.world.level.block.Block> oreFilter;
    private List<BlockPos> oreApproaches = List.of();
    private int approachSettleRetries;
    private int failedFrontiers;
    private long blockedSince = -1;
    private BlockPos progressHint;
    private OreApproach ranking;
    private List<BlockPos> rankedHints;

    private final ExecutionContract.LyapunovProgressMonitor excavationProgress =
            new ExecutionContract.LyapunovProgressMonitor(0.5, 6, MAX_EXCAVATION_SAFETY_CEILING);
    private boolean stoneQuarryMode;
    private int lastQuarryPickupLeg;

    static boolean quarryStalled(int legs, int lastPickupLeg) {
        return legs - lastPickupLeg >= 12;
    }
    private int quarryScanCursor;
    private BlockPos quarryScanOrigin;
    private final ArrayDeque<ChunkPos> gatherScanChunks = new ArrayDeque<>();
    private Set<net.minecraft.world.level.block.Block> gatherScanLookup;
    private int gatherCursor;
    private BlockPos gatherScanOrigin;
    private int gatherScanRadius;
    private boolean gatherScanRequireReach;
    private BlockPos gatherScanBest;
    private double gatherScanBestCost = Double.POSITIVE_INFINITY;
    private boolean gatherScanInProgress;
    private boolean packingForDeparture;
    private BlockPos reclaimTableTarget;
    private long reclaimTableStartedTick;
    private boolean reclaimTableBroken;
    private int tablePickupAttempts;
    private final Set<Point> tableStances = new HashSet<>();
    private boolean tableWasRouted;
    private long tablePickupSettle;
    private record TableApproach(BlockPos start, ItemEntity drop, long leg) {}
    private TableApproach tableApproach;
    private long tableBrakeUntil;
    private String primaryStepFailure;
    private BlockPos originCatchPos;
    private record Deferred(BlockPos from, long revision, boolean forbidden) {}
    private final java.util.LinkedHashMap<BlockPos, Deferred> deferred = new java.util.LinkedHashMap<>();
    private final ApproachAttemptMemory approachMemory = new ApproachAttemptMemory();
    private final ReachableComponentCache reachableComponent = new ReachableComponentCache();
    private boolean awaitingFreshScanEvidence;
    private int failedGatherApproaches;
    private int failedLocalRoutes;
    private int unproductiveFrontiers;
    private boolean switchingApproach;
    private int lastTools;

    private int availableTools() {
        int mask = 0;
        var inv = client.player.getInventory();
        for (int i=0; i<36; i++) {
            var stack = inv.getItem(i);
            if (stack.is(ItemTags.PICKAXES) && canKeepMining(stack)) {
                mask |= 1 << RecipeCatalog.standard().pickaxeTierOf(ClientCraftingExecutor.itemIdOf(stack)).ordinal();
            }
        }
        return mask;
    }

    private boolean singleTargetRoutes;
    private int singleTargetBudget;
    private Set<Point> failedApproachCells = Set.of();
    private BlockPos failedApproachOrigin;
    private long failedApproachTick;
    private List<Point> dispatchedApproach = List.of();
    private final FailureCooldownMap<BlockPos> blockCooldowns = new FailureCooldownMap<>();
    private final DecisionDiagnostics.IdleTracker idleTracker = new DecisionDiagnostics.IdleTracker("goal");
    private record PreparedBlock(BlockPos pos, BlockState state, ResourceKey<Level> dimension, int playerId,
                                 Vec3 eye, double range, boolean grounded, GameType mode,
                                 int slot, int inventoryRevision, int menuRevision, ItemStack hand) {
        static PreparedBlock capture(Minecraft client, BlockPos pos) {
            var player = client.player;
            var inventory = player.getInventory();
            return new PreparedBlock(pos, client.level.getBlockState(pos), client.level.dimension(), player.getId(),
                    player.getEyePosition(), player.blockInteractionRange(), player.onGround(), client.gameMode.getPlayerMode(),
                    inventory.getSelectedSlot(), inventory.getTimesChanged(), player.inventoryMenu.getStateId(),
                    player.getMainHandItem().copy());
        }

        boolean current(Minecraft client) {
            var player = client.player;
            var inventory = player.getInventory();
            return dimension.equals(client.level.dimension()) && playerId == player.getId()
                    && eye.equals(player.getEyePosition()) && range == player.blockInteractionRange()
                    && grounded == player.onGround() && mode == client.gameMode.getPlayerMode()
                    && slot == inventory.getSelectedSlot() && inventoryRevision == inventory.getTimesChanged()
                    && menuRevision == player.inventoryMenu.getStateId() && ItemStack.matches(hand, player.getMainHandItem())
                    && state == client.level.getBlockState(pos);
        }
    }

    private PreparedBlock preparedNextBlock;
    private boolean previewed;
    private BlockPos lastClusterAnchor;
    private boolean sweepingClusterDrops;
    private PickupDescentPolicy.Plan activeDescentPlan;
    private long scaffoldReturnStartedTick;
    private boolean scaffoldJump;
    private ScaffoldSpend scaffoldSpend;

    record ScaffoldSpend(BlockPos cell, int before, long started) {
        boolean settled(long tick, int held, boolean matchingBlock) {
            return tick - started >= 3 && matchingBlock && held == before - 1;
        }
    }
    private BlockPos deepDrop;
    private long clearedAt;

    private void releaseScaffoldJump() {
        if (scaffoldJump) baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, false);
        scaffoldJump = false;
    }

    static boolean canDescendStep(int remainingDepth, int blocks, boolean reversible) {
        // A denied short drop has no certified pillar column.
        return reversible || (remainingDepth > PickupDescentPolicy.MAX_SAFE_NO_DAMAGE_DROP
                && blocks >= remainingDepth - 1);
    }

    static boolean waitForPillarLanding(boolean grounded, int remainingRise, boolean placedBelow) {
        return !grounded && remainingRise >= 0 && placedBelow;
    }
    private final ArrayDeque<BlockPos> temporaryPlacedBlocks = new ArrayDeque<>();
    private long currentTick;
    private boolean breaking;
    private long lastBreakProgressTick;
    private int lastBreakStage = -1;
    private long pickupWaitUntil;
    private BlockPos confirmedOrigin;
    private boolean craftBegun;
    private final Set<ChunkPos> exploredChunks = new HashSet<>();
    private final SurfaceWalk surfaceWalk = new SurfaceWalk();
    private final Map<BlockPos, Long> rejectedLogs = new java.util.LinkedHashMap<>();
    private BlockPos woodFrontier;
    private java.lang.ref.WeakReference<net.minecraft.client.multiplayer.ClientLevel> woodLevel = new java.lang.ref.WeakReference<>(null);

    private void rejectLog(BlockPos block, long duration) {
        if (rejectedLogs.size() >= 512) rejectedLogs.remove(rejectedLogs.keySet().iterator().next());
        rejectedLogs.put(block.immutable(), client.level.getGameTime() + duration);
    }

    static double frontierCost(BlockPos player, BlockPos center, BlockPos hint) {
        if (hint == null) return center.distSqr(player);
        double approach = Math.sqrt(horizontalDistanceSq(player, center));
        double remaining = Math.sqrt(horizontalDistanceSq(center, hint));
        return approach + 2 * remaining;
    }
    private final Set<BlockPos> rejectedHomeCells = new HashSet<>();
    private final Set<BlockPos> travelledFloors = new HashSet<>();
    private final LoopErasedTrail loopTrail = LoopErasedTrail.standardHomeTrail();
    private final ArrayDeque<BlockPos> returnWaypoints = new ArrayDeque<>();
    private Point homeDestination;
    private BlockPos stabilizationOrigin;
    private boolean surveyingHome;
    private int surveyedStances;
    private boolean explorationLegActive;
    private C4HomeArrival homeArrival = new C4HomeArrival();
    private boolean directHomeRouteFailed;
    private boolean directHomeRoute;
    private record HurdlePlan(CoreEngine.Token owner, BlockPos wall, BlockPos beyond, int dx, int dz,
                              long startedTick, boolean jumped, boolean approachActive) {}

    private final Set<BlockPos> triedSteps = new java.util.HashSet<>();
    private final Set<BlockPos> triedHurdles = new java.util.HashSet<>();
    private BlockPos safeStep;
    private HurdlePlan hurdlePlan;
    private boolean hurdleKeysHeld;
    private BlockPos suspendedResumptionHint;
    private boolean bulkOre;
    private long returnStarted = -1;
    private final AscentBudget returnAscent = new AscentBudget();
    private final Set<BlockPos> returnRelays = new HashSet<>();
    private final Set<BlockPos> triedHomeLinks = new HashSet<>();
    private boolean underOpenSky;
    private long nextExitProbe;
    private long landingDeadline = -1;
    private final Set<BlockPos> returnDetours = new HashSet<>();
    private final List<BlockPos> stairHistory = new ArrayList<>();
    private int returnAscentStartY = Integer.MIN_VALUE;
    private long lastScanNs;

    long drainLastScanNs() {
        long ns = lastScanNs;
        lastScanNs = 0L;
        return ns;
    }
    private int explorationAttempts;
    private long homeStarted = -1, nextHomeProbe = -1;
    private BlockPos leafCut;
    private long leafStarted;
    private int leafCuts;
    private int edgeAttempts;
    static boolean edgeRecovery(BlockPos actual, BlockPos expected, boolean safe, boolean touching) {
        return safe && touching && actual.getY() == expected.getY() && actual.distManhattan(expected) == 1;
    }
    private BlockPos canopyRelay;
    private BlockPos blockedExitStance;
    private BlockPos lowestLeaf;
    private final Set<BlockPos> triedLeaves = new HashSet<>();
    private BlockPos excavationLanding;
    private BlockPos excavationDeparture;
    private BlockPos excavationBlock;
    private List<BlockPos> excavationClearance = List.of();
    private long excavationBreakStarted;
    private int excavationLegs;
    private int reservedTierCuts;

    UniversalGoalExecution(Minecraft client, IBaritone baritone, FabricBaritonePort baritonePort,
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
        this.workstations = new WorkstationManager(client, world, protection, knowledge, crafting, configSupplier, log, this::openAlcove);
        this.tokenSupplier = tokenSupplier;
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.log = Objects.requireNonNull(log, "log");
        this.nativeNav = new NativeBaritoneNavigator(
                baritonePort,
                new GoalNavWorldAccess(),
                tokenSupplier,
                this::stopBreaking,
                log);
        baritonePort.onNativePathEvent(event -> {
            if (nativeNav.isActive()) nativeNav.onPathEvent(event);
        });
    }

    void reconcileContainerChanges(dev.mcaicore.InventoryProvenanceGate gate, Set<String> pending) {
        crafting.reconcileContainerChanges(gate, pending);
    }

    boolean keepingBreak() {
        return breaking;
    }

    record BoundOrder(ExpeditionOrder order, List<AuthorizedDepot> depots) {}
    private BoundOrder boundOrder;
    private PowderHunt hunt;
    private ClientEnchantingExecutor enchanting;
    private MobResourceHunter mobHunter;
    private ObsidianHarvester obsidianHarvester;
    private XpHarvester xpHarvester;
    private boolean xpHarvestingForEnchant;
    private int xpTargetLevel;
    private long equipWaitSince = -1;
    private int depotIndex;
    private long equipClick = -1;
    private int equipSwapStage;
    private int equipSwapSourceSlot = -1;
    private long equipSwapNextTick;

    private ClientEnchantingExecutor enchanting() {
        if (enchanting == null) {
            enchanting = new ClientEnchantingExecutor(client, world, protection, nativeNav, crafting,
                    this::homeTravelAllowed, log);
        }
        return enchanting;
    }

    private MobResourceHunter mobHunter() {
        if (mobHunter == null) {
            mobHunter = new MobResourceHunter(client, world, protection, nativeNav, crafting,
                    this::homeTravelAllowed, log);
        }
        return mobHunter;
    }

    private ObsidianHarvester obsidianHarvester() {
        if (obsidianHarvester == null) {
            obsidianHarvester = new ObsidianHarvester(client, world, protection, nativeNav, crafting,
                    this::homeTravelAllowed, log);
        }
        return obsidianHarvester;
    }

    private XpHarvester xpHarvester() {
        if (xpHarvester == null) {
            xpHarvester = new XpHarvester(client, world, protection, nativeNav, crafting,
                    this::homeTravelAllowed, log);
        }
        return xpHarvester;
    }

    BoundOrder bindOrder(ExpeditionOrder order) {
        var grants = order.depots().stream().map(g -> new AuthorizedDepot(client, world, g,
                tokenSupplier, this::homeTravelAllowed)).toList();
        if (grants.stream().anyMatch(g -> !g.valid())) throw new IllegalArgumentException("Invalid home depot");
        return new BoundOrder(order, grants);
    }

    void selectOrder(BoundOrder order) {
        var depot = depot();
        if (depot != null) depot.close(false);
        world.releaseBow(false);
        hunt = null;
        boundOrder = order;
        depotIndex = 0;
        equipClick = -1;
        equipSwapStage = 0;
        equipSwapSourceSlot = -1;
        equipSwapNextTick = 0;
        xpHarvestingForEnchant = false;
        xpTargetLevel = 0;
        equipWaitSince = -1;
        if (enchanting != null) enchanting.resetMission();
        if (xpHarvester != null) xpHarvester.reset();
    }

    private AuthorizedDepot depot() {
        return boundOrder == null || depotIndex >= boundOrder.depots().size()
                ? null : boundOrder.depots().get(depotIndex);
    }

    @Override public boolean supplyRequested() {
        return boundOrder != null && (!boundOrder.depots().isEmpty() || boundOrder.order().powderStock() > 0);
    }

    @Override public StepTickResult prepareSupply(long tick) {
        var depot = depot();
        if (depot != null) {
            var result = depot.tick(tick, boundOrder.order().item());
            if (result != StepTickResult.COMPLETED) return result;
            depotIndex++;
            return StepTickResult.RUNNING;
        }
        if (boundOrder.order().powderStock() > 0) {
            var order = boundOrder.order();
            if (hunt == null) hunt = new PowderHunt(client, world, protection, nativeNav, crafting,
                    this::homeTravelAllowed, log);
            // Supply can take a long detour before the first planned step.
            if (client.player != null && client.level != null && nativeNav.isActive())
                recordSupplyTravel(loopTrail, world.recordedHome(), client.player.blockPosition(),
                        client.player.onGround() && !client.player.isInWater(),
                        p -> homeTravelAllowed(p) && standable(toPoint(p)));
            return hunt.tick(order.powderStock(), order.radius(), tick, tokenSupplier.get());
        }
        return StepTickResult.COMPLETED;
    }

    @Override public boolean needsFinalization(String target) {
        if (boundOrder == null || !target.equals(boundOrder.order().item()) || client.player == null) {
            return false;
        }
        boolean needEnchant = boundOrder.order().minEnchantLevel() > 0;
        if (needEnchant && !hasEnchantedItem(target)) return true;
        var slot = boundOrder.order().equip();
        if (slot != null && !isTargetEquipped(slot, target, needEnchant)) return true;
        return false;
    }

    private boolean hasEnchantedItem(String itemId) {
        var p = client.player;
        if (p == null) return false;
        for (var slot : new net.minecraft.world.entity.EquipmentSlot[]{
                net.minecraft.world.entity.EquipmentSlot.HEAD,
                net.minecraft.world.entity.EquipmentSlot.CHEST,
                net.minecraft.world.entity.EquipmentSlot.LEGS,
                net.minecraft.world.entity.EquipmentSlot.FEET}) {
            var worn = p.getItemBySlot(slot);
            if (itemId.equals(ClientCraftingExecutor.itemIdOf(worn)) && worn.isEnchanted()) return true;
        }
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
            var st = p.getInventory().getItem(i);
            if (itemId.equals(ClientCraftingExecutor.itemIdOf(st)) && st.isEnchanted()) return true;
        }
        return false;
    }

    private boolean isTargetEquipped(net.minecraft.world.entity.EquipmentSlot slot, String target, boolean requireEnchanted) {
        var worn = client.player.getItemBySlot(slot);
        return target.equals(ClientCraftingExecutor.itemIdOf(worn)) && (!requireEnchanted || worn.isEnchanted());
    }

    private static int armorMenuSlot(net.minecraft.world.entity.EquipmentSlot slot) {
        return switch (slot) {
            case HEAD -> 5;
            case CHEST -> 6;
            case LEGS -> 7;
            case FEET -> 8;
            default -> -1;
        };
    }

    @Override public StepTickResult finalizeEquipment(String target, long tick) {
        if (boundOrder == null) return StepTickResult.COMPLETED;
        var order = boundOrder.order();
        var p = client.player;
        if (p == null || !target.equals(order.item()) || client.gameMode == null
                || tokenSupplier.get() == null) {
            return StepTickResult.failed("EQUIP_CONTEXT");
        }
        int minLevel = order.minEnchantLevel();
        if ((enchanting != null && enchanting.active()) || (minLevel > 0 && !hasEnchantedItem(target))) {
            if (xpHarvestingForEnchant || p.experienceLevel < minLevel) {
                xpHarvestingForEnchant = true;
                int goalLevel = Math.max(minLevel, xpTargetLevel);
                StepTickResult xpRes = xpHarvester().tick(goalLevel, order.radius(), tick);
                if (xpRes.outcome() == UniversalGoalMission.StepOutcome.STEP_COMPLETED) {
                    xpHarvestingForEnchant = false;
                    xpTargetLevel = 0;
                    xpHarvester().reset();
                    return StepTickResult.RUNNING;
                }
                return xpRes;
            }
            StepTickResult encRes = enchanting().tick(target, minLevel, tick);
            if (encRes.outcome() == UniversalGoalMission.StepOutcome.FAILED
                    && encRes.detail() != null && encRes.detail().startsWith(ClientEnchantingExecutor.NEED_XP_PREFIX)) {
                try {
                    xpTargetLevel = Integer.parseInt(
                            encRes.detail().substring(ClientEnchantingExecutor.NEED_XP_PREFIX.length()).strip());
                } catch (NumberFormatException ignored) {
                    xpTargetLevel = minLevel;
                }
                xpHarvestingForEnchant = true;
                return StepTickResult.RUNNING;
            }
            if (encRes.outcome() != UniversalGoalMission.StepOutcome.STEP_COMPLETED) {
                return encRes;
            }
            // Yield 1+ tick so the integrated server finishes closing EnchantmentMenu before equipping.
            equipWaitSince = tick;
            return StepTickResult.RUNNING;
        }
        var slot = order.equip();
        if (slot == null) return StepTickResult.COMPLETED;
        if (isTargetEquipped(slot, target, minLevel > 0)) return StepTickResult.COMPLETED;
        if (p.containerMenu != p.inventoryMenu || client.gui.screen() != null) {
            if (equipWaitSince < 0) equipWaitSince = tick;
            if (tick - equipWaitSince <= 20) return StepTickResult.RUNNING;
            return StepTickResult.failed("EQUIP_CONTEXT");
        }
        equipWaitSince = -1;
        if (equipSwapStage > 0) {
            if (tick < equipSwapNextTick) return StepTickResult.RUNNING;
            int targetMenuSlot = armorMenuSlot(slot);
            var input = net.minecraft.world.inventory.ContainerInput.PICKUP;
            if (equipSwapStage == 1) {
                client.gameMode.handleContainerInput(p.inventoryMenu.containerId, targetMenuSlot, 0, input, p);
                equipSwapStage = 2;
                equipSwapNextTick = tick + 2;
                return StepTickResult.RUNNING;
            }
            if (equipSwapStage == 2) {
                if (!p.inventoryMenu.getCarried().isEmpty()) {
                    client.gameMode.handleContainerInput(p.inventoryMenu.containerId, equipSwapSourceSlot, 0, input, p);
                }
                equipSwapStage = 3;
                equipSwapNextTick = tick + 4;
                return StepTickResult.RUNNING;
            }
            equipSwapStage = 0;
            equipSwapSourceSlot = -1;
            return isTargetEquipped(slot, target, minLevel > 0)
                    ? StepTickResult.COMPLETED : StepTickResult.failed("EQUIP_UNCONFIRMED");
        }
        if (!p.inventoryMenu.getCarried().isEmpty()) return StepTickResult.failed("EQUIP_CONTEXT");
        var worn = p.getItemBySlot(slot);
        if (equipClick >= 0) {
            if (tick - equipClick < 6) return StepTickResult.RUNNING;
            return isTargetEquipped(slot, target, minLevel > 0) ? StepTickResult.COMPLETED
                    : StepTickResult.failed("EQUIP_UNCONFIRMED");
        }
        int bestSlot = -1;
        for (int i = 9; i <= 44; i++) {
            var stack = p.inventoryMenu.getSlot(i).getItem();
            if (!target.equals(ClientCraftingExecutor.itemIdOf(stack)) || p.getEquipmentSlotForItem(stack) != slot) continue;
            if (minLevel > 0 && stack.isEnchanted()) {
                bestSlot = i;
                break;
            }
            if (bestSlot < 0 && minLevel == 0) bestSlot = i;
        }
        if (bestSlot < 0) return StepTickResult.failed("EQUIP_ITEM_MISSING");
        if (worn.isEmpty()) {
            equipClick = tick;
            var input = net.minecraft.world.inventory.ContainerInput.QUICK_MOVE;
            long call = Flight.attempt("Equipment.handleContainerInput", "slot", bestSlot, "button", 0, "operation", input);
            client.gameMode.handleContainerInput(p.inventoryMenu.containerId, bestSlot, 0, input, p);
            Flight.returned("Equipment.handleContainerInput", call);
            return StepTickResult.RUNNING;
        }
        // Occupied armor slot: 3-step PICKUP swap (inv -> armor -> inv).
        equipSwapSourceSlot = bestSlot;
        var input = net.minecraft.world.inventory.ContainerInput.PICKUP;
        client.gameMode.handleContainerInput(p.inventoryMenu.containerId, bestSlot, 0, input, p);
        equipSwapStage = 1;
        equipSwapNextTick = tick + 2;
        return StepTickResult.RUNNING;
    }

    boolean ownsWorkstationScreen() {
        return smelting.ownsScreen() || crafting.ownsScreen()
                || (enchanting != null && enchanting.ownsScreen())
                || (depot() != null && depot().ownsScreen());
    }

    void releaseWorkstationScreenToPlayer() {
        if (depot() != null) depot().close(true);
        if (enchanting != null) enchanting.releaseMenuToPlayer();
        smelting.releaseMenuToPlayer();
        crafting.releaseMenuToPlayer();
    }

    void observeGatherDrop(ItemEntity entity) {
        if (gatherItem == null || !isLoaded(entity.blockPosition())) return;
        // ENTITY_LOAD can precede synchronized stack metadata. Validate the item again on lookup and take.
        drops.observe(entity.getUUID(), entity.position(), entity.getItem().getCount(), client.level.getGameTime(), true);
    }

    void observeGatherRemoval(ItemEntity entity) {
        if (client.isSameThread() && gatherItem != null && !drops.pendingDrops.isEmpty()
                && stepOwner != null && stepOwner.equals(tokenSupplier.get())
                && gatherItem.equals(ClientCraftingExecutor.itemIdOf(entity.getItem()))) {
            drops.removed(entity.getUUID(), entity.getItem(), entity.getBoundingBox());
        }
    }

    void observeGatherPickup(ItemEntity entity, int amount) {
        if (amount <= 0 || !Objects.equals(gatherItem, ClientCraftingExecutor.itemIdOf(entity.getItem()))) return;
        var id = entity.getUUID();
        int count = entity.getItem().getCount();
        drops.observe(id, entity.position(), count, client.level.getGameTime(), false);
        var receipt = drops.take(id, entity.getItem(), entity.getBoundingBox(), amount);
        if (receipt != null) pendingGatherPickups.add(receipt);
    }

    static long extendVisibleEvidence(long until, long tick) {
        return until < tick ? until : tick + PICKUP_EVIDENCE_TICKS;
    }

    private void confirmGatherPickups(long tick) {
        // Keep only already-linked, continuously visible drops alive during a long
        // batch. This never extends the spawn window or creates new links.
        for (var entry : drops.pendingDrops.entrySet()) {
            var link = entry.getValue();
            if (predictedRemovals.contains(link.origin) && recentGatherBreaks.containsKey(link.origin)
                    && isLoaded(link.origin)
                    && client.level.getEntity(entry.getKey()) instanceof ItemEntity item && item.isAlive()
                    && gatherItem.equals(ClientCraftingExecutor.itemIdOf(item.getItem()))) {
                // Unsafe access retires the route, not an already registered UUID.
                // Keep the original deadline if that exact entity disappears.
                recentGatherBreaks.computeIfPresent(link.origin, (origin, until) ->
                        extendVisibleEvidence(until, tick));
            }
        }
        recentGatherBreaks.values().removeIf(until -> tick > until);
        if (pendingGatherPickups.isEmpty()) {
            drops.clearInterval();
        } else {
            int uncredited = world.inventoryCount(gatherItem) - stepInitialItemCount - pickedUp
                    - pendingGatherPickups.stream().mapToInt(GatherDrops.Receipt::amount).sum();
            var merged = drops.reconcileMerge(uncredited, pos -> predictedRemovals.contains(pos) && recentGatherBreaks.containsKey(pos)
                    && isLoaded(pos) && client.level.getBlockState(pos).isAir());
            if (merged != null) {
                pendingGatherPickups.add(merged);
                Flight.event("Reconciled", "goal.pickup", "basis", "MERGED_TAKE", "origin", merged.origin(),
                        "count", merged.amount(), "authorship", "UNKNOWN");
            }
        }
        // The entity-taken packet and block update may be delivered in either order.
        // A pickup remains provisional until the exact previously targeted block is gone.
        for (var pending = pendingGatherPickups.iterator(); pending.hasNext();) {
            var pickup = pending.next();
            if (!recentGatherBreaks.containsKey(pickup.origin()) || !predictedRemovals.contains(pickup.origin())) {
                pending.remove();
            } else if (isLoaded(pickup.origin()) && !matchesGatherBlock(pickup.origin(), gatherSource)) {
                long inference = Flight.event("Receipt", "goal.pickup", "item", gatherItem,
                        "count", pickup.amount(), "origin", pickup.origin(), "executor", "CREDITED",
                        "basis", "TAKE_AND_BLOCK_ABSENT", "attribution", "INDETERMINATE");
                Flight.linked("Reconciled", "goal.pickup", inference, "authorship", "UNKNOWN");
                pickedUp += pickup.amount();
                nativeNav.recordProgress();
                lastQuarryPickupLeg = excavationLegs;
                blockedSince = -1;
                failedFrontiers = 0;
                progressHint = null;
                lastReceiptTick = tick;
                rankedHints = null;
                ranking = null;
                confirmedOrigin = pickup.origin();
                unproductiveFrontiers = 0;
                failedLocalRoutes = 0;
                switchingApproach = false;
                awaitingFreshScanEvidence = false;
                if (pickup.origin().equals(targetBlock) || targetBlock == null) pickupWaitUntil = 0;
                pending.remove();
                log.info("MCAICORE autonomy_pickup_observed item={} amount={} total={}",
                        gatherItem, pickup.amount(), pickedUp);
            }
        }
    }

    boolean isNativeNavActive() {
        return nativeNav.isActive();
    }

    void preemptNativeNavigation(String reason) {
        if (nativeNav.isActive()) nativeNav.cancelHard(reason);
    }

    @Override
    public Map<String, Integer> inventorySnapshot() {
        return world.inventorySnapshot();
    }

    @Override public Map<String, Integer> planningInventorySnapshot() {
        var usable = new HashMap<>(inventorySnapshot());
        if (client.player == null) return usable;
        var inv = client.player.getInventory();
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = inv.getItem(slot);
            if (stack.is(ItemTags.PICKAXES) && !canKeepMining(stack)) {
                usable.computeIfPresent(ClientCraftingExecutor.itemIdOf(stack), (id, count) -> count - 1);
            }
        }
        return usable;
    }

    static boolean canResupplyOnRoute(int climb, boolean moving, boolean busy) {
        return moving && !busy && climb <= 16;
    }

    @Override public boolean surfaceSearch() {
        BlockPos home = world.recordedHome();
        return home != null && client.player != null && client.player.onGround() && !client.player.isInWater()
                && canResupplyOnRoute(home.getY() - client.player.getBlockY(),
                    (nativeNav.isActive() && (explorationLegActive || !oreApproaches.isEmpty()))
                            || (!nativeNav.isActive() && targetBlock == null && excavationLegs > 0
                            && reclaimTableTarget == null && pendingGatherPickups.isEmpty() && hurdlePlan == null),
                    breaking || activeDescentPlan != null || excavationLanding != null
                            || routedDrop != null || !drops.pendingDrops.isEmpty());
    }

    @Override public MiningBudget miningBudget(PlanStep step, int radius) {
        var tier = step.gatherSource().requiredPickaxeTier();
        int all = 0, qualified = 0;
        var inv = client.player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack tool = inv.getItem(i);
            if (!tool.is(ItemTags.PICKAXES)) continue;
            var rank = RecipeCatalog.standard().pickaxeTierOf(ClientCraftingExecutor.itemIdOf(tool));
            int uses = usableCuts(tool);
            all += uses;
            if (rank.satisfies(tier)) qualified += uses;
        }
        BlockPos player = client.player.blockPosition();
        BlockPos home = world.recordedHome();
        int recorded = loopTrail.estimateReturnDistance(toWaypoint(home), toWaypoint(player));
        int trail = recorded;
        int climb = home != null ? Math.max(0, home.getY() - player.getY()) : 0;
        // On/near the surface, a winding gathering trail should not inflate return food far beyond
        // the direct surface return distance to HOME.
        if (home != null && climb <= 6 && isOre(step.gatherSource())) {
            int surfaceEstimate = calibrateSurfaceTrail(recorded, player.distSqr(home), climb);
            if (surfaceEstimate < trail) trail = surfaceEstimate;
        }
        // A trip to a distant resource and back may miss the last sparse HOME sample.
        // Only discount the old trace when an exact, loaded return is verified.
        if (recorded > 24 && isOre(step.gatherSource()) && player.distSqr(home) <= 144
                && world.isHomeCandidate(home) && client.player.onGround()
                && PickupTerrain.connected(player, 16, 768,
                    cell -> homeTravelAllowed(cell) && standable(toPoint(cell))
                            && PickupTerrain.walkable(client,toPoint(cell))
                            && client.level.getFluidState(cell).isEmpty(),
                    cell -> isLoaded(cell) && clear(toPoint(cell)), home::equals)) {
            trail = Math.min(trail, 24); // upper bound for 16 reversible horizontal steps with vertical changes
        }
        var budget = MiningBudget.estimate(tier, step.targetAmount(), isOre(step.gatherSource()), radius,
                trail, climb, qualified, all,
                client.player.getFoodData().getFoodLevel(), configSupplier.get().autoEatFoodThreshold(),
                FoodPolicy.calculateCleanFoodScore(world.collectPlayerFoodCandidates()),
                client.player.getFoodData().getSaturationLevel());
        if (budget.missingExitFood() && home != null) {
            int shorter = verifiedReturnDistance(home, player, trail);
            if (shorter < trail) budget = MiningBudget.estimate(tier, step.targetAmount(), isOre(step.gatherSource()),
                    radius, shorter, climb, qualified, all, client.player.getFoodData().getFoodLevel(),
                    configSupplier.get().autoEatFoodThreshold(), budget.carriedFood(), client.player.getFoodData().getSaturationLevel());
        }
        log.info("MCAICORE mining_budget item={} estimate={} reserve={} recordedTrail={} saturation={}",
                step.outputItem(), budget, budget.reserveTarget(),recorded,client.player.getFoodData().getSaturationLevel());
        return budget;
    }

    // A long exploration loop can precede a short mine. Only replace its surface
    // prefix with a live walkable path. Keep the underground suffix and climb cost.
    private int verifiedReturnDistance(BlockPos home, BlockPos player, int original) {
        if (!world.isHomeCandidate(home)) return original;
        return ReturnShortcut.distance(home, player, loopTrail.snapshot().reversed().stream()
                        .map(UniversalGoalExecution::fromWaypoint).toList(), original,
                p -> homeTravelAllowed(p) && standable(toPoint(p)) && PickupTerrain.walkable(client, toPoint(p))
                        && client.level.getFluidState(p).isEmpty(),
                p -> homeTravelAllowed(p) && clear(toPoint(p)), System.nanoTime() + 700_000);
    }

    /** Count only the current excursion. Do not spend the previous trip's food again
     * after reaching the HOME area. This estimate never edits the navigation trail. */
    static int returnDistance(BlockPos home, Iterable<BlockPos> trail, BlockPos player) {
        BlockPos last = home;
        double distance = 0;
        for (BlockPos point : trail) {
            distance = point.distSqr(home) <= 36 ? Math.sqrt(point.distSqr(home))
                    : distance + Math.sqrt(last.distSqr(point));
            last = point;
        }
        if (player.distSqr(home) <= 36) return (int) Math.ceil(Math.sqrt(player.distSqr(home)));
        return (int) Math.ceil(distance + Math.sqrt(last.distSqr(player)));
    }

    private static int usableCuts(ItemStack tool) {
        return tool.isDamageableItem() ? Math.max(0, tool.getMaxDamage() - tool.getDamageValue() - 2) : 65536;
    }

    private static LoopErasedTrail.Waypoint toWaypoint(BlockPos pos) {
        return pos == null ? null : new LoopErasedTrail.Waypoint(pos.getX(), pos.getY(), pos.getZ());
    }

    private static BlockPos fromWaypoint(LoopErasedTrail.Waypoint wp) {
        return new BlockPos(wp.x(), wp.y(), wp.z());
    }

    @Override public String drainPrimaryStepFailure() {
        String out = primaryStepFailure;
        primaryStepFailure = null;
        return out;
    }

    private void recordPrimaryStepFailure(String code) {
        if (primaryStepFailure == null && code != null && !code.isBlank()) {
            primaryStepFailure = code;
        }
    }

    @Override public void beginMission() {
        tableContact = null;
        loopTrail.clear();
        stairHistory.clear();
        returnDetours.clear();
        returnWaypoints.clear();
        travelledFloors.clear();
        workstations.resetMission();
        exploredChunks.clear();
        surfaceWalk.clear();
        explorationAttempts = 0;
        primaryStepFailure = null;
        approachMemory.clear();
        reachableComponent.invalidate();
        awaitingFreshScanEvidence = false;
        if (enchanting != null) enchanting.resetMission();
        if (mobHunter != null) mobHunter.reset();
        if (obsidianHarvester != null) obsidianHarvester.reset();
        if (xpHarvester != null) xpHarvester.reset();
        xpHarvestingForEnchant = false;
    }

    @Override
    public boolean hasNearbyCraftingTable() {
        return workstations.hasNearbyCraftingTable(pos -> liveHit(pos, 0.25));
    }

    @Override
    public boolean hasNearbyFurnace() {
        return workstations.hasNearbyFurnace();
    }

    boolean hasNearbyEnchantingTable() {
        return enchanting().hasNearbyTable();
    }

    int nearbyEnchantingBookshelves() {
        return enchanting().nearbyValidBookshelves();
    }

    static BlockPos reserveSupport(BlockPos column, java.util.function.Predicate<BlockPos> solid) {
        for (int drop = 3; drop >= 1; --drop) {
            var support = column.below(drop);
            if (solid.test(support)) return support;
        }
        return null;
    }

    private void preserveHomeFloor(BlockPos home) {
        // Preserve one actual support per column in SafeAnchorPolicy's ledge probe.
        travelledFloors.add(home.below());
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
            var support = reserveSupport(home.offset(x, 0, z), p -> isLoaded(p)
                    && !client.level.getBlockState(p).getCollisionShape(client.level, p).isEmpty());
            if (support != null) travelledFloors.add(support);
        }
    }

    @Override public StepTickResult initializeHome(long tick) {
        BlockPos player = client.player.blockPosition();
        if (!ExecutionBounds.contains(world.recordedHome(), player)) {
            return StepTickResult.failed(ExecutionBounds.reject("PLAYER_OUTSIDE_HOME_RADIUS", world.recordedHome(), player));
        }
        if (world.recordedHome() != null) {
            preserveHomeFloor(world.recordedHome());
            return !isLoaded(world.recordedHome()) || world.isHomeCandidate(world.recordedHome())
                    ? StepTickResult.COMPLETED : StepTickResult.failed("RECORDED_HOME_UNSAFE");
        }
        if (tokenSupplier.get() == null) return StepTickResult.failed("NO_ACTIVE_TOKEN");
        if (leafCut != null) {
            if (tick - leafStarted < 24 && cutCanopyStep(player, leafCut)) return StepTickResult.RUNNING;
            stopBreaking();
            leafCut = null;
        }
        if (homeTravelAllowed(player) && world.recordMissionHome(player)) {
            if (nativeNav.isActive()) nativeNav.cancelHard("HOME_RECORDED");
            homeDestination = null;
            surveyingHome = false;
            preserveHomeFloor(player);
            log.info("MCAICORE autonomy_home_recorded at={}", player.toShortString());
            return StepTickResult.COMPLETED;
        }
        if (homeStarted < 0) homeStarted = tick;
        if (tick - homeStarted > 320) return StepTickResult.failed("NO_REACHABLE_SAFE_HOME");
        if (nativeNav.isActive()) {
            if (nativeNav.tick(tick) == NativeBaritoneNavigator.Result.MOVING) return StepTickResult.RUNNING;
            if (nativeNav.fatalFailure() != null) return StepTickResult.failed(nativeNav.fatalFailure());
            if (homeDestination != null) rejectedHomeCells.add(blockPos(homeDestination));
            surveyingHome = false;
            homeDestination = null;
        }
        // Wait for spawn/chunk synchronization and falling to settle before selecting a nearby anchor.
        boolean settledOnGround = client.player.onGround() && isLoaded(player) && isLoaded(player.below());
        if (tick < nextHomeProbe || tick - homeStarted < (settledOnGround ? 6 : 20)
                || (!client.player.onGround() && !client.player.isInWater())) {
            return StepTickResult.RUNNING;
        }
        if (rejectedHomeCells.size() >= 5) return StepTickResult.failed("NO_REACHABLE_SAFE_HOME");
        if (stabilizationOrigin == null) stabilizationOrigin = player.immutable();
        if (canopyRelay != null && edgeRecovery(player, canopyRelay, naturalSupport(canopyRelay),
                client.player.getBoundingBox().move(0,-.05,0).intersects(new net.minecraft.world.phys.AABB(canopyRelay.below())))
                && edgeAttempts++ < 2) {
            homeDestination = toPoint(canopyRelay);
            if (nativeNav.startLeg("GOAL_INITIALIZE_HOME", List.of(homeDestination),
                    homeDestination::equals, tick, C4SegmentedRoute.PLANNING_TIMEOUT)) return StepTickResult.RUNNING;
        }
        canopyRelay = lowestLeaf = null;
        BlockPos candidate = findInitialHome(player);
        if (candidate == null && lowestLeaf != null && client.player.onGround() && !world.hasHostileThreat()
                && naturalSupport(player) && naturalSupport(lowestLeaf) && supportedRelay(lowestLeaf)) {
            candidate = canopyRelay = lowestLeaf;
            log.info("MCAICORE canopy_relay from={} to={}", player, candidate);
        }
        if (candidate == null && !world.hasHostileThreat() && client.player.onGround()) {
            candidate = surveyFrontier(player);
            surveyingHome = candidate != null;
        }
        Flight.event("HomeSearch", "goal.home", "survey", surveyingHome, "visited", surveyedStances,
                "rejected", rejectedHomeCells.size(), "found", candidate != null);
        // A cleared leaf can expose another layer of the crown, not yet
        // a HOME. Descend one verified step to inspect the next layer.
        if (candidate == null && leafCuts > 0 && !world.hasHostileThreat()
                && client.player.onGround() && isLoaded(player) && client.level.getBlockState(player.below()).is(BlockTags.LEAVES)) {
            candidate = clearedCanopyStance(player, triedLeaves, rejectedHomeCells,
                    p -> homeTravelAllowed(p.above(2)) && homeTransitClear(p.above(2))
                            && stableTransit(p) && homeTravelAllowed(p.below())
                            && !client.level.getBlockState(p.below()).getValueOrElse(
                            net.minecraft.world.level.block.LeavesBlock.PERSISTENT, false));
            surveyingHome = candidate != null;
        }
        // Survey cells aren't homes. The normal canopy search already permits
        // transit over leaves, including a one-step descent inside the crown.
        if (candidate == null && client.player.onGround() && !world.hasHostileThreat()
                && isLoaded(player) && client.level.getBlockState(player.below()).is(BlockTags.LEAVES)) {
            candidate = lowerCanopyStep(player, rejectedHomeCells,
                    p -> homeTravelAllowed(p) && homeTransitClear(p),
                    p -> homeTravelAllowed(p) && client.level.getFluidState(p).isEmpty()
                            && supportedRelay(p.above()) && client.level.getBlockState(p).is(BlockTags.LEAVES)
                            && client.level.getBlockState(p).isCollisionShapeFullBlock(client.level, p)
                            && !client.level.getBlockState(p).getValueOrElse(
                            net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true)
                            && !protection.inspectHarvestTarget(p, true).protectedCell());
            surveyingHome = candidate != null;
        }
        if (candidate == null && leafCuts < 16 && !world.hasHostileThreat()
                && client.player.onGround() && isLoaded(player)
                && client.level.getBlockState(player.below()).is(BlockTags.LEAVES)) {
            // Examine the walk out of the landing before picking a direction.
            // This changes only the order of the already permitted steps.
            var exit = preferredCanopyExit(player, this::naturalLeaf, this::supportedRelay, this::dryWalkOut);
            List<Direction> directions = new ArrayList<>(4);
            if (exit != null) directions.add(exit);
            for (var dir : Direction.Plane.HORIZONTAL) if (dir != exit) directions.add(dir);
            for (var dir : directions) {
                var cell = nextPrune(player.relative(dir).below(), this::naturalLeaf,
                        p -> homeTravelAllowed(p) && homeTransitClear(p));
                if (cell == null || triedLeaves.contains(cell)) continue;
                if (dir == exit && client.player.getBoundingBox().move(0, -.05, 0)
                        .intersects(new net.minecraft.world.phys.AABB(cell))) {
                    // Do not remove any part of our footing. If another step
                    // dead-ends we can approach this stance from a different side.
                    blockedExitStance = player.immutable();
                    continue;
                }
                if (!cutCanopyStep(player, cell)) continue;
                triedLeaves.add(cell);
                leafCuts++;
                leafStarted = tick;
                leafCut = cell;
                return StepTickResult.RUNNING;
            }
        }
        if (candidate == null && blockedExitStance != null && !player.equals(blockedExitStance)) {
            var retry = blockedExitStance;
            blockedExitStance = null;
            if (canReapproach(player, retry) && client.player.onGround() && !world.hasHostileThreat()
                    && naturalSupport(player) && naturalSupport(retry) && supportedRelay(retry)
                    && homeTravelAllowed(player.above(2)) && homeTransitClear(player.above(2))
                    && preferredCanopyExit(retry, this::naturalLeaf, this::supportedRelay, this::dryWalkOut) != null) {
                candidate = canopyRelay = retry;
                log.info("MCAICORE canopy_reapproach from={} to={}", player, retry);
            }
        }
        if (candidate == null) {
            // Spawn may settle before nearby blocks and protection data synchronize.
            if (tick - homeStarted < 40) {
                nextHomeProbe = tick + 12;
                return StepTickResult.RUNNING;
            }
            log.info("MCAICORE initial_home_none start={} feet={} floor={} onGround={}",
                    player.toShortString(),
                    client.level.getBlockState(player).getBlock(),
                    client.level.getBlockState(player.below()).getBlock(),
                    client.player.onGround());
            return StepTickResult.failed("NO_NEARBY_SAFE_HOME");
        }
        originAnchor = player;
        homeDestination = toPoint(candidate);
        if (!nativeNav.startLeg(surveyingHome ? "GOAL_SURVEY_HOME" : "GOAL_INITIALIZE_HOME", List.of(homeDestination),
                homeDestination::equals, tick, C4SegmentedRoute.PLANNING_TIMEOUT)) {
            rejectedHomeCells.add(candidate);
            surveyingHome = false;
            homeDestination = null;
        }
        return StepTickResult.RUNNING;
    }

    // Baritone can finish a descending step with enough momentum to
    // overshoot the center. Never use a lone leaf above a drop as a stop.
    static boolean supportedRelay(BlockPos feet, java.util.function.Predicate<BlockPos> solid) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            if (dx == 0 && dz == 0) continue;
            var side = feet.offset(dx, 0, dz);
            boolean supported = false;
            for (int drop = 0; drop <= BaritoneSettingsScope.MAX_FALL_HEIGHT_NO_WATER_LIMIT; drop++) {
                if (solid.test(side.below(drop + 1))) {
                    supported = true;
                    break;
                }
            }
            if (!supported) return false;
        }
        return true;
    }

    private boolean supportedRelay(BlockPos feet) {
        return supportedRelay(feet, cell -> {
            if (!isLoaded(cell)) return false;
            var state = client.level.getBlockState(cell);
            return state.getFluidState().isEmpty() && !PickupTerrain.hazard(state)
                    && state.isCollisionShapeFullBlock(client.level, cell);
        });
    }

    static boolean canReapproach(BlockPos feet, BlockPos previous) {
        return previous.getY() == feet.getY() + 1 && previous.below().distManhattan(feet) == 1;
    }

    static Direction preferredCanopyExit(BlockPos start, java.util.function.Predicate<BlockPos> leaf,
                                         java.util.function.Predicate<BlockPos> supported,
                                         java.util.function.Predicate<BlockPos> walkOut) {
        for (var dir : Direction.Plane.HORIZONTAL) {
            var step = start.relative(dir).below();
            if (leaf.test(step) && leaf.test(step.below()) && supported.test(step) && walkOut.test(step))
                return dir;
        }
        return null;
    }

    private boolean dryWalkOut(BlockPos step) {
        for (var side : Direction.Plane.HORIZONTAL) {
            var next = step.relative(side);
            if (!homeTravelAllowed(next.above()) || !homeTransitClear(next.above())) continue;
            for (int drop = 0; drop <= BaritoneSettingsScope.MAX_FALL_HEIGHT_NO_WATER_LIMIT; drop++) {
                var feet = next.below(drop);
                if (!homeTravelAllowed(feet) || !homeTransitClear(feet) || !homeTravelAllowed(feet.below())) break;
                if (!client.level.getBlockState(feet.below()).is(BlockTags.LEAVES)
                        && standable(toPoint(feet)) && PickupTerrain.walkable(client, toPoint(feet))) return true;
            }
        }
        return false;
    }

    static boolean preferLowerLeaf(BlockPos start, BlockPos current, BlockPos option) {
        if (option.getY() >= start.getY() || horizontalDistanceSq(start, option) > 16L * 16L) return false;
        return current == null || option.getY() < current.getY() || (option.getY() == current.getY()
                && option.distSqr(start) < current.distSqr(start));
    }

    private boolean naturalSupport(BlockPos feet) {
        var floor = feet.below();
        if (!homeTravelAllowed(floor) || !homeTravelAllowed(feet)
                || !homeTransitClear(feet) || !homeTransitClear(feet.above())) return false;
        var support = client.level.getBlockState(floor);
        return support.is(BlockTags.LEAVES) && support.getFluidState().isEmpty()
                && support.isCollisionShapeFullBlock(client.level, floor)
                && !support.getValueOrElse(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true)
                && !protection.previewHarvestTarget(floor, true).protectedCell();
    }

    static BlockPos lowerCanopyStep(BlockPos start, Set<BlockPos> rejected,
                                     java.util.function.Predicate<BlockPos> clear,
                                     java.util.function.Predicate<BlockPos> support) {
        // Only cardinal steps with known dry support and full head clearance.
        // Never authorize a free fall, even if a lower ledge is visible.
        for (var dir : Direction.Plane.HORIZONTAL) {
            BlockPos step = start.relative(dir).below();
            if (!rejected.contains(step) && clear.test(step) && clear.test(step.above())
                    && clear.test(step.above(2)) && support.test(step.below())) return step;
        }
        return null;
    }

    static BlockPos clearedCanopyStance(BlockPos feet, Set<BlockPos> cleared, Set<BlockPos> rejected,
                                        java.util.function.Predicate<BlockPos> stable) {
        for (var dir : Direction.Plane.HORIZONTAL) {
            BlockPos step = feet.relative(dir).below();
            if (cleared.contains(step) && !rejected.contains(step) && stable.test(step)) return step;
        }
        return null;
    }

    static boolean canopyLanding(BlockPos feet, BlockPos cut, java.util.function.Predicate<BlockPos> clear,
                                 java.util.function.Predicate<BlockPos> floor) {
        if (feet.below().distManhattan(cut) != 1 || cut.getY() != feet.getY() - 1
                || !clear.test(cut.above()) || !clear.test(cut.above(2))) return false;
        for (int drop = 1; drop <= BaritoneSettingsScope.MAX_FALL_HEIGHT_NO_WATER_LIMIT; drop++) {
            BlockPos below = cut.below(drop);
            if (floor.test(below)) return true;
            if (!clear.test(below)) break;
        }
        return false;
    }

    static BlockPos nextPrune(BlockPos base, java.util.function.Predicate<BlockPos> leaf,
                              java.util.function.Predicate<BlockPos> clear) {
        BlockPos first = null;
        for (int h : new int[]{1,2,0}) {
            var cell = base.above(h);
            if (leaf.test(cell)) {
                if (first == null) first = cell;
            } else if (!clear.test(cell)) return null;
        }
        return first;
    }

    private boolean naturalLeaf(BlockPos p) {
        if (!homeTravelAllowed(p)) return false;
        var state = client.level.getBlockState(p);
        return state.is(BlockTags.LEAVES) && state.getFluidState().isEmpty()
                && !state.getValueOrElse(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true);
    }

    // Only prune a natural adjacent leaf with an observed landing. Never cut the
    // support under the player. The next search must still prove a real HOME.
    private boolean cutCanopyStep(BlockPos player, BlockPos cell) {
        var owner = tokenSupplier.get();
        if (owner == null || owner.taskId() == null || !client.player.onGround() || world.isGuiOpen()
                || !client.isWindowActive() || world.isManualInputDown() || nativeNav.isActive()
                || !homeTravelAllowed(cell) || !world.miningAllowed(cell)
                || client.player.getBoundingBox().move(0, -.05, 0).intersects(new net.minecraft.world.phys.AABB(cell))
                || world.hasHostileThreat()) return false;
        var base = cell.atY(player.getY() - 1);
        if (!cell.equals(nextPrune(base, this::naturalLeaf, p -> homeTravelAllowed(p) && homeTransitClear(p)))) return false;
        var state = client.level.getBlockState(cell);
        if (!state.is(BlockTags.LEAVES) || state.getValueOrElse(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true)
                || !state.getFluidState().isEmpty()
                || !canopyLanding(player, base, p -> homeTravelAllowed(p) && (homeTransitClear(p)
                        || p.getY() > base.getY() && naturalLeaf(p)),
                p -> homeTravelAllowed(p) && client.level.getBlockState(p).isCollisionShapeFullBlock(client.level, p)
                        && !PickupTerrain.hazard(client.level.getBlockState(p)) && client.level.getFluidState(p).isEmpty())
                || protection.inspectHarvestTarget(cell, true).protectedCell()) return false;
        for (var side : Direction.values()) {
            var adjacent = cell.relative(side);
            if (!isLoaded(adjacent) || !client.level.getFluidState(adjacent).isEmpty()) return false;
        }
        var hit = world.miningHit(cell);
        if (hit == null || !owner.equals(tokenSupplier.get())) return false;
        if (!client.player.getMainHandItem().isEmpty()) {
            var inv = client.player.getInventory();
            int empty = 0;
            while (empty < 9 && !inv.getItem(empty).isEmpty()) empty++;
            if (empty == 9) return false;
            long swap = Flight.attempt("UniversalGoalExecution.setSelectedSlot", "slot", empty);
            inv.setSelectedSlot(empty);
            Flight.returned("UniversalGoalExecution.setSelectedSlot", swap);
        }
        long aim = Flight.attempt("UniversalGoalExecution.lookAt");
        boolean aligned = turnForMining(hit.getLocation());
        Flight.returned("UniversalGoalExecution.lookAt", aim);
        // Keep the pending cut, but revalidate the landing, ownership and hit next tick.
        if (!aligned) return true;
        String action = breaking ? "UniversalGoalExecution.onPlayerDamageBlock" : "UniversalGoalExecution.clickBlock";
        long call = Flight.attempt(action, "block", cell, "face", hit.getDirection());
        var controller = baritone.getPlayerContext().playerController();
        if (breaking) controller.onPlayerDamageBlock(cell, hit.getDirection());
        else controller.clickBlock(cell, hit.getDirection());
        breaking = true;
        Flight.returned(action, call);
        return true;
    }

    // A survey has no HOME semantics. Only move toward new evidence at the
    // loaded frontier on a bounded, bidirectional, non-editing walking graph.
    private BlockPos surveyFrontier(BlockPos start) {
        if (!stableTransit(start)) return null;
        var seen = new java.util.HashSet<BlockPos>();
        var queue = new java.util.ArrayDeque<BlockPos>();
        queue.add(start);
        seen.add(start);
        while (!queue.isEmpty() && seen.size() <= 256) {
            BlockPos from = queue.removeFirst();
            for (Direction side : Direction.Plane.HORIZONTAL) {
                if (!from.equals(start) && !rejectedHomeCells.contains(from)
                        && horizontalDistanceSq(stabilizationOrigin, from) > horizontalDistanceSq(stabilizationOrigin, start)
                        && !isLoaded(from.relative(side, 3))) return from;
                BlockPos next = from.relative(side);
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos to = next.above(dy);
                    if (horizontalDistanceSq(stabilizationOrigin, to) > 24L * 24L || seen.contains(to)
                            || !stableTransit(to) || (dy != 0 && !homeTransitClear((dy > 0 ? from : to).above(2)))) continue;
                    seen.add(to);
                    queue.add(to);
                }
            }
        }
        return null;
    }

    static boolean canopyTransitCell(BlockPos from, BlockPos to, BlockPos cell) {
        if (from == null || to == null || from.getY() != to.getY() + 1
                || from.below().distManhattan(to) != 1) return false;
        return cell.equals(from) || cell.equals(to) || cell.equals(to.above());
    }

    private boolean surveyTransit(BlockPos pos) {
        // During the step the feet briefly occupy the air above the destination.
        // Recheck the two actual supports, never substitute this test for HOME registration.
        BlockPos to = homeDestination == null ? null : blockPos(homeDestination);
        if (!canopyTransitCell(originAnchor, to, pos)) return stableTransit(pos);
        if (!homeTravelAllowed(pos) || !homeTransitClear(pos) || !homeTransitClear(pos.above())
                || !homeTravelAllowed(to.above(2)) || !homeTransitClear(to.above(2))) return false;
        for (var feet : List.of(originAnchor, to)) {
            var floor = feet.below();
            if (!homeTravelAllowed(floor)) return false;
            var state = client.level.getBlockState(floor);
            if (!state.is(BlockTags.LEAVES)) return stableTransit(pos);
            if (!state.getFluidState().isEmpty() || !state.isCollisionShapeFullBlock(client.level, floor)
                    || state.getValueOrElse(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true)
                    || protection.previewHarvestTarget(floor, true).protectedCell()) return false;
            // A distant gap beside the route excludes an anchor but is not on this single step.
            boolean[] sideGap = {false};
            if (!world.isSafeAnchor(feet, reason -> sideGap[0] = "UNSAFE_LEDGE".equals(reason))
                    && !sideGap[0]) return false;
        }
        return true;
    }

    private boolean stableTransit(BlockPos pos) {
        if (!homeTravelAllowed(pos) || !homeTransitClear(pos) || !homeTransitClear(pos.above())) return false;
        BlockPos floor = pos.below();
        var support = client.level.getBlockState(floor);
        return support.isCollisionShapeFullBlock(client.level, floor) && support.getFluidState().isEmpty()
                && !PickupTerrain.hazard(support) && world.isSafeAnchor(pos, null);
    }

    private boolean homeTravelAllowed(BlockPos cell) {
        if (!isLoaded(cell) || protection.isProtectedForTravel(cell)) return false;
        String dimension = client.level.dimension().identifier().toString();
        return knowledge == null || (!knowledge.isInsideProtectedZone(dimension, cell)
                && !knowledge.isInsideProtectedZone(dimension, cell.below()));
    }

    // Before the first anchor only, there is no return obligation to the spawn
    // canopy. Match the no-damage descent bound of the native movement scope.
    // The destination still needs a verified floor and actual grounded arrival.
    private BlockPos findInitialHome(BlockPos start) {
        surveyedStances = 0;
        BlockPos tier1 = findInitialHomeBounded(start, 16, 20, 36, 1536);
        if (tier1 != null) return tier1;
        // Tier 2 fallback: wider radius for sprawling canopies/snowy mountain ridges while preserving
        // the exact zero-damage <=3 block dry descent invariant (never jumps off >3-block cliffs!).
        return findInitialHomeBounded(start, 36, 40, 72, 4096);
    }

    private boolean homeTransitClear(BlockPos pos) {
        if (clear(toPoint(pos))) return true;
        if (!isLoaded(pos)) return false;
        BlockState s = client.level.getBlockState(pos);
        // Allow transiting across vanilla non-powder snow layers (e.g. snowy mountain spawns);
        // actual HOME selection still requires world.isHomeCandidate(cell) with sturdy dry ground.
        return s.is(Blocks.SNOW) && s.getFluidState().isEmpty()
                && s.getCollisionShape(client.level, pos).max(Direction.Axis.Y) <= 0.5;
    }

    static double initialHomeScore(int distSq, boolean clearHeadroom2, boolean canSeeSky, int openNeighbors) {
        return (canSeeSky ? 3.0 : 0.0)
                + (clearHeadroom2 ? 2.0 : 0.0)
                + Math.min(4, Math.max(0, openNeighbors)) * 0.5
                - Math.sqrt(Math.max(0, distSq)) * 0.6;
    }

    private BlockPos findInitialHomeBounded(BlockPos start, int maxHoriz, int maxVert, int maxDepth, int maxNodes) {
        BlockPos[] best = {null};
        double[] bestScore = {Double.NEGATIVE_INFINITY};
        int[] candidatesFound = {0};
        int[] extraNodesAfterFirst = {0};
        long maxHorizSq = (long) maxHoriz * maxHoriz;
        BlockPos.breadthFirstTraversal(start, maxDepth, maxNodes, (from, enqueue) -> {
            for (var dir : Direction.Plane.HORIZONTAL) {
                BlockPos next = from.relative(dir);
                enqueue.accept(next);
                if (homeTransitClear(from.above(2))) enqueue.accept(next.above());
                if (!homeTransitClear(next.above())) continue;
                BlockPos through = next;
                for (int drop = 1; drop <= BaritoneSettingsScope.MAX_FALL_HEIGHT_NO_WATER_LIMIT; drop++) {
                    if (!homeTransitClear(through) || !homeTravelAllowed(through)) break;
                    through = through.below();
                    enqueue.accept(through);
                }
            }
            // Diagonal flat/step-down transit for narrow mountain ridges and spruce canopies.
            for (int dx : new int[]{-1, 1}) {
                for (int dz : new int[]{-1, 1}) {
                    BlockPos sideA = from.offset(dx, 0, 0);
                    BlockPos sideB = from.offset(0, 0, dz);
                    if (homeTransitClear(sideA) && homeTransitClear(sideA.above())
                            && homeTransitClear(sideB) && homeTransitClear(sideB.above())) {
                        BlockPos diag = from.offset(dx, 0, dz);
                        enqueue.accept(diag);
                        if (homeTransitClear(from.above(2))) {
                            enqueue.accept(diag.above());
                        }
                        if (homeTransitClear(diag) && homeTransitClear(diag.above())) {
                            enqueue.accept(diag.below());
                        }
                    }
                }
            }
        }, cell -> {
            if (candidatesFound[0] > 0 && ++extraNodesAfterFirst[0] > 64) {
                return BlockPos.TraversalNodeStatus.STOP;
            }
            if (horizontalDistanceSq(start, cell) > maxHorizSq || Math.abs(start.getY() - cell.getY()) > maxVert
                    || !homeTravelAllowed(cell)) return BlockPos.TraversalNodeStatus.SKIP;
            surveyedStances++;
            if (cell.equals(start)) return BlockPos.TraversalNodeStatus.ACCEPT;
            // Wade through shallow source water with headroom, air and solid support.
            // Water is transit only; no underwater navigation or water landing is inferred.
            if (client.level.getBlockState(cell).is(Blocks.WATER)
                    && PickupTerrain.walkable(client, toPoint(cell)) && homeTransitClear(cell.above()))
                return BlockPos.TraversalNodeStatus.ACCEPT;
            BlockPos floor = cell.below();
            var support = client.level.getBlockState(floor);
            if (support.is(BlockTags.LEAVES)) {
                if (!support.getFluidState().isEmpty() || !support.isCollisionShapeFullBlock(client.level, floor)
                        || !homeTransitClear(cell) || !homeTransitClear(cell.above())) return BlockPos.TraversalNodeStatus.SKIP;
                if (preferLowerLeaf(start, lowestLeaf, cell) && !rejectedHomeCells.contains(cell)
                        && !support.getValueOrElse(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true)
                        && supportedRelay(cell))
                    lowestLeaf = cell.immutable();
                return BlockPos.TraversalNodeStatus.ACCEPT;
            }
            if (support.is(Blocks.SNOW) || client.level.getBlockState(cell).is(Blocks.SNOW)) {
                return homeTransitClear(cell) && homeTransitClear(cell.above())
                        && !support.getCollisionShape(client.level, floor).isEmpty()
                        && !PickupTerrain.hazard(support)
                        ? BlockPos.TraversalNodeStatus.ACCEPT : BlockPos.TraversalNodeStatus.SKIP;
            }
            if (!standable(toPoint(cell)) || !PickupTerrain.walkable(client, toPoint(cell)))
                return BlockPos.TraversalNodeStatus.SKIP;
            if (rejectedHomeCells.contains(cell) || !world.isHomeCandidate(cell))
                return BlockPos.TraversalNodeStatus.ACCEPT;
            boolean headroom2 = isLoaded(cell.above(2)) && clear(toPoint(cell.above(2)));
            boolean sky = client.level.canSeeSky(cell.above());
            int openNeighbors = 0;
            for (var dir : Direction.Plane.HORIZONTAL) {
                BlockPos adj = cell.relative(dir);
                if (isLoaded(adj) && clear(toPoint(adj)) && clear(toPoint(adj.above()))) openNeighbors++;
            }
            double score = initialHomeScore((int) start.distSqr(cell), headroom2, sky, openNeighbors);
            if (score > bestScore[0]) {
                bestScore[0] = score;
                best[0] = cell.immutable();
            }
            if (++candidatesFound[0] >= 8) {
                return BlockPos.TraversalNodeStatus.STOP;
            }
            return BlockPos.TraversalNodeStatus.ACCEPT;
        });
        return best[0];
    }

    @Override public StepTickResult returnHome(long tick) {
        currentTick = tick;
        BlockPos home = world.recordedHome();
        if (home == null) return StepTickResult.failed("HOME_UNAVAILABLE");
        if (returnStarted < 0) {
            returnStarted = tick;
            returnRelays.clear();
            triedHomeLinks.clear();
            underOpenSky = false;
            nextExitProbe = tick;
            landingDeadline = -1;
            returnAscent.reset();
            returnAscentStartY = Integer.MIN_VALUE;
            returnWaypoints.clear();
            for (var wp : loopTrail.snapshot()) returnWaypoints.addLast(fromWaypoint(wp));
            // Stair history is a repair index, not a second reverse itinerary.
            // Appending it would replay the same ascent once for each representation.
        }
        if (hurdlePlan != null && tickHurdle(tick)) return StepTickResult.RUNNING;
        if (excavationLanding != null) {
            tickExcavation(null, tick);
            if (excavationLanding == null && returnAscentStartY != Integer.MIN_VALUE
                    && ascentReopensHomeRoute(returnAscentStartY, client.player.blockPosition().getY(), home.getY())) {
                directHomeRouteFailed = false;
                returnAscentStartY = Integer.MIN_VALUE;
            }
            return StepTickResult.RUNNING;
        }
        if (nativeNav.isActive()) {
            var result = nativeNav.tick(tick);
            if (result == NativeBaritoneNavigator.Result.FAILED && directHomeRoute) directHomeRouteFailed = true;
            if (result == NativeBaritoneNavigator.Result.REACHED && !directHomeRoute) {
                nativeNav.reachedHomeRelay(client.player.blockPosition(), home,
                        client.player.onGround() && !client.player.isInWater());
                directHomeRouteFailed = false;
            }
            return StepTickResult.RUNNING;
        }
        BlockPos player = client.player.blockPosition();
        returnAscent.observe(player.getY(), client.player.onGround() && !client.player.isInWater());
        boolean safeHome = world.isHomeCandidate(home);
        if (safeHome && home.equals(player) && client.player.onGround()) {
            boolean busy = baritone.getPathingBehavior().isPathing()
                    || baritone.getCustomGoalProcess().isActive() || baritone.getMineProcess().isActive();
            return homeArrival.observe(true, busy) ? StepTickResult.COMPLETED : StepTickResult.RUNNING;
        }
        homeArrival.observe(false, false);
        if (tick - returnStarted > 2400) return StepTickResult.failed("RETURN_HOME_TIMEOUT");
        // A cancelled leg may finish while falling. Do not consume the
        // remaining trail, or reject every ascent, from an airborne snapshot.
        if (!client.player.onGround() && !client.player.isInWater()) {
            if (landingDeadline < 0) landingDeadline = tick + 20;
            if (tick < landingDeadline) return StepTickResult.RUNNING;
        } else landingDeadline = -1;
        originAnchor = null;
        boolean sky = isLoaded(player) && client.level.canSeeSky(player.above());
        if (sky && !underOpenSky) directHomeRouteFailed = false;
        underOpenSky = sky;
        if (safeHome && !directHomeRouteFailed) {
            if (tryObstacleTraversal(home, tick)) { directHomeRoute = false; return StepTickResult.RUNNING; }
            directHomeRoute = true;
            if (startHomeLeg("GOAL_RETURN_HOME", home, tick)) return StepTickResult.RUNNING;
            directHomeRouteFailed = true;
        }
        directHomeRoute = false;
        discardRetracedTail(player, returnWaypoints);
        if (safeHome && tick >= nextExitProbe && client.player.onGround() && !client.player.isInWater()
                && triedHomeLinks.size() < 12 && home.getY() > player.getY()) {
            nextExitProbe = tick + 20;
            var link = cheaperHomeLink(player, home, sky);
            if (link != null) {
                triedHomeLinks.add(link);
                log.info("MCAICORE return_link from={} to={} sky={}", player.toShortString(), link.toShortString(), sky);
                if (startHomeLeg("GOAL_RETRACE_HOME", link, tick)) return StepTickResult.RUNNING;
            }
        }
        while (!returnWaypoints.isEmpty()) {
            BlockPos waypoint = returnWaypoints.removeLast();
            if (!retraceAllowed(home, player, waypoint)) continue;
            if (waypoint.distSqr(player) > 4 && startRetraceLeg("GOAL_RETRACE_HOME", waypoint, tick)) {
                return StepTickResult.RUNNING;
            }
        }
        // Reconnect to a higher recorded stair, even when the distant HOME is
        // temporarily unavailable. Arrival still needs the original verified HOME.
        BlockPos reconnect = reconnectStair(player, stairHistory, p -> isLoaded(p) && standable(toPoint(p))
                && homeTravelAllowed(p) && !blockCooldowns.isOnCooldown(p, tick));
        if (canResumeAscent(home.getY() - player.getY(), returnAscent.attempts, safeHome, reconnect != null)
                && startExcavation(null, tick, reconnect != null ? reconnect : home)) {
            if (returnAscentStartY == Integer.MIN_VALUE) returnAscentStartY = player.getY();
            returnAscent.attempts++;
            return StepTickResult.RUNNING;
        }
        if (safeHome && returnRelays.size() < 12 && (client.player.onGround() || client.player.isInWater())) {
            BlockPos relay = returnRelay(player, home, returnRelays, p -> homeTravelAllowed(p)
                    && standable(toPoint(p)) && world.validateHomeGround(p, true) == null
                    && !blockCooldowns.isOnCooldown(p, tick) && PickupTerrain.walkable(client, toPoint(p)));
            if (relay != null) {
                returnRelays.add(relay);
                startHomeLeg("GOAL_RETRACE_HOME", relay, tick);
                return StepTickResult.RUNNING;
            }
        }
        // A stationary obstruction or nearby mob can temporarily invalidate the anchor.
        if (!safeHome && isLoaded(home) && tick - returnStarted < 180) return StepTickResult.RUNNING;
        if (!safeHome) world.isSafeAnchor(home, reason -> log.info("MCAICORE return_anchor_rejected reason={}", reason));
        return StepTickResult.failed("RETURN_HOME_ROUTE_FAILED:" + nativeNav.failureOr(
                safeHome ? "NO_SAFE_ASCENT" : "HOME_UNSAFE"));
    }

    static BlockPos returnRelay(BlockPos feet, BlockPos home, Set<BlockPos> tried,
                                java.util.function.Predicate<BlockPos> valid) {
        BlockPos best = null;
        double distance = feet.distSqr(home);
        for (int r : new int[]{6, 4, 2}) {
            for (int dx = -r; dx <= r; dx += r) for (int dz = -r; dz <= r; dz += r) {
                if (dx == 0 && dz == 0) continue;
                for (int dy : new int[]{1, 0, -1, 2}) {
                    var p = feet.offset(dx, dy, dz);
                    if (p.equals(home) || p.distSqr(home) >= distance || tried.contains(p) || !valid.test(p)) continue;
                    best = p;
                    distance = p.distSqr(home);
                }
            }
            if (best != null) break;
        }
        return best;
    }

    // Charge unsuccessful or sideways digs. A new dry landing earns back at most
    // one attempt per new level. Retracing the same steps earns nothing.
    static final class AscentBudget {
        private int highestY = Integer.MIN_VALUE;
        int attempts;

        void observe(int y, boolean dryLanding) {
            if (!dryLanding || y <= highestY) return;
            if (highestY != Integer.MIN_VALUE) attempts = Math.max(0, attempts - (y - highestY));
            highestY = y;
        }

        void reset() {
            highestY = Integer.MIN_VALUE;
            attempts = 0;
        }
    }

    static boolean canResumeAscent(int remainingRise, int attempts, boolean safeHome, boolean knownStair) {
        // A two-block lip still needs two verified steps. CALC_FAILED is not evidence
        // of a walkable surface; retain the bounded ascent until reaching its level.
        return remainingRise > 0 && attempts < 24 && (safeHome || knownStair);
    }

    static boolean ascentReopensHomeRoute(int startY, int currentY, int homeY) {
        // Probe the direct route after each of the final steps, only on an actual rise.
        return currentY > startY && (currentY - startY >= 3 || homeY - currentY < 3);
    }

    static boolean retraceAllowed(BlockPos home, BlockPos player, BlockPos point) {
        return home.getY() - player.getY() < 3 || point.getY() >= player.getY() - 3;
    }

    static void discardRetracedTail(BlockPos player, ArrayDeque<BlockPos> waypoints) {
        // A failed direct route may still have carried us past several milestones.
        // Consume through the oldest one reached or passed on this floor.
        for (var point : waypoints) {
            if (point.distSqr(player) > 16) continue;
            while (!point.equals(waypoints.removeLast())) { }
            return;
        }
    }

    // Compare walking an existing link with opening a two-block-high stair
    // for the same elevation. Distances are in walking-block equivalents.
    static double linkSaving(BlockPos feet, BlockPos home, BlockPos link) {
        int rise = link.getY() - feet.getY();
        if (rise < 0 || link.getY() > home.getY()) return Double.NEGATIVE_INFINITY;
        double approach = Math.sqrt(feet.distSqr(link));
        double detour = approach + Math.sqrt(link.distSqr(home)) - Math.sqrt(feet.distSqr(home));
        return 4.0 * rise - detour;
    }

    private BlockPos cheaperHomeLink(BlockPos feet, BlockPos home, boolean sky) {
        BlockPos best = null;
        double saving = 0;
        for (var link : stairHistory) {
            if (link.distSqr(feet) > 144 || link.getY() <= feet.getY() || triedHomeLinks.contains(link)) continue;
            double score = linkSaving(feet, home, link);
            if (score > saving && validHomeLink(link)) { saving = score; best = link; }
        }
        // Check the lip of an opening without searching unloaded columns.
        if (sky || home.getY() - feet.getY() <= 24) {
            for (int dx = -4; dx <= 4; dx += 2) for (int dz = -4; dz <= 4; dz += 2) {
                var column = feet.offset(dx,0,dz);
                if (!isLoaded(column)) continue;
                int y = client.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column.getX(), column.getZ());
                if (y < feet.getY() || y > feet.getY()+4) continue;
                var lip = column.atY(y);
                if (lip.equals(feet) || triedHomeLinks.contains(lip) || lip.distSqr(home) >= feet.distSqr(home)) continue;
                double score = linkSaving(feet, home, lip) + 2;
                if (score > saving && validHomeLink(lip) && client.level.canSeeSky(lip)) {
                    saving = score;
                    best = lip;
                }
            }
        }
        return best;
    }

    private boolean validHomeLink(BlockPos link) {
        return ExecutionBounds.contains(world.recordedHome(), link) && homeTravelAllowed(link)
                && world.validateHomeGround(link, true) == null && PickupTerrain.dryStandable(client,toPoint(link))
                && !blockCooldowns.isOnCooldown(link, currentTick);
    }

    static BlockPos reconnectStair(BlockPos feet, List<BlockPos> history, java.util.function.Predicate<BlockPos> valid) {
        return history.stream().filter(p -> p.getY() >= feet.getY() + 2 && p.distSqr(feet) <= 144)
                .filter(valid).min(Comparator.comparingDouble(feet::distSqr)).orElse(null);
    }

    private void releaseHurdleKeys() {
        if (hurdleKeysHeld) {
            baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_FORWARD, false);
            baritone.getInputOverrideHandler().setInputForceState(Input.SPRINT, false);
            baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, false);
            hurdleKeysHeld = false;
        }
    }

    private boolean tickHurdle(long tick) {
        HurdlePlan plan = hurdlePlan;
        if (plan == null) return false;
        if (client.player == null || client.level == null || !plan.owner().equals(tokenSupplier.get())
                || world.isGuiOpen()
                || !ExecutionBounds.contains(world.recordedHome(), client.player.blockPosition())
                || client.player.getFoodData().getFoodLevel() <= 6
                || !hurdleCorridorSafe(plan.wall(), plan.dx(), plan.dz())
                || tick - plan.startedTick() > 55) {
            if (plan.approachActive() && nativeNav.isActive()
                    && "GOAL_HURDLE_APPROACH".equals(nativeNav.activeLeg().purpose()))
                nativeNav.cancelSafe("HURDLE_ABORTED");
            releaseHurdleKeys();
            hurdlePlan = null;
            return false;
        }
        if (plan.approachActive()) {
            if (nativeNav.isActive()) {
                var navRes = nativeNav.tick(tick);
                if (navRes == NativeBaritoneNavigator.Result.MOVING) {
                    idleTracker.active(tick);
                    return true;
                }
                if (navRes == NativeBaritoneNavigator.Result.FAILED) {
                    hurdlePlan = null;
                    return false;
                }
            }
            plan = new HurdlePlan(plan.owner(), plan.wall(), plan.beyond(),
                    plan.dx(), plan.dz(), tick, false, false);
            hurdlePlan = plan;
        }
        double px = client.player.getX(), pz = client.player.getZ();
        double distToFace = ObstacleTraversal.distanceToNearFace(
                px, pz, plan.wall().getX(), plan.wall().getZ(), plan.dx(), plan.dz());
        double pastFar = ObstacleTraversal.distancePastFarFace(
                px, pz, plan.wall().getX(), plan.wall().getZ(), plan.dx(), plan.dz());
        double lateral = ObstacleTraversal.lateralOffset(
                px, pz, plan.wall().getX(), plan.wall().getZ(), plan.dx(), plan.dz());
        if ((plan.jumped() || pastFar >= 0.35) && client.player.onGround()) {
            releaseHurdleKeys();
            hurdlePlan = null;
            return false;
        }
        if (!plan.jumped() && (lateral > 0.85 || distToFace < 0.20)) {
            releaseHurdleKeys();
            hurdlePlan = null;
            return false;
        }
        double tx = plan.beyond().getX() + 0.5 - px;
        double tz = plan.beyond().getZ() + 0.5 - pz;
        client.player.setYRot((float) Math.toDegrees(Math.atan2(-tx, tz)));
        baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_FORWARD, true);
        baritone.getInputOverrideHandler().setInputForceState(Input.SPRINT, true);
        hurdleKeysHeld = true;
        var vel = client.player.getDeltaMovement();
        double hSpeed = Math.hypot(vel.x, vel.z);
        boolean shouldJump = !plan.jumped() && client.player.onGround()
                && distToFace <= 1.35 && distToFace >= 0.40 && hSpeed >= 0.14;
        baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, shouldJump);
        if (shouldJump) {
            hurdlePlan = new HurdlePlan(plan.owner(), plan.wall(), plan.beyond(),
                    plan.dx(), plan.dz(), plan.startedTick(), true, false);
        }
        idleTracker.active(tick);
        return true;
    }

    // The approach can take many ticks. A landing that was clear when selected can
    // disappear before takeoff. Re-check the whole corridor before issuing input.
    private boolean hurdleCorridorSafe(BlockPos wall, int dx, int dz) {
        for (int i = -2; i <= 2; i++) {
            BlockPos feet = i == 0 ? wall.above() : wall.offset(i * dx, 0, i * dz);
            if (!isLoaded(feet) || !ExecutionBounds.contains(world.recordedHome(), feet)
                    || protection.isProtectedForTravel(feet) || !PickupTerrain.walkable(client, toPoint(feet))
                    || !clear(toPoint(feet)) || !clear(toPoint(feet.above()))
                    || (Math.abs(i) < 2 && !clear(toPoint(feet.above(2))))) return false;
        }
        return true;
    }

    private int measureDetourHalfWidth(BlockPos wall, int dx, int dz) {
        int left = 5, right = 5;
        for (int s = 1; s <= 4; s++) {
            BlockPos l = wall.offset(s * -dz, 0, s * dx);
            if (left == 5 && isLoaded(l) && standable(toPoint(l)) && !protection.isProtectedForTravel(l)) left = s;
            BlockPos r = wall.offset(s * dz, 0, s * -dx);
            if (right == 5 && isLoaded(r) && standable(toPoint(r)) && !protection.isProtectedForTravel(r)) right = s;
        }
        return Math.min(left, right);
    }

    // Evaluates cost-based obstacle traversal across a blocking 1-block-tall solid barrier:
    // prefers a clean single-jump direct hurdle over stepping onto the barrier or wide detouring.
    private boolean tryObstacleTraversal(BlockPos destination, long tick) {
        var owner = tokenSupplier.get();
        if (owner == null || owner.taskId() == null) return false;
        BlockPos from = client.player.blockPosition();
        int dx = destination.getX() - from.getX(), dz = destination.getZ() - from.getZ();
        int length = Math.max(Math.abs(dx), Math.abs(dz));
        if (length < 5 || length > 32 || Math.min(Math.abs(dx), Math.abs(dz)) > 2
                || destination.getY() != from.getY() || !client.player.onGround()) return false;
        int x = Math.abs(dx) >= Math.abs(dz) ? Integer.signum(dx) : 0;
        int z = Math.abs(dx) >= Math.abs(dz) ? 0 : Integer.signum(dz);
        for (int i = 1; i < length - 1; i++) {
            BlockPos wall = from.offset(i * x, 0, i * z);
            BlockPos before = wall.offset(-x, 0, -z);
            BlockPos runway = wall.offset(-2 * x, 0, -2 * z);
            BlockPos beyond = wall.offset(x, 0, z);
            if (!isLoaded(wall) || !isLoaded(beyond)) return false;
            if (standable(toPoint(wall))) continue;
            // A protected ore cannot be harvested; crossing over it under no-break/no-place is safe.
            if (gatherSource != null && isOre(gatherSource) && matchesGatherBlock(wall, gatherSource)
                    && !protection.previewHarvestTarget(wall, configSupplier.get().protectStructures()).protectedCell())
                return false;
            var wallShape = client.level.getBlockState(wall).getCollisionShape(client.level, wall);
            if (wallShape.isEmpty() || wallShape.max(Direction.Axis.Y) > 1.0) return false;
            Point top = toPoint(wall.above());
            int detourHalfWidth = measureDetourHalfWidth(wall, x, z);
            boolean landingSafe = standable(toPoint(beyond)) && PickupTerrain.walkable(client, toPoint(beyond))
                    && !protection.isProtectedForTravel(beyond) && ExecutionBounds.contains(world.recordedHome(), beyond);
            boolean canStepOver = landingSafe && standable(top) && clear(top.offset(0, 1, 0))
                    && clear(top.offset(-x, 1, -z))
                    && PickupTerrain.walkable(client, top) && !protection.isProtectedForTravel(wall.above())
                    && ExecutionBounds.contains(world.recordedHome(), wall) && !triedSteps.contains(before);
            boolean canDirectHurdle = landingSafe
                    && client.player.getFoodData().getFoodLevel() > 6 && !world.isGuiOpen()
                    && hurdleCorridorSafe(wall, x, z);
            var strategy = ObstacleTraversal.chooseStrategy(
                    detourHalfWidth, canDirectHurdle, canStepOver, triedHurdles.contains(before));
            if (strategy == ObstacleTraversal.Strategy.DIRECT_HURDLE) {
                triedHurdles.add(before.immutable());
                double distToFace = ObstacleTraversal.distanceToNearFace(
                        client.player.getX(), client.player.getZ(), wall.getX(), wall.getZ(), x, z);
                double lateral = ObstacleTraversal.lateralOffset(
                        client.player.getX(), client.player.getZ(), wall.getX(), wall.getZ(), x, z);
                boolean needsApproach = distToFace > 3.5 || distToFace < 1.5 || lateral > 0.35;
                if (needsApproach) {
                    Point runwayPt = toPoint(runway);
                    if (!nativeNav.startLeg("GOAL_HURDLE_APPROACH", List.of(runwayPt), runwayPt::equals, tick, 60)) {
                        return false;
                    }
                }
                hurdlePlan = new HurdlePlan(owner, wall.immutable(), beyond.immutable(),
                        x, z, tick, false, needsApproach);
                return true;
            }
            if (strategy == ObstacleTraversal.Strategy.STEP_OVER) {
                triedSteps.add(before.immutable());
                safeStep = wall.above().immutable();
                return nativeNav.startLeg("GOAL_STEP_OVER", List.of(top), top::equals, tick, 60);
            }
            return false;
        }
        return false;
    }

    private boolean startHomeLeg(String purpose, BlockPos destination, long tick) {
        Point goal = toPoint(destination);
        return nativeNav.startLeg(purpose, List.of(goal), goal::equals, tick, C4SegmentedRoute.PLANNING_TIMEOUT);
    }

    private boolean startRetraceLeg(String purpose, BlockPos waypoint, long tick) {
        if (startHomeLeg(purpose, waypoint, tick)) return true;
        var goals = new ArrayList<Point>();
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos adj = waypoint.relative(d);
            if (isLoaded(adj) && ExecutionBounds.contains(world.recordedHome(), adj)
                    && standable(toPoint(adj)) && !protection.isProtectedForTravel(adj)) {
                goals.add(toPoint(adj));
            }
        }
        return !goals.isEmpty() && nativeNav.startLeg(purpose, goals, goals::contains,
                tick, C4SegmentedRoute.PLANNING_TIMEOUT);
    }

    static void recordSupplyTravel(LoopErasedTrail trail, BlockPos home, BlockPos feet, boolean groundedDry,
                                   java.util.function.Predicate<BlockPos> safe) {
        if (home != null && groundedDry && ExecutionBounds.contains(home, feet) && safe.test(feet))
            trail.observe(toWaypoint(home), toWaypoint(feet));
    }

    private void rememberTravel() {
        BlockPos cell = client.player.blockPosition();
        if (!client.player.onGround() || !standable(toPoint(cell)) || protection.isProtectedForTravel(cell)) return;
        BlockPos below = cell.below();
        if (gatherSource == null || !matchesGatherBlock(below, gatherSource)) {
            travelledFloors.add(below);
            if (originAnchor != null && withinHorizontalRadius(cell, searchRadius + 8)) {
                lastStepFooting = cell.immutable();
            }
        }
        loopTrail.observe(toWaypoint(world.recordedHome()), toWaypoint(cell));
    }

    @Override public StepTickResult exploreForSources(int radius, long tick) {
        return exploreForSources(radius, tick, false);
    }

    private StepTickResult exploreForSources(int radius, long tick, boolean underground) {
        if (nativeNav.fatalFailure() != null) return StepTickResult.failed(nativeNav.fatalFailure());
        searchRadius = radius;
        rememberTravel();
        if (explorationLegActive && nativeNav.isActive()) {
            SurfaceWalk.recordTraversedChunk(underground, client.player.onGround(),
                    client.player.isInWater(), client.player.blockPosition(), exploredChunks);
            var result = nativeNav.tick(tick);
            if (result == NativeBaritoneNavigator.Result.MOVING) return StepTickResult.RUNNING;
            explorationLegActive = false;
            if (result == NativeBaritoneNavigator.Result.REACHED) {
                if (!underground) surfaceWalk.arrived(tick);
                failedFrontiers = 0;
                return StepTickResult.COMPLETED;
            }
            if (nativeNav.fatalFailure() != null) return StepTickResult.failed(nativeNav.fatalFailure());
            if (gatherSource != null && ++failedFrontiers >= 4) {
                return StepTickResult.blocked(new UniversalGoalMission.AccessFailure(
                        UniversalGoalMission.Access.UNKNOWN,nativeNav.failureOr("NO_ROUTE"),0,failedFrontiers,0,false));
            }
        }
        explorationLegActive = false;
        if (explorationAttempts >= MAX_EXPLORE_LEGS) return StepTickResult.failed(nativeNav.failureOr("EXPLORATION_LIMIT"));
        BlockPos player = client.player.blockPosition();
        BlockPos home = world.recordedHome();
        var compStatus = reachableComponent.update(client, player, tick,
                pos -> ExecutionBounds.contains(home, pos), protection::isProtectedForTravel);
        if (compStatus == ReachableComponentSolver.Status.BUILDING) {
            return StepTickResult.RUNNING;
        }
        ChunkPos current = new ChunkPos(SectionPos.blockToSectionCoord(player.getX()),
                SectionPos.blockToSectionCoord(player.getZ()));
        exploredChunks.add(current);
        int openSurfaceY = client.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                player.getX(), player.getZ());
        boolean surfaceSurvey = SurfaceWalk.onSurface(underground, client.player.isInWater(),
                client.level.canSeeSky(player), player.getY(), openSurfaceY);
        if (surfaceSurvey) surfaceWalk.observe(player, client.player.getYRot());
        // AltoClef's search-then-explore pattern: spend a bounded leg on a new loaded chunk,
        // then let the vanilla chunk stream supply the next resource scan.
        // Fall back to a [-3..3] ring only if every chunk in [-2..2] is explored or unreachable.
        boolean attempted = false;
        for (int span = 2; span <= 3; span++) {
            var chunks = new ArrayList<ChunkPos>();
            for (int dx = -span; dx <= span; dx++) {
                for (int dz = -span; dz <= span; dz++) {
                    if (span == 3 && Math.abs(dx) <= 2 && Math.abs(dz) <= 2) continue;
                    ChunkPos chunk = new ChunkPos(current.x() + dx, current.z() + dz);
                    if (!exploredChunks.contains(chunk)
                            && client.level.getChunkSource().hasChunk(chunk.x(), chunk.z())) chunks.add(chunk);
                }
            }
            chunks.sort(Comparator.comparingDouble(chunk -> {
                BlockPos mid = chunk.getMiddleBlockPosition(player.getY());
                double penalty = home != null && horizontalDistanceSq(home, mid) > 68L * 68L ? 4096.0 : 0.0;
                double cost;
                if (surfaceSurvey && woodFrontier == null) {
                    // Average 5 surface samples in the target chunk so a single low notch
                    // does not mask a surrounding cliff plateau.
                    int sumY = client.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                            mid.getX(), mid.getZ());
                    for (int ox : new int[]{-4, 4}) {
                        for (int oz : new int[]{-4, 4}) {
                            sumY += client.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                                    mid.getX() + ox, mid.getZ() + oz);
                        }
                    }
                    int targetSurfaceY = Math.round(sumY / 5.0f);
                    // Sample 3 points (1/4, 1/2, 3/4) along the line to detect intervening ridges or canyons.
                    int worstMidY = targetSurfaceY;
                    int worstBarrier = -1;
                    int high = Math.max(player.getY(), targetSurfaceY);
                    int low = Math.min(player.getY(), targetSurfaceY);
                    for (int k = 1; k <= 3; k++) {
                        int sx = player.getX() + (mid.getX() - player.getX()) * k / 4;
                        int sz = player.getZ() + (mid.getZ() - player.getZ()) * k / 4;
                        if (!client.level.getChunkSource().hasChunk(
                                SectionPos.blockToSectionCoord(sx), SectionPos.blockToSectionCoord(sz))) continue;
                        int sy = client.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sx, sz);
                        int barrier = Math.max(0, Math.max(sy - high, low - sy));
                        if (barrier > worstBarrier) {
                            worstBarrier = barrier;
                            worstMidY = sy;
                        }
                    }
                    int crossed = SurfaceWalk.crossedExploredChunks(current, chunk, exploredChunks);
                    int neighbors = SurfaceWalk.exploredCardinalNeighbors(chunk, exploredChunks);
                    cost = surfaceWalk.cost(player, mid, targetSurfaceY, worstMidY, crossed, neighbors);
                } else {
                    cost = frontierCost(player, mid, underground ? null : woodFrontier);
                }
                return cost + penalty;
            }));
            for (ChunkPos chunk : chunks) {
                var goals = new ArrayList<Point>();
                BlockPos center = chunk.getMiddleBlockPosition(player.getY());
                if (home != null && horizontalDistanceSq(home, center) > (ExecutionBounds.RADIUS - 12L) * (ExecutionBounds.RADIUS - 12L)) {
                    exploredChunks.add(chunk);
                    continue;
                }
                if (!ExecutionBounds.contains(home, center)) continue;
                for (int dx = -4; dx <= 4; dx += 4) {
                    for (int dz = -4; dz <= 4; dz += 4) {
                        BlockPos column = center.offset(dx, 0, dz);
                        int surface = client.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                                column.getX(), column.getZ());
                        if (Math.abs(surface - player.getY()) <= 18) addStandable(goals, column.atY(surface));
                        for (int dy = underground ? -24 : -8; dy <= 8; dy++) {
                            BlockPos cand = column.offset(0, dy, 0);
                            if (SurfaceWalk.isSurfaceGoal(surfaceSurvey, cand.getY(), surface)) addStandable(goals, cand);
                        }
                    }
                }
                if (goals.isEmpty()) {
                    exploredChunks.add(chunk);
                    continue;
                }
                if (surfaceSurvey) SurfaceWalk.addLandings(player, chunk, goals, p -> {
                    var cell = blockPos(p);
                    return ExecutionBounds.contains(home, cell) && isLoaded(cell)
                            && !protection.isProtectedForTravel(cell) && standable(p);
                });
                // The nearest connected landing is a better bridge than a blind drop
                // to a lower cavern. Retain the other valid endpoints as alternatives.
                if (underground) goals.sort(Comparator.comparingDouble(pt ->
                        player.distSqr(blockPos(pt)) + 3.0 * Math.abs(pt.y() - player.getY())));
                var compVerdict = reachableComponent.classify(goals);
                if (compVerdict == LocalReachabilityFilter.Verdict.PROVEN_SEALED_TARGET_POCKET) {
                    exploredChunks.add(chunk);
                    continue;
                }
                var reach = compVerdict == LocalReachabilityFilter.Verdict.CERTIFIED_LOCAL_REACHABLE
                        ? compVerdict
                        : LocalReachabilityFilter.classify(client, player, goals, client.player.isInWater(),
                                pos -> ExecutionBounds.contains(home, pos), protection::isProtectedForTravel);
                if (reach == LocalReachabilityFilter.Verdict.PROVEN_SEALED_TARGET_POCKET) {
                    exploredChunks.add(chunk);
                    continue;
                }
                if (surfaceSurvey && client.player.onGround()) {
                    var velocity = client.player.getDeltaMovement();
                    if (surfaceWalk.brakeForTurn(tick, client.player.getX(), client.player.getZ(),
                            velocity.x, velocity.z, center)) {
                        return StepTickResult.RUNNING;
                    }
                }
                exploredChunks.add(chunk);
                if (!attempted) {
                    explorationAttempts++;
                    attempted = true;
                }
                originAnchor = null;
                if (nativeNav.startLeg("GOAL_EXPLORE_CHUNK", goals, goals::contains,
                        tick, C4SegmentedRoute.PLANNING_TIMEOUT)) {
                    explorationLegActive = true;
                    return StepTickResult.RUNNING;
                }
                if (nativeNav.fatalFailure() != null) break;
            }
            if (nativeNav.fatalFailure() != null) break;
        }
        if (!attempted) explorationAttempts++;
        return StepTickResult.failed(nativeNav.failureOr("NO_REACHABLE_EXPLORATION_FRONTIER"));
    }

    private void addStandable(List<Point> goals, BlockPos pos) {
        Point point = toPoint(pos);
        if (standable(point) && !goals.contains(point)) goals.add(point);
    }

    private static final long AVAILABLE_SOURCES_BUDGET_NS = 550_000L;

    boolean isUnfinishedMiningCell(BlockPos pos) {
        if (pos == null) return false;
        if (predictedRemovals.contains(pos) || recentGatherBreaks.containsKey(pos) || pos.equals(targetBlock)) {
            return true;
        }
        for (var pending : drops.pendingDrops.values()) {
            if (pos.equals(pending.origin)) return true;
        }
        return false;
    }

    void noteGuardBlockSpent(String itemId) {
        if (itemId != null && itemId.equals(gatherItem) && pickedUp > 0) {
            pickedUp = Math.max(0, pickedUp - 1);
        }
    }

    @Override public Predicate<ItemRecipe.GatherSource> availableSources(int radius) {
        return availableSources(radius, null);
    }

    // An explicit log request cannot be satisfied by another species. Crafting
    // plans still need the full set of wood alternatives.
    static boolean acceptsLog(ItemRecipe.GatherSource direct, String blockId) {
        return direct == null || !direct.isTreeLog() || direct.blockIds().contains(blockId);
    }

    @Override public Predicate<ItemRecipe.GatherSource> availableSources(int radius, String target) {
        var direct = target == null ? null : RecipeCatalog.standard().gatherSourceFor(target).orElse(null);
        if (client.level == null || client.player == null) return source -> true;
        var pos = client.player.blockPosition();
        if (woodLevel.get() != client.level) {
            rejectedLogs.clear();
            woodLevel = new java.lang.ref.WeakReference<>(client.level);
        }
        woodFrontier = null;
        long now = client.level.getGameTime();
        long deadlineNs = System.nanoTime() + AVAILABLE_SOURCES_BUDGET_NS;
        rejectedLogs.values().removeIf(until -> until <= now);
        Map<String, List<BlockPos>> visibleLogs = new HashMap<>();
        int pcx = SectionPos.blockToSectionCoord(pos.getX());
        int pcz = SectionPos.blockToSectionCoord(pos.getZ());
        int maxRing = Math.max(1, (radius + 15) / 16);
        int radiusSq = radius * radius;
        ringLoop:
        for (int ring = 0; ring <= maxRing; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (ring > 0 && Math.abs(dx) != ring && Math.abs(dz) != ring) continue;
                    if (ring > 1 && System.nanoTime() >= deadlineNs && !visibleLogs.isEmpty()) break ringLoop;
                    var chunk = client.level.getChunkSource().getChunkNow(pcx + dx, pcz + dz);
                    if (chunk == null) continue;
                    chunk.findBlocks(state -> state.is(BlockTags.LOGS), (block, state) -> {
                        if (horizontalDistanceSq(pos, block) <= radiusSq) {
                            String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                            if (!acceptsLog(direct, id)) return;
                            visibleLogs.computeIfAbsent(id, k -> new ArrayList<>()).add(block.immutable());
                        }
                    });
                }
            }
        }
        Map<String, Double> distances = new HashMap<>();
        long approachDeadlineNs = System.nanoTime() + AVAILABLE_SOURCES_BUDGET_NS;
        int approachChecks = 0;
        for (var entry : visibleLogs.entrySet()) {
            var logs = entry.getValue();
            logs.sort(Comparator.comparingDouble(pos::distSqr));
            for (BlockPos log : logs) {
                if (rejectedLogs.containsKey(log)) continue;
                if (!permittedResource(log)) { rejectLog(log, 400); continue; }
                if (approachChecks > 0 && !distances.isEmpty() && System.nanoTime() >= approachDeadlineNs) break;
                approachChecks++;
                if (world.miningHit(log) == null && !hasLogApproach(pos, log)) {
                    rejectLog(log, 60);
                    continue;
                }
                distances.put(entry.getKey(), Math.sqrt(pos.distSqr(log)));
                break;
            }
        }
        if (distances.isEmpty() && radius >= 24) {
            // A loaded log beyond the harvest radius may guide exploration only.
            // Replan and validate the resource again after reaching a new chunk.
            int halo = radius + 16;
            int haloSq = halo * halo;
            int haloRing = (halo + 15) / 16;
            long haloDeadlineNs = System.nanoTime() + AVAILABLE_SOURCES_BUDGET_NS;
            haloLoop:
            for (int ring = Math.max(1, maxRing - 1); ring <= haloRing; ring++) {
                for (int dx = -ring; dx <= ring; dx++) {
                    for (int dz = -ring; dz <= ring; dz++) {
                        if (Math.abs(dx) != ring && Math.abs(dz) != ring) continue;
                        if (woodFrontier != null && System.nanoTime() >= haloDeadlineNs) break haloLoop;
                        int cx = pcx + dx, cz = pcz + dz;
                        if (Math.abs(cx * 16 + 8 - pos.getX()) + 8 <= radius * .7
                                && Math.abs(cz * 16 + 8 - pos.getZ()) + 8 <= radius * .7) continue;
                        var chunk = client.level.getChunkSource().getChunkNow(cx, cz);
                        if (chunk == null) continue;
                        chunk.findBlocks(state -> state.is(BlockTags.LOGS), (block, state) -> {
                            double d = horizontalDistanceSq(pos, block);
                            if (d <= radiusSq || d > haloSq || rejectedLogs.containsKey(block)
                                    || (woodFrontier != null && d >= horizontalDistanceSq(pos, woodFrontier))) return;
                            if (!acceptsLog(direct, BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString())) return;
                            if (!permittedResource(block)) { rejectLog(block, 400); return; }
                            woodFrontier = block.immutable();
                        });
                    }
                }
            }
        }
        return new dev.mcaicore.autonomy.ResourceDependencyPlanner.ObservedLogs(distances);
    }

    private boolean hasLogApproach(BlockPos from, BlockPos log) {
        var stances = new ArrayList<Point>();
        for (Direction side : Direction.Plane.HORIZONTAL) {
            for (int dy = 1; dy >= -3; dy--) {
                BlockPos cell = log.relative(side).offset(0, dy, 0);
                if (!isLoaded(cell) || !standable(toPoint(cell)) || protection.isProtectedForTravel(cell)
                        || raycastBlock(log, eyeAt(toPoint(cell)), .25) == null) continue;
                stances.add(toPoint(cell));
                break;
            }
        }
        if (stances.isEmpty()) return false;
        var verdict = LocalReachabilityFilter.classify(client, from, stances, client.player.isInWater(),
                p -> ExecutionBounds.contains(world.recordedHome(), p), protection::isProtectedForTravel);
        return verdict == LocalReachabilityFilter.Verdict.CERTIFIED_LOCAL_REACHABLE
                || verdict == LocalReachabilityFilter.Verdict.OPEN_DELEGATE_BARITONE;
    }

    @Override
    public void preplanWhileSuspended(PlanStep step, long tick) {
        if (step == null || step.kind() != dev.mcaicore.autonomy.ResourceDependencyPlanner.StepKind.GATHER_BLOCK
                || step.gatherSource() == null
                || client.player == null || client.level == null) return;
        if (suspendedResumptionHint != null
                && isValidImmediateTarget(suspendedResumptionHint, step.gatherSource(), tick)) return;
        suspendedResumptionHint = preplanNextInReachBlock(step.gatherSource(), null, tick);
    }

    @Override
    public void beginStep(PlanStep step, int radius, long tick) {
        safeStep = null;
        hurdlePlan = null;
        suspendedResumptionHint = null;
        triedSteps.clear();
        triedHurdles.clear();
        reservedTierCuts = step.targetAmount();
        bulkOre = step.targetAmount() > 2;
        stop();
        this.searchRadius = radius;
        spaceAttempted = false;
        spacePending = null;
        this.stepStarted = tick;
        this.originAnchor = client.player != null ? client.player.blockPosition().immutable() : null;
        this.stepInitialItemCount = step.outputItem() == null ? 0 : world.inventoryCount(step.outputItem());
        var token = tokenSupplier.get();
        workstations.onBeginStep(token);
        cuttingAlcove = false;
        alcoveAttempts = 0;
        nativeNav.resetFailures();
        this.blockCooldowns.clear();
        rejectedBoundary = null;
        this.targetBlock = null;
        this.gatherSource = step.gatherSource();
        this.stepOwner = token;
        this.gatherItem = gatherSource == null ? null : step.outputItem();
        this.pickedUp = 0;
        this.oreFilter = null;
        this.oreChunks.clear();
        this.oreCandidates.clear();
        this.veinHints.clear();
        ranking = null;
        rankedHints = null;
        deferred.clear();
        approachMemory.clear();
        reachableComponent.invalidate();
        awaitingFreshScanEvidence = false;
        blockedSince = -1;
        progressHint = null;
        excavationProgress.reset();
        stoneQuarryMode = false;
        quarryScanCursor = 0;
        quarryScanOrigin = null;
        resetGatherBlockScan();
        primaryStepFailure = null;
        originCatchPos = null;
        scheduleTablePickup(step, radius, tick);
        failedFrontiers = 0;
        this.excavationVisited.clear();
        this.excavationTrail.clear();
        this.triedExcavationStarts.clear();
        this.excavationLegs = lastQuarryPickupLeg = 0;
        this.oreApproaches = List.of();
        this.exploredChunks.clear();
        this.surfaceWalk.clear();
        this.explorationAttempts = 0;
        this.approachSettleRetries = 0;
        this.failedGatherApproaches = 0;
        failedLocalRoutes = 0;
        switchingApproach = false;
        unproductiveFrontiers = 0;
        lastTools = availableTools();
        this.singleTargetRoutes = false;
        this.singleTargetBudget = 0;
        failedApproachCells = Set.of();
        dispatchedApproach = List.of();
        this.preparedNextBlock = null;
        this.previewed = false;
        this.lastClusterAnchor = null;
        this.sweepingClusterDrops = false;
        this.activeDescentPlan = null;
        this.temporaryPlacedBlocks.clear();
        this.craftBegun = false;
        this.pickupWaitUntil = 0;
        Flight.plan("goal.step", "step", step.kind(), "item", step.outputItem(), "target", step.targetAmount(),
                "initial", stepInitialItemCount, "radius", radius);
        log.info("MCAICORE autonomy_step_begin step={} initialCount={} radius={}",
                step.summary(), stepInitialItemCount, radius);
    }

    @Override
    public StepTickResult tickStep(PlanStep step, long tick) {
        releaseContactStep();
        if (Flight.enabled() && step != null) Flight.plan("goal.execute", "step", step.kind(),
                "target", step.targetAmount(), "item", step.outputItem(), "pickedUp", pickedUp);
        if (client.player == null || client.level == null || client.gameMode == null) {
            return StepTickResult.failed("CLIENT_NOT_READY");
        }
        if (!ExecutionBounds.contains(world.recordedHome(), client.player.blockPosition())) {
            return StepTickResult.failed(ExecutionBounds.reject("PLAYER_OUTSIDE_HOME_RADIUS",
                    world.recordedHome(), client.player.blockPosition()));
        }
        if (nativeNav.fatalFailure() != null) return StepTickResult.failed(nativeNav.fatalFailure());
        var token = tokenSupplier.get();
        if (token == null || token.taskId() == null) return StepTickResult.failed("NO_ACTIVE_TOKEN");
        if (!token.equals(stepOwner)) {
            // A replaceable surface/cave target need not pull us back across the last visible chase.
            BlockPos recentDanger = world.recentPursuer();
            if (gatherSource != null && recentDanger != null
                    && (gatherSource.isTreeLog()
                        || (targetBlock != null && crossesChase(client.player.blockPosition(), targetBlock, recentDanger)))
                    && pendingGatherPickups.isEmpty()
                    && activeDescentPlan == null && !nativeNav.isActive() && !breaking
                    && (drops.pendingDrops.isEmpty() || replaceChasedTree(recentDanger, tick))) {
                targetBlock = null;
                originAnchor = client.player.blockPosition().immutable();
                failedLocalRoutes = failedGatherApproaches = 0;
                switchingApproach = singleTargetRoutes = false;
                deferred.clear();
                approachMemory.clear();
                awaitingFreshScanEvidence = false;
                oreFilter = null;
                oreChunks.clear();
                oreCandidates.clear();
            }
            // FOOD can travel farther than this step. Retrace under the new lease before
            // touching the old workstation, inventory, gathering targets or receipts.
            if (rejoiningStep() || (originAnchor != null && !workstations.isReturningToVerifiedTable()
                    && !withinHorizontalRadius(client.player.blockPosition(), searchRadius + 8))) {
                return rejoinStep(tick);
            }
            stepOwner = token;
            if (gatherSource != null) resumeGather(tick);
        }
        nativeNav.observeWater(token.controlEpoch(), tick);
        rememberTravel();
        return switch (step.kind()) {
            case GATHER_BLOCK -> tickGather(step, tick);
            case HUNT_MOB -> mobHunter().tick(step, searchRadius, stepInitialItemCount, tick,
                    t -> exploreGatherFrontier(t));
            case CRAFT_2X2 -> tickCraft2x2(step, tick);
            case ENSURE_CRAFTING_TABLE -> ensureCraftingTable(tick);
            case CRAFT_3X3 -> tickCraft3x3(step, tick);
            case ENSURE_FURNACE -> tickEnsureWorkstation(Blocks.FURNACE, RecipeCatalog.FURNACE, tick);
            case SMELT -> tickSmelt(step, tick);
        };
    }

    private boolean replaceChasedTree(BlockPos danger, long tick) {
        if (!gatherSource.isTreeLog() || rejoiningStep() || !world.recentPack()
                || excavationLanding != null || originCatchPos != null || scaffoldSpend != null
                || !client.player.onGround() || client.player.isInWater()) return false;
        var feet = client.player.blockPosition();
        for (var id : drops.pendingDrops.keySet()) {
            if (client.level.getEntity(id) instanceof ItemEntity item && item.isAlive()
                    && item.distanceToSqr(client.player) < 16 * 16) return false;
        }
        boolean retired = drops.retireChasedLogs(feet, p -> crossesChase(feet, p, danger), () -> {
            // Read-only hint. A fresh scan still owns selection and authorization.
            for (var raw : BlockPos.withinManhattan(feet, 5)) {
                if (!isLoaded(raw) || !matchesGatherBlock(raw, gatherSource)) continue;
                var p = raw.immutable();
                if (p.distSqr(danger) < 81 || crossesChase(feet, p, danger)
                        || !ExecutionBounds.possibleContact(world.recordedHome(), p)
                        || blockCooldowns.isOnCooldown(p, tick) || !permittedResource(p)) continue;
                if (world.miningHit(p) != null || hasLogApproach(feet, p)) return true;
            }
            return false;
        });
        if (retired) {
            log.info("MCAICORE gather_retire_chased_tree pending={}", drops.pendingDrops.size());
            lastStepFooting = null;
        }
        return retired;
    }

    private boolean safeRejoin(BlockPos home, BlockPos cell) {
        return home != null && cell != null && ExecutionBounds.contains(home, cell)
                && withinHorizontalRadius(cell, searchRadius + 8)
                && homeTravelAllowed(cell) && standable(toPoint(cell));
    }

    private StepTickResult rejoinStep(long tick) {
        BlockPos target = lastStepFooting;
        BlockPos home = world.recordedHome();
        if (!safeRejoin(home, target)) {
            // A food trip can interrupt before the first stance is recorded or
            // after its support was mined. Keep the step anchor and receipts.
            if (nativeNav.isActive() || home == null || originAnchor == null) {
                return StepTickResult.failed("STEP_REJOIN_UNSAFE");
            }
            target = null;
            for (BlockPos cell : BlockPos.withinManhattan(originAnchor, 3)) {
                if (safeRejoin(home, cell) && PickupTerrain.walkable(client, toPoint(cell))) {
                    target = cell.immutable();
                    break;
                }
            }
            if (target == null) return StepTickResult.failed("STEP_REJOIN_UNSAFE");
            lastStepFooting = target;
            log.info("MCAICORE step_rejoin_alternate target={}", target);
        }
        // Only ticks actually assigned to this rejoin consume its route budget.
        // Guard or emergency food can suspend it but cannot reset or exhaust it.
        if (++rejoinTicks > 1201) return StepTickResult.failed("STEP_REJOIN_TIMEOUT");
        if (!nativeNav.isActive()) {
            if (!startHomeLeg("GOAL_REJOIN_STEP", target, tick)) {
                return StepTickResult.failed(nativeNav.lastFailure());
            }
        } else {
            if (!"GOAL_REJOIN_STEP".equals(nativeNav.activeLeg().purpose())) {
                return StepTickResult.failed("STEP_REJOIN_WRONG_LEG");
            }
            var result = nativeNav.tick(tick);
            if (result == NativeBaritoneNavigator.Result.FAILED) return StepTickResult.failed(nativeNav.lastFailure());
            if (result == NativeBaritoneNavigator.Result.REACHED) rejoinTicks = 0;
        }
        return StepTickResult.RUNNING;
    }

    @Override
    public void pause() {
        releaseContactStep();
        if (reclaimTableTarget != null) finishPacking("INTERRUPTED");
        packingForDeparture = false;
        world.releaseBow(false);
        if (depot() != null) depot().close(false);
        releaseScaffoldJump();
        try {
            if (nativeNav.isActive()) nativeNav.cancelHard("GOAL_PAUSED");
        } finally {
            oreCandidates.addAll(oreApproaches);
            oreApproaches = List.of();
            safeStep = null;
            hurdlePlan = null;
            releaseHurdleKeys();
            routedCluster = Set.of();
            stopBreaking();
            drops.clearInterval();
            preparedNextBlock = null;
            previewed = false;
            if (crafting.ownsScreen()) {
                crafting.stop();
                craftBegun = false;
            }
            if (smelting.pause()) craftBegun = false;
            if (enchanting != null) enchanting.pause();
        }
    }

    @Override
    public void stop() {
        try {
            pause();
        } finally {
            crafting.stop();
            smelting.stop();
            if (enchanting != null) enchanting.stop();
            if (mobHunter != null) mobHunter.reset();
            if (obsidianHarvester != null) obsidianHarvester.reset();
            if (xpHarvester != null) xpHarvester.reset();
            workstations.onStop();
            cuttingAlcove = false;
            lastStepFooting = null;
            rejoinTicks = 0;
            stepOwner = null;
            targetBlock = null;
            reclaimTableTarget = null;
            reclaimTableBroken = false;
            originCatchPos = null;
            stoneQuarryMode = false;
        quarryScanCursor = 0;
        quarryScanOrigin = null;
        resetGatherBlockScan();
            preparedNextBlock = null;
            lastClusterAnchor = null;
            sweepingClusterDrops = false;
            activeDescentPlan = null;
            temporaryPlacedBlocks.clear();
            scaffoldSpend = null;
            idleTracker.flush(currentTick);
            routedDrop = null;
            routedCluster = Set.of();
            safeStep = null;
            hurdlePlan = null;
            suspendedResumptionHint = null;
            releaseHurdleKeys();
            confirmedOrigin = null;
            if (gatherSource != null) log.info("MCAICORE gather_end item={} deferred={} cooldowns={} candidates={} hints={} pickups={} chunks={} frontiers={}",
                    gatherItem, deferred.size(),blockCooldowns.size(),oreCandidates.size(),veinHints.size(),
                    pendingGatherPickups.size(),oreChunks.size(),explorationAttempts);
            gatherItem = null;
            gatherSource = null;
            continueChainAt = awaitingEvidenceUntil = -1;
            predictedRemovals.clear();
            recentGatherBreaks.clear();
            drops.clear();
            pendingGatherPickups.clear();
            craftBegun = false;
            pickupWaitUntil = 0;
            deepDrop = null;
            excavationLanding = null;
            excavationDeparture = null;
            excavationBlock = null;
            excavationClearance = List.of();
            explorationLegActive = false;
            rejectedHomeCells.clear();
            homeDestination = null;
            homeArrival = new C4HomeArrival();
            directHomeRouteFailed = false;
            directHomeRoute = false;
            returnStarted = -1;
            returnAscent.reset();
            returnAscentStartY = Integer.MIN_VALUE;
            homeStarted = nextHomeProbe = -1;
            lowestLeaf = canopyRelay = blockedExitStance = null;
            leafCut = null;
            leafCuts = edgeAttempts = 0;
            triedLeaves.clear();
            stabilizationOrigin = null;
            surveyingHome = false;
        }
    }

    // ------------------------------------------------------------------ gather

    static BlockPos stagingStep(BlockPos now, BlockPos interrupted, Iterable<BlockPos> recent,
                                java.util.function.Predicate<BlockPos> safe) {
        if (interrupted == null || now.getY() - interrupted.getY() < 18) return null;
        // The entire lower flight may now be threatened. Sample higher flights
        // sparsely on the same trail to bound expensive live anchor checks.
        int probes = 0;
        int nextHigh = 19;
        for (var point : recent) {
            int rise = point.getY() - interrupted.getY();
            if (rise < 10 || now.getY() - point.getY() < 6) continue;
            if (rise <= 18) {
                if (point.distSqr(interrupted) > 24 * 24) continue;
            } else {
                if (rise < nextHigh || horizontalDistanceSq(point, interrupted) > 24 * 24) continue;
                nextHigh = rise + 4;
            }
            if (safe.test(point)) return point;
            if (++probes >= 24) break;
        }
        return null;
    }

    private void resumeGather(long tick) {
        // Time spent with a different owner is not time spent trying to access this source.
        blockedSince = -1;
        resetGatherBlockScan();
        drops.clearInterval();
        // Keep only passive evidence. nextStationary validates any read-only hint against
        // the live block, reach, protection and new owner before issuing a break.
        routedDrop = null;
        routedCluster = Set.of();
        safeStep = null;
        hurdlePlan = null;
        releaseHurdleKeys();
        preparedNextBlock = null;
        for (var pending : drops.pendingDrops.values()) {
            pending.touchUntil = 0;
            pending.destination = null;
            if (!pending.abandonedUnsafe) pending.resetRouteFailures();
            recentGatherBreaks.put(pending.origin, tick + PICKUP_EVIDENCE_TICKS);
        }
        for (var receipt : pendingGatherPickups) recentGatherBreaks.put(receipt.origin(), tick + PICKUP_EVIDENCE_TICKS);
        lastBreakProgressTick = excavationBreakStarted = tick;
        lastBreakStage = -1;
        if (excavationTrail.isEmpty() || !isOre(gatherSource) || activeDescentPlan != null
                || !drops.pendingDrops.isEmpty() || !pendingGatherPickups.isEmpty()
                || deepDrop != null || nativeNav.isActive() || targetBlock != null
                || !client.player.onGround() || client.player.isInWater()) return;
        var staging = stagingStep(client.player.blockPosition(), lastStepFooting, excavationTrail.reversed(),
                pos -> homeTravelAllowed(pos) && ExecutionBounds.contains(world.recordedHome(), pos)
                        && withinHorizontalRadius(pos, searchRadius + 8)
                        && standable(toPoint(pos)) && !blockCooldowns.isOnCooldown(pos, tick)
                        && world.isHomeCandidate(pos));
        if (staging != null && startHomeLeg("GOAL_REJOIN_STEP", staging, tick)) {
            // Reuse the movement-only landing lifecycle. Never replay a stale cut.
            excavationLanding = staging;
            excavationDeparture = null;
            excavationBlock = null;
            excavationClearance = List.of();
            excavationProgress.reset();
        }
    }

    private record SpaceAttempt(CoreEngine.Token owner, int slot, ItemStack stack, BlockPos feet,
                                Vec3 aim, long started, boolean thrown) {}
    private SpaceAttempt spacePending;
    private boolean spaceAttempted;

    private StepTickResult makeGatherSpace(PlanStep step, CoreEngine.Token token, long tick) {
        var p = client.player;
        var inv = p.getInventory();
        var menu = p.inventoryMenu;
        var fail = StepTickResult.failed("INVENTORY_FULL");
        if (spaceAttempted && spacePending == null) return fail;
        if (!isOre(step.gatherSource()) || p.containerMenu != menu || !menu.getCarried().isEmpty()
                || !p.onGround() || p.isInWater() || p.isUsingItem() || client.gui.screen() != null
                || nativeNav.isActive() || breaking || excavationLanding != null || !drops.pendingDrops.isEmpty()
                || !homeTravelAllowed(p.blockPosition()) || !token.equals(tokenSupplier.get())) return fail;
        if (spacePending == null) {
            BlockPos face = preplanNextInReachBlock(step.gatherSource(), null, tick);
            if (face == null || !world.miningAllowed(face) || exposedDropEdge(face)) return fail;
            int slot = -1;
            for (int i = 9; i < 36; i++) {
                ItemStack stack = inv.getItem(i);
                if (stack.isEmpty() || (slot >= 0 && inv.getItem(slot).getCount() <= stack.getCount())) continue;
                String id = ClientCraftingExecutor.itemIdOf(stack);
                if (!GatherSpace.disposable(i, id, step.outputItem(), stack.getComponentsPatch().isEmpty(),
                        inv.countItem(stack.getItem()) - stack.getCount())) continue;
                if (nearbyDrops(id).isEmpty()) slot = i;
            }
            if (slot < 0) return fail;
            Vec3 away = p.position().subtract(Vec3.atCenterOf(face)).multiply(1, 0, 1);
            if (away.lengthSqr() < 0.25) return fail;
            Vec3 aim = p.getEyePosition().add(away.normalize().scale(4));
            for (int i = 1; i <= 4; i++) {
                BlockPos cell = BlockPos.containing(p.position().add(away.normalize().scale(i)));
                if (!homeTravelAllowed(cell) || !standable(toPoint(cell))
                        || world.validateHomeGround(cell, true) != null) return fail;
            }
            lookAt(aim);
            spacePending = new SpaceAttempt(token, slot, inv.getItem(slot).copy(), p.blockPosition(), aim, tick, false);
            spaceAttempted = true;
            return StepTickResult.RUNNING;
        }
        SpaceAttempt req = spacePending;
        int age = (int)(tick - req.started());
        if (!token.equals(req.owner()) || !p.blockPosition().equals(req.feet()) || age > 36) return fail;
        if (!req.thrown()) {
            if (age < 2) return StepTickResult.RUNNING;
            if (!ItemStack.matches(inv.getItem(req.slot()), req.stack()) || inv.getFreeSlot() >= 0
                    || p.getViewVector(1).dot(req.aim().subtract(p.getEyePosition()).normalize()) < 0.98) return fail;
            var operation = net.minecraft.world.inventory.ContainerInput.THROW;
            long call = Flight.attempt("ClientCraftingExecutor.handleContainerInput",
                    "slot", req.slot(), "button", 1, "operation", operation);
            client.gameMode.handleContainerInput(menu.containerId, req.slot(), 1, operation, p);
            Flight.returned("ClientCraftingExecutor.handleContainerInput", call);
            spacePending = new SpaceAttempt(token, req.slot(), req.stack(), req.feet(), req.aim(), tick, true);
            return StepTickResult.RUNNING;
        }
        for (var item : nearbyDrops(ClientCraftingExecutor.itemIdOf(req.stack()))) {
            if (ItemStack.matches(item.getItem(), req.stack()) && GatherSpace.separated(age,
                    inv.getItem(req.slot()).isEmpty(), item.position().subtract(p.position()).horizontalDistanceSqr())) {
                spacePending = null;
                log.info("MCAICORE gather_space_verified slot={} count={}", req.slot(), req.stack().getCount());
                break;
            }
        }
        return StepTickResult.RUNNING;
    }

    private StepTickResult tickGather(PlanStep step, long tick) {
        currentTick = tick;
        var token = tokenSupplier.get();
        if (token == null || token.taskId() == null) return StepTickResult.failed("NO_ACTIVE_TOKEN");
        if (client.player.isSpectator()) return StepTickResult.failed("MINING_RESTRICTED");
        if (preparedNextBlock != null && (!isLoaded(preparedNextBlock.pos) || !preparedNextBlock.current(client))) {
            Flight.event("Rejected", "goal.preview", "candidate", preparedNextBlock.pos, "reason", "STATE_CHANGED");
            preparedNextBlock = null;
        }
        // A restored source invalidates the entire local inference, even if a different
        // player later breaks that block and drops an identical item in its place.
        for (var pos : predictedRemovals) {
            if (isLoaded(pos) && matchesGatherBlock(pos, gatherSource)) {
                Flight.event("Rejected", "goal.pickup", "origin", pos, "reason", "SERVER_BREAK_ROLLBACK");
                return StepTickResult.failed("SERVER_BREAK_ROLLBACK");
            }
        }
        if (scaffoldSpend != null) {
            releaseScaffoldJump();
            BlockPos placed = scaffoldSpend.cell();
            if (!token.equals(stepOwner) || !isLoaded(placed) || tick - scaffoldSpend.started() > 40)
                return StepTickResult.failed("SCAFFOLD_SPEND_UNCONFIRMED");
            boolean matches = gatherItem.equals(ClientCraftingExecutor.itemIdOf(
                    new ItemStack(client.level.getBlockState(placed).getBlock().asItem())));
            if (!scaffoldSpend.settled(tick, world.inventoryCount(gatherItem), matches))
                return StepTickResult.RUNNING;
            // A placed unit cannot satisfy the order. The replacement needs its own
            // linked take AND the original inventory delta, just like any other cut.
            pickedUp = Math.max(0, pickedUp - 1);
            scaffoldSpend = null;
        }
        confirmGatherPickups(tick);
        reservedTierCuts = Math.max(0, step.targetAmount() - pickedUp);
        int gained = world.inventoryCount(step.outputItem()) - stepInitialItemCount;
        if (gained >= step.targetAmount() && pickedUp >= step.targetAmount()) {
            if (activeDescentPlan != null && activeDescentPlan.kind() == PickupDescentPolicy.PlanKind.SCAFFOLD_EXIT) {
                return tickScaffoldReturn(tick);
            }
            idleTracker.flush(tick);
            return StepTickResult.COMPLETED;
        }
        if (gained >= step.targetAmount() && pickedUp < step.targetAmount()) {
            // Do not turn unconfirmed possession into a new mining order.
            if (awaitingEvidenceUntil < 0) awaitingEvidenceUntil = tick + GatherDrops.SPAWN_GRACE;
            if (tick >= awaitingEvidenceUntil) return StepTickResult.failed("TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF");
            return StepTickResult.RUNNING;
        }
        awaitingEvidenceUntil = -1;
        if (pickedUp > gained) {
            // Server item-take can precede the inventory slot packet. Do not spend the quota twice.
            if (tick - lastReceiptTick > 40) return StepTickResult.failed("PICKUP_INVENTORY_UNCONFIRMED");
            return StepTickResult.RUNNING;
        }
        var inv = client.player.getInventory();
        if (spacePending != null || (inv.getFreeSlot() < 0
                && BuiltInRegistries.ITEM.getOptional(net.minecraft.resources.Identifier.parse(step.outputItem()))
                .map(item -> inv.getSlotWithRemainingSpace(new ItemStack(item)) < 0).orElse(true))) {
            return makeGatherSpace(step, token, tick);
        }
        if (activeDescentPlan != null && activeDescentPlan.kind() == PickupDescentPolicy.PlanKind.SCAFFOLD_EXIT
                && !nativeNav.isActive() && findNearestMatchingDrop(step) == null) {
            if (client.player.blockPosition().getY() < activeDescentPlan.departureY()) {
                return tickScaffoldReturn(tick);
            }
            activeDescentPlan = null;
        }
        // Preserve pickup, receipt and committed-cut ownership. Abort only free transit.
        boolean blockApproach = nativeNav.isActive() && "GOAL_APPROACH".equals(nativeNav.activeLeg().purpose());
        if (!breaking && (targetBlock == null || blockApproach) && activeDescentPlan == null && routedDrop == null
                && drops.pendingDrops.isEmpty() && pendingGatherPickups.isEmpty() && excavationLanding == null && hurdlePlan == null
                && reclaimTableTarget == null && client.player.isInWater()
                && (!nativeNav.isActive() || blockApproach || explorationLegActive || !oreApproaches.isEmpty())
                && nativeNav.requestShore(tick, !client.player.isUnderWater()
                        && client.player.getAirSupply() == client.player.getMaxAirSupply())) {
            if (targetBlock != null) {
                blockCooldowns.recordFailure(targetBlock, tick);
                targetBlock = null;
            }
            if (nativeNav.isActive()) nativeNav.cancelSafe("WATER_EXIT");
            explorationLegActive = false;
            for (BlockPos approach : oreApproaches) defer(approach, tick, false);
            oreApproaches = List.of();
            failedLocalRoutes++;
            if (approachDryExcavationStart(client.player.blockPosition(), tick)) return StepTickResult.RUNNING;
        }
        // A ray seen from the departure edge can disappear as the player settles.
        // Finish the local excavation step and record the return trail before mining.
        if (!breaking && isOre(step.gatherSource())
                && canInterruptForOre(explorationLegActive, !oreApproaches.isEmpty(), excavationLanding)
                && activeDescentPlan == null && routedDrop == null
                && !drops.reservedForPickup(excavationLanding)
                && client.player.onGround() && tick % 3 == 0 && stepOwner != null && stepOwner.equals(tokenSupplier.get())) {
            BlockPos face = preplanNextInReachBlock(step.gatherSource(), null, tick);
            if (face != null && !oreApproaches.contains(face) && world.miningAllowed(face)
                    && !exposedDropEdge(face) && !drops.replacementsExhausted()) {
                if (nativeNav.isActive()) nativeNav.cancelSafe("VISIBLE_ORE");
                explorationLegActive = false;
                oreCandidates.addAll(oreApproaches);
                oreApproaches = List.of();
                targetBlock = face;
                lastBreakStage = -1;
                lastBreakProgressTick = tick;
            }
        }
        if (explorationLegActive) return exploreGatherFrontier(tick);
        if (reclaimTableTarget != null) {
            if (tickReclaimBotTable(tick)) return StepTickResult.RUNNING;
        }
        if (excavationLanding != null) return tickExcavation(step.gatherSource(), tick);
        if (hurdlePlan != null && tickHurdle(tick)) return StepTickResult.RUNNING;

        // Bounded same-tick transition loop (<= 3 transitions) eliminates 1-tick handoff stalls.
        for (int transition = 0; transition < MAX_TRANSITIONS_PER_TICK; transition++) {
            if (nativeNav.fatalFailure() != null) return StepTickResult.failed(nativeNav.fatalFailure());
            confirmGatherPickups(tick);
            gained = world.inventoryCount(step.outputItem()) - stepInitialItemCount;
            if (gained >= step.targetAmount() && pickedUp >= step.targetAmount()) {
                if (activeDescentPlan != null && activeDescentPlan.kind() == PickupDescentPolicy.PlanKind.SCAFFOLD_EXIT) {
                    return tickScaffoldReturn(tick);
                }
                idleTracker.flush(tick);
                return StepTickResult.COMPLETED;
            }

            // A committed last block is itself the reason to defer pickup. After a pickup leg,
            // recheck newly exposed faces before requesting another trip across the cluster.
            boolean trunk = !breaking && continuingTrunk(step.gatherSource(), targetBlock, tick);
            int clusterRoom = 0;
            if (!breaking && (!nativeNav.isActive() || trunk) && activeDescentPlan == null && tick >= pickupWaitUntil
                    && (targetBlock != null || !drops.pendingDrops.isEmpty())) {
                clusterRoom = remainingBeforePickup(step, gained, trunk ? lastClusterAnchor : null);
            }
            if (clusterRoom > 0 && targetBlock == null) {
                targetBlock = nextStationary(step.gatherSource(), null, tick);
                if (targetBlock != null) {
                    lastBreakProgressTick = tick;
                    lastBreakStage = -1;
                }
            }
            boolean deferPickup = clusterRoom > 0 && (trunk || isValidImmediateTarget(targetBlock, step.gatherSource(), tick));
            if (!breaking && !deferPickup) {
                ItemEntity drop = findNearestMatchingDrop(step);
                if (drop != null && !drop.onGround() && !PickupTerrain.touching(client,drop) && !nativeNav.isActive()
                        && tick < pickupWaitUntil - GatherDrops.SPAWN_GRACE + 2
                        && gained + reservedItems() < step.targetAmount()) return StepTickResult.RUNNING;
                if (routedDrop != null && (drop == null || !routedDrop.equals(drop.getUUID()))) {
                    if (nativeNav.isActive()) nativeNav.cancelSafe("GOAL_PICKUP_ENDED");
                    routedDrop = null;
                    routedCluster = Set.of();
                    safeStep = null;
                    hurdlePlan = null;
                    suspendedResumptionHint = null;
                    releaseHurdleKeys();
                }
                if (drop != null) {
                    boolean interruptApproach = routedDrop == null && originCatchPos == null && nativeNav.isActive()
                            && drop.distanceToSqr(client.player) <= 12.0 * 12.0;
                    if (interruptApproach) {
                        nativeNav.cancelSafe("GOAL_PICKUP_INTERRUPT");
                        oreCandidates.addAll(oreApproaches);
                        oreApproaches = List.of();
                    }
                    if (routedDrop != null || originCatchPos != null || !nativeNav.isActive()) {
                        if (routedDrop == null && Flight.enabled()) {
                            Flight.event("DecisionTrace", "goal.pickup", "action", "COLLECT",
                                    "drop", drop.blockPosition(), "reject", sweepingClusterDrops
                                            ? "QUOTA_OR_BATCH_LIMIT" : "NO_SAFE_CONTINUATION");
                        }
                        pickupWaitUntil = 0;
                        return collectGatherDrop(drop, step.gatherSource(), tick);
                    }
                }
                if (tick < pickupWaitUntil && !nativeNav.isActive()) {
                    idleTracker.idle(tick, IdleReason.PICKUP_SPAWN_GRACE, "gather_spawn");
                    return StepTickResult.RUNNING;
                }
            }

            // 2. Continue active navigation leg toward target block.
            if (nativeNav.isActive()) {
                var result = nativeNav.tick(tick);
                if (!oreApproaches.isEmpty() && result != NativeBaritoneNavigator.Result.MOVING) {
                    if (result == NativeBaritoneNavigator.Result.REACHED) {
                        targetBlock = oreApproaches.stream().filter(pos ->
                                isValidImmediateTarget(pos, step.gatherSource(), tick)).findFirst().orElse(null);
                        for (BlockPos pos : oreApproaches) {
                            if (!pos.equals(targetBlock)) oreCandidates.add(pos);
                        }
                        lastBreakProgressTick = tick;
                        lastBreakStage = -1;
                        approachSettleRetries = 0;
                        oreApproaches = List.of();
                        continue; // Chain directly into mining on the SAME tick!
                    } else if (("DRIFTED_DURING_SETTLE".equals(nativeNav.lastFailure())
                            || "STOPPED_WITHOUT_VERIFIED_ARRIVAL".equals(nativeNav.lastFailure()))
                            && approachSettleRetries++ < 2) {
                        oreCandidates.addAll(oreApproaches);
                    } else if (oreApproaches.size() > 1) {
                        // Temporarily isolate failing candidate without permanently disabling GoalComposite!
                        singleTargetRoutes = true;
                        singleTargetBudget = oreApproaches.size();
                        oreCandidates.addAll(oreApproaches);
                    } else {
                        defer(oreApproaches.getFirst(), tick, false, dispatchedApproach);
                    }
                    if ("CALC_FAILED".equals(nativeNav.lastFailure())) {
                        failedApproachOrigin = client.player.blockPosition().immutable();
                        failedApproachCells = Set.copyOf(dispatchedApproach);
                        failedApproachTick = tick;
                    }
                    oreApproaches = List.of();
                    if (nativeNav.fatalFailure() != null) return StepTickResult.failed(nativeNav.fatalFailure());
                    failedLocalRoutes++;
                    return StepTickResult.blocked(new UniversalGoalMission.AccessFailure(
                            UniversalGoalMission.Access.UNKNOWN, nativeNav.failureOr("APPROACH_FAILED"),
                            oreCandidates.size(), failedFrontiers, 0,
                            step.gatherSource().requiredPickaxeTier() != ItemRecipe.ToolTier.NONE
                                    && miningBudget(step,searchRadius).tierUses() == 0));
                }
                switch (result) {
                    case MOVING -> {
                        idleTracker.active(tick);
                        return StepTickResult.RUNNING;
                    }
                    case REACHED -> {
                        if (targetBlock != null && world.miningHit(targetBlock) == null) {
                            blockCooldowns.recordFailure(targetBlock, tick);
                            failedGatherApproaches++;
                            targetBlock = null;
                        }
                        lastBreakProgressTick = tick;
                        lastBreakStage = -1;
                        continue; // Chain directly into mining on the SAME tick!
                    }
                    case FAILED -> {
                        if (targetBlock != null) {
                            blockCooldowns.recordFailure(targetBlock, tick);
                            failedGatherApproaches++;
                        }
                        targetBlock = null;
                        return StepTickResult.RUNNING;
                    }
                }
            }

            // Finish already linked pickups first, including on the last allowed replacement.
            // Neither a failed pickup nor a lease change replenishes the step's mining budget.
            if (drops.replacementsExhausted()) return StepTickResult.failed("PICKUP_REPLACEMENT_LIMIT");
            if (!breaking && targetBlock != null && (drops.nearUnsafeDrop(targetBlock)
                    || !hasMaterialContact(targetBlock, step.gatherSource()))) targetBlock = null;

            // 3. Validate current target block or discover best-cost matching block.
            if (targetBlock != null && (!isLoaded(targetBlock) || !matchesGatherBlock(targetBlock, step.gatherSource())
                    || travelledFloors.contains(targetBlock)
                    || protection.inspectHarvestTarget(targetBlock, configSupplier.get().protectStructures()).protectedCell())) {
                boolean brokenNow = handleBrokenOrInvalidTarget(step, tick);
                if (brokenNow && targetBlock != null) continue;
                return StepTickResult.RUNNING;
            }
            if (targetBlock == null) {
                // During a multi-tick chunk scan don't repeat the entire interaction
                // volume every tick. Refresh before choosing a route, or immediately
                // for a pending hint. Every actual hit still uses live validation.
                if (!oreChunks.isEmpty() && preparedNextBlock == null && suspendedResumptionHint == null
                        && usesChunkBlockScan(step.gatherSource())
                        && !scanOreChunks(step.gatherSource(), tick)) {
                    idleTracker.idle(tick, IdleReason.CHUNK_SCAN_SLICE, "ore_scan");
                    return StepTickResult.RUNNING;
                }
                targetBlock = nextStationary(step.gatherSource(), null, tick);
                if (targetBlock != null) {
                    lastBreakProgressTick = tick;
                    lastBreakStage = -1;
                } else {
                    if (usesChunkBlockScan(step.gatherSource())) {
                        if (!scanOreChunks(step.gatherSource(), tick)) {
                            idleTracker.idle(tick, IdleReason.CHUNK_SCAN_SLICE, "ore_scan");
                            return StepTickResult.RUNNING;
                        }
                        if (RecipeCatalog.OBSIDIAN.equals(step.outputItem())
                                && oreCandidates.isEmpty()
                                && (obsidianHarvester().active() || obsidianHarvester().canTry())) {
                            var cast = obsidianHarvester().tick(searchRadius, tick);
                            if (cast == ObsidianHarvester.Outcome.RUNNING) return StepTickResult.RUNNING;
                            if (cast == ObsidianHarvester.Outcome.CAST_COMPLETE) {
                                oreFilter = null;
                                oreChunks.clear();
                                return StepTickResult.RUNNING;
                            }
                        }
                        boolean ore = isOre(step.gatherSource());
                        revisitDeferred(tick);
                        if (awaitingFreshScanEvidence) {
                            awaitingFreshScanEvidence = false;
                            BlockPos here = client.player.blockPosition();
                            ApproachAttemptMemory.Cell playerCell = toCell(here);
                            boolean foundFreshCluster = false;
                            for (BlockPos cand : oreCandidates) {
                                if (deferred.containsKey(cand) || travelledFloors.contains(cand)
                                        || !isLoaded(cand) || !matchesGatherBlock(cand, step.gatherSource())
                                        || !hasSafeHarvestExposure(cand, step.gatherSource())) continue;
                                if (!ore && approachMemory.isNearFailedCluster(toCell(cand), playerCell, 4, 4)) continue;
                                foundFreshCluster = true;
                                break;
                            }
                            if (foundFreshCluster) {
                                failedLocalRoutes = 0;
                                switchingApproach = false;
                            }
                        }
                        if (ore && excavationLegs > 0 && drops.pendingDrops.isEmpty()
                                && activeDescentPlan == null && routedDrop == null && tick >= pickupWaitUntil
                                && totalUsablePickaxeCuts() < reservedTierCuts + 8) {
                            return StepTickResult.replan("APPROACH_TOOL_DEPLETED");
                        }
                        if (ore && !veinHints.isEmpty() && (progressHint != null
                                || OreApproach.preferCut(client.player.blockPosition(), oreCandidates, failedLocalRoutes))
                                && startExcavation(step.gatherSource(), tick, null)) return StepTickResult.RUNNING;
                        if (failedLocalRoutes >= MAX_FAILED_APPROACHES && !oreCandidates.isEmpty()) {
                            // Partial paths and a move to dry land are not a successful approach.
                            // Keep the safe excavation strategy until a live hit, a changed
                            // obstruction, or a new search area, even if the player moved.
                            if (!switchingApproach) {
                                switchingApproach = true;
                                log.info("MCAICORE local_routes_exhausted item={} attempts={} remaining={}",
                                        step.outputItem(), failedLocalRoutes, oreCandidates.size());
                            }
                            if (ore && startExcavation(step.gatherSource(), tick, null)) return StepTickResult.RUNNING;
                            if (!ore && tryGatherPocketEscape(step, tick)) return StepTickResult.RUNNING;
                            if (++unproductiveFrontiers >= 4) {
                                return StepTickResult.blocked(new UniversalGoalMission.AccessFailure(
                                        UniversalGoalMission.Access.UNKNOWN, "NO_RESOURCE_PROGRESS",
                                        0, unproductiveFrontiers, 0, false));
                            }
                            return exploreGatherFrontier(tick);
                        }
                        if (selectOrApproachOre(step.gatherSource(), tick)) {
                            if (targetBlock == null) return StepTickResult.RUNNING;
                        } else {
                            if (nativeNav.fatalFailure() != null) return StepTickResult.failed(nativeNav.fatalFailure());
                            if (!client.player.onGround() && !client.player.isInWater()) return StepTickResult.RUNNING;
                            // An out-of-range block disqualifies that block alone. Exhaust
                            // permitted local alternatives before reporting the boundary.
                            if (ore && startExcavation(step.gatherSource(), tick, null)) return StepTickResult.RUNNING;
                            if (!ore && tryGatherPocketEscape(step, tick)) return StepTickResult.RUNNING;
                            if (step.gatherSource().isTreeLog() && !deferred.isEmpty()
                                    && deferred.values().stream().allMatch(Deferred::forbidden)
                                    && explorationAttempts < MAX_EXPLORE_LEGS) {
                                // A village full of structural logs is not a forest. Keep protection intact.
                                return exploreGatherFrontier(tick);
                            }
                            if (!deferred.isEmpty()) return blockedSource(step,tick);
                            if (rejectedBoundary != null && isLoaded(rejectedBoundary)
                                    && matchesGatherBlock(rejectedBoundary, step.gatherSource()))
                                return StepTickResult.failed(ExecutionBounds.reject(
                                        "PICKUP_OUTSIDE_HOME_RADIUS", world.recordedHome(), rejectedBoundary));
                            return exploreGatherFrontier(tick);
                        }
                    } else {
                        // Continue the bounded local cut before restarting a full chunk scan.
                        // A change of focus is not a resource receipt.
                        if (stoneQuarryMode && quarryStalled(excavationLegs, lastQuarryPickupLeg)) {
                            for (BlockPos hint : veinHints) blockCooldowns.recordFailure(hint, tick);
                            veinHints.clear();
                            stoneQuarryMode = false;
                            progressHint = null;
                            excavationProgress.reset();
                            return exploreGatherFrontier(tick);
                        }
                        if (stoneQuarryMode && !veinHints.isEmpty() && !gatherScanInProgress
                                && startExcavation(step.gatherSource(), tick, null)) return StepTickResult.RUNNING;
                        if (!tickFindBestGatherBlock(step.gatherSource(),
                                failedGatherApproaches >= MAX_FAILED_APPROACHES, tick)) {
                            return StepTickResult.RUNNING;
                        }
                        targetBlock = gatherScanBest;
                        resetGatherBlockScan();
                        if (targetBlock != null && RecipeCatalog.COBBLESTONE.equals(step.outputItem())
                                && isWaterAdjacent(targetBlock) && world.miningHit(targetBlock) == null
                                && !stoneQuarryMode && world.recordedHome() != null
                                && !quarryStalled(excavationLegs, lastQuarryPickupLeg)
                                && seedLocalStoneQuarryHints(step.gatherSource()) && !veinHints.isEmpty()) {
                            stoneQuarryMode = true;
                            targetBlock = null;
                            if (startExcavation(step.gatherSource(), tick, null)) return StepTickResult.RUNNING;
                        }
                        // The first tree can be well outside the home area. Try a short
                        // local cut before walking to a distant exposed cliff.
                        if (RecipeCatalog.COBBLESTONE.equals(step.outputItem()) && world.recordedHome() != null
                                && !stoneQuarryMode && !quarryStalled(excavationLegs, lastQuarryPickupLeg)) {
                            var feet = client.player.blockPosition();
                            double nearestDistSq = targetBlock == null ? Double.POSITIVE_INFINITY
                                    : horizontalDistanceSq(feet, targetBlock);
                            double homeDistSq = horizontalDistanceSq(feet, world.recordedHome());
                            if (ExpeditionLogisticsPolicy.shouldOpenLocalStoneQuarry(
                                    step.outputItem(), nearestDistSq, homeDistSq)
                                    || (client.player.onGround() && !client.player.isInWater()
                                        && allowFieldQuarry(nearestDistSq, homeDistSq, totalUsablePickaxeCuts() - reservedTierCuts))) {
                                boolean quarryReady = seedLocalStoneQuarryHints(step.gatherSource());
                                if (quarryReady && veinHints.isEmpty() && quarryScanCursor < QuarryOffsets.ORDERED.size()) {
                                    return StepTickResult.RUNNING;
                                }
                                if (quarryReady && !veinHints.isEmpty()) {
                                    stoneQuarryMode = true;
                                    if (startExcavation(step.gatherSource(), tick, null)) {
                                        targetBlock = null;
                                        return StepTickResult.RUNNING;
                                    }
                                    stoneQuarryMode = false;
                                }
                            }

                        }
                    }
                    if (targetBlock == null) {
                        if (rejectedBoundary != null) return StepTickResult.failed(ExecutionBounds.reject(
                                "PICKUP_OUTSIDE_HOME_RADIUS", world.recordedHome(), rejectedBoundary));
                        return exploreGatherFrontier(tick);
                    }
                    lastBreakProgressTick = tick;
                    lastBreakStage = -1;
                }
            }

            // 4. Verify line-of-sight reach; if out of reach, delegate approach leg to Baritone.
            if (!ExecutionBounds.possibleContact(world.recordedHome(), targetBlock))
                return StepTickResult.failed(ExecutionBounds.reject("PICKUP_OUTSIDE_HOME_RADIUS", world.recordedHome(), targetBlock));
            if (!world.miningAllowed(targetBlock)) {
                stopBreaking();
                return StepTickResult.failed("MINING_RESTRICTED");
            }
            BlockHitResult hit = world.miningHit(targetBlock);
            if (hit == null) {
                if (breaking) {
                    stopBreaking();
                }
                BlockPos alternative = nextStationary(step.gatherSource(), targetBlock, tick);
                if (alternative != null) {
                    targetBlock = alternative;
                    lastBreakProgressTick = tick;
                    lastBreakStage = -1;
                    continue;
                }
                List<Point> goals = approachCellsFor(targetBlock);
                // Prefer a single, level stance covering the remaining visible trunk.
                // Stop as soon as the live rays work, even before the planned cell.
                BlockPos highest = targetBlock;
                if (trunk) {
                    for (int i = 1; i < clusterRoom; i++) {
                        BlockPos above = highest.above();
                        if (above.equals(lastClusterAnchor)) above = above.above();
                        if (!validLog(above, step.gatherSource(), tick)) break;
                        BlockPos log = above;
                        var shared = goals.stream().filter(p -> p.y() == client.player.getBlockY()
                                && raycastBlock(log, eyeAt(p), 0.25) != null).toList();
                        if (shared.isEmpty()) break;
                        highest = above;
                        goals = shared;
                    }
                }
                if (goals.isEmpty()) {
                    blockCooldowns.recordFailure(targetBlock, tick);
                    failedGatherApproaches++;
                    targetBlock = null;
                    continue;
                }
                BlockPos approachTarget = targetBlock;
                BlockPos upper = highest;
                boolean started = nativeNav.startLeg("GOAL_APPROACH", goals,
                        cell -> isLoaded(approachTarget) && matchesGatherBlock(approachTarget, step.gatherSource())
                                && world.miningHit(approachTarget) != null
                                && (upper.equals(approachTarget) || !validLog(upper, step.gatherSource(), currentTick)
                                        || world.miningHit(upper) != null),
                        tick, C4SegmentedRoute.PLANNING_TIMEOUT);
                if (!started) {
                    blockCooldowns.recordFailure(targetBlock, tick);
                    failedGatherApproaches++;
                    targetBlock = null;
                }
                return StepTickResult.RUNNING;
            }

            // 5. Select appropriate tool (respecting required pickaxe tier), face block, and mine.
            if (!token.equals(tokenSupplier.get())) return StepTickResult.RUNNING;
            if (supportsFeet(targetBlock)) {
                stopBreaking();
                preparedNextBlock = null;
                blockCooldowns.recordFailure(targetBlock, tick);
                targetBlock = null;
                continue;
            }
            var state = client.level.getBlockState(targetBlock);
            if (!selectToolFor(step.gatherSource(), state)
                    || !client.player.getMainHandItem().canDestroyBlock(state, client.level, targetBlock, client.player)) {
                return StepTickResult.replan("NO_VALID_HARVEST_TOOL:" + step.outputItem());
            }
            idleTracker.active(tick);
            long aimCall = Flight.attempt("UniversalGoalExecution.lookAt");
            boolean aligned = turnForMining(hit.getLocation());
            Flight.returned("UniversalGoalExecution.lookAt", aimCall);
            if (!aligned) return StepTickResult.RUNNING;
            if (tick - lastBreakProgressTick >= CoreEngine.STUCK_TIMEOUT) {
                stopBreaking();
                preparedNextBlock = null;
                blockCooldowns.recordFailure(targetBlock, tick);
                targetBlock = null;
                return StepTickResult.RUNNING;
            }
            // Bind the first START as well as subsequent packets. Publication at tick end is too late.
            if (client.getSingleplayerServer() != null)
                dev.mcaicore.fabric.server.IntegratedServerProvenance.arm(tokenSupplier.get(), client.player.getUUID());
            boolean continueVanilla = breaking || tick == continueChainAt;
            if (!breaking) {
                failedGatherApproaches = 0;
                confirmedOrigin = null;
                lastClusterAnchor = targetBlock.immutable();
                previewed = false;
                if (Flight.enabled()) Flight.event("DecisionTrace", "goal.mine", "chosen", targetBlock,
                        "action", "MINE", "face", hit.getDirection(), "reachable", true,
                        "reject", "APPROACH_UNNECESSARY", "deferredDrops", drops.pendingDrops.size());
                for (var item : nearbyDrops(gatherItem)) {
                    drops.beforeBreak(item.getUUID(), item.getItem().getCount());
                }
                recentGatherBreaks.put(targetBlock, tick + PICKUP_EVIDENCE_TICKS);
                breaking = true;
            }
            if (!continueVanilla) {
                long call1 = Flight.attempt("UniversalGoalExecution.clickBlock", "block", targetBlock, "face", hit.getDirection());
                baritone.getPlayerContext().playerController().clickBlock(targetBlock, hit.getDirection());
                Flight.returned("UniversalGoalExecution.clickBlock", call1);
            } else {
                recentGatherBreaks.put(targetBlock, tick + PICKUP_EVIDENCE_TICKS);
                long call2 = Flight.attempt("UniversalGoalExecution.onPlayerDamageBlock", "block", targetBlock, "face", hit.getDirection());
                baritone.getPlayerContext().playerController().onPlayerDamageBlock(targetBlock, hit.getDirection());
                Flight.returned("UniversalGoalExecution.onPlayerDamageBlock", call2);
            }

            // Same-tick break detection (preserves vanilla MultiPlayerGameMode.destroyDelay untouched!).
            if (!matchesGatherBlock(targetBlock, step.gatherSource())) {
                // A mere attempt (or a foreign break seen on the next tick) cannot seed attribution.
                registerGatherRemoval(targetBlock, tick);
                handleBrokenOrInvalidTarget(step, tick);
                if (targetBlock == null) return StepTickResult.RUNNING;
                if (client.player.getMainHandItem().isDamageableItem()) {
                    // A normal held attack consumes the vanilla delay before issuing START.
                    // Starting early can bind the prior durability and provoke ABORT + START.
                    continueChainAt = tick + 1;
                    return StepTickResult.RUNNING;
                }
                continue;
            }

            int stage = client.gameMode.getDestroyStage();
            if (stage > lastBreakStage) {
                lastBreakStage = stage;
                lastBreakProgressTick = tick;
            }
            // Safe client-thread pre-planning while breaking (no extra thread, revalidated before click).
            if (stage >= 4 && !previewed && gained + 1 + reservedItems() < step.targetAmount()) {
                previewed = true;
                var candidate = preplanNextInReachBlock(step.gatherSource(), targetBlock, tick);
                if (candidate != null) {
                    preparedNextBlock = PreparedBlock.capture(client, candidate);
                    Flight.event("Perceived", "goal.preview", "candidate", candidate, "active", targetBlock);
                }
            }
            return StepTickResult.RUNNING;
        }
        return StepTickResult.RUNNING;
    }

    private boolean handleBrokenOrInvalidTarget(PlanStep step, long tick) {
        BlockPos old = targetBlock;
        boolean wasBreaking = breaking;
        boolean vanished = old != null && isLoaded(old) && !matchesGatherBlock(old, step.gatherSource());
        if (wasBreaking && vanished && (isOre(step.gatherSource()) || step.gatherSource().isTreeLog())) {
            for (Direction side : Direction.values()) {
                BlockPos neighbor = old.relative(side);
                if (isLoaded(neighbor) && withinHorizontalRadius(neighbor, searchRadius)
                        && matchesGatherBlock(neighbor, step.gatherSource()) && hasDryExposure(neighbor)
                        && !oreCandidates.contains(neighbor)) {
                    oreCandidates.add(neighbor);
                }
            }
        }
        boolean expectSpawn = wasBreaking && vanished && predictedRemovals.contains(old)
                && recentGatherBreaks.containsKey(old) && !old.equals(confirmedOrigin);
        stopBreaking();
        targetBlock = null;
        if (expectSpawn) {
            int gained = world.inventoryCount(step.outputItem()) - stepInitialItemCount;
            if (remainingBeforePickup(step, gained, old) > 0) {
                BlockPos next = nextStationary(step.gatherSource(), old, tick);
                // At the limit of reach the only visible log can be at eye level. When
                // the rest of the trunk needs an approach, don't wait for the first
                // item to land and walk all the way to it before resuming the cut.
                if (next == null && step.gatherSource().isTreeLog() && activeDescentPlan == null) {
                    for (BlockPos neighbor : List.of(old.below(), old.above())) {
                        if (continuingTrunk(step.gatherSource(), neighbor, tick)) {
                            next = neighbor;
                            break;
                        }
                    }
                }
                if (next != null) {
                    targetBlock = next;
                    lastBreakProgressTick = tick;
                    lastBreakStage = -1;
                    return true;
                }
            }
            // Immediate Origin-Catch for exposed-edge / high-value blocks:
            // step onto the vacated safe block immediately so the player's vanilla pickup box
            // intercepts the popped ItemEntity in mid-air at tick 10 before gravity pulls it off a cliff!
            if (old != null && (PickupDescentPolicy.isHighValueItem(step.outputItem()) || exposedDropEdge(old))
                    && client.player.onGround()
                    && Math.abs(old.getY() - client.player.getBlockY()) <= 1
                    && old.distSqr(client.player.blockPosition()) <= 9
                    && !old.equals(client.player.blockPosition())
                    && ExecutionBounds.contains(world.recordedHome(), old)
                    && !protection.isProtectedForTravel(old)
                    && PickupTerrain.walkable(client, toPoint(old))) {
                Point catchPt = toPoint(old);
                if (!nativeNav.isActive() && nativeNav.startLeg("GOAL_PICKUP", List.of(catchPt),
                        cell -> catchPt.equals(cell), tick, 20, false)) {
                    originCatchPos = old.immutable();
                }
            }
            pickupWaitUntil = tick + GatherDrops.SPAWN_GRACE;
        }
        preparedNextBlock = null;
        return wasBreaking && vanished;
    }

    private boolean continuingTrunk(ItemRecipe.GatherSource source, BlockPos pos, long tick) {
        return source.isTreeLog() && pos != null && lastClusterAnchor != null
                && pos.getX() == lastClusterAnchor.getX() && pos.getZ() == lastClusterAnchor.getZ()
                && Math.abs(pos.getY() - lastClusterAnchor.getY()) == 1 && validLog(pos, source, tick);
    }

    private boolean withinPickupEnvelope(BlockPos pos) {
        if (drops.nearUnsafeDrop(pos)) return false;
        if (ExecutionBounds.possibleContact(world.recordedHome(), pos)) return true;
        rejectedBoundary = pos.immutable();
        return false;
    }

    private boolean validLog(BlockPos pos, ItemRecipe.GatherSource source, long tick) {
        return isLoaded(pos) && withinHorizontalRadius(pos, searchRadius) && !travelledFloors.contains(pos)
                && !blockCooldowns.isOnCooldown(pos, tick) && matchesGatherBlock(pos, source)
                && !drops.nearUnsafeDrop(pos) && ExecutionBounds.possibleContact(world.recordedHome(), pos)
                && hasDryExposure(pos) && world.miningAllowed(pos)
                && !protection.previewHarvestTarget(pos, configSupplier.get().protectStructures()).protectedCell();
    }

    private int reservedItems() {
        int count = 0;
        for (var entry : drops.pendingDrops.entrySet()) {
            var pending = entry.getValue();
            if (!pending.abandonedUnsafe && client.level.getEntity(entry.getKey()) instanceof ItemEntity item
                    && item.isAlive() && gatherItem.equals(ClientCraftingExecutor.itemIdOf(item.getItem())))
                count += Math.max(0, item.getItem().getCount() - pending.preexisting);
        }
        return count;
    }

    private boolean exposedDropEdge(BlockPos origin) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos neighbor = origin.relative(side);
            if (!isLoaded(neighbor)) return true;
            if (client.level.getBlockState(neighbor).isAir()
                    && client.level.getBlockState(neighbor.below()).isAir()
                    && client.level.getBlockState(neighbor.below(2)).isAir()) return true;
        }
        return false;
    }

    private int remainingBeforePickup(PlanStep step, int gained, BlockPos justBroken) {
        // After a loss, drain pending drops and observe each replacement before cutting again.
        if (routedDrop != null || drops.hasUnsafeDrops()) return 0;
        // Reserve one expected item until the spawn packet arrives. Never credit this projection.
        int projected = gained;
        boolean awaitingSpawn = justBroken != null && !justBroken.equals(confirmedOrigin);
        int liveDrops = 0;
        for (var entry : drops.pendingDrops.entrySet()) {
            var pending = entry.getValue();
            if (pending.abandonedUnsafe || !(client.level.getEntity(entry.getKey()) instanceof ItemEntity item)
                    || !item.isAlive() || !gatherItem.equals(ClientCraftingExecutor.itemIdOf(item.getItem()))) continue;
            projected += Math.max(0, item.getItem().getCount() - pending.preexisting);
            liveDrops++;
            if (pending.origin.equals(justBroken)) awaitingSpawn = false;
        }
        if (liveDrops == 0) sweepingClusterDrops = false;
        if (sweepingClusterDrops) return 0;
        if (awaitingSpawn) projected++;
        int room = CLUSTER_DROP_BATCH_CAP - liveDrops - (awaitingSpawn ? 1 : 0);
        if (projected >= step.targetAmount() || room <= 0) {
            sweepingClusterDrops = liveDrops > 0;
            return 0;
        }
        // Never defer pickup if a high-value drop fell away or is falling over an edge, or if drops are aging.
        boolean highVal = PickupDescentPolicy.isHighValueItem(step.outputItem());
        // Do not commit another cut while a valuable item can still slide over a ledge.
        if (highVal && awaitingSpawn && exposedDropEdge(justBroken)) return 0;
        long gameTime = client.level.getGameTime();
        for (var entry : drops.pendingDrops.entrySet()) {
            var pending = entry.getValue();
            if (pending.abandonedUnsafe) continue;
            if (client.level.getEntity(entry.getKey()) instanceof ItemEntity item && item.isAlive()) {
                if (highVal && exposedDropEdge(pending.origin)) return 0;
                if (gameTime - (pending.landingUntil - 25) > (highVal ? 80 : 240)) return 0;
                if (highVal && (item.distanceToSqr(client.player) > 3.0 * 3.0
                        || item.blockPosition().getY() < client.player.blockPosition().getY() - 1)) {
                    return 0;
                }
            }
        }
        return Math.min(room, step.targetAmount() - projected);
    }

    private boolean hasMaterialContact(BlockPos pos, ItemRecipe.GatherSource source) {
        // Stone and deepslate have plentiful alternatives. Avoid emptying a ledge or
        // one-block recess just because its face is reachable from across a gap.
        if (!RecipeCatalog.COBBLESTONE.equals(source.itemId())
                && !"minecraft:cobbled_deepslate".equals(source.itemId())) return true;
        return PickupTerrain.hasSupportedContact(client, pos, cell -> ExecutionBounds.contains(world.recordedHome(), cell)
                && withinHorizontalRadius(cell, searchRadius + 8) && !protection.isProtectedForTravel(cell));
    }

    private int exposedDropDepth(BlockPos origin) {
        return PickupTerrain.maxAdjacentDropDepth(origin,
                pos -> isLoaded(pos) && client.level.getBlockState(pos).getCollisionShape(client.level, pos).isEmpty(),
                6);
    }

    private boolean hasMultiStepDropExit(BlockPos origin, BlockPos player) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos col = origin.relative(side);
            if (!isLoaded(col) || !client.level.getBlockState(col).getCollisionShape(client.level, col).isEmpty()) continue;
            int depth = 0;
            for (int dy = 1; dy <= 6; dy++) {
                BlockPos below = col.below(dy);
                if (!isLoaded(below) || !client.level.getBlockState(below).getCollisionShape(client.level, below).isEmpty()) break;
                depth = dy;
            }
            if (depth > PickupDescentPolicy.MAX_SAFE_NO_DAMAGE_DROP) {
                BlockPos landing = col.below(depth);
                boolean exit = PickupTerrain.hasExit(landing, player,
                        cell -> isLoaded(cell) && ExecutionBounds.contains(world.recordedHome(), cell)
                                && !protection.isProtectedForTravel(cell) && PickupTerrain.walkable(client, toPoint(cell)),
                        cell -> clear(toPoint(cell)));
                if (!exit) return false;
            }
        }
        return true;
    }

    private boolean needsCloserLedgeStance(BlockPos pos) {
        if (client.player == null) return false;
        int depth = exposedDropDepth(pos);
        if (depth <= PickupDescentPolicy.MAX_SAFE_NO_DAMAGE_DROP) return false;
        BlockPos player = client.player.blockPosition();
        return PickupTerrain.requiresFlushStanceOrVerifiedExit(
                depth, horizontalDistanceSq(player, pos), hasMultiStepDropExit(pos, player));
    }

    private boolean supportsFeet(BlockPos block) {
        var box = client.player.getBoundingBox();
        return block.getY() == client.player.blockPosition().getY() - 1
                && box.maxX > block.getX() && box.minX < block.getX() + 1
                && box.maxZ > block.getZ() && box.minZ < block.getZ() + 1;
    }

    private boolean isValidImmediateTarget(BlockPos pos, ItemRecipe.GatherSource source, long tick) {
        return pos != null && !supportsFeet(pos) && isLoaded(pos) && matchesGatherBlock(pos, source)
                && !drops.nearUnsafeDrop(pos) && ExecutionBounds.possibleContact(world.recordedHome(), pos)
                && withinHorizontalRadius(pos, searchRadius) && !travelledFloors.contains(pos)
                && !blockCooldowns.isOnCooldown(pos, tick) && world.miningHit(pos) != null
                && !needsCloserLedgeStance(pos)
                && hasMaterialContact(pos, source)
                && ((!source.isTreeLog() && source.requiredPickaxeTier() == ItemRecipe.ToolTier.NONE) || hasDryExposure(pos))
                && !protection.previewHarvestTarget(pos, configSupplier.get().protectStructures()).protectedCell();
    }

    private BlockPos nextStationary(ItemRecipe.GatherSource source, BlockPos previous, long tick) {
        var hint = preparedNextBlock;
        preparedNextBlock = null;
        var resumeHint = suspendedResumptionHint;
        suspendedResumptionHint = null;
        if (stepOwner == null || !stepOwner.equals(tokenSupplier.get())) return null;
        if (hint != null) {
            if (isLoaded(hint.pos) && hint.current(client) && isValidImmediateTarget(hint.pos, source, tick)) return hint.pos;
            Flight.event("Rejected", "goal.preview", "candidate", hint.pos, "reason", "STALE_OR_INACCESSIBLE");
        }
        if (resumeHint != null && !resumeHint.equals(previous) && isValidImmediateTarget(resumeHint, source, tick)) {
            return resumeHint;
        }
        return preplanNextInReachBlock(source, previous, tick);
    }

    /** Bounded local observation. No task, input, active target, navigation or tool mutations. */
    private BlockPos preplanNextInReachBlock(ItemRecipe.GatherSource source, BlockPos previous, long tick) {
        Vec3 eye = client.player.getEyePosition();
        double range = Math.min(client.player.blockInteractionRange(), searchRadius + 1.0);
        BlockPos min = BlockPos.containing(eye.add(-range, -range, -range));
        BlockPos max = BlockPos.containing(eye.add(range, range, range));
        BlockPos best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (BlockPos p : BlockPos.betweenClosed(min, max)) {
            if (p.equals(previous) || !GatherScanSlice.inRange(eye, p, range)
                    || !isValidImmediateTarget(p, source, tick)) continue;
            double score = evaluateBlockCost(p, source, true, tick).total();
            // Equal clamped costs used to pick the first block in coordinate order.
            score += Math.max(0, Math.sqrt(client.player.distanceToSqr(Vec3.atCenterOf(p))) - 1.25)
                    / ActionCostModel.WALK_BLOCKS_PER_TICK;
            if (score < bestScore) {
                bestScore = score;
                best = p.immutable();
            }
        }
        if (best != null && Flight.enabled()) Flight.event("Perceived", "goal.stationary",
                "candidate", best, "cost", bestScore, "basis", "VISIBLE_FACE_MIN_COST");
        return best;
    }

    /**
     * Fixed-target mining fallback after cave approaches have failed. Each leg
     * exposes one supported step, then hands movement back to native Baritone.
     * Terrain breaks never enter the resource pickup ledger.
     */
    private boolean permittedResource(BlockPos pos) {
        return world.miningAllowed(pos)
                && !protection.previewHarvestTarget(pos, configSupplier.get().protectStructures()).protectedCell();
    }

    // Sample the failed approach from its original origin. Movement alone is not
    // evidence of an opened passage. A changed sample permits a fresh live check.
    private long accessRevision(BlockPos from, BlockPos to) {
        long signature = 1;
        int n = Math.clamp((int)Math.ceil(Math.sqrt(from.distSqr(to))), 1, 48);
        for (int i = 0; i <= n; i++) {
            BlockPos p = from.offset((to.getX()-from.getX())*i/n, (to.getY()-from.getY())*i/n,
                    (to.getZ()-from.getZ())*i/n);
            if (!isLoaded(p)) return Long.MIN_VALUE;
            signature = 31*signature + Block.getId(client.level.getBlockState(p));
            signature = 31*signature + Block.getId(client.level.getBlockState(p.above()));
        }
        return signature;
    }

    private static ApproachAttemptMemory.Cell toCell(BlockPos pos) {
        return new ApproachAttemptMemory.Cell(pos.getX(), pos.getY(), pos.getZ());
    }

    private static Set<ApproachAttemptMemory.Cell> toCells(List<Point> points) {
        if (points == null || points.isEmpty()) return Set.of();
        var set = new HashSet<ApproachAttemptMemory.Cell>(points.size() * 2);
        for (Point p : points) {
            if (p != null) set.add(new ApproachAttemptMemory.Cell(p.x(), p.y(), p.z()));
        }
        return set;
    }

    static double approxBlockTravel(BlockPos from, BlockPos to) {
        double horiz = Math.hypot(to.getX() - from.getX(), to.getZ() - from.getZ());
        int dy = to.getY() - from.getY();
        double vert = dy > 0 ? dy * 6.5 : (-dy) * 3.5;
        if (Math.abs(dy) > 3) vert += (Math.abs(dy) - 3) * 8.0;
        return horiz / ActionCostModel.WALK_BLOCKS_PER_TICK + vert;
    }

    private void defer(BlockPos pos, long tick, boolean forbidden) {
        defer(pos, tick, forbidden, List.of());
    }

    private void defer(BlockPos pos, long tick, boolean forbidden, List<Point> triedStances) {
        if (gatherSource != null && gatherSource.isTreeLog()) rejectLog(pos, forbidden ? 400 : 60);
        var from = client.player.blockPosition().immutable();
        long rev = accessRevision(from, pos);
        approachMemory.recordFailure(toCell(pos), toCell(from), rev, availableTools(),
                forbidden, toCells(triedStances), tick);
        if (deferred.containsKey(pos)) return;
        if (deferred.size() >= 64) {
            var evicted = deferred.pollFirstEntry();
            if (evicted != null) approachMemory.remove(toCell(evicted.getKey()));
        }
        deferred.put(pos, new Deferred(from, rev, forbidden));
        if (!forbidden && !blockCooldowns.isOnCooldown(pos, tick)) blockCooldowns.recordFailure(pos, tick);
        Flight.plan("goal.defer","pos",pos,"reason",forbidden ? "PROTECTED" : "LOCAL_ROUTE",
                "deferred",deferred.size(),"cooldowns",blockCooldowns.size());
    }

    private void revisitDeferred(long tick) {
        if (deferred.isEmpty() || tick % 8 != 0) return;
        int tools = availableTools();
        lastTools = tools;
        ApproachAttemptMemory.Cell playerCell = toCell(client.player.blockPosition());
        var it = deferred.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            var pos = entry.getKey();
            var old = entry.getValue();
            if (!isLoaded(pos)) continue;
            if (!matchesGatherBlock(pos,gatherSource)) {
                approachMemory.remove(toCell(pos));
                it.remove();
                continue;
            }
            boolean permitted = permittedResource(pos);
            if (!permitted) continue;
            long rev = old.forbidden() ? old.revision() : accessRevision(old.from(), pos);
            if (!old.forbidden() && rev == Long.MIN_VALUE) continue;
            var retry = approachMemory.evaluateRetry(toCell(pos), playerCell, rev, tools,
                    true, Set.of(), tick);
            if (retry == ApproachAttemptMemory.RetryReason.NONE) continue;
            blockCooldowns.clearKey(pos);
            boolean exposed = hasSafeHarvestExposure(pos, gatherSource);
            if (retry == ApproachAttemptMemory.RetryReason.GEOMETRY_CHANGED
                    || retry == ApproachAttemptMemory.RetryReason.CAPABILITY_CHANGED
                    || (retry == ApproachAttemptMemory.RetryReason.PERMISSION_CHANGED && exposed)) {
                failedLocalRoutes = 0;
                switchingApproach = false;
                awaitingFreshScanEvidence = false;
                reachableComponent.invalidate();
                excavationVisited.clear();
                progressHint = null;
                blockedSince = -1;
            }
            if (exposed && !oreCandidates.contains(pos)) oreCandidates.add(pos);
            it.remove();
        }
    }

    private StepTickResult blockedSource(PlanStep step, long tick) {
        if (blockedSince < 0) {
            blockedSince = tick;
            log.info("MCAICORE source_blocked item={} deferred={} cooldowns={} candidates={} hints={} reason={}",
                    step.outputItem(), deferred.size(),blockCooldowns.size(),oreCandidates.size(),veinHints.size(),nativeNav.lastFailure());
        }
        boolean forbidden = deferred.values().stream().allMatch(Deferred::forbidden);
        var tier = step.gatherSource().requiredPickaxeTier();
        boolean needsTool = tick == blockedSince && tier != ItemRecipe.ToolTier.NONE
                && miningBudget(step,searchRadius).tierUses() == 0;
        return StepTickResult.blocked(new UniversalGoalMission.AccessFailure(
                forbidden ? UniversalGoalMission.Access.FORBIDDEN : UniversalGoalMission.Access.TEMPORARY,
                forbidden ? "PROTECTED" : "APPROACH_EXHAUSTED",0,failedFrontiers,tick-blockedSince,needsTool));
    }

    private boolean tryGatherPocketEscape(PlanStep step, long tick) {
        if (world.recordedHome() == null || !world.hasUsablePickaxe()) return false;
        BlockPos playerPos = client.player.blockPosition();
        BlockPos homePos = world.recordedHome();
        if (playerPos.distSqr(homePos) <= 16) return false;
        boolean undergroundOrTrapped = playerPos.getY() < homePos.getY() - 2
                || LocalReachabilityFilter.classify(client, playerPos,
                        List.of(toPoint(homePos)), true,
                        p -> ExecutionBounds.contains(homePos, p),
                        protection::isProtectedForTravel)
                        == LocalReachabilityFilter.Verdict.PROVEN_TRAPPED_PLAYER_POCKET;
        if (undergroundOrTrapped && startExcavation(step.gatherSource(), tick, homePos)) {
            log.info("MCAICORE gather_pocket_escape item={} player={} home={}",
                    step.outputItem(), playerPos, homePos);
            return true;
        }
        return false;
    }

    private boolean startExcavation(ItemRecipe.GatherSource source, long tick, BlockPos pickupTarget) {
        return startExcavation(source, tick, pickupTarget, false);
    }

    private boolean startExcavation(ItemRecipe.GatherSource source, long tick, BlockPos pickupTarget,
                                    boolean stairToDrop) {
        if (excavationLegs >= MAX_EXCAVATION_SAFETY_CEILING || tokenSupplier.get() == null) return false;
        BlockPos player = client.player.blockPosition();
        BlockPos home = world.recordedHome();
        boolean ascending = source == null && pickupTarget != null && returnStarted >= 0;
        boolean oreCut = source != null && pickupTarget == null && isOre(source);
        if (source != null && !oreCut && pickupTarget == null) {
            veinHints.removeIf(pos -> drops.nearUnsafeDrop(pos) || !isLoaded(pos) || !matchesGatherBlock(pos, source)
                    || !ExecutionBounds.contains(home, pos));
        }
        if (veinHints.isEmpty() && pickupTarget == null) {
            log.info("MCAICORE autonomy_excavation_no_loaded_vein resource={} player={}",
                    source == null ? "escape" : source.itemId(), player.toShortString());
            return false;
        }
        BlockPos returnAnchor = world.recordedHome();
        if (oreCut && rankedHints == null) {
            if (ranking == null) ranking = new OreApproach(player, veinHints, reservedTierCuts);
            if (!ranking.advance(p -> ExecutionBounds.contains(home, p) && !deferred.containsKey(p)
                    && !blockCooldowns.isOnCooldown(p, tick),
                    p -> exposedDropEdge(p) || !isLoaded(p.below())
                            || client.level.getBlockState(p.below()).isAir(),
                    System.nanoTime() + 300_000L)) return true;
            rankedHints = ranking.ranked();
            ranking = null;
        }
        var hints = pickupTarget != null ? List.of(pickupTarget)
                : oreCut ? rankedHints.stream().filter(p -> !deferred.containsKey(p)
                        && !blockCooldowns.isOnCooldown(p, tick) && !drops.nearUnsafeDrop(p)
                        && isLoaded(p) && matchesGatherBlock(p, source) && permittedResource(p)).limit(4).toList()
                : veinHints.stream().filter(p -> !deferred.containsKey(p) && !blockCooldowns.isOnCooldown(p,tick))
                    .sorted(Comparator.comparingDouble(p -> combinedTargetScore(Math.sqrt(player.distSqr(p)), p, returnAnchor)))
                    .limit(12).filter(p -> {
                        if (permittedResource(p)) return true;
                        defer(p,tick,true);
                        return false;
                    }).toList();
        if (hints.isEmpty()) {
            if (oreCut) rankedHints = null;
            return false;
        }
        if (!client.player.onGround() || client.player.isInWater() || !standable(toPoint(player))) {
            return pickupTarget == null && approachDryExcavationStart(player, tick);
        }
        if (pickupTarget == null) {
            BlockPos focus = progressHint != null && hints.contains(progressHint) ? progressHint : hints.getFirst();
            double distance = digDistance(player,focus);
            int totalPickCuts = totalUsablePickaxeCuts();
            var verdict = excavationProgress.observeStep(focus, distance, totalPickCuts, reservedTierCuts + 2);
            progressHint = focus;
            if (verdict == ExecutionContract.LyapunovProgressMonitor.Verdict.STALLED_NO_PROGRESS) {
                defer(focus, tick, false);
                progressHint = null;
                excavationProgress.reset();
                // Keep failed landings excluded. Re-rank from here, avoiding the same small pocket.
                if (oreCut) {
                    for (BlockPos p : rankedHints) if (p.distSqr(focus) <= 16) blockCooldowns.recordFailure(p, tick);
                    rankedHints = null;
                    return true;
                }
                BlockPos stalledFocus = focus;
                BlockPos nextFocus = hints.stream().filter(h -> !h.equals(stalledFocus)).findFirst().orElse(null);
                if (nextFocus == null) {
                    recordPrimaryStepFailure("EXCAVATION_STALLED");
                    return false;
                }
                progressHint = nextFocus;
                excavationProgress.observeStep(nextFocus, digDistance(player, nextFocus), totalPickCuts, reservedTierCuts + 2);
                focus = nextFocus;
            }
            if (verdict == ExecutionContract.LyapunovProgressMonitor.Verdict.RESOURCE_FLOOR_REACHED
                    || verdict == ExecutionContract.LyapunovProgressMonitor.Verdict.HARD_SAFETY_CEILING) {
                recordPrimaryStepFailure(verdict.name());
                return false;
            }
            hints = List.of(focus);
        }
        // Avoid transporting the same cavity penalty indefinitely around a
        // horizontal ring. All candidates still require a safe floor and cut.
        boolean detoured = oreCut && OreApproach.skirtingCavity(player, hints.getFirst(), excavationTrail.reversed());
        BlockPos candidate = null;
        List<BlockPos> clearance = List.of();
        double best = Double.POSITIVE_INFINITY;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            for (int dy : new int[]{-1, 0, 1}) {
                if (pickupTarget != null && player.getY() == pickupTarget.getY() && dy != 0) continue;
                BlockPos landing = player.relative(side).offset(0, dy, 0);
                if (oreCut && !OreApproach.productiveStep(player, landing, hints.getFirst())) continue;
                if (pickupTarget != null && source != null
                        && (stairToDrop || player.getY() - pickupTarget.getY() > PickupDescentPolicy.MAX_SAFE_NO_DAMAGE_DROP)
                        && !deepStep(player, landing, pickupTarget)) continue;
                if (!ExecutionBounds.contains(home, landing)
                        || (pickupTarget == null && !withinOutboundExcavationMargin(home, player, landing))
                        || !withinStepOrHomeBound(home, originAnchor, landing, searchRadius)
                        || (pickupTarget == null ? excavationVisited.contains(landing) || blockCooldowns.isOnCooldown(landing, tick)
                            : ascending ? dy < 0 || returnDetours.contains(landing)
                            : digDistance(landing, pickupTarget) >= digDistance(player, pickupTarget))
                        // A stone stratum is a valid floor. Keep the floor intact via travelledFloors.
                        || (source != null && !stoneQuarryMode && isLoaded(landing.below())
                            && matchesGatherBlock(landing.below(), source))
                        || world.validateHomeGround(landing, true) != null) continue;
                var cells = new ArrayList<BlockPos>();
                for (int y = Math.max(player.getY(), landing.getY()) + 1; y >= landing.getY(); y--) {
                    cells.add(landing.atY(y));
                }
                // Baritone's ascent also needs clearance above the launch cell.
                if (dy > 0) cells.addFirst(player.above(2));
                if (cells.stream().anyMatch(pos -> !excavationCellSafe(pos))) continue;
                double score = hints.stream().mapToDouble(pos ->
                        digDistance(landing, pos) - 0.1 * digDistance(player, pos)).min().orElseThrow();
                // Manhattan distance gives every outbound direction the same cost.
                // Break ties toward a compact staircase and already clear terrain.
                if (pickupTarget == null) {
                    int cuts = 0;
                    for (BlockPos cell : cells) if (!clear(toPoint(cell))) cuts++;
                    if (oreCut) {
                        var focus = hints.getFirst();
                        score = OreApproach.landingCost(player, landing, focus, excavationTrail.peekLast());
                        // Prefer intact rock to breaking through into a dark open chamber.
                        if (player.distSqr(focus) > 36 && landing.getY() < player.getY()
                                && !client.level.canSeeSky(player) && opensCavity(landing, side)) {
                            score += detoured && !world.hasHostileThreat() ? .25 : 4;
                        }
                        if (detoured && landing.getY() == player.getY()) {
                            // Extend the current bypass instead of turning back towards
                            // the original obstructed column on the very next step.
                            var previous = excavationTrail.peekLast();
                            if (!player.subtract(previous).equals(landing.subtract(player))) score += 2.5;
                        }
                    }
                    score += staircaseTieBreak(landing, hints.getFirst(), cuts);
                }
                if (ascending) score -= dy * 2;
                if (score >= best) continue;
                best = score;
                candidate = landing;
                clearance = cells;
            }
        }
        if (candidate == null) {
            if (pickupTarget != null) return false;
            // Revisit a confirmed earlier landing before abandoning the cave.
            // Previously attempted cells remain excluded so the next branch differs.
            for (int attempts = 0; attempts < 3 && !excavationTrail.isEmpty(); attempts++) {
                BlockPos prior = excavationTrail.removeLast();
                if (!prior.equals(player) && startHomeLeg("GOAL_EXCAVATION_BACKTRACK", prior, tick)) {
                    excavationLanding = prior;
                    excavationDeparture = null;
                    return true;
                }
            }
            log.info("MCAICORE autonomy_excavation_no_safe_step resource={} player={} candidates={}",
                    source == null ? "escape" : source.itemId(), player.toShortString(), veinHints.size());
            return false;
        }
        if (pickupTarget == null && candidate.getY() < player.getY()
                && home != null && candidate.getY() < home.getY()) {
            if (world.validateHomeGround(player, true) != null) return false;
            int projectedTrail = loopTrail.estimateReturnDistance(toWaypoint(home), toWaypoint(player)) + 2;
            int projectedDepth = Math.max(0, home.getY() - candidate.getY());
            // Check actual return food above the sprint floor (6), without adding a new surface search radius.
            int returnFood = Math.ceilDiv(projectedTrail + 3 * projectedDepth, 40);
            int availableReturnFood = Math.max(0, client.player.getFoodData().getFoodLevel() - 6)
                    + FoodPolicy.calculateCleanFoodScore(world.collectPlayerFoodCandidates());
            if (availableReturnFood < returnFood) {
                int verified = verifiedReturnDistance(home, player, projectedTrail - 2);
                returnFood = Math.ceilDiv(verified + 2 + 3 * projectedDepth, 40);
            }
            if (returnFood > 0 && availableReturnFood < returnFood) {
                recordPrimaryStepFailure("INSUFFICIENT_RETURN_FOOD");
                log.info("MCAICORE autonomy_excavation_descent_blocked reason=INSUFFICIENT_RETURN_FOOD depth={} food={} avail={} need={}",
                        projectedDepth, client.player.getFoodData().getFoodLevel(), availableReturnFood, returnFood);
                return false;
            }
        }
        Flight.plan("goal.excavation", "sourceCategory", "UNFILTERED_ORE_HINT", "leg", excavationLegs);
        if (ascending) {
            returnDetours.add(player);
            returnDetours.add(candidate);
        }
        excavationVisited.add(player);
        excavationVisited.add(candidate);
        excavationLanding = candidate;
        excavationDeparture = player;
        excavationClearance = clearance;
        excavationLegs++;
        if (excavationLegs == 1 || excavationLegs % 10 == 0) {
            log.info("MCAICORE autonomy_excavation resource={} leg={} player={} landing={} hint={}",
                    source == null ? "escape" : source.itemId(), excavationLegs, player.toShortString(),
                    candidate.toShortString(), hints.getFirst().toShortString());
        }
        return true;
    }

    static BlockPos nearestDryFooting(BlockPos player, java.util.Collection<BlockPos> footprints,
                                      Set<BlockPos> tried, java.util.function.Predicate<BlockPos> allowed) {
        return footprints.stream().filter(p -> !player.equals(p) && !tried.contains(p))
                .filter(allowed).min(Comparator.comparingDouble(player::distSqr)).orElse(null);
    }

    private boolean approachDryExcavationStart(BlockPos player, long tick) {
        var goals = new ArrayList<Point>();
        for (int dy = -3; dy <= 4; dy++) {
            for (int dx = -5; dx <= 5; dx++) {
                for (int dz = -5; dz <= 5; dz++) {
                    if (dx * dx + dz * dz > 25) continue;
                    BlockPos cell = player.offset(dx, dy, dz);
                    if (cell.equals(player) || triedExcavationStarts.contains(cell)
                            || !standable(toPoint(cell)) || world.validateHomeGround(cell, true) != null
                            || !withinStepOrHomeBound(world.recordedHome(), originAnchor, cell, searchRadius)
                            || !homeTravelAllowed(cell) || blockCooldowns.isOnCooldown(cell, tick)
                            || !PickupTerrain.walkable(client, toPoint(cell))) continue;
                    goals.add(toPoint(cell));
                }
            }
        }
        if (triedExcavationStarts.size() >= 18) return false;
        // A failed ore approach can end in open water beyond the small local probe.
        // Reuse a real dry footprint instead of spending the next frontier on the same lake.
        if (goals.isEmpty()) {
            var known = new java.util.LinkedHashSet<BlockPos>();
            if (lastStepFooting != null) known.add(lastStepFooting);
            for (var wp : loopTrail.snapshot().reversed()) {
                known.add(fromWaypoint(wp));
                if (known.size() >= 12) break;
            }
            if (world.recordedHome() != null) known.add(world.recordedHome());
            BlockPos shore = nearestDryFooting(player, known, triedExcavationStarts, cell ->
                    withinStepOrHomeBound(world.recordedHome(), originAnchor, cell, searchRadius)
                    && homeTravelAllowed(cell) && !blockCooldowns.isOnCooldown(cell, tick)
                    && world.validateHomeGround(cell, true) == null && standable(toPoint(cell))
                    && PickupTerrain.walkable(client, toPoint(cell)));
            if (shore != null) goals.add(toPoint(shore));
        }
        var nearest = goals.stream().sorted(Comparator.comparingDouble(p -> blockPos(p).distSqr(player)))
                .limit(6).toList();
        if (nearest.isEmpty()) return false;
        nearest.forEach(point -> triedExcavationStarts.add(blockPos(point)));
        if (!nativeNav.startLeg("GOAL_FIND_DRY_EXCAVATION_SITE", nearest, nearest::contains,
                tick, C4SegmentedRoute.PLANNING_TIMEOUT)) return false;
        excavationLanding = blockPos(nearest.getFirst());
        excavationDeparture = null;
        return true;
    }

    // Strictly below the smallest 0.5 progress increment. Never override safety
    // or trade a closer landing for less digging.
    static double staircaseTieBreak(BlockPos landing, BlockPos focus, int cuts) {
        double radius = Math.sqrt(horizontalDistanceSq(landing, focus));
        return 0.05 * Math.clamp(cuts, 0, 4) + 0.04 * radius / (1 + radius);
    }

    private static double digDistance(BlockPos from, BlockPos to) {
        return Math.abs(from.getY() - to.getY()) * 1.5
                + Math.abs(from.getX() - to.getX()) + Math.abs(from.getZ() - to.getZ());
    }

    // Both mining paths need the same client-side provenance. A swing is not
    // evidence of removal. Call only on a synchronous match -> absence transition.
    private void registerGatherRemoval(BlockPos pos, long tick) {
        BlockPos origin = pos.immutable();
        recentGatherBreaks.put(origin, tick + PICKUP_EVIDENCE_TICKS);
        predictedRemovals.add(origin);
        drops.mining(origin, client.level.getGameTime());
    }

    private StepTickResult tickExcavation(ItemRecipe.GatherSource source, long tick) {
        if (nativeNav.isActive()) {
            var result = nativeNav.tick(tick);
            if (result == NativeBaritoneNavigator.Result.MOVING) return StepTickResult.RUNNING;
            if (result == NativeBaritoneNavigator.Result.REACHED && excavationDeparture != null) {
                excavationTrail.addLast(excavationDeparture);
                if (returnStarted < 0 && stairHistory.size() < 512) stairHistory.add(excavationDeparture);
            }
            if (result == NativeBaritoneNavigator.Result.FAILED) {
                blockCooldowns.recordFailure(excavationLanding, tick);
                if (progressHint != null) {
                    defer(progressHint, tick, false);
                    progressHint = null;
                }
            }
            finishExcavationLeg(source);
            return StepTickResult.RUNNING;
        }
        if (tokenSupplier.get() == null || !ExecutionBounds.contains(world.recordedHome(), excavationLanding)
                || world.validateHomeGround(excavationLanding, true) != null) {
            finishExcavationLeg(source);
            return StepTickResult.RUNNING;
        }
        if (excavationBlock != null && clear(toPoint(excavationBlock))) {
            stopBreaking();
            excavationBlock = null;
        }
        for (BlockPos pos : excavationClearance) {
            if (!ExecutionBounds.contains(world.recordedHome(), pos) || !excavationCellSafe(pos)) {
                finishExcavationLeg(source);
                return StepTickResult.RUNNING;
            }
            if (clear(toPoint(pos))) continue;
            if (!pos.equals(excavationBlock)) {
                excavationBlock = pos;
                excavationBreakStarted = tick;
            }
            BlockHitResult hit = world.miningHit(pos);
            var state = client.level.getBlockState(pos);
            if (hit == null || tick - excavationBreakStarted >= CoreEngine.STUCK_TIMEOUT
                    || !(softExcavationBlock(state) ? selectSoftTool(state)
                    : selectToolFor(EXCAVATION_TOOL, state))) {
                finishExcavationLeg(source);
                return StepTickResult.RUNNING;
            }
            long aimCall = Flight.attempt("UniversalGoalExecution.lookAt");
            boolean aligned = turnForMining(hit.getLocation());
            Flight.returned("UniversalGoalExecution.lookAt", aimCall);
            if (!aligned) return StepTickResult.RUNNING;
            boolean resource = source != null && source.itemId().equals(gatherItem)
                    && matchesGatherBlock(pos, source);
            if (!breaking) {
                breaking = true;
                if (resource) {
                    for (var existing : nearbyDrops(source.itemId())) {
                        drops.beforeBreak(existing.getUUID(), existing.getItem().getCount());
                    }
                }
                long call3 = Flight.attempt("UniversalGoalExecution.clickBlock", "block", pos, "face", hit.getDirection());
                baritone.getPlayerContext().playerController().clickBlock(pos, hit.getDirection());
                Flight.returned("UniversalGoalExecution.clickBlock", call3);
            } else {
                long call4 = Flight.attempt("UniversalGoalExecution.onPlayerDamageBlock", "block", pos, "face", hit.getDirection());
                baritone.getPlayerContext().playerController().onPlayerDamageBlock(pos, hit.getDirection());
                Flight.returned("UniversalGoalExecution.onPlayerDamageBlock", call4);
            }
            if (resource && isLoaded(pos) && !matchesGatherBlock(pos, source)) {
                registerGatherRemoval(pos, tick);
                Flight.event("ExcavationRemoval", "goal.excavation", "block", pos, "item", gatherItem);
            }
            return StepTickResult.RUNNING;
        }
        if (cuttingAlcove) {
            finishExcavationLeg(null);
            return StepTickResult.RUNNING;
        }
        // The cut itself may supply a block. Never count it before observing inventory.
        if (deepDrop != null) {
            if (clearedAt < 0) clearedAt = tick;
            int rise = excavationDeparture.getY() - excavationLanding.getY();
            boolean reversible = rise >= 0 && rise <= 1
                    && client.player.onGround() && client.player.blockPosition().equals(excavationDeparture)
                    && standable(toPoint(excavationDeparture)) && standable(toPoint(excavationLanding))
                    && (rise == 0 || clear(toPoint(excavationLanding.above(2))));
            int stock = PickupDescentPolicy.countDisposableScaffoldBlocks(client);
            if (!canDescendStep(excavationDeparture.getY() - deepDrop.getY(), stock, reversible)) {
                if (tick - clearedAt < 18) return StepTickResult.RUNNING;
                finishExcavationLeg(source);
                return StepTickResult.failed("PICKUP_NO_SCAFFOLD_BLOCKS");
            }
            // Only this adjacent step is certified. The remaining drop gets its own
            // live landing, column and inventory proof from PickupDescentPolicy.
        }
        Point goal = toPoint(excavationLanding);
        if (!nativeNav.startLeg("GOAL_EXCAVATION_STEP", List.of(goal), goal::equals,
                tick, C4SegmentedRoute.PLANNING_TIMEOUT)) finishExcavationLeg(source);
        return StepTickResult.RUNNING;
    }

    static boolean canInterruptForOre(boolean frontier, boolean approach, BlockPos landing) {
        return landing == null && (frontier || approach);
    }

    private void finishExcavationLeg(ItemRecipe.GatherSource source) {
        cuttingAlcove = false;
        stopBreaking();
        deepDrop = null;
        excavationLanding = null;
        excavationDeparture = null;
        excavationBlock = null;
        excavationClearance = List.of();
        if (source == null) return;
        BlockPos player = client.player.blockPosition();
        for (BlockPos pos : veinHints) {
            if (pos.distSqr(player) <= 64 && isLoaded(pos) && matchesGatherBlock(pos, source)
                    && hasDryExposure(pos) && world.miningHit(pos) != null && !oreCandidates.contains(pos)) {
                if (deferred.containsKey(pos) || blockCooldowns.isOnCooldown(pos,currentTick)
                        || !permittedResource(pos)) continue;
                oreCandidates.add(pos);
            }
        }
    }

    private boolean opensCavity(BlockPos landing, Direction facing) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            if (side == facing.getOpposite()) continue;
            var adjacent = landing.relative(side);
            if (isLoaded(adjacent) && client.level.getBlockState(adjacent).isAir()
                    && client.level.getBlockState(adjacent.above()).isAir()) return true;
        }
        return false;
    }

    private boolean excavationCellSafe(BlockPos pos) {
        if (!isLoaded(pos) || protection.isProtectedForTravel(pos)) return false;
        var block = client.level.getBlockState(pos);
        if (!clear(toPoint(pos)) && travelledFloors.contains(pos)) return false;
        if (!clear(toPoint(pos)) && !(softExcavationBlock(block) || block.is(Blocks.STONE) || block.is(Blocks.DEEPSLATE)
                || block.is(Blocks.ANDESITE) || block.is(Blocks.DIORITE) || block.is(Blocks.GRANITE)
                || block.is(Blocks.TUFF) || block.is(Blocks.CALCITE) || block.is(Blocks.DRIPSTONE_BLOCK)
                || block.is(Blocks.SANDSTONE) || block.is(Blocks.RED_SANDSTONE))) return false;
        if (client.level.getBlockState(pos.above()).getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
            return false;
        }
        for (Direction side : Direction.values()) {
            BlockPos neighbor = pos.relative(side);
            if (!isLoaded(neighbor) || !client.level.getFluidState(neighbor).isEmpty()) return false;
        }
        return clear(toPoint(pos)) || !protection.inspectHarvestTarget(pos, true).protectedCell();
    }

    private static boolean softExcavationBlock(BlockState state) {
        return state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.ROOTED_DIRT)
                || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.PODZOL) || state.is(Blocks.MYCELIUM)
                || state.is(Blocks.CLAY) || state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.SNOW_BLOCK)
                || state.is(Blocks.TERRACOTTA);
    }

    static int harvestReserve(int cuts, boolean needsHigherTier) {
        // Keep a small margin for server wear posted after a cut and the last
        // approach to the vein. Never spend the last harvest cuts on rock.
        return cuts + (needsHigherTier ? 3 : 0);
    }

    private int totalUsablePickaxeCuts() {
        if (client.player == null) return 0;
        int total = 0;
        var inv = client.player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.is(ItemTags.PICKAXES)) total += usableCuts(st);
        }
        return total;
    }

    static boolean canRetryTablePickup(int attempts, long tick, long settleUntil) {
        return attempts < 2 && tick >= settleUntil;
    }

    @Override public void prepareDeparture(PlanStep step, int radius, long tick) {
        if (client.player.getFoodData().getFoodLevel() <= configSupplier.get().autoEatFoodThreshold()
                || world.hasHostileThreat() || nativeNav.isActive() || world.isGuiOpen()) return;
        var owner = tokenSupplier.get();
        if (owner == null || owner.taskId() == null || nativeNav.fatalFailure() != null) return;
        scheduleTablePickup(step, radius, tick);
        if (reclaimTableTarget != null) {
            stepOwner = owner;
            packingForDeparture = true;
        }
    }

    @Override public boolean packingForDeparture() { return packingForDeparture; }

    @Override public void tickDeparturePacking(long tick) {
        if (stepOwner == null || !stepOwner.equals(tokenSupplier.get()) || world.isGuiOpen()
                || client.player.getFoodData().getFoodLevel() <= configSupplier.get().autoEatFoodThreshold()) {
            pause();
            return;
        }
        currentTick = tick;
        packingForDeparture = tickReclaimBotTable(tick);
        if (!packingForDeparture) stepOwner = null;
    }

    private void scheduleTablePickup(PlanStep step, int radius, long tick) {
        var source = step.gatherSource();
        if (reclaimTableTarget != null) finishPacking("STEP_CHANGED");
        tableStances.clear();
        tableWasRouted = false;
        reclaimTableBroken = false;
        reclaimTableStartedTick = -1;
        if (source == null || !packTable(source.requiredPickaxeTier(), radius,
                isOre(source) || (source.isTreeLog() && radius >= 24),
                world.inventoryCount(RecipeCatalog.CRAFTING_TABLE),
                client.player.getInventory().getFreeSlot() >= 0)) return;
        reclaimTableTarget = workstations.findReclaimableBotTable();
        if (reclaimTableTarget == null) return;
        reclaimTableStartedTick = tick;
        tablePickupAttempts = 0;
        tablePickupSettle = 0;
        log.info("MCAICORE workstation_reclaim_begin pos={} beforeStep={}",
                reclaimTableTarget.toShortString(), step.summary());
    }

    static boolean packTable(ItemRecipe.ToolTier tier, int radius, boolean expedition, int tables, boolean space) {
        // Logs and planks may already be committed to handles. Reclaim only a known
        // bot placement, also before long trips for non-ore pickaxe resources.
        return tables == 0 && space && (expedition || (tier != ItemRecipe.ToolTier.NONE && radius >= 24));
    }

    private boolean finishPacking(String reason) {
        log.info("MCAICORE workstation_reclaim_end pos={} reason={} broken={} routes={} pickups={}",
                reclaimTableTarget.toShortString(), reason, reclaimTableBroken, tableStances.size(), tablePickupAttempts);
        stopBreaking();
        if (nativeNav.isActive() && "GOAL_RECLAIM_TABLE".equals(nativeNav.activeLeg().purpose()))
            nativeNav.cancelSafe("RECLAIM_" + reason);
        if (reclaimTableBroken) workstations.forgetReclaimedTable(reclaimTableTarget);
        reclaimTableTarget = null;
        reclaimTableBroken = false;
        tableApproach = null;
        tableBrakeUntil = 0;
        return false;
    }

    private boolean routeTable(List<Point> options, ItemEntity drop, long tick) {
        if (world.hasHostileThreat()) return finishPacking("HOSTILE_ROUTE");
        Point here = toPoint(client.player.blockPosition());
        var candidates = options.stream().filter(g -> !here.equals(g) && !tableStances.contains(g))
                .filter(g -> isLoaded(blockPos(g)) && homeTravelAllowed(blockPos(g))
                        && PickupTerrain.dryStandable(client, g) && PickupTerrain.walkable(client, g)
                        && ExecutionBounds.contains(world.recordedHome(), blockPos(g)))
                .sorted(Comparator.comparingDouble(g -> blockPos(g).distSqr(client.player.blockPosition())
                        + (drop != null && !PickupTerrain.touchesThroughoutCell(client, g, drop) ? 64 : 0)))
                .toList();
        if (tableStances.size() >= 2 || candidates.isEmpty())
            return finishPacking(tableStances.size() >= 2 ? "STANCES_EXHAUSTED" : "NO_DRY_STANCE");
        Point goal = candidates.getFirst();
        tableStances.add(goal);
        tableWasRouted = true;
        if (drop != null) tablePickupAttempts++;
        if (!nativeNav.startLeg("GOAL_RECLAIM_TABLE", List.of(goal),
                cell -> goal.equals(cell) && (drop == null ? world.miningHit(reclaimTableTarget) != null
                        : !drop.isAlive() || PickupTerrain.touching(client, drop)), tick, 40)) {
            log.info("MCAICORE workstation_stance_rejected cell={} reason={}", goal, nativeNav.lastFailure());
            if (nativeNav.fatalFailure() != null || tableStances.size() >= 2)
                return finishPacking("ROUTE_REJECTED");
        } else if (drop != null && client.player.onGround() && goal.y() < here.y()) {
            tableApproach = new TableApproach(blockPos(here), drop, nativeNav.activeLeg().legId());
        }
        return true;
    }

    // On a descending approach the pickup box can overlap the item while the
    // trailing edge of the player is still supported by the higher floor.
    // Stop driving at contact, before a delayed inventory update carries us
    // across a one-cell landing. Never count overlap as a successful pickup.
    static boolean brakeAtTableStep(BlockPos start, Vec3 position, Vec3 velocity,
                                    AABB body, AABB item, Predicate<BlockPos> dry,
                                    Predicate<BlockPos> clear) {
        AABB lower = body.move(0, -1, 0);
        if (!C4FabricExecution.canTouch(lower, item)) return false;
        if (!C4FabricExecution.canTouch(body, item)) {
            // A turn can outlast the drop's flight. If the item is already
            // resting on a verified lower floor, allow the descent to make
            // contact. Check horizontal overlap again after coasting.
            var landing = BlockPos.containing(position).below();
            if (Math.abs(item.minY - landing.getY()) > .01 || !dry.test(BlockPos.containing(item.getCenter()))
                    || !coastsOnto(landing, body, velocity)
                    || !C4FabricExecution.canTouch(lower.move(velocity.x, 0, velocity.z), item)) return false;
        }
        return crossingExposedStep(start, position, velocity, dry, clear, false);
    }

    static boolean brakeAtExcavationStep(BlockPos start, BlockPos landing, Vec3 position, Vec3 velocity,
                                         AABB body, Predicate<BlockPos> dry, Predicate<BlockPos> clear) {
        if (start == null || !BlockPos.containing(position).below().equals(landing)) return false;
        return coastsOnto(landing, body, velocity)
                && crossingExposedStep(start, position, velocity, dry, clear, true);
    }

    // The player can still be supported by the lip. Let the next unpowered
    // horizontal move clear it before cancelling a one-block descent.
    private static boolean coastsOnto(BlockPos landing, AABB body, Vec3 velocity) {
        AABB next = body.move(velocity.x, 0, velocity.z);
        return next.minX >= landing.getX() && next.maxX <= landing.getX() + 1
                && next.minZ >= landing.getZ() && next.maxZ <= landing.getZ() + 1;
    }

    private static boolean crossingExposedStep(BlockPos start, Vec3 position, Vec3 velocity,
                                               Predicate<BlockPos> dry, Predicate<BlockPos> clear,
                                               boolean exactLanding) {
        BlockPos over = BlockPos.containing(position);
        if (over.getY() != start.getY() || over.distManhattan(start) != 1
                || Math.abs(position.y - start.getY()) > .01 || velocity.y > 0) return false;
        int dx = over.getX() - start.getX(), dz = over.getZ() - start.getZ();
        double forward = dx * velocity.x + dz * velocity.z;
        double lateral = dz * velocity.x - dx * velocity.z;
        if (forward <= 0 || Math.abs(lateral) > forward) return false;
        BlockPos landing = over.below();
        BlockPos beyond = landing.offset(dx, 0, dz);
        // The one-block reverse jump needs space above the lower stance.
        if (!clear.test(beyond) || !dry.test(start) || !dry.test(landing) || !clear.test(landing.above(2)))
            return false;
        // Crossing onto a level floor can also miss an exact excavation
        // target, forcing Baritone to reverse after landing. A pickup may
        // continue across that same floor to reach the drop.
        return (exactLanding && dry.test(beyond))
                || (clear.test(beyond.below()) && clear.test(beyond.below(2)));
    }

    // A diagonal descent can have level runout outside the mission radius.
    // Release as soon as inertia will clear the supporting lip. A take packet
    // can arrive several ticks later, when there is no ground friction left.
    static boolean brakeAtHomeEdge(BlockPos home, BlockPos start, Vec3 position, Vec3 velocity,
                                   AABB body, AABB item, Predicate<BlockPos> dry) {
        if (home == null || velocity.y > 0 || Math.abs(position.y - start.getY()) > .01) return false;
        var landing = BlockPos.containing(position).below();
        int dx = landing.getX() - start.getX(), dz = landing.getZ() - start.getZ();
        if (Math.abs(dx) > 1 || Math.abs(dz) > 1 || !ExecutionBounds.contains(home, landing)
                || Math.abs(item.minY - landing.getY()) > .01) return false;
        AABB next = body.move(velocity.x, -1, velocity.z);
        boolean exitsX = dx * velocity.x > 0 && !ExecutionBounds.contains(home, landing.offset(dx, 0, 0))
                && next.minX >= landing.getX() && next.maxX <= landing.getX() + 1;
        boolean exitsZ = dz * velocity.z > 0 && !ExecutionBounds.contains(home, landing.offset(0, 0, dz))
                && next.minZ >= landing.getZ() && next.maxZ <= landing.getZ() + 1;
        return (exitsX || exitsZ) && BlockPos.containing(next.getCenter()).equals(landing)
                && C4FabricExecution.canTouch(next, item) && dry.test(landing);
    }

    private boolean brakeAtTableStep() {
        var approach = tableApproach;
        var player = client.player;
        if (approach == null || !player.onGround() || player.isInWater()
                || nativeNav.activeLeg().legId() != approach.leg()
                || !approach.drop().isAlive() || approach.drop().level() != client.level
                || !approach.drop().getItem().is(Items.CRAFTING_TABLE)) return false;
        if (brakeAtHomeEdge(world.recordedHome(), approach.start(), player.position(), player.getDeltaMovement(),
                player.getBoundingBox(), approach.drop().getBoundingBox(), this::dryStep)) return true;
        return brakeAtTableStep(approach.start(), player.position(), player.getDeltaMovement(),
                player.getBoundingBox(), approach.drop().getBoundingBox(),
                this::dryStep, p -> clear(toPoint(p)));
    }

    private boolean dryStep(BlockPos pos) {
        return ExecutionBounds.contains(world.recordedHome(), pos) && isLoaded(pos) && homeTravelAllowed(pos)
                && standable(toPoint(pos)) && PickupTerrain.walkable(client, toPoint(pos));
    }

    private void stopTableApproach(long tick, String reason) {
        nativeNav.cancelSafe(reason);
        tableApproach = null;
        tableBrakeUntil = tick + NativeBaritoneNavigator.SETTLE_TIMEOUT_TICKS;
        tablePickupSettle = tick + 8;
    }

    private boolean tickReclaimBotTable(long tick) {
        if (reclaimTableTarget == null) return false;
        if (stepOwner == null || !stepOwner.equals(tokenSupplier.get())) return finishPacking("STALE_LEASE");
        if (tick - reclaimTableStartedTick > 160) return finishPacking("TIMEOUT");
        if (!isLoaded(reclaimTableTarget)) return finishPacking("UNLOADED");
        if (world.unsafeToPackTable(reclaimTableTarget)) return finishPacking("UNSAFE");
        if (tableWasRouted && world.hasHostileThreat()) return finishPacking("HOSTILE_ROUTE");
        boolean collected = world.inventoryCount(RecipeCatalog.CRAFTING_TABLE) >= 1;
        // A fast receipt can beat the next observation of the dropped entity.
        // Both event orders must wait for footing before releasing departure packing.
        if (collected && tableApproach != null && nativeNav.isActive()
                && nativeNav.activeLeg().legId() == tableApproach.leg()) {
            stopTableApproach(tick, "RECLAIM_INVENTORY_OBSERVED");
            return true;
        }
        if (tableBrakeUntil != 0) {
            if (!nativeNav.settledAfterCancel()) {
                if (tick < tableBrakeUntil) return true;
                return finishPacking("LANDING_TIMEOUT");
            }
            tableBrakeUntil = 0;
        }
        if (collected) return finishPacking("INVENTORY_OBSERVED");
        if (!reclaimTableBroken) {
            if (!client.level.getBlockState(reclaimTableTarget).is(Blocks.CRAFTING_TABLE)) {
                stopBreaking();
                reclaimTableBroken = true;
                tableStances.clear();
                workstations.forgetReclaimedTable(reclaimTableTarget);
                return true;
            }
            if (nativeNav.isActive()) {
                var res = nativeNav.tick(tick);
                if (res == NativeBaritoneNavigator.Result.MOVING) return true;
                if (res == NativeBaritoneNavigator.Result.FAILED) {
                    log.info("MCAICORE workstation_stance_failed reason={}", nativeNav.lastFailure());
                    if (nativeNav.fatalFailure() != null) return finishPacking("ROUTE_FATAL");
                }
            }
            BlockHitResult hit = world.miningHit(reclaimTableTarget);
            if (hit == null) {
                stopBreaking();
                return routeTable(approachCellsFor(reclaimTableTarget), null, tick);
            }
            // Verify a dry pickup stance exists before breaking so the dropped table is not stranded.
            boolean dryPickupReady = PickupTerrain.benchLanding(client, reclaimTableTarget, reclaimTableTarget);
            if (!dryPickupReady) {
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    if (PickupTerrain.benchLanding(client, reclaimTableTarget.relative(d), reclaimTableTarget)) {
                        dryPickupReady = true;
                        break;
                    }
                }
            }
            if (!dryPickupReady) {
                return finishPacking("NO_DRY_PICKUP_STANCE");
            }
            // Step closer before breaking if table is at the far edge of reach so pickup is immediate.
            if (!tableWasRouted && !breaking && reclaimTableTarget.distSqr(client.player.blockPosition()) > 9) {
                var closeStances = approachCellsFor(reclaimTableTarget).stream()
                        .filter(pt -> blockPos(pt).distSqr(reclaimTableTarget) <= 4)
                        .toList();
                if (!closeStances.isEmpty()) {
                    return routeTable(closeStances, null, tick);
                }
            }
            if (stepOwner == null || !stepOwner.equals(tokenSupplier.get()) || !world.miningAllowed(reclaimTableTarget)
                    || protection.inspectHarvestTarget(reclaimTableTarget,
                            configSupplier.get().protectStructures()).protectedCell()
                    || !selectToolFor(new ItemRecipe.GatherSource(RecipeCatalog.CRAFTING_TABLE,
                    List.of(RecipeCatalog.CRAFTING_TABLE), ItemRecipe.ToolTier.NONE, "AXE", false),
                    client.level.getBlockState(reclaimTableTarget))) {
                return finishPacking("MINING_DENIED_OR_TOOL");
            }
            lookAt(hit.getLocation());
            if (client.getSingleplayerServer() != null) {
                dev.mcaicore.fabric.server.IntegratedServerProvenance.arm(tokenSupplier.get(), client.player.getUUID());
            }
            if (!breaking) {
                breaking = true;
                baritone.getPlayerContext().playerController().clickBlock(reclaimTableTarget, hit.getDirection());
            } else {
                baritone.getPlayerContext().playerController().onPlayerDamageBlock(reclaimTableTarget, hit.getDirection());
            }
            if (!client.level.getBlockState(reclaimTableTarget).is(Blocks.CRAFTING_TABLE)) {
                stopBreaking();
                reclaimTableBroken = true;
                tableStances.clear();
                workstations.forgetReclaimedTable(reclaimTableTarget);
                log.info("MCAICORE workstation_reclaim_broken pos={}", reclaimTableTarget.toShortString());
            }
            return true;
        }
        // The inventory check at entry is authoritative. Give the take packet
        // time to arrive and bound this optional leg independently of route IDs.
        if (nativeNav.isActive()) {
            var res = nativeNav.tick(tick);
            if (res == NativeBaritoneNavigator.Result.MOVING) {
                if (brakeAtTableStep()) stopTableApproach(tick, "TABLE_STEP_CONTACT");
                return true;
            }
            tableApproach = null;
            tablePickupSettle = tick + 8;
            return true;
        }
        if (tick < tablePickupSettle) return true;
        if (!canRetryTablePickup(tablePickupAttempts, tick, tablePickupSettle))
            return finishPacking("PICKUP_EXHAUSTED");
        var drop = nearbyDrops(RecipeCatalog.CRAFTING_TABLE).stream()
                .filter(item -> item.isAlive() && item.blockPosition().distSqr(reclaimTableTarget) <= 16)
                .min(Comparator.comparingDouble(item -> item.blockPosition().distSqr(reclaimTableTarget)))
                .orElse(null);
        if (drop == null) {
            if (tick - reclaimTableStartedTick > 100) return finishPacking("DROP_NOT_OBSERVED");
            return true;
        }
        if (PickupTerrain.touching(client, drop)) return true;
        return routeTable(PickupTerrain.goals(client, drop), drop, tick);
    }

    private static final int QUARRY_RADIUS = 10;

    static boolean allowFieldQuarry(double nearestStoneSq, double homeSq, int spareCuts) {
        // Fit the entire scan inside the envelope and keep the same tool
        // reserve as the ore approach. Nearby exposed stone still wins.
        int margin = ExecutionBounds.RADIUS - QUARRY_RADIUS;
        return nearestStoneSq > 20 * 20 && homeSq <= margin * margin && spareCuts >= 8;
    }

    // Geometry only. Keep the candidate cap independent of the scan origin
    // and avoid sorting loaded world state on the client thread.
    private static final class QuarryOffsets {
        static final List<BlockPos> ORDERED = orderedQuarryOffsets();
    }

    static List<BlockPos> orderedQuarryOffsets() {
        var offsets = new ArrayList<BlockPos>();
        for (int dx = -QUARRY_RADIUS; dx <= QUARRY_RADIUS; dx++) {
            for (int dz = -QUARRY_RADIUS; dz <= QUARRY_RADIUS; dz++) {
                if (dx * dx + dz * dz > QUARRY_RADIUS * QUARRY_RADIUS) continue;
                for (int dy = -6; dy <= 1; dy++) offsets.add(new BlockPos(dx, dy, dz));
            }
        }
        offsets.sort(Comparator.comparingDouble(p -> p.distSqr(BlockPos.ZERO)));
        return List.copyOf(offsets);
    }

    private static final long QUARRY_SCAN_BUDGET_NS = 300_000L;
    private static final long SELECT_CANDIDATE_BUDGET_NS = 350_000L;

    private boolean seedLocalStoneQuarryHints(ItemRecipe.GatherSource source) {
        if (client.player == null || client.level == null) return false;
        BlockPos origin = client.player.blockPosition();
        if (!origin.equals(quarryScanOrigin)) {
            quarryScanOrigin = origin.immutable();
            quarryScanCursor = 0;
        }
        BlockPos home = world.recordedHome();
        boolean protect = configSupplier.get().protectStructures();
        int added = 0;
        long deadlineNs = System.nanoTime() + QUARRY_SCAN_BUDGET_NS;
        List<BlockPos> offsets = QuarryOffsets.ORDERED;
        while (quarryScanCursor < offsets.size()) {
            BlockPos pos = origin.offset(offsets.get(quarryScanCursor++));
            if (!isLoaded(pos) || !ExecutionBounds.contains(home, pos)
                    || travelledFloors.contains(pos) || !matchesGatherBlock(pos, source)) {
                if ((quarryScanCursor & 31) == 0 && System.nanoTime() >= deadlineNs) break;
                continue;
            }
            if (blockCooldowns.isOnCooldown(pos, currentTick) || !world.miningAllowed(pos) || protection.previewHarvestTarget(pos, protect).protectedCell()) {
                if (System.nanoTime() >= deadlineNs) break;
                continue;
            }
            // Verify overburden above is soft dirt/grass or stone (no water/lava/sand/gravel hazard)
            boolean safeOverburden = true;
            for (int y = pos.getY() + 1; y <= origin.getY() + 1; y++) {
                BlockPos above = pos.atY(y);
                if (!isLoaded(above) || !client.level.getFluidState(above).isEmpty()
                        || client.level.getBlockState(above).getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
                    safeOverburden = false;
                    break;
                }
            }
            if (!safeOverburden) {
                if (System.nanoTime() >= deadlineNs) break;
                continue;
            }
            if (veinHints.add(pos.immutable())) added++;
            if (added >= 24 || System.nanoTime() >= deadlineNs) break;
        }
        if (added > 0) {
            log.info("MCAICORE local_stone_quarry_seeded origin={} hints={} cursor={}/{}",
                    origin.toShortString(), added, quarryScanCursor, offsets.size());
        }
        return added > 0 || !veinHints.isEmpty() || quarryScanCursor < offsets.size();
    }

    private StepTickResult exploreGatherFrontier(long tick) {
        StepTickResult result = exploreForSources(searchRadius, tick, isOre(gatherSource));
        if (result.outcome() != UniversalGoalMission.StepOutcome.STEP_COMPLETED) return result;
        originAnchor = client.player.blockPosition();
        oreFilter = null;
        oreChunks.clear();
        oreCandidates.clear();
        if (switchingApproach) {
            awaitingFreshScanEvidence = true;
        } else {
            failedLocalRoutes = 0;
            switchingApproach = false;
        }
        singleTargetRoutes = false;
        failedGatherApproaches = 0;
        return StepTickResult.RUNNING;
    }

    // ------------------------------------------------------------------ craft

    private StepTickResult tickCraft2x2(PlanStep step, long tick) {
        if (!craftBegun) {
            crafting.beginCraft(step.recipe(), step.targetAmount(), null, tick);
            craftBegun = true;
        }
        return crafting.tickCraft(tick);
    }

    private List<BlockPos> reversedTrailWaypoints() {
        var snap = loopTrail.snapshot();
        var list = new ArrayList<BlockPos>(snap.size());
        for (int i = snap.size() - 1; i >= 0; i--) list.add(fromWaypoint(snap.get(i)));
        return list;
    }

    private boolean cuttingAlcove;
    private int alcoveAttempts;

    // A single, visible side-wall cut can provide a workstation site while
    // preserving the only walkable corridor. Never mine the floor or a station.
    private boolean openAlcove(long tick) {
        var player = client.player;
        if (alcoveAttempts >= 2 || stairHistory.isEmpty() || breaking || stepOwner == null || !stepOwner.equals(tokenSupplier.get())
                || !player.onGround() || player.isInWater() || !world.hasUsablePickaxe()
                || nativeNav.isActive() || world.isGuiOpen() || !client.isWindowActive()
                || world.isManualInputDown() || client.level.canSeeSky(player.blockPosition())) return false;
        for (var side : Direction.Plane.HORIZONTAL) {
            var site = player.blockPosition().relative(side);
            if (!ExecutionBounds.contains(world.recordedHome(), site)
                    || travelledFloors.contains(site.below()) || travelledFloors.contains(site.below(2))
                    || !homeTravelAllowed(site) || world.validateHomeGround(site, true) != null
                    || !world.miningAllowed(site) || !excavationCellSafe(site)
                    || protection.previewHarvestTarget(site.below(), true).protectedCell()
                    || world.miningHit(site) == null) continue;
            alcoveAttempts++;
            cuttingAlcove = true;
            excavationBlock = null;
            excavationDeparture = null;
            excavationLanding = site;
            excavationClearance = List.of(site);
            return true;
        }
        return false;
    }

    private StepTickResult ensureCraftingTable(long tick) {
        if (excavationLanding != null) return tickExcavation(null, tick);
        var result = workstations.ensureCraftingTable(tick, stepInitialItemCount, nativeNav, blockCooldowns,
                travelledFloors, reversedTrailWaypoints(), () -> originAnchor = null,
                this::tableApproachCells, pos -> liveHit(pos, 0.25),
                wp -> startHomeLeg("GOAL_FIND_WORKSTATION_SITE", wp, tick),
                target -> startExcavation(null, tick, target));
        return recoverWorksite(result, tick);
    }

    private StepTickResult tickEnsureWorkstation(Block block, String itemId, long tick) {
        if (excavationLanding != null) return tickExcavation(null, tick);
        var result = workstations.tickEnsureWorkstation(block, itemId, tick, stepInitialItemCount, nativeNav,
                blockCooldowns, travelledFloors, reversedTrailWaypoints(), () -> originAnchor = null,
                wp -> startHomeLeg("GOAL_FIND_WORKSTATION_SITE", wp, tick));
        return recoverWorksite(result, tick);
    }

    static boolean canLeaveWorksite(String failure, int rise, int attempts) {
        return failure != null && failure.startsWith("NO_SAFE_PLACEMENT_CELL:")
                && rise > 0 && attempts < 4;
    }

    private StepTickResult recoverWorksite(StepTickResult result, long tick) {
        // The workstation search exhausted both local stances and retracing.
        // Leave a shallow pocket one checked leg at a time before searching again.
        BlockPos home = world.recordedHome();
        if (home == null || !canLeaveWorksite(result.detail(), home.getY() - client.player.getBlockY(), excavationLegs)
                || nativeNav.isActive() || nativeNav.fatalFailure() != null || stepOwner == null
                || !stepOwner.equals(tokenSupplier.get()) || stairHistory.isEmpty() || breaking
                || !client.player.onGround() || client.player.isInWater() || !world.hasUsablePickaxe()
                || world.isManualInputDown() || world.isGuiOpen() || !client.isWindowActive()
                || world.hasHostileThreat() || !world.isHomeCandidate(home)) return result;
        return startExcavation(null, tick, home) ? StepTickResult.RUNNING : result;
    }

    private StepTickResult tickCraft3x3(PlanStep step, long tick) {
        if (!craftBegun) {
            var ready = ensureCraftingTable(tick);
            if (ready.outcome() != UniversalGoalMission.StepOutcome.STEP_COMPLETED) return ready;
            var hit = liveHit(workstations.tablePos(), 0.25);
            if (hit == null) return StepTickResult.RUNNING;
            if (client.gui.screen() != null || client.player.containerMenu != client.player.inventoryMenu) {
                return StepTickResult.RUNNING;
            }
            if (client.player.onGround() && workstations.ownsPlacedTable(hit.getBlockPos()))
                tableContact = new TableContact(hit.getBlockPos().immutable(), client.player.blockPosition().immutable());
            crafting.beginCraft(step.recipe(), step.targetAmount(), hit, tick);
            craftBegun = true;
        }
        return crafting.tickCraft(tick);
    }

    private StepTickResult tickSmelt(PlanStep step, long tick) {
        return workstations.tickSmelt(step, tick, craftBegun, () -> craftBegun = true,
                tokenSupplier, smelting, nativeNav, this::approachCellsFor, pos -> liveHit(pos, 0.25));
    }

    // ------------------------------------------------------------------ world helpers

    private static boolean isOre(ItemRecipe.GatherSource source) {
        return source != null && source.blockIds().stream().allMatch(id -> id.endsWith("_ore"));
    }

    private static boolean usesChunkBlockScan(ItemRecipe.GatherSource source) {
        return source != null && (source.isTreeLog() || isOre(source)
                || RecipeCatalog.OBSIDIAN.equals(source.itemId())
                || RecipeCatalog.SUGAR_CANE.equals(source.itemId()));
    }

    private boolean hasSafeHarvestExposure(BlockPos pos, ItemRecipe.GatherSource source) {
        if (source != null && RecipeCatalog.SUGAR_CANE.equals(source.itemId())) {
            boolean exposed = false;
            for (Direction side : Direction.values()) {
                BlockPos neighbor = pos.relative(side);
                if (!isLoaded(neighbor)) continue;
                BlockState state = client.level.getBlockState(neighbor);
                if (state.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) return false;
                if (state.getCollisionShape(client.level, neighbor).isEmpty()) exposed = true;
            }
            return exposed;
        }
        return hasDryExposure(pos);
    }

    private boolean scanOreChunks(ItemRecipe.GatherSource source, long tick) {
        if (oreFilter == null) {
            ranking = null;
            rankedHints = null;
            // Keep evidence across slices of this scan only.
            rejectedBoundary = null;
            if (tick - stepStarted < 20 && !isLoaded(originAnchor)) return false;
            scanStartedTick = tick;
            oreFilter = Set.copyOf(source.blockIds().stream()
                    .map(FabricBlockValidationPort::findBlock).filter(Objects::nonNull).toList());
            for (int x = SectionPos.blockToSectionCoord(originAnchor.getX() - searchRadius);
                 x <= SectionPos.blockToSectionCoord(originAnchor.getX() + searchRadius); x++) {
                for (int z = SectionPos.blockToSectionCoord(originAnchor.getZ() - searchRadius);
                     z <= SectionPos.blockToSectionCoord(originAnchor.getZ() + searchRadius); z++) {
                    if (client.level.getChunkSource().hasChunk(x, z)) oreChunks.add(new ChunkPos(x, z));
                }
            }
            log.info("MCAICORE autonomy_scan_loaded item={} anchor={} chunks={}",
                    source.itemId(), originAnchor.toShortString(), oreChunks.size());
        }
        if (oreChunks.isEmpty()) return true;
        // Vanilla findBlocks is atomic per chunk. Yield before starting another chunk.
        long scanStartNs = System.nanoTime();
        long deadlineNs = scanSlice.deadline(tick, scanStartNs);
        if (deadlineNs <= scanStartNs) return false;
        int scanned = 0;
        int checked = 0;
        Predicate<BlockState> matches = state -> oreFilter.contains(state.getBlock());
        while (!oreChunks.isEmpty() && scanned < MAX_CHUNKS_PER_TICK && checked++ < 64) {
            ChunkPos cp = oreChunks.removeFirst();
            var chunk = client.level.getChunkSource().getChunkNow(cp.x(), cp.z());
            if (chunk == null || (source.isTreeLog()
                    && !GatherScanSlice.mayContainLog(chunk.getSections(), matches))) {
                if (System.nanoTime() >= deadlineNs) break;
                continue;
            }
            boolean ore = isOre(source);
            chunk.findBlocks(matches, (pos, state) -> {
                if (!withinHorizontalRadius(pos, searchRadius)) return;
                if (ore) veinHints.add(pos.immutable());
                if (hasSafeHarvestExposure(pos, source)) oreCandidates.add(pos.immutable());
            });
            scanned++;
            if (System.nanoTime() >= deadlineNs) break;
        }
        lastScanNs += scanSlice.record(scanStartNs, System.nanoTime());
        if (oreChunks.isEmpty()) {
            log.info("MCAICORE autonomy_scan_exposed item={} candidates={} ticks={}",
                    source.itemId(), oreCandidates.size(), tick - scanStartedTick + 1);
        }
        return oreChunks.isEmpty();
    }

    private CostBreakdown evaluateBlockCost(BlockPos pos, ItemRecipe.GatherSource source, boolean inReach, long tick) {
        BlockPos player = client.player.blockPosition();
        double dx = pos.getX() - player.getX();
        double dz = pos.getZ() - player.getZ();
        double horiz = Math.hypot(dx, dz);
        int dy = pos.getY() - player.getY();
        boolean obstacle = !inReach && hasDirectLineObstacle(client.player.getEyePosition(), Vec3.atCenterOf(pos));
        BlockState state = client.level.getBlockState(pos);
        // Estimate with usable inventory, independent of the currently held food or controller.
        // This is a utility estimate only. Receipts remain the sole source of confirmed yield.
        double speed = state.requiresCorrectToolForDrops() ? 0 : 1;
        double wear = 0;
        var inv = client.player.getInventory();
        for (int slot=0; slot<36; slot++) {
            ItemStack tool = inv.getItem(slot);
            if (tool.isEmpty() || !canKeepMining(tool) || tool.getDestroySpeed(state) <= speed
                    || (state.requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(state))
                    || !yieldsTarget(tool, source, state)) continue;
            speed = tool.getDestroySpeed(state);
            wear = (slot >= 9 ? 4 : 0) + 8.0 / Math.max(1, usableCuts(tool));
        }
        double breakTicks = speed == 0 ? 200 : Math.ceil(30 * state.getDestroySpeed(client.level, pos) / speed);
        boolean sameCluster = lastClusterAnchor != null
                && Math.abs(pos.getX() - lastClusterAnchor.getX()) <= 2
                && Math.abs(pos.getZ() - lastClusterAnchor.getZ()) <= 2
                && Math.abs(pos.getY() - lastClusterAnchor.getY()) <= 5;
        boolean lowerTrunk = source.isTreeLog() && (
                (lastClusterAnchor != null && pos.getX() == lastClusterAnchor.getX()
                        && pos.getZ() == lastClusterAnchor.getZ() && pos.getY() <= lastClusterAnchor.getY() + 1)
                || (pos.getY() <= player.getY() + 1 && isLoaded(pos.below())
                        && !client.level.getBlockState(pos.below()).getCollisionShape(client.level, pos.below()).isEmpty()
                        && !client.level.getBlockState(pos.below()).is(net.minecraft.tags.BlockTags.LEAVES)));
        boolean dropLedge = !isLoaded(pos.below())
                || client.level.getBlockState(pos.below()).getCollisionShape(client.level, pos.below()).isEmpty()
                || (source.isTreeLog() && dy >= 2 && isLoaded(pos.below())
                        && !client.level.getBlockState(pos.below()).is(BlockTags.LOGS));
        double pSucc = inReach ? blockCooldowns.peekSuccessProbability(pos, tick) : blockCooldowns.successProbability(pos, tick);
        return ActionCostModel.evaluateBlock(horiz, dy, inReach, obstacle, breakTicks,
                sameCluster, lowerTrunk, dropLedge, wear, pSucc);
    }

    private boolean hasDirectLineObstacle(Vec3 from, Vec3 to) {
        if (client.level == null) return false;
        var hit = client.level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, client.player));
        return hit.getType() == HitResult.Type.BLOCK && !hit.getBlockPos().equals(BlockPos.containing(to));
    }

    static boolean crossesChase(BlockPos from, BlockPos to, BlockPos danger) {
        if (danger == null || Math.abs(danger.getY() - from.getY()) > 6) return false;
        double dx = to.getX() - from.getX(), dz = to.getZ() - from.getZ();
        double lengthSq = dx * dx + dz * dz;
        if (lengthSq < 16) return false;
        double x = danger.getX() - from.getX(), z = danger.getZ() - from.getZ();
        double along = Math.min(1, (x * dx + z * dz) / lengthSq);
        return along > 0 && Math.hypot(x - along * dx, z - along * dz) < 9;
    }

    private boolean selectOrApproachOre(ItemRecipe.GatherSource source, long tick) {
        var player = client.player.blockPosition();
        // Refresh originAnchor when player has moved > 12 blocks away so scan radius stays centered.
        if (originAnchor != null && horizontalDistanceSq(player, originAnchor) > 12L * 12L && oreCandidates.isEmpty()) {
            originAnchor = player.immutable();
            oreFilter = null;
            oreChunks.clear();
            return true;
        }
        boolean protect = configSupplier.get().protectStructures();
        oreCandidates.removeIf(pos -> travelledFloors.contains(pos) || !isLoaded(pos)
                || deferred.containsKey(pos) || !matchesGatherBlock(pos, source) || !hasSafeHarvestExposure(pos, source));
        // Stage-1 expected-cost ranking: always pre-sort by cheap tick-scale geometric score before
        // running full raycast cost on the best 32 candidates so nearby surface targets are never
        // starved behind distant underground chunk-order entries when <= 32 candidates exist.
        BlockPos returnAnchor = world.recordedHome();
        BlockPos danger = world.recentPursuer();
        boolean oreSource = isOre(source);
        ApproachAttemptMemory.Cell playerCell = toCell(player);
        var compStatus = reachableComponent.update(client, player, tick,
                cell -> ExecutionBounds.contains(returnAnchor, cell), protection::isProtectedForTravel);
        if (oreCandidates.size() > 1) {
            oreCandidates.sort(Comparator.comparingDouble(pos -> {
                if (blockCooldowns.isOnCooldown(pos, tick)) return 1_000_000.0 + player.distSqr(pos);
                double waterPenalty = isWaterAdjacent(pos) ? 80.0 : 0.0;
                double clusterPenalty = !oreSource && approachMemory.isNearFailedCluster(toCell(pos), playerCell, 4, 4)
                        ? 2_500.0 : 0.0;
                return combinedTargetScore(approxBlockTravel(player, pos) + waterPenalty + clusterPenalty, pos, returnAnchor)
                        + (crossesChase(player, pos, danger) ? 160 : 0);
            }));
        }
        int rankLimit = Math.min(oreCandidates.size(), 32);
        Map<BlockPos, CostBreakdown> costCache = new HashMap<>(rankLimit * 2);
        long costDeadlineNs = System.nanoTime() + SELECT_CANDIDATE_BUDGET_NS;
        int scored = 0;
        for (int i = 0; i < rankLimit; i++) {
            BlockPos cand = oreCandidates.get(i);
            if (blockCooldowns.isOnCooldown(cand, tick)) continue;
            if (scored >= 8 && System.nanoTime() >= costDeadlineNs) {
                rankLimit = i;
                break;
            }
            costCache.put(cand, evaluateBlockCost(cand, source, false, tick));
            scored++;
        }
        if (rankLimit > 1) {
            oreCandidates.subList(0, rankLimit).sort(Comparator.comparingDouble(pos -> {
                if (blockCooldowns.isOnCooldown(pos, tick)) return 1_000_000.0 + player.distSqr(pos);
                var cached = costCache.get(pos);
                double base = cached != null ? cached.total() : approxBlockTravel(player, pos);
                if (isWaterAdjacent(pos)) base += 80.0;
                if (!oreSource && approachMemory.isNearFailedCluster(toCell(pos), playerCell, 4, 4)) base += 2_500.0;
                return combinedTargetScore(base, pos, returnAnchor)
                        + (crossesChase(player, pos, danger) ? 160 : 0);
            }));
        }
        var goals = new java.util.LinkedHashSet<Point>();
        var ores = new ArrayList<BlockPos>();
        List<CandidateEval> diag = Flight.enabled() ? new ArrayList<>() : null;
        int examined = 0;
        int batchSize = singleTargetRoutes ? 1 : 6;
        if (singleTargetRoutes && --singleTargetBudget <= 0) singleTargetRoutes = false;
        long selectDeadlineNs = System.nanoTime() + SELECT_CANDIDATE_BUDGET_NS;
        Point playerPt = toPoint(player);
        while (!oreCandidates.isEmpty() && examined < 16 && ores.size() < batchSize) {
            if (examined > 0 && System.nanoTime() >= selectDeadlineNs) break;
            examined++;
            // Do not mix a cheaper unsafe shortcut back into the same composite goal.
            if (!ores.isEmpty() && crossesChase(player, oreCandidates.getFirst(), danger)
                    && !crossesChase(player, ores.getFirst(), danger)) break;
            BlockPos pos = oreCandidates.removeFirst();
            if (blockCooldowns.isOnCooldown(pos, tick)) {
                if (diag != null && diag.size() < 5) diag.add(new CandidateEval(pos.toShortString(), null, "COOLDOWN_TTL"));
                defer(pos,tick,false);
                continue;
            }
            if (deferred.containsKey(pos)) continue;
            if (!oreSource && pos.distSqr(player) > 16L * 16L
                    && approachMemory.isNearFailedCluster(toCell(pos), playerCell, 4, 4)) {
                if (diag != null && diag.size() < 5) diag.add(new CandidateEval(pos.toShortString(), costCache.get(pos), "FAILED_CLUSTER_SIBLING"));
                continue;
            }
            if (!withinPickupEnvelope(pos)) continue;
            if (protection.inspectHarvestTarget(pos, protect).protectedCell()) {
                defer(pos,tick,true);
                if (diag != null && diag.size() < 5) diag.add(new CandidateEval(pos.toShortString(), costCache.get(pos), "PROTECTED_CELL"));
                continue;
            }
            if (!world.miningAllowed(pos)) {
                defer(pos,tick,true);
                if (diag != null && diag.size() < 5) diag.add(new CandidateEval(pos.toShortString(), null, "RESTRICTED"));
                continue;
            }
            if (world.miningHit(pos) != null) {
                if (!needsCloserLedgeStance(pos)) {
                    targetBlock = pos;
                    oreCandidates.addAll(ores);
                    if (Flight.enabled()) {
                        DecisionDiagnostics.recordDecision("goal.mine", pos.toShortString(),
                                evaluateBlockCost(pos, source, true, tick), "IN_REACH_MIN_COST",
                                "pos=" + player.toShortString() + ",cands=" + oreCandidates.size(), diag);
                    }
                    return true;
                }
                // Block is in reach over a 4+ drop: only reposition if a distinct flush-adjacent stance exists.
                List<Point> flush = approachCellsFor(pos).stream()
                        .filter(g -> !g.equals(playerPt) && g.y() <= pos.getY() && g.y() >= pos.getY() - 2
                                && horizontalDistanceSq(blockPos(g), pos) <= 1
                                && PickupTerrain.walkable(client, g) && raycastBlock(pos, eyeAt(g), 0.25) != null)
                        .toList();
                if (!flush.isEmpty() && nativeNav.startLeg("GOAL_ORE_APPROACH", flush,
                        cell -> flush.contains(cell) && isLoaded(pos) && matchesGatherBlock(pos, source)
                                && world.miningHit(pos) != null,
                        tick, C4SegmentedRoute.PLANNING_TIMEOUT)) {
                    dispatchedApproach = flush;
                    oreApproaches = List.of(pos);
                    oreCandidates.addAll(ores);
                    return true;
                }
                // No distinct flush-adjacent stance exists: defer if other candidates exist, else mine directly
                // instead of entering a zero-tick ARRIVED_FLOW loop on playerPt.
                if (!oreCandidates.isEmpty() || !ores.isEmpty()) {
                    defer(pos, tick, false);
                    continue;
                }
                targetBlock = pos;
                return true;
            }
            List<Point> approaches = approachCellsFor(pos);
            if (!approaches.isEmpty()) {
                List<Point> dryApproaches = approaches.stream()
                        .filter(p -> client.level.getFluidState(blockPos(p)).isEmpty())
                        .toList();
                if (!dryApproaches.isEmpty()) {
                    approaches = dryApproaches;
                } else if (!oreCandidates.isEmpty() || !ores.isEmpty()) {
                    // Defer water-only approach targets when dry alternatives remain.
                    defer(pos, tick, false);
                    if (diag != null && diag.size() < 5) diag.add(new CandidateEval(pos.toShortString(), costCache.get(pos), "WATER_ONLY_APPROACH"));
                    continue;
                }
            }
            if (approaches.isEmpty()) {
                // A missing stand cell is not a failed route. A permitted vein can
                // still be opened by the bounded, supported excavation fallback.
                if (!isOre(source) || !veinHints.contains(pos)) defer(pos,tick,false);
                if (diag != null && diag.size() < 5) diag.add(new CandidateEval(pos.toShortString(), costCache.get(pos), "NO_APPROACH_CELL"));
                continue;
            }
            if (compStatus == ReachableComponentSolver.Status.BUILDING
                    && !reachableComponent.reachesAny(approaches)) {
                if (!ores.isEmpty()) {
                    oreCandidates.addFirst(pos);
                    break;
                }
                oreCandidates.addFirst(pos);
                return true;
            }
            var compVerdict = reachableComponent.classify(approaches);
            var reachVerdict = compVerdict == LocalReachabilityFilter.Verdict.OPEN_DELEGATE_BARITONE
                    ? LocalReachabilityFilter.classify(client, player, approaches, client.player.isInWater(),
                            cell -> ExecutionBounds.contains(world.recordedHome(), cell),
                            protection::isProtectedForTravel)
                    : compVerdict;
            // Filter ONLY targets proven sealed in their own closed pocket or outside a proven
            // closed player component (with fail-open on unloaded/parkour/unsupported boundaries).
            if (reachVerdict == LocalReachabilityFilter.Verdict.PROVEN_SEALED_TARGET_POCKET) {
                if (!isOre(source) || !veinHints.contains(pos)) defer(pos, tick, false);
                if (diag != null && diag.size() < 5) diag.add(new CandidateEval(pos.toShortString(), costCache.get(pos), reachVerdict.name()));
                continue;
            }
            goals.addAll(approaches);
            ores.add(pos);
        }
        if (!goals.isEmpty()) {
            if (Flight.enabled()) {
                BlockPos first = ores.getFirst();
                DecisionDiagnostics.recordDecision("goal.mine", first.toShortString(),
                        costCache.get(first), "COMPOSITE_APPROACH_N=" + ores.size(),
                        "pos=" + player.toShortString() + ",batch=" + ores.size(), diag);
            }
            if (tryObstacleTraversal(ores.getFirst(), tick)) {
                oreCandidates.addAll(ores);
                return true;
            }
            // For a tight vein cluster, approach a stance with reach left for the next row.
            boolean tightCluster = bulkOre && ores.size() > 1 && isOre(source)
                    && ores.get(1).distSqr(ores.getFirst()) <= 9;
            var inner = tightCluster ? goals.stream()
                    .filter(g -> g.y()==player.getY() && horizontalDistanceSq(blockPos(g),ores.getFirst())<=9
                            && horizontalDistanceSq(blockPos(g),ores.getFirst())>=2).toList() : List.<Point>of();
            // For ANY high-value or ledge-exposed block (including single ores!), prefer standing adjacent
            // so the player catches the drop or steps onto its vacated cell before it can fall over a cliff.
            var first = ores.getFirst();
            boolean ledgeExposed = exposedDropEdge(first);
            List<Point> flushContact = (PickupDescentPolicy.isHighValueItem(source.itemId()) || ledgeExposed) && ledgeExposed
                    ? goals.stream().filter(g -> g.y() <= first.getY() && g.y() >= first.getY() - 2
                            && horizontalDistanceSq(blockPos(g), first) <= 1
                            && PickupTerrain.walkable(client, g) && raycastBlock(first, eyeAt(g), 0.25) != null)
                            .toList() : List.of();
            var contact = !flushContact.isEmpty() ? flushContact
                    : (PickupDescentPolicy.isHighValueItem(source.itemId()) || ledgeExposed) && ledgeExposed
                    ? goals.stream().filter(g -> g.y() <= first.getY() && g.y() >= first.getY() - 2
                            && horizontalDistanceSq(blockPos(g), first) <= 2
                            && PickupTerrain.walkable(client, g) && raycastBlock(first, eyeAt(g), 0.25) != null)
                            .toList() : List.<Point>of();
            List<Point> ideal = contact.isEmpty() ? inner : contact;
            // Do not constrain a retry to a failed contact subset when a different
            // verified interaction stance exists. Never blacklist the target.
            List<Point> alternatives = !failedApproachCells.isEmpty() && player.equals(failedApproachOrigin)
                    && tick - failedApproachTick <= 20
                    ? goals.stream().filter(p -> !failedApproachCells.contains(p)).toList() : List.of();
            var preferred = alternatives.isEmpty() ? ideal : alternatives;
            if (nativeNav.startLeg("GOAL_ORE_APPROACH", preferred.isEmpty() ? List.copyOf(goals) : preferred,
                    cell -> (preferred.isEmpty() || preferred.contains(cell)) && ores.stream().anyMatch(pos -> isLoaded(pos)
                            && matchesGatherBlock(pos, source) && world.miningHit(pos) != null),
                    tick, C4SegmentedRoute.PLANNING_TIMEOUT)) {
                dispatchedApproach = preferred.isEmpty() ? List.copyOf(goals) : preferred;
                oreApproaches = List.copyOf(ores);
                return true;
            }
            failedLocalRoutes++;
            if (ores.size() > 1) {
                singleTargetRoutes = true;
                singleTargetBudget = ores.size();
                oreCandidates.addAll(ores);
            } else {
                defer(ores.getFirst(), tick, false, preferred.isEmpty() ? List.copyOf(goals) : preferred);
            }
        }
        return !oreCandidates.isEmpty();
    }

    private boolean isWaterAdjacent(BlockPos pos) {
        for (Direction side : Direction.values()) {
            BlockPos neighbor = pos.relative(side);
            if (isLoaded(neighbor) && client.level.getFluidState(neighbor).is(net.minecraft.tags.FluidTags.WATER)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasDryExposure(BlockPos pos) {
        boolean exposed = false;
        for (Direction side : Direction.values()) {
            BlockPos neighbor = pos.relative(side);
            if (!isLoaded(neighbor)) continue;
            BlockState state = client.level.getBlockState(neighbor);
            if (!state.getFluidState().isEmpty()) {
                // A dry cut over a single still water block cannot flood its neighbours.
                // Keep side flow, deep water and any unsupported landing excluded.
                if (side != Direction.DOWN || !state.is(Blocks.WATER) || !state.getFluidState().isSource()
                        || !isLoaded(neighbor.below()) || client.player.getAirSupply() <= 200) return false;
                var floor = client.level.getBlockState(neighbor.below());
                if (!floor.isFaceSturdy(client.level,neighbor.below(),Direction.UP)
                        || !floor.getFluidState().isEmpty() || PickupTerrain.hazard(floor)
                        || protection.isProtectedForTravel(neighbor)) return false;
                continue;
            }
            exposed |= state.getCollisionShape(client.level, neighbor).isEmpty();
        }
        return exposed;
    }

    private boolean withinHorizontalRadius(BlockPos pos, int radius) {
        BlockPos origin = originAnchor != null ? originAnchor : client.player.blockPosition();
        return horizontalDistanceSq(pos, origin) <= (long) radius * radius;
    }

    static BlockPos scanCell(ChunkPos chunk, int y, int index) {
        return new BlockPos((chunk.x() << 4) + (index & 15), y - 6 + (index >> 8),
                (chunk.z() << 4) + ((index >> 4) & 15));
    }

    private void resetGatherBlockScan() {
        gatherScanChunks.clear();
        gatherCursor = 0;
        gatherScanLookup = null;
        gatherScanOrigin = null;
        gatherScanBest = null;
        gatherScanBestCost = Double.POSITIVE_INFINITY;
        gatherScanInProgress = false;
    }

    /**
     * Time-sliced chunk scan for non-ore gather blocks (cobblestone, logs, dirt, etc.).
     * Returns {@code true} when scan is complete (result in {@link #gatherScanBest}),
     * or {@code false} when yielding after the shared scan slice to resume next tick.
     */
    private boolean tickFindBestGatherBlock(ItemRecipe.GatherSource source, boolean requireReach, long tick) {
        if (client.player == null || client.level == null || source == null) {
            resetGatherBlockScan();
            return true;
        }
        int r = requireReach ? Math.min(5, searchRadius) : searchRadius;
        if (!gatherScanInProgress || gatherScanRadius != r || gatherScanRequireReach != requireReach) {
            resetGatherBlockScan();
            gatherScanOrigin = client.player.blockPosition().immutable();
            gatherScanRadius = r;
            gatherScanRequireReach = requireReach;
            rejectedBoundary = null;
            gatherScanLookup = Set.copyOf(source.blockIds().stream()
                    .map(FabricBlockValidationPort::findBlock).filter(Objects::nonNull).toList());
            int pcx = gatherScanOrigin.getX() >> 4;
            int pcz = gatherScanOrigin.getZ() >> 4;
            var chunks = new ArrayList<ChunkPos>();
            for (int cx = (gatherScanOrigin.getX() - r) >> 4; cx <= (gatherScanOrigin.getX() + r) >> 4; cx++) {
                for (int cz = (gatherScanOrigin.getZ() - r) >> 4; cz <= (gatherScanOrigin.getZ() + r) >> 4; cz++) {
                    if (client.level.getChunkSource().hasChunk(cx, cz)) chunks.add(new ChunkPos(cx, cz));
                }
            }
            chunks.sort(Comparator.comparingInt(c -> (c.x() - pcx) * (c.x() - pcx) + (c.z() - pcz) * (c.z() - pcz)));
            gatherScanChunks.addAll(chunks);
            gatherScanInProgress = true;
        }
        BlockPos origin = gatherScanOrigin;
        boolean protect = configSupplier.get().protectStructures();
        long scanStartNs = System.nanoTime();
        long deadlineNs = scanSlice.deadline(tick, scanStartNs);
        if (deadlineNs <= scanStartNs) return false;
        int scannedChunks = 0;
        while (!gatherScanChunks.isEmpty() && scannedChunks < MAX_CHUNKS_PER_TICK) {
            ChunkPos cp = gatherScanChunks.getFirst();
            var chunk = client.level.getChunkSource().getChunkNow(cp.x(), cp.z());
            if (chunk == null) {
                gatherScanChunks.removeFirst();
                gatherCursor = 0;
                continue;
            }
            // Early ring prune: if we already have a great nearby candidate, skip far-ring chunks.
            if (gatherScanBest != null && gatherScanBestCost < Double.POSITIVE_INFINITY) {
                int minDx = Math.max(0, Math.max((cp.x() << 4) - origin.getX(), origin.getX() - ((cp.x() << 4) + 15)));
                int minDz = Math.max(0, Math.max((cp.z() << 4) - origin.getZ(), origin.getZ() - ((cp.z() << 4) + 15)));
                if (Math.hypot(minDx, minDz) > gatherScanBestCost + 8.0) {
                    gatherScanChunks.removeFirst();
                    gatherCursor = 0;
                    continue;
                }
            }
            // Dense stone queries must not enumerate the entire vertical chunk or
            // initialize Baritone's loot-table-backed item lookup on the client tick.
            while (gatherCursor < 15 * 256) {
                if ((gatherCursor & 7) == 0 && System.nanoTime() >= deadlineNs) {
                    lastScanNs += scanSlice.record(scanStartNs, System.nanoTime());
                    return false;
                }
                BlockPos p = scanCell(cp, origin.getY(), gatherCursor++);
                if (!gatherScanLookup.contains(chunk.getBlockState(p).getBlock())) continue;
                int dx = p.getX() - origin.getX(), dy = p.getY() - origin.getY(), dz = p.getZ() - origin.getZ();
                if (dy < -6 || dy > 8 || dx * dx + dz * dz > r * r) continue;
                // Cheap geometric lower-bound skip before raycasting or protection queries.
                if (gatherScanBest != null && Math.hypot(dx, dz) > gatherScanBestCost + 6.0) continue;
                if (travelledFloors.contains(p) || blockCooldowns.isOnCooldown(p, tick) || !isLoaded(p)) continue;
                if (!matchesGatherBlock(p, source)) continue;
                if (source.requiredPickaxeTier() != ItemRecipe.ToolTier.NONE && !hasDryExposure(p)) continue;
                if (!withinPickupEnvelope(p) || !world.miningAllowed(p)) continue;
                boolean inReach = world.miningHit(p) != null;
                if (requireReach && !inReach) continue;
                double cost = evaluateBlockCost(p, source, inReach, tick).total();
                if (RecipeCatalog.COBBLESTONE.equals(source.itemId()) && isWaterAdjacent(p))
                    cost += inReach ? 10 : 80;
                if (cost >= gatherScanBestCost || !hasMaterialContact(p, source)) continue;
                if (protection.inspectHarvestTarget(p, protect).protectedCell()) {
                    blockCooldowns.recordFailure(p.immutable(), tick);
                    continue;
                }
                gatherScanBestCost = cost;
                gatherScanBest = p.immutable();
            }
            gatherScanChunks.removeFirst();
            gatherCursor = 0;
            scannedChunks++;
            if (System.nanoTime() >= deadlineNs) break;
        }
        lastScanNs += scanSlice.record(scanStartNs, System.nanoTime());
        return gatherScanChunks.isEmpty();
    }

    private boolean matchesGatherBlock(BlockPos pos, ItemRecipe.GatherSource source) {
        BlockState state = client.level.getBlockState(pos);
        return !state.isAir() && source.blockIds().contains(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
    }

    private List<ItemEntity> nearbyDrops(String itemId) {
        return client.level.getEntitiesOfClass(ItemEntity.class, client.player.getBoundingBox().inflate(16, 12, 16),
                e -> e.isAlive() && !e.isRemoved() && itemId.equals(ClientCraftingExecutor.itemIdOf(e.getItem())));
    }

    private ItemEntity findNearestMatchingDrop(PlanStep step) {
        String itemId = step.outputItem();
        for (var item : nearbyDrops(itemId)) {
            drops.observe(item.getUUID(), item.position(), item.getItem().getCount(), client.level.getGameTime(), false);
        }
        ItemEntity best = null;
        double bestCost = Double.POSITIVE_INFINITY;
        var localSameLevel = new ArrayList<ItemEntity>();
        int py = client.player.getBlockY();
        for (var entry : drops.pendingDrops.entrySet()) {
            var pending = entry.getValue();
            if (pending.abandonedUnsafe || !isLoaded(pending.origin) || matchesGatherBlock(pending.origin, gatherSource)) continue;
            if (!(client.level.getEntity(entry.getKey()) instanceof ItemEntity item) || !item.isAlive()
                    || !isLoaded(item.blockPosition()) || !itemId.equals(ClientCraftingExecutor.itemIdOf(item.getItem()))) continue;
            if (entry.getKey().equals(routedDrop)) return item;
            if (item.getBlockY() == py && item.distanceToSqr(client.player) <= 36.0) {
                localSameLevel.add(item);
            }
            int dy = item.getBlockY() - py;
            int units = Math.max(1, Math.min(step.targetAmount()-pickedUp, item.getItem().getCount()-pending.preexisting));
            double cost = ActionCostModel.evaluateDrop(Math.hypot(item.getX()-client.player.getX(),
                    item.getZ()-client.player.getZ()), dy, PickupTerrain.touching(client,item), dy < -1,
                    dy < -2, false, item.onGround()?0:2, 1).total() / Math.sqrt(units);
            if (cost < bestCost) {
                bestCost = cost;
                best = item;
            }
        }
        if (best != null && PickupTerrain.touching(client,best)) return best;
        if (localSameLevel.size() >= 2 && localSameLevel.contains(best)) {
            int n = localSameLevel.size();
            double[] xs = new double[n];
            double[] zs = new double[n];
            for (int i = 0; i < n; i++) {
                xs[i] = localSameLevel.get(i).getX();
                zs[i] = localSameLevel.get(i).getZ();
            }
            BlockPos home = world.recordedHome();
            double hx = home != null ? home.getX() + 0.5 : client.player.getX();
            double hz = home != null ? home.getZ() + 0.5 : client.player.getZ();
            // On an unfinished seam a return leg would pull us back across each batch.
            boolean lastBatch = home != null && pickedUp + reservedItems() >= step.targetAmount();
            int pick = PickupTerrain.selectNextDropIndex(
                    client.player.getX(), client.player.getZ(), hx, hz, xs, zs, lastBatch);
            return localSameLevel.get(pick);
        }
        return best;
    }

    private boolean allAliveClusterTouched(Set<UUID> clusterIds) {
        for (UUID id : clusterIds) {
            if (client.level.getEntity(id) instanceof ItemEntity e && e.isAlive()
                    && !PickupTerrain.touching(client, e)) {
                return false;
            }
        }
        return true;
    }

    private ItemEntity nextUntouchedClusterDrop(UUID excludeId) {
        for (UUID id : routedCluster) {
            if (id.equals(excludeId)) continue;
            var p = drops.pendingDrops.get(id);
            if (p == null || p.abandonedUnsafe) continue;
            if (client.level.getEntity(id) instanceof ItemEntity e && e.isAlive()
                    && !PickupTerrain.touching(client, e)) {
                return e;
            }
        }
        return null;
    }

    // Approximate free flight to the first solid collision. This only permits
    // earlier planning; contact and receipts always use the live entity.
    private boolean predictsLevelLanding(ItemEntity item, BlockPos expected) {
        Vec3 pos = item.position();
        Vec3 velocity = item.getDeltaMovement();
        for (int i = 0; i < 12; i++) {
            velocity = velocity.add(0, -0.04, 0);
            Vec3 next = pos.add(velocity);
            BlockPos cell = BlockPos.containing(next);
            if (!isLoaded(cell) || !client.level.getFluidState(cell).isEmpty()
                    || velocity.lengthSqr() > 1) return false;
            var hit = client.level.clip(new ClipContext(pos, next, ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE, item));
            if (hit.getType() != HitResult.Type.MISS)
                return hit.getDirection() == Direction.UP && hit.getBlockPos().above().equals(expected);
            pos = next;
            velocity = velocity.scale(0.98);
        }
        return false;
    }

    private boolean contactForward;

    private void releaseContactStep() {
        if (!contactForward) return;
        baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_FORWARD, false);
        contactForward = false;
    }

    // Baritone can finish GoalBlock at the outer edge of the sole valid cell.
    // Never reissue that goal or treat the correction itself as pickup evidence.
    private boolean approachWithinCell(ItemEntity item, GatherDrops.Pending pending, long tick) {
        var p = client.player;
        var cell = p.blockPosition();
        if (stepOwner == null || !stepOwner.equals(tokenSupplier.get()) || !nativeNav.settledAfterCancel()
                || !p.isAlive() || p.isPassenger() || p.isSpectator() || p.isSprinting() || p.isUsingItem()
                || p.getDeltaMovement().horizontalDistance() > .01 || p.getY() != cell.getY()
                || !client.isWindowActive() || client.isPaused() || world.isGuiOpen() || world.isManualInputDown()
                || client.gameMode.isDestroying() || world.hasHostileThreat() || activeDescentPlan != null
                || !item.isAlive() || !item.onGround() || item.isInWater() || item.getBlockY() != cell.getY()
                || protection.isProtectedForTravel(cell) || !PickupTerrain.dryStandable(client, toPoint(cell))
                || !pending.canAlignForContact(tick)) return false;
        var floor = client.level.getBlockState(cell.below());
        if (!floor.isCollisionShapeFullBlock(client.level, cell.below()) || floor.getBlock().getFriction() > .65f)
            return false;
        var input = baritone.getInputOverrideHandler();
        for (var key : Input.values()) if (input.isInputForcedDown(key)) return false;
        float heading = (float) Math.toDegrees(Math.atan2(p.getX() - item.getX(), item.getZ() - p.getZ()));
        var body = p.getBoundingBox();
        if (!PickupTerrain.shortContact(body, item.getBoundingBox(), cell, heading)) return false;
        var turn = world.alignDeparture(heading);
        if (turn == NativeBaritoneNavigator.Alignment.DENIED) return false;
        if (Math.abs(Math.IEEEremainder(heading - p.getYRot(), 360)) > 8) return true;
        if (!PickupTerrain.shortContact(body, item.getBoundingBox(), cell, p.getYRot())
                || !client.level.noCollision(p, body.expandTowards(-.34 * Math.sin(Math.toRadians(p.getYRot())),
                        0, .34 * Math.cos(Math.toRadians(p.getYRot()))))) return false;
        pending.contactStepIssued(tick);
        contactForward = true;
        input.setInputForceState(Input.MOVE_FORWARD, true);
        log.info("MCAICORE pickup_contact_step cell={}", cell);
        return true;
    }

    // Baritone has released the leg. Only walk within the verified lower
    // cell toward a full wall, with no jump, sprint, or extra mining.
    private boolean finishShelfContact(ItemEntity item, GatherDrops.Pending pending, long tick) {
        var p = client.player;
        var shelf = pending.shelf;
        var cell = p.blockPosition();
        if (!cell.equals(blockPos(shelf.feet())) || !shelf.valid(client, item)
                || !homeTravelAllowed(cell) || !homeTravelAllowed(cell.relative(shelf.towardWall()))
                || stepOwner == null || !stepOwner.equals(tokenSupplier.get()) || nativeNav.isActive()
                || !p.isAlive() || !p.onGround() || p.getY() != cell.getY() || p.isPassenger()
                || p.isSpectator() || p.isUsingItem() || client.gameMode.isDestroying()
                || !client.isWindowActive() || client.isPaused() || world.isGuiOpen() || world.isManualInputDown()
                || world.hasHostileThreat() || activeDescentPlan != null || pending.recoveryOutstanding()) return false;
        if (pending.shelfDeadline < 0) pending.shelfDeadline = tick + 36;
        if (tick >= pending.shelfDeadline) return false;
        if (!nativeNav.settledAfterCancel() || p.isSprinting() || p.getDeltaMovement().horizontalDistance() > .01)
            return true;
        if (pending.shelfSteps >= 4) return false;
        var input = baritone.getInputOverrideHandler();
        for (var key : Input.values()) if (input.isInputForcedDown(key)) return false;
        var dir = shelf.towardWall();
        float heading = (float) Math.toDegrees(Math.atan2(-dir.getStepX(), dir.getStepZ()));
        var turn = world.alignShelf(heading);
        if (turn == NativeBaritoneNavigator.Alignment.DENIED) return false;
        if (turn == NativeBaritoneNavigator.Alignment.TURNING) return true;
        double lateral = dir.getStepX() == 0 ? p.getX() - cell.getX() : p.getZ() - cell.getZ();
        if (lateral < .35 || lateral > .65) return false;
        pending.shelfSteps++;
        contactForward = true;
        input.setInputForceState(Input.MOVE_FORWARD, true);
        log.info("MCAICORE pickup_shelf_step cell={} step={}", cell, pending.shelfSteps);
        return true;
    }

    private boolean recoverDrop(ItemEntity item, ItemRecipe.GatherSource source,
                                GatherDrops.Pending pending, long tick) {
        BlockPos drop = item.blockPosition();
        BlockPos departure = client.player.blockPosition();
        if (pending.recoveryOutstanding() || pending.excavations >= PickupTerrain.MAX_RECESS_EXCAVATIONS
                || !item.isAlive() || !item.onGround() || item.isInWater() || world.hasHostileThreat()
                || departure.distSqr(drop) > 16 || Math.abs(drop.getY() - departure.getY()) > 1
                || !isLoaded(drop) || !ExecutionBounds.contains(world.recordedHome(), drop)
                || protection.isProtectedForTravel(drop) || world.validateHomeGround(drop, true) != null
                || !world.hasUsablePickaxe() || !startExcavation(source, tick, drop)) return false;
        pending.recoveringAt(excavationLanding);
        log.info("MCAICORE pickup_open_contact item={} drop={} landing={}", source.itemId(), drop, excavationLanding);
        return true;
    }

    static boolean deepStep(BlockPos start, BlockPos landing, BlockPos drop) {
        return start.getY() - landing.getY() == 1
                && horizontalDistanceSq(start, landing) == 1
                && digDistance(landing, drop) < digDistance(start, drop);
    }

    private boolean hasLowerStep(BlockPos start, BlockPos drop) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos foot = start.relative(side).below();
            if (deepStep(start, foot, drop) && ExecutionBounds.contains(world.recordedHome(), foot)
                    && world.validateHomeGround(foot, true) == null && excavationCellSafe(foot)
                    && excavationCellSafe(foot.above()) && excavationCellSafe(foot.above(2))) return true;
        }
        return false;
    }

    static boolean canTryPickupStair(String denial) {
        // Never reinterpret a hazardous landing or threat as a route issue.
        return "PICKUP_NO_SAFE_RETURN".equals(denial) || "PICKUP_NO_SCAFFOLD_BLOCKS".equals(denial)
                || (denial != null && denial.startsWith("PICKUP_FALL_TOO_DEEP_"));
    }

    private boolean recoverDeepDropStaircase(ItemEntity item, ItemRecipe.GatherSource source,
                                             GatherDrops.Pending pending, long tick) {
        BlockPos drop = item.blockPosition();
        BlockPos departure = client.player.blockPosition();
        int depth = departure.getY() - drop.getY();
        if (depth < 2 || depth > 6
                || pending.recoveryOutstanding() || pending.excavations >= PickupTerrain.MAX_RECESS_EXCAVATIONS
                || !item.isAlive() || !item.onGround() || item.isInWater() || world.hasHostileThreat()
                || departure.distSqr(drop) > 49
                || !isLoaded(drop) || !ExecutionBounds.contains(world.recordedHome(), drop)
                || protection.isProtectedForTravel(drop) || world.validateHomeGround(drop, true) != null
                || !client.player.onGround() || !world.hasUsablePickaxe()) return false;
        if (!hasLowerStep(departure, drop)) {
            // Search along the lip, not just towards the item. On a thin ledge the
            // only reversible cut may be behind us. Never walk onto the future cut.
            BlockPos stance = PickupTerrain.nearestStance(departure, 5, 96,
                    cell -> cell.getY() == departure.getY() && isLoaded(cell)
                            && ExecutionBounds.contains(world.recordedHome(), cell)
                            && !protection.isProtectedForTravel(cell) && standable(toPoint(cell)),
                    cell -> false, cell -> !cell.equals(departure) && cell.distSqr(drop) <= 49
                            && hasLowerStep(cell, drop));
            if (stance == null || !startHomeLeg("GOAL_EXCAVATION_SETUP", stance, tick)) return false;
            excavationLanding = stance;
            excavationDeparture = null;
            pending.recoveringAt(stance);
            return true;
        }
        if (!startExcavation(source, tick, drop, true)) return false;
        deepDrop = drop.immutable();
        clearedAt = -1;
        pending.recoveringAt(excavationLanding);
        log.info("MCAICORE pickup_staircase_descent item={} depth={} drop={} landing={}",
                source.itemId(), depth, drop, excavationLanding);
        return true;
    }

    static boolean keepOriginCatch(BlockPos goal, BlockPos origin, Vec3 item, boolean touching, boolean grounded) {
        // Vanilla's pickup delay outlasts the first overlap with a moving drop.
        return (!touching || (!grounded && goal.equals(origin)))
                && item.y >= goal.getY() - 0.6 && item.distanceToSqr(Vec3.atCenterOf(goal)) <= 2.5 * 2.5;
    }

    private StepTickResult collectGatherDrop(ItemEntity item, ItemRecipe.GatherSource source, long tick) {
        var pending = drops.pendingDrops.get(item.getUUID());
        boolean touching = PickupTerrain.touching(client, item);
        if (client.player.isInWater() && pending.canRetireWetApproach(!isOre(source)
                && !PickupDescentPolicy.isHighValueItem(source.itemId()), touching,
                activeDescentPlan != null || originCatchPos != null || breaking || !pendingGatherPickups.isEmpty())
                && (!nativeNav.isActive() || "GOAL_PICKUP".equals(nativeNav.activeLeg().purpose()))
                && nativeNav.requestShore(tick, false)) {
            if (nativeNav.isActive()) nativeNav.cancelSafe("WATER_EXIT");
            drops.abandon(pending, item.blockPosition());
            routedDrop = null;
            routedCluster = Set.of();
            targetBlock = null;
            Flight.event("Rejected", "goal.pickup", "origin", pending.origin, "reason", "STALLED");
            approachDryExcavationStart(client.player.blockPosition(), tick);
            return StepTickResult.RUNNING;
        }
        boolean falling = !item.onGround() && !item.isInWater() && client.level.getGameTime() < pending.landingUntil;
        // Start walking while the item falls only over a known level, solid floor.
        var floorCell = item.blockPosition().atY(client.player.getBlockY());
        if (falling && item.getY() >= floorCell.getY() && item.getY() < floorCell.getY() + 2.3
                && PickupTerrain.walkable(client, toPoint(floorCell)) && client.player.onGround()
                && predictsLevelLanding(item, floorCell))
            falling = false;
        if (nativeNav.isActive()) {
            // Preserve an active Origin-Catch step onto a safe vacated ledge block while the popped item
            // is still airborne near that origin so vanilla's inflated pickup box catches it at tick 10!
            boolean activeOriginCatch = originCatchPos != null
                    && "GOAL_PICKUP".equals(nativeNav.activeLeg().purpose())
                    && keepOriginCatch(originCatchPos, pending.origin, item.position(), touching, item.onGround())
                    && homeTravelAllowed(originCatchPos) && PickupTerrain.walkable(client, toPoint(originCatchPos));
            if (activeOriginCatch) {
                var navResult = nativeNav.tick(tick);
                if (navResult == NativeBaritoneNavigator.Result.MOVING) {
                    idleTracker.active(tick);
                    return StepTickResult.RUNNING;
                }
                originCatchPos = null;
                if (navResult == NativeBaritoneNavigator.Result.REACHED) {
                    idleTracker.active(tick);
                    return StepTickResult.RUNNING;
                }
            }
            originCatchPos = null;
            if (touching && activeDescentPlan == null && pending.destination != null) {
                ItemEntity nextInCluster = nextUntouchedClusterDrop(item.getUUID());
                if (nextInCluster != null) {
                    var result = nativeNav.tick(tick);
                    if (result == NativeBaritoneNavigator.Result.MOVING) {
                        var nextPending = drops.pendingDrops.get(nextInCluster.getUUID());
                        routedDrop = nextInCluster.getUUID();
                        if (nextPending != null) nextPending.destination = nextInCluster.position();
                        idleTracker.active(tick);
                        return StepTickResult.RUNNING;
                    }
                    if (result == NativeBaritoneNavigator.Result.FAILED
                            && !pending.recordLocalFailure(nativeNav.lastFailure(), tick))
                        return StepTickResult.failed(nativeNav.lastFailure());
                } else {
                    for (var other : nearbyDrops(gatherItem)) {
                        var p = drops.pendingDrops.get(other.getUUID());
                        if (p == null || p.abandonedUnsafe || PickupTerrain.touching(client, other)
                                || other.distanceToSqr(item) > 4 || other.getBlockY() != client.player.getBlockY()) continue;
                        var result = nativeNav.tick(tick);
                        if (result == NativeBaritoneNavigator.Result.MOVING) {
                            routedDrop = other.getUUID();
                            p.destination = other.position();
                            idleTracker.active(tick);
                            return StepTickResult.RUNNING;
                        }
                        if (result == NativeBaritoneNavigator.Result.FAILED
                                && !pending.recordLocalFailure(nativeNav.lastFailure(), tick))
                            return StepTickResult.failed(nativeNav.lastFailure());
                        break;
                    }
                }
            }
            if (touching || falling || pending.destination == null || item.position().distanceToSqr(pending.destination) > 1) {
                nativeNav.cancelSafe(touching ? "PICKUP_TOUCHED" : falling ? "PICKUP_DROP_FALLING" : "PICKUP_DROP_MOVED");
            } else {
                var navResult = nativeNav.tick(tick);
                if (navResult == NativeBaritoneNavigator.Result.MOVING) {
                    idleTracker.active(tick);
                    return StepTickResult.RUNNING;
                }
                if (navResult == NativeBaritoneNavigator.Result.FAILED
                        && !pending.recordLocalFailure(nativeNav.lastFailure(), tick))
                    return StepTickResult.failed(nativeNav.lastFailure());
            }
        }
        routedDrop = null;
        routedCluster = Set.of();
        if (touching) {
            if (pending.touchUntil == 0) pending.touchUntil = tick + 20;
            idleTracker.idle(tick, IdleReason.PICKUP_VANILLA_DELAY, "gather_touch");
            if (tick >= pending.touchUntil) return StepTickResult.failed("PICKUP_CONTACT_UNCONFIRMED");
            return StepTickResult.RUNNING;
        }
        if (falling) {
            idleTracker.idle(tick, IdleReason.DROP_FALLING, "gather_drop");
            return StepTickResult.RUNNING;
        }
        idleTracker.active(tick);
        pending.touchUntil = 0;
        if (pending.waitingForContact(client.player.blockPosition(), tick)) return StepTickResult.RUNNING;
        if (pending.shelf != null) {
            if (finishShelfContact(item, pending, tick)) return StepTickResult.RUNNING;
            pending.shelf = null;
        }
        if (pending.attempts < 2 && pending.retargets < 6) {
            var goals = PickupTerrain.goals(client, item);
            if (!goals.isEmpty()) {
                goals = goals.stream().filter(p -> new GoalNavWorldAccess().isWithinTravelBounds(blockPos(p))).toList();
                if (goals.isEmpty()) return StepTickResult.failed(ExecutionBounds.reject(
                        "PICKUP_OUTSIDE_TRAVEL_BOUNDS", world.recordedHome(), item.blockPosition()));
            }
            BlockPos departure = client.player.blockPosition();
            Point playerCell = toPoint(departure);
            // A linked drop in a one-high recess has no usable standing cell yet вЂ” either goals is
            // empty or it degenerates to playerCell alone (where Baritone's GoalBlock(playerCell)
            // immediately completes as a no-op if the player stopped on the cell boundary).
            // Reuse the verified monotonic excavation step, never a drop or a jump.
            BlockPos drop = item.blockPosition();
            boolean dropCeilingSolid = isLoaded(drop)
                    && !client.level.getBlockState(drop.above()).getCollisionShape(client.level, drop.above()).isEmpty();
            if (source.isTreeLog() && goals.size() == 1 && goals.getFirst().equals(playerCell)
                    && approachWithinCell(item, pending, tick)) return StepTickResult.RUNNING;
            if (PickupTerrain.shouldOpenRecessContact(
                        goals, playerCell, touching, drop.getY() == departure.getY(), dropCeilingSolid, pending.excavations)
                    && recoverDrop(item, source, pending, tick)) return StepTickResult.RUNNING;
            if (goals.isEmpty() && pending.reobserveGeometry(tick)) return StepTickResult.RUNNING;
            boolean protect = configSupplier.get().protectStructures();
            var descentPlan = PickupDescentPolicy.evaluate(
                    client, protection, protect, world.hasHostileThreat(),
                    departure, goals,
                    cell -> isLoaded(cell) && ExecutionBounds.contains(world.recordedHome(), cell) && !protection.isProtectedForTravel(cell)
                            && PickupTerrain.walkable(client, toPoint(cell)),
                    cell -> clear(toPoint(cell)));
            if (!descentPlan.allowsDescent()) {
                if (canTryPickupStair(descentPlan.reason())
                        && recoverDeepDropStaircase(item, source, pending, tick)) {
                    return StepTickResult.RUNNING;
                }
                // Fail-fast with explicit diagnostic reason вЂ” zero platform pacing!
                DecisionDiagnostics.recordDecision("goal.pickup", item.blockPosition().toShortString(),
                        null, descentPlan.reason(),
                        "player=" + departure.toShortString() + ",drop=" + item.blockPosition().toShortString(),
                        List.of());
                log.info("MCAICORE pickup_rejected reason={} origin={} drop={} player={}",
                        descentPlan.reason(), pending.origin, item.blockPosition(), departure);
                recordPrimaryStepFailure(descentPlan.reason());
                drops.abandon(pending, item.blockPosition());
                return StepTickResult.RUNNING;
            }
            // A descent proof applies only to its landing, never to an unrelated deeper cell.
            goals = descentPlan.kind() == PickupDescentPolicy.PlanKind.SAME_LEVEL
                    ? goals.stream().filter(p -> p.y() >= departure.getY() - 1).toList()
                    : List.of(toPoint(descentPlan.landingCell()));
            List<Point> navGoals = goals.size() > 1
                    ? goals.stream().filter(g -> !g.equals(playerCell)).toList()
                    : goals;
            if (navGoals.isEmpty()) navGoals = goals;
            // If goals degenerated to playerCell alone while not touching (e.g. player stopped on
            // the cell boundary), avoid issuing a Baritone no-op GoalBlock(playerCell): target the
            // drop's own walkable cell when safe, or open contact via excavation for ores.
            if (navGoals.size() == 1 && navGoals.getFirst().equals(playerCell) && !touching) {
                Point dropPt = toPoint(drop);
                if (!dropPt.equals(playerCell) && isLoaded(drop)
                        && ExecutionBounds.contains(world.recordedHome(), drop)
                        && !protection.isProtectedForTravel(drop)
                        && PickupTerrain.walkable(client, dropPt)
                        && drop.getY() >= departure.getY() - 1) {
                    navGoals = List.of(dropPt);
                } else {
                    if (recoverDrop(item, source, pending, tick) || pending.reobserveGeometry(tick))
                        return StepTickResult.RUNNING;
                    // Reissuing the same occupied cell cannot produce a new contact.
                    recordPrimaryStepFailure("PICKUP_NO_DISTINCT_CONTACT");
                    drops.abandon(pending, drop);
                    return StepTickResult.RUNNING;
                }
            }
            Set<UUID> clusterIds = Set.of();
            // A centre-only contact can finish a leg at the cell boundary, too early for
            // vanilla pickup. Prefer full-cell contact or a verified shared cluster cell on
            // level ground. After a missed shared contact, target this item alone.
            if (descentPlan.kind() == PickupDescentPolicy.PlanKind.SAME_LEVEL) {
                var reliable = navGoals.stream().filter(g -> g.y() == departure.getY()
                        && !protection.isProtectedForTravel(blockPos(g))
                        && PickupTerrain.touchesThroughoutCell(client, g, item)).toList();
                if (!reliable.isEmpty()) navGoals = reliable;
            }
            if (pending.attempts == 0 && descentPlan.kind() == PickupDescentPolicy.PlanKind.SAME_LEVEL) {
                var group = nearbyDrops(gatherItem).stream().filter(e -> {
                    var link = drops.pendingDrops.get(e.getUUID());
                    return link != null && !link.abandonedUnsafe && !e.getUUID().equals(item.getUUID())
                            && e.distanceToSqr(item) < 12;
                }).toList();
                var sharedPlan = PickupTerrain.sharedPickupGoals(
                        client, goals, playerCell, departure.getY(), item, group, protection::isProtectedForTravel);
                if (!sharedPlan.goals().isEmpty()) {
                    navGoals = sharedPlan.goals();
                    clusterIds = sharedPlan.coveredIds();
                }
            }
            boolean scaffoldOverride = descentPlan.kind() == PickupDescentPolicy.PlanKind.SCAFFOLD_EXIT;
            var pickupWorld = new GoalNavWorldAccess();
            var shelf = source.isTreeLog() && pending.retargets == 0 && clusterIds.isEmpty()
                    && descentPlan.kind() == PickupDescentPolicy.PlanKind.SAME_LEVEL
                    && !pending.recoveryOutstanding() && activeDescentPlan == null
                    ? PickupTerrain.shelfContact(client, item, departure, navGoals, cell -> isLoaded(cell)
                            && homeTravelAllowed(cell) && pickupWorld.isWithinTravelBounds(cell))
                    : null;
            if (shelf != null && !navGoals.contains(shelf.feet())) {
                navGoals = new ArrayList<>(navGoals);
                navGoals.add(shelf.feet());
            }
            final List<Point> legGoals = navGoals;
            final Set<UUID> legCluster = clusterIds;
            java.util.function.Predicate<Point> arrived = scaffoldOverride
                    ? legGoals::contains
                    : cell -> (shelf != null && shelf.feet().equals(cell))
                            || legGoals.contains(cell) && (legCluster.isEmpty()
                            ? !item.isAlive() || PickupTerrain.touching(client, item)
                            : allAliveClusterTouched(legCluster));
            pending.retargets++;
            if (nativeNav.startLeg("GOAL_PICKUP", legGoals, arrived,
                    tick, 40, scaffoldOverride)) {
                routedDrop = item.getUUID();
                pending.shelf = shelf;
                routedCluster = legCluster;
                pending.destination = item.position();
                if (scaffoldOverride) {
                    activeDescentPlan = descentPlan;
                    scaffoldReturnStartedTick = 0;
                }
            } else if (pending.blockedAfterStall(nativeNav.lastFailure(),
                    activeDescentPlan != null || !pendingGatherPickups.isEmpty() || nativeNav.fatalFailure() != null)) {
                // A loop blacklist can remove the final contact cell. Retire only
                // this drop under the existing bounded replacement allowance.
                recordPrimaryStepFailure("PICKUP_STALLED");
                drops.abandon(pending, item.blockPosition());
            } else {
                return StepTickResult.failed(nativeNav.lastFailure() == null ? "PICKUP_PATH_REJECTED" : nativeNav.lastFailure());
            }
            return StepTickResult.RUNNING;
        }
        if (recoverDrop(item, source, pending, tick)) return StepTickResult.RUNNING;
        if (pending.exhaustedLocalPath() || pending.missedContactTwice(tick)) {
            Flight.event("Rejected", "goal.pickup", "origin", pending.origin, "reason",
                    pending.exhaustedLocalPath() ? "LOCAL_CALC_FAILED" : "STOPPED_WITHOUT_VERIFIED_ARRIVAL");
            drops.abandon(pending, item.blockPosition());
        } else {
            return StepTickResult.failed("PICKUP_RETRY_EXHAUSTED");
        }
        return StepTickResult.RUNNING;
    }

    /**
     * Executes the pre-verified scaffold pillar-up return after descending 2вЂ“3 blocks
     * without a staircase, tracking all temporary blocks for safe cleanup.
     */
    private StepTickResult tickScaffoldReturn(long tick) {
        releaseScaffoldJump();
        if (activeDescentPlan == null || client.player == null || client.level == null) {
            activeDescentPlan = null;
            return StepTickResult.RUNNING;
        }
        if (stepOwner == null || !stepOwner.equals(tokenSupplier.get())
                || !ExecutionBounds.contains(world.recordedHome(), client.player.blockPosition()))
            return StepTickResult.failed("SCAFFOLD_CONTEXT_LOST");
        if (scaffoldReturnStartedTick == 0) {
            scaffoldReturnStartedTick = tick;
            if (nativeNav.isActive() && "GOAL_PICKUP".equals(nativeNav.activeLeg().purpose()))
                nativeNav.cancelSafe("SCAFFOLD_PICKUP_COMPLETE");
        }
        if (tick - scaffoldReturnStartedTick > 160) {
            return StepTickResult.failed("SCAFFOLD_RETURN_TIMEOUT");
        }
        BlockPos playerPos = client.player.blockPosition();
        if (playerPos.getY() >= activeDescentPlan.departureY() && client.player.onGround()) {
            if (nativeNav.isActive()) nativeNav.cancelSafe("SCAFFOLD_EXIT_REACHED");
            recordTemporaryScaffoldBlocks(tick);
            activeDescentPlan = null;
            return StepTickResult.RUNNING;
        }
        BlockPos col = activeDescentPlan.scaffoldColumn();
        if (col == null || !isLoaded(col) || !ExecutionBounds.contains(world.recordedHome(), col))
            return StepTickResult.failed("SCAFFOLD_COLUMN_INVALID");
        // Once the exit leg is issued it owns the whole jump, including airborne ticks.
        // Never feed a stale base leg into the exit or place a block mid-exit.
        if (nativeNav.isActive() && "GOAL_SCAFFOLD_EXIT".equals(nativeNav.activeLeg().purpose())) {
            if (nativeNav.tick(tick) == NativeBaritoneNavigator.Result.FAILED)
                return StepTickResult.failed(nativeNav.lastFailure());
            return StepTickResult.RUNNING;
        }
        // Step 1: move onto the scaffold column base if not standing on it.
        if (playerPos.getX() != col.getX() || playerPos.getZ() != col.getZ()) {
            if (nativeNav.isActive()) {
                var res = nativeNav.tick(tick);
                if (res == NativeBaritoneNavigator.Result.MOVING) return StepTickResult.RUNNING;
                if (res == NativeBaritoneNavigator.Result.FAILED && !client.player.onGround()) {
                    return StepTickResult.RUNNING; // Retry once landed
                }
                if (res == NativeBaritoneNavigator.Result.FAILED) return StepTickResult.failed(nativeNav.lastFailure());
                return StepTickResult.RUNNING;
            }
            if (!client.player.onGround()) return StepTickResult.RUNNING;
            Point basePoint = toPoint(col);
            if (!nativeNav.startLeg("GOAL_SCAFFOLD_BASE", List.of(basePoint), basePoint::equals, tick, 40)) {
                return StepTickResult.failed(nativeNav.lastFailure());
            }
            return StepTickResult.RUNNING;
        }
        if (nativeNav.isActive()) {
            if (!client.player.onGround()) return StepTickResult.RUNNING;
            nativeNav.cancelSafe("SCAFFOLD_BASE_REACHED");
            return StepTickResult.RUNNING;
        }
        // Step 2: walk out as soon as the remaining rise fits a normal step/jump.
        if (activeDescentPlan.departureY() - playerPos.getY() <= 1 && client.player.onGround()
                && activeDescentPlan.topExitCell() != null) {
            Point exitPt = toPoint(activeDescentPlan.topExitCell());
            if (!nativeNav.startLeg("GOAL_SCAFFOLD_EXIT", List.of(exitPt), exitPt::equals, tick, 40))
                return StepTickResult.failed(nativeNav.lastFailure());
            return StepTickResult.RUNNING;
        }
        int rise = activeDescentPlan.departureY() - playerPos.getY();
        if (playerPos.getY() < col.getY()) return StepTickResult.failed("SCAFFOLD_BASE_CHANGED");
        // The last placement can consume the final item several ticks before landing.
        // A jump alone is not a placement: require solid support at the new height.
        boolean supported = client.level.getBlockState(playerPos.below())
                .isFaceSturdy(client.level, playerPos.below(), Direction.UP);
        if (waitForPillarLanding(client.player.onGround(), rise, supported)) return StepTickResult.RUNNING;
        if (client.player.onGround() && PickupDescentPolicy.countDisposableScaffoldBlocks(client) < rise - 1)
            return StepTickResult.failed("SCAFFOLD_RESERVE_LOST");
        // Step 3: jump-place a disposable solid block beneath feet and record it in temporaryPlacedBlocks.
        var inventory = client.player.getInventory();
        int slot = PickupDescentPolicy.findHotbarScaffoldSlot(client);
        if (slot < 0 || gatherItem.equals(ClientCraftingExecutor.itemIdOf(inventory.getItem(slot)))) {
            int alternative = crafting.selectOrSwapToHotbar(stack ->
                    PickupDescentPolicy.isDisposableScaffold(stack)
                            && !gatherItem.equals(ClientCraftingExecutor.itemIdOf(stack)), 7);
            if (alternative >= 0) slot = alternative;
        }
        if (slot < 0) {
            if (crafting.selectOrSwapToHotbar(PickupDescentPolicy::isDisposableScaffold, 7) < 0)
                return StepTickResult.failed("SCAFFOLD_UNAVAILABLE");
            return StepTickResult.RUNNING;
        }
        if (client.player.getInventory().getSelectedSlot() != slot) {
            client.player.getInventory().setSelectedSlot(slot);
        }
        if (client.player.onGround()) {
            if (client.player.getDeltaMovement().horizontalDistance() > 0.06) return StepTickResult.RUNNING;
            baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, true);
            scaffoldJump = true;
            return StepTickResult.RUNNING;
        }
        // Find highest solid support in column below current feet Y.
        int targetPlaceY = (int) Math.floor(client.player.getY() - 1.0);
        BlockPos placeAt = new BlockPos(col.getX(), targetPlaceY, col.getZ());
        BlockPos support = placeAt.below();
        if (stepOwner.equals(tokenSupplier.get()) && ExecutionBounds.contains(world.recordedHome(), placeAt)
                && client.level.getWorldBorder().isWithinBounds(placeAt) && client.player.mayBuild()
                && client.player.getY() >= placeAt.getY() + 1.01
                && client.level.getBlockState(placeAt).canBeReplaced()
                && !protection.inspectHarvestTarget(support, configSupplier.get().protectStructures()).protectedCell()
                && client.level.getBlockState(support).isFaceSturdy(client.level, support, Direction.UP)
                && !protection.inspectHarvestTarget(placeAt, configSupplier.get().protectStructures()).protectedCell()) {
            Vec3 hitPos = Vec3.atBottomCenterOf(placeAt);
            lookAt(hitPos);
            BlockHitResult hit = new BlockHitResult(hitPos, Direction.UP, support, false);
            int before = gatherItem.equals(ClientCraftingExecutor.itemIdOf(client.player.getMainHandItem()))
                    ? world.inventoryCount(gatherItem) : 0;
            var result = crafting.placeSelectedBlock(hit);
            if (result.consumesAction() && client.level.getBlockState(placeAt).isFaceSturdy(client.level, placeAt, Direction.UP)) {
                if (before > 0) scaffoldSpend = new ScaffoldSpend(placeAt, before, tick);
                temporaryPlacedBlocks.addLast(placeAt.immutable());
                Flight.event("PlacementAttempt", "scaffold", "pos", placeAt);
            }
        }
        return StepTickResult.RUNNING;
    }

    private void recordTemporaryScaffoldBlocks(long tick) {
        if (temporaryPlacedBlocks.isEmpty()) return;
        boolean protect = configSupplier.get().protectStructures();
        // Best-effort tracking log; leave blocks intact if player stands on them or out of reach.
        while (!temporaryPlacedBlocks.isEmpty()) {
            BlockPos pos = temporaryPlacedBlocks.pollLast();
            if (isLoaded(pos) && !pos.equals(client.player.blockPosition().below())
                    && !protection.inspectHarvestTarget(pos, protect).protectedCell()) {
                log.info("MCAICORE scaffold_temp_recorded pos={}", pos.toShortString());
            }
        }
    }

    private static boolean yieldsTarget(ItemStack tool, ItemRecipe.GatherSource source, BlockState state) {
        if (source == EXCAVATION_TOOL
                || source.itemId().equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString())) return true;
        for (var enchantment : tool.getEnchantments().keySet()) {
            if (enchantment.is(net.minecraft.world.item.enchantment.Enchantments.SILK_TOUCH)) return false;
        }
        return true;
    }

    private boolean selectToolFor(ItemRecipe.GatherSource source, BlockState block) {
        var inv = client.player.getInventory();
        String kind = source.preferredToolKind();
        if ("PICKAXE".equals(kind)) {
            // Save the last qualifying cuts for the ore. Excavation may use a
            // cheaper pick even when the ore requires iron or better.
            boolean digging = source == EXCAVATION_TOOL && gatherSource != null;
            int keep = harvestReserve(reservedTierCuts, digging
                    && gatherSource.requiredPickaxeTier().satisfies(ItemRecipe.ToolTier.IRON));
            int bestHotbar = -1;
            int bestRank = -1;
            var catalog = RecipeCatalog.standard();
            for (int s = 0; s < 9; s++) {
                ItemStack st = inv.getItem(s);
                if (st.is(ItemTags.PICKAXES) && st.isCorrectToolForDrops(block) && canKeepMining(st) && yieldsTarget(st, source, block)) {
                    int rank = catalog.pickaxeTierOf(ClientCraftingExecutor.itemIdOf(st)).rank();
                    if (rank < source.requiredPickaxeTier().rank()) continue;
                    if (digging && rank >= gatherSource.requiredPickaxeTier().rank()
                            && usableCuts(st) <= keep) continue;
                    // Use the fastest spare cuts first. Keep a contingency for final ore and egress.
                    if (digging && rank >= gatherSource.requiredPickaxeTier().rank()
                            && usableCuts(st) <= reservedTierCuts + 12) rank = source.requiredPickaxeTier().rank();
                    if (rank > bestRank || (rank == bestRank && s == inv.getSelectedSlot())) {
                        bestRank = rank;
                        bestHotbar = s;
                    }
                }
            }
            if (bestHotbar >= 0 && bestRank >= source.requiredPickaxeTier().rank()) {
                if (inv.getSelectedSlot() == bestHotbar) return true;
                long call5 = Flight.attempt("UniversalGoalExecution.setSelectedSlot", "slot", bestHotbar);
                inv.setSelectedSlot(bestHotbar);
                Flight.returned("UniversalGoalExecution.setSelectedSlot", call5);
                return true;
            }
            // Swap best qualifying pickaxe from main inventory to hotbar.
            for (int s = 9; s < 36; s++) {
                ItemStack st = inv.getItem(s);
                if (st.is(ItemTags.PICKAXES) && st.isCorrectToolForDrops(block) && canKeepMining(st) && yieldsTarget(st, source, block)) {
                    String id = ClientCraftingExecutor.itemIdOf(st);
                    if (digging && catalog.pickaxeTierOf(id).satisfies(gatherSource.requiredPickaxeTier())
                            && usableCuts(st) <= keep) continue;
                    if (catalog.pickaxeTierOf(id).satisfies(source.requiredPickaxeTier())) {
                        return crafting.selectOrSwapToHotbar(candidate -> candidate == st, 0) >= 0
                                && client.player.getMainHandItem().isCorrectToolForDrops(block);
                    }
                }
            }
            return false;
        } else if ("AXE".equals(kind)) {
            if (client.player.getMainHandItem().is(ItemTags.AXES) && canKeepMining(client.player.getMainHandItem())) return true;
            for (int s = 0; s < 9; s++) {
                if (inv.getItem(s).is(ItemTags.AXES) && canKeepMining(inv.getItem(s))) {
                    long call6 = Flight.attempt("UniversalGoalExecution.setSelectedSlot", "slot", s);
                    inv.setSelectedSlot(s);
                    Flight.returned("UniversalGoalExecution.setSelectedSlot", call6);
                    return true;
                }
            }
        } else if ("SHOVEL".equals(kind)) {
            return selectSoftTool(block);
        }
        return selectSafeFallback(client.player);
    }

    private boolean selectSoftTool(BlockState block) {
        var inv = client.player.getInventory();
        if (block.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_SHOVEL)) {
            if (client.player.getMainHandItem().is(ItemTags.SHOVELS) && canKeepMining(client.player.getMainHandItem())) return true;
            for (int s = 0; s < 9; s++) {
                if (inv.getItem(s).is(ItemTags.SHOVELS) && canKeepMining(inv.getItem(s))) {
                    long call7 = Flight.attempt("UniversalGoalExecution.setSelectedSlot", "slot", s);
                    inv.setSelectedSlot(s);
                    Flight.returned("UniversalGoalExecution.setSelectedSlot", call7);
                    return true;
                }
            }
        }
        return selectSafeFallback(client.player);
    }

    static boolean selectSafeFallback(net.minecraft.client.player.LocalPlayer player) {
        var inv = player.getInventory();
        if (player.getMainHandItem().isEmpty()) return true;
        for (int pass = 0; pass < 2; pass++) for (int slot = 0; slot < 9; slot++) {
            if (pass == 0 ? inv.getItem(slot).isEmpty() : !inv.getItem(slot).isDamageableItem()) {
                if (slot == inv.getSelectedSlot()) return true;
                long call = Flight.attempt("UniversalGoalExecution.setSelectedSlot", "slot", slot);
                inv.setSelectedSlot(slot);
                Flight.returned("UniversalGoalExecution.setSelectedSlot", call);
                return true;
            }
        }
        return canKeepMining(player.getMainHandItem()); // Full hotbar of tools.
    }

    static boolean canKeepMining(ItemStack stack) {
        return !stack.isDamageableItem() || stack.getMaxDamage() - stack.getDamageValue() > 2;
    }

    record TableContact(BlockPos table, BlockPos feet) {
        boolean applicable(BlockPos target, BlockPos player, boolean owned,
                           java.util.function.Predicate<BlockPos> safe) {
            return owned && table.equals(target) && !feet.equals(player) && safe.test(feet);
        }
    }

    private TableContact tableContact;

    private List<Point> tableApproachCells(BlockPos target) {
        var cells = approachCellsFor(target);
        // A face hit from an off-centre position may have no centre ray.
        // Revisit that stance only. Actual interaction still requires liveHit.
        if (cells.isEmpty() && tableContact != null && isLoaded(target)
                && client.level.getBlockState(target).is(Blocks.CRAFTING_TABLE)
                && tableContact.applicable(target, client.player.blockPosition(), workstations.ownsPlacedTable(target),
                    p -> homeTravelAllowed(p) && ExecutionBounds.contains(world.recordedHome(), p)
                            && PickupTerrain.dryStandable(client, toPoint(p)))) {
            return List.of(toPoint(tableContact.feet()));
        }
        return cells;
    }

    private List<Point> approachCellsFor(BlockPos target) {
        Point origin = toPoint(client.player.blockPosition());
        return nativeNav.interactionGoals(toPoint(target), client.player.getEyeHeight(),
                Math.max(.5, client.player.blockInteractionRange() - .25),
                cell -> (cell.equals(origin) ? liveHit(target, 0.25) : raycastBlock(target, eyeAt(cell), 0.25)) != null);
    }

    private BlockHitResult raycastBlock(BlockPos pos, Vec3 eye, double reachMargin) {
        if (!isLoaded(pos)) return null;
        Vec3 center = Vec3.atCenterOf(pos);
        double reach = Math.max(0.5, client.player.blockInteractionRange() - reachMargin);
        if (eye.distanceToSqr(center) > reach * reach) return null;
        var hit = client.level.clip(new ClipContext(eye, center, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, client.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos) ? hit : null;
    }

    private BlockHitResult liveHit(BlockPos pos, double margin) {
        Vec3 eye = client.player.getEyePosition();
        var hit = raycastBlock(pos, eye, margin);
        if (hit != null) return hit;
        double reach = client.player.blockInteractionRange() - margin;
        double candidateReach = reach + 1.0;
        if (!isLoaded(pos) || eye.distanceToSqr(Vec3.atCenterOf(pos)) > candidateReach * candidateReach) return null;
        var rotation = RotationUtils.reachable(baritone.getPlayerContext(), pos, reach);
        if (rotation.isEmpty()) return null;
        var fallback = RayTraceUtils.rayTraceTowards(client.player, rotation.get(), reach);
        return fallback instanceof BlockHitResult block && block.getType() == HitResult.Type.BLOCK
                && block.getBlockPos().equals(pos) ? block : null;
    }

    private boolean turnForMining(Vec3 target) {
        var p = client.player;
        var d = target.subtract(p.getEyePosition());
        var look = TravelLook.toward(p.getYRot(), p.getXRot(), d.x, d.y, d.z, 28);
        boolean ready = Math.abs(look.yaw()-p.getYRot()) < 28 && Math.abs(look.pitch()-p.getXRot()) < 21;
        p.setYRot(look.yaw());
        p.setXRot(look.pitch());
        return ready;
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
        if (yaw == client.player.getYRot() && pitch == client.player.getXRot()) return;
        long call8 = Flight.attempt("UniversalGoalExecution.setYRot", "yaw", yaw);
        client.player.setYRot(yaw);
        Flight.returned("UniversalGoalExecution.setYRot", call8);
        long call9 = Flight.attempt("UniversalGoalExecution.setXRot", "pitch", Math.clamp(pitch, -90.0f, 90.0f));
        client.player.setXRot(Math.clamp(pitch, -90.0f, 90.0f));
        Flight.returned("UniversalGoalExecution.setXRot", call9);
    }

    private Vec3 eyeAt(Point feet) {
        return new Vec3(feet.x() + 0.5, feet.y() + client.player.getEyeHeight(), feet.z() + 0.5);
    }

    private void stopBreaking() {
        if (!breaking) return;
        breaking = false;
        if (client.gameMode != null && client.gameMode.isDestroying()) {
            long call10 = Flight.attempt("UniversalGoalExecution.resetBlockRemoving");
            baritone.getPlayerContext().playerController().resetBlockRemoving();
            Flight.returned("UniversalGoalExecution.resetBlockRemoving", call10);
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

    static int calibrateSurfaceTrail(int recordedTrail, double distSqToHome, int climb) {
        if (climb > 6) return recordedTrail;
        int direct = (int) Math.ceil(Math.sqrt(Math.max(0.0, distSqToHome)) * 1.25) + 12;
        return Math.min(recordedTrail, direct);
    }

    static double combinedTargetScore(double approachCost, BlockPos candidate, BlockPos returnAnchor) {
        if (returnAnchor == null || candidate == null) return approachCost;
        double horiz = Math.hypot(candidate.getX() - returnAnchor.getX(), candidate.getZ() - returnAnchor.getZ());
        double vert = Math.abs(candidate.getY() - returnAnchor.getY());
        return approachCost + 0.35 * (horiz + 0.5 * vert);
    }

    static boolean withinStepOrHomeBound(BlockPos home, BlockPos originAnchor, BlockPos pos, int searchRadius) {
        if (!ExecutionBounds.contains(home, pos)) return false;
        if (originAnchor == null) return true;
        long dx = pos.getX() - originAnchor.getX();
        long dz = pos.getZ() - originAnchor.getZ();
        long limit = searchRadius + 8L;
        if (dx * dx + dz * dz <= limit * limit) return true;
        return home != null && horizontalDistanceSq(home, pos) <= horizontalDistanceSq(home, originAnchor);
    }

    static boolean withinOutboundExcavationMargin(BlockPos home, BlockPos player, BlockPos landing) {
        if (!ExecutionBounds.contains(home, landing)) return false;
        if (home == null) return true;
        long margin = ExecutionBounds.RADIUS - 6L;
        long landingDistSq = horizontalDistanceSq(home, landing);
        return landingDistSq <= margin * margin || landingDistSq < horizontalDistanceSq(home, player);
    }

    private final class GoalNavWorldAccess implements NativeBaritoneNavigator.WorldAccess {
        @Override
        public NativeBaritoneNavigator.PlayerState player() {
            if (client.player == null) return null;
            var p = client.player;
            var v = p.getDeltaMovement();
            return new NativeBaritoneNavigator.PlayerState(toPoint(p.blockPosition()),
                    p.getX(), p.getY(), p.getZ(), v.x, v.y, v.z, p.onGround());
        }

        @Override
        public boolean isChunkLoaded(BlockPos pos) {
            return isLoaded(pos);
        }

        @Override
        public boolean isPlayerInWater() {
            return client.player != null && client.player.isInWater();
        }

        @Override
        public boolean isWaterSurface(BlockPos pos) {
            return WaterOverhangBypass.isWaterSurface(client, pos);
        }

        @Override
        public boolean hasLowWaterCeiling(BlockPos pos) {
            return WaterOverhangBypass.hasLowWaterCeiling(client, pos);
        }

        @Override
        public boolean isOpenWaterSurface(BlockPos pos) {
            return WaterOverhangBypass.isOpenWaterSurface(client, pos);
        }

        @Override public boolean hasDropHeadroom(Point landing) {
            // Feet and head can both fit after a descent, yet a canopy
            // may block the player's head before they leave the lip.
            return PickupTerrain.dryClear(client, landing.offset(0, 2, 0));
        }

        @Override public boolean shouldBrakeDescent(Point landing) {
            var player = client.player;
            return player != null && blockPos(landing).equals(excavationLanding)
                    && brakeAtExcavationStep(excavationDeparture, excavationLanding, player.position(),
                        player.getDeltaMovement(), player.getBoundingBox(),
                        UniversalGoalExecution.this::dryStep, p -> clear(toPoint(p)));
        }

        @Override
        public boolean isStandable(Point pos) {
            if (canopyRelay != null && homeDestination != null && world.recordedHome() == null
                    && canopyRelay.equals(blockPos(pos))) return naturalSupport(canopyRelay) && supportedRelay(canopyRelay);
            return surveyingHome ? surveyTransit(blockPos(pos)) : standable(pos);
        }

        @Override
        public boolean isWithinTravelBounds(BlockPos pos) {
            BlockPos home = world.recordedHome();
            if (!ExecutionBounds.contains(home, pos)) return false;
            if (originAnchor == null || workstations.isReturningToVerifiedTable() || rejoiningStep()) return true;
            return withinStepOrHomeBound(home, originAnchor, pos, searchRadius);
        }

        @Override
        public boolean isProtected(BlockPos pos) {
            return (surveyingHome && !surveyTransit(pos)) || (homeDestination != null && !homeTravelAllowed(pos)) || protection.isProtectedForTravel(pos)
                    || (gatherSource != null && isOre(gatherSource) && !pos.equals(client.player.blockPosition())
                        && !pos.equals(safeStep) && matchesGatherBlock(pos.below(), gatherSource));
        }

        @Override
        public boolean isProtectedForPickup(BlockPos pos) {
            return protection.isProtectedForTravel(pos);
        }

        @Override
        public long protectionRevision() {
            return protection.protectionRevision();
        }

        @Override public boolean requiresReversibleTravel() {
            return surveyingHome || homeDestination == null || world.recordedHome() != null;
        }

        @Override public boolean isPickupStandable(Point p) { return PickupTerrain.walkable(client, p); }

        @Override public boolean hasPickupExit(BlockPos landing, BlockPos departure) {
            return PickupTerrain.hasExit(landing, departure,
                    cell -> isLoaded(cell) && isWithinTravelBounds(cell) && !isProtectedForPickup(cell)
                            && PickupTerrain.walkable(client, toPoint(cell)),
                    cell -> clear(toPoint(cell)));
        }
    }
}
