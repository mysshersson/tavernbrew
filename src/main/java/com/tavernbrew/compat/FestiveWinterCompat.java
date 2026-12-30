package com.tavernbrew.compat;

import com.tavernbrew.TavernBrewMod;
import com.tavernbrew.config.ConfigManager;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Isolated optional integration bridge for festive_winter ("Свет Биврёста" / FimbulvetrApi).
 * Loaded strictly lazily only when FabricLoader reports mod "festive_winter" is present,
 * guaranteeing zero NoClassDefFoundError when festive_winter is absent or older.
 */
public final class FestiveWinterCompat {
    public static final String MOD_ID = "festive_winter";

    public interface Bridge {
        boolean isActive(@Nullable ServerLevel level);

        int getRemainingSeconds(@Nullable ServerLevel level);

        boolean clearFrostbiteAndGrantWarmth(ServerPlayer player, int immunitySeconds);

        String describeStatus();
    }

    private static volatile boolean initialized = false;
    private static volatile @Nullable Bridge activeBridge = null;
    private static volatile @Nullable Bridge testOverride = null;

    private FestiveWinterCompat() {
    }

    public static void init() {
        initialized = true;
        if (!isFestiveWinterLoaded()) {
            activeBridge = null;
            TavernBrewMod.LOGGER.info("Optional compat: festive_winter not loaded (standalone mode).");
            return;
        }
        activeBridge = FimbulvetrReflectiveAdapter.tryCreate(ConfigManager.getConfig().festiveWinterApiClass);
        if (activeBridge != null) {
            TavernBrewMod.LOGGER.info("Optional compat: connected to festive_winter via {}.", activeBridge.describeStatus());
        } else {
            TavernBrewMod.LOGGER.info("Optional compat: festive_winter is loaded, FimbulvetrApi not present yet (safe fallback active).");
        }
    }

    public static boolean isFestiveWinterLoaded() {
        try {
            return FabricLoader.getInstance().isModLoaded(MOD_ID);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String getBridgeStatus() {
        if (testOverride != null) {
            return "test_override:" + testOverride.describeStatus();
        }
        if (!initialized) {
            init();
        }
        if (activeBridge != null) {
            return activeBridge.describeStatus();
        }
        return isFestiveWinterLoaded() ? "festive_winter_loaded_no_fimbulvetr_api" : "not_loaded";
    }

    /**
     * Test-only hook to simulate an active festive_winter FimbulvetrApi in JUnit / GameTests.
     */
    public static void setTestOverride(@Nullable Bridge bridge) {
        testOverride = bridge;
    }

    public static boolean isFimbulvetrActive(@Nullable ServerLevel level) {
        Bridge bridge = resolveBridge();
        if (bridge == null) {
            return false;
        }
        try {
            return bridge.isActive(level);
        } catch (Throwable t) {
            TavernBrewMod.LOGGER.debug("FimbulvetrApi.isActive call failed safely: {}", t.toString());
            return false;
        }
    }

    public static int getRemainingSeconds(@Nullable ServerLevel level) {
        Bridge bridge = resolveBridge();
        if (bridge == null) {
            return 0;
        }
        try {
            return Math.max(0, bridge.getRemainingSeconds(level));
        } catch (Throwable t) {
            TavernBrewMod.LOGGER.debug("FimbulvetrApi.getRemainingSeconds call failed safely: {}", t.toString());
            return 0;
        }
    }

    /**
     * Clears Niflheim Frostbite and grants warmth immunity via FimbulvetrApi when available,
     * and always clears vanilla powder-snow freeze ticks as a safe baseline.
     */
    public static boolean clearFrostbiteAndGrantWarmth(ServerPlayer player, int immunitySeconds) {
        if (player == null) {
            return false;
        }
        player.setTicksFrozen(0);
        Bridge bridge = resolveBridge();
        if (bridge == null) {
            return false;
        }
        try {
            return bridge.clearFrostbiteAndGrantWarmth(player, Math.max(1, immunitySeconds));
        } catch (Throwable t) {
            TavernBrewMod.LOGGER.debug("FimbulvetrApi.clearFrostbiteAndGrantWarmth failed safely: {}", t.toString());
            return false;
        }
    }

    private static @Nullable Bridge resolveBridge() {
        if (testOverride != null) {
            return testOverride;
        }
        if (!initialized) {
            init();
        }
        return activeBridge;
    }

    /**
     * Isolated nested class — only touched when festive_winter is loaded.
     * Caches MethodHandles for zero-overhead invocation across candidate FimbulvetrApi class names.
     */
    private static final class FimbulvetrReflectiveAdapter implements Bridge {
        private static final List<String> DEFAULT_CANDIDATES = List.of(
                "winter.FimbulvetrApi",
                "winter.api.FimbulvetrApi",
                "com.festivewinter.api.FimbulvetrApi",
                "com.festivewinter.FimbulvetrApi"
        );

        private final String className;
        private final @Nullable MethodHandle isActiveNoArg;
        private final @Nullable MethodHandle isActiveLevel;
        private final @Nullable MethodHandle isActiveServer;
        private final @Nullable MethodHandle remainingNoArg;
        private final @Nullable MethodHandle remainingLevel;
        private final @Nullable MethodHandle remainingServer;
        private final @Nullable MethodHandle clearWarmth;

        private FimbulvetrReflectiveAdapter(
                String className,
                @Nullable MethodHandle isActiveNoArg,
                @Nullable MethodHandle isActiveLevel,
                @Nullable MethodHandle isActiveServer,
                @Nullable MethodHandle remainingNoArg,
                @Nullable MethodHandle remainingLevel,
                @Nullable MethodHandle remainingServer,
                @Nullable MethodHandle clearWarmth
        ) {
            this.className = className;
            this.isActiveNoArg = isActiveNoArg;
            this.isActiveLevel = isActiveLevel;
            this.isActiveServer = isActiveServer;
            this.remainingNoArg = remainingNoArg;
            this.remainingLevel = remainingLevel;
            this.remainingServer = remainingServer;
            this.clearWarmth = clearWarmth;
        }

        static @Nullable FimbulvetrReflectiveAdapter tryCreate(@Nullable String configuredClass) {
            List<String> candidates = new ArrayList<>();
            if (configuredClass != null && !configuredClass.isBlank()) {
                candidates.add(configuredClass.trim());
            }
            candidates.addAll(DEFAULT_CANDIDATES);

            ClassLoader cl = FestiveWinterCompat.class.getClassLoader();
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();

            for (String candidate : candidates) {
                try {
                    Class<?> apiClass = Class.forName(candidate, false, cl);
                    MethodHandle isActive0 = findStatic(lookup, apiClass, "isActive");
                    MethodHandle isActiveLvl = findStatic(lookup, apiClass, "isActive", ServerLevel.class);
                    MethodHandle isActiveSrv = findStatic(lookup, apiClass, "isActive", MinecraftServer.class);
                    MethodHandle rem0 = findStatic(lookup, apiClass, "getRemainingSeconds");
                    MethodHandle remLvl = findStatic(lookup, apiClass, "getRemainingSeconds", ServerLevel.class);
                    MethodHandle remSrv = findStatic(lookup, apiClass, "getRemainingSeconds", MinecraftServer.class);
                    MethodHandle clear = findClearWarmth(lookup, apiClass);

                    if (isActive0 != null || isActiveLvl != null || isActiveSrv != null || clear != null) {
                        return new FimbulvetrReflectiveAdapter(
                                candidate, isActive0, isActiveLvl, isActiveSrv, rem0, remLvl, remSrv, clear
                        );
                    }
                } catch (ClassNotFoundException ignored) {
                    // Try next candidate
                } catch (Throwable t) {
                    TavernBrewMod.LOGGER.debug("Skipping candidate {}: {}", candidate, t.toString());
                }
            }
            return null;
        }

        private static @Nullable MethodHandle findStatic(MethodHandles.Lookup lookup, Class<?> cls, String name, Class<?>... params) {
            try {
                Method m = cls.getMethod(name, params);
                return lookup.unreflect(m);
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static @Nullable MethodHandle findClearWarmth(MethodHandles.Lookup lookup, Class<?> cls) {
            for (Class<?> playerParam : new Class<?>[]{ServerPlayer.class, Player.class, LivingEntity.class}) {
                MethodHandle h = findStatic(lookup, cls, "clearFrostbiteAndGrantWarmth", playerParam, int.class);
                if (h != null) {
                    return h;
                }
            }
            return null;
        }

        @Override
        public boolean isActive(@Nullable ServerLevel level) {
            try {
                if (isActiveNoArg != null) {
                    return (boolean) isActiveNoArg.invoke();
                }
                if (isActiveLevel != null && level != null) {
                    return (boolean) isActiveLevel.invoke(level);
                }
                if (isActiveServer != null && level != null && level.getServer() != null) {
                    return (boolean) isActiveServer.invoke(level.getServer());
                }
            } catch (Throwable ignored) {
            }
            return false;
        }

        @Override
        public int getRemainingSeconds(@Nullable ServerLevel level) {
            try {
                if (remainingNoArg != null) {
                    return ((Number) remainingNoArg.invoke()).intValue();
                }
                if (remainingLevel != null && level != null) {
                    return ((Number) remainingLevel.invoke(level)).intValue();
                }
                if (remainingServer != null && level != null && level.getServer() != null) {
                    return ((Number) remainingServer.invoke(level.getServer())).intValue();
                }
            } catch (Throwable ignored) {
            }
            return 0;
        }

        @Override
        public boolean clearFrostbiteAndGrantWarmth(ServerPlayer player, int immunitySeconds) {
            if (clearWarmth == null) {
                return false;
            }
            try {
                clearWarmth.invoke(player, immunitySeconds);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public String describeStatus() {
            return className;
        }
    }
}
