package org.babblelang.analysis.model;

import java.util.List;
import java.util.Objects;

/**
 * AST-free static lowering plan for {@code std/autograd} differentiation and parameter-tree
 * intrinsics ({@code BIP107}).
 *
 * <p>Constructed by {@code AutogradTyping} during front-end type checking, attached to {@code
 * TypedLoweringData} / {@code LoweringMetadata}, executed by {@code InterpreterAutogradOps} in
 * {@code -Dbabble.mode=interpret}, and lowered ahead-of-time into standard {@code HIR} prior to
 * {@code PassManager} by {@code HirAdPass}.
 */
public record AutogradPlan(Kind kind, ParamTreeNode paramTree, ParamTreeNode outputTree) {

    public AutogradPlan {
        Objects.requireNonNull(kind, "kind");
    }

    /** Supported {@code std/autograd} operations. */
    public enum Kind {
        GRAD,
        GRAD_HOF,
        VALUE_AND_GRAD,
        VALUE_AND_GRAD_HOF,
        VJP,
        JVP,
        CHECKPOINT,
        STOP_GRADIENT,
        CUSTOM_VJP,
        CHECK_GRAD,
        TREE_ZEROS_LIKE,
        TREE_ONES_LIKE,
        TREE_ADD,
        TREE_SUB,
        TREE_MUL,
        TREE_MAX,
        TREE_SCALE,
        TREE_AXPBY,
        TREE_EMA_SQ,
        TREE_ADAM_STEP,
        TREE_CLAMP,
        TREE_SUM_SQ,
        TREE_MAP_LEAVES,
        TREE_ZIP_LEAVES_2,
        TREE_ZIP_LEAVES_3,
        TREE_ZIP_LEAVES_4,
        SPECIALIZED_TREE_CALL;

        public boolean producesUniqueWhenTensor() {
            return switch (this) {
                case GRAD,
                        TREE_ZEROS_LIKE,
                        TREE_ONES_LIKE,
                        TREE_ADD,
                        TREE_SUB,
                        TREE_MUL,
                        TREE_MAX,
                        TREE_SCALE,
                        TREE_AXPBY,
                        TREE_EMA_SQ,
                        TREE_ADAM_STEP,
                        TREE_CLAMP,
                        TREE_MAP_LEAVES,
                        TREE_ZIP_LEAVES_2,
                        TREE_ZIP_LEAVES_3,
                        TREE_ZIP_LEAVES_4 ->
                        true;
                default -> false;
            };
        }
    }

    /**
     * Recursive static schema of a Babble {@code DifferentiableTree} ({@code Tangent(P) == P},
     * {@code BIP107-D2}).
     */
    public sealed interface ParamTreeNode {

        /**
         * Static Babble {@link Type} of this tree node (may be {@code null} for HIR-inferred
         * nodes).
         */
        Type nodeType();

        /** Runtime JVM/Wasm storage kind of this tree node. */
        default PrimitiveKind storageKind() {
            return nodeType() != null ? PrimitiveKind.storageOf(nodeType()) : PrimitiveKind.NONE;
        }

        /** Whether this sub-tree contains at least one differentiable floating-point leaf. */
        boolean hasActiveFloatLeaf();

        /**
         * Differentiable floating scalar leaf ({@code float}, {@code double}, {@code float16},
         * {@code bfloat16}).
         */
        record FloatScalarLeaf(PrimitiveKind kind, Type nodeType) implements ParamTreeNode {
            public FloatScalarLeaf(PrimitiveKind kind) {
                this(kind, null);
            }

            @Override
            public PrimitiveKind storageKind() {
                return kind;
            }

            @Override
            public boolean hasActiveFloatLeaf() {
                return true;
            }
        }

        /** Differentiable floating {@code tensor} leaf. */
        record FloatTensorLeaf(PrimitiveKind dtype, TensorShape shape, Type.Tensor nodeType)
                implements ParamTreeNode {
            public FloatTensorLeaf(PrimitiveKind dtype, TensorShape shape) {
                this(dtype, shape, null);
            }

            public PrimitiveKind elemKind() {
                return dtype;
            }

            @Override
            public PrimitiveKind storageKind() {
                return PrimitiveKind.NONE;
            }

            @Override
            public boolean hasActiveFloatLeaf() {
                return true;
            }
        }

        /**
         * Non-differentiable metadata leaf (e.g., {@code dim}, {@code int}, {@code bool}, {@code
         * string}, {@code enum}, {@code flagset}, or integral/bool {@code tensor}) preserved
         * verbatim across primal/tangent trees with zero derivative.
         */
        record PassiveLeaf(Type nodeType, PrimitiveKind fallbackKind) implements ParamTreeNode {
            public PassiveLeaf(Type nodeType) {
                this(
                        nodeType,
                        nodeType != null ? PrimitiveKind.storageOf(nodeType) : PrimitiveKind.NONE);
            }

            public PassiveLeaf(PrimitiveKind fallbackKind) {
                this(null, fallbackKind != null ? fallbackKind : PrimitiveKind.NONE);
            }

            @Override
            public PrimitiveKind storageKind() {
                return nodeType != null ? PrimitiveKind.storageOf(nodeType) : fallbackKind;
            }

            @Override
            public boolean hasActiveFloatLeaf() {
                return false;
            }
        }

        /**
         * Optional nullable sub-tree {@code T?} (e.g., disabled {@code LoraProj?} or bias {@code
         * tensor?}).
         */
        record NullableNode(ParamTreeNode inner, Type nodeType) implements ParamTreeNode {
            public NullableNode(ParamTreeNode inner) {
                this(inner, null);
            }

            @Override
            public PrimitiveKind storageKind() {
                return PrimitiveKind.NONE;
            }

            @Override
            public boolean hasActiveFloatLeaf() {
                return inner.hasActiveFloatLeaf();
            }
        }

        /** Fixed-arity heterogeneous {@code tuple} node. */
        record TupleNode(List<ParamTreeNode> elements, TupleType nodeType)
                implements ParamTreeNode {
            public TupleNode {
                elements = List.copyOf(elements);
            }

            public TupleNode(List<ParamTreeNode> elements) {
                this(elements, null);
            }

            @Override
            public PrimitiveKind storageKind() {
                return PrimitiveKind.NONE;
            }

            @Override
            public boolean hasActiveFloatLeaf() {
                for (ParamTreeNode e : elements) {
                    if (e.hasActiveFloatLeaf()) {
                        return true;
                    }
                }
                return false;
            }
        }

        /**
         * Pure Babble {@code record} node preserving passive {@code dim} fields and {@code where}
         * refinements.
         */
        record RecordNode(
                TypeDescriptor descriptor,
                List<String> fieldNames,
                int[] memberIndices,
                List<ParamTreeNode> fields,
                InstanceType nodeType,
                Construction seen)
                implements ParamTreeNode {

            /** How code that has been compiled already creates the record. */
            public record Construction(
                    String typeId, String jvmName, TypeDescriptor.FastCtor constructor) {}

            public RecordNode {
                fieldNames = List.copyOf(fieldNames);
                memberIndices = memberIndices.clone();
                fields = List.copyOf(fields);
            }

            public RecordNode(
                    TypeDescriptor descriptor,
                    List<String> fieldNames,
                    int[] memberIndices,
                    List<ParamTreeNode> fields,
                    InstanceType nodeType) {
                this(descriptor, fieldNames, memberIndices, fields, nodeType, null);
            }

            public String shapeId() {
                return descriptor != null ? descriptor.id : seen.typeId();
            }

            public TypeDescriptor.FastCtor constructor() {
                return descriptor != null ? descriptor.fastCtor(0) : seen.constructor();
            }

            @Override
            public boolean hasActiveFloatLeaf() {
                for (ParamTreeNode f : fields) {
                    if (f.hasActiveFloatLeaf()) {
                        return true;
                    }
                }
                return false;
            }
        }

        /** Homogeneous {@code list of T} layer stack. */
        record ListNode(ParamTreeNode element, Type nodeType) implements ParamTreeNode {
            public ListNode(ParamTreeNode element) {
                this(element, null);
            }

            @Override
            public PrimitiveKind storageKind() {
                return PrimitiveKind.NONE;
            }

            @Override
            public boolean hasActiveFloatLeaf() {
                return element.hasActiveFloatLeaf();
            }
        }

        /** Homogeneous {@code array of T} layer stack. */
        record ArrayNode(ParamTreeNode element, Type.Array nodeType) implements ParamTreeNode {
            public Type.Array arrayType() {
                return nodeType;
            }

            @Override
            public PrimitiveKind storageKind() {
                return PrimitiveKind.NONE;
            }

            @Override
            public boolean hasActiveFloatLeaf() {
                return element.hasActiveFloatLeaf();
            }
        }

        /**
         * Erased generic type-parameter placeholder ({@code TypeVar P}) inside generic {@code
         * std/nn} or user parameter-tree combinators, resolved dynamically in {@code Interpreter}
         * and specialized statically at concrete call sites by {@code HirAdPass}.
         */
        record DynamicTreeNode(Type nodeType) implements ParamTreeNode {
            @Override
            public PrimitiveKind storageKind() {
                return PrimitiveKind.NONE;
            }

            @Override
            public boolean hasActiveFloatLeaf() {
                return true;
            }
        }
    }
}
