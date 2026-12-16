package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;

/** Replay the observed spawn, separately from unmodified Survival acceptance. */
public final class SpawnHomeRegressionGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        var observed = new BlockPos(-9,95,8);
        try (var world = ctx.worldBuilder().setUseConsistentSettings(false).adjustSettings(s -> {
            s.setWorldType(s.getNormalPresetList().stream()
                    .filter(e -> e.preset()!=null && e.preset().is(WorldPresets.NORMAL)).findFirst().orElseThrow());
            s.setSeed("5567601237584859178");
            s.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
            s.setDifficulty(Difficulty.NORMAL);
            s.setBonusChest(false);
        }).create()) {
            GameplayTestSupport.ready(ctx,world,core);
            world.getConnection().waitForChunksDownload();
            // Some generator versions place air at the recorded coordinates. Select the
            // natural canopy in the original column. Moving horizontally could select
            // an unrelated, isolated tree. Never inspect exits or change the terrain.
            var start = world.getServer().computeOnServer(s -> {
                var level = s.overworld();
                return BlockPos.betweenClosedStream(observed.below(16), observed.above(16))
                        .filter(p -> level.getBlockState(p.below()).is(net.minecraft.tags.BlockTags.LEAVES)
                                && level.isEmptyBlock(p) && level.isEmptyBlock(p.above()))
                        .map(BlockPos::immutable)
                        .min(java.util.Comparator.comparingDouble(p -> p.distSqr(observed)))
                        .orElseThrow(() -> new AssertionError("Missing natural canopy near " + observed));
            });
            System.out.println("SPAWN_HOME_FIXTURE observed=" + observed + " canopy=" + start);
            world.getServer().runCommand("tp @p " + (start.getX()+0.5) + " " + start.getY() + " " + (start.getZ()+0.5));
            ctx.waitFor(c -> start.equals(c.player.blockPosition()) && c.player.onGround()
                    && c.level.getBlockState(start.below()).is(net.minecraft.tags.BlockTags.LEAVES),160);
            ctx.waitTicks(24);
            ctx.runOnClient(c -> {
                if (!start.equals(c.player.blockPosition()) || !c.player.onGround()
                        || !c.level.getBlockState(start.below()).is(net.minecraft.tags.BlockTags.LEAVES)
                        || !c.player.getInventory().isEmpty() || core.recordedMissionHome() != null)
                    throw new AssertionError("Expected unassigned canopy spawn with empty inventory: floor="
                            + c.level.getBlockState(start.below()) + " empty=" + c.player.getInventory().isEmpty()
                            + " home=" + core.recordedMissionHome());
            });
            GameplayTestSupport.command(ctx,"mcaicore goal oak_log 1 32");
            ctx.waitTicks(8);
            ctx.waitFor(c -> core.recordedMissionHome()!=null || !core.universalGoal().active(),360);
            ctx.runOnClient(c -> {
                var home=core.recordedMissionHome();
                if (home==null || c.player.getHealth() != 20 || start.equals(home) || !home.equals(c.player.blockPosition()) || !c.player.onGround()
                        || c.level.getBlockState(home.below()).is(net.minecraft.tags.BlockTags.LEAVES))
                    throw new AssertionError("Unverified HOME "+home+" "+core.universalGoal().state());
                System.out.println("SPAWN_HOME_VERIFIED " + home);
                core.guiController().cancelMission();
            });
        } finally { ctx.restoreDefaultGameOptions(); }
    }
}
