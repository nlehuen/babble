package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.lang.reflect.Field;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirVar;

/**
 * Bytecode emission for definitions, variable/field assignments, compound assignments, member
 * selection, and array creation/operations, extracted from {@link HirEmitter} (BIP027-I2).
 */
final class AssignAndMemberEmitter {
    private final HirEmitter emitter;

    AssignAndMemberEmitter(HirEmitter emitter) {
        this.emitter = emitter;
    }

    private MethodEmitContext ctx() {
        return emitter.ctx;
    }

    // ---------------------------------------------------------------- defs & assignments

    private void defValueAs(HirExpr.Def d, PrimitiveKind desired) {
        MethodEmitContext c = ctx();
        if (d.value() != null) {
            emitter.emitExpr(d.value());
        } else {
            c.mv.aconst_null();
            c.stackKind = PrimitiveKind.NONE;
        }
        emitter.widenStackRank(d.meta().wideningRank());
        org.babblelang.ir.hir.HirFlagSetMeta targetFs =
                desired.isPrimitive()
                        ? (d.var() != null && d.var().flagSet() != null
                                ? d.var().flagSet()
                                : (d.value() != null && d.value().meta().flagSet() != null
                                        ? d.value().meta().flagSet()
                                        : d.meta().flagSet()))
                        : null;
        emitter.convertStack(c.stackKind, desired, targetFs);
    }

    void emitDef(HirExpr.Def d) {
        emitDef(d, true);
    }

    void emitDef(HirExpr.Def d, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        LoweringTargets.DefTarget target = d.target();
        if (target.kind() == LoweringTargets.DefKind.REQUIRED) {
            if (valueNeeded) {
                mv.aconst_null();
            }
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        if (d.var() != null) {
            if (!d.var().mutable()
                    && !d.var().cell()
                    && d.value() != null
                    && emitter.controlOps.loops.isStaticallyNonNegative(d.value())) {
                c.nonNegativeVars.add(d.var().id());
            }
            int[] savedDead =
                    !d.var().cell() ? JvmDeadTensorDonator.saveDyingBeforeStmt(c, d, null) : null;
            PrimitiveKind vk = d.var().primitiveKind();
            defValueAs(d, vk);
            emitter.storeVariable(d.var(), true, vk, d.meta().line(), valueNeeded);
            JvmDeadTensorDonator.donateAfterVarWrite(c, d.var(), savedDead);
            return;
        }
        if (target.kind() == LoweringTargets.DefKind.MEMBER) {
            if (c.constructorClass == null) {
                throw new IllegalStateException(
                        "Unexpected MEMBER def outside compiled class: " + d.name());
            }
            int idx = target.index();
            if (c.constructorClass.isStaticMethodMember(idx)) {
                if (valueNeeded) {
                    c.constructorClass.loadStaticMethodMember(mv, idx);
                }
                c.stackKind = PrimitiveKind.NONE;
                return;
            }
            PrimitiveKind mk = c.constructorClass.memberKinds[idx];
            if (mk.isPrimitive()) {
                if (!valueNeeded) {
                    mv.aload(c.typedThisLocal);
                    defValueAs(d, mk);
                    mv.putfield(c.constructorClass.name, d.name(), jvmDescriptor(mk));
                    c.constructorClass.emitMarkDefined(mv, c.typedThisLocal, idx);
                    c.stackKind = PrimitiveKind.NONE;
                    return;
                }
                int tmp = c.newLocal(mk);
                defValueAs(d, mk);
                storeKindOn(mv, mk, tmp);
                mv.aload(c.typedThisLocal);
                loadKindOn(mv, mk, tmp);
                mv.putfield(c.constructorClass.name, d.name(), jvmDescriptor(mk));
                c.constructorClass.emitMarkDefined(mv, c.typedThisLocal, idx);
                loadKindOn(mv, mk, tmp);
                c.stackKind = mk;
                return;
            }
            String fieldDesc = c.constructorClass.fieldDescriptor(idx);
            mv.aload(c.typedThisLocal);
            defValueAs(d, PrimitiveKind.NONE);
            emitter.ensureRefDescriptor(fieldDesc);
            if (valueNeeded) {
                mv.dup_x1();
            }
            mv.putfield(c.constructorClass.name, d.name(), fieldDesc);
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        if (target.kind() == LoweringTargets.DefKind.STATIC) {
            mv.aload(c.staticTarget);
        } else {
            emitter.loadCurrentNamespace();
        }
        if (target.kind() == LoweringTargets.DefKind.LEXICAL) {
            mv.ldc(d.name());
        } else {
            ConstantPool.pushInt(mv, target.index());
        }
        defValueAs(d, PrimitiveKind.NONE);
        switch (target.kind()) {
            case LEXICAL ->
                    mv.invokevirtual(
                            NAMESPACE,
                            "initialize",
                            "(Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/Object;");
            case STATIC ->
                    mv.invokevirtual(
                            RUNTIME + "BabbleType",
                            "initStatic",
                            "(ILjava/lang/Object;)Ljava/lang/Object;");
            default ->
                    mv.invokestatic(
                            CLASSES,
                            "setDefault",
                            "(L" + NAMESPACE + ";ILjava/lang/Object;)Ljava/lang/Object;");
        }
        if (!valueNeeded) {
            mv.pop();
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    private static boolean canLowerPrimitiveCompound(
            PrimitiveKind targetKind, PrimitiveKind rhsKind, String op) {
        return org.babblelang.ir.hir.HirLoweringRules.canLowerPrimitiveCompound(
                targetKind, rhsKind, op);
    }

    /**
     * Given the current primitive value of {@code kind} already on top of the JVM stack, evaluates
     * {@code rhs} as {@code kind}, applies {@code op}, and leaves the resulting {@code kind} on the
     * stack. Spills {@code cur} to a local only when {@code rhsExpr} contains a {@code try} or loop
     * (keeping the JVM operand stack empty across exception handlers and OSR loop headers; {@code
     * BIP064-D5}).
     */
    private void emitPrimitiveCompoundArith(PrimitiveKind kind, String op, HirExpr rhsExpr) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        boolean isShift = "<<".equals(op) || ">>".equals(op) || ">>>".equals(op);
        boolean narrowShiftLong = isShift && rhsExpr.meta().kind() == PrimitiveKind.LONG;
        PrimitiveKind rhsTarget =
                isShift ? (narrowShiftLong ? PrimitiveKind.LONG : PrimitiveKind.INT) : kind;
        if (org.babblelang.opt.hir.HirTryNormalize.containsTryOrLoop(rhsExpr)) {
            int cur = c.newLocal(kind);
            storeKindOn(mv, kind, cur);
            emitter.emitAs(rhsExpr, rhsTarget);
            if (narrowShiftLong) {
                mv.insn(Opcode.L2I);
                rhsTarget = PrimitiveKind.INT;
            }
            int rhs = c.newLocal(rhsTarget);
            storeKindOn(mv, rhsTarget, rhs);
            loadKindOn(mv, kind, cur);
            loadKindOn(mv, rhsTarget, rhs);
        } else {
            emitter.emitAs(rhsExpr, rhsTarget);
            if (narrowShiftLong) {
                mv.insn(Opcode.L2I);
            }
        }
        if ("//".equals(op) || "%".equals(op)) {
            c.line(rhsExpr.meta().line());
            mv.invokestatic(
                    "java/lang/Math",
                    "//".equals(op) ? "floorDiv" : "floorMod",
                    kind == PrimitiveKind.LONG ? "(JJ)J" : "(II)I");
            c.stackKind = kind;
            return;
        }
        Opcode opcode =
                switch (kind) {
                    case INT ->
                            switch (op) {
                                case "+" -> Opcode.IADD;
                                case "-" -> Opcode.ISUB;
                                case "*" -> Opcode.IMUL;
                                case "&" -> Opcode.IAND;
                                case "|" -> Opcode.IOR;
                                case "^" -> Opcode.IXOR;
                                case "<<" -> Opcode.ISHL;
                                case ">>" -> Opcode.ISHR;
                                case ">>>" -> Opcode.IUSHR;
                                default ->
                                        throw new IllegalStateException(
                                                "Unexpected int compound op: " + op);
                            };
                    case LONG ->
                            switch (op) {
                                case "+" -> Opcode.LADD;
                                case "-" -> Opcode.LSUB;
                                case "*" -> Opcode.LMUL;
                                case "&" -> Opcode.LAND;
                                case "|" -> Opcode.LOR;
                                case "^" -> Opcode.LXOR;
                                case "<<" -> Opcode.LSHL;
                                case ">>" -> Opcode.LSHR;
                                case ">>>" -> Opcode.LUSHR;
                                default ->
                                        throw new IllegalStateException(
                                                "Unexpected long compound op: " + op);
                            };
                    case BOOL ->
                            switch (op) {
                                case "&" -> Opcode.IAND;
                                case "|" -> Opcode.IOR;
                                case "^" -> Opcode.IXOR;
                                default ->
                                        throw new IllegalStateException(
                                                "Unexpected bool compound op: " + op);
                            };
                    case DOUBLE ->
                            switch (op) {
                                case "+" -> Opcode.DADD;
                                case "-" -> Opcode.DSUB;
                                case "*" -> Opcode.DMUL;
                                case "/" -> Opcode.DDIV;
                                default ->
                                        throw new IllegalStateException(
                                                "Unexpected double compound op: " + op);
                            };
                    default ->
                            throw new IllegalStateException(
                                    "Unexpected compound kind: " + kind + " op: " + op);
                };
        mv.insn(opcode);
        c.stackKind = kind;
    }

    void emitFieldSet(HirExpr.FieldSet fs, boolean valueNeeded) {
        switch (fs.target()) {
            case HirFieldTarget.ThisFieldInit tfi -> emitThisFieldInit(fs, tfi, valueNeeded);
            case HirFieldTarget.ThisField tf -> emitThisFieldAssign(fs, tf, valueNeeded);
            case HirFieldTarget.JavaField jf -> emitJavaFieldAssignExpr(fs, jf, valueNeeded);
            case HirFieldTarget.DynamicMember dm -> emitDynamicFieldAssign(fs, dm);
            case HirFieldTarget.ModuleExport me ->
                    throw new IllegalStateException(
                            "Unexpected FieldSet on ModuleExport: " + me.target().name());
        }
    }

    void emitFieldGet(HirExpr.FieldGet fg) {
        switch (fg.target()) {
            case HirFieldTarget.ThisField tf -> emitThisFieldGet(fg, tf);
            case HirFieldTarget.JavaField jf -> emitJavaFieldGet(fg, jf);
            case HirFieldTarget.ModuleExport me -> emitModuleExportGet(fg, me);
            case HirFieldTarget.DynamicMember dm -> emitDynamicSelect(fg, dm);
            case HirFieldTarget.ThisFieldInit tfi ->
                    throw new IllegalStateException(
                            "Unexpected FieldGet on ThisFieldInit: " + tfi.memberName());
        }
    }

    private void emitThisFieldInit(
            HirExpr.FieldSet a, HirFieldTarget.ThisFieldInit tfi, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        if (c.constructorClass == null) {
            throw new IllegalStateException(
                    "Unexpected ThisFieldInit outside compiled class constructor: "
                            + tfi.memberName());
        }
        int idx = tfi.memberIndex();
        PrimitiveKind mk = c.constructorClass.memberKinds[idx];
        c.line(a.meta().line());
        if (mk.isPrimitive()) {
            if (!valueNeeded) {
                mv.aload(c.typedThisLocal);
                emitter.emitExpr(a.value());
                emitter.widenStackRank(a.meta().wideningRank());
                emitter.convertStack(c.stackKind, mk);
                mv.putfield(c.constructorClass.name, tfi.memberName(), jvmDescriptor(mk));
                c.constructorClass.emitMarkDefined(mv, c.typedThisLocal, idx);
                c.stackKind = PrimitiveKind.NONE;
                return;
            }
            int tmp = c.newLocal(mk);
            emitter.emitExpr(a.value());
            emitter.widenStackRank(a.meta().wideningRank());
            emitter.convertStack(c.stackKind, mk);
            storeKindOn(mv, mk, tmp);
            mv.aload(c.typedThisLocal);
            loadKindOn(mv, mk, tmp);
            mv.putfield(c.constructorClass.name, tfi.memberName(), jvmDescriptor(mk));
            c.constructorClass.emitMarkDefined(mv, c.typedThisLocal, idx);
            loadKindOn(mv, mk, tmp);
            c.stackKind = mk;
            return;
        }
        mv.aload(c.typedThisLocal);
        emitter.emitExpr(a.value());
        emitter.widenStackRank(a.meta().wideningRank());
        emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
        String fieldDesc = c.constructorClass.fieldDescriptor(idx);
        emitter.ensureRefDescriptor(fieldDesc);
        if (valueNeeded) {
            mv.dup_x1();
        }
        mv.putfield(c.constructorClass.name, tfi.memberName(), fieldDesc);
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitVarAssign(HirExpr.VarAssign a) {
        emitVarAssign(a, true);
    }

    void emitVarAssign(HirExpr.VarAssign a, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        HirVar variable = a.var();
        PrimitiveKind vk = variable.primitiveKind();
        int ln = a.meta().line();
        if (a.operator() == null) {
            int[] savedDead =
                    !variable.cell()
                            ? JvmDeadTensorDonator.saveDyingBeforeStmt(c, a, variable)
                            : null;
            emitter.emitAndWiden(a.value());
            emitter.widenStackRank(a.meta().wideningRank());
            emitter.convertStack(c.stackKind, vk);
            emitter.storeVariable(variable, false, vk, ln, valueNeeded);
            JvmDeadTensorDonator.donateAfterVarWrite(c, variable, savedDead);
            return;
        }
        String op = a.operator();
        if (!valueNeeded
                && vk == PrimitiveKind.INT
                && !variable.cell()
                && !variable.isCaptured()
                && c.definedSlots.get(variable.id()) == null
                && a.meta().wideningRank() < 0
                && ("+".equals(op) || "-".equals(op))
                && a.value() instanceof HirExpr.Const rc
                && rc.meta().kind() == PrimitiveKind.INT
                && rc.value() instanceof Integer delta) {
            int inc = "+".equals(op) ? delta : -delta;
            if (inc >= Short.MIN_VALUE && inc <= Short.MAX_VALUE) {
                mv.iinc(c.slots.get(variable.id()), inc);
                c.stackKind = PrimitiveKind.NONE;
                return;
            }
        }
        if (canLowerPrimitiveCompound(vk, a.value().meta().kind(), op)) {
            emitter.loadVariable(variable, ln);
            emitPrimitiveCompoundArith(vk, op, a.value());
            emitter.storeVariable(variable, false, vk, ln, valueNeeded);
            return;
        }
        int current = c.newLocal();
        emitter.loadVariable(variable, ln);
        emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
        mv.astore(current);
        emitCompound(ln, op, a.targetText(), a.value(), a.valueText(), current);
        emitter.widenStackRank(a.meta().wideningRank());
        emitter.convertStack(c.stackKind, vk);
        emitter.storeVariable(variable, false, vk, ln, valueNeeded);
    }

    void emitNameAssign(HirExpr.NameAssign a) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = a.meta().line();
        if (a.operator() == null) {
            emitter.loadCurrentNamespace();
            mv.ldc(a.name());
            emitter.emitAndWiden(a.value());
            emitter.widenStackRank(a.meta().wideningRank());
            emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
            c.line(ln);
            mv.invokevirtual(
                    NAMESPACE,
                    "assign",
                    "(Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/Object;");
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        int current = c.newLocal();
        emitter.loadVarOrName(null, a.name(), ln);
        emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
        mv.astore(current);
        emitCompound(ln, a.operator(), a.targetText(), a.value(), a.valueText(), current);
        emitter.widenStackRank(a.meta().wideningRank());
        emitter.loadCurrentNamespace();
        mv.swap();
        mv.ldc(a.name());
        mv.swap();
        c.line(ln);
        mv.invokevirtual(
                NAMESPACE, "assign", "(Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/Object;");
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitFieldAssignReceiver(
            HirExpr.FieldSet a,
            HirFieldTarget.ThisField tf,
            ClassGen gen,
            String targetJvm,
            String name,
            int ln) {
        if (gen != null && tf.receiverText() == null) {
            loadThisAs(a.receiver(), gen);
            return;
        }
        String nullFactory =
                (tf.receiverText() != null
                                && (tf.receiverText() + "." + name).equals(tf.targetText()))
                        ? "notAssignable"
                        : "notAScope";
        emitter.emitBoxed(a.receiver());
        emitter.emitRequireNonNullOnStack(
                a.receiver(),
                tf.receiverText() != null ? tf.receiverText() : "this",
                ln,
                nullFactory);
        emitter.ensureRefInternalName(targetJvm);
    }

    private void emitThisFieldAssign(
            HirExpr.FieldSet a, HirFieldTarget.ThisField tf, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = a.meta().line();
        ClassGen gen = tf.classId() >= 0 ? emitter.classGen(tf.classId()) : null;
        String targetJvm =
                tf.externalClassJvmName() != null
                        ? tf.externalClassJvmName()
                        : (gen != null ? gen.name : null);
        int idx = tf.memberIndex();
        String name = tf.memberName();
        boolean knownTarget =
                targetJvm != null
                        && (tf.externalClassJvmName() != null || (gen != null && idx >= 0));
        if (a.operator() == null) {
            if (knownTarget) {
                PrimitiveKind mk = gen != null ? gen.memberKinds[idx] : tf.fieldKind();
                if (mk.isPrimitive()) {
                    boolean needsTdzCheck =
                            !tf.definitelyDefined() && gen != null && gen.primDefBits[idx] >= 0;
                    if (!valueNeeded && !needsTdzCheck) {
                        emitFieldAssignReceiver(a, tf, gen, targetJvm, name, ln);
                        emitter.emitAndWiden(a.value());
                        emitter.widenStackRank(a.meta().wideningRank());
                        emitter.convertStack(c.stackKind, mk);
                        mv.putfield(targetJvm, name, jvmDescriptor(mk));
                        c.stackKind = PrimitiveKind.NONE;
                        return;
                    }
                    int recv = c.newLocal();
                    emitFieldAssignReceiver(a, tf, gen, targetJvm, name, ln);
                    mv.astore(recv);
                    emitter.emitAndWiden(a.value());
                    emitter.widenStackRank(a.meta().wideningRank());
                    emitter.convertStack(c.stackKind, mk);
                    int val = c.newLocal(mk);
                    storeKindOn(mv, mk, val);
                    if (needsTdzCheck) {
                        gen.emitCheckDefined(mv, recv, idx, name, ln);
                    }
                    mv.aload(recv);
                    loadKindOn(mv, mk, val);
                    mv.putfield(targetJvm, name, jvmDescriptor(mk));
                    if (valueNeeded) {
                        loadKindOn(mv, mk, val);
                        c.stackKind = mk;
                    } else {
                        c.stackKind = PrimitiveKind.NONE;
                    }
                    return;
                }
                String fieldDesc =
                        gen != null
                                ? gen.fieldDescriptor(idx)
                                : emitter.nominalTypes.resolveDescriptor(
                                        tf.fieldNominalDescriptor());
                boolean needsRefTdzCheck =
                        !tf.definitelyDefined()
                                && gen != null
                                && !gen.allFieldsDefSafe
                                && !gen.hasNominalFieldDescriptor(idx);
                emitFieldAssignReceiver(a, tf, gen, targetJvm, name, ln);
                emitter.emitBoxed(a.value());
                emitter.widenStackRank(a.meta().wideningRank());
                emitter.ensureRefDescriptor(fieldDesc);
                if (needsRefTdzCheck) {
                    mv.swap();
                    mv.dup();
                    mv.getfield(targetJvm, name, fieldDesc);
                    mv.ldc(name);
                    c.line(ln);
                    mv.invokestatic(
                            CLASSES,
                            "member",
                            "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
                    mv.pop();
                    mv.swap();
                }
                if (valueNeeded) {
                    mv.dup_x1();
                }
                mv.putfield(targetJvm, name, fieldDesc);
                c.stackKind = PrimitiveKind.NONE;
                return;
            }
            emitter.emitBoxed(a.receiver());
            emitter.emitAndWiden(a.value());
            emitter.widenStackRank(a.meta().wideningRank());
            emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
            mv.ldc(name);
            c.line(ln);
            mv.invokestatic(
                    RUNTIME + "Members",
                    "assignOwn",
                    "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
            if (!valueNeeded) {
                mv.pop();
            }
            c.stackKind = PrimitiveKind.NONE;
            return;
        }

        // Compound assignment on compiled Babble class field (this or external receiver)
        String op = a.operator();
        int current = c.newLocal();
        if (knownTarget) {
            PrimitiveKind mk = gen != null ? gen.memberKinds[idx] : tf.fieldKind();
            boolean needsPrimTdzCheck =
                    !tf.definitelyDefined() && gen != null && gen.primDefBits[idx] >= 0;
            if (canLowerPrimitiveCompound(mk, a.value().meta().kind(), op)) {
                int recv = c.newLocal();
                emitFieldAssignReceiver(a, tf, gen, targetJvm, name, ln);
                mv.astore(recv);
                if (needsPrimTdzCheck) {
                    gen.emitCheckDefined(mv, recv, idx, name, ln);
                }
                mv.aload(recv);
                mv.getfield(targetJvm, name, jvmDescriptor(mk));
                emitPrimitiveCompoundArith(mk, op, a.value());
                int res = c.newLocal(mk);
                storeKindOn(mv, mk, res);
                mv.aload(recv);
                loadKindOn(mv, mk, res);
                mv.putfield(targetJvm, name, jvmDescriptor(mk));
                if (valueNeeded) {
                    loadKindOn(mv, mk, res);
                    c.stackKind = mk;
                } else {
                    c.stackKind = PrimitiveKind.NONE;
                }
                return;
            }
            if (mk.isPrimitive()) {
                int recv = c.newLocal();
                emitFieldAssignReceiver(a, tf, gen, targetJvm, name, ln);
                mv.astore(recv);
                if (needsPrimTdzCheck) {
                    gen.emitCheckDefined(mv, recv, idx, name, ln);
                }
                mv.aload(recv);
                mv.getfield(targetJvm, name, jvmDescriptor(mk));
                boxOn(mv, mk);
                mv.astore(current);
                emitCompound(ln, op, tf.targetText(), a.value(), tf.valueText(), current);
                emitter.widenStackRank(a.meta().wideningRank());
                emitter.convertStack(c.stackKind, mk);
                int res = c.newLocal(mk);
                storeKindOn(mv, mk, res);
                mv.aload(recv);
                loadKindOn(mv, mk, res);
                mv.putfield(targetJvm, name, jvmDescriptor(mk));
                if (valueNeeded) {
                    loadKindOn(mv, mk, res);
                    c.stackKind = mk;
                } else {
                    c.stackKind = PrimitiveKind.NONE;
                }
                return;
            }
            String fieldDesc =
                    gen != null
                            ? gen.fieldDescriptor(idx)
                            : emitter.nominalTypes.resolveDescriptor(tf.fieldNominalDescriptor());
            boolean needsRefTdzCheck =
                    !tf.definitelyDefined()
                            && gen != null
                            && !gen.allFieldsDefSafe
                            && !gen.hasNominalFieldDescriptor(idx);
            int recv = c.newLocal();
            emitFieldAssignReceiver(a, tf, gen, targetJvm, name, ln);
            mv.astore(recv);
            mv.aload(recv);
            mv.getfield(targetJvm, name, fieldDesc);
            if (needsRefTdzCheck) {
                mv.ldc(name);
                c.line(ln);
                mv.invokestatic(
                        CLASSES,
                        "member",
                        "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
            }
            mv.astore(current);
            emitCompound(ln, op, tf.targetText(), a.value(), tf.valueText(), current);
            emitter.widenStackRank(a.meta().wideningRank());
            emitter.ensureRefDescriptor(fieldDesc);
            mv.aload(recv);
            mv.swap();
            if (valueNeeded) {
                mv.dup_x1();
            }
            mv.putfield(targetJvm, name, fieldDesc);
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        int thiz = c.newLocal();
        emitter.emitBoxed(a.receiver());
        mv.astore(thiz);
        mv.aload(thiz);
        mv.ldc(name);
        c.line(ln);
        mv.invokestatic(
                RUNTIME + "Members",
                "selectOwn",
                "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
        mv.astore(current);
        emitCompound(ln, op, tf.targetText(), a.value(), tf.valueText(), current);
        emitter.widenStackRank(a.meta().wideningRank());
        mv.aload(thiz);
        mv.swap();
        mv.ldc(name);
        c.line(ln);
        mv.invokestatic(
                RUNTIME + "Members",
                "assignOwn",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
        if (!valueNeeded) {
            mv.pop();
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitJavaFieldAssignExpr(
            HirExpr.FieldSet a, HirFieldTarget.JavaField jf, boolean valueNeeded) {
        if (!valueNeeded) {
            MethodEmitContext c = ctx();
            LoweringTargets.JavaFieldTarget target = jf.target();
            Field field = target.field();
            Class<?> fieldType = field.getType();
            if (a.operator() == null
                    && (fieldType == int.class
                            || fieldType == boolean.class
                            || fieldType == double.class)) {
                JvmCodeWriter mv = c.mv;
                int ln = a.meta().line();
                String owner = internalName(field.getDeclaringClass());
                String desc = descriptor(fieldType);
                int recvLocal = -1;
                if (target.isStatic()) {
                    if (!jf.pureStaticReceiver()) {
                        emitter.emitCheckedJavaReceiver(
                                a.receiver(),
                                jf.receiverText(),
                                ln,
                                false,
                                OBJECT,
                                "notAssignable",
                                null);
                        mv.pop();
                    }
                } else {
                    emitter.emitCheckedJavaReceiver(
                            a.receiver(),
                            jf.receiverText(),
                            ln,
                            target.unwrapReceiver(),
                            owner,
                            "notAssignable",
                            null);
                    recvLocal = c.newLocal();
                    mv.astore(recvLocal);
                }
                PrimitiveKind pk =
                        fieldType == double.class
                                ? PrimitiveKind.DOUBLE
                                : (fieldType == int.class ? PrimitiveKind.INT : PrimitiveKind.BOOL);
                if (!target.isStatic()) mv.aload(recvLocal);
                emitter.emitAs(a.value(), pk);
                c.line(ln);
                mv.fieldAccess(
                        target.isStatic() ? Opcode.PUTSTATIC : Opcode.PUTFIELD,
                        owner,
                        field.getName(),
                        desc);
                c.stackKind = PrimitiveKind.NONE;
                return;
            }
            emitJavaFieldAssignExpr(a, jf, true);
            popOn(c.mv, c.stackKind);
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = a.meta().line();
        LoweringTargets.JavaFieldTarget target = jf.target();
        Field field = target.field();
        Class<?> fieldType = field.getType();
        String owner = internalName(field.getDeclaringClass());
        String desc = descriptor(fieldType);
        int recvLocal = -1;
        if (target.isStatic()) {
            if (!jf.pureStaticReceiver()) {
                emitter.emitCheckedJavaReceiver(
                        a.receiver(), jf.receiverText(), ln, false, OBJECT, "notAssignable", null);
                mv.pop();
            }
        } else {
            emitter.emitCheckedJavaReceiver(
                    a.receiver(),
                    jf.receiverText(),
                    ln,
                    target.unwrapReceiver(),
                    owner,
                    "notAssignable",
                    null);
            recvLocal = c.newLocal();
            mv.astore(recvLocal);
        }

        if (a.operator() == null) {
            emitSimpleJavaFieldAssign(a, target, field, fieldType, owner, desc, recvLocal, ln);
            return;
        }

        // Compound assignment on Java field
        String op = a.operator();
        PrimitiveKind fieldKind = javaPrimitiveKind(fieldType);
        if (canLowerPrimitiveCompound(fieldKind, a.value().meta().kind(), op)) {
            if (!target.isStatic()) mv.aload(recvLocal);
            c.line(ln);
            mv.fieldAccess(
                    target.isStatic() ? Opcode.GETSTATIC : Opcode.GETFIELD,
                    owner,
                    field.getName(),
                    desc);
            emitPrimitiveCompoundArith(fieldKind, op, a.value());
            int res = c.newLocal(fieldKind);
            storeKindOn(mv, fieldKind, res);
            if (!target.isStatic()) mv.aload(recvLocal);
            loadKindOn(mv, fieldKind, res);
            mv.fieldAccess(
                    target.isStatic() ? Opcode.PUTSTATIC : Opcode.PUTFIELD,
                    owner,
                    field.getName(),
                    desc);
            loadKindOn(mv, fieldKind, res);
            c.stackKind = fieldKind;
            return;
        }
        if (!target.isStatic()) mv.aload(recvLocal);
        c.line(ln);
        mv.fieldAccess(
                target.isStatic() ? Opcode.GETSTATIC : Opcode.GETFIELD,
                owner,
                field.getName(),
                desc);
        emitter.emitJavaValueToBabbleStack(fieldType);
        emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
        int current = c.newLocal();
        mv.astore(current);
        emitCompound(ln, op, jf.targetText(), a.value(), jf.valueText(), current);
        emitter.widenStackRank(a.meta().wideningRank());
        int resObj = c.newLocal();
        mv.astore(resObj);
        if (!target.isStatic()) mv.aload(recvLocal);
        mv.aload(resObj);
        if (fieldKind != PrimitiveKind.NONE) {
            unboxOn(mv, fieldKind);
        } else {
            mv.ldc(classDesc(fieldType));
            mv.invokestatic(
                    RUNTIME + "Faces",
                    "toJava",
                    "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;");
            if (fieldType != Object.class) {
                mv.checkcast(internalName(fieldType));
            }
        }
        mv.fieldAccess(
                target.isStatic() ? Opcode.PUTSTATIC : Opcode.PUTFIELD,
                owner,
                field.getName(),
                desc);
        mv.aload(resObj);
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitSimpleJavaFieldAssign(
            HirExpr.FieldSet a,
            LoweringTargets.JavaFieldTarget target,
            Field field,
            Class<?> fieldType,
            String owner,
            String desc,
            int recvLocal,
            int ln) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        if (fieldType == int.class || fieldType == boolean.class) {
            PrimitiveKind pk = fieldType == int.class ? PrimitiveKind.INT : PrimitiveKind.BOOL;
            emitter.emitAs(a.value(), pk);
            int val = c.newLocal(pk);
            mv.istore(val);
            c.line(ln);
            if (!target.isStatic()) mv.aload(recvLocal);
            mv.iload(val);
            mv.fieldAccess(
                    target.isStatic() ? Opcode.PUTSTATIC : Opcode.PUTFIELD,
                    owner,
                    field.getName(),
                    desc);
            mv.iload(val);
            c.stackKind = pk;
            return;
        }
        if (fieldType == double.class) {
            emitter.emitAs(a.value(), PrimitiveKind.DOUBLE);
            int val = c.newLocal(PrimitiveKind.DOUBLE);
            mv.dstore(val);
            c.line(ln);
            if (!target.isStatic()) mv.aload(recvLocal);
            mv.dload(val);
            mv.fieldAccess(
                    target.isStatic() ? Opcode.PUTSTATIC : Opcode.PUTFIELD,
                    owner,
                    field.getName(),
                    desc);
            mv.dload(val);
            c.stackKind = PrimitiveKind.DOUBLE;
            return;
        }
        if (fieldType == long.class) {
            emitter.emitExpr(a.value());
            if (c.stackKind == PrimitiveKind.INT) {
                mv.insn(Opcode.I2L);
            } else {
                boxOn(mv, c.stackKind);
                mv.checkcast("java/lang/Number");
                mv.invokevirtual("java/lang/Number", "longValue", "()J");
            }
            int val = c.newLocal(PrimitiveKind.LONG);
            mv.lstore(val);
            c.line(ln);
            if (!target.isStatic()) mv.aload(recvLocal);
            mv.lload(val);
            mv.fieldAccess(
                    target.isStatic() ? Opcode.PUTSTATIC : Opcode.PUTFIELD,
                    owner,
                    field.getName(),
                    desc);
            mv.lload(val);
            mv.invokestatic("java/lang/Long", "valueOf", "(J)Ljava/lang/Long;");
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        if (fieldType == float.class) {
            emitter.emitExpr(a.value());
            if (c.stackKind == PrimitiveKind.INT) {
                mv.insn(Opcode.I2F);
            } else {
                boxOn(mv, c.stackKind);
                mv.checkcast("java/lang/Number");
                mv.invokevirtual("java/lang/Number", "floatValue", "()F");
            }
            int val = c.newLocal();
            mv.fstore(val);
            c.line(ln);
            if (!target.isStatic()) mv.aload(recvLocal);
            mv.fload(val);
            mv.fieldAccess(
                    target.isStatic() ? Opcode.PUTSTATIC : Opcode.PUTFIELD,
                    owner,
                    field.getName(),
                    desc);
            mv.fload(val);
            mv.invokestatic("java/lang/Float", "valueOf", "(F)Ljava/lang/Float;");
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        PrimitiveKind valKind = a.value().meta().kind();
        emitter.emitBoxed(a.value());
        emitter.widenStackRank(a.meta().wideningRank());
        int babbleVal = c.newLocal();
        mv.astore(babbleVal);
        c.line(ln);
        if (!target.isStatic()) mv.aload(recvLocal);
        mv.aload(babbleVal);
        if (!valKind.isPrimitive()) {
            mv.ldc(classDesc(fieldType));
            mv.invokestatic(
                    RUNTIME + "Faces",
                    "toJava",
                    "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;");
        }
        if (fieldType != Object.class) {
            mv.checkcast(internalName(fieldType));
        }
        mv.fieldAccess(
                target.isStatic() ? Opcode.PUTSTATIC : Opcode.PUTFIELD,
                owner,
                field.getName(),
                desc);
        mv.aload(babbleVal);
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitDynamicFieldAssign(HirExpr.FieldSet a, HirFieldTarget.DynamicMember dm) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = a.meta().line();
        if (a.operator() == null) {
            emitter.emitBoxed(a.receiver());
            c.line(ln);
            ConstantPool.pushString(mv, dm.receiverText());
            mv.invokestatic(
                    RUNTIME + "Members",
                    "assignable",
                    "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
            emitter.emitAndWiden(a.value());
            emitter.widenStackRank(a.meta().wideningRank());
            emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
            mv.ldc(dm.memberName());
            c.line(ln);
            mv.invokestatic(
                    RUNTIME + "Members",
                    "assign",
                    "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        int scope = c.newLocal();
        int current = c.newLocal();
        emitter.emitBoxed(a.receiver());
        c.line(ln);
        ConstantPool.pushString(mv, dm.receiverText());
        mv.invokestatic(
                RUNTIME + "Members",
                "assignable",
                "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
        mv.astore(scope);
        mv.aload(scope);
        mv.ldc(dm.memberName());
        ConstantPool.pushString(mv, dm.receiverText());
        c.line(ln);
        mv.invokestatic(
                RUNTIME + "Members",
                "select",
                "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;");
        mv.astore(current);
        emitCompound(ln, a.operator(), dm.targetText(), a.value(), dm.valueText(), current);
        emitter.widenStackRank(a.meta().wideningRank());
        mv.aload(scope);
        mv.swap();
        mv.ldc(dm.memberName());
        c.line(ln);
        mv.invokestatic(
                RUNTIME + "Members",
                "assign",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitCompound(
            int lineNumber,
            String operator,
            String targetText,
            HirExpr rhsExpr,
            String rhsText,
            int currentLocal) {
        MethodEmitContext c = ctx();
        int value = c.newLocal();
        emitter.emitBoxed(rhsExpr);
        c.mv.astore(value);
        emitter.controlOps.emitDynamicArithmetic(
                lineNumber, operator, targetText, rhsText, currentLocal, value);
        c.stackKind = PrimitiveKind.NONE;
    }

    // ---------------------------------------------------------------- member selection & arrays

    private void emitThisFieldGet(HirExpr.FieldGet g, HirFieldTarget.ThisField tf) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = g.meta().line();
        if (tf.receiverText() != null) {
            ClassGen gen = tf.classId() >= 0 ? emitter.classGen(tf.classId()) : null;
            String targetJvm =
                    tf.externalClassJvmName() != null
                            ? tf.externalClassJvmName()
                            : (gen != null ? gen.name : null);
            int idx = tf.memberIndex();
            if (targetJvm != null
                    && (tf.externalClassJvmName() != null || (gen != null && idx >= 0))) {
                emitter.emitBoxed(g.receiver());
                emitter.emitRequireNonNullOnStack(g.receiver(), tf.receiverText(), ln, "notAScope");
                emitter.ensureRefInternalName(targetJvm);
                PrimitiveKind mk = gen != null ? gen.memberKinds[idx] : tf.fieldKind();
                if (mk.isPrimitive()) {
                    if (gen != null && !tf.definitelyDefined() && gen.primDefBits[idx] >= 0) {
                        int recv = c.acquireTemp();
                        mv.astore(recv);
                        gen.emitCheckDefined(mv, recv, idx, tf.memberName(), ln);
                        mv.aload(recv);
                        c.releaseTemp(recv);
                    }
                    mv.getfield(targetJvm, tf.memberName(), jvmDescriptor(mk));
                    c.stackKind = mk;
                    checkSelectorType(g.meta());
                    return;
                }
                String fieldDesc =
                        gen != null
                                ? gen.fieldDescriptor(idx)
                                : emitter.nominalTypes.resolveDescriptor(
                                        tf.fieldNominalDescriptor());
                mv.getfield(targetJvm, tf.memberName(), fieldDesc);
                if (!tf.definitelyDefined()
                        && !(gen != null
                                && (gen.isFinalField(idx)
                                        || gen.allFieldsDefSafe
                                        || gen.hasNominalFieldDescriptor(idx)))) {
                    mv.ldc(tf.memberName());
                    c.line(ln);
                    mv.invokestatic(
                            CLASSES,
                            "member",
                            "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
                }
                c.stackKind = PrimitiveKind.NONE;
                checkSelectorType(g.meta());
                return;
            }
        }
        ClassGen gen = tf.classId() >= 0 ? emitter.classGen(tf.classId()) : null;
        int idx = tf.memberIndex();
        if (gen != null && idx >= 0) {
            PrimitiveKind mk = gen.memberKinds[idx];
            loadThisAs(g.receiver(), gen);
            if (mk.isPrimitive()) {
                if (!tf.definitelyDefined() && gen.primDefBits[idx] >= 0) {
                    int recv = c.acquireTemp();
                    mv.astore(recv);
                    gen.emitCheckDefined(mv, recv, idx, tf.memberName(), ln);
                    mv.aload(recv);
                    c.releaseTemp(recv);
                }
                mv.getfield(gen.name, tf.memberName(), jvmDescriptor(mk));
                c.stackKind = mk;
                checkSelectorType(g.meta());
                return;
            }
            mv.getfield(gen.name, tf.memberName(), gen.fieldDescriptor(idx));
            if (!tf.definitelyDefined()
                    && !gen.isFinalField(idx)
                    && !gen.allFieldsDefSafe
                    && !gen.hasNominalFieldDescriptor(idx)) {
                mv.ldc(tf.memberName());
                c.line(ln);
                mv.invokestatic(
                        CLASSES,
                        "member",
                        "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
            }
        } else {
            emitter.emitBoxed(g.receiver());
            mv.ldc(tf.memberName());
            c.line(ln);
            mv.invokestatic(
                    RUNTIME + "Members",
                    "selectOwn",
                    "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
        }
        c.stackKind = PrimitiveKind.NONE;
        checkSelectorType(g.meta());
    }

    private void emitJavaFieldGet(HirExpr.FieldGet g, HirFieldTarget.JavaField jf) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = g.meta().line();
        LoweringTargets.JavaFieldTarget target = jf.target();
        Field field = target.field();
        String owner = internalName(field.getDeclaringClass());
        if (target.isStatic()) {
            if (!jf.pureStaticReceiver()) {
                emitter.emitCheckedJavaReceiver(
                        g.receiver(), jf.receiverText(), ln, false, OBJECT, "notAScope", null);
                mv.pop();
            }
            c.line(ln);
            mv.getstatic(owner, field.getName(), descriptor(field.getType()));
        } else {
            emitter.emitCheckedJavaReceiver(
                    g.receiver(),
                    jf.receiverText(),
                    ln,
                    target.unwrapReceiver(),
                    owner,
                    "notAScope",
                    null);
            c.line(ln);
            mv.getfield(owner, field.getName(), descriptor(field.getType()));
        }
        emitter.emitJavaValueToBabbleStack(field.getType());
        checkSelectorType(g.meta());
    }

    void emitArrayCreate(HirExpr.Intrinsic in, HirIntrinsic.ArrayCreate c) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        int ln = in.meta().line();
        PrimitiveKind elemKind = c.elemKind();
        switch (c.kind()) {
            case SIZE -> {
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                mc.line(ln);
                emitNewArray(mv, elemKind, c.componentInternalName());
            }
            case SIZE_INIT -> {
                int lenLocal = mc.newLocal();
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                mv.istore(lenLocal);
                boolean fastPrim = elemKind != PrimitiveKind.NONE && !elemKind.isHalfFloat();
                int valLocal = fastPrim ? mc.newLocal(elemKind) : mc.newLocal();
                if (fastPrim) {
                    emitter.emitAs(in.args().get(1), elemKind);
                    mv.storeLocal(jvmTypeKind(elemKind), valLocal);
                } else if (elemKind.isHalfFloat()) {
                    emitter.emitAs(in.args().get(1), elemKind);
                    boxOn(mv, elemKind);
                    mv.astore(valLocal);
                } else {
                    emitter.emitBoxed(in.args().get(1));
                    if (c.componentIsJavaInterface() && c.componentClass() != null) {
                        mv.ldc(classDesc(c.componentClass()));
                        mv.invokestatic(
                                RUNTIME + "Faces",
                                "toJava",
                                "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;");
                    } else {
                        mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
                    }
                    mv.astore(valLocal);
                }
                mv.iload(lenLocal);
                mc.line(ln);
                if (elemKind.isHalfFloat()) {
                    mv.anewarray(elemKind == PrimitiveKind.FLOAT16 ? FLOAT16 : BFLOAT16);
                } else {
                    emitNewArray(mv, elemKind, c.componentInternalName());
                }
                mv.dup();
                if (fastPrim) {
                    mv.loadLocal(jvmTypeKind(elemKind), valLocal);
                    String pDesc =
                            org.babblelang.analysis.model.NominalRefTypes.primitiveDesc(elemKind);
                    mv.invokestatic("java/util/Arrays", "fill", "([" + pDesc + pDesc + ")V");
                } else {
                    mv.aload(valLocal);
                    mv.invokestatic(
                            "java/util/Arrays", "fill", "([Ljava/lang/Object;Ljava/lang/Object;)V");
                }
            }
            case SIZE_FN ->
                    throw new IllegalStateException(
                            "SIZE_FN must be lowered in HirBulkCallLowerer");
            case OF -> {
                ConstantPool.pushInt(mv, in.args().size());
                mc.line(ln);
                if (elemKind.isHalfFloat()) {
                    mv.anewarray(elemKind == PrimitiveKind.FLOAT16 ? FLOAT16 : BFLOAT16);
                } else {
                    emitNewArray(mv, elemKind, c.componentInternalName());
                }
                int arrLocal = mc.newLocal();
                mv.astore(arrLocal);
                for (int i = 0; i < in.args().size(); i++) {
                    mv.aload(arrLocal);
                    ConstantPool.pushInt(mv, i);
                    if (elemKind.isHalfFloat()) {
                        emitter.emitAs(in.args().get(i), elemKind);
                        boxOn(mv, elemKind);
                    } else if (elemKind.isPrimitive()) {
                        emitter.emitAs(in.args().get(i), elemKind);
                    } else {
                        emitter.emitBoxed(in.args().get(i));
                        if (c.componentIsJavaInterface() && c.componentClass() != null) {
                            mv.ldc(classDesc(c.componentClass()));
                            mv.invokestatic(
                                    RUNTIME + "Faces",
                                    "toJava",
                                    "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;");
                        } else {
                            mv.invokestatic(
                                    VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
                        }
                    }
                    mc.line(ln);
                    mv.insn(astoreInsn(elemKind));
                }
                mv.aload(arrLocal);
            }
            case FROM -> {
                if (elemKind.isHalfFloat()) {
                    mv.ldc(
                            JvmClassHierarchy.classDescOf(
                                    elemKind == PrimitiveKind.FLOAT16 ? FLOAT16 : BFLOAT16));
                } else if (elemKind.isPrimitive()) {
                    pushPrimitiveClass(mv, elemKind);
                } else {
                    mv.ldc(JvmClassHierarchy.classDescOf(c.componentInternalName()));
                }
                emitter.emitBoxed(in.args().get(0));
                mc.line(ln);
                mv.invokestatic(
                        RUNTIME + "ArraySupport",
                        "from",
                        "(Ljava/lang/Class;Ljava/lang/Object;)Ljava/lang/Object;");
            }
        }
        mc.stackKind = PrimitiveKind.NONE;
        emitter.calls.finishCallCheck(in.meta());
    }

    void emitArrayOp(HirExpr.Intrinsic in, HirIntrinsic.ArrayOp op) {
        emitArrayOp(in, op, true);
    }

    void emitArrayOp(HirExpr.Intrinsic in, HirIntrinsic.ArrayOp op, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = in.meta().line();
        PrimitiveKind elemKind = op.elemKind();
        String castName =
                elemKind.isPrimitive() ? internalName(op.arrayClass()) : "[Ljava/lang/Object;";
        switch (op.kind()) {
            case SIZE -> {
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, castName, "notAScope", null);
                c.line(ln);
                mv.arraylength();
                c.stackKind = PrimitiveKind.INT;
            }
            case GET -> {
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, castName, "notAScope", null);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.line(ln);
                if (elemKind.isHalfFloat()) {
                    mv.aaload();
                    unboxOn(mv, elemKind);
                    c.stackKind = elemKind;
                } else if (elemKind.isPrimitive()) {
                    mv.insn(aloadInsn(elemKind));
                    c.stackKind = elemKind;
                } else {
                    mv.aaload();
                    mv.invokestatic(VALUES, "fromJava", "(Ljava/lang/Object;)Ljava/lang/Object;");
                    c.stackKind = PrimitiveKind.NONE;
                }
            }
            case SET -> {
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, castName, "notAScope", null);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                if (elemKind.isHalfFloat()) {
                    emitter.emitAs(in.args().get(1), elemKind);
                    boxOn(mv, elemKind);
                } else if (elemKind.isPrimitive()) {
                    emitter.emitAs(in.args().get(1), elemKind);
                } else {
                    emitter.emitBoxed(in.args().get(1));
                    if (op.componentClass() != null && op.componentClass().isInterface()) {
                        mv.ldc(classDesc(op.componentClass()));
                        mv.invokestatic(
                                RUNTIME + "Faces",
                                "toJava",
                                "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;");
                    } else {
                        mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
                    }
                }
                c.line(ln);
                mv.insn(astoreInsn(elemKind));
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case FILL,
                    FILL_ALL,
                    FILL_RANGE,
                    COPY,
                    COPY_OF,
                    COPY_OF_STRICT,
                    COPY_TO,
                    GET_U8,
                    GET_I16_LE,
                    GET_I16_BE,
                    GET_U16_LE,
                    GET_U16_BE,
                    GET_I32_LE,
                    GET_I32_BE,
                    GET_I64_LE,
                    GET_I64_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    GET_F64_LE,
                    GET_F64_BE,
                    SET_I16_LE,
                    SET_I16_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F32_LE,
                    SET_F32_BE,
                    SET_F64_LE,
                    SET_F64_BE ->
                    BulkArrayOpEmitter.emit(emitter, in, op, castName, valueNeeded);
            case EQUALS -> {
                emitter.emitBoxed(in.receiver());
                emitter.emitBoxed(in.args().get(0));
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "ArraySupport",
                        "deepEquals",
                        "(Ljava/lang/Object;Ljava/lang/Object;)Z");
                c.stackKind = PrimitiveKind.BOOL;
            }
            case MISMATCH -> {
                boolean fastPrim = elemKind != PrimitiveKind.NONE && !elemKind.isHalfFloat();
                if (fastPrim) {
                    emitter.emitCheckedJavaReceiver(
                            in.receiver(),
                            op.receiverText(),
                            ln,
                            false,
                            castName,
                            "notAScope",
                            null);
                    emitter.emitCheckedJavaReceiver(
                            in.args().get(0), null, ln, false, castName, "notAScope", null);
                    c.line(ln);
                    mv.invokestatic(
                            RUNTIME + "ArraySupport", "mismatch", "(" + castName + castName + ")I");
                } else {
                    emitter.emitBoxed(in.receiver());
                    emitter.emitBoxed(in.args().get(0));
                    c.line(ln);
                    mv.invokestatic(
                            RUNTIME + "ArraySupport",
                            "mismatchAny",
                            "(Ljava/lang/Object;Ljava/lang/Object;)I");
                }
                c.stackKind = PrimitiveKind.INT;
            }
            case HASH_CODE -> {
                emitter.emitBoxed(in.receiver());
                c.line(ln);
                mv.invokestatic(RUNTIME + "ArraySupport", "deepHashCode", "(Ljava/lang/Object;)I");
                c.stackKind = PrimitiveKind.INT;
            }
            case TO_STRING -> {
                emitter.emitBoxed(in.receiver());
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "ArraySupport",
                        "deepToString",
                        "(Ljava/lang/Object;)Ljava/lang/String;");
                c.stackKind = PrimitiveKind.NONE;
            }
        }
        if (valueNeeded) {
            emitter.calls.finishCallCheck(in.meta());
        }
    }

    private static void emitNewArray(
            JvmCodeWriter mv, PrimitiveKind elemKind, String componentInternalName) {
        if (elemKind == PrimitiveKind.FLOAT16) {
            mv.invokestatic(RUNTIME + "ArraySupport", "newFloat16Array", "(I)[L" + FLOAT16 + ";");
        } else if (elemKind == PrimitiveKind.BFLOAT16) {
            mv.invokestatic(RUNTIME + "ArraySupport", "newBFloat16Array", "(I)[L" + BFLOAT16 + ";");
        } else if (elemKind.isPrimitive()) {
            mv.newarray(jvmTypeKind(elemKind));
        } else {
            mv.anewarray(componentInternalName);
        }
    }

    private static void pushPrimitiveClass(JvmCodeWriter mv, PrimitiveKind elemKind) {
        String wrapper =
                switch (elemKind) {
                    case BYTE -> "java/lang/Byte";
                    case SHORT -> "java/lang/Short";
                    case INT -> "java/lang/Integer";
                    case LONG -> "java/lang/Long";
                    case FLOAT -> "java/lang/Float";
                    case DOUBLE -> "java/lang/Double";
                    case BOOL -> "java/lang/Boolean";
                    case CHAR -> "java/lang/Character";
                    case FLOAT16, BFLOAT16, NONE -> throw new IllegalStateException();
                };
        mv.getstatic(wrapper, "TYPE", "Ljava/lang/Class;");
    }

    private static Opcode aloadInsn(PrimitiveKind elemKind) {
        return switch (elemKind) {
            case BYTE, BOOL -> Opcode.BALOAD;
            case SHORT -> Opcode.SALOAD;
            case INT -> Opcode.IALOAD;
            case LONG -> Opcode.LALOAD;
            case FLOAT -> Opcode.FALOAD;
            case DOUBLE -> Opcode.DALOAD;
            case CHAR -> Opcode.CALOAD;
            case FLOAT16, BFLOAT16, NONE -> Opcode.AALOAD;
        };
    }

    private static Opcode astoreInsn(PrimitiveKind elemKind) {
        return switch (elemKind) {
            case BYTE, BOOL -> Opcode.BASTORE;
            case SHORT -> Opcode.SASTORE;
            case INT -> Opcode.IASTORE;
            case LONG -> Opcode.LASTORE;
            case FLOAT -> Opcode.FASTORE;
            case DOUBLE -> Opcode.DASTORE;
            case CHAR -> Opcode.CASTORE;
            case FLOAT16, BFLOAT16, NONE -> Opcode.AASTORE;
        };
    }

    private void emitModuleExportGet(HirExpr.FieldGet g, HirFieldTarget.ModuleExport me) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        emitter.emitBoxed(g.receiver());
        mv.checkcast(RUNTIME + "Module");
        ConstantPool.pushInt(mv, me.target().index());
        c.line(g.meta().line());
        mv.invokevirtual(RUNTIME + "Module", "exportAt", "(I)Ljava/lang/Object;");
        c.stackKind = PrimitiveKind.NONE;
        checkSelectorType(g.meta());
    }

    private void emitDynamicSelect(HirExpr.FieldGet s, HirFieldTarget.DynamicMember dm) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = s.meta().line();
        if (dm.safe()) {
            JvmLabel nonNull = new JvmLabel();
            JvmLabel end = new JvmLabel();
            emitter.emitBoxed(s.receiver());
            mv.dup();
            mv.ifnonnull(nonNull);
            mv.pop();
            mv.aconst_null();
            mv.goto_(end);
            mv.labelBinding(nonNull);
            selectReceiverMember(ln, dm.receiverText(), dm.memberName());
            if (s.meta().checkedType() != null) {
                c.line(ln);
                emitter.controlOps.checkType(s.meta().checkedType());
            }
            mv.labelBinding(end);
            c.line(ln);
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        emitter.emitBoxed(s.receiver());
        if (!dm.safe() && dm.staticFieldSlotIndex() >= 0) {
            emitter.emitRequireNonNullOnStack(s.receiver(), dm.receiverText(), ln, "notAScope");
            mv.checkcast("org/babblelang/runtime/jvm/BabbleType");
            mv.ldc(dm.staticFieldSlotIndex());
            mv.invokevirtual(
                    "org/babblelang/runtime/jvm/BabbleType",
                    "staticFieldRaw",
                    "(I)Ljava/lang/Object;");
        } else {
            selectReceiverMember(ln, dm.receiverText(), dm.memberName());
        }
        c.stackKind = PrimitiveKind.NONE;
        checkSelectorType(s.meta());
    }

    void checkSelectorType(ExprMeta meta) {
        MethodEmitContext c = ctx();
        String checked = meta.checkedType();
        if (checked != null) {
            emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
            c.line(meta.line());
            emitter.controlOps.checkType(checked);
        }
    }

    void selectReceiverMember(int lineNumber, String text, String name) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        c.line(lineNumber);
        if (text.length() <= ConstantPool.MAX_STRING_CONSTANT) {
            mv.invokedynamic(
                    "select",
                    "(Ljava/lang/Object;)Ljava/lang/Object;",
                    SELECT_BOOTSTRAP,
                    name,
                    text);
        } else {
            mv.ldc(name);
            ConstantPool.pushString(mv, text);
            mv.invokestatic(
                    RUNTIME + "Members",
                    "select",
                    "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;");
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    void loadThisAs(HirExpr thisExpr, ClassGen gen) {
        MethodEmitContext c = ctx();
        emitter.emitBoxed(thisExpr);
        if (!isAlreadyKnownThisClass(thisExpr, gen, c)) {
            c.mv.checkcast(gen.name);
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    private static boolean isAlreadyKnownThisClass(
            HirExpr thisExpr, ClassGen gen, MethodEmitContext c) {
        HirExpr u =
                thisExpr instanceof HirExpr.Annotation a
                                && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Narrow
                        ? a.operand()
                        : thisExpr;
        int expectedSlot = -1;
        if (c.methodClass == gen && c.thizLocal == 0) {
            expectedSlot = 0;
        } else if (c.constructorClass == gen && c.typedThisLocal == 0) {
            expectedSlot = 0;
        }
        if (expectedSlot < 0) {
            return false;
        }
        if (u instanceof HirExpr.ThisRef tr) {
            return tr.var() != null
                    && !tr.var().cell()
                    && Integer.valueOf(expectedSlot).equals(c.slots.get(tr.var().id()));
        }
        if (u instanceof HirExpr.VarRead vr) {
            HirVar v = vr.var();
            return v != null
                    && !v.cell()
                    && Integer.valueOf(expectedSlot).equals(c.slots.get(v.id()));
        }
        return false;
    }
}
