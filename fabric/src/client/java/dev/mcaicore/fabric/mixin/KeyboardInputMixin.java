package dev.mcaicore.fabric.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.fabric.MinecraftAiCoreClient;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
abstract class KeyboardInputMixin {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void mcaicore$observeKey(long window, int action, KeyEvent event, CallbackInfo callback) {
        if (MinecraftAiCoreClient.onLocalInput(window, InputConstants.getKey(event), action)) callback.cancel();
    }
}
