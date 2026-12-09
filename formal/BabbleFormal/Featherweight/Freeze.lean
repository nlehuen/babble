/-
  BabbleFormal.Featherweight.Freeze
  Babble's `freeze(move(x))` on an existing `mut shared` graph (`BIP046-P3`, `BIP053` §4.5,
  `BIP044` Bridge 5). `Run` freezes the mutable part of the graph in place when it passes
  `AliasHeap.isDeeplyUnique`'s criterion (`DeeplyUnique`: nothing else in the program mentions it
  and only it points into it), and throws otherwise. This file proves that the criterion is
  sound: a freeze keeps the heap and the program well typed, under a store typing in which the
  frozen objects become `const shared` for ever, so type safety, deep immutability and the
  absence of heap pollution hold for `Run`.
-/
import BabbleFormal.Featherweight.Immutability

namespace BabbleFormal.Featherweight

variable {CT : ClassTable}

/-! ### Locations of frames -/

theorem Exprs.locs_append : ∀ (vs es : Exprs), (vs.append es).locs = vs.locs ++ es.locs
  | .nil, _ => by simp [Exprs.append, Exprs.locs]
  | .cons _ vs, es => by simp [Exprs.append, Exprs.locs, Exprs.locs_append vs es]

theorem Exprs.locs_toList : ∀ {es : Exprs} {v : Expr} {l : Loc}, v ∈ es.toList → l ∈ v.locs →
    l ∈ es.locs
  | .nil, _, _, hv, _ => by simp [Exprs.toList] at hv
  | .cons e es, v, l, hv, hl => by
    simp only [Exprs.toList, List.mem_cons] at hv
    simp only [Exprs.locs, List.mem_append]
    rcases hv with rfl | hv
    · exact .inl hl
    · exact .inr (Exprs.locs_toList hv hl)

/-- The locations of a frame's hole are locations of the frame. -/
theorem Frame.locs_hole (F : Frame) {e : Expr} {l : Loc} (h : l ∈ e.locs) :
    l ∈ (F.plug e).locs := by
  cases F <;> simp [Frame.plug, Expr.locs, Exprs.locs, Exprs.locs_append, h]

/-- The locations of a frame are those of its hole or of the frame itself. -/
theorem Frame.locs_plug (F : Frame) (e e' : Expr) {l : Loc} (h : l ∈ (F.plug e').locs) :
    l ∈ e'.locs ∨ l ∈ (F.plug e).locs := by
  cases F <;> simp only [Frame.plug, Expr.locs, Exprs.locs, Exprs.locs_append,
    List.mem_append] at h ⊢ <;> grind

theorem BinOp.eval_locs (op : BinOp) (a b : Int) : (op.eval a b).locs = [] := by
  cases op <;> simp only [BinOp.eval] <;> (try split) <;> rfl


/-! ### Evaluation contexts -/

/-- The locations of a context's hole are locations of the context. -/
theorem ECtx.locs_swap : ∀ (E : ECtx) (e e' : Expr) {l : Loc}, l ∈ (E.plug e).locs →
    l ∈ e.locs ∨ l ∈ (E.plug e').locs
  | .hole, _, _, _, h => .inl h
  | .frame F E, e, e', l, h => by
    rcases Frame.locs_plug F (E.plug e') (E.plug e) h with h | h
    · rcases ECtx.locs_swap E e e' h with h | h
      · exact .inl h
      · exact .inr (Frame.locs_hole F h)
    · exact .inr h
  | .tryE E x hd, e, e', l, h => by
    simp only [ECtx.plug, Expr.locs, List.mem_append] at h ⊢
    rcases h with h | h
    · rcases ECtx.locs_swap E e e' h with h | h
      · exact .inl h
      · exact .inr (.inl h)
    · exact .inr (.inr h)
  | .freezing n E, e, e', l, h => by
    simp only [ECtx.plug, Expr.locs] at h ⊢; exact ECtx.locs_swap E e e' h

theorem ECtx.locs_plug (E : ECtx) (e : Expr) {l : Loc} (h : l ∈ (E.plug e).locs) :
    l ∈ e.locs ∨ l ∈ E.locs := E.locs_swap e (.int 0) h

theorem ECtx.locs_sub (E : ECtx) (e : Expr) {l : Loc} (h : l ∈ E.locs) : l ∈ (E.plug e).locs :=
  (E.locs_swap (.int 0) e h).resolve_left (by simp [Expr.locs])

/-- The locations of the hole are locations of the plugged context. -/
theorem ECtx.locs_sub' : ∀ (E : ECtx) {e : Expr} {l : Loc}, l ∈ e.locs → l ∈ (E.plug e).locs
  | .hole, _, _, h => h
  | .frame F E, _, _, h => Frame.locs_hole F (E.locs_sub' h)
  | .tryE E _ _, _, _, h => by
    simp only [ECtx.plug, Expr.locs, List.mem_append]; exact .inl (E.locs_sub' h)
  | .freezing _ E, _, _, h => by simp only [ECtx.plug, Expr.locs]; exact E.locs_sub' h

theorem ECtx.freezes_swap : ∀ (E : ECtx) (e e' : Expr) {n : Loc}, n ∈ (E.plug e).freezes →
    n ∈ e.freezes ∨ n ∈ (E.plug e').freezes
  | .hole, _, _, _, h => .inl h
  | .frame F E, e, e', n, h => by
    rcases Frame.freezes_plug F (E.plug e') (E.plug e) h with h | h
    · rcases ECtx.freezes_swap E e e' h with h | h
      · exact .inl h
      · exact .inr (Frame.freezes_hole F h)
    · exact .inr h
  | .tryE E x hd, e, e', n, h => by
    simp only [ECtx.plug, Expr.freezes, List.mem_append] at h ⊢
    rcases h with h | h
    · rcases ECtx.freezes_swap E e e' h with h | h
      · exact .inl h
      · exact .inr (.inl h)
    · exact .inr (.inr h)
  | .freezing n0 E, e, e', n, h => by
    simp only [ECtx.plug, Expr.freezes, List.mem_cons] at h ⊢
    rcases h with h | h
    · exact .inr (.inl h)
    · rcases ECtx.freezes_swap E e e' h with h | h
      · exact .inl h
      · exact .inr (.inr h)

/-- A term in a frame is typed through its hole, and the frame keeps its type under any store
typing that agrees on the locations the frame mentions. -/
theorem Frame.inv' {W S Γ e t} {F : Frame} (h : HasType CT W S Γ (F.plug e) t) :
    ∃ u, HasType CT W S Γ e u ∧ ∀ (S' : StoreTy) e', S.length ≤ S'.length →
      (∀ l ∈ (F.plug (.int 0)).locs, S'[l]? = S[l]?) → HasType CT W S' Γ e' u →
      HasType CT W S' Γ (F.plug e') t := by
  cases F with
  | binL op b => cases h with
    | bin ha hb => exact ⟨_, ha, fun _ _ hl hg h' =>
        .bin h' (hb.retype hl (fun l h => hg l (by simp [Frame.plug, Expr.locs, h])))⟩
  | binR op a => cases h with
    | bin ha hb => exact ⟨_, hb, fun _ _ hl hg h' =>
        .bin (ha.retype hl (fun l h => hg l (by simp [Frame.plug, Expr.locs, h]))) h'⟩
  | ite t' e'' => cases h with
    | ite hc ht he => exact ⟨_, hc, fun _ _ hl hg h' =>
        .ite h' (ht.retype hl (fun l h => hg l (by simp [Frame.plug, Expr.locs, h])))
          (he.retype hl (fun l h => hg l (by simp [Frame.plug, Expr.locs, h])))⟩
  | appL a => cases h with
    | app hf ha => exact ⟨_, hf, fun _ _ hl hg h' =>
        .app h' (ha.retype hl (fun l h => hg l (by simp [Frame.plug, Expr.locs, h])))⟩
  | appR f => cases h with
    | app hf ha => exact ⟨_, ha, fun _ _ hl hg h' =>
        .app (hf.retype hl (fun l h => hg l (by simp [Frame.plug, Expr.locs, h]))) h'⟩
  | letE x b => cases h with
    | letE hv hb => exact ⟨_, hv, fun _ _ hl hg h' =>
        .letE h' (hb.retype hl (fun l h => hg l (by simp [Frame.plug, Expr.locs, h])))⟩
  | ref => cases h with | ref hm he => exact ⟨_, he, fun _ _ _ _ h' => .ref hm h'⟩
  | deref => cases h with
    | deref he => exact ⟨_, he, fun _ _ _ _ h' => .deref h'⟩
    | rderef he => exact ⟨_, he, fun _ _ _ _ h' => .rderef h'⟩
  | assignL v => cases h with
    | assign hr hv => exact ⟨_, hr, fun _ _ hl hg h' =>
        .assign h' (hv.retype hl (fun l h => hg l (by simp [Frame.plug, Expr.locs, h])))⟩
  | assignR r => cases h with
    | assign hr hv => exact ⟨_, hv, fun _ _ hl hg h' =>
        .assign (hr.retype hl (fun l h => hg l (by simp [Frame.plug, Expr.locs, h]))) h'⟩
  | new q c vs es => cases h with
    | new hc hq hts =>
      obtain ⟨ts1, u, ts2, heq, h1, he, h2⟩ := HasTypes.append_inv hts
      exact ⟨u, he, fun _ _ hl hg h' => .new hc hq (by
        rw [heq]
        exact HasTypes.append
          (h1.retype hl (fun l h => hg l (by
            simp [Frame.plug, Expr.locs, Exprs.locs_append, Exprs.locs, h])))
          h'
          (h2.retype hl (fun l h => hg l (by
            simp [Frame.plug, Expr.locs, Exprs.locs_append, Exprs.locs, h]))))⟩
  | get i => cases h with | get he hc hf => exact ⟨_, he, fun _ _ _ _ h' => .get h' hc hf⟩
  | setL i v => cases h with
    | set he hq hc hf hm hv => exact ⟨_, he, fun _ _ hl hg h' =>
        .set h' hq hc hf hm (hv.retype hl (fun l h => hg l (by simp [Frame.plug, Expr.locs, h])))⟩
  | setR r i => cases h with
    | set he hq hc hf hm hv => exact ⟨_, hv, fun _ _ hl hg h' =>
        .set (he.retype hl (fun l h => hg l (by simp [Frame.plug, Expr.locs, h]))) hq hc hf hm h'⟩
  | throw => cases h with | throw he => exact ⟨_, he, fun _ _ _ _ h' => .throw h'⟩
  | view => cases h with | view he hle => exact ⟨_, he, fun _ _ _ _ h' => .view h' hle⟩
  | freezeObj => cases h with
    | freezeObj he hc => exact ⟨_, he, fun _ _ _ _ h' => .freezeObj h' hc⟩

/-- A term in an evaluation context is typed through its hole (in some region and context), and
the context keeps its type under any store typing that agrees on the locations it mentions. -/
theorem ECtx.inv : ∀ {E : ECtx} {W S Γ e t}, HasType CT W S Γ (E.plug e) t →
    ∃ W' Γ' u, HasType CT W' S Γ' e u ∧ ∀ (S' : StoreTy) e', S.length ≤ S'.length →
      (∀ l ∈ E.locs, S'[l]? = S[l]?) → HasType CT W' S' Γ' e' u →
      HasType CT W S' Γ (E.plug e') t
  | .hole, _, _, _, _, _, h => ⟨_, _, _, h, fun _ _ _ _ h' => h'⟩
  | .frame F E, _, _, _, _, _, h => by
    obtain ⟨u1, h1, k1⟩ := Frame.inv' h
    obtain ⟨W', Γ', u, h2, k2⟩ := ECtx.inv h1
    refine ⟨W', Γ', u, h2, fun S' e' hl hg h' => k1 S' _ hl (fun l h => hg l ?_)
      (k2 S' e' hl (fun l h => hg l ?_) h')⟩
    · rcases Frame.locs_plug F (E.plug (.int 0)) (.int 0) h with h | h
      · simp [Expr.locs] at h
      · exact h
    · exact Frame.locs_hole F h
  | .tryE E x hd, _, _, _, _, _, h => by
    cases h with
    | tryE hb hh =>
      obtain ⟨W', Γ', u, h2, k2⟩ := ECtx.inv hb
      exact ⟨W', Γ', u, h2, fun S' e' hl hg h' =>
        .tryE (k2 S' e' hl (fun l h => hg l (by
            simp only [ECtx.locs, ECtx.plug, Expr.locs, List.mem_append]; exact .inl h)) h')
          (hh.retype hl (fun l h => hg l (by
            simp only [ECtx.locs, ECtx.plug, Expr.locs, List.mem_append]; exact .inr h)))⟩
  | .freezing n E, _, _, _, _, _, h => by
    cases h with
    | freezing he hn =>
      obtain ⟨W', Γ', u, h2, k2⟩ := ECtx.inv he
      exact ⟨W', Γ', u, h2, fun S' e' hl hg h' =>
        .freezing (k2 S' e' hl (fun l h => hg l (by simpa [ECtx.locs, ECtx.plug, Expr.locs])) h')
          (Nat.le_trans hn hl)⟩

/-! ### Store typings that grow and freeze -/

/-- `S'` extends `S`, and may have frozen some of its `mut shared` objects. -/
def StoreTy.Grows (S S' : StoreTy) : Prop :=
  S.length ≤ S'.length ∧ ∀ (l : Loc) (s : STy), S[l]? = some s →
    S'[l]? = some s ∨
      ∃ c, s = STy.obj .mutShared c ∧ S'[l]? = some (STy.obj .constShared c)

theorem StoreTy.Grows.refl (S : StoreTy) : S.Grows S :=
  ⟨Nat.le_refl _, fun _ _ h => .inl h⟩

theorem StoreTy.Grows.append (S T : StoreTy) : S.Grows (S ++ T) :=
  ⟨by simp, fun _ _ h => .inl (getElem?_append_of_some h)⟩

theorem StoreTy.Grows.trans {S S' S'' : StoreTy} (h1 : S.Grows S') (h2 : S'.Grows S'') :
    S.Grows S'' := by
  refine ⟨Nat.le_trans h1.1 h2.1, fun l s hs => ?_⟩
  rcases h1.2 l s hs with h | ⟨c, rfl, h⟩
  · exact h2.2 l s h
  · rcases h2.2 l _ h with h' | ⟨_, h', _⟩
    · exact .inr ⟨c, rfl, h'⟩
    · cases h'

theorem StoreTy.Grows.frozen {S S' : StoreTy} (h : S.Grows S') {l : Loc} (hl : Frozen S l) :
    Frozen S' l := by
  obtain ⟨c, hc⟩ := hl
  rcases h.2 l _ hc with h | ⟨_, h, _⟩
  · exact ⟨c, h⟩
  · cases h

theorem StoreTy.Grows.cell {S S' : StoreTy} (h : S.Grows S') {l : Loc} {t : Ty}
    (hl : S[l]? = some (.cell t)) : S'[l]? = some (.cell t) := by
  rcases h.2 l _ hl with h | ⟨_, h, _⟩
  · exact h
  · cases h

/-- `xs` with `f` applied at the positions `P`. -/
noncomputable def mapWhere {α} (P : Nat → Prop) (f : α → α) (xs : List α) : List α :=
  xs.mapIdx (fun i x => by classical exact if P i then f x else x)

theorem mapWhere_length {α} (P : Nat → Prop) (f : α → α) (xs : List α) :
    (mapWhere P f xs).length = xs.length := List.length_mapIdx

theorem mapWhere_pos {α} {P : Nat → Prop} {f : α → α} {xs : List α} {i : Nat} (h : P i) :
    (mapWhere P f xs)[i]? = (xs[i]?).map f := by
  classical
  simp only [mapWhere, List.getElem?_mapIdx]
  cases xs[i]? <;> simp [h]

theorem mapWhere_neg {α} {P : Nat → Prop} {f : α → α} {xs : List α} {i : Nat} (h : ¬ P i) :
    (mapWhere P f xs)[i]? = xs[i]? := by
  classical
  simp only [mapWhere, List.getElem?_mapIdx]
  cases xs[i]? <;> simp [h]

theorem FreezeHeap.exists (μ : Heap) (P : Loc → Prop) : ∃ μ', FreezeHeap μ P μ' :=
  ⟨mapWhere P HObj.freeze μ, mapWhere_length _ _ _,
    fun _ => ⟨fun h => mapWhere_pos h, fun h => mapWhere_neg h⟩⟩

/-- The object once frozen, in the store typing. -/
def STy.freeze : STy → STy
  | .obj _ c => .obj .constShared c
  | s => s

/-! ### The graph a freeze retypes -/

/-- The store typing records each heap object's capability tag. -/
theorem HeapOk.tag {S μ} {l : Loc} {q : Cap} {c : ClassId} {vs : List Expr}
    (hμ : HeapOk CT S μ) (ho : μ[l]? = some (.obj q c vs)) : S[l]? = some (.obj q c) := by
  have hlt : l < S.length := by rw [← hμ.1]; exact (List.getElem?_eq_some_iff.mp ho).1
  obtain ⟨o, ho', hok⟩ := hμ.lookup (List.getElem?_eq_getElem hlt)
  rw [ho] at ho'; cases ho'
  rw [List.getElem?_eq_getElem hlt]
  cases hs : S[l] with
  | cell => rw [hs] at hok; simp [ObjOk] at hok
  | obj => rw [hs] at hok; obtain ⟨rfl, rfl, _⟩ := hok; rfl

theorem HeapOk.obj_cap {S μ} {l : Loc} {q : Cap} {c : ClassId} (hμ : HeapOk CT S μ)
    (hl : S[l]? = some (.obj q c)) : q = .constShared ∨ q = .mutShared := by
  obtain ⟨o, _, hok⟩ := hμ.lookup hl
  cases o with
  | cell => simp [ObjOk] at hok
  | obj => obtain ⟨rfl, _, _, _, hq, _⟩ := hok; exact hq.none_cap

/-- What a field of a freezable class points to is frozen, or a `mut shared` instance of a
freezable class. -/
theorem field_target {S Γ v t} {C : ClassId → Prop} {μ} (hμ : HeapOk CT S μ) (hv : Value v)
    (h : HasType CT none S Γ v t) (hfi : t.FreezesIn C) {l : Loc} (hl : l ∈ v.locs) :
    Frozen S l ∨ ∃ c, S[l]? = some (.obj .mutShared c) ∧ C c := by
  cases hv with
  | int => simp [Expr.locs] at hl
  | bool => simp [Expr.locs] at hl
  | exn => simp [Expr.locs] at hl
  | lam =>
    cases h with
    | lamMut hq => rcases hq with rfl | rfl <;> exact hfi.elim
    | lamConst _ _ hfz _ => exact .inl (hfz l hl)
  | loc =>
    simp only [Expr.locs, List.mem_singleton] at hl; subst hl
    cases h with
    | loc hs hlt =>
      cases hlt with
      | cell => exact hfi.elim
      | rcell => exact hfi.elim
      | own hq =>
        rcases hq with rfl | rfl
        · exact .inl ⟨_, hs⟩
        · exact .inr ⟨_, hs, hfi⟩
      | borrow =>
        rcases hμ.obj_cap hs with rfl | rfl
        · exact .inl ⟨_, hs⟩
        · exact .inr ⟨_, hs, hfi⟩
      | unique hW => cases hW

/-- The graph of a `mut shared` instance of a freezable class holds frozen objects and
`mut shared` instances of freezable classes only: no cell, no mutable closure. -/
theorem graph_shape {S μ} {l : Loc} {c : ClassId} {C : ClassId → Prop} (hμ : HeapOk CT S μ)
    (hl : S[l]? = some (.obj .mutShared c)) (hC : C c)
    (hCT : ∀ c', C c' → ∃ fs, CT c' = some fs ∧ ∀ f ∈ fs, f.ty.FreezesIn C) {l' : Loc}
    (hr : Reaches μ l l') : Frozen S l' ∨ ∃ c', S[l']? = some (.obj .mutShared c') ∧ C c' := by
  induction hr with
  | refl => exact .inr ⟨c, hl, hC⟩
  | tail _ hp ih =>
    rcases ih with hf | ⟨c1, hs1, hC1⟩
    · exact .inl (Frozen.points hμ hf hp)
    · obtain ⟨fs, hfs1, hfz⟩ := hCT c1 hC1
      obtain ⟨vs, ho, _, hfo⟩ := hμ.obj hs1 hfs1
      cases hp with
      | cell ho' => rw [ho] at ho'; cases ho'
      | field ho' hv hl' =>
        rw [ho] at ho'; cases ho'
        obtain ⟨t, ht, hval, hty⟩ := hfo.mem hv
        obtain ⟨f, hf, rfl⟩ := List.mem_map.mp ht
        exact field_target hμ hval hty (hfz f hf) hl'

/-- A field value of an object being frozen is retyped as through a `const shared` base. -/
theorem freeze_value {S S' : StoreTy} {Γ v t} {C : ClassId → Prop} {G : Loc → Prop}
    (hv : Value v) (h : HasType CT none S Γ v t) (hfi : t.FreezesIn C)
    (hlocs : ∀ l ∈ v.locs, Frozen S l ∨ G l)
    (hG : ∀ l, G l → ∃ c, S[l]? = some (.obj .mutShared c) ∧ S'[l]? = some (.obj .constShared c))
    (hN : ∀ l, ¬ G l → S'[l]? = S[l]?) (hlen : S.length ≤ S'.length) :
    HasType CT none S' Γ v t.frozen := by
  cases hv with
  | int => cases h; exact .int
  | bool => cases h; exact .bool
  | exn => cases h; exact .exn
  | lam =>
    cases h with
    | lamMut hq => rcases hq with rfl | rfl <;> exact hfi.elim
    | lamConst ha hf hfz hb =>
      refine HasType.retype hlen (.lamConst ha hf hfz hb) (fun l hl => hN l ?_)
      intro hg
      obtain ⟨c, hs, _⟩ := hG l hg
      obtain ⟨c', hc'⟩ := hfz l (by simpa [Expr.locs] using hl)
      rw [hs] at hc'; cases hc'
  | loc =>
    rename_i l
    cases h with
    | loc hs hlt =>
      have key : ∃ c, S'[l]? = some (.obj .constShared c) ∧ t.frozen = .cls .constShared c := by
        by_cases hg : G l
        · obtain ⟨c, hsc, hs'⟩ := hG l hg
          rw [hsc] at hs; cases hs
          cases hlt with
          | own => exact ⟨c, hs', rfl⟩
          | borrow => exact ⟨c, hs', rfl⟩
        · rcases hlocs l (by simp [Expr.locs]) with ⟨c, hc⟩ | hg'
          · rw [hc] at hs; cases hs
            rw [hN l hg]
            cases hlt with
            | own => exact ⟨c, hc, rfl⟩
            | borrow => exact ⟨c, hc, rfl⟩
            | unique hW => cases hW
          · exact absurd hg' hg
      obtain ⟨c, hs', ht⟩ := key
      rw [ht]; exact .loc hs' (.own (.inl rfl))

/-- Field values typed by `ts` are typed by `g` of them under another store typing. -/
theorem FieldsOk.map {S S' : StoreTy} (g : Ty → Ty) : ∀ {vs ts}, FieldsOk CT S vs ts →
    (∀ v t, v ∈ vs → t ∈ ts → Value v → HasType CT none S .empty v t →
      HasType CT none S' .empty v (g t)) → FieldsOk CT S' vs (ts.map g)
  | _, _, .nil, _ => .nil
  | _ :: _, _ :: _, .cons hv ht h, hf =>
    .cons hv (hf _ _ (.head _) (.head _) hv ht)
      (h.map g (fun v t hm ht' => hf v t (.tail _ hm) (.tail _ ht')))

/-! ### A sound freeze -/

/-- **Freeze soundness** (`BIP053` §4.5): freezing the mutable part of a deeply unique graph
keeps the heap and the program well typed, under the store typing in which that part is
`const shared`. -/
theorem freeze_preservation {W S μ μ' t} {E : ECtx} {l : Loc} (hμ : HeapOk CT S μ)
    (h : HasType CT W S .empty (E.plug (.freezeObj (.loc l))) t)
    (hu : DeeplyUnique μ E.locs l) (hf : FreezeHeap μ (MutGraph μ l) μ') :
    ∃ S', S.Grows S' ∧ HeapOk CT S' μ' ∧ HasType CT W S' .empty (E.plug (.loc l)) t ∧
      ∀ l', MutGraph μ l l' → Frozen S' l' := by
  obtain ⟨W', Γ', u, hh, k⟩ := ECtx.inv h
  cases hh with
  | freezeObj hl hfr =>
  obtain ⟨s, hs, hlt⟩ := loc_cls hl
  cases hlt with
  | own =>
  obtain ⟨C, hC, hCT⟩ := hfr
  have hshape := fun {l'} (hr : Reaches μ l l') => graph_shape hμ hs hC hCT hr
  -- The mutable part of the graph: `mut shared` instances of freezable classes.
  have hGms : ∀ l', MutGraph μ l l' → ∃ c', S[l']? = some (.obj .mutShared c') ∧ C c' := by
    intro l' ⟨hr, c', vs, ho⟩
    rcases hshape hr with ⟨c'', hc''⟩ | h'
    · rw [hμ.tag ho] at hc''; cases hc''
    · exact h'
  let S' := mapWhere (MutGraph μ l) STy.freeze S
  have hS'G : ∀ l', MutGraph μ l l' → S'[l']? = (S[l']?).map STy.freeze := fun _ h => mapWhere_pos h
  have hS'N : ∀ l', ¬ MutGraph μ l l' → S'[l']? = S[l']? := fun _ h => mapWhere_neg h
  have hlen : S.length = S'.length := (mapWhere_length _ _ _).symm
  have hG : ∀ l', MutGraph μ l l' →
      ∃ c, S[l']? = some (.obj .mutShared c) ∧ S'[l']? = some (.obj .constShared c) := by
    intro l' hg
    obtain ⟨c', hs', _⟩ := hGms l' hg
    exact ⟨c', hs', by rw [hS'G l' hg, hs']; rfl⟩
  have hroot : MutGraph μ l l := by
    obtain ⟨fs, hfs⟩ := (hCT _ hC).imp fun _ h => h.1
    obtain ⟨vs, ho, _⟩ := hμ.obj hs hfs
    exact ⟨.refl, _, _, ho⟩
  -- A value held by an object of the graph is frozen or in the mutable part.
  have hlocsG : ∀ {l1 : Loc}, Reaches μ l l1 → ∀ l2, PointsTo μ l1 l2 →
      Frozen S l2 ∨ MutGraph μ l l2 := by
    intro l1 hr l2 hp
    rcases hshape (.tail hr hp) with hfz | ⟨c2, hs2, hC2⟩
    · exact .inl hfz
    · obtain ⟨fs, hfs⟩ := (hCT _ hC2).imp fun _ h => h.1
      obtain ⟨vs, ho, _⟩ := hμ.obj hs2 hfs
      exact .inr ⟨.tail hr hp, _, _, ho⟩
  -- Outside the mutable part, nothing mentions it.
  have hout : ∀ {l1 : Loc}, ¬ MutGraph μ l l1 → ∀ l2, PointsTo μ l1 l2 → S'[l2]? = S[l2]? := by
    intro l1 hn l2 hp
    apply hS'N
    intro hg
    exact hn ((hu l2 hg).2 l1 hp)
  refine ⟨S', ⟨Nat.le_of_eq hlen, fun l' s' hs' => ?_⟩, ⟨by rw [hf.1, hμ.1, hlen], ?_⟩, ?_,
    fun l' hg => ⟨_, ((hG l' hg).choose_spec).2⟩⟩
  · -- the store typing grows
    by_cases hg : MutGraph μ l l'
    · obtain ⟨c', hsc, hs''⟩ := hG l' hg
      rw [hsc] at hs'; cases hs'
      exact .inr ⟨c', rfl, hs''⟩
    · exact .inl (by rw [hS'N l' hg]; exact hs')
  · -- the heap is typed
    intro l' s' hs'
    by_cases hg : MutGraph μ l l'
    · obtain ⟨c', hsc, hCc⟩ := hGms l' hg
      have hs'' : S'[l']? = some (.obj .constShared c') := by rw [hS'G l' hg, hsc]; rfl
      rw [hs''] at hs'; cases hs'
      obtain ⟨fs, hfs, hfz⟩ := hCT c' hCc
      obtain ⟨vs, ho, _, hfo⟩ := hμ.obj hsc hfs
      refine ⟨.obj .constShared c' vs, by rw [(hf.2 l').1 hg, ho]; rfl, ?_⟩
      refine ⟨rfl, rfl, fs, hfs, fun f hf' => (hfz f hf').frozen_imm, ?_⟩
      have heq : fs.map (Cap.constShared.adapt ·.ty) =
          (fs.map (Cap.mutShared.adapt ·.ty)).map Ty.frozen := by
        simp only [List.map_map]; rfl
      rw [heq]
      refine hfo.map Ty.frozen (fun v t hv ht' hval ht => ?_)
      obtain ⟨f, hf', rfl⟩ := List.mem_map.mp ht'
      exact freeze_value hval ht (hfz f hf')
        (fun l2 hl2 => hlocsG hg.1 l2 (.field ho hv hl2))
        hG (fun l2 h => hS'N l2 h) (Nat.le_of_eq hlen)
    · rw [hS'N l' hg] at hs'
      obtain ⟨o, ho, hok⟩ := hμ.lookup hs'
      refine ⟨o, by rw [(hf.2 l').2 hg]; exact ho, ?_⟩
      cases o with
      | cell v =>
        cases s' with
        | cell t =>
          exact ⟨hok.1, hok.2.retype (Nat.le_of_eq hlen)
            (fun l2 hl2 => hout hg l2 (.cell ho hl2))⟩
        | obj => simp [ObjOk] at hok
      | obj q c' vs =>
        cases s' with
        | cell => simp [ObjOk] at hok
        | obj q' c'' =>
          obtain ⟨hq, hc, fs, hfs, hadm, hfo⟩ := hok
          refine ⟨hq, hc, fs, hfs, hadm, ?_⟩
          rw [← List.map_id (fs.map _)]
          exact hfo.map id (fun v t hv _ _ ht =>
            ht.retype (Nat.le_of_eq hlen) (fun l2 hl2 => hout hg l2 (.field ho hv hl2)))
  · -- the program is typed
    refine k S' _ (Nat.le_of_eq hlen) (fun l' hl' => hS'N l' (fun hg => (hu l' hg).1 hl'))
      (.loc ?_ (.own (.inl rfl)))
    obtain ⟨c3, hc3, hs3⟩ := hG l hroot
    rw [hs] at hc3; cases hc3; exact hs3

/-! ### Running programs that freeze -/

/-- **Preservation for `Run`**: a step, a freeze or a failed freeze keeps the heap and the
program well typed, under a store typing that grows. -/
theorem run_preservation {W S μ e μ' e' t} (hs : Run μ e μ' e') (hμ : HeapOk CT S μ)
    (hW : ∀ n, W = some n → n ≤ S.length) (h : HasType CT W S .empty e t) :
    ∃ S', S.Grows S' ∧ HeapOk CT S' μ' ∧ HasType CT W S' .empty e' t := by
  cases hs with
  | step hs =>
    obtain ⟨T, hμ', h'⟩ := preservation hs hμ hW h
    exact ⟨_, .append S T, hμ', h'⟩
  | freeze _ hu hf =>
    obtain ⟨S', hg, hμ', h', _⟩ := freeze_preservation hμ h hu hf
    exact ⟨S', hg, hμ', h'⟩
  | freezeFail =>
    obtain ⟨_, _, _, _, k⟩ := ECtx.inv h
    exact ⟨S, .refl S, hμ, k S _ (Nat.le_refl _) (fun _ _ => rfl) (.throw .exn)⟩

/-- **Progress for `Run`**: a well-typed closed term over a well-typed heap is a value, an
uncaught `throw v`, or runs: every `freeze(move(x))` either freezes or throws. -/
theorem run_progress {W S e t μ} (hμ : HeapOk CT S μ) (h : HasType CT W S .empty e t) :
    Value e ∨ (∃ v, Value v ∧ e = .throw v) ∨ ∃ μ' e', Run μ e μ' e' := by
  rcases progress hμ h with hv | hv | ⟨_, _, hs⟩ | ⟨E, l, hE, rfl⟩
  · exact .inl hv
  · exact .inr (.inl hv)
  · exact .inr (.inr ⟨_, _, .step hs⟩)
  · refine .inr (.inr ?_)
    by_cases hu : DeeplyUnique μ E.locs l
    · obtain ⟨μ', hf⟩ := FreezeHeap.exists μ (MutGraph μ l)
      exact ⟨_, _, .freeze hE hu hf⟩
    · exact ⟨_, _, .freezeFail hE hu⟩

theorem preservation_runs {W S μ e μ' e' t} (hs : Runs μ e μ' e') (hμ : HeapOk CT S μ)
    (hW : ∀ n, W = some n → n ≤ S.length) (h : HasType CT W S .empty e t) :
    ∃ S', S.Grows S' ∧ HeapOk CT S' μ' ∧ HasType CT W S' .empty e' t := by
  induction hs generalizing S with
  | refl => exact ⟨S, .refl S, hμ, h⟩
  | step hs _ ih =>
    obtain ⟨S₁, hg₁, hμ₁, h₁⟩ := run_preservation hs hμ hW h
    obtain ⟨S', hg, hμ', h'⟩ := ih hμ₁ (fun n hn => Nat.le_trans (hW n hn) hg₁.1) h₁
    exact ⟨S', hg₁.trans hg, hμ', h'⟩

/-- **Type safety**: a well-typed program, run from the empty heap, never gets stuck. Whatever
it has evaluated to is a value, an uncaught exception, or runs on; in particular every
`freeze(move(x))` it reaches either freezes a deeply unique graph or throws. -/
theorem type_safety {e t μ e'} (h : HasType CT none [] .empty e t) (hs : Runs [] e μ e') :
    Value e' ∨ (∃ v, Value v ∧ e' = .throw v) ∨ ∃ μ'' e'', Run μ e' μ'' e'' := by
  obtain ⟨_, _, hμ, h'⟩ := preservation_runs hs HeapOk.empty (by intro _ h; cases h) h
  exact run_progress hμ h'

/-! ### No heap pollution -/

/-- **No heap pollution** (`BIP044` Bridge 3): however long a well-typed program runs, every
location keeps an object of the type it was allocated with, or, for a `mut shared` object that a
freeze reached, of its `const shared` type. A cell holds a value of its own content type, and an
instance holds values of its fields' types adapted to its capability, even though references to
them may have been read through covariant views. -/
theorem no_heap_pollution {W S μ e t μ' e'} (hμ : HeapOk CT S μ)
    (hW : ∀ n, W = some n → n ≤ S.length) (h : HasType CT W S .empty e t)
    (hs : Runs μ e μ' e') :
    ∃ S', S.Grows S' ∧ ∀ {l : Loc} {s : STy}, S[l]? = some s →
      ∃ o, μ'[l]? = some o ∧
        (ObjOk CT S' o s ∨ ∃ c, s = .obj .mutShared c ∧ ObjOk CT S' o (.obj .constShared c)) := by
  obtain ⟨S', hg, hμ', _⟩ := preservation_runs hs hμ hW h
  refine ⟨S', hg, fun {l s} hl => ?_⟩
  rcases hg.2 l s hl with h' | ⟨c, rfl, h'⟩
  · obtain ⟨o, ho, hok⟩ := hμ'.lookup h'; exact ⟨o, ho, .inl hok⟩
  · obtain ⟨o, ho, hok⟩ := hμ'.lookup h'; exact ⟨o, ho, .inr ⟨c, rfl, hok⟩⟩

/-- In particular a cell allocated for a `T` holds a `T` for ever: writes go only through
invariant `ref T` references, and no freeze reaches a cell. -/
theorem cell_never_polluted {W S μ e t μ' e'} (hμ : HeapOk CT S μ)
    (hW : ∀ n, W = some n → n ≤ S.length) (h : HasType CT W S .empty e t)
    (hs : Runs μ e μ' e') {l : Loc} {u : Ty} (hl : S[l]? = some (.cell u)) :
    ∃ S' v, μ'[l]? = some (.cell v) ∧ Value v ∧ HasType CT none S' .empty v u := by
  obtain ⟨S', hg, hμ', _⟩ := preservation_runs hs hμ hW h
  obtain ⟨o, ho, hok⟩ := hμ'.lookup (hg.cell hl)
  cases o with
  | cell v => exact ⟨S', v, ho, hok⟩
  | obj => simp [ObjOk] at hok

/-! ### Deep immutability with freezes -/

theorem Run.freezes_sub {S μ e μ' e'} {n : Loc} (hs : Run μ e μ' e') (hμ : HeapOk CT S μ)
    (hn : n ∈ e'.freezes) : n ∈ e.freezes ∨ n = μ.length := by
  cases hs with
  | step hs => exact hs.freezes_sub hμ hn
  | freeze =>
    rcases ECtx.freezes_swap _ _ (.freezeObj (.loc _)) hn with h | h
    · simp [Expr.freezes] at h
    · exact .inl h
  | freezeFail =>
    rcases ECtx.freezes_swap _ _ (.freezeObj (.loc _)) hn with h | h
    · simp [Expr.freezes] at h
    · exact .inl h

/-- A freeze retags only `mut shared` objects: every `const shared` one is as it was. -/
theorem Run.frozen_unchanged {W S μ e μ' e' t} {l : Loc} (hs : Run μ e μ' e')
    (hμ : HeapOk CT S μ) (h : HasType CT W S .empty e t) (hl : Frozen S l)
    (hout : ∀ n, W = some n → l < n) (hfz : ∀ n ∈ e.freezes, l < n) : μ'[l]? = μ[l]? := by
  cases hs with
  | step hs => exact hs.frozen_unchanged hμ h hl hout hfz
  | freeze _ _ hf =>
    refine (hf.2 l).2 fun ⟨_, c, vs, ho⟩ => ?_
    obtain ⟨c', hc'⟩ := hl
    rw [hμ.tag ho] at hc'; cases hc'
  | freezeFail => rfl

theorem Runs.frozen_unchanged {W S μ e μ' e' t} {l : Loc} (hs : Runs μ e μ' e')
    (hμ : HeapOk CT S μ) (hW : ∀ n, W = some n → n ≤ S.length) (h : HasType CT W S .empty e t)
    (hl : Frozen S l) (hout : ∀ n, W = some n → l < n) (hfz : ∀ n ∈ e.freezes, l < n) :
    μ'[l]? = μ[l]? := by
  induction hs generalizing S with
  | refl => rfl
  | step hs₁ _ ih =>
    obtain ⟨c, hc⟩ := id hl
    have hlen := (List.getElem?_eq_some_iff.mp hc).1
    rw [← hμ.1] at hlen
    obtain ⟨S₁, hg, hμ₁, h₁⟩ := run_preservation hs₁ hμ hW h
    rw [ih hμ₁ (fun n hn => Nat.le_trans (hW n hn) hg.1) h₁ (hg.frozen hl)
        (fun n hn => (hs₁.freezes_sub hμ hn).elim (hfz n) (fun h => h ▸ hlen)),
      hs₁.frozen_unchanged hμ h hl hout hfz]

/-- **Deep immutability** (`BIP053` §4.8): however long a well-typed program with no `freeze`
region in progress runs, freezes included, no object in the graph of a `const shared` object
changes. -/
theorem deep_immutability {S μ e μ' e' t} {l l' : Loc} (hμ : HeapOk CT S μ)
    (h : HasType CT none S .empty e t) (hfz : e.freezes = []) (hl : Frozen S l)
    (hr : Reaches μ l l') (hs : Runs μ e μ' e') : μ'[l']? = μ[l']? :=
  hs.frozen_unchanged hμ (by intro _ h; cases h) h (Frozen.reaches hμ hl hr)
    (by intro _ h; cases h) (by simp [hfz])

/-- **Freeze soundness** (`BIP053` §4.5, `BIP044` Bridge 5): when `freeze(move(x))` passes the
uniqueness check, the whole graph of `x` it returns is `const shared`, and, however long the
program then runs, no object of that graph ever changes again. -/
theorem freeze_sound {S μ μ₁ μ' e' t} {E : ECtx} {l l' : Loc} (hμ : HeapOk CT S μ)
    (h : HasType CT none S .empty (E.plug (.freezeObj (.loc l))) t)
    (hfz : (E.plug (.freezeObj (.loc l))).freezes = [])
    (hu : DeeplyUnique μ E.locs l) (hf : FreezeHeap μ (MutGraph μ l) μ₁)
    (hr : Reaches μ₁ l l') (hs : Runs μ₁ (E.plug (.loc l)) μ' e') :
    (∃ S', HeapOk CT S' μ₁ ∧ Frozen S' l') ∧ μ'[l']? = μ₁[l']? := by
  obtain ⟨S', _, hμ₁, h₁, hgr⟩ := freeze_preservation hμ h hu hf
  obtain ⟨_, _, _, hs0, _⟩ := ECtx.inv h
  have hroot : Frozen S' l := by
    cases hs0 with
    | freezeObj hl _ =>
      obtain ⟨_, hsl, hlt⟩ := loc_cls hl
      cases hlt with
      | own =>
        obtain ⟨vs, ho⟩ : ∃ c vs, μ[l]? = some (.obj .mutShared c vs) := by
          obtain ⟨o, ho, hok⟩ := hμ.lookup hsl
          cases o with
          | cell => simp [ObjOk] at hok
          | obj q c vs => obtain ⟨rfl, rfl, _⟩ := hok; exact ⟨_, _, ho⟩
        exact hgr l ⟨.refl, _, _, ho.choose_spec⟩
  have hfz' : (E.plug (.loc l)).freezes = [] := by
    apply List.eq_nil_iff_forall_not_mem.mpr
    intro n hn
    rcases ECtx.freezes_swap _ _ (.freezeObj (.loc l)) hn with h | h
    · simp [Expr.freezes] at h
    · rw [hfz] at h; simp at h
  exact ⟨⟨S', hμ₁, Frozen.reaches hμ₁ hroot hr⟩, deep_immutability hμ₁ h₁ hfz' hroot hr hs⟩

end BabbleFormal.Featherweight
