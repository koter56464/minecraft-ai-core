package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/** Explicit runner only. Use an ordinary spawn unless a recorded starting
 * pose is supplied. No intervention after the command. The server verifies delivery. */
public final class WalkReturnGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        long seed = Long.parseLong(System.getProperty("mcaicore.test.seed"));
        String pose = System.getProperty("mcaicore.walk.from", "spawn");
        run(ctx, seed, pose, player -> {});
    }

    static void run(ClientGameTestContext ctx, long seed, String pose,
                    java.util.function.Consumer<net.minecraft.client.player.LocalPlayer> observe) {
        run(ctx, seed, pose, observe, commands -> {});
    }

    static void run(ClientGameTestContext ctx, long seed, String pose,
                    java.util.function.Consumer<net.minecraft.client.player.LocalPlayer> observe,
                    java.util.function.Consumer<java.util.function.Consumer<String>> setup) {
        run(ctx, seed, pose, observe, setup, Items.OAK_LOG);
    }

    static void run(ClientGameTestContext ctx, long seed, String pose,
                    java.util.function.Consumer<net.minecraft.client.player.LocalPlayer> observe,
                    java.util.function.Consumer<java.util.function.Consumer<String>> setup,
                    net.minecraft.world.item.Item target) {
        String logName = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(target).getPath();
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().setUseConsistentSettings(false).adjustSettings(s -> {
            s.setWorldType(s.getNormalPresetList().stream()
                    .filter(e -> e.preset() != null && e.preset().is(WorldPresets.NORMAL)).findFirst().orElseThrow());
            s.setSeed(Long.toString(seed));
            s.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
            s.setDifficulty(Difficulty.HARD);
            s.setBonusChest(false);
        }).create()) {
            var spawn = GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            setup.accept(server::runCommand);
            final BlockPos start;
            if (pose.equals("spawn")) {
                start = spawn;
            } else {
                String[] fields = pose.split(",");
                if (fields.length < 3 || fields.length > 4) throw new IllegalArgumentException("Expected x,y,z[,yaw]");
                start = new BlockPos(Integer.parseInt(fields[0]), Integer.parseInt(fields[1]), Integer.parseInt(fields[2]));
                int yaw = fields.length == 4 ? Integer.parseInt(fields[3]) : 0;
                server.runCommand("tp @p " + (start.getX() + .5) + " " + start.getY()
                        + " " + (start.getZ() + .5) + " " + yaw + " 0");
                ctx.waitFor(c -> start.equals(c.player.blockPosition()) && c.player.onGround(), 160);
            }
            ctx.waitTicks(16);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            if (!server.computeOnServer(s -> {
                var player = s.getPlayerList().getPlayers().getFirst();
                return start.equals(player.blockPosition()) && player.onGround()
                        && player.getInventory().isEmpty() && s.overworld().getSeed() == seed
                        && s.getWorldData().getDifficulty() == Difficulty.HARD && player.gameMode() == GameType.SURVIVAL;
            })) throw new AssertionError("Unexpected walk start");
            System.out.println("WALK_START seed=" + seed + " pose=" + pose + " spawn=" + spawn + " start=" + start);
            try (var video = new TrialVideo("walk")) {
                System.out.println("WALK_TARGET " + logName);
                GameplayTestSupport.command(ctx, "mcaicore goal " + logName + " 1 48");
                ctx.waitFor(c -> core.universalGoal().active()
                        || core.universalGoal().state().phase() == UniversalGoalMission.Phase.FAILED, 100);
                long begin = ctx.computeOnClient(c -> core.taskSnapshot().activeWorldTick());
                long[] first = {-1};
                long[] spawnTicks = {-1};
                float[] minHealth = {ctx.computeOnClient(c -> c.player.getHealth())};
                ctx.waitFor(c -> {
                    long t = core.taskSnapshot().activeWorldTick() - begin;
                    minHealth[0] = Math.min(minHealth[0], c.player.getHealth());
                    video.sample(c, t);
                    observe.accept(c.player);
                    if (first[0] < 0 && c.player.getInventory().countItem(target) > 0) {
                        first[0] = t;
                        spawnTicks[0] = c.player.tickCount;
                    }
                    return !core.universalGoal().active();
                }, 18000);
                var state = ctx.computeOnClient(c -> core.universalGoal().state());
                var home = ctx.computeOnClient(c -> core.recordedMissionHome());
                long elapsed = ctx.computeOnClient(c -> core.taskSnapshot().activeWorldTick()) - begin;
                boolean delivered = server.computeOnServer(s -> {
                    var p = s.getPlayerList().getPlayers().getFirst();
                    return p.isAlive() && p.onGround() && p.blockPosition().equals(home)
                            && p.getInventory().countItem(target) >= 1;
                });
                System.out.println("WALK_RESULT seed=" + seed + " start=" + start + " home=" + home
                        + " first=" + first[0] + " elapsed=" + elapsed + " delivered=" + delivered + " minHp=" + minHealth[0]
                        + " spawnTicks=" + spawnTicks[0] + " target=" + logName);
                if (minHealth[0] < 20) throw new AssertionError("Injured during walk: " + minHealth[0]);
                if (!delivered || first[0] < 0 || state.phase() != UniversalGoalMission.Phase.SUCCEEDED)
                    throw new AssertionError("Walk failed " + state);
            }
        }
    }
}
