package com.tavernbrew.brewing;

import com.tavernbrew.aging.BarrelAgingHelper;
import com.tavernbrew.component.BrewData;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.config.TavernBrewConfig;
import com.tavernbrew.item.BrewDrinkItem;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Optional;

public final class CauldronBrewHandler {
    private CauldronBrewHandler() {
    }

    public static void register() {
        UseBlockCallback.EVENT.register(CauldronBrewHandler::onUseBlock);
        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, blockEntity) -> {
            if (world instanceof ServerLevel serverLevel) {
                if (state.is(Blocks.WATER_CAULDRON) || state.is(Blocks.CAULDRON)) {
                    CauldronBrewState.get(serverLevel.getServer()).removeSession(serverLevel, pos);
                }
            }
        });
    }

    private static InteractionResult onUseBlock(Player player, Level world, InteractionHand hand, BlockHitResult hitResult) {
        if (hand != InteractionHand.MAIN_HAND || !(world instanceof ServerLevel serverLevel) || !(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.PASS;
        }

        BlockPos pos = hitResult.getBlockPos();
        BlockState state = serverLevel.getBlockState(pos);
        if (!state.is(Blocks.WATER_CAULDRON)) {
            return InteractionResult.PASS;
        }

        ItemStack held = serverPlayer.getItemInHand(hand);
        if (held.isEmpty()) {
            return InteractionResult.PASS;
        }

        CauldronBrewState brewState = CauldronBrewState.get(serverLevel.getServer());
        Optional<BrewSession> existingSession = brewState.getSession(serverLevel, pos);

        // 1. Bottling with a glass bottle if a brew session is active
        if (held.is(Items.GLASS_BOTTLE) && existingSession.isPresent()) {
            return handleBottling(serverPlayer, serverLevel, pos, state, held, existingSession.get(), brewState);
        }

        // 2. Adding a recipe ingredient into the heated water cauldron
        Identifier itemId = BuiltInRegistries.ITEM.getKey(held.getItem());
        String itemKey = itemId.toString();
        if (!isKnownIngredient(itemKey)) {
            return InteractionResult.PASS;
        }

        if (!hasHeatSourceBelow(serverLevel, pos)) {
            serverPlayer.sendOverlayMessage(Component.translatable("tavernbrew.cauldron.no_heat")
                    .withStyle(ChatFormatting.RED));
            return InteractionResult.FAIL;
        }

        TavernBrewConfig config = ConfigManager.getConfig();
        BrewSession updated;
        boolean startedNow;

        if (existingSession.isEmpty()) {
            LinkedHashMap<String, Integer> map = new LinkedHashMap<>();
            map.put(itemKey, 1);
            updated = new BrewSession(
                    BarrelAgingHelper.currentWorldSeconds(serverLevel),
                    map,
                    serverLevel.dimension().identifier().toString(),
                    Math.max(1, config.bottlesPerCauldron),
                    serverPlayer.getGameProfile().name()
            );
            startedNow = true;
        } else {
            BrewSession current = existingSession.get();
            if (current.totalIngredientCount() >= config.maxIngredientsPerCauldron) {
                serverPlayer.sendOverlayMessage(Component.translatable("tavernbrew.cauldron.full")
                        .withStyle(ChatFormatting.RED));
                return InteractionResult.FAIL;
            }
            updated = current.withAddedIngredient(itemKey);
            startedNow = false;
        }

        brewState.putSession(serverLevel, pos, updated);

        // Consume 1 ingredient (returning empty container for honey bottle / milk bucket)
        Component ingredientName = held.getHoverName().copy();
        if (!serverPlayer.getAbilities().instabuild) {
            ItemStack remainder = getContainerRemainder(held);
            held.shrink(1);
            if (!remainder.isEmpty()) {
                if (!serverPlayer.getInventory().add(remainder)) {
                    serverPlayer.spawnAtLocation(serverLevel, remainder);
                }
            }
        }

        serverLevel.playSound(null, pos, SoundEvents.GENERIC_SPLASH, SoundSource.BLOCKS, 0.7f, 1.15f);
        serverLevel.sendParticles(ParticleTypes.BUBBLE_POP,
                pos.getX() + 0.5, pos.getY() + 0.9, pos.getZ() + 0.5,
                6, 0.2, 0.05, 0.2, 0.02);

        String translationKey = startedNow ? "tavernbrew.cauldron.started" : "tavernbrew.cauldron.added";
        serverPlayer.sendOverlayMessage(Component.translatable(
                translationKey,
                ingredientName,
                updated.totalIngredientCount(),
                config.maxIngredientsPerCauldron
        ).withStyle(ChatFormatting.GOLD));

        return InteractionResult.SUCCESS;
    }

    private static InteractionResult handleBottling(
            ServerPlayer player,
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            ItemStack bottleStack,
            BrewSession session,
            CauldronBrewState brewState
    ) {
        long nowSec = session.startTimeEpoch() >= 1_000_000_000L
                ? Instant.now().getEpochSecond()
                : BarrelAgingHelper.currentWorldSeconds(level);
        Optional<BrewCalculator.RecipeMatch> matchOpt = BrewCalculator.matchRecipe(
                session.ingredients(),
                ConfigManager.getRecipes()
        );

        String brewerName = !session.starterName().isBlank()
                ? session.starterName()
                : player.getGameProfile().name();

        BrewData brewData = matchOpt
                .map(match -> BrewCalculator.evaluateCauldronBrew(
                        match.recipe(),
                        match.ingredientAccuracy(),
                        session.startTimeEpoch(),
                        nowSec,
                        brewerName
                ))
                .orElse(new BrewData(BrewData.SLOP_ID, 0, 0, 0L, 0L, BrewData.BARREL_NONE, brewerName, true));

        ItemStack drinkStack = BrewDrinkItem.createDrinkStack(brewData);
        Component drinkName = drinkStack.getHoverName().copy();

        if (!player.getAbilities().instabuild) {
            bottleStack.shrink(1);
        }
        if (!player.getInventory().add(drinkStack)) {
            player.spawnAtLocation(level, drinkStack);
        }

        level.playSound(null, pos, SoundEvents.BOTTLE_FILL, SoundSource.BLOCKS, 1.0f, 1.0f);
        player.sendOverlayMessage(Component.translatable("tavernbrew.cauldron.bottled", drinkName)
                .withStyle(ChatFormatting.GREEN));

        BrewSession afterTake = session.withBottleTaken();
        LayeredCauldronBlock.lowerFillLevel(state, level, pos);

        BlockState newState = level.getBlockState(pos);
        if (afterTake.remainingBottles() <= 0 || !newState.is(Blocks.WATER_CAULDRON)) {
            brewState.removeSession(level, pos);
        } else {
            brewState.putSession(level, pos, afterTake);
        }

        return InteractionResult.SUCCESS;
    }

    public static boolean hasHeatSourceBelow(Level level, BlockPos cauldronPos) {
        BlockState below = level.getBlockState(cauldronPos.below());
        if (below.is(Blocks.CAMPFIRE) || below.is(Blocks.SOUL_CAMPFIRE)) {
            return CampfireBlock.isLitCampfire(below);
        }
        return below.is(Blocks.FIRE)
                || below.is(Blocks.SOUL_FIRE)
                || below.is(Blocks.MAGMA_BLOCK)
                || below.is(Blocks.LAVA);
    }

    private static boolean isKnownIngredient(String itemId) {
        for (BrewRecipe recipe : ConfigManager.getRecipes()) {
            if (recipe.ingredients != null && recipe.ingredients.containsKey(itemId)) {
                return true;
            }
        }
        return false;
    }

    private static ItemStack getContainerRemainder(ItemStack stack) {
        if (stack.is(Items.HONEY_BOTTLE)) {
            return new ItemStack(Items.GLASS_BOTTLE);
        }
        if (stack.is(Items.MILK_BUCKET)) {
            return new ItemStack(Items.BUCKET);
        }
        return ItemStack.EMPTY;
    }
}
