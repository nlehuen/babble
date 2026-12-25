package org.babblelang.opt.hir;

import java.util.Objects;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;

/**
 * Unified CVRP abstract value lattice ({@link LatState}, {@link Lat}) and scalar conversion helpers
 * for {@link HirSccpPass} ({@code BIP047-I2}, {@code BIP091-D5}).
 */
final class SccpLattice {
    private SccpLattice() {}

    enum LatState {
        TOP,
        CONST,
        INT_RANGE,
        RANGE_VAL,
        BOTTOM
    }

    record Lat(
            LatState state,
            Object value,
            IntBounds bounds,
            HirRangeBounds rangeBounds,
            PrimitiveKind kind) {
        static final Lat TOP = new Lat(LatState.TOP, null, null, null, PrimitiveKind.NONE);
        static final Lat BOTTOM = new Lat(LatState.BOTTOM, null, null, null, PrimitiveKind.NONE);

        static Lat ofConst(Object value, PrimitiveKind kind) {
            PrimitiveKind k = kind != null ? kind : PrimitiveKind.NONE;
            IntBounds b = constToBounds(value, k);
            return new Lat(LatState.CONST, value, b, null, k);
        }

        static Lat ofBounds(IntBounds bounds, PrimitiveKind kind) {
            if (bounds == null) {
                return TOP;
            }
            if (!IntBounds.isDiscreteIntegral(kind)) {
                return BOTTOM;
            }
            if (bounds.isConstant()) {
                return ofConst(boxedScalar(bounds.min(), kind), kind);
            }
            if (bounds.isFull(kind)) {
                return BOTTOM;
            }
            return new Lat(LatState.INT_RANGE, null, bounds, null, kind);
        }

        static Lat ofRange(HirRangeBounds rb) {
            return rb == null
                    ? BOTTOM
                    : new Lat(LatState.RANGE_VAL, null, null, rb, PrimitiveKind.NONE);
        }

        boolean isConst() {
            return state == LatState.CONST;
        }

        boolean hasIntBounds() {
            return bounds != null;
        }

        IntBounds boundsFor(PrimitiveKind fallbackKind) {
            if (bounds != null) {
                return bounds;
            }
            return IntBounds.isDiscreteIntegral(fallbackKind) ? IntBounds.full(fallbackKind) : null;
        }

        static boolean sameConst(Lat a, Lat b) {
            if (a == b) return true;
            if (a == null || b == null || !a.isConst() || !b.isConst() || a.kind != b.kind) {
                return false;
            }
            if (a.value == b.value) return true;
            if (a.value == null || b.value == null) return false;
            if (a.value instanceof Double da && b.value instanceof Double db) {
                return Double.doubleToRawLongBits(da) == Double.doubleToRawLongBits(db);
            }
            if (a.value instanceof Float fa && b.value instanceof Float fb) {
                return Float.floatToRawIntBits(fa) == Float.floatToRawIntBits(fb);
            }
            return Objects.equals(a.value, b.value);
        }

        static boolean sameLat(Lat a, Lat b) {
            if (a == b) return true;
            if (a == null || b == null || a.state != b.state || a.kind != b.kind) {
                return false;
            }
            return switch (a.state) {
                case TOP, BOTTOM -> true;
                case CONST -> sameConst(a, b);
                case INT_RANGE -> Objects.equals(a.bounds, b.bounds);
                case RANGE_VAL -> Objects.equals(a.rangeBounds, b.rangeBounds);
            };
        }

        /** Sound join/meet of two value facts across control-flow branches. */
        static Lat meet(Lat a, Lat b) {
            if (a == null || b == null) return BOTTOM;
            if (a.state == LatState.TOP) return b;
            if (b.state == LatState.TOP) return a;
            if (a.isConst() && b.isConst() && sameConst(a, b)) {
                return a;
            }
            if (a.bounds != null
                    && b.bounds != null
                    && a.kind == b.kind
                    && IntBounds.isDiscreteIntegral(a.kind)) {
                return ofBounds(IntBounds.join(a.bounds, b.bounds), a.kind);
            }
            if (a.state == LatState.RANGE_VAL
                    && b.state == LatState.RANGE_VAL
                    && Objects.equals(a.rangeBounds, b.rangeBounds)) {
                return a;
            }
            return BOTTOM;
        }
    }

    static IntBounds constToBounds(Object value, PrimitiveKind kind) {
        if (!IntBounds.isDiscreteIntegral(kind) || value == null) {
            return null;
        }
        if (value instanceof Character ch) {
            return kind == PrimitiveKind.CHAR ? IntBounds.exact(ch.charValue()) : null;
        }
        if (kind == PrimitiveKind.CHAR) {
            return null;
        }
        if (value instanceof Double || value instanceof Float) {
            double dv = ((Number) value).doubleValue();
            if (!Double.isFinite(dv) || Math.rint(dv) != dv) {
                return null;
            }
            if (kind == PrimitiveKind.LONG) {
                if (dv < (double) Long.MIN_VALUE || dv >= 0x1p63) {
                    return null;
                }
                long lv = (long) dv;
                if ((double) lv != dv) {
                    return null;
                }
                return IntBounds.exact(lv);
            }
            IntBounds domain = IntBounds.full(kind);
            if (dv < domain.min() || dv > domain.max()) {
                return null;
            }
            return IntBounds.exact((long) dv);
        }
        if (value instanceof Number n) {
            long lv = n.longValue();
            IntBounds domain = IntBounds.full(kind);
            if (lv < domain.min() || lv > domain.max()) {
                return null;
            }
            return IntBounds.exact(lv);
        }
        return null;
    }

    static Object boxedScalar(long v, PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> Byte.valueOf((byte) v);
            case SHORT -> Short.valueOf((short) v);
            case CHAR -> Character.valueOf((char) v);
            case INT -> Integer.valueOf((int) v);
            case LONG -> Long.valueOf(v);
            default -> throw new IllegalArgumentException("Not discrete integral: " + kind);
        };
    }

    static Lat coerceResultLat(Lat raw, int innerWideningRank, ExprMeta meta) {
        if (raw == null) return Lat.BOTTOM;
        if (raw.isConst()) {
            Object val = raw.value();
            PrimitiveKind k = raw.kind();
            if (innerWideningRank >= 0) {
                HirExpr.Const w =
                        HirConstFolder.applyWidening(
                                val, k, meta.withWideningRank(innerWideningRank));
                if (w == null) return Lat.BOTTOM;
                val = w.value();
                k = w.meta().kind();
            }
            HirExpr.Const converted = HirConstFolder.convertConstToKind(val, k, meta.kind(), meta);
            return converted != null
                    ? Lat.ofConst(converted.value(), converted.meta().kind())
                    : Lat.BOTTOM;
        }
        if (raw.hasIntBounds()
                && innerWideningRank < 0
                && meta.wideningRank() < 0
                && IntBounds.isDiscreteIntegral(meta.kind())) {
            IntBounds conv = IntBounds.convert(raw.bounds(), raw.kind(), meta.kind());
            return Lat.ofBounds(conv, meta.kind());
        }
        return raw.state() == LatState.TOP ? Lat.TOP : Lat.BOTTOM;
    }
}
