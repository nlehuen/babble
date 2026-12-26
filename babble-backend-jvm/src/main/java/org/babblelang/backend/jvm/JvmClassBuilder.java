package org.babblelang.backend.jvm;

import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.EnclosingMethodAttribute;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.classfile.attribute.InnerClassesAttribute;
import java.lang.classfile.attribute.NestHostAttribute;
import java.lang.classfile.attribute.NestMembersAttribute;
import java.lang.classfile.attribute.PermittedSubclassesAttribute;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.attribute.SignatureAttribute;
import java.lang.classfile.attribute.SourceDebugExtensionAttribute;
import java.lang.classfile.attribute.SourceFileAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Accumulates class metadata, fields, and method bodies for one generated Babble JVM class or
 * interface, then lowers it in a single pass through JDK 25 {@link ClassFile#build} ({@code
 * BIP018}).
 *
 * <p>Allows {@link HirEmitter}, {@link ClassGen}, {@link InterfaceGen}, {@link EnumClassGen}, and
 * {@link ConstantPool} to interleave member emission across multiple open types before finalizing
 * each class into {@code byte[]}.
 */
final class JvmClassBuilder {
    private static final ClassDesc CD_BABBLE_TYPE_ID =
            ClassDesc.ofInternalName("org/babblelang/runtime/jvm/BabbleTypeId");
    private static final ClassDesc CD_BABBLE_GENERATED =
            ClassDesc.ofInternalName("org/babblelang/runtime/jvm/BabbleGenerated");

    private record FieldSpec(int access, String name, ClassDesc descriptor) {}

    private record MethodSpec(
            int access, String name, MethodTypeDesc descriptor, JvmCodeWriter code) {}

    private final JvmClassHierarchy hierarchy;
    private int version = ClassFile.JAVA_25_VERSION;
    private int flags;
    private String internalName;
    private String signature;
    private ClassDesc superClass;
    private List<ClassDesc> interfaces = List.of();
    private String sourceFile;
    private String smap;
    private ClassDesc nestHost;
    private final List<ClassDesc> nestMembers = new ArrayList<>();
    private ClassDesc outerClass;
    private final List<InnerClassInfo> innerClasses = new ArrayList<>();
    private List<ClassDesc> permittedSubclasses = List.of();
    private String babbleTypeId;
    private final List<FieldSpec> fields = new ArrayList<>();
    private final List<MethodSpec> methods = new ArrayList<>();

    JvmClassBuilder(JvmClassHierarchy hierarchy) {
        this.hierarchy = hierarchy;
    }

    JvmClassHierarchy hierarchy() {
        return hierarchy;
    }

    String internalName() {
        return internalName;
    }

    void header(
            int version,
            int flags,
            String internalName,
            String superName,
            String[] interfaceNames) {
        this.version = version;
        this.flags = flags;
        this.internalName = internalName;
        this.superClass = superName != null ? hierarchy.classDesc(superName) : null;
        if (interfaceNames != null && interfaceNames.length > 0) {
            List<ClassDesc> ifaces = new ArrayList<>(interfaceNames.length);
            for (String iface : interfaceNames) {
                ifaces.add(hierarchy.classDesc(iface));
            }
            this.interfaces = ifaces;
        } else {
            this.interfaces = List.of();
        }
    }

    void signature(String signature) {
        this.signature = signature;
    }

    void source(String sourceFile, String smap) {
        this.sourceFile = sourceFile;
        this.smap = smap;
    }

    void nestHost(String hostInternalName) {
        this.nestHost = hierarchy.classDesc(hostInternalName);
    }

    void nestMember(String memberInternalName) {
        this.nestMembers.add(hierarchy.classDesc(memberInternalName));
    }

    void outerClass(String ownerInternalName) {
        this.outerClass = hierarchy.classDesc(ownerInternalName);
    }

    void innerClass(String innerInternal, String outerInternal, String innerSimple, int access) {
        this.innerClasses.add(
                InnerClassInfo.of(
                        hierarchy.classDesc(innerInternal),
                        outerInternal != null
                                ? Optional.of(hierarchy.classDesc(outerInternal))
                                : Optional.empty(),
                        Optional.ofNullable(innerSimple),
                        access));
    }

    void permittedSubclasses(List<String> subtypeInternalNames) {
        if (subtypeInternalNames == null || subtypeInternalNames.isEmpty()) {
            this.permittedSubclasses = List.of();
            return;
        }
        List<ClassDesc> descs = new ArrayList<>(subtypeInternalNames.size());
        for (String s : subtypeInternalNames) {
            descs.add(hierarchy.classDesc(s));
        }
        this.permittedSubclasses = List.copyOf(descs);
    }

    void babbleTypeId(String typeId) {
        this.babbleTypeId = typeId;
    }

    void addField(int access, String name, String descriptor) {
        this.fields.add(new FieldSpec(access, name, hierarchy.fieldDesc(descriptor)));
    }

    void addAbstractMethod(int access, String name, String descriptor) {
        this.methods.add(new MethodSpec(access, name, hierarchy.methodDesc(descriptor), null));
    }

    JvmCodeWriter beginMethod(int access, String name, String descriptor) {
        JvmCodeWriter code = new JvmCodeWriter(hierarchy);
        this.methods.add(new MethodSpec(access, name, hierarchy.methodDesc(descriptor), code));
        return code;
    }

    byte[] toByteArray() {
        return hierarchy
                .classFile()
                .build(
                        hierarchy.classDesc(internalName),
                        cb -> {
                            cb.withVersion(version, 0);
                            cb.withFlags(flags);
                            if (superClass != null) {
                                cb.withSuperclass(superClass);
                            }
                            if (!interfaces.isEmpty()) {
                                cb.withInterfaceSymbols(interfaces);
                            }
                            if (signature != null) {
                                cb.with(
                                        SignatureAttribute.of(
                                                cb.constantPool().utf8Entry(signature)));
                            }
                            if (sourceFile != null) {
                                cb.with(SourceFileAttribute.of(sourceFile));
                            }
                            if (smap != null) {
                                cb.with(
                                        SourceDebugExtensionAttribute.of(
                                                smap.getBytes(StandardCharsets.UTF_8)));
                            }
                            if (nestHost != null) {
                                cb.with(NestHostAttribute.of(nestHost));
                            }
                            if (!nestMembers.isEmpty()) {
                                cb.with(NestMembersAttribute.ofSymbols(nestMembers));
                            }
                            if (outerClass != null) {
                                cb.with(
                                        EnclosingMethodAttribute.of(
                                                outerClass, Optional.empty(), Optional.empty()));
                            }
                            if (!innerClasses.isEmpty()) {
                                cb.with(InnerClassesAttribute.of(innerClasses));
                            }
                            if (!permittedSubclasses.isEmpty()) {
                                cb.with(
                                        PermittedSubclassesAttribute.ofSymbols(
                                                permittedSubclasses));
                            }
                            if (babbleTypeId != null) {
                                cb.with(
                                        RuntimeVisibleAnnotationsAttribute.of(
                                                Annotation.of(
                                                        CD_BABBLE_TYPE_ID,
                                                        AnnotationElement.ofString(
                                                                "value", babbleTypeId))));
                            }
                            for (FieldSpec f : fields) {
                                cb.withField(f.name(), f.descriptor(), f.access());
                            }
                            for (MethodSpec m : methods) {
                                if (m.code() == null) {
                                    cb.withMethod(m.name(), m.descriptor(), m.access(), mb -> {});
                                } else {
                                    JvmCodeWriter code = m.code();
                                    cb.withMethod(
                                            m.name(),
                                            m.descriptor(),
                                            m.access(),
                                            mb -> {
                                                if (code.isMarkedGenerated()) {
                                                    mb.with(
                                                            RuntimeInvisibleAnnotationsAttribute.of(
                                                                    Annotation.of(
                                                                            CD_BABBLE_GENERATED)));
                                                }
                                                mb.withCode(code::replay);
                                            });
                                }
                            }
                        });
    }
}
