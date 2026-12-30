package com.tavernbrew.alcohol;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.tavernbrew.config.TavernBrewConfig;

public final class PlayerAlcoholState {
    public enum Stage {
        SOBER("Трезв"),
        TIPSY("Лёгкий хмель"),
        DRUNK("Подшофе"),
        WASTED("В стельку");

        private final String displayName;

        Stage(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public static final Codec<PlayerAlcoholState> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.DOUBLE.optionalFieldOf("bac", 0.0).forGetter(PlayerAlcoholState::getBac),
            Codec.BOOL.optionalFieldOf("hangover_pending", false).forGetter(PlayerAlcoholState::isHangoverPending),
            Codec.BOOL.optionalFieldOf("hangover_active", false).forGetter(PlayerAlcoholState::isHangoverActive),
            Codec.INT.optionalFieldOf("revo_count", 0).forGetter(PlayerAlcoholState::getRevoCount),
            Codec.LONG.optionalFieldOf("revo_last_second", 0L).forGetter(PlayerAlcoholState::getRevoLastDrinkSecond)
    ).apply(instance, PlayerAlcoholState::new));

    private double bac;
    private boolean hangoverPending;
    private boolean hangoverActive;
    private int revoCount;
    private long revoLastDrinkSecond;
    private double hangoverMultiplier = 1.0;
    private double negativeEffectMultiplier = 1.0;

    public PlayerAlcoholState() {
        this(0.0, false, false, 0, 0L);
    }

    public PlayerAlcoholState(double bac, boolean hangoverPending, boolean hangoverActive) {
        this(bac, hangoverPending, hangoverActive, 0, 0L);
    }

    public PlayerAlcoholState(
            double bac,
            boolean hangoverPending,
            boolean hangoverActive,
            int revoCount,
            long revoLastDrinkSecond
    ) {
        this.bac = Math.clamp(bac, 0.0, 100.0);
        this.hangoverPending = hangoverPending;
        this.hangoverActive = hangoverActive;
        this.revoCount = Math.clamp(revoCount, 0, 3);
        this.revoLastDrinkSecond = Math.max(0L, revoLastDrinkSecond);
    }

    public double getBac() {
        return bac;
    }

    public int getBacInt() {
        return (int) Math.round(bac);
    }

    public void addBac(double delta) {
        this.bac = Math.clamp(this.bac + delta, 0.0, 100.0);
    }

    public void reduceBac(double amount) {
        this.bac = Math.clamp(this.bac - Math.max(0.0, amount), 0.0, 100.0);
    }

    public boolean isHangoverPending() {
        return hangoverPending;
    }

    public void setHangoverPending(boolean hangoverPending) {
        this.hangoverPending = hangoverPending;
    }

    public boolean isHangoverActive() {
        return hangoverActive;
    }

    public void setHangoverActive(boolean hangoverActive) {
        this.hangoverActive = hangoverActive;
    }

    public double getHangoverMultiplier() {
        return hangoverMultiplier;
    }

    public double getNegativeEffectMultiplier() {
        return negativeEffectMultiplier;
    }

    public void applyCraftDrinkModifiers(double hangoverMult, double negativeMult) {
        this.hangoverMultiplier = Math.clamp(hangoverMult, 0.0, 2.0);
        this.negativeEffectMultiplier = Math.clamp(negativeMult, 0.25, 2.0);
    }

    public int getRevoCount() {
        return revoCount;
    }

    public long getRevoLastDrinkSecond() {
        return revoLastDrinkSecond;
    }

    /**
     * Resets the REVO counter if more than {@code windowSeconds} have elapsed since the last REVO drink.
     */
    public void pruneExpiredRevo(long nowWorldSeconds, long windowSeconds) {
        if (revoCount <= 0 || windowSeconds <= 0L || revoLastDrinkSecond <= 0L) {
            return;
        }
        if (nowWorldSeconds - revoLastDrinkSecond >= windowSeconds) {
            resetRevo();
        }
    }

    /**
     * Records a REVO drink and returns the escalated stage (1 = buffs, 2 = severe nausea, 3 = instant death).
     */
    public int recordRevoDrink(long nowWorldSeconds, long windowSeconds) {
        pruneExpiredRevo(nowWorldSeconds, windowSeconds);
        this.revoCount = Math.min(3, this.revoCount + 1);
        this.revoLastDrinkSecond = Math.max(1L, nowWorldSeconds);
        return this.revoCount;
    }

    public void resetRevo() {
        this.revoCount = 0;
        this.revoLastDrinkSecond = 0L;
    }

    public void resetAll() {
        this.bac = 0.0;
        this.hangoverPending = false;
        this.hangoverActive = false;
        this.hangoverMultiplier = 1.0;
        this.negativeEffectMultiplier = 1.0;
        resetRevo();
    }

    public boolean isEmpty() {
        return bac <= 0.001 && !hangoverPending && !hangoverActive && revoCount <= 0;
    }

    public Stage getStage(TavernBrewConfig config) {
        if (bac >= config.wastedThreshold) {
            return Stage.WASTED;
        }
        if (bac >= config.drunkThreshold) {
            return Stage.DRUNK;
        }
        if (bac >= config.tipsyThreshold) {
            return Stage.TIPSY;
        }
        return Stage.SOBER;
    }

    public void onStartSleep(TavernBrewConfig config) {
        if (bac >= config.hangoverSleepThreshold) {
            hangoverPending = true;
        }
    }

    /**
     * Called when player wakes up. Returns true if a hangover should be applied.
     */
    public boolean onStopSleep() {
        if (hangoverPending) {
            hangoverPending = false;
            hangoverActive = true;
            // Sleeping sobers the player up partially but leaves a hangover
            reduceBac(25.0);
            return true;
        }
        return false;
    }

    public void cureHangover(double bacReduction) {
        hangoverPending = false;
        hangoverActive = false;
        resetRevo();
        reduceBac(bacReduction);
    }
}
