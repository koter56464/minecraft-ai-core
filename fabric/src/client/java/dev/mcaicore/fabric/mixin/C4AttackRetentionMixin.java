package dev.mcaicore.fabric.mixin;

import dev.mcaicore.fabric.MinecraftAiCoreClient;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keep vanilla from resetting a fixed C4 break between its client-tick updates. */
@Mixin(Minecraft.class)
abstract class C4AttackRetentionMixin {
    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void mcaicore$retainOwnedAttack(boolean playerAttacking, CallbackInfo callback) {
        if (!playerAttacking && MinecraftAiCoreClient.retainC4Break()) callback.cancel();
    }

    // A held Guard use key must sustain eating but must never click the workstation
    // on the frame in which vanilla finishes eating. Physical input still takes priority.
    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void mcaicore$preventGuardReopen(CallbackInfo callback) {
        if (MinecraftAiCoreClient.guardOwnsFoodUse()) callback.cancel();
    }

    // Baritone can bypass vanilla's screen check while pathing. Its movement input and
    // block controller tick separately from this vanilla gameplay keybinding dispatch.
    @Inject(method = "handleKeybinds", at = @At("HEAD"), cancellable = true)
    private void mcaicore$separateGuiBindings(CallbackInfo callback) {
        if (MinecraftAiCoreClient.keepGuiBindingsSeparate()) callback.cancel();
    }
}
