package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.UniversalGoalMission;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

public final class CraftingWorkstationGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        try {
            rejectBlockedTable(context, true);
            rejectBlockedTable(context, false);
            retraceToVerifiedTable(context);
        } finally {
            context.restoreDefaultGameOptions();
        }
    }

    private void rejectBlockedTable(ClientGameTestContext context, boolean hasAlternative) {
        var core = GameplayTestSupport.core();
        try (var world = context.worldBuilder().create()) {
            BlockPos start = GameplayTestSupport.ready(context, world, core).above(24);
            world.getServer().runOnServer(server -> {
                var level = server.overworld();
                floor(level, start, -12, 3, -4, 4);
                floor(level, start, 5, 8, -4, 4);
                for (int z = -4; z <= 4; z++) {
                    for (int y = -1; y <= 3; y++) {
                        level.setBlockAndUpdate(start.offset(4, y, z), Blocks.BEDROCK.defaultBlockState());
                    }
                }
                level.setBlockAndUpdate(start.offset(6, 0, 0), Blocks.CRAFTING_TABLE.defaultBlockState());
                if (hasAlternative) {
                    level.setBlockAndUpdate(start.offset(-9, 0, 0), Blocks.CRAFTING_TABLE.defaultBlockState());
                }
            });
            equip(context, world, start, 7, 2);
            runGoal(context, "wooden_pickaxe", 16);
            boolean verified = world.getServer().computeOnServer(server -> {
                var level = server.overworld();
                var inventory = server.getPlayerList().getPlayers().getFirst().getInventory();
                int planks = hasAlternative ? 4 : 0;
                boolean localTable = BlockPos.betweenClosedStream(start.offset(-3, -1, -3), start.offset(3, 0, 3))
                        .anyMatch(pos -> level.getBlockState(pos).is(Blocks.CRAFTING_TABLE));
                return inventory.countItem(Items.WOODEN_PICKAXE) == 1 && inventory.countItem(Items.OAK_PLANKS) == planks
                        && level.getBlockState(start.offset(6, 0, 0)).is(Blocks.CRAFTING_TABLE)
                        && localTable == !hasAlternative;
            });
            if (!verified) throw new AssertionError("Unexpected workstation recovery, alternative=" + hasAlternative);
            LoggerFactory.getLogger(getClass()).info("CRAFTING_WORKSTATION_FALLBACK_PASSED alternative={}", hasAlternative);
        }
    }

    private void retraceToVerifiedTable(ClientGameTestContext context) {
        var core = GameplayTestSupport.core();
        try (var world = context.worldBuilder().create()) {
            BlockPos start = GameplayTestSupport.ready(context, world, core).above(24);
            world.getServer().runOnServer(server -> {
                var level = server.overworld();
                // Ore stays within the outbound search radius. The known route back bends
                // outside that same radius when measured from the later crafting position.
                floor(level, start, -9, 3, -2, 2);
                floor(level, start, -9, -7, 0, 18);
                floor(level, start, -9, 15, 17, 19);
                floor(level, start, 13, 15, 0, 19);
                floor(level, start, 12, 17, -2, 2);
                level.setBlockAndUpdate(start.offset(-2, 0, 0), Blocks.CRAFTING_TABLE.defaultBlockState());
                for (int z = -1; z <= 1; z++) {
                    level.setBlockAndUpdate(start.offset(15, 0, z), Blocks.STONE.defaultBlockState());
                }
            });
            equip(context, world, start, 3, 4);
            runGoal(context, "stone_pickaxe", 16);
            if (!world.getServer().computeOnServer(server -> server.getPlayerList().getPlayers().getFirst()
                    .getInventory().countItem(Items.STONE_PICKAXE) == 1)) {
                throw new AssertionError("No stone pickaxe after returning to the verified table");
            }
            LoggerFactory.getLogger(getClass()).info("CRAFTING_WORKSTATION_RETRACE_PASSED");
        }
    }

    private static void floor(ServerLevel level, BlockPos start, int x0, int x1, int z0, int z1) {
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                level.setBlockAndUpdate(start.offset(x, -1, z), Blocks.SMOOTH_STONE.defaultBlockState());
            }
        }
    }

    private static void equip(ClientGameTestContext context, TestSingleplayerContext world, BlockPos start,
                              int planks, int sticks) {
        context.runOnClient(c -> GameplayTestSupport.core().guiController().resetDefaults());
        world.getServer().runCommand("gamemode survival @p");
        world.getServer().runCommand("clear @p");
        world.getServer().runCommand("give @p minecraft:oak_planks " + planks);
        world.getServer().runCommand("give @p minecraft:stick " + sticks);
        world.getServer().runCommand("tp @p " + (start.getX() + 0.5) + " " + start.getY() + " " + (start.getZ() + 0.5));
        context.waitFor(c -> c.player.onGround() && start.equals(c.player.blockPosition())
                && c.player.getInventory().countItem(Items.OAK_PLANKS) == planks, 100);
    }

    private static void runGoal(ClientGameTestContext context, String item, int radius) {
        var core = GameplayTestSupport.core();
        GameplayTestSupport.command(context, "mcaicore goal " + item + " 1 " + radius);
        context.waitFor(c -> core.universalGoal().active()
                || core.universalGoal().state().phase() == UniversalGoalMission.Phase.FAILED, 100);
        context.waitFor(c -> !core.universalGoal().active(), 3500);
        var state = context.computeOnClient(c -> core.universalGoal().state());
        if (state.phase() != UniversalGoalMission.Phase.SUCCEEDED || !"GOAL_REACHED_AT_HOME".equals(state.reason())) {
            throw new AssertionError("Crafting goal failed " + state);
        }
    }
}
