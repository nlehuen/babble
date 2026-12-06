package org.babblelang.diagnostics;

/** Severity level of a structured Babble {@link Diagnostic} ({@code BIP062-D11}). */
public enum Severity {
    ERROR("error", "Error"),
    WARNING("warning", "Warning");

    private final String richLabel;
    private final String plainLabel;

    Severity(String richLabel, String plainLabel) {
        this.richLabel = richLabel;
        this.plainLabel = plainLabel;
    }

    /** Lowercase rich/JSON severity label ({@code "error"} or {@code "warning"}). */
    public String richLabel() {
        return richLabel;
    }

    /** Title-cased legacy plain prefix ({@code "Error"} or {@code "Warning"}). */
    public String plainLabel() {
        return plainLabel;
    }
}
