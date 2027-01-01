# Axioms, Target Portability, and Code Generation Diagnostics (`E05xx`)

## E0501: Malformed or disallowed axiom declaration

An `axiom` declaration violates syntax, signature, or placement constraints (for example, declaring an unsupported target or malformed contract).

An axiom is also rejected when the bytecode of the method it describes contradicts it on every path that returns normally. For example, an axiom that leaves out `mut` is rejected for a method that always writes to a field of its receiver. If Babble merely cannot prove an axiom, it keeps it as trusted. Run `babble -axioms <class>` to see which facts are verified and which are trusted.

### Failing example

```babble fail=E0501
axiom unknown.target.MissingClass: class (
    def f: fn (): int
)
```

### Fixed example

```babble ok
def id = fn (x: int): int -> ( x )
id(1)
```

## E0502: Java interop unsupported on WebAssembly target

WebAssembly targets (`wasm-js`, `wasm-bare`) do not have a JVM and cannot access arbitrary `java.*` / `javax.*` classes or implement Java interfaces. Use portable Babble standard library modules (`std/...`) instead.

### Failing example

```babble wasm-fail=E0502
def f = java.io.File(".")
f.getName()
```

### Fixed example

```babble ok
def s = "portable"
s.length()
```

## E0503: Dynamic import unsupported on WebAssembly target

WebAssembly builds link all modules closed-world ahead of time, so `import(expr)` with a non-constant module path is not supported on WebAssembly targets.

### Failing example

```babble wasm-fail=E0503
def load = fn io (name: string): any -> ( import(name) )
load("std/math")
```

### Fixed example

```babble ok
def math = import("std/math")
math.abs(-5)
```

## E0504: Feature unsupported on WebAssembly target

A host-only or target-specific feature (such as `println` or `args` on `wasm-bare`) is unavailable on the selected WebAssembly target.

### Failing example

```babble wasm-bare-fail=E0504
println("hello")
```

### Fixed example

```babble ok
def compute = fn (x: int): int -> ( x * 2 )
compute(21)
```

## E0510: Code generation limit exceeded

A single compiled function or class exceeded a backend bytecode size or constant-pool limit. Split large functions or modules into smaller helpers.

### Fixed example

```babble ok
def partA = fn (x: int): int -> ( x + 1 )
def partB = fn (x: int): int -> ( partA(x) * 2 )
partB(5)
```
