package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.common.SourceSpan;

/**
 * Type-checking and AST-to-{@link TypedExpr} desugaring for irrefutable {@code def}-level tuple and
 * record destructuring ({@code BIP077-D3}):
 *
 * <pre>
 *   def (a, b) = pair
 *   def ModelConfig(hiddenDim: dModel, numHeads: nHeads, ...) = model.config
 *   def (kSlice, vSlice) = maybeKv otherwise (return)
 * </pre>
 */
final class DefDestructureTyper {
    private DefDestructureTyper() {}

    /** Resolved metadata for a {@link AstPattern.DefDestrPattern.DefRecord}. */
    record RecordDestructureInfo(
            TypeDescriptor descriptor,
            List<String> fieldNames,
            List<Integer> memberIndices,
            List<Type> fieldTypes,
            List<AstPattern.DefRecordElem> elemPatterns) {}

    static Type typeDefDestructure(TypeChecker checker, AstExpr.DefDestructure ctx) {
        Type rhsType = checker.synth(ctx.value());
        if (rhsType == Type.NOTHING) {
            bindAllError(checker, ctx.pattern(), Type.NOTHING);
            return Type.NOTHING;
        }
        if (rhsType == Type.ERROR || Type.isUnresolved(rhsType)) {
            bindAllError(checker, ctx.pattern(), Type.ERROR);
            return Type.ERROR;
        }
        checkPattern(checker, ctx.pattern(), rhsType);
        return Type.NULL;
    }

    private static void checkPattern(
            TypeChecker checker, AstPattern.DefDestrPattern pat, Type domain) {
        switch (pat) {
            case AstPattern.DefDestrPattern.DefTuple tupPat ->
                    checkTuplePattern(checker, tupPat, domain);
            case AstPattern.DefDestrPattern.DefRecord recPat ->
                    checkRecordPattern(checker, recPat, domain);
        }
    }

    private static void checkTuplePattern(
            TypeChecker checker, AstPattern.DefDestrPattern.DefTuple pat, Type domain) {
        if (!(domain instanceof TupleType tup)) {
            checker.warn(
                    "Cannot destructure non-tuple type "
                            + TypeDisplay.display(domain)
                            + " with tuple pattern",
                    pat);
            bindAllError(checker, pat, Type.ERROR);
            return;
        }
        List<AstPattern.DefTupleElem> elems = pat.elements();
        if (elems.size() != tup.size()) {
            checker.warn(
                    "Tuple pattern has "
                            + elems.size()
                            + " element(s), but "
                            + TypeDisplay.display(domain)
                            + " has "
                            + tup.size(),
                    pat);
            bindAllError(checker, pat, Type.ERROR);
            return;
        }
        checker.walk.types.put(pat, domain);
        for (int i = 0; i < elems.size(); i++) {
            Type elemType = tup.elements().get(i).type();
            AstPattern.DefTupleElem elem = elems.get(i);
            switch (elem) {
                case AstPattern.DefTupleElem.Nested nested ->
                        checkPattern(checker, nested.pattern(), elemType);
                case AstPattern.DefTupleElem.Bind bind -> {
                    Type boundType = elemType;
                    if (bind.type() != null) {
                        org.babblelang.analysis.model.QualType qt =
                                checker.annotator.qualAnnotation(
                                        bind.type(),
                                        checker.scopeOf(bind),
                                        Capability.Position.ANNOTATED_LOCAL);
                        Type declared = qt.type();
                        checker.walk.declaredCapabilities.put(bind, qt.capability());
                        if (declared != Type.ERROR) {
                            if (qt.capability().isConst()) {
                                checker.subsumesBorrow(bind, bind, elemType, declared);
                            } else {
                                checker.subsumes(bind, bind, elemType, declared);
                            }
                            int wRank = checker.algebra.wideningRank(elemType, declared);
                            if (wRank >= 0) {
                                checker.walk.widened.merge(bind, wRank, Math::max);
                            }
                            boundType = declared;
                        } else {
                            boundType = Type.ERROR;
                        }
                    }
                    checker.walk.declarationTypes.put(bind, boundType);
                    checker.walk.types.put(bind, boundType);
                }
            }
        }
    }

    private static void checkRecordPattern(
            TypeChecker checker, AstPattern.DefDestrPattern.DefRecord pat, Type domain) {
        TypeDescriptor targetDesc = resolveRecordTarget(checker, pat);
        if (targetDesc == null) {
            bindAllError(checker, pat, Type.ERROR);
            return;
        }
        if (!targetDesc.isRecord()) {
            checker.warn("Destructuring def requires a record type, got " + targetDesc.name, pat);
            bindAllError(checker, pat, Type.ERROR);
            return;
        }
        if (!(domain instanceof InstanceType inst) || inst.descriptor() != targetDesc) {
            checker.warn(
                    "Cannot destructure "
                            + TypeDisplay.display(domain)
                            + " as record "
                            + targetDesc.name,
                    pat);
            bindAllError(checker, pat, Type.ERROR);
            return;
        }
        List<TypeDescriptor.Member> headerFields = headerFieldMembers(targetDesc);
        Map<String, TypeDescriptor.Member> fieldByName = new HashMap<>(headerFields.size() * 2);
        for (TypeDescriptor.Member m : headerFields) {
            fieldByName.put(m.name, m);
        }
        List<AstPattern.DefRecordArg> args = pat.args();
        boolean hasRest = pat.hasRest();
        boolean sawNamed = false;
        boolean sawPositional = false;
        for (AstPattern.DefRecordArg a : args) {
            if (a.fieldName() != null) {
                sawNamed = true;
            } else {
                sawPositional = true;
            }
        }
        if (sawNamed && sawPositional) {
            checker.warn("Cannot mix positional and named fields in record destructuring", pat);
            bindAllError(checker, pat, Type.ERROR);
            return;
        }
        Map<TypeVar, Type> subst = checker.algebra.instanceEnv(inst);
        List<String> fieldNames = new ArrayList<>(args.size());
        List<Integer> memberIndices = new ArrayList<>(args.size());
        List<Type> fieldTypes = new ArrayList<>(args.size());
        List<AstPattern.DefRecordElem> elemPatterns = new ArrayList<>(args.size());

        if (sawPositional) {
            if ((!hasRest && args.size() != headerFields.size())
                    || (hasRest && args.size() > headerFields.size())) {
                checker.warn(
                        "Record "
                                + targetDesc.name
                                + " has "
                                + headerFields.size()
                                + " field(s), got "
                                + args.size(),
                        pat);
                bindAllError(checker, pat, Type.ERROR);
                return;
            }
            for (int i = 0; i < args.size(); i++) {
                TypeDescriptor.Member m = headerFields.get(i);
                Type ft = checker.algebra.substitute(checker.memberType(targetDesc, m), subst);
                AstPattern.DefRecordElem elem = args.get(i).elem();
                checkNotPrivate(checker, m, elem, args.get(i).span());
                fieldNames.add(m.name);
                memberIndices.add(m.index);
                fieldTypes.add(ft);
                elemPatterns.add(elem);
                checkRecordElem(checker, elem, ft);
            }
        } else {
            Set<String> seenFields = new HashSet<>();
            for (AstPattern.DefRecordArg na : args) {
                String fname = na.fieldName();
                if (!seenFields.add(fname)) {
                    checker.diag.warn(
                            "Duplicate field in record destructuring: " + fname, na.fieldSpan());
                    bindAllError(checker, na.elem(), Type.ERROR);
                    continue;
                }
                TypeDescriptor.Member m = fieldByName.get(fname);
                if (m == null) {
                    TypeDescriptor.Member anyMem = targetDesc.members.get(fname);
                    if (anyMem != null && !anyMem.isMethod() && !anyMem.hasFunction) {
                        m = anyMem;
                    }
                }
                if (m == null) {
                    checker.diag.warn(
                            "No such field in record " + targetDesc.name + ": " + fname,
                            na.fieldSpan());
                    bindAllError(checker, na.elem(), Type.ERROR);
                    continue;
                }
                checkNotPrivate(checker, m, na.elem(), na.span());
                Type ft = checker.algebra.substitute(checker.memberType(targetDesc, m), subst);
                fieldNames.add(m.name);
                memberIndices.add(m.index);
                fieldTypes.add(ft);
                elemPatterns.add(na.elem());
                checkRecordElem(checker, na.elem(), ft);
            }
            if (!hasRest) {
                for (TypeDescriptor.Member hf : headerFields) {
                    if (!seenFields.contains(hf.name)) {
                        checker.warn(
                                "Record destructuring of "
                                        + targetDesc.name
                                        + " omits field '"
                                        + hf.name
                                        + "' (add ', ...' to ignore remaining fields)",
                                pat);
                        break;
                    }
                }
            }
        }
        checker.walk.types.put(pat, domain);
        checker.walk.defRecordInfos.put(
                pat,
                new RecordDestructureInfo(
                        targetDesc, fieldNames, memberIndices, fieldTypes, elemPatterns));
        int[] memIdxArr = new int[memberIndices.size()];
        PrimitiveKind[] kindArr = new PrimitiveKind[memberIndices.size()];
        for (int i = 0; i < memIdxArr.length; i++) {
            memIdxArr[i] = memberIndices.get(i);
            kindArr[i] = PrimitiveKind.storageOf(fieldTypes.get(i));
        }
        checker.pass
                .analysis
                .lowering()
                .setRecordDestructureTarget(
                        pat,
                        new LoweringTargets.RecordDestructureTarget(
                                false,
                                targetDesc.id,
                                null,
                                fieldNames.toArray(new String[0]),
                                memIdxArr,
                                kindArr,
                                null,
                                null));
    }

    /** A private member is reachable only as {@code this.x}, but {@code _} may skip it. */
    private static void checkNotPrivate(
            TypeChecker checker,
            TypeDescriptor.Member member,
            AstPattern.DefRecordElem elem,
            SourceSpan span) {
        boolean skipped =
                elem instanceof AstPattern.DefRecordElem.Bind bind && "_".equals(bind.name());
        if (member.isPrivate() && !skipped) {
            checker.diag.warn(member.name + " is private", span);
        }
    }

    private static void checkRecordElem(
            TypeChecker checker, AstPattern.DefRecordElem elem, Type fieldType) {
        switch (elem) {
            case AstPattern.DefRecordElem.Nested nested ->
                    checkPattern(checker, nested.pattern(), fieldType);
            case AstPattern.DefRecordElem.Bind bind -> {
                checker.walk.declarationTypes.put(bind, fieldType);
                checker.walk.types.put(bind, fieldType);
            }
        }
    }

    private static List<TypeDescriptor.Member> headerFieldMembers(TypeDescriptor desc) {
        List<TypeDescriptor.Member> out = new ArrayList<>();
        if (!desc.constructors.isEmpty()) {
            TypeDescriptor.Constructor primary = desc.constructors.get(0);
            for (Integer mi : primary.parameterMembers) {
                if (mi >= 0) {
                    for (TypeDescriptor.Member m : desc.members.values()) {
                        if (m.index == mi) {
                            out.add(m);
                            break;
                        }
                    }
                }
            }
        }
        return out;
    }

    private static TypeDescriptor resolveRecordTarget(
            TypeChecker checker, AstPattern.DefDestrPattern.DefRecord pat) {
        ScopeNode scope = checker.occurrenceScope(pat);
        if (scope == null) {
            scope = checker.scopeOf(pat);
        }
        List<String> path = pat.targetPath();
        String rootName = path.getFirst();
        Type cur = resolveRootNameType(checker, pat, rootName, scope);
        if (cur == null || cur == Type.ERROR) {
            return null;
        }
        String pathText = String.join(".", path);
        for (int i = 1; i < path.size(); i++) {
            String mname = path.get(i);
            if (cur instanceof Type.Module || cur instanceof Type.ClassValue) {
                cur = checker.members.member(cur, mname, false, pat, pathText);
            } else {
                checker.warn("Not a module or type container: " + rootName, pat);
                return null;
            }
            if (cur == null || cur == Type.ERROR) {
                return null;
            }
        }
        if (cur instanceof Type.ClassValue cv) {
            return cv.descriptor();
        }
        if (cur instanceof Type.TypeAlias alias && alias.aliased() instanceof Type.ClassValue cv) {
            return cv.descriptor();
        }
        checker.warn(
                "Destructuring def target must be a record type, got " + TypeDisplay.display(cur),
                pat);
        return null;
    }

    private static Type resolveRootNameType(
            TypeChecker checker,
            AstPattern.DefDestrPattern.DefRecord pat,
            String name,
            ScopeNode scope) {
        Object resolved = TypeChecker.resolveName(pat, name, scope);
        if (resolved instanceof AstNode decl) {
            return checker.typeOfDeclaration(decl);
        }
        checker.warn("No such name: " + name, pat);
        return Type.ERROR;
    }

    private static void bindAllError(TypeChecker checker, AstNode ctx, Type type) {
        switch (ctx) {
            case AstPattern.DefTupleElem.Bind bind -> {
                checker.walk.declarationTypes.put(bind, type);
                checker.walk.types.put(bind, type);
            }
            case AstPattern.DefRecordElem.Bind bind -> {
                checker.walk.declarationTypes.put(bind, type);
                checker.walk.types.put(bind, type);
            }
            case AstPattern.DefDestrPattern.DefTuple tp -> {
                for (AstPattern.DefTupleElem e : tp.elements()) {
                    bindAllError(checker, e, type);
                }
            }
            case AstPattern.DefDestrPattern.DefRecord rp -> {
                for (AstPattern.DefRecordArg a : rp.args()) {
                    bindAllError(checker, a, type);
                }
            }
            case AstPattern.DefTupleElem.Nested n -> bindAllError(checker, n.pattern(), type);
            case AstPattern.DefRecordElem.Nested n -> bindAllError(checker, n.pattern(), type);
            case AstPattern.DefRecordArg a -> bindAllError(checker, a.elem(), type);
            default -> {}
        }
    }

    // ---------------------------------------------------------------- TypedTreeEmitter desugaring

    /**
     * Emits {@code def (a, b) = rhs} / {@code def Rec(...) = rhs} as a transparent {@link
     * TypedExpr.Block} binding a synthetic temporary for {@code rhs} and declaring each leaf
     * variable via ordinary {@link TypedExpr.LocalDecl} reading tuple elements or record fields.
     */
    static TypedExpr emitDefDestructure(TypedTreeEmitter b, AstExpr.DefDestructure ctx) {
        TypedExpr rhsExpr = b.buildExpr(ctx.value());
        List<TypedExpr> stmts = new ArrayList<>();
        List<BindingId> syntheticFrameBindings = new ArrayList<>();
        SourceSpan sp = b.span(ctx);
        Object orig = b.origin(ctx);

        emitPatternBindings(b, ctx.pattern(), rhsExpr, stmts, syntheticFrameBindings);

        return new TypedExpr.Block(
                b.nextNodeId++,
                stmts,
                false,
                false,
                syntheticFrameBindings,
                List.of(),
                new boolean[0],
                false,
                Type.NULL,
                sp,
                orig);
    }

    private static void emitPatternBindings(
            TypedTreeEmitter b,
            AstPattern.DefDestrPattern pat,
            TypedExpr valueExpr,
            List<TypedExpr> stmts,
            List<BindingId> syntheticFrameBindings) {
        SourceSpan patSpan = b.span(pat);
        Type valType = valueExpr.type();
        BindingId tmpId = createSyntheticTemp(b, valType, patSpan, syntheticFrameBindings);
        stmts.add(
                new TypedExpr.LocalDecl(
                        b.nextNodeId++,
                        tmpId,
                        tmpId.name(),
                        LoweringTargets.DefKind.LEXICAL,
                        -1,
                        -1,
                        null,
                        null,
                        false,
                        false,
                        false,
                        valueExpr,
                        patSpan,
                        valType,
                        patSpan,
                        null));

        if (pat instanceof AstPattern.DefDestrPattern.DefTuple tp
                && valType instanceof TupleType tup) {
            List<AstPattern.DefTupleElem> elems = tp.elements();
            for (int i = 0; i < elems.size() && i < tup.size(); i++) {
                AstPattern.DefTupleElem elem = elems.get(i);
                Type elemType = tup.elements().get(i).type();
                SourceSpan esp = b.span(elem);
                if (elem instanceof AstPattern.DefTupleElem.Bind bind && "_".equals(bind.name())) {
                    continue;
                }
                TypedExpr readExpr = buildTupleGetExpr(b, tmpId, valType, i, elemType, esp);
                if (elem instanceof AstPattern.DefTupleElem.Nested nested) {
                    emitPatternBindings(
                            b, nested.pattern(), readExpr, stmts, syntheticFrameBindings);
                } else if (elem instanceof AstPattern.DefTupleElem.Bind bind) {
                    String name = bind.name();
                    BindingId bid =
                            b.bindings.registerBinding(bind, name, BindingId.BindingKind.LOCAL_DEF);
                    Type declared =
                            bind.type() != null ? b.checker.annotations().get(bind.type()) : null;
                    Capability declCap = b.results.declaredCapabilities.get(bind);
                    int wRank = b.results.widened.getOrDefault(bind, 0);
                    if (wRank > 0) {
                        readExpr = b.maybeWrapWiden(readExpr, wRank, bind);
                    }
                    Type boundType = b.declTypeOf(bind);
                    stmts.add(
                            new TypedExpr.LocalDecl(
                                    b.nextNodeId++,
                                    bid,
                                    name,
                                    LoweringTargets.DefKind.LEXICAL,
                                    -1,
                                    -1,
                                    declared,
                                    declCap,
                                    false,
                                    false,
                                    false,
                                    readExpr,
                                    esp,
                                    boundType,
                                    esp,
                                    b.origin(bind)));
                }
            }
        } else if (pat instanceof AstPattern.DefDestrPattern.DefRecord rp) {
            RecordDestructureInfo info = b.results.defRecordInfos.get(rp);
            if (info == null) {
                return;
            }
            int ownerTid = b.typeNodeIds.getOrDefault(info.descriptor(), -1);
            for (int i = 0; i < info.elemPatterns().size(); i++) {
                AstPattern.DefRecordElem elem = info.elemPatterns().get(i);
                if (elem instanceof AstPattern.DefRecordElem.Bind bind && "_".equals(bind.name())) {
                    continue;
                }
                String fieldName = info.fieldNames().get(i);
                int memberIndex = info.memberIndices().get(i);
                Type fieldType = info.fieldTypes().get(i);
                SourceSpan esp = b.span(elem);
                TypedExpr.VarRef tmpRef = buildSyntheticRef(b, tmpId, valType, esp);
                TypedExpr readExpr =
                        new TypedExpr.FieldRead(
                                b.nextNodeId++,
                                tmpRef,
                                false,
                                fieldName,
                                info.descriptor(),
                                ownerTid,
                                memberIndex,
                                false,
                                false,
                                true,
                                false,
                                false,
                                esp,
                                b.resolveMemberReadTarget(tmpRef, fieldName),
                                fieldType,
                                esp,
                                null);
                if (elem instanceof AstPattern.DefRecordElem.Nested nested) {
                    emitPatternBindings(
                            b, nested.pattern(), readExpr, stmts, syntheticFrameBindings);
                } else if (elem instanceof AstPattern.DefRecordElem.Bind bind) {
                    String name = bind.name();
                    BindingId bid =
                            b.bindings.registerBinding(bind, name, BindingId.BindingKind.LOCAL_DEF);
                    stmts.add(
                            new TypedExpr.LocalDecl(
                                    b.nextNodeId++,
                                    bid,
                                    name,
                                    LoweringTargets.DefKind.LEXICAL,
                                    -1,
                                    -1,
                                    null,
                                    null,
                                    false,
                                    false,
                                    false,
                                    readExpr,
                                    esp,
                                    fieldType,
                                    esp,
                                    b.origin(bind)));
                }
            }
        }
    }

    private static BindingId createSyntheticTemp(
            TypedTreeEmitter b,
            Type valType,
            SourceSpan span,
            List<BindingId> syntheticFrameBindings) {
        int idNum = b.nextBindingId++;
        String tmpName = "$destr_" + idNum;
        BindingId tmpId = new BindingId(idNum, tmpName, BindingId.BindingKind.LOCAL_DEF);
        b.bindingInfos.put(
                tmpId,
                new BindingInfo(
                        tmpId,
                        valType,
                        null,
                        PrimitiveKind.storageOf(valType),
                        false,
                        false,
                        false,
                        false,
                        true,
                        false,
                        b.currentCallableId(),
                        -1,
                        b.currentCallableId(),
                        false,
                        false,
                        false,
                        false,
                        true,
                        VariableKind.DEFINITION,
                        false,
                        false,
                        true,
                        span,
                        null));
        syntheticFrameBindings.add(tmpId);
        return tmpId;
    }

    private static TypedExpr.VarRef buildSyntheticRef(
            TypedTreeEmitter b, BindingId tmpId, Type valType, SourceSpan span) {
        return new TypedExpr.VarRef(
                b.nextNodeId++,
                tmpId,
                tmpId.name(),
                TypedExpr.VarRefKind.LOCAL,
                true,
                false,
                false,
                valType,
                span,
                null);
    }

    private static TypedExpr buildTupleGetExpr(
            TypedTreeEmitter b,
            BindingId tmpId,
            Type tupleType,
            int index,
            Type elemType,
            SourceSpan span) {
        TypedExpr.VarRef tmpRef = buildSyntheticRef(b, tmpId, tupleType, span);
        FunctionType getFnType =
                new FunctionType(
                        List.of(new CallableParam("index", Type.INT, false, false, true, false)),
                        elemType,
                        OperatorTypes.PURE_DET_NOTHROW);
        TypedExpr.FieldRead callee =
                new TypedExpr.FieldRead(
                        b.nextNodeId++,
                        tmpRef,
                        false,
                        "get",
                        null,
                        -1,
                        -1,
                        false,
                        false,
                        false,
                        false,
                        false,
                        span,
                        b.resolveMemberReadTarget(tmpRef, "get"),
                        getFnType,
                        span,
                        null);
        TypedExpr.Literal idxLit =
                new TypedExpr.Literal(
                        b.nextNodeId++,
                        TypedExpr.LiteralKind.INT,
                        index,
                        Integer.toString(index),
                        Type.INT,
                        span,
                        null);
        List<TypedExpr.CallArg> getArgs =
                List.of(new TypedExpr.CallArg(null, false, idxLit, span, null, null, null, null));
        LoweringTargets.ArgumentBinding getBinding =
                org.babblelang.analysis.typed.ArgumentBinder.computeArgumentBinding(
                        getFnType.parameters(), getArgs, null, null);
        return new TypedExpr.InvokeValue(
                b.nextNodeId++,
                callee,
                span,
                span.line(),
                null,
                getArgs,
                getBinding,
                null,
                new org.babblelang.analysis.typed.ResolvedTarget.Call.Babble(getFnType, getBinding),
                null,
                elemType,
                span,
                null);
    }
}
