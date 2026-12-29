package org.babblelang.ir.hir;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.JvmMethodNames;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.typed.TypedTypeRef;
import org.babblelang.common.ClassShape;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Pass 1 discovery, Pass 2 declaration lowering (functions, classes, objects, interfaces, static
 * blocks, type references), and module export/hierarchy collection for {@link HirBuilder} ({@code
 * BIP053-I1}, AST-free).
 */
final class HirDeclLowerer {
    private final HirBuilder builder;
    private final java.util.Deque<Integer> activeTypeDeclStack = new ArrayDeque<>();
    private final Map<Integer, Integer> functionEnclosingTypeDeclIds = new LinkedHashMap<>();
    private final Map<Integer, String> functionLambdaOwnerJvmNames = new LinkedHashMap<>();
    private final Set<Integer> functionLambdaOwnerInterfaces = new HashSet<>();

    HirDeclLowerer(HirBuilder builder) {
        this.builder = builder;
    }

    // ---------------------------------------------------------------- Pass 1: discovery

    private static final Set<String> RESERVED_HOLDER_METHOD_NAMES =
            Set.of(
                    "run",
                    "getClass",
                    "notify",
                    "notifyAll",
                    "wait",
                    "clone",
                    "finalize",
                    "equals",
                    "hashCode",
                    "toString");

    void discoverAll() {
        Set<Integer> seenTypes = new HashSet<>();
        Set<Integer> seenCallables = new HashSet<>();
        for (TypedExpr stmt : builder.tree.topLevelStatements()) {
            discoverExpr(stmt, seenTypes, seenCallables);
        }

        // Assign 1-to-1 package class names (<pkg>/<Name>, or <pkg>/<Name>$<idx> for local,
        // anonymous, or duplicate declarations) across all interfaces and classes (BIP065-D7).
        int lastSlash = builder.className.lastIndexOf('/');
        String pkgPrefix = lastSlash >= 0 ? builder.className.substring(0, lastSlash + 1) : "";
        String holderSimple =
                lastSlash >= 0 ? builder.className.substring(lastSlash + 1) : builder.className;
        Set<String> usedLowerSimpleNames = new HashSet<>();
        usedLowerSimpleNames.add(holderSimple.toLowerCase(Locale.ROOT));
        usedLowerSimpleNames.add("module");

        Map<String, Integer> topLevelTypeCounts = new LinkedHashMap<>();
        for (int tid : builder.orderedInterfaces) {
            TypedTypeDecl decl = builder.tree.typeDecl(tid);
            if (isNamedTopLevelType(decl)) {
                topLevelTypeCounts.merge(decl.name().toLowerCase(Locale.ROOT), 1, Integer::sum);
            }
        }
        for (int tid : builder.orderedClasses) {
            TypedTypeDecl decl = builder.tree.typeDecl(tid);
            if (isNamedTopLevelType(decl)) {
                topLevelTypeCounts.merge(decl.name().toLowerCase(Locale.ROOT), 1, Integer::sum);
            }
        }

        int[] collisionSeq = {0};
        for (int tid : builder.orderedInterfaces) {
            TypedTypeDecl decl = builder.tree.typeDecl(tid);
            ClassShape shape = builder.lowering.shape(tid);
            if (shape != null) {
                String jvmName =
                        assignTypeJvmName(
                                decl,
                                pkgPrefix,
                                topLevelTypeCounts,
                                usedLowerSimpleNames,
                                collisionSeq);
                builder.ownInterfaceJvmNames.put(shape.id(), jvmName);
                builder.allInterfaceJvmNames.put(shape.id(), jvmName);
            }
        }
        Map<Integer, String> assignedClassNames =
                new LinkedHashMap<>(builder.orderedClasses.size() * 2);
        for (int tid : builder.orderedClasses) {
            TypedTypeDecl decl = builder.tree.typeDecl(tid);
            ClassShape shape = builder.lowering.shape(tid);
            String jvmName =
                    assignTypeJvmName(
                            decl,
                            pkgPrefix,
                            topLevelTypeCounts,
                            usedLowerSimpleNames,
                            collisionSeq);
            assignedClassNames.put(tid, jvmName);
            if (shape != null && (decl.isStaticTopLevel() || decl.isEnum())) {
                builder.ownClassJvmNames.put(shape.id(), jvmName);
                builder.allClassJvmNames.put(shape.id(), jvmName);
            }
        }

        // Compute compiled JVM names and implemented interfaces for every class/object.
        for (int tid : builder.orderedClasses) {
            ClassShape shape = builder.lowering.shape(tid);
            List<Class<?>> javaIfaces = implementableJavaInterfaces(shape);
            List<String> implemented = implementedInterfaces(shape, javaIfaces);
            builder.classJavaInterfaces.put(tid, javaIfaces);
            builder.classImplementedJvm.put(tid, implemented);
            String name = assignedClassNames.get(tid);
            builder.compiledClassJvmNames.put(tid, name);
            if (shape != null) {
                builder.localClassJvmNamesById.put(shape.id(), name);
                builder.localClassIdsByShapeId.put(shape.id(), builder.classIds.get(tid));
            }
        }

        // Assign JVM method names & owning compiled class for every function literal.
        Map<String, Integer> overloadMemberCounters = new LinkedHashMap<>();
        Map<String, Integer> topOverloadCounters = new LinkedHashMap<>();
        Map<String, Integer> staticOverloadCounters = new LinkedHashMap<>();
        Map<Integer, Set<String>> ownerUsedMethodSigs = new HashMap<>();
        Set<String> usedHolderMethodSigs = new HashSet<>();
        usedHolderMethodSigs.add(
                "run(Lorg/babblelang/runtime/jvm/ScriptRuntime;Lorg/babblelang/runtime/jvm/Namespace;)");
        for (int cid : builder.orderedFunctions) {
            TypedCallable fn = builder.tree.callable(cid);
            int ownerCls = findCompiledMethodOwnerClassId(fn);
            builder.methodOwnerClassIds.put(cid, ownerCls);
            if (ownerCls >= 0) {
                String member = fn.memberName();
                builder.methodMemberNames.put(cid, member);
                TypedTypeDecl ownerDecl = builder.tree.typeDecl(fn.ownerTypeDeclId());
                var td = ownerDecl != null ? ownerDecl.typeDescriptor() : null;
                String key;
                if (fn.isOverloadAlt()) {
                    int idx =
                            overloadMemberCounters.merge(ownerCls + ":" + member, 1, Integer::sum)
                                    - 1;
                    key = member + "$" + idx;
                } else {
                    key = member;
                }
                String resolved = td != null ? td.methodJvmNames.get(key) : null;
                builder.functionJvmNames.put(cid, resolved != null ? resolved : "m$" + key);
            } else {
                String name = fn.displayName();
                int idx = builder.functionCount++;
                if (fn.isStaticMethod() && fn.memberName() != null && fn.ownerTypeDeclId() > 0) {
                    int staticTid = fn.ownerTypeDeclId();
                    String staticOwnerJvm = resolveEnclosingLambdaOwnerJvm(staticTid);
                    if (staticOwnerJvm != null) {
                        functionLambdaOwnerJvmNames.put(cid, staticOwnerJvm);
                        TypedTypeDecl ownerDecl = builder.tree.typeDecl(staticTid);
                        if (ownerDecl != null && ownerDecl.isInterface()) {
                            functionLambdaOwnerInterfaces.add(cid);
                        }
                        Set<String> usedSigs =
                                ownerUsedMethodSigs.computeIfAbsent(
                                        staticTid, this::seedOwnerUsedMethodSigs);
                        int altIdx =
                                fn.isOverloadAlt()
                                        ? staticOverloadCounters.merge(
                                                        staticTid + ":" + fn.memberName(),
                                                        1,
                                                        Integer::sum)
                                                - 1
                                        : -1;
                        String paramKey = topLevelHolderParamKey(fn);
                        builder.functionJvmNames.put(
                                cid,
                                JvmMethodNames.assignStaticOwnerMethodName(
                                        fn.memberName(),
                                        paramKey,
                                        ownerDecl != null && ownerDecl.isEnum(),
                                        altIdx,
                                        usedSigs));
                        continue;
                    }
                }
                boolean ifaceDefault = isInterfaceDefaultCallable(fn);
                int enclosingTid =
                        ifaceDefault
                                ? fn.ownerTypeDeclId()
                                : functionEnclosingTypeDeclIds.getOrDefault(cid, -1);
                String ownerJvm = resolveEnclosingLambdaOwnerJvm(enclosingTid);
                if (ownerJvm != null) {
                    functionLambdaOwnerJvmNames.put(cid, ownerJvm);
                    TypedTypeDecl encDecl = builder.tree.typeDecl(enclosingTid);
                    if (encDecl != null && encDecl.isInterface()) {
                        functionLambdaOwnerInterfaces.add(cid);
                    }
                    if (ifaceDefault) {
                        String m =
                                Objects.requireNonNullElse(
                                        sanitizeMethodPrefix(fn.memberName()), "default");
                        builder.functionJvmNames.put(cid, "lambda$default$" + idx + "$" + m);
                    } else if (name != null) {
                        String s = Objects.requireNonNullElse(sanitizeMethodPrefix(name), "fn");
                        builder.functionJvmNames.put(cid, "lambda$fn$" + idx + "$" + s);
                    } else {
                        String enclosing = enclosingSymbolName(fn);
                        builder.functionJvmNames.put(
                                cid,
                                enclosing != null
                                        ? "lambda$" + enclosing + "$" + idx
                                        : "lambda$" + idx);
                    }
                } else if (name != null && !name.isEmpty()) {
                    if (fn.enclosingCallableId() <= 0) {
                        builder.functionJvmNames.put(
                                cid,
                                assignTopLevelHolderMethodName(
                                        fn, name, idx, usedHolderMethodSigs, topOverloadCounters));
                    } else {
                        String s = Objects.requireNonNullElse(sanitizeMethodPrefix(name), "fn");
                        builder.functionJvmNames.put(cid, "lambda$fn$" + idx + "$" + s);
                    }
                } else {
                    String enclosing = enclosingSymbolName(fn);
                    builder.functionJvmNames.put(
                            cid,
                            enclosing != null
                                    ? "lambda$" + enclosing + "$" + idx
                                    : "lambda$" + idx);
                }
            }
        }
    }

    private Set<String> seedOwnerUsedMethodSigs(int ownerTid) {
        Set<String> sigs = new HashSet<>();
        TypedTypeDecl decl = builder.tree.typeDecl(ownerTid);
        if (decl == null) {
            return sigs;
        }
        ClassShape shape = builder.lowering.shape(ownerTid);
        if (!decl.isInterface()) {
            Map<String, Integer> ovIdx = new HashMap<>();
            var td = decl.typeDescriptor();
            for (TypedCallable mc : decl.methods()) {
                String mMember = mc.memberName();
                if (mMember == null) {
                    continue;
                }
                String key =
                        mc.isOverloadAlt()
                                ? mMember + "$" + (ovIdx.merge(mMember, 1, Integer::sum) - 1)
                                : mMember;
                String resolved = td != null ? td.methodJvmNames.get(key) : null;
                String mName = resolved != null ? resolved : "m$" + key;
                String pk = topLevelHolderParamKey(mc);
                sigs.add(mName + pk);
                boolean hasOpt = false;
                for (TypedParam p : mc.params()) {
                    if (p.defaultValue() != null) {
                        hasOpt = true;
                        break;
                    }
                }
                if (hasOpt && !pk.startsWith("([Ljava/lang/Object;") && pk.length() >= 3) {
                    sigs.add(mName + pk.substring(0, pk.length() - 2) + ")");
                }
            }
        }
        LoweringTargets.TypeHierarchyInfo hierarchy =
                shape != null ? builder.tree.resolveTypeHierarchy(shape.id()) : null;
        if (hierarchy != null) {
            for (Map.Entry<String, LoweringTargets.MemberSpec> me :
                    hierarchy.interfaceMembers().entrySet()) {
                String memberName = me.getKey();
                LoweringTargets.MemberSpec spec = me.getValue();
                if (spec.callable() && spec.declaredSignature() != null) {
                    LoweringTargets.FunctionSignature sig = spec.declaredSignature();
                    String iName = JvmMethodNames.interfaceBaseMethodName(memberName, sig);
                    sigs.add(iName + resolvedSigParamKey(sig, true));
                    if (sig.hasOptionalMask()) {
                        sigs.add(iName + resolvedSigParamKey(sig, false));
                    }
                    if (spec.unboxedCompanion() != null
                            && spec.unboxedCompanion().unboxedSignature() != null) {
                        sigs.add(
                                iName
                                        + LoweringTargets.UnboxedCompanionSpec.SUFFIX
                                        + resolvedSigParamKey(
                                                spec.unboxedCompanion().unboxedSignature(), false));
                    }
                } else if (spec.isOverloaded()) {
                    List<LoweringTargets.FunctionSignature> oSigs = spec.overloadSignatures();
                    List<String> iNames =
                            JvmMethodNames.resolveInterfaceOverloadMethodNames(memberName, oSigs);
                    for (int k = 0; k < oSigs.size(); k++) {
                        LoweringTargets.FunctionSignature sig = oSigs.get(k);
                        sigs.add(iNames.get(k) + resolvedSigParamKey(sig, true));
                        if (sig.hasOptionalMask()) {
                            sigs.add(iNames.get(k) + resolvedSigParamKey(sig, false));
                        }
                    }
                }
            }
            Set<Class<?>> javaIfaces = new LinkedHashSet<>(hierarchy.allJavaInterfaces());
            javaIfaces.addAll(builder.classJavaInterfaces.getOrDefault(ownerTid, List.of()));
            for (Class<?> jc : javaIfaces) {
                if (jc == null || !jc.isInterface() || !JavaTypes.isAccessible(jc)) {
                    continue;
                }
                for (Method jm : jc.getMethods()) {
                    if (!Modifier.isStatic(jm.getModifiers())) {
                        sigs.add(jm.getName() + JvmMethodNames.javaParamDescriptorKey(jm));
                    }
                }
            }
        }
        if (decl.isEnum()) {
            sigs.add("values()");
            sigs.add("valueOf(Ljava/lang/String;)");
            sigs.add("enumValues()");
            sigs.add("m$values()");
            sigs.add("m$valueOf(Ljava/lang/String;)");
            sigs.add("m$fromValueBoxed(Ljava/lang/Object;)");
            sigs.add("$bindRuntime(Lorg/babblelang/runtime/jvm/BabbleClass;)");
            sigs.add("$registerStatics(Lorg/babblelang/runtime/jvm/BabbleClass;)");
            if (decl.typeDescriptor() != null && decl.typeDescriptor().hasEnumValue()) {
                PrimitiveKind vk = PrimitiveKind.of(decl.typeDescriptor().enumValueType);
                String vDesc = jvmDescriptorForEnumValue(decl.typeDescriptor().enumValueType, vk);
                sigs.add("m$fromValue(" + vDesc + ")");
            }
        }
        return sigs;
    }

    private String resolvedSigParamKey(LoweringTargets.FunctionSignature sig, boolean includeMask) {
        if (sig == null || !sig.hasSpec()) {
            return "([Ljava/lang/Object;[Ljava/lang/String;Lorg/babblelang/common/CallSite;)";
        }
        StringBuilder sb = new StringBuilder("(");
        PrimitiveKind[] kinds = sig.parameterKinds();
        for (int i = 0; i < kinds.length; i++) {
            sb.append(
                    kinds[i].isPrimitive()
                            ? NominalRefTypes.primitiveDesc(kinds[i])
                            : resolveHolderParamDesc(sig.parameterJvmDescriptor(i)));
        }
        if (includeMask && sig.hasOptionalMask()) {
            sb.append(sig.isLongOptionalMask() ? 'J' : 'I');
        }
        sb.append(')');
        return sb.toString();
    }

    private static boolean isNamedTopLevelType(TypedTypeDecl decl) {
        return (decl.isStaticTopLevel() || decl.isEnum()) && decl.name() != null;
    }

    private static String assignTypeJvmName(
            TypedTypeDecl decl,
            String pkgPrefix,
            Map<String, Integer> topLevelTypeCounts,
            Set<String> usedLowerSimpleNames,
            int[] collisionSeq) {
        if (isNamedTopLevelType(decl)) {
            String raw = decl.name();
            String lower = raw.toLowerCase(Locale.ROOT);
            if (topLevelTypeCounts.getOrDefault(lower, 0) == 1 && usedLowerSimpleNames.add(lower)) {
                return pkgPrefix + raw;
            }
        }
        String fallback =
                switch (decl.kind()) {
                    case INTERFACE -> "interface";
                    case VALUE_CLASS -> "record";
                    case ENUM -> "enum";
                    case CLASS -> "class";
                };
        String base = Objects.requireNonNullElse(decl.name(), fallback);
        while (true) {
            int seq = collisionSeq[0]++;
            String candidate = base + "$" + seq;
            if (usedLowerSimpleNames.add(candidate.toLowerCase(Locale.ROOT))) {
                return pkgPrefix + candidate;
            }
        }
    }

    private String assignTopLevelHolderMethodName(
            TypedCallable fn,
            String name,
            int idx,
            Set<String> usedHolderMethodSigs,
            Map<String, Integer> topOverloadCounters) {
        if (name.startsWith("$") || RESERVED_HOLDER_METHOD_NAMES.contains(name)) {
            return "fn$" + idx + "$" + name;
        }
        String paramKey = topLevelHolderParamKey(fn);
        int altIdx = fn.isOverloadAlt() ? topOverloadCounters.merge(name, 1, Integer::sum) - 1 : -1;
        if (usedHolderMethodSigs.add(name + paramKey)) {
            return name;
        }
        if (altIdx >= 0) {
            String altName = name + "$" + altIdx;
            if (usedHolderMethodSigs.add(altName + paramKey)) {
                return altName;
            }
        }
        String escaped = "fn$" + idx + "$" + name;
        usedHolderMethodSigs.add(escaped + paramKey);
        return escaped;
    }

    private String topLevelHolderParamKey(TypedCallable fn) {
        List<TypedParam> rawParams = fn.params();
        int slots = 0;
        int optionalCount = 0;
        for (TypedParam p : rawParams) {
            slots += builder.lowering.bindingKind(p.binding()).slots();
            if (p.defaultValue() != null) {
                optionalCount++;
            }
        }
        if (optionalCount > 32) {
            slots += 2;
        } else if (optionalCount > 0) {
            slots += 1;
        }
        if (slots > HirFunction.MAX_TYPED_SLOTS || optionalCount > 64) {
            return "([Ljava/lang/Object;[Ljava/lang/String;Lorg/babblelang/common/CallSite;)";
        }
        StringBuilder sb = new StringBuilder("(");
        int packRestIdx = fn.packRestIndex();
        for (int i = 0; i < rawParams.size(); i++) {
            TypedParam p = rawParams.get(i);
            PrimitiveKind pk = builder.lowering.bindingKind(p.binding());
            String nominal =
                    (p.isRest()
                                    || i == fn.restIndex()
                                    || i == packRestIdx
                                    || p.type() instanceof TypeVar)
                            ? NominalRefTypes.OBJECT_DESC
                            : NominalRefTypes.encodeParamOrReturn(p.type(), pk);
            sb.append(resolveHolderParamDesc(nominal));
        }
        if (optionalCount > 32) {
            sb.append('J');
        } else if (optionalCount > 0) {
            sb.append('I');
        }
        sb.append(')');
        return sb.toString();
    }

    private String resolveHolderParamDesc(String desc) {
        int dims = 0;
        while (dims < desc.length() && desc.charAt(dims) == '[') {
            dims++;
        }
        String elem = dims > 0 ? desc.substring(dims) : desc;
        String resolvedElem;
        if (elem.startsWith(NominalRefTypes.CLASS_PREFIX) && elem.endsWith(";")) {
            String typeId =
                    elem.substring(NominalRefTypes.CLASS_PREFIX.length(), elem.length() - 1);
            String jvm = builder.allClassJvmNames.get(typeId);
            resolvedElem = jvm != null ? "L" + jvm + ";" : NominalRefTypes.OBJECT_DESC;
        } else if (elem.startsWith(NominalRefTypes.INTERFACE_PREFIX) && elem.endsWith(";")) {
            String typeId =
                    elem.substring(NominalRefTypes.INTERFACE_PREFIX.length(), elem.length() - 1);
            String jvm = builder.allInterfaceJvmNames.get(typeId);
            resolvedElem = jvm != null ? "L" + jvm + ";" : NominalRefTypes.OBJECT_DESC;
        } else {
            resolvedElem = elem;
        }
        return dims > 0 ? "[".repeat(dims) + resolvedElem : resolvedElem;
    }

    private boolean isInterfaceDefaultCallable(TypedCallable fn) {
        return !fn.isStaticMethod()
                && fn.memberName() != null
                && fn.ownerTypeDeclId() > 0
                && builder.tree.typeDecl(fn.ownerTypeDeclId()) != null
                && builder.tree.typeDecl(fn.ownerTypeDeclId()).isInterface();
    }

    private String resolveEnclosingLambdaOwnerJvm(int enclosingTid) {
        if (enclosingTid <= 0) {
            return null;
        }
        TypedTypeDecl decl = builder.tree.typeDecl(enclosingTid);
        if (decl == null) {
            return null;
        }
        if (decl.isInterface()) {
            ClassShape shape = builder.lowering.shape(enclosingTid);
            return shape != null ? builder.ownInterfaceJvmNames.get(shape.id()) : null;
        }
        return builder.compiledClassJvmNames.get(enclosingTid);
    }

    private String enclosingSymbolName(TypedCallable fn) {
        int parentId = fn.enclosingCallableId();
        while (parentId >= 0) {
            TypedCallable parent = builder.tree.callable(parentId);
            if (parent == null) {
                break;
            }
            if (parent.memberName() != null && !parent.memberName().isEmpty()) {
                return sanitizeMethodPrefix(parent.memberName());
            }
            if (parent.displayName() != null && !parent.displayName().isEmpty()) {
                return sanitizeMethodPrefix(parent.displayName());
            }
            parentId = parent.enclosingCallableId();
        }
        return null;
    }

    private static String sanitizeMethodPrefix(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isJavaIdentifierPart(c) && c != '$') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    private void discoverExpr(TypedExpr expr, Set<Integer> seenTypes, Set<Integer> seenCallables) {
        if (expr == null) {
            return;
        }
        if (expr instanceof TypedExpr.TypeDeclExpr tde) {
            int tid = tde.typeDeclId();
            if (!seenTypes.add(tid)) {
                return;
            }
            TypedTypeDecl decl = builder.tree.typeDecl(tid);
            if (decl == null) {
                return;
            }
            if (decl.isInterface()) {
                int id = builder.nextOwnerId++;
                builder.interfaceIds.put(tid, id);
                builder.orderedInterfaces.add(tid);
                activeTypeDeclStack.push(tid);
                try {
                    for (TypedExpr stmt : decl.bodyStatements()) {
                        discoverExpr(stmt, seenTypes, seenCallables);
                    }
                } finally {
                    activeTypeDeclStack.pop();
                }
                activeTypeDeclStack.push(tid);
                try {
                    for (TypedExpr stmt : decl.staticStatements()) {
                        discoverExpr(stmt, seenTypes, seenCallables);
                    }
                } finally {
                    activeTypeDeclStack.pop();
                }
            } else {
                int id = builder.nextOwnerId++;
                builder.classIds.put(tid, id);
                builder.orderedClasses.add(tid);
                activeTypeDeclStack.push(-1);
                try {
                    for (TypedTypeDecl.TypedEnumConstant c : decl.enumConstants()) {
                        discoverExpr(c.initExpr(), seenTypes, seenCallables);
                    }
                } finally {
                    activeTypeDeclStack.pop();
                }
                activeTypeDeclStack.push(tid);
                try {
                    for (TypedCallable m : decl.methods()) {
                        discoverCallable(m, seenTypes, seenCallables);
                    }
                } finally {
                    activeTypeDeclStack.pop();
                }
                activeTypeDeclStack.push(tid);
                try {
                    for (TypedCallable m : decl.staticMethods()) {
                        discoverCallable(m, seenTypes, seenCallables);
                    }
                } finally {
                    activeTypeDeclStack.pop();
                }
                activeTypeDeclStack.push(tid);
                try {
                    for (TypedCallable init : decl.inits()) {
                        if (init.kind() == TypedCallable.CallableKind.PRIMARY_CTOR) {
                            for (TypedParam p : init.params()) {
                                discoverExpr(p.defaultValue(), seenTypes, seenCallables);
                            }
                        }
                    }
                    for (TypedExpr stmt : decl.bodyStatements()) {
                        discoverExpr(stmt, seenTypes, seenCallables);
                    }
                } finally {
                    activeTypeDeclStack.pop();
                }
                activeTypeDeclStack.push(tid);
                try {
                    for (TypedExpr stmt : decl.staticStatements()) {
                        discoverExpr(stmt, seenTypes, seenCallables);
                    }
                } finally {
                    activeTypeDeclStack.pop();
                }
            }
            return;
        }
        if (expr instanceof TypedExpr.NoOp noOp && noOp.initCallableId() > 0) {
            int initCid = noOp.initCallableId();
            TypedCallable initC = builder.tree.callable(initCid);
            if (initC != null) {
                if (initC.kind() == TypedCallable.CallableKind.SECONDARY_CTOR) {
                    builder.initIds.put(initCid, builder.nextOwnerId++);
                    for (TypedParam p : initC.params()) {
                        discoverExpr(p.defaultValue(), seenTypes, seenCallables);
                    }
                }
                discoverExpr(initC.body(), seenTypes, seenCallables);
            }
            return;
        }
        if (expr instanceof TypedExpr.Lambda lam) {
            int cid = lam.callableId();
            if (!seenCallables.add(cid)) {
                return;
            }
            int id = builder.nextOwnerId++;
            builder.functionIds.put(cid, id);
            builder.orderedFunctions.add(cid);
            Integer activeTid = activeTypeDeclStack.peek();
            if (activeTid != null && activeTid > 0) {
                functionEnclosingTypeDeclIds.put(cid, activeTid);
            }
            TypedCallable fn = builder.tree.callable(cid);
            if (fn != null) {
                for (TypedParam p : fn.params()) {
                    discoverExpr(p.defaultValue(), seenTypes, seenCallables);
                }
                discoverExpr(fn.body(), seenTypes, seenCallables);
            }
            return;
        }
        TypedTreeWalk.forEachChild(expr, child -> discoverExpr(child, seenTypes, seenCallables));
    }

    private void discoverCallable(
            TypedCallable fn, Set<Integer> seenTypes, Set<Integer> seenCallables) {
        if (fn == null || !seenCallables.add(fn.id())) {
            return;
        }
        int id = builder.nextOwnerId++;
        builder.functionIds.put(fn.id(), id);
        builder.orderedFunctions.add(fn.id());
        for (TypedParam p : fn.params()) {
            discoverExpr(p.defaultValue(), seenTypes, seenCallables);
        }
        discoverExpr(fn.body(), seenTypes, seenCallables);
    }

    static String jvmDescriptorForEnumValue(
            org.babblelang.analysis.model.Type valType, PrimitiveKind kind) {
        if (kind != null && kind.isPrimitive()) {
            return switch (kind) {
                case BYTE -> "B";
                case SHORT -> "S";
                case INT -> "I";
                case LONG -> "J";
                case FLOAT16, BFLOAT16 -> "S";
                case FLOAT -> "F";
                case DOUBLE -> "D";
                case BOOL -> "Z";
                case CHAR -> "C";
                case NONE -> "Ljava/lang/Object;";
            };
        }
        if (valType == org.babblelang.analysis.model.Type.STRING) {
            return "Ljava/lang/String;";
        }
        return "Ljava/lang/Object;";
    }

    private void collectOverloadFunctionIds(TypedExpr.OverloadLiteral ov, List<Integer> out) {
        for (TypedExpr op : ov.alternatives()) {
            if (op instanceof TypedExpr.Lambda lam) {
                out.add(builder.functionIds.get(lam.callableId()));
            } else if (op instanceof TypedExpr.OverloadLiteral nested) {
                collectOverloadFunctionIds(nested, out);
            } else {
                out.add(-1);
            }
        }
    }

    private int findCompiledMethodOwnerClassId(TypedCallable fn) {
        int ownerTid = fn.ownerTypeDeclId();
        if (ownerTid <= 0 || fn.isStaticMethod() || fn.memberName() == null) {
            return -1;
        }
        TypedTypeDecl ownerDecl = builder.tree.typeDecl(ownerTid);
        if (ownerDecl == null || ownerDecl.isInterface()) {
            return -1;
        }
        ClassShape shape = builder.lowering.shape(ownerTid);
        if (shape == null) {
            return -1;
        }
        int idx = shape.memberIndex(fn.memberName());
        if (idx < 0 || !shape.isMethod(idx)) {
            return -1;
        }
        if (builder.compiledClassJvmNames.containsKey(ownerTid)) {
            return builder.classIds.get(ownerTid);
        }
        return -1;
    }

    private static boolean isCallableParam(
            TypedParam p, LoweringTargets.JavaSamTarget samTarget, String checkedType) {
        if (samTarget != null || (checkedType != null && checkedType.startsWith("fn|"))) {
            return true;
        }
        return isCallableType(p.type(), 0);
    }

    private static boolean isCallableType(Type t, int depth) {
        if (t == null || depth > 8) {
            return false;
        }
        return switch (t) {
            case org.babblelang.analysis.model.FunctionType _, Type.Overloaded _ -> true;
            case Type.TypeAlias ta -> isCallableType(ta.aliased(), depth + 1);
            case Type.Union u -> {
                for (Type m : u.members()) {
                    if (m != Type.NULL && isCallableType(m, depth + 1)) {
                        yield true;
                    }
                }
                yield false;
            }
            case org.babblelang.analysis.model.IntersectionType inter -> {
                for (Type m : inter.members()) {
                    if (isCallableType(m, depth + 1)) {
                        yield true;
                    }
                }
                yield false;
            }
            case org.babblelang.analysis.model.TypeVar tv ->
                    tv.bound() != null && isCallableType(tv.bound(), depth + 1);
            default -> false;
        };
    }

    // ---------------------------------------------------------------- Pass 2: declarations

    HirFunction lowerFunction(int cid) {
        TypedCallable fn = builder.tree.callable(cid);
        int savedFn = builder.currentCallableId;
        builder.currentCallableId = cid;
        builder.pushVarScope();
        try {
            for (org.babblelang.analysis.typed.BindingId cap : fn.capturedBindings()) {
                HirVar hv = builder.hirVar(cap);
                if (hv != null) {
                    builder.bindActiveVar(hv.name(), hv);
                }
            }
            for (TypedParam p : fn.params()) {
                HirVar hv = builder.hirVar(p.binding());
                if (hv != null) {
                    builder.bindActiveVar(p.name(), hv);
                }
            }
            int id = builder.functionIds.get(cid);
            builder.lowering.setHirFnCallableId(id, cid);
            int ownerCls = builder.methodOwnerClassIds.get(cid);
            String memberName = builder.methodMemberNames.get(cid);
            List<TypedParam> rawParams = fn.params();
            List<HirParam> params = new ArrayList<>(rawParams.size());
            int packRestIdx = fn.packRestIndex();
            for (int i = 0; i < rawParams.size(); i++) {
                TypedParam p = rawParams.get(i);
                PrimitiveKind pk = builder.lowering.bindingKind(p.binding());
                String nominalDesc =
                        (p.isRest()
                                        || i == fn.restIndex()
                                        || i == packRestIdx
                                        || p.type() instanceof TypeVar)
                                ? NominalRefTypes.OBJECT_DESC
                                : NominalRefTypes.encodeParamOrReturn(p.type(), pk);
                String checkedType = builder.lowering.bindingCheckedType(p.binding());
                LoweringTargets.JavaSamTarget samTarget =
                        builder.lowering.bindingSamTarget(p.binding());
                params.add(
                        new HirParam(
                                p.name(),
                                builder.hirVar(p.binding()),
                                pk,
                                builder.normalizeWidenRank(
                                        builder.lowering.bindingWidenRank(p.binding())),
                                checkedType,
                                -1,
                                p.defaultValue() != null
                                        ? builder.lowerExpr(p.defaultValue())
                                        : null,
                                samTarget,
                                builder.lowering.paramOwnership(p.binding()),
                                p.isVar(),
                                p.span().line(),
                                nominalDesc,
                                FlagSetHirBuilder.metaFor(builder, p.type()),
                                isCallableParam(p, samTarget, checkedType)));
            }
            TypedExpr.Block fnBlock = HirBuilder.unwrapBlock(fn.body());
            List<HirExpr> body = new ArrayList<>(fnBlock.statements().size());
            for (TypedExpr e : fnBlock.statements()) {
                body.add(builder.lowerExpr(e));
            }
            if (!body.isEmpty()) {
                int last = body.size() - 1;
                body.set(last, builder.wrapJavaSam(body.get(last), fnBlock.nodeId()));
            }
            // Note: for a compiled class method, capturedVars are the enclosing class's captured
            // vars!
            List<HirVar> captured;
            if (ownerCls >= 0) {
                TypedTypeDecl ownerDecl = builder.tree.typeDecl(fn.ownerTypeDeclId());
                captured = builder.hirVars(ownerDecl.capturedBindings());
            } else {
                captured = builder.hirVars(fn.capturedBindings());
            }
            PrimitiveKind retKind = builder.lowering.callableReturnKind(cid);
            Type retType = fn.signature() != null ? fn.signature().result() : null;
            String retNominalDesc =
                    (retType != null && !(retType instanceof TypeVar))
                            ? NominalRefTypes.encodeParamOrReturn(retType, retKind)
                            : NominalRefTypes.primitiveDesc(retKind);
            boolean isInterfaceDefault = ownerCls < 0 && isInterfaceDefaultCallable(fn);
            int ownerIfaceId =
                    isInterfaceDefault
                            ? builder.interfaceIds.getOrDefault(fn.ownerTypeDeclId(), -1)
                            : -1;
            String effMemberName =
                    memberName != null ? memberName : (isInterfaceDefault ? fn.memberName() : null);
            HirFlagSetMeta retFlagSet =
                    retKind.isPrimitive() ? FlagSetHirBuilder.metaFor(builder, retType) : null;
            return new HirFunction(
                    id,
                    fn.displayName(),
                    builder.functionJvmNames.get(cid),
                    ownerCls,
                    effMemberName,
                    fn.isNamespaceScope(),
                    fn.declaredScopeNames().toArray(new String[0]),
                    builder.hirVars(fn.declaredFrameBindings()),
                    captured,
                    params,
                    fn.requiredParams(),
                    fn.keywordOnlyStart(),
                    fn.restIndex(),
                    packRestIdx,
                    retKind,
                    builder.normalizeWidenRank(HirBuilder.outerWidenRank(fn.body())),
                    builder.lowering.callableEffects(cid),
                    body,
                    fn.span().line(),
                    builder.sourceName,
                    retNominalDesc,
                    isInterfaceDefault,
                    ownerIfaceId,
                    functionLambdaOwnerJvmNames.get(cid),
                    functionLambdaOwnerInterfaces.contains(cid),
                    retFlagSet);
        } finally {
            builder.popVarScope();
            builder.currentCallableId = savedFn;
        }
    }

    HirClass lowerClass(int tid) {
        TypedTypeDecl decl = builder.tree.typeDecl(tid);
        int savedFn = builder.currentCallableId;
        builder.currentCallableId = -1;
        try {
            int id = builder.classIds.get(tid);
            ClassShape shape = builder.lowering.shape(tid);
            String jvmName = builder.compiledClassJvmNames.get(tid);
            List<String> implementedJvm = builder.classImplementedJvm.get(tid);
            List<Class<?>> javaIfaces = builder.classJavaInterfaces.get(tid);

            TypedCallable primaryCtor = null;
            List<TypedCallable> explicitInits = new ArrayList<>();
            for (TypedCallable init : decl.inits()) {
                switch (init.kind()) {
                    case PRIMARY_CTOR -> primaryCtor = init;
                    case SECONDARY_CTOR -> explicitInits.add(init);
                    default -> {}
                }
            }
            List<TypedParam> rawPrimaryParams =
                    primaryCtor != null ? primaryCtor.params() : List.of();

            int count = shape.memberCount();
            PrimitiveKind[] memberKinds = new PrimitiveKind[count];
            HirFlagSetMeta[] memberFlagSets = new HirFlagSetMeta[count];
            int[] primDefBits = new int[count];
            Arrays.fill(memberKinds, PrimitiveKind.NONE);
            Arrays.fill(primDefBits, -1);
            if (!rawPrimaryParams.isEmpty()) {
                for (int p = 0; p < shape.parameters().length && p < rawPrimaryParams.size(); p++) {
                    int idx = shape.parameterMember(p);
                    if (idx >= 0 && !shape.isMethod(idx)) {
                        TypedParam tp = rawPrimaryParams.get(p);
                        memberKinds[idx] = builder.lowering.bindingKind(tp.binding());
                        if (memberKinds[idx].isPrimitive()) {
                            memberFlagSets[idx] = FlagSetHirBuilder.metaFor(builder, tp.type());
                        }
                    }
                }
            }
            int bits = 0;
            for (TypedExpr expr : decl.bodyStatements()) {
                if (expr instanceof TypedExpr.LocalDecl def
                        && def.defKind() == LoweringTargets.DefKind.MEMBER) {
                    int idx = def.memberIndex();
                    if (idx >= 0 && !shape.isMethod(idx)) {
                        PrimitiveKind pk = builder.lowering.bindingKind(def.binding());
                        memberKinds[idx] = pk;
                        if (pk.isPrimitive()) {
                            primDefBits[idx] = bits++;
                            memberFlagSets[idx] = FlagSetHirBuilder.metaFor(builder, def.type());
                        }
                    }
                }
            }
            int primDefCount = bits;
            if (decl.isEnum() && decl.typeDescriptor() != null) {
                int ordIdx = shape.memberIndex("ordinal");
                if (ordIdx >= 0 && ordIdx < memberKinds.length) {
                    memberKinds[ordIdx] = PrimitiveKind.INT;
                }
                if (decl.typeDescriptor().hasEnumValue()) {
                    int valIdx = shape.memberIndex("value");
                    if (valIdx >= 0 && valIdx < memberKinds.length) {
                        memberKinds[valIdx] = PrimitiveKind.of(decl.typeDescriptor().enumValueType);
                    }
                }
            }
            int[] halfFlags = null;
            for (int i = 0; i < count; i++) {
                if (memberKinds[i] == PrimitiveKind.FLOAT16
                        || memberKinds[i] == PrimitiveKind.BFLOAT16) {
                    if (halfFlags == null) {
                        halfFlags = new int[count];
                    }
                    halfFlags[i] =
                            memberKinds[i] == PrimitiveKind.FLOAT16
                                    ? ClassShape.FLOAT16_FIELD
                                    : ClassShape.BFLOAT16_FIELD;
                }
            }
            if (halfFlags != null) {
                shape = shape.withExtraMemberFlags(halfFlags);
            }

            Map<String, Integer> methodFnIds = new LinkedHashMap<>();
            Map<String, List<Integer>> overloadMethodFnIds = new LinkedHashMap<>();
            for (TypedExpr expr : decl.bodyStatements()) {
                if (expr instanceof TypedExpr.LocalDecl def
                        && def.defKind() == LoweringTargets.DefKind.MEMBER
                        && def.memberIndex() >= 0
                        && shape.isMethod(def.memberIndex())) {
                    if (def.init() instanceof TypedExpr.Lambda lam) {
                        methodFnIds.put(def.name(), builder.functionIds.get(lam.callableId()));
                    } else if (def.init() instanceof TypedExpr.OverloadLiteral ov) {
                        List<Integer> ids = new ArrayList<>();
                        collectOverloadFunctionIds(ov, ids);
                        overloadMethodFnIds.put(def.name(), ids);
                    }
                }
            }

            List<HirParam> params = new ArrayList<>(rawPrimaryParams.size());
            String[] paramNames = shape.parameters();
            for (int i = 0; i < rawPrimaryParams.size(); i++) {
                TypedParam p = rawPrimaryParams.get(i);
                PrimitiveKind pk = builder.lowering.bindingKind(p.binding());
                String nominalDesc =
                        (p.isRest() || p.type() instanceof TypeVar)
                                ? NominalRefTypes.OBJECT_DESC
                                : NominalRefTypes.encodeParamOrReturn(p.type(), pk);
                String checkedType = builder.lowering.bindingCheckedType(p.binding());
                LoweringTargets.JavaSamTarget samTarget =
                        builder.lowering.bindingSamTarget(p.binding());
                params.add(
                        new HirParam(
                                paramNames[i],
                                builder.hirVar(p.binding()),
                                pk,
                                builder.normalizeWidenRank(
                                        builder.lowering.bindingWidenRank(p.binding())),
                                checkedType,
                                shape.parameterMember(i),
                                p.defaultValue() != null
                                        ? builder.lowerExpr(p.defaultValue())
                                        : null,
                                samTarget,
                                LoweringTargets.ParamOwnership.DEFAULT,
                                false,
                                p.span().line(),
                                nominalDesc,
                                FlagSetHirBuilder.metaFor(builder, p.type()),
                                isCallableParam(p, samTarget, checkedType)));
            }

            List<HirExpr> body = new ArrayList<>(decl.bodyStatements().size());
            for (TypedExpr e : decl.bodyStatements()) {
                if (e instanceof TypedExpr.NoOp noOp && noOp.initCallableId() > 0) {
                    continue;
                }
                if (e instanceof TypedExpr.LocalDecl def
                        && def.init() == null
                        && def.defKind() == LoweringTargets.DefKind.MEMBER) {
                    continue;
                }
                body.add(builder.lowerExpr(e));
            }

            boolean allDefFinalSafe = builder.lowering.isAllDefFieldsFinalSafe(tid);
            List<HirConstructor> constructors =
                    lowerConstructors(
                            decl, id, shape, params, primaryCtor, explicitInits, allDefFinalSafe);

            List<HirVar> declared = builder.hirVars(decl.declaredFrameBindings());
            List<HirVar> captured = builder.hirVars(decl.capturedBindings());
            var td = decl.typeDescriptor();
            boolean fastRecord = td != null && td.fastRecord;
            int fastConstructorMask = 0;
            int directJvmInitMask = 0;
            if (td != null
                    && shape != null
                    && (shape.isValue() || shape.kind() == ClassShape.Kind.CLASS)
                    && captured.isEmpty()
                    && allDefFinalSafe) {
                for (int k = 0; k < constructors.size() && k < 32; k++) {
                    var fc = td.fastCtor(k);
                    if (fc != null) {
                        fastConstructorMask |= (1 << k);
                        if (fc.directJvmInit()) {
                            directJvmInitMask |= (1 << k);
                        }
                    }
                }
            }
            boolean singletonBabbleClass = td != null && td.singletonBabbleClass;

            HirEnumInfo enumInfo = null;
            if (decl.isEnum() && decl.typeDescriptor() != null) {
                var desc = decl.typeDescriptor();
                List<HirEnumInfo.HirEnumConstant> hirConsts =
                        new ArrayList<>(decl.enumConstants().size());
                for (int ci = 0; ci < decl.enumConstants().size(); ci++) {
                    TypedTypeDecl.TypedEnumConstant tc = decl.enumConstants().get(ci);
                    var dc = ci < desc.enumConstants.size() ? desc.enumConstants.get(ci) : null;
                    HirExpr initExpr =
                            tc.initExpr() != null ? builder.lowerExpr(tc.initExpr()) : null;
                    hirConsts.add(
                            new HirEnumInfo.HirEnumConstant(
                                    tc.name(),
                                    tc.ordinal(),
                                    initExpr,
                                    dc != null ? dc.constScalarValue() : null,
                                    dc != null ? dc.constScalarKind() : PrimitiveKind.NONE,
                                    dc != null && dc.hasConstNull()));
                }
                PrimitiveKind valKind =
                        desc.hasEnumValue()
                                ? PrimitiveKind.of(desc.enumValueType)
                                : PrimitiveKind.NONE;
                String valDesc =
                        desc.hasEnumValue()
                                ? jvmDescriptorForEnumValue(desc.enumValueType, valKind)
                                : null;
                enumInfo =
                        new HirEnumInfo(
                                hirConsts,
                                desc.enumAliases,
                                valKind,
                                valDesc,
                                desc.enumValueOrder,
                                desc.hasEnumValue(),
                                desc.enumNeedsRuntimeDuplicateCheck,
                                desc.enumPerEval,
                                desc.enumPerEvalValues);
            }

            String[] memberNominalDescs = new String[shape.memberCount()];
            for (int i = 0; i < memberNominalDescs.length; i++) {
                String nom = td != null ? td.memberNominalDescriptors.get(shape.member(i)) : null;
                memberNominalDescs[i] =
                        nom != null ? nom : NominalRefTypes.primitiveDesc(memberKinds[i]);
            }

            return new HirClass(
                    id,
                    shape,
                    jvmName,
                    implementedJvm,
                    javaIfaces,
                    declared,
                    captured,
                    params,
                    memberKinds,
                    primDefBits,
                    primDefCount,
                    methodFnIds,
                    overloadMethodFnIds,
                    lowerTypeList(decl.parentTypeRefs()),
                    body,
                    constructors,
                    allDefFinalSafe,
                    lowerStaticBlock(decl),
                    fastRecord,
                    fastConstructorMask,
                    enumInfo,
                    decl.span().line(),
                    memberNominalDescs,
                    java.util.Map.of(),
                    directJvmInitMask,
                    singletonBabbleClass,
                    memberFlagSets);
        } finally {
            builder.currentCallableId = savedFn;
        }
    }

    private List<HirConstructor> lowerConstructors(
            TypedTypeDecl decl,
            int classId,
            ClassShape shape,
            List<HirParam> primaryParams,
            TypedCallable primaryCtor,
            List<TypedCallable> explicitInits,
            boolean allDefFinalSafe) {
        int ctorCount = shape.constructorCount();
        List<HirConstructor> result = new ArrayList<>(ctorCount);
        int explicitCursor = 0;
        for (int k = 0; k < ctorCount; k++) {
            ClassShape.ConstructorShape cs = shape.constructor(k);
            if (cs.isPrimary()) {
                List<HirVar> initVars = initDeclaredVars(primaryCtor);
                List<HirExpr> initBody =
                        primaryCtor != null && primaryCtor.body() instanceof TypedExpr.Block blk
                                ? lowerExprList(blk.statements())
                                : List.of();
                result.add(
                        new HirConstructor(
                                k,
                                classId,
                                true,
                                cs.isPrivate(),
                                initVars,
                                primaryParams,
                                cs.requiredParameters(),
                                cs.keywordOnlyStart(),
                                cs.restIndex(),
                                -1,
                                List.of(),
                                List.of(),
                                null,
                                initBody,
                                allDefFinalSafe,
                                primaryCtor != null && primaryCtor.body() != null
                                        ? primaryCtor.initLine()
                                        : decl.span().line()));
            } else {
                TypedCallable initC = explicitInits.get(explicitCursor++);
                int initOwnerId = builder.initIds.getOrDefault(initC.id(), classId);
                List<TypedParam> rawParams = initC.params();
                List<HirParam> ctorParams = new ArrayList<>(rawParams.size());
                String[] paramNames = cs.parameters();
                for (int i = 0; i < rawParams.size(); i++) {
                    TypedParam p = rawParams.get(i);
                    PrimitiveKind pk = builder.lowering.bindingKind(p.binding());
                    String nominalDesc =
                            (p.isRest() || i == initC.restIndex() || p.type() instanceof TypeVar)
                                    ? NominalRefTypes.OBJECT_DESC
                                    : NominalRefTypes.encodeParamOrReturn(p.type(), pk);
                    String checkedType = builder.lowering.bindingCheckedType(p.binding());
                    LoweringTargets.JavaSamTarget samTarget =
                            builder.lowering.bindingSamTarget(p.binding());
                    ctorParams.add(
                            new HirParam(
                                    paramNames[i],
                                    builder.hirVar(p.binding()),
                                    pk,
                                    builder.normalizeWidenRank(
                                            builder.lowering.bindingWidenRank(p.binding())),
                                    checkedType,
                                    -1,
                                    p.defaultValue() != null
                                            ? builder.lowerExpr(p.defaultValue())
                                            : null,
                                    samTarget,
                                    builder.lowering.paramOwnership(p.binding()),
                                    p.isVar(),
                                    p.span().line(),
                                    nominalDesc,
                                    FlagSetHirBuilder.metaFor(builder, p.type()),
                                    isCallableParam(p, samTarget, checkedType)));
                }
                List<TypedExpr> exprs =
                        initC.body() instanceof TypedExpr.Block blk ? blk.statements() : List.of();
                int delPos = -1;
                TypedExpr.CallBabble delCall = null;
                for (int i = 0; i < exprs.size(); i++) {
                    if (exprs.get(i) instanceof TypedExpr.CallBabble cb && cb.isDelegatingThis()) {
                        delPos = i;
                        delCall = cb;
                        break;
                    }
                }
                int delegateIndex = -1;
                List<HirExpr> preDelegate = List.of();
                List<HirCallArg> delegateArgs = List.of();
                LoweringTargets.ArgumentBinding delegateBinding = null;
                List<HirExpr> initBody;
                if (delCall != null) {
                    delegateIndex = delCall.delegatedCtorIndex();
                    preDelegate = lowerExprList(exprs.subList(0, delPos));
                    delegateArgs =
                            builder.callLowerer.lowerCallArgs(
                                    delCall.args(),
                                    builder.lowering.spreadAdapts(delCall.nodeId()));
                    delegateBinding = builder.lowering.argumentBinding(delCall.nodeId());
                    initBody = lowerExprList(exprs.subList(delPos + 1, exprs.size()));
                } else {
                    initBody = lowerExprList(exprs);
                }
                result.add(
                        new HirConstructor(
                                k,
                                initOwnerId,
                                false,
                                cs.isPrivate(),
                                initDeclaredVars(initC),
                                ctorParams,
                                cs.requiredParameters(),
                                cs.keywordOnlyStart(),
                                cs.restIndex(),
                                delegateIndex,
                                preDelegate,
                                delegateArgs,
                                delegateBinding,
                                initBody,
                                allDefFinalSafe,
                                initC.initLine()));
            }
        }
        return result;
    }

    private List<HirVar> initDeclaredVars(TypedCallable initC) {
        if (initC == null || initC.initDeclaredBindings().isEmpty()) {
            return List.of();
        }
        List<HirVar> out = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (BindingId bid : initC.initDeclaredBindings()) {
            HirVar v = builder.hirVar(bid);
            if (v != null && seen.add(v.id())) {
                out.add(v);
            }
        }
        return out;
    }

    private List<HirExpr> lowerExprList(List<TypedExpr> exprs) {
        if (exprs.isEmpty()) {
            return List.of();
        }
        List<HirExpr> out = new ArrayList<>(exprs.size());
        for (TypedExpr e : exprs) {
            out.add(builder.lowerExpr(e));
        }
        return out;
    }

    HirInterface lowerInterface(int tid) {
        TypedTypeDecl decl = builder.tree.typeDecl(tid);
        int savedFn = builder.currentCallableId;
        builder.currentCallableId = -1;
        try {
            int id = builder.interfaceIds.get(tid);
            ClassShape shape = builder.lowering.shape(tid);
            String jvmName = builder.ownInterfaceJvmNames.get(shape.id());
            List<String> extendedJvm = new ArrayList<>();
            LoweringTargets.TypeHierarchyInfo info = builder.tree.resolveTypeHierarchy(shape.id());
            if (info != null) {
                for (LoweringTargets.ParentRef parent : info.directParents()) {
                    if (parent.babbleTypeId() != null) {
                        String parentJvm = builder.allInterfaceJvmNames.get(parent.babbleTypeId());
                        if (parentJvm != null && !extendedJvm.contains(parentJvm)) {
                            extendedJvm.add(parentJvm);
                        }
                    } else if (parent.javaClass() != null) {
                        Class<?> jc = parent.javaClass();
                        if (jc.isInterface() && JavaTypes.isAccessible(jc)) {
                            String javaInternal = jc.getName().replace('.', '/');
                            if (!extendedJvm.contains(javaInternal)) {
                                extendedJvm.add(javaInternal);
                            }
                        }
                    }
                }
            }
            Map<String, Integer> defaultFnIds = new LinkedHashMap<>();
            Map<String, List<Integer>> defaultOverloadFnIds = new LinkedHashMap<>();
            for (TypedExpr expr : decl.bodyStatements()) {
                if (expr instanceof TypedExpr.LocalDecl def) {
                    if (def.init() instanceof TypedExpr.Lambda lam) {
                        defaultFnIds.put(def.name(), builder.functionIds.get(lam.callableId()));
                    } else if (def.init() instanceof TypedExpr.OverloadLiteral ov) {
                        List<Integer> ids = new ArrayList<>();
                        collectOverloadFunctionIds(ov, ids);
                        defaultOverloadFnIds.put(def.name(), ids);
                    }
                }
            }
            List<HirExpr> body = new ArrayList<>(decl.bodyStatements().size());
            for (TypedExpr e : decl.bodyStatements()) {
                body.add(builder.lowerExpr(e));
            }
            boolean isSealed = decl.typeDescriptor() != null && decl.typeDescriptor().isSealed;
            List<String> permittedJvm = List.of();
            if (isSealed && !decl.typeDescriptor().permittedSubtypes.isEmpty()) {
                List<String> names = new ArrayList<>();
                boolean allResolved = true;
                String ifacePkg = jvmPackageOf(jvmName);
                for (org.babblelang.analysis.model.TypeDescriptor sub :
                        decl.typeDescriptor().permittedSubtypes) {
                    String subJvm =
                            sub.isInterface()
                                    ? builder.allInterfaceJvmNames.get(sub.id)
                                    : builder.allClassJvmNames.get(sub.id);
                    if (subJvm == null || !ifacePkg.equals(jvmPackageOf(subJvm))) {
                        allResolved = false;
                        break;
                    }
                    names.add(subJvm);
                }
                if (allResolved && !names.isEmpty()) {
                    permittedJvm = List.copyOf(names);
                }
            }
            return new HirInterface(
                    id,
                    shape,
                    jvmName,
                    extendedJvm,
                    defaultFnIds,
                    defaultOverloadFnIds,
                    lowerTypeList(decl.parentTypeRefs()),
                    body,
                    lowerStaticBlock(decl),
                    interfaceFieldDescriptors(decl),
                    decl.span().line(),
                    isSealed,
                    permittedJvm);
        } finally {
            builder.currentCallableId = savedFn;
        }
    }

    /**
     * The nominal reference descriptor of the declared type of each instance field {@code decl}
     * declares, when that type is a {@code string}, class, enum, interface or array type ({@code
     * BIP071-D13}).
     */
    private static String jvmPackageOf(String internalName) {
        int slash = internalName != null ? internalName.lastIndexOf('/') : -1;
        return slash >= 0 ? internalName.substring(0, slash) : "";
    }

    private static Map<String, String> interfaceFieldDescriptors(TypedTypeDecl decl) {
        Map<String, String> out = new LinkedHashMap<>();
        for (TypedFieldDecl field : decl.fields()) {
            if (field.isMethod()
                    || field.isOverload()
                    || field.isStatic()
                    || field.type() == null
                    || PrimitiveKind.storageOf(field.type()).isPrimitive()) {
                continue;
            }
            String desc = NominalRefTypes.encodeRefDescriptor(field.type());
            if (!NominalRefTypes.OBJECT_DESC.equals(desc)) {
                out.put(field.name(), desc);
            }
        }
        return out;
    }

    private HirStaticBlock lowerStaticBlock(TypedTypeDecl decl) {
        if (!decl.hasStaticBlock()) {
            return null;
        }
        List<HirExpr> stmts = new ArrayList<>(decl.staticStatements().size());
        for (TypedExpr e : decl.staticStatements()) {
            stmts.add(builder.lowerExpr(e));
        }
        return new HirStaticBlock(
                decl.staticBlockIsNamespaceScope(),
                builder.hirVars(decl.staticBlockDeclaredBindings()),
                stmts);
    }

    private List<HirTypeRef> lowerTypeList(List<TypedTypeRef> typeRefs) {
        if (typeRefs == null || typeRefs.isEmpty()) {
            return List.of();
        }
        List<HirTypeRef> result = new ArrayList<>(typeRefs.size());
        for (TypedTypeRef t : typeRefs) {
            result.add(lowerTypeRef(t));
        }
        return result;
    }

    HirTypeRef lowerTypeRef(TypedTypeRef ref) {
        if (ref == null) {
            return null;
        }
        List<String> path = ref.path();
        HirVar rootVar = builder.hirVar(ref.rootBinding());
        if (rootVar == null && path.size() == 1) {
            List<String> expanded =
                    switch (path.get(0)) {
                        case "Iterable" -> List.of("java", "lang", "Iterable");
                        case "Iterator" -> List.of("java", "util", "Iterator");
                        case "Comparable" -> List.of("java", "lang", "Comparable");
                        case "Comparator" -> List.of("java", "util", "Comparator");
                        case "Appendable" -> List.of("java", "lang", "Appendable");
                        default -> null;
                    };
            if (expanded != null) {
                path = expanded;
            }
        }
        return new HirTypeRef(ref.line(), ref.text(), path, rootVar);
    }

    // ---------------------------------------------------------------- exports & type hierarchies

    Map<String, LoweringTargets.ExportedFunctionTarget> collectOwnExportedFunctions(
            List<HirExpr> topLevel,
            Map<Integer, HirFunction> hirFunctions,
            Map<Integer, HirClass> hirClasses,
            Map<Integer, HirInterface> hirInterfaces,
            String[] exports,
            String[] topDeclared,
            boolean[] topFinals) {
        if (exports == null || exports.length == 0) {
            return Map.of();
        }
        Set<String> exportSet = Set.of(exports);
        Set<String> immutableTopDefs = new LinkedHashSet<>();
        for (int i = 0; i < topDeclared.length && i < topFinals.length; i++) {
            if (topFinals[i]) {
                immutableTopDefs.add(topDeclared[i]);
            }
        }
        Map<String, ModuleDescriptor> importedByKey = new LinkedHashMap<>();
        ArrayDeque<ModuleDescriptor> queue = new ArrayDeque<>();
        for (ModuleDescriptor mod : builder.tree.importedModules()) {
            if (mod != null) {
                queue.add(mod);
            }
        }
        while (!queue.isEmpty()) {
            ModuleDescriptor mod = queue.poll();
            String k = mod.moduleKey() != null ? mod.moduleKey() : mod.name();
            if (k != null && !importedByKey.containsKey(k)) {
                importedByKey.put(k, mod);
                for (ModuleDescriptor dep : mod.dependencies()) {
                    if (dep != null) {
                        queue.add(dep);
                    }
                }
            }
        }
        ModuleDescriptor selfMod = builder.tree.moduleInterface();
        String selfKey =
                selfMod != null && selfMod.moduleKey() != null
                        ? selfMod.moduleKey()
                        : builder.sourceName;

        Set<Integer> captureFreeIds =
                HirCaptureFreeAnalysis.compute(
                        topLevel, hirFunctions, hirClasses, topDeclared, topFinals);

        // Pass 1: direct FunctionRef / MakeOverloadSet defs, top-level classes/interfaces with
        // static blocks, and cross-module ModuleExportGet re-exports.
        Map<String, LoweringTargets.ExportedFunctionTarget> defTargets = new LinkedHashMap<>();
        Map<String, Map<Integer, LoweringTargets.ExportedFunctionTarget>> overloadDefTargets =
                new LinkedHashMap<>();
        Map<String, String> localAliases = new LinkedHashMap<>();
        Map<String, LoweringTargets.ExportedFunctionTarget> staticMethodTargets =
                new LinkedHashMap<>();
        for (HirExpr stmt : topLevel) {
            HirExpr u = unwrapTransparent(stmt);
            if (!(u instanceof HirExpr.Def d)
                    || d.var() != null
                    || d.target().kind() != LoweringTargets.DefKind.LEXICAL
                    || !immutableTopDefs.contains(d.name())) {
                continue;
            }
            HirExpr val = unwrapTransparent(d.value());
            if (val instanceof HirExpr.FunctionRef ref) {
                HirFunction fn = hirFunctions.get(ref.functionId());
                if (fn != null && fn.capturedVars().isEmpty() && (fn.hasSpec())) {
                    defTargets.put(
                            d.name(),
                            buildExportedFunctionTarget(
                                    selfKey,
                                    d.name(),
                                    fn,
                                    null,
                                    null,
                                    -1,
                                    -1,
                                    captureFreeIds.contains(fn.id())));
                }
            } else if (val instanceof HirExpr.MakeOverloadSet mos) {
                collectOverloadExports(
                        selfKey,
                        d.name(),
                        mos,
                        hirFunctions,
                        captureFreeIds,
                        null,
                        null,
                        overloadDefTargets);
            } else if (val instanceof HirExpr.ClassExpr ce) {
                HirClass cls = hirClasses.get(ce.classId());
                if (cls != null && cls.staticBlock() != null && cls.capturedVars().isEmpty()) {
                    collectStaticBlockExports(
                            selfKey,
                            cls.shape(),
                            cls.staticBlock(),
                            hirFunctions,
                            captureFreeIds,
                            staticMethodTargets);
                }
            } else if (val instanceof HirExpr.InterfaceExpr ie) {
                HirInterface iface = hirInterfaces.get(ie.interfaceId());
                if (iface != null && iface.staticBlock() != null) {
                    collectStaticBlockExports(
                            selfKey,
                            iface.shape(),
                            iface.staticBlock(),
                            hirFunctions,
                            captureFreeIds,
                            staticMethodTargets);
                }
            } else if (val instanceof HirExpr.FieldGet fg
                    && fg.target() instanceof HirFieldTarget.ModuleExport meg) {
                String depKey =
                        meg.target().moduleKey() != null
                                ? meg.target().moduleKey()
                                : meg.target().moduleName();
                ModuleDescriptor depMod = depKey != null ? importedByKey.get(depKey) : null;
                if (depMod != null) {
                    String depExport = meg.target().name();
                    LoweringTargets.ExportedFunctionTarget reexp =
                            depMod.exportedFunction(depExport);
                    if (reexp != null) {
                        defTargets.put(d.name(), reexp);
                    }
                    String ovPrefix = depExport + "$";
                    for (Map.Entry<String, LoweringTargets.ExportedFunctionTarget> e :
                            depMod.exportedFunctions().entrySet()) {
                        LoweringTargets.ExportedFunctionTarget t = e.getValue();
                        if (!t.isStaticMethod()
                                && t.overloadAltIndex() >= 0
                                && e.getKey().startsWith(ovPrefix)) {
                            overloadDefTargets
                                    .computeIfAbsent(d.name(), k -> new LinkedHashMap<>())
                                    .put(t.overloadAltIndex(), t);
                        }
                    }
                }
            } else if (val instanceof HirExpr.NameRead nr && immutableTopDefs.contains(nr.name())) {
                localAliases.put(d.name(), nr.name());
            }
        }
        // Pass 2: resolve local immutable alias chains (`def h = fn ...; export def sq = h`).
        for (Map.Entry<String, String> e : localAliases.entrySet()) {
            String name = e.getKey();
            String cur = e.getValue();
            int steps = 0;
            while (cur != null
                    && !defTargets.containsKey(cur)
                    && !overloadDefTargets.containsKey(cur)
                    && localAliases.containsKey(cur)
                    && steps++ < 16) {
                cur = localAliases.get(cur);
            }
            LoweringTargets.ExportedFunctionTarget target =
                    cur != null ? defTargets.get(cur) : null;
            if (target != null) {
                defTargets.put(name, rebindLocalAliasTarget(selfKey, name, target));
            }
            Map<Integer, LoweringTargets.ExportedFunctionTarget> ovTargets =
                    cur != null ? overloadDefTargets.get(cur) : null;
            if (ovTargets != null) {
                Map<Integer, LoweringTargets.ExportedFunctionTarget> aliased =
                        new LinkedHashMap<>();
                for (Map.Entry<Integer, LoweringTargets.ExportedFunctionTarget> oe :
                        ovTargets.entrySet()) {
                    aliased.put(oe.getKey(), rebindLocalAliasTarget(selfKey, name, oe.getValue()));
                }
                overloadDefTargets.put(name, aliased);
            }
        }
        Map<String, LoweringTargets.ExportedFunctionTarget> result = new LinkedHashMap<>();
        for (String exp : exportSet) {
            LoweringTargets.ExportedFunctionTarget t = defTargets.get(exp);
            if (t != null) {
                result.put(exp, t);
            }
            Map<Integer, LoweringTargets.ExportedFunctionTarget> ovs = overloadDefTargets.get(exp);
            if (ovs != null) {
                for (Map.Entry<Integer, LoweringTargets.ExportedFunctionTarget> oe :
                        ovs.entrySet()) {
                    result.put(exp + "$" + oe.getKey(), oe.getValue());
                }
            }
        }
        result.putAll(staticMethodTargets);
        return result;
    }

    private LoweringTargets.ExportedFunctionTarget rebindLocalAliasTarget(
            String selfKey, String aliasName, LoweringTargets.ExportedFunctionTarget target) {
        if (selfKey.equals(target.moduleKey())
                && builder.className.equals(target.ownerJvmName())
                && !target.isStaticMethod()) {
            return new LoweringTargets.ExportedFunctionTarget(
                    selfKey,
                    builder.sourceName,
                    aliasName,
                    target.ownerJvmName(),
                    target.ownerIsInterface(),
                    target.jvmMethodName(),
                    target.signature(),
                    target.hasMutParam(),
                    target.effects(),
                    target.returnBounds(),
                    null,
                    null,
                    -1,
                    target.overloadAltIndex(),
                    target.captureFreeStatic(),
                    target.targetFunctionId());
        }
        return target;
    }

    private void collectOverloadExports(
            String selfKey,
            String exportName,
            HirExpr.MakeOverloadSet mos,
            Map<Integer, HirFunction> hirFunctions,
            Set<Integer> captureFreeIds,
            String staticOwnerTypeId,
            String staticMemberName,
            Map<String, Map<Integer, LoweringTargets.ExportedFunctionTarget>> out) {
        Map<Integer, LoweringTargets.ExportedFunctionTarget> alts = null;
        for (int alt = 0; alt < mos.operands().size(); alt++) {
            HirExpr op = unwrapTransparent(mos.operands().get(alt));
            if (!(op instanceof HirExpr.FunctionRef ref)) {
                continue;
            }
            HirFunction fn = hirFunctions.get(ref.functionId());
            if (fn != null && fn.capturedVars().isEmpty() && (fn.hasSpec())) {
                if (alts == null) {
                    alts = out.computeIfAbsent(exportName, k -> new LinkedHashMap<>());
                }
                alts.put(
                        alt,
                        buildExportedFunctionTarget(
                                selfKey,
                                exportName,
                                fn,
                                staticOwnerTypeId,
                                staticMemberName,
                                -1,
                                alt,
                                captureFreeIds.contains(fn.id())));
            }
        }
    }

    private void collectStaticBlockExports(
            String selfKey,
            ClassShape shape,
            HirStaticBlock staticBlock,
            Map<Integer, HirFunction> hirFunctions,
            Set<Integer> captureFreeIds,
            Map<String, LoweringTargets.ExportedFunctionTarget> out) {
        if (shape == null || staticBlock == null) {
            return;
        }
        for (HirExpr stmt : staticBlock.body()) {
            HirExpr u = unwrapTransparent(stmt);
            if (!(u instanceof HirExpr.Def sd)
                    || sd.target().kind() != LoweringTargets.DefKind.STATIC) {
                continue;
            }
            int sIdx = shape.staticIndex(sd.name());
            if (sIdx < 0
                    || !shape.isStaticMethod(sIdx)
                    || shape.isStaticPrivate(sIdx)
                    || shape.isStaticMutable(sIdx)) {
                continue;
            }
            String displayExportName = shape.name() + "." + sd.name();
            HirExpr sv = unwrapTransparent(sd.value());
            if (sv instanceof HirExpr.FunctionRef ref) {
                HirFunction fn = hirFunctions.get(ref.functionId());
                if (fn != null && fn.capturedVars().isEmpty() && (fn.hasSpec())) {
                    out.put(
                            ModuleDescriptor.staticMethodExportKey(shape.id(), sd.name(), -1),
                            buildExportedFunctionTarget(
                                    selfKey,
                                    displayExportName,
                                    fn,
                                    shape.id(),
                                    sd.name(),
                                    sIdx,
                                    -1,
                                    captureFreeIds.contains(fn.id())));
                }
            } else if (sv instanceof HirExpr.MakeOverloadSet mos) {
                for (int alt = 0; alt < mos.operands().size(); alt++) {
                    HirExpr op = unwrapTransparent(mos.operands().get(alt));
                    if (!(op instanceof HirExpr.FunctionRef ref)) {
                        continue;
                    }
                    HirFunction fn = hirFunctions.get(ref.functionId());
                    if (fn != null && fn.capturedVars().isEmpty() && (fn.hasSpec())) {
                        out.put(
                                ModuleDescriptor.staticMethodExportKey(shape.id(), sd.name(), alt),
                                buildExportedFunctionTarget(
                                        selfKey,
                                        displayExportName,
                                        fn,
                                        shape.id(),
                                        sd.name(),
                                        sIdx,
                                        alt,
                                        captureFreeIds.contains(fn.id())));
                    }
                }
            }
        }
    }

    private LoweringTargets.ExportedFunctionTarget buildExportedFunctionTarget(
            String selfKey,
            String exportName,
            HirFunction fn,
            String staticOwnerTypeId,
            String staticMemberName,
            int staticSlotIndex,
            int overloadAltIndex,
            boolean captureFreeStatic) {
        PrimitiveKind[] paramKinds = new PrimitiveKind[fn.params().size()];
        String[] paramDescs = new String[fn.params().size()];
        boolean hasMutParam = false;
        long constBorrowedBits = 0L;
        for (int i = 0; i < fn.params().size(); i++) {
            HirParam p = fn.params().get(i);
            paramKinds[i] = p.kind();
            paramDescs[i] = p.nominalDescriptor();
            if (p.isMut()) {
                hasMutParam = true;
            } else if (i < 64 && p.isBorrow() && !p.isUnique()) {
                constBorrowedBits |= (1L << i);
            }
        }
        LoweringTargets.FunctionSignature sig =
                new LoweringTargets.FunctionSignature(
                        paramKinds,
                        fn.returnKind(),
                        fn.optionalParamBits(),
                        fn.effectiveRestIndex(),
                        paramDescs,
                        fn.returnNominalDescriptor(),
                        fn.optionalFlags(),
                        constBorrowedBits);
        String ownerJvm =
                fn.lambdaOwnerJvmName() != null ? fn.lambdaOwnerJvmName() : builder.className;
        boolean ownerIsIface = fn.lambdaOwnerJvmName() != null && fn.lambdaOwnerIsInterface();
        ModuleDescriptor selfMod = builder.tree.moduleInterface();
        org.babblelang.analysis.model.Type exportedCallableType =
                selfMod != null && staticOwnerTypeId == null && overloadAltIndex < 0
                        ? selfMod.exportedType(exportName)
                        : null;
        return new LoweringTargets.ExportedFunctionTarget(
                selfKey,
                builder.sourceName,
                exportName,
                ownerJvm,
                ownerIsIface,
                fn.jvmMethodName(),
                sig,
                hasMutParam,
                fn.effects(),
                null,
                staticOwnerTypeId,
                staticMemberName,
                staticSlotIndex,
                overloadAltIndex,
                captureFreeStatic,
                fn.id(),
                exportedCallableType);
    }

    private static HirExpr unwrapTransparent(HirExpr expr) {
        while (expr instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
            expr = b.statements().get(0);
        }
        return expr;
    }

    Map<String, LoweringTargets.TypeHierarchyInfo> collectAllTypeHierarchies() {
        Map<String, LoweringTargets.TypeHierarchyInfo> result = new LinkedHashMap<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        for (Map.Entry<String, LoweringTargets.TypeHierarchyInfo> e :
                builder.lowering.allTypeHierarchies().entrySet()) {
            result.put(e.getKey(), e.getValue());
            queue.add(e.getKey());
        }
        for (String id : builder.allInterfaceJvmNames.keySet()) {
            if (!result.containsKey(id)) {
                LoweringTargets.TypeHierarchyInfo info = builder.tree.resolveTypeHierarchy(id);
                if (info != null) {
                    result.put(id, info);
                    queue.add(id);
                }
            }
        }
        while (!queue.isEmpty()) {
            LoweringTargets.TypeHierarchyInfo info = result.get(queue.poll());
            if (info == null) continue;
            for (LoweringTargets.ParentRef p : info.directParents()) {
                String pid = p.babbleTypeId();
                if (pid != null && !result.containsKey(pid)) {
                    LoweringTargets.TypeHierarchyInfo pinfo =
                            builder.tree.resolveTypeHierarchy(pid);
                    if (pinfo != null) {
                        result.put(pid, pinfo);
                        queue.add(pid);
                    }
                }
            }
            for (String ancId : info.allBabbleInterfaceIds()) {
                if (ancId != null && !result.containsKey(ancId)) {
                    LoweringTargets.TypeHierarchyInfo ainfo =
                            builder.tree.resolveTypeHierarchy(ancId);
                    if (ainfo != null) {
                        result.put(ancId, ainfo);
                        queue.add(ancId);
                    }
                }
            }
        }
        return result;
    }

    // ---------------------------------------------------------------- interface helpers

    private List<Class<?>> implementableJavaInterfaces(ClassShape shape) {
        if (shape == null) {
            return List.of();
        }
        LoweringTargets.TypeHierarchyInfo info = builder.tree.resolveTypeHierarchy(shape.id());
        if (info == null) {
            return List.of();
        }
        Set<Class<?>> javaIfaces = new LinkedHashSet<>();
        for (Class<?> jc : info.allJavaInterfaces()) {
            collectImplementableJavaInterfaces(jc, javaIfaces);
        }
        return List.copyOf(javaIfaces);
    }

    private List<String> implementedInterfaces(ClassShape shape, List<Class<?>> javaIfaces) {
        if (shape == null) {
            return List.of();
        }
        LoweringTargets.TypeHierarchyInfo info = builder.tree.resolveTypeHierarchy(shape.id());
        if (info == null) {
            return List.of();
        }
        List<String> implemented = new ArrayList<>();
        for (LoweringTargets.ParentRef parent : info.directParents()) {
            if (parent.babbleTypeId() != null) {
                String ifaceJvm = builder.allInterfaceJvmNames.get(parent.babbleTypeId());
                if (ifaceJvm != null && !implemented.contains(ifaceJvm)) {
                    implemented.add(ifaceJvm);
                }
            }
        }
        for (Class<?> jc : javaIfaces) {
            String javaInternal = jc.getName().replace('.', '/');
            if (!implemented.contains(javaInternal)) {
                implemented.add(javaInternal);
            }
        }
        return implemented;
    }

    private static void collectImplementableJavaInterfaces(Class<?> iface, Set<Class<?>> out) {
        if (iface == null
                || !iface.isInterface()
                || !JavaTypes.isAccessible(iface)
                || !out.add(iface)) {
            return;
        }
        for (Class<?> parent : iface.getInterfaces()) {
            collectImplementableJavaInterfaces(parent, out);
        }
    }
}
