package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirCaptureFreeAnalysis;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirConstructor;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;

/**
 * Emits frame-local variables, captured closure cells, hidden instance-capture fields, lexical
 * namespace lookups, and block/namespace scopes on behalf of {@link HirEmitter}.
 */
final class FrameVarEmitter {
    private final HirEmitter emitter;

    /** Top-level {@code def C = class or record}, name to class id: see {@link #loadName}. */
    private Map<String, Integer> selfClassBindings;

    /**
     * Unshadowed top-level capture-free compiled {@code class}/{@code record} bindings eligible for
     * {@code $babble$class$static} lookup ({@code BIP064-D5}).
     */
    private Map<String, Integer> topLevelCaptureFreeClasses;

    FrameVarEmitter(HirEmitter emitter) {
        this.emitter = emitter;
    }

    void loadCapturedCells(String ownerType) {
        MethodEmitContext ctx = emitter.ctx;
        if (ctx.capturedVariables.isEmpty()) {
            return;
        }
        JvmCodeWriter mv = ctx.mv;
        ctx.capturedLocal = ctx.newLocal();
        if (ctx.methodClass != null) {
            ctx.methodClass.emitLoadBabbleClass(mv, 0);
        } else {
            mv.aload(ctx.selfLocal);
        }
        mv.invokevirtual(ownerType, "captured", "()[Ljava/lang/Object;");
        mv.astore(ctx.capturedLocal);
    }

    List<HirVar> declareVariables(List<HirVar> variables) {
        MethodEmitContext ctx = emitter.ctx;
        JvmCodeWriter mv = ctx.mv;
        for (HirVar variable : variables) {
            if (ctx.slots.containsKey(variable.id())
                    || (variable.kind() == VariableKind.THIS
                            && ctx.thizLocal < 0
                            && ctx.constructorClass == null)) {
                continue;
            }
            PrimitiveKind vk = variable.primitiveKind();
            Integer pre =
                    ctx.preallocatedSlots != null ? ctx.preallocatedSlots.get(variable.id()) : null;
            int slot = pre != null ? pre : ctx.newLocal(variable.cell() ? PrimitiveKind.NONE : vk);
            ctx.slots.put(variable.id(), slot);
            if (!variable.cell()
                    && vk.isPrimitive()
                    && variable.mayBeUndefined()
                    && !variable.definitelyDefined()) {
                int defSlot = ctx.newLocal(PrimitiveKind.BOOL);
                ctx.definedSlots.put(variable.id(), defSlot);
                mv.iconst_0();
                mv.istore(defSlot);
            }
            if (variable.kind() == VariableKind.DEFINITION
                    || (variable.kind() == VariableKind.PARAMETER && variable.cell())) {
                if (variable.cell()) {
                    String cc = cellClass(vk);
                    mv.invokestatic(cc, "undefined", "()L" + cc + ";");
                    mv.astore(slot);
                    emitter.localVars.onVarDefined(variable, slot, ctx);
                    publishHidden(variable);
                } else if (pre != null) {
                    // Non-cell colorable locals are definitely initialized before any read; omit
                    // redundant prologue zero/UNDEFINED stores (matches MirEmitter).
                } else if (vk.isPrimitive()) {
                    emitDefaultValueOn(mv, vk);
                    storeKindOn(mv, vk, slot);
                } else {
                    mv.getstatic(RUNTIME + "Undefined", "UNDEFINED", "L" + RUNTIME + "Undefined;");
                    mv.astore(slot);
                }
            }
        }
        return variables;
    }

    void publishHidden(HirVar variable) {
        MethodEmitContext ctx = emitter.ctx;
        if (ctx.constructorClass != null
                && ctx.typedThisLocal >= 0
                && variable.isCaptured()
                && ctx.constructorClass.hasHiddenField(variable)) {
            PrimitiveKind vk = variable.cell() ? PrimitiveKind.NONE : variable.primitiveKind();
            ctx.mv.aload(ctx.typedThisLocal);
            loadKindOn(ctx.mv, vk, ctx.slots.get(variable.id()));
            ctx.mv.putfield(
                    ctx.constructorClass.name, variable.hiddenFieldName(), jvmDescriptor(vk));
        }
    }

    void initVariable(HirVar variable, PrimitiveKind vk) {
        MethodEmitContext ctx = emitter.ctx;
        JvmCodeWriter mv = ctx.mv;
        ctx.checkedNonNullVars.remove(variable.id());
        if (variable.cell()) {
            String cc = cellClass(vk);
            mv.invokestatic(cc, "of", "(" + jvmDescriptor(vk) + ")L" + cc + ";");
            int slot = ctx.slots.get(variable.id());
            mv.astore(slot);
            emitter.localVars.onVarDefined(variable, slot, ctx);
            publishHidden(variable);
            return;
        }
        int slot = ctx.slots.get(variable.id());
        recordImmutableVarRefType(ctx, variable, vk);
        storeKindOn(mv, vk, slot);
        emitter.localVars.onVarDefined(variable, slot, ctx);
        Integer defSlot = ctx.definedSlots.get(variable.id());
        if (defSlot != null) {
            mv.iconst_1();
            mv.istore(defSlot);
        }
        if (variable.capturedByValue()) {
            publishHidden(variable);
        }
    }

    private void loadCell(HirVar variable) {
        MethodEmitContext ctx = emitter.ctx;
        JvmCodeWriter mv = ctx.mv;
        String cc = cellClass(variable.primitiveKind());
        if (variable.ownerMethodId() == ctx.methodOwnerId) {
            mv.aload(ctx.slots.get(variable.id()));
        } else if (ctx.methodClass != null
                && variable.ownerMethodId() == ctx.methodClass.cls.id()) {
            mv.aload(0);
            mv.getfield(ctx.methodClass.name, variable.hiddenFieldName(), "Ljava/lang/Object;");
            mv.checkcast(cc);
        } else {
            int idx = ctx.capturedVariables.indexOf(variable);
            mv.aload(ctx.capturedLocal);
            ConstantPool.pushInt(mv, idx);
            mv.aaload();
            mv.checkcast(cc);
        }
    }

    void loadVariable(HirVar variable, int lineNumber) {
        MethodEmitContext ctx = emitter.ctx;
        JvmCodeWriter mv = ctx.mv;
        PrimitiveKind vk = variable.primitiveKind();
        if (variable.cell()) {
            String cc = cellClass(vk);
            String desc = jvmDescriptor(vk);
            loadCell(variable);
            if (variable.mayBeUndefined() && !variable.definitelyDefined()) {
                ctx.line(lineNumber);
                mv.ldc(variable.name());
                mv.invokevirtual(cc, "read", "(Ljava/lang/String;)" + desc);
            } else {
                mv.getfield(cc, "value", desc);
            }
            ctx.stackKind = vk;
            return;
        }
        if (variable.capturedByValue() && variable.ownerMethodId() != ctx.methodOwnerId) {
            if (ctx.methodClass != null && variable.ownerMethodId() == ctx.methodClass.cls.id()) {
                mv.aload(0);
                mv.getfield(ctx.methodClass.name, variable.hiddenFieldName(), jvmDescriptor(vk));
                ctx.stackKind = vk;
                return;
            }
            int idx = ctx.capturedVariables.indexOf(variable);
            mv.aload(ctx.capturedLocal);
            ConstantPool.pushInt(mv, idx);
            mv.aaload();
            if (variable.flagSet() != null) {
                JvmFlagSetEmitter.emitUnboxOnStack(mv, variable.flagSet());
                ctx.stackFlagSet = variable.flagSet();
            } else if (vk.isPrimitive()) {
                unboxOn(mv, vk);
            }
            ctx.stackKind = vk;
            return;
        }
        if (vk.isPrimitive()) {
            Integer defSlot = ctx.definedSlots.get(variable.id());
            if (defSlot != null) {
                mv.iload(defSlot);
                mv.ldc(variable.name());
                ctx.line(lineNumber);
                mv.invokestatic(FRAMES, "checkDefined", "(ZLjava/lang/String;)V");
            }
            loadKindOn(mv, vk, ctx.slots.get(variable.id()));
            ctx.stackKind = vk;
            return;
        }
        mv.aload(ctx.slots.get(variable.id()));
        if (variable.mayBeUndefined() && !variable.definitelyDefined()) {
            ctx.line(lineNumber);
            mv.ldc(variable.name());
            mv.invokestatic(
                    FRAMES, "defined", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
        } else if (ctx.stackRefInternalName == null) {
            String known = ctx.immutableVarRefNames.get(variable.id());
            if (known != null && !known.isEmpty()) {
                ctx.stackRefInternalName = known;
            }
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    void storeVariable(
            HirVar variable,
            boolean definition,
            PrimitiveKind vk,
            int lineNumber,
            boolean valueNeeded) {
        MethodEmitContext ctx = emitter.ctx;
        JvmCodeWriter mv = ctx.mv;
        ctx.checkedNonNullVars.remove(variable.id());
        if (variable.cell()) {
            String cc = cellClass(vk);
            String desc = jvmDescriptor(vk);
            int tmp = ctx.acquireTemp(vk);
            storeKindOn(mv, vk, tmp);
            loadCell(variable);
            loadKindOn(mv, vk, tmp);
            ctx.releaseTemp(tmp, vk);
            if (definition) {
                mv.invokevirtual(cc, "define", "(" + desc + ")" + desc);
            } else {
                mv.ldc(variable.name());
                ctx.line(lineNumber);
                mv.invokevirtual(cc, "assign", "(" + desc + "Ljava/lang/String;)" + desc);
            }
            if (!valueNeeded) {
                popOn(mv, vk);
                ctx.stackKind = PrimitiveKind.NONE;
            } else {
                ctx.stackKind = vk;
            }
            return;
        }
        int slot = ctx.slots.get(variable.id());
        if (vk.isPrimitive()) {
            Integer defSlot = ctx.definedSlots.get(variable.id());
            if (defSlot != null) {
                if (definition) {
                    mv.iconst_1();
                    mv.istore(defSlot);
                } else {
                    mv.iload(defSlot);
                    mv.ldc(variable.name());
                    ctx.line(lineNumber);
                    mv.invokestatic(FRAMES, "checkDefined", "(ZLjava/lang/String;)V");
                }
            }
            if (definition) {
                ctx.line(lineNumber);
            }
            if (valueNeeded) {
                dupOn(mv, vk);
            }
            storeKindOn(mv, vk, slot);
            emitter.localVars.onVarDefined(variable, slot, ctx);
            if (definition && variable.capturedByValue()) {
                publishHidden(variable);
            }
            ctx.stackKind = valueNeeded ? vk : PrimitiveKind.NONE;
            return;
        }
        if (!definition && variable.mayBeUndefined() && !variable.definitelyDefined()) {
            mv.aload(slot);
            mv.ldc(variable.name());
            ctx.line(lineNumber);
            mv.invokestatic(FRAMES, "checkAssignable", "(Ljava/lang/Object;Ljava/lang/String;)V");
        }
        if (definition) {
            ctx.line(lineNumber);
            String declaredRef = variable.refInternalName();
            if (declaredRef != null
                    && !declaredRef.equals(ctx.stackRefInternalName)
                    && !MethodEmitContext.NULL_REF.equals(ctx.stackRefInternalName)) {
                mv.checkcast(declaredRef);
                ctx.stackRefInternalName = declaredRef;
            }
            recordImmutableVarRefType(ctx, variable, vk);
        }
        String incomingRef = valueNeeded ? ctx.stackRefInternalName : null;
        if (valueNeeded) {
            mv.dup();
        }
        mv.astore(slot);
        emitter.localVars.onVarDefined(variable, slot, ctx);
        if (definition && variable.capturedByValue()) {
            publishHidden(variable);
        }
        if (valueNeeded) {
            ctx.stackRefInternalName = incomingRef;
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private static void recordImmutableVarRefType(
            MethodEmitContext ctx, HirVar variable, PrimitiveKind vk) {
        if (vk.isPrimitive()
                || variable.mutable()
                || variable.cell()
                || variable.isCaptured()
                || (variable.mayBeUndefined() && !variable.definitelyDefined())
                || ctx.preallocatedSlots == null
                || !ctx.preallocatedSlots.containsKey(variable.id())) {
            return;
        }
        String ref = ctx.stackRefInternalName;
        if (ref == null || MethodEmitContext.NULL_REF.equals(ref)) {
            ctx.immutableVarRefNames.put(variable.id(), "");
            return;
        }
        String prev = ctx.immutableVarRefNames.get(variable.id());
        if (prev == null) {
            ctx.immutableVarRefNames.put(variable.id(), ref);
        } else if (!prev.equals(ref)) {
            ctx.immutableVarRefNames.put(variable.id(), "");
        }
    }

    Map<String, Integer> selfClassBindings() {
        if (selfClassBindings == null) {
            selfClassBindings = new HashMap<>();
            for (HirExpr stmt : emitter.module.topLevelStatements()) {
                if (stmt instanceof HirExpr.Def d
                        && d.var() == null
                        && d.target().kind()
                                == org.babblelang.analysis.model.LoweringTargets.DefKind.LEXICAL) {
                    HirExpr value = d.value();
                    while (value instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
                        value = b.statements().get(0);
                    }
                    if (value instanceof HirExpr.ClassExpr ce) {
                        selfClassBindings.put(d.name(), ce.classId());
                    }
                }
            }
        }
        return selfClassBindings;
    }

    Map<String, Integer> topLevelCaptureFreeClasses() {
        if (topLevelCaptureFreeClasses == null) {
            topLevelCaptureFreeClasses = computeTopLevelCaptureFreeClasses(emitter.module);
        }
        return topLevelCaptureFreeClasses;
    }

    private static Map<String, Integer> computeTopLevelCaptureFreeClasses(HirModule module) {
        Set<String> immutableTop = new HashSet<>();
        String[] topNames = module.topLevelDeclaredNames();
        boolean[] topFinals = module.topLevelDeclaredFinals();
        for (int i = 0; i < topNames.length && i < topFinals.length; i++) {
            if (topFinals[i]) {
                immutableTop.add(topNames[i]);
            }
        }
        if (immutableTop.isEmpty()) {
            return Map.of();
        }
        Set<String> shadowedOrReassigned = collectChildOrAssignedNamespaceNames(module);
        Map<String, Integer> candidates = new HashMap<>();
        Set<String> seenTopDefs = new HashSet<>();
        collectTopLevelClassDefs(
                module.topLevelStatements(),
                module,
                immutableTop,
                shadowedOrReassigned,
                seenTopDefs,
                candidates);
        return candidates.isEmpty() ? Map.of() : Map.copyOf(candidates);
    }

    private static void collectTopLevelClassDefs(
            List<HirExpr> stmts,
            HirModule module,
            Set<String> immutableTop,
            Set<String> shadowedOrReassigned,
            Set<String> seenTopDefs,
            Map<String, Integer> candidates) {
        for (HirExpr stmt : stmts) {
            if (stmt instanceof HirExpr.Block b && !b.opensNamespaceScope()) {
                collectTopLevelClassDefs(
                        b.statements(),
                        module,
                        immutableTop,
                        shadowedOrReassigned,
                        seenTopDefs,
                        candidates);
                continue;
            }
            if (stmt instanceof HirExpr.Def d
                    && d.var() == null
                    && d.target().kind() == LoweringTargets.DefKind.LEXICAL) {
                if (!seenTopDefs.add(d.name())) {
                    candidates.remove(d.name());
                    continue;
                }
                if (!immutableTop.contains(d.name()) || shadowedOrReassigned.contains(d.name())) {
                    continue;
                }
                HirExpr value = HirRewriter.unwrapTransparent(d.value());
                if (value instanceof HirExpr.ClassExpr ce) {
                    HirClass cls = module.clazz(ce.classId());
                    if (cls != null && cls.capturedVars().isEmpty()) {
                        candidates.put(d.name(), ce.classId());
                    }
                }
            }
        }
    }

    private static Set<String> collectChildOrAssignedNamespaceNames(HirModule module) {
        Set<String> blocked = new HashSet<>();
        for (HirExpr s : module.topLevelStatements()) {
            scanBlockedNamespaceNames(s, true, blocked);
        }
        for (HirFunction fn : module.functions().values()) {
            if (fn.namespaceScope()) {
                for (String n : fn.declaredNames()) {
                    blocked.add(n);
                }
            }
            for (HirParam p : fn.params()) {
                if (p.var() == null && p.name() != null) {
                    blocked.add(p.name());
                }
                scanBlockedNamespaceNames(p.defaultValue(), false, blocked);
            }
            for (HirExpr s : fn.body()) {
                scanBlockedNamespaceNames(s, false, blocked);
            }
        }
        for (HirClass cls : module.classes().values()) {
            for (HirParam p : cls.params()) {
                if (p.var() == null && p.name() != null) {
                    blocked.add(p.name());
                }
                scanBlockedNamespaceNames(p.defaultValue(), false, blocked);
            }
            for (HirExpr s : cls.body()) {
                scanBlockedNamespaceNames(s, false, blocked);
            }
            for (HirConstructor ctor : cls.constructors()) {
                for (HirParam p : ctor.params()) {
                    if (p.var() == null && p.name() != null) {
                        blocked.add(p.name());
                    }
                    scanBlockedNamespaceNames(p.defaultValue(), false, blocked);
                }
                for (HirExpr s : ctor.preDelegateBody()) {
                    scanBlockedNamespaceNames(s, false, blocked);
                }
                for (org.babblelang.ir.hir.HirCallArg a : ctor.delegateArgs()) {
                    scanBlockedNamespaceNames(a.value(), false, blocked);
                }
                for (HirExpr s : ctor.body()) {
                    scanBlockedNamespaceNames(s, false, blocked);
                }
            }
            if (cls.staticBlock() != null) {
                for (HirExpr s : cls.staticBlock().body()) {
                    scanBlockedNamespaceNames(s, false, blocked);
                }
            }
        }
        for (HirInterface iface : module.interfaces().values()) {
            for (HirExpr s : iface.body()) {
                scanBlockedNamespaceNames(s, false, blocked);
            }
            if (iface.staticBlock() != null) {
                for (HirExpr s : iface.staticBlock().body()) {
                    scanBlockedNamespaceNames(s, false, blocked);
                }
            }
        }
        return blocked;
    }

    private static void scanBlockedNamespaceNames(HirExpr expr, boolean topLevel, Set<String> out) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.NameAssign a -> out.add(a.name());
            case HirExpr.Def d -> {
                if (!topLevel
                        && d.var() == null
                        && d.target().kind() == LoweringTargets.DefKind.LEXICAL) {
                    out.add(d.name());
                }
                scanBlockedNamespaceNames(d.value(), false, out);
                return;
            }
            case HirExpr.Block b -> {
                if (b.opensNamespaceScope()) {
                    for (String n : b.declaredNames()) {
                        out.add(n);
                    }
                }
                boolean childTop = topLevel && !b.opensNamespaceScope();
                for (HirExpr s : b.statements()) {
                    scanBlockedNamespaceNames(s, childTop, out);
                }
                return;
            }
            case HirExpr.Try t -> {
                if (t.tryOpensNamespaceScope()) {
                    for (String n : t.tryDeclaredNames()) {
                        out.add(n);
                    }
                }
                for (HirExpr.HirCatch cc : t.catches()) {
                    if (cc.opensNamespaceScope()) {
                        for (String n : cc.declaredNames()) {
                            out.add(n);
                        }
                    }
                }
                if (t.finallyOpensNamespaceScope()) {
                    for (String n : t.finallyDeclaredNames()) {
                        out.add(n);
                    }
                }
            }
            default -> {}
        }
        expr.forEachChild(child -> scanBlockedNamespaceNames(child, false, out));
    }

    /**
     * A name read. Inside a method of class {@code C}, a read of the top-level {@code def C} that
     * binds it, final and definitely defined, is the receiver's class: classes cannot be extended,
     * so {@code this.$babble$class} is that very class value, without a lookup. A read that could
     * run before the binding (from a static block) is not definitely defined, and keeps the lookup
     * and its error.
     */
    void loadName(String name, boolean finalAndDefined, int lineNumber) {
        MethodEmitContext ctx = emitter.ctx;
        ClassGen selfGen =
                ctx.methodClass != null
                        ? ctx.methodClass
                        : (ctx.constructorClass != null
                                        && (ctx.constructorClass.singletonBabbleClass
                                                || ctx.selfLocal >= 0)
                                ? ctx.constructorClass
                                : null);
        if (finalAndDefined
                && selfGen != null
                && Integer.valueOf(selfGen.cls.id()).equals(selfClassBindings().get(name))) {
            if (ctx.methodClass != null || selfGen.singletonBabbleClass) {
                selfGen.emitLoadBabbleClass(ctx.mv, ctx.thizLocal);
            } else {
                ctx.mv.aload(ctx.selfLocal);
            }
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        loadVarOrName(null, name, lineNumber);
    }

    void loadVarOrName(HirVar var, String name, int lineNumber) {
        if (var != null) {
            loadVariable(var, lineNumber);
            return;
        }
        MethodEmitContext ctx = emitter.ctx;
        if ("this".equals(name)) {
            if (ctx.methodClass != null || ctx.methodInterface != null) {
                ctx.line(lineNumber);
                ctx.mv.aload(0);
                ctx.stackKind = PrimitiveKind.NONE;
                return;
            }
            if (ctx.constructorClass != null && ctx.thizLocal >= 0) {
                ctx.line(lineNumber);
                ctx.mv.aload(ctx.thizLocal);
                ctx.stackKind = PrimitiveKind.NONE;
                return;
            }
        }
        JvmCodeWriter mv = ctx.mv;
        ctx.line(lineNumber);
        emitter.loadCurrentNamespace();
        if (ctx.cacheNameReads) {
            mv.invokedynamic(
                    "name", "(L" + NAMESPACE + ";)Ljava/lang/Object;", NAME_BOOTSTRAP, name);
        } else {
            mv.ldc(name);
            mv.invokevirtual(NAMESPACE, "lookup", "(Ljava/lang/String;)Ljava/lang/Object;");
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    void capturedCells(List<HirVar> captured) {
        JvmCodeWriter mv = emitter.ctx.mv;
        if (captured.isEmpty()) {
            mv.getstatic(ARGUMENTS, "NONE", "[Ljava/lang/Object;");
            return;
        }
        ConstantPool.pushInt(mv, captured.size());
        mv.anewarray(OBJECT);
        for (int i = 0; i < captured.size(); i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            HirVar variable = captured.get(i);
            if (variable.cell()) {
                loadCell(variable);
            } else {
                loadCapturedValueBoxed(variable);
            }
            mv.aastore();
        }
    }

    private void loadCapturedValueBoxed(HirVar variable) {
        MethodEmitContext ctx = emitter.ctx;
        JvmCodeWriter mv = ctx.mv;
        PrimitiveKind vk = variable.primitiveKind();
        if (variable.ownerMethodId() == ctx.methodOwnerId) {
            loadKindOn(mv, vk, ctx.slots.get(variable.id()));
            if (variable.flagSet() != null) {
                JvmFlagSetEmitter.emitBoxOnStack(emitter, variable.flagSet());
            } else if (vk.isPrimitive()) {
                boxOn(mv, vk);
            }
        } else if (ctx.methodClass != null
                && variable.ownerMethodId() == ctx.methodClass.cls.id()) {
            mv.aload(0);
            mv.getfield(ctx.methodClass.name, variable.hiddenFieldName(), jvmDescriptor(vk));
            if (variable.flagSet() != null) {
                JvmFlagSetEmitter.emitBoxOnStack(emitter, variable.flagSet());
            } else if (vk.isPrimitive()) {
                boxOn(mv, vk);
            }
        } else {
            int idx = ctx.capturedVariables.indexOf(variable);
            mv.aload(ctx.capturedLocal);
            ConstantPool.pushInt(mv, idx);
            mv.aaload();
        }
    }

    void inFrameScope(Runnable body) {
        MethodEmitContext ctx = emitter.ctx;
        int savedNextLocal = ctx.nextLocal;
        Map<Integer, Integer> savedSlots = new HashMap<>(ctx.slots);
        Map<Integer, Integer> savedDefinedSlots = new HashMap<>(ctx.definedSlots);
        body.run();
        ctx.restoreNextLocal(savedNextLocal);
        ctx.slots = savedSlots;
        ctx.definedSlots = savedDefinedSlots;
    }

    boolean needsFrameNamespace(HirFunction fn, boolean onlyHot) {
        MethodEmitContext ctx = emitter.ctx;
        Integer selfClassId = ctx.methodClass != null ? ctx.methodClass.cls.id() : null;
        Map<String, Integer> selfBindings = selfClassId != null ? selfClassBindings() : null;
        Map<String, Integer> staticRecords = topLevelCaptureFreeClasses();
        boolean[] needed = {false};
        for (HirParam p : fn.params()) {
            if (p.var() == null) {
                return true;
            }
            if (p.defaultValue() != null) {
                scanNeedsNamespace(
                        p.defaultValue(),
                        selfClassId,
                        selfBindings,
                        staticRecords,
                        onlyHot,
                        needed);
                if (needed[0]) {
                    return true;
                }
            }
        }
        for (HirExpr stmt : fn.body()) {
            scanNeedsNamespace(stmt, selfClassId, selfBindings, staticRecords, onlyHot, needed);
            if (needed[0]) {
                return true;
            }
        }
        return false;
    }

    boolean constructorNeedsNamespace(
            int classId,
            List<HirParam> params,
            List<HirExpr> body1,
            List<org.babblelang.ir.hir.HirCallArg> delegateArgs,
            List<HirExpr> body2) {
        Integer selfClassId = classId;
        Map<String, Integer> selfBindings = selfClassBindings();
        Map<String, Integer> staticRecords = topLevelCaptureFreeClasses();
        boolean[] needed = {false};
        for (HirParam p : params) {
            if (p.var() == null && p.memberIndex() < 0) {
                return true;
            }
            if (p.defaultValue() != null) {
                scanNeedsNamespace(
                        p.defaultValue(), selfClassId, selfBindings, staticRecords, false, needed);
                if (needed[0]) {
                    return true;
                }
            }
        }
        if (body1 != null) {
            for (HirExpr stmt : body1) {
                scanNeedsNamespace(stmt, selfClassId, selfBindings, staticRecords, false, needed);
                if (needed[0]) {
                    return true;
                }
            }
        }
        if (delegateArgs != null) {
            for (org.babblelang.ir.hir.HirCallArg a : delegateArgs) {
                scanNeedsNamespace(
                        a.value(), selfClassId, selfBindings, staticRecords, false, needed);
                if (needed[0]) {
                    return true;
                }
            }
        }
        if (body2 != null) {
            for (HirExpr stmt : body2) {
                scanNeedsNamespace(stmt, selfClassId, selfBindings, staticRecords, false, needed);
                if (needed[0]) {
                    return true;
                }
            }
        }
        return false;
    }

    private void scanNeedsNamespace(
            HirExpr expr,
            Integer selfClassId,
            Map<String, Integer> selfBindings,
            Map<String, Integer> staticRecords,
            boolean onlyHot,
            boolean[] needed) {
        if (expr == null || needed[0]) {
            return;
        }
        if (onlyHot && expr instanceof HirExpr.Throw) {
            return;
        }
        switch (expr) {
            case HirExpr.NameRead nr -> {
                if (!(nr.finalBinding()
                        && nr.definitelyDefined()
                        && selfClassId != null
                        && selfClassId.equals(selfBindings.get(nr.name())))) {
                    needed[0] = true;
                    return;
                }
            }
            case HirExpr.NameAssign ignored -> {
                needed[0] = true;
                return;
            }
            case HirExpr.Def d -> {
                if (d.var() == null
                        && d.target().kind() != LoweringTargets.DefKind.STATIC
                        && (selfClassId == null
                                || d.target().kind() != LoweringTargets.DefKind.MEMBER)) {
                    needed[0] = true;
                    return;
                }
            }
            case HirExpr.Call call when call.target() instanceof HirCallTarget.DirectBabble dc -> {
                boolean pureStaticCallee =
                        HirCaptureFreeAnalysis.isPureDefinedStaticCallee(call.receiver())
                                && (dc.externalTarget() != null
                                        ? dc.externalTarget().captureFreeStatic()
                                        : emitter.captureFreeFunctions.contains(
                                                dc.targetFunctionId()));
                if (!pureStaticCallee) {
                    scanNeedsNamespace(
                            call.receiver(),
                            selfClassId,
                            selfBindings,
                            staticRecords,
                            onlyHot,
                            needed);
                }
                for (HirExpr arg : call.argExprs()) {
                    scanNeedsNamespace(
                            arg, selfClassId, selfBindings, staticRecords, onlyHot, needed);
                }
                return;
            }
            case HirExpr.Call call
                    when call.target() instanceof HirCallTarget.DirectStaticMethod sc -> {
                boolean pureStaticCallee =
                        HirCaptureFreeAnalysis.isPureDefinedStaticCallee(call.receiver())
                                && (sc.externalTarget() != null
                                        ? sc.externalTarget().captureFreeStatic()
                                        : emitter.captureFreeFunctions.contains(
                                                sc.targetFunctionId()));
                if (!pureStaticCallee) {
                    scanNeedsNamespace(
                            call.receiver(),
                            selfClassId,
                            selfBindings,
                            staticRecords,
                            onlyHot,
                            needed);
                }
                for (HirExpr arg : call.argExprs()) {
                    scanNeedsNamespace(
                            arg, selfClassId, selfBindings, staticRecords, onlyHot, needed);
                }
                return;
            }
            case HirExpr.DirectNew rn -> {
                if (!HirCaptureFreeAnalysis.canElideSingletonClassRef(rn)
                        && !emitter.calls.canUseStaticRecordClass(rn, staticRecords)) {
                    scanNeedsNamespace(
                            rn.classRef(),
                            selfClassId,
                            selfBindings,
                            staticRecords,
                            onlyHot,
                            needed);
                }
                for (HirExpr arg : rn.args()) {
                    scanNeedsNamespace(
                            arg, selfClassId, selfBindings, staticRecords, onlyHot, needed);
                }
                return;
            }
            case HirExpr.If i -> {
                if (onlyHot) {
                    scanNeedsNamespace(
                            i.cond(), selfClassId, selfBindings, staticRecords, true, needed);
                    if (!terminatesInThrow(i.thenBranch())) {
                        scanNeedsNamespace(
                                i.thenBranch(),
                                selfClassId,
                                selfBindings,
                                staticRecords,
                                true,
                                needed);
                    }
                    if (i.elseBranch() != null && !terminatesInThrow(i.elseBranch())) {
                        scanNeedsNamespace(
                                i.elseBranch(),
                                selfClassId,
                                selfBindings,
                                staticRecords,
                                true,
                                needed);
                    }
                    return;
                }
            }
            case HirExpr.Match m -> {
                if (onlyHot) {
                    scanNeedsNamespace(
                            m.scrutinee(), selfClassId, selfBindings, staticRecords, true, needed);
                    for (HirExpr.MatchArm arm : m.arms()) {
                        var unused =
                                HirRewriter.rewritePattern(
                                        arm.pattern(),
                                        child -> {
                                            scanNeedsNamespace(
                                                    child,
                                                    selfClassId,
                                                    selfBindings,
                                                    staticRecords,
                                                    true,
                                                    needed);
                                            return child;
                                        });
                        if (unused == null && needed[0]) {
                            return;
                        }
                        scanNeedsNamespace(
                                arm.guard(),
                                selfClassId,
                                selfBindings,
                                staticRecords,
                                true,
                                needed);
                        if (!terminatesInThrow(arm.body())) {
                            scanNeedsNamespace(
                                    arm.body(),
                                    selfClassId,
                                    selfBindings,
                                    staticRecords,
                                    true,
                                    needed);
                        }
                    }
                    if (m.elseArm() != null && !terminatesInThrow(m.elseArm().body())) {
                        scanNeedsNamespace(
                                m.elseArm().body(),
                                selfClassId,
                                selfBindings,
                                staticRecords,
                                true,
                                needed);
                    }
                    return;
                }
            }
            case HirExpr.Parallel ignored -> {
                if (onlyHot) {
                    boolean[] parNeeds = {false};
                    expr.forEachChild(child -> {
                        scanNeedsNamespace(
                                child, selfClassId, selfBindings, staticRecords, false, parNeeds);
                    });
                    if (parNeeds[0]) {
                        needed[0] = true;
                    }
                    return;
                }
            }
            case HirExpr.Call call when call.target() instanceof HirCallTarget.JavaMethod jm -> {
                if (call.receiver() != null
                        && (!jm.target().isStatic() || !jm.pureStaticReceiver())) {
                    scanNeedsNamespace(
                            call.receiver(),
                            selfClassId,
                            selfBindings,
                            staticRecords,
                            onlyHot,
                            needed);
                }
                for (HirExpr arg : call.argExprs()) {
                    scanNeedsNamespace(
                            arg, selfClassId, selfBindings, staticRecords, onlyHot, needed);
                }
                return;
            }
            case HirExpr.Call call
                    when call.target() instanceof HirCallTarget.JavaConstructor jc -> {
                if (call.receiver() != null && !jc.pureStaticCallee()) {
                    scanNeedsNamespace(
                            call.receiver(),
                            selfClassId,
                            selfBindings,
                            staticRecords,
                            onlyHot,
                            needed);
                }
                for (HirExpr arg : call.argExprs()) {
                    scanNeedsNamespace(
                            arg, selfClassId, selfBindings, staticRecords, onlyHot, needed);
                }
                return;
            }
            case HirExpr.FieldGet jg when jg.target() instanceof HirFieldTarget.JavaField jf -> {
                if (jg.receiver() != null
                        && (!jf.target().isStatic() || !jf.pureStaticReceiver())) {
                    scanNeedsNamespace(
                            jg.receiver(),
                            selfClassId,
                            selfBindings,
                            staticRecords,
                            onlyHot,
                            needed);
                }
                return;
            }
            case HirExpr.FieldSet ja when ja.target() instanceof HirFieldTarget.JavaField jf -> {
                if (ja.receiver() != null
                        && (!jf.target().isStatic() || !jf.pureStaticReceiver())) {
                    scanNeedsNamespace(
                            ja.receiver(),
                            selfClassId,
                            selfBindings,
                            staticRecords,
                            onlyHot,
                            needed);
                }
                scanNeedsNamespace(
                        ja.value(), selfClassId, selfBindings, staticRecords, onlyHot, needed);
                return;
            }
            case HirExpr.ThisRef t -> {
                if (t.var() == null) {
                    needed[0] = true;
                    return;
                }
            }
            case HirExpr.RecurseRef r -> {
                if (r.var() == null) {
                    needed[0] = true;
                    return;
                }
            }
            case HirExpr.Call call when call.target() instanceof HirCallTarget.Super sc -> {
                if (sc.thisVar() == null
                        || (sc.superTypeRef() != null && sc.superTypeRef().rootVar() == null)) {
                    needed[0] = true;
                    return;
                }
            }
            case HirExpr.Block b -> {
                if (b.declaredVars().isEmpty() && b.opensNamespaceScope()) {
                    needed[0] = true;
                    return;
                }
            }
            case HirExpr.Try t -> {
                if ((t.tryDeclaredVars().isEmpty() && t.tryOpensNamespaceScope())
                        || (t.finallyDeclaredVars().isEmpty() && t.finallyOpensNamespaceScope())) {
                    needed[0] = true;
                    return;
                }
                for (HirExpr.HirCatch cc : t.catches()) {
                    if (cc.declaredVars().isEmpty() && cc.opensNamespaceScope()) {
                        needed[0] = true;
                        return;
                    }
                }
            }
            case HirExpr.FunctionRef fr -> {
                HirFunction targetFn = emitter.module.function(fr.functionId());
                if (targetFn != null
                        && !targetFn.isCompiledClassMethod()
                        && !emitter.captureFreeFunctions.contains(fr.functionId())) {
                    needed[0] = true;
                    return;
                }
            }
            case HirExpr.ClassExpr ignored -> {
                needed[0] = true;
                return;
            }
            case HirExpr.InterfaceExpr ignored -> {
                needed[0] = true;
                return;
            }
            default -> {}
        }
        expr.forEachChild(child -> {
            scanNeedsNamespace(child, selfClassId, selfBindings, staticRecords, onlyHot, needed);
        });
    }

    private static boolean terminatesInThrow(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.Throw) {
            return true;
        }
        if (expr instanceof HirExpr.Block b) {
            for (HirExpr s : b.statements()) {
                if (terminatesInThrow(s)) {
                    return true;
                }
            }
            return false;
        }
        if (expr instanceof HirExpr.If i && i.elseBranch() != null) {
            return terminatesInThrow(i.thenBranch()) && terminatesInThrow(i.elseBranch());
        }
        if (expr instanceof HirExpr.Match m && m.elseArm() != null) {
            if (!terminatesInThrow(m.elseArm().body())) {
                return false;
            }
            for (HirExpr.MatchArm arm : m.arms()) {
                if (!terminatesInThrow(arm.body())) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    void withNamespace(int namespace, Runnable body) {
        MethodEmitContext ctx = emitter.ctx;
        int outer = ctx.nsLocal;
        boolean outerLazy = ctx.lazyFrameNs;
        boolean outerCache = ctx.cacheNameReads;
        int savedNextLocal = ctx.nextLocal;
        ctx.nsLocal = namespace;
        ctx.lazyFrameNs = false;
        ctx.cacheNameReads = false;
        try {
            body.run();
        } finally {
            ctx.nsLocal = outer;
            ctx.lazyFrameNs = outerLazy;
            ctx.cacheNameReads = outerCache;
            ctx.restoreNextLocal(savedNextLocal);
        }
    }
}
