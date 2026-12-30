package com.tavernbrew.gui;

import com.tavernbrew.component.BrewData;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.item.BrewDrinkItem;
import eu.pb4.sgui.api.elements.GuiElement;
import eu.pb4.sgui.api.elements.GuiElementBuilder;
import eu.pb4.sgui.api.gui.SimpleGui;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Rich, framed server-side SGUI Recipe Book for TavernBrew with pagination and brewing guides.
 */
public final class RecipeBookGui {
    private static final int[] RECIPE_SLOTS = {
            10, 11, 12, 13, 14, 15, 16,
            19, 20, 21, 22, 23, 24, 25
    };
    private static final int PAGE_SIZE = RECIPE_SLOTS.length;

    private RecipeBookGui() {
    }

    public static void open(ServerPlayer player) {
        open(player, 0);
    }

    public static void open(ServerPlayer player, int requestedPage) {
        List<BrewRecipe> recipes = ConfigManager.getRecipes();
        int totalPages = Math.max(1, (recipes.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.clamp(requestedPage, 0, totalPages - 1);

        SimpleGui gui = new SimpleGui(MenuType.GENERIC_9x4, player, false);
        gui.setTitle(Component.literal("📖 Книга рецептов таверны")
                .withStyle(style -> style.withColor(TextColor.fromRgb(0x4A2511)).withBold(true)));

        // Decorative border (warm tavern stained glass)
        GuiElement brownPane = new GuiElementBuilder(Identifier.withDefaultNamespace("brown_stained_glass_pane"))
                .setName(Component.empty())
                .build();
        GuiElement amberPane = new GuiElementBuilder(Identifier.withDefaultNamespace("orange_stained_glass_pane"))
                .setName(Component.empty())
                .build();

        for (int slot = 0; slot < 36; slot++) {
            int row = slot / 9;
            int col = slot % 9;
            if (row == 0 || row == 3 || col == 0 || col == 8) {
                boolean isCornerOrAccent = (col == 0 || col == 8) && (row == 0 || row == 3);
                gui.setSlot(slot, isCornerOrAccent ? amberPane : brownPane);
            }
        }

        // Top-center: Brewing & Aging Guide
        gui.setSlot(4, buildBrewingGuideElement());

        // Bottom-left: Hangover & BAC Guide
        gui.setSlot(28, buildBacGuideElement());

        // Populate current page recipes
        int startIdx = page * PAGE_SIZE;
        for (int i = 0; i < PAGE_SIZE; i++) {
            int recipeIdx = startIdx + i;
            if (recipeIdx >= recipes.size()) {
                break;
            }
            gui.setSlot(RECIPE_SLOTS[i], buildRecipeElement(recipes.get(recipeIdx)));
        }

        // Pagination controls on bottom row
        if (page > 0) {
            gui.setSlot(30, new GuiElementBuilder(Items.ARROW)
                    .setName(Component.literal("◀ Предыдущая страница")
                            .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFFD15C))))
                    .setCallback(() -> {
                        player.level().playSound(null, player.blockPosition(), SoundEvents.BOOK_PAGE_TURN, SoundSource.PLAYERS, 0.8f, 1.0f);
                        open(player, page - 1);
                    })
                    .build());
        }

        gui.setSlot(31, new GuiElementBuilder(Items.BOOK)
                .setName(Component.literal("Страница " + (page + 1) + " из " + totalPages)
                        .withStyle(style -> style.withItalic(false).withBold(true).withColor(TextColor.fromRgb(0xF5B841))))
                .addLoreLine(Component.literal("Всего рецептов: " + recipes.size())
                        .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY)))
                .addLoreLine(Component.literal("Крафт книги: Книга + Стеклянная бутылка")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xC9B99B))))
                .build());

        if (page < totalPages - 1) {
            gui.setSlot(32, new GuiElementBuilder(Items.ARROW)
                    .setName(Component.literal("Следующая страница ▶")
                            .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFFD15C))))
                    .setCallback(() -> {
                        player.level().playSound(null, player.blockPosition(), SoundEvents.BOOK_PAGE_TURN, SoundSource.PLAYERS, 0.8f, 1.0f);
                        open(player, page + 1);
                    })
                    .build());
        }

        // Close button
        gui.setSlot(34, new GuiElementBuilder(Items.BARRIER)
                .setName(Component.literal("✖ Закрыть")
                        .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.RED)))
                .setCallback(() -> gui.close())
                .build());

        gui.open();
    }

    private static GuiElement buildBrewingGuideElement() {
        return new GuiElementBuilder(Items.CAMPFIRE)
                .setName(Component.literal("🔥 Как варить и выдерживать")
                        .withStyle(style -> style.withItalic(false).withBold(true).withColor(TextColor.fromRgb(0xFF922B))))
                .addLoreLine(Component.literal("1. Поставьте котёл с водой над костром, огнём или магмой.")
                        .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY)))
                .addLoreLine(Component.literal("2. Кликните ПКМ ингредиентами по котлу — начнётся варка.")
                        .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY)))
                .addLoreLine(Component.literal("3. Следите за частицами котла и разливайте бутылкой:")
                        .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY)))
                .addLoreLine(Component.literal("   • Белый пар — ещё рано, греется")
                        .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.WHITE)))
                .addLoreLine(Component.literal("   • Цветные пузырьки — скоро готово")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0x74C0FC))))
                .addLoreLine(Component.literal("   • Зелёные звёзды и искры + звон — ИДЕАЛЬНО (5★!)")
                        .withStyle(style -> style.withItalic(false).withBold(true).withColor(TextColor.fromRgb(0x7AE582))))
                .addLoreLine(Component.literal("   • Оранжевые искорки — пик прошёл, успевай снять")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFFB347))))
                .addLoreLine(Component.literal("   • Густой дым и пламя — перевар • Фиолетовый дым — помои")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFF6B6B))))
                .addLoreLine(Component.literal("4. Для выдержки, Винтажа (7 дн.) и Реликвии (30 дн.) кладите в бочку.")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFFD15C))))
                .addLoreLine(Component.literal("   Погреб (Y<0): +качество и Винтаж за 5.25 дн. • Горы (Y>120): -25% негатива")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xC9B99B))))
                .addLoreLine(Component.literal("   Незер: ×2.5 скорость (Багровое/Искажённое — без перегорания + Психоделик)")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xC77DFF))))
                .addLoreLine(Component.literal("   Shift + ПКМ пустой рукой по бочке — осмотр выдержки без вскрытия.")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xA5D8FF))))
                .build();
    }

    private static GuiElement buildBacGuideElement() {
        return new GuiElementBuilder(Items.MILK_BUCKET)
                .setName(Component.literal("🥛 Опьянение (BAC) и похмелье")
                        .withStyle(style -> style.withItalic(false).withBold(true).withColor(TextColor.fromRgb(0x74C0FC))))
                .addLoreLine(Component.literal("• 15–40: Лёгкий хмель (полные баффы)")
                        .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GREEN)))
                .addLoreLine(Component.literal("• 40–75: Подшофе (искажение чата, икота)")
                        .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.YELLOW)))
                .addLoreLine(Component.literal("• 75–100: В стельку (тошнота, замедление)")
                        .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.RED)))
                .addLoreLine(Component.literal("• Сон при BAC ≥ 65 вызовет лёгкое похмелье.")
                        .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY)))
                .addLoreLine(Component.literal("✦ Еда снижает BAC; молоко и мёд снимают похмелье!")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xA5D8FF))))
                .build();
    }

    private static GuiElement buildRecipeElement(BrewRecipe recipe) {
        BrewData previewData = new BrewData(
                recipe.id, 100, 5, 0L, 0L, recipe.preferredBarrel, "", true
        );
        ItemStack previewStack = BrewDrinkItem.createDrinkStack(previewData);

        GuiElementBuilder builder = new GuiElementBuilder(previewStack)
                .setName(Component.literal("✦ " + recipe.displayName)
                        .withStyle(style -> style.withItalic(false).withBold(true).withColor(TextColor.fromRgb(0xFFD15C))));

        builder.addLoreLine(Component.literal("Ингредиенты:")
                .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xF5B841))));

        for (Map.Entry<String, Integer> ing : recipe.ingredients.entrySet()) {
            String label = resolveItemDisplayName(ing.getKey());
            builder.addLoreLine(Component.literal(" • " + label + " ×" + ing.getValue())
                    .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.WHITE)));
        }

        builder.addLoreLine(Component.empty());
        builder.addLoreLine(Component.literal(
                String.format("⏱ Варка: %d–%d сек (идеал: %d сек)",
                        recipe.minBrewSeconds, recipe.maxBrewSeconds, recipe.optimalBrewSeconds))
                .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0x74C0FC))));

        if (recipe.agingRequired) {
            builder.addLoreLine(Component.literal(
                    String.format("🪵 Выдержка: %.1f дн. (бочка: %s)",
                            recipe.optimalAgingDays, BrewDrinkItem.localizeBarrel(recipe.preferredBarrel)))
                    .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFFB347))));
        } else {
            builder.addLoreLine(Component.literal("🪵 Выдержка: не обязательна")
                    .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0x8CE99A))));
        }

        int strengthRgb = recipe.alcoholStrength >= 30 ? 0xFF6B6B
                : (recipe.alcoholStrength >= 18 ? 0xFFB347 : 0x8CE99A);
        builder.addLoreLine(Component.literal("🍺 Крепость: ")
                .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))
                .append(Component.literal(recipe.alcoholStrength + "%")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(strengthRgb)))));

        for (BrewRecipe.EffectEntry entry : recipe.effects) {
            Identifier effId = Identifier.tryParse(entry.effectId);
            if (effId != null) {
                Optional<Holder.Reference<MobEffect>> eff = BuiltInRegistries.MOB_EFFECT.get(effId);
                if (eff.isPresent()) {
                    String roman = switch (entry.baseAmplifier) {
                        case 0 -> "I";
                        case 1 -> "II";
                        case 2 -> "III";
                        default -> String.valueOf(entry.baseAmplifier + 1);
                    };
                    builder.addLoreLine(Component.literal("✦ Эффект: ")
                            .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))
                            .append(eff.get().value().getDisplayName().copy()
                                    .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xA5D8FF))))
                            .append(Component.literal(" " + roman)
                                    .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.WHITE))));
                }
            }
        }

        if (recipe.warming) {
            builder.addLoreLine(Component.literal("🔥 Согревает в стужу")
                    .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFF922B))));
        }

        if (recipe.isRevoEscalation()) {
            builder.addLoreLine(Component.empty());
            builder.addLoreLine(Component.literal("⚡ 1-я банка: баффы энергии")
                    .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFFD15C))));
            builder.addLoreLine(Component.literal("🤢 2-я банка: лютая тошнота")
                    .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFF922B))));
            builder.addLoreLine(Component.literal("☠ 3-я банка: мгновенная смерть!")
                    .withStyle(style -> style.withItalic(false).withBold(true).withColor(TextColor.fromRgb(0xFF4D4D))));
        }

        return builder.build();
    }

    private static String resolveItemDisplayName(String itemId) {
        Identifier parsed = Identifier.tryParse(itemId);
        if (parsed != null) {
            Item item = BuiltInRegistries.ITEM.getValue(parsed);
            if (item != null) {
                return item.getName(new ItemStack(item)).getString();
            }
        }
        return itemId;
    }
}
