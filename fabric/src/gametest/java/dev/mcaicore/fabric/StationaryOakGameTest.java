package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import org.slf4j.LoggerFactory;

/** The anchor is outside the zone. Only the second log has an immediately reachable face. */
public final class StationaryOakGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        try {
            checkTree(ctx, false, false);
            checkTree(ctx, true, false);
            checkTree(ctx, true, true);
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }

    private static void checkTree(ClientGameTestContext ctx, boolean protect, boolean duringBreak) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().create()) {
            var base = GameplayTestSupport.ready(ctx, world, core).east(5);
            var server = world.getServer();
            server.runCommand("gamemode survival @p");
            server.runCommand("item replace entity @p weapon.mainhand with diamond_axe");
            server.runOnServer(s -> {
                for (int i = 0; i < 4; i++) s.overworld().setBlockAndUpdate(base.above(i), Blocks.OAK_LOG.defaultBlockState());
                s.overworld().setBlockAndUpdate(base.above(4),
                        Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true));
            });
            ctx.waitFor(c -> c.player.getMainHandItem().is(Items.DIAMOND_AXE)
                    && c.level.getBlockState(base.above(4)).is(Blocks.OAK_LEAVES), 100);
            // Disposable worlds can share a knowledge key (same level name and seed).
            if (protect && ctx.computeOnClient(c -> core.worldKnowledge().summary().protectedZones()) != 0)
                throw new AssertionError("Expected an isolated zone fixture");
            try {
                ctx.runOnClient(c -> {
                    core.guiController().resetDefaults();
                    if (protect && !duringBreak) core.worldKnowledge().addProtectedZone(new WorldKnowledgeStore.ProtectedZone(
                            c.level.dimension().identifier().toString(), base.above(2), 1, "canopy"));
                    if (core.worldProtection().inspectHarvestTarget(base, true).protectedCell()
                            || core.worldProtection().inspectHarvestTarget(base.above(), true).protectedCell() != (protect && !duringBreak)) {
                        throw new AssertionError("Invalid tree protection fixture");
                    }
                });
                var start = ctx.computeOnClient(c -> c.player.position());
                GameplayTestSupport.command(ctx, "mcaicore-c4 oak 16");
                ctx.waitFor(c -> core.taskSnapshot().activeTaskId() != null, 60);
                String task = ctx.computeOnClient(c -> core.taskSnapshot().activeTaskId());
                if (duringBreak) {
                    ctx.waitFor(c -> c.gameMode.isDestroying() && c.gameMode.getDestroyStage() >= 1, 120);
                    ctx.runOnClient(c -> core.worldKnowledge().addProtectedZone(new WorldKnowledgeStore.ProtectedZone(
                            c.level.dimension().identifier().toString(), base.above(2), 1, "canopy")));
                    ctx.waitTick();
                }
                ctx.waitFor(c -> {
                    var snap = core.taskSnapshot();
                    if (snap.baritone().issued() || snap.baritone().pathing() || start.distanceTo(c.player.position()) > .001)
                        throw new AssertionError("Moved before the first log");
                    if (protect && c.gameMode.isDestroying()) throw new AssertionError("Attacked protected log");
                    return protect ? task.equals(snap.lastTaskId()) : c.level.getBlockState(base.above()).isAir();
                }, 240);
                world.getConnection().waitForServerboundPackets();
                server.waitFor(s -> s.overworld().getBlockState(base.above()).is(Blocks.OAK_LOG) == protect
                        && s.overworld().getBlockState(base).is(Blocks.OAK_LOG), 20);
                LoggerFactory.getLogger(StationaryOakGameTest.class).info(
                        "P01_C4 upperProtected={} firstLogBroken={} movement=0 duringBreak={}", protect, !protect, duringBreak);
            } finally {
                if (protect) ctx.runOnClient(c -> core.worldKnowledge().clearProtectedZones());
            }
        }
    }
}
