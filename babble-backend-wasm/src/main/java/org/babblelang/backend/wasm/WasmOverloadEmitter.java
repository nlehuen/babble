package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.OverloadAltMeta;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.runtime.wasm.WasmRuntimeGen;

/**
 * Emits {@code BIP021-I5} overload sets ({@link HirExpr.MakeOverloadSet}), closed-world generic
 * overload dispatch ({@code overload_generic_call}), overload selection ({@link
 * HirExpr.OverloadSelect}), and union-split overload dispatch ({@link
 * HirCallTarget.OverloadDispatch}) for the WebAssembly 3.0 backend.
 */
final class WasmOverloadEmitter {
    private final WasmProgramLinker linker;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmCallEmitter calls;
    private WasmFuncEmitter fe;
    private int overloadGenericCallIdx = -1;

    WasmOverloadEmitter(WasmProgramLinker linker, WasmCallEmitter calls) {
        this.linker = linker;
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.calls = calls;
    }

    void setFuncEmitter(WasmFuncEmitter fe) {
        this.fe = fe;
    }

    void emitMakeOverloadSet(HirExpr.MakeOverloadSet m) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int metaCount = m.metas().size();

        // Pre-build static key array from flattened metas
        for (int i = 0; i < metaCount; i++) {
            String key = m.metas().get(i).signatureKey();
            rt.emitStringLit(c, key != null ? key : "");
        }
        int origKeysLocal = ctx.newLocal("$ovOrigK", WasmValType.ref(ts.anyArrType));
        c.arrayNewFixed(ts.anyArrType, metaCount).localSet(origKeysLocal);

        // Flatten operands (unwrapping any nested $OverloadSet operands) into $List buffers
        int flatAlts = ctx.newLocal("$ovFlatA", WasmValType.ref(ts.listType));
        int flatKeys = ctx.newLocal("$ovFlatK", WasmValType.ref(ts.listType));
        int metaIdx = ctx.newLocal("$ovMIdx", WasmValType.I32);
        c.i32Const(Math.max(4, metaCount)).call(linker.collections().fnListNew).localSet(flatAlts);
        c.i32Const(Math.max(4, metaCount)).call(linker.collections().fnListNew).localSet(flatKeys);
        c.i32Const(0).localSet(metaIdx);

        int opVal = ctx.newLocal("$ovOp", ts.anyRef());
        int nestedOv = ctx.newLocal("$ovNest", WasmValType.refNull(ts.overloadSetType));
        int nestedAlts = ctx.newLocal("$ovNestA", WasmValType.refNull(ts.anyArrType));
        int nestedKeys = ctx.newLocal("$ovNestK", WasmValType.refNull(ts.anyArrType));
        int j = ctx.newLocal("$ovJ", WasmValType.I32);
        int nLen = ctx.newLocal("$ovNLen", WasmValType.I32);

        for (HirExpr op : m.operands()) {
            fe.emitBoxed(op);
            c.localTee(opVal).refTest(ts.overloadSetType).if_();
            ctx.pushBlock("ov_flat_nest");
            c.localGet(opVal)
                    .refCast(ts.overloadSetType)
                    .localTee(nestedOv)
                    .structGet(ts.overloadSetType, 3)
                    .localTee(nestedAlts)
                    .arrayLen()
                    .localSet(nLen);
            c.localGet(nestedOv).structGet(ts.overloadSetType, 4).localSet(nestedKeys);
            c.i32Const(0).localSet(j);
            int brkD = ctx.pushBlock("ov_flat_brk");
            c.block();
            int loopD = ctx.pushBlock("ov_flat_loop");
            c.loop();
            c.localGet(j).localGet(nLen).op(WasmInstr.SimpleOp.I32_GE_S).brIf(ctx.relDepth(brkD));
            c.localGet(flatAlts)
                    .localGet(nestedAlts)
                    .refAsNonNull()
                    .localGet(j)
                    .arrayGet(ts.anyArrType)
                    .call(linker.collections().fnListAdd)
                    .drop();
            c.localGet(flatKeys)
                    .localGet(nestedKeys)
                    .refAsNonNull()
                    .localGet(j)
                    .arrayGet(ts.anyArrType)
                    .call(linker.collections().fnListAdd)
                    .drop();
            c.localGet(j).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(j);
            c.localGet(metaIdx).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(metaIdx);
            c.br(ctx.relDepth(loopD));
            ctx.popBlock();
            c.end();
            ctx.popBlock();
            c.end();
            c.else_();
            c.localGet(flatAlts).localGet(opVal).call(linker.collections().fnListAdd).drop();
            c.localGet(flatKeys);
            c.localGet(metaIdx)
                    .i32Const(metaCount)
                    .op(WasmInstr.SimpleOp.I32_LT_S)
                    .if_(ts.anyRef())
                    .localGet(origKeysLocal)
                    .localGet(metaIdx)
                    .arrayGet(ts.anyArrType)
                    .else_();
            rt.emitStringLit(c, "");
            c.end();
            c.call(linker.collections().fnListAdd).drop();
            c.localGet(metaIdx).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(metaIdx);
            ctx.popBlock();
            c.end();
        }

        // Copy flatAlts & flatKeys into exact-sized $AnyArr arrays
        int finalLen = ctx.newLocal("$ovFLen", WasmValType.I32);
        int altsLocal = ctx.newLocal("$ovAlts", WasmValType.ref(ts.anyArrType));
        int keysLocal = ctx.newLocal("$ovKeys", WasmValType.ref(ts.anyArrType));
        c.localGet(flatAlts)
                .structGet(ts.listType, 1)
                .localTee(finalLen)
                .arrayNewDefault(ts.anyArrType)
                .localSet(altsLocal);
        c.localGet(finalLen).arrayNewDefault(ts.anyArrType).localSet(keysLocal);
        c.i32Const(0).localSet(j);
        int cpBrk = ctx.pushBlock("ov_cp_brk");
        c.block();
        int cpLoop = ctx.pushBlock("ov_cp_loop");
        c.loop();
        c.localGet(j).localGet(finalLen).op(WasmInstr.SimpleOp.I32_GE_S).brIf(ctx.relDepth(cpBrk));
        c.localGet(altsLocal)
                .localGet(j)
                .localGet(flatAlts)
                .structGet(ts.listType, 0)
                .localGet(j)
                .arrayGet(ts.anyArrType)
                .arraySet(ts.anyArrType);
        c.localGet(keysLocal)
                .localGet(j)
                .localGet(flatKeys)
                .structGet(ts.listType, 0)
                .localGet(j)
                .arrayGet(ts.anyArrType)
                .arraySet(ts.anyArrType);
        c.localGet(j).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(j);
        c.br(ctx.relDepth(cpLoop));
        ctx.popBlock();
        c.end();
        ctx.popBlock();
        c.end();

        // Format display string matching OverloadSet.toString()
        StringBuilder disp = new StringBuilder("overload (");
        for (int i = 0; i < metaCount; i++) {
            if (i > 0) disp.append(", ");
            disp.append(m.metas().get(i).display());
        }
        disp.append(")");

        int ovCallFn = getOrCreateOverloadGenericCall();
        c.refFunc(ovCallFn);
        rt.emitStringLit(c, disp.toString());
        c.i32Const(-2).localGet(altsLocal).localGet(keysLocal).structNew(ts.overloadSetType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    int getOrCreateOverloadGenericCall() {
        if (overloadGenericCallIdx >= 0) {
            return overloadGenericCallIdx;
        }
        WasmModule.FuncDef fn =
                linker.module()
                        .addFunction(
                                "overload_generic_call",
                                ts.genericCallSigType,
                                List.of("self", "args", "names"));
        linker.module().declareFuncRef(fn.funcIndex());
        overloadGenericCallIdx = fn.funcIndex();

        // Save/restore emitter context while emitting overload_generic_call so fe.emitDescCheck can
        // be used
        WasmFuncEmitter.EmitCtx prevCtx = fe.ctx();
        WasmFuncEmitter.EmitCtx ovCtx =
                new WasmFuncEmitter.EmitCtx(
                        prevCtx != null ? prevCtx.modInfo : linker.linkedModules().get(0),
                        null,
                        fn,
                        3,
                        PrimitiveKind.NONE,
                        -1,
                        -1);
        fe.setCtx(ovCtx);
        try {
            WasmCodeBuilder c = ovCtx.code;
            int alts = ovCtx.newLocal("alts", WasmValType.ref(ts.anyArrType));
            int keys = ovCtx.newLocal("keys", WasmValType.ref(ts.anyArrType));
            int altsLen = ovCtx.newLocal("altsLen", WasmValType.I32);
            int argLen = ovCtx.newLocal("argLen", WasmValType.I32);
            int scanI = ovCtx.newLocal("scanI", WasmValType.I32);
            int matchIdx = ovCtx.newLocal("matchIdx", WasmValType.I32);
            int argVal = ovCtx.newLocal("argVal", ts.anyRef());
            int argIdx = ovCtx.newLocal("argIdx", WasmValType.I32);
            int ok = ovCtx.newLocal("ok", WasmValType.I32);
            int chosen = ovCtx.newLocal("chosen", WasmValType.refNull(ts.fnBaseType));

            c.localGet(0)
                    .refCast(ts.overloadSetType)
                    .structGet(ts.overloadSetType, 3)
                    .localTee(alts)
                    .arrayLen()
                    .localSet(altsLen);
            c.localGet(0)
                    .refCast(ts.overloadSetType)
                    .structGet(ts.overloadSetType, 4)
                    .localSet(keys);
            c.localGet(1).arrayLen().localSet(argLen);

            // Deduplicate closed-world AltMetas by signatureKey and order most-specific first
            LinkedHashMap<String, OverloadAltMeta> unique = new LinkedHashMap<>();
            for (OverloadAltMeta m : linker.allOverloadAltMetas()) {
                if (m.signatureKey != null && !m.signatureKey.isEmpty()) {
                    unique.putIfAbsent(m.signatureKey, m);
                }
            }
            List<OverloadAltMeta> ordered = new ArrayList<>(unique.values());
            ordered.sort(
                    (a, b) -> Integer.compare(metaSpecificityScore(b), metaSpecificityScore(a)));

            for (OverloadAltMeta m : ordered) {
                // 1. Arity check
                c.localGet(argLen).i32Const(m.minArity).op(WasmInstr.SimpleOp.I32_GE_S);
                if (m.maxArity != Integer.MAX_VALUE) {
                    c.localGet(argLen)
                            .i32Const(m.maxArity)
                            .op(WasmInstr.SimpleOp.I32_LE_S)
                            .op(WasmInstr.SimpleOp.I32_AND);
                }
                c.if_();
                ovCtx.pushBlock("ov_arity");

                // 2. Check if this OverloadSet contains m.signatureKey
                c.i32Const(-1).localSet(matchIdx);
                c.i32Const(0).localSet(scanI);
                int kBrk = ovCtx.pushBlock("ov_kbrk");
                c.block();
                int kLoop = ovCtx.pushBlock("ov_kloop");
                c.loop();
                c.localGet(scanI)
                        .localGet(altsLen)
                        .op(WasmInstr.SimpleOp.I32_GE_S)
                        .brIf(ovCtx.relDepth(kBrk));
                c.localGet(keys).localGet(scanI).arrayGet(ts.anyArrType).refCast(ts.stringType);
                rt.emitStringLit(c, m.signatureKey);
                c.call(rt.fnStrEq).if_();
                c.localGet(scanI).localSet(matchIdx).br(ovCtx.relDepth(kBrk) + 1);
                c.end();
                c.localGet(scanI).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(scanI);
                c.br(ovCtx.relDepth(kLoop));
                ovCtx.popBlock();
                c.end();
                ovCtx.popBlock();
                c.end();

                // 3. If key present, check runtime arg types against m.paramDescriptors
                c.localGet(matchIdx).i32Const(0).op(WasmInstr.SimpleOp.I32_GE_S).if_();
                ovCtx.pushBlock("ov_types");
                c.i32Const(1).localSet(ok);
                int fixedCount =
                        m.restIndex >= 0
                                ? Math.min(m.restIndex, m.paramDescriptors.length)
                                : m.paramDescriptors.length;
                for (int p = 0; p < fixedCount; p++) {
                    String pdesc = m.paramDescriptors[p];
                    if (pdesc == null || pdesc.isEmpty()) continue;
                    WasmTypeDesc parsed = WasmTypeDesc.parse(pdesc);
                    if (parsed == null || "any".equals(parsed.kind())) continue;
                    c.localGet(ok)
                            .i32Const(p)
                            .localGet(argLen)
                            .op(WasmInstr.SimpleOp.I32_LT_S)
                            .op(WasmInstr.SimpleOp.I32_AND)
                            .if_();
                    ovCtx.pushBlock("ov_pchk");
                    c.localGet(1).i32Const(p).arrayGet(ts.anyArrType).localSet(argVal);
                    fe.emitDescCheck(c, argVal, parsed, true);
                    c.localSet(ok);
                    ovCtx.popBlock();
                    c.end();
                }
                if (m.restIndex >= 0 && m.restIndex < m.paramDescriptors.length) {
                    String rdesc = m.paramDescriptors[m.restIndex];
                    WasmTypeDesc parsedR =
                            (rdesc != null && !rdesc.isEmpty()) ? WasmTypeDesc.parse(rdesc) : null;
                    if (parsedR != null && !"any".equals(parsedR.kind())) {
                        c.i32Const(m.restIndex).localSet(argIdx);
                        int rBrk = ovCtx.pushBlock("ov_rbrk");
                        c.block();
                        int rLoop = ovCtx.pushBlock("ov_rloop");
                        c.loop();
                        c.localGet(ok)
                                .op(WasmInstr.SimpleOp.I32_EQZ)
                                .localGet(argIdx)
                                .localGet(argLen)
                                .op(WasmInstr.SimpleOp.I32_GE_S)
                                .op(WasmInstr.SimpleOp.I32_OR)
                                .brIf(ovCtx.relDepth(rBrk));
                        c.localGet(1).localGet(argIdx).arrayGet(ts.anyArrType).localSet(argVal);
                        fe.emitDescCheck(c, argVal, parsedR, true);
                        c.localSet(ok);
                        c.localGet(argIdx)
                                .i32Const(1)
                                .op(WasmInstr.SimpleOp.I32_ADD)
                                .localSet(argIdx);
                        c.br(ovCtx.relDepth(rLoop));
                        ovCtx.popBlock();
                        c.end();
                        ovCtx.popBlock();
                        c.end();
                    }
                }
                // 4. If all matched, invoke alts[matchIdx] and return!
                c.localGet(ok).if_();
                c.localGet(alts)
                        .localGet(matchIdx)
                        .arrayGet(ts.anyArrType)
                        .refCast(ts.fnBaseType)
                        .localTee(chosen)
                        .refAsNonNull()
                        .localGet(1)
                        .localGet(2)
                        .localGet(chosen)
                        .refAsNonNull()
                        .structGet(ts.fnBaseType, 0)
                        .callRef(ts.genericCallSigType)
                        .return_();
                c.end();
                ovCtx.popBlock();
                c.end();
                ovCtx.popBlock();
                c.end();
            }

            rt.emitStringLit(c, "No applicable overload");
            c.i32Const(0).call(rt.fnThrowMsg).unreachable();
        } finally {
            fe.setCtx(prevCtx);
        }
        return overloadGenericCallIdx;
    }

    private static int metaSpecificityScore(OverloadAltMeta m) {
        int score = m.restIndex < 0 ? 1000 : 0;
        for (String d : m.paramDescriptors) {
            if (d == null || d.isEmpty()) continue;
            WasmTypeDesc td = WasmTypeDesc.parse(d);
            if (td == null) continue;
            score +=
                    switch (td.kind()) {
                        case "any" -> 0;
                        case "union" -> 10;
                        case "double" -> 20;
                        case "float" -> 25;
                        case "long" -> 30;
                        case "int" -> 35;
                        case "short" -> 40;
                        case "byte" -> 45;
                        case "bool", "char", "string", "java" -> 50;
                        case "babble" -> 60;
                        case "inter" -> 70;
                        default -> 15;
                    };
        }
        return score;
    }

    void emitOverloadSelect(HirExpr.OverloadSelect s) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(s.set());
        int target = ctx.newLocal("$ovTgt", ts.anyRef());
        c.localTee(target).refTest(ts.overloadSetType).if_(ts.anyRef());
        ctx.pushBlock("ov_sel_is");
        if (s.exactSet() && s.index() >= 0) {
            c.localGet(target)
                    .refCast(ts.overloadSetType)
                    .structGet(ts.overloadSetType, 3)
                    .i32Const(s.index())
                    .arrayGet(ts.anyArrType);
        } else {
            // Search by specificity-ordered matching keys from the closed-world program (handles
            // exact + contravariant selection!)
            String sigKey = s.signatureKey() != null ? s.signatureKey() : "";
            List<String> rankedKeys =
                    OverloadAltMeta.matchingKeysBySpecificity(linker.allOverloadAltMetas(), sigKey);
            if (rankedKeys.isEmpty()) {
                rankedKeys = List.of(sigKey);
            }
            int ov = ctx.newLocal("$ovSet", WasmValType.refNull(ts.overloadSetType));
            int keys = ctx.newLocal("$ovK", WasmValType.refNull(ts.anyArrType));
            int i = ctx.newLocal("$ovI", WasmValType.I32);
            int len = ctx.newLocal("$ovLen", WasmValType.I32);
            int res = ctx.newLocal("$ovRes", ts.anyRef());
            c.localGet(target)
                    .refCast(ts.overloadSetType)
                    .localTee(ov)
                    .structGet(ts.overloadSetType, 4)
                    .localTee(keys)
                    .arrayLen()
                    .localSet(len);
            c.localGet(ov)
                    .structGet(ts.overloadSetType, 3)
                    .i32Const(0)
                    .arrayGet(ts.anyArrType)
                    .localSet(res);
            int done = ctx.pushBlock("ov_sel_done");
            c.block();
            for (String candKey : rankedKeys) {
                c.i32Const(0).localSet(i);
                int loop = ctx.pushBlock("ov_sel_loop");
                c.loop();
                c.localGet(i).localGet(len).op(WasmInstr.SimpleOp.I32_LT_S).if_();
                ctx.pushBlock("ov_sel_if");
                c.localGet(keys).localGet(i).arrayGet(ts.anyArrType).refCast(ts.stringType);
                rt.emitStringLit(c, candKey);
                c.call(rt.fnStrEq).if_();
                ctx.pushBlock("ov_sel_hit");
                c.localGet(ov)
                        .structGet(ts.overloadSetType, 3)
                        .localGet(i)
                        .arrayGet(ts.anyArrType)
                        .localSet(res)
                        .br(ctx.relDepth(done));
                ctx.popBlock();
                c.end();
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
            ctx.popBlock();
            c.end();
            c.localGet(res);
        }
        c.else_();
        // Single callable satisfying an overload-set type (BIP021-D12): return directly
        c.localGet(target);
        ctx.popBlock();
        c.end();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    void emitOverloadDispatch(HirExpr.Call d, HirCallTarget.OverloadDispatch od) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = d.meta().line();
        PrimitiveKind resKind = d.meta().kind();

        // Evaluate callee and all args once
        int calleeLocal = -1;
        if (d.receiver() != null) {
            fe.emitBoxed(d.receiver());
            calleeLocal = ctx.newLocal("$ovCallee", ts.anyRef());
            c.localSet(calleeLocal);
        }
        int n = d.args().size();
        int[] argLocals = new int[n];
        for (int i = 0; i < n; i++) {
            fe.emitBoxed(d.argExpr(i));
            argLocals[i] = ctx.newLocal("$ovArg" + i, ts.anyRef());
            c.localSet(argLocals[i]);
        }

        int doneDepth = ctx.pushBlock("ov_disp_done");
        c.block(ts.valTypeFor(resKind));

        for (HirExpr.OverloadBranch br : od.branches()) {
            // Check all union-split runtime checks for this branch
            if (!br.checks().isEmpty()) {
                for (int ci = 0; ci < br.checks().size(); ci++) {
                    LoweringTargets.OverloadSplitCheck chk = br.checks().get(ci);
                    emitSplitCheck(argLocals[chk.argIndex()], chk);
                    if (ci > 0) {
                        c.op(WasmInstr.SimpleOp.I32_AND);
                    }
                }
                c.if_();
                ctx.pushBlock("ov_br");
            }

            LoweringTargets.ArgumentBinding binding = br.binding();
            // Invoke branch target
            if (br.directFunctionId() >= 0
                    && ctx.modInfo.functions.containsKey(br.directFunctionId())) {
                WasmProgramLinker.FuncInfo fi = ctx.modInfo.functions.get(br.directFunctionId());
                if (fi.hasEnvParam) {
                    c.localGet(calleeLocal)
                            .refTest(ts.overloadSetType)
                            .if_(WasmValType.refNull(fi.closureStructType))
                            .localGet(calleeLocal)
                            .refCast(ts.overloadSetType)
                            .structGet(ts.overloadSetType, 3)
                            .i32Const(br.altIndex())
                            .arrayGet(ts.anyArrType)
                            .refCast(fi.closureStructType)
                            .else_()
                            .localGet(calleeLocal)
                            .refCast(fi.closureStructType)
                            .end()
                            .refAsNonNull();
                }
                for (int p = 0; p < fi.hir.params().size(); p++) {
                    HirParam hp = fi.hir.params().get(p);
                    boolean boxedOpt = fi.hasBoxedMissingOptParams && hp.defaultValue() != null;
                    if (binding != null && p == binding.restParam()) {
                        emitPackedRestFromLocals(binding, argLocals, line);
                    } else {
                        int srcIdx =
                                binding != null && p < binding.paramToArg().length
                                        ? binding.paramToArg()[p]
                                        : p;
                        if (srcIdx >= 0 && srcIdx < n) {
                            LoweringTargets.SpreadAdapt adapt =
                                    binding != null ? binding.adaptForArg(srcIdx) : null;
                            fe.emitSpreadAdaptValue(argLocals[srcIdx], adapt, line);
                            if (!boxedOpt) {
                                fe.convertRawValue(PrimitiveKind.NONE, hp.kind(), line);
                                fi.castArg(c, p);
                            }
                        } else if (boxedOpt) {
                            c.globalGet(rt.gMissing);
                        } else {
                            ts.emitDefaultValue(c, ts.valTypeFor(hp.kind()));
                            fi.castArg(c, p);
                        }
                    }
                }
                if (fi.hasOptMaskParam) {
                    int mask =
                            binding != null ? (int) binding.specMaskFor(fi.hir.optionalFlags()) : 0;
                    c.i32Const(mask);
                }
                c.call(fi.directFuncIdx);
                fe.convertRawValue(fi.hir.returnKind(), resKind, line);
            } else {
                // Indirect call via selected overload alternative (or single callable if not an
                // $OverloadSet)
                int altFn = ctx.newLocal("$ovAltFn", WasmValType.refNull(ts.fnBaseType));
                c.localGet(calleeLocal)
                        .refTest(ts.overloadSetType)
                        .if_(WasmValType.refNull(ts.fnBaseType))
                        .localGet(calleeLocal)
                        .refCast(ts.overloadSetType)
                        .structGet(ts.overloadSetType, 3)
                        .i32Const(Math.max(0, br.altIndex()))
                        .arrayGet(ts.anyArrType)
                        .refCast(ts.fnBaseType)
                        .else_()
                        .localGet(calleeLocal)
                        .refCast(ts.fnBaseType)
                        .end()
                        .localTee(altFn)
                        .refAsNonNull();
                if (binding != null
                        && (binding.hasRest() || binding.hasSpreads() || binding.reordered())) {
                    int argList = ctx.newLocal("$ovArgsL", WasmValType.ref(ts.listType));
                    c.i32Const(Math.max(4, n))
                            .call(linker.collections().fnListNew)
                            .localSet(argList);
                    int pCount = binding.paramToArg().length;
                    for (int p = 0; p < pCount; p++) {
                        if (p == binding.restParam()) {
                            int[] rArgs = binding.restArgs();
                            boolean[] rSpreads = binding.restArgIsSpread();
                            for (int ri = 0; ri < rArgs.length; ri++) {
                                c.localGet(argList).localGet(argLocals[rArgs[ri]]);
                                if (ri < rSpreads.length && rSpreads[ri]) {
                                    c.i32Const(line).call(linker.collections().fnListAddAll).drop();
                                } else {
                                    c.call(linker.collections().fnListAdd).drop();
                                }
                            }
                        } else {
                            int srcIdx = binding.paramToArg()[p];
                            c.localGet(argList);
                            if (srcIdx >= 0 && srcIdx < n) {
                                fe.emitSpreadAdaptValue(
                                        argLocals[srcIdx], binding.adaptForArg(srcIdx), line);
                            } else {
                                c.globalGet(rt.gMissing);
                            }
                            c.call(linker.collections().fnListAdd).drop();
                        }
                    }
                    int alArr = calls.copyListToAnyArray(argList, "ov_al", "$ovAlArr", "$ovAlLen");
                    c.localGet(alArr);
                } else {
                    for (int i = 0; i < n; i++) {
                        c.localGet(argLocals[i]);
                    }
                    c.arrayNewFixed(ts.anyArrType, n);
                }
                c.refNull(ts.anyArrType)
                        .localGet(altFn)
                        .refAsNonNull()
                        .structGet(ts.fnBaseType, 0)
                        .callRef(ts.genericCallSigType);
                fe.convertRawValue(PrimitiveKind.NONE, resKind, line);
            }
            c.br(ctx.relDepth(doneDepth));

            if (!br.checks().isEmpty()) {
                ctx.popBlock();
                c.end();
            }
        }

        rt.emitStringLit(c, "No matching overload");
        c.i32Const(line).call(rt.fnThrowMsg).unreachable();

        ctx.popBlock();
        c.end();
        ctx.stackKind = resKind;
    }

    private void emitPackedRestFromLocals(
            LoweringTargets.ArgumentBinding binding, int[] argLocals, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int[] rArgs = binding.restArgs();
        boolean[] rSpreads = binding.restArgIsSpread();
        int restL = ctx.newLocal("$ovRestL", WasmValType.ref(ts.listType));
        c.i32Const(Math.max(4, rArgs.length)).call(linker.collections().fnListNew).localSet(restL);
        for (int i = 0; i < rArgs.length; i++) {
            c.localGet(restL).localGet(argLocals[rArgs[i]]);
            if (i < rSpreads.length && rSpreads[i]) {
                c.i32Const(line).call(linker.collections().fnListAddAll).drop();
            } else {
                c.call(linker.collections().fnListAdd).drop();
            }
        }
        c.localGet(restL);
    }

    private void emitSplitCheck(int argLocal, LoweringTargets.OverloadSplitCheck chk) {
        WasmCodeBuilder c = fe.ctx().code;
        if (chk.isNull()) {
            c.localGet(argLocal).refIsNull();
            return;
        }
        boolean first = true;
        for (String desc : chk.descriptors()) {
            fe.emitDescCheck(c, argLocal, WasmTypeDesc.parse(desc), false);
            if (!first) {
                c.op(WasmInstr.SimpleOp.I32_AND);
            }
            first = false;
        }
        if (first) {
            c.i32Const(1);
        }
    }
}
