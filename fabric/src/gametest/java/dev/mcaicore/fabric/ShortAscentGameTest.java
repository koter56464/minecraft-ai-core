package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** A sealed two-block pit after an inventory goal. No direct walk or one-block jump exists. */
public final class ShortAscentGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        var home = new BlockPos(0,100,0);
        var pit = home.east(8).below(2);
        try (var world = ctx.worldBuilder().create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("fill -6 96 -6 14 99 6 stone");
            server.runCommand("fill -6 100 -6 14 106 6 air");
            GameplayTestSupport.recordMiningHome(ctx, world, core, Blocks.STONE);
            server.runCommand("fill 8 98 0 8 99 0 air");
            server.runCommand("tp @p 8.5 98 0.5");
            server.runCommand("give @p oak_log 1");
            ctx.waitFor(c -> c.player.onGround() && pit.equals(c.player.blockPosition())
                    && c.player.getInventory().countItem(Items.OAK_LOG) == 1, 100);
            ctx.waitTicks(10);
            GameplayTestSupport.command(ctx, "mcaicore goal oak_planks 4 16");
            ctx.waitFor(c -> core.universalGoal().active(), 60);
            ctx.waitFor(c -> !core.universalGoal().active(), 600);
            ctx.waitTicks(20);
            if (!ctx.computeOnClient(c -> home.equals(core.recordedMissionHome())
                    && core.universalGoal().state().phase() == Phase.SUCCEEDED && MilestoneSupport.released(core))
                    || !server.computeOnServer(s -> {
                        var p = s.getPlayerList().getPlayers().getFirst();
                        return p.isAlive() && p.onGround() && p.blockPosition().equals(home)
                                && p.getInventory().countItem(Items.OAK_PLANKS) == 4 && p.getHealth() == 20
                                && s.overworld().getBlockState(home.below()).is(Blocks.STONE);
                    })) throw new AssertionError("Short ascent " + core.universalGoal().state());
            System.out.println("SHORT_ASCENT_SERVER_PASS");
        } finally { ctx.restoreDefaultGameOptions(); }
    }
}
