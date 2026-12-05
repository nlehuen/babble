# Jailbreak: interop J2 Java interop fallbacks return mut capabilities on shared receivers

<!-- Surface: interop (J2) | Severity: S2 (shared Java ArrayList and Exception mutated via iterator() and getStackTrace()) | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

`JavaCallLowering` unconditionally assigns `MUT_BORROWED` to `iterator()` (`line 778`) and falls
back to `MUT_SHARED` on unannotated Java getters (`line 825`) without viewpoint-adapting against a
`CONST_SHARED` (`shared`) receiver. Calling `fxs.iterator().remove()` mutates a frozen
`shared java.util.ArrayList`, and `ex.getStackTrace().set(...)` mutates the array returned from a
`shared java.lang.Exception`.

## Calling iterator().remove() on a shared ArrayList must be rejected

```babble
def xs = java.util.ArrayList of int ()
xs.add(1); xs.add(2)
def fxs: shared java.util.ArrayList of int = freeze(move(xs))
def it = fxs.iterator()
it.next()
it.remove()
assert(fxs.size() == 2)
```

```error
# error regex
.*(Cannot call mut method|const|shared|mut).*
```

## Mutating getStackTrace() array returned from a shared Exception must be rejected

```babble
def ex: shared java.lang.Exception = freeze(java.lang.Exception("boom"))
def st = ex.getStackTrace()
if st.size() > 0 then (
    st.set(0, java.lang.StackTraceElement("C", "m", "F.java", 1))
)
assert(st.get(0).getClassName() != "C")
```

```error
# error regex
.*(Cannot call mut method|const|shared|mut).*
```
