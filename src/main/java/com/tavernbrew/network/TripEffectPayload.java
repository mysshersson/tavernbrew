package com.tavernbrew.network;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * S2C CustomPayload for the mousevs client mod trip shader contract.
 * Exact channel ID: brewing:trip_effect
 * Exact field order:
 * 1. String mode ("NONE", "SWAY", "DOUBLE_VISION", "FROST_TUNNEL", "FEVER_DREAM", "NEON_OVERDRIVE", "KALEIDOSCOPE", "TINY_PLANET", "ASTRAL_PLANET")
 * 2. float intensity (0.0f..1.0f)
 * 3. float rollSpeed (0.2f..1.4f)
 * 4. int durationTicks
 * 5. int fadeTicks (20..60)
 * 6. float maxAltitude (140.0f..180.0f for ASTRAL_PLANET, 0.0f otherwise)
 */
public record TripEffectPayload(
        String mode,
        float intensity,
        float rollSpeed,
        int durationTicks,
        int fadeTicks,
        float maxAltitude
) implements CustomPacketPayload {
    public static final String MODE_NONE = "NONE";
    public static final String MODE_SWAY = "SWAY";
    public static final String MODE_DOUBLE_VISION = "DOUBLE_VISION";
    public static final String MODE_FROST_TUNNEL = "FROST_TUNNEL";
    public static final String MODE_FEVER_DREAM = "FEVER_DREAM";
    public static final String MODE_NEON_OVERDRIVE = "NEON_OVERDRIVE";
    public static final String MODE_KALEIDOSCOPE = "KALEIDOSCOPE";
    public static final String MODE_TINY_PLANET = "TINY_PLANET";
    public static final String MODE_ASTRAL_PLANET = "ASTRAL_PLANET";

    public static final Type<TripEffectPayload> ID =
            new Type<>(Identifier.fromNamespaceAndPath("brewing", "trip_effect"));

    public static final StreamCodec<ByteBuf, TripEffectPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, TripEffectPayload::mode,
            ByteBufCodecs.FLOAT, TripEffectPayload::intensity,
            ByteBufCodecs.FLOAT, TripEffectPayload::rollSpeed,
            ByteBufCodecs.INT, TripEffectPayload::durationTicks,
            ByteBufCodecs.INT, TripEffectPayload::fadeTicks,
            ByteBufCodecs.FLOAT, TripEffectPayload::maxAltitude,
            TripEffectPayload::new
    );

    public static TripEffectPayload resetPayload() {
        return new TripEffectPayload(MODE_NONE, 0.0f, 0.0f, 0, 20, 0.0f);
    }

    @Override
    public Type<TripEffectPayload> type() {
        return ID;
    }
}
