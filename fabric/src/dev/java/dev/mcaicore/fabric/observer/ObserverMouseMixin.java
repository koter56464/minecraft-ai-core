package dev.mcaicore.fabric.observer;

import dev.mcaicore.fabric.TestObserverCamera;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(MouseHandler.class)
abstract class ObserverMouseMixin {
    @Redirect(method = "turnPlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;turn(DD)V"))
    private void mcaicore$turnObserver(LocalPlayer player, double dx, double dy) {
        if (!TestObserverCamera.turn(player, dx, dy)) player.turn(dx, dy);
    }
}
