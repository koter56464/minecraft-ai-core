package dev.mcaicore.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import org.lwjgl.sdl.SDLMouse;

import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class C3PhysicalInput {
    private C3PhysicalInput() { }

    static boolean isMouseDown(int button) {
        return isMouseDown(button, SDLMouse.SDL_GetMouseState(null, null));
    }

    static boolean isMouseDown(int button, int state) {
        return button >= 1 && button <= Integer.SIZE && (state & (1 << (button - 1))) != 0;
    }

    static final class GuiPresses {
        private final Set<InputConstants.Key> held = new HashSet<>();

        boolean observe(InputConstants.Key key, int action, boolean guiOpen) {
            if (action == InputConstants.RELEASE || (action == InputConstants.PRESS && !guiOpen)) {
                held.remove(key);
            } else if (action == InputConstants.PRESS) {
                held.add(key);
            }
            return !guiOpen && action == InputConstants.REPEAT && held.contains(key);
        }

        boolean contains(InputConstants.Key key) {
            return held.contains(key);
        }

        void clearRestoredMappings() {
            held.forEach(key -> KeyMapping.set(key, false));
        }
    }

    enum UseOwner { FOOD, SHIELD, BOW }

    static final class UseOverride {
        private UseOwner owner;
        private boolean held;

        boolean owns(UseOwner requester) { return owner == requester; }

        boolean claim(UseOwner requester) {
            if (owner != null && owner != requester) return false;
            owner = requester;
            return true;
        }

        void hold(UseOwner requester, Consumer<Boolean> key) {
            if (!claim(requester)) return;
            held = true;
            key.accept(true);
        }

        boolean release(UseOwner requester, BooleanSupplier physical, Consumer<Boolean> key) {
            if (!owns(requester)) return false;
            owner = null;
            boolean synthetic = held;
            held = false;
            if (synthetic) key.accept(physical.getAsBoolean());
            return true;
        }
    }
}
