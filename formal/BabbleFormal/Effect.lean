/-
  BabbleFormal.Effect
  Formalization of Babble's 5-point OPAL Purity lattice (matching `Purity.java`)
  and `EffectSet` (matching `org.babblelang.analysis.model.EffectSet`), including:
    1. Exact constructor normalization (`pure`, `hermetic`, `deterministic`, `io`,
       `explicitVolatile`, `mutThis`, `borrowThis`, `explicitSharedThis`).
    2. Cross-hierarchy equivalence theorem (`receiverSatisfies_iff_contravariant_transfer`):
       `EffectSet.java:307-319`'s receiver check is equivalent to contravariant
       `Capability.implicitTransfer` on `{const, mut} × {borrowed, shared}`.
    3. Exact characterization of why `fn shared` (`constShared`) and `fn mut` (`mutBorrowed`)
       have no common receiver capability lower bound (`no_common_receiver_for_constShared_and_mut`),
       explaining the exact boundary condition on `EffectSet.intersect`.
    4. Exact `combineForwarded` (`fn calling f`, `EffectSet.java:399-442`) where `!cb.hermetic`
       strips `hermetic`, `pure`, AND `deterministic`, with monotonicity and normalization proofs.
-/
import BabbleFormal.Capability

namespace BabbleFormal

-- ============================================================================
-- 1. Five-Point OPAL Purity Join-Semilattice (`Purity.java`)
-- ============================================================================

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
-- 2. Normalized `EffectSet` Model (`EffectSet.java:78-442`)
-- ============================================================================

structure EffectSummary where
  pure               : Bool
  hermetic           : Bool
  deterministic      : Bool
  nothrow            : Bool
  terminating        : Bool
  threadsafe         : Bool
  mutThis            : Bool
  borrowThis         : Bool
  explicitSharedThis : Bool
  uniqueResult       : Bool
  io                 : Bool
  explicitVolatile   : Bool
  deriving DecidableEq, Repr

/-- Exact constructor normalization matching `EffectSet.java:97-122`. -/
def EffectSummary.normalize (e : EffectSummary) : EffectSummary :=
  let p1 := !e.io && !e.mutThis && e.pure
  let h1 := !e.io && (e.explicitVolatile || e.pure || e.hermetic)
  let d1 := !e.io && !e.explicitVolatile && e.deterministic
  { pure               := p1
    hermetic           := h1
    deterministic      := d1
    nothrow            := e.nothrow
    terminating        := e.terminating
    threadsafe         := e.threadsafe
    mutThis            := e.mutThis
    borrowThis         := e.borrowThis && !e.explicitSharedThis
    explicitSharedThis := e.explicitSharedThis
    uniqueResult       := e.uniqueResult
    io                 := e.io
    explicitVolatile   := !e.io && e.explicitVolatile }

def EffectSummary.isNormalized (e : EffectSummary) : Bool :=
  e.normalize == e

/-- Effective receiver capability in `{const, mut} × {borrowed, shared}`:
    `borrowThis = true` means `this` is frame-borrowed (`constBorrowed` / `mutBorrowed`),
    `borrowThis = false` means `this` may escape as shared (`constShared` / `mutShared`). -/
def EffectSummary.effReceiverCap (e : EffectSummary) : Capability :=
  Capability.of (if e.mutThis then .mut else .const)
                (if e.borrowThis then .borrowed else .shared)

/-- Receiver-only satisfaction clauses from `EffectSet.java:307-319`. -/
def EffectSummary.receiverSatisfies (actual req : EffectSummary) : Bool :=
  (!req.borrowThis || actual.borrowThis)
  && (!actual.mutThis || req.mutThis)
  && !(!actual.borrowThis && !actual.mutThis && req.mutThis)

/-- Full callable satisfaction matching `EffectSet.satisfies` (`EffectSet.java:303-320`)
    plus `@TERMINATING` and `@THREADSAFE`. -/
def EffectSummary.satisfies (actual req : EffectSummary) : Bool :=
  (!req.pure || actual.pure)
  && (!req.hermetic || actual.hermetic)
  && (!req.deterministic || actual.deterministic)
  && (!req.nothrow || actual.nothrow)
  && (!req.terminating || actual.terminating)
  && (!req.threadsafe || actual.threadsafe)
  && (!req.uniqueResult || actual.uniqueResult)
  && actual.receiverSatisfies req

/-- Branch intersection matching `EffectSet.intersect` (`EffectSet.java:325-362`). -/
def EffectSummary.intersect (a b : EffectSummary) : EffectSummary :=
  let commonPure := (a.pure && b.pure) && !(a.mutThis || b.mutThis)
  let commonHerm := a.hermetic && b.hermetic
  let commonDet  := a.deterministic && b.deterministic
  let eitherMut  := a.mutThis || b.mutThis
  let eitherIO   := a.io || b.io || !commonHerm
  let eitherVol  := !eitherIO && (a.explicitVolatile || b.explicitVolatile || (commonHerm && !commonDet))
  let sharedThis := a.explicitSharedThis || b.explicitSharedThis
  EffectSummary.normalize
    { pure               := commonPure
      hermetic           := commonHerm
      deterministic      := commonDet
      nothrow            := a.nothrow && b.nothrow
      terminating        := a.terminating && b.terminating
      threadsafe         := a.threadsafe && b.threadsafe
      mutThis            := eitherMut
      borrowThis         := a.borrowThis && b.borrowThis
      explicitSharedThis := sharedThis
      uniqueResult       := a.uniqueResult && b.uniqueResult
      io                 := a.io || b.io
      explicitVolatile   := eitherVol }

/-- Higher-order `fn calling f` instantiation matching `EffectSet.combineForwarded`
    (`EffectSet.java:399-442`): note that `!cb.hermetic` strips `hermetic`, `pure`, AND
    `deterministic`! -/
def EffectSummary.callingCompose (body cb : EffectSummary) : EffectSummary :=
  let combHerm := body.hermetic && cb.hermetic
  let combPure := body.pure && cb.hermetic && cb.pure
  let combDet  := body.deterministic && cb.hermetic && cb.deterministic
  let combIO   := body.io || cb.io || !combHerm
  let combVol  := !combIO && (body.explicitVolatile || (!cb.io && cb.hermetic && !cb.deterministic)
                              || (combHerm && !combDet))
  EffectSummary.normalize
    { pure               := combPure
      hermetic           := combHerm
      deterministic      := combDet
      nothrow            := body.nothrow && cb.nothrow
      terminating        := body.terminating && cb.terminating
      threadsafe         := body.threadsafe && cb.threadsafe
      mutThis            := body.mutThis
      borrowThis         := body.borrowThis
      explicitSharedThis := body.explicitSharedThis
      uniqueResult       := body.uniqueResult
      io                 := combIO
      explicitVolatile   := combVol }

-- ============================================================================
-- 3. Normalization Idempotence & Cross-Hierarchy Bridge Theorems
-- ============================================================================

theorem EffectSummary.normalize_idem (e : EffectSummary) :
    e.normalize.normalize = e.normalize := by
  cases e with
  | mk p h d n t ts m b es u io vol =>
    cases io <;> cases vol <;> cases p <;> cases h <;> cases d <;> cases m <;> cases b <;> cases es <;> rfl

theorem EffectSummary.intersect_isNormalized (a b : EffectSummary) :
    (a.intersect b).isNormalized = true := by
  unfold intersect isNormalized
  rw [normalize_idem]
  exact beq_self_eq_true _

theorem EffectSummary.callingCompose_isNormalized (body cb : EffectSummary) :
    (body.callingCompose cb).isNormalized = true := by
  unfold callingCompose isNormalized
  rw [normalize_idem]
  exact beq_self_eq_true _

/-- Cross-Hierarchy Bridge Theorem (BIP053 §4.4 ↔ `EffectSet.java:307-319`):
    The three boolean receiver clauses in `EffectSet.satisfies` hold **if and only if**
    the required slot's receiver capability (`req.effReceiverCap`) can implicitly transfer
    into the callable's receiver capability (`actual.effReceiverCap`) — i.e., exact
    contravariant receiver capability subtyping! -/
theorem EffectSummary.receiverSatisfies_iff_contravariant_transfer
    (actual req : EffectSummary) :
    actual.receiverSatisfies req = true
      ↔ req.effReceiverCap.canImplicitlyTransfer actual.effReceiverCap := by
  cases ha_m : actual.mutThis <;> cases ha_b : actual.borrowThis <;>
    cases hr_m : req.mutThis <;> cases hr_b : req.borrowThis <;>
    simp [receiverSatisfies, effReceiverCap, ha_m, ha_b, hr_m, hr_b,
          Capability.canImplicitlyTransfer, Capability.implicitTransfer,
          Capability.of, Capability.ownership, Capability.mutability,
          Capability.isMut, Capability.isBorrowed, Capability.isUnique,
          Ownership.leq, Ownership.rank]

/-- Why `EffectSet.intersect` cannot unconditionally be a subtype bound across incompatible
    method receivers: because of Pony's deny invariant (`mutShared ⇏ constShared`),
    there exists NO non-unique receiver capability (`borrowed` or `shared`) that can
    simultaneously satisfy both `constShared` (`fn shared`) and `mutBorrowed` (`fn mut`). -/
theorem no_common_nonunique_receiver_for_constShared_and_mutBorrowed :
    ¬ ∃ c : Capability,
        c.isUnique = false
        ∧ c.canImplicitlyTransfer .constShared
        ∧ c.canImplicitlyTransfer .mutBorrowed := by
  intro ⟨c, hunq, h1, h2⟩
  revert hunq h1 h2
  cases c <;> decide

-- ============================================================================
-- 4. Preorder, Covariance, Intersection, and `fn calling f` Monotonicity
-- ============================================================================

theorem EffectSummary.receiverSatisfies_refl (e : EffectSummary) :
    e.receiverSatisfies e = true := by
  rw [receiverSatisfies_iff_contravariant_transfer]
  exact Capability.implicitTransfer_refl _

theorem EffectSummary.receiverSatisfies_trans {a b c : EffectSummary}
    (hab : a.receiverSatisfies b = true) (hbc : b.receiverSatisfies c = true) :
    a.receiverSatisfies c = true := by
  rw [receiverSatisfies_iff_contravariant_transfer] at *
  exact Capability.implicitTransfer_trans hbc hab

theorem EffectSummary.satisfies_refl (e : EffectSummary) : e.satisfies e = true := by
  have hr := e.receiverSatisfies_refl
  cases hp : e.pure <;> cases hh : e.hermetic <;> cases hd : e.deterministic <;>
    cases hn : e.nothrow <;> cases ht : e.terminating <;> cases hts : e.threadsafe <;>
    cases hu : e.uniqueResult <;>
    simp [satisfies, hp, hh, hd, hn, ht, hts, hu, hr]

private theorem imp_bool_trans {x y z : Bool}
    (h1 : (!y || x) = true) (h2 : (!z || y) = true) : (!z || x) = true := by
  cases x <;> cases y <;> cases z <;> simp_all

theorem EffectSummary.satisfies_trans {a b c : EffectSummary}
    (hab : a.satisfies b = true) (hbc : b.satisfies c = true) :
    a.satisfies c = true := by
  simp only [satisfies, Bool.and_eq_true] at *
  rcases hab with ⟨⟨⟨⟨⟨⟨⟨hp1, hh1⟩, hd1⟩, hn1⟩, ht1⟩, hts1⟩, hu1⟩, hr1⟩
  rcases hbc with ⟨⟨⟨⟨⟨⟨⟨hp2, hh2⟩, hd2⟩, hn2⟩, ht2⟩, hts2⟩, hu2⟩, hr2⟩
  exact ⟨⟨⟨⟨⟨⟨⟨imp_bool_trans hp1 hp2,
               imp_bool_trans hh1 hh2⟩,
              imp_bool_trans hd1 hd2⟩,
             imp_bool_trans hn1 hn2⟩,
            imp_bool_trans ht1 ht2⟩,
           imp_bool_trans hts1 hts2⟩,
          imp_bool_trans hu1 hu2⟩,
         EffectSummary.receiverSatisfies_trans hr1 hr2⟩

/-- `@THREADSAFE` is covariant: strengthening `threadsafe` to `true` yields a subtype. -/
theorem EffectSummary.threadsafe_covariant (e : EffectSummary) :
    ({ e with threadsafe := true }).satisfies e = true := by
  have hrefl := e.satisfies_refl
  simp only [satisfies, receiverSatisfies, Bool.and_eq_true] at hrefl ⊢
  rcases hrefl with ⟨⟨⟨⟨⟨⟨⟨hp, hh⟩, hd⟩, hn⟩, ht⟩, _⟩, hu⟩, hr⟩
  refine ⟨⟨⟨⟨⟨⟨⟨hp, hh⟩, hd⟩, hn⟩, ht⟩, ?_⟩, hu⟩, hr⟩
  cases e.threadsafe <;> rfl

private theorem EffectSummary.normalize_pure_imp (e : EffectSummary) :
    e.normalize.pure = true → e.pure = true := by
  simp only [EffectSummary.normalize]
  cases e.io <;> cases e.mutThis <;> cases e.pure <;> simp

private theorem EffectSummary.normalize_det_imp (e : EffectSummary) :
    e.normalize.deterministic = true → e.deterministic = true := by
  simp only [EffectSummary.normalize]
  cases e.io <;> cases e.explicitVolatile <;> cases e.deterministic <;> simp

private theorem EffectSummary.norm_pure_implies_hermetic {e : EffectSummary}
    (heq : e.normalize = e) (hp : e.pure = true) : e.hermetic = true := by
  have hp_norm : e.normalize.pure = true := by rw [heq]; exact hp
  have hno_io : e.io = false := by
    cases hio : e.io with
    | false => rfl
    | true => simp [EffectSummary.normalize, hio] at hp_norm
  rw [← heq]
  simp [EffectSummary.normalize, hno_io, hp]

/-- On normalized summaries whose receiver capabilities possess a common non-unique lower bound
    (equivalently, neither branch pairs `constShared` `this` with `mut` `this`),
    branch intersection is a valid conservative approximation (`a.satisfies (a.intersect b)`). -/
theorem EffectSummary.intersect_sub_left (a b : EffectSummary)
    (ha_norm : a.isNormalized = true)
    (h_compat : !((!a.borrowThis || b.explicitSharedThis) && !a.mutThis && b.mutThis) = true) :
    a.satisfies (a.intersect b) = true := by
  have ha_eq : a.normalize = a := beq_iff_eq.mp ha_norm
  have ha_es : a.explicitSharedThis = true → a.borrowThis = false := by
    intro hes; rw [← ha_eq]; simp [normalize, hes]
  simp only [satisfies, Bool.and_eq_true]
  refine ⟨⟨⟨⟨⟨⟨⟨?_, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩
  · -- pure:
    cases hp : (a.intersect b).pure with
    | false => rfl
    | true =>
      have hraw := EffectSummary.normalize_pure_imp _ hp
      simp only [Bool.and_eq_true] at hraw
      simp [hraw.1.1]
  · -- hermetic:
    cases ha_h : a.hermetic with
    | true => simp
    | false =>
      have hnp : a.pure = false := by
        cases hpa : a.pure with
        | false => rfl
        | true =>
          have := EffectSummary.norm_pure_implies_hermetic ha_eq hpa
          rw [ha_h] at this; contradiction
      simp [intersect, normalize, ha_h, hnp]
  · -- deterministic:
    cases hd : (a.intersect b).deterministic with
    | false => rfl
    | true =>
      have hraw := EffectSummary.normalize_det_imp _ hd
      simp only [Bool.and_eq_true] at hraw
      simp [hraw.1]
  · simp only [intersect, normalize]; cases a.nothrow <;> cases b.nothrow <;> simp
  · simp only [intersect, normalize]; cases a.terminating <;> cases b.terminating <;> simp
  · simp only [intersect, normalize]; cases a.threadsafe <;> cases b.threadsafe <;> simp
  · simp only [intersect, normalize]; cases a.uniqueResult <;> cases b.uniqueResult <;> simp
  · -- receiverSatisfies:
    simp only [receiverSatisfies, intersect, normalize]
    cases ha_es_b : a.explicitSharedThis <;> cases hb_es_b : b.explicitSharedThis <;>
    cases ha_b : a.borrowThis <;> cases hb_b : b.borrowThis <;>
    cases ha_m : a.mutThis <;> cases hb_m : b.mutThis <;>
    (try (have := ha_es ha_es_b; rw [ha_b] at this; contradiction)) <;>
    simp_all

/-- `fn calling f` (`EffectSet.combineForwarded`) is monotone in the callback's `@THREADSAFE`,
    purity, `nothrow`, and `@TERMINATING` guarantees on normalized summaries. -/
theorem EffectSummary.callingCompose_monotone_cb (body cb1 cb2 : EffectSummary)
    (hb_norm : body.isNormalized = true)
    (hcb1_norm : cb1.isNormalized = true)
    (hcb : cb1.satisfies cb2 = true) :
    (body.callingCompose cb1).satisfies (body.callingCompose cb2) = true := by
  have hb_eq : body.normalize = body := beq_iff_eq.mp hb_norm
  have hc1_eq : cb1.normalize = cb1 := beq_iff_eq.mp hcb1_norm
  have hb_io : body.io = true → body.hermetic = false := by
    intro h; rw [← hb_eq]; simp [normalize, h]
  have hc1_io : cb1.io = true → cb1.hermetic = false := by
    intro h; rw [← hc1_eq]; simp [normalize, h]
  have hb_vol : body.explicitVolatile = true → body.io = false → body.deterministic = false := by
    intro hv hni; rw [← hb_eq]; simp [normalize, hv, hni]
  simp only [satisfies, Bool.and_eq_true] at hcb ⊢
  rcases hcb with ⟨⟨⟨⟨⟨⟨⟨hcp, hch⟩, hcd⟩, hcn⟩, hct⟩, hcts⟩, _⟩, _⟩
  refine ⟨⟨⟨⟨⟨⟨⟨?_, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩, ?_⟩
  · -- pure:
    cases hp2 : (body.callingCompose cb2).pure with
    | false => rfl
    | true =>
      have hraw := EffectSummary.normalize_pure_imp _ hp2
      simp only [Bool.and_eq_true] at hraw
      have h2p : cb2.pure = true := hraw.2
      have h2h : cb2.hermetic = true := hraw.1.2
      have hbp : body.pure = true := hraw.1.1
      have h1p : cb1.pure = true := by simpa [h2p] using hcp
      have h1h : cb1.hermetic = true := by simpa [h2h] using hch
      have hbh : body.hermetic = true := EffectSummary.norm_pure_implies_hermetic hb_eq hbp
      have hbm : body.mutThis = false := by
        cases hm : body.mutThis with
        | false => rfl
        | true => simp [callingCompose, normalize, hm] at hp2
      have hbio_f : body.io = false := by
        cases hi : body.io with
        | false => rfl
        | true => have := hb_io hi; rw [hbh] at this; contradiction
      have hc1io_f : cb1.io = false := by
        cases hi : cb1.io with
        | false => rfl
        | true => have := hc1_io hi; rw [h1h] at this; contradiction
      simp [callingCompose, normalize, hbp, hbh, h1p, h1h, hbm, hbio_f, hc1io_f]
  · -- hermetic:
    cases hh2 : (body.callingCompose cb2).hermetic with
    | false => rfl
    | true =>
      have hbh : body.hermetic = true := by
        cases h : body.hermetic with
        | true => rfl
        | false => simp [callingCompose, normalize, h] at hh2
      have h2h : cb2.hermetic = true := by
        cases h : cb2.hermetic with
        | true => rfl
        | false => simp [callingCompose, normalize, h] at hh2
      have h1h : cb1.hermetic = true := by simpa [h2h] using hch
      have hbio_f : body.io = false := by
        cases hi : body.io with
        | false => rfl
        | true => have := hb_io hi; rw [hbh] at this; contradiction
      have hc1io_f : cb1.io = false := by
        cases hi : cb1.io with
        | false => rfl
        | true => have := hc1_io hi; rw [h1h] at this; contradiction
      simp [callingCompose, normalize, hbh, h1h, hbio_f, hc1io_f]
  · -- deterministic:
    cases hd2 : (body.callingCompose cb2).deterministic with
    | false => rfl
    | true =>
      have hraw := normalize_det_imp _ hd2
      simp only [Bool.and_eq_true] at hraw
      have h2d : cb2.deterministic = true := hraw.2
      have h2h : cb2.hermetic = true := hraw.1.2
      have hbd : body.deterministic = true := hraw.1.1
      have hbh : body.hermetic = true := by
        cases h : body.hermetic with
        | true => rfl
        | false => simp [callingCompose, normalize, h] at hd2
      have h1d : cb1.deterministic = true := by simpa [h2d] using hcd
      have h1h : cb1.hermetic = true := by simpa [h2h] using hch
      have hbio_f : body.io = false := by
        cases hi : body.io with
        | false => rfl
        | true => have := hb_io hi; rw [hbh] at this; contradiction
      have hc1io_f : cb1.io = false := by
        cases hi : cb1.io with
        | false => rfl
        | true => have := hc1_io hi; rw [h1h] at this; contradiction
      have hbvol_f : body.explicitVolatile = false := by
        cases hv : body.explicitVolatile with
        | false => rfl
        | true => have := hb_vol hv hbio_f; rw [hbd] at this; contradiction
      simp [callingCompose, normalize, hbh, hbd, h1h, h1d, hbio_f, hc1io_f, hbvol_f]
  · simp only [callingCompose, normalize]
    cases h0 : body.nothrow <;> cases h1 : cb1.nothrow <;> cases h2 : cb2.nothrow <;> simp_all
  · simp only [callingCompose, normalize]
    cases h0 : body.terminating <;> cases h1 : cb1.terminating <;> cases h2 : cb2.terminating <;> simp_all
  · simp only [callingCompose, normalize]
    cases h0 : body.threadsafe <;> cases h1 : cb1.threadsafe <;> cases h2 : cb2.threadsafe <;> simp_all
  · simp only [callingCompose, normalize]; cases body.uniqueResult <;> simp
  · have hm_eq : (body.callingCompose cb1).mutThis = body.mutThis := rfl
    have hm2_eq : (body.callingCompose cb2).mutThis = body.mutThis := rfl
    have hb1_eq : (body.callingCompose cb1).borrowThis = body.borrowThis := by
      have : (body.callingCompose cb1).borrowThis = (body.borrowThis && !body.explicitSharedThis) := rfl
      have hnorm_b : body.normalize.borrowThis = body.borrowThis := by rw [hb_eq]
      exact this.trans hnorm_b
    have hb2_eq : (body.callingCompose cb2).borrowThis = body.borrowThis := by
      have : (body.callingCompose cb2).borrowThis = (body.borrowThis && !body.explicitSharedThis) := rfl
      have hnorm_b : body.normalize.borrowThis = body.borrowThis := by rw [hb_eq]
      exact this.trans hnorm_b
    simp only [receiverSatisfies, hm_eq, hm2_eq, hb1_eq, hb2_eq]
    exact EffectSummary.receiverSatisfies_refl body

end BabbleFormal
