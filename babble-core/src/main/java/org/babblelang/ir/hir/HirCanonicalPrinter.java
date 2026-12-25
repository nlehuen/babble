package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.IrCanonicalSupport;
import org.babblelang.ir.IrTarget;

/**
 * Canonical, preamble-independent, human-readable printer for {@link HirModule} ({@code BIP029-I1},
 * {@code BIP029-D5}, {@code BIP029-D7}).
 *
 * <p>Unlike {@link HirPrinter#print(HirModule)}, which prints raw module-global IDs and JVM-mangled
 * names on single lines for low-level debugging, {@code HirCanonicalPrinter}:
 *
 * <ul>
 *   <li>Scopes output to a specific {@link IrTarget} (function, method, class/record/interface,
 *       top-level, or full module).
 *   <li>Normalizes variable IDs locally per target: unique user names omit {@code #id} ({@code
 *       var(x)}), shadowed locals receive local {@code #1}/{@code #2} suffixes, and
 *       global-ID-suffixed synthetic temps ({@code $licm17}, {@code $try24}, {@code $sr_p12}) are
 *       renumbered locally from {@code 0}.
 *   <li>Resolves numeric function, class, and interface references to symbolic names and strips
 *       generated {@code Script$N$} prefixes from type descriptors.
 *   <li>Pretty-prints compound control flow ({@code block}, {@code if}, {@code while}, {@code for},
 *       {@code try}/{@code catch}/{@code finally}) with deterministic 2-space indentation.
 * </ul>
 */
public final class HirCanonicalPrinter {
    private static final Pattern SYNTH_TEMP =
            Pattern.compile("^(\\$[a-zA-Z][a-zA-Z_]*[a-zA-Z])(\\d+)$");

    private HirCanonicalPrinter() {}

    public static String print(HirModule module, IrTarget target) {
        return print(module, target, false);
    }

    /**
     * Prints {@code target} for comparison with another program's HIR ({@code BIP029-D12}): like
     * {@link #print(HirModule, IrTarget)}, except that every local variable but the parameters is
     * renamed {@code $v0}, {@code $v1}, ... in order of first occurrence, that groupings the
     * emitter ignores are dissolved (nested statement blocks, single-statement blocks, {@code box}
     * conversions whose value is discarded), and that function headers omit the effects the effect
     * checker inferred from the source. A hand-written Babble program can then match compiler
     * output whose temps ({@code $licm0}, {@code $sr_p_0}) no Babble identifier spells.
     */
    public static String printAlphaNormalized(HirModule module, IrTarget target) {
        return print(module, target, true);
    }

    private static String print(HirModule module, IrTarget target, boolean alpha) {
        Map<String, String> typeNames = buildTypeNameMap(module);
        StringBuilder sb = new StringBuilder();
        switch (target) {
            case IrTarget.Fn fnTarget -> {
                HirFunction fn = IrCanonicalSupport.resolveFunction(module, fnTarget.name(), "HIR");
                printFunction(sb, module, fn, typeNames, alpha, 0);
            }
            case IrTarget.Method methodTarget -> {
                List<HirFunction> methods =
                        IrCanonicalSupport.resolveMethods(
                                module, methodTarget.ownerName(), methodTarget.methodName(), "HIR");
                for (int i = 0; i < methods.size(); i++) {
                    if (i > 0) {
                        sb.append('\n');
                    }
                    printFunction(sb, module, methods.get(i), typeNames, alpha, 0);
                }
            }
            case IrTarget.TypeDef typeTarget ->
                    printTypeDef(sb, module, typeTarget, typeNames, alpha, 0);
            case IrTarget.TopLevel ignored -> printTopLevel(sb, module, typeNames, alpha, 0);
            case IrTarget.Module ignored -> printModule(sb, module, typeNames, alpha);
        }
        return sb.toString().stripTrailing();
    }

    // ------------------------------------------------------------------ structural printers

    private static void printModule(
            StringBuilder sb, HirModule module, Map<String, String> typeNames, boolean alpha) {
        sb.append("module ").append(IrCanonicalSupport.moduleLabel(module)).append('\n');
        if (!module.topLevelStatements().isEmpty()) {
            printTopLevel(sb, module, typeNames, alpha, 1);
            sb.append('\n');
        }
        Set<Integer> ownedFns = collectOwnedFunctionIds(module);
        for (HirFunction fn : module.functions().values()) {
            if (!ownedFns.contains(fn.id())) {
                printFunction(sb, module, fn, typeNames, alpha, 1);
                sb.append('\n');
            }
        }
        for (HirClass cls : module.classes().values()) {
            printClass(sb, module, cls, typeNames, alpha, 1);
            sb.append('\n');
        }
        for (HirInterface iface : module.interfaces().values()) {
            printInterface(sb, module, iface, typeNames, alpha, 1);
            sb.append('\n');
        }
    }

    private static void printTopLevel(
            StringBuilder sb,
            HirModule module,
            Map<String, String> typeNames,
            boolean alpha,
            int indent) {
        ScopeNormalizer norm = new ScopeNormalizer(module, typeNames, alpha);
        norm.scanList(module.topLevelStatements());
        norm.finalizeNames();
        HirFormatEngine.indent(sb, indent);
        sb.append("top-level:");
        if (module.topLevelStatements().isEmpty()) {
            sb.append(" (empty)");
            return;
        }
        sb.append('\n');
        List<HirExpr> statements = norm.statements(module.topLevelStatements(), true);
        for (int i = 0; i < statements.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            HirFormatEngine.indent(sb, indent + 1);
            HirFormatEngine.printExpr(sb, statements.get(i), norm, indent + 1);
        }
    }

    private static void printTypeDef(
            StringBuilder sb,
            HirModule module,
            IrTarget.TypeDef target,
            Map<String, String> typeNames,
            boolean alpha,
            int indent) {
        switch (target.kind()) {
            case CLASS -> {
                HirClass cls = IrCanonicalSupport.findClassByName(module, target.name(), "HIR");
                if (cls == null || cls.shape().isValue()) {
                    throw new IllegalArgumentException(
                            "No HIR class named '"
                                    + target.name()
                                    + "' (available: "
                                    + IrCanonicalSupport.availableTargets(module)
                                    + ")");
                }
                printClass(sb, module, cls, typeNames, alpha, indent);
            }
            case RECORD -> {
                HirClass cls = IrCanonicalSupport.findClassByName(module, target.name(), "HIR");
                if (cls == null || !cls.shape().isValue()) {
                    throw new IllegalArgumentException(
                            "No HIR record named '"
                                    + target.name()
                                    + "' (available: "
                                    + IrCanonicalSupport.availableTargets(module)
                                    + ")");
                }
                printClass(sb, module, cls, typeNames, alpha, indent);
            }
            case INTERFACE -> {
                HirInterface iface =
                        IrCanonicalSupport.findInterfaceByName(module, target.name(), "HIR");
                if (iface == null) {
                    throw new IllegalArgumentException(
                            "No HIR interface named '"
                                    + target.name()
                                    + "' (available: "
                                    + IrCanonicalSupport.availableTargets(module)
                                    + ")");
                }
                printInterface(sb, module, iface, typeNames, alpha, indent);
            }
        }
    }

    private static void printClass(
            StringBuilder sb,
            HirModule module,
            HirClass cls,
            Map<String, String> typeNames,
            boolean alpha,
            int indent) {
        ScopeNormalizer norm = new ScopeNormalizer(module, typeNames, alpha);
        norm.scanVars(cls.declaredVars());
        norm.scanParams(cls.params());
        norm.scanList(cls.body());
        for (HirConstructor ctor : cls.constructors()) {
            norm.scanVars(ctor.declaredVars());
            norm.scanParams(ctor.params());
            norm.scanList(ctor.preDelegateBody());
            for (HirCallArg a : ctor.delegateArgs()) {
                norm.scanExpr(a.value());
            }
            norm.scanList(ctor.body());
        }
        if (cls.enumInfo() != null) {
            for (HirEnumInfo.HirEnumConstant c : cls.enumInfo().constants()) {
                norm.scanExpr(c.initExpr());
            }
        }
        if (cls.staticBlock() != null) {
            norm.scanList(cls.staticBlock().body());
        }
        norm.finalizeNames();

        HirFormatEngine.indent(sb, indent);
        sb.append(typeKindLabel(cls)).append(' ').append(cls.shape().name());
        if (!cls.params().isEmpty()) {
            sb.append(" (");
            for (int i = 0; i < cls.params().size(); i++) {
                if (i > 0) sb.append(", ");
                HirParam p = cls.params().get(i);
                sb.append(p.name()).append(':').append(HirFormatEngine.kindTag(p.kind()));
                if (p.defaultValue() != null) {
                    sb.append('=');
                    HirFormatEngine.printExpr(sb, p.defaultValue(), norm, indent + 1);
                }
            }
            sb.append(')');
        }
        for (HirExpr stmt : norm.statements(cls.body(), true)) {
            sb.append('\n');
            HirFormatEngine.indent(sb, indent + 1);
            HirFormatEngine.printExpr(sb, stmt, norm, indent + 1);
        }
        for (HirConstructor ctor : cls.constructors()) {
            if (ctor.isPrimary() && ctor.body().isEmpty() && !ctor.isDelegating()) {
                continue;
            }
            sb.append('\n');
            HirFormatEngine.indent(sb, indent + 1);
            sb.append("init");
            if (!ctor.isPrimary() || !ctor.params().isEmpty()) {
                sb.append(" (");
                for (int i = 0; i < ctor.params().size(); i++) {
                    if (i > 0) sb.append(", ");
                    HirParam p = ctor.params().get(i);
                    sb.append(p.name()).append(':').append(HirFormatEngine.kindTag(p.kind()));
                }
                sb.append(')');
            }
            if (ctor.isDelegating()) {
                sb.append(" -> #").append(ctor.delegateIndex());
            }
            sb.append(':');
            for (HirExpr stmt : norm.statements(ctor.preDelegateBody(), true)) {
                sb.append('\n');
                HirFormatEngine.indent(sb, indent + 2);
                HirFormatEngine.printExpr(sb, stmt, norm, indent + 2);
            }
            if (ctor.isDelegating()) {
                sb.append('\n');
                HirFormatEngine.indent(sb, indent + 2);
                sb.append("(delegate #").append(ctor.delegateIndex());
                for (HirCallArg a : ctor.delegateArgs()) {
                    sb.append(' ');
                    HirFormatEngine.printExpr(sb, a.value(), norm, indent + 2);
                }
                sb.append(')');
            }
            for (HirExpr stmt : norm.statements(ctor.body(), true)) {
                sb.append('\n');
                HirFormatEngine.indent(sb, indent + 2);
                HirFormatEngine.printExpr(sb, stmt, norm, indent + 2);
            }
        }
        if (cls.enumInfo() != null) {
            for (HirEnumInfo.HirEnumConstant c : cls.enumInfo().constants()) {
                sb.append('\n');
                HirFormatEngine.indent(sb, indent + 1);
                sb.append("(enum-const ").append(c.name()).append('#').append(c.ordinal());
                if (c.initExpr() != null) {
                    sb.append(' ');
                    HirFormatEngine.printExpr(sb, c.initExpr(), norm, indent + 2);
                }
                sb.append(')');
            }
        }
        if (cls.staticBlock() != null && !cls.staticBlock().body().isEmpty()) {
            sb.append('\n');
            HirFormatEngine.indent(sb, indent + 1);
            sb.append("static:");
            for (HirExpr stmt : norm.statements(cls.staticBlock().body(), true)) {
                sb.append('\n');
                HirFormatEngine.indent(sb, indent + 2);
                HirFormatEngine.printExpr(sb, stmt, norm, indent + 2);
            }
        }
        for (HirFunction method : ownedMethodsOf(module, cls)) {
            sb.append('\n');
            printFunction(sb, module, method, typeNames, alpha, indent + 1);
        }
    }

    private static void printInterface(
            StringBuilder sb,
            HirModule module,
            HirInterface iface,
            Map<String, String> typeNames,
            boolean alpha,
            int indent) {
        ScopeNormalizer norm = new ScopeNormalizer(module, typeNames, alpha);
        norm.scanList(iface.body());
        if (iface.staticBlock() != null) {
            norm.scanList(iface.staticBlock().body());
        }
        norm.finalizeNames();

        HirFormatEngine.indent(sb, indent);
        sb.append("interface ").append(iface.shape().name());
        for (HirExpr stmt : norm.statements(iface.body(), true)) {
            sb.append('\n');
            HirFormatEngine.indent(sb, indent + 1);
            HirFormatEngine.printExpr(sb, stmt, norm, indent + 1);
        }
        for (HirFunction method : ownedDefaultMethodsOf(module, iface)) {
            sb.append('\n');
            printFunction(sb, module, method, typeNames, alpha, indent + 1);
        }
    }

    private static void printFunction(
            StringBuilder sb,
            HirModule module,
            HirFunction fn,
            Map<String, String> typeNames,
            boolean alpha,
            int indent) {
        ScopeNormalizer norm = new ScopeNormalizer(module, typeNames, alpha);
        norm.scanVars(fn.declaredVars());
        norm.scanParams(fn.params());
        norm.scanList(fn.body());
        norm.finalizeNames();

        HirFormatEngine.indent(sb, indent);
        sb.append("fn ").append(displayFunctionHeaderName(module, fn)).append(" (");
        for (int i = 0; i < fn.params().size(); i++) {
            if (i > 0) sb.append(", ");
            HirParam p = fn.params().get(i);
            sb.append(p.name()).append(':').append(HirFormatEngine.kindTag(p.kind()));
            if (p.defaultValue() != null) {
                sb.append('=');
                HirFormatEngine.printExpr(sb, p.defaultValue(), norm, indent + 1);
            }
        }
        sb.append(") -> ").append(HirFormatEngine.kindTag(fn.returnKind()));
        String fx = fn.effects().toString();
        if (!fx.isEmpty() && !alpha) {
            sb.append(" {").append(fx).append('}');
        }
        for (HirExpr stmt : norm.statements(fn.body(), true)) {
            sb.append('\n');
            HirFormatEngine.indent(sb, indent + 1);
            HirFormatEngine.printExpr(sb, stmt, norm, indent + 1);
        }
    }

    private static String displayFunctionHeaderName(HirModule module, HirFunction fn) {
        if (fn.ownerClassId() >= 0) {
            HirClass owner = module.clazz(fn.ownerClassId());
            String member = fn.memberName() != null ? fn.memberName() : fn.name();
            if (owner != null && member != null) {
                return owner.shape().name() + "." + member;
            }
        }
        return fn.name() != null && !fn.name().isEmpty() ? fn.name() : "<anon>";
    }

    private static List<HirFunction> ownedMethodsOf(HirModule module, HirClass cls) {
        Set<Integer> ids = new LinkedHashSet<>();
        ids.addAll(cls.methodFunctionIds().values());
        for (List<Integer> ovs : cls.overloadMethodFunctionIds().values()) {
            ids.addAll(ovs);
        }
        ids.addAll(cls.unboxedMethodFunctionIds().values());
        for (HirFunction fn : module.functions().values()) {
            if (fn.ownerClassId() == cls.id()) {
                ids.add(fn.id());
            }
        }
        List<HirFunction> result = new ArrayList<>();
        for (int id : ids) {
            HirFunction fn = module.function(id);
            if (fn != null) {
                result.add(fn);
            }
        }
        return result;
    }

    private static List<HirFunction> ownedDefaultMethodsOf(HirModule module, HirInterface iface) {
        Set<Integer> ids = new LinkedHashSet<>();
        ids.addAll(iface.defaultFunctionIds().values());
        for (List<Integer> ovs : iface.defaultOverloadFunctionIds().values()) {
            ids.addAll(ovs);
        }
        List<HirFunction> result = new ArrayList<>();
        for (int id : ids) {
            HirFunction fn = module.function(id);
            if (fn != null) {
                result.add(fn);
            }
        }
        return result;
    }

    private static Set<Integer> collectOwnedFunctionIds(HirModule module) {
        Set<Integer> owned = new LinkedHashSet<>();
        for (HirClass cls : module.classes().values()) {
            for (HirFunction fn : ownedMethodsOf(module, cls)) {
                owned.add(fn.id());
            }
        }
        for (HirInterface iface : module.interfaces().values()) {
            for (HirFunction fn : ownedDefaultMethodsOf(module, iface)) {
                owned.add(fn.id());
            }
        }
        return owned;
    }

    // ------------------------------------------------------------------ expression printer

    // ------------------------------------------------------------------ local identifier
    // normalizer

    private static final class ScopeNormalizer implements HirFormatEngine.HirFormatPolicy {
        private final HirModule module;
        private final Map<String, String> typeNames;
        private final LinkedHashMap<Integer, String> seenVars = new LinkedHashMap<>();
        private final Map<Integer, String> resolvedVars = new HashMap<>();
        private final LinkedHashSet<Integer> seenFnRefs = new LinkedHashSet<>();
        private final Map<Integer, String> resolvedFnRefs = new HashMap<>();

        /**
         * Whether locals other than parameters print by position ({@code $v0}, ...) rather than by
         * name ({@link #printAlphaNormalized}).
         */
        final boolean alpha;

        private final Set<Integer> paramVarIds = new HashSet<>();

        /**
         * {@code stmts} as printed: as they are, except in alpha mode, where the groupings the
         * emitter ignores are removed so that hand-written Babble can match optimizer output:
         * nested blocks are spliced into the enclosing statement sequence (HIR locals are
         * function-scoped) and a {@code box} whose value is discarded gives way to its operand.
         *
         * @param lastIsValue whether the last statement is the value of the sequence
         */
        @Override
        public boolean isAlpha() {
            return alpha;
        }

        @Override
        public boolean isCanonical() {
            return true;
        }

        @Override
        public boolean isSplicable(HirExpr.Block b, boolean value) {
            return splicable(b, value);
        }

        @Override
        public List<HirExpr> statements(List<HirExpr> stmts, boolean lastIsValue) {
            if (!alpha) {
                return stmts;
            }
            List<HirExpr> out = new ArrayList<>(stmts.size());
            splice(stmts, lastIsValue, out);
            return out;
        }

        private static void splice(List<HirExpr> stmts, boolean lastIsValue, List<HirExpr> out) {
            for (int i = 0; i < stmts.size(); i++) {
                boolean value = lastIsValue && i == stmts.size() - 1;
                HirExpr s = value ? stmts.get(i) : discarded(stmts.get(i));
                if (s instanceof HirExpr.Block b && splicable(b, value)) {
                    splice(b.statements(), value, out);
                } else {
                    out.add(s);
                }
            }
        }

        /**
         * Whether {@code b} may dissolve into the enclosing sequence: it must not open a namespace
         * scope, and in value position it must neither widen its value nor be empty (its value is
         * then the sequence's).
         */
        static boolean splicable(HirExpr.Block b, boolean value) {
            if (b.opensNamespaceScope()) {
                return false;
            }
            return !value
                    || (!b.statements().isEmpty()
                            && b.innerWideningRank() < 0
                            && b.meta().wideningRank() < 0);
        }

        /** {@code e} where its value is discarded: without {@code box}, its branches likewise. */
        private static HirExpr discarded(HirExpr e) {
            while (e instanceof HirExpr.Coerce c
                    && c.op() instanceof CoerceOp.Convert cv
                    && cv.targetKind() == PrimitiveKind.NONE) {
                e = c.operand();
            }
            if (e instanceof HirExpr.If i) {
                return new HirExpr.If(
                        i.cond(),
                        discardedBranch(i.thenBranch()),
                        discardedBranch(i.elseBranch()),
                        i.meta());
            }
            return e;
        }

        private static HirExpr discardedBranch(HirExpr branch) {
            if (branch == null) {
                return null;
            }
            HirExpr e = discarded(branch);
            if (e instanceof HirExpr.Block b && splicable(b, false)) {
                List<HirExpr> out = new ArrayList<>(b.statements().size());
                splice(b.statements(), false, out);
                return out.size() == 1
                        ? out.get(0)
                        : new HirExpr.Block(
                                out,
                                false,
                                b.declaredNames(),
                                b.declaredVars(),
                                b.innerWideningRank(),
                                b.meta());
            }
            return e;
        }

        ScopeNormalizer(HirModule module, Map<String, String> typeNames, boolean alpha) {
            this.module = module;
            this.typeNames = typeNames;
            this.alpha = alpha;
        }

        void scanVars(List<HirVar> vars) {
            if (alpha) {
                // Declaration lists order compiler temps apart from user locals: number locals
                // by their first occurrence in the code instead.
                return;
            }
            for (HirVar v : vars) {
                recordVar(v);
            }
        }

        void scanParams(List<HirParam> params) {
            for (HirParam p : params) {
                if (alpha && p.var() != null) {
                    paramVarIds.add(p.var().id());
                    recordVar(p.var());
                }
                if (p.defaultValue() != null) {
                    scanExpr(p.defaultValue());
                }
            }
        }

        void scanList(List<HirExpr> exprs) {
            for (HirExpr e : exprs) {
                scanExpr(e);
            }
        }

        private void recordVar(HirVar v) {
            if (v != null && !seenVars.containsKey(v.id())) {
                seenVars.put(v.id(), v.name() != null ? v.name() : "$v");
            }
        }

        private void scanCallArgs(List<HirCallArg> args) {
            for (HirCallArg a : args) {
                scanExpr(a.value());
            }
        }

        private void scanPattern(HirPattern pattern) {
            if (pattern == null) {
                return;
            }
            switch (pattern) {
                case HirPattern.Bind b -> {
                    recordVar(b.var());
                    scanPattern(b.inner());
                }
                case HirPattern.Or o -> {
                    for (HirPattern alt : o.alternatives()) {
                        scanPattern(alt);
                    }
                }
                case HirPattern.RecordDestructure rd -> {
                    for (HirPattern fp : rd.fieldPatterns()) {
                        scanPattern(fp);
                    }
                }
                case HirPattern.SequenceDestructure sd -> {
                    for (HirPattern ep : sd.elemPatterns()) {
                        scanPattern(ep);
                    }
                    recordVar(sd.restVar());
                }
                default -> pattern.forEachChild(this::scanExpr);
            }
        }

        private void scanExpr(HirExpr expr) {
            if (expr == null) {
                return;
            }
            switch (expr) {
                case HirExpr.VarRead v -> recordVar(v.var());
                case HirExpr.Def d -> {
                    recordVar(d.var());
                    scanExpr(d.value());
                }
                case HirExpr.VarAssign a -> {
                    recordVar(a.var());
                    scanExpr(a.value());
                }
                case HirExpr.FieldSet s when s.target() instanceof HirFieldTarget.ThisField -> {
                    if (!(s.receiver() instanceof HirExpr.ThisRef)) {
                        scanExpr(s.receiver());
                    }
                    scanExpr(s.value());
                }
                case HirExpr.FieldGet g -> {
                    switch (g.target()) {
                        case HirFieldTarget.ThisField ignored -> {
                            if (!(g.receiver() instanceof HirExpr.ThisRef)) {
                                scanExpr(g.receiver());
                            }
                        }
                        case HirFieldTarget.JavaField jf -> {
                            if (!jf.pureStaticReceiver()) scanExpr(g.receiver());
                        }
                        default -> scanExpr(g.receiver());
                    }
                }
                case HirExpr.Block b -> {
                    scanVars(b.declaredVars());
                    scanList(b.statements());
                }
                case HirExpr.Match m -> {
                    recordVar(m.scrutineeVar());
                    scanExpr(m.scrutinee());
                    for (HirExpr.MatchArm arm : m.arms()) {
                        scanVars(arm.boundVars());
                        scanPattern(arm.pattern());
                        scanExpr(arm.guard());
                        scanExpr(arm.body());
                    }
                    if (m.elseArm() != null) {
                        recordVar(m.elseArm().var());
                        scanExpr(m.elseArm().body());
                    }
                }
                case HirExpr.For f -> {
                    recordVar(f.loopVar());
                    if (f.countedRange() != null) {
                        scanExpr(f.countedRange().start());
                        scanExpr(f.countedRange().end());
                        scanExpr(f.countedRange().step());
                    } else {
                        scanExpr(f.iterable());
                    }
                    scanList(f.body());
                }
                case HirExpr.Try t -> {
                    scanList(t.tryBody());
                    for (HirExpr.HirCatch cc : t.catches()) {
                        recordVar(cc.var());
                        scanList(cc.body());
                    }
                    if (t.hasFinally()) {
                        scanList(t.finallyBody());
                    }
                }
                case HirExpr.Parallel p -> {
                    for (HirExpr.ParallelBranch br : p.branches()) {
                        scanExpr(br.value());
                    }
                    for (HirExpr.ParallelBranch br : p.branches()) {
                        recordVar(br.target());
                    }
                    if (p.hasJoin()) {
                        scanList(p.joinBody());
                    }
                }
                case HirExpr.SelfTailCall c -> {
                    seenFnRefs.add(c.functionId());
                    scanCallArgs(c.args());
                }
                case HirExpr.Call c -> {
                    switch (c.target()) {
                        case HirCallTarget.SelfRecurse s -> {
                            seenFnRefs.add(s.functionId());
                            scanCallArgs(c.args());
                        }
                        case HirCallTarget.DirectBabble d -> {
                            seenFnRefs.add(d.targetFunctionId());
                            scanCallArgs(c.args());
                        }
                        case HirCallTarget.DirectStaticMethod d -> {
                            if (c.receiver() != null) scanExpr(c.receiver());
                            if (d.targetFunctionId() >= 0) seenFnRefs.add(d.targetFunctionId());
                            scanCallArgs(c.args());
                        }
                        case HirCallTarget.JavaConstructor _ -> scanCallArgs(c.args());
                        case HirCallTarget.JavaMethod jm -> {
                            if (!jm.target().isStatic()) scanExpr(c.receiver());
                            scanCallArgs(c.args());
                        }
                        default -> expr.forEachChild(this::scanExpr);
                    }
                }
                case HirExpr.FunctionRef f -> seenFnRefs.add(f.functionId());
                case HirExpr.DirectNew r -> scanList(r.args());
                case HirExpr.Annotation a when a.op() instanceof AnnotationOp.Move m -> {
                    recordVar(m.var());
                    scanExpr(a.operand());
                }
                default -> expr.forEachChild(this::scanExpr);
            }
        }

        void finalizeNames() {
            // 1. Synthetic global-ID-suffixed temps ($licm17 -> $licm0) vs user variables
            Map<String, List<Integer>> synthByStem = new LinkedHashMap<>();
            Map<String, List<Integer>> userByName = new LinkedHashMap<>();
            int position = 0;
            for (Map.Entry<Integer, String> e : seenVars.entrySet()) {
                int id = e.getKey();
                String name = e.getValue();
                if (alpha && !paramVarIds.contains(id)) {
                    resolvedVars.put(id, "$v" + position++);
                    continue;
                }
                var m = SYNTH_TEMP.matcher(name);
                if (m.matches()) {
                    synthByStem.computeIfAbsent(m.group(1), k -> new ArrayList<>()).add(id);
                } else {
                    userByName.computeIfAbsent(name, k -> new ArrayList<>()).add(id);
                }
            }
            for (Map.Entry<String, List<Integer>> e : synthByStem.entrySet()) {
                String stem = e.getKey();
                List<Integer> ids = e.getValue();
                for (int i = 0; i < ids.size(); i++) {
                    resolvedVars.put(ids.get(i), stem + i);
                }
            }
            for (Map.Entry<String, List<Integer>> e : userByName.entrySet()) {
                String name = e.getKey();
                List<Integer> ids = e.getValue();
                if (ids.size() == 1) {
                    resolvedVars.put(ids.get(0), name);
                } else {
                    for (int i = 0; i < ids.size(); i++) {
                        resolvedVars.put(ids.get(i), name + "#" + (i + 1));
                    }
                }
            }

            // 2. Referenced function names (symbolic; anonymous locally numbered <anon#0>, ...)
            Map<String, List<Integer>> fnsByBase = new LinkedHashMap<>();
            int anonIdx = 0;
            for (int fnId : seenFnRefs) {
                HirFunction fn = module.function(fnId);
                if (fn == null) {
                    resolvedFnRefs.put(fnId, "#" + fnId);
                    continue;
                }
                String base = symbolicFnBase(fn);
                if (base == null) {
                    resolvedFnRefs.put(fnId, "<anon#" + (anonIdx++) + ">");
                } else {
                    fnsByBase.computeIfAbsent(base, k -> new ArrayList<>()).add(fnId);
                }
            }
            for (Map.Entry<String, List<Integer>> e : fnsByBase.entrySet()) {
                List<Integer> ids = e.getValue();
                if (ids.size() == 1) {
                    resolvedFnRefs.put(ids.get(0), e.getKey());
                } else {
                    for (int i = 0; i < ids.size(); i++) {
                        resolvedFnRefs.put(ids.get(i), e.getKey() + "#" + (i + 1));
                    }
                }
            }
        }

        private String symbolicFnBase(HirFunction fn) {
            if (fn.ownerClassId() >= 0) {
                HirClass owner = module.clazz(fn.ownerClassId());
                String member = fn.memberName() != null ? fn.memberName() : fn.name();
                if (owner != null && member != null) {
                    return owner.shape().name() + "." + member;
                }
            }
            if (fn.name() != null && !fn.name().isEmpty()) {
                return fn.name();
            }
            return null;
        }

        @Override
        public String varName(HirVar v) {
            if (v == null) {
                return "_";
            }
            return resolvedVars.getOrDefault(v.id(), v.name() != null ? v.name() : "$v");
        }

        @Override
        public String fnRef(int fnId) {
            return resolvedFnRefs.getOrDefault(fnId, "#" + fnId);
        }

        @Override
        public String classRef(int classId) {
            HirClass cls = module.clazz(classId);
            return cls != null ? cls.shape().name() : "#" + classId;
        }

        @Override
        public String ifaceRef(int ifaceId) {
            HirInterface iface = module.iface(ifaceId);
            return iface != null ? iface.shape().name() : "#" + ifaceId;
        }

        @Override
        public String recordName(int classId, String classTypeId) {
            if (classId >= 0) {
                HirClass cls = module.clazz(classId);
                if (cls != null) {
                    return cls.shape().name();
                }
            }
            return normalizeType(classTypeId);
        }

        @Override
        public String normalizeType(String raw) {
            if (raw == null) {
                return "any";
            }
            String direct = typeNames.get(raw);
            if (direct != null) {
                return direct;
            }
            String cleaned = IrCanonicalSupport.SCRIPT_PREFIX.matcher(raw).replaceAll("");
            cleaned = IrCanonicalSupport.SCRIPT_SELF.matcher(cleaned).replaceAll("<script>");
            cleaned = IrCanonicalSupport.BABBLE_TYPE_ID.matcher(cleaned).replaceAll("$1");
            cleaned = IrCanonicalSupport.JAVA_TYPE_ID.matcher(cleaned).replaceAll("$1");
            return cleaned;
        }
    }

    private static Map<String, String> buildTypeNameMap(HirModule module) {
        Map<String, String> map = new HashMap<>();
        for (HirClass cls : module.classes().values()) {
            String simple = cls.shape().name();
            if (cls.shape().id() != null) {
                map.put(cls.shape().id(), simple);
            }
            if (cls.jvmName() != null) {
                map.put(cls.jvmName(), simple);
            }
        }
        for (HirInterface iface : module.interfaces().values()) {
            String simple = iface.shape().name();
            if (iface.shape().id() != null) {
                map.put(iface.shape().id(), simple);
            }
            if (iface.jvmName() != null) {
                map.put(iface.jvmName(), simple);
            }
        }
        for (Map.Entry<String, String> e : module.allClassJvmNames().entrySet()) {
            if (!map.containsKey(e.getKey())) {
                String simple = IrCanonicalSupport.shortJvmType(e.getValue());
                map.put(e.getKey(), simple);
                map.put(e.getValue(), simple);
            }
        }
        for (Map.Entry<String, String> e : module.allInterfaceJvmNames().entrySet()) {
            if (!map.containsKey(e.getKey())) {
                String simple = IrCanonicalSupport.shortJvmType(e.getValue());
                map.put(e.getKey(), simple);
                map.put(e.getValue(), simple);
            }
        }
        return map;
    }

    private static String typeKindLabel(HirClass cls) {
        return IrCanonicalSupport.typeKindLabel(cls);
    }
}
