package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.common.ClassShape;
import org.babblelang.parser.BabbleParser;

/**
 * Front-end AST-bearing wrapper around an AST-free {@link TypeDescriptor}.
 *
 * <p>Holds parse-tree pointers ({@code ctx}, {@code scope}, {@code parentTypes}, {@code
 * objectInit}, member/constructor AST contexts) needed only during front-end resolution, type
 * checking, and {@code TypedTree} emission. All AST-free passes operate directly on {@link
 * #descriptor()}.
 */
final class TypeNode {
    static final class Member {
        final TypeDescriptor.Member descriptor;
        final String name;
        final int index;
        ParserRuleContext declaration;

        /** The function literal of a method or default, or null. */
        BabbleParser.FunctionLiteralContext function;

        /**
         * Direct function literal operands when this member is an {@code overload (...)} method or
         * default.
         */
        List<BabbleParser.FunctionLiteralContext> overloadFunctions;

        Member(
                String name,
                int flags,
                int index,
                ParserRuleContext declaration,
                BabbleParser.FunctionLiteralContext function,
                boolean isOverload,
                List<BabbleParser.FunctionLiteralContext> overloadFunctions) {
            boolean hasFunction = function != null || isOverload;
            this.descriptor =
                    new TypeDescriptor.Member(name, flags, index, hasFunction, isOverload);
            this.name = name;
            this.index = index;
            this.declaration = declaration;
            this.function = function;
            this.overloadFunctions =
                    overloadFunctions != null ? List.copyOf(overloadFunctions) : List.of();
        }

        void demoteSamField() {
            this.descriptor.demoteSamField();
            this.function = null;
            this.overloadFunctions = List.of();
        }

        boolean hasFunction() {
            return descriptor.hasFunction;
        }

        boolean isOverload() {
            return descriptor.isOverload;
        }

        boolean isMethod() {
            return descriptor.isMethod();
        }

        boolean isPrivate() {
            return descriptor.isPrivate();
        }

        boolean isMutable() {
            return descriptor.isMutable();
        }

        void detachAst() {
            this.declaration = null;
            this.function = null;
            this.overloadFunctions = List.of();
        }
    }

    /**
     * One constructor of a class or record ({@code BIP040}): front-end AST wrapper around {@link
     * TypeDescriptor.Constructor}.
     */
    static final class Constructor {
        final TypeDescriptor.Constructor descriptor;
        final int index;
        final boolean isPrimary;
        final boolean isPrivate;
        final List<String> parameters;
        final List<Integer> parameterMembers;
        final int requiredParameters;
        final int keywordOnlyStart;
        final int restIndex;
        final String[] paramTypes;
        ParserRuleContext ctx;
        BabbleParser.InitExpressionContext initBlock;
        List<? extends ParserRuleContext> paramDecls;
        BabbleParser.CallContext delegateCall;

        Constructor(
                int index,
                boolean isPrimary,
                boolean isPrivate,
                List<String> parameters,
                List<Integer> parameterMembers,
                int requiredParameters,
                int keywordOnlyStart,
                int restIndex,
                ParserRuleContext ctx,
                BabbleParser.InitExpressionContext initBlock,
                List<? extends ParserRuleContext> paramDecls) {
            this.descriptor =
                    new TypeDescriptor.Constructor(
                            index,
                            isPrimary,
                            isPrivate,
                            parameters,
                            parameterMembers,
                            requiredParameters,
                            keywordOnlyStart,
                            restIndex);
            this.index = index;
            this.isPrimary = isPrimary;
            this.isPrivate = isPrivate;
            this.parameters = this.descriptor.parameters;
            this.parameterMembers = this.descriptor.parameterMembers;
            this.requiredParameters = requiredParameters;
            this.keywordOnlyStart = keywordOnlyStart;
            this.restIndex = restIndex;
            this.paramTypes = this.descriptor.paramTypes;
            this.ctx = ctx;
            this.initBlock = initBlock;
            this.paramDecls = paramDecls != null ? List.copyOf(paramDecls) : List.of();
        }

        void detachAst() {
            this.ctx = null;
            this.initBlock = null;
            this.paramDecls = List.of();
            this.delegateCall = null;
        }
    }

    /**
     * Front-end AST holder for one canonical constant of a Babble {@code enum} ({@code BIP056}).
     */
    static final class EnumConstAst {
        final String name;
        final int ordinal;
        BabbleParser.DefExpressionContext declaration;
        BabbleParser.ExpressionContext initExpr;

        EnumConstAst(
                String name,
                int ordinal,
                BabbleParser.DefExpressionContext declaration,
                BabbleParser.ExpressionContext initExpr) {
            this.name = name;
            this.ordinal = ordinal;
            this.declaration = declaration;
            this.initExpr = initExpr;
        }

        void detachAst() {
            this.declaration = null;
            this.initExpr = null;
        }
    }

    static String nextId() {
        return TypeDescriptor.nextId();
    }

    final TypeDescriptor descriptor;
    ParserRuleContext ctx;
    final String id;
    final ClassShape.Kind kind;
    final String name;
    ScopeNode scope;
    List<BabbleParser.TypeContext> parentTypes;
    final List<String> typeParameters;

    final Map<String, Member> members = new LinkedHashMap<>();
    final Map<String, Member> statics = new LinkedHashMap<>();
    final List<String> parameters;
    final List<Integer> parameterMembers;
    final List<Constructor> constructors = new ArrayList<>();
    BabbleParser.InitExpressionContext objectInit;
    final Set<String> uninitializedFields;

    /** Resolved parents: {@link TypeNode} interfaces or Java interface {@link Class}es. */
    final List<Object> parents = new ArrayList<>();

    /** For interfaces: the defaults it provides, its own and inherited ones. */
    Map<String, TypeChecks.Provider> defaults;

    final Map<String, String> memberTypes;
    final Map<String, String> staticTypes;
    final Map<Integer, TypeDescriptor.FastCtor> fastCtors;
    final Map<String, PrimitiveKind> memberKinds;
    final Set<String> definiteFields;
    final Map<String, LoweringTargets.FunctionSignature> methodSignatures;
    final Map<String, LoweringTargets.FunctionSignature> overloadMethodSignatures;
    boolean resolving;

    /** Front-end AST pointers for {@code ClassShape.Kind.ENUM} ({@code BIP056}). */
    BabbleParser.TypeContext enumValueTypeCtx;

    final List<EnumConstAst> enumConstAsts = new ArrayList<>();
    final Map<String, BabbleParser.DefExpressionContext> enumAliasDefs = new LinkedHashMap<>();

    TypeNode(
            ParserRuleContext ctx,
            String id,
            ClassShape.Kind kind,
            String name,
            ScopeNode scope,
            List<BabbleParser.TypeContext> parentTypes) {
        this.ctx = ctx;
        this.scope = scope;
        this.parentTypes = parentTypes;
        boolean staticTopLevel = ctx == null || StaticRefs.isStaticTopLevelTypeExpr(ctx);
        List<String> tps;
        if (ScopeAnalysis.parent(ctx) instanceof BabbleParser.DefExpressionContext def
                && ScopeAnalysis.isDefValue(def, ctx)
                && def.typeParameters() != null) {
            tps =
                    ScopeAnalysis.typeParamIds(def.typeParameters()).stream()
                            .map(Object::toString)
                            .toList();
        } else {
            tps = List.of();
        }
        boolean fileScope = scope == null || scope.kind == ScopeNode.Kind.FILE;
        this.descriptor = new TypeDescriptor(id, kind, name, tps, staticTopLevel, fileScope);
        this.id = descriptor.id;
        this.kind = descriptor.kind;
        this.name = descriptor.name;
        this.typeParameters = descriptor.typeParameters;
        this.parameters = descriptor.parameters;
        this.parameterMembers = descriptor.parameterMembers;
        this.uninitializedFields = descriptor.uninitializedFields;
        this.memberTypes = descriptor.memberTypes;
        this.staticTypes = descriptor.staticTypes;
        this.fastCtors = descriptor.fastCtors;
        this.memberKinds = descriptor.memberKinds;
        this.definiteFields = descriptor.definiteFields;
        this.methodSignatures = descriptor.methodSignatures;
        this.overloadMethodSignatures = descriptor.overloadMethodSignatures;
    }

    void addMember(Member member) {
        members.put(member.name, member);
        descriptor.members.put(member.name, member.descriptor);
    }

    void addStatic(Member member) {
        statics.put(member.name, member);
        descriptor.statics.put(member.name, member.descriptor);
    }

    void addConstructor(Constructor ctor) {
        constructors.add(ctor);
        descriptor.constructors.add(ctor.descriptor);
    }

    void addParent(Object parent) {
        parents.add(parent);
        descriptor.parents.add(parent instanceof TypeNode pn ? pn.descriptor : parent);
    }

    void setDefaults(Map<String, TypeChecks.Provider> providers) {
        this.defaults = providers;
        Map<String, TypeDescriptor.DefaultProvider> mapped = new LinkedHashMap<>(providers.size());
        for (Map.Entry<String, TypeChecks.Provider> e : providers.entrySet()) {
            TypeChecks.Provider p = e.getValue();
            Object owner = p.owner() instanceof TypeNode pn ? pn.descriptor : p.owner();
            mapped.put(
                    e.getKey(),
                    new TypeDescriptor.DefaultProvider(
                            owner,
                            p.name(),
                            p.hasFunction(),
                            p.minParams(),
                            p.maxParams(),
                            p.line(),
                            p.isOverload()));
        }
        descriptor.defaults = mapped;
    }

    int requiredParameters() {
        return descriptor.requiredParameters;
    }

    void setRequiredParameters(int count) {
        descriptor.requiredParameters = count;
    }

    int keywordOnlyStart() {
        return descriptor.keywordOnlyStart;
    }

    void setKeywordOnlyStart(int index) {
        descriptor.keywordOnlyStart = index;
    }

    public boolean isInterface() {
        return descriptor.isInterface();
    }

    public boolean isEnum() {
        return descriptor.isEnum();
    }

    int line() {
        return ctx != null ? ctx.getStart().getLine() : 0;
    }

    boolean hasAnyInit() {
        if (objectInit != null) {
            return true;
        }
        for (Constructor c : constructors) {
            if (c.initBlock != null || !c.isPrimary) {
                return true;
            }
        }
        return false;
    }

    void detachAst() {
        this.descriptor.detached = true;
        this.ctx = null;
        this.scope = null;
        this.parentTypes = List.of();
        this.objectInit = null;
        this.enumValueTypeCtx = null;
        for (EnumConstAst c : enumConstAsts) {
            c.detachAst();
        }
        enumAliasDefs.clear();
        for (Member m : members.values()) {
            m.detachAst();
        }
        for (Member m : statics.values()) {
            m.detachAst();
        }
        for (Constructor c : constructors) {
            c.detachAst();
        }
    }

    ClassShape shape() {
        return descriptor.shape();
    }
}
