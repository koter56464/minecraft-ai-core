package dev.mcaicore.fabric;

import dev.mcaicore.ControlOwner;
import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.RecipeCatalog;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** Inventory changes after planning, while the preceding ore step still owns the lease. */
public final class IngredientRefreshGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        try {
            exercise(ctx, 23);
            exercise(ctx, 5);
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }

    private static void exercise(ClientGameTestContext ctx, int supplied) {
        var core = GameplayTestSupport.core();
        var home = new BlockPos(0, 100, 0);
        try (var world = ctx.worldBuilder().create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> {
                core.guiController().resetDefaults();
                if (core.worldKnowledge().isInsideProtectedZone("minecraft:overworld", home.east(10)))
                    throw new AssertionError("Protected iron in ingredient fixture");
            });
            var server = world.getServer();
            server.runCommand("gamemode survival @p");
            server.runCommand("fill -10 99 -6 15 99 6 andesite");
            server.runCommand("setblock 0 100 3 crafting_table");
            server.runCommand("setblock 10 100 0 iron_ore");
            server.runCommand("fill 2 100 -4 9 100 -4 stone");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("item replace entity @p hotbar.0 with stone_pickaxe");
            server.runCommand("give @p coal 1");
            ctx.waitFor(c -> c.player.onGround() && home.equals(c.player.blockPosition())
                    && c.level.getBlockState(home.east(10)).is(Blocks.IRON_ORE)
                    && c.player.getInventory().countItem(Items.COAL) == 1, 120);
            ctx.waitTicks(22);
            GameplayTestSupport.command(ctx, "mcaicore goal iron_ingot 1 16");
            ctx.waitFor(c -> core.universalGoal().upcomingStep() != null, 80);
            var initial = ctx.computeOnClient(c -> core.taskSnapshot());
            ctx.runOnClient(c -> {
                var goal = core.universalGoal();
                var next = goal.upcomingStep();
                if (!goal.owns(initial) || !RecipeCatalog.RAW_IRON.equals(goal.currentStep().outputItem())
                        || !RecipeCatalog.COBBLESTONE.equals(next.step().outputItem())
                        || next.ingredientDemand() != 8 || c.player.containerMenu != c.player.inventoryMenu
                        || c.player.getInventory().getSelectedSlot() != 0)
                    throw new AssertionError("Unexpected active step or preview " + next);
            });
            server.runCommand("give @p cobblestone " + supplied);
            ctx.waitFor(c -> c.player.getInventory().countItem(Items.COBBLESTONE) == supplied, 40);
            ctx.waitFor(c -> {
                var goal = core.universalGoal();
                if (!home.equals(core.recordedMissionHome())) throw new AssertionError("HOME changed");
                if (!goal.active()) return true;
                if (!goal.owns(initial)) throw new AssertionError("Unexpected lease change");
                return false;
            }, 1400);
            var state = ctx.computeOnClient(c -> core.universalGoal().state());
            var snap = ctx.computeOnClient(c -> core.taskSnapshot());
            server.runOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                int cuts = 0;
                for (int x = 2; x <= 9; x++)
                    if (!s.overworld().getBlockState(new BlockPos(x, 100, -4)).is(Blocks.STONE)) cuts++;
                int left = p.getInventory().countItem(Items.COBBLESTONE);
                System.out.println("INGREDIENT_SERVER supplied=" + supplied + " cuts=" + cuts + " left=" + left);
                if (cuts != Math.max(0, 8 - supplied) || left != Math.max(0, supplied - 8)
                        || p.getInventory().countItem(Items.IRON_INGOT) != 1 || !p.onGround()
                        || !home.equals(p.blockPosition())) throw new AssertionError("Wrong quota or return " + state);
            });
            if (state.phase() != Phase.SUCCEEDED || snap.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED
                    || !Integer.valueOf(1).equals(snap.lastTaskConfirmedDelta()) || snap.owner() != ControlOwner.NONE
                    || snap.activeTaskId() != null || snap.baritone().issued() || snap.baritone().pathing())
                throw new AssertionError("Unverified terminal " + state);
        }
    }
}
