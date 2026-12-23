package com.tavernbrew.alcohol;

import java.util.Random;
import java.util.Set;

/**
 * Deterministic-capable chat slurring for intoxicated players (RU + EN).
 */
public final class ChatSlurEngine {
    private static final Set<Character> VOWELS = Set.of(
            'а', 'е', 'ё', 'и', 'о', 'у', 'ы', 'э', 'ю', 'я',
            'А', 'Е', 'Ё', 'И', 'О', 'У', 'Ы', 'Э', 'Ю', 'Я',
            'a', 'e', 'i', 'o', 'u',
            'A', 'E', 'I', 'O', 'U'
    );

    private ChatSlurEngine() {
    }

    public static String slur(String input, double bac, int drunkThreshold, Random random) {
        if (input == null || input.isBlank() || bac < drunkThreshold) {
            return input;
        }

        double intensity = Math.clamp((bac - drunkThreshold) / Math.max(1.0, 100.0 - drunkThreshold), 0.15, 1.0);
        String[] words = input.split(" ", -1);
        StringBuilder out = new StringBuilder(input.length() + 16);

        for (int w = 0; w < words.length; w++) {
            if (w > 0) {
                out.append(' ');
            }
            String word = words[w];
            if (word.isEmpty()) {
                continue;
            }

            // Skip URLs or mentions
            if (word.startsWith("http://") || word.startsWith("https://") || word.startsWith("@")) {
                out.append(word);
                continue;
            }

            StringBuilder mutated = new StringBuilder(word.length() + 4);
            char[] chars = word.toCharArray();

            // Occasional adjacent character swap (typo) on longer words
            if (chars.length >= 4 && random.nextDouble() < intensity * 0.28) {
                int idx = 1 + random.nextInt(chars.length - 2);
                char tmp = chars[idx];
                chars[idx] = chars[idx + 1];
                chars[idx + 1] = tmp;
            }

            for (char c : chars) {
                mutated.append(c);
                if (VOWELS.contains(c) && random.nextDouble() < intensity * 0.35) {
                    int repeats = 1 + (intensity > 0.65 && random.nextBoolean() ? 1 : 0);
                    char lower = Character.toLowerCase(c);
                    for (int r = 0; r < repeats; r++) {
                        mutated.append(lower);
                    }
                }
            }

            out.append(mutated);

            // Occasional hiccup insertion between words
            if (w < words.length - 1 && random.nextDouble() < intensity * 0.16) {
                out.append(" *ик*");
            }
        }

        if (intensity >= 0.55 && random.nextDouble() < intensity * 0.35) {
            out.append(" *ик*");
        }

        return out.toString();
    }
}
