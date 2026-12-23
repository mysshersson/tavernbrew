package com.tavernbrew.item;

import com.tavernbrew.gui.RecipeBookGui;
import eu.pb4.polymer.core.api.item.SimplePolymerItem;
import net.fabricmc.fabric.api.networking.v1.context.PacketContext;
import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * Strictly follows Festive Winter 0.3.0's working SimplePolymerItem(props, base, true) pattern:
 * - Base vanilla item: Items.BOOK
 * - useModel = true -> Polymer automatically uses DataComponents.ITEM_MODEL = tavernbrew:recipe_book
 *   resolved via assets/tavernbrew/items/recipe_book.json -> models/item/recipe_book.json -> textures/item/recipe_book.png.
 */
public class RecipeBookItem extends SimplePolymerItem {
    public RecipeBookItem(Properties properties) {
        super(properties, Items.BOOK, true);
    }

    @Override
    public void modifyBasePolymerItemStack(ItemStack out, ItemStack stack, PacketContext context, HolderLookup.Provider lookup) {
        if (!out.has(DataComponents.CUSTOM_NAME)) {
            applyPresentation(out);
        }
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (!level.isClientSide() && player instanceof ServerPlayer serverPlayer) {
            level.playSound(null, serverPlayer.blockPosition(), SoundEvents.BOOK_PAGE_TURN, SoundSource.PLAYERS, 0.9f, 1.05f);
            RecipeBookGui.open(serverPlayer);
        }
        return InteractionResult.SUCCESS;
    }

    public static ItemStack createBookStack() {
        ItemStack stack = new ItemStack(BrewItems.RECIPE_BOOK);
        applyPresentation(stack);
        return stack;
    }

    public static void applyPresentation(ItemStack stack) {
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("📖 Книга рецептов таверны")
                .withStyle(style -> style.withItalic(false).withBold(true).withColor(TextColor.fromRgb(0xF5B841))));
        stack.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Справочник пивовара • Варка и выдержка")
                        .withStyle(style -> style.withItalic(false).withColor(TextColor.fromRgb(0xC9A66B))),
                Component.empty(),
                Component.literal("▸ ПКМ — открыть книгу рецептов")
                        .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.YELLOW))
        )));
    }
}
