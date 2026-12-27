package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import com.mojang.blaze3d.platform.InputConstants;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.TaskOutcome;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.system.MemoryStack;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Standalone Windows packaged-client fixture. Uses a second real native window on the test desktop. */
public final class BackgroundSprintProbe implements ClientModInitializer {
    public interface FocusPermission extends StdCallLibrary {
        FocusPermission API = Native.load("user32", FocusPermission.class);
        boolean AllowSetForegroundWindow(int processId);
    }

    private final boolean verifyBridgeStop = Boolean.getBoolean("c4.probe.bridgeStop");
    private final boolean verifyOpenInventory = !verifyBridgeStop && Boolean.getBoolean("c4.probe.openInventory");
    private MinecraftAiCoreClient core;
    private HWND backgroundWindow;
    private HWND expectedBackground;
    private BlockPos home;
    private List<BlockPos> trees;
    private String task;
    private long epoch;
    private int phase, age, sprintTicks, stableFocusTicks;
    private Vec3 lastPosition, backgroundStart;
    private double maxSprintBlocksPerTick;
    private boolean sentInitialFocusLoss;
    private final AtomicBoolean verifiedServerTreeClear = new AtomicBoolean();
    private final AtomicBoolean verifiedServerSprint = new AtomicBoolean();

    @Override public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft c) {
        if (phase < 0 || c.player == null || c.level == null || c.getSingleplayerServer() == null) return;
        try {
            age++;
            var main = new HWND(new Pointer(SDLProperties.SDL_GetPointerProperty(
                    SDLVideo.SDL_GetWindowProperties(c.getWindow().handle()), SDLVideo.SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0)));
            var focus = User32.INSTANCE.GetForegroundWindow();
            boolean foreground = main.equals(focus) && c.isWindowActive();
            boolean background = focus != null && !main.equals(focus) && !c.isWindowActive();
            var server = c.getSingleplayerServer();
            if (age > (phase == 3 ? 1800 : verifyOpenInventory && phase == 0 ? 120 : 1200)) {
                throw new AssertionError("Fixture timed out at phase " + phase + ", sameForegroundWindow="
                        + main.equals(focus) + ", foregroundWindowPresent=" + (focus != null)
                        + ", windowActive=" + c.isWindowActive()
                        + ", onGround=" + c.player.onGround() + ", status=" + (core == null ? null : core.taskSnapshot()));
            }

            switch (phase) {
                case 0 -> {
                    if (verifyOpenInventory && !sentInitialFocusLoss && focus != null
                            && !main.equals(focus) && c.isWindowActive()) {
                        // A client launched behind another window can start with SDL focus initialized to true.
                        // Deliver the normal SDL event once after witnessing the external foreground HWND.
                        try (var stack = MemoryStack.stackPush()) {
                            var event = SDL_Event.calloc(stack).window(window -> window
                                    .type(SDLEvents.SDL_EVENT_WINDOW_FOCUS_LOST)
                                    .windowID(SDLVideo.SDL_GetWindowID(c.getWindow().handle())));
                            if (!SDLEvents.SDL_PushEvent(event)) throw new AssertionError("SDL focus event was rejected");
                        }
                        sentInitialFocusLoss = true;
                    }
                    if (!(verifyOpenInventory ? background : foreground) || !c.player.onGround()) return;
                    core = GameplayTestSupport.core();
                    if (core.taskSnapshot() == null || !core.taskSnapshot().inputReady()
                            || core.taskSnapshot().activeWorldTick() < CoreEngine.BOOTSTRAP_MIN_TICKS) return;
                    if (!McpFabricBridgeProbe.isModAndBridgeAvailable()) throw new AssertionError("Authenticated emergency channel unavailable");
                    home = c.player.blockPosition();
                    trees = List.of(home.offset(10, 0, -5), home.offset(10, 0, 5),
                            home.offset(14, 0, -5), home.offset(14, 0, 5));
                    server.execute(() -> {
                        var player = server.getPlayerList().getPlayers().getFirst();
                        player.getInventory().setItem(0, new ItemStack(Items.DIAMOND_AXE));
                        for (var base : trees) {
                            for (int y = 0; y < 5; y++) server.overworld().setBlockAndUpdate(base.above(y), Blocks.OAK_LOG.defaultBlockState());
                            server.overworld().setBlockAndUpdate(base.above(5),
                                    Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true));
                        }
                    });
                    advance();
                }
                case 1 -> {
                    if (!c.player.getMainHandItem().is(Items.DIAMOND_AXE) || !trees.stream().allMatch(base ->
                            c.level.getBlockState(base.above(5)).is(Blocks.OAK_LEAVES))) return;
                    if (verifyOpenInventory) c.gui.setScreen(new InventoryScreen(c.player));
                    int result = ClientCommands.getActiveDispatcher().execute("mcaicore-c4 oak 16",
                            (FabricClientCommandSource)c.getConnection().getSuggestionsProvider());
                    if (result != 1) throw new AssertionError("C4 command rejected");
                    advance();
                }
                case 2 -> {
                    var status = core.taskSnapshot();
                    if (!status.baritone().pathing() || status.activeTaskId() == null
                            || !(verifyOpenInventory ? background : foreground)) return;
                    task = status.activeTaskId();
                    epoch = status.controlEpoch();
                    if (verifyOpenInventory) {
                        expectedBackground = focus;
                        advance();
                        return;
                    }
                    expectedBackground = User32.INSTANCE.FindWindow(null, System.getProperty("c4.probe.focusWindow"));
                    if (expectedBackground == null) throw new AssertionError("Independent focus fixture unavailable");
                    var observerProcess = new IntByReference();
                    User32.INSTANCE.GetWindowThreadProcessId(expectedBackground, observerProcess);
                    FocusPermission.API.AllowSetForegroundWindow(observerProcess.getValue());
                    System.out.println("C4_NATIVE_FOCUS_SWITCH_READY");
                    User32.INSTANCE.SetForegroundWindow(expectedBackground);
                    advance();
                }
                case 3 -> {
                    if (!background || !focus.equals(expectedBackground)) {
                        if (backgroundStart != null || age > 300) throw new AssertionError("Native/SDL focus loss did not persist");
                        return;
                    }
                    var status = core.taskSnapshot();
                    if (verifyOpenInventory && !(c.gui.screen() instanceof InventoryScreen)) {
                        throw new AssertionError("Inventory closed during background mission");
                    }
                    if (backgroundStart == null) {
                        backgroundStart = c.player.position();
                        backgroundWindow = focus;
                        System.out.println((verifyOpenInventory ? "C4_NATIVE_BACKGROUND_INVENTORY_ACTIVE" : "C4_NATIVE_FOCUS_LOST")
                                + " minecraftActive=false externalForeground=true readiness=" + status.inputReady());
                        if (verifyBridgeStop) {
                            System.out.printf("C4_NATIVE_BRIDGE_STOP_REQUEST=%s %d%n", status.sessionId(), status.controlEpoch());
                        }
                    }
                    if (!focus.equals(backgroundWindow)) throw new AssertionError("The external foreground window changed");
                    if (task.equals(status.lastTaskId())) {
                        if (verifyBridgeStop) {
                            if (status.lastTaskOutcome() != TaskOutcome.CANCELLED_BY_HUMAN
                                    || status.hold() != dev.mcaicore.ControlManager.HumanHold.EMERGENCY_STOP
                                    || status.controlEpoch() == epoch
                                    || status.activeTaskId() != null || status.baritone().issued() || status.baritone().pathing()
                                    || BaritoneAPI.getProvider().getPrimaryBaritone().getInputOverrideHandler()
                                            .isInputForcedDown(baritone.api.utils.input.Input.SPRINT)) {
                                throw new AssertionError("Bridge stop did not clear background authority and input " + status);
                            }
                            System.out.println("C4_NATIVE_BRIDGE_STOP_PASSED");
                            System.out.println("C4_NATIVE_FOCUS_RETURN_HWND=" + Pointer.nativeValue(main.getPointer()));
                            advance();
                            return;
                        }
                        if (status.lastTaskOutcome() != TaskOutcome.COMPLETED_CONFIRMED || status.lastTaskConfirmedDelta() != 20
                                || c.player.getInventory().countItem(Items.OAK_LOG) != 20
                                || !c.player.onGround() || c.player.position().distanceToSqr(Vec3.atBottomCenterOf(home)) > 4
                                || sprintTicks < 5 || !verifiedServerSprint.get() || maxSprintBlocksPerTick <= .24) {
                            throw new AssertionError("Background mission result " + status + " sprintTicks=" + sprintTicks
                                    + " serverSprint=" + verifiedServerSprint + " maxSprintSpeed=" + maxSprintBlocksPerTick);
                        }
                        server.execute(() -> verifiedServerTreeClear.set(trees.stream().allMatch(base ->
                                java.util.stream.IntStream.range(0, 5).allMatch(y ->
                                        !server.overworld().getBlockState(base.above(y)).is(Blocks.OAK_LOG)))));
                        System.out.printf("C4_NATIVE_BACKGROUND_COMPLETE credited=20 sprintTicks=%d maxSprintBlocksPerTick=%.3f serverSprint=true%n",
                                sprintTicks, maxSprintBlocksPerTick);
                        if (!verifyOpenInventory) {
                            System.out.println("C4_NATIVE_FOCUS_RETURN_HWND=" + Pointer.nativeValue(main.getPointer()));
                        }
                        advance();
                        return;
                    }
                    if (!status.inputReady() || status.paused() || status.controlEpoch() != epoch || !task.equals(status.activeTaskId())) {
                        throw new AssertionError("Control lost after native focus transition " + status);
                    }
                    var position = c.player.position();
                    if (lastPosition != null && status.baritone().pathing() && c.player.onGround() && c.player.isSprinting()) {
                        double displacement = Math.hypot(position.x - lastPosition.x, position.z - lastPosition.z);
                        if (displacement > .24) sprintTicks++;
                        maxSprintBlocksPerTick = Math.max(maxSprintBlocksPerTick, displacement);
                        if (!verifiedServerSprint.get()) server.execute(() -> {
                            if (server.getPlayerList().getPlayers().getFirst().isSprinting()) verifiedServerSprint.set(true);
                        });
                    }
                    lastPosition = position;
                }
                case 4 -> {
                    if (!(verifyOpenInventory ? background && focus.equals(expectedBackground) : foreground)) return;
                    var status = core.taskSnapshot();
                    if (status.activeTaskId() != null || status.baritone().pathing() || status.baritone().issued()
                            || InputConstants.isKeyDown(InputConstants.KEY_W)) throw new AssertionError("Unexpected input after focus return");
                    if (++stableFocusTicks < 5 || (!verifyBridgeStop && !verifiedServerTreeClear.get())) return;
                    if (verifyOpenInventory) {
                        System.out.println("C4_NATIVE_BACKGROUND_INVENTORY_PASSED credited=20 clearedTrees=4");
                    } else {
                        System.out.println("C4_NATIVE_FOCUS_SPRINT_PASSED restoredFocusTicks=5 clearedTrees=" + (verifyBridgeStop ? 0 : 4));
                    }
                    finish(c);
                }
                default -> throw new AssertionError("Unexpected phase " + phase);
            }
        } catch (Exception | AssertionError failure) {
            System.err.println("C4_NATIVE_FOCUS_SPRINT_FAILED " + failure);
            failure.printStackTrace();
            finish(c);
        }
    }

    private void advance() {
        phase++;
        age = 0;
    }

    private void finish(Minecraft c) {
        phase = -1;
        c.stop();
    }
}
