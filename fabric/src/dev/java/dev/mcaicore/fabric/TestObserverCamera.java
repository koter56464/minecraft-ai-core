package dev.mcaicore.fabric;

import static com.mojang.blaze3d.platform.InputConstants.*;

import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.world.phys.Vec3;

/** Camera input and pose are private to the renderer. Camera entity and player input stay vanilla. */
public final class TestObserverCamera {
    public record Pose(Vec3 position, float yaw, float pitch) {}
    private static final Set<Integer> KEYS = Set.of(KEY_UP, KEY_DOWN, KEY_LEFT, KEY_RIGHT, KEY_PAGEUP, KEY_PAGEDOWN,
            KEY_HOME, KEY_END, KEY_INSERT, KEY_DELETE, KEY_COMMA, KEY_PERIOD, KEY_SEMICOLON, KEY_APOSTROPHE);
    private static final Set<Integer> HELD = new java.util.HashSet<>();
    private static ManualTestRunner runner;
    private static Object player, level;
    private static Vec3 free, offset = Vec3.ZERO;
    private static boolean following;
    private static int view;
    private static int speed = 3;
    private static float yaw, pitch;
    private static long lastFrame;

    private TestObserverCamera() {}

    static void attach(ManualTestRunner owner) { runner = owner; }
    static void reset() {
        HELD.clear();
        free = null;
        player = level = null;
        lastFrame = 0;
    }

    private static boolean conflict(Minecraft mc, int key) {
        var binding = Type.KEYBOARD.getOrCreate(key);
        for (var mapping : mc.options.keyMappings) {
            if (mapping.matches(binding) && !(key == KEY_F6 && (mapping.getName().equals("key.mcaicore.start")
                    || mapping.getName().equals("key.debug.debugOptions")))) return true;
        }
        return false;
    }

    public static boolean key(Minecraft mc, long window, int action, KeyEvent event) {
        if (window != mc.getWindow().handle() || runner == null || !runner.allowed()) return false;
        int code = getKey(event).getValue();
        if (code == KEY_F6) {
            if (conflict(mc, code)) {
                if (action == PRESS) {
                    var binding = getKey(event);
                    var names = java.util.Arrays.stream(mc.options.keyMappings).filter(k -> k.matches(binding))
                            .map(net.minecraft.client.KeyMapping::getName).toList();
                    org.slf4j.LoggerFactory.getLogger(TestObserverCamera.class).info("Observer F6 bindings {}", names);
                }
                return false;
            }
            if (action == PRESS && mc.gui.screen() == null) {
                if (free == null) {
                    player = mc.player;
                    level = mc.level;
                    following = false;
                    view = 0;
                    offset = Vec3.ZERO;
                    var anchor = mc.player.getEyePosition();
                    double heading = Math.toRadians(mc.player.getYRot());
                    free = anchor.add(Math.cos(heading) * 5, 2, Math.sin(heading) * 5);
                    lookAt(anchor);
                    mc.player.sendSystemMessage(ManualTestRunner.ui("observer.controls"));
                } else reset();
            }
            return true;
        }
        if (!KEYS.contains(code) || free == null) return false;
        if (action == RELEASE) HELD.remove(code);
        if (mc.gui.screen() != null || conflict(mc, code)) return false;
        if (action == PRESS) HELD.add(code);
        if (action == PRESS) {
            switch (code) {
                case KEY_HOME -> { following = !following; offset = Vec3.ZERO; }
                case KEY_END -> { following = true; view = (view + 1) % 3; offset = Vec3.ZERO; }
                case KEY_INSERT, KEY_DELETE -> {
                    speed = Math.clamp(speed + (code == KEY_INSERT ? 1 : -1), 1, 8);
                    mc.player.sendSystemMessage(ManualTestRunner.ui("observer.speed", speed));
                }
                default -> { }
            }
        }
        return true;
    }

    private static int axis(Minecraft mc, int positive, int negative) {
        return (down(mc, positive) ? 1 : 0) - (down(mc, negative) ? 1 : 0);
    }

    private static boolean down(Minecraft mc, int code) { return HELD.contains(code) && !conflict(mc, code); }

    public static boolean turn(net.minecraft.client.player.LocalPlayer current, double dx, double dy) {
        if (free == null || current != player || !current.isAlive()) return false;
        if (!following) {
            yaw += (float)(dx * .15);
            pitch = Math.clamp(pitch + (float)(dy * .15), -89, 89);
        }
        return true;
    }

    public static Pose frame(Minecraft mc, float partialTick) {
        if (free == null) return null;
        if (runner == null || !runner.allowed() || mc.player != player || mc.level != level) {
            reset();
            return null;
        }
        Vec3 anchor = mc.player.getEyePosition(partialTick);
        long now = System.nanoTime();
        double dt = lastFrame == 0 ? 0 : Math.min(0.05, (now - lastFrame) / 1e9);
        lastFrame = now;
        boolean controls = mc.isWindowActive() && mc.gui.screen() == null;
        if (!controls) HELD.clear();
        if (controls && !following) {
            yaw += (float)(axis(mc, KEY_PERIOD, KEY_COMMA) * 100 * dt);
            pitch = Math.clamp(pitch + (float)(axis(mc, KEY_APOSTROPHE, KEY_SEMICOLON) * 100 * dt), -89, 89);
        }
        double angle = Math.toRadians(yaw);
        Vec3 direction = new Vec3(-Math.sin(angle), 0, Math.cos(angle));
        Vec3 right = new Vec3(-direction.z, 0, direction.x);
        Vec3 movement = controls ? direction.scale(axis(mc, KEY_UP, KEY_DOWN))
                .add(right.scale(axis(mc, KEY_RIGHT, KEY_LEFT)))
                .add(0, axis(mc, KEY_PAGEUP, KEY_PAGEDOWN), 0).normalize().scale(speed * dt * 2) : Vec3.ZERO;
        if (following) {
            double heading = Math.toRadians(mc.player.getYRot());
            Vec3 front = new Vec3(-Math.sin(heading), 0, Math.cos(heading));
            Vec3 side = new Vec3(front.z, 0, -front.x);
            Vec3 preset = switch (view) {
                case 1 -> new Vec3(0, 7, .15);
                case 2 -> front.scale(5).add(0, 2, 0);
                default -> side.scale(5).add(0, 2, 0);
            };
            offset = bounded(offset.add(movement), 12);
            free = anchor.add(preset).add(offset);
            lookAt(anchor);
        } else free = anchor.add(bounded(free.add(movement).subtract(anchor), 24));
        return new Pose(free, yaw, pitch);
    }

    private static void lookAt(Vec3 anchor) {
        Vec3 aim = anchor.subtract(free);
        yaw = (float)Math.toDegrees(Math.atan2(-aim.x, aim.z));
        pitch = (float)-Math.toDegrees(Math.atan2(aim.y, Math.hypot(aim.x, aim.z)));
    }

    private static Vec3 bounded(Vec3 value, double limit) {
        return value.lengthSqr() > limit * limit ? value.normalize().scale(limit) : value;
    }
}
