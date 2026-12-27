# Babble Grammar Reference

This document is the authoritative lexical and syntactic specification of the Babble language (`BIP012`, `BIP015`, `BIP069`). It is implemented by the pure-Java LL(1)/LL(2) recursive-descent and Pratt parser in `org.babblelang.parser` (`AstLexer`, `AstParser`, `TypeParser`, `PatternParser`), mirrored by the self-hosted resilient parser in `babble-syntax`, and formalized in `formal/`.

## 1. Lexical Grammar

Source files are UTF-8. Bidirectional control characters (`U+202A`–`U+202E`, `U+2066`–`U+2069`, `U+200E`, `U+200F`, `U+061C`) are rejected anywhere in a file with `E0005` (Trojan Source defense).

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

|         Category         |                                                                                  Keywords                                                                                   |
|--------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Declarations & types     | `def`, `var`, `export`, `private`, `type`, `class`, `record`, `interface`, `enum`, `extends`, `implements`, `static`, `init`, `fn`, `overload`, `axiom`, `of`, `where`      |
| Control flow             | `if`, `then`, `else`, `while`, `for`, `in`, `do`, `break`, `continue`, `return`, `match`, `case`, `try`, `catch`, `finally`, `throw`, `parallel`, `forever`, `literally`    |
| Operators & literals     | `and`, `or`, `not`, `otherwise`, `is`, `as`, `this`, `super`, `recurse`, `true`, `false`, `null`                                                                            |
| Built-in scalars & types | `byte`, `short`, `int`, `long`, `float16`, `bfloat16`, `float`, `double`, `bool`, `char`, `string`, `void`, `any`                                                           |
| Effects & capabilities   | `pure`, `nothrow`, `volatile`, `mut`, `const`, `unique`, `borrowed`, `shared`, `calling`, `threadsafe`, `idempotent`, `commutative`, `associative`, `monotone`, `injective` |

**Contextual words** are ordinary identifiers except where a type, declaration, effect, axiom, or dimension is expected: `io`, `sealed` (immediately before `interface`), `list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `array`, `slice`, `range`, `tuple`, `tensor`, `flagset`, `exception`, `send`, `sync`, `exact`, `notnull`, `immutable`, `unordered`, `nonneg`, `positive`, `nonzero`, `foldable`, `dyn`, `dim`, `shape`. The 13 built-in type names (`list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `array`, `slice`, `range`, `tuple`, `tensor`, `flagset`, `exception`) always resolve to the built-in type when written bare in type position (while bindings shadow their factories in expression position, and qualified names like `slice.Foo` resolve `slice` as a value) and cannot name user types or type parameters (`E0107`, `BIP102`).

### 1.3 Literals

```ebnf
INT       ::= '0' [xX] HEX_DIGITS
            | '0' [bB] BIN_DIGITS
            | '0' [oO] OCT_DIGITS
            | [0-9] [0-9_]*          # Leading zero on multi-digit decimal (e.g. 0755) is E0007

LONG      ::= INT 'L'
FLOAT16   ::= (DIGITS | DEC_FLOAT | HEX_FLOAT) [fF] '16'       # IEEE 754 binary16
BFLOAT16  ::= (DIGITS | DEC_FLOAT | HEX_FLOAT) [bB] [fF] '16'  # Brain float16
FLOAT     ::= (DIGITS | DEC_FLOAT | HEX_FLOAT) [fF]
DOUBLE    ::= (DEC_FLOAT | HEX_FLOAT) [dD]?
            | DIGITS [dD]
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
- **Null-coalescing**: `otherwise` (`BIP081`)

## 2. Significant-Newline Rules

1. Inside a file or parenthesized block `( ... )`, expressions are separated by one or more `;` or `NL` tokens.
2. Newlines are skipped automatically after opening delimiters `(`, `,`, `:`, `=`, `+=`..`>>>=`, `->`, `otherwise`, `and`, `or`, binary/relational/range operators, `then`, `else`, `do`, `try`, `catch`, `finally`, `in`, `is`, `as`, `of`, `where`, `extends`, `implements`, `case`, and `parallel`.
3. A line may start with `.`, `?.`, or `otherwise`, which continue the expression of the previous line. No other postfix or infix continuation (`(`, `of`, `!`, or another infix operator) crosses a newline, not even inside a parenthesized block (except `else` after `if ... then (...)`, `case`/`else` in `match`, `catch`/`finally` after `try (...)`, and `->` in a `fn` header).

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
|     6 | `otherwise`                                                                       | Infix, right-associative                  | Null-coalescing (`a otherwise b otherwise c` = `a otherwise (b otherwise c)`, `BIP081`)                  |
|     7 | `\|`                                                                              | Infix, left-associative                   | Bitwise OR                                                                                               |
|     8 | `^`                                                                               | Infix, left-associative                   | Bitwise XOR                                                                                              |
|     9 | `&`                                                                               | Infix, left-associative                   | Bitwise AND                                                                                              |
|    10 | `<<`, `>>`, `>>>`                                                                 | Infix, left-associative                   | Bit shifts                                                                                               |
|    11 | `+`, `-`                                                                          | Infix, left-associative                   | Addition / concatenation, subtraction                                                                    |
|    12 | `*`, `/`, `//`, `%`                                                               | Infix, left-associative                   | Multiply, float/exact divide, floor divide, remainder                                                    |
|    13 | `as T`                                                                            | Postfix type cast, left-associative       | Binds tighter than `*`/`+`, looser than unary `-` (`-2 as double` = `(-2) as double`)                    |
|    14 | `-`, `~`                                                                          | Prefix unary                              | Arithmetic negation, bitwise NOT                                                                         |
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
fnExpr      ::= 'fn' ('of' typeParams)? effectPrefix? '(' fnParams? ')' (':' NL* type)? NL* '->' NL* block
overload    ::= 'overload' '(' NL* (expr (',' NL* expr)* ','?)? NL* ')'
initExpr    ::= 'private'? 'init' effectPrefix? ('(' fnParams? ')' '->' NL* block | block)

classExpr   ::= ('class' | 'record') ('of' typeParams)? '(' classParams? ')'
                ('implements' NL* typeList)? whereClause? NL* block?
                (NL* 'static' NL* block)?
ifaceExpr   ::= 'sealed'? 'interface' ('of' typeParams)? ('extends' NL* typeList)? whereClause? NL* block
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
