package com.tavernbrew.network;

import com.tavernbrew.TavernBrewMod;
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
 * periodic astral & Bifrost particles, and instant safe reset on milk/snack/combat damage/death.
 */
public final class TripEffectService {
    private static final int PARTICLE_TICK_INTERVAL = 10; // 0.5s only while someone is actively tripping

    private record ActiveTrip(String mode, long expiresGameTick, boolean vanillaFallback, boolean bifrostInfused) {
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
            if (ACTIVE_TRIPS.isEmpty()) {
                return;
            }
            if (entity instanceof ServerPlayer player
                    && damageTaken > 0.0f
                    && source.getEntity() instanceof LivingEntity
                    && ACTIVE_TRIPS.containsKey(player.getUUID())) {
                resetTrip(player, true);
            }
        });

        // Reset on death (skip sending network packet when player was not tripping)
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer player && ACTIVE_TRIPS.containsKey(player.getUUID())) {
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
        sendTrip(player, TripEffectPayload.MODE_TINY_PLANET, 0.95f, 0.55f, 500, 40, 0.0f, false);
    }

    /**
     * Computes and triggers the appropriate trip effect (or vanilla fallback) after drinking a BrewDrinkItem:
     * - SCORCHED / Vintage+ PSYCHEDELIC: ASTRAL_PLANET (intensity 1.0, 300..500 ticks, maxAltitude 160..175) + Slowness I + portal particles
     * - PSYCHEDELIC (FRESH/AGED): TINY_PLANET (0.75..0.95), boosted when bifrostInfused
     * - Jagermeister, Frost Tincture, Whiskey & very strong spirits (strength >= 35) or WASTED BAC: TINY_PLANET
     * - Strong intoxication (BAC >= 40) or moderately strong drinks (strength >= 22): SWAY (0.4..0.7)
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
        boolean bifrost = data.isBifrostInfused();
        int strength = recipe != null ? recipe.alcoholStrength : 0;
        String recipeId = data.recipeId() != null ? data.recipeId() : "";
        double negScale = Math.clamp(negativeEffectMultiplier, 0.5, 1.5);

        // 1. Extreme astral trip: SCORCHED ("Адский самогон") or Vintage/Grand Reserve PSYCHEDELIC
        if (scorched || (psychedelic && (tier == AgeTier.VINTAGE || tier == AgeTier.GRAND_RESERVE))) {
            int baseDuration = tier == AgeTier.GRAND_RESERVE ? 460 : (scorched ? 420 : 360);
            int durationTicks = bifrost ? Math.min(500, (int) Math.round(baseDuration * 1.15)) : baseDuration;
            float maxAlt = bifrost ? 175.0f : 160.0f;
            sendTrip(player, TripEffectPayload.MODE_ASTRAL_PLANET, 1.0f, 0.45f, durationTicks, 50, maxAlt, bifrost);
            return;
        }

        // 2. Psychedelic drinks (Crimson Nectar / Crimson or Warped Nether barrel aging)
        if (psychedelic) {
            float intensity = tier == AgeTier.AGED ? 0.90f : 0.75f;
            int durationTicks = tier == AgeTier.AGED ? 360 : 280;
            if (bifrost) {
                intensity = Math.min(1.0f, intensity + 0.08f);
                durationTicks = (int) Math.round(durationTicks * 1.20);
            }
            sendTrip(player, TripEffectPayload.MODE_TINY_PLANET, intensity, 0.35f, durationTicks, 45, 0.0f, bifrost);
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
                baseIntensity = Math.min(1.0f, baseIntensity + 0.10f);
            }
            int durationTicks = (int) Math.round(360.0 * negScale);
            sendTrip(player, TripEffectPayload.MODE_TINY_PLANET, baseIntensity, 0.38f, Math.max(180, durationTicks), 45, 0.0f, bifrost);
            return;
        }

        // 4. Strong intoxication (BAC >= drunkThreshold - 5) or moderately strong drinks (strength >= 22) -> SWAY (0.4..0.7)
        double swayBacThreshold = Math.max(25.0, config.drunkThreshold - 5.0);
        if (resultingBac >= swayBacThreshold || strength >= 22) {
            float intensity = (float) Math.clamp(0.4 + Math.max(0.0, (resultingBac - swayBacThreshold) / 100.0) * 0.5, 0.4, 0.7);
            int baseDuration = (int) Math.round(260.0 * negScale);
            sendTrip(player, TripEffectPayload.MODE_SWAY, intensity, 0.85f, Math.max(120, baseDuration), 40, 0.0f, bifrost);
        } else if (bifrost && !canReceiveTripPacket(player)) {
            // Subtle Bifrost shimmer particles on vanilla client even on light drinks
            spawnBifrostParticles(player.level(), player);
        }
    }

    /**
     * Sustains a smooth mousevs SWAY effect while BAC is in WASTED stage instead of piling vanilla nausea on top.
     */
    public static void sustainWastedSway(ServerPlayer player) {
        if (!canReceiveTripPacket(player) || hasActiveTrip(player.getUUID())) {
            return;
        }
        sendTrip(player, TripEffectPayload.MODE_SWAY, 0.68f, 0.90f, 160, 30, 0.0f, false);
    }

    public static boolean sendTrip(
            ServerPlayer player,
            String mode,
            float intensity,
            float rollSpeed,
            int durationTicks,
            int fadeTicks,
            float maxAltitude
    ) {
        return sendTrip(player, mode, intensity, rollSpeed, durationTicks, fadeTicks, maxAltitude, false);
    }

    /**
     * Sends a 6-field brewing:trip_effect packet to mousevs clients,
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
            int fadeTicks,
            float maxAltitude,
            boolean bifrostInfused
    ) {
        String normalizedMode = mode != null ? mode.trim().toUpperCase() : TripEffectPayload.MODE_NONE;
        if (TripEffectPayload.MODE_NONE.equals(normalizedMode) || durationTicks <= 0 || intensity <= 0.0f) {
            resetTrip(player, false);
            return canReceiveTripPacket(player);
        }

        float clampedIntensity = Math.clamp(intensity, 0.0f, 1.0f);
        float clampedAltitude = TripEffectPayload.MODE_ASTRAL_PLANET.equals(normalizedMode)
                ? Math.clamp(maxAltitude > 0.0f ? maxAltitude : 160.0f, 140.0f, 180.0f)
                : 0.0f;
        int safeFade = Math.max(0, fadeTicks);

        boolean hasClientMod = canReceiveTripPacket(player);
        ServerLevel level = player.level();
        long expiresAt = level.getGameTime() + durationTicks;

        if (hasClientMod) {
            TripEffectPayload payload = new TripEffectPayload(
                    normalizedMode,
                    clampedIntensity,
                    rollSpeed,
                    durationTicks,
                    safeFade,
                    clampedAltitude
            );
            ServerPlayNetworking.send(player, payload);
            ACTIVE_TRIPS.put(player.getUUID(), new ActiveTrip(normalizedMode, expiresAt, false, bifrostInfused));

            if (TripEffectPayload.MODE_ASTRAL_PLANET.equals(normalizedMode)) {
                player.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, durationTicks, 0, false, true, true));
                spawnAstralParticles(level, player);
                player.sendOverlayMessage(Component.literal("✦ Сознание улетает в астрал...")
                        .withStyle(style -> style.withColor(TextColor.fromRgb(0xC77DFF))));
            }
            if (bifrostInfused) {
                spawnBifrostParticles(level, player);
            }
            return true;
        }

        // Pure vanilla client fallback — zero errors or disconnects
        ACTIVE_TRIPS.put(player.getUUID(), new ActiveTrip(normalizedMode, expiresAt, true, bifrostInfused));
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
        if (bifrostInfused) {
            spawnBifrostParticles(level, player);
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

    public record ClientTripStatus(
            boolean supportsMouseVs,
            int sendableChannelCount,
            @Nullable String activeMode,
            boolean vanillaFallback,
            long remainingSeconds
    ) {}

    public static ClientTripStatus inspectClientStatus(ServerPlayer player) {
        boolean supports = canReceiveTripPacket(player);
        int channelCount = 0;
        if (player != null && player.connection != null) {
            try {
                channelCount = ServerPlayNetworking.getSendable(player).size();
            } catch (Exception ignored) {
                channelCount = 0;
            }
        }
        ActiveTrip trip = player != null ? ACTIVE_TRIPS.get(player.getUUID()) : null;
        long remSec = 0L;
        if (trip != null && player != null) {
            long remTicks = Math.max(0L, trip.expiresGameTick() - player.level().getGameTime());
            remSec = Math.round(remTicks / 20.0);
        }
        return new ClientTripStatus(
                supports,
                channelCount,
                trip != null ? trip.mode() : null,
                trip != null && trip.vanillaFallback(),
                remSec
        );
    }

    public static boolean canReceiveTripPacket(ServerPlayer player) {
        if (player == null || player.connection == null) {
            return false;
        }
        try {
            return ServerPlayNetworking.canSend(player, TripEffectPayload.ID);
        } catch (Exception e) {
            TavernBrewMod.LOGGER.warn("Failed to check brewing:trip_effect channel support for {}",
                    player.getGameProfile().name(), e);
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
                if (trip.bifrostInfused()) {
                    spawnBifrostParticles(level, player);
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

    private static void spawnBifrostParticles(ServerLevel level, ServerPlayer player) {
        level.sendParticles(ParticleTypes.END_ROD,
                player.getX(), player.getY() + 1.2, player.getZ(),
                4, 0.35, 0.5, 0.35, 0.02);
        level.sendParticles(ParticleTypes.SNOWFLAKE,
                player.getX(), player.getY() + 1.1, player.getZ(),
                5, 0.4, 0.45, 0.4, 0.02);
    }
}
