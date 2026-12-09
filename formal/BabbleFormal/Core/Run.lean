/-
  BabbleFormal.Core.Run
  Parse and evaluate a Babble Core program (`BIP046-P3`).
-/
import BabbleFormal.Core.Parser
import BabbleFormal.Core.Eval

namespace BabbleFormal.Core

/-- The default step bound: far beyond any test program, and only ever an upper bound. -/
def defaultFuel : Nat := 1000000000

/-- Run a Babble Core program: its standard output and how it ended. -/
def run (src : String) (fuel : Nat := defaultFuel) : String × Outcome :=
  match parseProgram src with
  | .error e => ("", .parseError e)
  | .ok prog => runExpr fuel prog

/-- The transcript the differential tests compare: standard output, then `#error: <message>`
on its own line for an uncaught exception (the message the Babble CLI reports as
`error[E06xx]: <message>`). -/
def transcript (src : String) (fuel : Nat := defaultFuel) : String :=
  let (out, outcome) := run src fuel
  let sep := if out.isEmpty || out.endsWith "\n" then "" else "\n"
  match outcome with
  | .ok _ => out
  | .uncaught m => out ++ sep ++ s!"#error: {m}\n"
  | .outOfFuel => out ++ sep ++ "#core: out of fuel\n"
  | .stuck m => out ++ sep ++ s!"#core: stuck: {m}\n"
  | .parseError m => s!"#core: parse error: {m}\n"

end BabbleFormal.Core
