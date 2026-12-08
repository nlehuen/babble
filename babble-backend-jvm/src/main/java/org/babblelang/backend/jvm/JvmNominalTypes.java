package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.objectweb.asm.Opcodes.CHECKCAST;

import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;

/**
 * Resolves {@link NominalRefTypes} descriptor tokens against compiled JVM class and interface names
 * for {@code $spec}, {@code $new}, {@code bm$} bridges, and class fields ({@code BIP061-I3}, {@code
 * BIP061-D7}).
 */
final class JvmNominalTypes {
    private static final String FN_SPEC_PREFIX = "(L" + COMPILED_FUNCTION + ";Ljava/lang/Object;";
    private static final String FAST_FACTORY_PREFIX = "(L" + BABBLE_CLASS + ";";
    private static final String PLAIN_PREFIX = "(";

    private final Map<String, String> allClassJvmNames;
    private final Map<String, String> allInterfaceJvmNames;

    JvmNominalTypes(
            Map<String, String> allClassJvmNames, Map<String, String> allInterfaceJvmNames) {
        this.allClassJvmNames = allClassJvmNames != null ? allClassJvmNames : Map.of();
        this.allInterfaceJvmNames = allInterfaceJvmNames != null ? allInterfaceJvmNames : Map.of();
    }

    String resolveDescriptor(String raw) {
        if (raw == null || raw.isEmpty()) {
            return NominalRefTypes.OBJECT_DESC;
        }
        if (raw.startsWith(NominalRefTypes.CLASS_PREFIX) && raw.endsWith(";")) {
            String typeId = raw.substring(NominalRefTypes.CLASS_PREFIX.length(), raw.length() - 1);
            String jvm = allClassJvmNames.get(typeId);
            return jvm != null ? "L" + jvm + ";" : NominalRefTypes.OBJECT_DESC;
        }
        if (raw.startsWith(NominalRefTypes.INTERFACE_PREFIX) && raw.endsWith(";")) {
            String typeId =
                    raw.substring(NominalRefTypes.INTERFACE_PREFIX.length(), raw.length() - 1);
            String jvm = allInterfaceJvmNames.get(typeId);
            return jvm != null ? "L" + jvm + ";" : NominalRefTypes.OBJECT_DESC;
        }
        if (raw.startsWith("[")) {
            int dims = 0;
            while (dims < raw.length() && raw.charAt(dims) == '[') {
                dims++;
            }
            if (dims == 0 || dims >= raw.length()) {
                return NominalRefTypes.OBJECT_DESC;
            }
            String elem = raw.substring(dims);
            if (elem.length() == 1 && "BSIJFDZC".indexOf(elem.charAt(0)) >= 0) {
                return raw;
            }
            String resolvedElem = resolveDescriptor(elem);
            if ((elem.startsWith(NominalRefTypes.CLASS_PREFIX)
                            || elem.startsWith(NominalRefTypes.INTERFACE_PREFIX))
                    && NominalRefTypes.OBJECT_DESC.equals(resolvedElem)) {
                return dims == 1 ? "[Ljava/lang/Object;" : NominalRefTypes.OBJECT_DESC;
            }
            return "[".repeat(dims) + resolvedElem;
        }
        return raw;
    }

    String resolveParamOrReturnDesc(PrimitiveKind kind, String rawDesc) {
        if (kind != null && kind.isPrimitive()) {
            return jvmDescriptor(kind);
        }
        return resolveDescriptor(rawDesc);
    }

    String[] resolvedParamDescs(HirFunction fn) {
        List<HirParam> params = fn.params();
        String[] out = new String[params.size()];
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            out[i] = resolveParamOrReturnDesc(p.kind(), p.nominalDescriptor());
        }
        return out;
    }

    String[] resolvedParamDescs(LoweringTargets.FunctionSignature sig) {
        PrimitiveKind[] kinds = sig.parameterKinds();
        String[] out = new String[kinds.length];
        for (int i = 0; i < kinds.length; i++) {
            out[i] = resolveParamOrReturnDesc(kinds[i], sig.parameterJvmDescriptor(i));
        }
        return out;
    }

    String[] resolvedParamDescs(HirExpr.DirectNew r) {
        PrimitiveKind[] kinds = r.paramKinds();
        String[] out = new String[kinds.length];
        for (int i = 0; i < kinds.length; i++) {
            out[i] = resolveParamOrReturnDesc(kinds[i], r.paramNominalDescriptor(i));
        }
        return out;
    }

    String[] resolvedParamDescs(List<HirParam> params) {
        String[] out = new String[params.size()];
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            out[i] = resolveParamOrReturnDesc(p.kind(), p.nominalDescriptor());
        }
        return out;
    }

    String resolvedReturnDesc(HirFunction fn) {
        return resolveParamOrReturnDesc(fn.returnKind(), fn.returnNominalDescriptor());
    }

    String resolvedReturnDesc(LoweringTargets.FunctionSignature sig) {
        return resolveParamOrReturnDesc(sig.returnKind(), sig.returnJvmDescriptor());
    }

    String functionSpecDescriptor(HirFunction fn, boolean captureFreeStatic) {
        StringBuilder sb = new StringBuilder(captureFreeStatic ? PLAIN_PREFIX : FN_SPEC_PREFIX);
        for (HirParam param : fn.params()) {
            sb.append(resolveParamOrReturnDesc(param.kind(), param.nominalDescriptor()));
        }
        appendOptionalMask(sb, fn.optionalMaskKind());
        sb.append(')').append(resolvedReturnDesc(fn));
        return sb.toString();
    }

    String functionSpecDescriptor(
            LoweringTargets.FunctionSignature sig, boolean captureFreeStatic) {
        StringBuilder sb = new StringBuilder(captureFreeStatic ? PLAIN_PREFIX : FN_SPEC_PREFIX);
        PrimitiveKind[] kinds = sig.parameterKinds();
        for (int i = 0; i < kinds.length; i++) {
            sb.append(resolveParamOrReturnDesc(kinds[i], sig.parameterJvmDescriptor(i)));
        }
        if (sig.hasOptionalMask()) {
            sb.append(sig.isLongOptionalMask() ? 'J' : 'I');
        }
        sb.append(')').append(resolvedReturnDesc(sig));
        return sb.toString();
    }

    String methodSpecDescriptor(HirFunction fn) {
        StringBuilder sb = new StringBuilder(PLAIN_PREFIX);
        for (HirParam param : fn.params()) {
            sb.append(resolveParamOrReturnDesc(param.kind(), param.nominalDescriptor()));
        }
        appendOptionalMask(sb, fn.optionalMaskKind());
        sb.append(')').append(resolvedReturnDesc(fn));
        return sb.toString();
    }

    String methodSpecDescriptor(LoweringTargets.FunctionSignature sig) {
        return bridgeDescriptor(sig);
    }

    private static void appendOptionalMask(
            StringBuilder sb, HirFunction.OptionalMaskKind maskKind) {
        if (maskKind == HirFunction.OptionalMaskKind.INT) {
            sb.append('I');
        } else if (maskKind == HirFunction.OptionalMaskKind.LONG) {
            sb.append('J');
        }
    }

    String fastRecordFactoryDescriptor(
            String jvmClassName,
            List<HirParam> params,
            boolean hasOptionalMask,
            boolean singletonBabbleClass) {
        StringBuilder sb =
                new StringBuilder(singletonBabbleClass ? PLAIN_PREFIX : FAST_FACTORY_PREFIX);
        for (HirParam p : params) {
            sb.append(resolveParamOrReturnDesc(p.kind(), p.nominalDescriptor()));
        }
        if (hasOptionalMask) {
            sb.append('I');
        }
        return sb.append(")L").append(jvmClassName).append(';').toString();
    }

    String fastRecordFactoryDescriptor(
            String jvmClassName,
            PrimitiveKind[] paramKinds,
            String[] rawParamDescs,
            boolean hasOptionalMask,
            boolean singletonBabbleClass) {
        StringBuilder sb =
                new StringBuilder(singletonBabbleClass ? PLAIN_PREFIX : FAST_FACTORY_PREFIX);
        for (int i = 0; i < paramKinds.length; i++) {
            String raw =
                    rawParamDescs != null && i < rawParamDescs.length ? rawParamDescs[i] : null;
            sb.append(resolveParamOrReturnDesc(paramKinds[i], raw));
        }
        if (hasOptionalMask) {
            sb.append('I');
        }
        return sb.append(")L").append(jvmClassName).append(';').toString();
    }

    String directJvmInitDescriptor(
            PrimitiveKind[] paramKinds, String[] rawParamDescs, boolean singletonBabbleClass) {
        StringBuilder sb =
                new StringBuilder(singletonBabbleClass ? PLAIN_PREFIX : FAST_FACTORY_PREFIX);
        for (int i = 0; i < paramKinds.length; i++) {
            String raw =
                    rawParamDescs != null && i < rawParamDescs.length ? rawParamDescs[i] : null;
            sb.append(resolveParamOrReturnDesc(paramKinds[i], raw));
        }
        return sb.append(")V").toString();
    }

    String bridgeDescriptor(LoweringTargets.FunctionSignature sig) {
        StringBuilder sb = new StringBuilder(PLAIN_PREFIX);
        PrimitiveKind[] kinds = sig.parameterKinds();
        for (int i = 0; i < kinds.length; i++) {
            sb.append(resolveParamOrReturnDesc(kinds[i], sig.parameterJvmDescriptor(i)));
        }
        if (sig.hasOptionalMask()) {
            sb.append(sig.isLongOptionalMask() ? 'J' : 'I');
        }
        sb.append(')').append(resolvedReturnDesc(sig));
        return sb.toString();
    }

    static String internalNameOfDescriptor(String desc) {
        if (desc == null || desc.isEmpty() || NominalRefTypes.OBJECT_DESC.equals(desc)) {
            return null;
        }
        if (desc.startsWith("[")) {
            return desc;
        }
        if (desc.startsWith("L") && desc.endsWith(";")) {
            return desc.substring(1, desc.length() - 1);
        }
        return null;
    }

    static boolean isNominalRefDescriptor(String desc) {
        return internalNameOfDescriptor(desc) != null;
    }

    static void emitCastFromObjectIfNominal(MethodVisitor mv, String resolvedDesc) {
        String internal = internalNameOfDescriptor(resolvedDesc);
        if (internal != null) {
            mv.visitTypeInsn(CHECKCAST, internal);
        }
    }

    static void emitAdaptKindAndRef(
            MethodVisitor mv,
            PrimitiveKind fromKind,
            String fromResolvedDesc,
            PrimitiveKind toKind,
            String toResolvedDesc,
            ClassWriter writer) {
        emitAdaptKind(mv, fromKind, toKind);
        if (toKind != PrimitiveKind.NONE) {
            return;
        }
        String targetInternal = internalNameOfDescriptor(toResolvedDesc);
        if (targetInternal == null) {
            return;
        }
        if (!fromKind.isPrimitive()) {
            String srcInternal = internalNameOfDescriptor(fromResolvedDesc);
            if (srcInternal != null) {
                if (targetInternal.equals(srcInternal)) {
                    return;
                }
                if (writer instanceof ScriptClassWriter scw
                        && scw.isJvmAssignable(targetInternal, srcInternal)) {
                    return;
                }
            }
        }
        mv.visitTypeInsn(CHECKCAST, targetInternal);
    }

    void emitAdaptBridgeArgAndRef(
            MethodVisitor m,
            LoweringTargets.FunctionSignature sig,
            int[] paramSlots,
            int index,
            PrimitiveKind toKind,
            String toRawDesc,
            int widenRank,
            ClassWriter writer) {
        emitAdaptBridgeArg(m, sig, paramSlots, index, toKind, widenRank);
        if (toKind == PrimitiveKind.NONE) {
            String fromDesc =
                    sig.parameterKinds()[index] == PrimitiveKind.NONE && widenRank < 0
                            ? resolveParamOrReturnDesc(
                                    PrimitiveKind.NONE, sig.parameterJvmDescriptor(index))
                            : NominalRefTypes.OBJECT_DESC;
            String toDesc = resolveParamOrReturnDesc(toKind, toRawDesc);
            emitAdaptKindAndRef(
                    m, PrimitiveKind.NONE, fromDesc, PrimitiveKind.NONE, toDesc, writer);
        }
    }
}
