package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.Difficulty;
import net.minecraft.world.inventory.FurnaceMenu;
import net.minecraft.world.item.Items;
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
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.OAK_LOG) == 1, 260);
            int first = ctx.computeOnClient(c -> c.player.tickCount);
            ctx.waitFor(c -> c.gameMode.isDestroying() || c.player.getInventory().countItem(Items.OAK_LOG) == 2, 34);
            int delay = ctx.computeOnClient(c -> c.player.tickCount) - first;
            ctx.waitFor(c -> !core.universalGoal().active(), 400);
            if (core.universalGoal().state().phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || !server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst()
                    .getInventory().getItem(0).getDamageValue() == 248)) throw new AssertionError("Tool loop or damage");
            LoggerFactory.getLogger(getClass()).info("CRITICAL_TOOL_AND_PICKUP_PASS nextBreakDelay={}", delay);
            ctx.waitTicks(45);
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with raw_iron 3");
            server.runCommand("item replace entity @p hotbar.1 with oak_planks 3");
            server.runCommand("item replace entity @p hotbar.2 with furnace");
            server.runCommand("item replace entity @p inventory.5 with cooked_beef 8");
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.COOKED_BEEF) == 8, 60);
            GameplayTestSupport.command(ctx, "mcaicore goal iron_ingot 3 12");
            ctx.waitFor(c -> c.player.containerMenu instanceof FurnaceMenu menu && menu.isLit(), 180);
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
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }
}
