package org.babblelang.runtime.jvm;

/** Copies between strided spans of two different arrays without boxing (`BIP108-D2`). */
final class StridedCopy {
    private StridedCopy() {}

    /**
     * Copies {@code len} elements when both arrays have the same primitive type. Returns false
     * otherwise, and then nothing is copied.
     */
    static boolean samePrimitive(
            Object src, int srcOff, int srcStride, Object dst, int dstOff, int dstStride, int len) {
        if (src instanceof float[] s && dst instanceof float[] d) {
            for (int i = 0; i < len; i++) {
                d[dstOff + i * dstStride] = s[srcOff + i * srcStride];
            }
            return true;
        }
        if (src instanceof double[] s && dst instanceof double[] d) {
            for (int i = 0; i < len; i++) {
                d[dstOff + i * dstStride] = s[srcOff + i * srcStride];
            }
            return true;
        }
        if (src instanceof int[] s && dst instanceof int[] d) {
            for (int i = 0; i < len; i++) {
                d[dstOff + i * dstStride] = s[srcOff + i * srcStride];
            }
            return true;
        }
        if (src instanceof long[] s && dst instanceof long[] d) {
            for (int i = 0; i < len; i++) {
                d[dstOff + i * dstStride] = s[srcOff + i * srcStride];
            }
            return true;
        }
        if (src instanceof byte[] s && dst instanceof byte[] d) {
            for (int i = 0; i < len; i++) {
                d[dstOff + i * dstStride] = s[srcOff + i * srcStride];
            }
            return true;
        }
        if (src instanceof short[] s && dst instanceof short[] d) {
            for (int i = 0; i < len; i++) {
                d[dstOff + i * dstStride] = s[srcOff + i * srcStride];
            }
            return true;
        }
        if (src instanceof char[] s && dst instanceof char[] d) {
            for (int i = 0; i < len; i++) {
                d[dstOff + i * dstStride] = s[srcOff + i * srcStride];
            }
            return true;
        }
        if (src instanceof boolean[] s && dst instanceof boolean[] d) {
            for (int i = 0; i < len; i++) {
                d[dstOff + i * dstStride] = s[srcOff + i * srcStride];
            }
            return true;
        }
        return false;
    }
}
