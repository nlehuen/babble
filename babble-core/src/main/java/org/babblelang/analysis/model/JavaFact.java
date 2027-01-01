package org.babblelang.analysis.model;

/**
 * One kind of fact a Java call contract states beyond the top contract ({@code BIP054-D4}): each
 * narrows what an unknown Java callee may do. What a contract admits ({@code io}, {@code mut},
 * {@code shared}) is not a fact, since the top contract admits it already.
 *
 * <p>The argument facts cover every reference parameter that the contract narrows: the fact is only
 * verified when it is for each of them.
 */
public enum JavaFact {
    NO_IO("no io"),
    DETERMINISTIC("deterministic"),
    NOTHROW("nothrow"),
    TERMINATING("terminating"),
    THREADSAFE("threadsafe"),
    RECEIVER_UNCHANGED("receiver not mutated"),
    RECEIVER_SHALLOW("receiver elements not mutated"),
    RECEIVER_NOT_KEPT("receiver not kept"),
    ARGUMENTS_UNCHANGED("arguments not mutated"),
    ARGUMENTS_NOT_KEPT("arguments not kept"),
    RESULT_FRESH("fresh result"),
    RESULT_VIEW("result views the receiver"),
    RESULT_NON_NULL("non-null result"),
    RESULT_BOUNDS("bounded result"),
    ALGEBRAIC("algebraic laws"),
    FOLDABLE("foldable"),
    CALLBACKS_DURING_CALL("callbacks run during the call");

    private final String label;

    JavaFact(String label) {
        this.label = label;
    }

    /** What the fact says, as {@code -axioms} and diagnostics print it. */
    public String label() {
        return label;
    }
}
