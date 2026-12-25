package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.babblelang.backend.jvm.MethodEntryEmitter.callArgNames;

import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;

/**
 * Bytecode emission for core collection constructors ({@code list}, {@code set}, {@code sortedset},
 * {@code map}, {@code sortedmap}, {@code entry}, and {@code *$reuse} variants).
 */
final class CoreCollectionEmitter {
    private static final String CORE_COLLECTIONS = RUNTIME + "CoreCollections";
    private static final String TUPLE = RUNTIME + "Tuple";
    private static final String SORTED_SET_FROM_DESC =
            "(Ljava/lang/Iterable;Ljava/lang/Object;)Ljava/util/SortedSet;";
    private static final String SORTED_MAP_FROM_DESC =
            "(Ljava/util/Map;Ljava/lang/Object;)Ljava/util/SortedMap;";

    private final HirEmitter emitter;
    private final CallEmitter calls;

    CoreCollectionEmitter(HirEmitter emitter, CallEmitter calls) {
        this.emitter = emitter;
        this.calls = calls;
    }

    void emitCoreCollectionCall(HirExpr.Call c, HirCallTarget.CoreCollection t) {
        MethodEmitContext mc = emitter.ctx;
        JvmCodeWriter mv = mc.mv;
        String kind = t.collectionKind();
        List<HirCallArg> params = c.args();
        int count = params.size();
        String n0 = count > 0 ? params.get(0).name() : null;
        String n1 = count > 1 ? params.get(1).name() : null;
        mc.line(c.meta().line());

        if ("tuple".equals(kind)) {
            emitTupleCreate(mv, params);
        } else if (("map$fill0".equals(kind) || "map$fill1".equals(kind)) && count == 3) {
            emitter.emitBoxed(params.get(0).value());
            emitter.emitBoxed(params.get(1).value());
            emitter.emitBoxed(params.get(2).value());
            invokeCore(
                    mv,
                    "map$fill1".equals(kind) ? "mapGetOrFill1" : "mapGetOrFill0",
                    "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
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
            boolean isSet = "sortedset".equals(kind);
            invokeCore(
                    mv,
                    isSet ? "sortedSetComparator" : "sortedMapComparator",
                    "(Ljava/lang/Object;)"
                            + (isSet ? "Ljava/util/SortedSet;" : "Ljava/util/SortedMap;"));
        } else if (!"entry".equals(kind) && count == 1 && "from".equals(n0)) {
            emitFrom(mv, kind, params.get(0).value());
        } else if (!"entry".equals(kind)
                && count == 2
                && (("from".equals(n0) && "comparator".equals(n1))
                        || ("comparator".equals(n0) && "from".equals(n1)))) {
            int fromIdx = "from".equals(n0) ? 0 : 1;
            emitter.emitBoxed(params.get(fromIdx).value());
            boolean isMap = "sortedmap".equals(kind);
            mv.checkcast(isMap ? "java/util/Map" : "java/lang/Iterable");
            emitter.emitBoxed(params.get(1 - fromIdx).value());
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
            mv.ldc(kind);
            calls.emitArgumentsArray(params);
            String[] names = callArgNames(params);
            if (names != null) {
                emitter.getStringArray(names);
            } else {
                mv.aconst_null();
            }
            invokeCore(
                    mv,
                    "construct",
                    "(Ljava/lang/String;[Ljava/lang/Object;[Ljava/lang/String;)Ljava/lang/Object;");
        }
        mc.stackKind = PrimitiveKind.NONE;
        calls.finishCallCheck(c.meta());
    }

    private void emitTupleCreate(JvmCodeWriter mv, List<HirCallArg> params) {
        if (params.isEmpty()) {
            mv.getstatic(TUPLE, "EMPTY", "L" + TUPLE + ";");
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
            mv.invokestatic(TUPLE, "ofTrusted", "([Ljava/lang/Object;)L" + TUPLE + ";");
        } else {
            ConstantPool.pushInt(mv, params.size());
            mv.newarray(TypeKind.BOOLEAN);
            for (int i = 0; i < params.size(); i++) {
                mv.dup();
                ConstantPool.pushInt(mv, i);
                mv.insn(params.get(i).spread() ? Opcode.ICONST_1 : Opcode.ICONST_0);
                mv.bastore();
            }
            mv.invokestatic(TUPLE, "ofParts", "([Ljava/lang/Object;[Z)L" + TUPLE + ";");
        }
    }

    void emitCoreMethodCall(HirExpr.Call c, HirCallTarget.CoreMethod t) {
        if (!"tuple".equals(t.coreKind())) {
            throw new IllegalStateException(
                    "CoreMethod is only emitted for tuple on JVM: "
                            + t.coreKind()
                            + "."
                            + t.memberName());
        }
        MethodEmitContext mc = emitter.ctx;
        JvmCodeWriter mv = mc.mv;
        emitter.emitBoxed(c.receiver());
        mv.checkcast(TUPLE);
        mc.line(c.meta().line());
        switch (t.memberName()) {
            case "size" -> {
                mv.invokevirtual(TUPLE, "size", "()I");
                mc.stackKind = PrimitiveKind.INT;
            }
            case "get" -> {
                emitter.emitAs(c.argExpr(0), PrimitiveKind.INT);
                mc.line(c.meta().line());
                mv.invokevirtual(TUPLE, "get", "(I)Ljava/lang/Object;");
                mc.stackKind = PrimitiveKind.NONE;
            }
            case "iterator" -> {
                mv.invokevirtual(TUPLE, "iterator", "()Ljava/util/Iterator;");
                mc.stackKind = PrimitiveKind.NONE;
            }
            case "equals" -> {
                emitter.emitBoxed(c.argExpr(0));
                mc.line(c.meta().line());
                mv.invokevirtual(TUPLE, "equals", "(Ljava/lang/Object;)Z");
                mc.stackKind = PrimitiveKind.BOOL;
            }
            case "hashCode" -> {
                mv.invokevirtual(TUPLE, "hashCode", "()I");
                mc.stackKind = PrimitiveKind.INT;
            }
            case "toString" -> {
                mv.invokevirtual(TUPLE, "toString", "()Ljava/lang/String;");
                mc.stackKind = PrimitiveKind.NONE;
            }
            case "compareTo" -> {
                emitter.emitBoxed(c.argExpr(0));
                mv.checkcast(TUPLE);
                mc.line(c.meta().line());
                mv.invokevirtual(TUPLE, "compareTo", "(L" + TUPLE + ";)I");
                mc.stackKind = PrimitiveKind.INT;
            }
            default ->
                    throw new IllegalStateException("Unsupported tuple method: " + t.memberName());
        }
        calls.finishCallCheck(c.meta());
    }

    private static void emitEmpty(JvmCodeWriter mv, String kind) {
        switch (kind) {
            case "list" -> emitNoArgNew(mv, "java/util/ArrayList");
            case "set" -> emitNoArgNew(mv, "java/util/LinkedHashSet");
            case "map" -> emitNoArgNew(mv, "java/util/LinkedHashMap");
            case "sortedset" -> invokeCore(mv, "sortedSetEmpty", "()Ljava/util/SortedSet;");
            case "sortedmap" -> invokeCore(mv, "sortedMapEmpty", "()Ljava/util/SortedMap;");
            default -> throw new IllegalStateException("Unknown core collection: " + kind);
        }
    }

    private void emitFrom(JvmCodeWriter mv, String kind, HirExpr fromExpr) {
        emitter.emitBoxed(fromExpr);
        boolean isMap = "map".equals(kind) || "sortedmap".equals(kind) || "map$reuse".equals(kind);
        mv.checkcast(isMap ? "java/util/Map" : "java/lang/Iterable");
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
                mv.aconst_null();
                invokeCore(mv, "sortedSetFrom", SORTED_SET_FROM_DESC);
            }
            case "sortedmap" -> {
                mv.aconst_null();
                invokeCore(mv, "sortedMapFrom", SORTED_MAP_FROM_DESC);
            }
            default -> throw new IllegalStateException("Unknown core collection: " + kind);
        }
    }

    private static void emitNoArgNew(JvmCodeWriter mv, String internalClass) {
        mv.new_(internalClass);
        mv.dup();
        mv.invokespecial(internalClass, "<init>", "()V");
    }

    private static void invokeCore(JvmCodeWriter mv, String name, String desc) {
        mv.invokestatic(CORE_COLLECTIONS, name, desc);
    }
}
