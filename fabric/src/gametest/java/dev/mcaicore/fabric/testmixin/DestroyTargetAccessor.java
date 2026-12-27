package dev.mcaicore.fabric.testmixin;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MultiPlayerGameMode.class)
public interface DestroyTargetAccessor {
    @Accessor("destroyBlockPos")
    BlockPos mcaicore$destroyTarget();
}
