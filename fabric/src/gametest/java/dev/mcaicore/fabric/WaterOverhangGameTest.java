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

/**
 * Paired water-overhang scenes for reproducing and verifying low-ceiling water traversal:
 * open, low2 (waterTop+2 ceiling with side bypass), low1 (waterTop+1 ceiling with side bypass),
 * bank (leaves overhang at shore exit), side (adjacent overhang not touching trajectory),
 * and sealed (no open bypass; verifies bounded non-drowning stop).
 */
public final class WaterOverhangGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        String scene = System.getProperty("mcaicore.water.scene", "low2");
        if ("sealed".equals(scene)) {
            runSealed(ctx);
            return;
        }
        int[] wet = {0};
        int[] wetCollisions = {0};
        int[] maxConsecutiveCollisions = {0};
        int[] curCollisions = {0};
        int[] minAir = {300};
        int[] submergedTicks = {0};
        double[] maxAbsZ = {0.0};

        WalkReturnGameTest.run(ctx, 461549679033722408L, "0,145,0,-90", player -> {
            minAir[0] = Math.min(minAir[0], player.getAirSupply());
            if (player.isUnderWater()) submergedTicks[0]++;
            if (player.isInWater()) {
                wet[0]++;
                maxAbsZ[0] = Math.max(maxAbsZ[0], Math.abs(player.getZ() - 0.5));
                if (player.horizontalCollision || player.verticalCollision) {
                    wetCollisions[0]++;
                    curCollisions[0]++;
                    if (curCollisions[0] > maxConsecutiveCollisions[0]) {
                        maxConsecutiveCollisions[0] = curCollisions[0];
                    }
                } else {
                    curCollisions[0] = 0;
                }
            } else {
                curCollisions[0] = 0;
            }
            if (player.getAirSupply() < 180) {
                throw new AssertionError("Air dropped dangerously low in scene=" + scene + " air=" + player.getAirSupply());
            }
        }, command -> setupArena(command, scene));

        System.out.println("WATER_OVERHANG_METRICS scene=" + scene
                + " wet=" + wet[0]
                + " wetColl=" + wetCollisions[0]
                + " maxConsecColl=" + maxConsecutiveCollisions[0]
                + " minAir=" + minAir[0]
                + " submerged=" + submergedTicks[0]
                + " maxAbsZ=" + String.format(java.util.Locale.ROOT, "%.2f", maxAbsZ[0]));
        if ("side".equals(scene) && maxAbsZ[0] > 1.5) {
            throw new AssertionError("False detour on side overhang negative control: maxAbsZ=" + maxAbsZ[0]);
        }
        if ("low2".equals(scene) && maxConsecutiveCollisions[0] > 10) {
            throw new AssertionError("Low2 ceiling scraping was not bypassed: maxConsecColl=" + maxConsecutiveCollisions[0]);
        }
    }

    private static void setupArena(java.util.function.Consumer<String> command, String scene) {
        // Clear air volume above arena so worldgen trees/terrain never interfere.
        command.accept("fill -6 145 -10 26 156 10 air");
        // Base stone platform: dry surface at y=145, water pool x=3..14, y=142..144 (depth 3, top water block y=144).
        command.accept("fill -5 141 -8 24 144 8 stone");
        command.accept("fill 3 142 -8 14 144 8 water");
        // Barrier rim outside z=-8..8 so the bot cannot walk around on generated terrain.
        command.accept("fill -5 145 -9 24 148 -9 stone");
        command.accept("fill -5 145 9 24 148 9 stone");
        command.accept("setblock 18 145 0 oak_log");

        switch (scene) {
            case "open" -> {
                // Clean control: open sky above all water and shore exits.
            }
            case "low2" -> {
                // 1 block of air (y=145) above water (y=144), low ceiling at waterTop+2 (y=146).
                // Wide open bypasses at z=-8..-4 and z=4..8.
                command.accept("fill 6 146 -3 11 146 3 stone");
            }
            case "low1" -> {
                // Ceiling directly above water (waterTop+1 = y=145); open bypasses at z=-8..-4 and z=4..8.
                command.accept("fill 6 145 -3 11 145 3 stone");
            }
            case "bank" -> {
                // Open water, but persistent oak leaves overhang the direct shore ascent (x=14..15, y=146, z=-2..2).
                // Open dry exits at z=-8..-3 and z=3..8.
                command.accept("fill 14 146 -2 15 146 2 oak_leaves[persistent=true]");
            }
            case "side" -> {
                // Negative control: overhang beside trajectory (z=2..6), does not intersect z=0.5 hitbox.
                command.accept("fill 6 146 2 11 146 6 stone");
            }
            case "sealed" -> {
                // Full waterTop+2 ceiling across all water columns + enclosed west/east rims (no open-sky bypass).
                command.accept("fill -5 145 -9 -5 148 9 stone");
                command.accept("fill 24 145 -9 24 148 9 stone");
                command.accept("fill 6 146 -8 11 146 8 stone");
            }
            default -> throw new IllegalArgumentException("Unknown scene: " + scene);
        }
    }

    /**
     * Sealed water overhang scene: verifies bounded search, no ceiling scraping or drowning,
     * and clean graceful mission termination when no open-headroom passage exists.
     */
    private static void runSealed(ClientGameTestContext ctx) {
        long seed = 461549679033722408L;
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
            setupArena(server::runCommand, "sealed");
            BlockPos start = new BlockPos(0, 145, 0);
            server.runCommand("tp @p 0.5 145 0.5 -90 0");
            ctx.waitFor(c -> start.equals(c.player.blockPosition()) && c.player.onGround(), 160);
            ctx.waitTicks(16);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            if (!server.computeOnServer(s -> {
                var player = s.getPlayerList().getPlayers().getFirst();
                return start.equals(player.blockPosition()) && player.onGround()
                        && player.getInventory().isEmpty() && s.overworld().getSeed() == seed
                        && s.getWorldData().getDifficulty() == Difficulty.HARD && player.gameMode() == GameType.SURVIVAL;
            })) throw new AssertionError("Unexpected sealed walk start");
            System.out.println("WALK_START seed=" + seed + " pose=0,145,0,-90 spawn=" + spawn + " start=" + start);

            int[] wet = {0};
            int[] wetCollisions = {0};
            int[] maxConsec = {0};
            int[] curColl = {0};
            int[] minAir = {300};
            int[] submerged = {0};
            double[] maxX = {0.5};
            float[] minHealth = {20.0f};
            try (var video = new TrialVideo("walk")) {
                GameplayTestSupport.command(ctx, "mcaicore goal oak_log 1 48");
                ctx.waitFor(c -> core.universalGoal().active()
                        || core.universalGoal().state().phase() == UniversalGoalMission.Phase.FAILED, 100);
                long begin = ctx.computeOnClient(c -> core.taskSnapshot().activeWorldTick());
                ctx.waitFor(c -> {
                    long t = core.taskSnapshot().activeWorldTick() - begin;
                    var p = c.player;
                    minHealth[0] = Math.min(minHealth[0], p.getHealth());
                    minAir[0] = Math.min(minAir[0], p.getAirSupply());
                    maxX[0] = Math.max(maxX[0], p.getX());
                    if (p.isUnderWater()) submerged[0]++;
                    if (p.isInWater()) {
                        wet[0]++;
                        if (p.horizontalCollision || p.verticalCollision) {
                            wetCollisions[0]++;
                            curColl[0]++;
                            if (curColl[0] > maxConsec[0]) maxConsec[0] = curColl[0];
                        } else {
                            curColl[0] = 0;
                        }
                    } else {
                        curColl[0] = 0;
                    }
                    video.sample(c, t);
                    return !core.universalGoal().active();
                }, 2400);
                var state = ctx.computeOnClient(c -> core.universalGoal().state());
                long elapsed = ctx.computeOnClient(c -> core.taskSnapshot().activeWorldTick()) - begin;
                boolean aliveDryOrSafe = server.computeOnServer(s -> {
                    var p = s.getPlayerList().getPlayers().getFirst();
                    return p.isAlive() && p.getAirSupply() >= 240 && p.getInventory().countItem(Items.OAK_LOG) == 0;
                });
                System.out.println("WALK_RESULT seed=" + seed + " start=" + start + " state=" + state
                        + " elapsed=" + elapsed + " minHp=" + minHealth[0]);
                System.out.println("WATER_OVERHANG_METRICS scene=sealed wet=" + wet[0]
                        + " wetColl=" + wetCollisions[0]
                        + " maxConsecColl=" + maxConsec[0]
                        + " minAir=" + minAir[0]
                        + " submerged=" + submerged[0]
                        + " maxX=" + String.format(java.util.Locale.ROOT, "%.2f", maxX[0]));
                if (minHealth[0] < 20) throw new AssertionError("Injured in sealed scene: " + minHealth[0]);
                if (!aliveDryOrSafe) throw new AssertionError("Unsafe end state in sealed scene");
                if (state.phase() != UniversalGoalMission.Phase.FAILED) {
                    throw new AssertionError("Expected bounded FAILED on sealed overhang, got " + state);
                }
                if (wetCollisions[0] > 4 || maxX[0] >= 6.0) {
                    throw new AssertionError("Bot entered sealed low ceiling: wetColl=" + wetCollisions[0] + " maxX=" + maxX[0]);
                }
            }
        }
    }
}
