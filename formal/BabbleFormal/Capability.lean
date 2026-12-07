/-
  BabbleFormal.Capability
  Formalization of Babble's 2×3 reference capability grid (BIP053 §4.2–§4.7,
  matching `org.babblelang.analysis.model.Capability`), extended with:
    - Syntactic position resolution (`Capability.resolve`, matching `Capability.java:306-344`)
      and the stored-position invariant (`resolve_stored_only_shared`).
    - Unbounded multi-hop path viewpoint adaptation (`Capability.adaptPath`) proved by
      structural induction over arbitrary-length field-access chains.
-/
namespace BabbleFormal

inductive Mutability where
  | const
  | mut
  deriving DecidableEq, Repr

inductive Ownership where
  | unique
  | shared
  | borrowed
  deriving DecidableEq, Repr

def Ownership.rank : Ownership → Nat
  | .unique   => 0
  | .shared   => 1
  | .borrowed => 2

def Ownership.leq (a b : Ownership) : Bool :=
  a.rank ≤ b.rank

def Ownership.max (a b : Ownership) : Ownership :=
  if a.rank ≥ b.rank then a else b

inductive Capability where
  | constUnique
  | mutUnique
  | constBorrowed
  | mutBorrowed
  | constShared
  | mutShared
  deriving DecidableEq, Repr

inductive TransferKind where
  | move
  | demote
  | loan
  | copy
  | freeze
  deriving DecidableEq, Repr

/-- Syntactic position determining default capability for bare/prefixed types
    (matching `Capability.Position` in `Capability.java:103-109`). -/
inductive Position where
  | param
  | ret
  | annotatedLocal
  | stored
  | borrowedViewArg
  deriving DecidableEq, Repr

def Capability.mutability : Capability → Mutability
  | .constUnique   => .const
  | .mutUnique     => .mut
  | .constBorrowed => .const
  | .mutBorrowed   => .mut
  | .constShared   => .const
  | .mutShared     => .mut

def Capability.ownership : Capability → Ownership
  | .constUnique   => .unique
  | .mutUnique     => .unique
  | .constBorrowed => .borrowed
  | .mutBorrowed   => .borrowed
  | .constShared   => .shared
  | .mutShared     => .shared

def Capability.of : Mutability → Ownership → Capability
  | .const, .unique   => .constUnique
  | .mut,   .unique   => .mutUnique
  | .const, .borrowed => .constBorrowed
  | .mut,   .borrowed => .mutBorrowed
  | .const, .shared   => .constShared
  | .mut,   .shared   => .mutShared

def Capability.isMut (c : Capability) : Bool :=
  c.mutability == .mut

def Capability.isConst (c : Capability) : Bool :=
  c.mutability == .const

def Capability.isUnique (c : Capability) : Bool :=
  c.ownership == .unique

def Capability.isBorrowed (c : Capability) : Bool :=
  c.ownership == .borrowed

def Capability.isShared (c : Capability) : Bool :=
  c.ownership == .shared

/-- Deep immutability guarantee (BIP053 §4.9): `const unique` and `const shared` only.
    Crucially `false` for `const borrowed` (which only prevents mutation through THIS view). -/
def Capability.guaranteesDeepImmutability : Capability → Bool
  | .constUnique => true
  | .constShared => true
  | _            => false

/-- Valid stored heap field/element capability (`Capability.Position.STORED`). -/
def Capability.isStoredCap : Capability → Bool
  | .constShared => true
  | .mutShared   => true
  | _            => false

/-- Implicit binding-point transfer relation (`s ⇒ t` without `freeze`, BIP053 §4.3.1,
    matching `Capability.implicitTransfer` in `Capability.java:205-222`). -/
def Capability.implicitTransfer (source target : Capability) : Option TransferKind :=
  if !source.ownership.leq target.ownership then
    none
  else
    let mutOk := source.mutability == target.mutability
                 || (source.isMut && target == .constBorrowed)
    if !mutOk then
      none
    else if target.isBorrowed then
      some .loan
    else if source.isUnique then
      some (if target.isUnique then .move else .demote)
    else
      some .copy

/-- Full binding-point transfer relation (`s ⇒ t` including `freeze`, BIP053 §4.3.1,
    matching `Capability.transfer` in `Capability.java:233-238`). -/
def Capability.transfer (source target : Capability) : Option TransferKind :=
  if source == .mutUnique && (target == .constUnique || target == .constShared) then
    some .freeze
  else
    implicitTransfer source target

/-- Under-constructor view relation (`s ≤: t`, BIP053 §4.3.2,
    matching `Capability.view` in `Capability.java:251-256`). -/
def Capability.view (source target : Capability) : Bool :=
  source == target
  || (target.isBorrowed && (source.mutability == target.mutability || target.isConst))

/-- Branch/reassignment join (`a ⊔ b`, BIP053 §4.3.3,
    matching `Capability.join` in `Capability.java:263-271`). -/
def Capability.join (a b : Capability) : Capability :=
  if a == b then a
  else if a.mutability != b.mutability then .constBorrowed
  else Capability.of a.mutability (Ownership.max a.ownership b.ownership)

/-- Viewpoint adaptation (`base ▷ member`, BIP053 §4.4,
    matching `Capability.adapt` in `Capability.java:280-293`). -/
def Capability.adapt (base member : Capability) : Option Capability :=
  match member with
  | .constShared   => some .constShared
  | .constBorrowed => some .constBorrowed
  | .mutShared     =>
      if base.isMut then some .mutShared
      else if base == .constBorrowed then some .constBorrowed
      else some .constShared
  | .constUnique | .mutUnique | .mutBorrowed => none

/-- Multi-hop viewpoint adaptation (`base ▷ m₁ ▷ m₂ ▷ ... ▷ mₖ`) along an arbitrary-length
    field/element projection path `x.f₁.f₂...fₖ`. -/
def Capability.adaptPath (base : Capability) : List Capability → Option Capability
  | []        => some base
  | m :: rest =>
      match Capability.adapt base m with
      | none      => none
      | some next => Capability.adaptPath next rest

/-- Surface capability prefix resolution (`Capability.resolve` in `Capability.java:306-344`). -/
def Capability.resolve
    (pos : Position)
    (explicitConst mutFlag sharedFlag uniqueFlag borrowedFlag : Bool) : Option Capability :=
  if explicitConst && mutFlag then
    none
  else
    let ownCount :=
      (if sharedFlag then 1 else 0)
      + (if uniqueFlag then 1 else 0)
      + (if borrowedFlag then 1 else 0)
    if ownCount > 1 then
      none
    else
      match pos with
      | .param | .ret | .annotatedLocal =>
          let own :=
            if uniqueFlag then Ownership.unique
            else if sharedFlag then Ownership.shared
            else Ownership.borrowed
          some (Capability.of (if mutFlag then .mut else .const) own)
      | .stored =>
          if uniqueFlag || borrowedFlag then none
          else some (if mutFlag then .mutShared else .constShared)
      | .borrowedViewArg =>
          if uniqueFlag || (mutFlag && borrowedFlag) then none
          else if mutFlag then some .mutShared
          else some (if sharedFlag then .constShared else .constBorrowed)

abbrev Capability.canImplicitlyTransfer (s t : Capability) : Prop :=
  (Capability.implicitTransfer s t).isSome = true

-- ============================================================================
-- 1. Partial-Order & Semilattice Laws for Capability
-- ============================================================================

theorem Capability.implicitTransfer_refl (c : Capability) :
    c.canImplicitlyTransfer c := by
  cases c <;> decide

theorem Capability.implicitTransfer_trans {a b c : Capability}
    (hab : a.canImplicitlyTransfer b) (hbc : b.canImplicitlyTransfer c) :
    a.canImplicitlyTransfer c := by
  revert hab hbc
  cases a <;> cases b <;> cases c <;> decide

theorem Capability.implicitTransfer_antisymm {a b : Capability}
    (hab : a.canImplicitlyTransfer b) (hba : b.canImplicitlyTransfer a) :
    a = b := by
  revert hab hba
  cases a <;> cases b <;> decide

/-- Pony deny invariant (BIP053-D2): `mut shared` can NEVER transfer to `const shared`. -/
theorem Capability.mut_shared_never_const_shared :
    Capability.transfer .mutShared .constShared = none := rfl

/-- No `const` capability can ever transfer to any `mut` capability (even with `freeze`). -/
theorem Capability.const_never_transfers_to_mut (s t : Capability)
    (hs : s.isConst = true) (ht : t.isMut = true) :
    Capability.transfer s t = none := by
  revert hs ht
  cases s <;> cases t <;> decide

/-- Only `mut unique` can freeze, and only to `const unique` or `const shared`. -/
theorem Capability.freeze_requires_mut_unique (s t : Capability)
    (h : Capability.transfer s t = some .freeze) :
    s = .mutUnique ∧ (t = .constUnique ∨ t = .constShared) := by
  revert h
  cases s <;> cases t <;> decide

theorem Capability.join_comm (a b : Capability) : a.join b = b.join a := by
  cases a <;> cases b <;> rfl

theorem Capability.join_assoc (a b c : Capability) :
    (a.join b).join c = a.join (b.join c) := by
  cases a <;> cases b <;> cases c <;> rfl

theorem Capability.join_idem (a : Capability) : a.join a = a := by
  cases a <;> rfl

theorem Capability.join_top (a : Capability) : a.join .constBorrowed = .constBorrowed := by
  cases a <;> rfl

theorem Capability.join_upper_left (a b : Capability) :
    a.canImplicitlyTransfer (a.join b) := by
  cases a <;> cases b <;> decide

theorem Capability.join_upper_right (a b : Capability) :
    b.canImplicitlyTransfer (a.join b) := by
  cases a <;> cases b <;> decide

theorem Capability.join_least {a b u : Capability}
    (ha : a.canImplicitlyTransfer u) (hb : b.canImplicitlyTransfer u) :
    (a.join b).canImplicitlyTransfer u := by
  revert ha hb
  cases a <;> cases b <;> cases u <;> decide

theorem Capability.view_refl (c : Capability) : c.view c = true := by
  cases c <;> rfl

theorem Capability.view_trans {a b c : Capability}
    (hab : a.view b = true) (hbc : b.view c = true) :
    a.view c = true := by
  revert hab hbc
  cases a <;> cases b <;> cases c <;> decide

theorem Capability.view_antisymm {a b : Capability}
    (hab : a.view b = true) (hba : b.view a = true) :
    a = b := by
  revert hab hba
  cases a <;> cases b <;> decide

theorem Capability.view_implies_implicitTransfer {a b : Capability}
    (hv : a.view b = true) :
    a.canImplicitlyTransfer b := by
  revert hv
  cases a <;> cases b <;> decide

-- ============================================================================
-- 2. Stored-Position Resolution Invariants (`Capability.resolve`)
-- ============================================================================

/-- Any capability legal in a `STORED` heap position is strictly `constShared` or `mutShared`
    (never `unique` or `borrowed`, matching `CapabilityVerifier.verifyStoredFields`). -/
theorem Capability.resolve_stored_only_shared
    (ec m s u b : Bool) (res : Capability)
    (h : Capability.resolve .stored ec m s u b = some res) :
    res.isStoredCap = true := by
  revert h
  cases ec <;> cases m <;> cases s <;> cases u <;> cases b <;> cases res <;> decide

/-- Every legal `STORED` capability is accepted by `Capability.adapt` on any base capability. -/
theorem Capability.stored_always_adapts (base member : Capability)
    (hstored : member.isStoredCap = true) :
    (Capability.adapt base member).isSome = true := by
  revert hstored
  cases base <;> cases member <;> decide

-- ============================================================================
-- 3. Single-Hop and Multi-Hop Viewpoint Adaptation Soundness
-- ============================================================================

/-- Single-hop: viewpoint adaptation through ANY `const` base (`constUnique`, `constShared`, or
    `constBorrowed`) ALWAYS yields a `const` capability and NEVER yields `mut`. -/
theorem Capability.adapt_const_is_const (base member res : Capability)
    (hconst : base.isConst = true)
    (hadapt : Capability.adapt base member = some res) :
    res.isConst = true := by
  revert hconst hadapt
  cases base <;> cases member <;> cases res <;> decide

theorem Capability.adapt_deep_immut_is_const (base member res : Capability)
    (hdeep : base.guaranteesDeepImmutability = true)
    (hadapt : Capability.adapt base member = some res) :
    res.isConst = true := by
  have hc : base.isConst = true := by
    revert hdeep; cases base <;> decide
  exact adapt_const_is_const base member res hc hadapt

/-- Single-hop: viewpoint adaptation through a deeply immutable base on a stored field
    (`constShared` or `mutShared`) ALWAYS produces `constShared` (deeply immutable). -/
theorem Capability.adapt_deep_immut_stored_is_deep_immut (base member res : Capability)
    (hdeep : base.guaranteesDeepImmutability = true)
    (hstored : member = .constShared ∨ member = .mutShared)
    (hadapt : Capability.adapt base member = some res) :
    res = .constShared := by
  revert hdeep hstored hadapt
  cases base <;> cases member <;> cases res <;> decide

theorem Capability.adapt_const_borrowed_never_mut (member res : Capability)
    (hadapt : Capability.adapt .constBorrowed member = some res) :
    res.isMut = false := by
  revert hadapt
  cases member <;> cases res <;> decide

theorem Capability.isConst_iff_isMut_false (c : Capability) :
    c.isConst = true ↔ c.isMut = false := by
  cases c <;> decide

/-- Unbounded Multi-Hop Soundness 1: Following an arbitrary-length chain of field/element reads
    `x.f₁.f₂...fₖ` from ANY `const` root (`constUnique`, `constShared`, or `constBorrowed` —
    including a scoped-borrowed `mutUnique` outer collection loaned as `constBorrowed`!) NEVER
    produces a `mut` capability at any depth `k`, even through interior `mutShared` fields. -/
theorem Capability.adaptPath_const_is_const (base : Capability) (path : List Capability)
    (res : Capability)
    (hconst : base.isConst = true)
    (hpath : Capability.adaptPath base path = some res) :
    res.isConst = true := by
  induction path generalizing base with
  | nil =>
    simp only [Capability.adaptPath, Option.some.injEq] at hpath
    subst hpath
    exact hconst
  | cons m rest ih =>
    simp only [Capability.adaptPath] at hpath
    cases hm : Capability.adapt base m with
    | none => simp [hm] at hpath
    | some next =>
      simp only [hm] at hpath
      have hnext : next.isConst = true := Capability.adapt_const_is_const base m next hconst hm
      exact ih next hnext hpath

theorem Capability.adaptPath_const_never_mut (base : Capability) (path : List Capability)
    (res : Capability)
    (hconst : base.isConst = true)
    (hpath : Capability.adaptPath base path = some res) :
    res.isMut = false :=
  (Capability.isConst_iff_isMut_false res).mp
    (Capability.adaptPath_const_is_const base path res hconst hpath)

/-- Unbounded Multi-Hop Soundness 2: Following ANY chain of stored heap fields (`isStoredCap`)
    from a deeply immutable root (`constUnique` or `constShared`) preserves
    `guaranteesDeepImmutability = true` at EVERY hop (and produces `.constShared` after ≥ 1 hop). -/
theorem Capability.adaptPath_deep_immut_stored_preserves
    (base : Capability) (path : List Capability) (res : Capability)
    (hdeep : base.guaranteesDeepImmutability = true)
    (hstored : ∀ m ∈ path, m.isStoredCap = true)
    (hpath : Capability.adaptPath base path = some res) :
    res.guaranteesDeepImmutability = true := by
  induction path generalizing base with
  | nil =>
    simp only [Capability.adaptPath, Option.some.injEq] at hpath
    subst hpath
    exact hdeep
  | cons m rest ih =>
    simp only [Capability.adaptPath] at hpath
    have hm_stored : m.isStoredCap = true := hstored m (List.mem_cons_self ..)
    have hm_or : m = .constShared ∨ m = .mutShared := by
      revert hm_stored; cases m <;> decide
    cases hm : Capability.adapt base m with
    | none => simp [hm] at hpath
    | some next =>
      simp only [hm] at hpath
      have hnext_eq : next = .constShared :=
        Capability.adapt_deep_immut_stored_is_deep_immut base m next hdeep hm_or hm
      have hnext_deep : next.guaranteesDeepImmutability = true := by
        rw [hnext_eq]; rfl
      exact ih next hnext_deep (fun x hx => hstored x (List.mem_cons_of_mem m hx)) hpath

end BabbleFormal
