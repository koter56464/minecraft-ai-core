package dev.mcaicore.fabric;

import static dev.mcaicore.fabric.PickupTerrain.toPoint;

import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.Flight;
import dev.mcaicore.autonomy.ItemRecipe.ToolTier;
import dev.mcaicore.autonomy.RecipeCatalog;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.skeleton.Skeleton;
import net.minecraft.world.entity.monster.spider.Spider;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Raises player XP level toward {@code targetLevel} by mining exposed XP-dropping ores (never
 * using Silk Touch), collecting nearby XP orbs, and falling back to safe non-creeper melee mobs.
 */
final class XpHarvester {
    private static final int MAX_TICKS = 6000;
    private static final int ORB_WAIT_TICKS = 16;

    private static final Set<Block> XP_ORES = Set.of(
            Blocks.COAL_ORE, Blocks.DEEPSLATE_COAL_ORE,
            Blocks.LAPIS_ORE, Blocks.DEEPSLATE_LAPIS_ORE,
            Blocks.REDSTONE_ORE, Blocks.DEEPSLATE_REDSTONE_ORE,
            Blocks.DIAMOND_ORE, Blocks.DEEPSLATE_DIAMOND_ORE,
            Blocks.EMERALD_ORE, Blocks.DEEPSLATE_EMERALD_ORE,
            Blocks.NETHER_QUARTZ_ORE);

    private final Minecraft client;
    private final FabricWorldPort world;
    private final ClientWorldProtection protection;
    private final NativeBaritoneNavigator nav;
    private final ClientCraftingExecutor hands;
    private final Predicate<BlockPos> permitted;
    private final Logger log;

    private final Set<BlockPos> skippedOres = new HashSet<>();
    private BlockPos targetOre;
    private LivingEntity targetMob;
    private boolean breaking;
    private long startedTick = -1;
    private long waitOrbsUntil;
    private long nextAttackTick;

    XpHarvester(Minecraft client, FabricWorldPort world, ClientWorldProtection protection,
                NativeBaritoneNavigator nav, ClientCraftingExecutor hands,
                Predicate<BlockPos> permitted, Logger log) {
        this.client = client;
        this.world = world;
        this.protection = protection;
        this.nav = nav;
        this.hands = hands;
        this.permitted = permitted;
        this.log = log;
    }

    void reset() {
        stopBreaking();
        skippedOres.clear();
        targetOre = null;
        targetMob = null;
        startedTick = -1;
        waitOrbsUntil = 0;
        nextAttackTick = 0;
    }

    private void stopBreaking() {
        if (breaking && client.gameMode != null) {
            client.gameMode.stopDestroyBlock();
        }
        breaking = false;
    }

    StepTickResult tick(int targetLevel, int radius, long tick) {
        var player = client.player;
        if (player == null || client.level == null || client.gameMode == null) {
            return StepTickResult.failed("CLIENT_NOT_READY");
        }
        if (startedTick < 0) startedTick = tick;
        if (player.experienceLevel >= targetLevel) {
            stopBreaking();
            if (nav.isActive()) nav.cancelSafe("XP_REACHED");
            log.info("MCAICORE xp_harvest_complete level={} target={}", player.experienceLevel, targetLevel);
            return StepTickResult.COMPLETED;
        }
        if (tick - startedTick > MAX_TICKS) {
            stopBreaking();
            return StepTickResult.failed("XP_TARGET_UNREACHABLE:" + player.experienceLevel + "/" + targetLevel);
        }

        BlockPos home = world.recordedHome();

        // 1. Collect nearby XP orbs first.
        if (!breaking) {
            var orb = client.level.getEntitiesOfClass(ExperienceOrb.class,
                    player.getBoundingBox().inflate(8.0, 4.0, 8.0),
                    o -> o.isAlive() && inside(home, o.blockPosition())).stream()
                    .min(Comparator.comparingDouble(o -> o.distanceToSqr(player))).orElse(null);
            if (orb != null) {
                if (nav.isActive()) {
                    nav.tick(tick);
                    return StepTickResult.RUNNING;
                }
                Point goal = toPoint(orb.blockPosition());
                if (PickupTerrain.walkable(client, goal)) {
                    nav.startLeg("GOAL_PICKUP", List.of(goal),
                            pt -> !orb.isAlive() || orb.distanceToSqr(player) <= 1.5, tick, 60);
                    return StepTickResult.RUNNING;
                }
            }
        }
        if (tick < waitOrbsUntil) return StepTickResult.RUNNING;

        // 2. Mine reachable XP-yielding ores (never Silk Touch).
        if (targetOre != null && (!client.level.hasChunkAt(targetOre)
                || !XP_ORES.contains(client.level.getBlockState(targetOre).getBlock()))) {
            stopBreaking();
            targetOre = null;
            waitOrbsUntil = tick + ORB_WAIT_TICKS;
            return StepTickResult.RUNNING;
        }
        if (targetOre == null) {
            targetOre = findXpOre(player.blockPosition(), home, Math.min(radius, 24));
        }
        if (targetOre != null) {
            var hit = world.miningHit(targetOre);
            if (hit != null) {
                if (nav.isActive()) nav.cancelSafe("ORE_IN_REACH");
                if (selectNonSilkPickaxe(client.level.getBlockState(targetOre).getBlock()) < 0) {
                    skippedOres.add(targetOre);
                    targetOre = null;
                    return StepTickResult.RUNNING;
                }
                long c1 = Flight.attempt("XpHarvester.lookAt");
                hands.lookAt(hit.getLocation());
                Flight.returned("XpHarvester.lookAt", c1);
                if (!breaking) {
                    client.gameMode.startDestroyBlock(targetOre, hit.getDirection());
                    breaking = true;
                } else {
                    client.gameMode.continueDestroyBlock(targetOre, hit.getDirection());
                }
                player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
                return StepTickResult.RUNNING;
            }
            if (nav.isActive()) {
                var res = nav.tick(tick);
                if (res == NativeBaritoneNavigator.Result.FAILED) {
                    skippedOres.add(targetOre);
                    targetOre = null;
                    if (nav.fatalFailure() != null) return StepTickResult.failed(nav.fatalFailure());
                }
                return StepTickResult.RUNNING;
            }
            List<Point> goals = nav.interactionGoals(toPoint(targetOre), player.getEyeHeight(), 4.2,
                    pt -> inside(home, PickupTerrain.blockPos(pt)));
            if (goals.isEmpty() || !nav.startLeg("GOAL_ORE_APPROACH", goals,
                    pt -> world.miningHit(targetOre) != null, tick, 120)) {
                skippedOres.add(targetOre);
                targetOre = null;
            }
            return StepTickResult.RUNNING;
        }

        // 3. Fallback: safe lone non-creeper melee mobs when healthy.
        if (player.getHealth() >= 14.0f && player.getFoodData().getFoodLevel() >= 10) {
            if (targetMob != null && (!targetMob.isAlive() || !inside(home, targetMob.blockPosition()))) {
                targetMob = null;
                waitOrbsUntil = tick + ORB_WAIT_TICKS;
                return StepTickResult.RUNNING;
            }
            if (targetMob == null) {
                targetMob = client.level.getEntitiesOfClass(LivingEntity.class,
                        player.getBoundingBox().inflate(Math.min(radius, 24), 8.0, Math.min(radius, 24)),
                        e -> e != player && e.isAlive() && inside(home, e.blockPosition())
                                && !protection.inspectEntityTarget(e, true).protectedCell()
                                && isSafeXpMob(e)).stream()
                        .min(Comparator.comparingDouble(e -> e.distanceToSqr(player))).orElse(null);
            }
            if (targetMob != null) {
                double distSq = player.distanceToSqr(targetMob);
                if (distSq <= 3.2 * 3.2 && player.hasLineOfSight(targetMob)) {
                    if (nav.isActive()) nav.cancelSafe("XP_MOB_REACH");
                    if (tick >= nextAttackTick && player.getAttackStrengthScale(0.0f) >= 0.9f) {
                        hands.lookAt(targetMob.position().add(0, targetMob.getBbHeight() * 0.6, 0));
                        client.gameMode.attack(player, targetMob);
                        player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
                        nextAttackTick = tick + 10;
                    }
                    return StepTickResult.RUNNING;
                }
                if (nav.isActive()) {
                    if (nav.activeLeg().goal() instanceof FoodSurvivalExecutor.GoalFollowEntity follow) {
                        BlockPos bp = targetMob.blockPosition();
                        follow.update(new FoodSurvivalExecutor.FollowTarget(
                                targetMob.getX(), targetMob.getY(), targetMob.getZ(),
                                bp.getX(), bp.getY(), bp.getZ(), 2.8 * 2.8));
                    }
                    var res = nav.tick(tick);
                    if (res == NativeBaritoneNavigator.Result.FAILED && nav.fatalFailure() != null) {
                        return StepTickResult.failed(nav.fatalFailure());
                    }
                    return StepTickResult.RUNNING;
                }
                BlockPos bp = targetMob.blockPosition();
                var follow = new FoodSurvivalExecutor.GoalFollowEntity(
                        new FoodSurvivalExecutor.FollowTarget(targetMob.getX(), targetMob.getY(), targetMob.getZ(),
                                bp.getX(), bp.getY(), bp.getZ(), 2.8 * 2.8));
                LivingEntity locked = targetMob;
                nav.startFollowLeg("FOOD_HUNT_MOB", follow,
                        pt -> !locked.isAlive() || player.distanceToSqr(locked) <= 2.8 * 2.8, tick, 120);
                return StepTickResult.RUNNING;
            }
        }

        return StepTickResult.failed("XP_TARGET_UNREACHABLE:" + player.experienceLevel + "/" + targetLevel);
    }

    private static boolean isSafeXpMob(LivingEntity e) {
        return e instanceof Animal || e instanceof Zombie || e instanceof Skeleton || e instanceof Spider;
    }

    private BlockPos findXpOre(BlockPos origin, BlockPos home, int radius) {
        BlockPos best = null;
        double bestDist = Double.POSITIVE_INFINITY;
        int r = Math.min(radius, 18);
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int dy = -10; dy <= 10; dy++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    if (skippedOres.contains(p) || !client.level.hasChunkAt(p)) continue;
                    if (!inside(home, p)) continue;
                    var block = client.level.getBlockState(p).getBlock();
                    if (!XP_ORES.contains(block)) continue;
                    if (!canMineWithHeldPickaxe(block)) continue;
                    boolean exposed = false;
                    boolean unsafeFluid = false;
                    for (Direction d : Direction.values()) {
                        BlockPos n = p.relative(d);
                        if (!client.level.hasChunkAt(n)) continue;
                        var ns = client.level.getBlockState(n);
                        if (!ns.getFluidState().isEmpty()) {
                            unsafeFluid = true;
                            break;
                        }
                        if (ns.getCollisionShape(client.level, n).isEmpty()) exposed = true;
                    }
                    if (unsafeFluid || !exposed) continue;
                    double d = origin.distSqr(p);
                    if (d < bestDist) {
                        bestDist = d;
                        best = p.immutable();
                    }
                }
            }
        }
        return best;
    }

    private ToolTier requiredTier(Block block) {
        if (block == Blocks.COAL_ORE || block == Blocks.DEEPSLATE_COAL_ORE
                || block == Blocks.NETHER_QUARTZ_ORE) return ToolTier.WOOD;
        if (block == Blocks.LAPIS_ORE || block == Blocks.DEEPSLATE_LAPIS_ORE) return ToolTier.STONE;
        return ToolTier.IRON;
    }

    private boolean canMineWithHeldPickaxe(Block block) {
        ToolTier need = requiredTier(block);
        ToolTier best = RecipeCatalog.standard().highestPickaxeTier(world.inventorySnapshot());
        return best.satisfies(need);
    }

    private int selectNonSilkPickaxe(Block block) {
        ToolTier need = requiredTier(block);
        return hands.selectOrSwapToHotbar(stack -> {
            if (stack.isEmpty()) return false;
            String id = ClientCraftingExecutor.itemIdOf(stack);
            if (!RecipeCatalog.standard().pickaxeTierOf(id).satisfies(need)) return false;
            for (var ench : stack.getEnchantments().keySet()) {
                if (ench.is(Enchantments.SILK_TOUCH)) return false;
            }
            return true;
        }, 1);
    }

    private boolean inside(BlockPos home, BlockPos pos) {
        return pos != null && ExecutionBounds.contains(home, pos) && permitted.test(pos);
    }
}
