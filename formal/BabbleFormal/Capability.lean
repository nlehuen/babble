/-
  BabbleFormal.Capability
  Formalization of Babble's 2×3 reference capability grid (BIP053 §4.2–§4.7,
  matching `org.babblelang.analysis.model.Capability`).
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

/-- Deep immutability guarantee (BIP053 §4.9): `const unique` and `const shared` only. -/
def Capability.guaranteesDeepImmutability : Capability → Bool
  | .constUnique => true
  | .constShared => true
  | _            => false

/-- Implicit binding-point transfer relation (`s ⇒ t` without `freeze`, BIP053 §4.3.1). -/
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

/-- Full binding-point transfer relation (`s ⇒ t` including `freeze`, BIP053 §4.3.1). -/
def Capability.transfer (source target : Capability) : Option TransferKind :=
  if source == .mutUnique && (target == .constUnique || target == .constShared) then
    some .freeze
  else
    implicitTransfer source target

/-- Under-constructor view relation (`s ≤: t`, BIP053 §4.3.2). -/
def Capability.view (source target : Capability) : Bool :=
  source == target
  || (target.isBorrowed && (source.mutability == target.mutability || target.isConst))

/-- Branch/reassignment join (`a ⊔ b`, BIP053 §4.3.3). -/
def Capability.join (a b : Capability) : Capability :=
  if a == b then a
  else if a.mutability != b.mutability then .constBorrowed
  else Capability.of a.mutability (Ownership.max a.ownership b.ownership)

/-- Viewpoint adaptation (`base ▷ member`, BIP053 §4.4) for valid stored/view member capabilities. -/
def Capability.adapt (base member : Capability) : Option Capability :=
  match member with
  | .constShared   => some .constShared
  | .constBorrowed => some .constBorrowed
  | .mutShared     =>
      if base.isMut then some .mutShared
      else if base == .constBorrowed then some .constBorrowed
      else some .constShared
  | .constUnique | .mutUnique | .mutBorrowed => none

abbrev Capability.canImplicitlyTransfer (s t : Capability) : Prop :=
  (Capability.implicitTransfer s t).isSome = true

-- ============================================================================
-- Algebraic & Soundness Theorems for Capability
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

/-- No `const` capability can ever transfer to any `mut` capability. -/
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

/-- Viewpoint adaptation through a deeply immutable base ALWAYS yields a `const` capability
    and never yields `mut`. -/
theorem Capability.adapt_deep_immut_is_const (base member res : Capability)
    (hdeep : base.guaranteesDeepImmutability = true)
    (hadapt : Capability.adapt base member = some res) :
    res.isConst = true := by
  revert hdeep hadapt
  cases base <;> cases member <;> cases res <;> decide

/-- Viewpoint adaptation through a deeply immutable base on a stored field (`constShared` or
    `mutShared`) always produces `constShared` (deeply immutable). -/
theorem Capability.adapt_deep_immut_stored_is_deep_immut (base member res : Capability)
    (hdeep : base.guaranteesDeepImmutability = true)
    (hstored : member = .constShared ∨ member = .mutShared)
    (hadapt : Capability.adapt base member = some res) :
    res = .constShared := by
  revert hdeep hstored hadapt
  cases base <;> cases member <;> cases res <;> decide

/-- Viewpoint adaptation through `const borrowed` NEVER yields a `mut` capability. -/
theorem Capability.adapt_const_borrowed_never_mut (member res : Capability)
    (hadapt : Capability.adapt .constBorrowed member = some res) :
    res.isMut = false := by
  revert hadapt
  cases member <;> cases res <;> decide

end BabbleFormal
