package org.babblelang.runtime.tensor;

/**
 * {@code java.base}-only handle to a device-resident GPU storage buffer attached to a {@link
 * TensorStorage} ({@code BIP092-D3}, {@code BIP092-I5}).
 *
 * <p>Allows {@link TensorStorage} to remain lazy in VRAM across chained tensor kernels and download
 * into a canonical JVM primitive array only when host code inspects elements or hands the tensor to
 * a CPU fallback operator.
 */
public interface GpuBufferHandle {

    /**
     * Synchronously downloads the device buffer contents into a newly allocated canonical JVM
     * primitive array for {@code dtype} ({@code float[]}, {@code int[]}, {@code short[]}, {@code
     * byte[]}, {@code boolean[]}, {@code long[]}, or {@code double[]}).
     */
    Object materializeHostArray(DType dtype, int length);

    /** Returns {@code true} while the underlying GPU buffer and device remain valid. */
    boolean isLive();

    /**
     * Advisory FBIP donation hook invoked when a {@code const unique} tensor's buffer is consumed
     * and may be recycled into the backend buffer pool.
     */
    default void donateToPool() {}

    /**
     * Deterministically donates a consumed local tensor handle back to the pool once its owning
     * binding (or all disjoint slices of a multi-output buffer) has died.
     */
    default void tryDonateConsumed() {
        donateToPool();
    }
}
