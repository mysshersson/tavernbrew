package com.tavernbrew.alcohol;

import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.config.TavernBrewConfig;
import com.tavernbrew.item.BrewDrinkItem;
import com.tavernbrew.item.BrewItems;
import net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageDecoratorEvent;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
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
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class AlcoholManager {
    private static final int TICK_INTERVAL = 120; // 6 seconds
    private static final Map<UUID, PlayerAlcoholState> ONLINE_STATES = new ConcurrentHashMap<>();
    private static final Random RANDOM = new Random();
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
                // Slightly higher alcohol hit for better quality/aged drinks
                bacGain = ctx.recipe().alcoholStrength * (0.9 + stars * 0.04);
            }
            PlayerAlcoholState state = getOrCreateState(player.getUUID());
            state.addBac(bacGain);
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

        // Chat slurring for drunk players (BAC >= 40)
        ServerMessageDecoratorEvent.EVENT.register(ServerMessageDecoratorEvent.CONTENT_PHASE, (sender, message) -> {
            if (sender == null || message == null) {
                return message;
            }
            TavernBrewConfig config = ConfigManager.getConfig();
            if (!config.enableChatSlur) {
                return message;
            }
            PlayerAlcoholState state = ONLINE_STATES.get(sender.getUUID());
            if (state == null || state.getBac() < config.drunkThreshold) {
                return message;
            }
            String slurred = ChatSlurEngine.slur(message.getString(), state.getBac(), config.drunkThreshold, RANDOM);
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
                    int durationTicks = Math.max(20, ConfigManager.getConfig().hangoverDurationSeconds * 20);
                    player.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, durationTicks, 0));
                    player.sendOverlayMessage(Component.literal("Вы проснулись с похмельем... Поможет молоко или закуска.")
                            .withStyle(ChatFormatting.YELLOW));
                }
            }
        });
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
        PlayerAlcoholState state = ONLINE_STATES.get(player.getUUID());
        if (state == null || state.isEmpty()) {
            return;
        }

        TavernBrewConfig config = ConfigManager.getConfig();
        if (stack.is(Items.MILK_BUCKET) || stack.is(BrewTags.HANGOVER_CURE)) {
            boolean hadHangover = state.isHangoverActive();
            state.cureHangover(config.hangoverCureBacReduction);
            if (hadHangover) {
                player.removeEffect(MobEffects.SLOWNESS);
                player.sendOverlayMessage(Component.literal("Похмелье снято!")
                        .withStyle(ChatFormatting.GREEN));
            }
        } else if (stack.is(BrewTags.SOBERING_FOOD)) {
            state.reduceBac(config.soberingFoodBacReduction);
        } else if (stack.has(DataComponents.FOOD)) {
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

            state.reduceBac(config.bacDecayPerInterval);
            if (state.isEmpty()) {
                it.remove();
                continue;
            }

            PlayerAlcoholState.Stage stage = state.getStage(config);
            applyStageEffects(player, stage, config, skipDecoratives);
        }
    }

    private static void applyStageEffects(
            ServerPlayer player,
            PlayerAlcoholState.Stage stage,
            TavernBrewConfig config,
            boolean skipDecoratives
    ) {
        ServerLevel level = player.level();
        switch (stage) {
            case SOBER -> {
                // No effects
            }
            case TIPSY -> {
                if (!skipDecoratives && RANDOM.nextDouble() < 0.45) {
                    level.sendParticles(ParticleTypes.BUBBLE_POP,
                            player.getX(), player.getY() + 1.8, player.getZ(),
                            3, 0.25, 0.15, 0.25, 0.01);
                }
            }
            case DRUNK -> {
                if (!skipDecoratives) {
                    if (RANDOM.nextDouble() < 0.35) {
                        level.playSound(null, player.blockPosition(), SoundEvents.PLAYER_BURP,
                                SoundSource.PLAYERS, 0.5f, 0.9f + RANDOM.nextFloat() * 0.25f);
                    }
                    if (config.enableWalkingSway && player.onGround()
                            && player.getDeltaMovement().horizontalDistanceSqr() > 0.002) {
                        double swayX = (RANDOM.nextDouble() - 0.5) * 0.14;
                        double swayZ = (RANDOM.nextDouble() - 0.5) * 0.14;
                        Vec3 vel = player.getDeltaMovement().add(swayX, 0.0, swayZ);
                        player.setDeltaMovement(vel);
                        player.connection.send(new ClientboundSetEntityMotionPacket(player.getId(), vel));
                    }
                }
            }
            case WASTED -> {
                player.addEffect(new MobEffectInstance(MobEffects.NAUSEA, 20 * 12, 0, false, false, true));
                player.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 20 * 8, 0, false, false, true));
                if (!skipDecoratives && RANDOM.nextDouble() < 0.4) {
                    level.playSound(null, player.blockPosition(), SoundEvents.PLAYER_BURP,
                            SoundSource.PLAYERS, 0.7f, 0.8f);
                }
            }
        }
    }
}
