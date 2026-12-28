package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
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
 * HIR lowering for synthetic {@code map.getOrBuild(key, builder)} and {@code map.getOrFill(key,
 * builder)} on {@code java.util.Map} ({@code map}, {@code sortedmap}, and subclasses).
 *
 * <p>Lowers directly into standard HIR ({@code Map.get}, {@code If}, {@code DirectBabbleCall} /
 * {@code DynamicCall}, and conditional {@code Map.put} for {@code getOrFill}) so JVM, WasmGC, and
 * `-O1`/`-O2` inlining all work uniformly with zero extra backend or runtime helpers.
 */
final class HirMapCallLowerer {
    private static final LoweringTargets.DefTarget LEXICAL_DEF =
            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);
    private static final String[] NO_NAMES = new String[0];

    private static final LoweringTargets.JavaCallTarget MAP_GET_TARGET =
            resolveMapMethod("get", Object.class);

    private HirMapCallLowerer() {}

    private static LoweringTargets.JavaCallTarget resolveMapMethod(
            String name, Class<?>... params) {
        try {
            return new LoweringTargets.JavaCallTarget(
                    java.util.Map.class.getMethod(name, params), false, true);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    static HirExpr tryLowerMapLookup(
            HirBuilder builder,
            int nodeId,
            HirCallLowerer.SelectorView sel,
            List<TypedExpr.CallArg> args,
            CallSite site,
            ExprMeta meta) {
        if (sel == null || args.size() != 2) {
            return null;
        }
        String mName = sel.methodName();
        boolean fill;
        if ("getOrBuild".equals(mName)) {
            fill = false;
        } else if ("getOrFill".equals(mName)) {
            fill = true;
        } else {
            return null;
        }
        Type baseRecv = Type.withoutNull(sel.receiver().type());
        boolean eligible =
                (baseRecv instanceof JavaInstanceType ji
                                && java.util.Map.class.isAssignableFrom(ji.type())
                                && !hasJavaMethod(ji.type(), mName))
                        || (baseRecv instanceof InstanceType inst
                                && inst.descriptor().findMember(mName) == null
                                && inst.descriptor()
                                        .allOpenCollectionSpecs()
                                        .contains(OpenCollectionSpec.MAP));
        if (!eligible) {
            return null;
        }
        TypedExpr keyTyped;
        TypedExpr fnTyped;
        boolean fnFirstInSource;
        if ("builder".equals(args.get(0).namedParam()) || "key".equals(args.get(1).namedParam())) {
            fnTyped = args.get(0).expr();
            keyTyped = args.get(1).expr();
            fnFirstInSource = true;
        } else {
            keyTyped = args.get(0).expr();
            fnTyped = args.get(1).expr();
            fnFirstInSource = false;
        }

        boolean passesKey = resolvePassesKey(builder, nodeId, fnTyped);
        int line = meta.line();
        PrimitiveKind resKind = meta.kind();
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta mapMeta = refMeta.withNonNull(true);

        HirExpr recvExpr = builder.lowerExpr(sel.receiver());
        HirVar mapVar = synthVar(builder, "$mgMap", PrimitiveKind.NONE);

        HirExpr inner =
                buildLookupBody(
                        builder,
                        mapVar,
                        keyTyped,
                        fnTyped,
                        fnFirstInSource,
                        passesKey,
                        fill,
                        resKind,
                        line,
                        site,
                        meta);

        if (sel.safeNull()) {
            HirExpr isNull =
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.EQ,
                            new HirExpr.VarRead(mapVar, refMeta),
                            new HirExpr.Const(null, refMeta),
                            "$mgMap",
                            "null",
                            ExprMeta.of(line, PrimitiveKind.BOOL));
            HirExpr guarded = new HirExpr.If(isNull, new HirExpr.Const(null, refMeta), inner, meta);
            return new HirExpr.Block(
                    List.of(defVar(mapVar, recvExpr, refMeta), guarded),
                    false,
                    NO_NAMES,
                    List.of(mapVar),
                    -1,
                    meta);
        }

        return new HirExpr.Block(
                List.of(defVar(mapVar, recvExpr, mapMeta), inner),
                false,
                NO_NAMES,
                List.of(mapVar),
                -1,
                meta);
    }

    private static HirExpr buildLookupBody(
            HirBuilder builder,
            HirVar mapVar,
            TypedExpr keyTyped,
            TypedExpr fnTyped,
            boolean fnFirstInSource,
            boolean passesKey,
            boolean fill,
            PrimitiveKind resKind,
            int line,
            CallSite site,
            ExprMeta meta) {
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta mapMeta = refMeta.withNonNull(true);
        ExprMeta resMeta = ExprMeta.of(line, resKind);

        HirExpr keyExpr = builder.lowerExpr(keyTyped);
        HirExpr fnExpr = builder.lowerExpr(fnTyped);
        HirVar keyVar = synthVar(builder, "$mgKey", keyExpr.meta().kind());
        HirVar fnVar = synthVar(builder, "$mgFn", PrimitiveKind.NONE);

        if (fill) {
            HirExpr fillCall =
                    HirExpr.Call.coreCollection(
                            passesKey ? "map$fill1" : "map$fill0",
                            List.of(
                                    new HirCallArg(
                                            null, new HirExpr.VarRead(mapVar, mapMeta), false),
                                    new HirCallArg(
                                            null,
                                            new HirExpr.VarRead(keyVar, keyExpr.meta()),
                                            false),
                                    new HirCallArg(
                                            null, new HirExpr.VarRead(fnVar, refMeta), false)),
                            refMeta);
            HirExpr resExpr =
                    resKind.isPrimitive()
                            ? HirExpr.Coerce.convert(fillCall, resKind, meta)
                            : fillCall;
            List<HirExpr> stmts = new ArrayList<>(3);
            List<HirVar> decls = new ArrayList<>(2);
            if (fnFirstInSource) {
                stmts.add(defVar(fnVar, fnExpr, refMeta));
                decls.add(fnVar);
                stmts.add(defVar(keyVar, keyExpr, keyExpr.meta()));
                decls.add(keyVar);
            } else {
                stmts.add(defVar(keyVar, keyExpr, keyExpr.meta()));
                decls.add(keyVar);
                stmts.add(defVar(fnVar, fnExpr, refMeta));
                decls.add(fnVar);
            }
            stmts.add(resExpr);
            return new HirExpr.Block(stmts, false, NO_NAMES, decls, -1, meta);
        }

        HirVar valVar = synthVar(builder, "$mgVal", PrimitiveKind.NONE);

        HirExpr getCall =
                HirExpr.Call.javaMethod(
                        new HirExpr.VarRead(mapVar, mapMeta),
                        "$mgMap",
                        line,
                        false,
                        MAP_GET_TARGET,
                        List.of(new HirExpr.VarRead(keyVar, keyExpr.meta())),
                        refMeta);

        HirExpr isPresent =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.NEQ,
                        new HirExpr.VarRead(valVar, refMeta),
                        new HirExpr.Const(null, refMeta),
                        "$mgVal",
                        "null",
                        ExprMeta.of(line, PrimitiveKind.BOOL));

        HirExpr hitExpr =
                resKind.isPrimitive()
                        ? HirExpr.Coerce.convert(
                                new HirExpr.VarRead(valVar, refMeta), resKind, resMeta)
                        : new HirExpr.VarRead(valVar, meta);

        HirExpr rawBuilderCall =
                buildBuilderCall(
                        builder,
                        fnTyped,
                        fnVar,
                        keyVar,
                        keyExpr.meta(),
                        passesKey,
                        resKind,
                        line,
                        site);

        HirExpr branch = new HirExpr.If(isPresent, hitExpr, rawBuilderCall, meta);
        List<HirExpr> stmts = new ArrayList<>(4);
        List<HirVar> decls = new ArrayList<>(3);
        if (fnFirstInSource) {
            stmts.add(defVar(fnVar, fnExpr, refMeta));
            decls.add(fnVar);
            stmts.add(defVar(keyVar, keyExpr, keyExpr.meta()));
            decls.add(keyVar);
        } else {
            stmts.add(defVar(keyVar, keyExpr, keyExpr.meta()));
            decls.add(keyVar);
            stmts.add(defVar(fnVar, fnExpr, refMeta));
            decls.add(fnVar);
        }
        stmts.add(defVar(valVar, getCall, refMeta));
        decls.add(valVar);
        stmts.add(branch);
        return new HirExpr.Block(stmts, false, NO_NAMES, decls, -1, meta);
    }

    private static HirExpr buildBuilderCall(
            HirBuilder builder,
            TypedExpr fnTyped,
            HirVar fnVar,
            HirVar keyVar,
            ExprMeta keyMeta,
            boolean passesKey,
            PrimitiveKind targetKind,
            int line,
            CallSite site) {
        ExprMeta refMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        TypedExpr unwrapped = unwrapTransparent(fnTyped);
        int expectedArity = passesKey ? 1 : 0;
        if (unwrapped instanceof TypedExpr.Lambda lam) {
            TypedCallable targetFn = builder.tree.callable(lam.callableId());
            if (targetFn != null
                    && targetFn.params().size() == expectedArity
                    && (expectedArity == 0
                            || (!targetFn.params().get(0).isRest()
                                    && targetFn.params().get(0).defaultValue() == null))
                    && targetFn.signature() != null) {
                Integer hirFnId = builder.functionIds.get(lam.callableId());
                if (hirFnId != null) {
                    List<HirExpr> callArgs;
                    LoweringTargets.ArgumentBinding binding;
                    if (passesKey) {
                        PrimitiveKind pk0 =
                                builder.lowering.bindingKind(targetFn.params().get(0).binding());
                        HirExpr keyArg =
                                adaptToKind(new HirExpr.VarRead(keyVar, keyMeta), pk0, line);
                        callArgs = List.of(keyArg);
                        binding =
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
                    } else {
                        callArgs = List.of();
                        binding =
                                new LoweringTargets.ArgumentBinding(
                                        new int[0],
                                        0,
                                        false,
                                        0,
                                        -1,
                                        null,
                                        null,
                                        PrimitiveKind.NONE,
                                        null);
                    }
                    PrimitiveKind retK = PrimitiveKind.of(targetFn.signature().result());
                    HirExpr direct =
                            HirExpr.Call.directBabble(
                                    new HirExpr.VarRead(fnVar, refMeta),
                                    hirFnId,
                                    null,
                                    callArgs,
                                    binding,
                                    ExprMeta.of(line, retK));
                    return adaptToKind(direct, targetKind, line);
                }
            }
        }
        List<HirCallArg> dynArgs =
                passesKey
                        ? List.of(new HirCallArg(null, new HirExpr.VarRead(keyVar, keyMeta), false))
                        : List.of();
        HirExpr dyn =
                HirExpr.Call.dynamic(
                        new HirExpr.VarRead(fnVar, refMeta),
                        dynArgs,
                        null,
                        null,
                        site,
                        ExprMeta.of(line, PrimitiveKind.NONE));
        return adaptToKind(dyn, targetKind, line);
    }

    private static HirExpr adaptToKind(HirExpr expr, PrimitiveKind target, int line) {
        PrimitiveKind from = expr.meta().kind();
        if (from == target || target == PrimitiveKind.NONE) {
            return expr;
        }
        if (from.isPrimitive() && target.isPrimitive()) {
            return HirExpr.Coerce.provenConvert(expr, target, ExprMeta.of(line, target));
        }
        return HirExpr.Coerce.convert(expr, target, ExprMeta.of(line, target));
    }

    private static boolean resolvePassesKey(HirBuilder builder, int nodeId, TypedExpr fnTyped) {
        org.babblelang.analysis.typed.TypedLoweringData.OverloadDispatchTarget ov =
                builder.lowering.overloadDispatch(nodeId);
        if (ov != null && !ov.isSplit() && ov.direct() != null) {
            return ov.direct().altIndex() == 1;
        }
        return fnTyped.type() instanceof FunctionType tf && tf.parameters().size() == 1;
    }

    private static boolean hasJavaMethod(Class<?> cls, String name) {
        for (java.lang.reflect.Method m : cls.getMethods()) {
            if (name.equals(m.getName())) {
                return true;
            }
        }
        return false;
    }

    private static TypedExpr unwrapTransparent(TypedExpr expr) {
        return org.babblelang.analysis.typed.StructuredFlow.unwrapTransparent(expr);
    }

    private static HirExpr.Def defVar(HirVar v, HirExpr init, ExprMeta meta) {
        return new HirExpr.Def(v.name(), LEXICAL_DEF, v, init, meta);
    }

    private static HirVar synthVar(HirBuilder builder, String name, PrimitiveKind kind) {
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
                null);
    }
}
