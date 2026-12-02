package org.babblelang.analysis.typed;

/**
 * Stable, ANTLR-free identity of a lexical, parameter, field, global, or implicit binding within a
 * {@link TypedProgramTree}.
 */
public record BindingId(int id, String name, BindingKind kind) {
    public enum BindingKind {
        LOCAL_DEF,
        LOCAL_VAR,
        PARAM,
        GLOBAL_DEF,
        GLOBAL_VAR,
        FIELD,
        STATIC_FIELD,
        FOR_VAR,
        CATCH_VAR,
        PATTERN_VAR,
        THIS,
        RECURSE,
        IMPORTED,
        IMPLICIT
    }
}
