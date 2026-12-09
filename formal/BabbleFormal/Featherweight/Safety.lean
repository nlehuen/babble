/-
  BabbleFormal.Featherweight.Safety
  Type safety of Featherweight Babble (`BIP046-P3`): Progress (a well-typed closed term is a
  value, an uncaught `throw v`, or steps), Preservation (a step keeps the term's type, under a
  store typing extended for the new heap), and their combination: a well-typed program never
  gets stuck.
-/
import BabbleFormal.Featherweight.Typing

namespace BabbleFormal.Featherweight

variable {CT : ClassTable}

/-! ### Canonical forms -/

theorem HasType.loc_inv {S Γ l t} (h : HasType CT S Γ (.loc l) t) :
    ∃ s, S[l]? = some s ∧ t = s.ty := by
  cases h; exact ⟨_, ‹_›, rfl⟩

theorem canon_int {S Γ v} (hv : Value v) (h : HasType CT S Γ v .int) : ∃ n, v = .int n := by
  cases hv with
  | int => exact ⟨_, rfl⟩
  | loc => obtain ⟨s, _, hs⟩ := h.loc_inv; cases s <;> cases hs
  | _ => cases h

theorem canon_bool {S Γ v} (hv : Value v) (h : HasType CT S Γ v .bool) : ∃ b, v = .bool b := by
  cases hv with
  | bool => exact ⟨_, rfl⟩
  | loc => obtain ⟨s, _, hs⟩ := h.loc_inv; cases s <;> cases hs
  | _ => cases h

theorem canon_fn {S Γ v a r} (hv : Value v) (h : HasType CT S Γ v (.fn a r)) :
    ∃ x b, v = .lam x a b := by
  cases hv with
  | lam => cases h; exact ⟨_, _, rfl⟩
  | loc => obtain ⟨s, _, hs⟩ := h.loc_inv; cases s <;> cases hs
  | _ => cases h

theorem canon_ref {S Γ v t} (hv : Value v) (h : HasType CT S Γ v (.ref t)) :
    ∃ l, v = .loc l ∧ S[l]? = some (.cell t) := by
  cases hv with
  | loc =>
    obtain ⟨s, hl, hs⟩ := h.loc_inv
    cases s with
    | cell t' => cases hs; exact ⟨_, rfl, hl⟩
    | obj => cases hs
  | _ => cases h

theorem canon_cls {S Γ v q c} (hv : Value v) (h : HasType CT S Γ v (.cls q c)) :
    ∃ l, v = .loc l ∧ S[l]? = some (.obj q c) := by
  cases hv with
  | loc =>
    obtain ⟨s, hl, hs⟩ := h.loc_inv
    cases s with
    | cell => cases hs
    | obj => cases hs; exact ⟨_, rfl, hl⟩
  | _ => cases h

/-! ### Argument lists and fields -/

theorem HasTypes.append_inv {S Γ} :
    ∀ {vs : Exprs} {e es ts}, HasTypes CT S Γ (vs.append (.cons e es)) ts →
      ∃ ts1 u ts2, ts = ts1 ++ u :: ts2 ∧ HasTypes CT S Γ vs ts1 ∧ HasType CT S Γ e u ∧
        HasTypes CT S Γ es ts2
  | .nil, _, _, _, .cons he hes => ⟨[], _, _, rfl, .nil, he, hes⟩
  | .cons _ vs, _, _, _, .cons hv hrest => by
    obtain ⟨ts1, u, ts2, rfl, h1, he, h2⟩ := HasTypes.append_inv (vs := vs) hrest
    exact ⟨_ :: ts1, u, ts2, rfl, .cons hv h1, he, h2⟩

theorem HasTypes.append {S Γ} :
    ∀ {vs : Exprs} {e es ts1 u ts2}, HasTypes CT S Γ vs ts1 → HasType CT S Γ e u →
      HasTypes CT S Γ es ts2 → HasTypes CT S Γ (vs.append (.cons e es)) (ts1 ++ u :: ts2)
  | .nil, _, _, _, _, _, .nil, he, hes => .cons he hes
  | .cons _ _, _, _, _, _, _, .cons hv hvs, he, hes => .cons hv (HasTypes.append hvs he hes)

theorem FieldsOk.weaken {S vs fs} (T : StoreTy) :
    FieldsOk CT S vs fs → FieldsOk CT (S ++ T) vs fs
  | .nil => .nil
  | .cons hv ht h => .cons hv (ht.weakenStore T) (h.weaken T)

theorem FieldsOk.get {S} : ∀ {vs ts} {i : Nat} {t : Ty}, FieldsOk CT S vs ts →
    ts[i]? = some t → ∃ v, vs[i]? = some v ∧ Value v ∧ HasType CT S .empty v t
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
    ts[i]? = some t → Value v → HasType CT S .empty v t → FieldsOk CT S (vs.set i v) ts
  | [], [], _, _, _, .nil, hf, _, _ => by simp at hf
  | _ :: _, _ :: _, 0, _, _, .cons _ _ h, hf, hv, ht => by
    simp only [List.getElem?_cons_zero, Option.some.injEq] at hf; subst hf
    exact .cons hv ht h
  | _ :: _, _ :: _, _ + 1, _, _, .cons hv' ht' h, hf, hv, ht => by
    simp only [List.getElem?_cons_succ] at hf
    exact .cons hv' ht' (h.set hf hv ht)

theorem FieldsOk.ofArgs {S} : ∀ {args ts}, Values args →
    HasTypes CT S .empty args ts → FieldsOk CT S args.toList ts
  | .nil, _, _, .nil => .nil
  | .cons _ _, _, .cons hv hvs, .cons ht hts => .cons hv ht (FieldsOk.ofArgs hvs hts)

/-- The `i`-th adapted field type. -/
theorem adapt_get {fs : List Field} {i : Nat} {f : Field} (q : Cap) (hf : fs[i]? = some f) :
    (fs.map (q.adapt ·.ty))[i]? = some (q.adapt f.ty) := by
  simp [hf]

/-! ### Heap typing -/

theorem ObjOk.weaken {S o s} (T : StoreTy) (h : ObjOk CT S o s) : ObjOk CT (S ++ T) o s := by
  cases o <;> cases s <;> simp only [ObjOk] at h ⊢
  · exact ⟨h.1, h.2.weakenStore T⟩
  · obtain ⟨hc, fs, hfs, hq, hok⟩ := h; exact ⟨hc, fs, hfs, hq, hok.weaken T⟩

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

/-! ### Frames -/

/-- A term in a frame is typed through its hole: the hole has some type `u`, and any term of
type `u` (under an extended store typing) fills it back to the original type. -/
theorem Frame.inv {S Γ e t} {F : Frame} (h : HasType CT S Γ (F.plug e) t) :
    ∃ u, HasType CT S Γ e u ∧ ∀ (T : StoreTy) e', HasType CT (S ++ T) Γ e' u →
      HasType CT (S ++ T) Γ (F.plug e') t := by
  cases F with
  | binL op b => cases h with | bin ha hb => exact ⟨_, ha, fun T _ h' => .bin h' (hb.weakenStore T)⟩
  | binR op a => cases h with | bin ha hb => exact ⟨_, hb, fun T _ h' => .bin (ha.weakenStore T) h'⟩
  | ite t' e'' => cases h with
    | ite hc ht he => exact ⟨_, hc, fun T _ h' => .ite h' (ht.weakenStore T) (he.weakenStore T)⟩
  | appL a => cases h with | app hf ha => exact ⟨_, hf, fun T _ h' => .app h' (ha.weakenStore T)⟩
  | appR f => cases h with | app hf ha => exact ⟨_, ha, fun T _ h' => .app (hf.weakenStore T) h'⟩
  | letE x b => cases h with
    | letE hv hb => exact ⟨_, hv, fun T _ h' => .letE h' (hb.weakenStore T)⟩
  | ref => cases h with | ref he => exact ⟨_, he, fun _ _ h' => .ref h'⟩
  | deref => cases h with | deref he => exact ⟨_, he, fun _ _ h' => .deref h'⟩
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
    | set he hc hf hm hv => exact ⟨_, he, fun T _ h' => .set h' hc hf hm (hv.weakenStore T)⟩
  | setR r i => cases h with
    | set he hc hf hm hv => exact ⟨_, hv, fun T _ h' => .set (he.weakenStore T) hc hf hm h'⟩
  | throw => cases h with | throw he => exact ⟨_, he, fun _ _ h' => .throw h'⟩

/-! ### Progress -/

/-- A term that is not a value: an uncaught exception, or a term that steps. -/
def Active (μ : Heap) (e : Expr) : Prop :=
  (∃ v, Value v ∧ e = .throw v) ∨ ∃ μ' e', Step μ e μ' e'

/-- What Progress promises of a well-typed closed term. -/
def Progresses (μ : Heap) (e : Expr) : Prop := Value e ∨ Active μ e

/-- An active hole makes its frame step: by stepping inside it, or by propagating its
exception. -/
theorem Active.lift {μ e} {F : Frame} (hF : F.Ok) : Active μ e → Progresses μ (F.plug e)
  | .inl ⟨_, hv, he⟩ => by subst he; exact .inr (.inr ⟨_, _, .raise hF hv⟩)
  | .inr ⟨_, _, hs⟩ => .inr (.inr ⟨_, _, .frame hF hs⟩)

/-- What Progress promises of a well-typed argument list: all values, or a first non-value
that is active. -/
def ProgressesList (μ : Heap) (es : Exprs) : Prop :=
  Values es ∨ ∃ vs e rest, es = vs.append (.cons e rest) ∧ Values vs ∧ Active μ e

mutual

theorem HasType.progress {S Γ e t μ} (hΓ : Γ = Ctx.empty) (hμ : HeapOk CT S μ) :
    HasType CT S Γ e t → Progresses μ e
  | .var h => by subst hΓ; simp [Ctx.empty] at h
  | .int => .inl .int
  | .bool => .inl .bool
  | .exn => .inl .exn
  | .loc _ => .inl .loc
  | .lam _ => .inl .lam
  | .bin (op := op) (b := b) ha hb =>
    match ha.progress hΓ hμ with
    | .inr ha' => Active.lift (F := .binL op b) .binL ha'
    | .inl va =>
      match hb.progress hΓ hμ with
      | .inr hb' => Active.lift (F := .binR op _) (.binR va) hb'
      | .inl vb => by
        obtain ⟨_, rfl⟩ := canon_int va ha
        obtain ⟨_, rfl⟩ := canon_int vb hb
        exact .inr (.inr ⟨_, _, .bin⟩)
  | .ite (t := t') (e := e') hc _ _ =>
    match hc.progress hΓ hμ with
    | .inr hc' => Active.lift (F := .ite t' e') .ite hc'
    | .inl vc => by
      obtain ⟨b, rfl⟩ := canon_bool vc hc
      cases b
      · exact .inr (.inr ⟨_, _, .iteFalse⟩)
      · exact .inr (.inr ⟨_, _, .iteTrue⟩)
  | .app (e := a) hf ha =>
    match hf.progress hΓ hμ with
    | .inr hf' => Active.lift (F := .appL a) .appL hf'
    | .inl vf =>
      match ha.progress hΓ hμ with
      | .inr ha' => Active.lift (F := .appR _) (.appR vf) ha'
      | .inl va => by
        obtain ⟨_, _, rfl⟩ := canon_fn vf hf
        exact .inr (.inr ⟨_, _, .app va⟩)
  | .letE (x := x) (b := b) hv _ =>
    match hv.progress hΓ hμ with
    | .inr hv' => Active.lift (F := .letE x b) .letE hv'
    | .inl vv => .inr (.inr ⟨_, _, .letE vv⟩)
  | .ref he =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .ref) .ref he'
    | .inl ve => .inr (.inr ⟨_, _, .ref ve⟩)
  | .deref he =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .deref) .deref he'
    | .inl ve => by
      obtain ⟨l, rfl, hl⟩ := canon_ref ve he
      obtain ⟨o, ho, hok⟩ := hμ.lookup hl
      cases o with
      | cell v => exact .inr (.inr ⟨_, _, .deref ho⟩)
      | obj => simp [ObjOk] at hok
  | .assign (v := w) hr hw =>
    match hr.progress hΓ hμ with
    | .inr hr' => Active.lift (F := .assignL w) .assignL hr'
    | .inl vr =>
      match hw.progress hΓ hμ with
      | .inr hw' => Active.lift (F := .assignR _) (.assignR vr) hw'
      | .inl vw => by
        obtain ⟨l, rfl, hl⟩ := canon_ref vr hr
        obtain ⟨o, ho, hok⟩ := hμ.lookup hl
        cases o with
        | cell _ => exact .inr (.inr ⟨_, _, .assign vw ho⟩)
        | obj => simp [ObjOk] at hok
  | .new (q := q) (c := c) _ _ hts =>
    match hts.progress hΓ hμ with
    | .inl vs => .inr (.inr ⟨_, _, .new vs⟩)
    | .inr ⟨vs, _, rest, heq, hvs, ha⟩ => by
      rw [heq]; exact Active.lift (F := .new q c vs rest) (.new hvs) ha
  | .get (i := i) he hc hf =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .get i) .get he'
    | .inl ve => by
      obtain ⟨l, rfl, hl⟩ := canon_cls ve he
      obtain ⟨o, ho, hok⟩ := hμ.lookup hl
      cases o with
      | cell => simp [ObjOk] at hok
      | obj c' vs =>
        obtain ⟨rfl, fs', hc', _, hfs⟩ := hok
        rw [hc] at hc'; cases hc'
        obtain ⟨v, hv, _, _⟩ := hfs.get (adapt_get _ hf)
        exact .inr (.inr ⟨_, _, .get ho hv⟩)
  | .set (i := i) (v := w) he hc hf _ hw =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .setL i w) .setL he'
    | .inl ve =>
      match hw.progress hΓ hμ with
      | .inr hw' => Active.lift (F := .setR _ i) (.setR ve) hw'
      | .inl vw => by
        obtain ⟨l, rfl, hl⟩ := canon_cls ve he
        obtain ⟨o, ho, hok⟩ := hμ.lookup hl
        cases o with
        | cell => simp [ObjOk] at hok
        | obj c' vs =>
          obtain ⟨rfl, fs', hc', _, hfs⟩ := hok
          rw [hc] at hc'; cases hc'
          obtain ⟨v, hv, _, _⟩ := hfs.get (adapt_get _ hf)
          exact .inr (.inr ⟨_, _, .set vw ho (List.getElem?_eq_some_iff.mp hv).1⟩)
  | .throw he =>
    match he.progress hΓ hμ with
    | .inr he' => Active.lift (F := .throw) .throw he'
    | .inl ve => .inr (.inl ⟨_, ve, rfl⟩)
  | .tryE hb _ =>
    match hb.progress hΓ hμ with
    | .inl vb => .inr (.inr ⟨_, _, .tryVal vb⟩)
    | .inr (.inl ⟨_, hv, heq⟩) => by subst heq; exact .inr (.inr ⟨_, _, .tryThrow hv⟩)
    | .inr (.inr ⟨_, _, hs⟩) => .inr (.inr ⟨_, _, .tryStep hs⟩)

theorem HasTypes.progress {S Γ es ts μ} (hΓ : Γ = Ctx.empty) (hμ : HeapOk CT S μ) :
    HasTypes CT S Γ es ts → ProgressesList μ es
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
`throw v`, or takes a step. -/
theorem progress {S e t μ} (hμ : HeapOk CT S μ) (h : HasType CT S .empty e t) :
    Value e ∨ (∃ v, Value v ∧ e = .throw v) ∨ ∃ μ' e', Step μ e μ' e' :=
  h.progress rfl hμ

/-! ### Preservation -/

theorem BinOp.eval_typed {S Γ} (op : BinOp) (a b : Int) :
    HasType CT S Γ (op.eval a b) op.result := by
  cases op <;> simp only [BinOp.eval, BinOp.result]
  · exact .int
  · exact .int
  · exact .int
  · split
    · exact .int
    · exact .throw .exn
  · exact .bool
  · exact .bool

/-- A step that leaves the store typing as it is. -/
theorem stay {S μ e t} (hμ : HeapOk CT S μ) (h : HasType CT S .empty e t) :
    ∃ T, HeapOk CT (S ++ T) μ ∧ HasType CT (S ++ T) .empty e t :=
  ⟨[], by rw [List.append_nil]; exact hμ, by rw [List.append_nil]; exact h⟩

theorem loc_cell {S Γ l t} (h : HasType CT S Γ (.loc l) (.ref t)) : S[l]? = some (.cell t) := by
  obtain ⟨s, hl, hs⟩ := h.loc_inv
  cases s with
  | cell t' => cases hs; exact hl
  | obj => cases hs

theorem loc_obj {S Γ l q c} (h : HasType CT S Γ (.loc l) (.cls q c)) :
    S[l]? = some (.obj q c) := by
  obtain ⟨s, hl, hs⟩ := h.loc_inv
  cases s with
  | cell => cases hs
  | obj => cases hs; exact hl

theorem loc_fresh {S μ s} (hμ : HeapOk CT S μ) :
    HasType CT (S ++ [s]) .empty (.loc μ.length) s.ty :=
  .loc (by rw [hμ.1]; simp)

/-- **Preservation**: a step from a well-typed term over a well-typed heap reaches a term of the
same type over a heap typed by an extension of the store typing. -/
theorem preservation {S μ e μ' e' t} (hs : Step μ e μ' e') (hμ : HeapOk CT S μ)
    (h : HasType CT S .empty e t) :
    ∃ T, HeapOk CT (S ++ T) μ' ∧ HasType CT (S ++ T) .empty e' t := by
  induction hs generalizing S t with
  | frame _ _ ih =>
    obtain ⟨u, he, k⟩ := Frame.inv h
    obtain ⟨T, hμ', he'⟩ := ih hμ he
    exact ⟨T, hμ', k T _ he'⟩
  | raise _ _ =>
    obtain ⟨u, he, _⟩ := Frame.inv h
    cases he with | throw hv => exact stay hμ (.throw hv)
  | bin => cases h with | bin => exact stay hμ (BinOp.eval_typed _ _ _)
  | iteTrue => cases h with | ite _ ht _ => exact stay hμ ht
  | iteFalse => cases h with | ite _ _ he => exact stay hμ he
  | app _ =>
    cases h with | app hf ha => cases hf with | lam hb => exact stay hμ (hb.substTop ha)
  | letE _ => cases h with | letE hv hb => exact stay hμ (hb.substTop hv)
  | ref hv =>
    cases h with
    | ref he => exact ⟨_, hμ.alloc (s := .cell _) ⟨hv, he.weakenStore _⟩, loc_fresh hμ⟩
  | deref hl =>
    cases h with
    | deref he =>
      obtain ⟨o, ho, hok⟩ := hμ.lookup (loc_cell he)
      rw [hl] at ho; cases ho
      exact stay hμ hok.2
  | assign hv hl =>
    cases h with
    | assign hr hw =>
      have hc := loc_cell hr
      have hμ' := hμ.update (o := .cell _) hc ⟨hv, hw⟩
      exact stay hμ' hw
  | new hvs =>
    cases h with
    | new hc hq hts =>
      exact ⟨_, hμ.alloc (s := .obj _ _) ⟨rfl, _, hc, hq, (FieldsOk.ofArgs hvs hts).weaken _⟩,
        loc_fresh hμ⟩
  | get hl hv =>
    cases h with
    | get he hc hf =>
      obtain ⟨o, ho, hok⟩ := hμ.lookup (loc_obj he)
      rw [hl] at ho; cases ho
      obtain ⟨rfl, fs', hc', _, hfs⟩ := hok
      rw [hc] at hc'; cases hc'
      obtain ⟨v', hv', _, ht⟩ := hfs.get (adapt_get _ hf)
      rw [hv] at hv'; cases hv'
      exact stay hμ ht
  | set hv hl _ =>
    cases h with
    | set he hc hf _ hw =>
      have hlo := loc_obj he
      obtain ⟨o, ho, hok⟩ := hμ.lookup hlo
      rw [hl] at ho; cases ho
      obtain ⟨rfl, fs', hc', hq, hfs⟩ := hok
      rw [hc] at hc'; cases hc'
      have hμ' := hμ.update (o := .obj _ _) hlo ⟨rfl, _, hc, hq, hfs.set (adapt_get _ hf) hv hw⟩
      exact stay hμ' hw
  | tryVal _ => cases h with | tryE hb _ => exact stay hμ hb
  | tryThrow _ =>
    cases h with
    | tryE hb hh => cases hb with | throw hv => exact stay hμ (hh.substTop hv)
  | tryStep _ ih =>
    cases h with
    | tryE hb hh =>
      obtain ⟨T, hμ', hb'⟩ := ih hμ hb
      exact ⟨T, hμ', .tryE hb' (hh.weakenStore T)⟩

/-! ### Type safety -/

/-- The reflexive-transitive closure of `Step`. -/
inductive Steps : Heap → Expr → Heap → Expr → Prop where
  | refl : Steps μ e μ e
  | step : Step μ e μ₁ e₁ → Steps μ₁ e₁ μ' e' → Steps μ e μ' e'

theorem preservation_steps {S μ e μ' e' t} (hs : Steps μ e μ' e') (hμ : HeapOk CT S μ)
    (h : HasType CT S .empty e t) :
    ∃ T, HeapOk CT (S ++ T) μ' ∧ HasType CT (S ++ T) .empty e' t := by
  induction hs generalizing S with
  | refl => exact stay hμ h
  | step hs _ ih =>
    obtain ⟨T, hμ₁, h₁⟩ := preservation hs hμ h
    obtain ⟨T', hμ', h'⟩ := ih hμ₁ h₁
    exact ⟨T ++ T', by rw [← List.append_assoc]; exact hμ', by rw [← List.append_assoc]; exact h'⟩

/-- **Type safety**: a well-typed program, run from the empty heap, never gets stuck. Whatever
it has evaluated to is a value, an uncaught exception, or can take another step. -/
theorem type_safety {e t μ e'} (h : HasType CT [] .empty e t) (hs : Steps [] e μ e') :
    Value e' ∨ (∃ v, Value v ∧ e' = .throw v) ∨ ∃ μ'' e'', Step μ e' μ'' e'' := by
  obtain ⟨T, hμ, h'⟩ := preservation_steps hs HeapOk.empty h
  exact progress hμ h'

end BabbleFormal.Featherweight
