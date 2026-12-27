package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import org.slf4j.LoggerFactory;

/** A suspended ore block beside a two-layer ledge, with a four-block gap to the lower floor. */
public final class DeepPickupReturnGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        var core = GameplayTestSupport.core();
        BlockPos start = new BlockPos(0, 100, 0);
        try (var world = context.worldBuilder().adjustSettings(settings ->
                settings.setDifficulty(Difficulty.PEACEFUL)).create()) {
            GameplayTestSupport.ready(context, world, core);
            var server = world.getServer();
            server.runCommand("fill -6 95 -6 10 95 6 stone");
            server.runCommand("fill -6 98 -6 3 99 6 stone");
            server.runCommand("setblock 4 100 0 iron_ore");
            GameplayTestSupport.recordMiningHome(context, world, core, net.minecraft.world.level.block.Blocks.STONE);
            server.runCommand("item replace entity @p hotbar.1 with minecraft:dirt 2");
            context.waitFor(c -> c.player.getInventory().countItem(Items.DIRT) == 2, 60);
            GameplayTestSupport.command(context, "mcaicore goal raw_iron 1 16");
            context.waitFor(c -> core.universalGoal().owns(core.taskSnapshot()), 80);
            int[] lowest = {start.getY()};
            context.waitFor(c -> {
                lowest[0] = Math.min(lowest[0], c.player.getBlockY());
                return !core.universalGoal().active();
            }, 2000);
            var state = context.computeOnClient(c -> core.universalGoal().state());
            if (state.phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || !"GOAL_REACHED_AT_HOME".equals(state.reason())
                    || !world.getServer().computeOnServer(s -> {
                        var player = s.getPlayerList().getPlayers().getFirst();
                        return start.equals(player.blockPosition()) && player.onGround()
                                && player.getInventory().countItem(Items.RAW_IRON) == 1
                                && s.overworld().getBlockState(new BlockPos(4,100,0)).isAir() && player.getHealth() == 20;
                    })) {
                throw new AssertionError("Deep pickup and return failed " + state);
            }
            LoggerFactory.getLogger(getClass()).info("DEEP_PICKUP_PASSED lowest={} {}", lowest[0], state);
        } finally {
            context.restoreDefaultGameOptions();
        }
    }
}
