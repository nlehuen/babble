package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.objectweb.asm.Opcodes.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

/**
 * Emits the top-level {@code run} entry point and its {@code run$N} chunks, flattening non-scope
 * top-level {@link HirExpr.Block}s ({@code BIP064-D5}) and handing off any cross-chunk synthetic
 * frame {@link HirVar}s across {@code MAX_NODES_PER_RUN_METHOD} boundaries.
 */
final class RunChunkEmitter {
    private static final int MAX_NODES_PER_RUN_METHOD = 500;
    private static final String RUN_SHARED_DESCRIPTOR =
            "(L" + SCRIPT_RUNTIME + ";L" + NAMESPACE + ";[Ljava/lang/Object;)Ljava/lang/Object;";

    private final HirEmitter emitter;

    RunChunkEmitter(HirEmitter emitter) {
        this.emitter = emitter;
    }

    void generateRun() {
        HirModule module = emitter.module;
        MethodEmitContext ctx = emitter.ctx;
        List<HirExpr> flatStatements = new ArrayList<>();
        List<HirVar> topLevelVars = new ArrayList<>();
        flattenTopLevelStatements(module.topLevelStatements(), flatStatements, topLevelVars);
        List<List<HirExpr>> chunks = splitStatements(flatStatements);

        emitter.beginMethod(
                emitter.classWriter, 0, ACC_STATIC, "run", RUN_DESCRIPTOR, 2, 0, 1, List.of());
        ctx.cacheNameReads = emitter.cacheNameReadsInBodies;
        ctx.line(module.startLine());
        ctx.mv.visitVarInsn(ALOAD, ctx.nsLocal);
        emitter.getStringArray(module.topLevelDeclaredNames());
        emitter.constantPool.emitBooleanArray(ctx.mv, module.topLevelDeclaredFinals());
        ctx.mv.visitMethodInsn(
                INVOKEVIRTUAL, NAMESPACE, "declare", "([Ljava/lang/String;[Z)V", false);

        if (chunks.size() == 1) {
            if (!topLevelVars.isEmpty()) {
                emitter.declareVariables(topLevelVars);
            }
            emitter.statements(chunks.get(0));
            emitter.convertStack(ctx.stackKind, PrimitiveKind.NONE);
            ctx.mv.visitInsn(ARETURN);
            ctx.finish();
            return;
        }

        int nChunks = chunks.size();
        Map<Integer, HirVar> topVarById = new LinkedHashMap<>();
        for (HirVar v : topLevelVars) {
            topVarById.put(v.id(), v);
        }
        List<Set<Integer>> usedInChunk = new ArrayList<>(nChunks);
        List<Set<Integer>> writtenInChunk = new ArrayList<>(nChunks);
        for (int i = 0; i < nChunks; i++) {
            Set<Integer> used = new HashSet<>();
            Set<Integer> written = new HashSet<>();
            if (!topVarById.isEmpty()) {
                for (HirExpr stmt : chunks.get(i)) {
                    scanTopChunkVars(stmt, module, topVarById, used, written);
                }
            }
            usedInChunk.add(used);
            writtenInChunk.add(written);
        }
        List<HirVar> sharedVars = new ArrayList<>();
        Map<Integer, Integer> sharedIndexById = new HashMap<>();
        List<List<HirVar>> singleChunkVars = new ArrayList<>(nChunks);
        for (int i = 0; i < nChunks; i++) {
            singleChunkVars.add(new ArrayList<>());
        }
        for (HirVar v : topVarById.values()) {
            int count = 0;
            int soleChunk = -1;
            for (int i = 0; i < nChunks; i++) {
                if (usedInChunk.get(i).contains(v.id())) {
                    count++;
                    soleChunk = i;
                }
            }
            if (count >= 2) {
                sharedIndexById.put(v.id(), sharedVars.size());
                sharedVars.add(v);
            } else if (count == 1) {
                singleChunkVars.get(soleChunk).add(v);
            }
        }

        int sharedLocal = -1;
        if (!sharedVars.isEmpty()) {
            sharedLocal = ctx.newLocal();
            ConstantPool.pushInt(ctx.mv, sharedVars.size());
            ctx.mv.visitTypeInsn(ANEWARRAY, OBJECT);
            for (int s = 0; s < sharedVars.size(); s++) {
                HirVar sv = sharedVars.get(s);
                ctx.mv.visitInsn(DUP);
                ConstantPool.pushInt(ctx.mv, s);
                if (sv.cell()) {
                    String cc = cellClass(sv.primitiveKind());
                    ctx.mv.visitMethodInsn(INVOKESTATIC, cc, "undefined", "()L" + cc + ";", false);
                } else {
                    ctx.mv.visitFieldInsn(
                            GETSTATIC,
                            RUNTIME + "Undefined",
                            "UNDEFINED",
                            "L" + RUNTIME + "Undefined;");
                }
                ctx.mv.visitInsn(AASTORE);
            }
            ctx.mv.visitVarInsn(ASTORE, sharedLocal);
        }

        String chunkDesc = sharedVars.isEmpty() ? RUN_DESCRIPTOR : RUN_SHARED_DESCRIPTOR;
        for (int i = 0; i < nChunks; i++) {
            ctx.mv.visitVarInsn(ALOAD, 0);
            ctx.mv.visitVarInsn(ALOAD, 1);
            if (sharedLocal >= 0) {
                ctx.mv.visitVarInsn(ALOAD, sharedLocal);
            }
            ctx.mv.visitMethodInsn(INVOKESTATIC, emitter.className, "run$" + i, chunkDesc, false);
            ctx.mv.visitInsn(i == nChunks - 1 ? ARETURN : POP);
        }
        ctx.finish();

        Set<Integer> writtenSoFar = new HashSet<>();
        for (int i = 0; i < nChunks; i++) {
            int firstFree = sharedVars.isEmpty() ? 2 : 3;
            emitter.beginMethod(
                    emitter.classWriter,
                    0,
                    ACC_PRIVATE | ACC_STATIC,
                    "run$" + i,
                    chunkDesc,
                    firstFree,
                    0,
                    1,
                    List.of());
            ctx.cacheNameReads = emitter.cacheNameReadsInBodies;
            if (!singleChunkVars.get(i).isEmpty()) {
                emitter.declareVariables(singleChunkVars.get(i));
            }
            emitSharedRunPrologue(sharedVars, usedInChunk.get(i), writtenSoFar);
            emitter.statements(chunks.get(i));
            emitter.convertStack(ctx.stackKind, PrimitiveKind.NONE);
            emitSharedRunEpilogue(sharedVars, sharedIndexById, i, usedInChunk, writtenInChunk);
            ctx.mv.visitInsn(ARETURN);
            ctx.finish();
            writtenSoFar.addAll(writtenInChunk.get(i));
        }
    }

    private static void flattenTopLevelStatements(
            List<HirExpr> stmts, List<HirExpr> outStmts, List<HirVar> outVars) {
        for (HirExpr stmt : stmts) {
            if (stmt instanceof HirExpr.Block b
                    && !b.opensNamespaceScope()
                    && !b.statements().isEmpty()
                    && b.innerWideningRank() < 0
                    && b.meta().wideningRank() < 0
                    && b.meta().checkedType() == null) {
                outVars.addAll(b.declaredVars());
                flattenTopLevelStatements(b.statements(), outStmts, outVars);
            } else {
                outStmts.add(stmt);
            }
        }
    }

    private static void scanTopChunkVars(
            HirExpr expr,
            HirModule module,
            Map<Integer, HirVar> topVarById,
            Set<Integer> used,
            Set<Integer> written) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.VarRead vr -> {
                if (topVarById.containsKey(vr.var().id())) {
                    used.add(vr.var().id());
                }
            }
            case HirExpr.VarAssign va -> {
                if (topVarById.containsKey(va.var().id())) {
                    used.add(va.var().id());
                    written.add(va.var().id());
                }
            }
            case HirExpr.Def d -> {
                if (d.var() != null && topVarById.containsKey(d.var().id())) {
                    used.add(d.var().id());
                    written.add(d.var().id());
                }
            }
            case HirExpr.For f -> {
                if (f.loopVar() != null && topVarById.containsKey(f.loopVar().id())) {
                    used.add(f.loopVar().id());
                    written.add(f.loopVar().id());
                }
            }
            case HirExpr.Try t -> {
                for (HirExpr.HirCatch cc : t.catches()) {
                    if (cc.var() != null && topVarById.containsKey(cc.var().id())) {
                        used.add(cc.var().id());
                        written.add(cc.var().id());
                    }
                }
            }
            case HirExpr.FunctionRef fr -> {
                HirFunction fn = module.function(fr.functionId());
                if (fn != null) {
                    for (HirVar cv : fn.capturedVars()) {
                        if (topVarById.containsKey(cv.id())) {
                            used.add(cv.id());
                        }
                    }
                }
                return;
            }
            case HirExpr.ClassExpr ce -> {
                HirClass cls = module.clazz(ce.classId());
                if (cls != null) {
                    for (HirVar cv : cls.capturedVars()) {
                        if (topVarById.containsKey(cv.id())) {
                            used.add(cv.id());
                        }
                    }
                }
                return;
            }
            default -> {}
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanTopChunkVars(child, module, topVarById, used, written);
                    return child;
                });
    }

    private void emitSharedRunPrologue(
            List<HirVar> sharedVars, Set<Integer> usedHere, Set<Integer> writtenSoFar) {
        if (sharedVars.isEmpty()) {
            return;
        }
        MethodEmitContext ctx = emitter.ctx;
        MethodVisitor mv = ctx.mv;
        for (int s = 0; s < sharedVars.size(); s++) {
            HirVar sv = sharedVars.get(s);
            if (!usedHere.contains(sv.id())) {
                continue;
            }
            PrimitiveKind vk = sv.primitiveKind();
            int slot = ctx.newLocal(sv.cell() ? PrimitiveKind.NONE : vk);
            ctx.slots.put(sv.id(), slot);
            int defSlot = -1;
            if (!sv.cell() && vk.isPrimitive() && sv.mayBeUndefined() && !sv.definitelyDefined()) {
                defSlot = ctx.newLocal(PrimitiveKind.BOOL);
                ctx.definedSlots.put(sv.id(), defSlot);
            }
            if (sv.cell()) {
                mv.visitVarInsn(ALOAD, 2);
                ConstantPool.pushInt(mv, s);
                mv.visitInsn(AALOAD);
                mv.visitTypeInsn(CHECKCAST, cellClass(vk));
                mv.visitVarInsn(ASTORE, slot);
            } else if (writtenSoFar.contains(sv.id())) {
                mv.visitVarInsn(ALOAD, 2);
                ConstantPool.pushInt(mv, s);
                mv.visitInsn(AALOAD);
                if (!vk.isPrimitive()) {
                    mv.visitVarInsn(ASTORE, slot);
                } else if (defSlot < 0) {
                    unboxOn(mv, vk);
                    storeKindOn(mv, vk, slot);
                } else {
                    Label isUndef = new Label();
                    Label done = new Label();
                    mv.visitInsn(DUP);
                    mv.visitFieldInsn(
                            GETSTATIC,
                            RUNTIME + "Undefined",
                            "UNDEFINED",
                            "L" + RUNTIME + "Undefined;");
                    mv.visitJumpInsn(IF_ACMPEQ, isUndef);
                    unboxOn(mv, vk);
                    storeKindOn(mv, vk, slot);
                    mv.visitInsn(ICONST_1);
                    mv.visitVarInsn(ISTORE, defSlot);
                    mv.visitJumpInsn(GOTO, done);
                    mv.visitLabel(isUndef);
                    mv.visitInsn(POP);
                    emitDefaultValueOn(mv, vk);
                    storeKindOn(mv, vk, slot);
                    mv.visitInsn(ICONST_0);
                    mv.visitVarInsn(ISTORE, defSlot);
                    mv.visitLabel(done);
                }
            } else {
                if (defSlot >= 0) {
                    mv.visitInsn(ICONST_0);
                    mv.visitVarInsn(ISTORE, defSlot);
                }
                if (vk.isPrimitive()) {
                    emitDefaultValueOn(mv, vk);
                    storeKindOn(mv, vk, slot);
                } else {
                    mv.visitFieldInsn(
                            GETSTATIC,
                            RUNTIME + "Undefined",
                            "UNDEFINED",
                            "L" + RUNTIME + "Undefined;");
                    mv.visitVarInsn(ASTORE, slot);
                }
            }
        }
    }

    private void emitSharedRunEpilogue(
            List<HirVar> sharedVars,
            Map<Integer, Integer> sharedIndexById,
            int chunkIdx,
            List<Set<Integer>> usedInChunk,
            List<Set<Integer>> writtenInChunk) {
        if (sharedVars.isEmpty()) {
            return;
        }
        List<HirVar> toPack = new ArrayList<>();
        for (HirVar sv : sharedVars) {
            if (sv.cell() || !writtenInChunk.get(chunkIdx).contains(sv.id())) {
                continue;
            }
            boolean liveLater = false;
            for (int j = chunkIdx + 1; j < usedInChunk.size(); j++) {
                if (usedInChunk.get(j).contains(sv.id())) {
                    liveLater = true;
                    break;
                }
            }
            if (liveLater) {
                toPack.add(sv);
            }
        }
        if (toPack.isEmpty()) {
            return;
        }
        MethodEmitContext ctx = emitter.ctx;
        MethodVisitor mv = ctx.mv;
        int retLocal = ctx.newLocal();
        mv.visitVarInsn(ASTORE, retLocal);
        for (HirVar sv : toPack) {
            int s = sharedIndexById.get(sv.id());
            PrimitiveKind vk = sv.primitiveKind();
            int slot = ctx.slots.get(sv.id());
            Integer defSlot = ctx.definedSlots.get(sv.id());
            mv.visitVarInsn(ALOAD, 2);
            ConstantPool.pushInt(mv, s);
            if (!vk.isPrimitive()) {
                mv.visitVarInsn(ALOAD, slot);
            } else if (defSlot == null) {
                loadKindOn(mv, vk, slot);
                boxOn(mv, vk);
            } else {
                Label defined = new Label();
                Label ready = new Label();
                mv.visitVarInsn(ILOAD, defSlot);
                mv.visitJumpInsn(IFNE, defined);
                mv.visitFieldInsn(
                        GETSTATIC,
                        RUNTIME + "Undefined",
                        "UNDEFINED",
                        "L" + RUNTIME + "Undefined;");
                mv.visitJumpInsn(GOTO, ready);
                mv.visitLabel(defined);
                loadKindOn(mv, vk, slot);
                boxOn(mv, vk);
                mv.visitLabel(ready);
            }
            mv.visitInsn(AASTORE);
        }
        mv.visitVarInsn(ALOAD, retLocal);
    }

    private static List<List<HirExpr>> splitStatements(List<HirExpr> statements) {
        List<List<HirExpr>> chunks = new ArrayList<>();
        List<HirExpr> chunk = new ArrayList<>();
        int size = 0;
        for (HirExpr statement : statements) {
            int statementSize = countNodes(statement);
            if (!chunk.isEmpty() && size + statementSize > MAX_NODES_PER_RUN_METHOD) {
                chunks.add(chunk);
                chunk = new ArrayList<>();
                size = 0;
            }
            chunk.add(statement);
            size += statementSize;
        }
        chunks.add(chunk);
        return chunks;
    }

    private static int countNodes(HirExpr expr) {
        if (expr == null) {
            return 0;
        }
        int[] total = {expr.isZeroCostWrapper() ? 0 : 1};
        switch (expr) {
            case HirExpr.ClassExpr ignored -> total[0] += 1;
            case HirExpr.InterfaceExpr ignored -> total[0] += 1;
            case HirExpr.For ignored -> total[0] += 1;
            case HirExpr.Match m -> total[0] += m.arms().size();
            case HirExpr.OverloadDispatch d -> total[0] += d.branches().size() * 2;
            case HirExpr.Try t -> {
                total[0] += 2 + t.catches().size() * 2;
                if (t.hasFinally()) {
                    int finallyCost = countList(t.finallyBody());
                    total[0] += (2 + t.catches().size()) * Math.max(1, finallyCost) - finallyCost;
                }
            }
            default -> {}
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    total[0] += countNodes(child);
                    return child;
                });
        return total[0];
    }

    private static int countList(List<HirExpr> list) {
        int sum = 0;
        for (HirExpr e : list) {
            sum += countNodes(e);
        }
        return sum;
    }
}
