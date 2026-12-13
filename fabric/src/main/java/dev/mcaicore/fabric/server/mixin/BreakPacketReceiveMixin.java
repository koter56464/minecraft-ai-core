package dev.mcaicore.fabric.server.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.mcaicore.fabric.server.BreakOrigin;
import dev.mcaicore.fabric.server.MenuOrigin;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(ServerGamePacketListenerImpl.class)
abstract class BreakPacketReceiveMixin {
    @WrapMethod(method = "handleContainerClick")
    private void mcaicore$result(ServerboundContainerClickPacket packet, Operation<Void> original) {
        var listener = (ServerGamePacketListenerImpl)(Object)this;
        if (!MenuOrigin.candidate(packet) || !listener.player.level().getServer().isSameThread()) {
            original.call(packet);
            return;
        }
        MenuOrigin.handle(listener.player, packet, () -> original.call(packet));
    }

    @WrapMethod(method = "handlePlayerAction")
    private void mcaicore$receive(ServerboundPlayerActionPacket packet, Operation<Void> original) {
        var listener = (ServerGamePacketListenerImpl)(Object)this;
        var server = listener.player.level().getServer();
        if (!server.isSameThread()) {
            original.call(packet);
            return;
        }
        var origin = switch (packet.getAction()) {
            case START_DESTROY_BLOCK, STOP_DESTROY_BLOCK -> BreakOrigin.received(server, listener.player.getUUID(), packet);
            default -> null;
        };
        ScopedValue.where(BreakOrigin.CURRENT, origin).run(() -> original.call(packet));
    }
}
