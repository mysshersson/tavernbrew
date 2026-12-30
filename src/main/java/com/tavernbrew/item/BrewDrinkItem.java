package com.tavernbrew.item;

import com.tavernbrew.TavernBrewMod;
import com.tavernbrew.aging.AgeTier;
import com.tavernbrew.aging.AgingCalculator;
import com.tavernbrew.aging.BarrelData;
import com.tavernbrew.aging.BarrelWood;
import com.tavernbrew.alcohol.AlcoholManager;
import com.tavernbrew.compat.FestiveWinterCompat;
import com.tavernbrew.component.BrewData;
import com.tavernbrew.component.BrewDataComponents;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.config.TavernBrewConfig;
import com.tavernbrew.network.TripEffectService;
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
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * Strictly follows Festive Winter's working SimplePolymerItem(props, Items.HONEY_BOTTLE, true) pattern for drinks,
 * while dynamically resolving per-recipe item models (assets/tavernbrew/items/<recipe>.json),
 * craft aging labels, enchantment glint for Vintage/Grand Reserve, and mousevs trip integration.
 */
public class BrewDrinkItem extends SimplePolymerItem {
    private static final Identifier SLOP_MODEL = TavernBrewMod.id("slop");
    private static final Set<String> DEFENSIVE_EFFECTS = Set.of(
            "minecraft:resistance",
            "minecraft:absorption",
            "minecraft:regeneration",
            "minecraft:fire_resistance"
    );

    private static volatile BiConsumer<ServerPlayer, DrinkConsumptionContext> onDrinkConsumed = (p, ctx) -> {};

    public record DrinkConsumptionContext(
            BrewData data,
            @Nullable BrewRecipe recipe,
            double alcoholMultiplier,
            double hangoverMultiplier,
            double negativeEffectMultiplier
    ) {}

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
            onDrinkConsumed.accept(player, new DrinkConsumptionContext(data, null, 1.0, 1.2, 1.0));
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

        SealedEffectProfile profile = resolveSealedProfile(data, recipe);

        boolean grantsWinterWarmth = !data.isScorched()
                && (recipe.warming || "beer_winter".equalsIgnoreCase(recipe.category) || data.isBifrostInfused());
        if (grantsWinterWarmth) {
            FestiveWinterCompat.clearFrostbiteAndGrantWarmth(player, 30);
        }

        int stars = Math.clamp(data.stars(), 1, 5);
        double starScale = 0.6 + (stars * 0.2); // 1* = 0.8x, 3* = 1.2x, 5* = 1.6x

        // Scorched drinks strip/severely weaken positive buffs in exchange for extreme potency & trip
        if (!data.isScorched()) {
            for (BrewRecipe.EffectEntry entry : recipe.effects) {
                Identifier effectId = Identifier.tryParse(entry.effectId);
                if (effectId == null) {
                    continue;
                }
                Optional<Holder.Reference<MobEffect>> effectHolder = BuiltInRegistries.MOB_EFFECT.get(effectId);
                if (effectHolder.isEmpty()) {
                    continue;
                }
                double durationMult = (entry.scalesWithStars ? starScale : 1.0) * profile.positiveDurationMult();
                if (recipe.warming || DEFENSIVE_EFFECTS.contains(entry.effectId)) {
                    durationMult *= profile.warmingDefensiveMult();
                }
                int durationTicks = (int) Math.round(entry.baseDurationSeconds * 20.0 * durationMult);
                int amplifier = entry.baseAmplifier;
                if (entry.scalesWithStars && stars >= 5 && amplifier < 2) {
                    amplifier += 1;
                }
                amplifier = Math.min(3, amplifier + profile.amplifierBonus());
                player.addEffect(new MobEffectInstance(effectHolder.get(), Math.max(20, durationTicks), amplifier));
            }
        }

        if (!isRevo) {
            onDrinkConsumed.accept(player, new DrinkConsumptionContext(
                    data,
                    recipe,
                    profile.alcoholMult(),
                    profile.hangoverMult(),
                    profile.negativeMult()
            ));
        }

        double resultingBac = AlcoholManager.getStateSnapshot(player.getUUID()).getBac();
        TripEffectService.applyDrinkTrip(player, data, recipe, resultingBac, profile.negativeMult());
    }

    private record SealedEffectProfile(
            double positiveDurationMult,
            double warmingDefensiveMult,
            int amplifierBonus,
            double hangoverMult,
            double negativeMult,
            double alcoholMult
    ) {}

    private static SealedEffectProfile resolveSealedProfile(BrewData data, BrewRecipe recipe) {
        TavernBrewConfig.AgingConfig c = ConfigManager.getConfig().aging;
        if (c == null) {
            c = new TavernBrewConfig.AgingConfig();
        }
        BarrelWood wood = data.hasBarrelHistory() ? data.resolvedWood() : BarrelWood.OTHER;
        AgeTier tier = data.resolvedAgeTier();
        boolean scorched = data.isScorched();
        boolean crystalPure = data.isCrystalPure();
        float quality = data.effectiveFinalQuality();

        double posDur = 1.0;
        if (data.hasBarrelHistory() && wood == BarrelWood.CHERRY) {
            posDur *= (1.0 + c.cherryPositiveBuffBonus);
        }
        if (tier == AgeTier.VINTAGE) {
            posDur *= (1.0 + c.vintageDurationBonus);
        } else if (tier == AgeTier.GRAND_RESERVE) {
            posDur *= (1.0 + c.grandReserveDurationBonus);
        }
        if (quality > 1.0f) {
            posDur *= quality;
        }
        if (scorched) {
            posDur *= 0.35;
        }

        double warmDef = (data.hasBarrelHistory() && wood == BarrelWood.SPRUCE && !scorched)
                ? (1.0 + c.spruceWarmingBuffBonus)
                : 1.0;
        int ampBonus = (!scorched && (tier == AgeTier.VINTAGE || tier == AgeTier.GRAND_RESERVE)) ? 1 : 0;

        double hangoverMult = 1.0;
        if (crystalPure) {
            hangoverMult *= (1.0 - c.highlandNegativeEffectReduction);
        }
        if (data.hasBarrelHistory() && (wood == BarrelWood.OAK || wood == BarrelWood.DARK_OAK)) {
            hangoverMult *= (1.0 - c.oakHangoverReduction);
        }
        if (!scorched && (tier == AgeTier.VINTAGE || tier == AgeTier.GRAND_RESERVE)) {
            hangoverMult *= (1.0 - c.vintageHangoverReduction);
        }
        if (scorched) {
            hangoverMult = 1.5;
        }

        double negativeMult = crystalPure
                ? (1.0 - c.highlandNegativeEffectReduction)
                : (scorched ? 1.35 : 1.0);
        double alcoholMult = scorched ? c.scorchedAlcoholMultiplier : 1.0;

        return new SealedEffectProfile(posDur, warmDef, ampBonus, hangoverMult, negativeMult, alcoholMult);
    }

    /**
     * Builds a fully formatted BrewDrink ItemStack with Custom Name, Lore, and Glint synchronized with BrewData.
     */
    public static ItemStack createDrinkStack(BrewData data) {
        ItemStack stack = new ItemStack(BrewItems.BREW_DRINK);
        stack.set(BrewDataComponents.BREW_DATA, data);
        refreshPresentation(stack);
        return stack;
    }

    /**
     * Builds a finalized craft bottle directly from a BarrelData passport and evaluated AgingResult.
     */
    public static ItemStack createSimulatedDrinkStack(BarrelData passport, AgingCalculator.AgingResult result) {
        int baseQualityPct = Math.clamp(Math.round(passport.baseQuality() * 100.0f), 0, 100);
        BrewData base = new BrewData(
                passport.recipeKey(),
                baseQualityPct,
                result.stars(),
                0L,
                0L,
                passport.woodType().serializedName(),
                passport.brewerName(),
                true
        ).withBrewerUuid(passport.brewerUuid());
        BrewData sealed = base.withCraftAgingFinalized(passport, result);
        return createDrinkStack(sealed);
    }

    /**
     * Recomputes display name, craft lore, and enchantment glint on an existing drink stack from its BrewData component.
     */
    public static void refreshPresentation(ItemStack stack) {
        BrewData data = stack.get(BrewDataComponents.BREW_DATA);
        if (data == null) {
            return;
        }

        if (data.isSlop()) {
            stack.remove(DataComponents.ENCHANTMENT_GLINT_OVERRIDE);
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

        AgeTier tier = data.resolvedAgeTier();
        boolean scorched = data.isScorched();
        boolean hasGlint = !scorched && tier.grantsGlint();

        if (hasGlint) {
            stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        } else {
            stack.remove(DataComponents.ENCHANTMENT_GLINT_OVERRIDE);
        }

        // Title prefix & color by AgeTier / Scorched
        String prefix = scorched ? "🔥 Жжёный " : tier.titlePrefix();
        int nameRgb;
        boolean boldName;
        if (scorched) {
            nameRgb = 0xE8590C;
            boldName = true;
        } else if (tier == AgeTier.GRAND_RESERVE) {
            nameRgb = 0xFF9F1C;
            boldName = true;
        } else if (tier == AgeTier.VINTAGE) {
            nameRgb = 0xFFD15C;
            boldName = true;
        } else if (tier == AgeTier.AGED) {
            nameRgb = 0xF4A261;
            boldName = true;
        } else {
            nameRgb = 0xF8F1E5;
            boldName = stars >= 5;
        }

        var nameComponent = Component.empty();
        if (tier == AgeTier.GRAND_RESERVE && !scorched) {
            nameComponent.append(Component.literal("✦ ")
                    .withStyle(style -> style.withItalic(false).withBold(true).withColor(TextColor.fromRgb(0xE63946))));
            nameComponent.append(Component.literal("Реликтовый " + displayName + " ")
                    .withStyle(style -> style.withItalic(false).withBold(true).withColor(TextColor.fromRgb(0xFFB703))));
        } else {
            nameComponent.append(Component.literal(prefix + displayName + " ")
                    .withStyle(style -> style.withItalic(false).withBold(boldName).withColor(TextColor.fromRgb(nameRgb))));
        }
        nameComponent.append(Component.literal(filledStars)
                .withStyle(style -> style.withItalic(false).withBold(false).withColor(TextColor.fromRgb(0xFFB703))));
        nameComponent.append(Component.literal(emptyStars)
                .withStyle(style -> style.withItalic(false).withBold(false).withColor(ChatFormatting.DARK_GRAY)));
        stack.set(DataComponents.CUSTOM_NAME, nameComponent);

        List<Component> lore = new ArrayList<>();
        TavernBrewConfig.AgingConfig agingCfg = ConfigManager.getConfig().aging != null
                ? ConfigManager.getConfig().aging
                : new TavernBrewConfig.AgingConfig();
        BarrelWood wood = data.resolvedWood();
        AgingCalculator.EnvironmentZone zone = AgingCalculator.classifyZone(data.resolvedDimensionId(), data.barrelY(), agingCfg);

        // 1. Бочка: древесина • зона (Y: ...)
        if (data.hasBarrelHistory()) {
            lore.add(Component.literal("Бочка: ")
                    .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))
                    .append(Component.literal(wood.displayName() + " • " + zone.displayName() + " (Y: " + data.barrelY() + ")")
                            .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xD4A373)))));
        } else if (recipeOpt.isPresent() && recipeOpt.get().agingRequired && !data.finalized()) {
            lore.add(Component.literal("Бочка: ")
                    .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))
                    .append(Component.literal("Невыдержанный (положите в бочку)")
                            .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xC9B99B)))));
        } else {
            lore.add(Component.literal("Бочка: ")
                    .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))
                    .append(Component.literal("Свежий розлив")
                            .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xC9B99B)))));
        }

        // 2. Выдержка: срок + дата dd.MM.yyyy + статусные метки
        if (data.agedSeconds() > 0L || data.barrelStartEpochSec() > 0L) {
            double realHours = data.agedSeconds() / 3600.0;
            String durationStr = AgingCalculator.formatDurationHours(realHours);
            StringBuilder agingLine = new StringBuilder(durationStr);
            if (data.barrelStartEpochSec() >= 1_000_000_000L) {
                agingLine.append(" (с ").append(AgingCalculator.formatEpochDate(data.barrelStartEpochSec())).append(")");
            }
            if (scorched) {
                agingLine.append(" • Жжёный");
            } else if (tier != AgeTier.FRESH) {
                agingLine.append(" • ").append(tier.displayName());
            }
            if (data.isCrystalPure()) {
                agingLine.append(" • Чистая перегонка");
            }
            int statusRgb = scorched ? 0xFF595E : (tier.grantsGlint() ? 0xFFD15C : 0xE9C46A);
            lore.add(Component.literal("Выдержка: ")
                    .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))
                    .append(Component.literal(agingLine.toString())
                            .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(statusRgb)))));
        }

        // 3. Профиль: вкусовая / эффектная заметка от дерева и среды
        boolean warming = recipeOpt.map(r -> r.warming).orElse(false);
        boolean psychedelic = data.isPsychedelic() || recipeOpt.map(r -> r.psychedelic).orElse(false);
        if (data.hasBarrelHistory() || scorched || psychedelic || data.isCrystalPure()) {
            String profileText = AgingCalculator.buildProfileSummary(
                    wood, zone, tier, scorched, data.isCrystalPure(), psychedelic, warming
            );
            int profileRgb = scorched ? 0xFF595E : (psychedelic ? 0xC77DFF : 0xA8DADC);
            lore.add(Component.literal("Профиль: ")
                    .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))
                    .append(Component.literal(profileText)
                            .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(profileRgb)))));
        }

        // 4. Свет Биврёста (если активно при закладке/розливе во время Фимбульветра)
        if (data.isBifrostInfused()) {
            lore.add(buildGradientComponent("✦ Свет Биврёста", 0x5CE1E6, 0xB388FF));
        }

        // 5. Пивовар: ник создателя партии
        if (data.brewerName() != null && !data.brewerName().isBlank()) {
            lore.add(Component.literal("Пивовар: ")
                    .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))
                    .append(Component.literal(data.brewerName())
                            .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xC9B99B)))));
        }

        // Strength & Effects
        if (recipeOpt.isPresent()) {
            BrewRecipe recipe = recipeOpt.get();
            SealedEffectProfile effProfile = resolveSealedProfile(data, recipe);
            int shownStrength = (int) Math.round(recipe.alcoholStrength * effProfile.alcoholMult());
            int strengthRgb = shownStrength >= 30 ? 0xFF6B6B
                    : (shownStrength >= 18 ? 0xFFB347 : 0x8CE99A);
            String strengthLabel = shownStrength >= 30 ? "Высокая"
                    : (shownStrength >= 18 ? "Средняя" : "Низкая");
            lore.add(Component.literal("Крепость: ")
                    .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))
                    .append(Component.literal(strengthLabel + " (" + shownStrength + "%)")
                            .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(strengthRgb)))));

            double starScale = 0.6 + (stars * 0.2);
            if (!scorched) {
                for (BrewRecipe.EffectEntry entry : recipe.effects) {
                    Identifier effId = Identifier.tryParse(entry.effectId);
                    if (effId == null) {
                        continue;
                    }
                    Optional<Holder.Reference<MobEffect>> eff = BuiltInRegistries.MOB_EFFECT.get(effId);
                    if (eff.isEmpty()) {
                        continue;
                    }
                    double durMult = (entry.scalesWithStars ? starScale : 1.0) * effProfile.positiveDurationMult();
                    if (recipe.warming || DEFENSIVE_EFFECTS.contains(entry.effectId)) {
                        durMult *= effProfile.warmingDefensiveMult();
                    }
                    int sec = (int) Math.round(entry.baseDurationSeconds * durMult);
                    int amp = entry.baseAmplifier
                            + (entry.scalesWithStars && stars >= 5 && entry.baseAmplifier < 2 ? 1 : 0)
                            + effProfile.amplifierBonus();
                    amp = Math.min(3, amp);
                    String roman = switch (amp) {
                        case 0 -> "I";
                        case 1 -> "II";
                        case 2 -> "III";
                        case 3 -> "IV";
                        default -> String.valueOf(amp + 1);
                    };
                    lore.add(Component.literal("✦ ")
                            .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0x74C0FC)))
                            .append(eff.get().value().getDisplayName().copy()
                                    .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xA5D8FF))))
                            .append(Component.literal(" " + roman + " (" + sec + " сек)")
                                    .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))));
                }
            } else {
                lore.add(Component.literal("🔥 Баффы выжжены жаром Незера — экстремальный трип!")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xFF6B6B))));
            }

            if (recipe.warming && !scorched) {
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

    public static Component buildGradientComponent(String text, int startRgb, int endRgb) {
        var root = Component.empty();
        if (text == null || text.isEmpty()) {
            return root;
        }
        int r1 = (startRgb >> 16) & 0xFF;
        int g1 = (startRgb >> 8) & 0xFF;
        int b1 = startRgb & 0xFF;
        int r2 = (endRgb >> 16) & 0xFF;
        int g2 = (endRgb >> 8) & 0xFF;
        int b2 = endRgb & 0xFF;

        int len = text.length();
        for (int i = 0; i < len; i++) {
            float t = len > 1 ? (float) i / (float) (len - 1) : 0.0f;
            int r = Math.round(r1 + (r2 - r1) * t);
            int g = Math.round(g1 + (g2 - g1) * t);
            int b = Math.round(b1 + (b2 - b1) * t);
            int rgb = (r << 16) | (g << 8) | b;
            root.append(Component.literal(String.valueOf(text.charAt(i)))
                    .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(rgb))));
        }
        return root;
    }

    public static String localizeBarrel(String barrelType) {
        if (barrelType == null) {
            return "Любая";
        }
        if ("any".equalsIgnoreCase(barrelType)) {
            return "Любая";
        }
        return BarrelWood.fromString(barrelType).displayName();
    }
}
