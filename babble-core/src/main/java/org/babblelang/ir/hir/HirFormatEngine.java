package org.babblelang.ir.hir;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.IrCanonicalSupport;

/**
 * Shared textual formatting engine backing both {@link HirPrinter} (raw module-global IDs) and
 * {@link HirCanonicalPrinter} (target-scoped normalized IDs for {@code BIP029} goldens) ({@code
 * BIP091-D4}).
 */
final class HirFormatEngine {
    private HirFormatEngine() {}

    interface HirFormatPolicy {
        String varName(HirVar v);

        String fnRef(int fnId);

        String classRef(int classId);

        String ifaceRef(int ifaceId);

        String recordName(int classId, String classTypeId);

        String normalizeType(String raw);

        List<HirExpr> statements(List<HirExpr> stmts, boolean value);

        boolean isAlpha();

        boolean isCanonical();

        boolean isSplicable(HirExpr.Block b, boolean value);
    }

    static final HirFormatPolicy RAW_POLICY =
            new HirFormatPolicy() {
                @Override
                public String varName(HirVar v) {
                    return v == null ? "_" : v.name() + "#" + v.id();
                }

                @Override
                public String fnRef(int fnId) {
                    return "#" + fnId;
                }

                @Override
                public String classRef(int classId) {
                    return "#" + classId;
                }

                @Override
                public String ifaceRef(int ifaceId) {
                    return "#" + ifaceId;
                }

                @Override
                public String recordName(int classId, String classTypeId) {
                    return "#" + classId;
                }

                @Override
                public String normalizeType(String raw) {
                    return raw == null ? "" : raw;
                }

                @Override
                public List<HirExpr> statements(List<HirExpr> stmts, boolean value) {
                    return stmts;
                }

                @Override
                public boolean isAlpha() {
                    return false;
                }

                @Override
                public boolean isCanonical() {
                    return false;
                }

                @Override
                public boolean isSplicable(HirExpr.Block b, boolean value) {
                    return false;
                }
            };

    static void printExpr(StringBuilder sb, HirExpr expr, HirFormatPolicy policy, int indent) {
        if (expr == null) {
            sb.append("null");
            return;
        }
        switch (expr) {
            case HirExpr.Const c -> {
                if (c.value() == null) {
                    sb.append("null");
                } else if (c.value() instanceof String s) {
                    sb.append('"').append(escape(s)).append('"');
                } else if (c.value() instanceof Character ch) {
                    sb.append('\'').append(escape(String.valueOf(ch))).append('\'');
                } else {
                    sb.append(c.value()).append(':').append(kindTag(c.meta().kind()));
                }
            }
            case HirExpr.CoreCollectionRef r ->
                    sb.append("core-col(").append(r.collectionKind()).append(')');
            case HirExpr.CoreExceptionRef ignored -> sb.append("core-exception");
            case HirExpr.VarRead v -> sb.append("var(").append(policy.varName(v.var())).append(')');
            case HirExpr.NameRead n -> sb.append("name(").append(n.name()).append(')');
            case HirExpr.ThisRef ignored -> sb.append("this");
            case HirExpr.RecurseRef ignored -> sb.append("recurse");
            case HirExpr.Def d -> {
                sb.append("(def ").append(d.var() != null ? policy.varName(d.var()) : d.name());
                if (d.value() != null) {
                    if (isMultiline(d.value())) {
                        sb.append('\n');
                        indent(sb, indent + 1);
                        printExpr(sb, d.value(), policy, indent + 1);
                    } else {
                        sb.append(' ');
                        printExpr(sb, d.value(), policy, indent + 1);
                    }
                }
                sb.append(')');
            }
            case HirExpr.VarAssign a -> {
                sb.append("(set ").append(policy.varName(a.var()));
                if (a.operator() != null) sb.append(' ').append(a.operator()).append('=');
                if (isMultiline(a.value())) {
                    sb.append('\n');
                    indent(sb, indent + 1);
                    printExpr(sb, a.value(), policy, indent + 1);
                } else {
                    sb.append(' ');
                    printExpr(sb, a.value(), policy, indent + 1);
                }
                sb.append(')');
            }
            case HirExpr.NameAssign a -> {
                sb.append("(set-name ").append(a.name());
                if (a.operator() != null) sb.append(' ').append(a.operator()).append('=');
                sb.append(' ');
                printExpr(sb, a.value(), policy, indent + 1);
                sb.append(')');
            }
            case HirExpr.FieldSet s -> {
                switch (s.target()) {
                    case HirFieldTarget.ThisFieldInit a -> {
                        sb.append("(init-this-field ").append(a.memberName()).append(' ');
                        printExpr(sb, s.value(), policy, indent + 1);
                        sb.append(')');
                    }
                    case HirFieldTarget.ThisField a -> {
                        sb.append("(set-this-field ");
                        if (!(s.receiver() instanceof HirExpr.ThisRef)) {
                            printExpr(sb, s.receiver(), policy, indent + 1);
                            sb.append('.');
                        }
                        sb.append(a.memberName());
                        if (s.operator() != null) sb.append(' ').append(s.operator()).append('=');
                        sb.append(' ');
                        printExpr(sb, s.value(), policy, indent + 1);
                        sb.append(')');
                    }
                    case HirFieldTarget.JavaField a -> {
                        sb.append("(set-jfield ").append(a.target().field().getName()).append(' ');
                        printExpr(sb, s.receiver(), policy, indent + 1);
                        sb.append(' ');
                        printExpr(sb, s.value(), policy, indent + 1);
                        sb.append(')');
                    }
                    case HirFieldTarget.DynamicMember a -> {
                        sb.append("(set-field ");
                        printExpr(sb, s.receiver(), policy, indent + 1);
                        sb.append('.').append(a.memberName()).append(' ');
                        printExpr(sb, s.value(), policy, indent + 1);
                        sb.append(')');
                    }
                    case HirFieldTarget.ModuleExport ignored ->
                            throw new IllegalStateException("ModuleExport cannot be written");
                }
            }
            case HirExpr.FieldGet g -> {
                switch (g.target()) {
                    case HirFieldTarget.ThisField t -> {
                        if (g.receiver() instanceof HirExpr.ThisRef) {
                            sb.append("(get-this-field ").append(t.memberName()).append(')');
                        } else {
                            sb.append("(get-field ");
                            printExpr(sb, g.receiver(), policy, indent + 1);
                            sb.append('.').append(t.memberName()).append(')');
                        }
                    }
                    case HirFieldTarget.JavaField t -> {
                        sb.append("(get-jfield ")
                                .append(t.target().field().getDeclaringClass().getSimpleName())
                                .append('.')
                                .append(t.target().field().getName());
                        if (!t.pureStaticReceiver()) {
                            sb.append(' ');
                            printExpr(sb, g.receiver(), policy, indent + 1);
                        }
                        sb.append(')');
                    }
                    case HirFieldTarget.ModuleExport t -> {
                        sb.append("(export ");
                        printExpr(sb, g.receiver(), policy, indent + 1);
                        sb.append('.').append(t.target().name()).append(')');
                    }
                    case HirFieldTarget.DynamicMember t -> {
                        sb.append(t.safe() ? "(safe-select " : "(select ");
                        printExpr(sb, g.receiver(), policy, indent + 1);
                        sb.append('.').append(t.memberName()).append(')');
                    }
                    case HirFieldTarget.ThisFieldInit ignored ->
                            throw new IllegalStateException("ThisFieldInit cannot be read");
                }
            }
            case HirExpr.Intrinsic in -> formatIntrinsic(sb, in, policy, indent);
            case HirExpr.TensorFusedKernel fk -> {
                sb.append("(tensor-fused ").append(fk.dtypeName());
                if (fk.reuseFirstUnique()) sb.append(" :reuse");
                sb.append(" steps=").append(fk.steps().size());
                printArgs(sb, fk.inputs(), policy, indent + 1);
                sb.append(')');
            }
            case HirExpr.Unary u -> {
                String tag =
                        switch (u.op()) {
                            case NEGATE -> "neg ";
                            case NOT -> "not ";
                            case BIT_NOT -> "bitnot ";
                        };
                sb.append('(').append(tag);
                printExpr(sb, u.operand(), policy, indent + 1);
                sb.append(')');
            }
            case HirExpr.Binary b -> {
                sb.append('(')
                        .append(b.op().symbol())
                        .append(':')
                        .append(kindTag(b.meta().kind()))
                        .append(' ');
                printExpr(sb, b.left(), policy, indent + 1);
                sb.append(' ');
                printExpr(sb, b.right(), policy, indent + 1);
                sb.append(')');
            }
            case HirExpr.Logic l -> {
                sb.append('(').append(l.op() == HirExpr.LogicOp.AND ? "and " : "or ");
                printExpr(sb, l.left(), policy, indent + 1);
                sb.append(' ');
                printExpr(sb, l.right(), policy, indent + 1);
                sb.append(')');
            }
            case HirExpr.Is i -> {
                sb.append("(is ");
                printExpr(sb, i.left(), policy, indent + 1);
                sb.append(' ');
                if (i.builtin() != null) {
                    sb.append(i.builtin());
                } else if (!i.intersectionTargets().isEmpty()) {
                    for (int k = 0; k < i.intersectionTargets().size(); k++) {
                        if (k > 0) sb.append('&');
                        LoweringTargets.IsTarget t = i.intersectionTargets().get(k);
                        sb.append(
                                policy.normalizeType(
                                        t.typeId() != null ? t.typeId() : t.jvmInternalName()));
                    }
                } else {
                    sb.append(
                            policy.normalizeType(
                                    i.target() != null ? i.target().typeId() : i.descriptor()));
                }
                sb.append(')');
            }
            case HirExpr.As a -> {
                sb.append("(as ");
                printExpr(sb, a.left(), policy, indent + 1);
                sb.append(' ').append(policy.normalizeType(a.targetDescriptor())).append(')');
            }
            case HirExpr.Coerce c -> {
                switch (c.op()) {
                    case CoerceOp.NonNull ignored -> {
                        sb.append("(nonnull ");
                        printExpr(sb, c.operand(), policy, indent + 1);
                        sb.append(')');
                    }
                    case CoerceOp.SpreadAdapt s -> {
                        sb.append("(spread-adapt ").append(s.adapt().kind()).append(' ');
                        printExpr(sb, c.operand(), policy, indent + 1);
                        sb.append(')');
                    }
                    case CoerceOp.JavaSamAdapt j -> {
                        sb.append("(java-sam ").append(j.target().samInterface().getSimpleName());
                        for (Class<?> m : j.target().markers()) {
                            sb.append('&').append(m.getSimpleName());
                        }
                        sb.append(' ');
                        printExpr(sb, c.operand(), policy, indent + 1);
                        sb.append(')');
                    }
                    case CoerceOp.Convert cv -> {
                        if (cv.targetKind() == PrimitiveKind.NONE) {
                            sb.append("(box ");
                        } else if (c.operand().meta().kind() == PrimitiveKind.NONE) {
                            sb.append("(unbox[").append(kindTag(cv.targetKind())).append("] ");
                        } else if (cv.isChecked()) {
                            sb.append("(convert.checked[")
                                    .append(kindTag(cv.targetKind()))
                                    .append("] ");
                        } else {
                            sb.append("(convert[").append(kindTag(cv.targetKind())).append("] ");
                        }
                        printExpr(sb, c.operand(), policy, indent + 1);
                        sb.append(')');
                    }
                    case CoerceOp.ProvenConvert pv -> {
                        sb.append("(proven-convert[").append(kindTag(pv.targetKind())).append("] ");
                        printExpr(sb, c.operand(), policy, indent + 1);
                        sb.append(')');
                    }
                    case CoerceOp.Widen w -> {
                        PrimitiveKind target = PrimitiveKind.ofNumericRank(w.wideningRank());
                        sb.append("(widen[")
                                .append(
                                        target != PrimitiveKind.NONE
                                                ? kindTag(target)
                                                : w.wideningRank())
                                .append("] ");
                        printExpr(sb, c.operand(), policy, indent + 1);
                        sb.append(')');
                    }
                    case CoerceOp.BoxFlagSet b -> {
                        sb.append("(box-flagset[").append(b.flagSet().enumName()).append("] ");
                        printExpr(sb, c.operand(), policy, indent + 1);
                        sb.append(')');
                    }
                    case CoerceOp.UnboxFlagSet u -> {
                        sb.append("(unbox-flagset[").append(u.flagSet().enumName()).append("] ");
                        printExpr(sb, c.operand(), policy, indent + 1);
                        sb.append(')');
                    }
                }
            }
            case HirExpr.Annotation a -> {
                switch (a.op()) {
                    case AnnotationOp.TypeApply ignored -> {
                        sb.append("(type-apply ");
                        printExpr(sb, a.operand(), policy, indent + 1);
                        sb.append(')');
                    }
                    case AnnotationOp.Move ignored -> {
                        sb.append("(move ");
                        printExpr(sb, a.operand(), policy, indent + 1);
                        sb.append(')');
                    }
                    case AnnotationOp.Freeze ignored -> {
                        sb.append("(freeze ");
                        printExpr(sb, a.operand(), policy, indent + 1);
                        sb.append(')');
                    }
                    case AnnotationOp.Narrow n -> {
                        if (n.narrowKind() == HirExpr.NarrowKind.BOUNDS) {
                            printExpr(sb, a.operand(), policy, indent);
                        } else {
                            if (n.narrowKind() == HirExpr.NarrowKind.NON_NULL) {
                                sb.append("(narrow.nonnull ");
                            } else {
                                sb.append("(narrow.is[")
                                        .append(policy.normalizeType(n.targetDesc()))
                                        .append("] ");
                            }
                            printExpr(sb, a.operand(), policy, indent + 1);
                            sb.append(')');
                        }
                    }
                }
            }
            case HirExpr.Block b -> {
                List<HirExpr> statements = policy.statements(b.statements(), true);
                if (statements.isEmpty()) {
                    sb.append("(block)");
                } else if (policy.isAlpha()
                        && statements.size() == 1
                        && policy.isSplicable(b, true)) {
                    printExpr(sb, statements.get(0), policy, indent);
                } else if (statements.size() == 1 && !isMultiline(statements.get(0))) {
                    sb.append("(block ");
                    printExpr(sb, statements.get(0), policy, indent + 1);
                    sb.append(')');
                } else {
                    sb.append("(block");
                    for (HirExpr s : statements) {
                        sb.append('\n');
                        indent(sb, indent + 1);
                        printExpr(sb, s, policy, indent + 1);
                    }
                    sb.append(')');
                }
            }
            case HirExpr.If i -> {
                sb.append("(if ");
                printExpr(sb, i.cond(), policy, indent + 1);
                if (isMultiline(i.thenBranch())
                        || (i.elseBranch() != null && isMultiline(i.elseBranch()))) {
                    sb.append('\n');
                    indent(sb, indent + 1);
                    printExpr(sb, i.thenBranch(), policy, indent + 1);
                    if (i.elseBranch() != null) {
                        sb.append('\n');
                        indent(sb, indent + 1);
                        printExpr(sb, i.elseBranch(), policy, indent + 1);
                    }
                } else {
                    sb.append(' ');
                    printExpr(sb, i.thenBranch(), policy, indent + 1);
                    if (i.elseBranch() != null) {
                        sb.append(' ');
                        printExpr(sb, i.elseBranch(), policy, indent + 1);
                    }
                }
                sb.append(')');
            }
            case HirExpr.Match m -> {
                sb.append("(match ");
                printExpr(sb, m.scrutinee(), policy, indent + 1);
                for (HirExpr.MatchArm arm : m.arms()) {
                    sb.append('\n');
                    indent(sb, indent + 1);
                    sb.append("(case ");
                    printPattern(sb, arm.pattern(), policy, indent + 2);
                    if (arm.guard() != null) {
                        sb.append(" if ");
                        printExpr(sb, arm.guard(), policy, indent + 2);
                    }
                    sb.append(' ');
                    printExpr(sb, arm.body(), policy, indent + 2);
                    sb.append(')');
                }
                if (m.elseArm() != null) {
                    sb.append('\n');
                    indent(sb, indent + 1);
                    sb.append("(else");
                    if (m.elseArm().var() != null) {
                        sb.append(' ').append(policy.varName(m.elseArm().var()));
                    }
                    sb.append(' ');
                    printExpr(sb, m.elseArm().body(), policy, indent + 2);
                    sb.append(')');
                }
                sb.append(')');
            }
            case HirExpr.While w -> {
                sb.append("(while ");
                printExpr(sb, w.cond(), policy, indent + 1);
                sb.append('\n');
                indent(sb, indent + 1);
                if (policy.isAlpha()) {
                    sb.append("(block");
                    for (HirExpr s : policy.statements(List.of(w.body()), false)) {
                        sb.append('\n');
                        indent(sb, indent + 2);
                        printExpr(sb, s, policy, indent + 2);
                    }
                    sb.append(')');
                } else {
                    printExpr(sb, w.body(), policy, indent + 1);
                }
                sb.append(')');
            }
            case HirExpr.For f -> {
                if (f.countedRange() != null) {
                    HirExpr.CountedRangeLoop cr = f.countedRange();
                    sb.append("(for-range ");
                    sb.append(f.loopVar() != null ? policy.varName(f.loopVar()) : "_");
                    sb.append(cr.inclusive() ? " .. " : " ..< ");
                    printExpr(sb, cr.start(), policy, indent + 1);
                    sb.append(' ');
                    printExpr(sb, cr.end(), policy, indent + 1);
                    if (cr.step() != null) {
                        sb.append(" step ");
                        printExpr(sb, cr.step(), policy, indent + 1);
                    }
                    if (cr.descending()) {
                        sb.append(" reversed");
                    }
                } else {
                    sb.append("(for ");
                    sb.append(f.loopVar() != null ? policy.varName(f.loopVar()) : "_")
                            .append(" in ");
                    printExpr(sb, f.iterable(), policy, indent + 1);
                }
                sb.append('\n');
                indent(sb, indent + 1);
                sb.append("(block");
                for (HirExpr s : policy.statements(f.body(), false)) {
                    sb.append('\n');
                    indent(sb, indent + 2);
                    printExpr(sb, s, policy, indent + 2);
                }
                sb.append("))");
            }
            case HirExpr.Try t -> {
                sb.append("(try");
                sb.append('\n');
                indent(sb, indent + 1);
                sb.append("(block");
                for (HirExpr s : policy.statements(t.tryBody(), true)) {
                    sb.append('\n');
                    indent(sb, indent + 2);
                    printExpr(sb, s, policy, indent + 2);
                }
                sb.append(')');
                for (HirExpr.HirCatch cc : t.catches()) {
                    sb.append('\n');
                    indent(sb, indent + 1);
                    sb.append("(catch ");
                    sb.append(cc.var() != null ? policy.varName(cc.var()) : "_");
                    if (cc.target() != null && cc.target().typeDescriptor() != null) {
                        sb.append(':').append(policy.normalizeType(cc.target().typeDescriptor()));
                    }
                    for (HirExpr s : policy.statements(cc.body(), true)) {
                        sb.append('\n');
                        indent(sb, indent + 2);
                        printExpr(sb, s, policy, indent + 2);
                    }
                    sb.append(')');
                }
                if (t.hasFinally()) {
                    sb.append('\n');
                    indent(sb, indent + 1);
                    sb.append("(finally");
                    for (HirExpr s : policy.statements(t.finallyBody(), false)) {
                        sb.append('\n');
                        indent(sb, indent + 2);
                        printExpr(sb, s, policy, indent + 2);
                    }
                    sb.append(')');
                }
                sb.append(')');
            }
            case HirExpr.Parallel p -> {
                sb.append("(parallel");
                for (HirExpr.ParallelBranch br : p.branches()) {
                    sb.append('\n');
                    indent(sb, indent + 1);
                    sb.append("(branch ");
                    sb.append(
                            br.target() != null
                                    ? policy.varName(br.target())
                                    : (br.name() != null ? br.name() : "_"));
                    sb.append(' ');
                    printExpr(sb, br.value(), policy, indent + 2);
                    sb.append(')');
                }
                if (p.hasJoin()) {
                    sb.append('\n');
                    indent(sb, indent + 1);
                    sb.append("(then");
                    for (HirExpr s : policy.statements(p.joinBody(), true)) {
                        sb.append('\n');
                        indent(sb, indent + 2);
                        printExpr(sb, s, policy, indent + 2);
                    }
                    sb.append(')');
                }
                sb.append(')');
            }
            case HirExpr.Break b -> {
                sb.append("(break");
                if (b.value() != null) {
                    sb.append(' ');
                    printExpr(sb, b.value(), policy, indent + 1);
                }
                sb.append(')');
            }
            case HirExpr.Continue ignored -> sb.append("(continue)");
            case HirExpr.Return r -> {
                sb.append("(return ");
                printExpr(sb, r.value(), policy, indent + 1);
                sb.append(')');
            }
            case HirExpr.Throw th -> {
                sb.append("(throw ");
                printExpr(sb, th.value(), policy, indent + 1);
                sb.append(')');
            }
            case HirExpr.Call c -> formatCall(sb, c, policy, indent);
            case HirExpr.SelfTailCall c -> {
                sb.append("(tail-call ").append(policy.fnRef(c.functionId()));
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirExpr.MakeOverloadSet m -> {
                sb.append("(overload");
                printArgs(sb, m.operands(), policy, indent + 1);
                sb.append(')');
            }
            case HirExpr.OverloadSelect s -> {
                sb.append("(overload-select #").append(s.index()).append(' ');
                printExpr(sb, s.set(), policy, indent + 1);
                sb.append(')');
            }
            case HirExpr.FunctionRef f ->
                    sb.append("(fn-ref ").append(policy.fnRef(f.functionId())).append(')');
            case HirExpr.ClassExpr c ->
                    sb.append("(class-ref ").append(policy.classRef(c.classId())).append(')');
            case HirExpr.InterfaceExpr i ->
                    sb.append("(iface-ref ").append(policy.ifaceRef(i.interfaceId())).append(')');
            case HirExpr.EnumConstRef e ->
                    sb.append("(enum-const ")
                            .append(e.enumName())
                            .append('.')
                            .append(e.constantName())
                            .append('#')
                            .append(e.ordinal())
                            .append(')');
            case HirExpr.DirectNew r -> {
                sb.append(r.valueType() ? "(record-new " : "(direct-new ")
                        .append(policy.recordName(r.classId(), r.classTypeId()));
                if (r.ctorIndex() > 0) {
                    sb.append('#').append(r.ctorIndex());
                }
                printArgs(sb, r.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirExpr.RecordReuse r -> {
                sb.append("(record-reuse ");
                printExpr(sb, r.target(), policy, indent + 1);
                sb.append(' ').append(policy.recordName(r.classId(), r.classTypeId()));
                printArgs(sb, r.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirExpr.Literally l -> {
                sb.append("(literally ");
                printExpr(sb, l.body(), policy, indent + 1);
                sb.append(')');
            }
        }
    }

    static boolean isMultiline(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        return switch (expr) {
            case HirExpr.Block b ->
                    b.statements().size() > 1
                            || (b.statements().size() == 1 && isMultiline(b.statements().get(0)));
            case HirExpr.While ignored -> true;
            case HirExpr.For ignored -> true;
            case HirExpr.Try ignored -> true;
            case HirExpr.Parallel ignored -> true;
            case HirExpr.Match ignored -> true;
            case HirExpr.If i -> isMultiline(i.thenBranch()) || isMultiline(i.elseBranch());
            default -> false;
        };
    }

    static void printPattern(
            StringBuilder sb, HirPattern pattern, HirFormatPolicy policy, int indent) {
        switch (pattern) {
            case HirPattern.Const c -> {
                if (c.isEnum()) {
                    sb.append(c.enumClass().getSimpleName())
                            .append('.')
                            .append(c.enumConstantName());
                } else if (c.value() == null) {
                    sb.append("null");
                } else if (c.value() instanceof String s) {
                    sb.append('"').append(escape(s)).append('"');
                } else if (c.value() instanceof Character ch) {
                    sb.append('\'').append(escape(String.valueOf(ch))).append('\'');
                } else {
                    sb.append(c.value()).append(':').append(kindTag(c.kind()));
                }
            }
            case HirPattern.BabbleEnumConst e ->
                    sb.append("(babble-enum ")
                            .append(e.enumName())
                            .append('.')
                            .append(e.constantName())
                            .append('#')
                            .append(e.ordinal())
                            .append(')');
            case HirPattern.Wildcard ignored -> sb.append('_');
            case HirPattern.ValueExpr v -> printExpr(sb, v.expr(), policy, indent);
            case HirPattern.TypeTest t -> {
                sb.append("(is ");
                if (t.builtin() != null) {
                    sb.append(t.builtin());
                } else if (t.target() != null && t.target().typeId() != null) {
                    sb.append(policy.normalizeType(t.target().typeId()));
                } else if (t.descriptor() != null) {
                    sb.append(policy.normalizeType(t.descriptor()));
                } else {
                    sb.append("?");
                }
                sb.append(')');
            }
            case HirPattern.Bind b -> {
                sb.append("(bind ").append(b.var() != null ? policy.varName(b.var()) : "_");
                if (b.inner() != null) {
                    sb.append(' ');
                    printPattern(sb, b.inner(), policy, indent);
                }
                sb.append(')');
            }
            case HirPattern.Or o -> {
                sb.append("(or");
                for (HirPattern alt : o.alternatives()) {
                    sb.append(' ');
                    printPattern(sb, alt, policy, indent);
                }
                sb.append(')');
            }
            case HirPattern.Relational r -> {
                sb.append('(').append(r.op().symbol()).append(' ');
                printExpr(sb, r.rhs(), policy, indent);
                sb.append(')');
            }
            case HirPattern.RangeTest r -> {
                sb.append(r.inclusive() ? "(range-pat .. " : "(range-pat ..< ");
                printExpr(sb, r.lo(), policy, indent);
                sb.append(' ');
                printExpr(sb, r.hi(), policy, indent);
                if (r.step() != null) {
                    sb.append(" step ");
                    printExpr(sb, r.step(), policy, indent);
                }
                sb.append(')');
            }
            case HirPattern.Membership m -> {
                sb.append("(in ");
                printExpr(sb, m.container(), policy, indent);
                sb.append(')');
            }
            case HirPattern.RecordDestructure rd -> {
                sb.append("(record-pat ");
                if (rd.isJavaRecord()) {
                    sb.append(rd.javaRecordClass().getSimpleName());
                } else {
                    sb.append(policy.normalizeType(rd.babbleTypeId()));
                }
                for (int i = 0; i < rd.fieldPatterns().size(); i++) {
                    sb.append(' ').append(rd.fieldNames().get(i)).append('=');
                    printPattern(sb, rd.fieldPatterns().get(i), policy, indent);
                }
                sb.append(')');
            }
            case HirPattern.SequenceDestructure sd -> {
                sb.append(sd.isTuple() ? "(tuple-pat" : sd.isArray() ? "(array-pat" : "(list-pat");
                for (HirPattern ep : sd.elemPatterns()) {
                    sb.append(' ');
                    printPattern(sb, ep, policy, indent);
                }
                if (sd.hasRest()) {
                    sb.append(" ...");
                    if (sd.restVar() != null) {
                        sb.append(policy.varName(sd.restVar()));
                    }
                }
                sb.append(')');
            }
        }
    }

    private static void formatIntrinsic(
            StringBuilder sb, HirExpr.Intrinsic in, HirFormatPolicy policy, int indent) {
        switch (in.op()) {
            case HirIntrinsic.IntParseFallback f ->
                    sb.append("int-parse(\"").append(escape(f.text())).append("\")");
            case HirIntrinsic.ArrayCreate c -> {
                sb.append("(array-new ").append(c.kind());
                printArgs(sb, in.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirIntrinsic.ArrayOp op -> {
                sb.append("(array-op ").append(op.kind()).append(' ');
                printExpr(sb, in.receiver(), policy, indent + 1);
                printArgs(sb, in.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirIntrinsic.SliceOp op -> {
                sb.append("(slice-op ").append(op.kind()).append(' ');
                printExpr(sb, in.receiver(), policy, indent + 1);
                printArgs(sb, in.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirIntrinsic.TensorOp to -> {
                sb.append("(tensor-op ").append(to.plan().kind());
                if (to.plan().opDetail() != null) sb.append(':').append(to.plan().opDetail());
                if (to.reuseFirstUnique()) sb.append(" :reuse");
                if (in.receiver() != null) {
                    sb.append(' ');
                    printExpr(sb, in.receiver(), policy, indent + 1);
                }
                printArgs(sb, in.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirIntrinsic.NdSeqOp ns -> {
                sb.append("(nd-seq-op ").append(ns.plan().kind());
                if (ns.uniqueSource()) sb.append(" :unique");
                if (in.receiver() != null) {
                    sb.append(' ');
                    printExpr(sb, in.receiver(), policy, indent + 1);
                }
                printArgs(sb, in.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirIntrinsic.AutogradOp ao -> {
                sb.append("(autograd-op ").append(ao.plan().kind());
                if (in.receiver() != null) {
                    sb.append(' ');
                    printExpr(sb, in.receiver(), policy, indent + 1);
                }
                printArgs(sb, in.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirIntrinsic.Range r -> {
                sb.append("(range ").append(r.inclusive() ? ".. " : "..< ");
                printExpr(sb, r.start(in.args()), policy, indent + 1);
                sb.append(' ');
                printExpr(sb, r.end(in.args()), policy, indent + 1);
                sb.append(')');
            }
            case HirIntrinsic.EnumOp e -> {
                sb.append("(enum-op.")
                        .append(e.op().name().toLowerCase(java.util.Locale.ROOT))
                        .append(' ');
                printExpr(sb, in.receiver(), policy, indent + 1);
                HirExpr arg = e.arg(in.args());
                if (arg != null) {
                    sb.append(' ');
                    printExpr(sb, arg, policy, indent + 1);
                }
                sb.append(')');
            }
            case HirIntrinsic.FlagSetOp fs -> {
                sb.append("(flagset-op.")
                        .append(fs.kind().name().toLowerCase(java.util.Locale.ROOT))
                        .append(' ')
                        .append(fs.flagSet().enumName());
                if (in.receiver() != null) {
                    sb.append(' ');
                    printExpr(sb, in.receiver(), policy, indent + 1);
                }
                printArgs(sb, in.args(), policy, indent + 1);
                sb.append(')');
            }
        }
    }

    private static void formatCall(
            StringBuilder sb, HirExpr.Call c, HirFormatPolicy policy, int indent) {
        switch (c.target()) {
            case HirCallTarget.CoreCollection cc -> {
                sb.append("(core-new ").append(cc.collectionKind());
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirCallTarget.Super sc -> {
                sb.append("(super.").append(sc.memberName());
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirCallTarget.SelfRecurse sr -> {
                sb.append("(self-recurse ").append(policy.fnRef(sr.functionId()));
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirCallTarget.DirectBabble db -> {
                String targetName;
                if (db.externalTarget() != null) {
                    String ov =
                            db.externalTarget().overloadAltIndex() >= 0
                                    ? "$" + db.externalTarget().overloadAltIndex()
                                    : "";
                    targetName =
                            db.externalTarget().moduleName()
                                    + "#"
                                    + db.externalTarget().exportName()
                                    + ov;
                } else {
                    targetName = policy.fnRef(db.targetFunctionId());
                }
                sb.append("(call-fn ").append(targetName);
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirCallTarget.DirectStaticMethod ds -> {
                sb.append("(call-static ");
                printExpr(sb, c.receiver(), policy, indent + 1);
                sb.append('.').append(ds.memberName());
                if (ds.externalTarget() != null) {
                    String ov =
                            ds.externalTarget().overloadAltIndex() >= 0
                                    ? "$" + ds.externalTarget().overloadAltIndex()
                                    : "";
                    sb.append(' ')
                            .append(ds.externalTarget().moduleName())
                            .append('#')
                            .append(ds.externalTarget().exportName())
                            .append(ov);
                } else if (ds.targetFunctionId() >= 0) {
                    sb.append(' ').append(policy.fnRef(ds.targetFunctionId()));
                }
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirCallTarget.DirectThisMethod dt -> {
                if (c.receiver() != null) {
                    sb.append("(call-method ");
                    printExpr(sb, c.receiver(), policy, indent + 1);
                    sb.append('.').append(dt.memberName());
                } else {
                    sb.append("(call-this.").append(dt.memberName());
                }
                if (!policy.isCanonical() && dt.targetFunctionId() >= 0) {
                    sb.append(' ').append(policy.fnRef(dt.targetFunctionId()));
                }
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirCallTarget.Interface ic -> {
                sb.append("(call-iface ");
                printExpr(sb, c.receiver(), policy, indent + 1);
                sb.append('.').append(ic.memberName());
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirCallTarget.JavaConstructor jc -> {
                sb.append("(jnew ")
                        .append(jc.target().constructor().getDeclaringClass().getSimpleName());
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirCallTarget.JavaMethod jm -> {
                sb.append("(jcall ")
                        .append(jm.target().method().getDeclaringClass().getSimpleName())
                        .append('.')
                        .append(jm.target().method().getName());
                if (!jm.target().isStatic()) {
                    sb.append(' ');
                    printExpr(sb, c.receiver(), policy, indent + 1);
                }
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirCallTarget.CoreMethod cm -> {
                sb.append("(core-call ")
                        .append(cm.coreKind())
                        .append('.')
                        .append(cm.memberName())
                        .append(' ');
                printExpr(sb, c.receiver(), policy, indent + 1);
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirCallTarget.Safe sc -> {
                sb.append("(safe-call ");
                printExpr(sb, c.receiver(), policy, indent + 1);
                sb.append("?.").append(sc.memberName());
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirCallTarget.Dynamic _ -> {
                sb.append("(call ");
                printExpr(sb, c.receiver(), policy, indent + 1);
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
            case HirCallTarget.OverloadDispatch _ -> {
                sb.append("(overload-dispatch ");
                printExpr(sb, c.receiver(), policy, indent + 1);
                printCallArgs(sb, c.args(), policy, indent + 1);
                sb.append(')');
            }
        }
    }

    private static void printArgs(
            StringBuilder sb, List<HirExpr> args, HirFormatPolicy policy, int indent) {
        for (HirExpr arg : args) {
            sb.append(' ');
            printExpr(sb, arg, policy, indent);
        }
    }

    private static void printCallArgs(
            StringBuilder sb, List<HirCallArg> args, HirFormatPolicy policy, int indent) {
        for (HirCallArg arg : args) {
            sb.append(' ');
            if (arg.spread()) {
                sb.append("...");
            }
            if (arg.name() != null) {
                sb.append(arg.name()).append('=');
            }
            printExpr(sb, arg.value(), policy, indent);
        }
    }

    static void indent(StringBuilder sb, int level) {
        IrCanonicalSupport.indent(sb, level);
    }

    static String kindTag(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> "byte";
            case SHORT -> "short";
            case INT -> "int";
            case LONG -> "long";
            case FLOAT16 -> "float16";
            case BFLOAT16 -> "bfloat16";
            case FLOAT -> "float";
            case DOUBLE -> "double";
            case BOOL -> "bool";
            case CHAR -> "char";
            case NONE -> "obj";
        };
    }

    static String escape(String s) {
        return IrCanonicalSupport.escapeString(s);
    }
}
