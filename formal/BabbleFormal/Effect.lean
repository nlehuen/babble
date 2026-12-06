/-
  BabbleFormal.Effect
  Formalization of Babble's 5-point OPAL Purity lattice (matching `Purity.java`)
  and `EffectSet` extended with `@THREADSAFE` (BIP043-D3, BIP017 `fn calling f`).
-/
namespace BabbleFormal

inductive Purity where
  | pure
  | sideEffectFree
  | contextuallyPure
  | contextuallySEF
  | impure
  deriving DecidableEq, Repr

def Purity.bits : Purity → Bool × Bool × Bool
  | .pure             => (false, false, false)
  | .sideEffectFree   => (false, true,  false)
  | .contextuallyPure => (true,  false, false)
  | .contextuallySEF  => (true,  true,  false)
  | .impure           => (true,  true,  true)

def Purity.ofBits : Bool → Bool → Bool → Purity
  | _,     _,     true  => .impure
  | true,  true,  false => .contextuallySEF
  | true,  false, false => .contextuallyPure
  | false, true,  false => .sideEffectFree
  | false, false, false => .pure

def Purity.join (a b : Purity) : Purity :=
  let (m1, v1, i1) := a.bits
  let (m2, v2, i2) := b.bits
  Purity.ofBits (m1 || m2) (v1 || v2) (i1 || i2)

def Purity.le (a b : Purity) : Prop := a.join b = b

theorem Purity.join_comm (a b : Purity) : a.join b = b.join a := by
  cases a <;> cases b <;> rfl

theorem Purity.join_assoc (a b c : Purity) : (a.join b).join c = a.join (b.join c) := by
  cases a <;> cases b <;> cases c <;> rfl

theorem Purity.join_idem (a : Purity) : a.join a = a := by
  cases a <;> rfl

theorem Purity.le_refl (a : Purity) : a.le a :=
  Purity.join_idem a

theorem Purity.le_trans {a b c : Purity} (h1 : a.le b) (h2 : b.le c) : a.le c := by
  unfold Purity.le at *
  rw [← h2, ← Purity.join_assoc, h1]

theorem Purity.le_antisymm {a b : Purity} (h1 : a.le b) (h2 : b.le a) : a = b := by
  unfold Purity.le at *
  rw [← h1, Purity.join_comm, h2]

-- ============================================================================
-- EffectSet with @THREADSAFE (BIP043-D3, BIP017, BIP053)
-- ============================================================================

structure EffectSummary where
  hermetic      : Bool
  deterministic : Bool
  nothrow       : Bool
  terminating   : Bool
  threadsafe    : Bool
  mutThis       : Bool
  borrowThis    : Bool
  uniqueResult  : Bool
  deriving DecidableEq, Repr

/-- Whether a callable with `actual` satisfies a required slot `req` (matching
    `EffectSet.satisfies` + covariant `@THREADSAFE` in BIP043 §4.2). -/
def EffectSummary.satisfies (actual req : EffectSummary) : Bool :=
  (!req.hermetic || actual.hermetic)
  && (!req.deterministic || actual.deterministic)
  && (!req.nothrow || actual.nothrow)
  && (!req.terminating || actual.terminating)
  && (!req.threadsafe || actual.threadsafe)
  && (!req.borrowThis || actual.borrowThis)
  && (!req.uniqueResult || actual.uniqueResult)
  && (!actual.mutThis || req.mutThis)
  -- Contravariant receiver capability: const shared (`!borrowThis && !mutThis`)
  -- cannot satisfy `mut shared` (`req.mutThis`), matching `EffectSet.java:309`.
  && !(!actual.borrowThis && !actual.mutThis && req.mutThis)

/-- Intersection of guarantees across control-flow branches (matching `EffectSet.intersect`). -/
def EffectSummary.intersect (a b : EffectSummary) : EffectSummary :=
  { hermetic      := a.hermetic && b.hermetic
    deterministic := a.deterministic && b.deterministic
    nothrow       := a.nothrow && b.nothrow
    terminating   := a.terminating && b.terminating
    threadsafe    := a.threadsafe && b.threadsafe
    mutThis       := a.mutThis || b.mutThis
    borrowThis    := a.borrowThis && b.borrowThis
    uniqueResult  := a.uniqueResult && b.uniqueResult }

/-- Higher-order `fn calling f` instantiation (BIP017 + BIP043 §4.1):
    combining outer HOF body guarantees with callback `cb` guarantees. -/
def EffectSummary.callingCompose (body cb : EffectSummary) : EffectSummary :=
  { hermetic      := body.hermetic && cb.hermetic
    deterministic := body.deterministic && cb.deterministic
    nothrow       := body.nothrow && cb.nothrow
    terminating   := body.terminating && cb.terminating
    threadsafe    := body.threadsafe && cb.threadsafe
    mutThis       := body.mutThis
    borrowThis    := body.borrowThis
    uniqueResult  := body.uniqueResult }

theorem EffectSummary.satisfies_refl (e : EffectSummary) : e.satisfies e = true := by
  cases e with
  | mk h d n t ts m b u =>
    cases h <;> cases d <;> cases n <;> cases t <;> cases ts <;> cases m <;> cases b <;> cases u <;> rfl

theorem EffectSummary.satisfies_trans {a b c : EffectSummary}
    (hab : a.satisfies b = true) (hbc : b.satisfies c = true) :
    a.satisfies c = true := by
  cases a with | mk h1 d1 n1 t1 ts1 m1 b1 u1 =>
  cases b with | mk h2 d2 n2 t2 ts2 m2 b2 u2 =>
  cases c with | mk h3 d3 n3 t3 ts3 m3 b3 u3 =>
  simp only [satisfies, Bool.and_eq_true, Bool.or_eq_true, Bool.not_eq_true'] at *
  rcases hab with ⟨⟨⟨⟨⟨⟨⟨⟨ha1, ha2⟩, ha3⟩, ha4⟩, ha5⟩, ha6⟩, ha7⟩, ha8⟩, ha9⟩
  rcases hbc with ⟨⟨⟨⟨⟨⟨⟨⟨hb1, hb2⟩, hb3⟩, hb4⟩, hb5⟩, hb6⟩, hb7⟩, hb8⟩, hb9⟩
  refine ⟨⟨⟨⟨⟨⟨⟨⟨?_, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩
  · cases h3 <;> cases h2 <;> simp_all
  · cases d3 <;> cases d2 <;> simp_all
  · cases n3 <;> cases n2 <;> simp_all
  · cases t3 <;> cases t2 <;> simp_all
  · cases ts3 <;> cases ts2 <;> simp_all
  · cases b3 <;> cases b2 <;> simp_all
  · cases u3 <;> cases u2 <;> simp_all
  · cases m1 <;> cases m2 <;> simp_all
  · cases b1 <;> cases m1 <;> cases m3 <;> cases b2 <;> cases m2 <;> simp_all

/-- `@THREADSAFE` is covariant: strengthening `threadsafe` to `true` yields a subtype. -/
theorem EffectSummary.threadsafe_covariant (e : EffectSummary) :
    ({ e with threadsafe := true }).satisfies e = true := by
  cases e with
  | mk h d n t ts m b u =>
    cases h <;> cases d <;> cases n <;> cases t <;> cases ts <;> cases m <;> cases b <;> cases u <;> rfl

/-- Branch intersection never over-claims any positive effect (including `@THREADSAFE`). -/
theorem EffectSummary.intersect_sub_left (a b : EffectSummary)
    (h_compat : !(!a.borrowThis && !a.mutThis && b.mutThis) = true) :
    a.satisfies (a.intersect b) = true := by
  cases a with | mk h1 d1 n1 t1 ts1 m1 b1 u1 =>
  cases b with | mk h2 d2 n2 t2 ts2 m2 b2 u2 =>
  simp only [satisfies, intersect, Bool.and_eq_true, Bool.or_eq_true, Bool.not_eq_true'] at *
  refine ⟨⟨⟨⟨⟨⟨⟨⟨?_, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩
  · cases h1 <;> cases h2 <;> simp
  · cases d1 <;> cases d2 <;> simp
  · cases n1 <;> cases n2 <;> simp
  · cases t1 <;> cases t2 <;> simp
  · cases ts1 <;> cases ts2 <;> simp
  · cases b1 <;> cases b2 <;> simp
  · cases u1 <;> cases u2 <;> simp
  · cases m1 <;> cases m2 <;> simp
  · cases b1 <;> cases m1 <;> cases m2 <;> simp_all

/-- `fn calling f` is monotone in the callback's `@THREADSAFE` and purity guarantees. -/
theorem EffectSummary.callingCompose_monotone_cb (body cb1 cb2 : EffectSummary)
    (hcb : cb1.satisfies cb2 = true) :
    (body.callingCompose cb1).satisfies (body.callingCompose cb2) = true := by
  cases body with | mk hb db nb tb tsb mb bb ub =>
  cases cb1 with | mk h1 d1 n1 t1 ts1 m1 b1 u1 =>
  cases cb2 with | mk h2 d2 n2 t2 ts2 m2 b2 u2 =>
  simp only [satisfies, callingCompose, Bool.and_eq_true, Bool.or_eq_true, Bool.not_eq_true'] at *
  rcases hcb with ⟨⟨⟨⟨⟨⟨⟨⟨hc1, hc2⟩, hc3⟩, hc4⟩, hc5⟩, _⟩, _⟩, _⟩, _⟩
  refine ⟨⟨⟨⟨⟨⟨⟨⟨?_, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩
  · cases hb <;> cases h1 <;> cases h2 <;> simp_all
  · cases db <;> cases d1 <;> cases d2 <;> simp_all
  · cases nb <;> cases n1 <;> cases n2 <;> simp_all
  · cases tb <;> cases t1 <;> cases t2 <;> simp_all
  · cases tsb <;> cases ts1 <;> cases ts2 <;> simp_all
  · cases bb <;> simp
  · cases ub <;> simp
  · cases mb <;> simp
  · cases bb <;> cases mb <;> simp

end BabbleFormal
