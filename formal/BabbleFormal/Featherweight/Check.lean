/-
  BabbleFormal.Featherweight.Check
  A type checker for Featherweight Babble (`BIP046-P3`), proven sound: `tc CT Γ e exp` infers
  the type of `e` (`exp = none`) or checks it against `exp`, and `tc_sound` proves that what it
  returns is a typing of `HasType`, outside any `freeze` region and under any store typing. It
  checks source terms: locations and `freeze` are not checked. A term it accepts is therefore
  covered by type safety and the capability theorems, which is how the translated `.batest.md`
  cases get them.
-/
import BabbleFormal.Featherweight.Typing

namespace BabbleFormal.Featherweight

/-- Accept `t` if it is the expected type, or if no type is expected. -/
def guardTy (exp : Option Ty) (t : Ty) : Option Ty :=
  match exp with
  | none => some t
  | some u => if t = u then some t else none

theorem guardTy_some {exp : Option Ty} {t t' : Ty} (h : guardTy exp t = some t') :
    t' = t ∧ ∀ u, exp = some u → t = u := by
  cases exp with
  | none => simp [guardTy] at h; exact ⟨h.symm, by simp⟩
  | some u =>
    simp only [guardTy] at h
    split at h
    · cases h; rename_i htu; exact ⟨rfl, fun u' hu => by cases hu; exact htu⟩
    · cases h

/-- `Cap.Admits` outside any region, decidably. -/
def Cap.admitsB : Cap → List Field → Bool
  | .constShared, fs => fs.all (·.ty.frozen.isImm)
  | .mutShared, fs => fs.all (!·.ty.isMu)
  | _, _ => false

theorem Cap.admitsB_sound {q : Cap} {fs : List Field} (h : q.admitsB fs = true) :
    q.Admits none fs := by
  cases q with
  | constShared =>
    simp only [Cap.admitsB, List.all_eq_true] at h
    exact fun f hf => Ty.Imm.of_isImm (h f hf)
  | mutShared =>
    simp only [Cap.admitsB, List.all_eq_true, Bool.not_eq_eq_eq_not, Bool.not_true] at h
    exact fun f hf => h f hf
  | _ => simp [Cap.admitsB] at h

/-- The transfers of `Ty.Le`, decidably. -/
def Ty.leb : Ty → Ty → Bool
  | .cls q c, .cls q' c' =>
    c == c' && (q == q' || q' == .constBorrowed || (q == .mutUnique && q' == .constShared))
  | .fn q a r, .fn q' a' r' => a == a' && r == r' && (q == q' || q' == .constBorrowed)
  | .ref t, .rref u => t.leb u
  | .rref t, .rref u => t.leb u
  | t, u => t == u

theorem Ty.leb_sound : ∀ {t u : Ty}, t.leb u = true → t.Le u
  | .cls q c, .cls q' c', h => by
    simp only [Ty.leb, Bool.and_eq_true, beq_iff_eq, Bool.or_eq_true] at h
    obtain ⟨rfl, (rfl | rfl) | ⟨rfl, rfl⟩⟩ := h
    · exact .refl
    · exact .borrow
    · exact .share
  | .fn q a r, .fn q' a' r', h => by
    simp only [Ty.leb, Bool.and_eq_true, beq_iff_eq, Bool.or_eq_true] at h
    obtain ⟨⟨rfl, rfl⟩, rfl | rfl⟩ := h
    · exact .refl
    · exact .fn
  | .ref t, .rref u, h => .cell (Ty.leb_sound (t := t) (u := u) (by simpa [Ty.leb] using h))
  | .rref t, .rref u, h => .rcell (Ty.leb_sound (t := t) (u := u) (by simpa [Ty.leb] using h))
  | .int, u, h => by simp [Ty.leb] at h; subst h; exact .refl
  | .bool, u, h => by simp [Ty.leb] at h; subst h; exact .refl
  | .prim _, u, h => by simp [Ty.leb] at h; subst h; exact .refl
  | .exn, u, h => by simp [Ty.leb] at h; subst h; exact .refl
  | .cls _ _, .int, h | .cls _ _, .bool, h | .cls _ _, .prim _, h | .cls _ _, .exn, h
  | .cls _ _, .fn .., h | .cls _ _, .ref _, h | .cls _ _, .rref _, h => by simp [Ty.leb] at h
  | .fn .., .int, h | .fn .., .bool, h | .fn .., .prim _, h | .fn .., .exn, h
  | .fn .., .cls .., h | .fn .., .ref _, h | .fn .., .rref _, h => by simp [Ty.leb] at h
  | .ref _, .int, h | .ref _, .bool, h | .ref _, .prim _, h | .ref _, .exn, h
  | .ref _, .cls .., h | .ref _, .fn .., h => by simp [Ty.leb] at h
  | .ref t, .ref u, h => by simp [Ty.leb] at h; subst h; exact .refl
  | .rref _, .int, h | .rref _, .bool, h | .rref _, .prim _, h | .rref _, .exn, h
  | .rref _, .cls .., h | .rref _, .fn .., h | .rref _, .ref _, h => by simp [Ty.leb] at h

/-- The read-only view of a function: `const borrowed`, the capability every closure can be
viewed at. -/
def Ty.viewFn : Ty → Ty
  | .fn _ a r => .fn .constBorrowed a r
  | t => t

theorem Ty.le_viewFn (t : Ty) : t.Le t.viewFn := by
  cases t with
  | fn q a r => exact .fn
  | _ => exact .refl

mutual

/-- Infer the type of `e` under `Γ` (`exp = none`), or check it against `exp`. A function literal
is `const shared` when it captures deeply immutable values only, unless `mut shared` is
expected. `view e` infers the `const borrowed` view of a function, so that closures of either
capability share one type. -/
def tc (CT : ClassTable) : Ctx → Expr → Option Ty → Option Ty
  | Γ, .var x, exp => (Γ x).bind (guardTy exp)
  | _, .int _, exp => guardTy exp .int
  | _, .bool _, exp => guardTy exp .bool
  | _, .exn _, exp => guardTy exp .exn
  | _, .lit (.long _), exp => guardTy exp (.prim .long)
  | _, .lit (.double _), exp => guardTy exp (.prim .double)
  | _, .lit (.str _), exp => guardTy exp (.prim .string)
  | _, .loc _, _ => none
  | Γ, .bin op a b, exp =>
    match tc CT Γ a none, tc CT Γ b none with
    | some ta, some tb => (op.sig ta tb).bind (guardTy exp)
    | _, _ => none
  | Γ, .ite c t e, exp =>
    match tc CT Γ c (some .bool) with
    | none => none
    | some _ =>
      match exp with
      | some u =>
        match tc CT Γ t (some u), tc CT Γ e (some u) with
        | some _, some _ => some u
        | _, _ => none
      | none =>
        match tc CT Γ t none with
        | some r => tc CT Γ e (some r)
        | none =>
          match tc CT Γ e none with
          | some r => tc CT Γ t (some r)
          | none => none
  | Γ, .lam x a b, exp =>
    if a.isMu || !b.freezes.isEmpty then none else
    match exp with
    | none =>
      if b.locs.isEmpty then
        match tc CT (Γ.imm.ext x a) b none with
        | some r => some (.fn .constShared a r)
        | none => (tc CT (Γ.noMu.ext x a) b none).map (.fn .mutShared a ·)
      else (tc CT (Γ.noMu.ext x a) b none).map (.fn .mutShared a ·)
    | some (.fn q a' r) =>
      if a' = a then
        match q with
        | .constShared =>
          if b.locs.isEmpty then (tc CT (Γ.imm.ext x a) b (some r)).map (.fn .constShared a ·)
          else none
        | .mutShared => (tc CT (Γ.noMu.ext x a) b (some r)).map (.fn .mutShared a ·)
        | .constBorrowed => (tc CT (Γ.noMu.ext x a) b (some r)).map (.fn .constBorrowed a ·)
        | .mutUnique => none
      else none
    | some _ => none
  | Γ, .app f e, exp =>
    match tc CT Γ f none with
    | some (.fn _ a r) =>
      match tc CT Γ e (some a) with
      | some _ => guardTy exp r
      | none => none
    | _ => none
  | Γ, .letE x v b, exp =>
    match tc CT Γ v none with
    | some a => tc CT (Γ.ext x a) b exp
    | none => none
  | Γ, .ref e, exp =>
    match exp with
    | none =>
      match tc CT Γ e none with
      | some t => if t.isMu then none else some (.ref t)
      | none => none
    | some (.ref t) =>
      if t.isMu then none else (tc CT Γ e (some t)).map fun _ => .ref t
    | some _ => none
  | Γ, .deref e, exp =>
    match tc CT Γ e none with
    | some (.ref t) => guardTy exp t
    | some (.rref t) => guardTy exp t
    | _ => none
  | Γ, .assign r v, exp =>
    match tc CT Γ r none with
    | some (.ref t) =>
      match tc CT Γ v (some t) with
      | some _ => guardTy exp t
      | none => none
    | _ => none
  | Γ, .new q c args, exp =>
    match CT c with
    | some fs =>
      if q.admitsB fs && tcs CT Γ args (fs.map (q.adapt ·.ty)) then guardTy exp (.cls q c)
      else none
    | none => none
  | Γ, .get e i, exp =>
    match tc CT Γ e none with
    | some (.cls q c) =>
      match CT c with
      | some fs =>
        match fs[i]? with
        | some f => guardTy exp (q.adapt f.ty)
        | none => none
      | none => none
    | _ => none
  | Γ, .set e i v, exp =>
    match tc CT Γ e none with
    | some (.cls q c) =>
      if q = .mutShared then
        match CT c with
        | some fs =>
          match fs[i]? with
          | some f =>
            if f.mutable then
              match tc CT Γ v (some (q.adapt f.ty)) with
              | some _ => guardTy exp (q.adapt f.ty)
              | none => none
            else none
          | none => none
        | none => none
      else none
    | _ => none
  | Γ, .throw e, exp =>
    match exp with
    | some t => (tc CT Γ e (some .exn)).map fun _ => t
    | none => none
  | Γ, .tryE b x h, exp =>
    match tc CT Γ b exp with
    | some t => tc CT (Γ.ext x .exn) h (some t)
    | none =>
      match exp with
      | none =>
        match tc CT (Γ.ext x .exn) h none with
        | some t => tc CT Γ b (some t)
        | none => none
      | some _ => none
  | Γ, .view e, exp =>
    match tc CT Γ e none with
    | some t =>
      match exp with
      | none => some t.viewFn
      | some u => if t.leb u then some u else none
    | none => none
  | _, .freeze _, _ => none
  | _, .freezing _ _, _ => none
  | _, .freezeObj _, _ => none

/-- Check arguments against their types. -/
def tcs (CT : ClassTable) : Ctx → Exprs → List Ty → Bool
  | _, .nil, [] => true
  | Γ, .cons e es, t :: ts => (tc CT Γ e (some t)).isSome && tcs CT Γ es ts
  | _, _, _ => false

end

/-- What `tc` returns under an expected type is that type. -/
abbrev TcOk (CT : ClassTable) (S : StoreTy) (Γ : Ctx) (e : Expr) (exp : Option Ty) (t : Ty) :
    Prop :=
  HasType CT none S Γ e t ∧ ∀ u, exp = some u → t = u

theorem TcOk.check {CT S Γ e u t} (h : TcOk CT S Γ e (some u) t) : HasType CT none S Γ e u :=
  h.2 u rfl ▸ h.1

theorem TcOk.guard {CT S Γ e exp t t'} (ht : HasType CT none S Γ e t)
    (h : guardTy exp t = some t') : TcOk CT S Γ e exp t' := by
  obtain ⟨rfl, hu⟩ := guardTy_some h
  exact ⟨ht, hu⟩

mutual

/-- **Soundness** of the checker: what it infers or checks is a typing, under any store typing. -/
theorem tc_sound {CT : ClassTable} {S : StoreTy} : ∀ (e : Expr) {Γ : Ctx} {exp : Option Ty}
    {t : Ty}, tc CT Γ e exp = some t → TcOk CT S Γ e exp t
  | .var x, Γ, exp, t, h => by
    simp only [tc] at h
    cases hx : Γ x with
    | none => rw [hx] at h; cases h
    | some t0 => rw [hx] at h; exact TcOk.guard (.var hx) h
  | .int _, _, _, _, h => TcOk.guard .int (by simpa only [tc] using h)
  | .bool _, _, _, _, h => TcOk.guard .bool (by simpa only [tc] using h)
  | .exn _, _, _, _, h => TcOk.guard .exn (by simpa only [tc] using h)
  | .lit (.long _), _, _, _, h => TcOk.guard .long (by simpa only [tc] using h)
  | .lit (.double _), _, _, _, h => TcOk.guard .double (by simpa only [tc] using h)
  | .lit (.str _), _, _, _, h => TcOk.guard .str (by simpa only [tc] using h)
  | .loc _, _, _, _, h => by simp [tc] at h
  | .bin op a b, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · rename_i ta tb ha hb
      cases hs : op.sig ta tb with
      | none => rw [hs] at h; cases h
      | some t0 =>
        rw [hs] at h
        exact TcOk.guard (.bin (tc_sound a ha).1 (tc_sound b hb).1 hs) (by simpa using h)
    · cases h
  | .ite c t e, Γ, exp, r, h => by
    simp only [tc] at h
    split at h
    · cases h
    · rename_i hc
      have hc := (tc_sound (S := S) c hc).check
      split at h
      · split at h
        · rename_i ht he; cases h
          exact ⟨.ite hc (tc_sound t ht).check (tc_sound e he).check, fun _ h => by cases h; rfl⟩
        · cases h
      · split at h
        · rename_i ht; have he := tc_sound (S := S) e h; obtain rfl := he.2 _ rfl
          exact ⟨.ite hc (tc_sound t ht).1 he.1, by simp⟩
        · split at h
          · rename_i he; have ht := tc_sound (S := S) t h; obtain rfl := ht.2 _ rfl
            exact ⟨.ite hc ht.1 (tc_sound e he).1, by simp⟩
          · cases h
  | .lam x a b, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · cases h
    · rename_i hcond
      simp only [Bool.or_eq_true, Bool.not_eq_true', not_or, Bool.not_eq_true,
        List.isEmpty_eq_false_iff, ne_eq, Decidable.not_not] at hcond
      obtain ⟨hmu, hfz⟩ := hcond
      have hfz : b.freezes = [] := by simpa using hfz
      split at h
      · split at h
        · rename_i hl
          have hl : ∀ l ∈ b.locs, Frozen S l := by simp [List.isEmpty_iff.mp hl]
          split at h
          · rename_i r hb; cases h
            exact ⟨.lamConst hmu hfz hl (tc_sound b hb).1, by simp⟩
          · simp only [Option.map_eq_some_iff] at h
            obtain ⟨r, hb, rfl⟩ := h
            exact ⟨.lamMut (.inl rfl) hmu hfz (tc_sound b hb).1, by simp⟩
        · simp only [Option.map_eq_some_iff] at h
          obtain ⟨r, hb, rfl⟩ := h
          exact ⟨.lamMut (.inl rfl) hmu hfz (tc_sound b hb).1, by simp⟩
      · split at h
        · rename_i q a' r ha'
          subst ha'
          split at h
          · split at h
            · rename_i hl
              have hl : ∀ l ∈ b.locs, Frozen S l := by simp [List.isEmpty_iff.mp hl]
              simp only [Option.map_eq_some_iff] at h
              obtain ⟨r', hb, rfl⟩ := h
              have hb := tc_sound (S := S) b hb
              obtain rfl := hb.2 _ rfl
              exact ⟨.lamConst hmu hfz hl hb.1, fun _ h => by cases h; rfl⟩
            · cases h
          · simp only [Option.map_eq_some_iff] at h
            obtain ⟨r', hb, rfl⟩ := h
            have hb := tc_sound (S := S) b hb
            obtain rfl := hb.2 _ rfl
            exact ⟨.lamMut (.inl rfl) hmu hfz hb.1, fun _ h => by cases h; rfl⟩
          · simp only [Option.map_eq_some_iff] at h
            obtain ⟨r', hb, rfl⟩ := h
            have hb := tc_sound (S := S) b hb
            obtain rfl := hb.2 _ rfl
            exact ⟨.lamMut (.inr rfl) hmu hfz hb.1, fun _ h => by cases h; rfl⟩
          · cases h
        · cases h
      · cases h
  | .app f e, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · rename_i q a r hf
      split at h
      · rename_i he
        exact TcOk.guard (.app (tc_sound f hf).1 (tc_sound e he).check) h
      · cases h
    · cases h
  | .letE x v b, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · rename_i a hv
      have hb := tc_sound (S := S) b h
      exact ⟨.letE (tc_sound v hv).1 hb.1, hb.2⟩
    · cases h
  | .ref e, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · split at h
      · rename_i t0 he
        split at h
        · cases h
        · rename_i hmu; cases h
          exact ⟨.ref (by simpa using hmu) (tc_sound e he).1, by simp⟩
      · cases h
    · rename_i t0
      split at h
      · cases h
      · rename_i hmu
        simp only [Option.map_eq_some_iff] at h
        obtain ⟨_, he, rfl⟩ := h
        exact ⟨.ref (by simpa using hmu) (tc_sound e he).check, fun _ h => by cases h; rfl⟩
    · cases h
  | .deref e, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · rename_i t0 he; exact TcOk.guard (.deref (tc_sound e he).1) h
    · rename_i t0 he; exact TcOk.guard (.rderef (tc_sound e he).1) h
    · cases h
  | .assign r v, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · rename_i t0 hr
      split at h
      · rename_i hv; exact TcOk.guard (.assign (tc_sound r hr).1 (tc_sound v hv).check) h
      · cases h
    · cases h
  | .new q c args, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · rename_i fs hc
      split at h
      · rename_i hok
        simp only [Bool.and_eq_true] at hok
        exact TcOk.guard (.new hc (Cap.admitsB_sound hok.1) (tcs_sound args hok.2)) h
      · cases h
    · cases h
  | .get e i, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · rename_i q c he
      split at h
      · rename_i fs hc
        split at h
        · rename_i f hf; exact TcOk.guard (.get (tc_sound e he).1 hc hf) h
        · cases h
      · cases h
    · cases h
  | .set e i v, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · rename_i q c he
      split at h
      · rename_i hq
        split at h
        · rename_i fs hc
          split at h
          · rename_i f hf
            split at h
            · rename_i hm
              split at h
              · rename_i hv
                exact TcOk.guard
                  (.set (tc_sound e he).1 (.inl hq) hc hf hm (tc_sound v hv).check) h
              · cases h
            · cases h
          · cases h
        · cases h
      · cases h
    · cases h
  | .throw e, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · simp only [Option.map_eq_some_iff] at h
      obtain ⟨_, he, rfl⟩ := h
      exact ⟨.throw (tc_sound e he).check, fun _ h => by cases h; rfl⟩
    · cases h
  | .tryE b x hd, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · rename_i t0 hb
      have hb := tc_sound (S := S) b hb
      have hh := tc_sound (S := S) hd h
      obtain rfl := hh.2 _ rfl
      exact ⟨.tryE hb.1 hh.1, hb.2⟩
    · split at h
      · split at h
        · rename_i t0 hh
          have hb := tc_sound (S := S) b h
          obtain rfl := hb.2 _ rfl
          exact ⟨.tryE hb.1 (tc_sound hd hh).1, by simp⟩
        · cases h
      · cases h
  | .view e, Γ, exp, t, h => by
    simp only [tc] at h
    split at h
    · rename_i t0 he
      split at h
      · cases h; exact ⟨.view (tc_sound e he).1 (Ty.le_viewFn _), by simp⟩
      · split at h
        · rename_i u hle; cases h
          exact ⟨.view (tc_sound e he).1 (Ty.leb_sound hle), fun _ h => by cases h; rfl⟩
        · cases h
    · cases h
  | .freeze _, _, _, _, h => by simp [tc] at h
  | .freezing _ _, _, _, _, h => by simp [tc] at h
  | .freezeObj _, _, _, _, h => by simp [tc] at h

theorem tcs_sound {CT : ClassTable} {S : StoreTy} : ∀ (es : Exprs) {Γ : Ctx} {ts : List Ty},
    tcs CT Γ es ts = true → HasTypes CT none S Γ es ts
  | .nil, _, [], _ => .nil
  | .nil, _, _ :: _, h => by simp [tcs] at h
  | .cons _ _, _, [], h => by simp [tcs] at h
  | .cons e es, _, _ :: _, h => by
    simp only [tcs, Bool.and_eq_true, Option.isSome_iff_exists] at h
    obtain ⟨⟨_, he⟩, hes⟩ := h
    exact .cons (tc_sound e he).check (tcs_sound es hes)

end

/-- A closed term the checker accepts never gets stuck: it is covered by type safety. -/
theorem tc_closed {CT : ClassTable} {e : Expr} {t : Ty} (h : tc CT Ctx.empty e none = some t) :
    HasType CT none [] Ctx.empty e t :=
  (tc_sound e h).1

end BabbleFormal.Featherweight
