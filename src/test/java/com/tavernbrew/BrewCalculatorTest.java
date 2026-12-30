package com.tavernbrew;

import com.tavernbrew.aging.BarrelAgingHelper;
import com.tavernbrew.brewing.BrewCalculator;
import com.tavernbrew.brewing.CauldronBrewState;
import com.tavernbrew.component.BrewData;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class BrewCalculatorTest {
    private final List<BrewRecipe> defaultRecipes = ConfigManager.createDefaultRecipes();

    private BrewRecipe findRecipe(String id) {
        return defaultRecipes.stream()
                .filter(r -> r.id.equals(id))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void exactIngredientsMatchRecipeWithFullAccuracy() {
        Map<String, Integer> cauldron = Map.of(
                "minecraft:sweet_berries", 3,
                "minecraft:sugar", 1,
                "minecraft:cocoa_beans", 1
        );
        Optional<BrewCalculator.RecipeMatch> match = BrewCalculator.matchRecipe(cauldron, defaultRecipes);
        assertTrue(match.isPresent());
        assertEquals("mulled_wine", match.get().recipe().id);
        assertEquals(1.0, match.get().ingredientAccuracy(), 0.001);
    }

    @Test
    void unrelatedIngredientsReturnEmptyForSlop() {
        Map<String, Integer> cauldron = Map.of("minecraft:cobblestone", 5);
        assertTrue(BrewCalculator.matchRecipe(cauldron, defaultRecipes).isEmpty());
    }

    @Test
    void underBrewedAndOverBrewedProduceSlop() {
        BrewRecipe cider = findRecipe("apple_cider"); // min 25, opt 50, max 95
        long start = 1_000_000L;

        // 5 seconds < 12.5 hard cutoff -> Slop
        BrewData under = BrewCalculator.evaluateCauldronBrew(cider, 1.0, start, start + 5, "Steve");
        assertTrue(under.isSlop());
        assertEquals(0, under.stars());

        // 200 seconds > 142.5 hard cutoff -> Slop
        BrewData over = BrewCalculator.evaluateCauldronBrew(cider, 1.0, start, start + 200, "Steve");
        assertTrue(over.isSlop());
        assertEquals(0, over.stars());
    }

    @Test
    void optimalBrewWithoutAgingReachesFiveStars() {
        BrewRecipe mulledWine = findRecipe("mulled_wine"); // agingRequired = false, opt = 75
        long start = 1_000_000L;

        BrewData result = BrewCalculator.evaluateCauldronBrew(mulledWine, 1.0, start, start + 75, "Alex");
        assertFalse(result.isSlop());
        assertEquals(100, result.brewQuality());
        assertEquals(5, result.stars());
        assertEquals("Alex", result.brewerName());
        assertTrue(result.finalized());
    }

    @Test
    void agingRequiredDrinkCapsInitialStarsAndImprovesInBarrel() {
        BrewRecipe darkBeer = findRecipe("dark_winter_beer"); // agingRequired = true, preferred = spruce, optimalDays = 4
        long start = 1_000_000L;
        long daySec = 1200L;

        BrewData fresh = BrewCalculator.evaluateCauldronBrew(darkBeer, 1.0, start, start + 150, "Brewer");
        assertFalse(fresh.isSlop());
        assertEquals(3, fresh.stars(), "Aging-required drinks should cap at 3 stars before aging");
        assertFalse(fresh.finalized());

        // Put into spruce barrel for 4 days
        BrewData inBarrel = fresh.withAgingStarted(start + 200, "spruce");
        assertTrue(inBarrel.isAging());

        BrewData agedPreferred = BrewCalculator.evaluateBarrelAging(
                inBarrel, darkBeer, start + 200 + (4 * daySec), daySec, "spruce"
        );
        assertEquals(5, agedPreferred.stars());
        assertEquals(4 * daySec, agedPreferred.agedSeconds());
        assertFalse(agedPreferred.isAging());
        assertTrue(agedPreferred.finalized());
        assertEquals("Brewer", agedPreferred.brewerName());

        // Same aging in wrong barrel wood (oak) should score lower
        BrewData inWrongBarrel = fresh.withAgingStarted(start + 200, "oak");
        BrewData agedWrong = BrewCalculator.evaluateBarrelAging(
                inWrongBarrel, darkBeer, start + 200 + (4 * daySec), daySec, "oak"
        );
        assertTrue(agedWrong.stars() <= agedPreferred.stars());
    }

    @Test
    void multiCycleBarrelAgingAccumulatesSeconds() {
        BrewRecipe mead = findRecipe("mead"); // optimalDays = 3, preferred = cherry
        long daySec = 1200L;
        long t0 = 5_000_000L;

        BrewData fresh = BrewCalculator.evaluateCauldronBrew(mead, 1.0, t0, t0 + 110, "Nord");
        BrewData cycle1 = BrewCalculator.evaluateBarrelAging(
                fresh.withAgingStarted(t0 + 200, "cherry"), mead, t0 + 200 + daySec, daySec, "cherry"
        );
        assertEquals(daySec, cycle1.agedSeconds());

        BrewData cycle2 = BrewCalculator.evaluateBarrelAging(
                cycle1.withAgingStarted(t0 + 5000, "cherry"), mead, t0 + 5000 + (2 * daySec), daySec, "cherry"
        );
        assertEquals(3 * daySec, cycle2.agedSeconds());
        assertEquals(5, cycle2.stars());
    }

    @Test
    void signKeywordParsingDetectsRussianAndEnglishWoodTypes() {
        assertEquals("dark_oak", BarrelAgingHelper.parseWoodKeyword("Бочка: Тёмный дуб"));
        assertEquals("spruce", BarrelAgingHelper.parseWoodKeyword("Еловая выдержка"));
        assertEquals("oak", BarrelAgingHelper.parseWoodKeyword("Oak Barrel"));
        assertEquals("cherry", BarrelAgingHelper.parseWoodKeyword("Вишнёвая бочка"));
        assertEquals("crimson", BarrelAgingHelper.parseWoodKeyword("Багровое дерево"));
        assertEquals("warped", BarrelAgingHelper.parseWoodKeyword("Искажённый лес"));
        assertNull(BarrelAgingHelper.parseWoodKeyword("Просто табличка"));
    }

    @Test
    void whiskeyJagermeisterAndLvivskeMatchUnambiguouslyAndAgeToFiveStars() {
        long daySec = 1200L;
        long t0 = 10_000_000L;

        // Whiskey
        Map<String, Integer> whiskeyIng = Map.of("minecraft:wheat", 5, "minecraft:charcoal", 1, "minecraft:sugar", 1);
        var wMatch = BrewCalculator.matchRecipe(whiskeyIng, defaultRecipes).orElseThrow();
        assertEquals("whiskey", wMatch.recipe().id);
        assertEquals(1.0, wMatch.ingredientAccuracy(), 0.001);
        BrewData wFresh = BrewCalculator.evaluateCauldronBrew(wMatch.recipe(), 1.0, t0, t0 + 170, "Distiller");
        BrewData wAged = BrewCalculator.evaluateBarrelAging(wFresh.withAgingStarted(t0 + 200, "oak"), wMatch.recipe(), t0 + 200 + 5 * daySec, daySec, "oak");
        assertEquals(5, wAged.stars());

        // Jagermeister
        Map<String, Integer> jagerIng = Map.of("minecraft:sweet_berries", 3, "minecraft:fern", 2, "minecraft:honey_bottle", 1, "minecraft:cocoa_beans", 1);
        var jMatch = BrewCalculator.matchRecipe(jagerIng, defaultRecipes).orElseThrow();
        assertEquals("jagermeister", jMatch.recipe().id);
        assertEquals(1.0, jMatch.ingredientAccuracy(), 0.001);
        BrewData jFresh = BrewCalculator.evaluateCauldronBrew(jMatch.recipe(), 1.0, t0, t0 + 150, "Herbalist");
        BrewData jAged = BrewCalculator.evaluateBarrelAging(jFresh.withAgingStarted(t0 + 200, "dark_oak"), jMatch.recipe(), t0 + 200 + 4 * daySec, daySec, "dark_oak");
        assertEquals(5, jAged.stars());

        // Lvivske Rizdvyane
        Map<String, Integer> lvivIng = Map.of("minecraft:wheat", 4, "minecraft:sweet_berries", 2, "minecraft:cocoa_beans", 1, "minecraft:sugar", 1);
        var lMatch = BrewCalculator.matchRecipe(lvivIng, defaultRecipes).orElseThrow();
        assertEquals("lvivske_rizdvyane", lMatch.recipe().id);
        assertEquals(1.0, lMatch.ingredientAccuracy(), 0.001);
        BrewData lFresh = BrewCalculator.evaluateCauldronBrew(lMatch.recipe(), 1.0, t0, t0 + 120, "Brewer");
        BrewData lAged = BrewCalculator.evaluateBarrelAging(lFresh.withAgingStarted(t0 + 200, "spruce"), lMatch.recipe(), t0 + 200 + 3 * daySec, daySec, "spruce");
        assertEquals(5, lAged.stars());
    }

    @Test
    void revoMatchesUnambiguouslyAndBrewsToFiveStarsWithoutAging() {
        long t0 = 20_000_000L;
        Map<String, Integer> revoIng = Map.of(
                "minecraft:sugar", 3,
                "minecraft:redstone", 2,
                "minecraft:sweet_berries", 2,
                "minecraft:glowstone_dust", 1
        );
        var match = BrewCalculator.matchRecipe(revoIng, defaultRecipes).orElseThrow();
        assertEquals("revo", match.recipe().id);
        assertEquals(1.0, match.ingredientAccuracy(), 0.001);
        assertTrue(match.recipe().isRevoEscalation());

        BrewData fresh = BrewCalculator.evaluateCauldronBrew(match.recipe(), 1.0, t0, t0 + 55, "NightOwl");
        assertFalse(fresh.isSlop());
        assertEquals(5, fresh.stars());
        assertTrue(fresh.finalized());
    }

    @Test
    void brewPhaseTimelineMatchesFiveStarWindowExactly() {
        long t0 = 500_000L;
        assertEquals(BrewCalculator.BrewPhase.NO_RECIPE, BrewCalculator.evaluateBrewPhase(null, t0, t0 + 10));

        // Apple Cider: min=25, opt=50, max=95 -> optimalStart=43.75, optimalEnd=61.25, maxHard=142.5
        BrewRecipe cider = findRecipe("apple_cider");
        assertEquals(BrewCalculator.BrewPhase.HEATING, BrewCalculator.evaluateBrewPhase(cider, t0, t0 + 10));
        assertEquals(BrewCalculator.BrewPhase.HEATING, BrewCalculator.evaluateBrewPhase(cider, t0, t0 + 24));
        assertEquals(BrewCalculator.BrewPhase.SIMMERING, BrewCalculator.evaluateBrewPhase(cider, t0, t0 + 25));
        assertEquals(BrewCalculator.BrewPhase.SIMMERING, BrewCalculator.evaluateBrewPhase(cider, t0, t0 + 43));
        assertEquals(BrewCalculator.BrewPhase.OPTIMAL, BrewCalculator.evaluateBrewPhase(cider, t0, t0 + 44));
        assertEquals(BrewCalculator.BrewPhase.OPTIMAL, BrewCalculator.evaluateBrewPhase(cider, t0, t0 + 50));
        assertEquals(BrewCalculator.BrewPhase.OPTIMAL, BrewCalculator.evaluateBrewPhase(cider, t0, t0 + 61));
        assertEquals(BrewCalculator.BrewPhase.PASSING, BrewCalculator.evaluateBrewPhase(cider, t0, t0 + 62));
        assertEquals(BrewCalculator.BrewPhase.PASSING, BrewCalculator.evaluateBrewPhase(cider, t0, t0 + 95));
        assertEquals(BrewCalculator.BrewPhase.OVERBREWING, BrewCalculator.evaluateBrewPhase(cider, t0, t0 + 96));
        assertEquals(BrewCalculator.BrewPhase.OVERBREWING, BrewCalculator.evaluateBrewPhase(cider, t0, t0 + 142));
        assertEquals(BrewCalculator.BrewPhase.BURNT, BrewCalculator.evaluateBrewPhase(cider, t0, t0 + 143));

        // Verify OPTIMAL corresponds 1:1 with quality >= 90 (5 stars on non-aging drink) and BURNT -> slop
        for (int elapsed = 0; elapsed <= 160; elapsed++) {
            BrewCalculator.BrewPhase phase = BrewCalculator.evaluateBrewPhase(cider, t0, t0 + elapsed);
            BrewData result = BrewCalculator.evaluateCauldronBrew(cider, 1.0, t0, t0 + elapsed, "Tester");
            if (phase == BrewCalculator.BrewPhase.OPTIMAL) {
                assertEquals(5, result.stars(), "Expected 5 stars during OPTIMAL at elapsed=" + elapsed);
                assertTrue(result.brewQuality() >= 90, "Expected brewQuality >= 90 during OPTIMAL at elapsed=" + elapsed);
            } else if (phase == BrewCalculator.BrewPhase.BURNT) {
                assertTrue(result.isSlop(), "Expected slop during BURNT at elapsed=" + elapsed);
            }
        }
    }

    @Test
    void cauldronStateParsesPosKeysSafely() {
        assertEquals(new BlockPos(12, 64, -35), CauldronBrewState.parseBlockPos("minecraft:overworld|12,64,-35"));
        assertEquals(new BlockPos(-100, -10, 0), CauldronBrewState.parseBlockPos("minecraft:the_nether|-100,-10,0"));
        assertNull(CauldronBrewState.parseBlockPos(null));
        assertNull(CauldronBrewState.parseBlockPos("invalid_key"));
        assertNull(CauldronBrewState.parseBlockPos("minecraft:overworld|12,bad,5"));
    }
}
