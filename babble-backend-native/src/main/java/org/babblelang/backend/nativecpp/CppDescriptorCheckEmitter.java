package org.babblelang.backend.nativecpp;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.common.ClassShape;

/**
 * Emits runtime descriptor checks for {@code is}, {@code match} type patterns, {@code as} casts
 * (with numeric widening), and dynamic {@code any}-boundary checks ({@code BIP050-I2}, {@code
 * BIP050-I3}).
 */
final class CppDescriptorCheckEmitter {
    private final CppFunctionEmitter fe;
    private final CppExprEmitter exprs;

    CppDescriptorCheckEmitter(CppFunctionEmitter fe, CppExprEmitter exprs) {
        this.fe = fe;
        this.exprs = exprs;
    }

    private static boolean isDirectAnyVar(CppVal val) {
        return val.type() instanceof CppType.AnyRef
                && !val.moved()
                && CppExprEmitter.isPlainIdentifier(val.expr());
    }

    private static boolean isNoOpMaterialize(CppVal val) {
        return !val.moved()
                && (CppExprEmitter.isPlainIdentifier(val.expr())
                        || CppExprEmitter.isImmutableLiteralExpr(val.expr()));
    }

    private String bindOrReuseAnyVar(EmitCtx ctx, CppVal val, int line, String prefix) {
        if (isDirectAnyVar(val)) {
            return val.expr();
        }
        String tmp = ctx.nextTemp(prefix);
        ctx.emitLine(
                "const babble::BabbleAny& "
                        + tmp
                        + " = "
                        + exprs.boxToAnyExpr(ctx, val, line)
                        + ";");
        return tmp;
    }

    private String tryEmitSingleIsTargetOnAnyVar(String aVar, LoweringTargets.IsTarget target) {
        if (target == null) return null;
        if (target.arrayDims() > 0) {
            return buildIsTargetArrayBody(aVar, target);
        }
        if (target.jvmInternalName() != null) {
            String coreBody = emitJvmInternalNameCheck(aVar, target.jvmInternalName());
            if (coreBody != null) {
                return "(!" + aVar + ".is_null() && (" + coreBody + "))";
            }
        }
        if (target.kind() == ClassShape.Kind.INTERFACE) {
            IfaceInfo ii = fe.linker.objects.ifaceByTypeId(target.typeId());
            if (ii == null && target.jvmInternalName() != null) {
                ii = fe.linker.objects.ifaceByJvmName(target.jvmInternalName());
            }
            if (ii == null) return null;
            return "(!"
                    + aVar
                    + ".is_null() && babble::bb_implements_iface(&"
                    + aVar
                    + "->hdr, "
                    + ii.ifaceId
                    + "u))";
        }
        ClassInfo ci = fe.linker.objects.classByTypeId(target.typeId());
        if (ci == null && target.jvmInternalName() != null) {
            ci = fe.linker.objects.classByJvmName(target.jvmInternalName());
        }
        if (ci == null) return null;
        return "(!"
                + aVar
                + ".is_null() && "
                + aVar
                + "->hdr.type_id == "
                + ci.runtimeTypeId
                + "u)";
    }

    String emitSingleIsTargetTestExpr(CppVal val, LoweringTargets.IsTarget target) {
        String maybe = tryEmitSingleIsTargetTestExpr(val, target);
        return maybe != null ? maybe : "false";
    }

    String tryEmitSingleIsTargetTestExpr(CppVal val, LoweringTargets.IsTarget target) {
        if (target == null) return null;
        if ((val.type() instanceof CppType.PodRecord || val.type() instanceof CppType.OptPod)
                && target.arrayDims() == 0) {
            CppType.PodRecord pod =
                    val.type() instanceof CppType.PodRecord p
                            ? p
                            : ((CppType.OptPod) val.type()).pod();
            String nonNullTrue =
                    val.type() instanceof CppType.OptPod
                            ? "(!(" + val.expr() + ").is_null())"
                            : "true";
            ClassInfo ci = fe.linker.objects.classByTypeId(pod.babbleTypeId());
            if (target.kind() == ClassShape.Kind.INTERFACE) {
                IfaceInfo ii = fe.linker.objects.ifaceByTypeId(target.typeId());
                if (ii == null && target.jvmInternalName() != null) {
                    ii = fe.linker.objects.ifaceByJvmName(target.jvmInternalName());
                }
                if (ii != null) {
                    return (ci != null && ci.implementedIfaces.contains(ii))
                            ? nonNullTrue
                            : "false";
                }
                return null;
            }
            return pod.babbleTypeId().equals(target.typeId()) ? nonNullTrue : "false";
        }
        if (isDirectAnyVar(val)) {
            return tryEmitSingleIsTargetOnAnyVar(val.expr(), target);
        }
        String body = tryEmitSingleIsTargetOnAnyVar("_ist", target);
        if (body == null) return null;
        String anyExpr = CppExprEmitter.inlineBoxExpr(val);
        return "([&](const babble::BabbleAny& _ist) { return " + body + "; })(" + anyExpr + ")";
    }

    private String buildIsTargetArrayBody(String aTmp, LoweringTargets.IsTarget target) {
        int dims = target.arrayDims();
        if (target.kind() == ClassShape.Kind.INTERFACE) {
            IfaceInfo ii = fe.linker.objects.ifaceByTypeId(target.typeId());
            if (ii == null && target.jvmInternalName() != null) {
                ii = fe.linker.objects.ifaceByJvmName(target.jvmInternalName());
            }
            if (ii != null) {
                return "(!"
                        + aTmp
                        + ".is_null() && babble::bb_matches_ref_array(&"
                        + aTmp
                        + "->hdr, "
                        + dims
                        + "u, babble::RefArrayCheck::kInterface, "
                        + ii.ifaceId
                        + "u))";
            }
        } else {
            ClassInfo ci = fe.linker.objects.classByTypeId(target.typeId());
            if (ci == null && target.jvmInternalName() != null) {
                ci = fe.linker.objects.classByJvmName(target.jvmInternalName());
            }
            if (ci != null) {
                return "(!"
                        + aTmp
                        + ".is_null() && babble::bb_matches_ref_array(&"
                        + aTmp
                        + "->hdr, "
                        + dims
                        + "u, babble::RefArrayCheck::kExactType, "
                        + ci.runtimeTypeId
                        + "u))";
            }
        }
        if (target.jvmInternalName() != null) {
            String jvmArr =
                    "[".repeat(dims) + "L" + target.jvmInternalName().replace('/', '.') + ";";
            return emitJvmArrayDescriptorCheck(aTmp, jvmArr);
        }
        return "(!"
                + aTmp
                + ".is_null() && babble::bb_matches_ref_array(&"
                + aTmp
                + "->hdr, "
                + dims
                + "u, babble::RefArrayCheck::kAny, 0u))";
    }

    String emitDescriptorTestExpr(
            EmitCtx ctx,
            CppVal val,
            String builtin,
            LoweringTargets.IsTarget target,
            List<LoweringTargets.IsTarget> intersectionTargets,
            String descriptor,
            int line,
            boolean allowWidening) {
        if (!isNoOpMaterialize(val)) {
            if (val.type() instanceof CppType.AnyRef) {
                val = new CppVal(bindOrReuseAnyVar(ctx, val, line, "is_seq"), val.type());
            } else {
                val = exprs.materializeForSeq(ctx, val);
            }
        }
        if ("null".equals(builtin) || (descriptor != null && descriptor.startsWith("null|"))) {
            return exprs.emitIsNullExpr(val);
        }
        if ("any".equals(builtin) && (descriptor == null || descriptor.startsWith("any|"))) {
            return "(!(" + exprs.emitIsNullExpr(val) + "))";
        }
        if (intersectionTargets != null && !intersectionTargets.isEmpty()) {
            String aVar = bindOrReuseAnyVar(ctx, val, line, "is_it");
            List<String> parts = new ArrayList<>();
            for (LoweringTargets.IsTarget t : intersectionTargets) {
                String test = tryEmitSingleIsTargetOnAnyVar(aVar, t);
                parts.add(test != null ? test : "false");
            }
            return "(" + String.join(" && ", parts) + ")";
        }
        if (target != null) {
            if ((val.type() instanceof CppType.PodRecord || val.type() instanceof CppType.OptPod)
                    && target.arrayDims() == 0) {
                String podDirect = tryEmitSingleIsTargetTestExpr(val, target);
                if (podDirect != null) {
                    return podDirect;
                }
            }
            String aVar = bindOrReuseAnyVar(ctx, val, line, "is_t");
            val = new CppVal(aVar, CppTypes.ANY);
            String direct = tryEmitSingleIsTargetOnAnyVar(aVar, target);
            if (direct != null) {
                return direct;
            }
        }
        if (descriptor != null && descriptor.startsWith("bounded|")) {
            return emitBoundedCheckExpr(ctx, val, descriptor, line, allowWidening);
        }
        if (descriptor != null && !descriptor.isEmpty()) {
            return emitRuntimeDescriptorCheck(ctx, val, descriptor, line, allowWidening);
        }
        if (builtin != null) {
            return emitRuntimeDescriptorCheck(ctx, val, builtin, line, allowWidening);
        }
        return "true";
    }

    String emitRuntimeDescriptorCheck(
            EmitCtx ctx, CppVal val, String descriptor, int line, boolean allowWidening) {
        int first = descriptor.indexOf('|');
        int last = descriptor.lastIndexOf('|');
        String kind = first < 0 ? descriptor : descriptor.substring(0, first);
        String payload = (first >= 0 && last > first) ? descriptor.substring(last + 1) : "";
        if ("null".equals(kind)) return exprs.emitIsNullExpr(val);
        if ("nullable_any".equals(kind)) return "true";
        if ("any".equals(kind)) return "(!(" + exprs.emitIsNullExpr(val) + "))";
        if ("bounded".equals(kind)) {
            return emitBoundedCheckExpr(ctx, val, descriptor, line, allowWidening);
        }
        if ("union".equals(kind)) {
            String[] parts = payload.split(",", -1);
            List<String> alts = new ArrayList<>(parts.length);
            for (String p : parts) {
                alts.add(
                        "("
                                + emitRuntimeDescriptorCheck(
                                        ctx, val, CppTypes.decodeDesc(p), line, allowWidening)
                                + ")");
            }
            return "(" + String.join(" || ", alts) + ")";
        }
        if ("inter".equals(kind) || "intersection".equals(kind)) {
            String[] parts = payload.split(",", -1);
            List<String> conj = new ArrayList<>(parts.length);
            for (String p : parts) {
                conj.add(
                        "("
                                + emitRuntimeDescriptorCheck(
                                        ctx, val, CppTypes.decodeDesc(p), line, allowWidening)
                                + ")");
            }
            return "(" + String.join(" && ", conj) + ")";
        }
        if (val.type() instanceof CppType.Scalar sc) {
            if (allowWidening && isNumericKind(kind) && sc.kind().isNumeric()) {
                return numericRank(kindLabel(sc.kind())) <= numericRank(kind) ? "true" : "false";
            }
            return kindLabel(sc.kind()).equals(kind) ? "true" : "false";
        }
        if (val.type() instanceof CppType.OptScalar opt) {
            boolean matchesKind =
                    (allowWidening && isNumericKind(kind) && opt.kind().isNumeric())
                            ? numericRank(kindLabel(opt.kind())) <= numericRank(kind)
                            : kindLabel(opt.kind()).equals(kind);
            return matchesKind ? "(!(" + val.expr() + ").is_null())" : "false";
        }
        String aTmp = bindOrReuseAnyVar(ctx, val, line, "rd_a");
        if (allowWidening && isNumericKind(kind)) {
            String maxBox = boxTypeIdForKind(kind);
            return "(!"
                    + aTmp
                    + ".is_null() && "
                    + aTmp
                    + "->hdr.type_id >= babble::TypeIds::kBoxByte && "
                    + aTmp
                    + "->hdr.type_id <= "
                    + maxBox
                    + ")";
        }
        return switch (kind) {
            case "byte", "short", "int", "long", "float", "double", "bool", "char" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == "
                            + boxTypeIdForKind(kind)
                            + ")";
            case "string" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kString)";
            case "exception" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kException && !reinterpret_cast<const babble::BabbleExceptionObj*>(&"
                            + aTmp
                            + "->hdr)->is_java_runtime())";
            case "list" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kList)";
            case "set" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kSet)";
            case "sortedset" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kSet && reinterpret_cast<const babble::BabbleSet*>(&"
                            + aTmp
                            + "->hdr)->is_sorted)";
            case "map" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kMap)";
            case "sortedmap" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kMap && reinterpret_cast<const babble::BabbleMap*>(&"
                            + aTmp
                            + "->hdr)->is_sorted)";
            case "entry" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kEntry)";
            case "tuple" -> emitTupleCheck(ctx, aTmp, first, payload, line);
            case "range" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kRange)";
            case "babble_array" -> emitBabbleArrayPayloadCheck(aTmp, payload);
            case "array" -> emitArrayKindCheck(aTmp, payload);
            case "fn", "overload" ->
                    "(!"
                            + aTmp
                            + ".is_null() && ("
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kClosure || "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kBoundMethod || "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kOverloadSet || "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kClassVal))";
            case "babble", "instance" -> {
                int semi = payload.indexOf(';');
                String btid = semi >= 0 ? payload.substring(0, semi) : payload;
                ClassInfo ci = fe.linker.objects.classByTypeId(btid);
                if (ci != null) {
                    yield "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == "
                            + ci.runtimeTypeId
                            + "u)";
                }
                IfaceInfo ii = fe.linker.objects.ifaceByTypeId(btid);
                if (ii != null) {
                    yield "(!"
                            + aTmp
                            + ".is_null() && babble::bb_implements_iface(&"
                            + aTmp
                            + "->hdr, "
                            + ii.ifaceId
                            + "u))";
                }
                yield "false";
            }
            case "java" -> emitJavaPayloadRuntimeCheck(aTmp, payload);
            default -> "(!" + aTmp + ".is_null())";
        };
    }

    private String emitTupleCheck(EmitCtx ctx, String aTmp, int first, String payload, int line) {
        if (first < 0) {
            return "(!"
                    + aTmp
                    + ".is_null() && "
                    + aTmp
                    + "->hdr.type_id == babble::TypeIds::kTuple)";
        }
        if (payload.isEmpty()) {
            return "(!"
                    + aTmp
                    + ".is_null() && "
                    + aTmp
                    + "->hdr.type_id == babble::TypeIds::kTuple && reinterpret_cast<const babble::BabbleTuple*>(&"
                    + aTmp
                    + "->hdr)->len == 0)";
        }
        String[] parts = payload.split(",", -1);
        String tupOk = ctx.nextTemp("tp_ok");
        ctx.emitLine(
                "bool "
                        + tupOk
                        + " = (!"
                        + aTmp
                        + ".is_null() && "
                        + aTmp
                        + "->hdr.type_id == babble::TypeIds::kTuple && reinterpret_cast<const babble::BabbleTuple*>(&"
                        + aTmp
                        + "->hdr)->len == "
                        + parts.length
                        + ");");
        ctx.emitLine("if (" + tupOk + ") {");
        ctx.indent++;
        for (int i = 0; i < parts.length; i++) {
            ctx.emitLine("if (" + tupOk + ") {");
            ctx.indent++;
            String elemCheck =
                    emitRuntimeDescriptorCheck(
                            ctx,
                            new CppVal(
                                    "reinterpret_cast<const babble::BabbleTuple*>(&"
                                            + aTmp
                                            + "->hdr)->items["
                                            + i
                                            + "]",
                                    CppTypes.ANY),
                            CppTypes.decodeDesc(parts[i]),
                            line,
                            false);
            ctx.emitLine(tupOk + " = (" + elemCheck + ");");
            ctx.indent--;
            ctx.emitLine("}");
        }
        ctx.indent--;
        ctx.emitLine("}");
        return tupOk;
    }

    private String emitBabbleArrayPayloadCheck(String aTmp, String payload) {
        int sep = payload.indexOf(':');
        if (sep <= 0) return "false";
        int dims = Integer.parseInt(payload.substring(0, sep));
        String btid = payload.substring(sep + 1);
        ClassInfo ci = fe.linker.objects.classByTypeId(btid);
        if (ci != null) {
            return "(!"
                    + aTmp
                    + ".is_null() && babble::bb_matches_ref_array(&"
                    + aTmp
                    + "->hdr, "
                    + dims
                    + "u, babble::RefArrayCheck::kExactType, "
                    + ci.runtimeTypeId
                    + "u))";
        }
        IfaceInfo ii = fe.linker.objects.ifaceByTypeId(btid);
        if (ii != null) {
            return "(!"
                    + aTmp
                    + ".is_null() && babble::bb_matches_ref_array(&"
                    + aTmp
                    + "->hdr, "
                    + dims
                    + "u, babble::RefArrayCheck::kInterface, "
                    + ii.ifaceId
                    + "u))";
        }
        return "false";
    }

    private String emitArrayKindCheck(String aTmp, String payload) {
        if (payload == null || payload.isEmpty()) {
            return "(!"
                    + aTmp
                    + ".is_null() && (("
                    + aTmp
                    + "->hdr.type_id >= babble::TypeIds::kArrByte && "
                    + aTmp
                    + "->hdr.type_id <= babble::TypeIds::kArrRef) || "
                    + aTmp
                    + "->hdr.type_id == babble::TypeIds::kArrPod))";
        }
        if (payload.startsWith("[")) {
            return emitJvmArrayDescriptorCheck(aTmp, payload);
        }
        String elemDesc = CppTypes.decodeDesc(payload);
        if (elemDesc.startsWith("[")) {
            return emitJvmArrayDescriptorCheck(aTmp, elemDesc);
        }
        return switch (elemDesc) {
            case "byte" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrByte)";
            case "short" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrShort)";
            case "int" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrInt)";
            case "long" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrLong)";
            case "float" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrFloat)";
            case "double" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrDouble)";
            case "bool" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrBool)";
            case "char" ->
                    "(!"
                            + aTmp
                            + ".is_null() && "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrChar)";
            default ->
                    "(!"
                            + aTmp
                            + ".is_null() && (("
                            + aTmp
                            + "->hdr.type_id >= babble::TypeIds::kArrByte && "
                            + aTmp
                            + "->hdr.type_id <= babble::TypeIds::kArrRef) || "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kArrPod))";
        };
    }

    private String emitJvmArrayDescriptorCheck(String aTmp, String jvmArr) {
        int dims = 0;
        while (dims < jvmArr.length() && jvmArr.charAt(dims) == '[') {
            dims++;
        }
        if (dims == 0) return "false";
        String leaf = jvmArr.substring(dims);
        String ck = "babble::RefArrayCheck::kAny";
        String tid = "0u";
        switch (leaf) {
            case "B" -> {
                ck = "babble::RefArrayCheck::kPrimArray";
                tid = "babble::TypeIds::kArrByte";
            }
            case "S" -> {
                ck = "babble::RefArrayCheck::kPrimArray";
                tid = "babble::TypeIds::kArrShort";
            }
            case "I" -> {
                ck = "babble::RefArrayCheck::kPrimArray";
                tid = "babble::TypeIds::kArrInt";
            }
            case "J" -> {
                ck = "babble::RefArrayCheck::kPrimArray";
                tid = "babble::TypeIds::kArrLong";
            }
            case "F" -> {
                ck = "babble::RefArrayCheck::kPrimArray";
                tid = "babble::TypeIds::kArrFloat";
            }
            case "D" -> {
                ck = "babble::RefArrayCheck::kPrimArray";
                tid = "babble::TypeIds::kArrDouble";
            }
            case "Z" -> {
                ck = "babble::RefArrayCheck::kPrimArray";
                tid = "babble::TypeIds::kArrBool";
            }
            case "C" -> {
                ck = "babble::RefArrayCheck::kPrimArray";
                tid = "babble::TypeIds::kArrChar";
            }
            case "Ljava.lang.Byte;" -> {
                ck = "babble::RefArrayCheck::kBoxedPrim";
                tid = "babble::TypeIds::kBoxByte";
            }
            case "Ljava.lang.Short;" -> {
                ck = "babble::RefArrayCheck::kBoxedPrim";
                tid = "babble::TypeIds::kBoxShort";
            }
            case "Ljava.lang.Integer;" -> {
                ck = "babble::RefArrayCheck::kBoxedPrim";
                tid = "babble::TypeIds::kBoxInt";
            }
            case "Ljava.lang.Long;" -> {
                ck = "babble::RefArrayCheck::kBoxedPrim";
                tid = "babble::TypeIds::kBoxLong";
            }
            case "Ljava.lang.Float;" -> {
                ck = "babble::RefArrayCheck::kBoxedPrim";
                tid = "babble::TypeIds::kBoxFloat";
            }
            case "Ljava.lang.Double;" -> {
                ck = "babble::RefArrayCheck::kBoxedPrim";
                tid = "babble::TypeIds::kBoxDouble";
            }
            case "Ljava.lang.Boolean;" -> {
                ck = "babble::RefArrayCheck::kBoxedPrim";
                tid = "babble::TypeIds::kBoxBool";
            }
            case "Ljava.lang.Character;" -> {
                ck = "babble::RefArrayCheck::kBoxedPrim";
                tid = "babble::TypeIds::kBoxChar";
            }
            case "Ljava.lang.String;", "Ljava.lang.CharSequence;" -> {
                ck = "babble::RefArrayCheck::kString";
            }
            case "Ljava.lang.Object;" -> {
                ck = "babble::RefArrayCheck::kAny";
            }
            case "Lorg.babblelang.runtime.jvm.BabbleException;" -> {
                ck = "babble::RefArrayCheck::kException";
            }
            case "Lorg.babblelang.runtime.jvm.Tuple;", "Lorg.babblelang.runtime.BabbleTuple;" -> {
                ck = "babble::RefArrayCheck::kExactType";
                tid = "babble::TypeIds::kTuple";
            }
            case "Lorg.babblelang.runtime.jvm.Range;",
                    "Lorg.babblelang.runtime.jvm.IntRange;",
                    "Lorg.babblelang.runtime.jvm.LongRange;",
                    "Lorg.babblelang.runtime.jvm.CharRange;",
                    "Lorg.babblelang.runtime.jvm.DoubleRange;",
                    "Lorg.babblelang.runtime.jvm.EnumRange;",
                    "Lorg.babblelang.runtime.jvm.ComparableRange;" -> {
                ck = "babble::RefArrayCheck::kExactType";
                tid = "babble::TypeIds::kRange";
            }
            case "Ljava.util.List;", "Ljava.util.ArrayList;" -> {
                ck = "babble::RefArrayCheck::kExactType";
                tid = "babble::TypeIds::kList";
            }
            case "Ljava.util.Set;", "Ljava.util.LinkedHashSet;" -> {
                ck = "babble::RefArrayCheck::kExactType";
                tid = "babble::TypeIds::kSet";
            }
            case "Ljava.util.SortedSet;", "Ljava.util.NavigableSet;", "Ljava.util.TreeSet;" -> {
                ck = "babble::RefArrayCheck::kSortedSet";
            }
            case "Ljava.util.Map;", "Ljava.util.LinkedHashMap;" -> {
                ck = "babble::RefArrayCheck::kExactType";
                tid = "babble::TypeIds::kMap";
            }
            case "Ljava.util.SortedMap;", "Ljava.util.NavigableMap;", "Ljava.util.TreeMap;" -> {
                ck = "babble::RefArrayCheck::kSortedMap";
            }
            case "Ljava.util.Map$Entry;" -> {
                ck = "babble::RefArrayCheck::kExactType";
                tid = "babble::TypeIds::kEntry";
            }
            default -> {
                if (leaf.startsWith("L") && leaf.endsWith(";")) {
                    String fqcn = leaf.substring(1, leaf.length() - 1).replace('.', '/');
                    ClassInfo ci = fe.linker.objects.classByJvmName(fqcn);
                    if (ci != null) {
                        ck = "babble::RefArrayCheck::kExactType";
                        tid = ci.runtimeTypeId + "u";
                    } else {
                        IfaceInfo ii = fe.linker.objects.ifaceByJvmName(fqcn);
                        if (ii != null) {
                            ck = "babble::RefArrayCheck::kInterface";
                            tid = ii.ifaceId + "u";
                        }
                    }
                }
            }
        }
        return "(!"
                + aTmp
                + ".is_null() && babble::bb_matches_ref_array(&"
                + aTmp
                + "->hdr, "
                + dims
                + "u, "
                + ck
                + ", "
                + tid
                + "))";
    }

    private String emitBoundedCheckExpr(
            EmitCtx ctx, CppVal val, String descriptor, int line, boolean allowWidening) {
        int last = descriptor.lastIndexOf('|');
        String payload = last >= 0 ? descriptor.substring(last + 1) : "";
        int colon = payload.indexOf(':');
        if (colon < 0) return "true";
        String baseName = payload.substring(0, colon);
        boolean isChar = "char".equals(baseName);
        String valExpr;
        String prefix;
        String suffix;
        if (val.type() instanceof CppType.Scalar sc) {
            if (!scalarMatchesBoundedBase(sc.kind(), baseName, allowWidening)) {
                return "false";
            }
            valExpr = isChar ? "static_cast<uint16_t>(" + val.expr() + ")" : val.expr();
            prefix = "(";
            suffix = ")";
        } else if (val.type() instanceof CppType.OptScalar opt) {
            if (!scalarMatchesBoundedBase(opt.kind(), baseName, allowWidening)) {
                return "false";
            }
            valExpr =
                    isChar
                            ? "static_cast<uint16_t>(" + val.expr() + ".val)"
                            : "(" + val.expr() + ".val)";
            prefix = "(" + val.expr() + ".has && (";
            suffix = "))";
        } else {
            String aTmp = bindOrReuseAnyVar(ctx, val, line, "bd_a");
            String baseOk;
            if (allowWidening && !isChar) {
                baseOk =
                        "!"
                                + aTmp
                                + ".is_null() && "
                                + aTmp
                                + "->hdr.type_id >= babble::TypeIds::kBoxByte && "
                                + aTmp
                                + "->hdr.type_id <= "
                                + boxTypeIdForKind(baseName);
            } else {
                baseOk =
                        "!"
                                + aTmp
                                + ".is_null() && "
                                + aTmp
                                + "->hdr.type_id == "
                                + boxTypeIdForKind(baseName);
            }
            valExpr =
                    isChar
                            ? "static_cast<uint16_t>(reinterpret_cast<const babble::BoxChar*>(&"
                                    + aTmp
                                    + "->hdr)->value)"
                            : "babble::detail::box_as_i64(&" + aTmp + "->hdr)";
            prefix = "((" + baseOk + ") && (";
            suffix = "))";
        }
        String[] parts = payload.substring(colon + 1).split(";", -1);
        StringBuilder sb = new StringBuilder(prefix);
        for (int i = 0; i < parts.length; i++) {
            int dots = parts[i].indexOf("..", 1);
            long lo = Long.parseLong(parts[i].substring(0, dots));
            long hi = Long.parseLong(parts[i].substring(dots + 2));
            if (i > 0) sb.append(" || ");
            sb.append("(static_cast<int64_t>(")
                    .append(valExpr)
                    .append(") >= ")
                    .append(CppNameMangler.formatInt64(lo))
                    .append(" && static_cast<int64_t>(")
                    .append(valExpr)
                    .append(") <= ")
                    .append(CppNameMangler.formatInt64(hi))
                    .append(')');
        }
        sb.append(suffix);
        return sb.toString();
    }

    private static boolean scalarMatchesBoundedBase(
            PrimitiveKind sk, String baseName, boolean allowWidening) {
        if ("char".equals(baseName)) {
            return sk == PrimitiveKind.CHAR;
        }
        if (sk != PrimitiveKind.BYTE
                && sk != PrimitiveKind.SHORT
                && sk != PrimitiveKind.INT
                && sk != PrimitiveKind.LONG) {
            return false;
        }
        if (allowWidening) {
            return numericRank(kindLabel(sk)) <= numericRank(baseName);
        }
        return kindLabel(sk).equals(baseName);
    }

    private String emitJvmInternalNameCheck(String aTmp, String internalName) {
        return switch (internalName) {
            case "java/lang/Object" -> "true";
            case "java/util/List", "java/util/ArrayList" ->
                    aTmp + "->hdr.type_id == babble::TypeIds::kList";
            case "java/util/Set", "java/util/LinkedHashSet" ->
                    aTmp + "->hdr.type_id == babble::TypeIds::kSet";
            case "java/util/SortedSet", "java/util/NavigableSet", "java/util/TreeSet" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kSet && reinterpret_cast<const babble::BabbleSet*>(&"
                            + aTmp
                            + "->hdr)->is_sorted";
            case "java/util/Collection" ->
                    "("
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kList || "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kSet)";
            case "java/util/Map", "java/util/LinkedHashMap" ->
                    aTmp + "->hdr.type_id == babble::TypeIds::kMap";
            case "java/util/SortedMap", "java/util/NavigableMap", "java/util/TreeMap" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kMap && reinterpret_cast<const babble::BabbleMap*>(&"
                            + aTmp
                            + "->hdr)->is_sorted";
            case "java/util/Map$Entry" -> aTmp + "->hdr.type_id == babble::TypeIds::kEntry";
            case "java/util/Iterator" ->
                    "("
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kIterator || (babble::detail::user_desc("
                            + aTmp
                            + "->hdr.type_id) != nullptr && (babble::detail::user_desc("
                            + aTmp
                            + "->hdr.type_id)->java_iface_mask & babble::JavaIfaceFlags::kIterator) != 0u))";
            case "java/lang/Iterable" ->
                    "(babble::bb_is_builtin_iterable_type("
                            + aTmp
                            + "->hdr.type_id) || (babble::detail::user_desc("
                            + aTmp
                            + "->hdr.type_id) != nullptr && (babble::detail::user_desc("
                            + aTmp
                            + "->hdr.type_id)->java_iface_mask & babble::JavaIfaceFlags::kIterable) != 0u))";
            case "java/lang/String" -> aTmp + "->hdr.type_id == babble::TypeIds::kString";
            case "java/lang/CharSequence" ->
                    "("
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kString || (babble::detail::user_desc("
                            + aTmp
                            + "->hdr.type_id) != nullptr && (babble::detail::user_desc("
                            + aTmp
                            + "->hdr.type_id)->java_iface_mask & babble::JavaIfaceFlags::kCharSeq) != 0u))";
            case "java/lang/Appendable" ->
                    "("
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kHostStream || (babble::detail::user_desc("
                            + aTmp
                            + "->hdr.type_id) != nullptr && (babble::detail::user_desc("
                            + aTmp
                            + "->hdr.type_id)->java_iface_mask & babble::JavaIfaceFlags::kAppendable) != 0u))";
            case "java/lang/Runnable" ->
                    "(babble::detail::user_desc("
                            + aTmp
                            + "->hdr.type_id) != nullptr && (babble::detail::user_desc("
                            + aTmp
                            + "->hdr.type_id)->java_iface_mask & babble::JavaIfaceFlags::kRunnable) != 0u)";
            case "java/lang/Comparable" ->
                    "("
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kString || ("
                            + aTmp
                            + "->hdr.type_id >= babble::TypeIds::kBoxByte && "
                            + aTmp
                            + "->hdr.type_id <= babble::TypeIds::kBoxChar) || "
                            + aTmp
                            + "->hdr.type_id == babble::TypeIds::kTuple || (babble::detail::user_desc("
                            + aTmp
                            + "->hdr.type_id) != nullptr && babble::detail::user_desc("
                            + aTmp
                            + "->hdr.type_id)->compare_fn != nullptr))";
            case "org/babblelang/runtime/jvm/Tuple", "org/babblelang/runtime/BabbleTuple" ->
                    aTmp + "->hdr.type_id == babble::TypeIds::kTuple";
            case "org/babblelang/runtime/jvm/Range", "org/babblelang/runtime/BabbleRange" ->
                    aTmp + "->hdr.type_id == babble::TypeIds::kRange";
            case "org/babblelang/runtime/jvm/IntRange", "org/babblelang/runtime/BabbleIntRange" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kRange && reinterpret_cast<const babble::BabbleRange*>(&"
                            + aTmp
                            + "->hdr)->kind == babble::RangeKind::kInt";
            case "org/babblelang/runtime/jvm/LongRange", "org/babblelang/runtime/BabbleLongRange" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kRange && reinterpret_cast<const babble::BabbleRange*>(&"
                            + aTmp
                            + "->hdr)->kind == babble::RangeKind::kLong";
            case "org/babblelang/runtime/jvm/CharRange", "org/babblelang/runtime/BabbleCharRange" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kRange && reinterpret_cast<const babble::BabbleRange*>(&"
                            + aTmp
                            + "->hdr)->kind == babble::RangeKind::kChar";
            case "org/babblelang/runtime/jvm/DoubleRange",
                    "org/babblelang/runtime/BabbleDoubleRange" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kRange && reinterpret_cast<const babble::BabbleRange*>(&"
                            + aTmp
                            + "->hdr)->kind == babble::RangeKind::kDouble";
            case "org/babblelang/runtime/jvm/EnumRange", "org/babblelang/runtime/BabbleEnumRange" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kRange && reinterpret_cast<const babble::BabbleRange*>(&"
                            + aTmp
                            + "->hdr)->kind == babble::RangeKind::kEnum";
            case "org/babblelang/runtime/jvm/ComparableRange",
                    "org/babblelang/runtime/BabbleStringRange" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kRange && (reinterpret_cast<const babble::BabbleRange*>(&"
                            + aTmp
                            + "->hdr)->kind == babble::RangeKind::kString || reinterpret_cast<const babble::BabbleRange*>(&"
                            + aTmp
                            + "->hdr)->kind == babble::RangeKind::kComparable)";
            case "org/babblelang/runtime/jvm/BabbleException" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kException && !reinterpret_cast<const babble::BabbleExceptionObj*>(&"
                            + aTmp
                            + "->hdr)->is_java_runtime()";
            case "java/lang/Throwable", "java/lang/Exception", "java/lang/RuntimeException" ->
                    aTmp + "->hdr.type_id == babble::TypeIds::kException";
            case "java/lang/ArithmeticException" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kException && reinterpret_cast<const babble::BabbleExceptionObj*>(&"
                            + aTmp
                            + "->hdr)->java_kind == babble::JavaExcKind::kArithmetic";
            case "java/lang/IndexOutOfBoundsException",
                    "java/lang/ArrayIndexOutOfBoundsException",
                    "java/lang/StringIndexOutOfBoundsException" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kException && reinterpret_cast<const babble::BabbleExceptionObj*>(&"
                            + aTmp
                            + "->hdr)->java_kind == babble::JavaExcKind::kIndexOob";
            case "java/lang/IllegalArgumentException", "java/lang/NumberFormatException" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kException && reinterpret_cast<const babble::BabbleExceptionObj*>(&"
                            + aTmp
                            + "->hdr)->java_kind == babble::JavaExcKind::kIllegalArg";
            case "java/lang/NullPointerException" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kException && reinterpret_cast<const babble::BabbleExceptionObj*>(&"
                            + aTmp
                            + "->hdr)->java_kind == babble::JavaExcKind::kNullPtr";
            case "java/lang/ClassCastException" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kException && reinterpret_cast<const babble::BabbleExceptionObj*>(&"
                            + aTmp
                            + "->hdr)->java_kind == babble::JavaExcKind::kClassCast";
            case "java/lang/ArrayStoreException" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kException && reinterpret_cast<const babble::BabbleExceptionObj*>(&"
                            + aTmp
                            + "->hdr)->java_kind == babble::JavaExcKind::kArrayStore";
            case "java/util/NoSuchElementException" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kException && reinterpret_cast<const babble::BabbleExceptionObj*>(&"
                            + aTmp
                            + "->hdr)->java_kind == babble::JavaExcKind::kNoSuchElem";
            case "java/lang/NegativeArraySizeException" ->
                    aTmp
                            + "->hdr.type_id == babble::TypeIds::kException && reinterpret_cast<const babble::BabbleExceptionObj*>(&"
                            + aTmp
                            + "->hdr)->java_kind == babble::JavaExcKind::kNegArraySize";
            case "java/lang/Number" ->
                    "("
                            + aTmp
                            + "->hdr.type_id >= babble::TypeIds::kBoxByte && "
                            + aTmp
                            + "->hdr.type_id <= babble::TypeIds::kBoxDouble)";
            default -> null;
        };
    }

    private String emitJavaPayloadRuntimeCheck(String aTmp, String payload) {
        if (payload.startsWith("[")) {
            return emitJvmArrayDescriptorCheck(aTmp, payload);
        }
        String internal = payload.replace('.', '/');
        String coreBody = emitJvmInternalNameCheck(aTmp, internal);
        if (coreBody != null) {
            return "(!" + aTmp + ".is_null() && (" + coreBody + "))";
        }
        ClassInfo ci = fe.linker.objects.classByJvmName(internal);
        if (ci != null) {
            return "(!"
                    + aTmp
                    + ".is_null() && "
                    + aTmp
                    + "->hdr.type_id == "
                    + ci.runtimeTypeId
                    + "u)";
        }
        IfaceInfo ii = fe.linker.objects.ifaceByJvmName(internal);
        if (ii != null) {
            return "(!"
                    + aTmp
                    + ".is_null() && babble::bb_implements_iface(&"
                    + aTmp
                    + "->hdr, "
                    + ii.ifaceId
                    + "u))";
        }
        return "false";
    }

    static int[] numericTargetRanks(String desc) {
        if (desc == null || desc.isEmpty()) return new int[0];
        int first = desc.indexOf('|');
        int last = desc.lastIndexOf('|');
        String kind = first < 0 ? desc : desc.substring(0, first);
        String payload = (first >= 0 && last > first) ? desc.substring(last + 1) : "";
        if (isNumericKind(kind)) {
            return new int[] {numericRank(kind)};
        }
        if ("bounded".equals(kind)) {
            int colon = payload.indexOf(':');
            String base = colon >= 0 ? payload.substring(0, colon) : "";
            return isNumericKind(base) ? new int[] {numericRank(base)} : new int[0];
        }
        if ("union".equals(kind)) {
            TreeSet<Integer> ranks = new TreeSet<>();
            collectNumericUnionRanks(payload, ranks);
            if (!ranks.isEmpty()) {
                return ranks.stream().mapToInt(Integer::intValue).toArray();
            }
        }
        return new int[0];
    }

    private static void collectNumericUnionRanks(String unionPayload, Set<Integer> out) {
        for (String p : unionPayload.split(",", -1)) {
            String m = CppTypes.decodeDesc(p);
            int first = m.indexOf('|');
            int last = m.lastIndexOf('|');
            String kind = first < 0 ? m : m.substring(0, first);
            if (isNumericKind(kind)) {
                out.add(numericRank(kind));
            } else if ("union".equals(kind) && first >= 0 && last > first) {
                collectNumericUnionRanks(m.substring(last + 1), out);
            }
        }
    }

    static boolean isNumericKind(String kind) {
        return switch (kind) {
            case "byte", "short", "int", "long", "float", "double" -> true;
            default -> false;
        };
    }

    static int numericRank(String kind) {
        return switch (kind) {
            case "byte" -> 0;
            case "short" -> 1;
            case "int" -> 2;
            case "long" -> 3;
            case "float" -> 4;
            case "double" -> 5;
            default -> -1;
        };
    }

    private static String boxTypeIdForKind(String kind) {
        return switch (kind) {
            case "byte" -> "babble::TypeIds::kBoxByte";
            case "short" -> "babble::TypeIds::kBoxShort";
            case "int" -> "babble::TypeIds::kBoxInt";
            case "long" -> "babble::TypeIds::kBoxLong";
            case "float" -> "babble::TypeIds::kBoxFloat";
            case "double" -> "babble::TypeIds::kBoxDouble";
            case "bool" -> "babble::TypeIds::kBoxBool";
            case "char" -> "babble::TypeIds::kBoxChar";
            default -> "0u";
        };
    }

    static String kindLabel(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> "byte";
            case SHORT -> "short";
            case INT -> "int";
            case LONG -> "long";
            case FLOAT -> "float";
            case DOUBLE -> "double";
            case BOOL -> "bool";
            case CHAR -> "char";
            case NONE -> "any";
        };
    }
}
