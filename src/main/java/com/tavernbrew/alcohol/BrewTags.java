package com.tavernbrew.alcohol;

import com.tavernbrew.TavernBrewMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

public final class BrewTags {
    public static final TagKey<Item> SOBERING_FOOD = TagKey.create(
            Registries.ITEM, TavernBrewMod.id("sobering_food")
    );
    public static final TagKey<Item> HANGOVER_CURE = TagKey.create(
            Registries.ITEM, TavernBrewMod.id("hangover_cure")
    );

    private BrewTags() {
    }
}
