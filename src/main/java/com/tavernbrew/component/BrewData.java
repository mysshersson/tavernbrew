package com.tavernbrew.component;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public record BrewData(
        String recipeId,
        int brewQuality,
        int stars,
        long agingStartEpoch,
        long agedSeconds,
        String barrelType,
        String brewerName,
        boolean finalized
) {
    public static final String SLOP_ID = "slop";
    public static final String BARREL_NONE = "none";

    public static final BrewData DEFAULT_SLOP = new BrewData(
            SLOP_ID, 0, 0, 0L, 0L, BARREL_NONE, "", true
    );

    public static final Codec<BrewData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("recipe_id").forGetter(BrewData::recipeId),
            Codec.INT.optionalFieldOf("brew_quality", 0).forGetter(BrewData::brewQuality),
            Codec.INT.optionalFieldOf("stars", 1).forGetter(BrewData::stars),
            Codec.LONG.optionalFieldOf("aging_start_epoch", 0L).forGetter(BrewData::agingStartEpoch),
            Codec.LONG.optionalFieldOf("aged_seconds", 0L).forGetter(BrewData::agedSeconds),
            Codec.STRING.optionalFieldOf("barrel_type", BARREL_NONE).forGetter(BrewData::barrelType),
            Codec.STRING.optionalFieldOf("brewer_name", "").forGetter(BrewData::brewerName),
            Codec.BOOL.optionalFieldOf("finalized", false).forGetter(BrewData::finalized)
    ).apply(instance, BrewData::new));

    public boolean isSlop() {
        return SLOP_ID.equals(recipeId) || stars <= 0;
    }

    public boolean isAging() {
        return agingStartEpoch > 0L;
    }

    public BrewData withAgingStarted(long nowEpoch, String barrelType) {
        return new BrewData(
                recipeId,
                brewQuality,
                stars,
                nowEpoch,
                agedSeconds,
                barrelType != null ? barrelType : BARREL_NONE,
                brewerName,
                false
        );
    }

    public BrewData withAgingFinalized(long totalAgedSeconds, int newStars, String effectiveBarrelType) {
        return new BrewData(
                recipeId,
                brewQuality,
                newStars,
                0L,
                totalAgedSeconds,
                effectiveBarrelType != null ? effectiveBarrelType : barrelType,
                brewerName,
                true
        );
    }
}
