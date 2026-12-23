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
            Codec.BOOL.optionalFieldOf("hangover_active", false).forGetter(PlayerAlcoholState::isHangoverActive)
    ).apply(instance, PlayerAlcoholState::new));

    private double bac;
    private boolean hangoverPending;
    private boolean hangoverActive;

    public PlayerAlcoholState() {
        this(0.0, false, false);
    }

    public PlayerAlcoholState(double bac, boolean hangoverPending, boolean hangoverActive) {
        this.bac = Math.clamp(bac, 0.0, 100.0);
        this.hangoverPending = hangoverPending;
        this.hangoverActive = hangoverActive;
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

    public boolean isEmpty() {
        return bac <= 0.001 && !hangoverPending && !hangoverActive;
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
        reduceBac(bacReduction);
    }
}
