package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.DimRoot;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.parser.NumericLiterals;

/**
 * Resolves, canonicalizes, injects constraints for, and variance-widens path-dependent dimension
 * expressions ({@link DimExpr.Path}) rooted at immutable {@code def} bindings, parameters, {@code
 * this}, and module {@code def}s ({@code BIP079-D1}, {@code BIP079-D4}, {@code BIP015-I4}).
 */
final class PathDimResolver {
    private static final int MAX_ALIAS_DEPTH = 8;
    private static final int MAX_CONSTRAINT_DEPTH = 4;

    private final TypeChecker checker;

    /** Stable AST-free symbol identity per local/param/module declaration. */
    private final Map<AstNode, SymbolId> declSymbols = new IdentityHashMap<>();

    /** Local declarations referenced inside type-level dimension paths (for unused-var hygiene). */
    private final Set<AstNode> referencedDimDecls =
            Collections.newSetFromMap(new IdentityHashMap<>());

    /**
     * Stack of in-progress dependent function signatures mapping earlier immutable parameter names
     * to {@code (paramIndex, type, paramDecl)} so later parameter types and return types can refer
     * to them via {@link DimRoot.Param}.
     */
    record DepParamEntry(int index, String name, Type type, AstNode decl) {}

    private Deque<Map<String, DepParamEntry>> depFnParamStack = new ArrayDeque<>();

    /**
     * Stack of in-progress dependent record/class/interface headers mapping earlier immutable
     * header fields to their types so subsequent header fields and {@code where} clauses can
     * reference them as {@link DimRoot.This} paths.
     */
    record DepHeaderFrame(TypeDescriptor descriptor, Map<String, Type> fields) {}

    private final Deque<DepHeaderFrame> depHeaderStack = new ArrayDeque<>();

    /** Per-walk local path constraints (from `def HK: dim = H * K` and observed stable paths). */
    private final List<DimConstraint> activePathConstraints = new ArrayList<>();

    private final Set<DimExpr.Path> registeredPathRoots = new HashSet<>();

    PathDimResolver(TypeChecker checker) {
        this.checker = checker;
    }

    void resetForWalk() {
        activePathConstraints.clear();
        registeredPathRoots.clear();
        referencedDimDecls.clear();
        depFnParamStack.clear();
        depHeaderStack.clear();
    }

    Set<AstNode> referencedDimDecls() {
        return referencedDimDecls;
    }

    SymbolId symbolFor(AstNode decl, String name) {
        return declSymbols.computeIfAbsent(decl, d -> new SymbolId("dim$" + name + "@" + d.line()));
    }

    void pushDepFnParams() {
        depFnParamStack.push(new LinkedHashMap<>());
    }

    void bindDepFnParam(int index, String name, Type type, AstNode decl) {
        if (type != Type.ERROR) {
            depFnParamStack.peek().put(name, new DepParamEntry(index, name, type, decl));
        }
    }

    void popDepFnParams() {
        depFnParamStack.pop();
    }

    /**
     * Runs {@code typing} on a function body reached while its own signature is still in progress
     * (its result is inferred). A body names parameters as {@link DimRoot.Local}, never as {@link
     * DimRoot.Param}, so the signatures in progress are hidden from it.
     */
    <T> T outsideSignatures(Supplier<T> typing) {
        Deque<Map<String, DepParamEntry>> saved = depFnParamStack;
        depFnParamStack = new ArrayDeque<>();
        try {
            return typing.get();
        } finally {
            depFnParamStack = saved;
        }
    }

    void pushDepHeader(TypeDescriptor desc) {
        depHeaderStack.push(new DepHeaderFrame(desc, new LinkedHashMap<>()));
    }

    void bindDepHeaderField(String name, Type type) {
        if (type != Type.ERROR) {
            depHeaderStack.peek().fields().put(name, type);
        }
    }

    void popDepHeader() {
        depHeaderStack.pop();
    }

    List<DimConstraint> activePathConstraints() {
        return activePathConstraints.isEmpty() ? List.of() : activePathConstraints;
    }

    Map<AstNode, SymbolId> declSymbols() {
        return declSymbols.isEmpty() ? Map.of() : declSymbols;
    }

    /**
     * Canonical {@link DimExpr.Path} for a declaration ({@code ModuleDef} at top-level or {@code
     * Local}).
     */
    DimExpr.Path canonicalDeclPath(AstNode decl, String name) {
        ScopeNode declScope = checker.scopeOf(decl);
        DimRoot root;
        if (decl instanceof AstExpr.Def
                && declScope != null
                && declScope.parent == null
                && checker.pass.moduleKey != null) {
            root = new DimRoot.ModuleDef(checker.pass.moduleKey, name);
        } else {
            root = new DimRoot.Local(symbolFor(decl, name), name);
        }
        return new DimExpr.Path(root, List.of());
    }

    void recordLocalDimEquality(AstNode decl, String name, DimExpr rhs) {
        if (rhs == null || rhs.hasDyn()) {
            return;
        }
        DimExpr.Path lhs = canonicalDeclPath(decl, name);
        if (!lhs.equals(rhs)) {
            activePathConstraints.add(new DimConstraint(lhs, rhs));
        }
    }

    /**
     * Converts {@link DimRoot.Param} paths inside a function's parameter or return type into {@link
     * DimRoot.Local} paths rooted at {@code fn}'s parameter AST declarations so expressions inside
     * {@code fn}'s body (and nested closures) match its signature uniformly.
     */
    Type instantiateBodyParams(AstExpr.Fn fn, Type type) {
        if (!PathDimTransforms.hasAnyParamPath(type)) {
            return type;
        }
        List<AstExpr.Param> params = fn.params();
        Map<Integer, DimExpr.Path> paramToLocal = new HashMap<>(params.size());
        for (int i = 0; i < params.size(); i++) {
            AstExpr.Param p = params.get(i);
            if (!p.isVar()) {
                String pName = p.name();
                paramToLocal.put(
                        i,
                        new DimExpr.Path(new DimRoot.Local(symbolFor(p, pName), pName), List.of()));
            }
        }
        return PathDimTransforms.substituteParamPaths(type, paramToLocal, Map.of(), false);
    }

    /**
     * The inverse of {@link #instantiateBodyParams}: turns the paths rooted at {@code fn}'s
     * parameters in a type found inside its body into {@link DimRoot.Param} paths, so each call
     * substitutes its own arguments. {@code Param} indices count from the nearest function type, so
     * inside a nested one these paths widen to {@code dyn} where that is sound, and are an {@code
     * E0245} error elsewhere.
     */
    Type abstractBodyParams(AstExpr.Fn fn, Type type) {
        if (!PathDimTransforms.hasAnyPath(type)) {
            return type;
        }
        Map<SymbolId, DimRoot.Param> roots = new HashMap<>();
        List<AstExpr.Param> params = fn.params();
        for (int i = 0; i < params.size(); i++) {
            SymbolId symbol = declSymbols.get(params.get(i));
            if (symbol != null) {
                roots.put(symbol, new DimRoot.Param(i, params.get(i).name()));
            }
        }
        return roots.isEmpty()
                ? type
                : PathDimTransforms.abstractLocalPaths(checker, type, roots, fn);
    }

    /**
     * When {@code def lw = RecordCtor(arg0, ...)} binds an immutable record/class instance, links
     * each immutable field {@code lw.f} to its constructor argument's stable path or static dim
     * (transitively into nested immutable record fields like {@code lw.config.hiddenDim ==
     * cfg.hiddenDim}).
     */
    void recordConstructorDefAliases(
            AstExpr.Def def, String defName, AstExpr initExpr, InstanceType inst) {
        if (!(initExpr instanceof AstExpr.Call call)) {
            return;
        }
        Integer ctorIdx = checker.resolvedConstructorIndex(call);
        if (ctorIdx == null) {
            return;
        }
        TypeDescriptor desc = inst.descriptor();
        List<CallableParam> params = checker.constructorParameters(desc, ctorIdx);
        List<AstExpr.CallArg> args = call.args();
        DimExpr.Path defPath = canonicalDeclPath(def, defName);
        for (int i = 0; i < args.size(); i++) {
            AstExpr.CallArg arg = args.get(i);
            if (arg.spread()) {
                continue;
            }
            int pIdx = resolveArgParamIndex(params, arg, i);
            if (pIdx < 0) {
                continue;
            }
            CallableParam p = params.get(pIdx);
            TypeDescriptor.Member m = desc.members.get(p.name());
            if (m == null || m.isMutable()) {
                continue;
            }
            DimExpr.Path fieldPath = defPath.append(p.name());
            if (Type.isDimCompatible(p.type())) {
                DimExpr de = exprToDimExpr(arg.value());
                if (de != null && !de.hasDyn() && !fieldPath.equals(de)) {
                    activePathConstraints.add(new DimConstraint(fieldPath, de));
                }
            } else {
                DimExpr.Path argPath = exprToStablePath(arg.value());
                Type argType = checker.walk.types.get(arg.value());
                if (argPath != null && argType instanceof InstanceType argInst) {
                    linkRecordFieldPaths(fieldPath, argPath, argInst, 0);
                }
            }
        }
    }

    private void linkRecordFieldPaths(
            DimExpr.Path lhsBase, DimExpr.Path rhsBase, InstanceType inst, int depth) {
        if (depth > 2 || lhsBase.equals(rhsBase)) {
            return;
        }
        registerInstancePathConstraints(lhsBase, inst);
        TypeDescriptor desc = inst.descriptor();
        Map<TypeVar, Type> env = checker.algebra.instanceEnv(inst);
        for (TypeDescriptor.Member m : desc.members.values()) {
            if (m.isMutable() || m.isMethod() || m.isPrivate()) {
                continue;
            }
            Type mt = memberDeclaredTypeQuick(desc, m, env);
            if (Type.isDimCompatible(mt)) {
                activePathConstraints.add(
                        new DimConstraint(lhsBase.append(m.name), rhsBase.append(m.name)));
            } else if (mt instanceof InstanceType childInst) {
                linkRecordFieldPaths(
                        lhsBase.append(m.name), rhsBase.append(m.name), childInst, depth + 1);
            }
        }
    }

    /**
     * Registers {@code where} constraints and {@code dimRefinements} of {@code inst} for the stable
     * path {@code basePath} (and transitively for immutable record fields like {@code
     * model.config}).
     */
    void registerInstancePathConstraints(DimExpr.Path basePath, InstanceType inst) {
        registerInstancePathConstraints(basePath, inst, 0);
    }

    private void registerInstancePathConstraints(
            DimExpr.Path basePath, InstanceType inst, int depth) {
        if (depth > MAX_CONSTRAINT_DEPTH || !registeredPathRoots.add(basePath)) {
            return;
        }
        TypeDescriptor desc = inst.descriptor();
        // 1. Named dim refinements on this instance: basePath.field == refinedDim
        for (Map.Entry<String, DimExpr> e : inst.dimRefinements().entrySet()) {
            DimExpr d = e.getValue();
            if (!d.hasDyn()) {
                activePathConstraints.add(new DimConstraint(basePath.append(e.getKey()), d));
            }
        }
        // 2. Declared `where` constraints on this record/class/interface (and parent interfaces)
        for (DimConstraint dc : collectAllDescriptorConstraints(desc)) {
            DimExpr nl = PathDimTransforms.substituteThisPath(dc.left(), desc.id, basePath);
            DimExpr nr = PathDimTransforms.substituteThisPath(dc.right(), desc.id, basePath);
            activePathConstraints.add(new DimConstraint(nl, nr));
        }
        // 3. Transitively register immutable record/class fields (e.g. model.config)
        if (depth < MAX_CONSTRAINT_DEPTH) {
            Map<TypeVar, Type> env = checker.algebra.instanceEnv(inst);
            for (TypeDescriptor.Member m : desc.members.values()) {
                if (m.isMutable() || m.isMethod() || m.isPrivate()) {
                    continue;
                }
                Type mt = memberDeclaredTypeQuick(desc, m, env);
                if (mt instanceof InstanceType childInst
                        && (!childInst.descriptor().dimConstraints.isEmpty()
                                || !childInst.dimRefinements().isEmpty())) {
                    registerInstancePathConstraints(basePath.append(m.name), childInst, depth + 1);
                }
            }
        }
    }

    static List<DimConstraint> collectAllDescriptorConstraints(TypeDescriptor desc) {
        if (desc.dimConstraints.isEmpty() && desc.parents.isEmpty()) {
            return List.of();
        }
        List<DimConstraint> out = new ArrayList<>(desc.dimConstraints);
        Set<TypeDescriptor> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(desc);
        collectParentConstraints(desc, seen, out);
        return out;
    }

    private static void collectParentConstraints(
            TypeDescriptor desc, Set<TypeDescriptor> seen, List<DimConstraint> out) {
        for (Object p : desc.parents) {
            if (p instanceof TypeDescriptor pd && seen.add(pd)) {
                for (DimConstraint dc : pd.dimConstraints) {
                    DimExpr nl = PathDimTransforms.substituteThisTypeId(dc.left(), pd.id, desc.id);
                    DimExpr nr = PathDimTransforms.substituteThisTypeId(dc.right(), pd.id, desc.id);
                    out.add(new DimConstraint(nl, nr));
                }
                collectParentConstraints(pd, seen, out);
            }
        }
    }

    Type memberDeclaredTypeQuick(
            TypeDescriptor desc, TypeDescriptor.Member m, Map<TypeVar, Type> env) {
        TypeNode tn = checker.pass.typeNode(desc);
        if (tn != null) {
            TypeNode.Member astM = tn.members.get(m.name);
            if (astM != null && astM.declaration != null) {
                Type t = checker.walk.declarationTypes.get(astM.declaration);
                if (t == null) {
                    t = checker.annotator.declaredType(astM.declaration);
                }
                if (t != null && t != Type.ERROR) {
                    return env.isEmpty() ? t : checker.algebra.substitute(t, env);
                }
            }
        }
        Type t = checker.imported() != null ? checker.imported().memberType(desc, m.name) : null;
        return t != null && !env.isEmpty() ? checker.algebra.substitute(t, env) : t;
    }

    // ---------------------------------------------------------------- Path resolution in types

    private DimExpr failPath(boolean silent, String message, AstNode site) {
        if (!silent) {
            checker.warn(message, site);
        }
        return null;
    }

    private DimExpr checkDimCompatiblePath(
            DimExpr.Path path, Type type, String display, AstNode site, boolean silent) {
        if (!Type.isDimCompatible(type)) {
            return failPath(
                    silent,
                    "Dimension path '" + display + "' must have dim (int(>= 0)) type, got " + type,
                    site);
        }
        return path;
    }

    /**
     * Resolves a path {@code root.f1.f2...} in a type/dim annotation position to a {@link
     * DimExpr.Path} (or refined constant/dim expr), emitting {@code E0244}/{@code E0245} on invalid
     * paths.
     */
    DimExpr resolveDimPath(
            String root, List<String> fields, AstNode site, ScopeNode scope, boolean silent) {
        // 1. `this` root inside record/class/interface header or body
        if ("this".equals(root)) {
            TypeDescriptor desc = currentThisDescriptor(scope);
            if (desc == null) {
                return failPath(
                        silent,
                        "Cannot use 'this' in dimension outside a class or interface",
                        site);
            }
            if (fields.isEmpty()) {
                return failPath(silent, "Dimension path 'this' must select a dim field", site);
            }
            return walkPathFields(
                    new DimExpr.Path(new DimRoot.This(desc.id), List.of()),
                    new InstanceType(desc),
                    fields,
                    site,
                    true,
                    silent);
        }

        // 2. Earlier parameter of an in-progress dependent function signature
        if (!depFnParamStack.isEmpty()) {
            DepParamEntry entry = depFnParamStack.peek().get(root);
            if (entry != null) {
                DimExpr.Path base =
                        new DimExpr.Path(new DimRoot.Param(entry.index(), entry.name()), List.of());
                if (fields.isEmpty()) {
                    return checkDimCompatiblePath(base, entry.type(), root, site, silent);
                }
                return walkPathFields(base, entry.type(), fields, site, false, silent);
            }
        }

        // 3. Earlier header field of an in-progress dependent record/class/interface
        if (!depHeaderStack.isEmpty()) {
            DepHeaderFrame frame = depHeaderStack.peek();
            Type fieldType = frame.fields().get(root);
            if (fieldType != null) {
                DimExpr.Path base =
                        new DimExpr.Path(new DimRoot.This(frame.descriptor().id), List.of(root));
                if (fields.isEmpty()) {
                    return checkDimCompatiblePath(base, fieldType, root, site, silent);
                }
                return walkPathFields(base, fieldType, fields, site, false, silent);
            }
        }

        // 4. Lexical scope lookup (local def, function param, class/interface member, module def)
        Object resolved = TypeChecker.resolveName(null, root, scope);
        if (resolved == null && scope != null) {
            // Check implicit enclosing `this` member inside a class/record/interface body/where
            TypeDescriptor desc = currentThisDescriptor(scope);
            if (desc != null && MemberTypes.findDescriptorMember(desc, root) != null) {
                List<String> allFields = new ArrayList<>(fields.size() + 1);
                allFields.add(root);
                allFields.addAll(fields);
                return walkPathFields(
                        new DimExpr.Path(new DimRoot.This(desc.id), List.of()),
                        new InstanceType(desc),
                        allFields,
                        site,
                        true,
                        silent);
            }
        }
        if (!(resolved instanceof AstNode decl)) {
            String full = fields.isEmpty() ? root : root + "." + String.join(".", fields);
            return failPath(silent, "Unknown dimension in tensor shape: " + full, site);
        }

        // Check forward reference inside a dependent function signature (E0245)
        if (!depFnParamStack.isEmpty()
                && decl instanceof AstExpr.Param param
                && !isInBodyOf(site, param)) {
            return failPath(
                    silent, "Forward or cyclic dependent parameter reference: " + root, site);
        }

        // Reject mutable `var` root (E0244)
        if (isMutableDecl(decl)) {
            return failPath(
                    silent,
                    "Path-dependent dimension requires immutable def binding, got var: " + root,
                    site);
        }
        referencedDimDecls.add(decl);

        // Resolve canonical root path (following immutable `def` aliases like `def cfg =
        // model.config`)
        ResolvedRoot canonical = resolveDeclRoot(decl, root, 0);
        if (canonical == null) {
            return failPath(silent, "Unknown dimension in tensor shape: " + root, site);
        }
        Type rootType = canonical.type();
        // Consult flow narrowing on bare declaration (e.g. `if cfg != null` or `if cfg is
        // ModelConfig of (...)`)
        Type narrowed = checker.narrowing.narrowedType(decl);
        if (narrowed != null && narrowed != Type.ERROR) {
            rootType = narrowed;
        }
        if (rootType instanceof InstanceType rootInst) {
            registerInstancePathConstraints(canonical.path(), rootInst);
        }
        if (fields.isEmpty()) {
            return checkDimCompatiblePath(canonical.path(), rootType, root, site, silent);
        }
        return walkPathFields(canonical.path(), rootType, fields, site, false, silent);
    }

    private record ResolvedRoot(DimExpr.Path path, Type type) {}

    private ResolvedRoot resolveDeclRoot(AstNode decl, String name, int depth) {
        if (depth > MAX_ALIAS_DEPTH) {
            return null;
        }
        Type t = safeDeclType(decl);
        if (t == null || t == Type.ERROR) {
            return null;
        }
        // Follow immutable `def alias = stablePath` (e.g., `def cfg = model.config`)
        if (decl instanceof AstExpr.Def def && !checker.isReassigned(def)) {
            DimExpr.Path aliased = exprToStablePath(def.value(), depth + 1);
            if (aliased != null) {
                return new ResolvedRoot(aliased, t);
            }
        }
        // Check if decl is an active dependent function parameter by AST identity
        if (!depFnParamStack.isEmpty()) {
            for (DepParamEntry e : depFnParamStack.peek().values()) {
                if (e.decl() == decl) {
                    return new ResolvedRoot(
                            new DimExpr.Path(new DimRoot.Param(e.index(), e.name()), List.of()), t);
                }
            }
        }
        // Check if decl is a header classParam of the enclosing `this` type
        if (decl instanceof AstExpr.ClassParam cp) {
            ScopeNode cpScope = checker.scopeOf(cp);
            TypeDescriptor desc = currentThisDescriptor(cpScope);
            if (desc != null) {
                return new ResolvedRoot(
                        new DimExpr.Path(new DimRoot.This(desc.id), List.of(name)), t);
            }
        }
        // Top-level immutable module def vs local def
        return new ResolvedRoot(canonicalDeclPath(decl, name), t);
    }

    private DimExpr walkPathFields(
            DimExpr.Path basePath,
            Type baseType,
            List<String> fields,
            AstNode site,
            boolean own,
            boolean silent) {
        DimExpr.Path curPath = basePath;
        Type curType = baseType;
        for (int i = 0; i < fields.size(); i++) {
            String field = fields.get(i);
            if (curType == null || Type.isUnresolved(curType)) {
                return null;
            }
            if (Type.containsNull(curType)) {
                return failPath(
                        silent,
                        "Path-dependent dimension cannot traverse nullable receiver: "
                                + curPath.format(),
                        site);
            }
            if (!(curType instanceof InstanceType inst)) {
                return failPath(
                        silent,
                        "Cannot select dimension field '"
                                + field
                                + "' on non-record type "
                                + curType,
                        site);
            }
            registerInstancePathConstraints(curPath, inst);
            MemberTypes.ResolvedMember rm = checker.members.findMember(inst, field);
            if (rm == null) {
                return failPath(
                        silent,
                        "No such dimension field '" + field + "' on " + inst.descriptor().name,
                        site);
            }
            if (rm.member().isMutable()) {
                return failPath(
                        silent,
                        "Path-dependent dimension cannot traverse mutable var field: " + field,
                        site);
            }
            if (rm.member().isMethod()) {
                return failPath(
                        silent, "Path-dependent dimension cannot reference method: " + field, site);
            }
            if (rm.member().isPrivate() && !own) {
                return failPath(silent, field + " is private", site);
            }
            Type memberType = resolveMemberType(rm, inst, curPath);
            curPath = curPath.append(field);
            curType = memberType;
            own = false;
        }
        return checkDimCompatiblePath(curPath, curType, curPath.format(), site, silent);
    }

    private Type resolveMemberType(
            MemberTypes.ResolvedMember rm, InstanceType recvInst, DimExpr.Path recvPath) {
        Type raw = memberDeclaredTypeQuick(rm.owner(), rm.member(), rm.env());
        if (raw == null || raw == Type.ERROR) {
            raw = checker.memberType(rm.owner(), rm.member());
            if (raw != null && !rm.env().isEmpty()) {
                raw = checker.algebra.substitute(raw, rm.env());
            }
        }
        if (raw == null) {
            return Type.ERROR;
        }
        return PathDimTransforms.substituteThisInType(
                raw, rm.owner().id, recvPath, recvInst.dimRefinements());
    }

    // ---------------------------------------------------------------- Expression -> Path / DimExpr

    /**
     * Extracts a statically stable immutable {@link DimExpr.Path} from an expression AST node, or
     * returns {@code null} if the expression is not a stable immutable path (e.g. a temporary call
     * result or mutable {@code var}).
     */
    DimExpr.Path exprToStablePath(AstNode expr) {
        return exprToStablePath(expr, 0);
    }

    private DimExpr.Path exprToStablePath(AstNode expr, int depth) {
        if (expr == null || depth > MAX_ALIAS_DEPTH) {
            return null;
        }
        if (expr instanceof AstExpr.This thisExpr) {
            TypeDescriptor desc = currentThisDescriptor(checker.occurrenceScope(thisExpr));
            return desc != null ? new DimExpr.Path(new DimRoot.This(desc.id), List.of()) : null;
        }
        if (expr instanceof AstExpr.Ident id) {
            ScopeNode scope = checker.occurrenceScope(id);
            Object resolved = TypeChecker.resolveName(null, id.name(), scope);
            if (resolved instanceof AstNode decl && !isMutableDecl(decl)) {
                ResolvedRoot rr = resolveDeclRoot(decl, id.name(), depth + 1);
                return rr != null ? rr.path() : null;
            }
            return null;
        }
        if (expr instanceof AstExpr.Select sel) {
            if (sel.safe()) {
                return null;
            }
            DimExpr.Path base = exprToStablePath(sel.target(), depth + 1);
            if (base == null) {
                return null;
            }
            Type recvType = checker.walk.types.get(sel.target());
            if (recvType == null) {
                recvType = resolvePathTypeFromExpr(sel.target());
            }
            if (!(recvType instanceof InstanceType inst)) {
                return null;
            }
            TypeDescriptor.Member m =
                    MemberTypes.findDescriptorMember(inst.descriptor(), sel.member());
            if (m == null || m.isMutable() || m.isMethod()) {
                return null;
            }
            return base.append(sel.member());
        }
        return null;
    }

    /**
     * Extracts a static {@link DimExpr} (constants, {@code TypeVar} dims, stable immutable {@code
     * dim} paths, and {@code + - * //} arithmetic over them) from a value expression, or {@code
     * null} if the expression is arbitrary runtime code.
     */
    DimExpr exprToDimExpr(AstNode expr) {
        return exprToDimExpr(expr, 0);
    }

    private DimExpr exprToDimExpr(AstNode expr, int depth) {
        if (expr == null || depth > MAX_ALIAS_DEPTH) {
            return null;
        }
        if (expr instanceof AstExpr.IntLit ic) {
            try {
                long v =
                        NumericLiterals.parseExactInteger(ic.rawText(), false, false)
                                .longValueExact();
                return v >= 0 ? new DimExpr.Const(v) : null;
            } catch (ArithmeticException | NumberFormatException e) {
                return null;
            }
        }
        DimExpr.Path p = exprToStablePath(expr, depth + 1);
        if (p != null) {
            Type t = checker.walk.types.get(expr);
            if (t == null) {
                t = resolvePathTypeFromExpr(expr);
            }
            if (t != null && Type.isDimCompatible(t)) {
                return p;
            }
        }
        if (expr instanceof AstExpr.Call call
                && call.callee() instanceof AstExpr.Select sel
                && !sel.safe()
                && "dim".equals(sel.member())
                && call.args().size() == 1
                && !call.args().getFirst().spread()) {
            Type recvType = checker.walk.types.get(sel.target());
            if (recvType instanceof Type.Tensor tensor && tensor.shape().isFixedRank()) {
                DimExpr axisExpr = exprToDimExpr(call.args().getFirst().value(), depth + 1);
                if (axisExpr != null) {
                    var axisOpt = DimAlgebra.tryConstEval(axisExpr);
                    if (axisOpt.isPresent()) {
                        int ax = (int) axisOpt.getAsLong();
                        if (ax >= 0 && ax < tensor.shape().fixedRank()) {
                            return ((TensorShape.ShapeItem.Axis) tensor.shape().items().get(ax))
                                    .dim();
                        }
                    }
                }
            }
        }
        if (expr instanceof AstExpr.Binary bin) {
            AstExpr.BinaryOp op = bin.op();
            if (op != AstExpr.BinaryOp.ADD
                    && op != AstExpr.BinaryOp.SUB
                    && op != AstExpr.BinaryOp.MUL
                    && op != AstExpr.BinaryOp.FLOOR_DIV) {
                return null;
            }
            DimExpr l = exprToDimExpr(bin.left(), depth + 1);
            DimExpr r = exprToDimExpr(bin.right(), depth + 1);
            if (l == null || r == null) {
                return null;
            }
            return switch (op) {
                case ADD -> new DimExpr.Add(l, r);
                case SUB -> new DimExpr.Sub(l, r);
                case MUL -> new DimExpr.Mul(l, r);
                case FLOOR_DIV -> new DimExpr.Div(l, r);
                default -> null;
            };
        }
        return null;
    }

    private Type resolvePathTypeFromExpr(AstNode expr) {
        Type cached = checker.walk.types.get(expr);
        if (cached != null) {
            return cached;
        }
        if (expr instanceof AstExpr.This thisExpr) {
            TypeDescriptor desc = currentThisDescriptor(checker.occurrenceScope(thisExpr));
            return desc != null ? new InstanceType(desc) : null;
        }
        if (expr instanceof AstExpr.Ident id) {
            Object resolved = TypeChecker.resolveName(null, id.name(), checker.occurrenceScope(id));
            if (resolved instanceof AstNode decl) {
                Type narrowed = checker.narrowing.narrowedType(decl);
                return narrowed != null ? narrowed : safeDeclType(decl);
            }
            return null;
        }
        if (expr instanceof AstExpr.Select sel && !sel.safe()) {
            Type recvType = resolvePathTypeFromExpr(sel.target());
            if (!(recvType instanceof InstanceType inst)) {
                return null;
            }
            MemberTypes.ResolvedMember rm = checker.members.findMember(inst, sel.member());
            if (rm == null) {
                return null;
            }
            Type mt = memberDeclaredTypeQuick(rm.owner(), rm.member(), rm.env());
            return mt != null ? mt : checker.memberType(rm.owner(), rm.member());
        }
        return null;
    }

    // ---------------------------------------------------------------- Member & Call Projection

    /**
     * Projects {@link DimRoot.This} inside a member's type to the receiver's stable path (plus any
     * {@code dimRefinements} on {@code recvInst}), or widens {@link DimRoot.This} to {@code dyn}
     * when the receiver is a temporary or mutable {@code var} ({@code BIP079-D4}).
     */
    Type projectMemberType(
            InstanceType recvInst,
            TypeDescriptor memberOwner,
            Type memberType,
            AstNode receiverExpr) {
        if (memberType == null
                || memberType == Type.ERROR
                || !PathDimTransforms.hasAnyPath(memberType)) {
            return memberType;
        }
        DimExpr.Path recvPath = receiverExpr != null ? exprToStablePath(receiverExpr) : null;
        if (recvPath != null) {
            registerInstancePathConstraints(recvPath, recvInst);
            return PathDimTransforms.substituteThisInType(
                    memberType, memberOwner.id, recvPath, recvInst.dimRefinements());
        }
        // Non-path receiver (temporary or mutable `var`): first apply any static dimRefinements,
        // then soundly widen remaining `This` paths to `dyn` in covariant positions.
        Type refined =
                PathDimTransforms.applyRefinementsToThis(
                        memberType, memberOwner.id, recvInst.dimRefinements());
        return PathDimTransforms.widenPathsInType(
                checker,
                refined,
                r -> r instanceof DimRoot.This th && th.typeId().equals(memberOwner.id),
                null,
                false);
    }

    /**
     * Substitutes dependent function {@link DimRoot.Param} paths using actual call arguments,
     * rejecting non-path arguments when a subsequent parameter depends on them ({@code E0245},
     * {@code BIP079-D4}), and widening non-path arguments safely in the return type.
     */
    FunctionType instantiateDependentFunction(
            FunctionType fn, List<AstExpr.CallArg> args, AstNode callSite) {
        if (!PathDimTransforms.hasAnyParamPath(fn)) {
            return fn;
        }
        // Map each parameter index i -> actual stable path or static DimExpr (if available)
        Map<Integer, DimExpr.Path> argPaths = new HashMap<>();
        Map<Integer, DimExpr> argDims = new HashMap<>();
        List<CallableParam> params = fn.parameters();
        for (int i = 0; i < args.size() && i < params.size(); i++) {
            AstExpr.CallArg arg = args.get(i);
            if (arg.spread()) {
                continue;
            }
            int paramIdx = resolveArgParamIndex(params, arg, i);
            if (paramIdx < 0) {
                continue;
            }
            DimExpr.Path p = exprToStablePath(arg.value());
            if (p != null) {
                argPaths.put(paramIdx, p);
            }
            DimExpr d = exprToDimExpr(arg.value());
            if (d != null) {
                argDims.put(paramIdx, d);
            }
        }
        // Substitute Param(j) inside every parameter type p_i (for j < i)
        List<CallableParam> newParams = new ArrayList<>(params.size());
        for (int i = 0; i < params.size(); i++) {
            CallableParam p = params.get(i);
            Type pt = p.type();
            if (PathDimTransforms.hasAnyParamPath(pt)) {
                // Check every referenced Param(j) has a concrete substitution (contravariant:
                // CANNOT widen to dyn!)
                Set<Integer> needed = PathDimTransforms.collectParamIndices(pt);
                for (int depIdx : needed) {
                    if (!argPaths.containsKey(depIdx) && !argDims.containsKey(depIdx)) {
                        String depName =
                                depIdx < params.size() ? params.get(depIdx).name() : ("#" + depIdx);
                        checker.warn(
                                "Dependent argument '"
                                        + depName
                                        + "' must be an immutable def path because parameter '"
                                        + p.name()
                                        + "' depends on it",
                                callSite);
                        return fn;
                    }
                }
                pt = PathDimTransforms.substituteParamPaths(pt, argPaths, argDims, false);
            }
            newParams.add(p.withType(pt));
        }
        // Substitute Param(j) in return type; any non-path arg widens safely to `dyn` in covariant
        // positions!
        Type newRet = PathDimTransforms.substituteParamPaths(fn.result(), argPaths, argDims, true);
        return new FunctionType(
                fn.typeParameters(),
                newParams,
                newRet,
                fn.returnCapability(),
                fn.effects(),
                fn.forwardedEffectParams(),
                fn.capturedCallings(),
                fn.dimConstraints());
    }

    static int resolveArgParamIndex(List<CallableParam> params, AstExpr.CallArg arg, int pos) {
        String name = arg.label();
        if (name == null) {
            return pos < params.size() ? pos : -1;
        }
        for (int i = 0; i < params.size(); i++) {
            if (name.equals(params.get(i).name())) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Widens any {@link DimRoot.Local} rooted in {@code departingDecls} out of {@code type} when
     * leaving a block or function scope ({@code BIP079-D4}). Emits {@code E0245} if a local dim
     * attempts to escape inside an invariant mutable container.
     */
    Type widenDepartingLocals(Type type, Set<AstNode> departingDecls, AstNode site) {
        if (type == null
                || type == Type.ERROR
                || departingDecls == null
                || departingDecls.isEmpty()
                || !PathDimTransforms.hasAnyPath(type)) {
            return type;
        }
        Set<SymbolId> departingSyms = new HashSet<>();
        for (AstNode decl : departingDecls) {
            SymbolId sym = declSymbols.get(decl);
            if (sym != null) {
                departingSyms.add(sym);
            }
        }
        if (departingSyms.isEmpty()) {
            return type;
        }
        return PathDimTransforms.widenPathsInType(
                checker,
                type,
                r -> r instanceof DimRoot.Local l && departingSyms.contains(l.symbol()),
                site,
                true);
    }

    // ---------------------------------------------------------------- Helpers

    private TypeDescriptor currentThisDescriptor(ScopeNode scope) {
        if (!depHeaderStack.isEmpty()) {
            return depHeaderStack.peek().descriptor();
        }
        for (ScopeNode s = scope; s != null; s = s.parent) {
            if (s.type != null) {
                return s.type.descriptor;
            }
            if (s.memberOf != null) {
                return s.memberOf.descriptor;
            }
        }
        return null;
    }

    /**
     * Whether {@code site} is in the body of the function that declares {@code param}, where {@code
     * param} is an ordinary immutable binding, rather than in that function's own signature.
     */
    private boolean isInBodyOf(AstNode site, AstExpr.Param param) {
        if (!(checker.ownerOfParam(param) instanceof AstExpr.Fn owner)) {
            return false;
        }
        AstNode child = site;
        while (child != null) {
            AstNode parent = checker.parent(child);
            if (parent == owner) {
                return child == owner.body();
            }
            child = parent;
        }
        return false;
    }

    private boolean isMutableDecl(AstNode decl) {
        if (decl instanceof AstExpr.Def def) {
            return def.isVar() || checker.isReassigned(def);
        }
        if (decl instanceof AstExpr.Param fp) {
            return fp.isVar() || checker.isReassigned(fp);
        }
        if (decl instanceof AstExpr.ClassParam cp) {
            return cp.isVar() || checker.isReassigned(cp);
        }
        return checker.isReassigned(decl);
    }

    private Type safeDeclType(AstNode decl) {
        Type t = checker.walk.declarationTypes.get(decl);
        if (t != null) {
            return t;
        }
        Type declared = checker.annotator.declaredType(decl);
        if (declared != null) {
            return declared;
        }
        return checker.typeOfDeclaration(decl);
    }
}
