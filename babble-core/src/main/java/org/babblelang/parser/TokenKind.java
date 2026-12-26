package org.babblelang.parser;

import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstType;

/**
 * Lexical token kinds for Babble's hand-written lexer and LL(1)/LL(2) + Pratt parser ({@code
 * BIP015-D1}).
 */
public enum TokenKind {
    // Special tokens
    EOF(null),
    NL(null),

    // Literals & identifiers
    ID(null),
    INT(null),
    LONG_LIT(null),
    FLOAT16_LIT(null),
    BFLOAT16_LIT(null),
    FLOAT_LIT(null),
    DOUBLE_LIT(null),
    CHAR_LIT(null),
    STRING(null),
    RAW_STRING(null),
    MULTILINE_STRING(null),
    RAW_MULTILINE_STRING(null),
    BOOLEAN(null),

    // Operators & punctuation
    PLUS("'+'"),
    MINUS("'-'"),
    MUL("'*'"),
    FLOOR_DIV_ASSIGN("'//='"),
    FLOOR_DIV("'//'"),
    DIV("'/'"),
    REM_ASSIGN("'%='"),
    REM("'%'"),
    USHR_ASSIGN("'>>>='"),
    SHL_ASSIGN("'<<='"),
    SHR_ASSIGN("'>>='"),
    USHR("'>>>'"),
    SHL("'<<'"),
    SHR("'>>'"),
    LT("'<'"),
    LTE("'<='"),
    EQ("'=='"),
    NEQ("'!='"),
    GTE("'>='"),
    GT("'>'"),
    BANG("'!'"),
    COLON("':'"),
    SEMICOLON("';'"),
    ASSIGN("'='"),
    PLUS_ASSIGN("'+='"),
    MINUS_ASSIGN("'-='"),
    MUL_ASSIGN("'*='"),
    DIV_ASSIGN("'/='"),
    AMP_ASSIGN("'&='"),
    PIPE_ASSIGN("'|='"),
    CARET_ASSIGN("'^='"),
    Q_ELLIPSIS("'?...'"),
    ELLIPSIS("'...'"),
    RANGE_EXCL("'..<'"),
    RANGE("'..'"),
    DOT("'.'"),
    SAFE_DOT("'?.'"),
    ARROW("'->'"),
    PIPE("'|'"),
    AMP("'&'"),
    CARET("'^'"),
    TILDE("'~'"),
    QUESTION("'?'"),
    LPAREN("'('"),
    RPAREN("')'"),
    COMMA("','"),

    // Control flow & expression keywords (IF..VOID contiguous for isMemberName)
    IF("'if'"),
    MATCH("'match'"),
    CASE("'case'"),
    THEN("'then'"),
    DO("'do'"),
    ELSE("'else'"),
    OTHERWISE("'otherwise'"),
    DEF("'def'"),
    VAR("'var'"),
    RETURN("'return'"),
    FOREVER("'forever'"),
    LITERALLY("'literally'"),
    PARALLEL("'parallel'"),
    BREAK("'break'"),
    CONTINUE("'continue'"),
    TRY("'try'"),
    CATCH("'catch'"),
    FINALLY("'finally'"),
    THROW("'throw'"),
    WHILE("'while'"),
    FOR("'for'"),
    IN("'in'"),
    AND("'and'"),
    OR("'or'"),
    NULL("'null'"),
    NOT("'not'"),
    RECURSE("'recurse'"),
    CLASS("'class'"),
    RECORD("'record'"),
    ENUM("'enum'"),
    INIT("'init'"),
    TYPE("'type'"),
    INTERFACE("'interface'"),
    IMPLEMENTS("'implements'"),
    EXTENDS("'extends'"),
    WHERE("'where'"),
    IS("'is'"),
    AS("'as'"),
    THIS("'this'"),
    SUPER("'super'"),
    PRIVATE("'private'"),
    STATIC("'static'"),
    EXPORT("'export'"),
    FN("'fn'"),
    OVERLOAD("'overload'"),
    OF("'of'"),
    CALLING("'calling'"),
    AXIOM("'axiom'"),

    // Effect & capability modifiers
    PURE("'pure'"),
    VOLATILE("'volatile'"),
    IO("'io'"),
    CONST("'const'"),
    MUT("'mut'"),
    BORROWED("'borrowed'"),
    SHARED("'shared'"),
    UNIQUE("'unique'"),
    NOTHROW("'nothrow'"),
    THREADSAFE("'threadsafe'"),
    IDEMPOTENT("'idempotent'"),
    COMMUTATIVE("'commutative'"),
    ASSOCIATIVE("'associative'"),
    MONOTONE("'monotone'"),
    INJECTIVE("'injective'"),

    // Core scalar keywords (BYTE..STRING_KW contiguous)
    BYTE("'byte'"),
    SHORT("'short'"),
    INT_KW("'int'"),
    LONG_KW("'long'"),
    FLOAT16_KW("'float16'"),
    BFLOAT16_KW("'bfloat16'"),
    FLOAT_KW("'float'"),
    DOUBLE_KW("'double'"),
    BOOL_KW("'bool'"),
    CHAR_KW("'char'"),
    STRING_KW("'string'"),

    // Core collection & other core type keywords (LIST..TENSOR contiguous)
    LIST("'list'"),
    SET("'set'"),
    SORTEDSET("'sortedset'"),
    MAP("'map'"),
    SORTEDMAP("'sortedmap'"),
    ENTRY("'entry'"),
    ARRAY("'array'"),
    TUPLE("'tuple'"),
    TENSOR("'tensor'"),
    RANGE_KW("'range'"),
    EXCEPTION("'exception'"),
    ANY("'any'"),
    VOID("'void'");

    private final String literalDisplay;

    TokenKind(String literalDisplay) {
        this.literalDisplay = literalDisplay;
    }

    private static final Map<String, TokenKind> KEYWORDS = buildKeywordMap();

    private static Map<String, TokenKind> buildKeywordMap() {
        java.util.HashMap<String, TokenKind> map = new java.util.HashMap<>(128);
        for (TokenKind kind : values()) {
            if (kind.ordinal() >= IF.ordinal() && kind.literalDisplay != null) {
                String kw = kind.literalDisplay.substring(1, kind.literalDisplay.length() - 1);
                map.put(kw, kind);
            }
        }
        map.put("true", BOOLEAN);
        map.put("false", BOOLEAN);
        return Map.copyOf(map);
    }

    /** Resolves an identifier word to its keyword {@link TokenKind}, or {@link #ID}. */
    public static TokenKind lookupKeyword(String word) {
        return KEYWORDS.getOrDefault(word, ID);
    }

    /** Sorted set of all alphabetic Babble keywords (used by REPL completion). */
    public static SortedSet<String> allKeywords() {
        SortedSet<String> result = new TreeSet<>();
        for (TokenKind kind : values()) {
            if (kind.ordinal() >= IF.ordinal() && kind.literalDisplay != null) {
                result.add(kind.literalDisplay.substring(1, kind.literalDisplay.length() - 1));
            }
        }
        return result;
    }

    /** Friendly human-readable description matching {@code BIP062} diagnostics. */
    public String friendlyName() {
        return switch (this) {
            case EOF -> "end of input";
            case NL -> "newline";
            case ID -> "identifier";
            case INT, LONG_LIT -> "integer literal";
            case FLOAT16_LIT, BFLOAT16_LIT, FLOAT_LIT, DOUBLE_LIT -> "floating-point literal";
            case STRING, RAW_STRING, MULTILINE_STRING, RAW_MULTILINE_STRING -> "string literal";
            case CHAR_LIT -> "character literal";
            case BOOLEAN -> "boolean";
            default -> literalDisplay;
        };
    }

    /** Contextual identifier: {@code ID | IO} ({@code BIP051-D13}). */
    public boolean isIdent() {
        return this == ID || this == IO;
    }

    public boolean isCoreScalarKeyword() {
        return ordinal() >= BYTE.ordinal() && ordinal() <= STRING_KW.ordinal();
    }

    public boolean isCoreCollectionKeyword() {
        return ordinal() >= LIST.ordinal() && ordinal() <= TENSOR.ordinal();
    }

    public boolean isCoreTypeKeyword() {
        return isCoreScalarKeyword()
                || isCoreCollectionKeyword()
                || this == RANGE_KW
                || this == EXCEPTION
                || this == ANY
                || this == VOID;
    }

    public boolean isAlgebraicMod() {
        return ordinal() >= IDEMPOTENT.ordinal() && ordinal() <= INJECTIVE.ordinal();
    }

    public boolean isEffectModifier() {
        return this == PURE
                || this == VOLATILE
                || this == IO
                || this == CONST
                || this == MUT
                || this == BORROWED
                || this == SHARED
                || this == NOTHROW
                || this == THREADSAFE
                || isAlgebraicMod();
    }

    public boolean isEffectPrefixStarter() {
        return this == AXIOM || this == CALLING || isEffectModifier();
    }

    public boolean isAxiomEffectWord() {
        return isEffectModifier() || this == UNIQUE || this == ELLIPSIS || this == ID;
    }

    public boolean isCapPrefixStarter() {
        return this == CONST || this == MUT || this == UNIQUE || this == BORROWED || this == SHARED;
    }

    public boolean isMemberName() {
        return this == ID || this == BOOLEAN || ordinal() >= IF.ordinal();
    }

    public boolean isNumericLiteral() {
        return this == INT
                || this == LONG_LIT
                || this == FLOAT16_LIT
                || this == BFLOAT16_LIT
                || this == FLOAT_LIT
                || this == DOUBLE_LIT;
    }

    public boolean isRelOp() {
        return this == LT || this == LTE || this == EQ || this == NEQ || this == GTE || this == GT;
    }

    public boolean isRangeOp() {
        return this == RANGE || this == RANGE_EXCL;
    }

    public boolean isSep() {
        return this == NL || this == SEMICOLON;
    }

    public boolean canStartExpression() {
        return switch (this) {
            case EXPORT,
                    PRIVATE,
                    DEF,
                    VAR,
                    INIT,
                    AXIOM,
                    TYPE,
                    RETURN,
                    BREAK,
                    CONTINUE,
                    THROW,
                    IF,
                    MATCH,
                    WHILE,
                    FOR,
                    FOREVER,
                    LITERALLY,
                    PARALLEL,
                    TRY,
                    CLASS,
                    RECORD,
                    INTERFACE,
                    ENUM,
                    FN,
                    OVERLOAD,
                    THIS,
                    SUPER,
                    ID,
                    IO,
                    EXCEPTION,
                    LPAREN,
                    MINUS,
                    TILDE,
                    NOT,
                    NULL,
                    BOOLEAN,
                    RECURSE,
                    LONG_LIT,
                    INT,
                    FLOAT16_LIT,
                    BFLOAT16_LIT,
                    FLOAT_LIT,
                    DOUBLE_LIT,
                    CHAR_LIT,
                    STRING,
                    MULTILINE_STRING,
                    RAW_STRING,
                    RAW_MULTILINE_STRING ->
                    true;
            default -> isCoreCollectionKeyword() || isCoreScalarKeyword();
        };
    }

    public AstType.RelOp toRelOp() {
        return switch (this) {
            case LT -> AstType.RelOp.LT;
            case LTE -> AstType.RelOp.LTE;
            case GT -> AstType.RelOp.GT;
            case GTE -> AstType.RelOp.GTE;
            case EQ -> AstType.RelOp.EQ;
            case NEQ -> AstType.RelOp.NEQ;
            default -> throw new IllegalStateException("Not a relational op: " + this);
        };
    }

    public AstExpr.BinaryOp toBinaryOp() {
        return switch (this) {
            case PLUS -> AstExpr.BinaryOp.ADD;
            case MINUS -> AstExpr.BinaryOp.SUB;
            case MUL -> AstExpr.BinaryOp.MUL;
            case DIV -> AstExpr.BinaryOp.DIV;
            case FLOOR_DIV -> AstExpr.BinaryOp.FLOOR_DIV;
            case REM -> AstExpr.BinaryOp.REM;
            case SHL -> AstExpr.BinaryOp.SHL;
            case SHR -> AstExpr.BinaryOp.SHR;
            case USHR -> AstExpr.BinaryOp.USHR;
            case AMP -> AstExpr.BinaryOp.BIT_AND;
            case CARET -> AstExpr.BinaryOp.BIT_XOR;
            case PIPE -> AstExpr.BinaryOp.BIT_OR;
            case LT -> AstExpr.BinaryOp.LT;
            case LTE -> AstExpr.BinaryOp.LTE;
            case EQ -> AstExpr.BinaryOp.EQ;
            case NEQ -> AstExpr.BinaryOp.NEQ;
            case GTE -> AstExpr.BinaryOp.GTE;
            case GT -> AstExpr.BinaryOp.GT;
            default -> throw new IllegalStateException("Not a binary op: " + this);
        };
    }

    public AstExpr.AssignOp toAssignOp() {
        return switch (this) {
            case ASSIGN -> AstExpr.AssignOp.ASSIGN;
            case PLUS_ASSIGN -> AstExpr.AssignOp.ADD_ASSIGN;
            case MINUS_ASSIGN -> AstExpr.AssignOp.SUB_ASSIGN;
            case MUL_ASSIGN -> AstExpr.AssignOp.MUL_ASSIGN;
            case DIV_ASSIGN -> AstExpr.AssignOp.DIV_ASSIGN;
            case FLOOR_DIV_ASSIGN -> AstExpr.AssignOp.FLOOR_DIV_ASSIGN;
            case REM_ASSIGN -> AstExpr.AssignOp.REM_ASSIGN;
            case AMP_ASSIGN -> AstExpr.AssignOp.AMP_ASSIGN;
            case PIPE_ASSIGN -> AstExpr.AssignOp.PIPE_ASSIGN;
            case CARET_ASSIGN -> AstExpr.AssignOp.CARET_ASSIGN;
            case SHL_ASSIGN -> AstExpr.AssignOp.SHL_ASSIGN;
            case SHR_ASSIGN -> AstExpr.AssignOp.SHR_ASSIGN;
            case USHR_ASSIGN -> AstExpr.AssignOp.USHR_ASSIGN;
            default -> throw new IllegalStateException("Not an assign op: " + this);
        };
    }

    public AstExpr.CoreCollectionKind toCoreCollectionKind() {
        return switch (this) {
            case LIST -> AstExpr.CoreCollectionKind.LIST;
            case SET -> AstExpr.CoreCollectionKind.SET;
            case SORTEDSET -> AstExpr.CoreCollectionKind.SORTEDSET;
            case MAP -> AstExpr.CoreCollectionKind.MAP;
            case SORTEDMAP -> AstExpr.CoreCollectionKind.SORTEDMAP;
            case ENTRY -> AstExpr.CoreCollectionKind.ENTRY;
            case ARRAY -> AstExpr.CoreCollectionKind.ARRAY;
            case TUPLE -> AstExpr.CoreCollectionKind.TUPLE;
            case TENSOR -> AstExpr.CoreCollectionKind.TENSOR;
            default -> throw new IllegalStateException("Not a core collection keyword: " + this);
        };
    }

    public AstExpr.CoreScalarKind toCoreScalarKind() {
        return switch (this) {
            case BYTE -> AstExpr.CoreScalarKind.BYTE;
            case SHORT -> AstExpr.CoreScalarKind.SHORT;
            case INT_KW -> AstExpr.CoreScalarKind.INT;
            case LONG_KW -> AstExpr.CoreScalarKind.LONG;
            case FLOAT16_KW -> AstExpr.CoreScalarKind.FLOAT16;
            case BFLOAT16_KW -> AstExpr.CoreScalarKind.BFLOAT16;
            case FLOAT_KW -> AstExpr.CoreScalarKind.FLOAT;
            case DOUBLE_KW -> AstExpr.CoreScalarKind.DOUBLE;
            case BOOL_KW -> AstExpr.CoreScalarKind.BOOL;
            case CHAR_KW -> AstExpr.CoreScalarKind.CHAR;
            case STRING_KW -> AstExpr.CoreScalarKind.STRING;
            default -> throw new IllegalStateException("Not a core scalar keyword: " + this);
        };
    }
}
