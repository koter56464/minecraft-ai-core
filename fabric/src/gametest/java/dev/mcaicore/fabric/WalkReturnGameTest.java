package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/** Explicit runner only. Replay a recorded starting pose on natural terrain.
 * No intervention after the command. The server verifies the delivery. */
public final class WalkReturnGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        long seed = Long.parseLong(System.getProperty("mcaicore.test.seed"));
        String[] pose = System.getProperty("mcaicore.walk.from").split(",");
        BlockPos start = new BlockPos(Integer.parseInt(pose[0]), Integer.parseInt(pose[1]), Integer.parseInt(pose[2]));
        int yaw = pose.length == 4 ? Integer.parseInt(pose[3]) : 0;
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().setUseConsistentSettings(false).adjustSettings(s -> {
            s.setWorldType(s.getNormalPresetList().stream()
                    .filter(e -> e.preset() != null && e.preset().is(WorldPresets.NORMAL)).findFirst().orElseThrow());
            s.setSeed(Long.toString(seed));
            s.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
            s.setDifficulty(Difficulty.HARD);
            s.setBonusChest(false);
        }).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("tp @p " + (start.getX() + .5) + " " + start.getY()
                    + " " + (start.getZ() + .5) + " " + yaw + " 0");
            ctx.waitFor(c -> start.equals(c.player.blockPosition()) && c.player.onGround(), 160);
            ctx.waitTicks(16);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            if (!server.computeOnServer(s -> {
                var player = s.getPlayerList().getPlayers().getFirst();
                return start.equals(player.blockPosition()) && player.onGround()
                        && player.getInventory().isEmpty() && s.overworld().getSeed() == seed;
            })) throw new AssertionError("Unexpected walk start");
            try (var video = new TrialVideo("walk")) {
                GameplayTestSupport.command(ctx, "mcaicore goal oak_log 1 48");
                ctx.waitFor(c -> core.universalGoal().active()
                        || core.universalGoal().state().phase() == UniversalGoalMission.Phase.FAILED, 100);
                long begin = ctx.computeOnClient(c -> core.taskSnapshot().activeWorldTick());
                long[] first = {-1};
                float[] minHealth = {ctx.computeOnClient(c -> c.player.getHealth())};
                ctx.waitFor(c -> {
                    long t = core.taskSnapshot().activeWorldTick() - begin;
                    minHealth[0] = Math.min(minHealth[0], c.player.getHealth());
                    video.sample(c, t);
                    if (first[0] < 0 && c.player.getInventory().countItem(Items.OAK_LOG) > 0) first[0] = t;
                    return !core.universalGoal().active();
                }, 18000);
                var state = ctx.computeOnClient(c -> core.universalGoal().state());
                var home = ctx.computeOnClient(c -> core.recordedMissionHome());
                long elapsed = ctx.computeOnClient(c -> core.taskSnapshot().activeWorldTick()) - begin;
                boolean delivered = server.computeOnServer(s -> {
                    var p = s.getPlayerList().getPlayers().getFirst();
                    return p.isAlive() && p.onGround() && p.blockPosition().equals(home)
                            && p.getInventory().countItem(Items.OAK_LOG) >= 1;
                });
                System.out.println("WALK_RESULT seed=" + seed + " start=" + start + " home=" + home
                        + " first=" + first[0] + " elapsed=" + elapsed + " delivered=" + delivered + " minHp=" + minHealth[0]);
                if (minHealth[0] < 20) throw new AssertionError("Injured during walk: " + minHealth[0]);
                if (!delivered || first[0] < 0 || state.phase() != UniversalGoalMission.Phase.SUCCEEDED)
                    throw new AssertionError("Walk failed " + state);
            }
        }
    }
}
