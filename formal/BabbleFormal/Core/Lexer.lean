/-
  BabbleFormal.Core.Lexer
  A total lexer for the tokens of `Babble.g4` that Babble Core uses (`BIP046-P3`).

  Newlines are tokens (the grammar's `NL`); spaces, tabs and comments (`;; ...` and
  `;;( ... ;;)`) are skipped. Every token keeps its raw source text, which the parser
  concatenates to reproduce ANTLR's `getText()` for `assert` messages.
-/

namespace BabbleFormal.Core

inductive TokKind where
  | int | long | double | str | ident | kw | op | nl | eof
  deriving Repr, Inhabited, BEq, DecidableEq

structure Token where
  kind : TokKind
  /-- Raw source text. -/
  text : String
  /-- Decoded value of a string literal. -/
  value : String := ""
  line : Nat
  col : Nat
  deriving Repr, Inhabited

/-- The keywords of `Babble.g4`. `true`/`false` are keywords too (the `BOOLEAN` token). -/
def keywords : List String :=
  ["if", "match", "case", "then", "else", "def", "var", "return", "forever", "literally",
   "parallel", "break", "continue", "try", "catch", "finally", "throw", "while", "for", "in",
   "mod", "and", "or", "null", "not", "true", "false", "recurse", "object", "class", "record",
   "enum", "init", "type", "interface", "implements", "extends", "is", "as", "this", "super",
   "private", "static", "export", "fn", "overload", "of", "calling", "axiom", "pure", "volatile",
   "io", "const", "mut", "borrowed", "shared", "unique", "nothrow", "threadsafe", "idempotent",
   "commutative", "associative", "monotone", "injective", "byte", "short", "int", "long",
   "float", "double", "bool", "char", "string", "list", "set", "sortedset", "map", "sortedmap",
   "entry", "array", "tuple", "range", "exception", "any", "void"]

/-- Operators, longest first (ANTLR's longest-match rule). -/
def operators : List String :=
  [">>>=", "//=", "<<=", ">>=", "?...", ">>>", "..<", "...", "<<", ">>", "<=", ">=", "==", "<>",
   "!=", "+=", "-=", "*=", "/=", "&=", "|=", "^=", "//", "..", "?.", "->", "+", "-", "*", "/",
   "<", ">", "!", ":", ";", "=", ".", "|", "&", "^", "~", "?", "(", ")", ","]

private def isIdStart (c : Char) : Bool := c.isAlpha || c == '_'
private def isIdChar (c : Char) : Bool := c.isAlphanum || c == '_'

/-- `cs` starts with `p`. -/
private def startsWith (cs : List Char) (p : String) : Bool := p.toList.isPrefixOf cs

private def hexVal (c : Char) : Option Nat :=
  if c.isDigit then some (c.toNat - '0'.toNat)
  else if 'a' ≤ c && c ≤ 'f' then some (c.toNat - 'a'.toNat + 10)
  else if 'A' ≤ c && c ≤ 'F' then some (c.toNat - 'A'.toNat + 10)
  else none

/-- Decode the body of a `"..."` literal (`StringLiterals.decode`). Returns the decoded text and
the raw characters consumed, up to and including the closing quote. -/
private def lexString : Nat → List Char → String → List Char → Except String (String × List Char)
  | 0, _, _, _ => .error "string literal too long"
  | _ + 1, [], _, _ => .error "unterminated string literal"
  | fuel + 1, c :: cs, acc, raw =>
    if c == '"' then .ok (acc, raw ++ [c])
    else if c == '\n' || c == '\r' then .error "unterminated string literal"
    else if c == '\\' then
      match cs with
      | 'b' :: r => lexString fuel r (acc.push '\x08') (raw ++ ['\\', 'b'])
      | 't' :: r => lexString fuel r (acc.push '\t') (raw ++ ['\\', 't'])
      | 'n' :: r => lexString fuel r (acc.push '\n') (raw ++ ['\\', 'n'])
      | 'f' :: r => lexString fuel r (acc.push '\x0c') (raw ++ ['\\', 'f'])
      | 'r' :: r => lexString fuel r (acc.push '\r') (raw ++ ['\\', 'r'])
      | '"' :: r => lexString fuel r (acc.push '"') (raw ++ ['\\', '"'])
      | '\'' :: r => lexString fuel r (acc.push '\'') (raw ++ ['\\', '\''])
      | '\\' :: r => lexString fuel r (acc.push '\\') (raw ++ ['\\', '\\'])
      | '0' :: r => lexString fuel r (acc.push (Char.ofNat 0)) (raw ++ ['\\', '0'])
      | 'u' :: a :: b :: c' :: d :: r =>
        match hexVal a, hexVal b, hexVal c', hexVal d with
        | some x, some y, some z, some w =>
          lexString fuel r (acc.push (Char.ofNat (((x * 16 + y) * 16 + z) * 16 + w)))
            (raw ++ ['\\', 'u', a, b, c', d])
        | _, _, _, _ => .error "bad \\u escape"
      | _ => .error "bad escape in string literal"
    else lexString fuel cs (acc.push c) (raw ++ [c])

/-- Classify a number starting at `cs` (a digit): `INT`, `LONG_LIT` or `DOUBLE_LIT`. -/
private def lexNumber (cs : List Char) : Except String (TokKind × List Char × List Char) :=
  let (ds, rest) := cs.span Char.isDigit
  let expPart := fun (r : List Char) =>
    match r with
    | e :: r' =>
      if e == 'e' || e == 'E' then
        let (sign, r'') := match r' with
          | '+' :: x => (['+'], x)
          | '-' :: x => (['-'], x)
          | x => ([], x)
        let (eds, r''') := r''.span Char.isDigit
        if eds.isEmpty then none else some (e :: sign ++ eds, r''')
      else none
    | [] => none
  let suffix := fun (body rest : List Char) =>
    match rest with
    | c :: r =>
      if c == 'd' || c == 'D' then .ok (TokKind.double, body ++ [c], r)
      else if c == 'f' || c == 'F' then .error "unsupported in Babble Core: float literal"
      else .ok (TokKind.double, body, rest)
    | [] => .ok (TokKind.double, body, rest)
  match rest with
  | 'L' :: r => .ok (.long, ds ++ ['L'], r)
  | '.' :: d :: r =>
    if d.isDigit then
      let (fs, r') := (d :: r).span Char.isDigit
      match expPart r' with
      | some (ex, r'') => suffix (ds ++ ['.'] ++ fs ++ ex) r''
      | none => suffix (ds ++ ['.'] ++ fs) r'
    else .ok (.int, ds, rest)
  | _ =>
    match expPart rest with
    | some (ex, r') => suffix (ds ++ ex) r'
    | none =>
      match rest with
      | c :: r =>
        if c == 'd' || c == 'D' then .ok (.double, ds ++ [c], r)
        else if c == 'f' || c == 'F' then .error "unsupported in Babble Core: float literal"
        else .ok (.int, ds, rest)
      | [] => .ok (.int, ds, rest)

/-- Skip a `;;( ... ;;)` comment, counting lines. -/
private def skipBlockComment : Nat → List Char → Nat → Except String (List Char × Nat)
  | 0, _, _ => .error "comment too long"
  | _ + 1, [], _ => .error "unterminated ;;( comment"
  | fuel + 1, c :: cs, line =>
    if c == ';' && startsWith cs ";)" then .ok (cs.drop 2, line)
    else skipBlockComment fuel cs (if c == '\n' then line + 1 else line)

private def lexAux : Nat → List Char → Nat → Nat → Array Token → Except String (Array Token)
  | 0, _, _, _, _ => .error "input too long"
  | _ + 1, [], line, col, acc => .ok (acc.push { kind := .eof, text := "<EOF>", line, col })
  | fuel + 1, c :: cs, line, col, acc =>
    let here := fun (k : TokKind) (raw : List Char) (rest : List Char) (value : String) =>
      lexAux fuel rest line (col + raw.length)
        (acc.push { kind := k, text := String.ofList raw, value, line, col })
    if c == ' ' || c == '\t' then lexAux fuel cs line (col + 1) acc
    else if c == '\n' then
      lexAux fuel cs (line + 1) 0 (acc.push { kind := .nl, text := "\n", line, col })
    else if c == '\r' && cs.head? == some '\n' then
      lexAux fuel cs.tail (line + 1) 0 (acc.push { kind := .nl, text := "\r\n", line, col })
    else if c == ';' && startsWith cs ";(" then
      match skipBlockComment (cs.length + 1) (cs.drop 2) line with
      | .ok (rest, line') => lexAux fuel rest line' col acc
      | .error e => .error e
    else if c == ';' && startsWith cs ";" then
      lexAux fuel (cs.dropWhile (fun x => x != '\n' && x != '\r')) line col acc
    else if c == '"' then
      if startsWith cs "\"\"" then .error "unsupported in Babble Core: multiline string"
      else match lexString (cs.length + 1) cs "" ['"'] with
        | .ok (value, raw) => here .str raw (cs.drop (raw.length - 1)) value
        | .error e => .error s!"{line}:{col}: {e}"
    else if c == 'r' && cs.head? == some '"' then
      if startsWith cs "\"\"\"" then .error "unsupported in Babble Core: raw multiline string"
      else
        let (body, rest) := cs.tail.span (fun x => x != '"' && x != '\n' && x != '\r')
        match rest with
        | '"' :: r => here .str (['r', '"'] ++ body ++ ['"']) r (String.ofList body)
        | _ => .error s!"{line}:{col}: unterminated raw string literal"
    else if c == '\'' then .error s!"{line}:{col}: unsupported in Babble Core: char literal"
    else if c.isDigit then
      match lexNumber (c :: cs) with
      | .ok (k, raw, rest) => here k raw rest ""
      | .error e => .error s!"{line}:{col}: {e}"
    else if isIdStart c then
      let (w, rest) := (c :: cs).span isIdChar
      here (if keywords.contains (String.ofList w) then .kw else .ident) w rest ""
    else
      match operators.find? (fun o => startsWith (c :: cs) o) with
      | some o => here .op o.toList (cs.drop (o.length - 1)) ""
      | none => .error s!"{line}:{col}: unexpected character '{c}'"

/-- Tokenize a Babble source text. Lines are numbered from 1. -/
def lex (src : String) : Except String (Array Token) :=
  let cs := src.toList
  lexAux (cs.length + 1) cs 1 0 #[]

end BabbleFormal.Core
