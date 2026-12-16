/-
  BabbleFormal.PipelineRules
  Unbounded Lean 4 kernel-checked proofs of BIP042 stream & pipeline rewrite
  soundness (`R1`–`R8`, `PipelineRules.java`) and selectivity cost-model monotonicity
  (`BIP046-I2`, `BIP042-D3`).

  Streams are denoted as mathematical `List α`, discrete ascending/descending integer
  ranges as finite arithmetic progressions `ascRange`/`descRange` over `Int`, and
  parallel associative folds (`R8`) as arbitrary binary partition trees `ParTree α`.

  Checked exclusively against Lean's standard axioms (`propext`, `Quot.sound`, `Classical.choice`).
-/

namespace BabbleFormal.PipelineRules

/-! ## R1–R3: Stream fusion, filter fusion/split, and guard-safe filter commutativity -/

/-- `R1`: Fusing two consecutive `map` stages preserves exact element-wise output. -/
theorem r1_map_fusion {α β γ : Type} (f : α → β) (g : β → γ) (xs : List α) :
    (xs.map f).map g = xs.map (fun x => g (f x)) := by
  induction xs with
  | nil => rfl
  | cons x xs ih => simp [List.map, ih]

/-- `R1` (`flatMap`): Mapping over `flatMap` pushes cleanly inside each produced chunk. -/
theorem r1_flatMap_map {α β γ : Type} (f : α → List β) (g : β → γ) (xs : List α) :
    (xs.flatMap f).map g = xs.flatMap (fun x => (f x).map g) := by
  induction xs with
  | nil => rfl
  | cons x xs ih => simp only [List.flatMap_cons, List.map_append, ih]

/-- `R2`: Fusing two consecutive pure `filter` stages equals filtering by `p x && q x`. -/
theorem r2_filter_fusion {α : Type} (p q : α → Bool) (xs : List α) :
    (xs.filter p).filter q = xs.filter (fun x => p x && q x) := by
  induction xs with
  | nil => rfl
  | cons x xs ih =>
    by_cases hp : p x <;> by_cases hq : q x <;> simp [List.filter, hp, hq, ih]

/-- `R2` (split): Splitting a conjunctive filter enables partial push-down (`R4`) and clamping (`R6`). -/
theorem r2_filter_split {α : Type} (p q : α → Bool) (xs : List α) :
    xs.filter (fun x => p x && q x) = (xs.filter p).filter q :=
  (r2_filter_fusion p q xs).symm

/-- `R3`: Pure `filter` stages commute freely in stream order. -/
theorem r3_filter_reorder {α : Type} (p q : α → Bool) (xs : List α) :
    (xs.filter p).filter q = (xs.filter q).filter p := by
  rw [r2_filter_fusion, r2_filter_fusion]
  have hfn : (fun x => p x && q x) = (fun x => q x && p x) := by
    funext x
    exact Bool.and_comm (p x) (q x)
  rw [hfn]

/-! ## R4: Map-filter pushdown (4a independent field update, 4b monotone / injective substitution) -/

/-- General map-filter pushdown: `filter q (map f xs) = map f (filter p xs)` whenever `∀ x, q (f x) = p x`. -/
theorem r4_map_filter_pushdown {α β : Type} (f : α → β) (p : α → Bool) (q : β → Bool)
    (hp : ∀ x, q (f x) = p x) (xs : List α) :
    (xs.map f).filter q = (xs.filter p).map f := by
  induction xs with
  | nil => rfl
  | cons x xs ih =>
    simp only [List.map, List.filter]
    rw [hp x]
    cases p x <;> simp [List.map, ih]

/-- `R4a`: Filter pushdown past field-independent map `upd` whose projected fields `proj` are unchanged. -/
theorem r4a_map_filter_independent {ρ κ : Type} (upd : ρ → ρ) (proj : ρ → κ) (p : κ → Bool)
    (hind : ∀ r, proj (upd r) = proj r) (xs : List ρ) :
    (xs.map upd).filter (fun r => p (proj r)) = (xs.filter (fun r => p (proj r))).map upd :=
  r4_map_filter_pushdown upd (fun r => p (proj r)) (fun r => p (proj r))
    (fun r => congrArg p (hind r)) xs

theorem strict_mono_lt_iff (f : Int → Int) (hf : ∀ a b, a < b → f a < f b) (x c : Int) :
    (f x < f c) ↔ (x < c) := by
  constructor
  · intro hfx
    by_cases hxc : x < c
    · exact hxc
    · by_cases heq : x = c
      · subst heq; omega
      · have hcx : c < x := by omega
        have := hf c x hcx
        omega
  · exact hf x c

theorem strict_mono_le_iff (f : Int → Int) (hf : ∀ a b, a < b → f a < f b) (x c : Int) :
    (f x ≤ f c) ↔ (x ≤ c) := by
  constructor
  · intro hfx
    by_cases hxc : x ≤ c
    · exact hxc
    · have hcx : c < x := by omega
      have := hf c x hcx
      omega
  · intro hxc
    by_cases heq : x = c
    · subst heq; omega
    · have : x < c := by omega
      have := hf x c this
      omega

theorem injective_eq_iff {α β : Type} (f : α → β) (hf : ∀ a b, f a = f b → a = b) (x c : α) :
    (f x = f c) ↔ (x = c) :=
  ⟨fun h => hf x c h, fun h => congrArg f h⟩

/-- `R4b` (`<`): Strict monotonicity licenses pushing `f(x) < c0` through `map f` without re-sorting. -/
theorem r4b_map_filter_strict_mono_lt (f : Int → Int) (hf : ∀ a b, a < b → f a < f b)
    (c : Int) (xs : List Int) :
    (xs.map f).filter (fun y => decide (y < f c)) =
      (xs.filter (fun x => decide (x < c))).map f := by
  refine r4_map_filter_pushdown f (fun x => decide (x < c)) (fun y => decide (y < f c)) ?_ xs
  intro x
  simp only [decide_eq_decide]
  exact strict_mono_lt_iff f hf x c

theorem r4b_map_filter_injective_eq {α β : Type} [DecidableEq α] [DecidableEq β]
    (f : α → β) (hf : ∀ a b, f a = f b → a = b) (c : α) (xs : List α) :
    (xs.map f).filter (fun y => decide (y = f c)) =
      (xs.filter (fun x => decide (x = c))).map f := by
  refine r4_map_filter_pushdown f (fun x => decide (x = c)) (fun y => decide (y = f c)) ?_ xs
  intro x
  simp only [decide_eq_decide]
  exact injective_eq_iff f hf x c

/-! ## R5: Left-to-right insertion-order `distinct` pushdown past injective `map` -/

/-- Insertion-order deduplication retaining the first occurrence of every distinct element. -/
def dedup {α : Type} [DecidableEq α] : List α → List α
  | [] => []
  | x :: xs => x :: (dedup xs).filter (fun y => decide (y ≠ x))

private theorem dedup_filter_neq {α β : Type} [DecidableEq α] [DecidableEq β]
    (f : α → β) (hf : ∀ a b, f a = f b → a = b) (x : α) (ys : List α) :
    (ys.map f).filter (fun z => decide (z ≠ f x)) =
      ((ys.filter (fun y => decide (y ≠ x))).map f) := by
  refine r4_map_filter_pushdown f (fun y => decide (y ≠ x)) (fun z => decide (z ≠ f x)) ?_ ys
  intro y
  simp only [decide_eq_decide]
  exact ⟨fun hne hyx => hne (congrArg f hyx), fun hne hfyx => hne (hf y x hfyx)⟩

/-- `R5`: For any injective `f` on reflexive equality, `distinct (map f xs) = map f (distinct xs)`. -/
theorem r5_injective_distinct_pushdown {α β : Type} [DecidableEq α] [DecidableEq β]
    (f : α → β) (hf : ∀ a b, f a = f b → a = b) (xs : List α) :
    dedup (xs.map f) = (dedup xs).map f := by
  induction xs with
  | nil => rfl
  | cons x xs ih =>
    simp only [List.map, dedup, ih, dedup_filter_neq f hf x]

/-! ## R6: Exact range-domain bound clamping for ascending inclusive & exclusive integer ranges -/

/-- Ascending arithmetic progression `[lo, lo + 1, ..., lo + len - 1]`. -/
def ascRange (lo : Int) : Nat → List Int
  | 0 => []
  | n + 1 => lo :: ascRange (lo + 1) n

/-- Babble ascending inclusive range `lo..hi`. -/
def inclRange (lo hi : Int) : List Int :=
  if lo ≤ hi then ascRange lo (hi - lo + 1).toNat else []

/-- Babble ascending exclusive range `lo..<hi`. -/
def exclRange (lo hi : Int) : List Int :=
  if lo < hi then ascRange lo (hi - lo).toNat else []

theorem mem_ascRange (lo x : Int) (n : Nat) :
    x ∈ ascRange lo n ↔ lo ≤ x ∧ x < lo + n := by
  induction n generalizing lo with
  | zero =>
    simp only [ascRange, List.not_mem_nil, Int.ofNat_zero, Int.add_zero]
    exact ⟨fun h => False.elim h, fun ⟨h1, h2⟩ => by omega⟩
  | succ n ih =>
    simp only [ascRange, List.mem_cons, ih]
    omega

private theorem ascRange_filter_le (lo c : Int) (n : Nat) :
    (ascRange lo n).filter (fun x => decide (x ≤ c)) =
      ascRange lo (min n (if lo ≤ c then (c - lo + 1).toNat else 0)) := by
  induction n generalizing lo with
  | zero => simp [ascRange]
  | succ n ih =>
    simp only [ascRange, List.filter]
    by_cases hle : lo ≤ c
    · have h1 : decide (lo ≤ c) = true := decide_eq_true hle
      rw [h1]
      simp only [ih (lo + 1)]
      by_cases hle1 : lo + 1 ≤ c
      · have heq : min (n + 1) (c - lo + 1).toNat = min n (c - (lo + 1) + 1).toNat + 1 := by
          omega
        simp [hle, hle1, heq, ascRange]
      · have heq : min (n + 1) (c - lo + 1).toNat = 1 := by omega
        simp [hle, hle1, heq, ascRange]
    · have hle1 : ¬(lo + 1 ≤ c) := by omega
      simp [hle, hle1, ih (lo + 1), ascRange]

/-- `R6` (`x ≤ c` on `lo..hi`): clamping to `lo..min(hi, c)` matches filtering step-for-step. -/
theorem r6_clamp_incl_le (lo hi c : Int) :
    (inclRange lo hi).filter (fun x => decide (x ≤ c)) = inclRange lo (min hi c) := by
  unfold inclRange
  by_cases h1 : lo ≤ hi
  · by_cases h2 : lo ≤ c
    · have hm : lo ≤ min hi c := by omega
      simp only [h1, h2, hm, ↓reduceIte, ascRange_filter_le]
      congr 1
      omega
    · have hm : ¬(lo ≤ min hi c) := by omega
      simp only [h1, h2, hm, ↓reduceIte, ascRange_filter_le, Nat.min_zero]
      rfl
  · have hm : ¬(lo ≤ min hi c) := by omega
    simp [h1, hm]

/-- `R6` (`x < c` on `lo..hi`): clamping to `lo..min(hi, c - 1)` matches filtering step-for-step. -/
theorem r6_clamp_incl_lt (lo hi c : Int) :
    (inclRange lo hi).filter (fun x => decide (x < c)) = inclRange lo (min hi (c - 1)) := by
  have hfn : (fun x => decide (x < c)) = (fun x => decide (x ≤ c - 1)) := by
    funext x
    simp only [decide_eq_decide]
    omega
  rw [hfn]
  exact r6_clamp_incl_le lo hi (c - 1)

/-- `R6` (`x < c` on `lo..<hi`): clamping to `lo..<min(hi, c)` matches filtering step-for-step. -/
theorem r6_clamp_excl_lt (lo hi c : Int) :
    (exclRange lo hi).filter (fun x => decide (x < c)) = exclRange lo (min hi c) := by
  unfold exclRange
  have hfn : (fun x => decide (x < c)) = (fun x => decide (x ≤ c - 1)) := by
    funext x; simp only [decide_eq_decide]; omega
  rw [hfn]
  by_cases h1 : lo < hi
  · by_cases h2 : lo ≤ c - 1
    · have hm : lo < min hi c := by omega
      simp only [h1, h2, hm, ↓reduceIte, ascRange_filter_le]
      congr 1
      omega
    · have hm : ¬(lo < min hi c) := by omega
      simp only [h1, h2, hm, ↓reduceIte, ascRange_filter_le, Nat.min_zero]
      rfl
  · have hm : ¬(lo < min hi c) := by omega
    simp [h1, hm]

private theorem ascRange_filter_ge (lo c : Int) (n : Nat) :
    (ascRange lo n).filter (fun x => decide (x ≥ c)) =
      if c ≤ lo then ascRange lo n else ascRange c (n - (c - lo).toNat) := by
  induction n generalizing lo with
  | zero =>
    by_cases hge : c ≤ lo
    · simp [hge, ascRange]
    · simp [hge, ascRange]
  | succ n ih =>
    simp only [ascRange, List.filter]
    by_cases hge : c ≤ lo
    · have h1 : decide (lo ≥ c) = true := decide_eq_true (by omega)
      have hc1 : c ≤ lo + 1 := by omega
      rw [h1]
      simp only [ih (lo + 1), hge, hc1, ↓reduceIte]
    · have h0 : decide (lo ≥ c) = false := decide_eq_false (by omega)
      rw [h0]
      simp only [ih (lo + 1), hge, ↓reduceIte]
      by_cases hc1 : c ≤ lo + 1
      · have heq : c = lo + 1 := by omega
        subst heq
        have hdrop : (n + 1 - (lo + 1 - lo).toNat) = n := by omega
        simp [hdrop]
      · have hstep : (n + 1 - (c - lo).toNat) = (n - (c - (lo + 1)).toNat) := by omega
        simp [hc1, hstep]

/-- `R6` (`x ≥ c` on `lo..hi`): clamping to `max(lo, c)..hi` matches filtering step-for-step. -/
theorem r6_clamp_incl_ge (lo hi c : Int) :
    (inclRange lo hi).filter (fun x => decide (x ≥ c)) = inclRange (max lo c) hi := by
  unfold inclRange
  by_cases h1 : lo ≤ hi
  · simp only [h1, ↓reduceIte, ascRange_filter_ge]
    by_cases hge : c ≤ lo
    · have hm : max lo c = lo := by omega
      simp [h1, hge, hm]
    · by_cases hchi : c ≤ hi
      · have hm : max lo c = c := by omega
        have hlen : (hi - lo + 1).toNat - (c - lo).toNat = (hi - c + 1).toNat := by omega
        simp [hge, hchi, hm, hlen]
      · have hm : ¬(max lo c ≤ hi) := by omega
        have hsub : (hi - lo + 1).toNat - (c - lo).toNat = 0 := by omega
        simp [hge, hm, hsub, ascRange]
  · have hm : ¬(max lo c ≤ hi) := by omega
    simp [h1, hm]

/-- `R6` (`x > c` on `lo..hi`): clamping to `max(lo, c + 1)..hi` matches filtering step-for-step. -/
theorem r6_clamp_incl_gt (lo hi c : Int) :
    (inclRange lo hi).filter (fun x => decide (x > c)) = inclRange (max lo (c + 1)) hi := by
  have hfn : (fun x => decide (x > c)) = (fun x => decide (x ≥ c + 1)) := by
    funext x
    simp only [decide_eq_decide]
    omega
  rw [hfn]
  exact r6_clamp_incl_ge lo hi (c + 1)

/-! ## R7: Monotone early termination (`PIPE_TAKE_WHILE`) and whole-range guard (`PIPE_GUARD_RANGE`) -/

/-- Exact `takeWhile` prefix operator matching `PIPE_TAKE_WHILE` lowering. -/
def takeWhile {α : Type} (p : α → Bool) : List α → List α
  | [] => []
  | x :: xs => if p x then x :: takeWhile p xs else []

/-- Descending arithmetic progression `[hi, hi - 1, ..., hi - len + 1]`. -/
def descRange (hi : Int) : Nat → List Int
  | 0 => []
  | n + 1 => hi :: descRange (hi - 1) n

/-- Babble descending inclusive range `hi..lo`. -/
def descInclRange (hi lo : Int) : List Int :=
  if lo ≤ hi then descRange hi (hi - lo + 1).toNat else []

theorem mem_descRange (hi x : Int) (n : Nat) :
    x ∈ descRange hi n ↔ hi - n < x ∧ x ≤ hi := by
  induction n generalizing hi with
  | zero =>
    simp only [descRange, List.not_mem_nil, Int.ofNat_zero, Int.sub_zero]
    exact ⟨fun h => False.elim h, fun ⟨h1, h2⟩ => by omega⟩
  | succ n ih =>
    simp only [descRange, List.mem_cons, ih]
    omega

private theorem filter_eq_nil_of_all_false {α : Type} (p : α → Bool) :
    ∀ xs : List α, (∀ y ∈ xs, p y = false) → xs.filter p = []
  | [], _ => rfl
  | x :: xs, h => by
    have hx : p x = false := h x (by simp)
    have hxs : ∀ y ∈ xs, p y = false := fun y hy => h y (by simp [hy])
    simp [List.filter, hx, filter_eq_nil_of_all_false p xs hxs]

private theorem takeWhile_eq_filter_ascRange (p : Int → Bool)
    (hp : ∀ a b, a ≤ b → p a = false → p b = false) (lo : Int) (n : Nat) :
    takeWhile p (ascRange lo n) = (ascRange lo n).filter p := by
  induction n generalizing lo with
  | zero => rfl
  | succ n ih =>
    simp only [ascRange, takeWhile, List.filter]
    cases hpx : p lo with
    | true => simp [ih (lo + 1)]
    | false =>
      simp only [Bool.false_eq_true, ↓reduceIte]
      symm
      refine filter_eq_nil_of_all_false p (ascRange (lo + 1) n) ?_
      intro y hy
      rw [mem_ascRange] at hy
      exact hp lo y (by omega) hpx

private theorem takeWhile_eq_filter_descRange (p : Int → Bool)
    (hp : ∀ a b, b ≤ a → p a = false → p b = false) (hi : Int) (n : Nat) :
    takeWhile p (descRange hi n) = (descRange hi n).filter p := by
  induction n generalizing hi with
  | zero => rfl
  | succ n ih =>
    simp only [descRange, takeWhile, List.filter]
    cases hpx : p hi with
    | true => simp [ih (hi - 1)]
    | false =>
      simp only [Bool.false_eq_true, ↓reduceIte]
      symm
      refine filter_eq_nil_of_all_false p (descRange (hi - 1) n) ?_
      intro y hy
      rw [mem_descRange] at hy
      exact hp hi y (by omega) hpx

/-- `R7` (ascending `f x ≤ lim`): `takeWhile` equals full `filter` whenever `f` is monotone. -/
theorem r7_monotone_takeWhile_asc_le (f : Int → Int) (hf : ∀ a b, a ≤ b → f a ≤ f b)
    (lo hi lim : Int) :
    takeWhile (fun x => decide (f x ≤ lim)) (inclRange lo hi) =
      (inclRange lo hi).filter (fun x => decide (f x ≤ lim)) := by
  unfold inclRange
  split
  · refine takeWhile_eq_filter_ascRange (fun x => decide (f x ≤ lim)) ?_ lo _
    intro a b hab hfa
    rw [decide_eq_false_iff_not] at hfa ⊢
    have := hf a b hab
    omega
  · rfl

/-- `R7` (ascending `f x < lim`): `takeWhile` equals full `filter` whenever `f` is monotone. -/
theorem r7_monotone_takeWhile_asc_lt (f : Int → Int) (hf : ∀ a b, a ≤ b → f a ≤ f b)
    (lo hi lim : Int) :
    takeWhile (fun x => decide (f x < lim)) (inclRange lo hi) =
      (inclRange lo hi).filter (fun x => decide (f x < lim)) := by
  unfold inclRange
  split
  · refine takeWhile_eq_filter_ascRange (fun x => decide (f x < lim)) ?_ lo _
    intro a b hab hfa
    rw [decide_eq_false_iff_not] at hfa ⊢
    have := hf a b hab
    omega
  · rfl

/-- `R7` (descending `f x ≥ lim`): `takeWhile` equals full `filter` whenever `f` is monotone. -/
theorem r7_monotone_takeWhile_desc_ge (f : Int → Int) (hf : ∀ a b, a ≤ b → f a ≤ f b)
    (hi lo lim : Int) :
    takeWhile (fun x => decide (f x ≥ lim)) (descInclRange hi lo) =
      (descInclRange hi lo).filter (fun x => decide (f x ≥ lim)) := by
  unfold descInclRange
  split
  · refine takeWhile_eq_filter_descRange (fun x => decide (f x ≥ lim)) ?_ hi _
    intro a b hba hfa
    rw [decide_eq_false_iff_not] at hfa ⊢
    have := hf b a hba
    omega
  · rfl

/-- `R7` (`PIPE_GUARD_RANGE` on `lo..hi` with `f x ≥ lim`):
hoisting `lo ≤ hi ∧ f hi ≥ lim` avoids touching any element when the guard fails. -/
theorem r7_monotone_guardRange_incl_ge (f : Int → Int) (hf : ∀ a b, a ≤ b → f a ≤ f b)
    (lo hi lim : Int) :
    (inclRange lo hi).filter (fun x => decide (f x ≥ lim)) =
      if lo ≤ hi ∧ f hi ≥ lim then
        (inclRange lo hi).filter (fun x => decide (f x ≥ lim))
      else [] := by
  by_cases hg : lo ≤ hi ∧ f hi ≥ lim
  · simp [hg]
  · simp only [hg, ↓reduceIte]
    unfold inclRange
    by_cases hle : lo ≤ hi
    · simp only [hle, ↓reduceIte]
      have hfhi : ¬(f hi ≥ lim) := fun h => hg ⟨hle, h⟩
      refine filter_eq_nil_of_all_false _ _ ?_
      intro x hx
      rw [mem_ascRange] at hx
      have hsum : lo + ↑((hi - lo + 1).toNat) = hi + 1 := by omega
      have hxhi : x ≤ hi := by omega
      have := hf x hi hxhi
      rw [decide_eq_false_iff_not]
      omega
    · simp [hle]

/-! ## R8: Arbitrary tree partition equivalence for associative parallel folds -/

/-- Binary fork-join partition tree of stream elements (`BIP042` `R8` / `BIP043`). -/
inductive ParTree (α : Type) where
  | empty
  | leaf (x : α)
  | node (l r : ParTree α)

def ParTree.toList {α : Type} : ParTree α → List α
  | .empty => []
  | .leaf x => [x]
  | .node l r => l.toList ++ r.toList

def ParTree.reduce {α : Type} (op : α → α → α) (id : α) : ParTree α → α
  | .empty => id
  | .leaf x => x
  | .node l r => op (l.reduce op id) (r.reduce op id)

private theorem foldl_assoc {α : Type} (op : α → α → α)
    (hassoc : ∀ a b c, op (op a b) c = op a (op b c)) :
    ∀ (xs : List α) (a b : α), xs.foldl op (op a b) = op a (xs.foldl op b)
  | [], _, _ => rfl
  | x :: xs, a, b => by
    simp only [List.foldl, hassoc]
    exact foldl_assoc op hassoc xs a (op b x)

private theorem foldl_append {α : Type} (op : α → α → α) (xs ys : List α) (init : α) :
    (xs ++ ys).foldl op init = ys.foldl op (xs.foldl op init) := by
  induction xs generalizing init with
  | nil => rfl
  | cons x xs ih => simp [List.foldl, ih]

/-- `R8`: Every binary split tree `t` evaluates identically to sequential left-to-right `foldl`. -/
theorem r8_associative_tree_reduce {α : Type} (op : α → α → α) (id : α)
    (hassoc : ∀ a b c, op (op a b) c = op a (op b c))
    (hidl : ∀ a, op id a = a) (hidr : ∀ a, op a id = a) (t : ParTree α) :
    t.reduce op id = t.toList.foldl op id := by
  induction t with
  | empty => rfl
  | leaf x => simp [ParTree.reduce, ParTree.toList, List.foldl, hidl]
  | node l r ihl ihr =>
    simp only [ParTree.reduce, ParTree.toList, ihl, ihr, foldl_append]
    have hl := foldl_assoc op hassoc r.toList (l.toList.foldl op id) id
    rw [hidr] at hl
    exact hl.symm

/-! ## Cost model monotonicity (`PipelineRules.computePipelineCost`) -/

def satAdd (a b : Nat) : Nat := min 1000000 (a + b)

def satMul2 (a : Nat) : Nat := min 1000000 (2 * a)

theorem satAdd_mono {a1 a2 b1 b2 : Nat} (ha : a1 ≤ a2) (hb : b1 ≤ b2) :
    satAdd a1 b1 ≤ satAdd a2 b2 := by
  unfold satAdd; omega

theorem satMul2_mono {a1 a2 : Nat} (ha : a1 ≤ a2) : satMul2 a1 ≤ satMul2 a2 := by
  unfold satMul2; omega

theorem pipe_filter_cost_mono {s1 s2 p1 p2 : Nat} (hs : s1 ≤ s2) (hp : p1 ≤ p2) :
    satAdd 20 (satAdd (satMul2 s1) (satMul2 p1)) ≤
      satAdd 20 (satAdd (satMul2 s2) (satMul2 p2)) :=
  satAdd_mono (Nat.le_refl 20) (satAdd_mono (satMul2_mono hs) (satMul2_mono hp))

theorem r1_materialize_strict_cost {c : Nat} (hc : c + 1 ≤ 1000000) :
    c < satAdd 200 c := by
  unfold satAdd; omega

theorem r2_fusion_cost_le (s p q : Nat) :
    satAdd 20 (satAdd (satMul2 s) (satMul2 (satAdd 4 (satAdd (satMul2 p) q)))) ≤
      satAdd 20 (satAdd (satMul2 (satAdd 20 (satAdd (satMul2 s) (satMul2 p)))) (satMul2 q)) := by
  unfold satAdd satMul2
  omega

end BabbleFormal.PipelineRules
