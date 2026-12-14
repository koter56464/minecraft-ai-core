package dev.mcaicore.fabric;

import dev.mcaicore.ControlOwner;
import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

public final class ToolLossRecoveryGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        try {
            exercise(ctx);
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }

    private static void exercise(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        var home = new BlockPos(0, 100, 0);
        var ore = home.east(13);
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -10 99 -6 16 99 6 stone");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("setblock 13 100 0 iron_ore");
            server.runCommand("item replace entity @p hotbar.0 with iron_pickaxe");
            server.runCommand("setblock 0 100 3 crafting_table");
            server.runCommand("give @p cobblestone 3");
            server.runCommand("give @p stick 2");
            ctx.waitFor(c -> c.player.onGround() && home.equals(c.player.blockPosition())
                    && c.level.getBlockState(ore).is(Blocks.IRON_ORE)
                    && c.player.getInventory().getItem(0).is(Items.IRON_PICKAXE),120);
            ctx.waitTicks(22);
            GameplayTestSupport.command(ctx, "mcaicore goal raw_iron 1 24");
            ctx.waitFor(c -> core.universalGoal().active() && core.taskSnapshot().baritone().issued(),120);
            server.runCommand("clear @p iron_pickaxe");
            ctx.waitFor(c -> !core.universalGoal().active(), 1000);
            var snap = ctx.computeOnClient(c -> core.taskSnapshot());
            var state = ctx.computeOnClient(c -> core.universalGoal().state());
            if (state.phase() != Phase.SUCCEEDED || snap.owner() != ControlOwner.NONE
                    || snap.baritone().issued() || snap.baritone().pathing()
                    || snap.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED || snap.lastTaskConfirmedDelta() != 1
                    || !server.computeOnServer(s -> {
                        var p = s.getPlayerList().getPlayers().getFirst();
                        return p.onGround() && p.blockPosition().equals(home) && p.getInventory().countItem(Items.RAW_IRON) == 1
                                && p.getInventory().countItem(Items.STONE_PICKAXE) == 1
                                && p.getInventory().countItem(Items.IRON_PICKAXE) == 0;
                    })) throw new AssertionError("Tool loss " + state + " " + snap);
        }
    }
}
