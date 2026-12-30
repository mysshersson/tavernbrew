package com.tavernbrew.config;

public final class TavernBrewConfig {
    public static final int CURRENT_RECIPES_SCHEMA_VERSION = 3;

    /**
     * Tracks default recipe migrations so upgrading the mod automatically adds new default drinks
     * to existing recipes.json without overwriting admin edits.
     */
    public int recipesSchemaVersion = 0;

    /**
     * How many real-world seconds count as 1 aging day in a barrel.
     * Default: 1200 seconds (20 minutes = 1 Minecraft day).
     */
    public long agingDaySeconds = 1200L;

    /**
     * Time window in seconds before a player's REVO bottle counter resets automatically.
     * Default: 600 seconds (10 minutes). Also resets immediately on death or milk / hangover cure.
     */
    public long revoResetWindowSeconds = 600L;

    /**
     * Maximum MSPT before decorative particles and sway impulses are skipped.
     */
    public double msptGuardThreshold = 35.0;

    /**
     * Emit phased timing particles above active brewing cauldrons (once per second, only when players are nearby).
     */
    public boolean enableCauldronParticles = true;

    /**
     * BAC decay applied every 120 ticks (6 seconds).
     */
    public double bacDecayPerInterval = 1.5;

    /**
     * Enable chat slurring at BAC >= 40.
     */
    public boolean enableChatSlur = true;

    /**
     * Enable mild walking sway impulse at BAC >= 40.
     */
    public boolean enableWalkingSway = true;

    /**
     * Allow non-op players to run /brew info.
     */
    public boolean allowPlayerBrewInfo = true;

    /**
     * BAC threshold for mild tipsy stage.
     */
    public int tipsyThreshold = 15;

    /**
     * BAC threshold for drunk stage (chat slur, hiccups, sway).
     */
    public int drunkThreshold = 40;

    /**
     * BAC threshold for wasted stage (nausea, slowness).
     */
    public int wastedThreshold = 75;

    /**
     * BAC threshold for waking up with a hangover after sleeping.
     */
    public int hangoverSleepThreshold = 65;

    /**
     * Hangover Slowness I duration in seconds.
     */
    public int hangoverDurationSeconds = 50;

    /**
     * BAC reduction when eating regular food.
     */
    public double foodBacReduction = 6.0;

    /**
     * BAC reduction when eating #tavernbrew:sobering_food.
     */
    public double soberingFoodBacReduction = 18.0;

    /**
     * BAC reduction when consuming milk or #tavernbrew:hangover_cure.
     */
    public double hangoverCureBacReduction = 35.0;

    /**
     * Max ingredients allowed per cauldron brew session.
     */
    public int maxIngredientsPerCauldron = 16;

    /**
     * Number of bottles a single full cauldron brew yields before emptying.
     */
    public int bottlesPerCauldron = 3;
}
