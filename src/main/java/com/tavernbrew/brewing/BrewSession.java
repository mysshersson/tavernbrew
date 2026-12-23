package com.tavernbrew.brewing;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.LinkedHashMap;
import java.util.Map;

public record BrewSession(
        long startTimeEpoch,
        Map<String, Integer> ingredients,
        String dimensionId,
        int remainingBottles,
        String starterName
) {
    public static final Codec<BrewSession> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.LONG.fieldOf("start_time_epoch").forGetter(BrewSession::startTimeEpoch),
            Codec.unboundedMap(Codec.STRING, Codec.INT).fieldOf("ingredients").forGetter(BrewSession::ingredients),
            Codec.STRING.fieldOf("dimension_id").forGetter(BrewSession::dimensionId),
            Codec.INT.optionalFieldOf("remaining_bottles", 3).forGetter(BrewSession::remainingBottles),
            Codec.STRING.optionalFieldOf("starter_name", "").forGetter(BrewSession::starterName)
    ).apply(instance, (start, ing, dim, bottles, starter) ->
            new BrewSession(start, new LinkedHashMap<>(ing), dim, bottles, starter)));

    public int totalIngredientCount() {
        int sum = 0;
        for (int count : ingredients.values()) {
            sum += count;
        }
        return sum;
    }

    public BrewSession withAddedIngredient(String itemId) {
        Map<String, Integer> copy = new LinkedHashMap<>(ingredients);
        copy.merge(itemId, 1, Integer::sum);
        return new BrewSession(startTimeEpoch, copy, dimensionId, remainingBottles, starterName);
    }

    public BrewSession withBottleTaken() {
        return new BrewSession(startTimeEpoch, ingredients, dimensionId, Math.max(0, remainingBottles - 1), starterName);
    }
}
