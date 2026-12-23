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

    public int alcoholStrength = 10;
    public boolean warming = false;

    public List<EffectEntry> effects = new ArrayList<>();

    public BrewRecipe() {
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
