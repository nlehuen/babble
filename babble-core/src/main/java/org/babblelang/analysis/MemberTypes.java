package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleParser;

/**
 * Member resolution: the type of {@code receiver.name} read or assigned, on instances (with their
 * type arguments and inherited defaults), classes, modules, and Java classes, objects and arrays,
 * reporting what the runtime would refuse ({@code No such member}, {@code is private}, {@code Not a
 * scope}).
 */
final class MemberTypes {
    private static final EffectSet ARRAY_SIZE_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);
    private static final EffectSet ARRAY_READ_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);
    private static final EffectSet ARRAY_PROTOCOL_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);
    private static final EffectSet ARRAY_SET_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC), true, true, false, true);

    private final TypeChecker checker;

    MemberTypes(TypeChecker checker) {
        this.checker = checker;
    }

    record ResolvedMember(
            TypeDescriptor owner, TypeDescriptor.Member member, Map<Type.TypeVar, Type> env) {}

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
    Type member(
            Type receiver,
            String name,
            boolean own,
            ParserRuleContext at,
            ParserRuleContext receiverExpression) {
        return member(receiver, name, own, at, receiverExpression.getText(), receiverExpression);
    }

    /** {@code receiver.name}, read, given the receiver's source text. */
    Type member(
            Type receiver, String name, boolean own, ParserRuleContext at, String receiverText) {
        return member(receiver, name, own, at, receiverText, null);
    }

    private Type member(
            Type receiver,
            String name,
            boolean own,
            ParserRuleContext at,
            String receiverText,
            ParserRuleContext receiverExpr) {
        if (receiver == Type.NOTHING) {
            // Never evaluated: the receiver never yields a value (nothing is the bottom type).
            return Type.NOTHING;
        }
        if (TypeChecker.isUnresolved(receiver)) {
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
        if (receiver instanceof Type.TypeVar tv) {
            if (tv.bound() != null && tv.bound() != Type.ERROR) {
                return member(tv.bound(), name, own, at, receiverText);
            }
            checker.warn("Not a scope: " + receiverText, at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.Intersection intersection) {
            return intersectionMember(intersection, name, own, at, receiverText);
        }
        if (receiver instanceof Type.Instance instance) {
            ResolvedMember resolved = findMember(instance, name);
            if (resolved != null) {
                if (resolved.member().isPrivate() && !own) {
                    checker.warn(name + " is private", at);
                    return Type.ERROR;
                }
                Type rawMember = checker.memberType(resolved.owner(), resolved.member());
                Type substituted = checker.algebra.substitute(rawMember, resolved.env());
                Type capApplied = applyGenericMemberParamCaps(rawMember, substituted, instance);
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
                if (member instanceof Type.JavaMethod jm && !cc.typeArguments().isEmpty()) {
                    return new Type.JavaMethod(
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
            if (member instanceof Type.JavaMethod jm && !value.typeArguments().isEmpty()) {
                return new Type.JavaMethod(
                        jm.owner(), jm.typeArguments(), jm.name(), value.typeArguments());
            }
            return member;
        }
        if (receiver instanceof Type.JavaInstance instance) {
            if (instance.type() == org.babblelang.runtime.jvm.Range.class) {
                return rangeMember(instance, name, at);
            }
            Type colCopy = ArrayMemberTypes.collectionCopyMember(instance, name);
            if (colCopy != null) {
                return colCopy;
            }
            Type listSlice = ArrayMemberTypes.listSliceMember(instance, name);
            if (listSlice != null) {
                return listSlice;
            }
            Type mapLookup = ArrayMemberTypes.mapLookupHelperMember(instance, name);
            if (mapLookup != null) {
                return mapLookup;
            }
            if ("at".equals(name)
                    && java.util.List.class.isAssignableFrom(instance.type())
                    && !JavaTypeBridge.hasJavaMethod(instance.type(), "at")) {
                return new Type.JavaMethod(
                        instance.type(),
                        instance.typeArguments(),
                        instance.typeArgCapabilities(),
                        "get",
                        List.of());
            }
            Type mem = javaMember(instance.type(), instance.typeArguments(), name, false, at);
            if (mem instanceof Type.JavaMethod jm && !instance.typeArgCapabilities().isEmpty()) {
                return new Type.JavaMethod(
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
        if (receiver instanceof Type.Tuple tup) {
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
        if (receiver instanceof Type.Array array) {
            if ("length".equals(name)) {
                checker.warn("No such name in " + array + ": length (use size())", at);
                return Type.ERROR;
            }
            switch (name) {
                case "size":
                    return new Type.Function(List.of(), Type.NONNEG_INT, ARRAY_SIZE_EFFECTS);
                case "get", "at":
                    return new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "index", Type.INT, false, false, true, false)),
                            array.element(),
                            ARRAY_READ_EFFECTS);
                case "set":
                    return new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "index", Type.INT, false, false, true, false),
                                    new Type.Parameter(
                                            "value", array.element(), false, false, false, true)),
                            Type.NULL,
                            ARRAY_SET_EFFECTS);
                case "equals":
                    return new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "other", Type.NULLABLE_ANY, false, false, true, false)),
                            Type.BOOL,
                            ARRAY_PROTOCOL_EFFECTS);
                case "hashCode":
                    return new Type.Function(List.of(), Type.INT, ARRAY_PROTOCOL_EFFECTS);
                case "toString":
                    return new Type.Function(List.of(), Type.STRING, ARRAY_PROTOCOL_EFFECTS);
                default:
                    Type bulk = ArrayMemberTypes.arrayBulkOrBinaryMember(array, name);
                    if (bulk != null) {
                        return bulk;
                    }
                    break;
            }
            if (JavaTypeBridge.hasJavaMethod(Object.class, name)) {
                return new Type.JavaMethod(
                        JavaTypeBridge.checkedArrayClass(array), List.of(), name);
            }
            checker.warn("No such name in " + array + ": " + name, at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.Slice slice) {
            if ("length".equals(name)) {
                checker.warn("No such name in " + slice + ": length (use size())", at);
                return Type.ERROR;
            }
            Type m = SliceMemberTypes.sliceMember(slice, name);
            if (m != null) {
                return m;
            }
            checker.warn("No such name in " + slice + ": " + name, at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.FlagSet fs) {
            Type m = FlagSetMemberTypes.flagSetMember(fs, name);
            if (m != null) {
                return m;
            }
            checker.warn("No such member in " + fs + ": " + name, at);
            return Type.ERROR;
        }
        if (receiver instanceof Type.CoreFlagSet cf) {
            return FlagSetMemberTypes.coreFlagSetMember(cf, name, checker, at);
        }
        Type scalarInst = ArrayMemberTypes.scalarInstanceMember(receiver, name);
        if (scalarInst != null) {
            return scalarInst;
        }
        // The remaining primitives, null, functions, any: memberless.
        checker.warn("Not a scope: " + receiverText, at);
        return Type.ERROR;
    }

    static final Set<String> RANGE_MEMBER_NAMES =
            Set.of("start", "end", "inclusive", "isEmpty", "contains", "step", "reversed");

    private Type rangeMember(Type.JavaInstance range, String name, ParserRuleContext at) {
        Type elem = range.typeArguments().isEmpty() ? Type.ANY : range.typeArguments().get(0);
        Type unrefinedElem = Type.unrefined(elem);
        boolean scalar = Type.isNumericScalar(unrefinedElem) || unrefinedElem == Type.CHAR;
        boolean discrete = Type.isDiscreteRangeElement(unrefinedElem);
        boolean nothrowElem = scalar || unrefinedElem == Type.STRING;
        EffectSet pureNothrow = OperatorTypes.PURE_DET_NOTHROW;
        EffectSet pureMayThrow =
                EffectSet.ofInferred(
                        EnumSet.of(
                                Effect.PURE,
                                Effect.HERMETIC,
                                Effect.DETERMINISTIC,
                                Effect.THREADSAFE),
                        false,
                        false,
                        false,
                        true);
        EffectSet elemEffect = nothrowElem ? pureNothrow : pureMayThrow;
        switch (name) {
            case "start", "end":
                // BIP047-D5: endpoint bounds differ from element bounds (e.g. (0..<10).end() == 10,
                // (1..n).end() == -5 when n = -5), so start()/end() return unrefined(elem).
                return new Type.Function(List.of(), unrefinedElem, pureNothrow);
            case "inclusive":
                return new Type.Function(List.of(), Type.BOOL, pureNothrow);
            case "isEmpty":
                return new Type.Function(List.of(), Type.BOOL, elemEffect);
            case "contains":
                return new Type.Function(
                        List.of(
                                new Type.Parameter(
                                        "value", unrefinedElem, false, false, true, false)),
                        Type.BOOL,
                        elemEffect);
            case "step":
                if (!discrete) {
                    checker.warn(
                            "Not iterable: " + TypeDisplay.display(range) + " is not discrete", at);
                    return Type.ERROR;
                }
                Type stepParam = unrefinedElem == Type.LONG ? Type.LONG : Type.INT;
                return new Type.Function(
                        List.of(new Type.Parameter("k", stepParam, false, false, true, false)),
                        range,
                        pureMayThrow);
            case "reversed":
                if (!discrete) {
                    checker.warn(
                            "Not iterable: " + TypeDisplay.display(range) + " is not discrete", at);
                    return Type.ERROR;
                }
                return new Type.Function(List.of(), range, pureNothrow);
            case "iterator":
                if (!discrete) {
                    checker.warn(
                            "Not iterable: " + TypeDisplay.display(range) + " is not discrete", at);
                    return Type.ERROR;
                }
                return new Type.Function(
                        List.of(),
                        new Type.JavaInstance(java.util.Iterator.class, List.of(elem)),
                        pureNothrow);
            case "equals":
                return new Type.Function(
                        List.of(
                                new Type.Parameter(
                                        "other", Type.NULLABLE_ANY, false, false, true, false)),
                        Type.BOOL,
                        elemEffect);
            case "hashCode":
                return new Type.Function(List.of(), Type.INT, elemEffect);
            case "toString":
                return new Type.Function(List.of(), Type.STRING, elemEffect);
            default:
                checker.warn("No such member: " + name, at);
                return Type.ERROR;
        }
    }

    /**
     * A member of {@code A & B} (BIP022-D4): the member of the operands that declare it; two that
     * declare it must agree, one type being a subtype of the other, which is then the member's
     * type. A union operand distributes first.
     */
    private Type intersectionMember(
            Type.Intersection intersection,
            String name,
            boolean own,
            ParserRuleContext at,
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
        if (!(type instanceof Type.JavaMethod jm)) {
            return type;
        }
        List<java.lang.reflect.Method> methods =
                org.babblelang.runtime.jvm.JavaTypes.methods(jm.owner(), jm.name());
        if (methods.isEmpty()) {
            return type;
        }
        Map<java.lang.reflect.TypeVariable<?>, Type> classEnv =
                JavaTypeBridge.javaTypeEnv(jm.owner(), jm.typeArguments());
        List<Type.Function> fns = new ArrayList<>(methods.size());
        EffectChecker ec = checker.effectChecker;
        for (java.lang.reflect.Method m : methods) {
            java.lang.reflect.TypeVariable<?>[] mTps = m.getTypeParameters();
            Map<java.lang.reflect.TypeVariable<?>, Type> env = new HashMap<>(classEnv);
            List<Type.TypeVar> typeVars = new ArrayList<>(mTps.length);
            for (int i = 0; i < mTps.length; i++) {
                Type.TypeVar tv = new Type.TypeVar(null, mTps[i].getName(), i);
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
            List<Type.Parameter> params = new ArrayList<>(gParams.length);
            for (int i = 0; i < gParams.length; i++) {
                Type pType = JavaTypeBridge.javaExecutableParamType(m, i, env);
                params.add(new Type.Parameter("p" + i, pType, false));
            }
            Type retType = JavaTypeBridge.javaMethodResult(m, env, checker.algebra);
            Type.Function fn = new Type.Function(typeVars, params, retType);
            fns.add(ec != null ? ec.javaResolver().applySamJavaEffects(m, fn) : fn);
        }
        return fns.size() == 1 ? fns.get(0) : new Type.Overloaded(fns);
    }

    /** Whether a receiver type has a member, without reporting anything. */
    boolean hasMember(Type operand, String name) {
        if (operand instanceof Type.TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            return hasMember(tv.bound(), name);
        }
        if (operand instanceof Type.Instance instance) {
            return findMember(instance, name) != null || inheritedMember(instance, name) != null;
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
            return "size".equals(name)
                    || "get".equals(name)
                    || "at".equals(name)
                    || "set".equals(name)
                    || "equals".equals(name)
                    || "hashCode".equals(name)
                    || "toString".equals(name)
                    || ArrayMemberTypes.arrayBulkOrBinaryMember(arr, name) != null
                    || JavaTypeBridge.hasJavaMethod(Object.class, name);
        }
        if (operand instanceof Type.Slice slice) {
            return SliceMemberTypes.sliceMember(slice, name) != null;
        }
        if (operand instanceof Type.FlagSet fs) {
            return FlagSetMemberTypes.flagSetMember(fs, name) != null;
        }
        if (ArrayMemberTypes.scalarInstanceMember(operand, name) != null) {
            return true;
        }
        if (operand instanceof Type.JavaInstance java) {
            if (java.type() == org.babblelang.runtime.jvm.Range.class) {
                return RANGE_MEMBER_NAMES.contains(name)
                        || "iterator".equals(name)
                        || "equals".equals(name)
                        || "hashCode".equals(name)
                        || "toString".equals(name);
            }
            if (ArrayMemberTypes.collectionCopyMember(java, name) != null
                    || ArrayMemberTypes.listSliceMember(java, name) != null
                    || ArrayMemberTypes.isMapLookupHelperReceiver(java, name)) {
                return true;
            }
            if ("at".equals(name) && java.util.List.class.isAssignableFrom(java.type())) {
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
        return false;
    }

    /**
     * What {@code receiver.name = value} must assign: the member's declared or closed type, or null
     * if inferred locally.
     */
    Type assignedMemberType(Type receiver, String name, boolean own, ParserRuleContext at) {
        while (receiver instanceof Type.TypeVar tv
                && tv.bound() != null
                && tv.bound() != Type.ERROR) {
            receiver = tv.bound();
        }
        TypeDescriptor ownerNode = null;
        TypeDescriptor.Member member = null;
        Map<Type.TypeVar, Type> env = Map.of();
        Type.Instance receiverInstance = null;
        if (receiver instanceof Type.Instance instance) {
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
                || receiver instanceof Type.JavaInstance
                || receiver instanceof Type.Array
                || receiver instanceof Type.Slice
                || receiver instanceof Type.Tensor
                || receiver instanceof Type.CoreTensor
                || TypeChecker.isUnresolved(receiver))) {
            String receiverText =
                    at instanceof BabbleParser.AssignExpressionContext assign
                            ? ScopeAnalysis.assignReceiver(assign).getText()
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
                        && at instanceof BabbleParser.AssignExpressionContext assign
                        && BlockScopes.isInDirectInit(checker.scopeOf(assign))
                        && ownerNode.uninitializedFields.contains(name);
        if (ownerNode != null
                && ownerNode.kind == org.babblelang.common.ClassShape.Kind.VALUE_CLASS
                && receiver instanceof Type.Instance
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
        while (receiver instanceof Type.TypeVar tv
                && tv.bound() != null
                && tv.bound() != Type.ERROR) {
            receiver = tv.bound();
        }
        TypeDescriptor.Member member = null;
        if (receiver instanceof Type.Instance instance) {
            member = findMember(instance.descriptor(), name);
        } else if (receiver instanceof Type.ClassValue value) {
            member = value.descriptor().statics.get(name);
        }
        return member != null && (!member.isPrivate() || own) ? member : null;
    }

    /** A member of a class or object, or for an interface, of it or the interfaces it extends. */
    static TypeDescriptor.Member findMember(TypeDescriptor node, String name) {
        TypeDescriptor.Member member = node.members.get(name);
        if (member != null || !node.isInterface()) {
            return member;
        }
        for (Object parent : node.parents) {
            if (parent instanceof TypeDescriptor parentNode) {
                member = findMember(parentNode, name);
                if (member != null) {
                    return member;
                }
            }
        }
        return null;
    }

    ResolvedMember findMember(Type.Instance instance, String name) {
        TypeDescriptor node = instance.descriptor();
        Map<Type.TypeVar, Type> env = checker.algebra.instanceEnv(instance);
        TypeDescriptor.Member member = node.members.get(name);
        if (member != null || !node.isInterface()) {
            return member != null ? new ResolvedMember(node, member, env) : null;
        }
        for (int i = 0; i < node.parents.size(); i++) {
            Type parent =
                    checker.algebra.substitute(checker.annotator.parentAnnotation(node, i), env);
            if (parent instanceof Type.Instance parentInst) {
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
    Type inheritedMember(Type.Instance instance, String name) {
        TypeDescriptor node = instance.descriptor();
        Map<Type.TypeVar, Type> env = checker.algebra.instanceEnv(instance);
        for (int i = 0; i < node.parents.size(); i++) {
            Type parent =
                    checker.algebra.substitute(checker.annotator.parentAnnotation(node, i), env);
            if (parent instanceof Type.Instance parentInst) {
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
            } else if (parent instanceof Type.JavaInstance javaParent
                    && JavaTypeBridge.hasJavaMethod(javaParent.type(), name)) {
                return new Type.JavaMethod(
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
    Type javaMember(
            Class<?> java,
            List<Type> typeArgs,
            String name,
            boolean onClass,
            ParserRuleContext at) {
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
        if (receiver instanceof Type.Instance instance) {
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
            List<Type.TypeVar> vars = checker.annotator.typeVarsOf(type);
            Type.Instance selfInst =
                    vars.isEmpty()
                            ? new Type.Instance(type.descriptor)
                            : new Type.Instance(type.descriptor, List.copyOf(vars));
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

    private void checkParallelMarkerConformance(TypeNode type, Type.Instance selfInst) {
        if (type.descriptor.requiresSyncTransitive() && !checker.modalKinds.isSync(selfInst)) {
            String bad = checker.modalKinds.firstNonSyncMember(type.descriptor);
            String detail =
                    bad != null
                            ? "member '" + bad + "' is not Sync"
                            : checker.capturesEnclosing(type.descriptor)
                                    ? "captures enclosing state"
                                    : "type parameters must be bounded by Sync";
            checker.warn(type.name + " does not satisfy Sync: " + detail, type.ctx);
            return;
        }
        if (type.descriptor.requiresSendTransitive() && !checker.modalKinds.isSend(selfInst)) {
            String bad = checker.modalKinds.firstNonSendField(type.descriptor);
            String detail =
                    bad != null
                            ? "field '" + bad + "' is not Send"
                            : checker.capturesEnclosing(type.descriptor)
                                    ? "captures enclosing state"
                                    : "type parameters must be bounded by Send";
            checker.warn(type.name + " does not satisfy Send: " + detail, type.ctx);
        }
    }

    private void checkJavaInterfaceOverloads(
            TypeNode type, Type.Instance selfInst, Map<String, TypeChecks.Provider> defaults) {
        Set<Class<?>> javaIfaces = new java.util.LinkedHashSet<>();
        collectJavaInterfaces(type, javaIfaces, Collections.newSetFromMap(new IdentityHashMap<>()));
        if (javaIfaces.isEmpty()) {
            return;
        }
        Set<String> checked = new java.util.HashSet<>();
        for (Class<?> javaIface : javaIfaces) {
            Type projected = checker.algebra.projectToJava(selfInst, javaIface);
            Map<java.lang.reflect.TypeVariable<?>, Type> javaEnv =
                    projected instanceof Type.JavaInstance ji
                            ? JavaTypeBridge.javaTypeEnv(javaIface, ji.typeArguments())
                            : Map.of();
            Map<java.lang.reflect.TypeVariable<?>, org.babblelang.analysis.model.Capability>
                    javaCapEnv =
                            projected instanceof Type.JavaInstance ji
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
                ParserRuleContext errorSite = type.ctx;
                if (impl != null && !impl.isPrivate()) {
                    implType = checker.memberType(type, impl);
                    if (impl.declaration != null) {
                        errorSite = impl.declaration;
                    }
                } else if (type.isEnum() && "compareTo".equals(jm.getName())) {
                    implType =
                            new Type.Function(
                                    List.of(),
                                    List.of(
                                            new Type.Parameter(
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
                            Map<Type.TypeVar, Type> ownerEnv =
                                    projectedOwner instanceof Type.Instance proj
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
                    JavaNullability.Nullness nullness = JavaNullability.parameterNullness(jm, i);
                    if (nullness == JavaNullability.Nullness.UNSPECIFIED && Type.containsNull(pt)) {
                        fallbackParamTypes.add(Type.withoutNull(pt));
                        hasFallbackDiff = true;
                    } else {
                        fallbackParamTypes.add(pt);
                    }
                }
                Type.Function javaFnType = JavaTypeBridge.javaMethodFunctionType(jm, javaEnv);
                Type javaRetType = jm.getReturnType() == void.class ? null : javaFnType.result();
                if (implType instanceof Type.Function implFn) {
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

    private static int[] functionArityRange(Type.Function fn) {
        int min = 0;
        int total = 0;
        boolean hasRest = false;
        for (Type.Parameter p : fn.parameters()) {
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
            Type.Function implFn,
            java.lang.reflect.Method jm,
            Type.Function javaFnType,
            List<Type> javaParamTypes,
            List<Type> fallbackParamTypes,
            Type javaRetType,
            Map<java.lang.reflect.TypeVariable<?>, org.babblelang.analysis.model.Capability>
                    javaCapEnv,
            ParserRuleContext errorSite) {
        if (implFn.parameters().stream().anyMatch(Type.Parameter::unique)) {
            checker.reportTypeMismatch(implFn, javaFnType, errorSite);
            return;
        }
        if (jm.getTypeParameters().length == 0) {
            List<Type.Parameter> params = implFn.parameters();
            int paramCount = jm.getParameterCount();
            java.lang.reflect.Type[] genericParams = jm.getGenericParameterTypes();
            for (int i = 0; i < paramCount; i++) {
                Type.Parameter p =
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
                if (TypeChecker.isUnresolved(expectedParam) || Type.hasTypeVar(expectedParam)) {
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
                    && !TypeChecker.isUnresolved(implFn.result())
                    && !Type.hasTypeVar(implFn.result())
                    && !TypeChecker.isUnresolved(javaRetType)
                    && (erasedObjectReturn
                            || (implFn.result() != Type.ANY
                                    && !implFn.result().equals(Type.NULLABLE_ANY)))) {
                Type effectiveJavaRet = javaRetType;
                if (jm.getReturnType().isArray()
                        && JavaNullability.returnElementNullness(jm)
                                == JavaNullability.Nullness.NULLABLE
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
        for (Object parent : node.parents) {
            if (parent instanceof Class<?> jc) {
                out.add(jc);
            } else if (parent instanceof TypeNode parentNode) {
                collectJavaInterfaces(parentNode, out, seen);
            }
        }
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
            Type.Instance selfInst,
            TypeNode iface,
            Map<String, TypeChecks.Provider> defaults,
            Set<TypeNode> seen) {
        if (!seen.add(iface)) {
            return;
        }
        Type projectedIface = checker.algebra.projectToBabble(selfInst, iface.descriptor);
        if (projectedIface instanceof Type.Instance projInst) {
            DependentRecordChecker.checkInterfaceWhereConformance(
                    checker, type.descriptor, projInst, type.ctx);
        }
        Map<Type.TypeVar, Type> ifaceEnv =
                projectedIface instanceof Type.Instance proj
                        ? checker.algebra.instanceEnv(proj)
                        : Map.of();
        for (TypeNode.Member req : iface.members.values()) {
            if (req.declaration != null
                    && !req.hasFunction()
                    && checker.annotator.declaredType(req.declaration) == null) {
                continue;
            }
            Type required = checker.algebra.substitute(checker.memberType(iface, req), ifaceEnv);
            if (TypeChecker.isUnresolved(required)) {
                continue;
            }
            if (type.isEnum()
                    && required instanceof Type.Function reqFn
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
                Type actual = checker.memberType(type, impl);
                if (!TypeChecker.isUnresolved(actual)
                        && !checker.algebra.subtype(actual, required)) {
                    checker.reportTypeMismatch(actual, required, impl.declaration);
                } else if (!req.isMethod()
                        && !TypeChecker.isUnresolved(actual)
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
                        Map<Type.TypeVar, Type> ownerEnv =
                                projectedOwner instanceof Type.Instance proj
                                        ? checker.algebra.instanceEnv(proj)
                                        : Map.of();
                        Type actual =
                                checker.algebra.substitute(
                                        checker.memberType(owner, defaultMember), ownerEnv);
                        if (!TypeChecker.isUnresolved(actual)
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
    TypeChecker.ForIterableInfo resolveNonNullIterable(Type iterType) {
        if (iterType instanceof Type.TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            return resolveNonNullIterable(tv.bound());
        }
        if (iterType instanceof Type.Intersection intersection) {
            for (Type member : intersection.members()) {
                TypeChecker.ForIterableInfo sub = resolveNonNullIterable(member);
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
                TypeChecker.ForIterableInfo sub = resolveNonNullIterable(member);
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
            return new TypeChecker.ForIterableInfo(
                    kind,
                    null,
                    joinedElem != null ? joinedElem : Type.NULLABLE_ANY,
                    null,
                    null,
                    null,
                    null,
                    null);
        }
        if (iterType instanceof Type.Tuple tup) {
            return new TypeChecker.ForIterableInfo(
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
            return new TypeChecker.ForIterableInfo(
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
            return new TypeChecker.ForIterableInfo(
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
            return new TypeChecker.ForIterableInfo(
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
            return new TypeChecker.ForIterableInfo(
                    LoweringTargets.ForKind.FLAGSET,
                    null,
                    fs.enumType(),
                    null,
                    null,
                    null,
                    null,
                    null);
        }
        if (iterType instanceof Type.JavaInstance ji) {
            if (ji.type() == org.babblelang.runtime.jvm.Range.class) {
                Type elem =
                        ji.typeArguments().isEmpty()
                                ? Type.NULLABLE_ANY
                                : ji.typeArguments().get(0);
                if (Type.isDiscreteRangeElement(elem)) {
                    return new TypeChecker.ForIterableInfo(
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
                return new TypeChecker.ForIterableInfo(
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
                return new TypeChecker.ForIterableInfo(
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
        if (iterType instanceof Type.Instance inst) {
            Type.Function iterFn = resolveBabbleZeroArgMethod(inst, "iterator");
            if (iterFn != null) {
                Type iterRes = iterFn.result();
                if (iterRes != null && !Type.containsNull(iterRes)) {
                    if (iterRes instanceof Type.JavaInstance ji
                            && java.util.Iterator.class.isAssignableFrom(ji.type())) {
                        Type elem = javaIteratorElement(ji, java.util.Iterator.class);
                        return new TypeChecker.ForIterableInfo(
                                LoweringTargets.ForKind.BABBLE_TO_JAVA_ITERABLE,
                                null,
                                elem,
                                inst,
                                null,
                                iterFn,
                                null,
                                null);
                    }
                    if (iterRes instanceof Type.Instance iterInst) {
                        Type.Function hasNextFn = resolveBabbleZeroArgMethod(iterInst, "hasNext");
                        Type.Function nextFn = resolveBabbleZeroArgMethod(iterInst, "next");
                        if (hasNextFn != null
                                && nextFn != null
                                && hasNextFn.result() == Type.BOOL) {
                            return new TypeChecker.ForIterableInfo(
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
            Type.Function hasNextFn = resolveBabbleZeroArgMethod(inst, "hasNext");
            Type.Function nextFn = resolveBabbleZeroArgMethod(inst, "next");
            if (hasNextFn != null && nextFn != null && hasNextFn.result() == Type.BOOL) {
                return new TypeChecker.ForIterableInfo(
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

    private static Type javaIteratorElement(Type.JavaInstance ji, Class<?> rawInterface) {
        Map<java.lang.reflect.TypeVariable<?>, Type> envMap =
                JavaTypeBridge.javaTypeEnv(ji.type(), ji.typeArguments());
        Type elem = envMap.get(rawInterface.getTypeParameters()[0]);
        return elem != null ? elem : Type.NULLABLE_ANY;
    }

    private Type.Function resolveBabbleZeroArgMethod(Type.Instance inst, String name) {
        ResolvedMember resolved = findMember(inst, name);
        if (resolved == null || resolved.member().isPrivate()) {
            return null;
        }
        Type raw = checker.memberType(resolved.owner(), resolved.member());
        if (raw == null || raw == Type.ERROR) {
            return null;
        }
        Type substituted = checker.algebra.substitute(raw, resolved.env());
        if (substituted instanceof Type.Function fn
                && fn.typeParameters().isEmpty()
                && fn.parameters().stream().allMatch(Type.Parameter::optional)) {
            return fn;
        }
        return null;
    }

    private Type applyGenericMemberParamCaps(
            Type rawMember, Type substituted, Type.Instance instance) {
        if (instance.typeArgCapabilities().isEmpty()) {
            return substituted;
        }
        List<Type.TypeVar> classTvs = checker.annotator.typeVarsOf(instance.descriptor());
        if (classTvs.isEmpty()) {
            return substituted;
        }
        Map<Type.TypeVar, org.babblelang.analysis.model.Capability> capEnv = new HashMap<>();
        int count = Math.min(classTvs.size(), instance.typeArgCapabilities().size());
        for (int i = 0; i < count; i++) {
            capEnv.put(classTvs.get(i), instance.typeArgCapabilities().get(i));
        }
        if (rawMember instanceof Type.Function rawFn
                && substituted instanceof Type.Function subFn) {
            return substituteFnParamCaps(rawFn, subFn, capEnv);
        }
        if (rawMember instanceof Type.Overloaded rawOv
                && substituted instanceof Type.Overloaded subOv
                && rawOv.alternatives().size() == subOv.alternatives().size()) {
            List<Type.Function> out = new ArrayList<>(subOv.alternatives().size());
            boolean changed = false;
            for (int i = 0; i < subOv.alternatives().size(); i++) {
                Type.Function orig = subOv.alternatives().get(i);
                Type.Function updated =
                        substituteFnParamCaps(rawOv.alternatives().get(i), orig, capEnv);
                changed |= (updated != orig);
                out.add(updated);
            }
            return changed ? new Type.Overloaded(out) : substituted;
        }
        return substituted;
    }

    private static Type.Function substituteFnParamCaps(
            Type.Function rawFn,
            Type.Function subFn,
            Map<Type.TypeVar, org.babblelang.analysis.model.Capability> capEnv) {
        if (rawFn.parameters().size() != subFn.parameters().size()) {
            return subFn;
        }
        List<Type.Parameter> updated = null;
        for (int i = 0; i < rawFn.parameters().size(); i++) {
            Type.Parameter rp = rawFn.parameters().get(i);
            Type.Parameter sp = subFn.parameters().get(i);
            if (rp.capability() == org.babblelang.analysis.model.Capability.CONST_SHARED
                    && Type.withoutNull(rp.type()) instanceof Type.TypeVar tv) {
                org.babblelang.analysis.model.Capability concreteCap = capEnv.get(tv);
                if (concreteCap != null && concreteCap != sp.capability()) {
                    if (updated == null) {
                        updated = new ArrayList<>(subFn.parameters());
                    }
                    updated.set(
                            i,
                            new Type.Parameter(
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
        return new Type.Function(
                subFn.typeParameters(),
                updated,
                subFn.result(),
                subFn.returnCapability(),
                subFn.effects(),
                subFn.forwardedEffectParams(),
                subFn.capturedCallings());
    }
}
