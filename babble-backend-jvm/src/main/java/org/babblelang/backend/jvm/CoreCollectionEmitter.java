package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.babblelang.backend.jvm.MethodEntryEmitter.callArgNames;
import static org.objectweb.asm.Opcodes.*;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.objectweb.asm.MethodVisitor;

/**
 * Bytecode emission for core collection constructors ({@code list}, {@code set}, {@code sortedset},
 * {@code map}, {@code sortedmap}, {@code entry}, and {@code *$reuse} variants).
 */
final class CoreCollectionEmitter {
    private static final String CORE_COLLECTIONS = RUNTIME + "CoreCollections";
    private static final String TUPLE = RUNTIME + "Tuple";
    private static final String SORTED_SET_FROM_DESC =
            "(Ljava/lang/Iterable;Ljava/lang/Object;L"
                    + RUNTIME
                    + "ScriptRuntime;)Ljava/util/SortedSet;";
    private static final String SORTED_MAP_FROM_DESC =
            "(Ljava/util/Map;Ljava/lang/Object;L"
                    + RUNTIME
                    + "ScriptRuntime;)Ljava/util/SortedMap;";

    private final HirEmitter emitter;
    private final CallEmitter calls;

    CoreCollectionEmitter(HirEmitter emitter, CallEmitter calls) {
        this.emitter = emitter;
        this.calls = calls;
    }

    void emitCoreCollectionCall(HirExpr.CoreCollectionCall c) {
        MethodEmitContext mc = emitter.ctx;
        MethodVisitor mv = mc.mv;
        String kind = c.collectionKind();
        List<HirCallArg> params = c.args();
        int count = params.size();
        String n0 = count > 0 ? params.get(0).name() : null;
        String n1 = count > 1 ? params.get(1).name() : null;
        mc.line(c.meta().line());

        if ("tuple".equals(kind)) {
            emitTupleCreate(mv, params);
        } else if ("entry".equals(kind) && count == 2) {
            int keyIdx = "value".equals(n0) && "key".equals(n1) ? 1 : 0;
            emitter.emitBoxed(params.get(keyIdx).value());
            emitter.emitBoxed(params.get(1 - keyIdx).value());
            invokeCore(mv, "entry", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/util/Map$Entry;");
        } else if (!"entry".equals(kind) && count == 0) {
            emitEmpty(mv, kind);
        } else if (!"entry".equals(kind) && count == 1 && "capacity".equals(n0)) {
            emitter.emitAs(params.get(0).value(), PrimitiveKind.INT);
            switch (kind) {
                case "list" -> invokeCore(mv, "listCapacity", "(I)Ljava/util/List;");
                case "set" -> invokeCore(mv, "setCapacity", "(I)Ljava/util/Set;");
                case "map" -> invokeCore(mv, "mapCapacity", "(I)Ljava/util/Map;");
                default -> throw new IllegalStateException("capacity not supported for " + kind);
            }
        } else if (!"entry".equals(kind) && count == 1 && "comparator".equals(n0)) {
            emitter.emitBoxed(params.get(0).value());
            mv.visitVarInsn(ALOAD, mc.rtLocal);
            boolean isSet = "sortedset".equals(kind);
            invokeCore(
                    mv,
                    isSet ? "sortedSetComparator" : "sortedMapComparator",
                    "(Ljava/lang/Object;L"
                            + RUNTIME
                            + "ScriptRuntime;)"
                            + (isSet ? "Ljava/util/SortedSet;" : "Ljava/util/SortedMap;"));
        } else if (!"entry".equals(kind) && count == 1 && "from".equals(n0)) {
            emitFrom(mc, mv, kind, params.get(0).value());
        } else if (!"entry".equals(kind)
                && count == 2
                && (("from".equals(n0) && "comparator".equals(n1))
                        || ("comparator".equals(n0) && "from".equals(n1)))) {
            int fromIdx = "from".equals(n0) ? 0 : 1;
            emitter.emitBoxed(params.get(fromIdx).value());
            boolean isMap = "sortedmap".equals(kind);
            mv.visitTypeInsn(CHECKCAST, isMap ? "java/util/Map" : "java/lang/Iterable");
            emitter.emitBoxed(params.get(1 - fromIdx).value());
            mv.visitVarInsn(ALOAD, mc.rtLocal);
            invokeCore(
                    mv,
                    isMap ? "sortedMapFrom" : "sortedSetFrom",
                    isMap ? SORTED_MAP_FROM_DESC : SORTED_SET_FROM_DESC);
        } else if (n0 == null && !"entry".equals(kind)) {
            calls.emitArgumentsArray(params);
            switch (kind) {
                case "list" -> invokeCore(mv, "listOf", "([Ljava/lang/Object;)Ljava/util/List;");
                case "set" -> invokeCore(mv, "setOf", "([Ljava/lang/Object;)Ljava/util/Set;");
                case "sortedset" ->
                        invokeCore(mv, "sortedSetOf", "([Ljava/lang/Object;)Ljava/util/SortedSet;");
                case "map" -> invokeCore(mv, "mapOf", "([Ljava/lang/Object;)Ljava/util/Map;");
                case "sortedmap" ->
                        invokeCore(mv, "sortedMapOf", "([Ljava/lang/Object;)Ljava/util/SortedMap;");
                default -> throw new IllegalStateException("Unknown core collection: " + kind);
            }
        } else {
            mv.visitLdcInsn(kind);
            calls.emitArgumentsArray(params);
            String[] names = callArgNames(params);
            if (names != null) {
                emitter.getStringArray(names);
            } else {
                mv.visitInsn(ACONST_NULL);
            }
            mv.visitVarInsn(ALOAD, mc.rtLocal);
            invokeCore(
                    mv,
                    "construct",
                    "(Ljava/lang/String;[Ljava/lang/Object;[Ljava/lang/String;L"
                            + RUNTIME
                            + "ScriptRuntime;)Ljava/lang/Object;");
        }
        mc.stackKind = PrimitiveKind.NONE;
        calls.finishCallCheck(c.meta());
    }

    private void emitTupleCreate(MethodVisitor mv, List<HirCallArg> params) {
        if (params.isEmpty()) {
            mv.visitFieldInsn(GETSTATIC, TUPLE, "EMPTY", "L" + TUPLE + ";");
            return;
        }
        boolean anySpread = false;
        for (HirCallArg a : params) {
            if (a.spread()) {
                anySpread = true;
                break;
            }
        }
        calls.emitArgumentsArray(params);
        if (!anySpread) {
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    TUPLE,
                    "ofTrusted",
                    "([Ljava/lang/Object;)L" + TUPLE + ";",
                    false);
        } else {
            ConstantPool.pushInt(mv, params.size());
            mv.visitIntInsn(NEWARRAY, T_BOOLEAN);
            for (int i = 0; i < params.size(); i++) {
                mv.visitInsn(DUP);
                ConstantPool.pushInt(mv, i);
                mv.visitInsn(params.get(i).spread() ? ICONST_1 : ICONST_0);
                mv.visitInsn(BASTORE);
            }
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    TUPLE,
                    "ofParts",
                    "([Ljava/lang/Object;[Z)L" + TUPLE + ";",
                    false);
        }
    }

    void emitCoreMethodCall(HirExpr.CoreMethodCall c) {
        if (!"tuple".equals(c.coreKind())) {
            throw new IllegalStateException(
                    "CoreMethodCall is only emitted for tuple on JVM: "
                            + c.coreKind()
                            + "."
                            + c.memberName());
        }
        MethodEmitContext mc = emitter.ctx;
        MethodVisitor mv = mc.mv;
        emitter.emitBoxed(c.receiver());
        mv.visitTypeInsn(CHECKCAST, TUPLE);
        mc.line(c.meta().line());
        switch (c.memberName()) {
            case "size" -> {
                mv.visitMethodInsn(INVOKEVIRTUAL, TUPLE, "size", "()I", false);
                mc.stackKind = PrimitiveKind.INT;
            }
            case "get" -> {
                emitter.emitAs(c.args().get(0), PrimitiveKind.INT);
                mc.line(c.meta().line());
                mv.visitMethodInsn(INVOKEVIRTUAL, TUPLE, "get", "(I)Ljava/lang/Object;", false);
                mc.stackKind = PrimitiveKind.NONE;
            }
            case "iterator" -> {
                mv.visitMethodInsn(
                        INVOKEVIRTUAL, TUPLE, "iterator", "()Ljava/util/Iterator;", false);
                mc.stackKind = PrimitiveKind.NONE;
            }
            case "equals" -> {
                emitter.emitBoxed(c.args().get(0));
                mc.line(c.meta().line());
                mv.visitMethodInsn(INVOKEVIRTUAL, TUPLE, "equals", "(Ljava/lang/Object;)Z", false);
                mc.stackKind = PrimitiveKind.BOOL;
            }
            case "hashCode" -> {
                mv.visitMethodInsn(INVOKEVIRTUAL, TUPLE, "hashCode", "()I", false);
                mc.stackKind = PrimitiveKind.INT;
            }
            case "toString" -> {
                mv.visitMethodInsn(INVOKEVIRTUAL, TUPLE, "toString", "()Ljava/lang/String;", false);
                mc.stackKind = PrimitiveKind.NONE;
            }
            case "compareTo" -> {
                emitter.emitBoxed(c.args().get(0));
                mv.visitTypeInsn(CHECKCAST, TUPLE);
                mc.line(c.meta().line());
                mv.visitMethodInsn(INVOKEVIRTUAL, TUPLE, "compareTo", "(L" + TUPLE + ";)I", false);
                mc.stackKind = PrimitiveKind.INT;
            }
            default ->
                    throw new IllegalStateException("Unsupported tuple method: " + c.memberName());
        }
        calls.finishCallCheck(c.meta());
    }

    private static void emitEmpty(MethodVisitor mv, String kind) {
        switch (kind) {
            case "list" -> emitNoArgNew(mv, "java/util/ArrayList");
            case "set" -> emitNoArgNew(mv, "java/util/LinkedHashSet");
            case "map" -> emitNoArgNew(mv, "java/util/LinkedHashMap");
            case "sortedset" -> invokeCore(mv, "sortedSetEmpty", "()Ljava/util/SortedSet;");
            case "sortedmap" -> invokeCore(mv, "sortedMapEmpty", "()Ljava/util/SortedMap;");
            default -> throw new IllegalStateException("Unknown core collection: " + kind);
        }
    }

    private void emitFrom(MethodEmitContext mc, MethodVisitor mv, String kind, HirExpr fromExpr) {
        emitter.emitBoxed(fromExpr);
        boolean isMap = "map".equals(kind) || "sortedmap".equals(kind) || "map$reuse".equals(kind);
        mv.visitTypeInsn(CHECKCAST, isMap ? "java/util/Map" : "java/lang/Iterable");
        switch (kind) {
            case "list" -> invokeCore(mv, "listFrom", "(Ljava/lang/Iterable;)Ljava/util/List;");
            case "list$reuse" ->
                    invokeCore(mv, "listReuseOrCopy", "(Ljava/lang/Iterable;)Ljava/util/List;");
            case "set" -> invokeCore(mv, "setFrom", "(Ljava/lang/Iterable;)Ljava/util/Set;");
            case "set$reuse" ->
                    invokeCore(mv, "setReuseOrCopy", "(Ljava/lang/Iterable;)Ljava/util/Set;");
            case "map" -> invokeCore(mv, "mapFrom", "(Ljava/util/Map;)Ljava/util/Map;");
            case "map$reuse" ->
                    invokeCore(mv, "mapReuseOrCopy", "(Ljava/util/Map;)Ljava/util/Map;");
            case "sortedset" -> {
                mv.visitInsn(ACONST_NULL);
                mv.visitVarInsn(ALOAD, mc.rtLocal);
                invokeCore(mv, "sortedSetFrom", SORTED_SET_FROM_DESC);
            }
            case "sortedmap" -> {
                mv.visitInsn(ACONST_NULL);
                mv.visitVarInsn(ALOAD, mc.rtLocal);
                invokeCore(mv, "sortedMapFrom", SORTED_MAP_FROM_DESC);
            }
            default -> throw new IllegalStateException("Unknown core collection: " + kind);
        }
    }

    private static void emitNoArgNew(MethodVisitor mv, String internalClass) {
        mv.visitTypeInsn(NEW, internalClass);
        mv.visitInsn(DUP);
        mv.visitMethodInsn(INVOKESPECIAL, internalClass, "<init>", "()V", false);
    }

    private static void invokeCore(MethodVisitor mv, String name, String desc) {
        mv.visitMethodInsn(INVOKESTATIC, CORE_COLLECTIONS, name, desc, false);
    }
}
