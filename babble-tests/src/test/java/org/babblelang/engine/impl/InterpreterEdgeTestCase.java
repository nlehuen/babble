package org.babblelang.engine.impl;

import static org.junit.jupiter.api.Assertions.*;

import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.runtime.jvm.Namespace;
import org.babblelang.runtime.jvm.Slice;
import org.junit.jupiter.api.Test;

/** Direct Java-value unit tests for interpreter edge states unreachable from Babble source. */
public class InterpreterEdgeTestCase {

    @Test
    public void testGetLastOutsideEvalAndCompiledOnlySliceOp() {
        Interpreter interp = new Interpreter(new Namespace());
        assertNull(interp.getLast());

        LoweringTargets.SliceOpTarget compiledOnly =
                new LoweringTargets.SliceOpTarget(
                        LoweringTargets.SliceOpKind.DOT_RAW,
                        PrimitiveKind.FLOAT,
                        float[].class,
                        float.class);
        assertThrows(
                IllegalStateException.class,
                () ->
                        InterpreterSliceOps.execute(
                                compiledOnly,
                                Slice.ofArray(new float[] {1f}),
                                new Object[0],
                                null,
                                null));
    }
}
