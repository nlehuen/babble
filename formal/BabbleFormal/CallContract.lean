/-
  BabbleFormal.CallContract
  The call contracts of `BIP052` (`BIP046-I1`): `CallContract.SlotMode`, `CallbackReturnSink` and
  `ReturnRecipe` with the joins `CallTransfer` uses for a call that may reach several callees, and
  what a slot does to the ownership of its argument.

  The joins are semilattices, so the order of the candidates does not matter; each candidate is
  below their join, and what a contract allows only shrinks as the contract grows. So a call checked
  against the join is safe for whichever candidate runs, and a call checked against
  `SlotMode.UNKNOWN` is safe for any callee that does not take ownership.
-/
import BabbleFormal.Capability
import BabbleFormal.AliasHeap

namespace BabbleFormal

open AliasHeap (Own)

/-! ### `SlotMode` -/

/-- `SlotMode.mutRank`: a slot is read-only, writes the elements of its argument only, or writes
anywhere in its graph. -/
inductive MutRank where
  | none | shallow | deep
  deriving DecidableEq, Repr

def MutRank.max : MutRank → MutRank → MutRank
  | .deep, _ | _, .deep => .deep
  | .shallow, _ | _, .shallow => .shallow
  | .none, .none => .none

/-- `CallContract.SlotMode`. -/
structure SlotMode where
  rank : MutRank
  borrow : Bool
  unique : Bool
  read : Bool
  mayWriteRef : Bool
  deriving DecidableEq, Repr

namespace SlotMode

/-- The record's constructor clears `mayWriteRef` on a slot that does not write. -/
def Normal (m : SlotMode) : Prop := m.rank = .none → m.mayWriteRef = false

def isMut (m : SlotMode) : Bool := decide (m.rank ≠ .none)

def immutableBorrow : SlotMode := ⟨.none, true, false, false, false⟩
def constBorrow : SlotMode := ⟨.none, true, false, true, false⟩
def mutBorrow : SlotMode := ⟨.deep, true, false, true, true⟩
def shallowMut : SlotMode := ⟨.shallow, true, false, true, true⟩
def sharedRead : SlotMode := ⟨.none, false, false, true, false⟩
def uniqueConsume : SlotMode := ⟨.none, false, true, true, false⟩
def unknown : SlotMode := ⟨.deep, false, false, true, true⟩

def allowsFrozen (m : SlotMode) : Bool := !m.isMut && !m.unique && m.borrow
def consumesUnique (m : SlotMode) : Bool := m.unique && !m.borrow

def toCapability (m : SlotMode) : Capability :=
  Capability.of (if m.isMut then .mut else .const)
    (if m.unique then .unique else if m.borrow then .borrowed else .shared)

def join (a b : SlotMode) : SlotMode :=
  ⟨a.rank.max b.rank, a.borrow && b.borrow, a.unique || b.unique, a.read || b.read,
    a.mayWriteRef || b.mayWriteRef⟩

theorem ext' {a b : SlotMode} (h₁ : a.rank = b.rank) (h₂ : a.borrow = b.borrow)
    (h₃ : a.unique = b.unique) (h₄ : a.read = b.read) (h₅ : a.mayWriteRef = b.mayWriteRef) :
    a = b := by
  cases a; cases b; simp_all

theorem _root_.BabbleFormal.MutRank.max_comm (a b : MutRank) : a.max b = b.max a := by
  cases a <;> cases b <;> rfl
theorem _root_.BabbleFormal.MutRank.max_assoc (a b c : MutRank) :
    (a.max b).max c = a.max (b.max c) := by
  cases a <;> cases b <;> cases c <;> rfl

theorem join_comm (a b : SlotMode) : a.join b = b.join a :=
  ext' (MutRank.max_comm ..) (Bool.and_comm ..) (Bool.or_comm ..) (Bool.or_comm ..)
    (Bool.or_comm ..)

theorem join_assoc (a b c : SlotMode) : (a.join b).join c = a.join (b.join c) :=
  ext' (MutRank.max_assoc ..) (Bool.and_assoc ..) (Bool.or_assoc ..) (Bool.or_assoc ..)
    (Bool.or_assoc ..)

theorem join_idem (a : SlotMode) : a.join a = a :=
  ext' (by cases h : a.rank <;> simp [join, h, MutRank.max]) (Bool.and_self _) (Bool.or_self _)
    (Bool.or_self _) (Bool.or_self _)

theorem join_normal {a b : SlotMode} (ha : a.Normal) (hb : b.Normal) : (a.join b).Normal := by
  obtain ⟨ra, _, _, _, wa⟩ := a
  obtain ⟨rb, _, _, _, wb⟩ := b
  cases ra <;> cases rb <;> simp_all [Normal, join, MutRank.max]

/-- `b` promises no more than `a`. -/
def Le (a b : SlotMode) : Prop := a.join b = b

theorem le_refl (a : SlotMode) : a.Le a := join_idem a

theorem le_trans {a b c : SlotMode} (h₁ : a.Le b) (h₂ : b.Le c) : a.Le c := by
  unfold Le at *
  rw [← h₂, ← join_assoc, h₁]

theorem le_antisymm {a b : SlotMode} (h₁ : a.Le b) (h₂ : b.Le a) : a = b := by
  unfold Le at *
  rw [← h₂, join_comm, h₁]

theorem le_join_left (a b : SlotMode) : a.Le (a.join b) := by
  unfold Le
  rw [← join_assoc, join_idem]

theorem le_join_right (a b : SlotMode) : b.Le (a.join b) := join_comm a b ▸ le_join_left b a

theorem join_least {a b c : SlotMode} (h₁ : a.Le c) (h₂ : b.Le c) : (a.join b).Le c := by
  unfold Le at *
  rw [join_assoc, h₂, h₁]

/-- What a slot allows, field by field. -/
theorem le_iff (a b : SlotMode) : a.Le b ↔
    a.rank.max b.rank = b.rank ∧ (b.borrow = true → a.borrow = true) ∧
      (a.unique = true → b.unique = true) ∧ (a.read = true → b.read = true) ∧
      (a.mayWriteRef = true → b.mayWriteRef = true) := by
  obtain ⟨ra, ba, ua, da, wa⟩ := a
  obtain ⟨rb, bb, ub, db, wb⟩ := b
  simp only [Le, join, mk.injEq]
  cases ba <;> cases bb <;> cases ua <;> cases ub <;> cases da <;> cases db <;> cases wa <;>
    cases wb <;> simp

theorem Le.isMut {a b : SlotMode} (h : a.Le b) (ha : a.isMut = true) : b.isMut = true := by
  have h := ((le_iff a b).1 h).1
  unfold SlotMode.isMut at *
  cases hr : a.rank <;> cases hb : b.rank <;> simp_all [MutRank.max]

/-- `UNKNOWN` is above every slot that does not consume its argument. A `unique` slot is not below
it: an argument for it is checked for uniqueness at the call, whichever candidate runs. -/
theorem le_unknown (m : SlotMode) : m.Le unknown ↔ m.unique = false := by
  rw [le_iff]
  cases m.rank <;> cases m.unique <;> simp [unknown, MutRank.max]

/-- A `const shared` argument accepted for the join is accepted by both callees. -/
theorem allowsFrozen_join (a b : SlotMode) :
    (a.join b).allowsFrozen = (a.allowsFrozen && b.allowsFrozen) := by
  obtain ⟨ra, ba, ua, _, _⟩ := a
  obtain ⟨rb, bb, ub, _, _⟩ := b
  cases ra <;> cases rb <;> cases ba <;> cases bb <;> cases ua <;> cases ub <;> rfl

/-- If either callee consumes the argument, so does the join: the variable is moved. -/
theorem consumesUnique_join {a b : SlotMode} (h : a.consumesUnique = true) :
    (a.join b).consumesUnique = true := by
  simp only [consumesUnique, join, Bool.and_eq_true, Bool.not_eq_true'] at *
  simp [h.1, h.2]

/-- `allowsFrozen` is exactly the `const borrowed` cell of the capability grid. -/
theorem allowsFrozen_iff (m : SlotMode) :
    m.allowsFrozen = true ↔ m.toCapability = .constBorrowed := by
  obtain ⟨r, b, u, d, w⟩ := m
  cases r <;> cases b <;> cases u <;> decide +revert

end SlotMode

/-! ### What a call does to its argument's ownership -/

/-- The ownership of an argument's graph after the call (`CallTransfer` steps 4 and 5): a slot that
keeps its argument shares it; a slot that may store a reference in it, or a callee that reaches
global state through a `mut` slot, leaves it with possible aliases; other slots do not change
it. -/
def SlotMode.ownAfter (hermetic : Bool) (m : SlotMode) (o : Own) : Own :=
  if !m.borrow && !m.unique then .shared
  else if m.isMut && (m.mayWriteRef || !hermetic) then o.meet .localFresh
  else o

namespace SlotMode

/-- A `const borrowed` slot leaves a unique argument unique, so it can still be frozen. -/
theorem ownAfter_const {h : Bool} {m : SlotMode} (hm : m.isMut = false) (hb : m.borrow = true)
    (o : Own) : m.ownAfter h o = o := by
  simp [ownAfter, hm, hb]

/-- So does a callee with no access to global state that writes only scalars. -/
theorem ownAfter_scalar_writes {m : SlotMode} (hb : m.borrow = true)
    (hw : m.mayWriteRef = false) (o : Own) : m.ownAfter true o = o := by
  simp [ownAfter, hb, hw]

/-- A call never makes its argument more unique. -/
theorem ownAfter_le (h : Bool) (m : SlotMode) (o : Own) : (m.ownAfter h o).rank ≤ o.rank := by
  unfold ownAfter
  split
  · exact Nat.zero_le _
  · split
    · cases o <;> decide
    · exact Nat.le_refl _

/-- The transfer is monotone: a larger contract and a less unique argument give a less unique
result, for slots that do not consume the argument. -/
theorem ownAfter_mono {h : Bool} {a b : SlotMode} {o o' : Own} (hle : a.Le b)
    (hub : b.unique = false) (ho : o'.rank ≤ o.rank) :
    (b.ownAfter h o').rank ≤ (a.ownAfter h o).rank := by
  have hm := hle.isMut
  obtain ⟨_, hb, hu, _, hw⟩ := (le_iff a b).1 hle
  have hua : a.unique = false := by
    cases h : a.unique with
    | false => rfl
    | true => rw [hu h] at hub; cases hub
  have hweak : (a.isMut && (a.mayWriteRef || !h)) = true →
      (b.isMut && (b.mayWriteRef || !h)) = true := by
    simp only [Bool.and_eq_true, Bool.or_eq_true]
    exact fun ⟨h₁, h₂⟩ => ⟨hm h₁, h₂.imp hw id⟩
  have hmeet : ∀ {o o' : Own}, o'.rank ≤ o.rank →
      (o'.meet .localFresh).rank ≤ (o.meet .localFresh).rank := by
    intro o o' h; cases o <;> cases o' <;> revert h <;> decide
  have hdown : (o'.meet .localFresh).rank ≤ o'.rank := by cases o' <;> decide
  unfold ownAfter
  rw [hub, hua]
  by_cases hbb : b.borrow = true
  · simp only [hbb, hb hbb, Bool.not_true, Bool.false_and, Bool.false_eq_true, ite_false]
    split
    · split
      · exact hmeet ho
      · exact Nat.le_trans hdown ho
    · next hn =>
      split
      · next hy => exact absurd (hweak hy) hn
      · exact ho
  · simp [hbb, Own.rank]

/-! ### A call that may reach several callees -/

/-- The contract checked for a slot of a call whose callee is one of `ms`. -/
def joinAll (m : SlotMode) (ms : List SlotMode) : SlotMode := ms.foldl join m

theorem le_joinAll : ∀ (ms : List SlotMode) (m x : SlotMode), x = m ∨ x ∈ ms →
    x.Le (joinAll m ms)
  | [], m, x, h => by
    rcases h with rfl | h
    · exact le_refl _
    · cases h
  | y :: ms, m, x, h => by
    have hstep := le_joinAll ms (m.join y)
    rcases h with rfl | h
    · exact le_trans (le_join_left _ y) (hstep _ (.inl rfl))
    · rcases List.mem_cons.1 h with rfl | h
      · exact le_trans (le_join_right m _) (hstep _ (.inl rfl))
      · exact hstep x (.inr h)

/-- **Dispatch is sound**: whichever candidate runs, it does no more to its argument than the
join that the call was checked against. -/
theorem dispatch_sound {h : Bool} {m x : SlotMode} {ms : List SlotMode} (hx : x = m ∨ x ∈ ms)
    (hu : (joinAll m ms).unique = false) (o : Own) :
    ((joinAll m ms).allowsFrozen = true → x.allowsFrozen = true) ∧
      (x.isMut = true → (joinAll m ms).isMut = true) ∧
      ((joinAll m ms).ownAfter h o).rank ≤ (x.ownAfter h o).rank := by
  have hle := le_joinAll ms m x hx
  refine ⟨fun hf => ?_, hle.isMut, ownAfter_mono hle hu (Nat.le_refl _)⟩
  have := allowsFrozen_join x (joinAll m ms)
  rw [show x.join _ = _ from hle, hf] at this
  exact (Bool.and_eq_true_iff.1 this.symm).1

end SlotMode

/-! ### Where a callback's result goes -/

/-- `CallbackReturnSink`; a `BitSet` of parameters is a bit mask. -/
inductive Sink where
  | discarded | returned | receiver | escaped
  | params (mask : Nat)
  deriving DecidableEq, Repr

def Sink.join : Sink → Sink → Sink
  | .discarded, b => b
  | a, .discarded => a
  | .params a, .params b => .params (a ||| b)
  | .returned, .returned => .returned
  | .receiver, .receiver => .receiver
  | _, _ => .escaped

theorem Sink.join_comm (a b : Sink) : a.join b = b.join a := by
  cases a <;> cases b <;> simp [join, Nat.or_comm]
theorem Sink.join_assoc (a b c : Sink) : (a.join b).join c = a.join (b.join c) := by
  cases a <;> cases b <;> cases c <;> simp [join, Nat.or_assoc]
theorem Sink.join_idem (a : Sink) : a.join a = a := by cases a <;> simp [join]
theorem Sink.join_escaped (a : Sink) : a.join .escaped = .escaped := by cases a <;> rfl

/-! ### What a call returns -/

/-- `ReturnRecipe`, with the fields its join reads. A `BitSet` is a bit mask, and a projection's
literal index is `none` when the candidates disagree. -/
inductive Recipe where
  | immutable
  | fresh (args : Nat) (recv skipElems aliases : Bool)
  | cursorView
  | borrowView
  | projection (recv : Bool) (args : Nat) (index : Option Nat) (preserveUnique : Bool)
  | flow (known this : Bool) (args : Nat) (ext pureFresh : Bool)
  | external (recv : Bool) (args : Nat)
  deriving DecidableEq, Repr

namespace Recipe

/-- `ReturnRecipe.collectMentioned`: the arguments the result may alias. -/
def args : Recipe → Nat
  | .immutable | .cursorView | .borrowView => 0
  | .fresh a .. | .projection _ a .. | .flow _ _ a .. | .external _ a => a

/-- Whether the result may alias the receiver. -/
def recv : Recipe → Bool
  | .immutable => false
  | .cursorView | .borrowView => true
  | .fresh _ r .. | .projection r .. | .external r _ => r
  | .flow known this .. => this || !known

/-- `ReturnRecipe.join`. -/
def join : Recipe → Recipe → Recipe
  | .immutable, b => b
  | a, .immutable => a
  | .fresh a r s l, .fresh a' r' s' l' => .fresh (a ||| a') (r || r') (s && s') (l || l')
  | .projection r a i p, .projection r' a' i' p' =>
    .projection (r || r') (a ||| a') (if i = i' then i else none) (p && p')
  | .flow k t a e p, .flow k' t' a' e' p' =>
    .flow (k && k') (t || t') (a ||| a') (e || e') (p && p')
  | .cursorView, .cursorView => .cursorView
  | .borrowView, .borrowView => .borrowView
  | a, b => .external (a.recv || b.recv) (a.args ||| b.args)

theorem join_idem (a : Recipe) : a.join a = a := by cases a <;> simp [join, recv, args]

theorem join_comm (a b : Recipe) : a.join b = b.join a := by
  cases a <;> cases b <;>
    simp [join, recv, args, Nat.or_comm, Bool.or_comm, Bool.and_comm] <;> grind

theorem args_join (a b : Recipe) : (a.join b).args = a.args ||| b.args := by
  cases a <;> cases b <;> simp [join, args]

theorem recv_join (a b : Recipe) : (a.join b).recv = (a.recv || b.recv) := by
  cases a <;> cases b <;> simp [join, recv] <;> grind

theorem join_assoc (a b c : Recipe) : (a.join b).join c = a.join (b.join c) := by
  cases a <;> cases b <;> cases c <;>
    simp [join, recv, args, Nat.or_assoc, Bool.or_assoc, Bool.and_assoc] <;> grind

/-- **The join of return recipes is sound**: an argument, or the receiver, that either callee's
result may alias is one the joined recipe says it may. -/
theorem join_mentions (a b : Recipe) (i : Nat) :
    (a.args.testBit i = true → (a.join b).args.testBit i = true) ∧
      (a.recv = true → (a.join b).recv = true) := by
  rw [args_join, recv_join]
  exact ⟨fun h => by simp [h], fun h => by simp [h]⟩

end Recipe

end BabbleFormal
