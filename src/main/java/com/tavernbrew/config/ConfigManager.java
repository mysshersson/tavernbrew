package com.tavernbrew.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.tavernbrew.TavernBrewMod;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class ConfigManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Type RECIPE_LIST_TYPE = new TypeToken<List<BrewRecipe>>() {}.getType();

    private static volatile TavernBrewConfig config = new TavernBrewConfig();
    private static volatile Map<String, BrewRecipe> recipesById = Collections.emptyMap();
    private static volatile List<BrewRecipe> recipeList = Collections.emptyList();
    private static volatile Set<String> knownIngredients = Collections.emptySet();
    private static volatile Map<String, Identifier> parsedModelIds = Collections.emptyMap();
    private static volatile int reloadGeneration = 0;

    private ConfigManager() {
    }

    public static TavernBrewConfig getConfig() {
        return config;
    }

    public static List<BrewRecipe> getRecipes() {
        return recipeList;
    }

    public static Optional<BrewRecipe> getRecipe(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(recipesById.get(id));
    }

    public static boolean isKnownIngredient(String itemId) {
        return itemId != null && knownIngredients.contains(itemId);
    }

    public static @Nullable Identifier getParsedModelId(String recipeId) {
        return recipeId != null ? parsedModelIds.get(recipeId) : null;
    }

    public static int getReloadGeneration() {
        return reloadGeneration;
    }

    public static Path getConfigDir() {
        return FabricLoader.getInstance().getConfigDir().resolve(TavernBrewMod.MOD_ID);
    }

    /**
     * Loads config.json and recipes.json from disk (creating defaults if missing).
     * Intended to be called at mod startup or asynchronously / on explicit /brew reload.
     */
    public static synchronized void load() {
        Path dir = getConfigDir();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            TavernBrewMod.LOGGER.error("Failed to create config directory {}", dir, e);
            applyRecipes(createDefaultRecipes());
            return;
        }

        Path configPath = dir.resolve("config.json");
        Path recipesPath = dir.resolve("recipes.json");

        config = loadOrCreateConfig(configPath);
        List<BrewRecipe> loadedRecipes = loadOrCreateRecipes(recipesPath, configPath, config);
        applyRecipes(loadedRecipes);
    }

    /**
     * Loads config and recipes directly from a custom directory (useful for unit tests).
     */
    public static synchronized void loadFromDirectory(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path configPath = dir.resolve("config.json");
        Path recipesPath = dir.resolve("recipes.json");
        config = loadOrCreateConfig(configPath);
        applyRecipes(loadOrCreateRecipes(recipesPath, configPath, config));
    }

    private static TavernBrewConfig loadOrCreateConfig(Path path) {
        if (!Files.exists(path)) {
            TavernBrewConfig defaults = new TavernBrewConfig();
            defaults.recipesSchemaVersion = TavernBrewConfig.CURRENT_RECIPES_SCHEMA_VERSION;
            writeJson(path, defaults);
            return defaults;
        }
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            TavernBrewConfig parsed = GSON.fromJson(reader, TavernBrewConfig.class);
            if (parsed == null) {
                return new TavernBrewConfig();
            }
            if (parsed.aging == null) {
                parsed.aging = new TavernBrewConfig.AgingConfig();
            }
            return parsed;
        } catch (Exception e) {
            TavernBrewMod.LOGGER.error("Failed to read {}, using defaults", path, e);
            return new TavernBrewConfig();
        }
    }

    private static List<BrewRecipe> loadOrCreateRecipes(Path recipesPath, Path configPath, TavernBrewConfig cfg) {
        if (!Files.exists(recipesPath)) {
            List<BrewRecipe> defaults = createDefaultRecipes();
            writeJson(recipesPath, defaults);
            if (cfg.recipesSchemaVersion < TavernBrewConfig.CURRENT_RECIPES_SCHEMA_VERSION) {
                cfg.recipesSchemaVersion = TavernBrewConfig.CURRENT_RECIPES_SCHEMA_VERSION;
                writeJson(configPath, cfg);
            }
            return defaults;
        }
        try (Reader reader = Files.newBufferedReader(recipesPath, StandardCharsets.UTF_8)) {
            List<BrewRecipe> parsed = GSON.fromJson(reader, RECIPE_LIST_TYPE);
            if (parsed == null || parsed.isEmpty()) {
                return createDefaultRecipes();
            }
            if (cfg.recipesSchemaVersion < TavernBrewConfig.CURRENT_RECIPES_SCHEMA_VERSION) {
                List<BrewRecipe> merged = new ArrayList<>(parsed);
                java.util.Set<String> existingIds = new java.util.HashSet<>();
                for (BrewRecipe r : merged) {
                    if (r != null && r.id != null) {
                        existingIds.add(r.id);
                    }
                }
                int added = 0;
                for (BrewRecipe def : createDefaultRecipes()) {
                    if (!existingIds.contains(def.id)) {
                        merged.add(def);
                        added++;
                    }
                }
                if (added > 0) {
                    writeJson(recipesPath, merged);
                    TavernBrewMod.LOGGER.info("Migrated recipes.json: added {} new default recipe(s).", added);
                }
                cfg.recipesSchemaVersion = TavernBrewConfig.CURRENT_RECIPES_SCHEMA_VERSION;
                writeJson(configPath, cfg);
                return merged;
            }
            return parsed;
        } catch (Exception e) {
            TavernBrewMod.LOGGER.error("Failed to read {}, using default recipes", recipesPath, e);
            return createDefaultRecipes();
        }
    }

    private static void writeJson(Path path, Object data) {
        try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            GSON.toJson(data, writer);
        } catch (IOException e) {
            TavernBrewMod.LOGGER.error("Failed to write {}", path, e);
        }
    }

    private static void applyRecipes(List<BrewRecipe> recipes) {
        Map<String, BrewRecipe> map = new LinkedHashMap<>();
        List<BrewRecipe> list = new ArrayList<>();
        Set<String> ingredients = new HashSet<>();
        Map<String, Identifier> models = new HashMap<>();
        for (BrewRecipe recipe : recipes) {
            if (recipe == null || recipe.id == null || recipe.id.isBlank()) {
                continue;
            }
            map.put(recipe.id, recipe);
            list.add(recipe);
            if (recipe.ingredients != null) {
                ingredients.addAll(recipe.ingredients.keySet());
            }
            if (recipe.modelId != null && !recipe.modelId.isBlank()) {
                Identifier parsed = Identifier.tryParse(recipe.modelId);
                if (parsed != null) {
                    models.put(recipe.id, parsed);
                }
            }
        }
        recipesById = Collections.unmodifiableMap(map);
        recipeList = Collections.unmodifiableList(list);
        knownIngredients = Set.copyOf(ingredients);
        parsedModelIds = Map.copyOf(models);
        reloadGeneration++;
    }

    public static List<BrewRecipe> createDefaultRecipes() {
        List<BrewRecipe> list = new ArrayList<>();

        // 1. Глинтвейн (сладкие ягоды + сахар + какао) — низкая крепость, согрев + Регенерация I
        BrewRecipe mulledWine = new BrewRecipe();
        mulledWine.id = "mulled_wine";
        mulledWine.displayName = "Глинтвейн";
        mulledWine.modelId = "tavernbrew:mulled_wine";
        mulledWine.colorRgb = 0x8B1A2B;
        mulledWine.ingredients.put("minecraft:sweet_berries", 3);
        mulledWine.ingredients.put("minecraft:sugar", 1);
        mulledWine.ingredients.put("minecraft:cocoa_beans", 1);
        mulledWine.minBrewSeconds = 40;
        mulledWine.optimalBrewSeconds = 75;
        mulledWine.maxBrewSeconds = 130;
        mulledWine.agingRequired = false;
        mulledWine.preferredBarrel = "oak";
        mulledWine.optimalAgingDays = 1.0;
        mulledWine.category = "spirit_wine";
        mulledWine.maxSafeNetherHours = 24.0;
        mulledWine.alcoholStrength = 14;
        mulledWine.warming = true;
        mulledWine.effects.add(new BrewRecipe.EffectEntry("minecraft:regeneration", 20, 0, true));
        list.add(mulledWine);

        // 2. Медовуха (мёд + ягоды, выдержка) — средняя крепость, Спешка I + согрев
        BrewRecipe mead = new BrewRecipe();
        mead.id = "mead";
        mead.displayName = "Медовуха";
        mead.modelId = "tavernbrew:mead";
        mead.colorRgb = 0xE5A324;
        mead.ingredients.put("minecraft:honey_bottle", 2);
        mead.ingredients.put("minecraft:sweet_berries", 2);
        mead.minBrewSeconds = 60;
        mead.optimalBrewSeconds = 110;
        mead.maxBrewSeconds = 180;
        mead.agingRequired = true;
        mead.preferredBarrel = "cherry";
        mead.optimalAgingDays = 3.0;
        mead.category = "cider_fruit";
        mead.maxSafeNetherHours = 24.0;
        mead.alcoholStrength = 22;
        mead.warming = true;
        mead.effects.add(new BrewRecipe.EffectEntry("minecraft:haste", 45, 0, true));
        list.add(mead);

        // 3. Тёмное зимнее пиво (пшеница + какао + еловый саженец, выдержка) — средняя крепость, Сопротивление I
        BrewRecipe darkWinterBeer = new BrewRecipe();
        darkWinterBeer.id = "dark_winter_beer";
        darkWinterBeer.displayName = "Тёмное зимнее пиво";
        darkWinterBeer.modelId = "tavernbrew:dark_winter_beer";
        darkWinterBeer.colorRgb = 0x3B2114;
        darkWinterBeer.ingredients.put("minecraft:wheat", 4);
        darkWinterBeer.ingredients.put("minecraft:cocoa_beans", 2);
        darkWinterBeer.ingredients.put("minecraft:spruce_sapling", 1);
        darkWinterBeer.minBrewSeconds = 90;
        darkWinterBeer.optimalBrewSeconds = 150;
        darkWinterBeer.maxBrewSeconds = 240;
        darkWinterBeer.agingRequired = true;
        darkWinterBeer.preferredBarrel = "spruce";
        darkWinterBeer.optimalAgingDays = 4.0;
        darkWinterBeer.category = "beer_winter";
        darkWinterBeer.maxSafeNetherHours = 20.0;
        darkWinterBeer.alcoholStrength = 24;
        darkWinterBeer.warming = true;
        darkWinterBeer.effects.add(new BrewRecipe.EffectEntry("minecraft:resistance", 45, 0, true));
        list.add(darkWinterBeer);

        // 4. Эгг-ног (молоко + яйцо + сахар + пшеница) — средняя крепость, Поглощение I
        BrewRecipe eggnog = new BrewRecipe();
        eggnog.id = "eggnog";
        eggnog.displayName = "Эгг-ног";
        eggnog.modelId = "tavernbrew:eggnog";
        eggnog.colorRgb = 0xF3E2B3;
        eggnog.ingredients.put("minecraft:milk_bucket", 1);
        eggnog.ingredients.put("minecraft:egg", 2);
        eggnog.ingredients.put("minecraft:sugar", 2);
        eggnog.ingredients.put("minecraft:wheat", 1);
        eggnog.minBrewSeconds = 45;
        eggnog.optimalBrewSeconds = 80;
        eggnog.maxBrewSeconds = 140;
        eggnog.agingRequired = false;
        eggnog.preferredBarrel = "spruce";
        eggnog.optimalAgingDays = 1.0;
        eggnog.category = "beer_winter";
        eggnog.maxSafeNetherHours = 16.0;
        eggnog.alcoholStrength = 20;
        eggnog.warming = true;
        eggnog.effects.add(new BrewRecipe.EffectEntry("minecraft:absorption", 60, 0, true));
        list.add(eggnog);

        // 5. Яблочный сидр (яблоки + сахар) — низкая крепость, быстрая варка, Скорость I
        BrewRecipe appleCider = new BrewRecipe();
        appleCider.id = "apple_cider";
        appleCider.displayName = "Яблочный сидр";
        appleCider.modelId = "tavernbrew:apple_cider";
        appleCider.colorRgb = 0xD98B26;
        appleCider.ingredients.put("minecraft:apple", 4);
        appleCider.ingredients.put("minecraft:sugar", 2);
        appleCider.minBrewSeconds = 25;
        appleCider.optimalBrewSeconds = 50;
        appleCider.maxBrewSeconds = 95;
        appleCider.agingRequired = false;
        appleCider.preferredBarrel = "cherry";
        appleCider.optimalAgingDays = 1.0;
        appleCider.category = "cider_fruit";
        appleCider.maxSafeNetherHours = 20.0;
        appleCider.alcoholStrength = 12;
        appleCider.warming = false;
        appleCider.effects.add(new BrewRecipe.EffectEntry("minecraft:speed", 40, 0, true));
        list.add(appleCider);

        // 6. Морозная настойка (картофель + лёд, долгая варка/выдержка) — высокая крепость, Сила II (коротко)
        BrewRecipe frostTincture = new BrewRecipe();
        frostTincture.id = "frost_tincture";
        frostTincture.displayName = "Морозная настойка";
        frostTincture.modelId = "tavernbrew:frost_tincture";
        frostTincture.colorRgb = 0x7FD6F7;
        frostTincture.ingredients.put("minecraft:potato", 4);
        frostTincture.ingredients.put("minecraft:ice", 2);
        frostTincture.minBrewSeconds = 120;
        frostTincture.optimalBrewSeconds = 200;
        frostTincture.maxBrewSeconds = 320;
        frostTincture.agingRequired = true;
        frostTincture.preferredBarrel = "oak";
        frostTincture.optimalAgingDays = 5.0;
        frostTincture.category = "spirit_wine";
        frostTincture.maxSafeNetherHours = 18.0;
        frostTincture.alcoholStrength = 38;
        frostTincture.warming = false;
        frostTincture.effects.add(new BrewRecipe.EffectEntry("minecraft:strength", 18, 1, true));
        list.add(frostTincture);

        // 7. Светлое пиво (базовый вне-сезонный крафт)
        BrewRecipe paleBeer = new BrewRecipe();
        paleBeer.id = "pale_beer";
        paleBeer.displayName = "Светлое пиво";
        paleBeer.modelId = "tavernbrew:pale_beer";
        paleBeer.colorRgb = 0xDFB13B;
        paleBeer.ingredients.put("minecraft:wheat", 4);
        paleBeer.ingredients.put("minecraft:sugar", 1);
        paleBeer.minBrewSeconds = 40;
        paleBeer.optimalBrewSeconds = 75;
        paleBeer.maxBrewSeconds = 135;
        paleBeer.agingRequired = false;
        paleBeer.preferredBarrel = "spruce";
        paleBeer.optimalAgingDays = 2.0;
        paleBeer.category = "beer_winter";
        paleBeer.maxSafeNetherHours = 20.0;
        paleBeer.alcoholStrength = 16;
        paleBeer.warming = false;
        paleBeer.effects.add(new BrewRecipe.EffectEntry("minecraft:haste", 30, 0, true));
        list.add(paleBeer);

        // 8. Тавернский эль (базовый вне-сезонный крафт с выдержкой)
        BrewRecipe tavernAle = new BrewRecipe();
        tavernAle.id = "tavern_ale";
        tavernAle.displayName = "Тавернский эль";
        tavernAle.modelId = "tavernbrew:tavern_ale";
        tavernAle.colorRgb = 0xA8581C;
        tavernAle.ingredients.put("minecraft:wheat", 3);
        tavernAle.ingredients.put("minecraft:sweet_berries", 1);
        tavernAle.ingredients.put("minecraft:honey_bottle", 1);
        tavernAle.minBrewSeconds = 60;
        tavernAle.optimalBrewSeconds = 110;
        tavernAle.maxBrewSeconds = 180;
        tavernAle.agingRequired = true;
        tavernAle.preferredBarrel = "spruce";
        tavernAle.optimalAgingDays = 3.0;
        tavernAle.category = "beer_winter";
        tavernAle.maxSafeNetherHours = 24.0;
        tavernAle.alcoholStrength = 20;
        tavernAle.warming = false;
        tavernAle.effects.add(new BrewRecipe.EffectEntry("minecraft:absorption", 45, 0, true));
        list.add(tavernAle);

        // 9. Виски (пшеница + древесный уголь + сахар, долгая выдержка в дубе) — высокая крепость, Сила I + Сопротивление I + согрев
        BrewRecipe whiskey = new BrewRecipe();
        whiskey.id = "whiskey";
        whiskey.displayName = "Виски";
        whiskey.modelId = "tavernbrew:whiskey";
        whiskey.colorRgb = 0xC96D18;
        whiskey.ingredients.put("minecraft:wheat", 5);
        whiskey.ingredients.put("minecraft:charcoal", 1);
        whiskey.ingredients.put("minecraft:sugar", 1);
        whiskey.minBrewSeconds = 100;
        whiskey.optimalBrewSeconds = 170;
        whiskey.maxBrewSeconds = 260;
        whiskey.agingRequired = true;
        whiskey.preferredBarrel = "oak";
        whiskey.optimalAgingDays = 5.0;
        whiskey.category = "spirit_wine";
        whiskey.maxSafeNetherHours = 30.0;
        whiskey.alcoholStrength = 36;
        whiskey.warming = true;
        whiskey.effects.add(new BrewRecipe.EffectEntry("minecraft:strength", 25, 0, true));
        whiskey.effects.add(new BrewRecipe.EffectEntry("minecraft:resistance", 30, 0, true));
        list.add(whiskey);

        // 10. Ягермейстер (ягоды + папоротник + мёд + какао, выдержка в тёмном дубе) — травяной биттер, Регенерация I + Скорость I + согрев
        BrewRecipe jagermeister = new BrewRecipe();
        jagermeister.id = "jagermeister";
        jagermeister.displayName = "Ягермейстер";
        jagermeister.modelId = "tavernbrew:jagermeister";
        jagermeister.colorRgb = 0x3E1B0E;
        jagermeister.ingredients.put("minecraft:sweet_berries", 3);
        jagermeister.ingredients.put("minecraft:fern", 2);
        jagermeister.ingredients.put("minecraft:honey_bottle", 1);
        jagermeister.ingredients.put("minecraft:cocoa_beans", 1);
        jagermeister.minBrewSeconds = 90;
        jagermeister.optimalBrewSeconds = 150;
        jagermeister.maxBrewSeconds = 230;
        jagermeister.agingRequired = true;
        jagermeister.preferredBarrel = "dark_oak";
        jagermeister.optimalAgingDays = 4.0;
        jagermeister.category = "spirit_wine";
        jagermeister.maxSafeNetherHours = 28.0;
        jagermeister.alcoholStrength = 35;
        jagermeister.warming = true;
        jagermeister.effects.add(new BrewRecipe.EffectEntry("minecraft:regeneration", 25, 0, true));
        jagermeister.effects.add(new BrewRecipe.EffectEntry("minecraft:speed", 40, 0, true));
        list.add(jagermeister);

        // 11. Львівське Різдвяне (пшеница + сладкие ягоды + какао + сахар, выдержка в еловой бочке) — пряное рождественское пиво
        BrewRecipe lvivske = new BrewRecipe();
        lvivske.id = "lvivske_rizdvyane";
        lvivske.displayName = "Львівське Різдвяне";
        lvivske.modelId = "tavernbrew:lvivske_rizdvyane";
        lvivske.colorRgb = 0x542614;
        lvivske.ingredients.put("minecraft:wheat", 4);
        lvivske.ingredients.put("minecraft:sweet_berries", 2);
        lvivske.ingredients.put("minecraft:cocoa_beans", 1);
        lvivske.ingredients.put("minecraft:sugar", 1);
        lvivske.minBrewSeconds = 70;
        lvivske.optimalBrewSeconds = 120;
        lvivske.maxBrewSeconds = 190;
        lvivske.agingRequired = true;
        lvivske.preferredBarrel = "spruce";
        lvivske.optimalAgingDays = 3.0;
        lvivske.category = "beer_winter";
        lvivske.maxSafeNetherHours = 22.0;
        lvivske.alcoholStrength = 18;
        lvivske.warming = true;
        lvivske.effects.add(new BrewRecipe.EffectEntry("minecraft:regeneration", 20, 0, true));
        lvivske.effects.add(new BrewRecipe.EffectEntry("minecraft:haste", 45, 0, true));
        list.add(lvivske);

        // 12. REVO Energy (сахар + редстоун + сладкие ягоды + светопыль) — 1-я: баффы, 2-я: лютая тошнота, 3-я: мгновенная смерть
        BrewRecipe revo = new BrewRecipe();
        revo.id = "revo";
        revo.displayName = "REVO Energy";
        revo.modelId = "tavernbrew:revo";
        revo.colorRgb = 0xE63946;
        revo.ingredients.put("minecraft:sugar", 3);
        revo.ingredients.put("minecraft:redstone", 2);
        revo.ingredients.put("minecraft:sweet_berries", 2);
        revo.ingredients.put("minecraft:glowstone_dust", 1);
        revo.minBrewSeconds = 30;
        revo.optimalBrewSeconds = 55;
        revo.maxBrewSeconds = 100;
        revo.agingRequired = false;
        revo.preferredBarrel = "cherry";
        revo.optimalAgingDays = 1.0;
        revo.category = "cider_fruit";
        revo.maxSafeNetherHours = 12.0;
        revo.alcoholStrength = 18;
        revo.warming = false;
        revo.revoEscalation = true;
        revo.effects.add(new BrewRecipe.EffectEntry("minecraft:speed", 50, 1, true));
        revo.effects.add(new BrewRecipe.EffectEntry("minecraft:haste", 50, 1, true));
        revo.effects.add(new BrewRecipe.EffectEntry("minecraft:jump_boost", 45, 0, true));
        revo.effects.add(new BrewRecipe.EffectEntry("minecraft:strength", 30, 0, true));
        list.add(revo);

        // 13. Багровый нектар (незер-нарост + багровый гриб + огненный порошок + сахар) — адская перегонка, PSYCHEDELIC
        BrewRecipe crimsonNectar = new BrewRecipe();
        crimsonNectar.id = "crimson_nectar";
        crimsonNectar.displayName = "Багровый нектар";
        crimsonNectar.modelId = "tavernbrew:crimson_nectar";
        crimsonNectar.colorRgb = 0xB5179E;
        crimsonNectar.ingredients.put("minecraft:nether_wart", 3);
        crimsonNectar.ingredients.put("minecraft:crimson_fungus", 2);
        crimsonNectar.ingredients.put("minecraft:blaze_powder", 1);
        crimsonNectar.ingredients.put("minecraft:sugar", 1);
        crimsonNectar.minBrewSeconds = 80;
        crimsonNectar.optimalBrewSeconds = 140;
        crimsonNectar.maxBrewSeconds = 220;
        crimsonNectar.agingRequired = true;
        crimsonNectar.preferredBarrel = "crimson";
        crimsonNectar.optimalAgingDays = 3.0;
        crimsonNectar.category = "nether_rare";
        crimsonNectar.maxSafeNetherHours = 48.0;
        crimsonNectar.psychedelic = true;
        crimsonNectar.alcoholStrength = 34;
        crimsonNectar.warming = true;
        crimsonNectar.effects.add(new BrewRecipe.EffectEntry("minecraft:night_vision", 60, 0, true));
        crimsonNectar.effects.add(new BrewRecipe.EffectEntry("minecraft:slow_falling", 35, 0, true));
        crimsonNectar.effects.add(new BrewRecipe.EffectEntry("minecraft:regeneration", 20, 0, true));
        list.add(crimsonNectar);

        return list;
    }
}
