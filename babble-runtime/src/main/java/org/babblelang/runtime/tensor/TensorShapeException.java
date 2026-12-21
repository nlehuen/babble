package org.babblelang.runtime.tensor;

import org.babblelang.runtime.jvm.BabbleException;

/**
 * Runtime tensor shape, rank, dtype, or bounds mismatch ({@code BIP033-D4}, {@code E0611}).
 * Subclasses {@link BabbleException} so Babble programs catch it with {@code catch e: exception}.
 */
public final class TensorShapeException extends BabbleException {
    private static final long serialVersionUID = 1L;

    public TensorShapeException(String message) {
        super(message);
    }

    public TensorShapeException(String message, Throwable cause) {
        super(message, cause);
    }
}
