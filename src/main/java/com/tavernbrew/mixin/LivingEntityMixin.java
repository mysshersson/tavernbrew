package com.tavernbrew.mixin;

import com.tavernbrew.alcohol.AlcoholManager;
import com.tavernbrew.network.TripEffectService;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {
    @Shadow
    protected ItemStack useItem;

    @Inject(method = "completeUsingItem", at = @At("HEAD"))
    private void tavernbrew$onCompleteUsingItem(CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player && !this.useItem.isEmpty()) {
            var uuid = player.getUUID();
            if (AlcoholManager.hasTrackedState(uuid) || TripEffectService.hasActiveTrip(uuid)) {
                AlcoholManager.onPlayerConsumedItem(player, this.useItem);
            }
        }
    }
}
