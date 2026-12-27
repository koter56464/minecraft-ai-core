package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager.HumanHold;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.inventory.FurnaceMenu;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

/** Vanilla furnace, tool handoff, deep ore navigation and in-menu emergency stop. */
public final class DiamondPickaxeFurnaceGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        var core = GameplayTestSupport.core();
        try (var world = context.worldBuilder().create()) {
            var spawn = GameplayTestSupport.ready(context, world, core);
            var home = spawn.above(10);
            var interruptionPad = home.offset(-24, 0, 0);
            world.getServer().runCommand("item replace entity @p hotbar.0 with minecraft:raw_iron 3");
            world.getServer().runCommand("item replace entity @p hotbar.1 with minecraft:oak_planks 3");
            world.getServer().runCommand("item replace entity @p hotbar.2 with minecraft:furnace");
            world.getServer().runCommand("item replace entity @p hotbar.3 with minecraft:stick 4");
            world.getServer().runOnServer(server -> {
                var level = server.overworld();
                for (int x = -4; x <= 1; x++) {
                    for (int z = -3; z <= 3; z++) level.setBlockAndUpdate(home.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                }
                for (int x = -3; x <= 3; x++) {
                    for (int z = -3; z <= 3; z++) {
                        level.setBlockAndUpdate(interruptionPad.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                    }
                }
                level.setBlockAndUpdate(home.offset(-2, 0, 0), Blocks.CRAFTING_TABLE.defaultBlockState());
                for (int x = 1; x <= 14; x++) {
                    int floor = Math.min(7, x / 2);
                    for (int z = -1; z <= 1; z++) level.setBlockAndUpdate(home.offset(x, -floor - 1, z), Blocks.STONE.defaultBlockState());
                }
                for (int x = 12; x <= 14; x++) {
                    level.setBlockAndUpdate(home.offset(x, -6, -1), Blocks.DIAMOND_ORE.defaultBlockState());
                    level.setBlockAndUpdate(home.offset(x, -7, -1), Blocks.STONE.defaultBlockState());
                }
            });
            world.getServer().runCommand("tp @p " + (home.getX() + 0.5) + " " + home.getY() + " " + (home.getZ() + 0.5));
            context.waitFor(c -> c.player.getInventory().countItem(Items.RAW_IRON) == 3
                    && c.player.blockPosition().equals(home) && c.player.onGround(), 80);
            GameplayTestSupport.command(context, "mcaicore goal diamond_pickaxe 1 32");
            context.waitFor(c -> core.universalGoal().active(), 80);
            context.waitFor(c -> !core.universalGoal().active(), 2400);
            var state = context.computeOnClient(c -> core.universalGoal().state());
            if (state.phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || !world.getServer().computeOnServer(s -> s.getPlayerList().getPlayers().getFirst()
                            .getInventory().countItem(Items.DIAMOND_PICKAXE) == 1)) {
                throw new AssertionError("Vanilla furnace to diamond chain failed " + state);
            }
            LoggerFactory.getLogger(getClass()).info("DIAMOND_FURNACE_CHAIN_PASSED {}", state);

            context.waitTicks(CoreEngine.SETTLE_TICKS + 4);
            world.getServer().runCommand("item replace entity @p hotbar.0 with minecraft:raw_iron 3");
            world.getServer().runCommand("item replace entity @p hotbar.1 with minecraft:oak_planks 3");
            world.getServer().runCommand("item replace entity @p hotbar.2 with minecraft:furnace");
            world.getServer().runCommand("tp @p " + (interruptionPad.getX() + 0.5) + " "
                    + interruptionPad.getY() + " " + (interruptionPad.getZ() + 0.5));
            context.waitFor(c -> c.player.getInventory().countItem(Items.RAW_IRON) == 3
                    && c.player.blockPosition().equals(interruptionPad) && c.player.onGround(), 80);
            GameplayTestSupport.command(context, "mcaicore goal iron_ingot 3 12");
            context.waitFor(c -> c.player.containerMenu instanceof FurnaceMenu furnace && furnace.isLit(), 140);
            context.getInput().pressKey(InputConstants.KEY_F8);
            context.waitFor(c -> core.taskSnapshot().hold() == HumanHold.EMERGENCY_STOP
                    && !core.universalGoal().active() && c.player.containerMenu == c.player.inventoryMenu, 40);
            context.getInput().pressKey(InputConstants.KEY_F9);
            context.waitFor(c -> core.taskSnapshot().hold() == HumanHold.NONE, 40);
            context.waitTicks(12);
            context.runOnClient(c -> {
                if (core.universalGoal().active() || c.player.containerMenu != c.player.inventoryMenu) {
                    throw new AssertionError("F9 restarted furnace execution");
                }
            });
            LoggerFactory.getLogger(getClass()).info("DIAMOND_FURNACE_F8_F9_PASSED");
        } finally {
            context.restoreDefaultGameOptions();
        }
    }
}
