/-
  BabbleFormal.Featherweight.Immutability
  Deep immutability for Featherweight Babble (`BIP046-P3`), the operational form of `BIP053`
  §4.8's invariant: the object graph of a `const shared` object holds only `const shared` objects,
  no reference into it can write it outside the `freeze` region that built it, and no execution
  of a well-typed program changes any object in it once that region has closed.
-/
import BabbleFormal.Featherweight.Safety

namespace BabbleFormal.Featherweight

variable {CT : ClassTable}

/-- `l` points to `l'`: the object or cell at `l` holds a value that mentions `l'`. -/
inductive PointsTo (μ : Heap) : Loc → Loc → Prop where
  | field : μ[l]? = some (.obj c vs) → v ∈ vs → l' ∈ v.locs → PointsTo μ l l'
  | cell : μ[l]? = some (.cell v) → l' ∈ v.locs → PointsTo μ l l'

/-- `l'` is in the object graph of `l`. -/
inductive Reaches (μ : Heap) : Loc → Loc → Prop where
  | refl : Reaches μ l l
  | tail : Reaches μ l l₁ → PointsTo μ l₁ l' → Reaches μ l l'

/-! ### The graph of a `const shared` object is `const shared` -/

theorem FieldsOk.mem {S} : ∀ {vs ts} {v : Expr}, FieldsOk CT S vs ts → v ∈ vs →
    ∃ t ∈ ts, Value v ∧ HasType CT none S .empty v t
  | _, _, _, .nil, hm => by simp at hm
  | _ :: _, _ :: _, _, .cons hv ht h, hm => by
    rcases List.mem_cons.mp hm with rfl | hm
    · exact ⟨_, by simp, hv, ht⟩
    · obtain ⟨t, ht', h'⟩ := h.mem hm; exact ⟨t, List.mem_cons_of_mem _ ht', h'⟩

/-- A location typed `const shared` holds a `const shared` object. -/
theorem Frozen.of_type {W S Γ l c} (h : HasType CT W S Γ (.loc l) (.cls .constShared c)) :
    Frozen S l := by
  obtain ⟨s, hs, hl⟩ := loc_cls h
  cases hl with | own => exact ⟨_, hs⟩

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
    exact imm_locs hval hty (hq f hf) _ hl'
  | cell ho' _ =>
    rw [ho] at ho'; cases ho'
    simp [ObjOk] at hok

/-- The whole graph of a `const shared` object is `const shared`. -/
theorem Frozen.reaches {S μ} {l l' : Loc} (hμ : HeapOk CT S μ) (hl : Frozen S l)
    (hr : Reaches μ l l') : Frozen S l' := by
  induction hr with
  | refl => exact hl
  | tail _ hp ih => exact Frozen.points hμ ih hp

/-- **The deep-immutability invariant** (`BIP053` §4.8): outside the `freeze` region that built
it, every reference to an object in the graph of a `const shared` object is `const shared` or a
read-only `const borrowed` view. No reference that can write reaches the graph. -/
theorem deep_immutability_invariant {W S μ Γ t} {l l' : Loc} (hμ : HeapOk CT S μ)
    (hl : Frozen S l) (hr : Reaches μ l l') (hout : ∀ n, W = some n → l' < n)
    (h : HasType CT W S Γ (.loc l') t) :
    ∃ c, t = .cls .constShared c ∨ t = .cls .constBorrowed c := by
  obtain ⟨c, hc⟩ := Frozen.reaches hμ hl hr
  obtain ⟨s, hs, hlt⟩ : ∃ s, S[l']? = some s ∧ LocTy W l' s t := by
    cases h with | loc hs hl => exact ⟨_, hs, hl⟩
  rw [hc] at hs; cases hs
  cases hlt with
  | own => exact ⟨c, .inl rfl⟩
  | borrow => exact ⟨c, .inr rfl⟩
  | unique hW hn => exact absurd (hout _ hW) (Nat.not_lt.mpr hn)

/-! ### Open regions -/

theorem Exprs.freezes_append : ∀ (vs es : Exprs), (vs.append es).freezes = vs.freezes ++ es.freezes
  | .nil, _ => by simp [Exprs.append, Exprs.freezes]
  | .cons _ vs, es => by simp [Exprs.append, Exprs.freezes, Exprs.freezes_append vs es]

/-- The regions open in a frame's hole are open in the frame. -/
theorem Frame.freezes_hole (F : Frame) {e : Expr} {n : Loc} (h : n ∈ e.freezes) :
    n ∈ (F.plug e).freezes := by
  cases F <;> simp [Frame.plug, Expr.freezes, Exprs.freezes, Exprs.freezes_append, h]

/-- The regions open in a frame are open in its hole or in the frame itself. -/
theorem Frame.freezes_plug (F : Frame) (e e' : Expr) {n : Loc} (h : n ∈ (F.plug e').freezes) :
    n ∈ e'.freezes ∨ n ∈ (F.plug e).freezes := by
  cases F <;> simp only [Frame.plug, Expr.freezes, Exprs.freezes, Exprs.freezes_append,
    List.mem_append] at h ⊢ <;> grind

theorem HeapOk.cell_freezes {S μ} {l : Loc} {v : Expr} (hμ : HeapOk CT S μ)
    (ho : μ[l]? = some (.cell v)) : v.freezes = [] := by
  have hlt : l < S.length := by rw [← hμ.1]; exact (List.getElem?_eq_some_iff.mp ho).1
  obtain ⟨o, ho', hok⟩ := hμ.lookup (List.getElem?_eq_getElem hlt)
  rw [ho] at ho'; cases ho'
  cases hs : S[l] with
  | cell t => rw [hs] at hok; exact hok.2.value_freezes hok.1
  | obj => rw [hs] at hok; simp [ObjOk] at hok

theorem HeapOk.field_freezes {S μ} {l : Loc} {c vs} {v : Expr} (hμ : HeapOk CT S μ)
    (ho : μ[l]? = some (.obj c vs)) (hv : v ∈ vs) : v.freezes = [] := by
  have hlt : l < S.length := by rw [← hμ.1]; exact (List.getElem?_eq_some_iff.mp ho).1
  obtain ⟨o, ho', hok⟩ := hμ.lookup (List.getElem?_eq_getElem hlt)
  rw [ho] at ho'; cases ho'
  cases hs : S[l] with
  | cell => rw [hs] at hok; simp [ObjOk] at hok
  | obj =>
    rw [hs] at hok
    obtain ⟨_, _, _, _, hfs⟩ := hok
    obtain ⟨_, _, hval, ht⟩ := hfs.mem hv
    exact ht.value_freezes hval

theorem BinOp.eval_freezes (op : BinOp) (a b : Int) : (op.eval a b).freezes = [] := by
  cases op <;> simp only [BinOp.eval] <;> (try split) <;> rfl

/-- A step opens at most one region, at the next free location. -/
theorem Step.freezes_sub {S μ e μ' e'} {n : Loc} (hs : Step μ e μ' e') (hμ : HeapOk CT S μ)
    (hn : n ∈ e'.freezes) : n ∈ e.freezes ∨ n = μ.length := by
  induction hs with
  | frame _ _ ih =>
    rcases Frame.freezes_plug _ _ _ hn with h | h
    · rcases ih hμ h with h | h
      · exact .inl (Frame.freezes_hole _ h)
      · exact .inr h
    · exact .inl h
  | raise => exact .inl (Frame.freezes_hole _ hn)
  | bin => simp [BinOp.eval_freezes] at hn
  | app =>
    rcases Expr.freezes_subst _ hn with h | h <;> exact .inl (by simp [Expr.freezes, h])
  | letE =>
    rcases Expr.freezes_subst _ hn with h | h <;> exact .inl (by simp [Expr.freezes, h])
  | tryThrow =>
    rcases Expr.freezes_subst _ hn with h | h <;> exact .inl (by simp [Expr.freezes, h])
  | deref ho => rw [hμ.cell_freezes ho] at hn; simp at hn
  | get ho hv => rw [hμ.field_freezes ho (List.mem_of_getElem? hv)] at hn; simp at hn
  | tryStep _ ih =>
    simp only [Expr.freezes, List.mem_append] at hn
    rcases hn with h | h
    · rcases ih hμ h with h | h
      · exact .inl (by simp [Expr.freezes, h])
      · exact .inr h
    · exact .inl (by simp [Expr.freezes, h])
  | freezingStep _ ih =>
    simp only [Expr.freezes, List.mem_cons] at hn
    rcases hn with h | h
    · exact .inl (by simp [Expr.freezes, h])
    · rcases ih hμ h with h | h
      · exact .inl (by simp [Expr.freezes, h])
      · exact .inr h
  | freeze =>
    simp only [Expr.freezes, List.mem_cons] at hn
    rcases hn with h | h
    · exact .inr h
    · exact .inl (by simp [Expr.freezes, h])
  | _ => exact .inl (by simp_all [Expr.freezes])

/-! ### `const shared` objects are never written outside their region -/

/-- A step of a well-typed term leaves every `const shared` object outside its open regions as
it was. -/
theorem Step.frozen_unchanged {W S μ e μ' e' t} {l : Loc} (hs : Step μ e μ' e')
    (hμ : HeapOk CT S μ) (h : HasType CT W S .empty e t) (hl : Frozen S l)
    (hout : ∀ n, W = some n → l < n) (hfz : ∀ n ∈ e.freezes, l < n) : μ'[l]? = μ[l]? := by
  have hlen : l < μ.length := by
    obtain ⟨c, hc⟩ := hl; rw [hμ.1]; exact (List.getElem?_eq_some_iff.mp hc).1
  induction hs generalizing t W with
  | frame _ _ ih =>
    obtain ⟨u, he, _⟩ := Frame.inv h
    exact ih hμ he hout (fun n hn => hfz n (Frame.freezes_hole _ hn)) hlen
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
    | set he hq _ _ _ _ =>
      obtain ⟨s, hs, hlt⟩ := loc_cls he
      refine List.getElem?_set_ne ?_
      intro heq; subst heq
      obtain ⟨c, hc'⟩ := hl; rw [hc'] at hs; cases hs
      cases hlt with
      | own => rcases hq with h | h <;> cases h
      | borrow => rcases hq with h | h <;> cases h
      | unique hW hn => exact absurd (hout _ hW) (Nat.not_lt.mpr hn)
  | tryStep _ ih =>
    cases h with
    | tryE hb _ => exact ih hμ hb hout (fun n hn => hfz n (by simp [Expr.freezes, hn])) hlen
  | freezingStep _ ih =>
    cases h with
    | freezing he _ =>
      exact ih hμ (he.weakenCtx (Ctx.only_sub _ _))
        (fun n' h' => by cases h'; exact hfz _ (by simp [Expr.freezes]))
        (fun n' hn' => hfz n' (by simp [Expr.freezes, hn'])) hlen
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
  | view => rfl
  | freeze => rfl
  | freezingVal => rfl
  | freezingThrow => rfl

/-- Any number of steps leaves every `const shared` object outside the open regions as it was:
the regions a run opens start after every location allocated so far. -/
theorem Steps.frozen_unchanged {W S μ e μ' e' t} {l : Loc} (hs : Steps μ e μ' e')
    (hμ : HeapOk CT S μ) (hW : ∀ n, W = some n → n ≤ S.length) (h : HasType CT W S .empty e t)
    (hl : Frozen S l) (hout : ∀ n, W = some n → l < n) (hfz : ∀ n ∈ e.freezes, l < n) :
    μ'[l]? = μ[l]? := by
  induction hs generalizing S with
  | refl => rfl
  | step hs₁ _ ih =>
    obtain ⟨c, hc⟩ := id hl
    have hlen := (List.getElem?_eq_some_iff.mp hc).1
    rw [← hμ.1] at hlen
    obtain ⟨T, hμ₁, h₁⟩ := preservation hs₁ hμ hW h
    rw [ih hμ₁ (fun n hn => Nat.le_trans (hW n hn) (by simp)) h₁ (hl.weaken T)
        (fun n hn => (hs₁.freezes_sub hμ hn).elim (hfz n) (fun h => h ▸ hlen)),
      hs₁.frozen_unchanged hμ h hl hout hfz]

/-- **Deep immutability** (`BIP053` §4.8): however long a well-typed program with no `freeze` in
progress runs, no object in the graph of a `const shared` object changes. -/
theorem deep_immutability {S μ e μ' e' t} {l l' : Loc} (hμ : HeapOk CT S μ)
    (h : HasType CT none S .empty e t) (hfz : e.freezes = []) (hl : Frozen S l)
    (hr : Reaches μ l l') (hs : Steps μ e μ' e') : μ'[l']? = μ[l']? :=
  hs.frozen_unchanged hμ (by intro _ h; cases h) h (Frozen.reaches hμ hl hr)
    (by intro _ h; cases h) (by simp [hfz])

end BabbleFormal.Featherweight
