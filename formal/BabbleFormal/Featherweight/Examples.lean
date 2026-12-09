/-
  BabbleFormal.Featherweight.Examples
  Checks that type safety is not vacuous (`BIP046-P3`): values do not step, an ill-typed term
  really is stuck, and a program with a closure sharing a captured `var` cell is well typed. For
  deep immutability (step 2.1): `const shared` objects can be built and read, a `mut` field reads
  as `const shared` through them, `mut shared` objects really are written, and the type system
  rejects writing through a `const shared` reference and freezing an object over a `mut` one.
-/
import BabbleFormal.Featherweight.Immutability

namespace BabbleFormal.Featherweight

theorem Frame.plug_not_value {F : Frame} {e : Expr} (hv : Value (F.plug e)) : False := by
  cases F <;> cases hv

/-- Values are final: they never step. -/
theorem Value.no_step {μ v μ' e'} (hv : Value v) (hs : Step μ v μ' e') : False := by
  cases hs with
  | frame => exact Frame.plug_not_value hv
  | raise => exact Frame.plug_not_value hv
  | _ => cases hv

/-- Without typing, Progress fails: applying an integer is neither a value nor an exception,
and no rule applies to it. -/
theorem stuck_int_app {μ μ' e'} : ¬ Step μ (.app (.int 1) (.int 2)) μ' e' := by
  intro hs
  generalize hx : Expr.app (.int 1) (.int 2) = x at hs
  cases hs with
  | @frame F _ e _ _ _ hs' =>
    cases F <;> simp only [Frame.plug, Expr.app.injEq, reduceCtorEq] at hx
    · exact Value.no_step (hx.1 ▸ .int) hs'
    · exact Value.no_step (hx.2 ▸ .int) hs'
  | @raise F _ _ _ =>
    cases F <;> simp only [Frame.plug, Expr.app.injEq, reduceCtorEq] at hx <;> simp_all
  | _ => simp_all

/-- `var c = 0; def inc = fn (_: int) -> (c = c + 1); inc(0)`: the closure shares the cell
of `c`. -/
def counter : Expr :=
  .letE "c" (.ref (.int 0))
    (.letE "inc" (.lam "_" .int (.assign (.var "c") (.bin .add (.deref (.var "c")) (.int 1))))
      (.app (.var "inc") (.int 0)))

set_option linter.unusedSimpArgs false in
theorem counter_typed (CT : ClassTable) : HasType CT [] .empty counter .int :=
  .letE (.ref .int)
    (.letE
      (.lam (.assign (.var (by simp [Ctx.ext, BinOp.result]))
        (.bin (.deref (.var (by simp [Ctx.ext, BinOp.result]))) .int)))
      (.app (.var (by simp [Ctx.ext, BinOp.result])) .int))

/-- `counter` never gets stuck. -/
theorem counter_safe (CT : ClassTable) {μ e'} (hs : Steps [] counter μ e') :
    Value e' ∨ (∃ v, Value v ∧ e' = .throw v) ∨ ∃ μ'' e'', Step μ e' μ'' e'' :=
  type_safety (counter_typed CT) hs

/-! ### Deep immutability -/

/-- `Box` (class 0) has one `var` field of type `int`; `Holder` (class 1) has one `def` field
holding a `mut shared Box`. -/
def boxes : ClassTable
  | 0 => some [⟨.int, true⟩]
  | 1 => some [⟨.cls .mutShared 0, false⟩]
  | _ => none

/-- `Box(n)` allocated with capability `q`. -/
def box (q : Cap) (n : Int) : Expr := .new q 0 (.cons (.int n) .nil)

theorem frozen_box_typed {S Γ} : HasType boxes S Γ (box .constShared 1) (.cls .constShared 0) :=
  .new (q := .constShared) (fs := [⟨.int, true⟩]) rfl
    (by intro f hf; simp at hf; subst hf; exact .int) (.cons .int .nil)

/-- `Holder(Box(1))` frozen: reading its `mut shared Box` field through the `const shared`
holder yields a `const shared Box` (`BIP053` §4.4). -/
theorem frozen_read_is_const {S Γ} :
    HasType boxes S Γ (.get (.new .constShared 1 (.cons (box .constShared 1) .nil)) 0)
      (.cls .constShared 0) :=
  .get (q := .constShared) (f := ⟨.cls .mutShared 0, false⟩)
    (.new (q := .constShared) (fs := [⟨.cls .mutShared 0, false⟩]) rfl
      (by intro f hf; simp at hf; subst hf; exact .cls) (.cons frozen_box_typed .nil))
    rfl rfl

/-- `mut shared` objects really are written, so deep immutability is not a property of every
object. -/
theorem mutable_box_written :
    Step [.obj 0 [.int 1]] (.set (.loc 0) 0 (.int 2)) [.obj 0 [.int 2]] (.int 2) :=
  .set (c := 0) (fs := [.int 1]) .int rfl (by decide)

/-- `Box(1).0 = 2` through a `const shared` box is ill typed, although the field is a `var`. -/
theorem write_through_const_rejected {S Γ t} :
    ¬ HasType boxes S Γ (.set (box .constShared 1) 0 (.int 2)) t := by
  intro h; cases h with | set he _ _ _ _ => cases he

/-- `def b = mut Box(1); const Holder(b)` is ill typed: a `const shared` holder cannot reach a
`mut shared` box (Babble's "Cannot freeze: field reaches a shared mutable Box"). -/
theorem freeze_over_mut_rejected {S t} :
    ¬ HasType boxes S .empty
      (.letE "b" (box .mutShared 1) (.new .constShared 1 (.cons (.var "b") .nil))) t := by
  intro h
  cases h with
  | letE hv hb =>
    cases hv
    cases hb with
    | new hc _ hts =>
      simp only [boxes, Option.some.injEq] at hc; subst hc
      cases hts with
      | cons hx _ => cases hx with | var hx => simp [Ctx.ext, Cap.adapt, Ty.frozen] at hx

end BabbleFormal.Featherweight
