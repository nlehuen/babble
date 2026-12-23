package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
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
import org.babblelang.common.ClassShape;
import org.babblelang.common.SourceSpan;
import org.babblelang.parser.BabbleParser;
import org.babblelang.parser.StringLiterals;

/**
 * Declaration, callable, and effect-prefix emitter for {@link TypingPass} / {@link
 * TypedTreeEmitter} ({@code BIP053-I1}).
 */
final class TypedDeclEmitter {
    private final TypedTreeEmitter b;

    TypedDeclEmitter(TypedTreeEmitter b) {
        this.b = b;
    }

    int ensureTypeDeclBuilt(TypeNode node) {
        int tid = b.typeNodeIds.computeIfAbsent(node.descriptor, k -> b.nextTypeDeclId++);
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

        buildMembers(node, tid, node.members.values(), false, fields, methods);

        for (TypeNode.Constructor ctor : node.constructors) {
            inits.add(buildConstructorCallable(node, tid, ctor));
        }
        if (node.objectInit != null) {
            inits.add(buildObjectInitCallable(node, tid, node.objectInit));
        }

        BabbleParser.BlockContext bodyBlock = null;
        BabbleParser.BlockContext staticBlock = null;
        BabbleParser.TypeListContext typeList = null;
        boolean hasPrimaryHeader = false;
        List<TypedTypeDecl.TypedEnumConstant> enumConstants = List.of();
        if (node.ctx instanceof BabbleParser.ClassExpressionContext cls) {
            bodyBlock = cls.classBlock;
            staticBlock = cls.staticBlock;
            typeList = cls.typeList();
            hasPrimaryHeader =
                    cls.classParameters() != null && !cls.classParameters().classParam().isEmpty();
        } else if (node.ctx instanceof BabbleParser.ObjectExpressionContext obj) {
            bodyBlock = obj.createBlock;
            typeList = obj.typeList();
        } else if (node.ctx instanceof BabbleParser.InterfaceExpressionContext iface) {
            bodyBlock = iface.interfaceBlock;
            staticBlock = iface.staticBlock;
            typeList = iface.typeList();
        } else if (node.ctx instanceof BabbleParser.EnumExpressionContext en) {
            staticBlock = en.staticBlock;
            typeList = en.typeList();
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
            if (en.enumBlock != null) {
                for (BabbleParser.ExpressionContext e : en.enumBlock.expression()) {
                    if (e instanceof BabbleParser.DefExpressionContext def
                            && b.pass.enumConstantDefs.containsKey(def)) {
                        continue;
                    }
                    bodyStmts.add(b.buildExpr(e));
                }
            }
        }
        if (bodyBlock != null) {
            for (BabbleParser.ExpressionContext e : bodyBlock.expression()) {
                bodyStmts.add(b.buildExpr(e));
            }
        }

        // Static block has no instance `this`; push -1 while building static members/statements.
        b.typeDeclStack.push(-1);
        buildMembers(node, tid, node.statics.values(), true, staticFields, staticMethods);
        if (staticBlock != null) {
            for (BabbleParser.ExpressionContext e : staticBlock.expression()) {
                staticStmts.add(b.buildExpr(e));
            }
        }
        b.typeDeclStack.pop();

        List<BindingId> declaredFrame = b.bindings.resolveFrameBindings(node.ctx);
        List<BindingId> captures = b.bindings.resolveCapturedBindings(node.ctx);
        b.typeDeclStack.pop();

        List<TypedTypeRef> parentTypeRefs = buildTypeList(typeList);
        boolean hasStaticBlock = staticBlock != null;
        boolean staticNs =
                staticBlock != null
                        && b.resolution != null
                        && b.resolution.isNamespaceScope(staticBlock);
        List<BindingId> staticDeclared =
                staticBlock != null ? b.bindings.resolveFrameBindings(staticBlock) : List.of();
        boolean inFile = node.ctx != null && b.checker.inFile(node.ctx);
        boolean isStaticTopLevel = isStaticTopLevelTypeExpr(node.ctx);
        String declName = node.ctx != null ? ScopeAnalysis.definedName(node.ctx) : node.name;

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

    boolean isStaticTopLevelTypeExpr(ParserRuleContext typeExpr) {
        ParserRuleContext cur = typeExpr;
        while (cur != null) {
            ParserRuleContext parent = ScopeAnalysis.parent(cur);
            if (parent instanceof BabbleParser.FileContext) {
                return true;
            }
            if (parent instanceof BabbleParser.DefExpressionContext def
                    && ScopeAnalysis.isDefValue(def, cur)) {
                cur = def;
            } else if (parent instanceof BabbleParser.BlockContext block
                    && block.getParent() instanceof BabbleParser.BlockExpressionContext blockExpr
                    && blockExpr.block() == block
                    && block.expression().size() == 1
                    && !b.pass.analysis.opensScope(block)) {
                cur = blockExpr;
            } else {
                return false;
            }
        }
        return false;
    }

    List<TypedTypeRef> buildTypeList(BabbleParser.TypeListContext typeList) {
        if (typeList == null || typeList.type().isEmpty()) {
            return List.of();
        }
        List<TypedTypeRef> out = new ArrayList<>(typeList.type().size());
        for (BabbleParser.TypeContext t : typeList.type()) {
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

    TypedTypeRef buildTypeRef(BabbleParser.TypeContext type, ParserRuleContext occurrence) {
        if (type == null) {
            return null;
        }
        List<String> path = ScopeAnalysis.simpleTypePath(ScopeAnalysis.simpleType(type));
        BindingId root = null;
        if (b.resolution != null && occurrence != null) {
            Resolution.Variable v = b.resolution.variable(occurrence);
            if (v != null) {
                root = b.bindings.resolveResolutionVar(v, occurrence);
            }
        }
        return new TypedTypeRef(type.getStart().getLine(), type.getText(), path, root);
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
                            || (m.declaration instanceof BabbleParser.DefExpressionContext def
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
                for (BabbleParser.FunctionLiteralContext ovFn : m.overloadFunctions) {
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
                    m.declaration instanceof BabbleParser.DefExpressionContext def
                                    && def.value != null
                            ? b.buildExpr(def.value)
                            : null;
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
            BabbleParser.FunctionLiteralContext fn,
            int ownerTypeDeclId,
            String memberName,
            boolean isStatic) {
        int cid = b.callableIds.computeIfAbsent(fn, k -> b.nextCallableId++);
        TypedCallable existing = b.callablesById.get(cid);
        if (existing != null) {
            return existing;
        }
        b.callableStack.push(cid);
        b.insideFunctionDepth++;

        Type rawType = b.typeOf(fn);
        Type.Function sig = rawType instanceof Type.Function f ? f : null;
        Type declaredReturn =
                fn.type() != null
                        ? b.checker
                                .annotator
                                .qualAnnotation(
                                        fn.type(),
                                        b.checker.scopeOf(fn),
                                        org.babblelang.analysis.model.Capability.Position.RETURN)
                                .type()
                        : null;
        boolean inFile = b.checker.inFile(fn);
        List<BabbleParser.FnParamContext> rawParams = fn.fnParameters().fnParam();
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
            BabbleParser.FnParamContext p = rawParams.get(i);
            String pName = ScopeAnalysis.paramId(p).getText();
            BindingId pb = b.bindings.registerBinding(p, pName, BindingId.BindingKind.PARAM);
            Type pt = b.declTypeOf(p);
            Type declaredPt = b.declaredAnnotationType(p);
            org.babblelang.analysis.model.Capability cap = b.results.declaredCapabilities.get(p);
            if (cap == null) {
                EffectChecker.ParamMods pm =
                        b.checker.effectChecker != null
                                ? b.checker.effectModifiers.parseParamMods(p, false)
                                : new EffectChecker.ParamMods(false, false, false);
                cap = pm.toCapability(org.babblelang.analysis.model.Capability.Position.PARAM);
            }
            TypedExpr defVal = p.defaultValue != null ? b.buildExpr(p.defaultValue) : null;
            params.add(
                    new TypedParam(
                            i,
                            pb,
                            pName,
                            pt,
                            declaredPt,
                            ScopeAnalysis.isVar(p),
                            false,
                            false,
                            -1,
                            p.rest != null && i != packRestIdx,
                            p.rest != null && p.rest.getText().equals("?..."),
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

        TypedExpr body = b.buildBlock(fn.functionBlock, null);
        if (CallableTyper.isExplicitVoidReturn(fn)) {
            body = discardTailForVoid(body);
        } else if (!(body instanceof TypedExpr.Widen)
                && declaredReturn != null
                && declaredReturn != Type.ERROR) {
            int retWiden = b.checker.algebra.wideningRank(body.type(), declaredReturn);
            if (retWiden > 0) {
                body = b.maybeWrapWiden(body, retWiden, fn.functionBlock);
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
        for (ParserRuleContext p = fn.getParent(); p != null; p = p.getParent()) {
            if (p instanceof BabbleParser.FunctionLiteralContext enclosingFn) {
                enclosingCid = b.callableIds.getOrDefault(enclosingFn, 0);
                break;
            }
        }
        boolean isCompletelyUntyped =
                b.checker.effectChecker != null
                        && b.checker.effectModifiers.isCompletelyUntyped(fn);
        Set<Integer> forwardedParams = EffectModifiers.resolveForwardedParamIndices(fn);
        java.util.Map<BindingId, Integer> pseudoForwarded = new java.util.LinkedHashMap<>();
        java.util.Map<Integer, String> pseudoForwardedNames = new java.util.LinkedHashMap<>();
        if (EffectModifiers.capturesCallbacks(fn)) {
            int pCount = params.size();
            for (BabbleParser.IdentContext id : fn.effectPrefix().callingClause().ident()) {
                ParserRuleContext captured =
                        TypeAnnotations.enclosingParameter(fn.effectPrefix(), id.getText());
                if (captured instanceof BabbleParser.FnParamContext param
                        && EffectModifiers.capturesCallback(fn, param)) {
                    BindingId pb =
                            b.bindings.registerBinding(
                                    param, param.ident().getText(), BindingId.BindingKind.PARAM);
                    if (pb != null && !pseudoForwarded.containsKey(pb)) {
                        int bit = pCount + pseudoForwarded.size();
                        pseudoForwarded.put(pb, bit);
                        pseudoForwardedNames.put(bit, param.ident().getText());
                    }
                }
            }
        }

        TypedCallable callable =
                new TypedCallable(
                        cid,
                        TypedCallable.CallableKind.FUNCTION,
                        ScopeAnalysis.functionName(fn),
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
                        ScopeAnalysis.parent(fn) instanceof BabbleParser.OverloadExpressionContext,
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

    private TypedCallable buildConstructorCallable(
            TypeNode node, int ownerTid, TypeNode.Constructor ctor) {
        ParserRuleContext key = ctor.isPrimary ? node.ctx : ctor.initBlock;
        int cid = b.callableIds.computeIfAbsent(key, k -> b.nextCallableId++);
        if (ctor.isPrimary && ctor.initBlock != null) {
            b.initBlockCallableIds.put(ctor.initBlock, cid);
        } else if (ctor.initBlock != null) {
            b.initBlockCallableIds.put(ctor.initBlock, cid);
        }
        TypedCallable existing = b.callablesById.get(cid);
        if (existing != null) {
            return existing;
        }
        b.callableStack.push(cid);

        List<TypedParam> params = new ArrayList<>(ctor.paramDecls.size());
        for (int i = 0; i < ctor.paramDecls.size(); i++) {
            ParserRuleContext p = ctor.paramDecls.get(i);
            String pName = ctor.parameters.get(i);
            BindingId pb = b.bindings.registerBinding(p, pName, BindingId.BindingKind.PARAM);
            Type pt = b.declTypeOf(p);
            Type declaredPt = b.declaredAnnotationType(p);
            EffectChecker.ParamMods pm =
                    b.checker.effectChecker != null
                            ? b.checker.effectModifiers.parseParamMods(p, false)
                            : new EffectChecker.ParamMods(false, false, false);
            BabbleParser.ExpressionContext defCtx = ScopeAnalysis.paramDefault(p);
            TypedExpr defVal = defCtx != null ? b.buildExpr(defCtx) : null;
            int memberIdx = i < ctor.parameterMembers.size() ? ctor.parameterMembers.get(i) : -1;
            boolean inCalling =
                    ctor.initBlock != null
                            && EffectModifiers.inCallingClause(ctor.initBlock, pName);
            boolean isPrivate =
                    p instanceof BabbleParser.ClassParamContext cp && cp.PRIVATE() != null;
            org.babblelang.analysis.model.Capability cap = b.results.declaredCapabilities.get(p);
            if (cap == null) {
                org.babblelang.analysis.model.Capability.Position pos =
                        memberIdx >= 0
                                ? org.babblelang.analysis.model.Capability.Position.STORED
                                : org.babblelang.analysis.model.Capability.Position.PARAM;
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

        TypedExpr body =
                ctor.initBlock != null ? b.buildBlock(ctor.initBlock.initBlock, null) : null;
        b.callableStack.pop();

        boolean isValue = node.kind == ClassShape.Kind.VALUE_CLASS;
        ParsedEffectPrefix prefix =
                ctor.initBlock != null
                        ? buildInitParsedPrefix(ctor.initBlock, isValue)
                        : ParsedEffectPrefix.EMPTY;
        String[] declNames = key != null ? b.pass.analysis.declared(key) : new String[0];
        boolean[] declFinals = key != null ? b.pass.analysis.declaredFinals(key) : new boolean[0];
        boolean inFile = key != null && b.checker.inFile(key);
        int initLine =
                ctor.initBlock != null ? ctor.initBlock.getStart().getLine() : b.span(key).line();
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
                        java.util.Map.of(),
                        java.util.Map.of(),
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

    private TypedCallable buildObjectInitCallable(
            TypeNode node, int ownerTid, BabbleParser.InitExpressionContext initCtx) {
        int cid = b.callableIds.computeIfAbsent(initCtx, k -> b.nextCallableId++);
        b.initBlockCallableIds.put(initCtx, cid);
        TypedCallable existing = b.callablesById.get(cid);
        if (existing != null) {
            return existing;
        }
        b.callableStack.push(cid);
        TypedExpr body = b.buildBlock(initCtx.initBlock, null);
        b.callableStack.pop();

        TypedCallable callable =
                new TypedCallable(
                        cid,
                        TypedCallable.CallableKind.OBJECT_INIT,
                        node.name + ".<init>",
                        null,
                        null,
                        b.checker.inFile(initCtx),
                        List.of(),
                        0,
                        0,
                        -1,
                        true,
                        ownerTid,
                        0,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        0,
                        initCtx.getStart().getLine(),
                        b.span(initCtx),
                        collectInitDeclaredBindings(initCtx),
                        buildInitParsedPrefix(initCtx, false),
                        Set.of(),
                        java.util.Map.of(),
                        java.util.Map.of(),
                        b.bindings.resolveFrameBindings(initCtx),
                        b.bindings.resolveCapturedBindings(initCtx),
                        false,
                        List.of(),
                        new boolean[0],
                        body,
                        b.span(initCtx),
                        b.origin(initCtx));
        b.callablesById.put(cid, callable);
        b.builtCallables.add(callable);
        return callable;
    }

    private List<BindingId> collectInitDeclaredBindings(
            BabbleParser.InitExpressionContext initCtx) {
        if (initCtx == null) {
            return List.of();
        }
        Set<BindingId> seen = new LinkedHashSet<>(b.bindings.resolveFrameBindings(initCtx));
        if (initCtx.initBlock != null) {
            seen.addAll(b.bindings.resolveFrameBindings(initCtx.initBlock));
        }
        return List.copyOf(seen);
    }

    private ParsedEffectPrefix buildParsedPrefix(BabbleParser.FunctionLiteralContext fn) {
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

    private ParsedEffectPrefix buildInitParsedPrefix(
            BabbleParser.InitExpressionContext init, boolean isValue) {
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

    Object parseIntLit(BabbleParser.IntegerContext ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        try {
            return org.babblelang.parser.NumericLiterals.parseInt(ctx.getText(), false);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    Object parseLongLit(BabbleParser.LongLiteralContext ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        try {
            return org.babblelang.parser.NumericLiterals.parseLong(ctx.getText(), false);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    Object parseFloat16Lit(BabbleParser.Float16LiteralContext ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        try {
            return org.babblelang.parser.NumericLiterals.parseFloat16(ctx.getText(), false);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    Object parseBFloat16Lit(BabbleParser.Bfloat16LiteralContext ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        try {
            return org.babblelang.parser.NumericLiterals.parseBFloat16(ctx.getText(), false);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    Object parseFloatLit(BabbleParser.FloatLiteralContext ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        try {
            return org.babblelang.parser.NumericLiterals.parseFloat(ctx.getText(), false);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    Object parseDoubleLit(BabbleParser.DoubleContext ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        try {
            return org.babblelang.parser.NumericLiterals.parseDouble(ctx.getText(), false);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    Object parseCharLit(BabbleParser.CharLiteralContext ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        try {
            return StringLiterals.decodeChar(ctx.getText());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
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
