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

/** Multiple adjacent targets feed the same unsafe pit. A spare is reachable on the upper floor. */
public final class PickupReplacementGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        try {
            exercise(ctx, false);
            exercise(ctx, true);
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }

    private void exercise(ClientGameTestContext ctx, boolean batch) {
        var core = GameplayTestSupport.core();
        var ore = batch ? Blocks.COAL_ORE : Blocks.DIAMOND_ORE;
        int quota = batch ? 3 : 1;
        var spawn = new BlockPos(1, 100, 0);
        // Spawn is too close to the pit. The first safe HOME is one block west.
        var home = spawn.west();
        var spare = new BlockPos(-18, 100, 0);
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -22 99 -3 2 99 3 stone");
            server.runCommand("fill 3 95 -4 10 95 4 stone");
            server.runCommand("fill 4 99 -1 4 99 1 " + (batch ? "coal_ore" : "diamond_ore"));
            server.runCommand(batch ? "fill -18 100 -1 -18 100 1 coal_ore" : "setblock -18 100 0 diamond_ore");
            server.runCommand("tp @p 1.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_pickaxe");
            ctx.waitFor(c -> c.player.onGround() && spawn.equals(c.player.blockPosition())
                    && c.player.getMainHandItem().is(Items.DIAMOND_PICKAXE)
                    && c.level.getBlockState(spare).is(ore), 160);
            GameplayTestSupport.command(ctx, batch ? "mcaicore goal coal 3 32" : "mcaicore goal diamond 1 32");
            ctx.waitFor(c -> core.universalGoal().active() && home.equals(core.recordedMissionHome()), 100);
            ctx.waitFor(c -> {
                if (!home.equals(core.recordedMissionHome())) throw new AssertionError("HOME changed");
                if (c.player.getY() < 100) throw new AssertionError("Unsafe pit descent");
                return !core.universalGoal().active();
            }, 600);
            var state = ctx.computeOnClient(c -> core.universalGoal().state());
            var snap = ctx.computeOnClient(c -> core.taskSnapshot());
            server.runOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                int lost = 0;
                for (int z = -1; z <= 1; z++) {
                    if (s.overworld().getBlockState(new BlockPos(4, 99, z)).isAir()) lost++;
                }
                int paid = p.getInventory().countItem(batch ? Items.COAL : Items.DIAMOND);
                boolean collectedSpare = s.overworld().getBlockState(spare).isAir()
                        && (!batch || (s.overworld().getBlockState(spare.north()).isAir()
                        && s.overworld().getBlockState(spare.south()).isAir()));
                LoggerFactory.getLogger(getClass()).info("REPLACEMENT_SERVER batch={} pitBreaks={} spare={} paid={} pos={}",
                        batch, lost, collectedSpare, paid, p.blockPosition());
                if (lost != quota || paid != quota || !collectedSpare || !p.onGround() || !home.equals(p.blockPosition()))
                    throw new AssertionError("Unsafe pit breaks=" + lost + " spare=" + collectedSpare + " paid=" + paid);
            });
            if (state.phase() != Phase.SUCCEEDED || !"GOAL_REACHED_AT_HOME".equals(state.reason())
                    || snap.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED
                    || !Integer.valueOf(quota).equals(snap.lastTaskConfirmedDelta())
                    || snap.owner() != ControlOwner.NONE || snap.activeTaskId() != null
                    || snap.baritone().issued() || snap.baritone().pathing()) {
                throw new AssertionError("Spare pickup not reconciled " + state);
            }
            LoggerFactory.getLogger(getClass()).info("PICKUP_REPLACEMENT_PASS batch={}", batch);
        }
    }
}
