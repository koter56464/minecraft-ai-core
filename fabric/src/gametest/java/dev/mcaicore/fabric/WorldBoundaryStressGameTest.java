package dev.mcaicore.fabric;

import dev.mcaicore.ControlOwner;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

/** Check that an active Survival path cannot carry over to another world in the same client. */
public final class WorldBoundaryStressGameTest implements FabricClientGameTest {
    private static final long SOURCE_SEED = 6118970154L;
    private static final long DESTINATION_SEED = 6118970155L;
    private static final BlockPos HOME = new BlockPos(0, 100, 0);
    private static final BlockPos ORE = new BlockPos(16, 100, 0);

    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try {
            String previousSession;
            try (var source = ctx.worldBuilder().adjustSettings(s -> {
                s.setSeed(Long.toString(SOURCE_SEED));
                s.setDifficulty(Difficulty.NORMAL);
            }).create()) {
                setup(ctx, source, core);
                ctx.runOnClient(c -> core.guiController().resetDefaults());
                GameplayTestSupport.command(ctx, "mcaicore goal coal 1 24");
                ctx.waitFor(c -> {
                    var snap = core.taskSnapshot();
                    return snap.activeTaskId() != null && snap.owner() == ControlOwner.AGENT
                            && snap.baritone().pathing();
                }, 160);
                var issued = ctx.computeOnClient(c -> core.taskSnapshot());
                previousSession = issued.sessionId();
                LoggerFactory.getLogger(getClass()).info("WORLD_STRESS_LEAVE seed={} tick={} task={} epoch={} session={}",
                        SOURCE_SEED, issued.activeWorldTick(), issued.activeTaskId(), issued.controlEpoch(), previousSession);
            }
            ctx.waitFor(c -> c.level == null && !core.taskSnapshot().inWorld(), 100);
            try (var destination = ctx.worldBuilder().adjustSettings(s -> {
                s.setSeed(Long.toString(DESTINATION_SEED));
                s.setDifficulty(Difficulty.NORMAL);
            }).create()) {
                setup(ctx, destination, core);
                for (int i = 0; i < 80; i++) {
                    ctx.waitTick();
                    ctx.runOnClient(c -> {
                        var snap = core.taskSnapshot();
                        if (previousSession.equals(snap.sessionId()) || snap.activeTaskId() != null
                                || snap.owner() != ControlOwner.NONE || snap.baritone().pathing()
                                || snap.baritone().issued() || core.universalGoal().active()
                                || !HOME.equals(c.player.blockPosition())) {
                            throw new AssertionError("Previous world work crossed the session boundary: " + snap);
                        }
                    });
                }
                destination.getServer().runOnServer(s -> {
                    var player = s.getPlayerList().getPlayers().getFirst();
                    if (!s.overworld().getBlockState(ORE).is(Blocks.COAL_ORE)
                            || player.getInventory().countItem(Items.COAL) != 0) {
                        throw new AssertionError("Unexpected server-side mining or pickup after world change");
                    }
                });
                var rejoined = ctx.computeOnClient(c -> core.taskSnapshot());
                LoggerFactory.getLogger(getClass()).info("WORLD_STRESS_REJOIN seed={} ticks=80 epoch={} session={}",
                        DESTINATION_SEED, rejoined.controlEpoch(), rejoined.sessionId());
            }
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }

    private static void setup(ClientGameTestContext ctx, TestSingleplayerContext world, MinecraftAiCoreClient core) {
        GameplayTestSupport.ready(ctx, world, core);
        var server = world.getServer();
        server.runCommand("gamerule minecraft:spawn_mobs false");
        server.runCommand("gamemode survival @p");
        server.runCommand("fill -5 99 -5 22 99 5 stone");
        server.runCommand("fill -5 100 -5 22 104 5 air");
        server.runCommand("setblock 16 100 0 coal_ore");
        server.runCommand("clear @p");
        server.runCommand("item replace entity @p hotbar.0 with iron_pickaxe");
        server.runCommand("tp @p 0.5 100 0.5");
        ctx.waitFor(c -> c.player.onGround() && HOME.equals(c.player.blockPosition())
                && c.player.getMainHandItem().is(Items.IRON_PICKAXE)
                && c.level.getBlockState(ORE).is(Blocks.COAL_ORE), 120);
    }
}
