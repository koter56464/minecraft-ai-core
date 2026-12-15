package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import org.slf4j.LoggerFactory;

/** A shallow pit provides no placement face on its own level and no previous trail. */
public final class AuditWorksiteGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        var core = GameplayTestSupport.core();
        BlockPos start = new BlockPos(0, 12, 0);
        try (var world = context.worldBuilder().adjustSettings(settings ->
                settings.setDifficulty(Difficulty.PEACEFUL)).create()) {
            GameplayTestSupport.ready(context, world, core);
            world.getServer().runCommand("fill -10 3 -10 15 12 10 minecraft:andesite");
            world.getServer().runCommand("setblock 0 12 0 air");
            world.getServer().runCommand("tp @p 0.5 12 0.5");
            world.getServer().runCommand("gamemode survival @p");
            world.getServer().runCommand("clear @p");
            world.getServer().runCommand("give @p minecraft:stick 2");
            world.getServer().runCommand("give @p minecraft:oak_planks 7");
            context.waitFor(c -> c.player.onGround() && start.equals(c.player.blockPosition())
                    && c.player.getInventory().countItem(Items.OAK_PLANKS) == 7, 120);
            context.runOnClient(c -> core.guiController().resetDefaults());

            GameplayTestSupport.command(context, "mcaicore goal wooden_pickaxe 1 16");
            context.waitFor(c -> core.universalGoal().owns(core.taskSnapshot()), 80);
            context.waitFor(c -> !core.universalGoal().active(), 4000);
            var state = context.computeOnClient(c -> core.universalGoal().state());
            if (state.phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || !"GOAL_REACHED_AT_HOME".equals(state.reason())
                    || !world.getServer().computeOnServer(s -> {
                        var player = s.getPlayerList().getPlayers().getFirst();
                        return start.equals(player.blockPosition()) && player.onGround()
                                && player.getInventory().countItem(Items.WOODEN_PICKAXE) >= 1;
                    })) {
                throw new AssertionError("Worksite search and return failed " + state);
            }
            LoggerFactory.getLogger(getClass()).info("LOCAL_WORKSITE_PASSED {}", state);
        } finally {
            context.restoreDefaultGameOptions();
        }
    }
}
