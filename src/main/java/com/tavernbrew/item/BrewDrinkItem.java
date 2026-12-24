package com.tavernbrew.item;

import com.tavernbrew.TavernBrewMod;
import com.tavernbrew.alcohol.AlcoholManager;
import com.tavernbrew.component.BrewData;
import com.tavernbrew.component.BrewDataComponents;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import eu.pb4.polymer.core.api.item.SimplePolymerItem;
import net.fabricmc.fabric.api.networking.v1.context.PacketContext;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;

/**
 * Strictly follows Festive Winter 0.3.0's working SimplePolymerItem(props, Items.HONEY_BOTTLE, true) pattern for drinks,
 * while dynamically resolving per-recipe item models (assets/tavernbrew/items/<recipe>.json) via DataComponents.ITEM_MODEL.
 */
public class BrewDrinkItem extends SimplePolymerItem {
    private static final Identifier SLOP_MODEL = TavernBrewMod.id("slop");

    private static volatile BiConsumer<ServerPlayer, DrinkConsumptionContext> onDrinkConsumed = (p, ctx) -> {};

    public record DrinkConsumptionContext(BrewData data, @Nullable BrewRecipe recipe) {}

    public static void setOnDrinkConsumed(BiConsumer<ServerPlayer, DrinkConsumptionContext> listener) {
        onDrinkConsumed = listener != null ? listener : (p, ctx) -> {};
    }

    public BrewDrinkItem(Properties properties) {
        super(properties, Items.HONEY_BOTTLE, true);
    }

    @Override
    public @Nullable Identifier getPolymerItemModel(ItemStack stack, PacketContext context, HolderLookup.Provider lookup) {
        BrewData data = stack.get(BrewDataComponents.BREW_DATA);
        if (data == null) {
            return super.getPolymerItemModel(stack, context, lookup);
        }
        if (data.isSlop()) {
            return SLOP_MODEL;
        }
        Optional<BrewRecipe> recipeOpt = ConfigManager.getRecipe(data.recipeId());
        if (recipeOpt.isPresent()) {
            Identifier parsed = Identifier.tryParse(recipeOpt.get().modelId);
            if (parsed != null) {
                return parsed;
            }
        }
        return SLOP_MODEL;
    }

    @Override
    public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity livingEntity) {
        BrewData data = stack.getOrDefault(BrewDataComponents.BREW_DATA, BrewData.DEFAULT_SLOP);
        ItemStack result = super.finishUsingItem(stack, level, livingEntity);
        if (!level.isClientSide() && livingEntity instanceof ServerPlayer player) {
            applyDrinkEffects(player, data);
        }
        return result;
    }

    private void applyDrinkEffects(ServerPlayer player, BrewData data) {
        if (data.isSlop()) {
            player.addEffect(new MobEffectInstance(MobEffects.NAUSEA, 20 * 12, 0));
            player.addEffect(new MobEffectInstance(MobEffects.HUNGER, 20 * 15, 0));
            onDrinkConsumed.accept(player, new DrinkConsumptionContext(data, null));
            return;
        }

        BrewRecipe recipe = ConfigManager.getRecipe(data.recipeId()).orElse(null);
        if (recipe == null) {
            return;
        }

        boolean isRevo = recipe.isRevoEscalation();
        if (isRevo) {
            int stage = AlcoholManager.handleRevoConsumption(player, data, recipe);
            if (stage >= 2) {
                // Stage 2 (severe nausea) and Stage 3 (instant death) skip positive buffs and extra BAC
                return;
            }
        }

        if (recipe.warming) {
            player.setTicksFrozen(0);
        }

        int stars = Math.clamp(data.stars(), 1, 5);
        double durationScale = 0.6 + (stars * 0.2); // 1* = 0.8x, 3* = 1.2x, 5* = 1.6x

        for (BrewRecipe.EffectEntry entry : recipe.effects) {
            Identifier effectId = Identifier.tryParse(entry.effectId);
            if (effectId == null) {
                continue;
            }
            Optional<Holder.Reference<MobEffect>> effectHolder = BuiltInRegistries.MOB_EFFECT.get(effectId);
            if (effectHolder.isEmpty()) {
                continue;
            }
            int durationTicks = (int) Math.round(entry.baseDurationSeconds * 20.0 * (entry.scalesWithStars ? durationScale : 1.0));
            int amplifier = entry.baseAmplifier;
            if (entry.scalesWithStars && stars >= 5 && amplifier < 2) {
                amplifier += 1;
            }
            player.addEffect(new MobEffectInstance(effectHolder.get(), Math.max(20, durationTicks), amplifier));
        }

        if (!isRevo) {
            onDrinkConsumed.accept(player, new DrinkConsumptionContext(data, recipe));
        }
    }

    /**
     * Builds a fully formatted BrewDrink ItemStack with Custom Name, Lore, and ITEM_MODEL synchronized with BrewData.
     */
    public static ItemStack createDrinkStack(BrewData data) {
        ItemStack stack = new ItemStack(BrewItems.BREW_DRINK);
        stack.set(BrewDataComponents.BREW_DATA, data);
        refreshPresentation(stack);
        return stack;
    }

    /**
     * Recomputes display name, lore, and model reference on an existing drink stack from its BrewData component.
     */
    public static void refreshPresentation(ItemStack stack) {
        BrewData data = stack.get(BrewDataComponents.BREW_DATA);
        if (data == null) {
            return;
        }

        if (data.isSlop()) {
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("☠ Помои")
                    .withStyle(style -> style.withItalic(false).withBold(true).withColor(TextColor.fromRgb(0x6D7A43))));
            List<Component> lore = List.of(
                    Component.literal("Неудачная варка... пахнет подозрительно.")
                            .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY)),
                    Component.literal("✦ Эффект: Тошнота, Голод")
                            .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.DARK_GREEN))
            );
            stack.set(DataComponents.LORE, new ItemLore(lore));
            return;
        }

        Optional<BrewRecipe> recipeOpt = ConfigManager.getRecipe(data.recipeId());
        String displayName = recipeOpt.map(r -> r.displayName).orElse(data.recipeId());
        int stars = Math.clamp(data.stars(), 1, 5);
        String filledStars = "★".repeat(stars);
        String emptyStars = "☆".repeat(5 - stars);

        int nameRgb = switch (stars) {
            case 5 -> 0xFFD15C;
            case 4 -> 0xF5E06B;
            case 3 -> 0x7AE582;
            case 2 -> 0x70D6FF;
            default -> 0xE0E0E0;
        };

        stack.set(DataComponents.CUSTOM_NAME, Component.literal(displayName + " ")
                .withStyle(style -> style.withItalic(false).withBold(stars >= 4).withColor(TextColor.fromRgb(nameRgb)))
                .append(Component.literal(filledStars)
                        .withStyle(style -> style.withItalic(false).withBold(false).withColor(TextColor.fromRgb(0xFFB703))))
                .append(Component.literal(emptyStars)
                        .withStyle(style -> style.withItalic(false).withBold(false).withColor(ChatFormatting.DARK_GRAY))));

        List<Component> lore = new ArrayList<>();
        long daySeconds = Math.max(1L, ConfigManager.getConfig().agingDaySeconds);
        double agedDays = (double) data.agedSeconds() / (double) daySeconds;

        StringBuilder metaLine = new StringBuilder();
        if (data.agedSeconds() > 0L) {
            metaLine.append(String.format("Выдержка: %.1f дн.", agedDays));
        } else if (recipeOpt.isPresent() && recipeOpt.get().agingRequired && !data.finalized()) {
            metaLine.append("Невыдержанный (положите в бочку)");
        } else {
            metaLine.append("Свежий напиток");
        }
        if (data.brewerName() != null && !data.brewerName().isBlank()) {
            metaLine.append(" • Сварил: ").append(data.brewerName());
        }
        lore.add(Component.literal(metaLine.toString())
                .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xC9B99B))));

        if (recipeOpt.isPresent()) {
            BrewRecipe recipe = recipeOpt.get();
            int strengthRgb = recipe.alcoholStrength >= 30 ? 0xFF6B6B
                    : (recipe.alcoholStrength >= 18 ? 0xFFB347 : 0x8CE99A);
            String strengthLabel = recipe.alcoholStrength >= 30 ? "Высокая"
                    : (recipe.alcoholStrength >= 18 ? "Средняя" : "Низкая");
            lore.add(Component.literal("Крепость: ")
                    .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))
                    .append(Component.literal(strengthLabel + " (" + recipe.alcoholStrength + "%)")
                            .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(strengthRgb)))));

            double durationScale = 0.6 + (stars * 0.2);
            for (BrewRecipe.EffectEntry entry : recipe.effects) {
                Identifier effId = Identifier.tryParse(entry.effectId);
                if (effId == null) {
                    continue;
                }
                Optional<Holder.Reference<MobEffect>> eff = BuiltInRegistries.MOB_EFFECT.get(effId);
                if (eff.isEmpty()) {
                    continue;
                }
                int sec = (int) Math.round(entry.baseDurationSeconds * (entry.scalesWithStars ? durationScale : 1.0));
                int amp = entry.baseAmplifier + (entry.scalesWithStars && stars >= 5 && entry.baseAmplifier < 2 ? 1 : 0);
                String roman = switch (amp) {
                    case 0 -> "I";
                    case 1 -> "II";
                    case 2 -> "III";
                    default -> String.valueOf(amp + 1);
                };
                lore.add(Component.literal("✦ ")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0x74C0FC)))
                        .append(eff.get().value().getDisplayName().copy()
                                .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xA5D8FF))))
                        .append(Component.literal(" " + roman + " (" + sec + " сек)")
                                .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))));
            }

            if (recipe.warming) {
                lore.add(Component.literal("🔥 Согревает в стужу (снимает замерзание)")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFF922B))));
            }

            if (recipe.isRevoEscalation()) {
                lore.add(Component.literal("⚡ 1-я банка: мощные баффы энергии")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFFD15C))));
                lore.add(Component.literal("🤢 2-я банка: лютая тошнота")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFF922B))));
                lore.add(Component.literal("☠ 3-я банка: мгновенная смерть!")
                        .withStyle(style -> style.withItalic(false).withBold(true).withColor(TextColor.fromRgb(0xFF4D4D))));
            }
        }

        if (data.isAging()) {
            lore.add(Component.literal("⏳ Выдерживается в бочке (" + localizeBarrel(data.barrelType()) + ")...")
                    .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFFD43B))));
        }

        stack.set(DataComponents.LORE, new ItemLore(lore));
    }

    public static String localizeBarrel(String barrelType) {
        if (barrelType == null) {
            return "Любая";
        }
        return switch (barrelType.toLowerCase()) {
            case "oak" -> "Дуб";
            case "spruce" -> "Ель";
            case "dark_oak" -> "Тёмный дуб";
            case "birch" -> "Берёза";
            case "jungle" -> "Тропическое дерево";
            case "acacia" -> "Акация";
            case "cherry" -> "Вишня";
            case "mangrove" -> "Мангровое дерево";
            case "any" -> "Любая";
            default -> barrelType;
        };
    }
}
