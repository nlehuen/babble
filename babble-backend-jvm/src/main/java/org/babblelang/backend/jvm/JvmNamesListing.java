package org.babblelang.backend.jvm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.babblelang.ir.IrDumpable;
import org.babblelang.ir.IrTarget;
import org.babblelang.ir.IrTier;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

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

    private static String typeName(Type type, String pkg) {
        return switch (type.getSort()) {
            case Type.ARRAY ->
                    typeName(type.getElementType(), pkg) + "[]".repeat(type.getDimensions());
            case Type.OBJECT -> typeName(type.getInternalName(), pkg);
            default -> type.getClassName();
        };
    }

    private static boolean isRuntimeMarker(String internalName) {
        return internalName.equals(RUNTIME_PACKAGE + "BabbleCompiledObject")
                || internalName.equals(RUNTIME_PACKAGE + "BabbleEnumConstant");
    }

    private static void appendAccess(StringBuilder sb, int access) {
        if ((access & Opcodes.ACC_PUBLIC) != 0) {
            sb.append("public ");
        } else if ((access & Opcodes.ACC_PROTECTED) != 0) {
            sb.append("protected ");
        } else if ((access & Opcodes.ACC_PRIVATE) != 0) {
            sb.append("private ");
        }
    }

    /** One generated class: its header, fields, and methods in class-file order. */
    private static final class ClassListing extends ClassVisitor {
        private String name;
        private int access;
        private String superName;
        private final List<String> interfaces = new ArrayList<>();
        private final List<String> nestMembers = new ArrayList<>();
        private final List<String[]> fields = new ArrayList<>();
        private final List<Object[]> methods = new ArrayList<>();

        private ClassListing() {
            super(Opcodes.ASM9);
        }

        static ClassListing read(byte[] bytes) {
            ClassListing listing = new ClassListing();
            new ClassReader(bytes)
                    .accept(
                            listing,
                            ClassReader.SKIP_CODE
                                    | ClassReader.SKIP_DEBUG
                                    | ClassReader.SKIP_FRAMES);
            return listing;
        }

        @Override
        public void visit(
                int version,
                int access,
                String name,
                String signature,
                String superName,
                String[] interfaces) {
            this.name = name;
            this.access = access;
            this.superName = superName;
            if (interfaces != null) {
                this.interfaces.addAll(List.of(interfaces));
            }
        }

        @Override
        public void visitNestMember(String nestMember) {
            nestMembers.add(nestMember);
        }

        @Override
        public FieldVisitor visitField(
                int access, String name, String descriptor, String signature, Object value) {
            fields.add(new String[] {Integer.toString(access), name, descriptor});
            return null;
        }

        @Override
        public MethodVisitor visitMethod(
                int access, String name, String descriptor, String signature, String[] exceptions) {
            methods.add(new Object[] {access, name, descriptor});
            return null;
        }

        /** Writes the class header line, then its members when {@code members} is set. */
        void render(StringBuilder out, String pkg, boolean members) {
            boolean isInterface = (access & Opcodes.ACC_INTERFACE) != 0;
            boolean isEnum = (access & Opcodes.ACC_ENUM) != 0;
            StringBuilder header = new StringBuilder();
            appendAccess(header, access);
            if (!isInterface && !isEnum && (access & Opcodes.ACC_FINAL) != 0) {
                header.append("final ");
            }
            if (!isInterface && (access & Opcodes.ACC_ABSTRACT) != 0) {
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
            for (String[] field : fields) {
                if (field[1].startsWith(HOOK_PREFIX)) {
                    continue;
                }
                int fieldAccess = Integer.parseInt(field[0]);
                StringBuilder line = new StringBuilder("  ");
                appendAccess(line, fieldAccess);
                appendFlag(line, fieldAccess, Opcodes.ACC_STATIC, "static ");
                appendFlag(line, fieldAccess, Opcodes.ACC_FINAL, "final ");
                appendFlag(line, fieldAccess, Opcodes.ACC_VOLATILE, "volatile ");
                appendFlag(line, fieldAccess, Opcodes.ACC_SYNTHETIC, "synthetic ");
                line.append(typeName(Type.getType(field[2]), pkg)).append(' ').append(field[1]);
                out.append(line).append('\n');
            }
            for (Object[] method : methods) {
                int methodAccess = (Integer) method[0];
                String methodName = (String) method[1];
                if (methodName.startsWith(HOOK_PREFIX)) {
                    continue;
                }
                if (methodName.equals("<clinit>")) {
                    out.append("  static {}\n");
                    continue;
                }
                StringBuilder line = new StringBuilder("  ");
                appendAccess(line, methodAccess);
                boolean isAbstract = (methodAccess & Opcodes.ACC_ABSTRACT) != 0;
                boolean isStatic = (methodAccess & Opcodes.ACC_STATIC) != 0;
                if (isAbstract) {
                    line.append("abstract ");
                } else if (isInterface && !isStatic) {
                    line.append("default ");
                }
                appendFlag(line, methodAccess, Opcodes.ACC_STATIC, "static ");
                appendFlag(line, methodAccess, Opcodes.ACC_FINAL, "final ");
                appendFlag(line, methodAccess, Opcodes.ACC_BRIDGE, "bridge ");
                appendFlag(line, methodAccess, Opcodes.ACC_SYNTHETIC, "synthetic ");
                Type type = Type.getMethodType((String) method[2]);
                if (methodName.equals("<init>")) {
                    line.append(simpleName(name));
                } else {
                    line.append(typeName(type.getReturnType(), pkg)).append(' ').append(methodName);
                }
                line.append('(');
                Type[] params = type.getArgumentTypes();
                for (int i = 0; i < params.length; i++) {
                    if (i > 0) {
                        line.append(", ");
                    }
                    line.append(typeName(params[i], pkg));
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
