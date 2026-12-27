package dev.mcaicore.fabric.observer;

import dev.mcaicore.fabric.TestObserverCamera;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
abstract class ObserverCameraMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow private boolean detached;
    @Shadow protected abstract void setRotation(float yaw, float pitch);
    @Shadow protected abstract void setPosition(Vec3 position);

    @Inject(method = "update", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Camera;alignWithEntity(F)V", shift = At.Shift.AFTER))
    private void mcaicore$renderObserver(DeltaTracker tracker, CallbackInfo ci) {
        var pose = TestObserverCamera.frame(minecraft, ((Camera)(Object)this).getCameraEntityPartialTicks(tracker));
        if (pose == null) return;
        detached = true;
        setPosition(pose.position());
        setRotation(pose.yaw(), pose.pitch());
    }
}
