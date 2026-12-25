package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.hir.HirTryNormalize;
import org.babblelang.runtime.jvm.MatchSupport;

/**
 * JVM bytecode emission for {@link HirExpr.Match} ({@code BIP038-D10}): consecutive pure constant
 * runs lower to {@code TABLESWITCH}, {@code LOOKUPSWITCH}, AOT Java {@code enum} switch-maps, and
 * {@code String.hashCode()} lookup switches; general patterns lower to direct {@code INSTANCEOF},
 * primitive comparisons, zero-allocation range checks, and runtime helpers preserving strict
 * top-to-bottom evaluation order.
 */
final class MatchEmitter {
    private static final String MATCH_SUPPORT = RUNTIME + "MatchSupport";
    private static final String RANGE_CLASS = RUNTIME + "Range";

    private final HirEmitter emitter;

    MatchEmitter(HirEmitter emitter) {
        this.emitter = emitter;
    }

    private MethodEmitContext ctx() {
        return emitter.ctx;
    }

    void emitMatch(HirExpr.Match m) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        PrimitiveKind targetKind = m.meta().kind();
        PrimitiveKind scrutKind = m.scrutineeVar().primitiveKind();

        int ln = m.meta().line();
        c.line(ln);
        int scrutSlot = c.newLocal(scrutKind);
        c.slots.put(m.scrutineeVar().id(), scrutSlot);
        emitter.emitAs(m.scrutinee(), scrutKind);
        storeKindOn(mv, scrutKind, scrutSlot);

        JvmLabel endLabel = new JvmLabel();
        List<HirExpr.MatchArm> arms = m.arms();
        int i = 0;
        while (i < arms.size()) {
            org.babblelang.ir.hir.HirLoweringRules.MatchConstantRun run =
                    org.babblelang.ir.hir.HirLoweringRules.detectMatchConstantRun(
                            arms, i, scrutKind, false);
            if (run != null) {
                c.line(ln);
                emitConstantRun(run, arms, scrutSlot, scrutKind, targetKind, endLabel);
                i = run.endExclusive();
            } else {
                JvmLabel nextArm = new JvmLabel();
                emitGeneralArm(arms.get(i), scrutSlot, scrutKind, targetKind, nextArm, endLabel);
                mv.labelBinding(nextArm);
                i++;
            }
        }

        if (m.elseArm() != null) {
            HirExpr.MatchElse elseArm = m.elseArm();
            c.line(elseArm.line());
            if (elseArm.var() != null) {
                bindVarFromSlot(elseArm.var(), scrutSlot, scrutKind);
            }
            emitArmBody(elseArm.body(), elseArm.bodyWideningRank(), targetKind);
        } else {
            loadBoxed(scrutSlot, scrutKind);
            c.line(ln);
            mv.invokestatic(
                    MATCH_SUPPORT,
                    "noMatchingCase",
                    "(Ljava/lang/Object;)L" + RUNTIME + "BabbleException;");
            mv.athrow();
        }
        mv.labelBinding(endLabel);
        c.line(ln);
        c.stackKind = targetKind;
    }

    private void emitArmBody(HirExpr body, int wideningRank, PrimitiveKind targetKind) {
        MethodEmitContext c = ctx();
        if (wideningRank >= 0) {
            emitter.emitExpr(body);
            emitter.widenStackRank(wideningRank);
            emitter.convertStack(c.stackKind, targetKind);
        } else {
            emitter.emitAs(body, targetKind);
        }
    }

    private void emitGeneralArm(
            HirExpr.MatchArm arm,
            int scrutSlot,
            PrimitiveKind scrutKind,
            PrimitiveKind targetKind,
            JvmLabel failLabel,
            JvmLabel endLabel) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        c.line(arm.line());
        emitPatternTest(arm.pattern(), scrutSlot, scrutKind, failLabel);
        if (arm.guard() != null) {
            emitter.controlOps.emitCondition(arm.guard(), false, failLabel);
        }
        emitArmBody(arm.body(), arm.bodyWideningRank(), targetKind);
        mv.goto_(endLabel);
    }

    // ---------------------------------------------------------------- jump-table runs

    private void emitConstantRun(
            org.babblelang.ir.hir.HirLoweringRules.MatchConstantRun run,
            List<HirExpr.MatchArm> arms,
            int scrutSlot,
            PrimitiveKind scrutKind,
            PrimitiveKind targetKind,
            JvmLabel endLabel) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int armCount = run.endExclusive() - run.startInclusive();
        JvmLabel[] armLabels = new JvmLabel[armCount];
        for (int k = 0; k < armCount; k++) {
            armLabels[k] = new JvmLabel();
        }
        JvmLabel afterRun = new JvmLabel();

        switch (run.kind()) {
            case INT_OR_CHAR -> {
                loadKindOn(mv, scrutKind, scrutSlot);
                int count = run.intKeysToArm().size();
                int[] keys = new int[count];
                JvmLabel[] targets = new JvmLabel[count];
                int idx = 0;
                for (Map.Entry<Integer, Integer> e : run.intKeysToArm().entrySet()) {
                    keys[idx] = e.getKey();
                    targets[idx] = armLabels[e.getValue() - run.startInclusive()];
                    idx++;
                }
                emitIntSwitch(mv, keys, targets, afterRun);
            }
            case BABBLE_ENUM -> {
                String enumInternal = emitter.resolveEnumJvmName(run.babbleEnumTypeId());
                JvmLabel nullLabel =
                        run.nullArmIndex() >= 0
                                ? armLabels[run.nullArmIndex() - run.startInclusive()]
                                : afterRun;
                mv.aload(scrutSlot);
                mv.ifnull(nullLabel);
                mv.aload(scrutSlot);
                mv.instanceof_(enumInternal);
                mv.ifeq(afterRun);
                mv.aload(scrutSlot);
                mv.checkcast(enumInternal);
                mv.invokevirtual(enumInternal, "ordinal", "()I");
                int count = run.intKeysToArm().size();
                int[] keys = new int[count];
                JvmLabel[] targets = new JvmLabel[count];
                int idx = 0;
                for (Map.Entry<Integer, Integer> e : run.intKeysToArm().entrySet()) {
                    keys[idx] = e.getKey();
                    targets[idx] = armLabels[e.getValue() - run.startInclusive()];
                    idx++;
                }
                emitIntSwitch(mv, keys, targets, afterRun);
            }
            case ENUM -> {
                String enumInternal = run.enumClass().getName().replace('.', '/');
                JvmLabel nullLabel =
                        run.nullArmIndex() >= 0
                                ? armLabels[run.nullArmIndex() - run.startInclusive()]
                                : afterRun;
                mv.aload(scrutSlot);
                mv.ifnull(nullLabel);
                mv.aload(scrutSlot);
                mv.instanceof_(enumInternal);
                mv.ifeq(afterRun);

                int n = run.stringOrEnumKeysToArm().size();
                String[] names = new String[n];
                JvmLabel[] denseTargets = new JvmLabel[n];
                int idx = 0;
                for (Map.Entry<String, Integer> e : run.stringOrEnumKeysToArm().entrySet()) {
                    names[idx] = e.getKey();
                    denseTargets[idx] = armLabels[e.getValue() - run.startInclusive()];
                    idx++;
                }
                emitter.constantPool.emitEnumSwitchMap(mv, run.enumClass(), names);
                mv.aload(scrutSlot);
                mv.checkcast(enumInternal);
                mv.invokevirtual(enumInternal, "ordinal", "()I");
                mv.insn(Opcode.IALOAD);
                mv.tableswitch(0, n - 1, afterRun, denseTargets);
            }
            case STRING -> {
                JvmLabel nullLabel =
                        run.nullArmIndex() >= 0
                                ? armLabels[run.nullArmIndex() - run.startInclusive()]
                                : afterRun;
                mv.aload(scrutSlot);
                mv.ifnull(nullLabel);
                if (!run.scrutineeGuaranteedString()) {
                    mv.aload(scrutSlot);
                    mv.instanceof_("java/lang/String");
                    mv.ifeq(afterRun);
                }
                TreeMap<Integer, List<Map.Entry<String, Integer>>> buckets = new TreeMap<>();
                for (Map.Entry<String, Integer> e : run.stringOrEnumKeysToArm().entrySet()) {
                    buckets.computeIfAbsent(e.getKey().hashCode(), h -> new ArrayList<>()).add(e);
                }
                int bCount = buckets.size();
                int[] hashes = new int[bCount];
                JvmLabel[] bucketLabels = new JvmLabel[bCount];
                List<List<Map.Entry<String, Integer>>> bucketEntries = new ArrayList<>(bCount);
                int idx = 0;
                for (Map.Entry<Integer, List<Map.Entry<String, Integer>>> b : buckets.entrySet()) {
                    hashes[idx] = b.getKey();
                    bucketLabels[idx] = new JvmLabel();
                    bucketEntries.add(b.getValue());
                    idx++;
                }
                mv.aload(scrutSlot);
                mv.checkcast("java/lang/String");
                mv.invokevirtual("java/lang/String", "hashCode", "()I");
                mv.lookupswitch(afterRun, hashes, bucketLabels);
                for (int b = 0; b < bCount; b++) {
                    mv.labelBinding(bucketLabels[b]);
                    for (Map.Entry<String, Integer> e : bucketEntries.get(b)) {
                        ConstantPool.pushString(mv, e.getKey());
                        mv.aload(scrutSlot);
                        mv.invokevirtual("java/lang/String", "equals", "(Ljava/lang/Object;)Z");
                        mv.ifne(armLabels[e.getValue() - run.startInclusive()]);
                    }
                    mv.goto_(afterRun);
                }
            }
        }

        for (int k = 0; k < armCount; k++) {
            HirExpr.MatchArm arm = arms.get(run.startInclusive() + k);
            mv.labelBinding(armLabels[k]);
            emitArmBody(arm.body(), arm.bodyWideningRank(), targetKind);
            mv.goto_(endLabel);
        }
        mv.labelBinding(afterRun);
    }

    static void emitIntSwitch(
            JvmCodeWriter mv, int[] sortedKeys, JvmLabel[] targets, JvmLabel defaultLabel) {
        int min = sortedKeys[0];
        int max = sortedKeys[sortedKeys.length - 1];
        long span = (long) max - (long) min + 1L;
        if (span <= 65536L && sortedKeys.length * 2L >= span) {
            JvmLabel[] dense = new JvmLabel[(int) span];
            java.util.Arrays.fill(dense, defaultLabel);
            for (int i = 0; i < sortedKeys.length; i++) {
                dense[sortedKeys[i] - min] = targets[i];
            }
            mv.tableswitch(min, max, defaultLabel, dense);
        } else {
            mv.lookupswitch(defaultLabel, sortedKeys, targets);
        }
    }

    // ---------------------------------------------------------------- pattern tests

    private void emitPatternTest(
            HirPattern pattern, int valSlot, PrimitiveKind valKind, JvmLabel failLabel) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        c.line(pattern.line());
        switch (pattern) {
            case HirPattern.Wildcard ignored -> {}
            case HirPattern.Const pc -> emitConstTest(pc, valSlot, valKind, failLabel);
            case HirPattern.BabbleEnumConst bec ->
                    emitBabbleEnumConstTest(bec, valSlot, valKind, failLabel);
            case HirPattern.ValueExpr ve ->
                    emitValueEqualityTest(ve.expr(), valSlot, valKind, false, failLabel);
            case HirPattern.TypeTest tt -> emitTypeTest(tt, valSlot, valKind, failLabel);
            case HirPattern.Bind b -> {
                if (b.inner() != null) {
                    emitPatternTest(b.inner(), valSlot, valKind, failLabel);
                }
                bindVarFromSlot(b.var(), valSlot, valKind);
            }
            case HirPattern.Or o -> {
                List<HirPattern> alts = o.alternatives();
                JvmLabel matched = new JvmLabel();
                for (int i = 0; i < alts.size() - 1; i++) {
                    JvmLabel nextAlt = new JvmLabel();
                    emitPatternTest(alts.get(i), valSlot, valKind, nextAlt);
                    mv.goto_(matched);
                    mv.labelBinding(nextAlt);
                }
                emitPatternTest(alts.get(alts.size() - 1), valSlot, valKind, failLabel);
                mv.labelBinding(matched);
            }
            case HirPattern.Relational rel -> emitRelationalTest(rel, valSlot, valKind, failLabel);
            case HirPattern.RangeTest rt -> emitRangeTest(rt, valSlot, valKind, failLabel);
            case HirPattern.Membership mp -> {
                if (HirTryNormalize.containsTryOrLoop(mp.container())) {
                    int contLocal = c.newLocal(PrimitiveKind.NONE);
                    emitter.emitBoxed(mp.container());
                    mv.astore(contLocal);
                    loadBoxed(valSlot, valKind);
                    mv.aload(contLocal);
                } else {
                    loadBoxed(valSlot, valKind);
                    emitter.emitBoxed(mp.container());
                }
                c.line(mp.line());
                mv.invokestatic(
                        MATCH_SUPPORT, "inContainer", "(Ljava/lang/Object;Ljava/lang/Object;)Z");
                mv.ifeq(failLabel);
            }
            case HirPattern.RecordDestructure rd ->
                    emitRecordDestructure(rd, valSlot, valKind, failLabel);
            case HirPattern.SequenceDestructure sd ->
                    emitSequenceDestructure(sd, valSlot, valKind, failLabel);
        }
    }

    private void emitRecordDestructure(
            HirPattern.RecordDestructure rd,
            int valSlot,
            PrimitiveKind valKind,
            JvmLabel failLabel) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = rd.line();
        emitTypeTest(rd.typeTest(), valSlot, valKind, failLabel);
        if (!rd.isJavaRecord()) {
            String jvmName = rd.babbleJvmName();
            ClassGen gen = rd.babbleClassId() >= 0 ? emitter.classGen(rd.babbleClassId()) : null;
            if (gen != null) {
                jvmName = gen.name;
            }
            if (jvmName != null) {
                int recSlot = c.newLocal();
                loadBoxed(valSlot, valKind);
                mv.checkcast(jvmName);
                mv.astore(recSlot);
                for (int i = 0; i < rd.fieldPatterns().size(); i++) {
                    String fn = rd.fieldNames().get(i);
                    PrimitiveKind fk = rd.fieldKinds().get(i);
                    String fDesc =
                            gen != null
                                    ? gen.fieldDescriptor(gen.shape.memberIndex(fn))
                                    : emitter.nominalTypes.resolveDescriptor(
                                            rd.fieldNominalDescriptor(i, fk));
                    int fSlot = c.newLocal(fk);
                    mv.aload(recSlot);
                    c.line(ln);
                    mv.getfield(jvmName, fn, fDesc);
                    storeKindOn(mv, fk, fSlot);
                    emitPatternTest(rd.fieldPatterns().get(i), fSlot, fk, failLabel);
                }
                return;
            }
            for (int i = 0; i < rd.fieldPatterns().size(); i++) {
                String fn = rd.fieldNames().get(i);
                int fSlot = c.newLocal();
                loadBoxed(valSlot, valKind);
                mv.ldc(fn);
                mv.ldc(fn);
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "Members",
                        "select",
                        "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;");
                mv.astore(fSlot);
                emitPatternTest(rd.fieldPatterns().get(i), fSlot, PrimitiveKind.NONE, failLabel);
            }
            return;
        }
        String recInternal = internalName(rd.javaRecordClass());
        int recSlot = c.newLocal();
        loadBoxed(valSlot, valKind);
        mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
        mv.checkcast(recInternal);
        mv.astore(recSlot);
        for (int i = 0; i < rd.fieldPatterns().size(); i++) {
            java.lang.reflect.Method acc = rd.javaAccessors().get(i);
            PrimitiveKind fk = rd.fieldKinds().get(i);
            int fSlot = c.newLocal(fk);
            mv.aload(recSlot);
            c.line(ln);
            mv.invokevirtual(recInternal, acc.getName(), methodDescriptor(acc));
            if (!fk.isPrimitive()) {
                mv.invokestatic(VALUES, "fromJava", "(Ljava/lang/Object;)Ljava/lang/Object;");
            }
            storeKindOn(mv, fk, fSlot);
            emitPatternTest(rd.fieldPatterns().get(i), fSlot, fk, failLabel);
        }
    }

    private void emitSequenceDestructure(
            HirPattern.SequenceDestructure sd,
            int valSlot,
            PrimitiveKind valKind,
            JvmLabel failLabel) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = sd.line();
        if (sd.typeTest() != null) {
            emitTypeTest(sd.typeTest(), valSlot, valKind, failLabel);
        } else if (sd.isTuple()) {
            loadBoxed(valSlot, valKind);
            mv.instanceof_(RUNTIME + "Tuple");
            mv.ifeq(failLabel);
        } else if (sd.isArray()) {
            loadBoxed(valSlot, valKind);
            c.line(ln);
            mv.invokestatic(RUNTIME + "ArraySupport", "isArray", "(Ljava/lang/Object;)Z");
            mv.ifeq(failLabel);
        }
        int fixed = sd.elemPatterns().size();
        if (sd.isTuple()) {
            String tupleCls = RUNTIME + "Tuple";
            int tupSlot = c.newLocal();
            loadBoxed(valSlot, valKind);
            mv.checkcast(tupleCls);
            mv.astore(tupSlot);

            mv.aload(tupSlot);
            c.line(ln);
            mv.invokevirtual(tupleCls, "size", "()I");
            ConstantPool.pushInt(mv, fixed);
            mv.branch(sd.hasRest() ? Opcode.IF_ICMPLT : Opcode.IF_ICMPNE, failLabel);

            for (int i = 0; i < fixed; i++) {
                int eSlot = c.newLocal();
                mv.aload(tupSlot);
                ConstantPool.pushInt(mv, i);
                c.line(ln);
                mv.invokevirtual(tupleCls, "get", "(I)Ljava/lang/Object;");
                mv.astore(eSlot);
                emitPatternTest(sd.elemPatterns().get(i), eSlot, PrimitiveKind.NONE, failLabel);
            }
            if (sd.restVar() != null) {
                int tailSlot = c.newLocal();
                mv.aload(tupSlot);
                ConstantPool.pushInt(mv, fixed);
                c.line(ln);
                mv.invokevirtual(tupleCls, "slice", "(I)L" + tupleCls + ";");
                mv.astore(tailSlot);
                bindVarFromSlot(sd.restVar(), tailSlot, PrimitiveKind.NONE);
            }
            return;
        }
        if (!sd.isArray()) {
            int listSlot = c.newLocal();
            loadBoxed(valSlot, valKind);
            mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
            mv.checkcast("java/util/List");
            mv.astore(listSlot);

            mv.aload(listSlot);
            c.line(ln);
            mv.invokeinterface("java/util/List", "size", "()I");
            ConstantPool.pushInt(mv, fixed);
            mv.branch(sd.hasRest() ? Opcode.IF_ICMPLT : Opcode.IF_ICMPNE, failLabel);

            for (int i = 0; i < fixed; i++) {
                int eSlot = c.newLocal();
                mv.aload(listSlot);
                ConstantPool.pushInt(mv, i);
                c.line(ln);
                mv.invokeinterface("java/util/List", "get", "(I)Ljava/lang/Object;");
                mv.astore(eSlot);
                emitPatternTest(sd.elemPatterns().get(i), eSlot, PrimitiveKind.NONE, failLabel);
            }
            if (sd.restVar() != null) {
                int tailSlot = c.newLocal();
                mv.aload(listSlot);
                ConstantPool.pushInt(mv, fixed);
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "CoreCollections",
                        "listSlice",
                        "(Ljava/util/List;I)Ljava/util/List;");
                mv.astore(tailSlot);
                bindVarFromSlot(sd.restVar(), tailSlot, PrimitiveKind.NONE);
            }
            return;
        }
        int arrSlot = c.newLocal();
        loadBoxed(valSlot, valKind);
        mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
        Class<?> arrCls = sd.arrayClass();
        PrimitiveKind ek = sd.elemKind();
        if (arrCls != null) {
            String arrInternal = internalName(arrCls);
            mv.checkcast(arrInternal);
            mv.astore(arrSlot);

            mv.aload(arrSlot);
            mv.arraylength();
            ConstantPool.pushInt(mv, fixed);
            mv.branch(sd.hasRest() ? Opcode.IF_ICMPLT : Opcode.IF_ICMPNE, failLabel);

            Opcode loadOp = arrayLoadOpcode(ek);
            for (int i = 0; i < fixed; i++) {
                int eSlot = c.newLocal(ek);
                mv.aload(arrSlot);
                ConstantPool.pushInt(mv, i);
                mv.insn(loadOp);
                if (ek.isHalfFloat()) {
                    unboxOn(mv, ek);
                }
                storeKindOn(mv, ek, eSlot);
                emitPatternTest(sd.elemPatterns().get(i), eSlot, ek, failLabel);
            }
        } else {
            mv.astore(arrSlot);
            mv.aload(arrSlot);
            c.line(ln);
            mv.invokestatic(RUNTIME + "ArraySupport", "size", "(Ljava/lang/Object;)I");
            ConstantPool.pushInt(mv, fixed);
            mv.branch(sd.hasRest() ? Opcode.IF_ICMPLT : Opcode.IF_ICMPNE, failLabel);

            for (int i = 0; i < fixed; i++) {
                int eSlot = c.newLocal();
                mv.aload(arrSlot);
                ConstantPool.pushInt(mv, i);
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "ArraySupport", "get", "(Ljava/lang/Object;I)Ljava/lang/Object;");
                mv.astore(eSlot);
                emitPatternTest(sd.elemPatterns().get(i), eSlot, PrimitiveKind.NONE, failLabel);
            }
        }
        if (sd.restVar() != null) {
            int tailSlot = c.newLocal();
            mv.aload(arrSlot);
            ConstantPool.pushInt(mv, fixed);
            c.line(ln);
            mv.invokestatic(
                    RUNTIME + "ArraySupport", "slice", "(Ljava/lang/Object;I)Ljava/lang/Object;");
            mv.astore(tailSlot);
            bindVarFromSlot(sd.restVar(), tailSlot, PrimitiveKind.NONE);
        }
    }

    private static Opcode arrayLoadOpcode(PrimitiveKind ek) {
        return switch (ek) {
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

    private void emitBabbleEnumConstTest(
            HirPattern.BabbleEnumConst bec,
            int valSlot,
            PrimitiveKind valKind,
            JvmLabel failLabel) {
        JvmCodeWriter mv = ctx().mv;
        if (valKind.isPrimitive()) {
            mv.goto_(failLabel);
            return;
        }
        String enumInternal = emitter.resolveEnumJvmName(bec.typeId());
        mv.aload(valSlot);
        mv.getstatic(enumInternal, bec.constantName(), "L" + enumInternal + ";");
        mv.if_acmpne(failLabel);
    }

    private void emitConstTest(
            HirPattern.Const pc, int valSlot, PrimitiveKind valKind, JvmLabel failLabel) {
        JvmCodeWriter mv = ctx().mv;
        if (pc.isNull()) {
            if (valKind.isPrimitive()) {
                mv.goto_(failLabel);
            } else {
                mv.aload(valSlot);
                mv.ifnonnull(failLabel);
            }
            return;
        }
        if (pc.isEnum()) {
            String enumInternal = pc.enumClass().getName().replace('.', '/');
            loadBoxed(valSlot, valKind);
            mv.getstatic(enumInternal, pc.enumConstantName(), "L" + enumInternal + ";");
            mv.if_acmpne(failLabel);
            return;
        }
        Object v = pc.value();
        if (v instanceof Boolean b && valKind == PrimitiveKind.BOOL) {
            mv.iload(valSlot);
            mv.branch(b ? Opcode.IFEQ : Opcode.IFNE, failLabel);
            return;
        }
        if (v instanceof Character ch && valKind == PrimitiveKind.CHAR) {
            mv.iload(valSlot);
            ConstantPool.pushInt(mv, ch);
            mv.if_icmpne(failLabel);
            return;
        }
        if (v instanceof Number n && isNumericKind(valKind)) {
            PrimitiveKind ck = pc.kind();
            if (isNumericKind(ck)) {
                PrimitiveKind common = promoteNumeric(valKind, ck);
                loadKindAs(valSlot, valKind, common);
                pushNumericConst(mv, n, common);
                emitPrimNotEqualJump(mv, common, failLabel);
                return;
            }
        }
        if (v instanceof String s) {
            ConstantPool.pushString(mv, s);
            loadBoxed(valSlot, valKind);
            mv.invokevirtual("java/lang/String", "equals", "(Ljava/lang/Object;)Z");
            mv.ifeq(failLabel);
            return;
        }
        loadBoxed(valSlot, valKind);
        pushBoxedConst(mv, v);
        mv.invokestatic(
                RUNTIME + "Operators",
                "structuralEqual",
                "(Ljava/lang/Object;Ljava/lang/Object;)Z");
        mv.ifeq(failLabel);
    }

    private void emitValueEqualityTest(
            HirExpr rhs, int valSlot, PrimitiveKind valKind, boolean invert, JvmLabel failLabel) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        PrimitiveKind rk = rhs.meta().kind();
        boolean rhsHasTry = HirTryNormalize.containsTryOrLoop(rhs);
        if (valKind == PrimitiveKind.BOOL && rk == PrimitiveKind.BOOL) {
            if (rhsHasTry) {
                int tmp = c.newLocal(PrimitiveKind.BOOL);
                emitter.emitAs(rhs, PrimitiveKind.BOOL);
                mv.istore(tmp);
                mv.iload(valSlot);
                mv.iload(tmp);
            } else {
                mv.iload(valSlot);
                emitter.emitAs(rhs, PrimitiveKind.BOOL);
            }
            mv.branch(invert ? Opcode.IF_ICMPEQ : Opcode.IF_ICMPNE, failLabel);
            return;
        }
        if (valKind == PrimitiveKind.CHAR && rk == PrimitiveKind.CHAR) {
            if (rhsHasTry) {
                int tmp = c.newLocal(PrimitiveKind.CHAR);
                emitter.emitAs(rhs, PrimitiveKind.CHAR);
                mv.istore(tmp);
                mv.iload(valSlot);
                mv.iload(tmp);
            } else {
                mv.iload(valSlot);
                emitter.emitAs(rhs, PrimitiveKind.CHAR);
            }
            mv.branch(invert ? Opcode.IF_ICMPEQ : Opcode.IF_ICMPNE, failLabel);
            return;
        }
        if (isNumericKind(valKind) && isNumericKind(rk)) {
            PrimitiveKind common = promoteNumeric(valKind, rk);
            if (rhsHasTry) {
                int tmp = c.newLocal(common);
                emitter.emitAs(rhs, common);
                storeKindOn(mv, common, tmp);
                loadKindAs(valSlot, valKind, common);
                loadKindOn(mv, common, tmp);
            } else {
                loadKindAs(valSlot, valKind, common);
                emitter.emitAs(rhs, common);
            }
            if (!invert) {
                emitPrimNotEqualJump(mv, common, failLabel);
            } else {
                emitPrimEqualJump(mv, common, failLabel);
            }
            return;
        }
        if (rhsHasTry) {
            int tmp = c.newLocal(PrimitiveKind.NONE);
            emitter.emitBoxed(rhs);
            mv.astore(tmp);
            loadBoxed(valSlot, valKind);
            mv.aload(tmp);
        } else {
            loadBoxed(valSlot, valKind);
            emitter.emitBoxed(rhs);
        }
        mv.invokestatic(
                RUNTIME + "Operators",
                "structuralEqual",
                "(Ljava/lang/Object;Ljava/lang/Object;)Z");
        mv.branch(invert ? Opcode.IFNE : Opcode.IFEQ, failLabel);
    }

    private void emitRelationalTest(
            HirPattern.Relational rel, int valSlot, PrimitiveKind valKind, JvmLabel failLabel) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        HirExpr.BinaryOp op = rel.op();
        if (op == HirExpr.BinaryOp.EQ || op == HirExpr.BinaryOp.NEQ) {
            emitValueEqualityTest(
                    rel.rhs(), valSlot, valKind, op == HirExpr.BinaryOp.NEQ, failLabel);
            return;
        }
        PrimitiveKind rk = rel.rhs().meta().kind();
        boolean rhsHasTry = HirTryNormalize.containsTryOrLoop(rel.rhs());
        if (valKind == PrimitiveKind.CHAR && rk == PrimitiveKind.CHAR) {
            if (rhsHasTry) {
                int tmp = c.newLocal(PrimitiveKind.CHAR);
                emitter.emitAs(rel.rhs(), PrimitiveKind.CHAR);
                mv.istore(tmp);
                mv.iload(valSlot);
                mv.iload(tmp);
            } else {
                mv.iload(valSlot);
                emitter.emitAs(rel.rhs(), PrimitiveKind.CHAR);
            }
            mv.branch(invertedIntCompareOpcode(op), failLabel);
            return;
        }
        if (isNumericKind(valKind) && isNumericKind(rk)) {
            PrimitiveKind common = promoteNumeric(valKind, rk);
            if (rhsHasTry) {
                int tmp = c.newLocal(common);
                emitter.emitAs(rel.rhs(), common);
                storeKindOn(mv, common, tmp);
                loadKindAs(valSlot, valKind, common);
                loadKindOn(mv, common, tmp);
            } else {
                loadKindAs(valSlot, valKind, common);
                emitter.emitAs(rel.rhs(), common);
            }
            emitPrimOrderingFailJump(mv, common, op, failLabel);
            return;
        }
        if (rhsHasTry) {
            int tmp = c.newLocal(PrimitiveKind.NONE);
            emitter.emitBoxed(rel.rhs());
            mv.astore(tmp);
            loadBoxed(valSlot, valKind);
            mv.aload(tmp);
        } else {
            loadBoxed(valSlot, valKind);
            emitter.emitBoxed(rel.rhs());
        }
        int opCode =
                switch (op) {
                    case LT -> MatchSupport.OP_LT;
                    case LTE -> MatchSupport.OP_LTE;
                    case GT -> MatchSupport.OP_GT;
                    case GTE -> MatchSupport.OP_GTE;
                    default -> throw new IllegalStateException("Unexpected relational op: " + op);
                };
        ConstantPool.pushInt(mv, opCode);
        c.line(rel.line());
        mv.invokestatic(MATCH_SUPPORT, "relational", "(Ljava/lang/Object;Ljava/lang/Object;I)Z");
        mv.ifeq(failLabel);
    }

    private void emitRangeTest(
            HirPattern.RangeTest rt, int valSlot, PrimitiveKind valKind, JvmLabel failLabel) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        if (rt.isEnum()) {
            String enumInternal = emitter.resolveEnumJvmName(rt.enumTypeId());
            int loLocal = c.newLocal(PrimitiveKind.INT);
            int hiLocal = c.newLocal(PrimitiveKind.INT);
            emitter.emitBoxed(rt.lo());
            mv.checkcast("java/lang/Enum");
            mv.invokevirtual("java/lang/Enum", "ordinal", "()I");
            mv.istore(loLocal);
            emitter.emitBoxed(rt.hi());
            mv.checkcast("java/lang/Enum");
            mv.invokevirtual("java/lang/Enum", "ordinal", "()I");
            mv.istore(hiLocal);
            int stepLocal = -1;
            if (rt.step() != null) {
                stepLocal = c.newLocal(PrimitiveKind.INT);
                emitter.emitAs(rt.step(), PrimitiveKind.INT);
                c.line(rt.line());
                mv.invokestatic(RANGE_CLASS, "validateStep", "(I)I", true);
                mv.istore(stepLocal);
            }
            if (valKind.isPrimitive()) {
                mv.goto_(failLabel);
                return;
            }
            mv.aload(valSlot);
            mv.instanceof_(enumInternal);
            mv.ifeq(failLabel);
            int ordLocal = c.newLocal(PrimitiveKind.INT);
            mv.aload(valSlot);
            mv.checkcast(enumInternal);
            mv.invokevirtual(enumInternal, "ordinal", "()I");
            mv.istore(ordLocal);
            mv.iload(ordLocal);
            mv.iload(loLocal);
            mv.if_icmplt(failLabel);
            mv.iload(ordLocal);
            mv.iload(hiLocal);
            mv.branch(rt.inclusive() ? Opcode.IF_ICMPGT : Opcode.IF_ICMPGE, failLabel);
            if (stepLocal >= 0) {
                mv.iload(ordLocal);
                mv.iload(loLocal);
                mv.insn(Opcode.ISUB);
                mv.iload(stepLocal);
                mv.insn(Opcode.IREM);
                mv.ifne(failLabel);
            }
            return;
        }
        PrimitiveKind ek = rt.elemKind();
        if (valKind.isPrimitive() && ek.isPrimitive() && ek != PrimitiveKind.BOOL) {
            PrimitiveKind cmpKind =
                    ek == PrimitiveKind.CHAR ? PrimitiveKind.CHAR : promoteNumeric(valKind, ek);
            int loLocal = c.newLocal(cmpKind);
            int hiLocal = c.newLocal(cmpKind);
            emitter.emitAs(rt.lo(), cmpKind);
            storeKindOn(mv, cmpKind, loLocal);
            emitter.emitAs(rt.hi(), cmpKind);
            storeKindOn(mv, cmpKind, hiLocal);

            int stepLocal = -1;
            PrimitiveKind stepKind =
                    cmpKind == PrimitiveKind.LONG ? PrimitiveKind.LONG : PrimitiveKind.INT;
            if (rt.step() != null) {
                stepLocal = c.newLocal(stepKind);
                emitter.emitAs(rt.step(), stepKind);
                c.line(rt.line());
                if (stepKind == PrimitiveKind.LONG) {
                    mv.invokestatic(RANGE_CLASS, "validateStep", "(J)J", true);
                    mv.lstore(stepLocal);
                } else {
                    mv.invokestatic(RANGE_CLASS, "validateStep", "(I)I", true);
                    mv.istore(stepLocal);
                }
            }

            // val >= lo
            loadKindAs(valSlot, valKind, cmpKind);
            loadKindOn(mv, cmpKind, loLocal);
            emitRangeOrderingFailJump(mv, cmpKind, HirExpr.BinaryOp.GTE, failLabel);

            // val <= hi (or < hi)
            loadKindAs(valSlot, valKind, cmpKind);
            loadKindOn(mv, cmpKind, hiLocal);
            emitRangeOrderingFailJump(
                    mv,
                    cmpKind,
                    rt.inclusive() ? HirExpr.BinaryOp.LTE : HirExpr.BinaryOp.LT,
                    failLabel);

            if (stepLocal >= 0) {
                if (stepKind == PrimitiveKind.LONG) {
                    loadKindAs(valSlot, valKind, PrimitiveKind.LONG);
                    mv.lload(loLocal);
                    mv.insn(Opcode.LSUB);
                    mv.lload(stepLocal);
                    mv.invokestatic("java/lang/Long", "remainderUnsigned", "(JJ)J");
                    mv.lconst_0();
                    mv.insn(Opcode.LCMP);
                    mv.ifne(failLabel);
                } else {
                    loadKindAs(valSlot, valKind, PrimitiveKind.LONG);
                    loadKindOn(mv, cmpKind, loLocal);
                    mv.insn(Opcode.I2L);
                    mv.insn(Opcode.LSUB);
                    mv.iload(stepLocal);
                    mv.insn(Opcode.I2L);
                    mv.insn(Opcode.LREM);
                    mv.lconst_0();
                    mv.insn(Opcode.LCMP);
                    mv.ifne(failLabel);
                }
            }
            return;
        }
        if (HirTryNormalize.containsTryOrLoop(rt.lo())
                || HirTryNormalize.containsTryOrLoop(rt.hi())
                || (rt.step() != null && HirTryNormalize.containsTryOrLoop(rt.step()))) {
            int loLocal = c.newLocal(PrimitiveKind.NONE);
            int hiLocal = c.newLocal(PrimitiveKind.NONE);
            emitter.emitBoxed(rt.lo());
            mv.astore(loLocal);
            emitter.emitBoxed(rt.hi());
            mv.astore(hiLocal);
            int stepLocal = -1;
            if (rt.step() != null) {
                stepLocal = c.newLocal(PrimitiveKind.NONE);
                emitter.emitBoxed(rt.step());
                mv.astore(stepLocal);
            }
            loadBoxed(valSlot, valKind);
            mv.aload(loLocal);
            mv.aload(hiLocal);
            mv.insn(rt.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
            if (stepLocal >= 0) {
                mv.aload(stepLocal);
            } else {
                mv.aconst_null();
            }
        } else {
            loadBoxed(valSlot, valKind);
            emitter.emitBoxed(rt.lo());
            emitter.emitBoxed(rt.hi());
            mv.insn(rt.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
            if (rt.step() != null) {
                emitter.emitBoxed(rt.step());
            } else {
                mv.aconst_null();
            }
        }
        c.line(rt.line());
        mv.invokestatic(
                MATCH_SUPPORT,
                "rangeMatch",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;ZLjava/lang/Object;)Z");
        mv.ifeq(failLabel);
    }

    private void emitTypeTest(
            HirPattern.TypeTest tt, int valSlot, PrimitiveKind valKind, JvmLabel failLabel) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = tt.line();
        loadBoxed(valSlot, valKind);
        if (tt.builtin() != null) {
            mv.ldc(tt.builtin());
            c.line(ln);
            mv.invokestatic(
                    RUNTIME + "Values",
                    "isBuiltin",
                    "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
            mv.getstatic("java/lang/Boolean", "TRUE", "Ljava/lang/Boolean;");
            mv.if_acmpne(failLabel);
            return;
        }
        String targetJvm = emitter.controlOps.resolveIsTargetJvm(tt.target());
        if (targetJvm != null) {
            if (tt.target().jvmInternalName() != null) {
                mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
            }
            c.line(ln);
            mv.instanceof_(targetJvm);
            mv.ifeq(failLabel);
            return;
        }
        if (!tt.intersectionTargets().isEmpty()) {
            List<String> jvms = new ArrayList<>(tt.intersectionTargets().size());
            boolean unwrap = false;
            for (LoweringTargets.IsTarget target : tt.intersectionTargets()) {
                String jvm = emitter.controlOps.resolveIsTargetJvm(target);
                if (jvm == null) {
                    jvms.clear();
                    break;
                }
                if (target.jvmInternalName() != null) {
                    unwrap = true;
                }
                jvms.add(jvm);
            }
            if (!jvms.isEmpty()) {
                if (unwrap) {
                    mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
                }
                c.line(ln);
                for (int k = 0; k < jvms.size() - 1; k++) {
                    mv.dup();
                    mv.instanceof_(jvms.get(k));
                    JvmLabel ok = new JvmLabel();
                    mv.ifne(ok);
                    mv.pop();
                    mv.goto_(failLabel);
                    mv.labelBinding(ok);
                }
                mv.instanceof_(jvms.get(jvms.size() - 1));
                mv.ifeq(failLabel);
                return;
            }
        }
        if (tt.descriptor() == null) {
            mv.pop();
            return;
        }
        ConstantPool.pushString(mv, tt.descriptor());
        c.line(ln);
        mv.invokestatic(RUNTIME + "Types", "matches", "(Ljava/lang/Object;Ljava/lang/String;)Z");
        mv.ifeq(failLabel);
    }

    // ---------------------------------------------------------------- local binding & primitive
    // helpers

    private void bindVarFromSlot(HirVar var, int valSlot, PrimitiveKind valKind) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        PrimitiveKind vk = var.primitiveKind();
        if (!c.slots.containsKey(var.id())) {
            int slot = c.newLocal(var.cell() ? PrimitiveKind.NONE : vk);
            c.slots.put(var.id(), slot);
        }
        loadKindOn(mv, valKind, valSlot);
        c.stackKind = valKind;
        emitter.convertStack(valKind, vk, var.flagSet());
        emitter.initVariable(var, vk);
    }

    private void loadBoxed(int slot, PrimitiveKind kind) {
        MethodEmitContext c = ctx();
        loadKindOn(c.mv, kind, slot);
        c.stackKind = kind;
        emitter.convertStack(kind, PrimitiveKind.NONE);
    }

    private void loadKindAs(int slot, PrimitiveKind from, PrimitiveKind to) {
        MethodEmitContext c = ctx();
        loadKindOn(c.mv, from, slot);
        c.stackKind = from;
        emitter.convertStack(from, to);
    }

    private static PrimitiveKind promoteNumeric(PrimitiveKind a, PrimitiveKind b) {
        return PrimitiveKind.promoteNumeric(a, b);
    }

    private static void pushNumericConst(JvmCodeWriter mv, Number n, PrimitiveKind kind) {
        switch (kind) {
            case BYTE, SHORT, INT -> ConstantPool.pushInt(mv, n.intValue());
            case LONG -> mv.ldc(n.longValue());
            case FLOAT16 ->
                    ConstantPool.pushInt(
                            mv,
                            n instanceof org.babblelang.runtime.jvm.Float16 f16
                                    ? f16.rawBits()
                                    : org.babblelang.runtime.jvm.Float16.fromDoubleBits(
                                            n.doubleValue()));
            case BFLOAT16 ->
                    ConstantPool.pushInt(
                            mv,
                            n instanceof org.babblelang.runtime.jvm.BFloat16 bf16
                                    ? bf16.rawBits()
                                    : org.babblelang.runtime.jvm.BFloat16.fromDoubleBits(
                                            n.doubleValue()));
            case FLOAT -> mv.ldc(n.floatValue());
            case DOUBLE -> mv.ldc(n.doubleValue());
            default -> throw new IllegalStateException("Not numeric: " + kind);
        }
    }

    private static void pushBoxedConst(JvmCodeWriter mv, Object v) {
        switch (v) {
            case null -> mv.aconst_null();
            case Boolean b ->
                    mv.getstatic("java/lang/Boolean", b ? "TRUE" : "FALSE", "Ljava/lang/Boolean;");
            case Byte b -> {
                ConstantPool.pushInt(mv, b);
                mv.invokestatic("java/lang/Byte", "valueOf", "(B)Ljava/lang/Byte;");
            }
            case Short s -> {
                ConstantPool.pushInt(mv, s);
                mv.invokestatic("java/lang/Short", "valueOf", "(S)Ljava/lang/Short;");
            }
            case Integer i -> {
                ConstantPool.pushInt(mv, i);
                mv.invokestatic("java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;");
            }
            case Long l -> {
                mv.ldc(l);
                mv.invokestatic("java/lang/Long", "valueOf", "(J)Ljava/lang/Long;");
            }
            case org.babblelang.runtime.jvm.Float16 f16 -> {
                ConstantPool.pushInt(mv, f16.rawBits());
                mv.invokestatic(FLOAT16, "fromBits", "(S)L" + FLOAT16 + ";");
            }
            case org.babblelang.runtime.jvm.BFloat16 bf16 -> {
                ConstantPool.pushInt(mv, bf16.rawBits());
                mv.invokestatic(BFLOAT16, "fromBits", "(S)L" + BFLOAT16 + ";");
            }
            case Float f -> {
                mv.ldc(f);
                mv.invokestatic("java/lang/Float", "valueOf", "(F)Ljava/lang/Float;");
            }
            case Double d -> {
                mv.ldc(d);
                mv.invokestatic("java/lang/Double", "valueOf", "(D)Ljava/lang/Double;");
            }
            case Character ch -> {
                ConstantPool.pushInt(mv, ch);
                mv.invokestatic("java/lang/Character", "valueOf", "(C)Ljava/lang/Character;");
            }
            case String s -> ConstantPool.pushString(mv, s);
            default -> throw new IllegalStateException("Unexpected constant: " + v);
        }
    }

    private static void emitPrimNotEqualJump(
            JvmCodeWriter mv, PrimitiveKind kind, JvmLabel failLabel) {
        switch (kind) {
            case BYTE, SHORT, INT, BOOL, CHAR -> mv.if_icmpne(failLabel);
            case LONG -> {
                mv.insn(Opcode.LCMP);
                mv.ifne(failLabel);
            }
            case FLOAT16 -> {
                mv.invokestatic(FLOAT16, "compareBits", "(SS)I");
                mv.ifne(failLabel);
            }
            case BFLOAT16 -> {
                mv.invokestatic(BFLOAT16, "compareBits", "(SS)I");
                mv.ifne(failLabel);
            }
            case FLOAT -> {
                mv.invokestatic("java/lang/Float", "compare", "(FF)I");
                mv.ifne(failLabel);
            }
            case DOUBLE -> {
                mv.invokestatic("java/lang/Double", "compare", "(DD)I");
                mv.ifne(failLabel);
            }
            default -> throw new IllegalStateException();
        }
    }

    private static void emitPrimEqualJump(
            JvmCodeWriter mv, PrimitiveKind kind, JvmLabel failLabel) {
        switch (kind) {
            case BYTE, SHORT, INT, BOOL, CHAR -> mv.if_icmpeq(failLabel);
            case LONG -> {
                mv.insn(Opcode.LCMP);
                mv.ifeq(failLabel);
            }
            case FLOAT16 -> {
                mv.invokestatic(FLOAT16, "compareBits", "(SS)I");
                mv.ifeq(failLabel);
            }
            case BFLOAT16 -> {
                mv.invokestatic(BFLOAT16, "compareBits", "(SS)I");
                mv.ifeq(failLabel);
            }
            case FLOAT -> {
                mv.invokestatic("java/lang/Float", "compare", "(FF)I");
                mv.ifeq(failLabel);
            }
            case DOUBLE -> {
                mv.invokestatic("java/lang/Double", "compare", "(DD)I");
                mv.ifeq(failLabel);
            }
            default -> throw new IllegalStateException();
        }
    }

    /**
     * Range-pattern bound test using IEEE-754 comparisons for float/double (matching {@code
     * DoubleRange.contains}, {@code MatchSupport.inRange}, and {@code WasmMatchEmitter}: {@code
     * -0.0 == 0.0} and {@code NaN} never matches).
     */
    private static void emitRangeOrderingFailJump(
            JvmCodeWriter mv, PrimitiveKind kind, HirExpr.BinaryOp op, JvmLabel failLabel) {
        if (kind.isHalfFloat()) {
            String owner = kind == PrimitiveKind.FLOAT16 ? FLOAT16 : BFLOAT16;
            mv.invokestatic(owner, "toFloat", "(S)F");
            mv.insn(Opcode.SWAP);
            mv.invokestatic(owner, "toFloat", "(S)F");
            mv.insn(Opcode.SWAP);
            kind = PrimitiveKind.FLOAT;
        }
        if (kind == PrimitiveKind.FLOAT || kind == PrimitiveKind.DOUBLE) {
            boolean dbl = kind == PrimitiveKind.DOUBLE;
            switch (op) {
                case GTE -> {
                    mv.insn(dbl ? Opcode.DCMPL : Opcode.FCMPL);
                    mv.branch(Opcode.IFLT, failLabel);
                }
                case LTE -> {
                    mv.insn(dbl ? Opcode.DCMPG : Opcode.FCMPG);
                    mv.branch(Opcode.IFGT, failLabel);
                }
                case LT -> {
                    mv.insn(dbl ? Opcode.DCMPG : Opcode.FCMPG);
                    mv.branch(Opcode.IFGE, failLabel);
                }
                case GT -> {
                    mv.insn(dbl ? Opcode.DCMPL : Opcode.FCMPL);
                    mv.branch(Opcode.IFLE, failLabel);
                }
                default -> throw new IllegalStateException();
            }
            return;
        }
        emitPrimOrderingFailJump(mv, kind, op, failLabel);
    }

    private static void emitPrimOrderingFailJump(
            JvmCodeWriter mv, PrimitiveKind kind, HirExpr.BinaryOp op, JvmLabel failLabel) {
        switch (kind) {
            case BYTE, SHORT, INT, CHAR -> mv.branch(invertedIntCompareOpcode(op), failLabel);
            case LONG -> {
                mv.insn(Opcode.LCMP);
                mv.branch(invertedZeroCompareOpcode(op), failLabel);
            }
            case FLOAT16 -> {
                mv.invokestatic(FLOAT16, "compareBits", "(SS)I");
                mv.branch(invertedZeroCompareOpcode(op), failLabel);
            }
            case BFLOAT16 -> {
                mv.invokestatic(BFLOAT16, "compareBits", "(SS)I");
                mv.branch(invertedZeroCompareOpcode(op), failLabel);
            }
            case FLOAT -> {
                mv.invokestatic("java/lang/Float", "compare", "(FF)I");
                mv.branch(invertedZeroCompareOpcode(op), failLabel);
            }
            case DOUBLE -> {
                mv.invokestatic("java/lang/Double", "compare", "(DD)I");
                mv.branch(invertedZeroCompareOpcode(op), failLabel);
            }
            default -> throw new IllegalStateException();
        }
    }

    private static Opcode invertedIntCompareOpcode(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> Opcode.IF_ICMPGE;
            case LTE -> Opcode.IF_ICMPGT;
            case GT -> Opcode.IF_ICMPLE;
            case GTE -> Opcode.IF_ICMPLT;
            default -> throw new IllegalStateException();
        };
    }

    private static Opcode invertedZeroCompareOpcode(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> Opcode.IFGE;
            case LTE -> Opcode.IFGT;
            case GT -> Opcode.IFLE;
            case GTE -> Opcode.IFLT;
            default -> throw new IllegalStateException();
        };
    }
}
