package org.babblelang.backend.jvm;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.attribute.LocalVariableInfo;
import java.lang.classfile.attribute.LocalVariableTableAttribute;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LineNumber;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * JVM bytecode tracing and verification backed directly by JDK 25 {@link ClassFile} ({@code
 * BIP018}).
 *
 * <p>Requires no optional third-party verifier jar: {@link #verify(byte[], ClassLoader)} runs the
 * JDK's JVMS §4.10 verifier with {@link ClassHierarchyResolver#ofClassLoading(ClassLoader)} plus a
 * structural {@code LocalVariableTable} range and slot-overlap check.
 */
public final class Debugging {
    private Debugging() {}

    static void trace(byte[] bytes) {
        ClassModel cm = ClassFile.of().parse(bytes);
        StringBuilder out = new StringBuilder();
        out.append("class ")
                .append(cm.thisClass().asInternalName())
                .append(" (major=")
                .append(cm.majorVersion())
                .append(")\n");
        for (FieldModel f : cm.fields()) {
            out.append("  field ")
                    .append(f.fieldName().stringValue())
                    .append(' ')
                    .append(f.fieldType().stringValue())
                    .append('\n');
        }
        for (MethodModel m : cm.methods()) {
            out.append("  method ")
                    .append(m.methodName().stringValue())
                    .append(m.methodType().stringValue())
                    .append('\n');
            m.code().ifPresent(code -> formatCode(out, code));
        }
        System.err.print(out);
    }

    private static void formatCode(StringBuilder out, CodeModel code) {
        Map<Label, String> labelNames = new HashMap<>();
        int nextLabel = 0;
        for (CodeElement elem : code.elementList()) {
            if (elem instanceof LabelTarget lt) {
                labelNames.putIfAbsent(lt.label(), "L" + nextLabel++);
            }
        }
        for (CodeElement elem : code.elementList()) {
            if (elem instanceof LabelTarget lt) {
                out.append("    ").append(labelNames.get(lt.label())).append(":\n");
            } else if (elem instanceof LineNumber ln) {
                out.append("    ; line ").append(ln.line()).append('\n');
            } else {
                out.append("      ").append(elem).append('\n');
            }
        }
    }

    public static void verify(byte[] bytes, ClassLoader loader) {
        ClassFile cf =
                ClassFile.of(
                        ClassFile.ClassHierarchyResolverOption.of(
                                ClassHierarchyResolver.ofClassLoading(loader)));
        List<VerifyError> errors = cf.verify(bytes);
        List<String> problems = new ArrayList<>();
        for (VerifyError err : errors) {
            problems.add(err.getMessage() != null ? err.getMessage() : err.toString());
        }
        verifyLocalVariableTables(cf.parse(bytes), problems);
        if (!problems.isEmpty()) {
            throw new AssertionError(String.join("\n", problems));
        }
    }

    /**
     * Checks that every {@code LocalVariableTable} entry has valid slot bounds and that no two
     * entries occupy the same physical JVM slot over overlapping bytecode ranges.
     */
    private static void verifyLocalVariableTables(ClassModel cm, List<String> problems) {
        for (MethodModel m : cm.methods()) {
            CodeModel code = m.code().orElse(null);
            if (!(code instanceof CodeAttribute ca)) {
                continue;
            }
            LocalVariableTableAttribute lvt =
                    ca.findAttribute(Attributes.localVariableTable()).orElse(null);
            if (lvt == null) {
                continue;
            }
            int maxLocals = ca.maxLocals();
            List<LocalVariableInfo> entries = lvt.localVariables();
            for (int i = 0; i < entries.size(); i++) {
                LocalVariableInfo a = entries.get(i);
                int aWidth = slotWidth(a.type().stringValue());
                if (a.slot() < 0 || a.slot() + aWidth > maxLocals) {
                    problems.add(
                            "Invalid LVT slot "
                                    + a.slot()
                                    + " (maxLocals="
                                    + maxLocals
                                    + ") for "
                                    + a.name().stringValue()
                                    + " in "
                                    + m.methodName().stringValue());
                }
                int aStart = a.startPc();
                int aEnd = aStart + a.length();
                if (a.length() <= 0) {
                    continue;
                }
                for (int j = i + 1; j < entries.size(); j++) {
                    LocalVariableInfo b = entries.get(j);
                    if (b.length() <= 0) {
                        continue;
                    }
                    int bWidth = slotWidth(b.type().stringValue());
                    boolean slotOverlap =
                            a.slot() < b.slot() + bWidth && b.slot() < a.slot() + aWidth;
                    int bStart = b.startPc();
                    int bEnd = bStart + b.length();
                    boolean pcOverlap = aStart < bEnd && bStart < aEnd;
                    if (slotOverlap && pcOverlap) {
                        problems.add(
                                "Overlapping LVT slot "
                                        + a.slot()
                                        + " between "
                                        + a.name().stringValue()
                                        + " ["
                                        + aStart
                                        + ","
                                        + aEnd
                                        + ") and "
                                        + b.name().stringValue()
                                        + " ["
                                        + bStart
                                        + ","
                                        + bEnd
                                        + ") in "
                                        + m.methodName().stringValue());
                    }
                }
            }
        }
    }

    private static int slotWidth(String descriptor) {
        return ("J".equals(descriptor) || "D".equals(descriptor)) ? 2 : 1;
    }
}
