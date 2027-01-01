/-
  BabbleFormal.TypeAlgebra
  The core of `TypeAlgebra`'s subtyping (`BIP046-I1`): `any`, `null` and unions, scalars bounded to
  intervals (`BIP047-I6`), enums (`BIP056`), and tuples whose rows may contain a variadic pack
  (`BIP059`), with the operations flow typing uses (`narrowTarget` for `is` and `subtractType` for
  `else` and exhaustive matches).

  `Sub` has one rule for each test of `SubtypingDerivation.step` in this fragment, and no
  transitivity rule: that it is transitive is a theorem. A type denotes the set of its values, and
  subtyping, narrowing and subtraction are proven sound for it. Generic types and callables are in
  `TypeVariance.lean`, element capabilities in `Capability.lean`.
-/
namespace BabbleFormal.TypeAlgebra

/-! ### Intervals (`IntBounds`) -/

abbrev Bounds := List (Int × Int)

def Bounds.Mem (bs : Bounds) (n : Int) : Prop := ∃ i ∈ bs, i.1 ≤ n ∧ n ≤ i.2

/-- `IntBounds.isSubsetOf`, on intervals with gaps between them. -/
def Bounds.subset (a b : Bounds) : Bool :=
  a.all fun i => b.any fun j => decide (j.1 ≤ i.1) && decide (i.2 ≤ j.2)

theorem Bounds.subset_iff {a b : Bounds} :
    a.subset b = true ↔ ∀ i ∈ a, ∃ j ∈ b, j.1 ≤ i.1 ∧ i.2 ≤ j.2 := by
  simp [subset]

theorem Bounds.subset_refl (a : Bounds) : a.subset a = true :=
  subset_iff.2 fun i hi => ⟨i, hi, Int.le_refl _, Int.le_refl _⟩

theorem Bounds.subset_trans {a b c : Bounds} (h₁ : a.subset b = true) (h₂ : b.subset c = true) :
    a.subset c = true := by
  refine subset_iff.2 fun i hi => ?_
  obtain ⟨j, hj, h, h'⟩ := subset_iff.1 h₁ i hi
  obtain ⟨k, hk, g, g'⟩ := subset_iff.1 h₂ j hj
  exact ⟨k, hk, Int.le_trans g h, Int.le_trans h' g'⟩

theorem Bounds.subset_sound {a b : Bounds} (h : a.subset b = true) {n : Int} (hn : a.Mem n) :
    b.Mem n := by
  obtain ⟨i, hi, h₁, h₂⟩ := hn
  obtain ⟨j, hj, g₁, g₂⟩ := subset_iff.1 h i hi
  exact ⟨j, hj, Int.le_trans g₁ h₁, Int.le_trans h₂ g₂⟩

/-- `IntBounds.meet`. -/
def Bounds.meet (a b : Bounds) : Bounds :=
  a.flatMap fun i => b.map fun j => (max i.1 j.1, min i.2 j.2)

theorem Bounds.mem_meet {a b : Bounds} {n : Int} : (a.meet b).Mem n ↔ a.Mem n ∧ b.Mem n := by
  constructor
  · rintro ⟨_, hk, h₁, h₂⟩
    obtain ⟨i, hi, hk⟩ := List.mem_flatMap.1 hk
    obtain ⟨j, hj, rfl⟩ := List.mem_map.1 hk
    dsimp only at h₁ h₂
    exact ⟨⟨i, hi, by omega, by omega⟩, ⟨j, hj, by omega, by omega⟩⟩
  · rintro ⟨⟨i, hi, h₁, h₂⟩, ⟨j, hj, g₁, g₂⟩⟩
    exact ⟨_, List.mem_flatMap.2 ⟨i, hi, List.mem_map.2 ⟨j, hj, rfl⟩⟩, by dsimp only; omega,
      by dsimp only; omega⟩

/-- `IntBounds.excludingRange`. -/
def Bounds.excluding (a : Bounds) (r : Int × Int) : Bounds :=
  a.flatMap fun i => [(i.1, min i.2 (r.1 - 1)), (max i.1 (r.2 + 1), i.2)]

theorem Bounds.mem_excluding {a : Bounds} {r : Int × Int} {n : Int} (h : a.Mem n)
    (hr : ¬ (r.1 ≤ n ∧ n ≤ r.2)) : (a.excluding r).Mem n := by
  obtain ⟨i, hi, h₁, h₂⟩ := h
  by_cases hlt : n < r.1
  · exact ⟨_, List.mem_flatMap.2 ⟨i, hi, List.mem_cons_self⟩, h₁, by dsimp only; omega⟩
  · exact ⟨_, List.mem_flatMap.2 ⟨i, hi, List.mem_cons_of_mem _ List.mem_cons_self⟩,
      by dsimp only; omega, h₂⟩

theorem Bounds.mem_excludingAll {n : Int} : ∀ (b a : Bounds), a.Mem n → ¬ b.Mem n →
    (b.foldl excluding a).Mem n
  | [], _, h, _ => h
  | r :: b, _, h, hb => mem_excludingAll b _
      (mem_excluding h fun hr => hb ⟨r, List.mem_cons_self, hr⟩)
      fun ⟨i, hi, hn⟩ => hb ⟨i, List.mem_cons_of_mem _ hi, hn⟩

/-! ### Types and values -/

/-- `nil`, `cons` and `pack` are the rows of a tuple: `tuple of (int, A...)` is
`.cons .int (.pack A .nil)`. -/
inductive Ty where
  | any | nothing | null
  | int
  /-- `int(0..9, 20)` -/
  | intIn (bs : Bounds)
  /-- another type with no subtype of its own, such as `string` -/
  | simple (k : Nat)
  | enum (e : Nat)
  /-- one constant of an enum -/
  | case (e c : Nat)
  | union (a b : Ty)
  | nil
  | cons (t r : Ty)
  | pack (p : Nat) (r : Ty)
  deriving DecidableEq

inductive Val where
  | null
  | int (n : Int)
  | simple (k id : Nat)
  | enum (e c : Nat)
  | tuple (vs : List Val)

/-- The bounds of `int` itself (`Type.effectiveIntBounds`). -/
def intBounds : Bounds := [(-2147483648, 2147483647)]

/-- The values of a type, for enums with `cases e` constants and packs that stand for the rows in
`ρ p`. -/
def Den (cases : Nat → Nat) (ρ : Nat → List Val → Prop) : Ty → Val → Prop
  | .any, v => v ≠ .null
  | .nothing, _ => False
  | .null, v => v = .null
  | .int, v => ∃ n, v = .int n ∧ intBounds.Mem n
  | .intIn bs, v => ∃ n, v = .int n ∧ intBounds.Mem n ∧ bs.Mem n
  | .simple k, v => ∃ i, v = .simple k i
  | .enum e, v => ∃ c, v = .enum e c ∧ c < cases e
  | .case e c, v => v = .enum e c ∧ c < cases e
  | .union a b, v => Den cases ρ a v ∨ Den cases ρ b v
  | .nil, v => v = .tuple []
  | .cons t r, v => ∃ u vs, v = .tuple (u :: vs) ∧ Den cases ρ t u ∧ Den cases ρ r (.tuple vs)
  | .pack p r, v => ∃ us vs, v = .tuple (us ++ vs) ∧ ρ p us ∧ Den cases ρ r (.tuple vs)

/-! ### Subtyping -/

/-- Every type but a union. -/
def Ty.Atom : Ty → Prop
  | .union .. => False
  | _ => True

/-- `SubtypingDerivation.step` in `SUBTYPE` mode, where `int` does not widen to `double`. `null` is
only below the unions that contain it. -/
inductive Sub : Ty → Ty → Prop where
  | refl : Sub a a
  | nothing : Sub .nothing b
  | unionL : Sub a c → Sub b c → Sub (.union a b) c
  | unionR₁ : Sub a b → Sub a (.union b c)
  | unionR₂ : Sub a c → Sub a (.union b c)
  | any : a.Atom → a ≠ .null → Sub a .any
  | intBase : Sub (.intIn bs) .int
  | intIn : Bounds.subset a b = true → Sub (.intIn a) (.intIn b)
  | case : Sub (.case e c) (.enum e)
  | cons : Sub t t' → Sub r r' → Sub (.cons t r) (.cons t' r')
  | pack : Sub r r' → Sub (.pack p r) (.pack p r')

/-- A union is below a type only when its members are. -/
theorem Sub.of_union {u c : Ty} (h : Sub u c) : ∀ {a b}, u = .union a b → Sub a c ∧ Sub b c := by
  induction h with
  | refl => rintro _ _ rfl; exact ⟨.unionR₁ .refl, .unionR₂ .refl⟩
  | unionL h₁ h₂ => rintro _ _ he; cases he; exact ⟨h₁, h₂⟩
  | unionR₁ _ ih => intro _ _ he; exact ⟨.unionR₁ (ih he).1, .unionR₁ (ih he).2⟩
  | unionR₂ _ ih => intro _ _ he; exact ⟨.unionR₂ (ih he).1, .unionR₂ (ih he).2⟩
  | any ha => rintro _ _ rfl; exact ha.elim
  | _ => intro _ _ he; cases he

theorem Sub.of_any {u c : Ty} (h : Sub u c) (hu : u = .any) {a : Ty} (ha : a.Atom)
    (hn : a ≠ .null) : Sub a c := by
  induction h with
  | refl => subst hu; exact .any ha hn
  | unionR₁ _ ih => exact .unionR₁ (ih hu)
  | unionR₂ _ ih => exact .unionR₂ (ih hu)
  | any => exact .any ha hn
  | _ => cases hu

theorem Sub.of_int {u c : Ty} (h : Sub u c) (hu : u = .int) {bs : Bounds} :
    Sub (.intIn bs) c := by
  induction h with
  | refl => subst hu; exact .intBase
  | unionR₁ _ ih => exact .unionR₁ (ih hu)
  | unionR₂ _ ih => exact .unionR₂ (ih hu)
  | any => exact .any trivial (by simp)
  | _ => cases hu

theorem Sub.of_intIn {u c : Ty} (h : Sub u c) {a b : Bounds} (hu : u = .intIn b)
    (hs : a.subset b = true) : Sub (.intIn a) c := by
  induction h with
  | refl => subst hu; exact .intIn hs
  | unionR₁ _ ih => exact .unionR₁ (ih hu)
  | unionR₂ _ ih => exact .unionR₂ (ih hu)
  | any => exact .any trivial (by simp)
  | intBase => exact .intBase
  | intIn h => cases hu; exact .intIn (Bounds.subset_trans hs h)
  | _ => cases hu

theorem Sub.of_enum {u c : Ty} (h : Sub u c) {e k : Nat} (hu : u = .enum e) :
    Sub (.case e k) c := by
  induction h with
  | refl => subst hu; exact .case
  | unionR₁ _ ih => exact .unionR₁ (ih hu)
  | unionR₂ _ ih => exact .unionR₂ (ih hu)
  | any => exact .any trivial (by simp)
  | _ => cases hu

theorem Sub.of_cons {u c t t' r r' : Ty} (h : Sub u c) (hu : u = .cons t' r')
    (ht : ∀ {x}, Sub t' x → Sub t x) (hr : ∀ {x}, Sub r' x → Sub r x) : Sub (.cons t r) c := by
  induction h with
  | refl => subst hu; exact .cons (ht .refl) (hr .refl)
  | unionR₁ _ ih => exact .unionR₁ (ih hu)
  | unionR₂ _ ih => exact .unionR₂ (ih hu)
  | any => exact .any trivial (by simp)
  | cons h₁ h₂ => cases hu; exact .cons (ht h₁) (hr h₂)
  | _ => cases hu

theorem Sub.of_pack {u c r r' : Ty} {p : Nat} (h : Sub u c) (hu : u = .pack p r')
    (hr : ∀ {x}, Sub r' x → Sub r x) : Sub (.pack p r) c := by
  induction h with
  | refl => subst hu; exact .pack (hr .refl)
  | unionR₁ _ ih => exact .unionR₁ (ih hu)
  | unionR₂ _ ih => exact .unionR₂ (ih hu)
  | any => exact .any trivial (by simp)
  | pack h => cases hu; exact .pack (hr h)
  | _ => cases hu

/-- **Subtyping is transitive**, though the checker has no rule for it. -/
theorem Sub.trans {a b : Ty} (h : Sub a b) : ∀ {c}, Sub b c → Sub a c := by
  induction h with
  | refl => exact id
  | nothing => exact fun _ => .nothing
  | unionL _ _ h₁ h₂ => exact fun h => .unionL (h₁ h) (h₂ h)
  | unionR₁ _ ih => exact fun h => ih (h.of_union rfl).1
  | unionR₂ _ ih => exact fun h => ih (h.of_union rfl).2
  | any ha hn => exact fun h => h.of_any rfl ha hn
  | intBase => exact fun h => h.of_int rfl
  | intIn hs => exact fun h => h.of_intIn rfl hs
  | case => exact fun h => h.of_enum rfl
  | cons _ _ h₁ h₂ => exact fun h => h.of_cons rfl h₁ h₂
  | pack _ ih => exact fun h => h.of_pack rfl ih

variable {cases : Nat → Nat} {ρ : Nat → List Val → Prop}

theorem Den.ne_null : ∀ {a : Ty} {v : Val}, a.Atom → a ≠ .null → Den cases ρ a v → v ≠ .null := by
  intro a v ha hn h
  cases a with
  | union => exact ha.elim
  | null => exact absurd rfl hn
  | any => exact h
  | nothing => exact h.elim
  | nil => cases h; simp
  | case => cases h.1; simp
  | _ => first
    | (obtain ⟨_, rfl, _⟩ := h; simp)
    | (obtain ⟨_, rfl⟩ := h; simp)
    | (obtain ⟨_, _, rfl, _⟩ := h; simp)

/-- **Subtyping is sound**: each value of the subtype is a value of the supertype. -/
theorem Sub.sound {a b : Ty} (h : Sub a b) : ∀ {v}, Den cases ρ a v → Den cases ρ b v := by
  induction h with
  | refl => exact id
  | nothing => exact False.elim
  | unionL _ _ h₁ h₂ => exact fun h => h.elim h₁ h₂
  | unionR₁ _ ih => exact fun h => .inl (ih h)
  | unionR₂ _ ih => exact fun h => .inr (ih h)
  | any ha hn => exact fun h => Den.ne_null ha hn h
  | intBase => exact fun ⟨n, h, hi, _⟩ => ⟨n, h, hi⟩
  | intIn hs => exact fun ⟨n, h, hi, hb⟩ => ⟨n, h, hi, Bounds.subset_sound hs hb⟩
  | case => exact fun ⟨h, hc⟩ => ⟨_, h, hc⟩
  | cons _ _ h₁ h₂ => exact fun ⟨u, vs, h, ht, hr⟩ => ⟨u, vs, h, h₁ ht, h₂ hr⟩
  | pack _ ih => exact fun ⟨us, vs, h, hp, hr⟩ => ⟨us, vs, h, hp, ih hr⟩

/-- Mutual subtypes have the same values. -/
theorem Sub.antisymm {a b : Ty} (h₁ : Sub a b) (h₂ : Sub b a) (v : Val) :
    Den cases ρ a v ↔ Den cases ρ b v :=
  ⟨h₁.sound, h₂.sound⟩

/-! ### Tuples and packs -/

/-- Whether a type is a tuple row. -/
inductive Row : Ty → Prop where
  | nil : Row .nil
  | cons : Row r → Row (.cons t r)
  | pack : Row r → Row (.pack p r)

/-- The elements of one row, then those of another. -/
def Ty.append : Ty → Ty → Ty
  | .cons t r, s => .cons t (r.append s)
  | .pack p r, s => .pack p (r.append s)
  | _, s => s

/-- `TuplePackAlgebra.substituteTuple`: a pack bound to a row is replaced by its elements, so a
tuple type never nests a spread row. -/
def Ty.expand (σ : Nat → Ty) : Ty → Ty
  | .cons t r => .cons (t.expand σ) (r.expand σ)
  | .pack p r => (σ p).append (r.expand σ)
  | .union a b => .union (a.expand σ) (b.expand σ)
  | t => t

theorem Row.append {r s : Ty} (hr : Row r) (hs : Row s) : Row (r.append s) := by
  induction hr with
  | nil => exact hs
  | cons _ ih => exact .cons ih
  | pack _ ih => exact .pack ih

/-- Expansion yields a row again. -/
theorem Row.expand {σ : Nat → Ty} (hσ : ∀ p, Row (σ p)) {r : Ty} (hr : Row r) :
    Row (r.expand σ) := by
  induction hr with
  | nil => exact .nil
  | cons _ ih => exact .cons ih
  | pack _ ih => exact (hσ _).append ih

theorem append_nil {r : Ty} (hr : Row r) : r.append .nil = r := by
  induction hr with
  | nil => rfl
  | cons _ ih => simp [Ty.append, ih]
  | pack _ ih => simp [Ty.append, ih]

theorem append_assoc {r s t : Ty} (hr : Row r) :
    (r.append s).append t = r.append (s.append t) := by
  induction hr with
  | nil => rfl
  | cons _ ih => simp [Ty.append, ih]
  | pack _ ih => simp [Ty.append, ih]

/-- The values of a row are tuples. -/
theorem Row.tuple {r : Ty} (hr : Row r) {v : Val} (h : Den cases ρ r v) : ∃ vs, v = .tuple vs := by
  cases hr with
  | nil => exact ⟨_, h⟩
  | cons => obtain ⟨_, _, h, _⟩ := h; exact ⟨_, h⟩
  | pack => obtain ⟨_, _, h, _⟩ := h; exact ⟨_, h⟩

theorem den_append {r s : Ty} (hr : Row r) {ws : List Val} :
    Den cases ρ (r.append s) (.tuple ws) ↔
      ∃ us vs, ws = us ++ vs ∧ Den cases ρ r (.tuple us) ∧ Den cases ρ s (.tuple vs) := by
  induction hr generalizing ws with
  | nil =>
    refine ⟨fun h => ⟨[], ws, rfl, rfl, h⟩, ?_⟩
    rintro ⟨us, vs, rfl, hu, hv⟩
    cases hu
    exact hv
  | cons _ ih =>
    constructor
    · rintro ⟨u, vs, h, ht, hr⟩
      cases h
      obtain ⟨us, vs, rfl, hu, hv⟩ := ih.1 hr
      exact ⟨u :: us, vs, rfl, ⟨u, us, rfl, ht, hu⟩, hv⟩
    · rintro ⟨_, vs, rfl, ⟨u, us, h, ht, hu⟩, hv⟩
      cases h
      exact ⟨u, us ++ vs, rfl, ht, ih.2 ⟨us, vs, rfl, hu, hv⟩⟩
  | pack _ ih =>
    constructor
    · rintro ⟨ps, _, h, hp, hr⟩
      cases h
      obtain ⟨us, vs, rfl, hu, hv⟩ := ih.1 hr
      exact ⟨ps ++ us, vs, (List.append_assoc ..).symm, ⟨ps, us, rfl, hp, hu⟩, hv⟩
    · rintro ⟨_, vs, rfl, ⟨ps, us, h, hp, hu⟩, hv⟩
      cases h
      exact ⟨ps, us ++ vs, by rw [List.append_assoc], hp, ih.2 ⟨us, vs, rfl, hu, hv⟩⟩

/-- Every `pack` and `cons` of a type ends in a row. -/
def Ty.WF : Ty → Prop
  | .cons t r => t.WF ∧ r.WF ∧ Row r
  | .pack _ r => r.WF ∧ Row r
  | .union a b => a.WF ∧ b.WF
  | _ => True

/-- **Pack expansion is exact**: a type whose packs are replaced by rows has the values of the
type when each pack stands for the values of its row. -/
theorem den_expand {σ : Nat → Ty} (hσ : ∀ p, Row (σ p)) : ∀ (t : Ty), t.WF → ∀ (v : Val),
    Den cases ρ (t.expand σ) v ↔ Den cases (fun p vs => Den cases ρ (σ p) (.tuple vs)) t v
  | .cons t r, h, v => by
    simp only [Ty.expand, Den, den_expand hσ t h.1, den_expand hσ r h.2.1]
  | .pack p r, h, v => by
    have hr := Row.expand hσ h.2
    constructor
    · intro hv
      obtain ⟨ws, rfl⟩ := ((hσ p).append hr).tuple hv
      obtain ⟨us, vs, rfl, hu, hv⟩ := (den_append (hσ p)).1 hv
      exact ⟨us, vs, rfl, hu, (den_expand hσ r h.1 _).1 hv⟩
    · rintro ⟨us, vs, rfl, hu, hv⟩
      exact (den_append (hσ p)).2 ⟨us, vs, rfl, hu, (den_expand hσ r h.1 _).2 hv⟩
  | .union a b, h, v => by
    simp only [Ty.expand, Den, den_expand hσ a h.1, den_expand hσ b h.2]
  | .any, _, _ | .nothing, _, _ | .null, _, _ | .int, _, _ | .intIn _, _, _ | .simple _, _, _
  | .enum _, _, _ | .case _ _, _, _ | .nil, _, _ => Iff.rfl

theorem Sub.append {r r' s s' : Ty} (hr : Row r) (h : Sub r r') (hr' : Row r') (hs : Sub s s') :
    Sub (r.append s) (r'.append s') := by
  induction h with
  | refl =>
    clear hr'
    induction hr with
    | nil => exact hs
    | cons _ ih => exact .cons .refl ih
    | pack _ ih => exact .pack ih
  | cons ht _ _ ih =>
    cases hr with | cons hr => cases hr' with | cons hr' => exact .cons ht (ih hr hr')
  | pack _ ih =>
    cases hr with | pack hr => cases hr' with | pack hr' => exact .pack (ih hr hr')
  | nothing => cases hr
  | unionL => cases hr
  | _ => cases hr'

/-- A row without packs, unchanged by `σ`. -/
inductive Fixed (σ : Nat → Ty) : Ty → Prop where
  | nil : Fixed σ .nil
  | cons : t.expand σ = t → Fixed σ r → Fixed σ (.cons t r)

theorem Fixed.expand {σ : Nat → Ty} {r : Ty} (h : Fixed σ r) : r.expand σ = r := by
  induction h with
  | nil => rfl
  | cons ht _ ih => simp [Ty.expand, ht, ih]

theorem Fixed.row {σ : Nat → Ty} {r : Ty} (h : Fixed σ r) : Row r := by
  induction h with
  | nil => exact .nil
  | cons _ _ ih => exact .cons ih

/-- **Solving a pack** (`TuplePackAlgebra.relateConcreteAndSingleSpread`): when a tuple's first and
last elements fit those around a pack, binding the pack to the elements between makes the tuple a
subtype. -/
theorem pack_solution {σ : Nat → Ty} {p : Nat} {pre mid suf pre' suf' : Ty} (h₁ : Row pre)
    (hm : Row mid) (hp : Fixed σ pre') (hs : Fixed σ suf') (hpre : Sub pre pre')
    (hsuf : Sub suf suf') (hσ : σ p = mid) :
    Sub (pre.append (mid.append suf)) ((pre'.append (.pack p suf')).expand σ) := by
  have hexpand : (pre'.append (.pack p suf')).expand σ = pre'.append (mid.append suf') := by
    clear hpre
    induction hp with
    | nil => simp [Ty.append, Ty.expand, hσ, hs.expand]
    | cons ht _ ih => simp [Ty.append, Ty.expand, ih, ht]
  rw [hexpand]
  exact hpre.append h₁ hp.row (Sub.append hm .refl hm hsuf)

/-! ### Flow typing -/

/-- `Type.union` of a list. -/
def unionAll : List Ty → Ty
  | [] => .nothing
  | t :: ts => .union t (unionAll ts)

theorem den_unionAll {v : Val} : ∀ {ts : List Ty},
    Den cases ρ (unionAll ts) v ↔ ∃ t ∈ ts, Den cases ρ t v
  | [] => by simp [unionAll, Den]
  | t :: ts => by simp [unionAll, Den, den_unionAll (ts := ts)]

/-- `TypeAlgebra.alternatives`. -/
def Ty.alts : Ty → List Ty
  | .union a b => a.alts ++ b.alts
  | t => [t]

theorem den_alts {v : Val} : ∀ {t : Ty}, Den cases ρ t v ↔ ∃ m ∈ t.alts, Den cases ρ m v
  | .union a b => by
    simp only [Den, Ty.alts, List.mem_append, den_alts (t := a), den_alts (t := b)]
    constructor
    · rintro (⟨m, h, hv⟩ | ⟨m, h, hv⟩)
      · exact ⟨m, .inl h, hv⟩
      · exact ⟨m, .inr h, hv⟩
    · rintro ⟨m, h | h, hv⟩
      · exact .inl ⟨m, h, hv⟩
      · exact .inr ⟨m, h, hv⟩
  | .any | .nothing | .null | .int | .intIn _ | .simple _ | .enum _ | .case _ _ | .nil
  | .cons _ _ | .pack _ _ => by simp [Ty.alts]

theorem union_not_alt {a b : Ty} : ∀ {t : Ty}, .union a b ∉ t.alts
  | .union x y => by simp [Ty.alts, union_not_alt (t := x), union_not_alt (t := y)]
  | .any | .nothing | .null | .int | .intIn _ | .simple _ | .enum _ | .case _ _ | .nil
  | .cons _ _ | .pack _ _ => by simp [Ty.alts]

/-- `Type.effectiveIntBounds`. -/
def Ty.bounds : Ty → Option Bounds
  | .int => some intBounds
  | .intIn bs => some bs
  | _ => none

theorem den_bounds {t : Ty} {bs : Bounds} (h : t.bounds = some bs) {v : Val} :
    Den cases ρ t v ↔ ∃ n, v = .int n ∧ intBounds.Mem n ∧ bs.Mem n := by
  cases t <;> simp only [Ty.bounds, Option.some.injEq, reduceCtorEq] at h
  · subst h; simp [Den]
  · subst h; rfl

open Classical in
/-- One member of `BoundedScalarAlgebra.subtractType`: dropped when the target covers it, an enum
split into its constants, an integer cut by the target's bounds, and otherwise kept whole. -/
noncomputable def subtractAtom (cases : Nat → Nat) (target m : Ty) : List Ty :=
  if Sub m target then []
  else match m with
    | .enum e => ((List.range (cases e)).map (.case e)).filter fun c => ¬ Sub c target
    | m => match m.bounds with
      | some bs => [.intIn ((target.alts.filterMap Ty.bounds).foldl (List.foldl Bounds.excluding) bs)]
      | none => [m]

noncomputable def subtract (cases : Nat → Nat) (cur target : Ty) : Ty :=
  unionAll (cur.alts.flatMap (subtractAtom cases target))

theorem mem_excludingEach {n : Int} : ∀ (bss : List Bounds) (a : Bounds), a.Mem n →
    (∀ b ∈ bss, ¬ b.Mem n) → (bss.foldl (List.foldl Bounds.excluding) a).Mem n
  | [], _, h, _ => h
  | b :: bss, a, h, hb => mem_excludingEach bss _
      (Bounds.mem_excludingAll b a h (hb b List.mem_cons_self))
      fun b' h' => hb b' (List.mem_cons_of_mem _ h')

open Classical in
/-- **Subtraction is sound**: where `x is T` failed, `x` still has the subtracted type. -/
theorem subtract_sound {cur target : Ty} {v : Val} (h : Den cases ρ cur v)
    (hn : ¬ Den cases ρ target v) : Den cases ρ (subtract cases cur target) v := by
  obtain ⟨m, hm, hv⟩ := den_alts.1 h
  refine den_unionAll.2 ?_
  suffices ∃ t ∈ subtractAtom cases target m, Den cases ρ t v by
    obtain ⟨t, ht, hv⟩ := this
    exact ⟨t, List.mem_flatMap.2 ⟨m, hm, ht⟩, hv⟩
  have hsub : ¬ Sub m target := fun hs => hn (hs.sound hv)
  have hint : ∀ bs, m.bounds = some bs → Den cases ρ
      (.intIn ((target.alts.filterMap Ty.bounds).foldl (List.foldl Bounds.excluding) bs)) v := by
    intro bs hbs
    obtain ⟨n, rfl, hi, hb⟩ := (den_bounds hbs).1 hv
    refine ⟨n, rfl, hi, mem_excludingEach _ _ hb fun b hbm hbn => hn ?_⟩
    obtain ⟨t, ht, htb⟩ := List.mem_filterMap.1 hbm
    exact den_alts.2 ⟨t, ht, (den_bounds htb).2 ⟨n, rfl, hi, hbn⟩⟩
  cases m with
  | enum e =>
    obtain ⟨c, rfl, hc⟩ := hv
    refine ⟨.case e c, ?_, rfl, hc⟩
    simp only [subtractAtom, hsub, ite_false]
    refine List.mem_filter.2 ⟨List.mem_map.2 ⟨c, List.mem_range.2 hc, rfl⟩, ?_⟩
    exact (decide_eq_true_iff ..).2 fun hs => hn (hs.sound ⟨rfl, hc⟩)
  | int => exact ⟨_, by simp [subtractAtom, hsub, Ty.bounds], hint _ rfl⟩
  | intIn bs => exact ⟨_, by simp [subtractAtom, hsub, Ty.bounds], hint _ rfl⟩
  | _ => exact ⟨_, by simp [subtractAtom, hsub, Ty.bounds], hv⟩

/-- **Exhaustive matches are exhaustive**: when nothing is left of a type, every value has one of
the types subtracted from it. -/
theorem exhaustive {cur target : Ty} (h : subtract cases cur target = .nothing) {v : Val}
    (hv : Den cases ρ cur v) : Den cases ρ target v := by
  refine Classical.byContradiction fun hn => ?_
  have := subtract_sound hv hn
  rw [h] at this
  exact this

open Classical in
/-- One member of `BoundedScalarAlgebra.narrowTarget`: kept when the target covers it, an integer
met with each of the target's bounds, and otherwise replaced by the target. -/
noncomputable def narrowAtom (target m : Ty) : List Ty :=
  if Sub m target then [m]
  else match m.bounds with
    | some bs => target.alts.flatMap fun t =>
      match t.bounds with
      | some bt => [.intIn (bs.meet bt)]
      | none => if Sub .int t then [m] else []
    | none => [target]

noncomputable def narrow (cur target : Ty) : Ty := unionAll (cur.alts.flatMap (narrowAtom target))

/-- **Narrowing is sound**: where `x is T` held, `x` has the narrowed type. -/
theorem narrow_sound {cur target : Ty} {v : Val} (h : Den cases ρ cur v)
    (ht : Den cases ρ target v) : Den cases ρ (narrow cur target) v := by
  obtain ⟨m, hm, hv⟩ := den_alts.1 h
  refine den_unionAll.2 ?_
  suffices ∃ t ∈ narrowAtom target m, Den cases ρ t v by
    obtain ⟨t, ht, hv⟩ := this
    exact ⟨t, List.mem_flatMap.2 ⟨m, hm, ht⟩, hv⟩
  unfold narrowAtom
  split
  · exact ⟨m, List.mem_singleton.2 rfl, hv⟩
  · split
    · next bs hbs =>
      obtain ⟨n, rfl, hi, hb⟩ := (den_bounds hbs).1 hv
      obtain ⟨t, hta, htv⟩ := den_alts.1 ht
      cases hbt : t.bounds with
      | some bt =>
        refine ⟨.intIn (bs.meet bt), List.mem_flatMap.2 ⟨t, hta, by simp [hbt]⟩, n, rfl, hi, ?_⟩
        obtain ⟨n', hn', _, hb'⟩ := (den_bounds hbt).1 htv
        cases hn'
        exact Bounds.mem_meet.2 ⟨hb, hb'⟩
      | none =>
        -- The only member of the target left that has integers is `any`.
        have hs : Sub .int t := by
          cases t with
          | any => exact .any trivial (by simp)
          | union a b => exact absurd hta union_not_alt
          | int => simp [Ty.bounds] at hbt
          | intIn => simp [Ty.bounds] at hbt
          | _ => simp [Den] at htv
        exact ⟨m, List.mem_flatMap.2 ⟨t, hta, by simp [hbt, hs]⟩, hv⟩
    · exact ⟨target, List.mem_singleton.2 rfl, ht⟩

/-- `BoundedScalarAlgebra.joinBoundedScalars`: joining two bounded integers keeps both. -/
theorem join_bounds (a b : Bounds) :
    Sub (.intIn a) (.intIn (a ++ b)) ∧ Sub (.intIn b) (.intIn (a ++ b)) :=
  ⟨.intIn (Bounds.subset_iff.2 fun i hi =>
      ⟨i, List.mem_append_left _ hi, Int.le_refl _, Int.le_refl _⟩),
    .intIn (Bounds.subset_iff.2 fun i hi =>
      ⟨i, List.mem_append_right _ hi, Int.le_refl _, Int.le_refl _⟩)⟩

end BabbleFormal.TypeAlgebra
