package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets.ArrayOpKind;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirExpr.BinaryOp;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;

/**
 * {@code -O2} HIR idiom-recognition pass ({@code BIP064-I4}, {@code BIP064-D6}):
 *
 * <ol>
 *   <li><b>Overlap-safe bulk {@code ArrayOpKind.FILL} and {@code ArrayOpKind.COPY}</b>: recognizes
 *       canonical forward counted {@code while} and {@code for} loops writing {@code arr.set(off +
 *       i, val)} or {@code dst.set(dstOff + i, src.get(srcOff + i))} over matching primitive or
 *       non-interface reference arrays.
 *   <li><b>Little-endian {@code byte[]} multi-byte load &amp; store fusion</b> (delegated to {@link
 *       HirLittleEndianFusion}): fuses 2-, 4-, and 8-byte little-endian byte-assembly trees into
 *       {@code GET_U16_LE}, {@code GET_I32_LE}, and {@code GET_I64_LE}, and fuses consecutive 2-,
 *       4-, and 8-byte little-endian byte stores into {@code SET_I16_LE}, {@code SET_I32_LE}, and
 *       {@code SET_I64_LE}.
 * </ol>
 */
public final class HirArrayIdiomPass implements HirPass {
    @Override
    public String name() {
        return "HirArrayIdiom";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        int[] rewrites = {0};
        Set<Integer> capturedIds = collectCapturedVarIds(module);
        HirModule out =
                HirRewriter.rewriteModule(
                        module,
                        (ownerId, fnId, stmts) ->
                                rewriteStatements(stmts, Map.of(), capturedIds, rewrites, true),
                        null,
                        module::nextVarId);
        return rewrites[0] == 0 ? Result.unchanged(module) : new Result(out, rewrites[0]);
    }

    private static Set<Integer> collectCapturedVarIds(HirModule module) {
        Set<Integer> ids = new HashSet<>();
        for (HirFunction fn : module.functions().values()) {
            for (HirVar v : fn.capturedVars()) {
                ids.add(v.id());
            }
        }
        for (HirClass cls : module.classes().values()) {
            for (HirVar v : cls.capturedVars()) {
                ids.add(v.id());
            }
        }
        return ids;
    }

    // ---------------------------------------------------------------- statement & expression walk

    private static List<HirExpr> rewriteStatements(
            List<HirExpr> stmts,
            Map<Integer, HirExpr> outerImmutableDefs,
            Set<Integer> capturedIds,
            int[] rewrites,
            boolean tailValueUsed) {
        if (stmts.isEmpty()) {
            return stmts;
        }
        Map<Integer, HirExpr> localDefs =
                outerImmutableDefs.isEmpty() ? new HashMap<>() : new HashMap<>(outerImmutableDefs);
        Set<Integer> declaredInList = new HashSet<>();
        List<HirExpr> firstPass = null;
        int lastIdx = stmts.size() - 1;
        for (int i = 0; i < stmts.size(); i++) {
            HirExpr orig = stmts.get(i);
            if (orig instanceof HirExpr.Def d && d.var() != null) {
                declaredInList.add(d.var().id());
            }
            HirExpr rw =
                    rewriteExpr(
                            orig, localDefs, capturedIds, rewrites, tailValueUsed && i == lastIdx);
            if (rw != orig && firstPass == null) {
                firstPass = new ArrayList<>(stmts.size());
                for (int j = 0; j < i; j++) {
                    firstPass.add(stmts.get(j));
                }
            }
            if (firstPass != null) {
                firstPass.add(rw);
            }
            if (rw instanceof HirExpr.Def d
                    && d.var() != null
                    && !d.var().mutable()
                    && !d.var().cell()
                    && !capturedIds.contains(d.var().id())
                    && d.value() != null
                    && isRepeatablePureScalar(d.value())) {
                localDefs.put(d.var().id(), d.value());
            }
        }
        List<HirExpr> cur = firstPass != null ? firstPass : stmts;
        return fuseStatementSequences(
                cur, declaredInList, localDefs, capturedIds, rewrites, tailValueUsed);
    }

    private static HirExpr rewriteExpr(
            HirExpr expr,
            Map<Integer, HirExpr> immutableDefs,
            Set<Integer> capturedIds,
            int[] rewrites,
            boolean valueUsed) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return expr;
        }
        if (expr instanceof HirExpr.Block b) {
            List<HirExpr> ns =
                    rewriteStatements(
                            b.statements(), immutableDefs, capturedIds, rewrites, valueUsed);
            HirExpr.Block nb =
                    ns == b.statements()
                            ? b
                            : new HirExpr.Block(
                                    ns,
                                    b.opensNamespaceScope(),
                                    b.declaredNames(),
                                    b.declaredVars(),
                                    b.innerWideningRank(),
                                    b.meta());
            if (nb.statements().size() == 1
                    && !nb.opensNamespaceScope()
                    && nb.innerWideningRank() < 0
                    && nb.meta().wideningRank() < 0
                    && nb.meta().checkedType() == null
                    && HirMatchers.asArrayOp(nb.statements().get(0)) != null) {
                return nb.statements().get(0);
            }
            return nb;
        }
        if (expr instanceof HirExpr.For f) {
            HirExpr curFor =
                    HirRewriter.rewriteChildren(
                            f,
                            child ->
                                    rewriteExpr(child, immutableDefs, capturedIds, rewrites, true));
            if (curFor instanceof HirExpr.For cf) {
                List<HirExpr> nBody =
                        rewriteStatements(cf.body(), immutableDefs, capturedIds, rewrites, false);
                HirExpr.For nf =
                        nBody == cf.body()
                                ? cf
                                : new HirExpr.For(
                                        cf.iterable(),
                                        cf.target(),
                                        cf.loopVar(),
                                        cf.bodyDeclaredVars(),
                                        nBody,
                                        cf.bodyWideningRank(),
                                        cf.elemSamTarget(),
                                        cf.countedRange(),
                                        cf.meta());
                HirExpr fusedFor = tryFuseCountedFor(nf, capturedIds);
                if (fusedFor != null) {
                    rewrites[0]++;
                    return fusedFor;
                }
                return nf;
            }
            return curFor;
        }
        if (expr instanceof HirExpr.Try t) {
            List<HirExpr> nTry =
                    rewriteStatements(t.tryBody(), immutableDefs, capturedIds, rewrites, valueUsed);
            List<HirExpr.HirCatch> nCatches = null;
            for (int i = 0; i < t.catches().size(); i++) {
                HirExpr.HirCatch cc = t.catches().get(i);
                List<HirExpr> ncb =
                        rewriteStatements(
                                cc.body(), immutableDefs, capturedIds, rewrites, valueUsed);
                if (ncb != cc.body()) {
                    if (nCatches == null) {
                        nCatches = new ArrayList<>(t.catches());
                    }
                    nCatches.set(
                            i,
                            new HirExpr.HirCatch(
                                    cc.var(),
                                    cc.target(),
                                    ncb,
                                    cc.declaredVars(),
                                    cc.opensNamespaceScope(),
                                    cc.declaredNames(),
                                    cc.wideningRank(),
                                    cc.line()));
                }
            }
            List<HirExpr> nFin =
                    rewriteStatements(t.finallyBody(), immutableDefs, capturedIds, rewrites, false);
            if (nTry == t.tryBody() && nCatches == null && nFin == t.finallyBody()) {
                return t;
            }
            return new HirExpr.Try(
                    nTry,
                    t.tryDeclaredVars(),
                    t.tryOpensNamespaceScope(),
                    t.tryDeclaredNames(),
                    t.tryWideningRank(),
                    nCatches != null ? nCatches : t.catches(),
                    nFin,
                    t.finallyDeclaredVars(),
                    t.finallyOpensNamespaceScope(),
                    t.finallyDeclaredNames(),
                    t.finallyNothrow(),
                    t.hasFinally(),
                    t.meta());
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr,
                        child -> rewriteExpr(child, immutableDefs, capturedIds, rewrites, true));
        if (cur instanceof HirExpr.Binary bin) {
            HirExpr fusedRead = HirLittleEndianFusion.tryFuseLittleEndianRead(bin, immutableDefs);
            if (fusedRead != null) {
                rewrites[0]++;
                return fusedRead;
            }
        }
        return cur;
    }

    // ---------------------------------------------------------------- multi-statement fusion

    private static List<HirExpr> fuseStatementSequences(
            List<HirExpr> stmts,
            Set<Integer> declaredInList,
            Map<Integer, HirExpr> immutableDefs,
            Set<Integer> capturedIds,
            int[] rewrites,
            boolean tailValueUsed) {
        int n = stmts.size();
        List<HirExpr> out = null;
        int i = 0;
        while (i < n) {
            // 1. Consecutive byte[] little-endian stores (8 -> SET_I64_LE, 4 -> SET_I32_LE, 2 ->
            // SET_I16_LE).
            int storeWidth = 0;
            HirExpr fusedStore = null;
            for (int w : new int[] {8, 4, 2}) {
                if (i + w <= n) {
                    fusedStore =
                            HirLittleEndianFusion.tryFuseLittleEndianStores(
                                    stmts, i, w, immutableDefs);
                    if (fusedStore != null) {
                        storeWidth = w;
                        break;
                    }
                }
            }
            if (fusedStore != null) {
                if (out == null) {
                    out = copyPrefix(stmts, i);
                }
                out.add(fusedStore);
                rewrites[0]++;
                i += storeWidth;
                continue;
            }

            // 3. Counted while loop: [Def(idx, 0) | VarAssign(idx, null, 0), While(idx < len, ...)]
            // Only fuse when the while loop's return value is discarded (not tail-position in a
            // value-producing block); ArrayOp evaluates to null whereas while returns its final
            // body expression (BIP032).
            if (i + 1 < n
                    && (i + 1 < n - 1 || !tailValueUsed)
                    && stmts.get(i + 1) instanceof HirExpr.While w) {
                HirVar idxVar = extractZeroCounterInit(stmts.get(i), declaredInList, capturedIds);
                if (idxVar != null && isVarDeadAfter(idxVar.id(), stmts, i + 2)) {
                    HirExpr fusedLoop = tryFuseWhileLoop(idxVar, w);
                    if (fusedLoop != null) {
                        if (out == null) {
                            out = copyPrefix(stmts, i);
                        }
                        boolean referencedLater = isVarReferencedIn(idxVar.id(), stmts, i + 2);
                        if (stmts.get(i) instanceof HirExpr.Def && referencedLater) {
                            out.add(stmts.get(i));
                        }
                        out.add(fusedLoop);
                        rewrites[0]++;
                        i += 2;
                        continue;
                    }
                }
            }

            if (out != null) {
                out.add(stmts.get(i));
            }
            i++;
        }
        return out != null ? out : stmts;
    }

    private static List<HirExpr> copyPrefix(List<HirExpr> stmts, int count) {
        List<HirExpr> list = new ArrayList<>(stmts.size());
        for (int k = 0; k < count; k++) {
            list.add(stmts.get(k));
        }
        return list;
    }

    // ---------------------------------------------------------------- counted COPY / FILL loops

    private static HirVar extractZeroCounterInit(
            HirExpr stmt, Set<Integer> declaredInList, Set<Integer> capturedIds) {
        if (stmt.meta().checkedType() != null) {
            return null;
        }
        if (stmt instanceof HirExpr.Def d
                && d.var() != null
                && !d.var().cell()
                && !capturedIds.contains(d.var().id())
                && d.var().primitiveKind() == PrimitiveKind.INT
                && isIntConst(d.value(), 0)) {
            return d.var();
        }
        if (stmt instanceof HirExpr.VarAssign va
                && va.operator() == null
                && !va.var().cell()
                && !capturedIds.contains(va.var().id())
                && va.var().primitiveKind() == PrimitiveKind.INT
                && declaredInList.contains(va.var().id())
                && isIntConst(va.value(), 0)) {
            return va.var();
        }
        return null;
    }

    private static HirExpr tryFuseCountedFor(HirExpr.For f, Set<Integer> capturedIds) {
        HirExpr.CountedRangeLoop cr = f.countedRange();
        HirVar idxVar = f.loopVar();
        if (cr == null
                || cr.inclusive()
                || cr.descending()
                || cr.elemKind() != PrimitiveKind.INT
                || idxVar == null
                || idxVar.cell()
                || capturedIds.contains(idxVar.id())
                || idxVar.primitiveKind() != PrimitiveKind.INT
                || f.meta().checkedType() != null
                || f.bodyWideningRank() >= 0
                || !isIntConst(cr.start(), 0)
                || (cr.step() != null && !isIntConst(cr.step(), 1))) {
            return null;
        }
        HirExpr lenExpr = cr.end();
        if (!isLoopInvariantPure(lenExpr, idxVar.id())) {
            return null;
        }
        return matchLoopBodyStatements(idxVar, lenExpr, f.body(), /* requireIncrement= */ false);
    }

    private static HirExpr tryFuseWhileLoop(HirVar idxVar, HirExpr.While w) {
        if (w.meta().checkedType() != null || w.meta().wideningRank() >= 0) {
            return null;
        }
        HirExpr cond = unwrapTransparent(w.cond());
        if (!(cond instanceof HirExpr.Binary cb)
                || cb.op() != BinaryOp.LT
                || cb.meta().checkedType() != null
                || !isVarReadOf(cb.left(), idxVar.id())
                || cb.left().meta().kind() != PrimitiveKind.INT
                || cb.right().meta().kind() != PrimitiveKind.INT) {
            return null;
        }
        HirExpr lenExpr = cb.right();
        if (!isLoopInvariantPure(lenExpr, idxVar.id())) {
            return null;
        }
        if (!(w.body() instanceof HirExpr.Block bodyBlock) || bodyBlock.statements().size() < 2) {
            return null;
        }
        return matchLoopBodyStatements(
                idxVar, lenExpr, bodyBlock.statements(), /* requireIncrement= */ true);
    }

    private static HirExpr matchLoopBodyStatements(
            HirVar idxVar, HirExpr lenExpr, List<HirExpr> bodyStmts, boolean requireIncrement) {
        int endIdx = requireIncrement ? bodyStmts.size() - 1 : bodyStmts.size();
        if (endIdx < 1) {
            return null;
        }
        Map<Integer, HirExpr> bodyPureDefs = new HashMap<>();
        for (int k = 0; k < endIdx - 1; k++) {
            if (!(bodyStmts.get(k) instanceof HirExpr.Def d)
                    || d.var() == null
                    || d.var().cell()
                    || d.var().mutable()
                    || d.value() == null) {
                return null;
            }
            HirExpr substInit = substituteVars(d.value(), bodyPureDefs);
            if (!isRepeatablePureScalar(substInit)) {
                return null;
            }
            bodyPureDefs.put(d.var().id(), substInit);
        }
        if (requireIncrement
                && !isPlusOneIncrement(
                        substituteVars(bodyStmts.get(endIdx), bodyPureDefs), idxVar.id())) {
            return null;
        }
        HirExpr mainStmt = substituteVars(bodyStmts.get(endIdx - 1), bodyPureDefs);
        HirExpr.Intrinsic setIn = HirMatchers.asArrayOp(mainStmt);
        HirIntrinsic.ArrayOp setOp = setIn != null ? HirMatchers.arrayOp(setIn) : null;
        if (setOp == null
                || setOp.kind() != ArrayOpKind.SET
                || setIn.args().size() != 2
                || setIn.meta().checkedType() != null
                || (setOp.componentClass() != null && setOp.componentClass().isInterface())) {
            return null;
        }
        HirExpr dstExpr = setIn.receiver();
        if (!dstExpr.meta().nonNull() || !isLoopInvariantPure(dstExpr, idxVar.id())) {
            return null;
        }
        HirExpr dstOffExpr = extractLoopIndexOffset(setIn.args().get(0), idxVar.id());
        if (dstOffExpr == null) {
            return null;
        }

        PrimitiveKind elemKind = setOp.elemKind();
        HirExpr rhs = unwrapTransparent(setIn.args().get(1));

        // Case A: COPY — dst.set(dstOff + i, src.get(srcOff + i))
        HirExpr.Intrinsic getIn = HirMatchers.asArrayOp(rhs);
        if (getIn != null) {
            HirIntrinsic.ArrayOp getOp = HirMatchers.arrayOp(getIn);
            if (getOp.kind() == ArrayOpKind.GET
                    && getIn.args().size() == 1
                    && getOp.elemKind() == elemKind
                    && getOp.elementType().equals(setOp.elementType())
                    && getIn.meta().checkedType() == null
                    && getIn.receiver().meta().nonNull()
                    && isLoopInvariantPure(getIn.receiver(), idxVar.id())) {
                HirExpr srcOffExpr = extractLoopIndexOffset(getIn.args().get(0), idxVar.id());
                if (srcOffExpr != null) {
                    return HirExpr.Intrinsic.arrayOp(
                            ArrayOpKind.COPY,
                            dstExpr,
                            setOp.receiverText(),
                            elemKind,
                            setOp.elementType(),
                            setOp.arrayClass(),
                            setOp.componentClass(),
                            List.of(dstOffExpr, getIn.receiver(), srcOffExpr, lenExpr),
                            false,
                            setIn.meta());
                }
            }
        }

        // Case B: FILL — arr.set(off + i, val) with loop-invariant non-array-reading val
        // BIP077-D1: skip tiny constant float/double tile fills (len <= 8) where inline C2 stores
        // avoid an out-of-line ArraySupport.fill call.
        if (rhs.meta().kind() == elemKind
                && rhs.meta().checkedType() == null
                && isLoopInvariantPure(rhs, idxVar.id())) {
            Long constLen = extractConstLong(lenExpr);
            if (constLen != null
                    && constLen > 0L
                    && constLen <= 8L
                    && (elemKind == PrimitiveKind.FLOAT || elemKind == PrimitiveKind.DOUBLE)) {
                return null;
            }
            return HirExpr.Intrinsic.arrayOp(
                    ArrayOpKind.FILL,
                    dstExpr,
                    setOp.receiverText(),
                    elemKind,
                    setOp.elementType(),
                    setOp.arrayClass(),
                    setOp.componentClass(),
                    List.of(dstOffExpr, lenExpr, rhs),
                    false,
                    setIn.meta());
        }
        return null;
    }

    private static boolean isPlusOneIncrement(HirExpr stmt, int idxVarId) {
        if (!(stmt instanceof HirExpr.VarAssign va)
                || va.var().id() != idxVarId
                || va.meta().checkedType() != null) {
            return false;
        }
        if ("+".equals(va.operator()) || "+=".equals(va.operator())) {
            return isIntConst(va.value(), 1);
        }
        if (va.operator() == null
                && va.value() instanceof HirExpr.Binary b
                && b.op() == BinaryOp.ADD) {
            return (isVarReadOf(b.left(), idxVarId) && isIntConst(b.right(), 1))
                    || (isIntConst(b.left(), 1) && isVarReadOf(b.right(), idxVarId));
        }
        return false;
    }

    private static HirExpr extractLoopIndexOffset(HirExpr idxExpr, int idxVarId) {
        HirExpr u = unwrapTransparent(idxExpr);
        if (u.meta().kind() != PrimitiveKind.INT || u.meta().checkedType() != null) {
            return null;
        }
        if (isVarReadOf(u, idxVarId)) {
            return new HirExpr.Const(0, ExprMeta.of(u.meta().line(), PrimitiveKind.INT));
        }
        if (u instanceof HirExpr.Binary b && b.op() == BinaryOp.ADD) {
            if (isVarReadOf(b.right(), idxVarId) && isLoopInvariantPure(b.left(), idxVarId)) {
                return b.left();
            }
            if (isVarReadOf(b.left(), idxVarId) && isLoopInvariantPure(b.right(), idxVarId)) {
                return b.right();
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- shared pure & var helpers

    static HirExpr substituteVars(HirExpr expr, Map<Integer, HirExpr> subst) {
        if (expr == null || subst.isEmpty() || expr instanceof HirExpr.Literally) {
            return expr;
        }
        if (expr instanceof HirExpr.VarRead vr && vr.meta().checkedType() == null) {
            HirExpr rep = subst.get(vr.var().id());
            if (rep != null) {
                return rep;
            }
        }
        return HirRewriter.rewriteChildren(expr, child -> substituteVars(child, subst));
    }

    static boolean isRepeatablePureScalar(HirExpr expr) {
        return isLoopInvariantPure(expr, -1);
    }

    /**
     * Returns {@code true} when {@code expr} is pure, {@code nothrow}, does not allocate, does not
     * read array elements (which could alias a loop's destination array), and does not read {@code
     * forbiddenVarId}.
     */
    private static boolean isLoopInvariantPure(HirExpr expr, int forbiddenVarId) {
        if (expr == null) {
            return false;
        }
        HirExpr u = unwrapTransparent(expr);
        if (u.meta().checkedType() != null || u.meta().wideningRank() >= 0) {
            return false;
        }
        HirExpr.FieldGet fg = HirMatchers.asThisFieldGet(u);
        if (fg != null) {
            return HirMatchers.thisField(fg).definitelyDefined()
                    && fg.receiver().meta().nonNull()
                    && isLoopInvariantPure(fg.receiver(), forbiddenVarId);
        }
        HirExpr.Intrinsic arrIn = HirMatchers.asArrayOp(u);
        if (arrIn != null) {
            return HirMatchers.arrayOp(arrIn).kind() == ArrayOpKind.SIZE
                    && arrIn.receiver().meta().nonNull()
                    && isLoopInvariantPure(arrIn.receiver(), forbiddenVarId);
        }
        return switch (u) {
            case HirExpr.Const ignored -> true;
            case HirExpr.ThisRef ignored -> true;
            case HirExpr.EnumConstRef e ->
                    e.receiver() == null || isLoopInvariantPure(e.receiver(), forbiddenVarId);
            case HirExpr.VarRead vr ->
                    vr.var().id() != forbiddenVarId
                            && !vr.var().cell()
                            && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined());
            case HirExpr.Unary un ->
                    un.meta().kind().isPrimitive()
                            && isLoopInvariantPure(un.operand(), forbiddenVarId);
            case HirExpr.Binary b ->
                    isPureNothrowScalarBinary(b)
                            && isLoopInvariantPure(b.left(), forbiddenVarId)
                            && isLoopInvariantPure(b.right(), forbiddenVarId);
            case HirExpr.Coerce c ->
                    HirMatchers.isProvenConvertOrWiden(c)
                            && isLoopInvariantPure(c.operand(), forbiddenVarId);
            default -> false;
        };
    }

    static boolean isPureNothrowScalarBinary(HirExpr.Binary b) {
        PrimitiveKind k = b.meta().kind();
        if (!k.isPrimitive()) {
            return false;
        }
        return switch (b.op()) {
            case DIV, FLOOR_DIV, MOD ->
                    k == PrimitiveKind.FLOAT
                            || k == PrimitiveKind.DOUBLE
                            || isNonZeroConst(b.right());
            default -> true;
        };
    }

    private static boolean isNonZeroConst(HirExpr expr) {
        Long v = extractConstLong(expr);
        return v != null && v != 0L;
    }

    private static boolean isVarDeadAfter(int varId, List<HirExpr> stmts, int fromIdx) {
        for (int i = fromIdx; i < stmts.size(); i++) {
            HirExpr s = stmts.get(i);
            if (s instanceof HirExpr.VarAssign va
                    && va.var().id() == varId
                    && va.operator() == null
                    && !isVarReferencedInExpr(varId, va.value())) {
                return true;
            }
            if (isVarReferencedInExpr(varId, s)) {
                return false;
            }
        }
        return true;
    }

    static boolean isVarReferencedIn(int varId, List<HirExpr> stmts, int fromIdx) {
        for (int i = fromIdx; i < stmts.size(); i++) {
            if (isVarReferencedInExpr(varId, stmts.get(i))) {
                return true;
            }
        }
        return false;
    }

    static boolean isVarReferencedInExpr(int varId, HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.VarRead vr && vr.var().id() == varId) {
            return true;
        }
        if (expr instanceof HirExpr.VarAssign va && va.var().id() == varId) {
            return true;
        }
        if (expr instanceof HirExpr.Def d && d.var() != null && d.var().id() == varId) {
            return true;
        }
        if (expr instanceof HirExpr.Literally lit) {
            return isVarReferencedInExpr(varId, lit.body());
        }
        if (expr instanceof HirExpr.ClassExpr ce) {
            for (HirVar v : ce.typeRefVars()) {
                if (v.id() == varId) return true;
            }
            return false;
        }
        if (expr instanceof HirExpr.InterfaceExpr ie) {
            for (HirVar v : ie.typeRefVars()) {
                if (v.id() == varId) return true;
            }
            return false;
        }
        if (expr instanceof HirExpr.FunctionRef) {
            return false;
        }
        boolean[] found = {false};
        expr.forEachChild(child -> {
            if (!found[0] && isVarReferencedInExpr(varId, child)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    static HirExpr unwrapTransparent(HirExpr expr) {
        HirExpr cur = expr;
        while (cur != null) {
            HirExpr.Annotation a;
            if (cur instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
                cur = b.statements().get(0);
            } else if ((a = HirMatchers.asValueAnnotation(cur)) != null
                    && a.meta().checkedType() == null) {
                cur = a.operand();
            } else {
                break;
            }
        }
        return cur;
    }

    static boolean isVarReadOf(HirExpr expr, int varId) {
        HirExpr u = unwrapTransparent(expr);
        return u instanceof HirExpr.VarRead vr && vr.var().id() == varId;
    }

    static boolean isIntConst(HirExpr expr, int expected) {
        HirExpr u = unwrapTransparent(expr);
        return u instanceof HirExpr.Const c
                && c.meta().kind() == PrimitiveKind.INT
                && c.value() instanceof Number n
                && n.intValue() == expected;
    }

    static boolean isLongConst(HirExpr expr, long expected) {
        HirExpr u = unwrapTransparent(expr);
        return u instanceof HirExpr.Const c
                && c.meta().kind() == PrimitiveKind.LONG
                && c.value() instanceof Number n
                && n.longValue() == expected;
    }

    static boolean isIntegralConst(HirExpr expr, long expected) {
        Long v = extractConstLong(expr);
        return v != null && v == expected;
    }

    static org.babblelang.analysis.model.IntBounds sliceOpBounds(
            org.babblelang.ir.hir.HirIntrinsic.SliceOp op) {
        return switch (op.kind()) {
            case SIZE -> org.babblelang.analysis.model.IntBounds.NON_NEGATIVE_INT;
            case GET_U8 -> org.babblelang.analysis.model.IntBounds.of(0, 255);
            case GET_I16_LE, GET_I16_BE ->
                    org.babblelang.analysis.model.IntBounds.of(-32768, 32767);
            case GET_U16_LE, GET_U16_BE -> org.babblelang.analysis.model.IntBounds.of(0, 65535);
            default -> null;
        };
    }

    static Long extractConstLong(HirExpr expr) {
        HirExpr u = unwrapTransparent(expr);
        if (u instanceof HirExpr.Const c
                && (c.meta().kind() == PrimitiveKind.INT || c.meta().kind() == PrimitiveKind.LONG)
                && c.value() instanceof Number n) {
            return c.meta().kind() == PrimitiveKind.INT
                    ? Long.valueOf(n.intValue())
                    : Long.valueOf(n.longValue());
        }
        return null;
    }
}
