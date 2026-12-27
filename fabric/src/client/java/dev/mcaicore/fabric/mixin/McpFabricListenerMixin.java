package dev.mcaicore.fabric.mixin;

import dev.mcaicore.fabric.McpFabricBridgeProbe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe successful listener startup. A configured router alone can survive a failed port bind. */
@Pseudo
@Mixin(targets = "dev.mcpfabric.bridge.HttpBridgeServer", remap = false)
abstract class McpFabricListenerMixin {
    @Inject(method = "start", at = @At("RETURN"))
    private void mcaicore$listenerStarted(CallbackInfo ci) {
        McpFabricBridgeProbe.onTransportListening(true);
    }

    @Inject(method = "stop", at = @At("HEAD"))
    private void mcaicore$listenerStopping(CallbackInfo ci) {
        McpFabricBridgeProbe.onTransportListening(false);
    }
}
