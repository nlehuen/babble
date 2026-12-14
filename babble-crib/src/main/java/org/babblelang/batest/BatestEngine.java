package org.babblelang.batest;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The execution engines that judge the {@code .batest.md} corpus ({@code BIP067-D1}).
 *
 * <p>An engine's {@link #id()} is stable: it names the engine in {@code skip} blocks, outcome
 * records, CI artifacts, and ratchet keys. {@link #parse(String)} also accepts the groups {@code
 * wasm}, {@code babblebabble} and {@code lean}.
 */
public enum BatestEngine {
    INTERPRETER_JAVA_JVM("interpreter-java-jvm"),
    INTERPRETER_BABBLE_JVM_O2("interpreter-babble-jvm-o2"),
    INTERPRETER_BABBLE_WASM_O2("interpreter-babble-wasm-o2"),
    INTERPRETER_LEAN("interpreter-lean"),
    VERIFIER_LEAN("verifier-lean"),
    COMPILER_JVM_O0("compiler-jvm-o0"),
    COMPILER_JVM_O1("compiler-jvm-o1"),
    COMPILER_JVM_O2("compiler-jvm-o2"),
    COMPILER_WASM_O0("compiler-wasm-o0"),
    COMPILER_WASM_O1("compiler-wasm-o1"),
    COMPILER_WASM_O2("compiler-wasm-o2"),
    COMPILER_NATIVE_O1("compiler-native-o1"),
    COMPILER_NATIVE_O2("compiler-native-o2");

    private static final Map<String, Set<BatestEngine>> BY_NAME = new LinkedHashMap<>();

    static {
        for (BatestEngine e : values()) {
            BY_NAME.put(e.id, EnumSet.of(e));
        }
        BY_NAME.put("wasm", EnumSet.of(COMPILER_WASM_O0, COMPILER_WASM_O1, COMPILER_WASM_O2));
        BY_NAME.put("native", EnumSet.of(COMPILER_NATIVE_O1, COMPILER_NATIVE_O2));
        BY_NAME.put(
                "babblebabble", EnumSet.of(INTERPRETER_BABBLE_JVM_O2, INTERPRETER_BABBLE_WASM_O2));
        BY_NAME.put("lean", EnumSet.of(INTERPRETER_LEAN, VERIFIER_LEAN));
    }

    private final String id;

    BatestEngine(String id) {
        this.id = id;
    }

    /** The engine's stable identifier, such as {@code compiler-wasm-o1}. */
    public String id() {
        return id;
    }

    @Override
    public String toString() {
        return id;
    }

    /**
     * The engines an engine ID or group name stands for, or {@code null} when {@code name} is
     * neither.
     */
    public static Set<BatestEngine> parse(String name) {
        Set<BatestEngine> engines = BY_NAME.get(name.trim().toLowerCase(Locale.ROOT));
        return engines == null ? null : EnumSet.copyOf(engines);
    }

    /** The engine with this exact ID. */
    public static BatestEngine byId(String id) {
        for (BatestEngine e : values()) {
            if (e.id.equals(id)) {
                return e;
            }
        }
        throw new IllegalArgumentException("Unknown batest engine: " + id);
    }

    /** The engine and group names {@code skip} blocks accept, for error messages. */
    public static String knownNames() {
        return String.join(", ", BY_NAME.keySet());
    }

    /**
     * The engine a JVM {@code BatestTestCase} run judges: the Java interpreter, or the JVM compiler
     * at {@code optLevel}.
     */
    public static BatestEngine forJvm(boolean interpret, int optLevel) {
        if (interpret) {
            return INTERPRETER_JAVA_JVM;
        }
        return switch (optLevel) {
            case 0 -> COMPILER_JVM_O0;
            case 2 -> COMPILER_JVM_O2;
            default -> COMPILER_JVM_O1;
        };
    }

    /** The Wasm compiler engine at {@code optLevel}. */
    public static BatestEngine forWasm(int optLevel) {
        return switch (optLevel) {
            case 0 -> COMPILER_WASM_O0;
            case 2 -> COMPILER_WASM_O2;
            default -> COMPILER_WASM_O1;
        };
    }

    /** The Native C++17 compiler engine at {@code optLevel} ({@code 1} or {@code 2}). */
    public static BatestEngine forNative(int optLevel) {
        return optLevel == 2 ? COMPILER_NATIVE_O2 : COMPILER_NATIVE_O1;
    }

    /**
     * The engine whose skip implies this one's: {@code verifier-lean} only judges cases {@code
     * interpreter-lean} passes, so a declared skip of {@code interpreter-lean} covers it.
     */
    public BatestEngine impliedBy() {
        return this == VERIFIER_LEAN ? INTERPRETER_LEAN : null;
    }
}
