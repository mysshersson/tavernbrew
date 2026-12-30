package com.tavernbrew.network;

import com.tavernbrew.aging.AgeTier;
import com.tavernbrew.component.BrewData;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.config.TavernBrewConfig;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates S2C brewing:trip_effect packets for mousevs clients, vanilla client fallbacks,
 * periodic astral portal particles, and instant safe reset on milk/snack/combat damage/death.
 */
public final class TripEffectService {
    private static final int PARTICLE_TICK_INTERVAL = 10; // 0.5s only while someone is actively tripping

    private record ActiveTrip(String mode, long expiresGameTick, boolean vanillaFallback) {
        boolean isAstral() {
            return TripEffectPayload.MODE_ASTRAL_PLANET.equals(mode);
        }

        boolean isPsychedelic() {
            return TripEffectPayload.MODE_TINY_PLANET.equals(mode) || isAstral();
        }
    }

    private static final Map<UUID, ActiveTrip> ACTIVE_TRIPS = new ConcurrentHashMap<>();
    private static int tickCounter = 0;

    private TripEffectService() {
    }

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(TripEffectPayload.ID, TripEffectPayload.CODEC);

        // Combat damage from a mob or player immediately snaps the player back to reality
        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamageTaken, damageTaken, blocked) -> {
            if (entity instanceof ServerPlayer player
                    && damageTaken > 0.0f
                    && source.getEntity() instanceof LivingEntity) {
                if (ACTIVE_TRIPS.containsKey(player.getUUID())) {
                    resetTrip(player, true);
                }
            }
        });

        // Reset on death
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer player) {
                resetTrip(player, false);
            }
        });

        // Evict on disconnect
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                ACTIVE_TRIPS.remove(handler.getPlayer().getUUID()));

        // Clear on server stop
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            ACTIVE_TRIPS.clear();
            tickCounter = 0;
        });

        // Lightweight particle & expiry ticker (no-op when ACTIVE_TRIPS is empty)
        ServerTickEvents.END_SERVER_TICK.register(TripEffectService::onServerTick);
    }

    public static boolean hasActiveTrip(UUID playerId) {
        return ACTIVE_TRIPS.containsKey(playerId);
    }

    public static @Nullable String getActiveTripMode(UUID playerId) {
        ActiveTrip trip = ACTIVE_TRIPS.get(playerId);
        return trip != null ? trip.mode() : null;
    }

    public static boolean hasVanillaDrunkChatBoost(UUID playerId) {
        ActiveTrip trip = ACTIVE_TRIPS.get(playerId);
        return trip != null && trip.vanillaFallback();
    }

    /**
     * Triggers an intense spherical trip effect on the 2nd bottle of REVO Energy ("лютая тошнота").
     */
    public static void applyRevoSecondBottleTrip(ServerPlayer player) {
        sendTrip(player, TripEffectPayload.MODE_TINY_PLANET, 0.95f, 0.55f, 500, 30);
    }

    /**
     * Computes and triggers the appropriate trip effect (or vanilla fallback) after drinking a BrewDrinkItem:
     * - SCORCHED / Vintage+ PSYCHEDELIC: full-intensity astral planet trip (TINY_PLANET 1.0 + Slowness + portal particles)
     * - Jagermeister, Frost Tincture, Whiskey & very strong spirits (strength >= 35), PSYCHEDELIC, or WASTED BAC: TINY_PLANET
     * - Medium-strong drinks (strength >= 22) or DRUNK BAC (>= 40): SWAY
     */
    public static void applyDrinkTrip(
            ServerPlayer player,
            BrewData data,
            @Nullable BrewRecipe recipe,
            double resultingBac,
            double negativeEffectMultiplier
    ) {
        if (data == null || data.isSlop()) {
            return;
        }
        TavernBrewConfig config = ConfigManager.getConfig();
        AgeTier tier = data.resolvedAgeTier();
        boolean scorched = data.isScorched();
        boolean psychedelic = data.isPsychedelic() || (recipe != null && recipe.psychedelic);
        int strength = recipe != null ? recipe.alcoholStrength : 0;
        String recipeId = data.recipeId() != null ? data.recipeId() : "";
        double negScale = Math.clamp(negativeEffectMultiplier, 0.5, 1.5);

        // 1. Extreme astral trip: SCORCHED ("Адский самогон") or Vintage/Grand Reserve PSYCHEDELIC
        if (scorched || (psychedelic && (tier == AgeTier.VINTAGE || tier == AgeTier.GRAND_RESERVE))) {
            int durationTicks = tier == AgeTier.GRAND_RESERVE ? 500 : (scorched ? 440 : 400);
            sendTrip(player, TripEffectPayload.MODE_ASTRAL_PLANET, 1.0f, 0.45f, durationTicks, 40);
            return;
        }

        // 2. Psychedelic drinks (Crimson Nectar / Crimson or Warped Nether barrel aging)
        if (psychedelic) {
            float intensity = tier == AgeTier.AGED ? 0.92f : 0.80f;
            int durationTicks = tier == AgeTier.AGED ? 400 : 320;
            sendTrip(player, TripEffectPayload.MODE_TINY_PLANET, intensity, 0.35f, durationTicks, 35);
            return;
        }

        // 3. Particularly strong spirits (Jagermeister, Frost Tincture, Whiskey, or any >= 35% alcohol drink)
        boolean isVeryStrongSpirit = strength >= 35
                || "jagermeister".equals(recipeId)
                || "frost_tincture".equals(recipeId)
                || "whiskey".equals(recipeId);
        if (isVeryStrongSpirit || resultingBac >= config.wastedThreshold) {
            float baseIntensity = strength >= 38 ? 0.90f : (strength >= 35 ? 0.82f : 0.78f);
            if (tier == AgeTier.VINTAGE || tier == AgeTier.GRAND_RESERVE || resultingBac >= config.wastedThreshold) {
                baseIntensity = Math.min(1.0f, baseIntensity + 0.12f);
            }
            int durationTicks = (int) Math.round(380.0 * negScale); // ~19 sec (reduced 25% if crystal pure)
            sendTrip(player, TripEffectPayload.MODE_TINY_PLANET, baseIntensity, 0.38f, Math.max(180, durationTicks), 35);
            return;
        }

        // 4. Strong intoxication (BAC >= 40) or moderately strong drinks (strength >= 22, e.g., Mead/Dark Beer) -> SWAY
        if (resultingBac >= config.drunkThreshold || strength >= 22) {
            float intensity = (float) Math.clamp(0.45 + Math.max(0.0, (resultingBac - 20.0) / 100.0) * 0.45, 0.45, 0.80);
            int baseDuration = (int) Math.round(280.0 * negScale);
            sendTrip(player, TripEffectPayload.MODE_SWAY, intensity, 1.20f, Math.max(120, baseDuration), 30);
        }
    }

    /**
     * Sends a 5-field brewing:trip_effect packet synchronized with mousevs-1.0.0,
     * or applies vanilla visual/effect fallbacks cleanly when mousevs is not installed.
     *
     * @return true if the client supports mousevs (brewing:trip_effect channel), false if vanilla fallback was used.
     */
    public static boolean sendTrip(
            ServerPlayer player,
            String mode,
            float intensity,
            float rollSpeed,
            int durationTicks,
            int fadeTicks
    ) {
        String normalizedMode = mode != null ? mode.trim().toUpperCase() : TripEffectPayload.MODE_NONE;
        if (TripEffectPayload.MODE_NONE.equals(normalizedMode) || durationTicks <= 0 || intensity <= 0.0f) {
            resetTrip(player, false);
            return canReceiveTripPacket(player);
        }

        float clampedIntensity = Math.clamp(intensity, 0.0f, 1.0f);
        int safeFade = Math.max(0, fadeTicks);
        String wireMode = TripEffectPayload.toClientWireMode(normalizedMode);

        boolean hasClientMod = canReceiveTripPacket(player);
        ServerLevel level = player.level();
        long expiresAt = level.getGameTime() + durationTicks;

        if (hasClientMod) {
            TripEffectPayload payload = new TripEffectPayload(
                    wireMode,
                    clampedIntensity,
                    rollSpeed,
                    durationTicks,
                    safeFade
            );
            ServerPlayNetworking.send(player, payload);
            ACTIVE_TRIPS.put(player.getUUID(), new ActiveTrip(normalizedMode, expiresAt, false));

            if (TripEffectPayload.MODE_ASTRAL_PLANET.equals(normalizedMode)) {
                player.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, durationTicks, 0, false, true, true));
                spawnAstralParticles(level, player);
                player.sendOverlayMessage(Component.literal("✦ Сознание улетает в астрал...")
                        .withStyle(style -> style.withColor(TextColor.fromRgb(0xC77DFF))));
            }
            return true;
        }

        // Pure vanilla client fallback — zero errors or disconnects
        ACTIVE_TRIPS.put(player.getUUID(), new ActiveTrip(normalizedMode, expiresAt, true));
        int nauseaAmp = TripEffectPayload.MODE_ASTRAL_PLANET.equals(normalizedMode) ? 1 : 0;
        int nauseaTicks = Math.min(durationTicks, TripEffectPayload.MODE_SWAY.equals(normalizedMode) ? 160 : durationTicks);
        player.addEffect(new MobEffectInstance(MobEffects.NAUSEA, Math.max(60, nauseaTicks), nauseaAmp, false, true, true));

        if (TripEffectPayload.MODE_ASTRAL_PLANET.equals(normalizedMode)) {
            player.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, durationTicks, 0, false, true, true));
            spawnAstralParticles(level, player);
            player.sendOverlayMessage(Component.literal("✦ Реальность плывёт... (астральный трип)")
                    .withStyle(style -> style.withColor(TextColor.fromRgb(0xC77DFF))));
        } else if (TripEffectPayload.MODE_TINY_PLANET.equals(normalizedMode)) {
            spawnPsychedelicParticles(level, player);
        }
        return false;
    }

    /**
     * Immediately and safely resets any active trip effect on both mousevs and vanilla clients.
     */
    public static void resetTrip(ServerPlayer player, boolean notifySnappedOut) {
        ActiveTrip removed = ACTIVE_TRIPS.remove(player.getUUID());
        if (canReceiveTripPacket(player)) {
            ServerPlayNetworking.send(player, TripEffectPayload.resetPayload());
        }
        if (removed != null) {
            if (removed.isAstral()) {
                player.removeEffect(MobEffects.SLOWNESS);
            }
            if (removed.vanillaFallback()) {
                player.removeEffect(MobEffects.NAUSEA);
            }
            if (notifySnappedOut) {
                player.sendOverlayMessage(Component.literal("⚡ Резкий удар привёл тебя в чувство!")
                        .withStyle(ChatFormatting.YELLOW));
            }
        }
    }

    public static boolean canReceiveTripPacket(ServerPlayer player) {
        if (player == null || player.connection == null) {
            return false;
        }
        try {
            return ServerPlayNetworking.canSend(player, TripEffectPayload.ID);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void onServerTick(MinecraftServer server) {
        tickCounter++;
        if (tickCounter < PARTICLE_TICK_INTERVAL) {
            return;
        }
        tickCounter = 0;

        if (ACTIVE_TRIPS.isEmpty()) {
            return;
        }

        boolean skipParticles = server.getCurrentSmoothedTickTime() > ConfigManager.getConfig().msptGuardThreshold;
        Iterator<Map.Entry<UUID, ActiveTrip>> it = ACTIVE_TRIPS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, ActiveTrip> entry = it.next();
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null || !player.isAlive()) {
                it.remove();
                continue;
            }
            ActiveTrip trip = entry.getValue();
            ServerLevel level = player.level();
            if (level.getGameTime() >= trip.expiresGameTick()) {
                it.remove();
                continue;
            }
            if (!skipParticles) {
                if (trip.isAstral()) {
                    spawnAstralParticles(level, player);
                } else if (trip.vanillaFallback() && trip.isPsychedelic()) {
                    spawnPsychedelicParticles(level, player);
                }
            }
        }
    }

    private static void spawnAstralParticles(ServerLevel level, ServerPlayer player) {
        level.sendParticles(ParticleTypes.PORTAL,
                player.getX(), player.getY() + 1.0, player.getZ(),
                10, 0.45, 0.65, 0.45, 0.15);
        level.sendParticles(ParticleTypes.REVERSE_PORTAL,
                player.getX(), player.getY() + 1.2, player.getZ(),
                4, 0.35, 0.45, 0.35, 0.04);
    }

    private static void spawnPsychedelicParticles(ServerLevel level, ServerPlayer player) {
        level.sendParticles(ParticleTypes.PORTAL,
                player.getX(), player.getY() + 1.0, player.getZ(),
                6, 0.35, 0.5, 0.35, 0.08);
        level.sendParticles(ParticleTypes.CRIMSON_SPORE,
                player.getX(), player.getY() + 1.2, player.getZ(),
                4, 0.4, 0.4, 0.4, 0.02);
    }
}
