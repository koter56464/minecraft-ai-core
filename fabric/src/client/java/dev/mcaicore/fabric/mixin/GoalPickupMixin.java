package dev.mcaicore.fabric.mixin;

import dev.mcaicore.fabric.MinecraftAiCoreClient;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class GoalPickupMixin {
    @org.spongepowered.asm.mixin.Unique
    private static final boolean mcaicore$observeCombat = Boolean.getBoolean("mcaicore.manualTestRunner");

    @Inject(method = "handleExplosion", at = @At("RETURN"))
    private void mcaicore$blast(net.minecraft.network.protocol.game.ClientboundExplodePacket packet, CallbackInfo ci) {
        if (mcaicore$observeCombat) dev.mcaicore.Flight.event("ServerFact","shadow.explosion",
                "blockCount",packet.blockCount(),"radius",packet.radius());
    }

    @Inject(method = "handleDamageEvent", at = @At("RETURN"))
    private void mcaicore$damage(net.minecraft.network.protocol.game.ClientboundDamageEventPacket packet, CallbackInfo ci) {
        if (!mcaicore$observeCombat) return;
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null || player.getId() != packet.entityId()) return;
        var type = packet.sourceType();
        String kind = type.is(net.minecraft.tags.DamageTypeTags.IS_EXPLOSION) ? "BLAST"
                : type.is(net.minecraft.tags.DamageTypeTags.IS_PROJECTILE) ? "RANGED"
                : type.is(net.minecraft.world.damagesource.DamageTypes.MOB_ATTACK) ? "MELEE" : "OTHER";
        dev.mcaicore.Flight.event("ServerFact","shadow.damage","kind",kind);
    }

    @Inject(method = "handleBlockChangedAck", at = @At("RETURN"))
    private void mcaicore$ack(net.minecraft.network.protocol.game.ClientboundBlockChangedAckPacket packet,
                              CallbackInfo callback) {
        dev.mcaicore.Flight.event("ServerFact", "ack", "protocolSequence", packet.sequence());
    }

    @org.spongepowered.asm.mixin.Unique
    private net.minecraft.world.phys.Vec3 mcaicore$beforeCorrection;

    @Inject(method = "handleMovePlayer", at = @At("HEAD"))
    private void mcaicore$beforeMove(CallbackInfo callback) {
        var client = net.minecraft.client.Minecraft.getInstance();
        if (client.isSameThread()) {
            mcaicore$beforeCorrection = client.player == null ? null : client.player.position();
        }
    }

    @Inject(method = "handleMovePlayer", at = @At("RETURN"))
    private void mcaicore$move(CallbackInfo callback) {
        var from = mcaicore$beforeCorrection;
        mcaicore$beforeCorrection = null;
        MinecraftAiCoreClient.observeCorrection(from);
    }

    @Inject(method = "handleContainerSetSlot", at = @At("RETURN"))
    private void mcaicore$slot(net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket packet,
                               CallbackInfo callback) {
        dev.mcaicore.Flight.event("ServerFact", "slot", "slot", packet.getSlot(),
                "state", packet.getStateId(), "count", packet.getItem().getCount());
    }

    @Inject(method = "handleSetPlayerInventory", at = @At("RETURN"))
    private void mcaicore$inventory(net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket packet,
                                    CallbackInfo callback) {
        dev.mcaicore.Flight.event("ServerFact", "inventory", "slot", packet.slot());
    }

    @Inject(method = "handleContainerContent", at = @At("RETURN"))
    private void mcaicore$contents(CallbackInfo callback) {
        dev.mcaicore.Flight.event("ServerFact", "menuContent");
    }

    @Inject(method = "handleContainerClose", at = @At("RETURN"))
    private void mcaicore$close(CallbackInfo callback) {
        dev.mcaicore.Flight.event("ServerFact", "menuClose");
    }

    @Inject(method = {"handleBlockUpdate", "handleChunkBlocksUpdate"}, at = @At("RETURN"))
    private void mcaicore$blocks(CallbackInfo callback) {
        dev.mcaicore.Flight.event("ServerFact", "blockUpdate");
    }

    @Inject(method = "handleTakeItemEntity", at = @At("RETURN"))
    private void mcaicore$take(ClientboundTakeItemEntityPacket packet, CallbackInfo callback) {
        var p = net.minecraft.client.Minecraft.getInstance().player;
        if (p != null && packet.getPlayerId() == p.getId())
            dev.mcaicore.Flight.event("ServerFact", "take", "id", packet.getItemId(), "count", packet.getAmount());
    }

    @Inject(method = "handleTakeItemEntity", at = @At("HEAD"))
    private void mcaicore$observeGoalPickup(ClientboundTakeItemEntityPacket packet, CallbackInfo callback) {
        MinecraftAiCoreClient.observeGoalPickup(packet);
    }
}
