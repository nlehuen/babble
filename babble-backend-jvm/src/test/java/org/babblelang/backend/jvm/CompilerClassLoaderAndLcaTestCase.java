package org.babblelang.backend.jvm;

import java.io.PrintWriter;
import java.io.Writer;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver.ClassHierarchyInfo;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.runtime.jvm.Implicits;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for compiler classloader and type-hierarchy internals: {@link CompositeClassLoader}
 * flattening and precedence, {@link JvmClassHierarchy} class-hierarchy resolution and
 * assignability, and child-{@link ClassLoader} SAM {@link Proxy} fallback.
 */
public class CompilerClassLoaderAndLcaTestCase {

    private static byte[] emptyPublicClass(String internalName) {
        return ClassFile.of()
                .build(
                        ClassDesc.ofInternalName(internalName),
                        cb -> {
                            cb.withVersion(ClassFile.JAVA_25_VERSION, 0);
                            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER);
                        });
    }

    private static final class NamedLoader extends ClassLoader {
        private final Map<String, byte[]> defs;

        NamedLoader(ClassLoader parent, Map<String, byte[]> defs) {
            super(parent);
            this.defs = defs;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = defs.get(name);
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    private static final class FacesProbeLoader extends ClassLoader {
        FacesProbeLoader(ClassLoader parent) {
            super(parent);
        }

        Class<?> defineChildSam() {
            String internalName = "org/babblelang/compiler/dynamic/ChildIntOp";
            byte[] bytes =
                    ClassFile.of()
                            .build(
                                    ClassDesc.ofInternalName(internalName),
                                    cb -> {
                                        cb.withVersion(ClassFile.JAVA_25_VERSION, 0);
                                        cb.withFlags(
                                                ClassFile.ACC_PUBLIC
                                                        | ClassFile.ACC_ABSTRACT
                                                        | ClassFile.ACC_INTERFACE);
                                        cb.withMethod(
                                                "apply",
                                                MethodTypeDesc.ofDescriptor("(I)I"),
                                                ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT,
                                                mb -> {});
                                    });
            return defineClass(
                    "org.babblelang.compiler.dynamic.ChildIntOp", bytes, 0, bytes.length);
        }

        Class<?> defineChildCaller(Class<?> sam) {
            String samInternal = sam.getName().replace('.', '/');
            String internalName = "org/babblelang/compiler/dynamic/ChildCaller";
            byte[] bytes =
                    ClassFile.of()
                            .build(
                                    ClassDesc.ofInternalName(internalName),
                                    cb -> {
                                        cb.withVersion(ClassFile.JAVA_25_VERSION, 0);
                                        cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER);
                                        cb.withMethodBody(
                                                "call",
                                                MethodTypeDesc.ofDescriptor(
                                                        "(L" + samInternal + ";I)I"),
                                                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                                code ->
                                                        code.aload(0)
                                                                .iload(1)
                                                                .invokeinterface(
                                                                        ClassDesc.ofInternalName(
                                                                                samInternal),
                                                                        "apply",
                                                                        MethodTypeDesc.ofDescriptor(
                                                                                "(I)I"))
                                                                .ireturn());
                                    });
            return defineClass(
                    "org.babblelang.compiler.dynamic.ChildCaller", bytes, 0, bytes.length);
        }
    }

    @Test
    public void testCompositeClassLoaderFlatteningIdentityDeduplicationAndPrecedence()
            throws Exception {
        ClassLoader parent =
                new NamedLoader(
                        CompilerClassLoaderAndLcaTestCase.class.getClassLoader(),
                        Map.of(
                                "p.Shared",
                                emptyPublicClass("p/Shared"),
                                "p.ParentOnly",
                                emptyPublicClass("p/ParentOnly")));

        ClassLoader innerParent =
                new NamedLoader(
                        null, Map.of("p.FromInnerParent", emptyPublicClass("p/FromInnerParent")));
        ClassLoader firstDelegate =
                new NamedLoader(
                        null,
                        Map.of(
                                "p.Shared",
                                emptyPublicClass("p/Shared"),
                                "p.Collision",
                                emptyPublicClass("p/Collision"),
                                "p.OnlyFirst",
                                emptyPublicClass("p/OnlyFirst")));
        ClassLoader secondDelegate =
                new NamedLoader(
                        null,
                        Map.of(
                                "p.Collision",
                                emptyPublicClass("p/Collision"),
                                "p.OnlySecond",
                                emptyPublicClass("p/OnlySecond")));

        CompositeClassLoader inner = new CompositeClassLoader(innerParent, List.of(firstDelegate));
        CompositeClassLoader outer =
                new CompositeClassLoader(
                        parent, Arrays.asList(null, parent, inner, firstDelegate, secondDelegate));

        // Flattened in order: inner's delegates (firstDelegate), inner's distinct parent
        // (innerParent),
        // then secondDelegate; null, outer's own parent, and duplicate firstDelegate are omitted.
        Assertions.assertEquals(
                List.of(firstDelegate, innerParent, secondDelegate), outer.delegates());

        // Parent-first AOT precedence beats delegate definitions of the same binary name.
        Class<?> shared = outer.loadClass("p.Shared");
        Assertions.assertSame(parent, shared.getClassLoader());
        Assertions.assertSame(parent, outer.loadClass("p.ParentOnly").getClassLoader());

        // Delegate order precedence (e.g. TCCL before dependency loaders).
        Assertions.assertSame(firstDelegate, outer.loadClass("p.Collision").getClassLoader());
        Assertions.assertSame(firstDelegate, outer.loadClass("p.OnlyFirst").getClassLoader());
        Assertions.assertSame(innerParent, outer.loadClass("p.FromInnerParent").getClassLoader());
        Assertions.assertSame(secondDelegate, outer.loadClass("p.OnlySecond").getClassLoader());
        Assertions.assertThrows(
                ClassNotFoundException.class, () -> outer.loadClass("p.DoesNotExist"));
    }

    @Test
    public void testJvmClassHierarchyResolverAndAssignability() {
        String script = "gen/Script$1";
        String object = "java/lang/Object";
        Map<String, List<String>> genClasses = new HashMap<>();
        Map<String, List<String>> genIfaces = new HashMap<>();

        // Diamond of generated Babble interfaces + concrete classes
        genIfaces.put("gen/Base", List.of());
        genIfaces.put("gen/Left", List.of("gen/Base"));
        genIfaces.put("gen/Right", List.of("gen/Base"));
        genIfaces.put("gen/Leaf", List.of("gen/Left", "gen/Right"));
        genClasses.put("gen/C1", List.of(object, "gen/Left", "java/lang/Runnable"));
        genClasses.put("gen/NumSub1", List.of("java/lang/Number"));
        genClasses.put("gen/Unrelated", List.of(object));

        JvmClassHierarchy hierarchy =
                new JvmClassHierarchy(
                        CompilerClassLoaderAndLcaTestCase.class.getClassLoader(),
                        script,
                        genClasses,
                        genIfaces);

        // ClassHierarchyResolver.getClassInfo
        Assertions.assertEquals(
                ClassHierarchyInfo.ofInterface(),
                hierarchy.getClassInfo(ClassDesc.ofInternalName("gen/Left")));
        Assertions.assertEquals(
                ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object),
                hierarchy.getClassInfo(ClassDesc.ofInternalName("gen/C1")));
        Assertions.assertEquals(
                ClassHierarchyInfo.ofClass(ClassDesc.ofInternalName("java/lang/Number")),
                hierarchy.getClassInfo(ClassDesc.ofInternalName("gen/NumSub1")));
        Assertions.assertEquals(
                ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object),
                hierarchy.getClassInfo(ClassDesc.ofInternalName(script)));
        Assertions.assertEquals(
                ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object),
                hierarchy.getClassInfo(ClassDesc.ofDescriptor("[I")));
        Assertions.assertEquals(
                ClassHierarchyInfo.ofClass(ClassDesc.ofInternalName("java/lang/Number")),
                hierarchy.getClassInfo(ClassDesc.ofInternalName("java/lang/Integer")));

        // Assignability over generated diamond, concrete classes, arrays, and Java stdlib
        Assertions.assertTrue(hierarchy.isJvmAssignable("gen/Base", "gen/Leaf"));
        Assertions.assertTrue(hierarchy.isJvmAssignable("gen/Base", "gen/C1"));
        Assertions.assertTrue(hierarchy.isJvmAssignable("java/lang/Runnable", "gen/C1"));
        Assertions.assertTrue(hierarchy.isJvmAssignable("java/lang/Number", "gen/NumSub1"));
        Assertions.assertTrue(hierarchy.isJvmAssignable(object, script));
        Assertions.assertTrue(hierarchy.isJvmAssignable("java/lang/Cloneable", "[I"));
        Assertions.assertTrue(hierarchy.isJvmAssignable("java/io/Serializable", "[I"));
        Assertions.assertTrue(hierarchy.isJvmAssignable("[Lgen/Base;", "[Lgen/Leaf;"));
        Assertions.assertTrue(
                hierarchy.isJvmAssignable("java/util/Collection", "java/util/ArrayList"));
        Assertions.assertFalse(hierarchy.isJvmAssignable("gen/Left", "gen/Unrelated"));
        Assertions.assertFalse(hierarchy.isJvmAssignable("gen/Left", object));
        Assertions.assertFalse(hierarchy.isJvmAssignable("gen/Left", "java/lang/String"));
        Assertions.assertFalse(hierarchy.isJvmAssignable("[I", object));
        Assertions.assertFalse(hierarchy.isJvmAssignable("[I", "[J"));
        Assertions.assertFalse(hierarchy.isJvmAssignable(null, "gen/C1"));
        Assertions.assertFalse(hierarchy.isJvmAssignable("gen/C1", null));
        Assertions.assertFalse(
                hierarchy.isJvmAssignable("java/lang/String", "no/such/MissingClass"));
        // Second lookup hits negative cache cleanly
        Assertions.assertFalse(
                hierarchy.isJvmAssignable("java/lang/String", "no/such/MissingClass"));
        // Verify generated types are never queried against runtimeLoader (avoids
        // CompositeClassLoader ClassNotFoundException churn during CHECKCAST elision).
        java.util.List<String> queried = new java.util.ArrayList<>();
        ClassLoader trackingLoader =
                new ClassLoader(CompilerClassLoaderAndLcaTestCase.class.getClassLoader()) {
                    @Override
                    protected Class<?> findClass(String name) throws ClassNotFoundException {
                        queried.add(name);
                        throw new ClassNotFoundException(name);
                    }
                };
        JvmClassHierarchy tracked =
                new JvmClassHierarchy(trackingLoader, script, genClasses, genIfaces);
        Assertions.assertFalse(tracked.isJvmAssignable("gen/Left", object));
        Assertions.assertFalse(tracked.isJvmAssignable("gen/Left", "java/lang/String"));
        Assertions.assertFalse(tracked.isJvmAssignable("gen/Left", "gen/Unrelated"));
        Assertions.assertTrue(tracked.isJvmAssignable("gen/Base", "gen/C1"));
        Assertions.assertEquals(List.of(), queried);
    }

    @Test
    public void testChildClassLoaderSamFallsBackToProxyCleanly() throws Exception {
        // Generate a public functional interface + helper class in an isolated child ClassLoader
        // invisible to Faces.class.getClassLoader(), proving Faces falls back to Proxy cleanly.
        ClassLoader parent = FacesProbeLoader.class.getClassLoader();
        FacesProbeLoader childLoader = new FacesProbeLoader(parent);
        Class<?> childSam = childLoader.defineChildSam();
        Class<?> childCaller = childLoader.defineChildCaller(childSam);
        Method runIt = childCaller.getMethod("call", childSam, int.class);

        Object callable =
                BabbleScriptEngineFactory.INSTANCE
                        .getScriptEngine()
                        .eval("fn (x: int): int -> ( x + 40 )");
        ScriptRuntime rt =
                new ScriptRuntime(Implicits.create(), new PrintWriter(Writer.nullWriter()), null);
        Object adapted = org.babblelang.runtime.jvm.Faces.toJava(callable, childSam, rt);

        Assertions.assertTrue(childSam.isInstance(adapted));
        Assertions.assertTrue(
                Proxy.isProxyClass(adapted.getClass()),
                "SAM loaded in child ClassLoader invisible to Faces must fall back to Proxy");
        Assertions.assertEquals(42, runIt.invoke(null, adapted, 2));
    }

    @Test
    public void testScriptClassLoaderCodeSourceAndSourceFileName() throws Exception {
        byte[] clsBytes = emptyPublicClass("babble/code_source_probe");
        ScriptClassLoader loader =
                new ScriptClassLoader(
                        CompilerClassLoaderAndLcaTestCase.class.getClassLoader(),
                        Map.of("babble.code_source_probe", clsBytes));
        Class<?> loaded = loader.loadClass("babble.code_source_probe");
        Assertions.assertNotNull(loaded.getProtectionDomain());
        Assertions.assertNotNull(loaded.getProtectionDomain().getCodeSource());
        Assertions.assertNotNull(loaded.getProtectionDomain().getCodeSource().getLocation());

        Assertions.assertEquals("<input>", JvmPrimitives.sourceFileName(null));
        Assertions.assertEquals("<input>", JvmPrimitives.sourceFileName(""));
        Assertions.assertEquals("<input>", JvmPrimitives.sourceFileName("<input>"));
        Assertions.assertEquals("trace.ba", JvmPrimitives.sourceFileName("trace.ba"));
        Assertions.assertEquals("math.ba", JvmPrimitives.sourceFileName("pkg/sub/math.ba"));
        Assertions.assertEquals("win.ba", JvmPrimitives.sourceFileName("C:\\dir\\sub\\win.ba"));
        Assertions.assertEquals("dir/", JvmPrimitives.sourceFileName("dir/"));
    }

    @Test
    public void testScriptClassLoaderShadowsParentAotClassesInSession() throws Exception {
        ClassLoader parent =
                new NamedLoader(
                        CompilerClassLoaderAndLcaTestCase.class.getClassLoader(),
                        Map.of("babble.std.FakeMod", emptyPublicClass("babble/std/FakeMod")));
        ScriptClassLoader dep =
                new ScriptClassLoader(
                        parent,
                        Map.of("babble.std.FakeMod", emptyPublicClass("babble/std/FakeMod")));
        CompositeClassLoader composite = new CompositeClassLoader(parent, List.of(dep));

        Assertions.assertSame(dep, dep.loadClass("babble.std.FakeMod").getClassLoader());
        Assertions.assertSame(dep, composite.loadClass("babble.std.FakeMod").getClassLoader());
    }

    @Test
    public void testArgumentsRequireAndRejectLeftoversHelpers() {
        org.babblelang.runtime.jvm.Arguments.require("ok", "x");
        Assertions.assertThrows(
                org.babblelang.runtime.jvm.BabbleException.class,
                () ->
                        org.babblelang.runtime.jvm.Arguments.require(
                                org.babblelang.runtime.jvm.Arguments.MISSING, "x"));

        org.babblelang.runtime.jvm.Arguments.rejectLeftovers(null);
        org.babblelang.runtime.jvm.Arguments.Binder binder =
                org.babblelang.runtime.jvm.Arguments.binder(
                        new String[] {"a", "b"}, new Object[] {"v1"}, null);
        Assertions.assertEquals("v1", binder.takeRequired(0));
        Assertions.assertThrows(
                org.babblelang.runtime.jvm.BabbleException.class, () -> binder.takeRequired(1));
        org.babblelang.runtime.jvm.Arguments.rejectLeftovers(binder);

        org.babblelang.runtime.jvm.Arguments.Binder extra =
                org.babblelang.runtime.jvm.Arguments.binder(
                        new String[] {"a"}, new Object[] {"v1", "v2"}, null);
        Assertions.assertThrows(
                org.babblelang.runtime.jvm.BabbleException.class,
                () -> org.babblelang.runtime.jvm.Arguments.rejectLeftovers(extra));
    }
}
