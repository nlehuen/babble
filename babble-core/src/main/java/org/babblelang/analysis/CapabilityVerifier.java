package org.babblelang.analysis;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.LoopId;
import org.babblelang.analysis.typed.SourceSpan;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.ClassShape;

/**
 * Independent, fail-closed post-analysis verifier for Babble's 2×3 reference capability invariants
 * ({@code BIP053}, {@code BIP046}).
 *
 * <p>Runs automatically whenever {@code babble.verify=true} and analysis accepted the program with
 * zero diagnostics. Unlike {@link CoreEffectAnalyzer}, this checker performs no inference, alias
 * solving, or fixpoint iteration: it walks the final {@link TypedProgramTree} and cross-checks
 * {@link EffectChecker#nodeCapabilities} against ground-truth declared capabilities from the tree:
 *
 * <ol>
 *   <li>Every evaluated {@link TypedExpr} has a non-null capability and every function signature
 *       carries a non-null {@link Type.Function#returnCapability()}.
 *   <li>No {@code borrowed} or {@code unique} capability appears at any depth inside stored type
 *       positions (fields, static fields, and non-{@code const borrowed} locals, parameters, or
 *       returns, including inside {@link Type.Union} / {@link Type.Intersection} wrappers).
 *   <li>Every capability sink ({@link TypedExpr.LocalDecl}, {@link TypedExpr.Assign} including
 *       outer {@code var}s and compound assignments, {@link TypedExpr.FieldWrite}, {@link
 *       TypedExpr.Return} / function body tail, {@link TypedExpr.While}/{@link TypedExpr.For}
 *       {@link TypedExpr.Break}, {@link TypedExpr.FieldRead}, {@link TypedExpr.Try} {@code catch}
 *       bindings, and {@link TypedExpr.Match} {@code ...rest} bindings) satisfies the formal
 *       transfer, join, and viewpoint-adaptation laws of {@link Capability}.
 * </ol>
 */
final class CapabilityVerifier {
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

    static void verify(EffectChecker ec, TypedProgramTree tree) {
        Objects.requireNonNull(ec, "ec");
        Objects.requireNonNull(tree, "tree");
        verify(ec.javaResolver::isDeeplyImmutable, ec.host::memberType, ec.nodeCapabilities, tree);
    }

    static void verify(
            Predicate<Type> isDeeplyImmutable,
            Map<Integer, Capability> nodeCaps,
            TypedProgramTree tree) {
        verify(isDeeplyImmutable, null, nodeCaps, tree);
    }

    static void verify(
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
            for (TypedFieldDecl f : td.fields()) {
                if (f.binding() != null && !f.isMethod() && !f.isOverload()) {
                    declaredBindingCaps.put(f.binding(), f.capability());
                }
            }
            for (TypedFieldDecl f : td.staticFields()) {
                if (f.binding() != null && !f.isMethod() && !f.isOverload()) {
                    declaredBindingCaps.put(f.binding(), f.capability());
                }
            }
        }
        for (TypedCallable c : tree.callables()) {
            for (TypedParam p : c.params()) {
                if (p.binding() != null && p.capability() != null) {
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
            for (TypedFieldDecl f : td.fields()) {
                if (!f.isMethod() && !f.isOverload()) {
                    verifyStoredField(td.name(), f);
                }
            }
            for (TypedFieldDecl f : td.staticFields()) {
                if (!f.isMethod() && !f.isOverload()) {
                    verifyStoredField(td.name() + " static", f);
                }
            }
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
                                + " has null Type.Function.returnCapability()",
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
            if (c.isFunction()
                    && c.declaredReturnType() != null
                    && c.declaredReturnCapability() != null
                    && c.declaredReturnCapability() != Capability.CONST_BORROWED) {
                verifyNoBorrowedOrUniqueStoredArgs(
                        c.declaredReturnType(), "return type of " + callableLabel(c), c.span());
            }
        }
    }

    private void verifyStoredField(String ownerLabel, TypedFieldDecl f) {
        Capability cap = f.capability();
        if (cap.isBorrowed() || cap.isUnique()) {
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

    private void verifyNoBorrowedOrUniqueStoredArgs(Type type, String context, SourceSpan span) {
        if (type == null || type == Type.ERROR) {
            return;
        }
        switch (type) {
            case Type.Array a -> {
                Capability c = a.elementCapability();
                if (c.isBorrowed() || c.isUnique()) {
                    fail(
                            "Stored type "
                                    + type
                                    + " in "
                                    + context
                                    + " has illegal element capability "
                                    + c.display(),
                            span);
                }
                verifyNoBorrowedOrUniqueStoredArgs(a.element(), context, span);
            }
            case Type.Instance inst -> {
                List<Capability> caps = inst.typeArgCapabilities();
                for (int i = 0; i < caps.size(); i++) {
                    Capability c = caps.get(i);
                    if (c.isBorrowed() || c.isUnique()) {
                        fail(
                                "Stored type "
                                        + type
                                        + " in "
                                        + context
                                        + " has illegal type-argument capability "
                                        + c.display(),
                                span);
                    }
                }
                for (Type arg : inst.typeArguments()) {
                    verifyNoBorrowedOrUniqueStoredArgs(arg, context, span);
                }
            }
            case Type.JavaInstance ji -> {
                List<Capability> caps = ji.typeArgCapabilities();
                for (int i = 0; i < caps.size(); i++) {
                    Capability c = caps.get(i);
                    if (c.isBorrowed() || c.isUnique()) {
                        fail(
                                "Stored type "
                                        + type
                                        + " in "
                                        + context
                                        + " has illegal type-argument capability "
                                        + c.display(),
                                span);
                    }
                }
                for (Type arg : ji.typeArguments()) {
                    verifyNoBorrowedOrUniqueStoredArgs(arg, context, span);
                }
            }
            case Type.Union u -> {
                for (Type m : u.members()) {
                    verifyNoBorrowedOrUniqueStoredArgs(m, context, span);
                }
            }
            case Type.Intersection inter -> {
                for (Type m : inter.members()) {
                    verifyNoBorrowedOrUniqueStoredArgs(m, context, span);
                }
            }
            case Type.TypeAlias ta ->
                    verifyNoBorrowedOrUniqueStoredArgs(ta.aliased(), context, span);
            case Type.Simple ignored -> {}
            case Type.TypeVar ignored -> {}
            case Type.Function ignored -> {}
            case Type.Overloaded ignored -> {}
            case Type.ClassValue ignored -> {}
            case Type.CoreCollection ignored -> {}
            case Type.ArrayOfFactory ignored -> {}
            case Type.Module ignored -> {}
            case Type.JavaPackage ignored -> {}
            case Type.JavaClassValue ignored -> {}
            case Type.JavaMethod ignored -> {}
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
            if (!c.inFile()) {
                continue;
            }
            if (c.kind() == TypedCallable.CallableKind.OBJECT_INIT) {
                continue;
            }
            if (c.isInterfaceMember() && c.body() == null) {
                continue;
            }
            boolean inCtor = c.isConstructor();
            for (TypedParam p : c.params()) {
                if (p.defaultValue() != null) {
                    verifyExpr(p.defaultValue(), c, inCtor, true);
                }
            }
            if (c.body() != null) {
                verifyExpr(c.body(), c, inCtor, true);
                if (c.isFunction()
                        && c.declaredReturnCapability() != null
                        && !c.declaredEffects().axiom()
                        && !InitEffectAnalyzer.endsWithReturn(c.body())) {
                    Capability bodyCap = nodeCaps.get(c.body().nodeId());
                    if (bodyCap != null) {
                        verifyTransfer(
                                c.body(),
                                bodyCap,
                                c.declaredReturnCapability(),
                                c.body().type(),
                                c.declaredReturnType(),
                                "return of " + callableLabel(c),
                                c.body().span());
                    }
                }
            }
        }
    }

    private void verifyTypeDecls() {
        for (TypedTypeDecl td : tree.types()) {
            if (!td.inFile()) {
                continue;
            }
            if (td.kind() == ClassShape.Kind.CLASS
                    || td.kind() == ClassShape.Kind.VALUE_CLASS
                    || td.kind() == ClassShape.Kind.OBJECT) {
                for (TypedExpr stmt : td.bodyStatements()) {
                    verifyClassBodyStatement(td, stmt);
                }
            }
            if (td.hasStaticBlock()) {
                for (TypedExpr stmt : td.staticStatements()) {
                    verifyExpr(stmt, null, false, true);
                }
            }
        }
    }

    private void verifyClassBodyStatement(TypedTypeDecl td, TypedExpr stmt) {
        if (stmt == null) {
            return;
        }
        if (stmt instanceof TypedExpr.NoOp noOp && noOp.initCallableId() > 0) {
            TypedCallable objInit = tree.callable(noOp.initCallableId());
            if (objInit != null && objInit.body() != null) {
                verifyExpr(objInit.body(), objInit, true, true);
            }
            return;
        }
        if (stmt instanceof TypedExpr.LocalDecl def
                && (def.init() instanceof TypedExpr.Lambda
                        || def.init() instanceof TypedExpr.OverloadLiteral)) {
            return;
        }
        if (td.isObject() && stmt instanceof TypedExpr.LocalDecl def) {
            if (def.declaredType() != null
                    && def.declaredCapability() != null
                    && def.declaredCapability() != Capability.CONST_BORROWED) {
                verifyNoBorrowedOrUniqueStoredArgs(
                        def.declaredType(), "object field " + def.name(), def.span());
            }
            if (def.init() != null) {
                verifyExpr(def.init(), null, true, true);
                if (def.declaredCapability() != null) {
                    Capability initCap = nodeCaps.get(def.init().nodeId());
                    if (initCap != null) {
                        verifyTransfer(
                                def.init(),
                                initCap,
                                def.declaredCapability(),
                                def.init().type(),
                                def.declaredType() != null ? def.declaredType() : def.type(),
                                "object field " + def.name(),
                                def.span());
                    }
                }
            }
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
        if (requireCap && expr.nodeId() > 0 && !(expr instanceof TypedExpr.NoOp)) {
            if (selfCap == null) {
                fail(
                        "Missing capability for "
                                + expr.getClass().getSimpleName()
                                + " #"
                                + expr.nodeId(),
                        expr.span());
            }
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
            case TypedExpr.LocalDecl def -> {
                if (def.declaredType() != null
                        && def.declaredCapability() != null
                        && def.declaredCapability() != Capability.CONST_BORROWED) {
                    verifyNoBorrowedOrUniqueStoredArgs(
                            def.declaredType(), "declaration " + def.name(), def.span());
                }
                if (def.init() != null) {
                    verifyExpr(def.init(), owner, inCtor, requireCap);
                    if (def.declaredCapability() != null) {
                        Capability initCap = nodeCaps.get(def.init().nodeId());
                        if (initCap != null) {
                            verifyTransfer(
                                    def.init(),
                                    initCap,
                                    def.declaredCapability(),
                                    def.init().type(),
                                    def.declaredType() != null ? def.declaredType() : def.type(),
                                    "declaration " + def.name(),
                                    def.span());
                        }
                    }
                }
            }
            case TypedExpr.Assign assign -> {
                verifyExpr(assign.rhs(), owner, inCtor, requireCap);
                if (assign.binding() != null && selfCap != null) {
                    Capability dstCap = declaredBindingCaps.get(assign.binding());
                    if (dstCap != null) {
                        BindingInfo info = tree.bindingInfo(assign.binding());
                        Type srcType =
                                assign.compoundOp() != null
                                        ? assign.type()
                                        : (assign.rhs() != null
                                                ? assign.rhs().type()
                                                : assign.type());
                        Type dstType =
                                info != null && info.declaredType() != null
                                        ? info.declaredType()
                                        : (info != null ? info.type() : assign.type());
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
            }
            case TypedExpr.FieldWrite fw -> {
                verifyExpr(fw.receiver(), owner, inCtor, requireCap);
                verifyExpr(fw.rhs(), owner, inCtor, requireCap);
                Capability recvCap =
                        fw.receiver() != null ? nodeCaps.get(fw.receiver().nodeId()) : null;
                boolean staticRecv =
                        fw.receiver() != null
                                && Type.withoutNull(fw.receiver().type())
                                        instanceof Type.ClassValue;
                if (!staticRecv && !(inCtor && fw.isThisReceiver())) {
                    if (recvCap != null && !recvCap.isMut()) {
                        fail(
                                "FieldWrite to ."
                                        + fw.fieldName()
                                        + " through non-mut receiver ("
                                        + recvCap.display()
                                        + ")",
                                fw.span());
                    }
                }
                if (selfCap != null && fw.receiver() != null) {
                    Capability fieldCap =
                            resolveFieldCapability(fw.receiver().type(), fw.fieldName());
                    if (fieldCap != null) {
                        Type srcType =
                                fw.compoundOp() != null
                                        ? fw.type()
                                        : (fw.rhs() != null ? fw.rhs().type() : fw.type());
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
            }
            case TypedExpr.JavaFieldWrite jfw -> {
                verifyExpr(jfw.receiver(), owner, inCtor, !jfw.isStatic() && requireCap);
                verifyExpr(jfw.rhs(), owner, inCtor, requireCap);
            }
            case TypedExpr.FieldRead fr -> {
                boolean staticRecv = fr.isStatic() || isStaticNamespaceReceiver(fr.receiver());
                verifyExpr(fr.receiver(), owner, inCtor, !staticRecv && requireCap);
                if (!staticRecv && fr.receiver() != null && selfCap != null) {
                    Capability recvCap = nodeCaps.get(fr.receiver().nodeId());
                    if (recvCap != null && !isImmOrNullOrNothing(fr.type())) {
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
            case TypedExpr.While w -> {
                verifyExpr(w.condition(), owner, inCtor, requireCap);
                TypedExpr prev = w.loopId() != null ? enclosingLoops.put(w.loopId(), w) : null;
                try {
                    verifyExpr(w.body(), owner, inCtor, requireCap);
                } finally {
                    restoreLoop(w.loopId(), prev);
                }
            }
            case TypedExpr.For f -> {
                if (f.countedRange() != null) {
                    verifyExpr(f.countedRange().start(), owner, inCtor, requireCap);
                    verifyExpr(f.countedRange().end(), owner, inCtor, requireCap);
                    verifyExpr(f.countedRange().step(), owner, inCtor, requireCap);
                } else {
                    verifyExpr(f.iterable(), owner, inCtor, requireCap);
                }
                TypedExpr prev = f.loopId() != null ? enclosingLoops.put(f.loopId(), f) : null;
                try {
                    verifyExpr(f.body(), owner, inCtor, requireCap);
                } finally {
                    restoreLoop(f.loopId(), prev);
                }
            }
            case TypedExpr.Break brk -> {
                verifyExpr(brk.value(), owner, inCtor, requireCap);
                if (brk.value() != null && brk.targetLoop() != null) {
                    TypedExpr loop = enclosingLoops.get(brk.targetLoop());
                    if (loop != null) {
                        Capability loopCap = nodeCaps.get(loop.nodeId());
                        Capability valCap = nodeCaps.get(brk.value().nodeId());
                        if (loopCap != null
                                && valCap != null
                                && !isImmOrNullOrNothing(brk.value().type())
                                && !isImmOrNullOrNothing(loop.type())) {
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
            }
            case TypedExpr.Continue ignored -> {}
            case TypedExpr.Return ret -> {
                verifyExpr(ret.value(), owner, inCtor, requireCap);
                if (ret.value() != null
                        && owner != null
                        && owner.isFunction()
                        && owner.id() == ret.ownerCallableId()
                        && owner.declaredReturnCapability() != null
                        && !owner.declaredEffects().axiom()) {
                    Capability valCap = nodeCaps.get(ret.value().nodeId());
                    if (valCap != null) {
                        verifyTransfer(
                                ret.value(),
                                valCap,
                                owner.declaredReturnCapability(),
                                ret.value().type(),
                                owner.declaredReturnType(),
                                "return of " + callableLabel(owner),
                                ret.span());
                    }
                }
            }
            case TypedExpr.Forever f -> verifyExpr(f.body(), owner, inCtor, requireCap);
            case TypedExpr.Literally l -> verifyExpr(l.body(), owner, inCtor, requireCap);
            case TypedExpr.Throw th -> verifyExpr(th.value(), owner, inCtor, requireCap);
            case TypedExpr.Try t -> {
                verifyExpr(t.tryBody(), owner, inCtor, requireCap);
                for (TypedExpr.TypedCatch cc : t.catches()) {
                    verifyExpr(cc.body(), owner, inCtor, requireCap);
                    if (cc.binding() != null && cc.body() != null) {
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
            case TypedExpr.Match m -> {
                verifyExpr(m.scrutinee(), owner, inCtor, requireCap);
                Capability scrutCap =
                        m.scrutinee() != null ? nodeCaps.get(m.scrutinee().nodeId()) : null;
                for (TypedExpr.TypedMatchArm arm : m.arms()) {
                    verifyPatternExprs(arm.pattern(), owner, inCtor, requireCap);
                    verifyExpr(arm.guard(), owner, inCtor, requireCap);
                    verifyExpr(arm.body(), owner, inCtor, requireCap);
                    if (scrutCap != null && scrutCap.isConst()) {
                        verifyConstSeqRestBindings(arm.pattern(), arm.guard(), arm.body());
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
                if (cb.calleeExpr() != null
                        && cb.targetCallableId() <= 0
                        && !cb.isDelegatingThis()) {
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
                        cj.receiver() != null
                                && cj.hasReceiverSelector()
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
                Type calleeType = iv.calleeExpr() != null ? iv.calleeExpr().type() : null;
                boolean skipCalleeCap =
                        calleeType instanceof Type.CoreCollection
                                || calleeType instanceof Type.ArrayOfFactory
                                || isStaticNamespaceReceiver(iv.calleeExpr())
                                || isSelectorExpr(iv.calleeExpr());
                verifyExpr(iv.calleeExpr(), owner, inCtor, !skipCalleeCap && requireCap);
                verifyCallArgs(iv.args(), owner, inCtor, requireCap);
            }
            case TypedExpr.NewBabble nb -> {
                if (nb.classExpr() != null && nb.typeDeclId() <= 0) {
                    verifyExpr(nb.classExpr(), owner, inCtor, false);
                }
                verifyCallArgs(nb.args(), owner, inCtor, requireCap);
            }
            case TypedExpr.ArrayNew an -> verifyCallArgs(an.args(), owner, inCtor, requireCap);
            case TypedExpr.CollectionNew cn -> verifyCallArgs(cn.args(), owner, inCtor, requireCap);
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

    private void verifyConstSeqRestBindings(TypedPattern pat, TypedExpr guard, TypedExpr body) {
        if (pat == null) {
            return;
        }
        switch (pat) {
            case TypedPattern.SeqDestructure sd -> {
                if (sd.restBinding() != null && !isImmOrNullOrNothing(sd.elementType())) {
                    if (guard != null) {
                        verifyBindingNotMutatedAsCap(
                                guard,
                                sd.restBinding(),
                                "const sequence ...rest binding " + sd.restBinding().name(),
                                sd.span());
                    }
                    if (body != null) {
                        verifyBindingNotMutatedAsCap(
                                body,
                                sd.restBinding(),
                                "const sequence ...rest binding " + sd.restBinding().name(),
                                sd.span());
                    }
                }
            }
            case TypedPattern.Bind b -> verifyConstSeqRestBindings(b.nested(), guard, body);
            case TypedPattern.TypeTest tt -> verifyConstSeqRestBindings(tt.nested(), guard, body);
            case TypedPattern.Or or -> {
                for (TypedPattern alt : or.alternatives()) {
                    verifyConstSeqRestBindings(alt, guard, body);
                }
            }
            default -> {}
        }
    }

    private void verifyBindingNotMutatedAsCap(
            TypedExpr root, BindingId target, String desc, SourceSpan fallbackSpan) {
        if (root == null || target == null) {
            return;
        }
        if (root instanceof TypedExpr.Lambda || root instanceof TypedExpr.TypeDeclExpr) {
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
                || isImmOrNullOrNothing(srcType)
                || isImmOrNullOrNothing(dstType)) {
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
        if (expr == null) {
            return false;
        }
        if (expr instanceof TypedExpr.Literally lit) {
            return isNamedBindingExpr(lit.body());
        }
        if (expr instanceof TypedExpr.Widen w) {
            return isNamedBindingExpr(w.expr());
        }
        if (expr instanceof TypedExpr.VarRef vr) {
            return vr.binding() != null
                    && (vr.refKind() == TypedExpr.VarRefKind.LOCAL
                            || vr.refKind() == TypedExpr.VarRefKind.PARAM
                            || vr.refKind() == TypedExpr.VarRefKind.GLOBAL
                            || vr.refKind() == TypedExpr.VarRefKind.IMPLICIT);
        }
        return false;
    }

    private Capability resolveFieldCapability(Type receiverType, String fieldName) {
        if (receiverType == null || fieldName == null) {
            return null;
        }
        Type base = Type.withoutNull(receiverType);
        if (base instanceof Type.Instance inst) {
            TypeDescriptor.Member member = MemberTypes.findMember(inst.descriptor(), fieldName);
            if (member == null || member.hasFunction) {
                return null;
            }
            if (!inst.typeArgCapabilities().isEmpty() && memberTypeLookup != null) {
                Type raw = Type.withoutNull(memberTypeLookup.apply(inst.descriptor(), member));
                if (raw instanceof Type.TypeVar tv) {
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
        if (expr == null || expr.type() == null) {
            return false;
        }
        Type t = Type.withoutNull(expr.type());
        return t instanceof Type.JavaPackage
                || t instanceof Type.JavaClassValue
                || t instanceof Type.ClassValue
                || t instanceof Type.Module
                || t instanceof Type.CoreCollection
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

    private void restoreLoop(LoopId loopId, TypedExpr prev) {
        if (loopId == null) {
            return;
        }
        if (prev == null) {
            enclosingLoops.remove(loopId);
        } else {
            enclosingLoops.put(loopId, prev);
        }
    }

    private static String callableLabel(TypedCallable c) {
        if (c.displayName() != null && !c.displayName().isEmpty()) {
            return c.displayName();
        }
        if (c.memberName() != null && !c.memberName().isEmpty()) {
            return c.memberName();
        }
        return "#" + c.id();
    }

    private static void fail(String message, SourceSpan span) {
        String loc = span != null && span.hasLocation() ? " at line " + span.line() : "";
        throw new IllegalStateException("CapabilityVerifier: " + message + loc);
    }
}
