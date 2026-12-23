package com.tavernbrew.component;

import com.tavernbrew.TavernBrewMod;
import eu.pb4.polymer.core.api.other.PolymerComponent;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;

public final class BrewDataComponents {
    public static final DataComponentType<BrewData> BREW_DATA = Registry.register(
            BuiltInRegistries.DATA_COMPONENT_TYPE,
            TavernBrewMod.id("brew_data"),
            DataComponentType.<BrewData>builder()
                    .persistent(BrewData.CODEC)
                    .cacheEncoding()
                    .build()
    );

    private BrewDataComponents() {
    }

    public static void register() {
        // Tell Polymer not to sync our custom component raw to vanilla clients.
        PolymerComponent.registerDataComponent(BREW_DATA);
    }
}
