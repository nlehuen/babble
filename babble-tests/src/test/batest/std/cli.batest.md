# Layer 1 `std/cli` (`BIP083-D2`)

```babble
# babble preamble
def cli = import("std/cli")
def catchKind = fn io (g: fn io (): any?): cli.CliErrorKind? -> (
    try (g(); null) catch e: cli.CliError (e.kind)
)
```

```skip
interpreter-lean: stuck: No such name: import; unsupported: 'list'
```

## `ArgParser` flags, options, choices, clusters, `--` separator, and typed accessors

```babble
# babble large="tests full ArgParser happy-path flag/option/cluster/positional parsing and usage formatting"
def p = cli.ArgParser("Demo tool")
p.flag("verbose", "v", "Verbose logging").flag("force", "f", "Overwrite")
p.option("output", "o", "out.bin", "Output file").option("level", "l", "3", "Level")
p.option("seed", "", "42", "Seed").option("temp", "", "0.75", "Temp").option("gamma", "", "2.2", "Gamma")
p.option("mode", "m", "fast", "Mode", list("fast", "best"))
def res = p.parse(list("-vf", "--output=a.bin", "-l", "9", "--seed=9999999999", "--temp=0.5", "--gamma=1.8", "-m", "best", "--", "--not-a-flag", "123", "3.5"))
assert(not res.helpRequested() and res.has("verbose") and res.has("force") and res.has("output"))
assert(res.getString("output") == "a.bin" and res.getInt("level") == 9 and res.getLong("seed") == 9999999999L)
assert(res.getFloat("temp") == 0.5f and res.getDouble("gamma") == 1.8 and res.getString("mode") == "best")
assert(res.getString("missing", "def") == "def" and res.getInt("missing", 7) == 7 and res.getLong("missing", 8L) == 8L)
assert(res.getFloat("missing", 1.25f) == 1.25f and res.getDouble("missing", 2.5) == 2.5)
assert(res.positionalCount() == 3 and res.positionals() == list("--not-a-flag", "123", "3.5"))
assert(res.argStr(0) == "--not-a-flag" and res.argStr(9, "fb") == "fb" and res.argInt(1) == 123 and res.argInt(9, -1) == -1)
assert(res.argDouble(2) == 3.5 and res.argDouble(9, 1.5) == 1.5)
def res2 = p.parse(list("--verbose=true", "--force=false", "-h"))
assert(res2.helpRequested() and res2.has("verbose") and not res2.has("force") and res2.getString("output") == "out.bin")
def usage = p.usage("demo")
assert(usage.indexOf("Usage: demo [options]") >= 0 and usage.indexOf("--output <val>") >= 0 and usage.indexOf("--help") >= 0)
```

## `ArgParser` error kinds (`UNKNOWN_OPTION`, `MISSING_VALUE`, `INVALID_VALUE`)

```babble
# babble large="tests every CliErrorKind branch across parse and typed getters"
def p = cli.ArgParser()
p.flag("verbose", "v").option("count", "c", "1").option("mode", "m", "fast", "", list("fast", "best"))
assert(catchKind(fn io (): any? -> (p.parse(list("--nope")))) == cli.CliErrorKind.UNKNOWN_OPTION)
assert(catchKind(fn io (): any? -> (p.parse(list("-x")))) == cli.CliErrorKind.UNKNOWN_OPTION)
assert(catchKind(fn io (): any? -> (p.parse(list("-vc")))) == cli.CliErrorKind.UNKNOWN_OPTION)
assert(catchKind(fn io (): any? -> (p.parse(list("--count")))) == cli.CliErrorKind.MISSING_VALUE)
assert(catchKind(fn io (): any? -> (p.parse(list("-c")))) == cli.CliErrorKind.MISSING_VALUE)
assert(catchKind(fn io (): any? -> (p.parse(list("--verbose=maybe")))) == cli.CliErrorKind.INVALID_VALUE)
assert(catchKind(fn io (): any? -> (p.parse(list("--mode=slow")))) == cli.CliErrorKind.INVALID_VALUE)
def bad = p.parse(list("--count=abc", "notnum"))
assert(catchKind(fn io (): any? -> (bad.getInt("count"))) == cli.CliErrorKind.INVALID_VALUE)
assert(catchKind(fn io (): any? -> (bad.getLong("count"))) == cli.CliErrorKind.INVALID_VALUE)
assert(catchKind(fn io (): any? -> (bad.getFloat("count"))) == cli.CliErrorKind.INVALID_VALUE)
assert(catchKind(fn io (): any? -> (bad.getDouble("count"))) == cli.CliErrorKind.INVALID_VALUE)
assert(catchKind(fn io (): any? -> (bad.argInt(0))) == cli.CliErrorKind.INVALID_VALUE)
assert(catchKind(fn io (): any? -> (bad.argDouble(0))) == cli.CliErrorKind.INVALID_VALUE)
def p2 = cli.ArgParser()
p2.flag("", "q", "Quiet").option("", "n", "", "Count").option("only-long", "", "x", "Long only")
def r2 = p2.parse(list("-q", "-n", "5", "--only-long", "y", "--help"))
assert(r2.helpRequested() and r2.getString("only-long") == "y" and r2.argStr(-1, "fb") == "fb" and r2.argInt(-1, 3) == 3 and r2.argDouble(-1, 2.5) == 2.5)
assert(r2.positionalCount() == 0 and p2.usage("app").indexOf("-q") >= 0)
```

## Non-inlined `std/cli` helpers and long-flag edge paths (`literally`)

```babble
# babble large="exercises small std/cli accessors and long-flag/default-arg branches inside literally"
literally (
    def p = cli.ArgParser()
    p.flag("verbose").flag("quiet", "q").option("out").option("mode", "m", "fast")
    def r = p.parse(list("--verbose", "-q", "--out", "f.bin", "pos0"))
    assert(not r.helpRequested() and r.has("verbose") and r.has("quiet") and r.getString("out") == "f.bin" and r.getString("missing") == "")
    assert(r.positionalCount() == 1 and r.argStr(0) == "pos0" and r.argStr(-1) == "" and r.argStr(5, "d") == "d")
    def rHelp = p.parse(list("--help", "-"))
    assert(rHelp.helpRequested() and rHelp.positionalCount() == 1 and rHelp.argStr(0) == "-")
    assert(catchKind(fn io (): any? -> (literally (p.parse(list("-zx"))))) == cli.CliErrorKind.UNKNOWN_OPTION)
)
```
