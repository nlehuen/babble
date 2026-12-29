package org.babblelang.runtime.wasm;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Generates dynamic operator helpers, scalar conversions ({@code byte()}..{@code string()}), {@code
 * is <builtin>}, {@code classof}, and first-class built-in function singletons ({@code BIP025-I1}).
 */
public final class WasmRuntimeOpsGen {
    public static final int BUILTIN_BYTE = 0;
    public static final int BUILTIN_SHORT = 1;
    public static final int BUILTIN_INT = 2;
    public static final int BUILTIN_LONG = 3;
    public static final int BUILTIN_FLOAT = 4;
    public static final int BUILTIN_DOUBLE = 5;
    public static final int BUILTIN_BOOL = 6;
    public static final int BUILTIN_CHAR = 7;
    public static final int BUILTIN_STRING = 8;
    public static final int BUILTIN_ANY = 9;
    public static final int BUILTIN_EXCEPTION = 10;
    public static final int BUILTIN_LIST = 11;
    public static final int BUILTIN_SET = 12;
    public static final int BUILTIN_SORTEDSET = 13;
    public static final int BUILTIN_MAP = 14;
    public static final int BUILTIN_SORTEDMAP = 15;
    public static final int BUILTIN_ENTRY = 16;
    public static final int BUILTIN_RANGE = 17;
    public static final int BUILTIN_TUPLE = 18;
    public static final int BUILTIN_FLOAT16 = 19;
    public static final int BUILTIN_BFLOAT16 = 20;
    public static final int BUILTIN_FLAGSET = 21;

    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final CompilationTarget target;
    private final int fnIsOpenBuiltin;
    private final int fnOpenEntryKey;
    private final int fnOpenEntryVal;

    public final int fnDynAdd;
    public final int fnDynSub;
    public final int fnDynMul;
    public final int fnDynDiv;
    public final int fnDynFloorDiv;
    public final int fnDynMod;
    public final int fnDynBitAnd;
    public final int fnDynBitOr;
    public final int fnDynBitXor;
    public final int fnDynShl;
    public final int fnDynShr;
    public final int fnDynUshr;
    public final int fnDynNeg;
    public final int fnDynBitNot;
    public final int fnFloorDivInt;
    public final int fnFloorModInt;
    public final int fnFloorDivLong;
    public final int fnFloorModLong;

    public final int fnConvByte;
    public final int fnConvShort;
    public final int fnConvInt;
    public final int fnConvLong;
    public final int fnConvFloat16;
    public final int fnConvBFloat16;
    public final int fnConvFloat;
    public final int fnConvDouble;
    public final int fnConvBool;
    public final int fnConvChar;

    public final int fnIsBuiltin;
    public final int fnClassof;
    public final int fnDescribeType;

    private final WasmModule.FuncDef dClassofDef;
    private final WasmModule.FuncDef dDescTypeDef;
    private WasmCollectionOpsGen colOps;

    // Built-in generic call dispatchers (for first-class references to print, int, exception, etc.)
    private final Map<String, Integer> builtinFnGlobals = new LinkedHashMap<>();
    private final WasmModule.FuncDef fnInitBuiltinsDef;
    public final int fnInitBuiltins;

    public WasmRuntimeOpsGen(
            WasmModule mod, WasmTypeSystem ts, WasmRuntimeGen rt, CompilationTarget target) {
        this(mod, ts, rt, target, -1, -1, -1);
    }

    public WasmRuntimeOpsGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            CompilationTarget target,
            int fnIsOpenBuiltin,
            int fnOpenEntryKey,
            int fnOpenEntryVal) {
        this.mod = mod;
        this.ts = ts;
        this.rt = rt;
        this.target = target;
        this.fnIsOpenBuiltin = fnIsOpenBuiltin;
        this.fnOpenEntryKey = fnOpenEntryKey;
        this.fnOpenEntryVal = fnOpenEntryVal;

        WasmValType refAnyNull = ts.anyRef();
        WasmValType refStr = WasmValType.ref(ts.stringType);
        int tBinOp =
                ts.internFuncType(
                        List.of(refAnyNull, refAnyNull, refStr, refStr, WasmValType.I32),
                        List.of(refAnyNull));
        int tUnOp =
                ts.internFuncType(
                        List.of(refAnyNull, refStr, WasmValType.I32), List.of(refAnyNull));
        int tIntDiv =
                ts.internFuncType(
                        List.of(WasmValType.I32, WasmValType.I32, WasmValType.I32),
                        List.of(WasmValType.I32));
        int tLongDiv =
                ts.internFuncType(
                        List.of(WasmValType.I64, WasmValType.I64, WasmValType.I32),
                        List.of(WasmValType.I64));
        int tConvI32 =
                ts.internFuncType(
                        List.of(refAnyNull, refStr, WasmValType.I32), List.of(WasmValType.I32));
        int tConvI64 =
                ts.internFuncType(
                        List.of(refAnyNull, refStr, WasmValType.I32), List.of(WasmValType.I64));
        int tConvF32 =
                ts.internFuncType(
                        List.of(refAnyNull, refStr, WasmValType.I32), List.of(WasmValType.F32));
        int tConvF64 =
                ts.internFuncType(
                        List.of(refAnyNull, refStr, WasmValType.I32), List.of(WasmValType.F64));

        WasmModule.FuncDef dAdd =
                mod.addFunction("dyn_add", tBinOp, List.of("a", "b", "lt", "rt", "line"));
        WasmModule.FuncDef dSub =
                mod.addFunction("dyn_sub", tBinOp, List.of("a", "b", "lt", "rt", "line"));
        WasmModule.FuncDef dMul =
                mod.addFunction("dyn_mul", tBinOp, List.of("a", "b", "lt", "rt", "line"));
        WasmModule.FuncDef dDiv =
                mod.addFunction("dyn_div", tBinOp, List.of("a", "b", "lt", "rt", "line"));
        WasmModule.FuncDef dFloorDiv =
                mod.addFunction("dyn_floor_div", tBinOp, List.of("a", "b", "lt", "rt", "line"));
        WasmModule.FuncDef dMod =
                mod.addFunction("dyn_mod", tBinOp, List.of("a", "b", "lt", "rt", "line"));
        WasmModule.FuncDef dBitAnd =
                mod.addFunction("dyn_bit_and", tBinOp, List.of("a", "b", "lt", "rt", "line"));
        WasmModule.FuncDef dBitOr =
                mod.addFunction("dyn_bit_or", tBinOp, List.of("a", "b", "lt", "rt", "line"));
        WasmModule.FuncDef dBitXor =
                mod.addFunction("dyn_bit_xor", tBinOp, List.of("a", "b", "lt", "rt", "line"));
        WasmModule.FuncDef dShl =
                mod.addFunction("dyn_shl", tBinOp, List.of("a", "b", "lt", "rt", "line"));
        WasmModule.FuncDef dShr =
                mod.addFunction("dyn_shr", tBinOp, List.of("a", "b", "lt", "rt", "line"));
        WasmModule.FuncDef dUshr =
                mod.addFunction("dyn_ushr", tBinOp, List.of("a", "b", "lt", "rt", "line"));
        WasmModule.FuncDef dNeg = mod.addFunction("dyn_neg", tUnOp, List.of("a", "t", "line"));
        WasmModule.FuncDef dBitNot =
                mod.addFunction("dyn_bit_not", tUnOp, List.of("a", "t", "line"));
        WasmModule.FuncDef dFloorDivI =
                mod.addFunction("floor_div_i", tIntDiv, List.of("a", "b", "line"));
        WasmModule.FuncDef dFloorModI =
                mod.addFunction("floor_mod_i", tIntDiv, List.of("a", "b", "line"));
        WasmModule.FuncDef dFloorDivL =
                mod.addFunction("floor_div_l", tLongDiv, List.of("a", "b", "line"));
        WasmModule.FuncDef dFloorModL =
                mod.addFunction("floor_mod_l", tLongDiv, List.of("a", "b", "line"));

        WasmModule.FuncDef dCByte =
                mod.addFunction("conv_byte", tConvI32, List.of("v", "t", "line"));
        WasmModule.FuncDef dCShort =
                mod.addFunction("conv_short", tConvI32, List.of("v", "t", "line"));
        WasmModule.FuncDef dCInt = mod.addFunction("conv_int", tConvI32, List.of("v", "t", "line"));
        WasmModule.FuncDef dCLong =
                mod.addFunction("conv_long", tConvI64, List.of("v", "t", "line"));
        WasmModule.FuncDef dCFloat16 =
                mod.addFunction("conv_float16", tConvI32, List.of("v", "t", "line"));
        WasmModule.FuncDef dCBFloat16 =
                mod.addFunction("conv_bfloat16", tConvI32, List.of("v", "t", "line"));
        WasmModule.FuncDef dCFloat =
                mod.addFunction("conv_float", tConvF32, List.of("v", "t", "line"));
        WasmModule.FuncDef dCDouble =
                mod.addFunction("conv_double", tConvF64, List.of("v", "t", "line"));
        WasmModule.FuncDef dCBool =
                mod.addFunction("conv_bool", tConvI32, List.of("v", "t", "line"));
        WasmModule.FuncDef dCChar =
                mod.addFunction("conv_char", tConvI32, List.of("v", "t", "line"));

        WasmModule.FuncDef dIsBuiltin =
                mod.addFunction(
                        "is_builtin",
                        ts.internFuncType(
                                List.of(refAnyNull, WasmValType.I32), List.of(WasmValType.I32)),
                        List.of("v", "kind"));
        WasmModule.FuncDef dClassof =
                mod.addFunction(
                        "classof",
                        ts.internFuncType(List.of(refAnyNull), List.of(refAnyNull)),
                        List.of("v"));
        WasmModule.FuncDef dDescType =
                mod.addFunction(
                        "describe_type",
                        ts.internFuncType(List.of(refAnyNull), List.of(refStr)),
                        List.of("v"));

        this.fnDynAdd = dAdd.funcIndex();
        this.fnDynSub = dSub.funcIndex();
        this.fnDynMul = dMul.funcIndex();
        this.fnDynDiv = dDiv.funcIndex();
        this.fnDynFloorDiv = dFloorDiv.funcIndex();
        this.fnDynMod = dMod.funcIndex();
        this.fnDynBitAnd = dBitAnd.funcIndex();
        this.fnDynBitOr = dBitOr.funcIndex();
        this.fnDynBitXor = dBitXor.funcIndex();
        this.fnDynShl = dShl.funcIndex();
        this.fnDynShr = dShr.funcIndex();
        this.fnDynUshr = dUshr.funcIndex();
        this.fnDynNeg = dNeg.funcIndex();
        this.fnDynBitNot = dBitNot.funcIndex();
        this.fnFloorDivInt = dFloorDivI.funcIndex();
        this.fnFloorModInt = dFloorModI.funcIndex();
        this.fnFloorDivLong = dFloorDivL.funcIndex();
        this.fnFloorModLong = dFloorModL.funcIndex();

        this.fnConvByte = dCByte.funcIndex();
        this.fnConvShort = dCShort.funcIndex();
        this.fnConvInt = dCInt.funcIndex();
        this.fnConvLong = dCLong.funcIndex();
        this.fnConvFloat16 = dCFloat16.funcIndex();
        this.fnConvBFloat16 = dCBFloat16.funcIndex();
        this.fnConvFloat = dCFloat.funcIndex();
        this.fnConvDouble = dCDouble.funcIndex();
        this.fnConvBool = dCBool.funcIndex();
        this.fnConvChar = dCChar.funcIndex();

        this.fnIsBuiltin = dIsBuiltin.funcIndex();
        this.dClassofDef = dClassof;
        this.dDescTypeDef = dDescType;
        this.fnClassof = dClassof.funcIndex();
        this.fnDescribeType = dDescType.funcIndex();

        this.fnInitBuiltinsDef =
                mod.addFunction("init_builtins", ts.internFuncType(List.of(), List.of()));
        this.fnInitBuiltins = fnInitBuiltinsDef.funcIndex();

        emitFloorDivInt(dFloorDivI);
        emitFloorModInt(dFloorModI);
        emitFloorDivLong(dFloorDivL);
        emitFloorModLong(dFloorModL);
        emitDynBinary(dAdd, "+", "plus");
        emitDynBinary(dSub, "-", "minus");
        emitDynBinary(dMul, "*", "times");
        emitDynBinary(dDiv, "/", "div");
        emitDynIntegralBinary(dFloorDiv, "floorDiv", fnFloorDivInt, fnFloorDivLong);
        emitDynIntegralBinary(dMod, "mod", fnFloorModInt, fnFloorModLong);
        WasmBitwiseOpsGen.emitDynBitwiseBinary(
                ts,
                rt,
                dBitAnd,
                "bitAnd",
                WasmInstr.SimpleOp.I32_AND,
                WasmInstr.SimpleOp.I64_AND,
                true,
                false);
        WasmBitwiseOpsGen.emitDynBitwiseBinary(
                ts,
                rt,
                dBitOr,
                "bitOr",
                WasmInstr.SimpleOp.I32_OR,
                WasmInstr.SimpleOp.I64_OR,
                true,
                false);
        WasmBitwiseOpsGen.emitDynBitwiseBinary(
                ts,
                rt,
                dBitXor,
                "bitXor",
                WasmInstr.SimpleOp.I32_XOR,
                WasmInstr.SimpleOp.I64_XOR,
                true,
                false);
        WasmBitwiseOpsGen.emitDynBitwiseBinary(
                ts,
                rt,
                dShl,
                "shl",
                WasmInstr.SimpleOp.I32_SHL,
                WasmInstr.SimpleOp.I64_SHL,
                false,
                true);
        WasmBitwiseOpsGen.emitDynBitwiseBinary(
                ts,
                rt,
                dShr,
                "shr",
                WasmInstr.SimpleOp.I32_SHR_S,
                WasmInstr.SimpleOp.I64_SHR_S,
                false,
                true);
        WasmBitwiseOpsGen.emitDynBitwiseBinary(
                ts,
                rt,
                dUshr,
                "ushr",
                WasmInstr.SimpleOp.I32_SHR_U,
                WasmInstr.SimpleOp.I64_SHR_U,
                false,
                true);
        emitDynNeg(dNeg);
        WasmBitwiseOpsGen.emitDynBitNot(ts, rt, dBitNot);

        emitConvIntegral(dCByte, "byte", -128L, 127L, -129.0, 128.0);
        emitConvIntegral(dCShort, "short", -32768L, 32767L, -32769.0, 32768.0);
        emitConvInt(dCInt);
        emitConvLong(dCLong);
        WasmHalfFloatRuntimeGen halfGen = new WasmHalfFloatRuntimeGen(rt, ts);
        halfGen.emitConvHalf(
                dCFloat16, target, ts.boxFloat16Type, rt.fnF32ToF16, rt.fnF64ToF16, "float16");
        halfGen.emitConvHalf(
                dCBFloat16, target, ts.boxBFloat16Type, rt.fnF32ToBf16, rt.fnF64ToBf16, "bfloat16");
        emitConvFloat(dCFloat);
        emitConvDouble(dCDouble);
        emitConvBool(dCBool);
        emitConvChar(dCChar);

        emitIsBuiltin(dIsBuiltin);
    }

    public static int builtinId(String name) {
        if (name == null) {
            return -1;
        }
        int bar = name.indexOf('|');
        String kind = bar >= 0 ? name.substring(0, bar) : name;
        if (kind.endsWith("?")) {
            kind = kind.substring(0, kind.length() - 1);
        }
        return switch (kind) {
            case "byte" -> BUILTIN_BYTE;
            case "short" -> BUILTIN_SHORT;
            case "int" -> BUILTIN_INT;
            case "long" -> BUILTIN_LONG;
            case "float16" -> BUILTIN_FLOAT16;
            case "bfloat16" -> BUILTIN_BFLOAT16;
            case "float" -> BUILTIN_FLOAT;
            case "double" -> BUILTIN_DOUBLE;
            case "bool" -> BUILTIN_BOOL;
            case "char" -> BUILTIN_CHAR;
            case "string" -> BUILTIN_STRING;
            case "any" -> BUILTIN_ANY;
            case "exception" -> BUILTIN_EXCEPTION;
            case "list" -> BUILTIN_LIST;
            case "set" -> BUILTIN_SET;
            case "sortedset" -> BUILTIN_SORTEDSET;
            case "map" -> BUILTIN_MAP;
            case "sortedmap" -> BUILTIN_SORTEDMAP;
            case "entry" -> BUILTIN_ENTRY;
            case "range" -> BUILTIN_RANGE;
            case "tuple" -> BUILTIN_TUPLE;
            case "flagset" -> BUILTIN_FLAGSET;
            default -> -1;
        };
    }

    // ---------------------------------------------------------------- dynamic operators

    private void emitDynBinary(WasmModule.FuncDef fn, String op, String opMethod) {
        WasmCodeBuilder c = fn.code();
        int ra = fn.addLocal("ra", WasmValType.I32, 5);
        int rb = fn.addLocal("rb", WasmValType.I32, 5);
        int opFn = fn.addLocal("opFn", WasmValType.refNull(ts.opFnSigType), 5);

        // 1. Custom operator method on Babble $Object
        c.localGet(0)
                .refTest(ts.objectType)
                .if_()
                .localGet(0)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 11)
                .localTee(opFn)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .refCast(ts.objectType);
        rt.emitStringLit(c, opMethod);
        c.localGet(1).localGet(opFn).refAsNonNull().callRef(ts.opFnSigType).return_().end().end();

        // 2. String concatenation for '+'
        if ("+".equals(op)) {
            c.localGet(0)
                    .refTest(ts.stringType)
                    .if_()
                    .localGet(0)
                    .refCast(ts.stringType)
                    .localGet(1)
                    .call(rt.fnFormat)
                    .call(rt.fnStrConcat)
                    .return_()
                    .end();
        }

        // 3. Numeric check
        c.localGet(0)
                .call(rt.fnNumRank)
                .localTee(ra)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_();
        rt.emitStringLit(c, "Not a number: ");
        c.localGet(2).call(rt.fnStrConcat).localGet(4).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(1)
                .call(rt.fnNumRank)
                .localTee(rb)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_();
        rt.emitStringLit(c, "Not a number: ");
        c.localGet(3).call(rt.fnStrConcat).localGet(4).call(rt.fnThrowMsg).unreachable().end();

        new WasmHalfFloatRuntimeGen(rt, ts).emitDynHalfBinary(c, ra, rb, op);

        if ("/".equals(op)) {
            // float if at least one is float and neither is double (5) or long (3)
            c.localGet(ra)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .localGet(rb)
                    .i32Const(4)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .op(WasmInstr.SimpleOp.I32_OR)
                    .localGet(ra)
                    .i32Const(3)
                    .op(WasmInstr.SimpleOp.I32_NE)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .localGet(rb)
                    .i32Const(3)
                    .op(WasmInstr.SimpleOp.I32_NE)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .localGet(ra)
                    .i32Const(5)
                    .op(WasmInstr.SimpleOp.I32_NE)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .localGet(rb)
                    .i32Const(5)
                    .op(WasmInstr.SimpleOp.I32_NE)
                    .op(WasmInstr.SimpleOp.I32_AND)
                    .if_()
                    .localGet(0)
                    .refAsNonNull()
                    .call(rt.fnNumAsDouble)
                    .op(WasmInstr.SimpleOp.F32_DEMOTE_F64)
                    .localGet(1)
                    .refAsNonNull()
                    .call(rt.fnNumAsDouble)
                    .op(WasmInstr.SimpleOp.F32_DEMOTE_F64)
                    .op(WasmInstr.SimpleOp.F32_DIV)
                    .call(rt.fnBoxFloat)
                    .return_()
                    .end();
            c.localGet(0)
                    .refAsNonNull()
                    .call(rt.fnNumAsDouble)
                    .localGet(1)
                    .refAsNonNull()
                    .call(rt.fnNumAsDouble)
                    .op(WasmInstr.SimpleOp.F64_DIV)
                    .call(rt.fnBoxDouble);
            return;
        }

        WasmInstr.SimpleOp i32Op =
                switch (op) {
                    case "+" -> WasmInstr.SimpleOp.I32_ADD;
                    case "-" -> WasmInstr.SimpleOp.I32_SUB;
                    case "*" -> WasmInstr.SimpleOp.I32_MUL;
                    default -> throw new AssertionError();
                };
        WasmInstr.SimpleOp i64Op =
                switch (op) {
                    case "+" -> WasmInstr.SimpleOp.I64_ADD;
                    case "-" -> WasmInstr.SimpleOp.I64_SUB;
                    case "*" -> WasmInstr.SimpleOp.I64_MUL;
                    default -> throw new AssertionError();
                };
        WasmInstr.SimpleOp f32Op =
                switch (op) {
                    case "+" -> WasmInstr.SimpleOp.F32_ADD;
                    case "-" -> WasmInstr.SimpleOp.F32_SUB;
                    case "*" -> WasmInstr.SimpleOp.F32_MUL;
                    default -> throw new AssertionError();
                };
        WasmInstr.SimpleOp f64Op =
                switch (op) {
                    case "+" -> WasmInstr.SimpleOp.F64_ADD;
                    case "-" -> WasmInstr.SimpleOp.F64_SUB;
                    case "*" -> WasmInstr.SimpleOp.F64_MUL;
                    default -> throw new AssertionError();
                };

        // Both <= int (2) -> int
        c.localGet(ra)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .localGet(rb)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .op(i32Op)
                .call(rt.fnBoxInt)
                .return_()
                .end();
        // Both <= long (3) -> long
        c.localGet(ra)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .localGet(rb)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(i64Op)
                .call(rt.fnBoxLong)
                .return_()
                .end();
        // Both <= float (4) -> float
        c.localGet(ra)
                .i32Const(4)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .localGet(rb)
                .i32Const(4)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_();
        emitNumAsFloat(c, 0);
        emitNumAsFloat(c, 1);
        c.op(f32Op).call(rt.fnBoxFloat).return_().end();
        // Double
        c.localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .op(f64Op)
                .call(rt.fnBoxDouble);
    }

    private void emitFloorDivInt(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int q = fn.addLocal("q", WasmValType.I32, 3);
        c.localGet(1).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        rt.emitStringLit(c, "java.lang.ArithmeticException: / by zero");
        c.localGet(2).call(rt.fnThrowJavaRuntime).unreachable().end();
        c.localGet(0)
                .i32Const(Integer.MIN_VALUE)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(1)
                .i32Const(-1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .i32Const(Integer.MIN_VALUE)
                .return_()
                .end();
        c.localGet(0).localGet(1).op(WasmInstr.SimpleOp.I32_DIV_S).localSet(q);
        c.localGet(q)
                .localGet(0)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_XOR)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .localGet(q)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .localGet(0)
                .op(WasmInstr.SimpleOp.I32_NE)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I32_SUB);
    }

    private void emitFloorModInt(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int r = fn.addLocal("r", WasmValType.I32, 3);
        c.localGet(1).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        rt.emitStringLit(c, "java.lang.ArithmeticException: / by zero");
        c.localGet(2).call(rt.fnThrowJavaRuntime).unreachable().end();
        c.localGet(0).localGet(1).op(WasmInstr.SimpleOp.I32_REM_S).localSet(r);
        c.localGet(r)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localGet(r)
                .localGet(r)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_NE)
                .localGet(0)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_XOR)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .select();
    }

    private void emitFloorDivLong(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int q = fn.addLocal("q", WasmValType.I64, 3);
        c.localGet(1).op(WasmInstr.SimpleOp.I64_EQZ).if_();
        rt.emitStringLit(c, "java.lang.ArithmeticException: / by zero");
        c.localGet(2).call(rt.fnThrowJavaRuntime).unreachable().end();
        c.localGet(0)
                .i64Const(Long.MIN_VALUE)
                .op(WasmInstr.SimpleOp.I64_EQ)
                .localGet(1)
                .i64Const(-1L)
                .op(WasmInstr.SimpleOp.I64_EQ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .i64Const(Long.MIN_VALUE)
                .return_()
                .end();
        c.localGet(0).localGet(1).op(WasmInstr.SimpleOp.I64_DIV_S).localSet(q);
        c.localGet(q)
                .localGet(0)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I64_XOR)
                .i64Const(0L)
                .op(WasmInstr.SimpleOp.I64_LT_S)
                .localGet(q)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I64_MUL)
                .localGet(0)
                .op(WasmInstr.SimpleOp.I64_NE)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I64_EXTEND_I32_U)
                .op(WasmInstr.SimpleOp.I64_SUB);
    }

    private void emitFloorModLong(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int r = fn.addLocal("r", WasmValType.I64, 3);
        c.localGet(1).op(WasmInstr.SimpleOp.I64_EQZ).if_();
        rt.emitStringLit(c, "java.lang.ArithmeticException: / by zero");
        c.localGet(2).call(rt.fnThrowJavaRuntime).unreachable().end();
        c.localGet(0).localGet(1).op(WasmInstr.SimpleOp.I64_REM_S).localSet(r);
        c.localGet(r)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I64_ADD)
                .localGet(r)
                .localGet(r)
                .i64Const(0L)
                .op(WasmInstr.SimpleOp.I64_NE)
                .localGet(0)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I64_XOR)
                .i64Const(0L)
                .op(WasmInstr.SimpleOp.I64_LT_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .select();
    }

    private void emitDynIntegralBinary(
            WasmModule.FuncDef fn, String opMethod, int intFn, int longFn) {
        WasmCodeBuilder c = fn.code();
        int ra = fn.addLocal("ra", WasmValType.I32, 5);
        int rb = fn.addLocal("rb", WasmValType.I32, 5);
        int opFn = fn.addLocal("opFn", WasmValType.refNull(ts.opFnSigType), 5);

        c.localGet(0)
                .refTest(ts.objectType)
                .if_()
                .localGet(0)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 11)
                .localTee(opFn)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .refCast(ts.objectType);
        rt.emitStringLit(c, opMethod);
        c.localGet(1).localGet(opFn).refAsNonNull().callRef(ts.opFnSigType).return_().end().end();

        c.localGet(0).call(rt.fnNumRank).localSet(ra);
        c.localGet(ra)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .localGet(ra)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "Not an integer: ");
        c.localGet(2).call(rt.fnStrConcat).localGet(4).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(1).call(rt.fnNumRank).localSet(rb);
        c.localGet(rb)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .localGet(rb)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "Not an integer: ");
        c.localGet(3).call(rt.fnStrConcat).localGet(4).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(ra)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .localGet(rb)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .localGet(4)
                .call(intFn)
                .call(rt.fnBoxInt)
                .return_()
                .end();

        c.localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .localGet(4)
                .call(longFn)
                .call(rt.fnBoxLong);
    }

    private void emitDynNeg(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int r = fn.addLocal("r", WasmValType.I32, 3);
        int opFn = fn.addLocal("opFn", WasmValType.refNull(ts.opFnSigType), 3);

        c.localGet(0)
                .refTest(ts.objectType)
                .if_()
                .localGet(0)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 11)
                .localTee(opFn)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .refCast(ts.objectType);
        rt.emitStringLit(c, "neg");
        c.refNull(ts.anyType)
                .localGet(opFn)
                .refAsNonNull()
                .callRef(ts.opFnSigType)
                .return_()
                .end()
                .end();

        c.localGet(0)
                .call(rt.fnNumRank)
                .localTee(r)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_();
        rt.emitStringLit(c, "Not a number: ");
        c.localGet(1).call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(r)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .if_()
                .i32Const(0)
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .call(rt.fnBoxInt)
                .return_()
                .end();
        c.localGet(r)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .i64Const(0L)
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I64_SUB)
                .call(rt.fnBoxLong)
                .return_()
                .end();
        c.localGet(r)
                .i32Const(4)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .op(WasmInstr.SimpleOp.F32_DEMOTE_F64)
                .op(WasmInstr.SimpleOp.F32_NEG)
                .call(rt.fnBoxFloat)
                .return_()
                .end();
        new WasmHalfFloatRuntimeGen(rt, ts).emitDynHalfNeg(c, r);
        c.localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .op(WasmInstr.SimpleOp.F64_NEG)
                .call(rt.fnBoxDouble);
    }

    // ---------------------------------------------------------------- conversions (ConvertFunction
    // parity)

    private void emitConvIntegral(
            WasmModule.FuncDef fn,
            String typeName,
            long minL,
            long maxL,
            double minExcl,
            double maxExcl) {
        WasmCodeBuilder c = fn.code();
        int r = fn.addLocal("r", WasmValType.I32, 3);
        int l = fn.addLocal("l", WasmValType.I64, 3);
        int st = fn.addLocal("st", WasmValType.I32, 3);
        int d = fn.addLocal("d", WasmValType.F64, 3);
        int ch = fn.addLocal("ch", WasmValType.I32, 3);
        int exactBox = "byte".equals(typeName) ? ts.boxByteType : ts.boxShortType;

        c.localGet(0)
                .refTest(exactBox)
                .if_()
                .localGet(0)
                .refCast(exactBox)
                .structGet(exactBox, 0)
                .return_()
                .end();
        c.localGet(0)
                .refTest(ts.boxCharType)
                .if_()
                .localGet(0)
                .refCast(ts.boxCharType)
                .structGet(ts.boxCharType, 0)
                .localTee(ch)
                .i32Const((int) maxL)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_();
        emitOutOfRange(c, typeName, 0, 1, 2);
        c.end().localGet(ch).return_().end();

        c.localGet(0)
                .refTest(ts.stringType)
                .if_()
                .localGet(0)
                .refCast(ts.stringType)
                .call(rt.fnParseLong)
                .localSet(st)
                .localSet(l)
                .localGet(st)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(l)
                .i64Const(minL)
                .op(WasmInstr.SimpleOp.I64_GE_S)
                .localGet(l)
                .i64Const(maxL)
                .op(WasmInstr.SimpleOp.I64_LE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(l)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .return_()
                .end()
                .i32Const(2)
                .localSet(st)
                .end()
                .localGet(st)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_();
        rt.emitStringLit(c, "Out of the " + typeName + " range: \"");
        c.localGet(0).refCast(ts.stringType).call(rt.fnStrConcat);
        rt.emitStringLit(c, "\"");
        c.call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable().end();
        rt.emitStringLit(c, "Not a " + typeName + ": \"");
        c.localGet(0).refCast(ts.stringType).call(rt.fnStrConcat);
        rt.emitStringLit(c, "\"");
        c.call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(0)
                .call(rt.fnNumRank)
                .localTee(r)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(r)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .localTee(l)
                .i64Const(minL)
                .op(WasmInstr.SimpleOp.I64_LT_S)
                .localGet(l)
                .i64Const(maxL)
                .op(WasmInstr.SimpleOp.I64_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        emitOutOfRange(c, typeName, 0, 1, 2);
        c.end()
                .localGet(l)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .return_()
                .end()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .localTee(d)
                .localGet(d)
                .op(WasmInstr.SimpleOp.F64_NE)
                .localGet(d)
                .f64Const(maxExcl)
                .op(WasmInstr.SimpleOp.F64_GE)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(d)
                .f64Const(minExcl)
                .op(WasmInstr.SimpleOp.F64_LE)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        emitOutOfRange(c, typeName, 0, 1, 2);
        c.end().localGet(d).op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F64_S).return_().end();

        rt.emitStringLit(c, "Not a number: ");
        c.localGet(1).call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable();
    }

    private void emitConvInt(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int r = fn.addLocal("r", WasmValType.I32, 3);
        int l = fn.addLocal("l", WasmValType.I64, 3);
        int st = fn.addLocal("st", WasmValType.I32, 3);
        int d = fn.addLocal("d", WasmValType.F64, 3);

        c.localGet(0)
                .refTest(ts.boxIntType)
                .if_()
                .localGet(0)
                .refCast(ts.boxIntType)
                .structGet(ts.boxIntType, 0)
                .return_()
                .end();
        c.localGet(0)
                .refTest(ts.boxCharType)
                .if_()
                .localGet(0)
                .refCast(ts.boxCharType)
                .structGet(ts.boxCharType, 0)
                .return_()
                .end();
        c.localGet(0)
                .refTest(ts.stringType)
                .if_()
                .localGet(0)
                .refCast(ts.stringType)
                .call(rt.fnParseLong)
                .localSet(st)
                .localSet(l)
                .localGet(st)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .localGet(l)
                .i64Const(Integer.MIN_VALUE)
                .op(WasmInstr.SimpleOp.I64_GE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localGet(l)
                .i64Const(Integer.MAX_VALUE)
                .op(WasmInstr.SimpleOp.I64_LE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(l)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .return_()
                .end();
        rt.emitStringLit(c, "Not an int: \"");
        c.localGet(0).refCast(ts.stringType).call(rt.fnStrConcat);
        rt.emitStringLit(c, "\"");
        c.call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(0)
                .call(rt.fnNumRank)
                .localTee(r)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(r)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .return_()
                .end()
                .localGet(r)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .localTee(l)
                .i64Const(Integer.MIN_VALUE)
                .op(WasmInstr.SimpleOp.I64_LT_S)
                .localGet(l)
                .i64Const(Integer.MAX_VALUE)
                .op(WasmInstr.SimpleOp.I64_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        emitOutOfRange(c, "int", 0, 1, 2);
        c.end()
                .localGet(l)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .return_()
                .end()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .localTee(d)
                .localGet(d)
                .op(WasmInstr.SimpleOp.F64_NE)
                .localGet(d)
                .f64Const(2147483648.0)
                .op(WasmInstr.SimpleOp.F64_GE)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(d)
                .f64Const(-2147483649.0)
                .op(WasmInstr.SimpleOp.F64_LE)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        emitOutOfRange(c, "int", 0, 1, 2);
        c.end().localGet(d).op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F64_S).return_().end();

        rt.emitStringLit(c, "Not a number: ");
        c.localGet(1).call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable();
    }

    private void emitConvLong(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int r = fn.addLocal("r", WasmValType.I32, 3);
        int l = fn.addLocal("l", WasmValType.I64, 3);
        int st = fn.addLocal("st", WasmValType.I32, 3);
        int d = fn.addLocal("d", WasmValType.F64, 3);

        c.localGet(0)
                .refTest(ts.boxLongType)
                .if_()
                .localGet(0)
                .refCast(ts.boxLongType)
                .structGet(ts.boxLongType, 0)
                .return_()
                .end();
        c.localGet(0)
                .refTest(ts.boxCharType)
                .if_()
                .localGet(0)
                .refCast(ts.boxCharType)
                .structGet(ts.boxCharType, 0)
                .op(WasmInstr.SimpleOp.I64_EXTEND_I32_U)
                .return_()
                .end();
        c.localGet(0)
                .refTest(ts.stringType)
                .if_()
                .localGet(0)
                .refCast(ts.stringType)
                .call(rt.fnParseLong)
                .localSet(st)
                .localSet(l)
                .localGet(st)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(l)
                .return_()
                .end()
                .localGet(st)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_();
        rt.emitStringLit(c, "Out of the long range: \"");
        c.localGet(0).refCast(ts.stringType).call(rt.fnStrConcat);
        rt.emitStringLit(c, "\"");
        c.call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable().end();
        rt.emitStringLit(c, "Not a long: \"");
        c.localGet(0).refCast(ts.stringType).call(rt.fnStrConcat);
        rt.emitStringLit(c, "\"");
        c.call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(0)
                .call(rt.fnNumRank)
                .localTee(r)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(r)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .return_()
                .end()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .localTee(d)
                .localGet(d)
                .op(WasmInstr.SimpleOp.F64_NE)
                .localGet(d)
                .f64Const(0x1p63)
                .op(WasmInstr.SimpleOp.F64_GE)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(d)
                .f64Const(-0x1p63)
                .op(WasmInstr.SimpleOp.F64_LT)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        emitOutOfRange(c, "long", 0, 1, 2);
        c.end().localGet(d).op(WasmInstr.SimpleOp.I64_TRUNC_SAT_F64_S).return_().end();

        rt.emitStringLit(c, "Not a number: ");
        c.localGet(1).call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable();
    }

    private void emitConvFloat(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int f = fn.addLocal("f", WasmValType.F32, 3);
        int ok = fn.addLocal("ok", WasmValType.I32, 3);

        c.localGet(0)
                .refTest(ts.boxFloatType)
                .if_()
                .localGet(0)
                .refCast(ts.boxFloatType)
                .structGet(ts.boxFloatType, 0)
                .return_()
                .end();
        c.localGet(0).refTest(ts.stringType).if_();
        if (target == CompilationTarget.WASM_JS) {
            c.localGet(0)
                    .refCast(ts.stringType)
                    .call(rt.fnToExternStr)
                    .call(rt.impParseF32)
                    .localSet(ok)
                    .localSet(f)
                    .localGet(ok)
                    .if_()
                    .localGet(f)
                    .return_()
                    .end();
        }
        rt.emitStringLit(c, "Not a float: \"");
        c.localGet(0).refCast(ts.stringType).call(rt.fnStrConcat);
        rt.emitStringLit(c, "\"");
        c.call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(0).call(rt.fnNumRank).i32Const(0).op(WasmInstr.SimpleOp.I32_GE_S).if_();
        emitNumAsFloat(c, 0);
        c.return_().end();

        rt.emitStringLit(c, "Not a number: ");
        c.localGet(1).call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable();
    }

    /** Converts a boxed number in {@code localIdx} to {@code f32} without double-rounding longs. */
    private void emitNumAsFloat(WasmCodeBuilder c, int localIdx) {
        c.localGet(localIdx)
                .refTest(ts.boxLongType)
                .if_(WasmValType.F32)
                .localGet(localIdx)
                .refCast(ts.boxLongType)
                .structGet(ts.boxLongType, 0)
                .op(WasmInstr.SimpleOp.F32_CONVERT_I64_S)
                .else_()
                .localGet(localIdx)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .op(WasmInstr.SimpleOp.F32_DEMOTE_F64)
                .end();
    }

    private void emitConvDouble(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int d = fn.addLocal("d", WasmValType.F64, 3);
        int ok = fn.addLocal("ok", WasmValType.I32, 3);

        c.localGet(0)
                .refTest(ts.boxDoubleType)
                .if_()
                .localGet(0)
                .refCast(ts.boxDoubleType)
                .structGet(ts.boxDoubleType, 0)
                .return_()
                .end();
        c.localGet(0).refTest(ts.stringType).if_();
        if (target == CompilationTarget.WASM_JS) {
            c.localGet(0)
                    .refCast(ts.stringType)
                    .call(rt.fnToExternStr)
                    .call(rt.impParseF64)
                    .localSet(ok)
                    .localSet(d)
                    .localGet(ok)
                    .if_()
                    .localGet(d)
                    .return_()
                    .end();
        } else {
            // Bare fallback: integer parse
            int l = fn.addLocal("l", WasmValType.I64, 3);
            c.localGet(0)
                    .refCast(ts.stringType)
                    .call(rt.fnParseLong)
                    .localSet(ok)
                    .localSet(l)
                    .localGet(ok)
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(l)
                    .op(WasmInstr.SimpleOp.F64_CONVERT_I64_S)
                    .return_()
                    .end();
        }
        rt.emitStringLit(c, "Not a double: \"");
        c.localGet(0).refCast(ts.stringType).call(rt.fnStrConcat);
        rt.emitStringLit(c, "\"");
        c.call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(0)
                .call(rt.fnNumRank)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .return_()
                .end();

        rt.emitStringLit(c, "Not a number: ");
        c.localGet(1).call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable();
    }

    private void emitConvBool(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .refTest(ts.boxBoolType)
                .if_()
                .localGet(0)
                .refCast(ts.boxBoolType)
                .structGet(ts.boxBoolType, 0)
                .return_()
                .end();
        c.localGet(0).refTest(ts.stringType).if_().localGet(0).refCast(ts.stringType);
        rt.emitStringGlobal(c, rt.sTrue);
        c.call(rt.fnStrEq).if_().i32Const(1).return_().end().localGet(0).refCast(ts.stringType);
        rt.emitStringGlobal(c, rt.sFalse);
        c.call(rt.fnStrEq).if_().i32Const(0).return_().end();
        rt.emitStringLit(c, "Not a boolean: \"");
        c.localGet(0).refCast(ts.stringType).call(rt.fnStrConcat);
        rt.emitStringLit(c, "\"");
        c.call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable().end();

        rt.emitStringLit(c, "Not a boolean: ");
        c.localGet(1).call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable();
    }

    private void emitConvChar(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int r = fn.addLocal("r", WasmValType.I32, 3);
        int l = fn.addLocal("l", WasmValType.I64, 3);
        int ca = fn.addLocal("ca", WasmValType.refNull(ts.charArrType), 3);

        c.localGet(0)
                .refTest(ts.boxCharType)
                .if_()
                .localGet(0)
                .refCast(ts.boxCharType)
                .structGet(ts.boxCharType, 0)
                .return_()
                .end();
        c.localGet(0)
                .refTest(ts.stringType)
                .if_()
                .localGet(0)
                .refCast(ts.stringType)
                .structGet(ts.stringType, 0)
                .localTee(ca)
                .arrayLen()
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(ca)
                .i32Const(0)
                .arrayGetU(ts.charArrType)
                .return_()
                .end();
        rt.emitStringLit(c, "Expected single-character string: \"");
        c.localGet(0).refCast(ts.stringType).call(rt.fnStrConcat);
        rt.emitStringLit(c, "\"");
        c.call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(0)
                .call(rt.fnNumRank)
                .localTee(r)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .localGet(r)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .localTee(l)
                .i64Const(0L)
                .op(WasmInstr.SimpleOp.I64_LT_S)
                .localGet(l)
                .i64Const(65535L)
                .op(WasmInstr.SimpleOp.I64_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        emitOutOfRange(c, "char", 0, 1, 2);
        c.end().localGet(l).op(WasmInstr.SimpleOp.I32_WRAP_I64).return_().end();

        rt.emitStringLit(c, "Not a char: ");
        c.localGet(1).call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable();
    }

    private void emitOutOfRange(
            WasmCodeBuilder c, String typeName, int valLocal, int textLocal, int lineLocal) {
        rt.emitStringLit(c, "Out of the " + typeName + " range: ");
        c.localGet(textLocal)
                .structGet(ts.stringType, 0)
                .arrayLen()
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .localGet(textLocal)
                .localGet(valLocal)
                .call(rt.fnFormat)
                .call(rt.fnStrEq)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_(WasmValType.ref(ts.stringType))
                .localGet(textLocal);
        rt.emitStringLit(c, " = ");
        c.call(rt.fnStrConcat).else_();
        rt.emitStringLit(c, "");
        c.end()
                .call(rt.fnStrConcat)
                .localGet(valLocal)
                .call(rt.fnFormat)
                .call(rt.fnStrConcat)
                .localGet(lineLocal)
                .call(rt.fnThrowMsg)
                .unreachable();
    }

    // ---------------------------------------------------------------- isBuiltin & classof

    private void emitIsBuiltin(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(1)
                .i32Const(BUILTIN_ANY)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .return_()
                .end();
        c.localGet(0).refIsNull().if_().i32Const(0).return_().end();
        if (fnIsOpenBuiltin >= 0) {
            c.localGet(0)
                    .refTest(ts.objectType)
                    .if_()
                    .localGet(0)
                    .localGet(1)
                    .call(fnIsOpenBuiltin)
                    .return_()
                    .end();
        }

        int[] boxMap = {
            BUILTIN_BYTE, ts.boxByteType,
            BUILTIN_SHORT, ts.boxShortType,
            BUILTIN_INT, ts.boxIntType,
            BUILTIN_LONG, ts.boxLongType,
            BUILTIN_FLOAT16, ts.boxFloat16Type,
            BUILTIN_BFLOAT16, ts.boxBFloat16Type,
            BUILTIN_FLOAT, ts.boxFloatType,
            BUILTIN_DOUBLE, ts.boxDoubleType,
            BUILTIN_BOOL, ts.boxBoolType,
            BUILTIN_CHAR, ts.boxCharType,
            BUILTIN_STRING, ts.stringType,
            BUILTIN_LIST, ts.listType,
            BUILTIN_ENTRY, ts.entryType,
            BUILTIN_RANGE, ts.rangeBaseType,
            BUILTIN_TUPLE, ts.tupleType,
            BUILTIN_FLAGSET, ts.boxFlagSetType
        };
        for (int i = 0; i < boxMap.length; i += 2) {
            c.localGet(1)
                    .i32Const(boxMap[i])
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .if_()
                    .localGet(0)
                    .refTest(boxMap[i + 1])
                    .return_()
                    .end();
        }
        // exception (BabbleException only, excluding Java runtime errors)
        c.localGet(1)
                .i32Const(BUILTIN_EXCEPTION)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refTest(ts.babbleExnType)
                .if_()
                .localGet(0)
                .refCast(ts.babbleExnType)
                .structGet(ts.babbleExnType, 5)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .return_()
                .end()
                .i32Const(0)
                .return_()
                .end();
        // set / sortedset (sortedset is a subtype of set in Babble!)
        c.localGet(1)
                .i32Const(BUILTIN_SET)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refTest(ts.setType)
                .return_()
                .end();
        c.localGet(1)
                .i32Const(BUILTIN_SORTEDSET)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refTest(ts.setType)
                .if_()
                .localGet(0)
                .refCast(ts.setType)
                .structGet(ts.setType, 2)
                .return_()
                .end()
                .i32Const(0)
                .return_()
                .end();
        // map / sortedmap (sortedmap is a subtype of map in Babble!)
        c.localGet(1)
                .i32Const(BUILTIN_MAP)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refTest(ts.mapType)
                .return_()
                .end();
        c.localGet(1)
                .i32Const(BUILTIN_SORTEDMAP)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refTest(ts.mapType)
                .if_()
                .localGet(0)
                .refCast(ts.mapType)
                .structGet(ts.mapType, 3)
                .return_()
                .end()
                .i32Const(0)
                .return_()
                .end();
        c.i32Const(0);
    }

    public void emitClassofWithTable(int gClassVals) {
        WasmCodeBuilder c = dClassofDef.code();
        c.localGet(0).refTest(ts.classValType).if_();
        rt.emitStringLit(c, "classof: a class has no class");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(0).refTest(ts.ifaceValType).if_();
        rt.emitStringLit(c, "classof: an interface has no class");
        c.i32Const(0).call(rt.fnThrowMsg).unreachable().end();
        // A class expression evaluated more than once: its evaluation's class value (BIP032).
        c.localGet(0)
                .refTest(ts.objectType)
                .if_()
                .localGet(0)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 14)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 14)
                .return_()
                .end()
                .end();
        c.localGet(0)
                .refTest(ts.objectType)
                .if_()
                .globalGet(gClassVals)
                .refIsNull()
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .globalGet(gClassVals)
                .refAsNonNull()
                .localGet(0)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 0)
                .arrayGet(ts.anyArrType)
                .return_()
                .end()
                .end();
        emitTypeNameCase(c, ts.boxByteType, "java.lang.Byte");
        emitTypeNameCase(c, ts.boxShortType, "java.lang.Short");
        emitTypeNameCase(c, ts.boxIntType, "java.lang.Integer");
        emitTypeNameCase(c, ts.boxLongType, "java.lang.Long");
        emitTypeNameCase(c, ts.boxFloat16Type, "org.babblelang.runtime.jvm.Float16");
        emitTypeNameCase(c, ts.boxBFloat16Type, "org.babblelang.runtime.jvm.BFloat16");
        emitTypeNameCase(c, ts.boxFloatType, "java.lang.Float");
        emitTypeNameCase(c, ts.boxDoubleType, "java.lang.Double");
        emitTypeNameCase(c, ts.boxBoolType, "java.lang.Boolean");
        emitTypeNameCase(c, ts.boxCharType, "java.lang.Character");
        emitTypeNameCase(c, ts.stringType, "java.lang.String");
        emitTypeNameCase(c, ts.boxFlagSetType, "org.babblelang.runtime.jvm.BabbleFlagSet");
        c.refNull(ts.anyType);
    }

    // ---------------------------------------------------------------- first-class builtin
    // callables

    /**
     * Returns the global index holding a first-class {@code $FnBase} singleton for a Babble
     * built-in function name (created lazily on demand so unused built-ins emit zero code).
     */
    public boolean isInitBuiltinsEmpty() {
        return fnInitBuiltinsDef.code().isEmpty();
    }

    public int builtinCallableGlobal(String name) {
        Integer existing = builtinFnGlobals.get(name);
        if (existing != null) {
            return existing;
        }
        WasmModule.FuncDef impl =
                mod.addFunction(
                        "builtin_" + name, ts.genericCallSigType, List.of("self", "args", "names"));
        mod.declareFuncRef(impl.funcIndex());
        emitBuiltinGenericBody(impl, name);

        int g =
                mod.addGlobal(
                        "G_BUILTIN_" + name,
                        WasmValType.refNull(ts.fnBaseType),
                        true,
                        ts.defaultConstExpr(WasmValType.refNull(ts.fnBaseType)));
        builtinFnGlobals.put(name, g);

        WasmCodeBuilder init = fnInitBuiltinsDef.code();
        init.refFunc(impl.funcIndex());
        rt.emitStringLit(init, name);
        init.i32Const(-1).structNew(ts.fnBaseType).globalSet(g);
        return g;
    }

    private void emitBuiltinGenericBody(WasmModule.FuncDef fn, String name) {
        WasmCodeBuilder c = fn.code();
        // params: 0=self ($FnBase), 1=args ($AnyArr), 2=names ($AnyArr?)
        switch (name) {
            case "print", "affiche", "println", "afficherc" -> {
                boolean nl = "println".equals(name) || "afficherc".equals(name);
                c.localGet(1)
                        .refNull(ts.anyType)
                        .i32Const(nl ? 1 : 0)
                        .i32Const(0)
                        .call(rt.fnPrint)
                        .refNull(ts.anyType);
            }
            case "assert", "suppose" -> {
                int len = fn.addLocal("len", WasmValType.I32, 3);
                c.localGet(1).arrayLen().localTee(len).op(WasmInstr.SimpleOp.I32_EQZ).if_();
                rt.emitStringLit(c, "assert() called without parameters");
                c.i32Const(0).call(rt.fnThrowMsg).unreachable().end();
                c.localGet(1).i32Const(0).arrayGet(ts.anyArrType);
                c.localGet(len)
                        .i32Const(1)
                        .op(WasmInstr.SimpleOp.I32_GT_S)
                        .if_(ts.anyRef())
                        .localGet(1)
                        .i32Const(1)
                        .arrayGet(ts.anyArrType)
                        .else_()
                        .refNull(ts.anyType)
                        .end();
                rt.emitStringLit(c, "assert");
                c.i32Const(0).call(rt.fnAssert).call(rt.fnBoxBool);
            }
            case "same" -> {
                c.localGet(1)
                        .i32Const(0)
                        .arrayGet(ts.anyArrType)
                        .localGet(1)
                        .i32Const(1)
                        .arrayGet(ts.anyArrType)
                        .call(rt.fnSame)
                        .call(rt.fnBoxBool);
            }
            case "classof" -> c.localGet(1).i32Const(0).arrayGet(ts.anyArrType).call(fnClassof);
            case "move", "freeze" -> c.localGet(1).i32Const(0).arrayGet(ts.anyArrType);
            case "discard" -> c.refNull(ts.anyType);
            case "string" -> c.localGet(1).i32Const(0).arrayGet(ts.anyArrType).call(rt.fnFormat);
            case "byte" -> emitConvWrapper(c, name, fnConvByte, rt.fnBoxByte);
            case "short" -> emitConvWrapper(c, name, fnConvShort, rt.fnBoxShort);
            case "int" -> emitConvWrapper(c, name, fnConvInt, rt.fnBoxInt);
            case "long" -> emitConvWrapper(c, name, fnConvLong, rt.fnBoxLong);
            case "float16" -> emitConvWrapper(c, name, fnConvFloat16, rt.fnBoxFloat16);
            case "bfloat16" -> emitConvWrapper(c, name, fnConvBFloat16, rt.fnBoxBFloat16);
            case "float" -> emitConvWrapper(c, name, fnConvFloat, rt.fnBoxFloat);
            case "double" -> emitConvWrapper(c, name, fnConvDouble, rt.fnBoxDouble);
            case "bool" -> emitConvWrapper(c, name, fnConvBool, rt.fnBoxBool);
            case "char" -> emitConvWrapper(c, name, fnConvChar, rt.fnBoxChar);
            case "exception" -> {
                int len = fn.addLocal("len", WasmValType.I32, 3);
                int msg = fn.addLocal("msg", WasmValType.refNull(ts.stringType), 3);
                int cause = fn.addLocal("cause", ts.anyRef(), 3);
                c.localGet(1).arrayLen().localSet(len);
                c.localGet(len)
                        .i32Const(0)
                        .op(WasmInstr.SimpleOp.I32_GT_S)
                        .if_()
                        .localGet(1)
                        .i32Const(0)
                        .arrayGet(ts.anyArrType)
                        .refIsNull()
                        .op(WasmInstr.SimpleOp.I32_EQZ)
                        .if_()
                        .localGet(1)
                        .i32Const(0)
                        .arrayGet(ts.anyArrType)
                        .call(rt.fnFormat)
                        .localSet(msg)
                        .end()
                        .end();
                c.localGet(len)
                        .i32Const(1)
                        .op(WasmInstr.SimpleOp.I32_GT_S)
                        .if_()
                        .localGet(1)
                        .i32Const(1)
                        .arrayGet(ts.anyArrType)
                        .localSet(cause)
                        .end();
                c.localGet(msg).localGet(cause).i32Const(0).call(rt.fnMakeExn);
            }
            case "col_list" -> {
                int len = fn.addLocal("len", WasmValType.I32, 3);
                int i = fn.addLocal("i", WasmValType.I32, 3);
                int l = fn.addLocal("l", WasmValType.ref(ts.listType), 3);
                c.localGet(1)
                        .arrayLen()
                        .localTee(len)
                        .i32Const(4)
                        .op(WasmInstr.SimpleOp.I32_GE_S)
                        .if_(WasmValType.I32)
                        .localGet(len)
                        .else_()
                        .i32Const(4)
                        .end()
                        .call(colOps.fnListNew)
                        .localSet(l)
                        .i32Const(0)
                        .localSet(i)
                        .block()
                        .loop()
                        .localGet(i)
                        .localGet(len)
                        .op(WasmInstr.SimpleOp.I32_GE_S)
                        .brIf(1)
                        .localGet(l)
                        .localGet(1)
                        .localGet(i)
                        .arrayGet(ts.anyArrType)
                        .call(colOps.fnListAdd)
                        .drop()
                        .localGet(i)
                        .i32Const(1)
                        .op(WasmInstr.SimpleOp.I32_ADD)
                        .localSet(i)
                        .br(0)
                        .end()
                        .end()
                        .localGet(l);
            }
            case "col_set", "col_sortedset" -> {
                int sorted = "col_sortedset".equals(name) ? 1 : 0;
                int len = fn.addLocal("len", WasmValType.I32, 3);
                int i = fn.addLocal("i", WasmValType.I32, 3);
                int s = fn.addLocal("s", WasmValType.ref(ts.setType), 3);
                c.localGet(1)
                        .arrayLen()
                        .localSet(len)
                        .i32Const(sorted)
                        .localGet(len)
                        .call(colOps.fnSetNew)
                        .localSet(s)
                        .i32Const(0)
                        .localSet(i)
                        .block()
                        .loop()
                        .localGet(i)
                        .localGet(len)
                        .op(WasmInstr.SimpleOp.I32_GE_S)
                        .brIf(1)
                        .localGet(s)
                        .localGet(1)
                        .localGet(i)
                        .arrayGet(ts.anyArrType)
                        .i32Const(0)
                        .call(colOps.fnSetAdd)
                        .drop()
                        .localGet(i)
                        .i32Const(1)
                        .op(WasmInstr.SimpleOp.I32_ADD)
                        .localSet(i)
                        .br(0)
                        .end()
                        .end()
                        .localGet(s);
            }
            case "col_map", "col_sortedmap" -> {
                int sorted = "col_sortedmap".equals(name) ? 1 : 0;
                int len = fn.addLocal("len", WasmValType.I32, 3);
                int i = fn.addLocal("i", WasmValType.I32, 3);
                int m = fn.addLocal("m", WasmValType.ref(ts.mapType), 3);
                int e = fn.addLocal("e", ts.anyRef(), 3);
                c.localGet(1)
                        .arrayLen()
                        .localSet(len)
                        .i32Const(sorted)
                        .localGet(len)
                        .call(colOps.fnMapNew)
                        .localSet(m)
                        .i32Const(0)
                        .localSet(i)
                        .block()
                        .loop()
                        .localGet(i)
                        .localGet(len)
                        .op(WasmInstr.SimpleOp.I32_GE_S)
                        .brIf(1)
                        .localGet(1)
                        .localGet(i)
                        .arrayGet(ts.anyArrType)
                        .localSet(e)
                        .localGet(m);
                if (fnOpenEntryKey >= 0) {
                    c.localGet(e).call(fnOpenEntryKey).localGet(e).call(fnOpenEntryVal);
                } else {
                    c.localGet(e)
                            .refCast(ts.entryType)
                            .structGet(ts.entryType, 0)
                            .localGet(e)
                            .refCast(ts.entryType)
                            .structGet(ts.entryType, 1);
                }
                c.i32Const(0)
                        .call(colOps.fnMapPut)
                        .drop()
                        .localGet(i)
                        .i32Const(1)
                        .op(WasmInstr.SimpleOp.I32_ADD)
                        .localSet(i)
                        .br(0)
                        .end()
                        .end()
                        .localGet(m);
            }
            case "col_entry" -> {
                c.localGet(1)
                        .i32Const(0)
                        .arrayGet(ts.anyArrType)
                        .localGet(1)
                        .i32Const(1)
                        .arrayGet(ts.anyArrType)
                        .call(colOps.fnEntryNew);
            }
            case "col_tuple" -> {
                c.localGet(1).call(tupleOps.fnTupleFromArr);
            }
            default -> {
                rt.emitStringLit(c, "Unsupported built-in: " + name);
                c.i32Const(0).call(rt.fnThrowMsg).unreachable();
            }
        }
    }

    private WasmTupleOpsGen tupleOps;

    public void setCollections(WasmCollectionOpsGen colOps) {
        this.colOps = colOps;
    }

    public void setTuples(WasmTupleOpsGen tupleOps) {
        this.tupleOps = tupleOps;
    }

    public void emitDescribeTypeBody(int fnDescribeSeqType) {
        emitDescribeType(dDescTypeDef, fnDescribeSeqType);
    }

    private void emitDescribeType(WasmModule.FuncDef fn, int fnDescribeSeqType) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).refIsNull().if_();
        rt.emitStringLit(c, "null");
        c.return_().end();
        emitTypeNameCase(c, ts.boxByteType, "byte");
        emitTypeNameCase(c, ts.boxShortType, "short");
        emitTypeNameCase(c, ts.boxIntType, "int");
        emitTypeNameCase(c, ts.boxLongType, "long");
        emitTypeNameCase(c, ts.boxFloat16Type, "float16");
        emitTypeNameCase(c, ts.boxBFloat16Type, "bfloat16");
        emitTypeNameCase(c, ts.boxFloatType, "float");
        emitTypeNameCase(c, ts.boxDoubleType, "double");
        emitTypeNameCase(c, ts.boxBoolType, "bool");
        emitTypeNameCase(c, ts.boxCharType, "char");
        c.localGet(0).refTest(ts.boxFlagSetType).if_();
        rt.emitStringLit(c, "flagset of ");
        c.localGet(0)
                .refCast(ts.boxFlagSetType)
                .structGet(ts.boxFlagSetType, 4)
                .refAsNonNull()
                .call(rt.fnStrConcat)
                .return_()
                .end();
        emitTypeNameCase(c, ts.stringType, "string");
        emitTypeNameCase(c, ts.listType, "list");
        emitTypeNameCase(c, ts.setType, "set");
        emitTypeNameCase(c, ts.mapType, "map");
        emitTypeNameCase(c, ts.entryType, "entry");
        emitTypeNameCase(c, ts.rangeBaseType, "range");
        emitTypeNameCase(c, ts.tupleType, "tuple");
        c.localGet(0)
                .refTest(ts.sliceType)
                .localGet(0)
                .refTest(ts.ndSliceType)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(0)
                .refTest(ts.ndArrayType)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_()
                .localGet(0)
                .call(fnDescribeSeqType)
                .return_()
                .end();
        emitTypeNameCase(c, ts.tensorType, "tensor");
        emitTypeNameCase(c, ts.tensorBuilderType, "tensor.Builder");
        c.localGet(0)
                .refTest(ts.arrayBaseType)
                .if_()
                .localGet(0)
                .refCast(ts.arrayBaseType)
                .structGet(ts.arrayBaseType, 0)
                .structGet(ts.typeDescType, 3)
                .return_()
                .end();
        emitTypeNameCase(c, ts.babbleExnType, "exception");
        c.localGet(0)
                .refTest(ts.objectType)
                .if_()
                .localGet(0)
                .refCast(ts.objectType)
                .structGet(ts.objectType, 0)
                .structGet(ts.vtableType, 1)
                .return_()
                .end();
        c.localGet(0).refTest(ts.classValType).if_();
        rt.emitStringLit(c, "class ");
        c.localGet(0)
                .refCast(ts.classValType)
                .structGet(ts.classValType, 1)
                .call(rt.fnStrConcat)
                .return_()
                .end();
        c.localGet(0).refTest(ts.ifaceValType).if_();
        rt.emitStringLit(c, "interface ");
        c.localGet(0)
                .refCast(ts.ifaceValType)
                .structGet(ts.ifaceValType, 1)
                .call(rt.fnStrConcat)
                .return_()
                .end();
        emitTypeNameCase(c, ts.fnBaseType, "function");
        rt.emitStringLit(c, "any");
    }

    private void emitTypeNameCase(WasmCodeBuilder c, int structType, String label) {
        c.localGet(0).refTest(structType).if_();
        rt.emitStringLit(c, label);
        c.return_().end();
    }

    private void emitConvWrapper(WasmCodeBuilder c, String name, int convFn, int boxFn) {
        c.localGet(1).i32Const(0).arrayGet(ts.anyArrType);
        rt.emitStringLit(c, name);
        c.i32Const(0).call(convFn).call(boxFn);
    }
}
