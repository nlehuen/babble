package org.babblelang.runtime.wasm;

import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmFuncEmitter;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmObjectSystem;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.ir.hir.HirArrayElementType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;

/**
 * Generates WebAssembly 3.0 WasmGC runtime helpers and HIR lowering for {@code BIP020} {@code array
 * of T} (all 8 unboxed primitive array wrappers + covariant {@code $RefArray} with {@code
 * $TypeDesc}, deep equality, deep hashCode, and {@code [a, b]} formatting) ({@code BIP025-I2},
 * {@code BIP025-D3}).
 */
public final class WasmArrayOpsGen {
    private final WasmTypeSystem ts;
    final WasmRuntimeGen rt;
    private final WasmRuntimeOpsGen ops;

    public final int fnArraySize;
    public final int fnArrayGetBoxed;
    public final int fnArraySetBoxed;
    public final int fnArrayDeepEquals;
    public final int fnArrayDeepHash;
    public final int fnArrayFormat;
    public final int fnArrayContains;
    public final int fnArraySlice;
    public final int fnCheckBounds;
    public final int fnCheckNegSize;
    public final int fnCheckRefStore;
    public final int fnTdSubtype;
    private final WasmModule.FuncDef fnTdSubtypeDef;

    // Primitive TypeDesc singletons (initialized in init_array_types)
    public final int gTdByte;
    public final int gTdShort;
    public final int gTdInt;
    public final int gTdLong;
    public final int gTdFloat16;
    public final int gTdBFloat16;
    public final int gTdFloat;
    public final int gTdDouble;
    public final int gTdBool;
    public final int gTdChar;
    public final int gTdBoxByte;
    public final int gTdBoxShort;
    public final int gTdBoxInt;
    public final int gTdBoxLong;
    public final int gTdBoxFloat16;
    public final int gTdBoxBFloat16;
    public final int gTdBoxFloat;
    public final int gTdBoxDouble;
    public final int gTdBoxBool;
    public final int gTdBoxChar;
    public final int gTdAny;
    public final int gTdString;

    private record TdInitSpec(int globalIdx, int kind, int id, int nameStrGlobalIdx) {}

    private final WasmModule.FuncDef fnInitArrayTypesDef;
    public final int fnInitArrayTypes;
    private final List<TdInitSpec> tdInitSpecs;
    private final WasmArrayTypeDescGen typeDescs;
    private final WasmBulkArrayOpsGen bulkOps;
    private final WasmArrayStructOpsGen structOps;

    public WasmArrayOpsGen(
            WasmModule mod, WasmTypeSystem ts, WasmRuntimeGen rt, WasmRuntimeOpsGen ops) {
        this(mod, ts, rt, ops, -1);
    }

    public WasmArrayOpsGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmRuntimeOpsGen ops,
            int fnIsOpenCoreElem) {
        this.ts = ts;
        this.rt = rt;
        this.ops = ops;
        this.typeDescs = new WasmArrayTypeDescGen(this, ts, rt, fnIsOpenCoreElem);
        this.bulkOps = new WasmBulkArrayOpsGen(this, mod, ts);
        this.structOps = new WasmArrayStructOpsGen(this, mod, ts, rt);

        WasmValType refTdNull = WasmValType.refNull(ts.typeDescType);
        this.gTdByte = mod.addGlobal("TD_byte", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdShort = mod.addGlobal("TD_short", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdInt = mod.addGlobal("TD_int", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdLong = mod.addGlobal("TD_long", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdFloat16 =
                mod.addGlobal("TD_float16", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdBFloat16 =
                mod.addGlobal("TD_bfloat16", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdFloat = mod.addGlobal("TD_float", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdDouble =
                mod.addGlobal("TD_double", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdBool = mod.addGlobal("TD_bool", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdChar = mod.addGlobal("TD_char", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdBoxByte =
                mod.addGlobal("TD_box_byte", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdBoxShort =
                mod.addGlobal("TD_box_short", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdBoxInt =
                mod.addGlobal("TD_box_int", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdBoxLong =
                mod.addGlobal("TD_box_long", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdBoxFloat16 =
                mod.addGlobal("TD_box_float16", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdBoxBFloat16 =
                mod.addGlobal("TD_box_bfloat16", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdBoxFloat =
                mod.addGlobal("TD_box_float", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdBoxDouble =
                mod.addGlobal("TD_box_double", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdBoxBool =
                mod.addGlobal("TD_box_bool", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdBoxChar =
                mod.addGlobal("TD_box_char", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdAny = mod.addGlobal("TD_any", refTdNull, true, ts.defaultConstExpr(refTdNull));
        this.gTdString =
                mod.addGlobal("TD_string", refTdNull, true, ts.defaultConstExpr(refTdNull));

        this.fnInitArrayTypesDef =
                mod.addFunction("init_array_types", ts.internFuncType(List.of(), List.of()));
        this.fnInitArrayTypes = fnInitArrayTypesDef.funcIndex();
        this.tdInitSpecs =
                List.of(
                        tdSpec(gTdByte, 1, 0, "array of byte"),
                        tdSpec(gTdShort, 1, 1, "array of short"),
                        tdSpec(gTdInt, 1, 2, "array of int"),
                        tdSpec(gTdLong, 1, 3, "array of long"),
                        tdSpec(gTdFloat, 1, 4, "array of float"),
                        tdSpec(gTdDouble, 1, 5, "array of double"),
                        tdSpec(gTdBool, 1, 6, "array of bool"),
                        tdSpec(gTdChar, 1, 7, "array of char"),
                        tdSpec(gTdFloat16, 1, 8, "array of float16"),
                        tdSpec(gTdBFloat16, 1, 9, "array of bfloat16"),
                        tdSpec(gTdBoxByte, 6, 0, "array of byte?"),
                        tdSpec(gTdBoxShort, 6, 1, "array of short?"),
                        tdSpec(gTdBoxInt, 6, 2, "array of int?"),
                        tdSpec(gTdBoxLong, 6, 3, "array of long?"),
                        tdSpec(gTdBoxFloat, 6, 4, "array of float?"),
                        tdSpec(gTdBoxDouble, 6, 5, "array of double?"),
                        tdSpec(gTdBoxBool, 6, 6, "array of bool?"),
                        tdSpec(gTdBoxChar, 6, 7, "array of char?"),
                        tdSpec(gTdBoxFloat16, 6, 8, "array of float16?"),
                        tdSpec(gTdBoxBFloat16, 6, 9, "array of bfloat16?"),
                        tdSpec(gTdAny, 0, 0, "array of any"),
                        tdSpec(gTdString, 2, 8, "array of string"));

        WasmValType refArrBase = WasmValType.ref(ts.arrayBaseType);
        WasmValType refAnyNull = ts.anyRef();
        WasmValType refStr = WasmValType.ref(ts.stringType);
        WasmValType refTd = WasmValType.ref(ts.typeDescType);

        WasmModule.FuncDef dNeg =
                mod.addFunction(
                        "arr_check_neg",
                        ts.internFuncType(
                                List.of(WasmValType.I32, WasmValType.I32),
                                List.of(WasmValType.I32)),
                        List.of("n", "line"));
        WasmModule.FuncDef dBounds =
                mod.addFunction(
                        "arr_check_bounds",
                        ts.internFuncType(
                                List.of(WasmValType.I32, WasmValType.I32, WasmValType.I32),
                                List.of()),
                        List.of("idx", "len", "line"));
        WasmModule.FuncDef dTdSub =
                mod.addFunction(
                        "arr_td_subtype",
                        ts.internFuncType(List.of(refTd, refTd), List.of(WasmValType.I32)),
                        List.of("actual", "expected"));
        WasmModule.FuncDef dCheckStore =
                mod.addFunction(
                        "arr_check_ref_store",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(ts.refArrayType),
                                        refAnyNull,
                                        WasmValType.I32),
                                List.of()),
                        List.of("arr", "val", "line"));
        WasmModule.FuncDef dSize =
                mod.addFunction(
                        "arr_size",
                        ts.internFuncType(List.of(refArrBase), List.of(WasmValType.I32)),
                        List.of("a"));
        WasmModule.FuncDef dGet =
                mod.addFunction(
                        "arr_get_boxed",
                        ts.internFuncType(
                                List.of(refArrBase, WasmValType.I32, WasmValType.I32),
                                List.of(refAnyNull)),
                        List.of("a", "i", "line"));
        WasmModule.FuncDef dSet =
                mod.addFunction(
                        "arr_set_boxed",
                        ts.internFuncType(
                                List.of(refArrBase, WasmValType.I32, refAnyNull, WasmValType.I32),
                                List.of(refAnyNull)),
                        List.of("a", "i", "v", "line"));
        WasmModule.FuncDef dEq =
                mod.addFunction(
                        "arr_deep_equals",
                        ts.internFuncType(
                                List.of(refArrBase, refArrBase), List.of(WasmValType.I32)),
                        List.of("a", "b"));
        WasmModule.FuncDef dHash =
                mod.addFunction(
                        "arr_deep_hash",
                        ts.internFuncType(List.of(refArrBase), List.of(WasmValType.I32)),
                        List.of("a"));
        WasmModule.FuncDef dFmt =
                mod.addFunction(
                        "arr_format",
                        ts.internFuncType(List.of(refArrBase), List.of(refStr)),
                        List.of("a"));
        WasmModule.FuncDef dContains =
                mod.addFunction(
                        "arr_contains",
                        ts.internFuncType(
                                List.of(refArrBase, refAnyNull), List.of(WasmValType.I32)),
                        List.of("a", "v"));
        WasmModule.FuncDef dSlice =
                mod.addFunction(
                        "arr_slice",
                        ts.internFuncType(
                                List.of(refArrBase, WasmValType.I32), List.of(refArrBase)),
                        List.of("a", "from"));

        this.fnCheckNegSize = dNeg.funcIndex();
        this.fnCheckBounds = dBounds.funcIndex();
        this.fnTdSubtype = dTdSub.funcIndex();
        this.fnTdSubtypeDef = dTdSub;
        this.fnCheckRefStore = dCheckStore.funcIndex();
        this.fnArraySize = dSize.funcIndex();
        this.fnArrayGetBoxed = dGet.funcIndex();
        this.fnArraySetBoxed = dSet.funcIndex();
        this.fnArrayDeepEquals = dEq.funcIndex();
        this.fnArrayDeepHash = dHash.funcIndex();
        this.fnArrayFormat = dFmt.funcIndex();
        this.fnArrayContains = dContains.funcIndex();
        this.fnArraySlice = dSlice.funcIndex();

        emitCheckNeg(dNeg);
        emitCheckBounds(dBounds);
        emitCheckRefStore(dCheckStore);
        emitArraySize(dSize);
        emitArrayGetBoxed(dGet);
        emitArraySetBoxed(dSet);
        structOps.emitArrayDeepEquals(dEq);
        structOps.emitArrayDeepHash(dHash);
        structOps.emitArrayFormat(dFmt);
        structOps.emitArrayContains(dContains);
        structOps.emitArraySlice(dSlice);
    }

    private TdInitSpec tdSpec(int globalIdx, int kind, int id, String name) {
        return new TdInitSpec(globalIdx, kind, id, rt.internString(name));
    }

    /**
     * Emits {@code init_array_types} for only the {@code TD_*} globals actually read by reachable
     * code ({@code BIP073-D11}).
     */
    public void finalizeInitArrayTypes(Set<Integer> liveGlobals) {
        WasmCodeBuilder c = fnInitArrayTypesDef.code();
        for (TdInitSpec spec : tdInitSpecs) {
            if (liveGlobals != null && !liveGlobals.contains(spec.globalIdx())) {
                continue;
            }
            c.i32Const(spec.kind()).i32Const(spec.id()).refNull(ts.typeDescType);
            rt.emitStringGlobal(c, spec.nameStrGlobalIdx());
            c.structNew(ts.typeDescType).globalSet(spec.globalIdx());
        }
    }

    public boolean isInitArrayTypesEmpty() {
        return fnInitArrayTypesDef.code().isEmpty();
    }

    void emitUnboxedElemNotEqualAt(
            WasmCodeBuilder c, PrimitiveKind k, int bt, int aArr, int aIdx, int bArr, int bIdx) {
        structOps.emitUnboxedElemNotEqualAt(c, k, bt, aArr, aIdx, bArr, bIdx);
    }

    public int wrapperTypeFor(PrimitiveKind k) {
        if (k == null || !k.isPrimitive()) {
            return ts.refArrayType;
        }
        return switch (k) {
            case BYTE -> ts.byteArrayType;
            case SHORT -> ts.shortArrayType;
            case INT -> ts.intArrayType;
            case LONG -> ts.longArrayType;
            case FLOAT16 -> ts.float16ArrayType;
            case BFLOAT16 -> ts.bfloat16ArrayType;
            case FLOAT -> ts.floatArrayType;
            case DOUBLE -> ts.doubleArrayType;
            case BOOL -> ts.boolArrayType;
            case CHAR -> ts.charArrayType;
            case NONE -> ts.refArrayType;
        };
    }

    public int backingArrTypeFor(PrimitiveKind k) {
        if (k == null || !k.isPrimitive()) {
            return ts.anyArrType;
        }
        return switch (k) {
            case BYTE, BOOL -> ts.i8ArrType;
            case SHORT, FLOAT16, BFLOAT16 -> ts.i16ArrType;
            case INT -> ts.i32ArrType;
            case LONG -> ts.i64ArrType;
            case FLOAT -> ts.f32ArrType;
            case DOUBLE -> ts.f64ArrType;
            case CHAR -> ts.charArrType;
            case NONE -> ts.anyArrType;
        };
    }

    public int primTypeDescGlobal(PrimitiveKind k) {
        if (k == null || !k.isPrimitive()) {
            return gTdAny;
        }
        return switch (k) {
            case BYTE -> gTdByte;
            case SHORT -> gTdShort;
            case INT -> gTdInt;
            case LONG -> gTdLong;
            case FLOAT16 -> gTdFloat16;
            case BFLOAT16 -> gTdBFloat16;
            case FLOAT -> gTdFloat;
            case DOUBLE -> gTdDouble;
            case BOOL -> gTdBool;
            case CHAR -> gTdChar;
            case NONE -> gTdAny;
        };
    }

    public int boxedPrimTypeDescGlobal(PrimitiveKind k) {
        if (k == null || !k.isPrimitive()) {
            return gTdAny;
        }
        return switch (k) {
            case BYTE -> gTdBoxByte;
            case SHORT -> gTdBoxShort;
            case INT -> gTdBoxInt;
            case LONG -> gTdBoxLong;
            case FLOAT16 -> gTdBoxFloat16;
            case BFLOAT16 -> gTdBoxBFloat16;
            case FLOAT -> gTdBoxFloat;
            case DOUBLE -> gTdBoxDouble;
            case BOOL -> gTdBoxBool;
            case CHAR -> gTdBoxChar;
            case NONE -> gTdAny;
        };
    }

    // ---------------------------------------------------------------- runtime helpers

    private void emitCheckNeg(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).i32Const(0).op(WasmInstr.SimpleOp.I32_LT_S).if_();
        rt.emitStringLit(c, "java.lang.NegativeArraySizeException: ");
        c.localGet(0)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .localGet(1)
                .call(rt.fnThrowJavaRuntime)
                .unreachable()
                .end();
        c.localGet(0);
    }

    private void emitCheckBounds(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        // Unsigned comparison checks (idx < 0 || idx >= len) in one instruction (len >= 0).
        c.localGet(0).localGet(1).op(WasmInstr.SimpleOp.I32_GE_U).if_();
        rt.emitStringLit(c, "java.lang.ArrayIndexOutOfBoundsException: Index ");
        c.localGet(0).call(rt.fnIntToStr).call(rt.fnStrConcat);
        rt.emitStringLit(c, " out of bounds for length ");
        c.call(rt.fnStrConcat)
                .localGet(1)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .localGet(2)
                .call(rt.fnThrowJavaRuntime)
                .unreachable()
                .end();
    }

    public void emitTdSubtypeBody(WasmObjectSystem objects) {
        WasmCodeBuilder c = fnTdSubtypeDef.code();
        // params: 0=actual ($TypeDesc), 1=expected ($TypeDesc) -> i32
        int ak = fnTdSubtypeDef.addLocal("ak", WasmValType.I32, 2);
        int ek = fnTdSubtypeDef.addLocal("ek", WasmValType.I32, 2);
        int aid = fnTdSubtypeDef.addLocal("aid", WasmValType.I32, 2);
        int eid = fnTdSubtypeDef.addLocal("eid", WasmValType.I32, 2);
        c.localGet(0).structGet(ts.typeDescType, 0).localSet(ak);
        // expected == TD_any (Object[]): every reference array matches, unboxed primitive arrays
        // (kind == 1) do not
        c.localGet(1)
                .structGet(ts.typeDescType, 0)
                .localTee(ek)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(ak)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_NE)
                .return_()
                .end();
        // Both nested arrays (kind == 5): recurse on elem TypeDesc
        c.localGet(ak)
                .i32Const(5)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(ek)
                .i32Const(5)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .structGet(ts.typeDescType, 2)
                .refAsNonNull()
                .localGet(1)
                .structGet(ts.typeDescType, 2)
                .refAsNonNull()
                .call(fnTdSubtype)
                .return_()
                .end();
        c.localGet(0).structGet(ts.typeDescType, 1).localSet(aid);
        c.localGet(1).structGet(ts.typeDescType, 1).localSet(eid);
        // Same kind and same id
        c.localGet(ak)
                .localGet(ek)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(aid)
                .localGet(eid)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .i32Const(1)
                .return_()
                .end();
        // Class (kind == 3) implementing Interface (kind == 4)
        if (!objects.allClasses().isEmpty() && !objects.allIfaces().isEmpty()) {
            c.localGet(ak)
                    .i32Const(3)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .localGet(ek)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .if_();
            for (WasmObjectSystem.ClassInfo ci : objects.allClasses()) {
                if (ci.implementedIfaces.isEmpty()) continue;
                c.localGet(aid).i32Const(ci.classId).op(WasmInstr.SimpleOp.I32_EQ).if_();
                for (WasmObjectSystem.IfaceInfo ii : ci.implementedIfaces) {
                    c.localGet(eid)
                            .i32Const(ii.ifaceIdx)
                            .op(WasmInstr.SimpleOp.I32_EQ)
                            .if_()
                            .i32Const(1)
                            .return_()
                            .end();
                }
                c.i32Const(0).return_().end();
            }
            c.i32Const(0).return_().end();
        }
        // Sub-interface (kind == 4) extending Super-interface (kind == 4)
        if (!objects.allIfaces().isEmpty()) {
            c.localGet(ak)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .localGet(ek)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .if_();
            for (WasmObjectSystem.IfaceInfo sub : objects.allIfaces()) {
                if (sub.allSuperIfaceIds.size() <= 1) continue;
                c.localGet(aid).i32Const(sub.ifaceIdx).op(WasmInstr.SimpleOp.I32_EQ).if_();
                for (String supId : sub.allSuperIfaceIds) {
                    WasmObjectSystem.IfaceInfo sup = objects.ifaceByTypeId(supId);
                    if (sup != null && sup.ifaceIdx != sub.ifaceIdx) {
                        c.localGet(eid)
                                .i32Const(sup.ifaceIdx)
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
        if (objects.linker().openCollections().hasAny()) {
            typeDescs.emitOpenCoreJavaSubtypes(c, objects, ak, ek, aid, eid);
        }
        typeDescs.emitCoreJavaSubtypes(c, ak, ek, aid, eid);
        c.i32Const(0);
    }

    private void emitCheckRefStore(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        // params: 0=arr ($RefArray), 1=val (any?), 2=line (i32)
        // Dispatch kind via br_table with immediate early returns (BIP073-D4).
        int td = fn.addLocal("td", WasmValType.ref(ts.typeDescType), 3);
        int vt = fn.addLocal("vt", WasmValType.ref(ts.vtableType), 3);
        int kind = fn.addLocal("kind", WasmValType.I32, 3);
        int id = fn.addLocal("id", WasmValType.I32, 3);
        int ok = fn.addLocal("ok", WasmValType.I32, 3);
        c.localGet(1).refIsNull().if_().return_().end();
        c.localGet(0)
                .structGet(ts.arrayBaseType, 0)
                .localTee(td)
                .structGet(ts.typeDescType, 0)
                .localTee(kind)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .return_()
                .end();
        c.localGet(kind).i32Const(8).op(WasmInstr.SimpleOp.I32_GE_U).if_().return_().end();
        c.localGet(td).structGet(ts.typeDescType, 1).localSet(id);

        // Nested blocks for br_table over kind:
        // 0->ok(ret), 1/6->box, 2->str, 3->cls, 4->iface, 5->arr, 7->coreJava, default->ok(ret)
        c.block(); // depth 6 from inner: $throw
        c.block(); // depth 5: $k7 (core Java)
        c.block(); // depth 4: $k5 (nested array)
        c.block(); // depth 3: $k4 (Babble interface)
        c.block(); // depth 2: $k3 (Babble class)
        c.block(); // depth 1: $k2 (string)
        c.block(); // depth 0: $k1_6 (boxed primitive)
        c.localGet(kind);
        c.brTable(List.of(6, 0, 1, 2, 3, 4, 0, 5), 6);
        // Unknown kind / kind==0 falls through to return
        c.end(); // $k1_6: boxed nullable primitive (id 0..7)
        {
            int[] boxTypes = {
                ts.boxByteType,
                ts.boxShortType,
                ts.boxIntType,
                ts.boxLongType,
                ts.boxFloatType,
                ts.boxDoubleType,
                ts.boxBoolType,
                ts.boxCharType,
                ts.boxFloat16Type,
                ts.boxBFloat16Type
            };
            // br_table over id 0..9; out of range breaks to $throw (label 10 from inner)
            c.block(); // fail -> $throw
            for (int b = boxTypes.length - 1; b >= 0; b--) {
                c.block();
            }
            c.localGet(id);
            c.brTable(List.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), 10);
            for (int b = 0; b < boxTypes.length; b++) {
                c.end();
                c.localGet(1).refTest(boxTypes[b]).if_().return_().end();
                c.br(boxTypes.length - 1 - b);
            }
            c.end(); // fail
            c.br(5); // -> $throw
        }
        c.end(); // $k2: string
        c.localGet(1).refTest(ts.stringType).if_().return_().end();
        c.br(4); // -> $throw
        c.end(); // $k3: Babble class (exact classId)
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(1)
                .brOnCastFail(0, true, false, ts.anyType, ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 0)
                .localGet(id)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .return_()
                .end()
                .br(4) // -> $throw
                .end()
                .drop();
        c.br(3); // -> $throw
        c.end(); // $k4: Babble interface (bitset)
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(1)
                .brOnCastFail(0, true, false, ts.anyType, ts.objectType)
                .structGet(ts.objectType, 0)
                .localSet(vt)
                .localGet(id)
                .i32Const(64)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_(WasmValType.I32)
                .localGet(vt)
                .structGet(ts.vtableType, 2)
                .i64Const(1L)
                .localGet(id)
                .op(WasmInstr.SimpleOp.I64_EXTEND_I32_U)
                .op(WasmInstr.SimpleOp.I64_SHL)
                .op(WasmInstr.SimpleOp.I64_AND)
                .i64Const(0L)
                .op(WasmInstr.SimpleOp.I64_NE)
                .else_()
                .localGet(vt)
                .structGet(ts.vtableType, 3)
                .refAsNonNull()
                .localGet(id)
                .i32Const(64)
                .op(WasmInstr.SimpleOp.I32_DIV_U)
                .arrayGet(ts.i64ConstArrType)
                .i64Const(1L)
                .localGet(id)
                .i32Const(63)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I64_EXTEND_I32_U)
                .op(WasmInstr.SimpleOp.I64_SHL)
                .op(WasmInstr.SimpleOp.I64_AND)
                .i64Const(0L)
                .op(WasmInstr.SimpleOp.I64_NE)
                .end()
                .if_()
                .return_()
                .end()
                .br(3) // -> $throw
                .end()
                .drop();
        c.br(2); // -> $throw
        c.end(); // $k5: nested array (covariant TypeDesc subtype check)
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(1)
                .brOnCastFail(0, true, false, ts.anyType, ts.arrayBaseType)
                .structGet(ts.arrayBaseType, 0)
                .localGet(td)
                .structGet(ts.typeDescType, 2)
                .refAsNonNull()
                .call(fnTdSubtype)
                .if_()
                .return_()
                .end()
                .br(2) // -> $throw
                .end()
                .drop();
        c.br(1); // -> $throw
        c.end(); // $k7: core Java ref
        c.i32Const(0).localSet(ok);
        typeDescs.emitCheckCoreJavaRefStore(c, kind, id, ok);
        c.localGet(ok).if_().return_().end();
        c.end(); // $throw

        rt.emitStringLit(c, "java.lang.ArrayStoreException: ");
        c.localGet(1)
                .call(ops.fnDescribeType)
                .call(rt.fnStrConcat)
                .localGet(2)
                .call(rt.fnThrowJavaRuntime)
                .unreachable();
    }

    private void emitArraySize(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        PrimitiveKind[] kinds = {
            PrimitiveKind.INT,
            PrimitiveKind.DOUBLE,
            PrimitiveKind.NONE,
            PrimitiveKind.LONG,
            PrimitiveKind.FLOAT,
            PrimitiveKind.FLOAT16,
            PrimitiveKind.BFLOAT16,
            PrimitiveKind.BOOL,
            PrimitiveKind.BYTE,
            PrimitiveKind.SHORT,
            PrimitiveKind.CHAR
        };
        for (PrimitiveKind k : kinds) {
            int wt = wrapperTypeFor(k);
            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(0)
                    .brOnCastFail(0, false, false, ts.arrayBaseType, wt)
                    .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .arrayLen()
                    .return_()
                    .end()
                    .drop();
        }
        c.i32Const(0);
    }

    private void emitArrayGetBoxed(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        // Single-dispatch via br_on_cast_fail with bounds check folded into each arm (BIP073-D4).
        PrimitiveKind[] kinds = {
            PrimitiveKind.NONE,
            PrimitiveKind.INT,
            PrimitiveKind.DOUBLE,
            PrimitiveKind.LONG,
            PrimitiveKind.FLOAT,
            PrimitiveKind.FLOAT16,
            PrimitiveKind.BFLOAT16,
            PrimitiveKind.BOOL,
            PrimitiveKind.BYTE,
            PrimitiveKind.SHORT,
            PrimitiveKind.CHAR
        };
        for (PrimitiveKind k : kinds) {
            int wt = wrapperTypeFor(k);
            int bt = backingArrTypeFor(k);
            int arr = fn.addLocal("arr_" + k.name(), WasmValType.ref(bt), 3);
            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(0)
                    .brOnCastFail(0, false, false, ts.arrayBaseType, wt)
                    .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localSet(arr)
                    .localGet(1)
                    .localGet(arr)
                    .arrayLen()
                    .localGet(2)
                    .call(fnCheckBounds)
                    .localGet(arr)
                    .localGet(1);
            emitBackingArrayGet(c, k, bt);
            if (k.isPrimitive()) {
                c.call(rt.boxFuncFor(k));
            }
            c.return_().end().drop();
        }
        c.refNull(ts.anyType);
    }

    private void emitArraySetBoxed(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        // Single-dispatch via br_on_cast_fail with bounds check folded into each arm (BIP073-D4).
        {
            int rw = fn.addLocal("rw", WasmValType.ref(ts.refArrayType), 4);
            int arr = fn.addLocal("arr_REF", WasmValType.ref(ts.anyArrType), 4);
            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(0)
                    .brOnCastFail(0, false, false, ts.arrayBaseType, ts.refArrayType)
                    .localTee(rw)
                    .structGet(ts.refArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localSet(arr)
                    .localGet(1)
                    .localGet(arr)
                    .arrayLen()
                    .localGet(3)
                    .call(fnCheckBounds)
                    .localGet(rw)
                    .localGet(2)
                    .localGet(3)
                    .call(fnCheckRefStore)
                    .localGet(arr)
                    .localGet(1)
                    .localGet(2)
                    .arraySet(ts.anyArrType)
                    .refNull(ts.anyType)
                    .return_()
                    .end()
                    .drop();
        }
        PrimitiveKind[] primKinds = {
            PrimitiveKind.INT,
            PrimitiveKind.DOUBLE,
            PrimitiveKind.LONG,
            PrimitiveKind.FLOAT,
            PrimitiveKind.FLOAT16,
            PrimitiveKind.BFLOAT16,
            PrimitiveKind.BOOL,
            PrimitiveKind.BYTE,
            PrimitiveKind.SHORT,
            PrimitiveKind.CHAR
        };
        for (PrimitiveKind k : primKinds) {
            int wt = wrapperTypeFor(k);
            int bt = backingArrTypeFor(k);
            int arr = fn.addLocal("arr_" + k.name(), WasmValType.ref(bt), 4);
            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(0)
                    .brOnCastFail(0, false, false, ts.arrayBaseType, wt)
                    .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localSet(arr)
                    .localGet(1)
                    .localGet(arr)
                    .arrayLen()
                    .localGet(3)
                    .call(fnCheckBounds)
                    .localGet(arr)
                    .localGet(1)
                    .localGet(2)
                    .localGet(3)
                    .call(rt.unboxFuncFor(k))
                    .arraySet(bt)
                    .refNull(ts.anyType)
                    .return_()
                    .end()
                    .drop();
        }
        c.refNull(ts.anyType);
    }

    // ---------------------------------------------------------------- HIR emission: ArrayCreate &
    // ArrayOp

    public void emitArrayCreate(
            WasmFuncEmitter fe, HirExpr.Intrinsic in, HirIntrinsic.ArrayCreate ac) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = in.meta().line();
        PrimitiveKind ek = ac.elemKind();
        int wrapType = wrapperTypeFor(ek);
        int backingType = backingArrTypeFor(ek);

        switch (ac.kind()) {
            case SIZE -> {
                emitTypeDesc(fe, c, ek, ac.elementType());
                c.i32Const(0);
                HirExpr sizeExpr = in.args().get(0);
                fe.emitAs(sizeExpr, PrimitiveKind.INT);
                if (!WasmFuncEmitter.isProvenNonNegativeScalar(sizeExpr)) {
                    c.i32Const(line).call(fnCheckNegSize);
                }
                c.arrayNewDefault(backingType).structNew(wrapType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SIZE_INIT -> {
                int lenLocal = ctx.newLocal("$initLen", WasmValType.I32);
                int valLocal = ctx.newLocal("$initVal", ts.valTypeFor(ek));
                HirExpr sizeExpr = in.args().get(0);
                fe.emitAs(sizeExpr, PrimitiveKind.INT);
                c.localSet(lenLocal);
                fe.emitAs(in.args().get(1), ek);
                c.localSet(valLocal);
                emitTypeDesc(fe, c, ek, ac.elementType());
                c.i32Const(0);
                c.localGet(valLocal);
                c.localGet(lenLocal);
                if (!WasmFuncEmitter.isProvenNonNegativeScalar(sizeExpr)) {
                    c.i32Const(line).call(fnCheckNegSize);
                }
                c.arrayNew(backingType).structNew(wrapType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SIZE_FN ->
                    throw new IllegalStateException(
                            "SIZE_FN must be lowered in HirBulkCallLowerer");
            case OF -> {
                int n = in.args().size();
                int[] elemLocals = new int[n];
                for (int i = 0; i < n; i++) {
                    fe.emitAs(in.args().get(i), ek);
                    elemLocals[i] = ctx.newLocal("$ae" + i, ts.valTypeFor(ek));
                    c.localSet(elemLocals[i]);
                }
                emitTypeDesc(fe, c, ek, ac.elementType());
                c.i32Const(0);
                for (int i = 0; i < n; i++) {
                    c.localGet(elemLocals[i]);
                }
                c.arrayNewFixed(backingType, n).structNew(wrapType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FROM -> {
                // Copy from $ArrayBase, $List, $Set, or any Babble Iterable
                fe.emitBoxed(in.args().get(0));
                int src = ctx.newLocal("$fromSrc", ts.anyRef());
                int len = ctx.newLocal("$fromLen", WasmValType.I32);
                int dst = ctx.newLocal("$fromDst", WasmValType.refNull(backingType));
                int dstWrap = ctx.newLocal("$fromWrap", WasmValType.refNull(wrapType));
                int idx = ctx.newLocal("$fromI", WasmValType.I32);
                int elem = ctx.newLocal("$fromElem", ts.anyRef());
                int srcArr = ctx.newLocal("$fromArr", WasmValType.refNull(ts.anyArrType));
                c.localSet(src);

                // Reject null source
                c.localGet(src).refIsNull().if_();
                ctx.pushBlock("arr_from_null");
                rt.emitStringLit(c, "NullPointerException: Cannot copy array from null");
                c.i32Const(line).call(rt.fnThrowMsg).unreachable();
                ctx.popBlock();
                c.end();

                int boxedTargetRank = -1;
                if (ek == PrimitiveKind.NONE
                        && ac.elementType() instanceof HirArrayElementType.BoxedPrimitive bp) {
                    boxedTargetRank =
                            switch (bp.kind()) {
                                case BYTE -> 0;
                                case SHORT -> 1;
                                case INT -> 2;
                                case LONG -> 3;
                                case FLOAT -> 4;
                                case DOUBLE -> 5;
                                default -> -1;
                            };
                }

                // Fast path 1: same-wrapper array.copy (BIP073-D1)
                int fromDone = ctx.pushBlock("arr_from_done");
                c.block();
                if (ek.isPrimitive()) {
                    c.localGet(src).refTest(wrapType).if_();
                    int sameSrc = ctx.newLocal("$fromSame", WasmValType.ref(backingType));
                    c.localGet(src)
                            .refCast(wrapType)
                            .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localTee(sameSrc)
                            .arrayLen()
                            .localTee(len)
                            .arrayNewDefault(backingType)
                            .localSet(dst);
                    emitTypeDesc(fe, c, ek, ac.elementType());
                    c.i32Const(0)
                            .localGet(dst)
                            .refAsNonNull()
                            .structNew(wrapType)
                            .localSet(dstWrap);
                    c.localGet(len)
                            .if_()
                            .localGet(dst)
                            .refAsNonNull()
                            .i32Const(0)
                            .localGet(sameSrc)
                            .i32Const(0)
                            .localGet(len)
                            .arrayCopy(backingType, backingType)
                            .end()
                            .br(ctx.relDepth(fromDone) + 1)
                            .end();
                } else if (boxedTargetRank < 0) {
                    c.localGet(src).refTest(ts.refArrayType).if_();
                    int dstTd = ctx.newLocal("$fromTd", WasmValType.ref(ts.typeDescType));
                    emitTypeDesc(fe, c, ek, ac.elementType());
                    c.localSet(dstTd);
                    c.localGet(src)
                            .refCast(ts.arrayBaseType)
                            .structGet(ts.arrayBaseType, 0)
                            .localGet(dstTd)
                            .call(fnTdSubtype)
                            .if_();
                    int sameSrc = ctx.newLocal("$fromSameRef", WasmValType.ref(ts.anyArrType));
                    c.localGet(src)
                            .refCast(ts.refArrayType)
                            .structGet(ts.refArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localTee(sameSrc)
                            .arrayLen()
                            .localTee(len)
                            .arrayNewDefault(ts.anyArrType)
                            .localSet(dst);
                    c.localGet(dstTd)
                            .i32Const(0)
                            .localGet(dst)
                            .refAsNonNull()
                            .structNew(ts.refArrayType)
                            .localSet(dstWrap);
                    c.localGet(len)
                            .if_()
                            .localGet(dst)
                            .refAsNonNull()
                            .i32Const(0)
                            .localGet(sameSrc)
                            .i32Const(0)
                            .localGet(len)
                            .arrayCopy(ts.anyArrType, ts.anyArrType)
                            .end()
                            .br(ctx.relDepth(fromDone) + 2)
                            .end()
                            .end();
                }

                // Fast path 2: unboxed $IntRange / $LongRange without intermediate $List
                // (BIP073-D1)
                if (ek == PrimitiveKind.INT) {
                    c.localGet(src).refTest(ts.intRangeType).if_();
                    int ir = ctx.newLocal("$fromIR", WasmValType.ref(ts.intRangeType));
                    int rStart = ctx.newLocal("$frStart", WasmValType.I32);
                    int rEnd = ctx.newLocal("$frEnd", WasmValType.I32);
                    int rIncl = ctx.newLocal("$frIncl", WasmValType.I32);
                    int rStep = ctx.newLocal("$frStep", WasmValType.I32);
                    int rDesc = ctx.newLocal("$frDesc", WasmValType.I32);
                    int rLast = ctx.newLocal("$frLast", WasmValType.I32);
                    int rCur = ctx.newLocal("$frCur", WasmValType.I32);
                    int rDelta = ctx.newLocal("$frDelta", WasmValType.I32);
                    int rCnt64 = ctx.newLocal("$frCnt64", WasmValType.I64);
                    c.localGet(src)
                            .refCast(ts.intRangeType)
                            .localTee(ir)
                            .structGet(ts.intRangeType, 0)
                            .i32Const(WasmRangeOpsGen.KIND_CHAR)
                            .op(WasmInstr.SimpleOp.I32_NE)
                            .if_();
                    c.localGet(ir).structGet(ts.intRangeType, 1).localSet(rIncl);
                    c.localGet(ir).structGet(ts.intRangeType, 2).localSet(rStart);
                    c.localGet(ir).structGet(ts.intRangeType, 3).localSet(rEnd);
                    c.localGet(ir).structGet(ts.intRangeType, 4).localSet(rStep);
                    c.localGet(ir).structGet(ts.intRangeType, 5).localSet(rDesc);
                    // Empty range check: start > end || (!incl && start == end)
                    c.localGet(rStart)
                            .localGet(rEnd)
                            .op(WasmInstr.SimpleOp.I32_GT_S)
                            .localGet(rIncl)
                            .op(WasmInstr.SimpleOp.I32_EQZ)
                            .localGet(rStart)
                            .localGet(rEnd)
                            .op(WasmInstr.SimpleOp.I32_EQ)
                            .op(WasmInstr.SimpleOp.I32_AND)
                            .op(WasmInstr.SimpleOp.I32_OR)
                            .if_()
                            .i32Const(0)
                            .localSet(len)
                            .else_()
                            .localGet(rStart)
                            .localGet(rEnd)
                            .localGet(rIncl)
                            .localGet(rStep)
                            .call(fe.linker().ranges().fnLastInt)
                            .localTee(rLast)
                            .op(WasmInstr.SimpleOp.I64_EXTEND_I32_S)
                            .localGet(rStart)
                            .op(WasmInstr.SimpleOp.I64_EXTEND_I32_S)
                            .op(WasmInstr.SimpleOp.I64_SUB)
                            .localGet(rStep)
                            .op(WasmInstr.SimpleOp.I64_EXTEND_I32_U)
                            .op(WasmInstr.SimpleOp.I64_DIV_U)
                            .i64Const(1L)
                            .op(WasmInstr.SimpleOp.I64_ADD)
                            .localTee(rCnt64)
                            .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                            .localSet(len)
                            .end();
                    c.localGet(len).arrayNewDefault(backingType).localSet(dst);
                    emitTypeDesc(fe, c, ek, ac.elementType());
                    c.i32Const(0)
                            .localGet(dst)
                            .refAsNonNull()
                            .structNew(wrapType)
                            .localSet(dstWrap);
                    c.localGet(len)
                            .if_()
                            .localGet(rLast)
                            .localGet(rStart)
                            .localGet(rDesc)
                            .select()
                            .localSet(rCur)
                            .i32Const(0)
                            .localGet(rStep)
                            .op(WasmInstr.SimpleOp.I32_SUB)
                            .localGet(rStep)
                            .localGet(rDesc)
                            .select()
                            .localSet(rDelta)
                            .i32Const(0)
                            .localSet(idx)
                            .block()
                            .loop()
                            .localGet(idx)
                            .localGet(len)
                            .op(WasmInstr.SimpleOp.I32_GE_S)
                            .brIf(1)
                            .localGet(dst)
                            .refAsNonNull()
                            .localGet(idx)
                            .localGet(rCur)
                            .arraySet(backingType)
                            .localGet(rCur)
                            .localGet(rDelta)
                            .op(WasmInstr.SimpleOp.I32_ADD)
                            .localSet(rCur)
                            .localGet(idx)
                            .i32Const(1)
                            .op(WasmInstr.SimpleOp.I32_ADD)
                            .localSet(idx)
                            .br(0)
                            .end()
                            .end()
                            .end();
                    c.br(ctx.relDepth(fromDone) + 2).end().end();
                } else if (ek == PrimitiveKind.LONG) {
                    c.localGet(src).refTest(ts.longRangeType).if_();
                    int lr = ctx.newLocal("$fromLR", WasmValType.ref(ts.longRangeType));
                    int rStart = ctx.newLocal("$frStartL", WasmValType.I64);
                    int rEnd = ctx.newLocal("$frEndL", WasmValType.I64);
                    int rIncl = ctx.newLocal("$frInclL", WasmValType.I32);
                    int rStep = ctx.newLocal("$frStepL", WasmValType.I64);
                    int rDesc = ctx.newLocal("$frDescL", WasmValType.I32);
                    int rLast = ctx.newLocal("$frLastL", WasmValType.I64);
                    int rCur = ctx.newLocal("$frCurL", WasmValType.I64);
                    int rDelta = ctx.newLocal("$frDeltaL", WasmValType.I64);
                    c.localGet(src).refCast(ts.longRangeType).localSet(lr);
                    c.localGet(lr).structGet(ts.longRangeType, 1).localSet(rIncl);
                    c.localGet(lr).structGet(ts.longRangeType, 2).localSet(rStart);
                    c.localGet(lr).structGet(ts.longRangeType, 3).localSet(rEnd);
                    c.localGet(lr).structGet(ts.longRangeType, 4).localSet(rStep);
                    c.localGet(lr).structGet(ts.longRangeType, 5).localSet(rDesc);
                    c.localGet(rStart)
                            .localGet(rEnd)
                            .op(WasmInstr.SimpleOp.I64_GT_S)
                            .localGet(rIncl)
                            .op(WasmInstr.SimpleOp.I32_EQZ)
                            .localGet(rStart)
                            .localGet(rEnd)
                            .op(WasmInstr.SimpleOp.I64_EQ)
                            .op(WasmInstr.SimpleOp.I32_AND)
                            .op(WasmInstr.SimpleOp.I32_OR)
                            .if_()
                            .i32Const(0)
                            .localSet(len)
                            .else_()
                            .localGet(rStart)
                            .localGet(rEnd)
                            .localGet(rIncl)
                            .localGet(rStep)
                            .call(fe.linker().ranges().fnLastLong)
                            .localTee(rLast)
                            .localGet(rStart)
                            .op(WasmInstr.SimpleOp.I64_SUB)
                            .localGet(rStep)
                            .op(WasmInstr.SimpleOp.I64_DIV_U)
                            .i64Const(1L)
                            .op(WasmInstr.SimpleOp.I64_ADD)
                            .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                            .localSet(len)
                            .end();
                    c.localGet(len).arrayNewDefault(backingType).localSet(dst);
                    emitTypeDesc(fe, c, ek, ac.elementType());
                    c.i32Const(0)
                            .localGet(dst)
                            .refAsNonNull()
                            .structNew(wrapType)
                            .localSet(dstWrap);
                    c.localGet(len)
                            .if_()
                            .localGet(rLast)
                            .localGet(rStart)
                            .localGet(rDesc)
                            .select()
                            .localSet(rCur)
                            .i64Const(0L)
                            .localGet(rStep)
                            .op(WasmInstr.SimpleOp.I64_SUB)
                            .localGet(rStep)
                            .localGet(rDesc)
                            .select()
                            .localSet(rDelta)
                            .i32Const(0)
                            .localSet(idx)
                            .block()
                            .loop()
                            .localGet(idx)
                            .localGet(len)
                            .op(WasmInstr.SimpleOp.I32_GE_S)
                            .brIf(1)
                            .localGet(dst)
                            .refAsNonNull()
                            .localGet(idx)
                            .localGet(rCur)
                            .arraySet(backingType)
                            .localGet(rCur)
                            .localGet(rDelta)
                            .op(WasmInstr.SimpleOp.I64_ADD)
                            .localSet(rCur)
                            .localGet(idx)
                            .i32Const(1)
                            .op(WasmInstr.SimpleOp.I32_ADD)
                            .localSet(idx)
                            .br(0)
                            .end()
                            .end()
                            .end();
                    c.br(ctx.relDepth(fromDone) + 1).end();
                }

                c.localGet(src).refTest(ts.arrayBaseType).if_();
                ctx.pushBlock("arr_from_arr");
                c.localGet(src)
                        .refCast(ts.arrayBaseType)
                        .call(fnArraySize)
                        .localTee(len)
                        .arrayNewDefault(backingType)
                        .localSet(dst);
                emitTypeDesc(fe, c, ek, ac.elementType());
                c.i32Const(0).localGet(dst).refAsNonNull().structNew(wrapType).localSet(dstWrap);
                c.i32Const(0).localSet(idx);
                ctx.pushBlock("arr_from_loop");
                c.loop();
                c.localGet(idx).localGet(len).op(WasmInstr.SimpleOp.I32_LT_S).if_();
                ctx.pushBlock("arr_from_if");
                c.localGet(src)
                        .refCast(ts.arrayBaseType)
                        .localGet(idx)
                        .i32Const(line)
                        .call(fnArrayGetBoxed)
                        .localSet(elem);
                if (ek.isPrimitive()) {
                    c.localGet(dst)
                            .refAsNonNull()
                            .localGet(idx)
                            .localGet(elem)
                            .i32Const(line)
                            .call(rt.unboxFuncFor(ek))
                            .arraySet(backingType);
                } else {
                    if (boxedTargetRank >= 0) {
                        c.localGet(elem).refIsNull().op(WasmInstr.SimpleOp.I32_EQZ).if_();
                        c.localGet(elem)
                                .call(rt.fnNumRank)
                                .i32Const(0)
                                .op(WasmInstr.SimpleOp.I32_GE_S)
                                .if_()
                                .localGet(elem)
                                .i32Const(boxedTargetRank)
                                .call(rt.fnWidenNumeric)
                                .localSet(elem)
                                .end();
                        c.end();
                    }
                    c.localGet(dstWrap)
                            .refCast(ts.refArrayType)
                            .localGet(elem)
                            .i32Const(line)
                            .call(fnCheckRefStore);
                    c.localGet(dst)
                            .refAsNonNull()
                            .localGet(idx)
                            .localGet(elem)
                            .arraySet(backingType);
                }
                c.localGet(idx).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(idx).br(1);
                ctx.popBlock();
                c.end();
                ctx.popBlock();
                c.end();
                c.else_();
                // Convert $List / $Set / Babble Iterable into (srcArr, len)
                c.localGet(src)
                        .refTest(ts.listType)
                        .if_()
                        .localGet(src)
                        .refCast(ts.listType)
                        .call(fe.linker().collections().fnListSnapshot)
                        .localSet(srcArr)
                        .localGet(src)
                        .refCast(ts.listType)
                        .structGet(ts.listType, 1)
                        .localSet(len)
                        .else_()
                        .localGet(src)
                        .refTest(ts.setType)
                        .if_()
                        .localGet(src)
                        .refCast(ts.setType)
                        .call(fe.linker().collections().fnSetSync)
                        .structGet(ts.setType, 0)
                        .localSet(srcArr)
                        .localGet(src)
                        .refCast(ts.setType)
                        .structGet(ts.setType, 1)
                        .localSet(len)
                        .else_();
                // Materialize $RangeBase into a temporary $List
                c.localGet(src).refTest(ts.rangeBaseType).if_();
                int rIt = ctx.newLocal("$fromRIt", WasmValType.refNull(ts.rangeIterType));
                int rList = ctx.newLocal("$fromRL", WasmValType.refNull(ts.listType));
                c.i32Const(4).call(fe.linker().collections().fnListNew).localSet(rList);
                c.localGet(src)
                        .refCast(ts.rangeBaseType)
                        .i32Const(line)
                        .call(fe.linker().ranges().fnRangeIter)
                        .localSet(rIt);
                c.loop()
                        .localGet(rIt)
                        .refAsNonNull()
                        .call(fe.linker().ranges().fnRangeIterHasNext)
                        .if_()
                        .localGet(rList)
                        .refAsNonNull()
                        .localGet(rIt)
                        .refAsNonNull()
                        .i32Const(line)
                        .call(fe.linker().ranges().fnRangeIterNext)
                        .call(fe.linker().collections().fnListAdd)
                        .drop()
                        .br(1)
                        .end()
                        .end();
                c.localGet(rList)
                        .refAsNonNull()
                        .structGet(ts.listType, 0)
                        .localSet(srcArr)
                        .localGet(rList)
                        .refAsNonNull()
                        .structGet(ts.listType, 1)
                        .localSet(len);
                c.else_();
                c.localGet(src)
                        .refTest(ts.tupleType)
                        .if_()
                        .localGet(src)
                        .refCast(ts.tupleType)
                        .structGet(ts.tupleType, 0)
                        .localTee(srcArr)
                        .arrayLen()
                        .localSet(len);
                c.else_();
                // Only Babble objects (potential Iterables) are accepted here; reject
                // primitives/maps/etc.
                c.localGet(src).refTest(ts.objectType).op(WasmInstr.SimpleOp.I32_EQZ).if_();
                rt.emitStringLit(c, "Type error: expected iterable or array, got ");
                c.localGet(src)
                        .call(ops.fnDescribeType)
                        .call(rt.fnStrConcat)
                        .i32Const(line)
                        .call(rt.fnThrowMsg)
                        .unreachable()
                        .end();
                // Materialize Babble iterable into a temporary $List
                int tmpList = ctx.newLocal("$fromTmpL", WasmValType.refNull(ts.listType));
                c.i32Const(4)
                        .call(fe.linker().collections().fnListNew)
                        .localTee(tmpList)
                        .refAsNonNull()
                        .localGet(src)
                        .i32Const(line)
                        .call(fe.linker().collections().fnListAddAll)
                        .drop()
                        .localGet(tmpList)
                        .refAsNonNull()
                        .structGet(ts.listType, 0)
                        .localSet(srcArr)
                        .localGet(tmpList)
                        .refAsNonNull()
                        .structGet(ts.listType, 1)
                        .localSet(len);
                c.end().end().end().end();
                c.localGet(len).arrayNewDefault(backingType).localSet(dst);
                emitTypeDesc(fe, c, ek, ac.elementType());
                c.i32Const(0).localGet(dst).refAsNonNull().structNew(wrapType).localSet(dstWrap);
                c.i32Const(0).localSet(idx);
                ctx.pushBlock("arr_from_col_loop");
                c.loop();
                c.localGet(idx).localGet(len).op(WasmInstr.SimpleOp.I32_LT_S).if_();
                ctx.pushBlock("arr_from_col_if");
                c.localGet(srcArr)
                        .refAsNonNull()
                        .localGet(idx)
                        .arrayGet(ts.anyArrType)
                        .localSet(elem);
                if (ek.isPrimitive()) {
                    c.localGet(dst)
                            .refAsNonNull()
                            .localGet(idx)
                            .localGet(elem)
                            .i32Const(line)
                            .call(rt.unboxFuncFor(ek))
                            .arraySet(backingType);
                } else {
                    if (boxedTargetRank >= 0) {
                        c.localGet(elem).refIsNull().op(WasmInstr.SimpleOp.I32_EQZ).if_();
                        c.localGet(elem)
                                .call(rt.fnNumRank)
                                .i32Const(0)
                                .op(WasmInstr.SimpleOp.I32_GE_S)
                                .if_()
                                .localGet(elem)
                                .i32Const(boxedTargetRank)
                                .call(rt.fnWidenNumeric)
                                .localSet(elem)
                                .end();
                        c.end();
                    }
                    c.localGet(dstWrap)
                            .refCast(ts.refArrayType)
                            .localGet(elem)
                            .i32Const(line)
                            .call(fnCheckRefStore);
                    c.localGet(dst)
                            .refAsNonNull()
                            .localGet(idx)
                            .localGet(elem)
                            .arraySet(backingType);
                }
                c.localGet(idx).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(idx).br(1);
                ctx.popBlock();
                c.end();
                ctx.popBlock();
                c.end();
                ctx.popBlock();
                c.end(); // end if arrayBaseType
                ctx.popBlock();
                c.end(); // end arr_from_done

                c.localGet(dstWrap).refAsNonNull();
                ctx.stackKind = PrimitiveKind.NONE;
            }
        }
    }

    public void emitArrayOp(WasmFuncEmitter fe, HirExpr.Intrinsic in, HirIntrinsic.ArrayOp op) {
        if (WasmLinearArrayEmitter.tryEmitArrayOp(fe, in, op, this)) {
            return;
        }
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = in.meta().line();
        PrimitiveKind ek = op.elemKind();
        int wrapType = wrapperTypeFor(ek);
        int backingType = backingArrTypeFor(ek);

        switch (op.kind()) {
            case SIZE -> {
                fe.emitBoxed(in.receiver());
                c.refCast(wrapType).structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD).arrayLen();
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET -> {
                fe.emitBoxed(in.receiver());
                if (op.inBounds()) {
                    c.refCast(wrapType).structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD);
                    fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                    emitBackingArrayGet(c, ek, backingType);
                } else {
                    int arr = ctx.newLocal("$arr", WasmValType.refNull(backingType));
                    int idx = ctx.newLocal("$idx", WasmValType.I32);
                    c.refCast(wrapType)
                            .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localSet(arr);
                    fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                    c.localTee(idx)
                            .localGet(arr)
                            .refAsNonNull()
                            .arrayLen()
                            .i32Const(line)
                            .call(fnCheckBounds);
                    c.localGet(arr).refAsNonNull().localGet(idx);
                    emitBackingArrayGet(c, ek, backingType);
                }
                ctx.stackKind = ek;
            }
            case SET -> {
                fe.emitBoxed(in.receiver());
                int wrap = ctx.newLocal("$awrap", WasmValType.refNull(wrapType));
                int arr = ctx.newLocal("$arr", WasmValType.refNull(backingType));
                int idx = ctx.newLocal("$idx", WasmValType.I32);
                int val = ctx.newLocal("$val", ts.valTypeFor(ek));
                c.refCast(wrapType)
                        .localTee(wrap)
                        .structGet(wrapType, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .localSet(arr);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.localSet(idx);
                fe.emitAs(in.args().get(1), ek);
                c.localSet(val);
                if (!op.inBounds()) {
                    c.localGet(idx)
                            .localGet(arr)
                            .refAsNonNull()
                            .arrayLen()
                            .i32Const(line)
                            .call(fnCheckBounds);
                }
                if (ek == PrimitiveKind.NONE) {
                    c.localGet(wrap)
                            .refAsNonNull()
                            .localGet(val)
                            .i32Const(line)
                            .call(fnCheckRefStore);
                }
                c.localGet(arr).refAsNonNull().localGet(idx).localGet(val).arraySet(backingType);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case EQUALS -> {
                // Receiver is statically an array; dispatch directly to fnArrayDeepEquals
                // (BIP073-D1)
                int a = ctx.newLocal("$aeqA", ts.anyRef());
                int b = ctx.newLocal("$aeqB", ts.anyRef());
                fe.emitBoxed(in.receiver());
                c.localSet(a);
                fe.emitBoxed(in.args().get(0));
                c.localSet(b);
                c.localGet(a)
                        .localGet(b)
                        .refEq()
                        .if_(WasmValType.I32)
                        .i32Const(1)
                        .else_()
                        .localGet(a)
                        .refTest(ts.arrayBaseType)
                        .localGet(b)
                        .refTest(ts.arrayBaseType)
                        .op(WasmInstr.SimpleOp.I32_AND)
                        .if_(WasmValType.I32)
                        .localGet(a)
                        .refCast(ts.arrayBaseType)
                        .localGet(b)
                        .refCast(ts.arrayBaseType)
                        .call(fnArrayDeepEquals)
                        .else_()
                        .i32Const(0)
                        .end()
                        .end();
                ctx.stackKind = PrimitiveKind.BOOL;
            }
            case MISMATCH -> {
                structOps.emitArrayMismatch(fe, in, op);
            }
            case HASH_CODE -> {
                fe.emitBoxed(in.receiver());
                c.refCast(ts.arrayBaseType).call(fnArrayDeepHash);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case TO_STRING -> {
                fe.emitBoxed(in.receiver());
                c.refCast(ts.arrayBaseType).call(fnArrayFormat);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case COPY,
                    FILL,
                    FILL_ALL,
                    FILL_RANGE,
                    COPY_OF,
                    COPY_OF_STRICT,
                    COPY_TO,
                    GET_U8,
                    GET_I16_LE,
                    GET_I16_BE,
                    GET_U16_LE,
                    GET_U16_BE,
                    GET_I32_LE,
                    GET_I32_BE,
                    GET_I64_LE,
                    GET_I64_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    GET_F64_LE,
                    GET_F64_BE,
                    SET_I16_LE,
                    SET_I16_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F32_LE,
                    SET_F32_BE,
                    SET_F64_LE,
                    SET_F64_BE ->
                    bulkOps.emitBulkOrLeOp(fe, in, op);
        }
    }

    /**
     * Emits an {@code i32} (0 or 1) checking whether {@code valLocal} is an instance of the array
     * type described by JVM array descriptor {@code jvmArrayDesc} (e.g. {@code "[I"}, {@code
     * "[Ljava.lang.String;"}, {@code "[Ljava.lang.Integer;"}, {@code "[[I"}).
     */
    public void emitArrayTypeCheck(WasmFuncEmitter fe, int valLocal, String jvmArrayDesc) {
        WasmCodeBuilder c = fe.ctx().code;
        if (jvmArrayDesc == null || jvmArrayDesc.isEmpty() || !jvmArrayDesc.startsWith("[")) {
            c.localGet(valLocal).refTest(ts.arrayBaseType);
            return;
        }
        switch (jvmArrayDesc) {
            case "[B" -> {
                c.localGet(valLocal).refTest(ts.byteArrayType);
                return;
            }
            case "[S" -> {
                c.localGet(valLocal).refTest(ts.shortArrayType);
                return;
            }
            case "[I" -> {
                c.localGet(valLocal).refTest(ts.intArrayType);
                return;
            }
            case "[J" -> {
                c.localGet(valLocal).refTest(ts.longArrayType);
                return;
            }
            case "[F" -> {
                c.localGet(valLocal).refTest(ts.floatArrayType);
                return;
            }
            case "[D" -> {
                c.localGet(valLocal).refTest(ts.doubleArrayType);
                return;
            }
            case "[Z" -> {
                c.localGet(valLocal).refTest(ts.boolArrayType);
                return;
            }
            case "[C" -> {
                c.localGet(valLocal).refTest(ts.charArrayType);
                return;
            }
            case "[Ljava.lang.Object;" -> {
                c.localGet(valLocal).refTest(ts.refArrayType);
                return;
            }
            default -> {}
        }
        String elemDesc = jvmArrayDesc.substring(1);
        c.localGet(valLocal)
                .refTest(ts.refArrayType)
                .if_(WasmValType.I32)
                .localGet(valLocal)
                .refCast(ts.arrayBaseType)
                .structGet(ts.arrayBaseType, 0);
        emitTypeDescForJvmElemDesc(c, elemDesc);
        c.call(fnTdSubtype).else_();
        // Slices and rank-N arrays keep half-float elements in a packed backing array.
        switch (elemDesc) {
            case "Lorg.babblelang.runtime.jvm.Float16;" ->
                    c.localGet(valLocal).refTest(ts.float16ArrayType);
            case "Lorg.babblelang.runtime.jvm.BFloat16;" ->
                    c.localGet(valLocal).refTest(ts.bfloat16ArrayType);
            default -> c.i32Const(0);
        }
        c.end();
    }

    /**
     * Emits an {@code i32} (0 or 1) checking whether {@code valLocal} is an instance of a
     * Babble-element array type ({@code array of Foo}, {@code array of (array of Foo)}, etc.).
     */
    public void emitBabbleArrayTypeCheck(
            WasmFuncEmitter fe, int valLocal, String typeId, int dims) {
        typeDescs.emitBabbleArrayTypeCheck(fe, valLocal, typeId, dims);
    }

    private void emitTypeDescForJvmElemDesc(WasmCodeBuilder c, String elemDesc) {
        typeDescs.emitTypeDescForJvmElemDesc(c, elemDesc);
    }

    private void emitBackingArrayGet(WasmCodeBuilder c, PrimitiveKind ek, int backingType) {
        if (ek == PrimitiveKind.BYTE || ek == PrimitiveKind.SHORT) {
            c.arrayGetS(backingType);
        } else if (ek == PrimitiveKind.BOOL
                || ek == PrimitiveKind.CHAR
                || ek == PrimitiveKind.FLOAT16
                || ek == PrimitiveKind.BFLOAT16) {
            c.arrayGetU(backingType);
        } else {
            c.arrayGet(backingType);
        }
    }

    public void emitTypeDesc(
            WasmFuncEmitter fe, WasmCodeBuilder c, PrimitiveKind ek, HirArrayElementType elemType) {
        typeDescs.emitTypeDesc(fe, c, ek, elemType);
    }

    /** Allocates an array wrapper of {@code ek} and populates it directly from a {@code $List}. */
    public void emitArrayFromList(WasmFuncEmitter fe, int listLocal, PrimitiveKind ek, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int wrapType = wrapperTypeFor(ek);
        int backingType = backingArrTypeFor(ek);
        int len = ctx.newLocal("$afLen", WasmValType.I32);
        int srcArr = ctx.newLocal("$afSrc", WasmValType.ref(ts.anyArrType));
        int dstArr = ctx.newLocal("$afDst", WasmValType.ref(backingType));

        c.localGet(listLocal).structGet(ts.listType, 1).localSet(len);
        c.localGet(listLocal)
                .structGet(ts.listType, 2)
                .refIsNull()
                .if_(WasmValType.ref(ts.anyArrType))
                .localGet(listLocal)
                .structGet(ts.listType, 0)
                .else_()
                .localGet(listLocal)
                .call(fe.linker().collections().fnListSnapshot)
                .end()
                .localSet(srcArr);
        c.localGet(len).arrayNewDefault(backingType).localSet(dstArr);

        if (ek == PrimitiveKind.NONE) {
            c.localGet(len)
                    .if_()
                    .localGet(dstArr)
                    .i32Const(0)
                    .localGet(srcArr)
                    .i32Const(0)
                    .localGet(len)
                    .arrayCopy(ts.anyArrType, ts.anyArrType)
                    .end();
        } else {
            int i = ctx.newLocal("$afI", WasmValType.I32);
            c.i32Const(0).localSet(i);
            int brk = ctx.pushBlock("af_brk");
            c.block();
            int loop = ctx.pushBlock("af_loop");
            c.loop();
            c.localGet(i).localGet(len).op(WasmInstr.SimpleOp.I32_GE_S).brIf(ctx.relDepth(brk));
            c.localGet(dstArr)
                    .localGet(i)
                    .localGet(srcArr)
                    .localGet(i)
                    .arrayGet(ts.anyArrType)
                    .i32Const(line)
                    .call(rt.unboxFuncFor(ek))
                    .arraySet(backingType);
            c.localGet(i)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(ctx.relDepth(loop));
            ctx.popBlock();
            c.end();
            ctx.popBlock();
            c.end();
        }
        emitTypeDesc(fe, c, ek, null);
        c.i32Const(0).localGet(dstArr).structNew(wrapType);
    }
}
