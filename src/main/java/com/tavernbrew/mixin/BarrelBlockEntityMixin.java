package com.tavernbrew.mixin;

import com.tavernbrew.aging.BarrelAgingHelper;
import com.tavernbrew.aging.BarrelData;
import com.tavernbrew.aging.BarrelPassportHolder;
import net.minecraft.world.entity.ContainerUser;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ContainerOpenersCounter;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BarrelBlockEntity.class)
public abstract class BarrelBlockEntityMixin implements BarrelPassportHolder {
    @Shadow
    @Final
    private ContainerOpenersCounter openersCounter;

    @Unique
    private @Nullable BarrelData tavernbrew$passport;

    @Override
    public @Nullable BarrelData tavernbrew$getPassport() {
        return this.tavernbrew$passport;
    }

    @Override
    public void tavernbrew$setPassport(@Nullable BarrelData passport) {
        this.tavernbrew$passport = passport;
    }

    @Inject(method = "saveAdditional(Lnet/minecraft/world/level/storage/ValueOutput;)V", at = @At("TAIL"))
    private void tavernbrew$savePassport(ValueOutput output, CallbackInfo ci) {
        if (this.tavernbrew$passport != null) {
            output.store("tavernbrew_passport", BarrelData.CODEC, this.tavernbrew$passport);
        }
    }

    @Inject(method = "loadAdditional(Lnet/minecraft/world/level/storage/ValueInput;)V", at = @At("TAIL"))
    private void tavernbrew$loadPassport(ValueInput input, CallbackInfo ci) {
        this.tavernbrew$passport = input.read("tavernbrew_passport", BarrelData.CODEC).orElse(null);
    }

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
