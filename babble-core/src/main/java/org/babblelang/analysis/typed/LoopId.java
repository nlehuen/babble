package org.babblelang.analysis.typed;

/**
 * Explicit identity of a {@code while} or {@code for} loop in {@link TypedProgramTree}, attached
 * directly to every {@link TypedExpr.Break} and {@link TypedExpr.Continue} targeting that loop.
 */
public record LoopId(int id) {}
