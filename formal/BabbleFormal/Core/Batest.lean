/-
  BabbleFormal.Core.Batest
  Run the `.batest.md` specifications (`BIP029`) with the Lean reference interpreter
  (`BIP046-P3`): the same oracle as `BatestTestCase`, whose expected `stdout` and `error` blocks
  every JVM and Wasm backend already satisfies.

  The reader follows `BatestV2Parser`: `##` headings start cases, fenced blocks carry an optional
  first-line directive (`;; babble preamble`, `;; babble session`, `# error regex`,
  `# stdout backend:jvm`, ...), and a case's program is the file preamble, a newline, and its
  `babble` block. Outcomes are normalized as `BatestRunner` does: stdout is stripped, and
  `Assertion failed at line N: ` becomes `Assertion failed: `.

  A case is `pass`, `fail`, or `skip` with a reason. Cases the core cannot judge are skipped:
  features outside Babble Core, sessions, regex expectations, expected static diagnostics, and
  expected errors that only the Java front end raises (the core has no type checker; see
  `isRuntimeError`).
-/
import BabbleFormal.Core.Run

namespace BabbleFormal.Core.Batest

/-- An expected text block. With `anyOf` (an `error-any` block, `BIP096-D7`), each line of `text`
is one accepted error. -/
structure Expect where
  text : String
  regex : Bool
  anyOf : Bool := false
  deriving Repr, Inhabited

/-- Whether an error block accepts the message `m`. -/
def Expect.accepts (e : Expect) (m : String) : Bool :=
  if e.anyOf then (e.text.splitOn "\n").any (·.trimAscii.toString == m) else e.text == m

structure Case where
  name : String
  line : Nat
  code : String := ""
  /-- Number of `babble` blocks (more than one needs `;; babble session`). -/
  inputs : Nat := 0
  session : Bool := false
  stdout : Option Expect := none
  error : Option Expect := none
  /-- A `diagnostic` block that is not a warning: the case must fail to compile. -/
  expectsDiagnostic : Bool := false
  /-- A `stacktrace` block: the case must end with an uncaught exception. -/
  expectsStacktrace : Bool := false
  deriving Repr, Inhabited

structure File where
  preamble : String := ""
  hasModules : Bool := false
  cases : Array Case := #[]
  deriving Inhabited

/-- The fence `` ```kind `` at the start of `line` (at most 3 leading spaces): its backtick count
and kind, or `none`. -/
def fenceOpen (line : String) : Option (Nat × String) :=
  let cs := line.toList
  let (sp, rest) := cs.span (· == ' ')
  if sp.length > 3 then none
  else
    let (ticks, rest) := rest.span (· == '`')
    if ticks.length < 3 then none
    else
      let kind := String.ofList (rest.takeWhile (fun c => c != ' ' && c != '\t'))
      if kind.isEmpty then none else some (ticks.length, kind)

def isClosingFence (line : String) (n : Nat) : Bool :=
  let cs := line.toList
  let (sp, rest) := cs.span (· == ' ')
  let (ticks, rest) := rest.span (· == '`')
  sp.length ≤ 3 && ticks.length ≥ n && rest.all (fun c => c == ' ' || c == '\t')

/-- Split a fenced body into its directive tokens (`;; kind opts` / `# kind opts`) and its text. -/
def splitDirective (kind : String) (body : List String) : List String × String :=
  let tok := if kind == "hir" || kind == "wat" || kind == "jvm" then ";;" else "#"
  let pre := s!"{tok} {kind} "
  match body with
  | first :: rest =>
    if first.startsWith pre then
      ((first.drop pre.length).toString.splitOn " " |>.filter (· ≠ ""), "\n".intercalate rest)
    else ([], "\n".intercalate body)
  | [] => ([], "")

/-- A case's program without its leading `# skip <engines>: <reason>` declarations (`BIP067-D2`),
which are metadata, as `BatestV2Parser` drops them. -/
def stripSkipLines (text : String) : String :=
  let rest := (text.splitOn "\n").dropWhile (fun l => l.startsWith "# skip ")
  ("\n".intercalate rest).trimAscii.toString

/-- Parse a `.batest.md` file. -/
def parseFile (src : String) : File := Id.run do
  let lines := (src.replace "\r\n" "\n").splitOn "\n" |>.toArray
  let mut file : File := {}
  let mut cur : Option Case := none
  let mut i := 0
  for _ in [0:lines.size] do
    if i ≥ lines.size then break
    let line := lines[i]!
    match fenceOpen line with
    | some (n, kind) =>
      -- Collect the body up to the closing fence.
      let mut body : Array String := #[]
      let mut j := i + 1
      for _ in [0:lines.size] do
        if j ≥ lines.size then break
        if isClosingFence lines[j]! n then break
        body := body.push lines[j]!
        j := j + 1
      i := j + 1
      let (opts, text) := splitDirective kind body.toList
      let text := text.trimAscii.toString
      match cur with
      | none =>
        if kind == "babble" then
          if opts.contains "preamble" then file := { file with preamble := text }
          else if opts.any (·.startsWith "module=") then file := { file with hasModules := true }
      | some c =>
        let wasm := opts.contains "backend:wasm"
        let expect : Expect := { text, regex := opts.contains "regex" }
        let c := match kind with
          | "babble" =>
            if opts.contains "equivalent" then c
            else if opts.any (·.startsWith "module=") then c
            else { c with code := if c.inputs == 0 then stripSkipLines text else text,
                          inputs := c.inputs + 1,
                          session := c.session || opts.contains "session" }
          | "stdout" => if wasm then c else { c with stdout := some expect }
          | "error" => if wasm then c else { c with error := some expect }
          | "error-any" => { c with error := some { expect with anyOf := true } }
          | "diagnostic" =>
            let hasDiagError :=
              (text.splitOn "\n").any (fun l =>
                l.startsWith "error[" || l.startsWith "error:")
            if hasDiagError then { c with expectsDiagnostic := true } else c
          | "stacktrace" => { c with expectsStacktrace := true }
          | _ => c
        cur := some c
    | none =>
      if line.startsWith "## " || line == "##" then
        if let some c := cur then file := { file with cases := file.cases.push c }
        cur := some { name := (line.drop 2).trimAscii.toString, line := i + 1 }
      i := i + 1
  if let some c := cur then file := { file with cases := file.cases.push c }
  return file

/-- `BatestRunner.normalizeMessage` for the messages the core produces. -/
def normalizeError (msg : String) : String :=
  let m := msg.trimAscii.toString
  let pre := "Assertion failed at line "
  if m.startsWith pre then
    let rest := (m.drop pre.length).toString
    match rest.splitOn ": " with
    | _ :: tail => "Assertion failed: " ++ ": ".intercalate tail
    | [] => m
  else m

/-- Whether an expected error is one the program raises at run time (so the core must raise it
too), rather than a diagnostic of the Java front end, which the core does not model: Java
throwables, assertion failures, stack overflows, and messages the program itself spells out. -/
def isRuntimeError (expected source : String) : Bool :=
  ["java.", "Assertion failed", "Stack overflow"].any (fun p => expected.startsWith p)
    || (source.splitOn expected).length > 1

/-- The default step bound for specifications: loops of two million iterations, twice the
deepest self tail recursion of `functions/tail_calls.batest.md`. -/
def batestFuel : Nat := 2000000

inductive Verdict where
  | pass
  | fail (why : String)
  | skip (reason : String)
  deriving Repr, Inhabited

def Verdict.isPass : Verdict → Bool | .pass => true | _ => false
def Verdict.isFail : Verdict → Bool | .fail _ => true | _ => false

/-- The program of a case: the file preamble, a newline, and the case's `babble` block. -/
def Case.source (f : File) (c : Case) : String :=
  if f.preamble.isEmpty then c.code else f.preamble ++ "\n" ++ c.code

/-- The reason a case is out of scope for the core, before running it. -/
def preSkip (f : File) (c : Case) : Option String :=
  if c.session || c.inputs > 1 then some "session"
  else if c.inputs == 0 then some "no babble block"
  else if c.stdout.any (·.regex) || c.error.any (·.regex) then some "regex expectation"
  else if c.expectsDiagnostic then some "expects a compile-time diagnostic"
  else if f.hasModules && (f.preamble ++ c.code).contains "import" then some "virtual modules"
  else none

/-- Judge one case. When it expects an error that is not evidently a run-time one, anything but
that very error means the Java front end rejects the program, which the core cannot check. -/
def runCase (f : File) (c : Case) (fuel : Nat := batestFuel) : Verdict :=
  match preSkip f c with
  | some r => .skip r
  | none =>
    let src := c.source f
    let (out, outcome) := run src fuel
    let out := out.trimAscii.toString
    let expOut := (c.stdout.map (·.text)).getD ""
    let stdoutOk := out == expOut
    let stdoutWhy := s!"stdout mismatch: expected <{expOut}> but was <{out}>"
    let frontEnd := c.error.any (fun e => !e.anyOf && !isRuntimeError e.text src)
    match outcome with
    | .uncaught m =>
      let m := normalizeError m
      match c.error with
      | some e =>
        -- A front end rejecting the program prints nothing: the core can only judge the message.
        if e.accepts m then
          (if stdoutOk then .pass else if frontEnd then .skip "expects a front-end error"
           else .fail stdoutWhy)
        else if frontEnd then .skip "expects a front-end error"
        else .fail s!"error mismatch: expected <{e.text}> but was <{m}>"
      | none =>
        if c.expectsStacktrace then (if stdoutOk then .pass else .fail stdoutWhy)
        else .fail s!"unexpected error <{m}>"
    | _ =>
      if frontEnd then .skip "expects a front-end error"
      else match outcome with
      | .parseError m =>
        if (m.splitOn "unsupported in Babble Core: ").length > 1 then
          .skip ("unsupported: " ++ ((m.splitOn "unsupported in Babble Core: ").getLast!))
        else .fail s!"parse error: {m}"
      | .stuck m =>
        if m.startsWith "unsupported in Babble Core: " then
          .skip ("unsupported: " ++ (m.drop "unsupported in Babble Core: ".length).toString)
        else .skip s!"stuck: {m}"
      | .outOfFuel => .fail "out of fuel"
      | _ =>
        match c.error with
        | some e => .fail s!"expected error <{e.text}> but the program succeeded (stdout <{out}>)"
        | none =>
          if c.expectsStacktrace then .fail "expected an uncaught exception"
          else if stdoutOk then .pass else .fail stdoutWhy

end BabbleFormal.Core.Batest
