package dev.mcaicore.fabric.server.mixin;

import dev.mcaicore.fabric.server.IntegratedServerProvenance;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Logical server only: real ItemEntity.playerTouch and tryToMerge instrumentation. */
@Mixin(ItemEntity.class)
public abstract class ItemEntityProofMixin {
    @Unique private int mcaicore$beforeInventory;
    @Unique private int mcaicore$beforeStack;
    @Unique private Item mcaicore$item;
    @Unique private int mcaicore$mergeThisBefore;
    @Unique private int mcaicore$mergeOtherBefore;

    private ItemEntity mcaicore$self() { return (ItemEntity)(Object)this; }

    @Unique private static int mcaicore$count(Player player, Item item) {
        int total = 0;
        var inventory = player.getInventory();
        for (int i=0;i<inventory.getContainerSize();i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.is(item)) total += stack.getCount();
        }
        return total;
    }

    // A natural server-side expiry discards the trace without a pickup receipt.
    // A merged absorbed entity was already removed from the ledger in tryToMerge.
    @Inject(method="tick",at=@At("TAIL"))
    private void mcaicore$onTickRemoved(CallbackInfo ci) {
        ItemEntity self = mcaicore$self();
        if (!self.level().isClientSide() && self.isRemoved()) {
            IntegratedServerProvenance.despawned(self.getUUID());
        }
    }

    @Inject(method="playerTouch",at=@At("HEAD"))
    private void mcaicore$beforeTouch(Player player, CallbackInfo ci) {
        if (!(player instanceof ServerPlayer) || player.level().isClientSide()) return;
        ItemStack stack = mcaicore$self().getItem();
        mcaicore$item=stack.getItem();
        mcaicore$beforeStack=stack.getCount();
        mcaicore$beforeInventory=mcaicore$count(player,mcaicore$item);
    }

    @Inject(method="playerTouch",at=@At("TAIL"))
    private void mcaicore$afterTouch(Player player, CallbackInfo ci) {
        if (!(player instanceof ServerPlayer serverPlayer) || player.level().isClientSide()
                || mcaicore$item == null || mcaicore$beforeStack <= 0) return;
        ItemEntity entity = mcaicore$self();
        int quantity = mcaicore$count(player,mcaicore$item)-mcaicore$beforeInventory;
        int leftover = entity.isRemoved() ? 0 : entity.getItem().getCount();
        if (quantity > 0 && quantity <= mcaicore$beforeStack
                && mcaicore$beforeStack - leftover == quantity) {
            IntegratedServerProvenance.pickedUp(serverPlayer,entity.getUUID(),mcaicore$item,mcaicore$beforeStack,
                    quantity,mcaicore$beforeInventory,mcaicore$beforeInventory+quantity);
        }
        mcaicore$item = null;
    }

    @Inject(method="tryToMerge",at=@At("HEAD"))
    private void mcaicore$beforeMerge(ItemEntity other, CallbackInfo ci) {
        if (mcaicore$self().level().isClientSide() || other == null || other.level().isClientSide()) return;
        mcaicore$mergeThisBefore = mcaicore$self().getItem().getCount();
        mcaicore$mergeOtherBefore = other.getItem().getCount();
    }

    @Inject(method="tryToMerge",at=@At("TAIL"))
    private void mcaicore$afterMerge(ItemEntity other, CallbackInfo ci) {
        if (mcaicore$self().level().isClientSide() || other == null || other.level().isClientSide()) return;
        ItemEntity self = mcaicore$self();
        boolean selfRemoved = self.isRemoved(), otherRemoved = other.isRemoved();
        if (selfRemoved != otherRemoved) {
            ItemEntity survivor = selfRemoved ? other : self;
            ItemEntity absorbed = selfRemoved ? self : other;
            // Entity merge confirmation needs exactly the pre-merge total.
            if (survivor.getItem().getCount() == (long)mcaicore$mergeThisBefore + mcaicore$mergeOtherBefore) {
                IntegratedServerProvenance.merged(survivor.getUUID(),absorbed.getUUID());
            } else {
                IntegratedServerProvenance.unsupportedMerge(self.getUUID(),other.getUUID());
            }
        } else if (self.getItem().getCount() != mcaicore$mergeThisBefore
                || other.getItem().getCount() != mcaicore$mergeOtherBefore) {
            // Partial vanilla or modded merge: cannot express accurately with
            // mergeDropEntities(full absorbed UUID), therefore quarantine both.
            IntegratedServerProvenance.unsupportedMerge(self.getUUID(),other.getUUID());
        }
    }
}
