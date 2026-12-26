package dev.mcaicore.fabric;

import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;

/**
 * Opt-in Survival regression. Real crafting, table break, pickup and mining.
 * The server places the resulting table drop on a reproducible arc beside a ledge.
 * The item identity, pickup delay and count are preserved.
 */
public final class TableStepGameTest implements FabricClientGameTest {
    private static final BlockPos START = new BlockPos(0, 100, 0);
    private static final BlockPos HOME = START.west(2);
    private static final BlockPos STEP = START.east().below();
    private static volatile boolean armed;
    private static volatile UUID dropped;

    public static void placeDrop(Entity entity) {
        if (!armed || !(entity instanceof ItemEntity item) || !item.getItem().is(Items.CRAFTING_TABLE)
                || item.getItem().getCount() != 1 || item.blockPosition().distSqr(START) > 2) return;
        armed = false;
        System.out.println("TABLE_STEP_DROP from=" + item.position() + " id=" + item.getUUID());
        item.setPos(2.74, 99.5, -.65);
        item.setDeltaMovement(-.007, .2, .018);
        dropped = item.getUUID();
    }

    @Override public void runTest(ClientGameTestContext ctx) {
        var core = GameplayTestSupport.core();
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            server.runCommand("clear @p");
            server.runCommand("fill -6 96 -5 7 96 5 stone");
            server.runCommand("fill -6 97 -5 0 99 5 stone");
            server.runCommand("setblock 1 98 0 stone");
            server.runCommand("fill 1 97 -1 1 100 -1 stone");
            server.runCommand("fill 2 97 -1 2 98 -1 stone");
            server.runCommand("setblock -3 100 0 iron_ore");
            // The takeoff block is too close to a ledge to qualify as HOME.
            server.runCommand("tp @p -1.5 100 0.5");
            server.runCommand("item replace entity @p hotbar.0 with cobblestone 3");
            server.runCommand("item replace entity @p hotbar.1 with stick 2");
            server.runCommand("item replace entity @p hotbar.2 with crafting_table");
            server.runCommand("item replace entity @p hotbar.3 with cooked_beef 8");
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            ctx.waitFor(c -> c.player.onGround() && HOME.equals(c.player.blockPosition())
                    && c.player.getInventory().countItem(Items.COOKED_BEEF) == 8, 120);
            ctx.waitTicks(8);
            ctx.getInput().pressKey(com.mojang.blaze3d.platform.InputConstants.KEY_F7);
            ctx.waitFor(c -> HOME.equals(core.recordedMissionHome()), 40);
            server.runCommand("tp @p 0.465 100 0.498 -90 0");
            ctx.waitFor(c -> c.player.onGround() && START.equals(c.player.blockPosition()), 120);
            ctx.waitTicks(8);
            dropped = null;
            armed = true;
            try (var video = new TrialVideo("step")) {
                GameplayTestSupport.command(ctx, "mcaicore goal raw_iron 1 32");
                ctx.waitFor(c -> core.universalGoal().active()
                        || core.universalGoal().state().phase() == UniversalGoalMission.Phase.FAILED, 100);
                long begin = ctx.computeOnClient(c -> core.taskSnapshot().activeWorldTick());
                double[] minY = {100};
                long[] landed = {-1};
                BlockPos[] firstFooting = {null};
                boolean[] settled = {false};
                boolean[] overran = {false};
                long[] collected = {-1};
                ctx.waitFor(c -> {
                    long elapsed = core.taskSnapshot().activeWorldTick() - begin;
                    video.sample(c, elapsed);
                    if (dropped != null) {
                        minY[0] = Math.min(minY[0], c.player.getY());
                        // Edge support can leave the center over air until the walk back.
                        // A later crossing of STEP must not count as the original landing.
                        if (landed[0] < 0 && c.player.onGround() && c.player.getY() < START.getY()) {
                            firstFooting[0] = c.player.blockPosition().immutable();
                            landed[0] = elapsed;
                        }
                        if (c.player.onGround() && c.player.getBlockY() == STEP.getY()) {
                            if (!STEP.equals(c.player.blockPosition())) overran[0] = true;
                            else if (c.player.getDeltaMovement().horizontalDistance()
                                    <= NativeBaritoneNavigator.SETTLE_MAX_HORIZONTAL_SPEED) settled[0] = true;
                        }
                        if (collected[0] < 0 && c.player.getInventory().countItem(Items.CRAFTING_TABLE) == 1)
                            collected[0] = elapsed;
                    }
                    return !core.universalGoal().active();
                }, 1200);
                var result = ctx.computeOnClient(c -> core.universalGoal().state());
                var snap = ctx.computeOnClient(c -> core.taskSnapshot());
                boolean delivery = server.computeOnServer(s -> {
                    var player = s.getPlayerList().getPlayers().getFirst();
                    var inv = player.getInventory();
                    return player.isAlive() && player.onGround() && HOME.equals(player.blockPosition())
                            && dropped != null && s.overworld().getEntity(dropped) == null
                            && inv.countItem(Items.CRAFTING_TABLE) == 1 && inv.countItem(Items.RAW_IRON) == 1
                            && inv.countItem(Items.STONE_PICKAXE) == 1;
                });
                System.out.println("TABLE_STEP_RESULT drop=" + dropped + " landing=" + landed[0]
                        + " footing=" + firstFooting[0] + " collected=" + collected[0]
                        + " settled=" + settled[0] + " overran=" + overran[0]
                        + " minY=" + minY[0] + " delivered=" + delivery
                        + " state=" + result);
                if (dropped == null || !STEP.equals(firstFooting[0]) || collected[0] < 0 || minY[0] < STEP.getY()
                        || !settled[0] || overran[0]
                        || !delivery || snap.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED
                        || result.phase() != UniversalGoalMission.Phase.SUCCEEDED)
                    throw new AssertionError("Table step or delivery failed");
            }
        } finally {
            armed = false;
            ctx.restoreDefaultGameOptions();
        }
    }
}
