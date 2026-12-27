package dev.mcaicore.fabric.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcaicore.fabric.MinecraftAiCoreClient;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
abstract class MouseInputMixin {
    @Inject(method = "onButton", at = @At("HEAD"))
    private void mcaicore$observeButton(long window, MouseButtonInfo button, int action, CallbackInfo callback) {
        MinecraftAiCoreClient.onLocalInput(window, InputConstants.Type.MOUSE.getOrCreate(button.button()), action);
    }

    @Inject(method = "grabMouse", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/KeyMapping;setAll()V", shift = At.Shift.AFTER))
    private void mcaicore$clearRestoredGuiKeys(CallbackInfo callback) {
        MinecraftAiCoreClient.clearRestoredGuiKeys();
    }
}
