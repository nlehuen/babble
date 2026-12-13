package org.babblelang.tests;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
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
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.babblelang.common.TestOnly;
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
 * Compiler architecture boundary, zero-split-package, and file-size ceiling tests ({@code
 * BIP027-D9}, {@code BIP055-D8}, {@code BIP055-D9}).
 *
 * <p>Cross-module isolation ({@code babble-runtime} vs compiler, {@code babble-backend-jvm} vs
 * {@code babble-backend-wasm}) is enforced at compile time by Maven's reactor DAG. This suite scans
 * all production reactor modules to enforce intra-module and repo-wide invariants:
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
 *   <li>Zero split packages across all production Maven modules ({@code BIP055-D9}).
 *   <li>Universal hard physical-LOC ceiling (≤ {@value #HARD_MAX_LOC} LOC) across all production
 *       source files under {@code <module>/src/main}, with a shrinking grandfather ratchet.
 *   <li>{@link TestOnly} members are called from tests only: no production method calls one, other
 *       than another {@code @TestOnly} member.
 * </ol>
 */
public class ArchitectureBoundaryTestCase {
    static final int HARD_MAX_LOC = 2_000;
    static final int MAX_GRANDFATHERED_SLACK = 50;

    private static final Pattern DESCRIPTOR_CLASS = Pattern.compile("L([A-Za-z_$][\\w/$]*);");
    private static final Set<String> SOURCE_EXTENSIONS = Set.of(".java", ".g4", ".ba");

    private static final Set<String> AST_FREE_ANALYSIS_CORES =
            Set.of(
                    "org/babblelang/analysis/model/Type",
                    "org/babblelang/analysis/model/TypeDescriptor",
                    "org/babblelang/analysis/model/ModuleDescriptor",
                    "org/babblelang/analysis/model/VariableKind",
                    "org/babblelang/analysis/model/EffectSet",
                    "org/babblelang/analysis/model/CoreCollectionSpec",
                    "org/babblelang/analysis/model/PrimitiveKind",
                    "org/babblelang/analysis/model/IntBounds",
                    "org/babblelang/analysis/model/IntBoundsArithmetic",
                    "org/babblelang/analysis/model/LoweringTargets",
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
                    "org/babblelang/analysis/MemberReadEffectAnalyzer",
                    "org/babblelang/analysis/BorrowLiveness",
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
                    "org/babblelang/analysis/CoreRuntimeTypes",
                    "org/babblelang/analysis/TypeAlgebra",
                    "org/babblelang/analysis/TypeVariance",
                    "org/babblelang/analysis/JavaTypeBridge",
                    "org/babblelang/analysis/TypeDisplay",
                    "org/babblelang/analysis/OverloadSolver",
                    "org/babblelang/analysis/AliasHeap",
                    "org/babblelang/analysis/CaptureInfo",
                    "org/babblelang/analysis/EffectDiagnosticPort",
                    "org/babblelang/analysis/EffectFlowState",
                    "org/babblelang/analysis/EvalResult",
                    "org/babblelang/analysis/CapabilityVerifier",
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
                    "org/babblelang/analysis/MatchExhaustiveness",
                    "org/babblelang/analysis/ValueEqualityOverlap",
                    "org/babblelang/analysis/TypedBugPatternAnalyzer",
                    "org/babblelang/analysis/UnusedDeclarationAnalyzer",
                    "org/babblelang/analysis/GenericTypeParamAnalyzer",
                    "org/babblelang/analysis/CallArgumentBugAnalyzer");

    private static final Set<String> HIR_BRIDGE_CLASSES =
            Set.of("org/babblelang/compiler/BabbleCompiler");

    private static final Map<String, Integer> GRANDFATHERED_CEILINGS = Map.of();

    private record CompiledClass(String module, String internalName, Path classFile) {}

    private static List<CompiledClass> compiledClassesUnder(String packagePrefix) throws Exception {
        List<CompiledClass> result = new ArrayList<>();
        for (Path modDir : RepoPaths.existingModuleDirs()) {
            Path classesRoot = modDir.resolve("target/classes");
            Path dir = classesRoot.resolve(packagePrefix);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            String modName = modDir.getFileName().toString();
            try (Stream<Path> files = Files.walk(dir)) {
                files.filter(f -> f.toString().endsWith(".class"))
                        .forEach(f -> {
                            String rel = classesRoot.relativize(f).toString().replace('\\', '/');
                            String internal = rel.substring(0, rel.length() - ".class".length());
                            result.add(new CompiledClass(modName, internal, f));
                        });
            }
        }
        return result;
    }

    /** Every class a class file names: in class constants, and in descriptors and signatures. */
    private static Set<String> referencedClasses(InputStream classFile) throws IOException {
        DataInputStream in = new DataInputStream(classFile);
        Assertions.assertEquals(0xCAFEBABE, in.readInt());
        in.readUnsignedShort();
        in.readUnsignedShort();
        int count = in.readUnsignedShort();
        String[] utf8 = new String[count];
        List<Integer> classNameIndexes = new ArrayList<>();
        for (int i = 1; i < count; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1 -> utf8[i] = in.readUTF();
                case 7 -> classNameIndexes.add(in.readUnsignedShort());
                case 8, 16, 19, 20 -> in.readUnsignedShort();
                case 15 -> {
                    in.readUnsignedByte();
                    in.readUnsignedShort();
                }
                case 3, 4, 9, 10, 11, 12, 17, 18 -> in.readInt();
                case 5, 6 -> {
                    in.readLong();
                    i++;
                }
                default -> throw new IOException("Unknown constant pool tag " + tag);
            }
        }
        Set<String> result = new TreeSet<>();
        for (int index : classNameIndexes) {
            String name = utf8[index];
            if (name.startsWith("[")) {
                Matcher m = DESCRIPTOR_CLASS.matcher(name);
                while (m.find()) {
                    result.add(m.group(1));
                }
            } else {
                result.add(name);
            }
        }
        for (String constant : utf8) {
            if (constant != null
                    && (constant.startsWith("(")
                            || constant.startsWith("L")
                            || constant.startsWith("["))) {
                Matcher m = DESCRIPTOR_CLASS.matcher(constant);
                while (m.find()) {
                    result.add(m.group(1));
                }
            }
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
    public void noSplitPackagesAcrossProductionModules() throws Exception {
        Map<String, Set<String>> modulesByPackage = new TreeMap<>();
        for (Path modDir : RepoPaths.existingModuleDirs()) {
            Path classesRoot = modDir.resolve("target/classes");
            if (!Files.isDirectory(classesRoot)) {
                continue;
            }
            String modName = modDir.getFileName().toString();
            try (Stream<Path> files = Files.walk(classesRoot)) {
                files.filter(Files::isRegularFile)
                        .filter(f -> f.toString().endsWith(".class"))
                        .forEach(f -> {
                            String rel = classesRoot.relativize(f).toString().replace('\\', '/');
                            if (rel.equals("module-info.class")) {
                                return;
                            }
                            int slash = rel.lastIndexOf('/');
                            String pkg = slash < 0 ? "" : rel.substring(0, slash).replace('/', '.');
                            modulesByPackage
                                    .computeIfAbsent(pkg, k -> new TreeSet<>())
                                    .add(modName);
                        });
            }
        }
        Assertions.assertFalse(modulesByPackage.isEmpty());
        List<String> split = new ArrayList<>();
        for (Map.Entry<String, Set<String>> e : modulesByPackage.entrySet()) {
            if (e.getValue().size() > 1) {
                split.add(e.getKey() + " -> " + e.getValue());
            }
        }
        Assertions.assertEquals(List.of(), split, "Split packages across production modules");
    }

    @Test
    public void noReverseDependencyIntoInterpreterOrEngineImpl() throws Exception {
        List<CompiledClass> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder("org/babblelang/analysis"));
        classes.addAll(compiledClassesUnder("org/babblelang/ir"));
        classes.addAll(compiledClassesUnder("org/babblelang/opt"));
        classes.addAll(compiledClassesUnder("org/babblelang/compiler"));
        classes.addAll(compiledClassesUnder("org/babblelang/backend/jvm"));
        classes.addAll(compiledClassesUnder("org/babblelang/backend/wasm"));
        classes.addAll(compiledClassesUnder("org/babblelang/runtime/wasm"));
        classes.addAll(compiledClassesUnder("org/babblelang/backend/nativecpp"));
        classes.addAll(compiledClassesUnder("org/babblelang/runtime/nativecpp"));
        Assertions.assertFalse(classes.isEmpty());

        List<String> violations = new ArrayList<>();
        for (CompiledClass cc : classes) {
            try (InputStream in = Files.newInputStream(cc.classFile())) {
                for (String ref : referencedClasses(in)) {
                    if (ref.startsWith("org/babblelang/engine/impl/")) {
                        violations.add(cc.internalName() + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void astIsolatedFromIrOptCompilerAndAnalysisCores() throws Exception {
        List<CompiledClass> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder("org/babblelang/ir"));
        classes.addAll(compiledClassesUnder("org/babblelang/opt"));
        classes.addAll(compiledClassesUnder("org/babblelang/compiler"));
        classes.addAll(compiledClassesUnder("org/babblelang/backend/jvm"));
        classes.addAll(compiledClassesUnder("org/babblelang/backend/wasm"));
        classes.addAll(compiledClassesUnder("org/babblelang/runtime/wasm"));
        classes.addAll(compiledClassesUnder("org/babblelang/backend/nativecpp"));
        classes.addAll(compiledClassesUnder("org/babblelang/runtime/nativecpp"));
        for (CompiledClass cc : compiledClassesUnder("org/babblelang/analysis")) {
            if (cc.internalName().startsWith("org/babblelang/analysis/typed/")
                    || cc.internalName().startsWith("org/babblelang/analysis/model/")
                    || AST_FREE_ANALYSIS_CORES.contains(topLevelClass(cc.internalName()))) {
                classes.add(cc);
            }
        }
        Assertions.assertFalse(classes.isEmpty());

        List<String> violations = new ArrayList<>();
        for (CompiledClass cc : classes) {
            if (HIR_BRIDGE_CLASSES.contains(topLevelClass(cc.internalName()))) {
                continue;
            }
            try (InputStream in = Files.newInputStream(cc.classFile())) {
                for (String ref : referencedClasses(in)) {
                    if (isAstReference(ref)) {
                        violations.add(cc.internalName() + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void typedTreeAndModelAreTransitivelyAstIsolated() throws Exception {
        Map<String, Path> allClasses = new HashMap<>();
        for (CompiledClass cc : compiledClassesUnder("org/babblelang")) {
            allClasses.put(cc.internalName(), cc.classFile());
        }
        List<CompiledClass> roots = new ArrayList<>();
        roots.addAll(compiledClassesUnder("org/babblelang/analysis/typed"));
        roots.addAll(compiledClassesUnder("org/babblelang/analysis/model"));
        Assertions.assertFalse(roots.isEmpty());

        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        Map<String, String> parentEdge = new HashMap<>();
        for (CompiledClass root : roots) {
            if (parentEdge.putIfAbsent(root.internalName(), "<root>") == null) {
                queue.add(root.internalName());
            }
        }

        List<String> violations = new ArrayList<>();
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            Path cf = allClasses.get(cur);
            if (cf == null) {
                continue;
            }
            try (InputStream in = Files.newInputStream(cf)) {
                for (String ref : referencedClasses(in)) {
                    boolean forbidden =
                            isAstReference(ref)
                                    || ref.startsWith("org/babblelang/engine/")
                                    || (ref.startsWith("org/babblelang/analysis/")
                                            && !ref.startsWith("org/babblelang/analysis/typed/")
                                            && !ref.startsWith("org/babblelang/analysis/model/"));
                    if (forbidden) {
                        violations.add(cur + " -> " + ref);
                    } else if (ref.startsWith("org/babblelang/")
                            && parentEdge.putIfAbsent(ref, cur) == null) {
                        queue.add(ref);
                    }
                }
            }
        }
        Assertions.assertEquals(
                List.of(),
                violations.stream().sorted().toList(),
                "analysis.typed and analysis.model must be transitively isolated from AST and front-end analysis");
    }

    @Test
    public void scopeAnalysisIsolatedFromIrOptAndCompiler() throws Exception {
        List<CompiledClass> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder("org/babblelang/ir"));
        classes.addAll(compiledClassesUnder("org/babblelang/opt"));
        classes.addAll(compiledClassesUnder("org/babblelang/compiler"));
        classes.addAll(compiledClassesUnder("org/babblelang/backend/jvm"));
        classes.addAll(compiledClassesUnder("org/babblelang/backend/wasm"));
        classes.addAll(compiledClassesUnder("org/babblelang/runtime/wasm"));
        classes.addAll(compiledClassesUnder("org/babblelang/backend/nativecpp"));
        classes.addAll(compiledClassesUnder("org/babblelang/runtime/nativecpp"));
        Assertions.assertFalse(classes.isEmpty());

        List<String> violations = new ArrayList<>();
        for (CompiledClass cc : classes) {
            if (HIR_BRIDGE_CLASSES.contains(topLevelClass(cc.internalName()))) {
                continue;
            }
            try (InputStream in = Files.newInputStream(cc.classFile())) {
                for (String ref : referencedClasses(in)) {
                    if (topLevelClass(ref).equals("org/babblelang/analysis/ScopeAnalysis")) {
                        violations.add(cc.internalName() + " -> " + ref);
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
        Path repoRoot = RepoPaths.root();
        List<Path> srcMains = new ArrayList<>();
        for (Path modDir : RepoPaths.existingModuleDirs()) {
            Path srcMain = modDir.resolve("src/main");
            if (Files.isDirectory(srcMain)) {
                srcMains.add(srcMain);
            }
        }
        Path testsMain = repoRoot.resolve("babble-tests/src/main");
        if (Files.isDirectory(testsMain)) {
            srcMains.add(testsMain);
        }
        Assertions.assertFalse(
                srcMains.isEmpty(), "Missing module src/main roots under " + repoRoot);

        Map<String, Long> lineCounts = new TreeMap<>();
        for (Path srcMain : srcMains) {
            try (Stream<Path> files = Files.walk(srcMain)) {
                files.filter(Files::isRegularFile)
                        .filter(ArchitectureBoundaryTestCase::isProductionSource)
                        .sorted(Comparator.comparing(Path::toString))
                        .forEach(path -> {
                            String rel = repoRoot.relativize(path).toString().replace('\\', '/');
                            try (Stream<String> stream = Files.lines(path)) {
                                lineCounts.put(rel, stream.count());
                            } catch (Exception e) {
                                throw new RuntimeException("Failed to read " + rel, e);
                            }
                        });
            }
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
        Set<String> reflectionFreeEffectClasses =
                Set.of(
                        "org/babblelang/analysis/EffectChecker",
                        "org/babblelang/analysis/CoreEffectAnalyzer",
                        "org/babblelang/analysis/MemberReadEffectAnalyzer",
                        "org/babblelang/analysis/BorrowLiveness",
                        "org/babblelang/analysis/EffectFlowState",
                        "org/babblelang/analysis/EffectEscapeRules",
                        "org/babblelang/analysis/EffectDiagnosticPort",
                        "org/babblelang/analysis/CallContract",
                        "org/babblelang/analysis/CallTransfer",
                        "org/babblelang/analysis/CallbackTransfer",
                        "org/babblelang/analysis/CallTargetResolver");
        List<String> violations = new ArrayList<>();
        for (CompiledClass cc : compiledClassesUnder("org/babblelang/analysis")) {
            if (!reflectionFreeEffectClasses.contains(topLevelClass(cc.internalName()))) {
                continue;
            }
            try (InputStream in = Files.newInputStream(cc.classFile())) {
                for (String ref : referencedClasses(in)) {
                    if (ref.startsWith("java/lang/reflect/")) {
                        violations.add(cc.internalName() + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void wasmAndNativeBackendsFreeOfAsm() throws Exception {
        List<CompiledClass> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder("org/babblelang/backend/wasm"));
        classes.addAll(compiledClassesUnder("org/babblelang/runtime/wasm"));
        classes.addAll(compiledClassesUnder("org/babblelang/backend/nativecpp"));
        classes.addAll(compiledClassesUnder("org/babblelang/runtime/nativecpp"));
        Assertions.assertFalse(classes.isEmpty());
        List<String> violations = new ArrayList<>();
        for (CompiledClass cc : classes) {
            try (InputStream in = Files.newInputStream(cc.classFile())) {
                for (String ref : referencedClasses(in)) {
                    if (ref.startsWith("org/objectweb/asm/")) {
                        violations.add(cc.internalName() + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void irOptAndCompilerDriverFreeOfAsm() throws Exception {
        List<CompiledClass> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder("org/babblelang/ir"));
        classes.addAll(compiledClassesUnder("org/babblelang/opt"));
        classes.addAll(compiledClassesUnder("org/babblelang/compiler"));
        Assertions.assertFalse(classes.isEmpty());
        List<String> violations = new ArrayList<>();
        for (CompiledClass cc : classes) {
            try (InputStream in = Files.newInputStream(cc.classFile())) {
                for (String ref : referencedClasses(in)) {
                    if (ref.startsWith("org/objectweb/asm/")) {
                        violations.add(cc.internalName() + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    @Test
    public void coreEngineAndCompilerFreeOfBackendsAndBabbleBabble() throws Exception {
        List<CompiledClass> classes = new ArrayList<>();
        classes.addAll(compiledClassesUnder("org/babblelang/engine"));
        classes.addAll(compiledClassesUnder("org/babblelang/compiler"));
        Assertions.assertFalse(classes.isEmpty());
        List<String> violations = new ArrayList<>();
        for (CompiledClass cc : classes) {
            try (InputStream in = Files.newInputStream(cc.classFile())) {
                for (String ref : referencedClasses(in)) {
                    if (ref.startsWith("org/babblelang/backend/jvm/")
                            || ref.startsWith("org/babblelang/backend/wasm/")
                            || ref.startsWith("org/babblelang/runtime/wasm/")
                            || ref.startsWith("org/babblelang/backend/nativecpp/")
                            || ref.startsWith("org/babblelang/runtime/nativecpp/")
                            || ref.startsWith("org/babblelang/babblebabble/")) {
                        violations.add(cc.internalName() + " -> " + ref);
                    }
                }
            }
        }
        Assertions.assertEquals(List.of(), violations);
    }

    private static final String TEST_ONLY = Type.getDescriptor(TestOnly.class);

    private static Map<String, ClassNode> productionClasses() throws Exception {
        Map<String, ClassNode> classes = new HashMap<>();
        for (CompiledClass cc : compiledClassesUnder("org/babblelang")) {
            try (InputStream in = Files.newInputStream(cc.classFile())) {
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
