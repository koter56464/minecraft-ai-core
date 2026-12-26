package dev.mcaicore.fabric;

import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** Opt-in reproduction of a one-cell landing at the start of an ore descent. */
public final class ExcavationStepGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        var home = new BlockPos(0, 100, 0);
        var start = home.south(3);
        var step = start.south().below();
        var ore = step.west().below(4);
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("fill -6 92 -6 6 95 8 stone");
            server.runCommand("fill -6 96 -6 6 99 3 stone");
            server.runCommand("fill -6 96 4 0 98 4 stone");
            server.runCommand("fill -6 96 5 -1 98 6 stone");
            server.runCommand("setblock -1 95 4 iron_ore");
            GameplayTestSupport.recordMiningHome(ctx, world, core, Blocks.STONE);
            server.runCommand("item replace entity @p hotbar.1 with cooked_beef 8");
            server.runCommand("tp @p 0.63 100 3.506 -156 35");
            ctx.waitFor(c -> c.player.onGround() && start.equals(c.player.blockPosition())
                    && c.player.getInventory().countItem(Items.COOKED_BEEF) == 8, 120);
            ctx.waitTicks(8);
            try (var video = new TrialVideo("excavation")) {
                GameplayTestSupport.command(ctx, "mcaicore goal raw_iron 1 16");
                ctx.waitFor(c -> core.universalGoal().active()
                        || core.universalGoal().state().phase() == UniversalGoalMission.Phase.FAILED, 100);
                long begin = ctx.computeOnClient(c -> core.taskSnapshot().activeWorldTick());
                BlockPos[] firstFooting = {null};
                ctx.waitFor(c -> {
                    long elapsed = core.taskSnapshot().activeWorldTick() - begin;
                    video.sample(c, elapsed);
                    if (firstFooting[0] == null && c.player.onGround() && c.player.getY() < start.getY())
                        firstFooting[0] = c.player.blockPosition().immutable();
                    return !core.universalGoal().active();
                }, 1200);
                var result = ctx.computeOnClient(c -> core.universalGoal().state());
                var snap = ctx.computeOnClient(c -> core.taskSnapshot());
                boolean delivery = server.computeOnServer(s -> {
                    var player = s.getPlayerList().getPlayers().getFirst();
                    return player.getHealth() == 20 && player.onGround() && home.equals(player.blockPosition())
                            && player.getInventory().countItem(Items.RAW_IRON) == 1
                            && s.overworld().getBlockState(ore).isAir();
                });
                System.out.println("EXCAVATION_STEP_RESULT footing=" + firstFooting[0]
                        + " delivered=" + delivery + " state=" + result);
                if (!step.equals(firstFooting[0]) || !delivery
                        || snap.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED
                        || result.phase() != UniversalGoalMission.Phase.SUCCEEDED)
                    throw new AssertionError("Excavation step or delivery failed");
            }
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }
}
