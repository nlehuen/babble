package org.babblelang.backend.wasm;

import java.util.function.Consumer;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.runtime.wasm.WasmRuntimeGen;

/**
 * Emits generic-call and bound-method Wasm trampolines ({@code (self: (ref $FnBase), args: (ref
 * $AnyArr), names: (ref null $AnyArr)) -> any?}) that dynamically bind positional, named, optional,
 * and rest arguments before invoking the direct typed Wasm function.
 */
final class WasmTrampolineEmitter {
    private final WasmProgramLinker linker;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;

    WasmTrampolineEmitter(WasmProgramLinker linker) {
        this.linker = linker;
        this.ts = linker.types();
        this.rt = linker.runtime();
    }

    /**
     * Emits {@code $generic_F(self: (ref $FnBase), args: (ref $AnyArr), names: (ref null $AnyArr))
     * -> any?}.
     */
    void emitGenericTrampoline(WasmProgramLinker.FuncInfo fi) {
        emitTrampolineBody(
                fi.genericFuncDef,
                fi,
                c -> {
                    if (fi.hasEnvParam) {
                        c.localGet(0).refCast(fi.closureStructType);
                    }
                });
    }

    /**
     * Emits a bound-method generic trampoline that unwraps {@code $BoundMethod.receiver} as {@code
     * $this: (ref $Struct_C)} and invokes {@code mfi.directFuncIdx}.
     */
    void emitBoundMethodTrampoline(
            WasmModule.FuncDef fn, WasmObjectSystem.ClassInfo ci, WasmProgramLinker.FuncInfo mfi) {
        emitTrampolineBody(
                fn,
                mfi,
                c ->
                        c.localGet(0)
                                .refCast(ts.boundMethodType)
                                .structGet(ts.boundMethodType, 3)
                                .refCast(
                                        mfi.ownerClass != null ? ci.structTypeIdx : ts.objectType));
    }

    private void emitTrampolineBody(
            WasmModule.FuncDef fn,
            WasmProgramLinker.FuncInfo fi,
            Consumer<WasmCodeBuilder> emitLeadingArg) {
        WasmCodeBuilder c = fn.code();
        HirFunction hf = fi.hir;
        int paramCount = hf.params().size();

        int optMask = fn.addLocal("optMask", WasmValType.I32, 3);

        // Allocate boxed slot per parameter initialized to $G_MISSING
        int[] pLocals = new int[paramCount];
        for (int p = 0; p < paramCount; p++) {
            pLocals[p] = fn.addLocal("p" + p, ts.anyRef(), 3);
            c.globalGet(rt.gMissing).localSet(pLocals[p]);
        }

        if (paramCount > 0) {
            emitArgBinding(fn, c, hf, pLocals);
        }

        // Push leading $env or $this receiver
        emitLeadingArg.accept(c);

        // Push each parameter (unboxed, or raw boxed/G_MISSING when hasBoxedMissingOptParams)
        int optBit = 0;
        for (int p = 0; p < paramCount; p++) {
            HirParam hp = hf.params().get(p);
            if (fi.hasBoxedMissingOptParams && hp.defaultValue() != null) {
                c.localGet(pLocals[p]);
            } else if (hp.defaultValue() != null) {
                c.localGet(pLocals[p])
                        .globalGet(rt.gMissing)
                        .refEq()
                        .if_(ts.valTypeFor(hp.kind()))
                        .localGet(optMask)
                        .i32Const(1 << optBit)
                        .op(WasmInstr.SimpleOp.I32_OR)
                        .localSet(optMask);
                ts.emitDefaultValue(c, ts.valTypeFor(hp.kind()));
                c.else_();
                c.localGet(pLocals[p]);
                if (hp.flagSet() != null) {
                    linker.flagSets().emitUnboxOnStack(c, hp.flagSet(), hf.line());
                } else if (hp.kind().isPrimitive()) {
                    c.i32Const(hf.line()).call(rt.unboxFuncFor(hp.kind()));
                }
                c.end();
                optBit++;
            } else {
                c.localGet(pLocals[p]);
                if (hp.flagSet() != null) {
                    linker.flagSets().emitUnboxOnStack(c, hp.flagSet(), hf.line());
                } else if (hp.kind().isPrimitive()) {
                    c.i32Const(hf.line()).call(rt.unboxFuncFor(hp.kind()));
                } else {
                    fi.castArg(c, p);
                }
            }
        }
        if (fi.hasOptMaskParam) {
            c.localGet(optMask);
        }
        c.call(fi.directFuncIdx);
        if (hf.returnFlagSet() != null) {
            linker.flagSets().emitBoxOnStackInFunc(c, fn, 3, hf.returnFlagSet());
        } else if (hf.returnKind().isPrimitive()) {
            c.call(rt.boxFuncFor(hf.returnKind()));
        }
    }

    /**
     * Binds the generic {@code args}/{@code names} arrays to the parameter slots; a function with
     * no parameter has nothing to bind, since call arity is checked at compile time ({@code
     * BIP071-D10}).
     */
    private void emitArgBinding(
            WasmModule.FuncDef fn, WasmCodeBuilder c, HirFunction hf, int[] pLocals) {
        int paramCount = hf.params().size();
        int argLen = fn.addLocal("argLen", WasmValType.I32, 3);
        c.localGet(1).arrayLen().localSet(argLen);
        int restIdx = hf.effectiveRestIndex();
        boolean isPackRest = hf.packRestIndex() >= 0;
        int restListLocal = -1;
        if (restIdx >= 0) {
            restListLocal = fn.addLocal("restL", WasmValType.ref(ts.listType), 3);
            c.i32Const(4).call(linker.collections().fnListNew).localSet(restListLocal);
            c.localGet(restListLocal).localSet(pLocals[restIdx]);
        }

        // Bind args: if names == null, pure positional; else match named args by param name
        int idx = fn.addLocal("idx", WasmValType.I32, 3);
        int nameAny = fn.addLocal("nameAny", ts.anyRef(), 3);
        int valAny = fn.addLocal("valAny", ts.anyRef(), 3);

        c.localGet(2).refIsNull().if_();
        // Pure positional binding
        int fixedPositional = restIdx >= 0 ? restIdx : paramCount;
        for (int p = 0; p < fixedPositional; p++) {
            c.i32Const(p)
                    .localGet(argLen)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_()
                    .localGet(1)
                    .i32Const(p)
                    .arrayGet(ts.anyArrType)
                    .localSet(pLocals[p])
                    .end();
        }
        if (restIdx >= 0) {
            c.i32Const(restIdx).localSet(idx);
            c.block()
                    .loop()
                    .localGet(idx)
                    .localGet(argLen)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .brIf(1)
                    .localGet(1)
                    .localGet(idx)
                    .arrayGet(ts.anyArrType)
                    .localTee(valAny)
                    .globalGet(rt.gMissing)
                    .refEq()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(restListLocal)
                    .localGet(valAny)
                    .call(linker.collections().fnListAdd)
                    .drop()
                    .end()
                    .localGet(idx)
                    .i32Const(1)
                    .op(WasmInstr.SimpleOp.I32_ADD)
                    .localSet(idx)
                    .br(0)
                    .end()
                    .end();
        }
        c.else_();
        // Mixed positional + named binding loop
        c.i32Const(0).localSet(idx);
        c.loop()
                .localGet(idx)
                .localGet(argLen)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(1)
                .localGet(idx)
                .arrayGet(ts.anyArrType)
                .localSet(valAny)
                .localGet(2)
                .refAsNonNull()
                .localGet(idx)
                .arrayGet(ts.anyArrType)
                .localTee(nameAny)
                .refIsNull()
                .if_();
        // Positional arg at idx
        for (int p = 0; p < fixedPositional; p++) {
            c.localGet(idx)
                    .i32Const(p)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .if_()
                    .localGet(valAny)
                    .localSet(pLocals[p])
                    .end();
        }
        if (restIdx >= 0) {
            c.localGet(idx)
                    .i32Const(restIdx)
                    .op(WasmInstr.SimpleOp.I32_GE_S)
                    .if_()
                    .localGet(valAny)
                    .globalGet(rt.gMissing)
                    .refEq()
                    .op(WasmInstr.SimpleOp.I32_EQZ)
                    .if_()
                    .localGet(restListLocal)
                    .localGet(valAny)
                    .call(linker.collections().fnListAdd)
                    .drop()
                    .end()
                    .end();
        }
        c.else_();
        // Named arg: compare nameAny against each parameter name
        for (int p = 0; p < paramCount; p++) {
            c.localGet(nameAny).refCast(ts.stringType);
            rt.emitStringLit(c, hf.params().get(p).name());
            c.call(rt.fnStrEq).if_().localGet(valAny).localSet(pLocals[p]).end();
        }
        c.end()
                .localGet(idx)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(idx)
                .br(1)
                .end()
                .end();
        c.end();
        if (isPackRest) {
            c.localGet(restListLocal)
                    .call(linker.tuples().fnTupleFromList)
                    .localSet(pLocals[restIdx]);
        }
    }
}
