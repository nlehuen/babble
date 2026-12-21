package org.babblelang.runtime.jvm;

import java.io.PrintWriter;
import java.io.Writer;
import java.util.Set;
import org.babblelang.runtime.jvm.natives.AssertFunction;
import org.babblelang.runtime.jvm.natives.ClassofFunction;
import org.babblelang.runtime.jvm.natives.ConvertFunction;
import org.babblelang.runtime.jvm.natives.DiscardFunction;
import org.babblelang.runtime.jvm.natives.IdentityFunction;
import org.babblelang.runtime.jvm.natives.PrintFunction;
import org.babblelang.runtime.jvm.natives.SameFunction;
import org.babblelang.runtime.jvm.natives.java.ImportFunction;

/**
 * The names every script sees without defining them: {@code print}, {@code assert}, {@code import},
 * {@code int} and {@code double}, the {@code java} and {@code javax} packages, … (several with
 * French aliases). The engine and a compiled program's launcher build them the same way.
 */
public final class Implicits {
    private static final Set<String> IMPLICIT_NAMES =
            Set.of(
                    "java",
                    "javax",
                    "import",
                    "importe",
                    "print",
                    "println",
                    "affiche",
                    "afficherc",
                    "assert",
                    "suppose",
                    "same",
                    "classof",
                    "move",
                    "freeze",
                    "discard",
                    "byte",
                    "short",
                    "int",
                    "long",
                    "float16",
                    "bfloat16",
                    "float",
                    "double",
                    "bool",
                    "char",
                    "string",
                    "STDOUT",
                    "STDERR");

    private Implicits() {}

    /**
     * Whether {@code name} is a final root prelude implicit always initialized before any script
     * runs.
     */
    public static boolean isImplicit(String name) {
        return name != null && IMPLICIT_NAMES.contains(name);
    }

    /** The built-ins, shared by every eval of an engine. */
    public static Namespace create() {
        Namespace implicits = new Namespace();
        ImportFunction importFunction = new ImportFunction();
        implicits.define("java", true).set(importFunction.getPackage("java"));
        implicits.define("javax", true).set(importFunction.getPackage("javax"));
        implicits.define("import", true).set(importFunction);
        implicits.define("importe", true).set(importFunction);
        implicits.define("print", true).set(new PrintFunction(false));
        implicits.define("println", true).set(new PrintFunction(true));
        implicits.define("affiche", true).set(new PrintFunction(false));
        implicits.define("afficherc", true).set(new PrintFunction(true));
        implicits.define("assert", true).set(new AssertFunction());
        implicits.define("suppose", true).set(new AssertFunction());
        implicits.define("same", true).set(new SameFunction());
        implicits.define("classof", true).set(new ClassofFunction());
        implicits.define("move", true).set(new IdentityFunction("move"));
        implicits.define("freeze", true).set(new IdentityFunction("freeze"));
        implicits.define("discard", true).set(new DiscardFunction());
        implicits.define("byte", true).set(ConvertFunction.BYTE);
        implicits.define("short", true).set(ConvertFunction.SHORT);
        implicits.define("int", true).set(ConvertFunction.INT);
        implicits.define("long", true).set(ConvertFunction.LONG);
        implicits.define("float16", true).set(ConvertFunction.FLOAT16);
        implicits.define("bfloat16", true).set(ConvertFunction.BFLOAT16);
        implicits.define("float", true).set(ConvertFunction.FLOAT);
        implicits.define("double", true).set(ConvertFunction.DOUBLE);
        implicits.define("bool", true).set(ConvertFunction.BOOL);
        implicits.define("char", true).set(ConvertFunction.CHAR);
        implicits.define("string", true).set(ConvertFunction.STRING);
        return implicits;
    }

    /**
     * The namespace of one eval's output, under the built-ins: {@code STDOUT} bound to {@code
     * writer}, and {@code STDERR} bound to {@code System.err}.
     */
    public static Namespace withOutput(Namespace implicits, Writer writer) {
        return withOutput(
                implicits,
                writer,
                new PrintWriter(System.err, true, java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * The namespace of one eval's output, under the built-ins: {@code STDOUT} bound to {@code
     * writer} and {@code STDERR} bound to {@code errWriter} ({@code BIP051-D19}, {@code
     * BIP051-D22}). A script's root namespace goes under it.
     */
    public static Namespace withOutput(Namespace implicits, Writer writer, Writer errWriter) {
        Namespace output = implicits.enter();
        output.define("STDOUT", true)
                .set(
                        writer == null || writer instanceof PrintWriter
                                ? writer
                                : new PrintWriter(writer, true));
        output.define("STDERR", true)
                .set(
                        errWriter == null || errWriter instanceof PrintWriter
                                ? errWriter
                                : new PrintWriter(errWriter, true));
        return output;
    }
}
