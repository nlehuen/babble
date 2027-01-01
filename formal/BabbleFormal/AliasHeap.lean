/-
  BabbleFormal.AliasHeap
  The static side of `freeze` (`BIP046-I1`, `BIP053` §4.5 and §4.6, `BIP101-D1`): a model of
  `AliasHeap`, `BorrowLiveness.isDeeplyUnique` and `BorrowLiveness.checkNotBorrowed`, and the proof
  that, on an abstract heap that describes the program's heap, they imply `DeeplyUnique`, the
  criterion Featherweight's freeze checks at run time. So a freeze the analysis accepts never
  throws, and the graph it returns never changes again.

  `HeapNode`'s named fields, wildcard fields, elements and indexed elements become one list of
  edges, since both checks walk their union. Node sets are lists, and the worklist loops carry
  fuel: a loop that runs out of fuel rejects, as the Java loops never do (node ids are finite).
-/
import BabbleFormal.Featherweight.Freeze

namespace BabbleFormal.AliasHeap

open Featherweight

abbrev NodeId := Nat

/-- `AliasHeapModel.Ownership`. -/
inductive Own where
  | unique | localFresh | shared
  deriving DecidableEq, Repr

def Own.rank : Own → Nat
  | .unique => 2 | .localFresh => 1 | .shared => 0

/-- `Ownership.meet`. -/
def Own.meet (a b : Own) : Own := if a.rank ≤ b.rank then a else b

theorem Own.meet_comm (a b : Own) : a.meet b = b.meet a := by cases a <;> cases b <;> rfl
theorem Own.meet_assoc (a b c : Own) : (a.meet b).meet c = a.meet (b.meet c) := by
  cases a <;> cases b <;> cases c <;> rfl
theorem Own.meet_idem (a : Own) : a.meet a = a := by cases a <;> rfl
theorem Own.meet_unique {a b : Own} : a.meet b = .unique ↔ a = .unique ∧ b = .unique := by
  cases a <;> cases b <;> decide

/-- `HeapNode`. -/
structure Node where
  own : Own
  frozen : Bool
  edges : List NodeId

abbrev AHeap := NodeId → Option Node

/-! ### Reachability -/

/-- The nodes a walk from `R` visits when `succ` lists the nodes it enqueues. -/
inductive Walk (succ : NodeId → List NodeId) (R : List NodeId) : NodeId → Prop where
  | root : a ∈ R → Walk succ R a
  | step : Walk succ R a → b ∈ succ a → Walk succ R b

/-- The worklist loop of `AliasHeap.reachable` and `isDeeplyUnique`: the nodes visited, or `none`
when it runs out of fuel. -/
def visit (succ : NodeId → List NodeId) : Nat → List NodeId → List NodeId → Option (List NodeId)
  | _, [], seen => some seen
  | 0, _ :: _, _ => none
  | fuel + 1, a :: work, seen =>
    if a ∈ seen then visit succ fuel work seen
    else visit succ fuel (work ++ succ a) (a :: seen)

theorem visit_closed {succ : NodeId → List NodeId} : ∀ (fuel : Nat) (work seen out : List NodeId),
    visit succ fuel work seen = some out →
    (∀ a ∈ seen, ∀ b ∈ succ a, b ∈ seen ∨ b ∈ work) →
    (∀ a, a ∈ seen ∨ a ∈ work → a ∈ out) ∧ ∀ a ∈ out, ∀ b ∈ succ a, b ∈ out
  | fuel, [], seen, out, h, hinv => by
    have : seen = out := by cases fuel <;> simpa [visit] using h
    subst this
    exact ⟨fun a ha => by simpa using ha, fun a ha b hb => by simpa using hinv a ha b hb⟩
  | 0, _ :: _, _, _, h, _ => by simp [visit] at h
  | fuel + 1, a :: work, seen, out, h, hinv => by
    by_cases ha : a ∈ seen
    · simp only [visit, ha, ite_true] at h
      have ⟨h1, h2⟩ := visit_closed fuel work seen out h (fun x hx b hb => by
        rcases hinv x hx b hb with h | h
        · exact .inl h
        · rcases List.mem_cons.1 h with rfl | h
          · exact .inl ha
          · exact .inr h)
      refine ⟨fun x hx => h1 x ?_, h2⟩
      rcases hx with h | h
      · exact .inl h
      · rcases List.mem_cons.1 h with rfl | h
        · exact .inl ha
        · exact .inr h
    · simp only [visit, ha, ite_false] at h
      have ⟨h1, h2⟩ := visit_closed fuel _ _ out h (fun x hx b hb => by
        rcases List.mem_cons.1 hx with rfl | hx
        · exact .inr (List.mem_append_right _ hb)
        · rcases hinv x hx b hb with h | h
          · exact .inl (List.mem_cons_of_mem _ h)
          · rcases List.mem_cons.1 h with rfl | h
            · exact .inl List.mem_cons_self
            · exact .inr (List.mem_append_left _ h))
      refine ⟨fun x hx => h1 x ?_, h2⟩
      rcases hx with h | h
      · exact .inl (List.mem_cons_of_mem _ h)
      · rcases List.mem_cons.1 h with rfl | h
        · exact .inl List.mem_cons_self
        · exact .inr (List.mem_append_left _ h)

/-- The loop visits every node the walk reaches. -/
theorem visit_sound {succ : NodeId → List NodeId} {fuel : Nat} {R out : List NodeId}
    (h : visit succ fuel R [] = some out) {a : NodeId} (ha : Walk succ R a) : a ∈ out := by
  have ⟨h1, h2⟩ := visit_closed fuel R [] out h (by simp)
  induction ha with
  | root hr => exact h1 _ (.inr hr)
  | step _ hb ih => exact h2 _ ih _ hb

/-- Every edge, as in `AliasHeap.reachable`. -/
def AHeap.succ (H : AHeap) (a : NodeId) : List NodeId :=
  match H a with
  | some n => n.edges
  | none => []

/-- The edges `isDeeplyUnique` follows: a frozen node below the root is a leaf (`BIP101-D1`). -/
def AHeap.liveSucc (H : AHeap) (R : List NodeId) (a : NodeId) : List NodeId :=
  match H a with
  | some n => if n.frozen && !(R.contains a) then [] else n.edges
  | none => []

/-! ### The two checks -/

/-- The test `isDeeplyUnique` applies to each node it visits. -/
def AHeap.okNode (H : AHeap) (R pin : List NodeId) (a : NodeId) : Bool :=
  match H a with
  | some n =>
    (n.frozen && !(R.contains a)) || (decide (n.own = .unique) && !(pin.contains a))
  | none => false

/-- `BorrowLiveness.isDeeplyUnique`. -/
def isDeeplyUnique (H : AHeap) (R pin : List NodeId) (fuel : Nat) : Bool :=
  match visit (H.liveSucc R) fuel R [] with
  | some out => out.all (H.okNode R pin)
  | none => false

/-- `BorrowLiveness.ownedReachable`: the nodes the target owns. `foreign` marks the nodes rooted at
`this`, a parameter or an outer binding that is not the target. -/
def AHeap.owned (H : AHeap) (foreign : NodeId → Bool) (R : List NodeId) (a : NodeId) : Bool :=
  R.contains a ||
    match H a with
    | some n => decide (n.own = .unique) || (!foreign a && decide (n.own ≠ .shared))
    | none => !foreign a

/-- `BorrowLiveness.checkNotBorrowed` against the nodes `B` of each live borrow and pending
operand. -/
def notBorrowed (H : AHeap) (foreign : NodeId → Bool) (R : List NodeId) (B : List (List NodeId))
    (fuel : Nat) : Bool :=
  match visit H.succ fuel R [] with
  | none => false
  | some reach =>
    B.all fun b =>
      match visit H.succ fuel b [] with
      | none => false
      | some other => other.all fun a => !(reach.contains a && H.owned foreign R a)

theorem isDeeplyUnique_ok {H : AHeap} {R pin : List NodeId} {fuel : Nat}
    (h : isDeeplyUnique H R pin fuel = true) {a : NodeId} (ha : Walk (H.liveSucc R) R a) :
    H.okNode R pin a = true := by
  unfold isDeeplyUnique at h
  split at h
  · next out hv => exact List.all_eq_true.1 h a (visit_sound hv ha)
  · exact absurd h (by simp)

theorem notBorrowed_disjoint {H : AHeap} {foreign : NodeId → Bool} {R : List NodeId}
    {B : List (List NodeId)} {fuel : Nat} (h : notBorrowed H foreign R B fuel = true)
    {b : List NodeId} (hb : b ∈ B) {a : NodeId} (ha : Walk H.succ b a) (hr : Walk H.succ R a) :
    H.owned foreign R a = false := by
  unfold notBorrowed at h
  split at h
  · exact absurd h (by simp)
  · next reach hv =>
    have h := List.all_eq_true.1 h b hb
    split at h
    · exact absurd h (by simp)
    · next other ho =>
      have h := List.all_eq_true.1 h a (visit_sound ho ha)
      have hm : a ∈ reach := visit_sound hv hr
      simpa [hm] using h

/-! ### What an abstract heap says about a heap -/

/-- The abstract heap `H` describes the heap `μ`, whose location `l` is summarized by the node
`γ l`: every pointer is an edge, and a `frozen` node is deeply immutable. -/
structure Describes (H : AHeap) (γ : Loc → NodeId) (μ : Heap) : Prop where
  edge : PointsTo μ l l' → ∃ n, H (γ l) = some n ∧ γ l' ∈ n.edges
  frozen : H (γ l) = some n → n.frozen = true → Reaches μ l l' →
    μ[l']? ≠ some (.obj .mutShared c vs)

/-- What `UNIQUE` means when the program holds `l` and is about to freeze or move it, with `K` the
locations the rest of the program mentions: one owner. A unique object has one pointer to it, the
target has none, and the program mentions either only through a live borrow (`B`) or a variable a
live closure captures (`pin`). -/
structure SoleOwner (H : AHeap) (γ : Loc → NodeId) (μ : Heap) (K : List Loc) (l : Loc)
    (B : List (List NodeId)) (pin : List NodeId) : Prop where
  heap : H (γ l') = some n → n.own = .unique → PointsTo μ a l' → PointsTo μ b l' → a = b
  root : H (γ l) = some n → n.own = .unique → ¬ PointsTo μ a l
  prog : H (γ l') = some n → n.own = .unique → (l' = l ∨ ∃ a, PointsTo μ a l') → l' ∈ K →
    (∃ b ∈ B, γ l' ∈ b) ∨ γ l' ∈ pin

/-! ### The static check implies the run-time criterion -/

theorem Walk.live_all {H : AHeap} {R : List NodeId} {a : NodeId} (h : Walk (H.liveSucc R) R a) :
    Walk H.succ R a := by
  induction h with
  | root h => exact .root h
  | step _ hb ih =>
    refine .step ih ?_
    unfold AHeap.liveSucc at hb
    unfold AHeap.succ
    cases hn : H _ with
    | none => rw [hn] at hb; simp at hb
    | some n => rw [hn] at hb; dsimp only at hb ⊢; split at hb <;> simp_all

/-- The graph of the target down to a mutable object lies on nodes that the walk visits, all
unfrozen, or the target itself. -/
theorem mutGraph_walk {H : AHeap} {γ : Loc → NodeId} {μ : Heap} {R : List NodeId} {l l' : Loc}
    (hd : Describes H γ μ) (hl : γ l ∈ R) (hr : Reaches μ l l') :
    ∀ {c vs l''}, Reaches μ l' l'' → μ[l'']? = some (.obj .mutShared c vs) →
      Walk (H.liveSucc R) R (γ l') := by
  induction hr with
  | refl => exact fun _ _ => .root hl
  | tail hr hp ih =>
    intro c vs l'' hr' hm
    have hhead : ∀ {x y z : Loc}, PointsTo μ x y → Reaches μ y z → Reaches μ x z := by
      intro x y z hxy hyz
      induction hyz with
      | refl => exact .tail .refl hxy
      | tail _ hp ih => exact .tail ih hp
    have hr'' := hhead hp hr'
    obtain ⟨n, hn, he⟩ := hd.edge hp
    refine .step (ih hr'' hm) ?_
    have hf : n.frozen = false := by
      cases hf : n.frozen with
      | false => rfl
      | true => exact absurd hm (hd.frozen hn hf hr'')
    simp [AHeap.liveSucc, hn, hf, he]

/-- **`AliasHeap`'s static check implies Featherweight's run-time check.** When the abstract heap
describes the heap of a well-typed program, a `mut shared` instance of a freezable class that
`isDeeplyUnique` and `checkNotBorrowed` accept is `DeeplyUnique`. -/
theorem static_implies_deeplyUnique {CT : ClassTable} {S : StoreTy} {H : AHeap}
    {γ : Loc → NodeId} {μ : Heap} {K : List Loc} {l : Loc} {c : ClassId} {R pin : List NodeId}
    {B : List (List NodeId)} {foreign : NodeId → Bool} {fuel : Nat} (hμ : HeapOk CT S μ)
    (hty : S[l]? = some (.obj .mutShared c)) (hfr : Freezable CT c) (hd : Describes H γ μ)
    (hs : SoleOwner H γ μ K l B pin) (hl : γ l ∈ R)
    (hu : isDeeplyUnique H R pin fuel = true) (hb : notBorrowed H foreign R B fuel = true) :
    DeeplyUnique μ K l := by
  rintro l' ⟨hr, c', vs, hm⟩
  have hw := mutGraph_walk hd hl hr .refl hm
  have hok := isDeeplyUnique_ok hu hw
  unfold AHeap.okNode at hok
  split at hok
  case h_2 => simp at hok
  next n hn =>
  have hnf : n.frozen = false := by
    cases hf : n.frozen with
    | false => rfl
    | true => exact absurd hm (hd.frozen hn hf .refl)
  simp only [hnf, Bool.false_and, Bool.false_or, Bool.and_eq_true, decide_eq_true_eq,
    Bool.not_eq_true'] at hok
  obtain ⟨hown, hpin⟩ := hok
  have hsrc : l' = l ∨ ∃ a, PointsTo μ a l' ∧ Reaches μ l a := by
    cases hr with
    | refl => exact .inl rfl
    | tail h hp => exact .inr ⟨_, hp, h⟩
  constructor
  · intro hk
    rcases hs.prog hn hown (hsrc.imp id fun ⟨a, h, _⟩ => ⟨a, h⟩) hk with ⟨b, hbB, hγ⟩ | hp
    · have := notBorrowed_disjoint hb hbB (.root hγ) hw.live_all
      simp [AHeap.owned, hn, hown] at this
    · simp [hp] at hpin
  · intro a ha
    rcases hsrc with rfl | ⟨b, hp, hrb⟩
    · exact absurd ha (hs.root hn hown)
    · cases hs.heap hn hown ha hp
      obtain ⟨C, hC, hCT⟩ := hfr
      rcases graph_shape hμ hty hC hCT hrb with hf | ⟨c1, hs1, hC1⟩
      · -- A frozen object points to frozen objects only.
        obtain ⟨c'', h''⟩ := Frozen.points hμ hf hp
        rw [hμ.tag hm] at h''; cases h''
      · obtain ⟨fs, hfs, _⟩ := hCT c1 hC1
        obtain ⟨vs1, ho, _⟩ := hμ.obj hs1 hfs
        exact ⟨hrb, _, _, ho⟩

/-- **A freeze the analysis accepts succeeds and is final.** In a well-typed program, a
`freeze(x)` that passes the static checks passes the run-time one, and no object in the graph it
returns changes again, however long the program runs. -/
theorem static_freeze_sound {CT : ClassTable} {S : StoreTy} {H : AHeap} {γ : Loc → NodeId}
    {μ : Heap} {E : ECtx} {l : Loc} {t : Ty} {R pin : List NodeId} {B : List (List NodeId)}
    {foreign : NodeId → Bool} {fuel : Nat} (hμ : HeapOk CT S μ)
    (h : HasType CT none S .empty (E.plug (.freezeObj (.loc l))) t)
    (hfz : (E.plug (.freezeObj (.loc l))).freezes = []) (hE : ECtx.Ok E)
    (hd : Describes H γ μ) (hs : SoleOwner H γ μ E.locs l B pin) (hl : γ l ∈ R)
    (hu : isDeeplyUnique H R pin fuel = true) (hb : notBorrowed H foreign R B fuel = true) :
    DeeplyUnique μ E.locs l ∧
    ∃ μ₁, Run μ (E.plug (.freezeObj (.loc l))) μ₁ (E.plug (.loc l)) ∧
      ∀ {l' μ' e'}, Reaches μ₁ l l' → Runs μ₁ (E.plug (.loc l)) μ' e' → μ'[l']? = μ₁[l']? := by
  obtain ⟨_, _, _, h0, _⟩ := ECtx.inv h
  cases h0 with
  | freezeObj hl0 hfr =>
  obtain ⟨s, hty, hlt⟩ := loc_cls hl0
  cases hlt with
  | own =>
  have hdu := static_implies_deeplyUnique hμ hty hfr hd hs hl hu hb
  obtain ⟨μ₁, hμ₁⟩ := FreezeHeap.exists μ (MutGraph μ l)
  exact ⟨hdu, μ₁, .freeze hE hdu hμ₁, fun hr hruns => (freeze_sound hμ h hfz hdu hμ₁ hr hruns).2⟩

/-! ### Joins, widening and calls only lose precision -/

/-- `H'` knows less than `H`: it has every node, with more edges, lower ownership and fewer frozen
nodes. -/
def AHeap.Le (H H' : AHeap) : Prop :=
  ∀ a n, H a = some n → ∃ n', H' a = some n' ∧ (∀ b ∈ n.edges, b ∈ n'.edges) ∧
    (n'.own = .unique → n.own = .unique) ∧ (n'.frozen = true → n.frozen = true)

theorem AHeap.Le.refl (H : AHeap) : H.Le H := fun _ n h => ⟨n, h, fun _ h => h, id, id⟩

theorem AHeap.Le.trans {H₁ H₂ H₃ : AHeap} (h₁ : H₁.Le H₂) (h₂ : H₂.Le H₃) : H₁.Le H₃ := by
  intro a n h
  obtain ⟨n₂, ha, he, ho, hf⟩ := h₁ a n h
  obtain ⟨n₃, ha', he', ho', hf'⟩ := h₂ a n₂ ha
  exact ⟨n₃, ha', fun b hb => he' b (he b hb), ho ∘ ho', hf ∘ hf'⟩

/-- A heap that `H` describes is described by any heap that knows less. -/
theorem Describes.mono {H H' : AHeap} {γ : Loc → NodeId} {μ : Heap} (hle : H.Le H')
    (hdom : ∀ l, ∃ n, H (γ l) = some n) (hd : Describes H γ μ) : Describes H' γ μ where
  edge hp := by
    obtain ⟨n, hn, he⟩ := hd.edge hp
    obtain ⟨n', hn', he', _⟩ := hle _ _ hn
    exact ⟨n', hn', he' _ he⟩
  frozen hn' hf hr := by
    obtain ⟨n, hn⟩ := hdom _
    obtain ⟨n'', hn'', _, _, hfr⟩ := hle _ _ hn
    rw [hn''] at hn'; cases hn'
    exact hd.frozen hn (hfr hf) hr

theorem SoleOwner.mono {H H' : AHeap} {γ : Loc → NodeId} {μ : Heap} {K : List Loc} {l : Loc}
    {B : List (List NodeId)} {pin : List NodeId} (hle : H.Le H')
    (hdom : ∀ l, ∃ n, H (γ l) = some n) (hs : SoleOwner H γ μ K l B pin) :
    SoleOwner H' γ μ K l B pin := by
  have key : ∀ {l' n'}, H' (γ l') = some n' → n'.own = .unique →
      ∃ n, H (γ l') = some n ∧ n.own = .unique := by
    intro l' n' hn' hu
    obtain ⟨n, hn⟩ := hdom l'
    obtain ⟨n'', hn'', _, ho, _⟩ := hle _ _ hn
    rw [hn''] at hn'; cases hn'
    exact ⟨n, hn, ho hu⟩
  exact
    { heap := fun hn hu => let ⟨_, h, h'⟩ := key hn hu; hs.heap h h'
      root := fun hn hu => let ⟨_, h, h'⟩ := key hn hu; hs.root h h'
      prog := fun hn hu => let ⟨_, h, h'⟩ := key hn hu; hs.prog h h' }

/-- `HeapNode.join`. -/
def Node.join (a b : Node) : Node :=
  ⟨a.own.meet b.own, a.frozen && b.frozen, a.edges ++ b.edges⟩

/-- `AliasHeap.join`, for the heaps of two branches. -/
def AHeap.join (H₁ H₂ : AHeap) : AHeap := fun a =>
  match H₁ a, H₂ a with
  | some n₁, some n₂ => some (n₁.join n₂)
  | some n, none => some n
  | none, o => o

/-- **Joins are sound**: what either branch's heap describes, their join describes. -/
theorem AHeap.le_join_left (H₁ H₂ : AHeap) : H₁.Le (H₁.join H₂) := by
  intro a n h
  cases h₂ : H₂ a with
  | none => exact ⟨n, by simp [join, h, h₂], fun _ h => h, id, id⟩
  | some m =>
    exact ⟨n.join m, by simp [join, h, h₂], fun b hb => List.mem_append_left _ hb,
      fun hu => (Own.meet_unique.1 hu).1, fun hf => by simp_all [Node.join]⟩

theorem AHeap.le_join_right (H₁ H₂ : AHeap) : H₂.Le (H₁.join H₂) := by
  intro a n h
  cases h₁ : H₁ a with
  | none => exact ⟨n, by simp [join, h, h₁], fun _ h => h, id, id⟩
  | some m =>
    exact ⟨m.join n, by simp [join, h, h₁], fun b hb => List.mem_append_right _ hb,
      fun hu => (Own.meet_unique.1 hu).2, fun hf => by simp_all [Node.join]⟩

/-- The join is the least such heap: it loses nothing it could keep. -/
theorem AHeap.join_least {H₁ H₂ H : AHeap} (h₁ : H₁.Le H) (h₂ : H₂.Le H) :
    (H₁.join H₂).Le H := by
  intro a n h
  unfold join at h
  split at h
  · next n₁ n₂ e₁ e₂ =>
    cases h
    obtain ⟨m, hm, he, ho, hf⟩ := h₁ _ _ e₁
    obtain ⟨m', hm', he', ho', hf'⟩ := h₂ _ _ e₂
    rw [hm] at hm'; cases hm'
    exact ⟨m, hm, fun b hb => (List.mem_append.1 hb).elim (he b) (he' b),
      fun hu => Own.meet_unique.2 ⟨ho hu, ho' hu⟩, fun h => by simp [Node.join, hf h, hf' h]⟩
  · next n₁ e₁ _ => cases h; exact h₁ _ _ e₁
  · next e₁ => exact h₂ _ _ h

/-- `AliasHeap.havocMutGraph`: a call given a `mut` argument whose graph is `G` may add pointers
from `G` to the targets `T`. Unless it adds none, or only to unique values it was given, it demotes
the unique nodes of `G`. -/
def AHeap.havoc (H : AHeap) (G T : List NodeId) (demote : Bool) : AHeap := fun a =>
  (H a).map fun n =>
    if a ∈ G then
      ⟨if demote && decide (n.own = .unique) then .localFresh else n.own, false, n.edges ++ T⟩
    else n

theorem AHeap.le_havoc (H : AHeap) (G T : List NodeId) (demote : Bool) :
    H.Le (H.havoc G T demote) := by
  intro a n h
  by_cases ha : a ∈ G
  · refine ⟨_, by simp only [havoc, h, Option.map_some, ha, ite_true]; rfl,
      fun b hb => List.mem_append_left _ hb, fun hu => ?_, by simp⟩
    dsimp only at hu
    split at hu
    · cases hu
    · exact hu
  · exact ⟨n, by simp [havoc, h, ha], fun _ h => h, id, id⟩

/-- What a call may do to the heap: it only adds pointers from objects in the graph `G` of its
`mut` arguments to its targets `T`, and never writes an immutable object nor makes one mutable. -/
structure CallWrites (γ : Loc → NodeId) (G T : List NodeId) (μ μ' : Heap) : Prop where
  pointer : ∀ a b, PointsTo μ' a b → PointsTo μ a b ∨
    (γ a ∈ G ∧ γ b ∈ T ∧ ∃ c vs, μ[a]? = some (HObj.obj .mutShared c vs))
  tag : ∀ (a : Loc) (c : ClassId) (vs : List Expr), μ'[a]? = some (HObj.obj .mutShared c vs) →
    ∃ vs', μ[a]? = some (HObj.obj .mutShared c vs')

/-- **The havoc of a call is sound**: after the call, the havocked heap describes the program's
heap, whatever the callee wrote within its contract. -/
theorem havoc_describes {H : AHeap} {γ : Loc → NodeId} {μ μ' : Heap} {G T : List NodeId}
    {demote : Bool} (hdom : ∀ l, ∃ n, H (γ l) = some n) (hd : Describes H γ μ)
    (hw : CallWrites γ G T μ μ') : Describes (H.havoc G T demote) γ μ' where
  edge := by
    intro a b hp
    rcases hw.pointer _ _ hp with hp | ⟨ha, hb, _⟩
    · obtain ⟨n, hn, he⟩ := hd.edge hp
      obtain ⟨n', hn', he', _⟩ := H.le_havoc G T demote _ _ hn
      exact ⟨n', hn', he' _ he⟩
    · obtain ⟨n, hn⟩ := hdom a
      exact ⟨_, by simp only [AHeap.havoc, hn, Option.map_some, ha, ite_true]; rfl,
        List.mem_append_right _ hb⟩
  frozen := by
    intro a n b c vs hn hf hr hb
    obtain ⟨m, hm⟩ := hdom a
    obtain ⟨n', hn', _, _, hfr⟩ := H.le_havoc G T demote _ _ hm
    rw [hn'] at hn; cases hn
    have hfm := hfr hf
    have hr' : Reaches μ a b := by
      clear hb
      induction hr with
      | refl => exact .refl
      | tail _ hp ih =>
        rcases hw.pointer _ _ hp with hp | ⟨_, _, c, vs, ho⟩
        · exact .tail ih hp
        · exact absurd ho (hd.frozen hm hfm ih)
    obtain ⟨vs', ho⟩ := hw.tag _ _ _ hb
    exact hd.frozen hm hfm hr' ho

/-- After a call that may store shared or external values, no node of the argument's graph is
unique, so neither `freeze` nor `move` accepts it. -/
theorem havoc_demotes {H : AHeap} {G T : List NodeId} {a : NodeId} {n : Node} (ha : a ∈ G)
    (h : H.havoc G T true a = some n) : n.own ≠ .unique := by
  unfold AHeap.havoc at h
  cases hn : H a with
  | none => simp [hn] at h
  | some m =>
    simp only [hn, Option.map_some, ha, ite_true, Option.some.injEq] at h
    subst h
    cases m.own <;> simp

/-! ### Examples -/

/-- A list (node 0) holding a mutable object (1) and a frozen one (2), and an object (3) that
is not unique. -/
def exampleHeap : AHeap
  | 0 => some ⟨.unique, false, [1, 2]⟩
  | 1 => some ⟨.unique, false, []⟩
  | 2 => some ⟨.shared, true, [3]⟩
  | 3 => some ⟨.shared, false, []⟩
  | _ => none

-- The frozen element does not keep the list from being unique, even if it is shared.
example : isDeeplyUnique exampleHeap [0] [] 10 = true := by decide
-- A variable captured by a live closure does.
example : isDeeplyUnique exampleHeap [0] [1] 10 = false := by decide
-- So does a live borrow of the element, even where the analysis roots it outside the target.
example : notBorrowed exampleHeap (fun a => a = 1) [0] [[1]] 10 = false := by decide
-- A live borrow of something else does not.
example : notBorrowed exampleHeap (fun _ => false) [0] [[3]] 10 = true := by decide

end BabbleFormal.AliasHeap
