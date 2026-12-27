package org.babblelang.tests.batest;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import javax.script.ScriptException;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.ClassPathModuleSource;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.engine.StdModuleSource;
import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IBundleCoverage;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.tools.ExecFileLoader;
import org.jacoco.report.IReportVisitor;
import org.jacoco.report.xml.XMLFormatter;

/**
 * Generates stock JaCoCo XML reports for the embedded Babble standard library ({@code .ba} files
 * under {@code src/main/resources/org/babblelang}) by compiling every JVM-compilable stdlib {@code
 * .ba} file at {@code -O1} and running {@link Analyzer} over the recorded {@code .exec} files.
 *
 * <p>Unlike Java sources compiled by {@code javac} into {@code target/classes}, embedded {@code
 * .ba} modules are compiled on demand at runtime into deterministic {@code babble/std/...} classes.
 * Compiling the full catalog here guarantees that even unimported stdlib {@code .ba} files are
 * included in the coverage denominator and that {@code jacoco-compile.exec}, {@code
 * jacoco-unit.exec}, and {@code jacoco-combined-compile.exec} all match the exact {@code -O1}
 * bytecode {@code classId}.
 */
public final class StdlibCoverageReport {

    private static final List<String> NON_JVM_OVERLAY_SUFFIXES =
            List.of(".wasm.ba", ".wasm-js.ba", ".wasm-bare.ba");
    private static final String JVM_OVERLAY_SUFFIX = ".jvm.ba";
    private static final String BASE_SUFFIX = ".ba";

    private StdlibCoverageReport() {}

    /** Summary of the stdlib catalog compiled and analyzed for JaCoCo coverage. */
    public record Result(
            int jvmFiles,
            int skippedNonJvmFiles,
            List<String> skippedNonJvmPaths,
            int compiledClasses,
            List<String> classIdMismatches) {}

    /**
     * Compiles all JVM-compilable {@code .ba} files under {@code stdlibSourceRoot} at {@code -O1}
     * and writes JaCoCo XML reports for each existing {@code .exec} file.
     */
    public static Result generate(
            Path stdlibSourceRoot,
            Path compileExec,
            Path compileXmlOut,
            Path unitExec,
            Path unitXmlOut,
            Path combinedExec,
            Path combinedXmlOut)
            throws IOException {
        if (stdlibSourceRoot == null || !Files.isDirectory(stdlibSourceRoot)) {
            return new Result(0, 0, List.of(), 0, List.of());
        }
        boolean anyExec =
                isReadableFile(compileExec)
                        || isReadableFile(unitExec)
                        || isReadableFile(combinedExec);
        if (!anyExec) {
            return new Result(0, 0, List.of(), 0, List.of());
        }

        Catalog catalog = discoverCatalog(stdlibSourceRoot);
        List<String> classIdMismatches = new ArrayList<>();
        Map<String, byte[]> classes = compileCatalog(catalog, classIdMismatches);

        if (isReadableFile(compileExec) && compileXmlOut != null) {
            writeXmlReport("babble-stdlib", compileExec, classes, compileXmlOut);
        }
        if (isReadableFile(unitExec) && unitXmlOut != null) {
            writeXmlReport("babble-stdlib-unit", unitExec, classes, unitXmlOut);
        }
        if (isReadableFile(combinedExec) && combinedXmlOut != null) {
            writeXmlReport("babble-stdlib-combined", combinedExec, classes, combinedXmlOut);
        }

        return new Result(
                catalog.jvmFiles().size(),
                catalog.skippedNonJvmPaths().size(),
                List.copyOf(catalog.skippedNonJvmPaths()),
                classes.size(),
                List.copyOf(classIdMismatches));
    }

    private record Catalog(List<String> jvmFiles, List<String> skippedNonJvmPaths) {}

    private static Catalog discoverCatalog(Path stdlibSourceRoot) throws IOException {
        List<String> jvmFiles = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(stdlibSourceRoot)) {
            List<Path> all =
                    walk.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().endsWith(BASE_SUFFIX))
                            .sorted(Comparator.comparing(Path::toString))
                            .toList();
            for (Path file : all) {
                String rel = stdlibSourceRoot.relativize(file).toString().replace('\\', '/');
                if (isNonJvmOverlay(rel)) {
                    skipped.add(rel);
                } else {
                    jvmFiles.add(rel);
                }
            }
        }
        return new Catalog(jvmFiles, skipped);
    }

    private static boolean isNonJvmOverlay(String relPath) {
        for (String suffix : NON_JVM_OVERLAY_SUFFIXES) {
            if (relPath.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, byte[]> compileCatalog(
            Catalog catalog, List<String> classIdMismatches) throws IOException {
        Set<String> jvmFileSet = new LinkedHashSet<>(catalog.jvmFiles());
        ClassPathModuleSource embeddedStd =
                new ClassPathModuleSource(
                        StdModuleSource.class.getClassLoader(),
                        StdModuleSource.STD_RESOURCE_PREFIX);

        StdModuleSource jvmSource =
                new StdModuleSource(
                        new MapModuleSource(Map.of()),
                        List.of(),
                        embeddedStd,
                        CompilationTarget.JVM,
                        false,
                        false);
        StdModuleSource portableSource =
                new StdModuleSource(
                        new MapModuleSource(Map.of()),
                        List.of(),
                        embeddedStd,
                        CompilationTarget.JVM,
                        false,
                        true);

        BabbleScriptEngine jvmEngine = newStdlibEngine();
        BabbleScriptEngine portableEngine = newStdlibEngine();

        Map<String, byte[]> classes = new LinkedHashMap<>();

        // Compile normal JVM modules first, then portable .ba fallbacks that have a .jvm.ba
        // sibling, so normal bytecode is always canonical if any shared internal differs.
        List<String> portableFallbacks = new ArrayList<>();
        for (String rel : catalog.jvmFiles()) {
            if (isInternalStdFile(rel)) {
                continue;
            }
            if (rel.endsWith(JVM_OVERLAY_SUFFIX)) {
                String logical = rel.substring(0, rel.length() - JVM_OVERLAY_SUFFIX.length());
                compileModule(jvmEngine, jvmSource, logical, classes, classIdMismatches);
            } else if (rel.endsWith(BASE_SUFFIX)) {
                String logical = rel.substring(0, rel.length() - BASE_SUFFIX.length());
                String jvmSibling = logical + JVM_OVERLAY_SUFFIX;
                if (jvmFileSet.contains(jvmSibling)) {
                    portableFallbacks.add(logical);
                } else {
                    compileModule(jvmEngine, jvmSource, logical, classes, classIdMismatches);
                }
            }
        }
        for (String logical : portableFallbacks) {
            compileModule(portableEngine, portableSource, logical, classes, classIdMismatches);
        }

        // Verify that every discovered JVM-compilable .ba file produced its primary class.
        List<String> missing = new ArrayList<>();
        for (String rel : catalog.jvmFiles()) {
            String expectedClass = BabbleCompiler.className(rel);
            if (!classes.containsKey(expectedClass)) {
                missing.add(rel + " (expected " + expectedClass + ")");
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "Stdlib .ba files were not compiled into babble/std classes: "
                            + String.join(", ", missing));
        }
        return classes;
    }

    private static boolean isInternalStdFile(String rel) {
        return rel.startsWith("std/internal/") || rel.contains("/internal/");
    }

    private static BabbleScriptEngine newStdlibEngine() {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) new BabbleScriptEngineFactory().getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        engine.put(BabbleCompiler.VERIFY, Boolean.TRUE);
        return engine;
    }

    private static void compileModule(
            BabbleScriptEngine engine,
            StdModuleSource source,
            String logicalName,
            Map<String, byte[]> outClasses,
            List<String> classIdMismatches)
            throws IOException {
        List<BabbleScriptEngine.ProgramModule> compiled;
        try {
            compiled = engine.compileProgram(source, logicalName);
        } catch (ScriptException e) {
            throw new IOException(
                    "Failed to compile stdlib module " + logicalName + ": " + e.getMessage(), e);
        }
        for (BabbleScriptEngine.ProgramModule pm : compiled) {
            for (Map.Entry<String, byte[]> entry : pm.script().getClasses().entrySet()) {
                String internalName = entry.getKey();
                if (!internalName.startsWith("babble/std/")) {
                    continue;
                }
                byte[] bytecode = entry.getValue();
                byte[] existing = outClasses.putIfAbsent(internalName, bytecode);
                if (existing != null && CRC64.classId(existing) != CRC64.classId(bytecode)) {
                    classIdMismatches.add(internalName);
                }
            }
        }
    }

    private static void writeXmlReport(
            String bundleName, Path execFile, Map<String, byte[]> classes, Path xmlOut)
            throws IOException {
        ExecFileLoader loader = new ExecFileLoader();
        loader.load(execFile.toFile());
        CoverageBuilder builder = new CoverageBuilder();
        Analyzer analyzer = new Analyzer(loader.getExecutionDataStore(), builder);
        for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
            analyzer.analyzeClass(entry.getValue(), entry.getKey());
        }
        IBundleCoverage bundle = builder.getBundle(bundleName);
        if (xmlOut.getParent() != null) {
            Files.createDirectories(xmlOut.getParent());
        }
        XMLFormatter formatter = new XMLFormatter();
        try (OutputStream out = Files.newOutputStream(xmlOut)) {
            IReportVisitor visitor = formatter.createVisitor(out);
            visitor.visitInfo(
                    loader.getSessionInfoStore().getInfos(),
                    loader.getExecutionDataStore().getContents());
            visitor.visitBundle(bundle, null);
            visitor.visitEnd();
        }
    }

    private static boolean isReadableFile(Path path) {
        return path != null && Files.isRegularFile(path);
    }
}
