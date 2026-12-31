package com.tavernbrew.alcohol;

import com.tavernbrew.aging.BarrelAgingHelper;
import com.tavernbrew.component.BrewData;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.config.TavernBrewConfig;
import com.tavernbrew.item.BrewDrinkItem;
import com.tavernbrew.item.BrewItems;
import com.tavernbrew.network.TripEffectService;
import net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageDecoratorEvent;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

public final class AlcoholManager {
    private static final int TICK_INTERVAL = 120; // 6 seconds
    private static final Map<UUID, PlayerAlcoholState> ONLINE_STATES = new ConcurrentHashMap<>();
    private static int tickCounter = 0;

    private AlcoholManager() {
    }

    public static void register() {
        // Wire drink consumption hook
        BrewDrinkItem.setOnDrinkConsumed((player, ctx) -> {
            double bacGain;
            if (ctx.data().isSlop() || ctx.recipe() == null) {
                bacGain = 8.0;
            } else {
                int stars = Math.clamp(ctx.data().stars(), 1, 5);
                // Slightly higher alcohol hit for better quality/aged drinks, scaled by scorched/crystal modifiers
                bacGain = ctx.recipe().alcoholStrength * (0.9 + stars * 0.04) * ctx.alcoholMultiplier();
            }
            PlayerAlcoholState state = getOrCreateState(player.getUUID());
            state.addBac(bacGain);
            state.applyCraftDrinkModifiers(ctx.hangoverMultiplier(), ctx.negativeEffectMultiplier());
        });

        // Load player BAC on join
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            UUID uuid = handler.getPlayer().getUUID();
            AlcoholSavedState.get(server).take(uuid).ifPresent(state -> {
                if (!state.isEmpty()) {
                    ONLINE_STATES.put(uuid, state);
                }
            });
        });

        // Save player BAC on disconnect and evict from RAM
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID uuid = handler.getPlayer().getUUID();
            PlayerAlcoholState state = ONLINE_STATES.remove(uuid);
            if (state != null) {
                AlcoholSavedState.get(server).store(uuid, state);
            }
        });

        // Flush all online players on server stop
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            AlcoholSavedState saved = AlcoholSavedState.get(server);
            for (Map.Entry<UUID, PlayerAlcoholState> entry : ONLINE_STATES.entrySet()) {
                saved.store(entry.getKey(), entry.getValue());
            }
            ONLINE_STATES.clear();
            tickCounter = 0;
        });

        // Single lightweight timer: runs once every 120 ticks (6 seconds)
        ServerTickEvents.END_SERVER_TICK.register(AlcoholManager::onServerTick);

        // Chat slurring for drunk players (BAC >= 40) or vanilla clients in an active psychedelic trip
        ServerMessageDecoratorEvent.EVENT.register(ServerMessageDecoratorEvent.CONTENT_PHASE, (sender, message) -> {
            if (sender == null || message == null) {
                return message;
            }
            TavernBrewConfig config = ConfigManager.getConfig();
            if (!config.enableChatSlur) {
                return message;
            }
            PlayerAlcoholState state = ONLINE_STATES.get(sender.getUUID());
            double effectiveBac = state != null ? state.getBac() : 0.0;
            if (TripEffectService.hasVanillaDrunkChatBoost(sender.getUUID())) {
                effectiveBac = Math.max(effectiveBac, Math.max(85.0, config.drunkThreshold + 35.0));
            }
            if (effectiveBac < config.drunkThreshold) {
                return message;
            }
            String slurred = ChatSlurEngine.slur(message.getString(), effectiveBac, config.drunkThreshold, ThreadLocalRandom.current());
            return Component.literal(slurred).setStyle(message.getStyle());
        });

        // Hangover tracking on sleep / wake
        EntitySleepEvents.START_SLEEPING.register((entity, sleepingPos) -> {
            if (entity instanceof ServerPlayer player) {
                PlayerAlcoholState state = ONLINE_STATES.get(player.getUUID());
                if (state != null) {
                    state.onStartSleep(ConfigManager.getConfig());
                }
            }
        });

        EntitySleepEvents.STOP_SLEEPING.register((entity, sleepingPos) -> {
            if (entity instanceof ServerPlayer player) {
                PlayerAlcoholState state = ONLINE_STATES.get(player.getUUID());
                if (state != null && state.onStopSleep()) {
                    double hangoverMult = state.getHangoverMultiplier();
                    if (hangoverMult <= 0.15) {
                        state.setHangoverActive(false);
                        player.sendOverlayMessage(Component.literal("✦ Благородная выдержка уберегла вас от похмелья!")
                                .withStyle(ChatFormatting.GREEN));
                    } else {
                        int durationTicks = Math.max(20, (int) Math.round(ConfigManager.getConfig().hangoverDurationSeconds * 20.0 * hangoverMult));
                        player.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, durationTicks, 0));
                        player.sendOverlayMessage(Component.literal("Вы проснулись с похмельем... Поможет молоко или закуска.")
                                .withStyle(ChatFormatting.YELLOW));
                    }
                }
            }
        });

        // Clear BAC, hangover, and REVO counter on player death
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, damageSource) -> {
            if (entity instanceof ServerPlayer player) {
                ONLINE_STATES.remove(player.getUUID());
            }
        });
    }

    /**
     * Handles the 3-bottle REVO escalation mechanic:
     * - 1st bottle: adds BAC and lets BrewDrinkItem apply energetic buffs.
     * - 2nd bottle: strips energy buffs and inflicts severe nausea + crash debuffs.
     * - 3rd bottle: resets state, broadcasts overdose notice, and instantly kills the player.
     *
     * @return the triggered REVO stage (1, 2, or 3)
     */
    public static int handleRevoConsumption(ServerPlayer player, BrewData data, BrewRecipe recipe) {
        ServerLevel level = player.level();
        TavernBrewConfig config = ConfigManager.getConfig();
        long nowWorldSec = BarrelAgingHelper.currentWorldSeconds(level);

        PlayerAlcoholState state = getOrCreateState(player.getUUID());
        int stage = state.recordRevoDrink(nowWorldSec, config.revoResetWindowSeconds);
        int stars = Math.clamp(data.stars(), 1, 5);

        if (stage == 1) {
            state.addBac(recipe.alcoholStrength * (0.9 + stars * 0.04));
            level.playSound(null, player.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP,
                    SoundSource.PLAYERS, 0.8f, 1.45f);
            player.sendOverlayMessage(Component.literal("⚡ REVO зарядил тебя! (1/3 — аккуратнее с добавкой)")
                    .withStyle(style -> style.withBold(true).withColor(TextColor.fromRgb(0xFFD15C))));
            return 1;
        }

        if (stage == 2) {
            state.addBac(recipe.alcoholStrength * 1.15);
            // Strip energy buffs from the 1st bottle so the crash hits hard
            player.removeEffect(MobEffects.SPEED);
            player.removeEffect(MobEffects.HASTE);
            player.removeEffect(MobEffects.JUMP_BOOST);
            player.removeEffect(MobEffects.STRENGTH);

            // Brutal crash debuffs: on vanilla clients inflict Nausea II; on mousevs clients let TINY_PLANET shader drive the visual distortion cleanly
            if (!TripEffectService.canReceiveTripPacket(player)) {
                player.addEffect(new MobEffectInstance(MobEffects.NAUSEA, 20 * 45, 1, false, true, true));
            }
            player.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 20 * 25, 1, false, true, true));
            player.addEffect(new MobEffectInstance(MobEffects.HUNGER, 20 * 25, 1, false, true, true));
            player.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 20 * 25, 0, false, true, true));
            player.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, 20 * 3, 0, false, false, true));

            level.playSound(null, player.blockPosition(), SoundEvents.PLAYER_BURP,
                    SoundSource.PLAYERS, 1.0f, 0.55f);
            level.playSound(null, player.blockPosition(), SoundEvents.WARDEN_HEARTBEAT,
                    SoundSource.PLAYERS, 0.9f, 1.2f);

            player.sendOverlayMessage(Component.literal("🤢 ЛЮТАЯ ТОШНОТА от 2-й банки REVO! (2/3 — 3-я УБЬЁТ МГНОВЕННО!)")
                    .withStyle(style -> style.withBold(true).withColor(TextColor.fromRgb(0xFF4D4D))));
            player.sendSystemMessage(Component.literal("⚠ Тебя жёстко мутит после 2-й банки REVO! Третья банка убьёт тебя мгновенно. (Молоко снимет эффект)")
                    .withStyle(style -> style.withColor(TextColor.fromRgb(0xFF6B6B))));
            TripEffectService.applyRevoSecondBottleTrip(player);
            return 2;
        }

        // Stage 3: Instant death!
        state.resetAll();
        ONLINE_STATES.remove(player.getUUID());
        TripEffectService.resetTrip(player, false);

        level.playSound(null, player.blockPosition(), SoundEvents.LIGHTNING_BOLT_THUNDER,
                SoundSource.PLAYERS, 0.9f, 1.2f);
        level.playSound(null, player.blockPosition(), SoundEvents.WITHER_DEATH,
                SoundSource.PLAYERS, 0.65f, 1.35f);

        player.sendOverlayMessage(Component.literal("☠ ПЕРЕДОЗ REVO! Сердце не выдержало 3-ю банку!")
                .withStyle(style -> style.withBold(true).withColor(TextColor.fromRgb(0xFF3333))));

        MinecraftServer server = level.getServer();
        if (server != null && server.getPlayerList() != null) {
            Component deathNotice = Component.literal("☠ ")
                    .withStyle(style -> style.withColor(TextColor.fromRgb(0xFF4D4D)))
                    .append(Component.literal(player.getGameProfile().name())
                            .withStyle(style -> style.withBold(true).withColor(ChatFormatting.WHITE)))
                    .append(Component.literal(" выпил 3-ю банку ")
                            .withStyle(style -> style.withColor(TextColor.fromRgb(0xFF6B6B))))
                    .append(Component.literal("REVO Energy")
                            .withStyle(style -> style.withBold(true).withColor(TextColor.fromRgb(0xE63946))))
                    .append(Component.literal(" и мгновенно отъехал!")
                            .withStyle(style -> style.withColor(TextColor.fromRgb(0xFF6B6B))));
            server.getPlayerList().broadcastSystemMessage(deathNotice, false);
        }

        player.kill(level);
        return 3;
    }

    public static boolean hasTrackedState(UUID playerId) {
        return ONLINE_STATES.containsKey(playerId);
    }

    public static PlayerAlcoholState getOrCreateState(UUID playerId) {
        return ONLINE_STATES.computeIfAbsent(playerId, id -> new PlayerAlcoholState());
    }

    public static PlayerAlcoholState getStateSnapshot(UUID playerId) {
        return ONLINE_STATES.getOrDefault(playerId, new PlayerAlcoholState());
    }

    /**
     * Called from LivingEntityMixin when a ServerPlayer finishes consuming an item (food/milk/cure).
     */
    public static void onPlayerConsumedItem(ServerPlayer player, ItemStack stack) {
        if (stack.isEmpty() || stack.is(BrewItems.BREW_DRINK)) {
            return;
        }

        TavernBrewConfig config = ConfigManager.getConfig();
        boolean isMilkOrCure = stack.is(Items.MILK_BUCKET) || stack.is(BrewTags.HANGOVER_CURE);
        boolean isSoberingSnack = stack.is(BrewTags.SOBERING_FOOD);
        var foodProps = stack.get(DataComponents.FOOD);
        boolean isHeartySnack = foodProps != null && foodProps.nutrition() >= config.tripResetFoodMinNutrition;

        if (isMilkOrCure || isSoberingSnack || isHeartySnack) {
            if (TripEffectService.hasActiveTrip(player.getUUID())) {
                TripEffectService.resetTrip(player, false);
            }
        }

        PlayerAlcoholState state = ONLINE_STATES.get(player.getUUID());
        if (state == null || state.isEmpty()) {
            return;
        }

        if (isMilkOrCure) {
            boolean hadHangover = state.isHangoverActive();
            boolean hadRevo = state.getRevoCount() > 0;
            state.cureHangover(config.hangoverCureBacReduction);
            if (hadHangover || hadRevo) {
                player.removeEffect(MobEffects.SLOWNESS);
                player.removeEffect(MobEffects.NAUSEA);
                player.sendOverlayMessage(Component.literal(hadRevo ? "Похмелье и эффект REVO сняты!" : "Похмелье снято!")
                        .withStyle(ChatFormatting.GREEN));
            }
        } else if (isSoberingSnack) {
            state.reduceBac(config.soberingFoodBacReduction);
        } else if (foodProps != null) {
            state.reduceBac(config.foodBacReduction);
        }

        if (state.isEmpty()) {
            ONLINE_STATES.remove(player.getUUID());
        }
    }

    private static void onServerTick(MinecraftServer server) {
        tickCounter++;
        if (tickCounter < TICK_INTERVAL) {
            return;
        }
        tickCounter = 0;

        if (ONLINE_STATES.isEmpty()) {
            return;
        }

        TavernBrewConfig config = ConfigManager.getConfig();
        long nowWorldSec = BarrelAgingHelper.currentWorldSeconds(server.overworld());
        // MSPT guard: skip decorative particles and walking sway if server tick > 35 ms
        boolean skipDecoratives = server.getCurrentSmoothedTickTime() > config.msptGuardThreshold;

        Iterator<Map.Entry<UUID, PlayerAlcoholState>> it = ONLINE_STATES.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, PlayerAlcoholState> entry = it.next();
            PlayerAlcoholState state = entry.getValue();
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null) {
                it.remove();
                continue;
            }

            // Clear hangover active flag once slowness expires
            if (state.isHangoverActive() && !player.hasEffect(MobEffects.SLOWNESS)) {
                state.setHangoverActive(false);
            }

            state.pruneExpiredRevo(nowWorldSec, config.revoResetWindowSeconds);
            state.reduceBac(config.bacDecayPerInterval);
            if (state.isEmpty()) {
                it.remove();
                continue;
            }

            PlayerAlcoholState.Stage stage = state.getStage(config);
            applyStageEffects(player, state, stage, config, skipDecoratives);
        }
    }

    private static void applyStageEffects(
            ServerPlayer player,
            PlayerAlcoholState state,
            PlayerAlcoholState.Stage stage,
            TavernBrewConfig config,
            boolean skipDecoratives
    ) {
        ServerLevel level = player.level();
        var random = ThreadLocalRandom.current();
        switch (stage) {
            case SOBER -> {
                // No effects
            }
            case TIPSY -> {
                if (!skipDecoratives && random.nextDouble() < 0.45) {
                    level.sendParticles(ParticleTypes.BUBBLE_POP,
                            player.getX(), player.getY() + 1.8, player.getZ(),
                            3, 0.25, 0.15, 0.25, 0.01);
                }
            }
            case DRUNK -> {
                if (!skipDecoratives) {
                    if (random.nextDouble() < 0.35) {
                        level.playSound(null, player.blockPosition(), SoundEvents.PLAYER_BURP,
                                SoundSource.PLAYERS, 0.5f, 0.9f + random.nextFloat() * 0.25f);
                    }
                    if (config.enableWalkingSway && player.onGround()
                            && player.getDeltaMovement().horizontalDistanceSqr() > 0.002) {
                        double swayX = (random.nextDouble() - 0.5) * 0.14;
                        double swayZ = (random.nextDouble() - 0.5) * 0.14;
                        Vec3 vel = player.getDeltaMovement().add(swayX, 0.0, swayZ);
                        player.setDeltaMovement(vel);
                        player.connection.send(new ClientboundSetEntityMotionPacket(player.getId(), vel));
                    }
                }
            }
            case WASTED -> {
                double negMult = state.getNegativeEffectMultiplier();
                int slowTicks = Math.max(40, (int) Math.round(20 * 8 * negMult));
                if (TripEffectService.canReceiveTripPacket(player)) {
                    TripEffectService.sustainWastedSway(player);
                } else {
                    int nauseaTicks = Math.max(40, (int) Math.round(20 * 12 * negMult));
                    player.addEffect(new MobEffectInstance(MobEffects.NAUSEA, nauseaTicks, 0, false, false, true));
                }
                player.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, slowTicks, 0, false, false, true));
                if (!skipDecoratives && random.nextDouble() < 0.4) {
                    level.playSound(null, player.blockPosition(), SoundEvents.PLAYER_BURP,
                            SoundSource.PLAYERS, 0.7f, 0.8f);
                }
            }
        }
    }
}
