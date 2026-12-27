package org.babblelang.runtime.wasm;

import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Emits portable string transformation, case-folding, trimming, repeating, and splitting runtime
 * helpers for {@link WasmStringOpsGen} ({@code BIP025-I3}, {@code BIP073-I3}).
 */
final class WasmStringTransformOpsGen {
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmArrayOpsGen arrays;
    private final WasmStringOpsGen strings;

    WasmStringTransformOpsGen(
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmArrayOpsGen arrays,
            WasmStringOpsGen strings) {
        this.ts = ts;
        this.rt = rt;
        this.arrays = arrays;
        this.strings = strings;
    }

    void emitReplaceChar(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.ref(ts.charArrType), 3);
        int len = fn.addLocal("len", WasmValType.I32, 3);
        int out = fn.addLocal("out", WasmValType.ref(ts.charArrType), 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int ch = fn.addLocal("ch", WasmValType.I32, 3);
        c.localGet(1).localGet(2).op(WasmInstr.SimpleOp.I32_EQ).if_().localGet(0).return_().end();
        c.localGet(0).structGet(ts.stringType, 0).localTee(arr).arrayLen().localSet(len);
        // Scan for first match; return s unchanged if oldCh does not occur.
        c.i32Const(0).localSet(i);
        c.block()
                .loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(0)
                .return_()
                .end()
                .localGet(arr)
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .brIf(1)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end();
        c.localGet(len).arrayNewDefault(ts.charArrType).localSet(out);
        c.localGet(i)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(out)
                .i32Const(0)
                .localGet(arr)
                .i32Const(0)
                .localGet(i)
                .arrayCopy(ts.charArrType, ts.charArrType)
                .end();
        c.loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(out)
                .localGet(i)
                .localGet(2)
                .localGet(arr)
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localTee(ch)
                .localGet(ch)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .select()
                .arraySet(ts.charArrType)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.localGet(out).i32Const(0).i32Const(0).structNew(ts.stringType);
    }

    void emitReplaceStr(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sArr = fn.addLocal("sArr", WasmValType.ref(ts.charArrType), 3);
        int rArr = fn.addLocal("rArr", WasmValType.ref(ts.charArrType), 3);
        int sLen = fn.addLocal("sLen", WasmValType.I32, 3);
        int tLen = fn.addLocal("tLen", WasmValType.I32, 3);
        int rLen = fn.addLocal("rLen", WasmValType.I32, 3);
        int pos = fn.addLocal("pos", WasmValType.I32, 3);
        int hit = fn.addLocal("hit", WasmValType.I32, 3);
        int firstHit = fn.addLocal("firstHit", WasmValType.I32, 3);
        int count = fn.addLocal("count", WasmValType.I32, 3);
        int outLen = fn.addLocal("outLen", WasmValType.I32, 3);
        int dst = fn.addLocal("dst", WasmValType.I32, 3);
        int chunk = fn.addLocal("chunk", WasmValType.I32, 3);
        int out = fn.addLocal("out", WasmValType.ref(ts.charArrType), 3);

        c.localGet(0).structGet(ts.stringType, 0).localTee(sArr).arrayLen().localSet(sLen);
        c.localGet(1).structGet(ts.stringType, 0).arrayLen().localSet(tLen);
        c.localGet(2).structGet(ts.stringType, 0).localTee(rArr).arrayLen().localSet(rLen);

        // Empty target: interleave repl between every char in a single exact-sized allocation.
        c.localGet(tLen).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.localGet(rLen).op(WasmInstr.SimpleOp.I32_EQZ).if_().localGet(0).return_().end();
        c.localGet(sLen)
                .localGet(sLen)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localGet(rLen)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arrayNewDefault(ts.charArrType)
                .localSet(out);
        c.localGet(out)
                .i32Const(0)
                .localGet(rArr)
                .i32Const(0)
                .localGet(rLen)
                .arrayCopy(ts.charArrType, ts.charArrType);
        c.localGet(rLen).localSet(dst);
        c.i32Const(0).localSet(pos);
        c.loop()
                .localGet(pos)
                .localGet(sLen)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(out)
                .localGet(dst)
                .localGet(sArr)
                .localGet(pos)
                .arrayGetU(ts.charArrType)
                .arraySet(ts.charArrType)
                .localGet(dst)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localTee(dst)
                .drop()
                .localGet(out)
                .localGet(dst)
                .localGet(rArr)
                .i32Const(0)
                .localGet(rLen)
                .arrayCopy(ts.charArrType, ts.charArrType)
                .localGet(dst)
                .localGet(rLen)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(dst)
                .localGet(pos)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(pos)
                .br(1)
                .end()
                .end();
        c.localGet(out).i32Const(0).i32Const(0).structNew(ts.stringType).return_().end();

        // Non-empty target: return s immediately if target never occurs.
        c.localGet(0)
                .localGet(1)
                .i32Const(0)
                .call(strings.fnIndexOfStr)
                .localTee(firstHit)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(0)
                .return_()
                .end();

        // Pass 1: count total occurrences so we allocate the exact output $CharArr once.
        c.i32Const(1).localSet(count);
        c.localGet(firstHit).localGet(tLen).op(WasmInstr.SimpleOp.I32_ADD).localSet(pos);
        c.block()
                .loop()
                .localGet(0)
                .localGet(1)
                .localGet(pos)
                .call(strings.fnIndexOfStr)
                .localTee(hit)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .brIf(1)
                .localGet(count)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(count)
                .localGet(hit)
                .localGet(tLen)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(pos)
                .br(0)
                .end()
                .end();

        c.localGet(sLen)
                .localGet(count)
                .localGet(rLen)
                .localGet(tLen)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localTee(outLen)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .globalGet(rt.gEmptyStr)
                .return_()
                .end();

        // Pass 2: assemble output directly into a single $CharArr via array.copy.
        c.localGet(outLen).arrayNewDefault(ts.charArrType).localSet(out);
        c.i32Const(0).localSet(pos);
        c.i32Const(0).localSet(dst);
        c.localGet(firstHit).localSet(hit);
        c.block()
                .loop()
                .localGet(hit)
                .localGet(pos)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localTee(chunk)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(out)
                .localGet(dst)
                .localGet(sArr)
                .localGet(pos)
                .localGet(chunk)
                .arrayCopy(ts.charArrType, ts.charArrType)
                .localGet(dst)
                .localGet(chunk)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(dst)
                .end()
                .localGet(rLen)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(out)
                .localGet(dst)
                .localGet(rArr)
                .i32Const(0)
                .localGet(rLen)
                .arrayCopy(ts.charArrType, ts.charArrType)
                .localGet(dst)
                .localGet(rLen)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(dst)
                .end()
                .localGet(hit)
                .localGet(tLen)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localTee(pos)
                .drop()
                .localGet(0)
                .localGet(1)
                .localGet(pos)
                .call(strings.fnIndexOfStr)
                .localTee(hit)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .brIf(1)
                .br(0)
                .end()
                .end();
        c.localGet(sLen)
                .localGet(pos)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localTee(chunk)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(out)
                .localGet(dst)
                .localGet(sArr)
                .localGet(pos)
                .localGet(chunk)
                .arrayCopy(ts.charArrType, ts.charArrType)
                .end();
        c.localGet(out).i32Const(0).i32Const(0).structNew(ts.stringType);
    }

    void emitTrim(WasmModule.FuncDef fn) {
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
        c.localGet(0).localGet(start).localGet(end).i32Const(0).call(strings.fnSubstring);
    }

    /** {@code String.strip()}: removes leading and trailing {@code Character.isWhitespace}. */
    void emitStrip(WasmModule.FuncDef fn) {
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
        c.localGet(0).localGet(start).localGet(end).i32Const(0).call(strings.fnSubstring);
    }

    void emitCaseConvert(WasmModule.FuncDef fn, boolean toLower) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.ref(ts.charArrType), 1);
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int out = fn.addLocal("out", WasmValType.ref(ts.charArrType), 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int ch = fn.addLocal("ch", WasmValType.I32, 1);
        int lo = toLower ? 'A' : 'a';
        int delta = toLower ? 32 : -32;
        boolean jsFallback = rt.target == CompilationTarget.WASM_JS;

        c.localGet(0).structGet(ts.stringType, 0).localTee(arr).arrayLen().localSet(len);
        // Fast ASCII scan: return s unchanged if all ASCII chars are already in target case;
        // on WASM_JS, fall back to the host for any non-ASCII char (SpecialCasing, final sigma).
        c.i32Const(0).localSet(i);
        c.block()
                .loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(0)
                .return_()
                .end()
                .localGet(arr)
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localTee(ch);
        if (jsFallback) {
            c.i32Const(0x80)
                    .op(WasmInstr.SimpleOp.I32_GE_U)
                    .if_()
                    .localGet(0)
                    .call(rt.fnToExternStr)
                    .call(toLower ? rt.impToLowerCase : rt.impToUpperCase)
                    .call(rt.fnFromExternStr)
                    .return_()
                    .end()
                    .localGet(ch);
        }
        c.i32Const(lo)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(25)
                .op(WasmInstr.SimpleOp.I32_LE_U)
                .brIf(1)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end();

        c.localGet(len).arrayNewDefault(ts.charArrType).localSet(out);
        c.localGet(i)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(out)
                .i32Const(0)
                .localGet(arr)
                .i32Const(0)
                .localGet(i)
                .arrayCopy(ts.charArrType, ts.charArrType)
                .end();
        c.loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(arr)
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localTee(ch);
        if (jsFallback) {
            c.i32Const(0x80)
                    .op(WasmInstr.SimpleOp.I32_GE_U)
                    .if_()
                    .localGet(0)
                    .call(rt.fnToExternStr)
                    .call(toLower ? rt.impToLowerCase : rt.impToUpperCase)
                    .call(rt.fnFromExternStr)
                    .return_()
                    .end()
                    .localGet(ch);
        }
        c.drop()
                .localGet(out)
                .localGet(i)
                .localGet(ch)
                .i32Const(delta)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localGet(ch)
                .localGet(ch)
                .i32Const(lo)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(25)
                .op(WasmInstr.SimpleOp.I32_LE_U)
                .select()
                .arraySet(ts.charArrType)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();
        c.localGet(out).i32Const(0).i32Const(0).structNew(ts.stringType);
    }

    void emitEqualsIgnoreCase(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int bs = fn.addLocal("bs", WasmValType.ref(ts.stringType), 2);
        int aArr = fn.addLocal("aArr", WasmValType.ref(ts.charArrType), 2);
        int bArr = fn.addLocal("bArr", WasmValType.ref(ts.charArrType), 2);
        int len = fn.addLocal("len", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int ca = fn.addLocal("ca", WasmValType.I32, 2);
        int cb = fn.addLocal("cb", WasmValType.I32, 2);

        c.localGet(0).localGet(1).refEq().if_().i32Const(1).return_().end();
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(1)
                .brOnCastFail(0, true, false, ts.anyType, ts.stringType)
                .localSet(bs)
                .localGet(0)
                .structGet(ts.stringType, 0)
                .localTee(aArr)
                .arrayLen()
                .localTee(len)
                .localGet(bs)
                .structGet(ts.stringType, 0)
                .localTee(bArr)
                .arrayLen()
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .i32Const(0)
                .localSet(i)
                .loop()
                .localGet(i)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(aArr)
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localTee(ca)
                .localGet(bArr)
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localTee(cb)
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_();
        if (rt.target == CompilationTarget.WASM_JS) {
            c.localGet(ca)
                    .localGet(cb)
                    .op(WasmInstr.SimpleOp.I32_OR)
                    .i32Const(0x80)
                    .op(WasmInstr.SimpleOp.I32_GE_U)
                    .if_()
                    .localGet(0)
                    .call(rt.fnToExternStr)
                    .localGet(bs)
                    .call(rt.fnToExternStr)
                    .call(rt.impEqualsIgnoreCase)
                    .return_()
                    .end();
        }
        // Both < 0x80 (or wasm-bare ASCII): equal iff differing only in bit 0x20 on an ASCII letter
        c.localGet(ca)
                .localGet(cb)
                .op(WasmInstr.SimpleOp.I32_XOR)
                .i32Const(32)
                .op(WasmInstr.SimpleOp.I32_NE)
                .localGet(ca)
                .i32Const(32)
                .op(WasmInstr.SimpleOp.I32_OR)
                .i32Const('a')
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(25)
                .op(WasmInstr.SimpleOp.I32_GT_U)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_()
                .i32Const(0)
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
                .i32Const(1)
                .return_()
                .end()
                .drop();
        c.i32Const(0);
    }

    void emitRepeat(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.ref(ts.charArrType), 3);
        int len = fn.addLocal("len", WasmValType.I32, 3);
        int total = fn.addLocal("total", WasmValType.I32, 3);
        int copied = fn.addLocal("copied", WasmValType.I32, 3);
        int rem = fn.addLocal("rem", WasmValType.I32, 3);
        int chunk = fn.addLocal("chunk", WasmValType.I32, 3);
        int out = fn.addLocal("out", WasmValType.ref(ts.charArrType), 3);
        c.localGet(1).i32Const(0).op(WasmInstr.SimpleOp.I32_LT_S).if_();
        rt.emitStringLit(c, "Negative repeat count");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(0).structGet(ts.stringType, 0).localTee(arr).arrayLen().localSet(len);
        c.localGet(1)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .localGet(len)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_()
                .globalGet(rt.gEmptyStr)
                .return_()
                .end();
        c.localGet(1).i32Const(1).op(WasmInstr.SimpleOp.I32_EQ).if_().localGet(0).return_().end();
        // Guard against len * count overflowing signed i32
        c.localGet(len)
                .i32Const(Integer.MAX_VALUE)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_DIV_S)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_();
        rt.emitStringLit(c, "OutOfMemoryError: Required length exceeds implementation limit");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(len)
                .localGet(1)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .localTee(total)
                .arrayNewDefault(ts.charArrType)
                .localSet(out);
        // Single-char fast path: array.fill
        c.localGet(len)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(out)
                .i32Const(0)
                .localGet(arr)
                .i32Const(0)
                .arrayGetU(ts.charArrType)
                .localGet(total)
                .arrayFill(ts.charArrType)
                .localGet(out)
                .i32Const(0)
                .i32Const(0)
                .structNew(ts.stringType)
                .return_()
                .end();
        // Multi-char doubling array.copy: ceil(log2(count)) copies
        c.localGet(out)
                .i32Const(0)
                .localGet(arr)
                .i32Const(0)
                .localGet(len)
                .arrayCopy(ts.charArrType, ts.charArrType);
        c.localGet(len).localSet(copied);
        c.loop()
                .localGet(copied)
                .localGet(total)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(total)
                .localGet(copied)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(rem)
                .localGet(copied)
                .localGet(rem)
                .localGet(copied)
                .localGet(rem)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .select()
                .localSet(chunk)
                .localGet(out)
                .localGet(copied)
                .localGet(out)
                .i32Const(0)
                .localGet(chunk)
                .arrayCopy(ts.charArrType, ts.charArrType)
                .localGet(copied)
                .localGet(chunk)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(copied)
                .br(1)
                .end()
                .end();
        c.localGet(out).i32Const(0).i32Const(0).structNew(ts.stringType);
    }

    void emitIsBlank(WasmModule.FuncDef fn) {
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
                .i32Const(0x20)
                .op(WasmInstr.SimpleOp.I32_LE_U)
                .if_(WasmValType.I32)
                .localGet(ch)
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
                .else_()
                .localGet(ch)
                .i32Const(0x1680)
                .op(WasmInstr.SimpleOp.I32_LT_U)
                .if_(WasmValType.I32)
                .i32Const(0)
                .else_()
                .localGet(ch)
                .i32Const(0x1680)
                .op(WasmInstr.SimpleOp.I32_EQ)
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
                .op(WasmInstr.SimpleOp.I32_OR)
                .end()
                .end();
    }

    void emitSplit(WasmModule.FuncDef fn) {
        // params: 0=s ($String), 1=delim ($String), 2=limit (i32) -> (ref $RefArray)
        // Literal delimiter split matching Java String.split(delim, limit):
        //   limit > 0: at most `limit` parts (last part is unsplit remainder)
        //   limit == 0: unlimited splits, then trim trailing empty strings if any split occurred
        //   limit < 0: unlimited splits, keep all trailing empty strings
        WasmCodeBuilder c = fn.code();
        int sArr = fn.addLocal("sArr", WasmValType.ref(ts.charArrType), 3);
        int dArr = fn.addLocal("dArr", WasmValType.ref(ts.charArrType), 3);
        int sLen = fn.addLocal("sLen", WasmValType.I32, 3);
        int dLen = fn.addLocal("dLen", WasmValType.I32, 3);
        int dCh = fn.addLocal("dCh", WasmValType.I32, 3);
        int count = fn.addLocal("count", WasmValType.I32, 3);
        int pos = fn.addLocal("pos", WasmValType.I32, 3);
        int hit = fn.addLocal("hit", WasmValType.I32, 3);
        int arr = fn.addLocal("arr", WasmValType.refNull(ts.anyArrType), 3);
        int trimmed = fn.addLocal("trimmed", WasmValType.refNull(ts.anyArrType), 3);
        int idx = fn.addLocal("idx", WasmValType.I32, 3);
        int trimLen = fn.addLocal("trimLen", WasmValType.I32, 3);

        c.localGet(0).structGet(ts.stringType, 0).localTee(sArr).arrayLen().localSet(sLen);
        c.localGet(1).structGet(ts.stringType, 0).localTee(dArr).arrayLen().localSet(dLen);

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
                .i32Const(0)
                .localGet(arr)
                .refAsNonNull()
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
                .i32Const(0)
                .localGet(arr)
                .refAsNonNull()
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
                .call(strings.fnSubstring)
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
                .call(strings.fnSubstring)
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
                .i32Const(0)
                .localGet(arr)
                .refAsNonNull()
                .structNew(ts.refArrayType)
                .return_()
                .end();

        // Fast path: 1-char delimiter direct scan (avoids fnIndexOfStr per token).
        c.localGet(dLen).i32Const(1).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.localGet(dArr).i32Const(0).arrayGetU(ts.charArrType).localSet(dCh);
        c.i32Const(1).localSet(count);
        c.i32Const(0).localSet(pos);
        c.block()
                .loop()
                .localGet(pos)
                .localGet(sLen)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .brIf(1)
                .localGet(2)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .localGet(count)
                .localGet(2)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .brIf(1)
                .localGet(sArr)
                .localGet(pos)
                .arrayGetU(ts.charArrType)
                .localGet(dCh)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(count)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(count)
                .end()
                .localGet(pos)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(pos)
                .br(0)
                .end()
                .end();
        c.localGet(count)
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
                .i32Const(0)
                .localGet(arr)
                .refAsNonNull()
                .structNew(ts.refArrayType)
                .return_()
                .end();
        c.localGet(count).arrayNewDefault(ts.anyArrType).localSet(arr);
        c.i32Const(0).localSet(pos);
        c.i32Const(0).localSet(idx);
        c.loop()
                .localGet(idx)
                .localGet(count)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(pos)
                .localSet(hit)
                .block()
                .loop()
                .localGet(sArr)
                .localGet(hit)
                .arrayGetU(ts.charArrType)
                .localGet(dCh)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .brIf(1)
                .localGet(hit)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(hit)
                .br(0)
                .end()
                .end()
                .localGet(arr)
                .refAsNonNull()
                .localGet(idx)
                .localGet(0)
                .localGet(pos)
                .localGet(hit)
                .i32Const(0)
                .call(strings.fnSubstring)
                .arraySet(ts.anyArrType)
                .localGet(idx)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(idx)
                .localGet(hit)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(pos)
                .br(1)
                .end()
                .end();
        c.localGet(arr)
                .refAsNonNull()
                .localGet(idx)
                .localGet(0)
                .localGet(pos)
                .localGet(sLen)
                .i32Const(0)
                .call(strings.fnSubstring)
                .arraySet(ts.anyArrType);
        c.else_();
        // Multi-char delimiter: Pass 1 - count parts (respecting limit > 0)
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
                .call(strings.fnIndexOfStr)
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
        c.localGet(count)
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
                .i32Const(0)
                .localGet(arr)
                .refAsNonNull()
                .structNew(ts.refArrayType)
                .return_()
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
                .call(strings.fnSubstring)
                .arraySet(ts.anyArrType)
                .br(2)
                .end()
                .localGet(0)
                .localGet(1)
                .localGet(pos)
                .call(strings.fnIndexOfStr)
                .localSet(hit)
                .localGet(arr)
                .refAsNonNull()
                .localGet(idx)
                .localGet(0)
                .localGet(pos)
                .localGet(hit)
                .i32Const(0)
                .call(strings.fnSubstring)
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
        c.end();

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
                .i32Const(0)
                .localGet(arr)
                .refAsNonNull()
                .structNew(ts.refArrayType);
    }

    void emitToCharArray(WasmModule.FuncDef fn) {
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
                .i32Const(0)
                .localGet(dst)
                .refAsNonNull()
                .structNew(ts.charArrayType);
    }
}
