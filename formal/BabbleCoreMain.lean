/-
  `babble-core`: run Babble Core programs with the Lean reference interpreter (`BIP046-P3`).

    lake exe babble-core [--transcript] [--fuel N] script.ba

  Prints the program's standard output. An uncaught exception is reported on standard error as
  `error: <message>` (exit code 1); a program outside Babble Core, or one that runs out of fuel,
  exits with code 2; a parse error with code 3. `--transcript` prints the differential-test
  transcript (`BabbleFormal.Core.transcript`) on standard output instead.
-/
import BabbleFormal.Core

open BabbleFormal.Core

def usage : String := "usage: babble-core [--transcript] [--fuel N] script.ba"

def main (args : List String) : IO UInt32 := do
  let mut transcriptMode := false
  let mut fuel := defaultFuel
  let mut file : Option String := none
  let mut rest := args
  for _ in [0:args.length] do
    match rest with
    | "--transcript" :: r => transcriptMode := true; rest := r
    | "--fuel" :: n :: r =>
      match n.toNat? with
      | some k => fuel := k; rest := r
      | none => IO.eprintln usage; return 64
    | f :: r => file := some f; rest := r
    | [] => break
  let some path := file | do IO.eprintln usage; return 64
  let src ← IO.FS.readFile path
  if transcriptMode then
    IO.print (transcript src fuel)
    return 0
  let (out, outcome) := run src fuel
  IO.print out
  match outcome with
  | .ok _ => return 0
  | .uncaught m => IO.eprintln s!"error: {m}"; return 1
  | .outOfFuel => IO.eprintln "babble-core: out of fuel"; return 2
  | .stuck m => IO.eprintln s!"babble-core: stuck: {m}"; return 2
  | .parseError m => IO.eprintln s!"babble-core: parse error: {m}"; return 3
