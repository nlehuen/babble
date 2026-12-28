package org.babblelang.backend.wasm;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.runtime.wasm.WasmArrayOpsGen;
import org.babblelang.runtime.wasm.WasmCollectionOpsGen;
import org.babblelang.runtime.wasm.WasmRangeOpsGen;
import org.babblelang.runtime.wasm.WasmRuntimeGen;
import org.babblelang.runtime.wasm.WasmStringOpsGen;

/**
 * Coordinates portable core/Java method &amp; constant emission ({@code string}, {@code range},
 * {@code exception}, {@code iterator}, {@code Appendable}, {@code Object}, {@code java.lang.Math})
 * and delegates {@code for} loops / ranges to {@link WasmLoopEmitter} and core collections to
 * {@link WasmCollectionEmitter} ({@code BIP025-I3}, {@code BIP025-D4}, {@code BIP025-D6}, {@code
 * BIP025-D12}).
 */
public final class WasmCoreEmitter {
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmArrayOpsGen arrays;
    private final WasmStringOpsGen strings;
    private final WasmCollectionOpsGen cols;
    private final WasmRangeOpsGen ranges;
    private final WasmFuncEmitter fe;
    private final WasmLoopEmitter loops;
    private final WasmCollectionEmitter collections;

    public WasmCoreEmitter(WasmProgramLinker linker, WasmFuncEmitter fe) {
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.arrays = linker.arrays();
        this.strings = linker.strings();
        this.cols = linker.collections();
        this.ranges = linker.ranges();
        this.fe = fe;
        this.loops = new WasmLoopEmitter(linker, fe);
        this.collections = new WasmCollectionEmitter(linker, fe, this);
    }

    public WasmLoopEmitter loops() {
        return loops;
    }

    public WasmCollectionEmitter collections() {
        return collections;
    }

    // ---------------------------------------------------------------- Delegation entry points

    public void emitRange(HirExpr.Intrinsic in, HirIntrinsic.Range r) {
        loops.emitRange(in, r);
    }

    public void emitFor(HirExpr.For f, boolean discard) {
        loops.emitFor(f, discard);
    }

    public void emitCoreCollectionCall(HirExpr.Call call, HirCallTarget.CoreCollection cc) {
        collections.emitCoreCollectionCall(call, cc);
    }

    public void emitCollectionFactoryCall(
            String kind, String method, List<HirCallArg> args, int line) {
        collections.emitCollectionFactoryCall(kind, method, args, line);
    }

    public void emitCoreCollectionRef(HirExpr.CoreCollectionRef ref) {
        collections.emitCoreCollectionRef(ref);
    }

    // ---------------------------------------------------------------- Portable JavaFieldGet
    // (Math/primitive constants)

    public void emitJavaFieldGet(HirExpr.FieldGet fg, HirFieldTarget.JavaField jf) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        String owner = jf.target().field().getDeclaringClass().getName();
        String name = jf.target().field().getName();
        PrimitiveKind emitted = emitPortableJavaConstant(c, owner, name);
        if (emitted != null) {
            ctx.stackKind = emitted;
            return;
        }
        rt.emitStringLit(c, "Not supported on target wasm: " + owner + "." + name);
        c.i32Const(fg.meta().line()).call(rt.fnThrowMsg).unreachable();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private static PrimitiveKind emitPortableJavaConstant(
            WasmCodeBuilder c, String owner, String name) {
        switch (owner) {
            case "java.lang.Math" -> {
                if ("PI".equals(name)) {
                    c.f64Const(Math.PI);
                    return PrimitiveKind.DOUBLE;
                }
                if ("E".equals(name)) {
                    c.f64Const(Math.E);
                    return PrimitiveKind.DOUBLE;
                }
            }
            case "java.lang.Integer" -> {
                if ("MAX_VALUE".equals(name)) {
                    c.i32Const(Integer.MAX_VALUE);
                    return PrimitiveKind.INT;
                }
                if ("MIN_VALUE".equals(name)) {
                    c.i32Const(Integer.MIN_VALUE);
                    return PrimitiveKind.INT;
                }
            }
            case "java.lang.Long" -> {
                if ("MAX_VALUE".equals(name)) {
                    c.i64Const(Long.MAX_VALUE);
                    return PrimitiveKind.LONG;
                }
                if ("MIN_VALUE".equals(name)) {
                    c.i64Const(Long.MIN_VALUE);
                    return PrimitiveKind.LONG;
                }
            }
            case "java.lang.Short" -> {
                if ("MAX_VALUE".equals(name)) {
                    c.i32Const(Short.MAX_VALUE);
                    return PrimitiveKind.SHORT;
                }
                if ("MIN_VALUE".equals(name)) {
                    c.i32Const(Short.MIN_VALUE);
                    return PrimitiveKind.SHORT;
                }
            }
            case "java.lang.Byte" -> {
                if ("MAX_VALUE".equals(name)) {
                    c.i32Const(Byte.MAX_VALUE);
                    return PrimitiveKind.BYTE;
                }
                if ("MIN_VALUE".equals(name)) {
                    c.i32Const(Byte.MIN_VALUE);
                    return PrimitiveKind.BYTE;
                }
            }
            case "java.lang.Double" -> {
                Double v =
                        switch (name) {
                            case "MAX_VALUE" -> Double.MAX_VALUE;
                            case "MIN_VALUE" -> Double.MIN_VALUE;
                            case "POSITIVE_INFINITY" -> Double.POSITIVE_INFINITY;
                            case "NEGATIVE_INFINITY" -> Double.NEGATIVE_INFINITY;
                            case "NaN" -> Double.NaN;
                            default -> null;
                        };
                if (v != null) {
                    c.f64Const(v);
                    return PrimitiveKind.DOUBLE;
                }
            }
            case "java.lang.Float" -> {
                Float v =
                        switch (name) {
                            case "MAX_VALUE" -> Float.MAX_VALUE;
                            case "MIN_VALUE" -> Float.MIN_VALUE;
                            case "POSITIVE_INFINITY" -> Float.POSITIVE_INFINITY;
                            case "NEGATIVE_INFINITY" -> Float.NEGATIVE_INFINITY;
                            case "NaN" -> Float.NaN;
                            default -> null;
                        };
                if (v != null) {
                    c.f32Const(v);
                    return PrimitiveKind.FLOAT;
                }
            }
            default -> {}
        }
        return null;
    }

    // ---------------------------------------------------------------- Portable CoreMethod &
    // JavaMethod

    public void emitCoreMethodCall(HirExpr.Call call, HirCallTarget.CoreMethod cm) {
        if (dispatchCoreMethod(
                cm.coreKind(),
                cm.memberName(),
                call.receiver(),
                call.argExprs(),
                call.meta().line())) {
            return;
        }
        WasmCodeBuilder c = fe.ctx().code;
        rt.emitStringLit(c, "Unsupported core method: " + cm.coreKind() + "." + cm.memberName());
        c.i32Const(call.meta().line()).call(rt.fnThrowMsg).unreachable();
        fe.ctx().stackKind = PrimitiveKind.NONE;
    }

    public void emitPortableJavaMethodCall(HirExpr.Call call, HirCallTarget.JavaMethod jm) {
        String owner = jm.target().method().getDeclaringClass().getName();
        String name = jm.target().method().getName();
        int line = call.meta().line();
        List<HirExpr> argExprs = call.argExprs();
        // Static portable collection factories: never evaluate pure static receiver (e.g.
        // java.util.List)
        if (("java.util.List".equals(owner)
                        || "java.util.Set".equals(owner)
                        || "java.util.Map".equals(owner))
                && ("of".equals(name)
                        || "copyOf".equals(name)
                        || "ofEntries".equals(name)
                        || "entry".equals(name))) {
            if (!jm.pureStaticReceiver() && call.receiver() != null) {
                fe.emitVoid(call.receiver());
            }
            if ("entry".equals(name) && call.args().size() == 2) {
                fe.emitBoxed(call.argExpr(0));
                fe.emitBoxed(call.argExpr(1));
                fe.ctx().code.call(cols.fnEntryNew);
                fe.ctx().stackKind = PrimitiveKind.NONE;
                return;
            }
            String colKind =
                    "java.util.List".equals(owner)
                            ? "list"
                            : "java.util.Set".equals(owner) ? "set" : "map";
            collections.emitCollectionFactoryCall(colKind, name, call.args(), line);
            return;
        }
        if ("java.lang.String".equals(owner)
                && "copyValueOf".equals(name)
                && call.args().size() == 3) {
            if (!jm.pureStaticReceiver() && call.receiver() != null) {
                fe.emitVoid(call.receiver());
            }
            emitStringCopyValueOf(argExprs, line);
            return;
        }
        String coreKind = mapJavaOwnerToCoreKind(owner);
        if (coreKind != null
                && dispatchCoreMethod(coreKind, name, call.receiver(), argExprs, line)) {
            return;
        }
        if ("java.lang.Math".equals(owner) || "java.lang.StrictMath".equals(owner)) {
            if (!jm.pureStaticReceiver() && call.receiver() != null) {
                fe.emitVoid(call.receiver());
            }
            if (emitMathMethod(name, jm.target().method(), argExprs, call.meta().kind())) {
                return;
            }
        }
        if ("java.lang.Integer".equals(owner)
                || "java.lang.Long".equals(owner)
                || "java.lang.Float".equals(owner)
                || "java.lang.Double".equals(owner)) {
            if (!jm.pureStaticReceiver() && call.receiver() != null) {
                fe.emitVoid(call.receiver());
            }
            if (emitPrimitiveBitIntrinsic(owner, name, argExprs)) {
                return;
            }
        }
        if ("java.lang.Object".equals(owner) && emitObjectMethod(name, call.receiver(), argExprs)) {
            return;
        }
        WasmCodeBuilder c = fe.ctx().code;
        rt.emitStringLit(c, "Not supported on target wasm: " + owner + "." + name);
        c.i32Const(line).call(rt.fnThrowMsg).unreachable();
        fe.ctx().stackKind = PrimitiveKind.NONE;
    }

    private static String mapJavaOwnerToCoreKind(String owner) {
        org.babblelang.analysis.model.CoreRuntimeTypes.Kind coreKind =
                org.babblelang.analysis.model.CoreRuntimeTypes.ofClassName(owner);
        if (coreKind != null) {
            return coreKind.isRange() ? "range" : "exception";
        }
        return switch (owner) {
            case "java.lang.Throwable" -> "exception";
            case "java.lang.String", "java.lang.CharSequence" -> "string";
            case "java.util.List", "java.util.ArrayList" -> "list";
            case "java.util.Set",
                    "java.util.SortedSet",
                    "java.util.NavigableSet",
                    "java.util.LinkedHashSet",
                    "java.util.TreeSet",
                    "java.util.HashSet" ->
                    "set";
            case "java.util.Collection", "java.lang.Iterable" -> "collection";
            case "java.util.Map",
                    "java.util.SortedMap",
                    "java.util.NavigableMap",
                    "java.util.LinkedHashMap",
                    "java.util.TreeMap",
                    "java.util.HashMap" ->
                    "map";
            case "java.util.Map$Entry", "java.util.AbstractMap$SimpleImmutableEntry" -> "entry";
            case "java.util.Iterator" -> "iterator";
            case "java.lang.Comparable" -> "comparable";
            case "java.util.Comparator" -> "comparator";
            case "java.lang.Appendable", "java.io.Writer", "java.io.PrintWriter" -> "appendable";
            default -> null;
        };
    }

    private boolean dispatchCoreMethod(
            String kind, String name, HirExpr recv, List<HirExpr> args, int line) {
        return switch (kind) {
            case "exception" -> emitExceptionMethod(name, recv, args);
            case "string" -> emitStringMethod(name, recv, args, line);
            case "list", "set", "sortedset", "collection", "map", "sortedmap", "entry", "tuple" ->
                    dispatchCollectionMethod(kind, name, () -> fe.emitBoxed(recv), args, line);
            case "iterator" -> emitIteratorMethod(name, recv, line);
            case "comparable" -> emitComparableMethod(name, recv, args, line);
            case "comparator" -> emitComparatorMethod(name, recv, args, line);
            case "appendable" -> emitAppendableMethod(name, recv, args, line);
            case "range" -> emitRangeMethod(name, recv, args, line);
            default -> false;
        };
    }

    /**
     * Emits a portable collection method whose receiver {@code recv} pushes (a {@code ?.} call
     * reads it from a local); returns {@code false}, with nothing left on the stack, when the
     * collection has no such method or not with that many arguments.
     */
    boolean dispatchCollectionMethod(
            String kind, String name, Runnable recv, List<HirExpr> args, int line) {
        String base =
                switch (kind) {
                    case "sortedset" -> "set";
                    case "sortedmap" -> "map";
                    default -> kind;
                };
        if (!WasmCollectionEmitter.acceptsArity(base, name, args.size())) {
            return false;
        }
        return switch (kind) {
            case "list" -> collections.emitListMethod(name, recv, args, line);
            case "set", "sortedset" -> collections.emitSetMethod(name, recv, args, line);
            case "collection" -> collections.emitCollectionMethod(name, recv, args, line);
            case "map", "sortedmap" -> collections.emitMapMethod(name, recv, args, line);
            case "entry" -> collections.emitEntryMethod(name, recv, args, line);
            case "tuple" -> collections.emitTupleMethod(name, recv, args, line);
            default -> false;
        };
    }

    private boolean emitRangeMethod(String name, HirExpr recv, List<HirExpr> args, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(recv);
        switch (name) {
            case "start" -> {
                c.refCast(ts.rangeBaseType).call(ranges.fnRangeStart);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "end" -> {
                c.refCast(ts.rangeBaseType).call(ranges.fnRangeEnd);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "startInt" -> {
                c.refCast(ts.intRangeType).structGet(ts.intRangeType, 2);
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "endInt" -> {
                c.refCast(ts.intRangeType).structGet(ts.intRangeType, 3);
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "startChar" -> {
                c.refCast(ts.intRangeType).structGet(ts.intRangeType, 2);
                ctx.stackKind = PrimitiveKind.CHAR;
                return true;
            }
            case "endChar" -> {
                c.refCast(ts.intRangeType).structGet(ts.intRangeType, 3);
                ctx.stackKind = PrimitiveKind.CHAR;
                return true;
            }
            case "startLong" -> {
                c.refCast(ts.longRangeType).structGet(ts.longRangeType, 2);
                ctx.stackKind = PrimitiveKind.LONG;
                return true;
            }
            case "endLong" -> {
                c.refCast(ts.longRangeType).structGet(ts.longRangeType, 3);
                ctx.stackKind = PrimitiveKind.LONG;
                return true;
            }
            case "startDouble" -> {
                c.refCast(ts.doubleRangeType).structGet(ts.doubleRangeType, 2);
                ctx.stackKind = PrimitiveKind.DOUBLE;
                return true;
            }
            case "endDouble" -> {
                c.refCast(ts.doubleRangeType).structGet(ts.doubleRangeType, 3);
                ctx.stackKind = PrimitiveKind.DOUBLE;
                return true;
            }
            case "inclusive" -> {
                c.refCast(ts.rangeBaseType).structGet(ts.rangeBaseType, 1);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "isEmpty" -> {
                c.refCast(ts.rangeBaseType).call(ranges.fnRangeIsEmpty);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "containsInt" -> {
                c.refCast(ts.intRangeType);
                fe.emitAs(args.get(0), PrimitiveKind.INT);
                c.call(ranges.fnRangeContainsInt);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "containsChar" -> {
                c.refCast(ts.intRangeType);
                fe.emitAs(args.get(0), PrimitiveKind.CHAR);
                c.call(ranges.fnRangeContainsInt);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "containsLong" -> {
                c.refCast(ts.longRangeType);
                fe.emitAs(args.get(0), PrimitiveKind.LONG);
                c.call(ranges.fnRangeContainsLong);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "containsDouble" -> {
                c.refCast(ts.doubleRangeType);
                fe.emitAs(args.get(0), PrimitiveKind.DOUBLE);
                c.call(ranges.fnRangeContainsDouble);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "contains" -> {
                c.refCast(ts.rangeBaseType);
                fe.emitBoxed(args.get(0));
                c.call(ranges.fnRangeContainsBoxed);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "step" -> {
                c.refCast(ts.rangeBaseType);
                fe.emitBoxed(args.get(0));
                c.i32Const(line).call(ranges.fnRangeStep);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "reversed" -> {
                c.refCast(ts.rangeBaseType).i32Const(line).call(ranges.fnRangeReversed);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "iterator" -> {
                c.refCast(ts.rangeBaseType).i32Const(line).call(ranges.fnRangeIter);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            default -> {
                return emitObjectMethodOrDrop(name, args);
            }
        }
    }

    private boolean emitExceptionMethod(String name, HirExpr recv, List<HirExpr> args) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(recv);
        c.refCast(ts.babbleExnType);
        switch (name) {
            case "getMessage" -> {
                c.structGet(ts.babbleExnType, 0);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "getCause" -> {
                c.structGet(ts.babbleExnType, 1);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "addSuppressed" -> {
                if (args.size() == 1) {
                    fe.emitBoxed(args.get(0));
                    c.refAsNonNull().call(rt.fnAddSuppressed).refNull(ts.anyType);
                    ctx.stackKind = PrimitiveKind.NONE;
                    return true;
                }
            }
            case "getSuppressed" -> {
                int exn = ctx.newLocal("$exn", WasmValType.refNull(ts.babbleExnType));
                int cnt = ctx.newLocal("$scnt", WasmValType.I32);
                int out = ctx.newLocal("$sout", WasmValType.refNull(ts.anyArrType));
                c.localTee(exn)
                        .structGet(ts.babbleExnType, 3)
                        .localTee(cnt)
                        .arrayNewDefault(ts.anyArrType)
                        .localSet(out);
                c.localGet(cnt)
                        .i32Const(0)
                        .op(WasmInstr.SimpleOp.I32_GT_S)
                        .if_()
                        .localGet(out)
                        .refAsNonNull()
                        .i32Const(0)
                        .localGet(exn)
                        .structGet(ts.babbleExnType, 2)
                        .refAsNonNull()
                        .i32Const(0)
                        .localGet(cnt)
                        .arrayCopy(ts.anyArrType, ts.anyArrType)
                        .end();
                c.globalGet(arrays.gTdAny)
                        .refAsNonNull()
                        .i32Const(0)
                        .localGet(out)
                        .refAsNonNull()
                        .structNew(ts.refArrayType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "toString" -> {
                c.call(rt.fnFormat);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            default -> {}
        }
        return false;
    }

    private boolean emitStringMethod(String name, HirExpr recv, List<HirExpr> args, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(recv);
        c.refCast(ts.stringType);
        switch (name) {
            case "length" -> {
                c.structGet(ts.stringType, 0).arrayLen();
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "isEmpty" -> {
                c.structGet(ts.stringType, 0).arrayLen().op(WasmInstr.SimpleOp.I32_EQZ);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "isBlank" -> {
                c.call(strings.fnIsBlank);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "charAt" -> {
                fe.emitAs(args.get(0), PrimitiveKind.INT);
                c.i32Const(line).call(strings.fnCharAt);
                ctx.stackKind = PrimitiveKind.CHAR;
                return true;
            }
            case "substring" -> {
                if (args.size() == 1) {
                    int s = ctx.newLocal("$subS", WasmValType.ref(ts.stringType));
                    c.localTee(s);
                    fe.emitAs(args.get(0), PrimitiveKind.INT);
                    c.localGet(s)
                            .structGet(ts.stringType, 0)
                            .arrayLen()
                            .i32Const(line)
                            .call(strings.fnSubstring);
                } else {
                    fe.emitAs(args.get(0), PrimitiveKind.INT);
                    fe.emitAs(args.get(1), PrimitiveKind.INT);
                    c.i32Const(line).call(strings.fnSubstring);
                }
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "indexOf" -> {
                HirExpr a0 = args.get(0);
                boolean isCharOrInt =
                        a0.meta().kind() == PrimitiveKind.CHAR
                                || a0.meta().kind() == PrimitiveKind.INT;
                if (isCharOrInt) {
                    fe.emitAs(a0, PrimitiveKind.INT);
                    if (args.size() > 1) fe.emitAs(args.get(1), PrimitiveKind.INT);
                    else c.i32Const(0);
                    c.call(strings.fnIndexOfChar);
                } else {
                    fe.emitBoxed(a0);
                    c.refCast(ts.stringType);
                    if (args.size() > 1) fe.emitAs(args.get(1), PrimitiveKind.INT);
                    else c.i32Const(0);
                    c.call(strings.fnIndexOfStr);
                }
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "lastIndexOf" -> {
                HirExpr a0 = args.get(0);
                int s = ctx.newLocal("$liS", WasmValType.ref(ts.stringType));
                c.localTee(s);
                boolean isCharOrInt =
                        a0.meta().kind() == PrimitiveKind.CHAR
                                || a0.meta().kind() == PrimitiveKind.INT;
                if (isCharOrInt) {
                    fe.emitAs(a0, PrimitiveKind.INT);
                    if (args.size() > 1) fe.emitAs(args.get(1), PrimitiveKind.INT);
                    else c.localGet(s).structGet(ts.stringType, 0).arrayLen();
                    c.call(strings.fnLastIndexOfChar);
                } else {
                    fe.emitBoxed(a0);
                    c.refCast(ts.stringType);
                    if (args.size() > 1) fe.emitAs(args.get(1), PrimitiveKind.INT);
                    else c.localGet(s).structGet(ts.stringType, 0).arrayLen();
                    c.call(strings.fnLastIndexOfStr);
                }
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "startsWith" -> {
                fe.emitBoxed(args.get(0));
                c.refCast(ts.stringType);
                if (args.size() > 1) fe.emitAs(args.get(1), PrimitiveKind.INT);
                else c.i32Const(0);
                c.call(strings.fnStartsWith);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "endsWith" -> {
                fe.emitBoxed(args.get(0));
                c.refCast(ts.stringType).call(strings.fnEndsWith);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "contains" -> {
                fe.emitBoxed(args.get(0));
                c.refCast(ts.stringType)
                        .i32Const(0)
                        .call(strings.fnIndexOfStr)
                        .i32Const(0)
                        .op(WasmInstr.SimpleOp.I32_GE_S);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "replace" -> {
                if (args.get(0).meta().kind() == PrimitiveKind.CHAR) {
                    fe.emitAs(args.get(0), PrimitiveKind.CHAR);
                    fe.emitAs(args.get(1), PrimitiveKind.CHAR);
                    c.call(strings.fnReplaceChar);
                } else {
                    fe.emitBoxed(args.get(0));
                    c.refCast(ts.stringType);
                    fe.emitBoxed(args.get(1));
                    c.refCast(ts.stringType);
                    c.call(strings.fnReplaceStr);
                }
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "trim", "strip" -> {
                c.call("trim".equals(name) ? strings.fnTrim : strings.fnStrip);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "toLowerCase" -> {
                c.call(strings.fnToLower);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "toUpperCase" -> {
                c.call(strings.fnToUpper);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "equalsIgnoreCase" -> {
                fe.emitBoxed(args.get(0));
                c.call(strings.fnEqualsIgnoreCase);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "compareTo" -> {
                fe.emitBoxed(args.get(0));
                c.refCast(ts.stringType).call(strings.fnCompareTo);
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "concat" -> {
                fe.emitBoxed(args.get(0));
                c.refCast(ts.stringType).call(rt.fnStrConcat);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "repeat" -> {
                fe.emitAs(args.get(0), PrimitiveKind.INT);
                c.i32Const(line).call(strings.fnRepeat);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "split" -> {
                fe.emitBoxed(args.get(0));
                c.refCast(ts.stringType);
                if (args.size() >= 2) {
                    fe.emitAs(args.get(1), PrimitiveKind.INT);
                } else {
                    c.i32Const(0);
                }
                c.call(strings.fnSplit);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "toCharArray" -> {
                c.call(strings.fnToCharArray);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "equals" -> {
                HirExpr arg = args.get(0);
                if (arg.meta().stringType() && arg.meta().nonNull()) {
                    fe.emitBoxed(arg);
                    c.refCast(ts.stringType).call(rt.fnStrEq);
                } else {
                    int s = ctx.newLocal("$seqS", WasmValType.ref(ts.stringType));
                    c.localSet(s);
                    fe.emitBoxed(arg);
                    int o = ctx.newLocal("$seqO", ts.anyRef());
                    c.localSet(o);
                    c.localGet(o)
                            .refTest(ts.stringType)
                            .if_(WasmValType.I32)
                            .localGet(s)
                            .localGet(o)
                            .refCast(ts.stringType)
                            .call(rt.fnStrEq)
                            .else_()
                            .i32Const(0)
                            .end();
                }
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "hashCode" -> {
                c.call(rt.fnStrHash);
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "toString" -> {
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            default -> {
                c.drop();
                return false;
            }
        }
    }

    private boolean emitIteratorMethod(String name, HirExpr recv, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(recv);
        int it = ctx.newLocal("$itR", ts.anyRef());
        c.localSet(it);
        if ("hasNext".equals(name)) {
            loops.emitIteratorHasNext(it, line);
            ctx.stackKind = PrimitiveKind.BOOL;
            return true;
        }
        if ("next".equals(name)) {
            loops.emitIteratorNext(it, line);
            ctx.stackKind = PrimitiveKind.NONE;
            return true;
        }
        return false;
    }

    private boolean emitComparableMethod(String name, HirExpr recv, List<HirExpr> args, int line) {
        if (!"compareTo".equals(name) || args.size() != 1) {
            return false;
        }
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(recv);
        int recvLocal = ctx.newLocal("$cmpSelf", ts.anyRef());
        c.localSet(recvLocal);
        fe.emitBoxed(args.get(0));
        int argLocal = ctx.newLocal("$cmpArg", ts.anyRef());
        c.localSet(argLocal);

        c.localGet(recvLocal).refTest(ts.objectType).if_(WasmValType.I32);
        // Babble class/record implementing Comparable: dispatch its compareTo(other) method.
        int fnTmp = ctx.newLocal("$cmpToFn", WasmValType.refNull(ts.fnBaseType));
        c.localGet(recvLocal).refCast(ts.objectType);
        rt.emitStringLit(c, "compareTo");
        c.localGet(recvLocal)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 9)
                .refAsNonNull()
                .callRef(ts.getMemFnSigType)
                .refCast(ts.fnBaseType)
                .localTee(fnTmp)
                .refAsNonNull();
        c.localGet(argLocal)
                .arrayNewFixed(ts.anyArrType, 1)
                .refNull(ts.anyArrType)
                .localGet(fnTmp)
                .refAsNonNull()
                .structGet(ts.fnBaseType, 0)
                .callRef(ts.genericCallSigType)
                .i32Const(line)
                .call(rt.fnUnboxInt);
        c.else_();
        c.localGet(recvLocal).localGet(argLocal);
        rt.emitStringLit(c, "a");
        rt.emitStringLit(c, "b");
        c.i32Const(line).call(rt.fnCompare);
        c.end();
        ctx.stackKind = PrimitiveKind.INT;
        return true;
    }

    private boolean emitComparatorMethod(String name, HirExpr recv, List<HirExpr> args, int line) {
        if (!"compare".equals(name) || args.size() != 2) {
            return false;
        }
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(recv);
        int cmpLocal = ctx.newLocal("$cmpR", ts.anyRef());
        c.localSet(cmpLocal);
        int fnTmp = ctx.newLocal("$cmpFn", WasmValType.refNull(ts.fnBaseType));
        if (fe.linker().openCollections().hasAny()) {
            c.localGet(cmpLocal)
                    .refTest(ts.fnBaseType)
                    .if_(WasmValType.ref(ts.fnBaseType))
                    .localGet(cmpLocal)
                    .refCast(ts.fnBaseType)
                    .localTee(fnTmp)
                    .refAsNonNull()
                    .else_();
            c.localGet(cmpLocal).refCast(ts.objectType);
            rt.emitStringLit(c, "compare");
            c.localGet(cmpLocal)
                    .refCast(ts.objectType)
                    .structGet(ts.objectType, 0)
                    .structGet(ts.vtableType, 9)
                    .refAsNonNull()
                    .callRef(ts.getMemFnSigType)
                    .refCast(ts.fnBaseType)
                    .localTee(fnTmp)
                    .refAsNonNull();
            c.end();
        } else {
            c.localGet(cmpLocal).refCast(ts.objectType);
            rt.emitStringLit(c, "compare");
            c.localGet(cmpLocal)
                    .refCast(ts.objectType)
                    .structGet(ts.objectType, 0)
                    .structGet(ts.vtableType, 9)
                    .refAsNonNull()
                    .callRef(ts.getMemFnSigType)
                    .refCast(ts.fnBaseType)
                    .localTee(fnTmp)
                    .refAsNonNull();
        }
        fe.emitBoxed(args.get(0));
        fe.emitBoxed(args.get(1));
        c.arrayNewFixed(ts.anyArrType, 2)
                .refNull(ts.anyArrType)
                .localGet(fnTmp)
                .refAsNonNull()
                .structGet(ts.fnBaseType, 0)
                .callRef(ts.genericCallSigType)
                .i32Const(line)
                .call(rt.fnUnboxInt);
        ctx.stackKind = PrimitiveKind.INT;
        return true;
    }

    private boolean emitAppendableMethod(String name, HirExpr recv, List<HirExpr> args, int line) {
        if (!"append".equals(name) || args.size() != 1) {
            return false;
        }
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(recv);
        int r = ctx.newLocal("$appRecv", ts.anyRef());
        c.localSet(r);
        fe.emitBoxed(args.get(0));
        c.arrayNewFixed(ts.anyArrType, 1).localGet(r).i32Const(0).i32Const(line).call(rt.fnPrint);
        c.localGet(r);
        ctx.stackKind = PrimitiveKind.NONE;
        return true;
    }

    /**
     * Handles {@code equals}, {@code hashCode}, or {@code toString} with the boxed receiver already
     * on top of the stack; otherwise drops the receiver and returns {@code false}.
     */
    boolean emitObjectMethodOrDrop(String name, List<HirExpr> args) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        if ("equals".equals(name) && args.size() == 1) {
            fe.emitBoxed(args.get(0));
            c.call(rt.fnEquals);
            ctx.stackKind = PrimitiveKind.BOOL;
            return true;
        }
        if ("hashCode".equals(name) && args.isEmpty()) {
            c.call(rt.fnHashCode);
            ctx.stackKind = PrimitiveKind.INT;
            return true;
        }
        if ("toString".equals(name) && args.isEmpty()) {
            c.call(rt.fnFormat);
            ctx.stackKind = PrimitiveKind.NONE;
            return true;
        }
        c.drop();
        return false;
    }

    private boolean emitObjectMethod(String name, HirExpr recv, List<HirExpr> args) {
        if (("toString".equals(name) && args.isEmpty())
                || ("equals".equals(name) && args.size() == 1)
                || ("hashCode".equals(name) && args.isEmpty())) {
            fe.emitBoxed(recv);
            return emitObjectMethodOrDrop(name, args);
        }
        return false;
    }

    private static PrimitiveKind javaClassToPrimitiveKind(Class<?> cls, PrimitiveKind fallback) {
        if (cls == int.class) return PrimitiveKind.INT;
        if (cls == long.class) return PrimitiveKind.LONG;
        if (cls == float.class) return PrimitiveKind.FLOAT;
        if (cls == double.class) return PrimitiveKind.DOUBLE;
        return fallback;
    }

    private void emitStringCopyValueOf(List<HirExpr> args, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int src = ctx.newLocal("$cvSrc", WasmValType.refNull(ts.charArrType));
        int off = ctx.newLocal("$cvOff", WasmValType.I32);
        int cnt = ctx.newLocal("$cvCnt", WasmValType.I32);
        int dst = ctx.newLocal("$cvDst", WasmValType.refNull(ts.charArrType));
        fe.emitBoxed(args.get(0));
        c.refCast(ts.charArrayType)
                .structGet(ts.charArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(src);
        fe.emitAs(args.get(1), PrimitiveKind.INT);
        c.localSet(off);
        fe.emitAs(args.get(2), PrimitiveKind.INT);
        c.localSet(cnt);
        // Bounds check: off < 0 || cnt < 0 || off > src.length - cnt (overflow-safe)
        c.localGet(off)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .localGet(cnt)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(off)
                .localGet(src)
                .arrayLen()
                .localGet(cnt)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "Index out of bounds");
        c.i32Const(line).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(cnt)
                .arrayNewDefault(ts.charArrType)
                .localTee(dst)
                .i32Const(0)
                .localGet(src)
                .localGet(off)
                .localGet(cnt)
                .arrayCopy(ts.charArrType, ts.charArrType);
        c.localGet(dst).refAsNonNull().i32Const(0).i32Const(0).structNew(ts.stringType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private boolean emitPrimitiveBitIntrinsic(String owner, String name, List<HirExpr> args) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        if ("java.lang.Integer".equals(owner)) {
            if (args.size() == 1) {
                WasmInstr.SimpleOp op =
                        switch (name) {
                            case "numberOfLeadingZeros" -> WasmInstr.SimpleOp.I32_CLZ;
                            case "numberOfTrailingZeros" -> WasmInstr.SimpleOp.I32_CTZ;
                            case "bitCount" -> WasmInstr.SimpleOp.I32_POPCNT;
                            default -> null;
                        };
                if (op != null) {
                    fe.emitAs(args.get(0), PrimitiveKind.INT);
                    c.op(op);
                    ctx.stackKind = PrimitiveKind.INT;
                    return true;
                }
            } else if (args.size() == 2
                    && ("rotateLeft".equals(name) || "rotateRight".equals(name))) {
                fe.emitAs(args.get(0), PrimitiveKind.INT);
                fe.emitAs(args.get(1), PrimitiveKind.INT);
                c.op(
                        "rotateLeft".equals(name)
                                ? WasmInstr.SimpleOp.I32_ROTL
                                : WasmInstr.SimpleOp.I32_ROTR);
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            return false;
        }
        if ("java.lang.Long".equals(owner)) {
            if (args.size() == 1) {
                WasmInstr.SimpleOp op =
                        switch (name) {
                            case "numberOfLeadingZeros" -> WasmInstr.SimpleOp.I64_CLZ;
                            case "numberOfTrailingZeros" -> WasmInstr.SimpleOp.I64_CTZ;
                            case "bitCount" -> WasmInstr.SimpleOp.I64_POPCNT;
                            default -> null;
                        };
                if (op != null) {
                    fe.emitAs(args.get(0), PrimitiveKind.LONG);
                    c.op(op).op(WasmInstr.SimpleOp.I32_WRAP_I64);
                    ctx.stackKind = PrimitiveKind.INT;
                    return true;
                }
            } else if (args.size() == 2
                    && ("rotateLeft".equals(name) || "rotateRight".equals(name))) {
                fe.emitAs(args.get(0), PrimitiveKind.LONG);
                fe.emitAs(args.get(1), PrimitiveKind.INT);
                c.op(WasmInstr.SimpleOp.I64_EXTEND_I32_S);
                c.op(
                        "rotateLeft".equals(name)
                                ? WasmInstr.SimpleOp.I64_ROTL
                                : WasmInstr.SimpleOp.I64_ROTR);
                ctx.stackKind = PrimitiveKind.LONG;
                return true;
            }
            return false;
        }
        if ("java.lang.Float".equals(owner) && args.size() == 1) {
            switch (name) {
                case "floatToRawIntBits" -> {
                    fe.emitAs(args.get(0), PrimitiveKind.FLOAT);
                    c.op(WasmInstr.SimpleOp.I32_REINTERPRET_F32);
                    ctx.stackKind = PrimitiveKind.INT;
                    return true;
                }
                case "floatToIntBits" -> {
                    int x = ctx.newLocal("$ftib", WasmValType.F32);
                    fe.emitAs(args.get(0), PrimitiveKind.FLOAT);
                    c.localTee(x)
                            .op(WasmInstr.SimpleOp.I32_REINTERPRET_F32)
                            .i32Const(0x7fc00000)
                            .localGet(x)
                            .localGet(x)
                            .op(WasmInstr.SimpleOp.F32_EQ)
                            .select();
                    ctx.stackKind = PrimitiveKind.INT;
                    return true;
                }
                case "intBitsToFloat" -> {
                    fe.emitAs(args.get(0), PrimitiveKind.INT);
                    c.op(WasmInstr.SimpleOp.F32_REINTERPRET_I32);
                    ctx.stackKind = PrimitiveKind.FLOAT;
                    return true;
                }
                case "isNaN" -> {
                    int x = ctx.newLocal("$fNan", WasmValType.F32);
                    fe.emitAs(args.get(0), PrimitiveKind.FLOAT);
                    c.localTee(x).localGet(x).op(WasmInstr.SimpleOp.F32_NE);
                    ctx.stackKind = PrimitiveKind.BOOL;
                    return true;
                }
                case "isInfinite" -> {
                    fe.emitAs(args.get(0), PrimitiveKind.FLOAT);
                    c.op(WasmInstr.SimpleOp.F32_ABS)
                            .f32Const(Float.POSITIVE_INFINITY)
                            .op(WasmInstr.SimpleOp.F32_EQ);
                    ctx.stackKind = PrimitiveKind.BOOL;
                    return true;
                }
                case "isFinite" -> {
                    fe.emitAs(args.get(0), PrimitiveKind.FLOAT);
                    c.op(WasmInstr.SimpleOp.F32_ABS)
                            .f32Const(Float.MAX_VALUE)
                            .op(WasmInstr.SimpleOp.F32_LE);
                    ctx.stackKind = PrimitiveKind.BOOL;
                    return true;
                }
                default -> {
                    return false;
                }
            }
        }
        if ("java.lang.Double".equals(owner) && args.size() == 1) {
            switch (name) {
                case "doubleToRawLongBits" -> {
                    fe.emitAs(args.get(0), PrimitiveKind.DOUBLE);
                    c.op(WasmInstr.SimpleOp.I64_REINTERPRET_F64);
                    ctx.stackKind = PrimitiveKind.LONG;
                    return true;
                }
                case "doubleToLongBits" -> {
                    int x = ctx.newLocal("$dtlb", WasmValType.F64);
                    fe.emitAs(args.get(0), PrimitiveKind.DOUBLE);
                    c.localTee(x)
                            .op(WasmInstr.SimpleOp.I64_REINTERPRET_F64)
                            .i64Const(0x7ff8000000000000L)
                            .localGet(x)
                            .localGet(x)
                            .op(WasmInstr.SimpleOp.F64_EQ)
                            .select();
                    ctx.stackKind = PrimitiveKind.LONG;
                    return true;
                }
                case "longBitsToDouble" -> {
                    fe.emitAs(args.get(0), PrimitiveKind.LONG);
                    c.op(WasmInstr.SimpleOp.F64_REINTERPRET_I64);
                    ctx.stackKind = PrimitiveKind.DOUBLE;
                    return true;
                }
                case "isNaN" -> {
                    int x = ctx.newLocal("$dNan", WasmValType.F64);
                    fe.emitAs(args.get(0), PrimitiveKind.DOUBLE);
                    c.localTee(x).localGet(x).op(WasmInstr.SimpleOp.F64_NE);
                    ctx.stackKind = PrimitiveKind.BOOL;
                    return true;
                }
                case "isInfinite" -> {
                    fe.emitAs(args.get(0), PrimitiveKind.DOUBLE);
                    c.op(WasmInstr.SimpleOp.F64_ABS)
                            .f64Const(Double.POSITIVE_INFINITY)
                            .op(WasmInstr.SimpleOp.F64_EQ);
                    ctx.stackKind = PrimitiveKind.BOOL;
                    return true;
                }
                case "isFinite" -> {
                    fe.emitAs(args.get(0), PrimitiveKind.DOUBLE);
                    c.op(WasmInstr.SimpleOp.F64_ABS)
                            .f64Const(Double.MAX_VALUE)
                            .op(WasmInstr.SimpleOp.F64_LE);
                    ctx.stackKind = PrimitiveKind.BOOL;
                    return true;
                }
                default -> {
                    return false;
                }
            }
        }
        return false;
    }

    private boolean emitMathMethod(
            String name,
            java.lang.reflect.Method method,
            List<HirExpr> args,
            PrimitiveKind retKind) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        Class<?>[] pTypes = method != null ? method.getParameterTypes() : new Class<?>[0];
        PrimitiveKind fallback = retKind.isPrimitive() ? retKind : PrimitiveKind.DOUBLE;
        if (args.size() == 1) {
            PrimitiveKind ak =
                    pTypes.length == 1 ? javaClassToPrimitiveKind(pTypes[0], fallback) : fallback;
            switch (name) {
                case "abs" -> {
                    fe.emitAs(args.get(0), ak);
                    if (!emitAbs(ctx, c, ak)) {
                        return false;
                    }
                    ctx.stackKind = ak;
                    return true;
                }
                case "sqrt", "floor", "ceil", "rint" -> {
                    fe.emitAs(args.get(0), PrimitiveKind.DOUBLE);
                    c.op(
                            switch (name) {
                                case "sqrt" -> WasmInstr.SimpleOp.F64_SQRT;
                                case "floor" -> WasmInstr.SimpleOp.F64_FLOOR;
                                case "ceil" -> WasmInstr.SimpleOp.F64_CEIL;
                                default -> WasmInstr.SimpleOp.F64_NEAREST;
                            });
                    ctx.stackKind = PrimitiveKind.DOUBLE;
                    return true;
                }
                case "round" -> {
                    emitMathRound(ctx, c, args.get(0), ak == PrimitiveKind.FLOAT);
                    return true;
                }
                default -> {
                    return false;
                }
            }
        }
        if (args.size() == 2) {
            PrimitiveKind ak =
                    pTypes.length == 2 ? javaClassToPrimitiveKind(pTypes[0], fallback) : fallback;
            switch (name) {
                case "min", "max" -> {
                    fe.emitAs(args.get(0), ak);
                    fe.emitAs(args.get(1), ak);
                    if (!emitMinMax(ctx, c, ak, "min".equals(name))) {
                        return false;
                    }
                    ctx.stackKind = ak;
                    return true;
                }
                case "copySign" -> {
                    fe.emitAs(args.get(0), ak);
                    fe.emitAs(args.get(1), ak);
                    c.op(
                            ak == PrimitiveKind.FLOAT
                                    ? WasmInstr.SimpleOp.F32_COPYSIGN
                                    : WasmInstr.SimpleOp.F64_COPYSIGN);
                    ctx.stackKind = ak;
                    return true;
                }
                default -> {
                    return false;
                }
            }
        }
        return false;
    }

    private static boolean emitAbs(
            WasmFuncEmitter.EmitCtx ctx, WasmCodeBuilder c, PrimitiveKind ak) {
        switch (ak) {
            case DOUBLE -> c.op(WasmInstr.SimpleOp.F64_ABS);
            case FLOAT -> c.op(WasmInstr.SimpleOp.F32_ABS);
            case INT -> {
                int t = ctx.newLocal("$absI", WasmValType.I32);
                c.localSet(t)
                        .i32Const(0)
                        .localGet(t)
                        .op(WasmInstr.SimpleOp.I32_SUB)
                        .localGet(t)
                        .localGet(t)
                        .i32Const(0)
                        .op(WasmInstr.SimpleOp.I32_LT_S)
                        .select();
            }
            case LONG -> {
                int t = ctx.newLocal("$absL", WasmValType.I64);
                c.localSet(t)
                        .i64Const(0L)
                        .localGet(t)
                        .op(WasmInstr.SimpleOp.I64_SUB)
                        .localGet(t)
                        .localGet(t)
                        .i64Const(0L)
                        .op(WasmInstr.SimpleOp.I64_LT_S)
                        .select();
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private static boolean emitMinMax(
            WasmFuncEmitter.EmitCtx ctx, WasmCodeBuilder c, PrimitiveKind ak, boolean isMin) {
        switch (ak) {
            case DOUBLE -> c.op(isMin ? WasmInstr.SimpleOp.F64_MIN : WasmInstr.SimpleOp.F64_MAX);
            case FLOAT -> c.op(isMin ? WasmInstr.SimpleOp.F32_MIN : WasmInstr.SimpleOp.F32_MAX);
            case INT, LONG -> {
                boolean isLong = ak == PrimitiveKind.LONG;
                WasmValType vt = isLong ? WasmValType.I64 : WasmValType.I32;
                int a = ctx.newLocal(isMin ? "$minA" : "$maxA", vt);
                int b = ctx.newLocal(isMin ? "$minB" : "$maxB", vt);
                WasmInstr.SimpleOp cmp =
                        isLong
                                ? (isMin
                                        ? WasmInstr.SimpleOp.I64_LT_S
                                        : WasmInstr.SimpleOp.I64_GT_S)
                                : (isMin
                                        ? WasmInstr.SimpleOp.I32_LT_S
                                        : WasmInstr.SimpleOp.I32_GT_S);
                c.localSet(b)
                        .localSet(a)
                        .localGet(a)
                        .localGet(b)
                        .localGet(a)
                        .localGet(b)
                        .op(cmp)
                        .select();
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private void emitMathRound(
            WasmFuncEmitter.EmitCtx ctx, WasmCodeBuilder c, HirExpr arg, boolean isFloat) {
        if (isFloat) {
            // Exact branchless Java Math.round(float) -> int (BIP073-D8):
            // trunc_sat_s(floor(x)) + (x - floor(x) >= 0.5f)
            int x = ctx.newLocal("$rndF", WasmValType.F32);
            int f = ctx.newLocal("$rndFF", WasmValType.F32);
            fe.emitAs(arg, PrimitiveKind.FLOAT);
            c.localTee(x)
                    .op(WasmInstr.SimpleOp.F32_FLOOR)
                    .localTee(f)
                    .op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F32_S)
                    .localGet(x)
                    .localGet(f)
                    .op(WasmInstr.SimpleOp.F32_SUB)
                    .f32Const(0.5f)
                    .op(WasmInstr.SimpleOp.F32_GE)
                    .op(WasmInstr.SimpleOp.I32_ADD);
            ctx.stackKind = PrimitiveKind.INT;
        } else {
            // Exact branchless Java Math.round(double) -> long (BIP073-D8):
            // trunc_sat_s(floor(x)) + (x - floor(x) >= 0.5)
            int x = ctx.newLocal("$rndD", WasmValType.F64);
            int f = ctx.newLocal("$rndDF", WasmValType.F64);
            fe.emitAs(arg, PrimitiveKind.DOUBLE);
            c.localTee(x)
                    .op(WasmInstr.SimpleOp.F64_FLOOR)
                    .localTee(f)
                    .op(WasmInstr.SimpleOp.I64_TRUNC_SAT_F64_S)
                    .localGet(x)
                    .localGet(f)
                    .op(WasmInstr.SimpleOp.F64_SUB)
                    .f64Const(0.5)
                    .op(WasmInstr.SimpleOp.F64_GE)
                    .op(WasmInstr.SimpleOp.I64_EXTEND_I32_U)
                    .op(WasmInstr.SimpleOp.I64_ADD);
            ctx.stackKind = PrimitiveKind.LONG;
        }
    }
}
