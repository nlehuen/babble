package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.parser.BabbleParser;

/**
 * Binding registration, capture resolution, and operator-dispatch emitter for {@link TypingPass} /
 * {@link TypedTreeEmitter} ({@code BIP053-I1}).
 */
final class TypedBindingEmitter {
    private final TypedTreeEmitter b;

    TypedBindingEmitter(TypedTreeEmitter b) {
        this.b = b;
    }

    // ---------------------------------------------------------------- bindings & helpers

    BindingId registerBinding(ParserRuleContext declCtx, String name, BindingId.BindingKind kind) {
        if (declCtx == null) {
            return null;
        }
        BindingId existing = b.declBindings.get(declCtx);
        if (existing != null) {
            return existing;
        }
        Resolution.Variable v = b.resolution != null ? b.resolution.variable(declCtx) : null;
        Object key = v != null ? v : declCtx;
        BindingId id = b.bindingIds.get(key);
        if (id == null) {
            id = new BindingId(b.nextBindingId++, name, kind);
            b.bindingIds.put(key, id);
        }
        b.declBindings.put(declCtx, id);
        if (!b.bindingInfos.containsKey(id)) {
            Type dt = b.declTypeOf(declCtx);
            Type declared = b.declaredAnnotationType(declCtx);
            boolean isExport =
                    declCtx instanceof BabbleParser.DefExpressionContext def
                            && b.checker.callableTyper.isExported(def);
            boolean isPrivate =
                    (declCtx instanceof BabbleParser.DefExpressionContext def
                                    && def.PRIVATE() != null)
                            || (declCtx instanceof BabbleParser.ClassParamContext cp
                                    && cp.PRIVATE() != null);
            int ownerTid =
                    v != null && v.method() != null
                            ? b.typeDeclIds.getOrDefault(v.method(), -1)
                            : -1;
            int ownerCid =
                    ownerTid > 0
                            ? 0
                            : (v != null && v.method() != null
                                    ? b.callableIds.getOrDefault(v.method(), 0)
                                    : b.currentCallableId());
            ScopeNode defScope = b.pass.definitionScopes.get(declCtx);
            int enclosingFnCid = 0;
            for (ScopeNode s = defScope; s != null; s = s.parent) {
                if (s.kind == ScopeNode.Kind.FUNCTION
                        && s.owner instanceof BabbleParser.FunctionLiteralContext fn) {
                    enclosingFnCid = b.callableIds.getOrDefault(fn, 0);
                    break;
                }
                if (s.kind == ScopeNode.Kind.CLASS_BODY
                        || s.kind == ScopeNode.Kind.STATIC_BODY
                        || s.kind == ScopeNode.Kind.INTERFACE_BODY) {
                    break;
                }
            }
            boolean isMemberOrStatic =
                    declCtx instanceof BabbleParser.DefExpressionContext def
                            && (b.pass.analysis.lowering().defTarget(def).kind()
                                            == LoweringTargets.DefKind.MEMBER
                                    || b.pass.analysis.lowering().defTarget(def).kind()
                                            == LoweringTargets.DefKind.STATIC);
            boolean isFileScope = defScope != null && defScope.kind == ScopeNode.Kind.FILE;
            boolean isStaticBody = defScope != null && defScope.kind == ScopeNode.Kind.STATIC_BODY;
            boolean isClassOrIfaceBody =
                    defScope != null
                            && (defScope.kind == ScopeNode.Kind.CLASS_BODY
                                    || defScope.kind == ScopeNode.Kind.INTERFACE_BODY);
            b.bindingInfos.put(
                    id,
                    new BindingInfo(
                            id,
                            dt,
                            declared,
                            PrimitiveKind.of(dt),
                            ScopeAnalysis.isVar(declCtx),
                            b.checker.isReassigned(declCtx),
                            isExport,
                            isPrivate,
                            b.checker.inFile(declCtx),
                            false,
                            ownerCid,
                            ownerTid,
                            enclosingFnCid,
                            isMemberOrStatic,
                            isFileScope,
                            isStaticBody,
                            isClassOrIfaceBody,
                            v != null,
                            v != null ? v.kind() : VariableKind.DEFINITION,
                            v != null && v.isCell(),
                            v != null && v.isCapturedByValue(),
                            v != null && v.isUsed(),
                            TypedTreeEmitter.spanOf(declCtx),
                            b.origin(declCtx)));
        }
        return id;
    }

    BindingId resolveRefBinding(ParserRuleContext occurrence, String name) {
        if (b.resolution != null) {
            Resolution.Variable v = b.resolution.variable(occurrence);
            if (v != null) {
                return resolveResolutionVar(v, occurrence);
            }
        }
        ScopeNode scope = b.checker.occurrenceScopeOf(occurrence);
        Object resolved = scope != null ? TypeChecker.resolveName(occurrence, name, scope) : null;
        if (resolved instanceof ParserRuleContext declCtx) {
            return registerBinding(
                    declCtx,
                    name,
                    (declCtx instanceof BabbleParser.FnParamContext
                                    || declCtx instanceof BabbleParser.ClassParamContext)
                            ? BindingId.BindingKind.PARAM
                            : BindingId.BindingKind.GLOBAL_DEF);
        }
        return null;
    }

    BindingId resolveResolutionVar(Resolution.Variable v, ParserRuleContext occurrence) {
        if (v == null) {
            return null;
        }
        BindingId existing = b.bindingIds.get(v);
        if (existing != null) {
            return existing;
        }
        if (v.declaration() != null) {
            return registerBinding(
                    v.declaration(),
                    v.name(),
                    v.kind() == VariableKind.PARAMETER
                            ? BindingId.BindingKind.PARAM
                            : BindingId.BindingKind.LOCAL_DEF);
        }
        BindingId.BindingKind kind =
                v.kind() == VariableKind.THIS
                        ? BindingId.BindingKind.THIS
                        : v.kind() == VariableKind.RECURSE
                                ? BindingId.BindingKind.RECURSE
                                : BindingId.BindingKind.LOCAL_DEF;
        BindingId synthetic = new BindingId(b.nextBindingId++, v.name(), kind);
        b.bindingIds.put(v, synthetic);
        Type t = b.typeOf(occurrence);
        int ownerTid = v.method() != null ? b.typeDeclIds.getOrDefault(v.method(), -1) : -1;
        int ownerCid =
                ownerTid > 0
                        ? 0
                        : (v.method() != null ? b.callableIds.getOrDefault(v.method(), 0) : 0);
        b.bindingInfos.put(
                synthetic,
                new BindingInfo(
                        synthetic,
                        t,
                        null,
                        PrimitiveKind.of(t),
                        false,
                        false,
                        false,
                        false,
                        true,
                        false,
                        ownerCid,
                        ownerTid,
                        ownerCid,
                        false,
                        false,
                        false,
                        false,
                        true,
                        v.kind(),
                        v.isCell(),
                        v.isCapturedByValue(),
                        v.isUsed(),
                        TypedTreeEmitter.spanOf(occurrence),
                        null));
        return synthetic;
    }

    boolean isFrameBinding(BindingId id) {
        BindingInfo bi = b.bindingInfos.get(id);
        return bi != null && bi.isFrameVar();
    }

    TypedExpr.VarRefKind classifyVarRef(
            BabbleParser.SelectorContext ctx, String name, BindingId binding) {
        if (binding != null) {
            return switch (binding.kind()) {
                case PARAM -> TypedExpr.VarRefKind.PARAM;
                case GLOBAL_DEF, GLOBAL_VAR -> TypedExpr.VarRefKind.GLOBAL;
                default -> TypedExpr.VarRefKind.LOCAL;
            };
        }
        Type t = b.typeOf(ctx);
        if (t instanceof Type.ClassValue) {
            return TypedExpr.VarRefKind.CLASS_REF;
        }
        if (t instanceof Type.JavaClassValue || t instanceof Type.JavaPackage) {
            return TypedExpr.VarRefKind.JAVA_CLASS;
        }
        ScopeNode scope = b.checker.occurrenceScopeOf(ctx);
        if (scope != null
                && AxiomData.isBabbleValueAxiom(b.checker.resolveBabbleAxiomNode(name, scope))) {
            return TypedExpr.VarRefKind.BABBLE_AXIOM;
        }
        return TypedExpr.VarRefKind.IMPLICIT;
    }

    List<BindingId> resolveFrameBindings(ParserRuleContext owner) {
        return b.resolution == null || owner == null
                ? List.of()
                : mapResolutionVars(b.resolution.declared(owner));
    }

    List<BindingId> resolveCapturedBindings(ParserRuleContext owner) {
        return b.resolution == null || owner == null
                ? List.of()
                : mapResolutionVars(b.resolution.captured(owner));
    }

    private List<BindingId> mapResolutionVars(List<Resolution.Variable> vars) {
        if (vars.isEmpty()) {
            return List.of();
        }
        List<BindingId> out = new ArrayList<>(vars.size());
        for (Resolution.Variable v : vars) {
            BindingId id = resolveResolutionVar(v, null);
            if (id != null) {
                out.add(id);
            }
        }
        return out;
    }

    TypedExpr.ResolvedOperator resolveOperatorDispatch(
            ParserRuleContext ctx, String methodName, Type... candidateLhsTypes) {
        if (methodName == null) {
            return null;
        }
        TypeChecker.ResolvedOverloadCall ov = b.results.resolvedOverloadCalls.get(ctx);
        if (ov != null) {
            int cid =
                    ov.directTarget() != null
                            ? b.callableIds.getOrDefault(ov.directTarget(), -1)
                            : -1;
            List<Integer> ids = cid > 0 ? List.of(cid) : List.of();
            return new TypedExpr.ResolvedOperator(
                    methodName, cid, ids, true, ov.altIndex(), null, null);
        }
        Method jm = b.checker.callSolver.resolvedMethod(ctx);
        if (jm != null) {
            return new TypedExpr.ResolvedOperator(jm.getName(), -1, List.of(), false, -1, null, jm);
        }
        java.util.LinkedHashSet<Integer> cids = new java.util.LinkedHashSet<>();
        TypeDescriptor singleOwner = null;
        int ownerCount = 0;
        if (candidateLhsTypes != null) {
            for (Type lhs : candidateLhsTypes) {
                if (lhs == null) {
                    continue;
                }
                for (Type m : Type.membersOf(TypeAlgebra.unwrapFrozen(lhs))) {
                    if (m instanceof Type.Instance inst) {
                        TypeDescriptor.Member mem =
                                MemberTypes.findMember(inst.descriptor(), methodName);
                        if (mem == null) {
                            continue;
                        }
                        if (ownerCount == 0) {
                            singleOwner = inst.descriptor();
                        } else if (singleOwner != inst.descriptor()) {
                            singleOwner = null;
                        }
                        ownerCount++;
                        TypeNode.Member astMem = b.pass.memberNode(mem);
                        if (astMem != null) {
                            if (astMem.function != null) {
                                int cid = b.callableIds.getOrDefault(astMem.function, -1);
                                if (cid > 0) {
                                    cids.add(cid);
                                }
                            }
                            for (BabbleParser.FunctionLiteralContext alt :
                                    astMem.overloadFunctions) {
                                int cid = b.callableIds.getOrDefault(alt, -1);
                                if (cid > 0) {
                                    cids.add(cid);
                                }
                            }
                        }
                        Type mt = b.checker.memberType(inst.descriptor(), mem);
                        if (mt instanceof Type.Function tf) {
                            BabbleParser.FunctionLiteralContext lit =
                                    b.results.functionLiterals.get(tf);
                            if (lit != null) {
                                int cid = b.callableIds.getOrDefault(lit, -1);
                                if (cid > 0) {
                                    cids.add(cid);
                                }
                            }
                        } else if (mt instanceof Type.Overloaded ovt) {
                            for (Type.Function tf : ovt.alternatives()) {
                                BabbleParser.FunctionLiteralContext lit =
                                        b.results.functionLiterals.get(tf);
                                if (lit != null) {
                                    int cid = b.callableIds.getOrDefault(lit, -1);
                                    if (cid > 0) {
                                        cids.add(cid);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (cids.isEmpty() && ownerCount == 0) {
            return null;
        }
        int singleCid = cids.size() == 1 ? cids.iterator().next() : -1;
        return new TypedExpr.ResolvedOperator(
                methodName, singleCid, List.copyOf(cids), false, -1, singleOwner, null);
    }

    boolean isInterfaceOwner(int typeDeclId) {
        for (Map.Entry<TypeDescriptor, Integer> e : b.typeNodeIds.entrySet()) {
            if (e.getValue() == typeDeclId) {
                return e.getKey().isInterface();
            }
        }
        return false;
    }
}
