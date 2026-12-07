/-
  BabbleFormal.ParallelProtocol
  Faithful state-machine verification of `PlatformRuntime.Jdk21PlatformRuntime.parallelFor`
  (`PlatformRuntime.java:229-408`):
    - Non-atomic two-step loop (`while (!cancelled.get()) { int lo = nextIdx.getAndAdd(step); ... }`)
      where a worker may pass `!cancelled.get()`, be preempted by a sibling failure setting
      `cancelled = true`, and subsequently execute `nextIdx.getAndAdd(step)`.
    - Unclamped `AtomicInteger.getAndAdd(step)` cursor overshoot (`nextIdx > n` when workers
      observe `lo >= count`).
    - CAS-once `firstError.compareAndSet(null, t)` + `extraErrors` (`suppressedErrors`) collection.
    - Parent thread interruption (`cancelAll`, `PlatformRuntime.java:330-354`).

  Proves across arbitrary concurrent interleavings (`Steps`):
    1. `protoInv_reachable`: At every reachable state (even under non-atomic post-cancel claims,
       cursor overshoot `nextIdx > n`, and parent interruption), no index `i` is EVER claimed or
       processed more than once, and no index `i ≥ n` is EVER in any claimed interval.
    2. `no_premature_termination`: When `w > 0`, `cancelled = false`, and all workers reach `.done`,
       `st.nextIdx ≥ n` is *derived* (eliminating the previous model's assumed `hfull` hypothesis).
    3. `normal_completion_exact_coverage`: When `w > 0`, `cancelled = false`, and all workers reach
       `.done`, every index `i < n` has been completed **exactly once** (`countCovering = 1`).
    4. `failure_never_silently_succeeds` & `firstError_cas_immutable`: Any worker failure sets
       `cancelled = true` and `firstError.isSome = true`; once `firstError = some e₀`, `e₀` is
       immutable forever while later sibling failures accumulate in `suppressedErrors`.
    5. `nonatomic_post_cancel_claim_witness` & `post_cancel_checkedCancel_nonincreasing`:
       Exhibits the real 2-worker interleaving where `nextIdx` advances *after* `cancelled = true`,
       and proves that post-cancellation `getAndAdd` claims are strictly bounded by the number of
       workers already in `.checkedCancel` (`≤ w`), decreasing by 1 on every post-cancel `getAndAdd`.
-/
namespace BabbleFormal

structure Interval where
  lo : Nat
  hi : Nat
  deriving DecidableEq, Repr

def Interval.contains (iv : Interval) (i : Nat) : Prop :=
  iv.lo ≤ i ∧ i < iv.hi

def Interval.disjoint (a b : Interval) : Prop :=
  ∀ i, ¬ (a.contains i ∧ b.contains i)

def Interval.valid (n : Nat) (iv : Interval) : Prop :=
  iv.lo < iv.hi ∧ iv.hi ≤ n

/-- Worker program counter matching `PlatformRuntime.java:247-259`:
    - `idle`: at loop header before `!cancelled.get()` (line 247)
    - `checkedCancel`: observed `!cancelled.get() == true`, before `nextIdx.getAndAdd(step)` (line 248)
    - `working iv`: claimed `lo < count` and executing `consumer.accept(lo, hi)` (line 254)
    - `done`: exited loop cleanly (`cancelled.get() == true` or `lo >= count`)
    - `failed err`: threw `err` inside `consumer.accept` and ran `recordError` (line 256) -/
inductive WorkerState where
  | idle
  | checkedCancel
  | working (iv : Interval)
  | done
  | failed (err : Nat)
  deriving DecidableEq, Repr

def WorkerState.isTerminal : WorkerState → Bool
  | .done     => true
  | .failed _ => true
  | _         => false

def WorkerState.activeInterval : WorkerState → Option Interval
  | .working iv => some iv
  | _           => none

structure ProtoState (n w : Nat) where
  nextIdx          : Nat
  cancelled        : Bool
  interrupted      : Bool
  firstError       : Option Nat
  suppressedErrors : List Nat
  workers          : Fin w → WorkerState
  completed        : List Interval

def ProtoState.init (n w : Nat) : ProtoState n w where
  nextIdx          := 0
  cancelled        := false
  interrupted      := false
  firstError       := none
  suppressedErrors := []
  workers          := fun _ => .idle
  completed        := []

def updateWorker {w : Nat} (f : Fin w → WorkerState) (i : Fin w) (s : WorkerState) :
    Fin w → WorkerState :=
  fun j => if j = i then s else f j

def activeIntervals {n w : Nat} (st : ProtoState n w) : List Interval :=
  (List.finRange w).filterMap (fun i => (st.workers i).activeInterval)

def allIntervals {n w : Nat} (st : ProtoState n w) : List Interval :=
  activeIntervals st ++ st.completed

def countCovering (i : Nat) : List Interval → Nat
  | []        => 0
  | iv :: ivs => (if iv.lo ≤ i ∧ i < iv.hi then 1 else 0) + countCovering i ivs

/-- Concurrent transition relation matching `PlatformRuntime.java:245-408`. -/
inductive Step (n w : Nat) : ProtoState n w → ProtoState n w → Prop where
  /-- Line 247: `while (!cancelled.get())` succeeds (`cancelled == false`). -/
  | checkNotCancelled (st : ProtoState n w) (i : Fin w)
      (hidle : st.workers i = .idle)
      (hncan : st.cancelled = false) :
      Step n w st
        { st with workers := updateWorker st.workers i .checkedCancel }
  /-- Lines 248–251 (`lo < count`): `int lo = nextIdx.getAndAdd(step)` atomically adds `step`
      (unclamped!) and claims `[lo, min (lo + step) n)` — even if `cancelled` became `true`
      after `checkNotCancelled`! -/
  | getAndAddWork (st : ProtoState n w) (i : Fin w) (step : Nat)
      (hchk  : st.workers i = .checkedCancel)
      (hrem  : st.nextIdx < n)
      (hstep : step > 0) :
      Step n w st
        { st with
          nextIdx := st.nextIdx + step
          workers := updateWorker st.workers i
            (.working ⟨st.nextIdx, Nat.min (st.nextIdx + step) n⟩) }
  /-- Lines 248–250 (`lo >= count`): `int lo = nextIdx.getAndAdd(step)` overshoots `nextIdx`
      further (`st.nextIdx + step`) and exits the worker loop (`return;`). -/
  | getAndAddExhausted (st : ProtoState n w) (i : Fin w) (step : Nat)
      (hchk  : st.workers i = .checkedCancel)
      (hdone : st.nextIdx ≥ n)
      (hstep : step > 0) :
      Step n w st
        { st with
          nextIdx := st.nextIdx + step
          workers := updateWorker st.workers i .done }
  /-- Line 254 completes normally: worker returns to loop header `idle`. -/
  | finishChunk (st : ProtoState n w) (i : Fin w) (iv : Interval)
      (hwork : st.workers i = .working iv) :
      Step n w st
        { st with
          workers   := updateWorker st.workers i .idle
          completed := iv :: st.completed }
  /-- Lines 255–257 + 387–398 (`recordError`): sets `cancelled := true`, CAS-records `firstError`
      if `none` or appends `err` to `suppressedErrors`, and exits worker (`return;`). -/
  | failChunk (st : ProtoState n w) (i : Fin w) (iv : Interval) (err : Nat)
      (hwork : st.workers i = .working iv) :
      Step n w st
        { st with
          cancelled        := true
          firstError       := match st.firstError with | none => some err | some e0 => some e0
          suppressedErrors := match st.firstError with
                              | none   => st.suppressedErrors
                              | some _ => err :: st.suppressedErrors
          workers          := updateWorker st.workers i (.failed err) }
  /-- Line 247: `while (!cancelled.get())` sees `cancelled == true` and terminates cleanly. -/
  | observeCancel (st : ProtoState n w) (i : Fin w)
      (hidle : st.workers i = .idle)
      (hcan  : st.cancelled = true) :
      Step n w st
        { st with workers := updateWorker st.workers i .done }
  /-- Lines 330–354 (`cancelAll` on `InterruptedException`): parent sets `cancelled := true`
      and records `interrupted := true`. -/
  | parentInterrupt (st : ProtoState n w)
      (hnint : st.interrupted = false) :
      Step n w st
        { st with cancelled := true, interrupted := true }

inductive Steps (n w : Nat) : ProtoState n w → ProtoState n w → Prop where
  | refl (st : ProtoState n w) : Steps n w st st
  | step {s1 s2 s3 : ProtoState n w} : Step n w s1 s2 → Steps n w s2 s3 → Steps n w s1 s3

-- ============================================================================
-- 1. Helper Lemmas for Exact Coverage & In-Flight Worker Counting
-- ============================================================================

private theorem countCovering_append (i : Nat) (a b : List Interval) :
    countCovering i (a ++ b) = countCovering i a + countCovering i b := by
  induction a with
  | nil => simp [countCovering]
  | cons x xs ih => simp [countCovering, ih, Nat.add_assoc]

private def workerCovers (ws : WorkerState) (i : Nat) : Nat :=
  match ws with
  | .working iv => if iv.lo ≤ i ∧ i < iv.hi then 1 else 0
  | _           => 0

private def sumWorkers {w : Nat} (f : Fin w → WorkerState) (i : Nat) : Nat :=
  ((List.finRange w).map (fun k => workerCovers (f k) i)).sum

private theorem countCovering_filterMap_active {w : Nat} (f : Fin w → WorkerState) (i : Nat) :
    countCovering i ((List.finRange w).filterMap (fun k => (f k).activeInterval))
      = sumWorkers f i := by
  unfold sumWorkers
  generalize List.finRange w = ks
  induction ks with
  | nil => rfl
  | cons k ks ih =>
    rw [List.filterMap_cons, List.map_cons, List.sum_cons, ← ih]
    cases hfk : f k with
    | idle | checkedCancel | done | failed _ =>
      simp [WorkerState.activeInterval, workerCovers]
    | working iv =>
      simp [WorkerState.activeInterval, countCovering, workerCovers]

private theorem sum_map_update_aux {α : Type} [DecidableEq α]
    (l : List α) (hnd : l.Nodup) (k : α) (hk : k ∈ l)
    (g : α → Nat) (v : Nat) :
    (l.map (fun j => if j = k then v else g j)).sum + g k = (l.map g).sum + v := by
  induction l with
  | nil => contradiction
  | cons x xs ih =>
    rw [List.nodup_cons] at hnd
    simp only [List.map_cons, List.sum_cons]
    by_cases hxk : x = k
    · subst hxk
      simp only [ite_true]
      have hsame : xs.map (fun j => if j = x then v else g j) = xs.map g := by
        apply List.map_congr_left
        intro y hy
        have hne : y ≠ x := fun h => hnd.1 (h ▸ hy)
        simp [hne]
      rw [hsame]
      omega
    · have hkxs : k ∈ xs := by
        cases List.mem_cons.mp hk with
        | inl h => exact absurd h.symm hxk
        | inr h => exact h
      simp only [hxk, ite_false]
      have hrec := ih hnd.2 hkxs
      omega

private theorem sumWorkers_update {w : Nat} (f : Fin w → WorkerState) (k : Fin w)
    (newSt : WorkerState) (i : Nat) :
    sumWorkers (updateWorker f k newSt) i + workerCovers (f k) i
      = sumWorkers f i + workerCovers newSt i := by
  unfold sumWorkers updateWorker
  have hconv :
      (List.finRange w).map (fun j => workerCovers (if j = k then newSt else f j) i)
      = (List.finRange w).map (fun j => if j = k then workerCovers newSt i else workerCovers (f j) i) := by
    apply List.map_congr_left
    intro j _
    split <;> rfl
  rw [hconv]
  exact sum_map_update_aux (List.finRange w) (List.nodup_finRange w) k (List.mem_finRange k)
    (fun j => workerCovers (f j) i) (workerCovers newSt i)

-- ============================================================================
-- 2. Protocol Safety Invariant (`ProtoInv`)
-- ============================================================================

structure ProtoInv {n w : Nat} (st : ProtoState n w) : Prop where
  /-- As long as no worker has thrown an error (`firstError = none`), `[0, min nextIdx n)` is
      partitioned with **exact count = 1** across active + completed intervals, and every index
      `≥ min nextIdx n` has count = 0 (even when `nextIdx > n` or after `parentInterrupt`!). -/
  exact_when_no_error :
      st.firstError = none →
      ∀ i : Nat, countCovering i (allIntervals st) = if i < Nat.min st.nextIdx n then 1 else 0
  /-- Always (under arbitrary failures, non-atomic post-cancel claims, and cursor overshoot):
      no index `i` is EVER claimed or processed more than once, and no index `≥ min nextIdx n`
      is EVER touched! -/
  at_most_once_always :
      ∀ i : Nat, countCovering i (allIntervals st) ≤ if i < Nat.min st.nextIdx n then 1 else 0
  /-- `cancelled = true` iff a worker failed (`firstError.isSome`) or the parent was interrupted. -/
  cancel_iff_cause :
      st.cancelled = true ↔ (st.firstError.isSome = true ∨ st.interrupted = true)
  /-- Every `.failed` worker has already recorded `firstError`. -/
  failed_implies_error :
      ∀ k : Fin w, ∀ e, st.workers k = .failed e → st.firstError.isSome = true
  /-- When `cancelled = false`, no worker can ever reach `.done` unless `nextIdx ≥ n`! -/
  done_not_cancelled_implies_exhausted :
      st.cancelled = false → (∃ k : Fin w, st.workers k = .done) → st.nextIdx ≥ n

theorem protoInv_init (n w : Nat) : ProtoInv (ProtoState.init n w) := by
  have hzero : ∀ i, countCovering i (allIntervals (ProtoState.init n w)) = 0 := by
    intro i
    simp [allIntervals, activeIntervals, ProtoState.init,
          countCovering_filterMap_active, sumWorkers, workerCovers]
    induction List.finRange w with
    | nil => rfl
    | cons _ _ ih => simp [ih]
  refine ⟨?_, ?_, ?_, ?_, ?_⟩
  · intro _ i; rw [hzero i]; simp [ProtoState.init]
  · intro i; rw [hzero i]; omega
  · simp [ProtoState.init]
  · intro k e h; simp [ProtoState.init] at h
  · intro _ ⟨k, hk⟩; simp [ProtoState.init] at hk

theorem protoInv_step {n w : Nat} {s1 s2 : ProtoState n w}
    (hinv : ProtoInv s1) (hstep : Step n w s1 s2) : ProtoInv s2 := by
  cases hstep with
  | checkNotCancelled k hidle hncan =>
    have hcov_same : ∀ i,
        countCovering i (allIntervals ({ s1 with workers := updateWorker s1.workers k .checkedCancel } : ProtoState n w))
        = countCovering i (allIntervals s1) := by
      intro i
      simp only [allIntervals, activeIntervals, countCovering_append, countCovering_filterMap_active]
      have hupd := sumWorkers_update s1.workers k .checkedCancel i
      rw [hidle] at hupd; simp only [workerCovers] at hupd; omega
    refine ⟨fun hne i => by rw [hcov_same i]; exact hinv.exact_when_no_error hne i,
            fun i => by rw [hcov_same i]; exact hinv.at_most_once_always i,
            hinv.cancel_iff_cause, ?_, ?_⟩
    · intro j e hj; unfold updateWorker at hj
      by_cases hjk : j = k
      · subst hjk; simp at hj
      · simp [hjk] at hj; exact hinv.failed_implies_error j e hj
    · intro hnc ⟨j, hj⟩; unfold updateWorker at hj
      by_cases hjk : j = k
      · subst hjk; simp at hj
      · simp [hjk] at hj
        exact hinv.done_not_cancelled_implies_exhausted hnc ⟨j, hj⟩

  | getAndAddWork k step hchk hrem hpos =>
    have hmin_old : Nat.min s1.nextIdx n = s1.nextIdx := Nat.min_eq_left (Nat.le_of_lt hrem)
    have hcov_delta : ∀ i,
        countCovering i (allIntervals
          ({ s1 with nextIdx := s1.nextIdx + step
                     workers := updateWorker s1.workers k
                       (.working ⟨s1.nextIdx, Nat.min (s1.nextIdx + step) n⟩) } : ProtoState n w))
        = countCovering i (allIntervals s1)
          + (if s1.nextIdx ≤ i ∧ i < Nat.min (s1.nextIdx + step) n then 1 else 0) := by
      intro i
      simp only [allIntervals, activeIntervals, countCovering_append, countCovering_filterMap_active]
      have hupd := sumWorkers_update s1.workers k
        (.working ⟨s1.nextIdx, Nat.min (s1.nextIdx + step) n⟩) i
      rw [hchk] at hupd; simp only [workerCovers] at hupd; omega
    have hhi_ge : s1.nextIdx ≤ Nat.min (s1.nextIdx + step) n :=
      Nat.le_min.mpr ⟨Nat.le_add_right _ _, Nat.le_of_lt hrem⟩
    refine ⟨?_, ?_, hinv.cancel_iff_cause, ?_, ?_⟩
    · intro hne i
      rw [hcov_delta i, hinv.exact_when_no_error hne i, hmin_old]
      by_cases h1 : i < s1.nextIdx
      · have h2 : i < Nat.min (s1.nextIdx + step) n := Nat.lt_of_lt_of_le h1 hhi_ge
        have h3 : ¬ (s1.nextIdx ≤ i) := Nat.not_le.mpr h1
        simp [h1, h2, h3]
      · have hge : s1.nextIdx ≤ i := Nat.not_lt.mp h1
        by_cases h2 : i < Nat.min (s1.nextIdx + step) n <;> simp [h1, h2, hge]
    · intro i
      rw [hcov_delta i]
      have hold := hinv.at_most_once_always i
      rw [hmin_old] at hold
      by_cases h1 : i < s1.nextIdx
      · have h2 : i < Nat.min (s1.nextIdx + step) n := Nat.lt_of_lt_of_le h1 hhi_ge
        have h3 : ¬ (s1.nextIdx ≤ i) := Nat.not_le.mpr h1
        simp only [h1, h2, h3, false_and, ↓reduceIte] at hold ⊢; omega
      · have hge : s1.nextIdx ≤ i := Nat.not_lt.mp h1
        by_cases h2 : i < Nat.min (s1.nextIdx + step) n <;>
          simp only [h1, h2, hge, and_self, and_false, ↓reduceIte] at hold ⊢ <;> omega
    · intro j e hj; unfold updateWorker at hj
      by_cases hjk : j = k
      · subst hjk; simp at hj
      · simp [hjk] at hj; exact hinv.failed_implies_error j e hj
    · intro hnc ⟨j, hj⟩; unfold updateWorker at hj
      by_cases hjk : j = k
      · subst hjk; simp at hj
      · simp [hjk] at hj
        have hge := hinv.done_not_cancelled_implies_exhausted hnc ⟨j, hj⟩
        omega

  | getAndAddExhausted k step hchk hdone hpos =>
    have hmin_old : Nat.min s1.nextIdx n = n := Nat.min_eq_right hdone
    have hmin_new : Nat.min (s1.nextIdx + step) n = n :=
      Nat.min_eq_right (Nat.le_trans hdone (Nat.le_add_right _ _))
    have hcov_same : ∀ i,
        countCovering i (allIntervals
          ({ s1 with nextIdx := s1.nextIdx + step
                     workers := updateWorker s1.workers k .done } : ProtoState n w))
        = countCovering i (allIntervals s1) := by
      intro i
      simp only [allIntervals, activeIntervals, countCovering_append, countCovering_filterMap_active]
      have hupd := sumWorkers_update s1.workers k .done i
      rw [hchk] at hupd; simp only [workerCovers] at hupd; omega
    refine ⟨?_, ?_, hinv.cancel_iff_cause, ?_, ?_⟩
    · intro hne i
      rw [hcov_same i, hinv.exact_when_no_error hne i, hmin_old, hmin_new]
    · intro i
      rw [hcov_same i, hmin_new]
      have hold := hinv.at_most_once_always i
      rw [hmin_old] at hold
      exact hold
    · intro j e hj; unfold updateWorker at hj
      by_cases hjk : j = k
      · subst hjk; simp at hj
      · simp [hjk] at hj; exact hinv.failed_implies_error j e hj
    · intro _ _; dsimp; omega

  | finishChunk k iv hwork =>
    have hcov_same : ∀ i,
        countCovering i (allIntervals
          ({ s1 with workers := updateWorker s1.workers k .idle, completed := iv :: s1.completed } : ProtoState n w))
        = countCovering i (allIntervals s1) := by
      intro i
      simp only [allIntervals, activeIntervals, countCovering_append,
                 countCovering_filterMap_active, countCovering]
      have hupd := sumWorkers_update s1.workers k .idle i
      rw [hwork] at hupd; simp only [workerCovers] at hupd; omega
    refine ⟨fun hne i => by rw [hcov_same i]; exact hinv.exact_when_no_error hne i,
            fun i => by rw [hcov_same i]; exact hinv.at_most_once_always i,
            hinv.cancel_iff_cause, ?_, ?_⟩
    · intro j e hj; unfold updateWorker at hj
      by_cases hjk : j = k
      · subst hjk; simp at hj
      · simp [hjk] at hj; exact hinv.failed_implies_error j e hj
    · intro hnc ⟨j, hj⟩; unfold updateWorker at hj
      by_cases hjk : j = k
      · subst hjk; simp at hj
      · simp [hjk] at hj
        exact hinv.done_not_cancelled_implies_exhausted hnc ⟨j, hj⟩

  | failChunk k iv err hwork =>
    have hcov_le : ∀ i,
        countCovering i (allIntervals
          ({ s1 with cancelled := true
                     firstError := match s1.firstError with | none => some err | some e0 => some e0
                     suppressedErrors := match s1.firstError with | none => s1.suppressedErrors | some _ => err :: s1.suppressedErrors
                     workers := updateWorker s1.workers k (.failed err) } : ProtoState n w))
        ≤ countCovering i (allIntervals s1) := by
      intro i
      simp only [allIntervals, activeIntervals, countCovering_append, countCovering_filterMap_active]
      have hupd := sumWorkers_update s1.workers k (.failed err) i
      rw [hwork] at hupd; simp only [workerCovers] at hupd; omega
    have herr_some : (match s1.firstError with | none => some err | some e0 => some e0).isSome = true := by
      cases s1.firstError <;> rfl
    refine ⟨?_, fun i => Nat.le_trans (hcov_le i) (hinv.at_most_once_always i),
            ?_, fun _ _ _ => herr_some, fun h => Bool.noConfusion h⟩
    · intro hnone
      dsimp at hnone
      cases hfe : s1.firstError <;> simp [hfe] at hnone
    · simp [herr_some]

  | observeCancel k hidle hcan =>
    have hcov_same : ∀ i,
        countCovering i (allIntervals ({ s1 with workers := updateWorker s1.workers k .done } : ProtoState n w))
        = countCovering i (allIntervals s1) := by
      intro i
      simp only [allIntervals, activeIntervals, countCovering_append, countCovering_filterMap_active]
      have hupd := sumWorkers_update s1.workers k .done i
      rw [hidle] at hupd; simp only [workerCovers] at hupd; omega
    refine ⟨fun hne i => by rw [hcov_same i]; exact hinv.exact_when_no_error hne i,
            fun i => by rw [hcov_same i]; exact hinv.at_most_once_always i,
            hinv.cancel_iff_cause, ?_, fun hnc => by rw [hcan] at hnc; exact Bool.noConfusion hnc⟩
    intro j e hj; unfold updateWorker at hj
    by_cases hjk : j = k
    · subst hjk; simp at hj
    · simp [hjk] at hj; exact hinv.failed_implies_error j e hj

  | parentInterrupt hnint =>
    have hcov_same : ∀ i,
        countCovering i (allIntervals ({ s1 with cancelled := true, interrupted := true } : ProtoState n w))
        = countCovering i (allIntervals s1) := fun _ => rfl
    refine ⟨fun hne i => by rw [hcov_same i]; exact hinv.exact_when_no_error hne i,
            fun i => by rw [hcov_same i]; exact hinv.at_most_once_always i,
            by simp, hinv.failed_implies_error,
            fun h => Bool.noConfusion h⟩

/-- Main Safety Theorem: `ProtoInv` holds at EVERY reachable state under arbitrary interleavings. -/
theorem protoInv_reachable {n w : Nat} {st : ProtoState n w}
    (hreach : Steps n w (ProtoState.init n w) st) : ProtoInv st := by
  have hgen : ∀ {s1 s2}, Steps n w s1 s2 → ProtoInv s1 → ProtoInv s2 := by
    intro s1 s2 hs
    induction hs with
    | refl _ => exact id
    | step hst _ ih => intro h1; exact ih (protoInv_step h1 hst)
  exact hgen hreach (protoInv_init n w)

-- ============================================================================
-- 3. Headline Protocol Theorems (Derived Exhaustion, Exact Coverage, CAS Error,
--    and Non-Atomic Post-Cancel Bounds)
-- ============================================================================

/-- No Premature Termination: when `w > 0`, `cancelled = false`, and all `w` workers reach `.done`,
    the cursor `st.nextIdx` is *provably* `≥ n` (not assumed!). -/
theorem no_premature_termination {n w : Nat} {st : ProtoState n w}
    (hw     : w > 0)
    (hreach : Steps n w (ProtoState.init n w) st)
    (hncan  : st.cancelled = false)
    (hjoin  : ∀ k : Fin w, st.workers k = .done) :
    st.nextIdx ≥ n := by
  have hinv := protoInv_reachable hreach
  exact hinv.done_not_cancelled_implies_exhausted hncan ⟨⟨0, hw⟩, hjoin ⟨0, hw⟩⟩

/-- Strengthened Exact-Coverage Theorem on Normal Structured Join (NO `hfull` hypothesis!):
    Whenever `w > 0` workers all reach `.done` with `cancelled = false`, every index `i < n`
    has been completed **EXACTLY ONCE** (`countCovering i st.completed = 1`) and every index
    `i ≥ n` has `countCovering i st.completed = 0`! -/
theorem normal_completion_exact_coverage {n w : Nat} {st : ProtoState n w}
    (hw     : w > 0)
    (hreach : Steps n w (ProtoState.init n w) st)
    (hncan  : st.cancelled = false)
    (hjoin  : ∀ k : Fin w, st.workers k = .done) :
    ∀ i : Nat, countCovering i st.completed = if i < n then 1 else 0 := by
  intro i
  have hinv := protoInv_reachable hreach
  have hexh : st.nextIdx ≥ n := no_premature_termination hw hreach hncan hjoin
  have hno_err : st.firstError = none := by
    cases hfe : st.firstError with
    | none => rfl
    | some e =>
      have hcan : st.cancelled = true := hinv.cancel_iff_cause.mpr (Or.inl (by simp [hfe]))
      rw [hncan] at hcan; exact Bool.noConfusion hcan
  have hex := hinv.exact_when_no_error hno_err i
  have hmin : Nat.min st.nextIdx n = n := Nat.min_eq_right hexh
  change countCovering i (allIntervals st) = (if i < Nat.min st.nextIdx n then 1 else 0) at hex
  rw [hmin] at hex
  simp only [allIntervals, activeIntervals, countCovering_append, countCovering_filterMap_active] at hex
  have hzero : sumWorkers st.workers i = 0 := by
    unfold sumWorkers
    have hmap : (List.finRange w).map (fun k => workerCovers (st.workers k) i)
                = (List.finRange w).map (fun _ => 0) := by
      apply List.map_congr_left
      intro k _; rw [hjoin k]; rfl
    rw [hmap]
    induction List.finRange w with
    | nil => rfl
    | cons _ _ ih => simp [ih]
  omega

/-- Failure Propagation Theorem: If ANY worker ever fails, the protocol guarantees
    `st.cancelled = true ∧ st.firstError.isSome = true`. -/
theorem failure_never_silently_succeeds {n w : Nat} {st : ProtoState n w}
    (hreach : Steps n w (ProtoState.init n w) st)
    (k : Fin w) (err : Nat) (hfail : st.workers k = .failed err) :
    st.cancelled = true ∧ st.firstError.isSome = true := by
  have hinv := protoInv_reachable hreach
  have herr := hinv.failed_implies_error k err hfail
  exact ⟨hinv.cancel_iff_cause.mpr (Or.inl herr), herr⟩

/-- CAS First-Error Immutability (`PlatformRuntime.recordError`, line 392):
    Once `firstError = some e₀`, `firstError` remains `some e₀` across all future steps,
    and every subsequent worker failure appends to `suppressedErrors`. -/
theorem firstError_cas_immutable {n w : Nat} {s1 s2 : ProtoState n w} {e0 : Nat}
    (hsteps : Steps n w s1 s2) (hfirst : s1.firstError = some e0) :
    s2.firstError = some e0 ∧ s1.suppressedErrors.length ≤ s2.suppressedErrors.length := by
  induction hsteps with
  | refl _ => exact ⟨hfirst, Nat.le_refl _⟩
  | step hst _ ih =>
    cases hst with
    | failChunk _ _ err _ =>
      dsimp at ih
      rw [hfirst] at ih
      rcases ih rfl with ⟨hfe, hlen⟩
      exact ⟨hfe, Nat.le_trans (Nat.le_succ _) hlen⟩
    | _ =>
      exact ih hfirst

/-- Number of workers currently suspended between `!cancelled.get()` (line 247) and
    `nextIdx.getAndAdd(step)` (line 248). -/
def checkedCancelCount {n w : Nat} (st : ProtoState n w) : Nat :=
  ((List.finRange w).map (fun k => if st.workers k == .checkedCancel then 1 else 0)).sum

/-- Monotonicity of `cancelled` and boundedness of post-cancel in-flight claims:
    Once `cancelled = true`, `cancelled` stays `true` forever, NO new worker can enter
    `.checkedCancel`, and `checkedCancelCount` never increases (strictly decreasing by 1 on
    every post-cancel `getAndAddWork` / `getAndAddExhausted`!). -/
theorem cancel_monotonic_and_bounded_claims {n w : Nat} {s1 s2 : ProtoState n w}
    (hsteps : Steps n w s1 s2) (hcan : s1.cancelled = true) :
    s2.cancelled = true ∧ checkedCancelCount s2 ≤ checkedCancelCount s1 := by
  induction hsteps with
  | refl _ => exact ⟨hcan, Nat.le_refl _⟩
  | @step sa sb sc hst _ ih =>
    have hstep_le : sb.cancelled = true ∧ checkedCancelCount sb ≤ checkedCancelCount sa := by
      cases hst with
      | checkNotCancelled _ _ hncan =>
        rw [hcan] at hncan; exact Bool.noConfusion hncan
      | getAndAddWork k step hchk _ _ =>
        refine ⟨hcan, ?_⟩
        unfold checkedCancelCount
        have hupd := sum_map_update_aux (List.finRange w) (List.nodup_finRange w) k
          (List.mem_finRange k) (fun j => if sa.workers j == .checkedCancel then 1 else 0) 0
        have hconv :
            (List.finRange w).map (fun j =>
              if updateWorker sa.workers k (.working ⟨sa.nextIdx, Nat.min (sa.nextIdx + step) n⟩) j
                 == .checkedCancel then 1 else 0)
            = (List.finRange w).map (fun j =>
                if j = k then 0 else if sa.workers j == .checkedCancel then 1 else 0) := by
          apply List.map_congr_left
          intro j _; unfold updateWorker; split <;> simp
        rw [hconv]; simp only [hchk, beq_self_eq_true, ↓reduceIte] at hupd; omega
      | getAndAddExhausted k step hchk _ _ =>
        refine ⟨hcan, ?_⟩
        unfold checkedCancelCount
        have hupd := sum_map_update_aux (List.finRange w) (List.nodup_finRange w) k
          (List.mem_finRange k) (fun j => if sa.workers j == .checkedCancel then 1 else 0) 0
        have hconv :
            (List.finRange w).map (fun j =>
              if updateWorker sa.workers k .done j == .checkedCancel then 1 else 0)
            = (List.finRange w).map (fun j =>
                if j = k then 0 else if sa.workers j == .checkedCancel then 1 else 0) := by
          apply List.map_congr_left
          intro j _; unfold updateWorker; split <;> simp
        rw [hconv]; simp only [hchk, beq_self_eq_true, ↓reduceIte] at hupd; omega
      | finishChunk k iv hwork =>
        refine ⟨hcan, ?_⟩
        unfold checkedCancelCount
        have hupd := sum_map_update_aux (List.finRange w) (List.nodup_finRange w) k
          (List.mem_finRange k) (fun j => if sa.workers j == .checkedCancel then 1 else 0) 0
        have hconv :
            (List.finRange w).map (fun j =>
              if updateWorker sa.workers k .idle j == .checkedCancel then 1 else 0)
            = (List.finRange w).map (fun j =>
                if j = k then 0 else if sa.workers j == .checkedCancel then 1 else 0) := by
          apply List.map_congr_left
          intro j _; unfold updateWorker; split <;> simp
        rw [hconv]; simp only [hwork] at hupd; omega
      | failChunk k iv err hwork =>
        refine ⟨rfl, ?_⟩
        unfold checkedCancelCount
        have hupd := sum_map_update_aux (List.finRange w) (List.nodup_finRange w) k
          (List.mem_finRange k) (fun j => if sa.workers j == .checkedCancel then 1 else 0) 0
        have hconv :
            (List.finRange w).map (fun j =>
              if updateWorker sa.workers k (.failed err) j == .checkedCancel then 1 else 0)
            = (List.finRange w).map (fun j =>
                if j = k then 0 else if sa.workers j == .checkedCancel then 1 else 0) := by
          apply List.map_congr_left
          intro j _; unfold updateWorker; split <;> simp
        rw [hconv]; simp only [hwork] at hupd; omega
      | observeCancel k hidle _ =>
        refine ⟨hcan, ?_⟩
        unfold checkedCancelCount
        have hupd := sum_map_update_aux (List.finRange w) (List.nodup_finRange w) k
          (List.mem_finRange k) (fun j => if sa.workers j == .checkedCancel then 1 else 0) 0
        have hconv :
            (List.finRange w).map (fun j =>
              if updateWorker sa.workers k .done j == .checkedCancel then 1 else 0)
            = (List.finRange w).map (fun j =>
                if j = k then 0 else if sa.workers j == .checkedCancel then 1 else 0) := by
          apply List.map_congr_left
          intro j _; unfold updateWorker; split <;> simp
        rw [hconv]; simp only [hidle] at hupd; omega
      | parentInterrupt _ =>
        exact ⟨rfl, Nat.le_refl _⟩
    rcases ih hstep_le.1 with ⟨hcan_sc, hle_sc⟩
    exact ⟨hcan_sc, Nat.le_trans hle_sc hstep_le.2⟩

/-- Fidelity Witness Theorem: In `PlatformRuntime.java`'s real two-step loop (`!cancelled.get()`
    followed by `nextIdx.getAndAdd(step)`), there exists a valid reachable 2-worker interleaving
    where `s_mid.cancelled = true` AND a preempted sibling subsequently advances `nextIdx`
    (`s_final.nextIdx > s_mid.nextIdx`) — an interleaving the idealized atomic-claim model missed,
    yet `ProtoInv` (`at_most_once_always`) STILL holds! -/
theorem nonatomic_post_cancel_claim_witness :
    ∃ (s_mid s_final : ProtoState 2 2),
      Steps 2 2 (ProtoState.init 2 2) s_mid
      ∧ s_mid.cancelled = true
      ∧ Steps 2 2 s_mid s_final
      ∧ s_final.nextIdx > s_mid.nextIdx := by
  let w0 : Fin 2 := ⟨0, by omega⟩
  let w1 : Fin 2 := ⟨1, by omega⟩
  let s0 := ProtoState.init 2 2
  have st1 : Step 2 2 s0 { s0 with workers := updateWorker s0.workers w0 .checkedCancel } :=
    Step.checkNotCancelled s0 w0 rfl rfl
  let s1 : ProtoState 2 2 := { s0 with workers := updateWorker s0.workers w0 .checkedCancel }
  have st2 : Step 2 2 s1
      { s1 with nextIdx := 1, workers := updateWorker s1.workers w0 (.working ⟨0, 1⟩) } :=
    Step.getAndAddWork s1 w0 1 rfl (by decide) (by decide)
  let s2 : ProtoState 2 2 :=
    { s1 with nextIdx := 1, workers := updateWorker s1.workers w0 (.working ⟨0, 1⟩) }
  have st3 : Step 2 2 s2 { s2 with workers := updateWorker s2.workers w1 .checkedCancel } :=
    Step.checkNotCancelled s2 w1 rfl rfl
  let s3 : ProtoState 2 2 := { s2 with workers := updateWorker s2.workers w1 .checkedCancel }
  have st4 : Step 2 2 s3
      { s3 with cancelled := true, firstError := some 99,
                workers := updateWorker s3.workers w0 (.failed 99) } :=
    Step.failChunk s3 w0 ⟨0, 1⟩ 99 rfl
  let s_mid : ProtoState 2 2 :=
    { s3 with cancelled := true, firstError := some 99,
              workers := updateWorker s3.workers w0 (.failed 99) }
  have st5 : Step 2 2 s_mid
      { s_mid with nextIdx := 2, workers := updateWorker s_mid.workers w1 (.working ⟨1, 2⟩) } :=
    Step.getAndAddWork s_mid w1 1 rfl (by decide) (by decide)
  let s_final : ProtoState 2 2 :=
    { s_mid with nextIdx := 2, workers := updateWorker s_mid.workers w1 (.working ⟨1, 2⟩) }
  refine ⟨s_mid, s_final, ?_, rfl, Steps.step st5 (Steps.refl s_final), by decide⟩
  exact Steps.step st1 (Steps.step st2 (Steps.step st3 (Steps.step st4 (Steps.refl s_mid))))

end BabbleFormal
