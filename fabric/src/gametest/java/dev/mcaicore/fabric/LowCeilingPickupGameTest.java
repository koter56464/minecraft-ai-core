package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import org.slf4j.LoggerFactory;

/** A settled ore drop in a one-high recess needs a legal opening, not another ore. */
public final class LowCeilingPickupGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        var core = GameplayTestSupport.core();
        BlockPos start = new BlockPos(0, 100, 0);
        try (var world = context.worldBuilder().adjustSettings(settings ->
                settings.setDifficulty(Difficulty.PEACEFUL)).create()) {
            GameplayTestSupport.ready(context, world, core);
            var server = world.getServer();
            server.runCommand("fill -6 99 -6 10 99 6 stone");
            server.runCommand("fill 2 101 -3 8 101 3 stone");
            server.runCommand("fill 3 100 -1 6 100 -1 stone");
            server.runCommand("fill 3 100 1 6 100 1 stone");
            server.runCommand("setblock 5 100 0 stone");
            server.runCommand("setblock 4 100 0 iron_ore");
            GameplayTestSupport.recordMiningHome(context, world, core, net.minecraft.world.level.block.Blocks.STONE);
            GameplayTestSupport.command(context, "mcaicore goal raw_iron 1 16");
            context.waitFor(c -> core.universalGoal().owns(core.taskSnapshot()), 80);
            context.waitFor(c -> !core.universalGoal().active(), 4000);
            var state = context.computeOnClient(c -> core.universalGoal().state());
            if (state.phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || !"GOAL_REACHED_AT_HOME".equals(state.reason())
                    || !world.getServer().computeOnServer(s -> {
                        var player = s.getPlayerList().getPlayers().getFirst();
                        return start.equals(player.blockPosition()) && player.onGround()
                                && player.getInventory().countItem(Items.RAW_IRON) == 1
                                && s.overworld().getBlockState(new BlockPos(4,100,0)).isAir() && player.getHealth() == 20;
                    })) {
                throw new AssertionError("Low ceiling pickup and return failed " + state);
            }
            LoggerFactory.getLogger(getClass()).info("LOW_CEILING_PASSED {}", state);
        } finally {
            context.restoreDefaultGameOptions();
        }
    }
}
