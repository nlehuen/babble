package org.babblelang.analysis.types;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.effects.Effect;
import org.babblelang.runtime.jvm.Types;

/**
 * AST-free pure operator, numeric widening/meet, special-form built-in signature, dependent {@code
 * calling} subtyping, and runtime {@link Types} descriptor rules shared across {@code
 * analysis.types}, {@code analysis.effects}, {@code analysis.lowering}, and the AST front-end
 * ({@code BIP098-D3}).
 */
public final class PureOperatorRules {
    private PureOperatorRules() {}

    public static final EffectSet PURE_DET_NOTHROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    false,
                    false,
                    true);

    public static final EffectSet PURE_DET_NOTHROW_UNIQUE =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    false,
                    true,
                    true);

    private static final TypeVar MOVE_TV = new TypeVar(new SymbolId("move"), "T", 0);
    private static final TypeVar FREEZE_TV = new TypeVar(new SymbolId("freeze"), "T", 0);

    public static final FunctionType MOVE_FUNCTION =
            new FunctionType(
                    List.of(MOVE_TV),
                    List.of(
                            new CallableParam(
                                    "value", MOVE_TV, false, false, false, Capability.MUT_UNIQUE)),
                    MOVE_TV,
                    Capability.MUT_UNIQUE,
                    PURE_DET_NOTHROW_UNIQUE,
                    Set.of(),
                    Set.of());

    public static final FunctionType FREEZE_FUNCTION =
            new FunctionType(
                    List.of(FREEZE_TV),
                    List.of(
                            new CallableParam(
                                    "value",
                                    FREEZE_TV,
                                    false,
                                    false,
                                    false,
                                    Capability.MUT_UNIQUE)),
                    FREEZE_TV,
                    Capability.CONST_UNIQUE,
                    PURE_DET_NOTHROW_UNIQUE,
                    Set.of(),
                    Set.of());

    public static final FunctionType DISCARD_FUNCTION =
            new FunctionType(
                    List.of(),
                    List.of(
                            new CallableParam(
                                    "value",
                                    Type.NULLABLE_ANY,
                                    false,
                                    false,
                                    false,
                                    Capability.CONST_BORROWED)),
                    Type.NULL,
                    Capability.CONST_SHARED,
                    PURE_DET_NOTHROW,
                    Set.of(),
                    Set.of());

    public static final FunctionType IMPORT_FUNCTION =
            new FunctionType(List.of(new CallableParam("name", Type.STRING, false)), Type.ANY);

    public static final Type STDOUT_TYPE = new JavaInstanceType(java.io.PrintWriter.class);
    public static final Type ARGS_TYPE =
            new JavaInstanceType(java.util.List.class, List.of(Type.STRING));

    /** Whether a function type is one of Babble's built-in functions. */
    public static boolean isBuiltinFunction(FunctionType fn) {
        return fn == MOVE_FUNCTION
                || fn == FREEZE_FUNCTION
                || fn == DISCARD_FUNCTION
                || fn == IMPORT_FUNCTION
                || JavaInteropPort.current().isBuiltinFunction(fn);
    }

    public static boolean isNumber(Type type) {
        if (type instanceof Type.Union union) {
            return union.members().stream().allMatch(PureOperatorRules::isNumber);
        }
        return Type.isNumericScalar(type);
    }

    public static boolean isNumeric(Type type) {
        if (type instanceof Type.Union union) {
            return union.members().stream().allMatch(PureOperatorRules::isNumeric);
        }
        return Type.isNumericScalar(type)
                || (type instanceof JavaInstanceType instance
                        && Number.class.isAssignableFrom(instance.type()));
    }

    public static boolean isIntegral(Type type) {
        if (type instanceof Type.Union union) {
            return union.members().stream().allMatch(PureOperatorRules::isIntegral);
        }
        if (Type.isIntegralScalar(type)) {
            return true;
        }
        if (type instanceof JavaInstanceType instance) {
            Class<?> c = instance.type();
            return c == Byte.class || c == Short.class || c == Integer.class || c == Long.class;
        }
        return false;
    }

    public static Type numericWideningJoin(Type a, Type b) {
        Type ba = Type.unrefined(Type.withoutNull(a));
        Type bb = Type.unrefined(Type.withoutNull(b));
        if (!Type.isNumericScalar(ba) || !Type.isNumericScalar(bb) || ba == bb) {
            return null;
        }
        Type joined;
        if (Type.isWideningNumeric(ba, bb)) {
            joined = bb;
        } else if (Type.isWideningNumeric(bb, ba)) {
            joined = ba;
        } else {
            return null;
        }
        return (Type.containsNull(a) || Type.containsNull(b)) ? Type.nullable(joined) : joined;
    }

    public static Type.Simple commonRangeNumeric(Type a, Type b) {
        Type ua = Type.unrefined(a);
        Type ub = Type.unrefined(b);
        if (ua == ub && ua instanceof Type.Simple s) {
            return s;
        }
        if (Type.isHalfFloat(ua) || Type.isHalfFloat(ub)) {
            return (ua == Type.DOUBLE || ub == Type.DOUBLE) ? Type.DOUBLE : Type.FLOAT;
        }
        return Type.numericOfRank(Math.max(Type.numericRank(ua), Type.numericRank(ub)));
    }

    public static Type.Simple numericMeet(Type a, Type b) {
        Type ua = Type.unrefined(a);
        Type ub = Type.unrefined(b);
        if (ua == ub && ua instanceof Type.Simple s) {
            return s;
        }
        if (Type.isWideningNumeric(ua, ub) && ua instanceof Type.Simple s) {
            return s;
        }
        if (Type.isWideningNumeric(ub, ua) && ub instanceof Type.Simple s) {
            return s;
        }
        return null;
    }

    public static boolean comparable(Type left, Type right) {
        return comparable(left, right, null);
    }

    public static boolean comparable(Type left, Type right, TypeAlgebra algebra) {
        if (Type.isUnresolved(left) || Type.isUnresolved(right)) {
            return true;
        }
        if (left instanceof TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            return comparable(tv.bound(), right, algebra);
        }
        if (right instanceof TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            return comparable(left, tv.bound(), algebra);
        }
        if (left instanceof Type.Union uLeft) {
            return uLeft.members().stream().allMatch(m -> comparable(m, right, algebra));
        }
        if (right instanceof Type.Union uRight) {
            return uRight.members().stream().allMatch(m -> comparable(left, m, algebra));
        }
        if (isNumeric(left) && isNumeric(right)) {
            return true;
        }
        if (left instanceof TupleType lt && right instanceof TupleType rt) {
            if (algebra != null) {
                if (!TuplePackAlgebra.isComparableTuple(algebra, lt)
                        || !TuplePackAlgebra.isComparableTuple(algebra, rt)) {
                    return false;
                }
            } else {
                for (TupleElem e : lt.elements()) {
                    if (!comparable(e.type(), e.type(), null)) {
                        return false;
                    }
                }
                for (TupleElem e : rt.elements()) {
                    if (!comparable(e.type(), e.type(), null)) {
                        return false;
                    }
                }
            }
            if (lt.isConcrete() && rt.isConcrete()) {
                int min = Math.min(lt.size(), rt.size());
                for (int i = 0; i < min; i++) {
                    if (!comparable(
                            lt.elements().get(i).type(), rt.elements().get(i).type(), algebra)) {
                        return false;
                    }
                }
            } else {
                int fixedMin = Math.min(lt.fixedPrefixCount(), rt.fixedPrefixCount());
                for (int i = 0; i < fixedMin; i++) {
                    if (!comparable(
                            lt.elements().get(i).type(), rt.elements().get(i).type(), algebra)) {
                        return false;
                    }
                }
                for (int i = fixedMin; i < lt.elements().size(); i++) {
                    Type ltElem = tupleElemUpperType(lt.elements().get(i));
                    for (int j = fixedMin; j < rt.elements().size(); j++) {
                        Type rtElem = tupleElemUpperType(rt.elements().get(j));
                        if (!comparable(ltElem, rtElem, algebra)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }
        if (left instanceof TupleType || right instanceof TupleType) {
            return false;
        }
        if (left instanceof InstanceType li
                && right instanceof InstanceType ri
                && li.descriptor().isEnum()
                && ri.descriptor().isEnum()) {
            return li.descriptor() == ri.descriptor();
        }
        Class<?> leftClass = JavaTypeBridge.javaClassOf(left);
        Class<?> rightClass = JavaTypeBridge.javaClassOf(right);
        return leftClass != null
                && rightClass != null
                && Comparable.class.isAssignableFrom(leftClass)
                && leftClass.isAssignableFrom(rightClass);
    }

    private static Type tupleElemUpperType(TupleElem elem) {
        if (elem.spread() && elem.type() instanceof TypeVar tv) {
            return tv.effectiveBound();
        }
        return elem.type();
    }

    public static Type rigidRawArguments(Type target) {
        return switch (target) {
            case InstanceType inst when inst.typeArguments().contains(Type.NULLABLE_ANY) -> {
                List<Type> args = new ArrayList<>(inst.typeArguments());
                TypeDescriptor node = inst.descriptor();
                for (int i = 0; i < args.size(); i++) {
                    if (Type.NULLABLE_ANY.equals(args.get(i)) && i < node.typeParameters.size()) {
                        args.set(
                                i,
                                new TypeVar(node.rawTypeArgOwner, node.typeParameters.get(i), i));
                    }
                }
                yield new InstanceType(node, args, inst.typeArgCapabilities());
            }
            case JavaInstanceType ji when ji.typeArguments().contains(Type.NULLABLE_ANY) -> {
                List<Type> args = new ArrayList<>(ji.typeArguments());
                Type rigid = JavaTypeBridge.rigidRawJavaInstance(ji.type());
                List<Type> rigidArgs =
                        rigid instanceof JavaInstanceType r ? r.typeArguments() : List.of();
                for (int i = 0; i < args.size() && i < rigidArgs.size(); i++) {
                    if (Type.NULLABLE_ANY.equals(args.get(i))) {
                        args.set(i, rigidArgs.get(i));
                    }
                }
                yield new JavaInstanceType(ji.type(), args, ji.typeArgCapabilities());
            }
            case Type.Union u -> {
                List<Type> members = new ArrayList<>(u.members().size());
                for (Type m : u.members()) {
                    members.add(rigidRawArguments(m));
                }
                yield Type.union(members);
            }
            default -> target;
        };
    }

    /**
     * Function subtyping for dependent {@code calling} returns ({@code BIP017-D5}, {@code BIP032}
     * round 29).
     */
    public static boolean dependentCallingsPreserved(FunctionType from, FunctionType to) {
        if (!(to.result() instanceof FunctionType toRes) || toRes.capturedCallings().isEmpty()) {
            return true;
        }
        List<CallableParam> toParams = to.parameters();
        List<CallableParam> fromParams = from.parameters();
        for (int i = 0; i < toParams.size() && i < fromParams.size(); i++) {
            if (!toRes.capturedCallings().contains(toParams.get(i).name())) {
                continue;
            }
            if (from.forwardedEffectParams().contains(i)
                    || !(from.result() instanceof FunctionType fromRes)
                    || !fromRes.capturedCallings().contains(fromParams.get(i).name())) {
                return false;
            }
        }
        return true;
    }

    /** Encodes a static {@link Type} into Babble's runtime {@link Types} descriptor string. */
    public static String runtimeDescriptor(Type type) {
        if (type instanceof BoundedScalarType bs) {
            StringBuilder payload = new StringBuilder().append(bs.base()).append(':');
            IntBounds b = bs.bounds();
            for (int i = 0; i < b.intervalCount(); i++) {
                if (i > 0) {
                    payload.append(';');
                }
                payload.append(b.intervalMin(i)).append("..").append(b.intervalMax(i));
            }
            return "bounded|" + bs + "|" + payload;
        }
        if (Type.isCoreScalar(type) || type == Type.NULL || type == Type.ANY) {
            return type + "|" + type + "|";
        }
        if (type == Type.NULLABLE_ANY || type instanceof TypeVar) {
            return null;
        }
        if (type instanceof Type.Union union) {
            return encodeCompositeDescriptor("union", union, union.members());
        }
        if (type instanceof IntersectionType intersection) {
            return encodeCompositeDescriptor("inter", intersection, intersection.members());
        }
        if (type instanceof FunctionType || type instanceof Type.Overloaded) {
            return "fn|" + type + "|";
        }
        if (type instanceof InstanceType instance) {
            return "babble|" + instance.descriptor().name + "|" + instance.descriptor().id;
        }
        if (type instanceof JavaInstanceType java) {
            return "java|" + java.type().getName() + "|" + java.type().getName();
        }
        if (type instanceof TupleType tup && tup.isConcrete()) {
            StringBuilder payload = new StringBuilder();
            for (TupleElem elem : tup.elements()) {
                String sub = runtimeDescriptor(elem.type());
                if (sub == null) {
                    sub = "nullable_any|any?|";
                }
                if (!payload.isEmpty()) {
                    payload.append(',');
                }
                payload.append(Types.encodeComponent(sub));
            }
            return "tuple|" + tup + "|" + payload;
        }
        if (type instanceof Type.Array array) {
            if (!array.shape().isDefault1D()) {
                return "ndarray|"
                        + array
                        + "|"
                        + encodeSeqShapePayload(array.element(), array.shape());
            }
            return encodeRank1ArrayDescriptor(array);
        }
        if (type instanceof Type.Slice sl) {
            if (!sl.shape().isDefault1D()) {
                return "slice|" + sl + "|#" + encodeSeqShapePayload(sl.element(), sl.shape());
            }
            return "slice|" + sl + "|" + encodeSeqBacking(sl.element());
        }
        if (type instanceof Type.Tensor tensor) {
            String dt = TensorTypeAlgebra.dtypeNameOf(tensor.element());
            String dtStr = dt != null ? dt : "*";
            if (!tensor.shape().isFixedRank()) {
                return "tensor|" + tensor + "|" + dtStr + ":-1:";
            }
            StringBuilder dims = new StringBuilder();
            int rank = tensor.shape().fixedRank();
            for (int i = 0; i < rank; i++) {
                if (i > 0) dims.append(',');
                var ax = (TensorShape.ShapeItem.Axis) tensor.shape().items().get(i);
                var c = DimAlgebra.tryConstEval(ax.dim());
                dims.append(c.isPresent() ? c.getAsLong() : -1);
            }
            return "tensor|" + tensor + "|" + dtStr + ":" + rank + ":" + dims;
        }
        if (type instanceof Type.FlagSet fs) {
            return "flagset|" + fs + "|" + fs.enumDescriptor().id;
        }
        return null;
    }

    private static String encodeRank1ArrayDescriptor(Type.Array array) {
        int dims = 0;
        Type cur = array;
        while (cur instanceof Type.Array a && a.isRank1()) {
            dims++;
            cur = Type.withoutNull(a.element());
        }
        if (cur instanceof InstanceType inst) {
            return "babble_array|" + array + "|" + dims + ":" + inst.descriptor().id;
        }
        return "java|" + array + "|" + JavaTypeBridge.checkedArrayClass(array).getName();
    }

    /**
     * The storage of a shaped array or a slice; empty for a type variable, whose storage may be
     * primitive.
     */
    private static String encodeSeqBacking(Type elem) {
        return Type.withoutNull(elem) instanceof TypeVar
                ? ""
                : Types.encodeComponent(encodeRank1ArrayDescriptor(new Type.Array(elem)));
    }

    private static String encodeSeqShapePayload(Type elem, TensorShape shape) {
        Type base = Type.unrefined(elem);
        int halfKind =
                base == Type.FLOAT16
                        ? org.babblelang.runtime.jvm.Slice.HALF_F16
                        : base == Type.BFLOAT16
                                ? org.babblelang.runtime.jvm.Slice.HALF_BF16
                                : org.babblelang.runtime.jvm.Slice.HALF_NONE;
        String enc1D = encodeSeqBacking(elem);
        if (!shape.isFixedRank()) {
            return "-1::" + halfKind + ":" + enc1D;
        }
        StringBuilder dims = new StringBuilder();
        int rank = shape.fixedRank();
        for (int i = 0; i < rank; i++) {
            if (i > 0) dims.append(',');
            var ax = (TensorShape.ShapeItem.Axis) shape.items().get(i);
            var c = DimAlgebra.tryConstEval(ax.dim());
            dims.append(c.isPresent() ? c.getAsLong() : -1);
        }
        return rank + ":" + dims + ":" + halfKind + ":" + enc1D;
    }

    private static String encodeCompositeDescriptor(
            String tag, Type composite, List<Type> members) {
        StringBuilder payload = new StringBuilder();
        for (Type member : members) {
            String sub = runtimeDescriptor(member);
            if (sub == null) {
                return null;
            }
            if (!payload.isEmpty()) {
                payload.append(',');
            }
            payload.append(Types.encodeComponent(sub));
        }
        return tag + "|" + composite + "|" + payload;
    }

    public static boolean isListSliceReceiver(Type recvType) {
        return recvType instanceof JavaInstanceType ji
                && org.babblelang.analysis.model.CoreMemberRegistry.lookup(ji, "slice") != null
                && !JavaTypeBridge.hasJavaMethod(ji.type(), "slice");
    }

    public static String collectionCopyKind(Type recvType) {
        if (!(recvType instanceof JavaInstanceType ji)
                || JavaTypeBridge.hasJavaMethod(ji.type(), "copy")) {
            return null;
        }
        org.babblelang.analysis.model.CoreOpSpec spec =
                org.babblelang.analysis.model.CoreMemberRegistry.lookup(ji, "copy");
        return spec != null ? spec.ownerFamily().collectionKind() : null;
    }

    public static boolean isMapLookupHelperReceiver(Type recvType, String name) {
        if (!(recvType instanceof JavaInstanceType ji)
                || JavaTypeBridge.hasJavaMethod(ji.type(), name)) {
            return false;
        }
        org.babblelang.analysis.model.CoreOpSpec spec =
                org.babblelang.analysis.model.CoreMemberRegistry.lookup(ji, name);
        return spec != null && spec.id().isMapLookupHelper();
    }

    public static boolean isSliceCreationMethod(String name) {
        return org.babblelang.analysis.model.CoreMemberRegistry.isSliceCreationMethod(name);
    }

    public static boolean isByteBinaryRead(String name) {
        return org.babblelang.analysis.model.CoreMemberRegistry.isByteBinaryRead(name);
    }

    public static boolean isByteBinaryWrite(String name) {
        return org.babblelang.analysis.model.CoreMemberRegistry.isByteBinaryWrite(name);
    }

    public static boolean isSliceBlasMethod(String name) {
        return org.babblelang.analysis.model.CoreMemberRegistry.isSliceBlasMethod(name);
    }

    public static boolean hasDefaultElement(Type elem) {
        if (elem instanceof BoundedScalarType bs) {
            return bs.bounds().contains(0L);
        }
        return Type.isPrimitiveScalar(elem) || Type.containsNull(elem);
    }
}
