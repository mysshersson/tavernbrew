package com.tavernbrew.mixin;

import com.tavernbrew.aging.BarrelAgingHelper;
import net.minecraft.world.entity.ContainerUser;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ContainerOpenersCounter;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BarrelBlockEntity.class)
public abstract class BarrelBlockEntityMixin {
    @Shadow
    @Final
    private ContainerOpenersCounter openersCounter;

    @Inject(method = "startOpen(Lnet/minecraft/world/entity/ContainerUser;)V", at = @At("HEAD"))
    private void tavernbrew$onStartOpen(ContainerUser user, CallbackInfo ci) {
        BarrelAgingHelper.onBarrelOpen((BarrelBlockEntity) (Object) this);
    }

    @Inject(method = "stopOpen(Lnet/minecraft/world/entity/ContainerUser;)V", at = @At("TAIL"))
    private void tavernbrew$onStopOpen(ContainerUser user, CallbackInfo ci) {
        if (this.openersCounter.getOpenerCount() <= 0) {
            BarrelAgingHelper.onBarrelClose((BarrelBlockEntity) (Object) this);
        }
    }
}
