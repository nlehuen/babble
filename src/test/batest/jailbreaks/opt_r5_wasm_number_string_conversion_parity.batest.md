# Jailbreak : opt R5 WebAssembly number/string conversions diverge from the JVM
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true | Observed : parityDiff between interpret/O0/O1/O2 and wasm-O1/wasm-O2 -->

The WebAssembly 3.0 backend reimplements `"" + d` (`Double.toString`) and the `double(s)` / `float(s)` / `int(s)` / `long(s)` conversions, and diverges from the JVM on three inputs :

* subnormal doubles whose shortest decimal has one digit : the JVM prints the closest two-digit decimal (`4.9E-324`, `9.9E-324`, `9.9E-323`), Wasm pads the one-digit decimal (`5.0E-324`, `1.0E-323`, `1.0E-322`) ;
* hexadecimal floating-point strings (`0x1p3`, `0X1.8P1`), which `Double.parseDouble` / `Float.parseFloat` accept and Wasm rejects ;
* non-ASCII Unicode decimal digits (`٣`, `１２`), which `Integer.parseInt` / `Long.parseLong` accept (`Character.digit`) and Wasm rejects.

## Subnormal doubles print the closest two-digit decimal in every backend

```babble
for x in list(5.0e-324, 1.0e-323, 1.0e-322, 1.5e-323) then (println("" + x))
```

```stdout
4.9E-324
9.9E-324
9.9E-323
1.5E-323
```

## Hexadecimal floating-point strings convert in every backend

```babble
println("" + double("0x1p3") + " " + float("0X1.8P1"))
```

```stdout
8.0 3.0
```

## Unicode decimal digits convert to int and long in every backend

```babble
println("" + int("٣") + " " + long("١٢") + " " + int("１２"))
```

```stdout
3 12 12
```
