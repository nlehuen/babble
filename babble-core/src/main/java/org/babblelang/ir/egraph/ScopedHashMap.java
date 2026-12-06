package org.babblelang.ir.egraph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Dominator-scoped hash map with {@code O(1)} {@link #enterScope()} and {@code O(delta)} {@link
 * #exitScope()} rollback via a flat undo trail ({@code BIP057-D1}).
 *
 * <p>Replaces deep-copying per-scope {@link HashMap}s across lexical control-flow constructs while
 * guaranteeing zero cross-branch leakage.
 */
public final class ScopedHashMap<K, V> {
    private static final Object ABSENT = new Object();

    private final Map<K, V> map = new HashMap<>();
    private final List<Object> trailKeys = new ArrayList<>();
    private final List<Object> trailPrev = new ArrayList<>();
    private int[] scopeMarks = new int[8];
    private int scopeDepth = 0;

    /** Pushes a new lexical scope marker in {@code O(1)} time. */
    public void enterScope() {
        if (scopeDepth == scopeMarks.length) {
            scopeMarks = Arrays.copyOf(scopeMarks, scopeMarks.length * 2);
        }
        scopeMarks[scopeDepth++] = trailKeys.size();
    }

    /** Restores every insertion, overwrite, and removal performed since the matching enter. */
    @SuppressWarnings("unchecked")
    public void exitScope() {
        if (scopeDepth == 0) {
            throw new IllegalStateException("ScopedHashMap.exitScope without matching enterScope");
        }
        int mark = scopeMarks[--scopeDepth];
        for (int i = trailKeys.size() - 1; i >= mark; i--) {
            K key = (K) trailKeys.remove(i);
            Object prev = trailPrev.remove(i);
            if (prev == ABSENT) {
                map.remove(key);
            } else {
                map.put(key, (V) prev);
            }
        }
    }

    public int scopeDepth() {
        return scopeDepth;
    }

    public V get(K key) {
        return map.get(key);
    }

    public V getOrDefault(K key, V defaultValue) {
        return map.getOrDefault(key, defaultValue);
    }

    public boolean containsKey(K key) {
        return map.containsKey(key);
    }

    public int size() {
        return map.size();
    }

    /** Associates {@code key} with {@code value}, recording an undo entry when inside a scope. */
    public V put(K key, V value) {
        boolean hadKey = map.containsKey(key);
        V prev = map.put(key, value);
        if (scopeDepth > 0) {
            trailKeys.add(key);
            trailPrev.add(hadKey ? prev : ABSENT);
        }
        return prev;
    }

    /** Inserts {@code value} only if {@code key} is absent. */
    public V putIfAbsent(K key, V value) {
        if (map.containsKey(key)) {
            return map.get(key);
        }
        map.put(key, value);
        if (scopeDepth > 0) {
            trailKeys.add(key);
            trailPrev.add(ABSENT);
        }
        return null;
    }

    /** Removes {@code key} if present, recording an undo entry when inside a scope. */
    public V remove(K key) {
        if (!map.containsKey(key)) {
            return null;
        }
        V prev = map.remove(key);
        if (scopeDepth > 0) {
            trailKeys.add(key);
            trailPrev.add(prev);
        }
        return prev;
    }

    /** Removes all entries whose values satisfy {@code filter}, preserving scope rollback. */
    public void removeValuesIf(Predicate<V> filter) {
        List<K> toRemove = null;
        for (Map.Entry<K, V> e : map.entrySet()) {
            if (filter.test(e.getValue())) {
                if (toRemove == null) {
                    toRemove = new ArrayList<>();
                }
                toRemove.add(e.getKey());
            }
        }
        if (toRemove != null) {
            for (K key : toRemove) {
                remove(key);
            }
        }
    }

    /** Returns a snapshot of current keys (useful for barrier iteration without CME). */
    public List<K> keysSnapshot() {
        return new ArrayList<>(map.keySet());
    }

    /** Returns a snapshot of current values. */
    public List<V> valuesSnapshot() {
        return new ArrayList<>(map.values());
    }
}
