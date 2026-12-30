package com.tavernbrew;

import com.tavernbrew.aging.BarrelAgingHelper;
import com.tavernbrew.alcohol.AlcoholManager;
import com.tavernbrew.brewing.CauldronBrewHandler;
import com.tavernbrew.command.BrewCommand;
import com.tavernbrew.command.BrewDebugCommand;
import com.tavernbrew.compat.FestiveWinterCompat;
import com.tavernbrew.component.BrewDataComponents;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.item.BrewItems;
import com.tavernbrew.network.TripEffectService;
import eu.pb4.polymer.resourcepack.api.PolymerResourcePackUtils;
import net.fabricmc.api.ModInitializer;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class TavernBrewMod implements ModInitializer {
    public static final String MOD_ID = "tavernbrew";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }

    @Override
    public void onInitialize() {
        ConfigManager.load();

        // Register mod assets & mark pack as required BEFORE item registration (strictly matching Festive Winter 0.3.0)
        if (PolymerResourcePackUtils.addModAssets(MOD_ID)) {
            LOGGER.info("TavernBrew Polymer resource pack assets registered.");
        } else {
            LOGGER.warn("TavernBrew could not register Polymer resource pack assets.");
        }
        PolymerResourcePackUtils.markAsRequired();

        BrewDataComponents.register();
        BrewItems.register();
        FestiveWinterCompat.init();
        TripEffectService.register();
        BarrelAgingHelper.register();
        CauldronBrewHandler.register();
        AlcoholManager.register();
        BrewCommand.register();
        BrewDebugCommand.register();

        LOGGER.info("TavernBrew initialized (recipes loaded: {}).", ConfigManager.getRecipes().size());
    }
}
