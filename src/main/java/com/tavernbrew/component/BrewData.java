package com.tavernbrew.component;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.tavernbrew.aging.AgeTier;
import com.tavernbrew.aging.AgingCalculator;
import com.tavernbrew.aging.BarrelData;
import com.tavernbrew.aging.BarrelWood;
import net.minecraft.resources.Identifier;

import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * Immutable drink metadata stored on BrewDrinkItem via DataComponents.
 * Backwards-compatible Codec (15 fields with optional defaults for legacy v1.0.x bottles).
 */
public record BrewData(
        String recipeId,
        int brewQuality,
        int stars,
        long agingStartEpoch,
        long agedSeconds,
        String barrelType,
        String brewerName,
        boolean finalized,
        String brewerUuid,
        long barrelStartEpochSec,
        int barrelY,
        String dimensionId,
        String ageTier,
        float finalQuality,
        List<String> tags
) {
    public static final String SLOP_ID = "slop";
    public static final String BARREL_NONE = "none";
    public static final String TAG_SCORCHED = "SCORCHED";
    public static final String TAG_CRYSTAL_PURE = "CRYSTAL_PURE";
    public static final String TAG_PSYCHEDELIC = "PSYCHEDELIC";
    public static final String TAG_BIFROST_INFUSED = "BIFROST_INFUSED";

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
            Codec.BOOL.optionalFieldOf("finalized", false).forGetter(BrewData::finalized),
            Codec.STRING.optionalFieldOf("brewer_uuid", "").forGetter(BrewData::brewerUuid),
            Codec.LONG.optionalFieldOf("barrel_start_epoch_sec", 0L).forGetter(BrewData::barrelStartEpochSec),
            Codec.INT.optionalFieldOf("barrel_y", 64).forGetter(BrewData::barrelY),
            Codec.STRING.optionalFieldOf("dimension_id", "minecraft:overworld").forGetter(BrewData::dimensionId),
            Codec.STRING.optionalFieldOf("age_tier", AgeTier.FRESH.name()).forGetter(BrewData::ageTier),
            Codec.FLOAT.optionalFieldOf("final_quality", -1.0f).forGetter(BrewData::finalQuality),
            Codec.STRING.listOf().optionalFieldOf("tags", List.of()).forGetter(BrewData::tags)
    ).apply(instance, BrewData::new));

    public BrewData {
        recipeId = recipeId != null ? recipeId : SLOP_ID;
        barrelType = barrelType != null ? barrelType : BARREL_NONE;
        brewerName = brewerName != null ? brewerName : "";
        brewerUuid = brewerUuid != null ? brewerUuid : "";
        dimensionId = (dimensionId != null && !dimensionId.isBlank()) ? dimensionId : "minecraft:overworld";
        ageTier = (ageTier != null && !ageTier.isBlank()) ? ageTier : AgeTier.FRESH.name();
        tags = tags != null ? List.copyOf(tags) : List.of();
    }

    /**
     * Backwards-compatible 8-argument constructor used by cauldron brewing & legacy tests.
     */
    public BrewData(
            String recipeId,
            int brewQuality,
            int stars,
            long agingStartEpoch,
            long agedSeconds,
            String barrelType,
            String brewerName,
            boolean finalized
    ) {
        this(
                recipeId,
                brewQuality,
                stars,
                agingStartEpoch,
                agedSeconds,
                barrelType,
                brewerName,
                finalized,
                "",
                0L,
                64,
                "minecraft:overworld",
                AgeTier.FRESH.name(),
                brewQuality / 100.0f,
                List.of()
        );
    }

    public boolean isSlop() {
        return SLOP_ID.equals(recipeId) || stars <= 0;
    }

    public boolean isAging() {
        return agingStartEpoch > 0L;
    }

    public AgeTier resolvedAgeTier() {
        return AgeTier.fromString(ageTier);
    }

    public BarrelWood resolvedWood() {
        return BarrelWood.fromString(barrelType);
    }

    public Identifier resolvedDimensionId() {
        Identifier parsed = Identifier.tryParse(dimensionId);
        return parsed != null ? parsed : BarrelData.OVERWORLD_ID;
    }

    public float effectiveFinalQuality() {
        return finalQuality >= 0.0f ? finalQuality : (brewQuality / 100.0f);
    }

    public boolean isScorched() {
        return tags.contains(TAG_SCORCHED);
    }

    public boolean isCrystalPure() {
        return tags.contains(TAG_CRYSTAL_PURE);
    }

    public boolean isPsychedelic() {
        return tags.contains(TAG_PSYCHEDELIC);
    }

    public boolean isBifrostInfused() {
        return tags.contains(TAG_BIFROST_INFUSED);
    }

    public BrewData withBifrostInfused() {
        if (isBifrostInfused()) {
            return this;
        }
        java.util.ArrayList<String> next = new java.util.ArrayList<>(tags);
        next.add(TAG_BIFROST_INFUSED);
        return new BrewData(
                recipeId, brewQuality, stars, agingStartEpoch, agedSeconds, barrelType, brewerName, finalized,
                brewerUuid, barrelStartEpochSec, barrelY, dimensionId, ageTier, finalQuality, next
        );
    }

    public boolean hasBarrelHistory() {
        return barrelStartEpochSec > 0L || agedSeconds > 0L
                || (!BARREL_NONE.equalsIgnoreCase(barrelType) && !"any".equalsIgnoreCase(barrelType));
    }

    public BrewData withBrewerUuid(UUID uuid) {
        return new BrewData(
                recipeId, brewQuality, stars, agingStartEpoch, agedSeconds, barrelType, brewerName, finalized,
                uuid != null ? uuid.toString() : "",
                barrelStartEpochSec, barrelY, dimensionId, ageTier, finalQuality, tags
        );
    }

    public BrewData withAgingStarted(long nowEpoch, String barrelType) {
        return withAgingStarted(nowEpoch, BarrelWood.fromString(barrelType), barrelY, resolvedDimensionId());
    }

    public BrewData withAgingStarted(long nowEpochSec, BarrelWood wood, int y, Identifier dim) {
        return withAgingStarted(nowEpochSec, wood, y, dim, isBifrostInfused());
    }

    public BrewData withAgingStarted(long nowEpochSec, BarrelWood wood, int y, Identifier dim, boolean bifrostInfused) {
        List<String> nextTags = tags;
        if (bifrostInfused && !tags.contains(TAG_BIFROST_INFUSED)) {
            java.util.ArrayList<String> copy = new java.util.ArrayList<>(tags);
            copy.add(TAG_BIFROST_INFUSED);
            nextTags = List.copyOf(copy);
        }
        return new BrewData(
                recipeId,
                brewQuality,
                stars,
                nowEpochSec,
                agedSeconds,
                wood != null ? wood.serializedName() : BARREL_NONE,
                brewerName,
                false,
                brewerUuid,
                nowEpochSec,
                y,
                dim != null ? dim.toString() : "minecraft:overworld",
                AgeTier.FRESH.name(),
                finalQuality,
                nextTags
        );
    }

    /**
     * Resets active aging when a barrel is broken so drinks never tick or age in inventory.
     */
    public BrewData withAgingInterrupted() {
        return new BrewData(
                recipeId,
                brewQuality,
                stars,
                0L,
                agedSeconds,
                BARREL_NONE,
                brewerName,
                false,
                brewerUuid,
                0L,
                64,
                "minecraft:overworld",
                AgeTier.FRESH.name(),
                brewQuality / 100.0f,
                List.of()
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
                true,
                brewerUuid,
                barrelStartEpochSec,
                barrelY,
                dimensionId,
                ageTier,
                finalQuality,
                tags
        );
    }

    /**
     * Resumes active aging in the same barrel from its original start epoch without losing elapsed time.
     */
    public BrewData withAgingResumed(
            long originalStartEpoch,
            BarrelWood wood,
            int y,
            Identifier dim,
            boolean bifrostInfused,
            long preservedAgedSeconds
    ) {
        List<String> nextTags = tags;
        if (bifrostInfused && !tags.contains(TAG_BIFROST_INFUSED)) {
            java.util.ArrayList<String> copy = new java.util.ArrayList<>(tags);
            copy.add(TAG_BIFROST_INFUSED);
            nextTags = List.copyOf(copy);
        }
        long startStamp = originalStartEpoch >= 1_000_000_000L ? originalStartEpoch : 0L;
        return new BrewData(
                recipeId,
                brewQuality,
                stars,
                originalStartEpoch,
                preservedAgedSeconds,
                wood != null ? wood.serializedName() : BARREL_NONE,
                brewerName,
                false,
                brewerUuid,
                startStamp,
                y,
                dim != null ? dim.toString() : "minecraft:overworld",
                AgeTier.FRESH.name(),
                brewQuality / 100.0f,
                nextTags
        );
    }

    /**
     * Permanently seals a drink with the evaluated AgingResult from AgingCalculator.
     * Quantizes stored age, day stamp, and quality to display granularity so equivalent sealed bottles stack cleanly.
     */
    public BrewData withCraftAgingFinalized(BarrelData passport, AgingCalculator.AgingResult result) {
        long rawSeconds = Math.max(0L, Math.round(result.realHours() * 3600.0));
        long displaySeconds = quantizeAgedSeconds(rawSeconds);
        long dayEpoch = quantizeEpochToDay(passport.startEpochSec());
        float quantizedQuality = Math.round(result.finalQuality() * 20.0f) / 20.0f;
        return new BrewData(
                recipeId,
                brewQuality,
                result.stars(),
                0L,
                displaySeconds,
                result.wood().serializedName(),
                !passport.brewerName().isBlank() ? passport.brewerName() : brewerName,
                true,
                !BarrelData.NIL_UUID.equals(passport.brewerUuid()) ? passport.brewerUuid().toString() : brewerUuid,
                dayEpoch,
                passport.barrelY(),
                passport.dimensionId().toString(),
                result.tier().name(),
                quantizedQuality,
                result.buildTags()
        );
    }

    private static long quantizeAgedSeconds(long rawSeconds) {
        if (rawSeconds <= 0L) {
            return 0L;
        }
        if (rawSeconds < 3600L) {
            // Minute granularity (matches "X мин.")
            return Math.max(60L, Math.round(rawSeconds / 60.0) * 60L);
        }
        if (rawSeconds < 48L * 3600L) {
            // 0.1 hour (6-minute) granularity (matches "%.1f ч.")
            return Math.round(rawSeconds / 360.0) * 360L;
        }
        // 0.1 day granularity (matches "%.1f дн.")
        return Math.round(rawSeconds / 8640.0) * 8640L;
    }

    private static long quantizeEpochToDay(long epochSec) {
        if (epochSec < 1_000_000_000L) {
            return epochSec;
        }
        return Instant.ofEpochSecond(epochSec)
                .atZone(ZoneId.systemDefault())
                .truncatedTo(ChronoUnit.DAYS)
                .toEpochSecond();
    }

    public BarrelData toBarrelPassport(long fallbackStartEpochSec, BarrelWood fallbackWood, int fallbackY, Identifier fallbackDim) {
        return toBarrelPassport(fallbackStartEpochSec, fallbackWood, fallbackY, fallbackDim, isBifrostInfused());
    }

    public BarrelData toBarrelPassport(
            long fallbackStartEpochSec,
            BarrelWood fallbackWood,
            int fallbackY,
            Identifier fallbackDim,
            boolean bifrostInfused
    ) {
        long start = agingStartEpoch > 0L ? agingStartEpoch
                : (barrelStartEpochSec > 0L ? barrelStartEpochSec : fallbackStartEpochSec);
        BarrelWood wood = (!BARREL_NONE.equalsIgnoreCase(barrelType) && !"any".equalsIgnoreCase(barrelType))
                ? BarrelWood.fromString(barrelType)
                : fallbackWood;
        Identifier dim = (dimensionId != null && !dimensionId.isBlank()) ? resolvedDimensionId() : fallbackDim;
        return new BarrelData(
                BarrelData.toRecipeIdentifier(recipeId),
                BarrelData.parseUuidSafe(brewerUuid),
                brewerName,
                start,
                Math.clamp(brewQuality / 100.0f, 0.0f, 1.0f),
                wood,
                barrelStartEpochSec > 0L || agingStartEpoch > 0L ? barrelY : fallbackY,
                dim,
                bifrostInfused || isBifrostInfused()
        );
    }
}
