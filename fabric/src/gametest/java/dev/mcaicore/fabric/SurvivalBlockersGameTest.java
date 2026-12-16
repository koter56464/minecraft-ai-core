package dev.mcaicore.fabric;

import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.inventory.FurnaceMenu;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

public final class SurvivalBlockersGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -10 99 -10 10 99 10 stone");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("fill 2 100 0 2 101 0 oak_log");
            server.runCommand("item replace entity @p hotbar.0 with iron_axe[damage=248]");
            server.runCommand("item replace entity @p hotbar.1 with diamond_axe");
            ctx.waitFor(c -> c.player.onGround() && c.player.getBlockY() == 100
                    && c.player.getInventory().getItem(1).is(Items.DIAMOND_AXE), 100);
            ctx.runOnClient(c -> {
                var axe = c.player.getInventory().getItem(0);
                if (axe.getMaxDamage() - axe.getDamageValue() != 2 || UniversalGoalExecution.canKeepMining(axe))
                    throw new AssertionError("Critical axe accepted");
            });
            GameplayTestSupport.command(ctx, "mcaicore goal oak_log 2 12");
            // The server can merge both drops into one credited stack. There is then
            // no tick with exactly one log and the second break has already happened.
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.OAK_LOG) >= 1, 260);
            int first = ctx.computeOnClient(c -> c.player.tickCount);
            ctx.waitFor(c -> c.gameMode.isDestroying() || c.player.getInventory().countItem(Items.OAK_LOG) == 2, 34);
            int delay = ctx.computeOnClient(c -> c.player.tickCount) - first;
            ctx.waitFor(c -> !core.universalGoal().active(), 400);
            if (core.universalGoal().state().phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || core.taskSnapshot().lastTaskConfirmedDelta() != 2
                    || !server.computeOnServer(s -> {
                        var inv = s.getPlayerList().getPlayers().getFirst().getInventory();
                        return inv.countItem(Items.OAK_LOG) == 2 && inv.getItem(0).getDamageValue() == 248;
                    })) throw new AssertionError("Tool damage or missing verified logs");
            LoggerFactory.getLogger(getClass()).info("CRITICAL_TOOL_AND_PICKUP_PASS nextBreakDelay={}", delay);
            ctx.waitTicks(45);
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with raw_iron 3");
            server.runCommand("item replace entity @p hotbar.1 with coal 2");
            server.runCommand("item replace entity @p hotbar.2 with furnace");
            server.runCommand("item replace entity @p inventory.5 with cooked_beef 8");
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.COOKED_BEEF) == 8, 60);
            GameplayTestSupport.command(ctx, "mcaicore goal iron_ingot 3 12");
            ctx.waitFor(c -> c.player.containerMenu instanceof FurnaceMenu menu && menu.isLit(), 180);
            var station = server.computeOnServer(s -> {
                var placed = BlockPos.betweenClosedStream(new BlockPos(-8, 99, -8), new BlockPos(8, 101, 8))
                        .filter(p -> s.overworld().getBlockState(p).is(Blocks.FURNACE)).map(BlockPos::immutable).toList();
                if (placed.size() != 1) throw new AssertionError("Unexpected furnaces " + placed);
                return placed.getFirst();
            });
            server.runOnServer(s -> {
                var food = s.getPlayerList().getPlayers().getFirst().getFoodData();
                food.setSaturation(0);
                food.setFoodLevel(8);
            });
            ctx.waitFor(c -> c.player.getFoodData().getFoodLevel() == 8, 30);
            ctx.waitTicks(5);
            ctx.runOnClient(c -> LoggerFactory.getLogger(getClass()).info("Furnace interruption menu={} screen={} using={}",
                    c.player.containerMenu, c.gui.screen(), c.player.isUsingItem()));
            ctx.waitFor(c -> c.player.containerMenu == c.player.inventoryMenu
                    && c.player.getFoodData().getFoodLevel() > 12, 100);
            if (!server.computeOnServer(s -> {
                var player = s.getPlayerList().getPlayers().getFirst();
                return player.getInventory().countItem(Items.COOKED_BEEF) == 7
                        && player.getFoodData().getFoodLevel() > 12;
            })) throw new AssertionError("No verified consumption");
            LoggerFactory.getLogger(getClass()).info("FURNACE_GUARD_EAT_PASS");
            ctx.waitFor(c -> !core.universalGoal().suspended() || !core.taskSnapshot().inputReady(), 120);
            if (core.universalGoal().suspended()) {
                throw new AssertionError("Guard left an unowned menu after eating " + ctx.computeOnClient(c -> c.gui.screen()));
            }
            ctx.waitFor(c -> !core.universalGoal().active(), 1000);
            var receipt = ctx.computeOnClient(c -> core.taskSnapshot());
            if (core.universalGoal().state().phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || receipt.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED || receipt.lastTaskConfirmedDelta() != 3
                    || !server.computeOnServer(s -> {
                        var inventory = s.getPlayerList().getPlayers().getFirst().getInventory();
                        return inventory.countItem(Items.IRON_INGOT) == 3 && inventory.countItem(Items.COAL) == 1
                                && inventory.countItem(Items.RAW_IRON) == 0 && s.overworld().getBlockState(station).is(Blocks.FURNACE);
                    })) throw new AssertionError("Interrupted furnace did not finish " + core.universalGoal().state() + " " + receipt);
            LoggerFactory.getLogger(getClass()).info("FURNACE_RESUME_PASS furnace={} ingots=3 coalUsed=1", station);

            // A new mission may reuse the furnace, but has no right to take existing output.
            ctx.waitTicks(32);
            server.runCommand("item replace entity @p hotbar.5 with raw_iron 1");
            String xyz = station.getX() + " " + station.getY() + " " + station.getZ();
            server.runCommand("item replace block " + xyz + " container.2 with iron_ingot 1");
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.RAW_IRON) == 1, 60);
            GameplayTestSupport.command(ctx, "mcaicore goal iron_ingot 4 12");
            ctx.waitFor(c -> "FURNACE_NOT_EMPTY".equals(core.universalGoal().state().reason()), 100);
            if (core.universalGoal().state().phase() != UniversalGoalMission.Phase.FAILED
                    || !server.computeOnServer(s -> {
                        var inventory = s.getPlayerList().getPlayers().getFirst().getInventory();
                        var container = (net.minecraft.world.Container) s.overworld().getBlockEntity(station);
                        return container != null && container.getItem(2).is(Items.IRON_INGOT)
                                && inventory.countItem(Items.IRON_INGOT) == 3 && inventory.countItem(Items.RAW_IRON) == 1;
                    })) throw new AssertionError("Foreign furnace output moved");
            LoggerFactory.getLogger(getClass()).info("FURNACE_REUSE_AND_FOREIGN_REJECTION_PASS furnace={}", station);
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }
}
