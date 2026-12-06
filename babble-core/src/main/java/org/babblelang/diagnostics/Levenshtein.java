package org.babblelang.diagnostics;

import java.util.Collection;
import java.util.Locale;
import java.util.Optional;

/** Bounded Levenshtein edit-distance identifier suggester ({@code BIP062-D13}). */
public final class Levenshtein {
    public static final int DEFAULT_MAX_DISTANCE = 2;

    private Levenshtein() {}

    /**
     * Computes the Levenshtein edit distance between {@code a} and {@code b}, returning {@code
     * maxDist + 1} early whenever the distance provably exceeds {@code maxDist}.
     */
    public static int distance(String a, String b, int maxDist) {
        if (a == null || b == null || maxDist < 0) {
            return maxDist + 1;
        }
        int lenA = a.length();
        int lenB = b.length();
        if (Math.abs(lenA - lenB) > maxDist) {
            return maxDist + 1;
        }
        if (lenA == 0) {
            return lenB;
        }
        if (lenB == 0) {
            return lenA;
        }
        int[] prev = new int[lenB + 1];
        int[] curr = new int[lenB + 1];
        for (int j = 0; j <= lenB; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= lenA; i++) {
            curr[0] = i;
            int rowMin = curr[0];
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= lenB; j++) {
                int cost = ca == b.charAt(j - 1) ? 0 : 1;
                int val = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
                curr[j] = val;
                if (val < rowMin) {
                    rowMin = val;
                }
            }
            if (rowMin > maxDist) {
                return maxDist + 1;
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[lenB];
    }

    /**
     * Returns the closest candidate within edit distance {@value #DEFAULT_MAX_DISTANCE} of {@code
     * target} (requiring {@code distance < max(target.length(), candidate.length())} for 1–2-char
     * names to avoid noisy unrelated suggestions), deterministically breaking ties alphabetically.
     */
    public static Optional<String> suggest(String target, Collection<String> candidates) {
        if (target == null || target.isEmpty() || candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }
        int effectiveMax = target.length() <= 2 ? 1 : DEFAULT_MAX_DISTANCE;
        String lowerTarget = target.toLowerCase(Locale.ROOT);
        String best = null;
        int bestDist = effectiveMax + 1;
        boolean bestCaseOnly = false;
        for (String candidate : candidates) {
            if (candidate == null || candidate.isEmpty() || candidate.equals(target)) {
                continue;
            }
            if (candidate.startsWith("$")) {
                continue;
            }
            String lowerCand = candidate.toLowerCase(Locale.ROOT);
            boolean caseOnly = lowerCand.equals(lowerTarget);
            int d = caseOnly ? 1 : distance(lowerTarget, lowerCand, effectiveMax);
            if (d > effectiveMax) {
                continue;
            }
            if (d >= Math.max(target.length(), candidate.length())) {
                continue;
            }
            if (best == null
                    || (caseOnly && !bestCaseOnly)
                    || (caseOnly == bestCaseOnly
                            && (d < bestDist
                                    || (d == bestDist && candidate.compareTo(best) < 0)))) {
                best = candidate;
                bestDist = d;
                bestCaseOnly = caseOnly;
            }
        }
        return Optional.ofNullable(best);
    }
}
