package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.OpenCollectionSpec;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.common.CallSite;

/**
 * HIR lowering helpers for {@code BIP077-D6}: {@code byte.wrap}/{@code short.wrap}/{@code
 * int.wrap}, {@code b.toUnsignedInt()}/{@code s.toUnsignedInt()}, {@code xs.copy()} on core
 * collections, {@code array of T (len, fn (i: int): T -> ...)}, and optional/named argument
 * normalization for {@code fill}/{@code copyOf}/{@code copyTo}.
 */
final class HirBulkCallLowerer {
    private static final LoweringTargets.DefTarget LEXICAL_DEF =
            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);
    private static final String[] NO_NAMES = new String[0];

    private HirBulkCallLowerer() {}

    static HirExpr tryLowerScalarWrapOrUnsigned(
            HirCallLowerer lowerer,
            HirBuilder builder,
            HirCallLowerer.SelectorView sel,
            List<TypedExpr.CallArg> args,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            ExprMeta meta) {
        if (sel == null || sel.safeNull() || spreadAdapts != null) {
            return null;
        }
        for (TypedExpr.CallArg a : args) {
            if (a.isSpread()) {
                return null;
            }
        }
        String mName = sel.methodName();
        if ("wrap".equals(mName) && args.size() == 1) {
            TypedExpr rawRecv = unwrapTransparent(sel.receiver());
            if (rawRecv instanceof TypedExpr.CoreTypeRef ctr
                    && ctr.refKind() == TypedExpr.CoreRefKind.SCALAR) {
                PrimitiveKind to =
                        switch (ctr.name()) {
                            case "byte" -> PrimitiveKind.BYTE;
                            case "short" -> PrimitiveKind.SHORT;
                            case "int" -> PrimitiveKind.INT;
                            default -> PrimitiveKind.NONE;
                        };
                if (to != PrimitiveKind.NONE) {
                    HirExpr arg = builder.lowerExpr(args.get(0).expr());
                    PrimitiveKind from = arg.meta().kind();
                    if (from.isPrimitive()) {
                        return HirExpr.Coerce.provenConvert(
                                arg, to, meta.withKind(to).withEffects(EffectSet.EMPTY));
                    }
                    // Union int | long (boxed NONE): check is int -> ProvenConvert, else long ->
                    // ProvenConvert. Portable across JVM and Wasm.
                    int line = meta.line();
                    HirVar tmp = synthVar(builder, "$wrap", PrimitiveKind.NONE);
                    ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE);
                    HirExpr readTmp = new HirExpr.VarRead(tmp, refMeta);
                    HirExpr isInt =
                            new HirExpr.Is(
                                    readTmp,
                                    "int",
                                    null,
                                    List.of(),
                                    "int",
                                    ExprMeta.of(line, PrimitiveKind.BOOL));
                    HirExpr asInt =
                            HirExpr.Coerce.convert(
                                    readTmp,
                                    PrimitiveKind.INT,
                                    ExprMeta.of(line, PrimitiveKind.INT));
                    HirExpr asLong =
                            HirExpr.Coerce.convert(
                                    readTmp,
                                    PrimitiveKind.LONG,
                                    ExprMeta.of(line, PrimitiveKind.LONG));
                    HirExpr convInt =
                            HirExpr.Coerce.provenConvert(
                                    asInt, to, meta.withKind(to).withEffects(EffectSet.EMPTY));
                    HirExpr convLong =
                            HirExpr.Coerce.provenConvert(
                                    asLong, to, meta.withKind(to).withEffects(EffectSet.EMPTY));
                    HirExpr branch =
                            new HirExpr.If(
                                    isInt,
                                    convInt,
                                    convLong,
                                    meta.withKind(to).withEffects(EffectSet.EMPTY));
                    return new HirExpr.Block(
                            List.of(defVar(tmp, arg, refMeta), branch),
                            false,
                            NO_NAMES,
                            List.of(tmp),
                            -1,
                            meta.withKind(to));
                }
            }
        }
        if ("toUnsignedInt".equals(mName) && args.isEmpty()) {
            Type base = Type.unrefined(sel.receiver().type());
            if (base == Type.BYTE || base == Type.SHORT) {
                int mask = base == Type.BYTE ? 0xFF : 0xFFFF;
                int line = meta.line();
                HirExpr recv = builder.lowerExpr(sel.receiver());
                HirExpr asInt =
                        recv.meta().kind() == PrimitiveKind.INT
                                ? recv
                                : HirExpr.Coerce.provenConvert(
                                        recv,
                                        PrimitiveKind.INT,
                                        ExprMeta.of(line, PrimitiveKind.INT));
                return new HirExpr.Binary(
                        HirExpr.BinaryOp.BIT_AND,
                        asInt,
                        new HirExpr.Const(mask, ExprMeta.of(line, PrimitiveKind.INT)),
                        sel.receiverText(),
                        String.valueOf(mask),
                        meta.withKind(PrimitiveKind.INT)
                                .withBounds(IntBounds.of(0L, mask))
                                .withEffects(EffectSet.EMPTY));
            }
        }
        if ("toUnsignedLong".equals(mName) && args.isEmpty()) {
            Type base = Type.unrefined(sel.receiver().type());
            if (base == Type.INT) {
                int line = meta.line();
                HirExpr recv = builder.lowerExpr(sel.receiver());
                HirExpr asLong =
                        HirExpr.Coerce.provenConvert(
                                recv, PrimitiveKind.LONG, ExprMeta.of(line, PrimitiveKind.LONG));
                return new HirExpr.Binary(
                        HirExpr.BinaryOp.BIT_AND,
                        asLong,
                        new HirExpr.Const(0xFFFF_FFFFL, ExprMeta.of(line, PrimitiveKind.LONG)),
                        sel.receiverText(),
                        "4294967295",
                        meta.withKind(PrimitiveKind.LONG)
                                .withBounds(IntBounds.of(0L, 4294967295L))
                                .withEffects(EffectSet.EMPTY));
            }
        }
        return null;
    }

    static HirExpr tryLowerCollectionCopy(
            HirBuilder builder,
            HirCallLowerer.SelectorView sel,
            List<TypedExpr.CallArg> args,
            ExprMeta meta) {
        if (sel == null || sel.safeNull() || !args.isEmpty() || !"copy".equals(sel.methodName())) {
            return null;
        }
        Type rt = sel.receiver().type();
        String kind = null;
        if (rt instanceof JavaInstanceType ji) {
            Class<?> cls = ji.type();
            if (hasJavaCopyMethod(cls)) {
                return null;
            }
            if (java.util.List.class.isAssignableFrom(cls)) {
                kind = "list";
            } else if (java.util.SortedSet.class.isAssignableFrom(cls)) {
                kind = "sortedset";
            } else if (java.util.Set.class.isAssignableFrom(cls)) {
                kind = "set";
            } else if (java.util.SortedMap.class.isAssignableFrom(cls)) {
                kind = "sortedmap";
            } else if (java.util.Map.class.isAssignableFrom(cls)) {
                kind = "map";
            }
        } else if (rt instanceof InstanceType inst
                && inst.descriptor().findMember("copy") == null) {
            java.util.Set<OpenCollectionSpec> specs = inst.descriptor().allOpenCollectionSpecs();
            if (specs.contains(OpenCollectionSpec.LIST)) {
                kind = "list";
            } else if (specs.contains(OpenCollectionSpec.SORTEDSET)) {
                kind = "sortedset";
            } else if (specs.contains(OpenCollectionSpec.SET)) {
                kind = "set";
            } else if (specs.contains(OpenCollectionSpec.SORTEDMAP)) {
                kind = "sortedmap";
            } else if (specs.contains(OpenCollectionSpec.MAP)) {
                kind = "map";
            }
        }
        if (kind == null) {
            return null;
        }
        HirExpr recv = builder.lowerExpr(sel.receiver());
        return HirExpr.Call.coreCollection(
                kind, List.of(new HirCallArg("from", recv, false)), meta);
    }

    private static boolean hasJavaCopyMethod(Class<?> cls) {
        return hasJavaMethod(cls, "copy", 0);
    }

    private static boolean hasJavaMethod(Class<?> cls, String name, int minArity) {
        for (java.lang.reflect.Method m : cls.getMethods()) {
            if (name.equals(m.getName()) && m.getParameterCount() >= minArity) {
                return true;
            }
        }
        return false;
    }

    static HirExpr tryLowerListSlice(
            HirBuilder builder,
            HirCallLowerer.SelectorView sel,
            List<TypedExpr.CallArg> args,
            ExprMeta meta) {
        if (!"slice".equals(sel.methodName()) || args.isEmpty() || args.size() > 2) {
            return null;
        }
        Type rt = sel.receiver().type();
        boolean eligible =
                (rt instanceof JavaInstanceType ji
                                && java.util.List.class.isAssignableFrom(ji.type())
                                && !hasJavaMethod(ji.type(), "slice", 0))
                        || (rt instanceof InstanceType inst
                                && inst.descriptor().findMember("slice") == null
                                && inst.descriptor()
                                        .allOpenCollectionSpecs()
                                        .contains(OpenCollectionSpec.LIST));
        if (!eligible) {
            return null;
        }
        TypedExpr[] bound = bindNamedArgs(args, new String[] {"start", "end"});
        if (bound[0] == null) {
            return null;
        }
        int line = meta.line();
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);

        HirVar listVar = synthVar(builder, "$lsList", PrimitiveKind.NONE);
        HirVar startVar = synthVar(builder, "$lsStart", PrimitiveKind.INT);
        HirVar endVar = synthVar(builder, "$lsEnd", PrimitiveKind.INT);

        HirExpr recvExpr = builder.lowerExpr(sel.receiver());
        HirExpr startExpr = builder.lowerExpr(bound[0]);
        HirExpr endExpr =
                bound[1] != null
                        ? builder.lowerExpr(bound[1])
                        : HirExpr.Call.javaMethod(
                                new HirExpr.VarRead(listVar, refMeta),
                                "$lsList",
                                line,
                                false,
                                LIST_SIZE_TARGET,
                                List.of(),
                                intMeta);
        HirExpr subList =
                HirExpr.Call.javaMethod(
                        new HirExpr.VarRead(listVar, refMeta),
                        "$lsList",
                        line,
                        false,
                        LIST_SUBLIST_TARGET,
                        List.of(
                                new HirExpr.VarRead(startVar, intMeta),
                                new HirExpr.VarRead(endVar, intMeta)),
                        refMeta);
        HirExpr copyCall =
                HirExpr.Call.coreCollection(
                        "list", List.of(new HirCallArg("from", subList, false)), meta);

        return new HirExpr.Block(
                List.of(
                        defVar(listVar, recvExpr, refMeta),
                        defVar(startVar, startExpr, intMeta),
                        defVar(endVar, endExpr, intMeta),
                        copyCall),
                false,
                NO_NAMES,
                List.of(listVar, startVar, endVar),
                -1,
                meta);
    }

    static HirExpr lowerListFilled(
            HirBuilder builder, List<TypedExpr.CallArg> args, ExprMeta meta) {
        int line = meta.line();
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta listMeta = refMeta.withNonNull(true);

        HirExpr lenExpr = builder.lowerExpr(args.get(0).expr());
        HirExpr valExpr = builder.lowerExpr(args.get(1).expr());

        HirVar lenVar = synthVar(builder, "$lLen", PrimitiveKind.INT);
        HirVar valVar = synthVar(builder, "$lVal", valExpr.meta().kind());
        HirVar outVar = synthVar(builder, "$lOut", PrimitiveKind.NONE);
        HirVar idxVar = synthVar(builder, "$lI", PrimitiveKind.INT);

        HirExpr newList =
                HirExpr.Call.coreCollection(
                        "list",
                        List.of(
                                new HirCallArg(
                                        "capacity", new HirExpr.VarRead(lenVar, intMeta), false)),
                        listMeta);
        HirExpr addCall =
                HirExpr.Call.javaMethod(
                        new HirExpr.VarRead(outVar, listMeta),
                        "$lOut",
                        line,
                        false,
                        LIST_ADD_TARGET,
                        List.of(new HirExpr.VarRead(valVar, valExpr.meta())),
                        ExprMeta.of(line, PrimitiveKind.BOOL));
        HirExpr.CountedRangeLoop cr =
                new HirExpr.CountedRangeLoop(
                        new HirExpr.Const(0, intMeta),
                        new HirExpr.VarRead(lenVar, intMeta),
                        null,
                        false,
                        false,
                        PrimitiveKind.INT);
        LoweringTargets.ForLoopTarget forTarget =
                new LoweringTargets.ForLoopTarget(
                        LoweringTargets.ForKind.COUNTED_RANGE,
                        null,
                        PrimitiveKind.INT,
                        null,
                        -1,
                        null,
                        null,
                        null,
                        null,
                        null);
        HirExpr loop =
                new HirExpr.For(
                        null,
                        forTarget,
                        idxVar,
                        List.of(idxVar),
                        List.of(addCall),
                        -1,
                        null,
                        cr,
                        refMeta);

        return new HirExpr.Block(
                List.of(
                        defVar(lenVar, lenExpr, intMeta),
                        defVar(valVar, valExpr, valExpr.meta()),
                        defVar(outVar, newList, listMeta),
                        loop,
                        new HirExpr.VarRead(
                                outVar, meta.withKind(PrimitiveKind.NONE).withNonNull(true))),
                false,
                NO_NAMES,
                List.of(lenVar, valVar, outVar),
                -1,
                meta);
    }

    static HirExpr lowerListTabulate(
            HirBuilder builder, List<TypedExpr.CallArg> args, CallSite site, ExprMeta meta) {
        int line = meta.line();
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta listMeta = refMeta.withNonNull(true);

        HirExpr lenExpr = builder.lowerExpr(args.get(0).expr());
        TypedExpr fnTyped = args.get(1).expr();
        HirExpr fnExpr = builder.lowerExpr(fnTyped);

        HirVar lenVar = synthVar(builder, "$lLen", PrimitiveKind.INT);
        HirVar fnVar = synthVar(builder, "$lFn", PrimitiveKind.NONE);
        HirVar outVar = synthVar(builder, "$lOut", PrimitiveKind.NONE);
        HirVar idxVar = synthVar(builder, "$lI", PrimitiveKind.INT);

        HirExpr newList =
                HirExpr.Call.coreCollection(
                        "list",
                        List.of(
                                new HirCallArg(
                                        "capacity", new HirExpr.VarRead(lenVar, intMeta), false)),
                        listMeta);
        HirExpr elemCall =
                buildInitFnCall(builder, fnTyped, fnVar, idxVar, PrimitiveKind.NONE, line, site);
        HirExpr addCall =
                HirExpr.Call.javaMethod(
                        new HirExpr.VarRead(outVar, listMeta),
                        "$lOut",
                        line,
                        false,
                        LIST_ADD_TARGET,
                        List.of(elemCall),
                        ExprMeta.of(line, PrimitiveKind.BOOL));
        HirExpr.CountedRangeLoop cr =
                new HirExpr.CountedRangeLoop(
                        new HirExpr.Const(0, intMeta),
                        new HirExpr.VarRead(lenVar, intMeta),
                        null,
                        false,
                        false,
                        PrimitiveKind.INT);
        LoweringTargets.ForLoopTarget forTarget =
                new LoweringTargets.ForLoopTarget(
                        LoweringTargets.ForKind.COUNTED_RANGE,
                        null,
                        PrimitiveKind.INT,
                        null,
                        -1,
                        null,
                        null,
                        null,
                        null,
                        null);
        HirExpr loop =
                new HirExpr.For(
                        null,
                        forTarget,
                        idxVar,
                        List.of(idxVar),
                        List.of(addCall),
                        -1,
                        null,
                        cr,
                        refMeta);

        return new HirExpr.Block(
                List.of(
                        defVar(lenVar, lenExpr, intMeta),
                        defVar(fnVar, fnExpr, refMeta),
                        defVar(outVar, newList, listMeta),
                        loop,
                        new HirExpr.VarRead(
                                outVar, meta.withKind(PrimitiveKind.NONE).withNonNull(true))),
                false,
                NO_NAMES,
                List.of(lenVar, fnVar, outVar),
                -1,
                meta);
    }

    static HirExpr lowerArraySizeFn(
            HirCallLowerer lowerer,
            HirBuilder builder,
            LoweringTargets.ArrayCreationTarget arrCreate,
            HirArrayElementType elemType,
            String compInternalName,
            boolean compIsJavaIface,
            List<TypedExpr.CallArg> args,
            CallSite site,
            ExprMeta meta) {
        int line = meta.line();
        PrimitiveKind ek = arrCreate.elemKind();
        HirExpr lenExpr = builder.lowerExpr(args.get(0).expr());
        TypedExpr fnTyped = args.get(1).expr();
        HirExpr fnExpr = builder.lowerExpr(fnTyped);

        HirVar lenVar = synthVar(builder, "$arrLen", PrimitiveKind.INT);
        HirVar fnVar = synthVar(builder, "$arrFn", PrimitiveKind.NONE);
        String arrRefDesc =
                ek.isPrimitive() && !ek.isHalfFloat()
                        ? "[" + org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(ek)
                        : null;
        HirVar arrVar = synthVar(builder, "$arrOut", PrimitiveKind.NONE, arrRefDesc);
        HirVar idxVar = synthVar(builder, "$arrI", PrimitiveKind.INT);

        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta arrMeta = refMeta.withNonNull(true);

        HirExpr newArr =
                HirExpr.Intrinsic.arrayCreate(
                        LoweringTargets.ArrayCreationKind.SIZE,
                        ek,
                        elemType,
                        compInternalName,
                        compIsJavaIface,
                        arrCreate.componentClass(),
                        List.of(new HirExpr.VarRead(lenVar, intMeta)),
                        arrMeta);

        HirExpr elemCall = buildInitFnCall(builder, fnTyped, fnVar, idxVar, ek, line, site);

        Class<?> arrCls =
                ek.isPrimitive() && !ek.isHalfFloat() ? primitiveArrayClass(ek) : Object[].class;
        Class<?> compCls =
                arrCreate.componentClass() != null ? arrCreate.componentClass() : Object.class;
        HirExpr setElem =
                HirExpr.Intrinsic.arrayOp(
                        LoweringTargets.ArrayOpKind.SET,
                        new HirExpr.VarRead(arrVar, arrMeta),
                        "$arrOut",
                        ek,
                        elemType,
                        arrCls,
                        compCls,
                        List.of(new HirExpr.VarRead(idxVar, intMeta), elemCall),
                        true,
                        ExprMeta.of(line, PrimitiveKind.NONE));

        HirExpr.CountedRangeLoop cr =
                new HirExpr.CountedRangeLoop(
                        new HirExpr.Const(0, intMeta),
                        new HirExpr.VarRead(lenVar, intMeta),
                        null,
                        false,
                        false,
                        PrimitiveKind.INT);
        LoweringTargets.ForLoopTarget forTarget =
                new LoweringTargets.ForLoopTarget(
                        LoweringTargets.ForKind.COUNTED_RANGE,
                        null,
                        PrimitiveKind.INT,
                        null,
                        -1,
                        null,
                        null,
                        null,
                        null,
                        null);
        HirExpr loop =
                new HirExpr.For(
                        null,
                        forTarget,
                        idxVar,
                        List.of(idxVar),
                        List.of(setElem),
                        -1,
                        null,
                        cr,
                        ExprMeta.of(line, PrimitiveKind.NONE));

        List<HirExpr> stmts = new ArrayList<>(5);
        List<HirVar> decls = new ArrayList<>(3);
        stmts.add(defVar(lenVar, lenExpr, intMeta));
        decls.add(lenVar);
        stmts.add(defVar(fnVar, fnExpr, refMeta));
        decls.add(fnVar);
        stmts.add(defVar(arrVar, newArr, arrMeta));
        decls.add(arrVar);
        stmts.add(loop);
        stmts.add(new HirExpr.VarRead(arrVar, meta.withKind(PrimitiveKind.NONE).withNonNull(true)));

        return new HirExpr.Block(stmts, false, NO_NAMES, decls, -1, meta);
    }

    private static HirExpr buildInitFnCall(
            HirBuilder builder,
            TypedExpr fnTyped,
            HirVar fnVar,
            HirVar idxVar,
            PrimitiveKind ek,
            int line,
            CallSite site) {
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        HirExpr idxRead = new HirExpr.VarRead(idxVar, intMeta);
        TypedExpr unwrapped = unwrapTransparent(fnTyped);
        if (unwrapped instanceof TypedExpr.Lambda lam) {
            TypedCallable targetFn = builder.tree.callable(lam.callableId());
            if (targetFn != null
                    && targetFn.params().size() == 1
                    && !targetFn.params().get(0).isRest()
                    && targetFn.params().get(0).defaultValue() == null
                    && targetFn.signature() != null) {
                Integer hirFnId = builder.functionIds.get(lam.callableId());
                if (hirFnId != null) {
                    PrimitiveKind pk0 =
                            builder.lowering.bindingKind(targetFn.params().get(0).binding());
                    HirExpr arg0 =
                            pk0 == PrimitiveKind.LONG
                                    ? HirExpr.Coerce.provenConvert(
                                            idxRead,
                                            PrimitiveKind.LONG,
                                            ExprMeta.of(line, PrimitiveKind.LONG))
                                    : idxRead;
                    PrimitiveKind retK = PrimitiveKind.of(targetFn.signature().result());
                    LoweringTargets.ArgumentBinding identity =
                            new LoweringTargets.ArgumentBinding(
                                    new int[] {0},
                                    1,
                                    false,
                                    0,
                                    -1,
                                    null,
                                    null,
                                    PrimitiveKind.NONE,
                                    null);
                    HirExpr direct =
                            HirExpr.Call.directBabble(
                                    new HirExpr.VarRead(fnVar, refMeta),
                                    hirFnId,
                                    null,
                                    List.of(arg0),
                                    identity,
                                    ExprMeta.of(line, retK));
                    return adaptToElemKind(direct, ek, line);
                }
            }
        }
        HirExpr dyn =
                HirExpr.Call.dynamic(
                        new HirExpr.VarRead(fnVar, refMeta),
                        List.of(new HirCallArg(null, idxRead, false)),
                        null,
                        null,
                        site,
                        ExprMeta.of(line, PrimitiveKind.NONE));
        return adaptToElemKind(dyn, ek, line);
    }

    private static HirExpr adaptToElemKind(HirExpr expr, PrimitiveKind target, int line) {
        PrimitiveKind from = expr.meta().kind();
        if (from == target || target == PrimitiveKind.NONE) {
            return expr;
        }
        if (from.isPrimitive() && target.isPrimitive()) {
            return HirExpr.Coerce.provenConvert(expr, target, ExprMeta.of(line, target));
        }
        return expr;
    }

    static HirExpr lowerSliceOp(
            HirBuilder builder,
            LoweringTargets.SliceOpTarget sliceOp,
            HirCallLowerer.SelectorView sel,
            List<TypedExpr.CallArg> args,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            List<HirExpr> defaultPosArgs,
            ExprMeta meta) {
        LoweringTargets.SliceOpKind kind = sliceOp.kind();
        HirArrayElementType elemType =
                HirArrayElementType.from(
                        sliceOp.elemKind(), null, false, 0, sliceOp.componentClass());
        int line = meta.line();
        if (kind == LoweringTargets.SliceOpKind.FILL_RANGE) {
            HirExpr recv = builder.lowerExpr(sel.receiver());
            TypedExpr[] bound = bindNamedArgs(args, new String[] {"value", "start", "end"});
            HirExpr valExpr = builder.lowerExpr(bound[0]);
            if (bound[1] == null && bound[2] == null) {
                return HirExpr.Intrinsic.sliceOp(
                        LoweringTargets.SliceOpKind.FILL_ALL,
                        recv,
                        sel.receiverText(),
                        sliceOp.elemKind(),
                        elemType,
                        sliceOp.arrayClass(),
                        sliceOp.componentClass(),
                        List.of(valExpr),
                        meta);
            }
            if (bound[2] != null) {
                HirExpr startExpr =
                        bound[1] != null
                                ? builder.lowerExpr(bound[1])
                                : new HirExpr.Const(0, ExprMeta.of(line, PrimitiveKind.INT));
                HirExpr endExpr = builder.lowerExpr(bound[2]);
                return HirExpr.Intrinsic.sliceOp(
                        LoweringTargets.SliceOpKind.FILL_RANGE,
                        recv,
                        sel.receiverText(),
                        sliceOp.elemKind(),
                        elemType,
                        sliceOp.arrayClass(),
                        sliceOp.componentClass(),
                        List.of(startExpr, endExpr, valExpr),
                        meta);
            }
            HirVar slVar = synthVar(builder, "$fillSl", PrimitiveKind.NONE);
            ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);
            HirExpr readSl = new HirExpr.VarRead(slVar, refMeta);
            HirExpr startExpr = builder.lowerExpr(bound[1]);
            HirExpr sizeExpr =
                    HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.SIZE,
                            readSl,
                            sel.receiverText(),
                            sliceOp.elemKind(),
                            elemType,
                            sliceOp.arrayClass(),
                            sliceOp.componentClass(),
                            List.of(),
                            ExprMeta.of(line, PrimitiveKind.INT));
            HirExpr fillOp =
                    HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.FILL_RANGE,
                            readSl,
                            sel.receiverText(),
                            sliceOp.elemKind(),
                            elemType,
                            sliceOp.arrayClass(),
                            sliceOp.componentClass(),
                            List.of(startExpr, sizeExpr, valExpr),
                            meta);
            return new HirExpr.Block(
                    List.of(defVar(slVar, recv, refMeta), fillOp),
                    false,
                    NO_NAMES,
                    List.of(slVar),
                    -1,
                    meta);
        }
        if (kind == LoweringTargets.SliceOpKind.COPY_TO) {
            HirExpr recv = builder.lowerExpr(sel.receiver());
            TypedExpr[] bound =
                    bindNamedArgs(args, new String[] {"dst", "dstOff", "srcOff", "len"});
            HirExpr dstExpr = builder.lowerExpr(bound[0]);
            HirExpr dstOffExpr =
                    bound[1] != null
                            ? builder.lowerExpr(bound[1])
                            : new HirExpr.Const(0, ExprMeta.of(line, PrimitiveKind.INT));
            HirExpr srcOffExpr =
                    bound[2] != null
                            ? builder.lowerExpr(bound[2])
                            : new HirExpr.Const(0, ExprMeta.of(line, PrimitiveKind.INT));
            if (bound[3] != null) {
                HirExpr lenExpr = builder.lowerExpr(bound[3]);
                return HirExpr.Intrinsic.sliceOp(
                        LoweringTargets.SliceOpKind.COPY_TO,
                        recv,
                        sel.receiverText(),
                        sliceOp.elemKind(),
                        elemType,
                        sliceOp.arrayClass(),
                        sliceOp.componentClass(),
                        List.of(dstExpr, dstOffExpr, srcOffExpr, lenExpr),
                        meta);
            }
            HirVar slVar = synthVar(builder, "$cpSl", PrimitiveKind.NONE);
            HirVar srcOffVar = synthVar(builder, "$cpSrcOff", PrimitiveKind.INT);
            ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);
            ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
            HirExpr readSl = new HirExpr.VarRead(slVar, refMeta);
            HirExpr readSrcOff = new HirExpr.VarRead(srcOffVar, intMeta);
            HirExpr sizeExpr =
                    HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.SIZE,
                            readSl,
                            sel.receiverText(),
                            sliceOp.elemKind(),
                            elemType,
                            sliceOp.arrayClass(),
                            sliceOp.componentClass(),
                            List.of(),
                            intMeta);
            HirExpr lenExpr =
                    bound[2] != null
                            ? new HirExpr.Binary(
                                    HirExpr.BinaryOp.SUB,
                                    sizeExpr,
                                    readSrcOff,
                                    "size",
                                    "srcOff",
                                    intMeta)
                            : sizeExpr;
            HirExpr cpOp =
                    HirExpr.Intrinsic.sliceOp(
                            LoweringTargets.SliceOpKind.COPY_TO,
                            readSl,
                            sel.receiverText(),
                            sliceOp.elemKind(),
                            elemType,
                            sliceOp.arrayClass(),
                            sliceOp.componentClass(),
                            List.of(dstExpr, dstOffExpr, readSrcOff, lenExpr),
                            meta);
            return new HirExpr.Block(
                    List.of(
                            defVar(slVar, recv, refMeta),
                            defVar(srcOffVar, srcOffExpr, intMeta),
                            cpOp),
                    false,
                    NO_NAMES,
                    List.of(slVar, srcOffVar),
                    -1,
                    meta);
        }
        return HirExpr.Intrinsic.sliceOp(
                kind,
                builder.lowerExpr(sel.receiver()),
                sel.receiverText(),
                sliceOp.elemKind(),
                elemType,
                sliceOp.arrayClass(),
                sliceOp.componentClass(),
                defaultPosArgs,
                meta);
    }

    static HirExpr lowerArrayOp(
            HirBuilder builder,
            LoweringTargets.ArrayOpTarget arrOp,
            HirCallLowerer.SelectorView sel,
            List<TypedExpr.CallArg> args,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            List<HirExpr> defaultPosArgs,
            ExprMeta meta) {
        LoweringTargets.ArrayOpKind kind = arrOp.kind();
        HirArrayElementType elemType =
                HirArrayElementType.from(arrOp.elemKind(), null, false, 0, arrOp.componentClass());
        int line = meta.line();
        if (kind == LoweringTargets.ArrayOpKind.FILL_RANGE) {
            HirExpr recv = builder.lowerExpr(sel.receiver());
            TypedExpr[] bound = bindNamedArgs(args, new String[] {"value", "start", "end"});
            HirExpr valExpr = builder.lowerExpr(bound[0]);
            if (bound[1] == null && bound[2] == null) {
                return HirExpr.Intrinsic.arrayOp(
                        LoweringTargets.ArrayOpKind.FILL_ALL,
                        recv,
                        sel.receiverText(),
                        arrOp.elemKind(),
                        elemType,
                        arrOp.arrayClass(),
                        arrOp.componentClass(),
                        List.of(valExpr),
                        meta);
            }
            if (bound[2] != null) {
                HirExpr startExpr =
                        bound[1] != null
                                ? builder.lowerExpr(bound[1])
                                : new HirExpr.Const(0, ExprMeta.of(line, PrimitiveKind.INT));
                HirExpr endExpr = builder.lowerExpr(bound[2]);
                return HirExpr.Intrinsic.arrayOp(
                        LoweringTargets.ArrayOpKind.FILL_RANGE,
                        recv,
                        sel.receiverText(),
                        arrOp.elemKind(),
                        elemType,
                        arrOp.arrayClass(),
                        arrOp.componentClass(),
                        List.of(startExpr, endExpr, valExpr),
                        meta);
            }
            // end omitted -> end = arr.size(); bind arr once to avoid double evaluation.
            HirVar arrVar = synthVar(builder, "$fillArr", PrimitiveKind.NONE);
            ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);
            HirExpr readArr = new HirExpr.VarRead(arrVar, refMeta);
            HirExpr startExpr = builder.lowerExpr(bound[1]);
            HirExpr sizeExpr =
                    HirExpr.Intrinsic.arrayOp(
                            LoweringTargets.ArrayOpKind.SIZE,
                            readArr,
                            sel.receiverText(),
                            arrOp.elemKind(),
                            elemType,
                            arrOp.arrayClass(),
                            arrOp.componentClass(),
                            List.of(),
                            ExprMeta.of(line, PrimitiveKind.INT));
            HirExpr fillOp =
                    HirExpr.Intrinsic.arrayOp(
                            LoweringTargets.ArrayOpKind.FILL_RANGE,
                            readArr,
                            sel.receiverText(),
                            arrOp.elemKind(),
                            elemType,
                            arrOp.arrayClass(),
                            arrOp.componentClass(),
                            List.of(startExpr, sizeExpr, valExpr),
                            meta);
            return new HirExpr.Block(
                    List.of(defVar(arrVar, recv, refMeta), fillOp),
                    false,
                    NO_NAMES,
                    List.of(arrVar),
                    -1,
                    meta);
        }
        if (kind == LoweringTargets.ArrayOpKind.COPY_OF
                || kind == LoweringTargets.ArrayOpKind.COPY_OF_STRICT) {
            HirExpr recv = builder.lowerExpr(sel.receiver());
            TypedExpr[] bound = bindNamedArgs(args, new String[] {"newLength"});
            if (bound[0] != null) {
                return HirExpr.Intrinsic.arrayOp(
                        kind,
                        recv,
                        sel.receiverText(),
                        arrOp.elemKind(),
                        elemType,
                        arrOp.arrayClass(),
                        arrOp.componentClass(),
                        List.of(builder.lowerExpr(bound[0])),
                        meta);
            }
            // 0-arg copyOf() -> exact length copy (always safe, never grows).
            HirVar arrVar = synthVar(builder, "$copySrc", PrimitiveKind.NONE);
            ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);
            HirExpr readArr = new HirExpr.VarRead(arrVar, refMeta);
            HirExpr sizeExpr =
                    HirExpr.Intrinsic.arrayOp(
                            LoweringTargets.ArrayOpKind.SIZE,
                            readArr,
                            sel.receiverText(),
                            arrOp.elemKind(),
                            elemType,
                            arrOp.arrayClass(),
                            arrOp.componentClass(),
                            List.of(),
                            ExprMeta.of(line, PrimitiveKind.INT));
            HirExpr copyOp =
                    HirExpr.Intrinsic.arrayOp(
                            LoweringTargets.ArrayOpKind.COPY_OF,
                            readArr,
                            sel.receiverText(),
                            arrOp.elemKind(),
                            elemType,
                            arrOp.arrayClass(),
                            arrOp.componentClass(),
                            List.of(sizeExpr),
                            meta);
            return new HirExpr.Block(
                    List.of(defVar(arrVar, recv, refMeta), copyOp),
                    false,
                    NO_NAMES,
                    List.of(arrVar),
                    -1,
                    meta);
        }
        if (kind == LoweringTargets.ArrayOpKind.COPY_TO) {
            HirExpr recv = builder.lowerExpr(sel.receiver());
            TypedExpr[] bound =
                    bindNamedArgs(args, new String[] {"dst", "dstOff", "srcOff", "len"});
            boolean dstMayBeSlice = !(Type.withoutNull(bound[0].type()) instanceof Type.Array);
            ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
            HirExpr dstExpr = builder.lowerExpr(bound[0]);
            HirExpr dstOffExpr =
                    bound[1] != null ? builder.lowerExpr(bound[1]) : new HirExpr.Const(0, intMeta);
            HirExpr srcOffExpr =
                    bound[2] != null ? builder.lowerExpr(bound[2]) : new HirExpr.Const(0, intMeta);
            if (bound[3] != null) {
                List<HirExpr> cpArgs =
                        List.of(dstExpr, dstOffExpr, srcOffExpr, builder.lowerExpr(bound[3]));
                return dstMayBeSlice
                        ? HirExpr.Intrinsic.sliceOp(
                                LoweringTargets.SliceOpKind.COPY_FROM_ARRAY,
                                recv,
                                sel.receiverText(),
                                arrOp.elemKind(),
                                elemType,
                                arrOp.arrayClass(),
                                arrOp.componentClass(),
                                cpArgs,
                                meta)
                        : HirExpr.Intrinsic.arrayOp(
                                LoweringTargets.ArrayOpKind.COPY_TO,
                                recv,
                                sel.receiverText(),
                                arrOp.elemKind(),
                                elemType,
                                arrOp.arrayClass(),
                                arrOp.componentClass(),
                                cpArgs,
                                meta);
            }
            // len omitted -> src.size() - srcOff; bind src and srcOff once.
            HirVar srcVar = synthVar(builder, "$ctSrc", PrimitiveKind.NONE);
            HirVar dstVar = synthVar(builder, "$ctDst", PrimitiveKind.NONE);
            HirVar dstOffVar = synthVar(builder, "$ctDstOff", PrimitiveKind.INT);
            HirVar srcOffVar = synthVar(builder, "$ctSrcOff", PrimitiveKind.INT);
            ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);
            HirExpr readSrc = new HirExpr.VarRead(srcVar, refMeta);
            HirExpr srcSize =
                    HirExpr.Intrinsic.arrayOp(
                            LoweringTargets.ArrayOpKind.SIZE,
                            readSrc,
                            sel.receiverText(),
                            arrOp.elemKind(),
                            elemType,
                            arrOp.arrayClass(),
                            arrOp.componentClass(),
                            List.of(),
                            intMeta);
            HirExpr lenExpr =
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.SUB,
                            srcSize,
                            new HirExpr.VarRead(srcOffVar, intMeta),
                            "size",
                            "srcOff",
                            intMeta);
            List<HirExpr> cpArgs =
                    List.of(
                            new HirExpr.VarRead(dstVar, refMeta),
                            new HirExpr.VarRead(dstOffVar, intMeta),
                            new HirExpr.VarRead(srcOffVar, intMeta),
                            lenExpr);
            HirExpr copyOp =
                    dstMayBeSlice
                            ? HirExpr.Intrinsic.sliceOp(
                                    LoweringTargets.SliceOpKind.COPY_FROM_ARRAY,
                                    readSrc,
                                    sel.receiverText(),
                                    arrOp.elemKind(),
                                    elemType,
                                    arrOp.arrayClass(),
                                    arrOp.componentClass(),
                                    cpArgs,
                                    meta)
                            : HirExpr.Intrinsic.arrayOp(
                                    LoweringTargets.ArrayOpKind.COPY_TO,
                                    readSrc,
                                    sel.receiverText(),
                                    arrOp.elemKind(),
                                    elemType,
                                    arrOp.arrayClass(),
                                    arrOp.componentClass(),
                                    cpArgs,
                                    meta);
            return new HirExpr.Block(
                    List.of(
                            defVar(srcVar, recv, refMeta),
                            defVar(dstVar, dstExpr, refMeta),
                            defVar(dstOffVar, dstOffExpr, intMeta),
                            defVar(srcOffVar, srcOffExpr, intMeta),
                            copyOp),
                    false,
                    NO_NAMES,
                    List.of(srcVar, dstVar, dstOffVar, srcOffVar),
                    -1,
                    meta);
        }
        return HirExpr.Intrinsic.arrayOp(
                kind,
                builder.lowerExpr(sel.receiver()),
                sel.receiverText(),
                arrOp.elemKind(),
                elemType,
                arrOp.arrayClass(),
                arrOp.componentClass(),
                defaultPosArgs,
                meta);
    }

    private static HirExpr.Def defVar(HirVar v, HirExpr value, ExprMeta meta) {
        return new HirExpr.Def(v.name(), LEXICAL_DEF, v, value, meta);
    }

    private static TypedExpr[] bindNamedArgs(List<TypedExpr.CallArg> args, String[] paramNames) {
        TypedExpr[] out = new TypedExpr[paramNames.length];
        int pos = 0;
        for (TypedExpr.CallArg arg : args) {
            if (arg.namedParam() != null) {
                for (int i = 0; i < paramNames.length; i++) {
                    if (paramNames[i].equals(arg.namedParam())) {
                        out[i] = arg.expr();
                        break;
                    }
                }
            } else if (pos < out.length) {
                out[pos++] = arg.expr();
            }
        }
        return out;
    }

    private static TypedExpr unwrapTransparent(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur instanceof TypedExpr.Block b
                && b.statements().size() == 1
                && !b.opensScope()
                && !b.isNamespaceScope()) {
            cur = b.statements().get(0);
        }
        return cur;
    }

    private static HirVar synthVar(HirBuilder builder, String name, PrimitiveKind kind) {
        return synthVar(builder, name, kind, null);
    }

    private static HirVar synthVar(
            HirBuilder builder, String name, PrimitiveKind kind, String refInternalName) {
        int ownerId =
                builder.currentCallableId > 0
                        ? builder.functionIds.getOrDefault(builder.currentCallableId, 0)
                        : 0;
        return new HirVar(
                builder.nextVarId++,
                name,
                VariableKind.DEFINITION,
                ownerId,
                kind,
                false,
                true,
                false,
                true,
                false,
                false,
                refInternalName);
    }

    static HirExpr tryLowerListRemoveAt(
            HirBuilder builder,
            HirCallLowerer.SelectorView sel,
            List<TypedExpr.CallArg> args,
            ExprMeta meta) {
        if (!"removeAt".equals(sel.methodName()) || args.size() != 1) {
            return null;
        }
        Type rt = sel.receiver().type();
        if (!(rt instanceof JavaInstanceType ji)
                || !java.util.List.class.isAssignableFrom(ji.type())
                || hasJavaMethod(ji.type(), "removeAt", 0)) {
            return null;
        }
        TypedExpr[] bound = bindNamedArgs(args, new String[] {"index"});
        if (bound[0] == null) {
            return null;
        }
        HirExpr recvExpr = builder.lowerExpr(sel.receiver());
        HirExpr idxExpr = builder.lowerExpr(bound[0]);
        HirExpr call =
                HirExpr.Call.javaMethod(
                        recvExpr,
                        sel.receiverText(),
                        meta.line(),
                        false,
                        LIST_REMOVE_AT_TARGET,
                        List.of(idxExpr),
                        meta.withKind(PrimitiveKind.NONE));
        return meta.kind().isPrimitive() ? HirExpr.Coerce.convert(call, meta.kind(), meta) : call;
    }

    private static final LoweringTargets.JavaCallTarget LIST_GET_TARGET =
            resolveListMethod("get", int.class);
    private static final LoweringTargets.JavaCallTarget LIST_SET_TARGET =
            resolveListMethod("set", int.class, Object.class);
    private static final LoweringTargets.JavaCallTarget LIST_REMOVE_AT_TARGET =
            resolveListMethod("remove", int.class);
    private static final LoweringTargets.JavaCallTarget LIST_SIZE_TARGET =
            resolveListMethod("size");
    private static final LoweringTargets.JavaCallTarget LIST_ADD_TARGET =
            resolveListMethod("add", Object.class);
    private static final LoweringTargets.JavaCallTarget LIST_SUBLIST_TARGET =
            resolveListMethod("subList", int.class, int.class);

    private static LoweringTargets.JavaCallTarget resolveListMethod(
            String name, Class<?>... params) {
        try {
            return new LoweringTargets.JavaCallTarget(
                    java.util.List.class.getMethod(name, params), false, false);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Lowers {@code recv.at(idx) = rhs} and {@code recv.at(idx) op= rhs} ({@code BIP077-D4}) into a
     * single-evaluation block that binds {@code recv} and {@code idx} once, reads the element
     * before evaluating {@code rhs} on compound updates, writes back via {@link HirExpr.ArrayOp}
     * ({@code array}) or {@link HirCallTarget.JavaMethod} ({@code list}), and returns the stored
     * value.
     */
    static HirExpr lowerIndexWrite(HirBuilder builder, TypedExpr.IndexWrite iw) {
        Type recvCheck = Type.withoutNull(iw.receiver().type());
        if (iw.indices().size() > 1
                || (recvCheck instanceof Type.Array a && !a.isRank1())
                || (recvCheck instanceof Type.Slice s && !s.isRank1())) {
            return NdSeqHirBuilder.lowerMultiIndexWrite(builder, iw);
        }
        int line = iw.span().line();
        Type recvType = Type.withoutNull(iw.receiver().type());
        Type elemType = iw.elemType() != null ? iw.elemType() : iw.type();
        HirFlagSetMeta elemFsMeta = FlagSetHirBuilder.metaFor(builder, elemType);
        HirFlagSetMeta resFsMeta = FlagSetHirBuilder.metaFor(builder, iw.type());
        PrimitiveKind elemKind = PrimitiveKind.storageOf(elemType);
        PrimitiveKind resKind = PrimitiveKind.storageOf(iw.type());
        String recvText = builder.tree.textOf(iw.receiverSpan());

        HirExpr recvExpr = builder.lowerExpr(iw.receiver());
        HirExpr idxExpr = builder.lowerExpr(iw.index());
        HirExpr rhsExpr = builder.wrapJavaSam(builder.lowerExpr(iw.rhs()), iw.nodeId());
        if (iw.compoundOp() != null && elemFsMeta != null) {
            rhsExpr =
                    FlagSetHirBuilder.adaptCompoundRhs(builder, elemType, iw.rhs(), rhsExpr, line);
        }

        HirVar recvVar =
                synthVar(
                        builder,
                        "$atRecv",
                        PrimitiveKind.NONE,
                        HirBuilder.jvmRefInternalName(recvType, PrimitiveKind.NONE));
        HirVar idxVar = synthVar(builder, "$atIdx", PrimitiveKind.INT);

        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT);
        ExprMeta recvMeta = ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);
        ExprMeta elemMeta = ExprMeta.of(line, elemKind).withFlagSet(elemFsMeta);
        ExprMeta rawReadMeta =
                elemFsMeta != null ? ExprMeta.of(line, PrimitiveKind.NONE) : elemMeta;
        ExprMeta resMeta = builder.metaOf(iw);

        LoweringTargets.DefTarget lex = LEXICAL_DEF;

        List<HirVar> decls = new ArrayList<>(4);
        List<HirExpr> stmts = new ArrayList<>(6);
        decls.add(recvVar);
        stmts.add(new HirExpr.Def("$atRecv", lex, recvVar, recvExpr, recvMeta));
        decls.add(idxVar);
        stmts.add(new HirExpr.Def("$atIdx", lex, idxVar, idxExpr, intMeta));

        boolean isArray = recvType instanceof Type.Array;
        boolean isSlice = recvType instanceof Type.Slice;
        Type.Array arrType = isArray ? (Type.Array) recvType : null;
        Type.Slice sliceType = isSlice ? (Type.Slice) recvType : null;
        PrimitiveKind arrElemKind =
                arrType != null
                        ? PrimitiveKind.of(arrType.element())
                        : (sliceType != null
                                ? PrimitiveKind.of(sliceType.element())
                                : PrimitiveKind.of(elemType));
        Class<?> arrCls =
                arrElemKind.isPrimitive() && !arrElemKind.isHalfFloat()
                        ? primitiveArrayClass(arrElemKind)
                        : Object[].class;
        Class<?> compCls =
                arrElemKind.isPrimitive() && !arrElemKind.isHalfFloat()
                        ? arrCls.getComponentType()
                        : Object.class;
        HirArrayElementType hirElemType =
                (arrType != null || sliceType != null)
                        ? HirArrayElementType.from(arrElemKind, null, false, 0, compCls)
                        : null;

        HirExpr storedExpr;
        if (iw.compoundOp() == null) {
            storedExpr = rhsExpr;
        } else {
            HirVar curVar =
                    new HirVar(
                            builder.nextVarId++,
                            "$atCur",
                            VariableKind.DEFINITION,
                            builder.currentCallableId > 0
                                    ? builder.functionIds.getOrDefault(builder.currentCallableId, 0)
                                    : 0,
                            elemKind,
                            false,
                            true,
                            false,
                            true,
                            false,
                            false,
                            HirBuilder.jvmRefInternalName(elemType, elemKind),
                            elemFsMeta);
            decls.add(curVar);
            HirExpr readExpr =
                    isArray
                            ? HirExpr.Intrinsic.arrayOp(
                                    LoweringTargets.ArrayOpKind.GET,
                                    new HirExpr.VarRead(recvVar, recvMeta),
                                    recvText,
                                    arrElemKind,
                                    hirElemType,
                                    arrCls,
                                    compCls,
                                    List.of(new HirExpr.VarRead(idxVar, intMeta)),
                                    true,
                                    rawReadMeta)
                            : (isSlice
                                    ? HirExpr.Intrinsic.sliceOp(
                                            LoweringTargets.SliceOpKind.GET,
                                            new HirExpr.VarRead(recvVar, recvMeta),
                                            recvText,
                                            arrElemKind,
                                            hirElemType,
                                            arrCls,
                                            compCls,
                                            List.of(new HirExpr.VarRead(idxVar, intMeta)),
                                            rawReadMeta)
                                    : HirExpr.Call.javaMethod(
                                            new HirExpr.VarRead(recvVar, recvMeta),
                                            recvText,
                                            line,
                                            false,
                                            LIST_GET_TARGET,
                                            List.of(new HirExpr.VarRead(idxVar, intMeta)),
                                            rawReadMeta));
            if (elemFsMeta != null) {
                readExpr = HirExpr.Coerce.unboxFlagSet(readExpr, elemFsMeta, elemMeta);
            }
            stmts.add(new HirExpr.Def("$atCur", lex, curVar, readExpr, elemMeta));
            HirExpr curRead = new HirExpr.VarRead(curVar, elemMeta);
            org.babblelang.analysis.model.TensorCallPlan tp =
                    builder.lowering.tensorPlan(iw.nodeId());
            if (tp != null) {
                storedExpr =
                        HirExpr.Intrinsic.tensorOp(
                                tp, curRead, List.of(), List.of(rhsExpr), false, resMeta);
            } else {
                storedExpr =
                        new HirExpr.Binary(
                                compoundBinaryOp(iw.compoundOp()),
                                curRead,
                                rhsExpr,
                                recvText + ".at(...)",
                                builder.tree.textOf(iw.valueSpan()),
                                resMeta);
            }
        }

        HirVar valVar =
                new HirVar(
                        builder.nextVarId++,
                        "$atVal",
                        VariableKind.DEFINITION,
                        builder.currentCallableId > 0
                                ? builder.functionIds.getOrDefault(builder.currentCallableId, 0)
                                : 0,
                        resKind,
                        false,
                        true,
                        false,
                        true,
                        false,
                        false,
                        HirBuilder.jvmRefInternalName(iw.type(), resKind),
                        resFsMeta);
        decls.add(valVar);
        stmts.add(new HirExpr.Def("$atVal", lex, valVar, storedExpr, resMeta));

        HirExpr valForContainer = new HirExpr.VarRead(valVar, resMeta);
        if (resFsMeta != null) {
            valForContainer =
                    HirExpr.Coerce.boxFlagSet(
                            valForContainer, resFsMeta, ExprMeta.of(line, PrimitiveKind.NONE));
        }

        HirExpr writeExpr =
                isArray
                        ? HirExpr.Intrinsic.arrayOp(
                                LoweringTargets.ArrayOpKind.SET,
                                new HirExpr.VarRead(recvVar, recvMeta),
                                recvText,
                                arrElemKind,
                                hirElemType,
                                arrCls,
                                compCls,
                                List.of(new HirExpr.VarRead(idxVar, intMeta), valForContainer),
                                true,
                                ExprMeta.of(line, PrimitiveKind.NONE))
                        : (isSlice
                                ? HirExpr.Intrinsic.sliceOp(
                                        LoweringTargets.SliceOpKind.SET,
                                        new HirExpr.VarRead(recvVar, recvMeta),
                                        recvText,
                                        arrElemKind,
                                        hirElemType,
                                        arrCls,
                                        compCls,
                                        List.of(
                                                new HirExpr.VarRead(idxVar, intMeta),
                                                valForContainer),
                                        ExprMeta.of(line, PrimitiveKind.NONE))
                                : HirExpr.Call.javaMethod(
                                        new HirExpr.VarRead(recvVar, recvMeta),
                                        recvText,
                                        line,
                                        false,
                                        LIST_SET_TARGET,
                                        List.of(
                                                new HirExpr.VarRead(idxVar, intMeta),
                                                valForContainer),
                                        ExprMeta.of(line, PrimitiveKind.NONE)));
        stmts.add(writeExpr);
        stmts.add(new HirExpr.VarRead(valVar, resMeta));
        return new HirExpr.Block(stmts, false, new String[0], decls, -1, resMeta);
    }

    static HirExpr.BinaryOp compoundBinaryOp(String op) {
        return switch (op) {
            case "+" -> HirExpr.BinaryOp.ADD;
            case "-" -> HirExpr.BinaryOp.SUB;
            case "*" -> HirExpr.BinaryOp.MUL;
            case "/" -> HirExpr.BinaryOp.DIV;
            case "//" -> HirExpr.BinaryOp.FLOOR_DIV;
            case "%" -> HirExpr.BinaryOp.MOD;
            case "<<" -> HirExpr.BinaryOp.SHL;
            case ">>" -> HirExpr.BinaryOp.SHR;
            case ">>>" -> HirExpr.BinaryOp.USHR;
            case "&" -> HirExpr.BinaryOp.BIT_AND;
            case "^" -> HirExpr.BinaryOp.BIT_XOR;
            case "|" -> HirExpr.BinaryOp.BIT_OR;
            default -> throw new IllegalStateException("Unsupported compound op: " + op);
        };
    }

    private static Class<?> primitiveArrayClass(PrimitiveKind k) {
        return switch (k) {
            case BYTE -> byte[].class;
            case SHORT -> short[].class;
            case INT -> int[].class;
            case LONG -> long[].class;
            case FLOAT -> float[].class;
            case DOUBLE -> double[].class;
            case BOOL -> boolean[].class;
            case CHAR -> char[].class;
            default -> Object[].class;
        };
    }
}
