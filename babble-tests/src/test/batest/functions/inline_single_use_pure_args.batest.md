# InlinePass single-use pure argument substitution across control flow and patterns (`BIP061-I2`)

```babble
;; babble preamble
def Pt = record (x: int, y: int) ()
def Box = class (def s: string) (def at = fn (p: int): char -> (this.s.charAt(p)))
```

```skip
babblebabble: uses Java classes
interpreter-lean: unsupported: type char; unsupported: char literal
```

## Single-use pure Java arg in if and logic

```babble
def fIfC = fn (p: int): int -> (if p > 0 then (1) else (2))
def fIfB = fn (c: bool, p: int): int -> (if c then (p + 1) else (0))
def fLog = fn (c: bool, p: int): bool -> (c and p > 0)
def run = fn (a: int, c: bool): bool -> (
    fIfC(java.lang.Math.abs(a)) == 1 and fIfB(c, java.lang.Math.abs(a)) == 4 and fLog(c, java.lang.Math.abs(a))
)
assert(run(-3, true))
```

## Single-use pure Java arg double-use abort

```babble
def f2 = fn (p: int): int -> (p + p)
def run = fn (a: int): bool -> (f2(java.lang.Math.abs(a)) == 6)
assert(run(-3))
```

## Single-use pure Java arg across scalar match patterns

```babble
def fM1 = fn (s: int, p: int): int -> (
    match s case (p + 1) | (p + 2) then (10) case < p then (20) case p..(p + 5) then (30) else (0)
)
def run = fn (a: int): bool -> (
    fM1(6, java.lang.Math.abs(a)) == 10 and fM1(2, java.lang.Math.abs(a)) == 20 and fM1(8, java.lang.Math.abs(a)) == 30
)
assert(run(-5))
```

## Single-use pure Java arg across membership match pattern and guard

```babble
def fM2 = fn (s: int, xs: const list of int, p: int): int -> (match s case in xs if s == p then (1) else (0))
def run = fn (a: int): bool -> (fM2(5, list.of(5, 6), java.lang.Math.abs(a)) == 1)
assert(run(-5))
```

## Single-use pure Java arg across record and sequence match destructuring

```babble
def fRec = fn (pt: Pt, p: int): int -> (match pt case is Pt(def x, (p + 1)) then (x) else (-1))
def fSeq = fn (xs: const array of int, p: int): int -> (match xs case is array(def h, (p + 1)) then (h) else (-1))
def run = fn (a: int): bool -> (
    fRec(Pt(9, 4), java.lang.Math.abs(a)) == 9 and fSeq((array of int).of(7, 4), java.lang.Math.abs(a)) == 7
)
assert(run(-3))
```

## Single-use pure Java arg across safe call receiver and body

```babble
def fSafe = fn (s: string?, p: int): int -> (def k = s?.length(); (if k != null then (k) else (0)) + p)
def run = fn (a: int, s: string?): bool -> (fSafe(s, java.lang.Math.abs(a)) == 5 and fSafe(null, java.lang.Math.abs(a)) == 3)
assert(run(-3, "hi"))
```

## Single-use pure Java arg across while and counted range for

```babble
def fW = fn (p: int): int -> (var i = 0; while i < p then (i += 1); i)
def fFR = fn (p: int): int -> (var s = 0; for i in 0..<p then (s += i); s)
def run = fn (a: int): bool -> (fW(java.lang.Math.abs(a)) == 3 and fFR(java.lang.Math.abs(a)) == 3)
assert(run(-3))
```

## Single-use pure Java arg across iterable for and literally

```babble
def fFI = fn (xs: const list of int, p: int): int -> (var s = 0; for x in xs then (s += x + p); s)
def fL = fn (p: int): int -> (literally (p + 1))
def run = fn (a: int): bool -> (fFI(list.of(1, 2), java.lang.Math.abs(a)) == 9 and fL(java.lang.Math.abs(a)) == 4)
assert(run(-3))
```

## Single-use pure Java arg across throwing statements, instance Java calls, and blocks

```babble
def fJava = fn (s: string, p: int): char -> (s.charAt(p))
def fBlk = fn (d: int, p: int): int -> (def q = 10 // d; q + p)
def fSArg = fn (b: Box?, p: int): char? -> (b?.at(p))
def run = fn (a: int, s: string): bool -> (
    fJava(s, java.lang.Math.abs(a)) == 'c' and fBlk(2, java.lang.Math.abs(a)) == 7 and fSArg(Box("abcb"), java.lang.Math.abs(a)) == 'c'
)
assert(run(-2, "abca"))
```
