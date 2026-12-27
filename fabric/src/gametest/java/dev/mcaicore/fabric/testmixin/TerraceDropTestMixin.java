package dev.mcaicore.fabric.testmixin;

import dev.mcaicore.fabric.TerracePickupGameTest;
import dev.mcaicore.fabric.TableStepGameTest;
import dev.mcaicore.fabric.CornerPickupGameTest;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerLevel.class)
abstract class TerraceDropTestMixin {
    @Inject(method = "addFreshEntity", at = @At("HEAD"))
    private void offsetRealLoot(Entity entity, CallbackInfoReturnable<Boolean> callback) {
        dev.mcaicore.fabric.BankPickupGameTest.placeDrop(entity);
        TerracePickupGameTest.displace(entity);
        TableStepGameTest.placeDrop(entity);
        CornerPickupGameTest.placeDrop(entity);
        dev.mcaicore.fabric.CanopyContactGameTest.placeDrop(entity);
    }
}
