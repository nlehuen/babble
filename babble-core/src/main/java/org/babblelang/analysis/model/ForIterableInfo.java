package org.babblelang.analysis.model;

/** AST-free resolved iteration target for a {@code for (x in iter)} loop ({@code BIP098-D3}). */
public record ForIterableInfo(
        LoweringTargets.ForKind kind,
        Class<?> arrayClass,
        Type elemType,
        InstanceType babbleIterable,
        InstanceType babbleIterator,
        FunctionType iteratorFn,
        FunctionType hasNextFn,
        FunctionType nextFn) {}
