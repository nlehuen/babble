package org.babblelang.analysis;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.common.TestOnly;
import org.babblelang.parser.AstParser;
import org.babblelang.parser.ParseException;

/**
 * AST-loading bootstrap and facade over the AST-free {@link AxiomRegistry} ({@code BIP019} §2.4,
 * §3.4, {@code BIP098-D3}).
 *
 * <p>Parses {@code curated.ba} and {@code builtins.ba} resources via {@link AstParser} and {@link
 * AxiomParser}, while delegating all caching, hierarchy queries, and active-scope binding to {@link
 * AxiomRegistry}.
 */
public final class BuiltinAxioms {

    static final String AXIOMS_RESOURCE_ROOT = AxiomRegistry.AXIOMS_RESOURCE_ROOT;

    /** Empty axiom set: knows nothing about Java classes, nullness, folding, or built-ins. */
    public static final BuiltinAxioms EMPTY = new BuiltinAxioms(AxiomRegistry.EMPTY);

    private static final BuiltinAxioms STANDARD = new BuiltinAxioms(AxiomRegistry.standard());

    private static final ThreadLocal<BuiltinAxioms> ACTIVE = new ThreadLocal<>();

    private final AxiomRegistry registry;

    private BuiltinAxioms(AxiomRegistry registry) {
        this.registry = registry;
    }

    static BuiltinAxioms wrap(AxiomRegistry registry) {
        if (registry == null || registry == AxiomRegistry.standard()) {
            return STANDARD;
        }
        if (registry == AxiomRegistry.EMPTY) {
            return EMPTY;
        }
        BuiltinAxioms active = ACTIVE.get();
        if (active != null && active.registry == registry) {
            return active;
        }
        return new BuiltinAxioms(registry);
    }

    /** Returns the underlying AST-free {@link AxiomRegistry}. */
    public AxiomRegistry registry() {
        return registry;
    }

    /** The standard immutable built-in axioms loaded lazily from {@code org/babblelang/axioms/}. */
    public static BuiltinAxioms standard() {
        return STANDARD;
    }

    /** Returns the currently active {@link BuiltinAxioms} (defaults to {@link #standard()}). */
    public static BuiltinAxioms current() {
        BuiltinAxioms active = ACTIVE.get();
        if (active != null) {
            return active;
        }
        AxiomRegistry activeReg = AxiomRegistry.current();
        return activeReg == AxiomRegistry.standard() ? STANDARD : wrap(activeReg);
    }

    /** Executes {@code action} with {@code axioms} bound as {@link #current()}. */
    public static <T> T withCurrent(BuiltinAxioms axioms, Supplier<T> action) {
        BuiltinAxioms prev = ACTIVE.get();
        if (axioms == null || axioms == STANDARD) {
            ACTIVE.remove();
        } else {
            ACTIVE.set(axioms);
        }
        try {
            return AxiomRegistry.withCurrent(axioms != null ? axioms.registry : null, action);
        } finally {
            if (prev == null) {
                ACTIVE.remove();
            } else {
                ACTIVE.set(prev);
            }
        }
    }

    /** Executes {@code action} with {@code axioms} bound as {@link #current()}. */
    public static void runWithCurrent(BuiltinAxioms axioms, Runnable action) {
        withCurrent(
                axioms,
                () -> {
                    action.run();
                    return null;
                });
    }

    /** Builds a standalone {@link BuiltinAxioms} from Babble axiom source text. */
    @TestOnly
    public static BuiltinAxioms fromSource(String source, String sourceName) {
        Map<String, Type> builtins = new LinkedHashMap<>();
        AxiomData.AxiomTable table = parseAxiomFile(source, sourceName, true, builtins);
        return new BuiltinAxioms(AxiomRegistry.fixed(table, Collections.unmodifiableMap(builtins)));
    }

    public boolean isEmpty() {
        return this == EMPTY || registry.isEmpty();
    }

    // ================================================================ Delegated Queries (§2.4)

    AxiomData.MemberAxiom methodAxiom(Class<?> owner, String methodName, Method exactMethod) {
        return registry.methodAxiom(owner, methodName, exactMethod);
    }

    boolean aliasesElements(Class<?> owner, String methodName) {
        return registry.aliasesElements(owner, methodName);
    }

    AxiomData.MemberAxiom constructorAxiom(Class<?> owner, Constructor<?> exactCtor) {
        return registry.constructorAxiom(owner, exactCtor);
    }

    AxiomData.MemberAxiom ownContract(Class<?> owner, String methodName, int arity) {
        return registry.ownContract(owner, methodName, arity);
    }

    AxiomData.MemberAxiom inheritedContract(
            Collection<Class<?>> javaSupertypes, String methodName, int arity) {
        return registry.inheritedContract(javaSupertypes, methodName, arity);
    }

    Nullness returnNullness(Method method) {
        return registry.returnNullness(method);
    }

    Nullness returnElementNullness(Method method) {
        return registry.returnElementNullness(method);
    }

    Nullness parameterNullness(Executable exec, int index) {
        return registry.parameterNullness(exec, index);
    }

    Nullness parameterElementNullness(Executable exec, int index) {
        return registry.parameterElementNullness(exec, index);
    }

    public boolean nullMarked(Executable exec) {
        return registry.nullMarked(exec);
    }

    public boolean nullMarked(Class<?> cls) {
        return registry.nullMarked(cls);
    }

    public boolean isDeeplyImmutable(Class<?> cls) {
        return registry.isDeeplyImmutable(cls);
    }

    public boolean isSend(Class<?> cls) {
        return registry.isSend(cls);
    }

    public boolean isUnordered(Class<?> cls) {
        return registry.isUnordered(cls);
    }

    public boolean isSync(Class<?> cls) {
        return registry.isSync(cls);
    }

    public boolean isFoldable(Method method) {
        return registry.isFoldable(method);
    }

    public boolean isIdempotent(Method method) {
        return registry.isIdempotent(method);
    }

    public IntBounds returnBounds(Method method, PrimitiveKind returnKind) {
        return registry.returnBounds(method, returnKind);
    }

    public IntBounds parameterScalarBounds(Executable exec, int index, PrimitiveKind paramKind) {
        return registry.parameterScalarBounds(exec, index, paramKind);
    }

    public AxiomData.MemberAxiom retainedCallbackContract(Class<?> cls) {
        return registry.retainedCallbackContract(cls);
    }

    public boolean violatesSupertypeEffects(Class<?> sub, Class<?> sup) {
        return registry.violatesSupertypeEffects(sub, sup);
    }

    public boolean violatesAnyCuratedSupertypeEffects(Class<?> sub) {
        return registry.violatesAnyCuratedSupertypeEffects(sub);
    }

    public Map<String, Type> builtins() {
        return registry.builtins();
    }

    boolean isBuiltinFunction(FunctionType fn) {
        return registry.isBuiltinFunction(fn);
    }

    AxiomData.AxiomTable loadPackage(String packageName) {
        return registry.loadPackage(packageName);
    }

    Nullness annotationNullness(String annotationBinaryName) {
        return registry.annotationNullness(annotationBinaryName);
    }

    Nullness annotationNullMarkedScope(String annotationBinaryName) {
        return registry.annotationNullMarkedScope(annotationBinaryName);
    }

    public static Set<String> discoverAnnotationStubs() throws IOException {
        return AxiomRegistry.discoverAnnotationStubs();
    }

    // ================================================================ AST Axiom Resource Parsing

    static AxiomData.AxiomTable readPackageResourceFromClasspath(String packageName) {
        String resourcePath =
                packageName.isEmpty()
                        ? AXIOMS_RESOURCE_ROOT + "curated.ba"
                        : AXIOMS_RESOURCE_ROOT + packageName.replace('.', '/') + "/curated.ba";
        ClassLoader cl = BuiltinAxioms.class.getClassLoader();
        try (InputStream in =
                cl != null
                        ? cl.getResourceAsStream(resourcePath)
                        : ClassLoader.getSystemResourceAsStream(resourcePath)) {
            if (in == null) {
                return AxiomData.AxiomTable.EMPTY;
            }
            String source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return parseAxiomFile(source, resourcePath, true, null);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Failed to read curated axioms resource " + resourcePath, e);
        }
    }

    static Map<String, Type> readBuiltinsResourceFromClasspath() {
        String resourcePath = AXIOMS_RESOURCE_ROOT + "builtins.ba";
        ClassLoader cl = BuiltinAxioms.class.getClassLoader();
        Map<String, Type> loaded = new LinkedHashMap<>();
        try (InputStream in =
                cl != null
                        ? cl.getResourceAsStream(resourcePath)
                        : ClassLoader.getSystemResourceAsStream(resourcePath)) {
            if (in != null) {
                String source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                parseAxiomFile(source, resourcePath, true, loaded);
            }
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Failed to read built-in axioms resource " + resourcePath, e);
        }
        return loaded;
    }

    static AxiomData.AxiomTable parseAxiomFile(
            String source,
            String sourceName,
            boolean curated,
            Map<String, Type> babbleBuiltinsOut) {
        AstFile file;
        try {
            file = AstParser.parse(source);
        } catch (ParseException e) {
            throw new IllegalStateException(
                    "Failed to parse axiom file " + sourceName + ": " + e.getMessage(), e);
        }
        AxiomData.Builder builder = new AxiomData.Builder();
        List<String> errors = new ArrayList<>();
        AxiomParser.ErrorSink sink =
                (msg, at) -> {
                    int line = at != null ? at.line() : 0;
                    errors.add(sourceName + ":" + line + ": " + msg);
                };
        for (AstExpr expr : file.expressions()) {
            if (!(expr instanceof AstExpr.Axiom ax)) {
                sink.report("Expected axiom declaration", expr);
                continue;
            }
            if (AxiomParser.isBabbleNameAxiom(ax)) {
                String bName = AxiomParser.babbleName(ax);
                Type bt = AxiomParser.parseBabbleBuiltinAxiom(ax, sink);
                if (bt != null && babbleBuiltinsOut != null) {
                    if (babbleBuiltinsOut.containsKey(bName)) {
                        sink.report("Duplicate built-in axiom: " + bName, ax);
                    } else {
                        babbleBuiltinsOut.put(bName, bt);
                    }
                }
                continue;
            }
            AxiomParser.ParsedAxiom parsed = AxiomParser.parse(ax, null, curated, sink);
            if (parsed == null) {
                continue;
            }
            if (parsed.classAxiom() != null) {
                if (builder.hasClassAxiom(parsed.classAxiom().targetClass())) {
                    sink.report(
                            "Duplicate class axiom: " + parsed.classAxiom().targetClass().getName(),
                            ax);
                } else {
                    for (AxiomData.MemberAxiom m : parsed.classAxiom().members()) {
                        if (builder.hasMemberConflict(m)) {
                            sink.report(
                                    "Duplicate axiom for member: "
                                            + m.ownerClass().getName()
                                            + "."
                                            + m.name(),
                                    ax);
                        }
                    }
                    builder.addClassAxiom(parsed.classAxiom());
                }
            } else if (parsed.memberAxiom() != null) {
                if (builder.hasMemberConflict(parsed.memberAxiom())) {
                    sink.report(
                            "Duplicate axiom for member: "
                                    + parsed.memberAxiom().ownerClass().getName()
                                    + "."
                                    + parsed.memberAxiom().name(),
                            ax);
                } else {
                    builder.addMemberAxiom(parsed.memberAxiom());
                }
            }
        }
        if (!errors.isEmpty()) {
            throw new IllegalStateException(
                    "Invalid curated axiom file " + sourceName + ":\n" + String.join("\n", errors));
        }
        return builder.build();
    }
}
