package com.tavernbrew.aging;

import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.config.TavernBrewConfig;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure, deterministic lazy barrel aging calculator (zero-tick).
 * Computes real/effective hours, environment modifiers, wood profiles, Nether scorching,
 * vintage/grand-reserve tiers, stars, glint, and effect/hangover multipliers from Unix timestamps.
 */
public final class AgingCalculator {
    public static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    public enum EnvironmentZone {
        NETHER("Незер"),
        CELLAR("Погреб"),
        HIGHLAND("Высокогорье"),
        SURFACE("Верхний мир"),
        THE_END("Энд"),
        OTHER("Иное измерение");

        private final String displayName;

        EnvironmentZone(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public record AgingResult(
            double realHours,
            double effectiveHours,
            float finalQuality,
            int stars,
            AgeTier tier,
            EnvironmentZone zone,
            BarrelWood wood,
            int barrelY,
            Identifier dimensionId,
            boolean scorched,
            boolean crystalPure,
            boolean psychedelic,
            boolean bifrostInfused,
            boolean glint,
            boolean woodMatched,
            double positiveDurationMultiplier,
            double warmingDefensiveDurationMultiplier,
            int positiveAmplifierBonus,
            double hangoverMultiplier,
            double negativeEffectMultiplier,
            double alcoholMultiplier,
            double remainingSafeNetherHours,
            double hoursToNextTier,
            @Nullable AgeTier nextTier
    ) {
        public List<String> buildTags() {
            List<String> tags = new ArrayList<>(4);
            if (scorched) {
                tags.add("SCORCHED");
            }
            if (crystalPure) {
                tags.add("CRYSTAL_PURE");
            }
            if (psychedelic) {
                tags.add("PSYCHEDELIC");
            }
            if (bifrostInfused) {
                tags.add("BIFROST_INFUSED");
            }
            return List.copyOf(tags);
        }
    }

    private AgingCalculator() {
    }

    public static AgingResult evaluate(BarrelData data, @Nullable BrewRecipe recipe, long nowEpochSec) {
        TavernBrewConfig cfg = ConfigManager.getConfig();
        long agingDaySec = cfg != null ? cfg.agingDaySeconds : 1200L;
        return evaluate(data, recipe, nowEpochSec,
                cfg != null && cfg.aging != null ? cfg.aging : new TavernBrewConfig.AgingConfig(),
                agingDaySec);
    }

    public static AgingResult evaluate(
            BarrelData data,
            @Nullable BrewRecipe recipe,
            long nowEpochSec,
            TavernBrewConfig.AgingConfig cfg
    ) {
        TavernBrewConfig rootCfg = ConfigManager.getConfig();
        long agingDaySec = rootCfg != null ? rootCfg.agingDaySeconds : 1200L;
        return evaluate(data, recipe, nowEpochSec, cfg, agingDaySec);
    }

    public static AgingResult evaluate(
            BarrelData data,
            @Nullable BrewRecipe recipe,
            long nowEpochSec,
            TavernBrewConfig.AgingConfig cfg,
            long agingDaySeconds
    ) {
        TavernBrewConfig.AgingConfig c = cfg != null ? cfg : new TavernBrewConfig.AgingConfig();
        BarrelWood wood = data.woodType();
        Identifier dim = data.dimensionId();
        int y = data.barrelY();

        double realHours = data.startEpochSec() > 0L
                ? Math.max(0.0, (double) (nowEpochSec - data.startEpochSec()) / 3600.0)
                : 0.0;

        EnvironmentZone zone = classifyZone(dim, y, c);
        boolean isNether = zone == EnvironmentZone.NETHER;
        boolean isCellar = zone == EnvironmentZone.CELLAR;
        boolean isHighland = zone == EnvironmentZone.HIGHLAND;

        double speedMult = switch (zone) {
            case NETHER -> c.netherSpeedMultiplier;
            case CELLAR -> c.cellarSpeedMultiplier;
            case HIGHLAND -> c.highlandSpeedMultiplier;
            default -> 1.0;
        };

        double effectiveHours = realHours * speedMult;

        // Nether scorching check for non-Crimson / non-Warped wood
        double maxSafeNetherHours = (recipe != null && recipe.maxSafeNetherHours > 0.0)
                ? recipe.maxSafeNetherHours
                : c.defaultMaxSafeNetherHours;
        boolean scorched = isNether && !wood.isNetherHeatResistant() && effectiveHours > maxSafeNetherHours;
        double remainingSafeNetherHours = (isNether && !wood.isNetherHeatResistant())
                ? Math.max(0.0, (maxSafeNetherHours - effectiveHours) / Math.max(0.01, speedMult))
                : Double.POSITIVE_INFINITY;

        // Wood affinity matching
        boolean woodMatched = doesWoodMatchRecipe(wood, recipe);
        double woodQualityBonus = woodMatched ? c.matchingWoodQualityBonus : 0.0;

        // Maturation quality curve (concave sqrt progression over effectiveHours)
        double maturityRatio = Math.min(1.0, effectiveHours / Math.max(1.0, c.fullMaturationEffectiveHours));
        double agingGain = Math.sqrt(maturityRatio) * c.maxAgingQualityGain;

        double qualityCap = isCellar ? (1.0 + c.cellarQualityCapBonus) : 1.0;
        boolean bifrostInfused = data.bifrostInfused();
        double bifrostBonus = bifrostInfused ? c.bifrostQualityBonus : 0.0;
        double rawQuality = data.baseQuality() + agingGain + woodQualityBonus + bifrostBonus;

        if (scorched) {
            rawQuality = Math.min(0.55, Math.max(0.10, rawQuality - c.scorchedQualityPenalty));
        }

        float finalQuality = (float) Math.clamp(rawQuality, 0.0, qualityCap);

        // Environmental & wood special tags
        boolean crystalPure = isHighland;
        boolean psychedelic = (recipe != null && recipe.psychedelic)
                || (wood.isNetherHeatResistant() && (isNether || realHours >= 1.0));

        // AgeTier determination (real hours + final quality)
        double agedThresholdHours = Math.max(1.0, c.agedMinRealHours);
        double vintageThresholdHours = Math.max(agedThresholdHours, c.vintageMinRealDays * 24.0)
                * (isCellar ? Math.max(0.1, 1.0 - c.cellarVintageTimeDiscount) : 1.0);
        double grandReserveThresholdHours = Math.max(vintageThresholdHours, c.grandReserveMinRealDays * 24.0);

        AgeTier tier;
        if (scorched) {
            tier = AgeTier.FRESH;
        } else if (realHours >= grandReserveThresholdHours && finalQuality >= c.grandReserveMinQuality) {
            tier = AgeTier.GRAND_RESERVE;
        } else if (realHours >= vintageThresholdHours && finalQuality >= c.vintageMinQuality) {
            tier = AgeTier.VINTAGE;
        } else if (realHours >= agedThresholdHours && finalQuality >= c.agedMinQuality) {
            tier = AgeTier.AGED;
        } else {
            tier = AgeTier.FRESH;
        }

        // Next tier guidance for barrel inspection
        AgeTier nextTier = null;
        double hoursToNextTier = 0.0;
        if (!scorched) {
            switch (tier) {
                case FRESH -> {
                    nextTier = AgeTier.AGED;
                    hoursToNextTier = Math.max(0.0, agedThresholdHours - realHours);
                }
                case AGED -> {
                    nextTier = AgeTier.VINTAGE;
                    hoursToNextTier = Math.max(0.0, vintageThresholdHours - realHours);
                }
                case VINTAGE -> {
                    nextTier = AgeTier.GRAND_RESERVE;
                    hoursToNextTier = Math.max(0.0, grandReserveThresholdHours - realHours);
                }
                case GRAND_RESERVE -> {
                    nextTier = null;
                    hoursToNextTier = 0.0;
                }
            }
        }

        boolean glint = !scorched && tier.grantsGlint();
        int stars = computeStars(finalQuality, tier, scorched, recipe, effectiveHours, agingDaySeconds);

        // Effect & hangover multipliers
        double positiveDurationMult = 1.0;
        if (wood == BarrelWood.CHERRY) {
            positiveDurationMult *= (1.0 + c.cherryPositiveBuffBonus);
        }
        if (tier == AgeTier.VINTAGE) {
            positiveDurationMult *= (1.0 + c.vintageDurationBonus);
        } else if (tier == AgeTier.GRAND_RESERVE) {
            positiveDurationMult *= (1.0 + c.grandReserveDurationBonus);
        }
        if (finalQuality > 1.0f) {
            positiveDurationMult *= finalQuality;
        }
        if (scorched) {
            positiveDurationMult *= 0.35;
        }

        double warmingDefensiveMult = (wood == BarrelWood.SPRUCE && !scorched)
                ? (1.0 + c.spruceWarmingBuffBonus)
                : 1.0;

        int amplifierBonus = (!scorched && (tier == AgeTier.VINTAGE || tier == AgeTier.GRAND_RESERVE)) ? 1 : 0;

        double hangoverMult = 1.0;
        if (crystalPure) {
            hangoverMult *= (1.0 - c.highlandNegativeEffectReduction);
        }
        if (wood == BarrelWood.OAK || wood == BarrelWood.DARK_OAK) {
            hangoverMult *= (1.0 - c.oakHangoverReduction);
        }
        if (!scorched && (tier == AgeTier.VINTAGE || tier == AgeTier.GRAND_RESERVE)) {
            hangoverMult *= (1.0 - c.vintageHangoverReduction);
        }
        if (scorched) {
            hangoverMult = 1.5;
        }

        double negativeMult = crystalPure
                ? (1.0 - c.highlandNegativeEffectReduction)
                : (scorched ? 1.35 : 1.0);

        double alcoholMult = scorched ? c.scorchedAlcoholMultiplier : 1.0;

        return new AgingResult(
                realHours,
                effectiveHours,
                finalQuality,
                stars,
                tier,
                zone,
                wood,
                y,
                dim,
                scorched,
                crystalPure,
                psychedelic,
                bifrostInfused,
                glint,
                woodMatched,
                positiveDurationMult,
                warmingDefensiveMult,
                amplifierBonus,
                hangoverMult,
                negativeMult,
                alcoholMult,
                remainingSafeNetherHours,
                hoursToNextTier,
                nextTier
        );
    }

    public static EnvironmentZone classifyZone(Identifier dimensionId, int barrelY, TavernBrewConfig.AgingConfig cfg) {
        if (dimensionId == null) {
            return EnvironmentZone.SURFACE;
        }
        if (BarrelData.NETHER_ID.equals(dimensionId)) {
            return EnvironmentZone.NETHER;
        }
        if (BarrelData.END_ID.equals(dimensionId)) {
            return EnvironmentZone.THE_END;
        }
        if (BarrelData.OVERWORLD_ID.equals(dimensionId)) {
            if (barrelY < cfg.cellarMaxY) {
                return EnvironmentZone.CELLAR;
            }
            if (barrelY > cfg.highlandMinY) {
                return EnvironmentZone.HIGHLAND;
            }
            return EnvironmentZone.SURFACE;
        }
        return EnvironmentZone.OTHER;
    }

    public static boolean doesWoodMatchRecipe(BarrelWood wood, @Nullable BrewRecipe recipe) {
        if (wood == null || recipe == null) {
            return false;
        }
        String category = recipe.category != null ? recipe.category.trim().toLowerCase(Locale.ROOT) : "general";
        String preferred = recipe.preferredBarrel != null ? recipe.preferredBarrel.trim().toLowerCase(Locale.ROOT) : "any";
        return switch (wood) {
            case OAK, DARK_OAK -> "spirit_wine".equals(category)
                    || "oak".equals(preferred)
                    || "dark_oak".equals(preferred);
            case SPRUCE -> "beer_winter".equals(category)
                    || "spruce".equals(preferred)
                    || recipe.warming;
            case CHERRY -> "cider_fruit".equals(category)
                    || "cherry".equals(preferred);
            case CRIMSON, WARPED -> "nether_rare".equals(category)
                    || recipe.psychedelic
                    || "crimson".equals(preferred)
                    || "warped".equals(preferred);
            case OTHER -> false;
        };
    }

    public static double requiredStarMaturationHours(@Nullable BrewRecipe recipe, long agingDaySeconds) {
        if (recipe == null || !recipe.agingRequired) {
            return 0.0;
        }
        double targetDays = recipe.optimalAgingDays > 0.0 ? recipe.optimalAgingDays : 1.0;
        long safeDaySec = Math.max(60L, agingDaySeconds);
        return (targetDays * safeDaySec) / 3600.0;
    }

    public static int computeStars(float finalQuality, AgeTier tier, boolean scorched) {
        return computeStars(finalQuality, tier, scorched, null, Double.POSITIVE_INFINITY, 1200L);
    }

    public static int computeStars(
            float finalQuality,
            AgeTier tier,
            boolean scorched,
            @Nullable BrewRecipe recipe,
            double effectiveHours,
            long agingDaySeconds
    ) {
        if (scorched) {
            return finalQuality >= 0.35f ? 2 : 1;
        }
        int uncapped;
        if (tier == AgeTier.GRAND_RESERVE || finalQuality >= 0.90f) {
            uncapped = 5;
        } else if (finalQuality >= 0.75f) {
            uncapped = 4;
        } else if (finalQuality >= 0.55f) {
            uncapped = 3;
        } else if (finalQuality >= 0.35f) {
            uncapped = 2;
        } else {
            uncapped = 1;
        }

        // Drinks that require barrel aging cannot jump straight to 4★ or 5★ upon being placed in a barrel:
        // < 50% of optimalAgingDays -> max 3★; 50%..99% -> max 4★; >= 100% (or AGED+ tier) -> up to 5★.
        if (recipe != null && recipe.agingRequired && tier == AgeTier.FRESH) {
            double targetHours = requiredStarMaturationHours(recipe, agingDaySeconds);
            if (targetHours > 0.0) {
                if (effectiveHours < targetHours * 0.5) {
                    return Math.min(3, uncapped);
                }
                if (effectiveHours < targetHours) {
                    return Math.min(4, uncapped);
                }
            }
        }
        return uncapped;
    }

    public static String formatDurationHours(double hours) {
        if (hours < 1.0) {
            int mins = (int) Math.max(1, Math.round(hours * 60.0));
            return mins + " мин.";
        }
        if (hours < 48.0) {
            if (Math.abs(hours - Math.rint(hours)) < 0.05) {
                return Math.round(hours) + " ч.";
            }
            return String.format(Locale.US, "%.1f ч.", hours);
        }
        double days = hours / 24.0;
        if (Math.abs(days - Math.rint(days)) < 0.05) {
            return Math.round(days) + " дн.";
        }
        return String.format(Locale.US, "%.1f дн.", days);
    }

    public static String formatEpochDate(long epochSec) {
        if (epochSec <= 0L) {
            return "—";
        }
        return DATE_FORMATTER.withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(epochSec));
    }

    public static String buildProfileSummary(
            BarrelWood wood,
            EnvironmentZone zone,
            AgeTier tier,
            boolean scorched,
            boolean crystalPure,
            boolean psychedelic,
            boolean warming
    ) {
        if (scorched) {
            return "⚠ Адский самогон • Сильное искажение реальности";
        }
        List<String> parts = new ArrayList<>();
        if (psychedelic) {
            parts.add("⚠ Сильное искажение реальности");
        } else {
            switch (wood) {
                case OAK, DARK_OAK -> parts.add("Дубовый букет • Мягкое утро (-15% похмелья)");
                case SPRUCE -> parts.add(warming ? "Хвойный аромат • Согревает (+15%)" : "Хвойный букет • Стойкие баффы (+15%)");
                case CHERRY -> parts.add("Вишнёвые ноты • Яркие эффекты (+20%)");
                case CRIMSON, WARPED -> parts.add("Адский жар • Термостойкая выдержка");
                case OTHER -> parts.add(warming ? "Тёплый пряный вкус" : "Классический вкус");
            }
        }
        if (crystalPure) {
            parts.add("Кристальная чистота (-25% негатива)");
        } else if (zone == EnvironmentZone.CELLAR) {
            parts.add("Погребная глубина");
        }
        if (tier == AgeTier.GRAND_RESERVE) {
            parts.add("Коллекционная реликвия");
        } else if (tier == AgeTier.VINTAGE) {
            parts.add("Благородный винтаж");
        }
        return String.join(" • ", parts);
    }
}
