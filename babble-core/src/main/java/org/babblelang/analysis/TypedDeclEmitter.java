package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.EffectChecker;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.ParsedEffectPrefix;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedOverloadResolution;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.typed.TypedTypeRef;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.common.ClassShape;
import org.babblelang.common.SourceSpan;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;

/**
 * Declaration, callable, and effect-prefix emitter for {@link TypingPass} / {@link
 * TypedTreeEmitter} ({@code BIP053-I1}, {@code BIP015-I4}).
 */
final class TypedDeclEmitter {
    private final TypedTreeEmitter b;

    TypedDeclEmitter(TypedTreeEmitter b) {
        this.b = b;
    }

    int ensureTypeDeclBuilt(TypeNode node) {
        int tid = b.typeNodeIds.computeIfAbsent(node.descriptor, k -> b.nextTypeDeclId++);
        b.typeDescById.put(tid, node.descriptor);
        for (TypedTypeDecl existing : b.builtTypes) {
            if (existing.id() == tid) {
                return tid;
            }
        }
        boolean isClassOrObj = !node.isInterface();
        b.typeDeclStack.push(isClassOrObj ? tid : -1);

        List<TypedFieldDecl> fields = new ArrayList<>();
        List<TypedFieldDecl> staticFields = new ArrayList<>();
        List<TypedCallable> methods = new ArrayList<>();
        List<TypedCallable> staticMethods = new ArrayList<>();
        List<TypedCallable> inits = new ArrayList<>();
        List<TypedExpr> bodyStmts = new ArrayList<>();
        List<TypedExpr> staticStmts = new ArrayList<>();

        b.checker.keptParameters(node.descriptor); // recorded for the modules that import the type
        buildMembers(node, tid, node.members.values(), false, fields, methods);

        for (TypeNode.Constructor ctor : node.constructors) {
            inits.add(buildConstructorCallable(node, tid, ctor));
        }

        AstExpr.Block bodyBlock = null;
        AstExpr.Block staticBlock = null;
        List<AstType> parentTypes = List.of();
        boolean hasPrimaryHeader = false;
        List<TypedTypeDecl.TypedEnumConstant> enumConstants = List.of();
        if (node.ctx instanceof AstExpr.ClassDef cls) {
            bodyBlock = cls.body();
            staticBlock = cls.staticBody();
            parentTypes = cls.implementsList();
            hasPrimaryHeader = !cls.params().isEmpty();
        } else if (node.ctx instanceof AstExpr.InterfaceDef iface) {
            bodyBlock = iface.body();
            staticBlock = iface.staticBody();
            parentTypes = iface.extendsList();
        } else if (node.ctx instanceof AstExpr.EnumDef en) {
            staticBlock = en.staticBody();
            parentTypes = en.implementsList();
            // Build enum constant initializers outside instance `this` scope.
            b.typeDeclStack.push(-1);
            List<TypedTypeDecl.TypedEnumConstant> consts =
                    new ArrayList<>(node.enumConstAsts.size());
            for (TypeNode.EnumConstAst c : node.enumConstAsts) {
                TypedExpr initExpr = c.initExpr != null ? b.buildExpr(c.initExpr) : null;
                consts.add(
                        new TypedTypeDecl.TypedEnumConstant(
                                c.name, c.ordinal, initExpr, b.span(c.declaration)));
            }
            b.typeDeclStack.pop();
            enumConstants = consts;
            if (en.body() != null) {
                for (AstExpr e : en.body().expressions()) {
                    if (e instanceof AstExpr.Def def && b.pass.enumConstantDefs.containsKey(def)) {
                        continue;
                    }
                    bodyStmts.add(b.buildExpr(e));
                }
            }
        }
        if (bodyBlock != null) {
            for (AstExpr e : bodyBlock.expressions()) {
                bodyStmts.add(b.buildExpr(e));
            }
        }

        // Static block has no instance `this`; push -1 while building static members/statements.
        b.typeDeclStack.push(-1);
        buildMembers(node, tid, node.statics.values(), true, staticFields, staticMethods);
        if (staticBlock != null) {
            for (AstExpr e : staticBlock.expressions()) {
                staticStmts.add(b.buildExpr(e));
            }
        }
        b.typeDeclStack.pop();

        List<BindingId> declaredFrame = b.bindings.resolveFrameBindings(node.ctx);
        List<BindingId> captures = b.bindings.resolveCapturedBindings(node.ctx);
        b.typeDeclStack.pop();

        List<TypedTypeRef> parentTypeRefs = buildTypeList(parentTypes);
        boolean hasStaticBlock = staticBlock != null;
        boolean staticNs =
                staticBlock != null
                        && b.resolution != null
                        && b.resolution.isNamespaceScope(staticBlock);
        List<BindingId> staticDeclared =
                staticBlock != null ? b.bindings.resolveFrameBindings(staticBlock) : List.of();
        boolean inFile = node.ctx != null && b.checker.inFile(node.ctx);
        boolean isStaticTopLevel = isStaticTopLevelTypeExpr(node.ctx);
        String declName = node.ctx != null ? b.pass.analysis.definedName(node.ctx) : node.name;

        TypedTypeDecl decl =
                new TypedTypeDecl(
                        tid,
                        node.id,
                        node.kind,
                        declName,
                        node.descriptor,
                        inFile,
                        isStaticTopLevel,
                        node.typeParameters,
                        node.descriptor.parents,
                        parentTypeRefs,
                        fields,
                        staticFields,
                        inits,
                        methods,
                        staticMethods,
                        bodyStmts,
                        staticStmts,
                        hasStaticBlock,
                        staticBlock != null ? b.span(staticBlock) : SourceSpan.UNKNOWN,
                        staticNs,
                        staticDeclared,
                        declaredFrame,
                        captures,
                        hasPrimaryHeader,
                        node.uninitializedFields,
                        enumConstants,
                        b.span(node.ctx),
                        b.origin(node.ctx));
        b.builtTypes.add(decl);
        return tid;
    }

    boolean isStaticTopLevelTypeExpr(AstNode typeExpr) {
        AstNode cur = typeExpr;
        while (cur != null) {
            AstNode parent = b.checker.parent(cur);
            if (parent instanceof AstFile) {
                return true;
            }
            if (parent instanceof AstExpr.Def def && ScopeAnalysis.isDefValue(def, cur)) {
                cur = def;
            } else if (parent instanceof AstExpr.Call call && call.callee() == cur) {
                cur = call;
            } else if (parent instanceof AstExpr.Block block
                    && block.expressions().size() == 1
                    && !b.pass.analysis.opensScope(block)) {
                cur = block;
            } else {
                return false;
            }
        }
        return false;
    }

    List<TypedTypeRef> buildTypeList(List<AstType> typeList) {
        if (typeList == null || typeList.isEmpty()) {
            return List.of();
        }
        List<TypedTypeRef> out = new ArrayList<>(typeList.size());
        for (AstType t : typeList) {
            TypedTypeRef ref = buildTypeRef(t, t);
            if (ref != null
                    && ref.rootBinding() == null
                    && ref.path().size() == 1
                    && ("Send".equals(ref.path().get(0)) || "Sync".equals(ref.path().get(0)))) {
                continue;
            }
            out.add(ref);
        }
        return out;
    }

    TypedTypeRef buildTypeRef(AstType type, AstNode occurrence) {
        if (type == null) {
            return null;
        }
        AstType.Simple simple = ScopeAnalysis.simpleType(type);
        List<String> path = simple != null ? simple.path() : List.of();
        BindingId root = null;
        if (b.resolution != null && occurrence != null) {
            Resolution.Variable v = b.resolution.variable(occurrence);
            if (v != null) {
                root = b.bindings.resolveResolutionVar(v, occurrence);
            }
        }
        return new TypedTypeRef(type.line(), AstText.compact(type), path, root);
    }

    private void buildMembers(
            TypeNode node,
            int tid,
            Iterable<TypeNode.Member> members,
            boolean isStatic,
            List<TypedFieldDecl> outFields,
            List<TypedCallable> outMethods) {
        for (TypeNode.Member m : members) {
            if (node.isEnum()
                    && (m.declaration == node.ctx
                            || (m.declaration instanceof AstExpr.Def def
                                    && b.pass.enumConstantDefs.containsKey(def)))) {
                continue;
            }
            int methodCid = -1;
            List<Integer> ovCids = List.of();
            if (m.function != null) {
                TypedCallable mc = buildFunctionCallable(m.function, tid, m.name, isStatic);
                methodCid = mc.id();
                outMethods.add(mc);
            } else if (m.isOverload() && m.overloadFunctions != null) {
                List<Integer> ids = new ArrayList<>(m.overloadFunctions.size());
                for (AstExpr.Fn ovFn : m.overloadFunctions) {
                    TypedCallable mc = buildFunctionCallable(ovFn, tid, m.name, isStatic);
                    ids.add(mc.id());
                    outMethods.add(mc);
                }
                ovCids = ids;
            }
            BindingId fb =
                    m.declaration != null
                            ? b.bindings.registerBinding(
                                    m.declaration,
                                    m.name,
                                    isStatic
                                            ? BindingId.BindingKind.STATIC_FIELD
                                            : BindingId.BindingKind.FIELD)
                            : null;
            TypedExpr initExpr =
                    m.declaration instanceof AstExpr.Def def && def.value() != null
                            ? b.buildExpr(def.value())
                            : null;
            if (!node.isInterface()
                    && !isStatic
                    && !m.isMutable()
                    && !m.isMethod()
                    && !m.isOverload()
                    && !node.parameterMembers.contains(m.index)
                    && initExpr != null) {
                m.descriptor.defaultCollectionKind =
                        org.babblelang.analysis.effects.ConcreteCollectionNothrow
                                .extractDirectFactoryKind(initExpr);
            }
            Type ft = b.checker.memberType(node, m);
            outFields.add(
                    new TypedFieldDecl(
                            m.index,
                            m.name,
                            fb,
                            ft,
                            m.descriptor.capability,
                            m.isMutable(),
                            m.isPrivate(),
                            isStatic,
                            !isStatic && node.parameterMembers.contains(m.index),
                            m.isMethod(),
                            m.isOverload(),
                            initExpr,
                            methodCid,
                            ovCids,
                            b.span(m.declaration),
                            b.origin(m.declaration)));
        }
    }

    TypedCallable buildFunctionCallable(
            AstExpr.Fn fn, int ownerTypeDeclId, String memberName, boolean isStatic) {
        int cid = b.callableIds.computeIfAbsent(fn, k -> b.nextCallableId++);
        TypedCallable existing = b.callablesById.get(cid);
        if (existing != null) {
            return existing;
        }
        b.callableStack.push(cid);
        b.insideFunctionDepth++;

        Type rawType = b.typeOf(fn);
        FunctionType sig = rawType instanceof FunctionType f ? f : null;
        Type declaredReturn =
                fn.returnType() != null
                        ? b.checker
                                .annotator
                                .qualAnnotation(
                                        fn.returnType(),
                                        b.checker.scopeOf(fn),
                                        Capability.Position.RETURN)
                                .type()
                        : null;
        boolean inFile = b.checker.inFile(fn);
        List<AstExpr.Param> rawParams = fn.params();
        int kwStart = b.pass.analysis.calls().keywordOnlyStart(fn);
        int restIdx = b.pass.analysis.calls().restIndex(fn);
        int reqParams =
                b.pass.analysis.calls().parameters(fn) != null
                        ? b.pass.analysis.calls().requiredParameters(fn)
                        : rawParams.size();

        int packRestIdx = sig != null ? sig.packRestIndex() : -1;
        if (packRestIdx >= 0) {
            b.pass.analysis.calls().markPackRest(fn, packRestIdx);
            restIdx = -1;
        }
        List<TypedParam> params = new ArrayList<>(rawParams.size());
        for (int i = 0; i < rawParams.size(); i++) {
            AstExpr.Param p = rawParams.get(i);
            String pName = p.name();
            BindingId pb = b.bindings.registerBinding(p, pName, BindingId.BindingKind.PARAM);
            Type pt = b.declTypeOf(p);
            Type declaredPt = b.declaredAnnotationType(p);
            Capability cap = b.results.declaredCapabilities.get(p);
            if (cap == null) {
                EffectChecker.ParamMods pm =
                        b.checker.effectChecker != null
                                ? b.checker.effectModifiers.parseParamMods(p, false)
                                : new EffectChecker.ParamMods(false, false, false);
                cap = pm.toCapability(Capability.Position.PARAM);
            }
            TypedExpr defVal = p.defaultValue() != null ? b.buildExpr(p.defaultValue()) : null;
            params.add(
                    new TypedParam(
                            i,
                            pb,
                            pName,
                            pt,
                            declaredPt,
                            p.isVar(),
                            false,
                            false,
                            -1,
                            p.restKind() != AstType.RestKind.NONE && i != packRestIdx,
                            p.restKind() == AstType.RestKind.OPTIONAL_VARIADIC,
                            i >= kwStart,
                            cap,
                            EffectModifiers.inCallingClause(fn, pName),
                            defVal,
                            b.results.widened.getOrDefault(p, 0),
                            b.results.samTargets.get(p),
                            b.results.callChecks.get(p),
                            b.span(p),
                            b.origin(p)));
        }

        TypedExpr body = b.buildBlock(fn.body(), false);
        if (CallableTyper.isExplicitVoidReturn(fn)) {
            body = discardTailForVoid(body);
        } else if (!(body instanceof TypedExpr.Widen)
                && declaredReturn != null
                && declaredReturn != Type.ERROR) {
            int retWiden = b.checker.algebra.wideningRank(body.type(), declaredReturn);
            if (retWiden > 0) {
                body = b.maybeWrapWiden(body, retWiden, fn.body());
            }
        }
        b.insideFunctionDepth--;
        b.callableStack.pop();

        ParsedEffectPrefix prefix = buildParsedPrefix(fn);
        boolean hasThis =
                (ownerTypeDeclId >= 0 && !isStatic)
                        || EffectModifiers.canReferenceThis(b.checker.scopeOf(fn));
        boolean isIfaceDefault =
                b.checker.effectChecker != null && b.checker.effectModifiers.isInterfaceDefault(fn);
        boolean isExported =
                b.checker.effectChecker != null
                        && b.checker.effectModifiers.isExportOrInterfaceMethod(fn);
        String[] declNames = b.pass.analysis.declared(fn);
        boolean[] declFinals = b.pass.analysis.declaredFinals(fn);

        int enclosingCid = 0;
        for (AstNode p = b.checker.parent(fn); p != null; p = b.checker.parent(p)) {
            if (p instanceof AstExpr.Fn
                    || p instanceof AstExpr.Init
                    || (ownerTypeDeclId < 0 && p instanceof AstExpr.ClassDef)) {
                int cidFound = b.callableIds.getOrDefault(p, 0);
                if (cidFound > 0) {
                    enclosingCid = cidFound;
                    break;
                }
            }
        }
        boolean isCompletelyUntyped =
                b.checker.effectChecker != null
                        && b.checker.effectModifiers.isCompletelyUntyped(fn);
        Set<Integer> forwardedParams = EffectModifiers.resolveForwardedParamIndices(fn);
        Map<BindingId, Integer> pseudoForwarded = new LinkedHashMap<>();
        Map<Integer, String> pseudoForwardedNames = new LinkedHashMap<>();
        collectPseudoForwarded(fn, rawParams, params.size(), pseudoForwarded, pseudoForwardedNames);

        TypedCallable callable =
                new TypedCallable(
                        cid,
                        TypedCallable.CallableKind.FUNCTION,
                        b.pass.analysis.functionName(fn),
                        sig,
                        declaredReturn,
                        inFile,
                        params,
                        reqParams,
                        kwStart,
                        restIdx,
                        hasThis,
                        ownerTypeDeclId,
                        enclosingCid,
                        memberName,
                        isStatic,
                        ownerTypeDeclId >= 0 && b.bindings.isInterfaceOwner(ownerTypeDeclId),
                        isIfaceDefault,
                        b.checker.parent(fn) instanceof AstExpr.Overload,
                        isExported,
                        false,
                        isCompletelyUntyped,
                        -1,
                        b.span(fn).line(),
                        b.span(fn),
                        List.of(),
                        prefix,
                        forwardedParams,
                        pseudoForwarded,
                        pseudoForwardedNames,
                        b.bindings.resolveFrameBindings(fn),
                        b.bindings.resolveCapturedBindings(fn),
                        b.resolution != null && b.resolution.isNamespaceScope(fn),
                        Arrays.asList(declNames),
                        declFinals,
                        body,
                        b.span(fn),
                        b.origin(fn));
        b.callablesById.put(cid, callable);
        b.builtCallables.add(callable);
        return callable;
    }

    private void collectPseudoForwarded(
            AstExpr.Fn fn,
            List<AstExpr.Param> ownParams,
            int paramCount,
            Map<BindingId, Integer> pseudoForwarded,
            Map<Integer, String> pseudoForwardedNames) {
        if (fn.effects() == null || fn.effects().callingClause() == null) {
            return;
        }
        for (AstExpr.WordToken id : fn.effects().callingClause().names()) {
            String name = id.text();
            boolean isOwn = false;
            for (AstExpr.Param own : ownParams) {
                if (name.equals(own.name())) {
                    isOwn = true;
                    break;
                }
            }
            if (isOwn) {
                continue;
            }
            AstNode captured = enclosingParameter(fn.effects(), name);
            if (captured instanceof AstExpr.Param param) {
                BindingId pb =
                        b.bindings.registerBinding(
                                param, param.name(), BindingId.BindingKind.PARAM);
                if (pb != null && !pseudoForwarded.containsKey(pb)) {
                    int bit = paramCount + pseudoForwarded.size();
                    pseudoForwarded.put(pb, bit);
                    pseudoForwardedNames.put(bit, param.name());
                }
            }
        }
    }

    private AstNode enclosingParameter(AstExpr.EffectPrefix prefix, String name) {
        AstNode child = prefix;
        AstNode parent = b.checker.parent(prefix);
        while (parent != null) {
            if (parent instanceof AstExpr.Fn enclosing && child != enclosing.effects()) {
                if (child instanceof AstExpr.Param) {
                    return null;
                }
                for (AstExpr.Param param : enclosing.params()) {
                    if (name.equals(param.name())) {
                        return param;
                    }
                }
            }
            if (parent instanceof AstType.Function enclosing && child != enclosing.effects()) {
                if (child == enclosing.params()) {
                    return null;
                }
                if (enclosing.params() != null) {
                    for (AstType.FnTypeParam param : enclosing.params().params()) {
                        if (name.equals(param.name())) {
                            return param;
                        }
                    }
                }
            }
            child = parent;
            parent = b.checker.parent(parent);
        }
        return null;
    }

    private TypedCallable buildConstructorCallable(
            TypeNode node, int ownerTid, TypeNode.Constructor ctor) {
        AstNode key = ctor.isPrimary ? node.ctx : ctor.initBlock;
        int cid = b.callableIds.computeIfAbsent(key, k -> b.nextCallableId++);
        if (ctor.initBlock != null) {
            b.initBlockCallableIds.put(ctor.initBlock, cid);
        }
        TypedCallable existing = b.callablesById.get(cid);
        if (existing != null) {
            return existing;
        }
        b.callableStack.push(cid);

        List<TypedParam> params = new ArrayList<>(ctor.paramDecls.size());
        for (int i = 0; i < ctor.paramDecls.size(); i++) {
            AstNode p = ctor.paramDecls.get(i);
            String pName = ctor.parameters.get(i);
            BindingId pb = b.bindings.registerBinding(p, pName, BindingId.BindingKind.PARAM);
            Type pt = b.declTypeOf(p);
            Type declaredPt = b.declaredAnnotationType(p);
            EffectChecker.ParamMods pm =
                    b.checker.effectChecker != null
                            ? b.checker.effectModifiers.parseParamMods(p, false)
                            : new EffectChecker.ParamMods(false, false, false);
            AstExpr defCtx = ScopeAnalysis.paramDefault(p);
            TypedExpr defVal = defCtx != null ? b.buildExpr(defCtx) : null;
            int memberIdx = i < ctor.parameterMembers.size() ? ctor.parameterMembers.get(i) : -1;
            boolean inCalling =
                    ctor.initBlock != null
                            && EffectModifiers.inCallingClause(ctor.initBlock, pName);
            boolean isPrivate = p instanceof AstExpr.ClassParam cp && cp.isPrivate();
            Capability cap = b.results.declaredCapabilities.get(p);
            if (cap == null) {
                Capability.Position pos =
                        memberIdx >= 0 ? Capability.Position.STORED : Capability.Position.PARAM;
                cap = pm.toCapability(pos);
            }
            params.add(
                    new TypedParam(
                            i,
                            pb,
                            pName,
                            pt,
                            declaredPt,
                            ScopeAnalysis.isVar(p),
                            isPrivate,
                            memberIdx >= 0,
                            memberIdx,
                            i == ctor.restIndex,
                            false,
                            ctor.keywordOnlyStart >= 0 && i >= ctor.keywordOnlyStart,
                            cap,
                            inCalling,
                            defVal,
                            b.results.widened.getOrDefault(p, 0),
                            b.results.samTargets.get(p),
                            b.results.callChecks.get(p),
                            b.span(p),
                            b.origin(p)));
        }

        TypedExpr body = ctor.initBlock != null ? b.buildBlock(ctor.initBlock.body(), false) : null;
        b.callableStack.pop();

        boolean isValue = node.kind == ClassShape.Kind.VALUE_CLASS;
        ParsedEffectPrefix prefix =
                ctor.initBlock != null
                        ? buildInitParsedPrefix(ctor.initBlock, isValue)
                        : ParsedEffectPrefix.EMPTY;
        String[] declNames = key != null ? b.pass.analysis.declared(key) : new String[0];
        boolean[] declFinals = key != null ? b.pass.analysis.declaredFinals(key) : new boolean[0];
        boolean inFile = key != null && b.checker.inFile(key);
        int initLine = ctor.initBlock != null ? ctor.initBlock.line() : b.span(key).line();
        SourceSpan initSpan = ctor.initBlock != null ? b.span(ctor.initBlock) : b.span(key);
        List<BindingId> initDeclared = collectInitDeclaredBindings(ctor.initBlock);

        Set<Integer> forwarded =
                ctor.initBlock != null
                        ? EffectModifiers.resolveForwardedParamIndices(ctor.initBlock)
                        : Set.of();

        TypedCallable callable =
                new TypedCallable(
                        cid,
                        ctor.isPrimary
                                ? TypedCallable.CallableKind.PRIMARY_CTOR
                                : TypedCallable.CallableKind.SECONDARY_CTOR,
                        node.name + ".<init#" + ctor.index + ">",
                        null,
                        null,
                        inFile,
                        params,
                        ctor.requiredParameters,
                        ctor.keywordOnlyStart >= 0 ? ctor.keywordOnlyStart : params.size(),
                        ctor.restIndex,
                        true,
                        ownerTid,
                        0,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        ctor.isPrivate,
                        false,
                        ctor.index,
                        initLine,
                        initSpan,
                        initDeclared,
                        prefix,
                        forwarded,
                        Map.of(),
                        Map.of(),
                        b.bindings.resolveFrameBindings(key),
                        b.bindings.resolveCapturedBindings(key),
                        b.resolution != null && key != null && b.resolution.isNamespaceScope(key),
                        Arrays.asList(declNames),
                        declFinals,
                        body,
                        b.span(key),
                        b.origin(key));
        b.callablesById.put(cid, callable);
        b.builtCallables.add(callable);
        return callable;
    }

    private List<BindingId> collectInitDeclaredBindings(AstExpr.Init initCtx) {
        if (initCtx == null) {
            return List.of();
        }
        Set<BindingId> seen = new LinkedHashSet<>(b.bindings.resolveFrameBindings(initCtx));
        if (initCtx.body() != null) {
            seen.addAll(b.bindings.resolveFrameBindings(initCtx.body()));
        }
        return List.copyOf(seen);
    }

    private ParsedEffectPrefix buildParsedPrefix(AstExpr.Fn fn) {
        if (b.checker.effectChecker == null) {
            return ParsedEffectPrefix.EMPTY;
        }
        EffectChecker.ParsedPrefix p = b.checker.effectModifiers.parseFunctionPrefix(fn, false);
        Set<Integer> fwd = EffectModifiers.resolveForwardedParamIndices(fn);
        return new ParsedEffectPrefix(
                p.effects(),
                p.mutThis(),
                p.borrowThis(),
                p.explicitSharedThis(),
                p.uniqueReturn(),
                p.axiom(),
                p.io(),
                p.explicitVolatile(),
                p.hasAnyModifier(),
                Set.of(),
                fwd);
    }

    private ParsedEffectPrefix buildInitParsedPrefix(AstExpr.Init init, boolean isValue) {
        if (b.checker.effectChecker == null) {
            return ParsedEffectPrefix.EMPTY;
        }
        EffectChecker.ParsedPrefix p =
                b.checker.effectModifiers.parseInitPrefix(init, isValue, false);
        Set<Integer> fwd = EffectModifiers.resolveForwardedParamIndices(init);
        return new ParsedEffectPrefix(
                p.effects(),
                p.mutThis(),
                p.borrowThis(),
                p.explicitSharedThis(),
                p.uniqueReturn(),
                p.axiom(),
                p.io(),
                p.explicitVolatile(),
                p.hasAnyModifier(),
                Set.of(),
                fwd);
    }

    // ---------------------------------------------------------------- shared literal & overload
    // helpers

    TypedOverloadResolution toTypedOverloadResolution(TypeChecker.ResolvedOverloadCall ov) {
        int directCid =
                ov.directTarget() != null ? b.callableIds.getOrDefault(ov.directTarget(), -1) : -1;
        boolean directInFile = ov.directTarget() != null && b.checker.inFile(ov.directTarget());
        List<TypedOverloadResolution.SplitBranch> branches = List.of();
        if (ov.isSplit()) {
            branches = new ArrayList<>(ov.splitBranches().size());
            for (TypeChecker.ResolvedSplitBranch rb : ov.splitBranches()) {
                int bCid =
                        rb.directTarget() != null
                                ? b.callableIds.getOrDefault(rb.directTarget(), -1)
                                : -1;
                boolean bInFile = rb.directTarget() != null && b.checker.inFile(rb.directTarget());
                branches.add(
                        new TypedOverloadResolution.SplitBranch(
                                rb.checks(),
                                rb.altIndex(),
                                rb.altType(),
                                rb.exactSet(),
                                bCid,
                                bInFile,
                                rb.resultType(),
                                rb.spreadAdapts(),
                                rb.restKind()));
            }
        }
        return new TypedOverloadResolution(
                ov.altIndex(),
                ov.altType(),
                ov.exactSet(),
                directCid,
                directInFile,
                ov.resultType(),
                branches);
    }

    Object parseIntLit(AstExpr.IntLit ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        return ctx.valid() ? ctx.parsed() : null;
    }

    Object parseLongLit(AstExpr.LongLit ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        return ctx.valid() ? ctx.parsed() : null;
    }

    Object parseFloat16Lit(AstExpr.Float16Lit ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        return Float16.fromBits(ctx.bits());
    }

    Object parseBFloat16Lit(AstExpr.BFloat16Lit ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        return BFloat16.fromBits(ctx.bits());
    }

    Object parseFloatLit(AstExpr.FloatLit ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        return ctx.parsed();
    }

    Object parseDoubleLit(AstExpr.DoubleLit ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        return ctx.parsed();
    }

    Object parseCharLit(AstExpr.CharLit ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        return ctx.value();
    }

    static TypedExpr.LiteralKind literalKindForValue(Object val) {
        if (val instanceof Byte) {
            return TypedExpr.LiteralKind.BYTE;
        }
        if (val instanceof Short) {
            return TypedExpr.LiteralKind.SHORT;
        }
        if (val instanceof Long) {
            return TypedExpr.LiteralKind.LONG;
        }
        if (val instanceof Float) {
            return TypedExpr.LiteralKind.FLOAT;
        }
        if (val instanceof Double) {
            return TypedExpr.LiteralKind.DOUBLE;
        }
        if (val instanceof Character) {
            return TypedExpr.LiteralKind.CHAR;
        }
        return TypedExpr.LiteralKind.INT;
    }

    /**
     * Rewrites the tail of an explicit {@code : void} function body ({@code BIP077-D5}) so that any
     * non-null trailing expression is evaluated for its effects and discarded, yielding {@code
     * null}, while keeping self tail calls inside {@code if}/{@code match}/{@code block} branches
     * in tail position.
     */
    private TypedExpr discardTailForVoid(TypedExpr expr) {
        if (expr == null || expr.type() == Type.NULL || expr.type() == Type.NOTHING) {
            return expr;
        }
        if (expr instanceof TypedExpr.Block blk) {
            List<TypedExpr> stmts = blk.statements();
            if (stmts.isEmpty()) {
                return blk;
            }
            TypedExpr last = stmts.get(stmts.size() - 1);
            if (last.type() == Type.NULL || last.type() == Type.NOTHING) {
                return new TypedExpr.Block(
                        blk.nodeId(),
                        stmts,
                        blk.isExprBlock(),
                        blk.opensScope(),
                        blk.declaredFrameBindings(),
                        blk.declaredNames(),
                        blk.declaredFinals(),
                        blk.isNamespaceScope(),
                        Type.NULL,
                        blk.span(),
                        blk.astOrigin());
            }
            List<TypedExpr> updated = new ArrayList<>(stmts.size() + 1);
            if (last instanceof TypedExpr.Block
                    || last instanceof TypedExpr.If
                    || last instanceof TypedExpr.Match) {
                for (int i = 0; i < stmts.size() - 1; i++) {
                    updated.add(stmts.get(i));
                }
                updated.add(discardTailForVoid(last));
            } else {
                updated.addAll(stmts);
                updated.add(
                        new TypedExpr.Literal(
                                b.nextNodeId++,
                                TypedExpr.LiteralKind.NULL,
                                null,
                                "null",
                                Type.NULL,
                                last.span(),
                                null));
            }
            return new TypedExpr.Block(
                    blk.nodeId(),
                    updated,
                    blk.isExprBlock(),
                    blk.opensScope(),
                    blk.declaredFrameBindings(),
                    blk.declaredNames(),
                    blk.declaredFinals(),
                    blk.isNamespaceScope(),
                    Type.NULL,
                    blk.span(),
                    blk.astOrigin());
        }
        if (expr instanceof TypedExpr.If iff) {
            TypedExpr thenB = discardTailForVoid(iff.thenBranch());
            TypedExpr elseB =
                    iff.elseBranch() != null ? discardTailForVoid(iff.elseBranch()) : null;
            return new TypedExpr.If(
                    iff.nodeId(),
                    iff.condition(),
                    thenB,
                    elseB,
                    Type.NULL,
                    iff.span(),
                    iff.astOrigin());
        }
        if (expr instanceof TypedExpr.Match m) {
            List<TypedExpr.TypedMatchArm> arms = new ArrayList<>(m.arms().size());
            for (TypedExpr.TypedMatchArm arm : m.arms()) {
                arms.add(
                        new TypedExpr.TypedMatchArm(
                                arm.pattern(),
                                arm.boundVars(),
                                arm.guard(),
                                discardTailForVoid(arm.body()),
                                arm.span(),
                                arm.astOrigin()));
            }
            TypedExpr.TypedMatchElse elseArm =
                    m.elseArm() != null
                            ? new TypedExpr.TypedMatchElse(
                                    m.elseArm().binding(),
                                    discardTailForVoid(m.elseArm().body()),
                                    m.elseArm().span(),
                                    m.elseArm().astOrigin())
                            : null;
            return new TypedExpr.Match(
                    m.nodeId(),
                    m.scrutinee(),
                    arms,
                    elseArm,
                    m.exhaustive(),
                    Type.NULL,
                    m.span(),
                    m.astOrigin());
        }
        TypedExpr nullLit =
                new TypedExpr.Literal(
                        b.nextNodeId++,
                        TypedExpr.LiteralKind.NULL,
                        null,
                        "null",
                        Type.NULL,
                        expr.span(),
                        null);
        return new TypedExpr.Block(
                b.nextNodeId++,
                List.of(expr, nullLit),
                false,
                false,
                List.of(),
                List.of(),
                new boolean[0],
                false,
                Type.NULL,
                expr.span(),
                null);
    }
}
