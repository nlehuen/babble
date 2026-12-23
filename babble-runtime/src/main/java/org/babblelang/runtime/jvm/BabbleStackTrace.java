package org.babblelang.runtime.jvm;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.DebugIndex;
import org.babblelang.common.SourceSpan;

/**
 * Demangles JVM stack traces into source-faithful multi-frame Babble call stacks, expanding {@code
 * -dbg} synthetic SMAP inline entries via {@link DebugIndex} ({@code BIP062-D5}, {@code
 * BIP062-D7}).
 */
public final class BabbleStackTrace {
    public static final String PROPERTY = "babble.stackTrace";

    /** Stack-trace verbosity mode controlled by {@code -Dbabble.stackTrace=babble|none|full}. */
    public enum Mode {
        BABBLE,
        NONE,
        FULL;

        public static Mode parse(String value, Mode defaultMode) {
            if (value == null || value.isBlank()) {
                return defaultMode;
            }
            return switch (value.trim().toLowerCase(Locale.ROOT)) {
                case "babble" -> BABBLE;
                case "none" -> NONE;
                case "full" -> FULL;
                default -> defaultMode;
            };
        }
    }

    private BabbleStackTrace() {}

    /** Resolves {@code -Dbabble.stackTrace}, defaulting to {@link Mode#BABBLE}. */
    public static Mode resolveMode() {
        return Mode.parse(System.getProperty(PROPERTY), Mode.BABBLE);
    }

    /** Returns whether {@code className} is a Babble-generated JVM class (script, module, type). */
    public static boolean isBabbleClass(String className) {
        if (className == null || className.isEmpty()) {
            return false;
        }
        if (className.equals("babble.$Implicits")) {
            return false;
        }
        return className.startsWith("babble.") || className.startsWith("org.babblelang.generated.");
    }

    private static final String[] FILTERED_PREFIXES = {
        "org.babblelang.runtime.", "java.lang.invoke.", "jdk.internal.", "sun.reflect."
    };

    private static final String[] HOST_BOUNDARY_PREFIXES = {
        "org.babblelang.engine.",
        "org.babblelang.backend.",
        "org.babblelang.compiler.",
        "org.babblelang.batest.",
        "org.babblelang.crib."
    };

    private static final String[] HOST_BOUNDARY_EXACT = {
        "org.babblelang.Main", "org.babblelang.Repl", "org.babblelang.runtime.jvm.Launcher"
    };

    /** Returns whether {@code className} belongs to Babble's runtime or JDK reflection plumbing. */
    public static boolean isFilteredFrame(String className) {
        if (className == null || className.isEmpty()) {
            return true;
        }
        return className.equals("babble.$Implicits") || startsWithAny(className, FILTERED_PREFIXES);
    }

    private static boolean isInternalOperatorHelper(String className, String methodName) {
        return "java.lang.Math".equals(className)
                && ("floorDiv".equals(methodName) || "floorMod".equals(methodName));
    }

    /** Returns whether {@code className} is a Babble host/engine/launcher boundary frame. */
    public static boolean isHostBoundaryFrame(String className) {
        if (className == null) {
            return false;
        }
        if (startsWithAny(className, HOST_BOUNDARY_PREFIXES)) {
            return true;
        }
        for (String exact : HOST_BOUNDARY_EXACT) {
            if (exact.equals(className)) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWithAny(String s, String[] prefixes) {
        for (String p : prefixes) {
            if (s.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Extracts demangled {@link BabbleFrame} entries from {@code throwable}, expanding {@code -dbg}
     * inline chains from {@code debugIndexLookup} and preserving genuine host Java interop frames
     * called from Babble code.
     */
    public static List<BabbleFrame> extractFrames(
            Throwable throwable,
            Function<String, String> classToSourceName,
            Function<String, DebugIndex> debugIndexLookup) {
        if (throwable == null) {
            return List.of();
        }
        StackTraceElement[] raw = throwable.getStackTrace();
        if (raw == null || raw.length == 0) {
            return List.of();
        }
        // Find the outermost Babble frame so host frames below the script invocation are omitted.
        int lastBabbleIndex = -1;
        for (int i = 0; i < raw.length; i++) {
            if (isBabbleClass(raw[i].getClassName())) {
                lastBabbleIndex = i;
            }
        }
        if (lastBabbleIndex < 0) {
            return List.of();
        }

        List<BabbleFrame> frames = new ArrayList<>();
        for (int i = 0; i <= lastBabbleIndex; i++) {
            StackTraceElement el = raw[i];
            String cls = el.getClassName();
            String method = el.getMethodName();
            int line = el.getLineNumber();
            if (isBabbleClass(cls)) {
                if (line < 0 || isBridgePrologue(method)) {
                    continue;
                }
                String internal = cls.replace('.', '/');
                DebugIndex dbg = debugIndexLookup != null ? debugIndexLookup.apply(cls) : null;
                if (dbg != null && !dbg.isEmpty()) {
                    DebugIndex.InlineEntry inline = dbg.lookupInline(internal, method, line);
                    if (inline != null && !inline.frames().isEmpty()) {
                        frames.addAll(inline.frames());
                        continue;
                    }
                }
                String module = resolveModuleName(cls, el.getFileName(), classToSourceName);
                String symbol = demangleSymbol(cls, method, module, line);
                frames.add(new BabbleFrame(module, symbol, line, false));
            } else if (!isFilteredFrame(cls)
                    && !isHostBoundaryFrame(cls)
                    && !isInternalOperatorHelper(cls, method)) {
                // Genuine Java interop frame called from Babble code (e.g. ArrayList.get).
                String file = el.getFileName() != null ? el.getFileName() : cls;
                frames.add(new BabbleFrame(file, cls + "." + method, Math.max(0, line), false));
            }
        }
        return List.copyOf(frames);
    }

    /**
     * Extracts the innermost Babble {@link SourceSpan} for {@code throwable}, consulting {@link
     * DebugIndex} (inline entry first, then cold span table) before falling back to line-only.
     */
    public static SourceSpan extractInnermostSpan(
            Throwable throwable,
            String fallbackSourceName,
            int fallbackLine,
            Function<String, String> classToSourceName,
            Function<String, DebugIndex> debugIndexLookup) {
        if (throwable != null) {
            for (StackTraceElement el : throwable.getStackTrace()) {
                String cls = el.getClassName();
                int line = el.getLineNumber();
                if (!isBabbleClass(cls) || line < 0 || isBridgePrologue(el.getMethodName())) {
                    continue;
                }
                String internal = cls.replace('.', '/');
                String method = el.getMethodName();
                DebugIndex dbg = debugIndexLookup != null ? debugIndexLookup.apply(cls) : null;
                if (dbg != null && !dbg.isEmpty()) {
                    DebugIndex.InlineEntry inline = dbg.lookupInline(internal, method, line);
                    if (inline != null && inline.innermostSpan() != null) {
                        return inline.innermostSpan().toSourceSpan();
                    }
                    DebugIndex.SpanEntry spanEntry = dbg.lookupSpan(internal, method, line);
                    if (spanEntry != null) {
                        return spanEntry.toSourceSpan();
                    }
                }
                String module = resolveModuleName(cls, el.getFileName(), classToSourceName);
                return SourceSpan.lineOnly(module, line);
            }
        }
        if (fallbackSourceName != null && fallbackLine > 0) {
            return SourceSpan.lineOnly(fallbackSourceName, fallbackLine);
        }
        return fallbackSourceName != null
                ? new SourceSpan(fallbackSourceName, 0, 0, 0, 0, -1, -1)
                : SourceSpan.UNKNOWN;
    }

    private static boolean isBridgePrologue(String method) {
        return "$call".equals(method) || method.startsWith("bridge$");
    }

    private static String resolveModuleName(
            String className, String fileName, Function<String, String> classToSourceName) {
        if (classToSourceName != null) {
            String mapped = classToSourceName.apply(className);
            if (mapped != null && !mapped.isEmpty()) {
                return mapped;
            }
        }
        if (fileName != null && !fileName.isEmpty()) {
            return fileName;
        }
        return className;
    }

    /** Demangles a Babble-generated JVM class & method name per {@code BIP062} §5.1. */
    public static String demangleSymbol(
            String className, String methodName, String moduleName, int line) {
        String typeName = extractBabbleTypeName(className);
        if (methodName.startsWith("lambda$default$")) {
            String rest = stripMethodSuffix(methodName.substring("lambda$default$".length()));
            int dollar = rest.indexOf('$');
            String member =
                    dollar >= 0 && dollar + 1 < rest.length() ? rest.substring(dollar + 1) : rest;
            return typeName != null ? typeName + "." + member : member;
        }
        if (methodName.startsWith("lambda$fn$")) {
            String rest = stripMethodSuffix(methodName.substring("lambda$fn$".length()));
            int dollar = rest.indexOf('$');
            if (dollar >= 0 && dollar + 1 < rest.length()) {
                return rest.substring(dollar + 1);
            }
            return formatAnonymousFn(moduleName, line);
        }
        if (methodName.startsWith("lambda$")) {
            String rest = stripMethodSuffix(methodName.substring("lambda$".length()));
            if (rest.isEmpty() || isAllDigits(rest, 0)) {
                return formatAnonymousFn(moduleName, line);
            }
            return rest + ".<fn>";
        }
        if (typeName != null) {
            if ("<init>".equals(methodName)
                    || "$new".equals(methodName)
                    || methodName.startsWith("$new$")) {
                return typeName + ".init";
            }
            if ("<clinit>".equals(methodName)) {
                return typeName + ".<init>";
            }
            if (methodName.startsWith("m$")) {
                return typeName + "." + stripMethodSuffix(methodName.substring(2));
            }
            if (methodName.startsWith("em$")) {
                return typeName + "." + stripMethodSuffix(methodName.substring(3));
            }
            if (methodName.startsWith("bm$")) {
                return typeName + "." + stripMethodSuffix(methodName.substring(3));
            }
            return typeName + "." + stripMethodSuffix(methodName);
        }

        int fnMarker = methodName.indexOf("$fn$");
        if (fnMarker > 0) {
            // <enclosing>$fn$<id>[$spec] -> <enclosing>.<fn>
            String enclosing = methodName.substring(0, fnMarker);
            return enclosing + ".<fn>";
        }
        if ("run".equals(methodName) || methodName.startsWith("run$")) {
            return "<module>";
        }
        if (methodName.startsWith("par$")) {
            return "<parallel>";
        }
        if (methodName.startsWith("cls$")) {
            // cls$<idx>$<ClassName>[$<ctorIdx>]
            int second = methodName.indexOf('$', 4);
            if (second >= 0 && second + 1 < methodName.length()) {
                String rest = methodName.substring(second + 1);
                int third = rest.indexOf('$');
                String clsSimple = third >= 0 ? rest.substring(0, third) : rest;
                return clsSimple + ".init";
            }
        }
        if (methodName.startsWith("fn$")) {
            // fn$<id>$<name>[$spec] or anonymous fn$<id>[$spec]
            String rest = stripMethodSuffix(methodName.substring(3));
            int dollar = rest.indexOf('$');
            if (dollar >= 0 && dollar + 1 < rest.length()) {
                return rest.substring(dollar + 1);
            }
            return formatAnonymousFn(moduleName, line);
        }
        return stripMethodSuffix(methodName);
    }

    private static String formatAnonymousFn(String moduleName, int line) {
        if (moduleName != null && !moduleName.isEmpty() && line > 0) {
            return "<fn at " + moduleName + ":" + line + ">";
        }
        return "<fn>";
    }

    /** Strips trailing {@code $spec}, {@code $<digits>}, or {@code $raw} compiler suffixes. */
    private static String stripMethodSuffix(String name) {
        String s = name;
        while (true) {
            if (s.endsWith("$spec")) {
                s = s.substring(0, s.length() - "$spec".length());
            } else if (s.endsWith("$raw")) {
                s = s.substring(0, s.length() - "$raw".length());
            } else if (s.endsWith("$u0")) {
                s = s.substring(0, s.length() - "$u0".length());
            } else if (s.endsWith("$unboxed")) {
                s = s.substring(0, s.length() - "$unboxed".length());
            } else {
                int lastDollar = s.lastIndexOf('$');
                if (lastDollar > 0
                        && (isAllDigits(s, lastDollar + 1) || s.startsWith("$cc", lastDollar))) {
                    s = s.substring(0, lastDollar);
                } else {
                    break;
                }
            }
        }
        return s;
    }

    private static boolean isAllDigits(String s, int from) {
        if (from >= s.length()) {
            return false;
        }
        for (int i = from; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Extracts the Babble class/record/interface/enum/object name from a generated JVM class name
     * (e.g. {@code babble.core.vec3.Vec3} -> {@code Vec3}, {@code babble.pkg.Local$0} -> {@code
     * Local}), or {@code null} for module/script holder classes ({@code babble.core.vec3.Vec3Ba},
     * {@code org.babblelang.generated.script_1.ScriptBa}).
     */
    static String extractBabbleTypeName(String className) {
        int search = 0;
        while (search < className.length()) {
            int idx = className.indexOf('$', search);
            if (idx < 0 || idx + 2 >= className.length()) {
                break;
            }
            char tag = className.charAt(idx + 1);
            if (tag == 'C' || tag == 'I' || tag == 'O') {
                int p = idx + 2;
                while (p < className.length() && Character.isDigit(className.charAt(p))) {
                    p++;
                }
                if (p > idx + 2 && p < className.length() && className.charAt(p) == '$') {
                    String rest = className.substring(p + 1);
                    int next = rest.indexOf('$');
                    return next >= 0 ? rest.substring(0, next) : rest;
                }
            }
            search = idx + 1;
        }
        if (className.contains("$ba")
                || className.startsWith("org.babblelang.generated.Script$")
                || "babble.$Implicits".equals(className)) {
            return null;
        }
        if (className.startsWith("babble.")
                || className.startsWith("org.babblelang.generated.script_")) {
            int lastDot = className.lastIndexOf('.');
            if (lastDot <= 0 || lastDot + 1 >= className.length()) {
                return null;
            }
            String pkg = className.substring(0, lastDot);
            String simple = className.substring(lastDot + 1);
            if (isModuleHolderSimpleName(pkg, simple)) {
                return null;
            }
            int dollar = simple.lastIndexOf('$');
            if (dollar > 0 && isAllDigits(simple, dollar + 1)) {
                return simple.substring(0, dollar);
            }
            return simple;
        }
        return null;
    }

    /**
     * Returns whether {@code simple} is the synthesized module/script holder class of {@code pkg}
     * ({@code <PascalStem>Ba}, {@code <PascalStem>Ba$}, or {@code ScriptBa}).
     */
    public static boolean isModuleHolderSimpleName(String pkg, String simple) {
        if (simple.endsWith("Ba$")) {
            return true;
        }
        if (pkg.startsWith("org.babblelang.generated.script_")) {
            return "ScriptBa".equals(simple);
        }
        if (!pkg.startsWith("babble.") || !simple.endsWith("Ba")) {
            return false;
        }
        int prevDot = pkg.lastIndexOf('.');
        String stemSeg = prevDot >= 0 ? pkg.substring(prevDot + 1) : pkg;
        return simple.equals(holderSimpleNameFromPkgSegment(stemSeg));
    }

    /**
     * Deterministically derives {@code <PascalStem>Ba} from a sanitized Java package segment (the
     * exact function used by {@code BabbleCompiler.holderSimpleNameFromPkgSegment}).
     */
    public static String holderSimpleNameFromPkgSegment(String pkgSeg) {
        String s = pkgSeg;
        if (s.length() > 1
                && s.endsWith("_")
                && isJavaKeywordOrLiteral(s.substring(0, s.length() - 1))) {
            s = s.substring(0, s.length() - 1);
        }
        StringBuilder sb = new StringBuilder(s.length() + 4);
        boolean capNext = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '_') {
                capNext = true;
            } else if (capNext) {
                sb.append(Character.toUpperCase(c));
                capNext = false;
            } else {
                sb.append(c);
            }
        }
        if (sb.isEmpty() || Character.isDigit(sb.charAt(0))) {
            sb.insert(0, '_');
        }
        sb.append("Ba");
        return sb.toString();
    }

    /**
     * Returns whether {@code token} is a Java reserved keyword, boolean/null literal, or {@code _}.
     */
    public static boolean isJavaKeywordOrLiteral(String token) {
        return switch (token) {
            case "_",
                    "abstract",
                    "assert",
                    "boolean",
                    "break",
                    "byte",
                    "case",
                    "catch",
                    "char",
                    "class",
                    "const",
                    "continue",
                    "default",
                    "do",
                    "double",
                    "else",
                    "enum",
                    "extends",
                    "false",
                    "final",
                    "finally",
                    "float",
                    "for",
                    "goto",
                    "if",
                    "implements",
                    "import",
                    "instanceof",
                    "int",
                    "interface",
                    "long",
                    "native",
                    "new",
                    "null",
                    "package",
                    "private",
                    "protected",
                    "public",
                    "return",
                    "short",
                    "static",
                    "strictfp",
                    "super",
                    "switch",
                    "synchronized",
                    "this",
                    "throw",
                    "throws",
                    "transient",
                    "true",
                    "try",
                    "void",
                    "volatile",
                    "while" ->
                    true;
            default -> false;
        };
    }

    /** Formats a list of frames as indented {@code " at ..."} lines joined with {@code \n}. */
    public static String formatFrames(List<BabbleFrame> frames, boolean showInlinedTag) {
        if (frames == null || frames.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < frames.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append("    ").append(frames.get(i).format(showInlinedTag));
        }
        return sb.toString();
    }

    /** Formats the unfiltered raw JVM stack trace for {@code -Dbabble.stackTrace=full}. */
    public static String formatRawJvmStack(Throwable t) {
        if (t == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Raw JVM stack trace:\n");
        sb.append(t);
        for (StackTraceElement el : t.getStackTrace()) {
            sb.append("\n    at ").append(el);
        }
        return sb.toString();
    }
}
