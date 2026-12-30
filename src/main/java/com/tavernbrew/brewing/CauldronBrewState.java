package com.tavernbrew.brewing;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.tavernbrew.TavernBrewMod;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public final class CauldronBrewState extends SavedData {
    private static final Codec<CauldronBrewState> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.unboundedMap(Codec.STRING, BrewSession.CODEC)
                    .optionalFieldOf("sessions", Map.of())
                    .forGetter(state -> state.sessions)
    ).apply(instance, CauldronBrewState::new));

    public static final SavedDataType<CauldronBrewState> TYPE = new SavedDataType<>(
            TavernBrewMod.id("cauldron_brews"),
            CauldronBrewState::new,
            CODEC,
            null
    );

    private final Map<String, BrewSession> sessions;

    public CauldronBrewState() {
        this.sessions = new HashMap<>();
    }

    private CauldronBrewState(Map<String, BrewSession> loaded) {
        this.sessions = new HashMap<>(loaded);
    }

    public static CauldronBrewState get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(TYPE);
    }

    public static String posKey(ServerLevel level, BlockPos pos) {
        return level.dimension().identifier().toString() + "|" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    public Optional<BrewSession> getSession(ServerLevel level, BlockPos pos) {
        return Optional.ofNullable(sessions.get(posKey(level, pos)));
    }

    public void putSession(ServerLevel level, BlockPos pos, BrewSession session) {
        sessions.put(posKey(level, pos), session);
        setDirty();
    }

    public void removeSession(ServerLevel level, BlockPos pos) {
        removeSessionByKey(posKey(level, pos));
    }

    public void removeSessionByKey(String key) {
        if (sessions.remove(key) != null) {
            setDirty();
        }
    }

    public Map<String, BrewSession> sessionsView() {
        return Collections.unmodifiableMap(sessions);
    }

    public Map<String, BrewSession> snapshotSessions() {
        return new HashMap<>(sessions);
    }

    public static BlockPos parseBlockPos(String key) {
        if (key == null) {
            return null;
        }
        int sep = key.indexOf('|');
        if (sep < 0 || sep + 1 >= key.length()) {
            return null;
        }
        int c1 = key.indexOf(',', sep + 1);
        if (c1 < 0) {
            return null;
        }
        int c2 = key.indexOf(',', c1 + 1);
        if (c2 < 0 || c2 + 1 >= key.length()) {
            return null;
        }
        try {
            int x = Integer.parseInt(key.substring(sep + 1, c1));
            int y = Integer.parseInt(key.substring(c1 + 1, c2));
            int z = Integer.parseInt(key.substring(c2 + 1));
            return new BlockPos(x, y, z);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public int activeCount() {
        return sessions.size();
    }
}
