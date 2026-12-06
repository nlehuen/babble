package org.babblelang.diagnostics;

/** Subsystem category for a {@link DiagnosticCode} ({@code BIP062-D11}). */
public enum DiagnosticCategory {
    LEX("lex"),
    PARSE("parse"),
    SCOPE("scope"),
    IMPORT("import"),
    TYPE("type"),
    OVERLOAD("overload"),
    EFFECT("effect"),
    CAPABILITY("capability"),
    INIT("init"),
    MATCH("match"),
    PORTABILITY("portability"),
    AXIOM("axiom"),
    CODEGEN("codegen"),
    RUNTIME("runtime");

    private final String jsonName;

    DiagnosticCategory(String jsonName) {
        this.jsonName = jsonName;
    }

    /** Stable lowercase name serialized in {@code --error-format=json}. */
    public String jsonName() {
        return jsonName;
    }
}
