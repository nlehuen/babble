package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.reflect.Method;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.runtime.jvm.OpenCollectionBridges;

/**
 * Emits JVM bytecode bridges for Java-only {@code java.util.*} methods and read-only {@link
 * UnsupportedOperationException} guards on Babble classes implementing open collection interfaces
 * ({@code BIP106-D2}, {@code BIP106-D4}).
 */
final class OpenCollectionBridgeGen {
    private static final String BRIDGES = RUNTIME + "OpenCollectionBridges";

    private OpenCollectionBridgeGen() {}

    static int computeOpenMask(LoweringTargets.TypeHierarchyInfo hierarchy) {
        if (hierarchy == null || hierarchy.allBabbleInterfaceIds().isEmpty()) {
            return 0;
        }
        int mask = 0;
        for (String id : hierarchy.allBabbleInterfaceIds()) {
            mask |= openSpecBit(id);
        }
        if ((mask & OpenCollectionBridges.MASK_SORTEDSET) != 0) {
            mask |= OpenCollectionBridges.MASK_SET;
        }
        if ((mask & OpenCollectionBridges.MASK_SORTEDMAP) != 0) {
            mask |= OpenCollectionBridges.MASK_MAP;
        }
        return mask;
    }

    static int computeReadOnlyMask(ClassGen gen, LoweringTargets.TypeHierarchyInfo hierarchy) {
        int openMask = computeOpenMask(hierarchy);
        if (openMask == 0) {
            return 0;
        }
        int ro = 0;
        if ((openMask & OpenCollectionBridges.MASK_LIST) != 0
                && (!hasUserImpl(gen, hierarchy, "set", 2)
                        || !hasUserImpl(gen, hierarchy, "add", 2)
                        || !hasUserImpl(gen, hierarchy, "removeAt", 1))) {
            ro |= OpenCollectionBridges.MASK_LIST;
        }
        if ((openMask & OpenCollectionBridges.MASK_SET) != 0
                && (!hasUserImpl(gen, hierarchy, "add", 1)
                        || !hasUserImpl(gen, hierarchy, "remove", 1))) {
            ro |=
                    OpenCollectionBridges.MASK_SET
                            | (openMask & OpenCollectionBridges.MASK_SORTEDSET);
        }
        if ((openMask & OpenCollectionBridges.MASK_MAP) != 0
                && (!hasUserImpl(gen, hierarchy, "put", 2)
                        || !hasUserImpl(gen, hierarchy, "remove", 1))) {
            ro |=
                    OpenCollectionBridges.MASK_MAP
                            | (openMask & OpenCollectionBridges.MASK_SORTEDMAP);
        }
        if ((openMask & OpenCollectionBridges.MASK_ENTRY) != 0
                && !hasUserImpl(gen, hierarchy, "setValue", 1)) {
            ro |= OpenCollectionBridges.MASK_ENTRY;
        }
        return ro;
    }

    private static boolean hasUserImpl(
            ClassGen gen, LoweringTargets.TypeHierarchyInfo hierarchy, String name, int reqArity) {
        int ownIdx = gen.shape.memberIndex(name);
        if (ownIdx >= 0 && gen.shape.isMethod(ownIdx) && !gen.shape.isPrivate(ownIdx)) {
            List<Integer> ovIds = gen.cls.overloadMethodFunctionIds().get(name);
            if (ovIds != null && !ovIds.isEmpty()) {
                for (int fnId : ovIds) {
                    HirFunction fn = gen.emitter.module.functions().get(fnId);
                    if (acceptsArity(fn, reqArity)) {
                        return true;
                    }
                }
                return false;
            }
            Integer fnId = gen.cls.methodFunctionIds().get(name);
            return fnId != null && acceptsArity(gen.emitter.module.functions().get(fnId), reqArity);
        }
        BridgeHelpers.InheritedDefault def =
                gen.emitter.bridges.findInheritedDefault(hierarchy, name);
        return def != null && openSpecBit(def.providerId()) == 0;
    }

    private static boolean acceptsArity(HirFunction fn, int arity) {
        return arity >= fn.requiredParams() && (fn.restIndex() >= 0 || arity <= fn.params().size());
    }

    private static int openSpecBit(String typeId) {
        if (typeId == null || !typeId.startsWith("std:internal/open_collections@")) {
            return 0;
        }
        int hash = typeId.indexOf('#');
        return switch (typeId.substring(hash + 1)) {
            case "OpenList" -> OpenCollectionBridges.MASK_LIST;
            case "OpenSet" -> OpenCollectionBridges.MASK_SET;
            case "OpenSortedSet" -> OpenCollectionBridges.MASK_SORTEDSET;
            case "OpenMap" -> OpenCollectionBridges.MASK_MAP;
            case "OpenSortedMap" -> OpenCollectionBridges.MASK_SORTEDMAP;
            case "OpenEntry" -> OpenCollectionBridges.MASK_ENTRY;
            default -> 0;
        };
    }

    /**
     * Emits a read-only {@link UnsupportedOperationException} bridge or Java-only collection helper
     * bridge when applicable, returning {@code true} if {@code jm} was handled.
     */
    static boolean tryEmitBridge(
            ClassGen gen,
            Method jm,
            String jvmDesc,
            int openMask,
            int roMask,
            boolean hasCompatibleOwnMethod) {
        if (openMask == 0) {
            return false;
        }
        String name = jm.getName();
        int arity = jm.getParameterCount();

        if (OpenCollectionBridges.isBlockedReadOnlyMutator(roMask, name, arity)) {
            JvmCodeWriter m = beginBridge(gen, name, jvmDesc);
            m.invokestatic(BRIDGES, "unsupported", "()Ljava/lang/UnsupportedOperationException;");
            m.athrow();
            return true;
        }

        if (hasCompatibleOwnMethod) {
            return false;
        }

        if ((openMask
                        & (OpenCollectionBridges.MASK_LIST
                                | OpenCollectionBridges.MASK_SET
                                | OpenCollectionBridges.MASK_SORTEDSET))
                != 0) {
            if ("toArray".equals(name) && "()[Ljava/lang/Object;".equals(jvmDesc)) {
                return emitStatic1(
                        gen,
                        name,
                        jvmDesc,
                        "toArray",
                        "(Ljava/util/Collection;)[Ljava/lang/Object;");
            }
            if ("toArray".equals(name)
                    && "([Ljava/lang/Object;)[Ljava/lang/Object;".equals(jvmDesc)) {
                return emitStatic2Obj(
                        gen,
                        name,
                        jvmDesc,
                        "toArrayTyped",
                        "(Ljava/util/Collection;[Ljava/lang/Object;)[Ljava/lang/Object;");
            }
            if ("containsAll".equals(name) && "(Ljava/util/Collection;)Z".equals(jvmDesc)) {
                return emitStatic2Bool(
                        gen,
                        name,
                        jvmDesc,
                        "containsAll",
                        "(Ljava/util/Collection;Ljava/util/Collection;)Z");
            }
            if ((openMask & OpenCollectionBridges.MASK_LIST) != 0) {
                boolean ro = (roMask & OpenCollectionBridges.MASK_LIST) != 0;
                if ("add".equals(name) && "(Ljava/lang/Object;)Z".equals(jvmDesc)) {
                    return emitStatic2Bool(
                            gen, name, jvmDesc, "listAdd", "(Ljava/util/List;Ljava/lang/Object;)Z");
                }
                if ("addAll".equals(name) && "(Ljava/util/Collection;)Z".equals(jvmDesc)) {
                    return emitStatic2Bool(
                            gen,
                            name,
                            jvmDesc,
                            "listAddAll",
                            "(Ljava/util/List;Ljava/util/Collection;)Z");
                }
                if ("addAll".equals(name) && "(ILjava/util/Collection;)Z".equals(jvmDesc)) {
                    JvmCodeWriter m = beginBridge(gen, name, jvmDesc);
                    m.aload(0);
                    m.iload(1);
                    m.aload(2);
                    m.invokestatic(
                            BRIDGES, "listAddAllAt", "(Ljava/util/List;ILjava/util/Collection;)Z");
                    m.ireturn();
                    return true;
                }
                if ("removeAll".equals(name) && "(Ljava/util/Collection;)Z".equals(jvmDesc)) {
                    return emitStatic2Bool(
                            gen,
                            name,
                            jvmDesc,
                            "listRemoveAll",
                            "(Ljava/util/List;Ljava/util/Collection;)Z");
                }
                if ("retainAll".equals(name) && "(Ljava/util/Collection;)Z".equals(jvmDesc)) {
                    return emitStatic2Bool(
                            gen,
                            name,
                            jvmDesc,
                            "listRetainAll",
                            "(Ljava/util/List;Ljava/util/Collection;)Z");
                }
                if ("listIterator".equals(name) && "()Ljava/util/ListIterator;".equals(jvmDesc)) {
                    return emitStatic1(
                            gen,
                            name,
                            jvmDesc,
                            ro ? "listIteratorReadOnly" : "listIterator",
                            "(Ljava/util/List;)Ljava/util/ListIterator;");
                }
                if ("listIterator".equals(name) && "(I)Ljava/util/ListIterator;".equals(jvmDesc)) {
                    JvmCodeWriter m = beginBridge(gen, name, jvmDesc);
                    m.aload(0);
                    m.iload(1);
                    m.invokestatic(
                            BRIDGES,
                            ro ? "listIteratorAtReadOnly" : "listIteratorAt",
                            "(Ljava/util/List;I)Ljava/util/ListIterator;");
                    m.areturn();
                    return true;
                }
            } else {
                if ("removeAll".equals(name) && "(Ljava/util/Collection;)Z".equals(jvmDesc)) {
                    return emitStatic2Bool(
                            gen,
                            name,
                            jvmDesc,
                            "setRemoveAll",
                            "(Ljava/util/Collection;Ljava/util/Collection;)Z");
                }
                if ("retainAll".equals(name) && "(Ljava/util/Collection;)Z".equals(jvmDesc)) {
                    return emitStatic2Bool(
                            gen,
                            name,
                            jvmDesc,
                            "setRetainAll",
                            "(Ljava/util/Collection;Ljava/util/Collection;)Z");
                }
            }
        }
        if ((openMask & OpenCollectionBridges.MASK_SORTEDSET) != 0) {
            boolean ro =
                    (roMask
                                    & (OpenCollectionBridges.MASK_SET
                                            | OpenCollectionBridges.MASK_SORTEDSET))
                            != 0;
            if ("subSet".equals(name)
                    && "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/util/SortedSet;"
                            .equals(jvmDesc)) {
                return emitRange2(
                        gen,
                        name,
                        jvmDesc,
                        "subSet",
                        "(Ljava/util/SortedSet;Ljava/lang/Object;Ljava/lang/Object;Z)Ljava/util/SortedSet;",
                        ro);
            }
            if ("headSet".equals(name)
                    && "(Ljava/lang/Object;)Ljava/util/SortedSet;".equals(jvmDesc)) {
                return emitRange1(
                        gen,
                        name,
                        jvmDesc,
                        "headSet",
                        "(Ljava/util/SortedSet;Ljava/lang/Object;Z)Ljava/util/SortedSet;",
                        ro);
            }
            if ("tailSet".equals(name)
                    && "(Ljava/lang/Object;)Ljava/util/SortedSet;".equals(jvmDesc)) {
                return emitRange1(
                        gen,
                        name,
                        jvmDesc,
                        "tailSet",
                        "(Ljava/util/SortedSet;Ljava/lang/Object;Z)Ljava/util/SortedSet;",
                        ro);
            }
        }
        if ((openMask & OpenCollectionBridges.MASK_SORTEDMAP) != 0) {
            boolean ro =
                    (roMask
                                    & (OpenCollectionBridges.MASK_MAP
                                            | OpenCollectionBridges.MASK_SORTEDMAP))
                            != 0;
            if ("subMap".equals(name)
                    && "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/util/SortedMap;"
                            .equals(jvmDesc)) {
                return emitRange2(
                        gen,
                        name,
                        jvmDesc,
                        "subMap",
                        "(Ljava/util/SortedMap;Ljava/lang/Object;Ljava/lang/Object;Z)Ljava/util/SortedMap;",
                        ro);
            }
            if ("headMap".equals(name)
                    && "(Ljava/lang/Object;)Ljava/util/SortedMap;".equals(jvmDesc)) {
                return emitRange1(
                        gen,
                        name,
                        jvmDesc,
                        "headMap",
                        "(Ljava/util/SortedMap;Ljava/lang/Object;Z)Ljava/util/SortedMap;",
                        ro);
            }
            if ("tailMap".equals(name)
                    && "(Ljava/lang/Object;)Ljava/util/SortedMap;".equals(jvmDesc)) {
                return emitRange1(
                        gen,
                        name,
                        jvmDesc,
                        "tailMap",
                        "(Ljava/util/SortedMap;Ljava/lang/Object;Z)Ljava/util/SortedMap;",
                        ro);
            }
        }
        return false;
    }

    private static JvmCodeWriter beginBridge(ClassGen gen, String name, String jvmDesc) {
        gen.emittedMethodSignatures.add(name + jvmDesc);
        return gen.writer.beginMethod(ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE, name, jvmDesc);
    }

    private static boolean emitStatic1(
            ClassGen gen, String name, String jvmDesc, String helper, String helperDesc) {
        JvmCodeWriter m = beginBridge(gen, name, jvmDesc);
        m.aload(0);
        m.invokestatic(BRIDGES, helper, helperDesc);
        m.areturn();
        return true;
    }

    private static boolean emitStatic2Obj(
            ClassGen gen, String name, String jvmDesc, String helper, String helperDesc) {
        JvmCodeWriter m = beginBridge(gen, name, jvmDesc);
        m.aload(0);
        m.aload(1);
        m.invokestatic(BRIDGES, helper, helperDesc);
        m.areturn();
        return true;
    }

    private static boolean emitStatic2Bool(
            ClassGen gen, String name, String jvmDesc, String helper, String helperDesc) {
        JvmCodeWriter m = beginBridge(gen, name, jvmDesc);
        m.aload(0);
        m.aload(1);
        m.invokestatic(BRIDGES, helper, helperDesc);
        m.ireturn();
        return true;
    }

    private static boolean emitRange1(
            ClassGen gen,
            String name,
            String jvmDesc,
            String helper,
            String helperDesc,
            boolean ro) {
        JvmCodeWriter m = beginBridge(gen, name, jvmDesc);
        m.aload(0);
        m.aload(1);
        if (ro) {
            m.iconst_1();
        } else {
            m.iconst_0();
        }
        m.invokestatic(BRIDGES, helper, helperDesc);
        m.areturn();
        return true;
    }

    private static boolean emitRange2(
            ClassGen gen,
            String name,
            String jvmDesc,
            String helper,
            String helperDesc,
            boolean ro) {
        JvmCodeWriter m = beginBridge(gen, name, jvmDesc);
        m.aload(0);
        m.aload(1);
        m.aload(2);
        if (ro) {
            m.iconst_1();
        } else {
            m.iconst_0();
        }
        m.invokestatic(BRIDGES, helper, helperDesc);
        m.areturn();
        return true;
    }
}
