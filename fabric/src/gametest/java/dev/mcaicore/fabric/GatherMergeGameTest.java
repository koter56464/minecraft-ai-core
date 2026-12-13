package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

/** Three real ore drops merge and are taken before vanilla can send the new stack metadata. */
public final class GatherMergeGameTest implements FabricClientGameTest {
    private static final AABB AREA = new AABB(-4, 99, -4, 6, 105, 4);
    private static final BlockPos SPARE = new BlockPos(10, 100, 0);

    private static List<ItemEntity> coal(MinecraftServer server) {
        return server.overworld().getEntitiesOfClass(ItemEntity.class, AREA,
                e -> e.isAlive() && e.getItem().is(Items.COAL));
    }

    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.PEACEFUL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> {
                core.guiController().resetDefaults();
                rejectUnprovenMerges();
            });
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -4 99 -4 14 99 4 stone");
            server.runCommand("fill -4 100 -4 14 105 4 air");
            server.runCommand("setblock 2 100 -1 coal_ore");
            server.runCommand("setblock 2 100 1 coal_ore");
            server.runCommand("setblock 2 101 0 coal_ore");
            server.runCommand("setblock 10 100 0 coal_ore");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("item replace entity @p hotbar.0 with diamond_pickaxe");
            ctx.waitFor(c -> c.player.onGround() && c.player.getMainHandItem().is(Items.DIAMOND_PICKAXE)
                    && c.level.getBlockState(SPARE).is(Blocks.COAL_ORE), 100);
            GameplayTestSupport.command(ctx, "mcaicore goal coal 3 16");
            ctx.waitFor(c -> core.universalGoal().active(), 40);
            for (int count : List.of(1, 2, 3)) {
                server.waitFor(s -> coal(s).size() == count, 60);
                server.runOnServer(s -> {
                    for (var item : coal(s)) {
                        item.setNeverPickUp();
                        item.setDeltaMovement(Vec3.ZERO);
                        item.teleportTo(.8, 100, .5);
                    }
                });
            }
            ctx.waitFor(c -> c.level.getEntitiesOfClass(ItemEntity.class, AREA, e -> e.getItem().is(Items.COAL)
                    && e.getItem().getCount() == 1 && e.distanceToSqr(c.player) < 1).size() == 3, 20);
            server.runOnServer(s -> {
                // Use the real server merge path so the ledger sees both absorptions.
                try {
                    var merge = ItemEntity.class.getDeclaredMethod("tryToMerge", ItemEntity.class);
                    merge.setAccessible(true);
                    for (int size = 3; size > 1; size--) {
                        var items = coal(s);
                        if (items.size() != size) throw new AssertionError("Unexpected group size " + items.size());
                        for (var item : items) item.setNoPickUpDelay();
                        merge.invoke(items.getFirst(), items.getLast());
                    }
                } catch (ReflectiveOperationException ex) { throw new AssertionError(ex); }
                var a = coal(s).getFirst();
                if (a.getItem().getCount() != 3) throw new AssertionError("Incomplete merge");
                a.setNoPickUpDelay();
                a.playerTouch(s.getPlayerList().getPlayers().getFirst());
            });
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.COAL) == 3, 30);
            ctx.waitFor(c -> !core.universalGoal().active() || c.player.getX() > 2, 80);
            ctx.runOnClient(c -> {
                var state = core.universalGoal().state();
                LoggerFactory.getLogger(getClass()).info("P01_MERGE phase={} owned={} x={} spare={}", state.phase(),
                        state.currentCount(), c.player.getX(), c.level.getBlockState(SPARE));
                if (state.phase() != Phase.SUCCEEDED || state.currentCount() != 3 || !Integer.valueOf(3).equals(core.taskSnapshot().lastTaskConfirmedDelta()) || !c.player.onGround()
                        || !c.player.blockPosition().equals(core.recordedMissionHome())
                        || core.taskSnapshot().activeTaskId() != null) throw new AssertionError("Extra mining after merge " + state);
            });
            world.getConnection().waitForServerboundPackets();
            server.waitFor(s -> s.overworld().getBlockState(SPARE).is(Blocks.COAL_ORE)
                    && s.getPlayerList().getPlayers().getFirst().getInventory().countItem(Items.COAL) == 3, 20);
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }

    // Exercise the refusal paths with real vanilla stacks on the client thread.
    private static void rejectUnprovenMerges() {
        var origin = new BlockPos(2, 100, -1);
        var other = new BlockPos(2, 100, 1);
        var stack = new ItemStack(Items.COAL);
        var bounds = new AABB(.7, 100, .4, .95, 100.25, .65);
        for (String invalid : List.of("present", "far", "ambiguous", "preexisting", "no_delta", "excess_delta",
                "block_restored", "unlinked", "other_item", "stale", "already_taken")) {
            var drops = new GatherDrops();
            var first = UUID.randomUUID();
            var second = UUID.randomUUID();
            drops.mining(origin, 1);
            drops.observe(first, Vec3.atCenterOf(origin), 1, 1, true);
            drops.mining(other, 20);
            if (invalid.equals("preexisting")) drops.beforeBreak(second, 1);
            if (!invalid.equals("unlinked")) drops.observe(second, Vec3.atCenterOf(other), 2, 20, true);
            if (!invalid.equals("present")) drops.removed(second,
                    invalid.equals("other_item") ? new ItemStack(Items.DIRT) : stack,
                    invalid.equals("far") ? bounds.move(2, 0, 0) : bounds);
            if (invalid.equals("ambiguous")) drops.removed(UUID.randomUUID(), stack, bounds);
            if (invalid.equals("stale")) drops.clearInterval();
            if (invalid.equals("already_taken")) drops.take(second, 1, 1);
            var primary = drops.take(first, stack, bounds, 2);
            int delta = invalid.equals("no_delta") ? 0 : invalid.equals("excess_delta") ? 2 : 1;
            if (primary == null || primary.amount() != 1 || drops.reconcileMerge(delta,
                    pos -> !invalid.equals("block_restored") || !pos.equals(other)) != null) {
                throw new AssertionError("Unproven merged pickup: " + invalid);
            }
        }
    }
}
