package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import org.slf4j.LoggerFactory;

/** An exposed out-of-bounds decoy must not mask a valid in-bounds excavation. */
public final class MixedBoundaryGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        var core = GameplayTestSupport.core();
        BlockPos start = new BlockPos(0, 100, 0);
        try (var world = context.worldBuilder().adjustSettings(settings ->
                settings.setDifficulty(Difficulty.PEACEFUL)).create()) {
            GameplayTestSupport.ready(context, world, core);
            world.getServer().runCommand("fill -5 94 -9 107 99 9 minecraft:stone");
            world.getServer().runCommand("fill 80 96 2 82 96 2 minecraft:iron_ore");
            world.getServer().runCommand("tp @p 0.5 100 0.5");
            world.getServer().runCommand("gamemode survival @p");
            world.getServer().runCommand("clear @p");
            world.getServer().runCommand("item replace entity @p hotbar.0 with minecraft:stone_pickaxe");
            context.runOnClient(c -> core.guiController().resetDefaults());
            // A teleport can briefly inherit the grounded flag of the old
            // position. Require the floor packet and both sides of the move.
            context.waitFor(c -> c.player.onGround() && start.equals(c.player.blockPosition())
                    && c.level.getBlockState(start.below()).is(net.minecraft.world.level.block.Blocks.STONE)
                    && c.player.getInventory().countItem(Items.STONE_PICKAXE) == 1, 120);
            int remaining = 120;
            while (!world.getServer().computeOnServer(s -> {
                var player = s.getPlayerList().getPlayers().getFirst();
                return player.onGround() && start.equals(player.blockPosition());
            })) {
                if (--remaining == 0) throw new AssertionError("Server has not settled at fixture HOME");
                context.waitTicks(1);
            }
            context.waitTicks(1);
            context.waitFor(c -> c.player.onGround() && start.equals(c.player.blockPosition()), 40);
            context.getInput().pressKey(com.mojang.blaze3d.platform.InputConstants.KEY_F7);
            context.waitFor(c -> start.equals(core.recordedMissionHome()), 40);
            world.getServer().runCommand("setblock 98 100 0 iron_ore");
            world.getServer().runCommand("tp @p 86.5 100 0.5");
            context.waitFor(c -> c.player.onGround() && c.player.getBlockX() == 86
                    && c.level.getBlockState(new BlockPos(98,100,0)).is(net.minecraft.world.level.block.Blocks.IRON_ORE), 160);
            context.waitTicks(24);
            GameplayTestSupport.command(context, "mcaicore goal raw_iron 3 16");
            context.waitFor(c -> core.universalGoal().owns(core.taskSnapshot()), 80);
            context.waitFor(c -> !core.universalGoal().active(), 4000);
            var state = context.computeOnClient(c -> core.universalGoal().state());
            if (state.phase() != UniversalGoalMission.Phase.SUCCEEDED
                    || !"GOAL_REACHED_AT_HOME".equals(state.reason())
                    || !world.getServer().computeOnServer(s -> {
                        var player = s.getPlayerList().getPlayers().getFirst();
                        return start.equals(player.blockPosition()) && player.onGround()
                                && player.getInventory().countItem(Items.RAW_IRON) >= 3
                                && s.overworld().getBlockState(new BlockPos(98,100,0)).is(net.minecraft.world.level.block.Blocks.IRON_ORE);
                    })) {
                throw new AssertionError("Buried resource and return failed " + state);
            }
            LoggerFactory.getLogger(getClass()).info("MIXED_BOUNDARY_PASSED {}", state);
        } finally {
            context.restoreDefaultGameOptions();
        }
    }
}
