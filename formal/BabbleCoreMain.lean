/-
  `babble-core`: run Babble programs with the Lean reference interpreter (`BIP046-P3`).

    lake exe babble-core [--fuel N] script.ba
    lake exe babble-core --batest [--verbose] [--min-pass N]
      [--featherweight [--min-agree N] [--min-typed N]]
      [--shard N/M] [--outcomes file.jsonl] [--root dir] (file.batest.md | dir)...

  Script mode prints the program's standard output. An uncaught exception is reported on
  standard error as `error: <message>` (exit code 1); a program outside Babble Core, or one that
  runs out of fuel, exits with code 2; a parse error with code 3.

  `--batest` runs the `.batest.md` specifications (directories recursively, except the
  quarantined `jailbreaks/`) and prints every failing case, then a summary with the reasons for
  skipped cases. It exits with code 1 if a case fails or if fewer than `--min-pass` cases pass.

  `--featherweight` also runs every case that Babble Core passes through the translation to
  Featherweight Babble and its executable semantics (`BIP046-P3`), and compares the two
  interpreters' standard output and uncaught exceptions. It exits with code 1 if they disagree
  on a case, or if they agree on fewer than `--min-agree` cases. It also runs the verified type
  checker on each agreeing translation, and exits with code 1 if fewer than `--min-typed` are
  well typed: those cases are covered by Featherweight's type safety.

  `--outcomes` writes one JSON Lines record per case for the `BIP067` engine gate, as the engines
  `interpreter-lean` (Babble Core) and `verifier-lean` (Featherweight Babble, which judges only the
  cases Babble Core passes); file paths are relative to `--root` (default: the first directory
  argument). `--shard N/M` keeps the cases whose `CRC32(file#index) % M` is `N`, as `BatestShard`
  does. With `--outcomes`, failures and the `--min-*` ratchets are left to the gate, which knows
  the cases' `skip` declarations, and the exit code is 0 unless the run itself broke.
-/
import BabbleFormal.Core
import BabbleFormal.Featherweight.FromCore
import Std.Data.HashMap

open BabbleFormal.Core

def usage : String :=
  "usage: babble-core [--fuel N] script.ba\n" ++
  "       babble-core --batest [--verbose] [--min-pass N] [--featherweight [--min-agree N] " ++
    "[--min-typed N]] [--shard N/M] [--outcomes file.jsonl] [--root dir] " ++
    "(file.batest.md | dir)..."

/-- `.batest.md` files under `path`, sorted, without `jailbreaks/`. -/
def batestFiles (path : System.FilePath) : IO (Array System.FilePath) := do
  if ← path.isDir then
    let all ← path.walkDir (fun p => pure (p.fileName != some "jailbreaks"))
    let fs := all.filter (fun p => p.toString.endsWith ".batest.md")
    return fs.qsort (fun a b => a.toString < b.toString)
  else return #[path]

/-- The CRC-32 (IEEE 802.3, as `java.util.zip.CRC32`) of `s`'s UTF-8 bytes. -/
def crc32 (s : String) : UInt32 := Id.run do
  let mut c : UInt32 := 0xFFFFFFFF
  for b in s.toUTF8.data do
    c := c ^^^ b.toUInt32
    for _ in [0:8] do
      c := if c &&& 1 == 1 then (c >>> 1) ^^^ 0xEDB88320 else c >>> 1
  return c ^^^ 0xFFFFFFFF

/-- `s` as a JSON string literal. -/
def jsonStr (s : String) : String :=
  let hex (n : Nat) : String :=
    let d := Nat.toDigits 16 n
    String.ofList (List.replicate (4 - d.length) '0' ++ d)
  let body := s.foldl (fun acc ch =>
    acc ++ match ch with
      | '"' => "\\\""
      | '\\' => "\\\\"
      | '\n' => "\\n"
      | '\r' => "\\r"
      | '\t' => "\\t"
      | c => if c.toNat < 32 then "\\u" ++ hex c.toNat else c.toString) ""
  "\"" ++ body ++ "\""

/-- One outcome record of the `BIP067` engine gate. -/
def outcomeRecord (engine file : String) (index line : Nat) (name status : String)
    (reason : Option String) (extra : String := "") : String :=
  let reasonField := match reason with
    | some r => s!",\"reason\":{jsonStr r}"
    | none => ""
  s!"\{\"engine\":{jsonStr engine},\"file\":{jsonStr file},\"index\":{index}," ++
    s!"\"line\":{line},\"name\":{jsonStr name},\"status\":{jsonStr status}" ++
    reasonField ++ extra ++ "}"

/-- `path` relative to `root` (both as given on the command line), with `/` separators. -/
def relativeTo (root : String) (path : System.FilePath) : String :=
  let r := if root.endsWith "/" then root else root ++ "/"
  let p := path.toString.replace "\\" "/"
  if p.startsWith r then (p.drop r.length).toString else p

open BabbleFormal.Featherweight in
def runBatest (paths : List String) (verbose : Bool) (minPass : Nat) (fuel : Nat)
    (fw : Bool) (minAgree minTyped : Nat) (fwFuel : Nat)
    (shard : Option (Nat × Nat) := none) (outcomes : Option String := none)
    (root : Option String := none) : IO UInt32 := do
  let mut files : Array System.FilePath := #[]
  for p in paths do
    files := files ++ (← batestFiles p)
  let root := root.getD (paths.headD ".")
  let mut records : Array String := #[]
  let mut pass := 0
  let mut fail := 0
  let mut skip := 0
  let mut reasons : Std.HashMap String Nat := {}
  let mut agree := 0
  let mut disagree := 0
  let mut typed := 0
  let mut fwSkip := 0
  let mut fwReasons : Std.HashMap String Nat := {}
  for path in files do
    let f := Batest.parseFile (← IO.FS.readFile path)
    let rel := relativeTo root path
    let mut filePass := 0
    let mut index := 0
    for c in f.cases do
      index := index + 1
      if let some (n, m) := shard then
        if (crc32 s!"{rel}#{index}").toNat % m != n then continue
      let t0 ← IO.monoMsNow
      let verdict := Batest.runCase f c fuel
      let rec_ (engine status : String) (reason : Option String) (extra : String) :=
        outcomeRecord engine rel index c.line c.name status reason extra
      match verdict with
      | .pass => records := records.push (rec_ "interpreter-lean" "pass" none
          s!",\"durationMs\":{(← IO.monoMsNow) - t0}")
      | .fail why => records := records.push (rec_ "interpreter-lean" "fail" (some why) "")
      | .skip r => records := records.push (rec_ "interpreter-lean" "skip" (some r) "")
      if fw && !verdict.isPass then
        records := records.push
          (rec_ "verifier-lean" "skip" (some "Babble Core does not pass this case") "")
      match verdict with
      | .pass =>
        pass := pass + 1
        filePass := filePass + 1
        if fw then
          let src := c.source f
          let (out, outcome) := run src fuel
          let t0 ← IO.monoMsNow
          let verdict := FromCore.compare src out outcome fwFuel
          let dt := (← IO.monoMsNow) - t0
          if verbose && dt > 1000 then IO.println s!"slow {path}:{c.line} ## {c.name}: {dt} ms"
          match verdict with
          | .agree t =>
            records := records.push
              (rec_ "verifier-lean" "pass" none s!",\"typed\":{if t then "true" else "false"}")
            agree := agree + 1
            if t then typed := typed + 1
            else if verbose then
              IO.println s!"fw untyped {path}:{c.line} ## {c.name}: {FromCore.untypedWhy src}"
          | .disagree why =>
            records := records.push (rec_ "verifier-lean" "fail" (some s!"disagrees: {why}") "")
            disagree := disagree + 1
            IO.println s!"DISAGREE {path}:{c.line} ## {c.name}\n  {why}"
          | .skip r =>
            records := records.push (rec_ "verifier-lean" "skip" (some r) "")
            fwSkip := fwSkip + 1
            let key := " ".intercalate ((r.splitOn " ").take 8)
            fwReasons := fwReasons.insert key (fwReasons.getD key 0 + 1)
            if verbose then IO.println s!"fw skip {path}:{c.line} ## {c.name}: {r}"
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
  if fw then
    IO.println s!"featherweight: {agree} agree, {disagree} disagree, {fwSkip} skipped \
      (of {pass} cases Babble Core passes); {typed} of the agreeing cases are well typed"
    let sorted := fwReasons.toArray.qsort (fun a b => a.2 > b.2 || (a.2 == b.2 && a.1 < b.1))
    let shown := if verbose then sorted else sorted.extract 0 15
    for (r, n) in shown do
      IO.println s!"  skipped {n}: {r}"
  if let some out := outcomes then
    IO.FS.writeFile out (String.intercalate "\n" records.toList ++ "\n")
    IO.println s!"wrote {records.size} outcome records to {out}"
    return 0
  if fail > 0 || disagree > 0 then return 1
  if fw && agree < minAgree then
    IO.println s!"error: {agree} cases agree, fewer than --min-agree {minAgree}"
    return 1
  if fw && typed < minTyped then
    IO.println s!"error: {typed} agreeing cases are well typed, fewer than --min-typed {minTyped}"
    return 1
  if pass < minPass then
    IO.println s!"error: {pass} cases passed, fewer than --min-pass {minPass}"
    return 1
  return 0

def main (args : List String) : IO UInt32 := do
  let mut batest := false
  let mut verbose := false
  let mut minPass := 0
  let mut fw := false
  let mut minAgree := 0
  let mut minTyped := 0
  let mut fwFuel := BabbleFormal.Featherweight.FromCore.defaultFuel
  let mut fuel : Option Nat := none
  let mut shard : Option (Nat × Nat) := none
  let mut outcomes : Option String := none
  let mut root : Option String := none
  let mut files : Array String := #[]
  let mut rest := args
  for _ in [0:args.length] do
    match rest with
    | "--batest" :: r => batest := true; rest := r
    | "--verbose" :: r => verbose := true; rest := r
    | "--featherweight" :: r => fw := true; rest := r
    | "--fw-fuel" :: n :: r =>
      match n.toNat? with
      | some k => fwFuel := k; rest := r
      | none => IO.eprintln usage; return 64
    | "--min-agree" :: n :: r =>
      match n.toNat? with
      | some k => minAgree := k; rest := r
      | none => IO.eprintln usage; return 64
    | "--min-typed" :: n :: r =>
      match n.toNat? with
      | some k => minTyped := k; rest := r
      | none => IO.eprintln usage; return 64
    | "--min-pass" :: n :: r =>
      match n.toNat? with
      | some k => minPass := k; rest := r
      | none => IO.eprintln usage; return 64
    | "--shard" :: nm :: r =>
      match (nm.splitOn "/").map String.toNat? with
      | [some n, some m] =>
        if m == 0 || n >= m then IO.eprintln usage; return 64
        shard := some (n, m); rest := r
      | _ => IO.eprintln usage; return 64
    | "--outcomes" :: f :: r => outcomes := some f; rest := r
    | "--root" :: d :: r => root := some d; rest := r
    | "--fuel" :: n :: r =>
      match n.toNat? with
      | some k => fuel := some k; rest := r
      | none => IO.eprintln usage; return 64
    | f :: r => files := files.push f; rest := r
    | [] => break
  if batest then
    if files.isEmpty then IO.eprintln usage; return 64
    return ← runBatest files.toList verbose minPass (fuel.getD Batest.batestFuel) fw minAgree
      minTyped fwFuel shard outcomes root
  let #[path] := files | do IO.eprintln usage; return 64
  let (out, outcome) := run (← IO.FS.readFile path) (fuel.getD defaultFuel)
  IO.print out
  match outcome with
  | .ok _ => return 0
  | .uncaught m => IO.eprintln s!"error: {m}"; return 1
  | .outOfFuel => IO.eprintln "babble-core: out of fuel"; return 2
  | .stuck m => IO.eprintln s!"babble-core: stuck: {m}"; return 2
  | .parseError m => IO.eprintln s!"babble-core: parse error: {m}"; return 3
