package org.babblelang.backend.wasm;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;

/**
 * Emits WebAssembly 3.0 multi-value return terminators ({@link HirExpr.ReturnFields}) and
 * multi-value call unpackings ({@link HirExpr.UnpackCall}) for {@code BIP068}.
 */
final class WasmMultiValueEmitter {
    private WasmMultiValueEmitter() {}

    static void emitReturnFields(WasmFuncEmitter fe, HirExpr.ReturnFields rf) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        PrimitiveKind[] kinds = ctx.funcInfo.hir.returnFieldKinds();
        List<HirExpr> fields = rf.fields();
        for (int i = 0; i < kinds.length; i++) {
            fe.emitAs(fields.get(i), kinds[i]);
        }
        ctx.code.return_();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    static void emitUnpackCall(
            WasmFuncEmitter fe,
            WasmCallEmitter calls,
            WasmMemberEmitter members,
            HirExpr.UnpackCall uc,
            boolean discard) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        HirExpr call = uc.call();
        switch (call) {
            case HirExpr.DirectBabbleCall dc -> calls.emitDirectBabbleCall(dc, true);
            case HirExpr.DirectStaticMethodCall sc -> calls.emitDirectStaticMethodCall(sc, true);
            case HirExpr.DirectThisMethodCall mc -> members.emitDirectThisMethodCall(mc, true);
            case HirExpr.InterfaceCall ic -> members.emitInterfaceCall(ic);
            default ->
                    throw new IllegalStateException(
                            "BIP068: unsupported UnpackCall target "
                                    + call.getClass().getSimpleName());
        }
        // Multi-value call leaves [f0, f1, ..., f_{N-1}] on the Wasm stack; pop in reverse order.
        List<HirVar> targets = uc.targets();
        for (int i = targets.size() - 1; i >= 0; i--) {
            HirVar target = targets.get(i);
            WasmFuncEmitter.VarSlot slot = ctx.vars.get(target.id());
            if (slot == null || slot.isCell() || slot.isCapturedField()) {
                throw new IllegalStateException(
                        "BIP068: UnpackCall target must be a direct local slot: " + target.name());
            }
            c.localSet(slot.localIdx());
            if (slot.defLocal() >= 0) {
                c.i32Const(1).localSet(slot.defLocal());
            }
        }
        if (!discard) {
            c.refNull(fe.linker().types().anyType);
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }
}
