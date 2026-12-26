# Babble Grammar Reference

This document is the authoritative lexical and syntactic specification of the Babble language (`BIP012`, `BIP015`, `BIP069`). It is implemented by the pure-Java LL(1)/LL(2) recursive-descent and Pratt parser in `org.babblelang.parser` (`AstLexer`, `AstParser`, `TypeParser`, `PatternParser`), mirrored by the self-hosted resilient parser in `babble-syntax`, and formalized in `formal/`.

## 1. Lexical Grammar

Source files are UTF-8. Bidirectional control characters (`U+202A`–`U+202E`, `U+2066`–`U+2069`, `U+200E`, `U+200F`, `U+061C`) are rejected anywhere in a file with `E0008` (Trojan Source defense).

### 1.1 Whitespace, Newlines, and Comments

- **Horizontal whitespace** (`' '` and `'\t'`) separates tokens and is discarded.
- **Newlines** (`\n` or `\r\n`) emit a `NL` token (statement terminator in expression sequences, ignored inside continuation contexts and delimited lists; bare `\r` is a lexical error).
- **Line comments**: `#` (not immediately followed by `(`) runs to the end of the line (excluded from token stream; the trailing newline still emits `NL`).
- **Block comments**: `#(` ... `#)` (non-nesting) spans across lines and is discarded; an unclosed `#(` is a lexical error (`E0002`).

### 1.2 Identifiers and Keywords

```ebnf
IDENT ::= [a-zA-Z_$] [a-zA-Z0-9_$]*
```

**Reserved keywords** (cannot be used as bare variable names, though every alphabetic keyword is accepted as a `memberName` after `.`, in named call arguments `kw: expr`, and in `def kw = ...` declarations per `BIP069-D10`, with `init` rejected as a binding name by semantic analysis `E0126`):

|              Category               |                                                                                                                                                      Keywords                                                                                                                                                      |
|-------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Declarations & types                | `def`, `var`, `export`, `private`, `type`, `class`, `record`, `interface`, `enum`, `extends`, `implements`, `static`, `init`, `fn`, `overload`, `axiom`, `of`, `where`                                                                                                                                             |
| Control flow                        | `if`, `then`, `else`, `while`, `for`, `in`, `do`, `break`, `continue`, `return`, `match`, `case`, `try`, `catch`, `finally`, `throw`, `parallel`, `forever`, `literally`                                                                                                                                           |
| Operators & literals                | `and`, `or`, `not`, `is`, `as`, `this`, `super`, `recurse`, `true`, `false`, `null`                                                                                                                                                                                                                                |
| Built-in scalars & containers       | `byte`, `short`, `int`, `long`, `float16`, `bfloat16`, `float`, `double`, `bool`, `char`, `string`, `void`, `any`, `exception`, `list`, `set`, `map`, `sortedset`, `sortedmap`, `entry`, `array`, `slice`, `range`, `tuple`, `tensor`, `flagset`                                                                   |
| Effects & capabilities (contextual) | `pure`, `nothrow`, `volatile`, `io`, `mut`, `const`, `unique`, `borrowed`, `shared`, `calling`, `threadsafe`, `send`, `sync`, `exact`, `notnull`, `immutable`, `nonneg`, `positive`, `nonzero`, `idempotent`, `commutative`, `associative`, `monotone`, `injective`, `foldable`, `dyn`, `dim`, `shape`, `readonly` |

Contextual effect/capability/dimension words remain ordinary identifiers in value positions unless parsed in a capability, effect, axiom, or type-parameter header.

### 1.3 Literals

```ebnf
INT       ::= '0' [xX] HEX_DIGITS
            | '0' [bB] BIN_DIGITS
            | '0' [oO] OCT_DIGITS
            | [0-9] [0-9_]*          # Leading zero on multi-digit decimal (e.g. 0755) is E0005

LONG      ::= INT [lL]
FLOAT16   ::= DEC_FLOAT 'h' | 'H'    # IEEE 754 binary16
BFLOAT16  ::= DEC_FLOAT 'bf' | 'BF'  # Brain float16
FLOAT     ::= (DEC_FLOAT | HEX_FLOAT) [fF]
DOUBLE    ::= (DEC_FLOAT | HEX_FLOAT) [dD]?
DEC_FLOAT ::= DIGITS '.' DIGITS ([eE] [+-]? DIGITS)?
            | DIGITS [eE] [+-]? DIGITS
HEX_FLOAT ::= '0' [xX] HEX_DIGITS ('.' HEX_DIGITS?)? [pP] [+-]? DIGITS

CHAR      ::= "'" (CHAR_ESC | [^'\\\r\n]) "'"
STRING    ::= '"' (STR_ESC | [^"\\\r\n])* '"'
RAW_STR   ::= 'r"' [^"\r\n]* '"'
ML_STR    ::= '"""' NL ... '"""'      # Indentation stripped by closing delimiter; line-continuation '\'
RAW_ML    ::= 'r"""' NL ... '"""'
```

Supported escapes in `STRING`, `CHAR`, and `ML_STR`: `\n`, `\r`, `\t`, `\b`, `\f`, `\\`, `\"`, `\'`, `\0`, `\xHH`, `\uHHHH`, `\u{H..HHHHHH}` (validated against Unicode scalar values; 16-bit BMP limit for `char`).

### 1.4 Operators and Punctuation

- **Delimiters**: `(`, `)`, `,`, `;`, `:`, `.`, `?.`, `->`, `..`, `..<`, `...`, `?`, `!`
- **Arithmetic & bitwise**: `+`, `-`, `*`, `/`, `//`, `%`, `~`, `&`, `^`, `|`, `<<`, `>>`, `>>>`
- **Comparison**: `==`, `!=`, `<`, `<=`, `>`, `>=`
- **Assignment**: `=`, `+=`, `-=`, `*=`, `/=`, `//=`, `%=`, `&=`, `|=`, `^=`, `<<=`, `>>=`, `>>>=`
- **Null-coalescing**: `??`

## 2. Significant-Newline Rules

1. Inside a file or parenthesized block `( ... )`, expressions are separated by one or more `;` or `NL` tokens.
2. Newlines are skipped automatically after opening delimiters `(`, `,`, `:`, `=`, `+=`..`>>>=`, `->`, `??`, `&&`/`and`, `or`, binary/relational/range operators, `then`, `else`, `do`, `try`, `catch`, `finally`, `in`, `is`, `as`, `of`, `where`, `extends`, `implements`, `case`, and `parallel`.
3. A postfix continuation (`.` / `?.`, `(`, `of`, `!`, or infix operator) does **not** cross a newline unless wrapped in parentheses `( ... )` (except `else` after `if ... then (...)`, `case`/`else` in `match`, and `catch`/`finally` after `try (...)`).

## 3. Expression Precedence (18-Level Pratt Table)

Binding powers increase from lowest (`1`, `or`) to highest (`18`, postfix). Every binary operator is left-associative unless noted as **non-associative** (chaining without parentheses is a syntax error `E0006`, `BIP069-D7`).

| Level |                                    Operator(s)                                    |           Kind / Associativity            |                                                  Notes                                                   |
|------:|-----------------------------------------------------------------------------------|-------------------------------------------|----------------------------------------------------------------------------------------------------------|
|     0 | `=`, `+=`, `-=`, `*=`, `/=`, `//=`, `%=`, `&=`, `\|=`, `^=`, `<<=`, `>>=`, `>>>=` | Statement-level assignment                | Parsed at top of `parseExpr` when LHS is assignable (`ident`, `recv.member`, or `recv.get(i)` / indexed) |
|     1 | `or`                                                                              | Infix, left-associative                   | Short-circuit boolean OR                                                                                 |
|     2 | `and`                                                                             | Infix, left-associative                   | Short-circuit boolean AND                                                                                |
|     3 | `not`                                                                             | Prefix unary                              | Binds looser than predicates (`not x is int`, `not a == b`)                                              |
|     4 | `==`, `!=`, `<`, `<=`, `>`, `>=`, `is T`, `in`, `not in`                          | Infix / postfix-type, **non-associative** | Chaining any two level-4 predicates raises `E0006`                                                       |
|     5 | `..`, `..<`                                                                       | Infix, **non-associative**                | Inclusive / half-open range; chaining raises `E0006`                                                     |
|     6 | `\|`                                                                              | Infix, left-associative                   | Bitwise OR                                                                                               |
|     7 | `^`                                                                               | Infix, left-associative                   | Bitwise XOR                                                                                              |
|     8 | `&`                                                                               | Infix, left-associative                   | Bitwise AND                                                                                              |
|     9 | `<<`, `>>`, `>>>`                                                                 | Infix, left-associative                   | Bit shifts                                                                                               |
|    10 | `+`, `-`                                                                          | Infix, left-associative                   | Addition / concatenation, subtraction                                                                    |
|    11 | `*`, `/`, `//`, `%`                                                               | Infix, left-associative                   | Multiply, float/exact divide, floor divide, remainder                                                    |
|    12 | `as T`                                                                            | Postfix type cast, left-associative       | Binds tighter than `*`/`+`, looser than unary `-` (`-2 as double` = `(-2) as double`)                    |
|    13 | `-`, `~`                                                                          | Prefix unary                              | Arithmetic negation, bitwise NOT                                                                         |
|    14 | `??`                                                                              | Infix, right-associative                  | Null-coalescing (`a ?? b ?? c` = `a ?? (b ?? c)`)                                                        |
| 15–18 | `.member`, `?.member`, `of TypeArgs`, `(Args)`, `!`                               | Postfix, left-associative                 | Member access, generic type application, call, non-null assertion                                        |

Prefix statement/block expressions (`if`, `while`, `for`, `match`, `try`, `throw`, `return`, `break`, `continue`, `parallel`, `forever`, `literally`, `def`, `var`, `axiom`, `fn`, `overload`, `class`, `record`, `interface`, `enum`, `init`, `type`) parse as primary or top-level expressions according to their syntactic form.

## 4. Core EBNF Syntax

### 4.1 Files, Blocks, and Declarations

```ebnf
file        ::= sep* expr (sep+ expr)* sep* EOF
sep         ::= ';' | NL
block       ::= '(' sep* (expr (sep+ expr)*)? sep* ')'

defExpr     ::= ('export' | 'private')? ('def' | 'var') memberName
                ('of' typeParams)? (':' type)? ('=' NL* expr)?
              | 'def' defDestrPat '=' NL* expr

typeAlias   ::= 'type' type
```

### 4.2 Callables, Nominal Types, and Axioms

```ebnf
fnExpr      ::= 'fn' ('of' typeParams)? effectPrefix? '(' fnParams? ')' (':' type)? '->' NL* block
overload    ::= 'overload' '(' NL* (expr (',' NL* expr)* ','?)? NL* ')'
initExpr    ::= 'private'? 'init' effectPrefix? ('(' fnParams? ')' '->' NL* block | block)

classExpr   ::= ('class' | 'record') ('of' typeParams)? '(' classParams? ')'
                ('implements' NL* typeList)? whereClause? NL* block?
                (NL* 'static' NL* block)?
ifaceExpr   ::= 'interface' ('of' typeParams)? ('extends' NL* typeList)? whereClause? NL* block
enumExpr    ::= 'enum' (':' type)? ('implements' NL* typeList)? NL* block (NL* 'static' NL* block)?

whereClause ::= 'where' NL* dimConstraint (',' NL* dimConstraint)*
dimConstraint ::= dimExpr '==' dimExpr

axiomExpr   ::= 'export'? 'axiom' qualifiedName ('of' typeParams)? ':' axiomType
axiomType   ::= 'fn' ('of' typeParams)? axiomEffectPrefix? ('(' fnTypeParams? ')')? (':' type)?
              | 'class' classWord* '(' axiomMembers? ')' ('static' '(' axiomMembers? ')')?
              | type
```

### 4.3 Control Flow

```ebnf
ifExpr      ::= 'if' expr 'then' NL* block (NL* 'else' NL* (ifExpr | block))?
whileExpr   ::= 'while' expr 'do' NL* block
forExpr     ::= 'for' IDENT 'in' expr 'do' NL* block
foreverExpr ::= 'forever' NL* block
literally   ::= 'literally' NL* block
parallel    ::= 'parallel' '(' NL* (expr (sep+ expr)*)? sep* ')'

matchExpr   ::= 'match' expr NL* caseClause+ (NL* elseClause)?
caseClause  ::= 'case' pattern ('if' expr)? 'then' NL* block
elseClause  ::= 'else' ('def' IDENT)? NL* block

tryExpr     ::= 'try' NL* block (NL* catchClause)* (NL* 'finally' NL* block)?
catchClause ::= 'catch' (IDENT (':' type)? | ':' type)? NL* block
```

### 4.4 Types

```ebnf
type          ::= capPrefix? unionType
unionType     ::= interType ('|' NL* interType)*
interType     ::= nullableType ('&' NL* nullableType)*
nullableType  ::= '(' NL* type NL* ')' ('?' | '!')?
                | fnType | overloadType | simpleType | 'null'

simpleType    ::= typeAtom scalarBounds? ('?' | '!')? ('of' typeArgs)?
typeAtom      ::= coreScalar | coreContainer | 'exception' | qualifiedName
scalarBounds  ::= '(' NL* scalarConstraint (',' NL* scalarConstraint)* ','? NL* ')'
scalarConstraint ::= ('<' | '<=' | '>' | '>=' | '!=') constScalarLit
                   | constScalarLit ('..' | '..<') constScalarLit

typeArgs      ::= '(' NL* typeArg (',' NL* typeArg)* ','? NL* ')' | singleTypeArg
typeArg       ::= 'dyn' '...'?
                | (IDENT ':')? (dimExpr | type '...'?)
```

Type precedence: capability prefix applies to the whole type or parenthesized group; `&` binds tighter than `|`; `?` / `!` attach to the preceding simple or parenthesized type (`list? of int`, `(A | B)?`).

### 4.5 Patterns

```ebnf
pattern       ::= atomicPattern ('or' NL* atomicPattern)*
atomicPattern ::= 'def' IDENT (':' type)? ('(' patternArgs? ')')?
                | 'is' patternType ('(' patternArgs? ')')?
                | ('<' | '<=' | '>' | '>=' | '==' | '!=') nonOrExpr
                | 'in' nonOrExpr
                | nonOrExpr           # value, literal, range/stepped-range, or '_' wildcard

defDestrPat   ::= '(' NL* defTupleElem (',' NL* defTupleElem)* ','? NL* ')'
                | qualifiedName '(' NL* defRecordArgs? NL* ')'
```

## 5. Depth Limits

`AstParser` tracks recursive nesting depth across parenthesized blocks, expressions, type expressions, and patterns (`MAX_NESTING_DEPTH = 512`), throwing `ParseException` (`E0010`) rather than `StackOverflowError` on pathologically deep inputs (`BIP015-D1`).
