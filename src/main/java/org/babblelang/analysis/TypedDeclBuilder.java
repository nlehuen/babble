package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.ParsedEffectPrefix;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.ClassShape;
import org.babblelang.parser.BabbleParser;

/**
 * Declaration and callable builder helper for Stage-1 {@link TypedTreeBuilder} ({@code BIP053-I1}).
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
        b.typeDeclStack.push(tid);

        List<TypedFieldDecl> fields = new ArrayList<>();
        List<TypedFieldDecl> staticFields = new ArrayList<>();
        List<TypedCallable> methods = new ArrayList<>();
        List<TypedCallable> staticMethods = new ArrayList<>();
        List<TypedCallable> inits = new ArrayList<>();
        List<TypedExpr> bodyStmts = new ArrayList<>();
        List<TypedExpr> staticStmts = new ArrayList<>();

        buildMembers(node, tid, node.members.values(), false, fields, methods);
        buildMembers(node, tid, node.statics.values(), true, staticFields, staticMethods);

        for (TypeNode.Constructor ctor : node.constructors) {
            inits.add(buildConstructorCallable(node, tid, ctor));
        }
        if (node.objectInit != null) {
            inits.add(buildObjectInitCallable(node, tid, node.objectInit));
        }

        BabbleParser.BlockContext bodyBlock = null;
        BabbleParser.BlockContext staticBlock = null;
        boolean hasPrimaryHeader = false;
        if (node.ctx instanceof BabbleParser.ClassExpressionContext cls) {
            bodyBlock = cls.classBlock;
            staticBlock = cls.staticBlock;
            hasPrimaryHeader =
                    cls.classParameters() != null && !cls.classParameters().classParam().isEmpty();
        } else if (node.ctx instanceof BabbleParser.ObjectExpressionContext obj) {
            bodyBlock = obj.createBlock;
        } else if (node.ctx instanceof BabbleParser.InterfaceExpressionContext iface) {
            bodyBlock = iface.interfaceBlock;
            staticBlock = iface.staticBlock;
        }
        if (bodyBlock != null) {
            for (BabbleParser.ExpressionContext e : bodyBlock.expression()) {
                bodyStmts.add(b.buildExpr(e));
            }
        }
        if (staticBlock != null) {
            for (BabbleParser.ExpressionContext e : staticBlock.expression()) {
                staticStmts.add(b.buildExpr(e));
            }
        }

        List<BindingId> captures = b.resolveCapturedBindings(node.ctx);
        b.typeDeclStack.pop();

        boolean inFile = node.ctx != null && b.checker.inFile(node.ctx);
        TypedTypeDecl decl =
                new TypedTypeDecl(
                        tid,
                        node.id,
                        node.kind,
                        node.name,
                        node,
                        inFile,
                        node.typeParameters,
                        node.parents,
                        fields,
                        staticFields,
                        inits,
                        methods,
                        staticMethods,
                        bodyStmts,
                        staticStmts,
                        captures,
                        hasPrimaryHeader,
                        node.uninitializedFields,
                        TypedTreeBuilder.spanOf(node.ctx),
                        b.origin(node.ctx));
        b.builtTypes.add(decl);
        return tid;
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
                            ? b.checker.effectChecker.modifiers.parseParamMods(p, false)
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
        b.callableStack.pop();

        ParsedEffectPrefix prefix = buildParsedPrefix(fn);
        boolean hasThis =
                (ownerTypeDeclId >= 0 && !isStatic)
                        || EffectModifiers.canReferenceThis(b.checker.scopeOf(fn));
        boolean isIfaceDefault =
                b.checker.effectChecker != null
                        && b.checker.effectChecker.modifiers.isInterfaceDefault(fn);
        boolean isExported =
                b.checker.effectChecker != null
                        && b.checker.effectChecker.modifiers.isExportOrInterfaceMethod(fn);
        String[] declNames = b.pass.analysis.declared(fn);
        boolean[] declFinals = b.pass.analysis.declaredFinals(fn);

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
                        memberName,
                        isStatic,
                        ownerTypeDeclId >= 0 && b.isInterfaceOwner(ownerTypeDeclId),
                        isIfaceDefault,
                        fn.getParent() instanceof BabbleParser.OverloadExpressionContext,
                        isExported,
                        false,
                        -1,
                        prefix,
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
                            ? b.checker.effectChecker.modifiers.parseParamMods(p, false)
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
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        ctor.isPrivate,
                        ctor.index,
                        prefix,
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
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        0,
                        buildInitParsedPrefix(initCtx, false),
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

    private ParsedEffectPrefix buildParsedPrefix(BabbleParser.FunctionLiteralContext fn) {
        if (b.checker.effectChecker == null) {
            return ParsedEffectPrefix.EMPTY;
        }
        EffectChecker.ParsedPrefix p =
                b.checker.effectChecker.modifiers.parseFunctionPrefix(fn, false);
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
                b.checker.effectChecker.modifiers.parseInitPrefix(init, isValue, false);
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
}
