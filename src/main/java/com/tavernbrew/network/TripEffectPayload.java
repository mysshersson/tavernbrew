package com.tavernbrew.network;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * S2C CustomPayload synchronized with the mousevs client mod.
 * Exact channel ID: brewing:trip_effect
 * Exact field order: mode, intensity, rollSpeed, durationTicks, fadeTicks, maxAltitude.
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
