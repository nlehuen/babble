package org.babblelang.analysis.model;

/** Kind of lexical/frame variable resolved by static name analysis ({@code BIP053}). */
public enum VariableKind {
    PARAMETER,
    DEFINITION,
    THIS,
    RECURSE
}
