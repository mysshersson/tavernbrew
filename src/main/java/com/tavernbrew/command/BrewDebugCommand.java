package com.tavernbrew.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.tavernbrew.aging.AgingCalculator;
import com.tavernbrew.aging.BarrelData;
import com.tavernbrew.aging.BarrelWood;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.item.BrewDrinkItem;
import com.tavernbrew.network.TripEffectPayload;
import com.tavernbrew.network.TripEffectService;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.BooleanArgument;
import net.minecraft.commands.arguments.DoubleArgument;
import net.minecraft.commands.arguments.FloatArgument;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.item.ItemStack;

import java.time.Instant;
import java.util.List;

/**
 * Admin debug commands (permission level 2 / GAMEMASTER):
 * - /brewdebug simulate <recipe> <hours> <wood> <y> <dimension>
 * - /brewdebug trip <sway|planet|astral|off> [intensity] [seconds]
 */
public final class BrewDebugCommand {
    private static final SuggestionProvider<CommandSourceStack> RECIPE_SUGGESTIONS =
            SuggestionProviders.serverOnly((server, context, builder) -> {
                String rem = builder.getRemainingLowerCase();
                for (BrewRecipe recipe : ConfigManager.getRecipes()) {
                    if (recipe.id.toLowerCase().startsWith(rem)) {
                        builder.suggest(recipe.id);
                    }
                }
                return builder.buildFuture();
            });

    private static final SuggestionProvider<CommandSourceStack> WOOD_SUGGESTIONS =
            SuggestionProviders.serverOnly((server, context, builder) -> {
                String rem = builder.getRemainingLowerCase();
                for (BarrelWood wood : BarrelWood.values()) {
                    if (wood.serializedName().startsWith(rem)) {
                        builder.suggest(wood.serializedName());
                    }
                }
                return builder.buildFuture();
            });

    private static final SuggestionProvider<CommandSourceStack> DIMENSION_SUGGESTIONS =
            SuggestionProviders.serverOnly((server, context, builder) -> {
                String rem = builder.getRemainingLowerCase();
                for (String dim : List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end")) {
                    if (dim.startsWith(rem)) {
                        builder.suggest(dim);
                    }
                }
                return builder.buildFuture();
            });

    private BrewDebugCommand() {
    }

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> registerCommands(dispatcher));
    }

    private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        var tripNode = Commands.literal("trip")
                .then(Commands.literal("status")
                        .executes(ctx -> executeTripStatus(ctx.getSource())))
                .then(Commands.literal("off")
                        .executes(ctx -> executeTrip(ctx.getSource(), TripEffectPayload.MODE_NONE, 0.0f, 0)))
                .then(buildTripSubcommand("sway", TripEffectPayload.MODE_SWAY, 0.65f, 15))
                .then(buildTripSubcommand("double", TripEffectPayload.MODE_DOUBLE_VISION, 0.85f, 15))
                .then(buildTripSubcommand("frost", TripEffectPayload.MODE_FROST_TUNNEL, 0.90f, 15))
                .then(buildTripSubcommand("fever", TripEffectPayload.MODE_FEVER_DREAM, 0.90f, 15))
                .then(buildTripSubcommand("overdrive", TripEffectPayload.MODE_NEON_OVERDRIVE, 0.95f, 15))
                .then(buildTripSubcommand("kaleidoscope", TripEffectPayload.MODE_KALEIDOSCOPE, 0.95f, 15))
                .then(buildTripSubcommand("planet", TripEffectPayload.MODE_TINY_PLANET, 0.85f, 15))
                .then(buildTripSubcommand("astral", TripEffectPayload.MODE_ASTRAL_PLANET, 1.0f, 20));

        dispatcher.register(Commands.literal("brewdebug")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("simulate")
                        .then(Commands.argument("recipe", StringArgument.word())
                                .suggests(RECIPE_SUGGESTIONS)
                                .then(Commands.argument("hours", DoubleArgument.doubleArg(0.0, 100_000.0))
                                        .then(Commands.argument("wood", StringArgument.word())
                                                .suggests(WOOD_SUGGESTIONS)
                                                .then(Commands.argument("y", IntegerArgument.integer(-64, 320))
                                                        .then(Commands.argument("dimension", IdentifierArgument.id())
                                                                .suggests(DIMENSION_SUGGESTIONS)
                                                                .executes(ctx -> executeSimulate(
                                                                        ctx.getSource(),
                                                                        StringArgument.getString(ctx, "recipe"),
                                                                        DoubleArgument.getDouble(ctx, "hours"),
                                                                        StringArgument.getString(ctx, "wood"),
                                                                        IntegerArgument.getInteger(ctx, "y"),
                                                                        IdentifierArgument.getId(ctx, "dimension"),
                                                                        false
                                                                ))
                                                                .then(Commands.argument("bifrost", BooleanArgument.bool())
                                                                        .executes(ctx -> executeSimulate(
                                                                                ctx.getSource(),
                                                                                StringArgument.getString(ctx, "recipe"),
                                                                                DoubleArgument.getDouble(ctx, "hours"),
                                                                                StringArgument.getString(ctx, "wood"),
                                                                                IntegerArgument.getInteger(ctx, "y"),
                                                                                IdentifierArgument.getId(ctx, "dimension"),
                                                                                BooleanArgument.getBool(ctx, "bifrost")
                                                                        )))))))))
                .then(tripNode)
        );
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> buildTripSubcommand(
            String literal,
            String mode,
            float defaultIntensity,
            int defaultSeconds
    ) {
        return Commands.literal(literal)
                .executes(ctx -> executeTrip(ctx.getSource(), mode, defaultIntensity, defaultSeconds))
                .then(Commands.argument("intensity", FloatArgument.floatArg(0.0f, 1.0f))
                        .executes(ctx -> executeTrip(
                                ctx.getSource(),
                                mode,
                                FloatArgument.getFloat(ctx, "intensity"),
                                defaultSeconds
                        ))
                        .then(Commands.argument("seconds", IntegerArgument.integer(1, 600))
                                .executes(ctx -> executeTrip(
                                        ctx.getSource(),
                                        mode,
                                        FloatArgument.getFloat(ctx, "intensity"),
                                        IntegerArgument.getInteger(ctx, "seconds")
                                ))));
    }

    private static int executeSimulate(
            CommandSourceStack source,
            String recipeId,
            double hours,
            String woodRaw,
            int barrelY,
            Identifier dimensionId,
            boolean bifrostInfused
    ) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Команда /brewdebug simulate доступна только игрокам."));
            return 0;
        }
        BrewRecipe recipe = ConfigManager.getRecipe(recipeId).orElse(null);
        if (recipe == null) {
            source.sendFailure(Component.literal("Рецепт не найден: " + recipeId));
            return 0;
        }

        BarrelWood wood = BarrelWood.fromString(woodRaw);
        long nowEpochSec = Instant.now().getEpochSecond();
        long startEpochSec = Math.max(1L, nowEpochSec - Math.round(hours * 3600.0));

        BarrelData passport = new BarrelData(
                BarrelData.toRecipeIdentifier(recipe.id),
                player.getUUID(),
                player.getGameProfile().name(),
                startEpochSec,
                0.85f,
                wood,
                barrelY,
                dimensionId,
                bifrostInfused
        );

        AgingCalculator.AgingResult result = AgingCalculator.evaluate(passport, recipe, nowEpochSec);
        ItemStack drink = BrewDrinkItem.createSimulatedDrinkStack(passport, result);
        Component drinkName = drink.getHoverName().copy();

        if (!player.getInventory().add(drink)) {
            player.spawnAtLocation(player.level(), drink);
        }

        int qualityPct = Math.round(result.finalQuality() * 100.0f);
        String tagsSummary = result.buildTags().isEmpty() ? "нет" : String.join(", ", result.buildTags());
        source.sendSuccess(() -> Component.literal("🧪 Симуляция: ")
                .withStyle(style -> style.withColor(TextColor.fromRgb(0x74C0FC)))
                .append(drinkName)
                .append(Component.literal(String.format(
                        " • Тир: %s • Качество: %d%% • Эфф. ч.: %.1f • Теги: [%s]",
                        result.scorched() ? "Жжёный" : result.tier().displayName(),
                        qualityPct,
                        result.effectiveHours(),
                        tagsSummary
                )).withStyle(ChatFormatting.GRAY)), false);
        return 1;
    }

    private static int executeTripStatus(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Команда /brewdebug trip status доступна только игрокам."));
            return 0;
        }
        TripEffectService.ClientTripStatus st = TripEffectService.inspectClientStatus(player);
        String channelState = st.supportsMouseVs()
                ? "ПОДКЛЮЧЕН (канал brewing:trip_effect зарегистрирован клиентом)"
                : "НЕ ОБНАРУЖЕН (ванильный фоллбэк → только тошнота)";
        String activeState = st.activeMode() != null
                ? st.activeMode() + " (осталось ~" + st.remainingSeconds() + " сек., " + (st.vanillaFallback() ? "ваниль" : "mousevs") + ")"
                : "нет";
        int color = st.supportsMouseVs() ? 0x51CF66 : 0xFF922B;
        source.sendSuccess(() -> Component.literal("✦ mousevs связка: " + channelState
                        + " • Канал-регистраций клиента: " + st.sendableChannelCount()
                        + " • Активный трип: " + activeState)
                .withStyle(style -> style.withColor(TextColor.fromRgb(color))), false);
        if (!st.supportsMouseVs()) {
            source.sendSuccess(() -> Component.literal("ℹ Установи mousevs-1.2.0.jar в клиентскую папку mods/ и перезайди на сервер.")
                    .withStyle(ChatFormatting.GRAY), false);
        }
        return 1;
    }

    private static int executeTrip(CommandSourceStack source, String mode, float intensity, int seconds) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Команда /brewdebug trip доступна только игрокам."));
            return 0;
        }

        if (TripEffectPayload.MODE_NONE.equals(mode)) {
            TripEffectService.resetTrip(player, false);
            source.sendSuccess(() -> Component.literal("✦ Трип-эффект сброшен (mode=NONE).")
                    .withStyle(ChatFormatting.GREEN), false);
            return 1;
        }

        float rollSpeed = switch (mode) {
            case TripEffectPayload.MODE_SWAY -> 0.85f;
            case TripEffectPayload.MODE_DOUBLE_VISION -> 0.85f;
            case TripEffectPayload.MODE_FROST_TUNNEL -> 0.55f;
            case TripEffectPayload.MODE_FEVER_DREAM -> 0.70f;
            case TripEffectPayload.MODE_NEON_OVERDRIVE -> 1.25f;
            case TripEffectPayload.MODE_KALEIDOSCOPE -> 0.40f;
            case TripEffectPayload.MODE_TINY_PLANET -> 0.35f;
            case TripEffectPayload.MODE_ASTRAL_PLANET -> 0.45f;
            default -> 0.5f;
        };
        int fadeTicks = TripEffectPayload.MODE_ASTRAL_PLANET.equals(mode) ? 50 : 40;
        float maxAltitude = TripEffectPayload.MODE_ASTRAL_PLANET.equals(mode) ? 160.0f : 0.0f;
        int durationTicks = Math.max(20, seconds * 20);

        boolean sentToMouseVs = TripEffectService.sendTrip(
                player, mode, intensity, rollSpeed, durationTicks, fadeTicks, maxAltitude
        );

        String transport = sentToMouseVs
                ? "отправлен пакет brewing:trip_effect (mousevs)"
                : "ванильный фоллбэк (клиент без mousevs)";
        source.sendSuccess(() -> Component.literal(String.format(
                        "✦ Trip [%s] intensity=%.2f, %d сек., alt=%.0f — %s",
                        mode, intensity, seconds, maxAltitude, transport))
                .withStyle(style -> style.withColor(TextColor.fromRgb(0xC77DFF))), false);
        return 1;
    }
}
