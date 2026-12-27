package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.DimRoot;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;

/**
 * Module-level side table carrying AST-free symbolic tensor shapes, immutable nominal field tensor
 * shapes, bounded-scalar {@link IntBounds}, and active {@code where} / {@code def} {@link
 * DimConstraint}s from {@code TypedProgramTree} into {@code HIR} ({@code BIP087-D1}, {@code
 * BIP087-D5}).
 */
public record HirTensorSymMeta(
        Map<Integer, TensorTypeMeta> varTensors,
        Map<Integer, IntBounds> varIntBounds,
        Map<Integer, String> varTypeIds,
        Map<Integer, DimRoot> varDimRoots,
        Map<Integer, String> classTypeIds,
        Map<String, TensorTypeMeta> fieldTensors,
        Map<String, IntBounds> fieldIntBounds,
        Map<String, String> fieldTypeIds,
        Set<String> immutableFields,
        List<DimConstraint> dimConstraints) {

    /** Static dtype + symbolic {@link TensorShape} of a tensor variable or immutable field. */
    public record TensorTypeMeta(String dtype, TensorShape shape) {}

    public static final HirTensorSymMeta EMPTY =
            new HirTensorSymMeta(
                    Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                    Set.of(), List.of());

    public HirTensorSymMeta {
        varTensors = copyMap(varTensors);
        varIntBounds = copyMap(varIntBounds);
        varTypeIds = copyMap(varTypeIds);
        varDimRoots = copyMap(varDimRoots);
        classTypeIds = copyMap(classTypeIds);
        fieldTensors = copyMap(fieldTensors);
        fieldIntBounds = copyMap(fieldIntBounds);
        fieldTypeIds = copyMap(fieldTypeIds);
        immutableFields =
                immutableFields == null || immutableFields.isEmpty()
                        ? Set.of()
                        : Collections.unmodifiableSet(new LinkedHashSet<>(immutableFields));
        dimConstraints =
                dimConstraints == null || dimConstraints.isEmpty()
                        ? List.of()
                        : List.copyOf(dimConstraints);
    }

    private static <K, V> Map<K, V> copyMap(Map<K, V> m) {
        return m == null || m.isEmpty() ? Map.of() : Collections.unmodifiableMap(new HashMap<>(m));
    }

    public boolean isEmpty() {
        return varTensors.isEmpty()
                && varIntBounds.isEmpty()
                && varDimRoots.isEmpty()
                && fieldTensors.isEmpty()
                && fieldIntBounds.isEmpty()
                && immutableFields.isEmpty()
                && dimConstraints.isEmpty();
    }

    public TensorTypeMeta varTensor(int varId) {
        return varTensors.get(varId);
    }

    public IntBounds varBounds(int varId) {
        return varIntBounds.get(varId);
    }

    public String varTypeId(int varId) {
        return varTypeIds.get(varId);
    }

    public DimRoot varDimRoot(int varId) {
        return varDimRoots.get(varId);
    }

    public String classTypeId(int classId) {
        return classTypeIds.get(classId);
    }

    public TensorTypeMeta fieldTensor(String typeId, String fieldName) {
        return typeId != null && fieldName != null
                ? fieldTensors.get(typeId + "#" + fieldName)
                : null;
    }

    public IntBounds fieldBounds(String typeId, String fieldName) {
        return typeId != null && fieldName != null
                ? fieldIntBounds.get(typeId + "#" + fieldName)
                : null;
    }

    public String fieldTypeId(String typeId, String fieldName) {
        return typeId != null && fieldName != null
                ? fieldTypeIds.get(typeId + "#" + fieldName)
                : null;
    }

    public boolean hasImmutableField(String typeId, String fieldName) {
        return typeId != null
                && fieldName != null
                && immutableFields.contains(typeId + "#" + fieldName);
    }

    /**
     * Collects symbolic tensor shapes, bounded-scalar {@link IntBounds}, nominal type IDs, and
     * active {@link DimConstraint}s directly from {@code b.tree} after {@link HirBuilder} has
     * assigned all {@link HirVar} and {@link HirClass} IDs.
     */
    static HirTensorSymMeta collect(HirBuilder b) {
        Map<Integer, TensorTypeMeta> varTensors = new HashMap<>();
        Map<Integer, IntBounds> varIntBounds = new HashMap<>();
        Map<Integer, String> varTypeIds = new HashMap<>();
        Map<Integer, DimRoot> varDimRoots = new HashMap<>();
        Map<Integer, String> classTypeIds = new HashMap<>();
        Map<String, TensorTypeMeta> fieldTensors = new HashMap<>();
        Map<String, IntBounds> fieldIntBounds = new HashMap<>();
        Map<String, String> fieldTypeIds = new HashMap<>();
        Set<String> immutableFields = new LinkedHashSet<>();
        Set<DimConstraint> constraints = new LinkedHashSet<>();

        Map<BindingId, DimRoot> bindingDimRoots = Map.of();
        if (b.tree.typingFacts() != null) {
            constraints.addAll(b.tree.typingFacts().activeDimConstraints());
            bindingDimRoots = b.tree.typingFacts().bindingDimRoots();
        }
        for (Map.Entry<BindingId, DimRoot> e : bindingDimRoots.entrySet()) {
            HirVar hv = b.hirVar(e.getKey());
            if (hv != null) {
                varDimRoots.put(hv.id(), e.getValue());
            }
        }

        // 1. Type declarations: nominal IDs, immutable tensor/bounded fields, and `where` clauses
        for (TypedTypeDecl td : b.tree.types()) {
            TypeDescriptor desc = td.typeDescriptor();
            if (desc == null) {
                continue;
            }
            Integer clsId = b.classIds.get(td.id());
            if (clsId != null && clsId >= 0) {
                classTypeIds.put(clsId, desc.id);
            }
            if (desc.dimConstraints != null) {
                constraints.addAll(desc.dimConstraints);
            }
            recordDescriptorImmutableMembers(desc, immutableFields);
            for (TypedFieldDecl f : td.fields()) {
                if (f.isVar() || f.isMethod() || f.isStatic() || f.type() == null) {
                    continue;
                }
                String key = desc.id + "#" + f.name();
                immutableFields.add(key);
                recordFieldType(key, f.type(), fieldTensors, fieldIntBounds, fieldTypeIds);
            }
        }

        // 2. Callable parameters, signatures, and local declarations
        for (TypedCallable fn : b.tree.callables()) {
            if (fn.signature() != null && fn.signature().dimConstraints() != null) {
                constraints.addAll(fn.signature().dimConstraints());
            }
            for (TypedParam p : fn.params()) {
                recordBindingType(
                        b,
                        p.binding(),
                        p.type(),
                        p.isVar(),
                        varTensors,
                        varIntBounds,
                        varTypeIds,
                        immutableFields);
            }
            if (fn.body() != null) {
                walkExpr(b, fn.body(), varTensors, varIntBounds, varTypeIds, immutableFields);
            }
        }

        // 3. Top-level statements
        for (TypedExpr stmt : b.tree.topLevelStatements()) {
            walkExpr(b, stmt, varTensors, varIntBounds, varTypeIds, immutableFields);
        }

        if (varTensors.isEmpty()
                && varIntBounds.isEmpty()
                && varDimRoots.isEmpty()
                && fieldTensors.isEmpty()
                && fieldIntBounds.isEmpty()
                && immutableFields.isEmpty()
                && constraints.isEmpty()) {
            return EMPTY;
        }
        return new HirTensorSymMeta(
                varTensors,
                varIntBounds,
                varTypeIds,
                varDimRoots,
                classTypeIds,
                fieldTensors,
                fieldIntBounds,
                fieldTypeIds,
                immutableFields,
                new ArrayList<>(constraints));
    }

    private static void recordDescriptorImmutableMembers(
            TypeDescriptor desc, Set<String> immutableFields) {
        if (desc == null || desc.members == null) {
            return;
        }
        for (TypeDescriptor.Member m : desc.members.values()) {
            if (!m.isMutable() && !m.isMethod()) {
                immutableFields.add(desc.id + "#" + m.name);
            }
        }
    }

    private static void walkExpr(
            HirBuilder b,
            TypedExpr expr,
            Map<Integer, TensorTypeMeta> varTensors,
            Map<Integer, IntBounds> varIntBounds,
            Map<Integer, String> varTypeIds,
            Set<String> immutableFields) {
        if (expr == null) {
            return;
        }
        if (expr instanceof TypedExpr.LocalDecl decl) {
            Type t = decl.type() != null ? decl.type() : decl.declaredType();
            recordBindingType(
                    b,
                    decl.binding(),
                    t,
                    decl.isVar(),
                    varTensors,
                    varIntBounds,
                    varTypeIds,
                    immutableFields);
        }
        TypedTreeWalk.forEachChild(
                expr,
                child -> walkExpr(b, child, varTensors, varIntBounds, varTypeIds, immutableFields));
    }

    private static void recordBindingType(
            HirBuilder b,
            BindingId binding,
            Type type,
            boolean isVar,
            Map<Integer, TensorTypeMeta> varTensors,
            Map<Integer, IntBounds> varIntBounds,
            Map<Integer, String> varTypeIds,
            Set<String> immutableFields) {
        if (binding == null || type == null) {
            return;
        }
        HirVar hv = b.hirVar(binding);
        if (hv == null) {
            return;
        }
        if (type instanceof Type.Tensor tt
                && tt.element() instanceof Type.Simple dt
                && tt.shape() != null
                && tt.shape().isFixedRank()) {
            // For mutable `var`, keep the declared/initial shape only if fixed-rank (callers
            // intersect across VarAssigns in HirTensorInfoInference).
            varTensors.put(hv.id(), new TensorTypeMeta(dt.name(), tt.shape()));
        } else if (!isVar && type instanceof BoundedScalarType bs && bs.bounds() != null) {
            varIntBounds.put(hv.id(), bs.bounds());
        } else if (!isVar && type instanceof InstanceType inst && inst.descriptor() != null) {
            varTypeIds.put(hv.id(), inst.descriptor().id);
            recordDescriptorImmutableMembers(inst.descriptor(), immutableFields);
        }
    }

    private static void recordFieldType(
            String key,
            Type type,
            Map<String, TensorTypeMeta> fieldTensors,
            Map<String, IntBounds> fieldIntBounds,
            Map<String, String> fieldTypeIds) {
        if (type instanceof Type.Tensor tt
                && tt.element() instanceof Type.Simple dt
                && tt.shape() != null
                && tt.shape().isFixedRank()) {
            fieldTensors.put(key, new TensorTypeMeta(dt.name(), tt.shape()));
        } else if (type instanceof BoundedScalarType bs && bs.bounds() != null) {
            fieldIntBounds.put(key, bs.bounds());
        } else if (type instanceof InstanceType inst && inst.descriptor() != null) {
            fieldTypeIds.put(key, inst.descriptor().id);
        }
    }

    /**
     * Returns true iff {@code bounds} guarantees a strictly positive value ({@code >= 1}) for
     * {@code BIP087-D5} symbolic {@code nonEmpty} inference.
     */
    public static boolean isStrictlyPositive(IntBounds bounds) {
        return bounds != null && bounds.min() >= 1L;
    }

    /**
     * Checks whether a {@link DimExpr} can be proved strictly positive ({@code >= 1}) from known
     * positive dim atoms, constants, and multiplicative/additive closure.
     */
    public static boolean isDimStrictlyPositive(
            DimExpr dim, Set<DimExpr> positiveAtoms, List<DimConstraint> constraints) {
        if (dim == null || dim.hasDyn()) {
            return false;
        }
        if (dim instanceof DimExpr.Const c) {
            return c.value() >= 1L;
        }
        if (positiveAtoms != null && positiveAtoms.contains(dim)) {
            return true;
        }
        if (dim instanceof DimExpr.Mul m) {
            return isDimStrictlyPositive(m.left(), positiveAtoms, constraints)
                    && isDimStrictlyPositive(m.right(), positiveAtoms, constraints);
        }
        if (dim instanceof DimExpr.Add a) {
            return isDimStrictlyPositive(a.left(), positiveAtoms, constraints)
                    || isDimStrictlyPositive(a.right(), positiveAtoms, constraints);
        }
        if (constraints != null && !constraints.isEmpty()) {
            for (DimConstraint dc : constraints) {
                if (dc.left().equals(dim)
                        && isDimStrictlyPositive(dc.right(), positiveAtoms, List.of())) {
                    return true;
                }
                if (dc.right().equals(dim)
                        && isDimStrictlyPositive(dc.left(), positiveAtoms, List.of())) {
                    return true;
                }
            }
        }
        return false;
    }
}
