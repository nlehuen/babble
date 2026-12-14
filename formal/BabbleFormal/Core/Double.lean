/-
  BabbleFormal.Core.Double
  Babble's `double` (IEEE-754 binary64) at the edges the JVM fixes exactly (`BIP046-P3`):

  * `ofRat`: correctly rounded (round-half-even) conversion of an exact non-negative rational,
    used for decimal literals (`Double.parseDouble`) and for `int`/`long` to `double` widening.
  * `toJavaString`: Java's `Double.toString` (JDK 19+, Raffaello Giulietti's shortest-decimal
    specification), which `print`, `println` and string concatenation use.

  Arithmetic itself (`+ - * /`, comparisons) is Lean's `Float`, which is IEEE-754 binary64 with
  round-to-nearest-even, as on the JVM. Everything here works on exact `Nat` arithmetic over the
  bit pattern (`Float.toBits`/`Float.ofBits`) so that it does not depend on the C library.
-/

namespace BabbleFormal.Core.Double

/-- A non-negative rational `num / den` (`den > 0`), compared by cross-multiplication. -/
structure Q where
  num : Nat
  den : Nat
  deriving Repr, Inhabited

namespace Q

/-- `m · 2^e`. -/
def ofDyadic (m : Nat) (e : Int) : Q :=
  if 0 ≤ e then ⟨m * 2 ^ e.toNat, 1⟩ else ⟨m, 2 ^ (-e).toNat⟩

/-- `s · 10^i`. -/
def ofDecimal (s : Nat) (i : Int) : Q :=
  if 0 ≤ i then ⟨s * 10 ^ i.toNat, 1⟩ else ⟨s, 10 ^ (-i).toNat⟩

def lt (a b : Q) : Bool := a.num * b.den < b.num * a.den
def le (a b : Q) : Bool := a.num * b.den ≤ b.num * a.den

/-- `|a - b|`. -/
def absDiff (a b : Q) : Q :=
  let x := a.num * b.den
  let y := b.num * a.den
  ⟨if x ≥ y then x - y else y - x, a.den * b.den⟩

/-- `⌊a / 10^i⌋` and whether the division was exact. -/
def floorDivPow10 (a : Q) (i : Int) : Nat × Bool :=
  let n := if 0 ≤ i then a.num else a.num * 10 ^ (-i).toNat
  let d := if 0 ≤ i then a.den * 10 ^ i.toNat else a.den
  (n / d, n % d == 0)

end Q

/-- Number of decimal digits of a positive natural number. -/
def numDigits (n : Nat) : Nat := (toString n).length

/-! ## Decoding and encoding binary64 -/

/-- A decoded binary64 value. A finite non-zero magnitude is `m · 2^e`. -/
inductive Decoded where
  | nan
  | inf (neg : Bool)
  | zero (neg : Bool)
  | finite (neg : Bool) (m : Nat) (e : Int) (biasedExp : Nat)
  deriving Repr

def decode (f : Float) : Decoded :=
  let bits := f.toBits.toNat
  let neg := bits / 2 ^ 63 == 1
  let biased : Nat := (bits / 2 ^ 52) % 2048
  let frac := bits % 2 ^ 52
  if biased == 2047 then
    if frac == 0 then .inf neg else .nan
  else if biased == 0 then
    if frac == 0 then .zero neg else .finite neg frac (-1074) 0
  else
    .finite neg (frac + 2 ^ 52) ((biased : Int) - 1075) biased

/-- Assemble a binary64 from its sign, biased exponent and fraction fields. -/
def encode (neg : Bool) (biased frac : Nat) : Float :=
  Float.ofBits (UInt64.ofNat ((if neg then 2 ^ 63 else 0) + biased * 2 ^ 52 + frac))

def posInf : Float := encode false 2047 0
def negInf : Float := encode true 2047 0
def nan : Float := encode false 2047 (2 ^ 51)
def negZero : Float := encode true 0 0

/-- `⌊log2 (num / den)⌋` for `num, den > 0`. -/
def floorLog2 (q : Q) : Int :=
  let est : Int := (q.num.log2 : Int) - (q.den.log2 : Int)
  -- `est - 1 ≤ ⌊log2 q⌋ ≤ est`; test whether `2^est ≤ q`.
  if Q.le (Q.ofDyadic 1 est) q then est else est - 1

/-- The binary64 nearest to `±q` (round half to even), overflowing to infinity. -/
def ofRat (neg : Bool) (q : Q) : Float :=
  if q.num == 0 then (if neg then negZero else encode false 0 0)
  else
    -- Scale so that the significand has 53 bits: `2^52 ≤ q / 2^e < 2^53`, or `e = -1074`.
    let e0 := floorLog2 q - 52
    let e := if e0 < -1074 then -1074 else e0
    let (n, d) := if 0 ≤ e then (q.num, q.den * 2 ^ e.toNat) else (q.num * 2 ^ (-e).toNat, q.den)
    let m0 := n / d
    let r := n % d
    let m := if 2 * r > d || (2 * r == d && m0 % 2 == 1) then m0 + 1 else m0
    -- Rounding may carry into a 54th bit.
    let (m, e) := if m == 2 ^ 53 then (2 ^ 52, e + 1) else (m, e)
    if m < 2 ^ 52 then encode neg 0 m
    else
      let biased := e + 1075
      if biased ≥ 2047 then encode neg 2047 0
      else encode neg biased.toNat (m - 2 ^ 52)

/-- `x` as a binary64 (Java's `(double) x` for `int` and `long`). -/
def ofInt (x : Int) : Float := ofRat (x < 0) ⟨x.natAbs, 1⟩

private def hexDigitVal (c : Char) : Option Nat :=
  if c.isDigit then some (c.toNat - '0'.toNat)
  else if 'a' ≤ c && c ≤ 'f' then some (c.toNat - 'a'.toNat + 10)
  else if 'A' ≤ c && c ≤ 'F' then some (c.toNat - 'A'.toNat + 10)
  else none

/-- Parse a Babble/Java floating-point literal body (decimal `digits[.digits][(e|E)[+-]digits]` or
hexadecimal `0x<hex>[.<hex>](p|P)[+-]<digits>`, with `_` digit separators and an optional trailing
`d`/`D`), correctly rounded as `Double.parseDouble` does. -/
def parseLiteral (text : String) : Option Float := do
  let cs := text.toList.filter (· != '_')
  let cs := match cs.reverse with
    | c :: rest => if c == 'd' || c == 'D' then rest.reverse else cs
    | [] => cs
  match cs with
  | '0' :: x :: hexRest =>
    if x == 'x' || x == 'X' then
      let (mantissa, expPart) := hexRest.span (fun c => c != 'p' && c != 'P')
      let (intPart, fracPart) := mantissa.span (· != '.')
      let fracDigits ← match fracPart with
        | [] => some []
        | '.' :: ds => if ds.isEmpty then none else some ds
        | _ => none
      let digits := intPart ++ fracDigits
      if digits.isEmpty then none
      let mant ← digits.foldlM (fun acc c => do
        let d ← hexDigitVal c
        pure (acc * 16 + d)) 0
      let exp : Int ← match expPart with
        | _ :: rest =>
          let (sign, ds) := match rest with
            | '-' :: ds => (-1, ds)
            | '+' :: ds => (1, ds)
            | ds => (1, ds)
          if ds.isEmpty || !ds.all Char.isDigit then none
          else some (sign * (ds.foldl (fun acc c => acc * 10 + (c.toNat - '0'.toNat)) 0 : Nat))
        | [] => none
      let e2 : Int := exp - 4 * (fracDigits.length : Int)
      if mant == 0 then return encode false 0 0
      else if e2 + (mant.log2 : Int) > 2100 then return posInf
      else if e2 + (mant.log2 : Int) < -2100 then return encode false 0 0
      else return ofRat false (Q.ofDyadic mant e2)
    else pure ()
  | _ => pure ()
  let (mantissa, expPart) := cs.span (fun c => c != 'e' && c != 'E')
  let (intPart, fracPart) := mantissa.span (· != '.')
  let fracDigits := match fracPart with
    | '.' :: ds => ds
    | _ => []
  let digits := intPart ++ fracDigits
  if digits.isEmpty || !digits.all Char.isDigit then none
  let mant := digits.foldl (fun acc c => acc * 10 + (c.toNat - '0'.toNat)) 0
  let exp : Int ← match expPart with
    | [] => some 0
    | _ :: rest =>
      let (sign, ds) := match rest with
        | '-' :: ds => (-1, ds)
        | '+' :: ds => (1, ds)
        | ds => (1, ds)
      if ds.isEmpty || !ds.all Char.isDigit then none
      else some (sign * (ds.foldl (fun acc c => acc * 10 + (c.toNat - '0'.toNat)) 0 : Nat))
  let e10 := exp - fracDigits.length
  -- Literals far outside the binary64 range round to 0 or infinity; clamp the exponent so the
  -- exact arithmetic stays small.
  if mant == 0 then some (encode false 0 0)
  else if e10 + numDigits mant > 400 then some posInf
  else if e10 + numDigits mant < -400 then some (encode false 0 0)
  else some (ofRat false (Q.ofDecimal mant e10))

/-! ## `Double.toString` -/

/-- The decimal `s · 10^i` (`s` not a multiple of 10 unless zero). -/
structure Dec where
  s : Nat
  i : Int
  deriving Repr, Inhabited

/-- Java's selection of the decimal that `Double.toString` renders for a finite positive
`v = m · 2^e`: among the decimals that round to `v`, those of minimal length `n` (or of length 1
or 2 when `n = 1`), the one closest to `v`, ties to an even significand. -/
def shortestDecimal (m : Nat) (e : Int) (biased : Nat) : Dec := Id.run do
  let v := Q.ofDyadic m e
  -- The rounding interval [low, high] (bounds included iff `m` is even: round half to even).
  let asym := m == 2 ^ 52 && biased > 1
  let low := if asym then Q.ofDyadic (4 * m - 1) (e - 2) else Q.ofDyadic (2 * m - 1) (e - 1)
  let high := Q.ofDyadic (2 * m + 1) (e - 1)
  let incl := m % 2 == 0
  -- ⌊log10 v⌋.
  let est : Int := (numDigits v.num : Int) - (numDigits v.den : Int)
  let ev := if Q.le (Q.ofDecimal 1 est) v then est else est - 1
  -- The decimals of length `n` whose significand lies within the rounding interval.
  let candidates := fun (n : Nat) => Id.run do
    let mut out : Array Dec := #[]
    for di in [0:4] do
      let i : Int := ev - n + 2 - di
      let (lq, lExact) := Q.floorDivPow10 low i
      let (hq, hExact) := Q.floorDivPow10 high i
      let smin := if lExact && incl then lq else lq + 1
      let smax := if hExact && !incl then hq - 1 else hq
      let lo := max smin (10 ^ (n - 1))
      let hi := min smax (10 ^ n - 1)
      if lo ≤ hi then
        for k in [0:hi - lo + 1] do
          let s := lo + k
          if s % 10 != 0 then out := out.push ⟨s, i⟩
    return out
  let mut chosen : Array Dec := #[]
  for n in [1:18] do
    let c := candidates n
    if !c.isEmpty then
      chosen := if n == 1 then c ++ candidates 2 else c
      break
  let mut best : Dec := chosen[0]!
  for d in chosen do
    let dd := Q.absDiff (Q.ofDecimal d.s d.i) v
    let db := Q.absDiff (Q.ofDecimal best.s best.i) v
    if Q.lt dd db || (Q.le dd db && Q.le db dd && d.s % 2 == 0 && best.s % 2 == 1) then
      best := d
  return best

/-- Render a decimal `s · 10^i` the way `Double.toString` does. -/
def formatDec (d : Dec) : String :=
  let digits := toString d.s
  let n := digits.length
  let e : Int := n + d.i - 1
  if -3 ≤ e && e < 0 then
    "0." ++ String.ofList (List.replicate (-(n + d.i)).toNat '0') ++ digits
  else if 0 ≤ e && e < 7 then
    if 0 ≤ d.i then digits ++ String.ofList (List.replicate d.i.toNat '0') ++ ".0"
    else
      let k := (n + d.i).toNat
      String.ofList (digits.toList.take k) ++ "." ++ String.ofList (digits.toList.drop k)
  else
    let mant := if n == 1 then digits ++ ".0"
      else String.ofList (digits.toList.take 1) ++ "." ++ String.ofList (digits.toList.drop 1)
    mant ++ "E" ++ toString e

/-- Java's `Double.toString(f)`. -/
def toJavaString (f : Float) : String :=
  match decode f with
  | .nan => "NaN"
  | .inf neg => if neg then "-Infinity" else "Infinity"
  | .zero neg => if neg then "-0.0" else "0.0"
  | .finite neg m e biased =>
    (if neg then "-" else "") ++ formatDec (shortestDecimal m e biased)

end BabbleFormal.Core.Double
