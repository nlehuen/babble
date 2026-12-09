/-
  BabbleFormal.Featherweight.Immutability
  Deep immutability for Featherweight Babble (`BIP046-P3` step 2.1), the operational form of
  `BIP053` §4.8's invariant: the object graph of a `const shared` object holds only `const shared`
  objects, every reference into it is `const shared`, and no execution of a well-typed program
  changes any object in it.
-/
import BabbleFormal.Featherweight.Safety

namespace BabbleFormal.Featherweight

variable {CT : ClassTable}

mutual

/-- The locations a term mentions, including those a closure has captured. -/
def Expr.locs : Expr → List Loc
  | .var _ => []
  | .int _ => []
  | .bool _ => []
  | .exn _ => []
  | .loc l => [l]
  | .bin _ a b => a.locs ++ b.locs
  | .ite c t e => c.locs ++ t.locs ++ e.locs
  | .lam _ _ b => b.locs
  | .app f a => f.locs ++ a.locs
  | .letE _ v b => v.locs ++ b.locs
  | .ref e => e.locs
  | .deref e => e.locs
  | .assign r v => r.locs ++ v.locs
  | .new _ _ args => args.locs
  | .get e _ => e.locs
  | .set e _ v => e.locs ++ v.locs
  | .throw e => e.locs
  | .tryE b _ h => b.locs ++ h.locs

def Exprs.locs : Exprs → List Loc
  | .nil => []
  | .cons e es => e.locs ++ es.locs

end

/-- `l` points to `l'`: the object or cell at `l` holds a value that mentions `l'`. -/
inductive PointsTo (μ : Heap) : Loc → Loc → Prop where
  | field : μ[l]? = some (.obj c vs) → v ∈ vs → l' ∈ v.locs → PointsTo μ l l'
  | cell : μ[l]? = some (.cell v) → l' ∈ v.locs → PointsTo μ l l'

/-- `l'` is in the object graph of `l`. -/
inductive Reaches (μ : Heap) : Loc → Loc → Prop where
  | refl : Reaches μ l l
  | tail : Reaches μ l l₁ → PointsTo μ l₁ l' → Reaches μ l l'

/-- The store typing says that `l` holds a `const shared` object. -/
def Frozen (S : StoreTy) (l : Loc) : Prop := ∃ c, S[l]? = some (.obj .constShared c)

theorem Frozen.weaken {S : StoreTy} {l : Loc} (T : StoreTy) (h : Frozen S l) : Frozen (S ++ T) l :=
  let ⟨c, hc⟩ := h; ⟨c, getElem?_append_of_some hc⟩

/-! ### The graph of a `const shared` object is `const shared` -/

theorem FieldsOk.mem {S} : ∀ {vs ts} {v : Expr}, FieldsOk CT S vs ts → v ∈ vs →
    ∃ t ∈ ts, Value v ∧ HasType CT S .empty v t
  | _, _, _, .nil, hm => by simp at hm
  | _ :: _, _ :: _, _, .cons hv ht h, hm => by
    rcases List.mem_cons.mp hm with rfl | hm
    · exact ⟨_, by simp, hv, ht⟩
    · obtain ⟨t, ht', h'⟩ := h.mem hm; exact ⟨t, List.mem_cons_of_mem _ ht', h'⟩

/-- A value of a deeply immutable type mentions only `const shared` objects. -/
theorem imm_locs {S Γ v t} (hv : Value v) (h : HasType CT S Γ v t) (hi : t.Imm) {l : Loc}
    (hl : l ∈ v.locs) : Frozen S l := by
  cases hv with
  | int => simp [Expr.locs] at hl
  | bool => simp [Expr.locs] at hl
  | exn => simp [Expr.locs] at hl
  | loc =>
    simp only [Expr.locs, List.mem_singleton] at hl; subst hl
    obtain ⟨s, hs, rfl⟩ := h.loc_inv
    cases s with
    | cell => cases hi
    | obj q c => cases hi; exact ⟨c, hs⟩
  | lam => cases h; cases hi

/-- A `const shared` object points only to `const shared` objects. -/
theorem Frozen.points {S μ} {l l' : Loc} (hμ : HeapOk CT S μ) (hl : Frozen S l)
    (hp : PointsTo μ l l') : Frozen S l' := by
  obtain ⟨c, hc⟩ := hl
  obtain ⟨o, ho, hok⟩ := hμ.lookup hc
  cases hp with
  | field ho' hv hl' =>
    rw [ho] at ho'; cases ho'
    obtain ⟨rfl, fs, _, hq, hfs⟩ := hok
    obtain ⟨t, ht, hval, hty⟩ := hfs.mem hv
    obtain ⟨f, hf, rfl⟩ := List.mem_map.mp ht
    exact imm_locs hval hty (hq f hf) hl'
  | cell ho' _ =>
    rw [ho] at ho'; cases ho'
    simp [ObjOk] at hok

/-- The whole graph of a `const shared` object is `const shared`. -/
theorem Frozen.reaches {S μ} {l l' : Loc} (hμ : HeapOk CT S μ) (hl : Frozen S l)
    (hr : Reaches μ l l') : Frozen S l' := by
  induction hr with
  | refl => exact hl
  | tail _ hp ih => exact Frozen.points hμ ih hp

/-- **The deep-immutability invariant** (`BIP053` §4.8): every reference to an object in the graph
of a `const shared` object, wherever it occurs, is `const shared`. No `mut` reference reaches the
graph. -/
theorem deep_immutability_invariant {S μ Γ t} {l l' : Loc} (hμ : HeapOk CT S μ)
    (hl : Frozen S l) (hr : Reaches μ l l') (h : HasType CT S Γ (.loc l') t) :
    ∃ c, t = .cls .constShared c := by
  obtain ⟨c, hc⟩ := Frozen.reaches hμ hl hr
  obtain ⟨s, hs, rfl⟩ := h.loc_inv
  rw [hc] at hs; cases hs; exact ⟨c, rfl⟩

/-! ### `const shared` objects are never written -/

/-- A step of a well-typed term leaves every `const shared` object as it was. -/
theorem Step.frozen_unchanged {S μ e μ' e' t} {l : Loc} (hs : Step μ e μ' e')
    (hμ : HeapOk CT S μ) (h : HasType CT S .empty e t) (hl : Frozen S l) : μ'[l]? = μ[l]? := by
  have hlen : l < μ.length := by
    obtain ⟨c, hc⟩ := hl; rw [hμ.1]; exact (List.getElem?_eq_some_iff.mp hc).1
  induction hs generalizing t with
  | frame _ _ ih => obtain ⟨u, he, _⟩ := Frame.inv h; exact ih hμ he hlen
  | ref _ => exact List.getElem?_append_left hlen
  | new _ => exact List.getElem?_append_left hlen
  | assign _ _ =>
    cases h with
    | assign hr _ =>
      have hc := loc_cell hr
      refine List.getElem?_set_ne ?_
      intro heq; subst heq
      obtain ⟨c, hc'⟩ := hl; rw [hc] at hc'; cases hc'
  | set _ _ _ =>
    cases h with
    | set he _ _ _ _ =>
      have hc := loc_obj he
      refine List.getElem?_set_ne ?_
      intro heq; subst heq
      obtain ⟨c, hc'⟩ := hl; rw [hc] at hc'; cases hc'
  | tryStep _ ih => cases h with | tryE hb _ => exact ih hμ hb hlen
  | raise => rfl
  | bin => rfl
  | iteTrue => rfl
  | iteFalse => rfl
  | app => rfl
  | letE => rfl
  | deref => rfl
  | get => rfl
  | tryVal => rfl
  | tryThrow => rfl

/-- Any number of steps leaves every `const shared` object as it was. -/
theorem Steps.frozen_unchanged {S μ e μ' e' t} {l : Loc} (hs : Steps μ e μ' e')
    (hμ : HeapOk CT S μ) (h : HasType CT S .empty e t) (hl : Frozen S l) : μ'[l]? = μ[l]? := by
  induction hs generalizing S t with
  | refl => rfl
  | step hs₁ _ ih =>
    obtain ⟨T, hμ₁, h₁⟩ := preservation hs₁ hμ h
    rw [ih hμ₁ h₁ (hl.weaken T), hs₁.frozen_unchanged hμ h hl]

/-- **Deep immutability** (`BIP053` §4.8): however long a well-typed program runs, no object in
the graph of a `const shared` object changes. -/
theorem deep_immutability {S μ e μ' e' t} {l l' : Loc} (hμ : HeapOk CT S μ)
    (h : HasType CT S .empty e t) (hl : Frozen S l) (hr : Reaches μ l l')
    (hs : Steps μ e μ' e') : μ'[l']? = μ[l']? :=
  hs.frozen_unchanged hμ h (Frozen.reaches hμ hl hr)

end BabbleFormal.Featherweight
