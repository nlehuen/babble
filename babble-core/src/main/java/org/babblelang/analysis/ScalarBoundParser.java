package org.babblelang.analysis;

import java.util.List;
import java.util.function.BiConsumer;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.parser.NumericLiterals;
import org.babblelang.parser.StringLiterals;

/**
 * Parses and validates Layer 2 {@code scalarBounds} AST clauses ({@code int(> 0, != 5)}, {@code
 * char('a'..'z')}, {@code int(!= 0..100)}) into canonical {@link IntBounds} and {@link Type}
 * instances ({@code BIP047-D9}, {@code BIP047-D10}, {@code BIP015-I4}).
 */
final class ScalarBoundParser {

    private ScalarBoundParser() {}

    /**
     * Resolves {@code base} combined with {@code boundsCtx} into a normalized {@link Type} ({@link
     * BoundedScalarType}, {@code base} if the constraints cover the full domain, or {@link
     * Type#ERROR} on diagnostic failure).
     */
    static Type parseType(
            Type base,
            AstType.ScalarBounds boundsCtx,
            AstNode wholeTypeCtx,
            BiConsumer<String, AstNode> errorSink) {
        if (boundsCtx == null) {
            return base;
        }
        PrimitiveKind kind =
                base instanceof Type.Simple ? PrimitiveKind.of(base) : PrimitiveKind.NONE;
        if (!IntBounds.isDiscreteIntegral(kind)) {
            errorSink.accept(
                    "Scalar bounds require a discrete scalar type (byte, short, char, int, long), got "
                            + base,
                    wholeTypeCtx);
            return Type.ERROR;
        }
        IntBounds parsed = parseBounds(kind, boundsCtx, wholeTypeCtx, errorSink);
        if (parsed == null) {
            return Type.ERROR;
        }
        return Type.bounded((Type.Simple) base, parsed);
    }

    /**
     * Parses {@code boundsCtx} for {@code kind} into a non-empty {@link IntBounds} clamped to
     * {@code [minValue(kind), maxValue(kind)]}, or returns {@code null} after reporting an {@code
     * E0239} diagnostic to {@code errorSink}.
     */
    static IntBounds parseBounds(
            PrimitiveKind kind,
            AstType.ScalarBounds boundsCtx,
            AstNode wholeTypeCtx,
            BiConsumer<String, AstNode> errorSink) {
        if (!IntBounds.isDiscreteIntegral(kind)) {
            errorSink.accept(
                    "Scalar bounds require a discrete scalar type (byte, short, char, int, long)",
                    wholeTypeCtx);
            return null;
        }
        IntBounds current = IntBounds.full(kind);
        for (AstType.ScalarConstraint c : boundsCtx.constraints()) {
            IntBounds clause = evalConstraint(kind, c, errorSink);
            if (clause == null) {
                return null;
            }
            current = IntBounds.meet(current, clause);
        }
        if (current == null) {
            errorSink.accept(
                    "Empty scalar bound: " + TypeAnnotations.sourceText(wholeTypeCtx),
                    wholeTypeCtx);
            return null;
        }
        return current;
    }

    private static IntBounds evalConstraint(
            PrimitiveKind kind, AstType.ScalarConstraint c, BiConsumer<String, AstNode> errorSink) {
        long kMin = IntBounds.minValue(kind);
        long kMax = IntBounds.maxValue(kind);
        return switch (c) {
            case AstType.ScalarConstraint.Neq n -> {
                Long lo = evalLiteral(kind, n.lo(), false, errorSink);
                if (lo == null) {
                    yield null;
                }
                if (n.hi() == null) {
                    IntBounds res = IntBounds.full(kind).excluding(lo);
                    if (res == null) {
                        errorSink.accept("Empty scalar bound: " + TypeAnnotations.sourceText(n), n);
                    }
                    yield res;
                }
                boolean inclusive = Boolean.TRUE.equals(n.inclusive());
                Long hi = evalLiteral(kind, n.hi(), !inclusive, errorSink);
                if (hi == null) {
                    yield null;
                }
                if (inclusive ? lo > hi : lo >= hi) {
                    errorSink.accept(
                            "Invalid scalar bound: empty excluded range "
                                    + TypeAnnotations.sourceText(n),
                            n);
                    yield null;
                }
                long effHi = inclusive ? hi : hi - 1L;
                IntBounds res = IntBounds.full(kind).excludingRange(lo, effHi);
                if (res == null) {
                    errorSink.accept("Empty scalar bound: " + TypeAnnotations.sourceText(n), n);
                }
                yield res;
            }
            case AstType.ScalarConstraint.Rel r -> {
                Long bound = evalLiteral(kind, r.bound(), false, errorSink);
                if (bound == null) {
                    yield null;
                }
                IntBounds res =
                        switch (r.op()) {
                            case LT -> bound <= kMin ? null : IntBounds.of(kMin, bound - 1L);
                            case LTE -> IntBounds.of(kMin, bound);
                            case GT -> bound >= kMax ? null : IntBounds.of(bound + 1L, kMax);
                            case GTE -> IntBounds.of(bound, kMax);
                            case EQ -> IntBounds.exact(bound);
                            case NEQ -> IntBounds.full(kind).excluding(bound);
                        };
                if (res == null) {
                    errorSink.accept("Empty scalar bound: " + TypeAnnotations.sourceText(r), r);
                }
                yield res;
            }
            case AstType.ScalarConstraint.Range r -> {
                Long lo = evalLiteral(kind, r.lo(), false, errorSink);
                Long hi = evalLiteral(kind, r.hi(), !r.inclusive(), errorSink);
                if (lo == null || hi == null) {
                    yield null;
                }
                if (r.inclusive() ? lo > hi : lo >= hi) {
                    errorSink.accept("Empty scalar bound: " + TypeAnnotations.sourceText(r), r);
                    yield null;
                }
                yield IntBounds.of(lo, r.inclusive() ? hi : hi - 1L);
            }
        };
    }

    private static Long evalLiteral(
            PrimitiveKind kind,
            AstType.ConstScalarLit lit,
            boolean allowExclPlusOne,
            BiConsumer<String, AstNode> errorSink) {
        String raw = TypeAnnotations.sourceText(lit);
        if (lit.isChar()) {
            if (kind != PrimitiveKind.CHAR) {
                errorSink.accept(
                        "Invalid scalar bound: character literal "
                                + raw
                                + " is not valid for "
                                + IntBounds.surfaceKindName(kind),
                        lit);
                return null;
            }
            char ch = StringLiterals.decodeChar(lit.rawText());
            return (long) ch;
        }
        if (kind == PrimitiveKind.CHAR) {
            errorSink.accept(
                    "Invalid scalar bound: char bound requires a character literal, got " + raw,
                    lit);
            return null;
        }
        boolean neg = lit.negated();
        if (lit.isLong()) {
            if (kind != PrimitiveKind.LONG) {
                errorSink.accept(
                        "Invalid scalar bound: long literal "
                                + raw
                                + " is not valid for "
                                + IntBounds.surfaceKindName(kind),
                        lit);
                return null;
            }
            try {
                return NumericLiterals.parseLong(lit.rawText(), neg);
            } catch (NumberFormatException e) {
                errorSink.accept("Invalid scalar bound: literal " + raw + " overflows long", lit);
                return null;
            }
        }
        String digits = lit.rawText();
        long kMin = IntBounds.minValue(kind);
        long kMax = IntBounds.maxValue(kind);
        long value;
        if (NumericLiterals.isNonDecimal(digits)) {
            try {
                if (!neg) {
                    long unsignedMag = NumericLiterals.parseUnsignedIntMagnitude(digits);
                    if (isExclusiveUpperPlusOne(kind, unsignedMag, allowExclPlusOne)) {
                        return unsignedMag;
                    }
                }
                value =
                        switch (kind) {
                            case BYTE -> NumericLiterals.parseByte(digits, neg);
                            case SHORT -> NumericLiterals.parseShort(digits, neg);
                            case INT, LONG -> NumericLiterals.parseInt(digits, neg);
                            default -> throw new NumberFormatException();
                        };
            } catch (NumberFormatException e) {
                errorSink.accept(
                        "Invalid scalar bound: literal "
                                + raw
                                + " is out of range for "
                                + IntBounds.surfaceKindName(kind)
                                + " ("
                                + kMin
                                + ".."
                                + kMax
                                + ")",
                        lit);
                return null;
            }
        } else {
            try {
                value = NumericLiterals.parseLong(digits, neg);
            } catch (NumberFormatException e) {
                errorSink.accept(
                        "Invalid scalar bound: literal "
                                + raw
                                + " overflows "
                                + IntBounds.surfaceKindName(kind),
                        lit);
                return null;
            }
        }
        // The exclusive upper bound of `..<` may be one past the base maximum: byte(0..<128),
        // short(0..<32768), int(0..<2147483648).
        if (value < kMin || value > kMax) {
            if (isExclusiveUpperPlusOne(kind, value, allowExclPlusOne)) {
                return value;
            }
            errorSink.accept(
                    "Invalid scalar bound: literal "
                            + raw
                            + " is out of range for "
                            + IntBounds.surfaceKindName(kind)
                            + " ("
                            + kMin
                            + ".."
                            + kMax
                            + ")",
                    lit);
            return null;
        }
        return value;
    }

    private static boolean isExclusiveUpperPlusOne(
            PrimitiveKind kind, long value, boolean allowExclPlusOne) {
        return allowExclPlusOne
                && kind != PrimitiveKind.LONG
                && value == IntBounds.maxValue(kind) + 1L;
    }

    /** Human-readable surface text of an AST node for diagnostics (preserves canonical spacing). */
    static String formatSourceText(AstNode node) {
        if (node == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        appendSourceText(node, sb);
        return sb.toString();
    }

    private static void appendSourceText(AstNode node, StringBuilder sb) {
        switch (node) {
            case AstType.CapPrefix cp -> {
                if (cp.mutability() != null) {
                    sb.append(cp.mutability().text());
                    if (cp.sharing() != null) {
                        sb.append(' ');
                    }
                }
                if (cp.sharing() != null) {
                    sb.append(cp.sharing().text());
                }
            }
            case AstType.Qualified q -> {
                appendSourceText(q.cap(), sb);
                sb.append(' ');
                appendSourceText(q.inner(), sb);
            }
            case AstType.Union u -> appendJoined(u.members(), " | ", sb);
            case AstType.Intersection inter -> appendJoined(inter.members(), " & ", sb);
            case AstType.Paren p -> {
                sb.append('(');
                appendSourceText(p.inner(), sb);
                sb.append(')');
                appendNullMod(p.nullMod(), sb);
            }
            case AstType.Simple s -> {
                sb.append(s.name());
                if (s.bounds() != null) {
                    sb.append('(');
                    appendJoined(s.bounds().constraints(), ", ", sb);
                    sb.append(')');
                }
                appendNullMod(s.nullMod(), sb);
                if (s.typeArgs() != null) {
                    sb.append(" of ");
                    appendSourceText(s.typeArgs(), sb);
                }
            }
            case AstType.Null ignored -> sb.append("null");
            case AstType.TypeArgs ta -> {
                if (ta.parenthesized()) {
                    sb.append('(');
                    appendJoined(ta.args(), ", ", sb);
                    sb.append(')');
                } else if (!ta.args().isEmpty()) {
                    appendSourceText(ta.args().getFirst(), sb);
                }
            }
            case AstType.TypeArg.LabeledDim ld -> {
                sb.append(ld.label()).append(": ");
                appendSourceText(ld.dim(), sb);
            }
            case AstType.TypeArg.NamedDimRefinement nd -> {
                sb.append(nd.name()).append(" = ");
                appendSourceText(nd.dim(), sb);
            }
            case AstType.TypeArg.DimExprArg de -> appendSourceText(de.dim(), sb);
            case AstType.TypeArg.TypeOrDimRef td -> {
                appendSourceText(td.type(), sb);
                if (td.pack()) {
                    sb.append("...");
                }
            }
            case AstType.ScalarConstraint.Neq n -> {
                sb.append("!= ");
                appendSourceText(n.lo(), sb);
                if (n.hi() != null) {
                    sb.append(Boolean.TRUE.equals(n.inclusive()) ? ".." : "..<");
                    appendSourceText(n.hi(), sb);
                }
            }
            case AstType.ScalarConstraint.Rel r -> {
                sb.append(r.op().symbol()).append(' ');
                appendSourceText(r.bound(), sb);
            }
            case AstType.ScalarConstraint.Range r -> {
                appendSourceText(r.lo(), sb);
                sb.append(r.inclusive() ? ".." : "..<");
                appendSourceText(r.hi(), sb);
            }
            case AstType.ConstScalarLit lit -> {
                if (lit.negated()) {
                    sb.append('-');
                }
                sb.append(lit.rawText());
            }
            case AstType.DimExpr.IntConst ic -> sb.append(ic.rawText());
            case AstType.DimExpr.Path p -> sb.append(String.join(".", p.segments()));
            case AstType.DimExpr.Binary b -> {
                appendSourceText(b.left(), sb);
                sb.append(' ').append(b.op().symbol()).append(' ');
                appendSourceText(b.right(), sb);
            }
            case AstType.DimExpr.Paren p -> {
                sb.append('(');
                appendSourceText(p.inner(), sb);
                sb.append(')');
            }
            case AstExpr.Range r -> {
                appendSourceText(r.left(), sb);
                sb.append(r.inclusive() ? ".." : "..<");
                appendSourceText(r.right(), sb);
            }
            default -> sb.append(AstText.compact(node));
        }
    }

    private static void appendJoined(List<? extends AstNode> nodes, String sep, StringBuilder sb) {
        for (int i = 0; i < nodes.size(); i++) {
            if (i > 0) {
                sb.append(sep);
            }
            appendSourceText(nodes.get(i), sb);
        }
    }

    private static void appendNullMod(AstType.NullMod mod, StringBuilder sb) {
        if (mod == AstType.NullMod.NULLABLE) {
            sb.append('?');
        } else if (mod == AstType.NullMod.NONNULL) {
            sb.append('!');
        }
    }
}
