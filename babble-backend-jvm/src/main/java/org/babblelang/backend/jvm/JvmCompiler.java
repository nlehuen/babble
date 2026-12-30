package org.babblelang.backend.jvm;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.ir.IrObserver;
import org.babblelang.ir.IrSnapshot;
import org.babblelang.ir.IrTier;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.hir.InlinePass;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Namespace;
import org.babblelang.runtime.jvm.ScriptRuntime;

/**
 * Compiles an optimized {@link HirModule} to JVM bytecode via {@link HirEmitter}, optionally dumps
 * / traces / verifies the generated classes, and loads them into a {@link ScriptClassLoader}.
 *
 * <p>JVM-specific debugging switches (system properties):
 *
 * <ul>
 *   <li>{@code babble.dumpClasses=<dir>} writes each generated class file under {@code dir}, for
 *       {@code javap -c -p}.
 *   <li>{@code babble.trace=true} prints a bytecode listing of each generated class to stderr.
 *   <li>{@code babble.verify=true} checks each generated class with {@code java.lang.classfile}
 *       ({@code ClassFile.verify}) and {@code LocalVariableTable} bounds validation (in addition to
 *       {@code HirVerifier}).
 * </ul>
 */
public final class JvmCompiler {
    public static final String DUMP_CLASSES = "babble.dumpClasses";
    public static final String TRACE = "babble.trace";

    private static final String PACKAGE = "org/babblelang/generated/";
    private static final AtomicInteger COUNTER = new AtomicInteger();

    private JvmCompiler() {}

    /** Generates a unique internal JVM class name for a non-module script. */
    public static String nextScriptInternalName() {
        return nextScriptInternalName(null);
    }

    public static String nextScriptInternalName(
            org.babblelang.analysis.typed.TypedProgramTree tree) {
        String pkg = PACKAGE + "script_" + COUNTER.incrementAndGet();
        String holder =
                BabbleCompiler.holdsCollidingTopLevelType(tree, "ScriptBa")
                        ? "ScriptBa$"
                        : "ScriptBa";
        return pkg + "/" + holder;
    }

    /** Returns the internal JVM class name for a module key, or a fresh script name if null. */
    public static String internalNameFor(String moduleKey) {
        return internalNameFor(moduleKey, null);
    }

    public static String internalNameFor(
            String moduleKey, org.babblelang.analysis.typed.TypedProgramTree tree) {
        return moduleKey != null
                ? BabbleCompiler.className(moduleKey, tree)
                : nextScriptInternalName(tree);
    }

    /** Emits, verifies, and loads JVM bytecode from an already-optimized {@link HirModule}. */
    public static CompiledBabbleScript compile(
            BabbleScriptEngine engine,
            BabbleCompiler.HirPipelineResult hirRes,
            String sourceName,
            String moduleKey,
            List<ClassLoader> dependencyLoaders) {
        return compile(engine, hirRes, sourceName, moduleKey, null, dependencyLoaders);
    }

    /**
     * Emits, verifies, and loads JVM bytecode from an already-optimized {@link HirModule}, with an
     * optional {@code SourceFile} attribute override (used for embedded stdlib {@code .ba} files).
     */
    public static CompiledBabbleScript compile(
            BabbleScriptEngine engine,
            BabbleCompiler.HirPipelineResult hirRes,
            String sourceName,
            String moduleKey,
            String sourceFileOverride,
            List<ClassLoader> dependencyLoaders) {
        HirModule hir = hirRes.hir();
        String internalName = hir.className();
        ClassLoader runtimeLoader = JvmCompiler.class.getClassLoader();
        ClassLoader targetLoader = engine.getTargetClassLoader();
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        List<ClassLoader> delegates = new ArrayList<>();
        if (targetLoader != null && targetLoader != runtimeLoader) {
            delegates.add(targetLoader);
        }
        if (tccl != null && tccl != runtimeLoader && tccl != targetLoader) {
            delegates.add(tccl);
        }
        if (dependencyLoaders != null) {
            for (ClassLoader dependencyLoader : dependencyLoaders) {
                if (dependencyLoader != null) {
                    delegates.add(dependencyLoader);
                }
            }
        }
        ClassLoader parentLoader =
                delegates.isEmpty()
                        ? runtimeLoader
                        : new CompositeClassLoader(runtimeLoader, delegates);

        boolean debug = BabbleCompiler.resolveDebug(engine);
        HirEmitter emitter = new HirEmitter(hir, parentLoader, sourceFileOverride, debug);
        emitter.cacheNameReadsInBodies = hirRes.passCtx().optLevel() >= 1;
        Map<String, byte[]> classes = emitter.generate();
        org.babblelang.common.DebugIndex debugIndex = emitter.debugIndex();
        IrObserver observer = hirRes.observer();
        int optLevel = hirRes.passCtx().optLevel();
        if (observer != null && observer.wants(IrTier.JVM, optLevel, IrSnapshot.STAGE_FINAL)) {
            observer.onSnapshot(
                    new IrSnapshot(
                            IrTier.JVM,
                            moduleKey,
                            internalName,
                            optLevel,
                            IrSnapshot.STAGE_FINAL,
                            new JvmNamesListing(internalName, classes)));
        }

        String dump = System.getProperty(DUMP_CLASSES);
        Map<String, byte[]> byBinaryName = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> generated : classes.entrySet()) {
            if (dump != null) {
                dump(Path.of(dump), generated.getKey(), generated.getValue());
            }
            if (Boolean.getBoolean(TRACE)) {
                Debugging.trace(generated.getValue());
            }
            byBinaryName.put(generated.getKey().replace('/', '.'), generated.getValue());
        }

        String debugStem = org.babblelang.common.DebugIndex.scriptInternalNameOf(internalName);
        Map<String, byte[]> resources =
                debug && !debugIndex.isEmpty() && debugStem != null
                        ? Map.of(
                                debugStem + org.babblelang.common.DebugIndex.EXTENSION,
                                debugIndex.toBytes())
                        : Map.of();
        ScriptClassLoader loader = new ScriptClassLoader(parentLoader, byBinaryName, resources);
        if (debug && !debugIndex.isEmpty() && debugStem != null) {
            org.babblelang.common.DebugIndex.register(loader, debugStem, debugIndex);
        }
        Class<?> scriptClass;
        try {
            scriptClass = loader.loadClass(internalName.replace('/', '.'));
        } catch (ClassNotFoundException e) {
            throw new BabbleException("Cannot load the compiled script", e);
        }
        if (BabbleCompiler.resolveVerify(engine)) {
            // After loading: the verifier resolves the compiled classes through their loader.
            for (byte[] bytes : classes.values()) {
                Debugging.verify(bytes, loader);
            }
        }
        MethodHandle run;
        try {
            run =
                    MethodHandles.privateLookupIn(scriptClass, MethodHandles.lookup())
                            .findStatic(
                                    scriptClass,
                                    "run",
                                    MethodType.methodType(
                                            Object.class, ScriptRuntime.class, Namespace.class));
        } catch (ReflectiveOperationException e) {
            throw new BabbleException("Cannot load the compiled script", e);
        }
        Map<String, Object> ownExportedConstants =
                hirRes.passCtx().optLevel() > 0
                        ? InlinePass.collectExportedConstants(hir)
                        : Map.of();
        Map<String, HirFunction> ownInlineExports =
                moduleKey != null ? InlinePass.collectCrossModuleExports(hir, moduleKey) : Map.of();
        org.babblelang.compiler.AotUsage aotUsage = RuntimeShaker.analyzeAotUsage(hir);
        return new CompiledBabbleScript(
                engine,
                scriptClass,
                classes,
                run,
                sourceName,
                hir.startLine(),
                hir.exports(),
                hir.ownInterfaceJvmNames(),
                hir.ownClassJvmNames(),
                hir.ownExportedFunctions(),
                ownExportedConstants,
                ownInlineExports,
                hirRes.rawHir(),
                aotUsage,
                debugIndex);
    }

    private static void dump(Path directory, String internalName, byte[] bytes) {
        Path path = directory.resolve(internalName + ".class");
        try {
            Files.createDirectories(path.getParent());
            Files.write(path, bytes);
        } catch (IOException e) {
            throw new BabbleException("Cannot dump " + path, e);
        }
    }
}
