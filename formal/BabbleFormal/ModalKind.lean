/-
  BabbleFormal.ModalKind
  Formalization of `ModalKindTable` (`Axis.PORTABILITY` = `Send`,
  `Axis.CONTENTION ∧ Axis.PORTABILITY` = `Sync`, matching `ModalKindTable.java`) with:
    1. Exact Java-aligned mode-crossing rules (`EffectSummary.threadsafe` on functions,
       `hasUnsafeMutMethod` allowing `@THREADSAFE mut` methods on `Sync` classes, and
       capability-qualified `javaAxiom` type arguments).
    2. Monotonicity, coinductive post-fixpoints, `Sync <: Send`, and
       `const shared T` (`T <: Send`) ⇒ `Sync`.
    3. Verification of `ModalKindTable.java`'s stateful DFS cycle-detection and
       `!assumed || inProgress.isEmpty` partial-memoization algorithm (`dfsSend`), plus an
       explicit 2-node mutually-recursive counterexample (`naive_unconditional_dfs_cache_corrupts`)
       proving why unguarded DFS caching is unsound.
-/
import BabbleFormal.Capability
import BabbleFormal.Effect

namespace BabbleFormal

inductive Axis where
  | contention   -- Safe concurrent shared reads (deeply immutable or synchronized)
  | portability  -- Safe ownership transfer across threads (`Send`)
  deriving DecidableEq, Repr

/-- Surface types modeled in Layer 1 mode crossing (`ModalKindTable.java:734-1020`).
    Note: `javaAxiom` carries `(Capability × ModalTy)` per type argument so `evalSync`
    checks `qualIsSync` (matching `ModalKindTable.java:988-998`), and `fnTy` carries
    an `EffectSummary` checking `eff.threadsafe` (`ModalKindTable.java:793, 963`). -/
inductive ModalTy where
  | scalar
  | enumTy
  | flagSetTy
  | nominal (id : Nat)
  | collection (elem : ModalTy)
  | mapTy (key val : ModalTy)
  | unionTy (a b : ModalTy)
  | interTy (a b : ModalTy)
  | openIface (extSend extSync : Bool)
  | javaAxiom (axSend axSync : Bool) (args : List (Capability × ModalTy))
  | fnTy (eff : EffectSummary)
  | anyTy
  deriving Repr

/-- Stored field in a Babble class or record. -/
structure FieldDecl where
  isVar : Bool       -- `var` binding (reassignable)
  cap   : Capability -- stored capability (`constShared` or `mutShared`)
  ty    : ModalTy
  deriving Repr

/-- Nominal declaration (record, class, or object) in a closed type table.
    Matches `ModalKindTable.hasUnsafeMutMethod` (`ModalKindTable.java:1058-1075`):
    a `mut` method only disqualifies `Sync` when `!m.threadsafe`. -/
structure NominalDecl where
  methods           : List EffectSummary
  capturesEnclosing : Bool
  fields            : List FieldDecl
  deriving Repr

def NominalDecl.hasUnsafeMutMethod (d : NominalDecl) : Bool :=
  d.methods.any (fun m => m.mutThis && !m.threadsafe)

abbrev CrossEnv := Nat → Bool

/-- Structural `Send` (`Axis.PORTABILITY`) evaluation (`ModalKindTable.sendKindOf`). -/
def evalSend (env : CrossEnv) : ModalTy → Bool
  | .scalar                    => true
  | .enumTy                    => true
  | .flagSetTy                 => true
  | .nominal id                => env id
  | .collection elem           => evalSend env elem
  | .mapTy k v                 => evalSend env k && evalSend env v
  | .unionTy a b               => evalSend env a && evalSend env b
  | .interTy a b               => evalSend env a || evalSend env b
  | .openIface extSend extSync => extSend || extSync
  | .javaAxiom axSend axSync args =>
      (axSend || axSync) && evalSendArgs env args
  | .fnTy eff                  => eff.threadsafe
  | .anyTy                     => false
where
  evalSendArgs (env : CrossEnv) : List (Capability × ModalTy) → Bool
    | []            => true
    | (_, t) :: rest => evalSend env t && evalSendArgs env rest

/-- Mutual structural `Sync` (`Axis.CONTENTION ∧ Axis.PORTABILITY`) and capability-qualified
    `qualIsSync` evaluation (`ModalKindTable.syncKindOf` + `ModalKindTable.isQualSync`,
    `ModalKindTable.java:677-682, 902-1020`). -/
def evalSync (sendEnv syncEnv : CrossEnv) : ModalTy → Bool
  | .scalar                    => true
  | .enumTy                    => true
  | .flagSetTy                 => true
  | .nominal id                => syncEnv id
  | .collection _              => false
  | .mapTy _ _                 => false
  | .unionTy a b               => evalSync sendEnv syncEnv a && evalSync sendEnv syncEnv b
  | .interTy a b               => evalSync sendEnv syncEnv a || evalSync sendEnv syncEnv b
  | .openIface _ extSync       => extSync
  | .javaAxiom _ axSync args   => axSync && evalSyncArgs sendEnv syncEnv args
  | .fnTy eff                  => eff.threadsafe
  | .anyTy                     => false
where
  evalSyncArgs (sendEnv syncEnv : CrossEnv) : List (Capability × ModalTy) → Bool
    | []             => true
    | (c, t) :: rest =>
        (if c.guaranteesDeepImmutability then evalSend sendEnv t else evalSync sendEnv syncEnv t)
        && evalSyncArgs sendEnv syncEnv rest

/-- Capability-qualified `Sync` check (`ModalKindTable.isQualSync`):
    `const shared` / `const unique` reference to ANY `Send` type is `Sync`;
    a `mut` or `const borrowed` reference requires the underlying type itself to be `Sync`. -/
def qualIsSync (sendEnv syncEnv : CrossEnv) (cap : Capability) (ty : ModalTy) : Bool :=
  if cap.guaranteesDeepImmutability then
    evalSend sendEnv ty
  else
    evalSync sendEnv syncEnv ty

/-- One step of the monotone `Send` operator over a table of nominal declarations. -/
def stepSend (table : Nat → Option NominalDecl) (env : CrossEnv) (id : Nat) : Bool :=
  match table id with
  | none => false
  | some d =>
      !d.capturesEnclosing && d.fields.all (fun f => evalSend env f.ty)

/-- One step of the monotone `Sync` operator (`ModalKindTable.syncNodeKind`,
    `ModalKindTable.java:1077-1149`): allows `@THREADSAFE mut` methods (`!d.hasUnsafeMutMethod`). -/
def stepSync (table : Nat → Option NominalDecl) (sendEnv syncEnv : CrossEnv) (id : Nat) : Bool :=
  match table id with
  | none => false
  | some d =>
      !d.capturesEnclosing
      && !d.hasUnsafeMutMethod
      && d.fields.all (fun f => !f.isVar && qualIsSync sendEnv syncEnv f.cap f.ty)

def gfpIter (F : CrossEnv → CrossEnv) : Nat → CrossEnv
  | 0     => fun _ => true
  | k + 1 => F (gfpIter F k)

def envLe (e1 e2 : CrossEnv) : Prop :=
  ∀ id, e1 id = true → e2 id = true

-- ============================================================================
-- 1. Monotonicity, Java-Axiom Soundness, & Greatest-Fixpoint Theorems
-- ============================================================================

private theorem all_mono {α : Type} (p q : α → Bool) (xs : List α)
    (hpq : ∀ x, p x = true → q x = true) :
    xs.all p = true → xs.all q = true := by
  induction xs with
  | nil => intro _; rfl
  | cons x xs ih =>
    simp only [List.all_cons, Bool.and_eq_true]
    intro ⟨hx, hxs⟩
    exact ⟨hpq x hx, ih hxs⟩

theorem evalSend_mono {e1 e2 : CrossEnv} (hle : envLe e1 e2) :
    ∀ t : ModalTy, evalSend e1 t = true → evalSend e2 t = true
  | .scalar, _ => by simp [evalSend]
  | .enumTy, _ => by simp [evalSend]
  | .flagSetTy, _ => by simp [evalSend]
  | .openIface _ _, h => by simpa [evalSend] using h
  | .fnTy _, h => by simpa [evalSend] using h
  | .anyTy, h => by simp [evalSend] at h
  | .nominal id, h => by simp only [evalSend] at h ⊢; exact hle id h
  | .collection e, h => by simp only [evalSend] at h ⊢; exact evalSend_mono hle e h
  | .mapTy k v, h => by
    simp only [evalSend, Bool.and_eq_true] at h ⊢
    exact ⟨evalSend_mono hle k h.1, evalSend_mono hle v h.2⟩
  | .unionTy a b, h => by
    simp only [evalSend, Bool.and_eq_true] at h ⊢
    exact ⟨evalSend_mono hle a h.1, evalSend_mono hle b h.2⟩
  | .interTy a b, h => by
    simp only [evalSend, Bool.or_eq_true] at h ⊢
    cases h with
    | inl ha => exact Or.inl (evalSend_mono hle a ha)
    | inr hb => exact Or.inr (evalSend_mono hle b hb)
  | .javaAxiom axS axSy args, h => by
    simp only [evalSend, Bool.and_eq_true] at h ⊢
    exact ⟨h.1, evalSendArgs_mono hle args h.2⟩
where
  evalSendArgs_mono {e1 e2 : CrossEnv} (hle : envLe e1 e2) :
      ∀ args : List (Capability × ModalTy),
        evalSend.evalSendArgs e1 args = true → evalSend.evalSendArgs e2 args = true
    | [], _ => rfl
    | (_, a) :: as, h => by
      simp only [evalSend.evalSendArgs, Bool.and_eq_true] at h ⊢
      exact ⟨evalSend_mono hle a h.1, evalSendArgs_mono hle as h.2⟩

theorem stepSend_mono (table : Nat → Option NominalDecl) {e1 e2 : CrossEnv} (hle : envLe e1 e2) :
    envLe (stepSend table e1) (stepSend table e2) := by
  intro id h
  unfold stepSend at h ⊢
  cases htab : table id with
  | none => simp [htab] at h
  | some d =>
    simp only [htab, Bool.and_eq_true] at h ⊢
    exact ⟨h.1, all_mono _ _ d.fields (fun f hf => evalSend_mono hle f.ty hf) h.2⟩

theorem gfpIter_antitone (F : CrossEnv → CrossEnv)
    (hmono : ∀ {e1 e2}, envLe e1 e2 → envLe (F e1) (F e2)) :
    ∀ k, envLe (gfpIter F (k + 1)) (gfpIter F k)
  | 0 => fun _ _ => rfl
  | k + 1 => hmono (gfpIter_antitone F hmono k)

theorem gfpIter_above_postfixpoint (F : CrossEnv → CrossEnv)
    (hmono : ∀ {e1 e2}, envLe e1 e2 → envLe (F e1) (F e2))
    (e : CrossEnv) (hpost : envLe e (F e)) :
    ∀ k, envLe e (gfpIter F k)
  | 0 => fun _ _ => rfl
  | k + 1 => fun id hid =>
      hmono (gfpIter_above_postfixpoint F hmono e hpost k) id (hpost id hid)

/-- Soundness of `Sync <: Send`: if `syncEnv ≤ sendEnv`, then every `Sync` type is `Send`! -/
theorem evalSync_implies_evalSend {sendEnv syncEnv : CrossEnv}
    (hle : envLe syncEnv sendEnv) :
    ∀ t : ModalTy, evalSync sendEnv syncEnv t = true → evalSend sendEnv t = true
  | .scalar, _ => by simp [evalSend]
  | .enumTy, _ => by simp [evalSend]
  | .flagSetTy, _ => by simp [evalSend]
  | .anyTy, h => by simp [evalSync] at h
  | .nominal id, h => by simp only [evalSync, evalSend] at h ⊢; exact hle id h
  | .collection _, h => by simp [evalSync] at h
  | .mapTy _ _, h => by simp [evalSync] at h
  | .unionTy a b, h => by
    simp only [evalSync, evalSend, Bool.and_eq_true] at h ⊢
    exact ⟨evalSync_implies_evalSend hle a h.1, evalSync_implies_evalSend hle b h.2⟩
  | .interTy a b, h => by
    simp only [evalSync, evalSend, Bool.or_eq_true] at h ⊢
    cases h with
    | inl ha => exact Or.inl (evalSync_implies_evalSend hle a ha)
    | inr hb => exact Or.inr (evalSync_implies_evalSend hle b hb)
  | .openIface _ _, h => by
    simp only [evalSync, evalSend, Bool.or_eq_true] at h ⊢
    exact Or.inr h
  | .javaAxiom _ _ args, h => by
    simp only [evalSync, evalSend, Bool.and_eq_true, Bool.or_eq_true] at h ⊢
    exact ⟨Or.inr h.1, evalSyncArgs_implies_send hle args h.2⟩
  | .fnTy _, h => by simpa [evalSync, evalSend] using h
where
  evalSyncArgs_implies_send {sendEnv syncEnv : CrossEnv} (hle : envLe syncEnv sendEnv) :
      ∀ args : List (Capability × ModalTy),
        evalSync.evalSyncArgs sendEnv syncEnv args = true →
        evalSend.evalSendArgs sendEnv args = true
    | [], _ => rfl
    | (c, t) :: rest, h => by
      simp only [evalSync.evalSyncArgs, evalSend.evalSendArgs, Bool.and_eq_true] at h ⊢
      refine ⟨?_, evalSyncArgs_implies_send hle rest h.2⟩
      split at h
      · exact h.1
      · exact evalSync_implies_evalSend hle t h.1

theorem qualIsSync_implies_evalSend {sendEnv syncEnv : CrossEnv}
    (hle : envLe syncEnv sendEnv) (cap : Capability) (t : ModalTy) :
    qualIsSync sendEnv syncEnv cap t = true → evalSend sendEnv t = true := by
  unfold qualIsSync
  split
  · exact id
  · exact evalSync_implies_evalSend hle t

theorem stepSync_le_stepSend (table : Nat → Option NominalDecl)
    {sendEnv syncEnv : CrossEnv} (hle : envLe syncEnv sendEnv) :
    envLe (stepSync table sendEnv syncEnv) (stepSend table sendEnv) := by
  intro id h
  unfold stepSync at h
  unfold stepSend
  cases htab : table id with
  | none => simp [htab] at h
  | some d =>
    simp only [htab, Bool.and_eq_true] at h ⊢
    refine ⟨h.1.1, ?_⟩
    exact all_mono _ _ d.fields (fun f hf => by
      simp only [Bool.and_eq_true] at hf
      exact qualIsSync_implies_evalSend hle f.cap f.ty hf.2) h.2

/-- Key BIP053 + BIP043 theorem: `const shared T` (with `T <: Send`) is automatically `Sync`! -/
theorem const_shared_send_is_sync (sendEnv syncEnv : CrossEnv) (t : ModalTy)
    (hsend : evalSend sendEnv t = true) :
    qualIsSync sendEnv syncEnv .constShared t = true := by
  simp [qualIsSync, Capability.guaranteesDeepImmutability, hsend]

/-- Java-Axiom Soundness Guard (`ModalKindTable.java:988-998`):
    A `Sync` Java generic container (e.g. `ConcurrentHashMap`) instantiated with a `mut shared`
    type argument that is `Send` (like `list of int`) rather than `Sync` is REJECTED by `evalSync`,
    whereas an instantiation with a `const shared` (`frozen`) `list of int` IS `Sync`! -/
theorem javaAxiom_mut_send_nonsync_rejected (sendEnv syncEnv : CrossEnv) :
    evalSync sendEnv syncEnv (.javaAxiom true true [(.mutShared, .collection .scalar)]) = false
    ∧ evalSync sendEnv syncEnv (.javaAxiom true true [(.constShared, .collection .scalar)]) = true := by
  simp [evalSync, evalSync.evalSyncArgs, evalSend, Capability.guaranteesDeepImmutability]

-- ============================================================================
-- 2. Verification of `ModalKindTable.java`'s Stateful DFS + `assumed` Cache
-- ============================================================================

abbrev MemoCache := Nat → Option Bool

def cachePut (c : MemoCache) (k : Nat) (v : Bool) : MemoCache :=
  fun x => if x = k then some v else c x

/-- True coinductive greatest-fixpoint membership for `stepSend table`:
    `id` is `Send` iff there exists a post-fixpoint `e ≤ stepSend table e` with `e id = true`. -/
def TrueSendGfp (table : Nat → Option NominalDecl) (id : Nat) : Prop :=
  ∃ e : CrossEnv, envLe e (stepSend table e) ∧ e id = true

/-- Pointwise disjunction of two post-fixpoints is again a post-fixpoint (constructive!). -/
theorem postfixpoint_or {table : Nat → Option NominalDecl} {e1 e2 : CrossEnv}
    (h1 : envLe e1 (stepSend table e1)) (h2 : envLe e2 (stepSend table e2)) :
    envLe (fun x => e1 x || e2 x) (stepSend table (fun x => e1 x || e2 x)) := by
  intro x hx
  simp only [Bool.or_eq_true] at hx
  cases hx with
  | inl hx1 =>
    exact stepSend_mono table (fun y hy => by simp [hy]) x (h1 x hx1)
  | inr hx2 =>
    exact stepSend_mono table (fun y hy => by simp [hy]) x (h2 x hx2)

/-- Relative post-fixpoint wrt an active DFS stack `inProgress`:
    every node `x` marked `true` in `e` is either currently assumed on `inProgress`
    or already has all of its `stepSend` obligations satisfied by `e`. -/
def RelPostFix (table : Nat → Option NominalDecl) (inProgress : List Nat) (e : CrossEnv) : Prop :=
  ∀ x, e x = true → x ∈ inProgress ∨ stepSend table e x = true

theorem relPostFix_nil_iff {table : Nat → Option NominalDecl} {e : CrossEnv} :
    RelPostFix table [] e ↔ envLe e (stepSend table e) := by
  constructor
  · intro h x hx
    cases h x hx with
    | inl hmem => cases hmem
    | inr hstep => exact hstep
  · intro h x hx
    exact Or.inr (h x hx)

theorem relPostFix_or {table : Nat → Option NominalDecl} {stk : List Nat} {e1 e2 : CrossEnv}
    (h1 : RelPostFix table stk e1) (h2 : RelPostFix table stk e2) :
    RelPostFix table stk (fun x => e1 x || e2 x) := by
  intro x hx
  simp only [Bool.or_eq_true] at hx
  cases hx with
  | inl hx1 =>
    cases h1 x hx1 with
    | inl hm => exact Or.inl hm
    | inr hs => exact Or.inr (stepSend_mono table (fun y hy => by simp [hy]) x hs)
  | inr hx2 =>
    cases h2 x hx2 with
    | inl hm => exact Or.inl hm
    | inr hs => exact Or.inr (stepSend_mono table (fun y hy => by simp [hy]) x hs)

theorem relPostFix_weaken {table : Nat → Option NominalDecl} {stk1 stk2 : List Nat} {e : CrossEnv}
    (hsub : ∀ x, x ∈ stk1 → x ∈ stk2) (h : RelPostFix table stk1 e) :
    RelPostFix table stk2 e := by
  intro x hx
  cases h x hx with
  | inl hm => exact Or.inl (hsub x hm)
  | inr hs => exact Or.inr hs

/-- Structural evaluation of a `ModalTy` threading a persistent `MemoCache` and `assumed` flag,
    parameterized by the nominal resolver `stepNom`. -/
def dfsTy (stepNom : MemoCache → Nat → Option (Bool × Bool × MemoCache)) :
    MemoCache → ModalTy → Option (Bool × Bool × MemoCache)
  | cache, .scalar          => some (true, false, cache)
  | cache, .enumTy          => some (true, false, cache)
  | cache, .flagSetTy       => some (true, false, cache)
  | cache, .openIface s sy  => some (s || sy, false, cache)
  | cache, .fnTy eff        => some (eff.threadsafe, false, cache)
  | cache, .anyTy           => some (false, false, cache)
  | cache, .nominal id      => stepNom cache id
  | cache, .collection elem => dfsTy stepNom cache elem
  | cache, .mapTy k v =>
      match dfsTy stepNom cache k with
      | none => none
      | some (false, a1, c1) => some (false, a1, c1)
      | some (true, a1, c1) =>
          match dfsTy stepNom c1 v with
          | none => none
          | some (v2, a2, c2) => some (v2, a1 || a2, c2)
  | cache, .unionTy t1 t2 =>
      match dfsTy stepNom cache t1 with
      | none => none
      | some (false, a1, c1) => some (false, a1, c1)
      | some (true, a1, c1) =>
          match dfsTy stepNom c1 t2 with
          | none => none
          | some (v2, a2, c2) => some (v2, a1 || a2, c2)
  | cache, .interTy t1 t2 =>
      match dfsTy stepNom cache t1 with
      | none => none
      | some (true, a1, c1) => some (true, a1, c1)
      | some (false, a1, c1) =>
          match dfsTy stepNom c1 t2 with
          | none => none
          | some (v2, a2, c2) => some (v2, a1 || a2, c2)
  | cache, .javaAxiom axS axSy args =>
      if !(axS || axSy) then
        some (false, false, cache)
      else
        dfsJavaArgs stepNom cache args
where
  dfsJavaArgs (stepNom : MemoCache → Nat → Option (Bool × Bool × MemoCache)) :
      MemoCache → List (Capability × ModalTy) → Option (Bool × Bool × MemoCache)
    | cache, [] => some (true, false, cache)
    | cache, (_, t) :: rest =>
        match dfsTy stepNom cache t with
        | none => none
        | some (false, a1, c1) => some (false, a1, c1)
        | some (true, a1, c1) =>
            match dfsJavaArgs stepNom c1 rest with
            | none => none
            | some (v2, a2, c2) => some (v2, a1 || a2, c2)

/-- Short-circuiting field list walk matching `ModalKindTable.sendNodeKind` (`if (kind.isNever()) break;`). -/
def dfsFields (stepNom : MemoCache → Nat → Option (Bool × Bool × MemoCache)) :
    MemoCache → List FieldDecl → Option (Bool × Bool × MemoCache)
  | cache, [] => some (true, false, cache)
  | cache, f :: fs =>
      match dfsTy stepNom cache f.ty with
      | none => none
      | some (false, a1, cache1) => some (false, a1, cache1)
      | some (true, a1, cache1) =>
          match dfsFields stepNom cache1 fs with
          | none => none
          | some (v2, a2, cache2) => some (v2, a1 || a2, cache2)

/-- Executable stateful DFS matching `ModalKindTable.sendNodeKind` (`ModalKindTable.java:862-900`):
    when `guardCache = true`, caches `(id ↦ verdict)` ONLY when `(!assumed || inProgress.isEmpty)`;
    when `guardCache = false`, models the buggy naive algorithm that caches unconditionally. -/
def dfsNode (guardCache : Bool) (table : Nat → Option NominalDecl) :
    Nat → List Nat → MemoCache → Nat → Option (Bool × Bool × MemoCache)
  | 0, _, _, _ => none
  | fuel + 1, inProgress, cache, id =>
      match cache id with
      | some b => some (b, false, cache)
      | none =>
          if id ∈ inProgress then
            some (true, true, cache)
          else
            match table id with
            | none =>
                some (false, false, cachePut cache id false)
            | some d =>
                if d.capturesEnclosing then
                  some (false, false, cachePut cache id false)
                else
                  match dfsFields (dfsNode guardCache table fuel (id :: inProgress)) cache d.fields with
                  | none => none
                  | some (verdict, assumed, cache1) =>
                      let shouldCache :=
                        if guardCache then (!assumed || inProgress.isEmpty) else true
                      let cache2 := if shouldCache then cachePut cache1 id verdict else cache1
                      let outAssumed := assumed && !inProgress.isEmpty
                      some (verdict, outAssumed, cache2)

-- ============================================================================
-- 2A. Counterexample: Unconditional DFS Caching (`guardCache = false`) Is Unsound!
-- ============================================================================

/-- 2-node mutually recursive counterexample table:
    - Nominal `0` has fields `[nominal 1, anyTy]` (so `0` is NOT `Send` because of `anyTy`!)
    - Nominal `1` has field `[nominal 0]` (so `1` is ALSO NOT `Send` because `0` is not `Send`!) -/
def mutualCycleCounterexampleTable : Nat → Option NominalDecl
  | 0 => some { methods := [], capturesEnclosing := false,
                fields := [{ isVar := false, cap := .constShared, ty := .nominal 1 },
                           { isVar := false, cap := .constShared, ty := .anyTy }] }
  | 1 => some { methods := [], capturesEnclosing := false,
                fields := [{ isVar := false, cap := .constShared, ty := .nominal 0 }] }
  | _ => none

/-- In the true mathematical greatest fixpoint, nominal `1` is NOT `Send`! -/
theorem mutualCycle_node1_not_in_trueGfp :
    ¬ TrueSendGfp mutualCycleCounterexampleTable 1 := by
  intro ⟨e, hpost, he1⟩
  have hs1 := hpost 1 he1
  simp [stepSend, mutualCycleCounterexampleTable, evalSend] at hs1
  have hs0 := hpost 0 hs1
  simp [stepSend, mutualCycleCounterexampleTable, evalSend] at hs0

/-- Yet running naive DFS (`guardCache = false`) on `0` poisons `cache 1 = some true`
    (while `ModalKindTable.java`'s guarded DFS `guardCache = true` leaves `cache 1 = none`
    and subsequently computes `1 ↦ false`)! -/
theorem naive_unconditional_dfs_cache_corrupts :
    (match dfsNode false mutualCycleCounterexampleTable 10 [] (fun _ => none) 0 with
     | some (v0, _, poisonedCache) => (v0, poisonedCache 1)
     | none => (true, none)) = (false, some true)
    ∧
    (match dfsNode true mutualCycleCounterexampleTable 10 [] (fun _ => none) 0 with
     | some (v0, _, cleanCache) =>
         match dfsNode true mutualCycleCounterexampleTable 10 [] cleanCache 1 with
         | some (v1, _, cleanCache2) => (v0, cleanCache 1, v1, cleanCache2 1)
         | none => (true, some true, true, some true)
     | none => (true, some true, true, some true)) = (false, none, false, some false) := by
  decide

-- ============================================================================
-- 2B. General Constructive Soundness Proof for Guarded DFS (`guardCache = true`)
-- ============================================================================

/-- Complete soundness invariant of the persistent memoization cache:
    - Every `some true` entry is genuinely in `TrueSendGfp` (witnessed by a real post-fixpoint).
    - Every `some false` entry is `false` in EVERY post-fixpoint (genuinely outside `TrueSendGfp`). -/
structure CacheSound (table : Nat → Option NominalDecl) (cache : MemoCache) : Prop where
  true_sound  : ∀ id, cache id = some true → TrueSendGfp table id
  false_sound : ∀ id, cache id = some false → ∀ e, envLe e (stepSend table e) → e id = false

theorem cacheSound_empty (table : Nat → Option NominalDecl) :
    CacheSound table (fun _ => none) where
  true_sound  := fun _ h => by contradiction
  false_sound := fun _ h => by contradiction

private theorem cacheSound_put_true {table : Nat → Option NominalDecl} {cache : MemoCache}
    (hcs : CacheSound table cache) {id : Nat} (hgfp : TrueSendGfp table id) :
    CacheSound table (cachePut cache id true) where
  true_sound := fun x hx => by
    unfold cachePut at hx
    by_cases h : x = id
    · subst h; exact hgfp
    · simp [h] at hx; exact hcs.true_sound x hx
  false_sound := fun x hx => by
    unfold cachePut at hx
    by_cases h : x = id
    · subst h; simp at hx
    · simp [h] at hx; exact hcs.false_sound x hx

private theorem cacheSound_put_false {table : Nat → Option NominalDecl} {cache : MemoCache}
    (hcs : CacheSound table cache) {id : Nat}
    (hfalse : ∀ e, envLe e (stepSend table e) → e id = false) :
    CacheSound table (cachePut cache id false) where
  true_sound := fun x hx => by
    unfold cachePut at hx
    by_cases h : x = id
    · subst h; simp at hx
    · simp [h] at hx; exact hcs.true_sound x hx
  false_sound := fun x hx => by
    unfold cachePut at hx
    by_cases h : x = id
    · subst h; exact hfalse
    · simp [h] at hx; exact hcs.false_sound x hx

def ValidTrueWitness (table : Nat → Option NominalDecl) (inProgress : List Nat)
    (assumed : Bool) (P : CrossEnv → Prop) : Prop :=
  ∃ e : CrossEnv,
    P e ∧ RelPostFix table (if assumed then inProgress else []) e

private theorem validWitness_weaken_assumed {table : Nat → Option NominalDecl}
    {stk : List Nat} {a1 a2 : Bool} {P : CrossEnv → Prop}
    (himp : a1 = true → a2 = true)
    (hw : ValidTrueWitness table stk a1 P) :
    ValidTrueWitness table stk a2 P := by
  rcases hw with ⟨e, hp, hrel⟩
  refine ⟨e, hp, ?_⟩
  cases a1 with
  | false =>
    simp only [Bool.false_eq_true, ↓reduceIte] at hrel
    exact relPostFix_weaken (fun _ h => False.elim (List.not_mem_nil h)) hrel
  | true =>
    have ha2 := himp rfl
    simp only [↓reduceIte] at hrel
    simp only [ha2, ↓reduceIte]
    exact hrel

private theorem validWitness_combine {table : Nat → Option NominalDecl}
    {stk : List Nat} {a1 a2 : Bool} {P Q : CrossEnv → Prop}
    (hP_mono : ∀ {e1 e2}, envLe e1 e2 → P e1 → P e2)
    (hQ_mono : ∀ {e1 e2}, envLe e1 e2 → Q e1 → Q e2)
    (hw1 : ValidTrueWitness table stk a1 P)
    (hw2 : ValidTrueWitness table stk a2 Q) :
    ValidTrueWitness table stk (a1 || a2) (fun e => P e ∧ Q e) := by
  have hw1' := validWitness_weaken_assumed (a2 := a1 || a2) (fun h => by simp [h]) hw1
  have hw2' := validWitness_weaken_assumed (a2 := a1 || a2) (fun h => by simp [h]) hw2
  rcases hw1' with ⟨e1, hp1, hr1⟩
  rcases hw2' with ⟨e2, hq2, hr2⟩
  refine ⟨fun x => e1 x || e2 x, ?_, relPostFix_or hr1 hr2⟩
  exact ⟨hP_mono (fun x hx => by simp [hx]) hp1,
         hQ_mono (fun x hx => by simp [hx]) hq2⟩

/-- Contract satisfied by a sound nominal resolver `stepNom` wrt stack `stk`. -/
def NomStepSound (table : Nat → Option NominalDecl) (stk : List Nat)
    (stepNom : MemoCache → Nat → Option (Bool × Bool × MemoCache)) : Prop :=
  ∀ cache id v a cache',
    CacheSound table cache →
    stepNom cache id = some (v, a, cache') →
    CacheSound table cache'
    ∧ (v = true → ValidTrueWitness table stk a (fun e => e id = true))
    ∧ (v = false → ∀ e, envLe e (stepSend table e) → e id = false)

private theorem dfsTy_sound {table : Nat → Option NominalDecl} {stk : List Nat}
    {stepNom : MemoCache → Nat → Option (Bool × Bool × MemoCache)}
    (hnom : NomStepSound table stk stepNom) :
    ∀ (ty : ModalTy) (cache : MemoCache) (v a : Bool) (cache' : MemoCache),
      CacheSound table cache →
      dfsTy stepNom cache ty = some (v, a, cache') →
      CacheSound table cache'
      ∧ (v = true → ValidTrueWitness table stk a (fun e => evalSend e ty = true))
      ∧ (v = false → ∀ e, envLe e (stepSend table e) → evalSend e ty = false)
  | .scalar, cache, v, a, cache', hcs, hcall => by
    simp only [dfsTy, Option.some.injEq, Prod.mk.injEq] at hcall
    rcases hcall with ⟨rfl, rfl, rfl⟩
    refine ⟨hcs, ?_, fun h => Bool.noConfusion h⟩
    exact fun _ => ⟨fun _ => false, rfl, fun _ h => Bool.noConfusion h⟩
  | .enumTy, cache, v, a, cache', hcs, hcall => by
    simp only [dfsTy, Option.some.injEq, Prod.mk.injEq] at hcall
    rcases hcall with ⟨rfl, rfl, rfl⟩
    refine ⟨hcs, ?_, fun h => Bool.noConfusion h⟩
    exact fun _ => ⟨fun _ => false, rfl, fun _ h => Bool.noConfusion h⟩
  | .flagSetTy, cache, v, a, cache', hcs, hcall => by
    simp only [dfsTy, Option.some.injEq, Prod.mk.injEq] at hcall
    rcases hcall with ⟨rfl, rfl, rfl⟩
    refine ⟨hcs, ?_, fun h => Bool.noConfusion h⟩
    exact fun _ => ⟨fun _ => false, rfl, fun _ h => Bool.noConfusion h⟩
  | .openIface s sy, cache, v, a, cache', hcs, hcall => by
    simp only [dfsTy, Option.some.injEq, Prod.mk.injEq] at hcall
    rcases hcall with ⟨rfl, rfl, rfl⟩
    refine ⟨hcs, ?_, ?_⟩
    · intro hv; exact ⟨fun _ => false, by simpa [evalSend] using hv, fun _ h => Bool.noConfusion h⟩
    · intro hv _ _; simpa [evalSend] using hv
  | .fnTy eff, cache, v, a, cache', hcs, hcall => by
    simp only [dfsTy, Option.some.injEq, Prod.mk.injEq] at hcall
    rcases hcall with ⟨rfl, rfl, rfl⟩
    refine ⟨hcs, ?_, ?_⟩
    · intro hv; exact ⟨fun _ => false, by simpa [evalSend] using hv, fun _ h => Bool.noConfusion h⟩
    · intro hv _ _; simpa [evalSend] using hv
  | .anyTy, cache, v, a, cache', hcs, hcall => by
    simp only [dfsTy, Option.some.injEq, Prod.mk.injEq] at hcall
    rcases hcall with ⟨rfl, rfl, rfl⟩
    exact ⟨hcs, fun h => Bool.noConfusion h, fun _ _ _ => rfl⟩
  | .nominal id, cache, v, a, cache', hcs, hcall =>
    hnom cache id v a cache' hcs hcall
  | .collection elem, cache, v, a, cache', hcs, hcall =>
    dfsTy_sound hnom elem cache v a cache' hcs hcall
  | .mapTy k val, cache, v, a, cache', hcs, hcall => by
    simp only [dfsTy] at hcall
    cases h1 : dfsTy stepNom cache k with
    | none => simp [h1] at hcall
    | some r1 =>
      rcases r1 with ⟨v1, a1, c1⟩
      rcases dfsTy_sound hnom k cache v1 a1 c1 hcs h1 with ⟨hcs1, ht1, hf1⟩
      cases v1 with
      | false =>
        simp only [h1, Option.some.injEq, Prod.mk.injEq] at hcall
        rcases hcall with ⟨rfl, rfl, rfl⟩
        refine ⟨hcs1, fun h => Bool.noConfusion h, fun _ e hp => ?_⟩
        simp [evalSend, hf1 rfl e hp]
      | true =>
        simp only [h1] at hcall
        cases h2 : dfsTy stepNom c1 val with
        | none => simp [h2] at hcall
        | some r2 =>
          rcases r2 with ⟨v2, a2, c2⟩
          rcases dfsTy_sound hnom val c1 v2 a2 c2 hcs1 h2 with ⟨hcs2, ht2, hf2⟩
          simp only [h2, Option.some.injEq, Prod.mk.injEq] at hcall
          rcases hcall with ⟨rfl, rfl, rfl⟩
          refine ⟨hcs2, ?_, fun hv2 e hp => by simp [evalSend, hf2 hv2 e hp]⟩
          intro hv2
          rcases validWitness_combine (fun hle => evalSend_mono hle k)
              (fun hle => evalSend_mono hle val) (ht1 rfl) (ht2 hv2) with ⟨E, ⟨h1E, h2E⟩, hr⟩
          exact ⟨E, by simp [evalSend, h1E, h2E], hr⟩
  | .unionTy t1 t2, cache, v, a, cache', hcs, hcall => by
    simp only [dfsTy] at hcall
    cases h1 : dfsTy stepNom cache t1 with
    | none => simp [h1] at hcall
    | some r1 =>
      rcases r1 with ⟨v1, a1, c1⟩
      rcases dfsTy_sound hnom t1 cache v1 a1 c1 hcs h1 with ⟨hcs1, ht1, hf1⟩
      cases v1 with
      | false =>
        simp only [h1, Option.some.injEq, Prod.mk.injEq] at hcall
        rcases hcall with ⟨rfl, rfl, rfl⟩
        refine ⟨hcs1, fun h => Bool.noConfusion h, fun _ e hp => ?_⟩
        simp [evalSend, hf1 rfl e hp]
      | true =>
        simp only [h1] at hcall
        cases h2 : dfsTy stepNom c1 t2 with
        | none => simp [h2] at hcall
        | some r2 =>
          rcases r2 with ⟨v2, a2, c2⟩
          rcases dfsTy_sound hnom t2 c1 v2 a2 c2 hcs1 h2 with ⟨hcs2, ht2, hf2⟩
          simp only [h2, Option.some.injEq, Prod.mk.injEq] at hcall
          rcases hcall with ⟨rfl, rfl, rfl⟩
          refine ⟨hcs2, ?_, fun hv2 e hp => by simp [evalSend, hf2 hv2 e hp]⟩
          intro hv2
          rcases validWitness_combine (fun hle => evalSend_mono hle t1)
              (fun hle => evalSend_mono hle t2) (ht1 rfl) (ht2 hv2) with ⟨E, ⟨h1E, h2E⟩, hr⟩
          exact ⟨E, by simp [evalSend, h1E, h2E], hr⟩
  | .interTy t1 t2, cache, v, a, cache', hcs, hcall => by
    simp only [dfsTy] at hcall
    cases h1 : dfsTy stepNom cache t1 with
    | none => simp [h1] at hcall
    | some r1 =>
      rcases r1 with ⟨v1, a1, c1⟩
      rcases dfsTy_sound hnom t1 cache v1 a1 c1 hcs h1 with ⟨hcs1, ht1, hf1⟩
      cases v1 with
      | true =>
        simp only [h1, Option.some.injEq, Prod.mk.injEq] at hcall
        rcases hcall with ⟨rfl, rfl, rfl⟩
        refine ⟨hcs1, ?_, fun h => Bool.noConfusion h⟩
        intro _
        rcases ht1 rfl with ⟨E, hE1, hr⟩
        exact ⟨E, by simp [evalSend, hE1], hr⟩
      | false =>
        simp only [h1] at hcall
        cases h2 : dfsTy stepNom c1 t2 with
        | none => simp [h2] at hcall
        | some r2 =>
          rcases r2 with ⟨v2, a2, c2⟩
          rcases dfsTy_sound hnom t2 c1 v2 a2 c2 hcs1 h2 with ⟨hcs2, ht2, hf2⟩
          simp only [h2, Option.some.injEq, Prod.mk.injEq] at hcall
          rcases hcall with ⟨rfl, rfl, rfl⟩
          refine ⟨hcs2, ?_, ?_⟩
          · intro hv2
            rcases validWitness_weaken_assumed (a2 := a1 || a2) (fun h => by simp [h]) (ht2 hv2)
              with ⟨E, hE2, hr⟩
            exact ⟨E, by simp [evalSend, hE2], hr⟩
          · intro hv2 e hp
            simp [evalSend, hf1 rfl e hp, hf2 hv2 e hp]
  | .javaAxiom axS axSy args, cache, v, a, cache', hcs, hcall => by
    simp only [dfsTy] at hcall
    cases hax : axS || axSy with
    | false =>
      simp only [hax, Bool.not_false, ↓reduceIte, Option.some.injEq, Prod.mk.injEq] at hcall
      rcases hcall with ⟨rfl, rfl, rfl⟩
      refine ⟨hcs, fun h => Bool.noConfusion h, fun _ _ _ => ?_⟩
      simp [evalSend, hax]
    | true =>
      simp only [hax, Bool.not_true, Bool.false_eq_true, ↓reduceIte] at hcall
      rcases dfsJavaArgs_sound hnom args cache v a cache' hcs hcall with ⟨hcs1, htA, hfA⟩
      refine ⟨hcs1, ?_, fun hv e hp => by simp [evalSend, hfA hv e hp]⟩
      intro hv
      rcases htA hv with ⟨E, hEA, hr⟩
      exact ⟨E, by simp [evalSend, hax, hEA], hr⟩
where
  dfsJavaArgs_sound {table : Nat → Option NominalDecl} {stk : List Nat}
      {stepNom : MemoCache → Nat → Option (Bool × Bool × MemoCache)}
      (hnom : NomStepSound table stk stepNom) :
      ∀ (args : List (Capability × ModalTy)) (cache : MemoCache) (v a : Bool) (cache' : MemoCache),
        CacheSound table cache →
        dfsTy.dfsJavaArgs stepNom cache args = some (v, a, cache') →
        CacheSound table cache'
        ∧ (v = true → ValidTrueWitness table stk a
            (fun e => evalSend.evalSendArgs e args = true))
        ∧ (v = false → ∀ e, envLe e (stepSend table e) →
            evalSend.evalSendArgs e args = false)
    | [], cache, v, a, cache', hcs, hcall => by
      simp only [dfsTy.dfsJavaArgs, Option.some.injEq, Prod.mk.injEq] at hcall
      rcases hcall with ⟨rfl, rfl, rfl⟩
      refine ⟨hcs, ?_, fun h => Bool.noConfusion h⟩
      exact fun _ => ⟨fun _ => false, rfl, fun _ h => Bool.noConfusion h⟩
    | (_, t) :: rest, cache, v, a, cache', hcs, hcall => by
      simp only [dfsTy.dfsJavaArgs] at hcall
      cases h1 : dfsTy stepNom cache t with
      | none => simp [h1] at hcall
      | some r1 =>
        rcases r1 with ⟨v1, a1, c1⟩
        rcases dfsTy_sound hnom t cache v1 a1 c1 hcs h1 with ⟨hcs1, ht1, hf1⟩
        cases v1 with
        | false =>
          simp only [h1, Option.some.injEq, Prod.mk.injEq] at hcall
          rcases hcall with ⟨rfl, rfl, rfl⟩
          refine ⟨hcs1, fun h => Bool.noConfusion h, fun _ e hp => ?_⟩
          simp [evalSend.evalSendArgs, hf1 rfl e hp]
        | true =>
          simp only [h1] at hcall
          cases h2 : dfsTy.dfsJavaArgs stepNom c1 rest with
          | none => simp [h2] at hcall
          | some r2 =>
            rcases r2 with ⟨v2, a2, c2⟩
            rcases dfsJavaArgs_sound hnom rest c1 v2 a2 c2 hcs1 h2 with ⟨hcs2, ht2, hf2⟩
            simp only [h2, Option.some.injEq, Prod.mk.injEq] at hcall
            rcases hcall with ⟨rfl, rfl, rfl⟩
            refine ⟨hcs2, ?_, fun hv2 e hp => by simp [evalSend.evalSendArgs, hf2 hv2 e hp]⟩
            intro hv2
            rcases validWitness_combine (fun hle => evalSend_mono hle t)
                (fun hle => evalSend_mono.evalSendArgs_mono hle rest) (ht1 rfl) (ht2 hv2)
              with ⟨E, ⟨h1E, h2E⟩, hr⟩
            exact ⟨E, by simp [evalSend.evalSendArgs, h1E, h2E], hr⟩

private theorem dfsFields_sound {table : Nat → Option NominalDecl} {stk : List Nat}
    {stepNom : MemoCache → Nat → Option (Bool × Bool × MemoCache)}
    (hnom : NomStepSound table stk stepNom) :
    ∀ (fs : List FieldDecl) (cache : MemoCache) (v a : Bool) (cache' : MemoCache),
      CacheSound table cache →
      dfsFields stepNom cache fs = some (v, a, cache') →
      CacheSound table cache'
      ∧ (v = true → ValidTrueWitness table stk a
          (fun e => fs.all (fun f => evalSend e f.ty) = true))
      ∧ (v = false → ∀ e, envLe e (stepSend table e) →
          fs.all (fun f => evalSend e f.ty) = false)
  | [], cache, v, a, cache', hcs, hcall => by
    simp only [dfsFields, Option.some.injEq, Prod.mk.injEq] at hcall
    rcases hcall with ⟨rfl, rfl, rfl⟩
    refine ⟨hcs, ?_, fun h => Bool.noConfusion h⟩
    exact fun _ => ⟨fun _ => false, rfl, fun _ h => Bool.noConfusion h⟩
  | f :: rest, cache, v, a, cache', hcs, hcall => by
    simp only [dfsFields] at hcall
    cases h1 : dfsTy stepNom cache f.ty with
    | none => simp [h1] at hcall
    | some r1 =>
      rcases r1 with ⟨v1, a1, c1⟩
      rcases dfsTy_sound hnom f.ty cache v1 a1 c1 hcs h1 with ⟨hcs1, ht1, hf1⟩
      cases v1 with
      | false =>
        simp only [h1, Option.some.injEq, Prod.mk.injEq] at hcall
        rcases hcall with ⟨rfl, rfl, rfl⟩
        refine ⟨hcs1, fun h => Bool.noConfusion h, fun _ e hp => ?_⟩
        simp [List.all_cons, hf1 rfl e hp]
      | true =>
        simp only [h1] at hcall
        cases h2 : dfsFields stepNom c1 rest with
        | none => simp [h2] at hcall
        | some r2 =>
          rcases r2 with ⟨v2, a2, c2⟩
          rcases dfsFields_sound hnom rest c1 v2 a2 c2 hcs1 h2 with ⟨hcs2, ht2, hf2⟩
          simp only [h2, Option.some.injEq, Prod.mk.injEq] at hcall
          rcases hcall with ⟨rfl, rfl, rfl⟩
          refine ⟨hcs2, ?_, fun hv2 e hp => by simp [List.all_cons, hf2 hv2 e hp]⟩
          intro hv2
          rcases validWitness_combine (fun hle => evalSend_mono hle f.ty)
              (fun hle h => all_mono _ _ rest (fun x hx => evalSend_mono hle x.ty hx) h)
              (ht1 rfl) (ht2 hv2) with ⟨E, ⟨h1E, h2E⟩, hr⟩
          exact ⟨E, by simp [List.all_cons, h1E, h2E], hr⟩

/-- Inductive Soundness Theorem for `dfsNode true` across arbitrary fuel and active stack `stk`. -/
theorem dfsNode_guarded_sound (table : Nat → Option NominalDecl) :
    ∀ (fuel : Nat) (stk : List Nat), NomStepSound table stk (dfsNode true table fuel stk)
  | 0, _ => by
    intro _ _ _ _ _ _ h
    simp [dfsNode] at h
  | fuel + 1, stk => by
    intro cache id v a cache' hcs hcall
    simp only [dfsNode] at hcall
    cases hcid : cache id with
    | some b =>
      simp only [hcid, Option.some.injEq, Prod.mk.injEq] at hcall
      rcases hcall with ⟨rfl, rfl, rfl⟩
      refine ⟨hcs, ?_, ?_⟩
      · intro hbt
        rcases hcs.true_sound id (hbt ▸ hcid) with ⟨e, hpost, he⟩
        exact ⟨e, he, relPostFix_nil_iff.mpr hpost⟩
      · intro hbf e hpost
        exact hcs.false_sound id (hbf ▸ hcid) e hpost
    | none =>
      simp only [hcid] at hcall
      by_cases hmem : id ∈ stk
      · simp only [hmem, ↓reduceIte, Option.some.injEq, Prod.mk.injEq] at hcall
        rcases hcall with ⟨rfl, rfl, rfl⟩
        refine ⟨hcs, ?_, fun h => Bool.noConfusion h⟩
        intro _
        refine ⟨fun x => x == id, beq_self_eq_true id, ?_⟩
        intro x hx
        simp only [beq_iff_eq] at hx
        subst hx
        exact Or.inl hmem
      · simp only [hmem, ↓reduceIte] at hcall
        cases htab : table id with
        | none =>
          simp only [htab, Option.some.injEq, Prod.mk.injEq] at hcall
          rcases hcall with ⟨rfl, rfl, rfl⟩
          have hfalse : ∀ e, envLe e (stepSend table e) → e id = false := by
            intro e hpost
            cases he : e id with
            | false => rfl
            | true => have hs := hpost id he; simp [stepSend, htab] at hs
          exact ⟨cacheSound_put_false hcs hfalse, fun h => Bool.noConfusion h, fun _ => hfalse⟩
        | some d =>
          simp only [htab] at hcall
          cases hcap : d.capturesEnclosing with
          | true =>
            simp only [hcap, ↓reduceIte, Option.some.injEq, Prod.mk.injEq] at hcall
            rcases hcall with ⟨rfl, rfl, rfl⟩
            have hfalse : ∀ e, envLe e (stepSend table e) → e id = false := by
              intro e hpost
              cases he : e id with
              | false => rfl
              | true => have hs := hpost id he; simp [stepSend, htab, hcap] at hs
            exact ⟨cacheSound_put_false hcs hfalse, fun h => Bool.noConfusion h, fun _ => hfalse⟩
          | false =>
            simp only [hcap, Bool.false_eq_true, ↓reduceIte] at hcall
            cases hfs : dfsFields (dfsNode true table fuel (id :: stk)) cache d.fields with
            | none => simp [hfs] at hcall
            | some res =>
              rcases res with ⟨vf, af, cache1⟩
              have ih := dfsNode_guarded_sound table fuel (id :: stk)
              rcases dfsFields_sound ih d.fields cache vf af cache1 hcs hfs with
                ⟨hcs1, htrueF, hfalseF⟩
              simp only [hfs, Option.some.injEq, Prod.mk.injEq] at hcall
              rcases hcall with ⟨rfl, rfl, rfl⟩
              have hdischarge_true :
                  vf = true →
                  ValidTrueWitness table stk (af && !stk.isEmpty) (fun e => e id = true) := by
                intro hvf
                rcases htrueF hvf with ⟨ef, hfields_ef, hrel_ef⟩
                let E : CrossEnv := fun x => (x == id) || ef x
                have hle_E : envLe ef E := fun x hx => by simp [E, hx]
                have hfields_E : d.fields.all (fun f => evalSend E f.ty) = true :=
                  all_mono _ _ d.fields (fun f hf => evalSend_mono hle_E f.ty hf) hfields_ef
                have hstep_id : stepSend table E id = true := by
                  simp [stepSend, htab, hcap, hfields_E]
                refine ⟨E, by simp [E], ?_⟩
                intro x hx
                simp only [E, Bool.or_eq_true, beq_iff_eq] at hx
                cases hx with
                | inl hxid =>
                  subst hxid
                  exact Or.inr hstep_id
                | inr hxef =>
                  cases hrel_ef x hxef with
                  | inr hs => exact Or.inr (stepSend_mono table hle_E x hs)
                  | inl hmem_ext =>
                    cases af with
                    | false =>
                      simp only [Bool.false_eq_true, ↓reduceIte] at hmem_ext
                      exact False.elim (List.not_mem_nil hmem_ext)
                    | true =>
                      simp only [↓reduceIte] at hmem_ext
                      cases stk with
                      | nil =>
                        cases List.mem_cons.mp hmem_ext with
                        | inl hxid => subst hxid; exact Or.inr hstep_id
                        | inr hnil => exact False.elim (List.not_mem_nil hnil)
                      | cons s ss =>
                        cases List.mem_cons.mp hmem_ext with
                        | inl hxid => subst hxid; exact Or.inr hstep_id
                        | inr hmem_stk =>
                          simp only [Bool.true_and, List.isEmpty_cons, Bool.not_false, ↓reduceIte]
                          exact Or.inl hmem_stk
              have hdischarge_false :
                  vf = false → ∀ e, envLe e (stepSend table e) → e id = false := by
                intro hvf e hpost
                cases he : e id with
                | false => rfl
                | true =>
                  have hs := hpost id he
                  simp only [stepSend, htab, hcap, Bool.not_false, Bool.true_and] at hs
                  have hff := hfalseF hvf e hpost
                  rw [hs] at hff; contradiction
              have hcs2 : CacheSound table
                  (if (!af || stk.isEmpty) = true then cachePut cache1 id vf else cache1) := by
                cases hcond : (!af || stk.isEmpty) with
                | false =>
                  simp only [Bool.false_eq_true, ↓reduceIte]
                  exact hcs1
                | true =>
                  simp only [↓reduceIte]
                  cases vf with
                  | false => exact cacheSound_put_false hcs1 (hdischarge_false rfl)
                  | true =>
                    have hw := hdischarge_true rfl
                    have hout_false : (af && !stk.isEmpty) = false := by
                      cases h1 : af <;> cases h2 : stk.isEmpty <;> simp_all
                    rw [hout_false] at hw
                    rcases hw with ⟨E, hEid, hrelE⟩
                    simp only [Bool.false_eq_true, ↓reduceIte] at hrelE
                    exact cacheSound_put_true hcs1 ⟨E, relPostFix_nil_iff.mp hrelE, hEid⟩
              exact ⟨hcs2, hdischarge_true, hdischarge_false⟩

/-- Headline Guarded-DFS Memoization Soundness Theorem (`ModalKindTable.java:862-900`):
    Starting from any sound persistent memo cache (such as the empty cache `fun _ => none`),
    every top-level `dfsNode true table fuel [] cache id = some (verdict, _, cache')` call:
      1. Preserves `CacheSound` across ALL newly cached entries in `cache'`.
      2. Returns `verdict = true` **if and only if** `TrueSendGfp table id` holds! -/
theorem dfsNode_guarded_top_sound (table : Nat → Option NominalDecl)
    (fuel : Nat) (cache cache' : MemoCache) (id : Nat) (verdict assumed : Bool)
    (hcs : CacheSound table cache)
    (hcall : dfsNode true table fuel [] cache id = some (verdict, assumed, cache')) :
    CacheSound table cache' ∧ (verdict = true ↔ TrueSendGfp table id) := by
  rcases dfsNode_guarded_sound table fuel [] cache id verdict assumed cache' hcs hcall
    with ⟨hcs', htrue, hfalse⟩
  refine ⟨hcs', ?_⟩
  constructor
  · intro hv
    rcases htrue hv with ⟨E, hEid, hrel⟩
    have hnil : (if assumed then ([] : List Nat) else []) = [] := by cases assumed <;> rfl
    rw [hnil] at hrel
    exact ⟨E, relPostFix_nil_iff.mp hrel, hEid⟩
  · intro ⟨e, hpost, heid⟩
    cases verdict with
    | true => rfl
    | false =>
      have hef := hfalse rfl e hpost
      rw [heid] at hef; contradiction

end BabbleFormal
