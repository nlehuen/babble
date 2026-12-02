package org.babblelang.analysis.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.BitSet;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link StructuredFlow} lattice joins ({@code BIP053-I1}). */
class StructuredFlowTestCase {
    private static final StructuredFlow.Domain<BitSet> INTERSECT_DOMAIN =
            new StructuredFlow.Domain<>() {
                @Override
                public BitSet join(BitSet a, BitSet b) {
                    BitSet out = (BitSet) a.clone();
                    out.and(b);
                    return out;
                }

                @Override
                public BitSet copy(BitSet s) {
                    return (BitSet) s.clone();
                }
            };

    private static BitSet bits(int... indices) {
        BitSet bs = new BitSet();
        for (int i : indices) {
            bs.set(i);
        }
        return bs;
    }

    @Test
    void testJoinNullableCoversAllCases() {
        StructuredFlow<BitSet> flow = new StructuredFlow<>(INTERSECT_DOMAIN);
        assertNull(flow.joinNullable(null, null));
        assertEquals(bits(0, 1), flow.joinNullable(null, bits(0, 1)));
        assertEquals(bits(0, 1), flow.joinNullable(bits(0, 1), null));
        assertEquals(bits(1), flow.joinNullable(bits(0, 1), bits(1, 2)));
    }
}
