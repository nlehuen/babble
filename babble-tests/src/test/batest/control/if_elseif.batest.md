# if / then / else / else if chains, branch type joins, nullable if-without-else, any? truthiness, and statement-position ifs

References: BIP008 (unions, nullables), BIP012 (factored ifExpr), BIP025 (statement-position lowering)

## Case 1

```babble
def grade = fn (n: int): string -> (
    if n >= 90 then (
        "A"
    ) else if n >= 80 then (
        "B"
    ) else if n >= 70 then (
        "C"
    ) else (
        "F"
    )
)
assert(grade(95) == "A")
assert(grade(83) == "B")
assert(grade(71) == "C")
assert(grade(40) == "F")
```

## Case 2

```babble
def classify = fn (x: int): int -> (
    (if x < 0 then ( 10 ) else if x == 0 then ( 20 ) else ( 30 )) + 1
)
assert(classify(-1) == 11)
assert(classify(0) == 21)
assert(classify(5) == 31)
```

## Case 3

```babble
;; skip verifier-lean: outside the fragment: comparison with null
def maybe = fn (flag: bool): int? -> (
    if flag then ( 42 )
)
assert(maybe(true) == 42)
assert(maybe(false) == null)
```

## Case 4

```babble
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: unsupported: 'string'
def mix = fn (flag: bool): double -> (
    if flag then ( 1 ) else ( 2.5 )
)
assert(mix(true) == 1.0)
assert(string(classof(mix(true))) == "java.lang.Double")
assert(mix(false) == 2.5)
```

## Truthiness of any? values: 0, 0.0, and null are falsy; non-zero numbers and strings are truthy

```babble
;; skip verifier-lean: Featherweight stuck on a condition that is not a boolean
def box = fn (v: any?): any? -> ( v )
def truthy = fn (v: any?): bool -> ( if v then ( true ) else ( false ) )
assert(not truthy(box(0)))
assert(truthy(box(1)))
assert(not truthy(box(0.0)))
assert(truthy(box(-0.5)))
assert(not truthy(box(null)))
assert(truthy(box("ok")))
```

## Case 6

```babble
def f = fn (x: int) -> ( if x == 1 then ( 10 ) else ( "ten" ) )
def r: int | string = f(1)
assert(r == 10)
assert(f(2) == "ten")
```

## Statement-position ifs: break and continue inside a loop

```babble
def f = fn (n: int): double -> (
    var acc: double = 0.0
    var i: int = 0
    while i < n then (
        i = i + 1
        if i mod 2 == 0 then (continue)
        if i > 7 then (acc = acc + 100.0; break)
        acc = acc + i
    )
    acc
)
println(f(5))
println(f(20))
```

```stdout
9.0
116.0
```

## Statement-position ifs: return and throw from a branch

```babble
;; skip interpreter-lean: stuck: Type error: cannot throw object
def Err = record (msg: string) ()
def g = fn (x: double): double -> (
    var y: double = x
    if x < 0.0 then (y = -x; return y * 10.0)
    if x > 100.0 then (throw Err("big")) else (y = y + 0.5)
    y
)
println(g(-2.0))
println(g(3.0))
try (g(200.0)) catch e: Err then (println("caught " + e.msg))
```

```stdout
20.0
3.5
caught big
```

## Statement-position ifs: a discarded value keeps its effects and exceptions

```babble
var log: string = ""
def eff = fn io (s: string, v: double): double -> (log = log + s; v)
def h = fn io (b: bool, d: int): double -> (
    var t: double = 0.0
    if b then (t = eff("a", 1.5)) else (eff("b", 2.5))
    if b then (eff("c", 10 // d))
    t
)
println(h(true, 2))
println(h(false, 1))
try (h(true, 0)) catch _ then (println("div"))
println(log)
```

```stdout
1.5
0.0
div
acba
```

## Statement-position ifs: try, catch and finally inside a branch

```babble
;; skip interpreter-lean: stuck: Type error: cannot throw object
var trace: string = ""
def Err = record (msg: string) ()
def k = fn io (b: bool): int -> (
    var n: int = 1
    if b then (
        try (n = n + 1; if n > 1 then (throw Err("x"))) catch e: Err then (trace = trace + e.msg) finally (trace = trace + "fin")
    )
    n
)
println(k(true))
println(k(false))
println(trace)
```

```stdout
2
1
xfin
```
