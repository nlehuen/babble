# Jailbreak: interop J3 interpreter picks a Java overload from a null runtime value instead of the static type

<!-- Surface: interop (J3) | Severity: S0 (interpret throws NullPointerException from String.valueOf(char[]) or reports an ambiguous call, while O0/O1/O2 call valueOf(Object) and print "null") | Repro: POST /crib?modes=all&fresh=true -->

## String.valueOf of a null any? calls valueOf(Object) in every mode

```babble
def f = fn volatile (x: any?): string -> (java.lang.String.valueOf(x))
println(f(null))
println(f(1))
```

```stdout
null
1
```

## String.valueOf of a null string? calls valueOf(Object) in every mode

```babble
def x: string? = null
println(java.lang.String.valueOf(x))
```

```stdout
null
```
