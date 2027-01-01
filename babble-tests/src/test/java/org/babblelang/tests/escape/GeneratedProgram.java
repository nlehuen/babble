package org.babblelang.tests.escape;

import java.util.List;
import java.util.stream.Collectors;

/**
 * A Layer 2 program ({@code BIP032} §7.3): declarations, functions whose contracts {@link
 * AdversarialMutators} can rewrite, the mutable state that main code passes to them, and the calls.
 */
record GeneratedProgram(
        List<String> declarations, List<Fn> functions, List<String> state, List<Call> calls) {

    /** What an {@code io} function of a generated program prints first. */
    static final String IO_MARKER = "io:";

    record Param(String name, String type, boolean mutable) {
        String text() {
            return name + ": " + (mutable ? "mut " : "") + type;
        }
    }

    /**
     * @param purity {@code ""} (pure), {@code "volatile "} or {@code "io "}
     */
    record Fn(
            String name,
            String purity,
            boolean nothrow,
            List<Param> params,
            String returnType,
            String body) {
        String text() {
            return "def "
                    + name
                    + " = fn "
                    + purity
                    + (nothrow ? "nothrow " : "")
                    + params.stream().map(Param::text).collect(Collectors.joining(", ", "(", ")"))
                    + ": "
                    + returnType
                    + " -> (\n"
                    + body
                    + ")\n";
        }

        Fn withPurity(String next) {
            return new Fn(name, next, nothrow, params, returnType, body);
        }

        Fn withNothrow() {
            return new Fn(name, purity, true, params, returnType, body);
        }

        Fn withParams(List<Param> next) {
            return new Fn(name, purity, nothrow, next, returnType, body);
        }
    }

    /** One call from main code; {@code observe} prints the mutable state that it may change. */
    record Call(Fn callee, List<String> args, String observe) {
        String expression() {
            return callee.name() + "(" + String.join(", ", args) + ")";
        }
    }

    String prefix() {
        StringBuilder sb = new StringBuilder();
        declarations.forEach(sb::append);
        functions.forEach(f -> sb.append(f.text()));
        state.forEach(sb::append);
        return sb.toString();
    }

    /**
     * The whole program. Main code reports that a call threw without naming the exception, because
     * {@code -O2} may raise any one of the exceptions of an expression ({@code BIP096-D4}).
     */
    String source() {
        StringBuilder sb = new StringBuilder(prefix());
        for (Call call : calls) {
            sb.append("try (println(\"= \", ")
                    .append(call.expression())
                    .append(")) catch (println(\"threw\"))\n")
                    .append(call.observe());
        }
        return sb.toString();
    }

    GeneratedProgram withFunction(Fn changed) {
        return new GeneratedProgram(
                declarations,
                functions.stream().map(f -> f.name().equals(changed.name()) ? changed : f).toList(),
                state,
                calls);
    }
}
