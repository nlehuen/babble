package org.babblelang.ir.hir;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.babblelang.analysis.model.LoweringTargets;

/**
 * Inductive non-escaping module header and self-class definite-initialization analysis ({@code
 * BIP034-D6}, §6.2).
 *
 * <p>Runs over HIR right before {@link HirBuilder} constructs {@link HirModule}, upgrading {@link
 * HirExpr.NameRead#definitelyDefined()} from {@code false} to {@code true} wherever static
 * execution order guarantees the target top-level binding is already initialized (preserving
 * sequential TDZ semantics for forward references and active {@code static} blocks).
 */
final class HirNameInitAnalysis {
    private HirNameInitAnalysis() {}

    static void annotate(
            List<HirExpr> topLevel,
            Map<Integer, HirFunction> functions,
            Map<Integer, HirClass> classes,
            Map<Integer, HirInterface> interfaces,
            Set<HirExpr> fileScopeNameReads,
            Set<HirExpr> nonCyclicImports,
            Set<HirExpr> publicStaticDefSelects) {
        if (fileScopeNameReads.isEmpty()) {
            return;
        }
        Analyzer a =
                new Analyzer(
                        classes,
                        interfaces,
                        fileScopeNameReads,
                        nonCyclicImports,
                        publicStaticDefSelects);
        a.run(topLevel, functions, classes, interfaces);
    }

    private static final class Analyzer {
        private final Map<Integer, HirClass> classes;
        private final Map<Integer, HirInterface> interfaces;
        private final Set<HirExpr> fileScopeNameReads;
        private final Set<HirExpr> nonCyclicImports;
        private final Set<HirExpr> publicStaticDefSelects;
        private final Set<String> trustedPackageDefs = new HashSet<>();

        Analyzer(
                Map<Integer, HirClass> classes,
                Map<Integer, HirInterface> interfaces,
                Set<HirExpr> fileScopeNameReads,
                Set<HirExpr> nonCyclicImports,
                Set<HirExpr> publicStaticDefSelects) {
            this.classes = classes;
            this.interfaces = interfaces;
            this.fileScopeNameReads = fileScopeNameReads;
            this.nonCyclicImports = nonCyclicImports;
            this.publicStaticDefSelects = publicStaticDefSelects;
        }

        void run(
                List<HirExpr> topLevel,
                Map<Integer, HirFunction> functions,
                Map<Integer, HirClass> classesMap,
                Map<Integer, HirInterface> interfacesMap) {
            // 1. Inductive non-escaping module header (BIP034-D6 §6.2 item 1).
            Set<String> headerInitialized = new HashSet<>();
            for (HirExpr stmt : topLevel) {
                HirExpr unwrapped = unwrapTransparent(stmt);
                if (unwrapped instanceof HirExpr.Const) {
                    continue;
                }
                if (unwrapped instanceof HirExpr.Def d
                        && d.var() == null
                        && d.target().kind() == LoweringTargets.DefKind.LEXICAL) {
                    if (isNonEscapingHeaderExpr(d.value(), headerInitialized, false)) {
                        headerInitialized.add(d.name());
                        if (isTrustedJavaPackageChain(d.value())) {
                            trustedPackageDefs.add(d.name());
                        }
                        continue;
                    }
                }
                break;
            }

            // 2. Sequential top-level order and per-class self-initialization (BIP034-D6 §6.2 item
            // 3).
            Map<Integer, Set<String>> methodGuaranteedDefs = new HashMap<>();
            Map<Integer, Set<String>> classCtorGuaranteedDefs = new HashMap<>();
            Map<Integer, Set<String>> classStaticGuaranteedDefs = new HashMap<>();
            Map<Integer, Set<String>> ifaceStaticGuaranteedDefs = new HashMap<>();
            Set<String> precedingTopDefs = new HashSet<>();

            for (int i = 0; i < topLevel.size(); i++) {
                HirExpr stmt = topLevel.get(i);
                Set<String> beforeThisStmt = Set.copyOf(precedingTopDefs);
                // Rewrite top-level statement i using only bindings guaranteed before statement i.
                if (!beforeThisStmt.isEmpty()) {
                    HirExpr rewritten = rewriteTopStmt(stmt, beforeThisStmt);
                    if (rewritten != stmt) {
                        topLevel.set(i, rewritten);
                    }
                }
                HirExpr unwrapped = unwrapTransparent(stmt);
                if (unwrapped instanceof HirExpr.Def d
                        && d.var() == null
                        && d.target().kind() == LoweringTargets.DefKind.LEXICAL) {
                    HirExpr val = unwrapTransparent(d.value());
                    if (val instanceof HirExpr.ClassExpr ce) {
                        HirClass cls = classesMap.get(ce.classId());
                        if (cls != null) {
                            classStaticGuaranteedDefs.put(ce.classId(), beforeThisStmt);
                            Set<String> ctorDefs = new HashSet<>(headerInitialized);
                            ctorDefs.addAll(beforeThisStmt);
                            if (cls.staticBlock() == null) {
                                ctorDefs.add(d.name());
                            }
                            classCtorGuaranteedDefs.put(ce.classId(), ctorDefs);
                            if (isNonEscapingStaticBlock(cls.staticBlock(), beforeThisStmt)
                                    && isNonEscapingEnumInits(cls.enumInfo(), beforeThisStmt)) {
                                Set<String> selfDefs = new HashSet<>(headerInitialized);
                                selfDefs.addAll(beforeThisStmt);
                                selfDefs.add(d.name());
                                registerStaticBlockMethodDefs(
                                        cls.staticBlock(), selfDefs, methodGuaranteedDefs);
                                if (isNonEscapingClassBody(cls, ctorDefs)) {
                                    for (Integer fnId : cls.methodFunctionIds().values()) {
                                        methodGuaranteedDefs.put(fnId, selfDefs);
                                    }
                                    for (List<Integer> ovIds :
                                            cls.overloadMethodFunctionIds().values()) {
                                        for (Integer fnId : ovIds) {
                                            methodGuaranteedDefs.put(fnId, selfDefs);
                                        }
                                    }
                                    for (Integer fnId : cls.unboxedMethodFunctionIds().values()) {
                                        methodGuaranteedDefs.put(fnId, selfDefs);
                                    }
                                }
                            }
                        }
                    } else if (val instanceof HirExpr.InterfaceExpr ie) {
                        ifaceStaticGuaranteedDefs.put(ie.interfaceId(), beforeThisStmt);
                        HirInterface iface = interfacesMap.get(ie.interfaceId());
                        if (iface != null
                                && iface.staticBlock() != null
                                && isNonEscapingStaticBlock(iface.staticBlock(), beforeThisStmt)) {
                            Set<String> selfDefs = new HashSet<>(headerInitialized);
                            selfDefs.addAll(beforeThisStmt);
                            selfDefs.add(d.name());
                            registerStaticBlockMethodDefs(
                                    iface.staticBlock(), selfDefs, methodGuaranteedDefs);
                        }
                    }
                    precedingTopDefs.add(d.name());
                }
            }

            // 3. Annotate all functions (bodies + parameter default values).
            for (Map.Entry<Integer, HirFunction> entry : new ArrayList<>(functions.entrySet())) {
                HirFunction fn = entry.getValue();
                Set<String> guaranteed =
                        methodGuaranteedDefs.getOrDefault(fn.id(), headerInitialized);
                if (guaranteed.isEmpty()) {
                    continue;
                }
                List<HirParam> newParams = rewriteParams(fn.params(), guaranteed);
                List<HirExpr> newBody = rewriteList(fn.body(), guaranteed);
                if (newParams != fn.params() || newBody != fn.body()) {
                    functions.put(fn.id(), fn.withParamsAndBody(newParams, newBody));
                }
            }

            // 4. Annotate all classes (param defaults, ctor bodies, static blocks).
            for (Map.Entry<Integer, HirClass> entry : new ArrayList<>(classesMap.entrySet())) {
                HirClass cls = entry.getValue();
                Set<String> ctorDefs =
                        classCtorGuaranteedDefs.getOrDefault(cls.id(), headerInitialized);
                Set<String> staticDefs = classStaticGuaranteedDefs.getOrDefault(cls.id(), Set.of());
                List<HirParam> newParams =
                        ctorDefs.isEmpty() ? cls.params() : rewriteParams(cls.params(), ctorDefs);
                List<HirExpr> newBody =
                        ctorDefs.isEmpty() ? cls.body() : rewriteList(cls.body(), ctorDefs);
                List<HirConstructor> newCtors = cls.constructors();
                if (!ctorDefs.isEmpty() && !cls.constructors().isEmpty()) {
                    List<HirConstructor> copy = null;
                    for (int ci = 0; ci < cls.constructors().size(); ci++) {
                        HirConstructor c = cls.constructors().get(ci);
                        List<HirParam> cnp = rewriteParams(c.params(), ctorDefs);
                        List<HirExpr> cPre = rewriteList(c.preDelegateBody(), ctorDefs);
                        List<HirCallArg> cDel = c.delegateArgs();
                        List<HirCallArg> delCopy = null;
                        for (int di = 0; di < cDel.size(); di++) {
                            HirCallArg a = cDel.get(di);
                            HirExpr nv = rewriteExpr(a.value(), ctorDefs);
                            if (nv != a.value()) {
                                if (delCopy == null) delCopy = new ArrayList<>(cDel);
                                delCopy.set(di, a.withValue(nv));
                            }
                        }
                        if (delCopy != null) cDel = delCopy;
                        List<HirExpr> cBody = rewriteList(c.body(), ctorDefs);
                        if (cnp != c.params()
                                || cPre != c.preDelegateBody()
                                || cDel != c.delegateArgs()
                                || cBody != c.body()) {
                            if (copy == null) copy = new ArrayList<>(cls.constructors());
                            copy.set(ci, c.withBodies(cnp, cPre, cDel, cBody));
                        }
                    }
                    if (copy != null) {
                        newCtors = copy;
                    }
                }
                HirStaticBlock newStatic = cls.staticBlock();
                if (newStatic != null && !staticDefs.isEmpty()) {
                    List<HirExpr> sb = rewriteList(newStatic.body(), staticDefs);
                    if (sb != newStatic.body()) {
                        newStatic = newStatic.withBody(sb);
                    }
                }
                HirEnumInfo newEnumInfo = cls.enumInfo();
                if (newEnumInfo != null && !staticDefs.isEmpty()) {
                    newEnumInfo = newEnumInfo.rewriteInits(e -> rewriteExpr(e, staticDefs));
                }
                if (newParams != cls.params()
                        || newBody != cls.body()
                        || newCtors != cls.constructors()
                        || newStatic != cls.staticBlock()
                        || newEnumInfo != cls.enumInfo()) {
                    HirClass updated =
                            cls.withBodyAndStatic(newParams, newBody, newCtors, newStatic);
                    if (newEnumInfo != updated.enumInfo()) {
                        updated = updated.withEnumInfo(newEnumInfo);
                    }
                    classesMap.put(cls.id(), updated);
                }
            }

            // 5. Annotate all interfaces (static blocks).
            for (Map.Entry<Integer, HirInterface> entry :
                    new ArrayList<>(interfacesMap.entrySet())) {
                HirInterface iface = entry.getValue();
                Set<String> staticDefs =
                        ifaceStaticGuaranteedDefs.getOrDefault(iface.id(), Set.of());
                HirStaticBlock newStatic = iface.staticBlock();
                if (newStatic != null && !staticDefs.isEmpty()) {
                    List<HirExpr> sb = rewriteList(newStatic.body(), staticDefs);
                    if (sb != newStatic.body()) {
                        interfacesMap.put(
                                iface.id(),
                                iface.withBodyAndStatic(iface.body(), newStatic.withBody(sb)));
                    }
                }
            }
        }

        private static void registerStaticBlockMethodDefs(
                HirStaticBlock sb,
                Set<String> selfDefs,
                Map<Integer, Set<String>> methodGuaranteedDefs) {
            if (sb == null) {
                return;
            }
            for (HirExpr stmt : sb.body()) {
                HirExpr u = unwrapTransparent(stmt);
                if (u instanceof HirExpr.Def sd
                        && sd.target().kind() == LoweringTargets.DefKind.STATIC) {
                    HirExpr sv = unwrapTransparent(sd.value());
                    if (sv instanceof HirExpr.FunctionRef ref) {
                        methodGuaranteedDefs.put(ref.functionId(), selfDefs);
                    } else if (sv instanceof HirExpr.MakeOverloadSet mos) {
                        for (HirExpr op : mos.operands()) {
                            if (unwrapTransparent(op) instanceof HirExpr.FunctionRef ref) {
                                methodGuaranteedDefs.put(ref.functionId(), selfDefs);
                            }
                        }
                    }
                }
            }
        }

        private HirExpr rewriteTopStmt(HirExpr stmt, Set<String> guaranteed) {
            return rewriteExpr(stmt, guaranteed);
        }

        private boolean isNonEscapingEnumInits(HirEnumInfo enumInfo, Set<String> knownDefs) {
            if (enumInfo == null) {
                return true;
            }
            for (HirEnumInfo.HirEnumConstant c : enumInfo.constants()) {
                if (c.initExpr() != null
                        && !isNonEscapingHeaderExpr(c.initExpr(), knownDefs, true)) {
                    return false;
                }
            }
            return true;
        }

        private boolean isNonEscapingStaticBlock(HirStaticBlock sb, Set<String> knownDefs) {
            if (sb == null) {
                return true;
            }
            for (HirExpr stmt : sb.body()) {
                HirExpr u = unwrapTransparent(stmt);
                if (u instanceof HirExpr.Const) {
                    continue;
                }
                if (u instanceof HirExpr.Def d) {
                    if (!isNonEscapingHeaderExpr(d.value(), knownDefs, true)) {
                        return false;
                    }
                    continue;
                }
                return false;
            }
            return true;
        }

        private boolean isNonEscapingClassBody(HirClass cls, Set<String> knownDefs) {
            for (HirParam p : cls.params()) {
                if (p.defaultValue() != null
                        && !isNonEscapingHeaderExpr(p.defaultValue(), knownDefs, false)) {
                    return false;
                }
            }
            for (HirExpr stmt : cls.body()) {
                HirExpr u = unwrapTransparent(stmt);
                if (u instanceof HirExpr.Const) {
                    continue;
                }
                if (u instanceof HirExpr.Def d) {
                    if (!isNonEscapingHeaderExpr(d.value(), knownDefs, false)) {
                        return false;
                    }
                    continue;
                }
                return false;
            }
            return true;
        }

        private boolean isNonEscapingHeaderExpr(
                HirExpr expr, Set<String> knownDefs, boolean inStaticBlock) {
            if (expr == null) {
                return true;
            }
            if (nonCyclicImports.contains(expr)) {
                return true;
            }
            return switch (expr) {
                case HirExpr.Const ignored -> true;
                case HirExpr.FunctionRef ignored -> true;
                case HirExpr.CoreCollectionRef ignored -> true;
                case HirExpr.CoreExceptionRef ignored -> true;
                case HirExpr.ThisRef ignored -> inStaticBlock;
                case HirExpr.MakeOverloadSet m -> {
                    for (HirExpr op : m.operands()) {
                        if (!isNonEscapingHeaderExpr(op, knownDefs, inStaticBlock)) {
                            yield false;
                        }
                    }
                    yield true;
                }
                case HirExpr.NameRead nr ->
                        nr.definitelyDefined()
                                || (fileScopeNameReads.contains(nr)
                                        && knownDefs.contains(nr.name()));
                case HirExpr.FieldGet fg ->
                        switch (fg.target()) {
                            case HirFieldTarget.ModuleExport ignored ->
                                    isNonEscapingHeaderExpr(
                                            fg.receiver(), knownDefs, inStaticBlock);
                            case HirFieldTarget.DynamicMember ds ->
                                    (!ds.safe()
                                                    && publicStaticDefSelects.contains(fg)
                                                    && isNonEscapingHeaderExpr(
                                                            fg.receiver(),
                                                            knownDefs,
                                                            inStaticBlock))
                                            || isTrustedJavaPackageChain(fg);
                            case HirFieldTarget.JavaField jf ->
                                    jf.target().isStatic()
                                            && Modifier.isFinal(jf.target().field().getModifiers())
                                            && (jf.pureStaticReceiver()
                                                    || isNonEscapingHeaderExpr(
                                                            fg.receiver(),
                                                            knownDefs,
                                                            inStaticBlock));
                            default -> false;
                        };
                case HirExpr.EnumConstRef e ->
                        isNonEscapingHeaderExpr(e.receiver(), knownDefs, inStaticBlock);
                case HirExpr.Coerce c ->
                        switch (c.op()) {
                            case CoerceOp.Widen ignored ->
                                    isNonEscapingHeaderExpr(c.operand(), knownDefs, inStaticBlock);
                            case CoerceOp.ProvenConvert ignored ->
                                    isNonEscapingHeaderExpr(c.operand(), knownDefs, inStaticBlock);
                            case CoerceOp.Convert cv ->
                                    !cv.isChecked()
                                            && isNonEscapingHeaderExpr(
                                                    c.operand(), knownDefs, inStaticBlock);
                            case CoerceOp.NonNull ignored ->
                                    isNonEscapingHeaderExpr(c.operand(), knownDefs, inStaticBlock);
                            case CoerceOp.BoxFlagSet ignored ->
                                    isNonEscapingHeaderExpr(c.operand(), knownDefs, inStaticBlock);
                            case CoerceOp.UnboxFlagSet ignored ->
                                    isNonEscapingHeaderExpr(c.operand(), knownDefs, inStaticBlock);
                            case CoerceOp.SpreadAdapt ignored -> false;
                            case CoerceOp.JavaSamAdapt ignored -> false;
                        };
                case HirExpr.Annotation a when a.op() instanceof AnnotationOp.TypeApply ->
                        isNonEscapingHeaderExpr(a.operand(), knownDefs, inStaticBlock);
                case HirExpr.Unary u ->
                        u.meta().kind().isPrimitive()
                                && isNonEscapingHeaderExpr(u.operand(), knownDefs, inStaticBlock);
                case HirExpr.Binary b ->
                        (b.meta().kind().isPrimitive()
                                        || (b.op() == HirExpr.BinaryOp.ADD
                                                && b.left().meta().stringType()
                                                && b.right().meta().stringType()))
                                && isNonEscapingHeaderExpr(b.left(), knownDefs, inStaticBlock)
                                && isNonEscapingHeaderExpr(b.right(), knownDefs, inStaticBlock);
                case HirExpr.Logic l ->
                        isNonEscapingHeaderExpr(l.left(), knownDefs, inStaticBlock)
                                && isNonEscapingHeaderExpr(l.right(), knownDefs, inStaticBlock);
                case HirExpr.As a ->
                        a.samTarget() == null
                                && isNonEscapingHeaderExpr(a.left(), knownDefs, inStaticBlock);
                case HirExpr.Is i -> isNonEscapingHeaderExpr(i.left(), knownDefs, inStaticBlock);
                case HirExpr.Block b -> {
                    if (!b.declaredVars().isEmpty() || b.opensNamespaceScope()) {
                        yield false;
                    }
                    for (HirExpr s : b.statements()) {
                        if (!isNonEscapingHeaderExpr(s, knownDefs, inStaticBlock)) {
                            yield false;
                        }
                    }
                    yield true;
                }
                case HirExpr.DirectNew r -> {
                    if (!isNonEscapingHeaderExpr(r.classRef(), knownDefs, inStaticBlock)) {
                        yield false;
                    }
                    for (HirExpr arg : r.args()) {
                        if (!isNonEscapingHeaderExpr(arg, knownDefs, inStaticBlock)) {
                            yield false;
                        }
                    }
                    yield true;
                }
                case HirExpr.ClassExpr ce -> {
                    HirClass cls = classes.get(ce.classId());
                    yield cls != null
                            && isNonEscapingStaticBlock(cls.staticBlock(), knownDefs)
                            && isNonEscapingEnumInits(cls.enumInfo(), knownDefs);
                }
                case HirExpr.InterfaceExpr ie -> {
                    HirInterface iface = interfaces.get(ie.interfaceId());
                    yield iface != null && isNonEscapingStaticBlock(iface.staticBlock(), knownDefs);
                }
                default -> false;
            };
        }

        private boolean isTrustedJavaPackageChain(HirExpr expr) {
            HirExpr u = unwrapTransparent(expr);
            if (u instanceof HirExpr.FieldGet fg
                    && fg.target() instanceof HirFieldTarget.DynamicMember ds) {
                return !ds.safe()
                        && ds.staticFieldSlotIndex() < 0
                        && ds.interfaceTypeId() == null
                        && isTrustedJavaPackageChain(fg.receiver());
            }
            if (u instanceof HirExpr.Call dc && dc.target() instanceof HirCallTarget.Dynamic) {
                if (!nonCyclicImports.contains(dc) || dc.args().size() != 1) {
                    return false;
                }
                HirCallArg arg = dc.args().get(0);
                if (arg.spread() || arg.name() != null) {
                    return false;
                }
                return unwrapTransparent(dc.receiver()) instanceof HirExpr.NameRead nr
                        && "import".equals(nr.name())
                        && unwrapTransparent(arg.value()) instanceof HirExpr.Const c
                        && c.value() instanceof String pkg
                        && isTrustedJavaPackagePrefix(pkg);
            }
            if (u instanceof HirExpr.NameRead nr) {
                return (nr.definitelyDefined()
                                && ("java".equals(nr.name()) || "javax".equals(nr.name()))
                                && !fileScopeNameReads.contains(nr))
                        || (fileScopeNameReads.contains(nr)
                                && trustedPackageDefs.contains(nr.name()));
            }
            return false;
        }

        private static boolean isTrustedJavaPackagePrefix(String pkg) {
            return "java".equals(pkg)
                    || pkg.startsWith("java.")
                    || "javax".equals(pkg)
                    || pkg.startsWith("javax.")
                    || "org.babblelang.runtime".equals(pkg)
                    || pkg.startsWith("org.babblelang.runtime.");
        }

        private static HirExpr unwrapTransparent(HirExpr expr) {
            while (expr instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
                expr = b.statements().get(0);
            }
            return expr;
        }

        // ------------------------------------------------------------------ HIR NameRead rewriter

        private List<HirParam> rewriteParams(List<HirParam> params, Set<String> guaranteed) {
            List<HirParam> out = null;
            for (int i = 0; i < params.size(); i++) {
                HirParam p = params.get(i);
                if (p.defaultValue() != null) {
                    HirExpr nv = rewriteExpr(p.defaultValue(), guaranteed);
                    if (nv != p.defaultValue()) {
                        if (out == null) {
                            out = new ArrayList<>(params);
                        }
                        out.set(i, p.withDefaultValue(nv));
                    }
                }
            }
            return out != null ? out : params;
        }

        private HirPattern rewritePattern(
                HirPattern pattern, java.util.function.UnaryOperator<HirExpr> fn) {
            return switch (pattern) {
                case HirPattern.ValueExpr v -> {
                    HirExpr ne = fn.apply(v.expr());
                    if (ne instanceof HirExpr.EnumConstRef ecr
                            && (ecr.receiver() == null
                                    || (ecr.receiver() instanceof HirExpr.NameRead nr
                                            && nr.definitelyDefined()))) {
                        yield new HirPattern.BabbleEnumConst(
                                ecr.typeId(),
                                ecr.enumName(),
                                ecr.constantName(),
                                ecr.ordinal(),
                                v.line());
                    }
                    yield ne == v.expr() ? v : new HirPattern.ValueExpr(ne, v.line());
                }
                case HirPattern.Bind b -> {
                    HirPattern ni = b.inner() != null ? rewritePattern(b.inner(), fn) : null;
                    yield ni == b.inner() ? b : new HirPattern.Bind(b.var(), ni, b.line());
                }
                case HirPattern.Or o -> {
                    List<HirPattern> nalts = rewritePatternList(o.alternatives(), fn);
                    yield nalts == o.alternatives() ? o : new HirPattern.Or(nalts, o.line());
                }
                case HirPattern.RecordDestructure rd -> {
                    List<HirPattern> nfps = rewritePatternList(rd.fieldPatterns(), fn);
                    yield nfps == rd.fieldPatterns()
                            ? rd
                            : new HirPattern.RecordDestructure(
                                    rd.typeTest(),
                                    rd.isJavaRecord(),
                                    rd.babbleClassId(),
                                    rd.babbleTypeId(),
                                    rd.babbleJvmName(),
                                    rd.javaRecordClass(),
                                    rd.fieldNames(),
                                    rd.babbleMemberIndices(),
                                    rd.fieldKinds(),
                                    rd.javaAccessors(),
                                    nfps,
                                    rd.line(),
                                    rd.fieldNominalDescriptors());
                }
                case HirPattern.SequenceDestructure sd -> {
                    List<HirPattern> neps = rewritePatternList(sd.elemPatterns(), fn);
                    yield neps == sd.elemPatterns()
                            ? sd
                            : new HirPattern.SequenceDestructure(
                                    sd.typeTest(),
                                    sd.isArray(),
                                    sd.isTuple(),
                                    sd.arrayClass(),
                                    sd.elemKind(),
                                    sd.elemKinds(),
                                    neps,
                                    sd.hasRest(),
                                    sd.restVar(),
                                    sd.line());
                }
                default -> pattern.mapChildren(fn);
            };
        }

        private List<HirPattern> rewritePatternList(
                List<HirPattern> list, java.util.function.UnaryOperator<HirExpr> fn) {
            List<HirPattern> out = null;
            for (int i = 0; i < list.size(); i++) {
                HirPattern orig = list.get(i);
                HirPattern next = rewritePattern(orig, fn);
                if (next != orig) {
                    if (out == null) {
                        out = new ArrayList<>(list);
                    }
                    out.set(i, next);
                }
            }
            return out != null ? out : list;
        }

        private List<HirExpr> rewriteList(List<HirExpr> list, Set<String> guaranteed) {
            return HirExprTraversal.rewriteList(list, orig -> rewriteExpr(orig, guaranteed));
        }

        private HirExpr rewriteExpr(HirExpr expr, Set<String> guaranteed) {
            if (expr == null) {
                return null;
            }
            UnaryOperator<HirExpr> fn = e -> rewriteExpr(e, guaranteed);
            return switch (expr) {
                case HirExpr.NameRead nr ->
                        (!nr.definitelyDefined()
                                        && fileScopeNameReads.contains(nr)
                                        && guaranteed.contains(nr.name()))
                                ? nr.asDefinitelyDefined()
                                : nr;
                case HirExpr.Match m -> {
                    HirExpr ns = fn.apply(m.scrutinee());
                    List<HirExpr.MatchArm> narms = null;
                    for (int idx = 0; idx < m.arms().size(); idx++) {
                        HirExpr.MatchArm arm = m.arms().get(idx);
                        HirPattern np = rewritePattern(arm.pattern(), fn);
                        HirExpr ng = arm.guard() != null ? fn.apply(arm.guard()) : null;
                        HirExpr nb = fn.apply(arm.body());
                        if (np != arm.pattern() || ng != arm.guard() || nb != arm.body()) {
                            if (narms == null) {
                                narms = new ArrayList<>(m.arms());
                            }
                            narms.set(
                                    idx,
                                    new HirExpr.MatchArm(
                                            np,
                                            arm.boundVars(),
                                            ng,
                                            nb,
                                            arm.bodyWideningRank(),
                                            arm.line()));
                        }
                    }
                    HirExpr.MatchElse ne = m.elseArm();
                    if (ne != null) {
                        HirExpr neb = fn.apply(ne.body());
                        if (neb != ne.body()) {
                            ne =
                                    new HirExpr.MatchElse(
                                            ne.var(), neb, ne.bodyWideningRank(), ne.line());
                        }
                    }
                    yield (ns == m.scrutinee() && narms == null && ne == m.elseArm())
                            ? m
                            : new HirExpr.Match(
                                    ns,
                                    m.scrutineeVar(),
                                    narms != null ? narms : m.arms(),
                                    ne,
                                    m.exhaustive(),
                                    m.meta());
                }
                default -> expr.mapChildren(fn);
            };
        }
    }
}
