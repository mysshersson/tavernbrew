package com.tavernbrew.network;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * S2C CustomPayload strictly synchronized byte-for-byte with mousevs (TripClient.Payload).
 * Exact channel ID: brewing:trip_effect
 * Exact wire fields: STRING_UTF8 mode, FLOAT intensity, FLOAT rollSpeed, INT durationTicks, INT fadeTicks.
 * Supported client wire modes: "NONE", "SWAY", "TINY_PLANET".
 */
public record TripEffectPayload(
        String mode,
        float intensity,
        float rollSpeed,
        int durationTicks,
        int fadeTicks
) implements CustomPacketPayload {
    public static final String MODE_NONE = "NONE";
    public static final String MODE_SWAY = "SWAY";
    public static final String MODE_TINY_PLANET = "TINY_PLANET";
    /**
     * Server-side astral intensity preset (Slowness I + portal particles);
     * mapped on the wire to MODE_TINY_PLANET so mousevs-1.0.0 renders the full spherical shader.
     */
    public static final String MODE_ASTRAL_PLANET = "ASTRAL_PLANET";

    public static final Type<TripEffectPayload> ID =
            new Type<>(Identifier.fromNamespaceAndPath("brewing", "trip_effect"));

    public static final StreamCodec<ByteBuf, TripEffectPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, TripEffectPayload::mode,
            ByteBufCodecs.FLOAT, TripEffectPayload::intensity,
            ByteBufCodecs.FLOAT, TripEffectPayload::rollSpeed,
            ByteBufCodecs.INT, TripEffectPayload::durationTicks,
            ByteBufCodecs.INT, TripEffectPayload::fadeTicks,
            TripEffectPayload::new
    );

    public static TripEffectPayload resetPayload() {
        return new TripEffectPayload(MODE_NONE, 0.0f, 0.0f, 0, 20);
    }

    /**
     * Converts server-side mode presets into the exact enum names accepted by mousevs TripEffectManager.Mode.
     */
    public static String toClientWireMode(String serverMode) {
        if (serverMode == null) {
            return MODE_NONE;
        }
        return switch (serverMode.trim().toUpperCase()) {
            case MODE_SWAY -> MODE_SWAY;
            case MODE_TINY_PLANET, MODE_ASTRAL_PLANET -> MODE_TINY_PLANET;
            default -> MODE_NONE;
        };
    }

    @Override
    public Type<TripEffectPayload> type() {
        return ID;
    }
}
