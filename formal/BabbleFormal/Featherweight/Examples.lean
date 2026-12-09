/-
  BabbleFormal.Featherweight.Examples
  Checks that type safety is not vacuous (`BIP046-P3`): values do not step, an ill-typed term
  really is stuck, and a program with a closure sharing a captured `var` cell is well typed.
-/
import BabbleFormal.Featherweight.Safety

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

end BabbleFormal.Featherweight
