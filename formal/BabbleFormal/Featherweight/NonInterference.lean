/-
  BabbleFormal.Featherweight.NonInterference
  Heap-frame non-interference for Featherweight Babble (`BIP046-P3`, `BIP044` Bridge 4): a run
  never changes a location its term cannot reach through the heap, whatever it does to the
  objects it can reach or allocates. This is the frame property of the semantics, and it needs no
  typing. With deep immutability it gives closure-capture soundness (`BIP044` Bridge 6): calling
  a `const shared` closure on a deeply immutable argument leaves every existing location as it
  was, even when the closure builds and writes fresh objects of its own.
-/
import BabbleFormal.Featherweight.Freeze

namespace BabbleFormal.Featherweight

variable {CT : ClassTable}

/-! ### The frame property -/

/-- `R` is closed under the pointers of `μ`: whatever an object of `R` points to is in `R`. -/
def Closed (μ : Heap) (R : Loc → Prop) : Prop := ∀ l l', R l → PointsTo μ l l' → R l'

/-- `R`, together with the locations from `n` on. -/
def Closed.ext (R : Loc → Prop) (n : Nat) : Loc → Prop := fun l => R l ∨ n ≤ l

theorem PointsTo.lt {μ : Heap} {l l' : Loc} (h : PointsTo μ l l') : l < μ.length := by
  cases h with
  | field ho => exact (List.getElem?_eq_some_iff.mp ho).1
  | cell ho => exact (List.getElem?_eq_some_iff.mp ho).1

/-- A heap that a step leaves as it is keeps `R` closed, with or without the fresh locations. -/
theorem Closed.stay {μ : Heap} {R : Loc → Prop} (hc : Closed μ R) :
    Closed μ (Closed.ext R μ.length) := by
  intro l l' hl hp
  rcases hl with hl | hl
  · exact .inl (hc l l' hl hp)
  · exact absurd hp.lt (Nat.not_lt.mpr hl)

/-- Allocating an object that points only into `R` keeps `R` and the fresh location closed. -/
theorem Closed.alloc {μ : Heap} {R : Loc → Prop} {o : HObj} (hc : Closed μ R)
    (ho : ∀ l', PointsTo [o] 0 l' → R l') : Closed (μ ++ [o]) (Closed.ext R μ.length) := by
  intro l l' hl hp
  by_cases hlt : l < μ.length
  · have hp' : PointsTo μ l l' := by
      cases hp with
      | field h hv hl' => exact .field (by rwa [List.getElem?_append_left hlt] at h) hv hl'
      | cell h hl' => exact .cell (by rwa [List.getElem?_append_left hlt] at h) hl'
    rcases hl with hl | hl
    · exact .inl (hc l l' hl hp')
    · exact absurd hlt (Nat.not_lt.mpr hl)
  · have hl0 : l = μ.length := by
      have h1 := hp.lt; rw [List.length_append, List.length_singleton] at h1
      exact Nat.le_antisymm (Nat.lt_succ_iff.mp h1) (Nat.not_lt.mp hlt)
    subst hl0
    have hp' : PointsTo [o] 0 l' := by
      cases hp with
      | field h hv hl' => exact .field (by simpa using h) hv hl'
      | cell h hl' => exact .cell (by simpa using h) hl'
    exact .inl (ho l' hp')

/-- Overwriting an object of `R` with one that points only into `R` keeps `R` closed. -/
theorem Closed.update {μ : Heap} {R : Loc → Prop} {l0 : Loc} {o : HObj} (hc : Closed μ R)
    (ho : ∀ l', PointsTo [o] 0 l' → R l') :
    Closed (μ.set l0 o) (Closed.ext R μ.length) := by
  intro l l' hl hp
  by_cases heq : l = l0
  · subst heq
    have hlt := hp.lt; simp only [List.length_set] at hlt
    have hp' : PointsTo [o] 0 l' := by
      cases hp with
      | field h hv hl' => exact .field (by simpa [List.getElem?_set_self hlt] using h) hv hl'
      | cell h hl' => exact .cell (by simpa [List.getElem?_set_self hlt] using h) hl'
    exact .inl (ho l' hp')
  · have hp' : PointsTo μ l l' := by
      cases hp with
      | field h hv hl' => exact .field (by rwa [List.getElem?_set_ne (Ne.symm heq)] at h) hv hl'
      | cell h hl' => exact .cell (by rwa [List.getElem?_set_ne (Ne.symm heq)] at h) hl'
    rcases hl with hl | hl
    · exact .inl (hc l l' hl hp')
    · exact absurd hp'.lt (Nat.not_lt.mpr hl)

/-- What a step reaches: the frame property of one step. If `R` holds the term's locations and
is closed under the heap's pointers, the step changes no location outside `R`, never shrinks
the heap, and leaves a term and a heap for which `R` with the fresh locations is again closed. -/
theorem Step.frame_prop {μ e μ' e'} (hs : Step μ e μ' e') {R : Loc → Prop}
    (he : ∀ l ∈ e.locs, R l) (hc : Closed μ R) :
    (∀ l, ¬ R l → l < μ.length → μ'[l]? = μ[l]?) ∧ μ.length ≤ μ'.length ∧
      (∀ l ∈ e'.locs, Closed.ext R μ.length l) ∧ Closed μ' (Closed.ext R μ.length) := by
  induction hs with
  | frame _ _ ih =>
    obtain ⟨h1, h2, h3, h4⟩ := ih (fun l hl => he l (Frame.locs_hole _ hl)) hc
    refine ⟨h1, h2, fun l hl => ?_, h4⟩
    rcases Frame.locs_plug _ _ _ hl with hl | hl
    · exact h3 l hl
    · exact .inl (he l hl)
  | raise =>
    exact ⟨fun _ _ _ => rfl, Nat.le_refl _, fun l hl => .inl (he l (Frame.locs_hole _ hl)),
      hc.stay⟩
  | bin hr => exact ⟨fun _ _ _ => rfl, Nat.le_refl _, by simp [BinOp.apply_locs hr], hc.stay⟩
  | app =>
    refine ⟨fun _ _ _ => rfl, Nat.le_refl _, fun l hl => .inl (he l ?_), hc.stay⟩
    rcases Expr.locs_subst _ hl with h | h <;> simp [Expr.locs, h]
  | letE =>
    refine ⟨fun _ _ _ => rfl, Nat.le_refl _, fun l hl => .inl (he l ?_), hc.stay⟩
    rcases Expr.locs_subst _ hl with h | h <;> simp [Expr.locs, h]
  | tryThrow =>
    refine ⟨fun _ _ _ => rfl, Nat.le_refl _, fun l hl => .inl (he l ?_), hc.stay⟩
    rcases Expr.locs_subst _ hl with h | h <;> simp [Expr.locs, h]
  | ref =>
    refine ⟨fun l _ hl => List.getElem?_append_left hl, by simp, ?_, hc.alloc ?_⟩
    · intro l hl; simp only [Expr.locs, List.mem_singleton] at hl; subst hl
      exact .inr (Nat.le_refl _)
    · intro l' hp
      cases hp with
      | field h => simp at h
      | cell h hl' => simp at h; subst h; exact he l' (by simpa [Expr.locs] using hl')
  | new =>
    refine ⟨fun l _ hl => List.getElem?_append_left hl, by simp, ?_, hc.alloc ?_⟩
    · intro l hl; simp only [Expr.locs, List.mem_singleton] at hl; subst hl
      exact .inr (Nat.le_refl _)
    · intro l' hp
      cases hp with
      | field h hv hl' =>
        simp at h; obtain ⟨rfl, rfl, rfl⟩ := h
        exact he l' (by simpa [Expr.locs] using Exprs.locs_toList hv hl')
      | cell h => simp at h
  | deref ho =>
    refine ⟨fun _ _ _ => rfl, Nat.le_refl _, fun l hl => .inl ?_, hc.stay⟩
    exact hc _ l (he _ (by simp [Expr.locs])) (.cell ho hl)
  | get ho hv =>
    refine ⟨fun _ _ _ => rfl, Nat.le_refl _, fun l hl => .inl ?_, hc.stay⟩
    exact hc _ l (he _ (by simp [Expr.locs])) (.field ho (List.mem_of_getElem? hv) hl)
  | @assign v μ0 l0 w hv ho =>
    have hR : R l0 := he l0 (by simp [Expr.locs])
    refine ⟨fun l hl _ => List.getElem?_set_ne (fun h => hl (by subst h; exact hR)), by simp,
      fun l hl => .inl (he l (by simp [Expr.locs, hl])), hc.update ?_⟩
    intro l' hp
    cases hp with
    | field h => simp at h
    | cell h hl' => simp at h; subst h; exact he l' (by simp [Expr.locs, hl'])
  | @set v μ0 l0 i q c fs hv ho hi =>
    have hR : R l0 := he l0 (by simp [Expr.locs])
    refine ⟨fun l hl _ => List.getElem?_set_ne (fun h => hl (by subst h; exact hR)), by simp,
      fun l hl => .inl (he l (by simp [Expr.locs, hl])), hc.update ?_⟩
    intro l' hp
    cases hp with
    | field h hw hl' =>
      simp at h; obtain ⟨rfl, rfl, rfl⟩ := h
      rcases List.mem_or_eq_of_mem_set hw with hw | rfl
      · exact hc l0 l' hR (.field ho hw hl')
      · exact he l' (by simp [Expr.locs, hl'])
    | cell h => simp at h
  | tryStep _ ih =>
    obtain ⟨h1, h2, h3, h4⟩ := ih (fun l hl => he l (by simp [Expr.locs, hl])) hc
    refine ⟨h1, h2, fun l hl => ?_, h4⟩
    simp only [Expr.locs, List.mem_append] at hl
    rcases hl with hl | hl
    · exact h3 l hl
    · exact .inl (he l (by simp [Expr.locs, hl]))
  | freezingStep _ ih =>
    obtain ⟨h1, h2, h3, h4⟩ := ih (fun l hl => he l (by simpa [Expr.locs] using hl)) hc
    exact ⟨h1, h2, fun l hl => h3 l (by simpa [Expr.locs] using hl), h4⟩
  | _ => exact ⟨fun _ _ _ => rfl, Nat.le_refl _,
      fun l hl => .inl (he l (by simp_all [Expr.locs])), hc.stay⟩

/-- A freeze only retags objects: whatever the frozen heap points to, the heap did. -/
theorem FreezeHeap.points {μ μ' : Heap} {P : Loc → Prop} (hf : FreezeHeap μ P μ') {l l' : Loc}
    (hp : PointsTo μ' l l') : PointsTo μ l l' := by
  by_cases hP : P l
  · have h := (hf.2 l).1 hP
    cases hp with
    | field ho hv hl' =>
      rw [h] at ho
      cases hμ : μ[l]? with
      | none => rw [hμ] at ho; cases ho
      | some o =>
        rw [hμ] at ho
        cases o with
        | cell => cases ho
        | obj q c vs => simp only [Option.map, HObj.freeze] at ho; cases ho; exact .field hμ hv hl'
    | cell ho hl' =>
      rw [h] at ho
      cases hμ : μ[l]? with
      | none => rw [hμ] at ho; cases ho
      | some o =>
        rw [hμ] at ho
        cases o with
        | cell => simp only [Option.map, HObj.freeze] at ho; cases ho; exact .cell hμ hl'
        | obj => cases ho
  · have h := (hf.2 l).2 hP
    cases hp with
    | field ho hv hl' => rw [h] at ho; exact .field ho hv hl'
    | cell ho hl' => rw [h] at ho; exact .cell ho hl'

/-- The frame property of `Run`: a freeze retags only the graph of a location of the term. -/
theorem Run.frame_prop {μ e μ' e'} (hs : Run μ e μ' e') {R : Loc → Prop}
    (he : ∀ l ∈ e.locs, R l) (hc : Closed μ R) :
    (∀ l, ¬ R l → l < μ.length → μ'[l]? = μ[l]?) ∧ μ.length ≤ μ'.length ∧
      (∀ l ∈ e'.locs, Closed.ext R μ.length l) ∧ Closed μ' (Closed.ext R μ.length) := by
  cases hs with
  | step hs => exact hs.frame_prop he hc
  | @freeze E μ0 l0 μ1 _ _ hf =>
    have hR : ∀ {l'}, Reaches μ l0 l' → R l' := by
      intro l' hr
      induction hr with
      | refl => exact he l0 (ECtx.locs_sub' E (by simp [Expr.locs]))
      | tail _ hp ih => exact hc _ _ ih hp
    refine ⟨fun l hl _ => (hf.2 l).2 (fun hg => hl (hR hg.1)), Nat.le_of_eq hf.1.symm,
      fun l hl => .inl ?_, fun l l' hl hp => ?_⟩
    · rcases E.locs_swap _ (.freezeObj (.loc l0)) hl with h | h
      · simp only [Expr.locs, List.mem_singleton] at h; subst h
        exact he _ (ECtx.locs_sub' E (by simp [Expr.locs]))
      · exact he l h
    · rcases hl with hl | hl
      · exact .inl (hc l l' hl (hf.points hp))
      · exact absurd ((hf.points hp).lt) (Nat.not_lt.mpr hl)
  | freezeFail =>
    refine ⟨fun _ _ _ => rfl, Nat.le_refl _, fun l hl => .inl ?_, hc.stay⟩
    rcases ECtx.locs_swap _ _ (.freezeObj (.loc _)) hl with h | h
    · simp [Expr.locs] at h
    · exact he l h

/-- **Heap-frame non-interference** (`BIP044` Bridge 4): however long a term runs, freezes
included, a location outside every set that holds its locations and is closed under the heap's
pointers keeps its object. The semantics alone guarantees it; the term need not be well typed. -/
theorem Runs.frame {μ e μ' e'} (hs : Runs μ e μ' e') :
    ∀ {R : Loc → Prop}, (∀ l ∈ e.locs, R l) → Closed μ R →
      ∀ l, ¬ R l → l < μ.length → μ'[l]? = μ[l]? := by
  induction hs with
  | refl => intros; rfl
  | step hs₁ _ ih =>
    intro R he hc l hl hlt
    obtain ⟨h1, h2, h3, h4⟩ := hs₁.frame_prop he hc
    rw [ih h3 h4 l (by rintro (h | h); exact hl h; exact absurd hlt (Nat.not_lt.mpr h))
        (Nat.lt_of_lt_of_le hlt h2),
      h1 l hl hlt]

/-- **Heap-frame non-interference**, by reachability: a run changes no location that no
location of its term reaches. -/
theorem heap_frame_non_interference {μ e μ' e'} (hs : Runs μ e μ' e') {l : Loc}
    (hl : l < μ.length) (hr : ¬ ∃ r ∈ e.locs, Reaches μ r l) : μ'[l]? = μ[l]? :=
  hs.frame (R := fun l => ∃ r ∈ e.locs, Reaches μ r l) (fun l hl => ⟨l, hl, .refl⟩)
    (fun _ _ ⟨r, hr, hrl⟩ hp => ⟨r, hr, .tail hrl hp⟩) l hr hl

/-! ### Closure-capture soundness -/

/-- **Closure-capture soundness** (`BIP044` Bridge 6): a `const shared` closure captures only
deeply immutable values, so calling it on a deeply immutable argument changes no location that
existed before the call. It may still allocate objects, write them and freeze them (`BIP044`
Bridge 4: a pure function mutates only its own fresh graphs). -/
theorem const_closure_non_interference {S μ f v a r μ' e'} (hμ : HeapOk CT S μ)
    (hfv : Value f) (hf : HasType CT none S .empty f (.fn .constShared a r))
    (hvv : Value v) (hv : HasType CT none S .empty v a) (ha : a.Imm)
    (hs : Runs μ (.app f v) μ' e') : ∀ l < μ.length, μ'[l]? = μ[l]? := by
  obtain ⟨x, b, rfl⟩ := canon_fn hfv hf
  have hfz : ∀ r ∈ (Expr.app (.lam x a b) v).locs, Frozen S r := by
    intro r hr
    simp only [Expr.locs, List.mem_append] at hr
    rcases hr with hr | hr
    · cases hf with
      | lamMut hq => rcases hq with h | h <;> cases h
      | lamConst _ _ hl _ => exact hl r hr
    · exact imm_locs hvv hv ha r hr
  intro l hl
  by_cases hreach : ∃ r ∈ (Expr.app (.lam x a b) v).locs, Reaches μ r l
  · obtain ⟨r, hr, hrl⟩ := hreach
    refine hs.frozen_unchanged hμ (by intro _ h; cases h) (.app hf hv)
      (Frozen.reaches hμ (hfz r hr) hrl) (by intro _ h; cases h) ?_
    intro n hn
    simp only [Expr.freezes, List.mem_append] at hn
    rcases hn with hn | hn
    · have h0 := hf.value_freezes .lam
      simp only [Expr.freezes] at h0; rw [h0] at hn; cases hn
    · rw [hv.value_freezes hvv] at hn; cases hn
  · exact heap_frame_non_interference hs hl hreach

end BabbleFormal.Featherweight
