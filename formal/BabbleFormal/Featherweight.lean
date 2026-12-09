/-
  BabbleFormal.Featherweight
  Featherweight Babble: a small typed heap calculus with closures, mutable cells, classes with
  mutable and immutable fields, the `BIP053` capabilities (`const shared`, `mut shared`,
  `const borrowed` views, closure capabilities, `mut unique` and `freeze` regions, and Babble's
  freeze of an existing `mut` graph after a run-time uniqueness check), and exceptions, with
  kernel-checked Progress, Preservation, type safety, deep immutability, freeze soundness, no
  heap pollution, heap-frame non-interference and closure-capture soundness (`BIP046-P3`,
  `BIP044` Bridges 3 to 6). See `formal/README.md`.
-/
import BabbleFormal.Featherweight.Syntax
import BabbleFormal.Featherweight.Typing
import BabbleFormal.Featherweight.Safety
import BabbleFormal.Featherweight.Immutability
import BabbleFormal.Featherweight.Freeze
import BabbleFormal.Featherweight.NonInterference
import BabbleFormal.Featherweight.Examples
