package org.babblelang.analysis.interop;

import java.io.PrintWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.TypeVariable;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaFact;
import org.babblelang.analysis.model.JavaFactTiers;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.effects.Effect;

/**
 * Formats and dumps what the compiler assumes (curated or inferred) about a Java class or every
 * public class of a Java package in canonical §3.4 {@code curated.ba} syntax ({@code BIP019} §5.1).
 */
public final class AxiomDumper {

    private AxiomDumper() {}

    /**
     * Resolves {@code target} as either a single Java class or a Java package name, returning the
     * sorted list of classes (by binary name), or an empty list if {@code target} is neither.
     */
    public static List<Class<?>> resolveTarget(String target) {
        if (target == null || target.isBlank()) {
            return List.of();
        }
        String trimmed = target.trim();
        Class<?> single = JavaTypeBridge.loadClass(trimmed);
        if (single != null) {
            return List.of(single);
        }
        return listPublicPackageClasses(trimmed);
    }

    /**
     * Dumps axioms for {@code target} (class or package) to {@code out}. Returns {@code false} if
     * unknown.
     */
    public static boolean dumpTarget(String target, AxiomRegistry axioms, PrintWriter out) {
        List<Class<?>> classes = resolveTarget(target);
        if (classes.isEmpty()) {
            return false;
        }
        AxiomRegistry effective = axioms != null ? axioms : AxiomRegistry.standard();
        for (int i = 0; i < classes.size(); i++) {
            if (i > 0) {
                out.println();
            }
            out.print(dumpClass(classes.get(i), effective));
        }
        out.flush();
        return true;
    }

    /**
     * Dumps axioms for a comma-separated list of classes/packages (for {@code
     * -Dbabble.dumpAxioms=...}).
     */
    public static void dumpTargets(String spec, AxiomRegistry axioms, PrintWriter err) {
        if (spec == null || spec.isBlank()) {
            return;
        }
        boolean first = true;
        for (String part : spec.split(",")) {
            String t = part.trim();
            if (t.isEmpty()) continue;
            List<Class<?>> classes = resolveTarget(t);
            for (Class<?> cls : classes) {
                if (!first) err.println();
                first = false;
                err.print(dumpClass(cls, axioms != null ? axioms : AxiomRegistry.standard()));
            }
        }
        err.flush();
    }

    /**
     * Renders what Babble assumes about {@code cls} in canonical §3.4 {@code curated.ba} syntax.
     */
    public static String dumpClass(Class<?> cls, AxiomRegistry axioms) {
        AxiomRegistry effective = axioms != null ? axioms : AxiomRegistry.standard();
        StringBuilder sb = new StringBuilder();
        boolean verifiedImm = JavaImmutabilityAnalyzer.isVerifiedImmutable(cls, null);
        boolean trustedImm =
                !verifiedImm
                        && (effective.isDeeplyImmutable(cls)
                                || JavaImmutabilityAnalyzer.isImmutable(
                                        cls, effective, AxiomData.AxiomTable.EMPTY, null));
        if (verifiedImm) {
            sb.append("# verified: immutable\n");
        } else if (trustedImm) {
            sb.append("# trusted: immutable\n");
        }
        sb.append("axiom ").append(cls.getName().replace('$', '.'));
        TypeVariable<?>[] typeParams = cls.getTypeParameters();
        if (typeParams.length == 1) {
            sb.append(" of ").append(typeParams[0].getName());
        } else if (typeParams.length > 1) {
            sb.append(" of (");
            for (int i = 0; i < typeParams.length; i++) {
                if (i > 0) sb.append(", ");
                sb.append(typeParams[i].getName());
            }
            sb.append(")");
        }
        sb.append(": class");
        if (effective.nullMarked(cls)) {
            sb.append(" notnull");
        }
        if (verifiedImm || trustedImm) {
            sb.append(" immutable");
        }
        if (effective.isUnordered(cls)) {
            sb.append(" unordered");
        }
        List<Method> instanceMethods = new ArrayList<>();
        List<Method> staticMethods = new ArrayList<>();
        for (Method m : cls.getDeclaredMethods()) {
            if (!Modifier.isPublic(m.getModifiers()) || m.isSynthetic() || m.isBridge()) {
                continue;
            }
            if (Modifier.isStatic(m.getModifiers())) {
                staticMethods.add(m);
            } else {
                instanceMethods.add(m);
            }
        }
        List<Constructor<?>> ctors = new ArrayList<>();
        for (Constructor<?> c : cls.getDeclaredConstructors()) {
            if (Modifier.isPublic(c.getModifiers()) && !c.isSynthetic()) {
                ctors.add(c);
            }
        }

        Comparator<Executable> execOrder =
                (a, b) -> {
                    String na = a instanceof Constructor<?> ? "new" : a.getName();
                    String nb = b instanceof Constructor<?> ? "new" : b.getName();
                    List<String> pa = paramDescriptors(a);
                    List<String> pb = paramDescriptors(b);
                    return compareMemberOrder(na, pa, nb, pb);
                };
        instanceMethods.sort(execOrder);
        ctors.sort(execOrder);
        staticMethods.sort(execOrder);

        boolean hasStatics = !ctors.isEmpty() || !staticMethods.isEmpty();
        if (!instanceMethods.isEmpty() || !hasStatics) {
            sb.append(" (\n");
            for (Method m : instanceMethods) {
                appendMember(sb, cls, m, effective);
            }
            sb.append(")");
        }

        if (hasStatics) {
            sb.append(" static (\n");
            for (Constructor<?> c : ctors) {
                appendMember(sb, cls, c, effective);
            }
            for (Method m : staticMethods) {
                appendMember(sb, cls, m, effective);
            }
            sb.append(")");
        }
        sb.append("\n");
        return sb.toString();
    }

    private static void appendMember(
            StringBuilder sb, Class<?> cls, Executable exec, AxiomRegistry axioms) {
        boolean isCtor = exec instanceof Constructor<?>;
        String name = isCtor ? "new" : exec.getName();
        AxiomData.MemberAxiom curated =
                isCtor
                        ? axioms.constructorAxiom(cls, (Constructor<?>) exec)
                        : axioms.methodAxiom(cls, name, (Method) exec);

        BytecodeEffectAnalyzer.Result inferred = BytecodeEffectAnalyzer.analyzeRaw(exec, axioms);
        String comment;
        JavaCallProfile prof;
        EffectSet eff;
        boolean mutRecv;
        boolean borrowRecv;
        boolean[] mutParams;
        boolean[] borrowParams;
        boolean view;
        boolean shallow;
        boolean fresh;
        boolean foldable;
        AxiomData.ReturnBound returnBound;
        org.babblelang.analysis.model.IntBounds[] paramScalarBounds = null;
        org.babblelang.analysis.model.IntBounds returnScalarBounds = null;
        Nullness[] paramNulls;
        Nullness retNull;

        if (curated != null && curated.inferredEffects()) {
            boolean same = BytecodeEffectAnalyzer.isAtLeastAsStrongAs(inferred, curated, exec);
            if (same) {
                comment = "# curated, inferred the same";
            } else if (inferred.reasons().isEmpty()) {
                comment = "# curated nullness, inferred effects";
            } else {
                comment =
                        "# curated nullness, inferred effects ("
                                + String.join(", ", inferred.reasons())
                                + ")";
            }
            prof = inferred.toProfile(exec);
            eff = prof.effects();
            mutRecv = prof.mutReceiver();
            borrowRecv = prof.borrowReceiver();
            mutParams = prof.mutParams();
            borrowParams = prof.borrowParams();
            view = prof.view();
            shallow = prof.shallow();
            fresh = prof.fresh();
            foldable = false;
            returnBound = AxiomData.ReturnBound.NONE;
            paramScalarBounds = curated.hasSignature() ? curated.paramScalarBounds() : null;
            returnScalarBounds = curated.returnScalarBounds();
            paramNulls = curated.hasSignature() ? curated.paramNullness() : null;
            retNull =
                    curated.returnNullness() != null
                            ? curated.returnNullness()
                            : (inferred.returnNonNull() ? Nullness.NON_NULL : Nullness.NULLABLE);
        } else if (curated != null) {
            boolean same = BytecodeEffectAnalyzer.isAtLeastAsStrongAs(inferred, curated, exec);
            comment = same ? "# curated, inferred the same" : "# curated";
            prof = curated.toProfile(exec);
            eff = prof.effects();
            mutRecv = prof.mutReceiver();
            borrowRecv = prof.borrowReceiver();
            mutParams = prof.mutParams();
            borrowParams = prof.borrowParams();
            view = prof.view();
            shallow = prof.shallow();
            fresh = prof.fresh();
            foldable = curated.foldable();
            returnBound = curated.returnBound();
            paramScalarBounds = curated.hasSignature() ? curated.paramScalarBounds() : null;
            returnScalarBounds = curated.returnScalarBounds();
            paramNulls = curated.hasSignature() ? curated.paramNullness() : null;
            retNull =
                    curated.returnNullness() != null
                            ? curated.returnNullness()
                            : (inferred.returnNonNull() ? Nullness.NON_NULL : Nullness.NULLABLE);
        } else {
            if (inferred.reasons().isEmpty()) {
                comment = "# inferred";
            } else {
                comment = "# inferred (" + String.join(", ", inferred.reasons()) + ")";
            }
            prof = inferred.toProfile(exec);
            eff = prof.effects();
            mutRecv = prof.mutReceiver();
            borrowRecv = prof.borrowReceiver();
            mutParams = prof.mutParams();
            borrowParams = prof.borrowParams();
            view = prof.view();
            shallow = prof.shallow();
            fresh = prof.fresh();
            foldable = false;
            returnBound = AxiomData.ReturnBound.NONE;
            paramNulls = null;
            retNull = inferred.returnNonNull() ? Nullness.NON_NULL : Nullness.NULLABLE;
        }

        if (JavaCallbackAnalyzer.hasSamParam(exec)) {
            Set<Integer> duringCall = JavaCallbackAnalyzer.duringCallSamParams(exec, axioms, null);
            if (!duringCall.isEmpty()) {
                prof = prof.withInferredCallingParams(duringCall);
            }
        }
        sb.append("    ").append(comment).append("\n");
        appendTiers(sb, exec, prof, curated, retNull == Nullness.NON_NULL);
        sb.append("    def ").append(name).append(": fn");

        // Effect & member words in canonical order (§3.4)
        boolean aliasesElements = curated != null && curated.aliasesElements();
        List<String> words = new ArrayList<>();
        if (eff.isIO() || eff.isUnconstrained()) {
            words.add("io");
            if (aliasesElements) words.add("aliasesElements");
        } else {
            if (eff.isVolatile()) {
                words.add("volatile");
            }
            if (mutRecv) {
                words.add("mut");
            }
            boolean isStatic = isCtor || Modifier.isStatic(exec.getModifiers());
            if (!isStatic && !borrowRecv) {
                words.add("shared");
            }
            if (eff.isNothrow()) {
                words.add("nothrow");
            }
            for (Effect e :
                    List.of(
                            Effect.IDEMPOTENT,
                            Effect.COMMUTATIVE,
                            Effect.ASSOCIATIVE,
                            Effect.MONOTONE,
                            Effect.INJECTIVE)) {
                if (eff.has(e)) {
                    words.add(e.name().toLowerCase(Locale.ROOT));
                }
            }
            if (view) words.add("view");
            if (shallow) words.add("shallow");
            if (fresh) words.add("fresh");
            if (aliasesElements) words.add("aliasesElements");
            if (foldable) words.add("foldable");
            if (returnBound != null
                    && returnBound.keyword() != null
                    && returnScalarBounds == null) {
                words.add(returnBound.keyword());
            }
        }
        for (String w : words) {
            sb.append(' ').append(w);
        }

        // Signature
        sb.append(" (");
        Class<?>[] pTypes = exec.getParameterTypes();
        for (int i = 0; i < pTypes.length; i++) {
            if (i > 0) sb.append(", ");
            boolean pMut = i < mutParams.length && mutParams[i];
            boolean pBorrow = i < borrowParams.length && borrowParams[i];
            sb.append("p").append(i).append(": ");
            if (pMut) sb.append("mut ");
            if (!eff.isIO() && !eff.isUnconstrained() && !pBorrow && !pTypes[i].isPrimitive()) {
                sb.append("shared ");
            }
            Nullness pn = (paramNulls != null && i < paramNulls.length) ? paramNulls[i] : null;
            org.babblelang.analysis.model.IntBounds pb =
                    (paramScalarBounds != null && i < paramScalarBounds.length)
                            ? paramScalarBounds[i]
                            : null;
            sb.append(formatJavaType(pTypes[i], pn, pb));
        }
        sb.append(")");
        if (!isCtor) {
            Class<?> rt = ((Method) exec).getReturnType();
            sb.append(": ").append(formatJavaType(rt, retNull, returnScalarBounds));
        }
        sb.append("\n");
    }

    /** Says which facts of the member are verified and which are trusted ({@code BIP054-D4}). */
    private static void appendTiers(
            StringBuilder sb,
            Executable exec,
            JavaCallProfile profile,
            AxiomData.MemberAxiom curated,
            boolean returnNonNull) {
        boolean closed = JavaFactClassifier.isClosed(exec);
        // Without an axiom, the facts of an open method hold only where its body is known to run
        // (BIP054-D8).
        boolean inferred = curated == null || curated.inferredEffects();
        JavaFactTiers facts =
                new JavaFactTiers(() ->
                        JavaFactClassifier.classify(
                                exec, profile, curated, returnNonNull, inferred, true, null));
        for (JavaFactTiers.Tier tier : JavaFactTiers.Tier.values()) {
            String labels =
                    facts.factsOf(tier).stream()
                            .map(JavaFact::label)
                            .collect(Collectors.joining(", "));
            if (!labels.isEmpty()) {
                sb.append("    # ").append(tier.name().toLowerCase(Locale.ROOT));
                if (!closed && inferred) {
                    sb.append(" (only on an object built in the same function)");
                } else if (!closed && tier == JavaFactTiers.Tier.TRUSTED) {
                    sb.append(" (a subclass may override it)");
                }
                sb.append(": ").append(labels).append("\n");
            }
        }
    }

    private static String formatJavaType(Class<?> cls, Nullness nullness) {
        return formatJavaType(cls, nullness, null);
    }

    private static String formatJavaType(
            Class<?> cls, Nullness nullness, org.babblelang.analysis.model.IntBounds scalarBounds) {
        if (cls == void.class) return "void";
        if (cls.isPrimitive() && scalarBounds != null) {
            org.babblelang.analysis.model.PrimitiveKind pk =
                    org.babblelang.analysis.model.PrimitiveKind.ofJavaClass(cls);
            if (org.babblelang.analysis.model.IntBounds.isDiscreteIntegral(pk)) {
                return scalarBounds.formatSurface(pk);
            }
        }
        if (cls == byte.class) return "byte";
        if (cls == short.class) return "short";
        if (cls == int.class) return "int";
        if (cls == long.class) return "long";
        if (cls == float.class) return "float";
        if (cls == double.class) return "double";
        if (cls == boolean.class) return "bool";
        if (cls == char.class) return "char";
        boolean nullable =
                nullness == Nullness.NULLABLE
                        || nullness == Nullness.UNSPECIFIED
                        || nullness == null;
        String mod = nullable ? "?" : "!";
        if (cls.isArray()) {
            return "array"
                    + mod
                    + " of "
                    + formatJavaType(cls.getComponentType(), Nullness.NULLABLE);
        }
        if (cls == String.class) {
            return "string" + mod;
        }
        if (cls == Object.class) {
            return "any" + mod;
        }
        String base = cls.getName().replace('$', '.') + mod;
        int tpCount = cls.getTypeParameters().length;
        if (tpCount == 1) {
            return base + " of any?";
        }
        if (tpCount > 1) {
            return base + " of (" + String.join(", ", Collections.nCopies(tpCount, "any?")) + ")";
        }
        return base;
    }

    private static List<String> paramDescriptors(Executable exec) {
        Class<?>[] pts = exec.getParameterTypes();
        List<String> out = new ArrayList<>(pts.length);
        for (Class<?> pt : pts) {
            out.add(JvmDescriptors.descriptor(pt));
        }
        return out;
    }

    /**
     * Discovers all public classes in {@code packageName} on the JDK jrt filesystem and classpath.
     */
    public static List<Class<?>> listPublicPackageClasses(String packageName) {
        String pathRel = packageName.replace('.', '/');
        Set<String> classNames = new TreeSet<>();
        // 1. Scan jrt:/ modules (java.base and all JDK modules).
        try {
            FileSystem jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
            Path modulesDir = jrt.getPath("/modules");
            if (Files.isDirectory(modulesDir)) {
                try (Stream<Path> mods = Files.list(modulesDir)) {
                    for (Path mod : mods.toList()) {
                        Path pkgDir = mod.resolve(pathRel);
                        if (Files.isDirectory(pkgDir)) {
                            try (Stream<Path> files = Files.list(pkgDir)) {
                                for (Path f : files.toList()) {
                                    String fn = f.getFileName().toString();
                                    if (fn.endsWith(".class")
                                            && !fn.equals("package-info.class")
                                            && !fn.equals("module-info.class")) {
                                        classNames.add(
                                                packageName
                                                        + "."
                                                        + fn.substring(0, fn.length() - 6));
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Expected/best-effort fallback; ignore.
        }
        // 2. Scan classpath directories & jars.
        try {
            ClassLoader cl = AxiomDumper.class.getClassLoader();
            Enumeration<URL> urls = cl.getResources(pathRel);
            while (urls.hasMoreElements()) {
                URL url = urls.nextElement();
                if ("file".equals(url.getProtocol())) {
                    Path dir = Path.of(url.toURI());
                    if (Files.isDirectory(dir)) {
                        try (Stream<Path> files = Files.list(dir)) {
                            for (Path f : files.toList()) {
                                String fn = f.getFileName().toString();
                                if (fn.endsWith(".class")
                                        && !fn.equals("package-info.class")
                                        && !fn.equals("module-info.class")) {
                                    classNames.add(
                                            packageName + "." + fn.substring(0, fn.length() - 6));
                                }
                            }
                        }
                    }
                } else if ("jar".equals(url.getProtocol())) {
                    JarURLConnection conn = (JarURLConnection) url.openConnection();
                    conn.setUseCaches(false);
                    try (JarFile jar = conn.getJarFile()) {
                        String prefix = pathRel + "/";
                        Enumeration<JarEntry> entries = jar.entries();
                        while (entries.hasMoreElements()) {
                            String name = entries.nextElement().getName();
                            if (name.startsWith(prefix) && name.endsWith(".class")) {
                                String tail = name.substring(prefix.length());
                                if (!tail.contains("/")
                                        && !tail.equals("package-info.class")
                                        && !tail.equals("module-info.class")) {
                                    classNames.add(
                                            packageName
                                                    + "."
                                                    + tail.substring(0, tail.length() - 6));
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Expected/best-effort fallback; ignore.
        }

        List<Class<?>> result = new ArrayList<>();
        for (String binary : classNames) {
            try {
                Class<?> c = Class.forName(binary, false, AxiomDumper.class.getClassLoader());
                if (Modifier.isPublic(c.getModifiers())) {
                    result.add(c);
                }
            } catch (Throwable ignored) {
                // Expected/best-effort fallback; ignore.
            }
        }
        result.sort(Comparator.comparing(Class::getName));
        return result;
    }

    public static int compareMemberOrder(
            String nameA, List<String> paramsA, String nameB, List<String> paramsB) {
        int rA = memberNameRank(nameA);
        int rB = memberNameRank(nameB);
        if (rA != rB) {
            return Integer.compare(rA, rB);
        }
        int nameCmp = nameA.compareTo(nameB);
        if (nameCmp != 0) {
            return nameCmp;
        }
        int min = Math.min(paramsA.size(), paramsB.size());
        for (int i = 0; i < min; i++) {
            int c = paramsA.get(i).compareTo(paramsB.get(i));
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(paramsA.size(), paramsB.size());
    }

    private static int memberNameRank(String name) {
        if ("*".equals(name)) return 0;
        if ("new".equals(name)) return 1;
        return 2;
    }

    private static final class Collections {
        static <T> List<T> nCopies(int n, T val) {
            return java.util.Collections.nCopies(n, val);
        }
    }
}
