package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.ParsedEffectPrefix;
import org.babblelang.analysis.typed.SourceSpan;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedOverloadResolution;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.typed.TypedTypeRef;
import org.babblelang.common.ClassShape;
import org.babblelang.parser.BabbleParser;
import org.babblelang.parser.StringLiterals;

/**
 * Declaration, callable, and helper builder for Stage-1 {@link TypedTreeBuilder} ({@code
 * BIP053-I1}).
 */
final class TypedDeclBuilder {
    private final TypedTreeBuilder b;

    TypedDeclBuilder(TypedTreeBuilder b) {
        this.b = b;
    }

    int ensureTypeDeclBuilt(TypeNode node) {
        int tid = b.typeNodeIds.computeIfAbsent(node, k -> b.nextTypeDeclId++);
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

        List<BindingId> declaredFrame = b.resolveFrameBindings(node.ctx);
        List<BindingId> captures = b.resolveCapturedBindings(node.ctx);
        b.typeDeclStack.pop();

        List<TypedTypeRef> parentTypeRefs = buildTypeList(typeList);
        boolean hasStaticBlock = staticBlock != null;
        boolean staticNs =
                staticBlock != null
                        && b.resolution != null
                        && b.resolution.isNamespaceScope(staticBlock);
        List<BindingId> staticDeclared =
                staticBlock != null ? b.resolveFrameBindings(staticBlock) : List.of();
        boolean inFile = node.ctx != null && b.checker.inFile(node.ctx);
        boolean isStaticTopLevel = isStaticTopLevelTypeExpr(node.ctx);

        TypedTypeDecl decl =
                new TypedTypeDecl(
                        tid,
                        node.id,
                        node.kind,
                        node.name,
                        node,
                        inFile,
                        isStaticTopLevel,
                        node.typeParameters,
                        node.parents,
                        parentTypeRefs,
                        fields,
                        staticFields,
                        inits,
                        methods,
                        staticMethods,
                        bodyStmts,
                        staticStmts,
                        hasStaticBlock,
                        staticBlock != null
                                ? TypedTreeBuilder.spanOf(staticBlock)
                                : SourceSpan.UNKNOWN,
                        staticNs,
                        staticDeclared,
                        declaredFrame,
                        captures,
                        hasPrimaryHeader,
                        node.uninitializedFields,
                        TypedTreeBuilder.spanOf(node.ctx),
                        b.origin(node.ctx));
        b.builtTypes.add(decl);
        return tid;
    }

    boolean isStaticTopLevelTypeExpr(ParserRuleContext typeExpr) {
        ParserRuleContext cur = typeExpr;
        while (cur != null) {
            ParserRuleContext parent = cur.getParent();
            if (parent instanceof BabbleParser.FileContext) {
                return true;
            }
            if (parent instanceof BabbleParser.DefExpressionContext def && def.value == cur) {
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
            out.add(buildTypeRef(t, t));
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
                root = b.resolveResolutionVar(v, occurrence);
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
            int methodCid = -1;
            List<Integer> ovCids = List.of();
            if (m.function != null) {
                TypedCallable mc = buildFunctionCallable(m.function, tid, m.name, isStatic);
                methodCid = mc.id();
                outMethods.add(mc);
            } else if (m.isOverload && m.overloadFunctions != null) {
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
                            ? b.registerBinding(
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
                            Capability.ofType(ft),
                            m.isMutable(),
                            m.isPrivate(),
                            isStatic,
                            !isStatic && node.parameterMembers.contains(m.index),
                            m.isMethod(),
                            m.isOverload,
                            initExpr,
                            methodCid,
                            ovCids,
                            TypedTreeBuilder.spanOf(m.declaration),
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
                        ? b.checker.annotator.annotation(fn.type(), b.checker.scopeOf(fn))
                        : null;
        boolean inFile = b.checker.inFile(fn);
        List<BabbleParser.FnParamContext> rawParams = fn.fnParameters().fnParam();
        int kwStart = b.pass.analysis.calls().keywordOnlyStart(fn);
        int restIdx = b.pass.analysis.calls().restIndex(fn);
        int reqParams =
                b.pass.analysis.calls().parameters(fn) != null
                        ? b.pass.analysis.calls().requiredParameters(fn)
                        : rawParams.size();

        List<TypedParam> params = new ArrayList<>(rawParams.size());
        for (int i = 0; i < rawParams.size(); i++) {
            BabbleParser.FnParamContext p = rawParams.get(i);
            String pName = ScopeAnalysis.paramId(p).getText();
            BindingId pb = b.registerBinding(p, pName, BindingId.BindingKind.PARAM);
            Type pt = b.declTypeOf(p);
            Type declaredPt = b.declaredAnnotationType(p);
            EffectChecker.ParamMods pm =
                    b.checker.effectChecker != null
                            ? b.checker.effectModifiers.parseParamMods(p, false)
                            : new EffectChecker.ParamMods(false, false, false);
            TypedExpr defVal = p.defaultValue != null ? b.buildExpr(p.defaultValue) : null;
            params.add(
                    new TypedParam(
                            i,
                            pb,
                            pName,
                            pt,
                            declaredPt,
                            Capability.ofParamModifiers(pm.mut(), pm.shared(), pm.unique()),
                            ScopeAnalysis.isVar(p),
                            false,
                            false,
                            -1,
                            p.rest != null,
                            p.rest != null && p.rest.getText().equals("?..."),
                            i >= kwStart,
                            pm.mut(),
                            pm.shared(),
                            pm.unique(),
                            EffectModifiers.inCallingClause(fn, pName),
                            defVal,
                            b.results.widened.getOrDefault(p, 0),
                            b.results.samTargets.get(p),
                            b.results.callChecks.get(p),
                            TypedTreeBuilder.spanOf(p),
                            b.origin(p)));
        }

        TypedExpr body = b.buildBlock(fn.functionBlock, null);
        int bodyWiden = b.results.widened.getOrDefault(fn.functionBlock, 0);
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
            for (org.antlr.v4.runtime.tree.TerminalNode id :
                    fn.effectPrefix().callingClause().ID()) {
                ParserRuleContext captured =
                        TypeAnnotations.enclosingParameter(fn.effectPrefix(), id.getText());
                if (captured instanceof BabbleParser.FnParamContext param
                        && EffectModifiers.capturesCallback(fn, param)) {
                    BindingId pb =
                            b.registerBinding(
                                    param, param.ID().getText(), BindingId.BindingKind.PARAM);
                    if (pb != null && !pseudoForwarded.containsKey(pb)) {
                        int bit = pCount + pseudoForwarded.size();
                        pseudoForwarded.put(pb, bit);
                        pseudoForwardedNames.put(bit, param.ID().getText());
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
                        ownerTypeDeclId >= 0 && b.isInterfaceOwner(ownerTypeDeclId),
                        isIfaceDefault,
                        fn.getParent() instanceof BabbleParser.OverloadExpressionContext,
                        isExported,
                        false,
                        isCompletelyUntyped,
                        -1,
                        TypedTreeBuilder.spanOf(fn).line(),
                        TypedTreeBuilder.spanOf(fn),
                        List.of(),
                        prefix,
                        forwardedParams,
                        pseudoForwarded,
                        pseudoForwardedNames,
                        b.resolveFrameBindings(fn),
                        b.resolveCapturedBindings(fn),
                        b.resolution != null && b.resolution.isNamespaceScope(fn),
                        Arrays.asList(declNames),
                        declFinals,
                        body,
                        bodyWiden,
                        TypedTreeBuilder.spanOf(fn),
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
            BindingId pb = b.registerBinding(p, pName, BindingId.BindingKind.PARAM);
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
            params.add(
                    new TypedParam(
                            i,
                            pb,
                            pName,
                            pt,
                            declaredPt,
                            Capability.ofParamModifiers(pm.mut(), pm.shared(), pm.unique()),
                            ScopeAnalysis.isVar(p),
                            isPrivate,
                            memberIdx >= 0,
                            memberIdx,
                            i == ctor.restIndex,
                            false,
                            ctor.keywordOnlyStart >= 0 && i >= ctor.keywordOnlyStart,
                            pm.mut(),
                            pm.shared(),
                            pm.unique(),
                            inCalling,
                            defVal,
                            b.results.widened.getOrDefault(p, 0),
                            b.results.samTargets.get(p),
                            b.results.callChecks.get(p),
                            TypedTreeBuilder.spanOf(p),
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
                ctor.initBlock != null
                        ? ctor.initBlock.getStart().getLine()
                        : TypedTreeBuilder.spanOf(key).line();
        SourceSpan initSpan =
                ctor.initBlock != null
                        ? TypedTreeBuilder.spanOf(ctor.initBlock)
                        : TypedTreeBuilder.spanOf(key);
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
                        b.resolveFrameBindings(key),
                        b.resolveCapturedBindings(key),
                        b.resolution != null && key != null && b.resolution.isNamespaceScope(key),
                        Arrays.asList(declNames),
                        declFinals,
                        body,
                        0,
                        TypedTreeBuilder.spanOf(key),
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
                        TypedTreeBuilder.spanOf(initCtx),
                        collectInitDeclaredBindings(initCtx),
                        buildInitParsedPrefix(initCtx, false),
                        Set.of(),
                        java.util.Map.of(),
                        java.util.Map.of(),
                        b.resolveFrameBindings(initCtx),
                        b.resolveCapturedBindings(initCtx),
                        false,
                        List.of(),
                        new boolean[0],
                        body,
                        0,
                        TypedTreeBuilder.spanOf(initCtx),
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
        Set<BindingId> seen = new LinkedHashSet<>(b.resolveFrameBindings(initCtx));
        if (initCtx.initBlock != null) {
            seen.addAll(b.resolveFrameBindings(initCtx.initBlock));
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
            return Integer.parseInt(ctx.getText());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    Object parseLongLit(BabbleParser.LongLiteralContext ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        String s = ctx.getText();
        try {
            return Long.parseLong(s.substring(0, s.length() - 1));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    Object parseFloatLit(BabbleParser.FloatLiteralContext ctx) {
        Object v = b.results.resolvedLiterals.get(ctx);
        if (v != null) {
            return v;
        }
        String s = ctx.getText();
        try {
            return Float.parseFloat(s.substring(0, s.length() - 1));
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
            return Double.parseDouble(ctx.getText());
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

    // ---------------------------------------------------------------- pattern building

    TypedPattern buildPattern(BabbleParser.PatternContext ctx) {
        List<BabbleParser.AtomicPatternContext> atoms = ctx.atomicPattern();
        if (atoms.size() == 1) {
            return buildAtomicPattern(atoms.get(0));
        }
        List<TypedPattern> alts = new ArrayList<>(atoms.size());
        for (BabbleParser.AtomicPatternContext a : atoms) {
            alts.add(buildAtomicPattern(a));
        }
        return new TypedPattern.Or(
                b.nextPatternId++, alts, TypedTreeBuilder.spanOf(ctx), b.origin(ctx));
    }

    private TypedPattern buildAtomicPattern(BabbleParser.AtomicPatternContext ctx) {
        return switch (ctx) {
            case BabbleParser.BindingPatternContext bp -> {
                String name = bp.name.getText();
                BindingId binding =
                        "_".equals(name)
                                ? null
                                : b.registerBinding(bp, name, BindingId.BindingKind.PATTERN_VAR);
                TypedPattern nested = buildDestructureIfPresent(bp, bp.patternArgs(), binding);
                if (nested != null) {
                    yield nested;
                }
                Type explicitTarget = b.checker.matchTyper.patternTargetTypes().get(bp);
                Type target = explicitTarget != null ? explicitTarget : b.declTypeOf(bp);
                yield new TypedPattern.Bind(
                        b.nextPatternId++,
                        binding,
                        name,
                        target,
                        explicitTarget != null && explicitTarget != Type.ERROR,
                        b.checker.matchTyper.patternBuiltins().get(bp),
                        Capability.ofType(target),
                        false,
                        null,
                        TypedTreeBuilder.spanOf(bp),
                        b.origin(bp));
            }
            case BabbleParser.TypeOrDestructurePatternContext tp -> {
                TypedPattern destruct = buildDestructureIfPresent(tp, tp.patternArgs(), null);
                if (destruct != null) {
                    yield destruct;
                }
                Type target = b.checker.matchTyper.patternTargetTypes().get(tp);
                yield new TypedPattern.TypeTest(
                        b.nextPatternId++,
                        target,
                        b.checker.matchTyper.patternBuiltins().get(tp),
                        Capability.ofType(target),
                        false,
                        null,
                        TypedTreeBuilder.spanOf(tp),
                        b.origin(tp));
            }
            case BabbleParser.RelationalPatternContext rp ->
                    new TypedPattern.Relational(
                            b.nextPatternId++,
                            rp.op.getText(),
                            b.buildExpr(rp.rhs),
                            null,
                            b.checker.matchTyper.relationalKinds().get(rp),
                            TypedTreeBuilder.spanOf(rp),
                            b.origin(rp));
            case BabbleParser.MembershipPatternContext mp ->
                    new TypedPattern.InCollection(
                            b.nextPatternId++,
                            b.buildExpr(mp.container),
                            b.checker.matchTyper.membershipTargets().get(mp),
                            TypedTreeBuilder.spanOf(mp),
                            b.origin(mp));
            case BabbleParser.ValuePatternContext vp -> {
                LoweringMetadata.RangePatternSource rps =
                        b.checker.matchTyper.rangePatterns().get(vp);
                if (rps != null) {
                    yield new TypedPattern.Range(
                            b.nextPatternId++,
                            b.buildExpr(rps.lo()),
                            b.buildExpr(rps.hi()),
                            rps.step() != null ? b.buildExpr(rps.step()) : null,
                            rps.inclusive(),
                            rps.elemKind(),
                            rps.stringElement(),
                            TypedTreeBuilder.spanOf(vp),
                            b.origin(vp));
                }
                yield new TypedPattern.Value(
                        b.nextPatternId++,
                        b.buildExpr(vp.expr),
                        b.checker.matchTyper.patternConsts().get(vp),
                        TypedTreeBuilder.spanOf(vp),
                        b.origin(vp));
            }
            default ->
                    new TypedPattern.Bind(
                            b.nextPatternId++,
                            null,
                            "_",
                            Type.ANY,
                            false,
                            null,
                            Capability.DEFAULT,
                            false,
                            null,
                            TypedTreeBuilder.spanOf(ctx),
                            b.origin(ctx));
        };
    }

    private TypedPattern buildDestructureIfPresent(
            ParserRuleContext owner,
            BabbleParser.PatternArgsContext argsCtx,
            BindingId wholeBinding) {
        if (argsCtx == null) {
            return null;
        }
        String builtin = b.checker.matchTyper.patternBuiltins().get(owner);
        MatchTyper.RecordDestructureInfo rec = b.checker.matchTyper.recordDestructures().get(owner);
        if (rec != null) {
            List<BabbleParser.PatternArgContext> argList = argsCtx.patternArg();
            List<TypedPattern.FieldSubPattern> fields = new ArrayList<>(argList.size());
            for (int i = 0; i < argList.size(); i++) {
                String fname = i < rec.fieldNames().size() ? rec.fieldNames().get(i) : "";
                int fidx =
                        rec.babbleMemberIndices() != null && i < rec.babbleMemberIndices().length
                                ? rec.babbleMemberIndices()[i]
                                : i;
                Type ftype = i < rec.fieldTypes().size() ? rec.fieldTypes().get(i) : Type.ANY;
                fields.add(
                        new TypedPattern.FieldSubPattern(
                                fname, fidx, ftype, buildPattern(argList.get(i).pattern())));
            }
            return new TypedPattern.RecordDestructure(
                    b.nextPatternId++,
                    rec.babbleNode(),
                    rec.isJavaRecord(),
                    rec.javaRecordClass(),
                    rec.javaAccessors(),
                    rec.targetType(),
                    builtin,
                    Capability.ofType(rec.targetType()),
                    false,
                    wholeBinding,
                    fields,
                    TypedTreeBuilder.spanOf(owner),
                    b.origin(owner));
        }
        MatchTyper.SequenceDestructureInfo seq =
                b.checker.matchTyper.sequenceDestructures().get(owner);
        if (seq != null) {
            List<TypedPattern> prefix = new ArrayList<>(argsCtx.patternArg().size());
            for (BabbleParser.PatternArgContext arg : argsCtx.patternArg()) {
                prefix.add(buildPattern(arg.pattern()));
            }
            BindingId restBinding =
                    argsCtx.restPattern() != null && argsCtx.restPattern().name != null
                            ? b.registerBinding(
                                    argsCtx.restPattern(),
                                    argsCtx.restPattern().name.getText(),
                                    BindingId.BindingKind.PATTERN_VAR)
                            : null;
            return new TypedPattern.SeqDestructure(
                    b.nextPatternId++,
                    seq.isArray(),
                    seq.arrayClass(),
                    seq.targetType(),
                    builtin,
                    seq.elemType(),
                    Capability.ofType(seq.targetType()),
                    false,
                    wholeBinding,
                    prefix,
                    seq.hasRest(),
                    restBinding,
                    TypedTreeBuilder.spanOf(owner),
                    b.origin(owner));
        }
        return null;
    }
}
