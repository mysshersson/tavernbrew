package com.tavernbrew.brewing;

import com.tavernbrew.aging.BarrelAgingHelper;
import com.tavernbrew.compat.FestiveWinterCompat;
import com.tavernbrew.component.BrewData;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.config.TavernBrewConfig;
import com.tavernbrew.item.BrewDrinkItem;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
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
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class CauldronBrewHandler {
    private static final int PARTICLE_TICK_INTERVAL = 20; // 1 second
    private static final double PARTICLE_VIEW_RANGE_SQ = 32.0 * 32.0;
    private static final long BURNT_PARTICLE_MUTE_AFTER_SEC = 180L; // Stop emitting burnt smoke 3 min after burning

    private static final class CachedCauldron {
        final BlockPos pos;
        final @Nullable ResourceKey<Level> dimensionKey;
        @Nullable BrewSession lastSession;
        @Nullable BrewRecipe matchedRecipe;
        int recipeGeneration = -1;
        @Nullable BrewCalculator.BrewPhase lastPhase;

        CachedCauldron(BlockPos pos, @Nullable ResourceKey<Level> dimensionKey) {
            this.pos = pos;
            this.dimensionKey = dimensionKey;
        }
    }

    private static final Map<String, CachedCauldron> SESSION_CACHE = new HashMap<>();
    private static final Map<Integer, ColorParticleOption> COLOR_PARTICLE_CACHE = new HashMap<>();
    private static int particleTickCounter = 0;

    private CauldronBrewHandler() {
    }

    public static void register() {
        UseBlockCallback.EVENT.register(CauldronBrewHandler::onUseBlock);
        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, blockEntity) -> {
            if (world instanceof ServerLevel serverLevel) {
                if (state.is(Blocks.WATER_CAULDRON) || state.is(Blocks.CAULDRON)) {
                    String key = CauldronBrewState.posKey(serverLevel, pos);
                    CauldronBrewState.get(serverLevel.getServer()).removeSessionByKey(key);
                    SESSION_CACHE.remove(key);
                }
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(CauldronBrewHandler::onServerTick);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            particleTickCounter = 0;
            SESSION_CACHE.clear();
            COLOR_PARTICLE_CACHE.clear();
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

        // Fast-path before SavedData/key lookup: only glass bottles or known recipe ingredients interact with cauldrons
        boolean isGlassBottle = held.is(Items.GLASS_BOTTLE);
        String itemKey = null;
        if (!isGlassBottle) {
            Identifier itemId = BuiltInRegistries.ITEM.getKey(held.getItem());
            itemKey = itemId.toString();
            if (!ConfigManager.isKnownIngredient(itemKey)) {
                return InteractionResult.PASS;
            }
        }

        CauldronBrewState brewState = CauldronBrewState.get(serverLevel.getServer());
        Optional<BrewSession> existingSession = brewState.getSession(serverLevel, pos);

        // 1. Bottling with a glass bottle if a brew session is active
        if (isGlassBottle) {
            if (existingSession.isPresent()) {
                return handleBottling(serverPlayer, serverLevel, pos, state, held, existingSession.get(), brewState);
            }
            return InteractionResult.PASS;
        }

        // 2. Adding a recipe ingredient into the heated water cauldron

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
        SESSION_CACHE.remove(CauldronBrewState.posKey(serverLevel, pos));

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
                ).withBrewerUuid(player.getUUID()))
                .orElse(new BrewData(BrewData.SLOP_ID, 0, 0, 0L, 0L, BrewData.BARREL_NONE, brewerName, true));

        if (!brewData.isSlop() && FestiveWinterCompat.isFimbulvetrActive(level)) {
            brewData = brewData.withBifrostInfused();
        }

        ItemStack drinkStack = BrewDrinkItem.createDrinkStack(brewData);
        Component drinkName = drinkStack.getHoverName().copy();

        if (!player.getAbilities().instabuild) {
            bottleStack.shrink(1);
        }
        if (!player.getInventory().add(drinkStack)) {
            player.spawnAtLocation(level, drinkStack);
        }

        level.playSound(null, pos, SoundEvents.BOTTLE_FILL, SoundSource.BLOCKS, 1.0f, 1.0f);
        if (matchOpt.isPresent()
                && BrewCalculator.evaluateBrewPhase(matchOpt.get().recipe(), session.startTimeEpoch(), nowSec) == BrewCalculator.BrewPhase.OPTIMAL) {
            level.sendParticles(ParticleTypes.HAPPY_VILLAGER,
                    pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5,
                    6, 0.25, 0.15, 0.25, 0.02);
        }
        player.sendOverlayMessage(Component.translatable("tavernbrew.cauldron.bottled", drinkName)
                .withStyle(ChatFormatting.GREEN));

        BrewSession afterTake = session.withBottleTaken();
        LayeredCauldronBlock.lowerFillLevel(state, level, pos);

        BlockState newState = level.getBlockState(pos);
        if (afterTake.remainingBottles() <= 0 || !newState.is(Blocks.WATER_CAULDRON)) {
            String key = CauldronBrewState.posKey(level, pos);
            brewState.removeSessionByKey(key);
            SESSION_CACHE.remove(key);
        } else {
            brewState.putSession(level, pos, afterTake);
        }

        return InteractionResult.SUCCESS;
    }

    /**
     * Lightweight 1 Hz visual emitter for active cauldron brew sessions.
     * Uses no BlockEntityTicker and no world scanning: iterates only active entries in CauldronBrewState,
     * skips unloaded chunks, skips cauldrons without nearby players, and respects the MSPT guard.
     */
    private static void onServerTick(MinecraftServer server) {
        particleTickCounter++;
        if (particleTickCounter < PARTICLE_TICK_INTERVAL) {
            return;
        }
        particleTickCounter = 0;

        TavernBrewConfig config = ConfigManager.getConfig();
        if (!config.enableCauldronParticles) {
            return;
        }

        CauldronBrewState brewState = CauldronBrewState.get(server);
        if (brewState.activeCount() == 0) {
            if (!SESSION_CACHE.isEmpty()) {
                SESSION_CACHE.clear();
            }
            return;
        }

        if (server.getCurrentSmoothedTickTime() > config.msptGuardThreshold) {
            return;
        }

        long nowWorldSec = BarrelAgingHelper.currentWorldSeconds(server.overworld());
        long nowUnixSec = Instant.now().getEpochSecond();
        int currentGen = ConfigManager.getReloadGeneration();
        Map<String, BrewSession> sessions = brewState.sessionsView();

        // Evict stale cache entries only if cache holds removed sessions
        if (SESSION_CACHE.size() > sessions.size()) {
            SESSION_CACHE.keySet().retainAll(sessions.keySet());
        }

        List<String> brokenKeys = null;

        for (Map.Entry<String, BrewSession> entry : sessions.entrySet()) {
            String key = entry.getKey();
            BrewSession session = entry.getValue();

            CachedCauldron cached = SESSION_CACHE.get(key);
            if (cached == null) {
                BlockPos parsedPos = CauldronBrewState.parseBlockPos(key);
                if (parsedPos == null) {
                    continue;
                }
                ResourceKey<Level> dimKey = parseDimensionKey(session.dimensionId());
                if (dimKey == null) {
                    continue;
                }
                cached = new CachedCauldron(parsedPos, dimKey);
                SESSION_CACHE.put(key, cached);
            }

            ServerLevel level = server.getLevel(cached.dimensionKey);
            if (level == null || level.players().isEmpty() || !level.isLoaded(cached.pos)) {
                continue;
            }
            if (!level.getBlockState(cached.pos).is(Blocks.WATER_CAULDRON)) {
                if (brokenKeys == null) {
                    brokenKeys = new ArrayList<>(4);
                }
                brokenKeys.add(key);
                continue;
            }
            if (!hasNearbyPlayer(level, cached.pos)) {
                continue;
            }

            // Re-match recipe ONLY when ingredients changed or /brew reload bumped generation
            if (cached.lastSession != session || cached.recipeGeneration != currentGen) {
                cached.matchedRecipe = BrewCalculator.matchRecipe(session.ingredients(), ConfigManager.getRecipes())
                        .map(BrewCalculator.RecipeMatch::recipe)
                        .orElse(null);
                cached.lastSession = session;
                cached.recipeGeneration = currentGen;
            }

            BrewRecipe recipe = cached.matchedRecipe;
            long nowSec = session.startTimeEpoch() >= 1_000_000_000L ? nowUnixSec : nowWorldSec;
            BrewCalculator.BrewPhase phase = BrewCalculator.evaluateBrewPhase(recipe, session.startTimeEpoch(), nowSec);
            BrewCalculator.BrewPhase previous = cached.lastPhase;
            cached.lastPhase = phase;
            boolean phaseChanged = previous != null && previous != phase;

            // Silence long-abandoned burnt cauldrons so they stop emitting particles forever (still bottleable as Slop)
            if (phase == BrewCalculator.BrewPhase.BURNT && !phaseChanged && recipe != null) {
                long elapsed = Math.max(0L, nowSec - session.startTimeEpoch());
                if (elapsed > recipe.maxBrewSeconds * 1.5 + BURNT_PARTICLE_MUTE_AFTER_SEC) {
                    continue;
                }
            }

            emitBrewingParticles(level, cached.pos, phase, recipe, phaseChanged);
        }

        if (brokenKeys != null) {
            for (String key : brokenKeys) {
                brewState.removeSessionByKey(key);
                SESSION_CACHE.remove(key);
            }
        }
    }

    public static void emitBrewingParticles(
            ServerLevel level,
            BlockPos pos,
            BrewCalculator.BrewPhase phase,
            @Nullable BrewRecipe recipe,
            boolean phaseChanged
    ) {
        double cx = pos.getX() + 0.5;
        double cy = pos.getY() + 0.92;
        double cz = pos.getZ() + 0.5;
        ColorParticleOption drinkColor = recipe != null ? createDrinkColorParticle(recipe.colorRgb) : null;

        switch (phase) {
            case NO_RECIPE -> {
                level.sendParticles(ParticleTypes.BUBBLE_POP, cx, cy, cz, 2, 0.18, 0.04, 0.18, 0.01);
                level.sendParticles(ParticleTypes.WHITE_SMOKE, cx, cy + 0.08, cz, 1, 0.12, 0.05, 0.12, 0.01);
            }
            case HEATING -> {
                level.sendParticles(ParticleTypes.BUBBLE_POP, cx, cy, cz, 3, 0.2, 0.05, 0.2, 0.02);
                level.sendParticles(ParticleTypes.WHITE_SMOKE, cx, cy + 0.1, cz, 3, 0.16, 0.08, 0.16, 0.02);
            }
            case SIMMERING -> {
                if (drinkColor != null) {
                    level.sendParticles(drinkColor, cx, cy + 0.08, cz, 5, 0.22, 0.12, 0.22, 0.02);
                }
                level.sendParticles(ParticleTypes.BUBBLE_POP, cx, cy, cz, 3, 0.2, 0.05, 0.2, 0.02);
                level.sendParticles(ParticleTypes.SMOKE, cx, cy + 0.12, cz, 1, 0.14, 0.06, 0.14, 0.01);
            }
            case OPTIMAL -> {
                level.sendParticles(ParticleTypes.HAPPY_VILLAGER, cx, cy + 0.12, cz, 6, 0.28, 0.18, 0.28, 0.02);
                level.sendParticles(ParticleTypes.END_ROD, cx, cy + 0.1, cz, 3, 0.18, 0.15, 0.18, 0.03);
                if (drinkColor != null) {
                    level.sendParticles(drinkColor, cx, cy + 0.05, cz, 3, 0.2, 0.1, 0.2, 0.02);
                }
                if (phaseChanged) {
                    level.playSound(null, pos, SoundEvents.BREWING_STAND_BREW, SoundSource.BLOCKS, 0.65f, 1.2f);
                    level.playSound(null, pos, SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.BLOCKS, 0.4f, 1.4f);
                }
            }
            case PASSING -> {
                if (drinkColor != null) {
                    level.sendParticles(drinkColor, cx, cy + 0.06, cz, 3, 0.2, 0.1, 0.2, 0.02);
                }
                level.sendParticles(ParticleTypes.SMALL_FLAME, cx, cy + 0.1, cz, 3, 0.2, 0.1, 0.2, 0.02);
                level.sendParticles(ParticleTypes.SMOKE, cx, cy + 0.14, cz, 3, 0.18, 0.08, 0.18, 0.02);
            }
            case OVERBREWING -> {
                level.sendParticles(ParticleTypes.LARGE_SMOKE, cx, cy + 0.12, cz, 4, 0.2, 0.1, 0.2, 0.03);
                level.sendParticles(ParticleTypes.FLAME, cx, cy + 0.08, cz, 3, 0.2, 0.08, 0.2, 0.02);
                level.sendParticles(ParticleTypes.ANGRY_VILLAGER, cx, cy + 0.2, cz, 2, 0.22, 0.12, 0.22, 0.01);
                if (phaseChanged) {
                    level.playSound(null, pos, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.45f, 1.25f);
                }
            }
            case BURNT -> {
                level.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, cx, cy + 0.15, cz, 2, 0.15, 0.1, 0.15, 0.02);
                level.sendParticles(ParticleTypes.LARGE_SMOKE, cx, cy + 0.1, cz, 3, 0.2, 0.1, 0.2, 0.03);
                level.sendParticles(ParticleTypes.WITCH, cx, cy + 0.08, cz, 4, 0.22, 0.12, 0.22, 0.02);
                if (phaseChanged) {
                    level.playSound(null, pos, SoundEvents.LAVA_EXTINGUISH, SoundSource.BLOCKS, 0.55f, 0.7f);
                }
            }
        }
    }

    private static ColorParticleOption createDrinkColorParticle(int colorRgb) {
        return COLOR_PARTICLE_CACHE.computeIfAbsent(colorRgb, rgb -> {
            float r = ((rgb >> 16) & 0xFF) / 255.0f;
            float g = ((rgb >> 8) & 0xFF) / 255.0f;
            float b = (rgb & 0xFF) / 255.0f;
            return ColorParticleOption.create(ParticleTypes.ENTITY_EFFECT, r, g, b);
        });
    }

    private static @Nullable ResourceKey<Level> parseDimensionKey(String dimensionId) {
        if (dimensionId == null || dimensionId.isBlank()) {
            return Level.OVERWORLD;
        }
        Identifier id = Identifier.tryParse(dimensionId);
        return id != null ? ResourceKey.create(Registries.DIMENSION, id) : null;
    }

    private static boolean hasNearbyPlayer(ServerLevel level, BlockPos pos) {
        double cx = pos.getX() + 0.5;
        double cy = pos.getY() + 0.5;
        double cz = pos.getZ() + 0.5;
        for (ServerPlayer player : level.players()) {
            double dx = player.getX() - cx;
            double dy = player.getY() - cy;
            double dz = player.getZ() - cz;
            if (dx * dx + dy * dy + dz * dz <= PARTICLE_VIEW_RANGE_SQ) {
                return true;
            }
        }
        return false;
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
