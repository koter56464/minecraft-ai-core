package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager.HumanHold;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.TaskOutcome;
import dev.mcaicore.autonomy.UniversalGoalMission.Phase;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

/** Controlled final step, not an empty-inventory natural run. No teleport after the goal starts. */
public final class LateFoodRecoveryGameTest implements FabricClientGameTest {
    private static final BlockPos HOME = new BlockPos(0, 100, 0);
    private static final BlockPos TABLE = HOME.west(10);
    enum Case { NEAR, FAR, STOP_DURING_RETURN, DELAYED_SUPPLY }

    @Override public void runTest(ClientGameTestContext ctx) {
        try {
            for (Case test : Case.values()) exercise(ctx, test);
        } finally {
            ctx.restoreDefaultGameOptions();
        }
    }

    static void exercise(ClientGameTestContext ctx, Case test) {
        boolean far = test == Case.FAR || test == Case.STOP_DURING_RETURN;
        boolean delayedSupply = test == Case.DELAYED_SUPPLY;
        var core = GameplayTestSupport.core();
        var log = LoggerFactory.getLogger(LateFoodRecoveryGameTest.class);
        try (var world = ctx.worldBuilder().adjustSettings(s -> s.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(ctx, world, core);
            ctx.runOnClient(c -> core.guiController().resetDefaults());
            var server = world.getServer();
            server.runCommand("gamerule minecraft:spawn_mobs false");
            server.runCommand("gamemode survival @p");
            // A narrow platform has no loaded frontier at the height sampled by FOOD.
            server.runCommand(delayedSupply ? "fill -16 99 -2 6 99 2 stone" : "fill -16 99 -5 76 99 5 stone");
            server.runCommand("setblock -10 100 0 crafting_table");
            server.runCommand("tp @p 0.5 100 0.5");
            server.runCommand("clear @p");
            server.runCommand("give @p diamond 3");
            server.runCommand("give @p stick 2");
            ctx.waitFor(c -> c.player.onGround() && HOME.equals(c.player.blockPosition())
                    && c.level.getBlockState(TABLE).is(Blocks.CRAFTING_TABLE)
                    && c.player.getInventory().countItem(Items.DIAMOND) == 3
                    && c.player.getInventory().countItem(Items.STICK) == 2, 100);
            ctx.waitTicks(22);
            GameplayTestSupport.command(ctx, "mcaicore goal diamond_pickaxe 1 48");
            ctx.waitFor(c -> core.universalGoal().owns(core.taskSnapshot()) && core.taskSnapshot().baritone().issued()
                    && HOME.equals(core.recordedMissionHome()), 100);
            long start = ctx.computeOnClient(c -> core.taskSnapshot().activeWorldTick());
            long epoch = ctx.computeOnClient(c -> core.taskSnapshot().controlEpoch());
            ctx.runOnClient(c -> {
                var state = core.universalGoal().state();
                if (state.stepIndex() != state.totalSteps() || state.currentCount() != 0
                        || !state.currentStepSummary().contains("diamond_pickaxe"))
                    throw new AssertionError("Expected final workstation approach " + state);
            });
            server.runOnServer(s -> {
                var food = s.getPlayerList().getPlayers().getFirst().getFoodData();
                food.setSaturation(0);
                food.setFoodLevel(12);
                if (delayedSupply) return;
                // Each next drop becomes observable inside the 32-block FOOD search range.
                for (int x : far ? new int[]{22, 44, 66} : new int[]{10}) {
                    var item = new ItemEntity(s.overworld(), x + .5, 100, .5,
                            new ItemStack(Items.COOKED_BEEF, !far || x == 66 ? 4 : 1));
                    item.setDeltaMovement(Vec3.ZERO);
                    s.overworld().addFreshEntity(item);
                }
            });
            ctx.waitFor(c -> core.foodSurvival().owns(core.taskSnapshot()) && core.universalGoal().suspended(), 100);
            if (delayedSupply) {
                ctx.waitFor(c -> !core.foodSurvival().active() && "NO_REACHABLE_FOOD_FRONTIER"
                        .equals(core.taskSnapshot().lastTaskReason()), 80);
                // A failed search is not recovery. Observe a full normal clear window with
                // no Guard or FOOD lease available to mask accidental GOAL resumption.
                for (int i = 0; i < 60; i++) {
                    ctx.waitTick();
                    ctx.runOnClient(c -> {
                        var snap = core.taskSnapshot();
                        if (!core.universalGoal().suspended() || !core.foodSurvival().isBusy()
                                || snap.threatPresent() || snap.owner() != ControlOwner.NONE
                                || snap.activeTaskId() != null || snap.baritone().issued()
                                || c.player.getFoodData().getFoodLevel() > 12
                                || c.player.getInventory().countItem(Items.DIAMOND) != 3)
                            throw new AssertionError("False recovery before a meal " + snap);
                    });
                }
                log.info("FOOD_COOLDOWN_HELD ticks=60");
                server.runOnServer(s -> {
                    var p = s.getPlayerList().getPlayers().getFirst();
                    var item = new ItemEntity(s.overworld(), p.getX(), p.getY(), p.getZ(),
                            new ItemStack(Items.COOKED_BEEF, 4));
                    item.setDeltaMovement(Vec3.ZERO);
                    s.overworld().addFreshEntity(item);
                });
            }
            int[] east = {0};
            boolean[] resumed = {false};
            ctx.waitFor(c -> {
                var snap = core.taskSnapshot();
                if (!HOME.equals(core.recordedMissionHome()) || !ExecutionBounds.contains(HOME, c.player.blockPosition()))
                    throw new AssertionError("HOME or travel bounds changed");
                east[0] = Math.max(east[0], c.player.getBlockX());
                if (core.universalGoal().owns(snap) && snap.controlEpoch() > epoch) {
                    if (delayedSupply && c.player.getFoodData().getFoodLevel() <= 12)
                        throw new AssertionError("Resumed before eating");
                    resumed[0] = true;
                }
                if (test == Case.STOP_DURING_RETURN && resumed[0] && snap.baritone().issued()
                        && c.player.getBlockX() > 56 && c.player.getBlockX() < east[0] - 1) return true;
                return !core.universalGoal().active();
            }, 2000);
            if (test == Case.STOP_DURING_RETURN) {
                if (east[0] < 60 || !ctx.computeOnClient(c -> core.universalGoal().owns(core.taskSnapshot())))
                    throw new AssertionError("Return leg was never active");
                ctx.getInput().pressKey(InputConstants.KEY_F8);
                ctx.waitFor(c -> core.taskSnapshot().hold() == HumanHold.EMERGENCY_STOP
                        && !core.universalGoal().active() && !core.taskSnapshot().baritone().issued(), 8);
                ctx.getInput().pressKey(InputConstants.KEY_F9);
                ctx.waitTicks(36);
                ctx.runOnClient(c -> {
                    var snap = core.taskSnapshot();
                    if (snap.hold() != HumanHold.NONE || snap.activeTaskId() != null || snap.baritone().issued()
                            || snap.baritone().pathing() || core.universalGoal().state().phase() != Phase.CANCELLED)
                        throw new AssertionError("Revived after F8/F9 " + snap);
                });
                if (!server.computeOnServer(s -> {
                    var inv = s.getPlayerList().getPlayers().getFirst().getInventory();
                    return inv.countItem(Items.DIAMOND_PICKAXE) == 0 && inv.countItem(Items.DIAMOND) == 3
                            && inv.countItem(Items.STICK) == 2;
                })) throw new AssertionError("Stale craft after F8");
                log.info("LATE_FOOD_STOP_PASS east={}", east[0]);
                return;
            }
            var state = ctx.computeOnClient(c -> core.universalGoal().state());
            var snap = ctx.computeOnClient(c -> core.taskSnapshot());
            boolean serverVerified = server.computeOnServer(s -> {
                var p = s.getPlayerList().getPlayers().getFirst();
                var inv = p.getInventory();
                return p.isAlive() && p.onGround() && p.blockPosition().equals(HOME)
                        && p.getFoodData().getFoodLevel() > 12
                        && inv.countItem(Items.DIAMOND_PICKAXE) == 1 && inv.countItem(Items.DIAMOND) == 0
                        && inv.countItem(Items.STICK) == 0 && s.overworld().getBlockState(TABLE).is(Blocks.CRAFTING_TABLE);
            });
            log.info("LATE_FOOD_CASE far={} east={} elapsed={} resumed={} verified={} state={} outcome={} delta={}",
                    far, east[0], snap.activeWorldTick() - start, resumed[0], serverVerified, state,
                    snap.lastTaskOutcome(), snap.lastTaskConfirmedDelta());
            if ((!delayedSupply && east[0] < (far ? 60 : 8)) || !resumed[0]
                    || !serverVerified || state.phase() != Phase.SUCCEEDED
                    || !"GOAL_REACHED_AT_HOME".equals(state.reason()) || state.currentCount() != 1
                    || snap.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED
                    || !Integer.valueOf(1).equals(snap.lastTaskConfirmedDelta())
                    || snap.activeTaskId() != null || snap.owner() != ControlOwner.NONE
                    || snap.baritone().issued() || snap.baritone().pathing()
                    || ctx.computeOnClient(c -> core.foodSurvival().isBusy())) {
                throw new AssertionError("Late food recovery far=" + far + " " + state + " " + snap);
            }
            log.info("LATE_FOOD_RECOVERY_PASS far={} case={}", far, test);
        }
    }
}
