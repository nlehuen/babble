package org.babblelang.engine.impl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.babblelang.analysis.model.AutogradPlan.ParamTreeNode;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.CallSite;
import org.babblelang.runtime.jvm.ArraySupport;
import org.babblelang.runtime.jvm.BabbleClass;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.BabbleObjects;
import org.babblelang.runtime.jvm.CoreCollections;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.jvm.Tuple;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorShapeException;

/**
 * Walks the parameter trees of {@code std/autograd} ({@code BIP107-D2}): scalars and tensors held
 * in tuples, records, lists and arrays.
 */
final class InterpreterAdTrees {
    private static final CallSite SITE = new CallSite("<autograd>", -1, "call", null);

    private InterpreterAdTrees() {}

    /** Computes a leaf from the leaves at the same place in each tree. */
    @FunctionalInterface
    interface LeafMapper {
        Object apply(Object[] leaves);
    }

    /**
     * Rebuilds the first tree with {@code mapper} applied to its floating-point leaves. The other
     * trees must have the same structure.
     */
    static Object map(ParamTreeNode node, ScriptRuntime rt, LeafMapper mapper, Object... trees) {
        Object first = trees[0];
        for (Object tree : trees) {
            if ((tree == null) != (first == null)) {
                throw new BabbleException(
                        "Parameter tree nullability mismatch across tree arguments");
            }
        }
        if (first == null) {
            return null;
        }
        return switch (node) {
            case ParamTreeNode.NullableNode n -> map(n.inner(), rt, mapper, trees);
            case ParamTreeNode.PassiveLeaf _ -> first;
            case ParamTreeNode.FloatScalarLeaf _ -> mapper.apply(trees);
            case ParamTreeNode.FloatTensorLeaf _ -> {
                for (Object tree : trees) {
                    requireSameShape((Tensor) first, (Tensor) tree);
                }
                yield mapper.apply(trees);
            }
            case ParamTreeNode.TupleNode n -> {
                Object[] elems = new Object[n.elements().size()];
                for (int i = 0; i < elems.length; i++) {
                    int at = i;
                    elems[i] =
                            mapChildren(
                                    n.elements().get(i),
                                    rt,
                                    mapper,
                                    trees,
                                    t -> ((Tuple) t).get(at));
                }
                yield Tuple.of(elems);
            }
            case ParamTreeNode.RecordNode n -> {
                BabbleClass type = BabbleObjects.babbleClass(first);
                Object[] fields = new Object[n.fields().size()];
                for (int i = 0; i < fields.length; i++) {
                    String name = n.fieldNames().get(i);
                    fields[i] =
                            mapChildren(
                                    n.fields().get(i),
                                    rt,
                                    mapper,
                                    trees,
                                    t -> Members.select(t, name, type.shape().name()));
                }
                yield type.constructWithIndex(0, rt, fields, null, SITE);
            }
            case ParamTreeNode.ListNode n -> {
                int size = ((List<?>) first).size();
                requireLength("list", size, trees, t -> ((List<?>) t).size());
                List<Object> elems = new ArrayList<>(size);
                for (int i = 0; i < size; i++) {
                    int at = i;
                    elems.add(
                            mapChildren(
                                    n.element(), rt, mapper, trees, t -> ((List<?>) t).get(at)));
                }
                yield CoreCollections.listFrom(elems);
            }
            case ParamTreeNode.ArrayNode n -> {
                int size = ArraySupport.size(first);
                requireLength("array", size, trees, ArraySupport::size);
                Object out = ArraySupport.copyOfAny(first, size, false);
                for (int i = 0; i < size; i++) {
                    int at = i;
                    Object elem =
                            mapChildren(
                                    n.element(),
                                    rt,
                                    mapper,
                                    trees,
                                    t -> InterpreterAdTape.arrayGet(t, at));
                    ArraySupport.set(out, i, elem, rt);
                    InterpreterAdTape.arrayPut(out, i, elem);
                }
                yield out;
            }
            case ParamTreeNode.DynamicTreeNode _ -> map(infer(first), rt, mapper, trees);
        };
    }

    private static Object mapChildren(
            ParamTreeNode node,
            ScriptRuntime rt,
            LeafMapper mapper,
            Object[] trees,
            java.util.function.UnaryOperator<Object> child) {
        return map(node, rt, mapper, Arrays.stream(trees).map(child).toArray());
    }

    private static void requireLength(
            String what,
            int size,
            Object[] trees,
            java.util.function.ToIntFunction<Object> length) {
        if (Arrays.stream(trees).mapToInt(length).anyMatch(n -> n != size)) {
            throw new BabbleException("Parameter tree " + what + " length mismatch");
        }
    }

    static void requireSameShape(Tensor expected, Tensor actual) {
        if (expected.rank() != actual.rank()) {
            throw new TensorShapeException("Tensor shape mismatch in parameter tree: rank changed");
        }
        if (!Arrays.equals(expected.shape(), actual.shape())) {
            throw new TensorShapeException(
                    "Tensor shape mismatch in parameter tree: dimension changed");
        }
    }

    /** The node of a value whose static type is a type parameter. */
    private static ParamTreeNode infer(Object value) {
        ParamTreeNode any = new ParamTreeNode.DynamicTreeNode(null);
        PrimitiveKind kind = InterpreterAdTape.elementKind(value);
        if (InterpreterAdTape.isDifferentiable(value)) {
            return value instanceof Tensor
                    ? new ParamTreeNode.FloatTensorLeaf(kind, null)
                    : new ParamTreeNode.FloatScalarLeaf(kind);
        }
        if (value instanceof Tuple tuple) {
            return new ParamTreeNode.TupleNode(java.util.Collections.nCopies(tuple.size(), any));
        }
        if (value instanceof List<?>) {
            return new ParamTreeNode.ListNode(any);
        }
        if (ArraySupport.isArray(value)) {
            return new ParamTreeNode.ArrayNode(any, null);
        }
        if (BabbleObjects.isInstance(value)) {
            List<String> names = List.of(BabbleObjects.babbleClass(value).shape().parameters());
            return new ParamTreeNode.RecordNode(
                    null,
                    names,
                    new int[0],
                    java.util.Collections.nCopies(names.size(), any),
                    null);
        }
        return new ParamTreeNode.PassiveLeaf(PrimitiveKind.NONE);
    }

    /** The numbers in the floating-point leaves of a tree, in order. */
    static double[] flatten(ParamTreeNode node, ScriptRuntime rt, Object tree) {
        List<double[]> parts = new ArrayList<>();
        map(
                node,
                rt,
                leaf -> {
                    parts.add(
                            leaf[0] instanceof Tensor t
                                    ? t.toDoubleArray()
                                    : new double[] {InterpreterAdTape.toDouble(leaf[0])});
                    return leaf[0];
                },
                tree);
        return parts.stream().flatMapToDouble(Arrays::stream).toArray();
    }

    /** A copy of a tree with {@code delta} added to the number at {@code index}. */
    static Object perturb(
            ParamTreeNode node, ScriptRuntime rt, Object tree, int index, double delta) {
        int[] left = {index};
        return map(
                node,
                rt,
                leaf -> {
                    int at = left[0];
                    if (leaf[0] instanceof Tensor t) {
                        left[0] -= (int) t.size();
                        return at >= 0 && at < t.size()
                                ? InterpreterAdRules.nudged(t, at, delta)
                                : t;
                    }
                    left[0]--;
                    return at == 0 ? InterpreterAdRules.plus(leaf[0], delta) : leaf[0];
                },
                tree);
    }
}
