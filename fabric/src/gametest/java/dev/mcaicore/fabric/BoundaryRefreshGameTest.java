package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import org.slf4j.LoggerFactory;

/** A rejected candidate from a previous scan must not terminate a new scan. */
public final class BoundaryRefreshGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        var core = GameplayTestSupport.core();
        BlockPos start = new BlockPos(0, 100, 0);
        try (var world = context.worldBuilder().adjustSettings(settings ->
                settings.setDifficulty(Difficulty.PEACEFUL)).create()) {
            GameplayTestSupport.ready(context, world, core);
            world.getServer().runCommand("fill -6 99 -28 107 99 28 minecraft:dirt");
            world.getServer().runCommand("setblock 72 100 0 stone");
            GameplayTestSupport.recordMiningHome(context, world, core, net.minecraft.world.level.block.Blocks.DIRT);
            world.getServer().runCommand("setblock 99 100 0 stone");
            world.getServer().runCommand("tp @p 60.5 100 0.5");
            context.waitFor(c -> c.player.onGround() && c.player.getBlockX() == 60
                    && c.level.getBlockState(new BlockPos(99,100,0)).is(net.minecraft.world.level.block.Blocks.STONE), 160);
            context.waitTicks(24);
            GameplayTestSupport.command(context, "mcaicore goal cobblestone 2 48");
            context.waitFor(c -> core.universalGoal().owns(core.taskSnapshot())
                    && core.taskSnapshot().baritone().issued(), 160);
            // The outside decoy vanishes as the first approach starts.
            world.getServer().runCommand("setblock 99 100 0 air");
            context.waitFor(c -> !core.universalGoal().active()
                    || c.player.getInventory().countItem(Items.COBBLESTONE) == 1, 600);
            context.waitFor(c -> !core.universalGoal().active() || (core.taskSnapshot().baritone().issued()
                    && c.player.blockPosition().distSqr(new BlockPos(72, 100, 0)) > 49), 400);
            context.runOnClient(c -> {
                if (!core.universalGoal().active() || c.player.getInventory().countItem(Items.COBBLESTONE) != 1)
                    throw new AssertionError("Stale boundary after first credit " + core.universalGoal().state());
            });
            world.getServer().runCommand("setblock 66 100 1 stone");
            context.waitFor(c -> !core.universalGoal().active(), 4000);
            var state = context.computeOnClient(c -> core.universalGoal().state());
            if (state.phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || !"GOAL_REACHED_AT_HOME".equals(state.reason())
                    || !world.getServer().computeOnServer(s -> {
                        var player = s.getPlayerList().getPlayers().getFirst();
                        return start.equals(player.blockPosition()) && player.onGround()
                                && player.getInventory().countItem(Items.COBBLESTONE) == 2
                                && s.overworld().getBlockState(new BlockPos(99,100,0)).isAir();
                    })) {
                throw new AssertionError("Missing second credit or HOME " + state);
            }
            LoggerFactory.getLogger(getClass()).info("BOUNDARY_REFRESH_PASSED {}", state);
        } finally {
            context.restoreDefaultGameOptions();
        }
    }
}
