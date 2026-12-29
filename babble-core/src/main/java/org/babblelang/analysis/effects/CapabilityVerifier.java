package org.babblelang.analysis.effects;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.LoopId;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.types.OpenCollectionCapRules;
import org.babblelang.common.ClassShape;
import org.babblelang.common.SourceSpan;

/**
 * Independent, fail-closed post-analysis verifier for Babble's 2×3 reference capability invariants
 * ({@code BIP053}, {@code BIP046}).
 *
 * <p>Runs automatically whenever {@code babble.verify=true} and analysis accepted the program with
 * zero diagnostics. Unlike {@link CoreEffectAnalyzer}, this checker performs no inference, alias
 * solving, or fixpoint iteration: it walks the final {@link TypedProgramTree} and cross-checks
 * {@link EffectChecker#nodeCapabilities} against ground-truth declared capabilities from the tree.
 */
public final class CapabilityVerifier {
    private final Predicate<Type> isDeeplyImmutable;
    private final BiFunction<TypeDescriptor, TypeDescriptor.Member, Type> memberTypeLookup;
    private final Map<Integer, Capability> nodeCaps;
    private final TypedProgramTree tree;
    private final Map<BindingId, Capability> declaredBindingCaps = new HashMap<>();
    private final Map<LoopId, TypedExpr> enclosingLoops = new HashMap<>();

    private CapabilityVerifier(
            Predicate<Type> isDeeplyImmutable,
            BiFunction<TypeDescriptor, TypeDescriptor.Member, Type> memberTypeLookup,
            Map<Integer, Capability> nodeCaps,
            TypedProgramTree tree) {
        this.isDeeplyImmutable = Objects.requireNonNull(isDeeplyImmutable, "isDeeplyImmutable");
        this.memberTypeLookup = memberTypeLookup;
        this.nodeCaps = Objects.requireNonNull(nodeCaps, "nodeCaps");
        this.tree = Objects.requireNonNull(tree, "tree");
    }

    public static void verify(EffectChecker ec, TypedProgramTree tree) {
        Objects.requireNonNull(ec, "ec");
        Objects.requireNonNull(tree, "tree");
        verify(ec.javaResolver::isDeeplyImmutable, ec.host::memberType, ec.nodeCapabilities, tree);
    }

    public static void verify(
            Predicate<Type> isDeeplyImmutable,
            Map<Integer, Capability> nodeCaps,
            TypedProgramTree tree) {
        verify(isDeeplyImmutable, null, nodeCaps, tree);
    }

    public static void verify(
            Predicate<Type> isDeeplyImmutable,
            BiFunction<TypeDescriptor, TypeDescriptor.Member, Type> memberTypeLookup,
            Map<Integer, Capability> nodeCaps,
            TypedProgramTree tree) {
        new CapabilityVerifier(isDeeplyImmutable, memberTypeLookup, nodeCaps, tree).run();
    }

    private void run() {
        collectDeclaredBindingCapabilities();
        verifyDeclaredTypes();
        verifyTopLevel();
        verifyCallables();
        verifyTypeDecls();
    }

    // ---------------------------------------------------------------- 1. Declared capabilities

    private void collectDeclaredBindingCapabilities() {
        declaredBindingCaps.putAll(tree.sessionBindingCapabilities());
        for (TypedTypeDecl td : tree.types()) {
            collectFieldCaps(td.fields());
            collectFieldCaps(td.staticFields());
        }
        for (TypedCallable c : tree.callables()) {
            for (TypedParam p : c.params()) {
                if (p.binding() != null) {
                    declaredBindingCaps.put(p.binding(), p.capability());
                }
            }
        }
        Set<Integer> seen = new HashSet<>();
        for (TypedExpr stmt : tree.topLevelStatements()) {
            collectLocalDeclCaps(stmt, seen);
        }
        for (TypedCallable c : tree.callables()) {
            for (TypedParam p : c.params()) {
                collectLocalDeclCaps(p.defaultValue(), seen);
            }
            collectLocalDeclCaps(c.body(), seen);
        }
        for (TypedTypeDecl td : tree.types()) {
            for (TypedExpr s : td.bodyStatements()) {
                collectLocalDeclCaps(s, seen);
            }
            for (TypedExpr s : td.staticStatements()) {
                collectLocalDeclCaps(s, seen);
            }
        }
    }

    private void collectFieldCaps(List<TypedFieldDecl> fields) {
        for (TypedFieldDecl f : fields) {
            if (isDataField(f) && f.binding() != null) {
                declaredBindingCaps.put(f.binding(), f.capability());
            }
        }
    }

    private static boolean isDataField(TypedFieldDecl f) {
        return !f.isMethod() && !f.isOverload();
    }

    private void collectLocalDeclCaps(TypedExpr expr, Set<Integer> seen) {
        if (expr == null) {
            return;
        }
        if (expr.nodeId() > 0 && !seen.add(expr.nodeId())) {
            return;
        }
        if (expr instanceof TypedExpr.LocalDecl def
                && def.binding() != null
                && def.declaredCapability() != null) {
            declaredBindingCaps.put(def.binding(), def.declaredCapability());
        }
        TypedTreeWalk.forEachChild(expr, child -> collectLocalDeclCaps(child, seen));
    }

    // ---------------------------------------------------------------- 2. Stored-position checks

    private void verifyDeclaredTypes() {
        for (TypedTypeDecl td : tree.types()) {
            if (!td.inFile()) {
                continue;
            }
            String typeLabel = td.name() != null ? td.name() : td.typeDescriptor().name;
            verifyStoredFields(typeLabel, td.fields());
            verifyStoredFields(typeLabel + " static", td.staticFields());
        }
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile()) {
                continue;
            }
            if (c.isFunction()
                    && c.signature() != null
                    && c.signature().returnCapability() == null) {
                fail(
                        "Function "
                                + callableLabel(c)
                                + " has null FunctionType.returnCapability()",
                        c.span());
            }
            for (TypedParam p : c.params()) {
                if (p.declaredType() != null && p.capability() != Capability.CONST_BORROWED) {
                    verifyNoBorrowedOrUniqueStoredArgs(
                            p.declaredType(),
                            "parameter " + p.name() + " of " + callableLabel(c),
                            p.span());
                }
            }
            Capability retCap = c.declaredReturnCapability();
            if (c.isFunction() && retCap != null && retCap != Capability.CONST_BORROWED) {
                verifyNoBorrowedOrUniqueStoredArgs(
                        c.declaredReturnType(), "return type of " + callableLabel(c), c.span());
            }
        }
    }

    private void verifyStoredFields(String ownerLabel, List<TypedFieldDecl> fields) {
        for (TypedFieldDecl f : fields) {
            if (!isDataField(f)) {
                continue;
            }
            Capability cap = f.capability();
            boolean ownedField = cap.isUnique() && f.isPrivate() && !f.isStatic();
            if (cap.isBorrowed() || (cap.isUnique() && !ownedField)) {
                fail(
                        "Stored field "
                                + ownerLabel
                                + "."
                                + f.name()
                                + " has illegal capability "
                                + cap.display(),
                        f.span());
            }
            verifyNoBorrowedOrUniqueStoredArgs(
                    f.type(), "field " + ownerLabel + "." + f.name(), f.span());
        }
    }

    private void verifyNoBorrowedOrUniqueStoredArgs(Type type, String context, SourceSpan span) {
        if (type == null || type == Type.ERROR) {
            return;
        }
        switch (type) {
            case Type.Array a -> {
                if (Type.withoutNull(a.element()) instanceof Type.Slice) {
                    fail(
                            "slice of T is always borrowed and cannot be stored in "
                                    + context
                                    + ": "
                                    + type,
                            span);
                }
                checkStoredArgCap(a.elementCapability(), type, "element", context, span);
                verifyNoBorrowedOrUniqueStoredArgs(a.element(), context, span);
            }
            case Type.Slice s -> {
                checkStoredArgCap(s.elementCapability(), type, "element", context, span);
                verifyNoBorrowedOrUniqueStoredArgs(s.element(), context, span);
            }
            case InstanceType inst ->
                    verifyStoredTypeArgs(
                            type, inst.typeArguments(), inst.typeArgCapabilities(), context, span);
            case JavaInstanceType ji ->
                    verifyStoredTypeArgs(
                            type, ji.typeArguments(), ji.typeArgCapabilities(), context, span);
            case Type.Union u -> {
                for (Type m : u.members()) {
                    verifyNoBorrowedOrUniqueStoredArgs(m, context, span);
                }
            }
            case IntersectionType inter -> {
                for (Type m : inter.members()) {
                    verifyNoBorrowedOrUniqueStoredArgs(m, context, span);
                }
            }
            case Type.TypeAlias ta ->
                    verifyNoBorrowedOrUniqueStoredArgs(ta.aliased(), context, span);
            default -> {}
        }
    }

    private void verifyStoredTypeArgs(
            Type ownerType,
            List<Type> args,
            List<Capability> caps,
            String context,
            SourceSpan span) {
        for (Capability c : caps) {
            checkStoredArgCap(c, ownerType, "type-argument", context, span);
        }
        for (Type arg : args) {
            if (Type.withoutNull(arg) instanceof Type.Slice) {
                fail(
                        "slice of T is always borrowed and cannot be stored in "
                                + context
                                + ": "
                                + ownerType,
                        span);
            }
            verifyNoBorrowedOrUniqueStoredArgs(arg, context, span);
        }
    }

    private static void checkStoredArgCap(
            Capability cap, Type ownerType, String kind, String context, SourceSpan span) {
        if (cap.isBorrowed() || cap.isUnique()) {
            fail(
                    "Stored type "
                            + ownerType
                            + " in "
                            + context
                            + " has illegal "
                            + kind
                            + " capability "
                            + cap.display(),
                    span);
        }
    }

    // ---------------------------------------------------------------- 3. Program root walkers

    private void verifyTopLevel() {
        for (TypedExpr stmt : tree.topLevelStatements()) {
            verifyExpr(stmt, null, false, true);
        }
    }

    private void verifyCallables() {
        for (TypedCallable c : tree.callables()) {
            if (!c.inFile() || (c.isInterfaceMember() && c.body() == null)) {
                continue;
            }
            boolean inCtor = c.isConstructor();
            for (TypedParam p : c.params()) {
                verifyExpr(p.defaultValue(), c, inCtor, true);
            }
            if (c.body() != null) {
                verifyExpr(c.body(), c, inCtor, true);
                Capability retCap = c.declaredReturnCapability();
                if (c.isFunction()
                        && retCap != null
                        && !c.declaredEffects().axiom()
                        && !InitEffectAnalyzer.endsWithReturn(c.body())) {
                    Capability bodyCap = nodeCaps.get(c.body().nodeId());
                    verifyTransfer(
                            c.body(),
                            bodyCap,
                            retCap,
                            c.body().type(),
                            c.declaredReturnType(),
                            "return of " + callableLabel(c),
                            c.body().span());
                }
            }
        }
    }

    private void verifyTypeDecls() {
        for (TypedTypeDecl td : tree.types()) {
            if (!td.inFile()) {
                continue;
            }
            if (td.kind() != ClassShape.Kind.INTERFACE) {
                for (TypedExpr stmt : td.bodyStatements()) {
                    verifyClassBodyStatement(stmt);
                }
            }
            if (td.hasStaticBlock()) {
                for (TypedExpr stmt : td.staticStatements()) {
                    verifyExpr(stmt, null, false, true);
                }
            }
        }
    }

    private void verifyClassBodyStatement(TypedExpr stmt) {
        if (stmt instanceof TypedExpr.LocalDecl def
                && (def.init() instanceof TypedExpr.Lambda
                        || def.init() instanceof TypedExpr.OverloadLiteral)) {
            return;
        }
        verifyExpr(stmt, null, true, true);
    }

    // ---------------------------------------------------------------- 4. Expression verification

    private void verifyExpr(
            TypedExpr expr, TypedCallable owner, boolean inCtor, boolean requireCap) {
        if (expr == null) {
            return;
        }
        Capability selfCap = expr.nodeId() > 0 ? nodeCaps.get(expr.nodeId()) : null;
        if (requireCap
                && expr.nodeId() > 0
                && !(expr instanceof TypedExpr.NoOp)
                && selfCap == null) {
            fail(
                    "Missing capability for "
                            + expr.getClass().getSimpleName()
                            + " #"
                            + expr.nodeId(),
                    expr.span());
        }
        switch (expr) {
            case TypedExpr.Literal ignored -> {}
            case TypedExpr.VarRef ignored -> {}
            case TypedExpr.ThisRef ignored -> {}
            case TypedExpr.SuperRef ignored -> {}
            case TypedExpr.RecurseRef ignored -> {}
            case TypedExpr.CoreTypeRef ignored -> {}
            case TypedExpr.NoOp ignored -> {}
            case TypedExpr.Lambda ignored -> {}
            case TypedExpr.TypeDeclExpr ignored -> {}
            case TypedExpr.OverloadLiteral ov -> {
                for (TypedExpr alt : ov.alternatives()) {
                    verifyExpr(alt, owner, inCtor, false);
                }
            }
            case TypedExpr.LocalDecl def ->
                    verifyLocalDecl(def, owner, inCtor, requireCap, "declaration " + def.name());
            case TypedExpr.Assign assign -> {
                verifyExpr(assign.rhs(), owner, inCtor, requireCap);
                Capability dstCap =
                        assign.binding() != null ? declaredBindingCaps.get(assign.binding()) : null;
                if (dstCap != null && selfCap != null) {
                    BindingInfo info = tree.bindingInfo(assign.binding());
                    Type srcType =
                            assign.compoundOp() != null ? assign.type() : assign.rhs().type();
                    Type dstType =
                            info != null && info.declaredType() != null
                                    ? info.declaredType()
                                    : assign.type();
                    TypedExpr srcExpr = assign.compoundOp() == null ? assign.rhs() : null;
                    verifyTransfer(
                            srcExpr,
                            selfCap,
                            dstCap,
                            srcType,
                            dstType,
                            "assignment to " + assign.name(),
                            assign.span());
                }
            }
            case TypedExpr.FieldWrite fw -> {
                verifyExpr(fw.receiver(), owner, inCtor, requireCap);
                verifyExpr(fw.rhs(), owner, inCtor, requireCap);
                Capability recvCap = nodeCaps.get(fw.receiver().nodeId());
                boolean staticRecv =
                        Type.withoutNull(fw.receiver().type()) instanceof Type.ClassValue;
                if (!staticRecv
                        && !(inCtor && fw.isThisReceiver())
                        && recvCap != null
                        && !recvCap.isMut()) {
                    fail(
                            "FieldWrite to ."
                                    + fw.fieldName()
                                    + " through non-mut receiver ("
                                    + recvCap.display()
                                    + ")",
                            fw.span());
                }
                Capability fieldCap = resolveFieldCapability(fw.receiver().type(), fw.fieldName());
                if (selfCap != null && fieldCap != null) {
                    Type srcType = fw.compoundOp() != null ? fw.type() : fw.rhs().type();
                    TypedExpr srcExpr = fw.compoundOp() == null ? fw.rhs() : null;
                    verifyTransfer(
                            srcExpr,
                            selfCap,
                            fieldCap,
                            srcType,
                            fw.type(),
                            "field write ." + fw.fieldName(),
                            fw.span());
                }
            }
            case TypedExpr.JavaFieldWrite jfw -> {
                verifyExpr(jfw.receiver(), owner, inCtor, !jfw.isStatic() && requireCap);
                verifyExpr(jfw.rhs(), owner, inCtor, requireCap);
            }
            case TypedExpr.IndexWrite iw -> {
                verifyExpr(iw.receiver(), owner, inCtor, requireCap);
                for (TypedExpr idx : iw.indices()) {
                    verifyExpr(idx, owner, inCtor, requireCap);
                }
                verifyExpr(iw.rhs(), owner, inCtor, requireCap);
                Capability recvCap = nodeCaps.get(iw.receiver().nodeId());
                if (recvCap != null && !recvCap.isMut()) {
                    fail(
                            "IndexWrite .at() through non-mut receiver (" + recvCap.display() + ")",
                            iw.span());
                }
            }
            case TypedExpr.FieldRead fr -> {
                boolean staticRecv = fr.isStatic() || isStaticNamespaceReceiver(fr.receiver());
                verifyExpr(fr.receiver(), owner, inCtor, !staticRecv && requireCap);
                if (!staticRecv && selfCap != null && !isImmOrNullOrNothing(fr.type())) {
                    Capability recvCap = nodeCaps.get(fr.receiver().nodeId());
                    if (recvCap != null) {
                        if (recvCap.isConst() && selfCap.isMut()) {
                            fail(
                                    "FieldRead ."
                                            + fr.fieldName()
                                            + " through "
                                            + recvCap.display()
                                            + " receiver produced "
                                            + selfCap.display(),
                                    fr.span());
                        }
                        if (recvCap.guaranteesDeepImmutability()
                                && !selfCap.guaranteesDeepImmutability()) {
                            fail(
                                    "FieldRead ."
                                            + fr.fieldName()
                                            + " through deeply immutable "
                                            + recvCap.display()
                                            + " receiver produced non-frozen "
                                            + selfCap.display(),
                                    fr.span());
                        }
                    }
                }
            }
            case TypedExpr.JavaFieldRead jfr -> {
                boolean staticRecv = jfr.isStatic() || isStaticNamespaceReceiver(jfr.receiver());
                verifyExpr(jfr.receiver(), owner, inCtor, !staticRecv && requireCap);
            }
            case TypedExpr.BabbleEnumConstRef er -> {
                if (er.receiver() != null) {
                    boolean staticRecv = isStaticNamespaceReceiver(er.receiver());
                    verifyExpr(er.receiver(), owner, inCtor, !staticRecv && requireCap);
                }
            }
            case TypedExpr.BoundMethod bm -> {
                boolean staticRecv = bm.isStatic() || isStaticNamespaceReceiver(bm.receiver());
                verifyExpr(bm.receiver(), owner, inCtor, !staticRecv && requireCap);
            }
            case TypedExpr.Block b -> {
                for (TypedExpr s : b.statements()) {
                    verifyExpr(s, owner, inCtor, requireCap);
                }
            }
            case TypedExpr.If i -> {
                verifyExpr(i.condition(), owner, inCtor, requireCap);
                verifyExpr(i.thenBranch(), owner, inCtor, requireCap);
                verifyExpr(i.elseBranch(), owner, inCtor, requireCap);
            }
            case TypedExpr.NullCoalesce nc -> {
                verifyExpr(nc.left(), owner, inCtor, requireCap);
                verifyExpr(nc.right(), owner, inCtor, requireCap);
            }
            case TypedExpr.While w -> {
                verifyExpr(w.condition(), owner, inCtor, requireCap);
                enclosingLoops.put(w.loopId(), w);
                try {
                    verifyExpr(w.body(), owner, inCtor, requireCap);
                } finally {
                    enclosingLoops.remove(w.loopId());
                }
            }
            case TypedExpr.For f -> {
                verifyExpr(f.iterable(), owner, inCtor, requireCap);
                enclosingLoops.put(f.loopId(), f);
                try {
                    verifyExpr(f.body(), owner, inCtor, requireCap);
                } finally {
                    enclosingLoops.remove(f.loopId());
                }
            }
            case TypedExpr.Break brk -> {
                verifyExpr(brk.value(), owner, inCtor, requireCap);
                TypedExpr loop = brk.value() != null ? enclosingLoops.get(brk.targetLoop()) : null;
                if (loop != null
                        && !isImmOrNullOrNothing(brk.value().type())
                        && !isImmOrNullOrNothing(loop.type())) {
                    Capability loopCap = nodeCaps.get(loop.nodeId());
                    Capability valCap = nodeCaps.get(brk.value().nodeId());
                    if (loopCap != null && valCap != null) {
                        Capability effectiveValCap =
                                EffectEscapeRules.adaptSamBranchCap(
                                        valCap, brk.value().type(), loop.type());
                        if (Capability.implicitTransfer(effectiveValCap, loopCap) == null) {
                            fail(
                                    "Loop capability "
                                            + loopCap.display()
                                            + " does not dominate break value capability "
                                            + effectiveValCap.display(),
                                    brk.span());
                        }
                    }
                }
            }
            case TypedExpr.Continue ignored -> {}
            case TypedExpr.Return ret -> {
                verifyExpr(ret.value(), owner, inCtor, requireCap);
                if (ret.value() != null
                        && owner != null
                        && owner.declaredReturnCapability() != null
                        && !owner.declaredEffects().axiom()) {
                    verifyTransfer(
                            ret.value(),
                            nodeCaps.get(ret.value().nodeId()),
                            owner.declaredReturnCapability(),
                            ret.value().type(),
                            owner.declaredReturnType(),
                            "return of " + callableLabel(owner),
                            ret.span());
                }
            }
            case TypedExpr.Forever f -> verifyExpr(f.body(), owner, inCtor, requireCap);
            case TypedExpr.Literally l -> verifyExpr(l.body(), owner, inCtor, requireCap);
            case TypedExpr.Throw th -> verifyExpr(th.value(), owner, inCtor, requireCap);
            case TypedExpr.Try t -> {
                verifyExpr(t.tryBody(), owner, inCtor, requireCap);
                boolean onlyMutableLocalThrows = tryBodyThrowsOnlyMutableLocal(t.tryBody());
                for (TypedExpr.TypedCatch cc : t.catches()) {
                    verifyExpr(cc.body(), owner, inCtor, requireCap);
                    if (cc.binding() != null && !onlyMutableLocalThrows) {
                        BindingInfo info = tree.bindingInfo(cc.binding());
                        Type boundType = info != null ? info.type() : cc.targetType();
                        if (!isImmOrNullOrNothing(boundType)) {
                            verifyBindingNotMutatedAsCap(
                                    cc.body(),
                                    cc.binding(),
                                    "catch binding " + cc.varName(),
                                    cc.span());
                        }
                    }
                }
                verifyExpr(t.finallyBody(), owner, inCtor, requireCap);
            }
            case TypedExpr.Parallel p -> {
                for (TypedExpr.ParallelBranch b : p.branches()) {
                    verifyExpr(b.value(), owner, inCtor, requireCap);
                    if (b.declaredCap() != null && b.target() != null) {
                        Capability srcCap = nodeCaps.get(b.value().nodeId());
                        Type dstType =
                                b.declaredType() != null ? b.declaredType() : b.value().type();
                        if (srcCap != null
                                && !isDeeplyImmutable.test(dstType)
                                && Capability.implicitTransfer(srcCap, b.declaredCap()) == null) {
                            fail(
                                    "Parallel branch "
                                            + b.target().name()
                                            + ": invalid transfer from "
                                            + srcCap.display()
                                            + " to "
                                            + b.declaredCap().display(),
                                    b.value().span());
                        }
                    }
                }
                verifyExpr(p.joinBlock(), owner, inCtor, requireCap);
            }
            case TypedExpr.Match m -> {
                verifyExpr(m.scrutinee(), owner, inCtor, requireCap);
                Capability scrutCap = nodeCaps.get(m.scrutinee().nodeId());
                for (TypedExpr.TypedMatchArm arm : m.arms()) {
                    verifyPatternExprs(arm.pattern(), owner, inCtor, requireCap);
                    verifyExpr(arm.guard(), owner, inCtor, requireCap);
                    verifyExpr(arm.body(), owner, inCtor, requireCap);
                    if (scrutCap != null && scrutCap.isConst()) {
                        verifyConstSeqRestBindings(
                                arm.pattern(), scrutCap, arm.guard(), arm.body());
                    }
                }
                if (m.elseArm() != null) {
                    verifyExpr(m.elseArm().body(), owner, inCtor, requireCap);
                }
            }
            case TypedExpr.In in -> {
                verifyExpr(in.left(), owner, inCtor, requireCap);
                verifyExpr(in.right(), owner, inCtor, requireCap);
            }
            case TypedExpr.CallBabble cb -> {
                if (cb.targetCallableId() <= 0 && !cb.isDelegatingThis()) {
                    verifyExpr(cb.calleeExpr(), owner, inCtor, requireCap);
                }
                verifyCallArgs(cb.args(), owner, inCtor, requireCap);
            }
            case TypedExpr.CallMethod cm -> {
                boolean staticRecv = cm.isStatic() || isStaticNamespaceReceiver(cm.receiver());
                verifyExpr(cm.receiver(), owner, inCtor, !staticRecv && requireCap);
                verifyCallArgs(cm.args(), owner, inCtor, requireCap);
            }
            case TypedExpr.CallJava cj -> {
                boolean evalRecv =
                        cj.hasReceiverSelector()
                                && (cj.member() == null || !cj.member().isStatic())
                                && !isStaticNamespaceReceiver(cj.receiver());
                verifyExpr(cj.receiver(), owner, inCtor, evalRecv && requireCap);
                verifyCallArgs(cj.args(), owner, inCtor, requireCap);
            }
            case TypedExpr.CallCollection cc -> {
                verifyExpr(cc.receiver(), owner, inCtor, requireCap);
                verifyCallArgs(cc.args(), owner, inCtor, requireCap);
            }
            case TypedExpr.CallSuper cs -> verifyCallArgs(cs.args(), owner, inCtor, requireCap);
            case TypedExpr.InvokeValue iv -> {
                boolean skipCalleeCap =
                        isStaticNamespaceReceiver(iv.calleeExpr())
                                || isSelectorExpr(iv.calleeExpr());
                verifyExpr(iv.calleeExpr(), owner, inCtor, !skipCalleeCap && requireCap);
                verifyCallArgs(iv.args(), owner, inCtor, requireCap);
            }
            case TypedExpr.NewBabble nb -> {
                if (nb.typeDeclId() <= 0) {
                    verifyExpr(nb.classExpr(), owner, inCtor, false);
                }
                verifyCallArgs(nb.args(), owner, inCtor, requireCap);
            }
            case TypedExpr.ArrayNew an -> verifyCallArgs(an.args(), owner, inCtor, requireCap);
            case TypedExpr.CollectionNew cn -> verifyCallArgs(cn.args(), owner, inCtor, requireCap);
            case TypedExpr.TensorOp to -> {
                if (to.receiver() != null) {
                    verifyExpr(to.receiver(), owner, inCtor, requireCap);
                }
                verifyCallArgs(to.args(), owner, inCtor, requireCap);
            }
            case TypedExpr.SeqOp so -> {
                if (so.receiver() != null) {
                    verifyExpr(so.receiver(), owner, inCtor, requireCap);
                    if (so.plan() != null
                            && (so.plan().mutatesReceiver() || so.plan().requiresMutReceiver())) {
                        Capability recvCap = nodeCaps.get(so.receiver().nodeId());
                        if (recvCap != null && !recvCap.isMut()) {
                            fail(
                                    "SeqOp "
                                            + so.plan().kind()
                                            + " through non-mut receiver ("
                                            + recvCap.display()
                                            + ")",
                                    so.span());
                        }
                    }
                }
                verifyCallArgs(so.args(), owner, inCtor, requireCap);
                if (so.plan() != null
                        && so.plan().kind()
                                == org.babblelang.analysis.model.SeqCallPlan.OpKind.OP_COPY_TO
                        && !so.args().isEmpty()) {
                    Capability dstCap = nodeCaps.get(so.args().get(0).expr().nodeId());
                    if (dstCap != null && !dstCap.isMut()) {
                        fail(
                                "SeqOp OP_COPY_TO destination is non-mut ("
                                        + dstCap.display()
                                        + ")",
                                so.span());
                    }
                }
            }
            case TypedExpr.FlagSetOp fs -> {
                if (fs.receiver() != null) {
                    verifyExpr(fs.receiver(), owner, inCtor, requireCap);
                }
                verifyCallArgs(fs.args(), owner, inCtor, requireCap);
            }
            case TypedExpr.UnaryOp u -> verifyExpr(u.operand(), owner, inCtor, requireCap);
            case TypedExpr.BinaryOp b -> {
                verifyExpr(b.left(), owner, inCtor, requireCap);
                verifyExpr(b.right(), owner, inCtor, requireCap);
            }
            case TypedExpr.BooleanOp b -> {
                verifyExpr(b.left(), owner, inCtor, requireCap);
                verifyExpr(b.right(), owner, inCtor, requireCap);
            }
            case TypedExpr.RangeExpr r -> {
                verifyExpr(r.start(), owner, inCtor, requireCap);
                verifyExpr(r.end(), owner, inCtor, requireCap);
            }
            case TypedExpr.TypeApplyExpr ta -> verifyExpr(ta.target(), owner, inCtor, requireCap);
            case TypedExpr.Widen w -> verifyExpr(w.expr(), owner, inCtor, requireCap);
            case TypedExpr.NonNullAssert nn -> verifyExpr(nn.expr(), owner, inCtor, requireCap);
            case TypedExpr.TypeTest tt -> verifyExpr(tt.expr(), owner, inCtor, requireCap);
            case TypedExpr.TypeCast tc -> verifyExpr(tc.expr(), owner, inCtor, requireCap);
        }
    }

    private void verifyLocalDecl(
            TypedExpr.LocalDecl def,
            TypedCallable owner,
            boolean inCtor,
            boolean requireCap,
            String desc) {
        if (def.declaredType() != null
                && def.declaredCapability() != null
                && def.declaredCapability() != Capability.CONST_BORROWED) {
            verifyNoBorrowedOrUniqueStoredArgs(def.declaredType(), desc, def.span());
        }
        if (def.init() != null) {
            verifyExpr(def.init(), owner, inCtor, requireCap);
            if (def.declaredCapability() != null) {
                verifyTransfer(
                        def.init(),
                        nodeCaps.get(def.init().nodeId()),
                        def.declaredCapability(),
                        def.init().type(),
                        def.declaredType() != null ? def.declaredType() : def.type(),
                        desc,
                        def.span());
            }
        }
    }

    private void verifyCallArgs(
            List<TypedExpr.CallArg> args, TypedCallable owner, boolean inCtor, boolean requireCap) {
        for (TypedExpr.CallArg arg : args) {
            verifyExpr(arg.expr(), owner, inCtor, requireCap);
        }
    }

    private void verifyPatternExprs(
            TypedPattern pat, TypedCallable owner, boolean inCtor, boolean requireCap) {
        if (pat == null) {
            return;
        }
        switch (pat) {
            case TypedPattern.Bind b -> verifyPatternExprs(b.nested(), owner, inCtor, requireCap);
            case TypedPattern.Value v -> verifyExpr(v.expr(), owner, inCtor, requireCap);
            case TypedPattern.Range r -> {
                verifyExpr(r.low(), owner, inCtor, requireCap);
                verifyExpr(r.high(), owner, inCtor, requireCap);
                verifyExpr(r.step(), owner, inCtor, requireCap);
            }
            case TypedPattern.Relational rel -> verifyExpr(rel.rhs(), owner, inCtor, requireCap);
            case TypedPattern.InCollection ic ->
                    verifyExpr(ic.container(), owner, inCtor, requireCap);
            case TypedPattern.TypeTest tt ->
                    verifyPatternExprs(tt.nested(), owner, inCtor, requireCap);
            case TypedPattern.RecordDestructure rd -> {
                for (TypedPattern.FieldSubPattern f : rd.fields()) {
                    verifyPatternExprs(f.pattern(), owner, inCtor, requireCap);
                }
            }
            case TypedPattern.SeqDestructure sd -> {
                for (TypedPattern p : sd.prefix()) {
                    verifyPatternExprs(p, owner, inCtor, requireCap);
                }
            }
            case TypedPattern.Or or -> {
                for (TypedPattern alt : or.alternatives()) {
                    verifyPatternExprs(alt, owner, inCtor, requireCap);
                }
            }
        }
    }

    private boolean tryBodyThrowsOnlyMutableLocal(TypedExpr root) {
        int[] counts = new int[2]; // [0] = mutable throws, [1] = non-mutable throws
        collectLocalThrows(root, counts);
        return counts[0] > 0 && counts[1] == 0;
    }

    private void collectLocalThrows(TypedExpr expr, int[] counts) {
        if (expr == null
                || expr instanceof TypedExpr.Lambda
                || expr instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        if (expr instanceof TypedExpr.Throw th) {
            Capability cap = th.value() != null ? nodeCaps.get(th.value().nodeId()) : null;
            if (cap != null && cap.isMut()) {
                counts[0]++;
            } else {
                counts[1]++;
            }
        }
        TypedTreeWalk.forEachChild(expr, child -> collectLocalThrows(child, counts));
    }

    private boolean restContainerHasConstOnlyElements(BindingId restBinding) {
        BindingInfo info = tree.bindingInfo(restBinding);
        if (info == null || info.type() == null) {
            return false;
        }
        Capability elemCap =
                switch (Type.withoutNull(info.type())) {
                    case Type.Array arr -> arr.elementCapability();
                    case Type.Slice sl -> sl.elementCapability();
                    case Type.CoreCollection cc ->
                            cc.typeArgCapabilities().isEmpty()
                                    ? null
                                    : cc.typeArgCapabilities().get(0);
                    case JavaInstanceType ji ->
                            ji.typeArgCapabilities().isEmpty()
                                    ? null
                                    : ji.typeArgCapabilities().get(0);
                    default -> null;
                };
        return elemCap != null && elemCap.isConst();
    }

    private void verifyConstSeqRestBindings(
            TypedPattern pat, Capability scrutCap, TypedExpr guard, TypedExpr body) {
        if (pat == null) {
            return;
        }
        switch (pat) {
            case TypedPattern.SeqDestructure sd -> {
                if (sd.restBinding() != null
                        && !isImmOrNullOrNothing(sd.elementType())
                        && !(scrutCap.guaranteesDeepImmutability()
                                && restContainerHasConstOnlyElements(sd.restBinding()))) {
                    String desc = "const sequence ...rest binding " + sd.restBinding().name();
                    verifyBindingNotMutatedAsCap(guard, sd.restBinding(), desc, sd.span());
                    verifyBindingNotMutatedAsCap(body, sd.restBinding(), desc, sd.span());
                }
            }
            case TypedPattern.Bind b ->
                    verifyConstSeqRestBindings(b.nested(), scrutCap, guard, body);
            case TypedPattern.TypeTest tt ->
                    verifyConstSeqRestBindings(tt.nested(), scrutCap, guard, body);
            case TypedPattern.Or or -> {
                for (TypedPattern alt : or.alternatives()) {
                    verifyConstSeqRestBindings(alt, scrutCap, guard, body);
                }
            }
            default -> {}
        }
    }

    private void verifyBindingNotMutatedAsCap(
            TypedExpr root, BindingId target, String desc, SourceSpan fallbackSpan) {
        if (root == null
                || root instanceof TypedExpr.Lambda
                || root instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        if (root instanceof TypedExpr.VarRef vr && target.equals(vr.binding())) {
            Capability cap = nodeCaps.get(vr.nodeId());
            if (cap != null && cap.isMut()) {
                fail(
                        desc + " resolved to mutable capability " + cap.display(),
                        vr.span().hasLocation() ? vr.span() : fallbackSpan);
            }
        }
        TypedTreeWalk.forEachChild(
                root, child -> verifyBindingNotMutatedAsCap(child, target, desc, fallbackSpan));
    }

    // ---------------------------------------------------------------- 5. Transfer & field helpers

    private void verifyTransfer(
            TypedExpr srcExpr,
            Capability srcCap,
            Capability dstCap,
            Type srcType,
            Type dstType,
            String targetDesc,
            SourceSpan span) {
        if (srcCap == null
                || dstCap == null
                || srcType == null
                || dstType == null
                || srcType == Type.ERROR
                || dstType == Type.ERROR
                || srcType == Type.NOTHING
                || srcType == Type.NULL) {
            return;
        }
        OpenCollectionCapRules.MissingMutConversion roConv =
                OpenCollectionCapRules.checkMutTransfer(srcType, dstCap, dstType);
        if (roConv != null) {
            fail(roConv.formatConversionError() + " at " + targetDesc, span);
        }
        if (isImmOrNullOrNothing(srcType) || isImmOrNullOrNothing(dstType)) {
            return;
        }
        Capability effectiveSrc = srcCap;
        boolean named = isNamedBindingExpr(srcExpr);
        if (EffectEscapeRules.isImplicitSamAdaptation(srcType, dstType)) {
            effectiveSrc = srcCap.isBorrowed() ? Capability.MUT_BORROWED : Capability.MUT_UNIQUE;
            named = false;
        }
        Capability.TransferKind kind =
                named
                        ? Capability.implicitTransfer(effectiveSrc, dstCap)
                        : Capability.transfer(effectiveSrc, dstCap);
        if (kind == null) {
            fail(
                    "Invalid capability transfer "
                            + effectiveSrc.display()
                            + " -> "
                            + dstCap.display()
                            + " at "
                            + targetDesc,
                    span);
        }
    }

    private static boolean isNamedBindingExpr(TypedExpr expr) {
        if (expr instanceof TypedExpr.VarRef vr) {
            return vr.binding() != null
                    && (vr.refKind() == TypedExpr.VarRefKind.LOCAL
                            || vr.refKind() == TypedExpr.VarRefKind.PARAM
                            || vr.refKind() == TypedExpr.VarRefKind.GLOBAL);
        }
        return false;
    }

    private Capability resolveFieldCapability(Type receiverType, String fieldName) {
        Type base = Type.withoutNull(receiverType);
        if (base instanceof InstanceType inst) {
            TypeDescriptor.Member member = inst.descriptor().findMember(fieldName);
            if (member == null || member.hasFunction) {
                return null;
            }
            if ((member.capability == null || !member.capability.isUnique())
                    && !inst.typeArgCapabilities().isEmpty()
                    && memberTypeLookup != null) {
                Type raw = Type.withoutNull(memberTypeLookup.apply(inst.descriptor(), member));
                if (raw instanceof TypeVar tv) {
                    int idx = inst.descriptor().typeParameters.indexOf(tv.name());
                    if (idx >= 0 && idx < inst.typeArgCapabilities().size()) {
                        return inst.typeArgCapabilities().get(idx);
                    }
                }
            }
            return member.capability;
        }
        return null;
    }

    private static boolean isStaticNamespaceReceiver(TypedExpr expr) {
        if (expr == null) {
            return false;
        }
        Type t = Type.withoutNull(expr.type());
        return t instanceof Type.JavaPackage
                || t instanceof Type.JavaClassValue
                || t instanceof Type.ClassValue
                || t instanceof Type.Module
                || t instanceof Type.CoreCollection
                || t instanceof Type.CoreFlagSet
                || t instanceof Type.ArrayOfFactory;
    }

    private static boolean isSelectorExpr(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur instanceof TypedExpr.TypeApplyExpr ta) {
            cur = ta.target();
        }
        return cur instanceof TypedExpr.FieldRead
                || cur instanceof TypedExpr.JavaFieldRead
                || cur instanceof TypedExpr.BoundMethod;
    }

    private boolean isImmOrNullOrNothing(Type type) {
        return type == null
                || type == Type.ERROR
                || type == Type.NOTHING
                || type == Type.NULL
                || isDeeplyImmutable.test(type);
    }

    private static String callableLabel(TypedCallable c) {
        return c.displayName() != null ? c.displayName() : "#" + c.id();
    }

    private static void fail(String message, SourceSpan span) {
        String loc = span != null && span.hasLocation() ? " at line " + span.line() : "";
        throw new IllegalStateException("CapabilityVerifier: " + message + loc);
    }
}
