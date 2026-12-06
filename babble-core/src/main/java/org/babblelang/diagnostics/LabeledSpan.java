package org.babblelang.diagnostics;

import java.util.Objects;
import org.babblelang.common.SourceSpan;

/** A source span paired with an inline caret/underline label and emphasis style. */
public record LabeledSpan(SourceSpan span, String label, LabelStyle style) {
    public LabeledSpan {
        span = span != null ? span : SourceSpan.UNKNOWN;
        label = label != null ? label : "";
        Objects.requireNonNull(style, "style");
    }

    public static LabeledSpan primary(SourceSpan span, String label) {
        return new LabeledSpan(span, label, LabelStyle.PRIMARY);
    }

    public static LabeledSpan primary(SourceSpan span) {
        return new LabeledSpan(span, "", LabelStyle.PRIMARY);
    }

    public static LabeledSpan secondary(SourceSpan span, String label) {
        return new LabeledSpan(span, label, LabelStyle.SECONDARY);
    }
}
