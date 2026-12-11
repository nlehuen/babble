package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Generates portable {@code string} operations over WasmGC {@code $String} ({@code (array (mut
 * i16))}, {@code BIP025-D4}, {@code BIP025-I3}) with exact UTF-16 Java {@code String} semantics.
 */
public final class WasmStringOpsGen {

    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmArrayOpsGen arrays;

    public final int fnCharAt;
    public final int fnSubstring;
    public final int fnIndexOfChar;
    public final int fnIndexOfStr;
    public final int fnLastIndexOfChar;
    public final int fnLastIndexOfStr;
    public final int fnStartsWith;
    public final int fnEndsWith;
    public final int fnReplaceChar;
    public final int fnReplaceStr;
    public final int fnTrim;
    public final int fnStrip;
    public final int fnToLower;
    public final int fnToUpper;
    public final int fnEqualsIgnoreCase;
    public final int fnCompareTo;
    public final int fnRepeat;
    public final int fnIsBlank;
    public final int fnSplit;
    public final int fnToCharArray;

    public WasmStringOpsGen(
            WasmModule mod, WasmTypeSystem ts, WasmRuntimeGen rt, WasmArrayOpsGen arrays) {

        this.ts = ts;
        this.rt = rt;
        this.arrays = arrays;

        WasmValType refStr = WasmValType.ref(ts.stringType);
        WasmValType refAny = ts.anyRef();

        WasmModule.FuncDef dCharAt =
                mod.addFunction(
                        "str_charAt",
                        ts.internFuncType(
                                List.of(refStr, WasmValType.I32, WasmValType.I32),
                                List.of(WasmValType.I32)),
                        List.of("s", "idx", "line"));
        WasmModule.FuncDef dSub =
                mod.addFunction(
                        "str_substring",
                        ts.internFuncType(
                                List.of(refStr, WasmValType.I32, WasmValType.I32, WasmValType.I32),
                                List.of(refStr)),
                        List.of("s", "start", "end", "line"));
        WasmModule.FuncDef dIdxChar =
                mod.addFunction(
                        "str_indexOfChar",
                        ts.internFuncType(
                                List.of(refStr, WasmValType.I32, WasmValType.I32),
                                List.of(WasmValType.I32)),
                        List.of("s", "ch", "from"));
        WasmModule.FuncDef dIdxStr =
                mod.addFunction(
                        "str_indexOfStr",
                        ts.internFuncType(
                                List.of(refStr, refStr, WasmValType.I32), List.of(WasmValType.I32)),
                        List.of("s", "needle", "from"));
        WasmModule.FuncDef dLastChar =
                mod.addFunction(
                        "str_lastIndexOfChar",
                        ts.internFuncType(
                                List.of(refStr, WasmValType.I32, WasmValType.I32),
                                List.of(WasmValType.I32)),
                        List.of("s", "ch", "from"));
        WasmModule.FuncDef dLastStr =
                mod.addFunction(
                        "str_lastIndexOfStr",
                        ts.internFuncType(
                                List.of(refStr, refStr, WasmValType.I32), List.of(WasmValType.I32)),
                        List.of("s", "needle", "from"));
        WasmModule.FuncDef dStarts =
                mod.addFunction(
                        "str_startsWith",
                        ts.internFuncType(
                                List.of(refStr, refStr, WasmValType.I32), List.of(WasmValType.I32)),
                        List.of("s", "prefix", "offset"));
        WasmModule.FuncDef dEnds =
                mod.addFunction(
                        "str_endsWith",
                        ts.internFuncType(List.of(refStr, refStr), List.of(WasmValType.I32)),
                        List.of("s", "suffix"));
        WasmModule.FuncDef dRepChar =
                mod.addFunction(
                        "str_replaceChar",
                        ts.internFuncType(
                                List.of(refStr, WasmValType.I32, WasmValType.I32), List.of(refStr)),
                        List.of("s", "oldCh", "newCh"));
        WasmModule.FuncDef dRepStr =
                mod.addFunction(
                        "str_replaceStr",
                        ts.internFuncType(List.of(refStr, refStr, refStr), List.of(refStr)),
                        List.of("s", "target", "repl"));
        WasmModule.FuncDef dTrim =
                mod.addFunction(
                        "str_trim",
                        ts.internFuncType(List.of(refStr), List.of(refStr)),
                        List.of("s"));
        WasmModule.FuncDef dStrip =
                mod.addFunction(
                        "str_stripWs",
                        ts.internFuncType(List.of(refStr), List.of(refStr)),
                        List.of("s"));
        WasmModule.FuncDef dLower =
                mod.addFunction(
                        "str_toLower",
                        ts.internFuncType(List.of(refStr), List.of(refStr)),
                        List.of("s"));
        WasmModule.FuncDef dUpper =
                mod.addFunction(
                        "str_toUpper",
                        ts.internFuncType(List.of(refStr), List.of(refStr)),
                        List.of("s"));
        WasmModule.FuncDef dEqIc =
                mod.addFunction(
                        "str_equalsIgnoreCase",
                        ts.internFuncType(List.of(refStr, refAny), List.of(WasmValType.I32)),
                        List.of("a", "b"));
        WasmModule.FuncDef dCmp =
                mod.addFunction(
                        "str_compareTo",
                        ts.internFuncType(List.of(refStr, refStr), List.of(WasmValType.I32)),
                        List.of("a", "b"));
        WasmModule.FuncDef dRepeat =
                mod.addFunction(
                        "str_repeat",
                        ts.internFuncType(
                                List.of(refStr, WasmValType.I32, WasmValType.I32), List.of(refStr)),
                        List.of("s", "count", "line"));
        WasmModule.FuncDef dBlank =
                mod.addFunction(
                        "str_isBlank",
                        ts.internFuncType(List.of(refStr), List.of(WasmValType.I32)),
                        List.of("s"));
        WasmModule.FuncDef dSplit =
                mod.addFunction(
                        "str_split",
                        ts.internFuncType(
                                List.of(refStr, refStr, WasmValType.I32),
                                List.of(WasmValType.ref(ts.refArrayType))),
                        List.of("s", "delim", "limit"));
        WasmModule.FuncDef dChars =
                mod.addFunction(
                        "str_toCharArray",
                        ts.internFuncType(
                                List.of(refStr), List.of(WasmValType.ref(ts.charArrayType))),
                        List.of("s"));

        this.fnCharAt = dCharAt.funcIndex();
        this.fnSubstring = dSub.funcIndex();
        this.fnIndexOfChar = dIdxChar.funcIndex();
        this.fnIndexOfStr = dIdxStr.funcIndex();
        this.fnLastIndexOfChar = dLastChar.funcIndex();
        this.fnLastIndexOfStr = dLastStr.funcIndex();
        this.fnStartsWith = dStarts.funcIndex();
        this.fnEndsWith = dEnds.funcIndex();
        this.fnReplaceChar = dRepChar.funcIndex();
        this.fnReplaceStr = dRepStr.funcIndex();
        this.fnTrim = dTrim.funcIndex();
        this.fnStrip = dStrip.funcIndex();
        this.fnToLower = dLower.funcIndex();
        this.fnToUpper = dUpper.funcIndex();
        this.fnEqualsIgnoreCase = dEqIc.funcIndex();
        this.fnCompareTo = dCmp.funcIndex();
        this.fnRepeat = dRepeat.funcIndex();
        this.fnIsBlank = dBlank.funcIndex();
        this.fnSplit = dSplit.funcIndex();
        this.fnToCharArray = dChars.funcIndex();

        emitCharAt(dCharAt);
        emitSubstring(dSub);
        emitIndexOfChar(dIdxChar);
        emitIndexOfStr(dIdxStr);
        emitLastIndexOfChar(dLastChar);
        emitLastIndexOfStr(dLastStr);
        emitStartsWith(dStarts);
        emitEndsWith(dEnds);
        emitReplaceChar(dRepChar);
        emitReplaceStr(dRepStr);
        emitTrim(dTrim);
        emitStrip(dStrip);
        emitCaseConvert(dLower, true);
        emitCaseConvert(dUpper, false);
        emitEqualsIgnoreCase(dEqIc);
        emitCompareTo(dCmp);
        emitRepeat(dRepeat);
        emitIsBlank(dBlank);
        emitSplit(dSplit);
        emitToCharArray(dChars);
    }

    private void emitCharAt(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.charArrType), 3);
        c.localGet(0).structGet(ts.stringType, 0).localTee(arr).arrayLen();
        c.localGet(1).i32Const(0).op(WasmInstr.SimpleOp.I32_LT_S);
        c.localGet(1).localGet(arr).refAsNonNull().arrayLen().op(WasmInstr.SimpleOp.I32_GE_S);
        c.op(WasmInstr.SimpleOp.I32_OR).if_();
        rt.emitStringLit(c, "String index out of bounds");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();
        c.drop().localGet(arr).refAsNonNull().localGet(1).arrayGetU(ts.charArrType);
    }

    private void emitSubstring(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.charArrType), 4);
        int len = fn.addLocal("len", WasmValType.I32, 4);
        int subLen = fn.addLocal("subLen", WasmValType.I32, 4);
        int out = fn.addLocal("out", WasmValType.refNull(ts.charArrType), 4);
        c.localGet(0).structGet(ts.stringType, 0).localTee(arr).arrayLen().localSet(len);
        // Bounds: start < 0 || end > len || start > end
        c.localGet(1)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .localGet(2)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(1)
                .localGet(2)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "String index out of bounds");
        c.localGet(3).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(2)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localTee(subLen)
                .arrayNewDefault(ts.charArrType)
                .localTee(out)
                .i32Const(0)
                .localGet(arr)
                .refAsNonNull()
                .localGet(1)
                .localGet(subLen)
                .arrayCopy(ts.charArrType, ts.charArrType);
        c.localGet(out).refAsNonNull().i32Const(0).i32Const(0).structNew(ts.stringType);
    }

    private void emitIndexOfChar(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.charArrType), 3);
        int len = fn.addLocal("len", WasmValType.I32, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int hi = fn.addLocal("hi", WasmValType.I32, 3);
        int lo = fn.addLocal("lo", WasmValType.I32, 3);
        c.localGet(0).structGet(ts.stringType, 0).localTee(arr).arrayLen().localSet(len);
        c.localGet(2)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .i32Const(0)
                .localSet(i)
                .else_()
                .localGet(2)
                .localSet(i)
                .end();
        // Supplementary code points (0x10000..0x10FFFF) match UTF-16 surrogate pairs.
        c.localGet(1)
                .i32Const(0x10000)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(1)
                .i32Const(0x10FFFF)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .i32Const(-1)
                .return_()
                .end()
                .localGet(1)
                .i32Const(0x10000)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(10)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .i32Const(0xD800)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(hi)
                .localGet(1)
                .i32Const(0x10000)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(0x3FF)
                .op(WasmInstr.SimpleOp.I32_AND)
                .i32Const(0xDC00)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(lo)
                .loop()
                .localGet(i)
                .localGet(len)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localGet(hi)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arrayGetU(ts.charArrType)
                .localGet(lo)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(i)
                .return_()
                .end()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end()
                .i32Const(-1)
                .return_()
                .end();
        c.loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(i)
                .return_()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.i32Const(-1);
    }

    private void emitIndexOfStr(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sArr = fn.addLocal("sArr", WasmValType.refNull(ts.charArrType), 3);
        int nArr = fn.addLocal("nArr", WasmValType.refNull(ts.charArrType), 3);
        int sLen = fn.addLocal("sLen", WasmValType.I32, 3);
        int nLen = fn.addLocal("nLen", WasmValType.I32, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int j = fn.addLocal("j", WasmValType.I32, 3);
        int limit = fn.addLocal("limit", WasmValType.I32, 3);
        int ok = fn.addLocal("ok", WasmValType.I32, 3);

        c.localGet(0).structGet(ts.stringType, 0).localTee(sArr).arrayLen().localSet(sLen);
        c.localGet(1).structGet(ts.stringType, 0).localTee(nArr).arrayLen().localSet(nLen);
        c.localGet(2)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .i32Const(0)
                .localSet(i)
                .else_()
                .localGet(2)
                .localSet(i)
                .end();
        c.localGet(nLen)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(i)
                .localGet(sLen)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(sLen)
                .return_()
                .end()
                .localGet(i)
                .return_()
                .end();
        c.localGet(sLen).localGet(nLen).op(WasmInstr.SimpleOp.I32_SUB).localSet(limit);
        c.loop()
                .localGet(i)
                .localGet(limit)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .if_()
                .i32Const(1)
                .localSet(ok)
                .i32Const(0)
                .localSet(j)
                .block()
                .loop()
                .localGet(j)
                .localGet(nLen)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(sArr)
                .refAsNonNull()
                .localGet(i)
                .localGet(j)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arrayGetU(ts.charArrType)
                .localGet(nArr)
                .refAsNonNull()
                .localGet(j)
                .arrayGetU(ts.charArrType)
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .localSet(ok)
                .br(3)
                .end()
                .localGet(j)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(j)
                .br(1)
                .end()
                .end()
                .end()
                .localGet(ok)
                .if_()
                .localGet(i)
                .return_()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.i32Const(-1);
    }

    private void emitLastIndexOfChar(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.charArrType), 3);
        int len = fn.addLocal("len", WasmValType.I32, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int hi = fn.addLocal("hi", WasmValType.I32, 3);
        int lo = fn.addLocal("lo", WasmValType.I32, 3);
        c.localGet(0).structGet(ts.stringType, 0).localTee(arr).arrayLen().localSet(len);
        c.localGet(1)
                .i32Const(0x10000)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(1)
                .i32Const(0x10FFFF)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .i32Const(-1)
                .return_()
                .end()
                .localGet(1)
                .i32Const(0x10000)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(10)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .i32Const(0xD800)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(hi)
                .localGet(1)
                .i32Const(0x10000)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(0x3FF)
                .op(WasmInstr.SimpleOp.I32_AND)
                .i32Const(0xDC00)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(lo)
                .localGet(2)
                .localGet(len)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localTee(i)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(2)
                .localSet(i)
                .end()
                .loop()
                .localGet(i)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localGet(hi)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arrayGetU(ts.charArrType)
                .localGet(lo)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(i)
                .return_()
                .end()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(i)
                .br(1)
                .end()
                .end()
                .i32Const(-1)
                .return_()
                .end();
        c.localGet(2).localGet(len).i32Const(1).op(WasmInstr.SimpleOp.I32_SUB).localTee(i);
        c.op(WasmInstr.SimpleOp.I32_LT_S).if_().localGet(2).localSet(i).end();
        c.loop()
                .localGet(i)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(i)
                .return_()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.i32Const(-1);
    }

    private void emitLastIndexOfStr(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sArr = fn.addLocal("sArr", WasmValType.refNull(ts.charArrType), 3);
        int nArr = fn.addLocal("nArr", WasmValType.refNull(ts.charArrType), 3);
        int sLen = fn.addLocal("sLen", WasmValType.I32, 3);
        int nLen = fn.addLocal("nLen", WasmValType.I32, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int j = fn.addLocal("j", WasmValType.I32, 3);
        int maxStart = fn.addLocal("maxStart", WasmValType.I32, 3);
        int ok = fn.addLocal("ok", WasmValType.I32, 3);

        c.localGet(0).structGet(ts.stringType, 0).localTee(sArr).arrayLen().localSet(sLen);
        c.localGet(1).structGet(ts.stringType, 0).localTee(nArr).arrayLen().localSet(nLen);
        c.localGet(sLen).localGet(nLen).op(WasmInstr.SimpleOp.I32_SUB).localSet(maxStart);
        c.localGet(2)
                .localGet(maxStart)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(maxStart)
                .localSet(i)
                .else_()
                .localGet(2)
                .localSet(i)
                .end();
        c.loop()
                .localGet(i)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .i32Const(1)
                .localSet(ok)
                .i32Const(0)
                .localSet(j)
                .block()
                .loop()
                .localGet(j)
                .localGet(nLen)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(sArr)
                .refAsNonNull()
                .localGet(i)
                .localGet(j)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arrayGetU(ts.charArrType)
                .localGet(nArr)
                .refAsNonNull()
                .localGet(j)
                .arrayGetU(ts.charArrType)
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .localSet(ok)
                .br(3)
                .end()
                .localGet(j)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(j)
                .br(1)
                .end()
                .end()
                .end()
                .localGet(ok)
                .if_()
                .localGet(i)
                .return_()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.i32Const(-1);
    }

    private void emitStartsWith(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sArr = fn.addLocal("sArr", WasmValType.refNull(ts.charArrType), 3);
        int pArr = fn.addLocal("pArr", WasmValType.refNull(ts.charArrType), 3);
        int sLen = fn.addLocal("sLen", WasmValType.I32, 3);
        int pLen = fn.addLocal("pLen", WasmValType.I32, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        c.localGet(0).structGet(ts.stringType, 0).localTee(sArr).arrayLen().localSet(sLen);
        c.localGet(1).structGet(ts.stringType, 0).localTee(pArr).arrayLen().localSet(pLen);
        c.localGet(2)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .localGet(pLen)
                .localGet(sLen)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(2)
                .localGet(sLen)
                .localGet(pLen)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.i32Const(0).localSet(i);
        c.loop()
                .localGet(i)
                .localGet(pLen)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(sArr)
                .refAsNonNull()
                .localGet(2)
                .localGet(i)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arrayGetU(ts.charArrType)
                .localGet(pArr)
                .refAsNonNull()
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.i32Const(1);
    }

    private void emitEndsWith(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .localGet(0)
                .structGet(ts.stringType, 0)
                .arrayLen()
                .localGet(1)
                .structGet(ts.stringType, 0)
                .arrayLen()
                .op(WasmInstr.SimpleOp.I32_SUB)
                .call(fnStartsWith);
    }

    private void emitReplaceChar(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.charArrType), 3);
        int len = fn.addLocal("len", WasmValType.I32, 3);
        int out = fn.addLocal("out", WasmValType.refNull(ts.charArrType), 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int ch = fn.addLocal("ch", WasmValType.I32, 3);
        c.localGet(0)
                .structGet(ts.stringType, 0)
                .localTee(arr)
                .arrayLen()
                .localTee(len)
                .arrayNewDefault(ts.charArrType)
                .localSet(out);
        c.i32Const(0).localSet(i);
        c.loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localTee(ch)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(out)
                .refAsNonNull()
                .localGet(i)
                .localGet(2)
                .arraySet(ts.charArrType)
                .else_()
                .localGet(out)
                .refAsNonNull()
                .localGet(i)
                .localGet(ch)
                .arraySet(ts.charArrType)
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.localGet(out).refAsNonNull().i32Const(0).i32Const(0).structNew(ts.stringType);
    }

    private void emitReplaceStr(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sLen = fn.addLocal("sLen", WasmValType.I32, 3);
        int tLen = fn.addLocal("tLen", WasmValType.I32, 3);
        int pos = fn.addLocal("pos", WasmValType.I32, 3);
        int hit = fn.addLocal("hit", WasmValType.I32, 3);
        int res = fn.addLocal("res", WasmValType.refNull(ts.stringType), 3);
        c.localGet(0).structGet(ts.stringType, 0).arrayLen().localSet(sLen);
        c.localGet(1).structGet(ts.stringType, 0).arrayLen().localSet(tLen);
        rt.emitStringLit(c, "");
        c.localSet(res);
        // Empty target: interleave repl between every char
        c.localGet(tLen)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(2)
                .localSet(res)
                .i32Const(0)
                .localSet(pos)
                .loop()
                .localGet(pos)
                .localGet(sLen)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(res)
                .refAsNonNull()
                .localGet(0)
                .localGet(pos)
                .localGet(pos)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .i32Const(0)
                .call(fnSubstring)
                .call(rt.fnStrConcat)
                .localGet(2)
                .call(rt.fnStrConcat)
                .localSet(res)
                .localGet(pos)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(pos)
                .br(1)
                .end()
                .end()
                .localGet(res)
                .refAsNonNull()
                .return_()
                .end();

        c.i32Const(0).localSet(pos);
        c.block()
                .loop()
                .localGet(0)
                .localGet(1)
                .localGet(pos)
                .call(fnIndexOfStr)
                .localTee(hit)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(res)
                .refAsNonNull()
                .localGet(0)
                .localGet(pos)
                .localGet(sLen)
                .i32Const(0)
                .call(fnSubstring)
                .call(rt.fnStrConcat)
                .localSet(res)
                .br(2)
                .end()
                .localGet(res)
                .refAsNonNull()
                .localGet(0)
                .localGet(pos)
                .localGet(hit)
                .i32Const(0)
                .call(fnSubstring)
                .call(rt.fnStrConcat)
                .localGet(2)
                .call(rt.fnStrConcat)
                .localSet(res)
                .localGet(hit)
                .localGet(tLen)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(pos)
                .br(0)
                .end()
                .end();
        c.localGet(res).refAsNonNull();
    }

    private void emitTrim(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.charArrType), 1);
        int start = fn.addLocal("start", WasmValType.I32, 1);
        int end = fn.addLocal("end", WasmValType.I32, 1);
        c.localGet(0).structGet(ts.stringType, 0).localTee(arr).arrayLen().localSet(end);
        c.i32Const(0).localSet(start);
        c.loop()
                .localGet(start)
                .localGet(end)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(start)
                .arrayGetU(ts.charArrType)
                .i32Const(32)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .if_()
                .localGet(start)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(start)
                .br(2)
                .end()
                .end()
                .end();
        c.loop()
                .localGet(end)
                .localGet(start)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(end)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .arrayGetU(ts.charArrType)
                .i32Const(32)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .if_()
                .localGet(end)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(end)
                .br(2)
                .end()
                .end()
                .end();
        c.localGet(0).localGet(start).localGet(end).i32Const(0).call(fnSubstring);
    }

    /** {@code String.strip()}: removes leading and trailing {@code Character.isWhitespace}. */
    private void emitStrip(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.charArrType), 1);
        int start = fn.addLocal("start", WasmValType.I32, 1);
        int end = fn.addLocal("end", WasmValType.I32, 1);
        int ch = fn.addLocal("ch", WasmValType.I32, 1);
        c.localGet(0).structGet(ts.stringType, 0).localTee(arr).arrayLen().localSet(end);
        c.i32Const(0).localSet(start);
        c.loop()
                .localGet(start)
                .localGet(end)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(start)
                .arrayGetU(ts.charArrType)
                .localSet(ch);
        emitIsJavaWhitespace(c, ch);
        c.if_()
                .localGet(start)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(start)
                .br(2)
                .end()
                .end()
                .end();
        c.loop()
                .localGet(end)
                .localGet(start)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(end)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .arrayGetU(ts.charArrType)
                .localSet(ch);
        emitIsJavaWhitespace(c, ch);
        c.if_()
                .localGet(end)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(end)
                .br(2)
                .end()
                .end()
                .end();
        c.localGet(0).localGet(start).localGet(end).i32Const(0).call(fnSubstring);
    }

    private void emitCaseConvert(WasmModule.FuncDef fn, boolean toLower) {
        WasmCodeBuilder c = fn.code();
        if (rt.target == CompilationTarget.WASM_JS) {
            // The host maps the full Unicode range (SpecialCasing expansions such as "ß" -> "SS",
            // final sigma) like java.lang.String; wasm-bare keeps the ASCII mapping below.
            c.localGet(0)
                    .call(rt.fnToExternStr)
                    .call(toLower ? rt.impToLowerCase : rt.impToUpperCase)
                    .call(rt.fnFromExternStr);
            return;
        }
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.charArrType), 1);
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int out = fn.addLocal("out", WasmValType.refNull(ts.charArrType), 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int ch = fn.addLocal("ch", WasmValType.I32, 1);
        int lo = toLower ? 'A' : 'a';
        int hi = toLower ? 'Z' : 'z';
        int delta = toLower ? 32 : -32;
        c.localGet(0)
                .structGet(ts.stringType, 0)
                .localTee(arr)
                .arrayLen()
                .localTee(len)
                .arrayNewDefault(ts.charArrType)
                .localSet(out);
        c.i32Const(0).localSet(i);
        c.loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localTee(ch)
                .i32Const(lo)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .localGet(ch)
                .i32Const(hi)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(ch)
                .i32Const(delta)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(ch)
                .end()
                .localGet(out)
                .refAsNonNull()
                .localGet(i)
                .localGet(ch)
                .arraySet(ts.charArrType)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.localGet(out).refAsNonNull().i32Const(0).i32Const(0).structNew(ts.stringType);
    }

    private void emitEqualsIgnoreCase(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(1)
                .refTest(ts.stringType)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        if (rt.target == CompilationTarget.WASM_JS) {
            c.localGet(0)
                    .call(rt.fnToExternStr)
                    .localGet(1)
                    .refCast(ts.stringType)
                    .call(rt.fnToExternStr)
                    .call(rt.impEqualsIgnoreCase);
            return;
        }
        c.localGet(0)
                .call(fnToLower)
                .localGet(1)
                .refCast(ts.stringType)
                .call(fnToLower)
                .call(rt.fnStrEq);
    }

    private void emitCompareTo(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int aArr = fn.addLocal("aArr", WasmValType.refNull(ts.charArrType), 2);
        int bArr = fn.addLocal("bArr", WasmValType.refNull(ts.charArrType), 2);
        int aLen = fn.addLocal("aLen", WasmValType.I32, 2);
        int bLen = fn.addLocal("bLen", WasmValType.I32, 2);
        int lim = fn.addLocal("lim", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int d = fn.addLocal("d", WasmValType.I32, 2);
        c.localGet(0).structGet(ts.stringType, 0).localTee(aArr).arrayLen().localSet(aLen);
        c.localGet(1).structGet(ts.stringType, 0).localTee(bArr).arrayLen().localSet(bLen);
        c.localGet(aLen)
                .localGet(bLen)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_(WasmValType.I32)
                .localGet(aLen)
                .else_()
                .localGet(bLen)
                .end()
                .localSet(lim);
        c.i32Const(0).localSet(i);
        c.loop()
                .localGet(i)
                .localGet(lim)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(aArr)
                .refAsNonNull()
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localGet(bArr)
                .refAsNonNull()
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localTee(d)
                .if_()
                .localGet(d)
                .return_()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.localGet(aLen).localGet(bLen).op(WasmInstr.SimpleOp.I32_SUB);
    }

    private void emitRepeat(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.charArrType), 3);
        int len = fn.addLocal("len", WasmValType.I32, 3);
        int out = fn.addLocal("out", WasmValType.refNull(ts.charArrType), 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        c.localGet(1).i32Const(0).op(WasmInstr.SimpleOp.I32_LT_S).if_();
        rt.emitStringLit(c, "Negative repeat count");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(0).structGet(ts.stringType, 0).localTee(arr).arrayLen().localSet(len);
        // Guard against len * count overflowing signed i32
        c.localGet(1)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .localGet(len)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(len)
                .i32Const(Integer.MAX_VALUE)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_DIV_S)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_();
        rt.emitStringLit(c, "OutOfMemoryError: Required length exceeds implementation limit");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end().end();
        c.localGet(len)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .arrayNewDefault(ts.charArrType)
                .localSet(out);
        c.i32Const(0).localSet(i);
        c.loop()
                .localGet(i)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(out)
                .refAsNonNull()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .localGet(arr)
                .refAsNonNull()
                .i32Const(0)
                .localGet(len)
                .arrayCopy(ts.charArrType, ts.charArrType)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.localGet(out).refAsNonNull().i32Const(0).i32Const(0).structNew(ts.stringType);
    }

    private void emitIsBlank(WasmModule.FuncDef fn) {
        // Match Java String.isBlank() / Character.isWhitespace(int):
        //   0x09..0x0D, 0x1C..0x20, 0x1680, 0x2000..0x2006, 0x2008..0x200A, 0x2028..0x2029,
        //   0x205F, 0x3000. (Excludes NUL/control chars and NBSP 0x00A0/0x2007/0x202F.)
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.charArrType), 1);
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int ch = fn.addLocal("ch", WasmValType.I32, 1);
        c.localGet(0).structGet(ts.stringType, 0).localTee(arr).arrayLen().localSet(len);
        c.i32Const(0).localSet(i);
        c.loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localTee(ch);
        // Check if `ch` is Java whitespace; if not, return 0.
        // ((ch >= 0x09 && ch <= 0x0D) || (ch >= 0x1C && ch <= 0x20) || ch == 0x1680
        //   || (ch >= 0x2000 && ch <= 0x2006) || (ch >= 0x2008 && ch <= 0x200A)
        //   || ch == 0x2028 || ch == 0x2029 || ch == 0x205F || ch == 0x3000)
        c.drop();
        emitIsJavaWhitespace(c, ch);
        c.op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.i32Const(1);
    }

    /**
     * Pushes whether the UTF-16 unit in local {@code ch} is {@code Character.isWhitespace}: {@code
     * 0x09..0x0D}, {@code 0x1C..0x20}, {@code 0x1680}, {@code 0x2000..0x2006}, {@code
     * 0x2008..0x200A}, {@code 0x2028..0x2029}, {@code 0x205F}, {@code 0x3000}.
     */
    private static void emitIsJavaWhitespace(WasmCodeBuilder c, int ch) {
        c.localGet(ch)
                .i32Const(0x09)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(0x0D - 0x09)
                .op(WasmInstr.SimpleOp.I32_LE_U)
                .localGet(ch)
                .i32Const(0x1C)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(0x20 - 0x1C)
                .op(WasmInstr.SimpleOp.I32_LE_U)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(ch)
                .i32Const(0x1680)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(ch)
                .i32Const(0x2000)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(0x2006 - 0x2000)
                .op(WasmInstr.SimpleOp.I32_LE_U)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(ch)
                .i32Const(0x2008)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(0x200A - 0x2008)
                .op(WasmInstr.SimpleOp.I32_LE_U)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(ch)
                .i32Const(0x2028)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_LE_U)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(ch)
                .i32Const(0x205F)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(ch)
                .i32Const(0x3000)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_OR);
    }

    private void emitSplit(WasmModule.FuncDef fn) {
        // params: 0=s ($String), 1=delim ($String), 2=limit (i32) -> (ref $RefArray)
        // Literal delimiter split matching Java String.split(delim, limit):
        //   limit > 0: at most `limit` parts (last part is unsplit remainder)
        //   limit == 0: unlimited splits, then trim trailing empty strings if any split occurred
        //   limit < 0: unlimited splits, keep all trailing empty strings
        WasmCodeBuilder c = fn.code();
        int sLen = fn.addLocal("sLen", WasmValType.I32, 3);
        int dLen = fn.addLocal("dLen", WasmValType.I32, 3);
        int count = fn.addLocal("count", WasmValType.I32, 3);
        int pos = fn.addLocal("pos", WasmValType.I32, 3);
        int hit = fn.addLocal("hit", WasmValType.I32, 3);
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.anyArrType), 3);
        int trimmed = fn.addLocal("trimmed", WasmValType.refNull(ts.anyArrType), 3);
        int idx = fn.addLocal("idx", WasmValType.I32, 3);
        int trimLen = fn.addLocal("trimLen", WasmValType.I32, 3);

        c.localGet(0).structGet(ts.stringType, 0).arrayLen().localSet(sLen);
        c.localGet(1).structGet(ts.stringType, 0).arrayLen().localSet(dLen);

        // Special case: empty delimiter ""
        c.localGet(dLen).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        // "".split("", *) -> [""]
        c.localGet(sLen)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .i32Const(1)
                .arrayNewDefault(ts.anyArrType)
                .localTee(arr)
                .i32Const(0)
                .localGet(0)
                .arraySet(ts.anyArrType)
                .globalGet(arrays.gTdString)
                .refAsNonNull()
                .localGet(arr)
                .refAsNonNull()
                .i32Const(0)
                .structNew(ts.refArrayType)
                .return_()
                .end();
        // limit == 1 -> [s]
        c.localGet(2)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .i32Const(1)
                .arrayNewDefault(ts.anyArrType)
                .localTee(arr)
                .i32Const(0)
                .localGet(0)
                .arraySet(ts.anyArrType)
                .globalGet(arrays.gTdString)
                .refAsNonNull()
                .localGet(arr)
                .refAsNonNull()
                .i32Const(0)
                .structNew(ts.refArrayType)
                .return_()
                .end();
        // limit == 0 -> sLen single-char strings (no trailing "")
        // limit < 0  -> sLen + 1 strings (each char + trailing "")
        // limit > 1  -> min(limit, sLen + 1) strings (first count-1 chars + remainder)
        c.localGet(2)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(sLen)
                .localSet(count)
                .else_()
                .localGet(2)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(sLen)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(count)
                .else_()
                .localGet(2)
                .localGet(sLen)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_(WasmValType.I32)
                .localGet(2)
                .else_()
                .localGet(sLen)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .end()
                .localSet(count)
                .end()
                .end();
        c.localGet(count).arrayNewDefault(ts.anyArrType).localSet(arr);
        c.i32Const(0).localSet(idx);
        c.loop()
                .localGet(idx)
                .localGet(count)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                // If last slot and limit != 0 -> remainder s.substring(idx, sLen)
                .localGet(idx)
                .localGet(count)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(2)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_NE)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(idx)
                .localGet(0)
                .localGet(idx)
                .localGet(sLen)
                .i32Const(0)
                .call(fnSubstring)
                .arraySet(ts.anyArrType)
                .else_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(idx)
                .localGet(0)
                .localGet(idx)
                .localGet(idx)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .i32Const(0)
                .call(fnSubstring)
                .arraySet(ts.anyArrType)
                .end()
                .localGet(idx)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(idx)
                .br(1)
                .end()
                .end();
        c.globalGet(arrays.gTdString)
                .refAsNonNull()
                .localGet(arr)
                .refAsNonNull()
                .i32Const(0)
                .structNew(ts.refArrayType)
                .return_()
                .end();

        // Non-empty delimiter: Pass 1 - count parts (respecting limit > 0)
        c.i32Const(1).localSet(count);
        c.i32Const(0).localSet(pos);
        c.block()
                .loop()
                .localGet(2)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .localGet(count)
                .localGet(2)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .brIf(1)
                .localGet(0)
                .localGet(1)
                .localGet(pos)
                .call(fnIndexOfStr)
                .localTee(hit)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .brIf(1)
                .localGet(count)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(count)
                .localGet(hit)
                .localGet(dLen)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(pos)
                .br(0)
                .end()
                .end();

        // Pass 2 - populate arr[0..count)
        c.localGet(count).arrayNewDefault(ts.anyArrType).localSet(arr);
        c.i32Const(0).localSet(pos);
        c.i32Const(0).localSet(idx);
        c.block()
                .loop()
                .localGet(idx)
                .localGet(count)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(arr)
                .refAsNonNull()
                .localGet(idx)
                .localGet(0)
                .localGet(pos)
                .localGet(sLen)
                .i32Const(0)
                .call(fnSubstring)
                .arraySet(ts.anyArrType)
                .br(2)
                .end()
                .localGet(0)
                .localGet(1)
                .localGet(pos)
                .call(fnIndexOfStr)
                .localSet(hit)
                .localGet(arr)
                .refAsNonNull()
                .localGet(idx)
                .localGet(0)
                .localGet(pos)
                .localGet(hit)
                .i32Const(0)
                .call(fnSubstring)
                .arraySet(ts.anyArrType)
                .localGet(idx)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(idx)
                .localGet(hit)
                .localGet(dLen)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(pos)
                .br(0)
                .end()
                .end();

        // If limit == 0 and at least one split occurred (count > 1), trim trailing empty strings
        c.localGet(2)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .localGet(count)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(count)
                .localSet(trimLen)
                .block()
                .loop()
                .localGet(trimLen)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .brIf(1)
                .localGet(arr)
                .refAsNonNull()
                .localGet(trimLen)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .arrayGet(ts.anyArrType)
                .refCast(ts.stringType)
                .structGet(ts.stringType, 0)
                .arrayLen()
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_NE)
                .brIf(1)
                .localGet(trimLen)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(trimLen)
                .br(0)
                .end()
                .end()
                .localGet(trimLen)
                .localGet(count)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(trimLen)
                .arrayNewDefault(ts.anyArrType)
                .localTee(trimmed)
                .i32Const(0)
                .localGet(arr)
                .refAsNonNull()
                .i32Const(0)
                .localGet(trimLen)
                .arrayCopy(ts.anyArrType, ts.anyArrType)
                .localGet(trimmed)
                .localSet(arr)
                .end()
                .end();

        c.globalGet(arrays.gTdString)
                .refAsNonNull()
                .localGet(arr)
                .refAsNonNull()
                .i32Const(0)
                .structNew(ts.refArrayType);
    }

    private void emitToCharArray(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int src = fn.addLocal("src", WasmValType.refNull(ts.charArrType), 1);
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int dst = fn.addLocal("dst", WasmValType.refNull(ts.charArrType), 1);
        c.localGet(0)
                .structGet(ts.stringType, 0)
                .localTee(src)
                .arrayLen()
                .localTee(len)
                .arrayNewDefault(ts.charArrType)
                .localTee(dst)
                .i32Const(0)
                .localGet(src)
                .refAsNonNull()
                .i32Const(0)
                .localGet(len)
                .arrayCopy(ts.charArrType, ts.charArrType);
        c.globalGet(arrays.gTdChar)
                .refAsNonNull()
                .localGet(dst)
                .refAsNonNull()
                .i32Const(0)
                .structNew(ts.charArrayType);
    }
}
