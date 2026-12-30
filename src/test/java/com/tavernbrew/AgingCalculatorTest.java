package com.tavernbrew;

import com.tavernbrew.aging.AgeTier;
import com.tavernbrew.aging.AgingCalculator;
import com.tavernbrew.aging.BarrelData;
import com.tavernbrew.aging.BarrelWood;
import com.tavernbrew.compat.FestiveWinterCompat;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.config.TavernBrewConfig;
import com.tavernbrew.network.TripEffectPayload;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AgingCalculatorTest {
    private static final long BASE_EPOCH = 1_767_000_000L; // 2025-12-29 UTC
    private final List<BrewRecipe> recipes = ConfigManager.createDefaultRecipes();
    private final TavernBrewConfig.AgingConfig cfg = new TavernBrewConfig.AgingConfig();

    private BrewRecipe recipe(String id) {
        return recipes.stream().filter(r -> r.id.equals(id)).findFirst().orElseThrow();
    }

    private BarrelData barrel(String recipeId, BarrelWood wood, int y, net.minecraft.resources.Identifier dim, float baseQ) {
        return new BarrelData(
                BarrelData.toRecipeIdentifier(recipeId),
                UUID.randomUUID(),
                "MasterBrewer",
                BASE_EPOCH,
                baseQ,
                wood,
                y,
                dim
        );
    }

    @Test
    void cellarRaisesQualityCapAndAcceleratesVintageThresholdBy25Percent() {
        BrewRecipe whiskey = recipe("whiskey");
        // 5.25 real days = 126 hours
        long at525Days = BASE_EPOCH + Math.round(5.25 * 24.0 * 3600.0);

        BarrelData cellarBarrel = barrel("whiskey", BarrelWood.DARK_OAK, -24, BarrelData.OVERWORLD_ID, 0.85f);
        BarrelData surfaceBarrel = barrel("whiskey", BarrelWood.DARK_OAK, 64, BarrelData.OVERWORLD_ID, 0.85f);

        AgingCalculator.AgingResult cellar = AgingCalculator.evaluate(cellarBarrel, whiskey, at525Days, cfg);
        AgingCalculator.AgingResult surface = AgingCalculator.evaluate(surfaceBarrel, whiskey, at525Days, cfg);

        assertEquals(AgingCalculator.EnvironmentZone.CELLAR, cellar.zone());
        assertEquals(AgingCalculator.EnvironmentZone.SURFACE, surface.zone());
        assertEquals(AgeTier.VINTAGE, cellar.tier(), "Cellar (Y < 0) must reach VINTAGE at 5.25 days");
        assertTrue(cellar.glint(), "VINTAGE must grant enchantment glint");
        assertEquals(AgeTier.AGED, surface.tier(), "Surface must still be AGED at 5.25 days (< 7 days)");
        assertFalse(surface.glint());

        // Cellar quality ceiling is +0.15 higher than surface cap (1.15 vs 1.00)
        assertTrue(cellar.finalQuality() > surface.finalQuality(),
                "Cellar finalQuality (" + cellar.finalQuality() + ") must exceed surface cap (" + surface.finalQuality() + ")");
        assertEquals(1.15f, cellar.finalQuality(), 0.01f);
        assertEquals(1.00f, surface.finalQuality(), 0.01f);
    }

    @Test
    void highlandSlowsAgingAndGrantsCrystalPureNegativeReduction() {
        BrewRecipe cider = recipe("apple_cider");
        long at24Hours = BASE_EPOCH + 24L * 3600L;

        BarrelData highland = barrel("apple_cider", BarrelWood.CHERRY, 148, BarrelData.OVERWORLD_ID, 0.80f);
        AgingCalculator.AgingResult res = AgingCalculator.evaluate(highland, cider, at24Hours, cfg);

        assertEquals(AgingCalculator.EnvironmentZone.HIGHLAND, res.zone());
        assertEquals(24.0, res.realHours(), 0.001);
        assertEquals(19.2, res.effectiveHours(), 0.001, "Highland (Y > 120) must age at 0.8x speed");
        assertTrue(res.crystalPure(), "Highland must set crystalPure flag");
        assertTrue(res.buildTags().contains("CRYSTAL_PURE"));
        assertEquals(0.75, res.negativeEffectMultiplier(), 0.001, "Crystal pure must cut negative effects by 25%");
        assertEquals(0.75, res.hangoverMultiplier(), 0.001, "Crystal pure must cut hangover by 25%");
        assertEquals(1.20, res.positiveDurationMultiplier(), 0.001, "Cherry wood must grant +20% positive buff duration");
    }

    @Test
    void netherSpeedsUpBy2Point5AndScorchesNonNetherWood() {
        BrewRecipe whiskey = recipe("whiskey"); // maxSafeNetherHours = 30.0
        // 15 real hours in Nether -> 37.5 effective hours (> 30.0 safe limit!)
        long at15Hours = BASE_EPOCH + 15L * 3600L;

        BarrelData oakInNether = barrel("whiskey", BarrelWood.OAK, 42, BarrelData.NETHER_ID, 0.90f);
        AgingCalculator.AgingResult oakRes = AgingCalculator.evaluate(oakInNether, whiskey, at15Hours, cfg);

        assertEquals(AgingCalculator.EnvironmentZone.NETHER, oakRes.zone());
        assertEquals(37.5, oakRes.effectiveHours(), 0.001, "Nether must multiply aging speed by 2.5x");
        assertTrue(oakRes.scorched(), "OAK in Nether beyond maxSafeNetherHours must become SCORCHED");
        assertTrue(oakRes.buildTags().contains("SCORCHED"));
        assertFalse(oakRes.glint(), "SCORCHED drinks must not have vintage glint");
        assertTrue(oakRes.finalQuality() <= 0.55f, "SCORCHED quality must drop sharply");
        assertTrue(oakRes.alcoholMultiplier() > 1.5, "SCORCHED must spike alcohol strength");

        // Compare with CRIMSON and WARPED wood in the exact same Nether spot even after 10 days (600 effective hours!)
        long at10Days = BASE_EPOCH + 10L * 24L * 3600L;
        for (BarrelWood netherWood : List.of(BarrelWood.CRIMSON, BarrelWood.WARPED)) {
            BarrelData netherBarrel = barrel("whiskey", netherWood, 42, BarrelData.NETHER_ID, 0.85f);
            AgingCalculator.AgingResult res = AgingCalculator.evaluate(netherBarrel, whiskey, at10Days, cfg);
            assertFalse(res.scorched(), netherWood + " must be thermo-resistant in Nether");
            assertTrue(res.psychedelic(), netherWood + " in Nether must unlock PSYCHEDELIC tag");
            assertTrue(res.buildTags().contains("PSYCHEDELIC"));
            assertEquals(AgeTier.VINTAGE, res.tier(), "10 real days at high quality in Nether Crimson/Warped must reach VINTAGE");
            assertTrue(res.glint());
        }
    }

    @Test
    void tierProgressionTransitionsFreshAgedVintageGrandReserve() {
        BrewRecipe lvivske = recipe("lvivske_rizdvyane");
        BarrelData spruceBarrel = barrel("lvivske_rizdvyane", BarrelWood.SPRUCE, 70, BarrelData.OVERWORLD_ID, 0.80f);

        // 12 hours -> FRESH
        AgingCalculator.AgingResult fresh = AgingCalculator.evaluate(spruceBarrel, lvivske, BASE_EPOCH + 12L * 3600L, cfg);
        assertEquals(AgeTier.FRESH, fresh.tier());
        assertFalse(fresh.glint());
        assertEquals(1.15, fresh.warmingDefensiveDurationMultiplier(), 0.001, "Spruce must extend warming/defensive buffs by +15%");

        // 24 hours -> AGED
        AgingCalculator.AgingResult aged = AgingCalculator.evaluate(spruceBarrel, lvivske, BASE_EPOCH + 24L * 3600L, cfg);
        assertEquals(AgeTier.AGED, aged.tier());
        assertFalse(aged.glint());

        // 7 days (168 hours) -> VINTAGE
        AgingCalculator.AgingResult vintage = AgingCalculator.evaluate(spruceBarrel, lvivske, BASE_EPOCH + 7L * 24L * 3600L, cfg);
        assertEquals(AgeTier.VINTAGE, vintage.tier());
        assertTrue(vintage.glint());
        assertEquals(1, vintage.positiveAmplifierBonus());
        assertTrue(vintage.positiveDurationMultiplier() >= 1.35);
        assertTrue(vintage.hangoverMultiplier() <= 0.15, "VINTAGE must nearly eliminate hangover");

        // 30 days (720 hours) -> GRAND_RESERVE
        AgingCalculator.AgingResult grand = AgingCalculator.evaluate(spruceBarrel, lvivske, BASE_EPOCH + 30L * 24L * 3600L, cfg);
        assertEquals(AgeTier.GRAND_RESERVE, grand.tier());
        assertTrue(grand.glint());
        assertEquals(5, grand.stars());
        assertEquals(1, grand.positiveAmplifierBonus());
        assertTrue(grand.positiveDurationMultiplier() >= 1.50);
    }

    @Test
    void oakReducesHangoverAndMatchesSpiritWineCategory() {
        BrewRecipe whiskey = recipe("whiskey");
        BarrelData oakBarrel = barrel("whiskey", BarrelWood.OAK, 64, BarrelData.OVERWORLD_ID, 0.75f);
        AgingCalculator.AgingResult res = AgingCalculator.evaluate(oakBarrel, whiskey, BASE_EPOCH + 24L * 3600L, cfg);
        assertTrue(res.woodMatched());
        assertEquals(0.85, res.hangoverMultiplier(), 0.001, "OAK must reduce hangover by 15%");
    }

    @Test
    void bifrostInfusedAddsTenPercentQualityAndUnlocksVintageAndGrandReserve() {
        BrewRecipe cider = recipe("apple_cider"); // prefers CHERRY, so OAK gives no wood bonus
        long at7Days = BASE_EPOCH + 7L * 24L * 3600L;
        long at30Days = BASE_EPOCH + 30L * 24L * 3600L;

        BarrelData normal = new BarrelData(
                BarrelData.toRecipeIdentifier("apple_cider"),
                UUID.randomUUID(), "Nord", BASE_EPOCH, 0.56f, BarrelWood.OAK, 64, BarrelData.OVERWORLD_ID, false
        );
        BarrelData infused = normal.withBifrostInfused(true);

        AgingCalculator.AgingResult normal7d = AgingCalculator.evaluate(normal, cider, at7Days, cfg);
        AgingCalculator.AgingResult infused7d = AgingCalculator.evaluate(infused, cider, at7Days, cfg);

        assertEquals(0.86f, normal7d.finalQuality(), 0.01f);
        assertEquals(AgeTier.AGED, normal7d.tier());
        assertFalse(normal7d.bifrostInfused());

        assertEquals(0.96f, infused7d.finalQuality(), 0.01f, "bifrostInfused must add +0.10 to final quality");
        assertEquals(AgeTier.VINTAGE, infused7d.tier(), "+0.10 Bifrost bonus must lift 0.86 -> 0.96 into VINTAGE");
        assertTrue(infused7d.bifrostInfused());
        assertTrue(infused7d.glint());
        assertTrue(infused7d.buildTags().contains("BIFROST_INFUSED"));

        AgingCalculator.AgingResult normal30d = AgingCalculator.evaluate(normal, cider, at30Days, cfg);
        AgingCalculator.AgingResult infused30d = AgingCalculator.evaluate(infused, cider, at30Days, cfg);
        assertEquals(AgeTier.AGED, normal30d.tier());
        assertEquals(AgeTier.GRAND_RESERVE, infused30d.tier(), "+0.10 Bifrost bonus must unlock GRAND_RESERVE at 30d");
    }

    @Test
    void agingRequiredDrinkDoesNotJumpToFiveStarsImmediatelyInBarrel() {
        BrewRecipe lvivske = recipe("lvivske_rizdvyane"); // agingRequired = true, optimalAgingDays = 3.0 -> 60 min at 1200s/day
        BarrelData oakBarrel = barrel("lvivske_rizdvyane", BarrelWood.OAK, 73, BarrelData.OVERWORLD_ID, 1.0f);

        // Immediately (0s), 2 min, and 20 min -> must stay capped at 3★ (never jump straight to 5★!)
        assertEquals(3, AgingCalculator.evaluate(oakBarrel, lvivske, BASE_EPOCH, cfg, 1200L).stars());
        assertEquals(3, AgingCalculator.evaluate(oakBarrel, lvivske, BASE_EPOCH + 120L, cfg, 1200L).stars());
        assertEquals(3, AgingCalculator.evaluate(oakBarrel, lvivske, BASE_EPOCH + 1200L, cfg, 1200L).stars());

        // 35 min (>= 50% of 60 min target) -> unlocks 4★
        assertEquals(4, AgingCalculator.evaluate(oakBarrel, lvivske, BASE_EPOCH + 35L * 60L, cfg, 1200L).stars());

        // 60 min (>= 100% of 60 min target) -> unlocks 5★
        assertEquals(5, AgingCalculator.evaluate(oakBarrel, lvivske, BASE_EPOCH + 60L * 60L, cfg, 1200L).stars());

        // Nether x2.5 reaches 5★ faster (24 min real = 60 min effective)
        BarrelData netherBarrel = barrel("lvivske_rizdvyane", BarrelWood.CRIMSON, 42, BarrelData.NETHER_ID, 1.0f);
        assertEquals(3, AgingCalculator.evaluate(netherBarrel, lvivske, BASE_EPOCH + 5L * 60L, cfg, 1200L).stars());
        assertEquals(5, AgingCalculator.evaluate(netherBarrel, lvivske, BASE_EPOCH + 24L * 60L, cfg, 1200L).stars());

        // Non-aging drink (pale_beer) keeps 5★ immediately
        BrewRecipe paleBeer = recipe("pale_beer");
        BarrelData paleBarrel = barrel("pale_beer", BarrelWood.OAK, 73, BarrelData.OVERWORLD_ID, 1.0f);
        assertEquals(5, AgingCalculator.evaluate(paleBarrel, paleBeer, BASE_EPOCH + 60L, cfg, 1200L).stars());
    }

    @Test
    void festiveWinterCompatIsSafeWithoutModLoaded() {
        FestiveWinterCompat.setTestOverride(null);
        assertFalse(FestiveWinterCompat.isFimbulvetrActive(null));
        assertEquals(0, FestiveWinterCompat.getRemainingSeconds(null));
    }

    @Test
    void tripEffectPayloadRoundTripsExactSixFieldsInStrictOrder() {
        TripEffectPayload original = new TripEffectPayload(
                TripEffectPayload.MODE_ASTRAL_PLANET,
                1.0f,
                0.45f,
                400,
                50,
                160.0f
        );
        var buf = Unpooled.buffer();
        TripEffectPayload.CODEC.encode(buf, original);
        TripEffectPayload decoded = TripEffectPayload.CODEC.decode(buf);
        assertEquals(0, buf.readableBytes(), "Codec must consume every byte");
        assertEquals(original, decoded);
        assertEquals("brewing:trip_effect", TripEffectPayload.ID.id().toString());
        assertEquals(new TripEffectPayload("NONE", 0.0f, 0.0f, 0, 20, 0.0f), TripEffectPayload.resetPayload());
    }
}
