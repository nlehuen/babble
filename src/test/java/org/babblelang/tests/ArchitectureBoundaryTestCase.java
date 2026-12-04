package org.babblelang.tests;

import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.babblelang.common.TestOnly;
import org.babblelang.runtime.jvm.Namespace;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Compiler architecture boundary and file-size ceiling tests ({@code BIP027-D9}).
 *
 * <p>Prevents architectural regression by enforcing:
 *
 * <ol>
 *   <li>Zero reverse dependencies from {@code analysis}, {@code ir}, {@code opt}, or {@code
 *       compiler} into {@code org.babblelang.engine.impl} (e.g. {@code Interpreter}).
 *   <li>AST isolation: zero {@code org.antlr} or {@code org.babblelang.parser} references in {@code
 *       ir} (outside {@code HirBuilder}), {@code opt}, {@code compiler} (outside the {@code
 *       BabbleCompiler} entry point), and AST-free {@code analysis} core classes.
 *   <li>{@code ScopeAnalysis} isolation: zero {@code ScopeAnalysis} references in {@code ir}
 *       (outside {@code HirBuilder}), {@code opt}, or {@code compiler} (outside {@code
 *       BabbleCompiler}).
 *   <li>Universal hard physical-LOC ceiling (≤ {@value #HARD_MAX_LOC} LOC) across all production
 *       source files under {@code src/main}, with a shrinking grandfather ratchet for pre-existing
 *       oversized files.
 *   <li>{@link TestOnly} members are called from tests only: no production method calls one, other
 *       than another {@code @TestOnly} member.
 * </ol>
 */
public class ArchitectureBoundaryTestCase {
    static final int HARD_MAX_LOC = 2_000;
    static final int MAX_GRANDFATHERED_SLACK = 50;

    private static final Set<String> SOURCE_EXTENSIONS = Set.of(".java", ".g4", ".ba");

    private static final Set<String> AST_FREE_ANALYSIS_CORES =
            Set.of(
                    "org/babblelang/analysis/Type",
                    "org/babblelang/analysis/FieldInitAnalysis",
                    "org/babblelang/analysis/TailCalls",
                    "org/babblelang/analysis/TypeHierarchyIndex",
                    "org/babblelang/analysis/ArgumentBinder",
                    "org/babblelang/analysis/LoweringContext",
                    "org/babblelang/analysis/LoweringAnalyzer",
                    "org/babblelang/analysis/DispatchTargetDeriver",
                    "org/babblelang/analysis/TypedEffectContext",
                    "org/babblelang/analysis/EffectHost",
                    "org/babblelang/analysis/EffectChecker",
                    "org/babblelang/analysis/ClosureEscapeClassifier",
                    "org/babblelang/analysis/CoreEffectAnalyzer",
                    "org/babblelang/analysis/CallTargetResolver",
                    "org/babblelang/analysis/BabbleCallContracts",
                    "org/babblelang/analysis/CalleeEffectResolver",
                    "org/babblelang/analysis/JavaCallLowering",
                    "org/babblelang/analysis/InitEffectAnalyzer",
                    "org/babblelang/analysis/MatchEffectAnalyzer",
                    "org/babblelang/analysis/OperatorAndLoopEffectAnalyzer",
                    "org/babblelang/analysis/TryEffectAnalyzer",
                    "org/babblelang/analysis/CollectionEffectAnalyzer",
                    "org/babblelang/analysis/InheritedAxiomChecker",
                    "org/babblelang/analysis/EffectCallGraph",
                    "org/babblelang/analysis/AlgebraicTermExtractor",
                    "org/babblelang/analysis/ScpTerminationExtractor",
                    "org/babblelang/analysis/CompilationTarget",
                    "org/babblelang/analysis/CoreCollectionSpec",
                    "org/babblelang/analysis/CoreRuntimeTypes",
                    "org/babblelang/analysis/PrimitiveKind",
                    "org/babblelang/analysis/IntBounds",
                    "org/babblelang/analysis/LoweringTargets",
                    "org/babblelang/analysis/TypeAlgebra",
                    "org/babblelang/analysis/TypeVariance",
                    "org/babblelang/analysis/JavaTypeBridge",
                    "org/babblelang/analysis/TypeDisplay",
                    "org/babblelang/analysis/OverloadSolver",
                    "org/babblelang/analysis/Reachability",
                    "org/babblelang/analysis/EffectDiagnosticPort",
                    "org/babblelang/analysis/EffectFlowState",
                    "org/babblelang/analysis/EffectEscapeRules",
                    "org/babblelang/analysis/CallContract",
                    "org/babblelang/analysis/CallTransfer",
                    "org/babblelang/analysis/CallbackTransfer",
                    "org/babblelang/analysis/JavaEffectResolver",
                    "org/babblelang/analysis/EffectFixpointDriver",
                    "org/babblelang/analysis/SymbolicEffectSummary",
                    "org/babblelang/analysis/ModalKindTable",
                    "org/babblelang/analysis/Purity",
                    "org/babblelang/analysis/HostEffects",
                    "org/babblelang/analysis/AlgebraicVerifier",
                    "org/babblelang/analysis/SizeChangeTermination",
                    "org/babblelang/analysis/MatchExhaustiveness");

    private static final Set<String> HIR_BRIDGE_CLASSES =
            Set.of("org/babblelang/compiler/BabbleCompiler");

    /**
     * Temporary high-water-mark ceilings for pre-existing {@code src/main} files above {@value
     * #HARD_MAX_LOC} physical LOC. Periodic refactorings may only lower or remove entries; once a
     * file drops to ≤ {@value #HARD_MAX_LOC} LOC, {@link
     * #productionSourcesRespectHardSizeCeiling()} fails until its stale exemption is removed.
     */
    private static final Map<String, Integer> GRANDFATHERED_CEILINGS = Map.of();

    private static Path classesDirectory() throws URISyntaxException {
        Path directory =
                Path.of(Namespace.class.getResource("Namespace.class").toURI()).getParent();
        for (int i = 0; i < Namespace.class.getPackageName().split("\\.").length; i++) {
            directory = directory.getParent();
        }
        return directory;
    }

    private static List<String> compiledClassesUnder(Path root, String packagePrefix)
            throws Exception {
        Path dir = root.resolve(packagePrefix);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        try (Stream<Path> files = Files.walk(dir)) {
            files.filter(f -> f.toString().endsWith(".class"))
                    .forEach(f -> {
                        String name = root.relativize(f).toString().replace('\\', '/');
                        result.add(name.substring(0, name.length() - ".class".length()));
                    });
        }
        return result;
    }

    private static String topLevelClass(String internalName) {
        int dollar = internalName.indexOf('$');
        return dollar >= 0 ? internalName.substring(0, dollar) : internalName;
    }

    private static boolean isAstReference(String internalName) {
        return internalName.startsWith("org/antlr/")
                || internalName.startsWith("org/babblelang/parser/");
    }

    @Test
    public void noReverseDependencyIntoInterpreterOrEngineImpl() throws Exception {
        Path root = classesDirectory();
        List<String> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder(root, "org/babblelang/analysis"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/ir"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/opt"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/compiler"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/backend/jvm"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/backend/wasm"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/runtime/wasm"));
        Assertions.assertFalse(classes.isEmpty());

        List<String> violations = new ArrayList<>();
        for (String name : classes) {
            try (InputStream in = Files.newInputStream(root.resolve(name + ".class"))) {
                for (String ref : RuntimeBoundaryTestCase.referencedClasses(in)) {
                    if (ref.startsWith("org/babblelang/engine/impl/")) {
                        violations.add(name + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void astIsolatedFromIrOptCompilerAndAnalysisCores() throws Exception {
        Path root = classesDirectory();
        List<String> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder(root, "org/babblelang/ir"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/opt"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/compiler"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/backend/jvm"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/backend/wasm"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/runtime/wasm"));
        for (String cls : compiledClassesUnder(root, "org/babblelang/analysis")) {
            if (cls.startsWith("org/babblelang/analysis/typed/")
                    || AST_FREE_ANALYSIS_CORES.contains(topLevelClass(cls))) {
                classes.add(cls);
            }
        }
        Assertions.assertFalse(classes.isEmpty());

        List<String> violations = new ArrayList<>();
        for (String name : classes) {
            String top = topLevelClass(name);
            if (HIR_BRIDGE_CLASSES.contains(top)) {
                continue;
            }
            try (InputStream in = Files.newInputStream(root.resolve(name + ".class"))) {
                for (String ref : RuntimeBoundaryTestCase.referencedClasses(in)) {
                    if (isAstReference(ref)) {
                        violations.add(name + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void scopeAnalysisIsolatedFromIrOptAndCompiler() throws Exception {
        Path root = classesDirectory();
        List<String> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder(root, "org/babblelang/ir"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/opt"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/compiler"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/backend/jvm"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/backend/wasm"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/runtime/wasm"));
        Assertions.assertFalse(classes.isEmpty());

        List<String> violations = new ArrayList<>();
        for (String name : classes) {
            String top = topLevelClass(name);
            if (HIR_BRIDGE_CLASSES.contains(top)) {
                continue;
            }
            try (InputStream in = Files.newInputStream(root.resolve(name + ".class"))) {
                for (String ref : RuntimeBoundaryTestCase.referencedClasses(in)) {
                    if (topLevelClass(ref).equals("org/babblelang/analysis/ScopeAnalysis")) {
                        violations.add(name + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    private static boolean isProductionSource(Path path) {
        String name = path.getFileName().toString();
        for (String ext : SOURCE_EXTENSIONS) {
            if (name.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void productionSourcesRespectHardSizeCeiling() throws Exception {
        Path srcMain = Path.of("src/main");
        Assertions.assertTrue(Files.isDirectory(srcMain), "Missing source root: " + srcMain);

        Map<String, Long> lineCounts = new TreeMap<>();
        try (Stream<Path> files = Files.walk(srcMain)) {
            files.filter(Files::isRegularFile)
                    .filter(ArchitectureBoundaryTestCase::isProductionSource)
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(path -> {
                        String rel = path.toString().replace('\\', '/');
                        try (Stream<String> stream = Files.lines(path)) {
                            lineCounts.put(rel, stream.count());
                        } catch (Exception e) {
                            throw new RuntimeException("Failed to read " + rel, e);
                        }
                    });
        }
        Assertions.assertFalse(lineCounts.isEmpty());

        List<String> violations = new ArrayList<>();
        for (Map.Entry<String, Long> entry : lineCounts.entrySet()) {
            String rel = entry.getKey();
            long lines = entry.getValue();
            int ceiling = GRANDFATHERED_CEILINGS.getOrDefault(rel, HARD_MAX_LOC);
            if (lines > ceiling) {
                String label =
                        GRANDFATHERED_CEILINGS.containsKey(rel)
                                ? "grandfathered ceiling"
                                : "hard limit";
                violations.add(rel + " has " + lines + " LOC (" + label + " is " + ceiling + ")");
            }
        }
        for (Map.Entry<String, Integer> entry : new TreeMap<>(GRANDFATHERED_CEILINGS).entrySet()) {
            String rel = entry.getKey();
            int ceiling = entry.getValue();
            Long lines = lineCounts.get(rel);
            if (lines == null) {
                violations.add("Stale GRANDFATHERED_CEILINGS entry (missing file): " + rel);
            } else if (lines <= HARD_MAX_LOC) {
                violations.add(
                        "Stale GRANDFATHERED_CEILINGS entry ("
                                + lines
                                + " <= "
                                + HARD_MAX_LOC
                                + " LOC, remove exemption): "
                                + rel);
            } else if (ceiling <= HARD_MAX_LOC) {
                violations.add(
                        "Invalid GRANDFATHERED_CEILINGS entry (ceiling "
                                + ceiling
                                + " <= "
                                + HARD_MAX_LOC
                                + "): "
                                + rel);
            } else if (ceiling - lines > MAX_GRANDFATHERED_SLACK) {
                violations.add(
                        "Loose GRANDFATHERED_CEILINGS entry ("
                                + lines
                                + " LOC vs ceiling "
                                + ceiling
                                + ", slack > "
                                + MAX_GRANDFATHERED_SLACK
                                + "; tighten ceiling to "
                                + lines
                                + "): "
                                + rel);
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void effectCheckerIsolatesReflection() throws Exception {
        Path root = classesDirectory();
        Set<String> reflectionFreeEffectClasses =
                Set.of(
                        "org/babblelang/analysis/EffectChecker",
                        "org/babblelang/analysis/CoreEffectAnalyzer",
                        "org/babblelang/analysis/EffectFlowState",
                        "org/babblelang/analysis/EffectEscapeRules",
                        "org/babblelang/analysis/EffectDiagnosticPort",
                        "org/babblelang/analysis/CallContract",
                        "org/babblelang/analysis/CallTransfer",
                        "org/babblelang/analysis/CallbackTransfer",
                        "org/babblelang/analysis/CallTargetResolver");
        List<String> violations = new ArrayList<>();
        for (String name : compiledClassesUnder(root, "org/babblelang/analysis")) {
            if (!reflectionFreeEffectClasses.contains(topLevelClass(name))) {
                continue;
            }
            try (InputStream in = Files.newInputStream(root.resolve(name + ".class"))) {
                for (String ref : RuntimeBoundaryTestCase.referencedClasses(in)) {
                    if (ref.startsWith("java/lang/reflect/")) {
                        violations.add(name + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void wasmBackendFreeOfAsm() throws Exception {
        Path root = classesDirectory();
        List<String> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder(root, "org/babblelang/backend/wasm"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/runtime/wasm"));
        Assertions.assertFalse(classes.isEmpty());
        List<String> violations = new ArrayList<>();
        for (String name : classes) {
            try (InputStream in = Files.newInputStream(root.resolve(name + ".class"))) {
                for (String ref : RuntimeBoundaryTestCase.referencedClasses(in)) {
                    if (ref.startsWith("org/objectweb/asm/")) {
                        violations.add(name + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void wasmBackendFreeOfJvmBackend() throws Exception {
        Path root = classesDirectory();
        List<String> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder(root, "org/babblelang/backend/wasm"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/runtime/wasm"));
        Assertions.assertFalse(classes.isEmpty());
        List<String> violations = new ArrayList<>();
        for (String name : classes) {
            try (InputStream in = Files.newInputStream(root.resolve(name + ".class"))) {
                for (String ref : RuntimeBoundaryTestCase.referencedClasses(in)) {
                    if (ref.startsWith("org/babblelang/backend/jvm/")
                            || ref.startsWith("org/babblelang/runtime/jvm/")) {
                        violations.add(name + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void jvmBackendFreeOfWasmBackend() throws Exception {
        Path root = classesDirectory();
        List<String> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder(root, "org/babblelang/backend/jvm"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/runtime/jvm"));
        Assertions.assertFalse(classes.isEmpty());
        List<String> violations = new ArrayList<>();
        for (String name : classes) {
            try (InputStream in = Files.newInputStream(root.resolve(name + ".class"))) {
                for (String ref : RuntimeBoundaryTestCase.referencedClasses(in)) {
                    if (ref.startsWith("org/babblelang/backend/wasm/")
                            || ref.startsWith("org/babblelang/runtime/wasm/")) {
                        violations.add(name + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void irOptAndCompilerDriverFreeOfAsm() throws Exception {
        Path root = classesDirectory();
        List<String> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder(root, "org/babblelang/ir"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/opt"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/compiler"));
        Assertions.assertFalse(classes.isEmpty());
        List<String> violations = new ArrayList<>();
        for (String name : classes) {
            try (InputStream in = Files.newInputStream(root.resolve(name + ".class"))) {
                for (String ref : RuntimeBoundaryTestCase.referencedClasses(in)) {
                    if (ref.startsWith("org/objectweb/asm/")) {
                        violations.add(name + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void coreEngineAndCompilerFreeOfBackendsAndBabbleBabble() throws Exception {
        Path root = classesDirectory();
        List<String> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder(root, "org/babblelang/engine"));
        classes.addAll(compiledClassesUnder(root, "org/babblelang/compiler"));
        Assertions.assertFalse(classes.isEmpty());
        List<String> violations = new ArrayList<>();
        for (String name : classes) {
            try (InputStream in = Files.newInputStream(root.resolve(name + ".class"))) {
                for (String ref : RuntimeBoundaryTestCase.referencedClasses(in)) {
                    if (ref.startsWith("org/babblelang/backend/jvm/")
                            || ref.startsWith("org/babblelang/backend/wasm/")
                            || ref.startsWith("org/babblelang/runtime/wasm/")
                            || ref.startsWith("org/babblelang/babblebabble/")) {
                        violations.add(name + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    private static final String TEST_ONLY = Type.getDescriptor(TestOnly.class);

    /**
     * Every production class under {@code org/babblelang}, read with its code, by internal name.
     */
    private static Map<String, ClassNode> productionClasses() throws Exception {
        Path root = classesDirectory();
        Map<String, ClassNode> classes = new HashMap<>();
        for (String name : compiledClassesUnder(root, "org/babblelang")) {
            try (InputStream in = Files.newInputStream(root.resolve(name + ".class"))) {
                ClassNode node = new ClassNode();
                new ClassReader(in).accept(node, ClassReader.SKIP_FRAMES);
                classes.put(node.name, node);
            }
        }
        return classes;
    }

    private static boolean isTestOnly(MethodNode method) {
        if (method.invisibleAnnotations != null) {
            for (AnnotationNode annotation : method.invisibleAnnotations) {
                if (annotation.desc.equals(TEST_ONLY)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The {@code @TestOnly} member {@code owner.name desc} resolves to, looking up the superclasses
     * a call through a subclass names, or null.
     */
    private static String testOnlyTarget(
            Map<String, ClassNode> classes,
            Set<String> testOnly,
            String owner,
            String name,
            String desc) {
        for (String c = owner; c != null; ) {
            String key = c + "." + name + desc;
            if (testOnly.contains(key)) {
                return key;
            }
            ClassNode node = classes.get(c);
            c = node == null ? null : node.superName;
        }
        return null;
    }

    @Test
    public void testOnlyMembersCalledFromTestsOnly() throws Exception {
        Map<String, ClassNode> classes = productionClasses();
        Assertions.assertFalse(classes.isEmpty());
        Set<String> testOnly = new HashSet<>();
        // A lambda's body is compiled to a synthetic lambda$<enclosing>$N method: it belongs to
        // the member that encloses it.
        Set<String> testOnlyNames = new HashSet<>();
        for (ClassNode cls : classes.values()) {
            for (MethodNode method : cls.methods) {
                if (isTestOnly(method)) {
                    testOnly.add(cls.name + "." + method.name + method.desc);
                    testOnlyNames.add(
                            cls.name + "." + (method.name.equals("<init>") ? "new" : method.name));
                }
            }
        }
        List<String> violations = new ArrayList<>();
        for (ClassNode cls : classes.values()) {
            for (MethodNode method : cls.methods) {
                if (isTestOnly(method)) {
                    continue;
                }
                String[] lambda = method.name.split("\\$");
                if (lambda.length == 3
                        && lambda[0].equals("lambda")
                        && testOnlyNames.contains(cls.name + "." + lambda[1])) {
                    continue;
                }
                for (AbstractInsnNode insn : method.instructions) {
                    List<String> targets = new ArrayList<>();
                    if (insn instanceof MethodInsnNode call) {
                        targets.add(
                                testOnlyTarget(
                                        classes, testOnly, call.owner, call.name, call.desc));
                    } else if (insn instanceof InvokeDynamicInsnNode indy) {
                        for (Object arg : indy.bsmArgs) {
                            if (arg instanceof Handle handle) {
                                targets.add(
                                        testOnlyTarget(
                                                classes,
                                                testOnly,
                                                handle.getOwner(),
                                                handle.getName(),
                                                handle.getDesc()));
                            }
                        }
                    } else if (insn instanceof LdcInsnNode ldc
                            && ldc.cst instanceof Handle handle) {
                        targets.add(
                                testOnlyTarget(
                                        classes,
                                        testOnly,
                                        handle.getOwner(),
                                        handle.getName(),
                                        handle.getDesc()));
                    }
                    for (String target : targets) {
                        if (target != null) {
                            violations.add(
                                    cls.name + "." + method.name + method.desc + " -> " + target);
                        }
                    }
                }
            }
        }
        Assertions.assertEquals(
                List.of(),
                violations.stream().sorted().toList(),
                "Production code calls @TestOnly members: remove the mark, or the call");
    }
}
