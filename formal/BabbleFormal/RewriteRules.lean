/-
  BabbleFormal.RewriteRules
  Unbounded Lean 4 kernel-checked proofs of Babble algebraic/bitwise optimizer
  rewrite soundness, modular-ring cancellation, floored division/modulo identities,
  odd-multiplier injectivity over i32/i64, AlgebraicVerifier's Sign lattice
  (BIP046-I2, BIP027, BIP064-I2), and imprecise exception reordering (BIP096-D7).

  Checked exclusively against Lean's standard axioms (`propext`, `Quot.sound`, `Classical.choice`).
-/
import BabbleFormal.Core.Num

namespace BabbleFormal.RewriteRules

open BabbleFormal.Core

/-! ## 1. Wrapped arithmetic & modular-ring helpers -/

theorem modulus_eq_pow_bits (k : IntKind) : k.modulus = (2 : Int) ^ k.bits := by
  cases k <;> decide

theorem mod_eq_zero_of_wrap_eq {k : IntKind} {u v : Int} (h : wrap k u = wrap k v) :
    (u - v) % k.modulus = 0 := by
  unfold wrap at h
  cases k <;> simp only [IntKind.half, IntKind.modulus] at h ⊢ <;> omega

theorem floorDiv_eq_some_iff (k : IntKind) (a b q : Int) :
    Int'.floorDiv k a b = some q ↔ b ≠ 0 ∧ q = wrap k (Int.fdiv a b) := by
  unfold Int'.floorDiv
  by_cases hb : b = 0
  · simp [hb]
  · simp [hb, eq_comm]

theorem floorMod_eq_some_iff (k : IntKind) (a b r : Int) :
    Int'.floorMod k a b = some r ↔ b ≠ 0 ∧ r = wrap k (Int.fmod a b) := by
  unfold Int'.floorMod
  by_cases hb : b = 0
  · simp [hb]
  · simp [hb, eq_comm]

private theorem fmod_neg_bounds (a : Int) :
    ∀ {b : Int}, b < 0 → b < Int.fmod a b ∧ Int.fmod a b ≤ 0
  | Int.ofNat n, hb => by
    change (n : Int) < 0 at hb
    omega
  | Int.negSucc n, _ => by
    cases a with
    | ofNat m =>
      cases m with
      | zero => simp [Int.fmod]
      | succ m' =>
        simp only [Int.fmod]
        have hlt : m' % Nat.succ n < Nat.succ n := Nat.mod_lt m' (Nat.succ_pos n)
        by_cases hlt_n : m' % Nat.succ n < n
        · rw [Int.subNatNat_of_lt hlt_n]
          rcases Nat.exists_eq_succ_of_ne_zero (by omega : n - m' % Nat.succ n ≠ 0) with ⟨k, hk⟩
          rw [hk, Nat.pred_succ]
          change Int.negSucc n < Int.negSucc k ∧ Int.negSucc k ≤ 0
          omega
        · have heq : m' % Nat.succ n = n := by omega
          rw [heq, Int.subNatNat_of_le (Nat.le_refl n)]
          omega
    | negSucc m =>
      simp only [Int.fmod]
      have hlt : Nat.succ m % Nat.succ n < Nat.succ n := Nat.mod_lt (Nat.succ m) (Nat.succ_pos n)
      change (Int.negSucc n) < -(↑(Nat.succ m % Nat.succ n) : Int) ∧
        -(↑(Nat.succ m % Nat.succ n) : Int) ≤ 0
      omega

private theorem fmod_nonpos_of_neg (a : Int) {b : Int} (hb : b < 0) : Int.fmod a b ≤ 0 :=
  (fmod_neg_bounds a hb).2

private theorem lt_fmod_of_neg (a : Int) {b : Int} (hb : b < 0) : b < Int.fmod a b :=
  (fmod_neg_bounds a hb).1

/-! ## 2. Wrapped floored-division reconstruction and identities -/

/-- Exact reconstruction modulo overflow (including `MIN_VALUE // -1` and `MIN_VALUE mod -1`):
`b * (a // b) + (a mod b) == a` whenever `a` is in range of `k` and `b ≠ 0`. -/
theorem floorDiv_floorMod_reconstruct_wrap {k : IntKind} {a b q r : Int}
    (ha : InRange k a)
    (hq : Int'.floorDiv k a b = some q)
    (hr : Int'.floorMod k a b = some r) :
    Int'.add k (Int'.mul k b q) r = a := by
  rw [floorDiv_eq_some_iff] at hq
  rw [floorMod_eq_some_iff] at hr
  rcases hq with ⟨_, rfl⟩
  rcases hr with ⟨_, rfl⟩
  unfold Int'.add Int'.mul
  rw [wrap_add_wrap_right, wrap_mul_wrap_right, wrap_add_wrap_left]
  rw [Int.mul_fdiv_add_fmod]
  exact wrap_of_inRange ha

theorem floorDiv_one {k : IntKind} {a : Int} (ha : InRange k a) :
    Int'.floorDiv k a 1 = some a := by
  unfold Int'.floorDiv
  have h1 : (1 : Int) ≠ 0 := by decide
  simp only [h1, ite_false, Int.fdiv_one, wrap_of_inRange ha]

theorem floorDiv_neg_one {k : IntKind} {a : Int} (_ha : InRange k a) :
    Int'.floorDiv k a (-1) = some (Int'.neg k a) := by
  unfold Int'.floorDiv Int'.neg
  have h1 : (-1 : Int) ≠ 0 := by decide
  have hr := Int.mul_fdiv_add_fmod a (-1)
  have hmod1 := fmod_nonpos_of_neg a (by omega : (-1 : Int) < 0)
  have hmod2 := lt_fmod_of_neg a (by omega : (-1 : Int) < 0)
  have hf : Int.fdiv a (-1) = -a := by omega
  simp only [h1, ite_false, hf]

theorem floorMod_one (k : IntKind) (a : Int) : Int'.floorMod k a 1 = some 0 := by
  unfold Int'.floorMod
  have h1 : (1 : Int) ≠ 0 := by decide
  simp only [h1, ite_false, Int.fmod_one]
  exact congrArg some (wrap_of_inRange (by unfold InRange; have := half_pos k; omega))

theorem floorMod_neg_one (k : IntKind) (a : Int) : Int'.floorMod k a (-1) = some 0 := by
  unfold Int'.floorMod
  have h1 : (-1 : Int) ≠ 0 := by decide
  have hmod1 := fmod_nonpos_of_neg a (by omega : (-1 : Int) < 0)
  have hmod2 := lt_fmod_of_neg a (by omega : (-1 : Int) < 0)
  have hf : Int.fmod a (-1) = 0 := by omega
  simp only [h1, ite_false, hf]
  exact congrArg some (wrap_of_inRange (by unfold InRange; have := half_pos k; omega))

theorem floorDiv_zero (k : IntKind) {b : Int} (hb : b ≠ 0) :
    Int'.floorDiv k 0 b = some 0 := by
  unfold Int'.floorDiv
  simp only [hb, ite_false, Int.zero_fdiv]
  exact congrArg some (wrap_of_inRange (by unfold InRange; have := half_pos k; omega))

theorem floorMod_zero (k : IntKind) {b : Int} (hb : b ≠ 0) :
    Int'.floorMod k 0 b = some 0 := by
  unfold Int'.floorMod
  simp only [hb, ite_false, Int.zero_fmod]
  exact congrArg some (wrap_of_inRange (by unfold InRange; have := half_pos k; omega))

theorem floorMod_self (k : IntKind) {b : Int} (hb : b ≠ 0) :
    Int'.floorMod k b b = some 0 := by
  unfold Int'.floorMod
  simp only [hb, ite_false, Int.fmod_self]
  exact congrArg some (wrap_of_inRange (by unfold InRange; have := half_pos k; omega))

theorem floorDiv_self {k : IntKind} {b : Int} (_hbRange : InRange k b) (hb : b ≠ 0) :
    Int'.floorDiv k b b = some 1 := by
  unfold Int'.floorDiv
  simp only [hb, ite_false, Int.fdiv_self hb]
  exact congrArg some (wrap_of_inRange (by
    unfold InRange; cases k <;> simp only [IntKind.half] <;> omega))

private theorem inRange_fmod {k : IntKind} {a b : Int} (hbRange : InRange k b) (hb : b ≠ 0) :
    InRange k (Int.fmod a b) := by
  unfold InRange at hbRange ⊢
  by_cases hpos : 0 < b
  · have h1 := Int.fmod_nonneg_of_pos a hpos
    have h2 := Int.fmod_lt_of_pos a hpos
    omega
  · have hneg : b < 0 := by omega
    have h1 := fmod_nonpos_of_neg a hneg
    have h2 := lt_fmod_of_neg a hneg
    omega

/-- `(a mod b) mod b == a mod b` (repeated-divisor idempotence). -/
theorem floorMod_idem {k : IntKind} {a b r : Int} (hbRange : InRange k b)
    (h : Int'.floorMod k a b = some r) :
    Int'.floorMod k r b = some r := by
  rw [floorMod_eq_some_iff] at h ⊢
  rcases h with ⟨hb, rfl⟩
  refine ⟨hb, ?_⟩
  have hr : InRange k (Int.fmod a b) := inRange_fmod hbRange hb
  have hrw : wrap k (Int.fmod a b) = Int.fmod a b := wrap_of_inRange hr
  rw [hrw, Int.fmod_fmod, hrw]

/-- Non-overflow factor cancellation (`(x * b) // b == x` when `x * b` does not overflow `k`). -/
theorem floorDiv_mul_cancel_no_overflow {k : IntKind} {x b : Int}
    (hx : InRange k x) (hxb : InRange k (x * b)) (hb : b ≠ 0) :
    Int'.floorDiv k (Int'.mul k x b) b = some x := by
  unfold Int'.floorDiv Int'.mul
  rw [wrap_of_inRange hxb, Int.mul_fdiv_cancel x hb, wrap_of_inRange hx]
  simp [hb]

/-! ## 3. Wrapping cancellations, constant gathering, and `$abs` symmetry -/

theorem neg_neg_of_inRange {k : IntKind} {x : Int} (hx : InRange k x) :
    Int'.neg k (Int'.neg k x) = x := by
  unfold Int'.neg
  have h1 : -(wrap k (-x)) = (-1 : Int) * wrap k (-x) := by omega
  rw [h1, wrap_mul_wrap_right]
  have h2 : (-1 : Int) * (-x) = x := by omega
  rw [h2, wrap_of_inRange hx]

theorem sub_add_cancel {k : IntKind} {x y : Int} (hx : InRange k x) :
    Int'.add k (Int'.sub k x y) y = x := by
  unfold Int'.add Int'.sub
  rw [wrap_add_wrap_left]
  have h : x - y + y = x := by omega
  rw [h, wrap_of_inRange hx]

theorem add_sub_cancel_right {k : IntKind} {x y : Int} (hx : InRange k x) :
    Int'.sub k (Int'.add k x y) y = x := by
  rw [Int'.sub_eq_add_neg, Int'.add_assoc]
  have h0 : Int'.add k y (Int'.neg k y) = 0 := by
    rw [← Int'.sub_eq_add_neg, Int'.sub_self]
  rw [h0]
  unfold Int'.add
  rw [Int.add_zero, wrap_of_inRange hx]

theorem add_sub_cancel_left {k : IntKind} {x y : Int} (hy : InRange k y) :
    Int'.sub k (Int'.add k x y) x = y := by
  rw [Int'.add_comm, add_sub_cancel_right hy]

theorem sub_sub_self_left (k : IntKind) (x y : Int) :
    Int'.sub k (Int'.sub k x y) x = Int'.neg k y := by
  unfold Int'.sub Int'.neg
  have h : wrap k (x - y) - x = wrap k (x - y) + (-x) := by omega
  rw [h, wrap_add_wrap_left]
  have h2 : x - y + (-x) = -y := by omega
  rw [h2]

theorem add_const_gather (k : IntKind) (x c1 c2 : Int) :
    Int'.add k (Int'.add k x c1) c2 = Int'.add k x (Int'.add k c1 c2) :=
  Int'.add_assoc k x c1 c2

theorem mul_const_gather (k : IntKind) (x c1 c2 : Int) :
    Int'.mul k (Int'.mul k x c1) c2 = Int'.mul k x (Int'.mul k c1 c2) :=
  Int'.mul_assoc k x c1 c2

/-- Wrapping Babble `$abs(x)`: `if x < 0 then -x else x` (with `wabs(-MIN_VALUE) == MIN_VALUE`). -/
def wabs (k : IntKind) (x : Int) : Int :=
  if x < 0 then Int'.neg k x else x

/-- `$abs(-x) == $abs(x)` across all `InRange k x` (including `x = MIN_VALUE` where `-x == MIN_VALUE`). -/
theorem wabs_neg {k : IntKind} {x : Int} (hx : InRange k x) :
    wabs k (Int'.neg k x) = wabs k x := by
  unfold InRange at hx
  unfold wabs Int'.neg
  by_cases hmin : x = -k.half
  · subst hmin
    cases k <;> decide
  · have hnx_wrap : wrap k (-x) = -x :=
      wrap_of_inRange (by unfold InRange; omega)
    have hnnx_wrap : wrap k (-(-x)) = x := by
      have h2 : -(-x) = x := by omega
      rw [h2]
      exact wrap_of_inRange (by unfold InRange; exact hx)
    rw [hnx_wrap]
    by_cases hlt : x < 0
    · have hngt : ¬(-x < 0) := by omega
      simp only [hlt, hngt, ↓reduceIte]
    · by_cases hzero : x = 0
      · subst hzero; simp
      · have hnlt : -x < 0 := by omega
        simp only [hlt, hnlt, ↓reduceIte, hnnx_wrap]

/-! ## 4. Odd-multiplier modular injectivity over `i32` / `i64` -/

private theorem two_pow_pos (n : Nat) : (0 : Int) < (2 : Int) ^ n := by
  induction n with
  | zero => decide
  | succ n ih =>
    rw [Int.pow_succ]
    omega

private theorem odd_mul_odd (qd qc : Int) :
    ((2 * qd + 1) * (2 * qc + 1)) % 2 = 1 := by
  have h1 : (2 * qd + 1) * (2 * qc + 1) =
      2 * (qd * (2 * qc) + qd + qc) + 1 := by
    rw [Int.add_mul, Int.mul_add, Int.mul_add, Int.one_mul, Int.mul_one, Int.mul_assoc]
    omega
  omega

private theorem even_of_even_mul_odd {d c : Int} (hc : c % 2 ≠ 0) (h : (d * c) % 2 = 0) :
    d % 2 = 0 := by
  by_cases hd0 : d % 2 = 0
  · exact hd0
  · have hd : d = 2 * (d / 2) + 1 := by omega
    have hc1 : c = 2 * (c / 2) + 1 := by omega
    have hprod : (d * c) % 2 = 1 := by
      have hm : d * c = (2 * (d / 2) + 1) * (2 * (c / 2) + 1) := by
        rw [← hd, ← hc1]
      rw [hm]
      exact odd_mul_odd (d / 2) (c / 2)
    omega

private theorem pow_two_mod_zero_of_mul_odd (c : Int) (hc : c % 2 ≠ 0) :
    ∀ (n : Nat) (d : Int), (d * c) % ((2 : Int) ^ n) = 0 → d % ((2 : Int) ^ n) = 0 := by
  intro n
  induction n with
  | zero =>
    intro d _
    simp
  | succ n ih =>
    intro d h
    have hpow : (2 : Int) ^ (n + 1) = 2 * ((2 : Int) ^ n) := by
      rw [Int.pow_succ, Int.mul_comm]
    rw [hpow] at h ⊢
    have h_div : d * c = 2 * ((2 : Int) ^ n * ((d * c) / (2 * (2 : Int) ^ n))) := by
      have hm := Int.emod_add_ediv_mul (d * c) (2 * (2 : Int) ^ n)
      rw [h, Int.zero_add] at hm
      have hcomm : (d * c) / (2 * (2 : Int) ^ n) * (2 * (2 : Int) ^ n) =
          (2 * (2 : Int) ^ n) * ((d * c) / (2 * (2 : Int) ^ n)) := Int.mul_comm _ _
      calc d * c = (d * c) / (2 * (2 : Int) ^ n) * (2 * (2 : Int) ^ n) := hm.symm
        _ = 2 * (2 : Int) ^ n * ((d * c) / (2 * (2 : Int) ^ n)) := hcomm
        _ = 2 * ((2 : Int) ^ n * ((d * c) / (2 * (2 : Int) ^ n))) := Int.mul_assoc _ _ _
    have heven_dc : (d * c) % 2 = 0 := by omega
    have heven_d : d % 2 = 0 := even_of_even_mul_odd hc heven_dc
    have hd2 : d = 2 * (d / 2) := by omega
    have hdc2 : d * c = 2 * ((d / 2) * c) := by
      have hm := Int.mul_assoc 2 (d / 2) c
      rw [← hm, ← hd2]
    have h_inner_eq : (d / 2) * c = ((d * c) / (2 * (2 : Int) ^ n)) * (2 : Int) ^ n := by
      have : (d / 2) * c = (2 : Int) ^ n * ((d * c) / (2 * (2 : Int) ^ n)) := by omega
      rw [this, Int.mul_comm]
    have h_inner : ((d / 2) * c) % ((2 : Int) ^ n) = 0 := by
      rw [h_inner_eq]
      exact Int.mul_emod_left _ _
    have hih := ih (d / 2) h_inner
    have hd_q : d / 2 = (2 : Int) ^ n * ((d / 2) / (2 : Int) ^ n) := by
      have hm := Int.emod_add_ediv_mul (d / 2) ((2 : Int) ^ n)
      rw [hih, Int.zero_add, Int.mul_comm] at hm
      exact hm.symm
    have hd_full : d = ((d / 2) / (2 : Int) ^ n) * (2 * (2 : Int) ^ n) := by
      calc d = 2 * (d / 2) := hd2
        _ = 2 * ((2 : Int) ^ n * ((d / 2) / (2 : Int) ^ n)) := by rw [← hd_q]
        _ = (2 * (2 : Int) ^ n) * ((d / 2) / (2 : Int) ^ n) := (Int.mul_assoc _ _ _).symm
        _ = ((d / 2) / (2 : Int) ^ n) * (2 * (2 : Int) ^ n) := Int.mul_comm _ _
    rw [hd_full]
    exact Int.mul_emod_left _ _

/-- For any odd integer multiplier `c`, wrapping multiplication `a * c` is injective on `[−half, half)`
across both `i32` (`2^32`) and `i64` (`2^64`). -/
theorem mul_odd_injective {k : IntKind} {a b c : Int}
    (hc : c % 2 ≠ 0) (ha : InRange k a) (hb : InRange k b)
    (hmul : Int'.mul k a c = Int'.mul k b c) : a = b := by
  unfold Int'.mul at hmul
  have hmod := mod_eq_zero_of_wrap_eq hmul
  have hsub : a * c - b * c = (a - b) * c := (Int.sub_mul a b c).symm
  rw [hsub, modulus_eq_pow_bits] at hmod
  have hdiv := pow_two_mod_zero_of_mul_odd c hc k.bits (a - b) hmod
  rw [← modulus_eq_pow_bits] at hdiv
  unfold InRange at ha hb
  cases k <;> simp only [IntKind.half, IntKind.modulus] at ha hb hdiv ⊢ <;> omega

/-- Negative counterexample (`BIP046-D6`): even multipliers are NOT injective on `i32` or `i64`. -/
theorem even_mul_not_injective (k : IntKind) :
    ∃ a b : Int, InRange k a ∧ InRange k b ∧ a ≠ b ∧ Int'.mul k a 2 = Int'.mul k b 2 := by
  refine ⟨0, -k.half, ?_, ?_, ?_, ?_⟩
  · unfold InRange; have := half_pos k; omega
  · unfold InRange; have := half_pos k; omega
  · have := half_pos k; omega
  · cases k <;> decide

/-! ## 5. `AlgebraicVerifier.Sign` abstract monotonicity lattice (`BIP027`) -/

/-- Abstract partial-derivative sign lattice matching `AlgebraicVerifier.Sign`. -/
inductive Sign where
  | bot
  | const
  | inc
  | dec
  | top
  deriving DecidableEq, Repr

namespace Sign

def negate : Sign → Sign
  | .inc => .dec
  | .dec => .inc
  | s => s

def join : Sign → Sign → Sign
  | .bot, b => b
  | a, .bot => a
  | .const, b => b
  | a, .const => a
  | .inc, .inc => .inc
  | .dec, .dec => .dec
  | _, _ => .top

def add : Sign → Sign → Sign
  | .const, b => b
  | a, .const => a
  | .inc, .inc => .inc
  | .dec, .dec => .dec
  | _, _ => .top

/-- Semantic order property denoted by `Sign` over `Int → Int`. -/
def Denotes (s : Sign) (f : Int → Int) : Prop :=
  match s with
  | .bot => False
  | .const => ∀ x y : Int, f x = f y
  | .inc => ∀ x y : Int, x ≤ y → f x ≤ f y
  | .dec => ∀ x y : Int, x ≤ y → f y ≤ f x
  | .top => True

theorem join_comm (a b : Sign) : join a b = join b a := by
  cases a <;> cases b <;> rfl

theorem join_idem (a : Sign) : join a a = a := by
  cases a <;> rfl

theorem join_sound_left {a b : Sign} {f : Int → Int} (h : Denotes a f) :
    Denotes (join a b) f := by
  cases a <;> cases b <;> simp only [join, Denotes] at h ⊢ <;>
    first
    | exact False.elim h
    | trivial
    | exact h
    | (intro x y _; exact Int.le_of_eq (h x y))
    | (intro x y _; exact Int.le_of_eq (h y x))

theorem join_sound_right {a b : Sign} {f : Int → Int} (h : Denotes b f) :
    Denotes (join a b) f := by
  rw [join_comm]
  exact join_sound_left h

theorem negate_sound {s : Sign} {f : Int → Int} (h : Denotes s f) :
    Denotes s.negate (fun x => -f x) := by
  cases s with
  | bot => exact False.elim h
  | const =>
    intro x y
    exact congrArg Neg.neg (h x y)
  | inc =>
    intro x y hxy
    dsimp only
    have := h x y hxy
    omega
  | dec =>
    intro x y hxy
    dsimp only
    have := h x y hxy
    omega
  | top => trivial

theorem add_sound {s1 s2 : Sign} {f g : Int → Int}
    (hf : Denotes s1 f) (hg : Denotes s2 g) :
    Denotes (add s1 s2) (fun x => f x + g x) := by
  cases s1 <;> cases s2 <;> simp only [add, Denotes] at hf hg ⊢
  case const.const =>
    intro x y; have hfx := hf x y; have hgx := hg x y; omega
  case const.inc =>
    intro x y hxy; have hfx := hf x y; have hgx := hg x y hxy; omega
  case const.dec =>
    intro x y hxy; have hfx := hf x y; have hgx := hg x y hxy; omega
  case inc.const =>
    intro x y hxy; have hfx := hf x y hxy; have hgx := hg x y; omega
  case inc.inc =>
    intro x y hxy; have hfx := hf x y hxy; have hgx := hg x y hxy; omega
  case dec.const =>
    intro x y hxy; have hfx := hf x y hxy; have hgx := hg x y; omega
  case dec.dec =>
    intro x y hxy; have hfx := hf x y hxy; have hgx := hg x y hxy; omega

theorem comp_inc_sound {s : Sign} {f g : Int → Int}
    (hf : Denotes .inc f) (hg : Denotes s g) :
    Denotes s (fun x => f (g x)) := by
  cases s with
  | bot => exact False.elim hg
  | const =>
    intro x y
    exact congrArg f (hg x y)
  | inc =>
    intro x y hxy
    exact hf (g x) (g y) (hg x y hxy)
  | dec =>
    intro x y hxy
    exact hf (g y) (g x) (hg x y hxy)
  | top => trivial

end Sign

/-! ## Imprecise exception reordering (`BIP096-D4`, `BIP096-D7`)

The reference evaluators (`Core`, `Featherweight`) stay deterministic and evaluate left to right. The
optimizer may reorder pure, deterministic, terminating operands that are all demanded, so when
several of them throw, it may raise another one of their exceptions. `ImpreciseEquiv` is the relation
such a rewrite must satisfy. -/

/-- The outcome of a closed pure expression: a value, an exception, or divergence. -/
inductive Outcome (ε α : Type) where
  | val (v : α)
  | throw (e : ε)
  | diverge
  deriving DecidableEq, Repr

/-- Strict sequencing: the first exception or divergence wins. -/
def Outcome.bind {ε α β : Type} : Outcome ε α → (α → Outcome ε β) → Outcome ε β
  | .val v, k => k v
  | .throw e, _ => .throw e
  | .diverge, _ => .diverge

/-- `b` may replace `a`, where `D` holds the exceptions that the demanded parts of `a` raise: values
and divergence are identical, and an exception becomes some exception of `D`, never nothing. -/
def ImpreciseEquiv {ε α : Type} (D : ε → Prop) (a b : Outcome ε α) : Prop :=
  (∀ v, a = .val v ↔ b = .val v) ∧
  (a = .diverge ↔ b = .diverge) ∧
  (∀ x, a = .throw x → ∃ y, b = .throw y ∧ D y)

/-- For outcomes that do not diverge, equal values and an exception of `D` are enough. -/
theorem ImpreciseEquiv.of_terminating {ε α : Type} {D : ε → Prop} {a b : Outcome ε α}
    (ha : a ≠ .diverge) (hb : b ≠ .diverge)
    (hv : ∀ v, a = .val v ↔ b = .val v) (hd : ∀ y, b = .throw y → D y) :
    ImpreciseEquiv D a b := by
  refine ⟨hv, ⟨fun h => absurd h ha, fun h => absurd h hb⟩, ?_⟩
  intro x hx
  cases b with
  | val v => rw [(hv v).mpr rfl] at hx; cases hx
  | throw y => exact ⟨y, rfl, hd y rfl⟩
  | diverge => exact absurd rfl hb

theorem ImpreciseEquiv.trans {ε α : Type} {D E : ε → Prop} {a b c : Outcome ε α}
    (hab : ImpreciseEquiv D a b) (hbc : ImpreciseEquiv E b c) (hED : ∀ y, E y → D y) :
    ImpreciseEquiv D a c := by
  refine ⟨fun v => (hab.1 v).trans (hbc.1 v), hab.2.1.trans hbc.2.1, ?_⟩
  intro x hx
  obtain ⟨y, hy, _⟩ := hab.2.2 x hx
  obtain ⟨z, hz, hzE⟩ := hbc.2.2 y hy
  exact ⟨z, hz, hED z hzE⟩

/-- A pure expression whose operands are all demanded: leaves with a known outcome, combined by total
operators (an operator that can throw is a leaf). -/
inductive Exp (ε α : Type) where
  | leaf (o : Outcome ε α)
  | bin (op : α → α → α) (l r : Exp ε α)

/-- Left-to-right evaluation, as the reference evaluators do it. -/
def Exp.eval {ε α : Type} : Exp ε α → Outcome ε α
  | .leaf o => o
  | .bin op l r => l.eval.bind fun x => r.eval.bind fun y => .val (op x y)

/-- The exceptions the demanded operands of an expression raise. -/
def Exp.demanded {ε α : Type} : Exp ε α → ε → Prop
  | .leaf o, x => o = .throw x
  | .bin _ l r, x => l.demanded x ∨ r.demanded x

/-- Whether every operand terminates (`IrEffect.isReorderable`). -/
def Exp.Reorderable {ε α : Type} : Exp ε α → Prop
  | .leaf o => o ≠ .diverge
  | .bin _ l r => l.Reorderable ∧ r.Reorderable

theorem Exp.eval_demanded {ε α : Type} (e : Exp ε α) {x : ε} (h : e.eval = .throw x) :
    e.demanded x := by
  induction e with
  | leaf o => exact h
  | bin op l r ihl ihr =>
    simp only [Exp.eval] at h
    cases hl : l.eval with
    | val v =>
      cases hr : r.eval with
      | val w => simp [hl, hr, Outcome.bind] at h
      | throw y => simp [hl, hr, Outcome.bind] at h; exact Or.inr (ihr (h ▸ hr))
      | diverge => simp [hl, hr, Outcome.bind] at h
    | throw y => simp [hl, Outcome.bind] at h; exact Or.inl (ihl (h ▸ hl))
    | diverge => simp [hl, Outcome.bind] at h

theorem Exp.Reorderable.eval_ne {ε α : Type} {e : Exp ε α} (h : e.Reorderable) :
    e.eval ≠ .diverge := by
  induction e with
  | leaf o => exact h
  | bin op l r ihl ihr =>
    have hl := ihl h.1
    have hr := ihr h.2
    simp only [Exp.eval]
    cases hle : l.eval <;> cases hre : r.eval <;> simp_all [Outcome.bind]

theorem Exp.eval_bin_val {ε α : Type} {op : α → α → α} {l r : Exp ε α} {v : α} :
    (Exp.bin op l r).eval = .val v ↔
      ∃ x y, l.eval = .val x ∧ r.eval = .val y ∧ op x y = v := by
  simp only [Exp.eval]
  cases l.eval <;> cases r.eval <;> simp [Outcome.bind]

theorem imprecise_refl {ε α : Type} (e : Exp ε α) :
    ImpreciseEquiv e.demanded e.eval e.eval :=
  ⟨fun _ => Iff.rfl, Iff.rfl, fun x hx => ⟨x, hx, e.eval_demanded hx⟩⟩

/-- Commuting two demanded reorderable operands (`AeGraph.canSwapOperands`). -/
theorem imprecise_comm {ε α : Type} (op : α → α → α) (hop : ∀ x y, op x y = op y x)
    (l r : Exp ε α) (hl : l.Reorderable) (hr : r.Reorderable) :
    ImpreciseEquiv (Exp.bin op l r).demanded (Exp.bin op l r).eval (Exp.bin op r l).eval := by
  refine .of_terminating (Exp.Reorderable.eval_ne (e := .bin op l r) ⟨hl, hr⟩)
    (Exp.Reorderable.eval_ne (e := .bin op r l) ⟨hr, hl⟩) ?_ ?_
  · intro v
    simp only [Exp.eval_bin_val]
    exact ⟨fun ⟨x, y, hx, hy, h⟩ => ⟨y, x, hy, hx, by rw [hop, h]⟩,
      fun ⟨y, x, hy, hx, h⟩ => ⟨x, y, hx, hy, by rw [hop, h]⟩⟩
  · intro y hy
    exact ((Exp.bin op r l).eval_demanded hy).symm

/-- Reassociation keeps the operand order, so it is exact: the same exception, with no condition. -/
theorem assoc_exact {ε α : Type} (op : α → α → α) (hop : ∀ x y z, op (op x y) z = op x (op y z))
    (a b c : Exp ε α) :
    (Exp.bin op (.bin op a b) c).eval = (Exp.bin op a (.bin op b c)).eval := by
  simp only [Exp.eval]
  cases a.eval <;> cases b.eval <;> cases c.eval <;> simp [Outcome.bind, hop]

/-- Rewriting both operands of a demanded operator. -/
theorem imprecise_congr {ε α : Type} (op : α → α → α) {l l' r r' : Exp ε α}
    (hl : ImpreciseEquiv l.demanded l.eval l'.eval)
    (hr : ImpreciseEquiv r.demanded r.eval r'.eval) :
    ImpreciseEquiv (Exp.bin op l r).demanded (Exp.bin op l r).eval (Exp.bin op l' r').eval := by
  simp only [Exp.eval]
  cases hle : l.eval with
  | val v =>
    rw [(hl.1 v).mp hle]
    cases hre : r.eval with
    | val w =>
      rw [(hr.1 w).mp hre]
      exact ⟨fun _ => Iff.rfl, Iff.rfl, fun x hx => by simp [Outcome.bind] at hx⟩
    | throw x =>
      obtain ⟨y, hy, hd⟩ := hr.2.2 x hre
      rw [hy]
      exact ⟨by simp [Outcome.bind], by simp [Outcome.bind],
        fun _ _ => ⟨y, by simp [Outcome.bind], Or.inr hd⟩⟩
    | diverge =>
      rw [hr.2.1.mp hre]
      exact ⟨fun _ => Iff.rfl, Iff.rfl, fun x hx => by simp [Outcome.bind] at hx⟩
  | throw x =>
    obtain ⟨y, hy, hd⟩ := hl.2.2 x hle
    rw [hy]
    exact ⟨by simp [Outcome.bind], by simp [Outcome.bind],
      fun _ _ => ⟨y, by simp [Outcome.bind], Or.inl hd⟩⟩
  | diverge =>
    rw [hl.2.1.mp hle]
    exact ⟨fun _ => Iff.rfl, Iff.rfl, fun x hx => by simp [Outcome.bind] at hx⟩

/-- Dropping an exception is never allowed, whatever the declared set: `0 * boom()` is not `0`. -/
theorem drop_not_imprecise {ε α : Type} (D : ε → Prop) (x : ε) (v : α) :
    ¬ ImpreciseEquiv D (.throw x) (.val v) := fun h => by
  obtain ⟨_, hy, _⟩ := h.2.2 x rfl
  cases hy

/-- Nor is inventing one: speculating `boom()` where a value was returned. -/
theorem speculate_not_imprecise {ε α : Type} (D : ε → Prop) (x : ε) (v : α) :
    ¬ ImpreciseEquiv D (.val v) (.throw x) := fun h => by
  cases (h.1 v).mp rfl

/-- Swapping an operand that may not terminate is unsound: `boom() + spin()` throws, but
`spin() + boom()` hangs. Hence `isReorderable` requires `terminates`. -/
theorem diverging_swap_not_imprecise :
    ∃ l r : Exp Unit Int,
      ¬ ImpreciseEquiv (Exp.bin (· + ·) l r).demanded
        (Exp.bin (· + ·) l r).eval (Exp.bin (· + ·) r l).eval := by
  refine ⟨.leaf (.throw ()), .leaf .diverge, fun h => ?_⟩
  have := h.2.1.mpr rfl
  simp [Exp.eval, Outcome.bind] at this

/-! ### Guards that throw

`if c then throw x else e` returns the value of `e`, or throws. The verifier forgets which exception
a guard raises and compares the two sides of a law by value. -/

/-- `if c then (throw x) else e`. -/
def guard {ε α : Type} (c : Outcome ε Bool) (x : ε) (e : Outcome ε α) : Outcome ε α :=
  c.bind fun b => if b then .throw x else e

/-- Short-circuit `or`. -/
def orElse {ε : Type} (a b : Outcome ε Bool) : Outcome ε Bool :=
  a.bind fun v => if v then .val true else b

/-- Short-circuit `and`. -/
def andThen {ε : Type} (a b : Outcome ε Bool) : Outcome ε Bool :=
  a.bind fun v => if v then b else .val false

/-- A guard on `or` is two guards in a row, exactly. -/
theorem guard_or {ε α : Type} (a b : Outcome ε Bool) (x : ε) (e : Outcome ε α) :
    guard (orElse a b) x e = guard a x (guard b x e) := by
  cases a with
  | val v => cases v <;> simp [guard, orElse, Outcome.bind]
  | throw y => rfl
  | diverge => rfl

/-- `if a and b then e else throw` is two such tests in a row, exactly. -/
theorem guard_and {ε α : Type} (a b : Outcome ε Bool) (x : ε) (e : Outcome ε α) :
    ((andThen a b).bind fun v => if v then e else .throw x) =
      a.bind fun v => if v then (b.bind fun w => if w then e else .throw x) else .throw x := by
  cases a with
  | val v => cases v <;> simp [andThen, Outcome.bind]
  | throw y => rfl
  | diverge => rfl

/-- Two guards in a row swap when both conditions terminate: the same value, or some exception of
the two guards or of the body. -/
theorem guard_swap {ε α : Type} (a b : Outcome ε Bool) (x y : ε) (e : Outcome ε α)
    (ha : a ≠ .diverge) (hb : b ≠ .diverge) :
    ImpreciseEquiv
      (fun z => a = .throw z ∨ b = .throw z ∨ z = x ∨ z = y ∨ e = .throw z)
      (guard a x (guard b y e)) (guard b y (guard a x e)) := by
  cases a with
  | diverge => exact absurd rfl ha
  | val v =>
    cases b with
    | diverge => exact absurd rfl hb
    | val w => cases v <;> cases w <;> cases e <;> simp [guard, Outcome.bind, ImpreciseEquiv]
    | throw z => cases v <;> simp [guard, Outcome.bind, ImpreciseEquiv]
  | throw z =>
    cases b with
    | diverge => exact absurd rfl hb
    | val w => cases w <;> simp [guard, Outcome.bind, ImpreciseEquiv]
    | throw z' => simp [guard, Outcome.bind, ImpreciseEquiv]

/-- Swapping the operands of `or` is unsound when the second one may throw: it was skipped. Hence
the verifier swaps them only when both are total. -/
theorem or_swap_not_imprecise :
    ∃ a b : Outcome Unit Bool,
      ¬ ImpreciseEquiv (fun _ => True) (orElse a b) (orElse b a) :=
  ⟨.val true, .throw (), speculate_not_imprecise _ () true⟩

end BabbleFormal.RewriteRules
