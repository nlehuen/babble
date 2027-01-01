/-
  BabbleFormal.TypeVariance
  Covariance of generic types (`BIP046-I1`, `BIP011-D8`): a model of `TypeVariance`, which decides
  when `G of Cat` may stand for `G of Animal`, and the proof that whatever it accepts is sound:
  every member reachable through the wider type has, at the narrower one, a subtype of the type the
  program sees.

  A reference sees an object read-only (`const borrowed`) or not, and may replace a mutable
  container only when it is read-only. The proof needs two conditions that the Java checker did not
  have: a class seen read-only can still hand out a mutable value of its parameter (`exposes`), and
  a `mut` record hands out its `mut` fields (`Member.Reachable`).
-/
namespace BabbleFormal.TypeVariance

/-- Types, over the type parameters `var v` of a declaration. A callable says whether its parameter
and its result are `mut`; `seq` is a mutable container (`list`, `array`, `map`). -/
inductive Ty where
  | base (n : Nat)
  | var (v : Nat)
  | inst (G : Nat) (args : Nat → Ty)
  | fn (pmut : Bool) (p : Ty) (rmut : Bool) (r : Ty)
  | seq (e : Ty)
  | union (a b : Ty)

def Ty.subst (σ : Nat → Ty) : Ty → Ty
  | .base n => .base n
  | .var v => σ v
  | .inst G args => .inst G fun i => (args i).subst σ
  | .fn pm p rm r => .fn pm (p.subst σ) rm (r.subst σ)
  | .seq e => .seq (e.subst σ)
  | .union a b => .union (a.subst σ) (b.subst σ)

structure Member where
  ty : Ty
  /-- a field that can be assigned -/
  writable : Bool
  /-- a method that needs a `mut` receiver -/
  mutMethod : Bool
  /-- a field whose value a `mut` reference to the object gives out as mutable -/
  mutField : Bool

structure Decl where
  /-- a `record`, whose references may be covariant when they are not read-only -/
  value : Bool
  members : List Member

/-- What a program declares: its generic types, and which non-generic types extend which. -/
structure Env where
  decl : Nat → Decl
  le : Nat → Nat → Prop
  le_trans : le a b → le b c → le a c

variable {E : Env} {C : Nat → Nat → Bool → Prop} {X : Nat → Nat → Prop}

/-! ### Which types mention, and which expose, a parameter -/

/-- `Type.mentions`. -/
def Mentions (v : Nat) : Ty → Prop
  | .base _ => False
  | .var w => w = v
  | .inst _ args => ∃ i, Mentions v (args i)
  | .fn _ p _ r => Mentions v p ∨ Mentions v r
  | .seq e => Mentions v e
  | .union a b => Mentions v a ∨ Mentions v b

/-- `TypeVariance.exposesMutably`: a value of this type hands out, or hands to a callback, a mutable
value whose type mentions `v`. `X G i` says that `G` does so for its parameter `i`. -/
def Exposes (X : Nat → Nat → Prop) (v : Nat) : Ty → Prop
  | .base _ | .var _ => False
  | .inst G args =>
    ∃ i, Mentions v (args i) ∧ (X G i ∨ Exposes X v (args i))
  | .fn pm p rm r =>
    (pm = true ∧ Mentions v p) ∨ Exposes X v p ∨ (rm = true ∧ Mentions v r) ∨ Exposes X v r
  | .seq e => Exposes X v e
  | .union a b => Exposes X v a ∨ Exposes X v b

/-! ### Subtyping -/

/-- `ro` relates types seen through a read-only reference. `C G i ro` says that `G` is covariant in
its parameter `i`, and `X` which parameters it exposes: their arguments relate as owned types. -/
inductive Sub (E : Env) (C : Nat → Nat → Bool → Prop) (X : Nat → Nat → Prop) :
    Bool → Ty → Ty → Prop where
  | refl : Sub E C X ro t t
  | trans : Sub E C X ro a b → Sub E C X ro b c → Sub E C X ro a c
  | base : E.le m n → Sub E C X ro (.base m) (.base n)
  | unionL : Sub E C X ro a c → Sub E C X ro b c → Sub E C X ro (.union a b) c
  | unionR₁ : Sub E C X ro a b → Sub E C X ro a (.union b c)
  | unionR₂ : Sub E C X ro a c → Sub E C X ro a (.union b c)
  | seq : Sub E C X true e e' → Sub E C X true (.seq e) (.seq e')
  | fn : Sub E C X (!pm) p' p → Sub E C X (!rm) r r' →
      Sub E C X ro (.fn pm p rm r) (.fn pm p' rm r')
  | inst : (∀ i, args i = args' i ∨ C G i ro) →
      (∀ i, X G i → Sub E C X false (args i) (args' i)) →
      (∀ i, ¬ X G i → Sub E C X ro (args i) (args' i)) →
      Sub E C X ro (.inst G args) (.inst G args')

theorem subst_congr {σ σ' : Nat → Ty} : ∀ {t : Ty}, (∀ v, Mentions v t → σ v = σ' v) →
    t.subst σ = t.subst σ'
  | .base _, _ => rfl
  | .var v, h => h v rfl
  | .inst G args, h => by
    simp only [Ty.subst]
    congr 1
    funext i
    exact subst_congr fun v hv => h v ⟨i, hv⟩
  | .fn _ p _ r, h => by
    simp only [Ty.subst]
    rw [subst_congr (t := p) fun v hv => h v (.inl hv),
      subst_congr (t := r) fun v hv => h v (.inr hv)]
  | .seq e, h => by simp only [Ty.subst]; rw [subst_congr (t := e) h]
  | .union a b, h => by
    simp only [Ty.subst]
    rw [subst_congr (t := a) fun v hv => h v (.inl hv),
      subst_congr (t := b) fun v hv => h v (.inr hv)]

/-! ### The variance check -/

/-- `TypeVariance.isBabbleTypeCovariantIn`: `v` occurs in the type only in positions of polarity
`pol` (`true` is covariant), and in no mutable container unless it is read-only there. -/
def Cov (C : Nat → Nat → Bool → Prop) (X : Nat → Nat → Prop) (v : Nat) :
    Bool → Bool → Ty → Prop
  | _, _, .base _ => True
  | pol, _, .var w => w = v → pol = true
  | pol, ro, .inst G args => ∀ i, Mentions v (args i) →
      C G i ro ∧ (X G i → Cov C X v pol false (args i)) ∧ (¬ X G i → Cov C X v pol ro (args i))
  | pol, _, .fn pm p rm r => Cov C X v (!pol) (!pm) p ∧ Cov C X v pol (!rm) r
  | pol, ro, .seq e => Mentions v e → ro = true ∧ Cov C X v pol true e
  | pol, ro, .union a b => Cov C X v pol ro a ∧ Cov C X v pol ro b

/-- Whether a reference can use a member: a read-only one cannot call a `mut` method. -/
def Member.Reachable (m : Member) (ro : Bool) : Prop := ro = true → m.mutMethod = false

/-- Whether a member gives a read-only view of what it holds: always, through a read-only
reference, and through any reference unless it is a `mut` field. -/
def Member.view (m : Member) (ro : Bool) : Bool := ro || !m.mutField

/-- `C` is a consistent answer to `TypeVariance.isBabbleParamCovariant`: each parameter it calls
covariant is used covariantly by every reachable member. The checker computes the largest one,
assuming a question it is already answering holds. -/
def Consistent (E : Env) (C : Nat → Nat → Bool → Prop) (X : Nat → Nat → Prop) : Prop :=
  ∀ G i ro, C G i ro → (ro = true ∨ (E.decl G).value = true) ∧
    ∀ m ∈ (E.decl G).members, m.Reachable ro →
      (m.writable = true → Mentions i m.ty → ro = true) ∧ Cov C X i true (m.view ro) m.ty

/-- `X` covers what `TypeVariance.exposesMutableParam` finds. -/
def CoversExposed (E : Env) (X : Nat → Nat → Prop) : Prop :=
  ∀ G i, ∀ m ∈ (E.decl G).members, m.mutMethod = false → Exposes X i m.ty → X G i

/-! ### Soundness -/

/-- An argument that changes from `σ v` to `σ' v` under a check of `t` at `pol` and `ro`. -/
def Changes (E : Env) (C : Nat → Nat → Bool → Prop) (X : Nat → Nat → Prop) (σ σ' : Nat → Ty)
    (pol ro : Bool) (t : Ty) : Prop :=
  ∀ v, Mentions v t → σ v = σ' v ∨
    (Cov C X v pol ro t ∧ ∃ m, Sub E C X m (σ v) (σ' v) ∧ (m = true → ro = true ∧ ¬ Exposes X v t))

/-- A subtype relation that holds between owned types holds between read-only ones. -/
theorem Sub.readOnly (hmono : ∀ G i, C G i false → C G i true) {ro : Bool} {a b : Ty}
    (h : Sub E C X ro a b) : Sub E C X true a b := by
  induction h with
  | refl => exact .refl
  | trans _ _ h₁ h₂ => exact .trans h₁ h₂
  | base h => exact .base h
  | unionL _ _ h₁ h₂ => exact .unionL h₁ h₂
  | unionR₁ _ h => exact .unionR₁ h
  | unionR₂ _ h => exact .unionR₂ h
  | seq h _ => exact .seq h
  | fn h₁ h₂ _ _ => exact .fn h₁ h₂
  | @inst _ _ _ ro hc hx _ _ h =>
    refine .inst (fun i => (hc i).imp id fun h => ?_) hx h
    cases ro
    · exact hmono _ _ h
    · exact h

/-- Changing the arguments of a type moves it up where they occur covariantly, and down where they
occur contravariantly. -/
theorem subst_sub (hmono : ∀ G i, C G i false → C G i true) {σ σ' : Nat → Ty} :
    ∀ (t : Ty) (pol ro : Bool), Changes E C X σ σ' pol ro t →
      (pol = true → Sub E C X ro (t.subst σ) (t.subst σ')) ∧
      (pol = false → Sub E C X ro (t.subst σ') (t.subst σ))
  | .base _, _, _, _ => ⟨fun _ => .refl, fun _ => .refl⟩
  | .var v, pol, ro, h => by
    rcases h v rfl with he | ⟨hc, m, hs, hm⟩
    · simp only [Ty.subst, he]; exact ⟨fun _ => .refl, fun _ => .refl⟩
    · have hp : pol = true := hc rfl
      refine ⟨fun _ => ?_, fun h => by rw [hp] at h; cases h⟩
      cases m with
      | false => cases ro with
        | false => exact hs
        | true => exact hs.readOnly hmono
      | true => rw [(hm rfl).1]; exact hs
  | .inst G args, pol, ro, h => by
    -- What the hypothesis says of each argument.
    have hX : ∀ i, X G i → Changes E C X σ σ' pol false (args i) := by
      intro i hx v hv
      rcases h v ⟨i, hv⟩ with he | ⟨hc, m, hs, hm⟩
      · exact .inl he
      · exact .inr ⟨(hc i hv).2.1 hx, m, hs, fun h => absurd ⟨i, hv, .inl hx⟩ (hm h).2⟩
    have hN : ∀ i, ¬ X G i → Changes E C X σ σ' pol ro (args i) := by
      intro i hx v hv
      rcases h v ⟨i, hv⟩ with he | ⟨hc, m, hs, hm⟩
      · exact .inl he
      · exact .inr ⟨(hc i hv).2.2 hx, m, hs,
          fun h => ⟨(hm h).1, fun he => (hm h).2 ⟨i, hv, .inr he⟩⟩⟩
    have hC : ∀ i, (args i).subst σ = (args i).subst σ' ∨ C G i ro := by
      intro i
      by_cases he : ∀ v, Mentions v (args i) → σ v = σ' v
      · exact .inl (subst_congr he)
      · simp only [Classical.not_forall] at he
        obtain ⟨v, hv, hne⟩ := he
        rcases h v ⟨i, hv⟩ with he | ⟨hc, _⟩
        · exact absurd he hne
        · exact .inr (hc i hv).1
    exact ⟨fun hp => .inst hC (fun i hx => (subst_sub hmono (args i) pol false (hX i hx)).1 hp)
        (fun i hx => (subst_sub hmono (args i) pol ro (hN i hx)).1 hp),
      fun hp => .inst (fun i => (hC i).imp Eq.symm id)
        (fun i hx => (subst_sub hmono (args i) pol false (hX i hx)).2 hp)
        (fun i hx => (subst_sub hmono (args i) pol ro (hN i hx)).2 hp)⟩
  | .fn pm p rm r, pol, ro, h => by
    have hp : Changes E C X σ σ' (!pol) (!pm) p := by
      intro v hv
      rcases h v (.inl hv) with he | ⟨hc, m, hs, hm⟩
      · exact .inl he
      · refine .inr ⟨hc.1, m, hs, fun h => ⟨?_, fun he => (hm h).2 (.inr (.inl he))⟩⟩
        cases hpm : pm with
        | false => rfl
        | true => exact absurd (.inl ⟨hpm, hv⟩) (hm h).2
    have hr : Changes E C X σ σ' pol (!rm) r := by
      intro v hv
      rcases h v (.inr hv) with he | ⟨hc, m, hs, hm⟩
      · exact .inl he
      · refine .inr ⟨hc.2, m, hs, fun h => ⟨?_, fun he => (hm h).2 (.inr (.inr (.inr he)))⟩⟩
        cases hrm : rm with
        | false => rfl
        | true => exact absurd (.inr (.inr (.inl ⟨hrm, hv⟩))) (hm h).2
    have ihp := subst_sub hmono p (!pol) (!pm) hp
    have ihr := subst_sub hmono r pol (!rm) hr
    exact ⟨fun h => .fn (ihp.2 (by simp [h])) (ihr.1 h),
      fun h => .fn (ihp.1 (by simp [h])) (ihr.2 h)⟩
  | .seq e, pol, ro, h => by
    by_cases he : ∀ v, Mentions v e → σ v = σ' v
    · rw [show (Ty.seq e).subst σ = (Ty.seq e).subst σ' from subst_congr he]
      exact ⟨fun _ => .refl, fun _ => .refl⟩
    · simp only [Classical.not_forall] at he
      obtain ⟨v, hv, hne⟩ := he
      rcases h v hv with he | ⟨hc, _⟩
      · exact absurd he hne
      · have hro := (hc hv).1
        subst hro
        have ih := subst_sub hmono e pol true (fun w hw => (h w hw).imp id
          fun ⟨hc, m, hs, hm⟩ => ⟨(hc hw).2, m, hs, hm⟩)
        exact ⟨fun hp => .seq (ih.1 hp), fun hp => .seq (ih.2 hp)⟩
  | .union a b, pol, ro, h => by
    have ha := subst_sub hmono a pol ro (fun v hv => (h v (.inl hv)).imp id
      fun ⟨hc, m, hs, hm⟩ => ⟨hc.1, m, hs, fun h => ⟨(hm h).1, fun he => (hm h).2 (.inl he)⟩⟩)
    have hb := subst_sub hmono b pol ro (fun v hv => (h v (.inr hv)).imp id
      fun ⟨hc, m, hs, hm⟩ => ⟨hc.2, m, hs, fun h => ⟨(hm h).1, fun he => (hm h).2 (.inr he)⟩⟩)
    exact ⟨fun hp => .unionL (.unionR₁ (ha.1 hp)) (.unionR₂ (hb.1 hp)),
      fun hp => .unionL (.unionR₁ (ha.2 hp)) (.unionR₂ (hb.2 hp))⟩

/-- **Covariance is sound for reads**: when the checker lets `G of args` stand for `G of args'`,
every member that the program can use through the second type gives, at the first, a subtype of the
type the program expects, as read-only as the program sees it. -/
theorem member_sound {G : Nat} {args args' : Nat → Ty} {ro : Bool} {m : Member}
    (hmono : ∀ G i, C G i false → C G i true) (hC : Consistent E C X) (hX : CoversExposed E X)
    (hc : ∀ i, args i = args' i ∨ C G i ro)
    (hx : ∀ i, X G i → Sub E C X false (args i) (args' i))
    (hn : ∀ i, ¬ X G i → Sub E C X ro (args i) (args' i))
    (hm : m ∈ (E.decl G).members) (hr : m.Reachable ro) :
    Sub E C X (m.view ro) (m.ty.subst args) (m.ty.subst args') := by
  refine (subst_sub hmono m.ty true (m.view ro) fun v _ => ?_).1 rfl
  rcases hc v with he | hcv
  · exact .inl he
  · refine .inr ⟨((hC G v ro hcv).2 m hm hr).2, ?_⟩
    by_cases hxv : X G v
    · exact ⟨false, hx v hxv, fun h => by cases h⟩
    · refine ⟨ro, hn v hxv, fun h => ⟨by simp [Member.view, h], fun he => hxv ?_⟩⟩
      exact hX G v m hm (hr h) he

/-- **Covariance is sound for writes**: a field that the program can assign has the same type at
both, so what it stores fits. -/
theorem writable_sound {G : Nat} {args args' : Nat → Ty} {m : Member} (hC : Consistent E C X)
    (hc : ∀ i, args i = args' i ∨ C G i false) (hm : m ∈ (E.decl G).members)
    (hw : m.writable = true) : m.ty.subst args = m.ty.subst args' := by
  refine subst_congr fun v hv => (hc v).resolve_right fun hcv => ?_
  have := ((hC G v false hcv).2 m hm (fun h => by cases h)).1 hw hv
  cases this

/-- References that are not read-only are invariant but for records. -/
theorem mutable_invariant {G : Nat} {args args' : Nat → Ty} (hC : Consistent E C X)
    (hv : (E.decl G).value = false) (hc : ∀ i, args i = args' i ∨ C G i false) : args = args' := by
  funext i
  refine (hc i).resolve_right fun h => ?_
  rcases (hC G i false h).1 with h | h
  · cases h
  · rw [hv] at h; cases h

/-! ### The largest consistent answer -/

theorem Cov.mono {C' : Nat → Nat → Bool → Prop} (h : ∀ G i ro, C G i ro → C' G i ro) {v : Nat} :
    ∀ {t : Ty} {pol ro : Bool}, Cov C X v pol ro t → Cov C' X v pol ro t
  | .base _, _, _, _ => trivial
  | .var _, _, _, hc => hc
  | .inst _ _, _, _, hc => fun i hi =>
    ⟨h _ _ _ (hc i hi).1, fun hx => Cov.mono h ((hc i hi).2.1 hx),
      fun hx => Cov.mono h ((hc i hi).2.2 hx)⟩
  | .fn .., _, _, hc => ⟨Cov.mono h hc.1, Cov.mono h hc.2⟩
  | .seq _, _, _, hc => fun hv => ⟨(hc hv).1, Cov.mono h (hc hv).2⟩
  | .union .., _, _, hc => ⟨Cov.mono h hc.1, Cov.mono h hc.2⟩

/-- What the cycle-guarded search computes: a parameter is covariant when some consistent answer
says so. `ModalKind.dfsNode_guarded_top_sound` proves the same search, which assumes the questions
it is answering and caches no answer that rests on such an assumption, for `Send` and `Sync`. -/
def Covariant (E : Env) (X : Nat → Nat → Prop) (G i : Nat) (ro : Bool) : Prop :=
  ∃ C, Consistent E C X ∧ C G i ro

/-- Recursive types are fine: the largest answer is itself consistent. -/
theorem covariant_consistent (E : Env) (X : Nat → Nat → Prop) :
    Consistent E (Covariant E X) X := by
  rintro G i ro ⟨C, hC, h⟩
  obtain ⟨h₁, h₂⟩ := hC G i ro h
  exact ⟨h₁, fun m hm hr => ⟨(h₂ m hm hr).1,
    Cov.mono (fun _ _ _ h => ⟨C, hC, h⟩) (h₂ m hm hr).2⟩⟩

/-! ### Examples -/

/-- `def Src of T = class (def get: fn (): mut T)`, and
`def Node of T = record (def value: T, def next: Node of T)`. -/
def exampleEnv : Env where
  decl
    | 0 => ⟨false, [⟨.fn false (.base 0) true (.var 0), false, false, false⟩]⟩
    | _ => ⟨true, [⟨.var 0, false, false, false⟩, ⟨.inst 1 fun _ => .var 0, false, false, false⟩]⟩
  le := (· = ·)
  le_trans := Eq.trans

/-- A source exposes its parameter, so a read-only `Src of (list of Cat)` may stand for a
`Src of (list of Animal)` only if a mutable `list of Cat` may stand for a `list of Animal`. -/
example {X : Nat → Nat → Prop} (hX : CoversExposed exampleEnv X) : X 0 0 :=
  hX 0 0 _ (List.mem_singleton.2 rfl) rfl (.inr (.inr (.inl ⟨rfl, rfl⟩)))

/-- A recursive record is covariant, even through references that are not read-only. -/
example : Covariant exampleEnv (fun G _ => G = 0) 1 0 false := by
  refine ⟨fun G _ _ => G = 1, ?_, rfl⟩
  rintro G i ro rfl
  refine ⟨.inr rfl, fun m hm _ => ?_⟩
  rcases List.mem_cons.1 hm with rfl | hm
  · exact ⟨(fun h => nomatch h), fun _ => rfl⟩
  · cases List.mem_singleton.1 hm
    exact ⟨(fun h => nomatch h), fun _ _ => ⟨rfl, ⟨(fun h => nomatch h), fun _ _ => rfl⟩⟩⟩

end BabbleFormal.TypeVariance
