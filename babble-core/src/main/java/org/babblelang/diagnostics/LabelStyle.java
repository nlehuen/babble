package org.babblelang.diagnostics;

/** Visual caret emphasis for a {@link LabeledSpan} ({@code BIP062-D11}). */
public enum LabelStyle {
    /** Primary error/warning site rendered with {@code ^} carets. */
    PRIMARY,
    /** Secondary provenance/context site rendered with {@code -} underlines. */
    SECONDARY
}
