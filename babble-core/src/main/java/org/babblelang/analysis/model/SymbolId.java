package org.babblelang.analysis.model;

/** Opaque identity key for type variables without retaining AST nodes ({@code BIP098-D2}). */
public final class SymbolId {
    private final String label;

    public SymbolId(String label) {
        this.label = label;
    }

    @Override
    public String toString() {
        return label;
    }
}
