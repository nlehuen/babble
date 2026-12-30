package org.babblelang.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.ModuleInterface;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.hir.InlinePass;

/**
 * Thread-safe process-wide cache of immutable compiled embedded {@code std/*} modules ({@code
 * BIP051}).
 *
 * <p>Embedded standard-library modules served from the default classpath {@code
 * org/babblelang/std/} with no {@code babble.path} overrides, canonical host effects, and no active
 * IR/diagnostic observers produce purely read-only {@link ModuleInterface}, {@link
 * BabbleScriptEngine.HirProgramModule}, and {@link BabbleScript} artifacts. Sharing them across
 * short-lived {@link BabbleScriptEngine} instances eliminates thousands of redundant parses, type
 * checks, HIR lowerings, optimizations, and JVM bytecode emissions during multi-case test runs.
 */
final class EmbeddedStdCache {

    private static final String AEGRAPH_MAX_NODES_PROP = "babble.aegraph.maxNodes";
    private static final int DEFAULT_AEGRAPH_MAX_NODES = 1024;

    record StdHirNode(
            ModuleId id,
            ModuleInterface moduleInterface,
            BabbleScriptEngine.HirProgramModule hirProgramModule,
            HirModule rawHir,
            Map<String, HirFunction> crossModuleInlines) {
        StdHirNode {
            crossModuleInlines =
                    crossModuleInlines != null
                            ? Collections.unmodifiableMap(new LinkedHashMap<>(crossModuleInlines))
                            : Map.of();
        }
    }

    record StdHirEntry(StdHirNode self, List<StdHirNode> closure) {
        StdHirEntry {
            closure = List.copyOf(closure);
        }
    }

    record StdCompiledNode(
            ModuleId id,
            BabbleScript script,
            ModuleInterface moduleInterface,
            Map<ModuleId, String> versions) {
        StdCompiledNode {
            versions = Map.copyOf(versions);
        }
    }

    record StdCompiledEntry(StdCompiledNode self, List<StdCompiledNode> closure) {
        StdCompiledEntry {
            closure = List.copyOf(closure);
        }
    }

    private record HirBucketKey(
            CompilationTarget target,
            boolean forcePortable,
            int optLevel,
            boolean verify,
            int inlineNodes,
            int aegraphMaxNodes) {}

    private static final class HirBucket {
        final ConcurrentHashMap<String, StdHirEntry> entries = new ConcurrentHashMap<>();
        final Map<String, StdHirNode> nodes = new LinkedHashMap<>();
        final Map<String, List<String>> directDeps = new LinkedHashMap<>();
        final Object buildLock = new Object();
    }

    private record CompiledBucketKey(
            BabbleScriptEngine.Mode mode,
            boolean forcePortable,
            int optLevel,
            boolean verify,
            boolean debug,
            int inlineNodes,
            int jvmInlineBytes,
            int aegraphMaxNodes) {}

    private static final class CompiledBucket {
        final ConcurrentHashMap<String, StdCompiledEntry> entries = new ConcurrentHashMap<>();
        final Object buildLock = new Object();
        final BabbleScriptEngine canonicalEngine;
        final StdModuleSource canonicalSource;
        final ScriptContext canonicalContext;

        CompiledBucket(CompiledBucketKey key) {
            this.canonicalEngine =
                    (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
            this.canonicalEngine.put(BabbleScriptEngine.MODE, key.mode());
            if (key.mode() == BabbleScriptEngine.Mode.COMPILE) {
                this.canonicalEngine.put(BabbleCompiler.OPT_LEVEL, key.optLevel());
                this.canonicalEngine.put(BabbleCompiler.VERIFY, key.verify());
                this.canonicalEngine.put(BabbleCompiler.DEBUG, key.debug());
            } else {
                this.canonicalEngine.put(BabbleCompiler.VERIFY, key.verify());
            }
            this.canonicalEngine.put(BabbleScriptEngine.STD_CACHE, Boolean.FALSE);
            this.canonicalSource =
                    StdModuleSource.canonicalEmbedded(CompilationTarget.JVM, key.forcePortable());
            this.canonicalEngine.put(BabbleScriptEngine.MODULE_SOURCE, this.canonicalSource);
            this.canonicalContext = new SimpleScriptContext();
            this.canonicalContext.setBindings(
                    this.canonicalEngine.createBindings(), ScriptContext.ENGINE_SCOPE);
        }
    }

    private static final ConcurrentHashMap<HirBucketKey, HirBucket> HIR_BUCKETS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<CompiledBucketKey, CompiledBucket> COMPILED_BUCKETS =
            new ConcurrentHashMap<>();

    private EmbeddedStdCache() {}

    static StdHirEntry getOrCompileHir(
            CompilationTarget target,
            boolean forcePortable,
            int optLevel,
            boolean verify,
            String reqName,
            ModuleId id)
            throws ScriptException {
        HirBucketKey key =
                new HirBucketKey(
                        target,
                        forcePortable,
                        optLevel,
                        verify,
                        currentInlineNodes(),
                        currentAegraphMaxNodes());
        HirBucket bucket = HIR_BUCKETS.computeIfAbsent(key, ignored -> new HirBucket());
        StdHirEntry fast = bucket.entries.get(id.key());
        if (fast != null) {
            return fast;
        }
        synchronized (bucket.buildLock) {
            StdHirEntry again = bucket.entries.get(id.key());
            if (again != null) {
                return again;
            }
            BabbleScriptEngine canonicalEngine =
                    (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
            canonicalEngine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.COMPILE);
            canonicalEngine.put(BabbleCompiler.OPT_LEVEL, optLevel);
            canonicalEngine.put(BabbleCompiler.VERIFY, verify);
            canonicalEngine.put(BabbleScriptEngine.STD_CACHE, Boolean.FALSE);
            StdModuleSource canonicalSource =
                    StdModuleSource.canonicalEmbedded(target, forcePortable);
            canonicalEngine.put(BabbleScriptEngine.MODULE_SOURCE, canonicalSource);

            Map<String, StdHirNode> newlyBuilt = new LinkedHashMap<>();
            Map<String, List<String>> newDeps = new LinkedHashMap<>();
            canonicalEngine.buildEmbeddedStdHir(
                    canonicalSource,
                    reqName,
                    id,
                    target,
                    bucket.nodes,
                    bucket.directDeps,
                    newlyBuilt,
                    newDeps);

            bucket.nodes.putAll(newlyBuilt);
            bucket.directDeps.putAll(newDeps);
            for (StdHirNode node : newlyBuilt.values()) {
                List<StdHirNode> closure = computeHirClosure(node.id().key(), bucket);
                bucket.entries.put(node.id().key(), new StdHirEntry(node, closure));
            }
            return bucket.entries.get(id.key());
        }
    }

    private static List<StdHirNode> computeHirClosure(String rootKey, HirBucket bucket) {
        Set<String> visited = new LinkedHashSet<>();
        List<StdHirNode> out = new ArrayList<>();
        collectHirPostOrder(rootKey, bucket, visited, out);
        return out;
    }

    private static void collectHirPostOrder(
            String key, HirBucket bucket, Set<String> visited, List<StdHirNode> out) {
        if (!visited.add(key)) {
            return;
        }
        List<String> deps = bucket.directDeps.get(key);
        if (deps != null) {
            for (String dep : deps) {
                collectHirPostOrder(dep, bucket, visited, out);
            }
        }
        StdHirNode node = bucket.nodes.get(key);
        if (node != null) {
            out.add(node);
        }
    }

    static StdCompiledEntry getOrCompileModule(
            BabbleScriptEngine.Mode mode,
            boolean forcePortable,
            int optLevel,
            boolean verify,
            boolean debug,
            String reqName,
            ModuleId id)
            throws ScriptException {
        CompiledBucketKey key =
                new CompiledBucketKey(
                        mode,
                        forcePortable,
                        optLevel,
                        verify,
                        debug,
                        currentInlineNodes(),
                        currentJvmInlineBytes(),
                        currentAegraphMaxNodes());
        CompiledBucket bucket = COMPILED_BUCKETS.computeIfAbsent(key, CompiledBucket::new);
        StdCompiledEntry fast = bucket.entries.get(id.key());
        if (fast != null) {
            return fast;
        }
        synchronized (bucket.buildLock) {
            StdCompiledEntry again = bucket.entries.get(id.key());
            if (again != null) {
                return again;
            }
            Map<String, StdCompiledNode> snapshot =
                    bucket.canonicalEngine.compileEmbeddedStdModule(
                            bucket.canonicalSource, reqName, id, bucket.canonicalContext);
            for (StdCompiledNode node : snapshot.values()) {
                if (bucket.entries.containsKey(node.id().key())) {
                    continue;
                }
                List<StdCompiledNode> closure = new ArrayList<>(node.versions().size());
                for (ModuleId depId : node.versions().keySet()) {
                    StdCompiledNode depNode = snapshot.get(depId.key());
                    if (depNode != null) {
                        closure.add(depNode);
                    }
                }
                if (closure.stream().noneMatch(n -> n.id().key().equals(node.id().key()))) {
                    closure.add(node);
                }
                bucket.entries.put(node.id().key(), new StdCompiledEntry(node, closure));
            }
            return bucket.entries.get(id.key());
        }
    }

    private static int currentInlineNodes() {
        return Math.max(0, Integer.getInteger(InlinePass.MAX_NODES_PROPERTY, 35));
    }

    private static int currentJvmInlineBytes() {
        return Integer.getInteger(
                InlinePass.JVM_INLINE_BYTES_PROPERTY, InlinePass.DEFAULT_JVM_INLINE_BYTES);
    }

    private static int currentAegraphMaxNodes() {
        return Integer.getInteger(AEGRAPH_MAX_NODES_PROP, DEFAULT_AEGRAPH_MAX_NODES);
    }
}
