package org.babblelang.engine.impl;

import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.runtime.jvm.BabbleClass;
import org.babblelang.runtime.jvm.InterpretedInstance;
import org.babblelang.runtime.jvm.Namespace;

/**
 * Per-thread execution state for {@link Interpreter} ({@code BIP043-I1}).
 *
 * <p>Isolates the active lexical {@link Namespace}, last visited AST node, and active constructor
 * frame per thread so a single {@link Interpreter} instance safely executes concurrent closures and
 * structured {@code parallel} branches.
 */
final class InterpreterState {
    final Interpreter owner;
    final InterpreterState parent;
    Namespace namespace;
    ParserRuleContext last;
    BabbleClass activeCtorClass;
    InterpretedClassBody activeCtorBody;
    InterpretedInstance activeCtorInstance;

    InterpreterState(Interpreter owner, InterpreterState parent, Namespace initialNamespace) {
        this.owner = owner;
        this.parent = parent;
        this.namespace = initialNamespace;
    }
}
