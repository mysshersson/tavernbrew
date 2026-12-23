package com.tavernbrew.item;

import com.tavernbrew.TavernBrewMod;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Consumables;

public final class BrewItems {
    public static final Identifier BREW_DRINK_ID = TavernBrewMod.id("brew_drink");
    public static final ResourceKey<Item> BREW_DRINK_KEY = ResourceKey.create(Registries.ITEM, BREW_DRINK_ID);

    public static final Identifier RECIPE_BOOK_ID = TavernBrewMod.id("recipe_book");
    public static final ResourceKey<Item> RECIPE_BOOK_KEY = ResourceKey.create(Registries.ITEM, RECIPE_BOOK_ID);

    public static final BrewDrinkItem BREW_DRINK = Registry.register(
            BuiltInRegistries.ITEM,
            BREW_DRINK_ID,
            new BrewDrinkItem(new Item.Properties()
                    .setId(BREW_DRINK_KEY)
                    .stacksTo(16)
                    .usingConvertsTo(Items.GLASS_BOTTLE)
                    .component(DataComponents.CONSUMABLE, Consumables.DEFAULT_DRINK))
    );

    public static final RecipeBookItem RECIPE_BOOK = Registry.register(
            BuiltInRegistries.ITEM,
            RECIPE_BOOK_ID,
            new RecipeBookItem(new Item.Properties()
                    .setId(RECIPE_BOOK_KEY)
                    .stacksTo(1))
    );

    private BrewItems() {
    }

    public static void register() {
        // Triggers static initialization and registry registration.
    }
}
