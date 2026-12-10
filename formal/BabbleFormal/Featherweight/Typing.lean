/-
  BabbleFormal.Featherweight.Typing
  The typing judgments of Featherweight Babble (`BIP046-P3`): `W; S; Γ ⊢ e : T` over a store
  typing `S` (a cell type, or a class and a capability, for each location) and a region permission
  `W` (the `freeze` region whose objects may be written through `mut unique` references), heap
  typing `S ⊢ μ`, and the structural lemmas type safety rests on: store and context weakening,
  and substitution of a closed value.
-/
import BabbleFormal.Featherweight.Scalar

namespace BabbleFormal.Featherweight

/-! ### Contexts -/

/-- Typing contexts. -/
abbrev Ctx := String → Option Ty

def Ctx.empty : Ctx := fun _ => none

def Ctx.ext (Γ : Ctx) (x : String) (t : Ty) : Ctx := fun y => if y = x then some t else Γ y

/-- The bindings of `Γ` whose types satisfy `p`. -/
def Ctx.only (Γ : Ctx) (p : Ty → Bool) : Ctx := fun y => (Γ y).filter p

/-- What a closure that is not `const shared`, or a `freeze` region, may capture: anything but
`mut unique` references, which never leave their region. -/
def Ctx.noMu (Γ : Ctx) : Ctx := Γ.only (fun t => !t.isMu)

/-- What a `const shared` closure may capture: deeply immutable values only. -/
def Ctx.imm (Γ : Ctx) : Ctx := Γ.only Ty.isImm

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

theorem Ctx.Sub.only {Γ Γ' : Ctx} (h : Γ.Sub Γ') (p : Ty → Bool) : (Γ.only p).Sub (Γ'.only p) := by
  intro y t hy
  simp only [Ctx.only] at hy ⊢
  cases hΓ : Γ y with
  | none => rw [hΓ] at hy; simp at hy
  | some t' => rw [hΓ] at hy; rw [h y t' hΓ]; exact hy

theorem Ctx.only_sub (Γ : Ctx) (p : Ty → Bool) : (Γ.only p).Sub Γ := by
  intro y t hy
  simp only [Ctx.only] at hy
  cases hΓ : Γ y with
  | none => rw [hΓ] at hy; simp at hy
  | some t' => rw [hΓ] at hy; simp only [Option.filter_some] at hy; split at hy <;> simp_all

theorem Ctx.only_none {Γ : Ctx} {x : String} (p : Ty → Bool) (h : Γ x = none) :
    (Γ.only p) x = none := by
  simp [Ctx.only, h]

theorem Ty.Imm_not_mu_of_isImm {t : Ty} (h : t.isImm = true) : t.isMu = false := by
  cases t with
  | cls q c => cases q <;> simp_all [Ty.isImm, Ty.isMu]
  | _ => rfl

theorem Ctx.imm_sub_noMu (Γ : Ctx) : (Γ.imm).Sub (Γ.noMu) := by
  intro y t hy
  simp only [Ctx.imm, Ctx.noMu, Ctx.only] at hy ⊢
  cases hΓ : Γ y with
  | none => rw [hΓ] at hy; simp at hy
  | some t' =>
    rw [hΓ] at hy
    simp only [Option.filter_some] at hy ⊢
    split at hy
    · rename_i hi; cases hy; simp [Ty.Imm_not_mu_of_isImm hi]
    · simp at hy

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

theorem Ctx.Binds.only {Γ Γ0 : Ctx} {x : String} {u : Ty} (h : Γ.Binds Γ0 x u)
    {p : Ty → Bool} (hp : p u = true) : (Γ.only p).Binds (Γ0.only p) x u :=
  ⟨by simp [Ctx.only, h.1, hp], fun y hy => by simp [Ctx.only, h.2 y hy]⟩

/-- Restricting the context to bindings that satisfy `p` drops the substituted variable when its
type does not. -/
theorem Ctx.Binds.only_drop {Γ Γ0 : Ctx} {x : String} {u : Ty} (h : Γ.Binds Γ0 x u)
    {p : Ty → Bool} (hp : p u = false) : (Γ.only p) x = none ∧ (Γ.only p).Sub (Γ0.only p) := by
  refine ⟨by simp [Ctx.only, h.1, hp], fun y t hy => ?_⟩
  by_cases hyx : y = x
  · simp only [Ctx.only] at hy; rw [hyx, h.1] at hy; simp at hy
    obtain ⟨rfl, ht⟩ := hy; rw [hp] at ht; cases ht
  · simp only [Ctx.only] at hy ⊢; rw [← h.2 y hyx]; exact hy

theorem Ctx.Binds.only_shadow {Γ Γ0 : Ctx} {x : String} {u : Ty} (h : Γ.Binds Γ0 x u)
    (p : Ty → Bool) (a : Ty) : ((Γ.only p).ext x a).Sub ((Γ0.only p).ext x a) := by
  intro z t hz
  simp only [Ctx.ext, Ctx.only] at hz ⊢
  split
  · simp_all
  · rename_i hzx; simp only [hzx, ite_false] at hz; rw [← h.2 z hzx]; exact hz

/-! ### Store typing, capabilities and the typing judgment -/

/-- What the store typing says of a location: a cell holding a `T`, or an instance of `C`
allocated with capability `q` (`const shared` or `mut shared`). An object keeps its capability for
ever. The objects a `freeze` builds are `const shared` from the start: their `mut unique`
references only live inside the region. -/
inductive STy where
  | cell (t : Ty)
  | obj (q : Cap) (c : ClassId)
  deriving DecidableEq

abbrev StoreTy := List STy

/-- The store typing says that `l` holds a `const shared` object. -/
def Frozen (S : StoreTy) (l : Loc) : Prop := ∃ c, S[l]? = some (.obj .constShared c)

/-- Deeply immutable types: scalars, `const shared` references and `const shared` closures. -/
inductive Ty.Imm : Ty → Prop where
  | int : Ty.Imm .int
  | bool : Ty.Imm .bool
  | prim : Ty.Imm (.prim p)
  | exn : Ty.Imm .exn
  | cls : Ty.Imm (.cls .constShared c)
  | fn : Ty.Imm (.fn .constShared a r)

theorem Ty.Imm.not_mu {t : Ty} (h : t.Imm) : t.isMu = false := by cases h <;> rfl

theorem Ty.Imm.of_isImm {t : Ty} (h : t.isImm = true) : t.Imm := by
  cases t with
  | int => exact .int
  | bool => exact .bool
  | prim => exact .prim
  | exn => exact .exn
  | fn q a r => cases q <;> first | exact .fn | simp [Ty.isImm] at h
  | ref => simp [Ty.isImm] at h
  | rref => simp [Ty.isImm] at h
  | cls q c => cases q <;> first | exact .cls | simp [Ty.isImm] at h

/-- The implicit transfers that keep a binding live (`BIP053` §4.3): any reference or closure to
a read-only `const borrowed` view, and, inside a `freeze` region, a `mut unique` object to
`const shared` (the region freezes as a whole). -/
inductive Ty.Le : Ty → Ty → Prop where
  | refl : Ty.Le t t
  | borrow : Ty.Le (.cls q c) (.cls .constBorrowed c)
  | share : Ty.Le (.cls .mutUnique c) (.cls .constShared c)
  | fn : Ty.Le (.fn q a r) (.fn .constBorrowed a r)
  /-- A cell is readable as a read-only view of any supertype of its contents: only views,
  which never write, are covariant (`BIP044` Bridge 3). -/
  | cell : Ty.Le t t' → Ty.Le (.ref t) (.rref t')
  | rcell : Ty.Le t t' → Ty.Le (.rref t) (.rref t')

/-- Whether a class with fields `fs` may be allocated with capability `q`: a `const shared`
instance, or a `mut unique` one inside a `freeze` region, holds only deeply immutable values; a
`mut shared` one holds no `mut unique` reference; nothing is allocated `const borrowed`. -/
def Cap.Admits (W : Option Loc) : Cap → List Field → Prop
  | .constShared, fs => ∀ f ∈ fs, (f.ty.frozen).Imm
  | .mutShared, fs => ∀ f ∈ fs, f.ty.isMu = false
  | .constBorrowed, _ => False
  | .mutUnique, fs => W.isSome ∧ ∀ f ∈ fs, (f.ty.frozen).Imm

/-- How a reference to location `l`, which the store typing describes as `s`, may be typed: with
the object's own capability, as a `const borrowed` view, or, for a `const shared` object of the
current `freeze` region `W`, as `mut unique`. -/
inductive LocTy (W : Option Loc) (l : Loc) : STy → Ty → Prop where
  | cell : LocTy W l (.cell t) (.ref t)
  | rcell : t.Le t' → LocTy W l (.cell t) (.rref t')
  | own : q = .constShared ∨ q = .mutShared → LocTy W l (.obj q c) (.cls q c)
  | borrow : LocTy W l (.obj q c) (.cls .constBorrowed c)
  | unique : W = some n → n ≤ l → LocTy W l (.obj .constShared c) (.cls .mutUnique c)

/-- What a field of a class whose instances `freeze` may freeze in place can hold, given the
classes `C` that may be frozen: scalars, `const shared` closures and references, and references
to instances of `C` (`BIP053` §4.5). A cell or a closure that is not `const shared` cannot be
frozen. -/
def Ty.FreezesIn (C : ClassId → Prop) : Ty → Prop
  | .int => True
  | .bool => True
  | .prim _ => True
  | .exn => True
  | .fn .constShared _ _ => True
  | .cls .constShared _ => True
  | .cls .mutShared c => C c
  | .cls .constBorrowed c => C c
  | _ => False

/-- The instances of `c` may be frozen in place: `c` is in a set of classes whose fields all
freeze within the set (a greatest fixpoint, so recursive classes qualify). -/
def Freezable (CT : ClassTable) (c : ClassId) : Prop :=
  ∃ C : ClassId → Prop, C c ∧ ∀ c', C c' → ∃ fs, CT c' = some fs ∧ ∀ f ∈ fs, f.ty.FreezesIn C

theorem Ty.FreezesIn.frozen_imm {C : ClassId → Prop} {t : Ty} (h : t.FreezesIn C) :
    t.frozen.Imm := by
  cases t with
  | int => exact .int
  | bool => exact .bool
  | prim => exact .prim
  | exn => exact .exn
  | fn q a r => cases q <;> first | exact .fn | exact h.elim
  | cls q c => exact .cls
  | ref => exact h.elim
  | rref => exact h.elim

mutual

/-- `W; S; Γ ⊢ e : T`. -/
inductive HasType (CT : ClassTable) : Option Loc → StoreTy → Ctx → Expr → Ty → Prop where
  | var : Γ x = some t → HasType CT W S Γ (.var x) t
  | int : HasType CT W S Γ (.int n) .int
  | bool : HasType CT W S Γ (.bool b) .bool
  | exn : HasType CT W S Γ (.exn c) .exn
  | loc : S[l]? = some s → LocTy W l s t → HasType CT W S Γ (.loc l) t
  | long : HasType CT W S Γ (.lit (.long n)) (.prim .long)
  | double : HasType CT W S Γ (.lit (.double f)) (.prim .double)
  | str : HasType CT W S Γ (.lit (.str s)) (.prim .string)
  | bin : HasType CT W S Γ a ta → HasType CT W S Γ b tb → op.sig ta tb = some t →
      HasType CT W S Γ (.bin op a b) t
  | ite : HasType CT W S Γ c .bool → HasType CT W S Γ t r → HasType CT W S Γ e r →
      HasType CT W S Γ (.ite c t e) r
  /-- A closure that is not `const shared` may capture anything but `mut unique` references,
  and cannot write the objects of a `freeze` region. -/
  | lamMut : q = .mutShared ∨ q = .constBorrowed → a.isMu = false → b.freezes = [] →
      HasType CT none S (Γ.noMu.ext x a) b r → HasType CT W S Γ (.lam x a b) (.fn q a r)
  /-- A `const shared` closure captures deeply immutable values only (`BIP053` §4.8, case 7). -/
  | lamConst : a.isMu = false → b.freezes = [] → (∀ l ∈ b.locs, Frozen S l) →
      HasType CT none S (Γ.imm.ext x a) b r →
      HasType CT W S Γ (.lam x a b) (.fn .constShared a r)
  | app : HasType CT W S Γ f (.fn q a r) → HasType CT W S Γ e a → HasType CT W S Γ (.app f e) r
  | letE : HasType CT W S Γ v a → HasType CT W S (Γ.ext x a) b r →
      HasType CT W S Γ (.letE x v b) r
  /-- A cell never holds a `mut unique` reference. -/
  | ref : t.isMu = false → HasType CT W S Γ e t → HasType CT W S Γ (.ref e) (.ref t)
  | deref : HasType CT W S Γ e (.ref t) → HasType CT W S Γ (.deref e) t
  /-- Reading through a read-only view. -/
  | rderef : HasType CT W S Γ e (.rref t) → HasType CT W S Γ (.deref e) t
  | assign : HasType CT W S Γ r (.ref t) → HasType CT W S Γ v t →
      HasType CT W S Γ (.assign r v) t
  /-- The arguments are typed by the fields adapted to the new instance's capability. -/
  | new : CT c = some fs → q.Admits W fs → HasTypes CT W S Γ args (fs.map (q.adapt ·.ty)) →
      HasType CT W S Γ (.new q c args) (.cls q c)
  /-- A field reads through the base's capability. -/
  | get : HasType CT W S Γ e (.cls q c) → CT c = some fs → fs[i]? = some f →
      HasType CT W S Γ (.get e i) (q.adapt f.ty)
  /-- Only a `var` field may be assigned, and only through a `mut shared` or `mut unique`
  reference. -/
  | set : HasType CT W S Γ e (.cls q c) → q = .mutShared ∨ q = .mutUnique → CT c = some fs →
      fs[i]? = some f → f.mutable = true → HasType CT W S Γ v (q.adapt f.ty) →
      HasType CT W S Γ (.set e i v) (q.adapt f.ty)
  | throw : HasType CT W S Γ e .exn → HasType CT W S Γ (.throw e) t
  | tryE : HasType CT W S Γ b t → HasType CT W S (Γ.ext x .exn) h t →
      HasType CT W S Γ (.tryE b x h) t
  | view : HasType CT W S Γ e t → t.Le t' → HasType CT W S Γ (.view e) t'
  /-- `freeze e` builds a `mut unique` graph in a fresh region, whatever location it starts at,
  without capturing the `mut unique` references of an enclosing region. -/
  | freeze : (∀ n, HasType CT (some n) S Γ.noMu e (.cls .mutUnique c)) →
      HasType CT W S Γ (.freeze e) (.cls .constShared c)
  | freezing : HasType CT (some n) S Γ.noMu e (.cls .mutUnique c) → n ≤ S.length →
      HasType CT W S Γ (.freezing n e) (.cls .constShared c)
  /-- `freeze(move(x))` on a `mut shared` instance of a class that may be frozen in place. -/
  | freezeObj : HasType CT W S Γ e (.cls .mutShared c) → Freezable CT c →
      HasType CT W S Γ (.freezeObj e) (.cls .constShared c)

inductive HasTypes (CT : ClassTable) : Option Loc → StoreTy → Ctx → Exprs → List Ty → Prop where
  | nil : HasTypes CT W S Γ .nil []
  | cons : HasType CT W S Γ e t → HasTypes CT W S Γ es ts →
      HasTypes CT W S Γ (.cons e es) (t :: ts)

end

/-- Field values typed by their (adapted) field types, outside any region. -/
inductive FieldsOk (CT : ClassTable) (S : StoreTy) : List Expr → List Ty → Prop where
  | nil : FieldsOk CT S [] []
  | cons : Value v → HasType CT none S .empty v t → FieldsOk CT S vs ts →
      FieldsOk CT S (v :: vs) (t :: ts)

/-- A heap object agrees with its store type: a cell holds a value of its type, an instance
holds a value of each field's type adapted to its capability, and is of a class that admits that
capability. -/
def ObjOk (CT : ClassTable) (S : StoreTy) : HObj → STy → Prop
  | .cell v, .cell t => Value v ∧ HasType CT none S .empty v t
  | .obj q c vs, .obj q' c' =>
    q = q' ∧ c = c' ∧ ∃ fs, CT c = some fs ∧ q.Admits none fs ∧
      FieldsOk CT S vs (fs.map (q.adapt ·.ty))
  | _, _ => False

/-- `S ⊢ μ`: the heap has a typed object at every location the store typing knows. -/
def HeapOk (CT : ClassTable) (S : StoreTy) (μ : Heap) : Prop :=
  μ.length = S.length ∧ ∀ (l : Loc) (s : STy), S[l]? = some s → ∃ o, μ[l]? = some o ∧ ObjOk CT S o s

/-! ### Store weakening -/

theorem getElem?_append_of_some {α} {S T : List α} {l : Nat} {s : α} (h : S[l]? = some s) :
    (S ++ T)[l]? = some s := by
  rw [List.getElem?_append_left (List.getElem?_eq_some_iff.mp h).1]; exact h

theorem Frozen.weaken {S : StoreTy} {l : Loc} (T : StoreTy) (h : Frozen S l) : Frozen (S ++ T) l :=
  let ⟨c, hc⟩ := h; ⟨c, getElem?_append_of_some hc⟩

mutual

theorem HasType.weakenStore {CT W S Γ e t} (T : StoreTy) :
    HasType CT W S Γ e t → HasType CT W (S ++ T) Γ e t
  | .var h => .var h
  | .int => .int
  | .bool => .bool
  | .long => .long
  | .double => .double
  | .str => .str
  | .exn => .exn
  | .loc h hl => .loc (getElem?_append_of_some h) hl
  | .bin ha hb hs => .bin (ha.weakenStore T) (hb.weakenStore T) hs
  | .ite hc ht he => .ite (hc.weakenStore T) (ht.weakenStore T) (he.weakenStore T)
  | .lamMut hq ha hf hb => .lamMut hq ha hf (hb.weakenStore T)
  | .lamConst ha hf hl hb => .lamConst ha hf (fun l h => (hl l h).weaken T) (hb.weakenStore T)
  | .app hf ha => .app (hf.weakenStore T) (ha.weakenStore T)
  | .letE hv hb => .letE (hv.weakenStore T) (hb.weakenStore T)
  | .ref hm h => .ref hm (h.weakenStore T)
  | .deref h => .deref (h.weakenStore T)
  | .rderef h => .rderef (h.weakenStore T)
  | .assign hr hv => .assign (hr.weakenStore T) (hv.weakenStore T)
  | .new hc hq hs => .new hc hq (hs.weakenStore T)
  | .get h hc hf => .get (h.weakenStore T) hc hf
  | .set h hq hc hf hm hv => .set (h.weakenStore T) hq hc hf hm (hv.weakenStore T)
  | .throw h => .throw (h.weakenStore T)
  | .tryE hb hh => .tryE (hb.weakenStore T) (hh.weakenStore T)
  | .view h hle => .view (h.weakenStore T) hle
  | .freeze h => .freeze (fun n => (h n).weakenStore T)
  | .freezing h hn => .freezing (h.weakenStore T) (Nat.le_trans hn (by simp))
  | .freezeObj h hc => .freezeObj (h.weakenStore T) hc

theorem HasTypes.weakenStore {CT W S Γ es ts} (T : StoreTy) :
    HasTypes CT W S Γ es ts → HasTypes CT W (S ++ T) Γ es ts
  | .nil => .nil
  | .cons h hs => .cons (h.weakenStore T) (hs.weakenStore T)

end

/-! ### Context weakening -/

mutual

theorem HasType.weakenCtx {CT W S Γ e t} {Γ' : Ctx} (hs : Γ.Sub Γ') :
    HasType CT W S Γ e t → HasType CT W S Γ' e t
  | .var h => .var (hs _ _ h)
  | .int => .int
  | .bool => .bool
  | .long => .long
  | .double => .double
  | .str => .str
  | .exn => .exn
  | .loc h hl => .loc h hl
  | .bin ha hb ho => .bin (ha.weakenCtx hs) (hb.weakenCtx hs) ho
  | .ite hc ht he => .ite (hc.weakenCtx hs) (ht.weakenCtx hs) (he.weakenCtx hs)
  | .lamMut hq ha hf hb => .lamMut hq ha hf (hb.weakenCtx ((hs.only _).ext _ _))
  | .lamConst ha hf hl hb => .lamConst ha hf hl (hb.weakenCtx ((hs.only _).ext _ _))
  | .app hf ha => .app (hf.weakenCtx hs) (ha.weakenCtx hs)
  | .letE hv hb => .letE (hv.weakenCtx hs) (hb.weakenCtx (hs.ext _ _))
  | .ref hm h => .ref hm (h.weakenCtx hs)
  | .deref h => .deref (h.weakenCtx hs)
  | .rderef h => .rderef (h.weakenCtx hs)
  | .assign hr hv => .assign (hr.weakenCtx hs) (hv.weakenCtx hs)
  | .new hc hq hts => .new hc hq (hts.weakenCtx hs)
  | .get h hc hf => .get (h.weakenCtx hs) hc hf
  | .set h hq hc hf hm hv => .set (h.weakenCtx hs) hq hc hf hm (hv.weakenCtx hs)
  | .throw h => .throw (h.weakenCtx hs)
  | .tryE hb hh => .tryE (hb.weakenCtx hs) (hh.weakenCtx (hs.ext _ _))
  | .view h hle => .view (h.weakenCtx hs) hle
  | .freeze h => .freeze (fun n => (h n).weakenCtx (hs.only _))
  | .freezing h hn => .freezing (h.weakenCtx (hs.only _)) hn
  | .freezeObj h hc => .freezeObj (h.weakenCtx hs) hc

theorem HasTypes.weakenCtx {CT W S Γ es ts} {Γ' : Ctx} (hs : Γ.Sub Γ') :
    HasTypes CT W S Γ es ts → HasTypes CT W S Γ' es ts
  | .nil => .nil
  | .cons h hts => .cons (h.weakenCtx hs) (hts.weakenCtx hs)

end

/-! ### Changing the store typing -/

mutual

/-- A term keeps its type under any store typing that agrees on the locations it mentions and
is no shorter. -/
theorem HasType.retype {CT W S Γ e t} {S' : StoreTy} (hlen : S.length ≤ S'.length) :
    HasType CT W S Γ e t → (∀ l ∈ e.locs, S'[l]? = S[l]?) → HasType CT W S' Γ e t
  | .var h, _ => .var h
  | .int, _ => .int
  | .bool, _ => .bool
  | .long, _ => .long
  | .double, _ => .double
  | .str, _ => .str
  | .exn, _ => .exn
  | .loc h hl, ha => .loc (by rw [ha _ (by simp [Expr.locs])]; exact h) hl
  | .bin ha hb ho, hg => .bin (ha.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
      (hb.retype hlen (fun l h => hg l (by simp [Expr.locs, h]))) ho
  | .ite hc ht he, hg => .ite (hc.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
      (ht.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
      (he.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
  | .lamMut hq ha hf hb, hg =>
    .lamMut hq ha hf (hb.retype hlen (fun l h => hg l (by simpa [Expr.locs])))
  | .lamConst ha hf hl hb, hg =>
    .lamConst ha hf (fun l h => by
        obtain ⟨c, hc⟩ := hl l h; exact ⟨c, by rw [hg l (by simpa [Expr.locs])]; exact hc⟩)
      (hb.retype hlen (fun l h => hg l (by simpa [Expr.locs])))
  | .app hf ha, hg => .app (hf.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
      (ha.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
  | .letE hv hb, hg => .letE (hv.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
      (hb.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
  | .ref hm h, hg => .ref hm (h.retype hlen (fun l h => hg l (by simpa [Expr.locs])))
  | .deref h, hg => .deref (h.retype hlen (fun l h => hg l (by simpa [Expr.locs])))
  | .rderef h, hg => .rderef (h.retype hlen (fun l h => hg l (by simpa [Expr.locs])))
  | .assign hr hv, hg => .assign (hr.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
      (hv.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
  | .new hc hq hs, hg => .new hc hq (hs.retype hlen (fun l h => hg l (by simpa [Expr.locs])))
  | .get h hc hf, hg => .get (h.retype hlen (fun l h => hg l (by simpa [Expr.locs]))) hc hf
  | .set h hq hc hf hm hv, hg =>
    .set (h.retype hlen (fun l h => hg l (by simp [Expr.locs, h]))) hq hc hf hm
      (hv.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
  | .throw h, hg => .throw (h.retype hlen (fun l h => hg l (by simpa [Expr.locs])))
  | .tryE hb hh, hg => .tryE (hb.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
      (hh.retype hlen (fun l h => hg l (by simp [Expr.locs, h])))
  | .view h hle, hg => .view (h.retype hlen (fun l h => hg l (by simpa [Expr.locs]))) hle
  | .freeze h, hg => .freeze (fun n => (h n).retype hlen (fun l h => hg l (by simpa [Expr.locs])))
  | .freezing h hn, hg =>
    .freezing (h.retype hlen (fun l h => hg l (by simpa [Expr.locs]))) (Nat.le_trans hn hlen)
  | .freezeObj h hc, hg => .freezeObj (h.retype hlen (fun l h => hg l (by simpa [Expr.locs]))) hc

theorem HasTypes.retype {CT W S Γ es ts} {S' : StoreTy} (hlen : S.length ≤ S'.length) :
    HasTypes CT W S Γ es ts → (∀ l ∈ es.locs, S'[l]? = S[l]?) → HasTypes CT W S' Γ es ts
  | .nil, _ => .nil
  | .cons h hs, hg => .cons (h.retype hlen (fun l h => hg l (by simp [Exprs.locs, h])))
      (hs.retype hlen (fun l h => hg l (by simp [Exprs.locs, h])))

end

/-- A closed term has its type in every context. -/
theorem HasType.closed {CT W S e t} (h : HasType CT W S .empty e t) (Γ : Ctx) :
    HasType CT W S Γ e t :=
  h.weakenCtx (Ctx.Sub.empty Γ)

/-! ### Values -/

variable {CT : ClassTable}

/-- A value that is not a `mut unique` reference does not depend on the region permission. -/
theorem HasType.regionFree {W W' S Γ v t} (hv : Value v) (h : HasType CT W S Γ v t)
    (ht : t.isMu = false) : HasType CT W' S Γ v t := by
  cases hv with
  | int => cases h; exact .int
  | bool => cases h; exact .bool
  | lit => cases h <;> first | exact .long | exact .double | exact .str
  | exn => cases h; exact .exn
  | loc =>
    cases h with
    | loc hs hl =>
      cases hl with
      | cell => exact .loc hs .cell
      | rcell hle => exact .loc hs (.rcell hle)
      | own hq => exact .loc hs (.own hq)
      | borrow => exact .loc hs .borrow
      | unique => simp [Ty.isMu] at ht
  | lam =>
    cases h with
    | lamMut hq ha hf hb => exact .lamMut hq ha hf hb
    | lamConst ha hf hl hb => exact .lamConst ha hf hl hb

/-- Values hold no `freeze` in progress. -/
theorem HasType.value_freezes {W S Γ v t} (hv : Value v) (h : HasType CT W S Γ v t) :
    v.freezes = [] := by
  cases hv with
  | lam => cases h <;> simp_all [Expr.freezes]
  | _ => simp [Expr.freezes]

/-- A value of a deeply immutable type mentions only `const shared` objects. -/
theorem imm_locs {W S Γ v t} (hv : Value v) (h : HasType CT W S Γ v t) (hi : t.Imm) :
    ∀ l ∈ v.locs, Frozen S l := by
  intro l hl
  cases hv with
  | int => simp [Expr.locs] at hl
  | bool => simp [Expr.locs] at hl
  | lit => simp [Expr.locs] at hl
  | exn => simp [Expr.locs] at hl
  | loc =>
    simp only [Expr.locs, List.mem_singleton] at hl; subst hl
    cases h with
    | loc hs hlt =>
      cases hlt with
      | cell => cases hi
      | rcell => cases hi
      | own => cases hi; exact ⟨_, hs⟩
      | borrow => cases hi
      | unique => cases hi
  | lam =>
    cases h with
    | lamMut hq => cases hi; rcases hq with h | h <;> cases h
    | lamConst _ _ hfz _ => exact hfz l hl

/-- Transfers compose. -/
theorem Ty.Le.trans {t u w : Ty} (h1 : t.Le u) (h2 : u.Le w) : t.Le w := by
  induction h1 generalizing w with
  | refl => exact h2
  | borrow => cases h2 with
    | refl => exact .borrow
    | borrow => exact .borrow
  | share => cases h2 with
    | refl => exact .share
    | borrow => exact .borrow
  | fn => cases h2 with
    | refl => exact .fn
    | fn => exact .fn
  | cell _ ih => cases h2 with
    | refl => exact .cell ‹_›
    | rcell h => exact .cell (ih h)
  | rcell _ ih => cases h2 with
    | refl => exact .rcell ‹_›
    | rcell h => exact .rcell (ih h)

/-- **Subsumption of values**: a value of type `T` has every type `T` transfers to. -/
theorem HasType.le {W S Γ v t t'} (hv : Value v) (h : HasType CT W S Γ v t) (hle : t.Le t') :
    HasType CT W S Γ v t' := by
  cases hle with
  | refl => exact h
  | borrow =>
    cases hv with
    | loc => cases h with | loc hs hl => cases hl <;> exact .loc hs .borrow
    | _ => cases h
  | share =>
    cases hv with
    | loc =>
      cases h with
      | loc hs hl =>
        cases hl with
        | own hq => rcases hq with h | h <;> cases h
        | unique => exact .loc hs (.own (.inl rfl))
    | _ => cases h
  | cell hle =>
    cases hv with
    | loc => cases h with | loc hs hl => cases hl; exact .loc hs (.rcell hle)
    | _ => cases h
  | rcell hle =>
    cases hv with
    | loc =>
      cases h with
      | loc hs hl => cases hl with | rcell h0 => exact .loc hs (.rcell (h0.trans hle))
    | _ => cases h
  | fn =>
    cases hv with
    | lam =>
      cases h with
      | lamMut _ ha hf hb => exact .lamMut (.inr rfl) ha hf hb
      | lamConst ha hf _ hb =>
        exact .lamMut (.inr rfl) ha hf (hb.weakenCtx ((Ctx.imm_sub_noMu _).ext _ _))
    | loc => cases h with | loc _ hl => cases hl
    | _ => cases h

/-! ### Substitution -/

mutual

theorem Expr.locs_subst : ∀ (e : Expr) {x : String} {v : Expr} {l : Loc},
    l ∈ (e.subst x v).locs → l ∈ e.locs ∨ l ∈ v.locs
  | .var y, x, v, l => by
    simp only [Expr.subst]; split <;> simp [Expr.locs]
  | .int _, _, _, _ => by simp [Expr.subst, Expr.locs]
  | .bool _, _, _, _ => by simp [Expr.subst, Expr.locs]
  | .lit _, _, _, _ => by simp [Expr.subst, Expr.locs]
  | .exn _, _, _, _ => by simp [Expr.subst, Expr.locs]
  | .loc _, _, _, _ => Or.inl
  | .bin _ a b, x, v, l => by
    have := @Expr.locs_subst a x v l; have := @Expr.locs_subst b x v l
    simp only [Expr.subst, Expr.locs, List.mem_append]; grind
  | .ite c t e, x, v, l => by
    have := @Expr.locs_subst c x v l; have := @Expr.locs_subst t x v l
    have := @Expr.locs_subst e x v l
    simp only [Expr.subst, Expr.locs, List.mem_append]; grind
  | .lam y a b, x, v, l => by
    have := @Expr.locs_subst b x v l
    simp only [Expr.subst]; split <;> simp only [Expr.locs] <;> grind
  | .app f a, x, v, l => by
    have := @Expr.locs_subst f x v l; have := @Expr.locs_subst a x v l
    simp only [Expr.subst, Expr.locs, List.mem_append]; grind
  | .letE y e b, x, v, l => by
    have := @Expr.locs_subst e x v l; have := @Expr.locs_subst b x v l
    simp only [Expr.subst, Expr.locs, List.mem_append]; split <;> grind
  | .ref e, x, v, l => by
    have := @Expr.locs_subst e x v l; simp only [Expr.subst, Expr.locs]; grind
  | .deref e, x, v, l => by
    have := @Expr.locs_subst e x v l; simp only [Expr.subst, Expr.locs]; grind
  | .assign r e, x, v, l => by
    have := @Expr.locs_subst r x v l; have := @Expr.locs_subst e x v l
    simp only [Expr.subst, Expr.locs, List.mem_append]; grind
  | .new _ _ args, x, v, l => by
    have := @Exprs.locs_subst args x v l; simp only [Expr.subst, Expr.locs]; grind
  | .get e _, x, v, l => by
    have := @Expr.locs_subst e x v l; simp only [Expr.subst, Expr.locs]; grind
  | .set e _ w, x, v, l => by
    have := @Expr.locs_subst e x v l; have := @Expr.locs_subst w x v l
    simp only [Expr.subst, Expr.locs, List.mem_append]; grind
  | .throw e, x, v, l => by
    have := @Expr.locs_subst e x v l; simp only [Expr.subst, Expr.locs]; grind
  | .tryE b y h, x, v, l => by
    have := @Expr.locs_subst b x v l; have := @Expr.locs_subst h x v l
    simp only [Expr.subst, Expr.locs, List.mem_append]; split <;> grind
  | .view e, x, v, l => by
    have := @Expr.locs_subst e x v l; simp only [Expr.subst, Expr.locs]; grind
  | .freeze e, x, v, l => by
    have := @Expr.locs_subst e x v l; simp only [Expr.subst, Expr.locs]; grind
  | .freezing _ e, x, v, l => by
    have := @Expr.locs_subst e x v l; simp only [Expr.subst, Expr.locs]; grind
  | .freezeObj e, x, v, l => by
    have := @Expr.locs_subst e x v l; simp only [Expr.subst, Expr.locs]; grind

theorem Exprs.locs_subst : ∀ (es : Exprs) {x : String} {v : Expr} {l : Loc},
    l ∈ (es.subst x v).locs → l ∈ es.locs ∨ l ∈ v.locs
  | .nil, _, _, _ => by simp [Exprs.subst, Exprs.locs]
  | .cons e es, x, v, l => by
    have := @Expr.locs_subst e x v l; have := @Exprs.locs_subst es x v l
    simp only [Exprs.subst, Exprs.locs, List.mem_append]; grind

end

mutual

theorem Expr.freezes_subst : ∀ (e : Expr) {x : String} {v : Expr} {n : Loc},
    n ∈ (e.subst x v).freezes → n ∈ e.freezes ∨ n ∈ v.freezes
  | .var y, x, v, n => by
    simp only [Expr.subst]; split <;> simp [Expr.freezes]
  | .int _, _, _, _ => by simp [Expr.subst, Expr.freezes]
  | .bool _, _, _, _ => by simp [Expr.subst, Expr.freezes]
  | .lit _, _, _, _ => by simp [Expr.subst, Expr.freezes]
  | .exn _, _, _, _ => by simp [Expr.subst, Expr.freezes]
  | .loc _, _, _, _ => by simp [Expr.subst, Expr.freezes]
  | .bin _ a b, x, v, n => by
    have := @Expr.freezes_subst a x v n; have := @Expr.freezes_subst b x v n
    simp only [Expr.subst, Expr.freezes, List.mem_append]; grind
  | .ite c t e, x, v, n => by
    have := @Expr.freezes_subst c x v n; have := @Expr.freezes_subst t x v n
    have := @Expr.freezes_subst e x v n
    simp only [Expr.subst, Expr.freezes, List.mem_append]; grind
  | .lam y a b, x, v, n => by
    have := @Expr.freezes_subst b x v n
    simp only [Expr.subst]; split <;> simp only [Expr.freezes] <;> grind
  | .app f a, x, v, n => by
    have := @Expr.freezes_subst f x v n; have := @Expr.freezes_subst a x v n
    simp only [Expr.subst, Expr.freezes, List.mem_append]; grind
  | .letE y e b, x, v, n => by
    have := @Expr.freezes_subst e x v n; have := @Expr.freezes_subst b x v n
    simp only [Expr.subst, Expr.freezes, List.mem_append]; split <;> grind
  | .ref e, x, v, n => by
    have := @Expr.freezes_subst e x v n; simp only [Expr.subst, Expr.freezes]; grind
  | .deref e, x, v, n => by
    have := @Expr.freezes_subst e x v n; simp only [Expr.subst, Expr.freezes]; grind
  | .assign r e, x, v, n => by
    have := @Expr.freezes_subst r x v n; have := @Expr.freezes_subst e x v n
    simp only [Expr.subst, Expr.freezes, List.mem_append]; grind
  | .new _ _ args, x, v, n => by
    have := @Exprs.freezes_subst args x v n; simp only [Expr.subst, Expr.freezes]; grind
  | .get e _, x, v, n => by
    have := @Expr.freezes_subst e x v n; simp only [Expr.subst, Expr.freezes]; grind
  | .set e _ w, x, v, n => by
    have := @Expr.freezes_subst e x v n; have := @Expr.freezes_subst w x v n
    simp only [Expr.subst, Expr.freezes, List.mem_append]; grind
  | .throw e, x, v, n => by
    have := @Expr.freezes_subst e x v n; simp only [Expr.subst, Expr.freezes]; grind
  | .tryE b y h, x, v, n => by
    have := @Expr.freezes_subst b x v n; have := @Expr.freezes_subst h x v n
    simp only [Expr.subst, Expr.freezes, List.mem_append]; split <;> grind
  | .view e, x, v, n => by
    have := @Expr.freezes_subst e x v n; simp only [Expr.subst, Expr.freezes]; grind
  | .freeze e, x, v, n => by
    have := @Expr.freezes_subst e x v n; simp only [Expr.subst, Expr.freezes]; grind
  | .freezing _ e, x, v, n => by
    have := @Expr.freezes_subst e x v n
    simp only [Expr.subst, Expr.freezes, List.mem_cons]; grind
  | .freezeObj e, x, v, n => by
    have := @Expr.freezes_subst e x v n; simp only [Expr.subst, Expr.freezes]; grind

theorem Exprs.freezes_subst : ∀ (es : Exprs) {x : String} {v : Expr} {n : Loc},
    n ∈ (es.subst x v).freezes → n ∈ es.freezes ∨ n ∈ v.freezes
  | .nil, _, _, _ => by simp [Exprs.subst, Exprs.freezes]
  | .cons e es, x, v, n => by
    have := @Expr.freezes_subst e x v n; have := @Exprs.freezes_subst es x v n
    simp only [Exprs.subst, Exprs.freezes, List.mem_append]; grind

end

theorem freezes_nil_subst {b v : Expr} {x : String} (hb : b.freezes = []) (hv : v.freezes = []) :
    (b.subst x v).freezes = [] := by
  rw [List.eq_nil_iff_forall_not_mem]
  intro n hn
  rcases b.freezes_subst hn with h | h <;> simp_all

mutual

/-- Substituting a variable the context does not bind changes nothing. -/
theorem HasType.absent {W S Γ e t} {x : String} {v : Expr} :
    HasType CT W S Γ e t → Γ x = none → e.subst x v = e
  | .var (x := y) h, hx => by
    simp only [Expr.subst]; split
    · rename_i hyx; subst hyx; rw [hx] at h; cases h
    · rfl
  | .int, _ => rfl
  | .bool, _ => rfl
  | .long, _ => rfl
  | .double, _ => rfl
  | .str, _ => rfl
  | .exn, _ => rfl
  | .loc _ _, _ => rfl
  | .bin ha hb _, hx => by simp only [Expr.subst, ha.absent hx, hb.absent hx]
  | .ite hc ht he, hx => by simp only [Expr.subst, hc.absent hx, ht.absent hx, he.absent hx]
  | .lamMut (x := y) _ _ _ hb, hx => by
    simp only [Expr.subst]; split
    · rfl
    · rename_i hyx
      rw [hb.absent (by simp [Ctx.ext, Ne.symm hyx, Ctx.noMu, Ctx.only, hx])]
  | .lamConst (x := y) _ _ _ hb, hx => by
    simp only [Expr.subst]; split
    · rfl
    · rename_i hyx
      rw [hb.absent (by simp [Ctx.ext, Ne.symm hyx, Ctx.imm, Ctx.only, hx])]
  | .app hf ha, hx => by simp only [Expr.subst, hf.absent hx, ha.absent hx]
  | .letE (x := y) he hb, hx => by
    simp only [Expr.subst, he.absent hx]; split
    · rfl
    · rename_i hyx; rw [hb.absent (by simp [Ctx.ext, Ne.symm hyx, hx])]
  | .ref _ h, hx => by simp only [Expr.subst, h.absent hx]
  | .deref h, hx => by simp only [Expr.subst, h.absent hx]
  | .rderef h, hx => by simp only [Expr.subst, h.absent hx]
  | .assign hr hv, hx => by simp only [Expr.subst, hr.absent hx, hv.absent hx]
  | .new _ _ hts, hx => by simp only [Expr.subst, hts.absent hx]
  | .get h _ _, hx => by simp only [Expr.subst, h.absent hx]
  | .set h _ _ _ _ hv, hx => by simp only [Expr.subst, h.absent hx, hv.absent hx]
  | .throw h, hx => by simp only [Expr.subst, h.absent hx]
  | .tryE (x := y) hb hh, hx => by
    simp only [Expr.subst, hb.absent hx]; split
    · rfl
    · rename_i hyx; rw [hh.absent (by simp [Ctx.ext, Ne.symm hyx, hx])]
  | .view h _, hx => by simp only [Expr.subst, h.absent hx]
  | .freeze h, hx => by
    simp only [Expr.subst, (h 0).absent (Ctx.only_none _ hx)]
  | .freezing h _, hx => by simp only [Expr.subst, h.absent (Ctx.only_none _ hx)]
  | .freezeObj h _, hx => by simp only [Expr.subst, h.absent hx]

theorem HasTypes.absent {W S Γ es ts} {x : String} {v : Expr} :
    HasTypes CT W S Γ es ts → Γ x = none → es.subst x v = es
  | .nil, _ => rfl
  | .cons h hts, hx => by simp only [Exprs.subst, h.absent hx, hts.absent hx]

end

mutual

theorem HasType.subst {W S Γ e t} {Γ0 : Ctx} {x : String} {u : Ty} {v : Expr} :
    HasType CT W S Γ e t → Γ.Binds Γ0 x u → Value v → HasType CT W S .empty v u →
    HasType CT W S Γ0 (e.subst x v) t
  | .var (x := y) h, hb, _, hv => by
    simp only [Expr.subst]
    split
    · rename_i hyx; subst hyx; rw [hb.1] at h; cases h; exact hv.closed Γ0
    · rename_i hyx; exact .var (by rw [← hb.2 y hyx]; exact h)
  | .int, _, _, _ => .int
  | .bool, _, _, _ => .bool
  | .long, _, _, _ => .long
  | .double, _, _, _ => .double
  | .str, _, _, _ => .str
  | .exn, _, _, _ => .exn
  | .loc h hl, _, _, _ => .loc h hl
  | .bin ha hb' ho, hb, hval, hv => .bin (ha.subst hb hval hv) (hb'.subst hb hval hv) ho
  | .ite hc ht he, hb, hval, hv =>
    .ite (hc.subst hb hval hv) (ht.subst hb hval hv) (he.subst hb hval hv)
  | .lamMut (x := y) hq ha hf hbody, hb, hval, hv => by
    simp only [Expr.subst]
    split
    · rename_i hyx; subst hyx
      exact .lamMut hq ha hf (hbody.weakenCtx (hb.only_shadow _ _))
    · rename_i hyx
      cases hu : u.isMu
      · have hp : (fun t : Ty => !t.isMu) u = true := by simp [hu]
        exact .lamMut hq ha (freezes_nil_subst hf (hv.value_freezes hval))
          (hbody.subst ((hb.only (p := fun t : Ty => !t.isMu) hp).ext y _ hyx) hval
            (hv.regionFree hval hu))
      · have hp : (fun t : Ty => !t.isMu) u = false := by simp [hu]
        obtain ⟨hx, hsub⟩ := hb.only_drop (p := fun t : Ty => !t.isMu) hp
        rw [hbody.absent (by simp only [Ctx.ext, Ne.symm hyx, ite_false]; exact hx)]
        exact .lamMut hq ha hf (hbody.weakenCtx (hsub.ext _ _))
  | .lamConst (x := y) (b := b) ha hf hfz hbody, hb, hval, hv => by
    simp only [Expr.subst]
    split
    · rename_i hyx; subst hyx
      exact .lamConst ha hf hfz (hbody.weakenCtx (hb.only_shadow _ _))
    · rename_i hyx
      cases hu : u.isImm
      · obtain ⟨hx, hsub⟩ := hb.only_drop hu
        rw [hbody.absent (by simp only [Ctx.ext, Ne.symm hyx, ite_false]; exact hx)]
        exact .lamConst ha hf hfz (hbody.weakenCtx (hsub.ext _ _))
      · refine .lamConst ha (freezes_nil_subst hf (hv.value_freezes hval)) ?_
          (hbody.subst ((hb.only hu).ext y _ hyx) hval
            (hv.regionFree hval (Ty.Imm_not_mu_of_isImm hu)))
        intro l hl
        rcases b.locs_subst hl with h | h
        · exact hfz l h
        · exact imm_locs hval hv (Ty.Imm.of_isImm hu) l h
  | .app hf ha, hb, hval, hv => .app (hf.subst hb hval hv) (ha.subst hb hval hv)
  | .letE (x := y) he hbody, hb, hval, hv => by
    simp only [Expr.subst]
    split
    · rename_i hyx; subst hyx
      exact .letE (he.subst hb hval hv) (hbody.weakenCtx (hb.shadow _))
    · rename_i hyx
      exact .letE (he.subst hb hval hv) (hbody.subst (hb.ext y _ hyx) hval hv)
  | .ref hm h, hb, hval, hv => .ref hm (h.subst hb hval hv)
  | .deref h, hb, hval, hv => .deref (h.subst hb hval hv)
  | .rderef h, hb, hval, hv => .rderef (h.subst hb hval hv)
  | .assign hr hw, hb, hval, hv => .assign (hr.subst hb hval hv) (hw.subst hb hval hv)
  | .new hc hq hts, hb, hval, hv => .new hc hq (hts.subst hb hval hv)
  | .get h hc hf, hb, hval, hv => .get (h.subst hb hval hv) hc hf
  | .set h hq hc hf hm hw, hb, hval, hv =>
    .set (h.subst hb hval hv) hq hc hf hm (hw.subst hb hval hv)
  | .throw h, hb, hval, hv => .throw (h.subst hb hval hv)
  | .tryE (x := y) hbody hh, hb, hval, hv => by
    simp only [Expr.subst]
    split
    · rename_i hyx; subst hyx
      exact .tryE (hbody.subst hb hval hv) (hh.weakenCtx (hb.shadow _))
    · rename_i hyx
      exact .tryE (hbody.subst hb hval hv) (hh.subst (hb.ext y _ hyx) hval hv)
  | .view h hle, hb, hval, hv => .view (h.subst hb hval hv) hle
  | .freeze h, hb, hval, hv => by
    simp only [Expr.subst]
    cases hu : u.isMu
    · have hp : (fun t : Ty => !t.isMu) u = true := by simp [hu]
      exact .freeze (fun n =>
        (h n).subst (hb.only (p := fun t : Ty => !t.isMu) hp) hval (hv.regionFree hval hu))
    · have hp : (fun t : Ty => !t.isMu) u = false := by simp [hu]
      obtain ⟨hx, hsub⟩ := hb.only_drop (p := fun t : Ty => !t.isMu) hp
      rw [(h 0).absent hx]
      exact .freeze (fun n => (h n).weakenCtx hsub)
  | .freezing h hn, hb, hval, hv => by
    simp only [Expr.subst]
    cases hu : u.isMu
    · have hp : (fun t : Ty => !t.isMu) u = true := by simp [hu]
      exact .freezing
        (h.subst (hb.only (p := fun t : Ty => !t.isMu) hp) hval (hv.regionFree hval hu)) hn
    · have hp : (fun t : Ty => !t.isMu) u = false := by simp [hu]
      obtain ⟨hx, hsub⟩ := hb.only_drop (p := fun t : Ty => !t.isMu) hp
      rw [h.absent hx]
      exact .freezing (h.weakenCtx hsub) hn
  | .freezeObj h hc, hb, hval, hv => .freezeObj (h.subst hb hval hv) hc

theorem HasTypes.subst {W S Γ es ts} {Γ0 : Ctx} {x : String} {u : Ty} {v : Expr} :
    HasTypes CT W S Γ es ts → Γ.Binds Γ0 x u → Value v → HasType CT W S .empty v u →
    HasTypes CT W S Γ0 (es.subst x v) ts
  | .nil, _, _, _ => .nil
  | .cons h hts, hb, hval, hv => .cons (h.subst hb hval hv) (hts.subst hb hval hv)

end

/-- The substitution lemma for a binder: `S; x : U ⊢ e : T` and `S ⊢ v : U` give
`S ⊢ [x := v] e : T`. -/
theorem HasType.substTop {W S e t x u v} (he : HasType CT W S (Ctx.empty.ext x u) e t)
    (hval : Value v) (hv : HasType CT W S .empty v u) : HasType CT W S .empty (e.subst x v) t :=
  he.subst ⟨by simp [Ctx.ext], fun y hy => by simp [Ctx.ext, hy]⟩ hval hv

end BabbleFormal.Featherweight
