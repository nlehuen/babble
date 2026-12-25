grammar Babble;

// Zero @parser::members. Zero @lexer::members. Zero semantic predicates. Single bracket type: ().

file: sep? expression (sep expression)* sep? EOF;

// Statements are separated by newlines or semicolons.
// Newlines are ignored only after tokens that require a continuation
// (operators, commas, '=', '->', 'then', 'do', ...), never between an
// expression and a following '(': that would be ambiguous with a call.
sep: (';' | NL)+;

coreCollectionKeyword: LIST | SET | SORTEDSET | MAP | SORTEDMAP | ENTRY | ARRAY | TUPLE | TENSOR;

coreScalarKeyword: BYTE | SHORT | INT_KW | LONG_KW | FLOAT16_KW | BFLOAT16_KW | FLOAT_KW | DOUBLE_KW | BOOL_KW | CHAR_KW | STRING_KW;

coreTypeKeyword: coreScalarKeyword | coreCollectionKeyword | RANGE_KW | EXCEPTION | ANY | VOID;

// Contextual identifier: 'io' is allowed wherever an identifier is expected (BIP051-D13),
// while remaining an effect keyword after 'fn', 'init', and 'axiom ...: fn'.
ident: ID | IO;

receiverCap: (CONST | MUT) (BORROWED | SHARED)?
           | BORROWED
           | SHARED
           ;

purityMod: PURE | VOLATILE | IO;

algebraicMod: IDEMPOTENT | COMMUTATIVE | ASSOCIATIVE | MONOTONE | INJECTIVE;

effectModifier: PURE | VOLATILE | IO | CONST | MUT | BORROWED | SHARED | NOTHROW | THREADSAFE
              | algebraicMod;

memberName: ID | coreTypeKeyword | effectModifier | AXIOM | RECORD | ENUM | OF | UNIQUE | IN | BREAK | CONTINUE | CALLING | TYPE | OVERLOAD | AND | OR | NOT | FOREVER | LITERALLY | PARALLEL | TRY | CATCH | FINALLY | THROW | VAR | DO | MATCH | CASE | INIT | IF | THEN | ELSE | OTHERWISE | WHILE | FOR | DEF | RETURN | CLASS | INTERFACE | IMPLEMENTS | EXTENDS | WHERE | IS | AS | THIS | SUPER | PRIVATE | STATIC | EXPORT | FN | NULL | BOOLEAN | RECURSE;

effectPrefix
    : AXIOM receiverCap? purityMod? NOTHROW? THREADSAFE? algebraicMod* callingClause?
    | receiverCap purityMod? NOTHROW? THREADSAFE? algebraicMod* callingClause?
    | purityMod NOTHROW? THREADSAFE? algebraicMod* callingClause?
    | NOTHROW THREADSAFE? algebraicMod* callingClause?
    | THREADSAFE algebraicMod* callingClause?
    | algebraicMod+ callingClause?
    | callingClause
    ;

callingClause: CALLING (ident | '(' NL* ident (NL* ',' NL* ident)* (NL* ',')? NL* ')');

axiomTarget: (ident | coreScalarKeyword) ('.' memberName)*;

axiomEffectWord: effectModifier | UNIQUE | ELLIPSIS | ID;

axiomEffectPrefix: axiomEffectWord+ callingClause?
                 | callingClause;

axiomType: FN (OF typeParameters)? axiomEffectPrefix? fnTypeParameters? (':' type)?
         | CLASS classWords+=ID* ( NL* '(' instanceMembers=axiomMembers ')' (NL* STATIC NL* '(' staticMembers=axiomMembers ')')?
                                 | NL* STATIC NL* '(' staticMembers=axiomMembers ')' )
         | axiomValueType;

axiomValueType: capPrefix? axiomIntersectionType ('|' NL* capPrefix? intersectionType)*;

axiomIntersectionType: axiomValueHead ('&' NL* capPrefix? nullableType)*;

axiomValueHead: simpleType
              | '(' NL* type NL* ')' nullMod=('?' | '!')?
              | OVERLOAD '(' NL* type (NL* ',' NL* type)* (NL* ',')? NL* ')'
              | NULL
              ;

axiomMembers: sep? (axiomMember (sep axiomMember)* sep?)?;

axiomMember: DEF (memberName | '*') ':' axiomType;

expression:
          (EXPORT | PRIVATE)? ( DEF name=memberName (OF typeParameters)?
                              | VAR name=memberName ) (':' type)?
                     ('=' NL* value=expression)?                                # defExpression
          | DEF defDestructurePattern '=' NL* value=expression                  # defDestructureExpression
          | PRIVATE? INIT effectPrefix? (fnParameters '->')? NL* initBlock=block   # initExpression
          | EXPORT? AXIOM target=axiomTarget (OF typeParameters)? ':' axiomType   # axiomExpression
          | TYPE NL* aliased=type                                               # typeAliasExpression
          | RETURN expression?                                                  # returnExpression
          | BREAK expression?                                                   # breakExpression
          | CONTINUE                                                            # continueExpression
          | THROW expression                                                    # throwExpression
          | assignOrExpr                                                        # valueExpression
          ;

// Value, boolean-or, and assignment expressions separated from declarations/control statements
// so defExpression's optional ('=' value=expression)? cannot conflict with assignExpression
// or booleanOrOp in ANTLR4's left-recursion transform.
assignOrExpr:
          nonOrExpr                                                             # plainNonOrExpr
          | left=assignOrExpr op=OR NL* right=assignOrExpr                      # booleanOrOp
          // Compound assignment: "x += v" is "x = x + v" (and -=, *=, /=, //=, %=, &=, |=, ^=, <<=, >>=, >>>=),
          // with the target's receiver evaluated once.
          | <assoc=right> lhs=assignOrExpr op=('=' | '+=' | '-=' | '*=' | '/=' | FLOOR_DIV_ASSIGN
                         | REM_ASSIGN | AMP_ASSIGN | PIPE_ASSIGN | CARET_ASSIGN
                         | SHL_ASSIGN | SHR_ASSIGN | USHR_ASSIGN) NL* value=assignOrExpr # assignExpression
          ;

// Expressions that cannot contain an unparenthesized boolean 'or', so match OR-patterns
// ("case 1 or 2 then (...)") stay unambiguous in pure SLL (BIP069-D4).
nonOrExpr:
          ifExpr                                                                # ifExpression
          | MATCH NL* scrutinee=expression
            (NL* caseClause)+
            (NL* elseClause)?                                                   # matchExpression
          | WHILE test=expression DO NL* whileBlock=block                       # whileExpression
          | FOR name=ident (':' type)? IN NL* iterable=expression DO NL* forBlock=block # forExpression
          // "forever (...)" acknowledges a block that never ends (a loop or a recursion
          // without an exit, BIP024): its value is the block's.
          | FOREVER NL* block                                                   # foreverExpression
          // "literally (...)" keeps its block at its -O0 HIR under -O1/-O2 and makes its value
          // opaque to the optimizer (BIP048).
          | LITERALLY NL* block                                                 # literallyExpression
          // Structured K-way fork-join parallelism (BIP043-D4).
          | PARALLEL NL* parallelBlock=block (NL* THEN NL* joinBlock=block)?    # parallelExpression
          | TRY NL* tryBlock=block
            ( (NL* catchClause)+ (NL* FINALLY NL* finallyBlock=block)?
            | NL* FINALLY NL* finallyBlock=block
            )                                                                   # tryExpression
          | (CLASS | RECORD) classParameters (IMPLEMENTS NL* typeList)? (NL* whereClause)? classBlock=block?
                (NL* STATIC NL* staticBlock=block)?                             # classExpression
          | INTERFACE (EXTENDS NL* typeList)? (NL* whereClause)? NL* interfaceBlock=block
                (NL* STATIC NL* staticBlock=block)?                             # interfaceExpression
          | ENUM (OF NL* valueType=type)? (IMPLEMENTS NL* typeList)? NL* enumBlock=block
                (NL* STATIC NL* staticBlock=block)?                             # enumExpression
          | FN (OF typeParameters)? effectPrefix? fnParameters (':' type)? '->' NL* functionBlock=block # functionLiteral
          | OVERLOAD '(' NL* expression (NL* ',' NL* expression)* (NL* ',')? NL* ')' # overloadExpression
          | THIS                                                                # thisExpression
          | SUPER ('(' NL* qualifier=type NL* ')')?                             # superExpression
          // A newline may come before the dot: a chain of calls can go on the next lines.
          | nonOrExpr NL* ('.' | safe='?.') memberName                          # selector
          | ident                                                               # selector
          | nonOrExpr '!'                                                       # nonNullAssertion
          | coreCollectionKeyword                                               # coreCollection
          | coreScalarKeyword                                                   # coreScalarRef
          | EXCEPTION                                                           # coreExceptionRef
          | nonOrExpr OF typeArguments                                          # typeApply
          | nonOrExpr callParameters                                            # call
          | block                                                               # blockExpression
          // Unary minus and bitwise complement bind tighter than any binary operator: "-a * b" is
          // "(-a) * b", "~a & b" is "(~a) & b". A newline before them separates statements.
          | '-' operand=nonOrExpr                                               # negate
          | '~' operand=nonOrExpr                                               # bitNot
          | left=nonOrExpr AS NL* right=type                                    # asExpression
          | left=nonOrExpr op=('*' | '/' | FLOOR_DIV | '%') NL* right=nonOrExpr # binaryOp
          | left=nonOrExpr op=('+' | '-') NL* right=nonOrExpr                   # binaryOp
          | left=nonOrExpr op=(SHL | SHR | USHR) NL* right=nonOrExpr            # binaryOp
          | left=nonOrExpr op='&' NL* right=nonOrExpr                           # binaryOp
          | left=nonOrExpr op='^' NL* right=nonOrExpr                           # binaryOp
          | left=nonOrExpr op='|' NL* right=nonOrExpr                           # binaryOp
          // Null-coalescing: evaluates 'left' once; if null, short-circuits to 'right' (BIP081).
          | <assoc=right> left=nonOrExpr NL* OTHERWISE NL* right=nonOrExpr      # nullCoalesce
          | left=nonOrExpr op=(RANGE | RANGE_EXCL) NL* right=nonOrExpr          # rangeExpression
          | left=nonOrExpr IS NL* right=type                                    # isExpression
          // Membership: "x in c" is "match x case in c then (true) else (false)", "x not in c"
          // its negation (BIP038).
          | left=nonOrExpr negated=NOT? IN NL* right=nonOrExpr                  # inExpression
          | left=nonOrExpr op=('<' | '<=' | '==' | NEQ
                       | '>=' | '>') NL* right=nonOrExpr                        # binaryOp
          | NOT nonOrExpr                                                       # booleanNot
          | left=nonOrExpr op=AND NL* right=nonOrExpr                           # booleanAndOp
          | NULL                                                                # null
          | BOOLEAN                                                             # boolean
          | RECURSE                                                             # recurse
          | LONG_LIT                                                            # longLiteral
          | INT                                                                 # integer
          | FLOAT16_LIT                                                         # float16Literal
          | BFLOAT16_LIT                                                        # bfloat16Literal
          | FLOAT_LIT                                                           # floatLiteral
          | DOUBLE_LIT                                                          # double
          | CHAR_LIT                                                            # charLiteral
          | (STRING | MULTILINE_STRING | RAW_STRING | RAW_MULTILINE_STRING)     # string
          ;

catchClause: CATCH (NL* name=ident)? (':' type)? NL* catchBlock=block;

caseClause: CASE NL* pattern (NL* IF NL* guard=expression)? NL* THEN NL* armBlock=block;

elseClause: ELSE (NL* DEF name=ident)? NL* elseBlock=block;

pattern: atomicPattern (OR NL* atomicPattern)*;

atomicPattern
    : DEF name=ident (':' type patternArgs?)?                   # bindingPattern
    | IS NL* type patternArgs?                                  # typeOrDestructurePattern
    | op=('<' | '<=' | '>' | '>=' | '==' | NEQ) NL* rhs=nonOrExpr # relationalPattern
    | IN NL* container=nonOrExpr                                # membershipPattern
    | expr=nonOrExpr                                            # valuePattern
    ;

patternArgs
    : '(' NL* ')'
    | '(' NL* patternArg (NL* ',' NL* patternArg)* (NL* ',' NL* restPattern)? (NL* ',')? NL* ')'
    | '(' NL* restPattern (NL* ',')? NL* ')'
    ;

patternArg: (memberName ':')? pattern;

restPattern: ELLIPSIS (DEF name=ident)?;

// Irrefutable def-level tuple & record destructuring patterns (BIP077-D3, pure SLL).
defDestructurePattern
    : '(' NL* defTupleElem (NL* ',' NL* defTupleElem)* (NL* ',')? NL* ')'       # defTuplePattern
    | target=ident ('.' memberName)* '(' NL* defRecordArg (NL* ',' NL* defRecordArg)*
          (NL* ',' NL* rest=ELLIPSIS)? (NL* ',')? NL* ')'                       # defRecordPattern
    ;

defTupleElem
    : defDestructurePattern                                                     # defTupleNested
    | name=ident (':' type)?                                                    # defTupleBind
    ;

defRecordArg
    : field=memberName ':' NL* defRecordElem                                    # defNamedRecordArg
    | defRecordElem                                                             # defPositionalRecordArg
    ;

defRecordElem
    : defDestructurePattern                                                     # defRecordNested
    | name=ident                                                                # defRecordBind
    ;

ifExpr: IF test=expression THEN NL* thenBlock=block
        (NL* ELSE NL* (elseIf=ifExpr | elseBlock=block))?;

block: '(' sep? ')'
     | '(' sep? expression (sep expression)* sep? ')';

classParameters: '(' NL* classParam (NL* ',' NL* classParam)*
                     (NL* ',' (NL* kwSep=ELLIPSIS ((NL* ',' NL* kwParam+=classParam)+ (NL* ',')?)?)?)? NL* ')'
               | '(' NL* kwSep=ELLIPSIS ((NL* ',' NL* kwParam+=classParam)+ (NL* ',')?)? NL* ')'
               | '(' NL* ')';

classParam: PRIVATE? (DEF | VAR)? ident (':' type)? ('=' NL* defaultValue=expression)?;

fnParameters: '(' NL* fnParam (NL* ',' NL* fnParam)*
                  (NL* ',' (NL* kwSep=ELLIPSIS ((NL* ',' NL* kwParam+=fnParam)+ (NL* ',')?)?)?)? NL* ')'
            | '(' NL* kwSep=ELLIPSIS ((NL* ',' NL* kwParam+=fnParam)+ (NL* ',')?)? NL* ')'
            | '(' NL* ')';

fnParam: VAR? ident (':' type rest=(ELLIPSIS | Q_ELLIPSIS)?)? ('=' NL* defaultValue=expression)?;

fnTypeParameters: '(' NL* fnTypeParam (NL* ',' NL* fnTypeParam)*
                      (NL* ',' (NL* kwSep=ELLIPSIS ((NL* ',' NL* kwParam+=fnTypeParam)+ (NL* ',')?)?)?)? NL* ')'
                | '(' NL* kwSep=ELLIPSIS ((NL* ',' NL* kwParam+=fnTypeParam)+ (NL* ',')?)? NL* ')'
                | '(' NL* ')';

fnTypeParam: (ident ':')? type rest=(ELLIPSIS | Q_ELLIPSIS)? ('=' NL* optional=ELLIPSIS)?;

capPrefix: (CONST | MUT) (UNIQUE | BORROWED | SHARED)?
         | UNIQUE
         | BORROWED
         | SHARED
         ;

typeParameters: ID
              | '(' NL* typeParam (NL* ',' NL* typeParam)* (NL* ',')? NL* ')';

typeParam: ID rest=ELLIPSIS? (':' type ('==' NL* dimExpr)?)?  # namedTypeParam
         | dimExpr '==' NL* dimExpr                           # dimConstraintParam
         ;

typeArg: label=ID ':' NL* dimExpr                             # labeledDimArg
       | name=ID '=' NL* dimExpr                              # namedDimRefinementArg
       | dimExprNonType                                       # dimExprArg
       | type pack=ELLIPSIS?                                  # typeOrDimRefArg
       ;

typeArguments: '(' NL* (typeArg (NL* ',' NL* typeArg)* (NL* ',')?)? NL* ')'
             | capPrefix? nonParenNullableType
             | INT
             ;

whereClause: WHERE NL* (dimConstraint | '(' NL* dimConstraint (NL* ',' NL* dimConstraint)* (NL* ',')? NL* ')');

dimConstraint: dimExpr '==' NL* dimExpr;

dimPath: (THIS | ID) ('.' memberName)*;

dimExpr: dimMul (op=('+' | '-') NL* dimMul)*;
dimMul:  dimAtom (op=('*' | '/') NL* dimAtom)*;
dimAtom: INT
       | dimPath
       | '(' NL* dimExpr NL* ')'
       ;

dimExprNonType: dimMulNonType (op=('+' | '-') NL* dimMul)*
              | dimAtomId (op=('+' | '-') NL* dimMul)+
              ;

dimMulNonType:  dimAtomNonType (op=('*' | '/') NL* dimAtom)*
              | dimAtomId (op=('*' | '/') NL* dimAtom)+
              ;

dimAtomNonType: INT
              | THIS ('.' memberName)+
              | '(' NL* dimExprNonType NL* ')'
              ;

dimAtomId:      dimPath
              | '(' NL* dimAtomId NL* ')'
              ;

callParameters: '(' NL* callParameter (NL* ',' NL* callParameter)* (NL* ',')? NL* ')'
              | '(' NL* ')';

callParameter: (memberName ':')? spread=ELLIPSIS? expression;

typeList: type (NL* ',' NL* type)*;

// '&' (intersection, BIP022) binds tighter than '|' (union, BIP069-D5).
type: capPrefix? unionType;

unionType: intersectionType ('|' NL* capPrefix? intersectionType)*;

intersectionType: nullableType ('&' NL* capPrefix? nullableType)*;

nullableType: nonParenNullableType                                                    # nonParenType
            | '(' NL* type NL* ')' nullMod=('?' | '!')?                               # parenType
            ;

nonParenNullableType: simpleType                                                      # nonParenSimple
                    | FN (OF typeParameters)? effectPrefix? fnTypeParameters (':' type)? # functionType
                    | OVERLOAD '(' NL* type (NL* ',' NL* type)* (NL* ',')? NL* ')'    # overloadType
                    | NULL                                                            # nullType
                    ;

simpleType
    : scalar=coreScalarKeyword scalarBounds? nullMod=('?' | '!')? (OF typeArguments)?
    | typeName nullMod=('?' | '!')? (OF typeArguments)?
    ;

typeName: coreCollectionKeyword
        | RANGE_KW
        | EXCEPTION
        | ANY
        | VOID
        | ident ('.' memberName)*
        ;

scalarBounds: '(' NL* scalarConstraint (NL* ',' NL* scalarConstraint)* (NL* ',')? NL* ')';

scalarConstraint
    : NEQ NL* lo=constScalarLit (rangeOp=(RANGE | RANGE_EXCL) NL* hi=constScalarLit)?
    | op=('<' | '<=' | '>' | '>=' | '==') NL* bound=constScalarLit
    | lo=constScalarLit rangeOp=(RANGE | RANGE_EXCL) NL* hi=constScalarLit
    ;

constScalarLit
    : '-'? (INT | LONG_LIT)
    | CHAR_LIT
    ;

// Tokens
fragment DEC_DIGITS: [0-9] ([0-9_]* [0-9])?;
fragment HEX_DIGITS: [0-9a-fA-F] ([0-9a-fA-F_]* [0-9a-fA-F])?;
fragment BIN_DIGITS: [01] ([01_]* [01])?;
fragment OCT_DIGITS: [0-7] ([0-7_]* [0-7])?;
fragment DEC_EXP: [eE] [+-]? DEC_DIGITS;
fragment BIN_EXP: [pP] [+-]? DEC_DIGITS;
fragment ESC_SEQ
    : '\\' ( [btnfr"'\\0]
           | 'x' [0-9a-fA-F] [0-9a-fA-F]
           | 'u' [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F]
           | 'u{' [0-9a-fA-F]* '}'
           )
    ;

LONG_LIT
    : ( '0' [xX] HEX_DIGITS
      | '0' [bB] BIN_DIGITS
      | '0' [oO] OCT_DIGITS
      | DEC_DIGITS
      ) 'L'
    ;
FLOAT16_LIT
    : ( DEC_DIGITS '.' DEC_DIGITS DEC_EXP?
      | DEC_DIGITS DEC_EXP?
      | '0' [xX] HEX_DIGITS ('.' HEX_DIGITS)? BIN_EXP
      ) [fF] '16'
    ;
BFLOAT16_LIT
    : ( DEC_DIGITS '.' DEC_DIGITS DEC_EXP?
      | DEC_DIGITS DEC_EXP?
      | '0' [xX] HEX_DIGITS ('.' HEX_DIGITS)? BIN_EXP
      ) [bB] [fF] '16'
    ;
FLOAT_LIT
    : ( DEC_DIGITS '.' DEC_DIGITS DEC_EXP?
      | DEC_DIGITS DEC_EXP?
      | '0' [xX] HEX_DIGITS ('.' HEX_DIGITS)? BIN_EXP
      ) [fF]
    ;
DOUBLE_LIT
    : DEC_DIGITS '.' DEC_DIGITS DEC_EXP? [dD]?
    | DEC_DIGITS DEC_EXP [dD]?
    | DEC_DIGITS [dD]
    | '0' [xX] HEX_DIGITS ('.' HEX_DIGITS)? BIN_EXP [dD]?
    ;
INT
    : '0' [xX] HEX_DIGITS
    | '0' [bB] BIN_DIGITS
    | '0' [oO] OCT_DIGITS
    | DEC_DIGITS
    ;
CHAR_LIT: '\'' ( ~['\\\r\n] | ESC_SEQ ) '\'';
STRING: '"' ( ~[\\"\r\n] | ESC_SEQ )* '"';
RAW_STRING: 'r"' ~["\r\n]* '"';
MULTILINE_STRING
    : '"""'
      ( ~[\\"]
      | '"' ( ~[\\"] | '\\' . )
      | '""' ( ~[\\"] | '\\' . )
      | '\\' .
      )*
      '"""'
    ;
RAW_MULTILINE_STRING
    : 'r"""'
      ( ~["]
      | '"' ~["]
      | '""' ~["]
      )*
      '"""'
    ;
UNTERMINATED_MULTILINE_STRING
    : '"""'
      ( ~[\\"]
      | '"' ( ~[\\"] | '\\' . )
      | '""' ( ~[\\"] | '\\' . )
      | '\\' .
      )*
      ( '""' '\\'? | '"' '\\'? | '\\' )?
    ;
UNTERMINATED_RAW_MULTILINE_STRING
    : 'r"""'
      ( ~["]
      | '"' ~["]
      | '""' ~["]
      )*
      ( '""' | '"' )?
    ;
PLUS: '+';
MINUS: '-';
MUL: '*';
FLOOR_DIV_ASSIGN: '//=';
FLOOR_DIV: '//';
DIV: '/';
REM_ASSIGN: '%=';
REM: '%';
USHR_ASSIGN: '>>>=';
SHL_ASSIGN: '<<=';
SHR_ASSIGN: '>>=';
USHR: '>>>';
SHL: '<<';
SHR: '>>';
LT: '<';
LTE: '<=';
EQ: '==';
NEQ: '!=';
GTE: '>=';
GT: '>';
BANG: '!';
COLON: ':';
SEMICOLON: ';';
ASSIGN: '=';
PLUS_ASSIGN: '+=';
MINUS_ASSIGN: '-=';
MUL_ASSIGN: '*=';
DIV_ASSIGN: '/=';
AMP_ASSIGN: '&=';
PIPE_ASSIGN: '|=';
CARET_ASSIGN: '^=';
Q_ELLIPSIS: '?...';
ELLIPSIS: '...';
RANGE_EXCL: '..<';
RANGE: '..';
DOT: '.';
SAFE_DOT: '?.';
ARROW: '->';
PIPE: '|';
AMP: '&';
CARET: '^';
TILDE: '~';
QUESTION: '?';
LPAREN: '(';
RPAREN: ')';
COMMA: ',';
IF: 'if';
MATCH: 'match';
CASE: 'case';
THEN: 'then';
DO: 'do';
ELSE: 'else';
OTHERWISE: 'otherwise';
DEF: 'def';
VAR: 'var';
RETURN: 'return';
FOREVER: 'forever';
LITERALLY: 'literally';
PARALLEL: 'parallel';
BREAK: 'break';
CONTINUE: 'continue';
TRY: 'try';
CATCH: 'catch';
FINALLY: 'finally';
THROW: 'throw';
WHILE: 'while';
FOR: 'for';
IN: 'in';
AND: 'and';
OR: 'or';
NULL: 'null';
NOT: 'not';
BOOLEAN: 'true' | 'false';
RECURSE: 'recurse';
CLASS: 'class';
RECORD: 'record';
ENUM: 'enum';
INIT: 'init';
TYPE: 'type';
INTERFACE: 'interface';
IMPLEMENTS: 'implements';
EXTENDS: 'extends';
WHERE: 'where';
IS: 'is';
AS: 'as';
THIS: 'this';
SUPER: 'super';
PRIVATE: 'private';
STATIC: 'static';
EXPORT: 'export';
FN: 'fn';
OVERLOAD: 'overload';
OF: 'of';
CALLING: 'calling';
AXIOM: 'axiom';
PURE: 'pure';
VOLATILE: 'volatile';
IO: 'io';
CONST: 'const';
MUT: 'mut';
BORROWED: 'borrowed';
SHARED: 'shared';
UNIQUE: 'unique';
NOTHROW: 'nothrow';
THREADSAFE: 'threadsafe';
IDEMPOTENT: 'idempotent';
COMMUTATIVE: 'commutative';
ASSOCIATIVE: 'associative';
MONOTONE: 'monotone';
INJECTIVE: 'injective';
BYTE: 'byte';
SHORT: 'short';
INT_KW: 'int';
LONG_KW: 'long';
FLOAT16_KW: 'float16';
BFLOAT16_KW: 'bfloat16';
FLOAT_KW: 'float';
DOUBLE_KW: 'double';
BOOL_KW: 'bool';
CHAR_KW: 'char';
STRING_KW: 'string';
LIST: 'list';
SET: 'set';
SORTEDSET: 'sortedset';
MAP: 'map';
SORTEDMAP: 'sortedmap';
ENTRY: 'entry';
ARRAY: 'array';
TUPLE: 'tuple';
TENSOR: 'tensor';
RANGE_KW: 'range';
EXCEPTION: 'exception';
ANY: 'any';
VOID: 'void';
ID: [_a-zA-Z] [_a-zA-Z0-9]*;
// Comments are kept, on the hidden channel: the parser does not see them, the formatter does.
MULTILINECOMMENT: '#(' .*? '#)' -> channel(HIDDEN);
UNTERMINATED_MULTILINECOMMENT: '#(' ( ~[#] | '#' ~[)] )* '#'?;
COMMENT: '#' ( ~[\r\n(] ~[\r\n]* )? -> channel(HIDDEN);
NL: '\r'? '\n';
WS: [ \t]+ -> skip;
