package org.babblelang.analysis;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.interop.AxiomDumper;
import org.babblelang.analysis.interop.JvmDescriptors;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.ast.AstAxiom;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.engine.BabbleScriptEngine;

/**
 * Validation of the curated axioms: the BIP019 §3.4 canonical order of an axiom source, and that
 * every curated member axiom matches a public member of its class (BIP019 §7). {@code
 * AxiomsTestCase} runs it over every {@code curated.ba}; it lives with the tests, in the analysis
 * package for its access to {@link AxiomData}.
 */
public final class CuratedAxiomValidation {
    private CuratedAxiomValidation() {}

    /**
     * Checks that an axiom source obeys the BIP019 §3.4 canonical order; returns violations (empty
     * if valid).
     */
    public static List<String> checkCanonicalOrder(String source, String sourceName) {
        return checkCanonicalOrder(source, sourceName, null);
    }

    /**
     * Checks canonical order and (if non-null) that every class belongs to {@code expectedPackage}.
     */
    public static List<String> checkCanonicalOrder(
            String source, String sourceName, String expectedPackage) {
        try {
            AstFile file = BabbleScriptEngine.parseSource(source, sourceName);
            return checkCanonicalOrder(file, expectedPackage);
        } catch (javax.script.ScriptException e) {
            return List.of("Failed to parse " + sourceName + ": " + e.getMessage());
        }
    }

    private static List<String> checkCanonicalOrder(AstFile file, String expectedPackage) {
        List<String> violations = new ArrayList<>();
        String prevClassBinary = null;
        boolean prevWasClassAxiom = false;
        String prevMemberName = null;
        List<String> prevMemberParams = null;

        for (AstExpr expr : file.expressions()) {
            if (!(expr instanceof AstExpr.Axiom ax)) {
                violations.add("Non-axiom expression in curated.ba at line " + expr.line());
                continue;
            }
            List<String> path = ax.target().segments();
            boolean isClass = ax.axiomType() instanceof AstAxiom.AxiomType.Class;
            List<String> clsPath = isClass ? path : path.subList(0, path.size() - 1);
            Class<?> cls = JavaTypeBridge.loadClass(String.join(".", clsPath));
            if (cls == null) {
                violations.add(
                        "Unknown class " + String.join(".", clsPath) + " at line " + ax.line());
                continue;
            }
            if (expectedPackage != null && !expectedPackage.equals(cls.getPackageName())) {
                violations.add(
                        "Class "
                                + cls.getName()
                                + " does not belong to package "
                                + expectedPackage);
            }
            String binary = cls.getName();
            String memberName = isClass ? null : path.get(path.size() - 1);
            List<String> memberParams = List.of();
            if (!isClass) {
                List<String> errs = new ArrayList<>();
                AxiomParser.ParsedAxiom parsed =
                        AxiomParser.parse(ax, null, true, (m, at) -> errs.add(m));
                if (parsed != null && parsed.memberAxiom() != null) {
                    memberParams = parsed.memberAxiom().paramDescriptors();
                }
            }

            if (prevClassBinary != null) {
                int cmp = binary.compareTo(prevClassBinary);
                if (cmp < 0) {
                    violations.add(
                            "Axiom for " + binary + " must appear before " + prevClassBinary);
                } else if (cmp == 0) {
                    if (isClass && !prevWasClassAxiom) {
                        violations.add(
                                "Class axiom for "
                                        + binary
                                        + " must appear before its member axioms");
                    } else if (!isClass && !prevWasClassAxiom) {
                        int mCmp =
                                AxiomDumper.compareMemberOrder(
                                        memberName, memberParams, prevMemberName, prevMemberParams);
                        if (mCmp < 0) {
                            violations.add(
                                    "Member axiom "
                                            + binary
                                            + "."
                                            + memberName
                                            + " is out of order after "
                                            + prevMemberName);
                        }
                    }
                }
            }
            prevClassBinary = binary;
            prevWasClassAxiom = isClass;
            prevMemberName = memberName;
            prevMemberParams = memberParams;

            if (ax.axiomType() instanceof AstAxiom.AxiomType.Class clsAx) {
                checkClassWordOrder(clsAx, binary, violations);
                Map<String, String> classTypeVars =
                        AxiomParser.buildClassTypeVars(ax.typeParams(), cls, (m, at) -> {});
                if (clsAx.instanceMembers() != null) {
                    checkMemberSectionOrder(
                            clsAx.instanceMembers(), cls, classTypeVars, violations);
                }
                if (clsAx.staticMembers() != null) {
                    checkMemberSectionOrder(clsAx.staticMembers(), cls, classTypeVars, violations);
                }
            } else if (ax.axiomType() instanceof AstAxiom.AxiomType.Fn fnAx) {
                checkEffectWordOrder(fnAx, binary + "." + memberName, violations);
            }
        }
        return violations;
    }

    private static void checkClassWordOrder(
            AstAxiom.AxiomType.Class typeCtx, String binary, List<String> violations) {
        int prevRank = -1;
        for (AstExpr.WordToken w : typeCtx.classWords()) {
            int rank = AxiomData.CLASS_WORD_ORDER.indexOf(w.text());
            if (rank < 0) {
                violations.add("Unknown class word '" + w.text() + "' on " + binary);
            } else if (rank <= prevRank) {
                violations.add("Class word '" + w.text() + "' out of canonical order on " + binary);
            } else {
                prevRank = rank;
            }
        }
    }

    private static void checkEffectWordOrder(
            AstAxiom.AxiomType.Fn typeCtx, String label, List<String> violations) {
        AstAxiom.AxiomEffectPrefix prefix = typeCtx.effectPrefix();
        if (prefix == null) {
            return;
        }
        int prevRank = -1;
        for (AstExpr.WordToken w : prefix.words()) {
            int rank = AxiomData.EFFECT_WORD_ORDER.indexOf(w.text());
            if (rank < 0) {
                violations.add("Unknown effect word '" + w.text() + "' on " + label);
            } else if (rank <= prevRank) {
                violations.add("Effect word '" + w.text() + "' out of canonical order on " + label);
            } else {
                prevRank = rank;
            }
        }
    }

    private static void checkMemberSectionOrder(
            List<AstAxiom.AxiomMember> members,
            Class<?> cls,
            Map<String, String> classTypeVars,
            List<String> violations) {
        String prevName = null;
        List<String> prevParams = null;
        boolean prevHasSig = false;
        for (AstAxiom.AxiomMember mCtx : members) {
            String name = mCtx.name();
            AxiomData.MemberAxiom parsed = null;
            if (mCtx.type() instanceof AstAxiom.AxiomType.Fn fnAx) {
                checkEffectWordOrder(fnAx, cls.getName() + "." + name, violations);
                parsed =
                        AxiomParser.parseFnAxiom(
                                fnAx,
                                cls,
                                name,
                                AxiomData.MemberKind.ANY,
                                false,
                                classTypeVars,
                                null,
                                true,
                                (m, at) -> {});
            }
            boolean hasSig = parsed != null && parsed.hasSignature();
            List<String> params = parsed != null ? parsed.paramDescriptors() : List.of();
            if (prevName != null) {
                int cmp = AxiomDumper.compareMemberOrder(name, params, prevName, prevParams);
                if (cmp < 0 || (cmp == 0 && !hasSig && prevHasSig)) {
                    violations.add(
                            "Member "
                                    + cls.getName()
                                    + "."
                                    + name
                                    + params
                                    + " out of canonical order after "
                                    + prevName
                                    + prevParams);
                }
            }
            prevName = name;
            prevParams = params;
            prevHasSig = hasSig;
        }
    }

    /**
     * Validates every curated member axiom in {@code packageName}'s {@code curated.ba} against the
     * actual public Java methods and constructors of its target class ({@code BIP019} §7). A
     * JDK-internal target class (non-public, or in a package its module does not export) matches
     * its declared methods instead.
     */
    public static List<String> validateCuratedPackage(BuiltinAxioms axioms, String packageName) {
        AxiomData.AxiomTable table = axioms.loadPackage(packageName);
        List<String> errors = new ArrayList<>();
        for (Map.Entry<Class<?>, List<AxiomData.MemberAxiom>> entry :
                table.membersByOwner().entrySet()) {
            Class<?> cls = entry.getKey();
            for (AxiomData.MemberAxiom m : entry.getValue()) {
                if ("*".equals(m.name())) {
                    continue;
                }
                if (m.isConstructor()) {
                    boolean matched = false;
                    for (Constructor<?> c : cls.getConstructors()) {
                        if (m.matches(c)) {
                            matched = true;
                            break;
                        }
                    }
                    if (!matched) {
                        errors.add(
                                "Curated constructor axiom matches no public constructor: "
                                        + cls.getName()
                                        + ".new"
                                        + (m.hasSignature() ? m.paramDescriptors() : ""));
                    }
                } else {
                    List<Method> matchedMethods = new ArrayList<>();
                    for (Method jm : cls.getMethods()) {
                        if (m.matches(jm)) {
                            matchedMethods.add(jm);
                        }
                    }
                    if (matchedMethods.isEmpty() && isJdkInternal(cls)) {
                        // A JDK-internal class (java.lang.CharacterData, jdk.internal.util) is only
                        // reached by bytecode analysis, never by Babble code: match its declared
                        // methods instead of public ones (BIP054-I1).
                        for (Method jm : cls.getDeclaredMethods()) {
                            if (m.matches(jm)) {
                                matchedMethods.add(jm);
                            }
                        }
                    }
                    if (matchedMethods.isEmpty() && cls.isInterface()) {
                        for (Method om : Object.class.getMethods()) {
                            if (m.matches(om)) {
                                matchedMethods.add(om);
                            }
                        }
                    }
                    if (matchedMethods.isEmpty()) {
                        errors.add(
                                "Curated method axiom matches no public method: "
                                        + cls.getName()
                                        + "."
                                        + m.name()
                                        + (m.hasSignature() ? m.paramDescriptors() : ""));
                    } else if (!m.hasSignature() && m.returnDescriptor() != null) {
                        for (Method jm : matchedMethods) {
                            if (jm.isBridge() || jm.isSynthetic()) {
                                continue;
                            }
                            String actualRet = jm.getReturnType().descriptorString();
                            if (!m.returnDescriptor().equals(actualRet)) {
                                errors.add(
                                        "Curated return-only axiom return type mismatch on "
                                                + cls.getName()
                                                + "."
                                                + m.name()
                                                + JvmDescriptors.methodDescriptor(jm)
                                                + ": expected "
                                                + m.returnDescriptor()
                                                + ", actual "
                                                + actualRet);
                            }
                        }
                    }
                }
            }
        }
        return errors;
    }

    /**
     * Lists all Java package names that have a {@code curated.ba} resource under {@code
     * org/babblelang/axioms/} on the classpath (directory or jar, §2.1).
     */
    public static Set<String> discoverCuratedPackages() throws IOException {
        Set<String> packages = new TreeSet<>();
        ClassLoader cl = BuiltinAxioms.class.getClassLoader();
        Enumeration<URL> roots = cl.getResources(BuiltinAxioms.AXIOMS_RESOURCE_ROOT);
        while (roots.hasMoreElements()) {
            URL url = roots.nextElement();
            if ("file".equals(url.getProtocol())) {
                try {
                    Path dir = Path.of(url.toURI());
                    try (Stream<Path> walk = Files.walk(dir)) {
                        walk.filter(p -> p.getFileName().toString().equals("curated.ba"))
                                .forEach(p -> {
                                    Path rel = dir.relativize(p.getParent());
                                    String pkg =
                                            rel.toString().replace('\\', '/').replace('/', '.');
                                    packages.add(pkg);
                                });
                    }
                } catch (Exception e) {
                    throw new IOException("Failed to scan axioms directory " + url, e);
                }
            } else if ("jar".equals(url.getProtocol())) {
                JarURLConnection conn = (JarURLConnection) url.openConnection();
                conn.setUseCaches(false);
                try (JarFile jar = conn.getJarFile()) {
                    Enumeration<JarEntry> entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        String name = entries.nextElement().getName();
                        if (name.startsWith(BuiltinAxioms.AXIOMS_RESOURCE_ROOT)
                                && name.endsWith("/curated.ba")) {
                            String rel =
                                    name.substring(
                                            BuiltinAxioms.AXIOMS_RESOURCE_ROOT.length(),
                                            name.length() - "/curated.ba".length());
                            packages.add(rel.replace('/', '.'));
                        }
                    }
                }
            }
        }
        return java.util.Collections.unmodifiableSet(packages);
    }

    private static boolean isJdkInternal(Class<?> cls) {
        return !java.lang.reflect.Modifier.isPublic(cls.getModifiers())
                || !cls.getModule().isExported(cls.getPackageName());
    }
}
