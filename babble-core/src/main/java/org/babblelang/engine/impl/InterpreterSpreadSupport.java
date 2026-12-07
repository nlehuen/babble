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
                    while (dims < nomDesc.length() && nomDesc.charAt(dims) == '[') {
                        dims++;
                    }
                    String elemDesc = nomDesc.substring(dims);
                    if ((elemDesc.startsWith(NominalRefTypes.CLASS_PREFIX)
                                    || elemDesc.startsWith(NominalRefTypes.INTERFACE_PREFIX))
                            && elemDesc.endsWith(";")) {
                        String typeId =
                                elemDesc.substring(
                                        NominalRefTypes.CLASS_PREFIX.length(),
                                        elemDesc.length() - 1);
                        LoweringTargets.TypeHierarchyInfo info =
                                scopes.hierarchy().typeHierarchy(typeId);
                        String displayName = info != null ? info.name() : typeId;
                        Set<String> conformIds = new LinkedHashSet<>();
                        conformIds.add(typeId);
                        if (info != null) {
                            conformIds.addAll(info.allBabbleInterfaceIds());
                        }
                        Object iterOrArr =
                                value != null && !value.getClass().isArray()
                                        ? Spreads.asIterable(value)
                                        : value;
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
}
