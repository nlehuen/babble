/-
  BabbleFormal.Featherweight.Scalar
  Featherweight Babble's scalar operators are Babble Core's (`BIP046-I3`): `BinOp.apply` hands
  two literals to `Core.binOp`. `binOp_sigK` proves that `binOp` agrees with the kinds `sigK`
  gives: on operands of kinds it accepts, it returns a scalar of the kind it predicts, or throws.
  So a well-typed operator never gets stuck, and its result has its type.
-/
import BabbleFormal.Featherweight.Syntax

namespace BabbleFormal.Featherweight

open BabbleFormal.Core in
theorem binOp_sigK {op : BinOp} {x y : Core.Value} {a b k : SK}
    (hx : scalarKind? x = some a) (hy : scalarKind? y = some b) (h : op.sigK a b = some k) :
    (∃ v, binOp op x y = .ok v ∧ scalarKind? v = some k) ∨
      ∃ e, binOp op x y = .error (.exn e) := by
  cases x <;> simp only [scalarKind?, reduceCtorEq, Option.some.injEq] at hx <;> subst hx <;>
  cases y <;> simp only [scalarKind?, reduceCtorEq, Option.some.injEq] at hy <;> subst hy <;>
  cases op <;> simp [BinOp.sigK, SK.rank?, SK.ofRank] at h <;> subst h <;>
  simp [binOp, arith, numOperands, integral, Core.compare, Value.num?, Num.ofInt, IntKind.join,
    scalarKind?, bind, Except.bind, pure, Except.pure] <;>
  split <;> simp [throw, throwThe, MonadExceptOf.throw, divByZero]

theorem Expr.scalar?_value {e : Expr} {x : Core.Value} (h : e.scalar? = some x) : Value e := by
  cases e <;> simp [Expr.scalar?] at h
  case int => exact .int
  case bool => exact .bool
  case lit => exact .lit

theorem Expr.ofScalar?_closed {v : Core.Value} {r : Expr} (h : Expr.ofScalar? v = some r) :
    r.locs = [] ∧ r.freezes = [] := by
  cases v <;> simp [Expr.ofScalar?] at h <;> subst h <;> simp [Expr.locs, Expr.freezes]

theorem nullEq?_some {a b : Expr} {r : Bool} (h : nullEq? a b = some r) :
    Value a ∧ Value b ∧ (a.isNull = true ∨ b.isNull = true) := by
  unfold nullEq? at h
  split at h
  · rename_i hc
    simp only [Bool.and_eq_true, Bool.or_eq_true, Expr.isValue_iff] at hc
    exact ⟨hc.1.1, hc.1.2, hc.2⟩
  · cases h

/-- An operator applies to two scalars, or compares two values, one of them `null`. -/
theorem BinOp.apply_cases {op : BinOp} {a b r : Expr} (h : op.apply a b = some r) :
    (∃ x y, a.scalar? = some x ∧ b.scalar? = some y ∧
      ((∃ v, Expr.ofScalar? v = some r) ∨ r = .throw (.exn 0))) ∨
    ((∃ c, nullEq? a b = some c) ∧ ∃ c, r = .bool c) := by
  unfold BinOp.apply at h
  split at h
  · rename_i hx hy
    refine .inl ⟨_, _, hx, hy, ?_⟩
    split at h
    · exact .inl ⟨_, h⟩
    · cases h; exact .inr rfl
    · cases h
  · right
    split at h
    · obtain ⟨c, hc, rfl⟩ := Option.map_eq_some_iff.mp h; exact ⟨⟨c, hc⟩, _, rfl⟩
    · obtain ⟨c, hc, rfl⟩ := Option.map_eq_some_iff.mp h; exact ⟨⟨c, hc⟩, _, rfl⟩
    · cases h

theorem BinOp.apply_values {op : BinOp} {a b r : Expr} (h : op.apply a b = some r) :
    Value a ∧ Value b := by
  rcases BinOp.apply_cases h with ⟨_, _, hx, hy, _⟩ | ⟨⟨_, hc⟩, _⟩
  · exact ⟨Expr.scalar?_value hx, Expr.scalar?_value hy⟩
  · exact ⟨(nullEq?_some hc).1, (nullEq?_some hc).2.1⟩

theorem BinOp.apply_scalars {op : BinOp} {a b r : Expr} (h : op.apply a b = some r)
    (ha : a.isNull = false) (hb : b.isNull = false) :
    ∃ x y, a.scalar? = some x ∧ b.scalar? = some y := by
  rcases BinOp.apply_cases h with ⟨_, _, hx, hy, _⟩ | ⟨⟨_, hc⟩, _⟩
  · exact ⟨_, _, hx, hy⟩
  · rcases (nullEq?_some hc).2.2 with h | h
    · rw [ha] at h; cases h
    · rw [hb] at h; cases h

theorem BinOp.sig_some {op : BinOp} {a b t : Ty} (h : op.sig a b = some t) :
    ∃ ka kb k, a.sk? = some ka ∧ b.sk? = some kb ∧ op.sigK ka kb = some k ∧ t = k.ty := by
  unfold BinOp.sig at h
  split at h
  · rename_i ha hb
    simp only [Option.map_eq_some_iff] at h
    obtain ⟨k, hk, rfl⟩ := h
    exact ⟨_, _, _, ha, hb, hk, rfl⟩
  · cases h

theorem BinOp.apply_closed {op : BinOp} {a b r : Expr} (h : op.apply a b = some r) :
    r.locs = [] ∧ r.freezes = [] := by
  rcases BinOp.apply_cases h with ⟨_, _, _, _, ⟨_, hv⟩ | rfl⟩ | ⟨_, _, rfl⟩
  · exact Expr.ofScalar?_closed hv
  · simp [Expr.locs, Expr.freezes]
  · simp [Expr.locs, Expr.freezes]

theorem BinOp.apply_locs {op : BinOp} {a b r : Expr} (h : op.apply a b = some r) : r.locs = [] :=
  (BinOp.apply_closed h).1

theorem BinOp.apply_freezes {op : BinOp} {a b r : Expr} (h : op.apply a b = some r) :
    r.freezes = [] :=
  (BinOp.apply_closed h).2

/-- On operands of kinds `sigK` accepts, `apply` returns a literal of the kind it predicts, or
throws. -/
theorem BinOp.apply_spec {op : BinOp} {a b : Expr} {x y : Core.Value} {ka kb k : SK}
    (ha : a.scalar? = some x) (hb : b.scalar? = some y) (hx : scalarKind? x = some ka)
    (hy : scalarKind? y = some kb) (h : op.sigK ka kb = some k) :
    ∃ r, op.apply a b = some r ∧
      (r = .throw (.exn 0) ∨ ∃ v, scalarKind? v = some k ∧ Expr.ofScalar? v = some r) := by
  unfold BinOp.apply
  simp only [ha, hb]
  rcases binOp_sigK hx hy h with ⟨v, hv, hk⟩ | ⟨e, he⟩
  · rw [hv]
    cases v <;> simp [scalarKind?] at hk <;> subst hk <;> simp only [Expr.ofScalar?] <;>
      rename_i w <;>
      first
        | exact ⟨_, rfl, .inr ⟨.int w, rfl, rfl⟩⟩ | exact ⟨_, rfl, .inr ⟨.bool w, rfl, rfl⟩⟩
        | exact ⟨_, rfl, .inr ⟨.long w, rfl, rfl⟩⟩ | exact ⟨_, rfl, .inr ⟨.double w, rfl, rfl⟩⟩
        | exact ⟨_, rfl, .inr ⟨.str w, rfl, rfl⟩⟩
  · rw [he]; simp

end BabbleFormal.Featherweight
