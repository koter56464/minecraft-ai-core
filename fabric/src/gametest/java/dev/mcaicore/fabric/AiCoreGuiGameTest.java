package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager.HumanHold;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.StatusSnapshot;
import java.nio.file.Files;
import java.util.List;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import org.slf4j.LoggerFactory;

/**
 * Automated in-game runtime verification for the Minecraft AI Core GUI, HUD overlay,
 * live configuration application during active missions, and safety invariants.
 */
public final class AiCoreGuiGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        var log = LoggerFactory.getLogger(getClass());
        var core = GameplayTestSupport.core();
        var input = context.getInput();
        try (var world = context.worldBuilder().create()) {
            var home = GameplayTestSupport.ready(context, world, core);
            context.runOnClient(c -> core.guiController().resetDefaults());

            var trees = List.of(home.offset(10, 0, -5), home.offset(10, 0, 5),
                    home.offset(14, 0, -5), home.offset(14, 0, 5));
            world.getServer().runCommand("gamemode survival @a");
            world.getServer().runCommand("item replace entity @a weapon.mainhand with minecraft:diamond_axe");
            world.getServer().runCommand("item replace entity @a hotbar.1 with minecraft:brick 7");
            world.getServer().runCommand("item replace entity @a hotbar.2 with minecraft:cooked_beef 4");
            world.getServer().runCommand("item replace entity @a weapon.offhand with minecraft:shield");
            plantTrees(context, world, trees);

            // 1. Start C4 oak mission and open AI Core GUI via K hotkey without interrupting the mission.
            var mission = startMission(context, core);
            context.waitFor(c -> core.taskSnapshot().baritone().pathing(), 600);

            input.pressKey(InputConstants.KEY_K);
            context.waitFor(c -> c.gui.screen() instanceof AiCoreGuiScreen, 40);
            context.runOnClient(c -> {
                if (!(c.gui.screen() instanceof AiCoreGuiScreen screen)) {
                    throw new AssertionError("AI Core GUI did not open on K");
                }
                if (screen.isPauseScreen()) {
                    throw new AssertionError("AI Core GUI must not pause the integrated world");
                }
                assertMissionUninterrupted(core, mission);
                assertSentinelInventory(c);
            });

            // 2. Live config updates during active mission: Baritone sprint, independent BG/OpenScreen,
            //    Simple -> Advanced mode switching & all tabs, HUD settings, and persistence to disk.
            context.runOnClient(c -> {
                var ctrl = core.guiController();
                var rSprintOff = ctrl.updateConfig(cfg -> cfg.withBaritoneAllowSprint(false));
                if (!rSprintOff.ok() || BaritoneAPI.getSettings().allowSprint.value) {
                    throw new AssertionError("Live Baritone allowSprint=false did not apply: " + rSprintOff);
                }
                var rBgOn = ctrl.updateConfig(cfg -> cfg.withBackgroundAutonomy(true));
                if (!rBgOn.ok() || !ctrl.config().backgroundAutonomy() || !ctrl.config().openScreenAutonomy()) {
                    throw new AssertionError("backgroundAutonomy and openScreenAutonomy must remain independent");
                }
                ctrl.updateConfig(cfg -> cfg.withUiMode(AiCoreConfig.UiMode.ADVANCED)
                        .withHudDetailed(true)
                        .withHudPosition(AiCoreConfig.HudPosition.TOP_RIGHT));
                if (c.gui.screen() instanceof AiCoreGuiScreen screen) {
                    screen.init(c.getWindow().getGuiScaledWidth(), c.getWindow().getGuiScaledHeight());
                }
            });
            context.waitTicks(3);
            context.runOnClient(c -> {
                assertMissionUninterrupted(core, mission);
                var screen = (AiCoreGuiScreen) c.gui.screen();
                screen.selectTab(AiCoreGuiScreen.AdvancedTab.SURVIVAL_HUD);
            });
            context.waitTicks(3);
            context.runOnClient(c -> {
                assertMissionUninterrupted(core, mission);
                var screen = (AiCoreGuiScreen) c.gui.screen();
                screen.selectTab(AiCoreGuiScreen.AdvancedTab.DIAGNOSTICS);
                var live = core.guiController().snapshot();
                if (!live.missionCancellable() || live.owner() != ControlOwner.AGENT || live.baritoneLiveAllowSprint()) {
                    throw new AssertionError("Live diagnostics did not reflect active mission & sprint=false: " + live);
                }
            });
            context.waitTicks(2);
            context.runOnClient(c -> {
                core.guiController().updateConfig(cfg -> cfg.withBaritoneAllowSprint(true));
                if (!BaritoneAPI.getSettings().allowSprint.value) {
                    throw new AssertionError("Live Baritone allowSprint=true did not re-apply");
                }
                var cfgFile = FabricLoader.getInstance().getConfigDir().resolve(AiCoreConfig.FILE_NAME);
                if (!Files.exists(cfgFile)) {
                    throw new AssertionError("mcaicore.properties was not persisted");
                }
                assertMissionUninterrupted(core, mission);
                assertSentinelInventory(c);
            });

            // 3. Close GUI briefly so HUD overlay renders live in gameplay, then reopen via K.
            input.pressKey(InputConstants.KEY_ESCAPE);
            context.waitFor(c -> c.gui.screen() == null, 20);
            context.waitTicks(5);
            context.runOnClient(c -> {
                assertMissionUninterrupted(core, mission);
                assertSentinelInventory(c);
            });

            // 4. Cancel active mission via GUI without latching EMERGENCY_STOP.
            input.pressKey(InputConstants.KEY_K);
            context.waitFor(c -> c.gui.screen() instanceof AiCoreGuiScreen, 40);
            context.runOnClient(c -> {
                var res = core.guiController().cancelMission();
                if (!res.ok()) throw new AssertionError("Cancel mission failed: " + res);
            });
            context.waitFor(c -> {
                var st = core.taskSnapshot();
                return st.activeTaskId() == null && !st.baritone().pathing();
            }, 60);
            context.runOnClient(c -> {
                var st = core.taskSnapshot();
                if (st.hold() != HumanHold.NONE) {
                    throw new AssertionError("Cancel Mission must not latch EMERGENCY_STOP or HUMAN hold: " + st);
                }
            });

            // 5. Autonomous Execution toggle OFF blocks mission admission; ON restores it.
            context.waitTicks(CoreEngine.SETTLE_TICKS + 2);
            context.runOnClient(c -> {
                var res = core.guiController().updateConfig(cfg -> cfg.withAutonomyEnabled(false));
                if (!res.ok() || core.guiController().config().autonomyEnabled()) {
                    throw new AssertionError("Failed to disable autonomy: " + res);
                }
            });
            context.waitTicks(2);
            context.runOnClient(c -> {
                var snap = core.guiController().snapshot();
                if (snap.autonomousReady()) {
                    throw new AssertionError("autonomousReady must be false when autonomyEnabled=false: " + snap);
                }
                var dispatcher = net.fabricmc.fabric.api.client.command.v2.ClientCommands.getActiveDispatcher();
                try {
                    int cmdResult = dispatcher.execute("mcaicore-c4 oak 16",
                            (net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource)
                                    c.getConnection().getSuggestionsProvider());
                    if (cmdResult != 0) {
                        throw new AssertionError("Expected C4 start command to be rejected while autonomy is OFF");
                    }
                } catch (com.mojang.brigadier.exceptions.CommandSyntaxException ex) {
                    throw new AssertionError(ex);
                }
            });
            context.runOnClient(c -> core.guiController().updateConfig(cfg -> cfg.withAutonomyEnabled(true)));
            context.waitTicks(2);

            // 6. Set HOME and Return HOME via GUI.
            var recordedHome = context.computeOnClient(c -> {
                var setHomeRes = core.guiController().setHome();
                if (!setHomeRes.ok()) throw new AssertionError("Set HOME failed: " + setHomeRes);
                var snap = core.guiController().snapshot();
                if (snap.homeCoords() == null || !snap.homeVerified()) {
                    throw new AssertionError("HOME was not verified after Set HOME: " + snap);
                }
                return c.player.blockPosition();
            });
            world.getServer().runCommand("tp @a " + (recordedHome.getX() - 8) + " " + recordedHome.getY() + " " + recordedHome.getZ());
            context.waitFor(c -> core.guiController().snapshot().canReturnHome(), 40);
            context.runOnClient(c -> {
                var retRes = core.guiController().returnHome();
                if (!retRes.ok() || !core.guiController().snapshot().returnHomeRequested()) {
                    throw new AssertionError("Return HOME failed: " + retRes);
                }
            });
            context.waitFor(c -> core.taskSnapshot().owner() == ControlOwner.GUARD, 40);

            // 7. Emergency Stop and Release Control (preserving held-F8 priority).
            context.runOnClient(c -> {
                var estop = core.guiController().emergencyStop();
                if (!estop.ok()) throw new AssertionError("Emergency stop failed: " + estop);
                var st = core.taskSnapshot();
                if (st.hold() != HumanHold.EMERGENCY_STOP || st.owner() != ControlOwner.HUMAN) {
                    throw new AssertionError("GUI Emergency Stop did not latch HUMAN EMERGENCY_STOP: " + st);
                }
            });
            input.holdKey(InputConstants.KEY_F8);
            context.waitTick();
            context.runOnClient(c -> {
                var blockedRelease = core.guiController().releaseControl();
                if (blockedRelease.ok() || core.taskSnapshot().hold() != HumanHold.EMERGENCY_STOP) {
                    throw new AssertionError("Release must fail while F8 is physically held");
                }
            });
            input.releaseKey(InputConstants.KEY_F8);
            context.waitTick();
            context.runOnClient(c -> {
                var released = core.guiController().releaseControl();
                if (!released.ok() || core.taskSnapshot().hold() != HumanHold.NONE) {
                    throw new AssertionError("GUI Release did not clear EMERGENCY_STOP: " + released);
                }
            });

            // 8. SurvivalGuard & Auto-Eat live settings through open AI Core GUI.
            context.runOnClient(c -> core.guiController().updateConfig(cfg -> cfg
                    .withSurvivalGuardEnabled(true)
                    .withAutoEatEnabled(false)
                    .withAutoEatFoodThreshold(12)));
            world.getServer().runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getFoodData().setFoodLevel(10));
            context.waitTicks(12);
            context.runOnClient(c -> {
                if (c.player.getFoodData().getFoodLevel() > 10) {
                    throw new AssertionError("Auto-Eat ran even though autoEatEnabled=false");
                }
                core.guiController().updateConfig(cfg -> cfg.withAutoEatEnabled(true));
            });
            context.waitFor(c -> c.player.getFoodData().getFoodLevel() > 12, 120);
            context.runOnClient(c -> {
                if (!(c.gui.screen() instanceof AiCoreGuiScreen)) {
                    throw new AssertionError("AI Core GUI closed unexpectedly during Guard auto-eat");
                }
                c.gui.setScreen(null);
            });

            log.info("AiCoreGuiGameTest passed: hotkey open, live sprint/autonomy/mode/tab/HUD updates, cancel, home, E-STOP/release, and Guard auto-eat");
        } finally {
            context.runOnClient(c -> {
                if (core.guiController() != null) core.guiController().resetDefaults();
                if (c.gui != null) c.gui.setScreen(null);
            });
            context.restoreDefaultGameOptions();
        }
    }

    private static void plantTrees(ClientGameTestContext context, TestSingleplayerContext world, List<BlockPos> trees) {
        world.getServer().runOnServer(s -> {
            for (var base : trees) {
                for (int y = 0; y < 4; y++) s.overworld().setBlockAndUpdate(base.above(y), Blocks.OAK_LOG.defaultBlockState());
                s.overworld().setBlockAndUpdate(base.above(4),
                        Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true));
            }
        });
        context.waitFor(c -> c.player.getMainHandItem().is(Items.DIAMOND_AXE) && trees.stream().allMatch(base ->
                IntStream.range(0, 4).allMatch(y -> c.level.getBlockState(base.above(y)).is(Blocks.OAK_LOG))), 100);
    }

    private static StatusSnapshot startMission(ClientGameTestContext context, MinecraftAiCoreClient core) {
        context.waitFor(c -> c.player.onGround() && core.taskSnapshot().inputReady(), 80);
        GameplayTestSupport.command(context, "mcaicore-c4 oak 16");
        context.waitFor(c -> core.taskSnapshot().activeTaskId() != null, 60);
        return context.computeOnClient(c -> core.taskSnapshot());
    }

    private static void assertMissionUninterrupted(MinecraftAiCoreClient core, StatusSnapshot original) {
        var current = core.taskSnapshot();
        if (!original.activeTaskId().equals(current.activeTaskId())
                || current.controlEpoch() != original.controlEpoch()
                || !current.inputReady() || current.paused() || current.manualMovementActive()) {
            throw new AssertionError("GUI interaction interrupted active C4 mission: " + current);
        }
    }

    private static void assertSentinelInventory(Minecraft client) {
        var brick = client.player.getInventory().getItem(1);
        if (!brick.is(Items.BRICK) || brick.getCount() != 7
                || !client.player.getOffhandItem().is(Items.SHIELD)
                || !client.player.getMainHandItem().is(Items.DIAMOND_AXE)) {
            throw new AssertionError("GUI input leaked into gameplay or changed sentinel items");
        }
    }
}
