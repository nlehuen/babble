package org.babblelang.backend.jvm;

import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_boolean;
import static java.lang.constant.ConstantDescs.CD_void;
import static java.lang.constant.ConstantDescs.INIT_NAME;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.DynamicConstantPoolEntry;
import java.lang.classfile.constantpool.MethodHandleEntry;
import java.lang.classfile.constantpool.MethodTypeEntry;
import java.lang.classfile.constantpool.NameAndTypeEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.instruction.LocalVariable;
import java.lang.classfile.instruction.LocalVariableType;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.babblelang.compiler.AotUsage;
import org.babblelang.compiler.Babblec;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.HirRewriter;
import org.babblelang.runtime.jvm.Implicits;
import org.babblelang.runtime.jvm.Module;

/**
 * AOT jar post-processing for {@link Babblec} ({@code BIP006}, {@code BIP018}):
 *
 * <ol>
 *   <li>Generates a minimal {@code babble/$Implicits} root namespace factory binding only the
 *       implicits referenced by statically compiled modules.
 *   <li>Tree-shakes {@code org/babblelang/**} runtime classes via a {@link ClassFile} constant-pool
 *       reachability walk seeded from compiled user classes and {@code Launcher}.
 *   <li>Strips {@code LocalVariableTable} / {@code LocalVariableTypeTable} attributes from bundled
 *       runtime classes (unless {@code -dbg} is passed) while preserving {@code LineNumberTable}
 *       and {@code SourceFile}.
 * </ol>
 */
final class RuntimeShaker {
    static final String AOT_IMPLICITS_INTERNAL = "babble/$Implicits";
    static final String AOT_IMPLICITS_BINARY = "babble.$Implicits";

    private static final String RUNTIME = "org/babblelang/runtime/jvm/";
    private static final String NATIVES = "org/babblelang/runtime/jvm/natives/";
    private static final String JAVA_NATIVES = NATIVES + "java/";
    private static final String NAMESPACE = RUNTIME + "Namespace";
    private static final String SLOT = RUNTIME + "Slot";
    private static final ClassDesc CD_NAMESPACE = ClassDesc.ofInternalName(NAMESPACE);
    private static final ClassDesc CD_SLOT = ClassDesc.ofInternalName(SLOT);
    private static final ClassDesc CD_IMPORT_FN =
            ClassDesc.ofInternalName(JAVA_NATIVES + "ImportFunction");
    private static final ClassDesc CD_JAVA_PKG =
            ClassDesc.ofInternalName(JAVA_NATIVES + "JavaPackage");
    private static final MethodTypeDesc MTD_VOID = MethodTypeDesc.of(CD_void);
    private static final MethodTypeDesc MTD_BOOL_VOID = MethodTypeDesc.of(CD_void, CD_boolean);
    private static final MethodTypeDesc MTD_STRING_VOID = MethodTypeDesc.of(CD_void, CD_String);
    private static final MethodTypeDesc MTD_DEFINE =
            MethodTypeDesc.of(CD_SLOT, CD_String, CD_boolean);
    private static final MethodTypeDesc MTD_SLOT_SET = MethodTypeDesc.of(CD_void, CD_Object);
    private static final MethodTypeDesc MTD_GET_PACKAGE = MethodTypeDesc.of(CD_JAVA_PKG, CD_String);
    private static final Pattern DESCRIPTOR_CLASS = Pattern.compile("L([A-Za-z_$][\\w/$]*);");

    private RuntimeShaker() {}

    /**
     * Walks the final compiled {@link HirModule} to determine which root implicits are referenced
     * at runtime and whether any dynamic {@code import(expr)} or Java package import is present.
     */
    static AotUsage analyzeAotUsage(HirModule hir) {
        boolean[] flags = new boolean[2]; // [0] = hasDynamicImport, [1] = hasJavaImport
        Set<String> used = new TreeSet<>();
        UnaryOperator<HirExpr> walk =
                new UnaryOperator<>() {
                    @Override
                    public HirExpr apply(HirExpr expr) {
                        if (expr == null) {
                            return null;
                        }
                        switch (expr) {
                            case HirExpr.Call call -> {
                                switch (call.target()) {
                                    case HirCallTarget.Dynamic _ -> {
                                        if (call.receiver() instanceof HirExpr.NameRead nr
                                                && ("import".equals(nr.name())
                                                        || "importe".equals(nr.name()))) {
                                            used.add(nr.name());
                                            if (call.args().size() == 1
                                                    && call.args().get(0).name() == null
                                                    && call.args().get(0).value()
                                                            instanceof HirExpr.Const c
                                                    && c.value() instanceof String s) {
                                                if (!Module.isBabbleModulePath(s)) {
                                                    flags[1] = true;
                                                }
                                            } else {
                                                flags[0] = true;
                                            }
                                            for (HirCallArg arg : call.args()) {
                                                apply(arg.value());
                                            }
                                            return expr;
                                        }
                                    }
                                    case HirCallTarget.JavaConstructor jc -> {
                                        if (!jc.pureStaticCallee() && call.receiver() != null) {
                                            apply(call.receiver());
                                        }
                                        for (HirCallArg arg : call.args()) {
                                            apply(arg.value());
                                        }
                                        return expr;
                                    }
                                    case HirCallTarget.JavaMethod jm -> {
                                        if (!(jm.target().isStatic() && jm.pureStaticReceiver())) {
                                            apply(call.receiver());
                                        }
                                        for (HirCallArg arg : call.args()) {
                                            apply(arg.value());
                                        }
                                        return expr;
                                    }
                                    case HirCallTarget.Super sc -> {
                                        recordTypeRef(sc.superTypeRef(), used, flags);
                                    }
                                    default -> {}
                                }
                            }
                            case HirExpr.NameRead nr -> {
                                String name = nr.name();
                                if ("import".equals(name) || "importe".equals(name)) {
                                    flags[0] = true;
                                    used.add(name);
                                } else if (Implicits.isImplicit(name)) {
                                    used.add(name);
                                    if ("java".equals(name) || "javax".equals(name)) {
                                        flags[1] = true;
                                    }
                                }
                                return expr;
                            }
                            case HirExpr.FieldGet g
                                    when g.target() instanceof HirFieldTarget.JavaField jf -> {
                                if (!(jf.target().isStatic() && jf.pureStaticReceiver())) {
                                    apply(g.receiver());
                                }
                                return expr;
                            }
                            case HirExpr.FieldSet a
                                    when a.target() instanceof HirFieldTarget.JavaField jf -> {
                                if (!(jf.target().isStatic() && jf.pureStaticReceiver())) {
                                    apply(a.receiver());
                                }
                                apply(a.value());
                                return expr;
                            }
                            default -> {}
                        }
                        HirRewriter.rewriteChildren(expr, this);
                        return expr;
                    }
                };
        HirRewriter.rewriteModuleBodies(
                hir,
                stmts -> {
                    for (HirExpr s : stmts) {
                        var unused = walk.apply(s);
                    }
                    return stmts;
                });
        for (org.babblelang.ir.hir.HirClass cls : hir.classes().values()) {
            for (org.babblelang.ir.hir.HirTypeRef tr : cls.implementedTypes()) {
                recordTypeRef(tr, used, flags);
            }
        }
        for (org.babblelang.ir.hir.HirInterface iface : hir.interfaces().values()) {
            for (org.babblelang.ir.hir.HirTypeRef tr : iface.extendedTypes()) {
                recordTypeRef(tr, used, flags);
            }
        }
        return new AotUsage(flags[0], flags[1], used);
    }

    private static void recordTypeRef(
            org.babblelang.ir.hir.HirTypeRef tr, Set<String> used, boolean[] flags) {
        if (tr == null || tr.rootVar() != null || tr.path().isEmpty()) {
            return;
        }
        String root = tr.path().get(0);
        if (Implicits.isImplicit(root)) {
            used.add(root);
            if ("java".equals(root) || "javax".equals(root)) {
                flags[1] = true;
            }
        }
    }

    /**
     * Generates {@code babble/$Implicits.class} with {@code public static Namespace create()}
     * binding only the root implicits in {@code usedImplicits}.
     */
    static byte[] generateImplicitsClass(Set<String> usedImplicits, boolean hasJavaImport) {
        Set<String> sortedImplicits = new TreeSet<>(usedImplicits);
        return ClassFile.of()
                .build(
                        ClassDesc.ofInternalName(AOT_IMPLICITS_INTERNAL),
                        cb -> {
                            cb.withVersion(ClassFile.JAVA_25_VERSION, 0);
                            cb.withFlags(
                                    ClassFile.ACC_PUBLIC
                                            | ClassFile.ACC_FINAL
                                            | ClassFile.ACC_SUPER
                                            | ClassFile.ACC_SYNTHETIC);
                            cb.withMethodBody(
                                    "create",
                                    MethodTypeDesc.of(CD_NAMESPACE),
                                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                    code -> emitCreateBody(code, sortedImplicits, hasJavaImport));
                        });
    }

    private static void emitCreateBody(
            CodeBuilder code, Set<String> sortedImplicits, boolean hasJavaImport) {
        code.new_(CD_NAMESPACE).dup().invokespecial(CD_NAMESPACE, INIT_NAME, MTD_VOID).astore(0);

        boolean needsJavaPkg =
                sortedImplicits.contains("java") || sortedImplicits.contains("javax");
        boolean needsImport =
                sortedImplicits.contains("import") || sortedImplicits.contains("importe");
        boolean useFullImport = hasJavaImport || needsJavaPkg;
        int importLocal = -1;
        if (needsImport || useFullImport) {
            importLocal = 1;
            ClassDesc impCls =
                    ClassDesc.ofInternalName(
                            useFullImport
                                    ? JAVA_NATIVES + "ImportFunction"
                                    : RUNTIME + "ModuleImportFunction");
            code.new_(impCls).dup().invokespecial(impCls, INIT_NAME, MTD_VOID).astore(importLocal);
        }
        if (sortedImplicits.contains("java")) {
            emitDefineJavaPkg(code, importLocal, "java");
        }
        if (sortedImplicits.contains("javax")) {
            emitDefineJavaPkg(code, importLocal, "javax");
        }
        if (sortedImplicits.contains("import")) {
            emitDefineLocal(code, "import", importLocal);
        }
        if (sortedImplicits.contains("importe")) {
            emitDefineLocal(code, "importe", importLocal);
        }
        for (String name : sortedImplicits) {
            switch (name) {
                case "print", "affiche" -> emitDefinePrint(code, name, false);
                case "println", "afficherc" -> emitDefinePrint(code, name, true);
                case "assert", "suppose" -> emitDefineNoArg(code, name, NATIVES + "AssertFunction");
                case "same" -> emitDefineNoArg(code, name, NATIVES + "SameFunction");
                case "classof" -> emitDefineNoArg(code, name, NATIVES + "ClassofFunction");
                case "move", "freeze" ->
                        emitDefineStringArg(code, name, NATIVES + "IdentityFunction");
                case "discard" -> emitDefineNoArg(code, name, NATIVES + "DiscardFunction");
                case "byte" -> emitDefineConvert(code, name, "BYTE");
                case "short" -> emitDefineConvert(code, name, "SHORT");
                case "int" -> emitDefineConvert(code, name, "INT");
                case "long" -> emitDefineConvert(code, name, "LONG");
                case "float" -> emitDefineConvert(code, name, "FLOAT");
                case "double" -> emitDefineConvert(code, name, "DOUBLE");
                case "bool" -> emitDefineConvert(code, name, "BOOL");
                case "char" -> emitDefineConvert(code, name, "CHAR");
                case "string" -> emitDefineConvert(code, name, "STRING");
                default -> {}
            }
        }
        code.aload(0).areturn();
    }

    private static void emitDefineJavaPkg(CodeBuilder code, int importLocal, String pkg) {
        code.aload(0)
                .ldc(pkg)
                .iconst_1()
                .invokevirtual(CD_NAMESPACE, "define", MTD_DEFINE)
                .aload(importLocal)
                .ldc(pkg)
                .invokevirtual(CD_IMPORT_FN, "getPackage", MTD_GET_PACKAGE)
                .invokevirtual(CD_SLOT, "set", MTD_SLOT_SET);
    }

    private static void emitDefineLocal(CodeBuilder code, String name, int local) {
        code.aload(0)
                .ldc(name)
                .iconst_1()
                .invokevirtual(CD_NAMESPACE, "define", MTD_DEFINE)
                .aload(local)
                .invokevirtual(CD_SLOT, "set", MTD_SLOT_SET);
    }

    private static void emitDefinePrint(CodeBuilder code, String name, boolean newline) {
        ClassDesc printCls = ClassDesc.ofInternalName(NATIVES + "PrintFunction");
        code.aload(0)
                .ldc(name)
                .iconst_1()
                .invokevirtual(CD_NAMESPACE, "define", MTD_DEFINE)
                .new_(printCls)
                .dup();
        if (newline) {
            code.iconst_1();
        } else {
            code.iconst_0();
        }
        code.invokespecial(printCls, INIT_NAME, MTD_BOOL_VOID)
                .invokevirtual(CD_SLOT, "set", MTD_SLOT_SET);
    }

    private static void emitDefineNoArg(CodeBuilder code, String name, String cls) {
        ClassDesc target = ClassDesc.ofInternalName(cls);
        code.aload(0)
                .ldc(name)
                .iconst_1()
                .invokevirtual(CD_NAMESPACE, "define", MTD_DEFINE)
                .new_(target)
                .dup()
                .invokespecial(target, INIT_NAME, MTD_VOID)
                .invokevirtual(CD_SLOT, "set", MTD_SLOT_SET);
    }

    private static void emitDefineStringArg(CodeBuilder code, String name, String cls) {
        ClassDesc target = ClassDesc.ofInternalName(cls);
        code.aload(0)
                .ldc(name)
                .iconst_1()
                .invokevirtual(CD_NAMESPACE, "define", MTD_DEFINE)
                .new_(target)
                .dup()
                .ldc(name)
                .invokespecial(target, INIT_NAME, MTD_STRING_VOID)
                .invokevirtual(CD_SLOT, "set", MTD_SLOT_SET);
    }

    private static void emitDefineConvert(CodeBuilder code, String name, String field) {
        ClassDesc cls = ClassDesc.ofInternalName(NATIVES + "ConvertFunction");
        code.aload(0)
                .ldc(name)
                .iconst_1()
                .invokevirtual(CD_NAMESPACE, "define", MTD_DEFINE)
                .getstatic(cls, field, cls)
                .invokevirtual(CD_SLOT, "set", MTD_SLOT_SET);
    }

    /**
     * Returns only the entries of {@code allRuntimeClasses} transitively reachable from {@code
     * programClasses} and {@code Launcher}.
     */
    static Map<String, byte[]> shake(
            Map<String, byte[]> programClasses, Map<String, byte[]> allRuntimeClasses) {
        Set<String> reachable = new HashSet<>();
        Deque<String> worklist = new ArrayDeque<>();

        for (String root :
                new String[] {
                    RUNTIME + "Launcher.class",
                    RUNTIME + "ProgramIndex.class",
                    RUNTIME + "ModuleCompiler.class"
                }) {
            if (allRuntimeClasses.containsKey(root) && reachable.add(root)) {
                worklist.add(root);
            }
        }
        for (byte[] bytes : programClasses.values()) {
            for (String ref : collectRefs(bytes)) {
                String key = ref + ".class";
                if (allRuntimeClasses.containsKey(key) && reachable.add(key)) {
                    worklist.add(key);
                }
            }
        }
        while (!worklist.isEmpty()) {
            String current = worklist.poll();
            byte[] bytes = allRuntimeClasses.get(current);
            if (bytes == null) {
                continue;
            }
            for (String ref : collectRefs(bytes)) {
                String key = ref + ".class";
                if (allRuntimeClasses.containsKey(key) && reachable.add(key)) {
                    worklist.add(key);
                }
            }
        }
        Map<String, byte[]> trimmed = new TreeMap<>();
        for (Map.Entry<String, byte[]> e : allRuntimeClasses.entrySet()) {
            if (reachable.contains(e.getKey())) {
                trimmed.put(e.getKey(), e.getValue());
            }
        }
        return trimmed;
    }

    /**
     * Strips {@code LocalVariableTable} and {@code LocalVariableTypeTable} attributes from a
     * runtime {@code .class} file while preserving {@code LineNumberTable} and {@code SourceFile}.
     */
    static byte[] stripDebugLocals(byte[] classBytes) {
        ClassFile cf = ClassFile.of();
        ClassModel cm = cf.parse(classBytes);
        return cf.transformClass(
                cm,
                ClassTransform.transformingMethodBodies((cb, ce) -> {
                    if (!(ce instanceof LocalVariable || ce instanceof LocalVariableType)) {
                        cb.with(ce);
                    }
                }));
    }

    /** Collects all internal class names referenced by {@code classBytes}. */
    static Set<String> collectRefs(byte[] classBytes) {
        Set<String> refs = new HashSet<>();
        ClassModel cm = ClassFile.of().parse(classBytes);
        for (PoolEntry entry : cm.constantPool()) {
            switch (entry) {
                case ClassEntry ce -> addInternalOrArray(ce.asInternalName(), refs);
                case NameAndTypeEntry nte -> addDesc(nte.type().stringValue(), refs);
                case MethodTypeEntry mte -> addDesc(mte.descriptor().stringValue(), refs);
                case MethodHandleEntry mhe -> {
                    addInternalOrArray(mhe.reference().owner().asInternalName(), refs);
                    addDesc(mhe.reference().type().stringValue(), refs);
                }
                case DynamicConstantPoolEntry dce -> addDesc(dce.type().stringValue(), refs);
                default -> {}
            }
        }
        for (FieldModel f : cm.fields()) {
            addDesc(f.fieldType().stringValue(), refs);
        }
        for (MethodModel m : cm.methods()) {
            addDesc(m.methodType().stringValue(), refs);
        }
        return refs;
    }

    private static void addInternalOrArray(String name, Set<String> refs) {
        if (name == null || name.isEmpty()) {
            return;
        }
        if (name.charAt(0) == '[') {
            addDesc(name, refs);
        } else {
            refs.add(name);
        }
    }

    private static void addDesc(String desc, Set<String> refs) {
        if (desc == null) {
            return;
        }
        Matcher m = DESCRIPTOR_CLASS.matcher(desc);
        while (m.find()) {
            refs.add(m.group(1));
        }
    }
}
