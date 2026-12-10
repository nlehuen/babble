/-
  BabbleFormal.Featherweight
  Featherweight Babble: a small typed heap calculus with Babble's scalars (`int`, `long`,
  `double`, `bool` and `string`, whose operators are Babble Core's), closures, mutable cells,
  classes with mutable and immutable fields, the `BIP053` capabilities (`const shared`,
  `mut shared`, `const borrowed` views, closure capabilities, `mut unique` and `freeze` regions,
  and Babble's freeze of an existing `mut` graph after a run-time uniqueness check), and
  exceptions, with kernel-checked Progress, Preservation, type safety, deep immutability, freeze
  soundness, no heap pollution, heap-frame non-interference and closure-capture soundness (`BIP046-P3`,
  `BIP044` Bridges 3 to 6). An executable step function is proven equal to the step relation,
  and a translation of Babble Core's shared fragment runs `.batest.md` cases against Babble
  Core. See `formal/README.md`.
-/
import BabbleFormal.Featherweight.Syntax
import BabbleFormal.Featherweight.Scalar
import BabbleFormal.Featherweight.Typing
import BabbleFormal.Featherweight.Safety
import BabbleFormal.Featherweight.Immutability
import BabbleFormal.Featherweight.Freeze
import BabbleFormal.Featherweight.NonInterference
import BabbleFormal.Featherweight.Exec
import BabbleFormal.Featherweight.Check
import BabbleFormal.Featherweight.FromCore
import BabbleFormal.Featherweight.Examples
