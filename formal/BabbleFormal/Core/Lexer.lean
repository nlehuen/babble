/-
  BabbleFormal.Core.Lexer
  A total lexer for the tokens of `Babble.g4` that Babble Core uses (`BIP046-P3`).

  Newlines are tokens (the grammar's `NL`); spaces, tabs and comments (`# ...` and
  `#( ... #)`) are skipped. Every token keeps its raw source text, which the parser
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
  ["if", "match", "case", "then", "else", "otherwise", "def", "var", "return", "forever", "literally",
   "parallel", "break", "continue", "try", "catch", "finally", "throw", "while", "for", "in",
   "do", "and", "or", "null", "not", "true", "false", "recurse", "object", "class", "record",
   "enum", "init", "type", "interface", "implements", "extends", "is", "as", "this", "super",
   "private", "static", "export", "fn", "overload", "of", "calling", "axiom", "pure", "volatile",
   "io", "const", "mut", "borrowed", "shared", "unique", "nothrow", "threadsafe", "idempotent",
   "commutative", "associative", "monotone", "injective", "byte", "short", "int", "long",
   "float16", "bfloat16", "float", "double", "bool", "char", "string", "list", "set", "sortedset",
   "map", "sortedmap", "entry", "array", "tuple", "tensor", "range", "exception", "any", "void"]

/-- Operators, longest first (ANTLR's longest-match rule). -/
def operators : List String :=
  [">>>=", "//=", "<<=", ">>=", "?...", ">>>", "..<", "...", "<<", ">>", "<=", ">=", "==",
   "!=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "//", "..", "?.", "->", "+", "-", "*", "/",
   "%", "<", ">", "!", ":", ";", "=", ".", "|", "&", "^", "~", "?", "(", ")", ","]

private def isIdStart (c : Char) : Bool := c.isAlpha || c == '_'
private def isIdChar (c : Char) : Bool := c.isAlphanum || c == '_'

/-- `cs` starts with `p`. -/
private def startsWith (cs : List Char) (p : String) : Bool := p.toList.isPrefixOf cs

private def hexVal (c : Char) : Option Nat :=
  if c.isDigit then some (c.toNat - '0'.toNat)
  else if 'a' ≤ c && c ≤ 'f' then some (c.toNat - 'a'.toNat + 10)
  else if 'A' ≤ c && c ≤ 'F' then some (c.toNat - 'A'.toNat + 10)
  else none

private def isHexChar (c : Char) : Bool := (hexVal c).isSome
private def isBinChar (c : Char) : Bool := c == '0' || c == '1'
private def isOctChar (c : Char) : Bool := '0' ≤ c && c ≤ '7'

/-- Consume `D ([D_]* D)?` where `D` satisfies `pred`. -/
private def spanDigits (pred : Char → Bool) (cs : List Char) : Option (List Char × List Char) :=
  match cs with
  | c :: _ =>
    if !pred c then none
    else
      let (chunk, after) := cs.span (fun x => pred x || x == '_')
      let trailing := chunk.reverse.takeWhile (· == '_')
      let digits := chunk.take (chunk.length - trailing.length)
      if digits.isEmpty then none else some (digits, trailing.reverse ++ after)
  | [] => none

private def parseHexNat : List Char → Option Nat
  | [] => none
  | cs =>
    cs.foldlM (fun acc c => do
      let d ← hexVal c
      pure (acc * 16 + d)) 0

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
      | 'x' :: a :: b :: r =>
        match hexVal a, hexVal b with
        | some x, some y =>
          lexString fuel r (acc.push (Char.ofNat (x * 16 + y))) (raw ++ ['\\', 'x', a, b])
        | _, _ => .error "bad \\x escape"
      | 'u' :: '{' :: r =>
        let (hs, rest) := r.span (· != '}')
        match rest with
        | '}' :: r' =>
          if hs.isEmpty || hs.length > 6 then .error "invalid Unicode code point escape"
          else match parseHexNat hs with
            | some cp =>
              if cp ≤ 0x10FFFF && !(0xD800 ≤ cp && cp ≤ 0xDFFF) then
                lexString fuel r' (acc.push (Char.ofNat cp)) (raw ++ ['\\', 'u', '{'] ++ hs ++ ['}'])
              else .error "invalid Unicode code point escape"
            | none => .error "bad \\u{...} escape"
        | _ => .error "unterminated \\u{...} escape"
      | 'u' :: a :: b :: c' :: d :: r =>
        match hexVal a, hexVal b, hexVal c', hexVal d with
        | some x, some y, some z, some w =>
          lexString fuel r (acc.push (Char.ofNat (((x * 16 + y) * 16 + z) * 16 + w)))
            (raw ++ ['\\', 'u', a, b, c', d])
        | _, _, _, _ => .error "bad \\u escape"
      | _ => .error "bad escape in string literal"
    else lexString fuel cs (acc.push c) (raw ++ [c])

/-- Classify a number starting at `cs` (a digit): `INT`, `LONG_LIT` or `DOUBLE_LIT` (`BIP069-D8`). -/
private def lexNumber (cs : List Char) : Except String (TokKind × List Char × List Char) :=
  let expPart := fun (eLo eHi : Char) (r : List Char) =>
    match r with
    | e :: r' =>
      if e == eLo || e == eHi then
        let (sign, r'') := match r' with
          | '+' :: x => (['+'], x)
          | '-' :: x => (['-'], x)
          | x => ([], x)
        match spanDigits Char.isDigit r'' with
        | some (eds, r''') => some (e :: sign ++ eds, r''')
        | none => none
      else none
    | [] => none
  let isBf16 := fun (r : List Char) =>
    match r with
    | b :: f :: '1' :: '6' :: _ => (b == 'b' || b == 'B') && (f == 'f' || f == 'F')
    | _ => false
  let floatSuffix := fun (body rest : List Char) =>
    if isBf16 rest then .error "unsupported in Babble Core: float literal"
    else match rest with
      | c :: r =>
        if c == 'd' || c == 'D' then .ok (TokKind.double, body ++ [c], r)
        else if c == 'f' || c == 'F' then .error "unsupported in Babble Core: float literal"
        else .ok (TokKind.double, body, rest)
      | [] => .ok (TokKind.double, body, rest)
  let finishRadixInt := fun (prefixChars digits after : List Char) =>
    match after with
    | 'L' :: r => .ok (TokKind.long, prefixChars ++ digits ++ ['L'], r)
    | _ => .ok (TokKind.int, prefixChars ++ digits, after)
  -- Check `0x`/`0b`/`0o` prefixes first; fall back to decimal (`0`) if no valid digit follows.
  let radixAttempt : Option (Except String (TokKind × List Char × List Char)) :=
    match cs with
    | '0' :: p :: rest =>
      if p == 'x' || p == 'X' then
        match spanDigits isHexChar rest with
        | some (hds, afterHex) =>
          let hexBody := ['0', p] ++ hds
          match afterHex with
          | '.' :: afterDot =>
            match spanDigits isHexChar afterDot with
            | some (hfs, afterFrac) =>
              match expPart 'p' 'P' afterFrac with
              | some (bex, afterExp) => some (floatSuffix (hexBody ++ ['.'] ++ hfs ++ bex) afterExp)
              | none => some (finishRadixInt ['0', p] hds afterHex)
            | none => some (finishRadixInt ['0', p] hds afterHex)
          | _ =>
            match expPart 'p' 'P' afterHex with
            | some (bex, afterExp) => some (floatSuffix (hexBody ++ bex) afterExp)
            | none => some (finishRadixInt ['0', p] hds afterHex)
        | none => none
      else if p == 'b' || p == 'B' then
        (spanDigits isBinChar rest).map fun (bds, after) => finishRadixInt ['0', p] bds after
      else if p == 'o' || p == 'O' then
        (spanDigits isOctChar rest).map fun (ods, after) => finishRadixInt ['0', p] ods after
      else none
    | _ => none
  match radixAttempt with
  | some res => res
  | none =>
    let (ds, rest) := match spanDigits Char.isDigit cs with
      | some p => p
      | none => ([], cs)
    let checkLeadingZero := fun (k : TokKind) (raw after : List Char) =>
      if ds.length ≥ 2 && ds.head? == some '0' then
        .error s!"leading zeros are not allowed on decimal literals: {String.ofList raw}"
      else .ok (k, raw, after)
    match rest with
    | 'L' :: r => checkLeadingZero .long (ds ++ ['L']) r
    | '.' :: afterDot =>
      match spanDigits Char.isDigit afterDot with
      | some (fs, r') =>
        match expPart 'e' 'E' r' with
        | some (ex, r'') => floatSuffix (ds ++ ['.'] ++ fs ++ ex) r''
        | none => floatSuffix (ds ++ ['.'] ++ fs) r'
      | none => checkLeadingZero .int ds rest
    | _ =>
      match expPart 'e' 'E' rest with
      | some (ex, r') => floatSuffix (ds ++ ex) r'
      | none =>
        if isBf16 rest then .error "unsupported in Babble Core: float literal"
        else match rest with
          | c :: r =>
            if c == 'd' || c == 'D' then floatSuffix (ds ++ [c]) r
            else if c == 'f' || c == 'F' then .error "unsupported in Babble Core: float literal"
            else checkLeadingZero .int ds rest
          | [] => checkLeadingZero .int ds rest

/-- Skip a `#( ... #)` comment, counting lines. -/
private def skipBlockComment : Nat → List Char → Nat → Except String (List Char × Nat)
  | 0, _, _ => .error "comment too long"
  | _ + 1, [], _ => .error "unterminated #( comment"
  | fuel + 1, c :: cs, line =>
    if c == '#' && cs.head? == some ')' then .ok (cs.tail, line)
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
    else if c == '#' && cs.head? == some '(' then
      match skipBlockComment (cs.length + 1) cs.tail line with
      | .ok (rest, line') => lexAux fuel rest line' col acc
      | .error e => .error e
    else if c == '#' then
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
