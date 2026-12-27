package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.autonomy.FoodPolicy;
import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

/**
 * Focused live gameplay verification starting with zero food:
 * 1. Idle autonomous food acquisition (hunts/harvests, eats to restore hunger, and replenishes inventory reserve).
 * 2. Mission-independent preemption & resumption (suspends an active UniversalGoalMission to replenish food, then completes the mission).
 */
public final class FoodAcquisitionGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        var log = LoggerFactory.getLogger(getClass());
        var core = GameplayTestSupport.core();
        try (var world = context.worldBuilder().adjustSettings(settings ->
                settings.setDifficulty(Difficulty.NORMAL)).create()) {
            BlockPos start = GameplayTestSupport.ready(context, world, core);
            context.runOnClient(c -> core.guiController().resetDefaults());

            int x = start.getX();
            int y = start.getY();
            int z = start.getZ();
            world.getServer().runCommand("gamemode survival @p");
            world.getServer().runCommand("gamerule minecraft:spawn_mobs false");
            world.getServer().runCommand("time set day");
            world.getServer().runCommand("fill " + (x - 14) + " " + (y - 1) + " " + (z - 14) + " "
                    + (x + 14) + " " + (y - 1) + " " + (z + 14) + " minecraft:grass_block");
            world.getServer().runCommand("fill " + (x - 14) + " " + y + " " + (z - 14) + " "
                    + (x + 14) + " " + (y + 5) + " " + (z + 14) + " minecraft:air");
            world.getServer().runCommand("tp @p " + (x + 0.5) + " " + y + " " + (z + 0.5));
            world.getServer().runCommand("clear @p");
            context.waitFor(c -> c.player.onGround() && c.player.getInventory().isEmpty(), 80);

            world.getServer().runCommand("item replace entity @p hotbar.2 with diamond_sword");
            // Part 1: Idle survival starting with zero food and hungry player.
            // A single stationary animal makes the initial path and subsequent displacement unambiguous.
            world.getServer().runCommand("summon minecraft:cow " + (x + 11.5) + " " + y + " " + (z + 0.5)
                    + " {NoAI:1b,PersistenceRequired:1b,Tags:[\"mcaicore_food_mob\",\"follow_probe\"]}");
            world.getServer().runOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                p.getFoodData().setFoodLevel(8);
                p.getFoodData().setSaturation(0.0f);
            });
            context.waitFor(c -> core.foodSurvival().active(), 100);
            verifyFollowUpdate(context, world, start);
            world.getServer().runCommand("data merge entity @e[tag=follow_probe,limit=1] {NoAI:0b}");
            spawnPastureAnimals(world, x, y, z);
            verifyMovingHunt(context, Items.DIAMOND_SWORD);
            context.waitFor(c -> !core.foodSurvival().isBusy()
                    && c.player.getFoodData().getFoodLevel() > 12
                    && FoodPolicy.calculateCleanFoodScore(
                            collectFoodCandidatesOnClient(c)) >= 16, 2400);

            var part1Summary = context.computeOnClient(c -> "food=" + c.player.getFoodData().getFoodLevel()
                    + " cleanScore=" + FoodPolicy.calculateCleanFoodScore(collectFoodCandidatesOnClient(c)));
            log.info("FOOD_PART1_IDLE_PASSED {}", part1Summary);

            // Part 2: Mid-mission food depletion independent of active mission.
            world.getServer().runCommand("kill @e[tag=mcaicore_food_mob]");
            world.getServer().runCommand("kill @e[type=minecraft:item]");
            world.getServer().runCommand("clear @p");
            world.getServer().runCommand("tp @p " + (x + 0.5) + " " + y + " " + (z + 0.5));
            for (int ty = 0; ty < 4; ty++) {
                world.getServer().runCommand("setblock " + (x + 8) + " " + (y + ty) + " " + z + " minecraft:oak_log");
                world.getServer().runCommand("setblock " + (x + 12) + " " + (y + ty) + " " + z + " minecraft:oak_log");
            }
            world.getServer().runOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                p.getFoodData().setFoodLevel(20);
            });
            context.waitTicks(45);
            GameplayTestSupport.command(context, "mcaicore goal oak_planks 16 48");
            context.waitFor(c -> core.universalGoal().owns(core.taskSnapshot()), 100);

            world.getServer().runCommand("item replace entity @p hotbar.3 with iron_axe");
            // Drop food to hungry with no food mid-mission and summon fresh pasture animals.
            spawnPastureAnimals(world, x, y, z);
            world.getServer().runOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                p.getFoodData().setFoodLevel(8);
                p.getFoodData().setSaturation(0.0f);
            });

            context.waitFor(c -> core.foodSurvival().active() && core.universalGoal().suspended(), 120);
            verifyMovingHunt(context, Items.IRON_AXE);
            context.waitFor(c -> !core.universalGoal().active() && !core.foodSurvival().isBusy(), 3000);

            var goalState = context.computeOnClient(c -> core.universalGoal().state());
            boolean verified = world.getServer().computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                return p.getFoodData().getFoodLevel() > 12
                        && p.getInventory().countItem(Items.OAK_PLANKS) >= 16;
            });
            int finalReserve = context.computeOnClient(c ->
                    FoodPolicy.calculateCleanFoodScore(collectFoodCandidatesOnClient(c)));
            if (goalState.phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || !verified || finalReserve < 16
                    || core.taskSnapshot().owner() != ControlOwner.NONE) {
                throw new AssertionError("FoodAcquisitionGameTest failed: goal=" + goalState
                        + " verified=" + verified + " reserve=" + finalReserve);
            }
            log.info("FOOD_ACQUISITION_GAMETEST_PASSED goal={} reserve={}", goalState, finalReserve);
        } finally {
            context.restoreDefaultGameOptions();
        }
    }

    private static void verifyFollowUpdate(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext world, BlockPos start) {
        var pathing = BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior();
        BlockPos old = start.offset(11, 0, 0);
        BlockPos moved = start.offset(0, 0, 11);
        context.waitFor(c -> pathing.getGoal() instanceof FoodSurvivalExecutor.GoalFollowEntity goal
                && goal.isInGoal(old) && !goal.isInGoal(moved) && goal.heuristic(old) < goal.heuristic(moved)
                && pathing.getCurrent() != null && goal.isInGoal(pathing.getCurrent().getPath().getDest()), 120);
        var goal = context.computeOnClient(c -> pathing.getGoal());
        world.getServer().runCommand("tp @e[tag=follow_probe] " + (moved.getX() + 0.5) + " "
                + moved.getY() + " " + (moved.getZ() + 0.5));
        context.waitFor(c -> pathing.getGoal() == goal && !goal.isInGoal(old) && goal.isInGoal(moved)
                && goal.heuristic(moved) < goal.heuristic(old), 20);
        context.waitFor(c -> pathing.getGoal() == goal && pathing.getCurrent() != null
                && goal.isInGoal(pathing.getCurrent().getPath().getDest()), 120);
        LoggerFactory.getLogger(FoodAcquisitionGameTest.class).info("FOOD_FOLLOW_UPDATE_PASS old={} moved={}", old, moved);
    }

    private static void verifyMovingHunt(ClientGameTestContext context, Item weapon) {
        var wounded = new java.util.IdentityHashMap<LivingEntity, Vec3>();
        context.waitFor(c -> {
            if (!c.player.getMainHandItem().is(weapon)) return false;
            for (var animal : c.level.getEntitiesOfClass(LivingEntity.class, c.player.getBoundingBox().inflate(12))) {
                if (!(animal instanceof Cow || animal instanceof Pig)) continue;
                if (animal.isAlive() && animal.getHealth() < animal.getMaxHealth()) {
                    wounded.putIfAbsent(animal, animal.position());
                }
                var start = wounded.get(animal);
                if (start != null && animal.isDeadOrDying() && start.distanceTo(animal.position()) > .3) {
                    LoggerFactory.getLogger(FoodAcquisitionGameTest.class).info(
                            "MOVING_HUNT_PASS weapon={} entity={} displacement={}",
                            weapon, animal.getId(), start.distanceTo(animal.position()));
                    return true;
                }
            }
            return false;
        }, 800);
    }

    private static void spawnPastureAnimals(net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext world,
                                            int x, int y, int z) {
        // Keep enough animals for reserve replenishment even with minimum meat drops.
        for (int dx : new int[]{-8, -6, -4, 4, 6, 8}) {
            world.getServer().runCommand("summon minecraft:cow " + (x + dx) + " " + y + " " + (z + 7)
                    + " {Age:0,PersistenceRequired:1b,Tags:[\"mcaicore_food_mob\"]}");
        }
        world.getServer().runCommand("summon minecraft:cow " + (x + 5) + " " + y + " " + (z + 2)
                + " {Age:0,PersistenceRequired:1b,Tags:[\"mcaicore_food_mob\"]}");
        world.getServer().runCommand("summon minecraft:cow " + (x - 5) + " " + y + " " + (z + 3)
                + " {Age:0,PersistenceRequired:1b,Tags:[\"mcaicore_food_mob\"]}");
        world.getServer().runCommand("summon minecraft:pig " + (x + 3) + " " + y + " " + (z - 5)
                + " {Age:0,PersistenceRequired:1b,Tags:[\"mcaicore_food_mob\"]}");
        world.getServer().runCommand("summon minecraft:pig " + (x - 4) + " " + y + " " + (z - 4)
                + " {Age:0,PersistenceRequired:1b,Tags:[\"mcaicore_food_mob\"]}");
        world.getServer().runCommand("summon minecraft:sheep " + (x + 7) + " " + y + " " + (z - 2)
                + " {Age:0,PersistenceRequired:1b,Tags:[\"mcaicore_food_mob\"]}");
    }

    private static java.util.List<FoodPolicy.FoodCandidate> collectFoodCandidatesOnClient(
            net.minecraft.client.Minecraft client) {
        var inv = client.player.getInventory();
        var list = new java.util.ArrayList<FoodPolicy.FoodCandidate>();
        for (int slot = 0; slot < 36; slot++) {
            var stack = inv.getItem(slot);
            if (stack.isEmpty()) continue;
            var food = stack.get(net.minecraft.core.component.DataComponents.FOOD);
            if (food == null) continue;
            String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            list.add(new FoodPolicy.FoodCandidate(slot, slot < 9, id, food.nutrition(), food.saturation(),
                    false, stack.getCount()));
        }
        return list;
    }
}
