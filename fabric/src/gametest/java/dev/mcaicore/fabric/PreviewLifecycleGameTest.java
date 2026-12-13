package dev.mcaicore.fabric;

import static dev.mcaicore.fabric.StationaryMiningGameTest.read;

import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

/** Check the interval between a preview and the next attack, and the task boundary itself. */
public final class PreviewLifecycleGameTest implements FabricClientGameTest {
    private static final List<BlockPos> ORES = List.of(new BlockPos(2, 100, -1), new BlockPos(2, 100, 1));
    private static final BlockPos HOME = new BlockPos(0, 100, 0);

    @Override public void runTest(ClientGameTestContext ctx) {
        try {
            var core = GameplayTestSupport.core();
            List<String> failures = new ArrayList<>();
            try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.PEACEFUL)).create()) {
                setup(ctx, world, core);
                preview(ctx, world, core, failures);
            }
            try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.PEACEFUL)).create()) {
                setup(ctx, world, core);
                sequence(ctx, world, core);
            }
            check(failures.isEmpty(), "Preview side effects or stale state " + failures);
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }

    private static void setup(ClientGameTestContext ctx, TestSingleplayerContext world, MinecraftAiCoreClient core) {
        GameplayTestSupport.ready(ctx, world, core);
        ctx.runOnClient(c -> core.guiController().resetDefaults());
        var server = world.getServer();
        server.runCommand("gamerule minecraft:spawn_mobs false");
        server.runCommand("gamemode survival @p");
        server.runCommand("fill -5 99 -5 12 99 5 stone");
        server.runCommand("fill -5 100 -5 12 105 5 air");
        server.runCommand("setblock 2 100 -1 coal_ore");
        server.runCommand("setblock 2 100 1 coal_ore");
        server.runCommand("tp @p 0.5 100 0.5");
        server.runCommand("clear @p");
        server.runCommand("item replace entity @p hotbar.0 with diamond_pickaxe");
        ctx.waitFor(c -> c.player.onGround() && HOME.equals(c.player.blockPosition())
                && c.player.getMainHandItem().is(Items.DIAMOND_PICKAXE)
                && ORES.stream().allMatch(p -> c.level.getBlockState(p).is(Blocks.COAL_ORE)), 120);
    }

    private static String start(ClientGameTestContext ctx, MinecraftAiCoreClient core, int count) {
        GameplayTestSupport.command(ctx, "mcaicore goal coal " + count + " 16");
        ctx.waitFor(c -> core.universalGoal().owns(core.taskSnapshot()) && c.gameMode.isDestroying(), 60);
        return ctx.computeOnClient(c -> core.taskSnapshot().activeTaskId());
    }

    private static void preview(ClientGameTestContext ctx, TestSingleplayerContext world, MinecraftAiCoreClient core,
                                List<String> failures) {
        var server = world.getServer();
        var log = new BlockPos(3, 101, 0);
        server.runCommand("setblock 3 101 0 oak_log");
        server.runCommand("setblock 2 101 0 oak_leaves[persistent=true]");
        ctx.waitFor(c -> c.level.getBlockState(log).is(Blocks.OAK_LOG)
                && c.level.getBlockState(log.west()).is(Blocks.OAK_LEAVES), 40);
        check(ctx.computeOnClient(c -> ((FabricWorldPort) read(core, "world")).miningHit(log) == null), "through leaves");
        server.runCommand("setblock 2 101 0 air");
        ctx.waitFor(c -> c.level.getBlockState(log.west()).isAir(), 40);
        check(ctx.computeOnClient(c -> ((FabricWorldPort) read(core, "world")).miningHit(log) != null), "clear face");
        server.runCommand("setblock 3 101 0 air");

        String previous = null;
        for (String change : List.of("inventory", "reach")) {
            String id = start(ctx, core, 2);
            check(!id.equals(previous), "old task id reused");
            previous = id;
            var target = ctx.computeOnClient(c -> (BlockPos) read(read(core, "universalGoalExec"), "targetBlock"));
            var table = new BlockPos(2, 100, -4 * target.getZ());
            int known = ctx.computeOnClient(c -> core.worldKnowledge().summary().craftingTables());
            try {
                server.runCommand("setblock 2 100 " + table.getZ() + " crafting_table");
                ctx.waitFor(c -> c.level.getBlockState(table).is(Blocks.CRAFTING_TABLE)
                        && read(read(core, "universalGoalExec"), "preparedNextBlock") != null, 30);
                ctx.runOnClient(c -> {
                    var snap = core.taskSnapshot();
                    check(snap.activeTaskId().equals(id) && !snap.baritone().issued() && !snap.baritone().pathing()
                            && c.gameMode.isDestroying() && target.equals(read(read(core, "universalGoalExec"), "targetBlock"))
                            && c.player.getInventory().getSelectedSlot() == 0, "preview changed control");
                    if (core.worldKnowledge().summary().craftingTables() != known) failures.add("knowledge/" + change);
                });
                if (change.equals("inventory")) {
                    server.runCommand("item replace entity @p hotbar.5 with dirt");
                    ctx.waitFor(c -> c.player.getInventory().getItem(5).is(Items.DIRT), 10);
                } else {
                    server.runCommand("attribute @p minecraft:block_interaction_range base set 4");
                    ctx.waitFor(c -> c.player.blockInteractionRange() == 4, 10);
                }
                ctx.waitTick();
                ctx.runOnClient(c -> {
                    var executor = read(core, "universalGoalExec");
                    check(c.gameMode.isDestroying() && target.equals(read(executor, "targetBlock")), "interrupted valid break");
                    if (read(executor, "preparedNextBlock") != null) failures.add("stale/" + change);
                    check(core.guiController().cancelMission().ok(), "cancel rejected");
                });
                ctx.waitTicks(35);
                ctx.runOnClient(c -> {
                    var snap = core.taskSnapshot();
                    check(id.equals(snap.lastTaskId()) && snap.lastTaskOutcome() == TaskOutcome.CANCELLED_BY_STOP
                            && core.universalGoal().state().phase() == Phase.CANCELLED && idle(core) && !c.gameMode.isDestroying()
                            && ORES.stream().allMatch(p -> c.level.getBlockState(p).is(Blocks.COAL_ORE)), "cancel leaked work " + snap);
                });
                server.waitFor(s -> ORES.stream().allMatch(p -> s.overworld().getBlockState(p).is(Blocks.COAL_ORE)), 20);
                LoggerFactory.getLogger(PreviewLifecycleGameTest.class).info("P01_PREVIEW change={} cancelled=true issues={}", change, failures);
            } finally {
                server.runCommand("setblock 2 100 " + table.getZ() + " air");
                ctx.runOnClient(c -> core.worldKnowledge().forgetCraftingTable(c.level.dimension().identifier().toString(), table));
            }
        }
        check(ctx.computeOnClient(c -> core.worldKnowledge().summary().protectedZones() == 0), "zone already present");
        start(ctx, core, 2);
        ctx.waitFor(c -> read(read(core, "universalGoalExec"), "preparedNextBlock") != null, 30);
        try {
            ctx.runOnClient(c -> core.worldKnowledge().addProtectedZone(new WorldKnowledgeStore.ProtectedZone(
                    c.level.dimension().identifier().toString(), new BlockPos(2, 100, 0), 1, "during_cut")));
            ctx.waitTick();
            ctx.runOnClient(c -> {
                var executor = read(core, "universalGoalExec");
                check(!c.gameMode.isDestroying() && read(executor, "targetBlock") == null
                        && read(executor, "preparedNextBlock") == null, "continued breaking inside a new zone");
                core.guiController().cancelMission();
            });
            world.getConnection().waitForServerboundPackets();
            server.waitFor(s -> ORES.stream().allMatch(p -> s.overworld().getBlockState(p).is(Blocks.COAL_ORE)), 20);
            LoggerFactory.getLogger(PreviewLifecycleGameTest.class).info("P01_ZONE interrupted=true intact=2");
        } finally {
            ctx.runOnClient(c -> core.worldKnowledge().clearProtectedZones());
        }
    }

    private static void sequence(ClientGameTestContext ctx, TestSingleplayerContext world, MinecraftAiCoreClient core) {
        String first = start(ctx, core, 1);
        ctx.waitFor(c -> !core.universalGoal().active(), 200);
        ctx.waitTicks(40);
        ctx.runOnClient(c -> {
            var state = core.universalGoal().state();
            check(first.equals(core.taskSnapshot().lastTaskId()) && idle(core) && state.phase() == Phase.SUCCEEDED
                    && state.currentCount() == 1 && HOME.equals(c.player.blockPosition())
                    && ORES.stream().filter(p -> c.level.getBlockState(p).isAir()).count() == 1, "wrong first exit " + state);
        });
        String second = start(ctx, core, 2);
        check(!second.equals(first), "stale lease");
        ctx.waitFor(c -> core.universalGoal().state().phase() == Phase.RETURNING_HOME
                && c.player.getInventory().countItem(Items.COAL) == 2, 150);
        world.getServer().runCommand("clear @p coal");
        ctx.waitFor(c -> !core.universalGoal().active(), 200);
        ctx.waitTicks(40);
        ctx.runOnClient(c -> {
            var state = core.universalGoal().state();
            var snap = core.taskSnapshot();
            check(second.equals(snap.lastTaskId()) && idle(core) && state.phase() == Phase.FAILED
                    && "GOAL_ITEM_LOST_BEFORE_HOME".equals(state.reason()) && state.currentCount() == 0
                    && snap.lastTaskOutcome() == TaskOutcome.PATH_FAILED && HOME.equals(c.player.blockPosition()),
                    "wrong second exit " + state + " " + snap);
            LoggerFactory.getLogger(PreviewLifecycleGameTest.class).info(
                    "P01_SEQUENCE first=SUCCEEDED second={} reason={} idle=true", state.phase(), state.reason());
        });
        world.getServer().waitFor(s -> s.getPlayerList().getPlayers().getFirst().getInventory().countItem(Items.COAL) == 0
                && ORES.stream().allMatch(p -> s.overworld().getBlockState(p).isAir()), 20);
    }

    private static boolean idle(MinecraftAiCoreClient core) {
        var snap = core.taskSnapshot();
        var exec = read(core, "universalGoalExec");
        return snap.activeTaskId() == null && !core.universalGoal().active() && !snap.baritone().issued()
                && !snap.baritone().pathing() && read(exec, "targetBlock") == null && read(exec, "preparedNextBlock") == null;
    }

    private static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }
}
