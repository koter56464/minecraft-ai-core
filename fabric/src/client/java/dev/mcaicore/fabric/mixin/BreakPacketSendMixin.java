package dev.mcaicore.fabric.mixin;

import dev.mcaicore.fabric.server.BreakOrigin;
import dev.mcaicore.fabric.server.MenuOrigin;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import dev.mcaicore.fabric.server.IntegratedServerProvenance;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientCommonPacketListenerImpl.class)
abstract class BreakPacketSendMixin {
    @Inject(method = "send", at = @At("HEAD"))
    private void mcaicore$capture(Packet<?> packet, CallbackInfo ci) {
        if (packet instanceof ServerboundContainerClickPacket click && MenuOrigin.candidate(click)) {
            var client = net.minecraft.client.Minecraft.getInstance();
            if (client.player != null && client.getSingleplayerServer() != null && client.getConnection() == (Object)this) {
                MenuOrigin.sent(client.getSingleplayerServer(), client.player.getUUID(), click);
            }
        }
        if (packet instanceof ServerboundPlayerActionPacket action) {
            var client = net.minecraft.client.Minecraft.getInstance();
            if (client.isSameThread()) dev.mcaicore.Flight.event("Prediction", "outgoing",
                    "packet", action.getAction(), "protocolSequence", action.getSequence());
            if (client.player == null || client.getSingleplayerServer() == null || client.getConnection() != (Object)this) return;
            switch (action.getAction()) {
                case START_DESTROY_BLOCK, STOP_DESTROY_BLOCK ->
                    BreakOrigin.sent(client.getSingleplayerServer(), client.player.getUUID(), action, IntegratedServerProvenance.armedToken());
                default -> { }
            }
        }
    }
}
