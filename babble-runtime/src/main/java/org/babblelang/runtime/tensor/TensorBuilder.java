package org.babblelang.runtime.tensor;

import java.util.Arrays;

/**
 * Mutable builder for zero-copy imperative construction of an immutable {@link Tensor} inside
 * {@code pure} functions ({@code BIP033-D8}). {@link #build()} transfers ownership of the backing
 * primitive array with zero copy and invalidates further mutation.
 */
public final class TensorBuilder {
    private final DType dtype;
    private final int[] shape;
    private final long[] strides;
    private TensorStorage storage;

    TensorBuilder(DType dtype, int[] shape) {
        this.dtype = dtype;
        this.shape = shape.clone();
        this.strides = Tensor.contiguousStrides(this.shape);
        long total = Tensor.elementCount(this.shape);
        if (total > Integer.MAX_VALUE) {
            throw new TensorShapeException("Tensor size exceeds dense array capacity: " + total);
        }
        this.storage = TensorStorage.allocateDense(dtype, (int) total);
    }

    private void checkNotBuilt() {
        if (storage == null) {
            throw new IllegalStateException("TensorBuilder already built");
        }
    }

    public TensorBuilder fill(Object value) {
        checkNotBuilt();
        int n = (int) storage.elementCount();
        for (int i = 0; i < n; i++) {
            storage.setBoxed(i, value);
        }
        return this;
    }

    public TensorBuilder set(int[] indices, Object value) {
        checkNotBuilt();
        if (indices.length != shape.length) {
            throw new TensorShapeException(
                    "Index rank mismatch: expected " + shape.length + ", got " + indices.length);
        }
        long flat = 0L;
        for (int i = 0; i < shape.length; i++) {
            int idx = indices[i];
            if (idx < 0 || idx >= shape[i]) {
                throw new IndexOutOfBoundsException(
                        "Index " + idx + " out of bounds for axis " + i + " of size " + shape[i]);
            }
            flat += (long) idx * strides[i];
        }
        storage.setBoxed((int) flat, value);
        return this;
    }

    public TensorBuilder setFlat(int index, Object value) {
        checkNotBuilt();
        storage.setBoxed(index, value);
        return this;
    }

    public int[] shape() {
        return shape.clone();
    }

    public Tensor build() {
        checkNotBuilt();
        TensorStorage owned = storage;
        storage = null;
        return new Tensor(owned, 0L, shape, strides, true, false);
    }

    @Override
    public String toString() {
        return "TensorBuilder(" + dtype.babbleName() + ", " + Arrays.toString(shape) + ")";
    }
}
