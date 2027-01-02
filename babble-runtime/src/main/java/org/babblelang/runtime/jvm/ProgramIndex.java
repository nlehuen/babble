package org.babblelang.runtime.jvm;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The index of a compiled program's jar (BIP006 §5.4), the resource {@link #RESOURCE}: its main
 * module, the program's root, and for each module its key, display name, script class and exports.
 * One line each, tab-separated:
 *
 * <pre>
 * main     &lt;key&gt;
 * root     &lt;the root, relative to the jar's directory&gt;
 * module   &lt;key&gt;  &lt;display name&gt;  &lt;class&gt;  &lt;export,export,…&gt;
 * </pre>
 *
 * The root, "/"-separated, may be missing: it is where modules the jar doesn't hold are compiled
 * from, when Babble is on the class path ({@link ModuleCompiler}).
 */
public record ProgramIndex(
        String main,
        String root,
        Map<String, Entry> modules,
        String implicitsClass,
        int jdkFeature) {
    public static final String RESOURCE = "babble/modules.index";

    public ProgramIndex(String main, String root, Map<String, Entry> modules) {
        this(main, root, modules, null, 0);
    }

    public ProgramIndex(
            String main, String root, Map<String, Entry> modules, String implicitsClass) {
        this(main, root, modules, implicitsClass, 0);
    }

    /**
     * A module of the program: {@code className} is a binary name, {@code babble.lib.vec3.Vec3Ba}.
     */
    public record Entry(String key, String displayName, String className, String[] exports) {}

    public void write(Writer out) throws IOException {
        if (main != null) {
            out.write("main\t" + main + "\n");
        }
        if (root != null) {
            out.write("root\t" + root + "\n");
        }
        if (implicitsClass != null) {
            out.write("implicits\t" + implicitsClass + "\n");
        }
        if (jdkFeature > 0) {
            out.write("jdk\t" + jdkFeature + "\n");
        }
        for (Entry entry : modules.values()) {
            out.write(
                    "module\t"
                            + entry.key()
                            + "\t"
                            + entry.displayName()
                            + "\t"
                            + entry.className()
                            + "\t"
                            + String.join(",", entry.exports())
                            + "\n");
        }
    }

    public static ProgramIndex read(InputStream in) throws IOException {
        String main = null;
        String root = null;
        String implicitsClass = null;
        int jdkFeature = 0;
        Map<String, Entry> modules = new LinkedHashMap<>();
        BufferedReader reader =
                new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        for (String line = reader.readLine(); line != null; line = reader.readLine()) {
            String[] fields = line.split("\t", -1);
            if (fields[0].equals("main") && fields.length == 2) {
                main = fields[1];
            } else if (fields[0].equals("root") && fields.length == 2) {
                root = fields[1];
            } else if (fields[0].equals("implicits") && fields.length == 2) {
                implicitsClass = fields[1];
            } else if (fields[0].equals("jdk") && fields.length == 2) {
                try {
                    jdkFeature = Integer.parseInt(fields[1]);
                } catch (NumberFormatException e) {
                    throw new IOException("Not a line of " + RESOURCE + ": " + line, e);
                }
                if (jdkFeature <= 0) {
                    throw new IOException("Not a line of " + RESOURCE + ": " + line);
                }
            } else if (fields[0].equals("module") && fields.length == 5) {
                String[] exports = fields[4].isEmpty() ? new String[0] : fields[4].split(",");
                modules.put(fields[1], new Entry(fields[1], fields[2], fields[3], exports));
            } else if (!line.isEmpty()) {
                throw new IOException("Not a line of " + RESOURCE + ": " + line);
            }
        }
        if (main != null && !modules.containsKey(main)) {
            throw new IOException(RESOURCE + " names unknown main module: " + main);
        }
        return new ProgramIndex(main, root, modules, implicitsClass, jdkFeature);
    }

    @Override
    public String toString() {
        List<String> lines = new ArrayList<>();
        modules.values()
                .forEach(e ->
                        lines.add(
                                e.key()
                                        + " "
                                        + e.className()
                                        + " "
                                        + Arrays.toString(e.exports())));
        return (main != null ? "main " + main + " " : "library ") + lines;
    }
}
