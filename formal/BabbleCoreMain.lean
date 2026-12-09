/-
  `babble-core`: run Babble programs with the Lean reference interpreter (`BIP046-P3`).

    lake exe babble-core [--fuel N] script.ba
    lake exe babble-core --batest [--verbose] [--min-pass N] (file.batest.md | dir)...

  Script mode prints the program's standard output. An uncaught exception is reported on
  standard error as `error: <message>` (exit code 1); a program outside Babble Core, or one that
  runs out of fuel, exits with code 2; a parse error with code 3.

  `--batest` runs the `.batest.md` specifications (directories recursively, except the
  quarantined `jailbreaks/`) and prints every failing case, then a summary with the reasons for
  skipped cases. It exits with code 1 if a case fails or if fewer than `--min-pass` cases pass.
-/
import BabbleFormal.Core
import Std.Data.HashMap

open BabbleFormal.Core

def usage : String :=
  "usage: babble-core [--fuel N] script.ba\n" ++
  "       babble-core --batest [--verbose] [--min-pass N] (file.batest.md | dir)..."

/-- `.batest.md` files under `path`, sorted, without `jailbreaks/`. -/
def batestFiles (path : System.FilePath) : IO (Array System.FilePath) := do
  if ← path.isDir then
    let all ← path.walkDir (fun p => pure (p.fileName != some "jailbreaks"))
    let fs := all.filter (fun p => p.toString.endsWith ".batest.md")
    return fs.qsort (fun a b => a.toString < b.toString)
  else return #[path]

def runBatest (paths : List String) (verbose : Bool) (minPass : Nat) (fuel : Nat) : IO UInt32 := do
  let mut files : Array System.FilePath := #[]
  for p in paths do
    files := files ++ (← batestFiles p)
  let mut pass := 0
  let mut fail := 0
  let mut skip := 0
  let mut reasons : Std.HashMap String Nat := {}
  for path in files do
    let f := Batest.parseFile (← IO.FS.readFile path)
    let mut filePass := 0
    for c in f.cases do
      match Batest.runCase f c fuel with
      | .pass =>
        pass := pass + 1
        filePass := filePass + 1
      | .fail why =>
        fail := fail + 1
        IO.println s!"FAIL {path}:{c.line} ## {c.name}\n  {why}"
      | .skip r =>
        skip := skip + 1
        -- Group reasons by their first words.
        let key := " ".intercalate ((r.splitOn " ").take 6)
        reasons := reasons.insert key (reasons.getD key 0 + 1)
        if verbose then IO.println s!"skip {path}:{c.line} ## {c.name}: {r}"
    if verbose then IO.println s!"{path}: {filePass}/{f.cases.size} passed"
  IO.println s!"babble-core batest: {pass} passed, {fail} failed, {skip} skipped \
    ({pass + fail + skip} cases in {files.size} files)"
  let sorted := reasons.toArray.qsort (fun a b => a.2 > b.2 || (a.2 == b.2 && a.1 < b.1))
  let shown := if verbose then sorted else sorted.extract 0 15
  for (r, n) in shown do
    IO.println s!"  skipped {n}: {r}"
  if fail > 0 then return 1
  if pass < minPass then
    IO.println s!"error: {pass} cases passed, fewer than --min-pass {minPass}"
    return 1
  return 0

def main (args : List String) : IO UInt32 := do
  let mut batest := false
  let mut verbose := false
  let mut minPass := 0
  let mut fuel : Option Nat := none
  let mut files : Array String := #[]
  let mut rest := args
  for _ in [0:args.length] do
    match rest with
    | "--batest" :: r => batest := true; rest := r
    | "--verbose" :: r => verbose := true; rest := r
    | "--min-pass" :: n :: r =>
      match n.toNat? with
      | some k => minPass := k; rest := r
      | none => IO.eprintln usage; return 64
    | "--fuel" :: n :: r =>
      match n.toNat? with
      | some k => fuel := some k; rest := r
      | none => IO.eprintln usage; return 64
    | f :: r => files := files.push f; rest := r
    | [] => break
  if batest then
    if files.isEmpty then IO.eprintln usage; return 64
    return ← runBatest files.toList verbose minPass (fuel.getD Batest.batestFuel)
  let #[path] := files | do IO.eprintln usage; return 64
  let (out, outcome) := run (← IO.FS.readFile path) (fuel.getD defaultFuel)
  IO.print out
  match outcome with
  | .ok _ => return 0
  | .uncaught m => IO.eprintln s!"error: {m}"; return 1
  | .outOfFuel => IO.eprintln "babble-core: out of fuel"; return 2
  | .stuck m => IO.eprintln s!"babble-core: stuck: {m}"; return 2
  | .parseError m => IO.eprintln s!"babble-core: parse error: {m}"; return 3
