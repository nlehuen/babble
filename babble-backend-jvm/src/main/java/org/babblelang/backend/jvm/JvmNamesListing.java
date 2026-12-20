package org.babblelang.backend.jvm;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.babblelang.ir.IrDumpable;
import org.babblelang.ir.IrTarget;
import org.babblelang.ir.IrTier;

/**
 * The {@link IrTier#JVM} listing of a compiled module: the Java package, classes, fields, and
 * method signatures the JVM backend generated for it, as {@code javap} would name them, without any
 * bytecode ({@code BIP065-D7}). Targets: {@code module} (everything), {@code top-level} (the
 * package, its nest, and one header line per class), and {@code class=<JVM simple name>} (one class
 * with its members; {@code record=} and {@code interface=} name a class the same way). {@code
 * .batest.md} {@code jvm} blocks compare it, so a spec can show how Babble modules, types,
 * functions, and members are named on the JVM.
 *
 * <p>The listing omits the runtime's own plumbing, which every compiled type carries whatever its
 * Babble source: the {@code $babble$*} hook fields and methods and the runtime marker interfaces
 * ({@code BabbleCompiledObject}, {@code BabbleEnumConstant}). Types of the listed package, of
 * {@code java.lang}, and of the Babble runtime are written by their simple names; any other type by
 * its qualified name. The numbered package of an anonymous script ({@code script_17}) is written
 * {@code script_N}, so the listing does not depend on how many scripts ran before.
 */
final class JvmNamesListing implements IrDumpable {
    private static final String HOOK_PREFIX = "$babble$";
    private static final String RUNTIME_PACKAGE = "org/babblelang/runtime/jvm/";
    private static final String COMMON_PACKAGE = "org/babblelang/common/";
    private static final Pattern SCRIPT_NUMBER = Pattern.compile("script_\\d+");

    private static final ClassFile PARSER =
            ClassFile.of(
                    ClassFile.DebugElementsOption.DROP_DEBUG,
                    ClassFile.LineNumbersOption.DROP_LINE_NUMBERS);

    private final String holder;
    private final Map<String, byte[]> classes;

    /**
     * @param holder internal name of the module holder class ({@code babble/lib/vec3/Vec3Ba})
     * @param classes generated class files by internal name, the holder first
     */
    JvmNamesListing(String holder, Map<String, byte[]> classes) {
        this.holder = holder;
        this.classes = new LinkedHashMap<>(classes);
    }

    @Override
    public IrTier tier() {
        return IrTier.JVM;
    }

    @Override
    public String printRaw() {
        return printCanonical(new IrTarget.Module());
    }

    @Override
    public String printCanonical(IrTarget target) {
        List<ClassListing> listings = new ArrayList<>();
        for (byte[] bytes : classes.values()) {
            listings.add(ClassListing.read(bytes));
        }
        StringBuilder out = new StringBuilder();
        switch (target) {
            case IrTarget.Module m -> {
                renderPackage(out, listings);
                for (ClassListing listing : listings) {
                    out.append('\n');
                    listing.render(out, packageOf(holder), true);
                }
            }
            case IrTarget.TopLevel t -> {
                renderPackage(out, listings);
                for (ClassListing listing : listings) {
                    listing.render(out, packageOf(holder), false);
                }
            }
            case IrTarget.TypeDef typeDef -> {
                ClassListing found = null;
                for (ClassListing listing : listings) {
                    if (simpleName(listing.name).equals(typeDef.name())) {
                        found = listing;
                    }
                }
                if (found == null) {
                    throw new IllegalArgumentException(
                            "No generated JVM class named " + typeDef.name());
                }
                found.render(out, packageOf(holder), true);
            }
            default ->
                    throw new IllegalArgumentException(
                            "jvm blocks target 'module', 'top-level', or 'class=<JVM simple name>', not "
                                    + target.format());
        }
        return SCRIPT_NUMBER.matcher(out.toString().stripTrailing()).replaceAll("script_N");
    }

    /** The package line, then the nest its holder hosts, if the module has more than one class. */
    private void renderPackage(StringBuilder out, List<ClassListing> listings) {
        out.append("package ").append(packageOf(holder).replace('/', '.')).append('\n');
        ClassListing host = listings.isEmpty() ? null : listings.get(0);
        if (host != null && !host.nestMembers.isEmpty()) {
            out.append("nest ").append(simpleName(host.name)).append(':');
            for (String member : host.nestMembers) {
                out.append(' ').append(simpleName(member));
            }
            out.append('\n');
        }
    }

    private static String packageOf(String internalName) {
        int slash = internalName.lastIndexOf('/');
        return slash < 0 ? "" : internalName.substring(0, slash);
    }

    private static String simpleName(String internalName) {
        return internalName.substring(internalName.lastIndexOf('/') + 1);
    }

    /** Writes {@code internalName} as a listing would: simple when unambiguous in context. */
    private static String typeName(String internalName, String pkg) {
        String owner = packageOf(internalName);
        if (owner.equals(pkg)
                || owner.equals("java/lang")
                || internalName.startsWith(RUNTIME_PACKAGE)
                || internalName.startsWith(COMMON_PACKAGE)) {
            return simpleName(internalName);
        }
        return internalName.replace('/', '.');
    }

    private static String typeName(ClassDesc desc, String pkg) {
        if (desc.isArray()) {
            int dims = 0;
            ClassDesc elem = desc;
            while (elem.isArray()) {
                dims++;
                elem = elem.componentType();
            }
            return typeName(elem, pkg) + "[]".repeat(dims);
        }
        if (desc.isPrimitive()) {
            return desc.displayName();
        }
        String d = desc.descriptorString();
        return typeName(d.substring(1, d.length() - 1), pkg);
    }

    private static boolean isRuntimeMarker(String internalName) {
        return internalName.equals(RUNTIME_PACKAGE + "BabbleCompiledObject")
                || internalName.equals(RUNTIME_PACKAGE + "BabbleEnumConstant");
    }

    private static void appendAccess(StringBuilder sb, int access) {
        if ((access & ClassFile.ACC_PUBLIC) != 0) {
            sb.append("public ");
        } else if ((access & ClassFile.ACC_PROTECTED) != 0) {
            sb.append("protected ");
        } else if ((access & ClassFile.ACC_PRIVATE) != 0) {
            sb.append("private ");
        }
    }

    /** One generated class: its header, fields, and methods in class-file order. */
    private static final class ClassListing {
        private final String name;
        private final int access;
        private final String superName;
        private final List<String> interfaces;
        private final List<String> nestMembers;
        private final List<FieldModel> fields;
        private final List<MethodModel> methods;

        private ClassListing(ClassModel cm) {
            this.name = cm.thisClass().asInternalName();
            this.access = cm.flags().flagsMask();
            this.superName = cm.superclass().map(ClassEntry::asInternalName).orElse(null);
            List<String> ifaces = new ArrayList<>();
            for (ClassEntry iface : cm.interfaces()) {
                ifaces.add(iface.asInternalName());
            }
            this.interfaces = ifaces;
            List<String> members = new ArrayList<>();
            cm.findAttribute(Attributes.nestMembers())
                    .ifPresent(nm -> {
                        for (ClassEntry m : nm.nestMembers()) {
                            members.add(m.asInternalName());
                        }
                    });
            this.nestMembers = members;
            this.fields = cm.fields();
            this.methods = cm.methods();
        }

        static ClassListing read(byte[] bytes) {
            return new ClassListing(PARSER.parse(bytes));
        }

        /** Writes the class header line, then its members when {@code members} is set. */
        void render(StringBuilder out, String pkg, boolean members) {
            boolean isInterface = (access & ClassFile.ACC_INTERFACE) != 0;
            boolean isEnum = (access & ClassFile.ACC_ENUM) != 0;
            StringBuilder header = new StringBuilder();
            appendAccess(header, access);
            if (!isInterface && !isEnum && (access & ClassFile.ACC_FINAL) != 0) {
                header.append("final ");
            }
            if (!isInterface && (access & ClassFile.ACC_ABSTRACT) != 0) {
                header.append("abstract ");
            }
            header.append(isInterface ? "interface " : isEnum ? "enum " : "class ");
            header.append(simpleName(name));
            if (superName != null
                    && !superName.equals("java/lang/Object")
                    && !(isEnum && superName.equals("java/lang/Enum"))) {
                header.append(" extends ").append(typeName(superName, pkg));
            }
            List<String> shown = new ArrayList<>();
            for (String iface : interfaces) {
                if (!isRuntimeMarker(iface)) {
                    shown.add(typeName(iface, pkg));
                }
            }
            if (!shown.isEmpty()) {
                header.append(isInterface ? " extends " : " implements ")
                        .append(String.join(", ", shown));
            }
            out.append(header).append('\n');
            if (!members) {
                return;
            }
            for (FieldModel field : fields) {
                String fieldName = field.fieldName().stringValue();
                if (fieldName.startsWith(HOOK_PREFIX)) {
                    continue;
                }
                int fieldAccess = field.flags().flagsMask();
                StringBuilder line = new StringBuilder("  ");
                appendAccess(line, fieldAccess);
                appendFlag(line, fieldAccess, ClassFile.ACC_STATIC, "static ");
                appendFlag(line, fieldAccess, ClassFile.ACC_FINAL, "final ");
                appendFlag(line, fieldAccess, ClassFile.ACC_VOLATILE, "volatile ");
                appendFlag(line, fieldAccess, ClassFile.ACC_SYNTHETIC, "synthetic ");
                line.append(typeName(field.fieldTypeSymbol(), pkg)).append(' ').append(fieldName);
                out.append(line).append('\n');
            }
            for (MethodModel method : methods) {
                int methodAccess = method.flags().flagsMask();
                String methodName = method.methodName().stringValue();
                if (methodName.startsWith(HOOK_PREFIX)) {
                    continue;
                }
                if (methodName.equals("<clinit>")) {
                    out.append("  static {}\n");
                    continue;
                }
                StringBuilder line = new StringBuilder("  ");
                appendAccess(line, methodAccess);
                boolean isAbstract = (methodAccess & ClassFile.ACC_ABSTRACT) != 0;
                boolean isStatic = (methodAccess & ClassFile.ACC_STATIC) != 0;
                if (isAbstract) {
                    line.append("abstract ");
                } else if (isInterface && !isStatic) {
                    line.append("default ");
                }
                appendFlag(line, methodAccess, ClassFile.ACC_STATIC, "static ");
                appendFlag(line, methodAccess, ClassFile.ACC_FINAL, "final ");
                appendFlag(line, methodAccess, ClassFile.ACC_BRIDGE, "bridge ");
                appendFlag(line, methodAccess, ClassFile.ACC_SYNTHETIC, "synthetic ");
                MethodTypeDesc type = method.methodTypeSymbol();
                if (methodName.equals("<init>")) {
                    line.append(simpleName(name));
                } else {
                    line.append(typeName(type.returnType(), pkg)).append(' ').append(methodName);
                }
                line.append('(');
                List<ClassDesc> params = type.parameterList();
                for (int i = 0; i < params.size(); i++) {
                    if (i > 0) {
                        line.append(", ");
                    }
                    line.append(typeName(params.get(i), pkg));
                }
                line.append(')');
                out.append(line).append('\n');
            }
        }

        private static void appendFlag(StringBuilder sb, int access, int flag, String text) {
            if ((access & flag) != 0) {
                sb.append(text);
            }
        }
    }
}
