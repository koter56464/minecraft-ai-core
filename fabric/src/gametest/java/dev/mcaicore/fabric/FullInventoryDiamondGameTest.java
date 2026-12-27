package dev.mcaicore.fabric;

import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

public final class FullInventoryDiamondGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        var ore = new BlockPos(2, 100, 0);
        var home = new BlockPos(0, 100, 0);
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.PEACEFUL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("fill -10 99 -10 10 99 10 stone");
            server.runCommand("setblock 2 100 0 diamond_ore");
            GameplayTestSupport.recordMiningHome(ctx, world, core, Blocks.STONE);
            server.runCommand("item replace entity @p hotbar.0 with iron_pickaxe");
            server.runCommand("give @p gold_ingot 2240");
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.GOLD_INGOT) == 2240
                    && c.player.getInventory().getFreeSlot() < 0, 100);
            GameplayTestSupport.command(ctx, "mcaicore goal diamond 1 16");
            ctx.waitTicks(8);
            ctx.waitFor(c -> !core.universalGoal().active(), 120);
            if (!"INVENTORY_FULL".equals(core.universalGoal().state().reason())
                    || !server.computeOnServer(s -> {
                        var inv = s.getPlayerList().getPlayers().getFirst().getInventory();
                        return s.overworld().getBlockState(ore).is(Blocks.DIAMOND_ORE)
                                && inv.getItem(0).getDamageValue() == 0 && inv.countItem(Items.DIAMOND) == 0
                                && inv.countItem(Items.GOLD_INGOT) == 2240;
                    })) throw new AssertionError("Unsafe full inventory refusal " + core.universalGoal().state());
            System.out.println("FULL_INVENTORY_PROTECTED_PASS");
            ctx.waitTicks(45);
            server.runCommand("clear @p gold_ingot");
            server.runCommand("give @p dirt 2240");
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.DIRT) == 2240
                    && c.player.getInventory().getFreeSlot() < 0, 100);
            GameplayTestSupport.command(ctx, "mcaicore goal diamond 1 16");
            ctx.waitTicks(8);
            ctx.waitFor(c -> !core.universalGoal().active(), 500);
            ctx.waitTicks(45);
            var state = ctx.computeOnClient(c -> core.universalGoal().state());
            if (state.phase() != Phase.SUCCEEDED || !"GOAL_REACHED_AT_HOME".equals(state.reason())
                    || core.taskSnapshot().lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED
                    || !Integer.valueOf(1).equals(core.taskSnapshot().lastTaskConfirmedDelta())
                    || !server.computeOnServer(s -> {
                        var p = s.getPlayerList().getPlayers().getFirst();
                        var inv = p.getInventory();
                        return p.onGround() && home.equals(p.blockPosition()) && p.isAlive()
                                && s.overworld().getBlockState(ore).isAir() && inv.countItem(Items.DIAMOND) == 1
                                && inv.countItem(Items.DIRT) == 2176 && inv.countItem(Items.IRON_PICKAXE) == 1
                                && inv.getItem(0).is(Items.IRON_PICKAXE) && inv.getItem(0).getDamageValue() == 1;
                    })) throw new AssertionError("Unverified full inventory acquisition " + state);
            System.out.println("FULL_INVENTORY_DIAMOND_PASS");
        } finally { ctx.restoreDefaultGameOptions(); }
    }
}
