/-
  BabbleFormal.Featherweight.Safety
  Type safety of Featherweight Babble (`BIP046-I3`): Progress (a well-typed closed term is a
  value, an uncaught `throw v`, or steps), Preservation (a step keeps the term's type, under a
  store typing extended for the new heap), and their combination: a well-typed program never
  gets stuck.
-/
import BabbleFormal.Featherweight.Typing

namespace BabbleFormal.Featherweight

variable {CT : ClassTable}

/-! ### Region permissions -/

theorem LocTy.ofNone {W l s t} : LocTy none l s t → LocTy W l s t
  | .cell => .cell
  | .rcell h => .rcell h
  | .own hq => .own hq
  | .borrow => .borrow
  | .unique h _ => nomatch h

theorem Cap.Admits.ofNone {W : Option Loc} {q : Cap} {fs : List Field} (h : q.Admits none fs) :
    q.Admits W fs := by
  cases q with
  | mutUnique => exact absurd h.1 (by simp)
  | _ => exact h

mutual

/-- What is typed outside any region is typed inside every region. -/
theorem HasType.ofNone {W S Γ e t} : HasType CT none S Γ e t → HasType CT W S Γ e t
  | .var h => .var h
  | .int => .int
  | .bool => .bool
  | .long => .long
  | .double => .double
  | .str => .str
  | .exn => .exn
  | .loc h hl => .loc h hl.ofNone
  | .bin ha hb ho => .bin ha.ofNone hb.ofNone ho
  | .ite hc ht he => .ite hc.ofNone ht.ofNone he.ofNone
  | .lamMut hq ha hf hb => .lamMut hq ha hf hb
  | .lamConst ha hf hl hb => .lamConst ha hf hl hb
  | .app hf ha => .app hf.ofNone ha.ofNone
  | .letE hv hb => .letE hv.ofNone hb.ofNone
  | .ref hm h => .ref hm h.ofNone
  | .deref h => .deref h.ofNone
  | .rderef h => .rderef h.ofNone
  | .assign hr hv => .assign hr.ofNone hv.ofNone
  | .new hc hq hs => .new hc hq.ofNone hs.ofNone
  | .get h hc hf => .get h.ofNone hc hf
  | .set h hq hc hf hm hv => .set h.ofNone hq hc hf hm hv.ofNone
  | .throw h => .throw h.ofNone
  | .tryE hb hh => .tryE hb.ofNone hh.ofNone
  | .view h hle => .view h.ofNone hle
  | .freeze h => .freeze h
  | .freezing h hn => .freezing h hn
  | .freezeObj h hc => .freezeObj h.ofNone hc

theorem HasTypes.ofNone {W S Γ es ts} : HasTypes CT none S Γ es ts → HasTypes CT W S Γ es ts
  | .nil => .nil
  | .cons h hs => .cons h.ofNone hs.ofNone

end

/-- Outside any region, no value is a `mut unique` reference. -/
theorem HasType.none_not_mu {S Γ v t} (hv : Value v) (h : HasType CT none S Γ v t) :
    t.isMu = false := by
  cases hv with
  | loc =>
    cases h with
    | loc _ hl =>
      cases hl with
      | cell => rfl
      | rcell => rfl
      | own hq => rcases hq with rfl | rfl <;> rfl
      | borrow => rfl
      | unique hW => cases hW
  | _ => cases h <;> rfl

theorem Ty.frozen_not_mu (t : Ty) : t.frozen.isMu = false := by
  cases t <;> rfl

theorem Cap.Admits.none_cap {q : Cap} {fs : List Field} (h : q.Admits none fs) :
    q = .constShared ∨ q = .mutShared := by
  cases q with
  | constShared => exact .inl rfl
  | mutShared => exact .inr rfl
  | constBorrowed => exact h.elim
  | mutUnique => exact absurd h.1 (by simp)

/-- Reading through a `const borrowed` view of an object gives a view of what its owner reads. -/
theorem Ty.adapt_le_view {q : Cap} (hq : q = .constShared ∨ q = .mutShared) (t : Ty) :
    (q.adapt t).Le (Cap.constBorrowed.adapt t) := by
  rcases hq with rfl | rfl <;> cases t with
  | cls q c => cases q <;> first | exact .refl | exact .borrow
  | fn q a r => cases q <;> first | exact .refl | exact .fn
  | _ => exact .refl

/-! ### Canonical forms -/

theorem canon_int {W S Γ v} (hv : Value v) (h : HasType CT W S Γ v .int) : ∃ n, v = .int n := by
  cases hv with
  | int => exact ⟨_, rfl⟩
  | loc => cases h with | loc _ hl => cases hl
  | _ => cases h

theorem canon_bool {W S Γ v} (hv : Value v) (h : HasType CT W S Γ v .bool) :
    ∃ b, v = .bool b := by
  cases hv with
  | bool => exact ⟨_, rfl⟩
  | loc => cases h with | loc _ hl => cases hl
  | _ => cases h

/-- A value of a scalar type is a literal of its kind. -/
theorem canon_scalar {W S Γ v t k} (hv : Value v) (h : HasType CT W S Γ v t)
    (hk : t.sk? = some k) : ∃ x, v.scalar? = some x ∧ scalarKind? x = some k := by
  cases hv with
  | loc => cases h with | loc _ hl => cases hl <;> simp [Ty.sk?] at hk
  | lam => cases h <;> simp [Ty.sk?] at hk
  | exn => cases h; simp [Ty.sk?] at hk
  | _ => cases h <;> simp [Ty.sk?] at hk <;> subst hk <;> exact ⟨_, rfl, rfl⟩

/-- A literal has the type of its kind. -/
theorem HasType.scalar_kind {W S Γ e t x} (h : HasType CT W S Γ e t) (hx : e.scalar? = some x) :
    ∃ k, scalarKind? x = some k ∧ t.sk? = some k := by
  cases h <;> simp [Expr.scalar?] at hx <;> subst hx <;> exact ⟨_, rfl, rfl⟩

theorem ofScalar?_typed {W S Γ v r k} (h : Expr.ofScalar? v = some r)
    (hk : scalarKind? v = some k) : HasType CT W S Γ r k.ty := by
  cases v <;> simp [Expr.ofScalar?] at h <;> simp [scalarKind?] at hk <;> subst h hk
  · exact .bool
  · exact .int
  · exact .long
  · exact .double
  · exact .str

theorem canon_fn {W S Γ v q a r} (hv : Value v) (h : HasType CT W S Γ v (.fn q a r)) :
    ∃ x b, v = .lam x a b := by
  cases hv with
  | lam => cases h <;> exact ⟨_, _, rfl⟩
  | loc => cases h with | loc _ hl => cases hl
  | _ => cases h

theorem canon_loc {W S Γ v t} (hv : Value v) (h : HasType CT W S Γ v t)
    (ht : (∃ u, t = .ref u ∨ t = .rref u) ∨ ∃ q c, t = .cls q c) : ∃ l, v = .loc l := by
  cases hv with
  | loc => exact ⟨_, rfl⟩
  | _ => rcases ht with ⟨_, rfl | rfl⟩ | ⟨_, _, rfl⟩ <;> cases h

theorem loc_cell {W S Γ l t} (h : HasType CT W S Γ (.loc l) (.ref t)) :
    S[l]? = some (.cell t) := by
  cases h with | loc hs hl => cases hl; exact hs

theorem loc_rcell {W S Γ l t} (h : HasType CT W S Γ (.loc l) (.rref t)) :
    ∃ t0, S[l]? = some (.cell t0) ∧ t0.Le t := by
  cases h with | loc hs hl => cases hl with | rcell h0 => exact ⟨_, hs, h0⟩

theorem loc_cls {W S Γ l q c} (h : HasType CT W S Γ (.loc l) (.cls q c)) :
    ∃ s, S[l]? = some s ∧ LocTy W l s (.cls q c) := by
  cases h with | loc hs hl => exact ⟨_, hs, hl⟩

theorem LocTy.cls_inv {W l s q c} (h : LocTy W l s (.cls q c)) : ∃ q', s = .obj q' c := by
  cases h <;> exact ⟨_, rfl⟩

/-! ### Argument lists and fields -/

theorem HasTypes.append_inv {W S Γ} :
    ∀ {vs : Exprs} {e es ts}, HasTypes CT W S Γ (vs.append (.cons e es)) ts →
      ∃ ts1 u ts2, ts = ts1 ++ u :: ts2 ∧ HasTypes CT W S Γ vs ts1 ∧ HasType CT W S Γ e u ∧
        HasTypes CT W S Γ es ts2
  | .nil, _, _, _, .cons he hes => ⟨[], _, _, rfl, .nil, he, hes⟩
  | .cons _ vs, _, _, _, .cons hv hrest => by
    obtain ⟨ts1, u, ts2, rfl, h1, he, h2⟩ := HasTypes.append_inv (vs := vs) hrest
    exact ⟨_ :: ts1, u, ts2, rfl, .cons hv h1, he, h2⟩

theorem HasTypes.append {W S Γ} :
    ∀ {vs : Exprs} {e es ts1 u ts2}, HasTypes CT W S Γ vs ts1 → HasType CT W S Γ e u →
      HasTypes CT W S Γ es ts2 → HasTypes CT W S Γ (vs.append (.cons e es)) (ts1 ++ u :: ts2)
  | .nil, _, _, _, _, _, .nil, he, hes => .cons he hes
  | .cons _ _, _, _, _, _, _, .cons hv hvs, he, hes => .cons hv (HasTypes.append hvs he hes)

theorem FieldsOk.weaken {S vs fs} (T : StoreTy) :
    FieldsOk CT S vs fs → FieldsOk CT (S ++ T) vs fs
  | .nil => .nil
  | .cons hv ht h => .cons hv (ht.weakenStore T) (h.weaken T)

theorem FieldsOk.get {S} : ∀ {vs ts} {i : Nat} {t : Ty}, FieldsOk CT S vs ts →
    ts[i]? = some t → ∃ v, vs[i]? = some v ∧ Value v ∧ HasType CT none S .empty v t
  | [], [], _, _, .nil, hf => by simp at hf
  | _ :: _, _ :: _, 0, _, .cons hv ht _, hf => by
    simp only [List.getElem?_cons_zero, Option.some.injEq] at hf; subst hf
    exact ⟨_, rfl, hv, ht⟩
  | _ :: _, _ :: _, _ + 1, _, .cons _ _ h, hf => by
    simp only [List.getElem?_cons_succ] at hf ⊢; exact h.get hf

theorem FieldsOk.length {S} : ∀ {vs fs}, FieldsOk CT S vs fs → vs.length = fs.length
  | _, _, .nil => rfl
  | _, _, .cons _ _ h => by simp [h.length]

theorem FieldsOk.set {S} : ∀ {vs ts} {i : Nat} {t : Ty} {v}, FieldsOk CT S vs ts →
    ts[i]? = some t → Value v → HasType CT none S .empty v t → FieldsOk CT S (vs.set i v) ts
  | [], [], _, _, _, .nil, hf, _, _ => by simp at hf
  | _ :: _, _ :: _, 0, _, _, .cons _ _ h, hf, hv, ht => by
    simp only [List.getElem?_cons_zero, Option.some.injEq] at hf; subst hf
    exact .cons hv ht h
  | _ :: _, _ :: _, _ + 1, _, _, .cons hv' ht' h, hf, hv, ht => by
    simp only [List.getElem?_cons_succ] at hf
    exact .cons hv' ht' (h.set hf hv ht)

/-- Arguments that are not `mut unique` references become field values outside any region. -/
theorem FieldsOk.ofArgs {W S} : ∀ {args ts}, Values args →
    HasTypes CT W S .empty args ts → (∀ t ∈ ts, t.isMu = false) → FieldsOk CT S args.toList ts
  | .nil, _, _, .nil, _ => .nil
  | .cons _ _, _, .cons hv hvs, .cons ht hts, hm =>
    .cons hv (ht.regionFree hv (hm _ (.head _)))
      (FieldsOk.ofArgs hvs hts (fun t h => hm t (.tail _ h)))

/-- The `i`-th adapted field type. -/
theorem adapt_get {fs : List Field} {i : Nat} {f : Field} (q : Cap) (hf : fs[i]? = some f) :
    (fs.map (q.adapt ·.ty))[i]? = some (q.adapt f.ty) := by
  simp [hf]

/-! ### Heap typing -/

theorem ObjOk.weaken {S o s} (T : StoreTy) (h : ObjOk CT S o s) : ObjOk CT (S ++ T) o s := by
  cases o <;> cases s <;> simp only [ObjOk] at h ⊢
  · exact ⟨h.1, h.2.weakenStore T⟩
  · obtain ⟨hq', hc, fs, hfs, hq, hok⟩ := h; exact ⟨hq', hc, fs, hfs, hq, hok.weaken T⟩

theorem HeapOk.empty : HeapOk CT [] [] :=
  ⟨rfl, fun _ _ h => by simp at h⟩

/-- Allocating an object typed by a new store-typing entry keeps the heap typed. -/
theorem HeapOk.alloc {S μ o s} (h : HeapOk CT S μ) (ho : ObjOk CT (S ++ [s]) o s) :
    HeapOk CT (S ++ [s]) (μ ++ [o]) := by
  refine ⟨by simp [h.1], fun l s' hl => ?_⟩
  by_cases hlt : l < S.length
  · rw [List.getElem?_append_left hlt] at hl
    obtain ⟨o', ho', hok⟩ := h.2 l s' hl
    exact ⟨o', by rw [List.getElem?_append_left (by rw [h.1]; exact hlt)]; exact ho',
      hok.weaken [s]⟩
  · have hle : S.length ≤ l := Nat.le_of_not_lt hlt
    have hle' : μ.length ≤ l := by rw [h.1]; exact hle
    rw [List.getElem?_append_right hle] at hl
    have hl0 : l - S.length = 0 := by
      cases hk : l - S.length with
      | zero => rfl
      | succ k => rw [hk] at hl; simp at hl
    rw [hl0] at hl; simp only [List.getElem?_cons_zero, Option.some.injEq] at hl
    subst hl
    refine ⟨o, ?_, ho⟩
    rw [List.getElem?_append_right hle', h.1, hl0]; rfl

/-- Overwriting a location with an object of its store type keeps the heap typed. -/
theorem HeapOk.update {S μ l s o} (h : HeapOk CT S μ) (hl : S[l]? = some s) (ho : ObjOk CT S o s) :
    HeapOk CT S (μ.set l o) := by
  refine ⟨by simp [h.1], fun l' s' hl' => ?_⟩
  by_cases heq : l' = l
  · subst heq
    rw [hl] at hl'; cases hl'
    have : l' < μ.length := by rw [h.1]; exact (List.getElem?_eq_some_iff.mp hl).1
    exact ⟨o, by simp [this], ho⟩
  · obtain ⟨o', ho', hok⟩ := h.2 l' s' hl'
    exact ⟨o', by simp [Ne.symm heq, ho'], hok⟩

theorem HeapOk.lookup {S μ} {l : Loc} {s} (h : HeapOk CT S μ) (hl : S[l]? = some s) :
    ∃ o, μ[l]? = some o ∧ ObjOk CT S o s := h.2 l s hl

theorem HeapOk.obj {S : StoreTy} {μ : Heap} {l : Loc} {q : Cap} {c : ClassId} {fs : List Field}
    (hμ : HeapOk CT S μ) (hl : S[l]? = some (.obj q c))
    (hc : CT c = some fs) :
    ∃ vs, μ[l]? = some (.obj q c vs) ∧ q.Admits none fs ∧
      FieldsOk CT S vs (fs.map (q.adapt ·.ty)) := by
  obtain ⟨o, ho, hok⟩ := hμ.lookup hl
  cases o with
  | cell => simp [ObjOk] at hok
  | obj q' c' vs =>
    obtain ⟨rfl, rfl, fs', hc', hq, hfs⟩ := hok
    rw [hc] at hc'; cases hc'
    exact ⟨vs, ho, hq, hfs⟩

/-! ### Frames -/

/-- A term in a frame is typed through its hole: the hole has some type `u`, and any term of
type `u` (under an extended store typing) fills it back to the original type. -/
theorem Frame.inv {W S Γ e t} {F : Frame} (h : HasType CT W S Γ (F.plug e) t) :
    ∃ u, HasType CT W S Γ e u ∧ ∀ (T : StoreTy) e', HasType CT W (S ++ T) Γ e' u →
      HasType CT W (S ++ T) Γ (F.plug e') t := by
  cases F with
  | binL op b => cases h with
    | bin ha hb ho => exact ⟨_, ha, fun T _ h' => .bin h' (hb.weakenStore T) ho⟩
  | binR op a => cases h with
    | bin ha hb ho => exact ⟨_, hb, fun T _ h' => .bin (ha.weakenStore T) h' ho⟩
  | ite t' e'' => cases h with
    | ite hc ht he => exact ⟨_, hc, fun T _ h' => .ite h' (ht.weakenStore T) (he.weakenStore T)⟩
  | appL a => cases h with | app hf ha => exact ⟨_, hf, fun T _ h' => .app h' (ha.weakenStore T)⟩
  | appR f => cases h with | app hf ha => exact ⟨_, ha, fun T _ h' => .app (hf.weakenStore T) h'⟩
  | letE x b => cases h with
    | letE hv hb => exact ⟨_, hv, fun T _ h' => .letE h' (hb.weakenStore T)⟩
  | ref => cases h with | ref hm he => exact ⟨_, he, fun _ _ h' => .ref hm h'⟩
  | deref => cases h with
    | deref he => exact ⟨_, he, fun _ _ h' => .deref h'⟩
    | rderef he => exact ⟨_, he, fun _ _ h' => .rderef h'⟩
  | assignL v => cases h with
    | assign hr hv => exact ⟨_, hr, fun T _ h' => .assign h' (hv.weakenStore T)⟩
  | assignR r => cases h with
    | assign hr hv => exact ⟨_, hv, fun T _ h' => .assign (hr.weakenStore T) h'⟩
  | new q c vs es => cases h with
    | new hc hq hts =>
      obtain ⟨ts1, u, ts2, heq, h1, he, h2⟩ := HasTypes.append_inv hts
      exact ⟨u, he, fun T _ h' => .new hc hq (by
        rw [heq]; exact HasTypes.append (h1.weakenStore T) h' (h2.weakenStore T))⟩
  | get i => cases h with | get he hc hf => exact ⟨_, he, fun _ _ h' => .get h' hc hf⟩
  | setL i v => cases h with
    | set he hq hc hf hm hv =>
      exact ⟨_, he, fun T _ h' => .set h' hq hc hf hm (hv.weakenStore T)⟩
  | setR r i => cases h with
    | set he hq hc hf hm hv =>
      exact ⟨_, hv, fun T _ h' => .set (he.weakenStore T) hq hc hf hm h'⟩
  | throw => cases h with | throw he => exact ⟨_, he, fun _ _ h' => .throw h'⟩
  | view => cases h with | view he hle => exact ⟨_, he, fun _ _ h' => .view h' hle⟩
  | freezeObj => cases h with | freezeObj he hc => exact ⟨_, he, fun _ _ h' => .freezeObj h' hc⟩

/-! ### Progress -/

/-- A `freeze(x)` of a location, in evaluation position: `Run` performs it. -/
def FreezeRedex (e : Expr) : Prop := ∃ E l, ECtx.Ok E ∧ e = E.plug (.freezeObj (.loc l))

/-- A term that is not a value: an uncaught exception, a term that steps, or a freeze. -/
def Active (μ : Heap) (e : Expr) : Prop :=
  (∃ v, Value v ∧ e = .throw v) ∨ (∃ μ' e', Step μ e μ' e') ∨ FreezeRedex e

/-- What Progress promises of a well-typed closed term. -/
def Progresses (μ : Heap) (e : Expr) : Prop := Value e ∨ Active μ e

/-- An active hole makes its frame step: by stepping inside it, or by propagating its
exception. -/
theorem Active.lift {μ e} {F : Frame} (hF : F.Ok) : Active μ e → Progresses μ (F.plug e)
  | .inl ⟨_, hv, he⟩ => by subst he; exact .inr (.inr (.inl ⟨_, _, .raise hF hv⟩))
  | .inr (.inl ⟨_, _, hs⟩) => .inr (.inr (.inl ⟨_, _, .frame hF hs⟩))
  | .inr (.inr ⟨E, l, hE, he⟩) => by
    subst he; exact .inr (.inr (.inr ⟨.frame F E, l, .frame hF hE, rfl⟩))

/-- What Progress promises of a well-typed argument list: all values, or a first non-value
that is active. -/
def ProgressesList (μ : Heap) (es : Exprs) : Prop :=
  Values es ∨ ∃ vs e rest, es = vs.append (.cons e rest) ∧ Values vs ∧ Active μ e

mutual

theorem HasType.progress {W S Γ e t μ} (hΓ : ∀ x, Γ x = none) (hμ : HeapOk CT S μ) :
    HasType CT W S Γ e t → Progresses μ e
  | .var (x := x) h => by rw [hΓ x] at h; cases h
  | .int => .inl .int
  | .bool => .inl .bool
  | .long => .inl .lit
  | .double => .inl .lit
  | .str => .inl .lit
  | .exn => .inl .exn
  | .loc _ _ => .inl .loc
  | .lamMut _ _ _ _ => .inl .lam
  | .lamConst _ _ _ _ => .inl .lam
  | .bin (op := op) (b := b) ha hb ho =>
    match ha.progress hΓ hμ with
    | .inr ha' => Active.lift (F := .binL op b) .binL ha'
    | .inl va =>
      match hb.progress hΓ hμ with
      | .inr hb' => Active.lift (F := .binR op _) (.binR va) hb'
      | .inl vb => by
        obtain ⟨_, _, _, hka, hkb, hk, rfl⟩ := BinOp.sig_some ho
        obtain ⟨_, hx, hkx⟩ := canon_scalar va ha hka
        obtain ⟨_, hy, hky⟩ := canon_scalar vb hb hkb
        obtain ⟨_, hr, _⟩ := BinOp.apply_spec hx hy hkx hky hk
        exact .inr (.inr (.inl ⟨_, _, .bin hr⟩))
  | .ite (t := t') (e := e') hc _ _ =>
    match hc.progress hΓ hμ with
    | .inr hc' => Active.lift (F := .ite t' e') .ite hc'
    | .inl vc => by
      obtain ⟨b, rfl⟩ := canon_bool vc hc
      cases b
      · exact .inr (.inr (.inl ⟨_, _, .iteFalse⟩))
      · exact .inr (.inr (.inl ⟨_, _, .iteTrue⟩))
  | .app (e := a) hf ha =>
    match hf.progress hΓ hμ with
    | .inr hf' => Active.lift (F := .appL a) .appL hf'
    | .inl vf =>
      match ha.progress hΓ hμ with
      | .inr ha' => Active.lift (F := .appR _) (.appR vf) ha'
      | .inl va => by
        obtain ⟨_, _, rfl⟩ := canon_fn vf hf
        exact .inr (.inr (.inl ⟨_, _, .app va⟩))
  | .letE (x := x) (b := b) hv _ =>
    match hv.progress hΓ hμ with
    | .inr hv' => Active.lift (F := .letE x b) .letE hv'
    | .inl vv => .inr (.inr (.inl ⟨_, _, .letE vv⟩))
  | .ref _ he =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .ref) .ref he'
    | .inl ve => .inr (.inr (.inl ⟨_, _, .ref ve⟩))
  | .deref he =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .deref) .deref he'
    | .inl ve => by
      obtain ⟨l, rfl⟩ := canon_loc ve he (.inl ⟨_, .inl rfl⟩)
      obtain ⟨o, ho, hok⟩ := hμ.lookup (loc_cell he)
      cases o with
      | cell v => exact .inr (.inr (.inl ⟨_, _, .deref ho⟩))
      | obj => simp [ObjOk] at hok
  | .rderef he =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .deref) .deref he'
    | .inl ve => by
      obtain ⟨l, rfl⟩ := canon_loc ve he (.inl ⟨_, .inr rfl⟩)
      obtain ⟨_, hl, _⟩ := loc_rcell he
      obtain ⟨o, ho, hok⟩ := hμ.lookup hl
      cases o with
      | cell v => exact .inr (.inr (.inl ⟨_, _, .deref ho⟩))
      | obj => simp [ObjOk] at hok
  | .assign (v := w) hr hw =>
    match hr.progress hΓ hμ with
    | .inr hr' => Active.lift (F := .assignL w) .assignL hr'
    | .inl vr =>
      match hw.progress hΓ hμ with
      | .inr hw' => Active.lift (F := .assignR _) (.assignR vr) hw'
      | .inl vw => by
        obtain ⟨l, rfl⟩ := canon_loc vr hr (.inl ⟨_, .inl rfl⟩)
        obtain ⟨o, ho, hok⟩ := hμ.lookup (loc_cell hr)
        cases o with
        | cell _ => exact .inr (.inr (.inl ⟨_, _, .assign vw ho⟩))
        | obj => simp [ObjOk] at hok
  | .new (q := q) (c := c) _ _ hts =>
    match hts.progress hΓ hμ with
    | .inl vs => .inr (.inr (.inl ⟨_, _, .new vs⟩))
    | .inr ⟨vs, _, rest, heq, hvs, ha⟩ => by
      rw [heq]; exact Active.lift (F := .new q c vs rest) (.new hvs) ha
  | .get (i := i) he hc hf =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .get i) .get he'
    | .inl ve => by
      obtain ⟨l, rfl⟩ := canon_loc ve he (.inr ⟨_, _, rfl⟩)
      obtain ⟨s, hs, hl⟩ := loc_cls he
      obtain ⟨q', rfl⟩ := hl.cls_inv
      obtain ⟨vs, ho, _, hfs⟩ := hμ.obj hs hc
      obtain ⟨v, hv, _, _⟩ := hfs.get (adapt_get _ hf)
      exact .inr (.inr (.inl ⟨_, _, .get ho hv⟩))
  | .set (i := i) (v := w) he _ hc hf _ hw =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .setL i w) .setL he'
    | .inl ve =>
      match hw.progress hΓ hμ with
      | .inr hw' => Active.lift (F := .setR _ i) (.setR ve) hw'
      | .inl vw => by
        obtain ⟨l, rfl⟩ := canon_loc ve he (.inr ⟨_, _, rfl⟩)
        obtain ⟨s, hs, hl⟩ := loc_cls he
        obtain ⟨q', rfl⟩ := hl.cls_inv
        obtain ⟨vs, ho, _, hfs⟩ := hμ.obj hs hc
        obtain ⟨v, hv, _, _⟩ := hfs.get (adapt_get _ hf)
        exact .inr (.inr (.inl ⟨_, _, .set vw ho (List.getElem?_eq_some_iff.mp hv).1⟩))
  | .throw he =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .throw) .throw he'
    | .inl ve => .inr (.inl ⟨_, ve, rfl⟩)
  | .tryE hb _ =>
    match hb.progress hΓ hμ with
    | .inl vb => .inr (.inr (.inl ⟨_, _, .tryVal vb⟩))
    | .inr (.inl ⟨_, hv, heq⟩) => by subst heq; exact .inr (.inr (.inl ⟨_, _, .tryThrow hv⟩))
    | .inr (.inr (.inl ⟨_, _, hs⟩)) => .inr (.inr (.inl ⟨_, _, .tryStep hs⟩))
    | .inr (.inr (.inr ⟨E, l, hE, heq⟩)) => by
      subst heq; exact .inr (.inr (.inr ⟨.tryE E _ _, l, .tryE hE, rfl⟩))
  | .view he _ =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .view) .view he'
    | .inl ve => .inr (.inr (.inl ⟨_, _, .view ve⟩))
  | .freeze _ => .inr (.inr (.inl ⟨_, _, .freeze⟩))
  | .freezing he _ =>
    match he.progress (fun x => Ctx.only_none _ (hΓ x)) hμ with
    | .inl ve => .inr (.inr (.inl ⟨_, _, .freezingVal ve⟩))
    | .inr (.inl ⟨_, hv, heq⟩) => by subst heq; exact .inr (.inr (.inl ⟨_, _, .freezingThrow hv⟩))
    | .inr (.inr (.inl ⟨_, _, hs⟩)) => .inr (.inr (.inl ⟨_, _, .freezingStep hs⟩))
    | .inr (.inr (.inr ⟨E, l, hE, heq⟩)) => by
      subst heq; exact .inr (.inr (.inr ⟨.freezing _ E, l, .freezing hE, rfl⟩))
  | .freezeObj he _ =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .freezeObj) .freezeObj he'
    | .inl ve => by
      obtain ⟨l, rfl⟩ := canon_loc ve he (.inr ⟨_, _, rfl⟩)
      exact .inr (.inr (.inr ⟨.hole, l, .hole, rfl⟩))

theorem HasTypes.progress {W S Γ es ts μ} (hΓ : ∀ x, Γ x = none) (hμ : HeapOk CT S μ) :
    HasTypes CT W S Γ es ts → ProgressesList μ es
  | .nil => .inl .nil
  | .cons (e := e) (es := rest) he hrest =>
    match he.progress hΓ hμ with
    | .inr he' => .inr ⟨.nil, e, rest, rfl, .nil, he'⟩
    | .inl ve =>
      match hrest.progress hΓ hμ with
      | .inl vs => .inl (.cons ve vs)
      | .inr ⟨vs, a, rest', heq, hvs, ha⟩ =>
        .inr ⟨.cons e vs, a, rest', by rw [heq]; rfl, .cons ve hvs, ha⟩

end

/-- **Progress**: a well-typed closed term over a well-typed heap is a value, an uncaught
`throw v`, takes a step, or is a `freeze(x)` in evaluation position. -/
theorem progress {W S e t μ} (hμ : HeapOk CT S μ) (h : HasType CT W S .empty e t) :
    Value e ∨ (∃ v, Value v ∧ e = .throw v) ∨ (∃ μ' e', Step μ e μ' e') ∨ FreezeRedex e :=
  h.progress (fun _ => rfl) hμ

/-! ### Preservation -/

/-- A scalar is not `null`. -/
theorem HasType.not_null {W S Γ a t k} (h : HasType CT W S Γ a t) (hk : t.sk? = some k) :
    a.isNull = false := by
  cases h <;> first | rfl | cases hk

/-- A well-typed operator's result has its type. -/
theorem BinOp.apply_typed {W S Γ op a b r ta tb t} (ha : HasType CT W S Γ a ta)
    (hb : HasType CT W S Γ b tb) (ho : BinOp.sig op ta tb = some t)
    (h : BinOp.apply op a b = some r) : HasType CT W S Γ r t := by
  obtain ⟨_, _, _, hka, hkb, hk, rfl⟩ := BinOp.sig_some ho
  obtain ⟨_, _, hx, hy⟩ := BinOp.apply_scalars h (ha.not_null hka) (hb.not_null hkb)
  obtain ⟨_, hkx, hka'⟩ := ha.scalar_kind hx
  obtain ⟨_, hky, hkb'⟩ := hb.scalar_kind hy
  rw [hka] at hka'; cases hka'
  rw [hkb] at hkb'; cases hkb'
  obtain ⟨_, hr, hres⟩ := BinOp.apply_spec hx hy hkx hky hk
  rw [h] at hr; cases hr
  rcases hres with rfl | ⟨_, hkv, hv⟩
  · exact .throw .exn
  · exact ofScalar?_typed hv hkv

/-- A step that leaves the store typing as it is. -/
theorem stay {W S μ e t} (hμ : HeapOk CT S μ) (h : HasType CT W S .empty e t) :
    ∃ T, HeapOk CT (S ++ T) μ ∧ HasType CT W (S ++ T) .empty e t :=
  ⟨[], by rw [List.append_nil]; exact hμ, by rw [List.append_nil]; exact h⟩

theorem fresh_get {S μ : List _} {s : STy} (hμ : HeapOk CT S μ) :
    (S ++ [s])[μ.length]? = some s := by
  rw [hμ.1]; simp

/-- Allocating an instance: a `mut unique` one is stored `const shared`, and typed `mut unique`
as a location of the current region. -/
theorem preservation_new {W S μ q c vs fs} (hμ : HeapOk CT S μ)
    (hW : ∀ n, W = some n → n ≤ S.length) (hvs : Values vs) (hc : CT c = some fs)
    (hq : q.Admits W fs) (hts : HasTypes CT W S .empty vs (fs.map (q.adapt ·.ty))) :
    ∃ T, HeapOk CT (S ++ T) (μ ++ [.obj q.stored c vs.toList]) ∧
      HasType CT W (S ++ T) .empty (.loc μ.length) (.cls q c) := by
  have hfz : ∀ t ∈ fs.map (fun f : Field => f.ty.frozen), t.isMu = false := fun t ht => by
    obtain ⟨f, _, rfl⟩ := List.mem_map.mp ht; exact Ty.frozen_not_mu _
  cases q with
  | constShared =>
    exact ⟨_, hμ.alloc (s := .obj .constShared _)
      ⟨rfl, rfl, _, hc, hq, (FieldsOk.ofArgs hvs hts hfz).weaken _⟩,
      .loc (fresh_get hμ) (.own (.inl rfl))⟩
  | mutShared =>
    refine ⟨_, hμ.alloc (s := .obj .mutShared _) ⟨rfl, rfl, _, hc, hq,
      (FieldsOk.ofArgs hvs hts (fun t ht => ?_)).weaken _⟩, .loc (fresh_get hμ) (.own (.inr rfl))⟩
    obtain ⟨f, hf, rfl⟩ := List.mem_map.mp ht; exact hq f hf
  | constBorrowed => exact hq.elim
  | mutUnique =>
    obtain ⟨hsome, hadm⟩ := hq
    obtain ⟨n, rfl⟩ := Option.isSome_iff_exists.mp hsome
    exact ⟨_, hμ.alloc (s := .obj .constShared _)
      ⟨rfl, rfl, _, hc, hadm, (FieldsOk.ofArgs hvs hts hfz).weaken _⟩,
      .loc (fresh_get hμ) (.unique rfl (by rw [hμ.1]; exact hW n rfl))⟩

/-- **Preservation**: a step from a well-typed term over a well-typed heap reaches a term of the
same type over a heap typed by an extension of the store typing. Inside a `freeze` region `W`,
the region starts at an allocated location or at the next free one. -/
theorem preservation {W S μ e μ' e' t} (hs : Step μ e μ' e') (hμ : HeapOk CT S μ)
    (hW : ∀ n, W = some n → n ≤ S.length) (h : HasType CT W S .empty e t) :
    ∃ T, HeapOk CT (S ++ T) μ' ∧ HasType CT W (S ++ T) .empty e' t := by
  induction hs generalizing S t W with
  | frame _ _ ih =>
    obtain ⟨u, he, k⟩ := Frame.inv h
    obtain ⟨T, hμ', he'⟩ := ih hμ hW he
    exact ⟨T, hμ', k T _ he'⟩
  | raise _ _ =>
    obtain ⟨u, he, _⟩ := Frame.inv h
    cases he with | throw hv => exact stay hμ (.throw hv)
  | bin hr => cases h with | bin ha hb ho => exact stay hμ (BinOp.apply_typed ha hb ho hr)
  | iteTrue => cases h with | ite _ ht _ => exact stay hμ ht
  | iteFalse => cases h with | ite _ _ he => exact stay hμ he
  | app hv =>
    cases h with
    | app hf ha =>
      cases hf with
      | lamMut _ _ _ hb =>
        exact stay hμ ((hb.ofNone.weakenCtx ((Ctx.only_sub _ _).ext _ _)).substTop hv ha)
      | lamConst _ _ _ hb =>
        exact stay hμ ((hb.ofNone.weakenCtx ((Ctx.only_sub _ _).ext _ _)).substTop hv ha)
  | letE hv => cases h with | letE he hb => exact stay hμ (hb.substTop hv he)
  | ref hv =>
    cases h with
    | ref hm he =>
      exact ⟨_, hμ.alloc (s := .cell _) ⟨hv, (he.regionFree hv hm).weakenStore _⟩,
        .loc (fresh_get hμ) .cell⟩
  | deref hl =>
    cases h with
    | deref he =>
      obtain ⟨o, ho, hok⟩ := hμ.lookup (loc_cell he)
      rw [hl] at ho; cases ho
      exact stay hμ hok.2.ofNone
    | rderef he =>
      obtain ⟨t0, hc, hle⟩ := loc_rcell he
      obtain ⟨o, ho, hok⟩ := hμ.lookup hc
      rw [hl] at ho; cases ho
      exact stay hμ (hok.2.ofNone.le hok.1 hle)
  | assign hv hl =>
    cases h with
    | assign hr hw =>
      have hc := loc_cell hr
      obtain ⟨o, ho, hok⟩ := hμ.lookup hc
      rw [hl] at ho; cases ho
      have hm := hok.2.none_not_mu hok.1
      have hμ' := hμ.update (o := .cell _) hc ⟨hv, hw.regionFree hv hm⟩
      exact stay hμ' hw
  | new hvs => cases h with | new hc hq hts => exact preservation_new hμ hW hvs hc hq hts
  | get hl hv =>
    cases h with
    | get he hc hf =>
      obtain ⟨s, hs, hlt⟩ := loc_cls he
      cases hlt with
      | own _ =>
        obtain ⟨vs, ho, _, hfs⟩ := hμ.obj hs hc
        rw [hl] at ho; cases ho
        obtain ⟨v', hv', hval, ht⟩ := hfs.get (adapt_get _ hf)
        rw [hv] at hv'; cases hv'
        exact stay hμ ht.ofNone
      | borrow =>
        obtain ⟨vs, ho, hadm, hfs⟩ := hμ.obj hs hc
        rw [hl] at ho; cases ho
        obtain ⟨v', hv', hval, ht⟩ := hfs.get (adapt_get _ hf)
        rw [hv] at hv'; cases hv'
        exact stay hμ (ht.ofNone.le hval (Ty.adapt_le_view hadm.none_cap _))
      | unique _ _ =>
        obtain ⟨vs, ho, _, hfs⟩ := hμ.obj hs hc
        rw [hl] at ho; cases ho
        obtain ⟨v', hv', hval, ht⟩ := hfs.get (adapt_get _ hf)
        rw [hv] at hv'; cases hv'
        exact stay hμ ht.ofNone
  | set hv hl _ =>
    cases h with
    | set he hq hc hf _ hw =>
      obtain ⟨s, hs, hlt⟩ := loc_cls he
      rcases hq with rfl | rfl
      · cases hlt with
        | own _ =>
          obtain ⟨vs, ho, hadm, hfs⟩ := hμ.obj hs hc
          rw [hl] at ho; cases ho
          have hμ' := hμ.update (o := .obj _ _ _) hs ⟨rfl, rfl, _, hc, hadm,
            hfs.set (adapt_get _ hf) hv (hw.regionFree hv (hadm _ (List.mem_of_getElem? hf)))⟩
          exact stay hμ' hw
      · cases hlt with
        | own hq' => rcases hq' with h | h <;> cases h
        | unique _ _ =>
          obtain ⟨vs, ho, hadm, hfs⟩ := hμ.obj hs hc
          rw [hl] at ho; cases ho
          have hμ' := hμ.update (o := .obj _ _ _) hs ⟨rfl, rfl, _, hc, hadm,
            hfs.set (adapt_get _ hf) hv (hw.regionFree hv (Ty.frozen_not_mu _))⟩
          exact stay hμ' hw
  | tryVal _ => cases h with | tryE hb _ => exact stay hμ hb
  | tryThrow hv =>
    cases h with
    | tryE hb hh => cases hb with | throw he => exact stay hμ (hh.substTop hv he)
  | tryStep _ ih =>
    cases h with
    | tryE hb hh =>
      obtain ⟨T, hμ', hb'⟩ := ih hμ hW hb
      exact ⟨T, hμ', .tryE hb' (hh.weakenStore T)⟩
  | view hv => cases h with | view he hle => exact stay hμ (he.le hv hle)
  | freeze =>
    cases h with
    | freeze he => exact stay hμ (.freezing (he _) (by rw [hμ.1]; exact Nat.le_refl _))
  | freezingStep _ ih =>
    cases h with
    | freezing he hn =>
      obtain ⟨T, hμ', he'⟩ :=
        ih hμ (fun _ h => by cases h; exact hn) (he.weakenCtx (Ctx.only_sub _ _))
      exact ⟨T, hμ', .freezing (he'.weakenCtx (Ctx.Sub.empty _)) (Nat.le_trans hn (by simp))⟩
  | freezingVal hv =>
    cases h with
    | freezing he _ =>
      exact stay hμ (((he.le hv .share).regionFree hv rfl).weakenCtx (Ctx.only_sub _ _))
  | freezingThrow hv =>
    cases h with
    | freezing he _ =>
      cases he with
      | throw he => exact stay hμ (.throw ((he.regionFree hv rfl).weakenCtx (Ctx.only_sub _ _)))

/-! ### Type safety -/

/-- The reflexive-transitive closure of `Step`. -/
inductive Steps : Heap → Expr → Heap → Expr → Prop where
  | refl : Steps μ e μ e
  | step : Step μ e μ₁ e₁ → Steps μ₁ e₁ μ' e' → Steps μ e μ' e'

theorem preservation_steps {W S μ e μ' e' t} (hs : Steps μ e μ' e') (hμ : HeapOk CT S μ)
    (hW : ∀ n, W = some n → n ≤ S.length) (h : HasType CT W S .empty e t) :
    ∃ T, HeapOk CT (S ++ T) μ' ∧ HasType CT W (S ++ T) .empty e' t := by
  induction hs generalizing S with
  | refl => exact stay hμ h
  | step hs _ ih =>
    obtain ⟨T, hμ₁, h₁⟩ := preservation hs hμ hW h
    obtain ⟨T', hμ', h'⟩ :=
      ih hμ₁ (fun n hn => Nat.le_trans (hW n hn) (by simp)) h₁
    exact ⟨T ++ T', by rw [← List.append_assoc]; exact hμ', by rw [← List.append_assoc]; exact h'⟩

end BabbleFormal.Featherweight
