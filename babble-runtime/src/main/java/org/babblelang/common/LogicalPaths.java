package org.babblelang.common;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Module paths that are not files: "/"-separated, relative to a root, with "." and ".." resolved
 * and no way above the root. What the engine's {@code MapModuleSource}, {@code
 * ClassPathModuleSource} and rooted {@code FileModuleSource} use for keys and display names, and
 * what a compiled program resolves its imports with (docs/design/bip006_module-sources-and-aot.md
 * §5.4).
 */
public final class LogicalPaths {
    /** File extension for Babble source modules. */
    public static final String EXTENSION = ".ba";

    /**
     * Logical prefix for standard library modules ({@code import("std/math")}, {@code BIP051-D3}).
     */
    public static final String STD_PREFIX = "std/";

    private LogicalPaths() {}

    /**
     * True when {@code name} names a standard library module ({@code std/<path>} without {@code
     * .ba}).
     */
    public static boolean isStdPath(String name) {
        return name != null
                && name.startsWith(STD_PREFIX)
                && name.length() > STD_PREFIX.length()
                && !name.endsWith(EXTENSION);
    }

    /** True when {@code name} mistakenly adds a {@code .ba} suffix to a {@code std/...} import. */
    public static boolean isStdWithBaExtension(String name) {
        return name != null
                && name.startsWith(STD_PREFIX)
                && name.length() > STD_PREFIX.length() + EXTENSION.length()
                && name.endsWith(EXTENSION);
    }

    /**
     * True when {@code import(name)} targets a Babble module (either {@code *.ba} or {@code
     * std/...}).
     */
    public static boolean isBabbleModulePath(String name) {
        return name != null && (name.endsWith(EXTENSION) || isStdPath(name));
    }

    /**
     * The path an import names, from the importing module's path: relative to its directory, or to
     * the root when the name starts with "/" or there is no importer. Null when the name goes above
     * the root.
     */
    public static String resolve(String name, String importer) {
        String base = name.startsWith("/") || importer == null ? "" : directory(importer);
        return normalize(base + name);
    }

    /**
     * "a/./b/../c.ba" as "a/c.ba", without a leading "/", or null when it goes above the root or
     * names nothing.
     */
    public static String normalize(String path) {
        Deque<String> parts = new ArrayDeque<>();
        for (String part : path.replace('\\', '/').split("/")) {
            if (part.equals("..")) {
                if (parts.isEmpty()) {
                    return null;
                }
                parts.removeLast();
            } else if (!part.isEmpty() && !part.equals(".")) {
                parts.addLast(part);
            }
        }
        return parts.isEmpty() ? null : String.join("/", parts);
    }

    private static String directory(String path) {
        return path.substring(0, path.lastIndexOf('/') + 1);
    }
}
