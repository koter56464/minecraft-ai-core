package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import java.util.Objects;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.block.Blocks;

/** Keep HOME fixed across commands, screen input, long teleports and hunger. */
public final class HomeBoundaryGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            var home = new BlockPos(8, 100, 8);
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill 2 99 2 16 99 14 stone");
            server.runCommand("tp @p 8.5 100 8.5");
            server.runCommand("item replace entity @p hotbar.0 with diamond_pickaxe");
            ctx.waitFor(c -> home.equals(c.player.blockPosition()) && c.player.onGround(), 160);
            ctx.waitTicks(24);
            ctx.getInput().pressKey(InputConstants.KEY_F7);
            ctx.waitFor(c -> home.equals(core.recordedMissionHome()), 30);
            for (int distance : new int[]{95,96,97,200}) {
                int x = distance + 8;
                int ore = distance < 97 ? 106 : x + 2;
                server.runCommand("forceload add " + (x-6) + " 2 " + (x+8) + " 14");
                ctx.waitTicks(10);
                server.runCommand("fill " + (x-6) + " 99 2 " + (x+8) + " 99 14 stone");
                server.runCommand("setblock " + ore + " 100 8 coal_ore");
                server.runCommand("tp @p " + x + ".5 100 8.5");
                ctx.waitFor(c -> c.player.onGround() && c.player.getBlockY()==100
                        && c.level.getBlockState(new BlockPos(ore,100,8)).is(Blocks.COAL_ORE), 160);
                ctx.waitTicks(24);
                if (distance==95) {
                    ctx.getInput().pressKey(o -> o.keyInventory);
                    ctx.waitFor(c -> c.gui.screen() instanceof InventoryScreen, 20);
                    ctx.getInput().pressKey(InputConstants.KEY_F7);
                    ctx.waitTicks(3);
                    ctx.getInput().pressKey(InputConstants.KEY_ESCAPE);
                    ctx.waitTicks(5);
                }
                var prev = ctx.computeOnClient(c -> core.taskSnapshot().lastTaskId());
                GameplayTestSupport.command(ctx, "mcaicore goal coal 1 12");
                ctx.waitFor(c -> !Objects.equals(prev, core.taskSnapshot().lastTaskId()), 120);
                ctx.runOnClient(c -> {
                    var snap = core.taskSnapshot();
                    var state = core.universalGoal().state();
                    String reason = distance > 96 ? "PLAYER_OUTSIDE_HOME_RADIUS" : "PICKUP_OUTSIDE_HOME_RADIUS";
                    if (!home.equals(core.recordedMissionHome()) || !reason.equals(state.reason()) || state.phase()!=Phase.FAILED
                            || snap.baritone().issued() || snap.baritone().pathing() || c.gameMode.isDestroying()
                            || c.player.getBlockX()!=x) throw new AssertionError(state+" "+snap);
                });
                if (!server.computeOnServer(s -> s.overworld().getBlockState(new BlockPos(ore,100,8)).is(Blocks.COAL_ORE)))
                    throw new AssertionError("Ore changed at " + ore);
                System.out.println("P02_BOUND_PASS distance="+distance+" x="+x+" ore="+ore);
                server.runCommand("setblock " + ore + " 100 8 air");
            }
            ctx.waitTicks(24);
            var oldId = ctx.computeOnClient(c -> core.taskSnapshot().lastTaskId());
            ctx.getInput().pressKey(InputConstants.KEY_F6);
            ctx.waitFor(c -> !Objects.equals(oldId, core.taskSnapshot().lastTaskId()), 60);
            ctx.runOnClient(c -> {
                var snap = core.taskSnapshot();
                if (!"PLAYER_OUTSIDE_HOME_RADIUS".equals(snap.lastTaskReason()) || snap.baritone().issued()
                        || !c.level.getBlockState(c.player.blockPosition().below()).is(Blocks.STONE))
                    throw new AssertionError(snap);
            });
            System.out.println("P02_C3_BOUND_PASS");
            ctx.waitTicks(24);
            server.runCommand("summon cow 212.5 100 8.5 {NoAI:1b,PersistenceRequired:1b}");
            server.runOnServer(s -> {
                var food=s.getPlayerList().getPlayers().getFirst().getFoodData();
                food.setSaturation(0);
                food.setFoodLevel(8);
            });
            ctx.waitFor(c -> core.foodSurvival().active(), 100);
            ctx.waitFor(c -> !core.foodSurvival().active(), 2);
            ctx.waitTicks(30);
            ctx.runOnClient(c -> {
                var snap=core.taskSnapshot();
                if (!"PLAYER_OUTSIDE_HOME_RADIUS".equals(snap.lastTaskReason()) || core.foodSurvival().active()
                        || snap.baritone().issued() || c.player.getBlockX()!=208) throw new AssertionError(snap);
            });
            System.out.println("P02_FOOD_BOUND_PASS");
        }
    }
}
