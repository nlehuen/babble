package org.babblelang.backend.nativecpp;

import java.util.List;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.CppVal;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.EmitCtx;
import org.babblelang.backend.nativecpp.CppFunctionEmitter.LocalSlot;
import org.babblelang.backend.nativecpp.CppObjectModel.ClassInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.FieldInfo;
import org.babblelang.backend.nativecpp.CppObjectModel.ITableSlot;
import org.babblelang.backend.nativecpp.CppObjectModel.IfaceInfo;
import org.babblelang.backend.nativecpp.CppTypes.BorrowFlavor;
import org.babblelang.backend.nativecpp.CppTypes.CppType;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirExpr;

/**
 * Lowers interface field properties (for instance {@code ast.Expr.span}) to typed {@code $ITable}
 * getter slots, eliminating dynamic {@code strcmp} and {@code BabbleAny} boxing on interface
 * property access ({@code BIP050}).
 */
final class CppInterfacePropertySupport {
    static final int GETTER_ALT = -2;
    static final String GETTER_PREFIX = "prop$get$";

    private CppInterfacePropertySupport() {}

    static void addInterfacePropertySlots(CppObjectModel objects, IfaceInfo ii, String memberName) {
        ClassShape shape = findDeclaringShape(objects, ii, memberName);
        int mIdx = shape != null ? shape.memberIndex(memberName) : -1;
        String mDesc = (shape != null && mIdx >= 0) ? shape.memberType(mIdx) : null;
        CppType propType = resolvePropertyType(objects, mDesc);

        int idx = ii.slots.size();
        String slotKey = GETTER_PREFIX + memberName;
        String cppField = "m_" + idx + "_" + CppNameMangler.sanitize(slotKey);
        ITableSlot slot =
                new ITableSlot(
                        idx,
                        slotKey,
                        memberName,
                        GETTER_ALT,
                        null,
                        propType,
                        List.of(),
                        false,
                        null,
                        cppField);
        ii.slots.add(slot);
        ii.slotByKey.put(slotKey, slot);
    }

    private static ClassShape findDeclaringShape(
            CppObjectModel objects, IfaceInfo ii, String memberName) {
        if (ii.hir.shape() != null && ii.hir.shape().memberIndex(memberName) >= 0) {
            return ii.hir.shape();
        }
        for (String supId : ii.allSuperIfaceIds) {
            IfaceInfo sup = objects.ifaceByTypeId(supId);
            if (sup != null
                    && sup.hir.shape() != null
                    && sup.hir.shape().memberIndex(memberName) >= 0) {
                return sup.hir.shape();
            }
        }
        return ii.hir.shape();
    }

    private static CppType resolvePropertyType(CppObjectModel objects, String mDesc) {
        if (mDesc == null || mDesc.isEmpty()) {
            return CppTypes.ANY;
        }
        boolean allowNull = !mDesc.startsWith("instance|") && !mDesc.startsWith("babble|");
        CppType t =
                CppTypes.fromDescriptorAndChecked(
                        mDesc, null, allowNull, objects, Capability.MUT_SHARED, BorrowFlavor.NONE);
        if (t == null || t instanceof CppType.UnitType || t instanceof CppType.Unsupported) {
            return CppTypes.ANY;
        }
        return t;
    }

    static boolean tryEmitPropertyITableThunk(
            CppFunctionEmitter fe,
            ClassInfo ci,
            ITableSlot slot,
            EmitCtx tctx,
            int site,
            StringBuilder defSb) {
        if (slot.overloadAltIndex() != GETTER_ALT) {
            return false;
        }
        FieldInfo fi = ci.fieldByName.get(slot.memberName());
        if (fi != null) {
            if (fi.needsDefFlag()) {
                tctx.emitLine(
                        "if (!reinterpret_cast<const "
                                + ci.structName
                                + "*>(_self)->"
                                + fi.cppName()
                                + "_def) babble::bb_throw_msg("
                                + CppNameMangler.formatCStringLiteral(
                                        "Member used before definition: " + fi.name())
                                + ", "
                                + site
                                + "u);");
            }
            CppVal fieldVal =
                    new CppVal(
                            "reinterpret_cast<const "
                                    + ci.structName
                                    + "*>(_self)->"
                                    + fi.cppName(),
                            fi.type());
            CppVal ret = fe.exprs.coerce(tctx, fieldVal, slot.returnType(), ci.hir.line());
            defSb.append(tctx.out);
            defSb.append("    return ").append(ret.expr()).append(";\n}\n\n");
            return true;
        }
        if (ci.hir.isEnum()) {
            String m = slot.memberName();
            CppVal enumField = null;
            if ("name".equals(m)) {
                enumField =
                        new CppVal(
                                "reinterpret_cast<const " + ci.structName + "*>(_self)->enum_name",
                                CppTypes.STR);
            } else if ("ordinal".equals(m)) {
                enumField =
                        new CppVal(
                                "reinterpret_cast<const "
                                        + ci.structName
                                        + "*>(_self)->enum_ordinal",
                                new CppType.Scalar(PrimitiveKind.INT));
            } else if ("value".equals(m)
                    && ci.hir.enumInfo() != null
                    && ci.hir.enumInfo().hasValue()
                    && ci.enumValueCppType != null) {
                enumField =
                        new CppVal(
                                "reinterpret_cast<const " + ci.structName + "*>(_self)->enum_value",
                                ci.enumValueCppType);
            }
            if (enumField != null) {
                CppVal ret = fe.exprs.coerce(tctx, enumField, slot.returnType(), ci.hir.line());
                defSb.append(tctx.out);
                defSb.append("    return ").append(ret.expr()).append(";\n}\n\n");
                return true;
            }
        }
        String getCall =
                ci.structName
                        + "_get_member(_self, "
                        + CppNameMangler.formatCStringLiteral(slot.memberName())
                        + ", "
                        + site
                        + "u, nullptr)";
        CppVal ret =
                fe.exprs.coerce(
                        tctx, new CppVal(getCall, CppTypes.ANY), slot.returnType(), ci.hir.line());
        defSb.append(tctx.out);
        defSb.append("    return ").append(ret.expr()).append(";\n}\n\n");
        return true;
    }

    static IfaceInfo resolveReceiverInterface(
            CppObjectModel objects,
            HirExpr receiver,
            String memberName,
            boolean ignoredNeedSetter) {
        if (receiver == null || receiver.meta() == null) {
            return null;
        }
        return resolveFromDescriptor(objects, receiver.meta().checkedType(), memberName);
    }

    private static IfaceInfo resolveFromDescriptor(
            CppObjectModel objects, String descriptor, String memberName) {
        if (descriptor == null || descriptor.isEmpty()) {
            return null;
        }
        int first = descriptor.indexOf('|');
        int last = descriptor.lastIndexOf('|');
        String kind = first < 0 ? descriptor : descriptor.substring(0, first);
        String payload = (first >= 0 && last > first) ? descriptor.substring(last + 1) : "";
        return switch (kind) {
            case "instance", "babble" -> {
                String typeId = payload;
                int semi = typeId.indexOf(';');
                if (semi >= 0) {
                    typeId = typeId.substring(0, semi);
                }
                yield findIfaceWithProperty(objects, objects.ifaceByTypeId(typeId), memberName);
            }
            case "union" -> {
                String[] parts = payload.split(",", -1);
                if (parts.length == 2) {
                    String a = CppTypes.decodeDesc(parts[0]);
                    String b = CppTypes.decodeDesc(parts[1]);
                    String nonNull = null;
                    if (a.startsWith("null|") || "null".equals(a)) {
                        nonNull = b;
                    } else if (b.startsWith("null|") || "null".equals(b)) {
                        nonNull = a;
                    }
                    if (nonNull != null) {
                        yield resolveFromDescriptor(objects, nonNull, memberName);
                    }
                }
                yield null;
            }
            case "inter", "intersection" -> {
                for (String p : payload.split(",", -1)) {
                    IfaceInfo hit =
                            resolveFromDescriptor(objects, CppTypes.decodeDesc(p), memberName);
                    if (hit != null) {
                        yield hit;
                    }
                }
                yield null;
            }
            default -> null;
        };
    }

    private static IfaceInfo findIfaceWithProperty(
            CppObjectModel objects, IfaceInfo ii, String memberName) {
        if (ii == null) {
            return null;
        }
        if (ii.slotByKey.containsKey(GETTER_PREFIX + memberName)) {
            return ii;
        }
        for (String supId : ii.allSuperIfaceIds) {
            IfaceInfo sup = objects.ifaceByTypeId(supId);
            if (sup != null && sup.slotByKey.containsKey(GETTER_PREFIX + memberName)) {
                return sup;
            }
        }
        return null;
    }

    static IfaceInfo resolveDynamicSelectInterface(
            CppObjectModel objects, HirExpr.DynamicSelect ds) {
        if (ds == null) {
            return null;
        }
        if (ds.interfaceTypeId() != null) {
            IfaceInfo byId = objects.ifaceByTypeId(ds.interfaceTypeId());
            IfaceInfo found = findIfaceWithProperty(objects, byId, ds.memberName());
            if (found != null) {
                return found;
            }
        }
        return resolveReceiverInterface(objects, ds.receiver(), ds.memberName(), false);
    }

    static ITableSlot resolveDynamicSelectSlot(CppObjectModel objects, HirExpr.DynamicSelect ds) {
        IfaceInfo ii = resolveDynamicSelectInterface(objects, ds);
        return ii != null ? ii.slotByKey.get(GETTER_PREFIX + ds.memberName()) : null;
    }

    static CppType effectivePropertyTargetType(
            CppObjectModel objects, ITableSlot slot, HirExpr.DynamicSelect ds) {
        CppType metaT = CppTypes.fromMeta(ds.meta(), objects);
        if (slot.returnType() instanceof CppType.AnyRef
                && !(metaT instanceof CppType.AnyRef)
                && !(metaT instanceof CppType.UnitType)) {
            return metaT;
        }
        return slot.returnType();
    }

    static CppVal tryEmitInterfacePropertySelect(
            CppFunctionEmitter fe, CppObjectModel objects, EmitCtx ctx, HirExpr.DynamicSelect ds) {
        IfaceInfo ii = resolveDynamicSelectInterface(objects, ds);
        if (ii == null) {
            return null;
        }
        ITableSlot slot = ii.slotByKey.get(GETTER_PREFIX + ds.memberName());
        if (slot == null) {
            return null;
        }
        int site = fe.recordSite(ctx, ds.meta());
        CppType targetT = effectivePropertyTargetType(objects, slot, ds);
        if (ds.safe()) {
            CppType safeOutT = CppTypes.makeNullable(targetT, objects);
            String outVar = ctx.nextTemp("ds_out");
            ctx.emitLine(
                    safeOutT.cppName() + " " + outVar + " = " + safeOutT.defaultInitExpr() + ";");
            CppVal recv = fe.exprs.eval(ctx, ds.receiver());
            String rTmp = ctx.nextTemp("ds_r");
            ctx.emitLine(
                    "babble::BabbleAny "
                            + rTmp
                            + " = "
                            + fe.exprs.boxToAnyExpr(ctx, recv, ds.meta().line())
                            + ";");
            ctx.emitLine("if (!" + rTmp + ".is_null()) {");
            ctx.indent++;
            String hdr = "&" + rTmp + "->hdr";
            String call =
                    "babble::bcall<"
                            + site
                            + "u>([&]() { return babble::bb_itable_direct(g_itable_i"
                            + ii.ifaceId
                            + ", "
                            + hdr
                            + ")->"
                            + slot.cppFieldName()
                            + "("
                            + hdr
                            + "); })";
            CppVal cv =
                    fe.exprs.coerce(
                            ctx, new CppVal(call, slot.returnType()), safeOutT, ds.meta().line());
            ctx.emitLine(outVar + " = " + cv.expr() + ";");
            ctx.indent--;
            ctx.emitLine("}");
            return new CppVal(outVar, safeOutT);
        }

        String hdr =
                fe.members.superCalls.tryEmitBorrowedInterfaceReceiverHdr(ctx, ds.receiver(), site);
        if (hdr == null) {
            CppVal recv = fe.exprs.eval(ctx, ds.receiver());
            String rTmp = ctx.nextTemp("ifp_r");
            ctx.emitLine(
                    "babble::BabbleAny "
                            + rTmp
                            + " = "
                            + fe.exprs.boxToAnyExpr(ctx, recv, ds.meta().line())
                            + ";");
            ctx.emitLine(
                    "if ("
                            + rTmp
                            + ".is_null()) babble::bb_throw_msg(\"Cannot select member on null\", "
                            + site
                            + "u);");
            hdr = "&" + rTmp + "->hdr";
        }
        String call =
                "babble::bcall<"
                        + site
                        + "u>([&]() { return babble::bb_itable_direct(g_itable_i"
                        + ii.ifaceId
                        + ", "
                        + hdr
                        + ")->"
                        + slot.cppFieldName()
                        + "("
                        + hdr
                        + "); })";
        return fe.exprs.coerce(ctx, new CppVal(call, slot.returnType()), targetT, ds.meta().line());
    }

    static CppVal tryEmitPinnedNarrowedAnyFieldGet(
            CppFunctionEmitter fe,
            EmitCtx ctx,
            HirExpr.ThisFieldGet fg,
            ClassInfo ci,
            FieldInfo fi) {
        if (fg.receiver() == null || fi.mutable() || ci.hir.isEnum()) {
            return null;
        }
        if (fi.type() instanceof CppType.HeapRef hr && (hr.isUniquePtr() || hr.isLoanPtr())) {
            return null;
        }
        boolean sawNarrow = false;
        HirExpr cur = fg.receiver();
        while (true) {
            if (cur instanceof HirExpr.Narrow n) {
                sawNarrow = true;
                cur = n.operand();
            } else if (cur instanceof HirExpr.TypeApply t) {
                cur = t.inner();
            } else if (cur instanceof HirExpr.Literally l) {
                cur = l.body();
            } else if (cur instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
                cur = b.statements().get(0);
            } else {
                break;
            }
        }
        if (!sawNarrow || !(cur instanceof HirExpr.VarRead vr) || vr.var() == null) {
            return null;
        }
        if (vr.var().mutable() || vr.var().cell()) {
            return null;
        }
        LocalSlot slot = ctx.locals.get(vr.var().id());
        if (slot == null
                || !slot.immutable()
                || slot.isCell()
                || slot.needsDefFlag()
                || slot.borrowedAnyPtr()
                || !(slot.type() instanceof CppType.AnyRef)) {
            return null;
        }
        int site = fe.recordSite(ctx, fg.meta());
        String sExpr = slot.cppName();
        ctx.emitLine(
                "if ("
                        + sExpr
                        + ".is_null() || "
                        + sExpr
                        + "->hdr.type_id != "
                        + ci.runtimeTypeId
                        + "u) babble::bb_throw_type_err("
                        + CppNameMangler.formatCStringLiteral(ci.shape.name())
                        + ", "
                        + sExpr
                        + ".is_null() ? nullptr : &"
                        + sExpr
                        + "->hdr, "
                        + site
                        + "u);");
        String ptrExpr = "reinterpret_cast<const " + ci.structName + "*>(&" + sExpr + "->hdr)";
        if (fi.needsDefFlag() && !fg.definitelyDefined()) {
            ctx.emitLine(
                    "if (!"
                            + ptrExpr
                            + "->"
                            + fi.cppName()
                            + "_def) babble::bb_throw_msg("
                            + CppNameMangler.formatCStringLiteral(
                                    "Member used before definition: " + fi.name())
                            + ", "
                            + site
                            + "u);");
        }
        return new CppVal("(" + ptrExpr + "->" + fi.cppName() + ")", fi.type());
    }
}
