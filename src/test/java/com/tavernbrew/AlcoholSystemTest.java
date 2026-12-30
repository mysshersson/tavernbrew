package com.tavernbrew;

import com.tavernbrew.alcohol.ChatSlurEngine;
import com.tavernbrew.alcohol.PlayerAlcoholState;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.config.TavernBrewConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class AlcoholSystemTest {
    private final TavernBrewConfig config = new TavernBrewConfig();

    @Test
    void soberChatIsNotSlurred() {
        String original = "Привет всем в таверне!";
        String result = ChatSlurEngine.slur(original, 25.0, config.drunkThreshold, new Random(42));
        assertEquals(original, result);
    }

    @Test
    void drunkChatStretchesVowelsOrInsertsHiccup() {
        String original = "Привет всем друзьям в нашей уютной зимней таверне!";
        String slurred = ChatSlurEngine.slur(original, 85.0, config.drunkThreshold, new Random(1337));
        assertNotEquals(original, slurred);
        assertTrue(slurred.length() >= original.length());
    }

    @Test
    void urlsArePreservedWhileSlurring() {
        String original = "Смотри https://example.com/test пожалуйста";
        String slurred = ChatSlurEngine.slur(original, 90.0, config.drunkThreshold, new Random(7));
        assertTrue(slurred.contains("https://example.com/test"));
    }

    @Test
    void bacClampsAndTransitionsStagesCorrectly() {
        PlayerAlcoholState state = new PlayerAlcoholState();
        assertEquals(PlayerAlcoholState.Stage.SOBER, state.getStage(config));

        state.addBac(20.0);
        assertEquals(PlayerAlcoholState.Stage.TIPSY, state.getStage(config));

        state.addBac(30.0); // 50
        assertEquals(PlayerAlcoholState.Stage.DRUNK, state.getStage(config));

        state.addBac(100.0); // clamped to 100
        assertEquals(100.0, state.getBac(), 0.001);
        assertEquals(PlayerAlcoholState.Stage.WASTED, state.getStage(config));

        state.reduceBac(150.0); // clamped to 0
        assertEquals(0.0, state.getBac(), 0.001);
        assertTrue(state.isEmpty());
    }

    @Test
    void sleepingAtHighBacTriggersHangoverAndCureClearsIt() {
        PlayerAlcoholState state = new PlayerAlcoholState();
        state.addBac(50.0);
        state.onStartSleep(config); // below 65
        assertFalse(state.onStopSleep());
        assertFalse(state.isHangoverActive());

        state.addBac(25.0); // 75 >= 65
        state.onStartSleep(config);
        assertTrue(state.isHangoverPending());
        assertTrue(state.onStopSleep());
        assertTrue(state.isHangoverActive());
        assertEquals(50.0, state.getBac(), 0.001);

        state.cureHangover(config.hangoverCureBacReduction);
        assertFalse(state.isHangoverActive());
        assertFalse(state.isHangoverPending());
        assertEquals(15.0, state.getBac(), 0.001);
    }

    @Test
    void revoEscalationTracksStagesResetsOnWindowAndCure() {
        PlayerAlcoholState state = new PlayerAlcoholState();
        long window = config.revoResetWindowSeconds; // 600s
        long t0 = 100_000L;

        assertEquals(1, state.recordRevoDrink(t0, window));
        assertEquals(1, state.getRevoCount());
        assertFalse(state.isEmpty(), "State with active REVO count must not be evicted while within window");

        assertEquals(2, state.recordRevoDrink(t0 + 30L, window));
        assertEquals(2, state.getRevoCount());

        assertEquals(3, state.recordRevoDrink(t0 + 60L, window));
        assertEquals(3, state.getRevoCount());

        // Milk / hangover cure resets REVO counter
        state.cureHangover(config.hangoverCureBacReduction);
        assertEquals(0, state.getRevoCount());
        assertTrue(state.isEmpty());

        // Expiration window resets REVO counter automatically
        assertEquals(1, state.recordRevoDrink(t0 + 100L, window));
        state.pruneExpiredRevo(t0 + 100L + window - 1L, window);
        assertEquals(1, state.getRevoCount());
        state.pruneExpiredRevo(t0 + 100L + window, window);
        assertEquals(0, state.getRevoCount());
        assertTrue(state.isEmpty());
    }

    @Test
    void configManagerGeneratesAndReloadsJsonFiles(@TempDir Path tempDir) throws Exception {
        ConfigManager.loadFromDirectory(tempDir);
        assertTrue(Files.exists(tempDir.resolve("config.json")));
        assertTrue(Files.exists(tempDir.resolve("recipes.json")));
        assertEquals(13, ConfigManager.getRecipes().size());
        assertTrue(ConfigManager.getRecipe("mulled_wine").isPresent());
        assertTrue(ConfigManager.getRecipe("frost_tincture").isPresent());
        assertTrue(ConfigManager.getRecipe("whiskey").isPresent());
        assertTrue(ConfigManager.getRecipe("jagermeister").isPresent());
        assertTrue(ConfigManager.getRecipe("lvivske_rizdvyane").isPresent());
        assertTrue(ConfigManager.getRecipe("revo").isPresent());
        assertTrue(ConfigManager.getRecipe("crimson_nectar").isPresent());
        assertTrue(ConfigManager.getRecipe("revo").orElseThrow().isRevoEscalation());
        assertTrue(ConfigManager.getRecipe("crimson_nectar").orElseThrow().psychedelic);
    }

    @Test
    void configManagerMigratesOlderRecipesJsonWithoutOverwritingCustomizations(@TempDir Path tempDir) throws Exception {
        // Simulate an existing 1.0.3 server with only 1 custom recipe and no recipesSchemaVersion
        Files.writeString(tempDir.resolve("config.json"), "{ \"allowPlayerBrewInfo\": false }");
        Files.writeString(tempDir.resolve("recipes.json"), """
                [
                  {
                    "id": "mulled_wine",
                    "displayName": "Авторский Глинтвейн",
                    "modelId": "tavernbrew:mulled_wine",
                    "colorRgb": 9116203,
                    "ingredients": { "minecraft:sweet_berries": 3 },
                    "minBrewSeconds": 40,
                    "optimalBrewSeconds": 75,
                    "maxBrewSeconds": 130,
                    "agingRequired": false,
                    "preferredBarrel": "oak",
                    "optimalAgingDays": 1.0,
                    "alcoholStrength": 14,
                    "warming": true,
                    "effects": []
                  }
                ]
                """);

        ConfigManager.loadFromDirectory(tempDir);
        assertEquals(13, ConfigManager.getRecipes().size());
        assertEquals("Авторский Глинтвейн", ConfigManager.getRecipe("mulled_wine").orElseThrow().displayName);
        assertTrue(ConfigManager.getRecipe("whiskey").isPresent());
        assertTrue(ConfigManager.getRecipe("jagermeister").isPresent());
        assertTrue(ConfigManager.getRecipe("lvivske_rizdvyane").isPresent());
        assertTrue(ConfigManager.getRecipe("revo").isPresent());
        assertTrue(ConfigManager.getRecipe("crimson_nectar").isPresent());
        assertTrue(ConfigManager.getRecipe("revo").orElseThrow().isRevoEscalation());
        assertEquals(TavernBrewConfig.CURRENT_RECIPES_SCHEMA_VERSION, ConfigManager.getConfig().recipesSchemaVersion);
    }
}
