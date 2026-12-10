/-
  BabbleFormal.Featherweight.Examples
  Checks that the theorems are not vacuous (`BIP046-P3`): values do not step, an ill-typed term
  really is stuck, and a program with a closure sharing a captured `var` cell is well typed.
  `const shared` objects can be built and read, a `mut` field reads as `const shared` through
  them, and `mut shared` objects really are written. A `mut shared` object can be lent as a
  `const borrowed` view and read through it. A `const shared` closure over an `int` is well typed.
  A `freeze` builds and writes a box through a `mut unique` reference, runs to completion and
  returns a `const shared` object. Babble's real freeze of an existing `mut shared` box checks
  that nothing else holds it and retags it `const shared` in place, and throws when the program
  or another object still holds it. The type system rejects writing through a `const shared` or
  `const borrowed` reference, freezing an object over a `mut` one, a `const shared` closure over
  a mutable cell, a `mut unique` allocation outside any `freeze`, a `mut unique` reference stored
  in a cell, writing to what a `freeze` returns, and freezing an object that holds a cell.
  The executable `eval` computes, inside the kernel, the values of `counter` and `bumper(1)`, and
  `eval_sound` turns each computation into a `Runs` derivation.
-/
import BabbleFormal.Featherweight.NonInterference
import BabbleFormal.Featherweight.Exec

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
theorem counter_typed (CT : ClassTable) : HasType CT none [] .empty counter .int :=
  .letE (.ref rfl .int)
    (.letE
      (.lamMut (q := .mutShared) (.inl rfl) rfl rfl
        (.assign (.var (by simp [Ctx.ext, Ctx.noMu, Ctx.only, Ty.isMu]))
          (.bin (ta := .int) (tb := .int) (t := .int)
            (.deref (.var (by simp [Ctx.ext, Ctx.noMu, Ctx.only, Ty.isMu])))
            .int rfl)))
      (.app (q := .mutShared) (.var (by simp [Ctx.ext])) .int))

/-- `counter` never gets stuck. -/
theorem counter_safe (CT : ClassTable) {μ e'} (hs : Runs [] counter μ e') :
    Value e' ∨ (∃ v, Value v ∧ e' = .throw v) ∨ ∃ μ'' e'', Run μ e' μ'' e'' :=
  type_safety (counter_typed CT) hs

/-! ### Deep immutability -/

/-- `Box` (class 0) has one `var` field of type `int`; `Holder` (class 1) has one `def` field
holding a `mut shared Box`; `Celled` (class 2) has one `def` field holding a mutable cell. -/
def boxes : ClassTable
  | 0 => some [⟨.int, true⟩]
  | 1 => some [⟨.cls .mutShared 0, false⟩]
  | 2 => some [⟨.ref .int, false⟩]
  | _ => none

/-- `Box(n)` allocated with capability `q`. -/
def box (q : Cap) (n : Int) : Expr := .new q 0 (.cons (.int n) .nil)

theorem frozen_box_typed {W S Γ} :
    HasType boxes W S Γ (box .constShared 1) (.cls .constShared 0) :=
  .new (q := .constShared) (fs := [⟨.int, true⟩]) rfl
    (by intro f hf; simp at hf; subst hf; exact .int) (.cons .int .nil)

/-- `Holder(Box(1))` frozen: reading its `mut shared Box` field through the `const shared`
holder yields a `const shared Box` (`BIP053` §4.4). -/
theorem frozen_read_is_const {W S Γ} :
    HasType boxes W S Γ (.get (.new .constShared 1 (.cons (box .constShared 1) .nil)) 0)
      (.cls .constShared 0) :=
  .get (q := .constShared) (f := ⟨.cls .mutShared 0, false⟩)
    (.new (q := .constShared) (fs := [⟨.cls .mutShared 0, false⟩]) rfl
      (by intro f hf; simp at hf; subst hf; exact .cls) (.cons frozen_box_typed .nil))
    rfl rfl

/-- `mut shared` objects really are written, so deep immutability is not a property of every
object. -/
theorem mutable_box_written :
    Step [.obj .mutShared 0 [.int 1]] (.set (.loc 0) 0 (.int 2)) [.obj .mutShared 0 [.int 2]]
      (.int 2) :=
  .set (q := .mutShared) (c := 0) (fs := [.int 1]) .int rfl (by decide)

/-- `Box(1).0 = 2` through a `const shared` box is ill typed, although the field is a `var`. -/
theorem write_through_const_rejected {W S Γ t} :
    ¬ HasType boxes W S Γ (.set (box .constShared 1) 0 (.int 2)) t := by
  intro h
  cases h with
  | set he hq _ _ _ _ => cases he; rcases hq with h | h <;> cases h

/-- `def b = mut Box(1); const Holder(b)` is ill typed: a `const shared` holder cannot reach a
`mut shared` box (Babble's "Cannot freeze: field reaches a shared mutable Box"). -/
theorem freeze_over_mut_rejected {W S t} :
    ¬ HasType boxes W S .empty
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

/-! ### `const borrowed` views -/

/-- `(fn (b: const borrowed Box) -> b.0)(mut Box(1))`: a `mut shared` box is lent as a read-only
view. -/
theorem borrowed_read_typed :
    HasType boxes none [] .empty
      (.app (.lam "b" (.cls .constBorrowed 0) (.get (.var "b") 0)) (.view (box .mutShared 1)))
      .int :=
  .app (.lamMut (q := .mutShared) (.inl rfl) rfl rfl
      (.get (q := .constBorrowed) (c := 0) (f := ⟨.int, true⟩) (.var (by simp [Ctx.ext])) rfl rfl))
    (.view (.new (q := .mutShared) (fs := [⟨.int, true⟩]) rfl
      (by intro f hf; simp at hf; subst hf; rfl) (.cons .int .nil)) .borrow)

/-- `fn (b: const borrowed Box) -> (b.0 = 2)` is ill typed: a view cannot write. -/
theorem write_through_borrowed_rejected {W S Γ t} :
    ¬ HasType boxes W S Γ (.lam "b" (.cls .constBorrowed 0) (.set (.var "b") 0 (.int 2))) t := by
  intro h
  cases h with
  | lamMut _ _ _ hb =>
    cases hb with
    | set he hq _ _ _ _ =>
      cases he with
      | var hx =>
        simp only [Ctx.ext, ite_true, Option.some.injEq] at hx; cases hx
        rcases hq with h | h <;> cases h
  | lamConst _ _ _ hb =>
    cases hb with
    | set he hq _ _ _ _ =>
      cases he with
      | var hx =>
        simp only [Ctx.ext, ite_true, Option.some.injEq] at hx; cases hx
        rcases hq with h | h <;> cases h

/-! ### Closure capabilities -/

/-- `fn (x: int) -> x + k` over `k: int` is a `const shared` closure. -/
theorem const_closure_typed :
    HasType boxes none [] (Ctx.empty.ext "k" .int)
      (.lam "x" .int (.bin .add (.var "x") (.var "k"))) (.fn .constShared .int .int) :=
  .lamConst rfl rfl (by simp [Expr.locs])
    (.bin (ta := .int) (tb := .int) (.var (by simp [Ctx.ext]))
      (.var (by simp [Ctx.ext, Ctx.imm, Ctx.only, Ty.isImm])) rfl)

/-- `var c = 0; const fn (_: int) -> c` is ill typed: a `const shared` closure cannot capture
a mutable cell (`BIP053` §4.8, case 7). -/
theorem const_closure_over_cell_rejected {W S} :
    ¬ HasType boxes W S .empty
      (.letE "c" (.ref (.int 0)) (.lam "_" .int (.deref (.var "c"))))
      (.fn .constShared .int .int) := by
  intro h
  cases h with
  | letE hv hb =>
    cases hv with
    | ref _ hv =>
      cases hv
      cases hb with
      | lamConst _ _ _ hb =>
        cases hb with
        | deref hb => cases hb with | var hx => simp [Ctx.ext, Ctx.imm, Ctx.only, Ty.isImm] at hx
        | rderef hb => cases hb with | var hx => simp [Ctx.ext, Ctx.imm, Ctx.only, Ty.isImm] at hx
      | lamMut hq => rcases hq with h | h <;> cases h

/-- The same closure is well typed as `mut shared`: it shares the cell. -/
theorem mut_closure_over_cell_typed :
    HasType boxes none [] .empty
      (.letE "c" (.ref (.int 0)) (.lam "_" .int (.deref (.var "c"))))
      (.fn .mutShared .int .int) :=
  .letE (.ref rfl .int)
    (.lamMut (.inl rfl) rfl rfl (.deref (.var (by simp [Ctx.ext, Ctx.noMu, Ctx.only, Ty.isMu]))))

/-! ### `mut unique` and `freeze` -/

/-- `freeze(def b = mut unique Box(1); b.0 = 2; b)`: a box is built and written through a
`mut unique` reference, then returned `const shared`. -/
def freezeBox : Expr :=
  .freeze (.letE "b" (box .mutUnique 1) (.letE "_" (.set (.var "b") 0 (.int 2)) (.var "b")))

theorem freezeBox_typed {W S Γ} : HasType boxes W S Γ freezeBox (.cls .constShared 0) :=
  .freeze fun _ =>
    .letE (.new (q := .mutUnique) (fs := [⟨.int, true⟩]) rfl
        ⟨rfl, by intro f hf; simp at hf; subst hf; exact .int⟩ (.cons .int .nil))
      (.letE (.set (q := .mutUnique) (c := 0) (f := ⟨.int, true⟩) (.var (by simp [Ctx.ext]))
          (.inr rfl)
          rfl rfl rfl .int)
        (.var (t := .cls .mutUnique 0) (by simp [Ctx.ext])))

/-- `freezeBox` runs: it allocates the box, writes it, and returns it. -/
theorem freezeBox_runs : Steps [] freezeBox [.obj .constShared 0 [.int 2]] (.loc 0) :=
  .step .freeze <|
  .step (.freezingStep (.frame (F := .letE "b" _) .letE (.new (.cons .int .nil)))) <|
  .step (.freezingStep (.letE .loc)) <|
  .step (.freezingStep (.frame (F := .letE "_" _) .letE
    (.set (q := .constShared) (c := 0) (fs := [.int 1]) .int rfl (by decide)))) <|
  .step (.freezingStep (.letE .int)) <|
  .step (.freezingVal .loc) .refl

/-- What `freezeBox` returns is a `const shared` object: by `deep_immutability`, no well-typed
program run on the resulting heap ever changes it. -/
theorem freezeBox_frozen :
    ∃ S, HeapOk boxes S [.obj .constShared 0 [.int 2]] ∧ Frozen S 0 := by
  obtain ⟨T, hμ, h⟩ :=
    preservation_steps freezeBox_runs HeapOk.empty (by intro _ h; cases h)
      (freezeBox_typed (W := none))
  exact ⟨_, hμ, Frozen.of_type h⟩

/-- `mut unique Box(1)` outside any `freeze` is ill typed. -/
theorem unique_outside_freeze_rejected {S Γ t} : ¬ HasType boxes none S Γ (box .mutUnique 1) t := by
  intro h; cases h with | new _ hq _ => exact absurd hq.1 (by simp)

/-- `var c = mut unique Box(1)` is ill typed: a `mut unique` reference cannot be stored where it
would outlive its region. -/
theorem unique_in_cell_rejected {W S Γ t} : ¬ HasType boxes W S Γ (.ref (box .mutUnique 1)) t := by
  intro h; cases h with | ref hm he => cases he; simp [Ty.isMu] at hm

/-- `freeze(...).0 = 3` is ill typed: what `freeze` returns is `const shared`. -/
theorem write_to_frozen_rejected {W S Γ t} :
    ¬ HasType boxes W S Γ (.set freezeBox 0 (.int 3)) t := by
  intro h
  cases h with
  | set he hq _ _ _ _ => cases he; rcases hq with h | h <;> cases h

/-! ### Freezing an existing graph -/

/-- `Box` may be frozen in place: its only field is an `int`. -/
theorem box_freezable : Freezable boxes 0 :=
  ⟨(· = 0), rfl, by
    intro c hc; subst hc; exact ⟨_, rfl, by intro f hf; simp at hf; subst hf; trivial⟩⟩

/-- `def b = mut Box(1); b.0 = 2; freeze(move(b))`: Babble's freeze of an existing `mut` graph. -/
def realFreeze : Expr :=
  .letE "b" (box .mutShared 1) (.letE "_" (.set (.var "b") 0 (.int 2)) (.freezeObj (.var "b")))

theorem realFreeze_typed {S} : HasType boxes none S .empty realFreeze (.cls .constShared 0) :=
  .letE (.new (q := .mutShared) (fs := [⟨.int, true⟩]) rfl
      (by intro f hf; simp at hf; subst hf; rfl) (.cons .int .nil))
    (.letE (.set (q := .mutShared) (c := 0) (f := ⟨.int, true⟩) (.var (by simp [Ctx.ext]))
        (.inl rfl) rfl rfl rfl .int)
      (.freezeObj (.var (by simp [Ctx.ext])) box_freezable))

/-- The box, written, before the freeze. -/
abbrev boxHeap : Heap := [.obj .mutShared 0 [.int 2]]

/-- The box reaches only itself. -/
theorem boxHeap_reaches {l : Loc} (h : Reaches boxHeap 0 l) : l = 0 := by
  induction h with
  | refl => rfl
  | tail _ hp ih =>
    subst ih
    cases hp with
    | field ho hv hl' =>
      simp at ho; obtain ⟨rfl, rfl, rfl⟩ := ho
      simp at hv; subst hv; simp [Expr.locs] at hl'
    | cell ho => simp at ho

/-- Nothing points into the box: it is deeply unique. -/
theorem boxHeap_unique : DeeplyUnique boxHeap [] 0 := by
  intro l' _
  refine ⟨by simp, fun l'' hp => ?_⟩
  cases hp with
  | field ho hv hl' =>
    have hl'' : l'' = 0 := by
      cases l'' with
      | zero => rfl
      | succ => simp at ho
    subst hl''; simp at ho; obtain ⟨rfl, rfl, rfl⟩ := ho
    simp at hv; subst hv; simp [Expr.locs] at hl'
  | cell ho =>
    cases l'' with
    | zero => simp at ho
    | succ => simp at ho

/-- `realFreeze` runs: it allocates the box, writes it, checks that nothing else holds it, and
retags it `const shared` in place. -/
theorem realFreeze_runs : Runs [] realFreeze [.obj .constShared 0 [.int 2]] (.loc 0) :=
  .step (.step (.frame (F := .letE "b" _) .letE (.new (.cons .int .nil)))) <|
  .step (.step (.letE .loc)) <|
  .step (.step (.frame (F := .letE "_" _) .letE
    (.set (q := .mutShared) (c := 0) (fs := [.int 1]) .int rfl (by decide)))) <|
  .step (.step (.letE .int)) <|
  .step (.freeze (E := .hole) (l := 0) (μ := boxHeap) (μ' := [.obj .constShared 0 [.int 2]])
    .hole boxHeap_unique
    ⟨rfl, fun l => by
      cases l with
      | zero => exact ⟨fun _ => rfl, fun h => absurd ⟨.refl, _, _, rfl⟩ h⟩
      | succ => exact ⟨fun _ => by simp, fun _ => by simp⟩⟩) .refl

/-- What `realFreeze` returns is `const shared`: by `freeze_sound`, no well-typed program run on
the resulting heap ever changes it. -/
theorem realFreeze_frozen : ∃ S, HeapOk boxes S [.obj .constShared 0 [.int 2]] ∧ Frozen S 0 := by
  obtain ⟨S, _, hμ, h⟩ :=
    preservation_runs realFreeze_runs HeapOk.empty (by intro _ h; cases h) realFreeze_typed
  exact ⟨_, hμ, Frozen.of_type h⟩

/-- `def b = mut Box(1); freeze(b).0 + b.0` is well typed, but the program still uses `b` after
the freeze, so the uniqueness check fails and the freeze throws (Babble's static check rejects
the program; the formal check runs when the freeze does). -/
def aliasedFreeze : Expr :=
  .letE "b" (box .mutShared 1) (.bin .add (.get (.freezeObj (.var "b")) 0) (.get (.var "b") 0))

theorem aliasedFreeze_typed {S} : HasType boxes none S .empty aliasedFreeze .int :=
  .letE (.new (q := .mutShared) (fs := [⟨.int, true⟩]) rfl
      (by intro f hf; simp at hf; subst hf; rfl) (.cons .int .nil))
    (.bin (.get (q := .constShared) (c := 0) (f := ⟨.int, true⟩)
        (.freezeObj (.var (by simp [Ctx.ext])) box_freezable) rfl rfl)
      (.get (q := .mutShared) (c := 0) (f := ⟨.int, true⟩) (.var (by simp [Ctx.ext])) rfl rfl)
      rfl)

theorem aliasedFreeze_throws :
    Runs [] aliasedFreeze [.obj .mutShared 0 [.int 1]]
      (.bin .add (.get (.throw (.exn freezeError)) 0) (.get (.loc 0) 0)) :=
  .step (.step (.frame (F := .letE "b" _) .letE (.new (.cons .int .nil)))) <|
  .step (.step (.letE .loc)) <|
  .step (.freezeFail (l := 0)
    (E := .frame (.binL .add (.get (.loc 0) 0)) (.frame (.get 0) .hole))
    (.frame .binL (.frame .get .hole))
    (fun hu => (hu 0 ⟨.refl, _, _, rfl⟩).1 (by simp [ECtx.locs, ECtx.plug, Frame.plug, Expr.locs])))
    .refl

/-- `def b = mut Box(1); def h = mut Holder(b); freeze(move(b))`: the holder, outside the box's
graph, still points into it, so the deep-uniqueness check fails and the freeze throws. -/
def heldFreeze : Expr :=
  .letE "b" (box .mutShared 1) (.letE "h" (.new .mutShared 1 (.cons (.var "b") .nil))
    (.freezeObj (.var "b")))

theorem heldFreeze_throws :
    Runs [] heldFreeze [.obj .mutShared 0 [.int 1], .obj .mutShared 1 [.loc 0]]
      (.throw (.exn freezeError)) :=
  .step (.step (.frame (F := .letE "b" _) .letE (.new (.cons .int .nil)))) <|
  .step (.step (.letE .loc)) <|
  .step (.step (.frame (F := .letE "h" _) .letE (.new (.cons .loc .nil)))) <|
  .step (.step (.letE .loc)) <|
  .step (.freezeFail (E := .hole) (l := 0)
    (μ := [.obj .mutShared 0 [.int 1], .obj .mutShared 1 [.loc 0]]) .hole (fun hu => by
    have hg := (hu 0 ⟨.refl, _, _, rfl⟩).2 1 (.field rfl (.head _) (by simp [Expr.locs]))
    have hr : ∀ {l}, Reaches [.obj .mutShared 0 [.int 1], .obj .mutShared 1 [.loc 0]] 0 l →
        l = 0 := by
      intro l h
      induction h with
      | refl => rfl
      | tail _ hp ih =>
        subst ih
        cases hp with
        | field ho hv hl' =>
          simp at ho; obtain ⟨rfl, rfl, rfl⟩ := ho
          simp at hv; subst hv; simp [Expr.locs] at hl'
        | cell ho => simp at ho
    exact absurd (hr hg.1) (by decide))) .refl

/-- `freeze(move(mut Celled(var 0)))` is ill typed: an object holding a mutable cell cannot be
frozen in place. -/
theorem freeze_cell_holder_rejected {W S Γ t} :
    ¬ HasType boxes W S Γ (.freezeObj (.new .mutShared 2 (.cons (.ref (.int 0)) .nil))) t := by
  intro h
  cases h with
  | freezeObj he hc =>
    cases he
    obtain ⟨C, h2, hC⟩ := hc
    obtain ⟨fs, hfs, hf⟩ := hC 2 h2
    simp only [boxes, Option.some.injEq] at hfs; subst hfs
    exact hf _ (.head _)

/-! ### Non-interference -/

/-- `const fn (n: int) -> (def b = mut Box(n); b.0 = b.0 + 1; b.0)`: a `const shared` closure
that builds a fresh box and writes it (`BIP044` Bridge 4). -/
def bumper : Expr :=
  .lam "n" .int
    (.letE "b" (box' (.var "n"))
      (.letE "_" (.set (.var "b") 0 (.bin .add (.get (.var "b") 0) (.int 1))) (.get (.var "b") 0)))
where
  box' (n : Expr) : Expr := .new .mutShared 0 (.cons n .nil)

set_option linter.unusedSimpArgs false in
theorem bumper_typed {S} : HasType boxes none S .empty bumper (.fn .constShared .int .int) :=
  .lamConst rfl rfl (by simp [bumper, bumper.box', Expr.locs, Exprs.locs])
    (.letE (.new (q := .mutShared) (fs := [⟨.int, true⟩]) rfl
        (by intro f hf; simp at hf; subst hf; rfl)
        (.cons (.var (by simp [Ctx.ext, Ctx.imm, Ctx.only, Ty.isImm, Cap.adapt])) .nil))
      (.letE
        (.set (q := .mutShared) (c := 0) (f := ⟨.int, true⟩) (.var (by simp [Ctx.ext])) (.inl rfl)
          rfl rfl rfl
          (.bin (.get (q := .mutShared) (c := 0) (f := ⟨.int, true⟩) (.var (by simp [Ctx.ext]))
            rfl rfl) .int rfl))
        (.get (q := .mutShared) (c := 0) (f := ⟨.int, true⟩) (.var (by simp [Ctx.ext])) rfl rfl)))

/-- `bumper` really writes: from the empty heap, `bumper(1)` builds `Box(1)`, bumps it to
`Box(2)` and returns `2`. -/
theorem bumper_writes :
    Steps [] (.app bumper (.int 1)) [.obj .mutShared 0 [.int 2]] (.int 2) :=
  .step (.app .int) <|
  .step (.frame (F := .letE "b" _) .letE (.new (.cons .int .nil))) <|
  .step (.letE .loc) <|
  .step (.frame (F := .letE "_" _) .letE (.frame (F := .setR (.loc 0) 0) (.setR .loc)
    (.frame (F := .binL .add (.int 1)) .binL (.get rfl rfl)))) <|
  .step (.frame (F := .letE "_" _) .letE
    (.frame (F := .setR (.loc 0) 0) (.setR .loc) (.bin rfl))) <|
  .step (.frame (F := .letE "_" _) .letE
    (.set (q := .mutShared) (c := 0) (fs := [.int 1]) .int rfl (by decide))) <|
  .step (.letE .int) <|
  .step (.get rfl rfl) .refl

/-- Yet calling `bumper` on any `int` changes no location that existed before the call. -/
theorem bumper_non_interference {S μ μ' e'} {n : Int} (hμ : HeapOk boxes S μ)
    (hs : Runs μ (.app bumper (.int n)) μ' e') : ∀ l < μ.length, μ'[l]? = μ[l]? :=
  const_closure_non_interference hμ .lam bumper_typed .int .int .int hs

/-! ### No heap pollution -/

/-- `fn (r: rref const borrowed Box) -> r.0`: reads a box through a read-only cell view. -/
def reader : Expr := .lam "r" (.rref (.cls .constBorrowed 0)) (.get (.deref (.var "r")) 0)

theorem reader_typed {W S Γ} :
    HasType boxes W S Γ reader (.fn .constShared (.rref (.cls .constBorrowed 0)) .int) :=
  .lamConst rfl rfl (by simp [Expr.locs])
    (.get (q := .constBorrowed) (c := 0) (f := ⟨.int, true⟩) (.rderef (.var (by simp [Ctx.ext])))
      rfl rfl)

/-- `var c = Box(1); reader(c)`, for a `mut shared` or a `const shared` box: views of cells are
covariant, so the same reader takes both. -/
theorem covariant_reads_typed (q : Cap) (hq : q = .constShared ∨ q = .mutShared) :
    HasType boxes none [] .empty
      (.letE "c" (.ref (box q 1)) (.app reader (.view (.var "c")))) .int := by
  have hb : HasType boxes none [] .empty (box q 1) (.cls q 0) := by
    rcases hq with rfl | rfl
    · exact frozen_box_typed
    · exact .new (q := .mutShared) (fs := [⟨.int, true⟩]) rfl
        (by intro f hf; simp at hf; subst hf; rfl) (.cons .int .nil)
  have hm : (Ty.cls q 0).isMu = false := by rcases hq with rfl | rfl <;> rfl
  exact .letE (.ref hm hb)
    (.app reader_typed (.view (.var (t := .ref (.cls q 0)) (by simp [Ctx.ext])) (.cell .borrow)))

/-- `var c = mut Box(1); (view c) := const Box(2)` is ill typed: a cell of `mut shared Box`
never receives a `const shared Box`, which its other readers would then write. Only invariant
`ref T` references write (Java's `ArrayStoreException`, ruled out statically). -/
theorem covariant_write_rejected {W S Γ t} :
    ¬ HasType boxes W S Γ (.assign (.view (.ref (box .mutShared 1))) (box .constShared 2)) t := by
  intro h
  cases h with
  | assign hr hv =>
    cases hr with
    | view he hle =>
      cases he with
      | ref _ hb => cases hb; cases hle; cases hv

/-- The kernel runs `counter` with the executable semantics: it evaluates to `1`. -/
theorem counter_evaluates : ∃ μ, eval 100 #[] counter = .value μ (.int 1) := ⟨_, rfl⟩

/-- The kernel runs `bumper(1)`: it evaluates to `2`. -/
theorem bumper_evaluates : ∃ μ, eval 100 #[] (.app bumper (.int 1)) = .value μ (.int 2) :=
  ⟨_, rfl⟩

/-- What `eval` computes, `Runs` derives: `counter` runs to `1`. -/
theorem counter_runs : ∃ μ, Runs [] counter μ (.int 1) := by
  obtain ⟨μ, h⟩ := counter_evaluates
  exact ⟨μ.toList, ((eval_sound 100 (μ := #[]) (e := counter)).1 h).1⟩

end BabbleFormal.Featherweight
