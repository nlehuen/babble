package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.common.ClassShape;

/**
 * Record and sequence destructuring pattern typing ({@code BIP038-I3}). Extracted from {@link
 * MatchTyper} for file-size headroom ahead of {@code BIP053-I3}.
 */
final class MatchDestructureTyper {
    private final TypeChecker checker;
    private final MatchTyper match;

    MatchDestructureTyper(TypeChecker checker, MatchTyper match) {
        this.checker = checker;
        this.match = match;
    }

    MatchTyper.PatternTyping typeDestructurePattern(
            AstNode owner,
            Type target,
            AstPattern.PatternArgs args,
            Type domain,
            Type remaining,
            AstPattern.Binding bindCtx) {
        if (target instanceof TupleType tup) {
            return typeTupleDestructure(owner, tup, args, domain, remaining, bindCtx);
        }
        if (target instanceof JavaInstanceType ji
                && ji.type() == org.babblelang.runtime.jvm.Tuple.class) {
            return typeTupleDestructure(owner, null, args, domain, remaining, bindCtx);
        }
        if (target instanceof Type.Array arr) {
            return typeArrayDestructure(owner, arr, args, domain, remaining, bindCtx);
        }
        if (target instanceof JavaInstanceType ji && ji.type() == java.util.List.class) {
            return typeListDestructure(owner, target, args, domain, remaining, bindCtx);
        }
        if (target instanceof InstanceType inst
                && inst.descriptor().kind == ClassShape.Kind.VALUE_CLASS) {
            return typeBabbleRecordDestructure(
                    owner, target, inst, args, domain, remaining, bindCtx);
        }
        if (target instanceof JavaInstanceType ji && ji.type().isRecord()) {
            return typeJavaRecordDestructure(owner, target, ji, args, domain, remaining, bindCtx);
        }
        checker.warn("Not a record type: " + target, owner);
        if (bindCtx != null) {
            checker.walk.declarationTypes.put(bindCtx, Type.ERROR);
        }
        return new MatchTyper.PatternTyping(Type.ERROR, remaining);
    }

    private MatchTyper.PatternTyping typeBabbleRecordDestructure(
            AstNode owner,
            Type target,
            InstanceType inst,
            AstPattern.PatternArgs args,
            Type domain,
            Type remaining,
            AstPattern.Binding bindCtx) {
        if (!Type.isUnresolved(domain)
                && domain != Type.ERROR
                && !checker.algebra.overlapsErased(domain, target)) {
            checker.warn("Impossible pattern: " + domain + " cannot match is " + target, owner);
            if (bindCtx != null) {
                checker.walk.declarationTypes.put(bindCtx, Type.ERROR);
            }
            return new MatchTyper.PatternTyping(Type.ERROR, remaining);
        }
        Type narrowBase =
                (remaining != Type.NOTHING && checker.algebra.overlapsErased(remaining, target))
                        ? remaining
                        : domain;
        Type matched =
                !Type.isUnresolved(narrowBase) && narrowBase != Type.ERROR
                        ? checker.algebra.narrowTarget(narrowBase, target)
                        : target;
        if (bindCtx != null) {
            checker.walk.declarationTypes.put(bindCtx, matched);
        }
        match.patternTargetTypes().put(owner, target);

        TypeDescriptor node = inst.descriptor();
        Map<TypeVar, Type> genericSubst = inferBabbleRecordSubst(node, inst, matched);

        if (args.rest() != null && args.rest().bindingName() != null) {
            checker.warn(
                    "Rest binding is not allowed in record pattern: use ... without def",
                    args.rest());
            checker.walk.declarationTypes.put(args.rest(), Type.ERROR);
            return new MatchTyper.PatternTyping(Type.ERROR, remaining);
        }

        List<String> params = node.parameters;
        Set<String> seenFields = new LinkedHashSet<>();
        List<String> fieldNames = new ArrayList<>();
        List<Integer> memberIndices = new ArrayList<>();
        List<Type> fieldTypes = new ArrayList<>();
        boolean sawNamed = false;
        int posIdx = 0;
        boolean allIrrefutable = true;
        boolean hadError = false;

        for (AstPattern.PatternArg arg : args.args()) {
            String fieldName;
            int memberIdx;
            if (arg.label() != null) {
                sawNamed = true;
                fieldName = arg.label();
                int paramPos = params.indexOf(fieldName);
                if (paramPos < 0) {
                    checker.warn("Unknown record field: " + fieldName + " on " + node.name, arg);
                    hadError = true;
                    continue;
                }
                if (!seenFields.add(fieldName)) {
                    checker.warn("Duplicate record field: " + fieldName, arg);
                    hadError = true;
                    continue;
                }
                memberIdx = node.parameterMembers.get(paramPos);
            } else {
                if (sawNamed) {
                    checker.warn("Positional argument after named argument", arg);
                    hadError = true;
                    continue;
                }
                if (posIdx >= params.size()) {
                    checker.warn(
                            "Too many fields in record pattern: "
                                    + node.name
                                    + " has "
                                    + params.size(),
                            arg);
                    hadError = true;
                    continue;
                }
                fieldName = params.get(posIdx);
                memberIdx = node.parameterMembers.get(posIdx);
                seenFields.add(fieldName);
                posIdx++;
            }
            TypeDescriptor.Member member = node.members.get(fieldName);
            if (member != null && member.isPrivate() && !MatchTyper.skipsValue(arg.pattern())) {
                checker.warn(fieldName + " is private", arg);
                hadError = true;
            }
            Type rawFieldType =
                    member != null ? checker.memberType(node, member) : Type.NULLABLE_ANY;
            if (rawFieldType == Type.ERROR) {
                rawFieldType = Type.NULLABLE_ANY;
            }
            Type fieldType = substituteBabbleRecordField(node, matched, rawFieldType, genericSubst);
            fieldNames.add(fieldName);
            memberIndices.add(memberIdx);
            fieldTypes.add(fieldType);
            MatchTyper.PatternTyping sub = match.typePattern(arg.pattern(), fieldType, fieldType);
            if (sub.matchedType() == Type.ERROR) {
                hadError = true;
            }
            if (sub.subtractedType() != Type.NOTHING) {
                allIrrefutable = false;
            }
        }
        if (!sawNamed && args.rest() == null && !hadError && posIdx != params.size()) {
            checker.warn(
                    "Wrong number of fields in record pattern: "
                            + node.name
                            + " expects "
                            + params.size()
                            + ", got "
                            + posIdx,
                    args);
            hadError = true;
        }
        int[] indicesArr = new int[memberIndices.size()];
        for (int i = 0; i < memberIndices.size(); i++) {
            indicesArr[i] = memberIndices.get(i);
        }
        match.recordDestructures()
                .put(
                        owner,
                        new MatchTyper.RecordDestructureInfo(
                                false,
                                node,
                                null,
                                List.copyOf(fieldNames),
                                indicesArr,
                                List.copyOf(fieldTypes),
                                List.of(),
                                target));
        if (hadError) {
            return new MatchTyper.PatternTyping(Type.ERROR, remaining);
        }
        Type subtracted =
                (allIrrefutable && !Type.isUnresolved(remaining) && remaining != Type.ERROR)
                        ? checker.algebra.subtractType(remaining, target)
                        : remaining;
        return new MatchTyper.PatternTyping(matched, subtracted);
    }

    private Type substituteBabbleRecordField(
            TypeDescriptor node,
            Type matched,
            Type rawFieldType,
            Map<TypeVar, Type> fallbackSubst) {
        List<TypeVar> tVars = checker.annotator.typeVarsOf(node);
        if (tVars.isEmpty()) {
            return rawFieldType;
        }
        List<InstanceType> matchingInsts = new ArrayList<>();
        for (Type m : Type.membersOf(matched)) {
            if (m instanceof InstanceType mi
                    && mi.descriptor() == node
                    && mi.typeArguments().size() == tVars.size()) {
                matchingInsts.add(mi);
            }
        }
        if (matchingInsts.size() <= 1) {
            return fallbackSubst.isEmpty()
                    ? rawFieldType
                    : checker.algebra.substitute(rawFieldType, fallbackSubst);
        }
        List<Type> perBranch = new ArrayList<>(matchingInsts.size());
        for (InstanceType mi : matchingInsts) {
            Map<TypeVar, Type> branchSubst = new HashMap<>(tVars.size());
            for (int i = 0; i < tVars.size(); i++) {
                branchSubst.put(tVars.get(i), mi.typeArguments().get(i));
            }
            perBranch.add(checker.algebra.substitute(rawFieldType, branchSubst));
        }
        return Type.union(perBranch);
    }

    Map<TypeVar, Type> inferBabbleRecordSubst(
            TypeDescriptor node, InstanceType explicitInst, Type matched) {
        List<TypeVar> tVars = checker.annotator.typeVarsOf(node);
        if (tVars.isEmpty()) {
            return Map.of();
        }
        Map<TypeVar, Type> subst = new HashMap<>();
        List<InstanceType> matchingInsts = new ArrayList<>();
        for (Type m : Type.membersOf(matched)) {
            if (m instanceof InstanceType mi
                    && mi.descriptor() == node
                    && mi.typeArguments().size() == tVars.size()) {
                matchingInsts.add(mi);
            }
        }
        if (matchingInsts.isEmpty() && explicitInst.typeArguments().size() == tVars.size()) {
            matchingInsts.add(explicitInst);
        }
        for (int i = 0; i < tVars.size(); i++) {
            Type arg;
            if (matchingInsts.isEmpty()) {
                arg = tVars.get(i).effectiveBound();
            } else {
                List<Type> parts = new ArrayList<>(matchingInsts.size());
                for (InstanceType mi : matchingInsts) {
                    parts.add(mi.typeArguments().get(i));
                }
                arg = Type.union(parts);
            }
            subst.put(tVars.get(i), arg);
        }
        return subst;
    }

    private MatchTyper.PatternTyping typeJavaRecordDestructure(
            AstNode owner,
            Type target,
            JavaInstanceType ji,
            AstPattern.PatternArgs args,
            Type domain,
            Type remaining,
            AstPattern.Binding bindCtx) {
        if (!Type.isUnresolved(domain)
                && domain != Type.ERROR
                && !checker.algebra.overlapsErased(domain, target)) {
            checker.warn("Impossible pattern: " + domain + " cannot match is " + target, owner);
            if (bindCtx != null) {
                checker.walk.declarationTypes.put(bindCtx, Type.ERROR);
            }
            return new MatchTyper.PatternTyping(Type.ERROR, remaining);
        }
        Type narrowBase =
                (remaining != Type.NOTHING && checker.algebra.overlapsErased(remaining, target))
                        ? remaining
                        : domain;
        Type matched =
                !Type.isUnresolved(narrowBase) && narrowBase != Type.ERROR
                        ? checker.algebra.narrowTarget(narrowBase, target)
                        : target;
        if (bindCtx != null) {
            checker.walk.declarationTypes.put(bindCtx, matched);
        }
        match.patternTargetTypes().put(owner, target);

        Class<?> recClass = ji.type();
        Map<TypeVariable<?>, Type> javaEnv = inferJavaRecordEnv(recClass, ji, matched);

        if (args.rest() != null && args.rest().bindingName() != null) {
            checker.warn(
                    "Rest binding is not allowed in record pattern: use ... without def",
                    args.rest());
            checker.walk.declarationTypes.put(args.rest(), Type.ERROR);
            return new MatchTyper.PatternTyping(Type.ERROR, remaining);
        }

        RecordComponent[] comps = recClass.getRecordComponents();
        Map<String, RecordComponent> byName = new HashMap<>();
        for (RecordComponent rc : comps) {
            byName.put(rc.getName(), rc);
        }

        Set<String> seenFields = new LinkedHashSet<>();
        List<String> fieldNames = new ArrayList<>();
        List<Type> fieldTypes = new ArrayList<>();
        List<Method> accessors = new ArrayList<>();
        boolean sawNamed = false;
        int posIdx = 0;
        boolean allIrrefutable = true;
        boolean hadError = false;

        for (AstPattern.PatternArg arg : args.args()) {
            RecordComponent comp;
            if (arg.label() != null) {
                sawNamed = true;
                String fn = arg.label();
                comp = byName.get(fn);
                if (comp == null) {
                    checker.warn(
                            "Unknown record field: " + fn + " on " + recClass.getSimpleName(), arg);
                    hadError = true;
                    continue;
                }
                if (!seenFields.add(fn)) {
                    checker.warn("Duplicate record field: " + fn, arg);
                    hadError = true;
                    continue;
                }
            } else {
                if (sawNamed) {
                    checker.warn("Positional argument after named argument", arg);
                    hadError = true;
                    continue;
                }
                if (posIdx >= comps.length) {
                    checker.warn(
                            "Too many fields in record pattern: "
                                    + recClass.getSimpleName()
                                    + " has "
                                    + comps.length,
                            arg);
                    hadError = true;
                    continue;
                }
                comp = comps[posIdx++];
                seenFields.add(comp.getName());
            }
            Method acc = comp.getAccessor();
            Type compType =
                    JavaTypeBridge.fromJavaType(
                            comp.getGenericType(),
                            comp.getAnnotatedType(),
                            javaEnv,
                            true,
                            false,
                            Nullness.UNSPECIFIED,
                            false);
            fieldNames.add(comp.getName());
            fieldTypes.add(compType);
            accessors.add(acc);
            MatchTyper.PatternTyping sub = match.typePattern(arg.pattern(), compType, compType);
            if (sub.matchedType() == Type.ERROR) {
                hadError = true;
            }
            if (sub.subtractedType() != Type.NOTHING) {
                allIrrefutable = false;
            }
        }
        if (!sawNamed && args.rest() == null && !hadError && posIdx != comps.length) {
            checker.warn(
                    "Wrong number of fields in record pattern: "
                            + recClass.getSimpleName()
                            + " expects "
                            + comps.length
                            + ", got "
                            + posIdx,
                    args);
            hadError = true;
        }
        match.recordDestructures()
                .put(
                        owner,
                        new MatchTyper.RecordDestructureInfo(
                                true,
                                null,
                                recClass,
                                List.copyOf(fieldNames),
                                new int[0],
                                List.copyOf(fieldTypes),
                                List.copyOf(accessors),
                                target));
        if (hadError) {
            return new MatchTyper.PatternTyping(Type.ERROR, remaining);
        }
        Type subtracted =
                (allIrrefutable && !Type.isUnresolved(remaining) && remaining != Type.ERROR)
                        ? checker.algebra.subtractType(remaining, target)
                        : remaining;
        return new MatchTyper.PatternTyping(matched, subtracted);
    }

    Map<TypeVariable<?>, Type> inferJavaRecordEnv(
            Class<?> recClass, JavaInstanceType explicitJi, Type matched) {
        TypeVariable<?>[] tps = recClass.getTypeParameters();
        if (tps.length == 0) {
            return Map.of();
        }
        Map<TypeVariable<?>, Type> env = new HashMap<>();
        List<JavaInstanceType> matchingJis = new ArrayList<>();
        for (Type m : Type.membersOf(matched)) {
            if (m instanceof JavaInstanceType mji
                    && mji.type() == recClass
                    && mji.typeArguments().size() == tps.length) {
                matchingJis.add(mji);
            }
        }
        if (matchingJis.isEmpty() && explicitJi.typeArguments().size() == tps.length) {
            matchingJis.add(explicitJi);
        }
        for (int i = 0; i < tps.length; i++) {
            if (matchingJis.isEmpty()) {
                env.put(tps[i], Type.NULLABLE_ANY);
            } else {
                List<Type> parts = new ArrayList<>(matchingJis.size());
                for (JavaInstanceType mji : matchingJis) {
                    parts.add(mji.typeArguments().get(i));
                }
                env.put(tps[i], Type.union(parts));
            }
        }
        return env;
    }

    private MatchTyper.PatternTyping typeListDestructure(
            AstNode owner,
            Type target,
            AstPattern.PatternArgs args,
            Type domain,
            Type remaining,
            AstPattern.Binding bindCtx) {
        if (!Type.isUnresolved(domain)
                && domain != Type.ERROR
                && !checker.algebra.overlapsErased(domain, target)) {
            checker.warn("Impossible pattern: " + domain + " cannot match is " + target, owner);
            if (bindCtx != null) {
                checker.walk.declarationTypes.put(bindCtx, Type.ERROR);
            }
            return new MatchTyper.PatternTyping(Type.ERROR, remaining);
        }
        Type narrowBase =
                (remaining != Type.NOTHING && checker.algebra.overlapsErased(remaining, target))
                        ? remaining
                        : domain;
        Type matched =
                !Type.isUnresolved(narrowBase) && narrowBase != Type.ERROR
                        ? checker.algebra.narrowTarget(narrowBase, target)
                        : target;
        if (bindCtx != null) {
            checker.walk.declarationTypes.put(bindCtx, matched);
        }
        match.patternTargetTypes().put(owner, target);

        Type elemType = inferListElementType(matched);

        boolean hadError = false;
        for (AstPattern.PatternArg arg : args.args()) {
            if (arg.label() != null) {
                checker.warn("Named argument not allowed in sequence pattern", arg);
                hadError = true;
                continue;
            }
            if (match.typePattern(arg.pattern(), elemType, elemType).matchedType() == Type.ERROR) {
                hadError = true;
            }
        }
        boolean hasRest = args.rest() != null;
        if (hasRest && args.rest().bindingName() != null) {
            org.babblelang.analysis.model.Capability elemCap = inferListElementCapability(matched);
            checker.walk.declarationTypes.put(
                    args.rest(),
                    elemCap != null
                            ? new JavaInstanceType(
                                    java.util.List.class, List.of(elemType), List.of(elemCap))
                            : new JavaInstanceType(java.util.List.class, List.of(elemType)));
        }
        int fixedCount = args.args().size();
        match.sequenceDestructures()
                .put(
                        owner,
                        new MatchTyper.SequenceDestructureInfo(
                                false, null, elemType, fixedCount, hasRest, target));
        if (hadError) {
            return new MatchTyper.PatternTyping(Type.ERROR, remaining);
        }
        Type subtracted =
                (fixedCount == 0
                                && hasRest
                                && !Type.isUnresolved(remaining)
                                && remaining != Type.ERROR)
                        ? checker.algebra.subtractType(remaining, target)
                        : remaining;
        return new MatchTyper.PatternTyping(matched, subtracted);
    }

    private Type inferListElementType(Type matched) {
        List<Type> elems = new ArrayList<>();
        for (Type m : Type.membersOf(matched)) {
            Type projected = checker.algebra.projectToJava(m, java.util.List.class);
            if (projected instanceof JavaInstanceType ji && !ji.typeArguments().isEmpty()) {
                elems.add(ji.typeArguments().get(0));
            }
        }
        return elems.isEmpty() ? Type.NULLABLE_ANY : Type.union(elems);
    }

    private org.babblelang.analysis.model.Capability inferListElementCapability(Type matched) {
        org.babblelang.analysis.model.Capability joined = null;
        for (Type m : Type.membersOf(matched)) {
            Type projected = checker.algebra.projectToJava(m, java.util.List.class);
            if (projected instanceof JavaInstanceType ji && !ji.typeArgCapabilities().isEmpty()) {
                org.babblelang.analysis.model.Capability c = ji.typeArgCapabilities().get(0);
                joined =
                        joined == null
                                ? c
                                : org.babblelang.analysis.model.Capability.join(joined, c);
            } else if (m instanceof Type.CoreCollection cc && !cc.typeArgCapabilities().isEmpty()) {
                org.babblelang.analysis.model.Capability c = cc.typeArgCapabilities().get(0);
                joined =
                        joined == null
                                ? c
                                : org.babblelang.analysis.model.Capability.join(joined, c);
            }
        }
        return joined;
    }

    MatchTyper.PatternTyping typeArrayDestructure(
            AstNode owner,
            Type.Array explicitArr,
            AstPattern.PatternArgs args,
            Type domain,
            Type remaining,
            AstPattern.Binding bindCtx) {
        Type matched;
        Type target;
        if (explicitArr != null) {
            target = explicitArr;
            if (!Type.isUnresolved(domain)
                    && domain != Type.ERROR
                    && !checker.algebra.overlapsErased(domain, target)) {
                checker.warn("Impossible pattern: " + domain + " cannot match is " + target, owner);
                if (bindCtx != null) {
                    checker.walk.declarationTypes.put(bindCtx, Type.ERROR);
                }
                return new MatchTyper.PatternTyping(Type.ERROR, remaining);
            }
            Type narrowBase =
                    (remaining != Type.NOTHING && checker.algebra.overlapsErased(remaining, target))
                            ? remaining
                            : domain;
            matched =
                    !Type.isUnresolved(narrowBase) && narrowBase != Type.ERROR
                            ? checker.algebra.narrowTarget(narrowBase, target)
                            : target;
            match.patternTargetTypes().put(owner, target);
        } else {
            // Bare `is array(...)`: narrow `remaining` (or `domain`) to all Type.Array members.
            Type active = remaining != Type.NOTHING ? remaining : domain;
            List<Type> arrMembers = new ArrayList<>();
            boolean hasAny = false;
            for (Type m : Type.membersOf(domain)) {
                if (m instanceof Type.Array) {
                    arrMembers.add(m);
                } else if (m == Type.ANY || m instanceof TypeVar) {
                    hasAny = true;
                }
            }
            if (arrMembers.isEmpty()
                    && !hasAny
                    && !Type.isUnresolved(domain)
                    && domain != Type.ERROR) {
                checker.warn("Impossible pattern: " + domain + " cannot match is array", owner);
                if (bindCtx != null) {
                    checker.walk.declarationTypes.put(bindCtx, Type.ERROR);
                }
                return new MatchTyper.PatternTyping(Type.ERROR, remaining);
            }
            List<Type> remArrMembers = new ArrayList<>();
            for (Type m : Type.membersOf(active)) {
                if (m instanceof Type.Array) {
                    remArrMembers.add(m);
                }
            }
            List<Type> chosen = !remArrMembers.isEmpty() ? remArrMembers : arrMembers;
            if (!chosen.isEmpty()) {
                matched = Type.union(chosen);
            } else {
                matched = Type.ANY;
            }
            target = chosen.size() == 1 ? chosen.get(0) : null;
            if (target != null) {
                match.patternTargetTypes().put(owner, target);
            }
        }
        if (bindCtx != null) {
            checker.walk.declarationTypes.put(bindCtx, matched);
        }

        List<Type> elemTypes = new ArrayList<>();
        Class<?> arrayClass = null;
        int concreteArrCount = 0;
        for (Type m : Type.membersOf(matched)) {
            if (m instanceof Type.Array a) {
                if (a.shape().isFixedRank() && a.shape().fixedRank() != 1) {
                    checker.warn(
                            "Sequence pattern destructuring requires a 1-D array, got " + a, owner);
                    return new MatchTyper.PatternTyping(Type.ERROR, remaining);
                }
                elemTypes.add(a.element());
                Class<?> checked = JavaTypeBridge.checkedArrayClass(a);
                if (JavaTypeBridge.isBytecodeAccessible(checked)) {
                    arrayClass = checked;
                }
                concreteArrCount++;
            }
        }
        if (concreteArrCount != 1) {
            arrayClass = null;
        }
        Type elemType = elemTypes.isEmpty() ? Type.NULLABLE_ANY : Type.union(elemTypes);

        boolean hadError = false;
        for (AstPattern.PatternArg arg : args.args()) {
            if (arg.label() != null) {
                checker.warn("Named argument not allowed in sequence pattern", arg);
                hadError = true;
                continue;
            }
            if (match.typePattern(arg.pattern(), elemType, elemType).matchedType() == Type.ERROR) {
                hadError = true;
            }
        }
        boolean hasRest = args.rest() != null;
        if (hasRest && args.rest().bindingName() != null) {
            org.babblelang.analysis.model.Capability arrElemCap = null;
            for (Type m : Type.membersOf(matched)) {
                if (m instanceof Type.Array a) {
                    arrElemCap =
                            arrElemCap == null
                                    ? a.elementCapability()
                                    : org.babblelang.analysis.model.Capability.join(
                                            arrElemCap, a.elementCapability());
                }
            }
            Type restType;
            if (concreteArrCount == 1) {
                restType =
                        arrElemCap != null
                                ? new Type.Array(elemType, arrElemCap)
                                : new Type.Array(elemType);
            } else if (concreteArrCount > 1) {
                List<Type> restParts = new ArrayList<>();
                for (Type e : elemTypes) {
                    restParts.add(
                            arrElemCap != null ? new Type.Array(e, arrElemCap) : new Type.Array(e));
                }
                restType = Type.union(restParts);
            } else {
                restType = Type.ANY;
            }
            checker.walk.declarationTypes.put(args.rest(), restType);
        }
        int fixedCount = args.args().size();
        match.sequenceDestructures()
                .put(
                        owner,
                        new MatchTyper.SequenceDestructureInfo(
                                true, arrayClass, elemType, fixedCount, hasRest, target));
        if (hadError) {
            return new MatchTyper.PatternTyping(Type.ERROR, remaining);
        }
        Type subtracted = remaining;
        if (fixedCount == 0
                && hasRest
                && !Type.isUnresolved(remaining)
                && remaining != Type.ERROR) {
            if (target != null) {
                subtracted = checker.algebra.subtractType(remaining, target);
            } else {
                List<Type> remList = new ArrayList<>();
                for (Type m : Type.membersOf(remaining)) {
                    if (!(m instanceof Type.Array)) {
                        remList.add(m);
                    }
                }
                subtracted = remList.isEmpty() ? Type.NOTHING : Type.union(remList);
            }
        }
        return new MatchTyper.PatternTyping(matched, subtracted);
    }

    MatchTyper.PatternTyping typeTupleDestructure(
            AstNode owner,
            TupleType explicitTuple,
            AstPattern.PatternArgs args,
            Type domain,
            Type remaining,
            AstPattern.Binding bindCtx) {
        Type matched;
        Type target;
        if (explicitTuple != null) {
            target = explicitTuple;
            if (!Type.isUnresolved(domain)
                    && domain != Type.ERROR
                    && !checker.algebra.overlapsErased(domain, target)) {
                checker.warn("Impossible pattern: " + domain + " cannot match is " + target, owner);
                if (bindCtx != null) {
                    checker.walk.declarationTypes.put(bindCtx, Type.ERROR);
                }
                return new MatchTyper.PatternTyping(Type.ERROR, remaining);
            }
            Type narrowBase =
                    (remaining != Type.NOTHING && checker.algebra.overlapsErased(remaining, target))
                            ? remaining
                            : domain;
            matched =
                    !Type.isUnresolved(narrowBase) && narrowBase != Type.ERROR
                            ? checker.algebra.narrowTarget(narrowBase, target)
                            : target;
            match.patternTargetTypes().put(owner, target);
        } else {
            Type active = remaining != Type.NOTHING ? remaining : domain;
            List<Type> tupMembers = new ArrayList<>();
            boolean hasAny = false;
            for (Type m : Type.membersOf(domain)) {
                if (m instanceof TupleType
                        || (m instanceof JavaInstanceType ji
                                && ji.type() == org.babblelang.runtime.jvm.Tuple.class)) {
                    tupMembers.add(m);
                } else if (m == Type.ANY || m instanceof TypeVar) {
                    hasAny = true;
                }
            }
            if (tupMembers.isEmpty()
                    && !hasAny
                    && !Type.isUnresolved(domain)
                    && domain != Type.ERROR) {
                checker.warn("Impossible pattern: " + domain + " cannot match is tuple", owner);
                if (bindCtx != null) {
                    checker.walk.declarationTypes.put(bindCtx, Type.ERROR);
                }
                return new MatchTyper.PatternTyping(Type.ERROR, remaining);
            }
            List<Type> remTupMembers = new ArrayList<>();
            for (Type m : Type.membersOf(active)) {
                if (m instanceof TupleType
                        || (m instanceof JavaInstanceType ji
                                && ji.type() == org.babblelang.runtime.jvm.Tuple.class)) {
                    remTupMembers.add(m);
                }
            }
            List<Type> chosen = !remTupMembers.isEmpty() ? remTupMembers : tupMembers;
            if (!chosen.isEmpty()) {
                matched = Type.union(chosen);
            } else {
                matched = new JavaInstanceType(org.babblelang.runtime.jvm.Tuple.class);
            }
            target = chosen.size() == 1 ? chosen.get(0) : null;
            if (target != null) {
                match.patternTargetTypes().put(owner, target);
            }
        }
        if (bindCtx != null) {
            checker.walk.declarationTypes.put(bindCtx, matched);
        }

        TupleType singleTuple = matched instanceof TupleType t ? t : explicitTuple;
        int fixedCount = args.args().size();
        boolean hasRest = args.rest() != null;
        boolean hadError = false;
        if (singleTuple != null && singleTuple.isConcrete()) {
            if (!hasRest && fixedCount != singleTuple.size()) {
                checker.warn(
                        "Wrong number of tuple pattern elements: expected "
                                + singleTuple.size()
                                + ", got "
                                + fixedCount,
                        owner);
                hadError = true;
            } else if (hasRest && fixedCount > singleTuple.size()) {
                checker.warn(
                        "Too many tuple pattern elements: expected at most "
                                + singleTuple.size()
                                + ", got "
                                + fixedCount,
                        owner);
                hadError = true;
            }
        }

        List<Type> slotTypes = new ArrayList<>(fixedCount);
        boolean allIrrefutable = true;
        for (int i = 0; i < fixedCount; i++) {
            AstPattern.PatternArg arg = args.args().get(i);
            if (arg.label() != null) {
                checker.warn("Named argument not allowed in tuple pattern", arg);
                hadError = true;
                slotTypes.add(Type.ERROR);
                continue;
            }
            Type slotType;
            if (singleTuple != null && i < singleTuple.fixedPrefixCount()) {
                slotType = singleTuple.elements().get(i).type();
            } else if (singleTuple != null) {
                slotType = singleTuple.elementUnion();
            } else {
                slotType = Type.NULLABLE_ANY;
            }
            slotTypes.add(slotType);
            MatchTyper.PatternTyping pt = match.typePattern(arg.pattern(), slotType, slotType);
            if (pt.matchedType() == Type.ERROR) {
                hadError = true;
            }
            if (pt.subtractedType() != Type.NOTHING) {
                allIrrefutable = false;
            }
        }
        if (hasRest && args.rest().bindingName() != null) {
            Type restType;
            if (singleTuple != null && singleTuple.isConcrete()) {
                int from = Math.min(fixedCount, singleTuple.size());
                restType = new TupleType(singleTuple.elements().subList(from, singleTuple.size()));
            } else if (singleTuple != null && fixedCount <= singleTuple.fixedPrefixCount()) {
                restType =
                        new TupleType(
                                singleTuple.elements().subList(fixedCount, singleTuple.size()));
            } else {
                restType = new JavaInstanceType(org.babblelang.runtime.jvm.Tuple.class);
            }
            checker.walk.declarationTypes.put(args.rest(), restType);
        }
        Type elemUnion = singleTuple != null ? singleTuple.elementUnion() : Type.NULLABLE_ANY;
        match.sequenceDestructures()
                .put(
                        owner,
                        new MatchTyper.SequenceDestructureInfo(
                                false,
                                true,
                                null,
                                elemUnion,
                                List.copyOf(slotTypes),
                                fixedCount,
                                hasRest,
                                target));
        if (hadError) {
            return new MatchTyper.PatternTyping(Type.ERROR, remaining);
        }
        Type subtracted = remaining;
        if (allIrrefutable
                && singleTuple != null
                && singleTuple.isConcrete()
                && (hasRest ? fixedCount <= singleTuple.size() : fixedCount == singleTuple.size())
                && !Type.isUnresolved(remaining)
                && remaining != Type.ERROR) {
            subtracted = checker.algebra.subtractType(remaining, singleTuple);
        } else if (fixedCount == 0
                && hasRest
                && !Type.isUnresolved(remaining)
                && remaining != Type.ERROR) {
            if (target != null) {
                subtracted = checker.algebra.subtractType(remaining, target);
            } else {
                List<Type> remList = new ArrayList<>();
                for (Type m : Type.membersOf(remaining)) {
                    if (!(m instanceof TupleType)
                            && !(m instanceof JavaInstanceType ji
                                    && ji.type() == org.babblelang.runtime.jvm.Tuple.class)) {
                        remList.add(m);
                    }
                }
                subtracted = remList.isEmpty() ? Type.NOTHING : Type.union(remList);
            }
        }
        return new MatchTyper.PatternTyping(matched, subtracted);
    }
}
