/-
  BabbleFormal.Featherweight.Typing
  The typing judgments of Featherweight Babble (`BIP046-P3`): `S; Γ ⊢ e : T` over a store
  typing `S` (a cell type or a class for each location), heap typing `S ⊢ μ`, and the structural
  lemmas type safety rests on: store and context weakening, and substitution of a closed value.
-/
import BabbleFormal.Featherweight.Syntax

namespace BabbleFormal.Featherweight

/-- Typing contexts. -/
abbrev Ctx := String → Option Ty

def Ctx.empty : Ctx := fun _ => none

def Ctx.ext (Γ : Ctx) (x : String) (t : Ty) : Ctx := fun y => if y = x then some t else Γ y

/-- What the store typing says of a location: a cell holding a `T`, or an instance of `C`
allocated with capability `q`. An object keeps its capability for ever, and every reference to it
is typed with that capability. -/
inductive STy where
  | cell (t : Ty)
  | obj (q : Cap) (c : ClassId)
  deriving DecidableEq

def STy.ty : STy → Ty
  | .cell t => .ref t
  | .obj q c => .cls q c

/-- Deeply immutable types: scalars and `const shared` class references. Cells and functions are
not, since a cell can be written and a closure may capture one. -/
inductive Ty.Imm : Ty → Prop where
  | int : Ty.Imm .int
  | bool : Ty.Imm .bool
  | exn : Ty.Imm .exn
  | cls : Ty.Imm (.cls .constShared c)

/-- Whether a class with fields `fs` may be allocated with capability `q`: a `const shared`
instance must hold only deeply immutable values (the implicit `freeze` of a temporary whose
arguments are already deeply immutable, `BIP053` §4.5). -/
def Cap.Admits : Cap → List Field → Prop
  | .constShared, fs => ∀ f ∈ fs, (f.ty.frozen).Imm
  | .mutShared, _ => True

abbrev StoreTy := List STy

mutual

/-- `S; Γ ⊢ e : T`. -/
inductive HasType (CT : ClassTable) : StoreTy → Ctx → Expr → Ty → Prop where
  | var : Γ x = some t → HasType CT S Γ (.var x) t
  | int : HasType CT S Γ (.int n) .int
  | bool : HasType CT S Γ (.bool b) .bool
  | exn : HasType CT S Γ (.exn c) .exn
  | loc : S[l]? = some s → HasType CT S Γ (.loc l) s.ty
  | bin : HasType CT S Γ a .int → HasType CT S Γ b .int → HasType CT S Γ (.bin op a b) op.result
  | ite : HasType CT S Γ c .bool → HasType CT S Γ t r → HasType CT S Γ e r →
      HasType CT S Γ (.ite c t e) r
  | lam : HasType CT S (Γ.ext x a) b r → HasType CT S Γ (.lam x a b) (.fn a r)
  | app : HasType CT S Γ f (.fn a r) → HasType CT S Γ e a → HasType CT S Γ (.app f e) r
  | letE : HasType CT S Γ v a → HasType CT S (Γ.ext x a) b r → HasType CT S Γ (.letE x v b) r
  | ref : HasType CT S Γ e t → HasType CT S Γ (.ref e) (.ref t)
  | deref : HasType CT S Γ e (.ref t) → HasType CT S Γ (.deref e) t
  | assign : HasType CT S Γ r (.ref t) → HasType CT S Γ v t → HasType CT S Γ (.assign r v) t
  /-- The arguments are typed by the fields adapted to the new instance's capability. -/
  | new : CT c = some fs → q.Admits fs → HasTypes CT S Γ args (fs.map (q.adapt ·.ty)) →
      HasType CT S Γ (.new q c args) (.cls q c)
  /-- A field reads through the base's capability. -/
  | get : HasType CT S Γ e (.cls q c) → CT c = some fs → fs[i]? = some f →
      HasType CT S Γ (.get e i) (q.adapt f.ty)
  /-- Only a `var` field may be assigned, and only through a `mut shared` reference. -/
  | set : HasType CT S Γ e (.cls .mutShared c) → CT c = some fs → fs[i]? = some f →
      f.mutable = true → HasType CT S Γ v f.ty → HasType CT S Γ (.set e i v) f.ty
  | throw : HasType CT S Γ e .exn → HasType CT S Γ (.throw e) t
  | tryE : HasType CT S Γ b t → HasType CT S (Γ.ext x .exn) h t →
      HasType CT S Γ (.tryE b x h) t

inductive HasTypes (CT : ClassTable) : StoreTy → Ctx → Exprs → List Ty → Prop where
  | nil : HasTypes CT S Γ .nil []
  | cons : HasType CT S Γ e t → HasTypes CT S Γ es ts → HasTypes CT S Γ (.cons e es) (t :: ts)

end

/-- Field values typed by their (adapted) field types. -/
inductive FieldsOk (CT : ClassTable) (S : StoreTy) : List Expr → List Ty → Prop where
  | nil : FieldsOk CT S [] []
  | cons : Value v → HasType CT S .empty v t → FieldsOk CT S vs ts →
      FieldsOk CT S (v :: vs) (t :: ts)

/-- A heap object agrees with its store type: a cell holds a value of its type, an instance
holds a value of each field's type adapted to its capability, and a `const shared` instance is
of a class that admits it. -/
def ObjOk (CT : ClassTable) (S : StoreTy) : HObj → STy → Prop
  | .cell v, .cell t => Value v ∧ HasType CT S .empty v t
  | .obj c vs, .obj q c' =>
    c = c' ∧ ∃ fs, CT c = some fs ∧ q.Admits fs ∧ FieldsOk CT S vs (fs.map (q.adapt ·.ty))
  | _, _ => False

/-- `S ⊢ μ`: the heap has a typed object at every location the store typing knows. -/
def HeapOk (CT : ClassTable) (S : StoreTy) (μ : Heap) : Prop :=
  μ.length = S.length ∧ ∀ (l : Loc) (s : STy), S[l]? = some s → ∃ o, μ[l]? = some o ∧ ObjOk CT S o s

/-! ### Store weakening -/

theorem getElem?_append_of_some {α} {S T : List α} {l : Nat} {s : α} (h : S[l]? = some s) :
    (S ++ T)[l]? = some s := by
  rw [List.getElem?_append_left (List.getElem?_eq_some_iff.mp h).1]; exact h

mutual

theorem HasType.weakenStore {CT S Γ e t} (T : StoreTy) :
    HasType CT S Γ e t → HasType CT (S ++ T) Γ e t
  | .var h => .var h
  | .int => .int
  | .bool => .bool
  | .exn => .exn
  | .loc h => .loc (getElem?_append_of_some h)
  | .bin ha hb => .bin (ha.weakenStore T) (hb.weakenStore T)
  | .ite hc ht he => .ite (hc.weakenStore T) (ht.weakenStore T) (he.weakenStore T)
  | .lam hb => .lam (hb.weakenStore T)
  | .app hf ha => .app (hf.weakenStore T) (ha.weakenStore T)
  | .letE hv hb => .letE (hv.weakenStore T) (hb.weakenStore T)
  | .ref h => .ref (h.weakenStore T)
  | .deref h => .deref (h.weakenStore T)
  | .assign hr hv => .assign (hr.weakenStore T) (hv.weakenStore T)
  | .new hc hq hs => .new hc hq (hs.weakenStore T)
  | .get h hc hf => .get (h.weakenStore T) hc hf
  | .set h hc hf hm hv => .set (h.weakenStore T) hc hf hm (hv.weakenStore T)
  | .throw h => .throw (h.weakenStore T)
  | .tryE hb hh => .tryE (hb.weakenStore T) (hh.weakenStore T)

theorem HasTypes.weakenStore {CT S Γ es ts} (T : StoreTy) :
    HasTypes CT S Γ es ts → HasTypes CT (S ++ T) Γ es ts
  | .nil => .nil
  | .cons h hs => .cons (h.weakenStore T) (hs.weakenStore T)

end

/-! ### Context weakening -/

/-- `Γ ⊆ Γ'`: every binding of `Γ` is in `Γ'`. -/
def Ctx.Sub (Γ Γ' : Ctx) : Prop := ∀ x t, Γ x = some t → Γ' x = some t

theorem Ctx.Sub.ext {Γ Γ' : Ctx} (h : Γ.Sub Γ') (x : String) (a : Ty) :
    (Γ.ext x a).Sub (Γ'.ext x a) := by
  intro y t hy
  unfold Ctx.ext at *
  by_cases hyx : y = x
  · simp_all
  · simp only [hyx, ite_false] at hy ⊢; exact h y t hy

theorem Ctx.Sub.empty (Γ : Ctx) : Ctx.empty.Sub Γ := by
  intro _ _ h; simp [Ctx.empty] at h

mutual

theorem HasType.weakenCtx {CT S Γ e t} {Γ' : Ctx} (hs : Γ.Sub Γ') :
    HasType CT S Γ e t → HasType CT S Γ' e t
  | .var h => .var (hs _ _ h)
  | .int => .int
  | .bool => .bool
  | .exn => .exn
  | .loc h => .loc h
  | .bin ha hb => .bin (ha.weakenCtx hs) (hb.weakenCtx hs)
  | .ite hc ht he => .ite (hc.weakenCtx hs) (ht.weakenCtx hs) (he.weakenCtx hs)
  | .lam hb => .lam (hb.weakenCtx (hs.ext _ _))
  | .app hf ha => .app (hf.weakenCtx hs) (ha.weakenCtx hs)
  | .letE hv hb => .letE (hv.weakenCtx hs) (hb.weakenCtx (hs.ext _ _))
  | .ref h => .ref (h.weakenCtx hs)
  | .deref h => .deref (h.weakenCtx hs)
  | .assign hr hv => .assign (hr.weakenCtx hs) (hv.weakenCtx hs)
  | .new hc hq hts => .new hc hq (hts.weakenCtx hs)
  | .get h hc hf => .get (h.weakenCtx hs) hc hf
  | .set h hc hf hm hv => .set (h.weakenCtx hs) hc hf hm (hv.weakenCtx hs)
  | .throw h => .throw (h.weakenCtx hs)
  | .tryE hb hh => .tryE (hb.weakenCtx hs) (hh.weakenCtx (hs.ext _ _))

theorem HasTypes.weakenCtx {CT S Γ es ts} {Γ' : Ctx} (hs : Γ.Sub Γ') :
    HasTypes CT S Γ es ts → HasTypes CT S Γ' es ts
  | .nil => .nil
  | .cons h hts => .cons (h.weakenCtx hs) (hts.weakenCtx hs)

end

/-- A closed term has its type in every context. -/
theorem HasType.closed {CT S e t} (h : HasType CT S .empty e t) (Γ : Ctx) : HasType CT S Γ e t :=
  h.weakenCtx (Ctx.Sub.empty Γ)

/-! ### Substitution -/

/-- `Γ` is `Γ0` with `x : U` added (whatever `Γ0` says of `x`). -/
def Ctx.Binds (Γ Γ0 : Ctx) (x : String) (u : Ty) : Prop :=
  Γ x = some u ∧ ∀ y, y ≠ x → Γ y = Γ0 y

theorem Ctx.Binds.ext {Γ Γ0 : Ctx} {x : String} {u : Ty} (h : Γ.Binds Γ0 x u) (y : String)
    (a : Ty) (hy : y ≠ x) : (Γ.ext y a).Binds (Γ0.ext y a) x u := by
  refine ⟨?_, ?_⟩
  · simp only [Ctx.ext, hy.symm, ite_false]; exact h.1
  · intro z hz; simp only [Ctx.ext]; split
    · rfl
    · exact h.2 z hz

/-- Rebinding `x` hides the substituted variable. -/
theorem Ctx.Binds.shadow {Γ Γ0 : Ctx} {x : String} {u : Ty} (h : Γ.Binds Γ0 x u) (a : Ty) :
    (Γ.ext x a).Sub (Γ0.ext x a) := by
  intro z t hz
  simp only [Ctx.ext] at hz ⊢
  split
  · simp_all
  · rename_i hzx; simp only [hzx, ite_false] at hz; rw [← h.2 z hzx]; exact hz

mutual

theorem HasType.subst {CT S Γ e t} {Γ0 : Ctx} {x : String} {u : Ty} {v : Expr} :
    HasType CT S Γ e t → Γ.Binds Γ0 x u → HasType CT S .empty v u →
    HasType CT S Γ0 (e.subst x v) t
  | .var (x := y) h, hb, hv => by
    simp only [Expr.subst]
    split
    · rename_i hyx; subst hyx; rw [hb.1] at h; cases h; exact hv.closed Γ0
    · rename_i hyx; exact .var (by rw [← hb.2 y hyx]; exact h)
  | .int, _, _ => .int
  | .bool, _, _ => .bool
  | .exn, _, _ => .exn
  | .loc h, _, _ => .loc h
  | .bin ha hb', hb, hv => .bin (ha.subst hb hv) (hb'.subst hb hv)
  | .ite hc ht he, hb, hv => .ite (hc.subst hb hv) (ht.subst hb hv) (he.subst hb hv)
  | .lam (x := y) hbody, hb, hv => by
    simp only [Expr.subst]
    split
    · rename_i hyx; subst hyx; exact .lam (hbody.weakenCtx (hb.shadow _))
    · rename_i hyx; exact .lam (hbody.subst (hb.ext y _ hyx) hv)
  | .app hf ha, hb, hv => .app (hf.subst hb hv) (ha.subst hb hv)
  | .letE (x := y) he hbody, hb, hv => by
    simp only [Expr.subst]
    split
    · rename_i hyx; subst hyx; exact .letE (he.subst hb hv) (hbody.weakenCtx (hb.shadow _))
    · rename_i hyx; exact .letE (he.subst hb hv) (hbody.subst (hb.ext y _ hyx) hv)
  | .ref h, hb, hv => .ref (h.subst hb hv)
  | .deref h, hb, hv => .deref (h.subst hb hv)
  | .assign hr hw, hb, hv => .assign (hr.subst hb hv) (hw.subst hb hv)
  | .new hc hq hts, hb, hv => .new hc hq (hts.subst hb hv)
  | .get h hc hf, hb, hv => .get (h.subst hb hv) hc hf
  | .set h hc hf hm hw, hb, hv => .set (h.subst hb hv) hc hf hm (hw.subst hb hv)
  | .throw h, hb, hv => .throw (h.subst hb hv)
  | .tryE (x := y) hbody hh, hb, hv => by
    simp only [Expr.subst]
    split
    · rename_i hyx; subst hyx; exact .tryE (hbody.subst hb hv) (hh.weakenCtx (hb.shadow _))
    · rename_i hyx; exact .tryE (hbody.subst hb hv) (hh.subst (hb.ext y _ hyx) hv)

theorem HasTypes.subst {CT S Γ es ts} {Γ0 : Ctx} {x : String} {u : Ty} {v : Expr} :
    HasTypes CT S Γ es ts → Γ.Binds Γ0 x u → HasType CT S .empty v u →
    HasTypes CT S Γ0 (es.subst x v) ts
  | .nil, _, _ => .nil
  | .cons h hts, hb, hv => .cons (h.subst hb hv) (hts.subst hb hv)

end

/-- The substitution lemma for a binder: `S; x : U ⊢ e : T` and `S ⊢ v : U` give
`S ⊢ [x := v] e : T`. -/
theorem HasType.substTop {CT S e t x u v} (he : HasType CT S (Ctx.empty.ext x u) e t)
    (hv : HasType CT S .empty v u) : HasType CT S .empty (e.subst x v) t :=
  he.subst ⟨by simp [Ctx.ext], fun y hy => by simp [Ctx.ext, hy]⟩ hv

end BabbleFormal.Featherweight
