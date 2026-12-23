package com.tavernbrew.aging;

import com.tavernbrew.brewing.BrewCalculator;
import com.tavernbrew.component.BrewData;
import com.tavernbrew.component.BrewDataComponents;
import com.tavernbrew.config.BrewRecipe;
import com.tavernbrew.config.ConfigManager;
import com.tavernbrew.item.BrewDrinkItem;
import com.tavernbrew.item.BrewItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Zero-tick lazy barrel aging logic using monotonic Minecraft world game time (20 ticks = 1 sec, 24000 ticks = 1 day),
 * so aging works both in normal gameplay AND with /tick sprint:
 * - On barrel open: finalizes elapsed aging time for all BrewDrink stacks inside.
 * - On barrel close (when opener count drops to 0): stamps agingStartEpoch on remaining BrewDrink stacks.
 */
public final class BarrelAgingHelper {
    private static final long UNIX_EPOCH_CUTOFF = 1_000_000_000L;
    private static final long WORLD_CLOCK_OFFSET = 100_000L;

    private BarrelAgingHelper() {
    }

    /**
     * Returns monotonic server world seconds derived from Overworld gameTime (at 20 TPS: 1200s = 1 MC day).
     * Offset by WORLD_CLOCK_OFFSET so timestamps are always strictly positive and well below UNIX_EPOCH_CUTOFF.
     */
    public static long currentWorldSeconds(Level level) {
        long ticks = level.getServer() != null ? level.getServer().overworld().getGameTime() : level.getGameTime();
        return WORLD_CLOCK_OFFSET + Math.max(0L, ticks / 20L);
    }

    public static void onBarrelOpen(BarrelBlockEntity barrel) {
        Level level = barrel.getLevel();
        if (level == null || level.isClientSide()) {
            return;
        }

        long nowWorldSec = currentWorldSeconds(level);
        long nowUnixSec = Instant.now().getEpochSecond();
        long daySeconds = ConfigManager.getConfig().agingDaySeconds;
        String detectedWood = detectBarrelWoodType(level, barrel.getBlockPos());
        boolean changed = false;

        int size = barrel.getContainerSize();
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

            // Backward compatibility: handle legacy bottles stamped with Unix epoch (> 1e9)
            long nowForBottle = data.agingStartEpoch() >= UNIX_EPOCH_CUTOFF ? nowUnixSec : nowWorldSec;
            String barrelWood = !BrewData.BARREL_NONE.equals(data.barrelType()) ? data.barrelType() : detectedWood;
            BrewData updated = BrewCalculator.evaluateBarrelAging(
                    data,
                    recipeOpt.get(),
                    nowForBottle,
                    daySeconds,
                    barrelWood
            );
            stack.set(BrewDataComponents.BREW_DATA, updated);
            BrewDrinkItem.refreshPresentation(stack);
            changed = true;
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

        long nowWorldSec = currentWorldSeconds(level);
        String woodType = detectBarrelWoodType(level, barrel.getBlockPos());
        boolean changed = false;

        int size = barrel.getContainerSize();
        for (int slot = 0; slot < size; slot++) {
            ItemStack stack = barrel.getItem(slot);
            if (stack.isEmpty() || !stack.is(BrewItems.BREW_DRINK)) {
                continue;
            }
            BrewData data = stack.get(BrewDataComponents.BREW_DATA);
            if (data == null || data.isSlop() || data.isAging()) {
                continue;
            }
            BrewData aging = data.withAgingStarted(nowWorldSec, woodType);
            stack.set(BrewDataComponents.BREW_DATA, aging);
            BrewDrinkItem.refreshPresentation(stack);
            changed = true;
        }

        if (changed) {
            barrel.setChanged();
        }
    }

    /**
     * Detects barrel wood type from adjacent horizontal signs:
     * 1. Checks written sign text (e.g. "дуб", "ель", "тёмный дуб", "oak", "spruce", "dark_oak").
     * 2. If the sign is blank, falls back to the sign block's own WoodType (e.g. Spruce Wall Sign -> "spruce").
     * 3. Defaults to "oak" if no sign is attached.
     */
    public static String detectBarrelWoodType(Level level, BlockPos barrelPos) {
        String blockFallbackWood = null;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos signPos = barrelPos.relative(dir);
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
        if (text.contains("spruce") || text.contains("ель") || text.contains("елов") || text.contains("хвой")) {
            return "spruce";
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
        if (text.contains("cherry") || text.contains("вишн")) {
            return "cherry";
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
