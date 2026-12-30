package com.tavernbrew.aging;

import com.mojang.serialization.Codec;

import java.util.Locale;

public enum BarrelWood {
    OAK("oak", "Дуб"),
    DARK_OAK("dark_oak", "Тёмный дуб"),
    SPRUCE("spruce", "Ель"),
    CHERRY("cherry", "Вишня"),
    CRIMSON("crimson", "Багровое дерево"),
    WARPED("warped", "Искажённое дерево"),
    OTHER("other", "Древесина");

    public static final Codec<BarrelWood> CODEC = Codec.STRING.xmap(
            BarrelWood::fromString,
            BarrelWood::serializedName
    );

    private final String serializedName;
    private final String displayName;

    BarrelWood(String serializedName, String displayName) {
        this.serializedName = serializedName;
        this.displayName = displayName;
    }

    public String serializedName() {
        return serializedName;
    }

    public String displayName() {
        return displayName;
    }

    public boolean isNetherHeatResistant() {
        return this == CRIMSON || this == WARPED;
    }

    public static BarrelWood fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return OAK;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        return switch (normalized) {
            case "oak", "дуб" -> OAK;
            case "dark_oak", "darkoak", "тёмный_дуб", "темный_дуб" -> DARK_OAK;
            case "spruce", "ель" -> SPRUCE;
            case "cherry", "вишня" -> CHERRY;
            case "crimson", "багровое_дерево", "багровый" -> CRIMSON;
            case "warped", "искажённое_дерево", "искаженное_дерево", "искажённый", "искаженный" -> WARPED;
            case "other", "any", "none", "birch", "jungle", "acacia", "mangrove", "bamboo", "pale_oak" -> OTHER;
            default -> {
                for (BarrelWood wood : values()) {
                    if (wood.name().equalsIgnoreCase(normalized)) {
                        yield wood;
                    }
                }
                yield OTHER;
            }
        };
    }
}
