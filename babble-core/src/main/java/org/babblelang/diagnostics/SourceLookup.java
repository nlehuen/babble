package org.babblelang.diagnostics;

import java.util.Map;
import java.util.Optional;

/**
 * Callback resolving a logical {@code sourceName} to its full UTF-8 source text for rich
 * source-excerpt rendering ({@code BIP062-D11}).
 */
@FunctionalInterface
public interface SourceLookup {
    SourceLookup EMPTY = sourceName -> Optional.empty();

    Optional<String> sourceText(String sourceName);

    /** Returns a lookup backed by an immutable snapshot of {@code sources}. */
    static SourceLookup ofMap(Map<String, String> sources) {
        if (sources == null || sources.isEmpty()) {
            return EMPTY;
        }
        Map<String, String> copy = Map.copyOf(sources);
        return name -> name == null ? Optional.empty() : Optional.ofNullable(copy.get(name));
    }

    /** Returns a lookup serving a single {@code sourceName -> text} entry. */
    static SourceLookup single(String sourceName, String text) {
        if (sourceName == null || text == null) {
            return EMPTY;
        }
        return name -> sourceName.equals(name) ? Optional.of(text) : Optional.empty();
    }

    /** Chains {@code this} lookup with a {@code fallback} when {@code this} returns empty. */
    default SourceLookup orElse(SourceLookup fallback) {
        if (fallback == null || fallback == EMPTY) {
            return this;
        }
        if (this == EMPTY) {
            return fallback;
        }
        SourceLookup primary = this;
        return name -> {
            Optional<String> found = primary.sourceText(name);
            return found.isPresent() ? found : fallback.sourceText(name);
        };
    }
}
