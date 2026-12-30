package com.tavernbrew.aging;

import com.tavernbrew.brewing.BrewCalculator;
import com.tavernbrew.compat.FestiveWinterCompat;
import com.tavernbrew.component.BrewData;
import com.tavernbrew.component.BrewDataComponents;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.item.BrewDrinkItem;
import com.tavernbrew.item.BrewItems;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Strictly zero-tick lazy barrel aging controller:
 * - Persists an immutable BarrelData passport in BarrelBlockEntity NBT on barrel close.
 * - Inspects current aging status lazily on Shift + Right-Click with an empty hand (no GUI open).
 * - Evaluates live aging on barrel open (sealing any bottle taken out into inventory), while
 *   seamlessly resuming aging from the original start timestamp for bottles left inside the same barrel.
 * - Resets interrupted aging if a barrel is broken so drinks never age in inventory.
 */
public final class BarrelAgingHelper {
    private static final long UNIX_EPOCH_CUTOFF = 1_000_000_000L;
    private static final long WORLD_CLOCK_OFFSET = 100_000L;

    /**
     * Transient open-session metadata remembering the exact original aging start of drinks
     * that were actively aging in this barrel when opened, so peeking or adding more bottles
     * never freezes or resets their maturation timer.
     */
    public record OpenResume(
            long originalStartEpoch,
            @Nullable BarrelData passport,
            boolean legacyWorldClock,
            long legacyBaseAgedSeconds
    ) {
    }

    private BarrelAgingHelper() {
    }

    public static void register() {
        // Shift + Right-Click empty-handed on a barrel -> lazy inspection without interrupting aging
        UseBlockCallback.EVENT.register(BarrelAgingHelper::onInspectBarrel);

        // Breaking a barrel resets any unfinalized aging stacks so they don't tick/age in inventory
        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
            if (!world.isClientSide() && state.is(Blocks.BARREL) && blockEntity instanceof BarrelBlockEntity barrel) {
                onBarrelBroken(barrel);
            }
            return true;
        });
    }

    /**
     * Returns monotonic server world seconds derived from Overworld gameTime (used for cauldron timers & legacy bottles).
     */
    public static long currentWorldSeconds(Level level) {
        long ticks = level.getServer() != null ? level.getServer().overworld().getGameTime() : level.getGameTime();
        return WORLD_CLOCK_OFFSET + Math.max(0L, ticks / 20L);
    }

    private static InteractionResult onInspectBarrel(
            Player player,
            Level world,
            InteractionHand hand,
            BlockHitResult hitResult
    ) {
        if (hand != InteractionHand.MAIN_HAND
                || !(world instanceof ServerLevel level)
                || !(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.PASS;
        }
        if (!serverPlayer.isShiftKeyDown() || !serverPlayer.getMainHandItem().isEmpty()) {
            return InteractionResult.PASS;
        }

        BlockPos pos = hitResult.getBlockPos();
        if (!level.getBlockState(pos).is(Blocks.BARREL)) {
            return InteractionResult.PASS;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof BarrelBlockEntity barrel)) {
            return InteractionResult.PASS;
        }

        BarrelData passport = resolveActivePassport(barrel, level);
        if (passport == null) {
            return InteractionResult.PASS;
        }

        long nowUnixSec = Instant.now().getEpochSecond();
        boolean fimbulvetrNow = FestiveWinterCompat.isFimbulvetrActive(level);
        BarrelData inspectPassport = fimbulvetrNow ? passport.withBifrostInfused(true) : passport;
        BrewRecipe recipe = ConfigManager.getRecipe(inspectPassport.recipeKey()).orElse(null);
        AgingCalculator.AgingResult eval = AgingCalculator.evaluate(inspectPassport, recipe, nowUnixSec);

        String recipeName = recipe != null ? recipe.displayName : passport.recipeKey();
        String elapsedText = AgingCalculator.formatDurationHours(eval.realHours());
        int qualityPct = Math.round(eval.finalQuality() * 100.0f);
        String tierLabel = eval.scorched() ? "Жжёный (перегорел)" : eval.tier().displayName();
        int tierRgb = eval.scorched() ? 0xE8590C : eval.tier().colorRgb();

        // Compact actionbar readout
        String starsText = "★".repeat(Math.clamp(eval.stars(), 1, 5)) + "☆".repeat(5 - Math.clamp(eval.stars(), 1, 5));
        StringBuilder overlay = new StringBuilder();
        overlay.append("🪵 ").append(recipeName).append(' ').append(starsText)
                .append(" • ").append(elapsedText)
                .append(" • ").append(qualityPct).append("% (").append(tierLabel).append(")");
        if (eval.scorched()) {
            overlay.append(" • 🔥 ПЕРЕГОРЕЛО!");
        } else if (eval.zone() == AgingCalculator.EnvironmentZone.NETHER && !eval.wood().isNetherHeatResistant()) {
            overlay.append(" • ⚠ Незер: до перегорания ")
                    .append(AgingCalculator.formatDurationHours(eval.remainingSafeNetherHours()));
        }
        serverPlayer.sendOverlayMessage(Component.literal(overlay.toString())
                .withStyle(style -> style.withBold(eval.scorched()).withColor(TextColor.fromRgb(tierRgb))));

        // Detailed chat readout
        serverPlayer.sendSystemMessage(Component.literal("🪵 Бочка: ")
                .withStyle(style -> style.withColor(TextColor.fromRgb(0xF5B841)))
                .append(Component.literal(recipeName + " " + starsText)
                        .withStyle(style -> style.withBold(true).withColor(TextColor.fromRgb(tierRgb))))
                .append(Component.literal(" (" + eval.wood().displayName() + " • " + eval.zone().displayName() + ", Y: " + eval.barrelY() + ")")
                        .withStyle(style -> style.withColor(TextColor.fromRgb(0xC9B99B)))));

        serverPlayer.sendSystemMessage(Component.literal("   ⏱ Выдержка: ")
                .withStyle(ChatFormatting.GRAY)
                .append(Component.literal(elapsedText)
                        .withStyle(ChatFormatting.WHITE))
                .append(Component.literal(" (эфф. " + AgingCalculator.formatDurationHours(eval.effectiveHours()) + ")")
                        .withStyle(ChatFormatting.DARK_GRAY))
                .append(Component.literal(" • Качество: " + qualityPct + "% • Тир: ")
                        .withStyle(ChatFormatting.GRAY))
                .append(Component.literal(tierLabel)
                        .withStyle(style -> style.withBold(true).withColor(TextColor.fromRgb(tierRgb)))));

        if (eval.scorched()) {
            serverPlayer.sendSystemMessage(Component.literal("   🔥 ПЕРЕГОРЕЛО! Древесина не выдержала жар Незера — внутри Жжёный / Адский самогон!")
                    .withStyle(style -> style.withBold(true).withColor(TextColor.fromRgb(0xFF595E))));
        } else {
            if (eval.zone() == AgingCalculator.EnvironmentZone.NETHER && !eval.wood().isNetherHeatResistant()) {
                serverPlayer.sendSystemMessage(Component.literal("   ⚠ Осторожно (Незер): перегорит через "
                                + AgingCalculator.formatDurationHours(eval.remainingSafeNetherHours())
                                + "! Для безопасности используйте Багровое или Искажённое дерево.")
                        .withStyle(style -> style.withColor(TextColor.fromRgb(0xFF922B))));
            }
            if (recipe != null && recipe.agingRequired && eval.stars() < 5) {
                double targetEffHours = AgingCalculator.requiredStarMaturationHours(recipe, ConfigManager.getConfig().agingDaySeconds);
                if (eval.effectiveHours() < targetEffHours) {
                    double speed = eval.realHours() > 0.0001 ? (eval.effectiveHours() / eval.realHours())
                            : (eval.zone() == AgingCalculator.EnvironmentZone.NETHER ? ConfigManager.getConfig().aging.netherSpeedMultiplier
                            : (eval.zone() == AgingCalculator.EnvironmentZone.HIGHLAND ? ConfigManager.getConfig().aging.highlandSpeedMultiplier : 1.0));
                    double remRealHours = Math.max(0.0, (targetEffHours - eval.effectiveHours()) / Math.max(0.01, speed));
                    serverPlayer.sendSystemMessage(Component.literal("   ★ До полной выдержки (5★): ещё "
                                    + AgingCalculator.formatDurationHours(remRealHours))
                            .withStyle(style -> style.withColor(TextColor.fromRgb(0xFFD15C))));
                }
            }
            if (eval.nextTier() != null && eval.hoursToNextTier() > 0.0) {
                serverPlayer.sendSystemMessage(Component.literal("   ✦ До тира «" + eval.nextTier().displayName() + "»: ещё "
                                + AgingCalculator.formatDurationHours(eval.hoursToNextTier()))
                        .withStyle(style -> style.withColor(TextColor.fromRgb(0xA5D8FF))));
            }
            if (eval.bifrostInfused()) {
                serverPlayer.sendSystemMessage(Component.literal("   ")
                        .append(BrewDrinkItem.buildGradientComponent("✦ Свет Биврёста (+10% к качеству)", 0x5CE1E6, 0xB388FF)));
            }
        }

        return InteractionResult.SUCCESS;
    }

    public static @Nullable BarrelData resolveActivePassport(BarrelBlockEntity barrel, Level level) {
        if (barrel instanceof BarrelPassportHolder holder) {
            BarrelData stored = holder.tavernbrew$getPassport();
            if (stored != null && stored.startEpochSec() > 0L) {
                return stored;
            }
        }
        // Fallback: synthesize passport from first active aging bottle inside the barrel (for legacy barrels)
        BarrelWood detectedWood = detectBarrelWood(level, barrel.getBlockPos());
        Identifier dimId = level.dimension().identifier();
        int y = barrel.getBlockPos().getY();
        for (int slot = 0; slot < barrel.getContainerSize(); slot++) {
            ItemStack stack = barrel.getItem(slot);
            if (stack.isEmpty() || !stack.is(BrewItems.BREW_DRINK)) {
                continue;
            }
            BrewData data = stack.get(BrewDataComponents.BREW_DATA);
            if (data != null && !data.isSlop() && data.isAging()) {
                long start = data.agingStartEpoch();
                if (start < UNIX_EPOCH_CUTOFF) {
                    long elapsedWorld = Math.max(0L, currentWorldSeconds(level) - start);
                    start = Math.max(1L, Instant.now().getEpochSecond() - elapsedWorld);
                }
                return data.toBarrelPassport(start, detectedWood, y, dimId);
            }
        }
        return null;
    }

    public static void onBarrelBroken(BarrelBlockEntity barrel) {
        boolean changed = false;
        if (barrel instanceof BarrelPassportHolder holder) {
            holder.tavernbrew$takeOpenResumes();
            if (holder.tavernbrew$getPassport() != null) {
                holder.tavernbrew$setPassport(null);
                changed = true;
            }
        }
        for (int slot = 0; slot < barrel.getContainerSize(); slot++) {
            ItemStack stack = barrel.getItem(slot);
            if (stack.isEmpty() || !stack.is(BrewItems.BREW_DRINK)) {
                continue;
            }
            BrewData data = stack.get(BrewDataComponents.BREW_DATA);
            if (data != null && !data.isSlop() && data.isAging()) {
                stack.set(BrewDataComponents.BREW_DATA, data.withAgingInterrupted());
                BrewDrinkItem.refreshPresentation(stack);
                changed = true;
            }
        }
        if (changed) {
            barrel.setChanged();
        }
    }

    public static void onBarrelOpen(BarrelBlockEntity barrel) {
        Level level = barrel.getLevel();
        if (level == null || level.isClientSide()) {
            return;
        }

        BarrelPassportHolder holder = (barrel instanceof BarrelPassportHolder h) ? h : null;
        BarrelData barrelPassport = holder != null ? holder.tavernbrew$getPassport() : null;
        if (holder != null) {
            holder.tavernbrew$setOpenResumes(null);
        }

        // Check whether any aging slot explicitly matches the stored barrelPassport timestamp
        // (distinguishes multi-batch barrels from externally backdated single-batch passports)
        int size = barrel.getContainerSize();
        boolean anyExactPassportMatch = false;
        if (barrelPassport != null && barrelPassport.startEpochSec() > 0L) {
            for (int slot = 0; slot < size; slot++) {
                ItemStack stack = barrel.getItem(slot);
                if (!stack.isEmpty() && stack.is(BrewItems.BREW_DRINK)) {
                    BrewData data = stack.get(BrewDataComponents.BREW_DATA);
                    if (data != null && data.isAging()
                            && data.agingStartEpoch() == barrelPassport.startEpochSec()
                            && barrelPassport.recipeKey().equals(data.recipeId())) {
                        anyExactPassportMatch = true;
                        break;
                    }
                }
            }
        }

        // Lazily compute sign wood detection & Fimbulvetr state ONLY if an actively aging drink is present
        long nowWorldSec = -1L;
        long nowUnixSec = -1L;
        Boolean fimbulvetrNow = null;
        long daySeconds = -1L;
        BarrelWood detectedWood = null;
        Identifier dimId = null;
        int barrelY = 0;
        boolean changed = false;
        Map<BrewData, OpenResume> openResumes = null;

        for (int slot = 0; slot < size; slot++) {
            ItemStack stack = barrel.getItem(slot);
            if (stack.isEmpty() || !stack.is(BrewItems.BREW_DRINK)) {
                continue;
            }
            BrewData data = stack.get(BrewDataComponents.BREW_DATA);
            if (data == null || data.isSlop() || !data.isAging()) {
                continue;
            }
            Optional<BrewRecipe> recipeOpt = ConfigManager.getRecipe(data.recipeId());
            if (recipeOpt.isEmpty()) {
                continue;
            }
            BrewRecipe recipe = recipeOpt.get();

            if (detectedWood == null) {
                detectedWood = detectBarrelWood(level, barrel.getBlockPos());
                dimId = level.dimension().identifier();
                barrelY = barrel.getBlockPos().getY();
                nowUnixSec = Instant.now().getEpochSecond();
                nowWorldSec = currentWorldSeconds(level);
                daySeconds = ConfigManager.getConfig().agingDaySeconds;
                fimbulvetrNow = level instanceof ServerLevel sl && FestiveWinterCompat.isFimbulvetrActive(sl);
            }

            BrewData updated;
            OpenResume resume;
            if (data.agingStartEpoch() < UNIX_EPOCH_CUTOFF) {
                // Backward compatibility: legacy bottles stamped with world-clock seconds (< 1e9)
                String barrelWoodName = !BrewData.BARREL_NONE.equals(data.barrelType())
                        ? data.barrelType()
                        : detectedWood.serializedName();
                updated = BrewCalculator.evaluateBarrelAging(
                        data,
                        recipe,
                        nowWorldSec,
                        daySeconds,
                        barrelWoodName
                );
                resume = new OpenResume(data.agingStartEpoch(), null, true, data.agedSeconds());
            } else {
                // Zero-tick Unix timestamp craft aging via AgingCalculator
                boolean useStoredPassport = barrelPassport != null
                        && barrelPassport.recipeKey().equals(data.recipeId())
                        && barrelPassport.startEpochSec() > 0L
                        && (!anyExactPassportMatch || data.agingStartEpoch() == barrelPassport.startEpochSec());
                BarrelData effectivePassport = useStoredPassport
                        ? barrelPassport
                        : data.toBarrelPassport(data.agingStartEpoch(), detectedWood, barrelY, dimId);
                if (Boolean.TRUE.equals(fimbulvetrNow) || data.isBifrostInfused()) {
                    effectivePassport = effectivePassport.withBifrostInfused(true);
                }
                AgingCalculator.AgingResult result = AgingCalculator.evaluate(effectivePassport, recipe, nowUnixSec);
                updated = data.withCraftAgingFinalized(effectivePassport, result);
                resume = new OpenResume(effectivePassport.startEpochSec(), effectivePassport, false, 0L);
            }

            stack.set(BrewDataComponents.BREW_DATA, updated);
            BrewDrinkItem.refreshPresentation(stack);
            if (openResumes == null) {
                openResumes = new HashMap<>(4);
            }
            openResumes.putIfAbsent(updated, resume);
            changed = true;
        }

        if (holder != null) {
            if (openResumes != null) {
                holder.tavernbrew$setOpenResumes(openResumes);
            }
            if (barrelPassport != null) {
                holder.tavernbrew$setPassport(null);
                changed = true;
            }
        }

        if (changed) {
            barrel.setChanged();
        }
    }

    public static void onBarrelClose(BarrelBlockEntity barrel) {
        Level level = barrel.getLevel();
        if (level == null || level.isClientSide()) {
            return;
        }

        BarrelPassportHolder holder = (barrel instanceof BarrelPassportHolder h) ? h : null;
        Map<BrewData, OpenResume> openResumes = holder != null ? holder.tavernbrew$takeOpenResumes() : null;

        // Lazily detect wood sign & Fimbulvetr ONLY when an eligible drink needs aging started/resumed
        long nowUnixSec = -1L;
        Boolean fimbulvetrNow = null;
        BarrelWood wood = null;
        Identifier dimId = null;
        int barrelY = 0;
        boolean changed = false;
        boolean hasAnyAging = false;
        BarrelData earliestPassport = null;

        int size = barrel.getContainerSize();
        for (int slot = 0; slot < size; slot++) {
            ItemStack stack = barrel.getItem(slot);
            if (stack.isEmpty() || !stack.is(BrewItems.BREW_DRINK)) {
                continue;
            }
            BrewData data = stack.get(BrewDataComponents.BREW_DATA);
            if (data == null || data.isSlop()) {
                continue;
            }
            if (data.isAging()) {
                hasAnyAging = true;
                continue;
            }

            // Case 1: Bottle was actively aging in THIS barrel when opened and was left inside -> resume from original start!
            OpenResume resume = openResumes != null ? openResumes.get(data) : null;
            if (resume != null) {
                if (wood == null) {
                    nowUnixSec = Instant.now().getEpochSecond();
                    fimbulvetrNow = level instanceof ServerLevel sl && FestiveWinterCompat.isFimbulvetrActive(sl);
                    wood = detectBarrelWood(level, barrel.getBlockPos());
                    dimId = level.dimension().identifier();
                    barrelY = barrel.getBlockPos().getY();
                }

                BrewData resumed;
                if (resume.legacyWorldClock()) {
                    resumed = data.withAgingResumed(
                            resume.originalStartEpoch(),
                            data.resolvedWood(),
                            barrelY,
                            dimId,
                            Boolean.TRUE.equals(fimbulvetrNow) || data.isBifrostInfused(),
                            resume.legacyBaseAgedSeconds()
                    );
                } else {
                    BarrelData orig = resume.passport();
                    BarrelWood origWood = orig != null ? orig.woodType() : wood;
                    int origY = orig != null ? orig.barrelY() : barrelY;
                    Identifier origDim = orig != null ? orig.dimensionId() : dimId;
                    boolean bifrost = Boolean.TRUE.equals(fimbulvetrNow)
                            || (orig != null && orig.bifrostInfused())
                            || data.isBifrostInfused();
                    resumed = data.withAgingResumed(
                            resume.originalStartEpoch(),
                            origWood,
                            origY,
                            origDim,
                            bifrost,
                            0L
                    );
                    BarrelData candidatePassport = orig != null
                            ? orig.withBifrostInfused(bifrost)
                            : resumed.toBarrelPassport(resume.originalStartEpoch(), origWood, origY, origDim, bifrost);
                    if (earliestPassport == null || candidatePassport.startEpochSec() < earliestPassport.startEpochSec()) {
                        earliestPassport = candidatePassport;
                    }
                }
                stack.set(BrewDataComponents.BREW_DATA, resumed);
                BrewDrinkItem.refreshPresentation(stack);
                hasAnyAging = true;
                changed = true;
                continue;
            }

            // Case 2: Matured (AGED / VINTAGE / GRAND_RESERVE) or SCORCHED bottles taken out previously stay fixed forever.
            // FRESH (< 24h, non-scorched) bottles that were moved between barrels or stuck from an older version resume aging!
            if (data.finalized() && data.hasBarrelHistory()
                    && (data.resolvedAgeTier() != AgeTier.FRESH || data.isScorched())) {
                continue;
            }

            // Case 3: Fresh / unaged (or unfinished FRESH < 24h) bottle placed into the barrel -> start/continue aging.
            if (wood == null) {
                nowUnixSec = Instant.now().getEpochSecond();
                fimbulvetrNow = level instanceof ServerLevel sl && FestiveWinterCompat.isFimbulvetrActive(sl);
                wood = detectBarrelWood(level, barrel.getBlockPos());
                dimId = level.dimension().identifier();
                barrelY = barrel.getBlockPos().getY();
            }

            boolean bifrost = Boolean.TRUE.equals(fimbulvetrNow) || data.isBifrostInfused();
            long priorSeconds = (data.hasBarrelHistory() && data.agedSeconds() > 0L) ? data.agedSeconds() : 0L;
            long effectiveStart = Math.max(UNIX_EPOCH_CUTOFF, nowUnixSec - priorSeconds);
            BrewData aging = priorSeconds > 0L
                    ? data.withAgingResumed(effectiveStart, wood, barrelY, dimId, bifrost, 0L)
                    : data.withAgingStarted(nowUnixSec, wood, barrelY, dimId, bifrost);
            stack.set(BrewDataComponents.BREW_DATA, aging);
            BrewDrinkItem.refreshPresentation(stack);
            hasAnyAging = true;
            BarrelData candidatePassport = aging.toBarrelPassport(effectiveStart, wood, barrelY, dimId, bifrost);
            if (earliestPassport == null || candidatePassport.startEpochSec() < earliestPassport.startEpochSec()) {
                earliestPassport = candidatePassport;
            }
            changed = true;
        }

        if (holder != null) {
            if (earliestPassport != null) {
                holder.tavernbrew$setPassport(earliestPassport);
                changed = true;
            } else if (!hasAnyAging && holder.tavernbrew$getPassport() != null) {
                holder.tavernbrew$setPassport(null);
                changed = true;
            }
        }

        if (changed) {
            barrel.setChanged();
        }
    }

    public static BarrelWood detectBarrelWood(Level level, BlockPos barrelPos) {
        return BarrelWood.fromString(detectBarrelWoodType(level, barrelPos));
    }

    /**
     * Detects barrel wood type from adjacent horizontal signs:
     * 1. Checks written sign text (RU + EN keywords for oak, dark_oak, spruce, cherry, crimson, warped, etc.).
     * 2. If the sign is blank, falls back to the sign block's own WoodType (e.g. Crimson Wall Sign -> "crimson").
     * 3. Defaults to "oak" if no sign is attached.
     */
    public static String detectBarrelWoodType(Level level, BlockPos barrelPos) {
        String blockFallbackWood = null;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos signPos = barrelPos.relative(dir);
            if (!level.isLoaded(signPos)) {
                continue;
            }
            BlockEntity be = level.getBlockEntity(signPos);
            if (be instanceof SignBlockEntity sign) {
                String parsed = parseWoodFromSignMessages(sign.getText(SignTextSlot.FRONT).getMessages(false));
                if (parsed == null) {
                    parsed = parseWoodFromSignMessages(sign.getText(SignTextSlot.BACK).getMessages(false));
                }
                if (parsed != null) {
                    return parsed;
                }
                if (blockFallbackWood == null) {
                    Block block = level.getBlockState(signPos).getBlock();
                    if (block instanceof SignBlock signBlock) {
                        blockFallbackWood = signBlock.type().name();
                    }
                }
            }
        }
        return blockFallbackWood != null ? blockFallbackWood : "oak";
    }

    public static String parseWoodFromSignMessages(List<Component> lines) {
        if (lines == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Component line : lines) {
            if (line != null) {
                sb.append(line.getString()).append(' ');
            }
        }
        return parseWoodKeyword(sb.toString());
    }

    public static String parseWoodKeyword(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.toLowerCase(Locale.ROOT);
        if (text.contains("dark_oak") || text.contains("dark oak") || text.contains("тёмн") || text.contains("темн")) {
            return "dark_oak";
        }
        if (text.contains("crimson") || text.contains("багр") || text.contains("кримз")) {
            return "crimson";
        }
        if (text.contains("warped") || text.contains("искаж") || text.contains("варп")) {
            return "warped";
        }
        if (text.contains("spruce") || text.contains("ель") || text.contains("елов") || text.contains("хвой")) {
            return "spruce";
        }
        if (text.contains("cherry") || text.contains("вишн")) {
            return "cherry";
        }
        if (text.contains("birch") || text.contains("берёз") || text.contains("берез")) {
            return "birch";
        }
        if (text.contains("jungle") || text.contains("троп") || text.contains("джунгл")) {
            return "jungle";
        }
        if (text.contains("acacia") || text.contains("акац")) {
            return "acacia";
        }
        if (text.contains("mangrove") || text.contains("мангр")) {
            return "mangrove";
        }
        if (text.contains("oak") || text.contains("дуб")) {
            return "oak";
        }
        return null;
    }
}
