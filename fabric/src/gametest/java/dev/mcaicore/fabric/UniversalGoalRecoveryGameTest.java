package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager.HumanHold;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.autonomy.UniversalGoalMission;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

/** Recovery under real client ticks with an observed hostile entity. */
public final class UniversalGoalRecoveryGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        var core = GameplayTestSupport.core();
        var breakExceptions = BaritoneAPI.getSettings().allowBreakAnyway;
        var previousExceptions = context.computeOnClient(c -> List.copyOf(breakExceptions.value));
        try (var world = context.worldBuilder().adjustSettings(settings ->
                settings.setDifficulty(Difficulty.NORMAL)).create()) {
            GameplayTestSupport.ready(context, world, core);
            context.runOnClient(c -> {
                core.guiController().resetDefaults();
                breakExceptions.value = new ArrayList<>(List.of(Blocks.STONE));
            });
            world.getServer().runCommand("gamemode survival @p");
            world.getServer().runCommand("gamerule doMobSpawning false");
            var home = context.computeOnClient(c -> c.player.blockPosition());
            var log = home.offset(5, 0, 0);
            world.getServer().runCommand("setblock " + log.getX() + " " + log.getY() + " "
                    + log.getZ() + " minecraft:oak_log");
            context.waitTicks(6);
            start(context, core);
            var first = context.computeOnClient(c -> core.taskSnapshot());
            var threatOrigin = context.computeOnClient(c -> c.player.blockPosition());
            summonThreat(world);
            context.waitFor(c -> core.universalGoal().suspended()
                    && core.taskSnapshot().owner() == ControlOwner.GUARD, 80);
            context.runOnClient(c -> {
                var suspended = core.taskSnapshot();
                if (suspended.activeTaskId() != null || suspended.controlEpoch() <= first.controlEpoch()) {
                    throw new AssertionError("Guard kept the old task lease: " + suspended);
                }
                if (!breakExceptions.value.isEmpty()) throw new AssertionError("Hostile retreat retained a break exception");
            });
            context.waitFor(c -> c.player.blockPosition().distSqr(threatOrigin) >= 4
                    && core.taskSnapshot().owner() == ControlOwner.GUARD, 100);
            removeThreat(world);
            context.waitFor(c -> core.taskSnapshot().owner() == ControlOwner.NONE, 80);
            context.runOnClient(c -> {
                if (!breakExceptions.value.equals(List.of(Blocks.STONE))) {
                    throw new AssertionError("Guard failed to restore the player's Baritone settings");
                }
            });
            context.waitFor(c -> core.universalGoal().owns(core.taskSnapshot()), 220);
            context.runOnClient(c -> {
                var renewed = core.taskSnapshot();
                if (first.activeTaskId().equals(renewed.activeTaskId())
                        || renewed.controlEpoch() <= first.controlEpoch()) {
                    throw new AssertionError("Recovery reused the old lease: " + renewed);
                }
            });

            summonThreat(world);
            context.waitFor(c -> core.universalGoal().suspended(), 100);
            context.getInput().pressKey(InputConstants.KEY_F8);
            assertCancelledAfterRelease(context, core, world, HumanHold.EMERGENCY_STOP);

            context.waitTicks(CoreEngine.SETTLE_TICKS + 4);
            start(context, core);
            summonThreat(world);
            context.waitFor(c -> core.universalGoal().suspended(), 100);
            context.getInput().pressKey(InputConstants.KEY_W);
            assertCancelledAfterRelease(context, core, world, HumanHold.CANCELLED);
            LoggerFactory.getLogger(getClass()).info("UNIVERSAL_GOAL_RECOVERY_PASSED");
        } finally {
            context.runOnClient(c -> breakExceptions.value = new ArrayList<>(previousExceptions));
            context.restoreDefaultGameOptions();
        }
    }

    private static void start(ClientGameTestContext context, MinecraftAiCoreClient core) {
        GameplayTestSupport.command(context, "mcaicore goal oak_planks 32 24");
        context.waitFor(c -> core.universalGoal().owns(core.taskSnapshot()), 80);
    }

    private static void summonThreat(TestSingleplayerContext world) {
        world.getServer().runCommand("execute at @p run summon minecraft:zombie ~ ~ ~ "
                + "{NoAI:1b,PersistenceRequired:1b,Tags:[\"mcaicore_test_threat\"]}");
    }

    private static void removeThreat(TestSingleplayerContext world) {
        world.getServer().runCommand("kill @e[tag=mcaicore_test_threat]");
    }

    private static void assertCancelledAfterRelease(ClientGameTestContext context, MinecraftAiCoreClient core,
                                                     TestSingleplayerContext world, HumanHold hold) {
        context.waitFor(c -> core.taskSnapshot().hold() == hold
                && core.universalGoal().state().phase() == UniversalGoalMission.Phase.CANCELLED, 60);
        removeThreat(world);
        context.waitTicks(4);
        context.getInput().pressKey(InputConstants.KEY_F9);
        context.waitFor(c -> core.taskSnapshot().hold() == HumanHold.NONE, 60);
        context.waitTicks(55);
        context.runOnClient(c -> {
            if (core.universalGoal().active() || core.taskSnapshot().activeTaskId() != null) {
                throw new AssertionError("A cancelled goal restarted after F9");
            }
        });
    }
}
