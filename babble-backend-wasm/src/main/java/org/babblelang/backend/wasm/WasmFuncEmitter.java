package org.babblelang.backend.wasm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirLoweringRules;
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

            // Initialize all top-level module globals to $G_UNDEFINED
            for (int g : modInfo.topLevelGlobals.values()) {
                c.globalGet(rt.gUndefined).globalSet(g);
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
                Integer g = modInfo.topLevelGlobals.get(exportNames[i]);
                if (g != null) {
                    c.localGet(expArrLocal)
                            .refAsNonNull()
                            .i32Const(i)
                            .globalGet(g)
                            .arraySet(ts.anyArrType);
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
     * The declared type of the plain local that {@code expr} reads, when it is a reference type
     * narrower than {@code $Any} (a typed parameter, {@code BIP071-D11}); otherwise {@code null}.
     */
    public WasmValType typedLocalRead(HirExpr expr) {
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
                    case HirIntrinsic.Range r -> core.emitRange(in, r);
                    case HirIntrinsic.EnumOp e -> linker.enums().emitEnumOp(this, in, e);
                    case HirIntrinsic.FlagSetOp fo -> linker.flagSets().emitFlagSetOp(this, in, fo);
                }
            }
            case HirExpr.TensorFusedKernel fk -> tensors.emitTensorFusedKernel(fk);
            case HirExpr.Unary u -> emitUnary(u);
            case HirExpr.Binary b -> emitBinary(b);
            case HirExpr.Logic l -> emitLogic(l);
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
            case HirExpr.Literally l -> emitAndWiden(l.body());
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
            case org.babblelang.ir.hir.CoerceOp.JavaSamAdapt ignored -> {
                rt.emitStringLit(ctx.code, "Not yet implemented in Wasm backend: JavaSamAdapt");
                ctx.code.i32Const(siteId(c)).call(rt.fnThrowMsg).unreachable();
                ctx.stackKind = PrimitiveKind.NONE;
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
        HirExpr.BinaryOp binOp =
                switch (assignOp) {
                    case "+", "+=" -> HirExpr.BinaryOp.ADD;
                    case "-", "-=" -> HirExpr.BinaryOp.SUB;
                    case "*", "*=" -> HirExpr.BinaryOp.MUL;
                    case "/", "/=" -> HirExpr.BinaryOp.DIV;
                    case "//", "//=" -> HirExpr.BinaryOp.FLOOR_DIV;
                    case "%", "%=" -> HirExpr.BinaryOp.MOD;
                    case "&", "&=" -> HirExpr.BinaryOp.BIT_AND;
                    case "|", "|=" -> HirExpr.BinaryOp.BIT_OR;
                    case "^", "^=" -> HirExpr.BinaryOp.BIT_XOR;
                    case "<<", "<<=" -> HirExpr.BinaryOp.SHL;
                    case ">>", ">>=" -> HirExpr.BinaryOp.SHR;
                    case ">>>", ">>>=" -> HirExpr.BinaryOp.USHR;
                    default ->
                            throw new IllegalArgumentException(
                                    "Unknown compound operator: " + assignOp);
                };
        PrimitiveKind rk = rhs.meta().kind();
        if (binOp.isBitwise()
                && !binOp.isShift()
                && lhsKind == PrimitiveKind.BOOL
                && rk == PrimitiveKind.BOOL) {
            emitLhs.run();
            emitAs(rhs, PrimitiveKind.BOOL);
            ctx.code.op(
                    switch (binOp) {
                        case BIT_AND -> WasmInstr.SimpleOp.I32_AND;
                        case BIT_OR -> WasmInstr.SimpleOp.I32_OR;
                        case BIT_XOR -> WasmInstr.SimpleOp.I32_XOR;
                        default -> throw new IllegalStateException();
                    });
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }
        if (lhsKind.isNumeric() && rk.isNumeric()) {
            boolean integralOnly = binOp == HirExpr.BinaryOp.FLOOR_DIV || binOp.isBitwise();
            if (!integralOnly
                    || (lhsKind.numericRank() >= 0
                            && lhsKind.numericRank() <= 3
                            && rk.numericRank() >= 0
                            && rk.numericRank() <= 3)) {
                PrimitiveKind target;
                if (binOp == HirExpr.BinaryOp.DIV) {
                    if (lhsKind == PrimitiveKind.FLOAT16 && rk == PrimitiveKind.FLOAT16) {
                        target = PrimitiveKind.FLOAT16;
                    } else if (lhsKind == PrimitiveKind.BFLOAT16 && rk == PrimitiveKind.BFLOAT16) {
                        target = PrimitiveKind.BFLOAT16;
                    } else {
                        target =
                                (lhsKind == PrimitiveKind.FLOAT
                                                        || rk == PrimitiveKind.FLOAT
                                                        || lhsKind.isHalfFloat()
                                                        || rk.isHalfFloat())
                                                && lhsKind != PrimitiveKind.DOUBLE
                                                && rk != PrimitiveKind.DOUBLE
                                                && lhsKind != PrimitiveKind.LONG
                                                && rk != PrimitiveKind.LONG
                                        ? PrimitiveKind.FLOAT
                                        : PrimitiveKind.DOUBLE;
                    }
                } else if (binOp.isShift()) {
                    target = lhsKind == PrimitiveKind.LONG ? PrimitiveKind.LONG : PrimitiveKind.INT;
                } else {
                    target = PrimitiveKind.binaryPromote(lhsKind, rk);
                }
                if (target != PrimitiveKind.NONE) {
                    emitLhs.run();
                    convertStack(ctx.stackKind, target, line);
                    emitPrimBinaryRhsAndOp(binOp, target, rhs, line);
                    ctx.stackKind = target;
                    return;
                }
            }
        }
        emitLhs.run();
        convertStack(ctx.stackKind, PrimitiveKind.NONE, line);
        emitBoxed(rhs);
        rt.emitStringLit(ctx.code, lhsText != null ? lhsText : "");
        rt.emitStringLit(ctx.code, rhsText != null ? rhsText : "");
        ctx.code.i32Const(line).call(dynBinOpFunc(binOp));
        ctx.stackKind = PrimitiveKind.NONE;
    }

    // ---------------------------------------------------------------- unary, binary, logic

    private void emitUnary(HirExpr.Unary u) {
        WasmCodeBuilder c = ctx.code;
        if (u.op() == HirExpr.UnaryOp.NOT) {
            emitTruthValue(u.operand());
            c.op(WasmInstr.SimpleOp.I32_EQZ);
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }
        if (u.op() == HirExpr.UnaryOp.BIT_NOT) {
            PrimitiveKind ok = u.operand().meta().kind();
            if (ok.numericRank() >= 0 && ok.numericRank() <= 3) {
                if (ok.numericRank() <= 2) {
                    emitAs(u.operand(), PrimitiveKind.INT);
                    c.i32Const(-1).op(WasmInstr.SimpleOp.I32_XOR);
                    ctx.stackKind = PrimitiveKind.INT;
                } else {
                    emitAs(u.operand(), PrimitiveKind.LONG);
                    c.i64Const(-1L).op(WasmInstr.SimpleOp.I64_XOR);
                    ctx.stackKind = PrimitiveKind.LONG;
                }
                return;
            }
            emitBoxed(u.operand());
            rt.emitStringLit(c, u.operandText() != null ? u.operandText() : "");
            c.i32Const(u.meta().line()).call(ops.fnDynBitNot);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        // NEGATE
        PrimitiveKind ok = u.operand().meta().kind();
        if (ok.isHalfFloat()) {
            emitAs(u.operand(), ok);
            c.i32Const(0x8000).op(WasmInstr.SimpleOp.I32_XOR);
            ctx.stackKind = ok;
            return;
        }
        if (ok.numericRank() >= 0) {
            if (ok.numericRank() <= 2) {
                c.i32Const(0);
                emitAs(u.operand(), PrimitiveKind.INT);
                c.op(WasmInstr.SimpleOp.I32_SUB);
                ctx.stackKind = PrimitiveKind.INT;
            } else if (ok == PrimitiveKind.LONG) {
                c.i64Const(0L);
                emitAs(u.operand(), PrimitiveKind.LONG);
                c.op(WasmInstr.SimpleOp.I64_SUB);
                ctx.stackKind = PrimitiveKind.LONG;
            } else if (ok == PrimitiveKind.FLOAT) {
                emitAs(u.operand(), PrimitiveKind.FLOAT);
                c.op(WasmInstr.SimpleOp.F32_NEG);
                ctx.stackKind = PrimitiveKind.FLOAT;
            } else {
                emitAs(u.operand(), PrimitiveKind.DOUBLE);
                c.op(WasmInstr.SimpleOp.F64_NEG);
                ctx.stackKind = PrimitiveKind.DOUBLE;
            }
            return;
        }
        emitBoxed(u.operand());
        rt.emitStringLit(c, u.operandText() != null ? u.operandText() : "");
        c.i32Const(u.meta().line()).call(ops.fnDynNeg);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitBinary(HirExpr.Binary b) {
        WasmCodeBuilder c = ctx.code;
        PrimitiveKind lk = b.left().meta().kind();
        PrimitiveKind rk = b.right().meta().kind();

        if (b.op().isComparison()) {
            emitComparison(b, lk, rk);
            return;
        }

        // Fast primitive boolean bitwise (&, |, ^)
        if (b.op().isBitwise()
                && !b.op().isShift()
                && b.meta().kind() == PrimitiveKind.BOOL
                && lk == PrimitiveKind.BOOL
                && rk == PrimitiveKind.BOOL) {
            emitAs(b.left(), PrimitiveKind.BOOL);
            emitAs(b.right(), PrimitiveKind.BOOL);
            c.op(
                    switch (b.op()) {
                        case BIT_AND -> WasmInstr.SimpleOp.I32_AND;
                        case BIT_OR -> WasmInstr.SimpleOp.I32_OR;
                        case BIT_XOR -> WasmInstr.SimpleOp.I32_XOR;
                        default -> throw new IllegalStateException();
                    });
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }

        // Fast primitive arithmetic and bitwise
        if (lk.isNumeric() && rk.isNumeric()) {
            PrimitiveKind target = b.meta().kind();
            if (target.isNumeric()) {
                if (target.isHalfFloat()) {
                    int toF32 = target == PrimitiveKind.FLOAT16 ? rt.fnF16ToF32 : rt.fnBf16ToF32;
                    int fromF32 = target == PrimitiveKind.FLOAT16 ? rt.fnF32ToF16 : rt.fnF32ToBf16;
                    emitAs(b.left(), target);
                    c.call(toF32);
                    emitAs(b.right(), target);
                    c.call(toF32);
                    emitPrimArithmeticOp(b.op(), PrimitiveKind.FLOAT);
                    c.call(fromF32);
                    ctx.stackKind = target;
                    return;
                }
                emitAs(b.left(), target);
                emitPrimBinaryRhsAndOp(b.op(), target, b.left(), b.right(), b.meta().line());
                ctx.stackKind = target;
                return;
            }
        }

        // Fast string + anything (BIP073-D4: bypass fnFormat & boxing for static string/primitive
        // RHS)
        if (b.op() == HirExpr.BinaryOp.ADD && b.left().meta().stringType()) {
            emitBoxed(b.left());
            c.refCast(ts.stringType);
            if (b.right().meta().stringType() && b.right().meta().nonNull()) {
                emitBoxed(b.right());
                c.refCast(ts.stringType);
            } else if ((rk == PrimitiveKind.INT
                            || rk == PrimitiveKind.BYTE
                            || rk == PrimitiveKind.SHORT)
                    && b.right().meta().flagSet() == null) {
                emitAs(b.right(), PrimitiveKind.INT);
                c.call(rt.fnIntToStr);
            } else if (rk == PrimitiveKind.LONG && b.right().meta().flagSet() == null) {
                emitAs(b.right(), PrimitiveKind.LONG);
                c.call(rt.fnLongToStr);
            } else if (rk == PrimitiveKind.CHAR) {
                emitAs(b.right(), PrimitiveKind.CHAR);
                c.call(rt.fnCharToStr);
            } else if (rk == PrimitiveKind.DOUBLE) {
                emitAs(b.right(), PrimitiveKind.DOUBLE);
                c.call(rt.fnDoubleToStr);
            } else if (rk == PrimitiveKind.FLOAT) {
                emitAs(b.right(), PrimitiveKind.FLOAT);
                c.call(rt.fnFloatToStr);
            } else if (rk.isHalfFloat()) {
                emitAs(b.right(), rk);
                c.call(rk == PrimitiveKind.FLOAT16 ? rt.fnF16ToF32 : rt.fnBf16ToF32)
                        .call(rt.fnFloatToStr);
            } else if (rk == PrimitiveKind.BOOL) {
                emitAs(b.right(), PrimitiveKind.BOOL);
                c.if_(WasmValType.ref(ts.stringType));
                rt.emitStringLit(c, "true");
                c.else_();
                rt.emitStringLit(c, "false");
                c.end();
            } else {
                emitBoxed(b.right());
                c.call(rt.fnFormat);
            }
            c.call(rt.fnStrConcat);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }

        // Dynamic boxed arithmetic (handles numbers, strings, and Babble operator methods)
        emitBoxed(b.left());
        emitBoxed(b.right());
        rt.emitStringLit(c, b.leftText() != null ? b.leftText() : "");
        rt.emitStringLit(c, b.rightText() != null ? b.rightText() : "");
        c.i32Const(b.meta().line()).call(dynBinOpFunc(b.op()));
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitPrimBinaryRhsAndOp(
            HirExpr.BinaryOp op, PrimitiveKind target, HirExpr rhs, int line) {
        emitPrimBinaryRhsAndOp(op, target, null, rhs, line);
    }

    private void emitPrimBinaryRhsAndOp(
            HirExpr.BinaryOp op, PrimitiveKind target, HirExpr lhs, HirExpr rhs, int line) {
        WasmCodeBuilder c = ctx.code;
        if ((op == HirExpr.BinaryOp.MOD || op == HirExpr.BinaryOp.FLOOR_DIV)
                && (target == PrimitiveKind.INT || target == PrimitiveKind.LONG)) {
            boolean rightPositive = false;
            if (rhs instanceof HirExpr.Const cst && cst.value() instanceof Number n) {
                long v = target == PrimitiveKind.LONG ? n.longValue() : n.intValue();
                if (v > 0L) {
                    rightPositive = true;
                    if ((v & (v - 1L)) == 0L) {
                        if (op == HirExpr.BinaryOp.MOD) {
                            if (target == PrimitiveKind.LONG) {
                                c.i64Const(v - 1L).op(WasmInstr.SimpleOp.I64_AND);
                            } else {
                                c.i32Const((int) (v - 1L)).op(WasmInstr.SimpleOp.I32_AND);
                            }
                        } else {
                            int shift = Long.numberOfTrailingZeros(v);
                            if (target == PrimitiveKind.LONG) {
                                c.i64Const(shift).op(WasmInstr.SimpleOp.I64_SHR_S);
                            } else {
                                c.i32Const(shift).op(WasmInstr.SimpleOp.I32_SHR_S);
                            }
                        }
                        return;
                    }
                }
            } else if (isProvenPositiveScalar(rhs)) {
                rightPositive = true;
            }
            if (rightPositive && isProvenNonNegativeScalar(lhs)) {
                emitAs(rhs, target);
                if (target == PrimitiveKind.LONG) {
                    c.op(
                            op == HirExpr.BinaryOp.MOD
                                    ? WasmInstr.SimpleOp.I64_REM_U
                                    : WasmInstr.SimpleOp.I64_DIV_U);
                } else {
                    c.op(
                            op == HirExpr.BinaryOp.MOD
                                    ? WasmInstr.SimpleOp.I32_REM_U
                                    : WasmInstr.SimpleOp.I32_DIV_U);
                }
                return;
            }
            emitAs(rhs, target);
            c.i32Const(siteIdForLine(line));
            if (target == PrimitiveKind.LONG) {
                c.call(op == HirExpr.BinaryOp.MOD ? ops.fnFloorModLong : ops.fnFloorDivLong);
            } else {
                c.call(op == HirExpr.BinaryOp.MOD ? ops.fnFloorModInt : ops.fnFloorDivInt);
            }
            return;
        }
        if (op.isShift()
                && target == PrimitiveKind.INT
                && rhs.meta().kind() == PrimitiveKind.LONG) {
            emitAs(rhs, PrimitiveKind.LONG);
            c.op(WasmInstr.SimpleOp.I32_WRAP_I64);
        } else {
            emitAs(rhs, target);
        }
        emitPrimArithmeticOp(op, target);
    }

    public static boolean isProvenNonNegativeScalar(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr.meta().kind() == PrimitiveKind.CHAR) {
            return true;
        }
        if (expr.meta().bounds() != null && expr.meta().bounds().isNonNegative()) {
            return true;
        }
        HirExpr cur = expr;
        while (true) {
            if (cur instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
                cur = b.statements().get(0);
            } else if (cur instanceof HirExpr.Annotation a
                    && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Narrow) {
                cur = a.operand();
            } else {
                break;
            }
            if (cur.meta().bounds() != null && cur.meta().bounds().isNonNegative()) {
                return true;
            }
        }
        return cur instanceof HirExpr.Const c
                && ((c.value() instanceof Number n && n.longValue() >= 0L)
                        || c.value() instanceof Character);
    }

    static boolean isProvenPositiveScalar(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr.meta().bounds() != null && expr.meta().bounds().isPositive()) {
            return true;
        }
        HirExpr cur = expr;
        while (true) {
            if (cur instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
                cur = b.statements().get(0);
            } else if (cur instanceof HirExpr.Annotation a
                    && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Narrow) {
                cur = a.operand();
            } else {
                break;
            }
            if (cur.meta().bounds() != null && cur.meta().bounds().isPositive()) {
                return true;
            }
        }
        return cur instanceof HirExpr.Const c
                && c.value() instanceof Number n
                && n.longValue() > 0L;
    }

    private void emitPrimArithmeticOp(HirExpr.BinaryOp op, PrimitiveKind target) {
        WasmCodeBuilder c = ctx.code;
        switch (target) {
            case BYTE, SHORT, INT ->
                    c.op(
                            switch (op) {
                                case ADD -> WasmInstr.SimpleOp.I32_ADD;
                                case SUB -> WasmInstr.SimpleOp.I32_SUB;
                                case MUL -> WasmInstr.SimpleOp.I32_MUL;
                                case BIT_AND -> WasmInstr.SimpleOp.I32_AND;
                                case BIT_OR -> WasmInstr.SimpleOp.I32_OR;
                                case BIT_XOR -> WasmInstr.SimpleOp.I32_XOR;
                                case SHL -> WasmInstr.SimpleOp.I32_SHL;
                                case SHR -> WasmInstr.SimpleOp.I32_SHR_S;
                                case USHR -> WasmInstr.SimpleOp.I32_SHR_U;
                                default -> throw new IllegalStateException("Int op: " + op);
                            });
            case LONG ->
                    c.op(
                            switch (op) {
                                case ADD -> WasmInstr.SimpleOp.I64_ADD;
                                case SUB -> WasmInstr.SimpleOp.I64_SUB;
                                case MUL -> WasmInstr.SimpleOp.I64_MUL;
                                case BIT_AND -> WasmInstr.SimpleOp.I64_AND;
                                case BIT_OR -> WasmInstr.SimpleOp.I64_OR;
                                case BIT_XOR -> WasmInstr.SimpleOp.I64_XOR;
                                case SHL -> WasmInstr.SimpleOp.I64_SHL;
                                case SHR -> WasmInstr.SimpleOp.I64_SHR_S;
                                case USHR -> WasmInstr.SimpleOp.I64_SHR_U;
                                default -> throw new IllegalStateException("Long op: " + op);
                            });
            case FLOAT16 -> {
                int tmpR = ctx.newLocal("$h16R", WasmValType.I32);
                c.localSet(tmpR).call(rt.fnF16ToF32).localGet(tmpR).call(rt.fnF16ToF32);
                emitPrimArithmeticOp(op, PrimitiveKind.FLOAT);
                c.call(rt.fnF32ToF16);
            }
            case BFLOAT16 -> {
                int tmpR = ctx.newLocal("$hbfR", WasmValType.I32);
                c.localSet(tmpR).call(rt.fnBf16ToF32).localGet(tmpR).call(rt.fnBf16ToF32);
                emitPrimArithmeticOp(op, PrimitiveKind.FLOAT);
                c.call(rt.fnF32ToBf16);
            }
            case FLOAT ->
                    c.op(
                            switch (op) {
                                case ADD -> WasmInstr.SimpleOp.F32_ADD;
                                case SUB -> WasmInstr.SimpleOp.F32_SUB;
                                case MUL -> WasmInstr.SimpleOp.F32_MUL;
                                case DIV -> WasmInstr.SimpleOp.F32_DIV;
                                default -> throw new IllegalStateException("Float op: " + op);
                            });
            case DOUBLE ->
                    c.op(
                            switch (op) {
                                case ADD -> WasmInstr.SimpleOp.F64_ADD;
                                case SUB -> WasmInstr.SimpleOp.F64_SUB;
                                case MUL -> WasmInstr.SimpleOp.F64_MUL;
                                case DIV -> WasmInstr.SimpleOp.F64_DIV;
                                default -> throw new IllegalStateException("Double op: " + op);
                            });
            default -> throw new IllegalStateException("Non-numeric target: " + target);
        }
    }

    private int dynBinOpFunc(HirExpr.BinaryOp op) {
        return switch (op) {
            case ADD -> ops.fnDynAdd;
            case SUB -> ops.fnDynSub;
            case MUL -> ops.fnDynMul;
            case DIV -> ops.fnDynDiv;
            case FLOOR_DIV -> ops.fnDynFloorDiv;
            case MOD -> ops.fnDynMod;
            case BIT_AND -> ops.fnDynBitAnd;
            case BIT_OR -> ops.fnDynBitOr;
            case BIT_XOR -> ops.fnDynBitXor;
            case SHL -> ops.fnDynShl;
            case SHR -> ops.fnDynShr;
            case USHR -> ops.fnDynUshr;
            default -> throw new IllegalStateException("Not arithmetic: " + op);
        };
    }

    private void emitComparison(HirExpr.Binary b, PrimitiveKind lk, PrimitiveKind rk) {
        WasmCodeBuilder c = ctx.code;
        if ((lk == PrimitiveKind.BOOL && rk == PrimitiveKind.BOOL)
                || (lk == PrimitiveKind.CHAR && rk == PrimitiveKind.CHAR)) {
            emitAs(b.left(), lk);
            emitAs(b.right(), rk);
            c.op(i32CmpOp(b.op()));
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }
        if (lk.isNumeric() && rk.isNumeric()) {
            PrimitiveKind common = PrimitiveKind.comparisonKind(lk, rk);
            if (common.numericRank() <= 2) {
                emitAs(b.left(), PrimitiveKind.INT);
                emitAs(b.right(), PrimitiveKind.INT);
                c.op(i32CmpOp(b.op()));
            } else if (common == PrimitiveKind.LONG) {
                emitAs(b.left(), PrimitiveKind.LONG);
                emitAs(b.right(), PrimitiveKind.LONG);
                c.op(i64CmpOp(b.op()));
            } else if (common == PrimitiveKind.FLOAT) {
                emitAs(b.left(), PrimitiveKind.FLOAT);
                emitAs(b.right(), PrimitiveKind.FLOAT);
                c.op(f32CmpOp(b.op()));
            } else {
                emitAs(b.left(), PrimitiveKind.DOUBLE);
                emitAs(b.right(), PrimitiveKind.DOUBLE);
                c.op(f64CmpOp(b.op()));
            }
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }
        // Fast path: == null / <> null uses single Wasm `ref.is_null` instruction instead of
        // calling $equals
        if (b.op() == HirExpr.BinaryOp.EQ || b.op() == HirExpr.BinaryOp.NEQ) {
            boolean leftNull = b.left() instanceof HirExpr.Const lc && lc.value() == null;
            boolean rightNull = b.right() instanceof HirExpr.Const rc && rc.value() == null;
            if (leftNull || rightNull) {
                HirExpr other = leftNull ? b.right() : b.left();
                PrimitiveKind ok = leftNull ? rk : lk;
                if (ok.isPrimitive()) {
                    emitVoid(other);
                    c.i32Const(b.op() == HirExpr.BinaryOp.EQ ? 0 : 1);
                } else {
                    emitBoxed(other);
                    c.refIsNull();
                    if (b.op() == HirExpr.BinaryOp.NEQ) {
                        c.op(WasmInstr.SimpleOp.I32_EQZ);
                    }
                }
                ctx.stackKind = PrimitiveKind.BOOL;
                return;
            }
        }

        // Fast path: Babble enum / enum? equality uses single Wasm `ref.eq` instruction
        // (BIP064-D5), matching JVM ControlAndOpEmitter.isRefEnumComparison.
        if (HirLoweringRules.isRefEnumComparison(b)) {
            emitBoxed(b.left());
            emitBoxed(b.right());
            c.refEq();
            if (b.op() == HirExpr.BinaryOp.NEQ) {
                c.op(WasmInstr.SimpleOp.I32_EQZ);
            }
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }

        // Fast path: static non-null string == / != / < / <= / > / >= string (BIP073-D4)
        if (b.left().meta().stringType()
                && b.left().meta().nonNull()
                && b.right().meta().stringType()
                && b.right().meta().nonNull()) {
            emitBoxed(b.left());
            c.refCast(ts.stringType);
            emitBoxed(b.right());
            c.refCast(ts.stringType);
            if (b.op() == HirExpr.BinaryOp.EQ) {
                c.call(rt.fnStrEq);
            } else if (b.op() == HirExpr.BinaryOp.NEQ) {
                c.call(rt.fnStrEq).op(WasmInstr.SimpleOp.I32_EQZ);
            } else {
                c.call(rt.fnStrCmp).i32Const(0).op(i32CmpOp(b.op()));
            }
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }

        // Boxed scalar comparison (IEEE-754 on numbers, structural for non-numbers)
        emitBoxed(b.left());
        emitBoxed(b.right());
        if (b.op() == HirExpr.BinaryOp.EQ) {
            c.call(rt.fnIeeeEq);
        } else if (b.op() == HirExpr.BinaryOp.NEQ) {
            c.call(rt.fnIeeeEq).op(WasmInstr.SimpleOp.I32_EQZ);
        } else {
            int relCode =
                    switch (b.op()) {
                        case LT -> 0;
                        case LTE -> 1;
                        case GT -> 2;
                        case GTE -> 3;
                        default -> throw new IllegalStateException();
                    };
            c.i32Const(relCode);
            rt.emitStringLit(c, b.leftText() != null ? b.leftText() : "");
            rt.emitStringLit(c, b.rightText() != null ? b.rightText() : "");
            c.i32Const(b.meta().line()).call(rt.fnIeeeRel);
        }
        ctx.stackKind = PrimitiveKind.BOOL;
    }

    private static WasmInstr.SimpleOp i32CmpOp(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> WasmInstr.SimpleOp.I32_LT_S;
            case LTE -> WasmInstr.SimpleOp.I32_LE_S;
            case EQ -> WasmInstr.SimpleOp.I32_EQ;
            case NEQ -> WasmInstr.SimpleOp.I32_NE;
            case GTE -> WasmInstr.SimpleOp.I32_GE_S;
            case GT -> WasmInstr.SimpleOp.I32_GT_S;
            default -> throw new IllegalStateException();
        };
    }

    private static WasmInstr.SimpleOp i64CmpOp(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> WasmInstr.SimpleOp.I64_LT_S;
            case LTE -> WasmInstr.SimpleOp.I64_LE_S;
            case EQ -> WasmInstr.SimpleOp.I64_EQ;
            case NEQ -> WasmInstr.SimpleOp.I64_NE;
            case GTE -> WasmInstr.SimpleOp.I64_GE_S;
            case GT -> WasmInstr.SimpleOp.I64_GT_S;
            default -> throw new IllegalStateException();
        };
    }

    private static WasmInstr.SimpleOp f32CmpOp(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> WasmInstr.SimpleOp.F32_LT;
            case LTE -> WasmInstr.SimpleOp.F32_LE;
            case EQ -> WasmInstr.SimpleOp.F32_EQ;
            case NEQ -> WasmInstr.SimpleOp.F32_NE;
            case GTE -> WasmInstr.SimpleOp.F32_GE;
            case GT -> WasmInstr.SimpleOp.F32_GT;
            default -> throw new IllegalStateException();
        };
    }

    private static WasmInstr.SimpleOp f64CmpOp(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> WasmInstr.SimpleOp.F64_LT;
            case LTE -> WasmInstr.SimpleOp.F64_LE;
            case EQ -> WasmInstr.SimpleOp.F64_EQ;
            case NEQ -> WasmInstr.SimpleOp.F64_NE;
            case GTE -> WasmInstr.SimpleOp.F64_GE;
            case GT -> WasmInstr.SimpleOp.F64_GT;
            default -> throw new IllegalStateException();
        };
    }

    private void emitLogic(HirExpr.Logic l) {
        WasmCodeBuilder c = ctx.code;
        emitTruthValue(l.left());
        c.if_(WasmValType.I32);
        ctx.pushBlock("logic");
        if (l.op() == HirExpr.LogicOp.AND) {
            emitTruthValue(l.right());
        } else {
            c.i32Const(1);
        }
        c.else_();
        if (l.op() == HirExpr.LogicOp.AND) {
            c.i32Const(0);
        } else {
            emitTruthValue(l.right());
        }
        ctx.popBlock();
        c.end();
        ctx.stackKind = PrimitiveKind.BOOL;
    }

    public void emitTruthValue(HirExpr expr) {
        emitAndWiden(expr);
        emitTruthFromKind(ctx.stackKind);
        ctx.stackKind = PrimitiveKind.BOOL;
    }

    private void emitTruthFromKind(PrimitiveKind kind) {
        WasmCodeBuilder c = ctx.code;
        switch (kind) {
            case BOOL -> {
                /* already 0/1 i32 */
            }
            case BYTE, SHORT, INT -> c.i32Const(0).op(WasmInstr.SimpleOp.I32_NE);
            case CHAR -> c.op(WasmInstr.SimpleOp.DROP).i32Const(1);
            case LONG -> c.i64Const(0L).op(WasmInstr.SimpleOp.I64_NE);
            case FLOAT16 -> c.call(rt.fnF16ToF32).f32Const(0.0f).op(WasmInstr.SimpleOp.F32_NE);
            case BFLOAT16 -> c.call(rt.fnBf16ToF32).f32Const(0.0f).op(WasmInstr.SimpleOp.F32_NE);
            case FLOAT -> c.f32Const(0.0f).op(WasmInstr.SimpleOp.F32_NE);
            case DOUBLE -> c.f64Const(0.0).op(WasmInstr.SimpleOp.F64_NE);
            case NONE -> c.call(rt.fnTruth);
        }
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
                c.localGet(src).refTest(ts.listType).if_(ts.anyRef()).localGet(src).else_();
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
