package org.babblelang.engine.impl;

import java.util.LinkedHashSet;
import java.util.Set;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.runtime.jvm.ArraySupport;
import org.babblelang.runtime.jvm.Faces;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.jvm.Spreads;

/** Spread argument adaptation helper extracted from {@link Interpreter}. */
final class InterpreterSpreadSupport {
    private InterpreterSpreadSupport() {}

    static Object adaptSpread(
            Object value,
            LoweringTargets.SpreadAdapt adapt,
            ScopeAnalysis scopes,
            ScriptRuntime runtime) {
        LoweringTargets.JavaSamTarget sam = adapt.elementSamTarget();
        Class<?> samCls = sam != null ? sam.samInterface() : null;
        Class<?>[] markers = sam != null ? sam.markers() : null;
        return switch (adapt.kind()) {
            case NONE, AS_IS -> value;
            case TO_ITERABLE ->
                    samCls != null
                            ? Spreads.asIterable(value, samCls, markers, runtime)
                            : Spreads.asIterable(value);
            // A borrowed list spread never adapts its elements (CallSolver), so it can share them.
            case TO_LIST_BORROWED -> Spreads.asList(value, true);
            case TO_LIST_COPY ->
                    samCls != null
                            ? Spreads.asList(value, false, samCls, markers, runtime)
                            : Spreads.asList(value, false);
            case TO_ARRAY -> {
                if (samCls != null) {
                    yield Spreads.asArray(
                            value, adapt.arrayComponentType(), samCls, markers, runtime);
                }
                String nomDesc = adapt.arrayComponentNominalDesc();
                if (nomDesc != null) {
                    int dims = 0;
                    while (nomDesc.charAt(dims) == '[') {
                        dims++;
                    }
                    String elemDesc = nomDesc.substring(dims);
                    if (elemDesc.startsWith(NominalRefTypes.CLASS_PREFIX)
                            || elemDesc.startsWith(NominalRefTypes.INTERFACE_PREFIX)) {
                        String typeId =
                                elemDesc.substring(
                                        NominalRefTypes.CLASS_PREFIX.length(),
                                        elemDesc.length() - 1);
                        LoweringTargets.TypeHierarchyInfo info =
                                scopes.hierarchy().typeHierarchy(typeId);
                        String displayName = typeId;
                        Set<String> conformIds = new LinkedHashSet<>();
                        conformIds.add(typeId);
                        if (info != null) {
                            displayName = info.name();
                            conformIds.addAll(info.allBabbleInterfaceIds());
                        }
                        Object iterOrArr =
                                value.getClass().isArray() ? value : Spreads.asIterable(value);
                        yield ArraySupport.fromBabble(
                                typeId, displayName, conformIds, dims, iterOrArr, runtime);
                    }
                }
                yield Spreads.asArray(value, adapt.arrayComponentType(), runtime);
            }
            // A SAM spread always has its SAM target (SpreadAdapt.toSam).
            case TO_SAM -> Faces.toJavaSam(value, samCls, markers, runtime);
        };
    }

    @SuppressWarnings("unchecked")
    static Object buildRange(
            Object left,
            Object right,
            boolean inclusive,
            LoweringTargets.RangeTarget target,
            ScriptRuntime runtime) {
        if (target.isEnum()) {
            return org.babblelang.runtime.jvm.Ranges.ofEnumValues(left, right, inclusive);
        }
        return switch (target.elemKind()) {
            case BYTE ->
                    org.babblelang.runtime.jvm.Ranges.ofByte(
                            ((Number) left).byteValue(), ((Number) right).byteValue(), inclusive);
            case SHORT ->
                    org.babblelang.runtime.jvm.Ranges.ofShort(
                            ((Number) left).shortValue(), ((Number) right).shortValue(), inclusive);
            case INT ->
                    org.babblelang.runtime.jvm.Ranges.ofInt(
                            ((Number) left).intValue(), ((Number) right).intValue(), inclusive);
            case LONG ->
                    org.babblelang.runtime.jvm.Ranges.ofLong(
                            ((Number) left).longValue(), ((Number) right).longValue(), inclusive);
            case CHAR ->
                    org.babblelang.runtime.jvm.Ranges.ofChar(
                            (Character) left, (Character) right, inclusive);
            case FLOAT ->
                    org.babblelang.runtime.jvm.Ranges.ofFloat(
                            ((Number) left).floatValue(), ((Number) right).floatValue(), inclusive);
            case DOUBLE ->
                    org.babblelang.runtime.jvm.Ranges.ofDouble(
                            ((Number) left).doubleValue(),
                            ((Number) right).doubleValue(),
                            inclusive);
            default ->
                    org.babblelang.runtime.jvm.Ranges.ofComparable(
                            (Comparable<Object>) Faces.toJava(left, Comparable.class, runtime),
                            (Comparable<Object>) Faces.toJava(right, Comparable.class, runtime),
                            inclusive);
        };
    }
}
