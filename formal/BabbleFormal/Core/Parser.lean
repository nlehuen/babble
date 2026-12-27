/-
  BabbleFormal.Core.Parser
  A total recursive-descent parser for Babble Core (`BIP046-P3`), following the precedence,
  associativity and newline rules of `Babble.g4`:

  * statements are separated by `;` or newlines; a newline may follow an operator, `,`, `=`,
    `->`, `then`, `else`, `in`, `(`, and may precede `else`, `catch`, `finally` and `)`;
  * `nonOrExpr` binary operators, tightest first: range (`..`, `..<`), `* / // mod`, `+ -`,
    `<< >> >>>`, `in`/`not in`, comparisons, `&`, `^`; prefix `-` and `~` bind tighter than all of
    them, prefix `not` looser;
  * then `|`, `and`, `or`, and right-associative (compound) assignment;
  * `return`, `break`, `throw` take a whole expression.

  Each block records the names its own statements declare (`def`/`var`), which the evaluator
  hoists, as `BlockScopes` does. Recursion is bounded by an explicit fuel (proportional to the
  token count) so that the parser is a total function.
-/
import BabbleFormal.Core.Syntax
import BabbleFormal.Core.Lexer
import BabbleFormal.Core.Double

namespace BabbleFormal.Core

structure PState where
  pos : Nat := 0
  /-- Names declared so far in each enclosing scope, innermost first. -/
  scopes : List (Array String) := [#[]]

abbrev P := ReaderT (Array Token) (StateT PState (Except String))

namespace Parse

def peekAt (k : Nat) : P Token := do
  let ts ← read
  let i := (← get).pos + k
  pure (ts[i]?.getD (ts.back?.getD default))

def peek : P Token := peekAt 0

def advance : P Token := do
  let t ← peek
  modify fun s => { s with pos := s.pos + 1 }
  pure t

def fail (msg : String) : P α := do
  let t ← peek
  throw s!"{t.line}:{t.col + 1}: {msg}"

def unsupported (what : String) : P α := fail s!"unsupported in Babble Core: {what}"

def isOp (t : Token) (o : String) : Bool := t.kind == .op && t.text == o
def isKw (t : Token) (k : String) : Bool := t.kind == .kw && t.text == k

def atOp (o : String) : P Bool := return isOp (← peek) o
def atKw (k : String) : P Bool := return isKw (← peek) k

def expectOp (o : String) : P Unit := do
  if ← atOp o then discard advance else fail s!"expected '{o}' but found '{(← peek).text}'"

def expectKw (k : String) : P Unit := do
  if ← atKw k then discard advance else fail s!"expected '{k}' but found '{(← peek).text}'"

/-- Skip `NL*`. -/
def skipNL : P Unit := do
  let ts ← read
  let s ← get
  let mut i := s.pos
  for _ in [0:ts.size] do
    match ts[i]? with
    | some t => if t.kind == .nl then i := i + 1 else break
    | none => break
  set { s with pos := i }

/-- The first token after `NL*`, without consuming anything. -/
def peekPastNL : P Token := do
  let s ← get
  skipNL
  let t ← peek
  set s
  pure t

/-- Skip a separator `(';' | NL)+`; returns whether there was one. -/
def skipSep : P Bool := do
  let ts ← read
  let s ← get
  let mut i := s.pos
  for _ in [0:ts.size] do
    match ts[i]? with
    | some t => if t.kind == .nl || isOp t ";" then i := i + 1 else break
    | none => break
  set { s with pos := i }
  pure (i != s.pos)

/-- `getText()` of the tokens in `[start, stop)`. -/
def textBetween (start stop : Nat) : P String := do
  let ts ← read
  pure (String.join ((ts.extract start stop).toList.map (·.text)))

def pushScope : P Unit := modify fun s => { s with scopes := #[] :: s.scopes }

def popScope : P (List String) := do
  let s ← get
  match s.scopes with
  | top :: rest => set { s with scopes := rest }; pure top.toList
  | [] => pure []

def declare (name : String) : P Unit :=
  if name == "_" then pure ()
  else modify fun s => match s.scopes with
    | top :: rest => { s with scopes := (if top.contains name then top else top.push name) :: rest }
    | [] => s

def isDeclared (name : String) : P Bool := do
  let s ← get
  pure (s.scopes.any (·.contains name))

def builtinExprNames : List String :=
  ["list", "set", "sortedset", "map", "sortedmap", "entry", "array", "tuple", "tensor", "range"]

/-- Words allowed after `fn` before its parameters (`effectPrefix`). -/
def effectWords : List String :=
  ["pure", "volatile", "io", "const", "mut", "borrowed", "shared", "nothrow", "threadsafe",
   "idempotent", "commutative", "associative", "monotone", "injective", "axiom"]

/-- The binary operator at the current token, with its precedence (higher binds tighter) and the
number of tokens it spans. `in` and `not in` are encoded as `none` operators (`BIP069-D7`). -/
def binOpAt : P (Option (Option BinOp × Bool × Nat × Nat)) := do
  let t ← peek
  if t.kind == .op then
    return match t.text with
      | "*" => some (some .mul, false, 8, 1)
      | "/" => some (some .div, false, 8, 1)
      | "//" => some (some .floorDiv, false, 8, 1)
      | "%" => some (some .mod, false, 8, 1)
      | "+" => some (some .add, false, 7, 1)
      | "-" => some (some .sub, false, 7, 1)
      | "<<" => some (some .shl, false, 6, 1)
      | ">>" => some (some .shr, false, 6, 1)
      | ">>>" => some (some .ushr, false, 6, 1)
      | "&" => some (some .bitAnd, false, 5, 1)
      | "^" => some (some .bitXor, false, 4, 1)
      | "|" => some (some .bitOr, false, 3, 1)
      | "<" => some (some .lt, false, 0, 1)
      | "<=" => some (some .le, false, 0, 1)
      | "==" => some (some .eq, false, 0, 1)
      | "!=" => some (some .ne, false, 0, 1)
      | ">=" => some (some .ge, false, 0, 1)
      | ">" => some (some .gt, false, 0, 1)
      | _ => none
  else if isKw t "in" then return some (none, false, 0, 1)
  else if isKw t "not" && isKw (← peekAt 1) "in" then return some (none, true, 0, 2)
  else return none

/-- Compound assignment operators. -/
def compoundOp (o : String) : Option (Option BinOp) :=
  match o with
  | "=" => some none
  | "+=" => some (some .add)
  | "-=" => some (some .sub)
  | "*=" => some (some .mul)
  | "/=" => some (some .div)
  | "//=" => some (some .floorDiv)
  | "%=" => some (some .mod)
  | "&=" => some (some .bitAnd)
  | "|=" => some (some .bitOr)
  | "^=" => some (some .bitXor)
  | "<<=" => some (some .shl)
  | ">>=" => some (some .shr)
  | ">>>=" => some (some .ushr)
  | _ => none

/-- Skip a balanced `( ... )` group (types the evaluator does not need). -/
def skipParens : P Unit := do
  expectOp "("
  let ts ← read
  let mut depth := 1
  for _ in [0:ts.size] do
    if depth == 0 then break
    let t ← advance
    if t.kind == .eof then fail "unbalanced parentheses"
    if isOp t "(" then depth := depth + 1
    else if isOp t ")" then depth := depth - 1

/-- Skip a canonical ordered `effectPrefix` (`BIP069-D2`). -/
def skipEffectPrefix : P Unit := do
  if ← atKw "axiom" then discard advance
  if (← atKw "const") || (← atKw "mut") then
    discard advance
    if (← atKw "borrowed") || (← atKw "shared") then discard advance
  else if (← atKw "borrowed") || (← atKw "shared") then
    discard advance
  if (← atKw "pure") || (← atKw "volatile") || (← atKw "io") then discard advance
  if ← atKw "nothrow" then discard advance
  if ← atKw "threadsafe" then discard advance
  for _ in [0:(← read).size] do
    let t ← peek
    if ["idempotent", "commutative", "associative", "monotone", "injective"].any (isKw t ·) then
      discard advance
    else break
  if ← atKw "calling" then
    discard advance
    if ← atOp "(" then skipParens else discard advance

/-- Whether `(` starts a `scalarBounds` constraint list (`BIP047-I6`), not call arguments such as
`Box of int (10)`. -/
def startsScalarBounds : P Bool := do
  let saved ← get
  let ok ←
    if !(← atOp "(") then pure false
    else do
      discard advance; skipNL
      let t ← peek
      if ["<", "<=", ">", ">=", "==", "!="].any (isOp t ·) then pure true
      else
        if isOp t "-" then discard advance
        let lit ← peek
        if lit.kind == .int || lit.kind == .long then
          discard advance; skipNL
          let r ← peek
          pure (isOp r ".." || isOp r "..<")
        else pure false
  set saved
  pure ok

def tyOfName (name : String) : P Ty :=
  match name with
  | "int" => pure .int
  | "long" => pure .long
  | "double" => pure .double
  | "bool" => pure .bool
  | "string" => pure .string
  | "exception" => pure .exception
  | "void" => pure (.other "null")
  | "byte" | "short" | "float16" | "bfloat16" | "float" | "char" | "tensor" | "dim" =>
    unsupported s!"type {name}"
  | n => pure (.other n)

/-- Decode an integer or long literal (`0x`, `0b`, `0o` two's-complement bit pattern or signed
decimal, with `_` separators; `BIP069-D8`). -/
def parseIntToken (s : String) (isLong negated : Bool) : P Int := do
  let cs := s.toList.filter (fun c => c != '_' && c != 'L' && c != 'l')
  let digitVal := fun (c : Char) =>
    if c.isDigit then c.toNat - '0'.toNat
    else if 'a' ≤ c && c ≤ 'f' then c.toNat - 'a'.toNat + 10
    else if 'A' ≤ c && c ≤ 'F' then c.toNat - 'A'.toNat + 10
    else 0
  let (radix, body) := match cs with
    | '0' :: 'x' :: rest | '0' :: 'X' :: rest => (16, rest)
    | '0' :: 'b' :: rest | '0' :: 'B' :: rest => (2, rest)
    | '0' :: 'o' :: rest | '0' :: 'O' :: rest => (8, rest)
    | _ => (10, cs)
  let mag : Nat := body.foldl (fun acc c => acc * radix + digitVal c) 0
  if radix == 10 then
    pure (if negated then -(mag : Int) else (mag : Int))
  else if !isLong then
    if mag > 0xFFFFFFFF then fail s!"Integer out of range: {if negated then "-" else ""}{s}"
    let signed32 : Int := if mag ≥ 0x80000000 then (mag : Int) - 0x100000000 else (mag : Int)
    let raw := if negated then -signed32 else signed32
    pure (if raw == 0x80000000 then -0x80000000 else raw)
  else
    if mag > 0xFFFFFFFFFFFFFFFF then fail s!"Out of long range: {if negated then "-" else ""}{s}"
    let signed64 : Int :=
      if mag ≥ 0x8000000000000000 then (mag : Int) - 0x10000000000000000 else (mag : Int)
    let raw := if negated then -signed64 else signed64
    pure (if raw == 0x8000000000000000 then -0x8000000000000000 else raw)

mutual

/-- `type`: only a bare scalar keyword (optionally nullable) is significant. -/
def parseType : Nat → P Ty
  | 0 => fail "type nested too deeply"
  | f + 1 => do
    -- capPrefix
    for _ in [0:3] do
      let t ← peek
      if ["const", "mut", "unique", "borrowed", "shared"].any (isKw t ·) then discard advance
    let first ← parseNullableType f
    let mut union := false
    for _ in [0:(← read).size] do
      let t ← peek
      if isOp t "|" || isOp t "&" then
        discard advance; skipNL
        for _ in [0:3] do
          let t ← peek
          if ["const", "mut", "unique", "borrowed", "shared"].any (isKw t ·) then discard advance
        discard (parseNullableType f)
        union := true
      else break
    pure (if union then .other "union" else first)

def parseNullableType : Nat → P Ty
  | 0 => fail "type nested too deeply"
  | f + 1 => do
    let t ← peek
    if isOp t "(" then
      discard advance; skipNL
      let inner ← parseType f
      skipNL; expectOp ")"
      if (← atOp "?") || (← atOp "!") then discard advance
      pure inner
    else if isKw t "fn" then
      discard advance
      let generic ← atKw "of"
      if generic then
        discard advance
        if ← atOp "(" then skipParens else discard advance
      skipEffectPrefix
      -- The parameters' types, when they are plain (`(x: T, ...)` or `(T, ...)`).
      let ps ← tryCatch (do pure (some (← parseFnTypeParams f))) fun _ => do
        skipParens; pure none
      let ret ← if ← atOp ":" then do discard advance; skipNL; some <$> parseType f else pure none
      match ps with
      | some ps => pure (if generic then .other "fn" else .fn ps ret)
      | none => pure (.other "fn")
    else if isKw t "null" then
      discard advance; pure (.other "null")
    else if isKw t "overload" then
      discard advance; skipParens; pure (.other "overload")
    else if t.kind == .kw || t.kind == .ident then
      discard advance
      let mut name := t.text
      for _ in [0:(← read).size] do
        if ← atOp "." then
          discard advance
          name := name ++ "." ++ (← advance).text
        else break
      let mut ty ← if t.kind == .kw || name == "exception" || name == "tensor" then tyOfName name else pure (.other name)
      if t.kind == .kw && ["byte", "short", "char", "int", "long", "float", "double", "bool", "string"].contains name then
        if ← startsScalarBounds then skipParens
      if (← atOp "?") || (← atOp "!") then discard advance
      if ← atKw "of" then
        discard advance
        if ← atOp "(" then skipParens
        else
          for _ in [0:2] do
            let t ← peek
            if ["const", "mut", "unique", "borrowed", "shared"].any (isKw t ·) then discard advance
          discard (parseNullableType f)
        ty := .other name
      pure ty
    else if t.kind == .int then do
      discard advance
      pure (.other t.text)
    else fail s!"expected a type but found '{t.text}'"

/-- The parenthesized parameter types of a function type: `(x: T, ...)` or `(T, ...)`. -/
def parseFnTypeParams : Nat → P (List Ty)
  | 0 => fail "type nested too deeply"
  | f + 1 => do
    expectOp "("; skipNL
    let mut ps : List Ty := []
    for _ in [0:(← read).size] do
      if ← atOp ")" then break
      if (← peek).kind == .ident && isOp (← peekAt 1) ":" then
        discard advance; discard advance
      ps := ps ++ [← parseType f]
      skipNL
      if ← atOp "," then discard advance; skipNL
      else if !(← atOp ")") then fail "a function type parameter"
    expectOp ")"
    pure ps

/-- `expression` (a statement): declarations, `return`/`break`/`continue`/`throw`, and
assignment over `or`/`and`/`|`. -/
def parseExpr : Nat → P Expr
  | 0 => fail "expression nested too deeply"
  | f + 1 => do
    let t ← peek
    if isKw t "def" || isKw t "var" then
      discard advance
      if isKw t "def" && (← atOp "(") then
        unsupported "'def' destructuring"
      let n ← advance
      unless n.kind == .ident || n.kind == .kw do
        fail s!"expected a name after '{t.text}'"
      unless n.kind == .ident || isKw n "io" do
        fail s!"Keyword '{n.text}' cannot be used as a local variable name"
      if isKw t "def" && ((← atOp "(") || (← atOp ".")) then
        unsupported "'def' destructuring"
      -- Type parameters only matter to the front end (`def` only, `BIP069-D2`).
      let defGeneric ← if isKw t "def" && (← atKw "of") then do
          discard advance
          if ← atOp "(" then skipParens else discard advance
          pure true
        else pure false
      let ty ← if ← atOp ":" then do discard advance; some <$> parseType f else pure none
      declare n.text
      if ← atOp "=" then
        discard advance; skipNL
        let v ← parseExpr f
        let v := match v with
          | .fn d => Expr.fn { d with name := some n.text, generic := d.generic || defGeneric }.markTailCalls
          | .classE c => .classE { c with name := n.text }
          | v => v
        pure (.decl (isKw t "var") n.text ty (some v))
      else pure (.decl (isKw t "var") n.text ty none)
    else if isKw t "return" then
      discard advance
      let n ← peek
      if n.kind == .nl || n.kind == .eof || isOp n ";" || isOp n ")" then pure (.ret (.lit .null))
      else pure (.ret (← parseExpr f))
    else if isKw t "throw" then
      discard advance; pure (.throw (← parseExpr f))
    else if isKw t "break" then
      discard advance
      let n ← peek
      if n.kind == .nl || n.kind == .eof || isOp n ";" || isOp n ")" then pure (.brk none)
      else pure (.brk (some (← parseExpr f)))
    else if isKw t "continue" then
      discard advance; pure .cont
    else if ["export", "private", "init", "axiom", "type"].any (isKw t ·) then
      unsupported s!"'{t.text}'"
    else
      let lhs ← parseLogic f 0
      let o ← peek
      match (if o.kind == .op then compoundOp o.text else none) with
      | some op =>
        match lhs with
        | .var name =>
          discard advance; skipNL
          pure (.assign name op (← parseExpr f))
        | .member o name false =>
          discard advance; skipNL
          pure (.setMember o name op (← parseExpr f))
        | _ => unsupported "assignment to this target"
      | none => pure lhs

/-- `or` (level 0) and `and` (level 1), both left-associative (`BIP069-D7`). -/
def parseLogic : Nat → Nat → P Expr
  | 0, _ => fail "expression nested too deeply"
  | f + 1, lvl => do
    if lvl ≥ 2 then parseNot f
    else
      let lhs ← parseLogic f (lvl + 1)
      parseLogicRest f lvl lhs

def parseLogicRest : Nat → Nat → Expr → P Expr
  | 0, _, _ => fail "expression nested too deeply"
  | f + 1, lvl, lhs => do
    let t ← peek
    let isHere := match lvl with
      | 0 => isKw t "or"
      | _ => isKw t "and"
    if isHere then
      discard advance; skipNL
      let rhs ← parseLogic f (lvl + 1)
      let e := match lvl with
        | 0 => Expr.or lhs rhs
        | _ => Expr.and lhs rhs
      parseLogicRest f lvl e
    else pure lhs

/-- Prefix `not` binds looser than comparisons/predicates and tighter than `and` (`BIP069-D7`). -/
def parseNot : Nat → P Expr
  | 0 => fail "expression nested too deeply"
  | f + 1 => do
    if ← atKw "not" then
      discard advance; pure (.unary .not (← parseNot f))
    else parseBin f 0

/-- `nonOrExpr` binary operators by precedence climbing (`BIP069-D7`). -/
def parseBin : Nat → Nat → P Expr
  | 0, _ => fail "expression nested too deeply"
  | f + 1, minPrec => do
    let lhs ← parseUnary f
    parseBinRest f minPrec lhs

def parseBinRest : Nat → Nat → Expr → P Expr
  | 0, _, _ => fail "expression nested too deeply"
  | f + 1, minPrec, lhs => do
    let t ← peek
    if (isOp t ".." || isOp t "..<") && 1 ≥ minPrec then
      discard advance; skipNL
      let rhs ← parseBin f 2
      let next ← peek
      if isOp next ".." || isOp next "..<" then
        fail s!"Range operator '{next.text}' cannot be chained with '{t.text}'"
      parseBinRest f minPrec (.range lhs rhs (isOp t ".."))
    else if isKw (← peekPastNL) "otherwise" && 2 ≥ minPrec then
      skipNL; discard advance; skipNL
      let rhs ← parseBin f 2
      parseBinRest f minPrec (.nullCoalesce lhs rhs)
    else if (isKw t "as" || isKw t "is") then unsupported s!"'{t.text}'"
    else match ← binOpAt with
      | some (op, negated, prec, width) =>
        if prec ≥ minPrec then
          for _ in [0:width] do discard advance
          skipNL
          let rhs ← parseBin f (prec + 1)
          let e := match op with
            | some op => Expr.binary op lhs rhs
            | none => Expr.isIn lhs rhs negated
          if prec == 0 then
            let after ← binOpAt
            if (match after with | some (_, _, 0, _) => true | _ => false) || (← atKw "is") then
              fail "non-associative comparison chaining"
            pure e
          else
            parseBinRest f minPrec e
        else pure lhs
      | none => pure lhs

/-- Prefix `-` and `~` (tightest unary operators). -/
def parseUnary : Nat → P Expr
  | 0 => fail "expression nested too deeply"
  | f + 1 => do
    let t ← peek
    if isOp t "-" then
      discard advance
      let n ← peek
      -- `-2147483648` and `-9223372036854775808L` are literals (`resolvedLiteral`).
      if n.kind == .int then
        discard advance
        parsePostfixRest f (.lit (.int (← parseIntToken n.text false true)))
      else if n.kind == .long then
        discard advance
        parsePostfixRest f (.lit (.long (← parseIntToken n.text true true)))
      else pure (.unary .neg (← parseUnary f))
    else if isOp t "~" then
      discard advance; pure (.unary .bitNot (← parseUnary f))
    else
      let p ← parsePrimary f
      parsePostfixRest f p

/-- Calls `f(args)`, member selection `.name`/`?.name` (a newline may precede the dot), and
explicit type arguments `of T` (which only the front end needs); `!` is outside Babble Core. -/
def parsePostfixRest : Nat → Expr → P Expr
  | 0, _ => fail "expression nested too deeply"
  | f + 1, e => do
    let t ← peek
    if isOp t "(" then
      let args ← parseArgs f
      parsePostfixRest f (.call e args.1 { line := t.line, argTexts := args.2 })
    else if isOp t "!" then unsupported "non-null assertion '!'"
    else if isKw t "of" then
      discard advance
      if ← atOp "(" then skipParens
      else
        for _ in [0:3] do
          let t ← peek
          if ["const", "mut", "unique", "borrowed", "shared"].any (isKw t ·) then discard advance
        discard (parseNullableType f)
      parsePostfixRest f e
    else
      let n ← peekPastNL
      if isOp n "." || isOp n "?." then
        skipNL; discard advance
        let m ← advance
        unless m.kind == .ident || m.kind == .kw do fail "expected a member name"
        parsePostfixRest f (.member e m.text (isOp n "?."))
      else pure e

/-- `callParameters`: positional and named arguments, with their source texts. -/
def parseArgs : Nat → P (List Arg × List String)
  | 0 => fail "expression nested too deeply"
  | f + 1 => do
    expectOp "("
    skipNL
    if ← atOp ")" then
      discard advance; pure ([], [])
    else parseArgList f [] []

def parseArgList : Nat → List Arg → List String → P (List Arg × List String)
  | 0, _, _ => fail "too many arguments"
  | f + 1, acc, texts => do
    let t ← peek
    let named := (t.kind == .ident || t.kind == .kw) && isOp (← peekAt 1) ":"
    let name ← if named then do discard advance; discard advance; pure (some t.text) else pure none
    if ← atOp "..." then unsupported "spread arguments"
    let start := (← get).pos
    let v ← parseExpr f
    let text ← textBetween start (← get).pos
    let acc := acc ++ [{ name, value := v }]
    let texts := texts ++ [text]
    skipNL
    if ← atOp "," then
      discard advance; skipNL
      if ← atOp ")" then
        discard advance; pure (acc, texts)
      else parseArgList f acc texts
    else
      expectOp ")"
      pure (acc, texts)

def parsePrimary : Nat → P Expr
  | 0 => fail "expression nested too deeply"
  | f + 1 => do
    let t ← peek
    match t.kind with
    | .int => discard advance; pure (.lit (.int (← parseIntToken t.text false false)))
    | .long => discard advance; pure (.lit (.long (← parseIntToken t.text true false)))
    | .double =>
      discard advance
      match Double.parseLiteral t.text with
      | some d => pure (.lit (.double d))
      | none => fail s!"bad floating-point literal {t.text}"
    | .str => discard advance; pure (.lit (.str t.value))
    | .ident =>
      if t.text == "sealed" && isKw (← peekAt 1) "interface" then
        discard advance
        parseInterface f
      else if builtinExprNames.contains t.text && !(← isDeclared t.text) then
        unsupported s!"'{t.text}'"
      else
        discard advance; pure (.var t.text)
    | .op =>
      if t.text == "(" then parseBlock f
      else fail s!"unexpected '{t.text}'"
    | .kw =>
      match t.text with
      | "true" => discard advance; pure (.lit (.bool true))
      | "false" => discard advance; pure (.lit (.bool false))
      | "null" => discard advance; pure (.lit .null)
      | "recurse" => discard advance; pure .recurse
      | "if" => parseIf f
      | "while" =>
        discard advance
        let c ← parseExpr f
        expectKw "do"; skipNL
        pure (.while c (← parseBlock f))
      | "for" =>
        discard advance
        let n ← advance
        unless n.kind == .ident || isKw n "io" do fail "expected a loop variable"
        if ← atOp ":" then
          discard advance; discard (parseType f)
        expectKw "in"; skipNL
        let it ← parseExpr f
        expectKw "do"; skipNL
        pushScope
        declare n.text
        let b ← parseBlock f
        discard popScope
        pure (.forIn n.text it b)
      | "forever" | "literally" => discard advance; skipNL; parseBlock f
      | "try" => parseTry f
      | "fn" => parseFn f
      | "this" => discard advance; pure (.var "this")
      | "super" => parseSuper f
      | "class" | "record" => parseClass f
      | "interface" => parseInterface f
      | "enum" => parseEnum f
      | w => unsupported s!"'{w}'"
    | .nl => fail "unexpected newline"
    | .eof => fail "unexpected end of input"

/-- `block`: `( sep? (expression (sep expression)* sep?)? )`, opening a scope. -/
def parseBlock : Nat → P Expr
  | 0 => fail "block nested too deeply"
  | f + 1 => do
    expectOp "("
    pushScope
    discard skipSep
    let stmts ← parseStmts f []
    expectOp ")"
    let decls ← popScope
    pure (.block decls stmts)

/-- Statements up to `)` or the end of the input. -/
def parseStmts : Nat → List Expr → P (List Expr)
  | 0, _ => fail "too many statements"
  | f + 1, acc => do
    let t ← peek
    if isOp t ")" || t.kind == .eof then pure acc
    else
      let s ← parseExpr f
      let sep ← skipSep
      let t ← peek
      if sep || isOp t ")" || t.kind == .eof then parseStmts f (acc ++ [s])
      else fail s!"expected a newline or ';' but found '{t.text}'"

/-- `if test then (...) (else if ... | else (...))?`. -/
def parseIf : Nat → P Expr
  | 0 => fail "expression nested too deeply"
  | f + 1 => do
    expectKw "if"
    let c ← parseExpr f
    expectKw "then"; skipNL
    let thenB ← parseBlock f
    if isKw (← peekPastNL) "else" then
      skipNL; discard advance; skipNL
      if ← atKw "if" then pure (.ite c thenB (some (← parseIf f)))
      else pure (.ite c thenB (some (← parseBlock f)))
    else pure (.ite c thenB none)

/-- `try (...) (catch name: T then (...))* (finally (...))?`. -/
def parseTry : Nat → P Expr
  | 0 => fail "expression nested too deeply"
  | f + 1 => do
    expectKw "try"; skipNL
    let body ← parseBlock f
    let catches ← parseCatches f []
    let fin ← if isKw (← peekPastNL) "finally" then do
        skipNL; discard advance; skipNL
        some <$> parseBlock f
      else pure none
    if catches.isEmpty && fin.isNone then fail "expected 'catch' or 'finally'"
    pure (.tryCatch body catches fin)

def parseCatches : Nat → List Catch → P (List Catch)
  | 0, _ => fail "too many catch clauses"
  | f + 1, acc => do
    if isKw (← peekPastNL) "catch" then
      skipNL; discard advance; skipNL
      let t ← peek
      let name ← if t.kind == .ident || isKw t "io" then do discard advance; pure (some t.text)
        else pure none
      let ty ← if ← atOp ":" then do discard advance; some <$> parseType f else pure none
      skipNL
      pushScope
      if let some n := name then declare n
      let handler ← parseBlock f
      discard popScope
      parseCatches f (acc ++ [{ name, ty, handler }])
    else pure acc

/-- `fn (of T)? effects? (params) (: T)? -> (...)`. -/
def parseFn : Nat → P Expr
  | 0 => fail "expression nested too deeply"
  | f + 1 => do
    expectKw "fn"
    let generic ← atKw "of"
    if generic then
      discard advance
      if ← atOp "(" then skipParens else discard advance
    skipEffectPrefix
    pushScope
    expectOp "("; skipNL
    let params ← if ← atOp ")" then pure [] else parseParams f []
    expectOp ")"
    let (ret, voidRet) ←
      if ← atOp ":" then do
        discard advance
        skipNL
        let isVoid := (← peek).kind == .kw && (← peek).text == "void"
        let ty ← parseType f
        pure (some ty, isVoid && !(← atOp "?") && !(← atOp "!"))
      else pure (none, false)
    if isOp (← peekPastNL) "->" then skipNL
    expectOp "->"; skipNL
    let body ← parseBlock f
    discard popScope
    pure (.fn (FnDef.markTailCalls { name := none, params, ret, body, generic, voidRet }))

def parseParams : Nat → List Param → P (List Param)
  | 0, _ => fail "too many parameters"
  | f + 1, acc => do
    if ← atOp "..." then unsupported "keyword-only parameters"
    if ← atKw "var" then discard advance
    let n ← advance
    unless n.kind == .ident || isKw n "io" do fail "expected a parameter name"
    declare n.text
    let ty ← if ← atOp ":" then do discard advance; some <$> parseType f else pure none
    if (← atOp "...") || (← atOp "?...") then unsupported "variadic parameters"
    let dflt ← if ← atOp "=" then do discard advance; skipNL; some <$> parseExpr f else pure none
    let acc := acc ++ [{ name := n.text, ty, default := dflt }]
    skipNL
    if ← atOp "," then
      discard advance; skipNL
      if ← atOp ")" then pure acc else parseParams f acc
    else pure acc

/-- `super.name(args)` or `super(Qualifier).name(args)`. -/
def parseSuper : Nat → P Expr
  | 0 => fail "expression nested too deeply"
  | f + 1 => do
    expectKw "super"
    let qual ← if ← atOp "(" then do
        discard advance; skipNL
        let q ← advance
        unless q.kind == .ident do unsupported "qualified super interface"
        if ← atKw "of" then
          discard advance
          if ← atOp "(" then skipParens else discard (parseNullableType f)
        skipNL; expectOp ")"
        pure (some q.text)
      else pure none
    skipNL; expectOp "."
    let m ← advance
    let t ← peek
    unless isOp t "(" do unsupported "super without a call"
    let args ← parseArgs f
    parsePostfixRest f (.superCall qual m.text args.1 { line := t.line, argTexts := args.2 })

/-- `typeList`: the Babble interfaces a class implements (type arguments are skipped). -/
def parseTypeList : Nat → List String → P (List String)
  | 0, _ => fail "too many interfaces"
  | f + 1, acc => do
    let t ← advance
    unless t.kind == .ident do unsupported s!"interface '{t.text}'"
    if ← atOp "." then unsupported "Java interfaces"
    if ← atKw "of" then
      discard advance
      if ← atOp "(" then skipParens else discard (parseNullableType f)
    let acc := acc ++ [t.text]
    if isOp (← peekPastNL) "," then
      skipNL; discard advance; skipNL
      parseTypeList f acc
    else pure acc

/-- `classParam (, classParam)*`: `private? (def | var)? name (: T)? (= default)?`. -/
def parseClassParams : Nat → List ClassParam → P (List ClassParam)
  | 0, _ => fail "too many parameters"
  | f + 1, acc => do
    if ← atOp "..." then unsupported "keyword-only parameters"
    let priv ← if ← atKw "private" then do discard advance; pure true else pure false
    let member ← if ← atKw "def" then do discard advance; pure (some false)
      else if ← atKw "var" then do discard advance; pure (some true)
      else pure none
    let n ← advance
    unless n.kind == .ident || isKw n "io" do fail "expected a parameter name"
    if member.isNone then declare n.text
    let ty ← if ← atOp ":" then do discard advance; some <$> parseType f else pure none
    if (← atOp "...") || (← atOp "?...") then unsupported "variadic parameters"
    let dflt ← if ← atOp "=" then do discard advance; skipNL; some <$> parseExpr f else pure none
    let acc := acc ++ [{ name := n.text, member, priv, ty, default := dflt }]
    skipNL
    if ← atOp "," then
      discard advance; skipNL
      if ← atOp ")" then pure acc else parseClassParams f acc
    else pure acc

/-- The members of a class, object, interface or `static` block, up to its `)`: `private? def|var`
definitions and (in a class or object body, `allowInit`) a parameterless `init` block. A method
of a class calls itself in tail position as `this.m` (`selfMethods`). -/
def parseMembers : Nat → Bool → Bool → List Member → Option Expr →
    P (List Member × Option Expr)
  | 0, _, _, _, _ => fail "too many members"
  | f + 1, allowInit, selfMethods, acc, init => do
    discard skipSep
    let t ← peek
    if isOp t ")" then return (acc, init)
    let priv ← if isKw t "private" then do discard advance; pure true else pure false
    let t ← peek
    if isKw t "def" || isKw t "var" then
      discard advance
      let n ← advance
      unless n.kind == .ident || n.kind == .kw do fail "expected a member name"
      let defGeneric ← if isKw t "def" && (← atKw "of") then do
          discard advance
          if ← atOp "(" then skipParens else discard advance
          pure true
        else pure false
      let ty ← if ← atOp ":" then do discard advance; some <$> parseType f else pure none
      let value ← if ← atOp "=" then do
          discard advance; skipNL
          let v ← parseExpr f
          pure (some (match v with
            | .fn d => Expr.fn ({ d with generic := d.generic || defGeneric }.markTailCalls (if selfMethods && isKw t "def" then some n.text else none))
            | .classE c => .classE { c with name := n.text }
            | v => v))
        else pure none
      let sep ← skipSep
      unless sep || (← atOp ")") do fail s!"expected a newline or ';' but found '{(← peek).text}'"
      parseMembers f allowInit selfMethods
        (acc ++ [{ name := n.text, mutable := isKw t "var", priv, ty, value }]) init
    else if isKw t "init" && allowInit then
      discard advance
      skipEffectPrefix
      -- `init (params) -> (...)` is an explicit constructor; `init (...)` the primary one's body.
      let save ← get
      skipParens
      let explicitCtor ← atOp "->"
      set save
      if explicitCtor then unsupported "explicit init constructors"
      if init.isSome then unsupported "several init blocks"
      skipNL
      let b ← parseBlock f
      parseMembers f allowInit selfMethods acc (some b)
    else unsupported s!"'{t.text}' in a class body"

/-- A `( members )` body. -/
def parseBody : Nat → Bool → Bool → P (List Member × Option Expr)
  | 0, _, _ => fail "class nested too deeply"
  | f + 1, allowInit, selfMethods => do
    expectOp "("
    let r ← parseMembers f allowInit selfMethods [] none
    expectOp ")"
    pure r

/-- An optional `static ( members )` block. -/
def parseStatics : Nat → P (List Member)
  | 0 => fail "class nested too deeply"
  | f + 1 => do
    if isKw (← peekPastNL) "static" then
      skipNL; discard advance; skipNL
      pure (← parseBody f false true).1
    else pure []

/-- `(class | record) (params) (implements types)? (where ...)? ( body ) (static ( statics ))?`. -/
def parseClass : Nat → P Expr
  | 0 => fail "expression nested too deeply"
  | f + 1 => do
    let t ← advance
    let kind := if isKw t "record" then ClassKind.record else .cls
    pushScope
    expectOp "("; skipNL
    let params ← if ← atOp ")" then pure [] else parseClassParams f []
    skipNL; expectOp ")"
    if (← peekPastNL).text == "where" then unsupported "'where'"
    let parents ← if ← atKw "implements" then do
        discard advance; skipNL; parseTypeList f []
      else pure []
    if (← peekPastNL).text == "where" then unsupported "'where'"
    let (members, init) ← if ← atOp "(" then parseBody f true true else pure ([], none)
    discard popScope
    let statics ← parseStatics f
    pure (.classE { kind, name := "", params, parents, members, init, statics })

/-- `interface (extends types)? (where ...)? ( body ) (static ...)?`. -/
def parseInterface : Nat → P Expr
  | 0 => fail "expression nested too deeply"
  | f + 1 => do
    discard advance
    let parents ← if ← atKw "extends" then do
        discard advance; skipNL; parseTypeList f []
      else pure []
    skipNL
    if (← peek).text == "where" then unsupported "'where'"
    let (members, init) ← parseBody f false false
    let statics ← parseStatics f
    pure (.classE { kind := .iface, name := "", params := [], parents, members, init, statics })

/-- `enum (of T)? (implements types)? ( constants and methods ) (static ( statics ))?`
(`BIP056-D1`). -/
def parseEnum : Nat → P Expr
  | 0 => fail "expression nested too deeply"
  | f + 1 => do
    expectKw "enum"
    let valued ← if ← atKw "of" then do
        discard advance; skipNL; discard (parseType f); pure true
      else pure false
    let parents ← if ← atKw "implements" then do
        discard advance; skipNL; parseTypeList f []
      else pure []
    skipNL
    let (members, _) ← parseBody f false true
    let statics ← parseStatics f
    let c : ClassDef := { kind := .enum, name := "", params := [], parents, members,
                          init := none, statics, valued }
    pure (.classE c)

end

end Parse

/-- Parse a Babble Core program: the file is a block whose declarations are hoisted. -/
def parseProgram (src : String) : Except String Expr := do
  let toks ← lex src
  let fuel := 64 * (toks.size + 1)
  let prog : P Expr := do
    discard Parse.skipSep
    let stmts ← Parse.parseStmts fuel []
    let t ← Parse.peek
    unless t.kind == .eof do Parse.fail s!"unexpected '{t.text}'"
    let decls ← Parse.popScope
    pure (.block decls stmts)
  let (e, _) ← (prog.run toks).run {}
  pure e

end BabbleFormal.Core
