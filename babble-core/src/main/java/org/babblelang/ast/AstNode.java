package org.babblelang.ast;

import org.babblelang.common.SourceSpan;

/**
 * Root sealed interface for Babble's pure-Java front-end AST ({@code BIP015-D4}).
 *
 * <p>Every node is an immutable Java 25 record carrying its exact {@link SourceSpan}. Post-parse
 * front-end metadata lives in {@code IdentityHashMap} side tables (and {@link IdentityKey}-keyed
 * {@code ConcurrentHashMap} caches in {@code Interpreter}) so the AST stays immutable, thread-safe,
 * and decoupled from analysis and interpreter internals ({@code BIP015-D6}).
 */
public sealed interface AstNode
        permits AstFile,
                AstExpr,
                AstExpr.Param,
                AstExpr.ClassParam,
                AstExpr.CallArg,
                AstExpr.CatchClause,
                AstExpr.CaseClause,
                AstExpr.ElseClause,
                AstExpr.EffectPrefix,
                AstExpr.CallingClause,
                AstExpr.WordToken,
                AstType,
                AstType.CapPrefix,
                AstType.TypeParam,
                AstType.TypeArgs,
                AstType.TypeArg,
                AstType.FnTypeParams,
                AstType.FnTypeParam,
                AstType.DimExpr,
                AstType.DimConstraint,
                AstType.ScalarBounds,
                AstType.ScalarConstraint,
                AstType.ConstScalarLit,
                AstPattern,
                AstPattern.PatternArgs,
                AstPattern.PatternArg,
                AstPattern.RestPattern,
                AstPattern.DefDestrPattern,
                AstPattern.DefTupleElem,
                AstPattern.DefRecordArg,
                AstPattern.DefRecordElem,
                AstAxiom.Target,
                AstAxiom.AxiomEffectPrefix,
                AstAxiom.AxiomMember,
                AstAxiom.AxiomType {

    SourceSpan span();

    /** 1-based start line of this node, or {@code 0} when unknown. */
    default int line() {
        return span().line();
    }
}
