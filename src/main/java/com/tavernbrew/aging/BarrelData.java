package com.tavernbrew.aging;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.tavernbrew.TavernBrewMod;
import net.minecraft.resources.Identifier;

import java.util.UUID;

/**
 * Immutable zero-tick batch passport stored in BarrelBlockEntity NBT and used by AgingCalculator.
 * All fields use safe defaults so legacy barrels and older saves deserialize without errors.
 */
public record BarrelData(
        Identifier recipeId,
        UUID brewerUuid,
        String brewerName,
        long startEpochSec,
        float baseQuality,
        BarrelWood woodType,
        int barrelY,
        Identifier dimensionId,
        boolean bifrostInfused
) {
    public static final UUID NIL_UUID = new UUID(0L, 0L);
    public static final Identifier OVERWORLD_ID = Identifier.withDefaultNamespace("overworld");
    public static final Identifier NETHER_ID = Identifier.withDefaultNamespace("the_nether");
    public static final Identifier END_ID = Identifier.withDefaultNamespace("the_end");

    private static final Codec<UUID> SAFE_UUID_CODEC = Codec.STRING.xmap(
            BarrelData::parseUuidSafe,
            uuid -> uuid != null ? uuid.toString() : NIL_UUID.toString()
    );

    public static final Codec<BarrelData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Identifier.CODEC.optionalFieldOf("recipe_id", TavernBrewMod.id("slop")).forGetter(BarrelData::recipeId),
            SAFE_UUID_CODEC.optionalFieldOf("brewer_uuid", NIL_UUID).forGetter(BarrelData::brewerUuid),
            Codec.STRING.optionalFieldOf("brewer_name", "").forGetter(BarrelData::brewerName),
            Codec.LONG.optionalFieldOf("start_epoch_sec", 0L).forGetter(BarrelData::startEpochSec),
            Codec.FLOAT.optionalFieldOf("base_quality", 0.5f).forGetter(BarrelData::baseQuality),
            BarrelWood.CODEC.optionalFieldOf("wood_type", BarrelWood.OAK).forGetter(BarrelData::woodType),
            Codec.INT.optionalFieldOf("barrel_y", 64).forGetter(BarrelData::barrelY),
            Identifier.CODEC.optionalFieldOf("dimension_id", OVERWORLD_ID).forGetter(BarrelData::dimensionId),
            Codec.BOOL.optionalFieldOf("bifrost_infused", false).forGetter(BarrelData::bifrostInfused)
    ).apply(instance, BarrelData::new));

    public BarrelData {
        recipeId = recipeId != null ? recipeId : TavernBrewMod.id("slop");
        brewerUuid = brewerUuid != null ? brewerUuid : NIL_UUID;
        brewerName = brewerName != null ? brewerName : "";
        startEpochSec = Math.max(0L, startEpochSec);
        baseQuality = Math.clamp(baseQuality, 0.0f, 1.0f);
        woodType = woodType != null ? woodType : BarrelWood.OAK;
        dimensionId = dimensionId != null ? dimensionId : OVERWORLD_ID;
    }

    public BarrelData(
            Identifier recipeId,
            UUID brewerUuid,
            String brewerName,
            long startEpochSec,
            float baseQuality,
            BarrelWood woodType,
            int barrelY,
            Identifier dimensionId
    ) {
        this(recipeId, brewerUuid, brewerName, startEpochSec, baseQuality, woodType, barrelY, dimensionId, false);
    }

    public BarrelData withBifrostInfused(boolean infused) {
        if (this.bifrostInfused == infused) {
            return this;
        }
        return new BarrelData(recipeId, brewerUuid, brewerName, startEpochSec, baseQuality, woodType, barrelY, dimensionId, infused);
    }

    public String recipeKey() {
        return TavernBrewMod.MOD_ID.equals(recipeId.getNamespace())
                ? recipeId.getPath()
                : recipeId.toString();
    }

    public static Identifier toRecipeIdentifier(String recipeId) {
        if (recipeId == null || recipeId.isBlank()) {
            return TavernBrewMod.id("slop");
        }
        if (recipeId.contains(":")) {
            Identifier parsed = Identifier.tryParse(recipeId);
            return parsed != null ? parsed : TavernBrewMod.id("slop");
        }
        return TavernBrewMod.id(recipeId);
    }

    public static UUID parseUuidSafe(String raw) {
        if (raw == null || raw.isBlank()) {
            return NIL_UUID;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ignored) {
            return NIL_UUID;
        }
    }
}
