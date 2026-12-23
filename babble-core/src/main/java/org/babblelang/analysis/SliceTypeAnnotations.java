package org.babblelang.analysis;

import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.Type;
import org.babblelang.parser.BabbleParser;

/**
 * Type annotation and capability rules for core borrowed {@code slice of T} ({@code BIP078-D2}).
 *
 * <p>A {@code slice of T} is always {@code borrowed} (never {@code unique}, never {@code shared},
 * and never stored in a class/record/object/static field or escaping collection element).
 */
final class SliceTypeAnnotations {
    private SliceTypeAnnotations() {}

    static boolean isSliceType(Type type) {
        return type != null && type != Type.ERROR && Type.withoutNull(type) instanceof Type.Slice;
    }

    /**
     * Validates capability modifiers and position constraints for {@code slice of T}, returning the
     * effective borrowed capability (or {@code null} when {@code resolvedData} is not a slice).
     */
    static Capability resolveSliceCapability(
            TypeAnnotations annotations,
            BabbleParser.CapPrefixContext prefix,
            Type resolvedData,
            Capability.Position pos,
            ParserRuleContext at) {
        if (!isSliceType(resolvedData)) {
            return null;
        }
        boolean mut = prefix != null && prefix.MUT() != null;
        if (prefix != null && (prefix.UNIQUE() != null || prefix.SHARED() != null)) {
            annotations.checker.warn(
                    "slice of T is always borrowed and cannot be unique or shared: "
                            + TypeAnnotations.sourceText(at),
                    prefix);
        }
        if (pos == Capability.Position.STORED) {
            annotations.checker.warn(
                    "slice of T is always borrowed and cannot be stored in a field or collection: "
                            + TypeAnnotations.sourceText(at),
                    at);
        }
        return mut ? Capability.MUT_BORROWED : Capability.CONST_BORROWED;
    }

    /** Rejects {@code slice of T} used inside a stored type argument (fields, collections). */
    static void checkStoredTypeArg(TypeAnnotations annotations, Type arg, ParserRuleContext at) {
        if (isSliceType(arg)) {
            annotations.checker.warn(
                    "slice of T is always borrowed and cannot be stored in a collection or array: "
                            + TypeAnnotations.sourceText(at),
                    at);
        }
    }
}
