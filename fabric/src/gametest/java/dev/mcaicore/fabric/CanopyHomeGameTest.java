package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager.HumanHold;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

public final class CanopyHomeGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -6 99 -6 16 99 6 stone");
            server.runCommand("fill -6 100 -6 16 112 6 air");
            server.runCommand("setblock 0 106 0 oak_leaves[persistent=true]");
            server.runCommand("tp @p 0.5 107 0.5");
            server.runCommand("item replace entity @p hotbar.0 with oak_log");
            ctx.waitFor(c -> c.player.onGround() && c.player.getBlockY() == 107
                    && c.player.getInventory().countItem(Items.OAK_LOG) == 1, 120);
            ctx.waitTicks(15);
            GameplayTestSupport.command(ctx, "mcaicore goal oak_planks 4 16");
            ctx.waitFor(c -> core.universalGoal().state().phase() == Phase.FAILED, 100);
            ctx.runOnClient(c -> {
                if (!"NO_NEARBY_SAFE_HOME".equals(core.universalGoal().state().reason())
                        || core.recordedMissionHome() != null || c.player.getBlockY() != 107
                        || core.taskSnapshot().baritone().issued()) throw new AssertionError(core.universalGoal().state());
            });
            server.runOnServer(s -> {
                for (int x = 1; x <= 6; x++) for (int z = -1; z <= 1; z++)
                    s.overworld().setBlockAndUpdate(new BlockPos(x, 106 - x, z),
                            Blocks.OAK_LEAVES.defaultBlockState().setValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true));
            });
            ctx.waitTicks(25);
            GameplayTestSupport.command(ctx, "mcaicore goal oak_planks 4 16");
            ctx.waitFor(c -> core.universalGoal().active(), 50);
            ctx.getInput().pressKey(InputConstants.KEY_F8);
            ctx.waitFor(c -> core.taskSnapshot().hold() == HumanHold.EMERGENCY_STOP, 20);
            ctx.getInput().pressKey(InputConstants.KEY_F9);
            ctx.waitTicks(30);
            ctx.runOnClient(c -> {
                if (core.recordedMissionHome() != null || core.universalGoal().active()
                        || c.player.getInventory().countItem(Items.OAK_LOG) != 1) throw new AssertionError("F8 before HOME");
            });
            GameplayTestSupport.command(ctx, "mcaicore goal oak_planks 4 16");
            ctx.waitFor(c -> core.universalGoal().active(), 50);
            ctx.waitFor(c -> !core.universalGoal().active(), 500);
            var home = ctx.computeOnClient(c -> core.recordedMissionHome());
            if (home == null || home.getY() != 100 || !ctx.computeOnClient(c -> core.universalGoal().state().phase() == Phase.SUCCEEDED)
                    || !server.computeOnServer(s -> {
                        var p = s.getPlayerList().getPlayers().getFirst();
                        return p.onGround() && p.blockPosition().equals(home) && p.getHealth() == 20
                                && p.getInventory().countItem(Items.OAK_PLANKS) == 4;
                    })) throw new AssertionError("Canopy descent " + home + " " + ctx.computeOnClient(c -> core.universalGoal().state()));
            System.out.println("CANOPY_HOME_PASS " + home);
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }
}
