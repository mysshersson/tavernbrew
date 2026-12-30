package com.tavernbrew.aging;

import com.mojang.serialization.Codec;

import java.util.Locale;

public enum AgeTier {
    FRESH("Свежий", "", 0xF8F1E5),
    AGED("Выдержанный", "Выдержанный ", 0xF4A261),
    VINTAGE("Винтаж", "Винтажный ", 0xFFD15C),
    GRAND_RESERVE("Реликвия", "✦ Реликтовый ", 0xFFB703);

    public static final Codec<AgeTier> CODEC = Codec.STRING.xmap(
            AgeTier::fromString,
            AgeTier::name
    );

    private final String displayName;
    private final String titlePrefix;
    private final int colorRgb;

    AgeTier(String displayName, String titlePrefix, int colorRgb) {
        this.displayName = displayName;
        this.titlePrefix = titlePrefix;
        this.colorRgb = colorRgb;
    }

    public String displayName() {
        return displayName;
    }

    public String titlePrefix() {
        return titlePrefix;
    }

    public int colorRgb() {
        return colorRgb;
    }

    public boolean grantsGlint() {
        return this == VINTAGE || this == GRAND_RESERVE;
    }

    public static AgeTier fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return FRESH;
        }
        try {
            return AgeTier.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return FRESH;
        }
    }
}
