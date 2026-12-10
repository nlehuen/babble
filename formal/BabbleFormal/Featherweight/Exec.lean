/-
  BabbleFormal.Featherweight.Exec
  An executable Featherweight Babble (`BIP046-P3`): `step` computes the small-step relation
  `Step`, over an array heap so that allocation and writes cost constant time, and `eval` runs a
  term until it is a value, an uncaught `throw`, stuck, or out of fuel.

  `step_iff` proves that `step` is exactly `Step`: it steps a term if and only if `Step` does,
  to the same heap and term. As a corollary, `Step` is deterministic. `eval_sound` proves that
  what `eval` reports is reached by `Runs`. The freezes of existing graphs that `Run` adds to
  `Step` are not executed: `eval` reports a `freezeObj` redex as stuck.
-/
import BabbleFormal.Featherweight.Scalar

namespace BabbleFormal.Featherweight

/-- Heaps as arrays, for execution. -/
abbrev AHeap := Array HObj

def Expr.isValue : Expr → Bool
  | .int _ | .bool _ | .lit _ | .exn _ | .loc _ | .lam .. => true
  | _ => false

theorem Expr.isValue_iff {e : Expr} : e.isValue = true ↔ Value e := by
  constructor
  · intro h
    cases e <;> simp [Expr.isValue] at h
    all_goals first | exact .int | exact .bool | exact .lit | exact .exn | exact .loc | exact .lam
  · intro h; cases h <;> rfl

theorem Expr.isValue_false {e : Expr} : e.isValue = false ↔ ¬ Value e := by
  rw [← Expr.isValue_iff]; simp

/-- The value a term throws, when it is `throw v` for a value `v`. -/
def Expr.raised? : Expr → Option Expr
  | .throw v => if v.isValue then some v else none
  | _ => none

theorem Expr.raised?_eq_some {e v : Expr} : e.raised? = some v ↔ e = .throw v ∧ Value v := by
  cases e <;> simp [Expr.raised?]
  rename_i w
  constructor
  · rintro ⟨h, rfl⟩; exact ⟨rfl, Expr.isValue_iff.mp h⟩
  · rintro ⟨rfl, h⟩; exact ⟨Expr.isValue_iff.mpr h, rfl⟩

theorem Expr.raised?_eq_none {e : Expr} : e.raised? = none ↔ ∀ v, e = .throw v → ¬ Value v := by
  constructor
  · intro h v he hv
    have := Expr.raised?_eq_some.mpr ⟨he, hv⟩
    rw [h] at this; cases this
  · intro h
    cases hr : e.raised? with
    | none => rfl
    | some v => exact absurd (Expr.raised?_eq_some.mp hr).2 (h v (Expr.raised?_eq_some.mp hr).1)

/-- Plug the result of a step of a hole into its frame. -/
def plugR (F : Frame) : Option (AHeap × Expr) → Option (AHeap × Expr) :=
  Option.map fun p => (p.1, F.plug p.2)

mutual

/-- One step of `e` over the heap `μ`, if it has one. The heap is used linearly, so that its
updates happen in place. -/
def step (μ : AHeap) : Expr → Option (AHeap × Expr)
  | .var _ | .int _ | .bool _ | .lit _ | .exn _ | .loc _ | .lam .. => none
  | .bin op a b =>
    if a.isValue then
      if b.isValue then (op.apply a b).map (μ, ·)
      else match b.raised? with
        | some v => some (μ, .throw v)
        | none => plugR (.binR op a) (step μ b)
    else match a.raised? with
      | some v => some (μ, .throw v)
      | none => plugR (.binL op b) (step μ a)
  | .ite c t e =>
    if c.isValue then
      match c with
      | .bool true => some (μ, t)
      | .bool false => some (μ, e)
      | _ => none
    else match c.raised? with
      | some v => some (μ, .throw v)
      | none => plugR (.ite t e) (step μ c)
  | .app f a =>
    if f.isValue then
      if a.isValue then
        match f with
        | .lam x _ b => some (μ, b.subst x a)
        | _ => none
      else match a.raised? with
        | some v => some (μ, .throw v)
        | none => plugR (.appR f) (step μ a)
    else match f.raised? with
      | some v => some (μ, .throw v)
      | none => plugR (.appL a) (step μ f)
  | .letE x v b =>
    if v.isValue then some (μ, b.subst x v)
    else match v.raised? with
      | some w => some (μ, .throw w)
      | none => plugR (.letE x b) (step μ v)
  | .ref e =>
    if e.isValue then
      let n := μ.size
      some (μ.push (.cell e), .loc n)
    else match e.raised? with
      | some v => some (μ, .throw v)
      | none => plugR .ref (step μ e)
  | .deref e =>
    if e.isValue then
      match e with
      | .loc l =>
        match μ[l]? with
        | some (.cell v) => some (μ, v)
        | _ => none
      | _ => none
    else match e.raised? with
      | some v => some (μ, .throw v)
      | none => plugR .deref (step μ e)
  | .assign r v =>
    if r.isValue then
      if v.isValue then
        match r with
        | .loc l =>
          match μ[l]? with
          | some (.cell _) => some (μ.setIfInBounds l (.cell v), v)
          | _ => none
        | _ => none
      else match v.raised? with
        | some w => some (μ, .throw w)
        | none => plugR (.assignR r) (step μ v)
    else match r.raised? with
      | some w => some (μ, .throw w)
      | none => plugR (.assignL v) (step μ r)
  | .new q c args => stepNew μ q c .nil args
  | .get e i =>
    if e.isValue then
      match e with
      | .loc l =>
        match μ[l]? with
        | some (.obj _ _ fs) =>
          match fs[i]? with
          | some v => some (μ, v)
          | none => none
        | _ => none
      | _ => none
    else match e.raised? with
      | some v => some (μ, .throw v)
      | none => plugR (.get i) (step μ e)
  | .set e i v =>
    if e.isValue then
      if v.isValue then
        match e with
        | .loc l =>
          match μ[l]? with
          | some (.obj q c fs) =>
            if i < fs.length then some (μ.setIfInBounds l (.obj q c (fs.set i v)), v) else none
          | _ => none
        | _ => none
      else match v.raised? with
        | some w => some (μ, .throw w)
        | none => plugR (.setR e i) (step μ v)
    else match e.raised? with
      | some w => some (μ, .throw w)
      | none => plugR (.setL i v) (step μ e)
  | .throw e =>
    if e.isValue then none
    else match e.raised? with
      | some v => some (μ, .throw v)
      | none => plugR .throw (step μ e)
  | .tryE b x h =>
    if b.isValue then some (μ, b)
    else match b.raised? with
      | some v => some (μ, h.subst x v)
      | none => (step μ b).map fun p => (p.1, .tryE p.2 x h)
  | .view e =>
    if e.isValue then some (μ, e)
    else match e.raised? with
      | some v => some (μ, .throw v)
      | none => plugR .view (step μ e)
  | .freeze e => some (μ, .freezing μ.size e)
  | .freezing n e =>
    if e.isValue then some (μ, e)
    else match e.raised? with
      | some v => some (μ, .throw v)
      | none => (step μ e).map fun p => (p.1, .freezing n p.2)
  | .freezeObj e =>
    if e.isValue then none
    else match e.raised? with
      | some v => some (μ, .throw v)
      | none => plugR .freezeObj (step μ e)

/-- A step of `new q c (done ++ args)`, whose arguments `done` are already values. -/
def stepNew (μ : AHeap) (q : Cap) (c : ClassId) (done : Exprs) : Exprs → Option (AHeap × Expr)
  | .nil =>
    let n := μ.size
    some (μ.push (.obj q.stored c done.toList), .loc n)
  | .cons e es =>
    if e.isValue then stepNew μ q c (done.append (.cons e .nil)) es
    else match e.raised? with
      | some v => some (μ, .throw v)
      | none => plugR (.new q c done es) (step μ e)

end

/-! ### `step` is sound -/

theorem Exprs.append_nil : ∀ (vs : Exprs), vs.append .nil = vs
  | .nil => rfl
  | .cons _ vs => by simp [Exprs.append, Exprs.append_nil vs]

theorem Exprs.append_assoc : ∀ (as bs cs : Exprs),
    (as.append bs).append cs = as.append (bs.append cs)
  | .nil, _, _ => rfl
  | .cons _ as, bs, cs => by simp [Exprs.append, Exprs.append_assoc as bs cs]

theorem Values.append : ∀ {vs ws : Exprs}, Values vs → Values ws → Values (vs.append ws)
  | .nil, _, _, h => h
  | .cons _ _, _, .cons hv hvs, h => .cons hv (Values.append hvs h)

/-- `step` through a frame: the hole's exception propagates, or the hole steps. -/
theorem plug_sound {μ : AHeap} {F : Frame} {e : Expr} {r : Option (AHeap × Expr)}
    {μ' : AHeap} {e' : Expr} (hF : F.Ok)
    (ih : ∀ μ' e', r = some (μ', e') → Step μ.toList e μ'.toList e')
    (h : (match e.raised? with
      | some v => some (μ, .throw v)
      | none => plugR F r) = some (μ', e')) : Step μ.toList (F.plug e) μ'.toList e' := by
  cases hr : e.raised? with
  | some v =>
    rw [hr] at h; simp only [Option.some.injEq, Prod.mk.injEq] at h
    obtain ⟨rfl, rfl⟩ := h
    obtain ⟨rfl, hv⟩ := Expr.raised?_eq_some.mp hr
    exact .raise hF hv
  | none =>
    rw [hr] at h
    simp only [plugR, Option.map_eq_some_iff] at h
    obtain ⟨⟨μ1, e1⟩, h1, h2⟩ := h
    simp only [Prod.mk.injEq] at h2; obtain ⟨rfl, rfl⟩ := h2
    exact .frame hF (ih _ _ h1)

theorem getElem?_toList' {μ : AHeap} {l : Nat} : μ.toList[l]? = μ[l]? := Array.getElem?_toList

mutual

theorem step_sound : ∀ (e : Expr) {μ μ' : AHeap} {e' : Expr},
    step μ e = some (μ', e') → Step μ.toList e μ'.toList e'
  | .var _, _, _, _, h => by simp [step] at h
  | .int _, _, _, _, h => by simp [step] at h
  | .bool _, _, _, _, h => by simp [step] at h
  | .lit _, _, _, _, h => by simp [step] at h
  | .exn _, _, _, _, h => by simp [step] at h
  | .loc _, _, _, _, h => by simp [step] at h
  | .lam .., _, _, _, h => by simp [step] at h
  | .bin op a b, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · rename_i ha
      split at h
      · simp only [Option.map_eq_some_iff, Prod.mk.injEq] at h
        obtain ⟨r, hr, rfl, rfl⟩ := h
        exact .bin hr
      · exact plug_sound (F := .binR op a) (.binR (Expr.isValue_iff.mp ha))
          (fun _ _ h => step_sound b h) h
    · exact plug_sound (F := .binL op b) .binL (fun _ _ h => step_sound a h) h
  | .ite c t e, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · split at h
      · simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h; exact .iteTrue
      · simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h; exact .iteFalse
      · cases h
    · exact plug_sound (F := .ite t e) .ite (fun _ _ h => step_sound c h) h
  | .app f a, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · rename_i hf
      split at h
      · rename_i ha
        split at h
        · simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
          exact .app (Expr.isValue_iff.mp ha)
        · cases h
      · exact plug_sound (F := .appR f) (.appR (Expr.isValue_iff.mp hf))
          (fun _ _ h => step_sound a h) h
    · exact plug_sound (F := .appL a) .appL (fun _ _ h => step_sound f h) h
  | .letE x v b, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · rename_i hv
      simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
      exact .letE (Expr.isValue_iff.mp hv)
    · exact plug_sound (F := .letE x b) .letE (fun _ _ h => step_sound v h) h
  | .ref e, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · rename_i hv
      simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
      rw [Array.toList_push, Array.size_eq_length_toList]
      exact .ref (Expr.isValue_iff.mp hv)
    · exact plug_sound (F := .ref) .ref (fun _ _ h => step_sound e h) h
  | .deref e, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · split at h
      · split at h
        · rename_i hl
          simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
          exact .deref (by rw [getElem?_toList']; exact hl)
        · cases h
      · cases h
    · exact plug_sound (F := .deref) .deref (fun _ _ h => step_sound e h) h
  | .assign r v, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · rename_i hr
      split at h
      · rename_i hv
        split at h
        · split at h
          · rename_i hl
            simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
            rw [Array.toList_setIfInBounds]
            exact .assign (Expr.isValue_iff.mp hv) (by rw [getElem?_toList']; exact hl)
          · cases h
        · cases h
      · exact plug_sound (F := .assignR r) (.assignR (Expr.isValue_iff.mp hr))
          (fun _ _ h => step_sound v h) h
    · exact plug_sound (F := .assignL v) .assignL (fun _ _ h => step_sound r h) h
  | .new q c args, μ, μ', e', h => by
    simp only [step] at h
    exact stepNew_sound args .nil .nil h
  | .get e i, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · split at h
      · split at h
        · rename_i hl
          split at h
          · rename_i hi
            simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
            exact .get (by rw [getElem?_toList']; exact hl) hi
          · cases h
        · cases h
      · cases h
    · exact plug_sound (F := .get i) .get (fun _ _ h => step_sound e h) h
  | .set e i v, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · rename_i he
      split at h
      · rename_i hv
        split at h
        · split at h
          · rename_i hl
            split at h
            · rename_i hi
              simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
              rw [Array.toList_setIfInBounds]
              exact .set (Expr.isValue_iff.mp hv) (by rw [getElem?_toList']; exact hl) hi
            · cases h
          · cases h
        · cases h
      · exact plug_sound (F := .setR e i) (.setR (Expr.isValue_iff.mp he))
          (fun _ _ h => step_sound v h) h
    · exact plug_sound (F := .setL i v) .setL (fun _ _ h => step_sound e h) h
  | .throw e, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · cases h
    · exact plug_sound (F := .throw) .throw (fun _ _ h => step_sound e h) h
  | .tryE b x hd, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · rename_i hb
      simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
      exact .tryVal (Expr.isValue_iff.mp hb)
    · split at h
      · rename_i v hr
        simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
        obtain ⟨rfl, hv⟩ := Expr.raised?_eq_some.mp hr
        exact .tryThrow hv
      · simp only [Option.map_eq_some_iff] at h
        obtain ⟨⟨μ1, e1⟩, h1, h2⟩ := h
        simp only [Prod.mk.injEq] at h2; obtain ⟨rfl, rfl⟩ := h2
        exact .tryStep (step_sound b h1)
  | .view e, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · rename_i hv
      simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
      exact .view (Expr.isValue_iff.mp hv)
    · exact plug_sound (F := .view) .view (fun _ _ h => step_sound e h) h
  | .freeze e, μ, μ', e', h => by
    simp only [step, Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
    rw [Array.size_eq_length_toList]; exact .freeze
  | .freezing n e, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · rename_i hv
      simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
      exact .freezingVal (Expr.isValue_iff.mp hv)
    · split at h
      · rename_i v hr
        simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
        obtain ⟨rfl, hv⟩ := Expr.raised?_eq_some.mp hr
        exact .freezingThrow hv
      · simp only [Option.map_eq_some_iff] at h
        obtain ⟨⟨μ1, e1⟩, h1, h2⟩ := h
        simp only [Prod.mk.injEq] at h2; obtain ⟨rfl, rfl⟩ := h2
        exact .freezingStep (step_sound e h1)
  | .freezeObj e, μ, μ', e', h => by
    simp only [step] at h
    split at h
    · cases h
    · exact plug_sound (F := .freezeObj) .freezeObj (fun _ _ h => step_sound e h) h

theorem stepNew_sound : ∀ (args done : Exprs) {μ μ' : AHeap} {q c e'}, Values done →
    stepNew μ q c done args = some (μ', e') →
      Step μ.toList (.new q c (done.append args)) μ'.toList e'
  | .nil, done, μ, μ', q, c, e', hd, h => by
    simp only [stepNew, Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h
    rw [Exprs.append_nil, Array.toList_push, Array.size_eq_length_toList]
    exact .new hd
  | .cons a es, done, μ, μ', q, c, e', hd, h => by
    simp only [stepNew] at h
    split at h
    · rename_i ha
      have := stepNew_sound es (done.append (.cons a .nil))
        (Values.append hd (.cons (Expr.isValue_iff.mp ha) .nil)) h
      rwa [Exprs.append_assoc] at this
    · exact plug_sound (F := .new q c done es) (.new hd) (fun _ _ h => step_sound a h) h

end

/-! ### `step` is complete -/

theorem Frame.plug_not_value' {F : Frame} {e : Expr} (hv : Value (F.plug e)) : False := by
  cases F <;> cases hv

theorem Value.no_step' {μ μ' : Heap} {v e' : Expr} (hv : Value v) (hs : Step μ v μ' e') :
    False := by
  cases hs with
  | frame => exact Frame.plug_not_value' hv
  | raise => exact Frame.plug_not_value' hv
  | _ => cases hv

theorem Frame.plug_eq_throw {F : Frame} {e v : Expr} (h : F.plug e = .throw v) :
    F = .throw ∧ e = v := by
  cases F <;> simp [Frame.plug] at h ⊢; exact h

/-- A raised exception does not step: it propagates. -/
theorem raised_no_step {μ μ' : Heap} {v e' : Expr} (hv : Value v)
    (hs : Step μ (.throw v) μ' e') : False := by
  generalize hx : Expr.throw v = x at hs
  cases hs with
  | frame _ hs' =>
    obtain ⟨rfl, rfl⟩ := Frame.plug_eq_throw hx.symm; exact Value.no_step' hv hs'
  | raise _ _ =>
    obtain ⟨rfl, h⟩ := Frame.plug_eq_throw hx.symm; rw [← h] at hv; cases hv
  | _ => cases hx

/-- A hole that steps is neither a value nor a raised exception. -/
theorem steps_raised_none {μ μ' : Heap} {e e' : Expr} (hs : Step μ e μ' e') :
    e.isValue = false ∧ e.raised? = none :=
  ⟨Expr.isValue_false.mpr (fun hv => Value.no_step' hv hs),
    Expr.raised?_eq_none.mpr (fun _ he hv => by subst he; exact raised_no_step hv hs)⟩

theorem stepNew_values {μ : AHeap} {q c} : ∀ {vs : Exprs} (done rest : Exprs), Values vs →
    stepNew μ q c done (vs.append rest) = stepNew μ q c (done.append vs) rest
  | .nil, done, rest, _ => by simp [Exprs.append, Exprs.append_nil]
  | .cons v vs, done, rest, .cons hv hvs => by
    simp only [Exprs.append, stepNew, Expr.isValue_iff.mpr hv, ite_true]
    rw [stepNew_values _ rest hvs, Exprs.append_assoc]; rfl

/-- What `step` computes through a frame of the step relation. -/
theorem step_plug {μ : AHeap} {F : Frame} (hF : F.Ok) {e : Expr} (hv : e.isValue = false) :
    step μ (F.plug e) = (match e.raised? with
      | some v => some (μ, .throw v)
      | none => plugR F (step μ e)) := by
  cases hF with
  | binL => simp [Frame.plug, step, hv]
  | binR ha => simp [Frame.plug, step, hv, Expr.isValue_iff.mpr ha]
  | ite => simp [Frame.plug, step, hv]
  | appL => simp [Frame.plug, step, hv]
  | appR hf => simp [Frame.plug, step, hv, Expr.isValue_iff.mpr hf]
  | letE => simp [Frame.plug, step, hv]
  | ref => simp [Frame.plug, step, hv]
  | deref => simp [Frame.plug, step, hv]
  | assignL => simp [Frame.plug, step, hv]
  | assignR hr => simp [Frame.plug, step, hv, Expr.isValue_iff.mpr hr]
  | new hvs =>
    simp only [Frame.plug, step]
    rw [stepNew_values _ _ hvs]
    simp [Exprs.append, stepNew, hv]
  | get => simp [Frame.plug, step, hv]
  | setL => simp [Frame.plug, step, hv]
  | setR hr => simp [Frame.plug, step, hv, Expr.isValue_iff.mpr hr]
  | throw => simp [Frame.plug, step, hv]
  | view => simp [Frame.plug, step, hv]
  | freezeObj => simp [Frame.plug, step, hv]

@[simp] theorem Expr.isValue_int {n : Int} : (Expr.int n).isValue = true := rfl
@[simp] theorem Expr.isValue_bool {b : Bool} : (Expr.bool b).isValue = true := rfl
@[simp] theorem Expr.isValue_loc {l : Loc} : (Expr.loc l).isValue = true := rfl
@[simp] theorem Expr.isValue_lam {x : String} {a : Ty} {b : Expr} :
    (Expr.lam x a b).isValue = true := rfl
@[simp] theorem Expr.isValue_throw {e : Expr} : (Expr.throw e).isValue = false := rfl

@[simp] theorem Expr.isValue_of {v : Expr} (hv : Value v) : v.isValue = true :=
  Expr.isValue_iff.mpr hv

@[simp] theorem Expr.raised?_throw {v : Expr} (hv : Value v) : (Expr.throw v).raised? = some v :=
  Expr.raised?_eq_some.mpr ⟨rfl, hv⟩

theorem step_complete {ν ν' : Heap} {e e' : Expr} (hs : Step ν e ν' e') :
    ∀ μ : AHeap, μ.toList = ν → ∃ μ' : AHeap, step μ e = some (μ', e') ∧ μ'.toList = ν' := by
  induction hs with
  | frame hF hs ih =>
    intro μ hμ
    obtain ⟨hv, hr⟩ := steps_raised_none hs
    obtain ⟨μ', h1, h2⟩ := ih μ hμ
    exact ⟨μ', by rw [step_plug hF hv, hr]; simp [plugR, h1], h2⟩
  | raise hF hv =>
    intro μ hμ
    refine ⟨μ, ?_, hμ⟩
    rw [step_plug hF rfl, Expr.raised?_throw hv]
  | bin hr =>
    intro μ hμ
    obtain ⟨ha, hb⟩ := BinOp.apply_values hr
    exact ⟨μ, by simp [step, ha, hb, hr], hμ⟩
  | iteTrue => intro μ hμ; exact ⟨μ, by simp [step], hμ⟩
  | iteFalse => intro μ hμ; exact ⟨μ, by simp [step], hμ⟩
  | app hv => intro μ hμ; exact ⟨μ, by simp [step, hv], hμ⟩
  | letE hv => intro μ hμ; exact ⟨μ, by simp [step, hv], hμ⟩
  | @ref v _ hv =>
    intro μ hμ; subst hμ
    exact ⟨μ.push (.cell v), by simp [step, hv], by simp⟩
  | deref hl =>
    intro μ hμ; subst hμ
    refine ⟨μ, ?_, rfl⟩
    rw [getElem?_toList'] at hl
    simp [step, hl]
  | @assign v _ l _ hv hl =>
    intro μ hμ; subst hμ
    refine ⟨μ.setIfInBounds l (.cell v), ?_, by simp⟩
    rw [getElem?_toList'] at hl
    simp [step, hv, hl]
  | @new vs _ q c hvs =>
    intro μ hμ; subst hμ
    refine ⟨μ.push (.obj q.stored c vs.toList), ?_, by simp⟩
    simp only [step]
    have := stepNew_values (μ := μ) (q := q) (c := c) .nil .nil hvs
    rw [Exprs.append_nil] at this
    rw [this]; simp [stepNew, Exprs.append]
  | get hl hi =>
    intro μ hμ; subst hμ
    refine ⟨μ, ?_, rfl⟩
    rw [getElem?_toList'] at hl
    simp [step, hl, hi]
  | @set v _ l i q c fs hv hl hi =>
    intro μ hμ; subst hμ
    refine ⟨μ.setIfInBounds l (.obj q c (fs.set i v)), ?_, by simp⟩
    rw [getElem?_toList'] at hl
    simp [step, hv, hl, hi]
  | tryVal hv => intro μ hμ; exact ⟨μ, by simp [step, hv], hμ⟩
  | tryThrow hv => intro μ hμ; exact ⟨μ, by simp [step, hv], hμ⟩
  | tryStep hs ih =>
    intro μ hμ
    obtain ⟨hv, hr⟩ := steps_raised_none hs
    obtain ⟨μ', h1, h2⟩ := ih μ hμ
    exact ⟨μ', by simp [step, hv, hr, h1], h2⟩
  | view hv => intro μ hμ; exact ⟨μ, by simp [step, hv], hμ⟩
  | freeze =>
    intro μ hμ; subst hμ
    exact ⟨μ, by simp [step], rfl⟩
  | freezingStep hs ih =>
    intro μ hμ
    obtain ⟨hv, hr⟩ := steps_raised_none hs
    obtain ⟨μ', h1, h2⟩ := ih μ hμ
    exact ⟨μ', by simp [step, hv, hr, h1], h2⟩
  | freezingVal hv => intro μ hμ; exact ⟨μ, by simp [step, hv], hμ⟩
  | freezingThrow hv => intro μ hμ; exact ⟨μ, by simp [step, hv], hμ⟩

/-- **The executable step is the step relation**: `step` steps a term exactly when `Step`
does, to the same heap and term. -/
theorem step_iff {μ : AHeap} {e : Expr} {ν' : Heap} {e' : Expr} :
    (∃ μ' : AHeap, step μ e = some (μ', e') ∧ μ'.toList = ν') ↔ Step μ.toList e ν' e' := by
  constructor
  · rintro ⟨μ', h, rfl⟩; exact step_sound e h
  · intro hs; exact step_complete hs μ rfl

/-- `Step` is deterministic. -/
theorem Step.deterministic {μ μ₁ μ₂ : Heap} {e e₁ e₂ : Expr} (h₁ : Step μ e μ₁ e₁)
    (h₂ : Step μ e μ₂ e₂) : μ₁ = μ₂ ∧ e₁ = e₂ := by
  obtain ⟨a₁, s₁, r₁⟩ := step_complete h₁ μ.toArray (by simp)
  obtain ⟨a₂, s₂, r₂⟩ := step_complete h₂ μ.toArray (by simp)
  rw [s₁] at s₂
  simp only [Option.some.injEq, Prod.mk.injEq] at s₂
  obtain ⟨rfl, rfl⟩ := s₂
  exact ⟨r₁.symm.trans r₂, rfl⟩

/-! ### Running -/

/-- How a run ends. -/
inductive Outcome where
  | value (μ : AHeap) (v : Expr)
  /-- An uncaught exception. -/
  | thrown (μ : AHeap) (v : Expr)
  /-- A term that is neither a value nor an uncaught exception, and has no step. The heap is
  dropped, so that `eval` holds no second reference to it while it steps, and the heap is
  updated in place. -/
  | stuck (e : Expr)
  /-- The fuel ran out: the run may resume from this heap and term. -/
  | outOfFuel (μ : AHeap) (e : Expr)
  deriving Inhabited

/-- Run `e` for at most `fuel` steps. -/
def eval : Nat → AHeap → Expr → Outcome
  | 0, μ, e => .outOfFuel μ e
  | n + 1, μ, e =>
    if e.isValue then .value μ e
    else match e.raised? with
      | some v => .thrown μ v
      | none =>
        match step μ e with
        | some (μ', e') => eval n μ' e'
        | none => .stuck e

/-- **`eval` is sound**: a value, an uncaught exception or a stuck term that `eval` reports is
reached by `Runs` from the initial heap and term, and so is where it runs out of fuel. -/
theorem eval_sound : ∀ (n : Nat) {μ : AHeap} {e : Expr},
    (∀ {μ' v}, eval n μ e = .value μ' v → Runs μ.toList e μ'.toList v ∧ Value v) ∧
    (∀ {μ' v}, eval n μ e = .thrown μ' v → Runs μ.toList e μ'.toList (.throw v) ∧ Value v) ∧
    (∀ {e'}, eval n μ e = .stuck e' →
      ∃ μ' : AHeap, Runs μ.toList e μ'.toList e' ∧ ¬ Value e' ∧
        ∀ ν e'', ¬ Step μ'.toList e' ν e'') ∧
    (∀ {μ' e'}, eval n μ e = .outOfFuel μ' e' → Runs μ.toList e μ'.toList e')
  | 0, _, _ => ⟨(fun h => by cases h), (fun h => by cases h), (fun h => by cases h),
      fun h => by
        simp only [eval, Outcome.outOfFuel.injEq] at h; obtain ⟨rfl, rfl⟩ := h; exact .refl⟩
  | n + 1, μ, e => by
    simp only [eval]
    split
    · rename_i hv
      refine ⟨fun h => ?_, (fun h => by cases h), (fun h => by cases h), (fun h => by cases h)⟩
      simp only [Outcome.value.injEq] at h; obtain ⟨rfl, rfl⟩ := h
      exact ⟨.refl, Expr.isValue_iff.mp hv⟩
    · rename_i hv
      split
      · rename_i v hr
        refine ⟨(fun h => by cases h), fun h => ?_, (fun h => by cases h), (fun h => by cases h)⟩
        simp only [Outcome.thrown.injEq] at h; obtain ⟨rfl, rfl⟩ := h
        obtain ⟨rfl, hv'⟩ := Expr.raised?_eq_some.mp hr
        exact ⟨.refl, hv'⟩
      · split
        · rename_i μ₁ e₁ hs
          have hstep := step_sound e hs
          obtain ⟨ih1, ih2, ih3, ih4⟩ := eval_sound n (μ := μ₁) (e := e₁)
          exact ⟨fun h => let ⟨r, v⟩ := ih1 h; ⟨.step (.step hstep) r, v⟩,
            fun h => let ⟨r, v⟩ := ih2 h; ⟨.step (.step hstep) r, v⟩,
            fun h => let ⟨μ', r, v, s⟩ := ih3 h; ⟨μ', .step (.step hstep) r, v, s⟩,
            fun h => .step (.step hstep) (ih4 h)⟩
        · rename_i hs
          refine ⟨(fun h => by cases h), (fun h => by cases h), fun h => ?_, (fun h => by cases h)⟩
          simp only [Outcome.stuck.injEq] at h; subst h
          refine ⟨μ, .refl, Expr.isValue_false.mp (by simpa using hv), fun ν e'' hs' => ?_⟩
          obtain ⟨μ', h1, _⟩ := step_complete hs' μ rfl
          rw [hs] at h1; cases h1

end BabbleFormal.Featherweight
