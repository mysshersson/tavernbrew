package com.tavernbrew.mixin;

import com.tavernbrew.aging.BarrelAgingHelper;
import com.tavernbrew.aging.BarrelData;
import com.tavernbrew.aging.BarrelPassportHolder;
import com.tavernbrew.component.BrewData;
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

import java.util.Map;

@Mixin(BarrelBlockEntity.class)
public abstract class BarrelBlockEntityMixin implements BarrelPassportHolder {
    @Shadow
    @Final
    private ContainerOpenersCounter openersCounter;

    @Unique
    private @Nullable BarrelData tavernbrew$passport;

    @Unique
    private @Nullable Map<BrewData, BarrelAgingHelper.OpenResume> tavernbrew$openResumes;

    @Override
    public @Nullable BarrelData tavernbrew$getPassport() {
        return this.tavernbrew$passport;
    }

    @Override
    public void tavernbrew$setPassport(@Nullable BarrelData passport) {
        this.tavernbrew$passport = passport;
    }

    @Override
    public void tavernbrew$setOpenResumes(@Nullable Map<BrewData, BarrelAgingHelper.OpenResume> resumes) {
        this.tavernbrew$openResumes = resumes;
    }

    @Override
    public @Nullable Map<BrewData, BarrelAgingHelper.OpenResume> tavernbrew$takeOpenResumes() {
        Map<BrewData, BarrelAgingHelper.OpenResume> current = this.tavernbrew$openResumes;
        this.tavernbrew$openResumes = null;
        return current;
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
        if (this.openersCounter.getOpenerCount() <= 0) {
            BarrelAgingHelper.onBarrelOpen((BarrelBlockEntity) (Object) this);
        }
    }

    @Inject(method = "stopOpen(Lnet/minecraft/world/entity/ContainerUser;)V", at = @At("TAIL"))
    private void tavernbrew$onStopOpen(ContainerUser user, CallbackInfo ci) {
        if (this.openersCounter.getOpenerCount() <= 0) {
            BarrelAgingHelper.onBarrelClose((BarrelBlockEntity) (Object) this);
        }
    }

    @Inject(method = "recheckOpen()V", at = @At("TAIL"))
    private void tavernbrew$onRecheckOpen(CallbackInfo ci) {
        if (this.openersCounter.getOpenerCount() <= 0 && this.tavernbrew$openResumes != null) {
            BarrelAgingHelper.onBarrelClose((BarrelBlockEntity) (Object) this);
        }
    }
}
