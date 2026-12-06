package org.babblelang.zstd;

/**
 * Unchecked exception wrapping a Babble {@code zstd.ZstdError} ({@code BIP060-D9}).
 *
 * <p>Exposes the symbolic {@link #kind()} matching {@code zstd.ZstdErrorKind} (e.g. {@code
 * "CORRUPTION"}, {@code "TRUNCATED"}, {@code "CHECKSUM_MISMATCH"}) and the byte {@link #offset()}
 * when available ({@code -1} otherwise).
 */
public final class ZstdException extends RuntimeException {
    private final String kind;
    private final int offset;

    public ZstdException(String kind, String message, int offset) {
        super(message);
        this.kind = kind != null ? kind : "CORRUPTION";
        this.offset = offset;
    }

    public ZstdException(String kind, String message, int offset, Throwable cause) {
        super(message, cause);
        this.kind = kind != null ? kind : "CORRUPTION";
        this.offset = offset;
    }

    /** Symbolic {@code zstd.ZstdErrorKind} name. */
    public String kind() {
        return kind;
    }

    /** Byte offset associated with the error, or {@code -1} if unavailable. */
    public int offset() {
        return offset;
    }
}
