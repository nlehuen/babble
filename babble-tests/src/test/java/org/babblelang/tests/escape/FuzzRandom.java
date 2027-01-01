package org.babblelang.tests.escape;

import java.util.List;
import java.util.SplittableRandom;

/**
 * Seeded source of choices for the {@code BIP032} random generators. Every case draws from its own
 * stream, derived from {@code (seed, layer, index)}, so one case reruns alone and the order in
 * which threads pick cases does not matter.
 */
final class FuzzRandom {
    private final SplittableRandom random;

    FuzzRandom(long seed) {
        this.random = new SplittableRandom(seed);
    }

    /**
     * The stream of case {@code index} of {@code layer} in the campaign started with {@code seed}.
     */
    static FuzzRandom forCase(long seed, String layer, long index) {
        long mixed = seed * 0x9E3779B97F4A7C15L + layer.hashCode();
        mixed = (mixed ^ (mixed >>> 32)) * 0xBF58476D1CE4E5B9L + index;
        mixed = (mixed ^ (mixed >>> 29)) * 0x94D049BB133111EBL;
        return new FuzzRandom(mixed ^ (mixed >>> 31));
    }

    /** A value in {@code [0, bound)}. */
    int below(int bound) {
        return random.nextInt(bound);
    }

    /** A value in {@code [low, high]}. */
    int between(int low, int high) {
        return random.nextInt(low, high + 1);
    }

    boolean chance(int percent) {
        return random.nextInt(100) < percent;
    }

    <T> T pick(List<T> choices) {
        return choices.get(random.nextInt(choices.size()));
    }

    @SafeVarargs
    final <T> T pick(T... choices) {
        return choices[random.nextInt(choices.length)];
    }
}
