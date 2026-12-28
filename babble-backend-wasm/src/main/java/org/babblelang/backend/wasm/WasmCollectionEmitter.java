package org.babblelang.backend.wasm;

import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.runtime.wasm.WasmCollectionOpsGen;
import org.babblelang.runtime.wasm.WasmRangeOpsGen;
import org.babblelang.runtime.wasm.WasmRuntimeGen;

/**
 * Emits portable core collection constructors, factories, references, and methods ({@code list},
 * {@code set}, {@code sortedset}, {@code collection}, {@code map}, {@code sortedmap}, {@code
 * entry}) for the WebAssembly 3.0 backend.
 */
public final class WasmCollectionEmitter {
    private final WasmProgramLinker linker;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmCollectionOpsGen cols;
    private final WasmRangeOpsGen ranges;
    private final WasmFuncEmitter fe;
    private final WasmCoreEmitter core;

    public WasmCollectionEmitter(
            WasmProgramLinker linker, WasmFuncEmitter fe, WasmCoreEmitter core) {
        this.linker = linker;
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.cols = linker.collections();
        this.ranges = linker.ranges();
        this.fe = fe;
        this.core = core;
    }

    // ---------------------------------------------------------------- CoreCollection &
    // CoreCollectionRef

    public void emitCoreCollectionCall(HirExpr.Call call, HirCallTarget.CoreCollection cc) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        String kind = cc.collectionKind();
        List<HirCallArg> args = call.args();
        int line = call.meta().line();

        switch (kind) {
            case "tuple" -> emitTupleCall(args, line);
            case "list$reuse" ->
                    emitReuseCollection(
                            args,
                            "$reuseL",
                            "$newL",
                            ts.listType,
                            4,
                            false,
                            cols.fnListNew,
                            cols.fnListAddAll,
                            true,
                            line,
                            tmp ->
                                    c.localGet(tmp)
                                            .refCast(ts.listType)
                                            .structGet(ts.listType, 2)
                                            .refIsNull());
            case "set$reuse" ->
                    emitReuseCollection(
                            args,
                            "$reuseS",
                            "$newS",
                            ts.setType,
                            0,
                            true,
                            cols.fnSetNew,
                            cols.fnSetAddAll,
                            true,
                            line,
                            tmp ->
                                    c.localGet(tmp)
                                            .refCast(ts.setType)
                                            .structGet(ts.setType, 2)
                                            .op(WasmInstr.SimpleOp.I32_EQZ)
                                            .localGet(tmp)
                                            .refCast(ts.setType)
                                            .structGet(ts.setType, 3)
                                            .refIsNull()
                                            .op(WasmInstr.SimpleOp.I32_AND));
            case "map$fill0", "map$fill1" -> {
                if (linker.openCollections().hasMap()) {
                    linker.openCollections()
                            .emitMapGetOrFill(
                                    fe,
                                    args.get(0).value(),
                                    args.get(1).value(),
                                    args.get(2).value(),
                                    "map$fill1".equals(kind),
                                    line);
                } else {
                    fe.emitBoxed(args.get(0).value());
                    c.refCast(ts.mapType);
                    fe.emitBoxed(args.get(1).value());
                    fe.emitBoxed(args.get(2).value());
                    c.i32Const("map$fill1".equals(kind) ? 1 : 0)
                            .i32Const(line)
                            .call(cols.fnMapGetOrFill);
                }
            }
            case "map$reuse" ->
                    emitReuseCollection(
                            args,
                            "$reuseM",
                            "$newM",
                            ts.mapType,
                            0,
                            true,
                            cols.fnMapNew,
                            cols.fnMapPutAll,
                            false,
                            line,
                            tmp ->
                                    c.localGet(tmp)
                                            .refCast(ts.mapType)
                                            .structGet(ts.mapType, 3)
                                            .op(WasmInstr.SimpleOp.I32_EQZ));
            case "list" -> {
                HirExpr fromArg = findNamedArg(args, "from");
                HirExpr capArg = findNamedArg(args, "capacity");
                if (fromArg != null) {
                    int l = ctx.newLocal("$newL", WasmValType.ref(ts.listType));
                    c.i32Const(4).call(cols.fnListNew).localTee(l);
                    fe.emitBoxed(fromArg);
                    c.i32Const(line).call(cols.fnListAddAll).drop();
                    c.localGet(l);
                } else if (capArg != null) {
                    fe.emitAs(capArg, PrimitiveKind.INT);
                    int cap = ctx.newLocal("$cap", WasmValType.I32);
                    c.localTee(cap).i32Const(0).op(WasmInstr.SimpleOp.I32_LT_S).if_();
                    rt.emitStringLit(c, "java.lang.IllegalArgumentException: Illegal Capacity: ");
                    c.localGet(cap)
                            .call(rt.fnIntToStr)
                            .call(rt.fnStrConcat)
                            .i32Const(line)
                            .call(rt.fnThrowJavaRuntime)
                            .unreachable()
                            .end();
                    c.localGet(cap).call(cols.fnListNew);
                } else {
                    int l = ctx.newLocal("$newL", WasmValType.ref(ts.listType));
                    c.i32Const(Math.max(4, args.size())).call(cols.fnListNew).localSet(l);
                    for (HirCallArg a : args) {
                        c.localGet(l);
                        fe.emitBoxed(a.value());
                        c.call(cols.fnListAdd).drop();
                    }
                    c.localGet(l);
                }
            }
            case "set", "sortedset" -> {
                int sorted = "sortedset".equals(kind) ? 1 : 0;
                HirExpr fromArg = findNamedArg(args, "from");
                HirExpr capArg = findNamedArg(args, "capacity");
                if (capArg != null) {
                    int cap = emitCapacityGuard(capArg, line);
                    c.i32Const(sorted).localGet(cap).call(cols.fnSetNew);
                } else if (fromArg != null) {
                    int s = ctx.newLocal("$newS", WasmValType.ref(ts.setType));
                    c.i32Const(sorted).i32Const(4).call(cols.fnSetNew).localTee(s);
                    fe.emitBoxed(fromArg);
                    c.i32Const(line).call(cols.fnSetAddAll).drop();
                    c.localGet(s);
                } else {
                    int s = ctx.newLocal("$newS", WasmValType.ref(ts.setType));
                    c.i32Const(sorted)
                            .i32Const(Math.max(4, args.size()))
                            .call(cols.fnSetNew)
                            .localSet(s);
                    for (HirCallArg a : args) {
                        c.localGet(s);
                        fe.emitBoxed(a.value());
                        c.i32Const(line).call(cols.fnSetAdd).drop();
                    }
                    c.localGet(s);
                }
            }
            case "entry" -> {
                HirExpr keyArg = findNamedArg(args, "key");
                HirExpr valArg = findNamedArg(args, "value");
                if (keyArg == null && args.size() >= 1) keyArg = args.get(0).value();
                if (valArg == null && args.size() >= 2) valArg = args.get(1).value();
                if (keyArg != null) fe.emitBoxed(keyArg);
                else c.refNull(ts.anyType);
                if (valArg != null) fe.emitBoxed(valArg);
                else c.refNull(ts.anyType);
                c.call(cols.fnEntryNew);
            }
            case "map", "sortedmap" -> {
                int sorted = "sortedmap".equals(kind) ? 1 : 0;
                HirExpr fromArg = findNamedArg(args, "from");
                HirExpr capArg = findNamedArg(args, "capacity");
                if (capArg != null) {
                    int cap = emitCapacityGuard(capArg, line);
                    c.i32Const(sorted).localGet(cap).call(cols.fnMapNew);
                } else if (fromArg != null) {
                    int m = ctx.newLocal("$newM", WasmValType.ref(ts.mapType));
                    c.i32Const(sorted).i32Const(4).call(cols.fnMapNew).localTee(m);
                    fe.emitBoxed(fromArg);
                    c.i32Const(line).call(cols.fnMapPutAll);
                    c.localGet(m);
                } else {
                    int m = ctx.newLocal("$newM", WasmValType.ref(ts.mapType));
                    c.i32Const(sorted)
                            .i32Const(Math.max(4, args.size()))
                            .call(cols.fnMapNew)
                            .localSet(m);
                    int eTmp = ctx.newLocal("$mapEnt", ts.anyRef());
                    for (HirCallArg a : args) {
                        fe.emitBoxed(a.value());
                        c.localSet(eTmp);
                        c.localGet(m);
                        if (linker.openCollections().hasEntry()) {
                            c.localGet(eTmp)
                                    .call(linker.openCollections().fnOpenEntryKey)
                                    .localGet(eTmp)
                                    .call(linker.openCollections().fnOpenEntryVal);
                        } else {
                            c.localGet(eTmp)
                                    .refCast(ts.entryType)
                                    .structGet(ts.entryType, 0)
                                    .localGet(eTmp)
                                    .refCast(ts.entryType)
                                    .structGet(ts.entryType, 1);
                        }
                        c.i32Const(line).call(cols.fnMapPut).drop();
                    }
                    c.localGet(m);
                }
            }
            default -> {
                rt.emitStringLit(c, "Unknown core collection: " + kind);
                c.i32Const(line).call(rt.fnThrowMsg).unreachable();
            }
        }
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitReuseCollection(
            List<HirCallArg> args,
            String reuseLocalName,
            String newLocalName,
            int structType,
            int initArg,
            boolean withCapArg,
            int fnNew,
            int fnAddAll,
            boolean dropAddAllResult,
            int line,
            java.util.function.IntConsumer emitReusablePredicate) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        HirExpr fromArg = findNamedArg(args, "from");
        if (fromArg == null && !args.isEmpty()) {
            fromArg = args.get(0).value();
        }
        if (fromArg == null) {
            c.i32Const(initArg);
            if (withCapArg) c.i32Const(4);
            c.call(fnNew);
            return;
        }
        fe.emitBoxed(fromArg);
        int tmp = ctx.newLocal(reuseLocalName, ts.anyRef());
        c.localTee(tmp).refTest(structType).if_(WasmValType.I32);
        emitReusablePredicate.accept(tmp);
        c.else_().i32Const(0).end().if_(ts.anyRef()).localGet(tmp).else_();
        int fresh = ctx.newLocal(newLocalName, WasmValType.ref(structType));
        c.i32Const(initArg);
        if (withCapArg) c.i32Const(4);
        c.call(fnNew).localTee(fresh).localGet(tmp).i32Const(line).call(fnAddAll);
        if (dropAddAllResult) {
            c.drop();
        }
        c.localGet(fresh).end();
    }

    private int emitCapacityGuard(HirExpr capArg, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int cap = ctx.newLocal("$cap", WasmValType.I32);
        fe.emitAs(capArg, PrimitiveKind.INT);
        c.localTee(cap).i32Const(0).op(WasmInstr.SimpleOp.I32_LT_S).if_();
        rt.emitStringLit(c, "Illegal Capacity");
        c.i32Const(line).call(rt.fnThrowMsg).unreachable().end();
        return cap;
    }

    /**
     * Emits {@code list.of(...)}, {@code set.of(...)}, {@code map.of(...)}, {@code copyOf(...)},
     * etc.
     */
    public void emitCollectionFactoryCall(
            String kind, String method, List<HirCallArg> args, int line) {
        if (("map".equals(kind) || "sortedmap".equals(kind)) && "of".equals(method)) {
            WasmFuncEmitter.EmitCtx ctx = fe.ctx();
            WasmCodeBuilder c = ctx.code;
            int sorted = "sortedmap".equals(kind) ? 1 : 0;
            int m = ctx.newLocal("$mapOf", WasmValType.ref(ts.mapType));
            c.i32Const(sorted)
                    .i32Const(Math.max(4, args.size() / 2))
                    .call(cols.fnMapNew)
                    .localSet(m);
            for (int i = 0; i + 1 < args.size(); i += 2) {
                c.localGet(m);
                fe.emitBoxed(args.get(i).value());
                fe.emitBoxed(args.get(i + 1).value());
                c.i32Const(line).call(cols.fnMapPut).drop();
            }
            c.localGet(m);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        List<HirCallArg> effectiveArgs = args;
        if ("copyOf".equals(method) && args.size() == 1 && args.get(0).name() == null) {
            effectiveArgs = List.of(new HirCallArg("from", args.get(0).value()));
        }
        HirCallTarget.CoreCollection cc = new HirCallTarget.CoreCollection(kind);
        emitCoreCollectionCall(
                new HirExpr.Call(
                        cc,
                        null,
                        effectiveArgs,
                        new ExprMeta(line, PrimitiveKind.NONE, 0, null, null, false, false)),
                cc);
    }

    public void emitCoreCollectionRef(HirExpr.CoreCollectionRef ref) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        int g = linker.ops().builtinCallableGlobal("col_" + ref.collectionKind());
        ctx.code.globalGet(g).refAsNonNull();
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private static HirExpr findNamedArg(List<HirCallArg> args, String name) {
        for (HirCallArg a : args) {
            if (name.equals(a.name())) {
                return a.value();
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- Portable collection methods

    /**
     * Argument counts each portable collection method below accepts, keyed {@code kind.name}
     * ({@code "a"} for any count the emitter takes); the emitters read their arguments by index,
     * trusting the type checker, which a dynamic {@code ?.} receiver bypasses (BIP032 round 23).
     */
    private static final Map<String, String> ARITIES =
            Map.ofEntries(
                    Map.entry("list.size", "0"),
                    Map.entry("list.isEmpty", "0"),
                    Map.entry("list.add", "12"),
                    Map.entry("list.get", "1"),
                    Map.entry("list.at", "1"),
                    Map.entry("list.getFirst", "0"),
                    Map.entry("list.getLast", "0"),
                    Map.entry("list.set", "2"),
                    Map.entry("list.remove", "1"),
                    Map.entry("list.removeAt", "1"),
                    Map.entry("list.indexOf", "1"),
                    Map.entry("list.lastIndexOf", "1"),
                    Map.entry("list.contains", "1"),
                    Map.entry("list.clear", "0"),
                    Map.entry("list.addAll", "12"),
                    Map.entry("list.subList", "2"),
                    Map.entry("list.iterator", "0"),
                    Map.entry("set.size", "0"),
                    Map.entry("set.isEmpty", "0"),
                    Map.entry("set.add", "1"),
                    Map.entry("set.contains", "1"),
                    Map.entry("set.remove", "1"),
                    Map.entry("set.clear", "0"),
                    Map.entry("set.first", "0"),
                    Map.entry("set.getFirst", "0"),
                    Map.entry("set.last", "0"),
                    Map.entry("set.getLast", "0"),
                    Map.entry("set.comparator", "0"),
                    Map.entry("set.addAll", "1"),
                    Map.entry("set.iterator", "0"),
                    Map.entry("collection.size", "0"),
                    Map.entry("collection.isEmpty", "0"),
                    Map.entry("collection.contains", "1"),
                    Map.entry("collection.add", "1"),
                    Map.entry("collection.remove", "1"),
                    Map.entry("collection.addAll", "1"),
                    Map.entry("collection.clear", "0"),
                    Map.entry("collection.iterator", "0"),
                    Map.entry("map.size", "0"),
                    Map.entry("map.isEmpty", "0"),
                    Map.entry("map.put", "2"),
                    Map.entry("map.get", "1"),
                    Map.entry("map.getOrDefault", "2"),
                    Map.entry("map.containsKey", "1"),
                    Map.entry("map.containsValue", "1"),
                    Map.entry("map.remove", "1"),
                    Map.entry("map.clear", "0"),
                    Map.entry("map.keySet", "0"),
                    Map.entry("map.values", "0"),
                    Map.entry("map.entrySet", "0"),
                    Map.entry("map.firstKey", "0"),
                    Map.entry("map.lastKey", "0"),
                    Map.entry("map.comparator", "0"),
                    Map.entry("tuple.size", "0"),
                    Map.entry("tuple.get", "1"),
                    Map.entry("tuple.iterator", "0"),
                    Map.entry("tuple.equals", "1"),
                    Map.entry("tuple.hashCode", "0"),
                    Map.entry("tuple.toString", "0"),
                    Map.entry("tuple.compareTo", "1"),
                    Map.entry("map.putAll", "1"),
                    Map.entry("entry.getKey", "0"),
                    Map.entry("entry.getValue", "0"),
                    Map.entry("entry.setValue", "1"));

    /**
     * Whether the {@code kind} ({@code list}, {@code set}, {@code collection}, {@code map} or
     * {@code entry}) emitter below can lower a call of {@code name} with {@code argc} arguments; a
     * name it does not list falls to the object methods, which check their own arity.
     */
    static boolean acceptsArity(String kind, String name, int argc) {
        String counts = ARITIES.get(kind + "." + name);
        return counts == null || (argc < 10 && counts.indexOf((char) ('0' + argc)) >= 0);
    }

    private static boolean isKnownCollectionMethod(String kind, String name, int argc) {
        String counts = ARITIES.get(kind + "." + name);
        return counts != null && argc < 10 && counts.indexOf((char) ('0' + argc)) >= 0;
    }

    private static boolean isObjectMethod(String name, List<HirExpr> args) {
        return ("equals".equals(name) && args.size() == 1)
                || (("hashCode".equals(name) || "toString".equals(name)) && args.isEmpty());
    }

    private static PrimitiveKind listMethodResultKind(String name, List<HirExpr> args) {
        return switch (name) {
            case "size", "indexOf", "lastIndexOf" -> PrimitiveKind.INT;
            case "isEmpty", "contains", "addAll" -> PrimitiveKind.BOOL;
            case "add" -> args.size() == 2 ? PrimitiveKind.NONE : PrimitiveKind.BOOL;
            case "remove" -> {
                PrimitiveKind ak = args.get(0).meta().kind();
                yield (ak == PrimitiveKind.INT
                                || ak == PrimitiveKind.BYTE
                                || ak == PrimitiveKind.SHORT)
                        ? PrimitiveKind.NONE
                        : PrimitiveKind.BOOL;
            }
            default -> PrimitiveKind.NONE;
        };
    }

    boolean emitListMethod(String name, Runnable recv, List<HirExpr> args, int line) {
        if (linker.openCollections().hasList()) {
            if (isObjectMethod(name, args)) {
                recv.run();
                return core.emitObjectMethodOrDrop(name, args);
            }
            if (!isKnownCollectionMethod("list", name, args.size())) {
                return false;
            }
            WasmFuncEmitter.EmitCtx ctx = fe.ctx();
            WasmCodeBuilder c = ctx.code;
            recv.run();
            int rLocal = ctx.newLocal("$listR", ts.anyRef());
            c.localSet(rLocal);
            PrimitiveKind resKind = listMethodResultKind(name, args);
            c.localGet(rLocal).refTest(ts.listType).if_(ts.valTypeFor(resKind));
            ctx.pushBlock("open_list_m");
            emitDefaultListMethod(() -> c.localGet(rLocal), name, args, line);
            fe.convertStack(ctx.stackKind, resKind, line);
            c.else_();
            if (!linker.openCollections().emitOpenListMethod(fe, name, rLocal, args, line)) {
                c.localGet(rLocal);
                if (!core.emitObjectMethodOrDrop(name, args)) {
                    rt.emitStringLit(c, "Unsupported list method: " + name);
                    c.i32Const(line).call(rt.fnThrowMsg).unreachable();
                    ctx.stackKind = resKind;
                }
            }
            fe.convertStack(ctx.stackKind, resKind, line);
            ctx.popBlock();
            c.end();
            ctx.stackKind = resKind;
            return true;
        }
        return emitDefaultListMethod(recv, name, args, line);
    }

    private boolean emitDefaultListMethod(
            Runnable recv, String name, List<HirExpr> args, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        recv.run();
        c.refCast(ts.listType);
        switch (name) {
            case "size" -> {
                c.structGet(ts.listType, 1);
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "isEmpty" -> {
                c.structGet(ts.listType, 1).op(WasmInstr.SimpleOp.I32_EQZ);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "add" -> {
                if (args.size() == 2) {
                    fe.emitAs(args.get(0), PrimitiveKind.INT);
                    fe.emitBoxed(args.get(1));
                    c.i32Const(line).call(cols.fnListAddAt).refNull(ts.anyType);
                    ctx.stackKind = PrimitiveKind.NONE;
                } else {
                    fe.emitBoxed(args.get(0));
                    c.call(cols.fnListAdd);
                    ctx.stackKind = PrimitiveKind.BOOL;
                }
                return true;
            }
            case "get", "at" -> {
                fe.emitAs(args.get(0), PrimitiveKind.INT);
                c.i32Const(line).call(cols.fnListGet);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "getFirst" -> {
                c.i32Const(0).i32Const(line).call(cols.fnListGet);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "getLast" -> {
                int l = ctx.newLocal("$gl", WasmValType.ref(ts.listType));
                c.localTee(l)
                        .localGet(l)
                        .structGet(ts.listType, 1)
                        .i32Const(1)
                        .op(WasmInstr.SimpleOp.I32_SUB)
                        .i32Const(line)
                        .call(cols.fnListGet);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "set" -> {
                fe.emitAs(args.get(0), PrimitiveKind.INT);
                fe.emitBoxed(args.get(1));
                c.i32Const(line).call(cols.fnListSet);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "removeAt" -> {
                fe.emitAs(args.get(0), PrimitiveKind.INT);
                c.i32Const(line).call(cols.fnListRemoveAt);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "remove" -> {
                PrimitiveKind ak = args.get(0).meta().kind();
                if (ak == PrimitiveKind.INT
                        || ak == PrimitiveKind.BYTE
                        || ak == PrimitiveKind.SHORT) {
                    fe.emitAs(args.get(0), PrimitiveKind.INT);
                    c.i32Const(line).call(cols.fnListRemoveAt);
                    ctx.stackKind = PrimitiveKind.NONE;
                } else {
                    fe.emitBoxed(args.get(0));
                    c.call(cols.fnListRemoveVal);
                    ctx.stackKind = PrimitiveKind.BOOL;
                }
                return true;
            }
            case "indexOf" -> {
                fe.emitBoxed(args.get(0));
                c.call(cols.fnListIndexOf);
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "lastIndexOf" -> {
                fe.emitBoxed(args.get(0));
                c.call(cols.fnListLastIndexOf);
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "contains" -> {
                fe.emitBoxed(args.get(0));
                c.call(cols.fnListContains);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "clear" -> {
                c.call(cols.fnListClear).refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "addAll" -> {
                if (args.size() == 2) {
                    int dstL = ctx.newLocal("$aaDst", WasmValType.ref(ts.listType));
                    int idxL = ctx.newLocal("$aaIdx", WasmValType.I32);
                    int tmpL = ctx.newLocal("$aaTmp", WasmValType.ref(ts.listType));
                    int kL = ctx.newLocal("$aaK", WasmValType.I32);
                    int nL = ctx.newLocal("$aaN", WasmValType.I32);
                    c.localSet(dstL);
                    fe.emitAs(args.get(0), PrimitiveKind.INT);
                    c.localSet(idxL);
                    c.i32Const(4).call(cols.fnListNew).localTee(tmpL);
                    fe.emitBoxed(args.get(1));
                    c.i32Const(line).call(cols.fnListAddAll).drop();
                    c.localGet(tmpL).structGet(ts.listType, 1).localSet(nL);
                    c.localGet(idxL)
                            .i32Const(0)
                            .op(WasmInstr.SimpleOp.I32_LT_S)
                            .localGet(idxL)
                            .localGet(dstL)
                            .structGet(ts.listType, 1)
                            .op(WasmInstr.SimpleOp.I32_GT_S)
                            .op(WasmInstr.SimpleOp.I32_OR)
                            .if_();
                    rt.emitStringLit(c, "Index out of bounds");
                    c.i32Const(line).call(rt.fnThrowMsg).unreachable().end();
                    c.i32Const(0).localSet(kL);
                    int brk = ctx.pushBlock("aa_brk");
                    c.block();
                    int lp = ctx.pushBlock("aa_lp");
                    c.loop();
                    c.localGet(kL)
                            .localGet(nL)
                            .op(WasmInstr.SimpleOp.I32_GE_S)
                            .brIf(ctx.relDepth(brk));
                    c.localGet(dstL)
                            .localGet(idxL)
                            .localGet(kL)
                            .op(WasmInstr.SimpleOp.I32_ADD)
                            .localGet(tmpL)
                            .localGet(kL)
                            .i32Const(line)
                            .call(cols.fnListGet)
                            .i32Const(line)
                            .call(cols.fnListAddAt);
                    c.localGet(kL)
                            .i32Const(1)
                            .op(WasmInstr.SimpleOp.I32_ADD)
                            .localSet(kL)
                            .br(ctx.relDepth(lp));
                    ctx.popBlock();
                    c.end();
                    ctx.popBlock();
                    c.end();
                    c.localGet(nL).i32Const(0).op(WasmInstr.SimpleOp.I32_GT_S);
                } else {
                    fe.emitBoxed(args.get(0));
                    c.i32Const(line).call(cols.fnListAddAll);
                }
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "subList" -> {
                fe.emitAs(args.get(0), PrimitiveKind.INT);
                fe.emitAs(args.get(1), PrimitiveKind.INT);
                c.i32Const(line).call(cols.fnListSubList);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "iterator" -> {
                c.call(cols.fnListIter);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            default -> {
                return core.emitObjectMethodOrDrop(name, args);
            }
        }
    }

    private static PrimitiveKind setMethodResultKind(String name) {
        return switch (name) {
            case "size" -> PrimitiveKind.INT;
            case "isEmpty", "add", "contains", "remove", "addAll" -> PrimitiveKind.BOOL;
            default -> PrimitiveKind.NONE;
        };
    }

    boolean emitSetMethod(String name, Runnable recv, List<HirExpr> args, int line) {
        if (linker.openCollections().hasSet()) {
            if (isObjectMethod(name, args)) {
                recv.run();
                return core.emitObjectMethodOrDrop(name, args);
            }
            if (!isKnownCollectionMethod("set", name, args.size())) {
                return false;
            }
            WasmFuncEmitter.EmitCtx ctx = fe.ctx();
            WasmCodeBuilder c = ctx.code;
            recv.run();
            int rLocal = ctx.newLocal("$setR", ts.anyRef());
            c.localSet(rLocal);
            PrimitiveKind resKind = setMethodResultKind(name);
            c.localGet(rLocal).refTest(ts.setType).if_(ts.valTypeFor(resKind));
            ctx.pushBlock("open_set_m");
            emitDefaultSetMethod(() -> c.localGet(rLocal), name, args, line);
            fe.convertStack(ctx.stackKind, resKind, line);
            c.else_();
            if (!linker.openCollections().emitOpenSetMethod(fe, name, rLocal, args, line)) {
                c.localGet(rLocal);
                if (!core.emitObjectMethodOrDrop(name, args)) {
                    rt.emitStringLit(c, "Unsupported set method: " + name);
                    c.i32Const(line).call(rt.fnThrowMsg).unreachable();
                    ctx.stackKind = resKind;
                }
            }
            fe.convertStack(ctx.stackKind, resKind, line);
            ctx.popBlock();
            c.end();
            ctx.stackKind = resKind;
            return true;
        }
        return emitDefaultSetMethod(recv, name, args, line);
    }

    private boolean emitDefaultSetMethod(Runnable recv, String name, List<HirExpr> args, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        recv.run();
        c.refCast(ts.setType);
        switch (name) {
            case "size" -> {
                c.call(cols.fnSetSize);
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "isEmpty" -> {
                c.call(cols.fnSetSize).op(WasmInstr.SimpleOp.I32_EQZ);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "add" -> {
                fe.emitBoxed(args.get(0));
                c.i32Const(line).call(cols.fnSetAdd);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "contains" -> {
                fe.emitBoxed(args.get(0));
                c.call(cols.fnSetContains);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "remove" -> {
                fe.emitBoxed(args.get(0));
                c.call(cols.fnSetRemove);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "clear" -> {
                c.call(cols.fnSetClear).refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "first", "getFirst" -> {
                c.i32Const(line).call(cols.fnSetFirst);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "last", "getLast" -> {
                c.i32Const(line).call(cols.fnSetLast);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "comparator" -> {
                c.drop().refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "addAll" -> {
                fe.emitBoxed(args.get(0));
                c.i32Const(line).call(cols.fnSetAddAll);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "iterator" -> {
                c.call(cols.fnSetIter);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            default -> {
                return core.emitObjectMethodOrDrop(name, args);
            }
        }
    }

    boolean emitCollectionMethod(String name, Runnable recv, List<HirExpr> args, int line) {
        WasmOpenCollectionGen openCols = linker.openCollections();
        if (openCols.hasList() || openCols.hasSet()) {
            if (isObjectMethod(name, args)) {
                recv.run();
                return core.emitObjectMethodOrDrop(name, args);
            }
            if (!isKnownCollectionMethod("collection", name, args.size())) {
                return false;
            }
            if (!"iterator".equals(name)) {
                WasmFuncEmitter.EmitCtx ctx = fe.ctx();
                WasmCodeBuilder c = ctx.code;
                recv.run();
                int col = ctx.newLocal("$colRecv", ts.anyRef());
                c.localSet(col);
                PrimitiveKind resKind = setMethodResultKind(name);
                c.localGet(col)
                        .refTest(ts.listType)
                        .localGet(col)
                        .refTest(ts.setType)
                        .op(WasmInstr.SimpleOp.I32_OR)
                        .if_(ts.valTypeFor(resKind));
                ctx.pushBlock("open_col_m");
                emitDefaultCollectionMethod(() -> c.localGet(col), name, args, line);
                fe.convertStack(ctx.stackKind, resKind, line);
                c.else_();
                if (openCols.hasList() && openCols.hasSet()) {
                    openCols.emitIsOpenIface(c, col, openCols.openList());
                    c.if_(ts.valTypeFor(resKind));
                    ctx.pushBlock("open_col_list");
                    openCols.emitOpenListMethod(fe, name, col, args, line);
                    fe.convertStack(ctx.stackKind, resKind, line);
                    c.else_();
                    openCols.emitOpenSetMethod(fe, name, col, args, line);
                    fe.convertStack(ctx.stackKind, resKind, line);
                    ctx.popBlock();
                    c.end();
                } else if (openCols.hasList()) {
                    openCols.emitOpenListMethod(fe, name, col, args, line);
                    fe.convertStack(ctx.stackKind, resKind, line);
                } else {
                    openCols.emitOpenSetMethod(fe, name, col, args, line);
                    fe.convertStack(ctx.stackKind, resKind, line);
                }
                ctx.popBlock();
                c.end();
                ctx.stackKind = resKind;
                return true;
            }
        }
        return emitDefaultCollectionMethod(recv, name, args, line);
    }

    private boolean emitDefaultCollectionMethod(
            Runnable recv, String name, List<HirExpr> args, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        recv.run();
        int col = ctx.newLocal("$colRecv", ts.anyRef());
        c.localSet(col);
        switch (name) {
            case "size" -> {
                c.localGet(col)
                        .refTest(ts.listType)
                        .if_(WasmValType.I32)
                        .localGet(col)
                        .refCast(ts.listType)
                        .structGet(ts.listType, 1)
                        .else_()
                        .localGet(col)
                        .refCast(ts.setType)
                        .call(cols.fnSetSize)
                        .end();
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "isEmpty" -> {
                c.localGet(col)
                        .refTest(ts.listType)
                        .if_(WasmValType.I32)
                        .localGet(col)
                        .refCast(ts.listType)
                        .structGet(ts.listType, 1)
                        .op(WasmInstr.SimpleOp.I32_EQZ)
                        .else_()
                        .localGet(col)
                        .refCast(ts.setType)
                        .call(cols.fnSetSize)
                        .op(WasmInstr.SimpleOp.I32_EQZ)
                        .end();
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "contains" -> {
                emitListOrSetArgBool(
                        col,
                        args.get(0),
                        "$cv",
                        cols.fnListContains,
                        false,
                        cols.fnSetContains,
                        false,
                        line);
                return true;
            }
            case "add" -> {
                emitListOrSetArgBool(
                        col, args.get(0), "$cv", cols.fnListAdd, false, cols.fnSetAdd, true, line);
                return true;
            }
            case "remove" -> {
                emitListOrSetArgBool(
                        col,
                        args.get(0),
                        "$cv",
                        cols.fnListRemoveVal,
                        false,
                        cols.fnSetRemove,
                        false,
                        line);
                return true;
            }
            case "addAll" -> {
                emitListOrSetArgBool(
                        col,
                        args.get(0),
                        "$cSrc",
                        cols.fnListAddAll,
                        true,
                        cols.fnSetAddAll,
                        true,
                        line);
                return true;
            }
            case "clear" -> {
                c.localGet(col)
                        .refTest(ts.listType)
                        .if_()
                        .localGet(col)
                        .refCast(ts.listType)
                        .call(cols.fnListClear)
                        .else_()
                        .localGet(col)
                        .refCast(ts.setType)
                        .call(cols.fnSetClear)
                        .end()
                        .refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "iterator" -> {
                c.localGet(col)
                        .refTest(ts.listType)
                        .if_(ts.anyRef())
                        .localGet(col)
                        .refCast(ts.listType)
                        .call(cols.fnListIter)
                        .else_()
                        .localGet(col)
                        .refTest(ts.setType)
                        .if_(ts.anyRef())
                        .localGet(col)
                        .refCast(ts.setType)
                        .call(cols.fnSetIter)
                        .else_()
                        .localGet(col)
                        .refTest(ts.rangeBaseType)
                        .if_(ts.anyRef())
                        .localGet(col)
                        .refCast(ts.rangeBaseType)
                        .i32Const(line)
                        .call(ranges.fnRangeIter)
                        .else_();
                core.loops().emitCallZeroArgMember(col, "iterator", line);
                c.end().end().end();
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            default -> {
                c.localGet(col);
                return core.emitObjectMethodOrDrop(name, args);
            }
        }
    }

    private void emitListOrSetArgBool(
            int col,
            HirExpr arg,
            String argLocalName,
            int listFn,
            boolean listTakesLine,
            int setFn,
            boolean setTakesLine,
            int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitBoxed(arg);
        int v = ctx.newLocal(argLocalName, ts.anyRef());
        c.localSet(v);
        c.localGet(col)
                .refTest(ts.listType)
                .if_(WasmValType.I32)
                .localGet(col)
                .refCast(ts.listType)
                .localGet(v);
        if (listTakesLine) {
            c.i32Const(line);
        }
        c.call(listFn).else_().localGet(col).refCast(ts.setType).localGet(v);
        if (setTakesLine) {
            c.i32Const(line);
        }
        c.call(setFn).end();
        ctx.stackKind = PrimitiveKind.BOOL;
    }

    private static PrimitiveKind mapMethodResultKind(String name) {
        return switch (name) {
            case "size" -> PrimitiveKind.INT;
            case "isEmpty", "containsKey", "containsValue" -> PrimitiveKind.BOOL;
            default -> PrimitiveKind.NONE;
        };
    }

    boolean emitMapMethod(String name, Runnable recv, List<HirExpr> args, int line) {
        if (linker.openCollections().hasMap()) {
            if (isObjectMethod(name, args)) {
                recv.run();
                return core.emitObjectMethodOrDrop(name, args);
            }
            if (!isKnownCollectionMethod("map", name, args.size())) {
                return false;
            }
            WasmFuncEmitter.EmitCtx ctx = fe.ctx();
            WasmCodeBuilder c = ctx.code;
            recv.run();
            int rLocal = ctx.newLocal("$mapR", ts.anyRef());
            c.localSet(rLocal);
            PrimitiveKind resKind = mapMethodResultKind(name);
            c.localGet(rLocal).refTest(ts.mapType).if_(ts.valTypeFor(resKind));
            ctx.pushBlock("open_map_m");
            emitDefaultMapMethod(() -> c.localGet(rLocal), name, args, line);
            fe.convertStack(ctx.stackKind, resKind, line);
            c.else_();
            if (!linker.openCollections().emitOpenMapMethod(fe, name, rLocal, args, line)) {
                c.localGet(rLocal);
                if (!core.emitObjectMethodOrDrop(name, args)) {
                    rt.emitStringLit(c, "Unsupported map method: " + name);
                    c.i32Const(line).call(rt.fnThrowMsg).unreachable();
                    ctx.stackKind = resKind;
                }
            }
            fe.convertStack(ctx.stackKind, resKind, line);
            ctx.popBlock();
            c.end();
            ctx.stackKind = resKind;
            return true;
        }
        return emitDefaultMapMethod(recv, name, args, line);
    }

    private boolean emitDefaultMapMethod(Runnable recv, String name, List<HirExpr> args, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        recv.run();
        c.refCast(ts.mapType);
        switch (name) {
            case "size" -> {
                c.structGet(ts.mapType, 2);
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "isEmpty" -> {
                c.structGet(ts.mapType, 2).op(WasmInstr.SimpleOp.I32_EQZ);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "put" -> {
                fe.emitBoxed(args.get(0));
                fe.emitBoxed(args.get(1));
                c.i32Const(line).call(cols.fnMapPut);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "get" -> {
                fe.emitBoxed(args.get(0));
                c.call(cols.fnMapGet);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "getOrDefault" -> {
                fe.emitBoxed(args.get(0));
                fe.emitBoxed(args.get(1));
                c.call(cols.fnMapGetOrDefault);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "containsKey" -> {
                fe.emitBoxed(args.get(0));
                c.call(cols.fnMapContainsKey);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "containsValue" -> {
                fe.emitBoxed(args.get(0));
                c.call(cols.fnMapContainsValue);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            case "remove" -> {
                fe.emitBoxed(args.get(0));
                c.call(cols.fnMapRemove);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "clear" -> {
                c.call(cols.fnMapClear).refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "keySet" -> {
                c.call(cols.fnMapKeySet);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "values" -> {
                c.call(cols.fnMapValues);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "entrySet" -> {
                c.call(cols.fnMapEntrySet);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "firstKey" -> {
                c.i32Const(line).call(cols.fnMapFirstKey);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "lastKey" -> {
                c.i32Const(line).call(cols.fnMapLastKey);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "comparator" -> {
                c.drop().refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "putAll" -> {
                fe.emitBoxed(args.get(0));
                c.i32Const(line).call(cols.fnMapPutAll).refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            default -> {
                return core.emitObjectMethodOrDrop(name, args);
            }
        }
    }

    private void emitTupleCall(List<HirCallArg> args, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        if (args.isEmpty()) {
            c.globalGet(linker.tuples().gTupleEmpty);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        boolean anySpread = false;
        for (HirCallArg a : args) {
            if (a.spread()) {
                anySpread = true;
                break;
            }
        }
        if (!anySpread) {
            for (HirCallArg a : args) {
                fe.emitBoxed(a.value());
            }
            c.arrayNewFixed(ts.anyArrType, args.size()).structNew(ts.tupleType);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        int tmp = ctx.newLocal("$tupL", WasmValType.ref(ts.listType));
        c.i32Const(Math.max(4, args.size())).call(cols.fnListNew).localSet(tmp);
        for (HirCallArg a : args) {
            c.localGet(tmp);
            fe.emitBoxed(a.value());
            if (a.spread()) {
                c.i32Const(line).call(cols.fnListAddAll).drop();
            } else {
                c.call(cols.fnListAdd).drop();
            }
        }
        c.localGet(tmp).call(linker.tuples().fnTupleFromList);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    boolean emitTupleMethod(String name, Runnable recv, List<HirExpr> args, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        recv.run();
        c.refCast(ts.tupleType);
        switch (name) {
            case "size" -> {
                c.call(linker.tuples().fnTupleSize);
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            case "get" -> {
                fe.emitAs(args.get(0), PrimitiveKind.INT);
                c.i32Const(line).call(linker.tuples().fnTupleGet);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "iterator" -> {
                c.call(linker.tuples().fnTupleIter);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "compareTo" -> {
                fe.emitBoxed(args.get(0));
                c.refCast(ts.tupleType).i32Const(line).call(linker.tuples().fnTupleCompare);
                ctx.stackKind = PrimitiveKind.INT;
                return true;
            }
            default -> {
                return core.emitObjectMethodOrDrop(name, args);
            }
        }
    }

    boolean emitEntryMethod(String name, Runnable recv, List<HirExpr> args, int line) {
        if (linker.openCollections().hasEntry()) {
            if (isObjectMethod(name, args)) {
                recv.run();
                return core.emitObjectMethodOrDrop(name, args);
            }
            if (!isKnownCollectionMethod("entry", name, args.size())) {
                return false;
            }
            WasmFuncEmitter.EmitCtx ctx = fe.ctx();
            WasmCodeBuilder c = ctx.code;
            recv.run();
            int rLocal = ctx.newLocal("$entR", ts.anyRef());
            c.localSet(rLocal);
            c.localGet(rLocal).refTest(ts.entryType).if_(ts.anyRef());
            ctx.pushBlock("open_ent_m");
            emitDefaultEntryMethod(() -> c.localGet(rLocal), name, args, line);
            fe.convertStack(ctx.stackKind, PrimitiveKind.NONE, line);
            c.else_();
            if (!linker.openCollections().emitOpenEntryMethod(fe, name, rLocal, args, line)) {
                c.localGet(rLocal);
                if (!core.emitObjectMethodOrDrop(name, args)) {
                    rt.emitStringLit(c, "Unsupported entry method: " + name);
                    c.i32Const(line).call(rt.fnThrowMsg).unreachable();
                    ctx.stackKind = PrimitiveKind.NONE;
                }
            }
            fe.convertStack(ctx.stackKind, PrimitiveKind.NONE, line);
            ctx.popBlock();
            c.end();
            ctx.stackKind = PrimitiveKind.NONE;
            return true;
        }
        return emitDefaultEntryMethod(recv, name, args, line);
    }

    private boolean emitDefaultEntryMethod(
            Runnable recv, String name, List<HirExpr> args, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        recv.run();
        c.refCast(ts.entryType);
        switch (name) {
            case "getKey" -> {
                c.structGet(ts.entryType, 0);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "getValue" -> {
                c.structGet(ts.entryType, 1);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            case "setValue" -> {
                fe.emitBoxed(args.get(0));
                c.i32Const(line).call(cols.fnEntrySetValue);
                ctx.stackKind = PrimitiveKind.NONE;
                return true;
            }
            default -> {
                return core.emitObjectMethodOrDrop(name, args);
            }
        }
    }
}
