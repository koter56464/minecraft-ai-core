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
import org.slf4j.LoggerFactory;

/** Stone is visible under an overhang across a deep gap. Only the farther outcrop has pickup room. */
public final class QuarryContactGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        var home = new BlockPos(0, 100, 0);
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -18 99 -3 2 99 3 andesite");
            server.runCommand("fill 3 93 -3 7 93 3 andesite");
            server.runCommand("fill 4 99 -1 4 101 1 andesite");
            server.runCommand("fill 4 100 -1 4 100 1 stone");
            server.runCommand("fill -12 100 -1 -12 100 1 stone");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with wooden_pickaxe");
            ctx.waitFor(c -> c.player.onGround() && home.equals(c.player.blockPosition())
                    && c.player.getMainHandItem().is(Items.WOODEN_PICKAXE)
                    && c.level.getBlockState(home.east(4)).is(Blocks.STONE)
                    && c.level.getBlockState(home.west(12)).is(Blocks.STONE), 160);
            GameplayTestSupport.command(ctx, "mcaicore goal cobblestone 3 24");
            ctx.waitFor(c -> core.universalGoal().active() && home.equals(core.recordedMissionHome()), 100);
            ctx.waitFor(c -> {
                if (c.player.getY() < 100 || !home.equals(core.recordedMissionHome()))
                    throw new AssertionError("Unsafe drop or changed HOME");
                return !core.universalGoal().active();
            }, 620);
            var state = ctx.computeOnClient(c -> core.universalGoal().state());
            var snap = ctx.computeOnClient(c -> core.taskSnapshot());
            server.runOnServer(s -> {
                var player = s.getPlayerList().getPlayers().getFirst();
                int intact = 0, harvested = 0;
                for (int z = -1; z <= 1; z++) {
                    if (s.overworld().getBlockState(new BlockPos(4, 100, z)).is(Blocks.STONE)) intact++;
                    if (s.overworld().getBlockState(new BlockPos(-12, 100, z)).isAir()) harvested++;
                }
                int count = player.getInventory().countItem(Items.COBBLESTONE);
                LoggerFactory.getLogger(getClass()).info("QUARRY_SERVER intact={} harvested={} count={} home={}",
                        intact, harvested, count, home.equals(player.blockPosition()));
                if (intact != 3 || harvested != 3 || count != 3
                        || !home.equals(player.blockPosition()) || !player.onGround())
                    throw new AssertionError("Uncollectable cuts or wrong quota at HOME");
            });
            if (state.phase() != Phase.SUCCEEDED || !"GOAL_REACHED_AT_HOME".equals(state.reason())
                    || snap.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED
                    || !Integer.valueOf(3).equals(snap.lastTaskConfirmedDelta())
                    || snap.owner() != ControlOwner.NONE || snap.activeTaskId() != null
                    || snap.baritone().issued() || snap.baritone().pathing())
                throw new AssertionError("Quarry task mismatch " + state);
            LoggerFactory.getLogger(getClass()).info("QUARRY_CONTACT_PASS");
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }
}
