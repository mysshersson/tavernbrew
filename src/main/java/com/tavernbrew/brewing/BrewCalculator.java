package com.tavernbrew.brewing;

import com.tavernbrew.component.BrewData;
import com.tavernbrew.config.BrewRecipe;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Pure, deterministic brewing and aging math (timestamp-based, zero ticks).
 */
public final class BrewCalculator {
    private BrewCalculator() {
    }

    public record RecipeMatch(BrewRecipe recipe, double ingredientAccuracy) {
    }

    /**
     * Visual brewing phases mapped 1:1 to evaluateCauldronBrew timing windows so players can catch
     * the exact 5-star window purely from cauldron particles and transition cues.
     */
    public enum BrewPhase {
        NO_RECIPE,
        HEATING,
        SIMMERING,
        OPTIMAL,
        PASSING,
        OVERBREWING,
        BURNT
    }

    /**
     * Computes the current visual brewing phase from recipe timings and elapsed seconds.
     * OPTIMAL matches timingScore >= 90.0 (the 5-star sweet spot for exact ingredients).
     */
    public static BrewPhase evaluateBrewPhase(BrewRecipe recipe, long startEpochSeconds, long nowEpochSeconds) {
        if (recipe == null) {
            return BrewPhase.NO_RECIPE;
        }
        long elapsed = Math.max(0L, nowEpochSeconds - startEpochSeconds);
        double maxHardCutoff = recipe.maxBrewSeconds * 1.5;

        if (elapsed > maxHardCutoff) {
            return BrewPhase.BURNT;
        }
        if (elapsed > recipe.maxBrewSeconds) {
            return BrewPhase.OVERBREWING;
        }
        if (elapsed < recipe.minBrewSeconds) {
            return BrewPhase.HEATING;
        }

        double optimalStart = recipe.minBrewSeconds
                + 0.75 * Math.max(0.0, recipe.optimalBrewSeconds - recipe.minBrewSeconds);
        double optimalEnd = recipe.optimalBrewSeconds
                + 0.25 * Math.max(0.0, recipe.maxBrewSeconds - recipe.optimalBrewSeconds);

        if (elapsed < optimalStart) {
            return BrewPhase.SIMMERING;
        }
        if (elapsed <= optimalEnd) {
            return BrewPhase.OPTIMAL;
        }
        return BrewPhase.PASSING;
    }

    /**
     * Finds the closest recipe matching the cauldron's ingredients.
     * Returns empty if no recipe achieves at least 60% ingredient similarity.
     */
    public static Optional<RecipeMatch> matchRecipe(Map<String, Integer> cauldronIngredients, List<BrewRecipe> recipes) {
        if (cauldronIngredients == null || cauldronIngredients.isEmpty() || recipes == null || recipes.isEmpty()) {
            return Optional.empty();
        }

        BrewRecipe bestRecipe = null;
        double bestScore = 0.0;

        for (BrewRecipe recipe : recipes) {
            if (recipe == null || recipe.ingredients == null || recipe.ingredients.isEmpty()) {
                continue;
            }
            double score = computeIngredientAccuracy(cauldronIngredients, recipe.ingredients);
            if (score > bestScore) {
                bestScore = score;
                bestRecipe = recipe;
            }
        }

        if (bestRecipe == null || bestScore < 0.60) {
            return Optional.empty();
        }
        return Optional.of(new RecipeMatch(bestRecipe, bestScore));
    }

    /**
     * Computes ingredient similarity in [0.0, 1.0] using weighted intersection over union.
     */
    public static double computeIngredientAccuracy(Map<String, Integer> actual, Map<String, Integer> expected) {
        int matched = 0;
        int totalExpected = 0;
        int totalActual = 0;

        for (Map.Entry<String, Integer> e : expected.entrySet()) {
            int req = Math.max(0, e.getValue());
            totalExpected += req;
            int got = Math.max(0, actual.getOrDefault(e.getKey(), 0));
            matched += Math.min(req, got);
        }
        for (int count : actual.values()) {
            totalActual += Math.max(0, count);
        }

        int union = totalExpected + totalActual - matched;
        if (union <= 0) {
            return 0.0;
        }
        return (double) matched / (double) union;
    }

    /**
     * Evaluates cauldron brewing quality based on elapsed seconds and ingredient accuracy.
     */
    public static BrewData evaluateCauldronBrew(
            BrewRecipe recipe,
            double ingredientAccuracy,
            long startEpochSeconds,
            long nowEpochSeconds,
            String brewerName
    ) {
        String safeBrewer = brewerName != null ? brewerName : "";
        if (recipe == null) {
            return new BrewData(BrewData.SLOP_ID, 0, 0, 0L, 0L, BrewData.BARREL_NONE, safeBrewer, true);
        }

        long elapsed = Math.max(0L, nowEpochSeconds - startEpochSeconds);
        double minHardCutoff = recipe.minBrewSeconds * 0.5;
        double maxHardCutoff = recipe.maxBrewSeconds * 1.5;

        if (elapsed < minHardCutoff || elapsed > maxHardCutoff) {
            return new BrewData(BrewData.SLOP_ID, 0, 0, 0L, 0L, BrewData.BARREL_NONE, safeBrewer, true);
        }

        double timingScore;
        if (elapsed < recipe.minBrewSeconds) {
            // Slightly under-brewed
            double span = Math.max(1.0, recipe.minBrewSeconds - minHardCutoff);
            timingScore = 30.0 + 30.0 * ((elapsed - minHardCutoff) / span);
        } else if (elapsed <= recipe.optimalBrewSeconds) {
            // Approaching optimal window
            double span = Math.max(1.0, recipe.optimalBrewSeconds - recipe.minBrewSeconds);
            timingScore = 60.0 + 40.0 * ((elapsed - recipe.minBrewSeconds) / span);
        } else if (elapsed <= recipe.maxBrewSeconds) {
            // Past optimal, still within acceptable window
            double span = Math.max(1.0, recipe.maxBrewSeconds - recipe.optimalBrewSeconds);
            timingScore = 100.0 - 40.0 * ((elapsed - recipe.optimalBrewSeconds) / span);
        } else {
            // Slightly over-brewed
            double span = Math.max(1.0, maxHardCutoff - recipe.maxBrewSeconds);
            timingScore = 60.0 - 40.0 * ((elapsed - recipe.maxBrewSeconds) / span);
        }

        int rawQuality = (int) Math.round(Math.clamp(timingScore * (0.4 + 0.6 * ingredientAccuracy), 0.0, 100.0));
        if (rawQuality < 20) {
            return new BrewData(BrewData.SLOP_ID, rawQuality, 0, 0L, 0L, BrewData.BARREL_NONE, safeBrewer, true);
        }

        // Canonicalize cauldron brew quality per star tier so bottles from the same cauldron/window stack cleanly
        int brewQuality = canonicalizeBrewQuality(rawQuality);
        int initialStars = qualityToStars(brewQuality);
        if (recipe.agingRequired) {
            // Drinks requiring barrel aging start at most 3 stars until aged.
            initialStars = Math.min(3, initialStars);
        }

        return new BrewData(
                recipe.id,
                brewQuality,
                initialStars,
                0L,
                0L,
                BrewData.BARREL_NONE,
                safeBrewer,
                !recipe.agingRequired
        );
    }

    public static int canonicalizeBrewQuality(int rawQuality) {
        if (rawQuality >= 90) {
            return 100;
        } else if (rawQuality >= 75) {
            return 80;
        } else if (rawQuality >= 55) {
            return 60;
        } else if (rawQuality >= 35) {
            return 40;
        }
        return 25;
    }

    /**
     * Evaluates lazy barrel aging from agingStartEpoch to nowEpoch and returns finalized BrewData.
     */
    public static BrewData evaluateBarrelAging(
            BrewData current,
            BrewRecipe recipe,
            long nowEpochSeconds,
            long agingDaySeconds,
            String barrelType
    ) {
        if (current == null || current.isSlop() || recipe == null) {
            return current;
        }

        long deltaSeconds = current.isAging() ? Math.max(0L, nowEpochSeconds - current.agingStartEpoch()) : 0L;
        long totalAgedSeconds = current.agedSeconds() + deltaSeconds;
        String effectiveBarrel = (barrelType != null && !barrelType.isBlank()) ? barrelType : current.barrelType();

        long safeDaySeconds = Math.max(1L, agingDaySeconds);
        double agedDays = (double) totalAgedSeconds / (double) safeDaySeconds;

        double targetDays = recipe.optimalAgingDays > 0.0 ? recipe.optimalAgingDays : 1.0;
        double agingScore;
        if (agedDays <= targetDays) {
            agingScore = 100.0 * (agedDays / targetDays);
        } else if (agedDays <= targetDays * 2.0) {
            // Sweet spot plateau
            agingScore = 100.0;
        } else {
            // Very old over-aging gently reduces score down to floor 65
            double excessRatio = (agedDays - targetDays * 2.0) / Math.max(1.0, targetDays);
            agingScore = Math.max(65.0, 100.0 - excessRatio * 15.0);
        }

        double woodBonus = 0.0;
        if (recipe.preferredBarrel != null && !recipe.preferredBarrel.isBlank() && !"any".equalsIgnoreCase(recipe.preferredBarrel)) {
            if (recipe.preferredBarrel.equalsIgnoreCase(effectiveBarrel)) {
                woodBonus = 10.0;
            } else {
                woodBonus = -10.0;
            }
        }

        double combinedQuality;
        if (recipe.agingRequired) {
            combinedQuality = (current.brewQuality() * 0.45) + (agingScore * 0.55) + woodBonus;
        } else {
            // Non-aging drinks can still gain up to +15 quality from brief barrel rest
            double bonus = (agingScore / 100.0) * 15.0 + (woodBonus > 0 ? 5.0 : 0.0);
            combinedQuality = current.brewQuality() + bonus;
        }

        int finalStars = qualityToStars((int) Math.round(Math.clamp(combinedQuality, 0.0, 100.0)));
        return current.withAgingFinalized(totalAgedSeconds, finalStars, effectiveBarrel);
    }

    public static int qualityToStars(int quality) {
        if (quality >= 90) {
            return 5;
        } else if (quality >= 75) {
            return 4;
        } else if (quality >= 55) {
            return 3;
        } else if (quality >= 35) {
            return 2;
        }
        return 1;
    }
}
