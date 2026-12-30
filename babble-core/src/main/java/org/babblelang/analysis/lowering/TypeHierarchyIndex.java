package org.babblelang.analysis.lowering;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.babblelang.analysis.interop.JavaNullability;
import org.babblelang.analysis.interop.JvmDescriptors;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.OverloadSolver;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.common.ClassShape;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * AST-free memoized interface-DAG closure index and class/interface hierarchy lowerer over {@link
 * TypedProgramTree} ({@code BIP053-I1}).
 */
public final class TypeHierarchyIndex {
    public record OwnerMember(TypeDescriptor owner, TypeDescriptor.Member member) {}

    public record Closure(
            Set<String> ancestorBabbleIds,
            Set<Class<?>> ancestorJavaInterfaces,
            Map<String, OwnerMember> interfaceMembers,
            Map<String, OwnerMember> inheritedInterfaceMembers) {
        public static final Closure EMPTY = new Closure(Set.of(), Set.of(), Map.of(), Map.of());
    }

    private final TypedProgramTree tree;
    private final TypeAlgebra algebra;
    private final BiFunction<TypeDescriptor, TypeDescriptor.Member, Type> memberTypeFn;
    private final Function<TypeDescriptor, List<TypeVar>> typeVarsFn;
    private final BiConsumer<String, LoweringTargets.TypeHierarchyInfo> hierarchySink;
    private final Map<TypeDescriptor, Closure> closures = new IdentityHashMap<>();
    private final Map<TypeDescriptor, Set<String>> conformIdsCache = new IdentityHashMap<>();

    public TypeHierarchyIndex(
            TypedProgramTree tree,
            TypeAlgebra algebra,
            BiFunction<TypeDescriptor, TypeDescriptor.Member, Type> memberTypeFn,
            Function<TypeDescriptor, List<TypeVar>> typeVarsFn,
            BiConsumer<String, LoweringTargets.TypeHierarchyInfo> hierarchySink) {
        this.tree = tree;
        this.algebra = algebra;
        this.memberTypeFn = memberTypeFn;
        this.typeVarsFn = typeVarsFn;
        this.hierarchySink = hierarchySink;
    }

    public Closure closureOf(TypeDescriptor node) {
        Closure cached = closures.get(node);
        if (cached != null) {
            return cached;
        }
        return computeClosure(node, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private Closure computeClosure(TypeDescriptor node, Set<TypeDescriptor> active) {
        Closure cached = closures.get(node);
        if (cached != null) {
            return cached;
        }
        if (!active.add(node)) {
            return Closure.EMPTY;
        }
        Set<String> babbleIds = new LinkedHashSet<>();
        Set<Class<?>> javaIfaces = new LinkedHashSet<>();
        if (node.openCollectionSpec != null) {
            collectJavaInterfaces(node.openCollectionSpec.javaInterface, javaIfaces);
        }
        Map<String, OwnerMember> inherited = new LinkedHashMap<>();
        boolean hitCycle = false;
        for (Object parent : node.parents) {
            if (parent instanceof TypeDescriptor parentNode) {
                if (active.contains(parentNode)) {
                    hitCycle = true;
                    continue;
                }
                Closure pc = computeClosure(parentNode, active);
                babbleIds.add(parentNode.id);
                babbleIds.addAll(pc.ancestorBabbleIds());
                javaIfaces.addAll(pc.ancestorJavaInterfaces());
                if (parentNode.isInterface()) {
                    for (Map.Entry<String, OwnerMember> e : pc.interfaceMembers().entrySet()) {
                        inherited.putIfAbsent(e.getKey(), e.getValue());
                    }
                }
            } else if (parent instanceof Class<?> javaIface) {
                collectJavaInterfaces(javaIface, javaIfaces);
            }
        }
        Map<String, OwnerMember> ifaceMembers;
        if (node.isInterface()) {
            Map<String, OwnerMember> combined = new LinkedHashMap<>();
            for (TypeDescriptor.Member member : node.members.values()) {
                combined.put(member.name, new OwnerMember(node, member));
            }
            for (Map.Entry<String, OwnerMember> e : inherited.entrySet()) {
                combined.putIfAbsent(e.getKey(), e.getValue());
            }
            ifaceMembers = Collections.unmodifiableMap(combined);
        } else {
            ifaceMembers = Map.of();
        }
        active.remove(node);
        Closure result =
                new Closure(
                        Collections.unmodifiableSet(babbleIds),
                        Collections.unmodifiableSet(javaIfaces),
                        ifaceMembers,
                        Collections.unmodifiableMap(inherited));
        if (!hitCycle) {
            closures.put(node, result);
        }
        return result;
    }

    /** Returns {@code node.id} union all ancestor Babble interface IDs in DFS order. */
    public Set<String> conformIds(TypeDescriptor node) {
        Set<String> cached = conformIdsCache.get(node);
        if (cached != null) {
            return cached;
        }
        Set<String> ids = new LinkedHashSet<>();
        ids.add(node.id);
        ids.addAll(closureOf(node).ancestorBabbleIds());
        Set<String> frozen = Collections.unmodifiableSet(ids);
        conformIdsCache.put(node, frozen);
        return frozen;
    }

    /**
     * O(1) cached lookup of the first interface in {@code iface}'s hierarchy declaring {@code
     * name}.
     */
    public OwnerMember findDeclaringInterfaceMember(TypeDescriptor iface, String name) {
        if (iface == null || !iface.isInterface()) {
            return null;
        }
        return closureOf(iface).interfaceMembers().get(name);
    }

    /** Projects {@code receiver} to {@code owner} and substitutes {@code member}'s type. */
    public Type substitutedMemberType(
            InstanceType receiver, TypeDescriptor owner, TypeDescriptor.Member member) {
        Type projected = algebra.projectToBabble(receiver, owner);
        Map<TypeVar, Type> env =
                projected instanceof InstanceType proj ? algebra.instanceEnv(proj) : Map.of();
        return algebra.substitute(memberTypeFn.apply(owner, member), env);
    }

    /**
     * Populates {@link TypeDescriptor} lowering facts preserved across {@code detachAst()} for
     * direct dispatch ({@code BIP014-I4}).
     */
    public void publishClassLoweringFacts() {
        SingletonClassAnalyzer.publish(tree);
        for (TypedTypeDecl decl : tree.types()) {
            if (decl.isInterface()) {
                continue;
            }
            TypeDescriptor node = decl.typeDescriptor();
            boolean allDefFinalSafe = tree.lowering().isAllDefFieldsFinalSafe(decl.id());
            boolean canFinalHeaderInit =
                    !decl.isEnum() && decl.isStaticTopLevel() && !anyDefaultReferencesThis(decl);
            boolean staticMethodSafe =
                    decl.isEnum()
                            || (allDefFinalSafe
                                    && decl.capturedBindings().isEmpty()
                                    && !anyDefaultReferencesThis(decl));
            LoweringTargets.TypeHierarchyInfo hierarchy =
                    tree.lowering().typeHierarchy(decl.typeNodeId());
            if (hierarchy == null) {
                hierarchy = buildTypeHierarchyInfo(node);
            }
            Set<Class<?>> javaIfaces = hierarchy.allJavaInterfaces();
            Map<String, LoweringTargets.MemberSpec> inheritedSpecs = hierarchy.interfaceMembers();
            for (TypedFieldDecl field : decl.fields()) {
                if (!field.isMethod()) {
                    PrimitiveKind fk =
                            field.binding() != null
                                    ? tree.lowering().bindingKind(field.binding())
                                    : PrimitiveKind.NONE;
                    if (fk == PrimitiveKind.NONE && field.type() != null) {
                        fk = PrimitiveKind.storageOf(field.type());
                    }
                    node.memberKinds.put(field.name(), fk);
                    if (fk.isPrimitive()
                            || DispatchTargetDeriver.isStrictlyNonNullType(field.type())) {
                        node.nonNullFields.add(field.name());
                    }
                    if (field.isParamField() || allDefFinalSafe) {
                        node.definiteFields.add(field.name());
                        if (canFinalHeaderInit) {
                            node.memberNominalDescriptors.put(
                                    field.name(),
                                    org.babblelang.analysis.model.NominalRefTypes
                                            .encodeParamOrReturn(field.type(), fk));
                        }
                    }
                } else if (!field.isOverload() && field.methodCallableId() > 0) {
                    TypedCallable mc = tree.callable(field.methodCallableId());
                    FunctionType tf = mc != null ? mc.signature() : null;
                    LoweringTargets.FunctionSignature anySig = uninstantiatedSignature(tf);
                    boolean nonNullStringRet = tf != null && tf.result() == Type.STRING;
                    boolean directJavaOk = false;
                    String resolvedJvmName =
                            org.babblelang.analysis.model.JvmMethodNames.resolveClassMethodName(
                                    field.name(),
                                    anySig,
                                    decl.isEnum(),
                                    nonNullStringRet,
                                    staticMethodSafe,
                                    directJavaOk,
                                    javaIfaces,
                                    inheritedSpecs);
                    node.methodJvmNames.put(field.name(), resolvedJvmName);
                    if (tf != null && tf.typeParameters().isEmpty() && anySig != null) {
                        node.methodSignatures.put(
                                field.name(), anySig.withJvmMethodName(resolvedJvmName));
                    }
                } else if (field.isOverload() && !field.overloadCallableIds().isEmpty()) {
                    List<Integer> ovIds = field.overloadCallableIds();
                    List<LoweringTargets.FunctionSignature> ovSigs = new ArrayList<>(ovIds.size());
                    boolean[] nonNullStrRets = new boolean[ovIds.size()];
                    boolean[] directJavaOks = new boolean[ovIds.size()];
                    for (int ai = 0; ai < ovIds.size(); ai++) {
                        TypedCallable mc = tree.callable(ovIds.get(ai));
                        FunctionType tf = mc != null ? mc.signature() : null;
                        LoweringTargets.FunctionSignature anySig = uninstantiatedSignature(tf);
                        ovSigs.add(anySig);
                        nonNullStrRets[ai] = tf != null && tf.result() == Type.STRING;
                        directJavaOks[ai] = false;
                    }
                    List<String> ovJvmNames =
                            org.babblelang.analysis.model.JvmMethodNames
                                    .resolveClassOverloadMethodNames(
                                            field.name(),
                                            ovSigs,
                                            decl.isEnum(),
                                            nonNullStrRets,
                                            staticMethodSafe,
                                            directJavaOks,
                                            javaIfaces,
                                            inheritedSpecs);
                    for (int ai = 0; ai < ovJvmNames.size(); ai++) {
                        String ovKey = field.name() + "$" + ai;
                        String resolvedJvmName = ovJvmNames.get(ai);
                        node.methodJvmNames.put(ovKey, resolvedJvmName);
                        TypedCallable mc = tree.callable(ovIds.get(ai));
                        FunctionType tf = mc != null ? mc.signature() : null;
                        LoweringTargets.FunctionSignature anySig = ovSigs.get(ai);
                        if (tf != null && tf.typeParameters().isEmpty() && anySig != null) {
                            node.overloadMethodSignatures.put(
                                    ovKey, anySig.withJvmMethodName(resolvedJvmName));
                        }
                    }
                }
            }
            detectFastConstructors(decl);
        }
    }

    public static final int MAX_FAST_CTOR_OPT_PARAMS = 32;
    public static final int MAX_FAST_CTOR_SLOTS = 240;

    private void detectFastConstructors(TypedTypeDecl decl) {
        TypeDescriptor node = decl.typeDescriptor();
        boolean isValue = decl.isValueClass();
        if ((!isValue && decl.kind() != ClassShape.Kind.CLASS)
                || !decl.capturedBindings().isEmpty()
                || !tree.lowering().isAllDefFieldsFinalSafe(decl.id())
                || anyDefaultReferencesThis(decl)) {
            return;
        }
        boolean pureMethodBodyOnly = isValue && isPureMethodBodyOnly(decl, node);
        Map<Integer, TypedCallable> byIndex = new LinkedHashMap<>();
        for (TypedCallable init : decl.inits()) {
            if (init.ctorIndex() >= 0) {
                byIndex.put(init.ctorIndex(), init);
            }
        }
        if (byIndex.isEmpty()) {
            return;
        }
        // Pass 1: root (non-delegating) constructors. Reject colliding erased JVM parameter
        // descriptors so rootInitTagCount is guaranteed 0 on every directJvmInit constructor.
        Map<Integer, TypedExpr.CallBabble> delegatingCalls = new LinkedHashMap<>();
        Set<String> seenRootDescs = new LinkedHashSet<>();
        for (TypedCallable init : byIndex.values()) {
            TypedExpr.CallBabble delCall = findDelegatingCall(init);
            if (delCall != null) {
                delegatingCalls.put(init.ctorIndex(), delCall);
                continue;
            }
            boolean isPlain =
                    pureMethodBodyOnly && init.isPrimaryConstructor() && init.body() == null;
            TypeDescriptor.FastCtor fc =
                    buildFastCtor(
                            init,
                            node,
                            isValue,
                            isPlain,
                            false,
                            isPlain && decl.inits().size() == 1);
            if (fc != null
                    && seenRootDescs.add(java.util.Arrays.toString(fc.paramJvmDescriptors()))) {
                node.fastCtors.put(fc.index(), fc);
            }
        }
        // Pass 2: delegating constructors (fixed point for multi-hop delegation).
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Map.Entry<Integer, TypedExpr.CallBabble> e : delegatingCalls.entrySet()) {
                int idx = e.getKey();
                if (node.fastCtors.containsKey(idx)) {
                    continue;
                }
                TypedExpr.CallBabble delCall = e.getValue();
                int targetIdx = delCall.delegatedCtorIndex();
                if (targetIdx < 0
                        || !node.fastCtors.containsKey(targetIdx)
                        || hasSpreadArg(delCall.args())) {
                    continue;
                }
                TypedCallable init = byIndex.get(idx);
                TypeDescriptor.FastCtor fc = buildFastCtor(init, node, isValue, false, true, false);
                if (fc != null) {
                    node.fastCtors.put(fc.index(), fc);
                    changed = true;
                }
            }
        }
        // Plain header-only fastRecord: single primary ctor, pure methods only, no init body,
        // and no captured frame bindings.
        if (pureMethodBodyOnly
                && decl.inits().size() == 1
                && !hasCapturedBinding(decl.declaredFrameBindings())) {
            TypeDescriptor.FastCtor primary = node.fastCtors.get(0);
            if (primary != null && primary.plain()) {
                node.fastRecord = true;
            }
        }
    }

    private TypeDescriptor.FastCtor buildFastCtor(
            TypedCallable init,
            TypeDescriptor node,
            boolean isValue,
            boolean isPlain,
            boolean isDelegating,
            boolean rejectAllCapturedFrameBindings) {
        if (init.restIndex() >= 0 || init.ctorIndex() < 0 || init.ctorIndex() >= 32) {
            return null;
        }
        if (rejectAllCapturedFrameBindings && hasCapturedBinding(init.declaredFrameBindings())) {
            return null;
        }
        List<TypedParam> params = init.params();
        if (isPlain && params.size() != node.parameters.size()) {
            return null;
        }
        boolean anyDefault = false;
        for (TypedParam p : params) {
            if (p.hasDefault()) {
                anyDefault = true;
                break;
            }
        }
        if (anyDefault && params.size() > MAX_FAST_CTOR_OPT_PARAMS) {
            return null;
        }
        PrimitiveKind[] paramKinds = new PrimitiveKind[params.size()];
        String[] paramDescs = new String[params.size()];
        int optBits = 0;
        int slots = node.singletonBabbleClass ? 1 : 2;
        boolean anyCapturedParam = false;
        for (int i = 0; i < params.size(); i++) {
            TypedParam p = params.get(i);
            if (p.samTarget() != null || tree.lowering().bindingSamTarget(p.binding()) != null) {
                return null;
            }
            if (p.binding() != null) {
                BindingInfo bi = tree.bindingInfo(p.binding());
                if (bi != null && bi.isCaptured()) {
                    anyCapturedParam = true;
                }
            }
            if (p.hasDefault()) {
                optBits |= (1 << i);
            }
            PrimitiveKind pk =
                    p.binding() != null
                            ? tree.lowering().bindingKind(p.binding())
                            : PrimitiveKind.NONE;
            if (pk == PrimitiveKind.NONE && p.type() != null) {
                pk = PrimitiveKind.storageOf(p.type());
            }
            paramKinds[i] = pk;
            if (isPlain && optBits == 0 && !isDelegating) {
                String memberName = node.parameters.get(i);
                paramDescs[i] =
                        node.memberNominalDescriptors.getOrDefault(
                                memberName,
                                org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(pk));
            } else {
                paramDescs[i] =
                        org.babblelang.analysis.model.NominalRefTypes.encodeParamOrReturn(
                                p.type(), pk);
            }
            slots += pk.slots();
        }
        if (optBits != 0) {
            slots += 1;
        }
        // Fast constructors bind parameter vars directly to JVM parameter slots (no cell); for
        // non-plain classes with captured constructor params, generateRootJvmInit publishes
        // hidden fields directly when optBits == 0 and !isDelegating.
        if (anyCapturedParam && (optBits != 0 || isDelegating || hasMutableCapturedParam(params))) {
            return null;
        }
        if (slots > MAX_FAST_CTOR_SLOTS) {
            return null;
        }
        boolean directJvmInit = !isDelegating && optBits == 0;
        return new TypeDescriptor.FastCtor(
                init.ctorIndex(),
                paramKinds,
                optBits,
                isPlain,
                paramDescs,
                isValue,
                directJvmInit,
                node.singletonBabbleClass);
    }

    private boolean hasMutableCapturedParam(List<TypedParam> params) {
        for (TypedParam p : params) {
            if (p.isVar() && p.binding() != null) {
                BindingInfo bi = tree.bindingInfo(p.binding());
                if (bi != null && bi.isCaptured()) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean hasCapturedBinding(List<BindingId> bindings) {
        for (BindingId b : bindings) {
            BindingInfo bi = tree.bindingInfo(b);
            if (bi != null && bi.isCaptured()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPureMethodBodyOnly(TypedTypeDecl decl, TypeDescriptor node) {
        for (TypedExpr stmt : decl.bodyStatements()) {
            if (!(stmt instanceof TypedExpr.LocalDecl def)) {
                return false;
            }
            TypeDescriptor.Member m = node.members.get(def.name());
            if (m == null || !m.isMethod() || !isPureMethodDefValue(def.init())) {
                return false;
            }
        }
        return true;
    }

    private static TypedExpr.CallBabble findDelegatingCall(TypedCallable init) {
        if (init.isPrimaryConstructor() || !(init.body() instanceof TypedExpr.Block blk)) {
            return null;
        }
        for (TypedExpr stmt : blk.statements()) {
            if (stmt instanceof TypedExpr.CallBabble cb && cb.isDelegatingThis()) {
                return cb;
            }
        }
        return null;
    }

    private static boolean hasSpreadArg(List<TypedExpr.CallArg> args) {
        for (TypedExpr.CallArg arg : args) {
            if (arg.isSpread()) {
                return true;
            }
        }
        return false;
    }

    private static boolean anyDefaultReferencesThis(TypedTypeDecl decl) {
        for (TypedCallable init : decl.inits()) {
            for (TypedParam p : init.params()) {
                if (p.defaultValue() != null && exprReferencesThis(p.defaultValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean exprReferencesThis(TypedExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof TypedExpr.ThisRef
                || expr instanceof TypedExpr.SuperRef
                || expr instanceof TypedExpr.CallSuper) {
            return true;
        }
        boolean[] found = {false};
        TypedTreeWalk.forEachChild(
                expr,
                child -> {
                    if (!found[0] && exprReferencesThis(child)) {
                        found[0] = true;
                    }
                });
        return found[0];
    }

    private static boolean isPureMethodDefValue(TypedExpr expr) {
        if (expr instanceof TypedExpr.Lambda) {
            return true;
        }
        if (expr instanceof TypedExpr.OverloadLiteral ov) {
            for (TypedExpr alt : ov.alternatives()) {
                if (!(alt instanceof TypedExpr.Lambda)) {
                    return false;
                }
            }
            return !ov.alternatives().isEmpty();
        }
        return false;
    }

    public void publishTypeHierarchies() {
        for (TypedTypeDecl decl : tree.types()) {
            if (decl.isInterface()) {
                LoweringTargets.TypeHierarchyInfo info =
                        buildTypeHierarchyInfo(decl.typeDescriptor());
                tree.lowering().setTypeHierarchy(decl.typeNodeId(), info);
                hierarchySink.accept(decl.typeNodeId(), info);
            }
        }
        for (TypedTypeDecl decl : tree.types()) {
            if (!decl.isInterface()) {
                LoweringTargets.TypeHierarchyInfo info =
                        buildTypeHierarchyInfo(decl.typeDescriptor());
                tree.lowering().setTypeHierarchy(decl.typeNodeId(), info);
                hierarchySink.accept(decl.typeNodeId(), info);
            }
        }
    }

    private LoweringTargets.TypeHierarchyInfo buildTypeHierarchyInfo(TypeDescriptor node) {
        Set<LoweringTargets.ParentRef> seenDirect = new LinkedHashSet<>();
        for (Object parent : node.parents) {
            if (parent instanceof TypeDescriptor tn) {
                seenDirect.add(new LoweringTargets.ParentRef(tn.id, null));
            } else if (parent instanceof Class<?> jc) {
                seenDirect.add(new LoweringTargets.ParentRef(null, jc));
            }
        }
        List<LoweringTargets.ParentRef> directParents = List.copyOf(seenDirect);
        Closure closure = closureOf(node);

        Map<String, LoweringTargets.MemberSpec> interfaceMembers = new LinkedHashMap<>();
        Map<String, Integer> javaBridgeOverloads = new LinkedHashMap<>();
        Map<String, Integer> babbleBridgeOverloads = new LinkedHashMap<>();
        if (node.isInterface()) {
            for (TypeDescriptor.Member member : node.members.values()) {
                boolean hasDefault = member.hasFunction;
                Type mt = memberTypeFn.apply(node, member);
                interfaceMembers.put(
                        member.name, buildMemberSpec(member.name, hasDefault, !hasDefault, mt));
            }
        } else {
            Map<String, TypeDescriptor.DefaultProvider> allInterfaceDefaults =
                    collectInterfaceDefaults(node);
            List<TypeVar> vars = typeVarsFn.apply(node);
            InstanceType selfInst =
                    vars.isEmpty()
                            ? new InstanceType(node)
                            : new InstanceType(node, List.copyOf(vars));
            for (OwnerMember om : closure.inheritedInterfaceMembers().values()) {
                TypeDescriptor.Member member = om.member();
                TypeDescriptor.DefaultProvider provider = allInterfaceDefaults.get(member.name);
                boolean hasDefault =
                        member.hasFunction
                                || (provider != null && provider.owner() instanceof TypeDescriptor);
                Type mt = memberTypeFn.apply(om.owner(), member);
                interfaceMembers.put(
                        member.name, buildMemberSpec(member.name, hasDefault, !hasDefault, mt));
                recordBabbleBridgeOverloads(
                        node, selfInst, om.owner(), member, babbleBridgeOverloads);
            }
            recordJavaBridgeOverloads(
                    node,
                    selfInst,
                    closure.ancestorJavaInterfaces(),
                    allInterfaceDefaults,
                    javaBridgeOverloads);
        }
        return new LoweringTargets.TypeHierarchyInfo(
                node.id,
                node.kind,
                node.name,
                directParents,
                closure.ancestorBabbleIds(),
                closure.ancestorJavaInterfaces(),
                Collections.unmodifiableMap(interfaceMembers),
                Collections.unmodifiableMap(javaBridgeOverloads),
                Collections.unmodifiableMap(babbleBridgeOverloads));
    }

    private static Map<String, TypeDescriptor.DefaultProvider> collectInterfaceDefaults(
            TypeDescriptor node) {
        Map<String, TypeDescriptor.DefaultProvider> allInterfaceDefaults = new LinkedHashMap<>();
        for (Object parent : node.parents) {
            if (parent instanceof TypeDescriptor iface && iface.defaults != null) {
                for (TypeDescriptor.DefaultProvider provider : iface.defaults.values()) {
                    allInterfaceDefaults.putIfAbsent(provider.name(), provider);
                }
            }
        }
        return allInterfaceDefaults;
    }

    private void recordBabbleBridgeOverloads(
            TypeDescriptor node,
            InstanceType selfInst,
            TypeDescriptor owner,
            TypeDescriptor.Member member,
            Map<String, Integer> babbleBridgeOverloads) {
        TypeDescriptor.Member ownImpl = node.members.get(member.name);
        if (ownImpl == null
                || ownImpl.isPrivate()
                || !(memberTypeFn.apply(node, ownImpl) instanceof Type.Overloaded implOv)) {
            return;
        }
        Type reqType = substitutedMemberType(selfInst, owner, member);
        if (reqType instanceof FunctionType reqFn) {
            int chosen = OverloadSolver.selectAlternativeForFunction(algebra, implOv, reqFn, false);
            if (chosen >= 0) {
                babbleBridgeOverloads.put(member.name, chosen);
            }
        } else if (reqType instanceof Type.Overloaded reqOv) {
            List<FunctionType> reqAlts = reqOv.alternatives();
            for (int k = 0; k < reqAlts.size(); k++) {
                int chosen =
                        OverloadSolver.selectAlternativeForFunction(
                                algebra, implOv, reqAlts.get(k), false);
                if (chosen >= 0) {
                    babbleBridgeOverloads.put(member.name + "$" + k, chosen);
                }
            }
        }
    }

    private void recordJavaBridgeOverloads(
            TypeDescriptor node,
            InstanceType selfInst,
            Set<Class<?>> allJavaInterfaces,
            Map<String, TypeDescriptor.DefaultProvider> allInterfaceDefaults,
            Map<String, Integer> javaBridgeOverloads) {
        for (Class<?> jc : allJavaInterfaces) {
            Type projected = algebra.projectToJava(selfInst, jc);
            Map<java.lang.reflect.TypeVariable<?>, Type> javaEnv =
                    projected instanceof JavaInstanceType ji
                            ? JavaTypeBridge.javaTypeEnv(jc, ji.typeArguments())
                            : Map.of();
            for (Method jm : jc.getMethods()) {
                if (Modifier.isStatic(jm.getModifiers()) || JavaTypes.isObjectMethod(jm)) {
                    continue;
                }
                String key = jm.getName() + "#" + JvmDescriptors.methodDescriptor(jm);
                if (javaBridgeOverloads.containsKey(key)) {
                    continue;
                }
                Type implType = resolveImplType(node, selfInst, jm.getName(), allInterfaceDefaults);
                if (!(implType instanceof Type.Overloaded ov)) {
                    continue;
                }
                int paramCount = jm.getParameterCount();
                List<Type> javaParamTypes = new ArrayList<>(paramCount);
                List<Type> fallbackParamTypes = new ArrayList<>(paramCount);
                boolean hasFallbackDiff = false;
                for (int i = 0; i < paramCount; i++) {
                    Type pt = JavaTypeBridge.javaExecutableParamType(jm, i, javaEnv);
                    javaParamTypes.add(pt);
                    if (JavaNullability.parameterNullness(jm, i) == Nullness.UNSPECIFIED
                            && Type.containsNull(pt)) {
                        fallbackParamTypes.add(Type.withoutNull(pt));
                        hasFallbackDiff = true;
                    } else {
                        fallbackParamTypes.add(pt);
                    }
                }
                int chosen =
                        OverloadSolver.selectAlternativeForJavaMethod(
                                algebra,
                                ov,
                                jm,
                                javaParamTypes,
                                hasFallbackDiff ? fallbackParamTypes : null);
                if (chosen >= 0) {
                    javaBridgeOverloads.put(key, chosen);
                }
            }
        }
    }

    private Type resolveImplType(
            TypeDescriptor node,
            InstanceType selfInst,
            String memberName,
            Map<String, TypeDescriptor.DefaultProvider> allInterfaceDefaults) {
        TypeDescriptor.Member ownImpl = node.members.get(memberName);
        if (ownImpl != null && !ownImpl.isPrivate()) {
            return memberTypeFn.apply(node, ownImpl);
        }
        TypeDescriptor.DefaultProvider provider = allInterfaceDefaults.get(memberName);
        if (provider != null && provider.owner() instanceof TypeDescriptor owner) {
            TypeDescriptor.Member defMember = owner.members.get(memberName);
            if (defMember != null) {
                return substitutedMemberType(selfInst, owner, defMember);
            }
        }
        return null;
    }

    private static LoweringTargets.MemberSpec buildMemberSpec(
            String name, boolean hasDefault, boolean required, Type mt) {
        if (mt instanceof FunctionType fn) {
            LoweringTargets.FunctionSignature sig = uninstantiatedSignature(fn);
            LoweringTargets.UnboxedCompanionSpec companion = buildUnboxedCompanionSpec(fn, sig);
            return new LoweringTargets.MemberSpec(
                    name, hasDefault, required, true, sig, List.of(), List.of(), companion);
        }
        if (mt instanceof Type.Overloaded ov) {
            List<LoweringTargets.FunctionSignature> sigs =
                    new ArrayList<>(ov.alternatives().size());
            List<String> keys = new ArrayList<>(ov.alternatives().size());
            for (FunctionType alt : ov.alternatives()) {
                LoweringTargets.FunctionSignature sig = uninstantiatedSignature(alt);
                if (sig == null) {
                    return new LoweringTargets.MemberSpec(name, hasDefault, required, false, null);
                }
                sigs.add(sig);
                keys.add(OverloadSolver.signatureKey(alt));
            }
            return new LoweringTargets.MemberSpec(
                    name, hasDefault, required, false, null, List.copyOf(sigs), List.copyOf(keys));
        }
        return new LoweringTargets.MemberSpec(name, hasDefault, required, false, null);
    }

    private static LoweringTargets.UnboxedCompanionSpec buildUnboxedCompanionSpec(
            FunctionType fn, LoweringTargets.FunctionSignature sig) {
        if (fn == null
                || sig == null
                || sig.hasOptionalMask()
                || sig.restIndex() >= 0
                || !fn.typeParameters().isEmpty()
                || fn.parameters().isEmpty()) {
            return null;
        }
        List<CallableParam> params = fn.parameters();
        LoweringTargets.UnboxParamLayout[] layouts =
                new LoweringTargets.UnboxParamLayout[params.size()];
        boolean anyUnboxed = false;
        int flatCount = 0;
        for (int i = 0; i < params.size(); i++) {
            LoweringTargets.UnboxParamLayout layout = unboxLayoutForParam(params.get(i));
            layouts[i] = layout;
            if (layout != null) {
                anyUnboxed = true;
                flatCount += layout.fieldCount();
            } else {
                flatCount++;
            }
        }
        if (!anyUnboxed || flatCount > 16) {
            return null;
        }
        PrimitiveKind[] flatKinds = new PrimitiveKind[flatCount];
        String[] flatDescs = new String[flatCount];
        Type[] flatTypes = new Type[flatCount];
        int slots = 1; // this
        int cursor = 0;
        for (int i = 0; i < params.size(); i++) {
            LoweringTargets.UnboxParamLayout layout = layouts[i];
            if (layout != null) {
                for (int f = 0; f < layout.fieldCount(); f++) {
                    PrimitiveKind fk = layout.fieldKinds()[f];
                    flatKinds[cursor] = fk;
                    flatDescs[cursor] =
                            org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(fk);
                    slots += fk.slots();
                    cursor++;
                }
            } else {
                PrimitiveKind pk = sig.parameterKinds()[i];
                flatKinds[cursor] = pk;
                flatDescs[cursor] = sig.parameterJvmDescriptor(i);
                flatTypes[cursor] = params.get(i).type();
                slots += pk.slots();
                cursor++;
            }
        }
        if (slots > 200) {
            return null;
        }
        LoweringTargets.FunctionSignature flatSig =
                new LoweringTargets.FunctionSignature(
                                flatKinds,
                                sig.returnKind(),
                                0,
                                -1,
                                flatDescs,
                                sig.returnJvmDescriptor())
                        .withFlagSets(flatTypes, fn.result());
        return new LoweringTargets.UnboxedCompanionSpec(layouts, flatSig);
    }

    private static LoweringTargets.UnboxParamLayout unboxLayoutForParam(CallableParam param) {
        if (param.optional() || param.rest()) {
            return null;
        }
        Type pt = param.type();
        if (pt == null || Type.containsNull(pt) || !(pt instanceof InstanceType inst)) {
            return null;
        }
        if (!inst.typeArguments().isEmpty()) {
            return null;
        }
        TypeDescriptor rec = inst.descriptor();
        if (rec == null
                || rec.kind != ClassShape.Kind.VALUE_CLASS
                || !rec.staticTopLevel
                || !rec.fastRecord
                || rec.fastCtors.isEmpty()) {
            return null;
        }
        TypeDescriptor.FastCtor fc = rec.fastCtors.get(0);
        if (fc == null || !fc.plain()) {
            return null;
        }
        int n = fc.paramKinds().length;
        if (n < 1 || n > 6 || rec.parameters.size() != n || rec.parameterMembers.size() != n) {
            return null;
        }
        PrimitiveKind[] fieldKinds = fc.paramKinds();
        for (int f = 0; f < n; f++) {
            if (fieldKinds[f] == null || !fieldKinds[f].isPrimitive()) {
                return null;
            }
        }
        String[] fieldNames = rec.parameters.toArray(new String[0]);
        int[] memberIndices = new int[n];
        for (int f = 0; f < n; f++) {
            memberIndices[f] = rec.parameterMembers.get(f);
        }
        return new LoweringTargets.UnboxParamLayout(
                rec.id,
                fieldKinds,
                fieldNames,
                memberIndices,
                fc.optionalBits() != 0,
                rec.singletonBabbleClass);
    }

    private static void collectJavaInterfaces(Class<?> javaIface, Set<Class<?>> out) {
        if (javaIface == null || !javaIface.isInterface() || !out.add(javaIface)) {
            return;
        }
        for (Class<?> parent : javaIface.getInterfaces()) {
            collectJavaInterfaces(parent, out);
        }
    }

    public static LoweringTargets.FunctionSignature uninstantiatedSignature(FunctionType fn) {
        if (fn == null) {
            return null;
        }
        List<CallableParam> params = fn.parameters();
        if (params.size() > LoweringTargets.FunctionSignature.MAX_TYPED_SLOTS) {
            return null;
        }
        PrimitiveKind[] paramKinds = new PrimitiveKind[params.size()];
        String[] paramDescs = new String[params.size()];
        boolean[] optionalParams = new boolean[params.size()];
        int slots = 0;
        int optionalParamBits = 0;
        int optCount = 0;
        long constBorrowedBits = 0L;
        for (int i = 0; i < params.size(); i++) {
            CallableParam p = params.get(i);
            if (!p.rest()
                    && i < 64
                    && p.capability() == org.babblelang.analysis.model.Capability.CONST_BORROWED) {
                constBorrowedBits |= (1L << i);
            }
            Type pt = p.type();
            PrimitiveKind pk =
                    (p.rest() || pt instanceof TypeVar)
                            ? PrimitiveKind.NONE
                            : PrimitiveKind.storageOf(pt);
            paramKinds[i] = pk;
            paramDescs[i] =
                    (p.rest() || pt instanceof TypeVar)
                            ? org.babblelang.analysis.model.NominalRefTypes.OBJECT_DESC
                            : org.babblelang.analysis.model.NominalRefTypes.encodeParamOrReturn(
                                    pt, pk);
            slots += pk.slots();
            if (p.optional()) {
                optionalParams[i] = true;
                optCount++;
                if (i < 32) {
                    optionalParamBits |= (1 << i);
                }
            }
        }
        if (optCount > LoweringTargets.FunctionSignature.MAX_OPTIONAL_MASK_PARAMS) {
            return null;
        }
        if (optCount > 0) {
            slots += optCount <= 32 ? 1 : 2;
        }
        if (slots > LoweringTargets.FunctionSignature.MAX_TYPED_SLOTS) {
            return null;
        }
        Type rt = fn.result();
        PrimitiveKind rk = rt instanceof TypeVar ? PrimitiveKind.NONE : PrimitiveKind.storageOf(rt);
        String retDesc =
                rt instanceof TypeVar
                        ? org.babblelang.analysis.model.NominalRefTypes.OBJECT_DESC
                        : org.babblelang.analysis.model.NominalRefTypes.encodeParamOrReturn(rt, rk);
        return new LoweringTargets.FunctionSignature(
                        paramKinds,
                        rk,
                        optionalParamBits,
                        fn.restIndex(),
                        paramDescs,
                        retDesc,
                        optionalParams)
                .withFlagSets(params.stream().map(CallableParam::type).toArray(Type[]::new), rt)
                .withConstBorrowedParamBits(constBorrowedBits);
    }

    private record FoundInterfaceWithType(OwnerMember found, Type substitutedType) {}

    public LoweringTargets.InterfaceCallTarget deriveZeroArgInterfaceTarget(
            InstanceType inst, String memberName) {
        if (inst == null || !inst.descriptor().isInterface()) {
            return null;
        }
        return buildInterfaceCallTarget(
                findDeclaringInterfaceMember(inst.descriptor(), memberName), 0);
    }

    public LoweringTargets.InterfaceCallTarget resolveInterfaceCallTarget(
            Type recv, String memberName, int expectedArity) {
        return buildInterfaceCallTarget(
                findDeclaringInterfaceOnType(recv, memberName), expectedArity);
    }

    public LoweringTargets.InterfaceCallTarget resolveOverloadedInterfaceCallTarget(
            Type recvType,
            String memberName,
            int resolvedAltIndex,
            FunctionType alt,
            int expectedArity) {
        FoundInterfaceWithType best = findBestInterfaceMember(recvType, memberName);
        if (best == null) {
            return null;
        }
        OwnerMember found = best.found();
        Type mt = memberTypeFn.apply(found.owner(), found.member());
        if (!(mt instanceof Type.Overloaded rawIfaceOv)) {
            return null;
        }
        Type.Overloaded substOv =
                best.substitutedType() instanceof Type.Overloaded so ? so : rawIfaceOv;
        int ifaceAltIdx =
                (recvType instanceof InstanceType ri && ri.descriptor() == found.owner())
                        ? resolvedAltIndex
                        : OverloadSolver.selectAlternativeForFunction(algebra, substOv, alt, false);
        if (ifaceAltIdx < 0 || ifaceAltIdx >= rawIfaceOv.alternatives().size()) {
            return null;
        }
        LoweringTargets.FunctionSignature ifaceSig =
                uninstantiatedSignature(rawIfaceOv.alternatives().get(ifaceAltIdx));
        if (ifaceSig == null || expectedArity != ifaceSig.parameterKinds().length) {
            return null;
        }
        return new LoweringTargets.InterfaceCallTarget(
                found.owner().id, found.member().name + "$" + ifaceAltIdx, ifaceSig, true);
    }

    private LoweringTargets.InterfaceCallTarget buildInterfaceCallTarget(
            OwnerMember found, int expectedArity) {
        if (found == null) {
            return null;
        }
        Type mt = memberTypeFn.apply(found.owner(), found.member());
        if (!(mt instanceof FunctionType uninstFn)
                || uninstFn.parameters().size() != expectedArity) {
            return null;
        }
        LoweringTargets.FunctionSignature sig = uninstantiatedSignature(uninstFn);
        if (sig == null) {
            return null;
        }
        return new LoweringTargets.InterfaceCallTarget(
                found.owner().id, found.member().name, sig, true);
    }

    private OwnerMember findDeclaringInterfaceOnType(Type recv, String memberName) {
        FoundInterfaceWithType best = findBestInterfaceMember(recv, memberName);
        return best != null ? best.found() : null;
    }

    private FoundInterfaceWithType findBestInterfaceMember(Type recv, String memberName) {
        while (recv instanceof TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            recv = tv.bound();
        }
        if (recv instanceof InstanceType recvInst && recvInst.descriptor().isInterface()) {
            OwnerMember found = findDeclaringInterfaceMember(recvInst.descriptor(), memberName);
            if (found == null) {
                return null;
            }
            Type subType = substitutedMemberType(recvInst, found.owner(), found.member());
            return new FoundInterfaceWithType(found, subType);
        }
        if (recv instanceof IntersectionType inter) {
            FoundInterfaceWithType best = null;
            for (Type member : inter.members()) {
                FoundInterfaceWithType cand = findBestInterfaceMember(member, memberName);
                if (cand == null) {
                    continue;
                }
                if (best == null) {
                    best = cand;
                } else if (!cand.substitutedType().equals(best.substitutedType())
                        && algebra.assignable(cand.substitutedType(), best.substitutedType())
                        && !algebra.assignable(best.substitutedType(), cand.substitutedType())) {
                    best = cand;
                }
            }
            return best;
        }
        return null;
    }
}
