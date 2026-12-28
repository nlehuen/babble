package org.babblelang.runtime.wasm;

import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmFuncEmitter;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmObjectSystem;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.ir.hir.HirArrayElementType;

/**
 * Emits WasmGC {@code $TypeDesc} construction, subtyping, and store checks for Babble and portable
 * Java/core reference-array elements on behalf of {@link WasmArrayOpsGen}.
 */
final class WasmArrayTypeDescGen {
    private final WasmArrayOpsGen arr;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final int fnIsOpenCoreElem;

    WasmArrayTypeDescGen(
            WasmArrayOpsGen arr, WasmTypeSystem ts, WasmRuntimeGen rt, int fnIsOpenCoreElem) {
        this.arr = arr;
        this.ts = ts;
        this.rt = rt;
        this.fnIsOpenCoreElem = fnIsOpenCoreElem;
    }

    static int coreJavaElemId(String fqcn) {
        return switch (fqcn) {
            case "org.babblelang.runtime.jvm.Range",
                    "org.babblelang.runtime.jvm.IntRange",
                    "org.babblelang.runtime.jvm.LongRange",
                    "org.babblelang.runtime.jvm.CharRange",
                    "org.babblelang.runtime.jvm.DoubleRange",
                    "org.babblelang.runtime.jvm.EnumRange",
                    "org.babblelang.runtime.jvm.ComparableRange",
                    "range" ->
                    1;
            case "java.util.List", "list" -> 2;
            case "java.util.Set", "set" -> 3;
            case "java.util.SortedSet", "sortedset" -> 4;
            case "java.util.Map", "map" -> 5;
            case "java.util.SortedMap", "sortedmap" -> 6;
            case "java.util.Map$Entry", "entry" -> 7;
            case "org.babblelang.runtime.jvm.BabbleException" -> 8;
            case "java.util.Collection" -> 9;
            case "java.lang.Iterable" -> 10;
            case "java.util.Iterator" -> 11;
            case "java.lang.CharSequence" -> 12;
            case "java.lang.Throwable", "java.lang.Exception", "java.lang.RuntimeException" -> 13;
            default -> 99;
        };
    }

    void emitOpenCoreJavaSubtypes(
            WasmCodeBuilder c, WasmObjectSystem objects, int ak, int ek, int aid, int eid) {
        var openCols = objects.linker().openCollections();
        if (!objects.allClasses().isEmpty()) {
            c.localGet(ak)
                    .i32Const(3)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .localGet(ek)
                    .i32Const(7)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .if_();
            for (WasmObjectSystem.ClassInfo ci : objects.allClasses()) {
                c.localGet(aid).i32Const(ci.classId).op(WasmInstr.SimpleOp.I32_EQ).if_();
                for (int cid : new int[] {2, 3, 4, 5, 6, 7, 9, 10, 11}) {
                    if (openCols.classImplementsCoreJavaElem(ci, cid)) {
                        c.localGet(eid)
                                .i32Const(cid)
                                .op(WasmInstr.SimpleOp.I32_EQ)
                                .if_()
                                .i32Const(1)
                                .return_()
                                .end();
                    }
                }
                c.i32Const(0).return_().end();
            }
            c.i32Const(0).return_().end();
        }
        if (!objects.allIfaces().isEmpty()) {
            c.localGet(ak)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .localGet(ek)
                    .i32Const(7)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .if_();
            for (WasmObjectSystem.IfaceInfo ii : objects.allIfaces()) {
                c.localGet(aid).i32Const(ii.ifaceIdx).op(WasmInstr.SimpleOp.I32_EQ).if_();
                for (int cid : new int[] {2, 3, 4, 5, 6, 7, 9, 10}) {
                    if (openCols.ifaceExtendsCoreJavaElem(ii, cid)) {
                        c.localGet(eid)
                                .i32Const(cid)
                                .op(WasmInstr.SimpleOp.I32_EQ)
                                .if_()
                                .i32Const(1)
                                .return_()
                                .end();
                    }
                }
                c.i32Const(0).return_().end();
            }
            c.i32Const(0).return_().end();
        }
    }

    void emitCoreJavaSubtypes(WasmCodeBuilder c, int ak, int ek, int aid, int eid) {
        c.localGet(ak)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(ek)
                .i32Const(7)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localGet(eid)
                .i32Const(12)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .i32Const(1)
                .return_()
                .end();
        c.localGet(ak)
                .i32Const(7)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(ek)
                .i32Const(7)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_();
        int[][] coreSubtypes = {
            {4, 3}, {4, 9}, {4, 10}, {3, 9}, {3, 10}, {2, 9}, {2, 10}, {9, 10}, {1, 10}, {6, 5},
            {8, 13}
        };
        for (int[] pair : coreSubtypes) {
            c.localGet(aid)
                    .i32Const(pair[0])
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .localGet(eid)
                    .i32Const(pair[1])
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .if_()
                    .i32Const(1)
                    .return_()
                    .end();
        }
        c.end();
    }

    void emitCheckCoreJavaRefStore(WasmCodeBuilder c, int kind, int id, int ok) {
        c.localGet(kind).i32Const(7).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(ok);
        int[][] coreRefTests = {
            {1, ts.rangeBaseType},
            {2, ts.listType},
            {3, ts.setType},
            {4, ts.setType},
            {5, ts.mapType},
            {6, ts.mapType},
            {7, ts.entryType},
            {8, ts.babbleExnType},
            {12, ts.stringType},
            {13, ts.babbleExnType}
        };
        for (int[] ct : coreRefTests) {
            c.localGet(id)
                    .i32Const(ct[0])
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .if_()
                    .localGet(1)
                    .refTest(ct[1])
                    .localSet(ok)
                    .end();
        }
        c.localGet(id)
                .i32Const(9)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(1)
                .refTest(ts.listType)
                .localGet(1)
                .refTest(ts.setType)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localSet(ok)
                .end();
        c.localGet(id)
                .i32Const(10)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(1)
                .refTest(ts.listType)
                .localGet(1)
                .refTest(ts.setType)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(1)
                .refTest(ts.rangeBaseType)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localSet(ok)
                .end();
        c.localGet(id)
                .i32Const(11)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(1)
                .refTest(ts.collectionIterType)
                .localGet(1)
                .refTest(ts.rangeIterType)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localSet(ok)
                .end();
        if (fnIsOpenCoreElem >= 0) {
            c.localGet(ok)
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(1)
                    .localGet(id)
                    .call(fnIsOpenCoreElem)
                    .localSet(ok)
                    .end();
        }
        c.end();
    }

    void emitBabbleArrayTypeCheck(WasmFuncEmitter fe, int valLocal, String typeId, int dims) {
        WasmCodeBuilder c = fe.ctx().code;
        WasmObjectSystem objects = fe.linker().objects();
        WasmObjectSystem.ClassInfo ci = objects.classByTypeId(typeId);
        WasmObjectSystem.IfaceInfo ii = ci == null ? objects.ifaceByTypeId(typeId) : null;
        if (ci == null && ii == null) {
            c.i32Const(0);
            return;
        }
        c.localGet(valLocal)
                .refTest(ts.refArrayType)
                .if_(WasmValType.I32)
                .localGet(valLocal)
                .refCast(ts.arrayBaseType)
                .structGet(ts.arrayBaseType, 0);
        emitNestedBabbleTypeDesc(c, ci, ii, dims);
        c.call(arr.fnTdSubtype).else_().i32Const(0).end();
    }

    private void emitNestedBabbleTypeDesc(
            WasmCodeBuilder c,
            WasmObjectSystem.ClassInfo ci,
            WasmObjectSystem.IfaceInfo ii,
            int dims) {
        if (dims > 1) {
            c.i32Const(5).i32Const(0);
            emitNestedBabbleTypeDesc(c, ci, ii, dims - 1);
            rt.emitStringLit(c, "");
            c.structNew(ts.typeDescType);
            return;
        }
        if (ci != null) {
            c.i32Const(3).i32Const(ci.classId).refNull(ts.typeDescType);
        } else {
            c.i32Const(4).i32Const(ii.ifaceIdx).refNull(ts.typeDescType);
        }
        rt.emitStringLit(c, "");
        c.structNew(ts.typeDescType);
    }

    void emitTypeDescForJvmElemDesc(WasmCodeBuilder c, String elemDesc) {
        switch (elemDesc) {
            case "B" -> c.globalGet(arr.gTdByte).refAsNonNull();
            case "S" -> c.globalGet(arr.gTdShort).refAsNonNull();
            case "I" -> c.globalGet(arr.gTdInt).refAsNonNull();
            case "J" -> c.globalGet(arr.gTdLong).refAsNonNull();
            case "F" -> c.globalGet(arr.gTdFloat).refAsNonNull();
            case "D" -> c.globalGet(arr.gTdDouble).refAsNonNull();
            case "Z" -> c.globalGet(arr.gTdBool).refAsNonNull();
            case "C" -> c.globalGet(arr.gTdChar).refAsNonNull();
            case "Ljava.lang.Byte;" -> c.globalGet(arr.gTdBoxByte).refAsNonNull();
            case "Ljava.lang.Short;" -> c.globalGet(arr.gTdBoxShort).refAsNonNull();
            case "Ljava.lang.Integer;" -> c.globalGet(arr.gTdBoxInt).refAsNonNull();
            case "Ljava.lang.Long;" -> c.globalGet(arr.gTdBoxLong).refAsNonNull();
            case "Lorg.babblelang.runtime.jvm.Float16;" ->
                    c.globalGet(arr.gTdFloat16).refAsNonNull();
            case "Lorg.babblelang.runtime.jvm.BFloat16;" ->
                    c.globalGet(arr.gTdBFloat16).refAsNonNull();
            case "Ljava.lang.Float;" -> c.globalGet(arr.gTdBoxFloat).refAsNonNull();
            case "Ljava.lang.Double;" -> c.globalGet(arr.gTdBoxDouble).refAsNonNull();
            case "Ljava.lang.Boolean;" -> c.globalGet(arr.gTdBoxBool).refAsNonNull();
            case "Ljava.lang.Character;" -> c.globalGet(arr.gTdBoxChar).refAsNonNull();
            case "Ljava.lang.String;" -> c.globalGet(arr.gTdString).refAsNonNull();
            case "Ljava.lang.Object;" -> c.globalGet(arr.gTdAny).refAsNonNull();
            default -> {
                if (elemDesc.startsWith("[")) {
                    c.i32Const(5).i32Const(0);
                    emitTypeDescForJvmElemDesc(c, elemDesc.substring(1));
                    rt.emitStringLit(c, "");
                    c.structNew(ts.typeDescType);
                } else if (elemDesc.startsWith("L") && elemDesc.endsWith(";")) {
                    String fqcn = elemDesc.substring(1, elemDesc.length() - 1);
                    c.i32Const(7).i32Const(coreJavaElemId(fqcn)).refNull(ts.typeDescType);
                    rt.emitStringLit(c, "");
                    c.structNew(ts.typeDescType);
                } else {
                    c.globalGet(arr.gTdAny).refAsNonNull();
                }
            }
        }
    }

    void emitTypeDesc(
            WasmFuncEmitter fe, WasmCodeBuilder c, PrimitiveKind ek, HirArrayElementType elemType) {
        if (ek != null && ek.isPrimitive()) {
            c.globalGet(arr.primTypeDescGlobal(ek)).refAsNonNull();
            return;
        }
        if (elemType == null || elemType instanceof HirArrayElementType.Any) {
            c.globalGet(arr.gTdAny).refAsNonNull();
            return;
        }
        if (elemType instanceof HirArrayElementType.Primitive p) {
            c.globalGet(arr.primTypeDescGlobal(p.kind())).refAsNonNull();
            return;
        }
        if (elemType instanceof HirArrayElementType.BoxedPrimitive bp) {
            c.globalGet(arr.boxedPrimTypeDescGlobal(bp.kind())).refAsNonNull();
            return;
        }
        if (elemType instanceof HirArrayElementType.StringType) {
            c.globalGet(arr.gTdString).refAsNonNull();
            return;
        }
        if (elemType instanceof HirArrayElementType.BabbleType bt) {
            WasmObjectSystem objects = fe.linker().objects();
            if (bt.isInterface()) {
                WasmObjectSystem.IfaceInfo ii = objects.ifaceByTypeId(bt.typeId());
                if (ii != null) {
                    c.i32Const(4).i32Const(ii.ifaceIdx).refNull(ts.typeDescType);
                    rt.emitStringLit(c, "array of " + ii.hir.shape().name());
                    c.structNew(ts.typeDescType);
                    return;
                }
            } else {
                WasmObjectSystem.ClassInfo ci = objects.classByTypeId(bt.typeId());
                if (ci != null) {
                    c.i32Const(3).i32Const(ci.classId).refNull(ts.typeDescType);
                    rt.emitStringLit(c, "array of " + ci.shape.name());
                    c.structNew(ts.typeDescType);
                    return;
                }
            }
            c.globalGet(arr.gTdAny).refAsNonNull();
            return;
        }
        if (elemType instanceof HirArrayElementType.CoreCollection cc) {
            c.i32Const(7).i32Const(coreJavaElemId(cc.kind())).refNull(ts.typeDescType);
            rt.emitStringLit(c, "array of " + cc.kind());
            c.structNew(ts.typeDescType);
            return;
        }
        if (elemType instanceof HirArrayElementType.CoreException) {
            c.i32Const(7).i32Const(8).refNull(ts.typeDescType);
            rt.emitStringLit(c, "array of exception");
            c.structNew(ts.typeDescType);
            return;
        }
        if (elemType instanceof HirArrayElementType.JavaClass jc && jc.cls() != null) {
            int cid = coreJavaElemId(jc.cls().getName());
            if (cid != 99) {
                c.i32Const(7).i32Const(cid).refNull(ts.typeDescType);
                rt.emitStringLit(c, "array of " + jc.cls().getName());
                c.structNew(ts.typeDescType);
                return;
            }
        }
        if (elemType instanceof HirArrayElementType.Array inner) {
            c.i32Const(5).i32Const(0);
            emitTypeDesc(fe, c, null, inner.element());
            rt.emitStringLit(c, "array of (" + formatArrayDisplayName(fe, inner.element()) + ")");
            c.structNew(ts.typeDescType);
            return;
        }
        c.globalGet(arr.gTdAny).refAsNonNull();
    }

    private String formatArrayDisplayName(WasmFuncEmitter fe, HirArrayElementType elemType) {
        if (elemType instanceof HirArrayElementType.Primitive p) {
            return "array of " + p.kind().name().toLowerCase(java.util.Locale.ROOT);
        }
        if (elemType instanceof HirArrayElementType.BoxedPrimitive bp) {
            return "array of " + bp.kind().name().toLowerCase(java.util.Locale.ROOT) + "?";
        }
        if (elemType instanceof HirArrayElementType.StringType) {
            return "array of string";
        }
        if (elemType instanceof HirArrayElementType.BabbleType bt) {
            WasmObjectSystem objects = fe.linker().objects();
            if (bt.isInterface()) {
                WasmObjectSystem.IfaceInfo ii = objects.ifaceByTypeId(bt.typeId());
                if (ii != null) return "array of " + ii.hir.shape().name();
            } else {
                WasmObjectSystem.ClassInfo ci = objects.classByTypeId(bt.typeId());
                if (ci != null) return "array of " + ci.shape.name();
            }
            return "array of any";
        }
        if (elemType instanceof HirArrayElementType.CoreCollection cc) {
            return "array of " + cc.kind();
        }
        if (elemType instanceof HirArrayElementType.CoreException) {
            return "array of exception";
        }
        if (elemType instanceof HirArrayElementType.Array inner) {
            return "array of (" + formatArrayDisplayName(fe, inner.element()) + ")";
        }
        return "array of any";
    }
}
