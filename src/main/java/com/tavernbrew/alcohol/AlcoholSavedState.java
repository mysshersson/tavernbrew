package com.tavernbrew.alcohol;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.tavernbrew.TavernBrewMod;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public final class AlcoholSavedState extends SavedData {
    private static final Codec<AlcoholSavedState> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.unboundedMap(Codec.STRING, PlayerAlcoholState.CODEC)
                    .optionalFieldOf("players", Map.of())
                    .forGetter(state -> state.savedPlayers)
    ).apply(instance, AlcoholSavedState::new));

    public static final SavedDataType<AlcoholSavedState> TYPE = new SavedDataType<>(
            TavernBrewMod.id("player_alcohol"),
            AlcoholSavedState::new,
            CODEC,
            null
    );

    private final Map<String, PlayerAlcoholState> savedPlayers;

    public AlcoholSavedState() {
        this.savedPlayers = new HashMap<>();
    }

    private AlcoholSavedState(Map<String, PlayerAlcoholState> loaded) {
        this.savedPlayers = new HashMap<>(loaded);
    }

    public static AlcoholSavedState get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(TYPE);
    }

    public Optional<PlayerAlcoholState> take(UUID playerId) {
        PlayerAlcoholState removed = savedPlayers.remove(playerId.toString());
        if (removed != null) {
            setDirty();
        }
        return Optional.ofNullable(removed);
    }

    public void store(UUID playerId, PlayerAlcoholState state) {
        String key = playerId.toString();
        if (state == null || state.isEmpty()) {
            if (savedPlayers.remove(key) != null) {
                setDirty();
            }
        } else {
            savedPlayers.put(key, state);
            setDirty();
        }
    }
}
