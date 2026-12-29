package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.EffectChecker;
import org.babblelang.analysis.interop.JavaCapabilityEnv;
import org.babblelang.analysis.interop.JavaNullability;
import org.babblelang.analysis.interop.JvmDescriptors;
import org.babblelang.analysis.lowering.LoweringAnalyzer;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.ForIterableInfo;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.JavaMethodType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.analysis.model.OpenCollectionSpec;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.OpenCollectionCapRules;
import org.babblelang.analysis.types.OverloadSolver;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;

/**
 * Member resolution: the type of {@code receiver.name} read or assigned, on instances (with their
 * type arguments and inherited defaults), classes, modules, and Java classes, objects and arrays,
 * reporting what the runtime would refuse ({@code No such member}, {@code is private}, {@code Not a
 * scope}).
 */
final class MemberTypes {
    private final TypeChecker checker;

    MemberTypes(TypeChecker checker) {
        this.checker = checker;
    }

    record ResolvedMember(
            TypeDescriptor owner, TypeDescriptor.Member member, Map<TypeVar, Type> env) {}

    /** Looks up a member on {@code desc} or any of its Babble ancestor descriptors. */
    static TypeDescriptor.Member findDescriptorMember(TypeDescriptor desc, String name) {
        return findDescriptorMemberRec(
                desc, name, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static TypeDescriptor.Member findDescriptorMemberRec(
            TypeDescriptor desc, String name, Set<TypeDescriptor> seen) {
        if (desc == null || !seen.add(desc)) {
            return null;
        }
        TypeDescriptor.Member direct = desc.members.get(name);
        if (direct != null) {
            return direct;
        }
        for (Object p : desc.parents) {
            if (p instanceof TypeDescriptor pd) {
                TypeDescriptor.Member found = findDescriptorMemberRec(pd, name, seen);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** {@code receiver.name}, read. */
    Type member(Type receiver, String name, boolean own, AstNode at, AstNode receiverExpression) {
        return member(
                receiver, name, own, at, AstText.compact(receiverExpression), receiverExpression);
    }

    /** {@code receiver.name}, read, given the receiver's source text. */
    Type member(Type receiver, String name, boolean own, AstNode at, String receiverText) {
        return member(receiver, name, own, at, receiverText, null);
    }

    private Type member(
            Type receiver,
            String name,
            boolean own,
            AstNode at,
            String receiverText,
            AstNode receiverExpr) {
        if (receiver == Type.NOTHING) {
            // Never evaluated: the receiver never yields a value (nothing is the bottom type).
            return Type.NOTHING;
        }
        if (Type.isUnresolved(receiver)) {
            return Type.ERROR;
        }
        if (receiver instanceof Type.Union union) {
            if (Type.containsNull(union)) {
                checker.warn("Not a scope: " + receiverText, at);
                return Type.ERROR;
            }
            List<Type> memberTypes = new ArrayList<>(union.members().size());
            for (Type member : union.members()) {
                Type resolved = member(member, name, own, at, receiverText);
                if (resolved == Type.ERROR) {
                    return Type.ERROR;
                }
                memberTypes.add(resolved);
            }
            return Type.union(memberTypes);
        }
        if (receiver instanceof TypeVar tv) {
            if (tv.bound() != null && tv.bound() != Type.ERROR) {
                return member(tv.bound(), name, own, at, receiverText);
            }
            checker.warn("Not a scope: " + receiverText, at);
            return Type.ERROR;
        }
        if (receiver instanceof IntersectionType intersection) {
            return intersectionMember(intersection, name, own, at, receiverText);
        }
        if (receiver instanceof InstanceType instance) {
            OpenCollectionCapRules.MissingMutConversion roCall =
                    OpenCollectionCapRules.checkDirectChangingCall(instance, name);
            if (roCall != null) {
                checker.warn(roCall.formatMethodCallError(name), at);
                return Type.ERROR;
            }
            ResolvedMember resolved = findMember(instance, name);
            if (resolved != null) {
                if (resolved.member().isPrivate() && !own) {
                    checker.warn(name + " is private", at);
                    return Type.ERROR;
                }
                Type rawMember = checker.memberType(resolved.owner(), resolved.member());
                Type substituted = checker.algebra.substitute(rawMember, resolved.env());
                Type capApplied = applyGenericMemberParamCaps(rawMember, substituted, instance);
                capApplied = maybeAugmentOpenListAdd(instance, name, capApplied);
                return checker.pathDims.projectMemberType(
                        instance, resolved.owner(), capApplied, receiverExpr);
            }
            if (instance.descriptor().isEnum()) {
                if ("toString".equals(name)) {
                    return EnumChecker.builtinToStringType();
                }
                if ("compareTo".equals(name)) {
                    return EnumChecker.builtinCompareToType(instance.descriptor());
                }
            }
            Type inherited = inheritedMember(instance, name);
            if (inherited != null) {
                return inherited;
            }
            Type openHelper = openCollectionHelperMember(instance, name);
            if (openHelper != null) {
                return openHelper;
            }
            checker.warn(
                    instance.descriptor().isEnum()
                            ? "No such member: " + name + " on " + instance.descriptor().name
                            : "No such member: " + name,
                    at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.ClassValue value) {
            TypeDescriptor.Member member = value.descriptor().statics.get(name);
            if (member != null) {
                if (member.isPrivate() && !own) {
                    checker.warn(name + " is private", at);
                    return Type.ERROR;
                }
                return checker.memberType(value.descriptor(), member);
            }
            checker.warn(
                    value.descriptor().isEnum()
                            ? "No such member: " + name + " on " + value.descriptor().name
                            : "No such member: " + name,
                    at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.Module module) {
            if (!module.module().isTyped() && module.module().exports().contains(name)) {
                checker.warn(
                        "Missing type: "
                                + name
                                + " (import cycle with "
                                + module.module().name()
                                + ")",
                        at);
                return Type.ERROR;
            }
            // A missing export is TypeChecks' to report.
            Type export = exportType(module.module(), name);
            return export != null ? export : Type.ERROR;
        }
        if (receiver instanceof Type.JavaPackage pkg) {
            String qualified = pkg.name() + "." + name;
            Class<?> java =
                    JavaTypeBridge.loadTopLevel(qualified, checker.pass.hostEffects.classLoader());
            return java != null ? new Type.JavaClassValue(java) : new Type.JavaPackage(qualified);
        }
        if (receiver instanceof Type.CoreCollection cc) {
            if ("array".equals(cc.kind())) {
                if ("of".equals(name)) {
                    if (cc.typeArguments().size() > 1) {
                        return Type.ERROR;
                    }
                    return new Type.ArrayOfFactory(
                            cc.typeArguments().isEmpty() ? null : cc.typeArguments().get(0),
                            cc.typeArgCapabilities().isEmpty()
                                    ? org.babblelang.analysis.model.Capability.CONST_SHARED
                                    : cc.typeArgCapabilities().get(0));
                }
                if ("rows".equals(name)) {
                    if (cc.typeArguments().size() > 1) {
                        return Type.ERROR;
                    }
                    return new Type.SeqMethod(cc, "rows", null);
                }
                checker.warn("No such name in " + receiver + ": " + name, at);
                return Type.ERROR;
            }
            if ("tensor".equals(cc.kind())) {
                Type m = TensorTypes.unappliedTensorMember(cc, name);
                if (m != null) {
                    return m;
                }
                checker.warn("No such member in tensor: " + name, at);
                return Type.ERROR;
            }
            Class<?> javaClass =
                    switch (cc.kind()) {
                        case "list" -> java.util.List.class;
                        case "set" -> java.util.Set.class;
                        case "sortedset" -> java.util.SortedSet.class;
                        case "map" -> java.util.Map.class;
                        case "sortedmap" -> java.util.SortedMap.class;
                        case "entry" -> java.util.Map.Entry.class;
                        default -> null;
                    };
            if (javaClass != null) {
                Type member = javaMember(javaClass, List.of(), name, true, at);
                if (member instanceof JavaMethodType jm && !cc.typeArguments().isEmpty()) {
                    return new JavaMethodType(
                            jm.owner(), jm.typeArguments(), jm.name(), cc.typeArguments());
                }
                return member;
            }
        }
        if (receiver instanceof Type.JavaClassValue value) {
            Class<?> memberClass = JavaTypeBridge.publicMemberClass(value.type(), name);
            if (memberClass != null) {
                return new Type.JavaClassValue(memberClass);
            }
            Type member = javaMember(value.type(), List.of(), name, true, at);
            if (member instanceof JavaMethodType jm && !value.typeArguments().isEmpty()) {
                return new JavaMethodType(
                        jm.owner(), jm.typeArguments(), jm.name(), value.typeArguments());
            }
            return member;
        }
        if (receiver instanceof JavaInstanceType instance) {
            if (instance.type() == org.babblelang.runtime.jvm.Range.class) {
                org.babblelang.analysis.model.CoreOpSpec rSpec =
                        org.babblelang.analysis.model.CoreMemberRegistry.lookupRaw(
                                org.babblelang.analysis.model.CoreTypeFamily.RANGE, name);
                if (rSpec == null) {
                    checker.warn("No such member: " + name, at);
                    return Type.ERROR;
                }
                if (!rSpec.elementFilter().matches(instance)) {
                    checker.warn(
                            "Not iterable: " + TypeDisplay.display(instance) + " is not discrete",
                            at);
                    return Type.ERROR;
                }
                return rSpec.instantiateType(instance);
            }
            if (!JavaTypeBridge.hasJavaMethod(instance.type(), name)) {
                org.babblelang.analysis.model.CoreOpSpec colSpec =
                        org.babblelang.analysis.model.CoreMemberRegistry.lookup(instance, name);
                if (colSpec != null) {
                    if (colSpec.id().isMapLookupHelper()) {
                        boolean fill =
                                colSpec.id()
                                                == org.babblelang.analysis.model.CoreOpId
                                                        .MAP_GET_OR_FILL
                                        || colSpec.id()
                                                == org.babblelang.analysis.model.CoreOpId
                                                        .SORTED_MAP_GET_OR_FILL;
                        return colSpec.instantiateType(
                                instance, JavaCapabilityEnv.mapLookupContext(instance, fill));
                    }
                    return colSpec.instantiateType(instance);
                }
            }
            Type mem = javaMember(instance.type(), instance.typeArguments(), name, false, at);
            if (mem instanceof JavaMethodType jm && !instance.typeArgCapabilities().isEmpty()) {
                return new JavaMethodType(
                        jm.owner(),
                        jm.typeArguments(),
                        instance.typeArgCapabilities(),
                        jm.name(),
                        jm.methodTypeArguments());
            }
            return mem;
        }
        if (receiver == Type.STRING) {
            return javaMember(String.class, List.of(), name, false, at);
        }
        if (receiver instanceof TupleType tup) {
            return TupleTypeChecker.tupleMember(checker, tup, name, at);
        }
        if (receiver instanceof Type.Tensor tensor) {
            Type m = TensorTypes.tensorMember(tensor, name);
            if (m != null) {
                return m;
            }
            checker.warn("No such member in " + tensor + ": " + name, at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.CoreTensor ct) {
            Type m = TensorTypes.coreTensorMember(ct, name);
            if (m != null) {
                return m;
            }
            checker.warn("No such member in " + ct + ": " + name, at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.TensorBuilder tb) {
            Type m = TensorTypes.builderMember(tb, name);
            if (m != null) {
                return m;
            }
            checker.warn("No such member in " + tb + ": " + name, at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.CoreArray ca) {
            Type m = ArraySliceCallTyping.coreArrayMember(ca, name);
            if (m != null) {
                return m;
            }
            checker.warn("No such name in " + ca + ": " + name, at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.Array array) {
            if ("length".equals(name)) {
                checker.warn("No such name in " + array + ": length (use size())", at);
                return Type.ERROR;
            }
            Type seqMem = ArraySliceCallTyping.seqMember(array, name);
            if (seqMem != null) {
                return seqMem;
            }
            if (array.isRank1()) {
                Type core =
                        org.babblelang.analysis.model.CoreMemberRegistry.memberType(array, name);
                if (core != null) {
                    return core;
                }
                if (JavaTypeBridge.hasJavaMethod(Object.class, name)) {
                    return new JavaMethodType(
                            JavaTypeBridge.checkedArrayClass(array), List.of(), name);
                }
            }
            checker.warn("No such name in " + array + ": " + name, at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.Slice slice) {
            if ("length".equals(name)) {
                checker.warn("No such name in " + slice + ": length (use size())", at);
                return Type.ERROR;
            }
            Type seqMem = ArraySliceCallTyping.seqMember(slice, name);
            if (seqMem != null) {
                return seqMem;
            }
            if (slice.isRank1()) {
                Type m = org.babblelang.analysis.model.CoreMemberRegistry.memberType(slice, name);
                if (m != null) {
                    return m;
                }
            }
            checker.warn("No such name in " + slice + ": " + name, at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.FlagSet fs) {
            Type m = org.babblelang.analysis.model.CoreMemberRegistry.memberType(fs, name);
            if (m != null) {
                return m;
            }
            checker.warn("No such member in " + fs + ": " + name, at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.CoreFlagSet cf) {
            if (cf.enumType() == null) {
                checker.warn(
                        "flagset requires an enum type argument: write (flagset of E)." + name, at);
                return Type.ERROR;
            }
            Type m = org.babblelang.analysis.model.CoreMemberRegistry.memberType(cf, name);
            if (m != null) {
                return m;
            }
            checker.warn("No such member in " + cf + ": " + name, at);
            return Type.ERROR;
        }
        Type scalarInst =
                org.babblelang.analysis.model.CoreMemberRegistry.memberType(receiver, name);
        if (scalarInst != null) {
            return scalarInst;
        }
        // The remaining primitives, null, functions, any: memberless.
        checker.warn("Not a scope: " + receiverText, at);
        return Type.ERROR;
    }

    /**
     * A member of {@code A & B} (BIP022-D4): the member of the operands that declare it; two that
     * declare it must agree, one type being a subtype of the other, which is then the member's
     * type. A union operand distributes first.
     */
    private Type intersectionMember(
            IntersectionType intersection,
            String name,
            boolean own,
            AstNode at,
            String receiverText) {
        Type distributed = TypeAlgebra.distribute(intersection);
        if (distributed != intersection) {
            return member(distributed, name, own, at, receiverText);
        }
        Type found = null;
        Type foundSig = null;
        for (Type operand : intersection.members()) {
            if (!hasMember(operand, name)) {
                continue;
            }
            Type type = member(operand, name, own, at, receiverText);
            if (type == Type.ERROR) {
                return Type.ERROR;
            }
            Type typeSig = memberSignatureType(type);
            if (found == null) {
                found = type;
                foundSig = typeSig;
            } else if (!typeSig.equals(foundSig)) {
                if (checker.algebra.assignable(typeSig, foundSig)) {
                    if (!checker.algebra.assignable(foundSig, typeSig)) {
                        found = type;
                        foundSig = typeSig;
                    }
                } else if (!checker.algebra.assignable(foundSig, typeSig)) {
                    checker.warn("Conflicting member " + name + " in " + intersection, at);
                    return Type.ERROR;
                }
            }
        }
        if (found == null) {
            checker.warn("No such member: " + name, at);
            return Type.ERROR;
        }
        return found;
    }

    private Type memberSignatureType(Type type) {
        if (!(type instanceof JavaMethodType jm)) {
            return type;
        }
        List<java.lang.reflect.Method> methods =
                org.babblelang.runtime.jvm.JavaTypes.methods(jm.owner(), jm.name());
        if (methods.isEmpty()) {
            return type;
        }
        Map<java.lang.reflect.TypeVariable<?>, Type> classEnv =
                JavaTypeBridge.javaTypeEnv(jm.owner(), jm.typeArguments());
        List<FunctionType> fns = new ArrayList<>(methods.size());
        EffectChecker ec = checker.effectChecker;
        for (java.lang.reflect.Method m : methods) {
            java.lang.reflect.TypeVariable<?>[] mTps = m.getTypeParameters();
            Map<java.lang.reflect.TypeVariable<?>, Type> env = new HashMap<>(classEnv);
            List<TypeVar> typeVars = new ArrayList<>(mTps.length);
            for (int i = 0; i < mTps.length; i++) {
                TypeVar tv = new TypeVar(null, mTps[i].getName(), i);
                typeVars.add(tv);
                env.put(mTps[i], tv);
            }
            for (int i = 0; i < mTps.length; i++) {
                Type bound = JavaTypeBridge.translateTypeVarBounds(mTps[i], env);
                if (bound != Type.NULLABLE_ANY) {
                    typeVars.get(i).setBound(bound);
                }
            }
            java.lang.reflect.Type[] gParams = m.getGenericParameterTypes();
            List<CallableParam> params = new ArrayList<>(gParams.length);
            for (int i = 0; i < gParams.length; i++) {
                Type pType = JavaTypeBridge.javaExecutableParamType(m, i, env);
                params.add(new CallableParam("p" + i, pType, false));
            }
            Type retType = JavaTypeBridge.javaMethodResult(m, env, checker.algebra);
            FunctionType fn = new FunctionType(typeVars, params, retType);
            fns.add(ec != null ? ec.javaResolver().applySamJavaEffects(m, fn) : fn);
        }
        return fns.size() == 1 ? fns.get(0) : new Type.Overloaded(fns);
    }

    /** Whether a receiver type has a member, without reporting anything. */
    boolean hasMember(Type operand, String name) {
        if (operand instanceof TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            return hasMember(tv.bound(), name);
        }
        if (operand instanceof InstanceType instance) {
            return findMember(instance, name) != null
                    || inheritedMember(instance, name) != null
                    || openCollectionHelperMember(instance, name) != null;
        }
        if (operand instanceof Type.ClassValue cv) {
            return cv.descriptor().statics.containsKey(name);
        }
        if (operand instanceof Type.Module mod) {
            return mod.module().exports().contains(name);
        }
        if (operand == Type.STRING) {
            return JavaTypeBridge.hasJavaMethod(String.class, name);
        }
        if (operand instanceof Type.Array arr) {
            return ArraySliceCallTyping.seqMember(arr, name) != null
                    || (arr.isRank1()
                            && (org.babblelang.analysis.model.CoreMemberRegistry.lookup(arr, name)
                                            != null
                                    || JavaTypeBridge.hasJavaMethod(Object.class, name)));
        }
        if (operand instanceof Type.Slice slice) {
            return ArraySliceCallTyping.seqMember(slice, name) != null
                    || (slice.isRank1()
                            && org.babblelang.analysis.model.CoreMemberRegistry.lookup(slice, name)
                                    != null);
        }
        if (operand instanceof Type.FlagSet fs) {
            return org.babblelang.analysis.model.CoreMemberRegistry.lookup(fs, name) != null;
        }
        if (operand instanceof JavaInstanceType java) {
            if (java.type() == org.babblelang.runtime.jvm.Range.class) {
                return org.babblelang.analysis.model.CoreMemberRegistry.lookupRaw(
                                org.babblelang.analysis.model.CoreTypeFamily.RANGE, name)
                        != null;
            }
            if (org.babblelang.analysis.model.CoreMemberRegistry.lookup(java, name) != null) {
                return true;
            }
            if (JavaTypeBridge.hasJavaMethod(java.type(), name)) {
                return true;
            }
            try {
                return java.type().getField(name) != null;
            } catch (NoSuchFieldException e) {
                return false;
            }
        }
        return org.babblelang.analysis.model.CoreMemberRegistry.lookup(operand, name) != null;
    }

    /**
     * What {@code receiver.name = value} must assign: the member's declared or closed type, or null
     * if inferred locally.
     */
    Type assignedMemberType(Type receiver, String name, boolean own, AstNode at) {
        while (receiver instanceof TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            receiver = tv.bound();
        }
        TypeDescriptor ownerNode = null;
        TypeDescriptor.Member member = null;
        Map<TypeVar, Type> env = Map.of();
        InstanceType receiverInstance = null;
        if (receiver instanceof InstanceType instance) {
            receiverInstance = instance;
            ResolvedMember resolved = findMember(instance, name);
            if (resolved != null) {
                ownerNode = resolved.owner();
                member = resolved.member();
                env = resolved.env();
            } else if (inheritedMember(instance, name) != null) {
                checker.warn("Cannot assign method: " + name, at);
            } else {
                checker.warn("No such member: " + name, at);
            }
        } else if (receiver instanceof Type.ClassValue value) {
            ownerNode = value.descriptor();
            member = value.descriptor().statics.get(name);
            if (member == null) {
                checker.warn("No such member: " + name, at);
            }
        } else if (receiver instanceof Type.FlagSet || receiver instanceof Type.CoreFlagSet) {
            checker.warn("Cannot assign to flagset member: " + name, at);
            return null;
        } else if (!(receiver instanceof Type.Module
                || receiver instanceof Type.JavaPackage
                || receiver instanceof Type.JavaClassValue
                || receiver instanceof JavaInstanceType
                || receiver instanceof Type.Array
                || receiver instanceof Type.Slice
                || receiver instanceof Type.Tensor
                || receiver instanceof Type.CoreTensor
                || receiver instanceof Type.CoreArray
                || Type.isUnresolved(receiver))) {
            String receiverText =
                    at instanceof AstExpr.Assign assign
                            ? AstText.compact(ScopeAnalysis.assignReceiver(assign))
                            : name;
            checker.warn("Not a scope: " + receiverText, at);
        }
        if (member == null) {
            return null;
        }
        if (member.isPrivate() && !own) {
            checker.warn(name + " is private", at);
            return null;
        }
        if (member.isMethod()) {
            checker.warn("Cannot assign method: " + name, at);
            return null;
        }
        boolean allowInitWrite =
                own
                        && ownerNode != null
                        && at instanceof AstExpr.Assign assign
                        && BlockScopes.isInDirectInit(checker.scopeOf(assign))
                        && ownerNode.uninitializedFields.contains(name);
        if (ownerNode != null
                && ownerNode.kind == org.babblelang.common.ClassShape.Kind.VALUE_CLASS
                && receiver instanceof InstanceType
                && !allowInitWrite) {
            checker.warn("Value members are read-only: " + name, at);
            return null;
        }
        if (!member.isMutable() && !allowInitWrite) {
            checker.warn("Cannot assign to def member: " + name, at);
            return null;
        }
        TypeNode astOwner = checker.pass.typeNode(ownerNode);
        TypeNode.Member astMember =
                astOwner != null
                        ? (receiver instanceof Type.ClassValue
                                ? astOwner.statics.get(name)
                                : astOwner.members.get(name))
                        : null;
        if (astMember == null
                || !checker.isLocal(astMember.declaration)
                || (!checker.inFile(astMember.declaration) && checker.pass.session != null)) {
            Type closed = checker.memberType(ownerNode, member);
            return closed == Type.ERROR ? null : checker.algebra.substitute(closed, env);
        }
        if (ScopeAnalysis.isParamDecl(astMember.declaration)) {
            Type type = checker.typeOfDeclaration(astMember.declaration);
            return type == Type.ERROR ? null : checker.algebra.substitute(type, env);
        }
        if (member.hasFunction) {
            return checker.algebra.substitute(checker.memberType(ownerNode, member), env);
        }
        Type declared = checker.annotator.declaredType(astMember.declaration);
        if (declared != null) {
            return checker.algebra.substitute(declared, env);
        }
        if (receiverInstance != null
                && !receiverInstance.descriptor().typeParameters.isEmpty()
                && !own) {
            Type closed = checker.memberType(ownerNode, member);
            if (closed != Type.ERROR && Type.hasTypeVar(closed)) {
                return checker.algebra.substitute(closed, env);
            }
        }
        return null;
    }

    static TypeDescriptor.Member assignedBabbleMember(Type receiver, String name, boolean own) {
        while (receiver instanceof TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            receiver = tv.bound();
        }
        TypeDescriptor.Member member = null;
        if (receiver instanceof InstanceType instance) {
            member = findMember(instance.descriptor(), name);
        } else if (receiver instanceof Type.ClassValue value) {
            member = value.descriptor().statics.get(name);
        }
        return member != null && (!member.isPrivate() || own) ? member : null;
    }

    /** A member of a class or object, or for an interface, of it or the interfaces it extends. */
    static TypeDescriptor.Member findMember(TypeDescriptor node, String name) {
        return node.findMember(name);
    }

    ResolvedMember findMember(InstanceType instance, String name) {
        TypeDescriptor node = instance.descriptor();
        Map<TypeVar, Type> env = checker.algebra.instanceEnv(instance);
        TypeDescriptor.Member member = node.members.get(name);
        if (member != null || !node.isInterface()) {
            return member != null ? new ResolvedMember(node, member, env) : null;
        }
        for (int i = 0; i < node.parents.size(); i++) {
            Type parent =
                    checker.algebra.substitute(checker.annotator.parentAnnotation(node, i), env);
            if (parent instanceof InstanceType parentInst) {
                ResolvedMember found = findMember(parentInst, name);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * A member the class or interface gets from what it implements or extends: a Babble default, or
     * any method of a Java interface. Null when there is none.
     */
    Type inheritedMember(InstanceType instance, String name) {
        TypeDescriptor node = instance.descriptor();
        Map<TypeVar, Type> env = checker.algebra.instanceEnv(instance);
        for (int i = 0; i < node.parents.size(); i++) {
            Type parent =
                    checker.algebra.substitute(checker.annotator.parentAnnotation(node, i), env);
            if (parent instanceof InstanceType parentInst) {
                TypeDescriptor.Member member = parentInst.descriptor().members.get(name);
                if (member != null && (member.hasFunction || node.isInterface())) {
                    return checker.algebra.substitute(
                            checker.memberType(parentInst.descriptor(), member),
                            checker.algebra.instanceEnv(parentInst));
                }
                Type inherited = inheritedMember(parentInst, name);
                if (inherited != null) {
                    return inherited;
                }
            } else if (parent instanceof JavaInstanceType javaParent
                    && JavaTypeBridge.hasJavaMethod(javaParent.type(), name)) {
                return new JavaMethodType(
                        javaParent.type(),
                        javaParent.typeArguments(),
                        javaParent.typeArgCapabilities(),
                        name,
                        List.of());
            }
        }
        return null;
    }

    /**
     * The type of a module's export: from its published descriptor. Null when the module doesn't
     * export the name; error when its file can't be typed (a cycle).
     */
    static Type exportType(ModuleDescriptor module, String name) {
        if (!module.exports().contains(name)) {
            return null;
        }
        if (!module.isTyped()) {
            return Type.ERROR;
        }
        Type t = module.exportedType(name);
        return t != null ? t : Type.ERROR;
    }

    /** A method or field of a Java class or object, through {@link JavaTypeBridge#javaMember}. */
    Type javaMember(Class<?> java, List<Type> typeArgs, String name, boolean onClass, AstNode at) {
        JavaTypeBridge.JavaMember found =
                JavaTypeBridge.javaMember(java, typeArgs, name, onClass, checker.algebra);
        if (found.error() != null) {
            checker.warn(found.error(), at);
            return Type.ERROR;
        }
        if (found.checked()) {
            String desc = LoweringAnalyzer.descriptor(found.type());
            if (desc != null) {
                checker.walk.callChecks.put(at, desc);
            }
        }
        return found.type();
    }

    static TypeDescriptor.Member targetMember(Type receiver, String name) {
        if (receiver instanceof InstanceType instance) {
            return findMember(instance.descriptor(), name);
        }
        if (receiver instanceof Type.ClassValue value) {
            return value.descriptor().statics.get(name);
        }
        return null;
    }

    /**
     * Checks each class, object, and extending interface against all ancestor Babble and Java
     * interface member types.
     */
    void checkInterfaces() {
        for (TypeNode type : checker.pass.types) {
            List<TypeVar> vars = checker.annotator.typeVarsOf(type);
            InstanceType selfInst =
                    vars.isEmpty()
                            ? new InstanceType(type.descriptor)
                            : new InstanceType(type.descriptor, List.copyOf(vars));
            if (!type.isInterface()) {
                checkParallelMarkerConformance(type, selfInst);
            }
            if (type.parents.isEmpty()) {
                continue;
            }
            Map<String, TypeChecks.Provider> defaults = inheritedDefaults(type);
            Set<TypeNode> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Object parent : type.parents) {
                if (parent instanceof TypeNode iface) {
                    checkInterfaceConformance(type, selfInst, iface, defaults, seen);
                }
            }
            if (!type.isInterface()) {
                checkJavaInterfaceOverloads(type, selfInst, defaults);
            }
        }
    }

    private void checkParallelMarkerConformance(TypeNode type, InstanceType selfInst) {
        if (type.descriptor.requiresSyncTransitive() && !checker.modalKinds.isSync(selfInst)) {
            warnMarker(type, "Sync", "", null);
            return;
        }
        if (type.descriptor.requiresSendTransitive() && !checker.modalKinds.isSend(selfInst)) {
            warnMarker(type, "Send", "", null);
            return;
        }
        // An axiom can declare a Java interface Send or Sync: it holds for the classes implementing
        // it too, because their instances are passed as the interface.
        Set<Class<?>> javaIfaces = new java.util.LinkedHashSet<>();
        collectJavaInterfaces(type, javaIfaces, Collections.newSetFromMap(new IdentityHashMap<>()));
        for (Class<?> javaIface : javaIfaces) {
            Type view = checker.algebra.projectToJava(selfInst, javaIface);
            if (view == null) {
                continue;
            }
            OpenCollectionSpec openSpec = OpenCollectionSpec.byJavaInterface(javaIface);
            boolean viaOpen =
                    openSpec != null
                            && type.descriptor.allOpenCollectionSpecs().stream()
                                    .anyMatch(s -> s.isSubSpecOf(openSpec))
                            && !hasDirectRawJavaInterface(
                                    type,
                                    javaIface,
                                    Collections.newSetFromMap(new IdentityHashMap<>()));
            String declaredBy =
                    ", declared by " + (viaOpen ? openSpec.keyword : javaIface.getCanonicalName());
            if (!checker.modalKinds.isSyncWhenever(selfInst, view)) {
                warnMarker(type, "Sync", declaredBy, view);
                return;
            }
            if (!checker.modalKinds.isSendWhenever(selfInst, view)) {
                warnMarker(type, "Send", declaredBy, view);
                return;
            }
        }
    }

    private void warnMarker(TypeNode type, String marker, String declaredBy, Type view) {
        boolean sync = "Sync".equals(marker);
        String bad =
                sync
                        ? checker.modalKinds.firstNonSyncMember(type.descriptor, view)
                        : checker.modalKinds.firstNonSendField(type.descriptor, view);
        String detail =
                bad != null
                        ? (sync ? "member '" : "field '") + bad + "' is not " + marker
                        : checker.capturesEnclosing(type.descriptor)
                                ? "captures enclosing state"
                                : "type parameters must be bounded by " + marker;
        checker.warn(
                type.name + " does not satisfy " + marker + declaredBy + ": " + detail, type.ctx);
    }

    private void checkJavaInterfaceOverloads(
            TypeNode type, InstanceType selfInst, Map<String, TypeChecks.Provider> defaults) {
        Set<Class<?>> javaIfaces = new java.util.LinkedHashSet<>();
        collectRawJavaInterfaces(
                type, javaIfaces, Collections.newSetFromMap(new IdentityHashMap<>()));
        if (javaIfaces.isEmpty()) {
            return;
        }
        Set<String> checked = new java.util.HashSet<>();
        for (Class<?> javaIface : javaIfaces) {
            Type projected = checker.algebra.projectToJava(selfInst, javaIface);
            Map<java.lang.reflect.TypeVariable<?>, Type> javaEnv =
                    projected instanceof JavaInstanceType ji
                            ? JavaTypeBridge.javaTypeEnv(javaIface, ji.typeArguments())
                            : Map.of();
            Map<java.lang.reflect.TypeVariable<?>, org.babblelang.analysis.model.Capability>
                    javaCapEnv =
                            projected instanceof JavaInstanceType ji
                                    ? JavaCapabilityEnv.build(javaIface, ji.typeArgCapabilities())
                                    : Map.of();
            for (java.lang.reflect.Method jm :
                    org.babblelang.runtime.jvm.JavaTypes.abstractMethods(javaIface)) {
                String sigKey = jm.getName() + "#" + JvmDescriptors.methodDescriptor(jm);
                if (!checked.add(sigKey)) {
                    continue;
                }
                TypeNode.Member impl = type.members.get(jm.getName());
                Type implType = null;
                String ownerName = type.name;
                AstNode errorSite = type.ctx;
                if (impl != null && !impl.isPrivate()) {
                    implType =
                            maybeAugmentOpenListAdd(
                                    selfInst, jm.getName(), checker.memberType(type, impl));
                    if (impl.declaration != null) {
                        errorSite = impl.declaration;
                    }
                } else if (type.isEnum() && "compareTo".equals(jm.getName())) {
                    implType =
                            new FunctionType(
                                    List.of(),
                                    List.of(
                                            new CallableParam(
                                                    "other",
                                                    selfInst,
                                                    false,
                                                    false,
                                                    false,
                                                    org.babblelang.analysis.model.Capability
                                                            .CONST_SHARED)),
                                    Type.INT,
                                    org.babblelang.analysis.model.Capability.CONST_SHARED,
                                    EnumChecker.PURE_NOTHROW_TERMINATING,
                                    Set.of(),
                                    Set.of());
                } else if (type.isEnum() && "toString".equals(jm.getName())) {
                    continue;
                } else {
                    TypeChecks.Provider provider = defaults.get(jm.getName());
                    if (provider != null && provider.owner() instanceof TypeNode owner) {
                        TypeNode.Member defMember = owner.members.get(jm.getName());
                        if (defMember != null) {
                            Type projectedOwner =
                                    checker.algebra.projectToBabble(selfInst, owner.descriptor);
                            Map<TypeVar, Type> ownerEnv =
                                    projectedOwner instanceof InstanceType proj
                                            ? checker.algebra.instanceEnv(proj)
                                            : Map.of();
                            implType =
                                    checker.algebra.substitute(
                                            checker.memberType(owner, defMember), ownerEnv);
                            ownerName = owner.name;
                        }
                    }
                }
                int paramCount = jm.getParameterCount();
                List<Type> javaParamTypes = new ArrayList<>(paramCount);
                List<Type> fallbackParamTypes = new ArrayList<>(paramCount);
                boolean hasFallbackDiff = false;
                for (int i = 0; i < paramCount; i++) {
                    Type pt = JavaTypeBridge.javaExecutableParamType(jm, i, javaEnv);
                    javaParamTypes.add(pt);
                    Nullness nullness = JavaNullability.parameterNullness(jm, i);
                    if (nullness == Nullness.UNSPECIFIED && Type.containsNull(pt)) {
                        fallbackParamTypes.add(Type.withoutNull(pt));
                        hasFallbackDiff = true;
                    } else {
                        fallbackParamTypes.add(pt);
                    }
                }
                FunctionType javaFnType = JavaTypeBridge.javaMethodFunctionType(jm, javaEnv);
                Type javaRetType = jm.getReturnType() == void.class ? null : javaFnType.result();
                if (implType instanceof FunctionType implFn) {
                    int[] range = functionArityRange(implFn);
                    if (paramCount >= range[0] && paramCount <= range[1]) {
                        checkJavaImplFunctionMatches(
                                implFn,
                                jm,
                                javaFnType,
                                javaParamTypes,
                                fallbackParamTypes,
                                javaRetType,
                                javaCapEnv,
                                errorSite);
                    }
                    continue;
                }
                if (!(implType instanceof Type.Overloaded ov)) {
                    continue;
                }
                int chosen =
                        OverloadSolver.selectAlternativeForJavaMethod(
                                checker.algebra,
                                ov,
                                jm,
                                javaParamTypes,
                                hasFallbackDiff ? fallbackParamTypes : null);
                if (chosen < 0) {
                    checker.warn(
                            ownerName
                                    + "."
                                    + jm.getName()
                                    + " has no alternative for "
                                    + OverloadSolver.javaMethodSignature(jm),
                            errorSite);
                } else {
                    checkJavaImplFunctionMatches(
                            ov.alternatives().get(chosen),
                            jm,
                            javaFnType,
                            javaParamTypes,
                            fallbackParamTypes,
                            javaRetType,
                            javaCapEnv,
                            errorSite);
                }
            }
        }
    }

    private static int[] functionArityRange(FunctionType fn) {
        int min = 0;
        int total = 0;
        boolean hasRest = false;
        for (CallableParam p : fn.parameters()) {
            if (p.rest()) {
                hasRest = true;
            } else {
                total++;
                if (!p.optional()) {
                    min++;
                }
            }
        }
        return new int[] {min, hasRest ? Integer.MAX_VALUE : total};
    }

    private void checkJavaImplFunctionMatches(
            FunctionType implFn,
            java.lang.reflect.Method jm,
            FunctionType javaFnType,
            List<Type> javaParamTypes,
            List<Type> fallbackParamTypes,
            Type javaRetType,
            Map<java.lang.reflect.TypeVariable<?>, org.babblelang.analysis.model.Capability>
                    javaCapEnv,
            AstNode errorSite) {
        if (implFn.parameters().stream().anyMatch(CallableParam::unique)) {
            checker.reportTypeMismatch(implFn, javaFnType, errorSite);
            return;
        }
        if (jm.getTypeParameters().length == 0) {
            List<CallableParam> params = implFn.parameters();
            int paramCount = jm.getParameterCount();
            java.lang.reflect.Type[] genericParams = jm.getGenericParameterTypes();
            for (int i = 0; i < paramCount; i++) {
                CallableParam p =
                        i < params.size()
                                ? params.get(i)
                                : (!params.isEmpty() && params.get(params.size() - 1).rest()
                                        ? params.get(params.size() - 1)
                                        : null);
                if (p == null) {
                    break;
                }
                if (p.mut() && !javaCapEnv.isEmpty() && i < genericParams.length) {
                    org.babblelang.analysis.model.Capability ifaceCap =
                            JavaCapabilityEnv.capOf(genericParams[i], javaCapEnv);
                    if (ifaceCap != null && !ifaceCap.isMut()) {
                        checker.warn(
                                "Type error: parameter "
                                        + p.name()
                                        + " cannot be mut when implementing "
                                        + jm.getDeclaringClass().getSimpleName()
                                        + "."
                                        + jm.getName(),
                                errorSite);
                        return;
                    }
                }
                Type expectedParam = p.type();
                if (p.rest() && jm.isVarArgs()) {
                    expectedParam = new Type.Array(expectedParam);
                }
                if (Type.isUnresolved(expectedParam) || Type.hasTypeVar(expectedParam)) {
                    continue;
                }
                boolean borrowOk = p.borrow() && !p.mut();
                Type jp = javaParamTypes.get(i);
                Type fp = fallbackParamTypes.get(i);
                boolean ok =
                        checker.algebra.relate(
                                        jp,
                                        expectedParam,
                                        TypeAlgebra.RelateMode.ASSIGNABLE,
                                        null,
                                        borrowOk,
                                        !p.mut())
                                || (!fp.equals(jp)
                                        && checker.algebra.relate(
                                                fp,
                                                expectedParam,
                                                TypeAlgebra.RelateMode.ASSIGNABLE,
                                                null,
                                                borrowOk,
                                                !p.mut()));
                if (!ok) {
                    checker.reportTypeMismatch(implFn, javaFnType, errorSite);
                    return;
                }
            }
            boolean erasedObjectReturn =
                    jm.getReturnType() == Object.class
                            && javaRetType != null
                            && javaRetType != Type.ANY
                            && !javaRetType.equals(Type.NULLABLE_ANY);
            if (javaRetType != null
                    && !Type.isUnresolved(implFn.result())
                    && !Type.hasTypeVar(implFn.result())
                    && !Type.isUnresolved(javaRetType)
                    && (erasedObjectReturn
                            || (implFn.result() != Type.ANY
                                    && !implFn.result().equals(Type.NULLABLE_ANY)))) {
                Type effectiveJavaRet = javaRetType;
                if (jm.getReturnType().isArray()
                        && JavaNullability.returnElementNullness(jm) == Nullness.NULLABLE
                        && Type.withoutNull(effectiveJavaRet) instanceof Type.Array arr) {
                    Type nullableArr = new Type.Array(Type.nullable(arr.element()));
                    effectiveJavaRet =
                            Type.containsNull(effectiveJavaRet)
                                    ? Type.nullable(nullableArr)
                                    : nullableArr;
                }
                if (!checker.algebra.relate(
                        implFn.result(),
                        effectiveJavaRet,
                        TypeAlgebra.RelateMode.ASSIGNABLE,
                        null,
                        false,
                        true)) {
                    checker.reportTypeMismatch(implFn, javaFnType, errorSite);
                }
            }
        }
    }

    private static void collectJavaInterfaces(
            TypeNode node, Set<Class<?>> out, Set<TypeNode> seen) {
        if (!seen.add(node)) {
            return;
        }
        if (node.descriptor.openCollectionSpec != null) {
            out.add(node.descriptor.openCollectionSpec.javaInterface);
        }
        for (Object parent : node.parents) {
            if (parent instanceof Class<?> jc) {
                out.add(jc);
            } else if (parent instanceof TypeNode parentNode) {
                collectJavaInterfaces(parentNode, out, seen);
            }
        }
    }

    private static void collectRawJavaInterfaces(
            TypeNode node, Set<Class<?>> out, Set<TypeNode> seen) {
        if (!seen.add(node)) {
            return;
        }
        for (Object parent : node.parents) {
            if (parent instanceof Class<?> jc) {
                out.add(jc);
            } else if (parent instanceof TypeNode parentNode) {
                collectRawJavaInterfaces(parentNode, out, seen);
            }
        }
    }

    private static boolean hasDirectRawJavaInterface(
            TypeNode node, Class<?> target, Set<TypeNode> seen) {
        if (!seen.add(node)) {
            return false;
        }
        for (Object parent : node.parents) {
            if (parent instanceof Class<?> jc && target.isAssignableFrom(jc)) {
                return true;
            }
            if (parent instanceof TypeNode parentNode
                    && hasDirectRawJavaInterface(parentNode, target, seen)) {
                return true;
            }
        }
        return false;
    }

    private Type maybeAugmentOpenListAdd(InstanceType instance, String name, Type memberType) {
        if (!"add".equals(name)
                || !(memberType instanceof FunctionType twoArgFn)
                || twoArgFn.parameters().size() != 2
                || instance.descriptor().openCollectionSpec != null
                || !instance.descriptor()
                        .allOpenCollectionSpecs()
                        .contains(OpenCollectionSpec.LIST)) {
            return memberType;
        }
        Type inheritedAdd = inheritedMember(instance, "add");
        if (inheritedAdd instanceof Type.Overloaded ov && !ov.alternatives().isEmpty()) {
            FunctionType oneArg = ov.alternatives().getFirst();
            if (oneArg.parameters().size() == 1) {
                return new Type.Overloaded(List.of(oneArg, twoArgFn));
            }
        }
        return memberType;
    }

    private Type openCollectionHelperMember(InstanceType instance, String name) {
        Set<OpenCollectionSpec> specs = instance.descriptor().allOpenCollectionSpecs();
        if (specs.isEmpty()) {
            return null;
        }
        JavaInstanceType projected = projectOpenCollection(instance, specs);
        if (projected == null) {
            return null;
        }
        if (OpenCollectionSpec.LOCKED_OBJECT_METHODS.contains(name)) {
            return JavaTypeBridge.hasJavaMethod(projected.type(), name)
                    ? new JavaMethodType(
                            projected.type(),
                            projected.typeArguments(),
                            projected.typeArgCapabilities(),
                            name,
                            List.of())
                    : new JavaMethodType(Object.class, List.of(), name);
        }
        if ("toArray".equals(name) && java.util.List.class.isAssignableFrom(projected.type())) {
            return new JavaMethodType(
                    java.util.List.class,
                    projected.typeArguments(),
                    projected.typeArgCapabilities(),
                    "toArray",
                    List.of());
        }
        if (!JavaTypeBridge.hasJavaMethod(projected.type(), name)) {
            org.babblelang.analysis.model.CoreOpSpec colSpec =
                    org.babblelang.analysis.model.CoreMemberRegistry.lookup(projected, name);
            if (colSpec != null) {
                if (colSpec.id().isMapLookupHelper()) {
                    boolean fill =
                            colSpec.id() == org.babblelang.analysis.model.CoreOpId.MAP_GET_OR_FILL
                                    || colSpec.id()
                                            == org.babblelang.analysis.model.CoreOpId
                                                    .SORTED_MAP_GET_OR_FILL;
                    return colSpec.instantiateType(
                            projected, JavaCapabilityEnv.mapLookupContext(projected, fill));
                }
                return colSpec.instantiateType(projected);
            }
        }
        return null;
    }

    private JavaInstanceType projectOpenCollection(
            InstanceType instance, Set<OpenCollectionSpec> specs) {
        for (OpenCollectionSpec candidate :
                List.of(
                        OpenCollectionSpec.SORTEDSET,
                        OpenCollectionSpec.SET,
                        OpenCollectionSpec.LIST,
                        OpenCollectionSpec.SORTEDMAP,
                        OpenCollectionSpec.MAP,
                        OpenCollectionSpec.ENTRY)) {
            if (specs.contains(candidate)) {
                Type proj = checker.algebra.projectToJava(instance, candidate.javaInterface);
                if (proj instanceof JavaInstanceType ji) {
                    return ji;
                }
            }
        }
        return null;
    }

    private static Map<String, TypeChecks.Provider> inheritedDefaults(TypeNode type) {
        Map<String, TypeChecks.Provider> result = new LinkedHashMap<>();
        for (Object parent : type.parents) {
            if (parent instanceof TypeNode iface && iface.defaults != null) {
                for (TypeChecks.Provider provider : iface.defaults.values()) {
                    if (!type.members.containsKey(provider.name())) {
                        result.putIfAbsent(provider.name(), provider);
                    }
                }
            }
        }
        return result;
    }

    private void checkInterfaceConformance(
            TypeNode type,
            InstanceType selfInst,
            TypeNode iface,
            Map<String, TypeChecks.Provider> defaults,
            Set<TypeNode> seen) {
        if (!seen.add(iface)) {
            return;
        }
        Type projectedIface = checker.algebra.projectToBabble(selfInst, iface.descriptor);
        if (projectedIface instanceof InstanceType projInst) {
            DependentRecordChecker.checkInterfaceWhereConformance(
                    checker, type.descriptor, projInst, type.ctx);
        }
        Map<TypeVar, Type> ifaceEnv =
                projectedIface instanceof InstanceType proj
                        ? checker.algebra.instanceEnv(proj)
                        : Map.of();
        for (TypeNode.Member req : iface.members.values()) {
            if (req.declaration != null
                    && !req.hasFunction()
                    && checker.annotator.declaredType(req.declaration) == null) {
                continue;
            }
            Type required = checker.algebra.substitute(checker.memberType(iface, req), ifaceEnv);
            if (Type.isUnresolved(required)) {
                continue;
            }
            if (type.isEnum()
                    && required instanceof FunctionType reqFn
                    && reqFn.effects().mutThis()) {
                checker.warn(
                        "Enum cannot implement mut interface method: "
                                + iface.name
                                + "."
                                + req.name,
                        type.ctx);
                continue;
            }
            if (type.isEnum()
                    && type.members.get(req.name) == null
                    && ("toString".equals(req.name) || "compareTo".equals(req.name))) {
                Type builtin =
                        "toString".equals(req.name)
                                ? EnumChecker.builtinToStringType()
                                : EnumChecker.builtinCompareToType(type.descriptor);
                if (!checker.algebra.subtype(builtin, required)) {
                    checker.reportTypeMismatch(builtin, required, type.ctx);
                }
                continue;
            }
            TypeNode.Member impl = type.members.get(req.name);
            if (impl != null) {
                if (impl.isPrivate()) {
                    continue;
                }
                Type actual =
                        maybeAugmentOpenListAdd(selfInst, req.name, checker.memberType(type, impl));
                if (!Type.isUnresolved(actual) && !checker.algebra.subtype(actual, required)) {
                    checker.reportTypeMismatch(actual, required, impl.declaration);
                } else if (!req.isMethod()
                        && !Type.isUnresolved(actual)
                        && !checker.isDeeplyImmutable(required)
                        && impl.descriptor != null
                        && req.descriptor != null) {
                    org.babblelang.analysis.model.Capability reqCap = req.descriptor.capability;
                    org.babblelang.analysis.model.Capability implCap = impl.descriptor.capability;
                    if (reqCap != null && implCap != null && reqCap != implCap) {
                        checker.warn(
                                "Type error: member "
                                        + req.name
                                        + " has capability "
                                        + implCap.display()
                                        + ", expected "
                                        + reqCap.display(),
                                impl.declaration);
                    }
                }
            } else {
                TypeChecks.Provider provider = defaults.get(req.name);
                if (provider != null
                        && provider.owner() instanceof TypeNode owner
                        && (!type.isInterface() || owner != iface)) {
                    TypeNode.Member defaultMember = owner.members.get(req.name);
                    if (defaultMember != null) {
                        Type projectedOwner =
                                checker.algebra.projectToBabble(selfInst, owner.descriptor);
                        Map<TypeVar, Type> ownerEnv =
                                projectedOwner instanceof InstanceType proj
                                        ? checker.algebra.instanceEnv(proj)
                                        : Map.of();
                        Type actual =
                                checker.algebra.substitute(
                                        checker.memberType(owner, defaultMember), ownerEnv);
                        if (!Type.isUnresolved(actual)
                                && !checker.algebra.subtype(actual, required)) {
                            checker.reportTypeMismatch(actual, required, type.ctx);
                        }
                    }
                }
            }
        }
        for (Object parent : iface.parents) {
            if (parent instanceof TypeNode parentIface) {
                checkInterfaceConformance(type, selfInst, parentIface, defaults, seen);
            }
        }
    }

    /**
     * Resolves a non-null iterable/iterator type to its lowering protocol and element type (BIP013,
     * BIP027-I1).
     */
    ForIterableInfo resolveNonNullIterable(Type iterType) {
        if (iterType instanceof TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            return resolveNonNullIterable(tv.bound());
        }
        if (iterType instanceof IntersectionType intersection) {
            for (Type member : intersection.members()) {
                ForIterableInfo sub = resolveNonNullIterable(member);
                if (sub != null) {
                    return sub;
                }
            }
            return null;
        }
        if (iterType instanceof Type.Union union) {
            Type joinedElem = null;
            LoweringTargets.ForKind commonKind = null;
            boolean sameKind = true;
            for (Type member : union.members()) {
                ForIterableInfo sub = resolveNonNullIterable(member);
                if (sub == null) {
                    return null;
                }
                joinedElem =
                        joinedElem == null
                                ? sub.elemType()
                                : checker.algebra.join(joinedElem, sub.elemType());
                if (joinedElem == null) {
                    joinedElem = Type.NULLABLE_ANY;
                }
                if (commonKind == null) {
                    commonKind = sub.kind();
                } else if (commonKind != sub.kind()) {
                    sameKind = false;
                }
            }
            LoweringTargets.ForKind kind =
                    (sameKind
                                    && (commonKind == LoweringTargets.ForKind.JAVA_ITERABLE
                                            || commonKind == LoweringTargets.ForKind.JAVA_ITERATOR))
                            ? commonKind
                            : LoweringTargets.ForKind.DYNAMIC_UNION;
            return new ForIterableInfo(
                    kind,
                    null,
                    joinedElem != null ? joinedElem : Type.NULLABLE_ANY,
                    null,
                    null,
                    null,
                    null,
                    null);
        }
        if (iterType instanceof TupleType tup) {
            return new ForIterableInfo(
                    LoweringTargets.ForKind.JAVA_ITERABLE,
                    null,
                    tup.elementUnion(),
                    null,
                    null,
                    null,
                    null,
                    null);
        }
        if (iterType instanceof Type.Tensor tensor) {
            if (tensor.shape().isScalar()) {
                return null;
            }
            Type elem;
            if (tensor.shape().isFixedRank()) {
                if (tensor.shape().fixedRank() == 1) {
                    elem = tensor.element();
                } else {
                    var rest = tensor.shape().items().subList(1, tensor.shape().items().size());
                    elem =
                            new Type.Tensor(
                                    tensor.element(),
                                    new org.babblelang.analysis.model.TensorShape(rest));
                }
            } else if (!tensor.shape().items().isEmpty()
                    && tensor.shape().items().get(0)
                            instanceof org.babblelang.analysis.model.TensorShape.ShapeItem.Axis) {
                var rest = tensor.shape().items().subList(1, tensor.shape().items().size());
                elem =
                        new Type.Tensor(
                                tensor.element(),
                                new org.babblelang.analysis.model.TensorShape(rest));
            } else {
                elem = Type.ANY;
            }
            return new ForIterableInfo(
                    LoweringTargets.ForKind.JAVA_ITERABLE,
                    null,
                    elem,
                    null,
                    null,
                    null,
                    null,
                    null);
        }
        if (iterType instanceof Type.Array arr) {
            if (!arr.isRank1()) {
                return new ForIterableInfo(
                        LoweringTargets.ForKind.ND_SEQ,
                        null,
                        ArraySliceCallTyping.crossSectionElementType(
                                arr.element(), arr.elementCapability(), arr.shape()),
                        null,
                        null,
                        null,
                        null,
                        null);
            }
            return new ForIterableInfo(
                    LoweringTargets.ForKind.ARRAY,
                    JavaTypeBridge.checkedArrayClass(arr),
                    arr.element(),
                    null,
                    null,
                    null,
                    null,
                    null);
        }
        if (iterType instanceof Type.Slice sl) {
            if (!sl.isRank1()) {
                return new ForIterableInfo(
                        LoweringTargets.ForKind.ND_SEQ,
                        null,
                        ArraySliceCallTyping.crossSectionElementType(
                                sl.element(), sl.elementCapability(), sl.shape()),
                        null,
                        null,
                        null,
                        null,
                        null);
            }
            return new ForIterableInfo(
                    LoweringTargets.ForKind.SLICE,
                    JavaTypeBridge.checkedArrayClass(new Type.Array(sl.element())),
                    sl.element(),
                    null,
                    null,
                    null,
                    null,
                    null);
        }
        if (iterType instanceof Type.FlagSet fs) {
            return new ForIterableInfo(
                    LoweringTargets.ForKind.FLAGSET,
                    null,
                    fs.enumType(),
                    null,
                    null,
                    null,
                    null,
                    null);
        }
        if (iterType instanceof JavaInstanceType ji) {
            if (ji.type() == org.babblelang.runtime.jvm.Range.class) {
                Type elem =
                        ji.typeArguments().isEmpty()
                                ? Type.NULLABLE_ANY
                                : ji.typeArguments().get(0);
                if (Type.isDiscreteRangeElement(elem)) {
                    return new ForIterableInfo(
                            LoweringTargets.ForKind.JAVA_ITERABLE,
                            null,
                            elem,
                            null,
                            null,
                            null,
                            null,
                            null);
                }
                return null;
            }
            if (java.lang.Iterable.class.isAssignableFrom(ji.type())) {
                Type elem = javaIteratorElement(ji, java.lang.Iterable.class);
                return new ForIterableInfo(
                        LoweringTargets.ForKind.JAVA_ITERABLE,
                        null,
                        elem,
                        null,
                        null,
                        null,
                        null,
                        null);
            }
            if (java.util.Iterator.class.isAssignableFrom(ji.type())) {
                Type elem = javaIteratorElement(ji, java.util.Iterator.class);
                return new ForIterableInfo(
                        LoweringTargets.ForKind.JAVA_ITERATOR,
                        null,
                        elem,
                        null,
                        null,
                        null,
                        null,
                        null);
            }
            return null;
        }
        if (iterType instanceof InstanceType inst) {
            FunctionType iterFn = resolveBabbleZeroArgMethod(inst, "iterator");
            if (iterFn != null) {
                Type iterRes = iterFn.result();
                if (iterRes != null && !Type.containsNull(iterRes)) {
                    if (iterRes instanceof JavaInstanceType ji
                            && java.util.Iterator.class.isAssignableFrom(ji.type())) {
                        Type elem = javaIteratorElement(ji, java.util.Iterator.class);
                        return new ForIterableInfo(
                                LoweringTargets.ForKind.BABBLE_TO_JAVA_ITERABLE,
                                null,
                                elem,
                                inst,
                                null,
                                iterFn,
                                null,
                                null);
                    }
                    if (iterRes instanceof InstanceType iterInst) {
                        FunctionType hasNextFn = resolveBabbleZeroArgMethod(iterInst, "hasNext");
                        FunctionType nextFn = resolveBabbleZeroArgMethod(iterInst, "next");
                        if (hasNextFn != null
                                && nextFn != null
                                && hasNextFn.result() == Type.BOOL) {
                            return new ForIterableInfo(
                                    LoweringTargets.ForKind.BABBLE_ITERABLE,
                                    null,
                                    nextFn.result(),
                                    inst,
                                    iterInst,
                                    iterFn,
                                    hasNextFn,
                                    nextFn);
                        }
                    }
                }
            }
            FunctionType hasNextFn = resolveBabbleZeroArgMethod(inst, "hasNext");
            FunctionType nextFn = resolveBabbleZeroArgMethod(inst, "next");
            if (hasNextFn != null && nextFn != null && hasNextFn.result() == Type.BOOL) {
                return new ForIterableInfo(
                        LoweringTargets.ForKind.BABBLE_ITERATOR,
                        null,
                        nextFn.result(),
                        null,
                        inst,
                        null,
                        hasNextFn,
                        nextFn);
            }
            return null;
        }
        return null;
    }

    private static Type javaIteratorElement(JavaInstanceType ji, Class<?> rawInterface) {
        Map<java.lang.reflect.TypeVariable<?>, Type> envMap =
                JavaTypeBridge.javaTypeEnv(ji.type(), ji.typeArguments());
        Type elem = envMap.get(rawInterface.getTypeParameters()[0]);
        return elem != null ? elem : Type.NULLABLE_ANY;
    }

    private FunctionType resolveBabbleZeroArgMethod(InstanceType inst, String name) {
        Type substituted;
        ResolvedMember resolved = findMember(inst, name);
        if (resolved != null) {
            if (resolved.member().isPrivate()) {
                return null;
            }
            Type raw = checker.memberType(resolved.owner(), resolved.member());
            if (raw == null || raw == Type.ERROR) {
                return null;
            }
            substituted = checker.algebra.substitute(raw, resolved.env());
        } else {
            substituted = inheritedMember(inst, name);
        }
        if (substituted instanceof FunctionType fn
                && fn.typeParameters().isEmpty()
                && fn.parameters().stream().allMatch(CallableParam::optional)) {
            return fn;
        }
        return null;
    }

    private Type applyGenericMemberParamCaps(
            Type rawMember, Type substituted, InstanceType instance) {
        if (instance.typeArgCapabilities().isEmpty()) {
            return substituted;
        }
        List<TypeVar> classTvs = checker.annotator.typeVarsOf(instance.descriptor());
        if (classTvs.isEmpty()) {
            return substituted;
        }
        Map<TypeVar, org.babblelang.analysis.model.Capability> capEnv = new HashMap<>();
        int count = Math.min(classTvs.size(), instance.typeArgCapabilities().size());
        for (int i = 0; i < count; i++) {
            capEnv.put(classTvs.get(i), instance.typeArgCapabilities().get(i));
        }
        if (rawMember instanceof FunctionType rawFn && substituted instanceof FunctionType subFn) {
            return substituteFnParamCaps(rawFn, subFn, capEnv);
        }
        if (rawMember instanceof Type.Overloaded rawOv
                && substituted instanceof Type.Overloaded subOv
                && rawOv.alternatives().size() == subOv.alternatives().size()) {
            List<FunctionType> out = new ArrayList<>(subOv.alternatives().size());
            boolean changed = false;
            for (int i = 0; i < subOv.alternatives().size(); i++) {
                FunctionType orig = subOv.alternatives().get(i);
                FunctionType updated =
                        substituteFnParamCaps(rawOv.alternatives().get(i), orig, capEnv);
                changed |= (updated != orig);
                out.add(updated);
            }
            return changed ? new Type.Overloaded(out) : substituted;
        }
        return substituted;
    }

    private static FunctionType substituteFnParamCaps(
            FunctionType rawFn,
            FunctionType subFn,
            Map<TypeVar, org.babblelang.analysis.model.Capability> capEnv) {
        if (rawFn.parameters().size() != subFn.parameters().size()) {
            return subFn;
        }
        List<CallableParam> updated = null;
        for (int i = 0; i < rawFn.parameters().size(); i++) {
            CallableParam rp = rawFn.parameters().get(i);
            CallableParam sp = subFn.parameters().get(i);
            if (rp.capability() == org.babblelang.analysis.model.Capability.CONST_SHARED
                    && Type.withoutNull(rp.type()) instanceof TypeVar tv) {
                org.babblelang.analysis.model.Capability concreteCap = capEnv.get(tv);
                if (concreteCap != null && concreteCap != sp.capability()) {
                    if (updated == null) {
                        updated = new ArrayList<>(subFn.parameters());
                    }
                    updated.set(
                            i,
                            new CallableParam(
                                    sp.name(),
                                    sp.type(),
                                    sp.optional(),
                                    sp.keywordOnly(),
                                    sp.rest(),
                                    concreteCap));
                }
            }
        }
        if (updated == null) {
            return subFn;
        }
        return new FunctionType(
                subFn.typeParameters(),
                updated,
                subFn.result(),
                subFn.returnCapability(),
                subFn.effects(),
                subFn.forwardedEffectParams(),
                subFn.capturedCallings());
    }
}
