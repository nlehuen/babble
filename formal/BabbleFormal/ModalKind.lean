/-
  BabbleFormal.ModalKind
  Formalization of `ModalKindTable` (`Axis.PORTABILITY` = `Send`,
  `Axis.CONTENTION ∧ Axis.PORTABILITY` = `Sync`) with finite-table greatest-fixpoint
  mode crossing for recursive Babble classes/records (BIP027-I5, BIP043, BIP044 §7.2,
  BIP053 §4.9).
-/
import BabbleFormal.Capability

namespace BabbleFormal

inductive Axis where
  | contention   -- Safe concurrent shared reads (deeply immutable or synchronized)
  | portability  -- Safe ownership transfer across threads (`Send`)
  deriving DecidableEq, Repr

/-- Surface types modeled in Layer 1 mode crossing (BIP043 §3.3, BIP044 §7.2). -/
inductive ModalTy where
  | scalar
  | enumTy
  | nominal (id : Nat)
  | collection (elem : ModalTy)
  | mapTy (key val : ModalTy)
  | unionTy (a b : ModalTy)
  | interTy (a b : ModalTy)
  | openIface (extSend extSync : Bool)
  | javaAxiom (axSend axSync : Bool) (args : List ModalTy)
  | fnTy (isThreadsafe capturesSync : Bool)
  | anyTy
  deriving Repr

/-- Stored field in a Babble class or record. -/
structure FieldDecl where
  isVar : Bool          -- `var` binding (reassignable)
  cap   : Capability    -- stored capability (`constShared` or `mutShared`)
  ty    : ModalTy
  deriving Repr

/-- Nominal declaration (record, class, or object) in a closed type table. -/
structure NominalDecl where
  hasMutMethod     : Bool
  capturesEnclosing : Bool
  fields           : List FieldDecl
  deriving Repr

/-- Assignment of `Send` (`PORTABILITY`) and `Sync` (`CONTENTION ∧ PORTABILITY`)
    to each nominal ID `0 .. n-1`. -/
abbrev CrossEnv := Nat → Bool

/-- Structural `Send` (`Axis.PORTABILITY`) evaluation relative to an environment `env`
    of nominal IDs assumed to be `Send`. -/
def evalSend (env : CrossEnv) : ModalTy → Bool
  | .scalar                    => true
  | .enumTy                    => true
  | .nominal id                => env id
  | .collection elem           => evalSend env elem
  | .mapTy k v                 => evalSend env k && evalSend env v
  | .unionTy a b               => evalSend env a && evalSend env b
  | .interTy a b               => evalSend env a || evalSend env b
  | .openIface extSend extSync => extSend || extSync
  | .javaAxiom axSend axSync args =>
      (axSend || axSync) && args.all (evalSend env)
  | .fnTy isTS capSync         => isTS && capSync
  | .anyTy                     => false

/-- Structural `Sync` (`Axis.CONTENTION ∧ Axis.PORTABILITY`) evaluation relative to
    `sendEnv` (`Send` nominal assignment) and `syncEnv` (`Sync` nominal assignment).
    Note BIP053 §4.9 / BIP044 §7.2: a `const shared` field of a `Send` type is `Sync`
    (deeply immutable and portable)! -/
def evalSync (sendEnv syncEnv : CrossEnv) : ModalTy → Bool
  | .scalar                    => true
  | .enumTy                    => true
  | .nominal id                => syncEnv id
  | .collection _              => false -- mutable collection is not inherently Sync
  | .mapTy _ _                 => false
  | .unionTy a b               => evalSync sendEnv syncEnv a && evalSync sendEnv syncEnv b
  | .interTy a b               => evalSync sendEnv syncEnv a || evalSync sendEnv syncEnv b
  | .openIface _ extSync       => extSync
  | .javaAxiom _ axSync args   => axSync && args.all (evalSend sendEnv)
  | .fnTy isTS capSync         => isTS && capSync
  | .anyTy                     => false

/-- Capability-qualified `Sync` check (BIP053 + BIP044 §7.2):
    a `const shared` or `const unique` reference to ANY `Send` type is safe to share
    concurrently across threads (`Sync`-view), while a `mut` reference requires the
    underlying type itself to be `Sync` (e.g., `AtomicInteger`, `ConcurrentHashMap`). -/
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

/-- One step of the monotone `Sync` operator over a table of nominal declarations.
    A Babble nominal type is `Sync` iff it has no `var` fields, no `mut` methods,
    does not capture mutable enclosing state, and every field is `qualIsSync`
    (so `def` fields with `constShared` capability only require their type to be `Send`,
    whereas `mut` fields require their type to be `Sync`!). -/
def stepSync (table : Nat → Option NominalDecl) (sendEnv syncEnv : CrossEnv) (id : Nat) : Bool :=
  match table id with
  | none => false
  | some d =>
      !d.capturesEnclosing
      && !d.hasMutMethod
      && d.fields.all (fun f => !f.isVar && qualIsSync sendEnv syncEnv f.cap f.ty)

/-- Greatest-fixpoint iteration starting from `top` (`fun _ => true`), matching
    `ModalKindTable`'s coinductive greatest-fixpoint cycle assumption (`inProgress`). -/
def gfpIter (F : CrossEnv → CrossEnv) : Nat → CrossEnv
  | 0     => fun _ => true
  | k + 1 => F (gfpIter F k)

def envLe (e1 e2 : CrossEnv) : Prop :=
  ∀ id, e1 id = true → e2 id = true

-- ============================================================================
-- Monotonicity & Greatest-Fixpoint Soundness Theorems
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
  | .openIface _ _, h => by simpa [evalSend] using h
  | .fnTy _ _, h => by simpa [evalSend] using h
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
    refine ⟨h.1, ?_⟩
    exact evalSend_list_mono hle args h.2
where
  evalSend_list_mono {e1 e2 : CrossEnv} (hle : envLe e1 e2) :
      ∀ args : List ModalTy, args.all (evalSend e1) = true → args.all (evalSend e2) = true
    | [], _ => rfl
    | a :: as, h => by
      simp only [List.all_cons, Bool.and_eq_true] at h ⊢
      exact ⟨evalSend_mono hle a h.1, evalSend_list_mono hle as h.2⟩

theorem stepSend_mono (table : Nat → Option NominalDecl) {e1 e2 : CrossEnv} (hle : envLe e1 e2) :
    envLe (stepSend table e1) (stepSend table e2) := by
  intro id h
  unfold stepSend at h ⊢
  cases htab : table id with
  | none => simp [htab] at h
  | some d =>
    simp only [htab, Bool.and_eq_true] at h ⊢
    exact ⟨h.1, all_mono _ _ d.fields (fun f hf => evalSend_mono hle f.ty hf) h.2⟩

/-- Descending chain property of greatest-fixpoint iteration. -/
theorem gfpIter_antitone (F : CrossEnv → CrossEnv)
    (hmono : ∀ {e1 e2}, envLe e1 e2 → envLe (F e1) (F e2)) :
    ∀ k, envLe (gfpIter F (k + 1)) (gfpIter F k)
  | 0 => fun _ _ => rfl
  | k + 1 => hmono (gfpIter_antitone F hmono k)

/-- Any post-fixpoint (`e ≤ F e`, i.e., any coinductively valid assumption set such as
    an `inProgress` cycle in `ModalKindTable`) is bounded above by every `gfpIter F k`. -/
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
  | .javaAxiom _ _ _, h => by
    simp only [evalSync, evalSend, Bool.and_eq_true, Bool.or_eq_true] at h ⊢
    exact ⟨Or.inr h.1, h.2⟩
  | .fnTy _ _, h => by simpa [evalSync, evalSend] using h

/-- Capability-qualified `Sync` always implies `Send` whenever `syncEnv ≤ sendEnv`. -/
theorem qualIsSync_implies_evalSend {sendEnv syncEnv : CrossEnv}
    (hle : envLe syncEnv sendEnv) (cap : Capability) (t : ModalTy) :
    qualIsSync sendEnv syncEnv cap t = true → evalSend sendEnv t = true := by
  unfold qualIsSync
  split
  · intro h; exact h
  · exact evalSync_implies_evalSend hle t

/-- `stepSync` preserves `syncEnv ≤ sendEnv` whenever `sendEnv` is a fixpoint of `stepSend`! -/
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

end BabbleFormal
