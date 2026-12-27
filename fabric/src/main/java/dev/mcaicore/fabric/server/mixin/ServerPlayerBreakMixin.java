package dev.mcaicore.fabric.server.mixin;

import dev.mcaicore.fabric.server.IntegratedServerProvenance;
import dev.mcaicore.fabric.server.BreakOrigin;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

@Mixin(ServerPlayerGameMode.class)
public abstract class ServerPlayerBreakMixin {
    @Shadow @Final protected ServerPlayer player;
    @Unique private BreakOrigin mcaicore$started;
    @Unique private BreakOrigin mcaicore$delayed;

    @Inject(method = "handleBlockBreakAction", at = @At(value = "FIELD", opcode = org.objectweb.asm.Opcodes.PUTFIELD,
            target = "Lnet/minecraft/server/level/ServerPlayerGameMode;destroyPos:Lnet/minecraft/core/BlockPos;"))
    private void mcaicore$start(BlockPos pos, Action action, Direction face, int height, int sequence, CallbackInfo ci) {
        mcaicore$started = BreakOrigin.at(pos);
    }

    @WrapMethod(method = "handleBlockBreakAction")
    private void mcaicore$action(BlockPos pos, Action action, Direction face, int height, int sequence, Operation<Void> original) {
        var origin = BreakOrigin.at(pos);
        if (action == Action.STOP_DESTROY_BLOCK && !java.util.Objects.equals(origin, mcaicore$started)) origin = null;
        // Vanilla's CHANGE_DESTROY_DIRECTION updates the active break in place.
        // Keep the original START ownership until an actual restart, abort or STOP.
        if (action == Action.START_DESTROY_BLOCK || action == Action.ABORT_DESTROY_BLOCK) mcaicore$started = null;
        ScopedValue.where(BreakOrigin.CURRENT, origin).run(() -> original.call(pos, action, face, height, sequence));
        if (action == Action.STOP_DESTROY_BLOCK) mcaicore$started = null;
    }

    @Inject(method = "handleBlockBreakAction", at = @At(value = "FIELD", opcode = org.objectweb.asm.Opcodes.PUTFIELD,
            target = "Lnet/minecraft/server/level/ServerPlayerGameMode;delayedDestroyPos:Lnet/minecraft/core/BlockPos;"))
    private void mcaicore$delay(BlockPos pos, Action action, Direction face, int height, int sequence, CallbackInfo ci) {
        mcaicore$delayed = BreakOrigin.at(pos);
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerPlayerGameMode;destroyBlock(Lnet/minecraft/core/BlockPos;)Z"))
    private boolean mcaicore$finishDelayed(ServerPlayerGameMode mode, BlockPos pos, Operation<Boolean> original) {
        var origin = mcaicore$delayed;
        mcaicore$delayed = null;
        return ScopedValue.where(BreakOrigin.CURRENT, origin).call(() -> original.call(mode, pos));
    }

    @WrapMethod(method = "destroyBlock", require = 1)
    private boolean mcaicore$destroy(BlockPos pos, Operation<Boolean> original) {
        return IntegratedServerProvenance.duringBreak(player, pos, () -> original.call(pos));
    }
}
