package com.tavernbrew.brewing;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.tavernbrew.TavernBrewMod;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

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
        if (sessions.remove(posKey(level, pos)) != null) {
            setDirty();
        }
    }

    public int activeCount() {
        return sessions.size();
    }
}
