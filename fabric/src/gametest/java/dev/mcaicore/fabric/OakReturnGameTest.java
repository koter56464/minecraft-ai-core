package dev.mcaicore.fabric;

import dev.mcaicore.TaskOutcome;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;

public final class OakReturnGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        runMission(context, 4, false, 1);
        runMission(context, 5, true, 1);
        runMission(context, 5, false, -1);
        runMission(context, 5, true, -1);
    }

    private static void runMission(ClientGameTestContext context, int height, boolean turnDuringBreak, int side) {
        var core = GameplayTestSupport.core();
        var directionChanges = new AtomicInteger();
        var activeTrees = new java.util.concurrent.atomic.AtomicReference<List<BlockPos>>(List.of());
        // Send the vanilla direction change while the legitimate START is still live.
        if (turnDuringBreak) ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (activeTrees.get().isEmpty() || client.getConnection() == null || !client.gameMode.isDestroying()) return;
            for (var base : activeTrees.get()) {
                for (int y = 0; y < height; y++) {
                    var pos = base.above(y);
                    if (((dev.mcaicore.fabric.testmixin.DestroyTargetAccessor) client.gameMode).mcaicore$destroyTarget().equals(pos) && client.level.getBlockState(pos).is(Blocks.OAK_LOG)) {
                        client.getConnection().send(new ServerboundPlayerActionPacket(
                                ServerboundPlayerActionPacket.Action.CHANGE_DESTROY_DIRECTION, pos, Direction.DOWN));
                        directionChanges.incrementAndGet();
                        return;
                    }
                }
            }
        });
        try (var world = context.worldBuilder().create()) {
            var home = GameplayTestSupport.ready(context, world, core);
            var trees = List.of(home.offset(5 * side, 0, 0), home.offset(5 * side, 0, 7),
                    home.offset(12 * side, 0, 0), home.offset(12 * side, 0, 7));
            world.getServer().runCommand("gamemode survival @a");
            world.getServer().runCommand("item replace entity @a weapon.mainhand with minecraft:diamond_axe");
            world.getServer().runOnServer(s -> {
                var leaves = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
                for (var base : trees) {
                    if (height == 5) {
                        for (int y = 3; y <= 5; y++) {
                            int radius = y == 5 ? 1 : 2;
                            for (int dx = -radius; dx <= radius; dx++) {
                                for (int dz = -radius; dz <= radius; dz++) {
                                    s.overworld().setBlockAndUpdate(base.offset(dx, y, dz), leaves);
                                }
                            }
                        }
                    } else {
                        s.overworld().setBlockAndUpdate(base.above(height), leaves);
                    }
                    for (int y = 0; y < height; y++) {
                        s.overworld().setBlockAndUpdate(base.above(y), Blocks.OAK_LOG.defaultBlockState());
                    }
                }
            });
            context.waitFor(c -> c.player.getMainHandItem().is(Items.DIAMOND_AXE) && trees.stream().allMatch(base ->
                    c.level.getBlockState(base.above(height)).is(Blocks.OAK_LEAVES)
                    && IntStream.range(0, height).allMatch(y -> c.level.getBlockState(base.above(y)).is(Blocks.OAK_LOG))), 100);
            activeTrees.set(trees);
            int before = context.computeOnClient(c -> c.player.getInventory().countItem(Items.OAK_LOG));
            GameplayTestSupport.command(context, "mcaicore-c4 oak 16");
            context.waitFor(c -> core.taskSnapshot().activeTaskId() != null, 60);
            String task = context.computeOnClient(c -> core.taskSnapshot().activeTaskId());
            context.waitFor(c -> task.equals(core.taskSnapshot().lastTaskId()), 3000);
            var result = context.computeOnClient(c -> core.taskSnapshot());
            int count = context.computeOnClient(c -> c.player.getInventory().countItem(Items.OAK_LOG));
            int expected = trees.size() * height;
            boolean cleared = world.getServer().computeOnServer(s -> trees.stream().allMatch(base ->
                    IntStream.range(0, height).allMatch(y -> !s.overworld().getBlockState(base.above(y)).is(Blocks.OAK_LOG))));
            if (result.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED || result.lastTaskConfirmedDelta() != expected
                    || count - before != expected || !cleared || (turnDuringBreak && directionChanges.get() == 0)
                    || !context.computeOnClient(c -> c.player.onGround()
                    && c.player.position().distanceToSqr(Vec3.atBottomCenterOf(home)) <= 4.0)
                    || result.baritone().issued() || result.baritone().pathing()) {
                throw new AssertionError("Native HOME mission: " + result + ", logs=" + count
                        + ", cleared=" + cleared + ", directionChanges=" + directionChanges.get());
            }
            LoggerFactory.getLogger(OakReturnGameTest.class).info(
                    "Native HOME mission passed task={} delta={} height={} side={} directionChanges={}",
                    task, expected, height, side, directionChanges.get());
        } finally {
            activeTrees.set(List.of());
        }
    }
}
