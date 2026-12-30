package org.babblelang.backend.wasm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.runtime.wasm.WasmArrayOpsGen;
import org.babblelang.runtime.wasm.WasmRuntimeGen;
import org.babblelang.runtime.wasm.WasmRuntimeOpsGen;

/**
 * Direct structured HIR-to-Wasm 3.0 emitter for function bodies and module initializers ({@code
 * BIP025-I1}, {@code BIP025-D3}, {@code BIP025-D13}).
 */
public final class WasmFuncEmitter {
    /** Per-function emission state (locals, control stack, current stack PrimitiveKind). */
    public static final class EmitCtx {
        public final WasmProgramLinker.ModuleLinkInfo modInfo;
        public final WasmProgramLinker.FuncInfo funcInfo; // null for module init
        public final WasmModule.FuncDef fn;
        public final WasmCodeBuilder code;
        public final int paramCount;
        public final PrimitiveKind fnReturnKind;
        public final int envLocal; // -1 if no env param
        public final int optMaskLocal; // -1 if no optMask param
        public final int selfFnLocal; // -1 if not allocated
        public int thisLocal = -1; // >= 0 inside class/interface methods & constructors
        public int[] stagedFieldLocals; // non-null during local-staged root constructor phase
        public WasmObjectSystem.ClassInfo
                ownerClass; // non-null inside class methods & constructors
        public int ifaceCapLocal = -1; // >= 0 inside capturing interface default methods
        public int ifaceCapStructType = -1;
        public int staticArrayLocal = -1; // >= 0 inside static blocks
        public WasmObjectSystem.ClassInfo staticOwnerClass; // non-null inside class static blocks
        public int currentTopLevelStmtIdx =
                -1; // statement index in module top-level (for sound direct static dispatch)
        public final Map<Integer, VarSlot> vars = new HashMap<>();
        public final List<Map<String, Integer>> nsScopes =
                new ArrayList<>(); // shadowed namespace-scoped locals
        public final List<String> blockStack =
                new ArrayList<>(); // structured Wasm block depth tracker
        public final Deque<LoopFrame> loops = new ArrayDeque<>();
        public final Deque<FinallyFrame> finallies = new ArrayDeque<>();
        public final Map<
                        Integer, org.babblelang.runtime.wasm.WasmLinearArrayEmitter.LinearArraySlot>
                linearArrays = new HashMap<>();
        public final Map<Integer, WasmLinearOwnerSpecializer.OwnerClassSpec> ownedLinearVars =
                new java.util.LinkedHashMap<>();
        public final Map<Integer, WasmLinearOwnerSpecializer.OwnerClassSpec>
                borrowedLinearOwnerVars = new HashMap<>();
        public WasmLinearOwnerSpecializer.OwnerClassSpec linearOwnerSpec;
        public int[] stagedLinearPtrLocals;
        public int[] stagedLinearLenLocals;
        public int linearSavedSpLocal = -1;
        public PrimitiveKind stackKind = PrimitiveKind.NONE;
        public org.babblelang.ir.hir.HirFlagSetMeta stackFlagSet;
        public final org.babblelang.ir.hir.HirFlagSetMeta fnReturnFlagSet;
        public org.babblelang.ir.hir.ExprMeta currentExprMeta;

        EmitCtx(
                WasmProgramLinker.ModuleLinkInfo modInfo,
                WasmProgramLinker.FuncInfo funcInfo,
                WasmModule.FuncDef fn,
                int paramCount,
                PrimitiveKind fnReturnKind,
                int envLocal,
                int optMaskLocal) {
            this.modInfo = modInfo;
            this.funcInfo = funcInfo;
            this.fn = fn;
            this.code = fn.code();
            this.paramCount = paramCount;
            this.fnReturnKind = fnReturnKind;
            this.fnReturnFlagSet =
                    funcInfo != null && funcInfo.hir != null ? funcInfo.hir.returnFlagSet() : null;
            this.envLocal = envLocal;
            this.optMaskLocal = optMaskLocal;
            this.selfFnLocal = -1;
        }

        public int newLocal(String name, WasmValType type) {
            return fn.addLocal(name, type, paramCount);
        }

        public int pushBlock(String tag) {
            int depth = blockStack.size();
            blockStack.add(tag);
            return depth;
        }

        public void popBlock() {
            blockStack.remove(blockStack.size() - 1);
        }

        public int relDepth(int targetDepth) {
            return blockStack.size() - 1 - targetDepth;
        }
    }

    public record VarSlot(
            int localIdx,
            PrimitiveKind kind,
            boolean isCell,
            int cellTypeIdx,
            boolean isCapturedField,
            int captureFieldIdx,
            int defLocal) {
        public VarSlot(
                int localIdx,
                PrimitiveKind kind,
                boolean isCell,
                int cellTypeIdx,
                boolean isCapturedField,
                int captureFieldIdx) {
            this(localIdx, kind, isCell, cellTypeIdx, isCapturedField, captureFieldIdx, -1);
        }
    }

    /**
     * A loop being emitted; a {@code discard} loop's value is never used, so its block has no
     * result and a {@code break} only runs its value's effects ({@code BIP071-D1}).
     */
    public record LoopFrame(
            int breakDepth, int continueDepth, PrimitiveKind resultKind, boolean discard) {}

    public record FinallyFrame(
            int normalDepth,
            int exitKindLocal,
            int retValLocal,
            int brkValLocal,
            PrimitiveKind brkKind,
            LoopFrame enclosingLoop) {}

    private final WasmProgramLinker linker;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmRuntimeOpsGen ops;
    private final WasmArrayOpsGen arrOps;
    private final WasmCallEmitter calls;
    private final WasmMemberEmitter members;
    private final WasmConstructorEmitter constructors;
    private final WasmCoreEmitter core;
    private final WasmMatchEmitter matchEmitter;
    private final WasmVarAndDefEmitter varDefs;
    private final WasmControlAndTypeEmitter controlTypes;
    private final WasmTensorEmitter tensors;
    private final WasmNdSeqEmitter ndSeqs;
    private final WasmOperatorEmitter operators;
    private EmitCtx ctx;

    public WasmFuncEmitter(WasmProgramLinker linker, WasmCallEmitter calls) {
        this.linker = linker;
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.ops = linker.ops();
        this.arrOps = linker.arrays();
        this.calls = calls;
        this.members = new WasmMemberEmitter(linker, this, calls);
        this.constructors = new WasmConstructorEmitter(linker, this);
        this.core = new WasmCoreEmitter(linker, this);
        this.matchEmitter = new WasmMatchEmitter(linker, this);
        this.varDefs = new WasmVarAndDefEmitter(linker, this);
        this.controlTypes = new WasmControlAndTypeEmitter(linker, this);
        this.tensors = new WasmTensorEmitter(linker, this);
        this.ndSeqs = new WasmNdSeqEmitter(linker, this);
        this.operators = new WasmOperatorEmitter(linker, this);
    }

    public EmitCtx ctx() {
        return ctx;
    }

    public boolean isShadowedInNsScope(String name) {
        for (int i = ctx.nsScopes.size() - 1; i >= 0; i--) {
            if (ctx.nsScopes.get(i).containsKey(name)) {
                return true;
            }
        }
        return false;
    }

    public WasmProgramLinker linker() {
        return linker;
    }

    public void setCtx(EmitCtx ctx) {
        this.ctx = ctx;
    }

    public WasmMemberEmitter members() {
        return members;
    }

    public WasmConstructorEmitter constructors() {
        return constructors;
    }

    public WasmCoreEmitter core() {
        return core;
    }

    public void emitClassConstructorBody(WasmObjectSystem.ClassInfo ci) {
        constructors.emitClassConstructors(ci);
    }

    // ---------------------------------------------------------------- entry points

    public void emitModuleInit(WasmProgramLinker.ModuleLinkInfo modInfo) {
        WasmModule.FuncDef fn = modInfo.initFuncDef;
        EmitCtx prev = this.ctx;
        this.ctx = new EmitCtx(modInfo, null, fn, 0, PrimitiveKind.NONE, -1, -1);
        try {
            WasmCodeBuilder c = ctx.code;
            // Guard: if state != 0 return null (prevents re-running on static re-import / cycles)
            c.globalGet(modInfo.initStateGlobalIdx).if_().refNull(ts.anyType).return_().end();
            c.i32Const(1).globalSet(modInfo.initStateGlobalIdx);

            // Pre-create $ModuleVal shell with empty exports array (so cyclic imports see a valid
            // $ModuleVal)
            String[] exportNames = modInfo.input.hir().exports();
            int expArrLocal = ctx.newLocal("$modExp", WasmValType.refNull(ts.anyArrType));
            c.i32Const(exportNames.length).arrayNewDefault(ts.anyArrType).localSet(expArrLocal);
            c.i32Const(modInfo.index);
            rt.emitStringLit(c, modInfo.input.displayName());
            c.localGet(expArrLocal).refAsNonNull();
            for (String en : exportNames) {
                rt.emitStringLit(c, en);
            }
            c.arrayNewFixed(ts.anyArrType, exportNames.length)
                    .structNew(ts.moduleValType)
                    .globalSet(modInfo.modValGlobalIdx);

            // Reset TDZ initialization flags only for globals whose definition order can be
            // observed (BIP071-D14)
            for (WasmProgramLinker.ModuleGlobal mg : modInfo.moduleGlobals.values()) {
                if (mg.initFlagGlobalIdx() >= 0) {
                    c.i32Const(0).globalSet(mg.initFlagGlobalIdx());
                }
            }

            List<HirExpr> stmts = modInfo.input.hir().topLevelStatements();
            int resLocal = ctx.newLocal("$modRes", ts.anyRef());
            int exnLocal = ctx.newLocal("$modExn", WasmValType.EXNREF);
            int doneD = ctx.pushBlock("mod_init_done");
            c.block();
            int catchD = ctx.pushBlock("mod_init_catch");
            c.block(WasmValType.EXNREF);
            int catchRel = ctx.relDepth(catchD);
            ctx.pushBlock("mod_init_tbl");
            c.tryTable(List.of(WasmInstr.CatchClause.catchAllRef(catchRel)));
            if (stmts.isEmpty()) {
                c.refNull(ts.anyType).localSet(resLocal);
            } else {
                for (int i = 0; i < stmts.size() - 1; i++) {
                    ctx.currentTopLevelStmtIdx = i;
                    emitVoid(stmts.get(i));
                }
                ctx.currentTopLevelStmtIdx = stmts.size() - 1;
                emitBoxed(stmts.get(stmts.size() - 1));
                c.localSet(resLocal);
            }
            ctx.popBlock();
            c.end(); // end try_table
            c.br(ctx.relDepth(doneD));
            ctx.popBlock();
            c.end(); // end mod_init_catch -> exnref
            c.localSet(exnLocal);
            c.i32Const(0).globalSet(modInfo.initStateGlobalIdx);
            c.localGet(exnLocal).refAsNonNull().throwRef();
            ctx.popBlock();
            c.end(); // end mod_init_done

            // Populate $ModuleVal.exports array from exported top-level globals
            for (int i = 0; i < exportNames.length; i++) {
                WasmProgramLinker.ModuleGlobal mg = modInfo.moduleGlobals.get(exportNames[i]);
                if (mg != null) {
                    c.localGet(expArrLocal).refAsNonNull().i32Const(i).globalGet(mg.globalIdx());
                    if (mg.flagSet() != null) {
                        linker.flagSets().emitBoxOnStack(c, ctx, mg.flagSet());
                    } else if (mg.kind().isPrimitive()) {
                        c.call(rt.boxFuncFor(mg.kind()));
                    }
                    c.arraySet(ts.anyArrType);
                }
            }

            c.i32Const(2).globalSet(modInfo.initStateGlobalIdx);
            c.localGet(resLocal);
        } finally {
            this.ctx = prev;
        }
    }

    public void emitFunction(
            WasmProgramLinker.ModuleLinkInfo modInfo, WasmProgramLinker.FuncInfo fi) {
        HirFunction hf = fi.hir;
        int paramIdx = 0;
        int thisLocal = fi.hasThisParam ? paramIdx++ : -1;
        int envLocal = fi.hasEnvParam ? paramIdx++ : -1;
        int firstParamIdx = paramIdx;
        paramIdx += hf.params().size();
        int optMaskLocal = fi.hasOptMaskParam ? paramIdx++ : -1;
        emitFunctionInternal(
                modInfo,
                fi,
                fi.directFuncDef,
                paramIdx,
                thisLocal,
                envLocal,
                firstParamIdx,
                null,
                optMaskLocal,
                0,
                null,
                null,
                null);
    }

    /** Emits a cloned {@code BIP089-D11}/{@code D12} linear-parameter/owner specialization. */
    public void emitLinearClone(WasmLinearSpecializer.CloneInfo clone) {
        WasmProgramLinker.FuncInfo fi = clone.base();
        int thisLocal = fi.ownerClass != null ? 0 : -1;
        int envLocal = (fi.ownerClass == null && fi.hasEnvParam) ? 0 : -1;
        emitFunctionInternal(
                clone.modInfo(),
                fi,
                clone.funcDef(),
                clone.totalParams(),
                thisLocal,
                envLocal,
                -1,
                clone.paramLocalIndices(),
                clone.optMaskLocal(),
                clone.linMask(),
                clone.paramElemKinds(),
                clone.ownerThisSpec(),
                clone.ownerParamSpecs());
    }

    private void emitFunctionInternal(
            WasmProgramLinker.ModuleLinkInfo modInfo,
            WasmProgramLinker.FuncInfo fi,
            WasmModule.FuncDef targetFnDef,
            int totalParamCount,
            int thisLocal,
            int envLocal,
            int firstParamIdx,
            int[] paramLocalIndices,
            int optMaskLocal,
            int linMask,
            Map<Integer, PrimitiveKind> linParamKinds,
            WasmLinearOwnerSpecializer.OwnerClassSpec ownerThisSpec,
            Map<Integer, WasmLinearOwnerSpecializer.OwnerClassSpec> ownerParamSpecs) {
        HirFunction hf = fi.hir;

        EmitCtx prev = this.ctx;
        this.ctx =
                new EmitCtx(
                        modInfo,
                        fi,
                        targetFnDef,
                        totalParamCount,
                        hf.returnKind(),
                        envLocal,
                        optMaskLocal);
        this.ctx.thisLocal = thisLocal;
        this.ctx.ownerClass = fi.ownerClass;
        this.ctx.linearOwnerSpec = ownerThisSpec;
        if (ownerParamSpecs != null && !ownerParamSpecs.isEmpty()) {
            for (Map.Entry<Integer, WasmLinearOwnerSpecializer.OwnerClassSpec> oe :
                    ownerParamSpecs.entrySet()) {
                HirVar pv = hf.params().get(oe.getKey()).var();
                if (pv != null) {
                    this.ctx.borrowedLinearOwnerVars.put(pv.id(), oe.getValue());
                }
            }
        }
        this.ctx.currentTopLevelStmtIdx =
                modInfo.funcOwnerTopLevelStmtIdx.getOrDefault(hf.id(), -1);
        try {
            WasmCodeBuilder c = ctx.code;

            // A method declared with its itable slot's signature receives (ref $Object): cast
            // `this` once on entry (BIP025-D7). Linear clones always declare (ref $ownerClass).
            if (linMask == 0
                    && ownerThisSpec == null
                    && (ownerParamSpecs == null || ownerParamSpecs.isEmpty())
                    && fi.erasedSlotSig >= 0
                    && thisLocal >= 0) {
                int typedThis =
                        ctx.newLocal("$this", WasmValType.refNull(fi.ownerClass.structTypeIdx));
                c.localGet(thisLocal).refCast(fi.ownerClass.structTypeIdx).localSet(typedThis);
                thisLocal = typedThis;
                ctx.thisLocal = typedThis;
            }

            // 0. A method reached before its def ran in the constructor fails as on the JVM,
            // whichever dispatch reached it (interface, dynamic, bound value; BIP032 round 18).
            if (fi.ownerClass != null && fi.ownerClass.mdefFieldIdx >= 0 && thisLocal >= 0) {
                String rawMember = hf.memberName();
                if (rawMember != null
                        && rawMember.endsWith(
                                org.babblelang.analysis.model.LoweringTargets.UnboxedCompanionSpec
                                        .SUFFIX)) {
                    rawMember =
                            rawMember.substring(
                                    0,
                                    rawMember.length()
                                            - org.babblelang.analysis.model.LoweringTargets
                                                    .UnboxedCompanionSpec.SUFFIX
                                                    .length());
                }
                int memberIdx = rawMember != null ? fi.ownerClass.shape.memberIndex(rawMember) : -1;
                if (memberIdx >= 0) {
                    WasmConstructorEmitter.emitMethodTdzCheck(
                            rt, c, fi.ownerClass, thisLocal, memberIdx, hf.line());
                }
            }

            // 1. Register captured variables (from $env closure, $this ownerClass, or
            // $this.vtable.ifaceCaps)
            if (fi.ownerClass != null) {
                List<HirVar> clsCaps = fi.ownerClass.hir.capturedVars();
                for (int i = 0; i < clsCaps.size(); i++) {
                    HirVar cv = clsCaps.get(i);
                    boolean valCap = WasmProgramLinker.isValueCapture(cv);
                    int cellType = valCap ? -1 : ts.cellTypeFor(cv.primitiveKind());
                    ctx.vars.put(
                            cv.id(),
                            new VarSlot(
                                    -1,
                                    cv.primitiveKind(),
                                    !valCap,
                                    cellType,
                                    true,
                                    fi.ownerClass.captureBaseFieldIdx + i));
                }
                List<HirVar> hidden = fi.ownerClass.hiddenCells;
                for (int i = 0; i < hidden.size(); i++) {
                    HirVar hv = hidden.get(i);
                    boolean valCap = WasmProgramLinker.isValueCapture(hv);
                    int cellType = valCap ? -1 : ts.cellTypeFor(hv.primitiveKind());
                    ctx.vars.put(
                            hv.id(),
                            new VarSlot(
                                    -1,
                                    hv.primitiveKind(),
                                    !valCap,
                                    cellType,
                                    true,
                                    fi.ownerClass.hiddenCellBaseFieldIdx + i));
                }
            } else if (fi.isInterfaceDefault
                    && fi.ownerIface != null
                    && fi.ownerIface.hasCaptures()) {
                WasmObjectSystem.IfaceInfo oi = fi.ownerIface;
                int capLocal = ctx.newLocal("$ifaceCap", WasmValType.refNull(oi.capStructTypeIdx));
                int arrTmp = ctx.newLocal("$icArr", WasmValType.refNull(ts.anyArrType));
                c.localGet(thisLocal)
                        .refAsNonNull()
                        .structGet(ts.objectType, 0)
                        .structGet(ts.vtableType, 13)
                        .localTee(arrTmp)
                        .refIsNull()
                        .if_(WasmValType.refNull(oi.capStructTypeIdx))
                        .globalGet(oi.latestCapEnvGlobalIdx)
                        .else_()
                        .localGet(arrTmp)
                        .refAsNonNull()
                        .i32Const(oi.capSlotIdx)
                        .arrayGet(ts.anyArrType)
                        .refCast(oi.capStructTypeIdx)
                        .end()
                        .localSet(capLocal);
                ctx.ifaceCapLocal = capLocal;
                ctx.ifaceCapStructType = oi.capStructTypeIdx;
                for (int i = 0; i < oi.capturedVars.size(); i++) {
                    HirVar cv = oi.capturedVars.get(i);
                    boolean valCap = WasmProgramLinker.isValueCapture(cv);
                    int cellType = valCap ? -1 : ts.cellTypeFor(cv.primitiveKind());
                    ctx.vars.put(
                            cv.id(),
                            new VarSlot(-1, cv.primitiveKind(), !valCap, cellType, true, i));
                }
            } else {
                for (int i = 0; i < hf.capturedVars().size(); i++) {
                    HirVar cv = hf.capturedVars().get(i);
                    boolean valCap = WasmProgramLinker.isValueCapture(cv);
                    int cellType = valCap ? -1 : ts.cellTypeFor(cv.primitiveKind());
                    ctx.vars.put(
                            cv.id(),
                            new VarSlot(-1, cv.primitiveKind(), !valCap, cellType, true, 3 + i));
                }
            }

            // 2. Pre-allocate cells for all cell-captured parameters so closures in earlier
            //    parameter defaults can capture a later parameter's cell (matching JVM).
            for (HirParam p : hf.params()) {
                HirVar pv = p.var();
                if (pv != null && pv.cell()) {
                    int cellType = ts.cellTypeFor(pv.primitiveKind());
                    int cellLocal = ctx.newLocal("cell_" + pv.name(), WasmValType.ref(cellType));
                    if (pv.primitiveKind().isPrimitive()) {
                        ts.emitDefaultValue(c, ts.valTypeFor(pv.primitiveKind()));
                        c.i32Const(0);
                    } else {
                        c.globalGet(rt.gUndefined);
                    }
                    c.structNew(cellType).localSet(cellLocal);
                    ctx.vars.put(
                            pv.id(),
                            new VarSlot(cellLocal, pv.primitiveKind(), true, cellType, false, -1));
                }
            }

            // 3. Evaluate optional parameter defaults and initialize each parameter's slot/cell.
            int optBit = 0;
            for (int i = 0; i < hf.params().size(); i++) {
                HirParam p = hf.params().get(i);
                int rawLocal = paramLocalIndices != null ? paramLocalIndices[i] : firstParamIdx + i;
                if (linMask != 0 && (linMask & (1 << i)) != 0) {
                    PrimitiveKind ek = linParamKinds.get(i);
                    int shift =
                            org.babblelang.runtime.wasm.WasmLinearArrayEmitter.elemShiftPublic(ek);
                    ctx.linearArrays.put(
                            p.var().id(),
                            new org.babblelang.runtime.wasm.WasmLinearArrayEmitter.LinearArraySlot(
                                    p.var().id(), rawLocal, rawLocal + 1, ek, shift, false));
                    continue;
                }
                int valLocal = rawLocal;
                if (fi.hasOptMaskParam && p.defaultValue() != null) {
                    c.localGet(optMaskLocal)
                            .i32Const(1 << optBit)
                            .op(WasmInstr.SimpleOp.I32_AND)
                            .if_();
                    ctx.pushBlock("opt_def");
                    bindParamSlotIfUnbound(p, rawLocal, false);
                    emitAndWiden(p.defaultValue());
                    widenStackRank(p.wideningRank(), hf.line());
                    convertStack(
                            ctx.stackKind,
                            p.kind(),
                            hf.line(),
                            p.var() != null ? p.var().flagSet() : null);
                    c.localSet(rawLocal);
                    ctx.popBlock();
                    c.end();
                    optBit++;
                } else if (fi.hasBoxedMissingOptParams && p.defaultValue() != null) {
                    int typedLocal =
                            p.kind().isPrimitive()
                                    ? ctx.newLocal("opt_" + p.name(), ts.valTypeFor(p.kind()))
                                    : rawLocal;
                    valLocal = typedLocal;
                    c.localGet(rawLocal).globalGet(rt.gMissing).refEq().if_();
                    ctx.pushBlock("opt_def_box");
                    bindParamSlotIfUnbound(p, typedLocal, false);
                    emitAndWiden(p.defaultValue());
                    widenStackRank(p.wideningRank(), hf.line());
                    convertStack(ctx.stackKind, p.kind(), hf.line(), p.flagSet());
                    c.localSet(typedLocal);
                    c.else_();
                    if (p.kind().isPrimitive()) {
                        c.localGet(rawLocal);
                        if (p.flagSet() != null) {
                            linker.flagSets().emitUnboxOnStack(c, p.flagSet(), hf.line());
                        } else {
                            c.i32Const(hf.line()).call(rt.unboxFuncFor(p.kind()));
                        }
                        c.localSet(typedLocal);
                    }
                    ctx.popBlock();
                    c.end();
                }
                bindParamSlotIfUnbound(p, valLocal, false);
                HirVar pv = p.var();
                if (pv != null && pv.cell()) {
                    VarSlot cellSlot = ctx.vars.get(pv.id());
                    int cellLocal = cellSlot.localIdx();
                    int cellType = cellSlot.cellTypeIdx();
                    c.localGet(cellLocal).localGet(valLocal);
                    convertRawValue(p.kind(), pv.primitiveKind(), hf.line());
                    c.structSet(cellType, 0);
                    if (pv.primitiveKind().isPrimitive()) {
                        c.localGet(cellLocal).i32Const(1).structSet(cellType, 1);
                    }
                }
            }

            // 4. Allocate locals / cells for all declared variables in this function
            if (thisLocal < 0 && (fi.staticOwnerClass != null || fi.staticOwnerIface != null)) {
                int stThis = ctx.newLocal("$staticThis", ts.anyRef());
                if (fi.staticThisEnvField >= 0) {
                    c.localGet(envLocal)
                            .structGet(fi.closureStructType, fi.staticThisEnvField)
                            .localSet(stThis);
                } else if (fi.staticOwnerClass != null) {
                    c.globalGet(fi.staticOwnerClass.classValGlobalIdx).localSet(stThis);
                } else {
                    c.globalGet(fi.staticOwnerIface.ifaceValGlobalIdx).localSet(stThis);
                }
                thisLocal = stThis;
                ctx.thisLocal = stThis;
            }
            for (HirVar v : hf.declaredVars()) {
                if (thisLocal >= 0
                        && (v.kind() == org.babblelang.analysis.model.VariableKind.THIS
                                || "this".equals(v.name()))) {
                    if (v.cell()) {
                        int cellLocal = ctx.newLocal("cell_this", WasmValType.ref(ts.refCellType));
                        c.localGet(thisLocal).structNew(ts.refCellType).localSet(cellLocal);
                        ctx.vars.put(
                                v.id(),
                                new VarSlot(
                                        cellLocal,
                                        PrimitiveKind.NONE,
                                        true,
                                        ts.refCellType,
                                        false,
                                        -1));
                    } else {
                        ctx.vars.put(
                                v.id(),
                                new VarSlot(thisLocal, PrimitiveKind.NONE, false, -1, false, -1));
                    }
                    continue;
                }
                allocateLocalVar(v);
            }

            // 4b. Prepare BIP089-D8 shadow-stack linear arrays (if any) with try_table unwind.
            boolean hasLinear =
                    org.babblelang.runtime.wasm.WasmLinearArrayEmitter.prepareFunction(
                            linker, ctx, hf);
            int linRetLocal = -1;
            if (hasLinear) {
                linRetLocal = ctx.newLocal("$linRet", ts.valTypeFor(hf.returnKind()));
                ctx.pushBlock("lin_catch");
                c.block(WasmValType.EXNREF);
                ctx.pushBlock("lin_try");
                c.tryTable(List.of(WasmInstr.CatchClause.catchAllRef(0)));
            }

            // 5. Emit body producing fnReturnKind
            if (hf.bodyWideningRank() >= 0 && !hf.body().isEmpty()) {
                for (int i = 0; i < hf.body().size() - 1; i++) {
                    emitVoid(hf.body().get(i));
                }
                emitAndWiden(hf.body().get(hf.body().size() - 1));
                widenStackRank(hf.bodyWideningRank(), hf.line());
                convertStack(ctx.stackKind, hf.returnKind(), hf.line(), hf.returnFlagSet());
            } else {
                emitStmtList(hf.body(), hf.returnKind());
            }

            if (hasLinear) {
                c.localSet(linRetLocal);
                c.end(); // end try_table
                ctx.popBlock(); // pop lin_try
                org.babblelang.runtime.wasm.WasmLinearArrayEmitter.emitCleanup(
                        ctx, linker.linearMem());
                c.localGet(linRetLocal).return_();
                c.end(); // end block(exnref)
                ctx.popBlock(); // pop lin_catch
                org.babblelang.runtime.wasm.WasmLinearArrayEmitter.emitCleanup(
                        ctx, linker.linearMem());
                c.throwRef();
            }
        } finally {
            this.ctx = prev;
        }
    }

    private void bindParamSlotIfUnbound(HirParam p, int pLocal, boolean force) {
        HirVar pv = p.var();
        if (pv != null && (force || !ctx.vars.containsKey(pv.id()))) {
            ctx.vars.put(pv.id(), new VarSlot(pLocal, p.kind(), false, -1, false, -1));
        }
    }

    public void allocateLocalVar(HirVar v) {
        varDefs.allocateLocalVar(v);
    }

    public void allocateLocalVar(HirVar v, WasmValType refType) {
        varDefs.allocateLocalVar(v, refType);
    }

    /**
     * The declared type of the plain local or typed module global that {@code expr} reads, when it
     * is a reference type narrower than {@code $Any} ({@code BIP071-D11}, {@code BIP071-D14});
     * otherwise {@code null}.
     */
    public WasmValType typedLocalRead(HirExpr expr) {
        if (expr instanceof HirExpr.NameRead nr && !isShadowedInNsScope(nr.name())) {
            WasmProgramLinker.ModuleGlobal mg = ctx.modInfo.moduleGlobals.get(nr.name());
            return mg != null
                            && mg.refTypeIdx() >= 0
                            && (nr.definitelyDefined() || !mg.needsUndefinedCheck())
                    ? WasmValType.refNull(mg.refTypeIdx())
                    : null;
        }
        if (!(expr instanceof HirExpr.VarRead vr) || vr.var() == null) {
            return null;
        }
        VarSlot slot = ctx.vars.get(vr.var().id());
        if (slot == null || slot.isCell() || slot.isCapturedField() || slot.localIdx() < 0) {
            return null;
        }
        return ctx.fn.localType(slot.localIdx()) instanceof WasmValType.Ref r
                        && r.heapType() instanceof WasmValType.HeapType.Indexed h
                        && h.typeIndex() != ts.anyType
                ? WasmValType.refNull(h.typeIndex())
                : null;
    }

    public int siteId(HirExpr expr) {
        return expr != null ? siteId(expr.meta()) : 0;
    }

    public int siteId(org.babblelang.ir.hir.ExprMeta meta) {
        if (meta == null || ctx == null) {
            return 0;
        }
        String modName = ctx.modInfo != null ? ctx.modInfo.input.displayName() : "<input>";
        String sym = ctx.fn != null ? linker.userFuncSymbol(ctx.fn.funcIndex()) : "<module>";
        return linker.spanTable().recordSite(meta, modName, sym);
    }

    public int siteIdForLine(int line) {
        if (ctx == null) {
            return 0;
        }
        if (ctx.currentExprMeta != null && (line <= 0 || ctx.currentExprMeta.line() == line)) {
            return siteId(ctx.currentExprMeta);
        }
        String modName = ctx.modInfo != null ? ctx.modInfo.input.displayName() : "<input>";
        return linker.spanTable().recordLine(modName, line);
    }

    // ---------------------------------------------------------------- expression dispatch

    public void emitExpr(HirExpr expr) {
        emitExpr(expr, false);
    }

    /**
     * Emits {@code expr}; with {@code discard}, a statement-position {@code if}, block, {@code
     * while} or {@code for} leaves nothing on the stack instead of materializing (and possibly
     * boxing) a value that {@link #emitVoid} would only drop.
     */
    private void emitExpr(HirExpr expr, boolean discard) {
        ctx.stackKind = PrimitiveKind.NONE;
        org.babblelang.ir.hir.ExprMeta prevMeta = ctx.currentExprMeta;
        ctx.currentExprMeta = expr != null ? expr.meta() : null;
        if (linker.isDebug()
                && expr != null
                && !(expr instanceof HirExpr.Block
                        || expr instanceof HirExpr.Annotation
                        || expr instanceof HirExpr.Literally
                        || (expr instanceof HirExpr.Coerce c
                                && ((c.op() instanceof org.babblelang.ir.hir.CoerceOp.Convert cv
                                                && !cv.isChecked())
                                        || c.op()
                                                instanceof
                                                org.babblelang.ir.hir.CoerceOp.ProvenConvert
                                        || c.op()
                                                instanceof
                                                org.babblelang.ir.hir.CoerceOp.Widen)))) {
            org.babblelang.common.SourceSpan span = expr.meta().span();
            if (span != null && span.hasLocation()) {
                if (span.sourceName() == null && ctx.modInfo != null) {
                    span = span.withSourceName(ctx.modInfo.input.displayName());
                }
                ctx.code.mark(span);
            }
        }
        try {
            if (discard && expr instanceof HirExpr.If i) {
                controlTypes.emitIfVoid(i);
            } else if (discard && expr instanceof HirExpr.Block b) {
                controlTypes.emitBlock(b, true);
            } else if (discard && expr instanceof HirExpr.While w) {
                controlTypes.emitWhile(w, true);
            } else if (discard && expr instanceof HirExpr.For f) {
                core.emitFor(f, true);
            } else {
                emitExprSwitch(expr);
                ctx.stackFlagSet = ctx.stackKind.isPrimitive() ? expr.meta().flagSet() : null;
            }
        } finally {
            ctx.currentExprMeta = prevMeta;
        }
    }

    private void emitExprSwitch(HirExpr expr) {
        switch (expr) {
            case HirExpr.Const c -> emitConst(c);
            case HirExpr.CoreExceptionRef r -> emitCoreExceptionRef();
            case HirExpr.CoreCollectionRef r -> core.emitCoreCollectionRef(r);
            case HirExpr.VarRead v -> varDefs.emitVarRead(v.var(), v.meta().line());
            case HirExpr.NameRead n ->
                    varDefs.emitNameRead(n.name(), n.definitelyDefined(), n.meta().line());
            case HirExpr.ThisRef t -> varDefs.emitThisRef(t);
            case HirExpr.RecurseRef r -> varDefs.emitRecurseRef(r.meta().line());
            case HirExpr.Def d -> varDefs.emitDef(d);
            case HirExpr.VarAssign a -> varDefs.emitVarAssign(a);
            case HirExpr.NameAssign a -> varDefs.emitNameAssign(a);
            case HirExpr.FieldGet fg -> {
                switch (fg.target()) {
                    case HirFieldTarget.ThisField tf -> members.emitThisFieldGet(fg, tf);
                    case HirFieldTarget.ModuleExport me -> members.emitModuleExportGet(fg, me);
                    case HirFieldTarget.DynamicMember dm -> members.emitDynamicSelect(fg, dm);
                    case HirFieldTarget.JavaField jf -> core.emitJavaFieldGet(fg, jf);
                    case HirFieldTarget.ThisFieldInit tfi ->
                            throw new IllegalStateException(
                                    "Unexpected FieldGet on ThisFieldInit: " + tfi.memberName());
                }
            }
            case HirExpr.FieldSet fs -> {
                switch (fs.target()) {
                    case HirFieldTarget.ThisFieldInit tfi ->
                            constructors.emitThisFieldInit(fs, tfi);
                    case HirFieldTarget.ThisField tf -> members.emitThisFieldAssign(fs, tf);
                    case HirFieldTarget.DynamicMember dm -> members.emitDynamicFieldAssign(fs, dm);
                    case HirFieldTarget.JavaField jf ->
                            throw new UnsupportedOperationException(
                                    "Java field assign not supported on Wasm: "
                                            + jf.target().field().getName());
                    case HirFieldTarget.ModuleExport me ->
                            throw new IllegalStateException(
                                    "Unexpected FieldSet on ModuleExport: " + me.target().name());
                }
            }
            case HirExpr.Intrinsic in -> {
                switch (in.op()) {
                    case HirIntrinsic.IntParseFallback f -> emitIntParseFallback(in, f);
                    case HirIntrinsic.ArrayCreate ac -> arrOps.emitArrayCreate(this, in, ac);
                    case HirIntrinsic.ArrayOp ao -> arrOps.emitArrayOp(this, in, ao);
                    case HirIntrinsic.SliceOp so -> linker.slices().emitSliceOp(this, in, so);
                    case HirIntrinsic.TensorOp to -> tensors.emitTensorOp(in, to);
                    case HirIntrinsic.NdSeqOp ns -> ndSeqs.emit(in, ns);
                    case HirIntrinsic.AutogradOp ao ->
                            throw new IllegalStateException(
                                    "Unlowered HirIntrinsic.AutogradOp reached WasmFuncEmitter: "
                                            + ao.plan().kind());
                    case HirIntrinsic.Range r -> core.emitRange(in, r);
                    case HirIntrinsic.EnumOp e -> linker.enums().emitEnumOp(this, in, e);
                    case HirIntrinsic.FlagSetOp fo -> linker.flagSets().emitFlagSetOp(this, in, fo);
                }
            }
            case HirExpr.TensorFusedKernel fk -> tensors.emitTensorFusedKernel(fk);
            case HirExpr.Unary u -> operators.emitUnary(u);
            case HirExpr.Binary b -> operators.emitBinary(b);
            case HirExpr.Logic l -> operators.emitLogic(l);
            case HirExpr.Is i -> controlTypes.emitIs(i);
            case HirExpr.As a -> controlTypes.emitAsExpr(a);
            case HirExpr.Coerce c -> emitCoerce(c);
            case HirExpr.Annotation a -> {
                if (a.op() instanceof org.babblelang.ir.hir.AnnotationOp.TypeApply) {
                    emitBoxed(a.operand());
                } else {
                    emitAndWiden(a.operand());
                }
            }
            case HirExpr.Block b -> controlTypes.emitBlock(b);
            case HirExpr.If i -> controlTypes.emitIf(i);
            case HirExpr.Match m -> matchEmitter.emitMatch(m);
            case HirExpr.While w -> controlTypes.emitWhile(w, false);
            case HirExpr.For f -> core.emitFor(f, false);
            case HirExpr.Try t -> controlTypes.emitTry(t);
            case HirExpr.Parallel p -> controlTypes.emitParallel(p);
            case HirExpr.Break b -> controlTypes.emitBreak(b);
            case HirExpr.Continue c -> controlTypes.emitContinue();
            case HirExpr.Return r -> controlTypes.emitReturn(r);
            case HirExpr.Throw t -> controlTypes.emitThrow(t);
            case HirExpr.FunctionRef f -> varDefs.emitFunctionRef(f);
            case HirExpr.ClassExpr c -> members.emitClassExpr(c);
            case HirExpr.InterfaceExpr i -> members.emitInterfaceExpr(i);
            case HirExpr.EnumConstRef e -> linker.enums().emitEnumConstRef(this, e);
            case HirExpr.DirectNew r -> members.emitRecordNew(r);
            case HirExpr.Literally l -> controlTypes.emitLiterally(l);
            case HirExpr.SelfTailCall c -> calls.emitSelfTailCall(c);
            case HirExpr.Call c -> {
                switch (c.target()) {
                    case HirCallTarget.CoreCollection cc -> core.emitCoreCollectionCall(c, cc);
                    case HirCallTarget.SelfRecurse sr -> calls.emitSelfRecurseCall(c, sr);
                    case HirCallTarget.DirectBabble db -> calls.emitDirectBabbleCall(c, db);
                    case HirCallTarget.DirectStaticMethod dsm ->
                            calls.emitDirectStaticMethodCall(c, dsm);
                    case HirCallTarget.DirectThisMethod dtm ->
                            members.emitDirectThisMethodCall(c, dtm);
                    case HirCallTarget.Interface ic -> members.emitInterfaceCall(c, ic);
                    case HirCallTarget.Super sc -> members.emitSuperCall(c, sc);
                    case HirCallTarget.Safe sc -> calls.emitSafeCall(c, sc);
                    case HirCallTarget.Dynamic dc -> calls.emitDynamicCall(c, dc);
                    case HirCallTarget.OverloadDispatch od -> calls.emitOverloadDispatch(c, od);
                    case HirCallTarget.CoreMethod cm -> core.emitCoreMethodCall(c, cm);
                    case HirCallTarget.JavaMethod jm -> core.emitPortableJavaMethodCall(c, jm);
                    case HirCallTarget.JavaConstructor jc ->
                            calls.emitPortableJavaConstructorCall(c, jc);
                }
            }
            case HirExpr.MakeOverloadSet m -> calls.emitMakeOverloadSet(m);
            case HirExpr.OverloadSelect s -> calls.emitOverloadSelect(s);
            default -> {
                rt.emitStringLit(
                        ctx.code,
                        "Not yet implemented in Wasm backend: " + expr.getClass().getSimpleName());
                ctx.code.i32Const(siteId(expr)).call(rt.fnThrowMsg).unreachable();
                ctx.stackKind = PrimitiveKind.NONE;
            }
        }
    }

    private void emitCoerce(HirExpr.Coerce c) {
        switch (c.op()) {
            case org.babblelang.ir.hir.CoerceOp.NonNull n -> controlTypes.emitNonNull(c, n);
            case org.babblelang.ir.hir.CoerceOp.Convert cv ->
                    WasmConvEmitter.emitConvert(this, ts, rt, ops, c, cv);
            case org.babblelang.ir.hir.CoerceOp.ProvenConvert pv ->
                    WasmConvEmitter.emitProvenConvert(this, ts, rt, c, pv);
            case org.babblelang.ir.hir.CoerceOp.BoxFlagSet bf ->
                    linker.flagSets().emitBoxFlagSet(this, c, bf);
            case org.babblelang.ir.hir.CoerceOp.UnboxFlagSet uf ->
                    linker.flagSets().emitUnboxFlagSet(this, c, uf);
            case org.babblelang.ir.hir.CoerceOp.Widen w -> {
                emitAndWiden(c.operand());
                widenStackRank(w.wideningRank(), c.meta().line());
            }
            case org.babblelang.ir.hir.CoerceOp.SpreadAdapt s -> emitSpreadAdapt(c, s);
            case org.babblelang.ir.hir.CoerceOp.JavaSamAdapt jsa -> {
                if (jsa.target() != null
                        && jsa.target().samInterface() == java.util.Comparator.class) {
                    emitBoxed(c.operand());
                    ctx.stackKind = PrimitiveKind.NONE;
                } else {
                    rt.emitStringLit(ctx.code, "Not yet implemented in Wasm backend: JavaSamAdapt");
                    ctx.code.i32Const(siteId(c)).call(rt.fnThrowMsg).unreachable();
                    ctx.stackKind = PrimitiveKind.NONE;
                }
            }
        }
    }

    public void emitAndWiden(HirExpr expr) {
        emitExpr(expr);
        widenStackRank(expr.meta().wideningRank(), expr.meta().line());
    }

    public void emitAs(HirExpr expr, PrimitiveKind desired) {
        emitAndWiden(expr);
        org.babblelang.ir.hir.HirFlagSetMeta fs =
                desired.isPrimitive() ? expr.meta().flagSet() : null;
        convertStack(ctx.stackKind, desired, expr.meta().line(), fs);
    }

    /**
     * {@link #emitAs(HirExpr, PrimitiveKind)} for a target that may be a {@code flagset of E}: an
     * argument of type {@code T} holds it boxed and does not know its type ({@code BIP082}).
     */
    public void emitAs(
            HirExpr expr,
            PrimitiveKind desired,
            org.babblelang.ir.hir.HirFlagSetMeta targetFlagSet) {
        emitAndWiden(expr);
        convertStack(ctx.stackKind, desired, expr.meta().line(), targetFlagSet);
    }

    /**
     * Sets the kind of the result that a direct call of {@code callee} left on the stack. The raw
     * bits of a flagset are boxed when the call has another type, such as {@code T} or {@code any}.
     */
    public void callResult(org.babblelang.ir.hir.HirFunction callee, ExprMeta call) {
        ctx.stackKind = callee.returnKind();
        if (callee.returnFlagSet() != null && call.flagSet() == null) {
            ctx.stackFlagSet = callee.returnFlagSet();
            convertStack(ctx.stackKind, PrimitiveKind.NONE, call.line());
        }
    }

    public void emitBoxed(HirExpr expr) {
        emitAs(expr, PrimitiveKind.NONE);
    }

    public void emitVoid(HirExpr expr) {
        // Boxing and widening cannot fail: a discarded one only needs its operand's effects.
        if (expr instanceof HirExpr.Coerce c
                && ((c.op() instanceof org.babblelang.ir.hir.CoerceOp.Convert cv
                                && cv.targetKind() == PrimitiveKind.NONE
                                && !cv.isChecked())
                        || c.op() instanceof org.babblelang.ir.hir.CoerceOp.BoxFlagSet
                        || c.op() instanceof org.babblelang.ir.hir.CoerceOp.Widen)) {
            emitVoid(c.operand());
            return;
        }
        if (expr instanceof HirExpr.If
                || expr instanceof HirExpr.Block
                || expr instanceof HirExpr.While
                || expr instanceof HirExpr.For) {
            emitExpr(expr, true);
        } else {
            emitExpr(expr);
            ctx.code.drop();
        }
        ctx.stackKind = PrimitiveKind.NONE;
        ctx.stackFlagSet = null;
    }

    public void emitStmtList(List<HirExpr> stmts, PrimitiveKind desired) {
        if (stmts.isEmpty()) {
            ts.emitDefaultValue(ctx.code, ts.valTypeFor(desired));
            ctx.stackKind = desired;
            ctx.stackFlagSet = null;
            return;
        }
        for (int i = 0; i < stmts.size() - 1; i++) {
            emitVoid(stmts.get(i));
        }
        emitAs(stmts.get(stmts.size() - 1), desired);
    }

    // ---------------------------------------------------------------- stack conversions & widening

    public void convertStack(PrimitiveKind from, PrimitiveKind to, int line) {
        convertStack(from, to, line, null);
    }

    public void convertStack(
            PrimitiveKind from,
            PrimitiveKind to,
            int line,
            org.babblelang.ir.hir.HirFlagSetMeta targetFs) {
        if (from == to) {
            return;
        }
        if (to == PrimitiveKind.NONE && ctx.stackFlagSet != null) {
            linker.flagSets().emitBoxOnStack(ctx.code, ctx, ctx.stackFlagSet);
            ctx.stackKind = PrimitiveKind.NONE;
            ctx.stackFlagSet = null;
            return;
        }
        if (from == PrimitiveKind.NONE && targetFs != null && to == targetFs.storageKind()) {
            linker.flagSets().emitUnboxOnStack(ctx.code, targetFs, line);
            ctx.stackKind = to;
            ctx.stackFlagSet = targetFs;
            return;
        }
        convertRawValue(from, to, line);
        ctx.stackKind = to;
        ctx.stackFlagSet = null;
    }

    public void convertRawValue(PrimitiveKind from, PrimitiveKind to, int line) {
        if (from == to) {
            return;
        }
        WasmCodeBuilder c = ctx.code;
        if (to == PrimitiveKind.NONE) {
            c.call(rt.boxFuncFor(from));
            return;
        }
        if (from == PrimitiveKind.NONE) {
            c.i32Const(line).call(rt.unboxFuncFor(to));
            return;
        }
        if (from == PrimitiveKind.FLOAT16) {
            if (to == PrimitiveKind.FLOAT) {
                c.call(rt.fnF16ToF32);
                return;
            }
            if (to == PrimitiveKind.DOUBLE) {
                c.call(rt.fnF16ToF32).op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
                return;
            }
        }
        if (from == PrimitiveKind.BFLOAT16) {
            if (to == PrimitiveKind.FLOAT) {
                c.call(rt.fnBf16ToF32);
                return;
            }
            if (to == PrimitiveKind.DOUBLE) {
                c.call(rt.fnBf16ToF32).op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
                return;
            }
        }
        // Primitive-to-primitive widening
        if (emitPrimitiveWidening(c, from, to)) {
            return;
        }
        // Fallback: box then unbox
        c.call(rt.boxFuncFor(from)).i32Const(line).call(rt.unboxFuncFor(to));
    }

    public static boolean emitPrimitiveWidening(
            WasmCodeBuilder c, PrimitiveKind from, PrimitiveKind to) {
        if (from == to) {
            return true;
        }
        int fr = from.numericRank();
        int tr = to.numericRank();
        if (fr < 0 || tr < 0 || fr >= tr) {
            return false;
        }
        if (tr <= 2) {
            return true; // byte/short -> short/int are all sign-extended i32
        }
        if (tr == 3) {
            c.op(WasmInstr.SimpleOp.I64_EXTEND_I32_S);
            return true;
        }
        if (tr == 4) {
            if (fr <= 2) {
                c.op(WasmInstr.SimpleOp.F32_CONVERT_I32_S);
            } else {
                c.op(WasmInstr.SimpleOp.F32_CONVERT_I64_S);
            }
            return true;
        }
        // tr == 5 (double)
        if (fr <= 2) {
            c.op(WasmInstr.SimpleOp.F64_CONVERT_I32_S);
        } else if (fr == 3) {
            c.op(WasmInstr.SimpleOp.F64_CONVERT_I64_S);
        } else {
            c.op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
        }
        return true;
    }

    public void widenStackRank(int rank, int line) {
        if (rank < 0) {
            return;
        }
        PrimitiveKind target =
                switch (rank) {
                    case 1 -> PrimitiveKind.SHORT;
                    case 2 -> PrimitiveKind.INT;
                    case 3 -> PrimitiveKind.LONG;
                    case 4 -> PrimitiveKind.FLOAT;
                    case 5 -> PrimitiveKind.DOUBLE;
                    default -> PrimitiveKind.NONE;
                };
        if (ctx.stackKind.isPrimitive() && target != PrimitiveKind.NONE) {
            convertStack(ctx.stackKind, target, line);
            return;
        }
        if (ctx.stackKind == PrimitiveKind.NONE) {
            ctx.code.i32Const(rank).call(rt.fnWidenNumeric);
        }
    }

    // ---------------------------------------------------------------- literals

    private void emitConst(HirExpr.Const c) {
        emitConstValue(c.value(), c.meta().line());
    }

    public void emitConstValue(Object v, int line) {
        WasmCodeBuilder b = ctx.code;
        if (v == null) {
            b.refNull(ts.anyType);
            ctx.stackKind = PrimitiveKind.NONE;
        } else if (v instanceof Integer iv) {
            b.i32Const(iv);
            ctx.stackKind = PrimitiveKind.INT;
        } else if (v instanceof Long lv) {
            b.i64Const(lv);
            ctx.stackKind = PrimitiveKind.LONG;
        } else if (v instanceof Double dv) {
            b.f64Const(dv);
            ctx.stackKind = PrimitiveKind.DOUBLE;
        } else if (v instanceof Float fv) {
            b.f32Const(fv);
            ctx.stackKind = PrimitiveKind.FLOAT;
        } else if (v instanceof org.babblelang.runtime.jvm.Float16 f16) {
            b.i32Const(f16.rawBits() & 0xFFFF);
            ctx.stackKind = PrimitiveKind.FLOAT16;
        } else if (v instanceof org.babblelang.runtime.jvm.BFloat16 bf16) {
            b.i32Const(bf16.rawBits() & 0xFFFF);
            ctx.stackKind = PrimitiveKind.BFLOAT16;
        } else if (v instanceof Boolean bv) {
            b.i32Const(bv ? 1 : 0);
            ctx.stackKind = PrimitiveKind.BOOL;
        } else if (v instanceof Character cv) {
            b.i32Const(cv);
            ctx.stackKind = PrimitiveKind.CHAR;
        } else if (v instanceof Byte bv) {
            b.i32Const(bv);
            ctx.stackKind = PrimitiveKind.BYTE;
        } else if (v instanceof Short sv) {
            b.i32Const(sv);
            ctx.stackKind = PrimitiveKind.SHORT;
        } else if (v instanceof String sv) {
            rt.emitStringLit(b, sv);
            ctx.stackKind = PrimitiveKind.NONE;
        } else {
            rt.emitStringLit(b, "Unsupported constant: " + v);
            b.i32Const(siteIdForLine(line)).call(rt.fnThrowMsg).unreachable();
            ctx.stackKind = PrimitiveKind.NONE;
        }
    }

    private void emitIntParseFallback(HirExpr.Intrinsic in, HirIntrinsic.IntParseFallback f) {
        rt.emitStringLit(ctx.code, "For input string: \"" + f.text() + "\"");
        ctx.code.i32Const(siteId(in)).call(rt.fnThrowMsg).unreachable();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitCoreExceptionRef() {
        int g = ops.builtinCallableGlobal("exception");
        ctx.code.globalGet(g).refAsNonNull();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    // ---------------------------------------------------------------- variable & def forwarders

    public void emitVarRead(HirVar v, int line) {
        varDefs.emitVarRead(v, line);
    }

    public static boolean isBuiltinName(String name) {
        return switch (name) {
            case "print",
                    "println",
                    "affiche",
                    "afficherc",
                    "assert",
                    "suppose",
                    "same",
                    "classof",
                    "move",
                    "freeze",
                    "discard",
                    "byte",
                    "short",
                    "int",
                    "long",
                    "float16",
                    "bfloat16",
                    "float",
                    "double",
                    "bool",
                    "char",
                    "string",
                    "exception" ->
                    true;
            default -> false;
        };
    }

    public void storeVarSlotAndKeep(VarSlot slot) {
        varDefs.storeVarSlotAndKeep(slot, false);
    }

    public void storeVarSlotAndKeep(VarSlot slot, boolean markDefined) {
        varDefs.storeVarSlotAndKeep(slot, markDefined);
    }

    public void emitCompoundValue(
            PrimitiveKind lhsKind,
            Runnable emitLhs,
            String assignOp,
            HirExpr rhs,
            String lhsText,
            String rhsText,
            int line) {
        operators.emitCompoundValue(lhsKind, emitLhs, assignOp, rhs, lhsText, rhsText, line);
    }

    public static boolean isProvenNonNegativeScalar(HirExpr expr) {
        return WasmOperatorEmitter.isProvenNonNegativeScalar(expr);
    }

    static boolean isProvenPositiveScalar(HirExpr expr) {
        return WasmOperatorEmitter.isProvenPositiveScalar(expr);
    }

    public void emitTruthValue(HirExpr expr) {
        operators.emitTruthValue(expr);
    }

    // ---------------------------------------------------------------- type-check & capture
    // forwarders

    public void emitDescCheck(
            WasmCodeBuilder c, int valLocal, WasmTypeDesc desc, boolean forAsCast) {
        controlTypes.emitDescCheck(c, valLocal, desc, forAsCast);
    }

    public void emitCapturePush(HirVar cv, int line) {
        varDefs.emitCapturePush(cv, line);
    }

    private void emitSpreadAdapt(
            HirExpr.Coerce expr, org.babblelang.ir.hir.CoerceOp.SpreadAdapt s) {
        WasmCodeBuilder c = ctx.code;
        int line = expr.meta().line();
        LoweringTargets.SpreadAdapt adapt = s.adapt();
        if (adapt == null
                || adapt.kind() == LoweringTargets.SpreadKind.NONE
                || adapt.kind() == LoweringTargets.SpreadKind.AS_IS
                || adapt.kind() == LoweringTargets.SpreadKind.TO_ITERABLE) {
            emitBoxed(expr.operand());
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        emitBoxed(expr.operand());
        int src = ctx.newLocal("$spSrc", ts.anyRef());
        c.localSet(src);
        emitSpreadAdaptValue(src, adapt, line);
    }

    /** Adapts an already-evaluated boxed spread value in {@code src} according to {@code adapt}. */
    public void emitSpreadAdaptValue(int src, LoweringTargets.SpreadAdapt adapt, int line) {
        WasmCodeBuilder c = ctx.code;
        if (adapt == null
                || adapt.kind() == LoweringTargets.SpreadKind.NONE
                || adapt.kind() == LoweringTargets.SpreadKind.AS_IS
                || adapt.kind() == LoweringTargets.SpreadKind.TO_ITERABLE) {
            c.localGet(src);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        switch (adapt.kind()) {
            case TO_LIST_COPY -> {
                int l = ctx.newLocal("$spList", WasmValType.ref(ts.listType));
                c.i32Const(4)
                        .call(linker.collections().fnListNew)
                        .localTee(l)
                        .localGet(src)
                        .i32Const(line)
                        .call(linker.collections().fnListAddAll)
                        .drop()
                        .localGet(l);
            }
            case TO_LIST_BORROWED -> {
                linker.openCollections().emitIsList(c, src);
                c.if_(ts.anyRef()).localGet(src).else_();
                int l = ctx.newLocal("$spListB", WasmValType.ref(ts.listType));
                c.i32Const(4)
                        .call(linker.collections().fnListNew)
                        .localTee(l)
                        .localGet(src)
                        .i32Const(line)
                        .call(linker.collections().fnListAddAll)
                        .drop()
                        .localGet(l)
                        .end();
            }
            case TO_ARRAY -> {
                int l = ctx.newLocal("$spArrL", WasmValType.ref(ts.listType));
                c.i32Const(4)
                        .call(linker.collections().fnListNew)
                        .localTee(l)
                        .localGet(src)
                        .i32Const(line)
                        .call(linker.collections().fnListAddAll)
                        .drop();
                Class<?> comp = adapt.arrayComponentType();
                PrimitiveKind ek = PrimitiveKind.NONE;
                if (comp == int.class) ek = PrimitiveKind.INT;
                else if (comp == double.class) ek = PrimitiveKind.DOUBLE;
                else if (comp == long.class) ek = PrimitiveKind.LONG;
                else if (comp == float.class) ek = PrimitiveKind.FLOAT;
                else if (comp == byte.class) ek = PrimitiveKind.BYTE;
                else if (comp == short.class) ek = PrimitiveKind.SHORT;
                else if (comp == org.babblelang.runtime.jvm.Float16.class)
                    ek = PrimitiveKind.FLOAT16;
                else if (comp == org.babblelang.runtime.jvm.BFloat16.class)
                    ek = PrimitiveKind.BFLOAT16;
                else if (comp == boolean.class) ek = PrimitiveKind.BOOL;
                else if (comp == char.class) ek = PrimitiveKind.CHAR;
                arrOps.emitArrayFromList(this, l, ek, line);
            }
            default -> c.localGet(src);
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }
}
