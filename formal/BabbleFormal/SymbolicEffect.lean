/-
  BabbleFormal.SymbolicEffect
  The effects of a higher-order function (`BIP046-I1`, `BIP027-I4`, `BIP098-D3`): a model of
  `SymbolicEffectSummary` and its `instantiate`, and the proof that instantiating a summary with the
  effects of the callbacks a call passes covers every effect the call can have.

  Java stores guarantees (`HERMETIC`, `NOTHROW`, `borrow`) and intersects them. The model stores
  what may go wrong, so the intersection of guarantees becomes a union of possible effects. A slot is
  a parameter of the function, or `this`.
-/
namespace BabbleFormal

abbrev Slot := Nat

/-- What running some code may do. -/
structure Eff where
  /-- not `@HERMETIC`: input, output, or external state read and written -/
  io : Bool
  /-- not `@DETERMINISTIC` -/
  volatile : Bool
  throws : Bool
  /-- not `@TERMINATING` -/
  diverges : Bool
  /-- not `@THREADSAFE` -/
  racy : Bool
  /-- the slots it may mutate, keep (not `borrow`) and read -/
  mutates : Slot → Bool
  keeps : Slot → Bool
  reads : Slot → Bool

namespace Eff

def none : Eff :=
  ⟨false, false, false, false, false, fun _ => false, fun _ => false, fun _ => false⟩

/-- Everything `a` may do, `b` may do. -/
structure Le (a b : Eff) : Prop where
  io : a.io = true → b.io = true
  volatile : a.volatile = true → b.volatile = true
  throws : a.throws = true → b.throws = true
  diverges : a.diverges = true → b.diverges = true
  racy : a.racy = true → b.racy = true
  mutates : ∀ s, a.mutates s = true → b.mutates s = true
  keeps : ∀ s, a.keeps s = true → b.keeps s = true
  reads : ∀ s, a.reads s = true → b.reads s = true

/-- Sequencing, and branching: the effects of either part. -/
def join (a b : Eff) : Eff :=
  ⟨a.io || b.io, a.volatile || b.volatile, a.throws || b.throws, a.diverges || b.diverges,
    a.racy || b.racy, fun s => a.mutates s || b.mutates s, fun s => a.keeps s || b.keeps s,
    fun s => a.reads s || b.reads s⟩

theorem Le.refl (a : Eff) : a.Le a := ⟨id, id, id, id, id, fun _ => id, fun _ => id, fun _ => id⟩

theorem Le.trans {a b c : Eff} (h : a.Le b) (k : b.Le c) : a.Le c :=
  ⟨k.1 ∘ h.1, k.2 ∘ h.2, k.3 ∘ h.3, k.4 ∘ h.4, k.5 ∘ h.5, fun s => k.6 s ∘ h.6 s,
    fun s => k.7 s ∘ h.7 s, fun s => k.8 s ∘ h.8 s⟩

theorem none_le (a : Eff) : none.Le a := by constructor <;> simp [none]

theorem le_join_left (a b : Eff) : a.Le (a.join b) := by constructor <;> simp +contextual [join]
theorem le_join_right (a b : Eff) : b.Le (a.join b) := by constructor <;> simp +contextual [join]

theorem join_le {a b c : Eff} (h : a.Le c) (k : b.Le c) : (a.join b).Le c := by
  constructor
  · simpa [join] using fun h' => Or.elim h' (h.1) (k.1)
  · simpa [join] using fun h' => Or.elim h' (h.2) (k.2)
  · simpa [join] using fun h' => Or.elim h' (h.3) (k.3)
  · simpa [join] using fun h' => Or.elim h' (h.4) (k.4)
  · simpa [join] using fun h' => Or.elim h' (h.5) (k.5)
  · intro s; simpa [join] using fun h' => Or.elim h' (h.6 s) (k.6 s)
  · intro s; simpa [join] using fun h' => Or.elim h' (h.7 s) (k.7 s)
  · intro s; simpa [join] using fun h' => Or.elim h' (h.8 s) (k.8 s)

/-- `@PURE`: no I/O and no mutated slot (`BIP053`). -/
def Pure (a : Eff) : Prop := a.io = false ∧ ∀ s, a.mutates s = false

theorem Le.pure {a b : Eff} (h : a.Le b) (hb : b.Pure) : a.Pure := by
  refine ⟨?_, fun s => ?_⟩
  · cases ha : a.io with
    | false => rfl
    | true => exact absurd (h.io ha) (by simp [hb.1])
  · cases ha : a.mutates s with
    | false => rfl
    | true => exact absurd (h.mutates s ha) (by simp [hb.2 s])

end Eff

/-- The declared or inferred effects of a callback: `mutates m` and the others speak of its own
parameter `m`. -/
abbrev Callback := Eff

/-- `SymbolicEffectSummary`: the effects of the body apart from its callbacks, the callbacks it
calls, and which slots, and whether external objects, flow into argument `m` of callback `i`. -/
structure Symbolic where
  residual : Eff
  called : List Nat
  arity : Nat → Nat
  flow : Nat → Nat → Slot → Bool
  extFlow : Nat → Nat → Bool

namespace Symbolic

/-- Whether callback `i` does `f` to one of its arguments that `into` reaches. -/
def through (S : Symbolic) (i : Nat) (f : Slot → Bool) (into : Nat → Bool) : Bool :=
  (List.range (S.arity i)).any fun m => into m && f m

theorem through_intro {S : Symbolic} {i m : Nat} {f : Slot → Bool} {into : Nat → Bool}
    (hm : m < S.arity i) (h₁ : into m = true) (h₂ : f m = true) : S.through i f into = true :=
  List.any_eq_true.2 ⟨m, List.mem_range.2 hm, by simp [h₁, h₂]⟩

/-- The loop body of `instantiate`: what a call of callback `i` may do, seen from the function. A
mutation of an external object is I/O, and a read of one is not deterministic. -/
def callEff (S : Symbolic) (i : Nat) (cb : Callback) : Eff where
  io := cb.io || S.through i cb.mutates (S.extFlow i)
  volatile := cb.volatile || S.through i cb.mutates (S.extFlow i) ||
    S.through i cb.reads (S.extFlow i)
  throws := cb.throws
  diverges := cb.diverges
  racy := cb.racy || S.through i cb.mutates (S.extFlow i)
  mutates s := S.through i cb.mutates fun m => S.flow i m s
  keeps s := S.through i cb.keeps fun m => S.flow i m s
  reads s := S.through i cb.reads fun m => S.flow i m s

/-- `SymbolicEffectSummary.instantiate`. -/
def instantiate (S : Symbolic) (cbs : Nat → Callback) : Eff :=
  S.called.foldl (fun e i => e.join (S.callEff i (cbs i))) S.residual

theorem foldl_le {S : Symbolic} {cbs : Nat → Callback} : ∀ (is : List Nat) (e : Eff),
    e.Le (is.foldl (fun e i => e.join (S.callEff i (cbs i))) e) ∧
      ∀ i ∈ is, (S.callEff i (cbs i)).Le (is.foldl (fun e i => e.join (S.callEff i (cbs i))) e)
  | [], e => ⟨.refl e, by simp⟩
  | j :: is, e => by
    obtain ⟨h₁, h₂⟩ := foldl_le (S := S) (cbs := cbs) is (e.join (S.callEff j (cbs j)))
    refine ⟨(Eff.le_join_left _ _).trans h₁, fun i hi => ?_⟩
    rcases List.mem_cons.1 hi with rfl | hi
    · exact (Eff.le_join_right _ _).trans h₁
    · exact h₂ i hi

theorem foldl_least {S : Symbolic} {cbs : Nat → Callback} {u : Eff} : ∀ (is : List Nat) (e : Eff),
    e.Le u → (∀ i ∈ is, (S.callEff i (cbs i)).Le u) →
      (is.foldl (fun e i => e.join (S.callEff i (cbs i))) e).Le u
  | [], _, h, _ => h
  | j :: is, _, h, hi => foldl_least is _ (Eff.join_le h (hi j List.mem_cons_self))
      fun i h => hi i (List.mem_cons_of_mem _ h)

/-- The instantiation is the least effect that covers the body and its callbacks, so neither the
order of the callbacks nor calling one twice matters. -/
theorem instantiate_le_iff {S : Symbolic} {cbs : Nat → Callback} {u : Eff} :
    (S.instantiate cbs).Le u ↔ S.residual.Le u ∧ ∀ i ∈ S.called, (S.callEff i (cbs i)).Le u := by
  have ⟨h₁, h₂⟩ := foldl_le (S := S) (cbs := cbs) S.called S.residual
  exact ⟨fun h => ⟨h₁.trans h, fun i hi => (h₂ i hi).trans h⟩, fun ⟨h, hi⟩ => foldl_least _ _ h hi⟩

theorem through_mono {S : Symbolic} {i : Nat} {f g : Slot → Bool} {into : Nat → Bool}
    (h : ∀ m, f m = true → g m = true) (ht : S.through i f into = true) :
    S.through i g into = true := by
  obtain ⟨m, hm, hp⟩ := List.any_eq_true.1 ht
  obtain ⟨h₁, h₂⟩ := Bool.and_eq_true_iff.1 hp
  exact through_intro (List.mem_range.1 hm) h₁ (h m h₂)

theorem callEff_mono {S : Symbolic} {i : Nat} {a b : Callback} (h : a.Le b) :
    (S.callEff i a).Le (S.callEff i b) where
  io := by
    simp only [callEff, Bool.or_eq_true]
    exact Or.imp h.io (through_mono h.mutates)
  volatile := by
    simp only [callEff, Bool.or_eq_true]
    exact Or.imp (Or.imp h.volatile (through_mono h.mutates)) (through_mono h.reads)
  throws := h.throws
  diverges := h.diverges
  racy := by
    simp only [callEff, Bool.or_eq_true]
    exact Or.imp h.racy (through_mono h.mutates)
  mutates _ := through_mono h.mutates
  keeps _ := through_mono h.keeps
  reads _ := through_mono h.reads

/-- **Instantiation is monotone**: a callback that does less gives a call that does less. -/
theorem instantiate_mono {S : Symbolic} {cbs cbs' : Nat → Callback}
    (h : ∀ i ∈ S.called, (cbs i).Le (cbs' i)) : (S.instantiate cbs).Le (S.instantiate cbs') := by
  obtain ⟨h₁, h₂⟩ := instantiate_le_iff.1 (Eff.Le.refl (S.instantiate cbs'))
  exact instantiate_le_iff.2 ⟨h₁, fun i hi => (callEff_mono (h i hi)).trans (h₂ i hi)⟩

/-! ### Runs -/

/-- What one step of a run of the body does: an effect of its own, or a call of callback `i`, whose
run does `e` to its arguments, given the slots `arg` and external objects `ext` (by argument). -/
inductive Event where
  | own (e : Eff)
  | call (i : Nat) (e : Eff) (arg : Nat → Slot → Bool) (ext : Nat → Bool)

/-- `u` allows a step: a callback that mutates, keeps or reads its argument `m` does so to the
slots it was given there, mutating an external object is I/O, and reading one is not
deterministic. -/
def Allows (u : Eff) : Event → Prop
  | .own e => e.Le u
  | .call _ e arg ext =>
    Eff.Le { e with mutates := fun _ => false, keeps := fun _ => false, reads := fun _ => false } u ∧
      (∀ m, ext m = true → (e.mutates m = true → u.io = true ∧ u.volatile = true ∧ u.racy = true) ∧
        (e.reads m = true → u.volatile = true)) ∧
      ∀ m s, arg m s = true → (e.mutates m = true → u.mutates s = true) ∧
        (e.keeps m = true → u.keeps s = true) ∧ (e.reads m = true → u.reads s = true)

/-- A step that the summary describes, in a call whose callbacks do at most `cbs`. -/
def Describes (S : Symbolic) (cbs : Nat → Callback) : Event → Prop
  | .own e => e.Le S.residual
  | .call i e arg ext => i ∈ S.called ∧ e.Le (cbs i) ∧
      (∀ m s, arg m s = true → m < S.arity i ∧ S.flow i m s = true) ∧
      ∀ m, ext m = true → m < S.arity i ∧ S.extFlow i m = true

/-- **A symbolic summary is sound**: when it describes every step of a run, its instantiation with
the callbacks of the call allows every step, however often and in whatever order they run. -/
theorem instantiate_sound {S : Symbolic} {cbs : Nat → Callback} {run : List Event}
    (h : ∀ ev ∈ run, S.Describes cbs ev) : ∀ ev ∈ run, Allows (S.instantiate cbs) ev := by
  intro ev hev
  have h := h ev hev
  obtain ⟨hres, hcall⟩ := instantiate_le_iff.1 (Eff.Le.refl (S.instantiate cbs))
  cases ev with
  | own e => exact Eff.Le.trans h hres
  | call i e arg ext =>
    obtain ⟨hi, he, harg, hext⟩ := h
    have hu := (callEff_mono (S := S) (i := i) he).trans (hcall i hi)
    refine ⟨⟨fun h => hu.io (by simp_all [callEff]), fun h => hu.volatile (by simp_all [callEff]),
      fun h => hu.throws h, fun h => hu.diverges h, fun h => hu.racy (by simp_all [callEff]),
      by simp, by simp, by simp⟩, fun m hm => ?_, fun m s hs => ?_⟩
    · obtain ⟨hlt, hf⟩ := hext m hm
      refine ⟨fun hmut => ?_, fun hr => ?_⟩
      · have ht := through_intro (S := S) (i := i) hlt hf hmut
        exact ⟨hu.io (by simp [callEff, ht]), hu.volatile (by simp [callEff, ht]),
          hu.racy (by simp [callEff, ht])⟩
      · exact hu.volatile (by simp [callEff, through_intro (S := S) (i := i) hlt hf hr])
    · obtain ⟨hlt, hf⟩ := harg m s hs
      exact ⟨fun h => hu.mutates s (through_intro (into := fun m => S.flow i m s) hlt hf h),
        fun h => hu.keeps s (through_intro (into := fun m => S.flow i m s) hlt hf h),
        fun h => hu.reads s (through_intro (into := fun m => S.flow i m s) hlt hf h)⟩

/-- So a call is pure when the body is, its callbacks are, and none of them mutates an argument
(`fn calling f`, `BIP027`). -/
theorem instantiate_pure {S : Symbolic} {cbs : Nat → Callback} (hres : S.residual.Pure)
    (h : ∀ i ∈ S.called, (cbs i).Pure) : (S.instantiate cbs).Pure := by
  let u : Eff := ⟨false, true, true, true, true, fun _ => false, fun _ => true, fun _ => true⟩
  have hthrough : ∀ i ∈ S.called, ∀ into, S.through i (cbs i).mutates into = false := by
    intro i hi into
    simp [through, (h i hi).2]
  refine Eff.Le.pure (b := u) (instantiate_le_iff.2 ⟨?_, fun i hi => ?_⟩) ⟨rfl, fun _ => rfl⟩
  · constructor <;> simp [u, hres.1, hres.2]
  · constructor <;> simp [u, callEff, (h i hi).1, hthrough i hi]

end Symbolic

end BabbleFormal
