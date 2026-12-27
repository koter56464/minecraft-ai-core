package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.ControlManager.HumanHold;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.TaskOutcome;
import java.util.List;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import org.slf4j.LoggerFactory;

public final class OpenScreenAutonomyGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        var core = GameplayTestSupport.core();
        var input = context.getInput();
        try (var world = context.worldBuilder().create()) {
            var home = GameplayTestSupport.ready(context, world, core);
            var trees = List.of(home.offset(10, 0, -5), home.offset(10, 0, 5),
                    home.offset(14, 0, -5), home.offset(14, 0, 5));
            world.getServer().runCommand("gamemode survival @a");
            world.getServer().runCommand("item replace entity @a weapon.mainhand with minecraft:diamond_axe");
            world.getServer().runCommand("item replace entity @a hotbar.1 with minecraft:brick 7");
            world.getServer().runCommand("item replace entity @a weapon.offhand with minecraft:shield");
            plantTrees(context, world, trees);

            var mission = startMission(context, core);
            context.waitFor(c -> core.taskSnapshot().baritone().pathing(), 600);
            input.pressKey(options -> options.keyInventory);
            var inventoryPosition = context.computeOnClient(c -> c.player.position());
            input.setCursorPos(4, 4);
            input.holdKey(options -> options.keyUp);
            input.pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
            input.holdMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            input.scroll(1);
            context.waitFor(c -> {
                assertMission(core, mission);
                if (!(c.gui.screen() instanceof InventoryScreen)) throw new AssertionError("Inventory closed");
                return c.player.isSprinting() && c.player.position().distanceToSqr(inventoryPosition) > 4;
            }, 100);
            context.runOnClient(c -> {
                assertInventory(c);
                if (!c.player.containerMenu.getCarried().isEmpty()) throw new AssertionError("Inventory picked up a stack");
            });

            input.pressKey(InputConstants.KEY_ESCAPE);
            context.runOnClient(c -> {
                if (c.gui.screen() != null) throw new AssertionError("Inventory did not close");
                InputConstants.Key movement = KeyMappingHelper.getBoundKeyOf(c.options.keyUp);
                c.keyboardHandler.keyPress(c.getWindow().handle(), InputConstants.REPEAT,
                        new KeyEvent(movement.getValue(), 0, 0));
                if (c.options.keyUp.isDown()) throw new AssertionError("GUI-held movement reached gameplay");
            });
            context.waitTicks(2);
            context.runOnClient(c -> assertMission(core, mission));
            input.releaseKey(options -> options.keyUp);
            input.releaseMouse(InputConstants.MOUSE_BUTTON_RIGHT);

            context.waitFor(c -> c.gameMode.isDestroying(), 300);
            context.runOnClient(c -> c.gui.setScreen(new ChatScreen("", true)));
            int beforeChat = oakCount(context);
            input.holdKey(options -> options.keyUp);
            input.typeChars("wasd");
            input.pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
            context.waitFor(c -> {
                assertMission(core, mission);
                if (!(c.gui.screen() instanceof ChatScreen chat) || !(chat.getFocused() instanceof EditBox edit)
                        || !edit.getValue().equals("wasd")) throw new AssertionError("Chat did not receive text");
                return c.player.getInventory().countItem(Items.OAK_LOG) > beforeChat;
            }, 300);
            input.releaseKey(options -> options.keyUp);

            var config = context.computeOnClient(c -> {
                var screen = new TestConfigScreen();
                c.gui.setScreen(screen);
                return screen;
            });
            input.setCursorPos(4, 4);
            input.pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
            input.typeChars("settings");
            int beforeConfig = oakCount(context);
            context.waitFor(c -> {
                assertMission(core, mission);
                if (c.gui.screen() != config || !config.entry.getValue().equals("settings")) {
                    throw new AssertionError("Configuration screen did not receive text");
                }
                return c.player.getInventory().countItem(Items.OAK_LOG) > beforeConfig;
            }, 300);
            context.waitFor(c -> mission.activeTaskId().equals(core.taskSnapshot().lastTaskId()), 1800);
            var result = context.computeOnClient(c -> {
                if (c.gui.screen() != config) throw new AssertionError("Configuration screen closed during return");
                assertInventory(c);
                return core.taskSnapshot();
            });
            if (result.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED || result.lastTaskConfirmedDelta() != 16
                    || oakCount(context) != 16
                    || !world.getServer().computeOnServer(s -> trees.stream().allMatch(base ->
                            IntStream.range(0, 4).allMatch(y -> s.overworld().getBlockState(base.above(y)).isAir())))) {
                throw new AssertionError("Mission failed to collect and return with 16 oak logs " + result);
            }
            LoggerFactory.getLogger(getClass()).info("Open screen C4 mission passed inventory sprint, chat/config mining, 16 verified logs");

            plantTrees(context, world, List.of(home.offset(-10, 0, 0)));
            var stoppedMission = startMission(context, core);
            context.waitFor(c -> c.gameMode.isDestroying(), 600);
            input.holdKey(InputConstants.KEY_F8);
            var stopped = context.computeOnClient(c -> core.taskSnapshot());
            input.pressKey(InputConstants.KEY_F9);
            input.releaseKey(InputConstants.KEY_F8);
            context.waitTick();
            context.runOnClient(c -> {
                var state = core.taskSnapshot();
                if (state.hold() != HumanHold.EMERGENCY_STOP || state.controlEpoch() != stopped.controlEpoch()
                        || state.owner() != ControlOwner.HUMAN || state.activeTaskId() != null
                        || !stoppedMission.activeTaskId().equals(state.lastTaskId())
                        || c.gameMode.isDestroying() || state.baritone().pathing() || c.gui.screen() != config) {
                    throw new AssertionError("F8 did not stop the mission, or F9 cleared a held F8 " + state);
                }
            });
            input.pressKey(InputConstants.KEY_F9);
            context.waitFor(c -> core.taskSnapshot().hold() == HumanHold.NONE, 20);
            context.waitTicks(CoreEngine.SETTLE_TICKS + 1);
            startMission(context, core);
            input.pressKey(InputConstants.KEY_ESCAPE);
            input.pressKey(options -> options.keyUp);
            context.waitFor(c -> core.taskSnapshot().hold() == HumanHold.CANCELLED, 20);
            input.pressKey(InputConstants.KEY_F9);
            context.waitFor(c -> core.taskSnapshot().hold() == HumanHold.NONE, 20);
            context.waitTicks(CoreEngine.SETTLE_TICKS + 1);

            context.runOnClient(c -> c.gui.setScreen(new ChatScreen("", true)));
            var guardMission = startMission(context, core);
            world.getServer().runCommand("item replace entity @a hotbar.2 with minecraft:cooked_beef 2");
            world.getServer().runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getFoodData().setFoodLevel(10));
            context.waitFor(c -> core.taskSnapshot().owner() == ControlOwner.GUARD, 40);
            input.pressKey(options -> options.keyUp);
            input.typeChars("guard");
            context.waitFor(c -> c.player.getFoodData().getFoodLevel() > 12, 100);
            context.runOnClient(c -> {
                var state = core.taskSnapshot();
                if (!guardMission.activeTaskId().equals(state.lastTaskId()) || state.activeTaskId() != null
                        || !(c.gui.screen() instanceof ChatScreen) || state.owner() == ControlOwner.HUMAN) {
                    throw new AssertionError("SurvivalGuard failed to preempt and eat through chat " + state);
                }
                c.gui.setScreen(null);
            });
            LoggerFactory.getLogger(getClass()).info("Open screen C4 safety passed held F8, F9 release, fresh gameplay takeover and Guard food");
        } finally {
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
        context.waitFor(c -> c.player.onGround() && core.taskSnapshot().inputReady(), 60);
        GameplayTestSupport.command(context, "mcaicore-c4 oak 16");
        context.waitFor(c -> core.taskSnapshot().activeTaskId() != null, 60);
        return context.computeOnClient(c -> core.taskSnapshot());
    }

    private static void assertMission(MinecraftAiCoreClient core, StatusSnapshot original) {
        var current = core.taskSnapshot();
        if (!original.activeTaskId().equals(current.activeTaskId()) || current.controlEpoch() != original.controlEpoch()
                || !current.inputReady() || current.paused() || current.manualMovementActive()) {
            throw new AssertionError("GUI changed active C4 control " + current);
        }
    }

    private static int oakCount(ClientGameTestContext context) {
        return context.computeOnClient(c -> c.player.getInventory().countItem(Items.OAK_LOG));
    }

    private static void assertInventory(Minecraft client) {
        var brick = client.player.getInventory().getItem(1);
        if (!brick.is(Items.BRICK) || brick.getCount() != 7 || !client.player.getOffhandItem().is(Items.SHIELD)
                || !client.player.getMainHandItem().is(Items.DIAMOND_AXE) || client.player.isUsingItem()) {
            throw new AssertionError("GUI input leaked into gameplay or changed sentinel items");
        }
    }

    private static final class TestConfigScreen extends AiCoreConfigScreen {
        private EditBox entry;

        TestConfigScreen() {
            super(Component.literal("AI Core configuration test"));
        }

        @Override protected void init() {
            entry = addRenderableWidget(new EditBox(font, 20, 20, 200, 20, Component.literal("Setting")));
            setInitialFocus(entry);
        }
    }
}
