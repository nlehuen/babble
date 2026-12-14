package org.babblelang.backend.nativecpp;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.CtorInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.FieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppProgramLinker.FunctionEntry;
import org.babblelang.backend.nativecpp.CppProgramLinker.GlobalEntry;
import org.babblelang.backend.nativecpp.CppProgramLinker.ModuleEntry;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.ir.PortabilityChecker;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;

/**
 * Compile-time verifier for the static GC-free / {@code -fno-exceptions} native C++17 subset
 * ({@code babblec -target native-nogc}, {@code -gc none|zero}, {@code BIP050} §6.4, {@code
 * BIP050-I5}).
 *
 * <ul>
 *   <li><b>Level A ({@code -gc none}, deterministic {@code unique} heap):</b> Rejects {@code
 *       shared_ptr} / {@code mut_shared_ptr} reference-counted heap objects, mutable {@code
 *       BabbleCell} closure captures, dynamic strings/collections, {@code parallel (...)}, and C++
 *       exceptions ({@code try}/{@code catch}/{@code throw}), while permitting {@code unique_ptr}
 *       classes/primitive-arrays, zero-RC {@code T*}/{@code loan_ptr} borrows, {@code <= 32} B POD
 *       {@code record}s, {@code Opt<Scalar>}, and immortal static {@code string}/{@code
 *       enum}/stateless-{@code object} singletons.
 *   <li><b>Level B ({@code -gc zero}, zero-heap embedded / ISR):</b> Enforces all Level A rules and
 *       further forbids every dynamic {@code malloc}/{@code free} heap allocation ({@code unique}
 *       classes, heap {@code > 32} B records, and {@code array} allocations).
 * </ul>
 */
final class CppNoGcChecker {
    private final CppProgramLinker linker;
    private final boolean zeroHeap;
    private final String modeTag;
    private final String targetLabel;
    private final Set<Integer> immortalLocalVarIds = new HashSet<>();

    private CppNoGcChecker(CppProgramLinker linker) {
        this.linker = linker;
        this.zeroHeap = linker.options.isZeroHeap();
        this.modeTag = "(-gc " + linker.options.gc() + ") ";
        this.targetLabel = PortabilityChecker.targetLabel(linker.options.target());
    }

    static void check(CppProgramLinker linker) {
        if (!linker.options.isNoGc()) {
            return;
        }
        new CppNoGcChecker(linker).run();
    }

    private void report(int line, String detail) {
        linker.errors.add(
                new PortabilityChecker.Diagnostic(
                        Math.max(0, line), modeTag + detail, targetLabel));
    }

    private static boolean isAutoStdAtoms(ModuleEntry me) {
        return "std/atoms".equals(me.input.displayName());
    }

    private boolean isImmortalSingletonClass(ClassInfo ci) {
        if (ci == null || ci.perEval) {
            return false;
        }
        return ci.hir.isEnum() || (ci.hir.isObject() && ci.fields.isEmpty());
    }

    private boolean isImmortalHeapRef(CppType.HeapRef hr) {
        if (hr.babbleTypeId() != null) {
            ClassInfo byId = linker.objects.classByTypeId(hr.babbleTypeId());
            if (byId != null) {
                return isImmortalSingletonClass(byId);
            }
        }
        for (ClassInfo ci : linker.objects.allClasses) {
            if (ci.runtimeTypeId == hr.runtimeTypeId()) {
                return isImmortalSingletonClass(ci);
            }
        }
        return false;
    }

    private void run() {
        for (ModuleEntry me : linker.modules) {
            checkNativeImports(me);
        }
        checkDeclaredClassesAndInterfaces();
        for (ModuleEntry me : linker.modules) {
            if (isAutoStdAtoms(me)) {
                continue;
            }
            immortalLocalVarIds.clear();
            collectImmortalLocalVarsFromModule(me);
            checkModuleTopLevel(me);
            for (FunctionEntry fe : me.functions.values()) {
                checkFunction(me, fe);
            }
        }
    }

    private void checkNativeImports(ModuleEntry me) {
        for (LoweringTargets.NativeImportSpec spec : me.input.hir().nativeImports()) {
            if ("rt".equals(spec.namespace())) {
                report(
                        spec.line(),
                        "desktop POSIX runtime module '"
                                + me.input.displayName()
                                + "' ('native.rt."
                                + spec.symbol()
                                + "') is not available; bind embedded C APIs via 'axiom native.c.<symbol>'");
            } else if ("c".equals(spec.namespace()) && spec.returnIsString()) {
                report(
                        spec.line(),
                        "'axiom native.c."
                                + spec.symbol()
                                + "' returning 'string' allocates a reference-counted RcStr (-gc rc)");
            }
        }
    }

    private void checkDeclaredClassesAndInterfaces() {
        for (IfaceInfo ii : linker.objects.allIfaces) {
            if (isAutoStdAtoms(ii.mod)) {
                continue;
            }
            if (ii.perEval && !ii.captures.isEmpty()) {
                report(
                        ii.hir.line(),
                        "local interface '"
                                + ii.hir.displayName()
                                + "' capturing outer variables requires shared environment (-gc rc)");
            }
        }
        for (ClassInfo ci : linker.objects.allClasses) {
            if (isAutoStdAtoms(ci.mod)) {
                continue;
            }
            int line = ci.hir.line();
            String clsName = ci.shape.name();
            if (ci.perEval && !ci.captures.isEmpty()) {
                report(
                        line,
                        "local class '"
                                + clsName
                                + "' capturing outer variables requires shared environment (-gc rc)");
            }
            if (ci.hir.isObject() && !ci.fields.isEmpty()) {
                report(
                        line,
                        "stateful 'object' singleton '"
                                + clsName
                                + "' requires mut_shared_ptr (-gc rc); use stateless 'object' or 'unique' class");
            }
            for (FieldInfo fi : ci.fields) {
                checkStoredFieldType(fi.type(), line, "field '" + clsName + "." + fi.name() + "'");
            }
            Set<String> enumImmortalMembers = new HashSet<>();
            if (ci.hir.isEnum() && ci.hir.enumInfo() != null) {
                enumImmortalMembers.add("values");
                enumImmortalMembers.add("valueOf");
                enumImmortalMembers.add("fromValue");
                for (var ec : ci.hir.enumInfo().constants()) {
                    enumImmortalMembers.add(ec.name());
                }
                enumImmortalMembers.addAll(ci.hir.enumInfo().aliases().keySet());
            }
            for (Map.Entry<String, CppType> sf : ci.staticFieldTypes.entrySet()) {
                if (enumImmortalMembers.contains(sf.getKey())) {
                    continue;
                }
                checkStoredFieldType(
                        sf.getValue(), line, "static member '" + clsName + "." + sf.getKey() + "'");
            }
            for (CtorInfo ctor : ci.ctors) {
                for (int i = 0; i < ctor.paramTypes().size(); i++) {
                    HirParam p = ctor.params().get(i);
                    checkValueType(
                            ctor.paramTypes().get(i),
                            p.line() > 0 ? p.line() : line,
                            "constructor parameter '" + p.name() + "' of '" + clsName + "'");
                    if (p.defaultValue() != null) {
                        checkExpr(ci.mod, null, p.defaultValue());
                    }
                }
                if (ctor.hir() != null) {
                    for (HirVar dv : ctor.hir().declaredVars()) {
                        checkDeclaredVar(ci.mod, dv, line);
                    }
                    for (HirExpr s : ctor.hir().body()) {
                        checkExpr(ci.mod, null, s);
                    }
                }
            }
            for (HirVar dv : ci.hir.declaredVars()) {
                checkDeclaredVar(ci.mod, dv, line);
            }
            for (HirExpr s : ci.hir.body()) {
                checkExpr(ci.mod, null, s);
            }
            if (ci.hir.staticBlock() != null) {
                for (HirExpr s : ci.hir.staticBlock().body()) {
                    checkExpr(ci.mod, null, s);
                }
            }
        }
    }

    private void checkModuleTopLevel(ModuleEntry me) {
        HirModule hir = me.input.hir();
        Set<String> runtimeTopLevelDefs = new HashSet<>();
        Set<String> reassignedTopLevelNames = new HashSet<>();
        collectRuntimeTopLevelDefNames(
                hir.topLevelStatements(), runtimeTopLevelDefs, reassignedTopLevelNames);
        Set<String> staticBindingDefs = new HashSet<>();
        staticBindingDefs.addAll(me.topLevelFnBindings.keySet());
        staticBindingDefs.addAll(me.topLevelClassBindings.keySet());
        staticBindingDefs.addAll(me.topLevelIfaceBindings.keySet());
        collectStaticImportAndObjectDefNames(
                me, hir.topLevelStatements(), reassignedTopLevelNames, staticBindingDefs);

        for (GlobalEntry ge : me.globals.values()) {
            if (!runtimeTopLevelDefs.contains(ge.name()) || staticBindingDefs.contains(ge.name())) {
                continue;
            }
            checkStoredFieldType(
                    ge.type(),
                    findTopLevelDefLine(hir.topLevelStatements(), ge.name()),
                    "top-level binding '"
                            + ge.name()
                            + "' (allocate 'unique' heap values inside a function)");
        }
        for (HirExpr stmt : hir.topLevelStatements()) {
            checkExpr(me, null, stmt);
        }
    }

    private static void collectRuntimeTopLevelDefNames(
            List<HirExpr> stmts, Set<String> defs, Set<String> reassigned) {
        for (HirExpr stmt : stmts) {
            if (stmt == null) continue;
            if (stmt instanceof HirExpr.Block b && !b.opensNamespaceScope()) {
                collectRuntimeTopLevelDefNames(b.statements(), defs, reassigned);
            } else if (stmt instanceof HirExpr.Literally l) {
                collectRuntimeTopLevelDefNames(List.of(l.body()), defs, reassigned);
            } else if (stmt instanceof HirExpr.Def d && d.var() == null) {
                defs.add(d.name());
            } else if (stmt instanceof HirExpr.NameAssign na) {
                reassigned.add(na.name());
            }
        }
    }

    private void collectStaticImportAndObjectDefNames(
            ModuleEntry me, List<HirExpr> stmts, Set<String> reassigned, Set<String> out) {
        for (HirExpr stmt : stmts) {
            if (stmt == null) continue;
            if (stmt instanceof HirExpr.Block b && !b.opensNamespaceScope()) {
                collectStaticImportAndObjectDefNames(me, b.statements(), reassigned, out);
            } else if (stmt instanceof HirExpr.Literally l) {
                collectStaticImportAndObjectDefNames(me, List.of(l.body()), reassigned, out);
            } else if (stmt instanceof HirExpr.Def d && d.var() == null && d.value() != null) {
                if (reassigned.contains(d.name())) {
                    continue;
                }
                HirExpr raw = CppHirPredicates.unwrapCallee(d.value());
                if (raw instanceof HirExpr.ClassExpr ce) {
                    ClassInfo ci = linker.objects.classInModule(me.index, ce.classId());
                    if (isImmortalSingletonClass(ci) || (ci != null && !ci.hir.isObject())) {
                        out.add(d.name());
                    }
                } else if (raw instanceof HirExpr.InterfaceExpr) {
                    out.add(d.name());
                } else if (raw instanceof HirExpr.FunctionRef fr) {
                    FunctionEntry fe = me.functions.get(fr.functionId());
                    if (fe != null && !fe.hasEnv()) {
                        out.add(d.name());
                    }
                } else if (isStaticImportCall(raw)
                        || (raw instanceof HirExpr.Const cst && cst.value() == null)) {
                    out.add(d.name());
                }
            }
        }
    }

    private static boolean isStaticImportCall(HirExpr expr) {
        if (expr instanceof HirExpr.DynamicCall dc) {
            HirExpr cal = CppHirPredicates.unwrapCallee(dc.callee());
            if (cal instanceof HirExpr.NameRead nr) {
                return "import".equals(nr.name()) || "importe".equals(nr.name());
            }
        }
        return false;
    }

    private static int findTopLevelDefLine(List<HirExpr> stmts, String name) {
        for (HirExpr s : stmts) {
            if (s instanceof HirExpr.Def d && name.equals(d.name())) {
                return d.meta().line();
            }
            if (s instanceof HirExpr.Block b) {
                int inner = findTopLevelDefLine(b.statements(), name);
                if (inner > 0) return inner;
            }
        }
        return 1;
    }

    private void checkFunction(ModuleEntry me, FunctionEntry fe) {
        HirFunction fn = fe.hir();
        int line = fn.line();
        if (fn.isInterfaceDefault()) {
            report(
                    line,
                    "interface default method '"
                            + fe.frameSymbol()
                            + "' requires boxed shared receiver (-gc rc)");
            return;
        }
        if (!(fe.returnType() instanceof CppType.AnyRef && onlyReturnsNull(fn.body()))) {
            checkValueType(
                    fe.returnType(), line, "return type of function '" + fe.frameSymbol() + "'");
        }
        for (int i = 0; i < fn.params().size(); i++) {
            HirParam p = fn.params().get(i);
            int pLine = p.line() > 0 ? p.line() : line;
            if (p.var() != null && p.var().cell()) {
                report(
                        pLine,
                        "mutable closure capture cell ('var "
                                + p.name()
                                + "') requires mut_shared_ptr (-gc rc)");
            }
            checkValueType(
                    fe.paramTypes().get(i),
                    pLine,
                    "parameter '" + p.name() + "' of '" + fe.frameSymbol() + "'");
            if (p.defaultValue() != null) {
                checkExpr(me, fe, p.defaultValue());
            }
        }
        for (HirVar dv : fn.declaredVars()) {
            checkDeclaredVar(me, dv, line);
        }
        for (HirExpr s : fn.body()) {
            checkExpr(me, fe, s);
        }
    }

    private void checkDeclaredVar(ModuleEntry me, HirVar dv, int fallbackLine) {
        if (dv == null) return;
        if (dv.cell()) {
            report(
                    fallbackLine,
                    "mutable closure capture cell ('var "
                            + dv.name()
                            + "') requires mut_shared_ptr (-gc rc)");
            return;
        }
        if (dv.kind() == VariableKind.THIS
                || dv.kind() == VariableKind.RECURSE
                || "this".equals(dv.name())
                || "$recurse".equals(dv.name())
                || immortalLocalVarIds.contains(dv.id())
                || me.localFnAliasVars.containsKey(dv.id())
                || me.localClassAliasVars.containsKey(dv.id())
                || me.localBuiltinAliasVars.containsKey(dv.id())) {
            return;
        }
        CppType vt = linker.objects.resolveVarPayloadType(me, dv);
        checkValueType(vt, fallbackLine, "local variable '" + dv.name() + "'");
    }

    private void checkStoredFieldType(CppType type, int line, String where) {
        if (type == null) return;
        switch (type) {
            case CppType.Scalar ignored -> {}
            case CppType.OptScalar ignored -> {}
            case CppType.PodRecord ignored -> {}
            case CppType.UnitType ignored -> {}
            case CppType.Str ignored -> {}
            case CppType.HeapRef hr -> {
                if (!isImmortalHeapRef(hr)) {
                    report(
                            line,
                            where
                                    + " has reference-counted type '"
                                    + hr.cppName()
                                    + "' (-gc rc); stored fields must be scalars, <= 32 B POD records, Opt<Scalar>, or immortal enums");
                }
            }
            case CppType.Exc ignored ->
                    report(
                            line,
                            where + " uses exception type (unsupported under -fno-exceptions)");
            case CppType.AnyRef ignored ->
                    report(
                            line,
                            where
                                    + " has boxed/polymorphic reference type 'any'/interface requiring shared reference counting (-gc rc)");
            case CppType.Unsupported u -> report(line, where + ": " + u.reason());
        }
    }

    private void checkValueType(CppType type, int line, String where) {
        if (type == null) return;
        switch (type) {
            case CppType.Scalar ignored -> {}
            case CppType.OptScalar ignored -> {}
            case CppType.PodRecord ignored -> {}
            case CppType.UnitType ignored -> {}
            case CppType.Str ignored -> {}
            case CppType.HeapRef hr -> checkHeapRefType(hr, line, where);
            case CppType.Exc ignored ->
                    report(
                            line,
                            where + " uses exception type (unsupported under -fno-exceptions)");
            case CppType.AnyRef ignored ->
                    report(
                            line,
                            where
                                    + " has boxed/polymorphic reference type requiring shared reference counting (-gc rc)");
            case CppType.Unsupported u -> report(line, where + ": " + u.reason());
        }
    }

    private void checkHeapRefType(CppType.HeapRef hr, int line, String where) {
        if (isImmortalHeapRef(hr)) {
            return;
        }
        String sn = hr.structName();
        if ("babble::BabbleList".equals(sn)
                || "babble::BabbleMap".equals(sn)
                || "babble::BabbleSet".equals(sn)
                || "babble::BabbleTuple".equals(sn)
                || "babble::BabbleRange".equals(sn)) {
            report(
                    line,
                    where
                            + " uses reference-counted container '"
                            + sn
                            + "' (-gc rc); use arrays or <= 32 B POD records");
            return;
        }
        if ("babble::BabbleRefArray".equals(sn)) {
            report(
                    line,
                    where
                            + " uses 'array' of reference elements (BabbleRefArray stores shared pointers; use array of scalar or <= 32 B POD record)");
            return;
        }
        if (hr.isRawPointer()) {
            return;
        }
        if (hr.isUniquePtr() || hr.isLoanPtr()) {
            if (zeroHeap) {
                report(
                        line,
                        where
                                + " uses heap-allocated '"
                                + hr.cppName()
                                + "'; -gc zero forbids dynamic malloc/free (use -gc none for deterministic unique heap, or <= 32 B POD record)");
            }
            return;
        }
        report(
                line,
                where
                        + " has shared reference-counted type '"
                        + hr.cppName()
                        + "' (-gc rc); use 'unique', 'borrowed', or a <= 32 B pure-scalar 'record'");
    }

    private void checkExpr(ModuleEntry me, FunctionEntry currentFn, HirExpr expr) {
        if (expr == null) return;
        int line = expr.meta() != null ? expr.meta().line() : 0;
        CppTypes.TypeResolver resolver = linker.objects.forModule(me);
        switch (expr) {
            case HirExpr.Try t ->
                    report(line, "'try'/'catch'/'finally' is not supported (-fno-exceptions)");
            case HirExpr.Throw t -> report(line, "'throw' is not supported (-fno-exceptions)");
            case HirExpr.Parallel p ->
                    report(
                            line,
                            "'parallel' requires shared reference counting and pthreads (-gc rc)");
            case HirExpr.MakeOverloadSet mos ->
                    report(line, "'overload' set allocation requires shared heap (-gc rc)");
            case HirExpr.CoreCollectionRef ignored ->
                    report(
                            line,
                            "collection constructor requires shared reference counting (-gc rc)");
            case HirExpr.CoreCollectionCall ccc ->
                    report(
                            line,
                            "'"
                                    + ccc.collectionKind()
                                    + "' allocation requires shared reference counting (-gc rc)");
            case HirExpr.CoreExceptionRef ignored ->
                    report(line, "'exception(...)' is not supported (-fno-exceptions)");
            case HirExpr.Range r -> {
                report(
                        line,
                        "first-class 'range' object requires shared_ptr (-gc rc); 'for (i in a..<b)' loops remain supported");
                checkExpr(me, currentFn, r.start());
                checkExpr(me, currentFn, r.end());
            }
            case HirExpr.InterfaceCall ic -> {
                report(
                        line,
                        "polymorphic interface call '."
                                + ic.memberName()
                                + "(...)' requires boxed shared references (-gc rc)");
                checkExpr(me, currentFn, ic.receiver());
                for (HirExpr a : ic.args()) checkExpr(me, currentFn, a);
            }
            case HirExpr.RecurseRef ignored -> {
                if (currentFn != null && currentFn.hasEnv()) {
                    report(
                            line,
                            "escaping 'recurse' value in capturing closure requires shared environment (-gc rc)");
                }
            }
            case HirExpr.FunctionRef fr -> {
                FunctionEntry target = me.functions.get(fr.functionId());
                if (target != null && target.hasEnv()) {
                    report(
                            line,
                            "escaping closure '"
                                    + target.frameSymbol()
                                    + "' capturing outer scope requires shared environment (-gc rc)");
                }
            }
            case HirExpr.NameRead nr -> {
                if ("args".equals(nr.name()) && !me.globals.containsKey("args")) {
                    report(line, "CLI 'args' list requires shared reference counting (-gc rc)");
                }
            }
            case HirExpr.EnumOp eo -> {
                if (eo.op() == HirExpr.EnumOpKind.VALUES) {
                    report(line, "'Enum.values()' allocates a shared list (-gc rc)");
                }
                checkExpr(me, currentFn, eo.receiver());
                checkExpr(me, currentFn, eo.arg());
            }
            case HirExpr.ArrayCreate ac -> {
                if (zeroHeap) {
                    report(
                            line,
                            "dynamic 'array' allocation is forbidden in -gc zero (use -gc none for deterministic unique arrays)");
                }
                CppType arrT = CppTypes.fromExpr(ac, resolver);
                if (arrT instanceof CppType.HeapRef hr
                        && "babble::BabbleRefArray".equals(hr.structName())) {
                    report(
                            line,
                            "'array' of reference elements stores shared pointers (-gc rc); use array of scalar or <= 32 B POD record");
                }
                for (HirExpr a : ac.args()) checkExpr(me, currentFn, a);
            }
            case HirExpr.DirectNew dn -> {
                ClassInfo ci = resolveDirectNewClass(me, dn);
                if (zeroHeap && (ci == null || !ci.isPodRecord)) {
                    report(
                            line,
                            "heap object allocation"
                                    + (ci != null ? " '" + ci.shape.name() + "'" : "")
                                    + " is forbidden in -gc zero (only <= 32 B pure-scalar 'record's are stack-allocated)");
                }
                for (HirExpr a : dn.args()) checkExpr(me, currentFn, a);
            }
            case HirExpr.RecordReuse rr -> {
                if (zeroHeap) {
                    report(line, "heap record reuse is forbidden in -gc zero");
                }
                checkExpr(me, currentFn, rr.target());
                for (HirExpr a : rr.args()) checkExpr(me, currentFn, a);
            }
            case HirExpr.Binary b -> {
                if (b.op() == HirExpr.BinaryOp.ADD
                        && CppTypes.fromExpr(b, resolver) instanceof CppType.Str) {
                    report(
                            line,
                            "dynamic string concatenation ('+') allocates a reference-counted RcStr (-gc rc); use static string literals");
                }
                checkExpr(me, currentFn, b.left());
                checkExpr(me, currentFn, b.right());
            }
            case HirExpr.CoreMethodCall cm -> {
                CppType resT = CppTypes.fromExpr(cm, resolver);
                if (resT instanceof CppType.Str) {
                    report(
                            line,
                            "string method '"
                                    + cm.memberName()
                                    + "' allocates a reference-counted RcStr (-gc rc)");
                } else if (zeroHeap && resT instanceof CppType.HeapRef) {
                    report(
                            line,
                            "method '"
                                    + cm.memberName()
                                    + "' allocates on the heap (forbidden in -gc zero)");
                }
                checkExpr(me, currentFn, cm.receiver());
                for (HirExpr a : cm.args()) checkExpr(me, currentFn, a);
            }
            case HirExpr.JavaMethodCall jmc -> {
                Class<?> retCls =
                        jmc.target() != null && jmc.target().method() != null
                                ? jmc.target().method().getReturnType()
                                : null;
                String mName =
                        jmc.target() != null && jmc.target().method() != null
                                ? jmc.target().method().getName()
                                : "<method>";
                CppType resT = CppTypes.fromExpr(jmc, resolver);
                if (retCls == String.class || resT instanceof CppType.Str) {
                    report(
                            line,
                            "string method '"
                                    + mName
                                    + "' allocates a reference-counted RcStr (-gc rc)");
                } else if (zeroHeap
                        && ((retCls != null && retCls.isArray())
                                || resT instanceof CppType.HeapRef)) {
                    report(
                            line,
                            "method '" + mName + "' allocates on the heap (forbidden in -gc zero)");
                }
                checkExpr(me, currentFn, jmc.receiver());
                for (HirExpr a : jmc.args()) checkExpr(me, currentFn, a);
            }
            case HirExpr.DirectBabbleCall c -> {
                HirExpr rawCal = CppHirPredicates.unwrapCallee(c.callee());
                if (!(rawCal instanceof HirExpr.FunctionRef)) {
                    checkExpr(me, currentFn, c.callee());
                }
                for (HirExpr a : c.args()) checkExpr(me, currentFn, a);
            }
            case HirExpr.DynamicCall dc -> checkDynamicCall(me, currentFn, dc, resolver);
            case HirExpr.Def d -> {
                if (d.var() != null) {
                    checkDeclaredVar(me, d.var(), line);
                }
                checkExpr(me, currentFn, d.value());
            }
            case HirExpr.VarAssign va -> checkExpr(me, currentFn, va.value());
            case HirExpr.NameAssign na -> checkExpr(me, currentFn, na.value());
            case HirExpr.ThisFieldInit fi -> checkExpr(me, currentFn, fi.value());
            case HirExpr.ThisFieldAssign fa -> {
                checkExpr(me, currentFn, fa.receiver());
                checkExpr(me, currentFn, fa.value());
            }
            case HirExpr.ThisFieldGet fg -> checkExpr(me, currentFn, fg.receiver());
            case HirExpr.DynamicSelect ds -> checkExpr(me, currentFn, ds.receiver());
            case HirExpr.DynamicFieldAssign da -> {
                checkExpr(me, currentFn, da.receiver());
                checkExpr(me, currentFn, da.value());
            }
            case HirExpr.ArrayOp ao -> {
                checkExpr(me, currentFn, ao.receiver());
                for (HirExpr a : ao.args()) checkExpr(me, currentFn, a);
            }
            case HirExpr.Unary u -> checkExpr(me, currentFn, u.operand());
            case HirExpr.Logic l -> {
                checkExpr(me, currentFn, l.left());
                checkExpr(me, currentFn, l.right());
            }
            case HirExpr.Is is -> checkExpr(me, currentFn, is.left());
            case HirExpr.As as -> checkExpr(me, currentFn, as.left());
            case HirExpr.NonNull nn -> checkExpr(me, currentFn, nn.operand());
            case HirExpr.SpreadAdapt sa -> checkExpr(me, currentFn, sa.value());
            case HirExpr.Block b -> {
                for (HirExpr s : b.statements()) checkExpr(me, currentFn, s);
            }
            case HirExpr.If i -> {
                checkExpr(me, currentFn, i.cond());
                checkExpr(me, currentFn, i.thenBranch());
                checkExpr(me, currentFn, i.elseBranch());
            }
            case HirExpr.While w -> {
                checkExpr(me, currentFn, w.cond());
                checkExpr(me, currentFn, w.body());
            }
            case HirExpr.For f -> {
                if (f.countedRange() != null) {
                    checkExpr(me, currentFn, f.countedRange().start());
                    checkExpr(me, currentFn, f.countedRange().end());
                    checkExpr(me, currentFn, f.countedRange().step());
                    for (HirExpr s : f.body()) checkExpr(me, currentFn, s);
                } else {
                    CppType iterT = CppTypes.fromExpr(f.iterable(), resolver);
                    if (!(iterT instanceof CppType.HeapRef hr
                            && (hr.arrayElemKind().isPrimitive() || hr.podArrayElem() != null))) {
                        report(
                                line,
                                "'for' loop over general dynamic iterable requires boxed BabbleAny iterator (-gc rc); iterate over a range ('0..<n') or typed scalar/POD array");
                    }
                    checkExpr(me, currentFn, f.iterable());
                    for (HirExpr s : f.body()) checkExpr(me, currentFn, s);
                }
            }
            case HirExpr.Match m -> {
                checkExpr(me, currentFn, m.scrutinee());
                for (var arm : m.arms()) {
                    checkPattern(me, currentFn, arm.pattern(), line);
                    checkExpr(me, currentFn, arm.guard());
                    checkExpr(me, currentFn, arm.body());
                }
                if (m.elseArm() != null) {
                    checkExpr(me, currentFn, m.elseArm().body());
                }
            }
            case HirExpr.Break b -> checkExpr(me, currentFn, b.value());
            case HirExpr.Return r -> checkExpr(me, currentFn, r.value());
            case HirExpr.SuperCall sc -> {
                for (HirCallArg a : sc.args()) checkExpr(me, currentFn, a.value());
            }
            case HirExpr.SelfRecurseCall src -> {
                for (HirExpr a : src.args()) checkExpr(me, currentFn, a);
            }
            case HirExpr.SelfTailCall stc -> {
                for (HirCallArg a : stc.args()) checkExpr(me, currentFn, a.value());
            }
            case HirExpr.DirectStaticMethodCall smc -> {
                checkExpr(me, currentFn, smc.receiver());
                for (HirExpr a : smc.args()) checkExpr(me, currentFn, a);
            }
            case HirExpr.DirectThisMethodCall tmc -> {
                checkExpr(me, currentFn, tmc.receiver());
                for (HirCallArg a : tmc.args()) checkExpr(me, currentFn, a.value());
            }
            case HirExpr.SafeCall sc -> {
                checkExpr(me, currentFn, sc.receiver());
                for (HirCallArg a : sc.args()) checkExpr(me, currentFn, a.value());
            }
            case HirExpr.OverloadSelect os -> checkExpr(me, currentFn, os.set());
            case HirExpr.OverloadDispatch od -> {
                report(
                        line,
                        "dynamic overload dispatch requires boxed BabbleAny arguments (-gc rc)");
                checkExpr(me, currentFn, od.callee());
                for (HirExpr a : od.args()) checkExpr(me, currentFn, a);
            }
            case HirExpr.Move m -> checkExpr(me, currentFn, m.operand());
            case HirExpr.Freeze f -> checkExpr(me, currentFn, f.operand());
            case HirExpr.Narrow n -> checkExpr(me, currentFn, n.operand());
            case HirExpr.Convert cv -> {
                if (CppTypes.fromExpr(cv, resolver) instanceof CppType.Str
                        && !(CppTypes.fromExpr(cv.operand(), resolver) instanceof CppType.Str)) {
                    report(
                            line,
                            "converting value to 'string' allocates a reference-counted RcStr (-gc rc)");
                }
                checkExpr(me, currentFn, cv.operand());
            }
            case HirExpr.ProvenConvert pv -> checkExpr(me, currentFn, pv.operand());
            case HirExpr.Widen w -> checkExpr(me, currentFn, w.operand());
            case HirExpr.Literally l -> checkExpr(me, currentFn, l.body());
            case HirExpr.TypeApply ta -> checkExpr(me, currentFn, ta.inner());
            default -> {}
        }
    }

    private void checkPattern(ModuleEntry me, FunctionEntry currentFn, HirPattern pat, int line) {
        if (pat == null) return;
        switch (pat) {
            case HirPattern.Or o -> {
                for (HirPattern alt : o.alternatives()) checkPattern(me, currentFn, alt, line);
            }
            case HirPattern.Bind b -> {
                checkDeclaredVar(me, b.var(), line);
                checkPattern(me, currentFn, b.inner(), line);
            }
            case HirPattern.SequenceDestructure sd -> {
                if (sd.restVar() != null) {
                    checkDeclaredVar(me, sd.restVar(), line);
                }
                for (HirPattern el : sd.elemPatterns()) checkPattern(me, currentFn, el, line);
            }
            case HirPattern.RecordDestructure rd -> {
                for (HirPattern f : rd.fieldPatterns()) checkPattern(me, currentFn, f, line);
            }
            case HirPattern.ValueExpr ve -> checkExpr(me, currentFn, ve.expr());
            case HirPattern.Relational rel -> checkExpr(me, currentFn, rel.rhs());
            case HirPattern.Membership mb -> checkExpr(me, currentFn, mb.container());
            case HirPattern.RangeTest rt -> {
                checkExpr(me, currentFn, rt.lo());
                checkExpr(me, currentFn, rt.hi());
                checkExpr(me, currentFn, rt.step());
            }
            default -> {}
        }
    }

    private void checkDynamicCall(
            ModuleEntry me,
            FunctionEntry currentFn,
            HirExpr.DynamicCall dc,
            CppTypes.TypeResolver resolver) {
        int line = dc.meta().line();
        HirExpr cal = CppHirPredicates.unwrapCallee(dc.callee());
        if (cal instanceof HirExpr.NameRead nr && !me.globals.containsKey(nr.name())) {
            String bName = nr.name();
            if ("str".equals(bName) || "string".equals(bName)) {
                report(
                        line,
                        "built-in '"
                                + bName
                                + "(...)' allocates a reference-counted RcStr (-gc rc)");
            } else if (zeroHeap
                    && ("print".equals(bName)
                            || "println".equals(bName)
                            || "affiche".equals(bName)
                            || "afficherc".equals(bName))) {
                for (HirCallArg a : dc.args()) {
                    if (!"to".equals(a.name())
                            && CppTypes.fromExpr(a.value(), resolver)
                                    instanceof CppType.PodRecord) {
                        report(
                                line,
                                "printing a 'record' directly boxes it on the heap (-gc none); print its scalar fields in -gc zero");
                    }
                }
            }
        }
        if (zeroHeap) {
            ClassInfo constructed = resolveDynamicConstructedClass(me, cal);
            if (constructed != null && !constructed.isPodRecord) {
                report(
                        line,
                        "heap object allocation '"
                                + constructed.shape.name()
                                + "' is forbidden in -gc zero (only <= 32 B pure-scalar 'record's are stack-allocated)");
            }
        }
        if (!(cal instanceof HirExpr.FunctionRef)) {
            checkExpr(me, currentFn, dc.callee());
        }
        for (HirCallArg a : dc.args()) {
            if (a.spread()) {
                report(line, "spread call argument requires dynamic heap vector (-gc rc)");
            }
            checkExpr(me, currentFn, a.value());
        }
    }

    private ClassInfo resolveDirectNewClass(ModuleEntry me, HirExpr.DirectNew dn) {
        if (dn.classTypeId() != null) {
            ClassInfo byId = linker.objects.classByTypeId(dn.classTypeId());
            if (byId != null) return byId;
        }
        if (dn.classId() >= 0) {
            ClassInfo local = linker.objects.classInModule(me.index, dn.classId());
            if (local != null) return local;
        }
        if (dn.classRef() != null) {
            return resolveDynamicConstructedClass(me, CppHirPredicates.unwrapCallee(dn.classRef()));
        }
        return null;
    }

    private ClassInfo resolveDynamicConstructedClass(ModuleEntry me, HirExpr cal) {
        if (cal instanceof HirExpr.ClassExpr ce) {
            return linker.objects.classInModule(me.index, ce.classId());
        }
        if (cal instanceof HirExpr.VarRead vr
                && me.localClassAliasVars.containsKey(vr.var().id())) {
            return linker.objects.classInModule(
                    me.index, me.localClassAliasVars.get(vr.var().id()));
        }
        if (cal instanceof HirExpr.NameRead nr && me.topLevelClassBindings.containsKey(nr.name())) {
            return linker.objects.classInModule(me.index, me.topLevelClassBindings.get(nr.name()));
        }
        return null;
    }

    private void collectImmortalLocalVarsFromModule(ModuleEntry me) {
        for (HirExpr s : me.input.hir().topLevelStatements()) {
            collectImmortalLocalVars(me, s);
        }
        for (FunctionEntry fe : me.functions.values()) {
            for (HirExpr s : fe.hir().body()) {
                collectImmortalLocalVars(me, s);
            }
        }
        for (ClassInfo ci : linker.objects.allClasses) {
            if (ci.mod != me) continue;
            for (HirExpr s : ci.hir.body()) collectImmortalLocalVars(me, s);
            for (CtorInfo ctor : ci.ctors) {
                if (ctor.hir() != null) {
                    for (HirExpr s : ctor.hir().body()) collectImmortalLocalVars(me, s);
                }
            }
        }
    }

    private void collectImmortalLocalVars(ModuleEntry me, HirExpr expr) {
        if (expr == null) return;
        switch (expr) {
            case HirExpr.Def d -> {
                collectImmortalLocalVars(me, d.value());
                if (d.var() != null
                        && !d.var().mutable()
                        && !d.var().cell()
                        && isImmortalOrNullExpr(me, d.value())) {
                    immortalLocalVarIds.add(d.var().id());
                }
            }
            case HirExpr.Block b -> {
                for (HirExpr s : b.statements()) collectImmortalLocalVars(me, s);
            }
            case HirExpr.If i -> {
                collectImmortalLocalVars(me, i.cond());
                collectImmortalLocalVars(me, i.thenBranch());
                collectImmortalLocalVars(me, i.elseBranch());
            }
            case HirExpr.While w -> {
                collectImmortalLocalVars(me, w.cond());
                collectImmortalLocalVars(me, w.body());
            }
            case HirExpr.For f -> {
                for (HirExpr s : f.body()) collectImmortalLocalVars(me, s);
            }
            case HirExpr.Match m -> {
                collectImmortalLocalVars(me, m.scrutinee());
                for (var arm : m.arms()) {
                    collectImmortalLocalVars(me, arm.guard());
                    collectImmortalLocalVars(me, arm.body());
                }
                if (m.elseArm() != null) collectImmortalLocalVars(me, m.elseArm().body());
            }
            default -> {}
        }
    }

    private boolean isImmortalOrNullExpr(ModuleEntry me, HirExpr expr) {
        if (expr == null) return false;
        HirExpr raw = CppHirPredicates.unwrapCallee(expr);
        return switch (raw) {
            case HirExpr.Const cst -> cst.value() == null || cst.value() instanceof String;
            case HirExpr.EnumConstRef ignored -> true;
            case HirExpr.InterfaceExpr ignored -> true;
            case HirExpr.ClassExpr ce -> {
                ClassInfo ci = linker.objects.classInModule(me.index, ce.classId());
                yield isImmortalSingletonClass(ci) || (ci != null && !ci.hir.isObject());
            }
            case HirExpr.FunctionRef fr -> {
                FunctionEntry fe = me.functions.get(fr.functionId());
                yield fe != null && !fe.hasEnv();
            }
            case HirExpr.NameRead nr ->
                    me.staticImportTargets.containsKey(nr.name())
                            || me.topLevelFnBindings.containsKey(nr.name())
                            || me.topLevelClassBindings.containsKey(nr.name())
                            || me.topLevelIfaceBindings.containsKey(nr.name());
            case HirExpr.VarRead vr -> immortalLocalVarIds.contains(vr.var().id());
            case HirExpr.ModuleExportGet meg -> {
                if (meg.target() == null) yield false;
                ModuleEntry ext =
                        linker.findExternalModule(
                                me, meg.target().moduleKey(), meg.target().moduleName());
                if (ext == null) yield false;
                String exp = meg.target().name();
                yield ext.topLevelFnBindings.containsKey(exp)
                        || ext.topLevelClassBindings.containsKey(exp)
                        || ext.topLevelIfaceBindings.containsKey(exp);
            }
            case HirExpr.DynamicCall dc -> isStaticImportCall(dc);
            default -> false;
        };
    }

    private static boolean onlyReturnsNull(List<HirExpr> body) {
        if (body.isEmpty()) return true;
        for (int i = 0; i < body.size() - 1; i++) {
            if (hasNonNullExplicitReturn(body.get(i))) return false;
        }
        return isAlwaysNullTail(body.get(body.size() - 1));
    }

    private static boolean isAlwaysNullTail(HirExpr expr) {
        if (expr == null) return true;
        HirExpr raw = CppHirPredicates.unwrapCallee(expr);
        return switch (raw) {
            case HirExpr.Const cst -> cst.value() == null;
            case HirExpr.Return r -> r.value() == null || isAlwaysNullTail(r.value());
            case HirExpr.Block b -> onlyReturnsNull(b.statements());
            case HirExpr.If i ->
                    i.elseBranch() != null
                            && isAlwaysNullTail(i.thenBranch())
                            && isAlwaysNullTail(i.elseBranch());
            default -> false;
        };
    }

    private static boolean hasNonNullExplicitReturn(HirExpr expr) {
        if (expr == null) return false;
        return switch (expr) {
            case HirExpr.Return r -> r.value() != null && !isAlwaysNullTail(r.value());
            case HirExpr.Block b ->
                    b.statements().stream().anyMatch(CppNoGcChecker::hasNonNullExplicitReturn);
            case HirExpr.If i ->
                    hasNonNullExplicitReturn(i.thenBranch())
                            || hasNonNullExplicitReturn(i.elseBranch());
            case HirExpr.While w -> hasNonNullExplicitReturn(w.body());
            case HirExpr.For f ->
                    f.body().stream().anyMatch(CppNoGcChecker::hasNonNullExplicitReturn);
            case HirExpr.Match m ->
                    m.arms().stream().anyMatch(a -> hasNonNullExplicitReturn(a.body()))
                            || (m.elseArm() != null
                                    && hasNonNullExplicitReturn(m.elseArm().body()));
            default -> false;
        };
    }
}
