package dev.mcaicore.fabric;

import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.Flight;
import dev.mcaicore.autonomy.ItemRecipe.MobDropSource;
import dev.mcaicore.autonomy.ResourceDependencyPlanner.PlanStep;
import dev.mcaicore.autonomy.UniversalGoalMission.StepOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission.StepTickResult;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Bounded melee hunter for declarative {@link MobDropSource} steps (e.g., leather from cows).
 * Reuses {@link FoodSurvivalExecutor.GoalFollowEntity} and {@link NativeBaritoneNavigator} while
 * honoring {@link ExecutionBounds} and {@link ClientWorldProtection}.
 */
final class MobResourceHunter {
    private static final double MELEE_REACH_SQ = 3.2 * 3.2;
    private static final int MAX_EXPLORE_TICKS = 1200;

    private final Minecraft client;
    private final FabricWorldPort world;
    private final ClientWorldProtection protection;
    private final NativeBaritoneNavigator nav;
    private final ClientCraftingExecutor hands;
    private final Predicate<BlockPos> permitted;
    private final Logger log;

    private final Map<UUID, Integer> dropAttempts = new HashMap<>();
    private LivingEntity target;
    private ItemEntity pickup;
    private long nextAttackTick;
    private long idleSince = -1;
    private long startedTick = -1;
    private int initialCount;
    private String activeItem;

    MobResourceHunter(Minecraft client, FabricWorldPort world, ClientWorldProtection protection,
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
        target = null;
        pickup = null;
        dropAttempts.clear();
        nextAttackTick = 0;
        idleSince = -1;
        startedTick = -1;
        initialCount = 0;
        activeItem = null;
    }

    StepTickResult tick(PlanStep step, int radius, int stepInitialCount, long tick,
                        Function<Long, StepTickResult> exploreFallback) {
        var player = client.player;
        if (player == null || client.level == null || client.gameMode == null) {
            return StepTickResult.failed("CLIENT_NOT_READY");
        }
        MobDropSource source = step.mobDropSource();
        if (source == null || step.outputItem() == null) {
            return StepTickResult.failed("INVALID_MOB_SOURCE");
        }
        if (startedTick < 0 || !step.outputItem().equals(activeItem)) {
            reset();
            startedTick = tick;
            activeItem = step.outputItem();
            initialCount = stepInitialCount;
        }
        int current = world.inventoryCount(step.outputItem());
        if (current >= initialCount + step.targetAmount()) {
            if (nav.isActive()) nav.cancelSafe("MOB_DROP_ACQUIRED");
            log.info("MCAICORE mob_hunt_complete item={} have={} initial={} target={}",
                    step.outputItem(), current, initialCount, step.targetAmount());
            return StepTickResult.COMPLETED;
        }

        BlockPos home = world.recordedHome();
        double scanRange = Math.max(12.0, Math.min(radius, 48));
        var box = player.getBoundingBox().inflate(scanRange, 12.0, scanRange);

        // 1. Collect matching drops first (never leave drops on the ground).
        if (pickup != null && (!pickup.isAlive() || !inside(home, pickup.blockPosition()))) {
            if (nav.isActive() && "GOAL_PICKUP".equals(nav.activeLeg().purpose())) {
                nav.cancelSafe("DROP_GONE");
            }
            pickup = null;
        }
        if (pickup == null) {
            pickup = client.level.getEntitiesOfClass(ItemEntity.class, box, e -> e.isAlive()
                    && step.outputItem().equals(ClientCraftingExecutor.itemIdOf(e.getItem()))
                    && inside(home, e.blockPosition())
                    && dropAttempts.getOrDefault(e.getUUID(), 0) < 3).stream()
                    .min(Comparator.comparingDouble(e -> e.distanceToSqr(player)))
                    .orElse(null);
        }
        if (pickup != null) {
            idleSince = -1;
            if (nav.isActive() && "FOOD_HUNT_MOB".equals(nav.activeLeg().purpose())) {
                nav.cancelSafe("COLLECT_DROP");
            }
            if (nav.isActive()) {
                var res = nav.tick(tick);
                if (res != NativeBaritoneNavigator.Result.MOVING) {
                    if (nav.fatalFailure() != null) return StepTickResult.failed(nav.fatalFailure());
                    pickup = null;
                }
                return StepTickResult.RUNNING;
            }
            dropAttempts.merge(pickup.getUUID(), 1, Integer::sum);
            var goals = PickupTerrain.goals(client, pickup).stream()
                    .filter(pt -> inside(home, PickupTerrain.blockPos(pt)))
                    .limit(4)
                    .toList();
            if (goals.isEmpty() || !nav.startLeg("GOAL_PICKUP", goals,
                    pt -> !pickup.isAlive() || PickupTerrain.touching(client, pickup), tick, 100)) {
                pickup = null;
            }
            return StepTickResult.RUNNING;
        }

        // 2. Find nearest allowed matching entity.
        Set<String> types = new HashSet<>(source.entityTypes());
        if (target != null && (!target.isAlive() || !inside(home, target.blockPosition())
                || protection.inspectEntityTarget(target, true).protectedCell())) {
            target = null;
            if (nav.isActive() && "FOOD_HUNT_MOB".equals(nav.activeLeg().purpose())) {
                nav.cancelSafe("TARGET_GONE");
            }
        }
        if (target == null) {
            target = client.level.getEntitiesOfClass(LivingEntity.class, box, e -> {
                if (e == player || !e.isAlive()) return false;
                String typeId = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString();
                return types.contains(typeId)
                        && inside(home, e.blockPosition())
                        && !protection.inspectEntityTarget(e, true).protectedCell();
            }).stream().min(Comparator.comparingDouble(e -> e.distanceToSqr(player))).orElse(null);
        }

        if (target == null) {
            if (idleSince < 0) idleSince = tick;
            if (exploreFallback != null && tick - idleSince < MAX_EXPLORE_TICKS) {
                StepTickResult exp = exploreFallback.apply(tick);
                if (exp.outcome() == StepOutcome.FAILED) {
                    return StepTickResult.failed("NO_MOB_SOURCE:" + step.outputItem());
                }
                return StepTickResult.RUNNING;
            }
            return StepTickResult.failed("NO_MOB_SOURCE:" + step.outputItem());
        }
        idleSince = -1;

        // 3. Equip best melee weapon and attack when within reach, else follow.
        double distSq = player.distanceToSqr(target);
        if (distSq <= MELEE_REACH_SQ && player.hasLineOfSight(target)) {
            if (nav.isActive()) nav.cancelSafe("MELEE_REACH");
            equipBestWeapon();
            if (tick >= nextAttackTick && player.getAttackStrengthScale(0.0f) >= 0.9f) {
                Vec3 aim = target.position().add(0, target.getBbHeight() * 0.6, 0);
                long c1 = Flight.attempt("MobResourceHunter.lookAt");
                hands.lookAt(aim);
                Flight.returned("MobResourceHunter.lookAt", c1);
                long c2 = Flight.attempt("MobResourceHunter.attack", "entity", target.getId());
                client.gameMode.attack(player, target);
                player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
                Flight.returned("MobResourceHunter.attack", c2);
                nextAttackTick = tick + 10;
            }
            return StepTickResult.RUNNING;
        }

        if (nav.isActive()) {
            if (nav.activeLeg().goal() instanceof FoodSurvivalExecutor.GoalFollowEntity follow) {
                BlockPos bp = target.blockPosition();
                follow.update(new FoodSurvivalExecutor.FollowTarget(
                        target.getX(), target.getY(), target.getZ(),
                        bp.getX(), bp.getY(), bp.getZ(), 2.8 * 2.8));
            }
            var res = nav.tick(tick);
            if (res == NativeBaritoneNavigator.Result.FAILED && nav.fatalFailure() != null) {
                return StepTickResult.failed(nav.fatalFailure());
            }
            return StepTickResult.RUNNING;
        }

        BlockPos bp = target.blockPosition();
        var followGoal = new FoodSurvivalExecutor.GoalFollowEntity(
                new FoodSurvivalExecutor.FollowTarget(target.getX(), target.getY(), target.getZ(),
                        bp.getX(), bp.getY(), bp.getZ(), 2.8 * 2.8));
        LivingEntity locked = target;
        nav.startFollowLeg("FOOD_HUNT_MOB", followGoal,
                pt -> !locked.isAlive() || player.distanceToSqr(locked) <= 2.8 * 2.8, tick, 120);
        return StepTickResult.RUNNING;
    }

    private void equipBestWeapon() {
        List<String> order = List.of(
                "minecraft:diamond_sword", "minecraft:iron_sword",
                "minecraft:stone_sword", "minecraft:wooden_sword",
                "minecraft:diamond_axe", "minecraft:iron_axe",
                "minecraft:stone_axe", "minecraft:wooden_axe");
        for (String id : order) {
            if (id.equals(ClientCraftingExecutor.itemIdOf(client.player.getMainHandItem()))) return;
            if (hands.selectOrSwapToHotbar(id, 0) >= 0) return;
        }
    }

    private boolean inside(BlockPos home, BlockPos pos) {
        return pos != null && ExecutionBounds.contains(home, pos) && permitted.test(pos);
    }
}
