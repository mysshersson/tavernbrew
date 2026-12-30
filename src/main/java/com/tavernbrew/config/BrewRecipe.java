package com.tavernbrew.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class BrewRecipe {
    public String id = "slop";
    public String displayName = "Помои";
    public String modelId = "tavernbrew:slop";
    public int colorRgb = 0x5A633A;

    /**
     * Map of vanilla/mod item IDs (e.g. "minecraft:sweet_berries") to required count.
     */
    public Map<String, Integer> ingredients = new LinkedHashMap<>();

    public int minBrewSeconds = 30;
    public int optimalBrewSeconds = 60;
    public int maxBrewSeconds = 120;

    public boolean agingRequired = false;
    public String preferredBarrel = "any";
    public double optimalAgingDays = 0.0;

    /**
     * Drink category for barrel wood affinity bonuses:
     * "spirit_wine" (OAK/DARK_OAK), "beer_winter" (SPRUCE), "cider_fruit" (CHERRY), "nether_rare" (CRIMSON/WARPED), "general".
     */
    public String category = "general";

    /**
     * Maximum safe effective hours in the Nether for non-Crimson/non-Warped barrels before scorching.
     */
    public double maxSafeNetherHours = 24.0;

    /**
     * Whether this recipe naturally carries the PSYCHEDELIC tag (also unlocked by CRIMSON/WARPED barrel aging).
     */
    public boolean psychedelic = false;

    public int alcoholStrength = 10;
    public boolean warming = false;

    /**
     * Special 3-bottle escalation mechanic (REVO):
     * 1st bottle: energetic buffs, 2nd bottle: severe nausea (no buffs), 3rd bottle: instant death.
     */
    public boolean revoEscalation = false;

    public List<EffectEntry> effects = new ArrayList<>();

    public BrewRecipe() {
    }

    public boolean isRevoEscalation() {
        return revoEscalation || "revo".equalsIgnoreCase(id);
    }

    public static final class EffectEntry {
        public String effectId = "minecraft:regeneration";
        public int baseDurationSeconds = 20;
        public int baseAmplifier = 0;
        public boolean scalesWithStars = true;

        public EffectEntry() {
        }

        public EffectEntry(String effectId, int baseDurationSeconds, int baseAmplifier, boolean scalesWithStars) {
            this.effectId = effectId;
            this.baseDurationSeconds = baseDurationSeconds;
            this.baseAmplifier = baseAmplifier;
            this.scalesWithStars = scalesWithStars;
        }
    }
}
