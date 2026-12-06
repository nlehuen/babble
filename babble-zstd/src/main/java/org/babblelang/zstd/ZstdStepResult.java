package org.babblelang.zstd;

/**
 * Progress record returned by caller-buffered {@link ZstdDecoder#step} and {@link ZstdEncoder#step}
 * calls ({@code zstd.StepResult}, {@code BIP060-D5}).
 */
public record ZstdStepResult(int consumed, int produced, boolean done) {}
