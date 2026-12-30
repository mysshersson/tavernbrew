package com.tavernbrew.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.tavernbrew.aging.BarrelAgingHelper;
import com.tavernbrew.alcohol.AlcoholManager;
import com.tavernbrew.alcohol.PlayerAlcoholState;
import com.tavernbrew.component.BrewData;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.gui.RecipeBookGui;
import com.tavernbrew.item.BrewDrinkItem;
import com.tavernbrew.item.RecipeBookItem;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.item.ItemStack;

import java.util.concurrent.CompletableFuture;

public final class BrewCommand {
    private static final SuggestionProvider<CommandSourceStack> RECIPE_SUGGESTIONS =
            SuggestionProviders.serverOnly((server, context, builder) -> {
                String remaining = builder.getRemainingLowerCase();
                for (BrewRecipe recipe : ConfigManager.getRecipes()) {
                    if (recipe.id.toLowerCase().startsWith(remaining)) {
                        builder.suggest(recipe.id);
                    }
                }
                return builder.buildFuture();
            });

    private BrewCommand() {
    }

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> registerCommands(dispatcher));
    }

    private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("brew")
                .then(Commands.literal("recipes")
                        .executes(ctx -> executeRecipes(ctx.getSource())))
                .then(Commands.literal("book")
                        .executes(ctx -> executeGiveBook(ctx.getSource())))
                .then(Commands.literal("info")
                        .executes(ctx -> executeInfo(ctx.getSource())))
                .then(Commands.literal("give")
                        .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                        .then(Commands.argument("player", EntityArgument.player())
                                .then(Commands.argument("recipeId", StringArgument.word())
                                        .suggests(RECIPE_SUGGESTIONS)
                                        .then(Commands.argument("stars", IntegerArgument.integer(1, 5))
                                                .executes(ctx -> executeGive(
                                                        ctx.getSource(),
                                                        EntityArgument.getPlayer(ctx, "player"),
                                                        StringArgument.getString(ctx, "recipeId"),
                                                        IntegerArgument.getInteger(ctx, "stars")
                                                ))))))
                .then(Commands.literal("reload")
                        .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                        .executes(ctx -> executeReload(ctx.getSource())))
        );
    }

    private static int executeRecipes(CommandSourceStack source) {
        if (source.getEntity() instanceof ServerPlayer player) {
            RecipeBookGui.open(player);
            return 1;
        }
        // Fallback for console / command blocks
        source.sendSuccess(() -> Component.literal("Рецепты TavernBrew (" + ConfigManager.getRecipes().size() + "):"), false);
        for (BrewRecipe recipe : ConfigManager.getRecipes()) {
            source.sendSuccess(() -> Component.literal(" - " + recipe.id + ": " + recipe.displayName), false);
        }
        return 1;
    }

    private static int executeGiveBook(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Команда /brew book доступна только игрокам."));
            return 0;
        }
        ItemStack book = RecipeBookItem.createBookStack();
        Component bookName = book.getHoverName().copy();
        if (!player.getInventory().add(book)) {
            player.spawnAtLocation(player.level(), book);
        }
        source.sendSuccess(() -> Component.literal("📖 Получена ")
                .withStyle(ChatFormatting.GOLD)
                .append(bookName), false);
        return 1;
    }

    private static int executeInfo(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Команда /brew info доступна только игрокам."));
            return 0;
        }
        boolean isOp = source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
        if (!ConfigManager.getConfig().allowPlayerBrewInfo && !isOp) {
            source.sendFailure(Component.literal("Просмотр BAC отключён в конфиге сервера."));
            return 0;
        }

        PlayerAlcoholState state = AlcoholManager.getStateSnapshot(player.getUUID());
        state.pruneExpiredRevo(
                BarrelAgingHelper.currentWorldSeconds(player.level()),
                ConfigManager.getConfig().revoResetWindowSeconds
        );
        PlayerAlcoholState.Stage stage = state.getStage(ConfigManager.getConfig());
        int bac = state.getBacInt();
        int filled = Math.clamp(Math.round(bac / 10.0f), 0, 10);
        String bar = "█".repeat(filled) + "░".repeat(10 - filled);

        int stageRgb = switch (stage) {
            case SOBER -> 0x8CE99A;
            case TIPSY -> 0xFFD15C;
            case DRUNK -> 0xFF922B;
            case WASTED -> 0xFF6B6B;
        };

        source.sendSuccess(() -> Component.literal("🍺 Опьянение (BAC): ")
                .withStyle(style -> style.withColor(TextColor.fromRgb(0xF5B841)))
                .append(Component.literal("[" + bar + "] ")
                        .withStyle(style -> style.withColor(TextColor.fromRgb(stageRgb))))
                .append(Component.literal(bac + "/100 • " + stage.displayName())
                        .withStyle(style -> style.withBold(true).withColor(TextColor.fromRgb(stageRgb)))), false);

        int revoCount = state.getRevoCount();
        if (revoCount > 0) {
            int revoRgb = revoCount >= 2 ? 0xFF4D4D : 0xFFD15C;
            String revoHint = revoCount >= 2 ? " ⚠ следующая банка смертельна!" : " (следующая вызовет тошноту)";
            source.sendSuccess(() -> Component.literal("⚡ REVO Energy: " + revoCount + "/3" + revoHint)
                    .withStyle(style -> style.withBold(revoCount >= 2).withColor(TextColor.fromRgb(revoRgb))), false);
        }
        return 1;
    }

    private static int executeGive(CommandSourceStack source, ServerPlayer target, String recipeId, int stars) {
        BrewRecipe recipe = ConfigManager.getRecipe(recipeId).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("Рецепт не найден: " + recipeId));
            return 0;
        }

        long agedSeconds = recipe.agingRequired
                ? Math.round(recipe.optimalAgingDays * ConfigManager.getConfig().agingDaySeconds)
                : 0L;
        BrewData data = new BrewData(
                recipe.id,
                stars * 20,
                stars,
                0L,
                agedSeconds,
                recipe.agingRequired ? recipe.preferredBarrel : BrewData.BARREL_NONE,
                source.getTextName(),
                true
        );
        if (source.getEntity() instanceof ServerPlayer giver) {
            data = data.withBrewerUuid(giver.getUUID());
        }

        ItemStack stack = BrewDrinkItem.createDrinkStack(data);
        Component drinkName = stack.getHoverName().copy();
        if (!target.getInventory().add(stack)) {
            target.spawnAtLocation(target.level(), stack);
        }

        source.sendSuccess(() -> Component.literal("Выдано ")
                .append(drinkName)
                .append(" игроку " + target.getGameProfile().name()), true);
        return 1;
    }

    private static int executeReload(CommandSourceStack source) {
        MinecraftServer server = source.getServer();
        // Async disk I/O to avoid blocking the main server tick
        CompletableFuture.runAsync(ConfigManager::load).whenComplete((unused, error) -> server.execute(() -> {
            if (error != null) {
                source.sendFailure(Component.literal("Ошибка перезагрузки конфига TavernBrew: " + error.getMessage()));
            } else {
                source.sendSuccess(() -> Component.translatable(
                        "tavernbrew.reload.success",
                        ConfigManager.getRecipes().size()
                ).withStyle(ChatFormatting.GREEN), true);
            }
        }));
        return 1;
    }
}
