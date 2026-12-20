package org.babblelang.crib;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.LineNumber;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.babblelang.batest.CoverageScopes;

/**
 * Resolves {@link CribProbeSpec}s against the class files on the worker class path using JDK 25
 * {@link ClassFile}, before any trial runs ({@code BIP041-D12}).
 *
 * <p>A probe naming an unknown class, a class outside the class path (a JDK class, or one generated
 * at run time), a line without bytecode, a line without branches ({@code :br}), a method without
 * code, or an ambiguous source file is rejected with the reason, so a typo can't masquerade as
 * <em>unreached</em>. The exact bytecode locations are computed later by the debugger, from the
 * classes the worker actually loaded ({@link CribDebugSession}).
 */
public final class CribProbeResolver {

    /** A probe validated against the class path or the compiled stdlib catalog. */
    public record ResolvedProbe(
            int index,
            CribProbeSpec spec,
            String hostClass,
            List<String> classes,
            CoverageScopes.Scope scope,
            boolean onceOnly,
            boolean dynamic) {

        public ResolvedProbe(
                int index,
                CribProbeSpec spec,
                String hostClass,
                List<String> classes,
                CoverageScopes.Scope scope,
                boolean onceOnly) {
            this(index, spec, hostClass, classes, scope, onceOnly, false);
        }

        public String location() {
            return spec.text();
        }
    }

    private static volatile Map<String, List<String>> topLevelIndex;

    private final ClassLoader loader;

    public CribProbeResolver() {
        this(CribProbeResolver.class.getClassLoader());
    }

    CribProbeResolver(ClassLoader loader) {
        this.loader = loader;
    }

    /**
     * Resolves the probe locations of a request, in order.
     *
     * @throws IllegalArgumentException with the reason for the first probe that doesn't resolve
     */
    public List<ResolvedProbe> resolveAll(List<String> locations) {
        List<ResolvedProbe> resolved = new ArrayList<>(locations.size());
        Set<String> seen = new LinkedHashSet<>();
        for (String location : locations) {
            CribProbeSpec spec = CribProbeSpec.parse(location);
            if (!seen.add(spec.text())) {
                throw new IllegalArgumentException("Duplicate probe: " + spec.text());
            }
            resolved.add(resolve(resolved.size(), spec));
        }
        return resolved;
    }

    ResolvedProbe resolve(int index, CribProbeSpec spec) {
        if ((spec.sourceFile() != null && spec.sourceFile().endsWith(".ba"))
                || (spec.className() != null && spec.className().startsWith("babble.std."))) {
            return resolveStdlib(index, spec);
        }
        String className = spec.className();
        if (className == null) {
            className = classOfSourceFile(spec);
        }
        ClassModel named = read(className, spec);
        String host =
                named.findAttribute(Attributes.nestHost())
                        .map(nh -> nh.nestHost().asInternalName().replace('/', '.'))
                        .orElse(null);
        String hostClass = host != null ? host : className;
        CoverageScopes.Scope scope = CoverageScopes.scopeOf(hostClass);

        if (spec.kind() == CribProbeSpec.Kind.METHOD) {
            boolean found = false;
            boolean onceOnly = true;
            for (MethodModel m : named.methods()) {
                String mName = m.methodName().stringValue();
                if (mName.equals(spec.method())
                        && (spec.descriptor() == null
                                || m.methodType().stringValue().equals(spec.descriptor()))) {
                    if (m.code().isEmpty()) {
                        throw new IllegalArgumentException(
                                "Method without code in probe: " + spec.text());
                    }
                    found = true;
                    onceOnly &= mName.equals("<clinit>");
                }
            }
            if (!found) {
                throw new IllegalArgumentException(
                        "No method "
                                + spec.method()
                                + (spec.descriptor() != null ? spec.descriptor() : "")
                                + " in "
                                + className
                                + ": "
                                + spec.text());
            }
            return new ResolvedProbe(index, spec, hostClass, List.of(className), scope, onceOnly);
        }

        // A source line resolves against every class compiled from the same file: the nest host
        // and its nest members (nested, anonymous and local classes; lambda bodies are methods of
        // the class that declares them).
        ClassModel hostNode = host != null ? read(host, spec) : named;
        List<String> classes = new ArrayList<>();
        classes.add(hostClass);
        hostNode.findAttribute(Attributes.nestMembers())
                .ifPresent(nm -> {
                    for (ClassEntry member : nm.nestMembers()) {
                        classes.add(member.asInternalName().replace('/', '.'));
                    }
                });
        boolean hasCode = false;
        boolean hasBranch = false;
        boolean onceOnly = true;
        for (String cls : classes) {
            ClassModel node = cls.equals(hostClass) ? hostNode : read(cls, spec);
            for (MethodModel m : node.methods()) {
                LineScan scan = scanLine(m, spec.line());
                if (scan.hasCode) {
                    hasCode = true;
                    hasBranch |= scan.hasBranch;
                    onceOnly &= m.methodName().stringValue().equals("<clinit>");
                }
            }
        }
        if (!hasCode) {
            throw new IllegalArgumentException(
                    "No executable code at line "
                            + spec.line()
                            + " of "
                            + hostClass
                            + ": "
                            + spec.text());
        }
        if (spec.kind() == CribProbeSpec.Kind.BRANCH && !hasBranch) {
            throw new IllegalArgumentException(
                    "No branch at line " + spec.line() + " of " + hostClass + ": " + spec.text());
        }
        return new ResolvedProbe(index, spec, hostClass, List.copyOf(classes), scope, onceOnly);
    }

    private ResolvedProbe resolveStdlib(int index, CribProbeSpec spec) {
        CribStdlibCatalog catalog = CribStdlibCatalog.get();
        CribStdlibCatalog.Entry entry =
                spec.sourceFile() != null
                        ? catalog.findBySourceFile(spec.sourceFile(), spec.text())
                        : catalog.findByClassOrDisplay(spec.className());
        if (entry == null) {
            throw new IllegalArgumentException(
                    "Unknown stdlib class " + spec.className() + " in probe: " + spec.text());
        }
        String hostClass = entry.displayName();
        CoverageScopes.Scope scope = CoverageScopes.Scope.STDLIB;

        if (spec.kind() == CribProbeSpec.Kind.METHOD) {
            List<String> matchingClasses = new ArrayList<>();
            boolean onceOnly = true;
            for (ClassModel node : entry.classes()) {
                boolean classHasMatch = false;
                for (MethodModel m : node.methods()) {
                    String mName = m.methodName().stringValue();
                    if (mName.equals(spec.method())
                            && (spec.descriptor() == null
                                    || m.methodType().stringValue().equals(spec.descriptor()))) {
                        if (m.code().isEmpty()) {
                            throw new IllegalArgumentException(
                                    "Method without code in probe: " + spec.text());
                        }
                        classHasMatch = true;
                        onceOnly &= mName.equals("<clinit>");
                    }
                }
                if (classHasMatch) {
                    matchingClasses.add(node.thisClass().asInternalName().replace('/', '.'));
                }
            }
            if (matchingClasses.isEmpty()) {
                throw new IllegalArgumentException(
                        "No method "
                                + spec.method()
                                + (spec.descriptor() != null ? spec.descriptor() : "")
                                + " in "
                                + hostClass
                                + ": "
                                + spec.text());
            }
            return new ResolvedProbe(
                    index, spec, hostClass, List.copyOf(matchingClasses), scope, onceOnly, true);
        }

        List<String> lineClasses = new ArrayList<>();
        List<String> branchClasses = new ArrayList<>();
        boolean onceOnly = true;
        for (ClassModel node : entry.classes()) {
            boolean classHasCode = false;
            boolean classHasBranch = false;
            for (MethodModel m : node.methods()) {
                LineScan scan = scanLine(m, spec.line());
                if (scan.hasCode) {
                    classHasCode = true;
                    classHasBranch |= scan.hasBranch;
                    onceOnly &= m.methodName().stringValue().equals("<clinit>");
                }
            }
            String binary = node.thisClass().asInternalName().replace('/', '.');
            if (classHasCode) {
                lineClasses.add(binary);
            }
            if (classHasBranch) {
                branchClasses.add(binary);
            }
        }
        if (lineClasses.isEmpty()) {
            throw new IllegalArgumentException(
                    "No executable code at line "
                            + spec.line()
                            + " of "
                            + hostClass
                            + ": "
                            + spec.text());
        }
        if (spec.kind() == CribProbeSpec.Kind.BRANCH && branchClasses.isEmpty()) {
            throw new IllegalArgumentException(
                    "No branch at line " + spec.line() + " of " + hostClass + ": " + spec.text());
        }
        List<String> targetClasses =
                spec.kind() == CribProbeSpec.Kind.BRANCH ? branchClasses : lineClasses;
        return new ResolvedProbe(
                index, spec, hostClass, List.copyOf(targetClasses), scope, onceOnly, true);
    }

    private record LineScan(boolean hasCode, boolean hasBranch) {}

    private static LineScan scanLine(MethodModel m, int line) {
        CodeModel code = m.code().orElse(null);
        if (code == null) {
            return new LineScan(false, false);
        }
        int current = -1;
        boolean hasCode = false;
        boolean hasBranch = false;
        for (CodeElement elem : code.elementList()) {
            if (elem instanceof LineNumber ln) {
                current = ln.line();
                continue;
            }
            if (current != line || !(elem instanceof Instruction insn)) {
                continue;
            }
            hasCode = true;
            if (insn instanceof BranchInstruction bi
                    && bi.opcode() != Opcode.GOTO
                    && bi.opcode() != Opcode.GOTO_W) {
                hasBranch = true;
            } else if (insn instanceof TableSwitchInstruction
                    || insn instanceof LookupSwitchInstruction) {
                hasBranch = true;
            }
        }
        return new LineScan(hasCode, hasBranch);
    }

    private ClassModel read(String className, CribProbeSpec spec) {
        String resource = className.replace('.', '/') + ".class";
        URL url = loader.getResource(resource);
        if (url == null) {
            throw new IllegalArgumentException(
                    "Unknown class " + className + " in probe: " + spec.text());
        }
        String protocol = url.getProtocol();
        if (!"file".equals(protocol) && !"jar".equals(protocol)) {
            throw new IllegalArgumentException(
                    "Class "
                            + className
                            + " is not on the worker class path ("
                            + protocol
                            + ") in probe: "
                            + spec.text());
        }
        try (InputStream in = url.openStream()) {
            return ClassFile.of().parse(in.readAllBytes());
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "Cannot read class " + className + " in probe: " + spec.text());
        }
    }

    private static String classOfSourceFile(CribProbeSpec spec) {
        String simple = spec.sourceFile().substring(0, spec.sourceFile().length() - 5);
        List<String> candidates = topLevelIndex().getOrDefault(simple, List.of());
        if (candidates.isEmpty()) {
            throw new IllegalArgumentException(
                    "No class compiled from "
                            + spec.sourceFile()
                            + " on the worker class path: "
                            + spec.text());
        }
        if (candidates.size() > 1) {
            throw new IllegalArgumentException(
                    "Ambiguous source file "
                            + spec.sourceFile()
                            + " ("
                            + String.join(", ", candidates)
                            + "): "
                            + spec.text());
        }
        return candidates.get(0);
    }

    /** Top-level class simple name to binary names, over the class path's directories and jars. */
    private static Map<String, List<String>> topLevelIndex() {
        Map<String, List<String>> index = topLevelIndex;
        if (index == null) {
            synchronized (CribProbeResolver.class) {
                index = topLevelIndex;
                if (index == null) {
                    index = buildIndex(System.getProperty("java.class.path", ""));
                    topLevelIndex = index;
                }
            }
        }
        return index;
    }

    private static Map<String, List<String>> buildIndex(String classPath) {
        Map<String, Set<String>> found = new TreeMap<>();
        for (String entry : classPath.split(File.pathSeparator)) {
            if (entry.isBlank()) {
                continue;
            }
            Path path = Path.of(entry);
            if (Files.isDirectory(path)) {
                try (Stream<Path> files = Files.walk(path)) {
                    files.filter(f -> f.toString().endsWith(".class"))
                            .forEach(f -> addEntry(found, path.relativize(f).toString()));
                } catch (IOException ignored) {
                    // An unreadable class path entry contributes nothing.
                }
            } else if (Files.isRegularFile(path) && entry.endsWith(".jar")) {
                try (JarFile jar = new JarFile(path.toFile())) {
                    Enumeration<JarEntry> entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        String name = entries.nextElement().getName();
                        if (name.endsWith(".class")) {
                            addEntry(found, name);
                        }
                    }
                } catch (IOException ignored) {
                    // An unreadable class path entry contributes nothing.
                }
            }
        }
        Map<String, List<String>> index = new TreeMap<>();
        found.forEach((k, v) -> index.put(k, List.copyOf(v)));
        return index;
    }

    private static void addEntry(Map<String, Set<String>> found, String relative) {
        String internal = relative.replace(File.separatorChar, '/');
        internal = internal.substring(0, internal.length() - ".class".length());
        if (internal.startsWith("META-INF/") || internal.indexOf('$') >= 0) {
            return;
        }
        if (internal.endsWith("module-info") || internal.endsWith("package-info")) {
            return;
        }
        String simple = internal.substring(internal.lastIndexOf('/') + 1);
        found.computeIfAbsent(simple, k -> new LinkedHashSet<>()).add(internal.replace('/', '.'));
    }
}
