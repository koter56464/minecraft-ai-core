package dev.mcaicore.fabric.observer;

import dev.mcaicore.fabric.TestObserverCamera;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = KeyboardHandler.class, priority = 1500)
abstract class ObserverKeyboardMixin {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true, order = 800)
    private void mcaicore$observerKey(long window, int action, KeyEvent event, CallbackInfo ci) {
        if (TestObserverCamera.key(Minecraft.getInstance(), window, action, event)) ci.cancel();
    }
}
