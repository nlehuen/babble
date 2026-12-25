package org.babblelang.ir.hir;

/**
 * Zero-allocation typed matchers and cast accessors for unified {@link HirExpr} payload nodes
 * ({@link HirExpr.Intrinsic}, {@link HirExpr.Coerce}, {@link HirExpr.Annotation}, {@link
 * HirExpr.Call}, {@link HirExpr.FieldGet}) ({@code BIP091-D1}).
 *
 * <p>Centralizes two-stage {@code expr instanceof Outer && outer.op() instanceof Inner} checks so
 * optimizer passes and backends stay concise without duplicating nested {@code instanceof} branches
 * at every call site.
 */
public final class HirMatchers {
    private HirMatchers() {}

    // ------------------------------------------------------------------ Intrinsics

    public static HirExpr.Intrinsic asArrayOp(HirExpr expr) {
        return expr instanceof HirExpr.Intrinsic in && in.op() instanceof HirIntrinsic.ArrayOp
                ? in
                : null;
    }

    public static HirIntrinsic.ArrayOp arrayOp(HirExpr.Intrinsic in) {
        return (HirIntrinsic.ArrayOp) in.op();
    }

    public static HirExpr.Intrinsic asArrayCreate(HirExpr expr) {
        return expr instanceof HirExpr.Intrinsic in && in.op() instanceof HirIntrinsic.ArrayCreate
                ? in
                : null;
    }

    public static HirIntrinsic.ArrayCreate arrayCreate(HirExpr.Intrinsic in) {
        return (HirIntrinsic.ArrayCreate) in.op();
    }

    public static HirExpr.Intrinsic asTensorOp(HirExpr expr) {
        return expr instanceof HirExpr.Intrinsic in && in.op() instanceof HirIntrinsic.TensorOp
                ? in
                : null;
    }

    public static HirIntrinsic.TensorOp tensorOp(HirExpr.Intrinsic in) {
        return (HirIntrinsic.TensorOp) in.op();
    }

    public static HirExpr.Intrinsic asRange(HirExpr expr) {
        return expr instanceof HirExpr.Intrinsic in && in.op() instanceof HirIntrinsic.Range
                ? in
                : null;
    }

    public static HirIntrinsic.Range range(HirExpr.Intrinsic in) {
        return (HirIntrinsic.Range) in.op();
    }

    // ------------------------------------------------------------------ Coercions

    public static HirExpr.Coerce asProvenConvert(HirExpr expr) {
        return expr instanceof HirExpr.Coerce c && c.op() instanceof CoerceOp.ProvenConvert
                ? c
                : null;
    }

    public static CoerceOp.ProvenConvert provenConvert(HirExpr.Coerce c) {
        return (CoerceOp.ProvenConvert) c.op();
    }

    public static HirExpr.Coerce asConvert(HirExpr expr) {
        return expr instanceof HirExpr.Coerce c && c.op() instanceof CoerceOp.Convert ? c : null;
    }

    public static CoerceOp.Convert convert(HirExpr.Coerce c) {
        return (CoerceOp.Convert) c.op();
    }

    public static boolean isProvenConvertOrWiden(HirExpr.Coerce c) {
        return c.op() instanceof CoerceOp.ProvenConvert || c.op() instanceof CoerceOp.Widen;
    }

    public static boolean isSpreadAdapt(HirExpr expr) {
        return expr instanceof HirExpr.Coerce c && c.op() instanceof CoerceOp.SpreadAdapt;
    }

    // ------------------------------------------------------------------ Annotations

    public static HirExpr.Annotation asNarrow(HirExpr expr) {
        return expr instanceof HirExpr.Annotation a && a.op() instanceof AnnotationOp.Narrow
                ? a
                : null;
    }

    public static AnnotationOp.Narrow narrow(HirExpr.Annotation a) {
        return (AnnotationOp.Narrow) a.op();
    }

    public static boolean isMove(HirExpr expr) {
        return expr instanceof HirExpr.Annotation a && a.op() instanceof AnnotationOp.Move;
    }

    public static boolean isTypeApply(HirExpr expr) {
        return expr instanceof HirExpr.Annotation a && a.op() instanceof AnnotationOp.TypeApply;
    }

    /** Matches {@code Narrow}, {@code Move}, or {@code Freeze} (all non-{@code TypeApply}). */
    public static HirExpr.Annotation asValueAnnotation(HirExpr expr) {
        return expr instanceof HirExpr.Annotation a && !(a.op() instanceof AnnotationOp.TypeApply)
                ? a
                : null;
    }

    // ------------------------------------------------------------------ Calls

    public static HirExpr.Call asDirectBabble(HirExpr expr) {
        return expr instanceof HirExpr.Call c && c.target() instanceof HirCallTarget.DirectBabble
                ? c
                : null;
    }

    public static HirCallTarget.DirectBabble directBabble(HirExpr.Call c) {
        return (HirCallTarget.DirectBabble) c.target();
    }

    public static HirExpr.Call asJavaMethod(HirExpr expr) {
        return expr instanceof HirExpr.Call c && c.target() instanceof HirCallTarget.JavaMethod
                ? c
                : null;
    }

    public static HirCallTarget.JavaMethod javaMethod(HirExpr.Call c) {
        return (HirCallTarget.JavaMethod) c.target();
    }

    public static HirExpr.Call asCoreMethod(HirExpr expr) {
        return expr instanceof HirExpr.Call c && c.target() instanceof HirCallTarget.CoreMethod
                ? c
                : null;
    }

    public static HirCallTarget.CoreMethod coreMethod(HirExpr.Call c) {
        return (HirCallTarget.CoreMethod) c.target();
    }

    public static HirExpr.Call asCoreCollection(HirExpr expr) {
        return expr instanceof HirExpr.Call c && c.target() instanceof HirCallTarget.CoreCollection
                ? c
                : null;
    }

    public static HirCallTarget.CoreCollection coreCollection(HirExpr.Call c) {
        return (HirCallTarget.CoreCollection) c.target();
    }

    public static HirExpr.Call asDynamicCall(HirExpr expr) {
        return expr instanceof HirExpr.Call c && c.target() instanceof HirCallTarget.Dynamic
                ? c
                : null;
    }

    public static boolean isInterfaceCall(HirExpr expr) {
        return expr instanceof HirExpr.Call c && c.target() instanceof HirCallTarget.Interface;
    }

    /** Whether {@code c} is a statically resolved call target eligible for SCCP bounds stamping. */
    public static boolean isBoundsAttachableCall(HirExpr.Call c) {
        return switch (c.target()) {
            case HirCallTarget.JavaMethod ignored -> true;
            case HirCallTarget.CoreMethod ignored -> true;
            case HirCallTarget.DirectBabble ignored -> true;
            case HirCallTarget.DirectStaticMethod ignored -> true;
            case HirCallTarget.DirectThisMethod ignored -> true;
            default -> false;
        };
    }

    // ------------------------------------------------------------------ Field reads

    public static HirExpr.FieldGet asThisFieldGet(HirExpr expr) {
        return expr instanceof HirExpr.FieldGet fg
                        && fg.target() instanceof HirFieldTarget.ThisField
                ? fg
                : null;
    }

    public static HirFieldTarget.ThisField thisField(HirExpr.FieldGet fg) {
        return (HirFieldTarget.ThisField) fg.target();
    }
}
