package org.babblelang.runtime.wasm;

import java.util.List;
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
        this.fnCompareTo = rt.fnStrCmp;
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
        WasmStringTransformOpsGen transforms = new WasmStringTransformOpsGen(ts, rt, arrays, this);
        transforms.emitReplaceChar(dRepChar);
        transforms.emitReplaceStr(dRepStr);
        transforms.emitTrim(dTrim);
        transforms.emitStrip(dStrip);
        transforms.emitCaseConvert(dLower, true);
        transforms.emitCaseConvert(dUpper, false);
        transforms.emitEqualsIgnoreCase(dEqIc);
        transforms.emitRepeat(dRepeat);
        transforms.emitIsBlank(dBlank);
        transforms.emitSplit(dSplit);
        transforms.emitToCharArray(dChars);
    }

    private void emitCharAt(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.ref(ts.charArrType), 3);
        c.localGet(1)
                .localGet(0)
                .structGet(ts.stringType, 0)
                .localTee(arr)
                .arrayLen()
                .op(WasmInstr.SimpleOp.I32_GE_U)
                .if_();
        rt.emitStringLit(c, "String index out of bounds");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(arr).localGet(1).arrayGetU(ts.charArrType);
    }

    private void emitSubstring(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.ref(ts.charArrType), 4);
        int len = fn.addLocal("len", WasmValType.I32, 4);
        int subLen = fn.addLocal("subLen", WasmValType.I32, 4);
        int out = fn.addLocal("out", WasmValType.ref(ts.charArrType), 4);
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
        // Fast paths: full string -> return s; empty slice -> return G_EMPTY_STR.
        c.localGet(1)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .localGet(2)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .return_()
                .end();
        c.localGet(2)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localTee(subLen)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .globalGet(rt.gEmptyStr)
                .return_()
                .end();
        c.localGet(subLen)
                .arrayNewDefault(ts.charArrType)
                .localTee(out)
                .i32Const(0)
                .localGet(arr)
                .localGet(1)
                .localGet(subLen)
                .arrayCopy(ts.charArrType, ts.charArrType);
        c.localGet(out).i32Const(0).i32Const(0).structNew(ts.stringType);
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
        int sArr = fn.addLocal("sArr", WasmValType.ref(ts.charArrType), 3);
        int nArr = fn.addLocal("nArr", WasmValType.ref(ts.charArrType), 3);
        int sLen = fn.addLocal("sLen", WasmValType.I32, 3);
        int nLen = fn.addLocal("nLen", WasmValType.I32, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int j = fn.addLocal("j", WasmValType.I32, 3);
        int limit = fn.addLocal("limit", WasmValType.I32, 3);
        int first = fn.addLocal("first", WasmValType.I32, 3);

        c.localGet(0).structGet(ts.stringType, 0).localTee(sArr).arrayLen().localSet(sLen);
        c.localGet(1).structGet(ts.stringType, 0).localTee(nArr).arrayLen().localSet(nLen);
        c.localGet(2)
                .i32Const(0)
                .localGet(2)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .select()
                .localSet(i);
        c.localGet(nLen)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(i)
                .localGet(sLen)
                .localGet(i)
                .localGet(sLen)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .select()
                .return_()
                .end();
        c.localGet(sLen).localGet(nLen).op(WasmInstr.SimpleOp.I32_SUB).localSet(limit);
        c.localGet(i)
                .localGet(limit)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .i32Const(-1)
                .return_()
                .end();
        // Hoist needle[0] for a tight single-char skip scan before comparing j = 1..nLen-1.
        c.localGet(nArr).i32Const(0).arrayGetU(ts.charArrType).localSet(first);
        c.loop()
                // Skip until sArr[i] == first or i > limit
                .block()
                .loop()
                .localGet(i)
                .localGet(limit)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .i32Const(-1)
                .return_()
                .end()
                .localGet(sArr)
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localGet(first)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .brIf(1)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end()
                // Verify remaining chars j = 1..nLen-1
                .i32Const(1)
                .localSet(j)
                .block()
                .loop()
                .localGet(j)
                .localGet(nLen)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(i)
                .return_()
                .end()
                .localGet(sArr)
                .localGet(i)
                .localGet(j)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arrayGetU(ts.charArrType)
                .localGet(nArr)
                .localGet(j)
                .arrayGetU(ts.charArrType)
                .op(WasmInstr.SimpleOp.I32_NE)
                .brIf(1)
                .localGet(j)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(j)
                .br(0)
                .end()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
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
        int sArr = fn.addLocal("sArr", WasmValType.ref(ts.charArrType), 3);
        int nArr = fn.addLocal("nArr", WasmValType.ref(ts.charArrType), 3);
        int sLen = fn.addLocal("sLen", WasmValType.I32, 3);
        int nLen = fn.addLocal("nLen", WasmValType.I32, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int j = fn.addLocal("j", WasmValType.I32, 3);
        int maxStart = fn.addLocal("maxStart", WasmValType.I32, 3);
        int first = fn.addLocal("first", WasmValType.I32, 3);

        c.localGet(0).structGet(ts.stringType, 0).localTee(sArr).arrayLen().localSet(sLen);
        c.localGet(1).structGet(ts.stringType, 0).localTee(nArr).arrayLen().localSet(nLen);
        c.localGet(sLen).localGet(nLen).op(WasmInstr.SimpleOp.I32_SUB).localSet(maxStart);
        c.localGet(maxStart)
                .localGet(2)
                .localGet(2)
                .localGet(maxStart)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .select()
                .localTee(i)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .i32Const(-1)
                .return_()
                .end();
        c.localGet(nLen).op(WasmInstr.SimpleOp.I32_EQZ).if_().localGet(i).return_().end();
        c.localGet(nArr).i32Const(0).arrayGetU(ts.charArrType).localSet(first);
        c.loop()
                .block()
                .loop()
                .localGet(i)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .i32Const(-1)
                .return_()
                .end()
                .localGet(sArr)
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localGet(first)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .brIf(1)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(i)
                .br(0)
                .end()
                .end()
                .i32Const(1)
                .localSet(j)
                .block()
                .loop()
                .localGet(j)
                .localGet(nLen)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(i)
                .return_()
                .end()
                .localGet(sArr)
                .localGet(i)
                .localGet(j)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arrayGetU(ts.charArrType)
                .localGet(nArr)
                .localGet(j)
                .arrayGetU(ts.charArrType)
                .op(WasmInstr.SimpleOp.I32_NE)
                .brIf(1)
                .localGet(j)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(j)
                .br(0)
                .end()
                .end()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(i)
                .br(0)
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
}
