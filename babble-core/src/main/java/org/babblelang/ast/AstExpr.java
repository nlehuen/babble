package org.babblelang.ast;

import java.util.List;
import org.babblelang.common.SourceSpan;

/**
 * Sealed Java 25 AST hierarchy for all Babble expressions, declarations, clauses, and operators
 * ({@code BIP015-D4}).
 */
public sealed interface AstExpr extends AstNode
        permits AstExpr.Def,
                AstExpr.DefDestructure,
                AstExpr.Init,
                AstExpr.Axiom,
                AstExpr.TypeAlias,
                AstExpr.Return,
                AstExpr.Break,
                AstExpr.Continue,
                AstExpr.Throw,
                AstExpr.Assign,
                AstExpr.BoolOpExpr,
                AstExpr.If,
                AstExpr.Match,
                AstExpr.While,
                AstExpr.For,
                AstExpr.Forever,
                AstExpr.Literally,
                AstExpr.Parallel,
                AstExpr.Try,
                AstExpr.ClassDef,
                AstExpr.InterfaceDef,
                AstExpr.EnumDef,
                AstExpr.Fn,
                AstExpr.Overload,
                AstExpr.This,
                AstExpr.Super,
                AstExpr.Ident,
                AstExpr.Select,
                AstExpr.NonNull,
                AstExpr.CoreCollection,
                AstExpr.CoreScalar,
                AstExpr.CoreException,
                AstExpr.TypeApply,
                AstExpr.Call,
                AstExpr.Block,
                AstExpr.Negate,
                AstExpr.BitNot,
                AstExpr.Not,
                AstExpr.As,
                AstExpr.Binary,
                AstExpr.NullCoalesce,
                AstExpr.Range,
                AstExpr.Is,
                AstExpr.In,
                AstExpr.NullLit,
                AstExpr.BoolLit,
                AstExpr.Recurse,
                AstExpr.IntLit,
                AstExpr.LongLit,
                AstExpr.Float16Lit,
                AstExpr.BFloat16Lit,
                AstExpr.FloatLit,
                AstExpr.DoubleLit,
                AstExpr.CharLit,
                AstExpr.StringLit {

    enum Visibility {
        LOCAL,
        EXPORT,
        PRIVATE
    }

    enum CoreCollectionKind {
        LIST("list"),
        SET("set"),
        SORTEDSET("sortedset"),
        MAP("map"),
        SORTEDMAP("sortedmap"),
        ENTRY("entry"),
        ARRAY("array"),
        TUPLE("tuple"),
        TENSOR("tensor");

        private final String keyword;

        CoreCollectionKind(String keyword) {
            this.keyword = keyword;
        }

        public String keyword() {
            return keyword;
        }
    }

    enum CoreScalarKind {
        BYTE("byte"),
        SHORT("short"),
        INT("int"),
        LONG("long"),
        FLOAT16("float16"),
        BFLOAT16("bfloat16"),
        FLOAT("float"),
        DOUBLE("double"),
        BOOL("bool"),
        CHAR("char"),
        STRING("string");

        private final String keyword;

        CoreScalarKind(String keyword) {
            this.keyword = keyword;
        }

        public String keyword() {
            return keyword;
        }
    }

    enum BinaryOp {
        ADD("+"),
        SUB("-"),
        MUL("*"),
        DIV("/"),
        FLOOR_DIV("//"),
        REM("%"),
        SHL("<<"),
        SHR(">>"),
        USHR(">>>"),
        BIT_AND("&"),
        BIT_XOR("^"),
        BIT_OR("|"),
        LT("<"),
        LTE("<="),
        EQ("=="),
        NEQ("!="),
        GTE(">="),
        GT(">");

        private final String symbol;

        BinaryOp(String symbol) {
            this.symbol = symbol;
        }

        public String symbol() {
            return symbol;
        }

        public boolean isComparison() {
            return switch (this) {
                case LT, LTE, EQ, NEQ, GTE, GT -> true;
                default -> false;
            };
        }
    }

    enum AssignOp {
        ASSIGN("=", null),
        ADD_ASSIGN("+=", BinaryOp.ADD),
        SUB_ASSIGN("-=", BinaryOp.SUB),
        MUL_ASSIGN("*=", BinaryOp.MUL),
        DIV_ASSIGN("/=", BinaryOp.DIV),
        FLOOR_DIV_ASSIGN("//=", BinaryOp.FLOOR_DIV),
        REM_ASSIGN("%=", BinaryOp.REM),
        AMP_ASSIGN("&=", BinaryOp.BIT_AND),
        PIPE_ASSIGN("|=", BinaryOp.BIT_OR),
        CARET_ASSIGN("^=", BinaryOp.BIT_XOR),
        SHL_ASSIGN("<<=", BinaryOp.SHL),
        SHR_ASSIGN(">>=", BinaryOp.SHR),
        USHR_ASSIGN(">>>=", BinaryOp.USHR);

        private final String symbol;
        private final BinaryOp baseOp;

        AssignOp(String symbol, BinaryOp baseOp) {
            this.symbol = symbol;
            this.baseOp = baseOp;
        }

        public String symbol() {
            return symbol;
        }

        public BinaryOp baseOp() {
            return baseOp;
        }

        public boolean isCompound() {
            return baseOp != null;
        }
    }

    enum BoolOp {
        AND("and"),
        OR("or");

        private final String symbol;

        BoolOp(String symbol) {
            this.symbol = symbol;
        }

        public String symbol() {
            return symbol;
        }
    }

    // --- Supporting clause & modifier records ---

    record WordToken(String text, SourceSpan span) implements AstNode {}

    record CallingClause(List<WordToken> names, SourceSpan span) implements AstNode {}

    record EffectPrefix(
            WordToken axiomToken,
            WordToken mutability,
            WordToken sharing,
            WordToken purity,
            WordToken nothrowToken,
            WordToken threadsafeToken,
            List<WordToken> algebraicMods,
            CallingClause callingClause,
            SourceSpan span)
            implements AstNode {
        public boolean hasAxiom() {
            return axiomToken != null;
        }

        public boolean isNothrow() {
            return nothrowToken != null;
        }

        public boolean isThreadsafe() {
            return threadsafeToken != null;
        }
    }

    record Param(
            boolean isVar,
            String name,
            SourceSpan nameSpan,
            AstType type,
            AstType.RestKind restKind,
            AstExpr defaultValue,
            SourceSpan span)
            implements AstNode {}

    record ClassParam(
            boolean isPrivate,
            boolean isDef,
            boolean isVar,
            String name,
            SourceSpan nameSpan,
            AstType type,
            AstExpr defaultValue,
            SourceSpan span)
            implements AstNode {
        public boolean hasBinding() {
            return isDef || isVar;
        }
    }

    record CallArg(
            String label, SourceSpan labelSpan, boolean spread, AstExpr value, SourceSpan span)
            implements AstNode {}

    record CatchClause(String name, SourceSpan nameSpan, AstType type, Block body, SourceSpan span)
            implements AstNode {}

    record CaseClause(AstPattern pattern, AstExpr guard, Block body, SourceSpan span)
            implements AstNode {}

    record ElseClause(String bindingName, SourceSpan bindingSpan, Block body, SourceSpan span)
            implements AstNode {}

    // --- Expression records ---

    record Def(
            Visibility visibility,
            SourceSpan visibilitySpan,
            boolean isVar,
            SourceSpan keywordSpan,
            String name,
            SourceSpan nameSpan,
            List<AstType.TypeParam> typeParams,
            AstType typeAnnotation,
            AstExpr value,
            SourceSpan span)
            implements AstExpr {
        public boolean isExport() {
            return visibility == Visibility.EXPORT;
        }

        public boolean isPrivate() {
            return visibility == Visibility.PRIVATE;
        }
    }

    record DefDestructure(AstPattern.DefDestrPattern pattern, AstExpr value, SourceSpan span)
            implements AstExpr {}

    record Init(
            boolean isPrivate,
            EffectPrefix effects,
            boolean hasParams,
            List<Param> params,
            int kwOnlyStart,
            Block body,
            SourceSpan span)
            implements AstExpr {}

    record Axiom(
            boolean isExport,
            AstAxiom.Target target,
            List<AstType.TypeParam> typeParams,
            AstAxiom.AxiomType axiomType,
            SourceSpan span)
            implements AstExpr {}

    record TypeAlias(AstType aliased, SourceSpan span) implements AstExpr {}

    record Return(AstExpr value, SourceSpan span) implements AstExpr {}

    record Break(AstExpr value, SourceSpan span) implements AstExpr {}

    record Continue(SourceSpan span) implements AstExpr {}

    record Throw(AstExpr value, SourceSpan span) implements AstExpr {}

    record Assign(AssignOp op, SourceSpan opSpan, AstExpr lhs, AstExpr value, SourceSpan span)
            implements AstExpr {}

    record BoolOpExpr(BoolOp op, SourceSpan opSpan, AstExpr left, AstExpr right, SourceSpan span)
            implements AstExpr {}

    record If(AstExpr test, Block thenBlock, AstExpr elseBranch, SourceSpan span)
            implements AstExpr {}

    record Match(AstExpr scrutinee, List<CaseClause> cases, ElseClause elseClause, SourceSpan span)
            implements AstExpr {}

    record While(AstExpr test, Block body, SourceSpan span) implements AstExpr {}

    record For(
            String name,
            SourceSpan nameSpan,
            AstType varType,
            AstExpr iterable,
            Block body,
            SourceSpan span)
            implements AstExpr {}

    record Forever(Block body, SourceSpan span) implements AstExpr {}

    record Literally(Block body, SourceSpan span) implements AstExpr {}

    record Parallel(Block parallelBlock, Block joinBlock, SourceSpan span) implements AstExpr {}

    record Try(Block tryBlock, List<CatchClause> catches, Block finallyBlock, SourceSpan span)
            implements AstExpr {}

    record ClassDef(
            boolean isRecord,
            List<ClassParam> params,
            int kwOnlyStart,
            List<AstType> implementsList,
            List<AstType.DimConstraint> whereConstraints,
            Block body,
            Block staticBody,
            SourceSpan span)
            implements AstExpr {}

    record InterfaceDef(
            List<AstType> extendsList,
            List<AstType.DimConstraint> whereConstraints,
            Block body,
            Block staticBody,
            SourceSpan span)
            implements AstExpr {}

    record EnumDef(
            AstType valueType,
            List<AstType> implementsList,
            Block body,
            Block staticBody,
            SourceSpan span)
            implements AstExpr {}

    record Fn(
            List<AstType.TypeParam> typeParams,
            EffectPrefix effects,
            List<Param> params,
            int kwOnlyStart,
            AstType returnType,
            Block body,
            SourceSpan span)
            implements AstExpr {}

    record Overload(List<AstExpr> alternatives, SourceSpan span) implements AstExpr {}

    record This(SourceSpan span) implements AstExpr {}

    record Super(AstType qualifier, SourceSpan span) implements AstExpr {}

    record Ident(String name, SourceSpan span) implements AstExpr {}

    record Select(
            AstExpr target, String member, SourceSpan memberSpan, boolean safe, SourceSpan span)
            implements AstExpr {}

    record NonNull(AstExpr target, SourceSpan span) implements AstExpr {}

    record CoreCollection(CoreCollectionKind kind, SourceSpan span) implements AstExpr {}

    record CoreScalar(CoreScalarKind kind, SourceSpan span) implements AstExpr {}

    record CoreException(SourceSpan span) implements AstExpr {}

    record TypeApply(AstExpr target, AstType.TypeArgs typeArgs, SourceSpan span)
            implements AstExpr {}

    record Call(AstExpr callee, List<CallArg> args, SourceSpan span) implements AstExpr {}

    record Block(List<AstExpr> expressions, SourceSpan span) implements AstExpr {}

    record Negate(AstExpr operand, SourceSpan span) implements AstExpr {}

    record BitNot(AstExpr operand, SourceSpan span) implements AstExpr {}

    record Not(AstExpr operand, SourceSpan span) implements AstExpr {}

    record As(AstExpr expr, AstType targetType, SourceSpan span) implements AstExpr {}

    record Binary(BinaryOp op, SourceSpan opSpan, AstExpr left, AstExpr right, SourceSpan span)
            implements AstExpr {}

    record NullCoalesce(AstExpr left, AstExpr right, SourceSpan span) implements AstExpr {}

    record Range(AstExpr left, AstExpr right, boolean inclusive, SourceSpan opSpan, SourceSpan span)
            implements AstExpr {}

    record Is(AstExpr expr, AstType targetType, SourceSpan opSpan, SourceSpan span)
            implements AstExpr {}

    record In(AstExpr left, AstExpr right, boolean negated, SourceSpan opSpan, SourceSpan span)
            implements AstExpr {}

    record NullLit(SourceSpan span) implements AstExpr {}

    record BoolLit(boolean value, SourceSpan span) implements AstExpr {}

    record Recurse(SourceSpan span) implements AstExpr {}

    record IntLit(String rawText, int parsed, boolean valid, SourceSpan span) implements AstExpr {}

    record LongLit(String rawText, long parsed, boolean valid, SourceSpan span)
            implements AstExpr {}

    record Float16Lit(String rawText, short bits, SourceSpan span) implements AstExpr {}

    record BFloat16Lit(String rawText, short bits, SourceSpan span) implements AstExpr {}

    record FloatLit(String rawText, float parsed, SourceSpan span) implements AstExpr {}

    record DoubleLit(String rawText, double parsed, SourceSpan span) implements AstExpr {}

    record CharLit(String rawText, char value, SourceSpan span) implements AstExpr {}

    record StringLit(String rawText, String value, SourceSpan span) implements AstExpr {}
}
