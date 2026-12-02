package org.babblelang.crib;

/**
 * A coverage probe location as written in a {@code probe=} query parameter ({@code BIP041-D12},
 * {@code BIP041} §9.3):
 *
 * <ul>
 *   <li>{@code Class:line}: any bytecode of that source line ({@code Class} is a binary name,
 *       dotted or slashed);
 *   <li>{@code File.java:line}: the same, resolving the source file among the class path's classes;
 *   <li>{@code Class::method} or {@code Class::method(descriptor)}: entry into the method;
 *   <li>{@code Class:line:br}: each branch arm of the line.
 * </ul>
 */
public record CribProbeSpec(
        String text,
        Kind kind,
        String className,
        String sourceFile,
        int line,
        String method,
        String descriptor) {

    /** What a probe observes. */
    public enum Kind {
        LINE,
        METHOD,
        BRANCH
    }

    /**
     * Parses one probe location.
     *
     * @throws IllegalArgumentException with the reason when {@code text} is not a probe location
     */
    public static CribProbeSpec parse(String text) {
        String raw = text == null ? "" : text.trim();
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("Empty probe location");
        }
        int methodSep = raw.indexOf("::");
        if (methodSep >= 0) {
            String owner = raw.substring(0, methodSep);
            String rest = raw.substring(methodSep + 2);
            String name = rest;
            String descriptor = null;
            int paren = rest.indexOf('(');
            if (paren >= 0) {
                name = rest.substring(0, paren);
                descriptor = rest.substring(paren);
                if (descriptor.indexOf(')') < 0) {
                    throw new IllegalArgumentException(
                            "Invalid method descriptor in probe: " + raw);
                }
            }
            if (!isIdentifier(name)) {
                throw new IllegalArgumentException("Invalid method name in probe: " + raw);
            }
            if (isBabbleSourceOwner(owner)) {
                return new CribProbeSpec(
                        raw,
                        Kind.METHOD,
                        null,
                        validateBabbleSource(owner, raw),
                        0,
                        name,
                        descriptor);
            }
            return new CribProbeSpec(
                    raw, Kind.METHOD, className(owner, raw), null, 0, name, descriptor);
        }

        Kind kind = Kind.LINE;
        String body = raw;
        if (body.endsWith(":br")) {
            kind = Kind.BRANCH;
            body = body.substring(0, body.length() - 3);
        }
        int colon = body.lastIndexOf(':');
        if (colon <= 0 || colon == body.length() - 1) {
            throw new IllegalArgumentException(
                    "Invalid probe location: "
                            + raw
                            + " (expected Class:line, File.java:line, Class::method or"
                            + " Class:line:br)");
        }
        String owner = body.substring(0, colon);
        int line;
        try {
            line = Integer.parseInt(body.substring(colon + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid line number in probe: " + raw);
        }
        if (line <= 0) {
            throw new IllegalArgumentException("Line numbers start at 1: " + raw);
        }
        if (owner.endsWith(".java")) {
            String file = owner.substring(owner.lastIndexOf('/') + 1);
            if (!isIdentifier(file.substring(0, file.length() - 5))) {
                throw new IllegalArgumentException("Invalid source file name in probe: " + raw);
            }
            return new CribProbeSpec(raw, kind, null, file, line, null, null);
        }
        if (isBabbleSourceOwner(owner)) {
            return new CribProbeSpec(
                    raw, kind, null, validateBabbleSource(owner, raw), line, null, null);
        }
        return new CribProbeSpec(raw, kind, className(owner, raw), null, line, null, null);
    }

    private static boolean isBabbleSourceOwner(String owner) {
        return owner.endsWith(".ba")
                && !owner.startsWith("babble.std.")
                && !owner.startsWith("babble/std/");
    }

    private static String validateBabbleSource(String owner, String raw) {
        String norm = owner.replace('\\', '/');
        if (norm.isEmpty() || norm.equals(".ba") || norm.contains("..")) {
            throw new IllegalArgumentException("Invalid source file name in probe: " + raw);
        }
        for (String seg : norm.split("/", -1)) {
            if (seg.isEmpty()) {
                throw new IllegalArgumentException("Invalid source file name in probe: " + raw);
            }
            for (String part : seg.split("\\.", -1)) {
                if (!isIdentifier(part)) {
                    throw new IllegalArgumentException("Invalid source file name in probe: " + raw);
                }
            }
        }
        return norm;
    }

    private static String className(String owner, String raw) {
        String dotted = owner.replace('/', '.');
        if (dotted.isEmpty()) {
            throw new IllegalArgumentException("Missing class name in probe: " + raw);
        }
        for (String part : dotted.split("\\.", -1)) {
            if (!isIdentifier(part)) {
                throw new IllegalArgumentException("Invalid class name in probe: " + raw);
            }
        }
        return dotted;
    }

    private static boolean isIdentifier(String s) {
        if (s == null || s.isEmpty() || !Character.isJavaIdentifierStart(s.charAt(0))) {
            return "<init>".equals(s) || "<clinit>".equals(s);
        }
        for (int i = 1; i < s.length(); i++) {
            if (!Character.isJavaIdentifierPart(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
