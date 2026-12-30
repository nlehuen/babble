package org.babblelang.ir;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.analysis.model.CoreRuntimeTypes;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.LogicalPaths;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.ir.hir.HirArrayElementType;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirEnumInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;

/**
 * Target-neutral portability checker for non-JVM AOT backends ({@link CompilationTarget#WASM_JS}
 * and {@link CompilationTarget#WASM_BARE}) ({@code BIP025-I0}).
 *
 * <p>Rejects JVM-only constructs ({@code java.*}/{@code javax.*}/{@code jdk.*} calls, Java
 * interface implementations, dynamic {@code import(expr)}, and non-portable JDK methods) with clean
 * {@code Error: Not supported on target wasm: ...} diagnostics.
 */
public final class PortabilityChecker {
    private static final Set<String> PORTABLE_STRING_METHODS =
            Set.of(
                    "length",
                    "isEmpty",
                    "isBlank",
                    "charAt",
                    "substring",
                    "indexOf",
                    "lastIndexOf",
                    "startsWith",
                    "endsWith",
                    "contains",
                    "replace",
                    "trim",
                    "strip",
                    "toLowerCase",
                    "toUpperCase",
                    "equals",
                    "equalsIgnoreCase",
                    "compareTo",
                    "hashCode",
                    "toString",
                    "concat",
                    "repeat",
                    "split",
                    "toCharArray",
                    "copyValueOf");

    private static final Set<String> PORTABLE_COLLECTION_METHODS =
            Set.of(
                    "size",
                    "isEmpty",
                    "clear",
                    "contains",
                    "containsKey",
                    "containsValue",
                    "add",
                    "addAll",
                    "remove",
                    "removeAt",
                    "comparator",
                    "get",
                    "getFirst",
                    "getLast",
                    "set",
                    "indexOf",
                    "lastIndexOf",
                    "subList",
                    "put",
                    "putAll",
                    "getOrDefault",
                    "getOrBuild",
                    "getOrFill",
                    "keySet",
                    "values",
                    "entrySet",
                    "iterator",
                    "first",
                    "last",
                    "firstKey",
                    "lastKey",
                    "getKey",
                    "getValue",
                    "setValue",
                    "equals",
                    "hashCode",
                    "toString",
                    "of",
                    "copyOf",
                    "ofEntries",
                    "entry");

    private static final Set<String> PORTABLE_CHAR_SEQUENCE_METHODS =
            Set.of("length", "isEmpty", "charAt", "toString");

    private static final Set<String> PORTABLE_ITERATOR_METHODS =
            Set.of("hasNext", "next", "iterator");

    private static final Set<String> PORTABLE_EXCEPTION_METHODS =
            Set.of("getMessage", "getCause", "getSuppressed", "addSuppressed", "toString");

    private static final Set<String> PORTABLE_APPENDABLE_METHODS = Set.of("append");

    private static final Set<String> PORTABLE_RANGE_METHODS =
            Set.of(
                    "start",
                    "end",
                    "startInt",
                    "endInt",
                    "startLong",
                    "endLong",
                    "startChar",
                    "endChar",
                    "startDouble",
                    "endDouble",
                    "inclusive",
                    "isEmpty",
                    "contains",
                    "containsInt",
                    "containsLong",
                    "containsChar",
                    "containsDouble",
                    "step",
                    "reversed",
                    "iterator",
                    "equals",
                    "hashCode",
                    "toString");

    private static final Set<String> PORTABLE_MATH_EXACT_METHODS =
            Set.of("sqrt", "floor", "ceil", "rint", "round", "abs", "min", "max", "copySign");

    private static final Set<String> PORTABLE_INT_BIT_METHODS =
            Set.of(
                    "numberOfLeadingZeros",
                    "numberOfTrailingZeros",
                    "bitCount",
                    "rotateLeft",
                    "rotateRight");

    private static final Set<String> PORTABLE_FLOAT_BIT_METHODS =
            Set.of(
                    "floatToRawIntBits",
                    "floatToIntBits",
                    "intBitsToFloat",
                    "isNaN",
                    "isInfinite",
                    "isFinite");

    private static final Set<String> PORTABLE_DOUBLE_BIT_METHODS =
            Set.of(
                    "doubleToRawLongBits",
                    "doubleToLongBits",
                    "longBitsToDouble",
                    "isNaN",
                    "isInfinite",
                    "isFinite");

    private static final Set<String> WASM_BARE_FORBIDDEN_NAMES =
            Set.of(
                    "print",
                    "println",
                    "affiche",
                    "afficherc",
                    "STDOUT",
                    "STDERR",
                    "STDIN",
                    "args",
                    "wasm");

    /** Module + static-import metadata bundle for whole-program portability validation. */
    public record ModuleInput(HirModule hir, Set<String> staticImportPaths) {
        public ModuleInput {
            staticImportPaths =
                    staticImportPaths != null ? Set.copyOf(staticImportPaths) : Set.of();
        }
    }

    /** Portability violation on a non-JVM compilation target. */
    public record Diagnostic(int line, String detail, String targetLabel) {
        public Diagnostic(int line, String detail) {
            this(line, detail, "wasm");
        }

        public DiagnosticCode code() {
            if (detail != null) {
                String lower = detail.toLowerCase(Locale.ROOT);
                if (lower.contains("dynamic import")) {
                    return DiagnosticCode.E0503;
                }
                if (lower.contains("java") || lower.contains("javax")) {
                    return DiagnosticCode.E0502;
                }
            }
            return DiagnosticCode.E0504;
        }

        public org.babblelang.diagnostics.Diagnostic toDiagnostic(String sourceName) {
            SourceSpan span =
                    line > 0
                            ? SourceSpan.lineOnly(sourceName, line)
                            : new SourceSpan(sourceName, 0, 0, 0, 0, -1, -1);
            return org.babblelang.diagnostics.Diagnostic.error(
                            code(), "Not supported on target " + targetLabel + ": " + detail, span)
                    .build();
        }

        public String format() {
            return "Error: Not supported on target "
                    + targetLabel
                    + ": "
                    + detail
                    + (line > 0 ? " (line " + line + ")" : "");
        }
    }

    private PortabilityChecker() {}

    public static String targetLabel(CompilationTarget target) {
        return "wasm";
    }

    /**
     * Checks linked {@link ModuleInput}s for {@code target}, rejecting dynamic {@code import(expr)}
     * calls even when {@code expr} constant-folded to a string literal after front-end
     * static-import discovery.
     */
    public static List<Diagnostic> checkInputs(
            List<ModuleInput> modules, CompilationTarget target) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        Map<String, LoweringTargets.WasmImportSpec> seenWasmImports = new LinkedHashMap<>();
        String label = targetLabel(target);
        for (ModuleInput mi : modules) {
            checkModule(
                    mi.hir(), target, label, mi.staticImportPaths(), seenWasmImports, diagnostics);
        }
        return diagnostics;
    }

    /** Returns every portability violation found across {@code modules} for {@code target}. */
    public static List<Diagnostic> check(List<HirModule> modules, CompilationTarget target) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        Map<String, LoweringTargets.WasmImportSpec> seenWasmImports = new LinkedHashMap<>();
        String label = targetLabel(target);
        for (HirModule mod : modules) {
            checkModule(mod, target, label, null, seenWasmImports, diagnostics);
        }
        return diagnostics;
    }

    public static List<Diagnostic> check(HirModule module, CompilationTarget target) {
        return check(List.of(module), target);
    }

    public static boolean isPortable(List<HirModule> modules, CompilationTarget target) {
        return check(modules, target).isEmpty();
    }

    public static boolean isPortable(HirModule module, CompilationTarget target) {
        return check(module, target).isEmpty();
    }

    /**
     * Classifies a JVM {@link LoweringTargets.JavaCallTarget} into a Portable Core kind ({@code
     * "string"}, {@code "list"}, {@code "set"}, {@code "sortedset"}, {@code "map"}, {@code
     * "sortedmap"}, {@code "entry"}, {@code "iterable"}, {@code "iterator"}, {@code "exception"},
     * {@code "appendable"}, {@code "range"}, {@code "math"}, {@code "int_bits"}, {@code
     * "long_bits"}, {@code "float_bits"}, {@code "double_bits"}, {@code "comparable"}, {@code
     * "comparator"}, {@code "any"}), or returns {@code null} if non-portable.
     */
    public static String portableCoreKind(LoweringTargets.JavaCallTarget target) {
        if (target == null || target.method() == null) {
            return null;
        }
        Method m = target.method();
        Class<?> owner = m.getDeclaringClass();
        String name = m.getName();
        int arity = m.getParameterCount();
        if (owner == String.class) {
            if (!PORTABLE_STRING_METHODS.contains(name)) return null;
            if ("split".equals(name) && arity != 1 && arity != 2) return null;
            if ("replace".equals(name) && arity != 2) return null;
            if ("copyValueOf".equals(name) && arity != 3) return null;
            return "string";
        }
        if (owner == CharSequence.class) {
            return PORTABLE_CHAR_SEQUENCE_METHODS.contains(name) ? "string" : null;
        }
        if (owner == java.util.List.class
                || owner == java.util.ArrayList.class
                || owner == java.util.Collection.class) {
            if (!PORTABLE_COLLECTION_METHODS.contains(name)) return null;
            if ("addAll".equals(name)
                    && (owner == java.util.Collection.class
                            ? arity != 1
                            : (arity != 1 && arity != 2))) {
                return null;
            }
            return "list";
        }
        if (owner == java.util.SortedSet.class
                || owner == java.util.TreeSet.class
                || owner == java.util.NavigableSet.class) {
            if (!PORTABLE_COLLECTION_METHODS.contains(name)) return null;
            if ("addAll".equals(name) && arity != 1) return null;
            return "sortedset";
        }
        if (owner == java.util.Set.class
                || owner == java.util.LinkedHashSet.class
                || owner == java.util.HashSet.class) {
            if (!PORTABLE_COLLECTION_METHODS.contains(name)) return null;
            if ("addAll".equals(name) && arity != 1) return null;
            return "set";
        }
        if (owner == java.util.SortedMap.class
                || owner == java.util.TreeMap.class
                || owner == java.util.NavigableMap.class) {
            if (!PORTABLE_COLLECTION_METHODS.contains(name)) return null;
            if ("remove".equals(name) && arity != 1) return null;
            return "sortedmap";
        }
        if (owner == java.util.Map.class
                || owner == java.util.LinkedHashMap.class
                || owner == java.util.HashMap.class) {
            if (!PORTABLE_COLLECTION_METHODS.contains(name)) return null;
            if ("remove".equals(name) && arity != 1) return null;
            return "map";
        }
        if (owner == java.util.Map.Entry.class
                || owner == java.util.AbstractMap.SimpleImmutableEntry.class) {
            return PORTABLE_COLLECTION_METHODS.contains(name) ? "entry" : null;
        }
        if (owner == Iterable.class) {
            return PORTABLE_ITERATOR_METHODS.contains(name) ? "iterable" : null;
        }
        if (owner == java.util.Iterator.class) {
            return PORTABLE_ITERATOR_METHODS.contains(name) ? "iterator" : null;
        }
        if (CoreRuntimeTypes.isException(owner) || owner == Throwable.class) {
            return PORTABLE_EXCEPTION_METHODS.contains(name) ? "exception" : null;
        }
        if (owner == Appendable.class
                || owner == java.io.Writer.class
                || owner == java.io.PrintWriter.class) {
            return PORTABLE_APPENDABLE_METHODS.contains(name) && arity == 1 ? "appendable" : null;
        }
        if (CoreRuntimeTypes.isRange(owner)) {
            return PORTABLE_RANGE_METHODS.contains(name) ? "range" : null;
        }
        if (owner == Math.class || owner == StrictMath.class) {
            return PORTABLE_MATH_EXACT_METHODS.contains(name) ? "math" : null;
        }
        if (owner == Integer.class) {
            return PORTABLE_INT_BIT_METHODS.contains(name) && Modifier.isStatic(m.getModifiers())
                    ? "int_bits"
                    : null;
        }
        if (owner == Long.class) {
            return PORTABLE_INT_BIT_METHODS.contains(name) && Modifier.isStatic(m.getModifiers())
                    ? "long_bits"
                    : null;
        }
        if (owner == Float.class) {
            return PORTABLE_FLOAT_BIT_METHODS.contains(name) && Modifier.isStatic(m.getModifiers())
                    ? "float_bits"
                    : null;
        }
        if (owner == Double.class) {
            return PORTABLE_DOUBLE_BIT_METHODS.contains(name) && Modifier.isStatic(m.getModifiers())
                    ? "double_bits"
                    : null;
        }
        if (owner == Comparable.class && "compareTo".equals(name) && arity == 1) {
            return "comparable";
        }
        if (owner == java.util.Comparator.class && "compare".equals(name) && arity == 2) {
            return "comparator";
        }
        if (owner == Object.class
                && (name.equals("equals") || name.equals("hashCode") || name.equals("toString"))) {
            return "any";
        }
        return null;
    }

    private record CheckCtx(
            CompilationTarget target,
            String label,
            Set<String> topLevelDefined,
            Set<String> staticImports,
            List<Diagnostic> out) {
        void add(int line, String detail) {
            out.add(new Diagnostic(line, detail, label));
        }
    }

    private static void checkModule(
            HirModule mod,
            CompilationTarget target,
            String label,
            Set<String> staticImports,
            Map<String, LoweringTargets.WasmImportSpec> seenWasmImports,
            List<Diagnostic> out) {
        for (LoweringTargets.WasmImportSpec spec : mod.wasmImports()) {
            String key = spec.module() + "." + spec.name();
            if (target.isWasmBare()) {
                out.add(
                        new Diagnostic(
                                spec.line(), "wasm." + key + " (disallowed on wasm-bare)", label));
                continue;
            }
            LoweringTargets.WasmImportSpec prev = seenWasmImports.putIfAbsent(key, spec);
            if (prev != null && !prev.sameSignature(spec)) {
                out.add(
                        new Diagnostic(
                                spec.line(),
                                "conflicting wasm import signature: wasm." + key,
                                label));
            }
            boolean badAbi = false;
            for (int i = 0; i < spec.paramKinds().length; i++) {
                if (spec.paramKinds()[i] == PrimitiveKind.NONE
                        && !spec.paramIsString()[i]
                        && !spec.paramIsByteArray()[i]) {
                    badAbi = true;
                    break;
                }
            }
            if (!badAbi
                    && !spec.returnIsVoid()
                    && spec.returnKind() == PrimitiveKind.NONE
                    && !spec.returnIsString()
                    && !spec.returnIsByteArray()) {
                badAbi = true;
            }
            if (badAbi) {
                out.add(
                        new Diagnostic(
                                spec.line(),
                                "unsupported wasm import ABI type: wasm." + key,
                                label));
            }
        }
        Set<String> topLevelDefined = new HashSet<>();
        for (HirExpr stmt : mod.topLevelStatements()) {
            if (stmt instanceof HirExpr.Def d && d.var() == null) {
                topLevelDefined.add(d.name());
            }
        }
        CheckCtx ctx =
                new CheckCtx(
                        target,
                        label,
                        Collections.unmodifiableSet(topLevelDefined),
                        staticImports,
                        out);
        checkList(mod.topLevelStatements(), ctx);
        for (HirFunction fn : mod.functions().values()) {
            for (HirParam p : fn.params()) {
                if (p.defaultValue() != null) {
                    checkExpr(p.defaultValue(), ctx);
                }
            }
            checkList(fn.body(), ctx);
        }
        for (HirClass cls : mod.classes().values()) {
            LoweringTargets.TypeHierarchyInfo clsHierarchy =
                    cls.shape() != null ? mod.typeHierarchies().get(cls.shape().id()) : null;
            if (clsHierarchy != null) {
                checkNonPortableDirectJavaParents(
                        clsHierarchy, mod.typeHierarchies(), cls.line(), ctx, new HashSet<>());
            } else if (!cls.javaInterfaces().isEmpty()) {
                for (Class<?> jf : cls.javaInterfaces()) {
                    if (!isPortableProtocolInterface(jf)) {
                        ctx.add(cls.line(), jf.getName());
                    }
                }
            }
            if (cls.enumInfo() != null) {
                for (HirEnumInfo.HirEnumConstant ec : cls.enumInfo().constants()) {
                    if (ec.initExpr() != null) {
                        checkExpr(ec.initExpr(), ctx);
                    }
                }
            }
            for (HirParam p : cls.params()) {
                if (p.defaultValue() != null) {
                    checkExpr(p.defaultValue(), ctx);
                }
            }
            checkList(cls.body(), ctx);
            for (HirConstructor ctor : cls.constructors()) {
                for (HirParam p : ctor.params()) {
                    if (p.defaultValue() != null) {
                        checkExpr(p.defaultValue(), ctx);
                    }
                }
                checkList(ctor.preDelegateBody(), ctx);
                checkCallArgs(ctor.delegateArgs(), ctx);
                checkList(ctor.body(), ctx);
            }
            if (cls.staticBlock() != null) {
                checkList(cls.staticBlock().body(), ctx);
            }
        }
        for (HirInterface iface : mod.interfaces().values()) {
            for (String jvmIface : iface.extendedJvmInterfaces()) {
                if (jvmIface != null
                        && (jvmIface.startsWith("java/")
                                || jvmIface.startsWith("javax/")
                                || jvmIface.startsWith("jdk/"))
                        && !isPortableProtocolInterfaceJvmName(jvmIface)) {
                    ctx.add(iface.line(), jvmIface.replace('/', '.'));
                }
            }
            checkList(iface.body(), ctx);
            if (iface.staticBlock() != null) {
                checkList(iface.staticBlock().body(), ctx);
            }
        }
    }

    private static boolean isLiteralSplitCall(HirExpr.Call c) {
        if (c.args().isEmpty()
                || !(c.argExpr(0) instanceof HirExpr.Const cst)
                || !(cst.value() instanceof String delim)) {
            return false;
        }
        for (int i = 0; i < delim.length(); i++) {
            if (".$|()[{^?*+\\".indexOf(delim.charAt(i)) >= 0) {
                return false;
            }
        }
        return true;
    }

    private static void checkList(List<HirExpr> list, CheckCtx ctx) {
        for (HirExpr e : list) {
            checkExpr(e, ctx);
        }
    }

    private static void checkCallArgs(List<HirCallArg> args, CheckCtx ctx) {
        for (HirCallArg a : args) {
            checkExpr(a.value(), ctx);
        }
    }

    private static void checkExpr(HirExpr expr, CheckCtx ctx) {
        if (expr == null) return;
        int line = expr.meta().line();
        switch (expr) {
            case HirExpr.NameRead nr -> {
                if ("java".equals(nr.name())
                        || "javax".equals(nr.name())
                        || "jdk".equals(nr.name())) {
                    ctx.add(line, nr.name() + ".*");
                } else if ("STDIN".equals(nr.name()) && !ctx.topLevelDefined.contains("STDIN")) {
                    ctx.add(line, "STDIN");
                } else if (("import".equals(nr.name()) || "importe".equals(nr.name()))
                        && !ctx.topLevelDefined.contains(nr.name())) {
                    ctx.add(line, "dynamic import");
                } else if (ctx.target.isWasmBare()
                        && WASM_BARE_FORBIDDEN_NAMES.contains(nr.name())
                        && !ctx.topLevelDefined.contains(nr.name())) {
                    ctx.add(line, nr.name() + " (disallowed on wasm-bare)");
                }
            }
            case HirExpr.FieldGet g
                    when g.target()
                            instanceof org.babblelang.ir.hir.HirFieldTarget.JavaField jf -> {
                ctx.add(
                        line,
                        jf.target().field().getDeclaringClass().getName()
                                + "."
                                + jf.target().field().getName());
                checkExpr(g.receiver(), ctx);
            }
            case HirExpr.FieldSet s
                    when s.target()
                            instanceof org.babblelang.ir.hir.HirFieldTarget.JavaField jf -> {
                ctx.add(
                        line,
                        jf.target().field().getDeclaringClass().getName()
                                + "."
                                + jf.target().field().getName());
                checkExpr(s.receiver(), ctx);
                checkExpr(s.value(), ctx);
            }
            case HirExpr.Call c -> {
                switch (c.target()) {
                    case HirCallTarget.JavaConstructor jc -> {
                        Class<?> decl = jc.target().constructor().getDeclaringClass();
                        boolean synthArith =
                                jc.pureStaticCallee()
                                        && c.receiver() == null
                                        && decl == ArithmeticException.class;
                        if (!CoreRuntimeTypes.isException(decl) && !synthArith) {
                            ctx.add(line, decl.getName());
                        }
                        if (!jc.pureStaticCallee()) {
                            checkExpr(c.receiver(), ctx);
                        }
                        checkCallArgs(c.args(), ctx);
                    }
                    case HirCallTarget.JavaMethod jm -> {
                        if (portableCoreKind(jm.target()) == null) {
                            ctx.add(
                                    line,
                                    jm.target().method().getDeclaringClass().getName()
                                            + "."
                                            + jm.target().method().getName());
                        } else if (jm.target().method().getDeclaringClass() == String.class
                                && "split".equals(jm.target().method().getName())
                                && !isLiteralSplitCall(c)) {
                            ctx.add(line, "java.lang.String.split (regex)");
                        }
                        if (!jm.pureStaticReceiver()) {
                            checkExpr(c.receiver(), ctx);
                        }
                        checkCallArgs(c.args(), ctx);
                    }
                    case HirCallTarget.Dynamic _ -> {
                        if (c.receiver() instanceof HirExpr.NameRead nr
                                && ("import".equals(nr.name()) || "importe".equals(nr.name()))) {
                            if (c.args().size() != 1
                                    || !(c.argExpr(0) instanceof HirExpr.Const cst
                                            && cst.value() instanceof String path)) {
                                ctx.add(line, "dynamic import");
                            } else if (!LogicalPaths.isBabbleModulePath(path)) {
                                ctx.add(line, "Java package import: " + path);
                            } else if (ctx.staticImports != null
                                    && !ctx.staticImports.contains(path)) {
                                ctx.add(line, "dynamic import");
                            }
                        } else {
                            checkExpr(c.receiver(), ctx);
                        }
                        checkCallArgs(c.args(), ctx);
                    }
                    case HirCallTarget.Super sc -> {
                        if (sc.targetInfo() != null && sc.targetInfo().directJavaClass() != null) {
                            ctx.add(
                                    line,
                                    sc.targetInfo().directJavaClass().getName()
                                            + "."
                                            + sc.memberName());
                        } else if (sc.targetInfo() != null
                                && sc.targetInfo().providerJavaClass() != null) {
                            ctx.add(
                                    line,
                                    sc.targetInfo().providerJavaClass().getName()
                                            + "."
                                            + sc.memberName());
                        }
                        checkCallArgs(c.args(), ctx);
                    }
                    default -> c.forEachChild(ch -> checkExpr(ch, ctx));
                }
            }
            case HirExpr.Coerce c -> {
                if (c.op() instanceof org.babblelang.ir.hir.CoerceOp.JavaSamAdapt a
                        && a.target().samInterface() != java.util.Comparator.class) {
                    ctx.add(line, a.target().samInterface().getName());
                } else if (c.op() instanceof org.babblelang.ir.hir.CoerceOp.SpreadAdapt s
                        && s.adapt() != null
                        && s.adapt().elementSamTarget() != null
                        && s.adapt().elementSamTarget().samInterface()
                                != java.util.Comparator.class) {
                    ctx.add(line, s.adapt().elementSamTarget().samInterface().getName());
                }
                checkExpr(c.operand(), ctx);
            }
            case HirExpr.Intrinsic in -> {
                switch (in.op()) {
                    case org.babblelang.ir.hir.HirIntrinsic.ArrayCreate c -> {
                        if (containsNonPortableJava(c.elementType())) {
                            ctx.add(line, "array of " + c.componentClass().getName());
                        }
                    }
                    case org.babblelang.ir.hir.HirIntrinsic.ArrayOp op -> {
                        if (containsNonPortableJava(op.elementType())) {
                            ctx.add(line, "array of " + op.componentClass().getName());
                        }
                    }
                    case org.babblelang.ir.hir.HirIntrinsic.SliceOp op -> {
                        if (containsNonPortableJava(op.elementType())) {
                            ctx.add(line, "slice of " + op.componentClass().getName());
                        }
                    }
                    case org.babblelang.ir.hir.HirIntrinsic.NdSeqOp op -> {
                        if (containsNonPortableJava(op.elementType())) {
                            ctx.add(line, "array/slice of " + op.plan().elemType());
                        }
                    }
                    case org.babblelang.ir.hir.HirIntrinsic.Range r -> {
                        if (!r.elemKind().isPrimitive() && !r.stringElement() && !r.isEnum()) {
                            ctx.add(line, "range of Comparable");
                        }
                    }
                    case org.babblelang.ir.hir.HirIntrinsic.TensorOp ignored -> {}
                    case org.babblelang.ir.hir.HirIntrinsic.AutogradOp ignored -> {}
                    case org.babblelang.ir.hir.HirIntrinsic.EnumOp ignored -> {}
                    case org.babblelang.ir.hir.HirIntrinsic.FlagSetOp ignored -> {}
                    case org.babblelang.ir.hir.HirIntrinsic.IntParseFallback ignored -> {}
                }
                in.forEachChild(c -> checkExpr(c, ctx));
            }
            case HirExpr.TensorFusedKernel fk -> checkList(fk.inputs(), ctx);
            case HirExpr.Is is -> {
                checkDescriptorPortable(is.descriptor(), line, ctx);
                checkExpr(is.left(), ctx);
            }
            case HirExpr.As as -> {
                if (as.samTarget() != null) {
                    ctx.add(line, as.samTarget().samInterface().getName());
                }
                checkDescriptorPortable(as.targetDescriptor(), line, ctx);
                checkExpr(as.left(), ctx);
            }
            case HirExpr.Try t -> {
                checkList(t.tryBody(), ctx);
                for (HirExpr.HirCatch hc : t.catches()) {
                    if (hc.target() != null) {
                        if (hc.target().typeDescriptor() != null
                                && !hc.target().typeDescriptor().isEmpty()) {
                            checkDescriptorPortable(hc.target().typeDescriptor(), hc.line(), ctx);
                        }
                        if (hc.target().jvmCatchTypes() != null) {
                            for (String jvmType : hc.target().jvmCatchTypes()) {
                                if (jvmType != null
                                        && !jvmType.equals(
                                                "org/babblelang/runtime/jvm/ThrownException")
                                        && !isPortableJavaTypeName(
                                                jvmType.replace('/', '.'), false)) {
                                    ctx.add(hc.line(), jvmType.replace('/', '.'));
                                }
                            }
                        }
                    }
                    checkList(hc.body(), ctx);
                }
                checkList(t.finallyBody(), ctx);
            }
            case HirExpr.For f -> {
                if (f.countedRange() != null) {
                    checkExpr(f.countedRange().start(), ctx);
                    checkExpr(f.countedRange().end(), ctx);
                    checkExpr(f.countedRange().step(), ctx);
                } else {
                    checkExpr(f.iterable(), ctx);
                }
                checkList(f.body(), ctx);
            }
            case HirExpr.Match m -> {
                checkExpr(m.scrutinee(), ctx);
                for (HirExpr.MatchArm arm : m.arms()) {
                    checkPattern(arm.pattern(), ctx);
                    checkExpr(arm.guard(), ctx);
                    checkExpr(arm.body(), ctx);
                }
                if (m.elseArm() != null) {
                    checkExpr(m.elseArm().body(), ctx);
                }
            }
            default -> expr.forEachChild(c -> checkExpr(c, ctx));
        }
    }

    private static void checkPattern(HirPattern pat, CheckCtx ctx) {
        if (pat == null) return;
        switch (pat) {
            case HirPattern.Const c -> {
                if (c.isEnum()) {
                    ctx.add(c.line(), c.enumClass().getName());
                }
            }
            case HirPattern.BabbleEnumConst ignored -> {}
            case HirPattern.ValueExpr v -> checkExpr(v.expr(), ctx);
            case HirPattern.TypeTest tt -> checkDescriptorPortable(tt.descriptor(), tt.line(), ctx);
            case HirPattern.Bind b -> checkPattern(b.inner(), ctx);
            case HirPattern.Wildcard w -> {}
            case HirPattern.Or o -> {
                for (HirPattern alt : o.alternatives()) {
                    checkPattern(alt, ctx);
                }
            }
            case HirPattern.Relational r -> checkExpr(r.rhs(), ctx);
            case HirPattern.RangeTest rt -> {
                if (!rt.elemKind().isPrimitive() && !rt.stringElement() && !rt.isEnum()) {
                    ctx.add(rt.line(), "range of Comparable");
                }
                checkExpr(rt.lo(), ctx);
                checkExpr(rt.hi(), ctx);
                checkExpr(rt.step(), ctx);
            }
            case HirPattern.Membership m -> checkExpr(m.container(), ctx);
            case HirPattern.RecordDestructure rd -> {
                if (rd.isJavaRecord()) {
                    ctx.add(rd.line(), rd.javaRecordClass().getName());
                } else if (rd.typeTest() != null) {
                    checkDescriptorPortable(rd.typeTest().descriptor(), rd.line(), ctx);
                }
                for (HirPattern fp : rd.fieldPatterns()) {
                    checkPattern(fp, ctx);
                }
            }
            case HirPattern.SequenceDestructure sd -> {
                if (sd.typeTest() != null) {
                    checkDescriptorPortable(sd.typeTest().descriptor(), sd.line(), ctx);
                }
                for (HirPattern ep : sd.elemPatterns()) {
                    checkPattern(ep, ctx);
                }
            }
        }
    }

    private record TypeDesc(String kind, String display, String payload, List<TypeDesc> members) {
        static TypeDesc parse(String descriptor) {
            if (descriptor == null || descriptor.isEmpty()) {
                return null;
            }
            int first = descriptor.indexOf('|');
            int last = descriptor.lastIndexOf('|');
            if (first < 0 || first == last) {
                return new TypeDesc(descriptor, descriptor, "", List.of());
            }
            String kind = descriptor.substring(0, first);
            String display = descriptor.substring(first + 1, last);
            String payload = descriptor.substring(last + 1);
            if ("union".equals(kind) || "inter".equals(kind) || "tuple".equals(kind)) {
                String[] parts = payload.split(",", -1);
                List<TypeDesc> ms = new ArrayList<>(parts.length);
                for (String part : parts) {
                    if (!part.isEmpty()) {
                        ms.add(parse(decode(part)));
                    }
                }
                return new TypeDesc(kind, display, payload, List.copyOf(ms));
            }
            return new TypeDesc(kind, display, payload, List.of());
        }

        private static String decode(String component) {
            StringBuilder sb = new StringBuilder(component.length());
            for (int i = 0; i < component.length(); i++) {
                char c = component.charAt(i);
                if (c == '%' && i + 2 < component.length()) {
                    String hex = component.substring(i + 1, i + 3);
                    switch (hex) {
                        case "25" -> {
                            sb.append('%');
                            i += 2;
                            continue;
                        }
                        case "2C" -> {
                            sb.append(',');
                            i += 2;
                            continue;
                        }
                        case "7C" -> {
                            sb.append('|');
                            i += 2;
                            continue;
                        }
                        default -> {}
                    }
                }
                sb.append(c);
            }
            return sb.toString();
        }
    }

    private static void checkDescriptorPortable(String descriptor, int line, CheckCtx ctx) {
        if (descriptor == null || descriptor.isEmpty()) {
            return;
        }
        checkDescNodePortable(TypeDesc.parse(descriptor), line, ctx);
    }

    private static void checkDescNodePortable(TypeDesc desc, int line, CheckCtx ctx) {
        if (desc == null) {
            return;
        }
        if ("java".equals(desc.kind())) {
            String fqcn = desc.payload();
            if (!isPortableJavaTypeName(fqcn, false)) {
                ctx.add(line, fqcn);
            }
        } else {
            for (TypeDesc m : desc.members()) {
                checkDescNodePortable(m, line, ctx);
            }
        }
    }

    private static boolean isPortableJavaTypeName(String fqcn, boolean insideArray) {
        if (fqcn.startsWith("[")) {
            String elem = fqcn;
            while (elem.startsWith("[")) elem = elem.substring(1);
            if (elem.length() == 1) return true;
            if (elem.startsWith("L") && elem.endsWith(";")) {
                return isPortableJavaTypeName(elem.substring(1, elem.length() - 1), true);
            }
            return false;
        }
        if (insideArray
                && (fqcn.equals("java.lang.Byte")
                        || fqcn.equals("java.lang.Short")
                        || fqcn.equals("java.lang.Integer")
                        || fqcn.equals("java.lang.Long")
                        || fqcn.equals("java.lang.Float")
                        || fqcn.equals("java.lang.Double")
                        || fqcn.equals("java.lang.Boolean")
                        || fqcn.equals("java.lang.Character"))) {
            return true;
        }
        return fqcn.equals("java.lang.String")
                || fqcn.equals("java.lang.CharSequence")
                || fqcn.equals("java.lang.Object")
                || fqcn.equals("java.lang.Iterable")
                || fqcn.equals("java.lang.Comparable")
                || fqcn.equals("java.util.Comparator")
                || fqcn.equals("java.lang.Appendable")
                || fqcn.equals("java.io.Writer")
                || fqcn.equals("java.io.PrintWriter")
                || fqcn.equals("java.util.Collection")
                || fqcn.equals("java.util.Iterator")
                || fqcn.equals("java.util.List")
                || fqcn.equals("java.util.Set")
                || fqcn.equals("java.util.SortedSet")
                || fqcn.equals("java.util.Map")
                || fqcn.equals("java.util.SortedMap")
                || fqcn.equals("java.util.Map$Entry")
                || fqcn.equals("org.babblelang.runtime.jvm.Tuple")
                || fqcn.equals("java.lang.Throwable")
                || fqcn.equals("java.lang.Exception")
                || fqcn.equals("java.lang.RuntimeException")
                || CoreRuntimeTypes.ofClassName(fqcn) != null;
    }

    private static void checkNonPortableDirectJavaParents(
            LoweringTargets.TypeHierarchyInfo info,
            Map<String, LoweringTargets.TypeHierarchyInfo> allHierarchies,
            int line,
            CheckCtx ctx,
            Set<String> seen) {
        if (info == null || (info.id() != null && !seen.add(info.id()))) {
            return;
        }
        for (LoweringTargets.ParentRef p : info.directParents()) {
            if (p.javaClass() != null && !isPortableProtocolInterface(p.javaClass())) {
                ctx.add(line, p.javaClass().getName());
            } else if (p.babbleTypeId() != null && allHierarchies != null) {
                checkNonPortableDirectJavaParents(
                        allHierarchies.get(p.babbleTypeId()), allHierarchies, line, ctx, seen);
            }
        }
    }

    private static boolean isPortableProtocolInterface(Class<?> jf) {
        return jf == Appendable.class
                || jf == Iterable.class
                || jf == java.util.Iterator.class
                || jf == Comparable.class
                || jf == java.util.Comparator.class;
    }

    private static boolean isPortableProtocolInterfaceJvmName(String jvmName) {
        return "java/lang/Appendable".equals(jvmName)
                || "java/lang/Iterable".equals(jvmName)
                || "java/util/Iterator".equals(jvmName)
                || "java/lang/Comparable".equals(jvmName)
                || "java/util/Comparator".equals(jvmName);
    }

    private static boolean containsNonPortableJava(HirArrayElementType type) {
        if (type instanceof HirArrayElementType.Array a) {
            return containsNonPortableJava(a.element());
        }
        return type instanceof HirArrayElementType.JavaClass jc
                && jc.cls() != Appendable.class
                && jc.cls() != Throwable.class;
    }
}
